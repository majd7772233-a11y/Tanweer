package com.magd.tanweer.util

import java.net.URI

/**
 * Trusted HTTPS host and URL validation for textbook catalog and PDF downloads.
 * Blocks non-HTTPS schemes, local/file URIs, RAR archives, userinfo spoofing,
 * and untrusted redirect targets.
 */
object PdfUrlSecurityPolicy {
    val ALLOWED_HOSTS: Set<String> = setOf(
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "codeload.github.com"
    )

    private val BLOCKED_EXTENSIONS = listOf(".rar", ".zip", ".7z", ".exe", ".apk", ".js", ".html")
    private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

    fun isTrustedDownloadUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("file:") ||
            lower.startsWith("content:") || lower.startsWith("data:")
        ) {
            return false
        }
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return false
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host !in ALLOWED_HOSTS) return false
        val path = uri.path.orEmpty().lowercase()
        if (path.contains("..")) return false
        if (BLOCKED_EXTENSIONS.any { path.endsWith(it) }) return false
        return path.isNotBlank()
    }

    fun isTrustedPdfUrl(rawUrl: String?): Boolean {
        if (!isTrustedDownloadUrl(rawUrl)) return false
        val uri = try {
            URI(rawUrl!!.trim())
        } catch (_: Exception) {
            return false
        }
        val path = uri.path.orEmpty().lowercase()
        return path.endsWith(".pdf") || path.contains("/releases/download/")
    }

    fun isValidSha256(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return SHA256_REGEX.matches(trimmed)
    }

    fun normalizeSha256(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase().orEmpty()
        return trimmed.takeIf { SHA256_REGEX.matches(it) }
    }

    fun isValidReleaseRef(tag: String?): Boolean {
        val trimmed = tag?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 128) return false
        return Regex("^[a-zA-Z0-9._-]+$").matches(trimmed)
    }

    fun sanitizeEditionFolderName(editionId: String): String {
        val clean = editionId.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_-]"), "_")
            .trim('_')
            .take(96)
        return clean.ifEmpty { "edition_unknown" }
    }
}
