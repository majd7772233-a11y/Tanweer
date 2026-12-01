package com.magd.tanweer.util

import android.net.Uri
import java.io.File
import com.magd.tanweer.data.model.MediaItem
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

internal enum class AcademicAttachmentKind { IMAGE, PDF, VIDEO, AUDIO, DOCUMENT, UNKNOWN }

internal data class AcademicAttachmentItem(
    val id: String,
    val uri: String,
    val mimeType: String,
    val displayName: String,
    val sizeBytes: Long,
    val kind: AcademicAttachmentKind,
    val requiresAuth: Boolean
)

/** Maps current and legacy content/homework media into one safe presentation contract. */
internal object AcademicAttachmentPolicy {
    fun fromMedia(media: List<MediaItem>, apiBaseUrl: String): List<AcademicAttachmentItem> =
        media.mapIndexedNotNull { index, item ->
            create(
                id = item.id.ifBlank { "media_$index" },
                rawUri = item.url,
                mimeTypeHint = item.mimeType,
                sizeBytes = item.fileSize.coerceAtLeast(0).toLong(),
                apiBaseUrl = apiBaseUrl
            )
        }

    fun fromUrls(urls: List<String>, apiBaseUrl: String): List<AcademicAttachmentItem> {
        val seen = HashSet<String>()
        return urls.mapIndexedNotNull { index, url ->
            val normalized = url.trim()
            if (normalized.isEmpty() || !seen.add(normalized)) return@mapIndexedNotNull null
            create(
                id = "homework_$index",
                rawUri = normalized,
                mimeTypeHint = null,
                sizeBytes = 0L,
                apiBaseUrl = apiBaseUrl
            )
        }
    }

    private fun create(
        id: String,
        rawUri: String,
        mimeTypeHint: String?,
        sizeBytes: Long,
        apiBaseUrl: String
    ): AcademicAttachmentItem? {
        val uri = rawUri.trim()
        if (uri.isEmpty()) return null
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme.isNotEmpty() && scheme !in setOf("http", "https", "content", "file")) return null
        val path = parsed.path.orEmpty()
        val extension = path.substringAfterLast('.', "").lowercase()
        val inferred = inferMimeType(extension)
        val isTanweerMediaBlob = path.contains("/api/v1/media/", ignoreCase = true)
        val mimeType = mimeTypeHint?.trim()?.takeIf {
            it.contains('/') && it != "application/octet-stream"
        } ?: if (isTanweerMediaBlob && extension.isEmpty()) "image/jpeg" else inferred
        val kind = when {
            mimeType.startsWith("image/", ignoreCase = true) -> AcademicAttachmentKind.IMAGE
            mimeType.equals("application/pdf", ignoreCase = true) || extension == "pdf" -> AcademicAttachmentKind.PDF
            mimeType.startsWith("video/", ignoreCase = true) -> AcademicAttachmentKind.VIDEO
            mimeType.startsWith("audio/", ignoreCase = true) -> AcademicAttachmentKind.AUDIO
            mimeType.startsWith("application/", ignoreCase = true) ||
                mimeType.startsWith("text/", ignoreCase = true) -> AcademicAttachmentKind.DOCUMENT
            else -> AcademicAttachmentKind.UNKNOWN
        }
        val rawName = path.substringAfterLast('/').takeIf { it.isNotBlank() }.orEmpty()
        val decodedName = runCatching {
            URLDecoder.decode(rawName, StandardCharsets.UTF_8.name())
        }.getOrDefault(rawName)
        val displayName = decodedName.takeIf {
            it.isNotBlank() && !it.matches(Regex("med_[A-Za-z0-9_-]+"))
        } ?: ""
        val resolved = resolveRelativeUri(uri, apiBaseUrl)
        return AcademicAttachmentItem(
            id = id.ifBlank { resolved },
            uri = resolved,
            mimeType = mimeType,
            displayName = displayName,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            kind = kind,
            requiresAuth = isTanweerApiOrigin(resolved, apiBaseUrl)
        )
    }

    private fun resolveRelativeUri(uri: String, apiBaseUrl: String): String {
        if (uri.startsWith("https://", true) || uri.startsWith("http://", true) ||
            uri.startsWith("content://", true) || uri.startsWith("file://", true)) return uri
        // Legacy HomeworkItem records stored absolute local paths without a file:// prefix.
        if (uri.startsWith("/") && !uri.startsWith("/api/", true)) {
            return Uri.fromFile(File(uri)).toString()
        }
        return "${apiBaseUrl.trimEnd('/')}/${uri.trimStart('/')}"
    }

    private fun inferMimeType(extension: String): String = when (extension) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "txt" -> "text/plain"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        else -> "application/octet-stream"
    }
}
