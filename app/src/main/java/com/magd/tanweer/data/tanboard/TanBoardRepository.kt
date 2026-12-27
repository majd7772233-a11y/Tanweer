package com.magd.tanweer.data.tanboard

import com.magd.tanweer.data.local.TanBoardDao
import com.magd.tanweer.data.local.TanBoardEntity
import com.magd.tanweer.data.local.TanBoardPendingOpEntity
import com.magd.tanweer.data.remote.TanweerApiService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Offline-first repository for TanBoard boards, live classroom share sessions,
 * and idempotent collaborative operation sync.
 */
class TanBoardRepository(
    private val dao: TanBoardDao,
    private val api: TanweerApiService
) {
    fun observeMyBoards(ownerId: String): Flow<List<TanBoardEntity>> = dao.observeMyBoards(ownerId)

    suspend fun countLocalBoards(): Int = withContext(Dispatchers.IO) { dao.countBoards() }

    suspend fun getBoard(boardId: String): TanBoardEntity? = withContext(Dispatchers.IO) {
        dao.getBoardById(boardId)
    }

    suspend fun createLocalBoard(
        ownerId: String,
        title: String,
        groupId: String? = null,
        subjectId: String? = null,
        initialSnapshotJson: String = "{\"pages\":[]}"
    ): TanBoardEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val entity = TanBoardEntity(
            id = "local-${UUID.randomUUID()}",
            ownerId = ownerId,
            groupId = groupId,
            subjectId = subjectId,
            title = title.trim().ifBlank { "TanBoard" },
            snapshotJson = initialSnapshotJson,
            pageCount = estimatePageCount(initialSnapshotJson),
            version = 1,
            isSynced = false,
            isLocalOnly = true,
            hasConflict = false,
            updatedAt = now
        )
        dao.upsertBoard(entity)
        entity
    }

    suspend fun saveLocalSnapshot(
        boardId: String,
        snapshotJson: String,
        ownerId: String,
        defaultTitle: String = "TanBoard",
        allowCompressedLocal: Boolean = false,
        allowOverwriteCorrupt: Boolean = false
    ): TanBoardEntity = withContext(Dispatchers.IO) {
        val byteSize = snapshotJson.toByteArray(Charsets.UTF_8).size
        val storedSnapshot = if (byteSize > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES) {
            if (allowCompressedLocal) {
                TanBoardSnapshotCodec.encodeForLocalStorage(snapshotJson)
            } else {
                throw IllegalArgumentException("PAYLOAD_TOO_LARGE:$byteSize")
            }
        } else {
            snapshotJson
        }
        val existing = dao.getBoardById(boardId)
        if (existing != null &&
            !allowOverwriteCorrupt &&
            TanBoardSnapshotCodec.isCompressed(existing.snapshotJson) &&
            TanBoardSnapshotCodec.tryDecode(existing.snapshotJson).isFailure
        ) {
            throw TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT_PROTECTED:${existing.id}")
        }
        val now = System.currentTimeMillis()
        val pageCount = estimatePageCount(snapshotJson)
        val updated = if (existing != null) {
            existing.copy(
                snapshotJson = storedSnapshot,
                pageCount = pageCount,
                isSynced = false,
                updatedAt = now
            )
        } else {
            TanBoardEntity(
                id = boardId.ifBlank { "local-${UUID.randomUUID()}" },
                ownerId = ownerId,
                title = defaultTitle,
                snapshotJson = storedSnapshot,
                pageCount = pageCount,
                version = 1,
                isSynced = false,
                isLocalOnly = true,
                updatedAt = now
            )
        }
        dao.upsertBoard(updated)
        updated
    }

    suspend fun renameBoard(boardId: String, newTitle: String): TanBoardEntity? = withContext(Dispatchers.IO) {
        val clean = newTitle.trim().take(120)
        if (clean.isEmpty()) return@withContext null
        val existing = dao.getBoardById(boardId) ?: return@withContext null
        val updated = existing.copy(title = clean, isSynced = false, updatedAt = System.currentTimeMillis())
        dao.upsertBoard(updated)
        updated
    }

    suspend fun deleteBoard(boardId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = dao.getBoardById(boardId)
            if (existing != null && !existing.isLocalOnly) {
                runCatching { api.deleteTanBoard(boardId) }
            }
            dao.deleteBoard(boardId)
        }
    }

    /**
     * Pushes a local board to the Tanweer backend (creating it remotely if local-only,
     * or updating with optimistic concurrency check on `expectedVersion`).
     */
    suspend fun syncBoardToCloud(boardId: String): Result<TanBoardEntity> = withContext(Dispatchers.IO) {
        val local = dao.getBoardById(boardId)
            ?: return@withContext Result.failure(IllegalArgumentException("Board not found locally"))
        val decodedSnapshot = try {
            TanBoardSnapshotCodec.decode(local.snapshotJson)
        } catch (e: TanBoardSnapshotCorruptionException) {
            return@withContext Result.failure(e)
        } catch (e: Exception) {
            return@withContext Result.failure(
                TanBoardSnapshotCorruptionException("SNAPSHOT_CORRUPT:${e.message.orEmpty()}", e)
            )
        }
        val decodedSize = decodedSnapshot.toByteArray(Charsets.UTF_8).size
        if (decodedSize > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES) {
            return@withContext Result.failure(IllegalStateException("LOCAL_ONLY_OVERSIZED:$decodedSize"))
        }
        if (TanBoardSnapshotCodec.isCompressed(local.snapshotJson)) {
            // Never upload the raw local compression wrapper to the backend API.
            return@withContext Result.failure(IllegalStateException("LOCAL_ONLY_OVERSIZED:$decodedSize"))
        }

        runCatching {
            if (local.isLocalOnly) {
                val res = api.createTanBoard(
                    TanBoardCreateRequest(
                        title = local.title,
                        groupId = local.groupId,
                        subjectId = local.subjectId,
                        snapshotJson = local.snapshotJson,
                        pageCount = local.pageCount
                    )
                )
                if (!res.isSuccessful) {
                    throw IllegalStateException("Sync create failed: HTTP ${res.code()}")
                }
                val remote = res.body()?.board ?: throw IllegalStateException("Empty board response")
                val synced = local.copy(
                    id = remote.id,
                    version = remote.version,
                    isSynced = true,
                    isLocalOnly = false,
                    hasConflict = false,
                    updatedAt = remote.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
                if (remote.id != local.id) {
                    dao.deleteBoard(local.id)
                }
                dao.upsertBoard(synced)
                synced
            } else {
                val res = api.updateTanBoard(
                    local.id,
                    TanBoardUpdateRequest(
                        title = local.title,
                        snapshotJson = local.snapshotJson,
                        pageCount = local.pageCount,
                        expectedVersion = local.version
                    )
                )
                when {
                    res.code() == 409 -> {
                        val flagged = local.copy(hasConflict = true, isSynced = false)
                        dao.upsertBoard(flagged)
                        throw IllegalStateException("VERSION_CONFLICT")
                    }
                    !res.isSuccessful -> {
                        throw IllegalStateException("Sync update failed: HTTP ${res.code()}")
                    }
                    else -> {
                        val remote = res.body()?.board ?: throw IllegalStateException("Empty update response")
                        val synced = local.copy(
                            title = remote.title,
                            version = remote.version,
                            isSynced = true,
                            hasConflict = false,
                            updatedAt = remote.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                        dao.upsertBoard(synced)
                        synced
                    }
                }
            }
        }
    }

    suspend fun refreshFromCloud(groupId: String? = null): Result<List<TanBoardSharedEntryDto>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.listTanBoards(groupId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                val body = res.body() ?: return@runCatching emptyList()
                for (dto in body.boards) {
                    val existing = dao.getBoardById(dto.id)
                    if (existing == null || (existing.isSynced && !existing.hasConflict)) {
                        dao.upsertBoard(
                            TanBoardEntity(
                                id = dto.id,
                                ownerId = dto.ownerId,
                                groupId = dto.groupId,
                                subjectId = dto.subjectId,
                                title = dto.title,
                                snapshotJson = dto.snapshotJson ?: existing?.snapshotJson ?: "{}",
                                pageCount = dto.pageCount,
                                version = dto.version,
                                isSynced = true,
                                isLocalOnly = false,
                                hasConflict = false,
                                updatedAt = dto.updatedAt
                            )
                        )
                    }
                }
                body.sharedSessions
            }
        }

    suspend fun fetchBoardSnapshotFromCloud(boardId: String): Result<TanBoardEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.getTanBoard(boardId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                val body = res.body() ?: throw IllegalStateException("Empty response")
                val remote = body.board ?: throw IllegalStateException("Missing board")
                val entity = TanBoardEntity(
                    id = remote.id,
                    ownerId = remote.ownerId,
                    groupId = remote.groupId,
                    subjectId = remote.subjectId,
                    title = remote.title,
                    snapshotJson = remote.snapshotJson ?: "{}",
                    pageCount = remote.pageCount,
                    version = remote.version,
                    isSynced = true,
                    isLocalOnly = false,
                    hasConflict = false,
                    activeSessionId = body.activeSession?.id,
                    shareMode = body.activeSession?.mode,
                    updatedAt = remote.updatedAt
                )
                dao.upsertBoard(entity)
                entity
            }
        }

    suspend fun createShareSession(
        boardId: String,
        groupId: String,
        subjectId: String,
        mode: TanBoardShareMode,
        externalRoomCode: String? = null,
        externalShareUrl: String? = null
    ): Result<TanBoardShareSessionDto> = withContext(Dispatchers.IO) {
        runCatching {
            val current = dao.getBoardById(boardId)
                ?: throw IllegalArgumentException("Board not found")
            val syncedBoard = if (current.isLocalOnly || !current.isSynced) {
                syncBoardToCloud(boardId).getOrThrow()
            } else {
                current
            }
            val cleanRoomCode = TanBoardPathPolicy.extractExternalRoomCode(externalRoomCode, externalShareUrl)
            val canonicalUrl = cleanRoomCode?.let { TanBoardPathPolicy.buildCanonicalShareUrl(it) }
            val res = api.createTanBoardShareSession(
                syncedBoard.id,
                TanBoardCreateShareRequest(
                    groupId = groupId,
                    subjectId = subjectId,
                    mode = mode.apiValue,
                    externalRoomCode = cleanRoomCode,
                    externalShareUrl = canonicalUrl
                )
            )
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
            val session = res.body()?.session ?: throw IllegalStateException("Empty session response")
            dao.upsertBoard(
                syncedBoard.copy(activeSessionId = session.id, shareMode = session.mode, updatedAt = System.currentTimeMillis())
            )
            session
        }
    }

    suspend fun registerGatewayRoom(
        boardId: String,
        groupId: String,
        subjectId: String,
        externalRoomCode: String,
        externalShareUrl: String? = null
    ): Result<TanBoardShareSessionDto> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanCode = TanBoardPathPolicy.extractExternalRoomCode(externalRoomCode, externalShareUrl)
                ?: throw IllegalArgumentException("INVALID_ROOM_CODE")
            val current = dao.getBoardById(boardId)
                ?: throw IllegalArgumentException("Board not found")
            val syncedBoard = if (current.isLocalOnly || !current.isSynced) {
                syncBoardToCloud(boardId).getOrThrow()
            } else {
                current
            }
            val res = api.registerTanBoardGatewayRoom(
                TanBoardRegisterGatewayRequest(
                    boardId = syncedBoard.id,
                    groupId = groupId,
                    subjectId = subjectId,
                    externalRoomCode = cleanCode,
                    externalShareUrl = TanBoardPathPolicy.buildCanonicalShareUrl(cleanCode)
                )
            )
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
            val session = res.body()?.session ?: throw IllegalStateException("Empty gateway session response")
            dao.upsertBoard(
                syncedBoard.copy(
                    activeSessionId = session.id,
                    shareMode = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            session
        }
    }

    suspend fun listActiveRooms(): Result<List<TanBoardActiveRoomDto>> = withContext(Dispatchers.IO) {
        runCatching {
            val res = api.listActiveTanBoardRooms()
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
            res.body()?.rooms ?: emptyList()
        }
    }

    suspend fun updateShareMode(sessionId: String, boardId: String, mode: TanBoardShareMode): Result<TanBoardShareSessionDto> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.updateTanBoardShareSessionMode(sessionId, TanBoardShareModeRequest(mode.apiValue))
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                val session = res.body()?.session ?: throw IllegalStateException("Empty session response")
                dao.getBoardById(boardId)?.let {
                    dao.upsertBoard(it.copy(shareMode = session.mode, updatedAt = System.currentTimeMillis()))
                }
                session
            }
        }

    suspend fun closeShareSession(sessionId: String, boardId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.closeTanBoardShareSession(sessionId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                dao.getBoardById(boardId)?.let {
                    dao.upsertBoard(it.copy(activeSessionId = null, shareMode = null, updatedAt = System.currentTimeMillis()))
                }
                Unit
            }
        }

    suspend fun joinShareSession(sessionId: String): Result<TanBoardShareResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.joinTanBoardShareSession(sessionId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                val body = res.body() ?: throw IllegalStateException("Empty join response")
                val board = body.board
                val session = body.session
                if (board != null && session != null) {
                    dao.upsertBoard(
                        TanBoardEntity(
                            id = board.id,
                            ownerId = board.ownerId,
                            groupId = board.groupId,
                            subjectId = board.subjectId,
                            title = board.title,
                            snapshotJson = board.snapshotJson ?: "{}",
                            pageCount = board.pageCount,
                            version = board.version,
                            isSynced = true,
                            isLocalOnly = false,
                            hasConflict = false,
                            activeSessionId = session.id,
                            shareMode = session.mode,
                            updatedAt = board.updatedAt
                        )
                    )
                }
                body
            }
        }

    suspend fun listGroupActiveSessions(groupId: String): Result<List<TanBoardShareSessionDto>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.listGroupTanBoardSessions(groupId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                res.body()?.sessions ?: emptyList()
            }
        }

    suspend fun getSessionDetail(sessionId: String): Result<TanBoardSessionDetailResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = api.getTanBoardShareSession(sessionId)
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
                res.body() ?: throw IllegalStateException("Empty session detail")
            }
        }

    /**
     * Optional legacy/audit compatibility helper for `tanboard_ops` / `POST /sessions/:id/ops`.
     * NOT used as a parallel live drawing sync engine alongside the official external
     * Spahboard sharing provider (`spahboard-meeting.ninjascribe.workers.dev`); zero UI callers
     * invoke this path so there is no dual-write conflict.
     */
    suspend fun queueAndFlushOp(
        sessionId: String,
        boardId: String,
        opType: String,
        payloadJson: String,
        baseVersion: Int
    ): Result<Int> = withContext(Dispatchers.IO) {
        val op = TanBoardPendingOpEntity(
            clientOpId = "op-${UUID.randomUUID()}",
            sessionId = sessionId,
            boardId = boardId,
            opType = opType,
            payloadJson = payloadJson,
            baseVersion = baseVersion
        )
        dao.enqueuePendingOp(op)
        flushPendingOps(sessionId)
    }

    /**
     * Flushes queued legacy/audit operations for [sessionId]. Not invoked during official
     * Spahboard live room sessions.
     */
    suspend fun flushPendingOps(sessionId: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val pending = dao.getPendingOps(sessionId)
            if (pending.isEmpty()) return@runCatching 0
            val res = api.postTanBoardSessionOps(
                sessionId,
                TanBoardPostOpsRequest(
                    ops = pending.map {
                        TanBoardOpPayloadDto(
                            clientOpId = it.clientOpId,
                            opType = it.opType,
                            payloadJson = it.payloadJson,
                            baseVersion = it.baseVersion
                        )
                    }
                )
            )
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code()}")
            val body = res.body() ?: return@runCatching 0
            val ackIds = body.accepted.map { it.clientOpId }
            if (ackIds.isNotEmpty()) {
                dao.deletePendingOps(ackIds)
            }
            body.boardVersion
        }
    }

    companion object {
        fun estimatePageCount(snapshotJson: String): Int = runCatching {
            val root = JSONObject(snapshotJson)
            root.optJSONArray("pages")?.length()?.coerceAtLeast(1) ?: 1
        }.getOrDefault(1)
    }
}
