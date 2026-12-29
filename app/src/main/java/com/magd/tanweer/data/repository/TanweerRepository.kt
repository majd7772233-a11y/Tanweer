package com.magd.tanweer.data.repository

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.magd.tanweer.R
import com.magd.tanweer.data.local.*
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.network.*
import com.magd.tanweer.data.remote.*
import com.magd.tanweer.data.sync.IssueDataSyncCoordinator
import com.magd.tanweer.data.sync.IssueDetailsRefreshResult
import com.magd.tanweer.data.sync.UnifiedMutationQueue
import com.magd.tanweer.util.AppLocaleManager
import com.magd.tanweer.util.ImageProcessingUtils
import com.magd.tanweer.util.ProcessedPageResult
import com.magd.tanweer.util.DataGenerationPolicy
import com.magd.tanweer.util.isConfirmedServerWrite
import com.magd.tanweer.util.ServerSnapshotReconciliation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import java.util.UUID
import okhttp3.RequestBody.Companion.asRequestBody

enum class GroupChatPinActionResult { SUCCESS, LIMIT_REACHED, FAILED }

data class GroupChatTypingEvent(
    val groupId: String,
    val userId: String,
    val fullName: String,
    val isTyping: Boolean
)
data class GroupChatSearchPage(
    val messages: List<ChatMessageItem>,
    val nextCursor: GroupChatSearchCursor?,
    val cachedOnly: Boolean
)
private const val MAX_GROUP_CHAT_ATTACHMENT_BYTES = 1_800_000
private const val MAX_PENDING_GROUP_CHAT_ATTACHMENTS = 3

private class GroupAttachmentProgressRequestBody(
    private val delegate: RequestBody,
    private val onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit
) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) {
        val totalBytes = contentLength()
        var uploadedBytes = 0L
        val countingSink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                uploadedBytes += byteCount
                onProgress(uploadedBytes, totalBytes)
            }
        }
        val bufferedSink = countingSink.buffer()
        delegate.writeTo(bufferedSink)
        bufferedSink.flush()
    }
}
private fun mapExamEntity(entity: ExamEntity): ExamItem = ExamItem(
    id = entity.id,
    groupId = entity.groupId,
    examDate = entity.examDate,
    subjectId = entity.subjectId,
    title = entity.title,
    requiredChapters = entity.requiredChapters,
    notes = entity.notes,
    subjectName = entity.subjectName,
    subjectIcon = entity.subjectIcon,
    colorHex = entity.colorHex,
    isCompleted = entity.isCompleted,
    examType = if (entity.examType == "QUIZ") "MONTHLY" else entity.examType,
    syncStatus = entity.syncStatus,
    isOfficial = entity.isOfficial,
    createdBy = entity.createdBy
)

private fun buildExamCreatePayload(exam: ExamEntity): String =
    JSONObject().apply {
        put("id", exam.id)
        put("groupId", exam.groupId)
        put("examDate", exam.examDate)
        put("subjectId", exam.subjectId)
        put("title", exam.title)
        put("requiredChapters", exam.requiredChapters)
        put("notes", exam.notes)
        put("examType", exam.examType)
        put("isOfficial", exam.isOfficial)
    }.toString()
sealed class SyncResult {
    data class Success(val count: Int = 0) : SyncResult()
    data class Offline(val reason: String = AppLocaleManager.str(R.string.repo_offline_default, "وضع عدم الاتصال")) : SyncResult()
    data class Error(val message: String, val isNetworkError: Boolean = false) : SyncResult()
}

class TanweerRepository(
    private val db: TanweerDatabase,
    private val api: TanweerApiService = NetworkModule.apiService,
    private val gitHubApi: GitHubApiService = NetworkModule.gitHubApiService,
    val chatManager: RealtimeChatManager = RealtimeChatManager(),
    private val networkMonitor: NetworkHealthMonitor? = null,
    private val appContext: Context? = null
) {
    val mutationQueue = UnifiedMutationQueue.getInstance(db, api)
    val privateChat = PrivateChatRepository(db, api)
    private val examMutationMutex = Mutex()
    private val homeworkMutationMutex = Mutex()
    private val catalogSyncMutex = Mutex()
    private val issueDataMutex = IssueDataSyncCoordinator.mutex

    init {
        mutationQueue.start()
        mutationQueue.onRetryHomework = { id -> retrySyncHomework(id) }
        mutationQueue.onRetryContent = { id -> retrySyncContent(id) }
    }

    val currentUser: Flow<User?> = db.userDao().getUser().map { entity ->
        entity?.let {
            NetworkModule.setAuthToken(it.token)
            User(
                id = it.id,
                fullName = it.fullName,
                phoneNumber = it.phoneNumber,
                gradeId = it.gradeId,
                sectionId = it.sectionId,
                role = it.role,
                defaultGroupId = it.defaultGroupId,
                gradeName = it.gradeId?.let { gid -> SchoolHierarchy.getGradeName(gid) }
                    ?: AppLocaleManager.str(R.string.repo_school_admin_label, "الإدارة المدرسية"),
                stats = UserStats(
                    lessonsCount = it.lessonsCount,
                    homeworksCount = it.homeworksCount,
                    issuesCount = it.issuesCount,
                    photosCount = it.photosCount
                )
            )
        }
    }

    // =========================================================================
    // AUTHENTICATION & USER MANAGEMENT (REAL SERVER FIRST, NO MOCK FALLBACKS)
    // =========================================================================

    private fun currentSnapshotOrOnlineAssumed(): NetworkEnvironmentSnapshot {
        return networkMonitor?.readCurrentSnapshot()
            ?: NetworkEnvironmentSnapshot(
                isNetworkAvailable = true,
                hasInternetCapability = true,
                isValidated = true
            )
    }

    private fun buildClassifiedFailureMessage(classified: ClassifiedError): String {
        if (!classified.isNetworkOrTransportIssue && !classified.serverMessage.isNullOrBlank()) {
            return classified.serverMessage
        }
        return when (classified.category) {
            NetworkFailureCategory.NO_NETWORK -> AppLocaleManager.str(
                R.string.repo_net_no_network,
                "لا يوجد اتصال بالشبكة حالياً، فعّل Wi-Fi أو بيانات الهاتف ثم أعد المحاولة."
            )
            NetworkFailureCategory.WIFI_NO_INTERNET -> AppLocaleManager.str(
                R.string.repo_net_wifi_no_internet,
                "شبكة Wi-Fi متصلة لكن لا يتوفر وصول فعلي للإنترنت عبرها."
            )
            NetworkFailureCategory.CAPTIVE_PORTAL -> AppLocaleManager.str(
                R.string.repo_net_captive_portal,
                "الشبكة الحالية تتطلب تسجيل الدخول عبر المتصفح أولاً."
            )
            NetworkFailureCategory.DNS_TANWEER_ONLY,
            NetworkFailureCategory.DNS_CLOUDFLARE_WORKERS,
            NetworkFailureCategory.DNS_GENERAL -> AppLocaleManager.str(
                R.string.repo_net_dns_general,
                "تعذر ترجمة اسم خادم تنوير عبر DNS. استخدم «مساعدة الاتصال» لفحص الشبكة."
            )
            NetworkFailureCategory.ISP_OR_PATH_RESTRICTION -> AppLocaleManager.str(
                R.string.repo_net_isp_restriction,
                "تعذر الوصول إلى خادم تنوير عبر المسار الحالي رغم اتصال الشبكة."
            )
            NetworkFailureCategory.VPN_INTERFERENCE -> AppLocaleManager.str(
                R.string.repo_net_vpn_interference,
                "انقطع الاتصال عبر مسار VPN الحالي. جرّب فحص الاتصال أو تبديل الشبكة."
            )
            NetworkFailureCategory.TIMEOUT -> AppLocaleManager.str(
                R.string.repo_net_timeout,
                "انتهت مهلة انتظار الخادم. تأكد من استقرار الشبكة وأعد المحاولة."
            )
            NetworkFailureCategory.CONNECTION_REFUSED_OR_RESET -> AppLocaleManager.str(
                R.string.repo_net_conn_reset,
                "انقطع الاتصال قبل إتمام الرد من الخادم. يمكنك إعادة المحاولة أو فحص الاتصال."
            )
            NetworkFailureCategory.TLS_CERTIFICATE_ERROR -> AppLocaleManager.str(
                R.string.repo_net_tls_error,
                "تعذر التحقق من شهادة الأمان (HTTPS). راجع تاريخ ووقت الهاتف أو الشبكة."
            )
            NetworkFailureCategory.HTTP_400_CLIENT,
            NetworkFailureCategory.HTTP_401_UNAUTHORIZED,
            NetworkFailureCategory.HTTP_403_FORBIDDEN,
            NetworkFailureCategory.HTTP_404_NOT_FOUND,
            NetworkFailureCategory.HTTP_429_RATE_LIMITED,
            NetworkFailureCategory.HTTP_5XX_SERVER -> classified.serverMessage ?: AppLocaleManager.str(
                R.string.repo_net_http_5xx,
                "تعذر إتمام الطلب (%1\$s)",
                classified.httpCode?.toString() ?: "-"
            )
            NetworkFailureCategory.UNKNOWN -> classified.serverMessage ?: AppLocaleManager.str(
                R.string.repo_net_unknown,
                "تعذر إتمام الطلب بسبب خطأ غير متوقع."
            )
        }
    }

    suspend fun register(
        fullName: String,
        phone: String,
        pass: String,
        gradeId: Int,
        sectionId: String,
        idempotencyKey: String? = null
    ): Result<Pair<User, String>> = withContext(Dispatchers.IO) {
        val classGroupId = "class_${gradeId}_${sectionId.uppercase()}"
        val gradeName = SchoolHierarchy.getGradeName(gradeId)
        val secAr = SchoolHierarchy.getSectionArabicName(sectionId)
        val groupName = AppLocaleManager.str(R.string.repo_group_name_pattern, "%1\$s — شعبة %2\$s", gradeName, secAr)
        val snapshotBefore = currentSnapshotOrOnlineAssumed()

        try {
            val req = RegisterRequest(
                fullName = fullName,
                phoneNumber = phone,
                password = pass,
                gradeId = gradeId,
                sectionId = sectionId.uppercase(),
                deviceId = NetworkModule.deviceId,
                platform = "Android",
                appVersion = com.magd.tanweer.BuildConfig.VERSION_NAME
            )
            val res = api.register(req, idempotencyKey = idempotencyKey)
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.user != null && body.token != null) {
                networkMonitor?.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = snapshotBefore)
                NetworkModule.setAuthToken(body.token)
                db.userDao().insertUser(
                    UserEntity(
                        id = body.user.id,
                        fullName = body.user.fullName,
                        phoneNumber = body.user.phoneNumber,
                        gradeId = body.user.gradeId,
                        sectionId = body.user.sectionId,
                        role = body.user.role,
                        defaultGroupId = body.user.defaultGroupId.ifEmpty { classGroupId },
                        token = body.token
                    )
                )
                db.groupDao().insertGroups(
                    listOf(
                        GroupEntity(
                            id = body.user.defaultGroupId.ifEmpty { classGroupId },
                            name = groupName,
                            type = "CLASS",
                            description = AppLocaleManager.str(R.string.repo_default_group_desc, "المجموعة الدراسية الرسمية للشعبة"),
                            icon = "🏫",
                            role = "MEMBER",
                            memberCount = 1
                        )
                    )
                )
                mutationQueue.isDrainAllowed = false
                mutationQueue.start()
                Result.success(Pair(body.user, body.recoveryCode ?: ""))
            } else {
                val apiError = NetworkExceptionClassifier.extractServerError(res, body?.error)
                val classified = NetworkExceptionClassifier.classifyHttpFailure(
                    statusCode = res.code(),
                    apiError = apiError,
                    defaultClientMessage = AppLocaleManager.str(
                        R.string.repo_reg_default_err,
                        "تعذر إنشاء الحساب، يرجى مراجعة البيانات والمحاولة لاحقاً"
                    )
                )
                networkMonitor?.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = false, snapshot = snapshotBefore)
                Result.failure(
                    TanweerNetworkException(
                        classifiedError = classified,
                        message = buildClassifiedFailureMessage(classified)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Registration network error: ${e::class.java.simpleName}", e)
            val snapshotAfter = currentSnapshotOrOnlineAssumed()
            val classified = NetworkExceptionClassifier.classifyThrowable(e, snapshotAfter)
            networkMonitor?.recordPrimaryApiOutcome(
                succeeded = false,
                wasNetworkError = classified.isNetworkOrTransportIssue,
                snapshot = snapshotAfter
            )
            Result.failure(
                TanweerNetworkException(
                    classifiedError = classified,
                    message = buildClassifiedFailureMessage(classified),
                    cause = e
                )
            )
        }
    }

    suspend fun login(phone: String, pass: String): Result<User> = withContext(Dispatchers.IO) {
        val snapshotBefore = currentSnapshotOrOnlineAssumed()
        try {
            val res = api.login(
                LoginRequest(
                    phoneNumber = phone,
                    password = pass,
                    deviceId = NetworkModule.deviceId,
                    platform = "Android",
                    appVersion = com.magd.tanweer.BuildConfig.VERSION_NAME
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.user != null && body.token != null) {
                networkMonitor?.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = snapshotBefore)
                NetworkModule.setAuthToken(body.token)
                db.userDao().insertUser(
                    UserEntity(
                        id = body.user.id,
                        fullName = body.user.fullName,
                        phoneNumber = body.user.phoneNumber,
                        gradeId = body.user.gradeId,
                        sectionId = body.user.sectionId,
                        role = body.user.role,
                        defaultGroupId = body.user.defaultGroupId,
                        token = body.token
                    )
                )
                mutationQueue.isDrainAllowed = false
                mutationQueue.start()
                Result.success(body.user)
            } else {
                val apiError = NetworkExceptionClassifier.extractServerError(res, body?.error)
                val classified = NetworkExceptionClassifier.classifyHttpFailure(
                    statusCode = res.code(),
                    apiError = apiError,
                    defaultClientMessage = AppLocaleManager.str(
                        R.string.repo_login_default_err,
                        "تعذر إتمام تسجيل الدخول (%1\$d)",
                        res.code()
                    )
                )
                networkMonitor?.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = false, snapshot = snapshotBefore)
                Result.failure(
                    TanweerNetworkException(
                        classifiedError = classified,
                        message = buildClassifiedFailureMessage(classified)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Login network error: ${e::class.java.simpleName}", e)
            val snapshotAfter = currentSnapshotOrOnlineAssumed()
            val classified = NetworkExceptionClassifier.classifyThrowable(e, snapshotAfter)
            networkMonitor?.recordPrimaryApiOutcome(
                succeeded = false,
                wasNetworkError = classified.isNetworkOrTransportIssue,
                snapshot = snapshotAfter
            )
            Result.failure(
                TanweerNetworkException(
                    classifiedError = classified,
                    message = buildClassifiedFailureMessage(classified),
                    cause = e
                )
            )
        }
    }

    suspend fun loginWithRecoveryCode(code: String): Result<User> = withContext(Dispatchers.IO) {
        val snapshotBefore = currentSnapshotOrOnlineAssumed()
        try {
            val res = api.loginWithRecoveryCode(
                RecoveryLoginRequest(
                    recoveryCode = code,
                    deviceId = NetworkModule.deviceId,
                    platform = "Android",
                    appVersion = com.magd.tanweer.BuildConfig.VERSION_NAME
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true && body.user != null && body.token != null) {
                networkMonitor?.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = snapshotBefore)
                NetworkModule.setAuthToken(body.token)
                db.userDao().insertUser(
                    UserEntity(
                        id = body.user.id,
                        fullName = body.user.fullName,
                        phoneNumber = body.user.phoneNumber,
                        gradeId = body.user.gradeId,
                        sectionId = body.user.sectionId,
                        role = body.user.role,
                        defaultGroupId = body.user.defaultGroupId,
                        token = body.token
                    )
                )
                mutationQueue.isDrainAllowed = false
                mutationQueue.start()
                Result.success(body.user)
            } else {
                val apiError = NetworkExceptionClassifier.extractServerError(res, body?.error)
                val classified = NetworkExceptionClassifier.classifyHttpFailure(
                    statusCode = res.code(),
                    apiError = apiError,
                    defaultClientMessage = if (res.code() == 401) {
                        AppLocaleManager.str(R.string.repo_recovery_invalid, "رمز الاسترداد غير صحيح أو منتهي الصلاحية")
                    } else {
                        AppLocaleManager.str(R.string.repo_recovery_verify_err, "تعذر التحقق من رمز الاسترداد (%1\$d)", res.code())
                    }
                )
                networkMonitor?.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = false, snapshot = snapshotBefore)
                Result.failure(
                    TanweerNetworkException(
                        classifiedError = classified,
                        message = buildClassifiedFailureMessage(classified)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Recovery login error: ${e::class.java.simpleName}", e)
            val snapshotAfter = currentSnapshotOrOnlineAssumed()
            val classified = NetworkExceptionClassifier.classifyThrowable(e, snapshotAfter)
            networkMonitor?.recordPrimaryApiOutcome(
                succeeded = false,
                wasNetworkError = classified.isNetworkOrTransportIssue,
                snapshot = snapshotAfter
            )
            Result.failure(
                TanweerNetworkException(
                    classifiedError = classified,
                    message = buildClassifiedFailureMessage(classified),
                    cause = e
                )
            )
        }
    }

    suspend fun updateProfile(
        fullName: String?,
        gradeId: Int?,
        sectionId: String?
    ): Result<User> = withContext(Dispatchers.IO) {
        if (gradeId != null || sectionId != null) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    AppLocaleManager.str(
                        R.string.repo_profile_grade_section_via_request,
                        "لتغيير الصف أو الشعبة، يرجى إرسال طلب تعديل بيانات"
                    )
                )
            )
        }
        val currentUserEntity = db.userDao().getUserSync()
            ?: return@withContext Result.failure(
                Exception(AppLocaleManager.str(R.string.repo_no_logged_user, "لا يوجد مستخدم مسجل حالياً"))
            )

        val newFullName = fullName ?: currentUserEntity.fullName

        try {
            val res = api.updateProfile(
                UpdateProfileRequest(
                    fullName = fullName?.trim()?.takeIf { it.isNotBlank() },
                    gradeId = null,
                    sectionId = null
                )
            )
            if (!res.isSuccessful || res.body()?.success != true || res.body()?.user == null) {
                val errorMsg = res.body()?.message
                    ?: res.errorBody()?.string()?.takeIf { it.isNotBlank() }
                    ?: res.message().let {
                        if (it.isNullOrBlank()) AppLocaleManager.str(R.string.repo_profile_update_server_err, "فشل تحديث بيانات الحساب على السيرفر") else it
                    }
                return@withContext Result.failure(Exception(errorMsg))
            }
            val updatedUser = res.body()!!.user!!

            db.userDao().insertUser(
                UserEntity(
                    id = updatedUser.id,
                    fullName = updatedUser.fullName,
                    phoneNumber = updatedUser.phoneNumber,
                    gradeId = updatedUser.gradeId,
                    sectionId = updatedUser.sectionId,
                    role = updatedUser.role,
                    defaultGroupId = updatedUser.defaultGroupId,
                    token = currentUserEntity.token
                )
            )

            Result.success(updatedUser)
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Update profile error", e)
            Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_profile_update_net_err,
                        "تعذر الاتصال بالسيرفر لحفظ التعديلات. يرجى التأكد من اتصالك بالإنترنت."
                    )
                )
            )
        }
    }

    suspend fun getRegisteredDevices(): Result<com.magd.tanweer.data.remote.RegisteredDevicesResponse> = withContext(Dispatchers.IO) {
        try {
            val response = api.getRegisteredDevices()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body)
            } else {
                val message = body?.error?.message ?: response.errorBody()?.string()?.takeIf { it.isNotBlank() }
                    ?: body?.message ?: AppLocaleManager.str(R.string.repo_devices_load_err, "تعذر تحميل قائمة الأجهزة")
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Load registered devices failed", e)
            Result.failure(Exception(AppLocaleManager.str(R.string.repo_devices_net_err, "تعذر الاتصال بالخادم لتحميل الأجهزة المسجلة")))
        }
    }

    suspend fun revokeRegisteredDevice(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = api.revokeRegisteredDevice(deviceId)
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(Unit)
            } else {
                val message = body?.message ?: body?.error?.message
                    ?: response.errorBody()?.string()?.takeIf { it.isNotBlank() }
                    ?: AppLocaleManager.str(R.string.repo_device_remove_err, "تعذر إزالة الجهاز")
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Revoke registered device failed", e)
            Result.failure(Exception(AppLocaleManager.str(R.string.repo_device_remove_net_err, "تعذر الاتصال بالخادم لإزالة الجهاز")))
        }
    }

    suspend fun logout(
        context: android.content.Context? = null,
        revokeServerSession: Boolean = true,
        preservedGenerationMarker: String? = null,
        wipeAllPrivateFiles: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (revokeServerSession && !NetworkModule.currentAuthToken().isNullOrBlank()) {
            try {
                val response = api.logoutCurrentDevice()
                if (!response.isSuccessful || response.body()?.success != true) {
                    Log.w("TanweerRepository", "Server did not confirm logout (HTTP ${response.code()})")
                }
            } catch (e: Exception) {
                Log.w("TanweerRepository", "Could not revoke server session during offline logout: ${e.message}")
            }
        }

        mutationQueue.isDrainAllowed = false
        invalidateChatConnection()
        mutationQueue.stopAndAwait()

        if (context != null) {
            val homeworkIds = runCatching { db.homeworkDao().getAllHomeworkIds() }
                .onFailure { Log.w("TanweerRepository", "Could not read homework reminder IDs before reset", it) }
                .getOrDefault(emptyList())
            val examIds = runCatching { db.examDao().getAllExamIds() }
                .onFailure { Log.w("TanweerRepository", "Could not read exam reminder IDs before reset", it) }
                .getOrDefault(emptyList())

            com.magd.tanweer.data.notifications.TanweerNotificationManager
                .cancelAccountReminders(context, homeworkIds, examIds)
            com.magd.tanweer.util.StudentNotebookManager.clearAllUserData(context)

            if (wipeAllPrivateFiles) {
                // Only the explicit system-wide purge removes shared downloaded books
                // and every app-private cache. Ordinary logout keeps shared PDF downloads.
                clearDirectoryContents(context.filesDir)
                clearDirectoryContents(context.cacheDir)
                context.externalCacheDir?.let(::clearDirectoryContents)
                clearDirectoryContents(context.noBackupFilesDir)
            }
        }

        db.clearAllTables()
        NetworkModule.setAuthToken(null)

        if (context != null) {
            com.magd.tanweer.data.notifications.PushTokenSyncManager.clearLocalSyncState(context)
            val prefs = context.getSharedPreferences("tanweer_prefs", android.content.Context.MODE_PRIVATE)
            val editor = prefs.edit()
            com.magd.tanweer.util.LocalAccountDataPolicy.keysToRemove(prefs.all.keys).forEach(editor::remove)
            if (!editor.commit()) {
                Log.w("TanweerRepository", "Could not persist every account-scoped preference cleanup")
            }
            if (preservedGenerationMarker != null) {
                Log.d("TanweerRepository", "Preserving active data-generation marker during forced reset")
            }
        }
    }

    private fun clearDirectoryContents(directory: File) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException(AppLocaleManager.str(R.string.repo_wipe_mkdir_err, "تعذر إنشاء مجلد التخزين لتنظيف بيانات الحساب"))
        }
        val children = directory.listFiles()
            ?: throw IOException(AppLocaleManager.str(R.string.repo_wipe_readdir_err, "تعذر قراءة محتويات مجلد بيانات التطبيق"))
        children.forEach { child ->
            if (!child.deleteRecursively() && child.exists()) {
                throw IOException(AppLocaleManager.str(R.string.repo_wipe_rm_file_err, "تعذر حذف ملف محلي أثناء تصفير بيانات الحساب"))
            }
        }
    }

    // =========================================================================
    // UNIFIED SYNC ENGINE: Server -> Sync Engine -> Room -> Compose UI
    // =========================================================================

    /**
     * Startup reconciliation. The server is authoritative: refresh the signed-in
     * user's profile and active memberships first, then fetch the current academic
     * view and every server-backed section for every group the user actively belongs to.
     */
    suspend fun syncInitial(groupId: String, todayDate: String): SyncResult = withContext(Dispatchers.IO) {
        try {
            val results = mutableListOf<SyncResult>()

            // These must run first because they determine the current server identity
            // and the set of groups the authenticated account is allowed to access.
            results.add(syncProfile())
            results.add(syncGroups())

            val refreshedUser = db.userDao().getUserSync()
            val activeGroups = db.groupDao().getMyGroupsSync()
            val effectiveGroupId = activeGroups.firstOrNull { it.id == groupId }?.id
                ?: activeGroups.firstOrNull { it.id == refreshedUser?.defaultGroupId }?.id
                ?: activeGroups.firstOrNull()?.id
                ?: ""

            // Daily view is date-scoped; the complete group archives are synchronized below.
            if (effectiveGroupId.isNotBlank() && todayDate.isNotBlank()) {
                results.add(syncDay(effectiveGroupId, todayDate))
            }

            // This fetches the cross-group archive and reconciles lessons, homework,
            // exams, events, schedules, issues, and the selected calendar month.
            results.add(syncStudentAcademicArchive(todayDate.takeIf { it.length >= 7 }?.take(7)))

            // Books belong to the student's grade, not to a particular joined group.
            // New accounts with no group membership must still receive their catalog.
            refreshedUser?.gradeId?.let { gradeId ->
                results.add(syncBooks(gradeId))
            }

            val errors = results.filterIsInstance<SyncResult.Error>()
            val offlines = results.filterIsInstance<SyncResult.Offline>()
            when {
                errors.isNotEmpty() && errors.size == results.size ->
                    SyncResult.Error(errors.first().message, errors.first().isNetworkError)
                offlines.isNotEmpty() && offlines.size == results.size ->
                    SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_full_sync_incomplete, "وضع عدم الاتصال: تعذر إكمال المزامنة الكاملة"))
                errors.isNotEmpty() || offlines.isNotEmpty() ->
                    SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_partial_sync, "اكتملت مزامنة بعض الأقسام، وبقيت أقسام أخرى في وضع عدم الاتصال أو معلقة"))
                else -> SyncResult.Success()
            }
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Initial server reconciliation error", e)
            SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_full_sync_incomplete, "وضع عدم الاتصال: تعذر إكمال المزامنة الكاملة"))
        }
    }

    suspend fun syncContents(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getContents(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val list = body.contents
                if (!ServerSnapshotValidation.hasMatchingCount(body.totalCount, list.size) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(list.map { it.id }) ||
                    list.any { it.groupId != groupId }
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_lessons_snapshot_invalid,
                            "لقطة الدروس غير مكتملة أو مكررة أو لا تطابق المجموعة المطلوبة؛ احتُفظت البيانات المحلية دون مسحها"
                        )
                    )
                }

                val entities = list.map { item ->
                    val mediaJson = if (item.media.isNotEmpty()) {
                        try {
                            ContentMediaJson.serialize(item.media)
                        } catch (_: Exception) { "[]" }
                    } else "[]"
                    ContentEntity(
                        id = item.id,
                        groupId = item.groupId,
                        studyDate = item.studyDate,
                        subjectId = item.subjectId,
                        type = item.type,
                        title = item.title,
                        description = item.description,
                        createdBy = item.createdBy,
                        authorName = item.authorName,
                        authorGradeSection = item.authorGradeSection,
                        viewsCount = item.viewsCount,
                        usefulCount = item.usefulCount,
                        createdAt = item.createdAt,
                        subjectName = item.subjectName,
                        subjectIcon = item.subjectIcon,
                        colorHex = item.colorHex,
                        mediaUrlsJson = mediaJson,
                        syncStatus = "SYNCED"
                    )
                }

                db.withTransaction {
                    val reconciledContents = ServerSnapshotReconciliation.preservePending(
                        serverRows = entities,
                        localPendingRows = db.contentDao().getPendingContents(groupId)
                    ) { it.id }
                    db.contentDao().clearSyncedContents(groupId)
                    if (reconciledContents.isNotEmpty()) db.contentDao().insertContents(reconciledContents)
                }
                SyncResult.Success(entities.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_lessons_sync_failed, "فشل مزامنة الدروس للشعبة"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_lessons_failed, "أوفلاين: تعذر جلب الدروس"))
        }
    }

    suspend fun syncStudentAcademicArchive(calendarMonth: String? = null): SyncResult = withContext(Dispatchers.IO) {
        try {
            val subResults = mutableListOf<SyncResult>()

            // Pull the account-scoped cross-grade archive from the authenticated server.
            try {
                val archiveRes = api.getAcademicArchive()
                val archiveBody = archiveRes.body()
                if (archiveRes.isSuccessful && archiveBody?.success == true) {
                    if (!ServerSnapshotValidation.hasMatchingCount(archiveBody.totalCount, archiveBody.contents.size) ||
                        !ServerSnapshotValidation.hasUniqueNonBlankIds(archiveBody.contents.map { it.id })
                    ) {
                        subResults.add(
                            SyncResult.Error(
                                AppLocaleManager.str(
                                    R.string.repo_archive_snapshot_invalid,
                                    "لقطة الأرشيف الأكاديمي غير مكتملة أو تحتوي معرّفات مكررة؛ احتُفظت البيانات المحلية"
                                )
                            )
                        )
                    } else {
                        val entities = archiveBody.contents.map {
                            val mediaJson = if (it.media.isNotEmpty()) {
                                try {
                                    ContentMediaJson.serialize(it.media)
                                } catch (_: Exception) { "[]" }
                            } else "[]"
                            ContentEntity(
                                id = it.id,
                                groupId = it.groupId,
                                studyDate = it.studyDate,
                                subjectId = it.subjectId,
                                type = it.type,
                                title = it.title,
                                description = it.description,
                                createdBy = it.createdBy,
                                authorName = it.authorName,
                                authorGradeSection = it.authorGradeSection,
                                viewsCount = it.viewsCount,
                                usefulCount = it.usefulCount,
                                createdAt = it.createdAt,
                                subjectName = it.subjectName,
                                subjectIcon = it.subjectIcon,
                                colorHex = it.colorHex,
                                mediaUrlsJson = mediaJson,
                                syncStatus = "SYNCED"
                            )
                        }
                        db.withTransaction {
                            val safeArchiveContents = ServerSnapshotReconciliation.preservePending(
                                serverRows = entities,
                                localPendingRows = db.contentDao().getAllPendingContents()
                            ) { it.id }
                            if (safeArchiveContents.isNotEmpty()) db.contentDao().insertContents(safeArchiveContents)
                        }

                    subResults.add(SyncResult.Success(entities.size))
                    }
                } else {
                    subResults.add(resolveHttpError(archiveRes, AppLocaleManager.str(R.string.repo_archive_fetch_err, "تعذر جلب الأرشيف الأكاديمي")))
                }
            } catch (e: Exception) {
                subResults.add(resolveException(e, AppLocaleManager.str(R.string.repo_archive_fetch_err, "تعذر جلب الأرشيف الأكاديمي")))
            }

            // getMyGroupsSync() contains only active memberships returned by /groups.
            // Never request another account's private group data or treat discoverable
            // groups as joined groups.
            val activeGroups = db.groupDao().getMyGroupsSync()
            for (group in activeGroups) {
                try {
                    subResults.add(syncContents(group.id))
                    subResults.add(syncHomeworks(group.id))
                    subResults.add(syncExams(group.id))
                    subResults.add(syncEvents(group.id))
                    subResults.add(syncSchedule(group.id))
                    subResults.add(syncIssues(group.id))
                    if (!calendarMonth.isNullOrBlank()) {
                        subResults.add(syncCalendarMonth(group.id, calendarMonth))
                    }
                } catch (e: Exception) {
                    Log.w("TanweerRepository", "Failed syncing server data for group ${group.id}: ${e.message}")
                    subResults.add(
                        resolveException(
                            e,
                            AppLocaleManager.str(
                                R.string.repo_archive_group_sync_err,
                                "تعذر مزامنة بيانات المجموعة %1\$s",
                                group.name
                            )
                        )
                    )
                }
            }

            val errors = subResults.filterIsInstance<SyncResult.Error>()
            val offlines = subResults.filterIsInstance<SyncResult.Offline>()
            val successes = subResults.filterIsInstance<SyncResult.Success>()

            when {
                errors.isNotEmpty() && errors.size == subResults.size ->
                    SyncResult.Error(errors.first().message, errors.first().isNetworkError)
                offlines.isNotEmpty() && offlines.size == subResults.size ->
                    SyncResult.Offline(AppLocaleManager.str(R.string.repo_archive_offline, "وضع عدم الاتصال: تعذر إكمال مزامنة الأرشيف الأكاديمي"))
                errors.isNotEmpty() || offlines.isNotEmpty() ->
                    SyncResult.Offline(
                        AppLocaleManager.str(
                            R.string.repo_archive_partial,
                            "اكتملت مزامنة بعض أقسام الأرشيف (%1\$d/%2\$d)، وبقيت أقسام أخرى غير مكتملة أو دون اتصال",
                            successes.size,
                            subResults.size
                        )
                    )
                else -> SyncResult.Success(successes.size)
            }
        } catch (e: Exception) {
            Log.e("TanweerRepository", "Academic archive reconciliation failed", e)
            SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_archive, "أوفلاين: الأرشيف الأكاديمي"))
        }
    }

    private fun <T> resolveHttpError(res: retrofit2.Response<T>, defaultOfflineMsg: String): SyncResult {
        val code = res.code()
        val apiError = NetworkExceptionClassifier.extractServerError(res)
        val classified = NetworkExceptionClassifier.classifyHttpFailure(code, apiError, defaultOfflineMsg)
        networkMonitor?.recordPrimaryApiOutcome(succeeded = false, wasNetworkError = false, snapshot = currentSnapshotOrOnlineAssumed())
        return when (code) {
            401 -> SyncResult.Error(apiError?.message?.takeIf { it.isNotBlank() } ?: AppLocaleManager.str(R.string.repo_http_401, "انتهت الجلسة، يرجى تسجيل الدخول مجددًا (401)"))
            403 -> SyncResult.Error(apiError?.message?.takeIf { it.isNotBlank() } ?: AppLocaleManager.str(R.string.repo_http_403, "ليس لديك الصلاحية للوصول إلى هذه البيانات (403)"))
            404 -> SyncResult.Error(apiError?.message?.takeIf { it.isNotBlank() } ?: AppLocaleManager.str(R.string.repo_http_404, "المورد المطلوب غير موجود (404)"))
            429 -> SyncResult.Error(classified.serverMessage ?: AppLocaleManager.str(R.string.repo_http_429, "طلبات كثيرة جداً، يرجى الانتظار قليلاً (429)"), isNetworkError = false)
            in 500..599 -> SyncResult.Error(classified.serverMessage ?: AppLocaleManager.str(R.string.repo_http_5xx, "خطأ في خادم تنوير (%1\$d)، يجري المتابعة", code), isNetworkError = false)
            else -> SyncResult.Error(
                classified.serverMessage ?: res.message()?.ifBlank { null } ?: AppLocaleManager.str(R.string.repo_http_other, "خطأ في الاتصال (%1\$d)", code),
                isNetworkError = false
            )
        }
    }

    private fun resolveException(e: Exception, offlineReason: String): SyncResult {
        if (e is CancellationException) throw e
        val snapshot = currentSnapshotOrOnlineAssumed()
        val classified = NetworkExceptionClassifier.classifyThrowable(e, snapshot)
        networkMonitor?.recordPrimaryApiOutcome(
            succeeded = false,
            wasNetworkError = classified.isNetworkOrTransportIssue,
            snapshot = snapshot
        )
        return if (e is java.io.IOException || e is java.net.SocketTimeoutException || e is java.net.UnknownHostException) {
            SyncResult.Offline(offlineReason)
        } else {
            SyncResult.Error(e.localizedMessage ?: AppLocaleManager.str(R.string.repo_unexpected_err, "حدث خطأ غير متوقع"), isNetworkError = false)
        }
    }

    suspend fun syncProfile(): SyncResult = withContext(Dispatchers.IO) {
        val requestedSession = db.userDao().getUserSync()
            ?: return@withContext SyncResult.Error(AppLocaleManager.str(R.string.repo_profile_no_session, "لا توجد جلسة حساب نشطة للتحقق من الملف الشخصي"))
        val requestedUserId = requestedSession.id
        val requestedToken = requestedSession.token
        if (requestedUserId.isBlank() || requestedToken.isBlank()) {
            return@withContext SyncResult.Error(AppLocaleManager.str(R.string.repo_profile_incomplete_session, "بيانات الجلسة غير مكتملة؛ لم يتم تحديث الملف الشخصي"))
        }

        try {
            val res = api.getProfile()
            if (!res.isSuccessful) {
                return@withContext resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_profile, "أوفلاين: الملف الشخصي"))
            }
            networkMonitor?.recordPrimaryApiOutcome(succeeded = true, wasNetworkError = false, snapshot = currentSnapshotOrOnlineAssumed())

            val body = res.body()
            val user = body?.user
            if (body?.success != true || user == null) {
                return@withContext SyncResult.Error(AppLocaleManager.str(R.string.repo_profile_incomplete_resp, "استجابة الملف الشخصي غير مكتملة؛ احتُفظ بالبيانات المحلية"))
            }

            val currentSession = db.userDao().getUserSync()
            if (currentSession == null || !ProfileSnapshotPolicy.belongsToCurrentSession(
                    requestedUserId = requestedUserId,
                    requestedToken = requestedToken,
                    responseUserId = user.id,
                    currentUserId = currentSession.id,
                    currentToken = currentSession.token
                )
            ) {
                return@withContext SyncResult.Error(AppLocaleManager.str(R.string.repo_profile_account_changed, "تغير الحساب أثناء جلب الملف الشخصي؛ تم تجاهل الاستجابة القديمة"))
            }

            val stats = user.stats
            if (!ProfileSnapshotPolicy.hasValidStats(stats)) {
                return@withContext SyncResult.Error(AppLocaleManager.str(R.string.repo_profile_stats_unreliable, "إحصاءات الملف الشخصي غير موثوقة؛ احتُفظ بآخر لقطة محفوظة"))
            }

            db.userDao().insertUser(
                UserEntity(
                    id = user.id,
                    fullName = user.fullName,
                    phoneNumber = user.phoneNumber,
                    gradeId = user.gradeId,
                    sectionId = user.sectionId,
                    role = user.role,
                    defaultGroupId = user.defaultGroupId,
                    token = requestedToken,
                    lessonsCount = stats!!.lessonsCount,
                    homeworksCount = stats.homeworksCount,
                    issuesCount = stats.issuesCount,
                    photosCount = stats.photosCount
                )
            )
            SyncResult.Success(1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_profile, "أوفلاين: الملف الشخصي"))
        }
    }

    /** Returns stored profile statistics only after syncProfile() succeeds. */
    suspend fun getStoredProfileStats(userId: String): UserStats? = withContext(Dispatchers.IO) {
        if (userId.isBlank()) return@withContext null
        val session = db.userDao().getUserSync()?.takeIf { it.id == userId } ?: return@withContext null
        UserStats(
            lessonsCount = session.lessonsCount,
            homeworksCount = session.homeworksCount,
            issuesCount = session.issuesCount,
            photosCount = session.photosCount
        ).takeIf(ProfileSnapshotPolicy::hasValidStats)
    }

    suspend fun syncGroups(): SyncResult = withContext(Dispatchers.IO) {
        try {
            val res = api.getGroups()
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val myEntities = body.myGroups.map {
                    GroupEntity(
                        id = it.id,
                        name = it.name,
                        type = it.type,
                        description = it.description,
                        icon = it.icon,
                        role = it.role,
                        memberCount = it.memberCount,
                        isDiscoverable = false,
                        isOfficial = (it.type == "CLASS" || it.id.startsWith("class_") || it.role == "OFFICIAL"),
                        visibility = it.visibility,
                        chatPolicy = it.chatPolicy
                    )
                }
                val discoverEntities = body.discoverGroups.map {
                    GroupEntity(
                        id = it.id,
                        name = it.name,
                        type = it.type,
                        description = it.description,
                        icon = it.icon,
                        role = it.role,
                        memberCount = it.memberCount,
                        isDiscoverable = true,
                        isOfficial = (it.type == "CLASS" || it.id.startsWith("class_") || it.role == "OFFICIAL"),
                        visibility = it.visibility,
                        chatPolicy = it.chatPolicy
                    )
                }
                val allEntities = myEntities + discoverEntities
                val serverMyGroupIds = myEntities.map { it.id }
                if (serverMyGroupIds.any { it.isBlank() } || serverMyGroupIds.toSet().size != serverMyGroupIds.size) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_groups_snapshot_invalid,
                            "أعاد الخادم قائمة مجموعات غير مكتملة أو مكررة؛ احتُفظ بالمجموعات المحلية"
                        )
                    )
                }
                // The authenticated server snapshot is authoritative for active memberships.
                // Replacing group metadata does not delete academic caches: lesson, homework,
                // exam, and archive data live in independent Room tables.
                db.withTransaction {
                    db.groupDao().clearGroups()
                    if (allEntities.isNotEmpty()) db.groupDao().insertGroups(allEntities)
                }
                SyncResult.Success(allEntities.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_groups, "أوفلاين: المجموعات"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_groups, "أوفلاين: المجموعات"))
        }
    }

    suspend fun syncSchedule(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getSchedule(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val slotPositions = body.slots.map { "${it.dayOfWeek}:${it.slotOrder}" }
                if (!ServerSnapshotValidation.hasUniqueNonBlankIds(body.slots.map { it.id }) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(slotPositions) ||
                    body.slots.any { it.slotOrder < 1 }
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_schedule_snapshot_invalid,
                            "لقطة الجدول تحتوي حصصاً مكررة أو ترتيباً غير صالح؛ احتُفظ بالجدول المحلي دون استبداله"
                        )
                    )
                }
                val slots = body.slots.map {
                    ScheduleSlotEntity(
                        id = it.id,
                        groupId = groupId,
                        dayOfWeek = it.dayOfWeek,
                        slotOrder = it.slotOrder,
                        subjectId = it.subjectId,
                        subjectName = it.subjectName,
                        subjectIcon = it.subjectIcon,
                        colorHex = it.colorHex,
                        startTime = it.startTime,
                        endTime = it.endTime,
                        syncStatus = "SYNCED"
                    )
                }

                // Room applies delete + insert + local mutation preservation in one transaction.
                db.scheduleDao().reconcileGroupSchedule(groupId, slots)
                mutationQueue.triggerDrain()
                SyncResult.Success(slots.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_schedule, "أوفلاين: جدول الحصص"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_schedule, "أوفلاين: جدول الحصص"))
        }
    }

    suspend fun syncDay(groupId: String, date: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || date.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getDayDetail(date, groupId)
            if (res.isSuccessful && res.body()?.success == true) {
                val body = res.body()!!
                if (body.date != date ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.contents.map { it.id }) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.homeworks.map { it.id }) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.exams.map { it.id }) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.events.map { it.id }) ||
                    body.contents.any { it.groupId != groupId || it.studyDate != date } ||
                    body.homeworks.any {
                        it.groupId != groupId || (it.studyDate != date && it.dueDate != date)
                    } ||
                    body.exams.any { it.groupId != groupId || it.examDate != date } ||
                    body.events.any {
                        (it.groupId != groupId && it.groupId != "all") || it.eventDate != date
                    }
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_day_snapshot_invalid,
                            "لقطة اليوم لا تطابق التاريخ أو المجموعة، أو تحتوي سجلات مكررة؛ احتُفظت البيانات المحلية دون مسحها"
                        )
                    )
                }

                db.withTransaction {
                    // Reconcile Lessons for this date
                    val contents = body.contents.map {
                        val existing = db.contentDao().getContentById(it.id)
                        val mediaJson = if (it.media.isNotEmpty()) {
                            try {
                                ContentMediaJson.serialize(it.media)
                            } catch (_: Exception) { existing?.mediaUrlsJson ?: "[]" }
                        } else {
                            existing?.mediaUrlsJson ?: "[]"
                        }
                        ContentEntity(
                            id = it.id,
                            groupId = it.groupId,
                            studyDate = it.studyDate,
                            subjectId = it.subjectId,
                            type = it.type,
                            title = it.title,
                            description = it.description,
                            createdBy = it.createdBy,
                            authorName = it.authorName,
                            authorGradeSection = it.authorGradeSection,
                            viewsCount = it.viewsCount,
                            usefulCount = it.usefulCount,
                            createdAt = it.createdAt,
                            subjectName = it.subjectName,
                            subjectIcon = it.subjectIcon,
                            colorHex = it.colorHex,
                            mediaUrlsJson = mediaJson,
                            syncStatus = "SYNCED"
                        )
                    }
                    val reconciledDayContents = ServerSnapshotReconciliation.preservePending(
                        serverRows = contents,
                        localPendingRows = db.contentDao().getPendingContents(groupId)
                    ) { it.id }
                    db.contentDao().clearSyncedContentsForDate(groupId, date)
                    if (reconciledDayContents.isNotEmpty()) {
                        db.contentDao().insertContents(reconciledDayContents)
                    }

                    // Reconcile Homeworks for this date
                    db.homeworkDao().clearSyncedHomeworksForDate(groupId, date)
                    if (body.homeworks.isNotEmpty()) {
                        val currentUserId = db.userDao().getUserSync()?.id ?: "local_user"
                        val homeworks = body.homeworks.map {
                            val pendingToggle = db.outboxDao().getPendingByEntityId(it.id)
                            if (pendingToggle == null || pendingToggle.entityType != "HOMEWORK_TOGGLE") {
                                if (it.isCompleted) {
                                    db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = it.id, userId = currentUserId))
                                } else {
                                    db.homeworkDao().deleteCompletion(it.id, currentUserId)
                                }
                            }
                            HomeworkEntity(
                                id = it.id,
                                groupId = it.groupId,
                                studyDate = it.studyDate,
                                dueDate = it.dueDate,
                                subjectId = it.subjectId,
                                title = it.title,
                                details = it.details,
                                pageNumbers = it.pageNumbers,
                                questionNumbers = it.questionNumbers,
                                taskType = it.taskType,
                                subjectName = it.subjectName,
                                subjectIcon = it.subjectIcon,
                                colorHex = it.colorHex,
                                mediaUrlsJson = serializeStringList(it.mediaUrls),
                                createdAt = it.createdAt,
                                isOfficial = it.isOfficial,
                                createdBy = it.createdBy
                            )
                        }
                        val reconciledDayHomeworks = ServerSnapshotReconciliation.preservePending(
                            serverRows = homeworks,
                            localPendingRows = db.homeworkDao().getPendingHomeworks(groupId)
                        ) { it.id }
                        db.homeworkDao().insertHomeworks(reconciledDayHomeworks)
                    }

                    // Reconcile Exams for this date
                    db.examDao().clearSyncedExamsForDate(groupId, date)
                    if (body.exams.isNotEmpty()) {
                        val exams = body.exams.mapNotNull {
                            if (db.outboxDao().getPendingMutation(it.id, "EXAM_DELETE") != null) {
                                return@mapNotNull null
                            }
                            val local = db.examDao().getExamById(it.id)
                            val pendingToggle = db.outboxDao().getPendingByEntityId(it.id)
                            val isDone = if (pendingToggle != null && pendingToggle.entityType == "EXAM_TOGGLE") {
                                local?.isCompleted ?: it.isCompleted
                            } else if (local != null && local.syncStatus == "PENDING") {
                                local.isCompleted
                            } else {
                                it.isCompleted
                            }
                            val finalExamType = if (it.examType.isNotBlank()) it.examType else (local?.examType ?: "MONTHLY")
                            ExamEntity(
                                id = it.id,
                                groupId = it.groupId,
                                examDate = it.examDate,
                                subjectId = it.subjectId,
                                title = it.title,
                                requiredChapters = it.requiredChapters,
                                notes = it.notes,
                                subjectName = it.subjectName,
                                subjectIcon = it.subjectIcon,
                                colorHex = it.colorHex,
                                isCompleted = isDone,
                                examType = finalExamType,
                                isOfficial = it.isOfficial,
                                createdBy = it.createdBy
                            )
                        }
                        val reconciledDayExams = ServerSnapshotReconciliation.preservePending(
                            serverRows = exams,
                            localPendingRows = db.examDao().getExamSnapshotPreservationRows(groupId)
                        ) { it.id }
                        db.examDao().insertExams(reconciledDayExams)
                    }

                    // Reconcile Events for this date
                    db.eventDao().clearSyncedEventsForDate(groupId, date)
                    if (body.events.isNotEmpty()) {
                        val events = body.events.map {
                            EventEntity(
                                id = it.id,
                                groupId = it.groupId,
                                eventDate = it.eventDate,
                                timeStr = it.timeStr,
                                title = it.title,
                                description = it.description,
                                category = it.category,
                                location = it.location,
                                createdAt = it.createdAt,
                                createdBy = it.createdBy,
                                sourceName = it.sourceName,
                                isOfficial = it.isOfficial
                            )
                        }
                        val reconciledDayEvents = ServerSnapshotReconciliation.preservePending(
                            serverRows = events,
                            localPendingRows = db.eventDao().getPendingEvents(groupId)
                        ) { it.id }
                        db.eventDao().insertEvents(reconciledDayEvents)
                    }

                }

                mutationQueue.triggerDrain()
                SyncResult.Success(body.contents.size + body.homeworks.size + body.exams.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_day_events, "أوفلاين: أحداث اليوم"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_day_events, "أوفلاين: أحداث اليوم"))
        }
    }

    suspend fun syncHomeworks(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getHomeworks(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                if (!ServerSnapshotValidation.hasOptionalMatchingCount(body.totalCount, body.homeworks.size) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.homeworks.map { it.id }) ||
                    !ServerSnapshotValidation.allBelongToGroup(body.homeworks.map { it.groupId }, groupId)
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_homeworks_snapshot_invalid,
                            "لقطة الواجبات تحتوي معرفات فارغة/مكررة أو لا تطابق المجموعة؛ احتُفظت البيانات المحلية"
                        )
                    )
                }
                val currentUserId = db.userDao().getUserSync()?.id ?: "local_user"
                val completedIds = mutableListOf<String>()
                val incompleteIds = mutableListOf<String>()
                val hwList = body.homeworks.map { item ->
                    val pendingToggle = db.outboxDao().getPendingByEntityId(item.id)
                    if (pendingToggle == null || pendingToggle.entityType != "HOMEWORK_TOGGLE") {
                        if (item.isCompleted) completedIds.add(item.id) else incompleteIds.add(item.id)
                    }
                    HomeworkEntity(
                        id = item.id,
                        groupId = item.groupId,
                        studyDate = item.studyDate,
                        dueDate = item.dueDate,
                        subjectId = item.subjectId,
                        title = item.title,
                        details = item.details,
                        pageNumbers = item.pageNumbers,
                        questionNumbers = item.questionNumbers,
                        taskType = item.taskType,
                        subjectName = item.subjectName,
                        subjectIcon = item.subjectIcon,
                        colorHex = item.colorHex,
                        mediaUrlsJson = serializeStringList(item.mediaUrls),
                        createdAt = item.createdAt,
                        isOfficial = item.isOfficial,
                        createdBy = item.createdBy
                    )
                }
                db.withTransaction {
                    val reconciledHomeworks = ServerSnapshotReconciliation.preservePending(
                        serverRows = hwList,
                        localPendingRows = db.homeworkDao().getPendingHomeworks(groupId)
                    ) { it.id }
                    db.homeworkDao().clearSyncedHomeworks(groupId)
                    if (reconciledHomeworks.isNotEmpty()) db.homeworkDao().insertHomeworks(reconciledHomeworks)
                    completedIds.forEach { db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = it, userId = currentUserId)) }
                    incompleteIds.forEach { db.homeworkDao().deleteCompletion(it, currentUserId) }
                }
                SyncResult.Success(hwList.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_homeworks, "أوفلاين: الواجبات"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_homeworks, "أوفلاين: الواجبات"))
        }
    }

    suspend fun syncExams(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getExams(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                if (!ServerSnapshotValidation.hasOptionalMatchingCount(body.totalCount, body.exams.size) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.exams.map { it.id }) ||
                    !ServerSnapshotValidation.allBelongToGroup(body.exams.map { it.groupId }, groupId)
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_exams_snapshot_invalid,
                            "لقطة الاختبارات تحتوي معرفات فارغة/مكررة أو لا تطابق المجموعة؛ احتُفظت البيانات المحلية"
                        )
                    )
                }
                val exams = body.exams.mapNotNull {
                    if (db.outboxDao().getPendingMutation(it.id, "EXAM_DELETE") != null) {
                        return@mapNotNull null
                    }
                    val local = db.examDao().getExamById(it.id)
                    val pendingToggle = db.outboxDao().getPendingByEntityId(it.id)
                    val isDone = if (pendingToggle != null && pendingToggle.entityType == "EXAM_TOGGLE") {
                        local?.isCompleted ?: it.isCompleted
                    } else if (local != null && local.syncStatus == "PENDING") {
                        local.isCompleted
                    } else {
                        it.isCompleted
                    }
                    val finalExamType = if (it.examType.isNotBlank()) it.examType else (local?.examType ?: "MONTHLY")
                    ExamEntity(
                        id = it.id,
                        groupId = it.groupId,
                        examDate = it.examDate,
                        subjectId = it.subjectId,
                        title = it.title,
                        requiredChapters = it.requiredChapters,
                        notes = it.notes,
                        subjectName = it.subjectName,
                        subjectIcon = it.subjectIcon,
                        colorHex = it.colorHex,
                        isCompleted = isDone,
                        examType = finalExamType,
                        syncStatus = "SYNCED",
                        isOfficial = it.isOfficial,
                        createdBy = it.createdBy
                    )
                }
                db.withTransaction {
                    val reconciledExams = ServerSnapshotReconciliation.preservePending(
                        serverRows = exams,
                        localPendingRows = db.examDao().getExamSnapshotPreservationRows(groupId)
                    ) { it.id }
                    db.examDao().clearSyncedExams(groupId)
                    if (reconciledExams.isNotEmpty()) db.examDao().insertExams(reconciledExams)
                }
                SyncResult.Success(exams.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_exams, "أوفلاين: الاختبارات"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_exams, "أوفلاين: الاختبارات"))
        }
    }

    suspend fun syncEvents(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getEvents(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                if (!ServerSnapshotValidation.hasOptionalMatchingCount(body.totalCount, body.events.size) ||
                    !ServerSnapshotValidation.hasUniqueNonBlankIds(body.events.map { it.id }) ||
                    !ServerSnapshotValidation.allBelongToGroup(
                        body.events.map { it.groupId },
                        groupId,
                        allowGlobalGroup = true
                    )
                ) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_events_snapshot_invalid,
                            "لقطة الفعاليات تحتوي معرفات فارغة/مكررة أو مجموعات غير مصرح بها؛ احتُفظت البيانات المحلية"
                        )
                    )
                }
                val events = body.events.map {
                    EventEntity(
                        id = it.id,
                        groupId = it.groupId,
                        eventDate = it.eventDate,
                        timeStr = it.timeStr,
                        title = it.title,
                        description = it.description,
                        category = it.category,
                        location = it.location,
                        createdAt = it.createdAt,
                        createdBy = it.createdBy,
                        sourceName = it.sourceName,
                        isOfficial = it.isOfficial
                    )
                }
                db.withTransaction {
                    val reconciledEvents = ServerSnapshotReconciliation.preservePending(
                        serverRows = events,
                        localPendingRows = db.eventDao().getPendingEvents(groupId)
                    ) { it.id }
                    db.eventDao().clearSyncedEvents(groupId)
                    if (reconciledEvents.isNotEmpty()) db.eventDao().insertEvents(reconciledEvents)
                }
                SyncResult.Success(events.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_calendar, "أوفلاين: التقويم"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_calendar, "أوفلاين: التقويم"))
        }
    }

    suspend fun syncCalendarMonth(groupId: String, month: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getCalendar(groupId, month)
            if (res.isSuccessful && res.body()?.success == true) {
                val body = res.body()!!
                val validMonthlySnapshot =
                    ServerSnapshotValidation.isValidYearMonth(month) &&
                    ServerSnapshotValidation.hasUniqueNonBlankIds(body.contentsByDate.map { it.date }) &&
                    ServerSnapshotValidation.allBelongToMonth(body.contentsByDate.map { it.date }, month) &&
                    body.contentsByDate.all { it.count >= 0 } &&
                    ServerSnapshotValidation.hasUniqueNonBlankIds(body.exams.map { it.id }) &&
                    ServerSnapshotValidation.allBelongToGroup(body.exams.map { it.groupId }, groupId) &&
                    ServerSnapshotValidation.allBelongToMonth(body.exams.map { it.examDate }, month) &&
                    ServerSnapshotValidation.hasUniqueNonBlankIds(body.homeworks.map { it.id }) &&
                    ServerSnapshotValidation.allBelongToGroup(body.homeworks.map { it.groupId }, groupId) &&
                    body.homeworks.all {
                        ServerSnapshotValidation.belongsToMonth(it.studyDate, month) ||
                            ServerSnapshotValidation.belongsToMonth(it.dueDate, month)
                    } &&
                    ServerSnapshotValidation.hasUniqueNonBlankIds(body.events.map { it.id }) &&
                    ServerSnapshotValidation.allBelongToGroup(
                        body.events.map { it.groupId },
                        groupId,
                        allowGlobalGroup = true
                    ) &&
                    ServerSnapshotValidation.allBelongToMonth(body.events.map { it.eventDate }, month)

                if (!validMonthlySnapshot) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_month_snapshot_invalid,
                            "لقطة التقويم الشهري ناقصة أو مكررة أو تتضمن سجلات خارج الشهر/المجموعة؛ احتُفظت البيانات المحلية دون مسحها"
                        )
                    )
                }
                var count = 0

                db.withTransaction {
                    // Point 16: Full reconciliation of old month data on server deletion
                    db.examDao().clearSyncedExamsForMonth(groupId, month)
                    db.eventDao().clearSyncedEventsForMonth(groupId, month)
                    db.homeworkDao().clearSyncedHomeworksForMonth(groupId, month)

                    // 1. Process and cache exams
                    if (body.exams.isNotEmpty()) {
                        val exams = body.exams.mapNotNull {
                            if (db.outboxDao().getPendingMutation(it.id, "EXAM_DELETE") != null) {
                                return@mapNotNull null
                            }
                            val local = db.examDao().getExamById(it.id)
                            val pendingToggle = db.outboxDao().getPendingByEntityId(it.id)
                            val isDone = if (pendingToggle != null && pendingToggle.entityType == "EXAM_TOGGLE") {
                                local?.isCompleted ?: it.isCompleted
                            } else if (local != null && local.syncStatus == "PENDING") {
                                local.isCompleted
                            } else {
                                it.isCompleted
                            }
                            val finalExamType = if (it.examType.isNotBlank()) it.examType else (local?.examType ?: "MONTHLY")
                            ExamEntity(
                                id = it.id,
                                groupId = it.groupId,
                                examDate = it.examDate,
                                subjectId = it.subjectId,
                                title = it.title,
                                requiredChapters = it.requiredChapters,
                                notes = it.notes,
                                subjectName = it.subjectName,
                                subjectIcon = it.subjectIcon,
                                colorHex = it.colorHex,
                                isCompleted = isDone,
                                examType = finalExamType,
                                isOfficial = it.isOfficial,
                                createdBy = it.createdBy
                            )
                        }
                        val reconciledMonthExams = ServerSnapshotReconciliation.preservePending(
                            serverRows = exams,
                            localPendingRows = db.examDao().getExamSnapshotPreservationRows(groupId)
                        ) { it.id }
                        db.examDao().insertExams(reconciledMonthExams)
                        count += exams.size
                    }

                    // 2. Process and cache events
                    if (body.events.isNotEmpty()) {
                        val events = body.events.map {
                            EventEntity(
                                id = it.id,
                                groupId = it.groupId,
                                eventDate = it.eventDate,
                                timeStr = it.timeStr,
                                title = it.title,
                                description = it.description,
                                category = it.category,
                                location = it.location,
                                createdAt = it.createdAt,
                                createdBy = it.createdBy
                            )
                        }
                        val reconciledMonthEvents = ServerSnapshotReconciliation.preservePending(
                            serverRows = events,
                            localPendingRows = db.eventDao().getPendingEvents(groupId)
                        ) { it.id }
                        db.eventDao().insertEvents(reconciledMonthEvents)
                        count += events.size
                    }

                    // 3. Process and cache homeworks
                    if (body.homeworks.isNotEmpty()) {
                        val currentUserId = db.userDao().getUserSync()?.id ?: "local_user"
                        val hws = body.homeworks.map {
                            val pendingToggle = db.outboxDao().getPendingByEntityId(it.id)
                            if (pendingToggle == null || pendingToggle.entityType != "HOMEWORK_TOGGLE") {
                                if (it.isCompleted) {
                                    db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = it.id, userId = currentUserId))
                                } else {
                                    db.homeworkDao().deleteCompletion(it.id, currentUserId)
                                }
                            }
                            HomeworkEntity(
                                id = it.id,
                                groupId = it.groupId,
                                studyDate = it.studyDate,
                                dueDate = it.dueDate,
                                subjectId = it.subjectId,
                                title = it.title,
                                details = it.details,
                                pageNumbers = it.pageNumbers,
                                questionNumbers = it.questionNumbers,
                                taskType = it.taskType,
                                subjectName = it.subjectName,
                                subjectIcon = it.subjectIcon,
                                colorHex = it.colorHex,
                                mediaUrlsJson = org.json.JSONArray(it.mediaUrls).toString(),
                                createdAt = it.createdAt,
                                isOfficial = it.isOfficial,
                                createdBy = it.createdBy
                            )
                        }
                        val reconciledMonthHomeworks = ServerSnapshotReconciliation.preservePending(
                            serverRows = hws,
                            localPendingRows = db.homeworkDao().getPendingHomeworks(groupId)
                        ) { it.id }
                        db.homeworkDao().insertHomeworks(reconciledMonthHomeworks)
                        count += hws.size
                    }

                }

                SyncResult.Success(count)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_full_calendar, "أوفلاين: التقويم الشامل"))
            }
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_offline_full_calendar, "أوفلاين: التقويم الشامل"))
        }
    }

    suspend fun syncIssues(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        issueDataMutex.withLock {
            if (groupId.isBlank()) return@withLock SyncResult.Offline()
            try {
                val res = api.getIssues(groupId)
                val body = res.body()
                if (res.isSuccessful && body?.success == true) {
                    if (!ServerSnapshotValidation.hasOptionalMatchingCount(body.totalCount, body.issues.size) ||
                        !ServerSnapshotValidation.hasUniqueNonBlankIds(body.issues.map { it.id }) ||
                        !ServerSnapshotValidation.allBelongToGroup(body.issues.map { it.groupId }, groupId)
                    ) {
                        return@withLock SyncResult.Error(
                            AppLocaleManager.str(
                                R.string.repo_issues_snapshot_invalid,
                                "لقطة الاستفسارات تحتوي معرفات فارغة/مكررة أو لا تطابق المجموعة؛ احتُفظت البيانات المحلية"
                            )
                        )
                    }
                    val issues = body.issues.map {
                        IssueEntity(
                            id = it.id,
                            groupId = it.groupId,
                            subjectId = it.subjectId,
                            homeworkId = it.homeworkId,
                            examId = it.examId,
                            title = it.title,
                            description = it.description,
                            status = it.status,
                            bestCommentId = it.bestCommentId,
                            authorName = it.authorName,
                            createdByUserId = it.createdByUserId,
                            subjectName = it.subjectName,
                            subjectIcon = it.subjectIcon,
                            commentsCount = it.commentsCount,
                            createdAt = it.createdAt
                        )
                    }
                    db.withTransaction {
                        val reconciledIssues = ServerSnapshotReconciliation.preservePending(
                            serverRows = issues,
                            localPendingRows = db.issueDao().getPendingIssues(groupId)
                        ) { it.id }
                        db.issueDao().clearSyncedIssues(groupId)
                        if (reconciledIssues.isNotEmpty()) db.issueDao().insertIssues(reconciledIssues)
                    }
                    SyncResult.Success(issues.size)
                } else {
                    resolveHttpError(res, AppLocaleManager.str(R.string.repo_offline_issues, "أوفلاين: الاستفسارات"))
                }
            } catch (e: Exception) {
                resolveException(e, AppLocaleManager.str(R.string.repo_offline_issues, "أوفلاين: الاستفسارات"))
            }
        }
    }

    suspend fun syncBooks(gradeId: Int, forceRefresh: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        catalogSyncMutex.withLock {
            val now = System.currentTimeMillis()
            val syncKey = "books_catalog_v2_meta"
            val lastSync = db.syncMetaDao().getLastSyncTime(syncKey) ?: 0L
            val activeSnapshot = db.libraryCatalogDao().getActiveSnapshot()
            val storedEtag = activeSnapshot?.etag
            val storedLastModified = activeSnapshot?.lastModified

            val debounceMs = 2 * 60 * 1000L
            if (!forceRefresh && activeSnapshot != null && (now - lastSync < debounceMs) && lastSync > 0L) {
                return@withLock SyncResult.Success(activeSnapshot.totalEditions)
            }

            try {
                // Fetch latest release tag best-effort (never blocks catalog v2 fetch).
                val latestReleaseTag = try {
                    gitHubApi.getBooksLatestRelease().takeIf { it.isSuccessful }?.body()?.tag_name
                } catch (_: Exception) {
                    null
                }

                // Primary authoritative source: catalog.v2.json (never merged with legacy catalog.json).
                var v2Error: String? = null
                try {
                    val v2Res = gitHubApi.getCatalogV2Raw(
                        ifNoneMatch = if (!forceRefresh) storedEtag else null,
                        ifModifiedSince = if (!forceRefresh) storedLastModified else null
                    )
                    if (v2Res.code() == 304 && activeSnapshot != null) {
                        db.syncMetaDao().setLastSyncTime(
                            SyncMetaEntity(key = syncKey, lastSyncedAt = now, etag = storedEtag)
                        )
                        return@withLock SyncResult.Success(activeSnapshot.totalEditions)
                    }
                    if (v2Res.isSuccessful) {
                        val rawBody = v2Res.body()?.string().orEmpty()
                        val newHash = com.magd.tanweer.data.model.CatalogV2ParserAndValidator.sha256Hex(rawBody)
                        if (!forceRefresh && activeSnapshot != null && activeSnapshot.contentHash == newHash) {
                            db.syncMetaDao().setLastSyncTime(
                                SyncMetaEntity(key = syncKey, lastSyncedAt = now, etag = v2Res.headers()["ETag"] ?: storedEtag)
                            )
                            return@withLock SyncResult.Success(activeSnapshot.totalEditions)
                        }
                        when (val validation = com.magd.tanweer.data.model.CatalogV2ParserAndValidator.parseAndValidate(
                            rawJson = rawBody,
                            etag = v2Res.headers()["ETag"],
                            lastModified = v2Res.headers()["Last-Modified"],
                            fallbackReleaseTag = latestReleaseTag
                        )) {
                            is com.magd.tanweer.data.model.CatalogV2ValidationResult.Valid -> {
                                val parsed = validation.catalog
                                // Project one default edition per family into compatibility `cached_books` inside the atomic swap.
                                val defaultEditions = parsed.editions.filter { it.isDefault }
                                    .ifEmpty { parsed.editions.distinctBy { it.bookFamilyId } }
                                val projectedLegacyBooks = defaultEditions.map {
                                    com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(it)
                                }
                                db.libraryCatalogDao().swapCatalogSnapshotAtomically(
                                    snapshot = parsed.snapshot,
                                    families = parsed.families,
                                    editions = parsed.editions,
                                    legacyMappings = parsed.legacyMappings,
                                    projectedLegacyBooks = projectedLegacyBooks
                                )
                                com.magd.tanweer.data.model.CatalogV2MetadataStore.put(parsed, appContext)
                                db.syncMetaDao().setLastSyncTime(
                                    SyncMetaEntity(key = syncKey, lastSyncedAt = now, etag = parsed.snapshot.etag)
                                )
                                if (!parsed.snapshot.releaseTag.isNullOrBlank()) {
                                    db.syncMetaDao().setLastSyncTime(
                                        SyncMetaEntity(
                                            key = "books_release_tag",
                                            lastSyncedAt = now,
                                            etag = parsed.snapshot.releaseTag
                                        )
                                    )
                                }
                                val count = if (gradeId == 0) parsed.editions.size else parsed.editions.count { it.gradeId == gradeId }
                                return@withLock SyncResult.Success(count)
                            }
                            is com.magd.tanweer.data.model.CatalogV2ValidationResult.Invalid -> {
                                v2Error = validation.reasons.joinToString(", ")
                                Log.w("TanweerRepository", "catalog.v2.json rejected; keeping previous valid snapshot: $v2Error")
                            }
                        }
                    } else {
                        v2Error = "HTTP_${v2Res.code()}"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    v2Error = e.message ?: "NETWORK_ERROR"
                    Log.d("TanweerRepository", "catalog.v2.json fetch note: $v2Error")
                }

                // If a valid v2 snapshot already exists locally, keep it safe and never downgrade to legacy v1.
                if (activeSnapshot != null) {
                    return@withLock SyncResult.Offline(
                        AppLocaleManager.str(R.string.repo_offline_books, "أوفلاين: الكتب المنهجية")
                    )
                }

                // Offline-first bundled v2 fallback ONLY when remote v2 is unreachable/invalid and no local snapshot exists.
                val bundledSeeded = seedBundledCatalogV2Locked(gradeId, now, syncKey)
                if (bundledSeeded != null) {
                    return@withLock bundledSeeded
                }

                // Legacy compatibility fallback ONLY when v2 is unreachable AND no local/bundled v2 snapshot exists.
                var catalogResponse: com.magd.tanweer.data.model.BooksCatalogResponse? = null
                var releasesList: List<com.magd.tanweer.data.model.GitHubRelease>? = null
                var anyLegacyReached = false
                try {
                    val catalogRes = gitHubApi.getCatalog()
                    if (catalogRes.isSuccessful && catalogRes.body() != null) {
                        catalogResponse = catalogRes.body()
                        anyLegacyReached = true
                    }
                } catch (e: Exception) {
                    Log.d("TanweerRepository", "legacy catalog.json fallback note: ${e.message}")
                }
                if (catalogResponse == null || catalogResponse.books.isEmpty()) {
                    try {
                        val ghRes = gitHubApi.getReleases()
                        if (ghRes.isSuccessful && ghRes.body() != null) {
                            releasesList = ghRes.body()
                            anyLegacyReached = true
                        }
                    } catch (e: Exception) {
                        Log.d("TanweerRepository", "GitHub Releases fallback note: ${e.message}")
                    }
                }

                val resolvedCatalog = com.magd.tanweer.util.BookCatalogResolver.resolveAndMerge(
                    catalogResponse = catalogResponse,
                    releases = releasesList
                )
                if (resolvedCatalog.books.isNotEmpty()) {
                    val filteredBooks = if (gradeId == 0) resolvedCatalog.books else resolvedCatalog.books.filter { it.gradeId == gradeId }
                    db.bookDao().reconcileBooksSnapshot(gradeId, filteredBooks)
                    db.syncMetaDao().setLastSyncTime(
                        SyncMetaEntity(
                            key = "books_sync_grade_$gradeId",
                            lastSyncedAt = now,
                            etag = resolvedCatalog.releaseTag ?: resolvedCatalog.catalogVersion ?: "legacy"
                        )
                    )
                    SyncResult.Success(filteredBooks.size)
                } else if (anyLegacyReached) {
                    SyncResult.Success(0)
                } else {
                    SyncResult.Error(AppLocaleManager.str(R.string.repo_books_load_err, "تعذر تحميل قائمة الكتب الدراسية من الخادم والمصدر الرسمي"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_books, "أوفلاين: الكتب المنهجية"))
            }
        }
    }

    /**
     * Seeds the validated bundled `assets/books/catalog.v2.json` ONLY when no active v2 snapshot exists.
     * Never overwrites a newer validated remote snapshot.
     */
    private suspend fun seedBundledCatalogV2Locked(
        gradeId: Int,
        now: Long,
        syncKey: String
    ): SyncResult? {
        val ctx = appContext ?: return null
        return try {
            val rawAsset = ctx.assets.open(
                com.magd.tanweer.data.model.CatalogV2ParserAndValidator.BUNDLED_CATALOG_ASSET_PATH
            ).bufferedReader(Charsets.UTF_8).use { it.readText() }
            when (
                val validation = com.magd.tanweer.data.model.CatalogV2ParserAndValidator.parseAndValidate(
                    rawJson = rawAsset,
                    etag = "bundled-asset-v2",
                    lastModified = null,
                    fallbackReleaseTag = "school-source-2014-2017"
                )
            ) {
                is com.magd.tanweer.data.model.CatalogV2ValidationResult.Valid -> {
                    val parsed = validation.catalog
                    val defaultEditions = parsed.editions.filter { it.isDefault }
                        .ifEmpty { parsed.editions.distinctBy { it.bookFamilyId } }
                    val projectedLegacyBooks = defaultEditions.map {
                        com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(it)
                    }
                    db.libraryCatalogDao().swapCatalogSnapshotAtomically(
                        snapshot = parsed.snapshot,
                        families = parsed.families,
                        editions = parsed.editions,
                        legacyMappings = parsed.legacyMappings,
                        projectedLegacyBooks = projectedLegacyBooks
                    )
                    com.magd.tanweer.data.model.CatalogV2MetadataStore.put(parsed, ctx)
                    db.syncMetaDao().setLastSyncTime(
                        SyncMetaEntity(key = syncKey, lastSyncedAt = 0L, etag = null)
                    )
                    val count = if (gradeId == 0) parsed.editions.size else parsed.editions.count { it.gradeId == gradeId }
                    SyncResult.Success(count)
                }
                is com.magd.tanweer.data.model.CatalogV2ValidationResult.Invalid -> {
                    Log.w("TanweerRepository", "Bundled catalog.v2.json invalid: ${validation.reasons}")
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("TanweerRepository", "Bundled catalog.v2.json unavailable: ${e.message}")
            null
        }
    }

    // =========================================================================
    // PHASE 2: LIBRARY CATALOG V2 FAMILIES, EDITIONS, FLAGS & PREFERENCES
    // =========================================================================

    fun observeAvailableBookGrades(): Flow<List<Int>> =
        db.libraryCatalogDao().observeAvailableGradeIds()

    fun observeEditionsForFamily(familyId: String): Flow<List<BookEditionEntity>> =
        db.libraryCatalogDao().observeEditionsForFamily(familyId)

    fun observeUserEditionPreferences(userId: String): Flow<List<UserBookEditionPreferenceEntity>> =
        db.libraryCatalogDao().observeUserEditionPreferences(userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })

    fun observeUserBookFlags(userId: String): Flow<List<UserBookFlagEntity>> =
        db.libraryCatalogDao().observeUserBookFlags(userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })

    fun observeDownloadedEditionFiles(): Flow<List<DownloadedEditionFileEntity>> =
        db.libraryCatalogDao().observeDownloadedEditionFiles()

    fun observeAllReadingStatesForUser(userId: String): Flow<List<BookReadingStateEntity>> =
        db.bookReadingDao().observeAllReadingStatesForUser(userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })

    suspend fun getActiveCatalogSnapshotInfo(): BookCatalogSnapshotEntity? = withContext(Dispatchers.IO) {
        db.libraryCatalogDao().getActiveSnapshot()
    }

    suspend fun setUserPreferredEdition(userId: String, bookFamilyId: String, editionId: String): Boolean = withContext(Dispatchers.IO) {
        val cleanFamilyId = bookFamilyId.trim()
        val cleanEditionId = editionId.trim()
        if (cleanFamilyId.isEmpty() || cleanEditionId.isEmpty()) {
            return@withContext false
        }
        val activeEdition = db.libraryCatalogDao().getActiveEditionForFamily(cleanFamilyId, cleanEditionId)
            ?: return@withContext false
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        db.libraryCatalogDao().saveUserEditionPreference(
            UserBookEditionPreferenceEntity(
                userId = safeUserId,
                bookFamilyId = activeEdition.bookFamilyId,
                selectedEditionId = activeEdition.editionId,
                updatedAt = System.currentTimeMillis()
            )
        )
        true
    }

    suspend fun toggleBookFavorite(userId: String, editionId: String) = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val existing = db.libraryCatalogDao().getUserBookFlag(safeUserId, editionId)
        val updated = (existing ?: UserBookFlagEntity(userId = safeUserId, editionId = editionId))
            .copy(
                isFavorite = !(existing?.isFavorite ?: false),
                updatedAt = System.currentTimeMillis()
            )
        db.libraryCatalogDao().saveUserBookFlag(updated)
    }

    suspend fun toggleBookPinOffline(userId: String, editionId: String): Boolean = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val existing = db.libraryCatalogDao().getUserBookFlag(safeUserId, editionId)
        val newPinned = !(existing?.isPinnedOffline ?: false)
        val updated = (existing ?: UserBookFlagEntity(userId = safeUserId, editionId = editionId))
            .copy(
                isPinnedOffline = newPinned,
                updatedAt = System.currentTimeMillis()
            )
        db.libraryCatalogDao().saveUserBookFlag(updated)
        newPinned
    }

    suspend fun recordEditionOpened(userId: String, editionId: String) = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val now = System.currentTimeMillis()
        val existing = db.libraryCatalogDao().getUserBookFlag(safeUserId, editionId)
        val updated = (existing ?: UserBookFlagEntity(userId = safeUserId, editionId = editionId))
            .copy(lastOpenedAt = now, updatedAt = now)
        db.libraryCatalogDao().saveUserBookFlag(updated)
    }

    suspend fun upsertDownloadedEditionRecord(file: DownloadedEditionFileEntity) = withContext(Dispatchers.IO) {
        db.libraryCatalogDao().upsertDownloadedEditionFile(file)
    }

    suspend fun removeDownloadedEditionRecord(editionId: String) = withContext(Dispatchers.IO) {
        db.libraryCatalogDao().deleteDownloadedEditionFile(editionId)
    }

    suspend fun getUserBookFlagSync(userId: String, editionId: String): UserBookFlagEntity? = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        db.libraryCatalogDao().getUserBookFlag(safeUserId, editionId)
    }

    suspend fun getDownloadedEditionFileSync(editionId: String): DownloadedEditionFileEntity? = withContext(Dispatchers.IO) {
        db.libraryCatalogDao().getDownloadedEditionFile(editionId)
    }

    fun isLocalEditionFilePresent(file: DownloadedEditionFileEntity?): Boolean {
        if (file == null || file.verificationStatus != "VERIFIED") return false
        val path = file.localPath.trim()
        if (path.isEmpty()) return false
        val diskFile = java.io.File(path)
        if (!diskFile.exists() || diskFile.length() <= 1024L) return false
        if (file.sizeBytes > 0L && diskFile.length() != file.sizeBytes) return false
        return true
    }

    enum class StorageItemStatus {
        OK,
        MISSING_FILE,
        CORRUPT
    }

    data class StorageManagerItem(
        val editionId: String,
        val bookFamilyId: String,
        val title: String,
        val subjectName: String,
        val editionLabel: String,
        val publicationYear: Int?,
        val sizeBytes: Long,
        val localPath: String,
        val isPinnedOffline: Boolean,
        val isAlternateEdition: Boolean,
        val bookItem: BookItem,
        val status: StorageItemStatus = StorageItemStatus.OK
    )

    data class StorageDeleteResult(
        val editionId: String,
        val status: com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus,
        val dbRowRemoved: Boolean
    )

    data class BulkStorageDeleteResult(
        val deletedFiles: Int,
        val deletedDbRows: Int,
        val missingAlready: Int,
        val failedFiles: Int
    )

    data class LegacyBookRecordGroup(
        val legacyBookId: String,
        val readingStatesCount: Int,
        val bookmarksCount: Int,
        val notesCount: Int,
        val vocabularyCount: Int,
        val drawingsCount: Int,
        val isConfirmed: Boolean,
        val confirmedEditionId: String?,
        val isArchivedInAccount: Boolean,
        val sampleNotes: List<String>,
        val candidateEditions: List<BookEditionEntity>,
        val linkedPrefsKeysCount: Int = 0,
        val lifetimePages: Set<Int> = emptySet(),
        val dailyPagesByDate: Map<String, Set<Int>> = emptyMap(),
        val isPrefsOnly: Boolean = false
    ) {
        val totalCount: Int
            get() = readingStatesCount + bookmarksCount + notesCount + vocabularyCount + drawingsCount
    }

    data class LegacyRecoverySnapshot(
        val confirmedCount: Int,
        val ambiguousGroups: List<LegacyBookRecordGroup>,
        val archivedGroups: List<LegacyBookRecordGroup>,
        val legacyPrefsKeysCount: Int,
        val unassignedPrefsKeysCount: Int = legacyPrefsKeysCount,
        val archivedPrefsKeysCount: Int = 0,
        val confirmedPrefsKeysCount: Int = 0
    ) {
        val totalUnassignedCount: Int
            get() = confirmedCount + ambiguousGroups.sumOf { it.totalCount } + unassignedPrefsKeysCount
    }

    data class LegacyClaimOutcome(
        val remainingCount: Int,
        val migratedPrefsCount: Int,
        val writeCommitted: Boolean = true,
        val deleteCommitted: Boolean = true,
        val failedPrefsCount: Int = 0
    ) {
        val isSuccess: Boolean get() = writeCommitted && deleteCommitted && failedPrefsCount == 0
    }

    private fun classifyLocalEditionFile(file: DownloadedEditionFileEntity): StorageItemStatus {
        val path = file.localPath.trim()
        if (path.isEmpty()) return StorageItemStatus.MISSING_FILE
        val diskFile = java.io.File(path)
        if (!diskFile.exists()) return StorageItemStatus.MISSING_FILE
        if (file.verificationStatus != "VERIFIED") return StorageItemStatus.CORRUPT
        if (diskFile.length() <= 1024L) return StorageItemStatus.CORRUPT
        if (file.sizeBytes > 0L && diskFile.length() != file.sizeBytes) return StorageItemStatus.CORRUPT
        return StorageItemStatus.OK
    }

    suspend fun getStorageManagerItems(
        userId: String,
        isFileUsable: ((DownloadedEditionFileEntity) -> Boolean)? = null
    ): List<StorageManagerItem> = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val activeEditions = db.libraryCatalogDao().getActiveEditionsSync()
        val activeFamilies = db.libraryCatalogDao().observeActiveFamilies().first().associateBy { it.bookFamilyId }
        val prefsByFamily = db.libraryCatalogDao().observeUserEditionPreferences(safeUserId).first().associateBy { it.bookFamilyId }
        val flagsByEdition = db.libraryCatalogDao().observeUserBookFlags(safeUserId).first().associateBy { it.editionId }
        val downloadedRows = db.libraryCatalogDao().observeDownloadedEditionFiles().first()
        val activeSnapshot = db.libraryCatalogDao().getActiveSnapshot()
        val snapshotMeta = com.magd.tanweer.data.model.CatalogV2MetadataStore.getForSnapshot(activeSnapshot?.snapshotId, appContext)
        val editionById = activeEditions.associateBy { it.editionId }
        val editionsByFamily = activeEditions.groupBy { it.bookFamilyId }

        downloadedRows.map { dl ->
            val ed = editionById[dl.editionId]
            val flag = flagsByEdition[dl.editionId]
            val itemStatus = when {
                isFileUsable != null && !isFileUsable(dl) -> {
                    val f = java.io.File(dl.localPath.trim())
                    if (dl.localPath.isBlank() || !f.exists()) StorageItemStatus.MISSING_FILE else StorageItemStatus.CORRUPT
                }
                else -> classifyLocalEditionFile(dl)
            }
            val filePresent = itemStatus == StorageItemStatus.OK
            val diskFile = java.io.File(dl.localPath.trim())
            val reportedSize = if (diskFile.exists() && diskFile.length() > 0L) diskFile.length() else dl.sizeBytes
            if (ed != null) {
                val famEditions = editionsByFamily[ed.bookFamilyId].orEmpty()
                val preferredId = prefsByFamily[ed.bookFamilyId]?.selectedEditionId
                    ?: famEditions.firstOrNull { it.isDefault }?.editionId
                    ?: ed.editionId
                val edMeta = snapshotMeta?.editionMetadataById?.get(ed.editionId)
                val projected = com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookItem(
                    edition = ed,
                    family = activeFamilies[ed.bookFamilyId],
                    availableEditionsCount = famEditions.size.coerceAtLeast(1),
                    userFlag = flag,
                    downloadedFile = dl,
                    availableEditionYears = famEditions.mapNotNull { it.publicationYear }.distinct().sortedDescending(),
                    curriculumName = edMeta?.curriculumName ?: snapshotMeta?.curriculumName ?: "المنهج اليمني",
                    ageRangeYears = edMeta?.ageRangeYears,
                    sourceNote = edMeta?.sourceNote,
                    partDetectionNote = edMeta?.partDetectionNote,
                    volumeKind = edMeta?.volumeKind,
                    containsParts = edMeta?.containsParts.orEmpty(),
                    anomalyTreatment = edMeta?.anomalyTreatment,
                    isSelectedFilePresent = filePresent,
                    anyFamilyEditionDownloaded = filePresent
                )
                StorageManagerItem(
                    editionId = dl.editionId,
                    bookFamilyId = ed.bookFamilyId,
                    title = ed.title,
                    subjectName = ed.subjectName,
                    editionLabel = ed.editionLabel.ifBlank { ed.publicationYear?.toString().orEmpty() },
                    publicationYear = ed.publicationYear,
                    sizeBytes = reportedSize,
                    localPath = dl.localPath,
                    isPinnedOffline = flag?.isPinnedOffline == true,
                    isAlternateEdition = preferredId != ed.editionId,
                    bookItem = projected,
                    status = itemStatus
                )
            } else {
                StorageManagerItem(
                    editionId = dl.editionId,
                    bookFamilyId = dl.editionId,
                    title = dl.editionId,
                    subjectName = "",
                    editionLabel = "",
                    publicationYear = null,
                    sizeBytes = reportedSize,
                    localPath = dl.localPath,
                    isPinnedOffline = flag?.isPinnedOffline == true,
                    isAlternateEdition = false,
                    bookItem = BookItem(
                        id = dl.editionId,
                        gradeId = 0,
                        subjectId = "general",
                        title = dl.editionId,
                        fileSizeMb = Math.round((reportedSize.toDouble() / (1024.0 * 1024.0)) * 10.0) / 10.0,
                        editionId = dl.editionId,
                        bookFamilyId = dl.editionId,
                        sizeBytes = reportedSize,
                        sha256 = dl.sha256,
                        pageCount = dl.pageCount,
                        isFavorite = flag?.isFavorite == true,
                        isPinnedOffline = flag?.isPinnedOffline == true,
                        isDownloadedOffline = filePresent,
                        anyFamilyEditionDownloaded = filePresent
                    ),
                    status = itemStatus
                )
            }
        }
    }

    suspend fun getTrackedDownloadedPaths(): Set<String> = withContext(Dispatchers.IO) {
        db.libraryCatalogDao().observeDownloadedEditionFiles().first()
            .map { it.localPath.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    suspend fun deleteDownloadedEditionAndFileDetailed(
        editionId: String,
        deleteDiskFile: (editionId: String, trackedPath: String?) -> com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteOutcome
    ): StorageDeleteResult = withContext(Dispatchers.IO) {
        val existingRow = db.libraryCatalogDao().getDownloadedEditionFile(editionId)
        val outcome = deleteDiskFile(editionId, existingRow?.localPath)
        val trackedStillExists = existingRow?.localPath?.trim()?.takeIf { it.isNotEmpty() }?.let {
            java.io.File(it).exists()
        } ?: false
        val canRemoveDb = (outcome.status == com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.DELETED ||
            outcome.status == com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.MISSING_ALREADY) &&
            !trackedStillExists
        if (canRemoveDb) {
            db.libraryCatalogDao().deleteDownloadedEditionFile(editionId)
        }
        val finalStatus = if (!canRemoveDb && outcome.status != com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED) {
            com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED
        } else {
            outcome.status
        }
        StorageDeleteResult(
            editionId = editionId,
            status = finalStatus,
            dbRowRemoved = canRemoveDb
        )
    }

    suspend fun deleteDownloadedEditionAndFile(
        editionId: String,
        deleteDiskFile: (String) -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val result = deleteDownloadedEditionAndFileDetailed(editionId) { id, trackedPath ->
            val fileExistsBefore = trackedPath?.trim()?.takeIf { it.isNotEmpty() }?.let { java.io.File(it).exists() } ?: false
            val ok = deleteDiskFile(id)
            val fileExistsAfter = trackedPath?.trim()?.takeIf { it.isNotEmpty() }?.let { java.io.File(it).exists() } ?: false
            val status = when {
                ok -> com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.DELETED
                !fileExistsBefore && !fileExistsAfter -> com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.MISSING_ALREADY
                else -> com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED
            }
            com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteOutcome(id, status)
        }
        result.status != com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED
    }

    suspend fun deleteAllDownloadedEditionsAndFilesDetailed(
        deleteDiskFile: (editionId: String, trackedPath: String?) -> com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteOutcome
    ): BulkStorageDeleteResult = withContext(Dispatchers.IO) {
        val allRows = db.libraryCatalogDao().observeDownloadedEditionFiles().first()
        var deletedFiles = 0
        var deletedDbRows = 0
        var missingAlready = 0
        var failedFiles = 0
        for (row in allRows) {
            val res = deleteDownloadedEditionAndFileDetailed(row.editionId, deleteDiskFile)
            when (res.status) {
                com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.DELETED -> deletedFiles++
                com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.MISSING_ALREADY -> missingAlready++
                com.magd.tanweer.data.pdf.PdfBookManager.FileDeleteStatus.FAILED -> failedFiles++
            }
            if (res.dbRowRemoved) deletedDbRows++
        }
        BulkStorageDeleteResult(
            deletedFiles = deletedFiles,
            deletedDbRows = deletedDbRows,
            missingAlready = missingAlready,
            failedFiles = failedFiles
        )
    }

    suspend fun deleteAllDownloadedEditionsAndFiles(
        deleteAllDiskFiles: () -> Int
    ): Int = withContext(Dispatchers.IO) {
        val allRows = db.libraryCatalogDao().observeDownloadedEditionFiles().first()
        val deletedDiskCount = deleteAllDiskFiles()
        var removedDb = 0
        allRows.forEach { row ->
            val path = row.localPath.trim()
            val stillExists = path.isNotEmpty() && java.io.File(path).exists()
            if (!stillExists) {
                db.libraryCatalogDao().deleteDownloadedEditionFile(row.editionId)
                removedDb++
            }
        }
        if (deletedDiskCount > 0) deletedDiskCount else removedDb
    }

    /**
     * Emits one display card (`BookItem`) per Book Family, respecting the user's
     * manual edition selection without ever auto-switching to a newer edition.
     * Falls back seamlessly to legacy `cached_books` when no v2 snapshot exists.
     */
    fun observeLibraryBookFamilies(userId: String): Flow<List<BookItem>> {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val catalogFlow = combine(
            db.libraryCatalogDao().observeActiveFamilies(),
            db.libraryCatalogDao().observeActiveEditions(),
            db.libraryCatalogDao().observeUserEditionPreferences(safeUserId),
            db.libraryCatalogDao().observeUserBookFlags(safeUserId),
            db.libraryCatalogDao().observeDownloadedEditionFiles()
        ) { families, editions, prefs, flags, downloads ->
            CatalogBundle(families, editions, prefs, flags, downloads)
        }
        return combine(
            catalogFlow,
            db.bookReadingDao().observeAllReadingStatesForUser(safeUserId),
            db.bookDao().getAllBooks()
        ) { bundle, readingStates, legacyBooks ->
            if (bundle.families.isEmpty() || bundle.editions.isEmpty()) {
                val readMap = readingStates.associateBy { it.bookId }
                val flagMap = bundle.flags.associateBy { it.editionId }
                val dlMap = bundle.downloads.associateBy { it.editionId }
                return@combine legacyBooks.map { b ->
                    val dl = dlMap[b.id]
                    val flag = flagMap[b.id]
                    val state = readMap[b.id]
                    val filePresent = isLocalEditionFilePresent(dl)
                    val progress = if (dl != null && dl.pageCount > 0 && state != null) {
                        (((state.lastPage + 1).toFloat() / dl.pageCount.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    } else 0
                    BookItem(
                        id = b.id,
                        gradeId = b.gradeId,
                        subjectId = b.subjectId,
                        title = b.title,
                        edition = b.edition,
                        fileSizeMb = b.fileSizeMb,
                        fileUrl = b.fileUrl,
                        thumbnailUrl = b.thumbnailUrl,
                        subjectName = b.subjectName,
                        subjectIcon = b.subjectIcon,
                        bookFamilyId = b.id,
                        editionId = b.id,
                        editionLabel = b.edition.orEmpty(),
                        readingProgressPercent = progress,
                        isFavorite = flag?.isFavorite == true,
                        isPinnedOffline = flag?.isPinnedOffline == true,
                        isDownloadedOffline = filePresent,
                        anyFamilyEditionDownloaded = filePresent,
                        lastOpenedAt = flag?.lastOpenedAt ?: state?.lastReadAt ?: 0L
                    )
                }
            }

            val familyMap = bundle.families.associateBy { it.bookFamilyId }
            val editionsByFamily = bundle.editions.groupBy { it.bookFamilyId }
            val prefByFamily = bundle.prefs.associateBy { it.bookFamilyId }
            val flagByEdition = bundle.flags.associateBy { it.editionId }
            val dlByEdition = bundle.downloads.associateBy { it.editionId }
            val stateByBookId = readingStates.associateBy { it.bookId }
            val snapshotId = bundle.families.firstOrNull()?.snapshotId
            val snapshotMeta = com.magd.tanweer.data.model.CatalogV2MetadataStore.getForSnapshot(snapshotId, appContext)

            editionsByFamily.mapNotNull { (familyId, familyEditions) ->
                val prefEditionId = prefByFamily[familyId]?.selectedEditionId
                val selected = familyEditions.firstOrNull { it.editionId == prefEditionId }
                    ?: familyEditions.firstOrNull { it.isDefault }
                    ?: familyEditions.maxByOrNull { it.publicationYear ?: 0 }
                    ?: return@mapNotNull null
                val maxYear = familyEditions.mapNotNull { it.publicationYear }.maxOrNull()
                val hasNewer = selected.publicationYear != null && maxYear != null && maxYear > selected.publicationYear
                val dl = dlByEdition[selected.editionId]
                val selectedPresent = isLocalEditionFilePresent(dl)
                val flag = flagByEdition[selected.editionId]
                val rs = stateByBookId[selected.editionId]
                val totalPages = if (selected.pageCount > 0) selected.pageCount else (dl?.pageCount ?: 0)
                val progress = if (totalPages > 0 && rs != null) {
                    (((rs.lastPage + 1).toFloat() / totalPages.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else 0
                val alternateDownloaded = familyEditions.firstOrNull { candidate ->
                    candidate.editionId != selected.editionId && isLocalEditionFilePresent(dlByEdition[candidate.editionId])
                }
                val anyFamilyDownloaded = selectedPresent || alternateDownloaded != null
                val editionYears = familyEditions.mapNotNull { it.publicationYear }.distinct().sortedDescending()
                val edMeta = snapshotMeta?.editionMetadataById?.get(selected.editionId)
                com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookItem(
                    edition = selected,
                    family = familyMap[familyId],
                    availableEditionsCount = familyEditions.size,
                    hasNewerEdition = hasNewer,
                    readingProgressPercent = progress,
                    userFlag = flag,
                    downloadedFile = dl,
                    alternateDownloadedEditionId = alternateDownloaded?.editionId,
                    alternateDownloadedEditionLabel = alternateDownloaded?.editionLabel,
                    availableEditionYears = editionYears,
                    curriculumName = edMeta?.curriculumName ?: snapshotMeta?.curriculumName ?: "المنهج اليمني",
                    ageRangeYears = edMeta?.ageRangeYears,
                    sourceNote = edMeta?.sourceNote,
                    partDetectionNote = edMeta?.partDetectionNote,
                    volumeKind = edMeta?.volumeKind,
                    containsParts = edMeta?.containsParts.orEmpty(),
                    anomalyTreatment = edMeta?.anomalyTreatment,
                    isSelectedFilePresent = selectedPresent,
                    anyFamilyEditionDownloaded = anyFamilyDownloaded
                ).copy(
                    lastOpenedAt = maxOf(flag?.lastOpenedAt ?: 0L, rs?.lastReadAt ?: 0L)
                )
            }
        }
    }

    private data class CatalogBundle(
        val families: List<BookFamilyEntity>,
        val editions: List<BookEditionEntity>,
        val prefs: List<UserBookEditionPreferenceEntity>,
        val flags: List<UserBookFlagEntity>,
        val downloads: List<DownloadedEditionFileEntity>
    )

    suspend fun countLegacyUnassignedReadingRecords(
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE),
        userId: String? = null
    ): Int = withContext(Dispatchers.IO) {
        val dbCount = db.bookReadingDao().countLegacyUnassignedAllRecords()
        val prefsCount = if (readingPrefs != null) {
            val mappings = db.libraryCatalogDao().getAllLegacyMappings()
            val confirmedIds = mappings.filter { it.mappingStatus == "CONFIRMED" }.map { it.legacyBookId }.toSet()
            val ambiguousIds = mappings.filter { it.mappingStatus == "AMBIGUOUS" }.map { it.legacyBookId }.toSet()
            val archivedPrefsForUser = if (!userId.isNullOrBlank() && userId != LEGACY_UNASSIGNED_USER_ID) {
                com.magd.tanweer.util.ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(readingPrefs, userId)
            } else {
                emptySet()
            }
            com.magd.tanweer.util.ReadingPageActivityPolicy.findLegacyUnassignedPrefsKeys(
                prefs = readingPrefs,
                confirmedLegacyIds = confirmedIds,
                ambiguousLegacyIds = ambiguousIds
            ).count { entry ->
                entry.legacyBookId in confirmedIds || entry.legacyBookId !in archivedPrefsForUser
            }
        } else 0
        dbCount + prefsCount
    }

    suspend fun loadLegacyRecoverySnapshot(
        userId: String,
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE)
    ): LegacyRecoverySnapshot = withContext(Dispatchers.IO) {
        val dao = db.bookReadingDao()
        val activeEditions = db.libraryCatalogDao().getActiveEditionsSync()
        val activeEditionIds = activeEditions.map { it.editionId }.toSet()
        val confirmedMap = db.libraryCatalogDao().getAllLegacyMappings()
            .filter { it.mappingStatus == "CONFIRMED" }
            .mapNotNull { m -> m.confirmedEditionId?.takeIf { it.isNotBlank() }?.let { m.legacyBookId to it } }
            .toMap()

        val legacyStates = dao.getLegacyReadingStates()
        val legacyBms = dao.getLegacyBookmarks()
        val legacyNotes = dao.getLegacyNotes()
        val legacyVocabs = dao.getLegacyVocabulary()
        val legacyDrawings = dao.getLegacyDrawings()
        val unassignedIds = (legacyStates.map { it.bookId } +
            legacyBms.map { it.bookId } +
            legacyNotes.map { it.bookId } +
            legacyVocabs.map { it.bookId } +
            legacyDrawings.map { it.bookId }).toSet()

        val allMappings = db.libraryCatalogDao().getAllLegacyMappings()
        val confirmedIdsSet = allMappings.filter { it.mappingStatus == "CONFIRMED" }.map { it.legacyBookId }.toSet()
        val ambiguousIdsSet = allMappings.filter { it.mappingStatus == "AMBIGUOUS" }.map { it.legacyBookId }.toSet()
        val prefsStatsByLegacyId = if (readingPrefs != null) {
            com.magd.tanweer.util.ReadingPageActivityPolicy.readLegacyUnassignedPrefsStats(
                prefs = readingPrefs,
                confirmedLegacyIds = confirmedIdsSet,
                ambiguousLegacyIds = ambiguousIdsSet
            )
        } else emptyMap()
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val archivedPrefsIdsForUser = if (readingPrefs != null && safeUserId != LEGACY_UNASSIGNED_USER_ID) {
            com.magd.tanweer.util.ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(
                prefs = readingPrefs,
                userId = safeUserId
            )
        } else emptySet()

        val hashIdPattern = Regex("^book-[0-9a-f]{12,}$", RegexOption.IGNORE_CASE)
        val structuredIdPattern = Regex("^book_(\\d+)_([a-z0-9_]+?)(?:_(scientific|literary|general|sci|lit))?(?:_(\\d+))?$", RegexOption.IGNORE_CASE)

        fun normalizeParsedTrack(rawTrack: String?): String? = when (rawTrack?.lowercase()) {
            "scientific", "sci" -> "SCIENTIFIC"
            "literary", "lit" -> "LITERARY"
            "general" -> "GENERAL"
            else -> null
        }

        fun findCandidates(legacyBookId: String): List<BookEditionEntity> {
            val clean = legacyBookId.trim()
            // Never suggest random books for opaque hash IDs (e.g. excluded_source_records `book-<hash>`).
            if (clean.isEmpty() || hashIdPattern.matches(clean)) return emptyList()
            val match = structuredIdPattern.matchEntire(clean) ?: return emptyList()
            val grade = match.groupValues[1].toIntOrNull() ?: return emptyList()
            val rawSubj = match.groupValues[2].lowercase()
            val normSubj = com.magd.tanweer.util.SubjectNormalizer.normalizeKey(rawSubj)
            val track = normalizeParsedTrack(match.groupValues[3].takeIf { it.isNotBlank() })
            val part = match.groupValues[4].toIntOrNull()

            val exact = activeEditions.filter { ed ->
                val subjectMatch = ed.subjectId == normSubj ||
                    com.magd.tanweer.util.SubjectNormalizer.legacyTokenAliasesForSubject(ed.subjectId).contains(rawSubj)
                val partMatch = if (part != null) ed.partNumber == part else true
                val trackMatch = if (track != null) {
                    com.magd.tanweer.util.SubjectNormalizer.normalizeTrack(ed.track) == track
                } else true
                ed.gradeId == grade && subjectMatch && partMatch && trackMatch
            }
            if (exact.isEmpty()) return emptyList()

            // Deduplicate strictly by bookFamilyId (one best representative per family).
            return exact.groupBy { it.bookFamilyId }.values.mapNotNull { familyGroup ->
                familyGroup.firstOrNull { it.isDefault }
                    ?: familyGroup.maxWithOrNull(compareBy<BookEditionEntity> { it.publicationYear ?: 0 }.thenBy { it.editionId })
            }.sortedWith(
                compareBy<BookEditionEntity> { it.partNumber ?: Int.MAX_VALUE }
                    .thenBy { com.magd.tanweer.util.SubjectNormalizer.normalizeTrack(it.track) }
                    .thenBy { it.title }
            )
        }

        var confirmedCount = 0
        val ambiguousGroups = mutableListOf<LegacyBookRecordGroup>()
        for (bookId in unassignedIds.sorted()) {
            val rsCount = legacyStates.count { it.bookId == bookId }
            val bmCount = legacyBms.count { it.bookId == bookId }
            val ntList = legacyNotes.filter { it.bookId == bookId }
            val vcCount = legacyVocabs.count { it.bookId == bookId }
            val drCount = legacyDrawings.count { it.bookId == bookId }
            val confirmedTarget = confirmedMap[bookId] ?: bookId.takeIf { it in activeEditionIds }
            if (confirmedTarget != null) {
                confirmedCount += rsCount + bmCount + ntList.size + vcCount + drCount
            } else {
                val prefsStats = prefsStatsByLegacyId[bookId]
                ambiguousGroups.add(
                    LegacyBookRecordGroup(
                        legacyBookId = bookId,
                        readingStatesCount = rsCount,
                        bookmarksCount = bmCount,
                        notesCount = ntList.size,
                        vocabularyCount = vcCount,
                        drawingsCount = drCount,
                        isConfirmed = false,
                        confirmedEditionId = null,
                        isArchivedInAccount = false,
                        sampleNotes = ntList.map { it.noteText }.take(2),
                        candidateEditions = findCandidates(bookId),
                        linkedPrefsKeysCount = prefsStats?.keysCount ?: 0,
                        lifetimePages = prefsStats?.lifetimePages.orEmpty(),
                        dailyPagesByDate = prefsStats?.dailyPagesByDate.orEmpty(),
                        isPrefsOnly = false
                    )
                )
            }
        }

        // Archived records: owned by target user but still referencing a legacy ID not in active catalog.
        val archivedGroups = mutableListOf<LegacyBookRecordGroup>()
        val archivedRoomIds = mutableSetOf<String>()
        if (safeUserId != LEGACY_UNASSIGNED_USER_ID) {
            val uStates = dao.getAllReadingStatesForUserSync(safeUserId).filter { it.bookId !in activeEditionIds }
            val uBms = dao.getAllBookmarksForUserSync(safeUserId).filter { it.bookId !in activeEditionIds }
            val uNotes = dao.getAllNotesForUserSync(safeUserId).filter { it.bookId !in activeEditionIds }
            val uVocabs = dao.getAllVocabularyForUserSync(safeUserId).filter { it.bookId !in activeEditionIds }
            val uDrawings = dao.getAllDrawingsForUserSync(safeUserId).filter { it.bookId !in activeEditionIds }
            archivedRoomIds.addAll(
                uStates.map { it.bookId } +
                    uBms.map { it.bookId } +
                    uNotes.map { it.bookId } +
                    uVocabs.map { it.bookId } +
                    uDrawings.map { it.bookId }
            )
            for (bookId in archivedRoomIds.sorted()) {
                val ntList = uNotes.filter { it.bookId == bookId }
                val prefsStats = prefsStatsByLegacyId[bookId]
                archivedGroups.add(
                    LegacyBookRecordGroup(
                        legacyBookId = bookId,
                        readingStatesCount = uStates.count { it.bookId == bookId },
                        bookmarksCount = uBms.count { it.bookId == bookId },
                        notesCount = ntList.size,
                        vocabularyCount = uVocabs.count { it.bookId == bookId },
                        drawingsCount = uDrawings.count { it.bookId == bookId },
                        isConfirmed = false,
                        confirmedEditionId = null,
                        isArchivedInAccount = true,
                        sampleNotes = ntList.map { it.noteText }.take(2),
                        candidateEditions = findCandidates(bookId),
                        linkedPrefsKeysCount = prefsStats?.keysCount ?: 0,
                        lifetimePages = prefsStats?.lifetimePages.orEmpty(),
                        dailyPagesByDate = prefsStats?.dailyPagesByDate.orEmpty(),
                        isPrefsOnly = false
                    )
                )
            }
        }

        // Prefs-only legacy IDs (no Room rows) must still be discoverable, assignable, and archivable per account.
        val prefsOnlyIds = prefsStatsByLegacyId.keys - unassignedIds - archivedRoomIds
        for (bookId in prefsOnlyIds.sorted()) {
            val stats = prefsStatsByLegacyId[bookId] ?: continue
            val confirmedTarget = confirmedMap[bookId] ?: bookId.takeIf { it in activeEditionIds }
            if (confirmedTarget != null) {
                continue
            }
            val group = LegacyBookRecordGroup(
                legacyBookId = bookId,
                readingStatesCount = 0,
                bookmarksCount = 0,
                notesCount = 0,
                vocabularyCount = 0,
                drawingsCount = 0,
                isConfirmed = false,
                confirmedEditionId = null,
                isArchivedInAccount = bookId in archivedPrefsIdsForUser,
                sampleNotes = emptyList(),
                candidateEditions = findCandidates(bookId),
                linkedPrefsKeysCount = stats.keysCount,
                lifetimePages = stats.lifetimePages,
                dailyPagesByDate = stats.dailyPagesByDate,
                isPrefsOnly = true
            )
            if (group.isArchivedInAccount) {
                archivedGroups.add(group)
            } else {
                ambiguousGroups.add(group)
            }
        }

        var unassignedPrefsKeysCount = 0
        var archivedPrefsKeysCount = 0
        var confirmedPrefsKeysCount = 0
        for ((bookId, stats) in prefsStatsByLegacyId) {
            val confirmedTarget = confirmedMap[bookId] ?: bookId.takeIf { it in activeEditionIds }
            val isArchivedForUser = bookId in archivedRoomIds || (confirmedTarget == null && bookId in archivedPrefsIdsForUser)
            when {
                isArchivedForUser -> archivedPrefsKeysCount += stats.keysCount
                confirmedTarget != null -> {
                    unassignedPrefsKeysCount += stats.keysCount
                    confirmedPrefsKeysCount += stats.keysCount
                }
                else -> unassignedPrefsKeysCount += stats.keysCount
            }
        }

        LegacyRecoverySnapshot(
            confirmedCount = confirmedCount,
            ambiguousGroups = ambiguousGroups.sortedBy { it.legacyBookId },
            archivedGroups = archivedGroups.sortedBy { it.legacyBookId },
            legacyPrefsKeysCount = unassignedPrefsKeysCount,
            unassignedPrefsKeysCount = unassignedPrefsKeysCount,
            archivedPrefsKeysCount = archivedPrefsKeysCount,
            confirmedPrefsKeysCount = confirmedPrefsKeysCount
        )
    }

    suspend fun claimLegacyReadingRecordsDetailed(
        userId: String,
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE)
    ): LegacyClaimOutcome = withContext(Dispatchers.IO) {
        if (userId.isBlank() || userId == LEGACY_UNASSIGNED_USER_ID) {
            return@withContext LegacyClaimOutcome(remainingCount = 0, migratedPrefsCount = 0)
        }
        val remainingDb = db.bookReadingDao().claimAllLegacyRecordsForUser(userId)
        val prefsResult = if (readingPrefs != null) {
            val confirmedMap = db.libraryCatalogDao().getAllLegacyMappings()
                .filter { it.mappingStatus == "CONFIRMED" }
                .mapNotNull { m -> m.confirmedEditionId?.takeIf { it.isNotBlank() }?.let { m.legacyBookId to it } }
                .toMap()
            val archivedPrefsIds = com.magd.tanweer.util.ReadingPageActivityPolicy
                .getArchivedLegacyPrefsIdsForUser(readingPrefs, userId)
            val excludedUnconfirmed = archivedPrefsIds - confirmedMap.keys
            com.magd.tanweer.util.ReadingPageActivityPolicy.migrateLegacyPrefsForUser(
                prefs = readingPrefs,
                targetUserId = userId,
                confirmedLegacyToEdition = confirmedMap,
                excludedLegacyIds = excludedUnconfirmed
            )
        } else {
            com.magd.tanweer.util.ReadingPageActivityPolicy.LegacyPrefsMigrationResult(0, 0)
        }
        LegacyClaimOutcome(
            remainingCount = remainingDb + prefsResult.preservedUnmappedCount,
            migratedPrefsCount = prefsResult.migratedCount,
            writeCommitted = prefsResult.writeCommitted,
            deleteCommitted = prefsResult.deleteCommitted,
            failedPrefsCount = prefsResult.failedCount
        )
    }

    suspend fun claimLegacyReadingRecordsForUser(
        userId: String,
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE)
    ): Int = claimLegacyReadingRecordsDetailed(userId, readingPrefs).remainingCount

    suspend fun resolveLegacyBookToEdition(
        userId: String,
        legacyBookId: String,
        chosenEditionId: String,
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE)
    ): Boolean = withContext(Dispatchers.IO) {
        if (userId.isBlank() || userId == LEGACY_UNASSIGNED_USER_ID) return@withContext false
        if (readingPrefs != null) {
            val hasPrefsKeys = com.magd.tanweer.util.ReadingPageActivityPolicy.findLegacyUnassignedPrefsKeys(
                prefs = readingPrefs,
                confirmedLegacyIds = setOf(legacyBookId),
                ambiguousLegacyIds = setOf(legacyBookId)
            ).any { it.legacyBookId == legacyBookId }
            if (hasPrefsKeys) {
                val result = com.magd.tanweer.util.ReadingPageActivityPolicy.migrateLegacyPrefsForUser(
                    prefs = readingPrefs,
                    targetUserId = userId,
                    confirmedLegacyToEdition = mapOf(legacyBookId to chosenEditionId)
                )
                if (!result.isSuccess) {
                    // Keep Room rows, archive flag, and raw prefs keys untouched so recovery remains visible.
                    return@withContext false
                }
                val unarchived = com.magd.tanweer.util.ReadingPageActivityPolicy.unarchiveLegacyPrefsIdForUser(
                    prefs = readingPrefs,
                    userId = userId,
                    legacyBookId = legacyBookId
                )
                if (!unarchived) {
                    return@withContext false
                }
            } else {
                val unarchived = com.magd.tanweer.util.ReadingPageActivityPolicy.unarchiveLegacyPrefsIdForUser(
                    prefs = readingPrefs,
                    userId = userId,
                    legacyBookId = legacyBookId
                )
                if (!unarchived) {
                    return@withContext false
                }
            }
        }
        db.bookReadingDao().resolveLegacyBookToEdition(legacyBookId, userId, chosenEditionId)
        true
    }

    suspend fun keepLegacyBookInArchive(
        userId: String,
        legacyBookId: String,
        readingPrefs: android.content.SharedPreferences? = appContext?.getSharedPreferences("tanweer_book_reading_stats", android.content.Context.MODE_PRIVATE)
    ): Boolean = withContext(Dispatchers.IO) {
        if (userId.isBlank() || userId == LEGACY_UNASSIGNED_USER_ID) return@withContext false
        if (readingPrefs != null) {
            val hasPrefsKeys = com.magd.tanweer.util.ReadingPageActivityPolicy.findLegacyUnassignedPrefsKeys(
                prefs = readingPrefs,
                ambiguousLegacyIds = setOf(legacyBookId)
            ).any { it.legacyBookId == legacyBookId }
            if (hasPrefsKeys) {
                val archived = com.magd.tanweer.util.ReadingPageActivityPolicy.archiveLegacyPrefsForUser(
                    prefs = readingPrefs,
                    userId = userId,
                    legacyBookId = legacyBookId
                )
                if (!archived) {
                    return@withContext false
                }
            }
        }
        db.bookReadingDao().keepLegacyBookAccessibleInArchive(legacyBookId, userId)
        true
    }

    suspend fun searchBookExtractedPages(editionId: String, query: String): List<BookExtractedPageEntity> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.length < 2) emptyList() else db.bookReadingDao().searchExtractedPages(editionId, q)
        }

    suspend fun countExtractedPagesForEdition(editionId: String): Int = withContext(Dispatchers.IO) {
        db.bookReadingDao().countExtractedPages(editionId)
    }

    // =========================================================================
    // REACTIVE LOCAL DATABASE QUERIES (ROOM -> COMPOSE UI)
    // =========================================================================

    fun getGroups(): Flow<List<GroupItem>> {
        return db.groupDao().getGroups().map { list -> list.map { it.toGroupItem() } }
    }

    fun getMyGroups(): Flow<List<GroupItem>> {
        return db.groupDao().getMyGroups().map { list -> list.map { it.toGroupItem() } }
    }

    fun getDiscoverGroups(): Flow<List<GroupItem>> {
        return db.groupDao().getDiscoverGroups().map { list -> list.map { it.toGroupItem() } }
    }

    suspend fun joinGroup(groupId: String, reason: String? = null): Result<GenericResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.joinGroupRequest(groupId, com.magd.tanweer.data.model.JoinGroupBody(reason = reason))
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                Result.success(body)
            } else {
                val errorMsg = body?.error?.message ?: body?.message
                    ?: if (res.isSuccessful) {
                        AppLocaleManager.str(R.string.repo_join_unconfirmed, "الخادم لم يؤكد طلب الانضمام (success=false)")
                    } else {
                        AppLocaleManager.str(R.string.repo_join_failed, "تعذر إتمام طلب الانضمام (HTTP %1\$d)", res.code())
                    }
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // BOOK READING PERSISTENCE & ANNOTATIONS (ROOM LOCAL STORAGE)
    // =========================================================================

    fun getBookReadingState(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): Flow<BookReadingStateEntity?> {
        return db.bookReadingDao().getReadingStateForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun getBookReadingStateSync(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): BookReadingStateEntity? = withContext(Dispatchers.IO) {
        db.bookReadingDao().getReadingStateSyncForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun saveBookReadingState(
        bookId: String,
        lastPage: Int,
        zoom: Float = 1.0f,
        theme: String = "LIGHT",
        totalStudySeconds: Long = 0L,
        uniquePagesCount: Int = 1,
        userId: String = LEGACY_UNASSIGNED_USER_ID,
        editionId: String = bookId
    ) = withContext(Dispatchers.IO) {
        db.bookReadingDao().saveReadingState(
            BookReadingStateEntity(
                bookId = bookId,
                lastPage = lastPage,
                zoom = zoom,
                theme = theme,
                totalStudySeconds = totalStudySeconds,
                uniquePagesCount = uniquePagesCount,
                lastReadAt = System.currentTimeMillis(),
                userId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID },
                editionId = editionId
            )
        )
    }

    fun getBookBookmarks(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): Flow<List<BookBookmarkEntity>> {
        return db.bookReadingDao().getBookmarksForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun addBookmark(
        bookId: String,
        pageIndex: Int,
        title: String,
        userId: String = LEGACY_UNASSIGNED_USER_ID,
        editionId: String = bookId
    ) = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val entity = BookBookmarkEntity(
            id = "bm_${safeUserId}_${bookId}_${pageIndex}_${System.currentTimeMillis()}",
            bookId = bookId,
            pageIndex = pageIndex,
            title = title,
            userId = safeUserId,
            editionId = editionId
        )
        db.bookReadingDao().insertBookmark(entity)
    }

    suspend fun deleteBookmark(id: String) = withContext(Dispatchers.IO) {
        db.bookReadingDao().deleteBookmark(id)
    }

    fun getBookNotes(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): Flow<List<BookNoteEntity>> {
        return db.bookReadingDao().getNotesForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun addNote(
        bookId: String,
        pageIndex: Int,
        noteText: String,
        noteId: String,
        userId: String = LEGACY_UNASSIGNED_USER_ID,
        editionId: String = bookId
    ): BookNoteEntity = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val normalizedText = noteText.trim()
        val stableNoteId = noteId.trim()
        require(normalizedText.isNotEmpty()) { "Note text must not be blank" }
        require(stableNoteId.isNotEmpty()) { "Note ID must not be blank" }

        val normalizedPageIndex = pageIndex.coerceAtLeast(0)
        val notesDao = db.bookReadingDao()
        val existing = notesDao.getNoteById(stableNoteId)
        if (existing != null) {
            BookNoteFlowConfirmation.requireMatchingRequest(
                existing = existing,
                bookId = bookId,
                pageIndex = normalizedPageIndex,
                noteText = normalizedText
            )
        } else {
            val entity = BookNoteEntity(
                id = stableNoteId,
                bookId = bookId,
                pageIndex = normalizedPageIndex,
                noteText = normalizedText,
                userId = safeUserId,
                editionId = editionId
            )
            try {
                notesDao.insertNote(entity)
            } catch (conflict: android.database.sqlite.SQLiteConstraintException) {
                // A concurrent retry may have inserted this ID after our initial lookup.
                val concurrentInsert = notesDao.getNoteById(stableNoteId) ?: throw conflict
                BookNoteFlowConfirmation.requireMatchingRequest(
                    existing = concurrentInsert,
                    bookId = bookId,
                    pageIndex = normalizedPageIndex,
                    noteText = normalizedText
                )
            }
        }

        BookNoteFlowConfirmation.awaitPersistedNote(
            notes = notesDao.getNotesForUser(bookId, safeUserId),
            expectedNoteId = stableNoteId
        )
    }

    suspend fun deleteNote(id: String) = withContext(Dispatchers.IO) {
        db.bookReadingDao().deleteNote(id)
    }

    fun getBookVocabulary(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): Flow<List<BookVocabularyEntity>> {
        return db.bookReadingDao().getVocabularyForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun addVocabulary(
        bookId: String,
        word: String,
        meaning: String,
        pageIndex: Int,
        userId: String = LEGACY_UNASSIGNED_USER_ID,
        editionId: String = bookId
    ) = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        val entity = BookVocabularyEntity(
            id = "vocab_${safeUserId}_${bookId}_${System.currentTimeMillis()}",
            bookId = bookId,
            word = word,
            meaning = meaning,
            pageIndex = pageIndex,
            userId = safeUserId,
            editionId = editionId
        )
        db.bookReadingDao().insertVocabulary(entity)
    }

    suspend fun deleteVocabulary(id: String) = withContext(Dispatchers.IO) {
        db.bookReadingDao().deleteVocabulary(id)
    }

    fun getBookDrawings(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): Flow<List<BookDrawingEntity>> {
        return db.bookReadingDao().getDrawingsForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun getBookDrawingsSync(bookId: String, userId: String = LEGACY_UNASSIGNED_USER_ID): List<BookDrawingEntity> = withContext(Dispatchers.IO) {
        db.bookReadingDao().getDrawingsSyncForUser(bookId, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun saveBookDrawing(
        bookId: String,
        pageIndex: Int,
        strokesJson: String,
        userId: String = LEGACY_UNASSIGNED_USER_ID,
        editionId: String = bookId
    ) = withContext(Dispatchers.IO) {
        val safeUserId = userId.ifBlank { LEGACY_UNASSIGNED_USER_ID }
        db.bookReadingDao().saveDrawing(
            BookDrawingEntity(
                id = "${safeUserId}_${bookId}_${pageIndex}",
                bookId = bookId,
                pageIndex = pageIndex,
                strokesJson = strokesJson,
                userId = safeUserId,
                editionId = editionId
            )
        )
    }

    suspend fun clearBookDrawing(
        bookId: String,
        pageIndex: Int,
        userId: String = LEGACY_UNASSIGNED_USER_ID
    ) = withContext(Dispatchers.IO) {
        db.bookReadingDao().clearDrawingForPageForUser(bookId, pageIndex, userId.ifBlank { LEGACY_UNASSIGNED_USER_ID })
    }

    suspend fun getOrExtractPageText(
        context: android.content.Context,
        bookId: String,
        pageIndex: Int,
        pdfFile: java.io.File,
        editionId: String = bookId
    ): String = withContext(Dispatchers.IO) {
        val cached = db.bookReadingDao().getExtractedPage(bookId, pageIndex)
        if (cached != null && cached.extractedText.isNotBlank()) {
            return@withContext cached.extractedText
        }
        val extracted = com.magd.tanweer.util.PdfTextExtractor.extractPageText(context, pdfFile, pageIndex)
        if (extracted.isNotBlank()) {
            db.bookReadingDao().insertExtractedPage(
                BookExtractedPageEntity(
                    id = "${bookId}_${pageIndex}",
                    bookId = bookId,
                    pageIndex = pageIndex,
                    extractedText = extracted,
                    extractionType = "PDFBOX",
                    editionId = editionId
                )
            )
        }
        extracted
    }

    fun getScheduleSlots(groupId: String, dayOfWeek: Int): Flow<List<ScheduleSlot>> {
        return db.scheduleDao().getSlotsForDay(groupId, dayOfWeek).map { list ->
            list.map {
                ScheduleSlot(
                    id = it.id,
                    dayOfWeek = it.dayOfWeek,
                    slotOrder = it.slotOrder,
                    subjectId = it.subjectId,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon,
                    colorHex = it.colorHex,
                    startTime = it.startTime,
                    endTime = it.endTime
                )
            }
        }
    }

    fun getAllScheduleSlots(groupId: String): Flow<List<ScheduleSlot>> {
        return db.scheduleDao().getSlots(groupId).map { list ->
            list.map {
                ScheduleSlot(
                    id = it.id,
                    dayOfWeek = it.dayOfWeek,
                    slotOrder = it.slotOrder,
                    subjectId = it.subjectId,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon,
                    colorHex = it.colorHex,
                    startTime = it.startTime,
                    endTime = it.endTime,
                    syncStatus = it.syncStatus
                )
            }
        }
    }

    suspend fun addScheduleSlot(
        groupId: String,
        dayOfWeek: Int,
        slotOrder: Int,
        subjectId: String,
        subjectName: String,
        subjectIcon: String,
        colorHex: String?,
        startTime: String?,
        endTime: String?
    ): Result<ScheduleMutationResult> = withContext(Dispatchers.IO) {
        val slotId = "slot_${groupId}_${dayOfWeek}_${slotOrder}"
        val entity = ScheduleSlotEntity(
            id = slotId,
            groupId = groupId,
            dayOfWeek = dayOfWeek,
            slotOrder = slotOrder,
            subjectId = subjectId,
            subjectName = subjectName,
            subjectIcon = subjectIcon,
            colorHex = colorHex,
            startTime = startTime,
            endTime = endTime,
            syncStatus = "PENDING"
        )

        try {
            val res = api.createScheduleSlot(
                groupId = groupId,
                req = CreateScheduleSlotRequest(
                    dayOfWeek = dayOfWeek,
                    slotOrder = slotOrder,
                    subjectId = subjectId,
                    subjectName = subjectName,
                    subjectIcon = subjectIcon,
                    colorHex = colorHex,
                    startTime = startTime,
                    endTime = endTime
                )
            )
            if (res.isSuccessful && res.body()?.success == true) {
                db.scheduleDao().insertSlots(listOf(entity.copy(syncStatus = "SYNCED")))
                Result.success(ScheduleMutationResult.SavedDirectly())
            } else if (res.code() == 403) {
                val propRes = api.proposeScheduleChange(
                    ScheduleProposalRequest(
                        groupId = groupId,
                        dayOfWeek = dayOfWeek,
                        slotOrder = slotOrder,
                        oldSubjectId = null,
                        newSubjectId = subjectId,
                        reason = AppLocaleManager.str(R.string.repo_schedule_proposal_reason, "اقتراح تعديل الجدول الدراسي")
                    )
                )
                if (propRes.isSuccessful && propRes.body()?.success == true) {
                    Result.success(ScheduleMutationResult.SubmittedAsProposal())
                } else {
                    Result.failure(
                        Exception(
                            AppLocaleManager.str(
                                R.string.repo_schedule_proposal_denied,
                                "لا تملك صلاحية تعديل الجدول مباشرة، وتعذر إرسال الاقتراح: %1\$s",
                                propRes.message()
                            )
                        )
                    )
                }
            } else {
                db.scheduleDao().insertSlots(listOf(entity.copy(syncStatus = "FAILED")))
                Result.failure(
                    Exception(
                        res.message().ifBlank {
                            AppLocaleManager.str(R.string.repo_slot_save_err, "تعذر حفظ الحصة في السيرفر (كود %1\$d)", res.code())
                        }
                    )
                )
            }
        } catch (e: Exception) {
            // Offline fallback: save locally as PENDING and enqueue in Outbox with full metadata
            db.scheduleDao().insertSlots(listOf(entity.copy(syncStatus = "PENDING")))
            val slotJson = try {
                org.json.JSONObject().apply {
                    put("groupId", groupId)
                    put("dayOfWeek", dayOfWeek)
                    put("slotOrder", slotOrder)
                    put("subjectId", subjectId)
                    put("subjectName", entity.subjectName)
                    put("subjectIcon", entity.subjectIcon)
                    put("colorHex", entity.colorHex)
                    put("startTime", startTime)
                    put("endTime", endTime)
                }.toString()
            } catch (_: Exception) {
                "{\"groupId\":\"$groupId\",\"dayOfWeek\":$dayOfWeek,\"slotOrder\":$slotOrder}"
            }
            val outboxItem = OutboxEntity(
                id = "ob_sch_${slotId}_${java.util.UUID.randomUUID()}",
                entityType = "SCHEDULE_SLOT_UPDATE",
                entityId = slotId,
                operation = "CREATE",
                payloadJson = slotJson
            )
            db.outboxDao().insertOutbox(outboxItem)
            Result.success(ScheduleMutationResult.QueuedOffline())
        }
    }

    suspend fun deleteScheduleSlot(groupId: String, dayOfWeek: Int, slotOrder: Int): Result<ScheduleSlotDeleteResult> = withContext(Dispatchers.IO) {
        try {
            val res = api.deleteScheduleSlot(groupId, dayOfWeek, slotOrder)
            if (res.isSuccessful && res.body()?.success == true) {
                db.scheduleDao().deleteSlot(groupId, dayOfWeek, slotOrder)
                Result.success(ScheduleSlotDeleteResult.Synced())
            } else {
                Result.failure(
                    Exception(
                        res.message().ifBlank {
                            AppLocaleManager.str(R.string.repo_slot_clear_err, "تعذر تفريغ الخانة في السيرفر (كود %1\$d)", res.code())
                        }
                    )
                )
            }
        } catch (e: Exception) {
            // Offline fallback: delete locally and queue Outbox
            db.scheduleDao().deleteSlot(groupId, dayOfWeek, slotOrder)
            val delJson = try {
                org.json.JSONObject().apply {
                    put("groupId", groupId)
                    put("dayOfWeek", dayOfWeek)
                    put("slotOrder", slotOrder)
                }.toString()
            } catch (_: Exception) { "{}" }
            val outboxItem = OutboxEntity(
                id = "ob_schdel_${groupId}_${dayOfWeek}_${slotOrder}_${java.util.UUID.randomUUID()}",
                entityType = "SCHEDULE_SLOT_DELETE",
                entityId = "${groupId}:${dayOfWeek}:${slotOrder}",
                operation = "DELETE",
                payloadJson = delJson
            )
            db.outboxDao().insertOutbox(outboxItem)
            Result.success(ScheduleSlotDeleteResult.QueuedOffline())
        }
    }

    suspend fun deleteScheduleSlotById(slotId: String): Result<ScheduleSlotDeleteResult> = withContext(Dispatchers.IO) {
        val slot = db.scheduleDao().getSlotById(slotId)
        if (slot != null) {
            deleteScheduleSlot(slot.groupId, slot.dayOfWeek, slot.slotOrder)
        } else {
            db.scheduleDao().deleteSlotById(slotId)
            Result.success(
                ScheduleSlotDeleteResult.QueuedOffline(
                    AppLocaleManager.str(R.string.repo_slot_clear_local, "تم تفريغ الحصة من الجدول محلياً ✓")
                )
            )
        }
    }

    suspend fun proposeScheduleSlotChange(
        groupId: String,
        dayOfWeek: Int,
        slotOrder: Int,
        oldSubjectId: String?,
        newSubjectId: String,
        reason: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.proposeScheduleChange(
                ScheduleProposalRequest(
                    groupId = groupId,
                    dayOfWeek = dayOfWeek,
                    slotOrder = slotOrder,
                    oldSubjectId = oldSubjectId,
                    newSubjectId = newSubjectId,
                    reason = reason
                )
            )
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_corr_submit_ok, "تم إرسال اقتراح التعديل بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_corr_submit_err, "تعذر إرسال الاقتراح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitRoleUpgradeRequest(
        requestedRole: String,
        reason: String,
        groupId: String? = null
    ): Result<com.magd.tanweer.data.model.SubmitRoleUpgradeResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.submitRoleRequest(
                com.magd.tanweer.data.model.SubmitRoleUpgradeRequest(
                    requestedRole = requestedRole,
                    reason = reason,
                    groupId = groupId
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                Result.success(body)
            } else {
                Result.failure(Exception(body?.message ?: AppLocaleManager.str(R.string.repo_role_upgrade_err, "تعذر إرسال طلب الترقية")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun redeemRoleCode(
        code: String,
        requestId: String? = null
    ): Result<com.magd.tanweer.data.model.RedeemRoleCodeResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.redeemRoleCode(
                com.magd.tanweer.data.model.RedeemRoleCodeRequest(
                    code = code,
                    requestId = requestId
                )
            )
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val currentUser = db.userDao().getUserSync()
                if (currentUser != null && body.newRole != null) {
                    db.userDao().insertUser(currentUser.copy(role = body.newRole))
                }
                Result.success(body)
            } else {
                Result.failure(Exception(body?.message ?: AppLocaleManager.str(R.string.repo_role_code_invalid, "رمز التفعيل غير صالح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getMyRoleRequests(): List<com.magd.tanweer.data.model.RoleRequestItem> = withContext(Dispatchers.IO) {
        try {
            val res = api.getMyRoleRequests()
            if (res.isSuccessful) {
                res.body()?.requests ?: emptyList()
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun submitProfileChangeRequest(
        request: ProfileChangeRequestBody
    ): Result<ProfileChangeSubmitResult> = withContext(Dispatchers.IO) {
        try {
            val response = api.submitProfileChangeRequest(request)
            val body = response.body()
            if (response.isSuccessful && body?.success == true && body.request != null) {
                Result.success(body.request)
            } else {
                Result.failure(
                    Exception(
                        body?.message ?: body?.error?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_pcr_submit_err, "تعذر إرسال طلب تعديل البيانات")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_pcr_submit_net_err,
                        "تعذر إرسال طلب تعديل البيانات. تحقق من اتصال الإنترنت ثم أعد المحاولة."
                    ),
                    error
                )
            )
        }
    }

    suspend fun getMyProfileChangeRequests(): Result<List<ProfileChangeRequestItem>> = withContext(Dispatchers.IO) {
        try {
            val response = api.getMyProfileChangeRequests()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.requests)
            } else {
                Result.failure(
                    Exception(
                        body?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_pcr_my_load_err, "تعذر تحميل طلبات تعديل البيانات")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(AppLocaleManager.str(R.string.repo_pcr_my_net_err, "تعذر الاتصال لتحميل طلبات تعديل البيانات"), error)
            )
        }
    }

    suspend fun getProfileChangeInbox(): Result<List<ProfileChangeRequestItem>> = withContext(Dispatchers.IO) {
        try {
            val response = api.getProfileChangeInbox()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.requests)
            } else {
                Result.failure(
                    Exception(
                        body?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_pcr_inbox_load_err, "تعذر تحميل صندوق طلبات التعديل")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(AppLocaleManager.str(R.string.repo_pcr_inbox_net_err, "تعذر الاتصال لتحميل صندوق طلبات التعديل"), error)
            )
        }
    }

    suspend fun decideProfileChangeRequest(
        requestId: String,
        decision: String,
        reason: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = api.decideProfileChangeRequest(
                requestId,
                ProfileChangeDecisionRequest(decision = decision, reason = reason)
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.message ?: AppLocaleManager.str(R.string.repo_pcr_decide_ok, "تم حفظ قرار الطلب"))
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_pcr_decide_err, "تعذر تنفيذ قرار الطلب")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(AppLocaleManager.str(R.string.repo_pcr_decide_net_err, "تعذر الاتصال لتنفيذ قرار الطلب"), error)
            )
        }
    }

    suspend fun createBugReport(
        request: CreateBugReportRequest,
        screenshotFile: File? = null
    ): Result<BugReportSubmitResponse> = withContext(Dispatchers.IO) {
        try {
            var mediaId = request.mediaId
            if (screenshotFile != null) {
                if (!screenshotFile.exists() || screenshotFile.length() <= 0L || screenshotFile.length() > 1_800_000L) {
                    return@withContext Result.failure(
                        Exception(
                            AppLocaleManager.str(
                                R.string.repo_bug_screenshot_size_err,
                                "يجب أن يكون حجم لقطة الشاشة أقل من 1.8 ميغابايت"
                            )
                        )
                    )
                }
                val mimeType = when (screenshotFile.extension.lowercase()) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    else -> "image/jpeg"
                }
                val fileBody = screenshotFile.asRequestBody(mimeType.toMediaTypeOrNull())
                val part = MultipartBody.Part.createFormData("file", screenshotFile.name, fileBody)
                val upload = api.uploadMedia(part)
                val uploadBody = upload.body()
                if (!isConfirmedServerWrite(upload.isSuccessful, uploadBody?.success) ||
                    uploadBody?.id.isNullOrBlank()
                ) {
                    return@withContext Result.failure(
                        Exception(
                            uploadBody?.error?.message ?: uploadBody?.message
                                ?: AppLocaleManager.str(R.string.repo_bug_screenshot_upload_err, "تعذر رفع لقطة الشاشة")
                        )
                    )
                }
                mediaId = uploadBody!!.id
            }

            val response = api.createBugReport(request.copy(mediaId = mediaId))
            val body = response.body()
            if (response.isSuccessful && body?.success == true && body.report != null) {
                Result.success(body)
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_bug_submit_err, "لم يؤكد الخادم إرسال البلاغ")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_bug_submit_net_err,
                        "تعذر إرسال بلاغ الخطأ. يرجى التحقق من الاتصال والمحاولة لاحقاً."
                    ),
                    error
                )
            )
        }
    }

    suspend fun getMyBugReports(): Result<List<BugReportItem>> = withContext(Dispatchers.IO) {
        try {
            val response = api.getMyBugReports()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.reports)
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message ?: response.errorBody()?.string()
                            ?: AppLocaleManager.str(R.string.repo_bug_list_load_err, "تعذر تحميل سجل البلاغات")
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(AppLocaleManager.str(R.string.repo_bug_list_net_err, "تعذر الاتصال لتحميل سجل البلاغات"), error)
            )
        }
    }

    suspend fun getScheduleMetaAndSlots(groupId: String): Result<com.magd.tanweer.data.model.ScheduleResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getSchedule(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                val slots = body.slots.map {
                    ScheduleSlotEntity(
                        id = it.id,
                        groupId = groupId,
                        dayOfWeek = it.dayOfWeek,
                        slotOrder = it.slotOrder,
                        subjectId = it.subjectId,
                        subjectName = it.subjectName,
                        subjectIcon = it.subjectIcon,
                        colorHex = it.colorHex,
                        startTime = it.startTime,
                        endTime = it.endTime,
                        syncStatus = "SYNCED"
                    )
                }
                db.scheduleDao().reconcileGroupSchedule(groupId, slots)
                Result.success(body)
            } else {
                Result.failure(
                    Exception(
                        body?.let {
                            AppLocaleManager.str(R.string.repo_schedule_load_http_err, "تعذر جلب بيانات الجدول (HTTP %1\$d)", res.code())
                        } ?: AppLocaleManager.str(R.string.repo_schedule_load_err, "تعذر جلب بيانات الجدول")
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun saveScheduleBatch(groupId: String, slots: List<ScheduleSlot>): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.saveScheduleBatch(groupId, com.magd.tanweer.data.model.BatchScheduleRequest(slots))
            if (res.isSuccessful && res.body()?.success == true) {
                syncSchedule(groupId)
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_schedule_save_ok, "تم حفظ وتحديث الجدول بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_schedule_save_err, "تعذر حفظ الجدول")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getScheduleProposals(groupId: String): Result<List<com.magd.tanweer.data.model.ScheduleProposalItem>> = withContext(Dispatchers.IO) {
        try {
            val res = api.getScheduleProposals(groupId)
            if (res.isSuccessful && res.body() != null) {
                Result.success(res.body()!!.proposals)
            } else {
                Result.failure(Exception(AppLocaleManager.str(R.string.repo_schedule_proposals_err, "تعذر جلب مقترحات الجدول")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun voteScheduleProposal(proposalId: String, voteType: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.voteScheduleProposal(proposalId, com.magd.tanweer.data.model.VoteProposalRequest(voteType))
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_vote_ok, "تم تسجيل التصويت بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_vote_proposal_err, "تعذر التصويت على المقترح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun approveScheduleProposal(proposalId: String, groupId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.approveScheduleProposal(proposalId)
            if (res.isSuccessful && res.body()?.success == true) {
                syncSchedule(groupId)
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_proposal_approve_ok, "تم اعتماد وتطبيق المقترح بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_proposal_approve_err, "تعذر اعتماد المقترح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun rejectScheduleProposal(proposalId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.rejectScheduleProposal(proposalId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_proposal_reject_ok, "تم رفض المقترح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_proposal_reject_err, "تعذر رفض المقترح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getGroupMembers(groupId: String): Result<com.magd.tanweer.data.model.GroupMembersResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getGroupMembers(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                Result.success(body)
            } else {
                val message = res.errorBody()?.string()?.takeIf { it.isNotBlank() }
                    ?: AppLocaleManager.str(R.string.repo_members_load_err, "تعذر جلب أعضاء المجموعة (HTTP %1\$d)", res.code())
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateGroupMetadata(
        groupId: String,
        name: String,
        description: String,
        icon: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = api.updateGroupMetadata(
                groupId,
                UpdateGroupMetadataRequest(
                    name = name.trim(),
                    description = description.trim(),
                    icon = icon.trim()
                )
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.message ?: AppLocaleManager.str(R.string.repo_group_update_ok, "تم تحديث معلومات المجموعة."))
            } else {
                val serverMessage = body?.error?.message ?: body?.message
                    ?: response.errorBody()?.string()?.takeIf { it.isNotBlank() }
                Result.failure(
                    IllegalStateException(
                        serverMessage ?: AppLocaleManager.str(
                            R.string.repo_group_update_err,
                            "تعذر تحديث معلومات المجموعة (HTTP %1\$d).",
                            response.code()
                        )
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun updateGroupMemberRole(groupId: String, targetUserId: String, newRole: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.updateGroupMemberRole(groupId, targetUserId, com.magd.tanweer.data.model.UpdateMemberRoleRequest(newRole))
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_member_role_ok, "تم تحديث رتبة العضو بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_member_role_err, "تعذر تحديث رتبة العضو")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun removeGroupMember(groupId: String, targetUserId: String, isBan: Boolean): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = if (isBan) api.banGroupMember(groupId, targetUserId) else api.removeGroupMember(groupId, targetUserId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(
                    res.body()?.message ?: if (isBan) {
                        AppLocaleManager.str(R.string.repo_member_banned_ok, "تم حظر العضو بنجاح")
                    } else {
                        AppLocaleManager.str(R.string.repo_member_removed_ok, "تمت إزالة العضو بنجاح")
                    }
                )
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_action_failed, "تعذر تنفيذ الإجراء")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun approveGroupJoinRequest(groupId: String, targetUserId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.approveGroupJoinRequest(groupId, targetUserId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_member_approved_ok, "تم قبول العضو واعتماده بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_join_approve_err, "تعذر اعتماد طلب الانضمام")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun rejectGroupJoinRequest(groupId: String, targetUserId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.rejectGroupJoinRequest(groupId, targetUserId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_join_rejected_ok, "تم رفض طلب الانضمام بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_join_reject_err, "تعذر رفض طلب الانضمام")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun leaveGroup(groupId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = api.leaveGroup(groupId)
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.message ?: AppLocaleManager.str(R.string.repo_group_leave_ok, "تمت مغادرة المجموعة بنجاح"))
            } else {
                Result.failure(Exception(body?.error?.message ?: body?.message ?: AppLocaleManager.str(R.string.repo_group_leave_err, "تعذر مغادرة المجموعة")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun createPublicGroup(
        name: String,
        description: String? = null,
        icon: String? = "👥",
        visibility: String = "PUBLIC",
        chatPolicy: String = "MEMBERS"
    ): Result<GenericResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.createPublicGroup(
                com.magd.tanweer.data.model.CreateGroupRequest(name, description, icon, visibility, chatPolicy)
            )
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()!!)
            } else {
                val errorMsg = res.body()?.error?.message ?: res.body()?.message
                    ?: AppLocaleManager.str(R.string.repo_group_create_err, "تعذر إنشاء المجموعة")
                Result.failure(Exception(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun submitContentCorrection(
        contentId: String,
        fieldName: String,
        originalValue: String?,
        proposedValue: String,
        reason: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.submitCorrection(
                contentId,
                SubmitCorrectionRequest(
                    fieldName = fieldName,
                    originalValue = originalValue ?: "",
                    proposedValue = proposedValue,
                    reason = reason
                )
            )
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_ok, "تم إرسال طلب التصحيح بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_err, "تعذر إرسال التصحيح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getGroupCorrections(groupId: String): Result<List<com.magd.tanweer.data.model.ContentCorrectionItem>> = withContext(Dispatchers.IO) {
        try {
            val res = api.getGroupCorrections(groupId)
            if (res.isSuccessful && res.body() != null) {
                Result.success(res.body()!!.corrections)
            } else {
                Result.failure(Exception(AppLocaleManager.str(R.string.repo_corrections_load_err, "تعذر جلب طلبات التصحيح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun approveCorrection(correctionId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.approveCorrection(correctionId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_approve_ok, "تم اعتماد التصحيح بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_approve_err, "تعذر اعتماد التصحيح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun rejectCorrection(correctionId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.rejectCorrection(correctionId)
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_reject_ok, "تم رفض طلب التصحيح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_correction_reject_err, "تعذر رفض التصحيح")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getCommunityDecisions(groupId: String): Result<List<com.magd.tanweer.data.model.CommunityDecisionItem>> = withContext(Dispatchers.IO) {
        try {
            val res = api.getCommunityDecisions(groupId)
            if (res.isSuccessful && res.body() != null) {
                Result.success(res.body()!!.decisions)
            } else {
                Result.failure(Exception(AppLocaleManager.str(R.string.repo_decisions_load_err, "تعذر جلب القرارات والتصويتات الجماعية")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun voteCommunityDecision(decisionId: String, voteChoice: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.voteCommunityDecision(decisionId, com.magd.tanweer.data.model.VoteDecisionRequest(voteChoice))
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()?.message ?: AppLocaleManager.str(R.string.repo_vote_ok, "تم تسجيل التصويت بنجاح"))
            } else {
                Result.failure(Exception(res.body()?.message ?: AppLocaleManager.str(R.string.repo_vote_err, "تعذر تسجيل التصويت")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getTeacherDashboard(): Result<com.magd.tanweer.data.model.TeacherDashboardResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getTeacherDashboard()
            if (res.isSuccessful && res.body() != null) {
                Result.success(res.body()!!)
            } else {
                Result.failure(Exception(AppLocaleManager.str(R.string.repo_teacher_dash_err, "تعذر جلب بيانات مركز المعلم")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getModeratorDashboard(): Result<com.magd.tanweer.data.model.ModeratorDashboardResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getModeratorDashboard()
            if (res.isSuccessful && res.body() != null) {
                Result.success(res.body()!!)
            } else {
                Result.failure(Exception(AppLocaleManager.str(R.string.repo_moderator_dash_err, "تعذر جلب بيانات مركز الإشراف")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getAdminDashboard(): Result<com.magd.tanweer.data.model.AdminDashboardResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getAdminDashboard()
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                Result.success(body)
            } else {
                Result.failure(
                    Exception(
                        body?.let {
                            AppLocaleManager.str(R.string.repo_admin_dash_unconfirmed, "الخادم لم يؤكد بيانات إدارة المدرسة")
                        } ?: AppLocaleManager.str(
                            R.string.repo_admin_dash_http_err,
                            "تعذر جلب بيانات إدارة المدرسة (HTTP %1\$d)",
                            res.code()
                        )
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getMyAttendanceStatus(): Result<com.magd.tanweer.data.model.MyAttendanceStatusResponse> = withContext(Dispatchers.IO) {
        try {
            val response = api.getMyAttendanceStatus()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(body)
            else Result.failure(Exception(body?.error?.message ?: AppLocaleManager.str(R.string.repo_att_status_err, "تعذر تحميل حالة الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun checkInAttendance(): Result<com.magd.tanweer.data.model.AttendanceActionResponse> = withContext(Dispatchers.IO) {
        try {
            val response = api.checkInAttendance()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(body)
            else Result.failure(Exception(body?.error?.message ?: AppLocaleManager.str(R.string.repo_att_checkin_err, "تعذر تسجيل الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun getAttendanceGroups(): Result<List<com.magd.tanweer.data.model.AttendanceGroup>> = withContext(Dispatchers.IO) {
        try {
            val response = api.getAttendanceGroups()
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(body.groups)
            else Result.failure(Exception(body?.error?.message ?: AppLocaleManager.str(R.string.repo_att_groups_err, "تعذر تحميل شعب الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun updateAttendanceSetting(
        groupId: String,
        enabled: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = api.updateAttendanceSetting(
                groupId,
                com.magd.tanweer.data.model.AttendanceGroupSettingRequest(enabled)
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(Unit)
            else Result.failure(Exception(body?.message ?: AppLocaleManager.str(R.string.repo_att_setting_err, "تعذر تحديث إعداد الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun getAttendanceRoster(
        groupId: String,
        fromDate: String,
        toDate: String
    ): Result<com.magd.tanweer.data.model.AttendanceRosterResponse> = withContext(Dispatchers.IO) {
        try {
            val response = api.getAttendanceRoster(groupId, fromDate, toDate)
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(body)
            else Result.failure(Exception(body?.error?.message ?: AppLocaleManager.str(R.string.repo_att_roster_err, "تعذر تحميل سجل الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun correctAttendanceRecord(
        groupId: String,
        studentId: String,
        attendanceDate: String,
        status: String,
        reason: String
    ): Result<com.magd.tanweer.data.model.AttendanceActionResponse> = withContext(Dispatchers.IO) {
        try {
            val response = api.correctAttendanceRecord(
                groupId,
                studentId,
                attendanceDate,
                com.magd.tanweer.data.model.AttendanceCorrectionRequest(status, reason)
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) Result.success(body)
            else Result.failure(Exception(body?.error?.message ?: AppLocaleManager.str(R.string.repo_att_correct_err, "تعذر تصحيح سجل الحضور")))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    suspend fun updateSchoolStudentStatus(userId: String, status: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = api.updateSchoolStudentStatus(
                userId,
                com.magd.tanweer.data.model.UpdateStudentStatusRequest(status = status)
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.message ?: AppLocaleManager.str(R.string.repo_student_status_ok, "تم تحديث حالة حساب الطالب"))
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message ?: AppLocaleManager.str(
                            R.string.repo_student_status_http_err,
                            "تعذر تحديث حالة حساب الطالب (HTTP %1\$d)",
                            response.code()
                        )
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(error.localizedMessage ?: AppLocaleManager.str(R.string.repo_student_status_net_err, "تعذر الاتصال بالخادم لتحديث الحساب"))
            )
        }
    }

    suspend fun removeSchoolStudentFromClass(userId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = api.removeSchoolStudentFromClass(userId)
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                Result.success(body.message ?: AppLocaleManager.str(R.string.repo_student_remove_ok, "تم فصل الطالب من شعبته"))
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message ?: AppLocaleManager.str(
                            R.string.repo_student_remove_http_err,
                            "تعذر فصل الطالب من شعبته (HTTP %1\$d)",
                            response.code()
                        )
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(
                Exception(error.localizedMessage ?: AppLocaleManager.str(R.string.repo_student_remove_net_err, "تعذر الاتصال بالخادم لفصل الطالب"))
            )
        }
    }
    suspend fun getMyNotifications(archived: Boolean = false): Result<List<com.magd.tanweer.data.model.AppNotification>> = withContext(Dispatchers.IO) {
        try {
            val res = api.getMyNotifications(archived)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                Result.success(body.notifications)
            } else {
                Result.failure(
                    Exception(
                        AppLocaleManager.str(R.string.repo_notif_fetch_err, "تعذر جلب إشعارات الحساب (HTTP %1\$d)", res.code())
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markMyNotificationRead(notificationId: String) =
        mutateMyNotification(notificationId) { api.markMyNotificationRead(it) }

    suspend fun archiveMyNotification(notificationId: String) =
        mutateMyNotification(notificationId) { api.archiveMyNotification(it) }

    suspend fun restoreMyNotification(notificationId: String) =
        mutateMyNotification(notificationId) { api.restoreMyNotification(it) }

    private suspend fun mutateMyNotification(
        notificationId: String,
        request: suspend (String) -> retrofit2.Response<com.magd.tanweer.data.model.NotificationMutationResponse>
    ): Result<com.magd.tanweer.data.model.NotificationMutationResponse> = withContext(Dispatchers.IO) {
        try {
            val response = request(notificationId)
            val body = response.body()
            if (response.isSuccessful && body?.success == true && body.notificationId == notificationId) {
                Result.success(body)
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message
                            ?: AppLocaleManager.str(
                                R.string.repo_notif_update_unconfirmed,
                                "لم يؤكد الخادم تحديث الإشعار (HTTP %1\$d)",
                                response.code()
                            )
                    )
                )
            }
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun generateMyRecoveryCode(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val res = api.generateMyRecoveryCode()
            val body = res.body()
            if (res.isSuccessful && body?.success == true && !body.recoveryCode.isNullOrBlank()) {
                Result.success(body.recoveryCode)
            } else {
                Result.failure(
                    Exception(
                        body?.error?.message ?: body?.message
                            ?: AppLocaleManager.str(R.string.repo_recovery_change_err, "تعذر تغيير رمز الاسترداد")
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private val recentMessageIds = java.util.Collections.synchronizedSet(java.util.LinkedHashSet<String>())

    private fun parseStringListJson(jsonStr: String?): List<String> {
        if (jsonStr.isNullOrBlank() || jsonStr == "[]") return emptyList()
        return try {
            val array = JSONArray(jsonStr)
            val list = mutableListOf<String>()
            for (i in 0 until array.length()) {
                val s = array.optString(i)
                if (!s.isNullOrBlank()) list.add(s)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun serializeStringList(list: List<String>): String {
        if (list.isEmpty()) return "[]"
        val array = JSONArray()
        list.forEach { if (it.isNotBlank()) array.put(it) }
        return array.toString()
    }

    private fun parseMediaJson(jsonStr: String?): List<MediaItem> =
        ContentMediaJson.parse(jsonStr)

    private fun serializeMediaList(media: List<MediaItem>): String =
        ContentMediaJson.serialize(media)

    private fun mapContentEntityToItem(it: ContentEntity): ContentItem {
        return ContentItem(
            id = it.id,
            groupId = it.groupId,
            studyDate = it.studyDate,
            subjectId = it.subjectId,
            type = it.type,
            title = it.title,
            description = it.description,
            createdBy = it.createdBy,
            authorName = it.authorName,
            authorGradeSection = it.authorGradeSection,
            viewsCount = it.viewsCount,
            usefulCount = it.usefulCount,
            createdAt = it.createdAt,
            subjectName = it.subjectName,
            subjectIcon = it.subjectIcon,
            colorHex = it.colorHex,
            media = parseMediaJson(it.mediaUrlsJson),
            syncStatus = it.syncStatus
        )
    }

    fun getAllHistoricalContents(): Flow<List<ContentItem>> {
        return db.contentDao().getAllHistoricalContents().map { list ->
            list.map { mapContentEntityToItem(it) }
        }
    }

    fun getAllContents(groupId: String): Flow<List<ContentItem>> {
        return db.contentDao().getAllContents(groupId).map { list ->
            list.map { mapContentEntityToItem(it) }
        }
    }

    fun getContentsBySubject(groupId: String, subjectId: String): Flow<List<ContentItem>> {
        return db.contentDao().getContentsBySubject(groupId, subjectId).map { list ->
            list.map { mapContentEntityToItem(it) }
        }
    }

    fun searchContents(groupId: String, query: String): Flow<List<ContentItem>> {
        return db.contentDao().searchContents(groupId, query).map { list ->
            list.map { mapContentEntityToItem(it) }
        }
    }

    fun getDayContents(groupId: String, date: String): Flow<List<ContentItem>> {
        return db.contentDao().getContentsByDate(groupId, date).map { list ->
            list.map { mapContentEntityToItem(it) }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getHomeworks(groupId: String): Flow<List<HomeworkItem>> {
        return db.userDao().getUser().flatMapLatest { user ->
            val userId = user?.id ?: ""
            combine(
                db.homeworkDao().getHomeworks(groupId),
                db.homeworkDao().getCompletionsForUser(userId)
            ) { hwList: List<HomeworkEntity>, completions: List<HomeworkCompletionEntity> ->
                val completedIds = completions.map { it.homeworkId }.toSet()
                hwList.map {
                    HomeworkItem(
                        id = it.id,
                        groupId = it.groupId,
                        studyDate = it.studyDate,
                        dueDate = it.dueDate,
                        subjectId = it.subjectId,
                        title = it.title,
                        details = it.details,
                        pageNumbers = it.pageNumbers,
                        questionNumbers = it.questionNumbers,
                        taskType = it.taskType,
                        subjectName = it.subjectName,
                        subjectIcon = it.subjectIcon,
                        colorHex = it.colorHex,
                        mediaUrls = parseStringListJson(it.mediaUrlsJson),
                        isCompleted = completedIds.contains(it.id),
                        createdAt = it.createdAt,
                        syncStatus = it.syncStatus,
                        isOfficial = it.isOfficial,
                        createdBy = it.createdBy
                    )
                }
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getAllHistoricalHomeworks(): Flow<List<HomeworkItem>> {
        return db.userDao().getUser().flatMapLatest { user ->
            val userId = user?.id ?: ""
            combine(
                db.homeworkDao().getAllHistoricalHomeworks(),
                db.homeworkDao().getCompletionsForUser(userId)
            ) { hwList: List<HomeworkEntity>, completions: List<HomeworkCompletionEntity> ->
                val completedIds = completions.map { it.homeworkId }.toSet()
                hwList.map {
                    HomeworkItem(
                        id = it.id,
                        groupId = it.groupId,
                        studyDate = it.studyDate,
                        dueDate = it.dueDate,
                        subjectId = it.subjectId,
                        title = it.title,
                        details = it.details,
                        pageNumbers = it.pageNumbers,
                        questionNumbers = it.questionNumbers,
                        taskType = it.taskType,
                        subjectName = it.subjectName,
                        subjectIcon = it.subjectIcon,
                        colorHex = it.colorHex,
                        mediaUrls = parseStringListJson(it.mediaUrlsJson),
                        isCompleted = completedIds.contains(it.id),
                        createdAt = it.createdAt,
                        syncStatus = it.syncStatus,
                        isOfficial = it.isOfficial,
                        createdBy = it.createdBy
                    )
                }
            }
        }
    }

    fun getExams(groupId: String): Flow<List<ExamItem>> =
        db.examDao().getExams(groupId).map { rows -> rows.map(::mapExamEntity) }

    fun getLocalPendingExams(groupId: String): Flow<List<ExamItem>> =
        db.examDao().getLocalPendingExams(groupId).map { rows -> rows.map(::mapExamEntity) }

    fun getFailedExams(groupId: String): Flow<List<ExamItem>> =
        db.examDao().getFailedExams(groupId).map { rows -> rows.map(::mapExamEntity) }

    fun getAllHistoricalExams(): Flow<List<ExamItem>> =
        db.examDao().getAllHistoricalExams().map { rows -> rows.map(::mapExamEntity) }
    suspend fun getStoredBooksReleaseTag(): String? = withContext(Dispatchers.IO) {
        db.syncMetaDao().getSyncEtag("books_release_tag")
    }

    fun getEvents(groupId: String): Flow<List<SchoolEventItem>> {
        return db.eventDao().getEvents(groupId).map { list ->
            list.map {
                SchoolEventItem(
                    id = it.id,
                    groupId = it.groupId,
                    eventDate = it.eventDate,
                    timeStr = it.timeStr,
                    title = it.title,
                    description = it.description,
                    category = it.category,
                    location = it.location,
                    createdAt = it.createdAt,
                    createdBy = it.createdBy,
                    syncStatus = it.syncStatus,
                    sourceName = it.sourceName,
                    isOfficial = it.isOfficial
                )
            }
        }
    }

    fun getIssues(groupId: String): Flow<List<IssueItem>> {
        return db.issueDao().getIssues(groupId).map { list ->
            list.map {
                IssueItem(
                    id = it.id,
                    groupId = it.groupId,
                    subjectId = it.subjectId,
                    homeworkId = it.homeworkId,
                    examId = it.examId,
                    title = it.title,
                    description = it.description,
                    status = it.status,
                    bestCommentId = it.bestCommentId,
                    authorName = it.authorName,
                    createdByUserId = it.createdByUserId,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon,
                    commentsCount = it.commentsCount,
                    createdAt = it.createdAt,
                    syncStatus = it.syncStatus
                )
            }
        }
    }

    fun getIssue(issueId: String): Flow<IssueItem?> {
        return db.issueDao().getIssue(issueId).map { entity ->
            entity?.let {
                IssueItem(
                    id = it.id,
                    groupId = it.groupId,
                    subjectId = it.subjectId,
                    homeworkId = it.homeworkId,
                    examId = it.examId,
                    title = it.title,
                    description = it.description,
                    status = it.status,
                    bestCommentId = it.bestCommentId,
                    authorName = it.authorName,
                    createdByUserId = it.createdByUserId,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon,
                    commentsCount = it.commentsCount,
                    createdAt = it.createdAt,
                    syncStatus = it.syncStatus
                )
            }
        }
    }

    fun getIssueComments(issueId: String): Flow<List<IssueCommentItem>> {
        return db.issueDao().getComments(issueId).map { list ->
            list.map {
                IssueCommentItem(
                    id = it.id,
                    issueId = it.issueId,
                    userId = it.userId,
                    authorName = it.authorName,
                    comment = it.comment,
                    isBestAnswer = it.isBestAnswer,
                    isTeacherAnswer = it.isTeacherAnswer,
                    createdAt = it.createdAt,
                    syncStatus = it.syncStatus
                )
            }
        }
    }

    fun getBooks(gradeId: Int): Flow<List<BookItem>> {
        return db.bookDao().getBooks(gradeId).map { list ->
            list.map {
                BookItem(
                    id = it.id,
                    gradeId = it.gradeId,
                    subjectId = it.subjectId,
                    title = it.title,
                    edition = it.edition,
                    fileSizeMb = it.fileSizeMb,
                    fileUrl = it.fileUrl,
                    thumbnailUrl = it.thumbnailUrl,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon
                )
            }
        }
    }

    fun getAllBooks(): Flow<List<BookItem>> {
        return db.bookDao().getAllBooks().map { list ->
            list.map {
                BookItem(
                    id = it.id,
                    gradeId = it.gradeId,
                    subjectId = it.subjectId,
                    title = it.title,
                    edition = it.edition,
                    fileSizeMb = it.fileSizeMb,
                    fileUrl = it.fileUrl,
                    thumbnailUrl = it.thumbnailUrl,
                    subjectName = it.subjectName,
                    subjectIcon = it.subjectIcon
                )
            }
        }
    }

    private fun GroupChatTopicItem.toRoomTopic(): GroupChatTopicEntity = GroupChatTopicEntity(
        id = id,
        groupId = groupId,
        rootMessageId = rootMessageId,
        title = title,
        createdBy = createdBy,
        createdAt = createdAt,
        lastActivityAt = lastActivityAt,
        closedAt = closedAt,
        messageCount = messageCount,
        rootSenderName = rootSenderName,
        rootText = rootText
    )

    private fun GroupChatTopicEntity.toTopicItem(): GroupChatTopicItem = GroupChatTopicItem(
        id = id,
        groupId = groupId,
        rootMessageId = rootMessageId,
        title = title,
        createdBy = createdBy,
        createdAt = createdAt,
        lastActivityAt = lastActivityAt,
        closedAt = closedAt,
        messageCount = messageCount,
        rootSenderName = rootSenderName,
        rootText = rootText
    )

    fun observeGroupChatTopics(groupId: String): Flow<List<GroupChatTopicItem>> =
        db.groupChatTopicDao().observeTopics(groupId).map { rows -> rows.map { it.toTopicItem() } }

    suspend fun syncGroupChatTopics(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val response = api.getGroupChatTopics(groupId)
            val body = response.body()
            if (!response.isSuccessful || body?.success != true) {
                return@withContext resolveHttpError(response, AppLocaleManager.str(R.string.repo_topics_load_err, "تعذر جلب مواضيع النقاش"))
            }
            if (body.topics.any { it.groupId != groupId || it.id.isBlank() || it.rootMessageId.isBlank() }) {
                return@withContext SyncResult.Error(
                    AppLocaleManager.str(
                        R.string.repo_topics_mismatch_err,
                        "استجابة مواضيع النقاش لا تطابق المجموعة المطلوبة؛ احتُفظ بالبيانات المحلية"
                    )
                )
            }
            db.groupChatTopicDao().replaceTopics(groupId, body.topics.map { it.toRoomTopic() })
            SyncResult.Success(body.topics.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            resolveException(error, AppLocaleManager.str(R.string.repo_topics_load_err, "تعذر جلب مواضيع النقاش"))
        }
    }

    suspend fun createGroupChatTopic(groupId: String, title: String, rootMessageId: String): GroupChatTopicItem? =
        withContext(Dispatchers.IO) {
            val cleanTitle = title.trim().replace(Regex("\\s+"), " ")
            if (groupId.isBlank() || rootMessageId.isBlank() || cleanTitle.length !in 3..80) return@withContext null
            try {
                val response = api.createGroupChatTopic(groupId, CreateGroupChatTopicRequest(cleanTitle, rootMessageId))
                val topic = response.body()?.topic
                if (!response.isSuccessful || response.body()?.success != true || topic == null ||
                    topic.groupId != groupId || topic.rootMessageId != rootMessageId || topic.title != cleanTitle
                ) return@withContext null
                db.groupChatTopicDao().upsertTopic(topic.toRoomTopic())
                topic
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("TanweerRepository", "Group chat topic creation failed", error)
                null
            }
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeGroupChatTopicMessages(groupId: String, topicId: String): Flow<List<ChatMessageItem>> =
        db.userDao().getUser().flatMapLatest { user ->
            db.chatDao().getTopicMessages(groupId, topicId).map { rows ->
                rows.filter { it.groupId == groupId && it.topicId == topicId }
                    .map { it.toChatUiItem(user?.id.orEmpty()) }
            }
        }

    suspend fun syncGroupChatTopicMessages(groupId: String, topicId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || topicId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val response = api.getGroupChatTopicMessages(groupId, topicId)
            val body = response.body()
            val topic = body?.topic
            if (!response.isSuccessful || body?.success != true || topic == null) {
                return@withContext resolveHttpError(response, AppLocaleManager.str(R.string.repo_topic_msgs_load_err, "تعذر جلب رسائل الموضوع"))
            }
            if (topic.id != topicId || topic.groupId != groupId ||
                body.messages.any { it.groupId != groupId || it.topicId != topicId }
            ) return@withContext SyncResult.Error(
                AppLocaleManager.str(
                    R.string.repo_topic_msgs_mismatch_err,
                    "رسائل الموضوع لا تطابق المجموعة والموضوع المطلوبين؛ احتُفظ بالبيانات المحلية"
                )
            )
            db.withTransaction {
                db.groupChatTopicDao().upsertTopic(topic.toRoomTopic())
                if (body.messages.isNotEmpty()) db.chatDao().insertMessages(body.messages.map { it.toChatRoomEntity() })
            }
            val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
            val visibleIncomingIds = body.messages.filter {
                it.senderId != currentUserId && it.deletedAt == null
            }.map { it.id }.distinct().take(100)
            if (visibleIncomingIds.isNotEmpty()) {
                sendChatReceiptBatch("message_delivered", visibleIncomingIds)
                sendChatReceiptBatch("message_read", visibleIncomingIds)
            }
            SyncResult.Success(body.messages.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            resolveException(error, AppLocaleManager.str(R.string.repo_topic_msgs_load_err, "تعذر جلب رسائل الموضوع"))
        }
    }

    suspend fun sendGroupChatTopicMessage(
        groupId: String,
        topicId: String,
        text: String,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (groupId.isBlank() || topicId.isBlank() || cleanText.isBlank() || cleanText.length > 4000) return@withContext false
        val user = db.userDao().getUserSync() ?: return@withContext false
        if (user.id.isBlank() || db.groupChatTopicDao().getTopic(groupId, topicId)?.closedAt != null) return@withContext false
        val messageId = "msg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        val pending = ChatMessageItem(
            id = messageId,
            groupId = groupId,
            senderId = user.id,
            senderName = user.fullName,
            senderGradeSection = "${user.gradeId?.toString().orEmpty()} — ${user.sectionId.orEmpty()}",
            text = cleanText,
            timestamp = now,
            isMe = true,
            status = "SENDING",
            replyToMessageId = replyToMessageId,
            topicId = topicId
        )
        db.chatDao().insertMessage(pending.toChatRoomEntity())
        try {
            val response = api.postGroupChatTopicMessage(
                groupId,
                topicId,
                PostMessageRequest(
                    id = messageId,
                    text = cleanText,
                    replyToMessageId = replyToMessageId,
                    mentionUserIds = mentionUserIds.distinct().take(10)
                )
            )
            val confirmed = response.body()?.message
            if (response.isSuccessful && response.body()?.success == true && confirmed != null &&
                confirmed.id == messageId && confirmed.groupId == groupId && confirmed.topicId == topicId && confirmed.text == cleanText
            ) {
                db.withTransaction {
                    db.chatDao().insertMessage(confirmed.toChatRoomEntity())
                    db.groupChatTopicDao().recordTopicMessage(groupId, topicId, confirmed.timestamp)
                }
                true
            } else {
                db.chatDao().updateMessageStatus(messageId, "FAILED")
                false
            }
        } catch (cancelled: CancellationException) {
            db.chatDao().updateMessageStatus(messageId, "FAILED")
            throw cancelled
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group chat topic message send failed", error)
            db.chatDao().updateMessageStatus(messageId, "FAILED")
            false
        }
    }

    suspend fun closeGroupChatTopic(groupId: String, topicId: String): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || topicId.isBlank()) return@withContext false
        try {
            val response = api.closeGroupChatTopic(groupId, topicId)
            if (!response.isSuccessful || response.body()?.success != true) return@withContext false
            db.groupChatTopicDao().markTopicClosed(groupId, topicId, System.currentTimeMillis())
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group chat topic close failed", error)
            false
        }
    }

    fun observePendingGroupChatAttachments(accountId: String, groupId: String): Flow<List<CachedGroupAttachmentOutboxEntity>> =
        db.groupChatAttachmentDao().observePendingAttachments(accountId, groupId)

    private fun detectGroupChatAttachmentMime(bytes: ByteArray): String? = when {
        bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "image/jpeg"
        bytes.size >= 8 && bytes.sliceArray(0..7).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) -> "image/png"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        bytes.size >= 6 && String(bytes, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a") -> "image/gif"
        bytes.size >= 5 && String(bytes, 0, 5, Charsets.US_ASCII) == "%PDF-" -> "application/pdf"
        bytes.size >= 12 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" &&
            String(bytes, 8, 4, Charsets.US_ASCII) in setOf("M4A ", "M4B ", "isom", "iso2", "mp41", "mp42") -> "audio/mp4"
        else -> null
    }

    private fun sanitizeGroupChatAttachmentName(fileName: String): String =
        fileName.replace(Regex("[\\\\/\\u0000-\\u001f\\u007f<>:\"|?*]"), "_")
            .trim().take(120).ifBlank { "attachment" }

    suspend fun sendGroupChatAttachment(
        groupId: String,
        accountId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        durationMs: Long? = null,
        onProgress: (Float) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanName = sanitizeGroupChatAttachmentName(fileName)
        val supported = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf", "audio/mp4")
        if (groupId.isBlank() || accountId.isBlank() || db.userDao().getUserSync()?.id != accountId ||
            bytes.isEmpty() || bytes.size > MAX_GROUP_CHAT_ATTACHMENT_BYTES || mimeType !in supported ||
            detectGroupChatAttachmentMime(bytes) != mimeType ||
            (mimeType == "audio/mp4" && (durationMs == null || durationMs !in 1_000L..120_000L)) ||
            (mimeType != "audio/mp4" && durationMs != null)
        ) return@withContext false
        if (db.groupChatAttachmentDao().countPendingAttachments(accountId) >= MAX_PENDING_GROUP_CHAT_ATTACHMENTS) {
            return@withContext false
        }
        val pending = CachedGroupAttachmentOutboxEntity(
            accountId = accountId,
            clientNonce = UUID.randomUUID().toString(),
            groupId = groupId,
            fileName = cleanName,
            mimeType = mimeType,
            bytes = bytes.copyOf(),
            createdAt = System.currentTimeMillis(),
            status = "PENDING",
            durationMs = durationMs
        )
        db.groupChatAttachmentDao().upsertPendingAttachment(pending)
        transmitPendingGroupChatAttachment(pending, onProgress)
    }

    private suspend fun transmitPendingGroupChatAttachment(
        pending: CachedGroupAttachmentOutboxEntity,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        val accountId = pending.accountId
        if (accountId.isBlank() || db.userDao().getUserSync()?.id != accountId) return false
        db.groupChatAttachmentDao().updatePendingAttachmentStatus(accountId, pending.clientNonce, "UPLOADING")
        return try {
            val rawBody = pending.bytes.toRequestBody(pending.mimeType.toMediaTypeOrNull())
            val trackedBody = GroupAttachmentProgressRequestBody(rawBody) { uploaded, total ->
                if (total > 0L) onProgress((uploaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
            }
            val filePart = MultipartBody.Part.createFormData("file", pending.fileName, trackedBody)
            val response = api.uploadGroupChatAttachment(
                pending.groupId,
                filePart,
                pending.clientNonce.toRequestBody("text/plain".toMediaTypeOrNull()),
                pending.durationMs?.toString()?.toRequestBody("text/plain".toMediaTypeOrNull())
            )
            val body = response.body()
            val message = body?.message
            val confirmed = response.isSuccessful && body?.success == true && message != null &&
                message.id.isNotBlank() && message.groupId == pending.groupId &&
                message.senderId == accountId && message.attachmentId?.isNotBlank() == true &&
                message.attachmentFileName == pending.fileName &&
                message.attachmentMimeType == pending.mimeType &&
                message.attachmentFileSize == pending.bytes.size.toLong() &&
                if (pending.mimeType == "audio/mp4") {
                    message.attachmentDurationMs != null && pending.durationMs != null &&
                        kotlin.math.abs(message.attachmentDurationMs - pending.durationMs) <= 2_000L
                } else message.attachmentDurationMs == null
            if (!confirmed) {
                db.groupChatAttachmentDao().updatePendingAttachmentStatus(accountId, pending.clientNonce, "FAILED")
                return false
            }
            db.withTransaction {
                db.chatDao().insertMessage(message!!.toChatRoomEntity())
                db.groupChatAttachmentDao().deletePendingAttachment(accountId, pending.clientNonce)
            }
            true
        } catch (cancelled: CancellationException) {
            db.groupChatAttachmentDao().updatePendingAttachmentStatus(accountId, pending.clientNonce, "FAILED")
            throw cancelled
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group chat attachment upload failed", error)
            db.groupChatAttachmentDao().updatePendingAttachmentStatus(accountId, pending.clientNonce, "FAILED")
            false
        }
    }

    suspend fun retryPendingGroupChatAttachments(
        accountId: String,
        groupId: String,
        onProgress: (Float) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        if (accountId.isBlank() || db.userDao().getUserSync()?.id != accountId || groupId.isBlank()) return@withContext 0
        var succeeded = 0
        db.groupChatAttachmentDao().getPendingAttachments(accountId, groupId).forEach { pending ->
            if (transmitPendingGroupChatAttachment(pending, onProgress)) succeeded++
        }
        succeeded
    }

    suspend fun downloadGroupChatAttachment(accountId: String, groupId: String, attachmentId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            if (accountId.isBlank() || db.userDao().getUserSync()?.id != accountId ||
                groupId.isBlank() || attachmentId.isBlank() || attachmentId.length > 128
            ) return@withContext null
            try {
                val response = api.downloadGroupChatAttachment(groupId, attachmentId)
                if (!response.isSuccessful) return@withContext null
                val body = response.body() ?: return@withContext null
                body.use {
                    if (it.contentLength() > MAX_GROUP_CHAT_ATTACHMENT_BYTES) return@withContext null
                    val source = it.source()
                    val buffer = Buffer()
                    while (!source.exhausted()) {
                        val remaining = MAX_GROUP_CHAT_ATTACHMENT_BYTES.toLong() + 1L - buffer.size
                        if (remaining <= 0L) return@withContext null
                        source.read(buffer, minOf(8192L, remaining))
                    }
                    if (buffer.size !in 1..MAX_GROUP_CHAT_ATTACHMENT_BYTES.toLong()) return@withContext null
                    buffer.readByteArray()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("TanweerRepository", "Group chat attachment download failed", error)
                null
            }
        }
    suspend fun loadGroupChatDraft(groupId: String, expectedUserId: String): String = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || expectedUserId.isBlank()) return@withContext ""
        if (db.userDao().getUserSync()?.id != expectedUserId) return@withContext ""
        db.chatDao().getDraft(expectedUserId, groupId)?.text.orEmpty()
    }

    suspend fun saveGroupChatDraft(groupId: String, expectedUserId: String, text: String) = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || expectedUserId.isBlank()) return@withContext
        if (db.userDao().getUserSync()?.id != expectedUserId) return@withContext
        val userId = expectedUserId
        if (text.isBlank()) {
            db.chatDao().deleteDraft(userId, groupId)
        } else {
            db.chatDao().saveDraft(
                ChatDraftEntity(
                    userId = userId,
                    groupId = groupId,
                    text = text,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }
    private fun ChatMessageItem.toChatRoomEntity(): ChatMessageEntity {
        val encodedReactions = org.json.JSONArray().apply {
            reactions.forEach { reaction ->
                put(org.json.JSONObject().apply {
                    put("emoji", reaction.emoji)
                    put("count", reaction.count)
                    put("reactedByMe", reaction.reactedByMe)
                })
            }
        }.toString()
        return ChatMessageEntity(
            id = id,
            groupId = groupId,
            senderId = senderId,
            senderName = senderName,
            senderGradeSection = senderGradeSection,
            text = text,
            timestamp = timestamp,
            status = status,
            replyToMessageId = replyToMessageId,
            messageType = messageType,
            systemEventType = systemEventType,
            systemEventPayload = systemEventPayload,
            editedAt = editedAt,
            deletedAt = deletedAt,
            recipientCount = recipientCount,
            deliveredCount = deliveredCount,
            readCount = readCount,
            readReceiptEligibleCount = readReceiptEligibleCount,
            reactionsJson = encodedReactions,
            isPinned = isPinned,
            pinnedAt = pinnedAt,
            attachmentId = attachmentId,
            attachmentFileName = attachmentFileName,
            attachmentMimeType = attachmentMimeType,
            attachmentFileSize = attachmentFileSize,
            topicId = topicId,
            attachmentDurationMs = attachmentDurationMs
        )
    }

    private fun ChatMessageEntity.toChatUiItem(currentUserId: String): ChatMessageItem {
        val parsedReactions = ArrayList<ChatReactionItem>()
        val array = runCatching { org.json.JSONArray(reactionsJson ?: "[]") }.getOrNull()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val emoji = item.optString("emoji")
                if (emoji.isNotBlank()) {
                    parsedReactions += ChatReactionItem(
                        emoji = emoji,
                        count = item.optInt("count", 0),
                        reactedByMe = item.optBoolean("reactedByMe", false)
                    )
                }
            }
        }
        return ChatMessageItem(
            id = id,
            groupId = groupId,
            senderId = senderId,
            senderName = senderName,
            senderGradeSection = senderGradeSection,
            text = text,
            timestamp = timestamp,
            isMe = senderId == currentUserId,
            status = status,
            replyToMessageId = replyToMessageId,
            messageType = messageType,
            systemEventType = systemEventType,
            systemEventPayload = systemEventPayload,
            editedAt = editedAt,
            deletedAt = deletedAt,
            recipientCount = recipientCount ?: 0,
            deliveredCount = deliveredCount ?: 0,
            readCount = readCount ?: 0,
            readReceiptEligibleCount = readReceiptEligibleCount ?: 0,
            reactions = parsedReactions,
            isPinned = isPinned,
            pinnedAt = pinnedAt,
            attachmentId = attachmentId,
            attachmentFileName = attachmentFileName,
            attachmentMimeType = attachmentMimeType,
            attachmentFileSize = attachmentFileSize,
            topicId = topicId,
            attachmentDurationMs = attachmentDurationMs
        )
    }

    private fun encodeChatReactions(array: org.json.JSONArray?): String {
        return array?.toString() ?: "[]"
    }

    private fun sendChatReceiptBatch(type: String, messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        val uniqueIds = messageIds.filter { it.isNotBlank() }.distinct().take(100)
        if (uniqueIds.isEmpty()) return
        val payload = JSONObject().apply {
            put("type", type)
            put("messageIds", org.json.JSONArray(uniqueIds))
        }
        chatManager.sendMessage(payload)
    }
    // Chat with real WebSocket + Server REST API
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getChatMessages(groupId: String): Flow<List<ChatMessageItem>> {
        return db.userDao().getUser().flatMapLatest { user ->
            val currentUserId = user?.id ?: ""
            db.chatDao().getMessages(groupId).map { list ->
                list.map { it.toChatUiItem(currentUserId) }
            }
        }
    }

    /**
     * Fetches the most recent server-persisted chat messages without opening a WebSocket.
     * The server enforces active group membership and currently returns the latest 100 rows.
     * Existing local messages are not cleared because older cached history may predate that window.
     */
    suspend fun syncGroupChatHistory(groupId: String): SyncResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext SyncResult.Offline()
        try {
            val res = api.getGroupMessages(groupId)
            val body = res.body()
            if (res.isSuccessful && body?.success == true) {
                if (body.messages.any { it.groupId != groupId }) {
                    return@withContext SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_chat_history_mismatch_err,
                            "رد الخادم للمحادثة لا يطابق المجموعة المطلوبة؛ احتُفظ بالرسائل المحلية"
                        )
                    )
                }
                val messages = body.messages.map { it.toChatRoomEntity() }
                if (messages.isNotEmpty()) db.chatDao().insertMessages(messages)
                SyncResult.Success(messages.size)
            } else {
                resolveHttpError(res, AppLocaleManager.str(R.string.repo_chat_history_load_err, "تعذر جلب سجل المحادثة"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            resolveException(e, AppLocaleManager.str(R.string.repo_chat_history_load_err, "تعذر جلب سجل المحادثة"))
        }
    }

    /**
     * Searches the complete server-side group history. Room fallback is used only for
     * transport-level offline failures; authorization and server errors never fall back
     * to stale cached data.
     */
    suspend fun searchGroupChatMessages(
        groupId: String,
        query: String,
        senderId: String? = null,
        fromTimestamp: Long? = null,
        toTimestamp: Long? = null,
        cursor: GroupChatSearchCursor? = null,
        limit: Int = 25
    ): GroupChatSearchPage = withContext(Dispatchers.IO) {
        val scopedGroupId = groupId.trim()
        val normalizedQuery = query.trim()
        require(scopedGroupId.isNotEmpty()) { AppLocaleManager.str(R.string.repo_chat_search_invalid_group, "المجموعة المطلوبة غير صالحة.") }
        require(normalizedQuery.length in 2..80) { AppLocaleManager.str(R.string.repo_chat_search_min_chars, "اكتب حرفين على الأقل للبحث.") }
        require(limit in 1..50) { AppLocaleManager.str(R.string.repo_chat_search_invalid_limit, "عدد نتائج البحث غير صالح.") }
        require(fromTimestamp == null || toTimestamp == null || fromTimestamp <= toTimestamp) {
            AppLocaleManager.str(R.string.repo_chat_search_invalid_range, "نطاق التاريخ غير صالح.")
        }

        val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
        try {
            val response = api.searchGroupChatMessages(
                groupId = scopedGroupId,
                query = normalizedQuery,
                senderId = senderId,
                from = fromTimestamp,
                to = toTimestamp,
                beforeTimestamp = cursor?.beforeTimestamp,
                beforeId = cursor?.beforeId,
                limit = limit
            )
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                require(body.groupId == scopedGroupId) {
                    AppLocaleManager.str(
                        R.string.repo_chat_search_group_mismatch,
                        "رد البحث لا يطابق المجموعة المطلوبة؛ لم تُحفظ النتائج."
                    )
                }
                require(body.results.all {
                    it.groupId == scopedGroupId && it.id.isNotBlank() &&
                        it.deletedAt == null && it.messageType != "SYSTEM"
                }) {
                    AppLocaleManager.str(
                        R.string.repo_chat_search_out_of_scope,
                        "تضمن رد البحث رسائل خارج النطاق المسموح؛ لم تُحفظ النتائج."
                    )
                }

                val messages = body.results.map { item ->
                    item.copy(isMe = item.senderId == currentUserId)
                }
                if (messages.isNotEmpty()) {
                    db.chatDao().insertMessages(messages.map { it.toChatRoomEntity() })
                }
                GroupChatSearchPage(
                    messages = messages,
                    nextCursor = body.nextCursor,
                    cachedOnly = false
                )
            } else {
                val message = when (response.code()) {
                    401, 403 -> AppLocaleManager.str(R.string.repo_chat_search_forbidden, "لم يعد حسابك مخولاً لعرض سجل هذه المجموعة.")
                    429 -> AppLocaleManager.str(
                        R.string.repo_chat_search_rate_limit,
                        "أُجريت عمليات بحث كثيرة خلال وقت قصير. انتظر قليلاً ثم أعد المحاولة."
                    )
                    else -> AppLocaleManager.str(
                        R.string.repo_chat_search_http_err,
                        "تعذر البحث في سجل المجموعة حالياً (HTTP %1\$d).",
                        response.code()
                    )
                }
                throw IllegalStateException(message)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (offline: IOException) {
            val cached = db.chatDao().searchCachedMessages(
                groupId = scopedGroupId,
                query = normalizedQuery,
                senderId = senderId,
                fromTimestamp = fromTimestamp,
                toTimestamp = toTimestamp,
                limit = limit
            ).map { it.toChatUiItem(currentUserId) }
                .filter { it.groupId == scopedGroupId && it.deletedAt == null && it.messageType != "SYSTEM" }

            GroupChatSearchPage(
                messages = cached,
                nextCursor = null,
                cachedOnly = true
            )
        }
    }
    private val _groupChatTypingEvents = MutableSharedFlow<GroupChatTypingEvent>(extraBufferCapacity = 64)
    val groupChatTypingEvents: SharedFlow<GroupChatTypingEvent> = _groupChatTypingEvents.asSharedFlow()

    fun sendGroupChatTypingState(groupId: String, isTyping: Boolean): Boolean {
        val isActive = activeChatGroupId == groupId
        return isActive && chatManager.sendTypingState(isTyping)
    }
    private val chatConnectionLock = Any()
    @Volatile private var chatConnectionGeneration = 0L
    @Volatile private var activeChatGroupId: String? = null

    private fun isActiveChatConnection(groupId: String, generation: Long): Boolean =
        activeChatGroupId == groupId && chatConnectionGeneration == generation

    private fun invalidateChatConnection() {
        activeChatGroupId?.let { chatManager.sendTypingState(false) }
        synchronized(chatConnectionLock) {
            chatConnectionGeneration += 1
            activeChatGroupId = null
        }
        chatManager.disconnect()
    }

    private suspend fun refreshActiveChatHistory(
        groupId: String,
        generation: Long
    ): SyncResult {
        if (!isActiveChatConnection(groupId, generation)) {
            return SyncResult.Error(AppLocaleManager.str(R.string.repo_chat_session_ended, "انتهت جلسة المحادثة قبل تحديث سجل الرسائل"))
        }

        return try {
            val response = api.getGroupMessages(groupId)
            val body = response.body()

            if (!isActiveChatConnection(groupId, generation)) {
                SyncResult.Error(AppLocaleManager.str(R.string.repo_chat_group_changed_before_refresh, "تم تغيير المجموعة قبل اكتمال تحديث سجل الرسائل"))
            } else if (response.isSuccessful && body?.success == true) {
                if (body.messages.any { it.groupId != groupId || it.id.isBlank() }) {
                    SyncResult.Error(
                        AppLocaleManager.str(
                            R.string.repo_chat_refresh_group_mismatch,
                            "رد سجل المحادثة لا يطابق المجموعة المطلوبة؛ احتُفظ بالرسائل المحلية"
                        )
                    )
                } else {
                    val messages = body.messages.map { item -> item.toChatRoomEntity() }

                    if (!isActiveChatConnection(groupId, generation)) {
                        return SyncResult.Error(
                            AppLocaleManager.str(R.string.repo_chat_group_changed_before_save, "تم تغيير المجموعة قبل حفظ سجل المحادثة")
                        )
                    }
                    if (messages.isNotEmpty()) {
                        db.chatDao().insertMessages(messages)
                        recentMessageIds.addAll(messages.map { it.id })
                        val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
                        val incomingIds = messages.filter {
                            it.messageType == "USER" && it.senderId != currentUserId && it.deletedAt == null
                        }.map { it.id }
                        sendChatReceiptBatch("message_delivered", incomingIds)
                        sendChatReceiptBatch("message_read", incomingIds.takeLast(20))
                    }
                    SyncResult.Success(messages.size)
                }
            } else {
                resolveHttpError(response, AppLocaleManager.str(R.string.repo_chat_refresh_err, "تعذر تحديث سجل المحادثة"))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isActiveChatConnection(groupId, generation)) {
                Log.w("TanweerRepository", "Could not refresh history for active chat group $groupId", error)
            }
            resolveException(error, AppLocaleManager.str(R.string.repo_chat_refresh_err, "تعذر تحديث سجل المحادثة"))
        }
    }

    suspend fun connectToGroupChat(
        groupId: String,
        myUserId: String,
        onHistoryReconciled: ((SyncResult) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        if (activeChatGroupId != null && activeChatGroupId != groupId) chatManager.sendTypingState(false)
        val generation = synchronized(chatConnectionLock) {
            chatConnectionGeneration += 1
            activeChatGroupId = groupId
            chatConnectionGeneration
        }
        val historyMutex = Mutex()
        suspend fun refreshHistory(): SyncResult = historyMutex.withLock {
            refreshActiveChatHistory(groupId, generation)
        }

        // Open/switch the live channel immediately. A slow history request must not
        // keep the previous group's socket alive or later replace a newer selection.
        chatManager.connect(groupId, onMessage = { json ->
            if (!isActiveChatConnection(groupId, generation)) return@connect
            try {
                val type = json.optString("type", "")
                if (type == "typing_start" || type == "typing_stop") {
                    val eventGroupId = json.optString("groupId", "")
                    val typingUserId = json.optString("userId", "")
                    if (eventGroupId == groupId && typingUserId.isNotBlank()) {
                        _groupChatTypingEvents.tryEmit(
                            GroupChatTypingEvent(
                                groupId = groupId,
                                userId = typingUserId,
                                fullName = json.optString("fullName", "").take(60),
                                isTyping = type == "typing_start"
                            )
                        )
                    }
                    return@connect
                }
                if (type == "message_deleted") {
                    val deletedGroupId = json.optString("groupId", "")
                    val deletedMessageId = json.optString("messageId", "")
                    if (deletedGroupId == groupId && deletedMessageId.isNotBlank()) {
                        recentMessageIds.remove(deletedMessageId)
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().markMessageDeleted(groupId, deletedMessageId, json.optLong("deletedAt", System.currentTimeMillis()))
                            }
                        }
                    }
                    return@connect
                }
                if (type == "message_receipt_update") {
                    val id = json.optString("messageId", "")
                    if (id.isNotBlank()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageReceipts(
                                    id,
                                    json.optString("status", "SENT_TO_SERVER"),
                                    json.optInt("recipientCount"),
                                    json.optInt("deliveredCount"),
                                    json.optInt("readCount"),
                                    json.optInt("readReceiptEligibleCount")
                                )
                            }
                        }
                    }
                    return@connect
                }
                if (type == "message_edited") {
                    val id = json.optString("messageId", "")
                    val editedText = json.optString("text", "")
                    if (id.isNotBlank()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageText(groupId, id, editedText, json.optLong("editedAt"))
                            }
                        }
                    }
                    return@connect
                }
                if (type == "message_pin_update") {
                    val id = json.optString("messageId", "")
                    if (id.isNotBlank()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                val isPinned = json.optBoolean("isPinned", false)
                                val pinnedAt = json.optLong("pinnedAt").takeIf { it > 0L }
                                db.chatDao().updateMessagePin(groupId, id, isPinned, pinnedAt)
                                refreshGroupMessagePins(groupId)
                            }
                        }
                    }
                    return@connect
                }
                if (type == "message_reactions_updated") {
                    val id = json.optString("messageId", "")
                    if (id.isNotBlank()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageReactions(groupId, id, encodeChatReactions(json.optJSONArray("reactions")))
                            }
                        }
                    }
                    return@connect
                }
                if (type == "ack") {
                    val ackId = json.optString("id", "")
                    if (ackId.isNotBlank()) {
                        recentMessageIds.add(ackId)
                        pendingChatAcks.remove(ackId)?.complete(true)
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageStatusUnlessReceiptConfirmed(ackId, "SENT_TO_SERVER")
                            }
                        }
                    }
                    return@connect
                }

                if (type == "message_error") {
                    val errId = json.optString("id", "")
                    if (errId.isNotBlank()) {
                        pendingChatAcks.remove(errId)?.complete(false)
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageStatus(errId, "FAILED")
                            }
                        }
                    }
                    return@connect
                }

                if (type == "system_event") {
                    val eventId = json.optString("id", "")
                    if (eventId.isNotBlank() && recentMessageIds.add(eventId)) {
                        val systemEvent = ChatMessageEntity(
                            id = eventId,
                            groupId = groupId,
                            senderId = "SYSTEM_EVENT",
                            senderName = "Tanweer",
                            senderGradeSection = "SYSTEM",
                            text = json.optString("text", ""),
                            timestamp = json.optLong("timestamp", System.currentTimeMillis()),
                            status = "SENT_TO_SERVER",
                            messageType = "SYSTEM",
                            systemEventType = json.optString("eventType").takeIf { it.isNotBlank() },
                            systemEventPayload = json.optJSONObject("payload")?.toString()
                        )
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().insertMessage(systemEvent)
                            }
                        }
                    }
                    return@connect
                }

                val id = json.optString("id", "")
                val senderId = json.optString("senderId", "")
                val senderName = json.optString("senderName", "")
                val senderGradeSection = json.optString("senderGradeSection", "")
                val text = json.optString("text", "")
                val timestamp = json.optLong("timestamp", System.currentTimeMillis())

                if (text.isNotBlank() && id.isNotBlank()) {
                    if (senderId == myUserId) {
                        recentMessageIds.add(id)
                        pendingChatAcks.remove(id)?.complete(true)
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                db.chatDao().updateMessageReceipts(
                                    id,
                                    json.optString("status", "SENT_TO_SERVER"),
                                    json.optInt("recipientCount"),
                                    json.optInt("deliveredCount"),
                                    json.optInt("readCount"),
                                    json.optInt("readReceiptEligibleCount")
                                )
                            }
                        }
                    } else if (recentMessageIds.add(id)) {
                        val entity = ChatMessageEntity(
                            id = id,
                            groupId = groupId,
                            senderId = senderId,
                            senderName = senderName,
                            senderGradeSection = senderGradeSection,
                            text = text,
                            timestamp = timestamp,
                            status = json.optString("status", "SENT_TO_SERVER"),
                            replyToMessageId = json.optString("replyToMessageId").takeIf { it.isNotBlank() },
                            topicId = json.optString("topicId").takeIf { it.isNotBlank() },
                            messageType = json.optString("messageType", "USER"),
                            editedAt = json.optLong("editedAt").takeIf { it > 0 },
                            deletedAt = json.optLong("deletedAt").takeIf { it > 0 },
                            recipientCount = json.optInt("recipientCount"),
                            deliveredCount = json.optInt("deliveredCount"),
                            readCount = json.optInt("readCount"),
                            readReceiptEligibleCount = json.optInt("readReceiptEligibleCount")
                        )
                        CoroutineScope(Dispatchers.IO).launch {
                            if (isActiveChatConnection(groupId, generation)) {
                                val topicId = entity.topicId
                                if (topicId != null) {
                                    val insertedRowId = db.chatDao().insertMessageIfAbsent(entity)
                                    if (insertedRowId != -1L) {
                                        db.groupChatTopicDao().recordTopicMessage(groupId, topicId, timestamp)
                                        sendChatReceiptBatch("message_delivered", listOf(id))
                                    }
                                } else {
                                    db.chatDao().insertMessage(entity)
                                    // Main timeline is visible while the group chat is active.
                                    sendChatReceiptBatch("message_delivered", listOf(id))
                                    sendChatReceiptBatch("message_read", listOf(id))
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("TanweerRepository", "Error handling incoming chat WS frame", e)
            }
        }, onReconnected = {
            CoroutineScope(Dispatchers.IO).launch {
                val result = refreshHistory()
                if (isActiveChatConnection(groupId, generation)) {
                    if (result !is SyncResult.Success) {
                        Log.w("TanweerRepository", "Chat history reconciliation after reconnect failed for $groupId")
                    }
                    onHistoryReconciled?.invoke(result)
                }
            }
        })

        refreshHistory()
    }

    suspend fun disconnectFromGroupChat() = withContext(Dispatchers.IO) {
        invalidateChatConnection()
    }

    private var lastSentMessageSignature: String? = null
    private var lastSentMessageTime: Long = 0L
    private val pendingChatAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private suspend fun sendChatMessageOverWebSocketAndAwaitAck(
        messageId: String,
        payload: JSONObject
    ): Boolean? {
        val acknowledgement = CompletableDeferred<Boolean>()
        pendingChatAcks[messageId] = acknowledgement

        if (!chatManager.sendMessage(payload)) {
            pendingChatAcks.remove(messageId, acknowledgement)
            return null
        }

        return try {
            // A successful WebSocket enqueue is not a successful publication.
            // Wait for the server's database-persisted ACK (or explicit rejection).
            withTimeoutOrNull(8_000L) { acknowledgement.await() }
        } finally {
            pendingChatAcks.remove(messageId, acknowledgement)
        }
    }

    private suspend fun sendChatMessageOverHttp(
        groupId: String,
        messageId: String,
        text: String,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList()
    ): Boolean {
        return try {
            val response = api.postGroupMessage(
                groupId,
                PostMessageRequest(id = messageId, text = text, replyToMessageId = replyToMessageId, mentionUserIds = mentionUserIds)
            )
            response.isSuccessful && response.body()?.confirmsMessage(messageId, groupId, text) == true
        } catch (error: Exception) {
            Log.w("TanweerRepository", "HTTP chat delivery confirmation failed", error)
            false
        }
    }

    suspend fun sendChatMessage(
        groupId: String,
        senderId: String,
        senderName: String,
        senderGradeSection: String,
        text: String,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isBlank() || groupId.isBlank()) return@withContext false

        // Debouncing must never report success for an earlier message that is
        // still awaiting confirmation.
        val now = System.currentTimeMillis()
        val signature = "$groupId|$senderId|$cleanText|$replyToMessageId"
        if (signature == lastSentMessageSignature && now - lastSentMessageTime < 1_500L) {
            return@withContext false
        }
        lastSentMessageSignature = signature
        lastSentMessageTime = now

        val messageId = "msg_${now}_${(1000..9999).random()}"
        recentMessageIds.add(messageId)

        db.chatDao().insertMessage(
            ChatMessageEntity(
                id = messageId,
                groupId = groupId,
                senderId = senderId,
                senderName = senderName,
                senderGradeSection = senderGradeSection,
                text = cleanText,
                timestamp = now,
                status = "SENDING",
                replyToMessageId = replyToMessageId
            )
        )

        val payload = JSONObject().apply {
            put("id", messageId)
            put("groupId", groupId)
            put("senderId", senderId)
            put("senderName", senderName)
            put("senderGradeSection", senderGradeSection)
            put("text", cleanText)
            put("timestamp", now)
            if (replyToMessageId != null) put("replyToMessageId", replyToMessageId)
            if (mentionUserIds.isNotEmpty()) put("mentionUserIds", org.json.JSONArray(mentionUserIds))
        }

        val webSocketConfirmation = sendChatMessageOverWebSocketAndAwaitAck(messageId, payload)
        val confirmed = when (webSocketConfirmation) {
            true -> true
            false -> false // The server explicitly rejected persistence/permission.
            null -> sendChatMessageOverHttp(groupId, messageId, cleanText, replyToMessageId, mentionUserIds)
        }

        db.chatDao().updateMessageStatusUnlessReceiptConfirmed(messageId, if (confirmed) "SENT_TO_SERVER" else "FAILED")
        confirmed
    }

    /**
     * Deletes a group message only after the Worker confirms the exact group/message pair.
     * The Room row is deliberately retained on transport errors, denials, or invalid ACKs.
     */
    suspend fun deleteGroupChatMessage(groupId: String, messageId: String): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || messageId.isBlank()) return@withContext false
        try {
            val response = api.deleteGroupMessage(groupId, messageId)
            val acknowledgement = response.body()
            if (!response.isSuccessful || acknowledgement?.confirmsDeletion(messageId, groupId) != true) {
                Log.w(
                    "TanweerRepository",
                    "Group message deletion was not confirmed for group=$groupId message=$messageId (HTTP " + response.code() + ")"
                )
                return@withContext false
            }

            // The server has confirmed this precise deletion. Only now remove the local cache row.
            db.chatDao().markMessageDeleted(groupId, messageId, acknowledgement.deletedAt ?: System.currentTimeMillis())

            val activeGeneration = synchronized(chatConnectionLock) {
                if (activeChatGroupId == groupId) chatConnectionGeneration else null
            }
            val reconciliation = if (activeGeneration != null) {
                refreshActiveChatHistory(groupId, activeGeneration)
            } else {
                syncGroupChatHistory(groupId)
            }
            if (reconciliation !is SyncResult.Success) {
                Log.w("TanweerRepository", "Chat history reconciliation after confirmed deletion was incomplete for $groupId")
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group message deletion request failed for group=$groupId message=$messageId", error)
            false
        }
    }

    suspend fun editGroupChatMessage(groupId: String, messageId: String, text: String): Boolean = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (groupId.isBlank() || messageId.isBlank() || cleanText.isBlank()) return@withContext false
        try {
            val response = api.editGroupMessage(groupId, messageId, EditGroupMessageRequest(cleanText))
            if (!response.isSuccessful || response.body()?.success != true) return@withContext false
            db.chatDao().updateMessageText(groupId, messageId, cleanText, System.currentTimeMillis())
            val generation = synchronized(chatConnectionLock) {
                if (activeChatGroupId == groupId) chatConnectionGeneration else null
            }
            if (generation != null) refreshActiveChatHistory(groupId, generation)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group message edit failed for $groupId/$messageId", error)
            false
        }
    }

    suspend fun toggleGroupChatReaction(groupId: String, messageId: String, emoji: String, active: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || messageId.isBlank() || emoji.isBlank()) return@withContext false
        try {
            val response = api.toggleGroupMessageReaction(groupId, messageId, SetChatReactionRequest(emoji, active))
            if (!response.isSuccessful || response.body()?.success != true) return@withContext false
            val generation = synchronized(chatConnectionLock) {
                if (activeChatGroupId == groupId) chatConnectionGeneration else null
            }
            if (generation != null) refreshActiveChatHistory(groupId, generation)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group message reaction failed for $groupId/$messageId", error)
            false
        }
    }

    suspend fun getGroupChatPolls(groupId: String): List<GroupChatPollItem> = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext emptyList()
        runCatching {
            val response = api.getGroupChatPolls(groupId)
            val body = response.body()
            if (!response.isSuccessful || body?.success != true) emptyList()
            else body.polls.filter { it.groupId == groupId && it.id.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    suspend fun createGroupChatPoll(groupId: String, request: CreateGroupChatPollRequest): String? = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext null
        runCatching {
            val response = api.createGroupChatPoll(groupId, request)
            val body = response.body()
            if (!response.isSuccessful || body?.success != true || body.pollId.isNullOrBlank()) return@runCatching null
            val generation = synchronized(chatConnectionLock) {
                if (activeChatGroupId == groupId) chatConnectionGeneration else null
            }
            if (generation != null) refreshActiveChatHistory(groupId, generation)
            body.pollId
        }.getOrNull()
    }

    suspend fun voteGroupChatPoll(groupId: String, pollId: String, optionIds: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || pollId.isBlank() || optionIds.isEmpty()) return@withContext false
        runCatching {
            val response = api.voteGroupChatPoll(groupId, pollId, VoteGroupChatPollRequest(optionIds))
            response.isSuccessful && response.body()?.success == true
        }.getOrDefault(false)
    }

    suspend fun closeGroupChatPoll(groupId: String, pollId: String): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || pollId.isBlank()) return@withContext false
        runCatching {
            val response = api.closeGroupChatPoll(groupId, pollId)
            response.isSuccessful && response.body()?.success == true
        }.getOrDefault(false)
    }

    fun observeGroupMessagePins(groupId: String): Flow<List<ChatMessageItem>> {
        if (groupId.isBlank()) return kotlinx.coroutines.flow.flowOf(emptyList())
        return db.chatDao().observePinnedMessages(groupId).map { entities ->
            entities.map { it.toChatUiItem("") }
        }
    }

    suspend fun refreshGroupMessagePins(groupId: String): Boolean = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext false
        try {
            val response = api.getGroupMessagePins(groupId)
            val body = response.body()
            if (!response.isSuccessful || body?.success != true || body.groupId != groupId) {
                return@withContext false
            }
            if (body.maxPins != 5 || body.count != body.pins.size || body.pins.size > 5) {
                return@withContext false
            }
            if (body.pins.any { pin ->
                    pin.groupId != groupId ||
                        pin.id.isBlank() ||
                        !pin.isPinned ||
                        pin.pinnedAt == null ||
                        pin.deletedAt != null ||
                        pin.messageType != "USER"
                }
            ) {
                return@withContext false
            }

            val pinnedEntities = body.pins
                .sortedByDescending { it.pinnedAt ?: 0L }
                .map { it.toChatRoomEntity() }
            db.chatDao().replaceGroupMessagePins(groupId, pinnedEntities)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Pinned group messages refresh failed for $groupId", error)
            false
        }
    }
    suspend fun setGroupChatMessagePin(
        groupId: String,
        messageId: String,
        pinned: Boolean
    ): GroupChatPinActionResult = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || messageId.isBlank()) return@withContext GroupChatPinActionResult.FAILED
        try {
            val response = api.setGroupMessagePin(groupId, messageId, SetChatMessagePinRequest(pinned))
            if (!response.isSuccessful) {
                val errorCode = runCatching {
                    JSONObject(response.errorBody()?.string().orEmpty())
                        .optJSONObject("error")?.optString("code")
                }.getOrNull()
                return@withContext if (errorCode == "PIN_LIMIT_REACHED") {
                    GroupChatPinActionResult.LIMIT_REACHED
                } else {
                    GroupChatPinActionResult.FAILED
                }
            }
            val body = response.body()
            if (body?.success != true || body.isPinned != pinned ||
                (pinned && body.pinnedAt == null) || (!pinned && body.pinnedAt != null)) {
                return@withContext GroupChatPinActionResult.FAILED
            }
            db.chatDao().updateMessagePin(groupId, messageId, body.isPinned, body.pinnedAt)
            refreshGroupMessagePins(groupId)
            GroupChatPinActionResult.SUCCESS
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group message pin update failed for $groupId/$messageId", error)
            GroupChatPinActionResult.FAILED
        }
    }
    suspend fun getGroupMessageEdits(groupId: String, messageId: String): List<GroupMessageEditItem> = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || messageId.isBlank()) return@withContext emptyList()
        try {
            val response = api.getGroupMessageEdits(groupId, messageId)
            if (response.isSuccessful && response.body()?.success == true) response.body()?.edits.orEmpty()
            else emptyList()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Group message edit history failed for $groupId/$messageId", error)
            emptyList()
        }
    }

    suspend fun getChatSettings(): ChatSettingsResponse? = withContext(Dispatchers.IO) {
        try {
            val response = api.getChatSettings()
            if (response.isSuccessful && response.body()?.success == true) response.body() else null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Chat settings fetch failed", error)
            null
        }
    }

    suspend fun updateChatReadReceipts(enabled: Boolean): ChatSettingsResponse? = withContext(Dispatchers.IO) {
        try {
            val response = api.updateChatSettings(UpdateChatSettingsRequest(readReceiptsEnabled = enabled))
            if (response.isSuccessful && response.body()?.success == true) response.body() else null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("TanweerRepository", "Chat privacy settings update failed", error)
            null
        }
    }

    suspend fun updateGlobalChatSettings(request: UpdateChatSettingsRequest): ChatSettingsResponse? =
        withContext(Dispatchers.IO) {
            try {
                val response = api.updateChatSettings(request)
                if (response.isSuccessful && response.body()?.success == true) response.body() else null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("TanweerRepository", "Global chat settings update failed", error)
                null
            }
        }
    suspend fun retryChatMessage(msg: ChatMessageItem) = withContext(Dispatchers.IO) {
        db.chatDao().updateMessageStatus(msg.id, "SENDING")
        if (!msg.topicId.isNullOrBlank()) {
            try {
                val response = api.postGroupChatTopicMessage(
                    msg.groupId,
                    msg.topicId,
                    PostMessageRequest(id = msg.id, text = msg.text, replyToMessageId = msg.replyToMessageId)
                )
                val confirmed = response.body()?.message
                if (response.isSuccessful && response.body()?.success == true && confirmed?.id == msg.id &&
                    confirmed.groupId == msg.groupId && confirmed.topicId == msg.topicId && confirmed.text == msg.text
                ) db.chatDao().insertMessage(confirmed.toChatRoomEntity())
                else db.chatDao().updateMessageStatusUnlessReceiptConfirmed(msg.id, "FAILED")
            } catch (cancelled: CancellationException) {
                db.chatDao().updateMessageStatusUnlessReceiptConfirmed(msg.id, "FAILED")
                throw cancelled
            } catch (error: Exception) {
                Log.w("TanweerRepository", "Group topic message retry failed", error)
                db.chatDao().updateMessageStatusUnlessReceiptConfirmed(msg.id, "FAILED")
            }
            return@withContext
        }
        val payload = JSONObject().apply {
            put("id", msg.id)
            put("groupId", msg.groupId)
            put("senderId", msg.senderId)
            put("senderName", msg.senderName)
            put("senderGradeSection", msg.senderGradeSection)
            put("text", msg.text)
            put("timestamp", msg.timestamp)
            if (msg.replyToMessageId != null) put("replyToMessageId", msg.replyToMessageId)
        }

        val webSocketConfirmation = sendChatMessageOverWebSocketAndAwaitAck(msg.id, payload)
        val confirmed = when (webSocketConfirmation) {
            true -> true
            false -> false
            null -> sendChatMessageOverHttp(msg.groupId, msg.id, msg.text, msg.replyToMessageId)
        }
        db.chatDao().updateMessageStatusUnlessReceiptConfirmed(msg.id, if (confirmed) "SENT_TO_SERVER" else "FAILED")
    }

    suspend fun addLesson(
        groupId: String,
        date: String,
        subjectId: String,
        title: String,
        description: String?,
        authorName: String,
        authorGradeSection: String
    ) = addLessonWithPages(
        groupId = groupId,
        date = date,
        subjectId = subjectId,
        title = title,
        description = description,
        authorName = authorName,
        authorGradeSection = authorGradeSection,
        pages = emptyList()
    )

    suspend fun addLessonWithPages(
        groupId: String,
        date: String,
        subjectId: String,
        title: String,
        description: String?,
        authorName: String,
        authorGradeSection: String,
        pages: List<ProcessedPageResult>
    ): Result<PublicationResult> = withContext(Dispatchers.IO) {
        val user = db.userDao().getUserSync()
        val gradeSubjects = SchoolHierarchy.getSubjectsForGrade(user?.gradeId ?: 10)
        val subject = gradeSubjects.find { it.id == subjectId }
            ?: DefaultSubjects.find { it.id == subjectId }

        val id = "cnt_${System.currentTimeMillis()}"

        // 1. Initial optimistic media list with local paths
        val initialMediaItems = pages.mapIndexed { index, page ->
            MediaItem(
                id = "media_${System.currentTimeMillis()}_$index",
                pageOrder = index + 1,
                url = page.file.absolutePath,
                mimeType = "image/jpeg",
                fileSize = page.sizeBytes.toInt()
            )
        }

        val entity = ContentEntity(
            id = id,
            groupId = groupId,
            studyDate = date,
            subjectId = subjectId,
            type = "LESSON",
            title = title,
            description = description,
            createdBy = user?.id ?: "",
            authorName = authorName,
            authorGradeSection = authorGradeSection,
            viewsCount = 1,
            usefulCount = 0,
            createdAt = System.currentTimeMillis(),
            subjectName = subject?.name ?: subjectId,
            subjectIcon = subject?.icon ?: "📚",
            colorHex = subject?.colorHex ?: "#00E5FF",
            mediaUrlsJson = serializeMediaList(initialMediaItems),
            syncStatus = "SYNCING"
        )
        db.contentDao().insertContent(entity)

        // 2. Upload actual images to server via multipart
        val uploadedMediaItems = mutableListOf<MediaItem>()
        var anyUploadFailed = false

        for ((index, page) in pages.withIndex()) {
            var remoteUrl: String? = null
            var serverChecksum: String? = null
            try {
                if (page.file.exists() && page.file.length() > 0) {
                    val reqFile = page.file.asRequestBody("image/jpeg".toMediaTypeOrNull())
                    val part = MultipartBody.Part.createFormData("file", "page_${index + 1}_${page.file.name}", reqFile)
                    val uploadRes = api.uploadMedia(part)
                    if (isConfirmedServerWrite(uploadRes.isSuccessful, uploadRes.body()?.success)) {
                        val body = uploadRes.body()!!
                        remoteUrl = body.url ?: body.relativeUrl?.let { rel ->
                            if (rel.startsWith("http")) rel else NetworkModule.resolveApiUrl(rel)
                        }
                        serverChecksum = body.checksum ?: page.sha256
                    }
                }
            } catch (e: Exception) {
                Log.e("TanweerRepository", "Upload failed for page $index: ${e.message}")
            }

            if (remoteUrl != null) {
                uploadedMediaItems.add(
                    MediaItem(
                        id = "media_${System.currentTimeMillis()}_$index",
                        pageOrder = index + 1,
                        url = remoteUrl,
                        mimeType = "image/jpeg",
                        fileSize = page.sizeBytes.toInt(),
                        checksum = serverChecksum ?: page.sha256
                    )
                )
            } else {
                anyUploadFailed = true
                uploadedMediaItems.add(
                    MediaItem(
                        id = "media_${System.currentTimeMillis()}_$index",
                        pageOrder = index + 1,
                        url = page.file.absolutePath,
                        mimeType = "image/jpeg",
                        fileSize = page.sizeBytes.toInt(),
                        checksum = page.sha256
                    )
                )
            }
        }

        // If any image upload failed, NEVER send phone local paths to the server!
        if (anyUploadFailed) {
            db.contentDao().updateMediaAndSyncStatus(id, serializeMediaList(uploadedMediaItems), "FAILED")
            return@withContext Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_lesson_pages_upload_partial,
                        "تعذر رفع بعض صفحات الدرس إلى الخادم. تم حفظ الدرس محلياً ويمكنك إعادة المحاولة لاحقاً."
                    )
                )
            )
        }

        // 3. Post lesson content with remote URLs
        try {
            val res = api.createContent(
                CreateContentRequest(
                    id = id,
                    groupId = groupId,
                    studyDate = date,
                    subjectId = subjectId,
                    title = title,
                    description = description,
                    media = uploadedMediaItems
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val body = res.body()
                val serverId = body?.contentId ?: body?.id
                if (body?.isDuplicate == true && serverId != null && serverId != id) {
                    // Server detected a duplicate and linked it to an existing lesson
                    // Remove local ghost duplicate draft and refresh real server content
                    db.contentDao().deleteContentById(id)
                    syncDay(groupId, date)
                } else if (serverId != null && serverId != id) {
                    val updated = entity.copy(id = serverId, mediaUrlsJson = serializeMediaList(uploadedMediaItems), syncStatus = "SYNCED")
                    db.contentDao().replaceContentId(id, updated)
                } else {
                    db.contentDao().updateMediaAndSyncStatus(id, serializeMediaList(uploadedMediaItems), "SYNCED")
                }
                // Cleanup temporary pending files on success
                pages.forEach { try { it.file.delete() } catch (_: Exception) {} }
                val finalId = serverId ?: id
                Result.success(
                    PublicationResult(
                        finalId,
                        PublicationState.SYNCED,
                        AppLocaleManager.str(R.string.repo_lesson_published_ok, "تم توثيق ونشر الدرس على الخادم بنجاح 🚀")
                    )
                )
            } else {
                db.contentDao().updateMediaAndSyncStatus(id, serializeMediaList(uploadedMediaItems), "FAILED")
                val body = res.body()
                val message = body?.error?.message ?: body?.message
                    ?: if (res.isSuccessful) {
                        AppLocaleManager.str(R.string.repo_lesson_unconfirmed, "الخادم لم يؤكد حفظ الدرس (success=false)")
                    } else {
                        AppLocaleManager.str(R.string.repo_lesson_register_err, "فشل تسجيل الدرس على السيرفر (HTTP %1\$d)", res.code())
                    }
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            val payload = JSONObject().apply {
                put("groupId", groupId)
                put("studyDate", date)
                put("subjectId", subjectId)
                put("title", title)
                put("description", description ?: "")
                put("authorName", authorName)
                put("authorGradeSection", authorGradeSection)
            }.toString()
            val outboxItem = OutboxEntity(
                id = "ob_lsc_${id}_${java.util.UUID.randomUUID()}",
                entityType = "LESSON_CREATE",
                entityId = id,
                operation = "CREATE",
                payloadJson = payload
            )
            db.outboxDao().insertOutbox(outboxItem)
            db.contentDao().updateMediaAndSyncStatus(id, serializeMediaList(uploadedMediaItems), "PENDING")
            Result.success(
                PublicationResult(
                    id,
                    PublicationState.PENDING,
                    AppLocaleManager.str(R.string.repo_lesson_queued_local, "تم حفظ الدرس محلياً، وجارٍ جدولة الرفع عند توفر الاتصال ⏳")
                )
            )
        }
    }

    suspend fun retrySyncContent(contentId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val content = db.contentDao().getContentById(contentId)
            ?: return@withContext Result.failure(Exception(AppLocaleManager.str(R.string.repo_lesson_not_found, "الدرس غير موجود")))

        db.contentDao().updateSyncStatus(contentId, "SYNCING")
        val mediaItems = parseMediaJson(content.mediaUrlsJson)
        val updatedMediaItems = mutableListOf<MediaItem>()
        var uploadFailed = false

        for (item in mediaItems) {
            if (item.url.startsWith("http://") || item.url.startsWith("https://")) {
                updatedMediaItems.add(item)
            } else {
                val file = java.io.File(item.url)
                if (file.exists() && file.length() > 0) {
                    try {
                        val reqFile = file.asRequestBody("image/jpeg".toMediaTypeOrNull())
                        val part = MultipartBody.Part.createFormData("file", "retry_${file.name}", reqFile)
                        val uploadRes = api.uploadMedia(part)
                    if (isConfirmedServerWrite(uploadRes.isSuccessful, uploadRes.body()?.success)) {
                            val body = uploadRes.body()!!
                            val remoteUrl = body.url ?: body.relativeUrl?.let { rel ->
                                if (rel.startsWith("http")) rel else NetworkModule.resolveApiUrl(rel)
                            }
                            if (remoteUrl != null) {
                                val csum = body.checksum ?: item.checksum ?: try { ImageProcessingUtils.calculateSha256(file.readBytes()) } catch (_: Exception) { null }
                                updatedMediaItems.add(item.copy(url = remoteUrl, checksum = csum))
                            } else {
                                uploadFailed = true
                                updatedMediaItems.add(item)
                            }
                        } else {
                            uploadFailed = true
                            updatedMediaItems.add(item)
                        }
                    } catch (e: Exception) {
                        Log.e("TanweerRepository", "Retry upload failed for ${file.name}", e)
                        uploadFailed = true
                        updatedMediaItems.add(item)
                    }
                } else {
                    uploadFailed = true
                    updatedMediaItems.add(item)
                }
            }
        }

        db.contentDao().updateMediaAndSyncStatus(contentId, serializeMediaList(updatedMediaItems), if (uploadFailed) "FAILED" else "SYNCING")

        if (uploadFailed) {
            return@withContext Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_lesson_retry_upload_err,
                        "تعذر رفع بعض صفحات الدرس. تأكد من اتصال الإنترنت وحاول مجدداً."
                    )
                )
            )
        }

        try {
            val res = api.createContent(
                CreateContentRequest(
                    id = content.id,
                    groupId = content.groupId,
                    studyDate = content.studyDate,
                    subjectId = content.subjectId,
                    title = content.title,
                    description = content.description,
                    media = updatedMediaItems
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val body = res.body()
                if (body?.isDuplicate == true && body.contentId != null && body.contentId != contentId) {
                    db.contentDao().deleteContentById(contentId)
                    syncDay(content.groupId, content.studyDate)
                } else {
                    db.contentDao().updateMediaAndSyncStatus(contentId, serializeMediaList(updatedMediaItems), "SYNCED")
                }
                for (item in mediaItems) {
                    if (!item.url.startsWith("http")) {
                        try { java.io.File(item.url).delete() } catch (_: Exception) {}
                    }
                }
                Result.success(Unit)
            } else {
                val statusCode = res.code()
                val responseBody = res.body()
                val message = responseBody?.message ?: when {
                    res.isSuccessful -> AppLocaleManager.str(R.string.repo_publish_unconfirmed, "الخادم لم يؤكد الحفظ (success=false)")
                    statusCode in listOf(401, 403) -> AppLocaleManager.str(R.string.repo_publish_forbidden, "لا تملك صلاحية النشر (HTTP %1\$d)", statusCode)
                    else -> AppLocaleManager.str(R.string.repo_publish_rejected, "رفض الخادم النشر (HTTP %1\$d)", statusCode)
                }
                db.contentDao().updateSyncStatus(
                    contentId,
                    if (isRetryableHttpStatus(statusCode)) "PENDING" else "FAILED"
                )
                if (isRetryableHttpStatus(statusCode)) {
                    Result.failure(Exception(message))
                } else {
                    Result.failure(PermanentHttpFailureException(statusCode, message))
                }
            }
        } catch (e: Exception) {
            db.contentDao().updateSyncStatus(contentId, "FAILED")
            Result.failure(e)
        }
    }

    suspend fun updateHomework(
        homeworkId: String,
        dueDate: String,
        title: String,
        details: String,
        pageNumbers: String,
        questionNumbers: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        homeworkMutationMutex.withLock {
            val existing = db.homeworkDao().getHomeworkById(homeworkId)
                ?: return@withLock Result.failure(
                    IllegalArgumentException(AppLocaleManager.str(R.string.repo_hw_local_missing, "الواجب غير موجود في البيانات المحلية"))
                )

            val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
            if (currentUserId.isBlank() || existing.createdBy.isBlank() || existing.createdBy != currentUserId) {
                return@withLock Result.failure(
                    SecurityException(AppLocaleManager.str(R.string.repo_hw_edit_forbidden, "لا تملك صلاحية تعديل هذا الواجب"))
                )
            }
            if (!existing.syncStatus.equals("SYNCED", ignoreCase = true)) {
                return@withLock Result.failure(
                    IllegalStateException(AppLocaleManager.str(R.string.repo_hw_edit_unsynced, "لا يمكن تعديل واجب لم يؤكد الخادم حفظه بعد"))
                )
            }
            if (title.isBlank() || dueDate.isBlank()) {
                return@withLock Result.failure(
                    IllegalArgumentException(AppLocaleManager.str(R.string.repo_hw_title_due_required, "عنوان الواجب وتاريخ التسليم مطلوبان"))
                )
            }

            try {
                val response = api.updateHomework(
                    homeworkId,
                    UpdateHomeworkRequest(
                        dueDate = dueDate.trim(),
                        title = title.trim(),
                        details = details.trim(),
                        pageNumbers = pageNumbers.trim(),
                        questionNumbers = questionNumbers.trim()
                    )
                )
                val body = response.body()
                if (isConfirmedServerWrite(response.isSuccessful, body?.success)) {
                    db.homeworkDao().insertHomework(
                        existing.copy(
                            dueDate = dueDate.trim(),
                            title = title.trim(),
                            details = details.trim().takeIf { it.isNotEmpty() },
                            pageNumbers = pageNumbers.trim().takeIf { it.isNotEmpty() },
                            questionNumbers = questionNumbers.trim().takeIf { it.isNotEmpty() },
                            syncStatus = "SYNCED"
                        )
                    )
                    Result.success(Unit)
                } else {
                    val message = body?.error?.message ?: body?.message ?: when (response.code()) {
                        401, 403 -> AppLocaleManager.str(R.string.repo_hw_edit_forbidden, "لا تملك صلاحية تعديل هذا الواجب")
                        else -> AppLocaleManager.str(R.string.repo_hw_update_rejected, "رفض الخادم تحديث الواجب (HTTP %1\$d)", response.code())
                    }
                    Result.failure(Exception(message))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(
                    Exception(error.localizedMessage ?: AppLocaleManager.str(R.string.repo_hw_update_net_err, "تعذر الاتصال بالخادم لتحديث الواجب"))
                )
            }
        }
    }

    suspend fun deleteHomework(homeworkId: String): Result<Unit> = withContext(Dispatchers.IO) {
        homeworkMutationMutex.withLock {
            val existing = db.homeworkDao().getHomeworkById(homeworkId)
                ?: return@withLock Result.failure(
                    IllegalArgumentException(AppLocaleManager.str(R.string.repo_hw_local_missing, "الواجب غير موجود في البيانات المحلية"))
                )

            val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
            if (currentUserId.isBlank() || existing.createdBy.isBlank() || existing.createdBy != currentUserId) {
                return@withLock Result.failure(
                    SecurityException(AppLocaleManager.str(R.string.repo_hw_delete_forbidden, "لا تملك صلاحية حذف هذا الواجب"))
                )
            }
            if (!existing.syncStatus.equals("SYNCED", ignoreCase = true)) {
                return@withLock Result.failure(
                    IllegalStateException(AppLocaleManager.str(R.string.repo_hw_delete_unsynced, "لا يمكن حذف واجب لم يؤكد الخادم حفظه بعد"))
                )
            }

            try {
                val response = api.deleteHomework(homeworkId)
                val body = response.body()
                if (isConfirmedServerWrite(response.isSuccessful, body?.success)) {
                    db.withTransaction {
                        db.homeworkDao().deleteHomeworkById(homeworkId)
                        db.homeworkDao().deleteCompletionsForHomework(homeworkId)
                        db.dailyPlanDao().deleteByHomeworkId(homeworkId, currentUserId)
                    }
                    Result.success(Unit)
                } else {
                    val message = body?.error?.message ?: body?.message ?: when (response.code()) {
                        401, 403 -> AppLocaleManager.str(R.string.repo_hw_delete_forbidden, "لا تملك صلاحية حذف هذا الواجب")
                        else -> AppLocaleManager.str(R.string.repo_hw_delete_rejected, "رفض الخادم حذف الواجب (HTTP %1\$d)", response.code())
                    }
                    Result.failure(Exception(message))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(
                    Exception(error.localizedMessage ?: AppLocaleManager.str(R.string.repo_hw_delete_net_err, "تعذر الاتصال بالخادم لحذف الواجب"))
                )
            }
        }
    }

    suspend fun addHomework(
        groupId: String,
        studyDate: String,
        dueDate: String,
        subjectId: String,
        title: String,
        details: String?,
        pageNumbers: String?,
        questionNumbers: String?,
        taskType: String = "HOMEWORK",
        mediaUrls: List<String> = emptyList(),
        isOfficial: Boolean = false
    ): Result<PublicationResult> = withContext(Dispatchers.IO) {
        val user = db.userDao().getUserSync()
        val gradeSubjects = SchoolHierarchy.getSubjectsForGrade(user?.gradeId ?: 10)
        val subject = gradeSubjects.find { it.id == subjectId }
            ?: DefaultSubjects.find { it.id == subjectId }
        val id = "hw_${System.currentTimeMillis()}"
        val entity = HomeworkEntity(
            id = id,
            groupId = groupId,
            studyDate = studyDate,
            dueDate = dueDate,
            subjectId = subjectId,
            title = title,
            details = details,
            pageNumbers = pageNumbers,
            questionNumbers = questionNumbers,
            taskType = taskType,
            subjectName = subject?.name ?: subjectId,
            subjectIcon = subject?.icon ?: "📝",
            colorHex = subject?.colorHex ?: "#00E5FF",
            mediaUrlsJson = serializeStringList(mediaUrls),
            createdAt = System.currentTimeMillis(),
            syncStatus = "SYNCING",
            isOfficial = isOfficial,
            createdBy = user?.id.orEmpty()
        )
        db.homeworkDao().insertHomework(entity)

        try {
            val res = api.createHomework(
                CreateHomeworkRequest(
                    id = id,
                    groupId = groupId,
                    studyDate = studyDate,
                    dueDate = dueDate,
                    subjectId = subjectId,
                    title = title,
                    details = details,
                    pageNumbers = pageNumbers,
                    questionNumbers = questionNumbers,
                    taskType = taskType,
                    mediaUrls = mediaUrls,
                    isOfficial = isOfficial
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val serverId = res.body()?.homeworkId ?: res.body()?.id
                if (serverId != null && serverId != id) {
                    val updatedEntity = entity.copy(id = serverId, syncStatus = "SYNCED")
                    db.homeworkDao().replaceHomeworkId(id, updatedEntity)
                    Result.success(
                        PublicationResult(
                            serverId,
                            PublicationState.SYNCED,
                            AppLocaleManager.str(R.string.repo_hw_published_ok, "تم حفظ ونشر الواجب على الخادم بنجاح ✨")
                        )
                    )
                } else {
                    db.homeworkDao().updateSyncStatus(id, "SYNCED")
                    Result.success(
                        PublicationResult(
                            id,
                            PublicationState.SYNCED,
                            AppLocaleManager.str(R.string.repo_hw_published_ok, "تم حفظ ونشر الواجب على الخادم بنجاح ✨")
                        )
                    )
                }
            } else {
                db.homeworkDao().updateSyncStatus(id, "FAILED")
                val body = res.body()
                val message = body?.error?.message ?: body?.message
                    ?: if (res.isSuccessful) {
                        AppLocaleManager.str(R.string.repo_hw_unconfirmed, "الخادم لم يؤكد حفظ الواجب (success=false)")
                    } else {
                        AppLocaleManager.str(R.string.repo_hw_save_http_err, "فشل حفظ الواجب في السيرفر (HTTP %1\$d)", res.code())
                    }
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            // Queue in Outbox for offline synchronization
            val payload = JSONObject().apply {
                put("groupId", groupId)
                put("studyDate", studyDate)
                put("dueDate", dueDate)
                put("subjectId", subjectId)
                put("title", title)
                put("details", details ?: "")
                put("pageNumbers", pageNumbers ?: "")
                put("questionNumbers", questionNumbers ?: "")
                put("taskType", taskType)
                put("mediaUrls", serializeStringList(mediaUrls))
                put("isOfficial", isOfficial)
            }.toString()
            val outboxItem = OutboxEntity(
                id = "ob_hwc_${id}_${java.util.UUID.randomUUID()}",
                entityType = "HOMEWORK_CREATE",
                entityId = id,
                operation = "CREATE",
                payloadJson = payload
            )
            db.outboxDao().insertOutbox(outboxItem)
            db.homeworkDao().updateSyncStatus(id, "PENDING")
            Result.success(
                PublicationResult(
                    id,
                    PublicationState.PENDING,
                    AppLocaleManager.str(R.string.repo_hw_queued_local, "تم حفظ الواجب محلياً بنجاح، وسيتم رفعه للخادم فور توفر الاتصال ⏳")
                )
            )
        }
    }

    suspend fun addHomeworkWithImages(
        groupId: String,
        studyDate: String,
        dueDate: String,
        subjectId: String,
        title: String,
        details: String?,
        pageNumbers: String?,
        questionNumbers: String?,
        taskType: String = "HOMEWORK",
        pages: List<ProcessedPageResult> = emptyList(),
        isOfficial: Boolean = false
    ): Result<PublicationResult> = withContext(Dispatchers.IO) {
        val user = db.userDao().getUserSync()
        val gradeSubjects = SchoolHierarchy.getSubjectsForGrade(user?.gradeId ?: 10)
        val subject = gradeSubjects.find { it.id == subjectId }
            ?: DefaultSubjects.find { it.id == subjectId }
        val id = "hw_${System.currentTimeMillis()}"

        val localUrls = pages.map { it.file.absolutePath }
        val entity = HomeworkEntity(
            id = id,
            groupId = groupId,
            studyDate = studyDate,
            dueDate = dueDate,
            subjectId = subjectId,
            title = title,
            details = details,
            pageNumbers = pageNumbers,
            questionNumbers = questionNumbers,
            taskType = taskType,
            subjectName = subject?.name ?: subjectId,
            subjectIcon = subject?.icon ?: "📝",
            colorHex = subject?.colorHex ?: "#00E5FF",
            mediaUrlsJson = serializeStringList(localUrls),
            createdAt = System.currentTimeMillis(),
            syncStatus = "SYNCING",
            isOfficial = isOfficial,
            createdBy = user?.id.orEmpty()
        )
        db.homeworkDao().insertHomework(entity)

        val uploadedUrls = mutableListOf<String>()
        var anyUploadFailed = false

        for ((index, page) in pages.withIndex()) {
            var remoteUrl: String? = null
            try {
                if (page.file.exists() && page.file.length() > 0) {
                    val reqFile = page.file.asRequestBody("image/jpeg".toMediaTypeOrNull())
                    val part = MultipartBody.Part.createFormData("file", "hw_${index + 1}_${page.file.name}", reqFile)
                    val uploadRes = api.uploadMedia(part)
                    if (isConfirmedServerWrite(uploadRes.isSuccessful, uploadRes.body()?.success)) {
                        val body = uploadRes.body()!!
                        remoteUrl = body.url ?: body.relativeUrl?.let { rel ->
                            if (rel.startsWith("http")) rel else NetworkModule.resolveApiUrl(rel)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("TanweerRepository", "Upload failed for homework page $index: ${e.message}")
            }

            if (remoteUrl != null) {
                uploadedUrls.add(remoteUrl)
            } else {
                uploadedUrls.add(page.file.absolutePath)
                anyUploadFailed = true
            }
        }

        // If any image upload failed, NEVER send phone local paths to the server!
        if (anyUploadFailed) {
            val updatedEntity = entity.copy(
                mediaUrlsJson = serializeStringList(uploadedUrls),
                syncStatus = "FAILED"
            )
            db.homeworkDao().insertHomework(updatedEntity)
            return@withContext Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_hw_images_upload_partial,
                        "تعذر رفع بعض صور الواجب إلى الخادم. تم حفظ الواجب محلياً ويمكنك إعادة المحاولة لاحقاً."
                    )
                )
            )
        }

        try {
            val res = api.createHomework(
                CreateHomeworkRequest(
                    id = id,
                    groupId = groupId,
                    studyDate = studyDate,
                    dueDate = dueDate,
                    subjectId = subjectId,
                    title = title,
                    details = details,
                    pageNumbers = pageNumbers,
                    questionNumbers = questionNumbers,
                    taskType = taskType,
                    mediaUrls = uploadedUrls,
                    isOfficial = isOfficial
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val serverId = res.body()?.homeworkId ?: res.body()?.id
                val finalId = if (serverId != null && serverId != id) {
                    val updatedEntity = entity.copy(
                        id = serverId,
                        mediaUrlsJson = serializeStringList(uploadedUrls),
                        syncStatus = "SYNCED"
                    )
                    db.homeworkDao().replaceHomeworkId(id, updatedEntity)
                    serverId
                } else {
                    val updatedEntity = entity.copy(
                        mediaUrlsJson = serializeStringList(uploadedUrls),
                        syncStatus = "SYNCED"
                    )
                    db.homeworkDao().insertHomework(updatedEntity)
                    id
                }
                pages.forEach { try { it.file.delete() } catch (_: Exception) {} }
                Result.success(
                    PublicationResult(
                        finalId,
                        PublicationState.SYNCED,
                        AppLocaleManager.str(R.string.repo_hw_published_ok, "تم حفظ ونشر الواجب على الخادم بنجاح ✨")
                    )
                )
            } else {
                val updatedEntity = entity.copy(
                    mediaUrlsJson = serializeStringList(uploadedUrls),
                    syncStatus = "FAILED"
                )
                db.homeworkDao().insertHomework(updatedEntity)
                val body = res.body()
                val message = body?.error?.message ?: body?.message
                    ?: if (res.isSuccessful) {
                        AppLocaleManager.str(R.string.repo_hw_unconfirmed, "الخادم لم يؤكد حفظ الواجب (success=false)")
                    } else {
                        AppLocaleManager.str(R.string.repo_hw_send_http_err, "فشل إرسال الواجب للسيرفر (HTTP %1\$d)", res.code())
                    }
                Result.failure(Exception(message))
            }
        } catch (e: Exception) {
            val updatedEntity = entity.copy(
                mediaUrlsJson = serializeStringList(uploadedUrls),
                syncStatus = "PENDING"
            )
            db.homeworkDao().insertHomework(updatedEntity)
            val payload = JSONObject().apply {
                put("groupId", groupId)
                put("studyDate", studyDate)
                put("dueDate", dueDate)
                put("subjectId", subjectId)
                put("title", title)
                put("details", details ?: "")
                put("pageNumbers", pageNumbers ?: "")
                put("questionNumbers", questionNumbers ?: "")
                put("taskType", taskType)
                put("mediaUrls", serializeStringList(uploadedUrls))
                put("isOfficial", isOfficial)
            }.toString()
            val outboxItem = OutboxEntity(
                id = "ob_hwc_${id}_${java.util.UUID.randomUUID()}",
                entityType = "HOMEWORK_CREATE",
                entityId = id,
                operation = "CREATE",
                payloadJson = payload
            )
            db.outboxDao().insertOutbox(outboxItem)
            Result.success(
                PublicationResult(
                    id,
                    PublicationState.PENDING,
                    AppLocaleManager.str(R.string.repo_hw_queued_local, "تم حفظ الواجب محلياً بنجاح، وسيتم رفعه للخادم فور توفر الاتصال ⏳")
                )
            )
        }
    }

    suspend fun retrySyncHomework(homeworkId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val hw = db.homeworkDao().getHomeworkById(homeworkId)
            ?: return@withContext Result.failure(Exception(AppLocaleManager.str(R.string.repo_hw_not_found, "الواجب غير موجود")))
        db.homeworkDao().updateSyncStatus(homeworkId, "SYNCING")

        val currentUrls = parseStringListJson(hw.mediaUrlsJson)
        val finalRemoteUrls = mutableListOf<String>()
        var uploadFailed = false

        for (url in currentUrls) {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                finalRemoteUrls.add(url)
            } else {
                val file = java.io.File(url)
                if (file.exists() && file.length() > 0) {
                    try {
                        val reqFile = file.asRequestBody("image/jpeg".toMediaTypeOrNull())
                        val part = MultipartBody.Part.createFormData("file", "retry_hw_${file.name}", reqFile)
                        val uploadRes = api.uploadMedia(part)
                    if (isConfirmedServerWrite(uploadRes.isSuccessful, uploadRes.body()?.success)) {
                            val body = uploadRes.body()!!
                            val remoteUrl = body.url ?: body.relativeUrl?.let { rel ->
                                if (rel.startsWith("http")) rel else NetworkModule.resolveApiUrl(rel)
                            }
                            if (remoteUrl != null) {
                                finalRemoteUrls.add(remoteUrl)
                            } else {
                                uploadFailed = true
                                finalRemoteUrls.add(url)
                            }
                        } else {
                            uploadFailed = true
                            finalRemoteUrls.add(url)
                        }
                    } catch (e: Exception) {
                        Log.e("TanweerRepository", "Retry hw upload failed for ${file.name}", e)
                        uploadFailed = true
                        finalRemoteUrls.add(url)
                    }
                } else {
                    uploadFailed = true
                    finalRemoteUrls.add(url)
                }
            }
        }

        db.homeworkDao().insertHomework(
            hw.copy(
                mediaUrlsJson = serializeStringList(finalRemoteUrls),
                syncStatus = if (uploadFailed) "FAILED" else "SYNCING"
            )
        )

        if (uploadFailed) {
            return@withContext Result.failure(
                Exception(
                    AppLocaleManager.str(
                        R.string.repo_hw_images_retry_err,
                        "تعذر رفع بعض صور الواجب. تأكد من اتصال الإنترنت وحاول مجدداً."
                    )
                )
            )
        }

        try {
            val res = api.createHomework(
                CreateHomeworkRequest(
                    id = hw.id,
                    groupId = hw.groupId,
                    studyDate = hw.studyDate,
                    dueDate = hw.dueDate,
                    subjectId = hw.subjectId,
                    title = hw.title,
                    details = hw.details,
                    pageNumbers = hw.pageNumbers,
                    questionNumbers = hw.questionNumbers,
                    taskType = hw.taskType,
                    mediaUrls = finalRemoteUrls,
                    isOfficial = hw.isOfficial
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val serverId = res.body()?.homeworkId ?: res.body()?.id
                if (serverId != null && serverId != hw.id) {
                    val updated = hw.copy(
                        id = serverId,
                        mediaUrlsJson = serializeStringList(finalRemoteUrls),
                        syncStatus = "SYNCED"
                    )
                    db.homeworkDao().replaceHomeworkId(hw.id, updated)
                    db.outboxDao().updateEntityId(hw.id, serverId)
                } else {
                    db.homeworkDao().insertHomework(
                        hw.copy(
                            mediaUrlsJson = serializeStringList(finalRemoteUrls),
                            syncStatus = "SYNCED"
                        )
                    )
                }
                for (url in currentUrls) {
                    if (!url.startsWith("http")) {
                        try { java.io.File(url).delete() } catch (_: Exception) {}
                    }
                }
                Result.success(Unit)
            } else {
                val statusCode = res.code()
                val responseBody = res.body()
                val message = responseBody?.message ?: when {
                    res.isSuccessful -> AppLocaleManager.str(R.string.repo_publish_unconfirmed, "الخادم لم يؤكد الحفظ (success=false)")
                    statusCode in listOf(401, 403) -> AppLocaleManager.str(R.string.repo_publish_forbidden, "لا تملك صلاحية النشر (HTTP %1\$d)", statusCode)
                    else -> AppLocaleManager.str(R.string.repo_publish_rejected, "رفض الخادم النشر (HTTP %1\$d)", statusCode)
                }
                db.homeworkDao().updateSyncStatus(
                    homeworkId,
                    if (isRetryableHttpStatus(statusCode)) "PENDING" else "FAILED"
                )
                if (isRetryableHttpStatus(statusCode)) {
                    Result.failure(Exception(message))
                } else {
                    Result.failure(PermanentHttpFailureException(statusCode, message))
                }
            }
        } catch (e: Exception) {
            db.homeworkDao().updateSyncStatus(homeworkId, "FAILED")
            Result.failure(e)
        }
    }

    suspend fun toggleHomeworkCompletion(homeworkId: String, currentStatus: Boolean): HomeworkToggleResult = withContext(Dispatchers.IO) {
        val currentUserId = db.userDao().getUserSync()?.id ?: "local_user"
        val targetStatus = !currentStatus
        if (currentStatus) {
            db.homeworkDao().deleteCompletion(homeworkId, currentUserId)
        } else {
            db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = homeworkId, userId = currentUserId))
        }

        // Check if homework is still locally pending sync to server
        val hw = db.homeworkDao().getHomeworkById(homeworkId)
        val isNotSyncedYet = hw != null && hw.syncStatus != "SYNCED"
        if (isNotSyncedYet) {
            // Queue toggle in Outbox for when homework creation completes
            val outboxItem = OutboxEntity(
                id = "ob_hwt_${homeworkId}_${java.util.UUID.randomUUID()}",
                entityType = "HOMEWORK_TOGGLE",
                entityId = homeworkId,
                operation = "UPDATE",
                payloadJson = "{\"isCompleted\": $targetStatus}"
            )
            db.outboxDao().insertOutbox(outboxItem)
            return@withContext HomeworkToggleResult.QueuedOffline(
                targetStatus,
                AppLocaleManager.str(R.string.repo_hw_toggle_queued_sync, "تم حفظ حالة الواجب محلياً (بانتظار مزامنة الواجب مع السيرفر) ⏳")
            )
        }

        try {
            val res = api.toggleHomework(homeworkId, ToggleCompletionRequest(isCompleted = targetStatus))
            val responseBody = res.body()
            if (res.isSuccessful && responseBody?.success == true) {
                db.outboxDao().deleteByEntityId(homeworkId)
                HomeworkToggleResult.SyncedWithServer(targetStatus)
            } else if (res.isSuccessful) {
                if (currentStatus) {
                    db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = homeworkId, userId = currentUserId))
                } else {
                    db.homeworkDao().deleteCompletion(homeworkId, currentUserId)
                }
                HomeworkToggleResult.Failed(
                    currentStatus,
                    responseBody?.message
                        ?: AppLocaleManager.str(R.string.repo_hw_toggle_unconfirmed, "الخادم لم يؤكد تغيير حالة الواجب (success=false)")
                )
            } else if (res.code() in listOf(400, 401, 403, 409, 422)) {
                // Permanent client/authorization rejection: restore the previous local state.
                if (currentStatus) {
                    db.homeworkDao().insertCompletion(HomeworkCompletionEntity(homeworkId = homeworkId, userId = currentUserId))
                } else {
                    db.homeworkDao().deleteCompletion(homeworkId, currentUserId)
                }
                HomeworkToggleResult.Failed(
                    currentStatus,
                    responseBody?.message
                        ?: AppLocaleManager.str(R.string.repo_hw_toggle_rejected, "رفض الخادم تغيير حالة الواجب (HTTP %1\$d)", res.code())
                )
            } else if (res.code() == 404) {
                // If 404 on server, preserve local user action and queue Outbox retry
                val outboxItem = OutboxEntity(
                    id = "ob_hwt_${homeworkId}_${java.util.UUID.randomUUID()}",
                    entityType = "HOMEWORK_TOGGLE",
                    entityId = homeworkId,
                    operation = "UPDATE",
                    payloadJson = "{\"isCompleted\": $targetStatus}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                HomeworkToggleResult.QueuedOffline(
                    targetStatus,
                    AppLocaleManager.str(R.string.repo_hw_toggle_local_queued, "تم حفظ الحالة محلياً، بانتظار تأكيد السيرفر 🟡")
                )
            } else {
                // Server temporary error -> queue for background retry
                val outboxItem = OutboxEntity(
                    id = "ob_hwt_${homeworkId}_${java.util.UUID.randomUUID()}",
                    entityType = "HOMEWORK_TOGGLE",
                    entityId = homeworkId,
                    operation = "UPDATE",
                    payloadJson = "{\"isCompleted\": $targetStatus}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                HomeworkToggleResult.QueuedOffline(targetStatus)
            }
        } catch (e: Exception) {
            // Offline or network exception -> queue for background retry
            val outboxItem = OutboxEntity(
                id = "ob_hwt_${homeworkId}_${java.util.UUID.randomUUID()}",
                entityType = "HOMEWORK_TOGGLE",
                entityId = homeworkId,
                operation = "UPDATE",
                payloadJson = "{\"isCompleted\": $targetStatus}"
            )
            db.outboxDao().insertOutbox(outboxItem)
            HomeworkToggleResult.QueuedOffline(targetStatus)
        }
    }

    suspend fun addExam(
        groupId: String,
        examDate: String,
        subjectId: String,
        title: String,
        requiredChapters: String?,
        notes: String?,
        examType: String = "MONTHLY",
        isOfficial: Boolean = false
    ): Result<ExamAddResult> = withContext(Dispatchers.IO) {
        examMutationMutex.lock()
        try {
        val user = db.userDao().getUserSync()
        val gradeSubjects = SchoolHierarchy.getSubjectsForGrade(user?.gradeId ?: 10)
        val subject = gradeSubjects.find { it.id == subjectId }
            ?: DefaultSubjects.find { it.id == subjectId }
        val id = "exm_${System.currentTimeMillis()}"
        val entity = ExamEntity(
            id = id,
            groupId = groupId,
            examDate = examDate,
            subjectId = subjectId,
            title = title,
            requiredChapters = requiredChapters,
            notes = notes,
            subjectName = subject?.name ?: subjectId,
            subjectIcon = subject?.icon ?: "🔴",
            colorHex = subject?.colorHex ?: "#FF3366",
            examType = examType,
            syncStatus = "SYNCING",
            isOfficial = isOfficial,
            createdBy = user?.id.orEmpty()
        )
        db.examDao().insertExam(entity)

        try {
            val res = api.createExam(
                CreateExamRequest(
                    id = id,
                    groupId = groupId,
                    examDate = examDate,
                    subjectId = subjectId,
                    title = title,
                    requiredChapters = requiredChapters,
                    notes = notes,
                    examType = examType,
                    isOfficial = isOfficial,
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val serverId = res.body()?.examId ?: res.body()?.id
                if (serverId != null && serverId != id) {
                    val updatedEntity = entity.copy(id = serverId, syncStatus = "SYNCED")
                    db.examDao().replaceExamId(id, updatedEntity)
                    db.outboxDao().updateEntityId(id, serverId)
                    Result.success(ExamAddResult.Synced(serverId))
                } else {
                    db.examDao().updateSyncStatus(id, "SYNCED")
                    Result.success(ExamAddResult.Synced(id))
                }
            } else if (!isRetryableHttpStatus(res.code())) {
                val body = res.body()
                val message = body?.error?.message ?: body?.message ?: if (res.isSuccessful) {
                    "الخادم لم يؤكد حفظ الاختبار (success=false)"
                } else if (res.code() in listOf(401, 403)) {
                    "لا تملك صلاحية حفظ هذا الاختبار (HTTP ${res.code()})"
                } else {
                    "رفض الخادم حفظ هذا الاختبار بسبب بيانات غير مقبولة (HTTP ${res.code()})"
                }
                val failedAt = System.currentTimeMillis()
                db.withTransaction {
                    db.examDao().updateSyncStatus(id, "FAILED")
                    db.outboxDao().insertOutbox(
                        OutboxEntity(
                            id = "ob_exc_${id}_rejected_${java.util.UUID.randomUUID()}",
                            entityType = "EXAM_CREATE",
                            entityId = id,
                            operation = "CREATE",
                            payloadJson = buildExamCreatePayload(entity),
                            attempts = 1,
                            createdAt = failedAt,
                            lastAttemptAt = failedAt,
                            error = message,
                            status = "FAILED"
                        )
                    )
                }
                Result.failure(Exception(message))
            } else {
                val examJson = try {
                    org.json.JSONObject().apply {
                        put("id", id)
                        put("groupId", groupId)
                        put("examDate", examDate)
                        put("subjectId", subjectId)
                        put("title", title)
                        put("requiredChapters", requiredChapters)
                        put("notes", notes)
                        put("examType", examType)
                        put("isOfficial", isOfficial)
                    }.toString()
                } catch (_: Exception) { "{}" }
                val outboxItem = OutboxEntity(
                    id = "ob_exc_${id}_${java.util.UUID.randomUUID()}",
                    entityType = "EXAM_CREATE",
                    entityId = id,
                    operation = "CREATE",
                    payloadJson = examJson
                )
                db.outboxDao().insertOutbox(outboxItem)
                db.examDao().updateSyncStatus(id, "PENDING")
                Result.success(ExamAddResult.QueuedOffline(id))
            }
        } catch (e: Exception) {
            // Queue in Outbox for offline synchronization with full metadata
            val examJson = try {
                org.json.JSONObject().apply {
                    put("id", id)
                    put("groupId", groupId)
                    put("examDate", examDate)
                    put("subjectId", subjectId)
                    put("title", title)
                    put("requiredChapters", requiredChapters)
                    put("notes", notes)
                    put("examType", examType)
                    put("isOfficial", isOfficial)
                }.toString()
            } catch (_: Exception) { "{}" }
            val outboxItem = OutboxEntity(
                id = "ob_exc_${id}_${java.util.UUID.randomUUID()}",
                entityType = "EXAM_CREATE",
                entityId = id,
                operation = "CREATE",
                payloadJson = examJson
            )
            db.outboxDao().insertOutbox(outboxItem)
            db.examDao().updateSyncStatus(id, "PENDING")
            Result.success(ExamAddResult.QueuedOffline(id))
        }
        } finally {
            examMutationMutex.unlock()
        }
    }

    suspend fun retryFailedExam(examId: String): Result<Unit> = withContext(Dispatchers.IO) {
        examMutationMutex.lock()
        try {
            val exam = db.examDao().getExamById(examId)
                ?: return@withContext Result.failure(IllegalStateException("الاختبار المحلي غير موجود"))
            if (exam.syncStatus != "FAILED") {
                return@withContext Result.failure(IllegalStateException("لا يمكن إعادة المحاولة إلا لاختبار فاشل"))
            }

            val activeMutation = db.outboxDao().getActiveExamCreateMutation(examId)
            if (activeMutation != null) {
                return@withContext Result.failure(IllegalStateException("توجد عملية إرسال نشطة لهذا الاختبار؛ انتظر اكتمالها"))
            }

            db.withTransaction {
                val latestExam = db.examDao().getExamById(examId)
                    ?: throw IllegalStateException("الاختبار المحلي غير موجود")
                if (latestExam.syncStatus != "FAILED") {
                    throw IllegalStateException("تغيرت حالة الاختبار؛ حدّث القائمة ثم أعد المحاولة")
                }

                val activeMutation = db.outboxDao().getActiveExamCreateMutation(examId)
                if (activeMutation != null) {
                    throw IllegalStateException("توجد عملية إرسال نشطة لهذا الاختبار؛ انتظر اكتمالها")
                }
                val latestMutation = db.outboxDao().getExamCreateMutation(examId)
                if (latestMutation == null) {
                    val now = System.currentTimeMillis()
                    db.outboxDao().insertOutbox(
                        OutboxEntity(
                            id = "ob_exc_${examId}_retry_${java.util.UUID.randomUUID()}",
                            entityType = "EXAM_CREATE",
                            entityId = examId,
                            operation = "CREATE",
                            payloadJson = buildExamCreatePayload(latestExam),
                            attempts = 1,
                            createdAt = now,
                            lastAttemptAt = now,
                            error = "إعادة محاولة يدوية لسجل فشل سابق",
                            status = "FAILED"
                        )
                    )
                } else if (latestMutation.status != "FAILED") {
                    throw IllegalStateException("توجد عملية إرسال نشطة لهذا الاختبار؛ انتظر اكتمالها")
                }
            }

            val requeued = mutationQueue.retryFailedExamCreate(examId)
            if (requeued <= 0) {
                return@withContext Result.failure(IllegalStateException("تعذر إعادة إدراج الاختبار في قائمة الإرسال"))
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            examMutationMutex.unlock()
        }
    }

    suspend fun discardFailedExam(examId: String): Result<Unit> = withContext(Dispatchers.IO) {
        examMutationMutex.lock()
        try {
            val discarded = db.withTransaction {
                val exam = db.examDao().getExamById(examId) ?: return@withTransaction false
                if (exam.syncStatus != "FAILED") return@withTransaction false

                val activeMutation = db.outboxDao().getActiveExamCreateMutation(examId)
                if (activeMutation != null) {
                    return@withTransaction false
                }

                db.outboxDao().deleteFailedExamCreate(examId)
                db.examDao().deleteExamById(examId)
                true
            }
            if (discarded) Result.success(Unit)
            else Result.failure(IllegalStateException("لم يُحذف السجل: حالته لم تعد فاشلة أو أن الإرسال ما زال نشطاً"))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            examMutationMutex.unlock()
        }
    }
    suspend fun toggleExamCompletion(examId: String, targetStatus: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        examMutationMutex.lock()
        try {
            val pendingDelete = db.outboxDao().getPendingMutation(examId, "EXAM_DELETE")
            if (pendingDelete != null) {
                return@withContext Result.failure(Exception("لا يمكن تغيير حالة اختبار قيد الحذف"))
            }

            val exam = db.examDao().getExamById(examId)
                ?: return@withContext Result.failure(Exception("الاختبار غير موجود"))
            if (exam.syncStatus == "DELETE_PENDING") {
                return@withContext Result.failure(Exception("طلب حذف هذا الاختبار قيد المزامنة"))
            }

            val pendingToggle = db.outboxDao().getPendingMutation(examId, "EXAM_TOGGLE")
            val mustQueue = exam.syncStatus != "SYNCED" || pendingToggle != null
            db.examDao().updateExamCompletion(examId, targetStatus)

            if (mustQueue) {
                val outboxItem = OutboxEntity(
                    id = "ob_examt_${examId}_${java.util.UUID.randomUUID()}",
                    entityType = "EXAM_TOGGLE",
                    entityId = examId,
                    operation = "UPDATE",
                    payloadJson = "{\"isCompleted\": $targetStatus}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                return@withContext Result.success(targetStatus)
            }

            try {
                val res = api.toggleExamCompletion(examId, ToggleCompletionRequest(isCompleted = targetStatus))
                val responseBody = res.body()
                if (res.isSuccessful && responseBody?.success == true) {
                    db.outboxDao().deleteByEntityIdAndType(examId, "EXAM_TOGGLE")
                    val serverCompleted = responseBody.isCompleted ?: targetStatus
                    db.examDao().updateExamCompletion(examId, serverCompleted)
                    Result.success(serverCompleted)
                } else if (res.isSuccessful) {
                    db.examDao().updateExamCompletion(examId, !targetStatus)
                    Result.failure(
                        Exception(responseBody?.message
                            ?: "الخادم لم يؤكد تغيير حالة الاختبار (success=false)")
                    )
                } else if (res.code() in listOf(400, 401, 403, 409, 422)) {
                    // Rollback on permanent client/authorization rejection.
                    db.examDao().updateExamCompletion(examId, !targetStatus)
                    Result.failure(
                        Exception(responseBody?.message
                            ?: "رفض الخادم تغيير حالة الاختبار (HTTP ${res.code()})")
                    )
                } else {
                    val outboxItem = OutboxEntity(
                        id = "ob_examt_${examId}_${java.util.UUID.randomUUID()}",
                        entityType = "EXAM_TOGGLE",
                        entityId = examId,
                        operation = "UPDATE",
                        payloadJson = "{\"isCompleted\": $targetStatus}"
                    )
                    db.outboxDao().insertOutbox(outboxItem)
                    Result.success(targetStatus)
                }
            } catch (_: Exception) {
                // Network failure: retain the desired state for reliable retry.
                val outboxItem = OutboxEntity(
                    id = "ob_examt_${examId}_${java.util.UUID.randomUUID()}",
                    entityType = "EXAM_TOGGLE",
                    entityId = examId,
                    operation = "UPDATE",
                    payloadJson = "{\"isCompleted\": $targetStatus}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                Result.success(targetStatus)
            }
        } finally {
            examMutationMutex.unlock()
        }
    }

    suspend fun addEvent(
        groupId: String,
        eventDate: String,
        title: String,
        timeStr: String?,
        category: String,
        description: String?,
        location: String? = null
    ): Result<EventAddResult> = withContext(Dispatchers.IO) {
        val id = "evt_${System.currentTimeMillis()}"
        val creatorId = db.userDao().getUserSync()?.id?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalStateException("تعذر تحديد حساب منشئ الفعالية"))
        val entity = EventEntity(
            id = id,
            groupId = groupId,
            eventDate = eventDate,
            timeStr = timeStr,
            title = title,
            description = description,
            category = category,
            location = location,
            createdAt = System.currentTimeMillis(),
            createdBy = creatorId,
            syncStatus = "SYNCING",
            sourceName = if (groupId == "all") "إدارة المدرسة" else null,
            isOfficial = groupId == "all" && category.equals("ANNOUNCEMENT", ignoreCase = true)
        )
        db.eventDao().insertEvent(entity)

        try {
            val res = api.createEvent(
                CreateEventRequest(
                    id = id,
                    groupId = groupId,
                    eventDate = eventDate,
                    timeStr = timeStr,
                    title = title,
                    description = description,
                    category = category,
                    location = location
                )
            )
            if (isConfirmedServerWrite(res.isSuccessful, res.body()?.success)) {
                val serverId = res.body()?.eventId ?: res.body()?.id
                if (serverId != null && serverId != id) {
                    val updatedEntity = entity.copy(id = serverId, syncStatus = "SYNCED")
                    db.eventDao().replaceEventId(id, updatedEntity)
                    db.outboxDao().updateEntityId(id, serverId)
                    Result.success(EventAddResult.Synced(serverId))
                } else {
                    db.eventDao().updateSyncStatus(id, "SYNCED")
                    Result.success(EventAddResult.Synced(id))
                }
            } else if (!isRetryableHttpStatus(res.code())) {
                if (groupId == "all" && category.equals("ANNOUNCEMENT", ignoreCase = true)) {
                    db.eventDao().deleteEventById(id)
                } else {
                    db.eventDao().updateSyncStatus(id, "FAILED")
                }
                val body = res.body()
                val message = body?.error?.message ?: body?.message ?: if (res.isSuccessful) {
                    "الخادم لم يؤكد نشر الفعالية (success=false)"
                } else if (res.code() in listOf(401, 403)) {
                    "لا تملك صلاحية نشر هذه الفعالية (HTTP ${res.code()})"
                } else {
                    "رفض الخادم إنشاء الفعالية بسبب بيانات غير مقبولة (HTTP ${res.code()})"
                }
                Result.failure(Exception(message))
            } else if (groupId == "all" && category.equals("ANNOUNCEMENT", ignoreCase = true)) {
                db.eventDao().deleteEventById(id)
                Result.failure(Exception("يلزم الاتصال بالإنترنت لنشر التعميم الرسمي. لم يتم تسجيله كمنشور ناجح."))
            } else {
                val outboxItem = OutboxEntity(
                    id = "ob_evc_${id}_${java.util.UUID.randomUUID()}",
                    entityType = "EVENT_CREATE",
                    entityId = id,
                    operation = "CREATE",
                    payloadJson = "{}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                db.eventDao().updateSyncStatus(id, "PENDING")
                Result.success(EventAddResult.QueuedOffline(id))
            }
        } catch (e: Exception) {
            if (groupId == "all" && category.equals("ANNOUNCEMENT", ignoreCase = true)) {
                db.eventDao().deleteEventById(id)
                Result.failure(Exception("تعذر نشر التعميم دون الاتصال بالخادم. لم يُحفظ محلياً كمنشور ناجح. تحقق من الإنترنت وحاول مجدداً."))
            } else {
                // Queue ordinary local events for later synchronization.
                val outboxItem = OutboxEntity(
                    id = "ob_evc_${id}_${java.util.UUID.randomUUID()}",
                    entityType = "EVENT_CREATE",
                    entityId = id,
                    operation = "CREATE",
                    payloadJson = "{}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                db.eventDao().updateSyncStatus(id, "PENDING")
                Result.success(EventAddResult.QueuedOffline(id))
            }
        }
    }

    suspend fun updateEvent(
        eventId: String,
        eventDate: String,
        timeStr: String?,
        title: String,
        description: String?,
        location: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
        val existing = db.eventDao().getEventById(eventId)
            ?: return@withContext Result.failure(IllegalArgumentException("الفعالية غير موجودة في الأرشيف المحلي"))

        if (currentUserId.isBlank() || existing.createdBy.isBlank() || existing.createdBy != currentUserId) {
            return@withContext Result.failure(SecurityException("لا تملك صلاحية تعديل هذه الفعالية"))
        }
        if (!existing.syncStatus.equals("SYNCED", ignoreCase = true)) {
            return@withContext Result.failure(IllegalStateException("لا يمكن تعديل فعالية لم يؤكد الخادم حفظها بعد"))
        }
        if (eventDate.isBlank() || title.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("عنوان الفعالية وتاريخها مطلوبان"))
        }

        if (existing.category.equals("HOLIDAY", ignoreCase = true) && description.isNullOrBlank()) {
            return@withContext Result.failure(IllegalArgumentException("سبب الإجازة مطلوب ولا يمكن مسحه"))
        }

        try {
            val response = api.updateEvent(
                eventId,
                UpdateEventRequest(
                    eventDate = eventDate.trim(),
                    timeStr = timeStr?.trim().orEmpty(),
                    title = title.trim(),
                    description = description?.trim().orEmpty(),
                    location = location?.trim().orEmpty()
                )
            )
            val body = response.body()
            if (isConfirmedServerWrite(response.isSuccessful, body?.success)) {
                db.eventDao().insertEvent(
                    existing.copy(
                        eventDate = eventDate.trim(),
                        timeStr = timeStr?.trim()?.takeIf { it.isNotEmpty() },
                        title = title.trim(),
                        description = description?.trim()?.takeIf { it.isNotEmpty() },
                        location = location?.trim()?.takeIf { it.isNotEmpty() },
                        syncStatus = "SYNCED"
                    )
                )
                Result.success(Unit)
            } else {
                Result.failure(Exception(body?.error?.message ?: body?.message ?: "رفض الخادم تحديث الفعالية (HTTP ${response.code()})"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(Exception(error.localizedMessage ?: "تعذر الاتصال بالخادم لتحديث الفعالية"))
        }
    }

    suspend fun deleteEvent(eventId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val currentUserId = db.userDao().getUserSync()?.id.orEmpty()
        val existing = db.eventDao().getEventById(eventId)
            ?: return@withContext Result.failure(IllegalArgumentException("الفعالية غير موجودة في الأرشيف المحلي"))

        if (currentUserId.isBlank() || existing.createdBy.isBlank() || existing.createdBy != currentUserId) {
            return@withContext Result.failure(SecurityException("لا تملك صلاحية حذف هذه الفعالية"))
        }
        if (!existing.syncStatus.equals("SYNCED", ignoreCase = true)) {
            return@withContext Result.failure(IllegalStateException("لا يمكن حذف فعالية لم يؤكد الخادم حفظها بعد"))
        }

        try {
            val response = api.deleteEvent(eventId)
            val body = response.body()
            if (isConfirmedServerWrite(response.isSuccessful, body?.success)) {
                db.eventDao().deleteEventById(eventId)
                Result.success(Unit)
            } else {
                Result.failure(Exception(body?.error?.message ?: body?.message ?: "رفض الخادم حذف الفعالية (HTTP ${response.code()})"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(Exception(error.localizedMessage ?: "تعذر الاتصال بالخادم لحذف الفعالية"))
        }
    }
    suspend fun dismissSchoolAnnouncement(eventId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val response = api.dismissSchoolAnnouncement(eventId)
            val body = response.body()
            if (response.isSuccessful && body?.success == true) {
                // Remove only this local copy after the server confirms the account-scoped dismissal.
                db.eventDao().deleteEventById(eventId)
                Result.success(Unit)
            } else {
                Result.failure(Exception(body?.error?.message ?: body?.message ?: "تعذر إخفاء التعميم من حسابك"))
            }
        } catch (error: Exception) {
            Result.failure(Exception(error.localizedMessage ?: "تعذر الاتصال بالخادم لإخفاء التعميم"))
        }
    }
    suspend fun createHoliday(
        groupId: String,
        eventDate: String,
        title: String,
        reason: String,
        isSchoolWide: Boolean
    ): Result<EventAddResult> {
        val targetGroupId = if (isSchoolWide) "all" else groupId
        return addEvent(
            groupId = targetGroupId,
            eventDate = eventDate,
            title = title,
            timeStr = null,
            category = "HOLIDAY",
            description = reason,
            location = if (isSchoolWide) "كامل المدرسة" else "الشعبة"
        )
    }

    suspend fun checkAndApplyDataGeneration(context: android.content.Context, serverGeneration: String?): Boolean = withContext(Dispatchers.IO) {
        if (serverGeneration.isNullOrBlank()) return@withContext false

        val prefs = context.getSharedPreferences("tanweer_prefs", android.content.Context.MODE_PRIVATE)
        val accountId = db.userDao().getUserSync()?.id?.takeIf { it.isNotBlank() } ?: "anonymous"
        val serverScope = NetworkModule.apiBaseUrl.trim().trimEnd('/').lowercase(java.util.Locale.ROOT)
        val markerKey = "data_generation|$serverScope|$accountId"
        val previousGeneration = prefs.getString(markerKey, null)

        if (previousGeneration.isNullOrBlank()) {
            // Older installations have no reliable baseline; initializing is non-destructive.
            prefs.edit().putString(markerKey, serverGeneration).commit()
            Log.i("TanweerRepo", "Initialized data-generation marker for account $accountId at $serverScope")
            return@withContext false
        }

        if (!DataGenerationPolicy.hasChanged(previousGeneration, serverGeneration)) {
            return@withContext false
        }

        Log.w("TanweerRepository", "Server generation changed; forcing a local account reset.")
        logout(
            context = context,
            revokeServerSession = false,
            preservedGenerationMarker = markerKey,
            wipeAllPrivateFiles = true
        )
        if (!prefs.edit().putString(markerKey, serverGeneration).commit()) {
            Log.e("TanweerRepository", "Local data was cleared but the new generation marker could not be persisted")
        }
        true
    }

    suspend fun syncIssueDetails(issueId: String): SyncResult = withContext(Dispatchers.IO) {
        issueDataMutex.withLock { syncIssueDetailsLocked(issueId) }
    }

    /**
     * Must only be called while IssueDataSyncCoordinator.mutex is held.
     */
    private suspend fun syncIssueDetailsLocked(issueId: String): SyncResult {
        return when (val refresh = IssueDataSyncCoordinator.refreshIssueDetailsLocked(db, api, issueId)) {
            is IssueDetailsRefreshResult.Success -> SyncResult.Success(refresh.commentsCount)
            is IssueDetailsRefreshResult.InvalidSnapshot -> SyncResult.Error(refresh.message)
            IssueDetailsRefreshResult.Offline -> SyncResult.Offline(AppLocaleManager.str(R.string.repo_offline_issue_details, "أوفلاين: تفاصيل الاستفسار"))
        }
    }

    suspend fun addIssueComment(issueId: String, comment: String): Result<CommentAddResult> =
        withContext(Dispatchers.IO) {
            issueDataMutex.withLock {
                val user = db.userDao().getUserSync()
                    ?: return@withLock Result.failure(Exception(AppLocaleManager.str(R.string.repo_not_signed_in, "غير مسجل")))
                val commentId = "cmt_" + System.currentTimeMillis()
                val entity = IssueCommentEntity(
                    id = commentId,
                    issueId = issueId,
                    userId = user.id,
                    authorName = user.fullName,
                    comment = comment,
                    isBestAnswer = false,
                    createdAt = System.currentTimeMillis(),
                    syncStatus = "SYNCING"
                )
                db.issueDao().insertComment(entity)

                try {
                    val res = api.addIssueComment(issueId, AddCommentRequest(id = commentId, comment = comment))
                    val responseBody = res.body()
                    if (res.isSuccessful && responseBody?.success == true) {
                        db.withTransaction {
                            db.issueDao().confirmCommentSync(
                                commentId,
                                responseBody.isTeacherAnswer == true
                            )
                            db.issueDao().markIssueInDiscussion(issueId)
                            db.issueDao().reconcileIssueCommentsCount(issueId)
                        }
                        // The POST ACK is authoritative. A follow-up GET refreshes all
                        // details when available but cannot turn a confirmed write into failure.
                        syncIssueDetailsLocked(issueId)
                        Result.success(CommentAddResult.Synced())
                    } else if (res.isSuccessful) {
                        db.issueDao().updateCommentSyncStatus(commentId, "FAILED")
                        Result.failure(
                            Exception(responseBody?.message
                                ?: AppLocaleManager.str(R.string.repo_comment_unconfirmed, "الخادم لم يؤكد حفظ التعليق (success=false)"))
                        )
                    } else if (res.code() in listOf(400, 401, 403, 404, 409, 422)) {
                        db.issueDao().updateCommentSyncStatus(commentId, "FAILED")
                        Result.failure(Exception(responseBody?.message
                            ?: AppLocaleManager.str(R.string.repo_comment_rejected, "رفض الخادم حفظ التعليق (HTTP %1\$d)", res.code())))
                    } else {
                        val outboxItem = OutboxEntity(
                            id = "ob_com_" + commentId + "_" + java.util.UUID.randomUUID(),
                            entityType = "ISSUE_COMMENT_CREATE",
                            entityId = commentId,
                            operation = "CREATE",
                            payloadJson = JSONObject().put("issueId", issueId).put("comment", comment).toString()
                        )
                        db.outboxDao().insertOutbox(outboxItem)
                        db.issueDao().updateCommentSyncStatus(commentId, "PENDING")
                        Result.success(CommentAddResult.QueuedOffline())
                    }
                } catch (e: Exception) {
                    val outboxItem = OutboxEntity(
                        id = "ob_com_" + commentId + "_" + java.util.UUID.randomUUID(),
                        entityType = "ISSUE_COMMENT_CREATE",
                        entityId = commentId,
                        operation = "CREATE",
                        payloadJson = JSONObject().put("issueId", issueId).put("comment", comment).toString()
                    )
                    db.outboxDao().insertOutbox(outboxItem)
                    db.issueDao().updateCommentSyncStatus(commentId, "PENDING")
                    Result.success(CommentAddResult.QueuedOffline())
                }
            }
        }

    /**
     * Hides an owner's issue locally and persists a server DELETE operation.
     * Room data is retained until the server acknowledges deletion; a permanent
     * authorization/validation rejection restores the row through the queue.
     */
    suspend fun queueDeleteIssue(issueId: String): Result<Unit> = withContext(Dispatchers.IO) {
        issueDataMutex.withLock {
            val user = db.userDao().getUserSync()
                ?: return@withLock Result.failure(IllegalStateException(AppLocaleManager.str(R.string.repo_login_required, "يجب تسجيل الدخول أولاً")))
            val issue = db.issueDao().getIssueSync(issueId)
                ?: return@withLock Result.success(Unit)
            if (issue.createdByUserId.isBlank() || issue.createdByUserId != user.id) {
                return@withLock Result.failure(SecurityException(AppLocaleManager.str(R.string.repo_issue_delete_forbidden, "لا يمكنك حذف استفسار لا تملكه")))
            }

            val operationId = "ob_issue_delete_$issueId"
            db.withTransaction {
                val existing = db.outboxDao().getOutboxItemById(operationId)
                val pendingCreate = db.outboxDao().getIssueCreateMutation(issueId)
                if (pendingCreate?.status == "FAILED") {
                    db.outboxDao().requeueFailedIssueCreate(issueId)
                }
                if (existing == null) {
                    db.outboxDao().insertOutbox(
                        OutboxEntity(
                            id = operationId,
                            entityType = "ISSUE_DELETE",
                            entityId = issueId,
                            operation = "DELETE",
                            payloadJson = JSONObject().put("issueId", issueId).put("groupId", issue.groupId).toString()
                        )
                    )
                } else if (existing.status == "FAILED") {
                    db.outboxDao().updateOutboxStatus(operationId, status = "PENDING", now = System.currentTimeMillis(), error = null)
                }
                db.issueDao().updateIssueSyncStatus(issueId, "DELETE_PENDING")
            }
            mutationQueue.triggerDrain()
            Result.success(Unit)
        }
    }

    suspend fun retrySyncIssueComment(
        issueId: String,
        commentId: String,
        commentText: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        issueDataMutex.withLock {
            db.issueDao().updateCommentSyncStatus(commentId, "SYNCING")
            try {
                val res = api.addIssueComment(issueId, AddCommentRequest(id = commentId, comment = commentText))
                val body = res.body()
                if (res.isSuccessful && body?.success == true) {
                    db.withTransaction {
                        db.issueDao().confirmCommentSync(commentId, body.isTeacherAnswer == true)
                        db.issueDao().markIssueInDiscussion(issueId)
                        db.issueDao().reconcileIssueCommentsCount(issueId)
                    }
                    syncIssueDetailsLocked(issueId)
                    Result.success(Unit)
                } else {
                    db.issueDao().updateCommentSyncStatus(commentId, "FAILED")
                    Result.failure(
                        Exception(body?.error?.message ?: body?.message
                            ?: if (res.isSuccessful) AppLocaleManager.str(R.string.repo_comment_unconfirmed, "الخادم لم يؤكد حفظ التعليق (success=false)")
                            else AppLocaleManager.str(R.string.repo_comment_send_failed, "فشل إرسال التعليق (HTTP %1\$d)", res.code()))
                    )
                }
            } catch (e: Exception) {
                db.issueDao().updateCommentSyncStatus(commentId, "FAILED")
                Result.failure(e)
            }
        }
    }

    suspend fun markBestAnswer(issueId: String, commentId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            issueDataMutex.withLock {
                val existingIssue = db.issueDao().getIssueSync(issueId)
                val prevBestCommentId = existingIssue?.bestCommentId
                val prevStatus = existingIssue?.status ?: "OPEN"
                val prevSyncStatus = existingIssue?.syncStatus ?: "SYNCED"

                db.withTransaction {
                    db.issueDao().setBestAnswer(issueId, commentId)
                    db.issueDao().markIssueSolved(issueId, commentId)
                }
                try {
                    val res = api.markBestAnswer(issueId, commentId)
                    val body = res.body()
                    if (res.isSuccessful && body?.success == true) {
                        db.issueDao().updateSyncStatus(issueId, "SYNCED")
                        syncIssueDetailsLocked(issueId)
                        Result.success(Unit)
                    } else {
                        db.withTransaction {
                            db.issueDao().revertIssueStatus(
                                issueId,
                                prevBestCommentId,
                                prevStatus,
                                prevSyncStatus
                            )
                            db.issueDao().revertCommentBestAnswer(issueId, prevBestCommentId)
                        }
                        val errMsg = body?.error?.message ?: body?.message ?: when {
                            res.isSuccessful -> AppLocaleManager.str(R.string.repo_best_answer_unconfirmed, "الخادم لم يؤكد اعتماد أفضل إجابة (success=false)")
                            res.code() == 403 -> AppLocaleManager.str(R.string.repo_best_answer_forbidden, "عذرًا، فقط صاحب السؤال أو المعلم يمكنه اعتماد أفضل إجابة")
                            else -> res.message()?.ifBlank { null }
                                ?: AppLocaleManager.str(R.string.repo_best_answer_failed, "فشل اعتماد أفضل إجابة في السيرفر (%1\$d)", res.code())
                        }
                        Result.failure(Exception(errMsg))
                    }
                } catch (e: Exception) {
                    db.withTransaction {
                        db.issueDao().revertIssueStatus(
                            issueId,
                            prevBestCommentId,
                            prevStatus,
                            prevSyncStatus
                        )
                        db.issueDao().revertCommentBestAnswer(issueId, prevBestCommentId)
                    }
                    Result.failure(e)
                }
            }
        }

    suspend fun createIssue(
        groupId: String,
        title: String,
        description: String?,
        subjectId: String?,
        authorName: String,
        homeworkId: String? = null,
        examId: String? = null
    ): Result<IssueAddResult> = withContext(Dispatchers.IO) {
        val subject = DefaultSubjects.find { it.id == subjectId }
        val id = "iss_${System.currentTimeMillis()}"
        val entity = IssueEntity(
            id = id,
            groupId = groupId,
            subjectId = subjectId,
            homeworkId = homeworkId,
            examId = examId,
            title = title,
            description = description,
            status = "OPEN",
            bestCommentId = null,
            authorName = authorName,
            createdByUserId = db.userDao().getUserSync()?.id.orEmpty(),
            subjectName = subject?.name,
            subjectIcon = subject?.icon,
            commentsCount = 0,
            createdAt = System.currentTimeMillis(),
            syncStatus = "SYNCING"
        )
        db.issueDao().insertIssue(entity)

        try {
            val res = api.createIssue(
                CreateIssueRequest(
                    id = id,
                    groupId = groupId,
                    subjectId = subjectId,
                    homeworkId = homeworkId,
                    examId = examId,
                    title = title,
                    description = description
                )
            )
            val responseBody = res.body()
            if (res.isSuccessful && responseBody?.success == true) {
                val serverId = responseBody.issueId ?: responseBody.id
                if (serverId != null && serverId != id) {
                    val updatedEntity = entity.copy(id = serverId, syncStatus = "SYNCED")
                    db.issueDao().replaceIssueId(id, updatedEntity)
                    db.outboxDao().updateEntityId(id, serverId)
                    Result.success(IssueAddResult.Synced(serverId))
                } else {
                    db.issueDao().updateSyncStatus(id, "SYNCED")
                    Result.success(IssueAddResult.Synced(id))
                }
            } else if (res.isSuccessful) {
                db.issueDao().updateSyncStatus(id, "FAILED")
                Result.failure(Exception(responseBody?.message
                    ?: AppLocaleManager.str(R.string.repo_issue_unconfirmed, "الخادم لم يؤكد إنشاء الاستفسار (success=false)")))
            } else if (res.code() in listOf(400, 401, 403, 404, 409, 422)) {
                db.issueDao().updateSyncStatus(id, "FAILED")
                Result.failure(Exception(res.message() ?: AppLocaleManager.str(R.string.repo_issue_create_failed, "فشل إنشاء الاستفسار في السيرفر")))
            } else {
                val outboxItem = OutboxEntity(
                    id = "ob_isc_${id}_${java.util.UUID.randomUUID()}",
                    entityType = "ISSUE_CREATE",
                    entityId = id,
                    operation = "CREATE",
                    payloadJson = "{}"
                )
                db.outboxDao().insertOutbox(outboxItem)
                db.issueDao().updateSyncStatus(id, "PENDING")
                Result.success(IssueAddResult.QueuedOffline(id))
            }
        } catch (e: Exception) {
            val outboxItem = OutboxEntity(
                id = "ob_isc_${id}_${java.util.UUID.randomUUID()}",
                entityType = "ISSUE_CREATE",
                entityId = id,
                operation = "CREATE",
                payloadJson = "{}"
            )
            db.outboxDao().insertOutbox(outboxItem)
            db.issueDao().updateSyncStatus(id, "PENDING")
            Result.success(IssueAddResult.QueuedOffline(id))
        }
    }

    suspend fun voteUsefulContent(contentId: String) = withContext(Dispatchers.IO) {
        try {
            api.voteUseful(contentId)
        } catch (_: Exception) {}
    }

    private suspend fun queueExamDeletion(examId: String) {
        val existing = db.outboxDao().getPendingMutation(examId, "EXAM_DELETE")
        if (existing == null) {
            db.outboxDao().insertOutbox(
                OutboxEntity(
                    id = "ob_exd_${examId}_${java.util.UUID.randomUUID()}",
                    entityType = "EXAM_DELETE",
                    entityId = examId,
                    operation = "DELETE",
                    payloadJson = "{}"
                )
            )
        }
        db.examDao().updateSyncStatus(examId, "DELETE_PENDING")
        mutationQueue.triggerDrain()
    }

    suspend fun updateExam(
        examId: String,
        examDate: String,
        subjectId: String,
        title: String,
        requiredChapters: String,
        notes: String,
        examType: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        examMutationMutex.withLock {
            val existing = db.examDao().getExamById(examId)
                ?: return@withLock Result.failure(Exception(AppLocaleManager.str(R.string.repo_exam_not_found, "الاختبار غير موجود")))
            if (!existing.syncStatus.equals("SYNCED", ignoreCase = true)) {
                return@withLock Result.failure(Exception(AppLocaleManager.str(R.string.repo_exam_edit_unsynced, "لا يمكن تعديل إلا الاختبارات المؤكدة من الخادم")))
            }
            if (subjectId.isBlank() || title.isBlank() || examDate.isBlank()) {
                return@withLock Result.failure(Exception(AppLocaleManager.str(R.string.repo_exam_fields_required, "المادة والعنوان وتاريخ الاختبار مطلوبة")))
            }

            val currentUser = db.userDao().getUserSync()
            val selectedSubject = SchoolHierarchy.getSubjectsForGrade(currentUser?.gradeId ?: 10)
                .find { it.id == subjectId }
                ?: DefaultSubjects.find { it.id == subjectId }
            val keepExistingSubjectMetadata = subjectId == existing.subjectId
            val updatedSubjectName = selectedSubject?.name
                ?: if (keepExistingSubjectMetadata) existing.subjectName else subjectId
            val updatedSubjectIcon = selectedSubject?.icon
                ?: if (keepExistingSubjectMetadata) existing.subjectIcon else "📝"
            val updatedSubjectColor = selectedSubject?.colorHex
                ?: if (keepExistingSubjectMetadata) existing.colorHex else "#FF3366"

            // UI ownership/permission checks are hints only; the Worker is the final authority.

            try {
                val response = api.updateExam(
                    examId,
                    UpdateExamRequest(
                        examDate = examDate,
                        subjectId = subjectId,
                        title = title.trim(),
                        requiredChapters = requiredChapters.trim(),
                        notes = notes.trim(),
                        examType = examType
                    )
                )
                if (isConfirmedServerWrite(response.isSuccessful, response.body()?.success)) {
                    db.examDao().insertExam(
                        existing.copy(
                            examDate = examDate,
                            subjectId = subjectId,
                            title = title.trim(),
                            requiredChapters = requiredChapters.trim().ifEmpty { null },
                            notes = notes.trim().ifEmpty { null },
                            examType = examType,
                            subjectName = updatedSubjectName,
                            subjectIcon = updatedSubjectIcon,
                            colorHex = updatedSubjectColor,
                            syncStatus = "SYNCED"
                        )
                    )
                    Result.success(Unit)
                } else {
                    val message = response.body()?.error?.message
                        ?: response.body()?.message
                        ?: when (response.code()) {
                            401, 403 -> AppLocaleManager.str(R.string.repo_exam_edit_forbidden, "لا تملك صلاحية تعديل هذا الاختبار")
                            409 -> AppLocaleManager.str(R.string.repo_exam_monthly_conflict, "يوجد اختبار شهري آخر مسجل بالفعل لهذه المادة")
                            else -> AppLocaleManager.str(R.string.repo_exam_update_http_err, "تعذر تحديث الاختبار (HTTP %1\$d)", response.code())
                        }
                    Result.failure(Exception(message))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }
    suspend fun deleteExamById(examId: String): Result<ExamDeleteResult> = withContext(Dispatchers.IO) {
        examMutationMutex.lock()
        try {
            val exam = db.examDao().getExamById(examId)
                ?: return@withContext Result.failure(Exception(AppLocaleManager.str(R.string.repo_exam_not_found, "الاختبار غير موجود")))

            val pendingCreate = db.outboxDao().getPendingMutation(examId, "EXAM_CREATE")
            val pendingDelete = db.outboxDao().getPendingMutation(examId, "EXAM_DELETE")
            val pendingToggle = db.outboxDao().getPendingMutation(examId, "EXAM_TOGGLE")
            if (pendingDelete != null) {
                return@withContext Result.success(ExamDeleteResult.QueuedOffline())
            }

            // Cancel any unclaimed create entry, but still confirm deletion on the server:
            // even a failed/uncertain POST may have committed before its response was lost.
            if (pendingCreate != null && pendingCreate.status != "SYNCING") {
                db.outboxDao().deleteUnclaimedMutation(examId, "EXAM_CREATE")
                if (db.outboxDao().getPendingMutation(examId, "EXAM_CREATE") != null) {
                    queueExamDeletion(examId)
                    return@withContext Result.success(ExamDeleteResult.QueuedOffline())
                }
            }

            // A running create or review mutation must settle before the delete is sent.
            if (pendingCreate?.status == "SYNCING" || pendingToggle != null) {
                queueExamDeletion(examId)
                return@withContext Result.success(ExamDeleteResult.QueuedOffline())
            }

            try {
                val res = api.deleteExam(examId)
                val responseBody = res.body()
                when {
                    (res.isSuccessful && responseBody?.success == true) || res.code() == 404 -> {
                        db.examDao().deleteExamById(examId)
                        db.outboxDao().deleteByEntityId(examId)
                        Result.success(ExamDeleteResult.Synced())
                    }
                    res.isSuccessful -> {
                        Result.failure(Exception(responseBody?.message
                            ?: AppLocaleManager.str(R.string.repo_exam_del_unconfirmed, "الخادم لم يؤكد حذف الاختبار (success=false)")))
                    }
                    res.code() in 400..499 && res.code() !in listOf(408, 429) -> {
                        val message = when (res.code()) {
                            401, 403 -> AppLocaleManager.str(R.string.repo_exam_del_forbidden, "لا تملك صلاحية حذف هذا الاختبار (HTTP %1\$d)", res.code())
                            else -> AppLocaleManager.str(R.string.repo_exam_del_rejected, "رفض الخادم حذف الاختبار (HTTP %1\$d)", res.code())
                        }
                        Result.failure(Exception(message))
                    }
                    else -> {
                        queueExamDeletion(examId)
                        Result.success(ExamDeleteResult.QueuedOffline())
                    }
                }
            } catch (_: Exception) {
                queueExamDeletion(examId)
                Result.success(ExamDeleteResult.QueuedOffline())
            }
        } finally {
            examMutationMutex.unlock()
        }
    }

    suspend fun deleteContentById(contentId: String) = withContext(Dispatchers.IO) {
        db.contentDao().deleteContentById(contentId)
    }

    fun getPendingOutboxCount(): Flow<Int> {
        return db.outboxDao().getPendingItems().map { it.size }
    }

    fun getPendingOnlyOutboxCount(): Flow<Int> {
        return db.outboxDao().getPendingOnlyCount()
    }

    fun getSyncingOutboxCount(): Flow<Int> {
        return db.outboxDao().getSyncingCount()
    }

    fun getFailedOutboxCount(): Flow<Int> {
        return db.outboxDao().getFailedCount()
    }

    fun getTotalActiveOutboxCount(): Flow<Int> {
        return db.outboxDao().getTotalActiveCount()
    }

    suspend fun getPendingOutboxCountSync(): Int = withContext(Dispatchers.IO) {
        try {
            db.outboxDao().getPendingItemsSync().size
        } catch (_: Exception) {
            0
        }
    }

    suspend fun processOutboxQueue(): Result<Int> = withContext(Dispatchers.IO) {
        try {
            // drainQueue itself enforces the generation-verification gate; callers cannot bypass it.
            val count = mutationQueue.drainQueue()
            Result.success(count)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // DAILY PLAN MANAGEMENT (ROOM PERSISTENCE)
    // =========================================================================

    fun getDailyPlan(userId: String, date: String): Flow<List<DailyPlanItem>> {
        return db.dailyPlanDao().getPlanForDate(userId, date).map { list ->
            list.map {
                DailyPlanItem(
                    id = it.id,
                    userId = it.userId,
                    homeworkId = it.homeworkId,
                    title = it.title,
                    subjectName = it.subjectName,
                    planDate = it.planDate,
                    isCompleted = it.isCompleted,
                    createdAt = it.createdAt
                )
            }
        }
    }

    fun getPlannedHomeworkIds(userId: String, date: String): Flow<List<String>> {
        return db.dailyPlanDao().getPlannedHomeworkIds(userId, date)
    }

    suspend fun addToDailyPlan(
        userId: String,
        homeworkId: String?,
        title: String,
        subjectName: String?,
        planDate: String
    ): Boolean = withContext(Dispatchers.IO) {
        val id = "plan_${System.currentTimeMillis()}_${homeworkId ?: "custom"}"
        val entity = DailyPlanEntity(
            id = id,
            userId = userId,
            homeworkId = homeworkId,
            title = title,
            subjectName = subjectName,
            planDate = planDate,
            isCompleted = false
        )
        db.dailyPlanDao().insertPlanItem(entity)
        true
    }

    suspend fun toggleDailyPlanItem(id: String, completed: Boolean) = withContext(Dispatchers.IO) {
        db.dailyPlanDao().setItemCompleted(id, completed)
    }

    suspend fun removeDailyPlanItem(id: String) = withContext(Dispatchers.IO) {
        db.dailyPlanDao().deletePlanItem(id)
    }

    suspend fun removeDailyPlanByHomework(homeworkId: String, userId: String) = withContext(Dispatchers.IO) {
        db.dailyPlanDao().deleteByHomeworkId(homeworkId, userId)
    }

    suspend fun submitCorrection(
        contentId: String,
        groupId: String,
        fieldName: String,
        originalValue: String,
        proposedValue: String,
        reason: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        val user = db.userDao().getUserSync()
        val id = "corr_${System.currentTimeMillis()}"
        val entity = CorrectionRequestEntity(
            id = id,
            contentId = contentId,
            groupId = groupId,
            fieldName = fieldName,
            originalValue = originalValue,
            proposedValue = proposedValue,
            reason = reason,
            authorName = user?.fullName ?: AppLocaleManager.str(R.string.repo_default_student_author, "طالب")
        )
        db.correctionDao().insertCorrection(entity)

        val req = SubmitCorrectionRequest(fieldName, originalValue, proposedValue, reason)
        try {
            val res = api.submitCorrection(contentId, req)
            val responseBody = res.body()
            if (res.isSuccessful && responseBody?.success == true) {
                db.correctionDao().updateStatus(id, "SUBMITTED")
                Result.success(id)
            } else {
                db.correctionDao().updateStatus(id, "FAILED")
                Result.failure(
                    Exception(responseBody?.message
                        ?: if (res.isSuccessful) AppLocaleManager.str(R.string.repo_corr_unconfirmed, "الخادم لم يؤكد استلام اقتراح التصحيح (success=false)")
                        else AppLocaleManager.str(R.string.repo_corr_send_http_err, "تعذر إرسال اقتراح التصحيح (HTTP %1\$d)", res.code()))
                )
            }
        } catch (error: Exception) {
            db.correctionDao().updateStatus(id, "FAILED")
            Result.failure(Exception(error.localizedMessage ?: AppLocaleManager.str(R.string.repo_corr_send_net_err, "تعذر الاتصال بالخادم لإرسال التصحيح")))
        }
    }

    suspend fun updateMyLanguage(language: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val normalized = AppLocaleManager.normalizeLanguage(language)
            val res = api.updateMyLanguage(com.magd.tanweer.data.remote.UpdateLanguageRequest(language = normalized))
            if (res.isSuccessful && res.body()?.success != false) {
                Result.success(Unit)
            } else {
                Result.failure(Exception(res.message().ifBlank { "HTTP ${res.code()}" }))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getSystemVersion(): Result<com.magd.tanweer.data.remote.SystemVersionResponse> = withContext(Dispatchers.IO) {
        try {
            val res = api.getSystemVersion()
            if (res.isSuccessful && res.body()?.success == true) {
                Result.success(res.body()!!)
            } else {
                Result.failure(Exception(res.message().ifBlank { AppLocaleManager.str(R.string.repo_version_fetch_err, "تعذر جلب بيانات التحديثات من الخادم") }))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getBestAnswersCountForUser(userId: String): Flow<Int> {
        return db.issueDao().countBestAnswersForUser(userId)
    }

    fun getCommentsCountForUser(userId: String): Flow<Int> {
        return db.issueDao().countCommentsForUser(userId)
    }

    fun countContentsForAuthorBetween(authorName: String, startDate: String, endDate: String): Flow<Int> {
        return db.contentDao().countContentsForAuthorBetween(authorName, startDate, endDate)
    }

    fun countContentsForUserBetween(userId: String, authorName: String, startDate: String, endDate: String): Flow<Int> {
        return db.contentDao().countContentsForUserBetween(userId, authorName, startDate, endDate)
    }
}
