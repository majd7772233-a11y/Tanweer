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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Application-scoped save coordinator ensuring TanBoard snapshots are committed
 * to Room safely even if the user navigates away, pauses, or switches boards.
 *
 * Guarantees:
 * - Each `requestId` maps to a single [PendingEntry]; duplicate `requestId`s never
 *   overwrite an active [CompletableDeferred] or corrupt [activeCount].
 * - [registerPendingRequest] allows callers to register BEFORE dispatching JS so
 *   [awaitSaveRequest] never suffers a race where `inFlight` appears empty.
 * - Local Room commit is acknowledged independently from optional cloud sync failure.
 */
class TanBoardSaveCoordinator(
    private val repository: TanBoardRepository,
    private val isOnlineProvider: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    sealed class SaveAck {
        data class Committed(
            val requestId: String,
            val board: TanBoardEntity,
            val cloudSynced: Boolean,
            val cloudSyncError: String? = null
        ) : SaveAck()

        data class Failed(
            val requestId: String,
            val errorCode: String
        ) : SaveAck()
    }

    private class PendingEntry(
        val deferred: CompletableDeferred<SaveAck> = CompletableDeferred(),
        val started: AtomicBoolean = AtomicBoolean(false),
        val countedActive: AtomicBoolean = AtomicBoolean(false)
    )

    private val inFlight = ConcurrentHashMap<String, PendingEntry>()
    private val activeCount = AtomicInteger(0)

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _lastSavedBoard = MutableStateFlow<TanBoardEntity?>(null)
    val lastSavedBoard: StateFlow<TanBoardEntity?> = _lastSavedBoard.asStateFlow()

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
    fun registerPendingRequest(requestId: String): Boolean {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty()) return false
        val newEntry = PendingEntry()
        val existing = inFlight.putIfAbsent(cleanId, newEntry)
        return existing == null
    }

    /**
     * Completes and cleans up a request that was rejected or skipped before starting
     * (e.g., JS returned `EMPTY_SNAPSHOT` or `PAYLOAD_TOO_LARGE`).
     */
    fun failRequest(
        requestId: String,
        errorCode: String,
        onComplete: (SaveAck) -> Unit = {}
    ) {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty()) return
        val ack = SaveAck.Failed(cleanId, errorCode)
        _lastError.value = errorCode
        val entry = inFlight.remove(cleanId)
        if (entry != null) {
            decrementActiveIfNeeded(entry)
            entry.deferred.complete(ack)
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
        onComplete: (SaveAck) -> Unit = {}
    ): Boolean {
        val cleanId = requestId.trim()
        if (cleanId.isEmpty()) {
            _lastError.value = "INVALID_REQUEST_ID"
            onComplete(SaveAck.Failed("", "INVALID_REQUEST_ID"))
            return false
        }

        val byteLength = snapshotJson.toByteArray(Charsets.UTF_8).size
        if (snapshotJson.isBlank() || byteLength > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES) {
            val code = if (snapshotJson.isBlank()) "EMPTY_SNAPSHOT" else "PAYLOAD_TOO_LARGE"
            failRequest(cleanId, code, onComplete)
            return false
        }

        val candidate = PendingEntry()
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
            val ack: SaveAck = try {
                val saved = repository.saveLocalSnapshot(
                    boardId = boardId,
                    snapshotJson = snapshotJson,
                    ownerId = ownerId,
                    defaultTitle = defaultTitle
                )
                var finalBoard = saved
                var synced = false
                var syncErr: String? = null
                if (allowCloudSync && isOnlineProvider()) {
                    repository.syncBoardToCloud(saved.id)
                        .onSuccess {
                            finalBoard = it
                            synced = true
                            _cloudSyncError.value = null
                        }
                        .onFailure { err ->
                            syncErr = err.message?.substringBefore(':') ?: "CLOUD_SYNC_FAILED"
                            _cloudSyncError.value = syncErr
                        }
                }
                _lastSavedBoard.value = finalBoard
                _lastError.value = null
                SaveAck.Committed(cleanId, finalBoard, synced, syncErr)
            } catch (e: Exception) {
                val errCode = e.message?.substringBefore(':') ?: "SAVE_FAILED"
                _lastError.value = errCode
                SaveAck.Failed(cleanId, errCode)
            } finally {
                inFlight.remove(cleanId, entry)
                decrementActiveIfNeeded(entry)
            }
            entry.deferred.complete(ack)
            onComplete(ack)
        }
        return true
    }

    /**
     * Waits specifically for [requestId] to finish.
     * Returns null if [requestId] was not registered or timed out before completing.
     */
    suspend fun awaitSaveRequest(requestId: String, timeoutMs: Long = 3_500L): SaveAck? {
        val cleanId = requestId.trim()
        val entry = inFlight[cleanId] ?: return null
        val result = withTimeoutOrNull(timeoutMs) {
            entry.deferred.await()
        }
        if (result == null && !entry.started.get()) {
            // Timed out before JS ever delivered a snapshot for this requestId; clean up to avoid leaks.
            inFlight.remove(cleanId, entry)
            entry.deferred.complete(SaveAck.Failed(cleanId, "SAVE_TIMEOUT"))
            return SaveAck.Failed(cleanId, "SAVE_TIMEOUT")
        }
        return result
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

    private fun decrementActiveIfNeeded(entry: PendingEntry) {
        if (entry.countedActive.compareAndSet(true, false)) {
            if (activeCount.decrementAndGet() <= 0) {
                activeCount.set(0)
                _isSaving.value = false
            }
        }
    }
}
