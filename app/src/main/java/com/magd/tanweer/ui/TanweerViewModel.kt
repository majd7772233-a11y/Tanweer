package com.magd.tanweer.ui

import com.magd.tanweer.data.remote.GroupMessageEditItem
import com.magd.tanweer.data.remote.GroupChatSearchCursor

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.magd.tanweer.R
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.model.*
import com.magd.tanweer.util.AppLocaleManager
import com.magd.tanweer.data.network.*
import com.magd.tanweer.data.remote.ConnectionStatus
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.repository.SyncResult
import com.magd.tanweer.data.repository.TanweerRepository
import com.magd.tanweer.data.repository.GroupChatPinActionResult
import com.magd.tanweer.data.repository.GroupChatSearchPage
import com.magd.tanweer.data.notifications.NotificationDestination
import com.magd.tanweer.data.notifications.NotificationLaunchStore
import com.magd.tanweer.data.notifications.NotificationLaunchTarget
import com.magd.tanweer.data.notifications.NotificationNavigationPolicy
import com.magd.tanweer.data.notifications.PushTokenSyncManager
import com.magd.tanweer.ui.screens.AuthMode
import com.magd.tanweer.util.AcademicSessionSelection
import com.magd.tanweer.util.GroupChatTypingPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.*

enum class NavigationTab {
    TODAY,
    CALENDAR,
    HOMEWORK,
    EXAMS,
    ISSUES,
    MORE
}

enum class GroupSyncSource { CONTENTS, HOME, SCHEDULE, HOMEWORKS, EXAMS, CALENDAR, ISSUES, EVENTS }

data class GroupChatTypingUser(
    val userId: String,
    val fullName: String
)
data class GroupChatSearchUiState(
    val groupId: String? = null,
    val query: String = "",
    val senderId: String? = null,
    val fromTimestamp: Long? = null,
    val toTimestamp: Long? = null,
    val messages: List<ChatMessageItem> = emptyList(),
    val nextCursor: GroupChatSearchCursor? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val cachedOnly: Boolean = false,
    val error: String? = null
)
data class PrivateChatNavigationRequest(
    val requestId: Long,
    val conversationId: String
)

enum class SubScreen {
    NONE,
    EXTRA_SECTIONS_HUB,
    GROUPS,
    PRIVATE_CHATS,
    LIBRARY,
    PDF_VIEWER,
    SCHEDULE,
    TIMELINE,
    PROFILE,
    SETTINGS,
    ABOUT,
    PRIVACY,
    NOTIFICATIONS,
    SEARCH,
    WHAT_DID_I_MISS,
    SUBJECT_KNOWLEDGE_BASE,
    ACADEMIC_HISTORY,
    TEACHER_DASHBOARD,
    MODERATOR_DASHBOARD,
    ADMIN_DASHBOARD,
    COMMUNITY_DECISIONS,
    EVENTS,
    BUG_REPORT,
    ATTENDANCE,
    VERSION_CHECK,
    STORAGE_MANAGER,
    SIMULATIONS,
    TANBOARD,
    CONNECTION_HELP
}

data class AuthUiState(
    val authMode: AuthMode = AuthMode.REGISTER,
    val fullName: String = "",
    val rawPhoneDigits: String = "",
    val password: String = "",
    val isPasswordVisible: Boolean = false,
    val recoveryCodeInput: String = "",
    val selectedGradeId: Int = 11,
    val selectedSectionId: String = "B",
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val classifiedError: ClassifiedError? = null,
    val isConnectionHelpOpen: Boolean = false,
    val canRetryLastAttempt: Boolean = false
)

class TanweerViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("tanweer_prefs", Context.MODE_PRIVATE)
    private val db = TanweerDatabase.getInstance(application)
    private val networkHealthMonitor = NetworkHealthMonitor.getInstance(application)
    val networkRecoveryCenter = NetworkRecoveryCenter.getInstance(application)
    val repository = TanweerRepository(
        db,
        networkMonitor = networkHealthMonitor,
        appContext = application.applicationContext
    )
    val homeworkV2Repository = com.magd.tanweer.data.repository.HomeworkV2Repository(db)

    val networkEnvironment: StateFlow<NetworkEnvironmentSnapshot> = networkHealthMonitor.environmentFlow
    val latestDiagnosticReport: StateFlow<NetworkDiagnosticReport?> = networkRecoveryCenter.latestDiagnosticReport
    val isRunningDiagnostic: StateFlow<Boolean> = networkRecoveryCenter.isRunningDiagnostic
    val recoveryReadyNotice: StateFlow<RecoveryReadyNotice?> = networkRecoveryCenter.recoveryReadyNotice

    private val _authUiState = MutableStateFlow(AuthUiState())
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    private data class ConnectionRetryContext(
        val operationName: String,
        val execute: () -> Unit
    )

    private data class PendingAuthRetry(
        val fingerprint: String,
        val mode: AuthMode,
        val execute: () -> Unit
    )

    private var connectionHelpReturnDestination: Pair<NavigationTab, SubScreen>? = null
    private var connectionRetryContext: ConnectionRetryContext? = null
    private val _canRetryConnectionOperation = MutableStateFlow(false)
    val canRetryConnectionOperation: StateFlow<Boolean> = _canRetryConnectionOperation.asStateFlow()
    private var pendingAuthRetry: PendingAuthRetry? = null

    // App Settings State (Persisted in SharedPreferences)
    // Supported base sizes are 12sp, 14sp and 16sp; normalize legacy values on restore.
    private val _fontSizeScale = MutableStateFlow(
        com.magd.tanweer.ui.theme.normalizeTanweerFontScale(
            prefs.getFloat("font_size_scale", 1.0f)
        )
    )
    val fontSizeScale: StateFlow<Float> = _fontSizeScale.asStateFlow()

    private val _appTheme = MutableStateFlow(prefs.getString("app_theme", "DARK") ?: "DARK")
    val appTheme: StateFlow<String> = _appTheme.asStateFlow()

    private val _appLanguage = MutableStateFlow(
        com.magd.tanweer.util.AppLocaleManager.getLanguage(application)
    )
    val appLanguage: StateFlow<String> = _appLanguage.asStateFlow()

    private val _autoSyncEnabled = MutableStateFlow(prefs.getBoolean("auto_sync_enabled", true))
    val autoSyncEnabled: StateFlow<Boolean> = _autoSyncEnabled.asStateFlow()

    private val _imageQualitySetting = MutableStateFlow(prefs.getString("image_quality", "BALANCED") ?: "BALANCED")
    val imageQualitySetting: StateFlow<String> = _imageQualitySetting.asStateFlow()

    private val _notifyHomework = MutableStateFlow(prefs.getBoolean("notify_homework", true))
    val notifyHomework: StateFlow<Boolean> = _notifyHomework.asStateFlow()

    private val _notifySchedule = MutableStateFlow(prefs.getBoolean("notify_schedule", true))
    val notifySchedule: StateFlow<Boolean> = _notifySchedule.asStateFlow()

    private val _notifyExams = MutableStateFlow(prefs.getBoolean("notify_exams", true))
    val notifyExams: StateFlow<Boolean> = _notifyExams.asStateFlow()

    private val _hapticsEnabled = MutableStateFlow(prefs.getBoolean("haptics_enabled", true))
    val hapticsEnabled: StateFlow<Boolean> = _hapticsEnabled.asStateFlow()

    private val todayDateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private var currentActiveUserId: String? = null

    private val _isNewAccountOrFirstLaunch = MutableStateFlow(false)
    val isNewAccountOrFirstLaunch: StateFlow<Boolean> = _isNewAccountOrFirstLaunch.asStateFlow()

    private val _lastOpenDate = MutableStateFlow(todayDateStr)
    val lastOpenDate: StateFlow<String> = _lastOpenDate.asStateFlow()

    private val _shouldShowCatchUpCard = MutableStateFlow(false)
    val shouldShowCatchUpCard: StateFlow<Boolean> = _shouldShowCatchUpCard.asStateFlow()

    private val _previousSessionTimestamp = MutableStateFlow(
        prefs.getLong("last_active_time", System.currentTimeMillis())
    )
    val previousSessionTimestamp: StateFlow<Long> = _previousSessionTimestamp.asStateFlow()

    private val _isCheckingAuth = MutableStateFlow(true)
    val isCheckingAuth: StateFlow<Boolean> = _isCheckingAuth.asStateFlow()
    private val localSessionReady = CompletableDeferred<Unit>()
    @Volatile private var dataGenerationVerified = false
    @Volatile private var pendingNotificationTarget = NotificationLaunchStore.consumeTarget()
    private val notificationNavigationMutex = Mutex()

    fun updateUserSessionState(userId: String) {
        if (userId.isBlank()) return
        currentActiveUserId = userId
        val userDateKey = "last_open_date_$userId"
        val storedDate = prefs.getString(userDateKey, null)
        val isFirstForUser = storedDate == null

        _isNewAccountOrFirstLaunch.value = isFirstForUser

        if (isFirstForUser) {
            // New user account on this device: initialize to today and do NOT show absence catch-up card
            _lastOpenDate.value = todayDateStr
            _shouldShowCatchUpCard.value = false
            prefs.edit().putString(userDateKey, todayDateStr).apply()
        } else {
            _lastOpenDate.value = storedDate ?: todayDateStr
            // Show Catch-up card only if user's last recorded visit was before today
            _shouldShowCatchUpCard.value = (storedDate != null && storedDate < todayDateStr)
            // Save today's date for this user
            prefs.edit().putString(userDateKey, todayDateStr).apply()
        }
    }

    private fun restoreAcademicSelection(user: User, resetGroup: Boolean = false) {
        val groupKey = "selected_group_id_${user.id}"
        val savedGroupId = prefs.getString(groupKey, null)
        val groupId = if (resetGroup) {
            AcademicSessionSelection.resolveGroupId(null, user.defaultGroupId)
        } else {
            AcademicSessionSelection.resolveGroupId(savedGroupId, user.defaultGroupId)
        }
        _selectedGroupId.value = groupId

        val dateKey = "selected_study_date_${user.id}"
        val savedDate = prefs.getString(dateKey, null)
        val studyDate = AcademicSessionSelection.resolveStudyDate(savedDate, todayDateStr)
        _selectedDate.value = studyDate

        prefs.edit()
            .putString(groupKey, groupId)
            .putString(dateKey, studyDate)
            .commit()
    }

    private fun persistSelectedGroup(groupId: String) {
        val userId = currentUser.value?.id ?: currentActiveUserId ?: return
        prefs.edit().putString("selected_group_id_${userId}", groupId).commit()
    }

    private fun persistSelectedStudyDate(date: String) {
        val userId = currentUser.value?.id ?: currentActiveUserId ?: return
        prefs.edit().putString("selected_study_date_${userId}", date).commit()
    }

    fun dismissCatchUpCard() {
        _shouldShowCatchUpCard.value = false
        val userId = currentActiveUserId ?: currentUser.value?.id
        if (!userId.isNullOrBlank()) {
            prefs.edit().putString("last_open_date_$userId", todayDateStr).apply()
        }
        prefs.edit().putString("last_open_date", todayDateStr).apply()
    }

    init {
        val lastActive = prefs.getLong("last_active_time", System.currentTimeMillis())
        _previousSessionTimestamp.value = lastActive
        prefs.edit()
            .putLong("previous_session_time", lastActive)
            .putLong("last_active_time", System.currentTimeMillis())
            .apply()

        repository.mutationQueue.isAutoSyncEnabled = _autoSyncEnabled.value

        viewModelScope.launch {
            try {
                val user = db.userDao().getUserSync()
                if (user != null) {
                    NetworkModule.setAuthToken(user.token)
                    updateUserSessionState(user.id)
                }
            } catch (e: Exception) {
                android.util.Log.e("TanweerViewModel", "Failed restoring local session", e)
            } finally {
                // Startup synchronization must not race the first local session/token read.
                localSessionReady.complete(Unit)
            }

            // Observe future user changes (e.g., login or account switch).
            // The startup coordinator below decides when the app may leave the splash screen.
            repository.currentUser.collect { u ->
                if (u != null && u.id != currentActiveUserId) {
                    updateUserSessionState(u.id)
                }
            }
        }
    }

    fun setFontScale(scale: Float) {
        val normalizedScale = com.magd.tanweer.ui.theme.normalizeTanweerFontScale(scale)
        _fontSizeScale.value = normalizedScale
        prefs.edit().putFloat("font_size_scale", normalizedScale).apply()
    }

    fun setAppTheme(theme: String) {
        _appTheme.value = theme
        prefs.edit().putString("app_theme", theme).apply()
    }

    fun setAppLanguage(languageCode: String): Boolean {
        val previous = _appLanguage.value
        val updated = com.magd.tanweer.util.AppLocaleManager.setLanguage(
            getApplication<Application>(),
            languageCode
        )
        _appLanguage.value = updated
        val activeUser = currentUser.value
        if (activeUser != null) {
            viewModelScope.launch(Dispatchers.IO) {
                PushTokenSyncManager.syncLanguageAndPushToken(
                    context = getApplication(),
                    userId = activeUser.id,
                    language = updated,
                    forcePushTokenSync = true
                )
            }
        }
        return updated != previous
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        _autoSyncEnabled.value = enabled
        prefs.edit().putBoolean("auto_sync_enabled", enabled).apply()
        repository.mutationQueue.isAutoSyncEnabled = enabled
    }

    fun setImageQualitySetting(quality: String) {
        _imageQualitySetting.value = quality
        prefs.edit().putString("image_quality", quality).apply()
    }

    fun setNotifyHomework(notify: Boolean) {
        _notifyHomework.value = notify
        val app = getApplication<Application>()
        com.magd.tanweer.data.notifications.TanweerNotificationManager
            .setHomeworkNotificationsEnabled(app, notify)
        if (currentUser.value != null) {
            viewModelScope.launch(Dispatchers.IO) {
                PushTokenSyncManager.syncNotificationPreferencesToServer(notifyHomework = notify)
            }
        }
    }

    fun setNotifySchedule(notify: Boolean) {
        _notifySchedule.value = notify
        val app = getApplication<Application>()
        com.magd.tanweer.data.notifications.TanweerNotificationManager
            .setScheduleNotificationsEnabled(app, notify)
        if (currentUser.value != null) {
            viewModelScope.launch(Dispatchers.IO) {
                PushTokenSyncManager.syncNotificationPreferencesToServer(notifySchedule = notify)
            }
        }
    }

    fun setNotifyExams(notify: Boolean) {
        _notifyExams.value = notify
        val app = getApplication<Application>()
        com.magd.tanweer.data.notifications.TanweerNotificationManager
            .setExamNotificationsEnabled(app, notify)
        if (currentUser.value != null) {
            viewModelScope.launch(Dispatchers.IO) {
                PushTokenSyncManager.syncNotificationPreferencesToServer(notifyExams = notify)
            }
        }
    }

    fun triggerHaptic(type: com.magd.tanweer.util.TanweerHapticManager.HapticType = com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK) {
        com.magd.tanweer.util.TanweerHapticManager.performHaptic(getApplication(), _hapticsEnabled.value, type)
    }

    fun setHapticsEnabled(enabled: Boolean) {
        _hapticsEnabled.value = enabled
        prefs.edit().putBoolean("haptics_enabled", enabled).apply()
        if (enabled) {
            com.magd.tanweer.util.TanweerHapticManager.performHaptic(
                getApplication(),
                true,
                com.magd.tanweer.util.TanweerHapticManager.HapticType.TOGGLE
            )
        }
    }

    val currentUser = repository.currentUser.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        null
    )

    private val _currentTab = MutableStateFlow(NavigationTab.TODAY)
    val currentTab: StateFlow<NavigationTab> = _currentTab.asStateFlow()

    private val _subScreen = MutableStateFlow(SubScreen.NONE)
    val subScreen: StateFlow<SubScreen> = _subScreen.asStateFlow()

    private val _activeReadingBook = MutableStateFlow<BookItem?>(null)
    val activeReadingBook: StateFlow<BookItem?> = _activeReadingBook.asStateFlow()

    private val _activeReadingInitialPage = MutableStateFlow<Int?>(null)
    val activeReadingInitialPage: StateFlow<Int?> = _activeReadingInitialPage.asStateFlow()

    private var pdfReaderReturnDestination: PdfReaderReturnDestination? = null
    private var groupsReturnDestination: GroupsReturnDestination? = null
    private val sectionNavigationBackStack = mutableListOf<SectionNavigationReturnDestination>()

    private val _selectedGroupId = MutableStateFlow("")
    val selectedGroupId: StateFlow<String> = _selectedGroupId.asStateFlow()

    private val _selectedDate = MutableStateFlow(getTodayDateString())
    val selectedDate: StateFlow<String> = _selectedDate.asStateFlow()

    private val _isUploadModalOpen = MutableStateFlow(false)
    val isUploadModalOpen: StateFlow<Boolean> = _isUploadModalOpen.asStateFlow()

    private val _uploadInitialSubjectId = MutableStateFlow<String?>(null)
    val uploadInitialSubjectId: StateFlow<String?> = _uploadInitialSubjectId.asStateFlow()

    // Add Homework Dialog trigger & initial date from Calendar or context
    private val _isAddHomeworkModalOpen = MutableStateFlow(false)
    val isAddHomeworkModalOpen: StateFlow<Boolean> = _isAddHomeworkModalOpen.asStateFlow()

    private val _initialHomeworkDueDate = MutableStateFlow<String?>(null)
    val initialHomeworkDueDate: StateFlow<String?> = _initialHomeworkDueDate.asStateFlow()

    // Homework System v2 coordinator states
    private val _isHomeworkComposerOpen = MutableStateFlow(false)
    val isHomeworkComposerOpen: StateFlow<Boolean> = _isHomeworkComposerOpen.asStateFlow()

    private val _composerEditingHomeworkId = MutableStateFlow<String?>(null)
    val composerEditingHomeworkId: StateFlow<String?> = _composerEditingHomeworkId.asStateFlow()

    private val _composerDraftId = MutableStateFlow<String?>(null)
    val composerDraftId: StateFlow<String?> = _composerDraftId.asStateFlow()

    private val _isTeacherReportsOpen = MutableStateFlow(false)
    val isTeacherReportsOpen: StateFlow<Boolean> = _isTeacherReportsOpen.asStateFlow()

    private val _pendingHomeworkDeepLinkId = MutableStateFlow<String?>(null)
    val pendingHomeworkDeepLinkId: StateFlow<String?> = _pendingHomeworkDeepLinkId.asStateFlow()

    // Add Exam Dialog trigger & initial date
    private val _isAddExamModalOpen = MutableStateFlow(false)
    val isAddExamModalOpen: StateFlow<Boolean> = _isAddExamModalOpen.asStateFlow()

    private val _initialExamDate = MutableStateFlow<String?>(null)
    val initialExamDate: StateFlow<String?> = _initialExamDate.asStateFlow()

    // Add Event Dialog trigger & initial date
    private val _isAddEventModalOpen = MutableStateFlow(false)
    val isAddEventModalOpen: StateFlow<Boolean> = _isAddEventModalOpen.asStateFlow()

    private val _initialEventDate = MutableStateFlow<String?>(null)
    val initialEventDate: StateFlow<String?> = _initialEventDate.asStateFlow()

    // Deep link target for Groups Chat from Search
    private val _pendingDeepLinkChatGroupId = MutableStateFlow<String?>(null)
    val pendingDeepLinkChatGroupId: StateFlow<String?> = _pendingDeepLinkChatGroupId.asStateFlow()

    private val _pendingDeepLinkMessageId = MutableStateFlow<String?>(null)
    val pendingDeepLinkMessageId: StateFlow<String?> = _pendingDeepLinkMessageId.asStateFlow()

    private val _recoveryCodeDialog = MutableStateFlow<String?>(null)
    val recoveryCodeDialog: StateFlow<String?> = _recoveryCodeDialog.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedKnowledgeBaseSubjectId = MutableStateFlow<String?>(null)
    val selectedKnowledgeBaseSubjectId: StateFlow<String?> = _selectedKnowledgeBaseSubjectId.asStateFlow()

    private val _selectedAcademicYear = MutableStateFlow(
        com.magd.tanweer.util.AcademicYearManager.getCurrentAcademicYear()
    )
    val selectedAcademicYear: StateFlow<String> = _selectedAcademicYear.asStateFlow()

    private val _academicArchiveSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val academicArchiveSyncState: StateFlow<SyncState> = _academicArchiveSyncState.asStateFlow()

    fun openSubjectKnowledgeBase(subjectId: String? = null) {
        // Record the caller before replacing the selected subject context.
        if (_subScreen.value != SubScreen.SUBJECT_KNOWLEDGE_BASE) {
            setSubScreen(SubScreen.SUBJECT_KNOWLEDGE_BASE)
        }
        _selectedKnowledgeBaseSubjectId.value = subjectId
    }

    fun setSelectedAcademicYear(year: String) {
        _selectedAcademicYear.value = year
    }

    fun submitCorrection(
        contentId: String,
        groupId: String,
        fieldName: String,
        originalValue: String,
        proposedValue: String,
        reason: String?,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            val res = repository.submitCorrection(contentId, groupId, fieldName, originalValue, proposedValue, reason)
            if (res.isSuccess) {
                onResult(true, AppLocaleManager.str(R.string.vm_corr_submit_ok, "تم تقديم اقتراح التصحيح بنجاح! وهو قيد المراجعة 📩"))
            } else {
                onResult(false, res.exceptionOrNull()?.localizedMessage ?: AppLocaleManager.str(R.string.vm_corr_submit_err, "تعذر إرسال التصحيح"))
            }
        }
    }

    // -------------------------------------------------------------
    // PER-SCREEN SYNC STATES
    // -------------------------------------------------------------
    private val _groupSyncScopeIds = MutableStateFlow<Map<GroupSyncSource, String>>(emptyMap())
    val groupSyncScopeIds: StateFlow<Map<GroupSyncSource, String>> = _groupSyncScopeIds.asStateFlow()
    private val groupSyncGenerations = mutableMapOf<GroupSyncSource, Int>()

    private val _sectionContentsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val sectionContentsSyncState: StateFlow<SyncState> = _sectionContentsSyncState.asStateFlow()

    private val _homeSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val homeSyncState: StateFlow<SyncState> = _homeSyncState.asStateFlow()

    private val _scheduleSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val scheduleSyncState: StateFlow<SyncState> = _scheduleSyncState.asStateFlow()

    private val _homeworkSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val homeworkSyncState: StateFlow<SyncState> = _homeworkSyncState.asStateFlow()

    private val _examsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val examsSyncState: StateFlow<SyncState> = _examsSyncState.asStateFlow()

    private val _calendarSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val calendarSyncState: StateFlow<SyncState> = _calendarSyncState.asStateFlow()
    private val _calendarSyncMonthScope = MutableStateFlow<String?>(null)
    val calendarSyncMonthScope: StateFlow<String?> = _calendarSyncMonthScope.asStateFlow()

    @Volatile private var dayDetailsSyncRequestGeneration = 0
    private val _dayDetailsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val dayDetailsSyncState: StateFlow<SyncState> = _dayDetailsSyncState.asStateFlow()
    private val _dayDetailsSyncGroupId = MutableStateFlow<String?>(null)
    val dayDetailsSyncGroupId: StateFlow<String?> = _dayDetailsSyncGroupId.asStateFlow()
    private val _dayDetailsSyncDate = MutableStateFlow<String?>(null)
    val dayDetailsSyncDate: StateFlow<String?> = _dayDetailsSyncDate.asStateFlow()

    private val _issuesSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val issuesSyncState: StateFlow<SyncState> = _issuesSyncState.asStateFlow()

    private val _eventsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val eventsSyncState: StateFlow<SyncState> = _eventsSyncState.asStateFlow()

    private val _librarySyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val librarySyncState: StateFlow<SyncState> = _librarySyncState.asStateFlow()
    private var libraryNavigationRequestSequence = 0L
    private val _libraryNavigationRequest = MutableStateFlow<LibraryNavigationRequest?>(null)
    val libraryNavigationRequest: StateFlow<LibraryNavigationRequest?> = _libraryNavigationRequest.asStateFlow()
    private val _librarySyncGradeId = MutableStateFlow<Int?>(null)
    val librarySyncGradeId: StateFlow<Int?> = _librarySyncGradeId.asStateFlow()
    @Volatile private var librarySyncRequestGeneration = 0

    val isSyncingBooks: StateFlow<Boolean> = _librarySyncState
        .map { it is SyncState.Loading || it is SyncState.Refreshing }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _groupsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val groupsSyncState: StateFlow<SyncState> = _groupsSyncState.asStateFlow()

    @Volatile private var chatHistoryRequestGeneration = 0L
    private val _chatHistorySyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val chatHistorySyncState: StateFlow<SyncState> = _chatHistorySyncState.asStateFlow()
    private val _chatHistorySyncGroupId = MutableStateFlow<String?>(null)
    val chatHistorySyncGroupId: StateFlow<String?> = _chatHistorySyncGroupId.asStateFlow()

    @Volatile private var searchChatHistoryRequestGeneration = 0L
    private val _searchChatHistorySyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val searchChatHistorySyncState: StateFlow<SyncState> = _searchChatHistorySyncState.asStateFlow()
    private val _searchChatHistorySyncGroupId = MutableStateFlow<String?>(null)
    val searchChatHistorySyncGroupId: StateFlow<String?> = _searchChatHistorySyncGroupId.asStateFlow()

    val chatConnectionStatus: StateFlow<ConnectionStatus> = repository.chatManager.status
    private val _groupChatTypingUsers = MutableStateFlow<Map<String, List<GroupChatTypingUser>>>(emptyMap())
    val groupChatTypingUsers: StateFlow<Map<String, List<GroupChatTypingUser>>> = _groupChatTypingUsers.asStateFlow()
    private val remoteTypingExpiryJobs = mutableMapOf<String, Job>()
    private val localTypingStopJobs = mutableMapOf<String, Job>()
    private val localTypingLastInputAt = mutableMapOf<String, Long>()
    private val localTypingLastSentAt = mutableMapOf<String, Long>()
    private fun applyGroupChatTypingEvent(event: com.magd.tanweer.data.repository.GroupChatTypingEvent) {
        if (event.groupId.isBlank() || event.userId.isBlank() || event.userId == currentUser.value?.id) return
        val key = "${event.groupId}:${event.userId}"
        if (event.isTyping) {
            val name = event.fullName.trim().take(60)
            if (name.isBlank()) return
            _groupChatTypingUsers.update { current ->
                val groupUsers = current[event.groupId].orEmpty().filterNot { it.userId == event.userId }
                current + (event.groupId to (groupUsers + GroupChatTypingUser(event.userId, name)))
            }
            remoteTypingExpiryJobs.remove(key)?.cancel()
            remoteTypingExpiryJobs[key] = viewModelScope.launch {
                delay(GroupChatTypingPolicy.REMOTE_INDICATOR_TTL_MS)
                removeRemoteTypingUser(event.groupId, event.userId)
                remoteTypingExpiryJobs.remove(key)
            }
        } else {
            removeRemoteTypingUser(event.groupId, event.userId)
            remoteTypingExpiryJobs.remove(key)?.cancel()
        }
    }

    private fun removeRemoteTypingUser(groupId: String, userId: String) {
        _groupChatTypingUsers.update { current ->
            val remaining = current[groupId].orEmpty().filterNot { it.userId == userId }
            if (remaining.isEmpty()) current - groupId else current + (groupId to remaining)
        }
    }

    fun updateGroupChatTyping(groupId: String, hasText: Boolean) {
        if (groupId.isBlank()) return
        if (!hasText) {
            stopGroupChatTyping(groupId)
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        localTypingLastInputAt[groupId] = now
        val lastSent = localTypingLastSentAt[groupId] ?: 0L
        if (GroupChatTypingPolicy.shouldSendStart(now, lastSent)) {
            repository.sendGroupChatTypingState(groupId, true)
            localTypingLastSentAt[groupId] = now
        }
        localTypingStopJobs.remove(groupId)?.cancel()
        localTypingStopJobs[groupId] = viewModelScope.launch {
            delay(5_000L)
            val lastInput = localTypingLastInputAt[groupId] ?: return@launch
            if (android.os.SystemClock.elapsedRealtime() - lastInput >= 4_500L) {
                stopGroupChatTyping(groupId)
            }
        }
    }

    fun stopGroupChatTyping(groupId: String) {
        if (groupId.isBlank()) return
        localTypingStopJobs.remove(groupId)?.cancel()
        localTypingLastInputAt.remove(groupId)
        localTypingLastSentAt.remove(groupId)
        repository.sendGroupChatTypingState(groupId, false)
    }

    private fun clearGroupChatTypingState() {
        localTypingStopJobs.keys.toList().forEach { repository.sendGroupChatTypingState(it, false) }
        localTypingStopJobs.values.forEach { it.cancel() }
        localTypingStopJobs.clear()
        remoteTypingExpiryJobs.values.forEach { it.cancel() }
        remoteTypingExpiryJobs.clear()
        localTypingLastInputAt.clear()
        localTypingLastSentAt.clear()
        _groupChatTypingUsers.value = emptyMap()
    }

    init {
        viewModelScope.launch {
            repository.groupChatTypingEvents.collect(::applyGroupChatTypingEvent)
        }
    }
    private val dataGenerationReady = CompletableDeferred<Unit>()
    private val dataGenerationMutex = Mutex()
    private var hasSeenInitialResume = false
    private var lastForegroundGenerationCheckAt = 0L

    init {
        repository.mutationQueue.isDrainAllowed = false

        viewModelScope.launch {
            localSessionReady.await()
            try {
                verifyServerDataGeneration()
            } catch (e: Exception) {
                android.util.Log.w("TanweerViewModel", "Server data-generation verification failed; local cache is retained", e)
            } finally {
                dataGenerationReady.complete(Unit)
            }
        }

        viewModelScope.launch {
            localSessionReady.await()
            dataGenerationReady.await()
            currentUser
                .distinctUntilChangedBy { it?.id }
                .collect { user ->
                    if (user == null) {
                        dataGenerationVerified = false
                        repository.mutationQueue.isDrainAllowed = false
                        clearGroupChatTypingState()
                        resetUserScopedUiState()
                        _isCheckingAuth.value = false
                    } else {
                        _isCheckingAuth.value = true
                        restoreAcademicSelection(user)
                        try {
                            if (!dataGenerationVerified) {
                                val purged = verifyServerDataGeneration()
                                if (purged) {
                                    _isCheckingAuth.value = false
                                    return@collect
                                }
                            }

                            val startupNotification = pendingNotificationTarget
                            if (startupNotification != null) {
                                pendingNotificationTarget = null
                            }
                            val notificationOpened = startupNotification != null &&
                                dataGenerationVerified &&
                                openNotificationDestination(startupNotification, user)

                            if (!notificationOpened) {
                                if (dataGenerationVerified) {
                                    repository.mutationQueue.isDrainAllowed = true
                                    val outboxResult = repository.processOutboxQueue()
                                    outboxResult.exceptionOrNull()?.let {
                                        android.util.Log.w("TanweerViewModel", "Startup outbox drain was incomplete", it)
                                    }
                                } else {
                                    repository.mutationQueue.isDrainAllowed = false
                                    android.util.Log.w("TanweerViewModel", "Skipping startup outbox drain because server data generation was not verified")
                                }

                                val syncResult = repository.syncInitial(getActiveGroupId(), _selectedDate.value)
                                val refreshedUser = db.userDao().getUserSync()
                                val activeGroupIds = db.groupDao().getMyGroupsSync().map { it.id }
                                val authorizedGroupId = AcademicSessionSelection.resolveAuthorizedGroupId(
                                    savedGroupId = _selectedGroupId.value,
                                    defaultGroupId = refreshedUser?.defaultGroupId ?: user.defaultGroupId,
                                    availableGroupIds = activeGroupIds
                                )
                                _selectedGroupId.value = authorizedGroupId
                                prefs.edit().putString("selected_group_id_${user.id}", authorizedGroupId).commit()

                                refreshStartupAuxiliaryData(user, authorizedGroupId, activeGroupIds)
                                applyStartupSyncResult(syncResult, authorizedGroupId, refreshedUser?.gradeId ?: user.gradeId)
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("TanweerViewModel", "Startup server reconciliation failed", e)
                            applyStartupSyncResult(
                                SyncResult.Offline(AppLocaleManager.str(R.string.vm_startup_offline, "تعذر الاتصال بالخادم؛ يتم عرض النسخة المحفوظة محليًا")),
                                getActiveGroupId().ifBlank { user.defaultGroupId },
                                user.gradeId
                            )
                        } finally {
                            repository.mutationQueue.isDrainAllowed = dataGenerationVerified
                            _isCheckingAuth.value = false
                            if (_autoSyncEnabled.value && dataGenerationVerified) {
                                repository.mutationQueue.start()
                                repository.mutationQueue.triggerDrain()
                            }
                            // A second notification can arrive while the cold-start route is
                            // validating. Apply that latest tap after the startup gate opens.
                            val lateNotification = pendingNotificationTarget
                            val activeUser = currentUser.value
                            if (lateNotification != null && activeUser != null) {
                                pendingNotificationTarget = null
                                launchNotificationNavigation(lateNotification, activeUser)
                            }
                        }
                    }
                }
        }

        // Observe verified connectivity recoveries during foreground sessions to clear
        // transient read-sync errors automatically without touching non-idempotent writes.
        viewModelScope.launch {
            recoveryReadyNotice
                .filterNotNull()
                .collect {
                    if (currentUser.value != null && _autoSyncEnabled.value && dataGenerationVerified) {
                        val hasStalledState = listOf(
                            _homeSyncState.value,
                            _scheduleSyncState.value,
                            _homeworkSyncState.value,
                            _examsSyncState.value,
                            _calendarSyncState.value,
                            _issuesSyncState.value,
                            _eventsSyncState.value,
                            _groupsSyncState.value,
                            _librarySyncState.value
                        ).any { it is SyncState.Error || it is SyncState.OfflineCached }
                        if (hasStalledState) {
                            syncCurrentDestinationOnEntry()
                        }
                        flushPendingHomeworkSubmissions()
                    }
                }
        }
    }

    /**
     * Accepts only allow-listed destinations. While startup/session restoration is in flight,
     * the latest target is staged and consumed by the startup coordinator after its trust gates.
     */
    fun requestNotificationNavigation(destinationValue: String?) {
        val destination = NotificationDestination.parse(destinationValue) ?: return
        requestNotificationTarget(NotificationLaunchTarget(destination = destination))
    }

    internal fun requestNotificationTarget(target: NotificationLaunchTarget?) {
        val cleanTarget = target ?: return
        if (_isCheckingAuth.value) {
            pendingNotificationTarget = cleanTarget
            return
        }
        val activeUser = currentUser.value ?: return
        launchNotificationNavigation(cleanTarget, activeUser)
    }

    private fun launchNotificationNavigation(launchTarget: NotificationLaunchTarget, expectedUser: User) {
        viewModelScope.launch {
            localSessionReady.await()
            dataGenerationReady.await()
            try {
                if (verifyServerDataGeneration() || !dataGenerationVerified) return@launch
                openNotificationDestination(launchTarget, expectedUser)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("TanweerViewModel", "Notification destination validation failed", error)
            }
        }
    }

    /**
     * A notification destination is not shown until the current session's profile and its
     * server-authoritative active memberships have both been refreshed successfully.
     * Only the destination's own data is then refreshed; cross-feature startup work is deferred.
     */
    private suspend fun openNotificationDestination(
        launchTarget: NotificationLaunchTarget,
        expectedUser: User
    ): Boolean = notificationNavigationMutex.withLock {
        val requestedSession = db.userDao().getUserSync() ?: return@withLock false
        if (requestedSession.id.isBlank() ||
            requestedSession.token.isBlank() ||
            requestedSession.id != expectedUser.id ||
            !dataGenerationVerified
        ) {
            return@withLock false
        }

        val profileResult = repository.syncProfile()
        if (profileResult !is SyncResult.Success) return@withLock false

        val membershipsResult = repository.syncGroups()
        val currentSession = db.userDao().getUserSync()
        val sameSession = currentSession != null &&
            currentSession.id == requestedSession.id &&
            currentSession.token == requestedSession.token
        if (!NotificationNavigationPolicy.mayOpenAfterValidation(
                profileSyncSucceeded = profileResult is SyncResult.Success,
                membershipsSyncSucceeded = membershipsResult is SyncResult.Success,
                sameSession = sameSession
            )
        ) {
            return@withLock false
        }

        val refreshedUser = currentSession ?: return@withLock false
        val activeGroupIds = db.groupDao().getMyGroupsSync().map { it.id }
        val requestedGroupId = launchTarget.groupId?.takeIf { it in activeGroupIds }
        val authorizedGroupId = AcademicSessionSelection.resolveAuthorizedGroupId(
            savedGroupId = requestedGroupId ?: _selectedGroupId.value,
            defaultGroupId = refreshedUser.defaultGroupId,
            availableGroupIds = activeGroupIds
        )
        _selectedGroupId.value = authorizedGroupId
        prefs.edit().putString("selected_group_id_${refreshedUser.id}", authorizedGroupId).commit()
        _groupsSyncState.value = SyncState.Success()

        // Do not use setTab()/setSubScreen(): they synchronously launch the normal
        // entry-refresh set and would duplicate the targeted request below.
        val destination = launchTarget.destination
        val target = when (destination) {
            NotificationDestination.HOMEWORK -> NavigationTab.HOMEWORK to SubScreen.NONE
            NotificationDestination.EXAMS -> NavigationTab.EXAMS to SubScreen.NONE
            NotificationDestination.SCHEDULE -> NavigationTab.MORE to SubScreen.SCHEDULE
            NotificationDestination.VERSION_CHECK -> NavigationTab.MORE to SubScreen.VERSION_CHECK
            NotificationDestination.CHAT -> NavigationTab.MORE to SubScreen.GROUPS
            NotificationDestination.ISSUES -> NavigationTab.MORE to SubScreen.COMMUNITY_DECISIONS
        }
        _activeReadingBook.value = null
        _activeReadingInitialPage.value = null
        pdfReaderReturnDestination = null
        groupsReturnDestination = null
        sectionNavigationBackStack.clear()
        _isTeacherReportsOpen.value = false
        if (destination == NotificationDestination.HOMEWORK && !launchTarget.homeworkId.isNullOrBlank()) {
            _pendingHomeworkDeepLinkId.value = launchTarget.homeworkId
        }
        _currentTab.value = target.first
        _subScreen.value = target.second

        when (destination) {
            NotificationDestination.HOMEWORK -> syncHomeworks(authorizedGroupId, isRefresh = true)
            NotificationDestination.EXAMS -> syncExams(authorizedGroupId, isRefresh = true)
            NotificationDestination.SCHEDULE -> {
                syncSchedule(authorizedGroupId, isRefresh = true)
                loadScheduleData(authorizedGroupId)
            }
            NotificationDestination.VERSION_CHECK -> viewModelScope.launch {
                repository.getSystemVersion()
            }
            NotificationDestination.CHAT -> Unit // The fresh membership snapshot already populated this screen.
            NotificationDestination.ISSUES -> {
                loadCommunityDecisions(authorizedGroupId)
                loadScheduleProposals(authorizedGroupId)
            }
        }
        true
    }

    fun onAppResumed() {
        val now = System.currentTimeMillis()
        if (!hasSeenInitialResume) {
            hasSeenInitialResume = true
            lastForegroundGenerationCheckAt = now
            return
        }
        if (now - lastForegroundGenerationCheckAt < 10_000L) return
        lastForegroundGenerationCheckAt = now

        viewModelScope.launch {
            localSessionReady.await()
            dataGenerationReady.await()
            if (db.userDao().getUserSync() == null) return@launch
            // Keep the current Compose tree mounted while the background consistency
            // check runs. Replacing the root with the startup splash here discards
            // open dialogs and their in-progress drafts after Photo Picker / Camera.
            try {
                val purged = verifyServerDataGeneration()
                if (!purged && dataGenerationVerified && _autoSyncEnabled.value) {
                    repository.mutationQueue.triggerDrain()
                }
                if (!purged && PushTokenSyncManager.consumeRemoteMessagesDeletedResync(getApplication())) {
                    val activeGroup = getActiveGroupId()
                    if (activeGroup.isNotBlank()) {
                        syncHomeworks(activeGroup, isRefresh = true)
                        syncExams(activeGroup, isRefresh = true)
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        PushTokenSyncManager.syncLanguageAndPushToken(
                            context = getApplication(),
                            userId = db.userDao().getUserSync()?.id,
                            language = _appLanguage.value,
                            forcePushTokenSync = true
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("TanweerViewModel", "Foreground data-generation verification failed", e)
            }
        }
    }

    private suspend fun verifyServerDataGeneration(): Boolean = dataGenerationMutex.withLock {
        if (db.userDao().getUserSync() == null) {
            dataGenerationVerified = false
            repository.mutationQueue.isDrainAllowed = false
            return@withLock false
        }
        repository.mutationQueue.isDrainAllowed = false
        repository.mutationQueue.stopAndAwait()
        val versionResult = repository.getSystemVersion()
        val generation = versionResult.getOrNull()?.dataGeneration
        if (!versionResult.isSuccess || generation.isNullOrBlank()) {
            dataGenerationVerified = false
            return@withLock false
        }
        val purged = repository.checkAndApplyDataGeneration(getApplication(), generation)
        if (purged) {
            dataGenerationVerified = false
            resetUserScopedUiState()
            return@withLock true
        }
        dataGenerationVerified = true
        repository.mutationQueue.isDrainAllowed = true
        repository.mutationQueue.start()
        false
    }

    private fun resetUserScopedUiState() {
        currentActiveUserId = null
        _shouldShowCatchUpCard.value = false
        _lastOpenDate.value = todayDateStr
        _isNewAccountOrFirstLaunch.value = false
        _previousSessionTimestamp.value = System.currentTimeMillis()
        _selectedGroupId.value = ""
        _selectedDate.value = todayDateStr
        sectionNavigationBackStack.clear()
        _currentTab.value = NavigationTab.TODAY
        _subScreen.value = SubScreen.NONE
        _activeReadingBook.value = null
        _activeReadingInitialPage.value = null
        pdfReaderReturnDestination = null
        groupsReturnDestination = null
        _isUploadModalOpen.value = false
        _uploadInitialSubjectId.value = null
        _isAddHomeworkModalOpen.value = false
        _initialHomeworkDueDate.value = null
        _isAddExamModalOpen.value = false
        _initialExamDate.value = null
        _isAddEventModalOpen.value = false
        _initialEventDate.value = null
        _pendingDeepLinkChatGroupId.value = null
        _pendingDeepLinkMessageId.value = null
        _recoveryCodeDialog.value = null
        _searchQuery.value = ""
        _selectedKnowledgeBaseSubjectId.value = null
        _selectedAcademicYear.value = com.magd.tanweer.util.AcademicYearManager.getCurrentAcademicYear()
        _academicArchiveSyncState.value = SyncState.Idle
        _homeSyncState.value = SyncState.Idle
        _scheduleSyncState.value = SyncState.Idle
        _homeworkSyncState.value = SyncState.Idle
        _examsSyncState.value = SyncState.Idle
        _calendarSyncState.value = SyncState.Idle
        _calendarSyncMonthScope.value = null
        dayDetailsSyncRequestGeneration++
        _dayDetailsSyncState.value = SyncState.Idle
        _dayDetailsSyncGroupId.value = null
        _dayDetailsSyncDate.value = null
        _issuesSyncState.value = SyncState.Idle
        _eventsSyncState.value = SyncState.Idle
        librarySyncRequestGeneration++
        _librarySyncState.value = SyncState.Idle
        _librarySyncGradeId.value = null
        libraryNavigationRequestSequence++
        _libraryNavigationRequest.value = null
        _groupsSyncState.value = SyncState.Idle
        chatHistoryRequestGeneration++
        _chatHistorySyncState.value = SyncState.Idle
        _chatHistorySyncGroupId.value = null

        searchChatHistoryRequestGeneration++
        _searchChatHistorySyncState.value = SyncState.Idle
        _searchChatHistorySyncGroupId.value = null
        scheduleMetaRequestGeneration++
        scheduleMetaSourceGroupId = null
        _scheduleMetaGroupId.value = null
        _scheduleMetaSnapshotGroupId.value = null
        _scheduleMetaSyncState.value = SyncState.Idle
        _scheduleMeta.value = null
        _scheduleVersion.value = null
        scheduleProposalsRequestGeneration++
        scheduleProposalsSourceGroupId = null
        _scheduleProposalsGroupId.value = null
        _scheduleProposalsSnapshotGroupId.value = null
        _scheduleProposalsSyncState.value = SyncState.Idle
        _scheduleProposals.value = emptyList()
        groupMembersRequestGeneration++
        groupMembersSourceGroupId = null
        _groupMembersSnapshotGroupId.value = null
        groupCorrectionsRequestGeneration++
        groupCorrectionsSourceGroupId = null
        _groupCorrectionsSnapshotGroupId.value = null
        communityDecisionsRequestGeneration++
        communityDecisionsSourceGroupId = null
        teacherDashboardRequestGeneration++
        moderatorDashboardRequestGeneration++
        adminDashboardRequestGeneration++
        _groupMembersState.value = null
        _groupMembersError.value = null
        _isGroupMembersLoading.value = false
        _teacherDashboard.value = null
        _teacherDashboardError.value = null
        _moderatorDashboard.value = null
        _moderatorDashboardError.value = null
        _adminDashboard.value = null
        _adminDashboardError.value = null
        _adminTaMeta.value = null
        _adminTeacherAssignments.value = emptyList()
        _adminTaAuditReport.value = null
        _adminTaError.value = null
        _isAdminTaLoading.value = false
        attendanceStatusRequestGeneration++
        attendanceCheckInRequestGeneration++
        attendanceGroupsRequestGeneration++
        attendanceRosterRequestGeneration++
        attendanceMutationRequestGeneration++
        _myAttendanceStatus.value = null
        _attendanceStatusLoading.value = false
        _attendanceCheckInLoading.value = false
        _attendanceStatusError.value = null
        _attendanceGroups.value = emptyList()
        _attendanceGroupsLoading.value = false
        _attendanceGroupsError.value = null
        _attendanceRoster.value = null
        _attendanceRosterLoading.value = false
        _attendanceRosterError.value = null
        _attendanceSelectedGroupId.value = null
        _attendanceMutationLoading.value = false
        _groupCorrectionsError.value = null
        _communityDecisionsError.value = null
        _isGroupCorrectionsLoading.value = false
        _isCommunityDecisionsLoading.value = false
        _isTeacherDashboardLoading.value = false
        _isModeratorDashboardLoading.value = false
        _isAdminDashboardLoading.value = false
        activeNotificationsRequestGeneration++
        archivedNotificationsRequestGeneration++
        _myNotifications.value = emptyList()
        _myArchivedNotifications.value = emptyList()
        _myNotificationsSyncState.value = SyncState.Idle
        _myArchivedNotificationsSyncState.value = SyncState.Idle
        _groupCorrections.value = emptyList()
        _communityDecisions.value = emptyList()
        _communityDecisionsSnapshotGroupId.value = null
        _myRoleRequests.value = emptyList()
        _myProfileChangeRequests.value = emptyList()
        _profileChangeInbox.value = emptyList()
        _profileChangeRequestsError.value = null
        _myBugReports.value = emptyList()
        _bugReportsError.value = null
        _groupSyncScopeIds.value = emptyMap()
        connectionHelpReturnDestination = null
        connectionRetryContext = null
        _canRetryConnectionOperation.value = false
        pendingAuthRetry = null
        networkRecoveryCenter.clearDiagnostics()
    }

    private suspend fun refreshStartupAuxiliaryData(user: User, groupId: String, activeGroupIds: List<String>) = coroutineScope {
        val tasks = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

        tasks += async(Dispatchers.IO) {
            _myRoleRequests.value = repository.getMyRoleRequests()
        }

        tasks += async(Dispatchers.IO) {
            PushTokenSyncManager.syncLanguageAndPushToken(
                context = getApplication(),
                userId = user.id,
                language = _appLanguage.value
            )
            PushTokenSyncManager.fetchAndApplyNotificationPreferencesFromServer(getApplication())?.let { synced ->
                _notifyHomework.value = synced.notifyHomework
                _notifyExams.value = synced.notifyExams
                _notifySchedule.value = synced.notifySchedule
            }
            if (PushTokenSyncManager.consumeRemoteMessagesDeletedResync(getApplication()) && groupId.isNotBlank()) {
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
            }
        }

        // Pull recent chat history for every server-confirmed active membership.
        // No WebSocket is opened until the user enters that group's chat.
        activeGroupIds.distinct().forEach { activeGroupId ->
            tasks += async(Dispatchers.IO) {
                repository.syncGroupChatHistory(activeGroupId)
                Unit
            }
        }

        if (groupId.isNotBlank()) {
            if (groupMembersSourceGroupId != groupId) {
                groupMembersSourceGroupId = groupId
                _groupMembersState.value = null
                _groupMembersSnapshotGroupId.value = null
            }
            val membersRequestId = ++groupMembersRequestGeneration
            _groupMembersError.value = null
            _isGroupMembersLoading.value = true
            tasks += async(Dispatchers.IO) {
                try {
                    repository.getGroupMembers(groupId)
                        .onSuccess { data ->
                            if (membersRequestId == groupMembersRequestGeneration && getActiveGroupId() == groupId) {
                                if (data.success) {
                                    _groupMembersState.value = data
                                    _groupMembersSnapshotGroupId.value = groupId
                                } else _groupMembersError.value = AppLocaleManager.str(R.string.vm_group_members_server_err, "تعذر تحميل قائمة أعضاء المجموعة من الخادم.")
                            }
                        }
                        .onFailure { error ->
                            if (membersRequestId == groupMembersRequestGeneration && getActiveGroupId() == groupId) {
                                _groupMembersError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_members_load_err, "تعذر تحميل أعضاء المجموعة.")
                            }
                        }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (membersRequestId == groupMembersRequestGeneration && getActiveGroupId() == groupId) {
                        _groupMembersError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_members_load_err, "تعذر تحميل أعضاء المجموعة.")
                    }
                } finally {
                    if (membersRequestId == groupMembersRequestGeneration) _isGroupMembersLoading.value = false
                }
                Unit
            }

            tasks += async(Dispatchers.IO) {
                repository.getScheduleProposals(groupId).onSuccess { proposals ->
                    if (getActiveGroupId() == groupId) _scheduleProposals.value = proposals
                }
                Unit
            }

            if (groupCorrectionsSourceGroupId != groupId) {
                groupCorrectionsSourceGroupId = groupId
                _groupCorrectionsSnapshotGroupId.value = null
                _groupCorrections.value = emptyList()
            }
            val correctionsRequestId = ++groupCorrectionsRequestGeneration
            _groupCorrectionsError.value = null
            _isGroupCorrectionsLoading.value = true
            tasks += async(Dispatchers.IO) {
                try {
                    repository.getGroupCorrections(groupId)
                        .onSuccess { corrections ->
                            if (correctionsRequestId == groupCorrectionsRequestGeneration && getActiveGroupId() == groupId) {
                                _groupCorrections.value = corrections
                                _groupCorrectionsSnapshotGroupId.value = groupId
                            }
                        }
                        .onFailure { error ->
                            if (correctionsRequestId == groupCorrectionsRequestGeneration && getActiveGroupId() == groupId) {
                                _groupCorrectionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_corr_load_err, "تعذر تحميل طلبات التصويب")
                            }
                        }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (correctionsRequestId == groupCorrectionsRequestGeneration && getActiveGroupId() == groupId) {
                        _groupCorrectionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_corr_load_err, "تعذر تحميل طلبات التصويب")
                    }
                } finally {
                    if (correctionsRequestId == groupCorrectionsRequestGeneration) _isGroupCorrectionsLoading.value = false
                }
                Unit
            }

            if (communityDecisionsSourceGroupId != groupId) {
                communityDecisionsSourceGroupId = groupId
                _communityDecisions.value = emptyList()
            }
            val decisionsRequestId = ++communityDecisionsRequestGeneration
            _communityDecisionsError.value = null
            _isCommunityDecisionsLoading.value = true
            tasks += async(Dispatchers.IO) {
                try {
                    repository.getCommunityDecisions(groupId)
                        .onSuccess { decisions ->
                            if (decisionsRequestId == communityDecisionsRequestGeneration && getActiveGroupId() == groupId) {
                                _communityDecisions.value = decisions
                            }
                        }
                        .onFailure { error ->
                            if (decisionsRequestId == communityDecisionsRequestGeneration && getActiveGroupId() == groupId) {
                                _communityDecisionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_decisions_load_err, "تعذر تحميل القرارات الجماعية")
                            }
                        }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (decisionsRequestId == communityDecisionsRequestGeneration && getActiveGroupId() == groupId) {
                        _communityDecisionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_decisions_load_err, "تعذر تحميل القرارات الجماعية")
                    }
                } finally {
                    if (decisionsRequestId == communityDecisionsRequestGeneration) _isCommunityDecisionsLoading.value = false
                }
                Unit
            }

            tasks += async(Dispatchers.IO) {
                repository.getScheduleMetaAndSlots(groupId).onSuccess { schedule ->
                    if (getActiveGroupId() == groupId) {
                        _scheduleMeta.value = schedule.meta
                        _scheduleVersion.value = schedule.version
                    }
                }
                Unit
            }
        }

        when (user.role.uppercase(Locale.ROOT)) {
            "TEACHER" -> {
                val requestId = ++teacherDashboardRequestGeneration
                _teacherDashboardError.value = null
                _isTeacherDashboardLoading.value = true
                tasks += async(Dispatchers.IO) { runTeacherDashboardRequest(user, requestId) }
            }
            "MODERATOR" -> {
                val requestId = ++moderatorDashboardRequestGeneration
                _moderatorDashboardError.value = null
                _isModeratorDashboardLoading.value = true
                tasks += async(Dispatchers.IO) { runModeratorDashboardRequest(user, requestId) }
            }
            "ADMIN" -> {
                val requestId = ++adminDashboardRequestGeneration
                _adminDashboardError.value = null

                _isAdminDashboardLoading.value = true
                tasks += async(Dispatchers.IO) { runAdminDashboardRequest(user, requestId) }
            }
        }

        tasks.awaitAll()
    }

    private fun applyStartupSyncResult(result: SyncResult, groupId: String, gradeId: Int?) {
        val resolvedState = when (result) {
            is SyncResult.Success -> SyncState.Success()
            is SyncResult.Offline -> SyncState.OfflineCached()
            is SyncResult.Error -> SyncState.Error(result.message, result.isNetworkError)
        }

        // syncInitial returns Success only when the server-backed startup snapshots complete.
        // Bind that result to the resolved active group so a previous group's result cannot
        // authorize this group's empty-state UI.
        if (groupId.isNotBlank()) {
            listOf(
                GroupSyncSource.CONTENTS,
                GroupSyncSource.HOME,
                GroupSyncSource.SCHEDULE,
                GroupSyncSource.HOMEWORKS,
                GroupSyncSource.EXAMS,
                GroupSyncSource.CALENDAR,
                GroupSyncSource.ISSUES,
                GroupSyncSource.EVENTS
            ).forEach { source -> beginGroupSync(source, groupId) }
        }

        _sectionContentsSyncState.value = resolvedState
        _homeSyncState.value = resolvedState
        _scheduleSyncState.value = resolvedState
        _homeworkSyncState.value = resolvedState
        _examsSyncState.value = resolvedState
        _calendarSyncState.value = resolvedState
        _issuesSyncState.value = resolvedState
        _eventsSyncState.value = resolvedState
        _academicArchiveSyncState.value = resolvedState
        _librarySyncState.value = resolvedState
        _librarySyncGradeId.value = gradeId
        _groupsSyncState.value = resolvedState
    }
    private fun getActiveGroupId(): String = _selectedGroupId.value

    // =========================================================================
    // NAVIGATION & ON-DEMAND SYNCING
    // =========================================================================

    private fun syncTabOnEntry(tab: NavigationTab) {
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        when (tab) {
            NavigationTab.TODAY -> {
                syncHome(groupId, _selectedDate.value, isRefresh = true)
                syncSchedule(groupId, isRefresh = true)
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
                syncEvents(groupId, isRefresh = true)
            }
            NavigationTab.CALENDAR -> {
                syncCalendar(groupId, isRefresh = true)
                syncEvents(groupId, isRefresh = true)
            }
            NavigationTab.HOMEWORK -> syncHomeworks(groupId, isRefresh = true)
            NavigationTab.EXAMS -> syncExams(groupId, isRefresh = true)
            NavigationTab.ISSUES -> syncIssues(groupId, isRefresh = true)
            NavigationTab.MORE -> {
                syncGroups(isRefresh = true)
                syncEvents(groupId, isRefresh = true)
            }
        }
    }

    private fun syncSubScreenOnEntry(screen: SubScreen) {
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        when (screen) {
            SubScreen.NONE -> syncTabOnEntry(_currentTab.value)
            SubScreen.EXTRA_SECTIONS_HUB -> {
                syncGroups(isRefresh = true)
                syncEvents(groupId, isRefresh = true)
            }
            SubScreen.SCHEDULE -> {
                syncSchedule(groupId, isRefresh = true)
                loadScheduleData()
            }
            SubScreen.GROUPS -> syncGroups(isRefresh = true)
            SubScreen.PRIVATE_CHATS -> Unit // The inbox screen owns its account-scoped refresh lifecycle.
            SubScreen.LIBRARY, SubScreen.STORAGE_MANAGER ->
                // Respect ETag / Last-Modified / contentHash on screen entry; manual refresh button passes isRefresh = true.
                syncBooks(0, isRefresh = false)

            SubScreen.TIMELINE -> {
                syncSectionContents(groupId, isRefresh = true)
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
            }

            SubScreen.SUBJECT_KNOWLEDGE_BASE -> {
                syncSectionContents(groupId, isRefresh = true)
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
                // The unified subject workspace also displays the class's
                // questions/discussions; refresh them on entry as well.
                syncIssues(groupId, isRefresh = true)
            }

            SubScreen.ACADEMIC_HISTORY -> syncAcademicArchive(isRefresh = true)
            SubScreen.ABOUT, SubScreen.PRIVACY, SubScreen.BUG_REPORT -> Unit
            SubScreen.ATTENDANCE -> loadAttendanceScreen()

            SubScreen.SEARCH -> {
                syncSectionContents(groupId, isRefresh = true)
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
                syncIssues(groupId, isRefresh = true)
                syncEvents(groupId, isRefresh = true)
                syncBooks(currentUser.value?.gradeId ?: 10, isRefresh = true)
                syncGroups(isRefresh = true)
            }

            SubScreen.WHAT_DID_I_MISS -> {
                syncSectionContents(groupId, isRefresh = true)
                syncHomeworks(groupId, isRefresh = true)
                syncExams(groupId, isRefresh = true)
                syncEvents(groupId, isRefresh = true)
                syncSchedule(groupId, isRefresh = true)
            }

            SubScreen.EVENTS -> syncEvents(groupId, isRefresh = true)

            SubScreen.COMMUNITY_DECISIONS -> {
                loadCommunityDecisions(groupId)
                loadScheduleProposals()
            }

            SubScreen.TEACHER_DASHBOARD -> loadTeacherDashboard()
            SubScreen.MODERATOR_DASHBOARD -> {
                loadModeratorDashboard()
                loadGroupCorrections(groupId)
                loadCommunityDecisions(groupId)
                loadGroupMembers(groupId)
                loadScheduleProposals()
            }
            SubScreen.ADMIN_DASHBOARD -> loadAdminDashboard()

            SubScreen.PROFILE, SubScreen.SETTINGS -> viewModelScope.launch {
                repository.syncProfile()
            }

            SubScreen.NOTIFICATIONS -> {
                loadMyNotifications()
                loadMyNotifications(archived = true)
            }

            SubScreen.VERSION_CHECK -> viewModelScope.launch {
                repository.getSystemVersion()
            }

            SubScreen.CONNECTION_HELP -> runConnectionDiagnosis(
                operationName = connectionRetryContext?.operationName ?: "connection_help_screen",
                includeRetryOperationAction = _canRetryConnectionOperation.value
            )

            SubScreen.PDF_VIEWER, SubScreen.SIMULATIONS, SubScreen.TANBOARD -> Unit
        }
    }

    private fun syncCurrentDestinationOnEntry() {
        if (_subScreen.value == SubScreen.NONE) {
            syncTabOnEntry(_currentTab.value)
        } else {
            syncSubScreenOnEntry(_subScreen.value)
        }
    }

    fun setTab(tab: NavigationTab) {
        groupsReturnDestination = null
        sectionNavigationBackStack.clear()
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _currentTab.value = tab
        _subScreen.value = SubScreen.NONE
        syncTabOnEntry(tab)
    }

    fun setSubScreen(screen: SubScreen) {
        groupsReturnDestination = null
        val currentScreen = _subScreen.value
        if (screen != currentScreen) {
            when {
                SubScreenBackStackPolicy.shouldClearOnTarget(screen) -> {
                    sectionNavigationBackStack.clear()
                }
                else -> {
                    // Collapse direct two-step ping-pong cycles (e.g., About <-> Privacy) if user toggles back via card.
                    val last = sectionNavigationBackStack.lastOrNull()
                    if (last != null && last.openedScreen == currentScreen && last.originSubScreen == screen) {
                        sectionNavigationBackStack.removeAt(sectionNavigationBackStack.lastIndex)
                    } else {
                        SubScreenBackStackPolicy.createReturnDestination(
                            openedScreen = screen,
                            originSubScreen = currentScreen,
                            currentTab = _currentTab.value,
                            selectedGroupId = _selectedGroupId.value,
                            knowledgeBaseSubjectId = _selectedKnowledgeBaseSubjectId.value
                        )?.let { entry ->
                            sectionNavigationBackStack.add(entry)
                            if (sectionNavigationBackStack.size > 24) {
                                sectionNavigationBackStack.removeAt(0)
                            }
                        }
                    }
                }
            }
        }
        navigateToSubScreen(screen)
    }

    /** Opens the Library with a one-shot grade/subject filter supplied by a contextual action. */
    fun openLibrary(gradeId: Int, subjectId: String? = null) {
        val resolvedGradeId = gradeId.takeIf { it > 0 } ?: currentUser.value?.gradeId ?: 10
        _libraryNavigationRequest.value = LibraryNavigationRequest(
            requestId = ++libraryNavigationRequestSequence,
            gradeId = resolvedGradeId,
            subjectId = subjectId?.trim()?.takeIf { it.isNotEmpty() }
        )
        setSubScreen(SubScreen.LIBRARY)
    }

    fun consumeLibraryNavigationRequest(requestId: Long) {
        if (_libraryNavigationRequest.value?.requestId == requestId) {
            _libraryNavigationRequest.value = null
        }
    }

    /** Opens the member-management group list while retaining the moderator dashboard as Back's source. */
    fun openGroupsFromModeratorDashboard() {
        val origin = _subScreen.value
        groupsReturnDestination = if (origin == SubScreen.MODERATOR_DASHBOARD) {
            GroupsReturnDestination(subScreen = origin, currentTab = _currentTab.value)
        } else {
            null
        }
        navigateToSubScreen(SubScreen.GROUPS)
    }

    private fun navigateToSubScreen(screen: SubScreen) {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _subScreen.value = screen
        syncSubScreenOnEntry(screen)
    }

    fun navigateBack() {
        if (_activeReadingBook.value != null) {
            closePdfReader()
            return
        }
        val previousScreen = _subScreen.value
        if (previousScreen == SubScreen.CONNECTION_HELP) {
            connectionRetryContext = null
            _canRetryConnectionOperation.value = false
            val returnDest = connectionHelpReturnDestination
            connectionHelpReturnDestination = null
            if (returnDest != null) {
                _currentTab.value = returnDest.first
                _subScreen.value = returnDest.second
            } else {
                _subScreen.value = SubScreen.SETTINGS
            }
            if (_subScreen.value != previousScreen) {
                syncCurrentDestinationOnEntry()
            }
            return
        }
        if (previousScreen == SubScreen.GROUPS && groupsReturnDestination?.subScreen == SubScreen.MODERATOR_DASHBOARD) {
            val returnDestination = GroupsNavigationPolicy.resolve(
                origin = groupsReturnDestination,
                fallbackTab = _currentTab.value
            )
            groupsReturnDestination = null
            _currentTab.value = returnDestination.currentTab
            _subScreen.value = returnDestination.subScreen
            if (_subScreen.value != previousScreen) {
                syncCurrentDestinationOnEntry()
            }
            return
        }

        val sectionReturnDestination = SubScreenBackStackPolicy.resolve(
            candidate = sectionNavigationBackStack.lastOrNull(),
            currentScreen = previousScreen
        )

        if (sectionReturnDestination != null) {
            sectionNavigationBackStack.removeAt(sectionNavigationBackStack.lastIndex)
            _currentTab.value = sectionReturnDestination.currentTab
            _selectedGroupId.value = sectionReturnDestination.selectedGroupId
            if (sectionReturnDestination.selectedGroupId.isNotBlank()) {
                persistSelectedGroup(sectionReturnDestination.selectedGroupId)
            }
            _selectedKnowledgeBaseSubjectId.value = sectionReturnDestination.knowledgeBaseSubjectId
            _subScreen.value = sectionReturnDestination.originSubScreen
        } else {
            if (sectionNavigationBackStack.isNotEmpty()) {
                // Discard stale or mismatched route entries instead of creating a loop.
                sectionNavigationBackStack.clear()
            }
            when (_subScreen.value) {
                SubScreen.NONE -> {
                    // Already on root screen.
                }
                SubScreen.EXTRA_SECTIONS_HUB -> {
                    _subScreen.value = SubScreen.NONE
                }
                SubScreen.TIMELINE,
                SubScreen.SEARCH,
                SubScreen.WHAT_DID_I_MISS,
                SubScreen.SUBJECT_KNOWLEDGE_BASE,
                SubScreen.ACADEMIC_HISTORY,
                SubScreen.TEACHER_DASHBOARD,
                SubScreen.MODERATOR_DASHBOARD,
                SubScreen.ADMIN_DASHBOARD,
                SubScreen.COMMUNITY_DECISIONS,
                SubScreen.EVENTS,
                SubScreen.VERSION_CHECK,
                SubScreen.STORAGE_MANAGER,
                SubScreen.SIMULATIONS,
                SubScreen.TANBOARD -> {
                    _subScreen.value = SubScreen.EXTRA_SECTIONS_HUB
                }
                SubScreen.NOTIFICATIONS -> {
                    _subScreen.value = SubScreen.PROFILE
                }
                SubScreen.PRIVATE_CHATS,
                SubScreen.GROUPS -> {
                    val returnDestination = GroupsNavigationPolicy.resolve(
                        origin = groupsReturnDestination,
                        fallbackTab = _currentTab.value
                    )
                    groupsReturnDestination = null
                    _currentTab.value = returnDestination.currentTab
                    _subScreen.value = returnDestination.subScreen
                }
                SubScreen.BUG_REPORT -> {
                    _subScreen.value = SubScreen.PROFILE
                }
                SubScreen.ATTENDANCE -> {
                    _subScreen.value = if (currentUser.value?.role.equals("ADMIN", ignoreCase = true)) {
                        SubScreen.ADMIN_DASHBOARD
                    } else {
                        SubScreen.TEACHER_DASHBOARD
                    }
                }
                SubScreen.ABOUT,
                SubScreen.PRIVACY -> {
                    _subScreen.value = SubScreen.SETTINGS
                }
                SubScreen.CONNECTION_HELP -> {
                    _subScreen.value = SubScreen.SETTINGS
                }
                SubScreen.LIBRARY,
                SubScreen.SCHEDULE,
                SubScreen.PROFILE,
                SubScreen.SETTINGS -> {
                    _subScreen.value = SubScreen.NONE
                }
                SubScreen.PDF_VIEWER -> {
                    closePdfReader()
                }
            }
        }
        if (previousScreen != SubScreen.PDF_VIEWER && _subScreen.value != previousScreen) {
            syncCurrentDestinationOnEntry()
        }
    }

    fun openBookInPdfReader(book: BookItem, targetPage: Int? = null) {
        if (pdfReaderReturnDestination == null) {
            pdfReaderReturnDestination = PdfReaderReturnDestination(
                subScreen = _subScreen.value,
                currentTab = _currentTab.value,
                knowledgeBaseSubjectId = _selectedKnowledgeBaseSubjectId.value
            )
        }
        _activeReadingBook.value = book
        _activeReadingInitialPage.value = targetPage
        _subScreen.value = SubScreen.PDF_VIEWER
    }

    fun closePdfReader() {
        val returnDestination = PdfReaderNavigationPolicy.resolve(
            origin = pdfReaderReturnDestination,
            fallbackTab = _currentTab.value
        )
        _activeReadingBook.value = null
        _activeReadingInitialPage.value = null
        pdfReaderReturnDestination = null
        _currentTab.value = returnDestination.currentTab
        _selectedKnowledgeBaseSubjectId.value = returnDestination.knowledgeBaseSubjectId
        _subScreen.value = returnDestination.subScreen

        if (returnDestination.subScreen == SubScreen.NONE) {
            syncTabOnEntry(returnDestination.currentTab)
        } else {
            syncSubScreenOnEntry(returnDestination.subScreen)
        }
    }
    fun setSelectedGroup(groupId: String) {
        if (groupId.isBlank()) return
        _selectedGroupId.value = groupId
        persistSelectedGroup(groupId)
        // Re-run the active destination's source syncs for the newly selected group.
        // A previous group's Success state must not authorize an empty state here.
        syncCurrentDestinationOnEntry()
    }

    fun setSelectedDate(date: String) {
        if (!AcademicSessionSelection.isValidIsoDate(date)) return
        _selectedDate.value = date
        persistSelectedStudyDate(date)
        syncHome(getActiveGroupId(), date, isRefresh = true)
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun openUploadDialog(subjectId: String? = null) {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _uploadInitialSubjectId.value = subjectId
        _isUploadModalOpen.value = true
    }

    fun closeUploadDialog() {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _isUploadModalOpen.value = false
        _uploadInitialSubjectId.value = null
    }

    fun openAddHomeworkDialog(initialDate: String? = null) {
        if (!com.magd.tanweer.ui.screens.HomeworkOwnershipPolicy.canCreateHomework(currentUser.value)) {
            return
        }
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _initialHomeworkDueDate.value = initialDate ?: _selectedDate.value
        _composerEditingHomeworkId.value = null
        _composerDraftId.value = null
        _isHomeworkComposerOpen.value = true
        setTab(NavigationTab.HOMEWORK)
    }

    fun closeAddHomeworkDialog() {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _isAddHomeworkModalOpen.value = false
        _isHomeworkComposerOpen.value = false
        _composerEditingHomeworkId.value = null
        _composerDraftId.value = null
        _initialHomeworkDueDate.value = null
    }

    fun openHomeworkComposer(
        editHomeworkId: String? = null,
        draftId: String? = null,
        initialDueDate: String? = null
    ) {
        if (!com.magd.tanweer.ui.screens.HomeworkOwnershipPolicy.canCreateHomework(currentUser.value)) {
            return
        }
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _composerEditingHomeworkId.value = editHomeworkId
        _composerDraftId.value = draftId
        _initialHomeworkDueDate.value = initialDueDate ?: _selectedDate.value
        _isHomeworkComposerOpen.value = true
    }

    fun closeHomeworkComposer() {
        _isHomeworkComposerOpen.value = false
        _composerEditingHomeworkId.value = null
        _composerDraftId.value = null
        _initialHomeworkDueDate.value = null
    }

    fun openTeacherReports() {
        if (!com.magd.tanweer.ui.screens.HomeworkOwnershipPolicy.canCreateHomework(currentUser.value)) {
            return
        }
        _isTeacherReportsOpen.value = true
        setTab(NavigationTab.HOMEWORK)
    }

    fun closeTeacherReports() {
        _isTeacherReportsOpen.value = false
    }

    fun openHomeworkFromNotification(homeworkId: String, groupId: String? = null) {
        val cleanHwId = homeworkId.trim()
        if (cleanHwId.isBlank()) return
        if (!groupId.isNullOrBlank() && _selectedGroupId.value != groupId) {
            setSelectedGroup(groupId)
        }
        _pendingHomeworkDeepLinkId.value = cleanHwId
        _isTeacherReportsOpen.value = false
        setTab(NavigationTab.HOMEWORK)
    }

    fun consumeHomeworkDeepLink() {
        _pendingHomeworkDeepLinkId.value = null
    }

    fun recordLessonProgress(
        contentId: String,
        groupId: String,
        viewedPageIds: List<String> = emptyList(),
        totalPagesCount: Int = 0
    ) {
        val studentId = currentUser.value?.id?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            homeworkV2Repository.recordLessonProgress(
                contentId = contentId,
                studentId = studentId,
                groupId = groupId,
                viewedPageIds = viewedPageIds,
                totalPagesCount = totalPagesCount
            )
        }
    }

    fun recordLessonPageView(
        contentId: String,
        pageId: String,
        groupId: String,
        totalPagesCountHint: Int = 0,
        viewReceipt: String? = null,
        attachmentUrl: String? = null
    ) {
        val studentId = currentUser.value?.id?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            homeworkV2Repository.recordLessonPageView(
                contentId = contentId,
                pageId = pageId,
                studentId = studentId,
                groupId = groupId,
                totalPagesCountHint = totalPagesCountHint,
                preIssuedViewReceipt = viewReceipt,
                attachmentUrl = attachmentUrl
            )
        }
    }

    fun flushPendingHomeworkSubmissions() {
        val studentId = currentUser.value?.id?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            homeworkV2Repository.flushPendingSubmissions(studentId)
        }
    }

    fun registerPushTokenWithServer(token: String?) {
        val clean = token?.trim()?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            homeworkV2Repository.registerPushToken(
                pushToken = clean,
                appVersion = com.magd.tanweer.BuildConfig.VERSION_NAME,
                language = _appLanguage.value
            )
        }
    }

    fun openAddExamDialog(initialDate: String? = null) {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _initialExamDate.value = initialDate ?: _selectedDate.value
        _isAddExamModalOpen.value = true
        setTab(NavigationTab.EXAMS)
    }

    fun closeAddExamDialog() {
        triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
        _isAddExamModalOpen.value = false
        _initialExamDate.value = null
    }

    fun openAddEventDialog(initialDate: String? = null) {
        _initialEventDate.value = initialDate ?: _selectedDate.value
        _isAddEventModalOpen.value = true
        setSubScreen(SubScreen.EVENTS)
    }

    fun closeAddEventDialog() {
        _isAddEventModalOpen.value = false
        _initialEventDate.value = null
    }

    fun dismissRecoveryDialog() {
        _recoveryCodeDialog.value = null
    }

    // =========================================================================
    // SYNC METHODS (Server -> Room -> Compose)
    // =========================================================================

    @Synchronized
    private fun beginGroupSync(source: GroupSyncSource, groupId: String): Int {
        val requestId = (groupSyncGenerations[source] ?: 0) + 1
        groupSyncGenerations[source] = requestId
        _groupSyncScopeIds.value = _groupSyncScopeIds.value + (source to groupId)
        return requestId
    }

    @Synchronized
    private fun isCurrentGroupSync(source: GroupSyncSource, groupId: String, requestId: Int): Boolean =
        groupSyncGenerations[source] == requestId && _groupSyncScopeIds.value[source] == groupId

    private fun launchGroupScopedSync(
        source: GroupSyncSource,
        groupId: String,
        state: MutableStateFlow<SyncState>,
        isRefresh: Boolean,
        dataLabel: String,
        syncOperation: suspend () -> SyncResult
    ) {
        if (!_autoSyncEnabled.value && !isRefresh) return

        val requestId = beginGroupSync(source, groupId)
        if (groupId.isBlank()) {
            state.value = SyncState.Error(AppLocaleManager.str(R.string.vm_no_active_group_sync, "لا توجد شعبة نشطة لمزامنة %1\$s", dataLabel), false)
            return
        }

        state.value = if (isRefresh) SyncState.Refreshing else SyncState.Loading
        viewModelScope.launch {
            try {
                val result = syncOperation()
                if (!isCurrentGroupSync(source, groupId, requestId)) return@launch
                state.value = when (result) {
                    is SyncResult.Success -> SyncState.Success()
                    is SyncResult.Offline -> SyncState.OfflineCached()
                    is SyncResult.Error -> SyncState.Error(result.message, result.isNetworkError)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrentGroupSync(source, groupId, requestId)) {
                    state.value = SyncState.Error(error.message ?: AppLocaleManager.str(R.string.vm_sync_failed_label, "تعذر مزامنة %1\$s", dataLabel), false)
                }
            }
        }
    }

    /**
     * Refreshes the active group's complete lesson snapshot for screens whose content
     * spans more than the currently selected day (timeline, search and knowledge base).
     */
    fun syncSectionContents(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.CONTENTS,
            groupId = groupId,
            state = _sectionContentsSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_lessons, "الدروس")
        ) { repository.syncContents(groupId) }
    }

    /**
     * Pulls the account-wide academic archive and the snapshots for every active group.
     * This is intentionally separate from day-scoped sync so historical years stay current.
     */
    fun syncAcademicArchive(isRefresh: Boolean = false) {
        if (!_autoSyncEnabled.value && !isRefresh) return
        viewModelScope.launch {
            _academicArchiveSyncState.value =
                if (isRefresh) SyncState.Refreshing else SyncState.Loading
            when (val result = repository.syncStudentAcademicArchive(_selectedDate.value.take(7))) {
                is SyncResult.Success -> _academicArchiveSyncState.value = SyncState.Success()
                is SyncResult.Offline -> _academicArchiveSyncState.value = SyncState.OfflineCached()
                is SyncResult.Error -> _academicArchiveSyncState.value =
                    SyncState.Error(result.message, result.isNetworkError)
            }
        }
    }

    fun syncInitialData(groupId: String, date: String, isExplicitAction: Boolean = false) {
        if (!_autoSyncEnabled.value && !isExplicitAction) return
        val homeRequestId = beginGroupSync(GroupSyncSource.HOME, groupId)
        val scheduleRequestId = beginGroupSync(GroupSyncSource.SCHEDULE, groupId)
        if (groupId.isBlank()) {
            _homeSyncState.value = SyncState.Error(AppLocaleManager.str(R.string.vm_no_active_group_today, "لا توجد شعبة نشطة لمزامنة بيانات اليوم"), false)
            _scheduleSyncState.value = SyncState.Error(AppLocaleManager.str(R.string.vm_no_active_group_schedule, "لا توجد شعبة نشطة لمزامنة الجدول"), false)
            return
        }
        _homeSyncState.value = SyncState.Loading
        _scheduleSyncState.value = SyncState.Loading
        viewModelScope.launch {
            try {
                when (val result = repository.syncInitial(groupId, date)) {
                    is SyncResult.Success -> {
                        if (isCurrentGroupSync(GroupSyncSource.HOME, groupId, homeRequestId)) {
                            _homeSyncState.value = SyncState.Success()
                        }
                        if (isCurrentGroupSync(GroupSyncSource.SCHEDULE, groupId, scheduleRequestId)) {
                            _scheduleSyncState.value = SyncState.Success()
                        }
                    }
                    is SyncResult.Offline -> {
                        if (isCurrentGroupSync(GroupSyncSource.HOME, groupId, homeRequestId)) {
                            _homeSyncState.value = SyncState.OfflineCached()
                        }
                        if (isCurrentGroupSync(GroupSyncSource.SCHEDULE, groupId, scheduleRequestId)) {
                            _scheduleSyncState.value = SyncState.OfflineCached()
                        }
                    }
                    is SyncResult.Error -> {
                        if (isCurrentGroupSync(GroupSyncSource.HOME, groupId, homeRequestId)) {
                            _homeSyncState.value = SyncState.Error(result.message, result.isNetworkError)
                        }
                        if (isCurrentGroupSync(GroupSyncSource.SCHEDULE, groupId, scheduleRequestId)) {
                            _scheduleSyncState.value = SyncState.Error(result.message, result.isNetworkError)
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrentGroupSync(GroupSyncSource.HOME, groupId, homeRequestId)) {
                    _homeSyncState.value = SyncState.Error(error.message ?: AppLocaleManager.str(R.string.vm_today_sync_failed, "تعذر مزامنة بيانات اليوم"), false)
                }
                if (isCurrentGroupSync(GroupSyncSource.SCHEDULE, groupId, scheduleRequestId)) {
                    _scheduleSyncState.value = SyncState.Error(error.message ?: AppLocaleManager.str(R.string.vm_schedule_sync_failed, "تعذر مزامنة الجدول"), false)
                }
            }
        }
    }

    fun syncHome(groupId: String = getActiveGroupId(), date: String = _selectedDate.value, isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.HOME,
            groupId = groupId,
            state = _homeSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_today, "بيانات اليوم")
        ) { repository.syncDay(groupId, date) }
    }

    fun syncSchedule(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.SCHEDULE,
            groupId = groupId,
            state = _scheduleSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_schedule, "الجدول")
        ) { repository.syncSchedule(groupId) }
    }

    fun syncHomeworks(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.HOMEWORKS,
            groupId = groupId,
            state = _homeworkSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_homeworks, "الواجبات")
        ) { repository.syncHomeworks(groupId) }
    }

    fun syncExams(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.EXAMS,
            groupId = groupId,
            state = _examsSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_exams, "الاختبارات")
        ) { repository.syncExams(groupId) }
    }

    fun syncCalendar(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        val month = _calendarSyncMonthScope.value
            ?: SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
        syncCalendarMonth(groupId, month, isRefresh)
    }

    fun syncCalendarMonth(groupId: String = getActiveGroupId(), month: String, isRefresh: Boolean = false) {
        val requestedMonth = month.trim()
        val monthChanged = _calendarSyncMonthScope.value != requestedMonth
        if (monthChanged) {
            _calendarSyncMonthScope.value = requestedMonth.takeIf { it.isNotBlank() }
            // A success for another month cannot confirm this month's contents.
            _calendarSyncState.value = SyncState.Idle
        }
        if (!_autoSyncEnabled.value && !isRefresh) {
            // Invalidate an older request even when automatic sync is disabled.
            if (monthChanged) beginGroupSync(GroupSyncSource.CALENDAR, groupId)
            return
        }
        launchGroupScopedSync(
            source = GroupSyncSource.CALENDAR,
            groupId = groupId,
            state = _calendarSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_calendar, "التقويم")
        ) { repository.syncCalendarMonth(groupId, requestedMonth) }
    }

    fun syncDayDetails(groupId: String = getActiveGroupId(), date: String) {
        if (groupId.isBlank() || date.isBlank()) {
            dayDetailsSyncRequestGeneration++
            _dayDetailsSyncGroupId.value = null
            _dayDetailsSyncDate.value = null
            _dayDetailsSyncState.value = SyncState.Idle
            return
        }

        val requestId = ++dayDetailsSyncRequestGeneration
        _dayDetailsSyncGroupId.value = groupId
        _dayDetailsSyncDate.value = date
        _dayDetailsSyncState.value = SyncState.Loading

        viewModelScope.launch {
            try {
                when (val result = repository.syncDay(groupId, date)) {
                    is SyncResult.Success -> {
                        if (requestId == dayDetailsSyncRequestGeneration) {
                            _dayDetailsSyncState.value = SyncState.Success()
                        }
                    }
                    is SyncResult.Offline -> {
                        if (requestId == dayDetailsSyncRequestGeneration) {
                            _dayDetailsSyncState.value = SyncState.OfflineCached()
                        }
                    }
                    is SyncResult.Error -> {
                        if (requestId == dayDetailsSyncRequestGeneration) {
                            _dayDetailsSyncState.value = SyncState.Error(result.message, result.isNetworkError)
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == dayDetailsSyncRequestGeneration) {
                    _dayDetailsSyncState.value = SyncState.Error(getApplication<Application>().getString(com.magd.tanweer.R.string.calendar_day_sync_failed), false)
                }
            }
        }
    }

    fun toggleExamCompletion(examId: String, isCompleted: Boolean) {
        viewModelScope.launch {
            repository.toggleExamCompletion(examId, isCompleted)
        }
    }

    fun syncIssues(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.ISSUES,
            groupId = groupId,
            state = _issuesSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_issues, "الاستفسارات")
        ) { repository.syncIssues(groupId) }
    }

    fun syncEvents(groupId: String = getActiveGroupId(), isRefresh: Boolean = false) {
        launchGroupScopedSync(
            source = GroupSyncSource.EVENTS,
            groupId = groupId,
            state = _eventsSyncState,
            isRefresh = isRefresh,
            dataLabel = AppLocaleManager.str(R.string.vm_label_events, "الفعاليات")
        ) { repository.syncEvents(groupId) }
    }

    fun syncGroups(isRefresh: Boolean = false) {
        if (!_autoSyncEnabled.value && !isRefresh) return
        viewModelScope.launch {
            _groupsSyncState.value = if (isRefresh) SyncState.Refreshing else SyncState.Loading
            when (val result = repository.syncGroups()) {
                is SyncResult.Success -> _groupsSyncState.value = SyncState.Success()
                is SyncResult.Offline -> _groupsSyncState.value = SyncState.OfflineCached()
                is SyncResult.Error -> _groupsSyncState.value = SyncState.Error(result.message, result.isNetworkError)
            }
        }
    }

    fun syncBooks(gradeId: Int? = null, isRefresh: Boolean = false, onResult: ((Boolean, String) -> Unit)? = null) {
        if (!_autoSyncEnabled.value && !isRefresh && onResult == null) return
        val targetGrade = gradeId ?: currentUser.value?.gradeId ?: 10
        val requestId = ++librarySyncRequestGeneration
        viewModelScope.launch {
            _librarySyncGradeId.value = targetGrade
            _librarySyncState.value = if (isRefresh) SyncState.Refreshing else SyncState.Loading
            try {
                when (val result = repository.syncBooks(targetGrade, forceRefresh = isRefresh)) {
                    is SyncResult.Success -> if (requestId == librarySyncRequestGeneration) {
                        _librarySyncState.value = SyncState.Success()
                        onResult?.invoke(true, AppLocaleManager.str(R.string.vm_books_synced_ok, "تمت مزامنة الكتب الدراسية بنجاح ✨"))
                    }
                    is SyncResult.Offline -> if (requestId == librarySyncRequestGeneration) {
                        _librarySyncState.value = SyncState.OfflineCached()
                        onResult?.invoke(true, AppLocaleManager.str(R.string.vm_books_offline, "عرض الكتب المحفوظة أوفلاين"))
                    }
                    is SyncResult.Error -> if (requestId == librarySyncRequestGeneration) {
                        _librarySyncState.value = SyncState.Error(result.message, result.isNetworkError)
                        onResult?.invoke(false, result.message)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == librarySyncRequestGeneration) {
                    val message = error.message ?: AppLocaleManager.str(R.string.vm_books_sync_err, "تعذر مزامنة كتب هذا الصف")
                    _librarySyncState.value = SyncState.Error(message, false)
                    onResult?.invoke(false, message)
                }
            }
        }
    }

    // Phase 2: Family-grouped textbook catalog & per-user edition preferences/flags
    fun observeLibraryBookFamilies(userId: String) =
        repository.observeLibraryBookFamilies(userId)

    fun observeEditionsForFamily(familyId: String) =
        repository.observeEditionsForFamily(familyId)

    fun observeReadingStatesForUser(userId: String) =
        repository.observeAllReadingStatesForUser(userId)

    fun setUserPreferredEdition(userId: String, bookFamilyId: String, editionId: String) {
        viewModelScope.launch {
            repository.setUserPreferredEdition(userId, bookFamilyId, editionId)
        }
    }

    fun toggleBookFavorite(userId: String, editionId: String) {
        viewModelScope.launch {
            repository.toggleBookFavorite(userId, editionId)
        }
    }

    fun toggleBookPinOffline(userId: String, editionId: String, onDone: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val pinned = repository.toggleBookPinOffline(userId, editionId)
            onDone?.invoke(pinned)
        }
    }

    fun claimLegacyReadingRecordsForUser(userId: String, onDone: ((Int) -> Unit)? = null) {
        viewModelScope.launch {
            val remaining = repository.claimLegacyReadingRecordsForUser(userId)
            onDone?.invoke(remaining)
        }
    }

    fun claimLegacyReadingRecordsDetailedForUser(
        userId: String,
        onDone: ((TanweerRepository.LegacyClaimOutcome) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val outcome = repository.claimLegacyReadingRecordsDetailed(userId)
            onDone?.invoke(outcome)
        }
    }

    // Refresh wrappers called by UI components
    fun refreshSectionContents() = syncSectionContents(isRefresh = true)
    fun refreshHome() = syncHome(isRefresh = true)
    fun refreshSchedule() = syncSchedule(isRefresh = true)
    fun refreshHomeworks() = syncHomeworks(isRefresh = true)
    fun refreshExams() = syncExams(isRefresh = true)
    fun refreshCalendar() = syncCalendar(isRefresh = true)
    fun refreshIssues() = syncIssues(isRefresh = true)
    fun refreshEvents() = syncEvents(isRefresh = true)
    fun refreshGroups() = syncGroups(isRefresh = true)
    fun refreshBooks() = syncBooks(isRefresh = true)

    // =========================================================================
    // ACTIONS & MUTATIONS
    // =========================================================================

    fun clearGroupChatSearch() {
        groupChatSearchRequestGeneration++
        _groupChatSearchState.value = GroupChatSearchUiState()
    }

    fun searchGroupChatMessages(
        groupId: String,
        query: String,
        senderId: String? = null,
        fromTimestamp: Long? = null,
        toTimestamp: Long? = null
    ) {
        val targetGroupId = groupId.trim()
        val normalizedQuery = query.trim()
        if (targetGroupId.isBlank() || normalizedQuery.length !in 2..80) {
            _groupChatSearchState.value = GroupChatSearchUiState(
                groupId = targetGroupId.takeIf { it.isNotBlank() },
                query = normalizedQuery,
                senderId = senderId,
                fromTimestamp = fromTimestamp,
                toTimestamp = toTimestamp,
                error = AppLocaleManager.str(R.string.repo_chat_search_min_chars, "اكتب حرفين على الأقل للبحث.")
            )
            return
        }

        val requestId = ++groupChatSearchRequestGeneration
        _groupChatSearchState.value = GroupChatSearchUiState(
            groupId = targetGroupId,
            query = normalizedQuery,
            senderId = senderId,
            fromTimestamp = fromTimestamp,
            toTimestamp = toTimestamp,
            isLoading = true
        )

        viewModelScope.launch {
            try {
                val page = repository.searchGroupChatMessages(
                    groupId = targetGroupId,
                    query = normalizedQuery,
                    senderId = senderId,
                    fromTimestamp = fromTimestamp,
                    toTimestamp = toTimestamp
                )
                if (requestId == groupChatSearchRequestGeneration && getActiveGroupId() == targetGroupId) {
                    _groupChatSearchState.value = GroupChatSearchUiState(
                        groupId = targetGroupId,
                        query = normalizedQuery,
                        senderId = senderId,
                        fromTimestamp = fromTimestamp,
                        toTimestamp = toTimestamp,
                        messages = page.messages,
                        nextCursor = page.nextCursor,
                        cachedOnly = page.cachedOnly
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (requestId == groupChatSearchRequestGeneration && getActiveGroupId() == targetGroupId) {
                    _groupChatSearchState.value = _groupChatSearchState.value.copy(
                        isLoading = false,
                        error = error.message ?: AppLocaleManager.str(R.string.vm_chat_search_err, "تعذر البحث داخل محادثة المجموعة.")
                    )
                }
            }
        }
    }

    fun loadMoreGroupChatSearchMessages() {
        val current = _groupChatSearchState.value
        val cursor = current.nextCursor ?: return
        val groupId = current.groupId ?: return
        if (current.isLoading || current.isLoadingMore || current.cachedOnly) return
        val requestId = groupChatSearchRequestGeneration
        _groupChatSearchState.value = current.copy(isLoadingMore = true, error = null)

        viewModelScope.launch {
            try {
                val page = repository.searchGroupChatMessages(
                    groupId = groupId,
                    query = current.query,
                    senderId = current.senderId,
                    fromTimestamp = current.fromTimestamp,
                    toTimestamp = current.toTimestamp,
                    cursor = cursor
                )
                if (requestId == groupChatSearchRequestGeneration &&
                    getActiveGroupId() == groupId &&
                    _groupChatSearchState.value.query == current.query
                ) {
                    val latest = _groupChatSearchState.value
                    _groupChatSearchState.value = latest.copy(
                        messages = (latest.messages + page.messages).distinctBy { it.id },
                        nextCursor = page.nextCursor,
                        isLoadingMore = false,
                        cachedOnly = page.cachedOnly
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (requestId == groupChatSearchRequestGeneration && _groupChatSearchState.value.groupId == groupId) {
                    _groupChatSearchState.value = _groupChatSearchState.value.copy(
                        isLoadingMore = false,
                        error = error.message ?: AppLocaleManager.str(R.string.vm_search_more_err, "تعذر تحميل بقية نتائج البحث.")
                    )
                }
            }
        }
    }
    fun navigateToGroupChatMessage(groupId: String, messageId: String) {
        _pendingDeepLinkChatGroupId.value = groupId
        _pendingDeepLinkMessageId.value = messageId
        setSubScreen(SubScreen.GROUPS)
    }

    fun clearPendingDeepLink() {
        _pendingDeepLinkChatGroupId.value = null
        _pendingDeepLinkMessageId.value = null
    }

    fun connectGroupChat(groupId: String) {
        val user = currentUser.value ?: return
        val requestedGroupId = groupId.trim()
        if (requestedGroupId.isBlank()) return
        val requestId = ++chatHistoryRequestGeneration
        _chatHistorySyncGroupId.value = requestedGroupId
        _chatHistorySyncState.value = SyncState.Loading
        viewModelScope.launch {
            try {
                val result = repository.connectToGroupChat(requestedGroupId, user.id) { reconciled ->
                    if (requestId == chatHistoryRequestGeneration &&
                        _chatHistorySyncGroupId.value == requestedGroupId
                    ) {
                        _chatHistorySyncState.value = when (reconciled) {
                            is SyncResult.Success -> SyncState.Success()
                            is SyncResult.Offline -> SyncState.OfflineCached()
                            is SyncResult.Error -> SyncState.Error(reconciled.message, reconciled.isNetworkError)
                        }
                    }
                }
                if (requestId != chatHistoryRequestGeneration || _chatHistorySyncGroupId.value != requestedGroupId) return@launch
                _chatHistorySyncState.value = when (result) {
                    is SyncResult.Success -> SyncState.Success()
                    is SyncResult.Offline -> SyncState.OfflineCached()
                    is SyncResult.Error -> SyncState.Error(result.message, result.isNetworkError)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == chatHistoryRequestGeneration && _chatHistorySyncGroupId.value == requestedGroupId) {
                    _chatHistorySyncState.value = SyncState.Error(
                        error.message ?: getApplication<Application>().getString(com.magd.tanweer.R.string.chat_history_sync_failed), false
                    )
                }
            }
        }
    }

    /**
     * Refreshes the locally indexed chat history for Search without opening a WebSocket.
     * This state is separate from the active chat connection so a search refresh cannot
     * invalidate or replace the connection lifecycle owned by the Groups screen.
     */
    fun refreshSearchChatHistory(groupId: String = getActiveGroupId()) {
        val requestedGroupId = groupId.trim()
        if (requestedGroupId.isBlank()) return

        val requestId = ++searchChatHistoryRequestGeneration
        val hadSnapshot = _searchChatHistorySyncGroupId.value == requestedGroupId &&
            (_searchChatHistorySyncState.value is SyncState.Success ||
                _searchChatHistorySyncState.value is SyncState.OfflineCached)
        _searchChatHistorySyncGroupId.value = requestedGroupId
        _searchChatHistorySyncState.value =
            if (hadSnapshot) SyncState.Refreshing else SyncState.Loading

        viewModelScope.launch {
            try {
                val result = repository.syncGroupChatHistory(requestedGroupId)
                if (requestId != searchChatHistoryRequestGeneration ||
                    _searchChatHistorySyncGroupId.value != requestedGroupId
                ) return@launch

                _searchChatHistorySyncState.value = when (result) {
                    is SyncResult.Success -> SyncState.Success()
                    is SyncResult.Offline -> SyncState.OfflineCached()
                    is SyncResult.Error -> SyncState.Error(result.message, result.isNetworkError)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == searchChatHistoryRequestGeneration &&
                    _searchChatHistorySyncGroupId.value == requestedGroupId
                ) {
                    _searchChatHistorySyncState.value = SyncState.Error(
                        error.message ?: getApplication<Application>().getString(
                            com.magd.tanweer.R.string.chat_history_sync_failed
                        ),
                        false
                    )
                }
            }
        }
    }
    fun disconnectGroupChat() {
        chatHistoryRequestGeneration++
        _chatHistorySyncGroupId.value = null
        _chatHistorySyncState.value = SyncState.Idle
        viewModelScope.launch { repository.disconnectFromGroupChat() }
    }

    fun addScheduleSlot(
        dayOfWeek: Int,
        slotOrder: Int,
        subjectId: String,
        subjectName: String,
        subjectIcon: String,
        colorHex: String?,
        startTime: String? = null,
        endTime: String? = null,
        onResult: ((Result<com.magd.tanweer.data.local.ScheduleMutationResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.addScheduleSlot(
                groupId = groupId,
                dayOfWeek = dayOfWeek,
                slotOrder = slotOrder,
                subjectId = subjectId,
                subjectName = subjectName,
                subjectIcon = subjectIcon,
                colorHex = colorHex,
                startTime = startTime,
                endTime = endTime
            )
            res.fold(
                onSuccess = { mutation ->
                    when (mutation) {
                        is com.magd.tanweer.data.local.ScheduleMutationResult.SavedDirectly -> {
                            _scheduleSyncState.value = SyncState.Refreshing
                            when (val syncResult = repository.syncSchedule(groupId)) {
                                is SyncResult.Success -> _scheduleSyncState.value = SyncState.Success()
                                is SyncResult.Offline -> _scheduleSyncState.value = SyncState.OfflineCached()
                                is SyncResult.Error -> _scheduleSyncState.value =
                                    SyncState.Error(syncResult.message, syncResult.isNetworkError)
                            }
                        }
                        is com.magd.tanweer.data.local.ScheduleMutationResult.QueuedOffline -> {
                            _scheduleSyncState.value = SyncState.OfflineCached()
                        }
                        is com.magd.tanweer.data.local.ScheduleMutationResult.SubmittedAsProposal -> {
                            _scheduleSyncState.value = SyncState.Success()
                        }
                    }
                },
                onFailure = { err ->
                    _scheduleSyncState.value = SyncState.Error(err.message ?: AppLocaleManager.str(R.string.vm_slot_save_err, "فشل حفظ الحصة في الخادم"), false)
                }
            )
            onResult?.invoke(res)
        }
    }

    fun deleteScheduleSlot(
        dayOfWeek: Int,
        slotOrder: Int,
        onResult: ((Result<com.magd.tanweer.data.local.ScheduleSlotDeleteResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.deleteScheduleSlot(groupId, dayOfWeek, slotOrder)
            res.fold(
                onSuccess = { deleteRes ->
                    triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
                    if (deleteRes.isSynced) {
                        _scheduleSyncState.value = SyncState.Refreshing
                        when (val syncResult = repository.syncSchedule(groupId)) {
                            is SyncResult.Success -> _scheduleSyncState.value = SyncState.Success()
                            is SyncResult.Offline -> _scheduleSyncState.value = SyncState.OfflineCached()
                            is SyncResult.Error -> _scheduleSyncState.value =
                                SyncState.Error(syncResult.message, syncResult.isNetworkError)
                        }
                    } else {
                        _scheduleSyncState.value = SyncState.OfflineCached(message = deleteRes.message)
                    }
                },
                onFailure = { err ->
                    triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.ERROR)
                    _scheduleSyncState.value = SyncState.Error(err.message ?: AppLocaleManager.str(R.string.vm_slot_delete_err, "تعذر حذف الحصة من الخادم"), false)
                }
            )
            onResult?.invoke(res)
        }
    }

    fun deleteScheduleSlotById(slotId: String, onResult: ((Result<com.magd.tanweer.data.local.ScheduleSlotDeleteResult>) -> Unit)? = null) {
        viewModelScope.launch {
            val res = repository.deleteScheduleSlotById(slotId)
            onResult?.invoke(res)
        }
    }

    @Volatile private var scheduleMetaRequestGeneration = 0
    @Volatile private var scheduleMetaSourceGroupId: String? = null
    private val _scheduleMeta = MutableStateFlow<com.magd.tanweer.data.model.ScheduleMeta?>(null)
    val scheduleMeta: StateFlow<com.magd.tanweer.data.model.ScheduleMeta?> = _scheduleMeta.asStateFlow()
    private val _scheduleMetaGroupId = MutableStateFlow<String?>(null)
    val scheduleMetaGroupId: StateFlow<String?> = _scheduleMetaGroupId.asStateFlow()
    private val _scheduleMetaSnapshotGroupId = MutableStateFlow<String?>(null)
    val scheduleMetaSnapshotGroupId: StateFlow<String?> = _scheduleMetaSnapshotGroupId.asStateFlow()
    private val _scheduleMetaSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val scheduleMetaSyncState: StateFlow<SyncState> = _scheduleMetaSyncState.asStateFlow()

    private val _scheduleVersion = MutableStateFlow<com.magd.tanweer.data.model.ScheduleVersionItem?>(null)
    val scheduleVersion: StateFlow<com.magd.tanweer.data.model.ScheduleVersionItem?> = _scheduleVersion.asStateFlow()

    @Volatile private var scheduleProposalsRequestGeneration = 0
    @Volatile private var scheduleProposalsSourceGroupId: String? = null
    private val _scheduleProposals = MutableStateFlow<List<com.magd.tanweer.data.model.ScheduleProposalItem>>(emptyList())
    val scheduleProposals: StateFlow<List<com.magd.tanweer.data.model.ScheduleProposalItem>> = _scheduleProposals.asStateFlow()
    private val _scheduleProposalsGroupId = MutableStateFlow<String?>(null)
    val scheduleProposalsGroupId: StateFlow<String?> = _scheduleProposalsGroupId.asStateFlow()
    private val _scheduleProposalsSnapshotGroupId = MutableStateFlow<String?>(null)
    val scheduleProposalsSnapshotGroupId: StateFlow<String?> = _scheduleProposalsSnapshotGroupId.asStateFlow()
    private val _scheduleProposalsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val scheduleProposalsSyncState: StateFlow<SyncState> = _scheduleProposalsSyncState.asStateFlow()

    @Volatile private var groupChatSearchRequestGeneration = 0L
    private val _groupChatSearchState = MutableStateFlow(GroupChatSearchUiState())
    val groupChatSearchState: StateFlow<GroupChatSearchUiState> = _groupChatSearchState.asStateFlow()
    @Volatile private var groupMembersRequestGeneration = 0
    @Volatile private var groupMembersSourceGroupId: String? = null
    private val _groupMembersState = MutableStateFlow<com.magd.tanweer.data.model.GroupMembersResponse?>(null)
    val groupMembersState: StateFlow<com.magd.tanweer.data.model.GroupMembersResponse?> = _groupMembersState.asStateFlow()
    private val _groupMembersSnapshotGroupId = MutableStateFlow<String?>(null)
    val groupMembersSnapshotGroupId: StateFlow<String?> = _groupMembersSnapshotGroupId.asStateFlow()
    private val _isGroupMembersLoading = MutableStateFlow(false)
    val isGroupMembersLoading: StateFlow<Boolean> = _isGroupMembersLoading.asStateFlow()
    private val _groupMembersError = MutableStateFlow<String?>(null)
    val groupMembersError: StateFlow<String?> = _groupMembersError.asStateFlow()

    // Dashboard State Flows
    private val _teacherDashboard = MutableStateFlow<TeacherDashboardResponse?>(null)
    val teacherDashboard: StateFlow<TeacherDashboardResponse?> = _teacherDashboard.asStateFlow()
    private val _teacherDashboardError = MutableStateFlow<String?>(null)
    val teacherDashboardError: StateFlow<String?> = _teacherDashboardError.asStateFlow()

    private val _moderatorDashboard = MutableStateFlow<ModeratorDashboardResponse?>(null)
    val moderatorDashboard: StateFlow<ModeratorDashboardResponse?> = _moderatorDashboard.asStateFlow()
    private val _moderatorDashboardError = MutableStateFlow<String?>(null)
    val moderatorDashboardError: StateFlow<String?> = _moderatorDashboardError.asStateFlow()

    private val _adminDashboard = MutableStateFlow<AdminDashboardResponse?>(null)
    val adminDashboard: StateFlow<AdminDashboardResponse?> = _adminDashboard.asStateFlow()
    private val _adminDashboardError = MutableStateFlow<String?>(null)
    val adminDashboardError: StateFlow<String?> = _adminDashboardError.asStateFlow()

    private val _adminTaMeta = MutableStateFlow<AdminTeacherAssignmentsMetaResponse?>(null)
    val adminTaMeta: StateFlow<AdminTeacherAssignmentsMetaResponse?> = _adminTaMeta.asStateFlow()
    private val _adminTeacherAssignments = MutableStateFlow<List<TeacherAssignmentItem>>(emptyList())
    val adminTeacherAssignments: StateFlow<List<TeacherAssignmentItem>> = _adminTeacherAssignments.asStateFlow()
    private val _adminTaAuditReport = MutableStateFlow<TeacherAssignmentsAuditReport?>(null)
    val adminTaAuditReport: StateFlow<TeacherAssignmentsAuditReport?> = _adminTaAuditReport.asStateFlow()
    private val _isAdminTaLoading = MutableStateFlow(false)
    val isAdminTaLoading: StateFlow<Boolean> = _isAdminTaLoading.asStateFlow()
    private val _adminTaError = MutableStateFlow<String?>(null)
    val adminTaError: StateFlow<String?> = _adminTaError.asStateFlow()

    // Attendance state is account-scoped; each request validates the active user before publishing.
    @Volatile private var attendanceStatusRequestGeneration = 0
    @Volatile private var attendanceCheckInRequestGeneration = 0
    @Volatile private var attendanceGroupsRequestGeneration = 0
    @Volatile private var attendanceRosterRequestGeneration = 0
    @Volatile private var attendanceMutationRequestGeneration = 0
    private val _myAttendanceStatus = MutableStateFlow<MyAttendanceStatusResponse?>(null)
    val myAttendanceStatus: StateFlow<MyAttendanceStatusResponse?> = _myAttendanceStatus.asStateFlow()
    private val _attendanceStatusLoading = MutableStateFlow(false)
    val attendanceStatusLoading: StateFlow<Boolean> = _attendanceStatusLoading.asStateFlow()
    private val _attendanceCheckInLoading = MutableStateFlow(false)
    val attendanceCheckInLoading: StateFlow<Boolean> = _attendanceCheckInLoading.asStateFlow()
    private val _attendanceStatusError = MutableStateFlow<String?>(null)
    val attendanceStatusError: StateFlow<String?> = _attendanceStatusError.asStateFlow()

    private val _attendanceGroups = MutableStateFlow<List<AttendanceGroup>>(emptyList())
    val attendanceGroups: StateFlow<List<AttendanceGroup>> = _attendanceGroups.asStateFlow()
    private val _attendanceGroupsLoading = MutableStateFlow(false)
    val attendanceGroupsLoading: StateFlow<Boolean> = _attendanceGroupsLoading.asStateFlow()
    private val _attendanceGroupsError = MutableStateFlow<String?>(null)
    val attendanceGroupsError: StateFlow<String?> = _attendanceGroupsError.asStateFlow()

    private val _attendanceRoster = MutableStateFlow<AttendanceRosterResponse?>(null)
    val attendanceRoster: StateFlow<AttendanceRosterResponse?> = _attendanceRoster.asStateFlow()
    private val _attendanceRosterLoading = MutableStateFlow(false)
    val attendanceRosterLoading: StateFlow<Boolean> = _attendanceRosterLoading.asStateFlow()
    private val _attendanceRosterError = MutableStateFlow<String?>(null)
    val attendanceRosterError: StateFlow<String?> = _attendanceRosterError.asStateFlow()
    private val _attendanceSelectedGroupId = MutableStateFlow<String?>(null)
    val attendanceSelectedGroupId: StateFlow<String?> = _attendanceSelectedGroupId.asStateFlow()
    private val _attendanceMutationLoading = MutableStateFlow(false)
    val attendanceMutationLoading: StateFlow<Boolean> = _attendanceMutationLoading.asStateFlow()
    private val _myNotifications = MutableStateFlow<List<AppNotification>>(emptyList())
    val myNotifications: StateFlow<List<AppNotification>> = _myNotifications.asStateFlow()
    private var privateChatNavigationSequence = 0L
    private val _privateChatNavigationRequest = MutableStateFlow<PrivateChatNavigationRequest?>(null)
    val privateChatNavigationRequest: StateFlow<PrivateChatNavigationRequest?> = _privateChatNavigationRequest.asStateFlow()
    private val _privateAttachmentUploadProgress = MutableStateFlow<Float?>(null)
    val privateAttachmentUploadProgress: StateFlow<Float?> = _privateAttachmentUploadProgress.asStateFlow()
    private val _groupChatAttachmentUploadProgress = MutableStateFlow<Float?>(null)
    val groupChatAttachmentUploadProgress: StateFlow<Float?> = _groupChatAttachmentUploadProgress.asStateFlow()
    private val _myArchivedNotifications = MutableStateFlow<List<AppNotification>>(emptyList())
    val myArchivedNotifications: StateFlow<List<AppNotification>> = _myArchivedNotifications.asStateFlow()
    private val _myNotificationsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val myNotificationsSyncState: StateFlow<SyncState> = _myNotificationsSyncState.asStateFlow()
    private val _myArchivedNotificationsSyncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val myArchivedNotificationsSyncState: StateFlow<SyncState> = _myArchivedNotificationsSyncState.asStateFlow()
    @Volatile private var activeNotificationsRequestGeneration = 0L
    @Volatile private var archivedNotificationsRequestGeneration = 0L

    @Volatile private var groupCorrectionsRequestGeneration = 0
    @Volatile private var groupCorrectionsSourceGroupId: String? = null
    private val _groupCorrections = MutableStateFlow<List<ContentCorrectionItem>>(emptyList())
    val groupCorrections: StateFlow<List<ContentCorrectionItem>> = _groupCorrections.asStateFlow()
    private val _groupCorrectionsSnapshotGroupId = MutableStateFlow<String?>(null)
    val groupCorrectionsSnapshotGroupId: StateFlow<String?> = _groupCorrectionsSnapshotGroupId.asStateFlow()
    private val _groupCorrectionsError = MutableStateFlow<String?>(null)
    val groupCorrectionsError: StateFlow<String?> = _groupCorrectionsError.asStateFlow()
    private val _isGroupCorrectionsLoading = MutableStateFlow(false)
    val isGroupCorrectionsLoading: StateFlow<Boolean> = _isGroupCorrectionsLoading.asStateFlow()

    @Volatile private var communityDecisionsRequestGeneration = 0
    @Volatile private var communityDecisionsSourceGroupId: String? = null
    private val _communityDecisions = MutableStateFlow<List<CommunityDecisionItem>>(emptyList())
    val communityDecisions: StateFlow<List<CommunityDecisionItem>> = _communityDecisions.asStateFlow()
    private val _communityDecisionsSnapshotGroupId = MutableStateFlow<String?>(null)
    val communityDecisionsSnapshotGroupId: StateFlow<String?> = _communityDecisionsSnapshotGroupId.asStateFlow()
    private val _communityDecisionsError = MutableStateFlow<String?>(null)
    val communityDecisionsError: StateFlow<String?> = _communityDecisionsError.asStateFlow()
    private val _isCommunityDecisionsLoading = MutableStateFlow(false)
    val isCommunityDecisionsLoading: StateFlow<Boolean> = _isCommunityDecisionsLoading.asStateFlow()

    @Volatile private var teacherDashboardRequestGeneration = 0
    @Volatile private var moderatorDashboardRequestGeneration = 0
    @Volatile private var adminDashboardRequestGeneration = 0

    private val _isTeacherDashboardLoading = MutableStateFlow(false)
    val isTeacherDashboardLoading: StateFlow<Boolean> = _isTeacherDashboardLoading.asStateFlow()
    private val _isModeratorDashboardLoading = MutableStateFlow(false)
    val isModeratorDashboardLoading: StateFlow<Boolean> = _isModeratorDashboardLoading.asStateFlow()
    private val _isAdminDashboardLoading = MutableStateFlow(false)
    val isAdminDashboardLoading: StateFlow<Boolean> = _isAdminDashboardLoading.asStateFlow()

    fun loadTeacherDashboard() {
        viewModelScope.launch {
            val user = currentUser.value ?: return@launch
            if (!user.role.equals("TEACHER", ignoreCase = true) || _isTeacherDashboardLoading.value) return@launch
            val requestId = ++teacherDashboardRequestGeneration
            _isTeacherDashboardLoading.value = true
            _teacherDashboardError.value = null
            runTeacherDashboardRequest(user, requestId)
        }
    }

    private suspend fun runTeacherDashboardRequest(user: User, requestId: Int) {
        val isCurrent = {
            isCurrentDashboardRequest(
                requestId,
                teacherDashboardRequestGeneration,
                user.id,
                currentUser.value?.id,
                user.role,
                currentUser.value?.role
            )
        }
        if (!isCurrent()) {
            if (requestId == teacherDashboardRequestGeneration) _isTeacherDashboardLoading.value = false
            return
        }
        try {
            repository.getTeacherDashboard()
                .onSuccess { data -> if (isCurrent()) _teacherDashboard.value = data }
                .onFailure { error ->
                    if (isCurrent()) _teacherDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_teacher_dash_err, "تعذر تحميل بيانات مركز المعلم")
                }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrent()) _teacherDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_teacher_dash_err, "تعذر تحميل بيانات مركز المعلم")
        } finally {
            if (requestId == teacherDashboardRequestGeneration) _isTeacherDashboardLoading.value = false
        }
    }

    fun loadModeratorDashboard() {
        viewModelScope.launch {
            val user = currentUser.value ?: return@launch
            if (!user.role.equals("MODERATOR", ignoreCase = true) || _isModeratorDashboardLoading.value) return@launch
            val requestId = ++moderatorDashboardRequestGeneration
            _isModeratorDashboardLoading.value = true
            _moderatorDashboardError.value = null
            runModeratorDashboardRequest(user, requestId)
        }
    }

    private suspend fun runModeratorDashboardRequest(user: User, requestId: Int) {
        val isCurrent = {
            isCurrentDashboardRequest(
                requestId,
                moderatorDashboardRequestGeneration,
                user.id,
                currentUser.value?.id,
                user.role,
                currentUser.value?.role
            )
        }
        if (!isCurrent()) {
            if (requestId == moderatorDashboardRequestGeneration) _isModeratorDashboardLoading.value = false
            return
        }
        try {
            repository.getModeratorDashboard()
                .onSuccess { data -> if (isCurrent()) _moderatorDashboard.value = data }
                .onFailure { error ->
                    if (isCurrent()) _moderatorDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_moderator_dash_err, "تعذر تحميل بيانات مركز الإشراف")
                }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrent()) _moderatorDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_moderator_dash_err, "تعذر تحميل بيانات مركز الإشراف")
        } finally {
            if (requestId == moderatorDashboardRequestGeneration) _isModeratorDashboardLoading.value = false
        }
    }

    fun loadAdminDashboard() {
        viewModelScope.launch {
            val user = currentUser.value ?: return@launch
            if (!user.role.equals("ADMIN", ignoreCase = true) || _isAdminDashboardLoading.value) return@launch
            val requestId = ++adminDashboardRequestGeneration
            _isAdminDashboardLoading.value = true
            _adminDashboardError.value = null

            runAdminDashboardRequest(user, requestId)
        }
        loadAdminTeacherAssignments()
    }

    fun loadAdminTeacherAssignments() {
        viewModelScope.launch {
            val user = currentUser.value ?: return@launch
            if (!user.role.equals("ADMIN", ignoreCase = true) &&
                !user.role.equals("MODERATOR", ignoreCase = true)
            ) return@launch
            if (_isAdminTaLoading.value) return@launch
            _isAdminTaLoading.value = true
            _adminTaError.value = null
            try {
                val metaRes = homeworkV2Repository.getAdminTeacherAssignmentsMeta()
                val listRes = homeworkV2Repository.listAdminTeacherAssignments()
                val auditRes = homeworkV2Repository.getTeacherAssignmentsAuditReport()
                metaRes.onSuccess { _adminTaMeta.value = it }
                listRes.onSuccess { _adminTeacherAssignments.value = it.assignments }
                auditRes.onSuccess { _adminTaAuditReport.value = it.auditReport }
                val firstErr = metaRes.exceptionOrNull()?.message
                    ?: listRes.exceptionOrNull()?.message
                    ?: auditRes.exceptionOrNull()?.message
                if (firstErr != null) _adminTaError.value = firstErr
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _adminTaError.value = e.message ?: AppLocaleManager.str(R.string.vm_ta_load_err, "تعذر تحميل إسنادات المعلمين")
            } finally {
                _isAdminTaLoading.value = false
            }
        }
    }

    fun createAdminTeacherAssignment(
        teacherId: String,
        groupId: String,
        subjectId: String,
        reason: String? = null,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            homeworkV2Repository.createAdminTeacherAssignment(
                com.magd.tanweer.data.model.CreateTeacherAssignmentRequest(
                    teacherId = teacherId,
                    groupId = groupId,
                    subjectId = subjectId,
                    reason = reason
                )
            )
                .onSuccess {
                    loadAdminTeacherAssignments()
                    onResult(true, AppLocaleManager.str(R.string.vm_ta_save_ok, "تم إسناد المعلم للمادة والشعبة بنجاح"))
                }
                .onFailure { err ->
                    onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_ta_save_err, "تعذر حفظ الإسناد"))
                }
        }
    }

    fun deleteAdminTeacherAssignment(
        assignmentId: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            homeworkV2Repository.deleteAdminTeacherAssignment(assignmentId)
                .onSuccess {
                    loadAdminTeacherAssignments()
                    onResult(true, AppLocaleManager.str(R.string.vm_ta_remove_ok, "تمت إزالة إسناد المعلم"))
                }
                .onFailure { err ->
                    onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_ta_remove_err, "تعذر إزالة الإسناد"))
                }
        }
    }

    private suspend fun runAdminDashboardRequest(user: User, requestId: Int) {
        val isCurrent = {
            isCurrentDashboardRequest(
                requestId,
                adminDashboardRequestGeneration,
                user.id,
                currentUser.value?.id,
                user.role,
                currentUser.value?.role
            )
        }
        if (!isCurrent()) {
            if (requestId == adminDashboardRequestGeneration) _isAdminDashboardLoading.value = false
            return
        }
        try {
            repository.getAdminDashboard()
                .onSuccess { data ->
                    if (isCurrent()) {
                        if (data.success) {
                            _adminDashboard.value = data
                        } else {
                            _adminDashboard.value = null
                            _adminDashboardError.value = AppLocaleManager.str(R.string.vm_admin_dash_unconfirmed, "رد الخادم لم يؤكد صلاحية بيانات لوحة الإدارة")
                        }
                    }
                }
                .onFailure { error ->
                    if (isCurrent()) {
                        _adminDashboard.value = null
                        _adminDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_admin_dash_err, "تعذر تحميل بيانات لوحة الإدارة")
                    }
                }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrent()) {
                _adminDashboard.value = null
                _adminDashboardError.value = error.message ?: AppLocaleManager.str(R.string.vm_admin_dash_err, "تعذر تحميل بيانات لوحة الإدارة")
            }
        } finally {
            if (requestId == adminDashboardRequestGeneration) _isAdminDashboardLoading.value = false
        }
    }

    fun setSchoolStudentStatus(
        userId: String,
        status: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            repository.updateSchoolStudentStatus(userId, status)
                .onSuccess { message ->
                    loadAdminDashboard()
                    onResult(true, message)
                }
                .onFailure { error -> onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_student_status_err, "تعذر تحديث حساب الطالب")) }
        }
    }

    fun removeStudentFromClass(
        userId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            repository.removeSchoolStudentFromClass(userId)
                .onSuccess { message ->
                    loadAdminDashboard()
                    onResult(true, message)
                }
                .onFailure { error -> onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_student_remove_err, "تعذر فصل الطالب من شعبته")) }
        }
    }
    fun loadMyNotifications(archived: Boolean = false) {
        val accountId = currentUser.value?.id ?: return
        val requestId = if (archived) {
            ++archivedNotificationsRequestGeneration
        } else {
            ++activeNotificationsRequestGeneration
        }
        val existing = if (archived) _myArchivedNotifications.value else _myNotifications.value
        if (archived) {
            _myArchivedNotificationsSyncState.value =
                if (existing.isEmpty()) SyncState.Loading else SyncState.Refreshing
        } else {
            _myNotificationsSyncState.value =
                if (existing.isEmpty()) SyncState.Loading else SyncState.Refreshing
        }

        viewModelScope.launch {
            repository.getMyNotifications(archived).fold(
                onSuccess = { notifications ->
                    val currentRequest = if (archived) {
                        requestId == archivedNotificationsRequestGeneration
                    } else {
                        requestId == activeNotificationsRequestGeneration
                    }
                    if (currentUser.value?.id == accountId && currentRequest) {
                        if (archived) {
                            _myArchivedNotifications.value = notifications
                            _myArchivedNotificationsSyncState.value = SyncState.Success()
                        } else {
                            _myNotifications.value = notifications
                            _myNotificationsSyncState.value = SyncState.Success()
                        }
                    }
                },
                onFailure = { error ->
                    val currentRequest = if (archived) {
                        requestId == archivedNotificationsRequestGeneration
                    } else {
                        requestId == activeNotificationsRequestGeneration
                    }
                    if (currentUser.value?.id == accountId && currentRequest) {
                        val failure = SyncState.Error(
                            error.message ?: AppLocaleManager.str(R.string.vm_notif_load_err, "تعذر جلب الإشعارات الخاصة"),
                            isOffline = false
                        )
                        if (archived) _myArchivedNotificationsSyncState.value = failure
                        else _myNotificationsSyncState.value = failure
                    }
                }
            )
        }
    }

    fun markMyNotificationRead(
        notificationId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val accountId = currentUser.value?.id
        if (accountId.isNullOrBlank()) {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        viewModelScope.launch {
            repository.markMyNotificationRead(notificationId)
                .onSuccess { acknowledgement ->
                    if (currentUser.value?.id != accountId || acknowledgement.notificationId != notificationId) return@onSuccess
                    val readAt = acknowledgement.readAt ?: System.currentTimeMillis()
                    _myNotifications.update { list ->
                        list.map { if (it.id == notificationId) it.copy(readAt = readAt) else it }
                    }
                    _myArchivedNotifications.update { list ->
                        list.map { if (it.id == notificationId) it.copy(readAt = readAt) else it }
                    }
                    onResult(true, AppLocaleManager.str(R.string.vm_notif_read_ok, "تم تحديد الإشعار كمقروء."))
                }
                .onFailure { error ->
                    if (currentUser.value?.id == accountId) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_notif_update_err, "تعذر تحديث الإشعار."))
                    }
                }
        }
    }

    fun archiveMyNotification(
        notificationId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val accountId = currentUser.value?.id
        if (accountId.isNullOrBlank()) {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        viewModelScope.launch {
            repository.archiveMyNotification(notificationId)
                .onSuccess { acknowledgement ->
                    if (currentUser.value?.id != accountId || acknowledgement.notificationId != notificationId) return@onSuccess
                    val current = _myNotifications.value.firstOrNull { it.id == notificationId }
                        ?: _myArchivedNotifications.value.firstOrNull { it.id == notificationId }
                    val now = System.currentTimeMillis()
                    val archived = current?.copy(
                        readAt = acknowledgement.readAt ?: current.readAt ?: now,
                        archivedAt = acknowledgement.archivedAt ?: now
                    )
                    _myNotifications.update { list -> list.filterNot { it.id == notificationId } }
                    if (archived != null) {
                        _myArchivedNotifications.update { list ->
                            (list.filterNot { it.id == notificationId } + archived).sortedByDescending { it.createdAt }
                        }
                    } else {
                        loadMyNotifications(archived = true)
                    }
                    onResult(true, AppLocaleManager.str(R.string.vm_notif_archive_ok, "نُقل الإشعار إلى الأرشيف."))
                }
                .onFailure { error ->
                    if (currentUser.value?.id == accountId) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_notif_archive_err, "تعذرت أرشفة الإشعار."))
                    }
                }
        }
    }

    fun restoreMyNotification(
        notificationId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val accountId = currentUser.value?.id
        if (accountId.isNullOrBlank()) {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        viewModelScope.launch {
            repository.restoreMyNotification(notificationId)
                .onSuccess { acknowledgement ->
                    if (currentUser.value?.id != accountId || acknowledgement.notificationId != notificationId) return@onSuccess
                    val current = _myArchivedNotifications.value.firstOrNull { it.id == notificationId }
                    val restored = current?.copy(
                        readAt = acknowledgement.readAt ?: current.readAt,
                        archivedAt = null
                    )
                    _myArchivedNotifications.update { list -> list.filterNot { it.id == notificationId } }
                    if (restored != null) {
                        _myNotifications.update { list ->
                            (list.filterNot { it.id == notificationId } + restored).sortedByDescending { it.createdAt }
                        }
                    } else {
                        loadMyNotifications()
                    }
                    onResult(true, AppLocaleManager.str(R.string.vm_notif_restore_ok, "أُعيد الإشعار إلى الوارد."))
                }
                .onFailure { error ->
                    if (currentUser.value?.id == accountId) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_notif_restore_err, "تعذرت استعادة الإشعار."))
                    }
                }
        }
    }

    fun generateMyRecoveryCode(onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val result = repository.generateMyRecoveryCode()
            result.onSuccess { code ->
                loadMyNotifications()
                onResult(true, code)
            }.onFailure { error ->
                onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_recovery_change_err, "تعذر تغيير رمز الاسترداد"))
            }
        }
    }

    fun loadGroupCorrections(groupId: String = getActiveGroupId()) {
        if (groupId.isBlank()) {
            groupCorrectionsRequestGeneration++
            groupCorrectionsSourceGroupId = null
            _groupCorrections.value = emptyList()
            _groupCorrectionsSnapshotGroupId.value = null
            _groupCorrectionsError.value = AppLocaleManager.str(R.string.vm_corr_no_active_group, "لا توجد شعبة نشطة لعرض طلبات التصويب.")
            _isGroupCorrectionsLoading.value = false
            return
        }
        if (groupCorrectionsSourceGroupId != groupId) {
            groupCorrectionsSourceGroupId = groupId
            _groupCorrectionsSnapshotGroupId.value = null
            _groupCorrections.value = emptyList()
        }
        val requestId = ++groupCorrectionsRequestGeneration
        viewModelScope.launch {
            _isGroupCorrectionsLoading.value = true
            _groupCorrectionsError.value = null
            try {
                repository.getGroupCorrections(groupId)
                    .onSuccess { list ->
                        if (requestId == groupCorrectionsRequestGeneration && groupCorrectionsSourceGroupId == groupId) {
                            _groupCorrections.value = list
                            _groupCorrectionsSnapshotGroupId.value = groupId
                        }
                    }
                    .onFailure { error ->
                        if (requestId == groupCorrectionsRequestGeneration) {
                            _groupCorrectionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_corr_load_err, "تعذر تحميل طلبات التصويب")
                        }
                    }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == groupCorrectionsRequestGeneration) {
                    _groupCorrectionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_corr_load_err, "تعذر تحميل طلبات التصويب")
                }
            } finally {
                if (requestId == groupCorrectionsRequestGeneration) _isGroupCorrectionsLoading.value = false
            }
        }
    }

    fun submitContentCorrection(
        contentId: String,
        fieldName: String,
        originalValue: String?,
        proposedValue: String,
        reason: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.submitContentCorrection(contentId, fieldName, originalValue, proposedValue, reason)
            res.onSuccess { msg ->
                loadGroupCorrections()
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_corr_send_err, "فشل إرسال طلب التصحيح"))
            }
        }
    }

    fun approveCorrection(
        correctionId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.approveCorrection(correctionId)
            res.onSuccess { msg ->
                loadGroupCorrections()
                loadModeratorDashboard()
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_corr_approve_err, "تعذر اعتماد التصحيح"))
            }
        }
    }

    fun rejectCorrection(
        correctionId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.rejectCorrection(correctionId)
            res.onSuccess { msg ->
                loadGroupCorrections()
                loadModeratorDashboard()
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_corr_reject_err, "تعذر رفض التصحيح"))
            }
        }
    }

    fun loadCommunityDecisions(groupId: String = getActiveGroupId()) {
        if (groupId.isBlank()) {
            communityDecisionsRequestGeneration++
            communityDecisionsSourceGroupId = null
            _communityDecisionsSnapshotGroupId.value = null
            _communityDecisions.value = emptyList()
            _communityDecisionsError.value = AppLocaleManager.str(R.string.vm_decisions_no_active_group, "لا توجد شعبة نشطة لعرض القرارات الجماعية.")
            _isCommunityDecisionsLoading.value = false
            return
        }
        if (communityDecisionsSourceGroupId != groupId) {
            communityDecisionsSourceGroupId = groupId
            _communityDecisionsSnapshotGroupId.value = null
            _communityDecisions.value = emptyList()
        }
        val requestId = ++communityDecisionsRequestGeneration
        viewModelScope.launch {
            _isCommunityDecisionsLoading.value = true
            _communityDecisionsError.value = null
            try {
                repository.getCommunityDecisions(groupId)
                    .onSuccess { list ->
                        if (requestId == communityDecisionsRequestGeneration && communityDecisionsSourceGroupId == groupId) {
                            _communityDecisions.value = list
                            _communityDecisionsSnapshotGroupId.value = groupId
                        }
                    }
                    .onFailure { error ->
                        if (requestId == communityDecisionsRequestGeneration) {
                            _communityDecisionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_decisions_load_err, "تعذر تحميل القرارات الجماعية")
                        }
                    }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == communityDecisionsRequestGeneration) {
                    _communityDecisionsError.value = error.message ?: AppLocaleManager.str(R.string.vm_decisions_load_err, "تعذر تحميل القرارات الجماعية")
                }
            } finally {
                if (requestId == communityDecisionsRequestGeneration) _isCommunityDecisionsLoading.value = false
            }
        }
    }

    fun voteCommunityDecision(
        decisionId: String,
        voteChoice: Int,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.voteCommunityDecision(decisionId, voteChoice)
            res.onSuccess { msg ->
                // A unified decision may have just changed the active schedule.
                // Refresh both sources so the schedule and governance screens cannot drift.
                loadCommunityDecisions()
                loadModeratorDashboard()
                loadScheduleData()
                onResult(true, msg)
            }.onFailure { err ->
                // The server may have closed an expired decision while rejecting this vote.
                // Refresh to display its authoritative terminal state immediately.
                loadCommunityDecisions()
                loadScheduleData()
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_vote_err, "تعذر تسجيل التصويت"))
            }
        }
    }

    fun loadScheduleData(
        groupId: String = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
    ) {
        if (groupId.isBlank()) {
            scheduleMetaRequestGeneration++
            scheduleMetaSourceGroupId = null
            _scheduleMetaGroupId.value = null
            _scheduleMetaSnapshotGroupId.value = null
            _scheduleMetaSyncState.value = SyncState.Idle
            _scheduleMeta.value = null
            _scheduleVersion.value = null
            loadScheduleProposals("")
            return
        }

        val requestId = ++scheduleMetaRequestGeneration
        if (scheduleMetaSourceGroupId != groupId) {
            scheduleMetaSourceGroupId = groupId
            _scheduleMetaSnapshotGroupId.value = null
            _scheduleMeta.value = null
            _scheduleVersion.value = null
        }
        _scheduleMetaGroupId.value = groupId
        _scheduleMetaSyncState.value = SyncState.Loading

        viewModelScope.launch {
            try {
                val result = repository.getScheduleMetaAndSlots(groupId)
                if (requestId != scheduleMetaRequestGeneration || scheduleMetaSourceGroupId != groupId) {
                    return@launch
                }
                result.onSuccess { data ->
                    if (data.success && data.meta != null) {
                        _scheduleMeta.value = data.meta
                        _scheduleVersion.value = data.version
                        _scheduleMetaSnapshotGroupId.value = groupId
                        _scheduleMetaSyncState.value = SyncState.Success()
                    } else {
                        _scheduleMetaSyncState.value = SyncState.Error(
                            AppLocaleManager.str(R.string.vm_schedule_perms_unconfirmed, "رد الخادم لم يؤكد بيانات صلاحيات الجدول لهذه الشعبة"),
                            false
                        )
                    }
                }.onFailure { error ->
                    _scheduleMetaSyncState.value = SyncState.Error(
                        error.message ?: AppLocaleManager.str(R.string.vm_schedule_settings_err, "تعذر تحميل إعدادات الجدول"),
                        false
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == scheduleMetaRequestGeneration && scheduleMetaSourceGroupId == groupId) {
                    _scheduleMetaSyncState.value = SyncState.Error(
                        error.message ?: AppLocaleManager.str(R.string.vm_schedule_settings_err, "تعذر تحميل إعدادات الجدول"),
                        false
                    )
                }
            }
        }

        loadScheduleProposals(groupId)
    }

    fun loadScheduleProposals(
        groupId: String = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
    ) {
        if (groupId.isBlank()) {
            scheduleProposalsRequestGeneration++
            scheduleProposalsSourceGroupId = null
            _scheduleProposalsGroupId.value = null
            _scheduleProposalsSnapshotGroupId.value = null
            _scheduleProposalsSyncState.value = SyncState.Idle
            _scheduleProposals.value = emptyList()
            return
        }

        val requestId = ++scheduleProposalsRequestGeneration
        if (scheduleProposalsSourceGroupId != groupId) {
            scheduleProposalsSourceGroupId = groupId
            _scheduleProposalsSnapshotGroupId.value = null
            _scheduleProposals.value = emptyList()
        }
        _scheduleProposalsGroupId.value = groupId
        _scheduleProposalsSyncState.value = SyncState.Loading

        viewModelScope.launch {
            try {
                val result = repository.getScheduleProposals(groupId)
                if (requestId != scheduleProposalsRequestGeneration || scheduleProposalsSourceGroupId != groupId) {
                    return@launch
                }
                result.onSuccess { list ->
                    _scheduleProposals.value = list
                    _scheduleProposalsSnapshotGroupId.value = groupId
                    _scheduleProposalsSyncState.value = SyncState.Success()
                }.onFailure { error ->
                    _scheduleProposalsSyncState.value = SyncState.Error(
                        error.message ?: AppLocaleManager.str(R.string.vm_schedule_proposals_err, "تعذر تحميل مقترحات الجدول"),
                        false
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == scheduleProposalsRequestGeneration && scheduleProposalsSourceGroupId == groupId) {
                    _scheduleProposalsSyncState.value = SyncState.Error(
                        error.message ?: AppLocaleManager.str(R.string.vm_schedule_proposals_err, "تعذر تحميل مقترحات الجدول"),
                        false
                    )
                }
            }
        }
    }

    fun saveScheduleBatch(
        slots: List<ScheduleSlot>,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        viewModelScope.launch {
            val res = repository.saveScheduleBatch(groupId, slots)
            res.onSuccess { msg ->
                if (getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() } == groupId) loadScheduleData(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_schedule_save_err, "تعذر حفظ الجدول"))
            }
        }
    }

    fun voteScheduleProposal(
        proposalId: String,
        voteType: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        viewModelScope.launch {
            val res = repository.voteScheduleProposal(proposalId, voteType)
            res.onSuccess { msg ->
                if (getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() } == groupId) loadScheduleData(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_schedule_vote_err, "تعذر التصويت"))
            }
        }
    }

    fun approveScheduleProposal(
        proposalId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        if (!canManageSchedule()) {
            onResult(false, AppLocaleManager.str(R.string.vm_schedule_approve_restricted, "عذراً، اعتماد مقترحات الجدول محصور بالمعلمين وإدارة المدرسة"))
            return
        }
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        viewModelScope.launch {
            val res = repository.approveScheduleProposal(proposalId, groupId)
            res.onSuccess { msg ->
                if (getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() } == groupId) loadScheduleData(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_schedule_approve_err, "تعذر اعتماد المقترح"))
            }
        }
    }

    fun rejectScheduleProposal(
        proposalId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val groupId = getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() }
        if (!canManageSchedule()) {
            onResult(false, AppLocaleManager.str(R.string.vm_schedule_reject_restricted, "عذراً، رفض مقترحات الجدول محصور بالمعلمين وإدارة المدرسة"))
            return
        }
        viewModelScope.launch {
            val res = repository.rejectScheduleProposal(proposalId)
            res.onSuccess { msg ->
                if (getActiveGroupId().ifBlank { currentUser.value?.defaultGroupId.orEmpty() } == groupId) loadScheduleProposals(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_schedule_reject_err, "تعذر رفض المقترح"))
            }
        }
    }

    fun updateGroupMetadata(
        groupId: String,
        name: String,
        description: String,
        icon: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        if (groupId.isBlank()) {
            onResult(false, AppLocaleManager.str(R.string.vm_invalid_group, "الشعبة غير صالحة."))
            return
        }
        viewModelScope.launch {
            repository.updateGroupMetadata(groupId, name, description, icon)
                .onSuccess { message ->
                    refreshGroups()
                    onResult(true, message)
                }
                .onFailure { error ->
                    onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_group_update_err, "تعذر تحديث بيانات المجموعة."))
                }
        }
    }

    fun loadGroupMembers(groupId: String = getActiveGroupId()) {
        if (groupId.isBlank()) {
            groupMembersRequestGeneration++
            groupMembersSourceGroupId = null
            _groupMembersState.value = null
            _groupMembersSnapshotGroupId.value = null
            _groupMembersError.value = AppLocaleManager.str(R.string.vm_members_no_active_group, "لا توجد شعبة نشطة لعرض الأعضاء.")
            _isGroupMembersLoading.value = false
            return
        }
        if (groupMembersSourceGroupId != groupId) {
            groupMembersSourceGroupId = groupId
            _groupMembersState.value = null
            _groupMembersSnapshotGroupId.value = null
        }
        val requestId = ++groupMembersRequestGeneration
        viewModelScope.launch {
            _groupMembersError.value = null
            _isGroupMembersLoading.value = true
            try {
                repository.getGroupMembers(groupId)
                    .onSuccess { data ->
                        if (requestId == groupMembersRequestGeneration && groupMembersSourceGroupId == groupId) {
                            if (data.success) {
                                _groupMembersState.value = data
                                _groupMembersSnapshotGroupId.value = groupId
                            } else _groupMembersError.value = AppLocaleManager.str(R.string.vm_group_members_server_err, "تعذر تحميل قائمة أعضاء المجموعة من الخادم.")
                        }
                    }
                    .onFailure { error ->
                        if (requestId == groupMembersRequestGeneration) {
                            _groupMembersError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_members_retry_err, "تعذر تحميل أعضاء المجموعة. تحقق من الاتصال ثم أعد المحاولة.")
                        }
                    }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestId == groupMembersRequestGeneration) {
                    _groupMembersError.value = error.message ?: AppLocaleManager.str(R.string.vm_group_members_load_err, "تعذر تحميل أعضاء المجموعة.")
                }
            } finally {
                if (requestId == groupMembersRequestGeneration) _isGroupMembersLoading.value = false
            }
        }
    }

    fun updateGroupMemberRole(
        targetUserId: String,
        newRole: String,
        groupId: String = getActiveGroupId(),
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.updateGroupMemberRole(groupId, targetUserId, newRole)
            res.onSuccess { msg ->
                loadGroupMembers(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_member_role_err, "تعذر تحديث رتبة العضو"))
            }
        }
    }

    fun removeGroupMember(
        targetUserId: String,
        isBan: Boolean,
        groupId: String = getActiveGroupId(),
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.removeGroupMember(groupId, targetUserId, isBan)
            res.onSuccess { msg ->
                loadGroupMembers(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_member_action_err, "تعذر تنفيذ الإجراء"))
            }
        }
    }

    fun approveGroupJoinRequest(
        targetUserId: String,
        groupId: String = getActiveGroupId(),
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.approveGroupJoinRequest(groupId, targetUserId)
            res.onSuccess { msg ->
                loadGroupMembers(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_join_approve_err, "تعذر اعتماد طلب الانضمام"))
            }
        }
    }

    fun rejectGroupJoinRequest(
        targetUserId: String,
        groupId: String = getActiveGroupId(),
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val res = repository.rejectGroupJoinRequest(groupId, targetUserId)
            res.onSuccess { msg ->
                loadGroupMembers(groupId)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_join_reject_err, "تعذر رفض طلب الانضمام"))
            }
        }
    }

    fun canManageSchedule(): Boolean {
        val meta = _scheduleMeta.value
        if (meta?.isInitialSetup == true) return true
        if (meta?.canEditDirectly == true) return true
        return currentUser.value?.hasPermission(Permission.MANAGE_SCHEDULE) == true
    }

    fun proposeScheduleSlotChange(
        dayOfWeek: Int,
        slotOrder: Int,
        oldSubjectId: String?,
        newSubjectId: String,
        reason: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val result = repository.proposeScheduleSlotChange(
                groupId = groupId,
                dayOfWeek = dayOfWeek,
                slotOrder = slotOrder,
                oldSubjectId = oldSubjectId,
                newSubjectId = newSubjectId,
                reason = reason
            )
            result.onSuccess { msg ->
                // A schedule proposal is also a unified community decision.
                // Take the user straight to that shared decision list after the server confirms it.
                loadCommunityDecisions()
                setSubScreen(SubScreen.COMMUNITY_DECISIONS)
                onResult(true, msg)
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_proposal_send_err, "تعذر إرسال المقترح"))
            }
        }
    }

    private val _myRoleRequests = MutableStateFlow<List<RoleRequestItem>>(emptyList())
    val myRoleRequests: StateFlow<List<RoleRequestItem>> = _myRoleRequests.asStateFlow()
    private val _myProfileChangeRequests = MutableStateFlow<List<ProfileChangeRequestItem>>(emptyList())
    val myProfileChangeRequests: StateFlow<List<ProfileChangeRequestItem>> = _myProfileChangeRequests.asStateFlow()
    private val _profileChangeInbox = MutableStateFlow<List<ProfileChangeRequestItem>>(emptyList())
    val profileChangeInbox: StateFlow<List<ProfileChangeRequestItem>> = _profileChangeInbox.asStateFlow()
    private val _isProfileChangeRequestsLoading = MutableStateFlow(false)
    val isProfileChangeRequestsLoading: StateFlow<Boolean> = _isProfileChangeRequestsLoading.asStateFlow()
    private val _profileChangeRequestsError = MutableStateFlow<String?>(null)
    val profileChangeRequestsError: StateFlow<String?> = _profileChangeRequestsError.asStateFlow()
    private val _isProfileChangeSubmitting = MutableStateFlow(false)
    val isProfileChangeSubmitting: StateFlow<Boolean> = _isProfileChangeSubmitting.asStateFlow()

    private val _myBugReports = MutableStateFlow<List<BugReportItem>>(emptyList())
    val myBugReports: StateFlow<List<BugReportItem>> = _myBugReports.asStateFlow()
    private val _isBugReportsLoading = MutableStateFlow(false)
    val isBugReportsLoading: StateFlow<Boolean> = _isBugReportsLoading.asStateFlow()
    private val _isBugReportSubmitting = MutableStateFlow(false)
    val isBugReportSubmitting: StateFlow<Boolean> = _isBugReportSubmitting.asStateFlow()
    private val _bugReportsError = MutableStateFlow<String?>(null)
    val bugReportsError: StateFlow<String?> = _bugReportsError.asStateFlow()

    fun loadMyProfileChangeRequests() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            _isProfileChangeRequestsLoading.value = true
            _profileChangeRequestsError.value = null
            repository.getMyProfileChangeRequests()
                .onSuccess { requests ->
                    if (currentUser.value?.id == userId) _myProfileChangeRequests.value = requests
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) _profileChangeRequestsError.value =
                        error.message ?: AppLocaleManager.str(R.string.vm_pcr_list_err, "تعذر تحميل طلبات تعديل البيانات")
                }
            _isProfileChangeRequestsLoading.value = false
        }
    }

    fun loadProfileChangeInbox() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            _isProfileChangeRequestsLoading.value = true
            _profileChangeRequestsError.value = null
            repository.getProfileChangeInbox()
                .onSuccess { requests ->
                    if (currentUser.value?.id == userId) _profileChangeInbox.value = requests
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) _profileChangeRequestsError.value =
                        error.message ?: AppLocaleManager.str(R.string.vm_pcr_list_err, "تعذر تحميل طلبات تعديل البيانات")
                }
            _isProfileChangeRequestsLoading.value = false
        }
    }

    fun submitProfileChangeRequest(
        request: ProfileChangeRequestBody,
        onResult: (Boolean, String) -> Unit
    ) {
        if (_isProfileChangeSubmitting.value) return
        val userId = currentUser.value?.id ?: run {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        _isProfileChangeSubmitting.value = true
        viewModelScope.launch {
            repository.submitProfileChangeRequest(request)
                .onSuccess { result ->
                    if (currentUser.value?.id == userId) {
                        loadMyProfileChangeRequests()
                        onResult(
                            true,
                            if (result.status == "PENDING_TEACHER")
                                AppLocaleManager.str(R.string.vm_pcr_submit_pending_teacher, "تم إرسال الطلب إلى معلم الشعبة للمراجعة والاعتماد")
                            else AppLocaleManager.str(R.string.vm_pcr_submit_ok, "تم إرسال الطلب إلى إدارة المدرسة بنجاح")
                        )
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_pcr_submit_err, "تعذر إرسال الطلب"))
                }
            _isProfileChangeSubmitting.value = false
        }
    }

    fun decideProfileChangeRequest(
        requestId: String,
        decision: String,
        reason: String?,
        onResult: (Boolean, String) -> Unit
    ) {
        val userId = currentUser.value?.id ?: run {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        viewModelScope.launch {
            repository.decideProfileChangeRequest(requestId, decision, reason)
                .onSuccess { message ->
                    if (currentUser.value?.id == userId) {
                        loadProfileChangeInbox()
                        onResult(true, message)
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_pcr_decide_err, "تعذر حفظ القرار"))
                }
        }
    }

    fun loadAttendanceScreen() {
        val role = currentUser.value?.role?.uppercase(Locale.ROOT) ?: return
        when (role) {
            "ADMIN", "TEACHER" -> loadAttendanceGroups()
            "STUDENT", "MODERATOR" -> loadMyAttendanceStatus()
        }
    }

    fun loadMyAttendanceStatus() {
        val user = currentUser.value ?: return
        if (!user.role.equals("STUDENT", true) && !user.role.equals("MODERATOR", true)) return
        val requestId = ++attendanceStatusRequestGeneration
        _attendanceStatusLoading.value = true
        _attendanceStatusError.value = null
        viewModelScope.launch {
            repository.getMyAttendanceStatus()
                .onSuccess { status ->
                    if (currentUser.value?.id == user.id && requestId == attendanceStatusRequestGeneration) {
                        _myAttendanceStatus.value = status
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == user.id && requestId == attendanceStatusRequestGeneration) {
                        _attendanceStatusError.value = error.message ?: AppLocaleManager.str(R.string.vm_att_status_err, "تعذر تحميل حالة الحضور")
                    }
                }
            if (currentUser.value?.id == user.id && requestId == attendanceStatusRequestGeneration) {
                _attendanceStatusLoading.value = false
            }
        }
    }

    fun checkInAttendance(onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val user = currentUser.value ?: return
        if (!user.role.equals("STUDENT", true) && !user.role.equals("MODERATOR", true)) return
        if (_attendanceCheckInLoading.value) return
        if (_myAttendanceStatus.value?.enabled != true) return
        val requestId = ++attendanceCheckInRequestGeneration
        _attendanceCheckInLoading.value = true
        viewModelScope.launch {
            repository.checkInAttendance()
                .onSuccess { result ->
                    if (currentUser.value?.id == user.id && requestId == attendanceCheckInRequestGeneration) {
                        loadMyAttendanceStatus()
                        onResult(true, if (result.alreadyRecorded) "ALREADY_RECORDED" else "CHECKED_IN")
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == user.id && requestId == attendanceCheckInRequestGeneration) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_att_checkin_err, "تعذر تسجيل الحضور"))
                        loadMyAttendanceStatus()
                    }
                }
            if (currentUser.value?.id == user.id && requestId == attendanceCheckInRequestGeneration) {
                _attendanceCheckInLoading.value = false
            }
        }
    }

    fun loadAttendanceGroups() {
        val user = currentUser.value ?: return
        if (!user.role.equals("ADMIN", true) && !user.role.equals("TEACHER", true)) return
        val requestId = ++attendanceGroupsRequestGeneration
        _attendanceGroupsLoading.value = true
        _attendanceGroupsError.value = null
        viewModelScope.launch {
            repository.getAttendanceGroups()
                .onSuccess { groups ->
                    if (currentUser.value?.id == user.id && requestId == attendanceGroupsRequestGeneration) {
                        _attendanceGroups.value = groups
                        val selected = _attendanceSelectedGroupId.value
                        val next = groups.firstOrNull { it.groupId == selected } ?: groups.firstOrNull()
                        _attendanceSelectedGroupId.value = next?.groupId

                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == user.id && requestId == attendanceGroupsRequestGeneration) {
                        _attendanceGroupsError.value = error.message ?: AppLocaleManager.str(R.string.vm_att_groups_err, "تعذر تحميل شعب الحضور")
                    }
                }
            if (currentUser.value?.id == user.id && requestId == attendanceGroupsRequestGeneration) {
                _attendanceGroupsLoading.value = false
            }
        }
    }

    fun selectAttendanceGroup(groupId: String) {
        if (_attendanceGroups.value.none { it.groupId == groupId }) return
        _attendanceSelectedGroupId.value = groupId
    }

    fun loadAttendanceRoster(groupId: String, fromDate: String, toDate: String) {
        val user = currentUser.value ?: return
        if (!user.role.equals("ADMIN", true) && !user.role.equals("TEACHER", true)) return
        if (_attendanceGroups.value.none { it.groupId == groupId }) return
        if (_attendanceSelectedGroupId.value != groupId) return

        val requestId = ++attendanceRosterRequestGeneration
        _attendanceRosterLoading.value = true
        _attendanceRosterError.value = null
        viewModelScope.launch {
            repository.getAttendanceRoster(groupId, fromDate, toDate)
                .onSuccess { roster ->
                    if (
                        currentUser.value?.id == user.id &&
                        _attendanceSelectedGroupId.value == groupId &&
                        requestId == attendanceRosterRequestGeneration
                    ) {
                        _attendanceRoster.value = roster
                    }
                }
                .onFailure { error ->
                    if (
                        currentUser.value?.id == user.id &&
                        _attendanceSelectedGroupId.value == groupId &&
                        requestId == attendanceRosterRequestGeneration
                    ) {
                        _attendanceRosterError.value = error.message ?: ""
                    }
                }
            if (
                currentUser.value?.id == user.id &&
                _attendanceSelectedGroupId.value == groupId &&
                requestId == attendanceRosterRequestGeneration
            ) {
                _attendanceRosterLoading.value = false
            }
        }
    }
    fun updateAttendanceSetting(groupId: String, enabled: Boolean, onResult: (Boolean, String) -> Unit) {
        val user = currentUser.value ?: return
        if (!user.role.equals("ADMIN", true) || _attendanceMutationLoading.value) return
        if (_attendanceGroups.value.none { it.groupId == groupId }) return
        val requestId = ++attendanceMutationRequestGeneration
        _attendanceMutationLoading.value = true
        viewModelScope.launch {
            repository.updateAttendanceSetting(groupId, enabled)
                .onSuccess {
                    if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                        _attendanceGroups.value = _attendanceGroups.value.map {
                            if (it.groupId == groupId) it.copy(enabled = enabled) else it
                        }
                        if (!enabled && _attendanceSelectedGroupId.value == groupId) {
                            _attendanceRoster.value = null
                            _attendanceRosterError.value = null
                        }
                        onResult(true, if (enabled) "ENABLED" else "DISABLED")
                        loadAttendanceGroups()
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_att_setting_err, "تعذر تحديث إعداد الحضور"))
                    }
                }
            if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                _attendanceMutationLoading.value = false
            }
        }
    }

    fun correctAttendanceRecord(
        groupId: String,
        studentId: String,
        attendanceDate: String,
        status: String,
        reason: String,
        onResult: (Boolean, String) -> Unit
    ) {
        val user = currentUser.value ?: return
        if ((!user.role.equals("ADMIN", true) && !user.role.equals("TEACHER", true)) ||
            _attendanceMutationLoading.value
        ) return
        val requestId = ++attendanceMutationRequestGeneration
        _attendanceMutationLoading.value = true
        viewModelScope.launch {
            repository.correctAttendanceRecord(groupId, studentId, attendanceDate, status, reason)
                .onSuccess {
                    if (
                        currentUser.value?.id == user.id &&
                        _attendanceSelectedGroupId.value == groupId &&
                        requestId == attendanceMutationRequestGeneration
                    ) {
                        val currentRoster = _attendanceRoster.value?.takeIf {
                            it.group?.groupId == groupId
                        }
                        if (currentRoster != null) {
                            loadAttendanceRoster(groupId, currentRoster.fromDate, currentRoster.toDate)
                        }
                        onResult(true, "UPDATED")
                    } else if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                        onResult(true, "UPDATED")
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                        onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_att_correct_err, "تعذر تصحيح سجل الحضور"))
                    }
                }
            if (currentUser.value?.id == user.id && requestId == attendanceMutationRequestGeneration) {
                _attendanceMutationLoading.value = false
            }
        }
    }

    fun loadMyBugReports() {
        val userId = currentUser.value?.id ?: return
        viewModelScope.launch {
            _isBugReportsLoading.value = true
            _bugReportsError.value = null
            repository.getMyBugReports()
                .onSuccess { reports ->
                    if (currentUser.value?.id == userId) _myBugReports.value = reports
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) _bugReportsError.value =
                        error.message ?: AppLocaleManager.str(R.string.vm_bug_load_err, "تعذر تحميل بلاغات الأعطال")
                }
            _isBugReportsLoading.value = false
        }
    }

    fun submitBugReport(
        request: CreateBugReportRequest,
        screenshot: java.io.File?,
        onResult: (Boolean, String) -> Unit
    ) {
        if (_isBugReportSubmitting.value) return
        val userId = currentUser.value?.id ?: run {
            onResult(false, AppLocaleManager.str(R.string.vm_login_required_dot, "يجب تسجيل الدخول أولاً."))
            return
        }
        _isBugReportSubmitting.value = true
        viewModelScope.launch {
            repository.createBugReport(request, screenshot)
                .onSuccess { response ->
                    if (currentUser.value?.id == userId) {
                        loadMyBugReports()
                        onResult(true, response.message ?: AppLocaleManager.str(R.string.vm_bug_submit_ok, "تم إرسال البلاغ بنجاح"))
                    }
                }
                .onFailure { error ->
                    if (currentUser.value?.id == userId) onResult(
                        false,
                        error.message ?: AppLocaleManager.str(R.string.vm_bug_submit_err, "تعذر إرسال بلاغ العطل")
                    )
                }
            _isBugReportSubmitting.value = false
        }
    }

    fun loadMyRoleRequests() {
        viewModelScope.launch {
            val list = repository.getMyRoleRequests()
            _myRoleRequests.value = list
        }
    }

    fun submitRoleUpgradeRequest(
        requestedRole: Role,
        reason: String,
        onResult: (Boolean, com.magd.tanweer.data.model.SubmitRoleUpgradeResponse?, String) -> Unit
    ) {
        viewModelScope.launch {
            val res = repository.submitRoleUpgradeRequest(
                requestedRole = requestedRole.name,
                reason = reason,
                groupId = getActiveGroupId().ifBlank { null }
            )
            res.onSuccess { resp ->
                loadMyRoleRequests()
                onResult(true, resp, resp.message ?: AppLocaleManager.str(R.string.vm_role_req_ok, "تم إرسال طلب الترقية بنجاح"))
            }.onFailure { err ->
                onResult(false, null, err.message ?: AppLocaleManager.str(R.string.vm_role_req_err, "فشل إرسال طلب الترقية"))
            }
        }
    }

    fun redeemRoleCode(
        code: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            val res = repository.redeemRoleCode(code.trim())
            res.onSuccess { resp ->
                loadMyRoleRequests()
                repository.syncProfile()
                onResult(true, resp.message ?: AppLocaleManager.str(R.string.vm_role_redeem_ok, "تم تفعيل الرتبة بنجاح 🎉"))
            }.onFailure { err ->
                onResult(false, err.message ?: AppLocaleManager.str(R.string.vm_role_redeem_err, "رمز التفعيل غير صالح أو منتهي الصلاحية"))
            }
        }
    }

    fun getSubjectsForCurrentGrade(): List<SubjectItem> {
        val gradeId = currentUser.value?.gradeId ?: 10
        return SchoolHierarchy.getSubjectsForGrade(gradeId)
    }

    fun getScheduleSubjectsForCurrentGrade(): List<SubjectItem> {
        val gradeId = currentUser.value?.gradeId ?: 10
        val baseSubjects = SchoolHierarchy.getSubjectsForGrade(gradeId)
            .filter { it.id != "computer" && !it.name.contains("حاسوب") }
        val peSubject = SubjectItem("pe", AppLocaleManager.str(R.string.vm_subject_pe, "التربية الرياضية"), "🏃‍♂️", "#FF5252")
        val activitySubject = SubjectItem("activity", AppLocaleManager.str(R.string.vm_subject_activity, "النشاط اللاصفي"), "🎨", "#AB47BC")
        val list = baseSubjects.toMutableList()
        if (list.none { it.id == "pe" }) {
            list.add(peSubject)
        }
        if (list.none { it.id == "activity" }) {
            list.add(activitySubject)
        }
        return list
    }

    // =========================================================================
    // AUTH UI STATE, CONNECTION DIAGNOSTICS & RECOVERY HELPERS
    // =========================================================================

    fun setForegroundRecoveryActive(active: Boolean) {
        networkRecoveryCenter.startWatchingRecoveryChanges(active)
    }

    fun openConnectionHelp(
        operationName: String = "manual_connection_help",
        retryAction: (() -> Unit)? = null
    ) {
        val current = _subScreen.value
        if (current != SubScreen.CONNECTION_HELP) {
            connectionHelpReturnDestination = _currentTab.value to current
        }
        if (retryAction != null) {
            connectionRetryContext = ConnectionRetryContext(operationName, retryAction)
            _canRetryConnectionOperation.value = true
        } else {
            connectionRetryContext = null
            _canRetryConnectionOperation.value = false
        }
        navigateToSubScreen(SubScreen.CONNECTION_HELP)
    }

    fun retryConnectionOperation() {
        val retry = connectionRetryContext ?: return
        connectionRetryContext = null
        _canRetryConnectionOperation.value = false
        navigateBack()
        retry.execute()
    }

    fun runConnectionDiagnosis(
        operationName: String = "manual_check",
        classifiedError: ClassifiedError? = latestDiagnosticReport.value?.classifiedError,
        includeRetryOperationAction: Boolean = false
    ) {
        viewModelScope.launch {
            networkRecoveryCenter.runDiagnostic(
                operationName = operationName,
                classifiedError = classifiedError,
                includeRetryOperationAction = includeRetryOperationAction
            )
        }
    }

    fun dismissRecoveryReadyNotice() {
        networkRecoveryCenter.clearRecoveryNotice()
    }

    fun updateAuthMode(mode: AuthMode) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                authMode = mode,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun updateAuthFullName(value: String) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                fullName = value,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun updateAuthPhoneDigits(digits: String) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                rawPhoneDigits = digits,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun updateAuthPassword(value: String) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                password = value,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun toggleAuthPasswordVisibility() {
        _authUiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    fun updateAuthRecoveryCode(value: String) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                recoveryCodeInput = value,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun updateAuthGrade(gradeId: Int) {
        pendingAuthRetry = null
        val grade = SchoolHierarchy.grades.find { it.id == gradeId }
        _authUiState.update { current ->
            val nextSection = if (grade != null && !grade.allowedSections.contains(current.selectedSectionId)) {
                grade.allowedSections.firstOrNull() ?: "A"
            } else {
                current.selectedSectionId
            }
            current.copy(
                selectedGradeId = gradeId,
                selectedSectionId = nextSection,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun updateAuthSection(sectionId: String) {
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                selectedSectionId = sectionId,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
    }

    fun openAuthConnectionHelp() {
        _authUiState.update { it.copy(isConnectionHelpOpen = true) }
        val state = _authUiState.value
        runConnectionDiagnosis(
            operationName = "auth_${state.authMode.name.lowercase()}",
            classifiedError = state.classifiedError,
            includeRetryOperationAction = state.canRetryLastAttempt && pendingAuthRetry != null
        )
    }

    fun closeAuthConnectionHelp() {
        _authUiState.update { it.copy(isConnectionHelpOpen = false) }
    }

    fun retryLastAuthAttempt() {
        val pending = pendingAuthRetry ?: return
        val state = _authUiState.value
        if (!state.canRetryLastAttempt || state.isSubmitting) return
        if (state.authMode != pending.mode) {
            pendingAuthRetry = null
            _authUiState.update { it.copy(canRetryLastAttempt = false) }
            return
        }
        val stateHasInputs = when (pending.mode) {
            AuthMode.REGISTER -> state.fullName.isNotBlank() || state.rawPhoneDigits.isNotBlank() || state.password.isNotBlank()
            AuthMode.LOGIN_PHONE_PASS -> state.rawPhoneDigits.isNotBlank() || state.password.isNotBlank()
            AuthMode.LOGIN_RECOVERY_CODE -> state.recoveryCodeInput.isNotBlank()
        }
        if (stateHasInputs && authStateFingerprint(pending.mode, state) != pending.fingerprint) {
            pendingAuthRetry = null
            _authUiState.update { it.copy(canRetryLastAttempt = false) }
            return
        }
        pending.execute()
    }

    fun register(
        fullName: String,
        phone: String,
        pass: String,
        gradeId: Int,
        sectionId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_authUiState.value.isSubmitting) return
        val idempotencyKey = networkRecoveryCenter.getOrCreateRegisterIdempotencyKey(
            fullName = fullName,
            phoneE164 = phone,
            password = pass,
            gradeId = gradeId,
            sectionId = sectionId
        )
        val attemptFingerprint = buildRegisterFingerprint(fullName, phone, pass, gradeId, sectionId)
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                isSubmitting = true,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
        viewModelScope.launch {
            val result = repository.register(
                fullName = fullName,
                phone = phone,
                pass = pass,
                gradeId = gradeId,
                sectionId = sectionId,
                idempotencyKey = idempotencyKey
            )
            result.onSuccess { pair ->
                restoreAcademicSelection(pair.first)
                if (pair.second.isNotEmpty()) {
                    _recoveryCodeDialog.value = pair.second
                }
                networkRecoveryCenter.clearRegisterIdempotencyKey()
                networkRecoveryCenter.clearDiagnostics()
                pendingAuthRetry = null
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        password = "",
                        recoveryCodeInput = "",
                        errorMessage = null,
                        classifiedError = null,
                        isConnectionHelpOpen = false,
                        canRetryLastAttempt = false
                    )
                }
                // The current-user startup coordinator performs the required server pull.
                onSuccess()
            }.onFailure { err ->
                val classified = (err as? TanweerNetworkException)?.classifiedError
                val message = err.message ?: AppLocaleManager.str(R.string.vm_register_err, "فشل إنشاء الحساب")
                if (isPermanentRegisterRejection(classified)) {
                    networkRecoveryCenter.clearRegisterIdempotencyKey()
                }
                val canRetry = classified == null || classified.isRetryable
                pendingAuthRetry = if (canRetry) {
                    PendingAuthRetry(
                        fingerprint = attemptFingerprint,
                        mode = AuthMode.REGISTER,
                        execute = {
                            register(fullName, phone, pass, gradeId, sectionId, onSuccess, onError)
                        }
                    )
                } else {
                    null
                }
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = message,
                        classifiedError = classified,
                        canRetryLastAttempt = canRetry
                    )
                }
                if (classified != null && shouldDiagnoseAuthFailure(classified)) {
                    runConnectionDiagnosis(
                        operationName = "auth_register",
                        classifiedError = classified,
                        includeRetryOperationAction = canRetry
                    )
                }
                onError(message)
            }
        }
    }

    fun login(
        phone: String,
        pass: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_authUiState.value.isSubmitting) return
        val attemptFingerprint = buildLoginFingerprint(phone, pass)
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                isSubmitting = true,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
        viewModelScope.launch {
            val result = repository.login(phone, pass)
            result.onSuccess { user ->
                restoreAcademicSelection(user)
                networkRecoveryCenter.clearRegisterIdempotencyKey()
                networkRecoveryCenter.clearDiagnostics()
                pendingAuthRetry = null
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        password = "",
                        recoveryCodeInput = "",
                        errorMessage = null,
                        classifiedError = null,
                        isConnectionHelpOpen = false,
                        canRetryLastAttempt = false
                    )
                }
                // The current-user startup coordinator performs the required server pull.
                onSuccess()
            }.onFailure { err ->
                val classified = (err as? TanweerNetworkException)?.classifiedError
                val message = err.message ?: AppLocaleManager.str(R.string.vm_login_err, "فشل تسجيل الدخول")
                val canRetry = classified == null || classified.isRetryable
                pendingAuthRetry = if (canRetry) {
                    PendingAuthRetry(
                        fingerprint = attemptFingerprint,
                        mode = AuthMode.LOGIN_PHONE_PASS,
                        execute = {
                            login(phone, pass, onSuccess, onError)
                        }
                    )
                } else {
                    null
                }
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = message,
                        classifiedError = classified,
                        canRetryLastAttempt = canRetry
                    )
                }
                if (classified != null && shouldDiagnoseAuthFailure(classified)) {
                    runConnectionDiagnosis(
                        operationName = "auth_login",
                        classifiedError = classified,
                        includeRetryOperationAction = canRetry
                    )
                }
                onError(message)
            }
        }
    }

    fun loginWithRecoveryCode(
        code: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_authUiState.value.isSubmitting) return
        val attemptFingerprint = "RECOVERY|${code.trim()}"
        pendingAuthRetry = null
        _authUiState.update {
            it.copy(
                isSubmitting = true,
                errorMessage = null,
                classifiedError = null,
                canRetryLastAttempt = false
            )
        }
        viewModelScope.launch {
            val result = repository.loginWithRecoveryCode(code)
            result.onSuccess { user ->
                restoreAcademicSelection(user)
                networkRecoveryCenter.clearRegisterIdempotencyKey()
                networkRecoveryCenter.clearDiagnostics()
                pendingAuthRetry = null
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        password = "",
                        recoveryCodeInput = "",
                        errorMessage = null,
                        classifiedError = null,
                        isConnectionHelpOpen = false,
                        canRetryLastAttempt = false
                    )
                }
                // The current-user startup coordinator performs the required server pull.
                onSuccess()
            }.onFailure { err ->
                val classified = (err as? TanweerNetworkException)?.classifiedError
                val message = err.message ?: AppLocaleManager.str(R.string.vm_recovery_login_err, "فشل تسجيل الدخول بالرقم السري")
                val canRetry = classified == null || classified.isRetryable
                pendingAuthRetry = if (canRetry) {
                    PendingAuthRetry(
                        fingerprint = attemptFingerprint,
                        mode = AuthMode.LOGIN_RECOVERY_CODE,
                        execute = {
                            loginWithRecoveryCode(code, onSuccess, onError)
                        }
                    )
                } else {
                    null
                }
                _authUiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = message,
                        classifiedError = classified,
                        canRetryLastAttempt = canRetry
                    )
                }
                if (classified != null && shouldDiagnoseAuthFailure(classified)) {
                    runConnectionDiagnosis(
                        operationName = "auth_recovery_login",
                        classifiedError = classified,
                        includeRetryOperationAction = canRetry
                    )
                }
                onError(message)
            }
        }
    }

    private fun normalizeDigitsForFingerprint(phoneOrDigits: String): String {
        val digits = phoneOrDigits.filter { it.isDigit() }
        return if (digits.startsWith("967") && digits.length >= 12) digits.removePrefix("967") else digits
    }

    private fun buildRegisterFingerprint(
        fullName: String,
        phoneOrDigits: String,
        password: String,
        gradeId: Int,
        sectionId: String
    ): String = listOf(
        "REGISTER",
        fullName.trim().replace(Regex("""\s+"""), " "),
        normalizeDigitsForFingerprint(phoneOrDigits),
        password.trim(),
        gradeId.toString(),
        sectionId.trim().uppercase(Locale.US)
    ).joinToString("|")

    private fun buildLoginFingerprint(phoneOrDigits: String, password: String): String = listOf(
        "LOGIN",
        normalizeDigitsForFingerprint(phoneOrDigits),
        password.trim()
    ).joinToString("|")

    private fun authStateFingerprint(mode: AuthMode, state: AuthUiState): String = when (mode) {
        AuthMode.REGISTER -> buildRegisterFingerprint(
            fullName = state.fullName,
            phoneOrDigits = state.rawPhoneDigits,
            password = state.password,
            gradeId = state.selectedGradeId,
            sectionId = state.selectedSectionId
        )
        AuthMode.LOGIN_PHONE_PASS -> buildLoginFingerprint(
            phoneOrDigits = state.rawPhoneDigits,
            password = state.password
        )
        AuthMode.LOGIN_RECOVERY_CODE -> "RECOVERY|${state.recoveryCodeInput.trim()}"
    }

    private fun isPermanentRegisterRejection(classified: ClassifiedError?): Boolean {
        if (classified == null) return false
        if (classified.category == NetworkFailureCategory.HTTP_403_FORBIDDEN) return true
        if (classified.apiErrorCode in PERMANENT_REGISTER_ERROR_CODES) return true
        if (classified.category == NetworkFailureCategory.HTTP_400_CLIENT &&
            classified.apiErrorCode != "REGISTRATION_IN_PROGRESS"
        ) {
            return true
        }
        return false
    }

    private fun shouldDiagnoseAuthFailure(classified: ClassifiedError): Boolean {
        return classified.isNetworkOrTransportIssue ||
            classified.category == NetworkFailureCategory.HTTP_404_NOT_FOUND ||
            classified.category == NetworkFailureCategory.HTTP_429_RATE_LIMITED ||
            classified.category == NetworkFailureCategory.HTTP_5XX_SERVER
    }

    fun updateProfile(
        fullName: String?,
        gradeId: Int?,
        sectionId: String?,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            val previousDefaultGroupId = currentUser.value?.defaultGroupId
            val result = repository.updateProfile(fullName, gradeId, sectionId)
            result.onSuccess { user ->
                restoreAcademicSelection(user, resetGroup = previousDefaultGroupId != user.defaultGroupId)
                syncInitialData(getActiveGroupId(), _selectedDate.value, isExplicitAction = true)
                onSuccess()
            }.onFailure { err ->
                onError(err.message ?: AppLocaleManager.str(R.string.vm_profile_update_err, "فشل تحديث البيانات"))
            }
        }
    }

    fun logout() {
        _isCheckingAuth.value = true
        viewModelScope.launch {
            try {
                repository.logout(getApplication())
            } catch (e: Exception) {
                android.util.Log.e("TanweerViewModel", "Local logout cleanup failed", e)
            } finally {
                dataGenerationVerified = false
                resetUserScopedUiState()
                networkRecoveryCenter.clearRegisterIdempotencyKey()
                _authUiState.value = AuthUiState()
                _isCheckingAuth.value = false
            }
        }
    }

    fun addLesson(
        subjectId: String,
        title: String,
        description: String?,
        date: String = _selectedDate.value
    ) {
        viewModelScope.launch {
            addLessonWithPages(subjectId, title, description, date, emptyList())
        }
    }

    suspend fun addLessonWithPages(
        subjectId: String,
        title: String,
        description: String?,
        date: String = _selectedDate.value,
        pages: List<com.magd.tanweer.util.ProcessedPageResult>,
        expectedAccountId: String? = null
    ): Result<PublicationResult> {
        val user = currentUser.value
            ?: return Result.failure(Exception(AppLocaleManager.str(R.string.vm_not_logged_in, "لم يتم تسجيل الدخول")))
        val groupId = getActiveGroupId()
        if (expectedAccountId != null && (user.id != expectedAccountId || currentUser.value?.id != expectedAccountId)) {
            return Result.failure(IllegalStateException(AppLocaleManager.str(R.string.vm_account_changed_before_pub, "تغير الحساب النشط قبل إتمام النشر")))
        }
        val gradeName = user.gradeId?.let { SchoolHierarchy.getGradeName(it) } ?: AppLocaleManager.str(R.string.repo_school_admin_label, "إدارة المدرسة")
        val secAr = user.sectionId?.let { SchoolHierarchy.getSectionArabicName(it) } ?: ""
        val res = repository.addLessonWithPages(
            groupId = groupId,
            date = date,
            subjectId = subjectId,
            title = title,
            description = description,
            authorName = user.fullName,
            authorGradeSection = "$gradeName — $secAr",
            pages = pages
        )
        if (res.isSuccess) {
            closeUploadDialog()
        }
        return res
    }

    val todayPlannedHomeworkIds = currentUser.flatMapLatest { user ->
        if (user != null) {
            repository.getPlannedHomeworkIds(user.id, getTodayDateString())
        } else {
            flowOf(emptyList())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun togglePlannedHomework(
        homeworkId: String,
        title: String,
        subjectName: String?,
        onResult: ((isNowPlanned: Boolean) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val today = getTodayDateString()
        viewModelScope.launch {
            val planned = todayPlannedHomeworkIds.value.contains(homeworkId)
            if (planned) {
                repository.removeDailyPlanByHomework(homeworkId, user.id)
                onResult?.invoke(false)
            } else {
                repository.addToDailyPlan(
                    userId = user.id,
                    homeworkId = homeworkId,
                    title = title,
                    subjectName = subjectName,
                    planDate = today
                )
                onResult?.invoke(true)
            }
        }
    }

    fun getDailyPlanForDate(date: String = getTodayDateString()): Flow<List<DailyPlanItem>> {
        val userId = currentUser.value?.id ?: ""
        return repository.getDailyPlan(userId, date)
    }

    fun toggleDailyPlanItem(id: String, currentCompleted: Boolean) {
        viewModelScope.launch {
            repository.toggleDailyPlanItem(id, !currentCompleted)
        }
    }

    fun removeDailyPlanItem(id: String) {
        viewModelScope.launch {
            repository.removeDailyPlanItem(id)
        }
    }

    fun addHomework(
        subjectId: String,
        title: String,
        details: String?,
        pageNumbers: String?,
        questionNumbers: String?,
        dueDate: String,
        studyDate: String = _selectedDate.value,
        taskType: String = "HOMEWORK",
        pages: List<com.magd.tanweer.util.ProcessedPageResult> = emptyList(),
        isOfficial: Boolean = false,
        onResult: ((Result<PublicationResult>) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val result = if (pages.isNotEmpty()) {
                repository.addHomeworkWithImages(
                    groupId = groupId,
                    studyDate = studyDate,
                    dueDate = dueDate,
                    subjectId = subjectId,
                    title = title,
                    details = details,
                    pageNumbers = pageNumbers,
                    questionNumbers = questionNumbers,
                    taskType = taskType,
                    pages = pages,
                    isOfficial = isOfficial
                )
            } else {
                repository.addHomework(
                    groupId = groupId,
                    studyDate = studyDate,
                    dueDate = dueDate,
                    subjectId = subjectId,
                    title = title,
                    details = details,
                    pageNumbers = pageNumbers,
                    questionNumbers = questionNumbers,
                    taskType = taskType,
                    isOfficial = isOfficial
                )
            }
            onResult?.invoke(result)
            if (result.isSuccess) {
                onComplete?.invoke()
            }
        }
    }

    fun updateHomework(
        homeworkId: String,
        dueDate: String,
        title: String,
        details: String,
        pageNumbers: String,
        questionNumbers: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            onResult?.invoke(
                repository.updateHomework(
                    homeworkId = homeworkId,
                    dueDate = dueDate,
                    title = title,
                    details = details,
                    pageNumbers = pageNumbers,
                    questionNumbers = questionNumbers
                )
            )
        }
    }

    fun deleteHomework(homeworkId: String, onResult: ((Result<Unit>) -> Unit)? = null) {
        viewModelScope.launch {
            onResult?.invoke(repository.deleteHomework(homeworkId))
        }
    }

    fun toggleHomework(
        homeworkId: String,
        currentStatus: Boolean,
        onResult: ((com.magd.tanweer.data.local.HomeworkToggleResult) -> Unit)? = null
    ) {
        viewModelScope.launch {
            triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.CLICK)
            val res = repository.toggleHomeworkCompletion(homeworkId, currentStatus)
            if (res is com.magd.tanweer.data.local.HomeworkToggleResult.SyncedWithServer) {
                triggerHaptic(com.magd.tanweer.util.TanweerHapticManager.HapticType.SUCCESS)
            }
            onResult?.invoke(res)
        }
    }

    fun addExam(
        subjectId: String,
        title: String,
        requiredChapters: String?,
        notes: String?,
        examDate: String,
        examType: String = "MONTHLY",
        isOfficial: Boolean = false,
        onResult: ((Result<com.magd.tanweer.data.local.ExamAddResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.addExam(
                groupId = groupId,
                examDate = examDate,
                subjectId = subjectId,
                title = title,
                requiredChapters = requiredChapters,
                notes = notes,
                examType = examType,
                isOfficial = isOfficial
            )
            onResult?.invoke(res)
        }
    }

    fun updateExam(
        examId: String,
        subjectId: String,
        title: String,
        requiredChapters: String,
        notes: String,
        examDate: String,
        examType: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            onResult?.invoke(
                repository.updateExam(
                    examId = examId,
                    examDate = examDate,
                    subjectId = subjectId,
                    title = title,
                    requiredChapters = requiredChapters,
                    notes = notes,
                    examType = examType
                )
            )
        }
    }
    fun retryFailedExam(examId: String, onResult: ((Result<Unit>) -> Unit)? = null) {
        viewModelScope.launch {
            onResult?.invoke(repository.retryFailedExam(examId))
        }
    }

    fun discardFailedExam(examId: String, onResult: ((Result<Unit>) -> Unit)? = null) {
        viewModelScope.launch {
            onResult?.invoke(repository.discardFailedExam(examId))
        }
    }
    fun deleteExam(examId: String, onResult: ((Result<com.magd.tanweer.data.local.ExamDeleteResult>) -> Unit)? = null) {
        viewModelScope.launch {
            val res = repository.deleteExamById(examId)
            onResult?.invoke(res)
        }
    }

    fun addEvent(
        title: String,
        description: String?,
        category: String,
        eventDate: String,
        timeStr: String?,
        location: String?,
        onResult: ((Result<com.magd.tanweer.data.local.EventAddResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.addEvent(
                groupId = groupId,
                eventDate = eventDate,
                timeStr = timeStr,
                title = title,
                description = description,
                category = category,
                location = location
            )
            onResult?.invoke(res)
        }
    }

    fun createHoliday(
        title: String,
        reason: String,
        eventDate: String,
        isSchoolWide: Boolean,
        onResult: ((Result<com.magd.tanweer.data.local.EventAddResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.createHoliday(
                groupId = groupId,
                eventDate = eventDate,
                title = title,
                reason = reason,
                isSchoolWide = isSchoolWide
            )
            if (res.isSuccess) {
                val ym = eventDate.take(7)
                syncCalendarMonth(groupId, ym)
                repository.syncEvents(groupId)
            }
            onResult?.invoke(res)
        }
    }

    fun updateEvent(
        eventId: String,
        previousEventDate: String,
        eventDate: String,
        timeStr: String?,
        title: String,
        description: String?,
        location: String?,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) {
        if (currentUser.value == null) {
            onResult?.invoke(Result.failure(IllegalStateException(AppLocaleManager.str(R.string.vm_event_edit_login_required, "يلزم تسجيل الدخول لتعديل الفعالية"))))
            return
        }
        val syncScopeId = getActiveGroupId()
        viewModelScope.launch {
            val result = repository.updateEvent(
                eventId = eventId,
                eventDate = eventDate,
                timeStr = timeStr,
                title = title,
                description = description,
                location = location
            )
            if (result.isSuccess && syncScopeId.isNotBlank()) {
                repository.syncEvents(syncScopeId)
                val previousMonth = previousEventDate.take(7)
                val updatedMonth = eventDate.take(7)
                if (previousMonth.length == 7) repository.syncCalendarMonth(syncScopeId, previousMonth)
                if (updatedMonth.length == 7 && updatedMonth != previousMonth) {
                    repository.syncCalendarMonth(syncScopeId, updatedMonth)
                }
            }
            onResult?.invoke(result)
        }
    }

    fun deleteEvent(
        eventId: String,
        originalEventDate: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) {
        if (currentUser.value == null) {
            onResult?.invoke(Result.failure(IllegalStateException(AppLocaleManager.str(R.string.vm_event_delete_login_required, "يلزم تسجيل الدخول لحذف الفعالية"))))
            return
        }
        val syncScopeId = getActiveGroupId()
        viewModelScope.launch {
            val result = repository.deleteEvent(eventId)
            if (result.isSuccess && syncScopeId.isNotBlank()) {
                repository.syncEvents(syncScopeId)
                val affectedMonth = originalEventDate.take(7)
                if (affectedMonth.length == 7) repository.syncCalendarMonth(syncScopeId, affectedMonth)
            }
            onResult?.invoke(result)
        }
    }

    fun addIssue(
        title: String,
        description: String?,
        subjectId: String? = null,
        homeworkId: String? = null,
        examId: String? = null,
        onResult: ((Result<com.magd.tanweer.data.local.IssueAddResult>) -> Unit)? = null
    ) {
        val user = currentUser.value ?: return
        val groupId = getActiveGroupId()
        viewModelScope.launch {
            val res = repository.createIssue(
                groupId = groupId,
                title = title,
                description = description,
                subjectId = subjectId,
                authorName = user.fullName,
                homeworkId = homeworkId,
                examId = examId
            )
            onResult?.invoke(res)
        }
    }

    fun syncAllComprehensive(onFinished: ((ComprehensiveSyncReport) -> Unit)? = null) {
        viewModelScope.launch {
            val user = currentUser.value
            val groupId = getActiveGroupId()

            val succeeded = mutableListOf<String>()
            val failed = mutableListOf<Pair<String, String>>()
            val offline = mutableListOf<String>()

            fun processResult(sectionName: String, res: com.magd.tanweer.data.repository.SyncResult) {
                when (res) {
                    is com.magd.tanweer.data.repository.SyncResult.Success -> succeeded.add(sectionName)
                    is com.magd.tanweer.data.repository.SyncResult.Offline -> offline.add(sectionName)
                    is com.magd.tanweer.data.repository.SyncResult.Error -> failed.add(sectionName to res.message)
                }
            }

            processResult(AppLocaleManager.str(R.string.vm_sync_sec_profile, "الملف الشخصي"), repository.syncProfile())
            processResult(AppLocaleManager.str(R.string.vm_sync_sec_groups, "الشُعب المدرسية"), repository.syncGroups())

            if (groupId.isNotBlank()) {
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_schedule, "الجدول المدرسي"), repository.syncSchedule(groupId))
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_day, "دروس اليوم"), repository.syncDay(groupId, _selectedDate.value))
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_homeworks, "الواجبات المنزلية"), repository.syncHomeworks(groupId))
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_exams, "جدول الاختبارات"), repository.syncExams(groupId))
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_issues, "استفسارات الشعبة"), repository.syncIssues(groupId))
                processResult(AppLocaleManager.str(R.string.vm_sync_sec_events, "الفعاليات المدرسية"), repository.syncEvents(groupId))
                if (user != null && user.gradeId != null) {
                    processResult(AppLocaleManager.str(R.string.vm_sync_sec_books, "المناهج والكتب"), repository.syncBooks(user.gradeId))
                }
            } else {
                offline.add(AppLocaleManager.str(R.string.vm_sync_sec_no_group, "أقسام الشعبة والجدول (لم يتم تحديد شعبة دراسية مفعلة بعد)"))
            }

            // Sync multi-group academic archive to preserve complete student history across groups as an independent section
            processResult(AppLocaleManager.str(R.string.vm_sync_sec_archive, "الأرشيف الأكاديمي التاريخي الشامل"), repository.syncStudentAcademicArchive())

            // Flush offline outbox queue with precise tracking
            val outboxResult = try {
                repository.processOutboxQueue()
            } catch (e: Exception) {
                Result.failure(e)
            }
            val processedOutbox = outboxResult.getOrDefault(0)
            val outboxErr = outboxResult.exceptionOrNull()?.message
            if (outboxErr != null) {
                failed.add(AppLocaleManager.str(R.string.vm_sync_outbox_failed, "طابور العمليات غير المتصلة") to outboxErr)
            } else if (processedOutbox > 0) {
                succeeded.add(AppLocaleManager.str(R.string.vm_sync_outbox_ok, "طابور العمليات غير المتصلة (تم رفع %1\$d عمليات بنجاح)", processedOutbox))
            }

            val remainingPending = repository.getPendingOutboxCountSync()
            if (user != null) {
                val flushedHw = homeworkV2Repository.flushPendingSubmissions(user.id)
                if (flushedHw > 0) {
                    succeeded.add(AppLocaleManager.str(R.string.vm_sync_hw_subs_ok, "تسليمات الواجبات المحفوظة محلياً (تم إرسال %1\$d)", flushedHw))
                }
            }

            val isAllOk = failed.isEmpty() && offline.isEmpty() && remainingPending == 0 && outboxErr == null
            val summary = when {
                isAllOk ->
                    AppLocaleManager.str(R.string.vm_sync_all_ok, "اكتملت مزامنة جميع الأقسام وتأكيدها مع الخادم بنجاح (%1\$d أقسام) ✓", succeeded.size)
                failed.isEmpty() && (offline.isNotEmpty() || remainingPending > 0) ->
                    AppLocaleManager.str(R.string.vm_sync_partial_offline, "تم تحديث الأقسام (%1\$d ناجحة). يوجد %2\$d أقسام معتمدة على التخزين المؤقت، و%3\$d عمليات محفوظة بانتظار الرفع ⏳", succeeded.size, offline.size, remainingPending)
                failed.isNotEmpty() && succeeded.isNotEmpty() ->
                    AppLocaleManager.str(R.string.vm_sync_partial_failed, "اكتملت %1\$d أقسام، وتعذرت مزامنة %2\$d أقسام (%3\$s). المعلق محلياً: %4\$d", succeeded.size, failed.size, failed.joinToString { it.first }, remainingPending)
                else ->
                    AppLocaleManager.str(R.string.vm_sync_all_offline, "تعذر الاتصال بالخادم. بياناتك محفوظة في جهازك وستُزامن تلقائياً فور توفر الإنترنت ⏳")
            }

            triggerHaptic(if (isAllOk) com.magd.tanweer.util.TanweerHapticManager.HapticType.SUCCESS else com.magd.tanweer.util.TanweerHapticManager.HapticType.WARNING)

            val report = ComprehensiveSyncReport(
                succeededSections = succeeded,
                failedSections = failed,
                offlineSections = offline,
                pendingOutboxCount = remainingPending,
                processedOutboxCount = processedOutbox,
                outboxError = outboxErr,
                isAllSucceeded = isAllOk,
                summaryMessage = summary
            )

            onFinished?.invoke(report)
        }
    }

    fun syncIssueDetails(issueId: String) {
        viewModelScope.launch {
            repository.syncIssueDetails(issueId)
        }
    }

    fun queueDeleteIssue(issueId: String, onDone: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            onDone(repository.queueDeleteIssue(issueId))
        }
    }

    suspend fun refreshIssueDetails(issueId: String): SyncResult = repository.syncIssueDetails(issueId)

    fun addIssueComment(
        issueId: String,
        comment: String,
        onDone: (Result<com.magd.tanweer.data.local.CommentAddResult>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = repository.addIssueComment(issueId, comment)
            onDone(res)
        }
    }

    fun markBestAnswer(
        issueId: String,
        commentId: String,
        onResult: ((Result<Unit>) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val res = repository.markBestAnswer(issueId, commentId)
            onResult?.invoke(res)
        }
    }

    fun retrySyncHomework(homeworkId: String) {
        viewModelScope.launch {
            repository.retrySyncHomework(homeworkId)
        }
    }

    fun retryFailedOutboxMutations(onResult: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val requeued = repository.mutationQueue.retryFailedMutations()
            onResult(requeued)
        }
    }

    fun retrySyncContent(contentId: String) {
        viewModelScope.launch {
            repository.retrySyncContent(contentId)
        }
    }

    fun retrySyncComment(issueId: String, commentId: String, commentText: String) {
        viewModelScope.launch {
            repository.retrySyncIssueComment(issueId, commentId, commentText)
        }
    }

    fun joinGroup(
        groupId: String,
        reason: String? = null,
        onResult: (isSuccess: Boolean, status: String, message: String) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.joinGroup(groupId, reason)
            result.onSuccess { response ->
                syncGroups(isRefresh = true)
                val status = response.status ?: "ACTIVE"
                val msg = response.message ?: if (status == "ACTIVE") AppLocaleManager.str(R.string.vm_join_active_ok, "تم الانضمام إلى المجموعة بنجاح") else AppLocaleManager.str(R.string.vm_join_pending_ok, "تم إرسال طلب الانضمام، بانتظار موافقة المشرف")
                onResult(true, status, msg)
            }.onFailure {
                onResult(false, "ERROR", it.message ?: AppLocaleManager.str(R.string.vm_join_err, "فشل الانضمام للمجموعة"))
            }
        }
    }

    fun createPublicGroup(
        name: String,
        description: String? = null,
        icon: String? = "👥",
        visibility: String = "PUBLIC",
        chatPolicy: String = "MEMBERS",
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            val res = repository.createPublicGroup(name, description, icon, visibility, chatPolicy)
            res.onSuccess {
                syncGroups(isRefresh = true)
                onResult(true, it.message ?: AppLocaleManager.str(R.string.vm_group_create_ok, "تم إنشاء المجموعة بنجاح"))
            }.onFailure {
                onResult(false, it.message ?: AppLocaleManager.str(R.string.vm_group_create_err, "تعذر إنشاء المجموعة"))
            }
        }
    }

    fun leaveGroup(groupId: String, onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            repository.leaveGroup(groupId)
                .onSuccess { message ->
                    syncGroups(isRefresh = true)
                    if (_selectedGroupId.value == groupId) {
                        currentUser.value?.defaultGroupId?.takeIf { it.isNotBlank() && it != groupId }?.let {
                            setSelectedGroup(it)
                        }
                    }
                    onResult(true, message)
                }
                .onFailure { error ->
                    onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_group_leave_err, "تعذر مغادرة المجموعة"))
                }
        }
    }

    fun dismissSchoolAnnouncement(
        eventId: String,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            repository.dismissSchoolAnnouncement(eventId)
                .onSuccess { onResult(true, AppLocaleManager.str(R.string.vm_announcement_dismiss_ok, "تم إخفاء التعميم من هذا الحساب فقط")) }
                .onFailure { error -> onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_announcement_dismiss_err, "تعذر إخفاء التعميم")) }
        }
    }
    fun publishSchoolAnnouncement(
        title: String,
        content: String,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.addEvent(
                groupId = "all",
                eventDate = getTodayDateString(),
                title = title.trim(),
                timeStr = null,
                category = "ANNOUNCEMENT",
                description = content.trim(),
                location = null
            )
            result.onSuccess {
                val groupId = getActiveGroupId()
                if (groupId.isNotBlank()) repository.syncEvents(groupId)
                onResult(true, AppLocaleManager.str(R.string.vm_announcement_publish_ok, "تم نشر التعميم رسمياً، وسيظهر في الصفحة الرئيسية والفعاليات لجميع أعضاء المدرسة."))
            }.onFailure { error ->
                onResult(false, error.message ?: AppLocaleManager.str(R.string.vm_announcement_publish_err, "تعذر نشر التعميم المدرسي"))
            }
        }
    }

    fun openPrivateChatFromNotification(conversationId: String) {
        val target = conversationId.trim()
        if (target.isBlank() || target.length > 128 || currentUser.value?.id.isNullOrBlank()) return
        _privateChatNavigationRequest.value = PrivateChatNavigationRequest(
            requestId = ++privateChatNavigationSequence,
            conversationId = target
        )
        sectionNavigationBackStack.clear()
        _currentTab.value = NavigationTab.MORE
        setSubScreen(SubScreen.PRIVATE_CHATS)
    }

    fun consumePrivateChatNavigationRequest(requestId: Long) {
        if (_privateChatNavigationRequest.value?.requestId == requestId) {
            _privateChatNavigationRequest.value = null
        }
    }

    fun loadPrivateChatContacts(onResult: (List<com.magd.tanweer.data.remote.PrivateChatContact>) -> Unit) {
        viewModelScope.launch {
            onResult(repository.privateChat.loadContacts())
        }
    }

    fun refreshPrivateConversations(archived: Boolean = false, onComplete: ((Boolean) -> Unit)? = null) {
        val accountId = currentUser.value?.id ?: return
        viewModelScope.launch {
            onComplete?.invoke(repository.privateChat.refreshConversations(accountId, archived))
        }
    }

    fun createPrivateConversation(targetUserId: String, onComplete: (String?) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(null)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.createConversation(accountId, targetUserId))
        }
    }

    fun syncPrivateMessages(conversationId: String, onComplete: ((Boolean) -> Unit)? = null) {
        val accountId = currentUser.value?.id ?: return
        viewModelScope.launch {
            val synced = repository.privateChat.syncMessages(accountId, conversationId)
            repository.privateChat.retryPendingMessages(accountId, conversationId)
            onComplete?.invoke(synced)
        }
    }

    fun sendPrivateChatMessage(conversationId: String, text: String, onComplete: (Boolean) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.sendMessage(accountId, conversationId, text))
        }
    }

    fun sendPrivateChatAttachment(
        conversationId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        onComplete: (Boolean) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            _privateAttachmentUploadProgress.value = 0f
            val sent = try {
                val confirmed = repository.privateChat.sendAttachment(
                    accountId, conversationId, fileName, mimeType, bytes
                ) { progress ->
                    _privateAttachmentUploadProgress.value = progress
                }
                if (confirmed) repository.privateChat.syncMessages(accountId, conversationId)
                confirmed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                _privateAttachmentUploadProgress.value = null
            }
            onComplete(sent)
        }
    }

    fun retryPrivateChatAttachments(conversationId: String, onComplete: (Int) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(0)
            return
        }
        viewModelScope.launch {
            _privateAttachmentUploadProgress.value = 0f
            val retried = try {
                repository.privateChat.retryPendingAttachments(accountId, conversationId) { progress ->
                    _privateAttachmentUploadProgress.value = progress
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            } finally {
                _privateAttachmentUploadProgress.value = null
            }
            onComplete(retried)
        }
    }

    fun deletePrivateChatAttachment(
        conversationId: String,
        attachmentId: String,
        onComplete: (Boolean) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.deleteAttachment(accountId, conversationId, attachmentId))
        }
    }

    fun downloadPrivateChatAttachment(attachmentId: String, onComplete: (ByteArray?) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(null)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.downloadAttachment(accountId, attachmentId))
        }
    }

    fun searchPrivateChatMessages(
        query: String,
        onResult: (List<com.magd.tanweer.data.remote.PrivateChatSearchResult>) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onResult(emptyList())
            return
        }
        viewModelScope.launch {
            onResult(repository.privateChat.searchMessages(accountId, query))
        }
    }

    fun markPrivateConversationUnread(conversationId: String, onComplete: (Boolean) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.markUnread(accountId, conversationId))
        }
    }

    fun markPrivateConversationRead(conversationId: String, onComplete: ((Boolean) -> Unit)? = null) {
        val accountId = currentUser.value?.id ?: return
        viewModelScope.launch {
            onComplete?.invoke(repository.privateChat.markRead(accountId, conversationId))
        }
    }

    fun updatePrivateConversationSettings(
        conversationId: String,
        archived: Boolean? = null,
        notificationsEnabled: Boolean? = null,
        mutedUntil: Long? = null,
        clearMute: Boolean = false,
        onComplete: (Boolean) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.updateSettings(
                accountId, conversationId, archived, notificationsEnabled, mutedUntil, clearMute
            ))
        }
    }

    fun blockPrivateChatUser(targetUserId: String, onComplete: (Boolean) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.blockUser(accountId, targetUserId))
        }
    }

    fun unblockPrivateChatUser(targetUserId: String, onComplete: (Boolean) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.unblockUser(accountId, targetUserId))
        }
    }

    fun reportPrivateChatMessage(
        messageId: String,
        reasonCode: String,
        details: String?,
        onComplete: (Boolean) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            onComplete(repository.privateChat.reportMessage(accountId, messageId, reasonCode, details))
        }
    }

    suspend fun sendChatMessageSuspend(
        text: String,
        targetGroupId: String? = null,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList()
    ): Boolean {
        val user = currentUser.value ?: return false
        val groupId = targetGroupId ?: getActiveGroupId()
        val cleanText = text.trim()
        if (cleanText.isBlank() || groupId.isBlank()) return false
        return try {
            val gradeName = user.gradeId?.let { SchoolHierarchy.getGradeName(it) } ?: AppLocaleManager.str(R.string.repo_school_admin_label, "إدارة المدرسة")
            val secAr = user.sectionId?.let { SchoolHierarchy.getSectionArabicName(it) } ?: ""
            repository.sendChatMessage(
                groupId = groupId,
                senderId = user.id,
                senderName = user.fullName,
                senderGradeSection = "$gradeName — $secAr",
                text = cleanText,
                replyToMessageId = replyToMessageId,
                mentionUserIds = mentionUserIds
            )
        } catch (e: Exception) {
            false
        }
    }

    fun sendChatMessage(
        text: String,
        targetGroupId: String? = null,
        onComplete: ((Boolean) -> Unit)? = null,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList()
    ) {
        viewModelScope.launch {
            val success = sendChatMessageSuspend(text, targetGroupId, replyToMessageId, mentionUserIds)
            onComplete?.invoke(success)
        }
    }

    fun sendGroupChatAttachment(
        groupId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        durationMs: Long? = null,
        onComplete: (Boolean) -> Unit
    ) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            _groupChatAttachmentUploadProgress.value = 0f
            val success = try {
                repository.sendGroupChatAttachment(groupId, accountId, fileName, mimeType, bytes, durationMs) { progress ->
                    _groupChatAttachmentUploadProgress.value = progress
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                _groupChatAttachmentUploadProgress.value = null
            }
            onComplete(success)
        }
    }

    fun retryPendingGroupChatAttachments(groupId: String, onComplete: (Int) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(0)
            return
        }
        viewModelScope.launch {
            _groupChatAttachmentUploadProgress.value = 0f
            val retried = try {
                repository.retryPendingGroupChatAttachments(accountId, groupId) { progress ->
                    _groupChatAttachmentUploadProgress.value = progress
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            } finally {
                _groupChatAttachmentUploadProgress.value = null
            }
            onComplete(retried)
        }
    }

    fun downloadGroupChatAttachment(groupId: String, attachmentId: String, onComplete: (ByteArray?) -> Unit) {
        val accountId = currentUser.value?.id ?: run {
            onComplete(null)
            return
        }
        viewModelScope.launch {
            onComplete(repository.downloadGroupChatAttachment(accountId, groupId, attachmentId))
        }
    }
    fun retryChatMessage(message: ChatMessageItem) {
        viewModelScope.launch {
            repository.retryChatMessage(message)
        }
    }

    fun deleteGroupChatMessage(message: ChatMessageItem, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            onComplete(repository.deleteGroupChatMessage(message.groupId, message.id))
        }
    }

    fun loadGroupChatDraft(groupId: String, userId: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            onResult(repository.loadGroupChatDraft(groupId, userId))
        }
    }

    fun saveGroupChatDraft(groupId: String, userId: String, text: String) {
        viewModelScope.launch {
            repository.saveGroupChatDraft(groupId, userId, text)
        }
    }
    fun editGroupChatMessage(message: ChatMessageItem, text: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            onComplete(repository.editGroupChatMessage(message.groupId, message.id, text))
        }
    }

    fun loadChatSettings(onResult: (com.magd.tanweer.data.remote.ChatSettingsResponse?) -> Unit) {
        viewModelScope.launch {
            onResult(repository.getChatSettings())
        }
    }

    fun updateGlobalChatSettings(
        request: com.magd.tanweer.data.remote.UpdateChatSettingsRequest,
        onComplete: (Boolean) -> Unit
    ) {
        viewModelScope.launch {
            onComplete(repository.updateGlobalChatSettings(request) != null)
        }
    }

    fun loadChatReadReceiptsPreference(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            onResult(repository.getChatSettings()?.readReceiptsEnabled ?: true)
        }
    }

    fun updateChatReadReceiptsPreference(enabled: Boolean, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            onComplete(repository.updateChatReadReceipts(enabled) != null)
        }
    }

    fun observeGroupMessagePins(groupId: String): kotlinx.coroutines.flow.Flow<List<ChatMessageItem>> =
        repository.observeGroupMessagePins(groupId)

    fun refreshGroupMessagePins(groupId: String) {
        if (groupId.isBlank()) return
        viewModelScope.launch {
            repository.refreshGroupMessagePins(groupId)
        }
    }
    fun loadGroupChatPolls(groupId: String, onResult: (List<GroupChatPollItem>) -> Unit) {
        viewModelScope.launch { onResult(repository.getGroupChatPolls(groupId)) }
    }
    fun createGroupChatPoll(groupId: String, request: CreateGroupChatPollRequest, onComplete: (String?) -> Unit) {
        viewModelScope.launch { onComplete(repository.createGroupChatPoll(groupId, request)) }
    }
    fun voteGroupChatPoll(groupId: String, pollId: String, optionIds: List<String>, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch { onComplete(repository.voteGroupChatPoll(groupId, pollId, optionIds)) }
    }
    fun closeGroupChatPoll(groupId: String, pollId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch { onComplete(repository.closeGroupChatPoll(groupId, pollId)) }
    }
    fun loadGroupChatTopics(groupId: String) {
        viewModelScope.launch { repository.syncGroupChatTopics(groupId) }
    }
    fun createGroupChatTopic(groupId: String, title: String, rootMessageId: String, onComplete: (GroupChatTopicItem?) -> Unit) {
        viewModelScope.launch { onComplete(repository.createGroupChatTopic(groupId, title, rootMessageId)) }
    }
    fun loadGroupChatTopicMessages(groupId: String, topicId: String) {
        viewModelScope.launch { repository.syncGroupChatTopicMessages(groupId, topicId) }
    }
    fun sendGroupChatTopicMessage(
        groupId: String,
        topicId: String,
        text: String,
        replyToMessageId: String? = null,
        mentionUserIds: List<String> = emptyList(),
        onComplete: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            onComplete(repository.sendGroupChatTopicMessage(groupId, topicId, text, replyToMessageId, mentionUserIds))
        }
    }
    fun closeGroupChatTopic(groupId: String, topicId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch { onComplete(repository.closeGroupChatTopic(groupId, topicId)) }
    }
    fun setGroupChatMessagePin(message: ChatMessageItem, pinned: Boolean, onComplete: (GroupChatPinActionResult) -> Unit) {
        viewModelScope.launch {
            onComplete(repository.setGroupChatMessagePin(message.groupId, message.id, pinned))
        }
    }
    fun loadGroupMessageEditHistory(message: ChatMessageItem, onResult: (List<GroupMessageEditItem>) -> Unit) {
        viewModelScope.launch {
            onResult(repository.getGroupMessageEdits(message.groupId, message.id))
        }
    }
    fun toggleGroupChatReaction(message: ChatMessageItem, emoji: String, onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val active = message.reactions.firstOrNull { it.emoji == emoji }?.reactedByMe != true
            onComplete(repository.toggleGroupChatReaction(message.groupId, message.id, emoji, active))
        }
    }

    companion object {
        private val PERMANENT_REGISTER_ERROR_CODES = setOf(
            "PHONE_EXISTS",
            "PHONE_ALREADY_REGISTERED",
            "IDEMPOTENCY_KEY_CONFLICT",
            "INVALID_IDEMPOTENCY_KEY",
            "VALIDATION_ERROR"
        )

        fun getTodayDateString(): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            return sdf.format(Date())
        }

        fun isWeekend(calendar: Calendar = Calendar.getInstance()): Boolean {
            val d = calendar.get(Calendar.DAY_OF_WEEK)
            return d == Calendar.FRIDAY || d == Calendar.SATURDAY
        }

        fun getDayOfWeekIndex(calendar: Calendar = Calendar.getInstance()): Int {
            return when (calendar.get(Calendar.DAY_OF_WEEK)) {
                Calendar.SUNDAY -> 0
                Calendar.MONDAY -> 1
                Calendar.TUESDAY -> 2
                Calendar.WEDNESDAY -> 3
                Calendar.THURSDAY -> 4
                Calendar.FRIDAY -> -1
                Calendar.SATURDAY -> -1
                else -> 0
            }
        }

        fun getNextSchoolDayName(calendar: Calendar = Calendar.getInstance()): String {
            return when (calendar.get(Calendar.DAY_OF_WEEK)) {
                Calendar.THURSDAY -> AppLocaleManager.str(R.string.date_next_school_thursday, "الأحد القادم (تخطي عطلة الجمعة والسبت)")
                Calendar.FRIDAY -> AppLocaleManager.str(R.string.date_next_school_friday, "الأحد الدراسي القادم")
                Calendar.SATURDAY -> AppLocaleManager.str(R.string.date_next_school_saturday, "غدًا الأحد")
                Calendar.SUNDAY -> AppLocaleManager.str(R.string.date_next_school_sunday, "غدًا الإثنين")
                Calendar.MONDAY -> AppLocaleManager.str(R.string.date_next_school_monday, "غدًا الثلاثاء")
                Calendar.TUESDAY -> AppLocaleManager.str(R.string.date_next_school_tuesday, "غدًا الأربعاء")
                Calendar.WEDNESDAY -> AppLocaleManager.str(R.string.date_next_school_wednesday, "غدًا الخميس")
                else -> AppLocaleManager.str(R.string.date_next_school_default, "اليوم الدراسي القادم")
            }
        }

        fun getFormattedArabicDate(dateStr: String): String {
            try {
                val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val d = sdf.parse(dateStr) ?: return dateStr
                val cal = Calendar.getInstance().apply { time = d }
                val dayName = when (cal.get(Calendar.DAY_OF_WEEK)) {
                    Calendar.SUNDAY -> AppLocaleManager.str(R.string.date_day_sunday, "الأحد")
                    Calendar.MONDAY -> AppLocaleManager.str(R.string.date_day_monday, "الإثنين")
                    Calendar.TUESDAY -> AppLocaleManager.str(R.string.date_day_tuesday, "الثلاثاء")
                    Calendar.WEDNESDAY -> AppLocaleManager.str(R.string.date_day_wednesday, "الأربعاء")
                    Calendar.THURSDAY -> AppLocaleManager.str(R.string.date_day_thursday, "الخميس")
                    Calendar.FRIDAY -> AppLocaleManager.str(R.string.date_day_friday, "الجمعة")
                    Calendar.SATURDAY -> AppLocaleManager.str(R.string.date_day_saturday, "السبت")
                    else -> ""
                }
                val monthName = when (cal.get(Calendar.MONTH)) {
                    Calendar.JANUARY -> AppLocaleManager.str(R.string.date_month_january, "يناير")
                    Calendar.FEBRUARY -> AppLocaleManager.str(R.string.date_month_february, "فبراير")
                    Calendar.MARCH -> AppLocaleManager.str(R.string.date_month_march, "مارس")
                    Calendar.APRIL -> AppLocaleManager.str(R.string.date_month_april, "أبريل")
                    Calendar.MAY -> AppLocaleManager.str(R.string.date_month_may, "مايو")
                    Calendar.JUNE -> AppLocaleManager.str(R.string.date_month_june, "يونيو")
                    Calendar.JULY -> AppLocaleManager.str(R.string.date_month_july, "يوليو")
                    Calendar.AUGUST -> AppLocaleManager.str(R.string.date_month_august, "أغسطس")
                    Calendar.SEPTEMBER -> AppLocaleManager.str(R.string.date_month_september, "سبتمبر")
                    Calendar.OCTOBER -> AppLocaleManager.str(R.string.date_month_october, "أكتوبر")
                    Calendar.NOVEMBER -> AppLocaleManager.str(R.string.date_month_november, "نوفمبر")
                    Calendar.DECEMBER -> AppLocaleManager.str(R.string.date_month_december, "ديسمبر")
                    else -> ""
                }
                return "$dayName ${cal.get(Calendar.DAY_OF_MONTH)} $monthName ${cal.get(Calendar.YEAR)}"
            } catch (_: Exception) {
                return dateStr
            }
        }
    }
}
