package com.magd.tanweer.data.tanboard

import org.json.JSONObject
import java.util.Locale

/**
 * Parses and strictly validates the official TanBoard remote resource manifest.
 * Strips UTF-8 BOM, validates schema/version/algorithm/SHA-256/sizes, rejects duplicate
 * or unsafe paths, and enforces `minCoreVersion` compatibility.
 */
object TanBoardManifestParser {
    const val SUPPORTED_SCHEMA_VERSION = 1
    const val EXPECTED_PACK_ID = "tanboard-resources"
    const val CURRENT_CORE_VERSION = "1.0.0"
    const val MAX_MANIFEST_BYTES = 5 * 1024 * 1024
    const val MAX_SINGLE_FILE_BYTES = 100L * 1024L * 1024L
    const val MAX_FILE_COUNT = 5_000

    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun parse(rawJson: String, currentCoreVersion: String = CURRENT_CORE_VERSION): TanBoardManifest {
        val cleaned = rawJson.removePrefix("\uFEFF").trim()
        require(cleaned.isNotEmpty()) { "Manifest is empty" }
        require(cleaned.toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST_BYTES) {
            "Manifest exceeds maximum allowed size"
        }

        val root = JSONObject(cleaned)
        val schemaVersion = root.optInt("schemaVersion", -1)
        require(schemaVersion == SUPPORTED_SCHEMA_VERSION) {
            "Unsupported manifest schemaVersion: $schemaVersion"
        }

        val packId = root.optString("packId", "").trim()
        require(packId == EXPECTED_PACK_ID) {
            "Unexpected manifest packId: $packId"
        }

        val version = root.optString("version", "").trim()
        require(TanBoardPathPolicy.isSafeVersion(version)) {
            "Invalid manifest version: $version"
        }

        val minCoreVersion = root.optString("minCoreVersion", "1.0.0").trim()
        require(isVersionCompatible(currentCoreVersion, minCoreVersion)) {
            "Resource pack requires core version $minCoreVersion (installed: $currentCoreVersion)"
        }

        val algorithm = root.optString("integrityAlgorithm", "SHA-256").trim().uppercase(Locale.ROOT)
        require(algorithm == "SHA-256") {
            "Unsupported integrity algorithm: $algorithm"
        }

        val filesArray = root.optJSONArray("files")
            ?: throw IllegalArgumentException("Manifest missing files array")
        require(filesArray.length() in 1..MAX_FILE_COUNT) {
            "Invalid manifest file count: ${filesArray.length()}"
        }

        val seenPaths = HashSet<String>(filesArray.length())
        val files = ArrayList<TanBoardManifestFile>(filesArray.length())
        var computedTotalSize = 0L

        for (i in 0 until filesArray.length()) {
            val obj = filesArray.getJSONObject(i)
            val rawPath = obj.optString("path", "")
            val normalizedPath = TanBoardPathPolicy.normalizeRelativePath(rawPath)
                ?: throw IllegalArgumentException("Unsafe resource path in manifest: $rawPath")
            require(seenPaths.add(normalizedPath)) {
                "Duplicate path in manifest: $normalizedPath"
            }

            val sizeBytes = obj.optLong("size", obj.optLong("sizeBytes", -1L))
            require(sizeBytes in 0L..MAX_SINGLE_FILE_BYTES) {
                "Invalid size ($sizeBytes) for $normalizedPath"
            }

            val sha256 = obj.optString("sha256", "").trim().lowercase(Locale.ROOT)
            require(SHA256_REGEX.matches(sha256)) {
                "Invalid SHA-256 checksum for $normalizedPath"
            }

            val contentType = obj.optString("contentType", "")
                .takeIf { it.isNotBlank() }
                ?: obj.optString("mimeType", "").takeIf { it.isNotBlank() }
            val required = obj.optBoolean("required", false)
            val packEnum = obj.optString("packId", "")
                .takeIf { it.isNotBlank() }
                ?.let { TanBoardPackId.fromId(it) }
                ?: TanBoardPackId.classify(normalizedPath, required)

            computedTotalSize += sizeBytes
            files.add(
                TanBoardManifestFile(
                    path = normalizedPath,
                    sizeBytes = sizeBytes,
                    sha256 = sha256,
                    contentType = contentType,
                    required = required,
                    packId = packEnum
                )
            )
        }

        val declaredTotal = root.optLong("totalSize", computedTotalSize)
        val totalSize = if (declaredTotal >= 0L && declaredTotal == computedTotalSize) declaredTotal else computedTotalSize

        return TanBoardManifest(
            schemaVersion = schemaVersion,
            packId = packId,
            version = version,
            minCoreVersion = minCoreVersion,
            integrityAlgorithm = algorithm,
            totalSizeBytes = totalSize,
            fileCount = files.size,
            files = files,
            rawJson = cleaned
        )
    }

    /**
     * Returns true if [currentCore] >= [minRequired] using numeric dot-separated comparison.
     */
    fun isVersionCompatible(currentCore: String, minRequired: String): Boolean {
        val current = parseVersionParts(currentCore) ?: return false
        val required = parseVersionParts(minRequired) ?: return false
        val maxLen = maxOf(current.size, required.size)
        for (i in 0 until maxLen) {
            val c = current.getOrElse(i) { 0 }
            val r = required.getOrElse(i) { 0 }
            if (c != r) return c > r
        }
        return true
    }

    private fun parseVersionParts(value: String): List<Int>? {
        val core = value.trim().substringBefore('-').substringBefore('+')
        if (core.isEmpty()) return null
        val parts = core.split('.')
        val result = ArrayList<Int>(parts.size)
        for (part in parts) {
            val parsed = part.toIntOrNull() ?: return null
            if (parsed < 0) return null
            result.add(parsed)
        }
        return result
    }
}
