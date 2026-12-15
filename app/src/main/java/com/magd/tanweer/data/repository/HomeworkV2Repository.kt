package com.magd.tanweer.data.repository

import com.magd.tanweer.R
import com.magd.tanweer.data.local.*
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.util.AppLocaleManager
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID

class HomeworkV2Repository(
    private val db: TanweerDatabase,
    private val api: TanweerApiService = NetworkModule.apiService,
    private val mediaHttpClient: OkHttpClient = NetworkModule.okHttpClient
) {
    private val dao: HomeworkV2Dao = db.homeworkV2Dao()
    private val stringListAdapter = NetworkModule.moshi.adapter<List<String>>(
        Types.newParameterizedType(List::class.java, String::class.java)
    )
    private val draftAnswersAdapter = NetworkModule.moshi.adapter<List<SavedQuestionDraftV2>>(
        Types.newParameterizedType(List::class.java, SavedQuestionDraftV2::class.java)
    )
    private val createRequestAdapter = NetworkModule.moshi.adapter(HomeworkCreateV2Request::class.java)

    private fun extractApiErrorMessage(errorBody: String?, fallback: String): String {
        return parseApiException(errorBody, fallback).message
    }

    private fun parseApiException(
        errorBody: String?,
        fallback: String,
        bodyError: ApiError? = null
    ): HomeworkV2ApiException {
        if (bodyError != null) {
            return HomeworkV2ApiException(
                errorCode = bodyError.code,
                message = bodyError.message?.takeIf { it.isNotBlank() } ?: fallback
            )
        }
        if (errorBody.isNullOrBlank()) return HomeworkV2ApiException(null, fallback)
        return try {
            val obj = JSONObject(errorBody)
            val err = obj.optJSONObject("error")
            val code = err?.optString("code")?.takeIf { it.isNotBlank() }
                ?: obj.optString("code").takeIf { it.isNotBlank() }
            val msg = err?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: fallback
            val expiredAt = when {
                err?.has("expiredAt") == true -> err.optLong("expiredAt").takeIf { it > 0L }
                obj.has("expiredAt") -> obj.optLong("expiredAt").takeIf { it > 0L }
                else -> null
            }
            HomeworkV2ApiException(errorCode = code, message = msg, expiredAt = expiredAt)
        } catch (_: Exception) {
            HomeworkV2ApiException(null, fallback)
        }
    }

    fun observeCachedStudentHomeworks(groupId: String, studentId: String): Flow<List<StudentHomeworkCardV2>> =
        dao.observeStudentHomeworksV2(groupId, studentId).map { rows -> rows.map(::entityToStudentCard) }

    fun observeHandwrittenQueueForHomework(
        studentId: String,
        homeworkId: String
    ): Flow<List<HandwrittenSubmissionQueueEntity>> =
        dao.observeHandwrittenQueueForHomework(studentId, homeworkId)

    suspend fun uploadHomeworkImageFile(file: File): Result<String> = withContext(Dispatchers.IO) {
        try {
            val mime = if (file.name.endsWith(".png", ignoreCase = true)) "image/png" else "image/jpeg"
            val reqBody = file.asRequestBody(mime.toMediaTypeOrNull())
            val part = MultipartBody.Part.createFormData("file", file.name, reqBody)
            val res = api.uploadMedia(part)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val url = body.relativeUrl?.takeIf { it.isNotBlank() } ?: body.url.orEmpty()
                if (url.isNotBlank()) return@withContext Result.success(url)
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_upload_img_server_err, "تعذر رفع الصورة إلى الخادم"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_upload_img_err, "تعذر رفع الصورة")))
        }
    }

    // ==================== STUDENT V2 FLOWS ====================

    suspend fun syncStudentHomeworks(
        groupId: String?,
        studentId: String,
        subjectId: String? = null,
        status: String? = null,
        query: String? = null
    ): Result<StudentHomeworksV2Response> = withContext(Dispatchers.IO) {
        try {
            val res = api.getStudentHomeworksV2(
                groupId = groupId?.takeIf { it.isNotBlank() },
                subjectId = subjectId?.takeIf { it.isNotBlank() },
                status = status?.takeIf { it.isNotBlank() },
                query = query?.takeIf { it.isNotBlank() }
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                if (!groupId.isNullOrBlank() && studentId.isNotBlank() &&
                    subjectId.isNullOrBlank() && status.isNullOrBlank() && query.isNullOrBlank()
                ) {
                    val now = System.currentTimeMillis()
                    val pendingHomeworkIds = dao.getPendingSubmitAttemptDrafts(studentId)
                        .map { it.homeworkId }
                        .toSet() + dao.getPendingHandwrittenQueue(studentId)
                        .map { it.homeworkId }
                        .toSet()
                    dao.reconcileStudentHomeworksV2(
                        groupId = groupId,
                        studentId = studentId,
                        incoming = body.homeworks.map { card ->
                            cardToEntity(
                                card = card.copy(
                                    offlinePendingSync = card.id in pendingHomeworkIds
                                ),
                                studentId = studentId,
                                updatedAt = now
                            )
                        }
                    )
                }
                return@withContext Result.success(body)
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_student_list_err, "تعذر تحميل واجباتك"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_connect_err, "تعذر الاتصال بالخادم")))
        }
    }

    suspend fun getStudentHomeworkDetail(
        homeworkId: String,
        studentId: String
    ): Result<StudentHomeworkDetailV2Response> = withContext(Dispatchers.IO) {
        try {
            val res = api.getStudentHomeworkDetailV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                body.homework?.let { hw ->
                    if (studentId.isNotBlank()) {
                        val mergedHw = hw.copy(
                            studentStatus = body.effectiveStudentStatus,
                            attemptsUsed = body.effectiveAttemptsUsed,
                            approvedScore = body.effectiveApprovedScore,
                            approvedPercentage = body.effectiveApprovedPercentage,
                            gradeVisible = body.effectiveGradeVisible
                        )
                        dao.upsertHomeworksV2(listOf(cardToEntity(mergedHw, studentId, System.currentTimeMillis())))
                    }
                }
                return@withContext Result.success(body)
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_hw_details_err, "تعذر تحميل تفاصيل الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_connect_err, "تعذر الاتصال بالخادم")))
        }
    }

    suspend fun startOrResumeAttempt(
        homeworkId: String,
        studentId: String
    ): Result<AttemptStartV2Response> = withContext(Dispatchers.IO) {
        try {
            val res = api.startOrResumeAttemptV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.attempt != null) {
                val mergedServer = body.mergedSavedDraftAnswers().toMutableMap()
                val localDraft = dao.getAttemptDraft(body.attempt.id, homeworkId)
                if (localDraft != null && localDraft.updatedAt > body.attempt.startedAt) {
                    val parsedLocal = runCatching { draftAnswersAdapter.fromJson(localDraft.answersJson) }
                        .getOrNull()
                        .orEmpty()
                    if (parsedLocal.isNotEmpty()) {
                        parsedLocal.forEach { d -> mergedServer[d.questionId] = d }
                    }
                }
                return@withContext Result.success(body.copy(savedDraftAnswers = mergedServer))
            }
            val errBodyStr = res.errorBody()?.string()
            val apiErr = parseApiException(
                errBodyStr,
                AppLocaleManager.str(R.string.hwv2_repo_start_attempt_err, "تعذر بدء محاولة الواجب"),
                body?.error
            )
            Result.failure(apiErr)
        } catch (e: Exception) {
            Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_start_attempt_err, "تعذر بدء محاولة الواجب")))
        }
    }

    suspend fun saveAttemptDraft(
        homeworkId: String,
        attemptId: String,
        studentId: String,
        answers: List<SavedQuestionDraftV2>,
        questions: List<SanitizedStudentQuestionV2> = emptyList(),
        versionNumber: Int? = null,
        attemptNumber: Int = 1,
        syncRemote: Boolean = true
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val existing = dao.getAttemptDraft(attemptId, homeworkId)
        val idemKey = existing?.idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val encoded = draftAnswersAdapter.toJson(answers)
        dao.saveAttemptDraft(
            HomeworkAttemptDraftEntity(
                attemptId = attemptId,
                homeworkId = homeworkId,
                studentId = studentId,
                answersJson = encoded,
                syncState = "LOCAL_DRAFT",
                idempotencyKey = idemKey,
                versionNumber = versionNumber ?: existing?.versionNumber,
                attemptNumber = attemptNumber,
                queuedAt = existing?.queuedAt,
                updatedAt = System.currentTimeMillis()
            )
        )
        if (!syncRemote) return@withContext Result.success(true)
        try {
            val wireAnswers = AttemptAnswerWireMapper.toWireItems(answers, questions)
            val res = api.saveAttemptDraftV2(homeworkId, attemptId, SaveAttemptDraftRequest(wireAnswers))
            if (res.isSuccessful && res.body()?.success == true) {
                dao.saveAttemptDraft(
                    HomeworkAttemptDraftEntity(
                        attemptId = attemptId,
                        homeworkId = homeworkId,
                        studentId = studentId,
                        answersJson = encoded,
                        syncState = "SYNCED_DRAFT",
                        idempotencyKey = idemKey,
                        versionNumber = versionNumber ?: existing?.versionNumber,
                        attemptNumber = attemptNumber,
                        queuedAt = existing?.queuedAt,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(true)
            }
            val errBody = res.errorBody()?.string()
            val apiErr = parseApiException(
                errBody,
                AppLocaleManager.str(R.string.hwv2_repo_attempt_expired_default, "انتهت مدة هذه المحاولة ولا يمكن حفظ تعديلات جديدة."),
                res.body()?.error
            )
            if (res.code() == 409 || apiErr.errorCode == "ATTEMPT_EXPIRED" || apiErr.errorCode == "ATTEMPT_NOT_OPEN") {
                return@withContext Result.failure(apiErr)
            }
            Result.success(false)
        } catch (_: Exception) {
            Result.success(false)
        }
    }

    suspend fun submitAttempt(
        homeworkId: String,
        attemptId: String,
        studentId: String,
        answers: List<SavedQuestionDraftV2>,
        questions: List<SanitizedStudentQuestionV2> = emptyList(),
        versionNumber: Int? = null,
        attemptNumber: Int = 1,
        handwrittenMediaUrls: List<String> = emptyList(),
        studentNote: String? = null
    ): Result<SubmitAttemptV2Response> = withContext(Dispatchers.IO) {
        val existing = dao.getAttemptDraft(attemptId, homeworkId)
        val idempotencyKey = existing?.idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val encoded = draftAnswersAdapter.toJson(answers)
        val now = System.currentTimeMillis()
        dao.saveAttemptDraft(
            HomeworkAttemptDraftEntity(
                attemptId = attemptId,
                homeworkId = homeworkId,
                studentId = studentId,
                answersJson = encoded,
                syncState = "SUBMIT_PENDING",
                idempotencyKey = idempotencyKey,
                versionNumber = versionNumber ?: existing?.versionNumber,
                attemptNumber = attemptNumber,
                queuedAt = existing?.queuedAt ?: now,
                updatedAt = now
            )
        )
        try {
            val wireAnswers = AttemptAnswerWireMapper.toWireItems(answers, questions)
            val res = api.submitAttemptV2(
                homeworkId = homeworkId,
                attemptId = attemptId,
                req = SubmitAttemptV2Request(
                    answers = wireAnswers,
                    handwrittenMediaUrls = handwrittenMediaUrls,
                    studentNote = studentNote,
                    idempotencyKey = idempotencyKey
                ),
                idempotencyKey = idempotencyKey
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                dao.deleteAttemptDraft(attemptId, homeworkId)
                return@withContext Result.success(body)
            }
            val apiErr = parseApiException(
                res.errorBody()?.string(),
                AppLocaleManager.str(R.string.hwv2_repo_submit_attempt_err, "تعذر تأكيد تسليم الواجب من الخادم"),
                body?.error
            )
            if (apiErr.errorCode == "ATTEMPT_EXPIRED" || apiErr.errorCode == "ATTEMPT_NOT_OPEN") {
                dao.deleteAttemptDraft(attemptId, homeworkId)
            }
            Result.failure(apiErr)
        } catch (e: Exception) {
            Result.failure(Exception(AppLocaleManager.str(R.string.hwv2_repo_draft_saved_retry_err, "حُفظت مسودتك محلياً ولم يُرسل التسليم بعد؛ تأكد من الاتصال ثم أعد المحاولة. (%1\$s)", e.message ?: "")))
        }
    }

    /**
     * Queues a handwritten notebook submission locally BEFORE starting remote uploads so photos
     * captured offline remain persisted in Room until uploaded AND confirmed by the server.
     */
    suspend fun submitHandwrittenNotebookFromLocalFiles(
        homeworkId: String,
        studentId: String,
        localFilePaths: List<String>,
        studentNote: String?,
        existingIdempotencyKey: String? = null
    ): Result<SubmitHandwrittenNotebookResponse> = withContext(Dispatchers.IO) {
        val idempotencyKey = existingIdempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val encodedPaths = stringListAdapter.toJson(localFilePaths)
        dao.upsertHandwrittenQueueItem(
            HandwrittenSubmissionQueueEntity(
                idempotencyKey = idempotencyKey,
                homeworkId = homeworkId,
                studentId = studentId,
                localFilePathsJson = encodedPaths,
                studentNote = studentNote?.trim()?.ifEmpty { null },
                syncState = "PENDING_UPLOAD",
                lastError = null,
                createdAt = now,
                updatedAt = now
            )
        )
        processQueuedHandwrittenItem(
            HandwrittenSubmissionQueueEntity(
                idempotencyKey = idempotencyKey,
                homeworkId = homeworkId,
                studentId = studentId,
                localFilePathsJson = encodedPaths,
                studentNote = studentNote?.trim()?.ifEmpty { null },
                syncState = "PENDING_UPLOAD",
                lastError = null,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun retryHandwrittenQueueItem(item: HandwrittenSubmissionQueueEntity): Result<SubmitHandwrittenNotebookResponse> =
        withContext(Dispatchers.IO) {
            processQueuedHandwrittenItem(item)
        }

    suspend fun cancelHandwrittenQueueItem(idempotencyKey: String) =
        withContext(Dispatchers.IO) {
            dao.deleteHandwrittenQueueItem(idempotencyKey)
        }

    private suspend fun processQueuedHandwrittenItem(
        item: HandwrittenSubmissionQueueEntity
    ): Result<SubmitHandwrittenNotebookResponse> {
        val paths = runCatching { stringListAdapter.fromJson(item.localFilePathsJson) }
            .getOrNull()
            .orEmpty()
        if (paths.isEmpty()) {
            val err = AppLocaleManager.str(R.string.hwv2_repo_no_saved_notebook_pages, "لا توجد صور محفوظة محلياً لهذا التسليم.")
            dao.upsertHandwrittenQueueItem(
                item.copy(syncState = "FAILED", lastError = err, updatedAt = System.currentTimeMillis())
            )
            return Result.failure(Exception(err))
        }

        val uploadedUrls = mutableListOf<String>()
        for (path in paths) {
            if (path.startsWith("http://", ignoreCase = true) ||
                path.startsWith("https://", ignoreCase = true) ||
                path.startsWith("/api/", ignoreCase = true)
            ) {
                uploadedUrls.add(path)
            } else {
                val file = File(path)
                if (!file.exists()) {
                    val err = AppLocaleManager.str(R.string.hwv2_repo_missing_saved_page_img, "تعذر العثور على إحدى صور الصفحات المحفوظة محلياً.")
                    dao.upsertHandwrittenQueueItem(
                        item.copy(syncState = "FAILED", lastError = err, updatedAt = System.currentTimeMillis())
                    )
                    return Result.failure(Exception(err))
                }
                val uploadRes = uploadHomeworkImageFile(file)
                if (uploadRes.isFailure) {
                    val err = uploadRes.exceptionOrNull()?.message ?: AppLocaleManager.str(R.string.hwv2_repo_upload_notebook_page_err, "تعذر رفع صورة الصفحة")
                    dao.upsertHandwrittenQueueItem(
                        item.copy(syncState = "FAILED", lastError = err, updatedAt = System.currentTimeMillis())
                    )
                    return Result.failure(Exception(AppLocaleManager.str(R.string.hwv2_repo_saved_local_send_failed, "محفوظ محلياً، لم يتم الإرسال بعد: %1\$s", err)))
                }
                uploadedUrls.add(uploadRes.getOrThrow())
            }
        }

        dao.upsertHandwrittenQueueItem(
            item.copy(syncState = "SUBMIT_PENDING", lastError = null, updatedAt = System.currentTimeMillis())
        )

        val submitRes = submitHandwrittenNotebook(
            homeworkId = item.homeworkId,
            mediaUrls = uploadedUrls,
            studentNote = item.studentNote,
            idempotencyKey = item.idempotencyKey
        )
        if (submitRes.isSuccess) {
            dao.deleteHandwrittenQueueItem(item.idempotencyKey)
        } else {
            val err = submitRes.exceptionOrNull()?.message ?: AppLocaleManager.str(R.string.hwv2_repo_confirm_notebook_err, "تعذر تأكيد استلام الدفتر")
            dao.upsertHandwrittenQueueItem(
                item.copy(syncState = "FAILED", lastError = err, updatedAt = System.currentTimeMillis())
            )
        }
        return submitRes
    }

    suspend fun submitHandwrittenNotebook(
        homeworkId: String,
        mediaUrls: List<String>,
        studentNote: String?,
        idempotencyKey: String = UUID.randomUUID().toString()
    ): Result<SubmitHandwrittenNotebookResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.submitHandwrittenNotebookV2(
                homeworkId = homeworkId,
                req = SubmitHandwrittenNotebookRequest(
                    mediaUrls = mediaUrls,
                    studentNote = studentNote?.trim()?.ifEmpty { null },
                    idempotencyKey = idempotencyKey
                ),
                idempotencyKey = idempotencyKey
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                return@withContext Result.success(body)
            }
            val msg = body?.error?.message
                ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_upload_pages_err, "تعذر رفع صفحات الدفتر للخادم"))
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_upload_pages_err, "تعذر رفع صفحات الدفتر للخادم")))
        }
    }

    suspend fun flushPendingSubmissions(studentId: String): Int = withContext(Dispatchers.IO) {
        if (studentId.isBlank()) return@withContext 0
        var syncedCount = 0

        val pendingAttempts = dao.getPendingSubmitAttemptDrafts(studentId)
        for (draft in pendingAttempts) {
            val answers = runCatching { draftAnswersAdapter.fromJson(draft.answersJson) }.getOrNull().orEmpty()
            val detail = runCatching { api.getStudentHomeworkDetailV2(draft.homeworkId) }.getOrNull()
            val attemptQuestions = runCatching {
                api.startOrResumeAttemptV2(draft.homeworkId).body()?.questions
            }.getOrNull().orEmpty()
            val wireAnswers = AttemptAnswerWireMapper.toWireItems(answers, attemptQuestions)
            runCatching {
                val res = api.submitAttemptV2(
                    homeworkId = draft.homeworkId,
                    attemptId = draft.attemptId,
                    req = SubmitAttemptV2Request(
                        answers = wireAnswers,
                        idempotencyKey = draft.idempotencyKey
                    ),
                    idempotencyKey = draft.idempotencyKey
                )
                if (res.isSuccessful && res.body()?.success == true) {
                    dao.deleteAttemptDraft(draft.attemptId, draft.homeworkId)
                    syncedCount++
                } else if (res.code() in listOf(400, 403, 404, 409)) {
                    val apiErr = parseApiException(res.errorBody()?.string(), "", res.body()?.error)
                    if (apiErr.errorCode in listOf("ATTEMPT_EXPIRED", "ATTEMPT_NOT_OPEN", "HOMEWORK_CLOSED")) {
                        dao.deleteAttemptDraft(draft.attemptId, draft.homeworkId)
                    }
                }
            }
        }

        val pendingHandwritten = dao.getPendingHandwrittenQueue(studentId)
        for (item in pendingHandwritten) {
            if (processQueuedHandwrittenItem(item).isSuccess) {
                syncedCount++
            }
        }
        syncedCount
    }

    // ==================== TEACHER V2 FLOWS, VERSIONING & POLICIES ====================

    suspend fun getTeacherHomeworks(
        groupId: String? = null,
        subjectId: String? = null,
        status: String? = null
    ): Result<TeacherHomeworksResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherHomeworksV2(
                groupId = groupId?.takeIf { it.isNotBlank() },
                subjectId = subjectId?.takeIf { it.isNotBlank() },
                status = status?.takeIf { it.isNotBlank() }
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_teacher_list_err, "تعذر تحميل واجبات المعلم"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_connect_err, "تعذر الاتصال بالخادم")))
        }
    }

    suspend fun getTeacherHomeworkDetail(homeworkId: String): Result<TeacherHomeworkDetailResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherHomeworkDetailV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_hw_details_err, "تعذر تحميل تفاصيل الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_connect_err, "تعذر الاتصال بالخادم")))
        }
    }

    suspend fun createHomeworkV2(req: HomeworkCreateV2Request): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val wireReq = HomeworkCreateV2WireRequest(
                groupId = req.groupId,
                subjectId = req.subjectId,
                title = req.title,
                details = req.details,
                studyDate = req.studyDate,
                dueDate = req.dueDate,
                dueAt = req.dueAt,
                availableFrom = req.availableFrom,
                kind = req.kind,
                status = req.status,
                scheduledPublishAt = req.scheduledPublishAt,
                durationMinutes = req.durationMinutes,
                maxAttempts = req.maxAttempts,
                allowRetry = req.allowRetry,
                allowLateSubmission = req.allowLateSubmission,
                shuffleQuestions = req.shuffleQuestions,
                shuffleOptions = req.shuffleOptions,
                resultVisibility = req.resultVisibility,
                showCorrectAnswersAfterClose = req.showCorrectAnswersAfterClose,
                allowResubmission = req.allowResubmission,
                allowMultipleFiles = req.allowMultipleFiles,
                mediaUrls = req.mediaUrls,
                questions = req.questions.mapIndexed { idx, q ->
                    HomeworkQuestionMapper.toServerPayload(q, idx + 1)
                },
                publishReason = req.publishReason,
                idempotencyKey = req.idempotencyKey
            )
            val res = api.createHomeworkV2(wireReq)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val apiErr = parseApiException(
                res.errorBody()?.string(),
                AppLocaleManager.str(R.string.hwv2_repo_create_hw_err, "تعذر إنشاء الواجب"),
                body?.error
            )
            Result.failure(apiErr)
        } catch (e: Exception) {
            Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_create_hw_err, "تعذر إنشاء الواجب")))
        }
    }

    private fun toWireUpdateRequest(req: HomeworkUpdateV2Request): HomeworkUpdateV2WireRequest =
        HomeworkUpdateV2WireRequest(
            title = req.title,
            details = req.details,
            dueDate = req.dueDate,
            dueAt = req.dueAt,
            availableFrom = req.availableFrom,
            scheduledPublishAt = req.scheduledPublishAt,
            status = req.status,
            kind = req.kind,
            durationMinutes = req.durationMinutes,
            maxAttempts = req.maxAttempts,
            allowRetry = req.allowRetry,
            allowLateSubmission = req.allowLateSubmission,
            shuffleQuestions = req.shuffleQuestions,
            shuffleOptions = req.shuffleOptions,
            resultVisibility = req.resultVisibility,
            showCorrectAnswersAfterClose = req.showCorrectAnswersAfterClose,
            allowResubmission = req.allowResubmission,
            allowMultipleFiles = req.allowMultipleFiles,
            mediaUrls = req.mediaUrls,
            questions = req.questions?.mapIndexed { idx, q ->
                HomeworkQuestionMapper.toServerPayload(q, idx + 1)
            },
            publishReason = req.publishReason,
            confirmPublishNewVersion = req.confirmPublishNewVersion
        )

    suspend fun updateHomeworkV2(homeworkId: String, req: HomeworkUpdateV2Request): Result<HomeworkV2MutationResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.updateHomeworkV2(homeworkId, toWireUpdateRequest(req))
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_edit_hw_err, "تعذر تعديل الواجب"))
                Result.failure(Exception(msg))
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_edit_hw_err, "تعذر تعديل الواجب")))
            }
        }

    suspend fun stageDraftVersion(
        homeworkId: String,
        req: HomeworkUpdateV2Request
    ): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.stageDraftVersionV2(homeworkId, toWireUpdateRequest(req))
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_save_ver_draft_err, "تعذر حفظ مسودة الإصدار الجديد"))
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_save_ver_draft_err, "تعذر حفظ مسودة الإصدار الجديد")))
        }
    }

    suspend fun previewDraftVersion(homeworkId: String): Result<DraftVersionPreviewResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.previewDraftVersionV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_preview_ver_err, "تعذر معاينة الإصدار المسودة"))
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_preview_ver_err, "تعذر معاينة الإصدار المسودة")))
        }
    }

    suspend fun publishDraftVersion(
        homeworkId: String,
        publishReason: String?,
        idempotencyKey: String = UUID.randomUUID().toString(),
        previewToken: String? = null
    ): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.publishDraftVersionV2(
                homeworkId = homeworkId,
                req = PublishHomeworkV2Request(
                    publishReason = publishReason?.trim()?.ifEmpty { null },
                    idempotencyKey = idempotencyKey,
                    previewToken = previewToken?.trim()?.ifEmpty { null }
                ),
                idempotencyKey = idempotencyKey
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val apiErr = parseApiException(
                res.errorBody()?.string(),
                AppLocaleManager.str(R.string.hwv2_repo_publish_ver_err, "تعذر نشر الإصدار الجديد"),
                body?.error
            )
            Result.failure(apiErr)
        } catch (e: Exception) {
            Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_publish_ver_err, "تعذر نشر الإصدار الجديد")))
        }
    }

    suspend fun getHomeworkVersions(homeworkId: String): Result<HomeworkVersionsResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getHomeworkVersionsV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_versions_err, "تعذر تحميل سجل الإصدارات"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_versions_err, "تعذر تحميل سجل الإصدارات")))
        }
    }

    suspend fun publishHomeworkV2(
        homeworkId: String,
        publishReason: String? = null,
        idempotencyKey: String = UUID.randomUUID().toString()
    ): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.publishHomeworkV2(
                homeworkId = homeworkId,
                req = PublishHomeworkV2Request(publishReason = publishReason, idempotencyKey = idempotencyKey),
                idempotencyKey = idempotencyKey
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(parseApiException(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_publish_hw_err, "تعذر نشر الواجب"), body?.error))
        } catch (e: Exception) {
            Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_publish_hw_err, "تعذر نشر الواجب")))
        }
    }

    suspend fun scheduleHomeworkV2(
        homeworkId: String,
        scheduledPublishAt: Long
    ): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.scheduleHomeworkV2(homeworkId, ScheduleHomeworkRequest(scheduledPublishAt))
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(
                parseApiException(
                    res.errorBody()?.string(),
                    AppLocaleManager.str(R.string.hwv2_repo_schedule_hw_err, "تعذر جدولة إرسال الواجب"),
                    body?.error
                )
            )
        } catch (e: Exception) {
            Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_schedule_hw_err, "تعذر جدولة إرسال الواجب")))
        }
    }

    suspend fun cancelHomeworkScheduleV2(homeworkId: String): Result<HomeworkV2MutationResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.cancelHomeworkScheduleV2(homeworkId)
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                Result.failure(
                    parseApiException(
                        res.errorBody()?.string(),
                        AppLocaleManager.str(R.string.hwv2_repo_cancel_schedule_err, "تعذر إلغاء جدولة الواجب"),
                        body?.error
                    )
                )
            } catch (e: Exception) {
                Result.failure(e as? HomeworkV2ApiException ?: Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_cancel_schedule_err, "تعذر إلغاء جدولة الواجب")))
            }
        }

    suspend fun closeHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.closeHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_close_hw_err, "تعذر إغلاق الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_close_hw_err, "تعذر إغلاق الواجب")))
        }
    }

    suspend fun archiveHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.archiveHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_archive_hw_err, "تعذر أرشفة الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_archive_hw_err, "تعذر أرشفة الواجب")))
        }
    }

    suspend fun deleteHomeworkV2(homeworkId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.deleteHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                return@withContext Result.success(body.message ?: AppLocaleManager.str(R.string.hwv2_repo_draft_deleted, "تم حذف مسودة الواجب"))
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_delete_hw_err, "تعذر حذف الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_delete_hw_err, "تعذر حذف الواجب")))
        }
    }

    suspend fun remindHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.remindHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_send_reminder_err, "تعذر إرسال التذكير"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_send_reminder_err, "تعذر إرسال التذكير")))
        }
    }

    suspend fun getSubmissionsRoster(
        homeworkId: String,
        status: String? = null,
        query: String? = null,
        page: Int = 1,
        pageSize: Int = 20
    ): Result<HomeworkSubmissionsRosterResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getHomeworkSubmissionsRosterV2(homeworkId, status, query, page, pageSize)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_submissions_err, "تعذر تحميل تسليمات الطلبة"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_submissions_err, "تعذر تحميل تسليمات الطلبة")))
        }
    }

    suspend fun getStudentSubmissionDetail(
        homeworkId: String,
        studentId: String
    ): Result<StudentSubmissionDetailResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getStudentSubmissionDetailV2(homeworkId, studentId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_student_sub_err, "تعذر تحميل تسليم الطالب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_student_sub_err, "تعذر تحميل تسليم الطالب")))
        }
    }

    suspend fun reviewStudentSubmission(
        homeworkId: String,
        studentId: String,
        req: ReviewStudentSubmissionRequest
    ): Result<ReviewStudentSubmissionResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.reviewStudentSubmissionV2(homeworkId, studentId, req)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_save_review_err, "تعذر حفظ المراجعة"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_save_review_err, "تعذر حفظ المراجعة")))
        }
    }

    suspend fun getGradingPolicies(groupId: String? = null): Result<GradingPoliciesResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getGradingPolicies(groupId?.takeIf { it.isNotBlank() })
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_policies_err, "تعذر تحميل سياسات التقييم"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_policies_err, "تعذر تحميل سياسات التقييم")))
        }
    }

    suspend fun upsertGradingPolicy(
        policyId: String?,
        req: UpsertGradingPolicyRequest
    ): Result<UpsertGradingPolicyResponse> = withContext(Dispatchers.IO) {
        try {
            val res = if (policyId.isNullOrBlank()) {
                api.createGradingPolicy(req)
            } else {
                api.updateGradingPolicy(policyId, req)
            }
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_save_policy_err, "تعذر حفظ سياسة التقييم"))
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_save_policy_err, "تعذر حفظ سياسة التقييم")))
        }
    }

    suspend fun getTeacherReportsOverview(
        groupId: String? = null,
        subjectId: String? = null,
        homeworkId: String? = null,
        fromDate: String? = null,
        toDate: String? = null
    ): Result<TeacherReportsOverviewResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherReportsOverview(
                groupId = groupId?.takeIf { it.isNotBlank() },
                subjectId = subjectId?.takeIf { it.isNotBlank() },
                homeworkId = homeworkId?.takeIf { it.isNotBlank() },
                fromDate = fromDate?.takeIf { it.isNotBlank() },
                toDate = toDate?.takeIf { it.isNotBlank() }
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_reports_err, "تعذر تحميل التقارير والتحليلات"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_reports_err, "تعذر تحميل التقارير والتحليلات")))
        }
    }

    suspend fun getTeacherHomeworkAnalytics(homeworkId: String): Result<HomeworkAnalyticsDetailResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherHomeworkAnalytics(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_hw_analytics_err, "تعذر تحميل تحليلات الواجب"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_hw_analytics_err, "تعذر تحميل تحليلات الواجب")))
        }
    }

    suspend fun getTeacherStudentsTable(
        groupId: String? = null,
        subjectId: String? = null,
        status: String? = null,
        gradeTier: String? = null,
        query: String? = null,
        sortBy: String = "averagePercentage",
        sortDir: String = "desc",
        page: Int = 1,
        pageSize: Int = 10
    ): Result<TeacherStudentsTableResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherStudentsTable(
                groupId = groupId?.takeIf { it.isNotBlank() },
                subjectId = subjectId?.takeIf { it.isNotBlank() },
                status = status?.takeIf { it.isNotBlank() },
                gradeTier = gradeTier?.takeIf { it.isNotBlank() },
                query = query?.takeIf { it.isNotBlank() },
                sortBy = sortBy,
                sortDir = sortDir,
                page = page,
                pageSize = pageSize
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_students_table_err, "تعذر تحميل جدول الطلبة"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_students_table_err, "تعذر تحميل جدول الطلبة")))
        }
    }

    // ==================== ADMIN TEACHER ASSIGNMENTS ====================

    suspend fun getAdminTeacherAssignmentsMeta(): Result<AdminTeacherAssignmentsMetaResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getAdminTeacherAssignmentsMeta()
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_ta_meta_err, "تعذر تحميل بيانات إسناد المعلمين"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_ta_meta_err, "تعذر تحميل بيانات إسناد المعلمين")))
        }
    }

    suspend fun listAdminTeacherAssignments(
        groupId: String? = null,
        teacherId: String? = null
    ): Result<AdminTeacherAssignmentsListResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getAdminTeacherAssignments(
                groupId = groupId?.takeIf { it.isNotBlank() },
                teacherId = teacherId?.takeIf { it.isNotBlank() }
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_ta_list_err, "تعذر تحميل تعيينات المعلمين"))))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_ta_list_err, "تعذر تحميل تعيينات المعلمين")))
        }
    }

    suspend fun createAdminTeacherAssignment(req: CreateTeacherAssignmentRequest): Result<TeacherAssignmentMutationResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.createAdminTeacherAssignment(req)
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_save_ta_err, "تعذر حفظ إسناد المعلم"))
                Result.failure(Exception(msg))
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_save_ta_err, "تعذر حفظ إسناد المعلم")))
            }
        }

    suspend fun deleteAdminTeacherAssignment(assignmentId: String): Result<TeacherAssignmentMutationResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.deleteAdminTeacherAssignment(assignmentId)
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_remove_ta_err, "تعذر إزالة الإسناد"))
                Result.failure(Exception(msg))
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_remove_ta_err, "تعذر إزالة الإسناد")))
            }
        }

    suspend fun getTeacherAssignmentsAuditReport(): Result<TeacherAssignmentsAuditReportResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.getTeacherAssignmentsAuditReport()
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), AppLocaleManager.str(R.string.hwv2_repo_load_coverage_err, "تعذر تحميل تقرير فجوات التغطية"))))
            } catch (e: Exception) {
                Result.failure(Exception(e.message ?: AppLocaleManager.str(R.string.hwv2_repo_load_coverage_err, "تعذر تحميل تقرير فجوات التغطية")))
            }
        }

    // ==================== COMPOSER LOCAL DRAFTS ====================

    fun observeComposerDrafts(teacherId: String): Flow<List<HomeworkComposerDraftEntity>> =
        dao.observeComposerDrafts(teacherId)

    suspend fun saveComposerDraft(
        draftId: String,
        teacherId: String,
        stepIndex: Int,
        payload: HomeworkCreateV2Request
    ) = withContext(Dispatchers.IO) {
        dao.saveComposerDraft(
            HomeworkComposerDraftEntity(
                draftId = draftId,
                teacherId = teacherId,
                groupId = payload.groupId,
                subjectId = payload.subjectId,
                stepIndex = stepIndex,
                payloadJson = createRequestAdapter.toJson(payload),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun loadComposerDraftPayload(draftId: String): Pair<Int, HomeworkCreateV2Request>? = withContext(Dispatchers.IO) {
        val row = dao.getComposerDraft(draftId) ?: return@withContext null
        val parsed = runCatching { createRequestAdapter.fromJson(row.payloadJson) }.getOrNull() ?: return@withContext null
        row.stepIndex to parsed
    }

    suspend fun deleteComposerDraft(draftId: String) = withContext(Dispatchers.IO) {
        dao.deleteComposerDraft(draftId)
    }

    // ==================== LESSON PROGRESS & PUSH TOKEN ====================

    fun observeContentProgress(studentId: String, groupId: String): Flow<Map<String, ContentProgressItem>> =
        dao.observeStudentContentProgress(studentId, groupId).map { rows ->
            rows.associate {
                val verifiedIds = runCatching { stringListAdapter.fromJson(it.verifiedPageIdsJson) }
                    .getOrNull()
                    .orEmpty()
                it.contentId to ContentProgressItem(
                    contentId = it.contentId,
                    studentId = it.studentId,
                    groupId = it.groupId,
                    progressPercent = it.progressPercent,
                    viewedPagesCount = it.viewedPagesCount,
                    totalPagesCount = it.totalPagesCount,
                    isCompleted = it.isCompleted,
                    progressStage = it.progressStage,
                    completionPolicy = it.completionPolicy,
                    lastVerifiedPageId = it.lastVerifiedPageId,
                    verifiedPageIds = verifiedIds,
                    updatedAt = it.updatedAt
                )
            }
        }

    private fun fetchReceiptFromMediaUrl(
        mediaUrl: String,
        contentId: String
    ): String? {
        val resolvedBase = NetworkModule.resolveApiUrl(mediaUrl).trim()
        if (!resolvedBase.startsWith("http://", ignoreCase = true) &&
            !resolvedBase.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val finalUrl = if (resolvedBase.contains("/api/v1/media/", ignoreCase = true) &&
            !resolvedBase.contains("contentId=", ignoreCase = true)
        ) {
            val sep = if ('?' in resolvedBase) "&" else "?"
            "${resolvedBase}${sep}contentId=${java.net.URLEncoder.encode(contentId, "UTF-8")}"
        } else {
            resolvedBase
        }
        val request = Request.Builder().url(finalUrl).get().build()
        mediaHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw parseApiException(
                    response.body?.string(),
                    AppLocaleManager.str(R.string.hwv2_repo_lesson_page_err, "تعذر توثيق مشاهدة صفحة الدرس على الخادم")
                )
            }
            return response.header("X-Tanweer-Page-Receipt")?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun recordLessonPageView(
        contentId: String,
        pageId: String,
        studentId: String,
        groupId: String,
        totalPagesCountHint: Int = 0,
        preIssuedViewReceipt: String? = null,
        attachmentUrl: String? = null
    ): Result<ContentProgressItem> = withContext(Dispatchers.IO) {
        try {
            val resolvedReceipt = preIssuedViewReceipt?.trim()?.takeIf { it.isNotEmpty() }
                ?: attachmentUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { fetchReceiptFromMediaUrl(it, contentId) }
                ?: return@withContext Result.failure(
                    HomeworkV2ApiException(
                        errorCode = "MEDIA_FETCH_REQUIRED",
                        message = AppLocaleManager.str(
                            R.string.hwv2_repo_lesson_page_err,
                            "تعذر توثيق مشاهدة صفحة الدرس على الخادم"
                        )
                    )
                )

            val res = api.recordLessonPageView(
                contentId = contentId,
                pageId = pageId,
                req = LessonPageViewRequest(viewReceipt = resolvedReceipt)
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.progress != null) {
                val p = body.progress
                dao.upsertContentProgress(
                    StudentContentProgressEntity(
                        contentId = p.contentId,
                        studentId = studentId,
                        groupId = p.groupId.ifBlank { groupId },
                        progressPercent = p.progressPercent,
                        viewedPagesCount = p.viewedPagesCount,
                        totalPagesCount = p.totalPagesCount.takeIf { it > 0 } ?: totalPagesCountHint,
                        isCompleted = p.isCompleted,
                        progressStage = p.progressStage,
                        completionPolicy = p.completionPolicy,
                        lastVerifiedPageId = p.lastVerifiedPageId ?: pageId,
                        verifiedPageIdsJson = stringListAdapter.toJson(p.verifiedPageIds),
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(p)
            }
            Result.failure(
                parseApiException(
                    res.errorBody()?.string(),
                    AppLocaleManager.str(R.string.hwv2_repo_lesson_page_err, "تعذر توثيق مشاهدة صفحة الدرس على الخادم")
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun recordLessonProgress(
        contentId: String,
        studentId: String,
        groupId: String,
        viewedPageIds: List<String> = emptyList(),
        totalPagesCount: Int = 0
    ): Result<ContentProgressItem> = withContext(Dispatchers.IO) {
        try {
            val res = api.recordStudentContentProgress(
                contentId = contentId,
                req = LessonProgressRequest(
                    pageId = viewedPageIds.lastOrNull(),
                    viewedPageIds = viewedPageIds
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.progress != null) {
                val p = body.progress
                dao.upsertContentProgress(
                    StudentContentProgressEntity(
                        contentId = p.contentId,
                        studentId = studentId,
                        groupId = p.groupId.ifBlank { groupId },
                        progressPercent = p.progressPercent,
                        viewedPagesCount = p.viewedPagesCount,
                        totalPagesCount = p.totalPagesCount.takeIf { it > 0 } ?: totalPagesCount,
                        isCompleted = p.isCompleted,
                        progressStage = p.progressStage,
                        completionPolicy = p.completionPolicy,
                        lastVerifiedPageId = p.lastVerifiedPageId,
                        verifiedPageIdsJson = stringListAdapter.toJson(p.verifiedPageIds),
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(p)
            }
            Result.failure(
                parseApiException(
                    res.errorBody()?.string(),
                    AppLocaleManager.str(R.string.hwv2_repo_lesson_progress_sync_err, "تعذر مزامنة تقدم الدرس مع الخادم")
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncMyContentProgress(groupId: String, studentId: String = ""): Result<List<ContentProgressItem>> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.getMyContentProgress(groupId.takeIf { it.isNotBlank() })
                val body = res.body()
                if (res.isSuccessful && body?.success == true) {
                    val now = System.currentTimeMillis()
                    dao.upsertContentProgressList(
                        body.items.map { item ->
                            StudentContentProgressEntity(
                                contentId = item.contentId,
                                studentId = item.studentId.ifBlank { studentId },
                                groupId = item.groupId.ifBlank { groupId },
                                progressPercent = item.progressPercent,
                                viewedPagesCount = item.viewedPagesCount,
                                totalPagesCount = item.totalPagesCount,
                                isCompleted = item.isCompleted,
                                progressStage = item.progressStage,
                                completionPolicy = item.completionPolicy,
                                lastVerifiedPageId = item.lastVerifiedPageId,
                                verifiedPageIdsJson = stringListAdapter.toJson(item.verifiedPageIds),
                                updatedAt = now
                            )
                        }
                    )
                    return@withContext Result.success(body.items)
                }
                Result.failure(Exception(AppLocaleManager.str(R.string.hwv2_repo_lessons_progress_sync_err, "تعذر مزامنة تقدم الدروس")))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun registerPushToken(
        pushToken: String?,
        appVersion: String,
        language: String? = null
    ): Result<RegisterPushTokenResponse> =
        withContext(Dispatchers.IO) {
            try {
                val cleanToken = pushToken?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@withContext Result.failure(
                        Exception(AppLocaleManager.str(R.string.hwv2_repo_push_token_err, "تعذر تسجيل رمز الإشعارات"))
                    )
                val normalizedLang = language?.let { AppLocaleManager.normalizeLanguage(it) }
                val res = api.registerDevicePushToken(
                    RegisterPushTokenRequest(
                        pushToken = cleanToken,
                        appVersion = appVersion,
                        language = normalizedLang
                    )
                )
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                Result.failure(Exception(AppLocaleManager.str(R.string.hwv2_repo_push_token_err, "تعذر تسجيل رمز الإشعارات")))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun cardToEntity(
        card: StudentHomeworkCardV2,
        studentId: String,
        updatedAt: Long
    ): HomeworkV2CacheEntity =
        HomeworkV2CacheEntity(
            id = card.id,
            studentId = studentId,
            groupId = card.groupId,
            subjectId = card.subjectId,
            subjectName = card.subjectName,
            subjectIcon = card.subjectIcon,
            colorHex = card.colorHex,
            title = card.title,
            details = card.details,
            studyDate = card.studyDate,
            dueDate = card.dueDate,
            dueAt = card.dueAt,
            availableFrom = card.availableFrom,
            homeworkMode = card.homeworkMode,
            kind = card.kind,
            hwStatus = card.effectiveHwStatus,
            studentStatus = card.studentStatus,
            isNew = card.isNew,
            isLate = card.isLate,
            questionCount = card.questionCount,
            totalPoints = card.totalPoints,
            durationMinutes = card.durationMinutes,
            maxAttempts = card.maxAttempts,
            attemptsUsed = card.attemptsUsed,
            allowRetry = card.allowRetry,
            allowLateSubmission = card.allowLateSubmission,
            allowResubmission = card.allowResubmission,
            allowMultipleFiles = card.allowMultipleFiles,
            resultVisibility = card.resultVisibility,
            versionNumber = card.versionNumber ?: card.activeVersionNumber,
            publishedAt = card.publishedAt,
            submittedAt = card.submittedAt,
            approvedScore = card.approvedScore,
            approvedPercentage = card.approvedPercentage,
            gradeVisible = card.gradeVisible,
            offlinePendingSync = card.offlinePendingSync,
            mediaUrlsJson = stringListAdapter.toJson(card.mediaUrls),
            updatedAt = updatedAt
        )

    private fun entityToStudentCard(row: HomeworkV2CacheEntity): StudentHomeworkCardV2 {
        val urls = runCatching { stringListAdapter.fromJson(row.mediaUrlsJson) }.getOrNull().orEmpty()
        return StudentHomeworkCardV2(
            id = row.id,
            groupId = row.groupId,
            subjectId = row.subjectId,
            subjectName = row.subjectName,
            subjectIcon = row.subjectIcon,
            colorHex = row.colorHex,
            title = row.title,
            details = row.details,
            studyDate = row.studyDate,
            dueDate = row.dueDate,
            dueAt = row.dueAt,
            availableFrom = row.availableFrom,
            homeworkMode = row.homeworkMode,
            kind = row.kind,
            hwStatus = row.hwStatus,
            status = row.hwStatus,
            studentStatus = row.studentStatus,
            isNew = row.isNew,
            isLate = row.isLate,
            questionCount = row.questionCount,
            totalPoints = row.totalPoints,
            durationMinutes = row.durationMinutes,
            maxAttempts = row.maxAttempts,
            attemptsUsed = row.attemptsUsed,
            allowRetry = row.allowRetry,
            allowLateSubmission = row.allowLateSubmission,
            allowResubmission = row.allowResubmission,
            allowMultipleFiles = row.allowMultipleFiles,
            resultVisibility = row.resultVisibility,
            versionNumber = row.versionNumber,
            publishedAt = row.publishedAt,
            submittedAt = row.submittedAt,
            approvedScore = row.approvedScore,
            approvedPercentage = row.approvedPercentage,
            gradeVisible = row.gradeVisible,
            offlinePendingSync = row.offlinePendingSync,
            mediaUrls = urls
        )
    }
}
