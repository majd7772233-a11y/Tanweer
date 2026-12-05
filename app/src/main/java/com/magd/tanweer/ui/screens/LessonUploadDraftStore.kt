package com.magd.tanweer.ui.screens

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.magd.tanweer.util.ImageProcessingUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal data class LessonUploadDraftPage(
    val id: String,
    val sourceUri: String?,
    val processedFilePath: String?,
    val rotation: Float,
    val autoEnhance: Boolean,
    val blackAndWhite: Boolean,
    val cropInsetFraction: Float = 0f
)

internal data class LessonUploadDraft(
    val subjectId: String,
    val title: String,
    val description: String,
    val studyDate: String,
    val autoEnhance: Boolean,
    val step: Int,
    val pages: List<LessonUploadDraftPage>
)

/** Versioned JSON codec kept separate so draft compatibility is unit-testable. */
internal object LessonUploadDraftCodec {
    private const val VERSION = 1
    private const val MAX_PAGE_COUNT = 20

    fun encode(draft: LessonUploadDraft): String = JSONObject().apply {
        put("version", VERSION)
        put("subjectId", draft.subjectId)
        put("title", draft.title)
        put("description", draft.description)
        put("studyDate", draft.studyDate)
        put("autoEnhance", draft.autoEnhance)
        put("step", draft.step.coerceIn(0, 3))
        put("pages", JSONArray().apply {
            draft.pages.forEach { page ->
                put(JSONObject().apply {
                    put("id", page.id)
                    put("sourceUri", page.sourceUri)
                    put("processedFilePath", page.processedFilePath)
                    put("rotation", page.rotation.toDouble())
                    put("autoEnhance", page.autoEnhance)
                    put("blackAndWhite", page.blackAndWhite)
                    put("cropInsetFraction", page.cropInsetFraction.toDouble())
                })
            }
        })
    }.toString()

    fun decode(encoded: String): LessonUploadDraft? = runCatching {
        val root = JSONObject(encoded)
        require(root.optInt("version", -1) == VERSION)
        val pagesJson = root.optJSONArray("pages") ?: JSONArray()
        require(pagesJson.length() <= MAX_PAGE_COUNT) { "Draft exceeds the page limit" }
        val seenPageIds = HashSet<String>()
        val pages = buildList {
            for (index in 0 until pagesJson.length()) {
                val item = pagesJson.optJSONObject(index) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                require(id.length <= 80 && seenPageIds.add(id)) { "Draft contains an invalid or duplicate page ID" }
                add(
                    LessonUploadDraftPage(
                        id = id,
                        sourceUri = item.optString("sourceUri").takeUnless { it.isBlank() || it == "null" },
                        processedFilePath = item.optString("processedFilePath").takeUnless { it.isBlank() || it == "null" },
                        rotation = item.optDouble("rotation", 0.0).toFloat().let { ((it % 360f) + 360f) % 360f },
                        autoEnhance = item.optBoolean("autoEnhance", true),
                        blackAndWhite = item.optBoolean("blackAndWhite", false),
                        cropInsetFraction = item.optDouble("cropInsetFraction", 0.0).toFloat().coerceIn(0f, 0.28f)
                    )
                )
            }
        }
        LessonUploadDraft(
            subjectId = root.optString("subjectId"),
            title = root.optString("title"),
            description = root.optString("description"),
            studyDate = root.optString("studyDate"),
            autoEnhance = root.optBoolean("autoEnhance", true),
            step = root.optInt("step", 0).coerceIn(0, 3),
            pages = pages
        )
    }.getOrNull()
}

/**
 * Stores one private draft per authenticated account. Only small metadata and
 * private file references are serialized; image bytes remain under filesDir.
 */
internal object LessonUploadDraftStore {
    private const val DIRECTORY = "lesson_upload_drafts"
    private const val MAX_DRAFT_BYTES = 256_000
    private const val FILE_PREFIX = "draft_"

    suspend fun load(context: Context, accountId: String): LessonUploadDraft? = withContext(Dispatchers.IO) {
        if (accountId.isBlank()) return@withContext null
        val file = draftFile(context, accountId)
        val encoded = runCatching { AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull() ?: return@withContext null
        if (encoded.toByteArray(Charsets.UTF_8).size !in 1..MAX_DRAFT_BYTES) return@withContext null
        val draft = LessonUploadDraftCodec.decode(encoded) ?: return@withContext null
        draft.copy(pages = draft.pages.mapNotNull { page ->
            val safeSource = page.sourceUri.takeIf { isAllowedSource(context, it) }
            val safeProcessed = page.processedFilePath.takeIf { isAllowedProcessedFile(context, it) }
            if (safeSource == null && safeProcessed == null) null
            else page.copy(sourceUri = safeSource, processedFilePath = safeProcessed)
        })
    }

    suspend fun save(context: Context, accountId: String, draft: LessonUploadDraft) = withContext(Dispatchers.IO) {
        require(accountId.isNotBlank())
        require(draft.pages.size <= 20) { "Too many draft pages" }
        require(draft.pages.all { it.id.isNotBlank() && it.id.length <= 80 } &&
            draft.pages.map { it.id }.distinct().size == draft.pages.size) {
            "Draft page IDs must be unique and valid"
        }
        val safePages = draft.pages.map { page ->
            val safeSource = page.sourceUri.takeIf { isAllowedSource(context, it) }
            val safeProcessed = page.processedFilePath.takeIf { isAllowedProcessedFile(context, it) }
            require(safeSource != null || safeProcessed != null) { "Draft page has no valid private media reference" }
            page.copy(
                sourceUri = safeSource,
                processedFilePath = safeProcessed
            )
        }
        val target = draftFile(context, accountId)
        target.parentFile?.mkdirs()
        val atomic = AtomicFile(target)
        var output: java.io.FileOutputStream? = null
        try {
            output = atomic.startWrite()
            val bytes = LessonUploadDraftCodec.encode(draft.copy(pages = safePages)).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_DRAFT_BYTES) { "Draft metadata exceeds the storage limit" }
            output.write(bytes)
            output.fd.sync()
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            output?.let(atomic::failWrite)
            throw error
        }
    }

    suspend fun clear(context: Context, accountId: String) = withContext(Dispatchers.IO) {
        if (accountId.isNotBlank()) AtomicFile(draftFile(context, accountId)).delete()
    }

    private fun draftFile(context: Context, accountId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(accountId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, DIRECTORY), "$FILE_PREFIX$digest.json")
    }

    private fun isAllowedSource(context: Context, value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val file = runCatching {
            val uri = Uri.parse(value)
            if (uri.scheme != "file") return false
            File(uri.path ?: return false).canonicalFile
        }.getOrNull() ?: return false
        val allowed = File(context.filesDir, "scan_draft_sources").canonicalFile
        return file.parentFile == allowed && file.name.endsWith(".source") && file.isFile && file.length() > 0L
    }

    private fun isAllowedProcessedFile(context: Context, value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val file = runCatching { File(value).canonicalFile }.getOrNull() ?: return false
        val allowed = File(context.filesDir, "pending_uploads").canonicalFile
        return file.parentFile == allowed && file.name.startsWith("page_") && file.extension == "jpg" && file.isFile && file.length() > 0L
    }
}