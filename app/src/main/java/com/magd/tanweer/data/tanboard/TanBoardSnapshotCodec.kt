package com.magd.tanweer.data.tanboard

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Lossless local GZIP codec for oversized TanBoard snapshots (> 512 KiB raw UTF-8).
 *
 * Keeps standard <= 512 KiB snapshots as plain JSON for full backward compatibility
 * with the server API and external tools, while allowing heavily decorated local boards
 * (many stamps/strokes) to persist safely inside Room without silent data loss or
 * blowing past SQLite's CursorWindow row limit.
 */
class TanBoardSnapshotCorruptionException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

object TanBoardSnapshotCodec {
    const val GZIP_PREFIX = "__tanweer_gz_v1__:"

    const val MAX_SAFE_INDEX = Int.MAX_VALUE.toLong()
    const val MAX_SAFE_JSON_INTEGER = 9_007_199_254_740_991L

    private val ARRAY_KEYS = setOf("pages", "objects", "pdfSlides", "strokes", "shapes")
    private val INT_KEYS = setOf("currentPageIndex", "currentSlideIndex")
    private val STRING_KEYS = setOf("storageKey", "raw", "title")
    private val NULLABLE_KEYS = setOf("backgroundPdfData", "todoList", "honorBoard", "encouragementGames")
    private val STRUCTURAL_KEYS = setOf("pages", "objects", "pdfSlides", "strokes", "shapes")
    val ALLOWED_STORAGE_KEYS: Set<String> = setOf("tanboard_pages", "sapah_board_pages", "boardState")
    val ALLOWED_TOP_LEVEL_KEYS: Set<String> = setOf(
        "pages", "currentPageIndex",
        "objects", "pdfSlides", "currentSlideIndex",
        "storageKey", "raw",
        "strokes", "shapes",
        "version", "viewport", "background", "backgroundPdfData",
        "todoList", "honorBoard", "encouragementGames",
        "title", "updatedAt"
    )

    fun isCompressed(stored: String): Boolean = stored.startsWith(GZIP_PREFIX)

    fun encodeForLocalStorage(rawJson: String): String {
        val rawBytes = rawJson.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= TanBoardPathPolicy.MAX_SNAPSHOT_BYTES) {
            return rawJson
        }
        require(rawBytes.size <= TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES) {
            "PAYLOAD_TOO_LARGE:${rawBytes.size}"
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            gzip.write(rawBytes)
        }
        val encoded = GZIP_PREFIX + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        val encodedBytes = encoded.toByteArray(Charsets.UTF_8).size
        require(encodedBytes <= TanBoardPathPolicy.MAX_LOCAL_STORED_SNAPSHOT_BYTES) {
            "PAYLOAD_TOO_LARGE:${encodedBytes}"
        }
        return encoded
    }

    private fun parseSingleJsonValue(trimmed: String): Any? {
        return try {
            val tokener = JSONTokener(trimmed)
            val parsed = tokener.nextValue()
            if (tokener.more()) {
                val trailing = tokener.nextClean()
                if (trailing != '\u0000') {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:TRAILING_DATA")
                }
            }
            parsed
        } catch (e: TanBoardSnapshotCorruptionException) {
            throw e
        } catch (e: Exception) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_JSON", e)
        }
    }

    /**
     * Validates that [rawJson] is a single well-formed JSON object matching the strict
     * shared TanBoard snapshot schema (`{}` is valid and signals a real empty board reset;
     * blank strings, `"null"`, malformed JSON, arrays/primitives, trailing tokens, unknown
     * top-level keys, non-nullable `null` fields, invalid/corrupt storage wrappers, missing
     * structural keys, or out-of-range/wrong field types fail with [TanBoardSnapshotCorruptionException]).
     */
    fun validateSnapshotJson(rawJson: String): String {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:EMPTY_JSON")
        }
        if (trimmed == "null") {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:NULL_SNAPSHOT")
        }
        val root = parseSingleJsonValue(trimmed)
        if (root !is JSONObject) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STRUCTURE")
        }
        validateSchema(root, allowStorageWrapper = true)
        return rawJson
    }

    private fun validateSchema(root: JSONObject, allowStorageWrapper: Boolean) {
        if (root.length() == 0) return

        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in ALLOWED_TOP_LEVEL_KEYS) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:UNKNOWN_FIELD_$key")
            }
            if (root.isNull(key)) {
                if (key !in NULLABLE_KEYS) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:NULL_FIELD_$key")
                }
                continue
            }
            val value = root.opt(key)
            when (key) {
                in ARRAY_KEYS -> if (value !is JSONArray) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                in STRING_KEYS -> if (value !is String) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                in INT_KEYS -> if (!isNonNegativeInteger(value, MAX_SAFE_INDEX)) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                "version" -> if (value !is String && !isFiniteSafeNumber(value)) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                "updatedAt" -> if (!isNonNegativeInteger(value, MAX_SAFE_JSON_INTEGER)) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                "viewport", "todoList", "honorBoard", "encouragementGames" -> if (value !is JSONObject) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                "background" -> if (value !is JSONObject && value !is String) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
                "backgroundPdfData" -> if (value !is String) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_FIELD_$key")
                }
            }
        }

        val hasStorageKey = root.has("storageKey")
        val hasRaw = root.has("raw")
        if (hasStorageKey || hasRaw) {
            if (!allowStorageWrapper || !hasStorageKey || !hasRaw) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER")
            }
            val storageKey = root.opt("storageKey")
            val raw = root.opt("raw")
            if (storageKey !is String || storageKey !in ALLOWED_STORAGE_KEYS || raw !is String) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER")
            }
            validateStorageWrapperRaw(raw)
            return
        }

        val hasStructuralKey = STRUCTURAL_KEYS.any { root.has(it) }
        if (!hasStructuralKey) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:MISSING_STRUCTURAL_KEY")
        }
    }

    private fun validateStorageWrapperRaw(raw: String) {
        val trimmedRaw = raw.trim()
        if (trimmedRaw.isEmpty() || trimmedRaw == "null") {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER")
        }
        val inner = try {
            parseSingleJsonValue(trimmedRaw)
        } catch (e: TanBoardSnapshotCorruptionException) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER", e)
        }
        when (inner) {
            is JSONObject -> {
                try {
                    validateSchema(inner, allowStorageWrapper = false)
                } catch (e: TanBoardSnapshotCorruptionException) {
                    throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER", e)
                }
            }
            is JSONArray -> {
                for (i in 0 until inner.length()) {
                    if (inner.opt(i) !is JSONObject) {
                        throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER")
                    }
                }
            }
            else -> throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_STORAGE_WRAPPER")
        }
    }

    private fun isFiniteSafeNumber(value: Any?): Boolean {
        if (value !is Number) return false
        return when (value) {
            is Int, is Short, is Byte -> true
            is Long -> value in -MAX_SAFE_JSON_INTEGER..MAX_SAFE_JSON_INTEGER
            is java.math.BigInteger -> {
                val limit = java.math.BigInteger.valueOf(MAX_SAFE_JSON_INTEGER)
                value >= limit.negate() && value <= limit
            }
            is java.math.BigDecimal -> {
                val d = value.toDouble()
                val limit = java.math.BigDecimal.valueOf(MAX_SAFE_JSON_INTEGER)
                d.isFinite() && value >= limit.negate() && value <= limit
            }
            else -> {
                val d = value.toDouble()
                d.isFinite() && kotlin.math.abs(d) <= MAX_SAFE_JSON_INTEGER.toDouble()
            }
        }
    }

    private fun isNonNegativeInteger(value: Any?, maxInclusive: Long = MAX_SAFE_INDEX): Boolean = when (value) {
        is Int -> value.toLong() in 0L..maxInclusive
        is Long -> value in 0L..maxInclusive
        is Short -> value.toLong() in 0L..maxInclusive
        is Byte -> value.toLong() in 0L..maxInclusive
        is Double -> {
            value.isFinite() &&
                value >= 0.0 &&
                value <= maxInclusive.toDouble() &&
                kotlin.math.floor(value) == value
        }
        is Float -> {
            val d = value.toDouble()
            d.isFinite() &&
                d >= 0.0 &&
                d <= maxInclusive.toDouble() &&
                kotlin.math.floor(d) == d
        }
        is java.math.BigInteger -> {
            value >= java.math.BigInteger.ZERO && value <= java.math.BigInteger.valueOf(maxInclusive)
        }
        is java.math.BigDecimal -> {
            val d = value.toDouble()
            d.isFinite() &&
                value >= java.math.BigDecimal.ZERO &&
                value <= java.math.BigDecimal.valueOf(maxInclusive) &&
                runCatching { value.toBigIntegerExact(); true }.getOrDefault(false)
        }
        else -> false
    }

    fun isEmptySnapshot(decodedJson: String): Boolean {
        val trimmed = decodedJson.trim()
        if (trimmed == "{}") return true
        return runCatching {
            val root = JSONObject(trimmed)
            root.length() == 0
        }.getOrDefault(false)
    }

    fun decode(stored: String): String {
        val raw = if (!isCompressed(stored)) {
            stored
        } else {
            val base64 = stored.removePrefix(GZIP_PREFIX)
            if (base64.isBlank()) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:EMPTY_PAYLOAD")
            }
            val compressed = try {
                Base64.decode(base64, Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_BASE64", e)
            }
            if (compressed.isEmpty()) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:EMPTY_GZIP")
            }
            val out = ByteArrayOutputStream()
            try {
                GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                    val buf = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = gzip.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES) {
                            throw IllegalArgumentException("PAYLOAD_TOO_LARGE:$total")
                        }
                        out.write(buf, 0, read)
                    }
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:INVALID_GZIP", e)
            }
            out.toString(Charsets.UTF_8.name())
        }
        return validateSnapshotJson(raw)
    }

    fun tryDecode(stored: String): Result<String> = runCatching { decode(stored) }

    fun tryRawUtf8SizeOrNull(stored: String): Int? =
        runCatching { decode(stored).toByteArray(Charsets.UTF_8).size }.getOrNull()

    fun rawUtf8Size(stored: String): Int =
        decode(stored).toByteArray(Charsets.UTF_8).size
}
