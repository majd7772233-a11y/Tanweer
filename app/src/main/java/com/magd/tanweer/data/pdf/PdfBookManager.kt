package com.magd.tanweer.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.util.Log
import android.util.LruCache
import com.magd.tanweer.R
import com.magd.tanweer.util.AppLocaleManager
import com.magd.tanweer.util.PdfUrlSecurityPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class PdfStorageStats(
    val totalUsedBytes: Long,
    val freeDeviceBytes: Long,
    val downloadedFilesCount: Int,
    val perEditionBytes: Map<String, Long>
)

internal data class PdfRenderDimensions(val width: Int, val height: Int)

internal fun calculatePdfRenderDimensions(
    sourceWidth: Int,
    sourceHeight: Int,
    targetWidth: Int,
    targetHeight: Int
): PdfRenderDimensions {
    require(sourceWidth > 0 && sourceHeight > 0) { "PDF page dimensions must be positive" }
    require(targetWidth > 0 && targetHeight > 0) { "PDF target dimensions must be positive" }
    val scale = minOf(targetWidth.toFloat() / sourceWidth, targetHeight.toFloat() / sourceHeight)
    return PdfRenderDimensions(
        width = (sourceWidth * scale).toInt().coerceAtLeast(1),
        height = (sourceHeight * scale).toInt().coerceAtLeast(1)
    )
}

internal fun parsePdfContentRangeStart(header: String?): Long? {
    val match = Regex("^bytes\\s+(\\d+)-\\d+/(?:\\d+|\\*)$", RegexOption.IGNORE_CASE)
        .matchEntire(header?.trim().orEmpty()) ?: return null
    return match.groupValues[1].toLongOrNull()
}

internal fun pdfResponseAppendOffset(
    existingPartialBytes: Long,
    responseCode: Int,
    contentRangeStart: Long?
): Long? {
    if (responseCode == 200) return 0L
    if (responseCode == 206 && existingPartialBytes > 0L &&
        contentRangeStart == existingPartialBytes
    ) return existingPartialBytes
    return null
}

internal fun shouldResumePdfPartial(partialBytes: Long, validator: String?): Boolean =
    partialBytes > 0L && !validator.isNullOrBlank()

sealed class PdfDownloadState {
    object Idle : PdfDownloadState()
    data class Downloading(val progressPercent: Float, val downloadedBytes: Long, val totalBytes: Long) : PdfDownloadState()
    data class Ready(val file: File, val pageCount: Int) : PdfDownloadState()
    data class Error(val message: String) : PdfDownloadState()
}

class PdfBookManager(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    companion object {
        private const val PREFS_NAME = "tanweer_pdf_prefs"
        private const val KEY_WIFI_ONLY = "pdf_wifi_only"
        private const val KEY_ALLOW_CELLULAR = "pdf_allow_cellular"
        private const val MAX_REDIRECTS = 5
        private const val MAX_CONCURRENT_EDITIONS = 2
        const val DEFAULT_STALE_PARTIAL_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        private val globalDownloadSemaphore = Semaphore(MAX_CONCURRENT_EDITIONS)
        private val editionMutexMap = ConcurrentHashMap<String, Mutex>()
        private val cleanupLock = Any()
        private val activeDownloadBookIds = ConcurrentHashMap.newKeySet<String>()
        private val activeDownloadPaths = ConcurrentHashMap.newKeySet<String>()

        private fun mutexFor(editionKey: String): Mutex =
            editionMutexMap.computeIfAbsent(editionKey) { Mutex() }

        private fun canonicalPathSafe(path: String): String =
            runCatching { File(path).canonicalPath }.getOrElse { path }

        fun markDownloadActive(bookId: String, paths: Collection<String> = emptyList()) {
            val safeKey = PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId)
            synchronized(cleanupLock) {
                if (bookId.isNotBlank()) activeDownloadBookIds.add(bookId)
                if (safeKey.isNotBlank()) activeDownloadBookIds.add(safeKey)
                paths.forEach { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty()) activeDownloadPaths.add(canonicalPathSafe(trimmed))
                }
            }
        }

        fun unmarkDownloadActive(bookId: String, paths: Collection<String> = emptyList()) {
            val safeKey = PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId)
            synchronized(cleanupLock) {
                activeDownloadBookIds.remove(bookId)
                activeDownloadBookIds.remove(safeKey)
                paths.forEach { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty()) activeDownloadPaths.remove(canonicalPathSafe(trimmed))
                }
            }
        }

        fun isBookDownloadActive(bookId: String): Boolean {
            val safeKey = PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId)
            return activeDownloadBookIds.contains(bookId) || activeDownloadBookIds.contains(safeKey)
        }

        fun isPathActiveDownload(path: String): Boolean =
            activeDownloadPaths.contains(canonicalPathSafe(path))

        fun activeDownloadBookIdsSnapshot(): Set<String> = activeDownloadBookIds.toSet()
    }

    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    // Keep rendered pages within one eighth of the app heap and at most 64 MiB.
    private val cacheSize = (maxMemory / 8).coerceAtMost(64 * 1024)

    private val bitmapCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }

    private var currentRenderer: PdfRenderer? = null
    private var currentPfd: ParcelFileDescriptor? = null
    private var currentBookId: String? = null
    private var pageCount: Int = 0

    fun getCanonicalBookId(bookId: String): String {
        if (bookId.startsWith("book_")) {
            return bookId.lowercase().replace("-", "_")
        }
        val cleanName = bookId.substringBeforeLast(".pdf")
        val parts = cleanName.split("-", "_")
        if (parts.size >= 2) {
            val subjectPart = parts[0].trim()
            val gradePart = parts.getOrNull(1)?.toIntOrNull()
            val partNum = parts.getOrNull(2)?.toIntOrNull()
            if (gradePart != null) {
                val normSubj = com.magd.tanweer.util.BookCatalogResolver.normalizeSubjectKey(subjectPart)
                return com.magd.tanweer.util.BookCatalogResolver.getCanonicalBookId(gradePart, normSubj, partNum)
            }
        }
        return bookId.lowercase().replace("[^a-zA-Z0-9_-]".toRegex(), "_")
    }

    fun isWifiOnlyEnabled(): Boolean = prefs.getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnlyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
    }

    fun isCellularAllowed(): Boolean = prefs.getBoolean(KEY_ALLOW_CELLULAR, false)

    fun setCellularAllowed(allowed: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_CELLULAR, allowed).apply()
    }

    fun canDownloadOnCurrentNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val activeNetwork = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return true
        val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (isWifiOrEthernet) return true
        if (!isWifiOnlyEnabled()) return true
        return isCellularAllowed()
    }

    private fun rootBooksDir(): File = File(context.filesDir, "pdf_books").apply { mkdirs() }

    private fun editionFolder(editionId: String): File {
        val safeName = PdfUrlSecurityPolicy.sanitizeEditionFolderName(editionId)
        return File(rootBooksDir(), safeName).apply { mkdirs() }
    }

    fun getCachedFile(bookId: String): File {
        val dir = rootBooksDir()
        // 1. Preferred Phase 2 isolated per-edition folder: pdf_books/<safeEditionId>/book.pdf
        val safeEditionDir = File(dir, PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId))
        val editionPdf = File(safeEditionDir, "book.pdf")
        if (editionPdf.exists() && editionPdf.length() > 1024) {
            return editionPdf
        }

        // 2. Legacy flat fallback read ONLY for legacy book IDs (never for v2 unique `book-<hex>` IDs)
        // so two v2 editions can never accidentally open each other's PDF file.
        if (!bookId.startsWith("book-")) {
            val canonicalId = getCanonicalBookId(bookId)
            val canonicalFile = File(dir, "${canonicalId}.pdf")
            if (canonicalFile.exists() && canonicalFile.length() > 1024) {
                return canonicalFile
            }
            val rawSanitized = bookId.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
            val rawFile = File(dir, "${rawSanitized}.pdf")
            if (rawFile.exists() && rawFile.length() > 1024) {
                return rawFile
            }
        }

        // New downloads go into the isolated per-edition folder.
        return File(editionFolder(bookId), "book.pdf")
    }

    fun isBookDownloaded(bookId: String): Boolean {
        val file = getCachedFile(bookId)
        return file.exists() && file.length() > 1024
    }

    fun getBookFileSize(bookId: String): Long {
        val file = getCachedFile(bookId)
        return if (file.exists()) file.length() else 0L
    }

    private fun isManagedBookArtifact(file: File): Boolean {
        val name = file.name
        return name.endsWith(".pdf") || name.endsWith(".pdf.part") ||
            name.endsWith(".pdf.part.meta") ||
            (name.contains(".pdf") && name.contains(".corrupt-"))
    }

    private fun listAllManagedArtifacts(dir: File = rootBooksDir()): List<File> {
        if (!dir.exists()) return emptyList()
        val result = mutableListOf<File>()
        dir.listFiles()?.forEach { child ->
            if (child.isFile && isManagedBookArtifact(child)) {
                result.add(child)
            } else if (child.isDirectory) {
                child.listFiles()?.filter { it.isFile && isManagedBookArtifact(it) }?.let { result.addAll(it) }
            }
        }
        return result
    }

    fun getTotalBooksStorageBytes(): Long = listAllManagedArtifacts().sumOf { it.length() }

    fun getStorageStats(): PdfStorageStats {
        val dir = rootBooksDir()
        val perEdition = LinkedHashMap<String, Long>()
        var totalBytes = 0L
        var fileCount = 0

        dir.listFiles()?.forEach { child ->
            if (child.isFile && isManagedBookArtifact(child)) {
                totalBytes += child.length()
                if (child.name.endsWith(".pdf")) {
                    fileCount++
                    val id = child.name.removeSuffix(".pdf")
                    perEdition[id] = (perEdition[id] ?: 0L) + child.length()
                }
            } else if (child.isDirectory) {
                val pdfs = child.listFiles()?.filter { it.isFile && isManagedBookArtifact(it) }.orEmpty()
                val dirBytes = pdfs.sumOf { it.length() }
                totalBytes += dirBytes
                if (pdfs.any { it.name == "book.pdf" }) {
                    fileCount++
                    perEdition[child.name] = dirBytes
                }
            }
        }

        val freeBytes = try {
            StatFs(dir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        return PdfStorageStats(
            totalUsedBytes = totalBytes,
            freeDeviceBytes = freeBytes,
            downloadedFilesCount = fileCount,
            perEditionBytes = perEdition
        )
    }

    private fun findVerifiedFileBySha256(expectedSha256: String, excludePath: String): File? {
        val normalized = PdfUrlSecurityPolicy.normalizeSha256(expectedSha256) ?: return null
        val dir = rootBooksDir()
        val candidates = listAllManagedArtifacts(dir).filter {
            it.name.endsWith(".pdf") && it.length() > 1024L && it.absolutePath != excludePath
        }
        for (candidate in candidates) {
            val digest = computeSha256(candidate)
            if (digest != null && digest.equals(normalized, ignoreCase = true)) {
                return candidate
            }
        }
        return null
    }

    private fun bookArtifactCandidates(bookId: String): List<File> {
        val dir = rootBooksDir()
        val out = mutableListOf<File>()
        val editionDir = File(dir, PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId))
        if (editionDir.exists() && editionDir.isDirectory) {
            editionDir.listFiles()?.filter { it.isFile && isManagedBookArtifact(it) }?.let { out.addAll(it) }
        }
        val canonicalName = "${getCanonicalBookId(bookId)}.pdf"
        val rawName = bookId.replace("[^a-zA-Z0-9_-]".toRegex(), "_") + ".pdf"
        val baseNames = setOf(canonicalName, rawName)
        dir.listFiles()?.filter { file ->
            file.isFile && baseNames.any { base ->
                file.name == base || file.name == "$base.part" ||
                    file.name == "$base.part.meta" || file.name.startsWith("$base.corrupt-") ||
                    file.name.startsWith("$base.part.corrupt-")
            }
        }?.let { out.addAll(it) }
        return out
    }

    enum class FileDeleteStatus {
        DELETED,
        MISSING_ALREADY,
        FAILED
    }

    data class FileDeleteOutcome(
        val editionId: String,
        val status: FileDeleteStatus,
        val failedPaths: List<String> = emptyList(),
        val deletedCount: Int = 0
    )

    data class BulkDeleteOutcome(
        val deletedFiles: Int,
        val failedFiles: Int,
        val deletedEditionIds: Set<String> = emptySet(),
        val failedPaths: List<String> = emptyList()
    )

    enum class DiskFileCategory {
        ORPHAN_COMPLETED_PDF,
        ACTIVE_DOWNLOAD,
        RESUMABLE_PARTIAL,
        CORRUPT_BACKUP,
        TRACKED
    }

    data class ClassifiedDiskFile(
        val file: File,
        val category: DiskFileCategory,
        val reason: String
    )

    data class KeptDiskFile(
        val path: String,
        val category: DiskFileCategory,
        val reason: String
    )

    data class OrphanCleanupReport(
        val deletedFiles: Int,
        val failedFiles: Int,
        val keptFiles: Int,
        val reclaimedBytes: Long,
        val deletedPaths: List<String> = emptyList(),
        val keptItems: List<KeptDiskFile> = emptyList(),
        val failedPaths: List<String> = emptyList()
    )

    data class OrphanCleanupOutcome(
        val deletedFiles: Int,
        val failedFiles: Int,
        val reclaimedBytes: Long
    )

    fun deleteBookFileDetailed(
        bookId: String,
        trackedPath: String? = null,
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): FileDeleteOutcome {
        if (currentBookId == bookId || currentBookId == getCanonicalBookId(bookId)) closeRenderer()
        val artifacts = LinkedHashSet<File>(bookArtifactCandidates(bookId))
        trackedPath?.trim()?.takeIf { it.isNotEmpty() }?.let { path ->
            val explicit = File(path)
            if (explicit.exists() && explicit.isFile) {
                artifacts.add(explicit)
            }
        }
        if (artifacts.isEmpty()) {
            return FileDeleteOutcome(editionId = bookId, status = FileDeleteStatus.MISSING_ALREADY)
        }
        val failed = mutableListOf<String>()
        var deletedCount = 0
        for (file in artifacts) {
            if (!file.exists()) continue
            val removed = runCatching { fileDeleter(file) }.getOrDefault(false)
            if (!removed && file.exists()) {
                failed.add(file.absolutePath)
            } else {
                deletedCount++
            }
        }
        val editionDir = File(rootBooksDir(), PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId))
        if (editionDir.exists() && editionDir.isDirectory && editionDir.listFiles().isNullOrEmpty()) {
            runCatching { editionDir.delete() }
        }
        return when {
            failed.isNotEmpty() -> FileDeleteOutcome(
                editionId = bookId,
                status = FileDeleteStatus.FAILED,
                failedPaths = failed,
                deletedCount = deletedCount
            )
            deletedCount > 0 -> FileDeleteOutcome(
                editionId = bookId,
                status = FileDeleteStatus.DELETED,
                deletedCount = deletedCount
            )
            else -> FileDeleteOutcome(
                editionId = bookId,
                status = FileDeleteStatus.MISSING_ALREADY
            )
        }
    }

    fun deleteBookFile(bookId: String): Boolean =
        deleteBookFileDetailed(bookId).status == FileDeleteStatus.DELETED

    fun deleteAllDownloadedBooksDetailed(
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): BulkDeleteOutcome {
        closeRenderer()
        val files = listAllManagedArtifacts()
        var deletedFiles = 0
        var failedFiles = 0
        val failedPaths = mutableListOf<String>()
        val deletedEditionIds = LinkedHashSet<String>()
        val root = rootBooksDir()
        files.forEach { file ->
            if (!file.exists()) return@forEach
            val removed = runCatching { fileDeleter(file) }.getOrDefault(false)
            if (!removed && file.exists()) {
                failedFiles++
                failedPaths.add(file.absolutePath)
            } else {
                if (file.name.endsWith(".pdf")) {
                    deletedFiles++
                    val parent = file.parentFile
                    if (parent != null && parent != root) {
                        deletedEditionIds.add(parent.name)
                    } else {
                        deletedEditionIds.add(file.name.removeSuffix(".pdf"))
                    }
                }
            }
        }
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.listFiles().isNullOrEmpty()) {
                runCatching { child.delete() }
            }
        }
        return BulkDeleteOutcome(
            deletedFiles = deletedFiles,
            failedFiles = failedFiles,
            deletedEditionIds = deletedEditionIds,
            failedPaths = failedPaths
        )
    }

    fun deleteAllDownloadedBooks(): Int = deleteAllDownloadedBooksDetailed().deletedFiles

    private fun isCorruptBackupFile(file: File): Boolean =
        file.name.contains(".corrupt-", ignoreCase = true)

    private fun isPartialOrMetaFile(file: File): Boolean {
        val lower = file.name.lowercase()
        return lower.endsWith(".pdf.part") || lower.endsWith(".pdf.part.meta")
    }

    private fun isFileOwnedByActiveDownload(file: File, activeIds: Set<String>): Boolean {
        val canonical = canonicalPathSafe(file.absolutePath)
        if (activeDownloadPaths.contains(canonical)) return true
        if (activeIds.isEmpty()) return false
        val root = rootBooksDir()
        val parent = file.parentFile
        if (parent != null && parent != root && parent.name in activeIds) return true
        val baseName = file.name
            .substringBefore(".pdf")
            .takeIf { it.isNotBlank() }
        return baseName != null && (baseName in activeIds || PdfUrlSecurityPolicy.sanitizeEditionFolderName(baseName) in activeIds)
    }

    private fun normalizedActiveIds(extraActiveWorkBookIds: Set<String>): Set<String> {
        val combined = LinkedHashSet<String>()
        for (id in activeDownloadBookIds) {
            if (id.isNotBlank()) {
                combined.add(id)
                combined.add(PdfUrlSecurityPolicy.sanitizeEditionFolderName(id))
            }
        }
        for (id in extraActiveWorkBookIds) {
            if (id.isNotBlank()) {
                combined.add(id)
                combined.add(PdfUrlSecurityPolicy.sanitizeEditionFolderName(id))
            }
        }
        return combined
    }

    /**
     * Classifies every managed file under `pdf_books/` that is NOT tracked in the database.
     * Protected files (active downloads, resumable `.pdf.part`/`.pdf.part.meta`, and
     * `.corrupt-*` backups) are kept distinct from verified abandoned completed `.pdf` files.
     */
    fun classifyUnlinkedBookFiles(
        trackedPaths: Set<String>,
        activeWorkBookIds: Set<String> = emptySet()
    ): List<ClassifiedDiskFile> {
        val canonicalTracked = trackedPaths.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) null else canonicalPathSafe(trimmed)
        }.toSet()
        val activeIds = normalizedActiveIds(activeWorkBookIds)
        return listAllManagedArtifacts().mapNotNull { file ->
            val canonical = canonicalPathSafe(file.absolutePath)
            val isActive = isFileOwnedByActiveDownload(file, activeIds)
            when {
                isCorruptBackupFile(file) ->
                    ClassifiedDiskFile(file, DiskFileCategory.CORRUPT_BACKUP, "preserved_corrupt_backup")
                isPartialOrMetaFile(file) ->
                    if (isActive) {
                        ClassifiedDiskFile(file, DiskFileCategory.ACTIVE_DOWNLOAD, "active_download_partial")
                    } else {
                        ClassifiedDiskFile(file, DiskFileCategory.RESUMABLE_PARTIAL, "resumable_partial_or_meta")
                    }
                canonical in canonicalTracked -> null
                isActive ->
                    ClassifiedDiskFile(file, DiskFileCategory.ACTIVE_DOWNLOAD, "active_download")
                file.name.endsWith(".pdf", ignoreCase = true) ->
                    ClassifiedDiskFile(file, DiskFileCategory.ORPHAN_COMPLETED_PDF, "orphan_completed_pdf")
                else -> null
            }
        }
    }

    /**
     * Returns ONLY verified abandoned completed `.pdf` files safe for default orphan cleanup.
     * Active downloads, resumable `.pdf.part`/`.pdf.part.meta`, and `.corrupt-*` backups are excluded.
     */
    fun listOrphanedBookFiles(
        trackedPaths: Set<String>,
        activeWorkBookIds: Set<String> = emptySet()
    ): List<File> =
        classifyUnlinkedBookFiles(trackedPaths, activeWorkBookIds)
            .filter { it.category == DiskFileCategory.ORPHAN_COMPLETED_PDF }
            .map { it.file }

    /**
     * Lists inactive resumable `.pdf.part` and `.pdf.part.meta` files older than [maxAgeMillis].
     * These files are NEVER removed automatically; callers may surface them for explicit
     * user-confirmed cleanup only.
     */
    fun listStaleResumablePartials(
        maxAgeMillis: Long = DEFAULT_STALE_PARTIAL_MAX_AGE_MS,
        activeWorkBookIds: Set<String> = emptySet(),
        nowMillis: Long = System.currentTimeMillis()
    ): List<File> {
        val activeIds = normalizedActiveIds(activeWorkBookIds)
        val managed = listAllManagedArtifacts()
        val stalePartials = mutableSetOf<String>()
        val result = mutableListOf<File>()
        for (file in managed) {
            if (!file.isFile || !file.name.endsWith(".pdf.part", ignoreCase = true)) continue
            if (isFileOwnedByActiveDownload(file, activeIds)) continue
            if (nowMillis - file.lastModified() > maxAgeMillis) {
                stalePartials.add(canonicalPathSafe(file.absolutePath))
                result.add(file)
            }
        }
        for (file in managed) {
            if (!file.isFile || !file.name.endsWith(".pdf.part.meta", ignoreCase = true)) continue
            if (isFileOwnedByActiveDownload(file, activeIds)) continue
            val partial = File(file.parentFile, file.name.removeSuffix(".meta"))
            val partialCanonical = canonicalPathSafe(partial.absolutePath)
            val isPairStale = partialCanonical in stalePartials
            val isOrphanMetaStale = !partial.exists() && (nowMillis - file.lastModified() > maxAgeMillis)
            if (isPairStale || isOrphanMetaStale) {
                result.add(file)
            }
        }
        return result
    }

    /**
     * Safely deletes abandoned completed orphan `.pdf` files, and optionally `.corrupt-*`
     * backups (ONLY when [includeCorruptBackups] is explicitly true) or stale inactive
     * resumable `.pdf.part`/`.pdf.part.meta` files (ONLY when [includeStalePartials] is
     * explicitly true). Re-checks protection inside a shared lock immediately before
     * deleting each file so concurrently started downloads or newly tracked files are
     * never deleted.
     */
    fun deleteOrphanedBookFilesDetailed(
        trackedPaths: Set<String>,
        activeWorkBookIds: Set<String> = emptySet(),
        includeCorruptBackups: Boolean = false,
        includeStalePartials: Boolean = false,
        stalePartialMaxAgeMillis: Long = DEFAULT_STALE_PARTIAL_MAX_AGE_MS,
        nowMillis: Long = System.currentTimeMillis(),
        isPathProtectedNow: (File) -> Boolean = { false },
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): OrphanCleanupReport {
        val deletedPaths = mutableListOf<String>()
        val keptItems = mutableListOf<KeptDiskFile>()
        val failedPaths = mutableListOf<String>()
        var reclaimed = 0L

        synchronized(cleanupLock) {
            val staleAllowedPaths = if (includeStalePartials) {
                listStaleResumablePartials(
                    maxAgeMillis = stalePartialMaxAgeMillis,
                    activeWorkBookIds = activeWorkBookIds,
                    nowMillis = nowMillis
                ).mapTo(mutableSetOf()) { canonicalPathSafe(it.absolutePath) }
            } else {
                emptySet()
            }
            val classified = classifyUnlinkedBookFiles(trackedPaths, activeWorkBookIds)
            for (item in classified) {
                val file = item.file
                val canonical = canonicalPathSafe(file.absolutePath)
                val deletableCategory = when (item.category) {
                    DiskFileCategory.ORPHAN_COMPLETED_PDF -> true
                    DiskFileCategory.CORRUPT_BACKUP -> includeCorruptBackups
                    DiskFileCategory.RESUMABLE_PARTIAL -> includeStalePartials && canonical in staleAllowedPaths
                    else -> false
                }
                if (!deletableCategory) {
                    keptItems.add(KeptDiskFile(file.absolutePath, item.category, item.reason))
                    continue
                }
                val liveActiveIds = normalizedActiveIds(activeWorkBookIds)
                if (isFileOwnedByActiveDownload(file, liveActiveIds)) {
                    keptItems.add(KeptDiskFile(file.absolutePath, DiskFileCategory.ACTIVE_DOWNLOAD, "started_during_cleanup"))
                    continue
                }
                if (runCatching { isPathProtectedNow(file) }.getOrDefault(true)) {
                    keptItems.add(KeptDiskFile(file.absolutePath, DiskFileCategory.TRACKED, "protected_by_recheck"))
                    continue
                }
                val size = if (file.exists()) file.length() else 0L
                val removed = runCatching { fileDeleter(file) }.getOrDefault(false)
                if (!removed && file.exists()) {
                    failedPaths.add(file.absolutePath)
                } else {
                    deletedPaths.add(file.absolutePath)
                    reclaimed += size
                }
            }
            val root = rootBooksDir()
            root.listFiles()?.forEach { child ->
                if (child.isDirectory && child.listFiles().isNullOrEmpty()) {
                    runCatching { child.delete() }
                }
            }
        }
        return OrphanCleanupReport(
            deletedFiles = deletedPaths.size,
            failedFiles = failedPaths.size,
            keptFiles = keptItems.size,
            reclaimedBytes = reclaimed,
            deletedPaths = deletedPaths,
            keptItems = keptItems,
            failedPaths = failedPaths
        )
    }

    /**
     * Explicit user-confirmed cleanup for stale inactive `.pdf.part` and `.pdf.part.meta`
     * files older than [maxAgeMillis]. Active downloads, tracked books, and corrupt backups
     * are preserved untouched.
     */
    fun deleteStalePartialDownloadsDetailed(
        trackedPaths: Set<String>,
        activeWorkBookIds: Set<String> = emptySet(),
        maxAgeMillis: Long = DEFAULT_STALE_PARTIAL_MAX_AGE_MS,
        nowMillis: Long = System.currentTimeMillis(),
        isPathProtectedNow: (File) -> Boolean = { false },
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): OrphanCleanupReport {
        val deletedPaths = mutableListOf<String>()
        val keptItems = mutableListOf<KeptDiskFile>()
        val failedPaths = mutableListOf<String>()
        var reclaimed = 0L

        synchronized(cleanupLock) {
            val staleAllowedPaths = listStaleResumablePartials(
                maxAgeMillis = maxAgeMillis,
                activeWorkBookIds = activeWorkBookIds,
                nowMillis = nowMillis
            ).mapTo(mutableSetOf()) { canonicalPathSafe(it.absolutePath) }

            val classified = classifyUnlinkedBookFiles(trackedPaths, activeWorkBookIds)
            for (item in classified) {
                val file = item.file
                val canonical = canonicalPathSafe(file.absolutePath)
                val isSelectedStale = item.category == DiskFileCategory.RESUMABLE_PARTIAL && canonical in staleAllowedPaths
                if (!isSelectedStale) {
                    keptItems.add(KeptDiskFile(file.absolutePath, item.category, item.reason))
                    continue
                }
                val liveActiveIds = normalizedActiveIds(activeWorkBookIds)
                if (isFileOwnedByActiveDownload(file, liveActiveIds)) {
                    keptItems.add(KeptDiskFile(file.absolutePath, DiskFileCategory.ACTIVE_DOWNLOAD, "started_during_cleanup"))
                    continue
                }
                if (runCatching { isPathProtectedNow(file) }.getOrDefault(true)) {
                    keptItems.add(KeptDiskFile(file.absolutePath, DiskFileCategory.TRACKED, "protected_by_recheck"))
                    continue
                }
                val size = if (file.exists()) file.length() else 0L
                val removed = runCatching { fileDeleter(file) }.getOrDefault(false)
                if (!removed && file.exists()) {
                    failedPaths.add(file.absolutePath)
                } else {
                    deletedPaths.add(file.absolutePath)
                    reclaimed += size
                }
            }
            val root = rootBooksDir()
            root.listFiles()?.forEach { child ->
                if (child.isDirectory && child.listFiles().isNullOrEmpty()) {
                    runCatching { child.delete() }
                }
            }
        }
        return OrphanCleanupReport(
            deletedFiles = deletedPaths.size,
            failedFiles = failedPaths.size,
            keptFiles = keptItems.size,
            reclaimedBytes = reclaimed,
            deletedPaths = deletedPaths,
            keptItems = keptItems,
            failedPaths = failedPaths
        )
    }

    fun deleteOrphanedBookFiles(
        trackedPaths: Set<String>,
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): OrphanCleanupOutcome {
        val report = deleteOrphanedBookFilesDetailed(
            trackedPaths = trackedPaths,
            fileDeleter = fileDeleter
        )
        return OrphanCleanupOutcome(
            deletedFiles = report.deletedFiles,
            failedFiles = report.failedFiles,
            reclaimedBytes = report.reclaimedBytes
        )
    }

    /**
     * Optional manual LRU cleanup of unpinned PDF files only.
     * Never deletes pinned editions or any Room reading record/note.
     */
    fun cleanupUnpinnedBooksLru(pinnedEditionIds: Set<String>, maxBytesToKeep: Long): Int {
        val safePinned = pinnedEditionIds.mapTo(mutableSetOf()) { PdfUrlSecurityPolicy.sanitizeEditionFolderName(it) }
        val dir = rootBooksDir()
        val unpinnedDirs = dir.listFiles()?.filter {
            it.isDirectory && it.name !in safePinned && File(it, "book.pdf").exists()
        }?.sortedBy { File(it, "book.pdf").lastModified() }.orEmpty()

        var currentTotal = getTotalBooksStorageBytes()
        var removed = 0
        for (folder in unpinnedDirs) {
            if (currentTotal <= maxBytesToKeep) break
            val folderBytes = folder.listFiles()?.sumOf { it.length() } ?: 0L
            if (currentBookId != null && PdfUrlSecurityPolicy.sanitizeEditionFolderName(currentBookId!!) == folder.name) {
                continue
            }
            if (folder.deleteRecursively()) {
                currentTotal -= folderBytes
                removed++
            }
        }
        return removed
    }

    /**
     * Cleans legacy cache `temp_*.pdf` files older than 24h while preserving ALL resumable
     * `.pdf.part` and `.pdf.part.meta` files and `.corrupt-*` backups by default regardless
     * of age. Stale partial cleanup MUST be invoked explicitly via
     * [deleteStalePartialDownloadsDetailed] or `deleteOrphanedBookFilesDetailed(includeStalePartials = true)`
     * after user confirmation.
     */
    fun cleanupOrphanedDownloadFiles(maxAgeMillis: Long = DEFAULT_STALE_PARTIAL_MAX_AGE_MS): Int {
        val now = System.currentTimeMillis()
        var removed = 0
        synchronized(cleanupLock) {
            // Only remove expired legacy temp files from cacheDir; preserve all managed
            // resumable `.pdf.part`, `.pdf.part.meta`, and `.corrupt-*` artifacts by default.
            context.cacheDir.listFiles()?.filter {
                it.isFile && it.name.startsWith("temp_") && it.name.endsWith(".pdf") &&
                    now - it.lastModified() > 24L * 60 * 60 * 1000
            }?.forEach { if (it.delete()) removed++ }
        }
        return removed
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return AppLocaleManager.str(R.string.pdf_size_zero, "0 بايت")
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> AppLocaleManager.str(R.string.pdf_size_gb, "%1$.2f غيغابايت", gb)
            mb >= 1.0 -> AppLocaleManager.str(R.string.pdf_size_mb, "%1$.1f ميغابايت", mb)
            kb >= 1.0 -> AppLocaleManager.str(R.string.pdf_size_kb, "%1$.0f كيلوبايت", kb)
            else -> AppLocaleManager.str(R.string.pdf_size_bytes, "%1\$d بايت", bytes)
        }
    }

    private fun executeTrustedGetWithRedirects(
        initialUrl: String,
        existingBytes: Long,
        validator: String?
    ): Response {
        var currentUrl = initialUrl.trim()
        for (hop in 0..MAX_REDIRECTS) {
            if (!PdfUrlSecurityPolicy.isTrustedDownloadUrl(currentUrl)) {
                throw SecurityException(
                    AppLocaleManager.str(R.string.pdf_err_untrusted_url, "رابط الكتاب غير موثوق أو محظور أمنياً")
                )
            }
            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "Tanweer-Android-App")
            if (existingBytes > 0L && !validator.isNullOrBlank()) {
                requestBuilder.header("Range", "bytes=$existingBytes-")
                requestBuilder.header("If-Range", validator)
            }
            val response = client.newCall(requestBuilder.build()).execute()
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")?.trim()
                response.close()
                if (location.isNullOrBlank()) {
                    throw IOException(AppLocaleManager.str(R.string.pdf_err_untrusted_url, "رابط الكتاب غير موثوق أو محظور أمنياً"))
                }
                val resolved = try {
                    URI(currentUrl).resolve(location).toString()
                } catch (_: Exception) {
                    throw SecurityException(AppLocaleManager.str(R.string.pdf_err_untrusted_url, "رابط الكتاب غير موثوق أو محظور أمنياً"))
                }
                currentUrl = resolved
                continue
            }
            return response
        }
        throw IOException(AppLocaleManager.str(R.string.pdf_err_untrusted_url, "رابط الكتاب غير موثوق أو محظور أمنياً"))
    }

    fun computeSha256(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        null
    }

    private fun verifyFileIntegrity(
        file: File,
        expectedSha256: String?,
        expectedSizeBytes: Long
    ): Int {
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            throw IOException(
                AppLocaleManager.str(R.string.pdf_err_size_mismatch, "حجم ملف الكتاب المستلم لا يطابق الحجم المتوقع")
            )
        }
        val cleanSha = PdfUrlSecurityPolicy.normalizeSha256(expectedSha256)
        if (cleanSha != null) {
            val actualSha = computeSha256(file)
            if (actualSha == null || !actualSha.equals(cleanSha, ignoreCase = true)) {
                throw IOException(
                    AppLocaleManager.str(R.string.pdf_err_sha256_mismatch, "فشل التحقق من سلامة ملف الكتاب (SHA-256 غير مطابق)")
                )
            }
        }
        return verifyPdfFile(file)
    }

    fun downloadAndOpenBook(bookId: String, downloadUrl: String): Flow<PdfDownloadState> =
        downloadAndOpenBook(
            bookId = bookId,
            downloadUrl = downloadUrl,
            expectedSha256 = null,
            expectedSizeBytes = 0L,
            bypassNetworkPolicy = false
        )

    fun downloadAndOpenBook(
        bookId: String,
        downloadUrl: String,
        expectedSha256: String? = null,
        expectedSizeBytes: Long = 0L,
        bypassNetworkPolicy: Boolean = false
    ): Flow<PdfDownloadState> = flow {
        mutexFor(PdfUrlSecurityPolicy.sanitizeEditionFolderName(bookId)).withLock {
            val targetFile = getCachedFile(bookId)
            targetFile.parentFile?.mkdirs()
            val partialFile = File(targetFile.parentFile, targetFile.name + ".part")
            val validatorFile = File(targetFile.parentFile, targetFile.name + ".part.meta")
            val trackedDownloadPaths = listOf(targetFile.absolutePath, partialFile.absolutePath, validatorFile.absolutePath)
            markDownloadActive(bookId, trackedDownloadPaths)
            try {
                cleanupOrphanedDownloadFiles()

            if (targetFile.exists() && targetFile.length() > 1024) {
                try {
                    val pages = verifyFileIntegrity(targetFile, expectedSha256, expectedSizeBytes)
                    val openedPages = initRenderer(bookId, targetFile)
                    emit(PdfDownloadState.Ready(targetFile, if (openedPages > 0) openedPages else pages))
                    return@flow
                } catch (error: Exception) {
                    Log.w("PdfBookManager", "Cached PDF failed integrity check; preserving it while downloading a replacement", error)
                }
            }

            // Optional SHA-256 binary dedup reuse (copies verified file into isolated edition folder).
            if (!expectedSha256.isNullOrBlank()) {
                val matching = findVerifiedFileBySha256(expectedSha256, targetFile.absolutePath)
                if (matching != null) {
                    try {
                        matching.copyTo(partialFile, overwrite = true)
                        val pages = verifyFileIntegrity(partialFile, expectedSha256, expectedSizeBytes)
                        if (currentBookId == bookId) closeRenderer()
                        promoteVerifiedPdf(partialFile, targetFile)
                        validatorFile.delete()
                        val openedPages = initRenderer(bookId, targetFile)
                        emit(PdfDownloadState.Ready(targetFile, if (openedPages > 0) openedPages else pages))
                        return@flow
                    } catch (e: Exception) {
                        partialFile.delete()
                        Log.d("PdfBookManager", "SHA-256 dedup reuse skipped: ${e.message}")
                    }
                }
            }

            // A complete partial left by process death can be promoted without downloading it again.
            if (partialFile.exists() && partialFile.length() > 1024 && hasPdfSignature(partialFile)) {
                try {
                    val pages = verifyFileIntegrity(partialFile, expectedSha256, expectedSizeBytes)
                    if (currentBookId == bookId) closeRenderer()
                    promoteVerifiedPdf(partialFile, targetFile)
                    validatorFile.delete()
                    val openedPages = initRenderer(bookId, targetFile)
                    emit(PdfDownloadState.Ready(targetFile, if (openedPages > 0) openedPages else pages))
                    return@flow
                } catch (error: Exception) {
                    Log.d("PdfBookManager", "Partial PDF is not complete yet; continuing with a safe resume", error)
                }
            }

            if (!PdfUrlSecurityPolicy.isTrustedDownloadUrl(downloadUrl)) {
                emit(PdfDownloadState.Error(AppLocaleManager.str(R.string.pdf_err_untrusted_url, "رابط الكتاب غير موثوق أو محظور أمنياً")))
                return@flow
            }

            if (!bypassNetworkPolicy && !canDownloadOnCurrentNetwork()) {
                emit(PdfDownloadState.Error(AppLocaleManager.str(R.string.pdf_err_cellular_blocked, "التنزيل متوقف لأنك فعّلت وضع Wi-Fi فقط. غيّر الإعداد من مدير التخزين للمتابعة.")))
                return@flow
            }

            var validator = if (validatorFile.exists()) {
                validatorFile.readText().trim().takeIf { it.isNotBlank() }
            } else null
            var existingBytes = if (partialFile.exists()) partialFile.length() else 0L
            if (!shouldResumePdfPartial(existingBytes, validator)) {
                if (partialFile.exists()) partialFile.delete()
                validatorFile.delete()
                existingBytes = 0L
                validator = null
            }

            emit(PdfDownloadState.Downloading(0f, existingBytes, expectedSizeBytes))
            globalDownloadSemaphore.withPermit {
                try {
                    executeTrustedGetWithRedirects(downloadUrl, existingBytes, validator).use { response ->
                        val body = response.body ?: throw IOException(
                            AppLocaleManager.str(R.string.pdf_err_no_body, "الخادم لم يرسل ملف الكتاب")
                        )
                        if (response.code == 416 && existingBytes > 0L) {
                            partialFile.delete()
                            validatorFile.delete()
                            throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_range_expired, "انتهت صلاحية جزء التنزيل السابق؛ أعد المحاولة لبدء تنزيل جديد")
                            )
                        }
                        if (!response.isSuccessful) {
                            throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_http_code, "فشل تحميل ملف الكتاب من الخادم (رمز الخطأ: %1\$d)", response.code)
                            )
                        }

                        val contentRangeStart = parsePdfContentRangeStart(response.header("Content-Range"))
                        val appendOffset = pdfResponseAppendOffset(existingBytes, response.code, contentRangeStart)
                            ?: throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_range_mismatch, "استجابة استكمال تنزيل الكتاب غير متوافقة؛ أعد المحاولة")
                            )
                        val append = appendOffset > 0L

                        val responseValidator = response.header("ETag")
                            ?.takeIf { it.isNotBlank() && !it.startsWith("W/", ignoreCase = true) }
                            ?: response.header("Last-Modified")?.takeIf { it.isNotBlank() }
                        if (append && responseValidator != validator) {
                            partialFile.delete()
                            validatorFile.delete()
                            throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_etag_mismatch, "تعذر التحقق من تطابق نسخة الكتاب المستكملة؛ أعد التنزيل من البداية")
                            )
                        }

                        if (!append && partialFile.exists() && !partialFile.delete()) {
                            throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_restart_failed, "تعذر إعادة بدء تنزيل الكتاب")
                            )
                        }

                        if (responseValidator != null) {
                            FileOutputStream(validatorFile, false).use { metadata ->
                                metadata.write(responseValidator.toByteArray(Charsets.UTF_8))
                                metadata.fd.sync()
                            }
                        } else {
                            validatorFile.delete()
                        }

                        val remainingBytes = body.contentLength()
                        val totalBytes = if (remainingBytes >= 0L) appendOffset + remainingBytes else expectedSizeBytes
                        val parentPath = partialFile.parentFile?.absolutePath
                            ?: throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_invalid_path, "مسار تخزين الكتاب غير صالح")
                            )
                        if (remainingBytes >= 0L && StatFs(parentPath).availableBytes < remainingBytes) {
                            throw IOException(
                                AppLocaleManager.str(R.string.pdf_err_no_space, "المساحة المتاحة لا تكفي لتنزيل الكتاب")
                            )
                        }

                        var downloadedBytes = appendOffset
                        var lastEmitTime = 0L
                        FileOutputStream(partialFile, append).use { output ->
                            body.byteStream().use { input ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    val bytesRead = input.read(buffer)
                                    if (bytesRead == -1) break
                                    if (StatFs(parentPath).availableBytes < bytesRead) {
                                        throw IOException(
                                            AppLocaleManager.str(R.string.pdf_err_space_exhausted, "نفدت مساحة التخزين أثناء تنزيل الكتاب")
                                        )
                                    }
                                    output.write(buffer, 0, bytesRead)
                                    downloadedBytes += bytesRead
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmitTime > 100L ||
                                        (totalBytes > 0L && downloadedBytes >= totalBytes)
                                    ) {
                                        lastEmitTime = now
                                        val progress = if (totalBytes > 0L) {
                                            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                        } else 0f
                                        emit(PdfDownloadState.Downloading(progress, downloadedBytes, totalBytes))
                                    }
                                }
                            }
                            output.fd.sync()
                        }
                    }

                    if (!partialFile.exists() || partialFile.length() <= 1024 || !hasPdfSignature(partialFile)) {
                        preserveDamagedArtifact(partialFile)
                        validatorFile.delete()
                        throw IOException(
                            AppLocaleManager.str(R.string.pdf_err_invalid_pdf, "الملف المستلم ليس ملف PDF صالحاً أو أنه غير مكتمل")
                        )
                    }

                    val pages = verifyFileIntegrity(partialFile, expectedSha256, expectedSizeBytes)
                    if (currentBookId == bookId) closeRenderer()
                    promoteVerifiedPdf(partialFile, targetFile)
                    validatorFile.delete()
                    val openedPages = initRenderer(bookId, targetFile)
                    emit(PdfDownloadState.Ready(targetFile, if (openedPages > 0) openedPages else pages))
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.e("PdfBookManager", "Error downloading book PDF", error)
                    emit(PdfDownloadState.Error(error.message ?: AppLocaleManager.str(R.string.pdf_err_unexpected, "حدث خطأ غير متوقع أثناء تحميل الكتاب")))
                }
            }
            } finally {
                unmarkDownloadActive(bookId, trackedDownloadPaths)
            }
        }
    }.flowOn(Dispatchers.IO)


    private fun hasPdfSignature(file: File): Boolean {
        if (!file.exists() || file.length() < 5L) return false
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(1024)
                val count = input.read(header)
                count > 0 && String(header, 0, count, Charsets.ISO_8859_1).contains("%PDF-")
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun verifyPdfFile(file: File): Int {
        if (file.length() <= 1024L || !hasPdfSignature(file)) {
            throw IOException(AppLocaleManager.str(R.string.pdf_err_corrupt, "ملف PDF تالف أو غير مكتمل"))
        }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = PdfRenderer(descriptor)
            try {
                if (renderer.pageCount <= 0) {
                    throw IOException(AppLocaleManager.str(R.string.pdf_err_no_pages, "ملف PDF لا يحتوي صفحات"))
                }
                return renderer.pageCount
            } finally {
                renderer.close()
            }
        } finally {
            descriptor.close()
        }
    }

    private fun preserveDamagedArtifact(file: File) {
        if (!file.exists()) return
        val backup = File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis())
        if (!file.renameTo(backup)) {
            Log.w("PdfBookManager", "Could not preserve damaged PDF artifact: " + file.name)
        }
    }

    private fun promoteVerifiedPdf(partial: File, target: File) {
        var damagedBackup: File? = null
        if (target.exists()) {
            damagedBackup = File(target.parentFile, target.name + ".corrupt-" + System.currentTimeMillis())
            if (!target.renameTo(damagedBackup)) {
                throw IOException(
                    AppLocaleManager.str(R.string.pdf_err_backup_failed, "تعذر حفظ نسخة الكتاب السابقة قبل الاستبدال")
                )
            }
        }
        if (!partial.renameTo(target)) {
            damagedBackup?.let { it.renameTo(target) }
            throw IOException(
                AppLocaleManager.str(R.string.pdf_err_move_failed, "تعذر نقل ملف PDF المكتمل إلى التخزين الدائم")
            )
        }
    }

    @Synchronized
    private fun initRenderer(bookId: String, file: File): Int {
        if (currentBookId == bookId && currentRenderer != null) {
            return pageCount
        }

        closeRenderer()

        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(pfd)
        } catch (error: Exception) {
            pfd.close()
            throw error
        }
        currentPfd = pfd
        currentRenderer = renderer
        currentBookId = bookId
        pageCount = renderer.pageCount
        return pageCount
    }

    suspend fun renderPage(pageIndex: Int, targetWidth: Int = 1080, targetHeight: Int = 1600): Bitmap? = withContext(Dispatchers.IO) {
        val renderer = currentRenderer ?: return@withContext null
        if (pageIndex < 0 || pageIndex >= pageCount) return@withContext null

        val cacheKey = "${currentBookId}_${pageIndex}_${targetWidth}x${targetHeight}"
        val cached = bitmapCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            return@withContext cached
        }

        try {
            synchronized(renderer) {
                val page = renderer.openPage(pageIndex)
                try {
                    val dimensions = calculatePdfRenderDimensions(
                        sourceWidth = page.width,
                        sourceHeight = page.height,
                        targetWidth = targetWidth,
                        targetHeight = targetHeight
                    )
                    val bitmap = Bitmap.createBitmap(
                        dimensions.width,
                        dimensions.height,
                        Bitmap.Config.ARGB_8888
                    )
                    android.graphics.Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmapCache.put(cacheKey, bitmap)
                    return@withContext bitmap
                } finally {
                    page.close()
                }
            }
        } catch (e: Exception) {
            Log.e("PdfBookManager", "Failed to render page $pageIndex", e)
            return@withContext null
        }
    }

    fun getPageCount(): Int = pageCount

    @Synchronized
    fun closeRenderer() {
        val renderer = currentRenderer
        val descriptor = currentPfd
        try {
            if (renderer != null) {
                synchronized(renderer) {
                    renderer.close()
                    descriptor?.close()
                }
            } else {
                descriptor?.close()
            }
        } catch (e: Exception) {
            Log.w("PdfBookManager", "Error closing renderer", e)
        } finally {
            currentRenderer = null
            currentPfd = null
            currentBookId = null
            pageCount = 0
            bitmapCache.evictAll()
        }
    }
}
