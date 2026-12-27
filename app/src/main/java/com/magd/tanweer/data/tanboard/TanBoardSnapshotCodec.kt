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
        val compressed = Base64.decode(base64, Base64.NO_WRAP)
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
            val buf = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = gzip.read(buf)
                if (read <= 0) break
                total += read
                require(total <= TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES) {
                    "PAYLOAD_TOO_LARGE:$total"
                }
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun rawUtf8Size(stored: String): Int =
        runCatching { decode(stored).toByteArray(Charsets.UTF_8).size }
            .getOrElse { stored.toByteArray(Charsets.UTF_8).size }
}
