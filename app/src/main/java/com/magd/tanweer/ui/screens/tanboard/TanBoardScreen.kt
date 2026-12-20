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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.tanboard.TanBoardAssetInterceptor
import com.magd.tanweer.data.tanboard.TanBoardJsBridge
import com.magd.tanweer.data.tanboard.TanBoardPathPolicy
import com.magd.tanweer.data.tanboard.TanBoardRepository
import com.magd.tanweer.data.tanboard.TanBoardResourceManager
import com.magd.tanweer.data.tanboard.TanBoardSharedEntryDto
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Full-bleed interactive TanBoard whiteboard hosted in a hardened local HTTPS WebView.
 * - Zero `file://` usage; assets served via [TanBoardAssetInterceptor] (private storage -> APK core fallback)
 * - Restricted JS bridge `window.TanBoardHost` (never exposes tokens/secrets)
 * - Offline-first Room auto-save on pause/back/manual save + cloud sync when online
 * - Syncs AR/EN locale (keeping canvas geometry LTR), DARK/AMOLED/LIGHT theme, and font scale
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

    val boards by remember(repository, ownerId) {
        repository.observeMyBoards(ownerId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var activeBoard by remember { mutableStateOf<TanBoardEntity?>(null) }
    var sharedSessions by remember { mutableStateOf<List<TanBoardSharedEntryDto>>(emptyList()) }
    var isSaving by remember { mutableStateOf(false) }
    var isPageReady by remember { mutableStateOf(false) }
    var showBoardsSheet by remember { mutableStateOf(false) }
    var showResourceSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val defaultBoardTitle = stringResource(R.string.tanboard_new_board_default)
    val isOnline = remember(isPageReady) { resourceManager.isOnline() }
    val isReadOnly = activeBoard?.let { b ->
        b.activeSessionId != null &&
            b.shareMode == "VIEW_ONLY" &&
            b.ownerId != ownerId &&
            userRole != Role.ADMIN
    } ?: false

    // Ensure at least one local board exists on entry and refresh cloud list silently
    LaunchedEffect(ownerId) {
        if (activeBoard == null) {
            val initial = boards.firstOrNull() ?: repository.createLocalBoard(ownerId, defaultBoardTitle)
            activeBoard = initial
        }
        if (resourceManager.isOnline()) {
            repository.refreshFromCloud(selectedGroupId.takeIf { it.isNotBlank() })
                .onSuccess { sharedSessions = it }
        }
    }

    // Keep live host config synchronized into WebView without reloading the canvas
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

    fun requestWebViewSave() {
        webViewRef?.evaluateJavascript(
            "document.dispatchEvent(new CustomEvent('tanboard:request-save'));",
            null
        )
    }

    // Save automatically on lifecycle pause / stop
    DisposableEffect(lifecycleOwner, webViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    requestWebViewSave()
                    webViewRef?.onPause()
                }
                Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler {
        requestWebViewSave()
        onBack()
    }

    val bridge = remember(resourceManager, repository, ownerId, userRole) {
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
            onSaveBoardState = { boardId, snapshotJson ->
                val targetId = boardId.ifBlank { activeBoard?.id.orEmpty() }
                var savedOk = false
                scope.launch {
                    isSaving = true
                    val saved = repository.saveLocalSnapshot(targetId, snapshotJson, ownerId, defaultBoardTitle)
                    activeBoard = saved
                    if (resourceManager.isOnline() && !isReadOnly) {
                        repository.syncBoardToCloud(saved.id).onSuccess { activeBoard = it }
                    }
                    isSaving = false
                }
                savedOk = true
                savedOk
            },
            onLoadBoardState = { boardId ->
                activeBoard?.takeIf { boardId.isBlank() || it.id == boardId }?.snapshotJson.orEmpty()
            },
            onOpenResourceSettings = { showResourceSheet = true },
            onRequestShareBoard = { showShareSheet = true }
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
                onClick = {
                    requestWebViewSave()
                    onBack()
                },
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
                        activeBoard?.hasConflict == true -> stringResource(R.string.tanboard_status_conflict)
                        isReadOnly -> stringResource(R.string.tanboard_status_view_only)
                        activeBoard?.activeSessionId != null -> stringResource(R.string.tanboard_status_live)
                        !isOnline -> stringResource(R.string.tanboard_status_offline)
                        else -> stringResource(R.string.tanboard_status_saved)
                    }
                    val statusColor = when {
                        activeBoard?.hasConflict == true -> RubyRed
                        !isOnline || isReadOnly -> WarmAmber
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
                    tint = TextPrimary
                )
            }
            IconButton(
                onClick = { showShareSheet = true },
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
                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                return true
                            }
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
                                // Keep navigation inside the local board origin
                                return !(scheme == "https" && host == TanBoardPathPolicy.LOCAL_HOST)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isPageReady = true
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
                        webViewRef = this
                        loadUrl(TanBoardPathPolicy.LOCAL_ENTRY_URL)
                    }
                },
                onRelease = { wv ->
                    wv.stopLoading()
                    wv.removeJavascriptInterface(TanBoardJsBridge.INTERFACE_NAME)
                    wv.destroy()
                    if (webViewRef === wv) webViewRef = null
                }
            )
        }
    }

    if (showBoardsSheet) {
        TanBoardBoardsSheet(
            boards = boards,
            sharedSessions = sharedSessions,
            activeBoardId = activeBoard?.id.orEmpty(),
            onSelectBoard = { board ->
                showBoardsSheet = false
                requestWebViewSave()
                activeBoard = board
                scope.launch {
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
                requestWebViewSave()
                scope.launch {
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
            onSessionChanged = { session ->
                activeBoard = activeBoard?.copy(
                    activeSessionId = session?.id,
                    shareMode = session?.mode
                )
            },
            onDismiss = { showShareSheet = false }
        )
    }
}
