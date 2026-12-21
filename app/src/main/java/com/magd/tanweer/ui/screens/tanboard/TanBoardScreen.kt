package com.magd.tanweer.ui.screens.tanboard

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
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
import com.magd.tanweer.data.tanboard.TanBoardActiveRoomDto
import com.magd.tanweer.data.tanboard.TanBoardAssetInterceptor
import com.magd.tanweer.data.tanboard.TanBoardJsBridge
import com.magd.tanweer.data.tanboard.TanBoardPathPolicy
import com.magd.tanweer.data.tanboard.TanBoardRepository
import com.magd.tanweer.data.tanboard.TanBoardResourceManager
import com.magd.tanweer.data.tanboard.TanBoardResourceWorker
import com.magd.tanweer.data.tanboard.TanBoardSaveCoordinator
import com.magd.tanweer.data.tanboard.TanBoardShareMode
import com.magd.tanweer.data.tanboard.TanBoardSharedEntryDto
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/**
 * Full-bleed interactive TanBoard whiteboard hosted in a hardened HTTPS WebView.
 * - Assets served locally via [TanBoardAssetInterceptor] (private storage -> APK core fallback)
 * - Official live room sharing bridged via `https://spahboard-meeting.ninjascribe.workers.dev`
 *   in a dedicated isolated [TanBoardExternalRoomWebView] with NO JavaScript bridge attached
 * - Local `TanBoardHost` WebView stays strictly locked to `https://appassets.androidplatform.net`
 * - Ack-based persistence via [TanBoardSaveCoordinator] (pre-registered `requestId`, local commit
 *   reported independently from cloud sync errors)
 * - Persistent background downloads exclusively via [TanBoardResourceWorker] (WorkManager)
 * - Periodic structured polling of active shared rooms so students join in 1 tap without typing a room code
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

    val resourceManager = remember(context) { TanBoardResourceManager(context.applicationContext) }
    val assetInterceptor = remember(context, resourceManager) { TanBoardAssetInterceptor(context.applicationContext, resourceManager) }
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

    var activeBoard by remember { mutableStateOf<TanBoardEntity?>(null) }
    var sharedSessions by remember { mutableStateOf<List<TanBoardSharedEntryDto>>(emptyList()) }
    var activeRooms by remember { mutableStateOf<List<TanBoardActiveRoomDto>>(emptyList()) }
    var assignments by remember { mutableStateOf<List<TeacherAssignmentItem>>(emptyList()) }
    var capturedExternalRoomCode by remember { mutableStateOf<String?>(null) }
    var capturedExternalShareUrl by remember { mutableStateOf<String?>(null) }
    var registrationError by remember { mutableStateOf<String?>(null) }
    var activeExternalShareUrl by remember { mutableStateOf<String?>(null) }
    var activeExternalRoomCode by remember { mutableStateOf<String?>(null) }
    var previousOwnerId by remember { mutableStateOf(ownerId) }
    var isPageReady by remember { mutableStateOf(false) }
    var showBoardsSheet by remember { mutableStateOf(false) }
    var showResourceSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isExiting by remember { mutableStateOf(false) }
    var saveAckConfirmed by remember { mutableStateOf(false) }
    val canHost = userRole == Role.TEACHER || userRole == Role.ADMIN

    val defaultBoardTitle = stringResource(R.string.tanboard_new_board_default)
    val isOnline = remember(isPageReady, activeRooms) { resourceManager.isOnline() }
    val isReadOnly = activeBoard?.let { b ->
        b.activeSessionId != null &&
            b.shareMode == "VIEW_ONLY" &&
            b.ownerId != ownerId &&
            userRole != Role.ADMIN
    } ?: false

    // Keep latest active board state synced from coordinator commits
    val committedBoard by saveCoordinator.lastSavedBoard.collectAsStateWithLifecycle()
    LaunchedEffect(committedBoard) {
        committedBoard?.let { saved ->
            if (activeBoard?.id == saved.id || activeBoard?.id?.startsWith("local-") == true) {
                activeBoard = saved
                saveAckConfirmed = true
            }
        }
    }

    // Handle ownerId switch (flush & reset), ensure initial board exists, and enqueue missing required packs
    LaunchedEffect(ownerId) {
        if (ownerId != previousOwnerId) {
            if (saveCoordinator.hasPendingSaves()) {
                saveCoordinator.awaitPendingSaves(timeoutMs = 3_000L)
            }
            activeBoard = null
            sharedSessions = emptyList()
            activeRooms = emptyList()
            assignments = emptyList()
            capturedExternalRoomCode = null
            capturedExternalShareUrl = null
            registrationError = null
            activeExternalShareUrl = null
            activeExternalRoomCode = null
            saveAckConfirmed = false
            previousOwnerId = ownerId
        }
        if (activeBoard == null) {
            val initial = boards.firstOrNull() ?: repository.createLocalBoard(ownerId, defaultBoardTitle)
            activeBoard = initial
            saveAckConfirmed = true
        }
        if (resourceManager.isOnline()) {
            resourceManager.refreshManifest(forceRemote = false)
            TanBoardResourceWorker.enqueueRequiredIfMissing(context.applicationContext, resourceManager)
            repository.refreshFromCloud(selectedGroupId.takeIf { it.isNotBlank() })
                .onSuccess { sharedSessions = it }
            repository.listActiveRooms()
                .onSuccess { activeRooms = it }
        } else {
            TanBoardResourceWorker.enqueueRequiredIfMissing(context.applicationContext, resourceManager)
        }
    }

    // Load teacher assignments for one-tap gateway room registration
    LaunchedEffect(ownerId, canHost) {
        if (canHost && resourceManager.isOnline()) {
            runCatching { NetworkModule.apiService.getMyTeacherAssignments() }
                .onSuccess { res ->
                    if (res.isSuccessful) {
                        assignments = res.body()?.assignments ?: emptyList()
                    }
                }
        } else {
            assignments = emptyList()
        }
    }

    // Structured periodic polling of active shared rooms while screen is open and online
    LaunchedEffect(ownerId) {
        while (isActive) {
            delay(12_000L)
            if (resourceManager.isOnline()) {
                repository.listActiveRooms()
                    .onSuccess { activeRooms = it }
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

    fun requestWebViewSave(requestId: String = "req-${UUID.randomUUID().toString().take(8)}"): String {
        val wv = webViewRef
        if (wv == null || !isPageReady) {
            saveCoordinator.failRequest(requestId, "WEBVIEW_NOT_READY")
            return requestId
        }
        saveCoordinator.registerPendingRequest(requestId)
        val detail = JSONObject().put("requestId", requestId).toString()
        wv.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:request-save',{detail:$detail}));",
            null
        )
        return requestId
    }

    suspend fun saveAndAwait(timeoutMs: Long = 3_500L): TanBoardSaveCoordinator.SaveAck? {
        val wv = webViewRef
        if (wv == null || !isPageReady) {
            return null
        }
        val reqId = "req-${UUID.randomUUID().toString().take(8)}"
        saveCoordinator.registerPendingRequest(reqId)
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
        if (board == null || !board.activeSessionId.isNullOrBlank() || !canHost) {
            showShareSheet = true
            return
        }
        scope.launch {
            if (webViewRef != null && isPageReady) {
                saveAndAwait(timeoutMs = 3_000L)
            }
            val wv = webViewRef
            if (wv != null && isPageReady) {
                wv.evaluateJavascript(
                    "Boolean(window.TanBoardBridge && typeof window.TanBoardBridge.startOfficialShare === 'function' && window.TanBoardBridge.startOfficialShare());",
                    null
                )
            } else {
                showShareSheet = true
            }
        }
    }

    fun exitWithSaveFlush() {
        if (isExiting) return
        isExiting = true
        scope.launch {
            val ack = saveAndAwait(timeoutMs = 3_500L)
            val othersCompleted = saveCoordinator.awaitPendingSaves(timeoutMs = 2_000L)
            val timedOut = !othersCompleted ||
                (ack is TanBoardSaveCoordinator.SaveAck.Failed && ack.errorCode == "SAVE_TIMEOUT")
            if (timedOut) {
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
                    if (activeExternalShareUrl == null) {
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
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler(enabled = activeExternalShareUrl == null) {
        exitWithSaveFlush()
    }

    BackHandler(enabled = activeExternalShareUrl != null) {
        closeExternalRoom()
    }

    val bridge = remember(resourceManager, saveCoordinator, ownerId, userRole) {
        TanBoardJsBridge(
            resourceManager = resourceManager,
            sessionContextProvider = {
                val board = activeBoard
                TanBoardJsBridge.TanBoardHostContext(
                    boardId = board?.id.orEmpty(),
                    role = userRole.name,
                    language = appLanguage,
                    theme = appTheme,
                    fontScale = fontScale,
                    readOnly = isReadOnly,
                    online = resourceManager.isOnline()
                )
            },
            onSaveBoardStateAsync = { requestId, boardId, snapshotJson ->
                val targetId = boardId.ifBlank { activeBoard?.id.orEmpty() }
                saveAckConfirmed = false
                saveCoordinator.enqueueSave(
                    requestId = requestId,
                    boardId = targetId,
                    snapshotJson = snapshotJson,
                    ownerId = ownerId,
                    defaultTitle = defaultBoardTitle,
                    allowCloudSync = !isReadOnly,
                    onComplete = { ack ->
                        when (ack) {
                            is TanBoardSaveCoordinator.SaveAck.Committed -> {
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
                saveCoordinator.failRequest(requestId, reason) { ack ->
                    if (ack is TanBoardSaveCoordinator.SaveAck.Failed) {
                        dispatchSaveAckToWebView(ack.requestId, false, ack.errorCode)
                    }
                }
            },
            onLoadBoardState = { boardId ->
                activeBoard?.takeIf { boardId.isBlank() || it.id == boardId }?.snapshotJson.orEmpty()
            },
            onOpenResourceSettings = { showResourceSheet = true },
            onRequestShareBoard = { triggerOneTapOfficialShare() },
            onShareRoomCreatedCallback = { roomCode, canonicalUrl ->
                scope.launch {
                    capturedExternalRoomCode = roomCode
                    capturedExternalShareUrl = canonicalUrl
                    registrationError = null
                    val board = activeBoard
                    if (canHost && assignments.size == 1 && board != null) {
                        val assignment = assignments.first()
                        repository.registerGatewayRoom(
                            boardId = board.id,
                            groupId = assignment.groupId,
                            subjectId = assignment.subjectId,
                            mode = TanBoardShareMode.fromApi(board.shareMode),
                            externalRoomCode = roomCode,
                            externalShareUrl = canonicalUrl
                        )
                            .onSuccess { session ->
                                activeBoard = repository.getBoard(session.boardId)
                                    ?: activeBoard?.copy(activeSessionId = session.id, shareMode = session.mode)
                                registrationError = null
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_share_started_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                                openExternalRoom(session.externalShareUrl ?: canonicalUrl, roomCode)
                            }
                            .onFailure { err ->
                                // Keep the exact same room code so the teacher can retry registration
                                registrationError = err.message ?: "REGISTER_FAILED"
                                showShareSheet = true
                            }
                    } else {
                        showShareSheet = true
                    }
                }
            },
            onRequestPackDownload = { packId ->
                val prefs = resourceManager.readPrefsInternal()
                TanBoardResourceWorker.enqueueDownload(
                    context = context.applicationContext,
                    packIdFilter = packId,
                    wifiOnly = prefs.wifiOnly,
                    cellularConsentGranted = prefs.cellularConsentGranted
                )
            }
        )
    }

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
                        isSaving -> stringResource(R.string.tanboard_status_saving)
                        lastSaveError == "PAYLOAD_TOO_LARGE" -> stringResource(R.string.tanboard_status_too_large)
                        !lastSaveError.isNullOrBlank() -> stringResource(R.string.tanboard_status_save_failed)
                        activeBoard?.hasConflict == true -> stringResource(R.string.tanboard_status_conflict)
                        isReadOnly -> stringResource(R.string.tanboard_status_view_only)
                        activeBoard?.activeSessionId != null -> stringResource(R.string.tanboard_status_live)
                        !isOnline -> stringResource(R.string.tanboard_status_offline)
                        !cloudSyncError.isNullOrBlank() && saveAckConfirmed ->
                            stringResource(R.string.tanboard_status_saved_local_cloud_pending)
                        saveAckConfirmed -> stringResource(R.string.tanboard_status_saved)
                        else -> stringResource(R.string.tanboard_status_saving)
                    }
                    val statusColor = when {
                        !lastSaveError.isNullOrBlank() || activeBoard?.hasConflict == true -> RubyRed
                        !isOnline || isReadOnly || !cloudSyncError.isNullOrBlank() -> WarmAmber
                        activeBoard?.activeSessionId != null -> EmeraldGreen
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
                modifier = Modifier.testTag("tanboard_save_btn")
            ) {
                Icon(
                    Icons.Default.Save,
                    contentDescription = stringResource(R.string.tanboard_save_cd),
                    tint = CyanAccent
                )
            }
            IconButton(
                onClick = { showBoardsSheet = true },
                modifier = Modifier.testTag("tanboard_boards_btn")
            ) {
                Icon(
                    Icons.Default.FolderOpen,
                    contentDescription = stringResource(R.string.tanboard_boards_cd),
                    tint = if (activeRooms.isNotEmpty()) EmeraldGreen else TextPrimary
                )
            }
            IconButton(
                onClick = { triggerOneTapOfficialShare() },
                modifier = Modifier.testTag("tanboard_share_btn")
            ) {
                Icon(
                    Icons.Default.Share,
                    contentDescription = stringResource(R.string.tanboard_share_cd),
                    tint = if (activeBoard?.activeSessionId != null) EmeraldGreen else TextPrimary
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

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isPageReady = true
                                val currentUrl = url.orEmpty()
                                if (currentUrl.startsWith("https://${TanBoardPathPolicy.LOCAL_HOST}")) {
                                    pushHostConfig(view)
                                    activeBoard?.snapshotJson?.let { snap ->
                                        if (snap.isNotBlank() && snap != "{}") {
                                            val payload = JSONObject().put("snapshotJson", snap).toString()
                                            view?.evaluateJavascript(
                                                "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
                                                null
                                            )
                                        }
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
                    }
                )
            }
        }
    }

    if (showBoardsSheet) {
        TanBoardBoardsSheet(
            boards = boards,
            sharedSessions = sharedSessions,
            activeRooms = activeRooms,
            activeBoardId = activeBoard?.id.orEmpty(),
            onSelectBoard = { board ->
                showBoardsSheet = false
                scope.launch {
                    saveAndAwait(timeoutMs = 3_000L)
                    saveCoordinator.awaitPendingSaves(timeoutMs = 1_500L)
                    activeBoard = board
                    val target = if (!board.isLocalOnly && resourceManager.isOnline()) {
                        repository.fetchBoardSnapshotFromCloud(board.id).getOrDefault(board)
                    } else board
                    activeBoard = target
                    val payload = JSONObject().put("snapshotJson", target.snapshotJson).toString()
                    webViewRef?.evaluateJavascript(
                        "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
                        null
                    )
                }
            },
            onCreateBoard = { title ->
                showBoardsSheet = false
                scope.launch {
                    saveAndAwait(timeoutMs = 3_000L)
                    saveCoordinator.awaitPendingSaves(timeoutMs = 1_500L)
                    activeBoard = repository.createLocalBoard(ownerId, title, selectedGroupId.takeIf { it.isNotBlank() })
                    pushHostConfig(webViewRef)
                }
            },
            onDeleteBoard = { board ->
                scope.launch {
                    repository.deleteBoard(board.id)
                    if (activeBoard?.id == board.id) {
                        activeBoard = boards.firstOrNull { it.id != board.id }
                            ?: repository.createLocalBoard(ownerId, defaultBoardTitle)
                    }
                }
            },
            onJoinSession = { shared ->
                showBoardsSheet = false
                scope.launch {
                    repository.joinShareSession(shared.sessionId).onSuccess { res ->
                        val extUrl = res.session?.externalShareUrl
                        if (!extUrl.isNullOrBlank()) {
                            openExternalRoom(extUrl, res.session?.externalRoomCode)
                        } else {
                            res.board?.let { dto ->
                                val entity = repository.getBoard(dto.id)
                                if (entity != null) {
                                    activeBoard = entity
                                    val payload = JSONObject().put("snapshotJson", entity.snapshotJson).toString()
                                    webViewRef?.evaluateJavascript(
                                        "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
                                        null
                                    )
                                }
                            }
                        }
                    }
                }
            },
            onJoinActiveRoom = { room ->
                showBoardsSheet = false
                scope.launch {
                    repository.joinShareSession(room.sessionId).onSuccess { res ->
                        val extUrl = res.session?.externalShareUrl
                        if (!extUrl.isNullOrBlank()) {
                            openExternalRoom(extUrl, res.session?.externalRoomCode)
                        } else {
                            res.board?.let { dto ->
                                val entity = repository.getBoard(dto.id)
                                if (entity != null) {
                                    activeBoard = entity
                                    val payload = JSONObject().put("snapshotJson", entity.snapshotJson).toString()
                                    webViewRef?.evaluateJavascript(
                                        "document.dispatchEvent(new CustomEvent('tanboard:load-board',{detail:$payload}));",
                                        null
                                    )
                                }
                            }
                        }
                    }
                }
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
            capturedExternalRoomCode = capturedExternalRoomCode,
            capturedExternalShareUrl = capturedExternalShareUrl,
            registrationError = registrationError,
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
                    shareMode = session?.mode
                )
                if (session == null) {
                    capturedExternalRoomCode = null
                    capturedExternalShareUrl = null
                    registrationError = null
                }
            },
            onRegistrationErrorChanged = { registrationError = it },
            onDismiss = { showShareSheet = false }
        )
    }
}
