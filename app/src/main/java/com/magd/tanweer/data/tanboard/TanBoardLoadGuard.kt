package com.magd.tanweer.data.tanboard

/**
 * Result of decoding a board's stored snapshot before handing it to the WebView canvas.
 */
sealed interface BoardLoadResolution {
    data class Loaded(val boardId: String, val decodedSnapshot: String) : BoardLoadResolution
    data class Corrupt(val boardId: String, val errorCode: String) : BoardLoadResolution
}

/**
 * Guards TanBoard against cross-board data contamination when switching to a board
 * whose stored snapshot fails decoding, or when a late JS save targets a different board.
 */
class TanBoardLoadGuard {
    private val lock = Any()
    private val corruptErrorsByBoard = mutableMapOf<String, String>()
    private var lockedCorruptBoardId: String? = null

    fun resolve(boardId: String, storedSnapshot: String): BoardLoadResolution {
        val decoded = TanBoardSnapshotCodec.tryDecode(storedSnapshot)
        return synchronized(lock) {
            if (decoded.isSuccess) {
                corruptErrorsByBoard.remove(boardId)
                if (lockedCorruptBoardId == boardId || lockedCorruptBoardId != null) {
                    lockedCorruptBoardId = null
                }
                BoardLoadResolution.Loaded(boardId = boardId, decodedSnapshot = decoded.getOrThrow())
            } else {
                val errorCode = decoded.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "SNAPSHOT_CORRUPT"
                corruptErrorsByBoard[boardId] = errorCode
                lockedCorruptBoardId = boardId
                BoardLoadResolution.Corrupt(boardId = boardId, errorCode = errorCode)
            }
        }
    }

    fun markCorrupt(boardId: String, errorCode: String) {
        synchronized(lock) {
            val cleanErr = errorCode.ifBlank { "SNAPSHOT_CORRUPT" }
            corruptErrorsByBoard[boardId] = cleanErr
            lockedCorruptBoardId = boardId
        }
    }

    fun isSaveBlocked(boardId: String): Boolean = synchronized(lock) {
        lockedCorruptBoardId != null || (boardId.isNotBlank() && corruptErrorsByBoard.containsKey(boardId))
    }

    fun isAnyCorruptLocked(): Boolean = synchronized(lock) {
        lockedCorruptBoardId != null
    }

    fun currentCorruptBoardId(): String? = synchronized(lock) {
        lockedCorruptBoardId
    }

    fun currentCorruptError(): String? = synchronized(lock) {
        lockedCorruptBoardId?.let { corruptErrorsByBoard[it] }
    }

    fun isBoardKnownCorrupt(boardId: String): Boolean = synchronized(lock) {
        boardId.isNotBlank() && corruptErrorsByBoard.containsKey(boardId)
    }

    /**
     * Validates that an incoming save request belongs to the currently active board
     * (or its local-to-remote alias for the exact same board) and that neither is
     * currently locked in a corrupt-snapshot recovery state.
     */
    fun canSaveToBoard(
        requestBoardId: String,
        activeBoardId: String,
        localToRemoteAlias: Map<String, String> = emptyMap()
    ): Boolean = synchronized(lock) {
        if (activeBoardId.isBlank()) return false
        if (lockedCorruptBoardId != null) return false
        if (corruptErrorsByBoard.containsKey(activeBoardId)) return false
        if (requestBoardId.isBlank()) return true
        if (corruptErrorsByBoard.containsKey(requestBoardId)) return false
        if (requestBoardId == activeBoardId) return true
        return localToRemoteAlias[activeBoardId] == requestBoardId ||
            localToRemoteAlias[requestBoardId] == activeBoardId
    }

    /**
     * Clears corrupt tracking for [boardId] only after an explicit user-confirmed
     * replacement with an empty board, deletion of that board, or a verified clean decode.
     */
    fun clearCorruptState(boardId: String) {
        synchronized(lock) {
            corruptErrorsByBoard.remove(boardId)
            if (lockedCorruptBoardId == boardId) {
                lockedCorruptBoardId = null
            }
        }
    }

    /**
     * Releases only the active-screen lock when transitioning away from a corrupt board
     * (for example, deleting it), while keeping other known corrupt board IDs tracked.
     */
    fun clearActiveLock() {
        synchronized(lock) {
            lockedCorruptBoardId = null
        }
    }
}
