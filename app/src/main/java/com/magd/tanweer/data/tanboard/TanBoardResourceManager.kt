package com.magd.tanweer.data.tanboard

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages TanBoard downloadable resource packs in app-private storage (`filesDir/board-assets/`):
 * - Official manifest fetch & caching with BOM stripping and strict schema/version/SHA-256 checks
 * - Wi-Fi-only default policy with explicit cellular consent override
 * - Per-pack or download-all-offline with total size reporting
 * - HTTP Range resume, bounded retries, pause/resume/cancel, live progress StateFlow
 * - Temp download + SHA-256 verification + atomic versioned activation
 * - Reuses verified unchanged files across versions and retains previous version for rollback
 * - Storage usage calculation & safe cache cleanup (never deletes user boards)
 */
class TanBoardResourceManager(
    context: Context,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val manifestUrl: String = TanBoardPathPolicy.DEFAULT_MANIFEST_URL,
    private val resourceBaseUrl: String = TanBoardPathPolicy.DEFAULT_RESOURCE_BASE_URL,
    private val isNetworkAvailableProvider: (() -> Boolean)? = null,
    private val isUnmeteredWifiProvider: (() -> Boolean)? = null
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val rootDir: File = File(appContext.filesDir, "board-assets").apply { mkdirs() }
    val versionsDir: File = File(rootDir, "versions").apply { mkdirs() }
    val boardCacheDir: File = File(rootDir, "cache").apply { mkdirs() }
    val tempDir: File = File(rootDir, "tmp").apply { mkdirs() }
    private val manifestCacheFile = File(rootDir, "manifest-cache.json")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    @Volatile
    private var activeJob: Job? = null
    @Volatile
    private var currentJobId: String? = null

    private val _progress = MutableStateFlow(TanBoardDownloadProgress())
    val progress: StateFlow<TanBoardDownloadProgress> = _progress.asStateFlow()

    private val _cachedManifest = MutableStateFlow<TanBoardManifest?>(loadCachedManifestInternal())
    val cachedManifest: StateFlow<TanBoardManifest?> = _cachedManifest.asStateFlow()

    private val _prefsFlow = MutableStateFlow(readPrefsInternal())
    val resourcePrefs: StateFlow<TanBoardResourcePrefs> = _prefsFlow.asStateFlow()

    private val _activeVersion = MutableStateFlow(prefs.getString(KEY_ACTIVE_VERSION, null))
    val activeVersion: StateFlow<String?> = _activeVersion.asStateFlow()

    private val _previousVersion = MutableStateFlow(prefs.getString(KEY_PREVIOUS_VERSION, null))
    val previousVersion: StateFlow<String?> = _previousVersion.asStateFlow()

    private val sha256Cache = ConcurrentHashMap<String, String>()

    fun refreshVersionsFromPrefs() {
        _activeVersion.value = prefs.getString(KEY_ACTIVE_VERSION, null)
        _previousVersion.value = prefs.getString(KEY_PREVIOUS_VERSION, null)
        _prefsFlow.value = readPrefsInternal()
    }

    fun readPrefsInternal(): TanBoardResourcePrefs = TanBoardResourcePrefs(
        wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
        cellularConsentGranted = prefs.getBoolean(KEY_CELLULAR_CONSENT, false)
    )

    fun setWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
        _prefsFlow.value = readPrefsInternal()
    }

    fun setCellularConsentGranted(granted: Boolean) {
        prefs.edit().putBoolean(KEY_CELLULAR_CONSENT, granted).apply()
        _prefsFlow.value = readPrefsInternal()
    }

    fun getPausedPackId(): String? =
        prefs.getString(KEY_PAUSED_PACK_ID, null)?.takeIf { it.isNotBlank() }

    fun setPausedPackId(packId: String?) {
        val clean = packId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            prefs.edit().remove(KEY_PAUSED_PACK_ID).apply()
        } else {
            prefs.edit().putString(KEY_PAUSED_PACK_ID, clean).apply()
        }
    }

    fun isOnline(): Boolean {
        isNetworkAvailableProvider?.let { return it() }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isUnmeteredWifi(): Boolean {
        isUnmeteredWifiProvider?.let { return it() }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return isWifiOrEthernet && notMetered
    }

    fun canDownloadNow(allowCellularThisTime: Boolean = false): TanBoardDownloadStatus? {
        if (!isOnline()) return TanBoardDownloadStatus.WAITING_FOR_WIFI
        val pref = readPrefsInternal()
        if (pref.wifiOnly && !isUnmeteredWifi()) {
            return if (pref.cellularConsentGranted || allowCellularThisTime) {
                null
            } else {
                TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED
            }
        }
        return null
    }

    fun getCachedManifestRaw(): String =
        _cachedManifest.value?.rawJson
            ?: runCatching { if (manifestCacheFile.isFile) manifestCacheFile.readText(Charsets.UTF_8) else "" }
                .getOrDefault("")

    fun acceptManifest(rawJson: String): Result<TanBoardManifest> = runCatching {
        val parsed = TanBoardManifestParser.parse(rawJson)
        val part = File(tempDir, "manifest-cache.json.part")
        part.parentFile?.mkdirs()
        part.writeText(parsed.rawJson, Charsets.UTF_8)
        if (!part.renameTo(manifestCacheFile)) {
            manifestCacheFile.writeText(parsed.rawJson, Charsets.UTF_8)
            part.delete()
        }
        _cachedManifest.value = parsed
        parsed
    }

    suspend fun refreshManifest(forceRemote: Boolean = true): Result<TanBoardManifest> = withContext(Dispatchers.IO) {
        val existing = _cachedManifest.value
        if (!forceRemote && existing != null) return@withContext Result.success(existing)
        if (!isOnline()) {
            return@withContext if (existing != null) Result.success(existing)
            else Result.failure(IOException("Offline and no cached TanBoard manifest available"))
        }
        runCatching {
            val request = Request.Builder()
                .url(manifestUrl)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Manifest request failed: HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty manifest response")
                val raw = body.string()
                acceptManifest(raw).getOrThrow()
            }
        }.recoverCatching { err ->
            existing ?: throw err
        }
    }

    private fun loadCachedManifestInternal(): TanBoardManifest? {
        if (!manifestCacheFile.isFile) return null
        return runCatching {
            TanBoardManifestParser.parse(manifestCacheFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    fun getActiveVersionDir(): File? {
        val ver = _activeVersion.value ?: return null
        if (!TanBoardPathPolicy.isSafeVersion(ver)) return null
        return File(versionsDir, ver).takeIf { it.isDirectory }
    }

    /**
     * Resolves a verified installed file inside the active private-storage version.
     * Rejects `.part` files and verifies manifest + size + SHA-256 when a manifest entry exists.
     */
    fun resolveInstalledFile(relativePath: String): File? {
        val normalized = TanBoardPathPolicy.normalizeRelativePath(relativePath) ?: return null
        if (normalized.endsWith(".part", ignoreCase = true)) return null
        val activeDir = getActiveVersionDir() ?: return null
        val candidate = TanBoardPathPolicy.resolveConfinedFile(activeDir, normalized) ?: return null
        if (!candidate.isFile || candidate.length() <= 0L) return null
        val manifestEntry = _cachedManifest.value?.files?.firstOrNull { it.path == normalized }
        if (manifestEntry != null) {
            return candidate.takeIf {
                isInstalledFileVerified(activeDir, manifestEntry.path, manifestEntry.sizeBytes, manifestEntry.sha256)
            }
        }
        return candidate
    }

    /**
     * Strictly resolves a private-storage file for WebView/JS serving.
     * Requires a matching cached manifest entry AND passing exact size + SHA-256 verification.
     * Never returns `.part`, staging, or unverified files.
     */
    fun resolveVerifiedInstalledFile(relativePath: String): File? {
        val normalized = TanBoardPathPolicy.normalizeRelativePath(relativePath) ?: return null
        if (normalized.endsWith(".part", ignoreCase = true)) return null
        val manifestEntry = _cachedManifest.value?.files?.firstOrNull { it.path == normalized } ?: return null
        val activeDir = getActiveVersionDir() ?: return null
        val candidate = TanBoardPathPolicy.resolveConfinedFile(activeDir, normalized) ?: return null
        return candidate.takeIf {
            isInstalledFileVerified(activeDir, manifestEntry.path, manifestEntry.sizeBytes, manifestEntry.sha256)
        }
    }

    /**
     * Classifies a board resource path into a precise status so the UI never labels
     * corrupt, missing, or invalid URLs as "needs download".
     */
    fun classifyResourceStatus(relativePath: String): String {
        val raw = relativePath.trim()
        val json = JSONObject()
        if (raw.isEmpty() || raw.contains("://") && !raw.startsWith("https://${TanBoardPathPolicy.LOCAL_HOST}/")) {
            return json
                .put("status", "INVALID_URL")
                .put("packId", "")
                .put("isInstalled", false)
                .put("reason", "external_or_empty")
                .toString()
        }
        val stripped = raw
            .removePrefix("https://${TanBoardPathPolicy.LOCAL_HOST}/board/")
            .removePrefix("https://${TanBoardPathPolicy.LOCAL_HOST}/")
            .substringBefore("?")
            .substringBefore("#")
        val normalized = TanBoardPathPolicy.normalizeRelativePath(stripped)
            ?: return json
                .put("status", "INVALID_URL")
                .put("packId", "")
                .put("isInstalled", false)
                .put("reason", "path_rejected")
                .toString()

        val manifestEntry = _cachedManifest.value?.files?.firstOrNull { it.path == normalized }
            ?: return json
                .put("status", "UNKNOWN")
                .put("packId", "")
                .put("isInstalled", false)
                .put("reason", "not_in_manifest")
                .toString()

        val packId = manifestEntry.packId.id
        val activeDir = getActiveVersionDir()
        if (activeDir == null) {
            return json
                .put("status", "UNINSTALLED_PACK")
                .put("packId", packId)
                .put("isInstalled", false)
                .put("reason", "no_active_version")
                .toString()
        }
        val candidate = TanBoardPathPolicy.resolveConfinedFile(activeDir, manifestEntry.path)
        if (candidate == null || !candidate.isFile) {
            val packSummary = getPackSummaries().firstOrNull { it.packId == manifestEntry.packId }
            val status = if (packSummary != null && !packSummary.isInstalled) "UNINSTALLED_PACK" else "MISSING_FILE"
            return json
                .put("status", status)
                .put("packId", packId)
                .put("isInstalled", false)
                .put("reason", if (status == "UNINSTALLED_PACK") "pack_not_installed" else "file_absent")
                .toString()
        }
        val verified = isInstalledFileVerified(activeDir, manifestEntry.path, manifestEntry.sizeBytes, manifestEntry.sha256)
        return if (verified) {
            json
                .put("status", "INSTALLED")
                .put("packId", packId)
                .put("isInstalled", true)
                .put("reason", "verified")
                .toString()
        } else {
            json
                .put("status", "CORRUPT_FILE")
                .put("packId", packId)
                .put("isInstalled", false)
                .put("reason", "hash_or_size_mismatch")
                .toString()
        }
    }

    private fun isInstalledFileVerified(activeDir: File?, relativePath: String, expectedSize: Long, expectedSha256: String): Boolean {
        if (activeDir == null) return false
        val local = TanBoardPathPolicy.resolveConfinedFile(activeDir, relativePath) ?: return false
        if (!local.isFile || local.length() != expectedSize) return false
        val cacheKey = "${local.canonicalPath}|${local.length()}|${local.lastModified()}"
        val cached = sha256Cache[cacheKey]
        val actualHash = if (cached != null) {
            cached
        } else {
            val computed = runCatching { sha256Hex(local) }.getOrNull() ?: return false
            if (sha256Cache.size > 512) sha256Cache.clear()
            sha256Cache[cacheKey] = computed
            computed
        }
        return actualHash == expectedSha256.lowercase(Locale.ROOT)
    }

    /**
     * Returns all manifest entries marked `required` (or under `assets/quran`)
     * that are not yet installed and SHA-256 + size verified in the active version directory.
     */
    fun getMissingRequiredFiles(): List<TanBoardManifestFile> {
        val manifest = _cachedManifest.value ?: return emptyList()
        val activeDir = getActiveVersionDir()
        return manifest.files
            .filter { it.required || it.packId == TanBoardPackId.CORE }
            .filter { entry ->
                !isInstalledFileVerified(activeDir, entry.path, entry.sizeBytes, entry.sha256)
            }
    }

    fun getPackSummaries(): List<TanBoardPackInfo> {
        val manifest = _cachedManifest.value ?: return emptyList()
        val activeDir = getActiveVersionDir()
        return manifest.files
            .groupBy { it.packId }
            .entries
            .sortedBy { it.key.ordinal }
            .map { (packId, files) ->
                var totalBytes = 0L
                var installedBytes = 0L
                var installedCount = 0
                for (f in files) {
                    totalBytes += f.sizeBytes
                    if (isInstalledFileVerified(activeDir, f.path, f.sizeBytes, f.sha256)) {
                        installedBytes += f.sizeBytes
                        installedCount++
                    }
                }
                TanBoardPackInfo(
                    packId = packId,
                    totalSizeBytes = totalBytes,
                    fileCount = files.size,
                    installedSizeBytes = installedBytes,
                    installedFileCount = installedCount,
                    isInstalled = installedCount == files.size && files.isNotEmpty(),
                    isRequired = packId.isRequired || files.any { it.required }
                )
            }
    }

    fun getInstalledPacksJson(): String {
        val array = JSONArray()
        for (info in getPackSummaries()) {
            array.put(
                JSONObject()
                    .put("packId", info.packId.id)
                    .put("totalSizeBytes", info.totalSizeBytes)
                    .put("fileCount", info.fileCount)
                    .put("installedSizeBytes", info.installedSizeBytes)
                    .put("installedFileCount", info.installedFileCount)
                    .put("isInstalled", info.isInstalled)
                    .put("isRequired", info.isRequired)
            )
        }
        return array.toString()
    }

    /**
     * Starts (or reuses an active) idempotent pack download job.
     * Passing `packId = null` or `"all"` downloads all files for full offline usage.
     */
    @Deprecated("Use TanBoardResourceWorker.enqueueDownloadResult so downloads run exclusively through WorkManager.")
    fun startDownload(
        packIdFilter: String? = null,
        allowCellularThisTime: Boolean = false
    ): String {
        val normalizedPack = packIdFilter?.trim()?.lowercase(Locale.ROOT)?.takeIf {
            it.isNotEmpty() && it != "all" && it != TanBoardManifestParser.EXPECTED_PACK_ID
        }
        activeJob?.let { job ->
            if (job.isActive && currentJobId != null) {
                return currentJobId!!
            }
        }
        pauseRequested.set(false)
        cancelRequested.set(false)
        val jobId = "tb-sync-${normalizedPack ?: "all"}-${UUID.randomUUID().toString().take(8)}"
        currentJobId = jobId

        activeJob = scope.launch {
            downloadPackBlocking(
                packIdFilter = normalizedPack,
                allowCellularThisTime = allowCellularThisTime
            )
        }
        return jobId
    }

    fun pauseDownload() {
        pauseRequested.set(true)
        _progress.value = _progress.value.copy(status = TanBoardDownloadStatus.PAUSED)
    }

    fun cancelDownload() {
        cancelRequested.set(true)
        activeJob?.cancel()
        _progress.value = _progress.value.copy(
            status = TanBoardDownloadStatus.CANCELLED,
            currentFile = null
        )
    }

    suspend fun downloadPackBlocking(
        packIdFilter: String? = null,
        allowCellularThisTime: Boolean = false,
        onProgressUpdate: (TanBoardDownloadProgress) -> Unit = {}
    ): Result<String> = GLOBAL_OP_LOCK.withLock {
        operationMutex.withLock {
            withContext(Dispatchers.IO) {
            pauseRequested.set(false)
            cancelRequested.set(false)

            fun publish(p: TanBoardDownloadProgress) {
                _progress.value = p
                onProgressUpdate(p)
            }

            val networkBlock = canDownloadNow(allowCellularThisTime)
            if (networkBlock != null) {
                publish(
                    TanBoardDownloadProgress(
                        status = networkBlock,
                        activePackId = packIdFilter ?: "all"
                    )
                )
                return@withContext Result.failure(IOException("Download blocked by network policy: $networkBlock"))
            }

            publish(
                TanBoardDownloadProgress(
                    status = TanBoardDownloadStatus.CHECKING,
                    activePackId = packIdFilter ?: "all"
                )
            )

            val manifest = refreshManifest(forceRemote = true).getOrElse { err ->
                publish(
                    _progress.value.copy(
                        status = TanBoardDownloadStatus.FAILED,
                        errorMessage = err.message
                    )
                )
                return@withContext Result.failure(err)
            }

            val selectedFiles = if (packIdFilter == null) {
                manifest.files
            } else {
                val targetPack = TanBoardPackId.fromId(packIdFilter)
                manifest.files.filter { it.packId == targetPack || it.required }
            }
            if (selectedFiles.isEmpty()) {
                val err = IllegalArgumentException("No files found for pack: $packIdFilter")
                publish(_progress.value.copy(status = TanBoardDownloadStatus.FAILED, errorMessage = err.message))
                return@withContext Result.failure(err)
            }

            val totalBytes = selectedFiles.sumOf { it.sizeBytes }
            val packKey = (packIdFilter?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "all" } ?: "all")
                .replace(Regex("[^a-z0-9_-]"), "_")
            val stagingDir = File(tempDir, "stage-${manifest.version}-$packKey")
            stagingDir.mkdirs()

            val activeDir = getActiveVersionDir()
            var downloadedBytes = 0L
            var completedFiles = 0

            publish(
                TanBoardDownloadProgress(
                    status = TanBoardDownloadStatus.DOWNLOADING,
                    activePackId = packIdFilter ?: "all",
                    targetVersion = manifest.version,
                    totalBytes = totalBytes,
                    downloadedBytes = 0L,
                    completedFiles = 0,
                    totalFiles = selectedFiles.size
                )
            )

            try {
                for (entry in selectedFiles) {
                    if (cancelRequested.get() || !isActive) {
                        _progress.value = _progress.value.copy(status = TanBoardDownloadStatus.CANCELLED)
                        return@withContext Result.failure(CancellationException("Download cancelled"))
                    }
                    if (pauseRequested.get()) {
                        _progress.value = _progress.value.copy(status = TanBoardDownloadStatus.PAUSED)
                        return@withContext Result.failure(CancellationException("Download paused"))
                    }

                    val stageFile = TanBoardPathPolicy.resolveConfinedFile(stagingDir, entry.path)
                        ?: throw SecurityException("Unsafe staging path: ${entry.path}")
                    stageFile.parentFile?.mkdirs()

                    // Reuse already verified file from staging or currently active version
                    if (isFileValid(stageFile, entry.sizeBytes, entry.sha256)) {
                        downloadedBytes += entry.sizeBytes
                        completedFiles++
                        emitProgress(entry.path, downloadedBytes, totalBytes, completedFiles, selectedFiles.size, manifest.version, packIdFilter, onProgressUpdate)
                        continue
                    }
                    if (activeDir != null) {
                        val existingActive = TanBoardPathPolicy.resolveConfinedFile(activeDir, entry.path)
                        if (existingActive != null && isFileValid(existingActive, entry.sizeBytes, entry.sha256)) {
                            existingActive.copyTo(stageFile, overwrite = true)
                            downloadedBytes += entry.sizeBytes
                            completedFiles++
                            emitProgress(entry.path, downloadedBytes, totalBytes, completedFiles, selectedFiles.size, manifest.version, packIdFilter, onProgressUpdate)
                            continue
                        }
                    }

                    // Enforce network policy mid-download if user switched off Wi-Fi
                    val midBlock = canDownloadNow(allowCellularThisTime)
                    if (midBlock != null) {
                        _progress.value = _progress.value.copy(status = midBlock, currentFile = entry.path)
                        return@withContext Result.failure(IOException("Network policy changed: $midBlock"))
                    }

                    val remoteUrl = TanBoardPathPolicy.buildEncodedRemoteUrl(resourceBaseUrl, entry.path)
                        ?: throw SecurityException("Failed to build safe URL for ${entry.path}")

                    val partFile = File(stageFile.parentFile, "${stageFile.name}.part")
                    downloadFileWithResumeAndRetry(
                        remoteUrl = remoteUrl,
                        partFile = partFile,
                        expectedSize = entry.sizeBytes,
                        expectedSha256 = entry.sha256,
                        relativePath = entry.path,
                        baseDownloaded = downloadedBytes,
                        totalBytes = totalBytes,
                        completedFiles = completedFiles,
                        totalFiles = selectedFiles.size,
                        version = manifest.version,
                        packIdFilter = packIdFilter,
                        onProgressUpdate = onProgressUpdate
                    )

                    if (stageFile.exists()) stageFile.delete()
                    if (!partFile.renameTo(stageFile)) {
                        partFile.copyTo(stageFile, overwrite = true)
                        partFile.delete()
                    }

                    downloadedBytes += entry.sizeBytes
                    completedFiles++
                    emitProgress(entry.path, downloadedBytes, totalBytes, completedFiles, selectedFiles.size, manifest.version, packIdFilter, onProgressUpdate)
                }

                // Atomic verification & version activation
                publish(
                    _progress.value.copy(
                        status = TanBoardDownloadStatus.VERIFYING,
                        currentFile = null
                    )
                )
                sha256Cache.clear()
                activateStagingVersion(manifest.version, stagingDir, isPartialPack = packIdFilter != null)

                publish(
                    TanBoardDownloadProgress(
                        status = TanBoardDownloadStatus.COMPLETED,
                        activePackId = packIdFilter ?: "all",
                        targetVersion = manifest.version,
                        totalBytes = totalBytes,
                        downloadedBytes = totalBytes,
                        completedFiles = selectedFiles.size,
                        totalFiles = selectedFiles.size
                    )
                )
                Result.success(manifest.version)
            } catch (ce: CancellationException) {
                val nextStatus = if (pauseRequested.get()) TanBoardDownloadStatus.PAUSED else TanBoardDownloadStatus.CANCELLED
                publish(_progress.value.copy(status = nextStatus))
                Result.failure(ce)
            } catch (e: Exception) {
                publish(
                    _progress.value.copy(
                        status = TanBoardDownloadStatus.FAILED,
                        errorMessage = e.message ?: "Download failed"
                    )
                )
                Result.failure(e)
            }
        }
        }
    }

    private suspend fun downloadFileWithResumeAndRetry(
        remoteUrl: String,
        partFile: File,
        expectedSize: Long,
        expectedSha256: String,
        relativePath: String,
        baseDownloaded: Long,
        totalBytes: Long,
        completedFiles: Int,
        totalFiles: Int,
        version: String,
        packIdFilter: String?,
        onProgressUpdate: (TanBoardDownloadProgress) -> Unit = {}
    ) {
        var lastError: Exception? = null
        for (attempt in 0..MAX_RETRIES) {
            if (cancelRequested.get()) throw CancellationException("Cancelled")
            if (pauseRequested.get()) throw CancellationException("Paused")
            try {
                var resumeFrom = if (partFile.isFile) partFile.length() else 0L
                if (resumeFrom > expectedSize) {
                    partFile.delete()
                    resumeFrom = 0L
                }
                val reqBuilder = Request.Builder().url(remoteUrl).get()
                if (resumeFrom > 0L) {
                    reqBuilder.header("Range", "bytes=$resumeFrom-")
                }

                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val append = resumeFrom > 0L && response.code == 206
                    if (response.code == 416) {
                        // Already complete or misaligned range; verify directly
                        if (!isFileValid(partFile, expectedSize, expectedSha256)) {
                            partFile.delete()
                            throw IOException("Range mismatch for $relativePath")
                        }
                        return
                    }
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} downloading $relativePath")
                    }
                    val body = response.body ?: throw IOException("Empty response for $relativePath")
                    if (!append) resumeFrom = 0L
                    var fileBytes = resumeFrom

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, append).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var lastEmit = 0L
                            while (true) {
                                if (cancelRequested.get()) throw CancellationException("Cancelled")
                                if (pauseRequested.get()) throw CancellationException("Paused")
                                val read = input.read(buffer)
                                if (read == -1) break
                                fileBytes += read
                                if (fileBytes > expectedSize + 1024L) {
                                    throw IOException("File exceeded declared size: $relativePath")
                                }
                                output.write(buffer, 0, read)
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 120L) {
                                    lastEmit = now
                                    emitProgress(
                                        relativePath,
                                        (baseDownloaded + fileBytes).coerceAtMost(totalBytes),
                                        totalBytes,
                                        completedFiles,
                                        totalFiles,
                                        version,
                                        packIdFilter,
                                        onProgressUpdate
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (!isFileValid(partFile, expectedSize, expectedSha256)) {
                        partFile.delete()
                        throw IOException("Integrity check (SHA-256/size) failed for $relativePath")
                    }
                    return
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
                _progress.value = _progress.value.copy(retryCount = attempt + 1)
                if (attempt < MAX_RETRIES) {
                    delay(400L * (attempt + 1))
                }
            }
        }
        throw lastError ?: IOException("Failed to download $relativePath")
    }

    /**
     * Atomically promotes a verified staging directory into `versions/<version>/`
     * while retaining the previous version for safe rollback.
     */
    internal fun activateStagingVersion(version: String, stagingDir: File, isPartialPack: Boolean) {
        require(TanBoardPathPolicy.isSafeVersion(version)) { "Invalid version name: $version" }
        val targetDir = File(versionsDir, version)
        val currentActive = _activeVersion.value

        if (isPartialPack && targetDir.isDirectory) {
            // Merge verified partial pack files cleanly into the existing version directory
            copyDirectoryContents(stagingDir, targetDir)
            stagingDir.deleteRecursively()
        } else {
            // If upgrading to a new version, seed unchanged files from current active if partial
            if (isPartialPack && currentActive != null && currentActive != version) {
                val oldDir = File(versionsDir, currentActive)
                if (oldDir.isDirectory) {
                    copyDirectoryContents(oldDir, targetDir)
                }
                copyDirectoryContents(stagingDir, targetDir)
                stagingDir.deleteRecursively()
            } else {
                val backupDir = File(tempDir, "old-$version-${System.currentTimeMillis()}")
                if (targetDir.exists()) {
                    targetDir.renameTo(backupDir)
                }
                if (!stagingDir.renameTo(targetDir)) {
                    // Fallback copy if cross-path rename fails
                    targetDir.mkdirs()
                    copyDirectoryContents(stagingDir, targetDir)
                    stagingDir.deleteRecursively()
                }
                if (backupDir.exists()) backupDir.deleteRecursively()
            }
        }

        if (currentActive != null && currentActive != version) {
            val prevToDrop = _previousVersion.value
            prefs.edit()
                .putString(KEY_PREVIOUS_VERSION, currentActive)
                .putString(KEY_ACTIVE_VERSION, version)
                .apply()
            _previousVersion.value = currentActive
            _activeVersion.value = version
            // Retain only one previous version to bound disk usage
            if (prevToDrop != null && prevToDrop != currentActive && prevToDrop != version) {
                File(versionsDir, prevToDrop).deleteRecursively()
            }
        } else {
            prefs.edit().putString(KEY_ACTIVE_VERSION, version).apply()
            _activeVersion.value = version
        }
    }

    /**
     * Rolls back the active resource pack to the retained previous version.
     */
    fun rollbackToPreviousVersion(): Boolean {
        val prev = _previousVersion.value ?: return false
        if (!TanBoardPathPolicy.isSafeVersion(prev)) return false
        val prevDir = File(versionsDir, prev)
        if (!prevDir.isDirectory) return false
        val failedActive = _activeVersion.value
        prefs.edit()
            .putString(KEY_ACTIVE_VERSION, prev)
            .remove(KEY_PREVIOUS_VERSION)
            .apply()
        _activeVersion.value = prev
        _previousVersion.value = null
        if (failedActive != null && failedActive != prev && TanBoardPathPolicy.isSafeVersion(failedActive)) {
            File(versionsDir, failedActive).deleteRecursively()
        }
        return true
    }

    fun calculateStorageUsage(userBoardsCount: Int = 0): TanBoardStorageUsage {
        val activeVer = _activeVersion.value
        val prevVer = _previousVersion.value
        val activeBytes = activeVer?.let { dirSize(File(versionsDir, it)) } ?: 0L
        val prevBytes = prevVer?.let { dirSize(File(versionsDir, it)) } ?: 0L
        val tmpBytes = dirSize(tempDir) + dirSize(boardCacheDir)
        return TanBoardStorageUsage(
            activeVersion = activeVer,
            previousVersion = prevVer,
            activeBytes = activeBytes,
            previousBytes = prevBytes,
            tempCacheBytes = tmpBytes,
            userBoardsCount = userBoardsCount
        )
    }

    /**
     * Checks whether a `tempDir` entry belongs to any currently active pack download
     * so active `stage-*` directories and `.part` files are never deleted while a worker runs.
     */
    internal fun isTempEntryProtectedByActivePacks(entryName: String, activePackIds: Set<String>): Boolean {
        if (activePackIds.isEmpty()) return false
        val normalized = activePackIds
            .map { it.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_-]"), "_") }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalized.isEmpty()) return false
        if (entryName == "manifest-cache.json.part") return true
        if ("all" in normalized) return true
        if (entryName.startsWith("stage-")) {
            return normalized.any { packKey -> entryName.endsWith("-$packKey") }
        }
        return false
    }

    /**
     * Safely removes board cache files, inactive temporary download files, and optionally
     * installed packs. When [activePackIds] is non-empty and [includeInstalledPacks] is false,
     * active staging directories and `.part` files are strictly preserved.
     * NEVER touches Room user boards or local board snapshots!
     */
    fun clearResourceCache(
        includeInstalledPacks: Boolean = false,
        activePackIds: Set<String> = emptySet()
    ): Long {
        var deletedBytes = dirSize(boardCacheDir)
        boardCacheDir.listFiles()?.forEach { it.deleteRecursively() }

        if (includeInstalledPacks) {
            cancelDownload()
            deletedBytes += dirSize(tempDir) + dirSize(versionsDir)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            versionsDir.listFiles()?.forEach { it.deleteRecursively() }
            prefs.edit()
                .remove(KEY_ACTIVE_VERSION)
                .remove(KEY_PREVIOUS_VERSION)
                .apply()
            _activeVersion.value = null
            _previousVersion.value = null
            _progress.value = TanBoardDownloadProgress()
        } else {
            tempDir.listFiles()?.forEach { entry ->
                if (!isTempEntryProtectedByActivePacks(entry.name, activePackIds)) {
                    deletedBytes += dirSize(entry)
                    entry.deleteRecursively()
                }
            }
            // Only prune retained previous version when no pack download is active
            if (activePackIds.isEmpty()) {
                val prev = _previousVersion.value
                if (prev != null && prev != _activeVersion.value && TanBoardPathPolicy.isSafeVersion(prev)) {
                    val prevDir = File(versionsDir, prev)
                    deletedBytes += dirSize(prevDir)
                    prevDir.deleteRecursively()
                    prefs.edit().remove(KEY_PREVIOUS_VERSION).apply()
                    _previousVersion.value = null
                }
            }
        }
        sha256Cache.clear()
        return deletedBytes
    }

    /**
     * Serialized cache cleanup executed under [GLOBAL_OP_LOCK] after active WorkManager jobs stop
     * (or while strictly preserving any pack IDs listed in [activePackIds]).
     */
    suspend fun clearResourceCacheSafely(
        includeInstalledPacks: Boolean = false,
        activePackIds: Set<String> = emptySet()
    ): Long = GLOBAL_OP_LOCK.withLock {
        clearResourceCache(includeInstalledPacks, activePackIds)
    }

    private fun emitProgress(
        currentFile: String,
        downloadedBytes: Long,
        totalBytes: Long,
        completedFiles: Int,
        totalFiles: Int,
        version: String,
        packIdFilter: String?,
        onProgressUpdate: (TanBoardDownloadProgress) -> Unit = {}
    ) {
        val next = TanBoardDownloadProgress(
            status = TanBoardDownloadStatus.DOWNLOADING,
            activePackId = packIdFilter ?: "all",
            targetVersion = version,
            totalBytes = totalBytes,
            downloadedBytes = downloadedBytes,
            completedFiles = completedFiles,
            totalFiles = totalFiles,
            currentFile = currentFile
        )
        _progress.value = next
        onProgressUpdate(next)
    }

    private fun copyDirectoryContents(src: File, dst: File) {
        if (!src.isDirectory) return
        dst.mkdirs()
        src.walkTopDown().forEach { item ->
            val rel = item.relativeTo(src).path
            if (rel.isEmpty()) return@forEach
            val target = File(dst, rel)
            if (item.isDirectory) {
                target.mkdirs()
            } else if (!item.name.endsWith(".part")) {
                target.parentFile?.mkdirs()
                item.copyTo(target, overwrite = true)
            }
        }
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        private const val PREFS_NAME = "tanboard_resource_prefs"
        private const val KEY_ACTIVE_VERSION = "active_version"
        private const val KEY_PREVIOUS_VERSION = "previous_version"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_CELLULAR_CONSENT = "cellular_consent_granted"
        private const val KEY_PAUSED_PACK_ID = "paused_pack_id"
        private const val MAX_RETRIES = 2

        /**
         * Global process-wide mutex preventing concurrent workers or instances from colliding
         * on staging directories, `.part` files, or atomic version activation.
         */
        val GLOBAL_OP_LOCK = Mutex()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()

        fun isFileValid(file: File, expectedSize: Long, expectedSha256: String): Boolean {
            if (!file.isFile || file.length() != expectedSize) return false
            return sha256Hex(file) == expectedSha256.lowercase(Locale.ROOT)
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
