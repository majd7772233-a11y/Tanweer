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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Application-scoped save coordinator ensuring TanBoard snapshots are committed
 * to Room safely even if the user navigates away, pauses, or switches boards.
 *
 * Emits ack results strictly AFTER Room persistence finishes (never before!).
 */
class TanBoardSaveCoordinator(
    private val repository: TanBoardRepository,
    private val isOnlineProvider: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    sealed class SaveAck {
        data class Committed(val requestId: String, val board: TanBoardEntity, val cloudSynced: Boolean) : SaveAck()
        data class Failed(val requestId: String, val errorCode: String) : SaveAck()
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<SaveAck>>()
    private val activeCount = AtomicInteger(0)

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _lastSavedBoard = MutableStateFlow<TanBoardEntity?>(null)
    val lastSavedBoard: StateFlow<TanBoardEntity?> = _lastSavedBoard.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun enqueueSave(
        requestId: String,
        boardId: String,
        snapshotJson: String,
        ownerId: String,
        defaultTitle: String,
        allowCloudSync: Boolean,
        onComplete: (SaveAck) -> Unit = {}
    ): Boolean {
        val byteLength = snapshotJson.toByteArray(Charsets.UTF_8).size
        if (snapshotJson.isBlank() || byteLength > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES) {
            val code = if (snapshotJson.isBlank()) "EMPTY_SNAPSHOT" else "PAYLOAD_TOO_LARGE"
            _lastError.value = code
            onComplete(SaveAck.Failed(requestId, code))
            return false
        }

        val deferred = CompletableDeferred<SaveAck>()
        inFlight[requestId] = deferred
        if (activeCount.incrementAndGet() > 0) {
            _isSaving.value = true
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
                if (allowCloudSync && isOnlineProvider()) {
                    repository.syncBoardToCloud(saved.id).onSuccess {
                        finalBoard = it
                        synced = true
                    }
                }
                _lastSavedBoard.value = finalBoard
                _lastError.value = null
                SaveAck.Committed(requestId, finalBoard, synced)
            } catch (e: Exception) {
                val errCode = e.message?.substringBefore(':') ?: "SAVE_FAILED"
                _lastError.value = errCode
                SaveAck.Failed(requestId, errCode)
            } finally {
                inFlight.remove(requestId)
                if (activeCount.decrementAndGet() <= 0) {
                    activeCount.set(0)
                    _isSaving.value = false
                }
            }
            deferred.complete(ack)
            onComplete(ack)
        }
        return true
    }

    suspend fun awaitPendingSaves(timeoutMs: Long = 5_000L): Boolean {
        val snapshot = inFlight.values.toList()
        if (snapshot.isEmpty()) return true
        val completed = withTimeoutOrNull(timeoutMs) {
            snapshot.forEach { it.await() }
            true
        }
        return completed == true
    }

    fun hasPendingSaves(): Boolean = inFlight.isNotEmpty()
}
