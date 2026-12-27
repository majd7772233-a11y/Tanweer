package com.magd.tanweer.data.tanboard

import com.magd.tanweer.data.local.TanBoardEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Application-scoped save coordinator ensuring TanBoard snapshots are committed
 * to Room safely even if the user navigates away, pauses, or switches boards.
 *
 * Guarantees:
 * - Each `requestId` maps to a single [PendingEntry]; duplicate `requestId`s never
 *   overwrite an active [CompletableDeferred] or corrupt [activeCount].
 * - [recentAcks] retains bounded completed ACKs and [PendingEntry.deferred] is completed
 *   BEFORE removing from [inFlight], eliminating the race where a fast save finishes
 *   before [awaitSaveRequest] is called.
 * - [SaveAck] carries `boardId` so callers and JS never apply a late ACK to a different board.
 * - Local Room commit ACK completes immediately; optional cloud sync runs independently in
 *   the background and updates [syncStatus] (`LOCAL_SAVED` / `CLOUD_SYNCED` / `CLOUD_PENDING` / `CONFLICT`).
 * - [awaitSaveRequest] returns `SaveAck.Failed(..., "SAVE_TIMEOUT")` on timeout instead of `null`.
 */
class TanBoardSaveCoordinator(
    private val repository: TanBoardRepository,
    private val isOnlineProvider: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    sealed class SaveAck {
        abstract val requestId: String
        abstract val boardId: String

        data class Committed(
            override val requestId: String,
            override val boardId: String,
            val board: TanBoardEntity,
            val cloudSynced: Boolean,
            val cloudSyncError: String? = null
        ) : SaveAck()

        data class Failed(
            override val requestId: String,
            override val boardId: String,
            val errorCode: String
        ) : SaveAck()
    }

    private class PendingEntry(
        val boardId: String = "",
        val deferred: CompletableDeferred<SaveAck> = CompletableDeferred(),
        val started: AtomicBoolean = AtomicBoolean(false),
        val countedActive: AtomicBoolean = AtomicBoolean(false)
    )

    private val inFlight = ConcurrentHashMap<String, PendingEntry>()
    private val recentAcks = ConcurrentHashMap<String, SaveAck>()
    private val recentAckOrder = ConcurrentLinkedQueue<String>()
    private val activeCount = AtomicInteger(0)
    private val boardSyncSeq = ConcurrentHashMap<String, Long>()

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _lastSavedBoard = MutableStateFlow<TanBoardEntity?>(null)
    val lastSavedBoard: StateFlow<TanBoardEntity?> = _lastSavedBoard.asStateFlow()

    private val _syncStatus = MutableStateFlow(TanBoardSyncStatus.IDLE)
    val syncStatus: StateFlow<TanBoardSyncStatus> = _syncStatus.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _cloudSyncError = MutableStateFlow<String?>(null)
    val cloudSyncError: StateFlow<String?> = _cloudSyncError.asStateFlow()

    /**
     * Pre-registers a `requestId` BEFORE dispatching a JS save event so awaiting
     * that specific `requestId` cannot race past an empty `inFlight` map.
     *
     * @return true if newly registered, false if `requestId` is blank or already tracked.
     */
    fun registerPendingRequest(requestId: String, boardId: String = ""): Boolean {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty() || recentAcks.containsKey(cleanId)) return false
        val newEntry = PendingEntry(boardId = boardId)
        return inFlight.putIfAbsent(cleanId, newEntry) == null
    }

    /**
     * Completes and cleans up a request that was rejected or skipped before starting
     * (e.g., JS returned `EMPTY_SNAPSHOT` or `PAYLOAD_TOO_LARGE`).
     */
    fun failRequest(
        requestId: String,
        errorCode: String,
        boardId: String = "",
        onComplete: (SaveAck) -> Unit = {}
    ) {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty()) return
        val entry = inFlight[cleanId]
        val resolvedBoardId = boardId.ifBlank { entry?.boardId.orEmpty() }
        val ack = SaveAck.Failed(cleanId, resolvedBoardId, errorCode)
        _lastError.value = errorCode
        recordRecentAck(cleanId, ack)
        if (entry != null) {
            entry.deferred.complete(ack)
            inFlight.remove(cleanId, entry)
            decrementActiveIfNeeded(entry)
        }
        onComplete(ack)
    }

    fun enqueueSave(
        requestId: String,
        boardId: String,
        snapshotJson: String,
        ownerId: String,
        defaultTitle: String,
        allowCloudSync: Boolean,
        allowCompressedLocal: Boolean = false,
        onComplete: (SaveAck) -> Unit = {}
    ): Boolean {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty()) {
            _lastError.value = "INVALID_REQUEST_ID"
            onComplete(SaveAck.Failed("", boardId, "INVALID_REQUEST_ID"))
            return false
        }

        // Duplicate completed requestId must never re-execute.
        if (recentAcks.containsKey(cleanId)) {
            return false
        }

        val byteLength = snapshotJson.toByteArray(Charsets.UTF_8).size
        val maxAllowed = if (allowCompressedLocal) {
            TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES
        } else {
            TanBoardPathPolicy.MAX_SNAPSHOT_BYTES
        }
        if (snapshotJson.isBlank() || byteLength > maxAllowed) {
            val code = if (snapshotJson.isBlank()) "EMPTY_SNAPSHOT" else "PAYLOAD_TOO_LARGE"
            failRequest(cleanId, code, boardId, onComplete)
            return false
        }
        val isOversizedForCloud = byteLength > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES

        val candidate = PendingEntry(boardId = boardId)
        val entry = inFlight.putIfAbsent(cleanId, candidate) ?: candidate

        // Reject duplicate execution for the same requestId without overwriting the Deferred or activeCount
        if (!entry.started.compareAndSet(false, true)) {
            return false
        }

        if (entry.countedActive.compareAndSet(false, true)) {
            if (activeCount.incrementAndGet() > 0) {
                _isSaving.value = true
            }
        }

        scope.launch {
            var localSavedBoard: TanBoardEntity? = null
            val ack: SaveAck = try {
                val saved = repository.saveLocalSnapshot(
                    boardId = boardId,
                    snapshotJson = snapshotJson,
                    ownerId = ownerId,
                    defaultTitle = defaultTitle,
                    allowCompressedLocal = allowCompressedLocal
                )
                localSavedBoard = saved
                _lastSavedBoard.value = saved
                _lastError.value = null
                _cloudSyncError.value = if (isOversizedForCloud) "LOCAL_ONLY_OVERSIZED" else null
                _syncStatus.value = when {
                    saved.hasConflict -> TanBoardSyncStatus.CONFLICT
                    isOversizedForCloud -> TanBoardSyncStatus.LOCAL_SAVED
                    allowCloudSync && isOnlineProvider() -> TanBoardSyncStatus.CLOUD_PENDING
                    else -> TanBoardSyncStatus.LOCAL_SAVED
                }
                SaveAck.Committed(
                    requestId = cleanId,
                    boardId = saved.id,
                    board = saved,
                    cloudSynced = false,
                    cloudSyncError = if (isOversizedForCloud) "LOCAL_ONLY_OVERSIZED" else null
                )
            } catch (e: Exception) {
                val errCode = e.message?.substringBefore(':') ?: "SAVE_FAILED"
                _lastError.value = errCode
                SaveAck.Failed(cleanId, boardId.ifBlank { entry.boardId }, errCode)
            }

            // Record ACK and complete Deferred BEFORE removing from inFlight so callers never miss a fast commit.
            recordRecentAck(cleanId, ack)
            entry.deferred.complete(ack)
            inFlight.remove(cleanId, entry)
            decrementActiveIfNeeded(entry)
            onComplete(ack)

            // Run optional cloud sync independently AFTER acknowledging the local Room commit.
            val savedForCloud = localSavedBoard
            if (savedForCloud != null && allowCloudSync && !isOversizedForCloud && isOnlineProvider()) {
                val seq = boardSyncSeq.compute(savedForCloud.id) { _, prev -> (prev ?: 0L) + 1L } ?: 1L
                scope.launch {
                    repository.syncBoardToCloud(savedForCloud.id)
                        .onSuccess { syncedBoard ->
                            val isLatestForBoard = boardSyncSeq[savedForCloud.id] == seq
                            if (isLatestForBoard) {
                                _cloudSyncError.value = null
                                _syncStatus.value = if (syncedBoard.hasConflict) {
                                    TanBoardSyncStatus.CONFLICT
                                } else {
                                    TanBoardSyncStatus.CLOUD_SYNCED
                                }
                                _lastSavedBoard.value = syncedBoard
                            }
                        }
                        .onFailure { err ->
                            val isLatestForBoard = boardSyncSeq[savedForCloud.id] == seq
                            if (isLatestForBoard) {
                                val syncErr = err.message?.substringBefore(':') ?: "CLOUD_SYNC_FAILED"
                                _cloudSyncError.value = syncErr
                                _syncStatus.value = if (syncErr.contains("CONFLICT", ignoreCase = true)) {
                                    TanBoardSyncStatus.CONFLICT
                                } else {
                                    TanBoardSyncStatus.CLOUD_PENDING
                                }
                            }
                        }
                }
            }
        }
        return true
    }

    /**
     * Waits specifically for [requestId] to finish.
     * Never returns null on timeout — returns [SaveAck.Failed] with `"SAVE_TIMEOUT"`.
     */
    suspend fun awaitSaveRequest(requestId: String, timeoutMs: Long = 3_500L): SaveAck {
        val cleanId = requestId.trim()
        recentAcks[cleanId]?.let { return it }
        val entry = inFlight[cleanId]
        if (entry == null) {
            recentAcks[cleanId]?.let { return it }
            return SaveAck.Failed(cleanId, "", "REQUEST_NOT_FOUND")
        }
        val result = withTimeoutOrNull(timeoutMs) {
            entry.deferred.await()
        }
        if (result != null) return result
        recentAcks[cleanId]?.let { return it }

        val timeoutAck = SaveAck.Failed(cleanId, entry.boardId, "SAVE_TIMEOUT")
        if (!entry.started.get()) {
            // Timed out before JS delivered a snapshot; clean up to avoid leaks.
            recordRecentAck(cleanId, timeoutAck)
            entry.deferred.complete(timeoutAck)
            inFlight.remove(cleanId, entry)
        }
        return timeoutAck
    }

    suspend fun awaitPendingSaves(timeoutMs: Long = 5_000L): Boolean {
        val snapshot = inFlight.values.toList()
        if (snapshot.isEmpty()) return true
        val completed = withTimeoutOrNull(timeoutMs) {
            snapshot.forEach { it.deferred.await() }
            true
        }
        return completed == true
    }

    fun hasPendingSaves(): Boolean = inFlight.isNotEmpty()

    fun getActiveCount(): Int = activeCount.get()

    fun resetForAccountSwitch() {
        _lastSavedBoard.value = null
        _lastError.value = null
        _cloudSyncError.value = null
        _syncStatus.value = TanBoardSyncStatus.IDLE
        boardSyncSeq.clear()
    }

    private fun recordRecentAck(requestId: String, ack: SaveAck) {
        if (requestId.isEmpty()) return
        if (recentAcks.putIfAbsent(requestId, ack) == null) {
            recentAckOrder.offer(requestId)
            while (recentAckOrder.size > MAX_RECENT_ACKS) {
                val oldest = recentAckOrder.poll() ?: break
                recentAcks.remove(oldest)
            }
        }
    }

    private fun decrementActiveIfNeeded(entry: PendingEntry) {
        if (entry.countedActive.compareAndSet(true, false)) {
            if (activeCount.decrementAndGet() <= 0) {
                activeCount.set(0)
                _isSaving.value = false
            }
        }
    }

    companion object {
        private const val MAX_RECENT_ACKS = 64
    }
}
