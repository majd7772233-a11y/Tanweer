package com.magd.tanweer.ui.screens.tanboard

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.work.WorkInfo
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.local.TanBoardEntity
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.TeacherAssignmentItem
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.tanboard.BoardLoadResolution
import com.magd.tanweer.data.tanboard.TanBoardActiveRoomDto
import com.magd.tanweer.data.tanboard.TanBoardAssetInterceptor
import com.magd.tanweer.data.tanboard.TanBoardJsBridge
import com.magd.tanweer.data.tanboard.TanBoardLoadGuard
import com.magd.tanweer.data.tanboard.TanBoardPathPolicy
import com.magd.tanweer.data.tanboard.TanBoardPendingRegistration
import com.magd.tanweer.data.tanboard.TanBoardPendingRegistrationStore
import com.magd.tanweer.data.tanboard.TanBoardRepository
import com.magd.tanweer.data.tanboard.TanBoardResourceManager
import com.magd.tanweer.data.tanboard.TanBoardResourceWorker
import com.magd.tanweer.data.tanboard.TanBoardSaveCoordinator
import com.magd.tanweer.data.tanboard.TanBoardShareStage
import com.magd.tanweer.data.tanboard.TanBoardSyncStatus
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/**
 * Full-bleed interactive TanBoard whiteboard hosted in a hardened HTTPS WebView.
 * - Assets served locally via [TanBoardAssetInterceptor] (SHA-256-verified private storage -> APK fallback)
 * - Official live room sharing bridged via `https://spahboard-meeting.ninjascribe.workers.dev`
 *   in a dedicated isolated [TanBoardExternalRoomWebView] with NO JavaScript bridge attached
 * - Local `TanBoardHost` WebView stays strictly locked to `https://appassets.androidplatform.net`
 * - Ack-based persistence via [TanBoardSaveCoordinator] with full UUID `requestId`, `boardId` scoping,
 *   local-vs-cloud sync states, and non-null `SAVE_TIMEOUT`
 * - Durable pending external room registration via [TanBoardPendingRegistrationStore]
 * - Uses `rememberUpdatedState` inside the single [TanBoardJsBridge] so account/role/board switches
 *   never leak stale context
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TanBoardScreen(
    viewModel: TanweerViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val fontScale by viewModel.fontSizeScale.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()

    val ownerId = currentUser?.id.orEmpty()
    val userRole = currentUser?.getRoleEnum() ?: Role.STUDENT
    val canHost = userRole == Role.TEACHER || userRole == Role.ADMIN

    val resourceManager = remember(context) { TanBoardResourceManager(context.applicationContext) }
    val assetInterceptor = remember(context, resourceManager) { TanBoardAssetInterceptor(context.applicationContext, resourceManager) }
    val pendingStore = remember(context) { TanBoardPendingRegistrationStore(context.applicationContext) }
    val repository = remember(context) {
        val db = TanweerDatabase.getInstance(context.applicationContext)
        TanBoardRepository(db.tanBoardDao(), NetworkModule.apiService)
    }
    val saveCoordinator = remember(repository, resourceManager) {
        TanBoardSaveCoordinator(
            repository = repository,
            isOnlineProvider = { resourceManager.isOnline() }
        )
    }

    val boards by remember(repository, ownerId) {
        repository.observeMyBoards(ownerId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val isSaving by saveCoordinator.isSaving.collectAsStateWithLifecycle()
    val lastSaveError by saveCoordinator.lastError.collectAsStateWithLifecycle()
    val cloudSyncError by saveCoordinator.cloudSyncError.collectAsStateWithLifecycle()
    val syncStatus by saveCoordinator.syncStatus.collectAsStateWithLifecycle()

    var activeBoard by remember { mutableStateOf<TanBoardEntity?>(null) }
    val localToRemoteBoardId = remember { mutableStateMapOf<String, String>() }
    var activeRooms by remember { mutableStateOf<List<TanBoardActiveRoomDto>>(emptyList()) }
    var activeRoomsLoading by remember { mutableStateOf(false) }
    var activeRoomsError by remember { mutableStateOf<String?>(null) }
    var assignments by remember { mutableStateOf<List<TeacherAssignmentItem>>(emptyList()) }
    var assignmentsLoading by remember { mutableStateOf(false) }
    var assignmentsError by remember { mutableStateOf<String?>(null) }

    var capturedExternalRoomCode by remember { mutableStateOf<String?>(null) }
    var capturedExternalShareUrl by remember { mutableStateOf<String?>(null) }
    var registrationError by remember { mutableStateOf<String?>(null) }
    var shareStage by remember { mutableStateOf(TanBoardShareStage.IDLE) }
    var shareTimeoutJob by remember { mutableStateOf<Job?>(null) }
    var awaitingShareCallback by remember { mutableStateOf(false) }

    var activeExternalShareUrl by remember { mutableStateOf<String?>(null) }
    var activeExternalRoomCode by remember { mutableStateOf<String?>(null) }
    var previousOwnerId by remember { mutableStateOf(ownerId) }
    var isPageReady by remember { mutableStateOf(false) }
    var pageLoadError by remember { mutableStateOf<String?>(null) }
    val loadGuard = remember(ownerId) { TanBoardLoadGuard() }
    var corruptBoardId by remember { mutableStateOf<String?>(null) }
    var snapshotCorruptError by remember { mutableStateOf<String?>(null) }
    var showConfirmReplaceCorrupt by remember { mutableStateOf(false) }
    var splashAttempt by remember { mutableIntStateOf(0) }
    var minSplashElapsed by remember { mutableStateOf(false) }
    var maxSplashElapsed by remember { mutableStateOf(false) }
    LaunchedEffect(splashAttempt) {
        minSplashElapsed = false
        maxSplashElapsed = false
        delay(550L)
        minSplashElapsed = true
    }
    LaunchedEffect(splashAttempt) {
        delay(8_000L)
        if (!isPageReady) {
            maxSplashElapsed = true
        }
    }
    val showLoadErrorOverlay = pageLoadError != null || (maxSplashElapsed && !isPageReady)
    val showSplashOverlay = !showLoadErrorOverlay && !(isPageReady && minSplashElapsed)
    var showBoardsSheet by remember { mutableStateOf(false) }
    var showResourceSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isExiting by remember { mutableStateOf(false) }
    var saveAckConfirmed by remember { mutableStateOf(false) }

    val defaultBoardTitle = stringResource(R.string.tanboard_new_board_default)
    val isOnline = remember(isPageReady, activeRooms, activeRoomsError) { resourceManager.isOnline() }
    val isReadOnly = activeBoard?.let { b ->
        b.activeSessionId != null &&
            b.ownerId != ownerId &&
            userRole != Role.ADMIN
    } ?: false

    // Keep latest active board state synced strictly by matching board ID (never any arbitrary local-* board).
    val committedBoard by saveCoordinator.lastSavedBoard.collectAsStateWithLifecycle()
    LaunchedEffect(committedBoard) {
        committedBoard?.let { saved ->
            val currentId = activeBoard?.id
            val mappedId = currentId?.let { localToRemoteBoardId[it] }
            if (currentId == saved.id || (mappedId != null && mappedId == saved.id)) {
                activeBoard = saved
                saveAckConfirmed = true
            }
        }
    }

    // Track updated values inside the single long-lived WebView JS bridge so account/role/board switches are never stale.
    val latestOwnerId by rememberUpdatedState(ownerId)
    val latestUserRole by rememberUpdatedState(userRole)
    val latestCanHost by rememberUpdatedState(canHost)
    val latestActiveBoard by rememberUpdatedState(activeBoard)
    val latestIsReadOnly by rememberUpdatedState(isReadOnly)
    val latestAppLanguage by rememberUpdatedState(appLanguage)
    val latestAppTheme by rememberUpdatedState(appTheme)
    val latestFontScale by rememberUpdatedState(fontScale)
    val latestDefaultTitle by rememberUpdatedState(defaultBoardTitle)
    val latestAssignments by rememberUpdatedState(assignments)
    val latestLoadGuard by rememberUpdatedState(loadGuard)

    fun clearWebViewCanvas(wv: WebView?, requestId: String = "reset-${UUID.randomUUID()}") {
        val payload = JSONObject()
            .put("boardId", "")
            .put("snapshotJson", "{}")
            .put("reset", true)
            .put("requestId", requestId)
            .toString()
        wv?.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
            null
        )
    }

    fun dispatchLoadBoard(wv: WebView?, board: TanBoardEntity) {
        val loadReqId = "load-${UUID.randomUUID()}"
        when (val resolution = loadGuard.resolveAndAwaitAck(board.id, board.snapshotJson, loadReqId)) {
            is BoardLoadResolution.Loaded -> {
                corruptBoardId = null
                snapshotCorruptError = null
                showConfirmReplaceCorrupt = false
                saveAckConfirmed = false
                val payload = JSONObject()
                    .put("boardId", resolution.boardId)
                    .put("snapshotJson", resolution.decodedSnapshot)
                    .put("requestId", loadReqId)
                    .toString()
                if (wv == null) {
                    return
                }
                wv.evaluateJavascript(
                    "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
                    null
                )
            }
            is BoardLoadResolution.Corrupt -> {
                corruptBoardId = resolution.boardId
                snapshotCorruptError = resolution.errorCode
                showConfirmReplaceCorrupt = false
                saveAckConfirmed = false
                clearWebViewCanvas(wv)
            }
        }
    }

    fun restorePendingRegistrationFor(targetOwnerId: String, targetBoardId: String?) {
        val pending = targetBoardId?.takeIf { it.isNotBlank() }?.let { pendingStore.get(targetOwnerId, it) }
            ?: pendingStore.findLatestForOwner(targetOwnerId)
        if (pending != null) {
            capturedExternalRoomCode = pending.roomCode
            capturedExternalShareUrl = pending.shareUrl
            registrationError = pending.lastError
            shareStage = if (!pending.lastError.isNullOrBlank()) {
                TanBoardShareStage.ERROR
            } else {
                TanBoardShareStage.ROOM_CAPTURED
            }
        } else {
            capturedExternalRoomCode = null
            capturedExternalShareUrl = null
            registrationError = null
            if (shareStage != TanBoardShareStage.REGISTERED &&
                shareStage != TanBoardShareStage.LOADING_EXTERNAL &&
                shareStage != TanBoardShareStage.EXTERNAL_LOADED
            ) {
                shareStage = TanBoardShareStage.IDLE
            }
        }
    }

    suspend fun refreshActiveRooms() {
        if (!resourceManager.isOnline()) return
        activeRoomsLoading = true
        repository.listActiveRooms()
            .onSuccess { list ->
                activeRooms = list
                activeRoomsError = null
            }
            .onFailure { err ->
                // Retain last successful activeRooms list on poll failure!
                activeRoomsError = err.message?.ifBlank { "NETWORK_ERROR" } ?: "NETWORK_ERROR"
            }
        activeRoomsLoading = false
    }

    suspend fun refreshAssignments() {
        if (!canHost || !resourceManager.isOnline()) {
            assignments = emptyList()
            assignmentsError = null
            assignmentsLoading = false
            return
        }
        assignmentsLoading = true
        assignmentsError = null
        runCatching { NetworkModule.apiService.getMyTeacherAssignments() }
            .onSuccess { res ->
                if (res.isSuccessful) {
                    assignments = res.body()?.assignments ?: emptyList()
                    assignmentsError = null
                } else {
                    assignmentsError = "HTTP ${res.code()}"
                }
            }
            .onFailure { err ->
                assignmentsError = err.message?.ifBlank { "NETWORK_ERROR" } ?: "NETWORK_ERROR"
            }
        assignmentsLoading = false
    }

    // Handle ownerId switch (flush & reset), ensure initial board exists, recover pending room, and enqueue missing required packs
    LaunchedEffect(ownerId) {
        if (ownerId != previousOwnerId) {
            if (saveCoordinator.hasPendingSaves()) {
                saveCoordinator.awaitPendingSaves(timeoutMs = 3_500L)
            }
            saveCoordinator.resetForAccountSwitch()
            localToRemoteBoardId.clear()
            loadGuard.clearActiveLock()
            corruptBoardId = null
            snapshotCorruptError = null
            showConfirmReplaceCorrupt = false
            activeBoard = null
            activeRooms = emptyList()
            activeRoomsError = null
            assignments = emptyList()
            assignmentsError = null
            capturedExternalRoomCode = null
            capturedExternalShareUrl = null
            registrationError = null
            shareStage = TanBoardShareStage.IDLE
            activeExternalShareUrl = null
            activeExternalRoomCode = null
            saveAckConfirmed = false
            shareTimeoutJob?.cancel()
            awaitingShareCallback = false
            previousOwnerId = ownerId
        }
        if (activeBoard == null) {
            val initial = boards.firstOrNull() ?: repository.createLocalBoard(ownerId, defaultBoardTitle)
            activeBoard = initial
            saveAckConfirmed = true
            restorePendingRegistrationFor(ownerId, initial.id)
        }
        if (resourceManager.isOnline()) {
            resourceManager.refreshManifest(forceRemote = false)
            TanBoardResourceWorker.enqueueRequiredIfMissing(context.applicationContext, resourceManager)
            repository.refreshFromCloud(selectedGroupId.takeIf { it.isNotBlank() })
            refreshActiveRooms()
        } else {
            TanBoardResourceWorker.enqueueRequiredIfMissing(context.applicationContext, resourceManager)
        }
    }

    // Load teacher assignments for one-tap gateway room registration
    LaunchedEffect(ownerId, canHost) {
        refreshAssignments()
    }

    // Notify WebView whenever any TanBoard resource pack finishes installing via WorkManager
    LaunchedEffect(context) {
        val succeededIds = mutableSetOf<String>()
        var initialized = false
        TanBoardResourceWorker.observeAllWorkInfos(context).collect { infos ->
            val currentSucceeded = infos.filter { it.state == WorkInfo.State.SUCCEEDED }.map { it.id.toString() }.toSet()
            if (!initialized) {
                succeededIds.addAll(currentSucceeded)
                initialized = true
                return@collect
            }
            val newlySucceeded = currentSucceeded - succeededIds
            if (newlySucceeded.isNotEmpty()) {
                succeededIds.addAll(newlySucceeded)
                resourceManager.refreshVersionsFromPrefs()
                webViewRef?.post {
                    webViewRef?.evaluateJavascript(
                        "document.dispatchEvent(new CustomEvent('tanboard:resources-ready'));",
                        null
                    )
                }
            }
        }
    }

    // Structured periodic polling of active shared rooms while screen is open and online
    LaunchedEffect(ownerId) {
        while (isActive) {
            delay(12_000L)
            if (resourceManager.isOnline()) {
                refreshActiveRooms()
            }
        }
    }

    fun dispatchSaveAckToWebView(requestId: String, ok: Boolean, errorMessage: String = "") {
        val safeReq = JSONObject.quote(requestId)
        val safeErr = JSONObject.quote(errorMessage)
        webViewRef?.post {
            webViewRef?.evaluateJavascript(
                "window.TanBoardBridge && window.TanBoardBridge.onSaveAck($safeReq, $ok, $safeErr);",
                null
            )
        }
    }

    fun pushHostConfig(wv: WebView?) {
        val board = activeBoard ?: return
        val cfg = JSONObject()
            .put("boardId", board.id)
            .put("role", userRole.name)
            .put("language", appLanguage)
            .put("theme", appTheme)
            .put("fontScale", fontScale.toDouble())
            .put("readOnly", isReadOnly)
            .put("online", resourceManager.isOnline())
            .toString()
        wv?.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:apply-config',{detail:$cfg}));",
            null
        )
    }

    LaunchedEffect(appLanguage, appTheme, fontScale, activeBoard?.id, isReadOnly, isPageReady) {
        if (isPageReady) pushHostConfig(webViewRef)
    }

    fun requestWebViewSave(requestId: String = "req-${UUID.randomUUID()}"): String {
        val wv = webViewRef
        val boardId = activeBoard?.id.orEmpty()
        if (corruptBoardId != null || loadGuard.isSaveBlocked(boardId)) {
            val reason = if (loadGuard.isAwaitingLoadAck()) "BOARD_LOAD_PENDING" else "SNAPSHOT_CORRUPT_LOCKED"
            saveCoordinator.failRequest(requestId, reason, boardId)
            return requestId
        }
        if (wv == null || !isPageReady) {
            saveCoordinator.failRequest(requestId, "WEBVIEW_NOT_READY", boardId)
            return requestId
        }
        saveCoordinator.registerPendingRequest(requestId, boardId)
        val detail = JSONObject().put("requestId", requestId).toString()
        wv.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:request-save',{detail:$detail}));",
            null
        )
        return requestId
    }

    suspend fun saveAndAwait(timeoutMs: Long = 3_500L): TanBoardSaveCoordinator.SaveAck {
        val wv = webViewRef
        val boardId = activeBoard?.id.orEmpty()
        if (corruptBoardId != null || loadGuard.isSaveBlocked(boardId)) {
            val reason = if (loadGuard.isAwaitingLoadAck()) "BOARD_LOAD_PENDING" else "SNAPSHOT_CORRUPT_LOCKED"
            return TanBoardSaveCoordinator.SaveAck.Failed("", boardId, reason)
        }
        if (wv == null || !isPageReady) {
            return TanBoardSaveCoordinator.SaveAck.Failed("", boardId, "WEBVIEW_NOT_READY")
        }
        val reqId = "req-${UUID.randomUUID()}"
        saveCoordinator.registerPendingRequest(reqId, boardId)
        val detail = JSONObject().put("requestId", reqId).toString()
        wv.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:request-save',{detail:$detail}));",
            null
        )
        return saveCoordinator.awaitSaveRequest(reqId, timeoutMs)
    }

    fun openExternalRoom(shareUrl: String, roomCode: String?) {
        val safeUri = Uri.parse(shareUrl)
        if (!TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)) {
            Toast.makeText(
                context,
                context.getString(R.string.tanboard_share_blocked_nav_msg),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        webViewRef?.onPause()
        shareStage = TanBoardShareStage.LOADING_EXTERNAL
        activeExternalRoomCode = roomCode ?: TanBoardPathPolicy.extractExternalRoomCode(null, shareUrl)
        activeExternalShareUrl = shareUrl
    }

    fun closeExternalRoom() {
        activeExternalShareUrl = null
        activeExternalRoomCode = null
        webViewRef?.onResume()
    }

    fun triggerOneTapOfficialShare() {
        val board = activeBoard
        if (corruptBoardId != null || loadGuard.isSaveBlocked(board?.id.orEmpty())) {
            Toast.makeText(
                context,
                context.getString(R.string.tanboard_corrupt_save_blocked_toast),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (board == null || !board.activeSessionId.isNullOrBlank() || !canHost) {
            showShareSheet = true
            return
        }
        // If a pending room was already captured/persisted for this owner & board, open sheet to retry/discard instead of creating a duplicate room.
        val existingPending = pendingStore.get(ownerId, board.id)
        if (existingPending != null) {
            capturedExternalRoomCode = existingPending.roomCode
            capturedExternalShareUrl = existingPending.shareUrl
            registrationError = existingPending.lastError
            showShareSheet = true
            return
        }

        scope.launch {
            if (webViewRef != null && isPageReady) {
                val saveAck = saveAndAwait(timeoutMs = 3_000L)
                if (saveAck is TanBoardSaveCoordinator.SaveAck.Failed) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.tanboard_save_required_before_action),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }
            }
            val wv = webViewRef
            if (wv != null && isPageReady) {
                shareStage = TanBoardShareStage.GENERATING_ROOM
                awaitingShareCallback = true
                shareTimeoutJob?.cancel()
                wv.evaluateJavascript(
                    "Boolean(window.TanBoardBridge && typeof window.TanBoardBridge.startOfficialShare === 'function' && window.TanBoardBridge.startOfficialShare());"
                ) { result ->
                    if (result != "true") {
                        awaitingShareCallback = false
                        shareTimeoutJob?.cancel()
                        shareStage = TanBoardShareStage.ERROR
                        registrationError = context.getString(R.string.tanboard_share_js_failed_msg)
                        showShareSheet = true
                        Toast.makeText(
                            context,
                            context.getString(R.string.tanboard_share_js_failed_msg),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        shareTimeoutJob = scope.launch {
                            delay(4_000L)
                            if (awaitingShareCallback) {
                                awaitingShareCallback = false
                                shareStage = TanBoardShareStage.ERROR
                                registrationError = context.getString(R.string.tanboard_share_callback_timeout_msg)
                                showShareSheet = true
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_share_callback_timeout_msg),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            } else {
                showShareSheet = true
            }
        }
    }

    fun exitWithSaveFlush() {
        if (isExiting) return
        if (corruptBoardId != null || loadGuard.isAnyCorruptLocked()) {
            onBack()
            return
        }
        isExiting = true
        scope.launch {
            val ack = saveAndAwait(timeoutMs = 3_500L)
            val othersCompleted = saveCoordinator.awaitPendingSaves(timeoutMs = 2_000L)
            val failed = !othersCompleted || ack is TanBoardSaveCoordinator.SaveAck.Failed
            if (failed) {
                Toast.makeText(context, context.getString(R.string.tanboard_save_timeout_msg), Toast.LENGTH_SHORT).show()
            }
            isExiting = false
            onBack()
        }
    }

    DisposableEffect(lifecycleOwner, webViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (activeExternalShareUrl == null && corruptBoardId == null && !loadGuard.isAnyCorruptLocked()) {
                        requestWebViewSave()
                    }
                    webViewRef?.onPause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (activeExternalShareUrl == null) {
                        webViewRef?.onResume()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            shareTimeoutJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler(enabled = activeExternalShareUrl == null) {
        exitWithSaveFlush()
    }

    BackHandler(enabled = activeExternalShareUrl != null) {
        closeExternalRoom()
    }

    val bridge = remember(resourceManager, saveCoordinator, pendingStore) {
        TanBoardJsBridge(
            resourceManager = resourceManager,
            sessionContextProvider = {
                val board = latestActiveBoard
                TanBoardJsBridge.TanBoardHostContext(
                    boardId = board?.id.orEmpty(),
                    role = latestUserRole.name,
                    language = latestAppLanguage,
                    theme = latestAppTheme,
                    fontScale = latestFontScale,
                    readOnly = latestIsReadOnly,
                    online = resourceManager.isOnline()
                )
            },
            onSaveBoardStateAsync = { requestId, boardId, snapshotJson ->
                val activeId = latestActiveBoard?.id.orEmpty()
                val targetId = boardId.ifBlank { activeId }
                if (!latestLoadGuard.canSaveToBoard(boardId, activeId, localToRemoteBoardId)) {
                    val reason = when {
                        latestLoadGuard.isAwaitingLoadAck() -> "BOARD_LOAD_PENDING"
                        latestLoadGuard.isAnyCorruptLocked() || latestLoadGuard.isSaveBlocked(targetId) -> "SNAPSHOT_CORRUPT_LOCKED"
                        else -> "BOARD_ID_MISMATCH"
                    }
                    saveCoordinator.failRequest(requestId, reason, activeId) { ack ->
                        if (ack is TanBoardSaveCoordinator.SaveAck.Failed) {
                            dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                        }
                    }
                    return@TanBoardJsBridge false
                }
                saveAckConfirmed = false
                saveCoordinator.enqueueSave(
                    requestId = requestId,
                    boardId = targetId,
                    snapshotJson = snapshotJson,
                    ownerId = latestOwnerId,
                    defaultTitle = latestDefaultTitle,
                    allowCloudSync = !latestIsReadOnly,
                    onComplete = { ack ->
                        when (ack) {
                            is TanBoardSaveCoordinator.SaveAck.Committed -> {
                                if (targetId.startsWith("local-") && targetId != ack.board.id) {
                                    localToRemoteBoardId[targetId] = ack.board.id
                                }
                                dispatchSaveAckToWebView(ack.requestId, true)
                            }
                            is TanBoardSaveCoordinator.SaveAck.Failed -> {
                                dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                            }
                        }
                    }
                )
            },
            onSaveSkipped = { requestId, reason ->
                saveCoordinator.failRequest(requestId, reason, latestActiveBoard?.id.orEmpty()) { ack ->
                    if (ack is TanBoardSaveCoordinator.SaveAck.Failed) {
                        dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                    }
                }
            },
            onLoadBoardState = { boardId ->
                val board = latestActiveBoard?.takeIf { boardId.isBlank() || it.id == boardId }
                if (board == null) {
                    ""
                } else {
                    when (val resolution = latestLoadGuard.resolve(board.id, board.snapshotJson)) {
                        is BoardLoadResolution.Loaded -> {
                            webViewRef?.post {
                                corruptBoardId = null
                                snapshotCorruptError = null
                                showConfirmReplaceCorrupt = false
                            }
                            resolution.decodedSnapshot
                        }
                        is BoardLoadResolution.Corrupt -> {
                            webViewRef?.post {
                                corruptBoardId = resolution.boardId
                                snapshotCorruptError = resolution.errorCode
                                showConfirmReplaceCorrupt = false
                                saveAckConfirmed = false
                                clearWebViewCanvas(webViewRef)
                            }
                            ""
                        }
                    }
                }
            },
            onSaveOversizedLocalAsync = { requestId, boardId, snapshotJson ->
                val activeId = latestActiveBoard?.id.orEmpty()
                val targetId = boardId.ifBlank { activeId }
                if (!latestLoadGuard.canSaveToBoard(boardId, activeId, localToRemoteBoardId)) {
                    val reason = when {
                        latestLoadGuard.isAwaitingLoadAck() -> "BOARD_LOAD_PENDING"
                        latestLoadGuard.isAnyCorruptLocked() || latestLoadGuard.isSaveBlocked(targetId) -> "SNAPSHOT_CORRUPT_LOCKED"
                        else -> "BOARD_ID_MISMATCH"
                    }
                    saveCoordinator.failRequest(requestId, reason, activeId) { ack ->
                        if (ack is TanBoardSaveCoordinator.SaveAck.Failed) {
                            dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                        }
                    }
                    return@TanBoardJsBridge false
                }
                saveAckConfirmed = false
                saveCoordinator.enqueueSave(
                    requestId = requestId,
                    boardId = targetId,
                    snapshotJson = snapshotJson,
                    ownerId = latestOwnerId,
                    defaultTitle = latestDefaultTitle,
                    allowCloudSync = false,
                    allowCompressedLocal = true,
                    onComplete = { ack ->
                        when (ack) {
                            is TanBoardSaveCoordinator.SaveAck.Committed -> {
                                if (targetId.startsWith("local-") && targetId != ack.board.id) {
                                    localToRemoteBoardId[targetId] = ack.board.id
                                }
                                dispatchSaveAckToWebView(ack.requestId, true)
                            }
                            is TanBoardSaveCoordinator.SaveAck.Failed -> {
                                dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                            }
                        }
                    }
                )
            },
            onBoardLoadAck = { requestId, boardId, ok, error ->
                val expected = latestLoadGuard.pendingLoadRequestId()
                if (expected == null || expected != requestId) return@TanBoardJsBridge
                val accepted = latestLoadGuard.acknowledgeLoad(requestId, boardId, ok, error)
                webViewRef?.post {
                    if (ok && accepted) {
                        corruptBoardId = null
                        snapshotCorruptError = null
                        showConfirmReplaceCorrupt = false
                    } else if (!ok) {
                        val failedId = boardId.ifBlank { latestActiveBoard?.id.orEmpty() }
                        if (failedId.isNotBlank()) {
                            corruptBoardId = failedId
                            snapshotCorruptError = error.ifBlank { "LOAD_FAILED" }
                            showConfirmReplaceCorrupt = false
                            saveAckConfirmed = false
                            clearWebViewCanvas(webViewRef)
                        }
                    }
                }
            },
            onOpenResourceSettings = { showResourceSheet = true },
            onRequestShareBoard = { triggerOneTapOfficialShare() },
            onShareRoomCreatedCallback = { roomCode, canonicalUrl ->
                scope.launch {
                    awaitingShareCallback = false
                    shareTimeoutJob?.cancel()
                    capturedExternalRoomCode = roomCode
                    capturedExternalShareUrl = canonicalUrl
                    registrationError = null
                    shareStage = TanBoardShareStage.ROOM_CAPTURED

                    val currentOwner = latestOwnerId
                    val board = latestActiveBoard
                    if (board != null) {
                        pendingStore.save(
                            TanBoardPendingRegistration(
                                ownerId = currentOwner,
                                boardId = board.id,
                                roomCode = roomCode,
                                shareUrl = canonicalUrl,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                    }

                    val currentAssignments = latestAssignments
                    if (latestCanHost && currentAssignments.size == 1 && board != null) {
                        val assignment = currentAssignments.first()
                        shareStage = TanBoardShareStage.REGISTERING
                        repository.registerGatewayRoom(
                            boardId = board.id,
                            groupId = assignment.groupId,
                            subjectId = assignment.subjectId,
                            externalRoomCode = roomCode,
                            externalShareUrl = canonicalUrl
                        )
                            .onSuccess { session ->
                                pendingStore.clear(currentOwner, board.id)
                                activeBoard = repository.getBoard(session.boardId)
                                    ?: latestActiveBoard?.copy(activeSessionId = session.id, shareMode = null)
                                registrationError = null
                                shareStage = TanBoardShareStage.REGISTERED
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_share_started_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                                openExternalRoom(session.externalShareUrl ?: canonicalUrl, roomCode)
                            }
                            .onFailure { err ->
                                val errMsg = err.message ?: "REGISTER_FAILED"
                                pendingStore.save(
                                    TanBoardPendingRegistration(
                                        ownerId = currentOwner,
                                        boardId = board.id,
                                        roomCode = roomCode,
                                        shareUrl = canonicalUrl,
                                        createdAt = System.currentTimeMillis(),
                                        lastError = errMsg
                                    )
                                )
                                registrationError = errMsg
                                shareStage = TanBoardShareStage.ERROR
                                showShareSheet = true
                            }
                    } else {
                        showShareSheet = true
                    }
                }
            },
            onRequestPackDownload = { packId ->
                val prefs = resourceManager.readPrefsInternal()
                TanBoardResourceWorker.enqueueDownloadResult(
                    context = context.applicationContext,
                    packIdFilter = packId,
                    wifiOnly = prefs.wifiOnly,
                    cellularConsentGranted = prefs.cellularConsentGranted
                ).getOrElse { "" }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MidnightBackground)
                .imePadding()
        ) {
        // Compact glass top control bar (all interactive targets >= 48.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface.copy(alpha = 0.96f))
                .border(0.5.dp, GlassBorder)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { exitWithSaveFlush() },
                modifier = Modifier.testTag("tanboard_back_btn")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.tanboard_back_cd),
                    tint = TextPrimary
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                Text(
                    text = activeBoard?.title ?: stringResource(R.string.tanboard_title),
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val statusLabel = when {
                        corruptBoardId != null || !snapshotCorruptError.isNullOrBlank() -> stringResource(R.string.tanboard_status_snapshot_corrupt)
                        isSaving -> stringResource(R.string.tanboard_status_saving)
                        lastSaveError == "PAYLOAD_TOO_LARGE" -> stringResource(R.string.tanboard_status_too_large)
                        !lastSaveError.isNullOrBlank() -> stringResource(R.string.tanboard_status_save_failed)
                        syncStatus == TanBoardSyncStatus.CONFLICT || activeBoard?.hasConflict == true ->
                            stringResource(R.string.tanboard_status_conflict)
                        isReadOnly -> stringResource(R.string.tanboard_status_view_only)
                        activeBoard?.activeSessionId != null -> stringResource(R.string.tanboard_room_registered_badge)
                        cloudSyncError == "LOCAL_ONLY_OVERSIZED" && saveAckConfirmed ->
                            stringResource(R.string.tanboard_status_saved_local_oversized)
                        !isOnline -> stringResource(R.string.tanboard_status_offline)
                        syncStatus == TanBoardSyncStatus.CLOUD_SYNCED ->
                            stringResource(R.string.tanboard_status_cloud_synced)
                        syncStatus == TanBoardSyncStatus.CLOUD_PENDING || (!cloudSyncError.isNullOrBlank() && saveAckConfirmed) ->
                            stringResource(R.string.tanboard_status_saved_local_cloud_pending)
                        saveAckConfirmed -> stringResource(R.string.tanboard_status_saved)
                        else -> stringResource(R.string.tanboard_status_saving)
                    }
                    val statusColor = when {
                        corruptBoardId != null || !snapshotCorruptError.isNullOrBlank() || !lastSaveError.isNullOrBlank() || syncStatus == TanBoardSyncStatus.CONFLICT || activeBoard?.hasConflict == true -> RubyRed
                        !isOnline || isReadOnly || syncStatus == TanBoardSyncStatus.CLOUD_PENDING || !cloudSyncError.isNullOrBlank() -> WarmAmber
                        activeBoard?.activeSessionId != null || syncStatus == TanBoardSyncStatus.CLOUD_SYNCED -> EmeraldGreen
                        else -> CyanAccent
                    }
                    GlassPill(
                        text = statusLabel,
                        color = statusColor,
                        bgColor = statusColor.copy(alpha = 0.14f)
                    )
                }
            }

            IconButton(
                onClick = { requestWebViewSave() },
                enabled = corruptBoardId == null,
                modifier = Modifier.testTag("tanboard_save_btn")
            ) {
                Icon(
                    Icons.Default.Save,
                    contentDescription = stringResource(R.string.tanboard_save_cd),
                    tint = if (corruptBoardId != null) TextMuted else CyanAccent
                )
            }
            IconButton(
                onClick = { showBoardsSheet = true },
                modifier = Modifier.testTag("tanboard_boards_btn")
            ) {
                Icon(
                    Icons.Default.FolderOpen,
                    contentDescription = stringResource(R.string.tanboard_boards_cd),
                    tint = if (activeRooms.any { it.hasExternalRoom }) EmeraldGreen else TextPrimary
                )
            }
            IconButton(
                onClick = { triggerOneTapOfficialShare() },
                enabled = corruptBoardId == null,
                modifier = Modifier.testTag("tanboard_share_btn")
            ) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = stringResource(R.string.tanboard_share_cd),
                    tint = when {
                        corruptBoardId != null -> TextMuted
                        activeBoard?.activeSessionId != null -> EmeraldGreen
                        else -> TextPrimary
                    }
                )
            }
            IconButton(
                onClick = { showResourceSheet = true },
                modifier = Modifier.testTag("tanboard_resources_btn")
            ) {
                Icon(
                    Icons.Default.CloudDownload,
                    contentDescription = stringResource(R.string.tanboard_resources_cd),
                    tint = TextPrimary
                )
            }
        }

        // Full-bleed hardened WebView
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize().testTag("tanboard_webview"),
                factory = { ctx ->
                    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            mediaPlaybackRequiresUserGesture = true
                            builtInZoomControls = false
                            displayZoomControls = false
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            cacheMode = WebSettings.LOAD_DEFAULT
                        }
                        addJavascriptInterface(bridge, TanBoardJsBridge.INTERFACE_NAME)
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest
                            ): WebResourceResponse? = assetInterceptor.intercept(request)

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest
                            ): Boolean {
                                val uri: Uri = request.url ?: return true
                                val host = uri.host?.lowercase().orEmpty()
                                val scheme = uri.scheme?.lowercase().orEmpty()
                                if (TanBoardPathPolicy.isBlockedHost(host)) return true
                                if (scheme == "file" || scheme == "content") return true
                                if (scheme == "https" && host == TanBoardPathPolicy.LOCAL_HOST) return false
                                // Never load external sharing origins inside the privileged local bridge WebView;
                                // route them to the isolated TanBoardExternalRoomWebView (no JS interface).
                                if (TanBoardPathPolicy.isAllowedExternalShareNavigation(scheme, host, uri.path)) {
                                    val code = TanBoardPathPolicy.extractExternalRoomCode(null, uri.toString())
                                    val safeUrl = uri.toString()
                                    scope.launch { openExternalRoom(safeUrl, code) }
                                    return true
                                }
                                return true
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                if (request?.isForMainFrame == true) {
                                    isPageReady = false
                                    pageLoadError = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                        ?: "MAIN_FRAME_ERROR"
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                super.onReceivedHttpError(view, request, errorResponse)
                                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                                    isPageReady = false
                                    pageLoadError = "HTTP_${errorResponse?.statusCode}"
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (pageLoadError != null) return
                                isPageReady = true
                                maxSplashElapsed = false
                                val currentUrl = url.orEmpty()
                                if (currentUrl.startsWith("https://${TanBoardPathPolicy.LOCAL_HOST}")) {
                                    pushHostConfig(view)
                                    latestActiveBoard?.let { board ->
                                        dispatchLoadBoard(view, board)
                                    }
                                }
                            }
                        }
                        webViewRef = this
                        loadUrl(TanBoardPathPolicy.LOCAL_ENTRY_URL)
                    }
                },
                onRelease = { wv ->
                    val releaseWebView = {
                        wv.stopLoading()
                        wv.removeJavascriptInterface(TanBoardJsBridge.INTERFACE_NAME)
                        wv.destroy()
                        if (webViewRef === wv) webViewRef = null
                    }
                    if (saveCoordinator.hasPendingSaves()) {
                        scope.launch {
                            saveCoordinator.awaitPendingSaves(timeoutMs = 3_000L)
                            releaseWebView()
                        }
                    } else {
                        releaseWebView()
                    }
                }
            )

            // Dedicated isolated WebView for the official external Spahboard origin (zero JS bridge).
            activeExternalShareUrl?.let { extUrl ->
                TanBoardExternalRoomWebView(
                    shareUrl = extUrl,
                    roomCode = activeExternalRoomCode,
                    onClose = { closeExternalRoom() },
                    onBlockedNavigation = {
                        Toast.makeText(
                            context,
                            context.getString(R.string.tanboard_share_blocked_nav_msg),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onPageStateChanged = { loading, loaded, err ->
                        shareStage = when {
                            !err.isNullOrBlank() -> TanBoardShareStage.ERROR
                            loading -> TanBoardShareStage.LOADING_EXTERNAL
                            loaded -> TanBoardShareStage.EXTERNAL_LOADED
                            else -> shareStage
                        }
                    }
                )
            }
        }
        }

        // Custom Tanweer-branded splash shown immediately when opening TanBoard
        AnimatedVisibility(
            visible = showSplashOverlay,
            exit = fadeOut(animationSpec = tween(durationMillis = 350)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(MidnightBackground, MidnightSurface, MidnightBackground)
                        )
                    )
                    .testTag("tanboard_splash_overlay"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(104.dp)
                            .clip(CircleShape)
                            .background(CyanAccent.copy(alpha = 0.14f))
                            .border(2.dp, CyanAccent.copy(alpha = 0.55f), CircleShape)
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.tanweer_logo_1790347505073),
                            contentDescription = stringResource(R.string.tanboard_splash_title),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    }
                    Text(
                        text = stringResource(R.string.tanboard_splash_title),
                        fontSize = tanweerTextSize(20f),
                        fontWeight = FontWeight.ExtraBold,
                        color = TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(R.string.tanboard_splash_subtitle),
                        fontSize = tanweerTextSize(13f),
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        color = CyanAccent,
                        trackColor = CyanAccent.copy(alpha = 0.18f),
                        modifier = Modifier
                            .width(180.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }
            }

            // Opaque recoverable error overlay when the active board snapshot is corrupt:
            // never leave a previous board's canvas visible or writable behind this state.
            if (corruptBoardId != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MidnightBackground)
                        .testTag("tanboard_corrupt_recovery_overlay"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .padding(horizontal = 24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = RubyRed,
                            modifier = Modifier.size(52.dp)
                        )
                        Text(
                            text = stringResource(R.string.tanboard_snapshot_corrupt_title),
                            fontSize = tanweerTextSize(17f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.tanboard_snapshot_corrupt_subtitle),
                            fontSize = tanweerTextSize(13f),
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                        activeBoard?.title?.takeIf { it.isNotBlank() }?.let { title ->
                            GlassPill(
                                text = title,
                                color = RubyRed,
                                bgColor = RubyRed.copy(alpha = 0.14f)
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = {
                                val targetId = corruptBoardId ?: activeBoard?.id ?: return@Button
                                scope.launch {
                                    val fresh = repository.getBoard(targetId) ?: activeBoard
                                    if (fresh != null) {
                                        activeBoard = fresh
                                        dispatchLoadBoard(webViewRef, fresh)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tanboard_corrupt_retry_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.tanboard_corrupt_retry_btn))
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = { showBoardsSheet = true },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_corrupt_switch_button")
                            ) {
                                Text(stringResource(R.string.tanboard_corrupt_switch_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onBack,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_corrupt_back_button")
                            ) {
                                Text(stringResource(R.string.pdf_back_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        TextButton(
                            onClick = { showConfirmReplaceCorrupt = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = RubyRed),
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("tanboard_corrupt_replace_button")
                        ) {
                            Text(
                                text = stringResource(R.string.tanboard_corrupt_replace_empty_btn),
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Honest error / timeout overlay — never reveal a blank WebView when the page failed to boot
        AnimatedVisibility(
            visible = showLoadErrorOverlay,
            exit = fadeOut(animationSpec = tween(durationMillis = 250)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MidnightBackground)
                    .testTag("tanboard_load_error_overlay"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = WarmAmber,
                        modifier = Modifier.size(52.dp)
                    )
                    Text(
                        text = stringResource(R.string.tanboard_load_error_title),
                        fontSize = tanweerTextSize(18f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(R.string.tanboard_load_error_subtitle),
                        fontSize = tanweerTextSize(13f),
                        color = TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Button(
                            onClick = {
                                pageLoadError = null
                                isPageReady = false
                                maxSplashElapsed = false
                                splashAttempt++
                                webViewRef?.reload()
                            },
                            modifier = Modifier.testTag("tanboard_retry_load_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.common_retry))
                        }
                        OutlinedButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("tanboard_error_back_button")
                        ) {
                            Text(stringResource(R.string.pdf_back_btn))
                        }
                    }
                }
            }
        }
    }

    if (showConfirmReplaceCorrupt && corruptBoardId != null) {
        AlertDialog(
            onDismissRequest = { showConfirmReplaceCorrupt = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = RubyRed
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.tanboard_corrupt_replace_confirm_title),
                    fontSize = tanweerTextSize(16f),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.tanboard_corrupt_replace_confirm_body),
                    fontSize = tanweerTextSize(13f)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetId = corruptBoardId ?: return@Button
                        val title = activeBoard?.title ?: defaultBoardTitle
                        showConfirmReplaceCorrupt = false
                        scope.launch {
                            runCatching {
                                repository.saveLocalSnapshot(
                                    boardId = targetId,
                                    snapshotJson = "{}",
                                    ownerId = ownerId,
                                    defaultTitle = title,
                                    allowOverwriteCorrupt = true
                                )
                            }.onSuccess { replaced ->
                                loadGuard.clearCorruptState(targetId)
                                activeBoard = replaced
                                dispatchLoadBoard(webViewRef, replaced)
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_corrupt_replaced_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure { err ->
                                snapshotCorruptError = err.message ?: "REPLACE_FAILED"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RubyRed),
                    modifier = Modifier.testTag("tanboard_corrupt_replace_confirm_button")
                ) {
                    Text(stringResource(R.string.tanboard_corrupt_replace_confirm_btn))
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showConfirmReplaceCorrupt = false },
                    modifier = Modifier.testTag("tanboard_corrupt_replace_cancel_button")
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showBoardsSheet) {
        TanBoardBoardsSheet(
            boards = boards,
            activeRooms = activeRooms,
            activeRoomsLoading = activeRoomsLoading,
            activeRoomsError = activeRoomsError,
            activeBoardId = activeBoard?.id.orEmpty(),
            onSelectBoard = { board ->
                showBoardsSheet = false
                scope.launch {
                    val currentIsCorrupt = corruptBoardId != null || loadGuard.isAnyCorruptLocked()
                    if (!currentIsCorrupt) {
                        val saveAck = saveAndAwait(timeoutMs = 3_000L)
                        if (saveAck is TanBoardSaveCoordinator.SaveAck.Failed) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tanboard_save_required_before_action),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@launch
                        }
                        saveCoordinator.awaitPendingSaves(timeoutMs = 1_500L)
                    } else {
                        clearWebViewCanvas(webViewRef)
                    }
                    val target = if (!board.isLocalOnly && resourceManager.isOnline()) {
                        repository.fetchBoardSnapshotFromCloud(board.id).getOrDefault(board)
                    } else board
                    activeBoard = target
                    restorePendingRegistrationFor(ownerId, target.id)
                    dispatchLoadBoard(webViewRef, target)
                }
            },
            onCreateBoard = { title ->
                showBoardsSheet = false
                scope.launch {
                    val currentIsCorrupt = corruptBoardId != null || loadGuard.isAnyCorruptLocked()
                    if (!currentIsCorrupt) {
                        val saveAck = saveAndAwait(timeoutMs = 3_000L)
                        if (saveAck is TanBoardSaveCoordinator.SaveAck.Failed) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tanboard_save_required_before_action),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@launch
                        }
                        saveCoordinator.awaitPendingSaves(timeoutMs = 1_500L)
                    }
                    val created = repository.createLocalBoard(ownerId, title, selectedGroupId.takeIf { it.isNotBlank() })
                    activeBoard = created
                    restorePendingRegistrationFor(ownerId, created.id)
                    pushHostConfig(webViewRef)
                    dispatchLoadBoard(webViewRef, created)
                }
            },
            onDeleteBoard = { board ->
                scope.launch {
                    pendingStore.clear(ownerId, board.id)
                    loadGuard.clearCorruptState(board.id)
                    repository.deleteBoard(board.id)
                    if (activeBoard?.id == board.id) {
                        val nextBoard = boards.firstOrNull { it.id != board.id }
                            ?: repository.createLocalBoard(ownerId, defaultBoardTitle)
                        activeBoard = nextBoard
                        restorePendingRegistrationFor(ownerId, nextBoard.id)
                        dispatchLoadBoard(webViewRef, nextBoard)
                    }
                }
            },
            onJoinActiveRoom = { room ->
                showBoardsSheet = false
                scope.launch {
                    repository.joinShareSession(room.sessionId)
                        .onSuccess { res ->
                            val extUrl = res.session?.externalShareUrl
                            if (!extUrl.isNullOrBlank()) {
                                openExternalRoom(extUrl, res.session?.externalRoomCode)
                            } else {
                                // NEVER fall back to opening a local snapshot for an external room missing its URL.
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_join_missing_url_msg),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .onFailure {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tanboard_join_missing_url_msg),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                }
            },
            onRetryActiveRooms = {
                scope.launch { refreshActiveRooms() }
            },
            onDismiss = { showBoardsSheet = false }
        )
    }

    if (showResourceSheet) {
        TanBoardResourceSheet(
            resourceManager = resourceManager,
            userBoardsCount = boards.size,
            onDismiss = { showResourceSheet = false }
        )
    }

    if (showShareSheet) {
        TanBoardShareSheet(
            activeBoard = activeBoard,
            userRole = userRole,
            repository = repository,
            assignments = assignments,
            assignmentsLoading = assignmentsLoading,
            assignmentsError = assignmentsError,
            capturedExternalRoomCode = capturedExternalRoomCode,
            capturedExternalShareUrl = capturedExternalShareUrl,
            registrationError = registrationError,
            shareStage = shareStage,
            onRetryAssignments = { scope.launch { refreshAssignments() } },
            onDiscardPendingRoom = {
                activeBoard?.let { pendingStore.clear(ownerId, it.id) }
                capturedExternalRoomCode = null
                capturedExternalShareUrl = null
                registrationError = null
                shareStage = TanBoardShareStage.IDLE
            },
            onRequestCreateOfficialRoom = {
                showShareSheet = false
                triggerOneTapOfficialShare()
            },
            onOpenExternalShareUrl = { shareUrl, roomCode ->
                showShareSheet = false
                openExternalRoom(shareUrl, roomCode)
            },
            onSessionChanged = { session ->
                activeBoard = activeBoard?.copy(
                    activeSessionId = session?.id,
                    shareMode = null
                )
                if (session == null) {
                    activeBoard?.let { pendingStore.clear(ownerId, it.id) }
                    capturedExternalRoomCode = null
                    capturedExternalShareUrl = null
                    registrationError = null
                    shareStage = TanBoardShareStage.IDLE
                } else {
                    activeBoard?.let { pendingStore.clear(ownerId, it.id) }
                    shareStage = TanBoardShareStage.REGISTERED
                }
            },
            onRegistrationErrorChanged = { err ->
                registrationError = err
                val board = activeBoard
                val code = capturedExternalRoomCode
                val url = capturedExternalShareUrl
                if (board != null && !code.isNullOrBlank() && !url.isNullOrBlank() && !err.isNullOrBlank()) {
                    pendingStore.save(
                        TanBoardPendingRegistration(
                            ownerId = ownerId,
                            boardId = board.id,
                            roomCode = code,
                            shareUrl = url,
                            createdAt = System.currentTimeMillis(),
                            lastError = err
                        )
                    )
                }
            },
            onDismiss = { showShareSheet = false }
        )
    }
}
