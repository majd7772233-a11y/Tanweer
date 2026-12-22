package com.magd.tanweer.data.tanboard

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections

/**
 * Intercepts WebView requests for `https://appassets.androidplatform.net/assets/board/...`:
 * 1. Serves verified installed files from private storage first (with full HTTP Range support).
 * 2. Falls back to packaged core code in APK `assets/board/...`.
 * 3. Returns clean 404/403 responses for missing or unsafe paths without exposing `file://` paths.
 * 4. Blocks removed AI/Pixabay/legacy-Firebase external hosts as defense-in-depth.
 */
class TanBoardAssetInterceptor(
    context: Context,
    private val resourceManager: TanBoardResourceManager
) {
    private val appContext = context.applicationContext

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null

        // Block any removed AI/Pixabay/legacy endpoints
        if (TanBoardPathPolicy.isBlockedHost(host)) {
            return emptyResponse(403, "Forbidden", "text/plain", "Disabled in TanBoard")
        }

        // Reject file:// and content:// access unconditionally
        if (scheme == "file" || scheme == "content") {
            return emptyResponse(403, "Forbidden", "text/plain", "Direct file access denied")
        }

        if (scheme != "https" || host != TanBoardPathPolicy.LOCAL_HOST) {
            return null
        }

        val relativePath = TanBoardPathPolicy.extractBoardRelativePath(uri.path)
            ?: return emptyResponse(400, "Bad Request", "text/plain", "Invalid resource path")

        val manifestHint = resourceManager.cachedManifest.value?.files
            ?.firstOrNull { it.path == relativePath }
            ?.contentType
        val mimeType = TanBoardPathPolicy.resolveMimeType(relativePath, manifestHint)
        val charset = TanBoardPathPolicy.resolveCharset(mimeType)
        val rangeHeader = request.requestHeaders["Range"] ?: request.requestHeaders["range"]

        // 1. Check SHA-256 + size verified active private-storage resource pack first
        val installed = resourceManager.resolveVerifiedInstalledFile(relativePath)
        if (installed != null) {
            return buildFileResponse(installed, mimeType, charset, rangeHeader)
        }

        // 2. Fallback to packaged core web assets in APK `assets/board/<relativePath>`
        val assetPath = "board/$relativePath"
        return try {
            val stream = appContext.assets.open(assetPath)
            val headers = mutableMapOf(
                "Cache-Control" to "no-cache",
                "X-Content-Type-Options" to "nosniff",
                "X-TanBoard-Source" to "packaged"
            )
            WebResourceResponse(mimeType, charset, 200, "OK", headers, stream)
        } catch (_: Exception) {
            emptyResponse(404, "Not Found", "text/plain", "Resource not installed offline")
        }
    }

    internal fun buildFileResponse(
        file: File,
        mimeType: String,
        charset: String?,
        rangeHeader: String?
    ): WebResourceResponse {
        val totalLength = file.length()
        val baseHeaders = mutableMapOf(
            "Accept-Ranges" to "bytes",
            "Cache-Control" to "private, max-age=3600",
            "X-Content-Type-Options" to "nosniff",
            "X-TanBoard-Source" to "pack"
        )

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            val parsed = parseSingleByteRange(rangeHeader, totalLength)
            if (parsed == null) {
                baseHeaders["Content-Range"] = "bytes */$totalLength"
                return WebResourceResponse(
                    mimeType,
                    charset,
                    416,
                    "Range Not Satisfiable",
                    baseHeaders,
                    ByteArrayInputStream(ByteArray(0))
                )
            }
            val (start, end) = parsed
            val chunkLength = (end - start) + 1L
            baseHeaders["Content-Range"] = "bytes $start-$end/$totalLength"
            baseHeaders["Content-Length"] = chunkLength.toString()
            val stream = boundedFileInputStream(file, start, chunkLength)
            return WebResourceResponse(mimeType, charset, 206, "Partial Content", baseHeaders, stream)
        }

        baseHeaders["Content-Length"] = totalLength.toString()
        return WebResourceResponse(mimeType, charset, 200, "OK", baseHeaders, FileInputStream(file))
    }

    private fun boundedFileInputStream(file: File, offset: Long, length: Long): InputStream {
        val fis = FileInputStream(file)
        if (offset > 0L) {
            var remainingSkip = offset
            while (remainingSkip > 0L) {
                val skipped = fis.skip(remainingSkip)
                if (skipped <= 0L) break
                remainingSkip -= skipped
            }
        }
        return object : InputStream() {
            private var remaining = length
            override fun read(): Int {
                if (remaining <= 0L) return -1
                val b = fis.read()
                if (b >= 0) remaining--
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L) return -1
                val toRead = minOf(len.toLong(), remaining).toInt()
                val n = fis.read(b, off, toRead)
                if (n > 0) remaining -= n
                return n
            }

            override fun close() = fis.close()
        }
    }

    companion object {
        fun parseSingleByteRange(header: String, totalLength: Long): Pair<Long, Long>? {
            if (totalLength <= 0L) return null
            val spec = header.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            return if (startStr.isEmpty()) {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                val start = (totalLength - suffix).coerceAtLeast(0L)
                start to (totalLength - 1L)
            } else {
                val start = startStr.toLongOrNull() ?: return null
                val end = if (endStr.isEmpty()) totalLength - 1L else (endStr.toLongOrNull() ?: return null)
                if (start < 0L || start >= totalLength || end < start) return null
                start to minOf(end, totalLength - 1L)
            }
        }

        private fun emptyResponse(code: Int, reason: String, mime: String, message: String): WebResourceResponse {
            val bytes = message.toByteArray(Charsets.UTF_8)
            return WebResourceResponse(
                mime,
                "UTF-8",
                code,
                reason,
                mapOf(
                    "X-Content-Type-Options" to "nosniff",
                    "Content-Length" to bytes.size.toString()
                ),
                SequenceInputStream(Collections.enumeration(listOf(ByteArrayInputStream(bytes))))
            )
        }
    }
}
