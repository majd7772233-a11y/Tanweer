package com.magd.tanweer.ui.screens

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SignalWifiOff
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.magd.tanweer.R
import com.magd.tanweer.data.simulations.SimulationInfo
import com.magd.tanweer.data.simulations.SimulationRepository
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun SimulationsScreen() {
    val context = LocalContext.current
    val repository = remember(context) { SimulationRepository(context) }
    val scope = rememberCoroutineScope()
    var simulations by remember { mutableStateOf<List<SimulationInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("all") }
    var savedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var openedSimulation by remember { mutableStateOf<SimulationInfo?>(null) }
    var openedHtml by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }

    fun refreshCatalog(showLoading: Boolean) {
        scope.launch {
            if (showLoading) isLoading = true else isRefreshing = true
            loadError = null
            try {
                simulations = repository.loadCatalog()
                savedIds = simulations.filter(repository::isDownloaded).map { it.id }.toSet()
            } catch (error: Exception) {
                loadError = error.message ?: context.getString(R.string.simulations_load_failed)
            } finally {
                isLoading = false
                isRefreshing = false
            }
        }
    }

    LaunchedEffect(Unit) { refreshCatalog(showLoading = true) }

    BackHandler(enabled = openedSimulation != null) {
        openedSimulation = null
        openedHtml = null
    }

    if (openedSimulation != null) {
        SimulationViewer(
            simulation = openedSimulation!!,
            html = openedHtml,
            remoteUrl = runCatching { repository.assetUrl(openedSimulation!!.htmlUrl) }.getOrNull(),
            onClose = {
                openedSimulation = null
                openedHtml = null
            }
        )
        return
    }

    val categories = remember(simulations) {
        listOf("all") + simulations.map { it.category }.distinct().sorted()
    }
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val filtered = simulations.filter { simulation ->
        val categoryMatches = selectedCategory == "all" || simulation.category == selectedCategory
        val searchMatches = normalizedQuery.isBlank() ||
            simulation.titleAr.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            simulation.titleEn.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            simulation.category.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            simulation.id.lowercase(Locale.ROOT).contains(normalizedQuery)
        categoryMatches && searchMatches
    }
    val savedCount = savedIds.size
    val savedBytes = simulations.filter { it.id in savedIds }.sumOf { it.htmlSizeBytes }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MidnightBackground).padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 44.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = CyanAccent.copy(alpha = 0.45f)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SimCard, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(30.dp))
                        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(stringResource(R.string.simulations_title), color = TextPrimary, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.simulations_catalog_count, simulations.size), color = TextSecondary)
                        }
                        IconButton(onClick = { refreshCatalog(showLoading = false) }, enabled = !isRefreshing) {
                            if (isRefreshing) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.simulations_refresh), tint = CyanAccent)
                        }
                    }
                    Text(
                        text = stringResource(R.string.simulations_saved_summary, savedCount, formatBytes(savedBytes)),
                        color = PurpleAccent,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.simulations_search), color = TextMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent) }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { category ->
                            FilterChip(
                                selected = selectedCategory == category,
                                onClick = { selectedCategory = category },
                                label = {
                                    Text(if (category == "all") stringResource(R.string.simulations_all_categories) else categoryLabel(category))
                                }
                            )
                        }
                    }
                }
            }
        }

        if (isLoading) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            }
        } else if (loadError != null && simulations.isEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = PurpleAccent) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.SignalWifiOff, contentDescription = null, tint = PurpleAccent)
                        Text(stringResource(R.string.simulations_load_failed), color = TextPrimary, fontWeight = FontWeight.Bold)
                        Text(loadError.orEmpty(), color = TextSecondary)
                        Button(onClick = { refreshCatalog(showLoading = true) }) {
                            Text(stringResource(R.string.simulations_retry))
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item { Text(stringResource(R.string.simulations_no_results), color = TextSecondary, modifier = Modifier.padding(24.dp)) }
        } else {
            items(filtered, key = { it.id }) { simulation ->
                val isSaved = simulation.id in savedIds
                val isDownloading = downloadingId == simulation.id
                SimulationCard(
                    simulation = simulation,
                    repository = repository,
                    isSaved = isSaved,
                    isDownloading = isDownloading,
                    onOpen = {
                        scope.launch {
                            actionError = null
                            val localHtml = repository.readDownloadedHtml(simulation)
                            if (localHtml != null) {
                                openedHtml = localHtml
                                openedSimulation = simulation
                            } else if (hasInternet(context)) {
                                openedHtml = null
                                openedSimulation = simulation
                            } else {
                                actionError = context.getString(R.string.simulations_offline_not_saved)
                            }
                        }
                    },
                    onDownload = {
                        if (downloadingId == null) {
                            scope.launch {
                                downloadingId = simulation.id
                                actionError = null
                                try {
                                    repository.download(simulation)
                                    savedIds = savedIds + simulation.id
                                } catch (error: Exception) {
                                    actionError = error.message ?: context.getString(R.string.simulations_download_failed)
                                } finally {
                                    downloadingId = null
                                }
                            }
                        }
                    },
                    onDelete = {
                        if (repository.deleteDownloaded(simulation)) savedIds = savedIds - simulation.id
                    }
                )
            }
        }

        if (actionError != null) item { Text(actionError.orEmpty(), color = PurpleAccent, modifier = Modifier.padding(8.dp)) }
    }
}

@Composable
private fun SimulationCard(
    simulation: SimulationInfo,
    repository: SimulationRepository,
    isSaved: Boolean,
    isDownloading: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = if (isSaved) CyanAccent.copy(alpha = 0.7f) else ElectricBlue.copy(alpha = 0.25f)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = runCatching { repository.assetUrl(simulation.thumbnailUrl) }.getOrNull(),
                    contentDescription = simulation.titleAr,
                    modifier = Modifier.size(width = 104.dp, height = 72.dp).clip(RoundedCornerShape(12.dp))
                )
                Column(modifier = Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(simulation.titleAr, color = TextPrimary, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(simulation.titleEn, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = categoryLabel(simulation.category) + "  •  " + formatBytes(simulation.htmlSizeBytes),
                        color = TextMuted
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onOpen, modifier = Modifier.weight(1f), enabled = !isDownloading) {
                    Text(stringResource(R.string.simulations_open))
                }
                if (isSaved) {
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.simulations_remove_offline), tint = PurpleAccent)
                    }
                } else {
                    TextButton(onClick = onDownload, enabled = !isDownloading) {
                        if (isDownloading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.CloudDownload, contentDescription = stringResource(R.string.simulations_save_offline), tint = CyanAccent)
                        if (!isDownloading) Text(stringResource(R.string.simulations_save_offline))
                    }
                }
            }
            if (isDownloading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CyanAccent)
                Text(stringResource(R.string.simulations_downloading), color = TextSecondary)
            }
            if (isSaved) Text(stringResource(R.string.simulations_available_offline), color = CyanAccent)
        }
    }
}

@Composable
private fun SimulationViewer(
    simulation: SimulationInfo,
    html: String?,
    remoteUrl: String?,
    onClose: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            modifier = Modifier.fillMaxWidth().background(MidnightSurface).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose) { Text(stringResource(R.string.simulations_back_to_list), color = CyanAccent) }
            Text(
                text = simulation.titleAr,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        if (html == null && remoteUrl == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.simulations_open_failed), color = TextPrimary)
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.allowFileAccessFromFileURLs = false
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val target = request?.url ?: return true
                                val allowedHost = remoteUrl?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
                                return target.scheme != "https" ||
                                    (target.host != allowedHost && target.host != "appassets.androidplatform.net")
                            }
                        }
                        tag = simulation.id
                        if (html != null) {
                            loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null)
                        } else {
                            loadUrl(remoteUrl!!)
                        }
                    }
                },
                update = { view ->
                    if (view.tag != simulation.id) {
                        view.tag = simulation.id
                        if (html != null) {
                            view.loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null)
                        } else {
                            view.loadUrl(remoteUrl!!)
                        }
                    }
                }
            )
        }
    }
}

private fun hasInternet(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

@Composable
private fun categoryLabel(category: String): String = when (category) {
    "physics" -> stringResource(R.string.simulations_category_physics)
    "mathematics" -> stringResource(R.string.simulations_category_mathematics)
    "chemistry" -> stringResource(R.string.simulations_category_chemistry)
    "biology" -> stringResource(R.string.simulations_category_biology)
    "earth-and-space" -> stringResource(R.string.simulations_category_earth)
    "general-science" -> stringResource(R.string.simulations_category_general)
    else -> category
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
