package com.magd.tanweer.data.sync

import androidx.room.withTransaction
import android.content.Context
import android.util.Log
import com.magd.tanweer.R
import com.magd.tanweer.data.local.OutboxDao
import com.magd.tanweer.data.local.OutboxEntity
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.PermanentHttpFailureException
import com.magd.tanweer.data.remote.PostMessageRequest
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.data.remote.isRetryableHttpStatus
import com.magd.tanweer.util.AppLocaleManager
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID

data class SyncErrorInfo(
    val operation: String,
    val entityId: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Unified Mutation Queue (Point 41, 42, 43):
 * Provides a single, deterministic engine for all offline actions, mutations,
 * retries with exponential backoff, chat timeout reconciliation, and real error reporting.
 */
class UnifiedMutationQueue private constructor(
    private val db: TanweerDatabase,
    private val api: TanweerApiService = NetworkModule.apiService
) {
    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var periodicJob: Job? = null

    private val _isDraining = MutableStateFlow(false)
    val isDraining: StateFlow<Boolean> = _isDraining.asStateFlow()
    private val drainMutex = Mutex()

    private val _syncErrors = MutableSharedFlow<SyncErrorInfo>(extraBufferCapacity = 64)
    val syncErrors: SharedFlow<SyncErrorInfo> = _syncErrors.asSharedFlow()

    private val outboxDao: OutboxDao = db.outboxDao()

    @Volatile
    var isAutoSyncEnabled: Boolean = true

    @Volatile
    var isDrainAllowed: Boolean = false

    var onRetryHomework: (suspend (String) -> Result<Unit>)? = null
    var onRetryContent: (suspend (String) -> Result<Unit>)? = null

    init {
        start()
        scope.launch {
            try {
                val recovered = outboxDao.resetAllStuckSyncingOnStartup()
                if (recovered > 0) {
                    Log.i("UnifiedMutationQueue", "Recovered $recovered stuck SYNCING items on queue startup")
                }
            } catch (e: Exception) {
                Log.e("UnifiedMutationQueue", "Error recovering stuck syncing items on startup", e)
            }
        }
    }

    @Synchronized
    fun start() {
        if (periodicJob?.isActive == true) return
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }
        periodicJob = scope.launch {
            while (isActive) {
                delay(30_000) // Every 30 seconds
                if (isAutoSyncEnabled) {
                    drainQueue()
                    reconcileChatMessages()
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        periodicJob?.cancel()
        periodicJob = null
        _isDraining.value = false
    }

    suspend fun stopAndAwait() {
        val oldScope: CoroutineScope
        synchronized(this) {
            isDrainAllowed = false
            periodicJob?.cancel()
            periodicJob = null
            oldScope = scope
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }
        oldScope.coroutineContext[Job]?.cancelAndJoin()
        drainMutex.withLock { /* wait for an external drain */ }
        _isDraining.value = false
    }

    companion object {
        @Volatile
        private var INSTANCE: UnifiedMutationQueue? = null

        fun getInstance(
            db: TanweerDatabase,
            api: TanweerApiService = NetworkModule.apiService
        ): UnifiedMutationQueue {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: UnifiedMutationQueue(db, api).also { INSTANCE = it }
            }
        }

        fun normalizeLegacyOperation(item: OutboxEntity): OutboxEntity {
            val payload = runCatching { JSONObject(item.payloadJson) }.getOrNull()

            val normalizedType = when {
                item.entityType == "HOMEWORK" && (payload?.has("isCompleted") == true || item.operation == "TOGGLE" || item.operation == "UPDATE") -> "HOMEWORK_TOGGLE"
                item.entityType == "HOMEWORK" && (item.operation == "CREATE" || payload?.has("title") == true) -> "HOMEWORK_CREATE"
                item.entityType == "EXAM" && (payload?.has("isCompleted") == true || item.operation == "TOGGLE") -> "EXAM_TOGGLE"
                item.entityType == "EXAM" && item.operation == "DELETE" -> "EXAM_DELETE"
                item.entityType == "EXAM" && (item.operation == "CREATE" || payload?.has("examDate") == true) -> "EXAM_CREATE"
                item.entityType == "CONTENT" || item.entityType == "LESSON" -> "LESSON_CREATE"
                item.entityType == "COMMENT" -> "ISSUE_COMMENT_CREATE"
                item.entityType == "ISSUE" && item.operation == "DELETE" -> "ISSUE_DELETE"
                item.entityType == "ISSUE" -> "ISSUE_CREATE"
                item.entityType == "EVENT" -> "EVENT_CREATE"
                item.entityType == "CORRECTION" -> "CORRECTION_REQUEST"
                item.entityType == "SCHEDULE_SLOT" && item.operation == "DELETE" -> "SCHEDULE_SLOT_DELETE"
                item.entityType == "SCHEDULE_SLOT" -> "SCHEDULE_SLOT_UPDATE"
                item.entityType == "CHAT" || item.entityType == "MESSAGE" -> "CHAT_MESSAGE"
                else -> item.entityType
            }

            return if (normalizedType != item.entityType) {
                item.copy(entityType = normalizedType)
            } else {
                item
            }
        }
    }

    /**
     * Enqueues an offline action into the outbox with real error monitoring.
     */
    suspend fun enqueue(
        entityType: String,
        entityId: String,
        operation: String,
        payloadJson: String
    ): OutboxEntity = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val outboxItem = OutboxEntity(
            id = "ob_${entityType.lowercase()}_${entityId}_${UUID.randomUUID()}",
            entityType = entityType,
            entityId = entityId,
            operation = operation,
            payloadJson = payloadJson,
            status = "PENDING",
            attempts = 0,
            createdAt = now
        )
        outboxDao.insertOutbox(outboxItem)
        if (isAutoSyncEnabled) {
            triggerDrain()
        }
        outboxItem
    }

    fun triggerDrain() {
        scope.launch {
            drainQueue()
        }
    }

    /**
     * FAILED mutations are terminal for automatic drains. A user-initiated retry
     * explicitly resets their retry budget and returns them to the PENDING queue.
     */
    suspend fun retryFailedMutations(entityId: String? = null): Int = withContext(Dispatchers.IO) {
        if (entityId != null && entityId.isBlank()) return@withContext 0
        val failedExamCreates = outboxDao.getFailedExamCreateItems(entityId)
        val failedIssueDeletes = outboxDao.getFailedIssueDeleteItems(entityId)
        val requeued = outboxDao.requeueFailedItems(entityId)
        if (requeued > 0) {
            failedIssueDeletes.forEach { failed ->
                db.issueDao().updateIssueSyncStatus(failed.entityId, "DELETE_PENDING")
            }
            failedExamCreates.distinctBy { it.entityId }.forEach { failed ->
                db.examDao().updateSyncStatus(failed.entityId, "PENDING")
            }
            triggerDrain()
        }
        requeued
    }
    suspend fun retryFailedExamCreate(entityId: String): Int = withContext(Dispatchers.IO) {
        if (entityId.isBlank()) return@withContext 0

        val requeued = db.withTransaction {
            val count = outboxDao.requeueFailedExamCreate(entityId)
            if (count > 0) {
                db.examDao().updateSyncStatus(entityId, "PENDING")
            }
            count
        }

        if (requeued > 0) triggerDrain()
        requeued
    }
    private suspend fun mutationEntityKey(item: OutboxEntity): String? {
        val parentIssueId = if (item.entityType == "ISSUE_COMMENT" || item.entityType == "ISSUE_COMMENT_CREATE") {
            db.issueDao().getCommentById(item.entityId)?.issueId
        } else {
            null
        }
        return com.magd.tanweer.util.IssueMutationOrderingPolicy.entityKey(
            item.entityType,
            item.entityId,
            parentIssueId
        )
    }

    /**
     * Drains all pending items in the outbox queue using unified execution and atomic reservation.
     */
    suspend fun drainQueue(): Int = withContext(Dispatchers.IO) {
        drainMutex.withLock {
            if (!isDrainAllowed) {
                Log.d("UnifiedMutationQueue", "Drain blocked: awaiting data_generation verification")
                return@withLock 0
            }
            if (_isDraining.value) return@withLock 0
            _isDraining.value = true
            var processedCount = 0
            try {
                outboxDao.recoverStuckSyncingItems(now = System.currentTimeMillis(), timeoutMs = 60_000L)
                val pendingItems = outboxDao.getPendingItemsSync()
                val blockedEntities = mutableSetOf<String>()
                for (rawItem in pendingItems) {
                    if (!isDrainAllowed) break
                    val currentItem = outboxDao.getOutboxItemById(rawItem.id) ?: continue
                    val item = normalizeLegacyOperation(currentItem)
                    val entityKey = mutationEntityKey(item)

                    // Mutations for one entity are ordered within its own domain. An
                    // earlier retry/backoff or in-flight claim blocks later mutations
                    // for the same entity type and ID, without blocking another domain.
                    if (entityKey != null && entityKey in blockedEntities) continue

                    val backoffMs = (1000L * (1 shl item.attempts.coerceAtMost(5))).coerceIn(2000L, 60_000L)
                    val now = System.currentTimeMillis()
                    if (item.attempts > 0 && (now - item.lastAttemptAt < backoffMs)) {
                        if (entityKey != null) blockedEntities.add(entityKey)
                        continue
                    }
                    if (outboxDao.claimPendingItem(item.id, now) <= 0) {
                        if (entityKey != null) blockedEntities.add(entityKey)
                        continue
                    }
                    if (executeMutation(item)) {
                        processedCount++
                    } else if (entityKey != null) {
                        blockedEntities.add(entityKey)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("UnifiedMutationQueue", "Error during outbox drain", e)
                _syncErrors.emit(
                    SyncErrorInfo(
                        operation = "DRAIN_QUEUE",
                        entityId = "all",
                        message = e.localizedMessage ?: AppLocaleManager.str(R.string.queue_non_pending_sync_err, "حدث خطأ أثناء مزامنة البيانات غير المعلقة")
                    )
                )
            } finally {
                _isDraining.value = false
            }
            processedCount
        }
    }

    private suspend fun executeMutation(item: OutboxEntity): Boolean {
        return try {
            when (item.entityType) {
                "CHAT_MESSAGE" -> {
                    val obj = JSONObject(item.payloadJson)
                    val text = obj.optString("text", "")
                    val groupId = obj.optString("groupId", "")
                    val res = api.postGroupMessage(groupId, PostMessageRequest(id = item.entityId, text = text))
                    if (res.isSuccessful && res.body()?.confirmsMessage(item.entityId, groupId, text) == true) {
                        db.chatDao().updateMessageStatus(item.entityId, "SENT")
                        outboxDao.deleteOutbox(item.id)
                        true
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_chat_send_err, "خطأ في إرسال الرسالة (%1\$d)", res.code()))
                        false
                    }
                }
                "HOMEWORK_UPLOAD", "HOMEWORK_CREATE" -> {
                    val retryFunc = onRetryHomework
                    if (retryFunc != null) {
                        val res = retryFunc(item.entityId)
                        if (res.isSuccess) {
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            val failure = res.exceptionOrNull()
                            if (failure is PermanentHttpFailureException) {
                                handleMutationFailure(item, failure.message ?: AppLocaleManager.str(R.string.queue_hw_sync_rejected, "رفض الخادم مزامنة الواجب"))
                                outboxDao.deleteOutbox(item.id)
                                db.homeworkDao().updateSyncStatus(item.entityId, "FAILED")
                                true
                            } else {
                                handleMutationFailure(item, failure?.message ?: AppLocaleManager.str(R.string.queue_hw_sync_failed, "فشل مزامنة الواجب مع الخادم"))
                                false
                            }
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_hw_engine_not_ready, "محرك رفع الواجبات غير مهيأ بعد"))
                        false
                    }
                }
                "CONTENT_UPLOAD", "LESSON_CREATE" -> {
                    val retryFunc = onRetryContent
                    if (retryFunc != null) {
                        val res = retryFunc(item.entityId)
                        if (res.isSuccess) {
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            val failure = res.exceptionOrNull()
                            if (failure is PermanentHttpFailureException) {
                                handleMutationFailure(item, failure.message ?: AppLocaleManager.str(R.string.queue_lesson_sync_rejected, "رفض الخادم مزامنة الدرس"))
                                outboxDao.deleteOutbox(item.id)
                                db.contentDao().updateSyncStatus(item.entityId, "FAILED")
                                true
                            } else {
                                handleMutationFailure(item, failure?.message ?: AppLocaleManager.str(R.string.queue_lesson_sync_failed, "فشل مزامنة الدرس مع الخادم"))
                                false
                            }
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_lesson_engine_not_ready, "محرك رفع الدروس غير مهيأ بعد"))
                        false
                    }
                }
                "HOMEWORK_TOGGLE" -> {
                    val obj = runCatching { JSONObject(item.payloadJson) }.getOrNull()
                    val isCompleted = if (obj != null && obj.has("isCompleted")) obj.optBoolean("isCompleted") else null
                    val req = isCompleted?.let { com.magd.tanweer.data.remote.ToggleCompletionRequest(it) }
                    val res = api.toggleHomework(item.entityId, req)
                    if (res.isSuccessful || res.code() == 404) {
                        outboxDao.deleteOutbox(item.id)
                        true
                    } else if (!isRetryableHttpStatus(res.code())) {
                        val currentUserId = db.userDao().getUserSync()?.id ?: ""
                        if (currentUserId.isNotBlank() && isCompleted != null) {
                            if (isCompleted) {
                                db.homeworkDao().deleteCompletion(item.entityId, currentUserId)
                            } else {
                                db.homeworkDao().insertCompletion(com.magd.tanweer.data.local.HomeworkCompletionEntity(homeworkId = item.entityId, userId = currentUserId))
                            }
                        }
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_hw_toggle_rejected, "رفض الخادم تغيير حالة الواجب (HTTP %1\$d)", res.code()))
                        outboxDao.deleteOutbox(item.id)
                        false
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_hw_toggle_failed, "فشل مزامنة حالة الواجب مع الخادم (%1\$d)", res.code()))
                        false
                    }
                }
                "EXAM_TOGGLE" -> {
                    val obj = runCatching { JSONObject(item.payloadJson) }.getOrNull()
                    val isCompleted = if (obj != null && obj.has("isCompleted")) obj.optBoolean("isCompleted") else null
                    val req = isCompleted?.let { com.magd.tanweer.data.remote.ToggleCompletionRequest(it) }
                    val res = api.toggleExamCompletion(item.entityId, req)
                    if (res.isSuccessful || res.code() == 404) {
                        if (res.isSuccessful && isCompleted != null) {
                            db.examDao().updateExamCompletion(item.entityId, isCompleted)
                        }
                        outboxDao.deleteOutbox(item.id)
                        true
                    } else if (!isRetryableHttpStatus(res.code())) {
                        if (isCompleted != null) {
                            db.examDao().updateExamCompletion(item.entityId, !isCompleted)
                        }
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_toggle_rejected, "رفض الخادم تغيير حالة الاختبار (HTTP %1\$d)", res.code()))
                        outboxDao.deleteOutbox(item.id)
                        false
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_toggle_failed, "فشل مزامنة حالة الاختبار مع الخادم (%1\$d)", res.code()))
                        false
                    }
                }
                "EXAM_CREATE" -> {
                    val ex = db.examDao().getExamById(item.entityId)
                    val req: com.magd.tanweer.data.remote.CreateExamRequest? = if (ex != null) {
                        com.magd.tanweer.data.remote.CreateExamRequest(
                            id = ex.id,
                            groupId = ex.groupId,
                            examDate = ex.examDate,
                            subjectId = ex.subjectId,
                            title = ex.title,
                            requiredChapters = ex.requiredChapters,
                            notes = ex.notes,
                            examType = ex.examType,
                            isOfficial = ex.isOfficial
                        )
                    } else if (item.payloadJson.isNotBlank() && item.payloadJson != "{}") {
                        try {
                            val obj = JSONObject(item.payloadJson)
                            com.magd.tanweer.data.remote.CreateExamRequest(
                                id = item.entityId,
                                groupId = obj.optString("groupId", ""),
                                examDate = obj.optString("examDate", ""),
                                subjectId = obj.optString("subjectId", ""),
                                title = obj.optString("title", ""),
                                requiredChapters = obj.optString("requiredChapters", null),
                                notes = obj.optString("notes", null),
                                examType = obj.optString("examType", "MONTHLY"),
                                isOfficial = obj.optBoolean("isOfficial", false)
                            )
                        } catch (_: Exception) { null }
                    } else {
                        null
                    }

                    if (req != null && req.groupId.isNotBlank() && req.title.isNotBlank()) {
                        val res = api.createExam(req)
                        if (res.isSuccessful && res.body()?.success == true) {
                            val serverId = res.body()?.examId ?: res.body()?.id
                            val resolvedId = serverId?.takeIf { it.isNotBlank() } ?: item.entityId
                            if (resolvedId != item.entityId) {
                                if (ex != null) {
                                    db.examDao().replaceExamId(ex.id, ex.copy(id = resolvedId))
                                }
                                outboxDao.updateEntityId(item.entityId, resolvedId)
                            }
                            val deletePending = outboxDao.getPendingMutation(resolvedId, "EXAM_DELETE") != null
                            db.examDao().updateSyncStatus(
                                resolvedId,
                                if (deletePending) "DELETE_PENDING" else "SYNCED"
                            )
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else if (!isRetryableHttpStatus(res.code())) {
                            val body = res.body()
                            val message = body?.error?.message ?: body?.message
                                ?: if (res.isSuccessful) {
                                    AppLocaleManager.str(R.string.queue_exam_unconfirmed, "الخادم لم يؤكد حفظ الاختبار (success=false)")
                                } else {
                                    AppLocaleManager.str(R.string.queue_exam_rejected, "رفض الخادم رفع الاختبار (%1\$d)", res.code())
                                }
                            markMutationPermanentlyFailed(item, message)
                            true
                        } else {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_upload_failed, "فشل رفع الاختبار إلى الخادم (%1\$d)", res.code()))
                            false
                        }
                    } else {
                        markMutationPermanentlyFailed(item, AppLocaleManager.str(R.string.queue_exam_local_missing, "تعذر العثور على بيانات الاختبار محلياً (id: %1\$s)", item.entityId))
                        true
                    }
                }
                "EVENT_CREATE" -> {
                    val ev = db.eventDao().getEventById(item.entityId)
                    if (ev != null) {
                        val res = api.createEvent(
                            com.magd.tanweer.data.remote.CreateEventRequest(
                                id = ev.id,
                                groupId = ev.groupId,
                                title = ev.title,
                                description = ev.description ?: "",
                                category = ev.category ?: "",
                                eventDate = ev.eventDate,
                                timeStr = ev.timeStr ?: "",
                                location = ev.location
                            )
                        )
                        if (res.isSuccessful && res.body()?.success == true) {
                            db.eventDao().updateSyncStatus(ev.id, "SYNCED")
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else if (!isRetryableHttpStatus(res.code())) {
                            val body = res.body()
                            val message = body?.error?.message ?: body?.message
                                ?: if (res.isSuccessful) {
                                    AppLocaleManager.str(R.string.queue_event_unconfirmed, "الخادم لم يؤكد نشر الفعالية (success=false)")
                                } else {
                                    AppLocaleManager.str(R.string.queue_event_rejected, "رفض الخادم إنشاء الفعالية (HTTP %1\$d)", res.code())
                                }
                            handleMutationFailure(item, message)
                            outboxDao.deleteOutbox(item.id)
                            db.eventDao().updateSyncStatus(ev.id, "FAILED")
                            true
                        } else {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_event_upload_failed, "فشل رفع الفعالية إلى الخادم (HTTP %1\$d)", res.code()))
                            false
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_event_local_missing, "تعذر العثور على الفعالية محلياً للمزامنة (id: %1\$s)", item.entityId))
                        outboxDao.deleteOutbox(item.id)
                        true
                    }
                }
                "ISSUE_CREATE" -> {
                    val issue = db.issueDao().getIssueSync(item.entityId)
                    if (issue != null) {
                        val res = api.createIssue(
                            com.magd.tanweer.data.remote.CreateIssueRequest(
                                id = issue.id,
                                groupId = issue.groupId,
                                subjectId = issue.subjectId,
                                homeworkId = issue.homeworkId,
                                examId = issue.examId,
                                title = issue.title,
                                description = issue.description
                            )
                        )
                        if (res.isSuccessful && res.body()?.success == true) {
                            db.issueDao().updateSyncStatus(issue.id, "SYNCED")
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            handleMutationFailure(
                                item,
                                res.body()?.error?.message ?: res.body()?.message ?: if (res.isSuccessful) {
                                    AppLocaleManager.str(R.string.queue_issue_unconfirmed, "الخادم لم يؤكد نشر السؤال (success=false)")
                                } else {
                                    AppLocaleManager.str(R.string.queue_issue_upload_failed, "فشل رفع السؤال إلى الخادم (%1\$d)", res.code())
                                }
                            )
                            false
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_issue_local_missing, "تعذر العثور على السؤال محلياً للمزامنة (id: %1\$s)", item.entityId))
                        false
                    }
                }
                "ISSUE_DELETE" -> {
                    val response = api.deleteIssue(item.entityId)
                    when {
                        response.isSuccessful || response.code() == 404 -> {
                            db.withTransaction {
                                val pendingComments = db.issueDao().getPendingComments(item.entityId)
                                pendingComments.forEach { comment -> outboxDao.deleteByEntityId(comment.id) }
                                db.issueDao().deleteCommentsForIssue(item.entityId)
                                db.issueDao().deleteIssueById(item.entityId)
                                outboxDao.deleteByEntityId(item.entityId)
                            }
                            true
                        }
                        response.code() in 400..499 && response.code() !in listOf(408, 429) -> {
                            val code = response.code()
                            val message = if (code == 401 || code == 403) {
                                AppLocaleManager.str(R.string.queue_issue_del_forbidden, "لا تمتلك صلاحية حذف هذا الاستفسار؛ أُعيد إظهاره في القائمة (%1\$d)", code)
                            } else {
                                AppLocaleManager.str(R.string.queue_issue_del_rejected, "رفض الخادم حذف الاستفسار؛ أُعيد إظهاره في القائمة (%1\$d)", code)
                            }
                            db.withTransaction {
                                db.issueDao().updateIssueSyncStatus(item.entityId, "DELETE_REJECTED")
                                outboxDao.deleteOutbox(item.id)
                            }
                            _syncErrors.emit(SyncErrorInfo(operation = "DELETE", entityId = item.entityId, message = message))
                            true
                        }
                        else -> {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_issue_del_temp_failed, "تعذر حذف الاستفسار مؤقتاً (%1\$d)؛ ستتم إعادة المحاولة لاحقاً", response.code()))
                            false
                        }
                    }
                }
                "ISSUE_COMMENT", "ISSUE_COMMENT_CREATE" -> {
                    IssueDataSyncCoordinator.mutex.withLock {
                        val comment = db.issueDao().getCommentById(item.entityId)
                        val issueId: String
                        val request: com.magd.tanweer.data.remote.AddCommentRequest
                        if (comment != null) {
                            issueId = comment.issueId
                            request = com.magd.tanweer.data.remote.AddCommentRequest(
                                id = comment.id,
                                comment = comment.comment
                            )
                        } else {
                            val payload = JSONObject(item.payloadJson)
                            issueId = payload.optString("issueId", "")
                            val commentText = payload.optString("comment", "")
                            if (issueId.isBlank() || commentText.isBlank()) {
                                handleMutationFailure(item, AppLocaleManager.str(R.string.queue_comment_payload_err, "تعذر قراءة بيانات التعليق للمزامنة"))
                                return@withLock false
                            }
                            request = com.magd.tanweer.data.remote.AddCommentRequest(
                                id = item.entityId,
                                comment = commentText
                            )
                        }

                        val response = api.addIssueComment(issueId, request)
                        val body = response.body()
                        if (response.isSuccessful && body?.success == true) {
                            db.withTransaction {
                                if (comment != null) {
                                    db.issueDao().confirmCommentSync(
                                        comment.id,
                                        body.isTeacherAnswer == true
                                    )
                                }
                                db.issueDao().markIssueInDiscussion(issueId)
                                db.issueDao().reconcileIssueCommentsCount(issueId)
                            }
                            // The ACK owns the write. Details refresh is best effort, but it
                            // shares the lock and reconciler so it cannot race a screen refresh.
                            IssueDataSyncCoordinator.refreshIssueDetailsLocked(db, api, issueId)
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            handleMutationFailure(
                                item,
                                body?.error?.message ?: body?.message
                                    ?: if (response.isSuccessful) {
                                        AppLocaleManager.str(R.string.queue_comment_unconfirmed, "الخادم لم يؤكد إرسال التعليق (success=false)")
                                    } else {
                                        AppLocaleManager.str(R.string.queue_comment_send_failed, "فشل إرسال التعليق (HTTP %1\$d)", response.code())
                                    }
                            )
                            false
                        }
                    }
                }
                "CORRECTION", "CORRECTION_REQUEST" -> {
                    val corr = db.correctionDao().getCorrectionById(item.entityId)
                    if (corr != null) {
                        val res = api.submitCorrection(
                            contentId = corr.contentId,
                            req = com.magd.tanweer.data.remote.SubmitCorrectionRequest(
                                fieldName = corr.fieldName,
                                originalValue = corr.originalValue,
                                proposedValue = corr.proposedValue,
                                reason = corr.reason
                            )
                        )
                        if (res.isSuccessful && res.body()?.success == true) {
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            handleMutationFailure(
                                item,
                                res.body()?.error?.message ?: res.body()?.message ?: if (res.isSuccessful) {
                                    AppLocaleManager.str(R.string.queue_correction_unconfirmed, "الخادم لم يؤكد استلام طلب التصحيح (success=false)")
                                } else {
                                    AppLocaleManager.str(R.string.queue_correction_upload_failed, "فشل رفع طلب التصحيح (%1\$d)", res.code())
                                }
                            )
                            false
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_correction_local_missing, "تعذر العثور على طلب التصحيح محلياً (id: %1\$s)", item.entityId))
                        false
                    }
                }
                "EXAM_DELETE" -> {
                    val pendingCreate = outboxDao.getPendingMutation(item.entityId, "EXAM_CREATE")
                    val pendingToggle = outboxDao.getPendingMutation(item.entityId, "EXAM_TOGGLE")

                    val createStillActive = when {
                        pendingCreate?.status == "SYNCING" -> true
                        pendingCreate != null -> {
                            outboxDao.deleteUnclaimedMutation(item.entityId, "EXAM_CREATE")
                            outboxDao.getPendingMutation(item.entityId, "EXAM_CREATE") != null
                        }
                        else -> false
                    }

                    when {
                        createStillActive -> {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_del_defer_create, "تأجيل حذف الاختبار حتى يكتمل رفعه إلى الخادم"))
                            false
                        }
                        pendingToggle?.status == "SYNCING" -> {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_del_defer_toggle, "تأجيل حذف الاختبار حتى تكتمل مزامنة حالة المراجعة"))
                            false
                        }
                        else -> {
                            if (pendingToggle != null) {
                                outboxDao.deleteOutbox(pendingToggle.id)
                            }
                            val res = api.deleteExam(item.entityId)
                            when {
                                res.isSuccessful || res.code() == 404 -> {
                                    db.examDao().deleteExamById(item.entityId)
                                    outboxDao.deleteByEntityId(item.entityId)
                                    true
                                }
                                res.code() in 400..499 && res.code() !in listOf(408, 429) -> {
                                    db.examDao().updateSyncStatus(item.entityId, "SYNCED")
                                    val message = if (res.code() == 401 || res.code() == 403) {
                                        AppLocaleManager.str(R.string.queue_exam_del_forbidden, "لا تملك صلاحية حذف هذا الاختبار من الخادم (%1\$d)", res.code())
                                    } else {
                                        AppLocaleManager.str(R.string.queue_exam_del_rejected, "رفض الخادم حذف الاختبار (%1\$d)", res.code())
                                    }
                                    handleMutationFailure(item, message)
                                    outboxDao.deleteOutbox(item.id)
                                    true
                                }
                                else -> {
                                    handleMutationFailure(item, AppLocaleManager.str(R.string.queue_exam_del_failed, "فشل حذف الاختبار من الخادم (%1\$d)", res.code()))
                                    false
                                }
                            }
                        }
                    }
                }
                "SCHEDULE_SLOT_DELETE" -> {
                    val parts = item.entityId.split(":")
                    var gId = parts.getOrNull(0) ?: ""
                    var day = parts.getOrNull(1)?.toIntOrNull()
                    var order = parts.getOrNull(2)?.toIntOrNull()

                    if (day == null || order == null) {
                        try {
                            val obj = JSONObject(item.payloadJson)
                            gId = obj.optString("groupId", gId)
                            day = obj.optInt("dayOfWeek", 0)
                            order = obj.optInt("slotOrder", 0)
                        } catch (_: Exception) {}
                    }

                    if (gId.isNotBlank() && day != null && order != null) {
                        val res = api.deleteScheduleSlot(gId, day, order)
                        if (res.isSuccessful || res.code() == 404) {
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            handleMutationFailure(item, AppLocaleManager.str(R.string.queue_slot_del_failed, "فشل حذف الحصة من الخادم (%1\$d)", res.code()))
                            false
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_slot_del_invalid_id, "معرّف الحصة غير صالح للحذف: %1\$s", item.entityId))
                        false
                    }
                }
                "SCHEDULE_SLOT_UPDATE" -> {
                    val slot = db.scheduleDao().getSlotById(item.entityId)
                    var gId = ""
                    var req: com.magd.tanweer.data.remote.CreateScheduleSlotRequest? = null
                    if (slot != null) {
                        gId = slot.groupId
                        req = com.magd.tanweer.data.remote.CreateScheduleSlotRequest(
                            dayOfWeek = slot.dayOfWeek,
                            slotOrder = slot.slotOrder,
                            subjectId = slot.subjectId,
                            subjectName = slot.subjectName,
                            subjectIcon = slot.subjectIcon,
                            colorHex = slot.colorHex,
                            startTime = slot.startTime,
                            endTime = slot.endTime
                        )
                    } else if (item.payloadJson.isNotBlank() && item.payloadJson != "{}") {
                        try {
                            val obj = JSONObject(item.payloadJson)
                            gId = obj.optString("groupId", "")
                            req = com.magd.tanweer.data.remote.CreateScheduleSlotRequest(
                                dayOfWeek = obj.optInt("dayOfWeek", 0),
                                slotOrder = obj.optInt("slotOrder", 0),
                                subjectId = obj.optString("subjectId", ""),
                                subjectName = obj.optString("subjectName", ""),
                                subjectIcon = obj.optString("subjectIcon", "📚"),
                                colorHex = obj.optString("colorHex", null),
                                startTime = obj.optString("startTime", null),
                                endTime = obj.optString("endTime", null)
                            )
                        } catch (_: Exception) {
                            gId = ""
                            req = null
                        }
                    } else {
                        gId = ""
                        req = null
                    }

                    if (req != null && gId.isNotBlank()) {
                        val res = api.createScheduleSlot(groupId = gId, req = req)
                        if (res.isSuccessful && res.body()?.success == true) {
                            if (slot != null) {
                                db.scheduleDao().insertSlots(listOf(slot.copy(syncStatus = "SYNCED")))
                            }
                            outboxDao.deleteOutbox(item.id)
                            true
                        } else {
                            handleMutationFailure(
                                item,
                                res.body()?.error?.message ?: res.body()?.message ?: if (res.isSuccessful) {
                                    AppLocaleManager.str(R.string.queue_slot_save_unconfirmed, "الخادم لم يؤكد حفظ الحصة (success=false)")
                                } else {
                                    AppLocaleManager.str(R.string.queue_slot_save_failed, "فشل حفظ الحصة في الخادم (%1\$d)", res.code())
                                }
                            )
                            false
                        }
                    } else {
                        handleMutationFailure(item, AppLocaleManager.str(R.string.queue_slot_local_missing, "تعذر العثور على بيانات الحصة محلياً (id: %1\$s)", item.entityId))
                        false
                    }
                }
                else -> {
                    // CRITICAL: NEVER delete unhandled outbox items silently!
                    // Retain them with an explicit failure state, error logging, and exponential backoff retry.
                    Log.w("UnifiedMutationQueue", "Unknown mutation operation type: ${item.entityType} (id: ${item.id}). Preserving in outbox.")
                    handleMutationFailure(item, AppLocaleManager.str(R.string.queue_unknown_mutation, "نوع العملية غير معرّف في المحرك الموحد: %1\$s", item.entityType))
                    false
                }
            }
        } catch (e: Exception) {
            handleMutationFailure(item, e.localizedMessage ?: AppLocaleManager.str(R.string.queue_network_err, "خطأ في الاتصال بالشبكة"))
            false
        }
    }

    private suspend fun markMutationPermanentlyFailed(item: OutboxEntity, errorMsg: String) {
        db.withTransaction {
            outboxDao.updateOutboxStatus(
                id = item.id,
                status = "FAILED",
                now = System.currentTimeMillis(),
                error = errorMsg
            )
            when (item.entityType) {
                "HOMEWORK_UPLOAD", "HOMEWORK_CREATE" -> db.homeworkDao().updateSyncStatus(item.entityId, "FAILED")
                "CONTENT_UPLOAD", "LESSON_CREATE" -> db.contentDao().updateSyncStatus(item.entityId, "FAILED")
                "EXAM_CREATE" -> db.examDao().updateSyncStatus(item.entityId, "FAILED")
                "EVENT_CREATE" -> db.eventDao().updateSyncStatus(item.entityId, "FAILED")
            }
        }
        _syncErrors.emit(
            SyncErrorInfo(
                operation = item.operation,
                entityId = item.entityId,
                message = errorMsg
            )
        )
    }
    private suspend fun handleMutationFailure(item: OutboxEntity, errorMsg: String) {
        val nextAttempts = item.attempts + 1
        val status = if (nextAttempts >= 5) "FAILED" else "PENDING"
        outboxDao.updateOutboxStatus(item.id, status = status, now = System.currentTimeMillis(), error = errorMsg)

        if (status == "FAILED") {
            when (item.entityType) {
                "HOMEWORK_UPLOAD", "HOMEWORK_CREATE" -> db.homeworkDao().updateSyncStatus(item.entityId, "FAILED")
                "CONTENT_UPLOAD", "LESSON_CREATE" -> db.contentDao().updateSyncStatus(item.entityId, "FAILED")
                "EXAM_CREATE" -> db.examDao().updateSyncStatus(item.entityId, "FAILED")
                "EVENT_CREATE" -> db.eventDao().updateSyncStatus(item.entityId, "FAILED")
                "ISSUE_DELETE" -> db.issueDao().updateIssueSyncStatus(item.entityId, "DELETE_REJECTED")
            }
        }

        if (item.entityType == "CHAT_MESSAGE") {
            db.chatDao().updateMessageStatus(item.entityId, "FAILED")
        }

        _syncErrors.emit(
            SyncErrorInfo(
                operation = item.operation,
                entityId = item.entityId,
                message = errorMsg
            )
        )
    }

    /**
     * Point 42: Reconciles messages stuck in SENDING state for longer than 15 seconds.
     * Prevents messages from staying in SENDING forever if WebSocket ACK was lost.
     */
    suspend fun reconcileChatMessages() = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val stuckThreshold = now - 15_000L // 15 seconds
            val sendingMessages = db.chatDao().getSendingMessagesSync(stuckThreshold)
            for (msg in sendingMessages) {
                // If message has exceeded 15s in SENDING, try fallback HTTP send or mark as FAILED
                try {
                    val res = api.postGroupMessage(msg.groupId, PostMessageRequest(id = msg.id, text = msg.text))
                    if (res.isSuccessful && res.body()?.confirmsMessage(msg.id, msg.groupId, msg.text) == true) {
                        db.chatDao().updateMessageStatus(msg.id, "SENT")
                    } else {
                        db.chatDao().updateMessageStatus(msg.id, "FAILED")
                    }
                } catch (e: Exception) {
                    db.chatDao().updateMessageStatus(msg.id, "FAILED")
                    Log.w("UnifiedMutationQueue", "Message ${msg.id} timed out and marked as FAILED for retry", e)
                }
            }
        } catch (e: Exception) {
            Log.e("UnifiedMutationQueue", "Error during chat message reconciliation", e)
        }
    }
}
