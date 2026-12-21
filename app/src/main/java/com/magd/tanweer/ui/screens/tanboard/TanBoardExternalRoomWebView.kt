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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
 * - Subresource requests to blocked legacy/AI/Pixabay hosts are rejected with 403.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TanBoardExternalRoomWebView(
    shareUrl: String,
    roomCode: String?,
    onClose: () -> Unit,
    onBlockedNavigation: () -> Unit = {}
) {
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
                if (!roomCode.isNullOrBlank()) {
                    GlassPill(
                        text = roomCode,
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.14f)
                    )
                }
            }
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
                            val host = request.url?.host?.lowercase().orEmpty()
                            val scheme = request.url?.scheme?.lowercase().orEmpty()
                            if (scheme == "file" || scheme == "content" || TanBoardPathPolicy.isBlockedHost(host)) {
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
                            val scheme = uri.scheme?.lowercase().orEmpty()
                            val host = uri.host?.lowercase().orEmpty()
                            if (TanBoardPathPolicy.isBlockedHost(host)) {
                                onBlockedNavigation()
                                return true
                            }
                            if (TanBoardPathPolicy.isAllowedExternalShareNavigation(scheme, host, uri.path)) {
                                return false
                            }
                            onBlockedNavigation()
                            return true
                        }
                    }
                    val safeUri = Uri.parse(shareUrl)
                    if (TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)) {
                        loadUrl(shareUrl)
                    } else {
                        onBlockedNavigation()
                    }
                }
            },
            update = { wv ->
                val current = wv.url.orEmpty()
                val safeUri = Uri.parse(shareUrl)
                if (current != shareUrl &&
                    TanBoardPathPolicy.isAllowedExternalShareNavigation(safeUri.scheme, safeUri.host, safeUri.path)
                ) {
                    wv.loadUrl(shareUrl)
                }
            },
            onRelease = { wv ->
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
        )
    }
}
