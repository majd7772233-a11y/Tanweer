package com.magd.tanweer.data.repository

import com.magd.tanweer.data.local.*
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.TanweerApiService
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID

class HomeworkV2Repository(
    private val db: TanweerDatabase,
    private val api: TanweerApiService = NetworkModule.apiService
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
        if (errorBody.isNullOrBlank()) return fallback
        return try {
            val obj = JSONObject(errorBody)
            val err = obj.optJSONObject("error")
            err?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    fun observeCachedStudentHomeworks(groupId: String): Flow<List<StudentHomeworkCardV2>> =
        dao.observeStudentHomeworksV2(groupId).map { rows -> rows.map(::entityToStudentCard) }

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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر رفع الصورة إلى الخادم")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر رفع الصورة"))
        }
    }

    // ==================== STUDENT V2 FLOWS ====================

    suspend fun syncStudentHomeworks(
        groupId: String?,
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
                if (!groupId.isNullOrBlank() && subjectId.isNullOrBlank() && status.isNullOrBlank() && query.isNullOrBlank()) {
                    val now = System.currentTimeMillis()
                    dao.reconcileStudentHomeworksV2(
                        groupId = groupId,
                        incoming = body.homeworks.map { cardToEntity(it, now) }
                    )
                }
                return@withContext Result.success(body)
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل واجباتك")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر الاتصال بالخادم"))
        }
    }

    suspend fun getStudentHomeworkDetail(homeworkId: String): Result<StudentHomeworkDetailV2Response> = withContext(Dispatchers.IO) {
        try {
            val res = api.getStudentHomeworkDetailV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                body.homework?.let { hw ->
                    dao.upsertHomeworksV2(listOf(cardToEntity(hw, System.currentTimeMillis())))
                }
                return@withContext Result.success(body)
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل تفاصيل الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر الاتصال بالخادم"))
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
                val localDraft = dao.getAttemptDraft(body.attempt.id, homeworkId)
                if (localDraft != null && localDraft.updatedAt > body.attempt.startedAt) {
                    val parsedLocal = runCatching { draftAnswersAdapter.fromJson(localDraft.answersJson) }
                        .getOrNull()
                        .orEmpty()
                    if (parsedLocal.isNotEmpty()) {
                        val mergedMap = body.savedDraftAnswers.toMutableMap()
                        parsedLocal.forEach { d -> mergedMap[d.questionId] = d }
                        return@withContext Result.success(body.copy(savedDraftAnswers = mergedMap))
                    }
                }
                return@withContext Result.success(body)
            }
            val errMsg = body?.error?.message
                ?: extractApiErrorMessage(res.errorBody()?.string(), "تعذر بدء محاولة الواجب")
            Result.failure(Exception(errMsg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر بدء محاولة الواجب"))
        }
    }

    suspend fun saveAttemptDraft(
        homeworkId: String,
        attemptId: String,
        studentId: String,
        answers: List<SavedQuestionDraftV2>,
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
                updatedAt = System.currentTimeMillis()
            )
        )
        if (!syncRemote) return@withContext Result.success(true)
        try {
            val res = api.saveAttemptDraftV2(homeworkId, attemptId, SaveAttemptDraftRequest(answers))
            if (res.isSuccessful && res.body()?.success == true) {
                dao.saveAttemptDraft(
                    HomeworkAttemptDraftEntity(
                        attemptId = attemptId,
                        homeworkId = homeworkId,
                        studentId = studentId,
                        answersJson = encoded,
                        syncState = "SYNCED_DRAFT",
                        idempotencyKey = idemKey,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(true)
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
        handwrittenMediaUrls: List<String> = emptyList(),
        studentNote: String? = null
    ): Result<SubmitAttemptV2Response> = withContext(Dispatchers.IO) {
        val existing = dao.getAttemptDraft(attemptId, homeworkId)
        val idempotencyKey = existing?.idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val encoded = draftAnswersAdapter.toJson(answers)
        dao.saveAttemptDraft(
            HomeworkAttemptDraftEntity(
                attemptId = attemptId,
                homeworkId = homeworkId,
                studentId = studentId,
                answersJson = encoded,
                syncState = "SUBMIT_PENDING",
                idempotencyKey = idempotencyKey,
                updatedAt = System.currentTimeMillis()
            )
        )
        try {
            val res = api.submitAttemptV2(
                homeworkId = homeworkId,
                attemptId = attemptId,
                req = SubmitAttemptV2Request(
                    answers = answers,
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
            val msg = body?.error?.message
                ?: extractApiErrorMessage(res.errorBody()?.string(), "تعذر تأكيد تسليم الواجب من الخادم")
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception("حُفظت مسودتك محلياً ولم يُرسل التسليم بعد؛ تأكد من الاتصال ثم أعد المحاولة. (${e.message ?: ""})"))
        }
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
                ?: extractApiErrorMessage(res.errorBody()?.string(), "تعذر رفع صفحات الدفتر للخادم")
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر رفع صفحات الدفتر للخادم"))
        }
    }

    // ==================== TEACHER V2 FLOWS & REPORTS ====================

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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل واجبات المعلم")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر الاتصال بالخادم"))
        }
    }

    suspend fun getTeacherHomeworkDetail(homeworkId: String): Result<TeacherHomeworkDetailResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherHomeworkDetailV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل تفاصيل الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر الاتصال بالخادم"))
        }
    }

    suspend fun createHomeworkV2(req: HomeworkCreateV2Request): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.createHomeworkV2(req)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), "تعذر إنشاء الواجب")
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر إنشاء الواجب"))
        }
    }

    suspend fun updateHomeworkV2(homeworkId: String, req: HomeworkUpdateV2Request): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.updateHomeworkV2(homeworkId, req)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            val msg = body?.error?.message ?: extractApiErrorMessage(res.errorBody()?.string(), "تعذر تعديل الواجب")
            Result.failure(Exception(msg))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تعديل الواجب"))
        }
    }

    suspend fun publishHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.publishHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر نشر الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر نشر الواجب"))
        }
    }

    suspend fun closeHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.closeHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر إغلاق الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر إغلاق الواجب"))
        }
    }

    suspend fun archiveHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.archiveHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر أرشفة الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر أرشفة الواجب"))
        }
    }

    suspend fun deleteHomeworkV2(homeworkId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.deleteHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                return@withContext Result.success(body.message ?: "تم حذف مسودة الواجب")
            }
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر حذف الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر حذف الواجب"))
        }
    }

    suspend fun remindHomeworkV2(homeworkId: String): Result<HomeworkV2MutationResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.remindHomeworkV2(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر إرسال التذكير")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر إرسال التذكير"))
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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل تسليمات الطلبة")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تحميل تسليمات الطلبة"))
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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل تسليم الطالب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تحميل تسليم الطالب"))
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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر حفظ المراجعة")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر حفظ المراجعة"))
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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل التقارير والتحليلات")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تحميل التقارير والتحليلات"))
        }
    }

    suspend fun getTeacherHomeworkAnalytics(homeworkId: String): Result<HomeworkAnalyticsDetailResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherHomeworkAnalytics(homeworkId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل تحليلات الواجب")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تحميل تحليلات الواجب"))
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
            Result.failure(Exception(extractApiErrorMessage(res.errorBody()?.string(), "تعذر تحميل جدول الطلبة")))
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "تعذر تحميل جدول الطلبة"))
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
                it.contentId to ContentProgressItem(
                    contentId = it.contentId,
                    studentId = it.studentId,
                    groupId = it.groupId,
                    progressPercent = it.progressPercent,
                    viewedPagesCount = it.viewedPagesCount,
                    totalPagesCount = it.totalPagesCount,
                    isCompleted = it.isCompleted,
                    updatedAt = it.updatedAt
                )
            }
        }

    suspend fun recordLessonProgress(
        contentId: String,
        studentId: String,
        groupId: String,
        viewedPagesCount: Int,
        totalPagesCount: Int,
        markCompleted: Boolean = false
    ): Result<ContentProgressItem> = withContext(Dispatchers.IO) {
        val pct = if (markCompleted) 100.0
        else if (totalPagesCount > 0) ((viewedPagesCount.toDouble() / totalPagesCount) * 100.0).coerceIn(0.0, 100.0)
        else 100.0

        dao.upsertContentProgress(
            StudentContentProgressEntity(
                contentId = contentId,
                studentId = studentId,
                groupId = groupId,
                progressPercent = pct,
                viewedPagesCount = viewedPagesCount,
                totalPagesCount = totalPagesCount,
                isCompleted = markCompleted || pct >= 99.5,
                updatedAt = System.currentTimeMillis()
            )
        )
        try {
            val res = api.recordStudentContentProgress(
                contentId = contentId,
                req = LessonProgressRequest(
                    viewedPagesCount = viewedPagesCount,
                    totalPagesCount = totalPagesCount,
                    progressPercent = pct,
                    markCompleted = markCompleted
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.progress != null) {
                dao.upsertContentProgress(
                    StudentContentProgressEntity(
                        contentId = body.progress.contentId,
                        studentId = studentId,
                        groupId = body.progress.groupId.ifBlank { groupId },
                        progressPercent = body.progress.progressPercent,
                        viewedPagesCount = body.progress.viewedPagesCount,
                        totalPagesCount = body.progress.totalPagesCount,
                        isCompleted = body.progress.isCompleted,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(body.progress)
            }
            Result.failure(Exception("تعذر مزامنة تقدم الدرس مع الخادم"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncMyContentProgress(groupId: String): Result<List<ContentProgressItem>> = withContext(Dispatchers.IO) {
        try {
            val res = api.getMyContentProgress(groupId.takeIf { it.isNotBlank() })
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val now = System.currentTimeMillis()
                dao.upsertContentProgressList(
                    body.items.map { item ->
                        StudentContentProgressEntity(
                            contentId = item.contentId,
                            studentId = item.studentId,
                            groupId = item.groupId.ifBlank { groupId },
                            progressPercent = item.progressPercent,
                            viewedPagesCount = item.viewedPagesCount,
                            totalPagesCount = item.totalPagesCount,
                            isCompleted = item.isCompleted,
                            updatedAt = now
                        )
                    }
                )
                return@withContext Result.success(body.items)
            }
            Result.failure(Exception("تعذر مزامنة تقدم الدروس"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun registerPushToken(pushToken: String?, appVersion: String): Result<RegisterPushTokenResponse> =
        withContext(Dispatchers.IO) {
            try {
                val res = api.registerDevicePushToken(RegisterPushTokenRequest(pushToken, appVersion))
                val body = res.body()
                if (res.isSuccessful && body?.success == true) return@withContext Result.success(body)
                Result.failure(Exception("تعذر تسجيل رمز الإشعارات"))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun cardToEntity(card: StudentHomeworkCardV2, updatedAt: Long): HomeworkV2CacheEntity =
        HomeworkV2CacheEntity(
            id = card.id,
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
            homeworkMode = card.homeworkMode,
            kind = card.kind,
            hwStatus = card.hwStatus,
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
            publishedAt = card.publishedAt,
            submittedAt = card.submittedAt,
            approvedScore = card.approvedScore,
            approvedPercentage = card.approvedPercentage,
            gradeVisible = card.gradeVisible,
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
            homeworkMode = row.homeworkMode,
            kind = row.kind,
            hwStatus = row.hwStatus,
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
            publishedAt = row.publishedAt,
            submittedAt = row.submittedAt,
            approvedScore = row.approvedScore,
            approvedPercentage = row.approvedPercentage,
            gradeVisible = row.gradeVisible,
            mediaUrls = urls
        )
    }
}
