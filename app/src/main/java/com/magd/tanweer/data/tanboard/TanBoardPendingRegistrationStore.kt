package com.magd.tanweer.data.tanboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Durable per-(ownerId, boardId) store for pending external Spahboard room registrations.
 *
 * Ensures that if Tanweer gateway registration fails or the app restarts before registration
 * succeeds, the teacher recovers the EXACT SAME room code instead of generating a duplicate room.
 * Intentionally never logs room codes to diagnostics or logcat.
 */
class TanBoardPendingRegistrationStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(entry: TanBoardPendingRegistration) {
        if (entry.ownerId.isBlank() || entry.boardId.isBlank() || entry.roomCode.isBlank()) return
        val json = JSONObject()
            .put("ownerId", entry.ownerId)
            .put("boardId", entry.boardId)
            .put("roomCode", entry.roomCode)
            .put("shareUrl", entry.shareUrl)
            .put("createdAt", entry.createdAt)
            .put("lastError", entry.lastError.orEmpty())
            .toString()
        prefs.edit().putString(buildKey(entry.ownerId, entry.boardId), json).apply()
    }

    fun get(ownerId: String, boardId: String): TanBoardPendingRegistration? {
        if (ownerId.isBlank() || boardId.isBlank()) return null
        val raw = prefs.getString(buildKey(ownerId, boardId), null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val code = obj.optString("roomCode", "").trim()
            val url = obj.optString("shareUrl", "").trim()
            if (code.isEmpty() || url.isEmpty()) return null
            TanBoardPendingRegistration(
                ownerId = obj.optString("ownerId", ownerId),
                boardId = obj.optString("boardId", boardId),
                roomCode = code,
                shareUrl = url,
                createdAt = obj.optLong("createdAt", 0L),
                lastError = obj.optString("lastError", "").takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }

    fun findLatestForOwner(ownerId: String): TanBoardPendingRegistration? {
        if (ownerId.isBlank()) return null
        val prefix = "$KEY_PREFIX${ownerId}:"
        return prefs.all.keys
            .filter { it.startsWith(prefix) }
            .mapNotNull { key ->
                val boardId = key.removePrefix(prefix)
                get(ownerId, boardId)
            }
            .maxByOrNull { it.createdAt }
    }

    fun clear(ownerId: String, boardId: String) {
        if (ownerId.isBlank() || boardId.isBlank()) return
        prefs.edit().remove(buildKey(ownerId, boardId)).apply()
    }

    private fun buildKey(ownerId: String, boardId: String): String = "$KEY_PREFIX${ownerId}:$boardId"

    companion object {
        private const val PREFS_NAME = "tanboard_pending_registration_prefs"
        private const val KEY_PREFIX = "pending:"
    }
}
