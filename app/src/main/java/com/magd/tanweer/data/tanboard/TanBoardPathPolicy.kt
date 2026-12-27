package com.magd.tanweer.data.tanboard

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Strict path validation, confinement, URL segment encoding, and MIME resolution
 * for TanBoard web assets and downloaded resource packs.
 */
object TanBoardPathPolicy {
    const val LOCAL_HOST = "appassets.androidplatform.net"
    const val LOCAL_BOARD_PREFIX = "/assets/board/"
    const val LOCAL_BOARD_ORIGIN = "https://$LOCAL_HOST"
    const val LOCAL_ENTRY_URL = "$LOCAL_BOARD_ORIGIN${LOCAL_BOARD_PREFIX}index.html"
    const val DEFAULT_MANIFEST_URL = "https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/manifest.json"
    const val DEFAULT_RESOURCE_BASE_URL = "https://raw.githubusercontent.com/majd7772233-a11y/Tanweer-Board/main/resources/"
    const val OFFICIAL_SHARE_HOST = "spahboard-meeting.ninjascribe.workers.dev"
    const val OFFICIAL_SHARE_BASE_URL = "https://$OFFICIAL_SHARE_HOST/share.html"
    const val MAX_SNAPSHOT_BYTES = 512 * 1024
    const val MAX_LOCAL_RAW_SNAPSHOT_BYTES = 4 * 1024 * 1024
    const val MAX_LOCAL_STORED_SNAPSHOT_BYTES = 1024 * 1024

    val BLOCKED_EXTERNAL_HOSTS: Set<String> = setOf(
        "generativelanguage.googleapis.com",
        "pixabay.com",
        "www.pixabay.com",
        "morningboard-api.magd.workers.dev",
        "sapah-board-95e6d.firebaseapp.com",
        "sapah-board-95e6d.firebasestorage.app",
        "sapah-board-95e6d-default-rtdb.firebaseio.com"
    )

    /**
     * Subresource hosts explicitly required by the official external Spahboard live room page
     * (`https://spahboard-meeting.ninjascribe.workers.dev/share`).
     * NEVER allowed inside the privileged local TanBoardHost WebView.
     */
    val EXTERNAL_SHARE_ALLOWED_SUBRESOURCE_HOSTS: Set<String> = setOf(
        "sapah-board-95e6d-default-rtdb.firebaseio.com"
    )

    /**
     * Strict default-deny allowlist for ALL requests inside the isolated external Spahboard WebView.
     * Any host or scheme not listed here is rejected with HTTP 403.
     */
    val EXTERNAL_SHARE_ALLOWED_HOSTS: Set<String> = setOf(
        OFFICIAL_SHARE_HOST,
        "sapah-board-95e6d-default-rtdb.firebaseio.com"
    )

    private val SAFE_ROOM_CODE_REGEX = Regex("^[A-Z0-9][A-Z0-9_-]{2,39}$")

    private val SAFE_VERSION_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

    /**
     * Normalizes a relative resource path and returns null if unsafe or malformed.
     * Blocks absolute paths, Windows drive letters, backslashes, null bytes,
     * `.`/`..` segments, and encoded path traversal sequences.
     */
    fun normalizeRelativePath(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.indexOf('\u0000') >= 0) return null

        val trimmed = raw.trim()
        // Reject scheme prefixes or absolute Unix/Windows paths
        if (trimmed.contains("://") || trimmed.startsWith("/") || trimmed.startsWith("\\")) return null
        if (Regex("^[a-zA-Z]:").containsMatchIn(trimmed)) return null
        if (trimmed.contains('\\')) return null
        if (trimmed.contains('?') || trimmed.contains('#')) return null

        // Check URL-decoded representation doesn't hide traversal or slashes
        val decodedCheck = runCatching { URLDecoder.decode(trimmed, Charsets.UTF_8.name()) }.getOrNull() ?: return null
        if (decodedCheck.indexOf('\u0000') >= 0 || decodedCheck.contains('\\')) return null
        if (decodedCheck.startsWith("/") || Regex("^[a-zA-Z]:").containsMatchIn(decodedCheck)) return null
        if (decodedCheck.split('/').any { it == ".." || it == "." }) return null

        val segments = trimmed.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    /**
     * Validates a resource pack version identifier so it is safe to use as a directory name.
     */
    fun isSafeVersion(version: String?): Boolean =
        !version.isNullOrBlank() && SAFE_VERSION_REGEX.matches(version) && !version.contains("..")

    /**
     * Verifies [candidate] resolves strictly inside [rootDir] after canonicalization.
     */
    fun resolveConfinedFile(rootDir: File, relativePath: String): File? {
        val normalized = normalizeRelativePath(relativePath) ?: return null
        val rootCanonical = rootDir.canonicalFile
        val target = File(rootCanonical, normalized).canonicalFile
        val prefix = rootCanonical.path + File.separator
        return if (target.path.startsWith(prefix)) target else null
    }

    /**
     * Builds a remote download URL by encoding each path segment individually
     * (preserving `/` separators and safely encoding Arabic characters and spaces).
     */
    fun buildEncodedRemoteUrl(baseUrl: String, relativePath: String): String? {
        val normalized = normalizeRelativePath(relativePath) ?: return null
        val cleanBase = baseUrl.trimEnd('/') + "/"
        val encodedSegments = normalized.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, Charsets.UTF_8.name())
                .replace("+", "%20")
                .replace("%7E", "~")
        }
        return cleanBase + encodedSegments
    }

    /**
     * Builds the safe local HTTPS origin URL served by [TanBoardAssetInterceptor].
     */
    fun buildLocalBoardUrl(relativePath: String): String? {
        val normalized = normalizeRelativePath(relativePath) ?: return null
        val encodedSegments = normalized.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, Charsets.UTF_8.name())
                .replace("+", "%20")
                .replace("%7E", "~")
        }
        return "$LOCAL_BOARD_ORIGIN$LOCAL_BOARD_PREFIX$encodedSegments"
    }

    /**
     * Extracts and decodes the relative path inside `/assets/board/` from an intercepted request path.
     * Note: Android Uri.path is already decoded, so we preserve exact filename chars including
     * Arabic and intentional trailing spaces while strictly forbidding traversal.
     */
    fun extractBoardRelativePath(uriPath: String?): String? {
        if (uriPath.isNullOrBlank()) return null
        if (!uriPath.startsWith(LOCAL_BOARD_PREFIX)) return null
        val stripped = uriPath.removePrefix(LOCAL_BOARD_PREFIX)
        if (stripped.isEmpty()) return "index.html"
        if (stripped.indexOf('\u0000') >= 0 || stripped.contains('\\')) return null
        if (stripped.startsWith("/") || Regex("^[a-zA-Z]:").containsMatchIn(stripped)) return null
        val segments = stripped.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    fun resolveMimeType(path: String, manifestHint: String? = null): String {
        val hint = manifestHint?.trim()?.lowercase(Locale.ROOT)?.substringBefore(';')
        if (!hint.isNullOrBlank() && hint != "application/octet-stream") {
            return hint
        }
        return when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "html", "htm" -> "text/html"
            "js", "mjs", "cjs" -> "application/javascript"
            "css" -> "text/css"
            "json", "map" -> "application/json"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "ico" -> "image/x-icon"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "pdf" -> "application/pdf"
            "wasm" -> "application/wasm"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "txt", "md" -> "text/plain"
            "xml" -> "application/xml"
            "bcmap" -> "application/octet-stream"
            else -> "application/octet-stream"
        }
    }

    fun resolveCharset(mimeType: String): String? {
        val lower = mimeType.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("text/") ||
                lower == "application/javascript" ||
                lower == "application/json" ||
                lower == "image/svg+xml" ||
                lower == "application/xml" -> "UTF-8"
            else -> null
        }
    }

    /**
     * Host blocklist for the LOCAL privileged TanBoardHost WebView.
     * Blocks all removed AI, Pixabay, legacy worker, and legacy Firebase hosts.
     */
    fun isBlockedHost(host: String?): Boolean {
        val lower = host?.lowercase(Locale.ROOT)?.trim() ?: return false
        return lower in BLOCKED_EXTERNAL_HOSTS ||
            lower.endsWith(".pixabay.com") ||
            (lower.endsWith(".firebaseio.com") && lower.contains("sapah-board-95e6d")) ||
            lower == "sapah-board-95e6d.firebaseapp.com" ||
            lower == "sapah-board-95e6d.firebasestorage.app"
    }

    /**
     * Strict default-deny host policy for the ISOLATED EXTERNAL Spahboard room WebView (no JS bridge).
     * Returns `false` (allowed) ONLY for exact matches in [EXTERNAL_SHARE_ALLOWED_HOSTS].
     * All unknown hosts, lookalike domains, subdomains, and blank hosts are blocked by default.
     */
    fun isBlockedHostForExternalRoom(host: String?): Boolean {
        val lower = host?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.').orEmpty()
        if (lower.isEmpty()) return true
        return lower !in EXTERNAL_SHARE_ALLOWED_HOSTS
    }

    /**
     * Strict default-deny resource check for the ISOLATED EXTERNAL Spahboard room WebView.
     * Allows ONLY HTTPS requests to exact hosts listed in [EXTERNAL_SHARE_ALLOWED_HOSTS].
     * Rejects HTTP, file://, content://, data://, javascript://, unknown schemes, and all unlisted hosts.
     */
    fun isAllowedExternalRoomResource(scheme: String?, host: String?): Boolean {
        if (!scheme.equals("https", ignoreCase = true)) return false
        val lower = host?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.').orEmpty()
        if (lower.isEmpty()) return false
        return lower in EXTERNAL_SHARE_ALLOWED_HOSTS
    }

    /**
     * Strictly allows navigation only to the official external sharing service's
     * `/share` or `/share.html` endpoints over HTTPS.
     */
    fun isAllowedExternalShareNavigation(scheme: String?, host: String?, path: String?): Boolean {
        if (!scheme.equals("https", ignoreCase = true)) return false
        val lowerHost = host?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.').orEmpty()
        if (lowerHost != OFFICIAL_SHARE_HOST) return false
        val normalizedPath = path?.lowercase(Locale.ROOT).orEmpty()
        return normalizedPath == "/share" || normalizedPath == "/share.html"
    }

    fun extractExternalRoomCode(rawCode: String?, rawUrl: String? = null): String? {
        val candidateFromCode = rawCode?.trim()
            ?.removePrefix("room_")
            ?.removePrefix("ROOM_")
            ?.trim()
            ?.uppercase(Locale.ROOT)
        if (!candidateFromCode.isNullOrBlank() && SAFE_ROOM_CODE_REGEX.matches(candidateFromCode)) {
            return candidateFromCode
        }
        if (rawUrl.isNullOrBlank()) return null
        val match = Regex("[?&]room=([^&#]+)", RegexOption.IGNORE_CASE).find(rawUrl) ?: return null
        val decoded = runCatching { URLDecoder.decode(match.groupValues[1], Charsets.UTF_8.name()) }.getOrNull() ?: return null
        val clean = decoded.replace(Regex("^room_", RegexOption.IGNORE_CASE), "").trim().uppercase(Locale.ROOT)
        return clean.takeIf { SAFE_ROOM_CODE_REGEX.matches(it) }
    }

    fun buildCanonicalShareUrl(roomCode: String): String? {
        val clean = extractExternalRoomCode(roomCode) ?: return null
        return "$OFFICIAL_SHARE_BASE_URL?room=${URLEncoder.encode(clean, Charsets.UTF_8.name())}"
    }
}
