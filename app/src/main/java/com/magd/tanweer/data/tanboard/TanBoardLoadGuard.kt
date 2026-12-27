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
    private var pendingAckRequestId: String? = null
    private var pendingAckBoardId: String? = null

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
                pendingAckRequestId = null
                pendingAckBoardId = null
                corruptErrorsByBoard[boardId] = errorCode
                lockedCorruptBoardId = boardId
                BoardLoadResolution.Corrupt(boardId = boardId, errorCode = errorCode)
            }
        }
    }

    /**
     * Decodes [storedSnapshot] and, if valid, keeps the board locked for saving until
     * JavaScript explicitly acknowledges that reset/load completed for [loadRequestId].
     */
    fun resolveAndAwaitAck(
        boardId: String,
        storedSnapshot: String,
        loadRequestId: String
    ): BoardLoadResolution {
        val decoded = TanBoardSnapshotCodec.tryDecode(storedSnapshot)
        return synchronized(lock) {
            if (decoded.isSuccess) {
                corruptErrorsByBoard.remove(boardId)
                lockedCorruptBoardId = null
                pendingAckRequestId = loadRequestId.takeIf { it.isNotBlank() }
                pendingAckBoardId = boardId.takeIf { it.isNotBlank() }
                BoardLoadResolution.Loaded(boardId = boardId, decodedSnapshot = decoded.getOrThrow())
            } else {
                val errorCode = decoded.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "SNAPSHOT_CORRUPT"
                pendingAckRequestId = null
                pendingAckBoardId = null
                corruptErrorsByBoard[boardId] = errorCode
                lockedCorruptBoardId = boardId
                BoardLoadResolution.Corrupt(boardId = boardId, errorCode = errorCode)
            }
        }
    }

    fun beginLoad(boardId: String, loadRequestId: String) {
        synchronized(lock) {
            if (loadRequestId.isNotBlank()) {
                pendingAckRequestId = loadRequestId
                pendingAckBoardId = boardId
            }
        }
    }

    /**
     * Processes a load/reset acknowledgement from JavaScript.
     * Ignores stale ACKs from superseded board switches so an old board can never
     * unlock a newly selected board.
     *
     * @return true if this ACK matched the active pending load and unlocked cleanly;
     *         false if it was ignored (stale) or reported a JS load failure.
     */
    fun acknowledgeLoad(
        requestId: String,
        boardId: String,
        ok: Boolean,
        errorCode: String = ""
    ): Boolean = synchronized(lock) {
        val expectedReq = pendingAckRequestId
        if (expectedReq == null || requestId != expectedReq) {
            return@synchronized false
        }
        val expectedBoard = pendingAckBoardId.orEmpty()
        if (expectedBoard.isNotEmpty() && boardId.isNotEmpty() && expectedBoard != boardId) {
            return@synchronized false
        }
        pendingAckRequestId = null
        pendingAckBoardId = null
        val targetBoard = boardId.ifBlank { expectedBoard }
        if (ok) {
            if (targetBoard.isNotBlank()) {
                corruptErrorsByBoard.remove(targetBoard)
                if (lockedCorruptBoardId == targetBoard) {
                    lockedCorruptBoardId = null
                }
            }
            true
        } else {
            val cleanErr = errorCode.ifBlank { "LOAD_FAILED" }
            if (targetBoard.isNotBlank()) {
                corruptErrorsByBoard[targetBoard] = cleanErr
                lockedCorruptBoardId = targetBoard
            }
            false
        }
    }

    fun isAwaitingLoadAck(boardId: String = ""): Boolean = synchronized(lock) {
        if (pendingAckRequestId == null) return@synchronized false
        if (boardId.isBlank()) true else pendingAckBoardId == boardId || pendingAckBoardId.isNullOrBlank()
    }

    fun pendingLoadRequestId(): String? = synchronized(lock) {
        pendingAckRequestId
    }

    fun markCorrupt(boardId: String, errorCode: String) {
        synchronized(lock) {
            val cleanErr = errorCode.ifBlank { "SNAPSHOT_CORRUPT" }
            pendingAckRequestId = null
            pendingAckBoardId = null
            corruptErrorsByBoard[boardId] = cleanErr
            lockedCorruptBoardId = boardId
        }
    }

    fun isSaveBlocked(boardId: String): Boolean = synchronized(lock) {
        lockedCorruptBoardId != null ||
            pendingAckRequestId != null ||
            (boardId.isNotBlank() && corruptErrorsByBoard.containsKey(boardId))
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
     * (or its local-to-remote alias for the exact same board), that load/reset has
     * been acknowledged, and that neither board is locked in a corrupt-snapshot state.
     */
    fun canSaveToBoard(
        requestBoardId: String,
        activeBoardId: String,
        localToRemoteAlias: Map<String, String> = emptyMap()
    ): Boolean = synchronized(lock) {
        if (activeBoardId.isBlank()) return false
        if (lockedCorruptBoardId != null) return false
        if (pendingAckRequestId != null) return false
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
            if (pendingAckBoardId == boardId) {
                pendingAckRequestId = null
                pendingAckBoardId = null
            }
        }
    }

    /**
     * Releases only the active-screen lock when transitioning away from a corrupt board
     * (for example, deleting it or switching accounts), while keeping other known corrupt board IDs tracked.
     */
    fun clearActiveLock() {
        synchronized(lock) {
            lockedCorruptBoardId = null
            pendingAckRequestId = null
            pendingAckBoardId = null
        }
    }
}
