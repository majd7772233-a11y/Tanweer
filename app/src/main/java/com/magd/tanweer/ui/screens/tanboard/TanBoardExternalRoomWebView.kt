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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.tanboard.TanBoardPathPolicy
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import java.io.ByteArrayInputStream

/**
 * Isolated secondary WebView strictly dedicated to hosting the official external
 * sharing origin (`https://spahboard-meeting.ninjascribe.workers.dev/share(.html)`).
 *
 * SECURITY BOUNDARY:
 * - NO `addJavascriptInterface` is EVER attached to this WebView.
 * - `allowFileAccess` and `allowContentAccess` are strictly disabled.
 * - Top-level navigations are restricted via [TanBoardPathPolicy.isAllowedExternalShareNavigation].
 * - Subresource requests enforce a strict default-deny HTTPS allowlist via
 *   [TanBoardPathPolicy.isAllowedExternalRoomResource] (allowing ONLY
 *   `spahboard-meeting.ninjascribe.workers.dev` and `sapah-board-95e6d-default-rtdb.firebaseio.com`).
 *   All unlisted hosts and non-HTTPS schemes are rejected with 403.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TanBoardExternalRoomWebView(
    shareUrl: String,
    roomCode: String?,
    onClose: () -> Unit,
    onBlockedNavigation: () -> Unit = {},
    onPageStateChanged: (loading: Boolean, loaded: Boolean, error: String?) -> Unit = { _, _, _ -> }
) {
    var isLoading by remember(shareUrl) { mutableStateOf(true) }
    var isLoaded by remember(shareUrl) { mutableStateOf(false) }
    var pageError by remember(shareUrl) { mutableStateOf<String?>(null) }
    var externalWebView by remember { mutableStateOf<WebView?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface.copy(alpha = 0.96f))
                .border(0.5.dp, EmeraldGreen.copy(alpha = 0.45f))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("tanboard_external_back_btn")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.tanboard_share_return_local_btn),
                    tint = TextPrimary
                )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = stringResource(R.string.tanboard_share_external_active_title),
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold,
                    color = EmeraldGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!roomCode.isNullOrBlank()) {
                        GlassPill(
                            text = roomCode,
                            color = CyanAccent,
                            bgColor = CyanAccent.copy(alpha = 0.14f)
                        )
                    }
                    val stageText = when {
                        !pageError.isNullOrBlank() -> stringResource(R.string.tanboard_ext_status_error)
                        isLoading -> stringResource(R.string.tanboard_ext_status_loading)
                        isLoaded -> stringResource(R.string.tanboard_ext_status_loaded)
                        else -> stringResource(R.string.tanboard_ext_status_loading)
                    }
                    val stageColor = when {
                        !pageError.isNullOrBlank() -> RubyRed
                        isLoaded -> EmeraldGreen
                        else -> WarmAmber
                    }
                    GlassPill(
                        text = stageText,
                        color = stageColor,
                        bgColor = stageColor.copy(alpha = 0.14f)
                    )
                }
            }
            IconButton(
                onClick = {
                    val safeUri = Uri.parse(shareUrl)
                    if (TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)) {
                        pageError = null
                        isLoading = true
                        isLoaded = false
                        externalWebView?.loadUrl(shareUrl)
                    } else {
                        onBlockedNavigation()
                    }
                },
                modifier = Modifier.testTag("tanboard_external_reload_btn")
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.tanboard_retry_btn),
                    tint = TextPrimary
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = CyanAccent,
                trackColor = GlassBorder
            )
        }
        if (!pageError.isNullOrBlank()) {
            Text(
                text = pageError.orEmpty(),
                color = RubyRed,
                fontSize = tanweerTextSize(11f),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RubyRed.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("tanboard_external_webview"),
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
                        databaseEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        mediaPlaybackRequiresUserGesture = true
                        loadWithOverviewMode = true
                        useWideViewPort = true
                        cacheMode = WebSettings.LOAD_DEFAULT
                    }
                    // Intentionally NO addJavascriptInterface() on the external origin WebView!
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest
                        ): WebResourceResponse? {
                            val uri = request.url
                            if (!TanBoardPathPolicy.isAllowedExternalRoomResource(uri?.scheme, uri?.host)) {
                                return WebResourceResponse(
                                    "text/plain",
                                    "UTF-8",
                                    403,
                                    "Forbidden",
                                    mapOf("Cache-Control" to "no-store"),
                                    ByteArrayInputStream(ByteArray(0))
                                )
                            }
                            return null
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest
                        ): Boolean {
                            val uri: Uri = request.url ?: return true
                            if (TanBoardPathPolicy.isAllowedExternalShareNavigation(uri.scheme, uri.host, uri.path)) {
                                return false
                            }
                            onBlockedNavigation()
                            return true
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            isLoading = true
                            isLoaded = false
                            pageError = null
                            onPageStateChanged(true, false, null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            isLoading = false
                            isLoaded = pageError == null
                            onPageStateChanged(false, isLoaded, pageError)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            super.onReceivedError(view, request, error)
                            if (request?.isForMainFrame == true) {
                                val msg = error?.description?.toString()?.ifBlank { "LOAD_ERROR" } ?: "LOAD_ERROR"
                                isLoading = false
                                isLoaded = false
                                pageError = msg
                                onPageStateChanged(false, false, msg)
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            super.onReceivedHttpError(view, request, errorResponse)
                            if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 400) {
                                val msg = "HTTP ${errorResponse?.statusCode}"
                                isLoading = false
                                isLoaded = false
                                pageError = msg
                                onPageStateChanged(false, false, msg)
                            }
                        }
                    }
                    externalWebView = this
                    val safeUri = Uri.parse(shareUrl)
                    if (TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)) {
                        loadUrl(shareUrl)
                    } else {
                        isLoading = false
                        isLoaded = false
                        pageError = "BLOCKED_URL"
                        onBlockedNavigation()
                    }
                }
            },
            update = { wv ->
                externalWebView = wv
                val current = wv.url.orEmpty()
                val safeUri = Uri.parse(shareUrl)
                if (current != shareUrl &&
                    TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)
                ) {
                    wv.loadUrl(shareUrl)
                }
            },
            onRelease = { wv ->
                if (externalWebView === wv) externalWebView = null
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
        )
    }
}
