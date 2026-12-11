package com.magd.tanweer.ui.screens

import android.content.Context
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SignalWifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.magd.tanweer.R
import com.magd.tanweer.data.network.NetworkHealthMonitor
import com.magd.tanweer.data.simulations.SimulationInfo
import com.magd.tanweer.data.simulations.SimulationRepository
import com.magd.tanweer.ui.components.CanvasHexMedallion
import com.magd.tanweer.ui.components.CanvasScienceAtomGraphic
import com.magd.tanweer.ui.components.ColorfulGlassCard
import com.magd.tanweer.ui.components.EmptyStateGlass
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.components.GlassProgressBar
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassBorderSubtle
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.GlassSurfaceLight
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextOnAccent
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber
import com.magd.tanweer.ui.theme.tanweerTextSize
import com.magd.tanweer.util.AppLocaleManager
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun SimulationsScreen() {
    val context = LocalContext.current
    val isArabic = AppLocaleManager.isArabic(AppLocaleManager.getLanguage(context))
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
            isArabic = isArabic,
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
    val savedRatio = if (simulations.isEmpty()) 0f else savedCount.toFloat() / simulations.size.toFloat()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 52.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            ColorfulGlassCard(
                accentColor = CyanAccent,
                secondaryColor = ElectricBlue,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CanvasScienceAtomGraphic(
                            modifier = Modifier.size(64.dp),
                            primaryColor = CyanAccent,
                            accentColors = listOf(ElectricBlue, EmeraldGreen, WarmAmber, RubyRed)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            GlassPill(
                                text = stringResource(R.string.simulations_hero_badge),
                                color = WarmAmber,
                                bgColor = WarmAmber.copy(alpha = 0.16f)
                            )
                            Text(
                                text = stringResource(R.string.simulations_title),
                                color = TextPrimary,
                                fontSize = tanweerTextSize(19f),
                                fontWeight = FontWeight.Black
                            )
                            Text(
                                text = stringResource(R.string.simulations_catalog_count, simulations.size),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(12f)
                            )
                        }
                        IconButton(
                            onClick = { refreshCatalog(showLoading = false) },
                            enabled = !isRefreshing,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MidnightSurface.copy(alpha = 0.7f))
                        ) {
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = CyanAccent)
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.simulations_refresh),
                                    tint = CyanAccent
                                )
                            }
                        }
                    }

                    // Offline Lab Storage Gauge
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.simulations_saved_summary, savedCount, formatBytes(savedBytes)),
                            color = EmeraldGreen,
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold
                        )
                        GlassProgressBar(
                            progress = savedRatio,
                            primaryColor = EmeraldGreen
                        )
                    }

                    // Search Bar
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("simulations_search_input"),
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        placeholder = { Text(stringResource(R.string.simulations_search), color = TextMuted) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CyanAccent) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MidnightSurface,
                            unfocusedContainerColor = GlassSurfaceLight,
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = GlassBorderSubtle,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            cursorColor = CyanAccent
                        )
                    )

                    Text(
                        text = stringResource(R.string.simulations_category_filter_label),
                        color = TextMuted,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.SemiBold
                    )

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(categories, key = { it }) { category ->
                            val chipAccent = categoryAccentColor(category)
                            val selected = selectedCategory == category
                            FilterChip(
                                selected = selected,
                                onClick = { selectedCategory = category },
                                label = {
                                    Text(
                                        text = if (category == "all") {
                                            stringResource(R.string.simulations_all_categories)
                                        } else {
                                            categoryLabel(category)
                                        },
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MidnightSurface,
                                    labelColor = TextSecondary,
                                    selectedContainerColor = chipAccent.copy(alpha = 0.22f),
                                    selectedLabelColor = chipAccent
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = GlassBorderSubtle,
                                    selectedBorderColor = chipAccent
                                )
                            )
                        }
                    }
                }
            }
        }

        if (isLoading) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            }
        } else if (loadError != null && simulations.isEmpty()) {
            item {
                ColorfulGlassCard(
                    accentColor = RubyRed,
                    secondaryColor = WarmAmber,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CanvasHexMedallion(color = RubyRed) {
                                Icon(Icons.Default.SignalWifiOff, contentDescription = null, tint = RubyRed)
                            }
                            Text(stringResource(R.string.simulations_load_failed), color = TextPrimary, fontWeight = FontWeight.Bold)
                        }
                        Text(loadError.orEmpty(), color = TextSecondary, fontSize = tanweerTextSize(12f))
                        Button(
                            onClick = { refreshCatalog(showLoading = true) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = RubyRed, contentColor = Color.White)
                        ) {
                            Text(stringResource(R.string.simulations_retry), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item {
                EmptyStateGlass(
                    title = stringResource(R.string.simulations_title),
                    subtitle = stringResource(R.string.simulations_no_results),
                    icon = "🧪"
                )
            }
        } else {
            items(filtered, key = { it.id }) { simulation ->
                val isSaved = simulation.id in savedIds
                val isDownloading = downloadingId == simulation.id
                SimulationCard(
                    simulation = simulation,
                    isArabic = isArabic,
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

        if (actionError != null) {
            item {
                ColorfulGlassCard(accentColor = RubyRed, modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
                    Text(actionError.orEmpty(), color = RubyRed, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SimulationCard(
    simulation: SimulationInfo,
    isArabic: Boolean,
    repository: SimulationRepository,
    isSaved: Boolean,
    isDownloading: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = categoryAccentColor(simulation.category)
    val primaryTitle = if (isArabic) simulation.titleAr.ifBlank { simulation.titleEn } else simulation.titleEn.ifBlank { simulation.titleAr }
    val secondaryTitle = if (isArabic) simulation.titleEn else simulation.titleAr

    ColorfulGlassCard(
        accentColor = if (isSaved) EmeraldGreen else accent,
        secondaryColor = accent,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("simulation_card_${simulation.id}"),
        contentPadding = 14.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassPill(
                    text = categoryLabel(simulation.category),
                    color = accent,
                    bgColor = accent.copy(alpha = 0.16f)
                )
                GlassPill(
                    text = if (isSaved) stringResource(R.string.simulations_offline_ready_badge) else formatBytes(simulation.htmlSizeBytes),
                    color = if (isSaved) EmeraldGreen else TextSecondary,
                    bgColor = if (isSaved) EmeraldGreen.copy(alpha = 0.16f) else GlassSurface
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = runCatching { repository.assetUrl(simulation.thumbnailUrl) }.getOrNull(),
                    contentDescription = primaryTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 108.dp, height = 76.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MidnightSurface)
                        .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = primaryTitle,
                        color = TextPrimary,
                        fontSize = tanweerTextSize(15f),
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (secondaryTitle.isNotBlank() && secondaryTitle != primaryTitle) {
                        Text(
                            text = secondaryTitle,
                            color = TextSecondary,
                            fontSize = tanweerTextSize(11f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(
                            imageVector = if (isSaved) Icons.Default.CloudDone else Icons.Default.Science,
                            contentDescription = null,
                            tint = if (isSaved) EmeraldGreen else accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (isSaved) {
                                stringResource(R.string.simulations_available_offline)
                            } else {
                                formatBytes(simulation.htmlSizeBytes)
                            },
                            color = if (isSaved) EmeraldGreen else TextMuted,
                            fontSize = tanweerTextSize(11f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpen,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    enabled = !isDownloading,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = TextOnAccent)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.simulations_open), fontWeight = FontWeight.Bold)
                }
                if (isSaved) {
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, RubyRed.copy(alpha = 0.6f))
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.simulations_remove_offline),
                            tint = RubyRed
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = onDownload,
                        enabled = !isDownloading,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f))
                    ) {
                        if (isDownloading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                        } else {
                            Icon(
                                Icons.Default.CloudDownload,
                                contentDescription = stringResource(R.string.simulations_save_offline),
                                tint = CyanAccent
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.simulations_save_offline), color = CyanAccent)
                        }
                    }
                }
            }

            if (isDownloading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CyanAccent)
                Text(stringResource(R.string.simulations_downloading), color = TextSecondary, fontSize = tanweerTextSize(11f))
            }
        }
    }
}

@Composable
private fun SimulationViewer(
    simulation: SimulationInfo,
    isArabic: Boolean,
    html: String?,
    remoteUrl: String?,
    onClose: () -> Unit
) {
    val viewerTitle = if (isArabic) simulation.titleAr.ifBlank { simulation.titleEn } else simulation.titleEn.ifBlank { simulation.titleAr }
    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .border(BorderStroke(0.5.dp, CyanAccent.copy(alpha = 0.25f)))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = CyanAccent)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.simulations_back_to_list), color = CyanAccent, fontWeight = FontWeight.Bold)
            }
            Text(
                text = viewerTitle,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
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
    return NetworkHealthMonitor.getInstance(context).isProbablyOnline()
}

private fun categoryAccentColor(category: String): Color = when (category) {
    "physics" -> ElectricBlue
    "chemistry" -> EmeraldGreen
    "mathematics" -> WarmAmber
    "biology" -> CyanAccent
    "earth-and-space" -> PurpleAccent
    "general-science" -> RubyRed
    else -> CyanAccent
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
