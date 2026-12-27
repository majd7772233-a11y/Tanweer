package com.magd.tanweer.data.tanboard

import android.util.Base64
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

    fun decode(stored: String): String {
        if (!isCompressed(stored)) return stored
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
        return out.toString(Charsets.UTF_8.name())
    }

    fun tryDecode(stored: String): Result<String> = runCatching { decode(stored) }

    fun tryRawUtf8SizeOrNull(stored: String): Int? =
        runCatching { decode(stored).toByteArray(Charsets.UTF_8).size }.getOrNull()

    fun rawUtf8Size(stored: String): Int =
        decode(stored).toByteArray(Charsets.UTF_8).size
}
