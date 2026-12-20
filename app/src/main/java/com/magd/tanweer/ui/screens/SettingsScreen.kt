package com.magd.tanweer.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.BuildConfig
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ComprehensiveSyncReport
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.AppLocaleManager
import com.magd.tanweer.util.TanweerHapticManager
import com.magd.tanweer.util.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

enum class FontSizeOption(@androidx.annotation.StringRes val labelRes: Int, val sizeSp: Int, val scale: Float, val badge: String) {
    DEFAULT_12(R.string.settings_font_default, 12, 1.0f, "12sp ✨"),
    MEDIUM_14(R.string.settings_font_medium, 14, 14f / 12f, "14sp"),
    LARGE_16(R.string.settings_font_large, 16, 16f / 12f, "16sp")
}

@Composable
fun SettingsScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val selectedFontScale by viewModel.fontSizeScale.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
    val autoSyncEnabled by viewModel.autoSyncEnabled.collectAsStateWithLifecycle()
    val imageQuality by viewModel.imageQualitySetting.collectAsStateWithLifecycle()
    val notifyHomework by viewModel.notifyHomework.collectAsStateWithLifecycle()
    val notifySchedule by viewModel.notifySchedule.collectAsStateWithLifecycle()
    val notifyExams by viewModel.notifyExams.collectAsStateWithLifecycle()
    val hapticsEnabled by viewModel.hapticsEnabled.collectAsStateWithLifecycle()
    val networkEnvironment by viewModel.networkEnvironment.collectAsStateWithLifecycle()
    val pendingOnlyCount by viewModel.repository.getPendingOnlyOutboxCount().collectAsStateWithLifecycle(initialValue = 0)
    val syncingCount by viewModel.repository.getSyncingOutboxCount().collectAsStateWithLifecycle(initialValue = 0)
    val failedCount by viewModel.repository.getFailedOutboxCount().collectAsStateWithLifecycle(initialValue = 0)
    val isDrainingQueue by viewModel.repository.mutationQueue.isDraining.collectAsStateWithLifecycle()

    var cacheSizeBytes by remember { mutableLongStateOf(0L) }
    var isClearingCache by remember { mutableStateOf(false) }
    var serverPingStatus by remember { mutableStateOf<String?>(null) }
    var isPingingServer by remember { mutableStateOf(false) }
    var pendingNotifToggleAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var syncReportDialog by remember { mutableStateOf<ComprehensiveSyncReport?>(null) }
    var isSyncingComprehensive by remember { mutableStateOf(false) }
    var showTanBoardResourcesSheet by remember { mutableStateOf(false) }
    var tanBoardBoardsCount by remember { mutableIntStateOf(0) }
    val tanBoardResourceManager = remember(context) {
        com.magd.tanweer.data.tanboard.TanBoardResourceManager(context.applicationContext)
    }
    LaunchedEffect(showTanBoardResourcesSheet) {
        tanBoardBoardsCount = withContext(Dispatchers.IO) {
            runCatching {
                com.magd.tanweer.data.local.TanweerDatabase.getInstance(context.applicationContext)
                    .tanBoardDao().countBoards()
            }.getOrDefault(0)
        }
    }

    var registeredDevices by remember {
        mutableStateOf<List<com.magd.tanweer.data.remote.RegisteredDevice>>(emptyList())
    }
    var activeDevicesCount by remember { mutableIntStateOf(0) }
    var maxActiveDevices by remember { mutableIntStateOf(3) }
    var isLoadingDevices by remember { mutableStateOf(false) }
    var deviceLoadError by remember { mutableStateOf<String?>(null) }
    var deviceToRemove by remember {
        mutableStateOf<com.magd.tanweer.data.remote.RegisteredDevice?>(null)
    }
    var isRemovingDevice by remember { mutableStateOf(false) }

    suspend fun reloadRegisteredDevices() {
        isLoadingDevices = true
        deviceLoadError = null
        val result = viewModel.repository.getRegisteredDevices()
        result.onSuccess { response ->
            registeredDevices = response.devices
            activeDevicesCount = response.activeDevicesCount
            maxActiveDevices = response.maxActiveDevices
        }.onFailure { error ->
            deviceLoadError = error.message ?: context.getString(R.string.settings_devices_load_failed)
        }
        isLoadingDevices = false
    }

    LaunchedEffect(Unit) {
        reloadRegisteredDevices()
    }

    fun openAppNotificationSettings() {
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", context.packageName, null)
            }
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallback = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", context.packageName, null)
            }
            context.startActivity(fallback)
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var areSystemNotificationsEnabled by remember {
        mutableStateOf(
            androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
                 androidx.core.content.ContextCompat.checkSelfPermission(
                     context,
                     android.Manifest.permission.POST_NOTIFICATIONS
                 ) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                areSystemNotificationsEnabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                    (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
                     androidx.core.content.ContextCompat.checkSelfPermission(
                         context,
                         android.Manifest.permission.POST_NOTIFICATIONS
                     ) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        areSystemNotificationsEnabled = isGranted
        if (isGranted) {
            pendingNotifToggleAction?.invoke()
            Toast.makeText(context, context.getString(R.string.settings_notif_granted_toast), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, context.getString(R.string.settings_notif_denied_toast), Toast.LENGTH_LONG).show()
            openAppNotificationSettings()
        }
        pendingNotifToggleAction = null
    }

    fun requestNotificationPermissionIfNeeded(action: () -> Unit) {
        val hasPerm = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
             androidx.core.content.ContextCompat.checkSelfPermission(
                 context,
                 android.Manifest.permission.POST_NOTIFICATIONS
             ) == android.content.pm.PackageManager.PERMISSION_GRANTED)

        if (!hasPerm) {
            pendingNotifToggleAction = action
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(context, context.getString(R.string.settings_notif_disabled_toast), Toast.LENGTH_LONG).show()
                openAppNotificationSettings()
            }
            return
        }
        action()
    }

    fun calculateCacheSize() {
        coroutineScope.launch(Dispatchers.IO) {
            try {
                var size = 0L
                val cacheDir = context.cacheDir
                cacheDir.walkTopDown().forEach { file ->
                    if (file.isFile) size += file.length()
                }
                cacheSizeBytes = size
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(Unit) {
        calculateCacheSize()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // -------------------------------------------------------------
        // SECTION 0: APP LANGUAGE (اللغة الأساسية العربية مع التبديل للإنجليزية)
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_lang_section_title),
                subtitle = stringResource(R.string.settings_lang_section_subtitle)
            )
        }

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = ElectricBlue.copy(alpha = 0.55f),
                backgroundColor = GlassSurface
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_lang_card_label),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    val languageOptions = listOf(
                        Triple(
                            AppLocaleManager.LANGUAGE_ARABIC,
                            R.string.settings_lang_arabic_title,
                            R.string.settings_lang_arabic_subtitle to R.string.settings_lang_arabic_badge
                        ),
                        Triple(
                            AppLocaleManager.LANGUAGE_ENGLISH,
                            R.string.settings_lang_english_title,
                            R.string.settings_lang_english_subtitle to R.string.settings_lang_english_badge
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        languageOptions.forEach { (code, titleRes, subAndBadge) ->
                            val (subtitleRes, badgeRes) = subAndBadge
                            val isSelected = AppLocaleManager.normalizeLanguage(appLanguage) == code
                            val accentColor = if (code == AppLocaleManager.LANGUAGE_ARABIC) EmeraldGreen else ElectricBlue
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isSelected) accentColor.copy(alpha = 0.16f) else MidnightSurface)
                                    .border(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) accentColor else GlassBorderSubtle,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable {
                                        val changed = viewModel.setAppLanguage(code)
                                        if (changed) {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.settings_lang_switched_toast),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            context.findActivity()?.recreate()
                                        }
                                    }
                                    .padding(12.dp)
                                    .testTag("settings_language_option_$code"),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(titleRes),
                                        fontSize = tanweerTextSize(14f),
                                        fontWeight = FontWeight.Black,
                                        color = if (isSelected) accentColor else TextPrimary
                                    )
                                    GlassPill(
                                        text = stringResource(badgeRes),
                                        color = if (isSelected) accentColor else TextSecondary,
                                        bgColor = if (isSelected) accentColor.copy(alpha = 0.18f) else Color.Transparent
                                    )
                                }
                                Text(
                                    text = stringResource(subtitleRes),
                                    fontSize = tanweerTextSize(10f),
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 1: FONT SIZE (12sp default)
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_font_section_title),
                subtitle = stringResource(R.string.settings_font_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.settings_font_card_label),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FontSizeOption.values().forEach { option ->
                            val isSelected = (selectedFontScale - option.scale).let { kotlin.math.abs(it) < 0.05f }
                            val optionLabel = stringResource(option.labelRes)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelected) CyanGlow else MidnightSurface)
                                    .border(
                                        1.dp,
                                        if (isSelected) CyanAccent else GlassBorderSubtle,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        viewModel.setFontScale(option.scale)
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.settings_font_set_toast, optionLabel),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = { viewModel.setFontScale(option.scale) },
                                        colors = RadioButtonDefaults.colors(
                                            selectedColor = CyanAccent,
                                            unselectedColor = TextSecondary
                                        )
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = optionLabel,
                                            fontSize = option.sizeSp.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) CyanAccent else TextPrimary
                                        )
                                        Text(
                                            text = stringResource(R.string.settings_font_base_format, option.sizeSp),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary
                                        )
                                    }
                                }

                                GlassPill(
                                    text = option.badge,
                                    color = if (isSelected) CyanAccent else TextSecondary,
                                    bgColor = if (isSelected) CyanGlow else Color.Transparent
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Live Preview Box
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MidnightSurface)
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.settings_font_preview_label),
                                fontSize = tanweerTextSize(11f),
                                color = TextMuted,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.settings_font_preview_sample),
                                fontSize = tanweerTextSize(12f),
                                color = TextPrimary,
                                lineHeight = tanweerLineHeight(18f)
                            )
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 2: THEME & DISPLAY
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_theme_section_title),
                subtitle = stringResource(R.string.settings_theme_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeButton(
                            title = stringResource(R.string.settings_theme_dark_title),
                            subtitle = stringResource(R.string.settings_theme_dark_subtitle),
                            icon = "🌌",
                            isSelected = appTheme == "DARK",
                            modifier = Modifier.weight(1f),
                            onClick = { viewModel.setAppTheme("DARK") }
                        )
                        ThemeButton(
                            title = stringResource(R.string.settings_theme_amoled_title),
                            subtitle = stringResource(R.string.settings_theme_amoled_subtitle),
                            icon = "🖤",
                            isSelected = appTheme == "AMOLED",
                            modifier = Modifier.weight(1f),
                            onClick = { viewModel.setAppTheme("AMOLED") }
                        )
                    }

                    SettingsToggleRow(
                        icon = Icons.Default.Vibration,
                        title = stringResource(R.string.settings_haptics_title),
                        subtitle = stringResource(R.string.settings_haptics_subtitle),
                        checked = hapticsEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.setHapticsEnabled(enabled)
                            if (enabled) {
                                TanweerHapticManager.performHaptic(context, true, TanweerHapticManager.HapticType.SUCCESS)
                                Toast.makeText(context, context.getString(R.string.settings_haptics_enabled_toast), Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 3: SYNC & OFFLINE
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_sync_section_title),
                subtitle = stringResource(R.string.settings_sync_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsToggleRow(
                        icon = Icons.Default.Sync,
                        title = stringResource(R.string.settings_autosync_title),
                        subtitle = stringResource(R.string.settings_autosync_subtitle),
                        checked = autoSyncEnabled,
                        onCheckedChange = { viewModel.setAutoSyncEnabled(it) }
                    )

                    HorizontalDivider(color = GlassBorderSubtle)

                    val isActivelySyncing = syncingCount > 0 || isDrainingQueue
                    val hasFailed = failedCount > 0
                    val hasPending = pendingOnlyCount > 0

                    val bannerBg = when {
                        isActivelySyncing -> CyanGlow.copy(alpha = 0.25f)
                        hasFailed -> RubyRed.copy(alpha = 0.15f)
                        hasPending -> WarmAmber.copy(alpha = 0.15f)
                        else -> EmeraldGreen.copy(alpha = 0.12f)
                    }
                    val bannerBorder = when {
                        isActivelySyncing -> CyanAccent.copy(alpha = 0.6f)
                        hasFailed -> RubyRed.copy(alpha = 0.5f)
                        hasPending -> WarmAmber.copy(alpha = 0.5f)
                        else -> EmeraldGreen.copy(alpha = 0.4f)
                    }
                    val bannerTextColor = when {
                        isActivelySyncing -> CyanAccent
                        hasFailed -> RubyRed
                        hasPending -> WarmAmber
                        else -> EmeraldGreen
                    }
                    val bannerIcon = when {
                        isActivelySyncing -> "⏳"
                        hasFailed -> "⚠️"
                        hasPending -> "🟡"
                        else -> "🟢"
                    }
                    val bannerTitle = when {
                        isActivelySyncing -> stringResource(R.string.settings_outbox_syncing_title)
                        hasFailed -> stringResource(R.string.settings_outbox_failed_title, failedCount)
                        hasPending -> stringResource(R.string.settings_outbox_pending_title, pendingOnlyCount)
                        else -> stringResource(R.string.settings_outbox_synced_title)
                    }
                    val bannerSubtitle = when {
                        isActivelySyncing -> if (syncingCount > 0) {
                            stringResource(R.string.settings_outbox_syncing_sub_count, syncingCount)
                        } else {
                            stringResource(R.string.settings_outbox_syncing_sub_generic)
                        }
                        hasFailed -> stringResource(R.string.settings_outbox_failed_sub)
                        hasPending -> stringResource(R.string.settings_outbox_pending_sub)
                        else -> stringResource(R.string.settings_outbox_synced_sub)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(bannerBg)
                            .border(1.dp, bannerBorder, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(bannerIcon, fontSize = tanweerTextSize(14f))
                                Text(
                                    text = bannerTitle,
                                    fontSize = tanweerTextSize(12f),
                                    fontWeight = FontWeight.Bold,
                                    color = bannerTextColor
                                )
                            }
                            Text(
                                text = bannerSubtitle,
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }

                        if (isActivelySyncing) {
                            Spacer(modifier = Modifier.width(6.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = CyanAccent,
                                strokeWidth = 2.dp
                            )
                        } else if (hasFailed) {
                            Spacer(modifier = Modifier.width(6.dp))
                            GlassOutlinedButton(
                                text = stringResource(R.string.settings_outbox_retry_cta),
                                onClick = {
                                    viewModel.retryFailedOutboxMutations { requeued ->
                                        val message = if (requeued > 0) {
                                            context.getString(R.string.settings_outbox_requeued_toast, requeued)
                                        } else {
                                            context.getString(R.string.settings_outbox_no_failed_toast)
                                        }
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.height(32.dp)
                            )
                        } else if (hasPending) {
                            Spacer(modifier = Modifier.width(6.dp))
                            GlassOutlinedButton(
                                text = stringResource(R.string.settings_outbox_send_cta),
                                onClick = {
                                    viewModel.repository.mutationQueue.triggerDrain()
                                    Toast.makeText(context, context.getString(R.string.settings_outbox_draining_toast), Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.height(32.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = GlassBorderSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_full_sync_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text(stringResource(R.string.settings_full_sync_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }
                        GlassButton(
                            text = stringResource(if (isSyncingComprehensive) R.string.settings_full_sync_checking else R.string.settings_full_sync_cta),
                            enabled = !isSyncingComprehensive,
                            onClick = {
                                isSyncingComprehensive = true
                                TanweerHapticManager.performHaptic(context, hapticsEnabled, TanweerHapticManager.HapticType.CLICK)
                                Toast.makeText(context, context.getString(R.string.settings_full_sync_start_toast), Toast.LENGTH_SHORT).show()
                                viewModel.syncAllComprehensive { report ->
                                    isSyncingComprehensive = false
                                    syncReportDialog = report
                                    if (report.isAllSucceeded) {
                                        TanweerHapticManager.performHaptic(context, hapticsEnabled, TanweerHapticManager.HapticType.SUCCESS)
                                    } else {
                                        TanweerHapticManager.performHaptic(context, hapticsEnabled, TanweerHapticManager.HapticType.WARNING)
                                    }
                                }
                            },
                            modifier = Modifier.height(36.dp)
                        )
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 4: MEDIA & IMAGE COMPRESSION
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_media_section_title),
                subtitle = stringResource(R.string.settings_media_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_media_label),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            Triple("COMPACT", stringResource(R.string.settings_media_compact), "< 1MB"),
                            Triple("BALANCED", stringResource(R.string.settings_media_balanced), "< 1.25MB"),
                            Triple("HIGH", stringResource(R.string.settings_media_high), "< 1.5MB")
                        ).forEach { (key, name, cap) ->
                            val isSelected = imageQuality == key
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) CyanGlow else MidnightSurface)
                                    .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                                    .clickable { viewModel.setImageQualitySetting(key) }
                                    .padding(vertical = 8.dp, horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = name,
                                        fontSize = tanweerTextSize(11f),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) CyanAccent else TextPrimary
                                    )
                                    Text(text = cap, fontSize = tanweerTextSize(9f), color = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 5: NOTIFICATIONS
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_notif_section_title),
                subtitle = stringResource(R.string.settings_notif_section_subtitle)
            )
        }

        if (!areSystemNotificationsEnabled) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(RubyRed.copy(alpha = 0.12f))
                        .border(1.dp, RubyRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("⚠️", fontSize = tanweerTextSize(14f))
                            Text(
                                text = stringResource(R.string.settings_notif_disabled_banner_title),
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.Bold,
                                color = RubyRed
                            )
                        }
                        Text(
                            text = stringResource(R.string.settings_notif_disabled_banner_body),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    GlassButton(
                        text = stringResource(R.string.settings_notif_phone_settings_cta),
                        onClick = { openAppNotificationSettings() },
                        modifier = Modifier.height(34.dp)
                    )
                }
            }
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsToggleRow(
                        icon = Icons.Default.Assignment,
                        title = stringResource(R.string.settings_notif_hw_title),
                        subtitle = stringResource(
                            if (!areSystemNotificationsEnabled) R.string.settings_notif_hw_sub_disabled
                            else R.string.settings_notif_hw_sub_enabled
                        ),
                        checked = notifyHomework && areSystemNotificationsEnabled,
                        onCheckedChange = { isChecked ->
                            if (isChecked) {
                                requestNotificationPermissionIfNeeded {
                                    viewModel.setNotifyHomework(true)
                                }
                            } else {
                                viewModel.setNotifyHomework(false)
                            }
                        }
                    )
                    HorizontalDivider(color = GlassBorderSubtle)
                    SettingsToggleRow(
                        icon = Icons.Default.CalendarToday,
                        title = stringResource(R.string.settings_notif_schedule_title),
                        subtitle = stringResource(
                            if (!areSystemNotificationsEnabled) R.string.settings_notif_schedule_sub_disabled
                            else R.string.settings_notif_schedule_sub_enabled
                        ),
                        checked = notifySchedule && areSystemNotificationsEnabled,
                        onCheckedChange = { isChecked ->
                            if (isChecked) {
                                requestNotificationPermissionIfNeeded {
                                    viewModel.setNotifySchedule(true)
                                }
                            } else {
                                viewModel.setNotifySchedule(false)
                            }
                        }
                    )
                    HorizontalDivider(color = GlassBorderSubtle)
                    SettingsToggleRow(
                        icon = Icons.Default.Alarm,
                        title = stringResource(R.string.settings_notif_exams_title),
                        subtitle = stringResource(
                            if (!areSystemNotificationsEnabled) R.string.settings_notif_exams_sub_disabled
                            else R.string.settings_notif_exams_sub_enabled
                        ),
                        checked = notifyExams && areSystemNotificationsEnabled,
                        onCheckedChange = { isChecked ->
                            if (isChecked) {
                                requestNotificationPermissionIfNeeded {
                                    viewModel.setNotifyExams(true)
                                }
                            } else {
                                viewModel.setNotifyExams(false)
                            }
                        }
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 6: CACHE & STORAGE
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_cache_section_title),
                subtitle = stringResource(R.string.settings_cache_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_cache_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text(
                            text = stringResource(
                                R.string.settings_cache_size_format,
                                String.format(java.util.Locale.US, "%.2f", cacheSizeBytes / (1024 * 1024.0))
                            ),
                            fontSize = tanweerTextSize(11f),
                            color = CyanAccent
                        )
                        Text(
                            text = stringResource(R.string.settings_cache_desc),
                            fontSize = tanweerTextSize(10f),
                            color = TextSecondary
                        )
                    }

                    GlassOutlinedButton(
                        text = stringResource(if (isClearingCache) R.string.settings_cache_clearing else R.string.settings_cache_clear_cta),
                        enabled = !isClearingCache,
                        onClick = {
                            isClearingCache = true
                            coroutineScope.launch(Dispatchers.IO) {
                                var freedBytes = 0L
                                var failedCount = 0
                                try {
                                    val files = context.cacheDir.listFiles() ?: emptyArray()
                                    for (f in files) {
                                        val len = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
                                        val deleted = f.deleteRecursively()
                                        if (deleted) {
                                            freedBytes += len
                                        } else {
                                            failedCount++
                                        }
                                    }
                                    context.cacheDir.mkdirs()
                                } catch (_: Exception) {
                                    failedCount++
                                }
                                withContext(Dispatchers.Main) {
                                    calculateCacheSize()
                                    isClearingCache = false
                                    if (failedCount == 0) {
                                        val freedMb = String.format(java.util.Locale.US, "%.1f", freedBytes / (1024.0 * 1024.0))
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.settings_cache_cleared_toast, freedMb),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.settings_cache_clear_failed_toast),
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 7: SERVER DIAGNOSTICS & CONNECTION
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_server_section_title),
                subtitle = stringResource(R.string.settings_server_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_server_workers_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text("tanweer.magd.workers.dev", fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }

                        GlassButton(
                            text = stringResource(if (isPingingServer) R.string.settings_server_ping_checking else R.string.settings_server_ping_cta),
                            enabled = !isPingingServer,
                            onClick = {
                                isPingingServer = true
                                serverPingStatus = null
                                coroutineScope.launch(Dispatchers.IO) {
                                    val start = System.currentTimeMillis()
                                    val statusText = try {
                                        val url = URL("https://tanweer.magd.workers.dev/api/v1/health")
                                        val conn = url.openConnection() as HttpURLConnection
                                        conn.connectTimeout = 6000
                                        conn.readTimeout = 6000
                                        conn.requestMethod = "GET"
                                        val code = conn.responseCode
                                        val latency = System.currentTimeMillis() - start
                                        if (code == 200) {
                                            context.getString(R.string.settings_server_ping_ok, latency)
                                        } else {
                                            context.getString(R.string.settings_server_ping_code, code, latency)
                                        }
                                    } catch (e: Exception) {
                                        context.getString(
                                            R.string.settings_server_ping_error,
                                            e.localizedMessage ?: context.getString(R.string.settings_server_network_down)
                                        )
                                    }
                                    withContext(Dispatchers.Main) {
                                        serverPingStatus = statusText
                                        isPingingServer = false
                                    }
                                }
                            },
                            modifier = Modifier.height(36.dp)
                        )
                    }

                    if (serverPingStatus != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (serverPingStatus!!.contains("✅")) EmeraldGreen.copy(alpha = 0.15f) else Color(0xFFFF5252).copy(alpha = 0.15f))
                                .padding(8.dp)
                        ) {
                            Text(
                                text = serverPingStatus!!,
                                fontSize = tanweerTextSize(12f),
                                color = if (serverPingStatus!!.contains("✅")) EmeraldGreen else Color(0xFFFF5252),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider(color = GlassBorderSubtle)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.conn_help_settings_entry_title),
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.conn_help_settings_entry_subtitle),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                            GlassPill(
                                text = networkEnvironment.transportLabel(context),
                                color = if (networkEnvironment.isValidated) EmeraldGreen else WarmAmber,
                                bgColor = if (networkEnvironment.isValidated) EmeraldGreen.copy(alpha = 0.14f) else AmberGlow
                            )
                        }
                        GlassOutlinedButton(
                            text = stringResource(R.string.conn_help_settings_entry_cta),
                            icon = Icons.Default.NetworkCheck,
                            borderColor = CyanAccent.copy(alpha = 0.6f),
                            textColor = CyanAccent,
                            onClick = { viewModel.openConnectionHelp() },
                            testTag = "settings_open_connection_help_btn",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 8: ACCOUNT DEVICES & ACTIVE SESSIONS
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_devices_section_title),
                subtitle = stringResource(R.string.settings_devices_section_subtitle)
            )
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_devices_active_count, activeDevicesCount, maxActiveDevices),
                                fontSize = tanweerTextSize(14f),
                                fontWeight = FontWeight.Bold,
                                color = if (activeDevicesCount >= maxActiveDevices) WarmAmber else CyanAccent
                            )
                            Text(
                                text = stringResource(R.string.settings_devices_hint),
                                fontSize = tanweerTextSize(10f),
                                color = TextSecondary
                            )
                        }
                        IconButton(
                            onClick = { coroutineScope.launch { reloadRegisteredDevices() } },
                            enabled = !isLoadingDevices
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.settings_devices_refresh_cd),
                                tint = CyanAccent
                            )
                        }
                    }

                    if (isLoadingDevices && registeredDevices.isEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = CyanAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_devices_loading), fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }
                    } else if (deviceLoadError != null && registeredDevices.isEmpty()) {
                        Text(
                            text = deviceLoadError ?: stringResource(R.string.settings_devices_load_failed),
                            fontSize = tanweerTextSize(11f),
                            color = RubyRed
                        )
                        GlassOutlinedButton(
                            text = stringResource(R.string.settings_devices_retry),
                            onClick = { coroutineScope.launch { reloadRegisteredDevices() } }
                        )
                    } else if (registeredDevices.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_devices_empty),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    } else {
                        registeredDevices.forEach { device ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MidnightSurface.copy(alpha = 0.7f))
                                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Smartphone,
                                    contentDescription = null,
                                    tint = if (device.isCurrent) CyanAccent else TextSecondary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.platform.ifBlank { "Android" },
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = if (device.appVersion.isBlank()) {
                                            stringResource(R.string.settings_devices_version_unknown)
                                        } else {
                                            stringResource(R.string.settings_devices_version_format, device.appVersion)
                                        },
                                        fontSize = tanweerTextSize(10f),
                                        color = TextSecondary
                                    )
                                    val lastSeenText = if (device.lastSeen > 0L) {
                                        java.text.SimpleDateFormat(
                                            "yyyy-MM-dd  HH:mm",
                                            java.util.Locale.getDefault()
                                        ).format(java.util.Date(device.lastSeen))
                                    } else {
                                        stringResource(R.string.settings_devices_unknown_date)
                                    }
                                    Text(
                                        text = stringResource(R.string.settings_devices_last_seen, lastSeenText),
                                        fontSize = tanweerTextSize(9f),
                                        color = TextMuted
                                    )
                                }

                                if (device.isCurrent) {
                                    GlassPill(
                                        text = stringResource(R.string.settings_devices_current_badge),
                                        color = CyanAccent,
                                        bgColor = CyanAccent.copy(alpha = 0.14f)
                                    )
                                } else {
                                    TextButton(
                                        onClick = { deviceToRemove = device },
                                        enabled = !isRemovingDevice
                                    ) {
                                        Text(
                                            stringResource(R.string.settings_devices_remove),
                                            color = RubyRed,
                                            fontSize = tanweerTextSize(11f),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // SECTION 9: APP VERSION & UPDATE CHECK
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_version_section_title),
                subtitle = stringResource(R.string.settings_version_section_subtitle)
            )
        }

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { viewModel.setSubScreen(SubScreen.VERSION_CHECK) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("🚀", fontSize = tanweerTextSize(22f))
                        Column {
                            Text(
                                stringResource(R.string.settings_version_title, BuildConfig.VERSION_NAME),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                stringResource(R.string.settings_version_subtitle),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }
                    GlassPill(
                        text = stringResource(R.string.settings_version_badge),
                        color = EmeraldGreen,
                        bgColor = EmeraldGreen.copy(alpha = 0.15f)
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // TANBOARD OFFLINE RESOURCES & STORAGE
        // -------------------------------------------------------------
        item {
            SettingsSectionHeader(
                title = stringResource(R.string.tanboard_settings_section_title),
                subtitle = stringResource(R.string.tanboard_settings_section_subtitle)
            )
        }

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { showTanBoardResourcesSheet = true }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.Draw, contentDescription = null, tint = EmeraldGreen)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.tanboard_settings_open_btn),
                            fontSize = tanweerTextSize(13f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.tanboard_resources_subtitle),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextSecondary)
                }
            }
        }

        // -------------------------------------------------------------
        // ABOUT TANWEER AND PRIVACY
        // -------------------------------------------------------------
        item {
            GlassCard(modifier = Modifier.fillMaxWidth(), onClick = { viewModel.setSubScreen(SubScreen.ABOUT) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name) + " ✨", fontSize = tanweerTextSize(18f), fontWeight = FontWeight.Black, color = CyanAccent)
                    Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(stringResource(R.string.about_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text(stringResource(R.string.about_tagline), fontSize = tanweerTextSize(12f), color = TextSecondary)
                    }
                    Icon(Icons.Default.Info, contentDescription = stringResource(R.string.about_title), tint = CyanAccent)
                }
            }
        }

        item {
            GlassCard(modifier = Modifier.fillMaxWidth(), onClick = { viewModel.setSubScreen(SubScreen.PRIVACY) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Policy, contentDescription = null, tint = CyanAccent)
                    Text(stringResource(R.string.about_open_privacy), color = TextPrimary, fontSize = tanweerTextSize(13f), modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextSecondary)
                }
            }
        }
    }

    if (showTanBoardResourcesSheet) {
        com.magd.tanweer.ui.screens.tanboard.TanBoardResourceSheet(
            resourceManager = tanBoardResourceManager,
            userBoardsCount = tanBoardBoardsCount,
            onDismiss = { showTanBoardResourcesSheet = false }
        )
    }

    if (deviceToRemove != null) {
        val selectedDevice = deviceToRemove!!
        AlertDialog(
            onDismissRequest = { if (!isRemovingDevice) deviceToRemove = null },
            title = {
                Text(stringResource(R.string.settings_devices_remove_dialog_title), color = RubyRed, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    stringResource(R.string.settings_devices_remove_dialog_body),
                    color = TextPrimary,
                    fontSize = tanweerTextSize(13f)
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isRemovingDevice,
                    onClick = {
                        isRemovingDevice = true
                        coroutineScope.launch {
                            val result = viewModel.repository.revokeRegisteredDevice(selectedDevice.deviceId)
                            result.onSuccess {
                                deviceToRemove = null
                                Toast.makeText(context, context.getString(R.string.settings_devices_removed_toast), Toast.LENGTH_SHORT).show()
                                reloadRegisteredDevices()
                            }.onFailure { error ->
                                Toast.makeText(
                                    context,
                                    error.message ?: context.getString(R.string.settings_devices_remove_failed),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            isRemovingDevice = false
                        }
                    }
                ) {
                    Text(
                        stringResource(if (isRemovingDevice) R.string.settings_devices_removing else R.string.settings_devices_remove_confirm),
                        color = RubyRed
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRemovingDevice,
                    onClick = { deviceToRemove = null }
                ) {
                    Text(stringResource(R.string.settings_devices_cancel), color = TextSecondary)
                }
            },
            containerColor = MidnightSurface
        )
    }

    if (syncReportDialog != null) {
        val report = syncReportDialog!!
        AlertDialog(
            onDismissRequest = { syncReportDialog = null },
            title = {
                Text(
                    text = stringResource(if (report.isAllSucceeded) R.string.settings_sync_report_ok_title else R.string.settings_sync_report_warn_title),
                    fontSize = tanweerTextSize(17f),
                    color = if (report.isAllSucceeded) EmeraldGreen else WarmAmber,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = report.summaryMessage,
                        fontSize = tanweerTextSize(13f),
                        color = TextPrimary
                    )
                    HorizontalDivider(color = GlassBorderSubtle)
                    if (report.succeededSections.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_succeeded, report.succeededSections.size),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = EmeraldGreen
                        )
                        Text(
                            text = report.succeededSections.joinToString(" • "),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    if (report.failedSections.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_failed, report.failedSections.size),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = RubyRed
                        )
                        report.failedSections.forEach { (sec, err) ->
                            Text(
                                text = "• $sec: $err",
                                fontSize = tanweerTextSize(11f),
                                color = TextMuted
                            )
                        }
                    }
                    if (report.offlineSections.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_offline, report.offlineSections.size),
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = WarmAmber
                        )
                        Text(
                            text = report.offlineSections.joinToString(" • "),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    if (report.processedOutboxCount > 0) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_outbox_ok, report.processedOutboxCount),
                            fontSize = tanweerTextSize(11f),
                            color = EmeraldGreen
                        )
                    }
                    if (report.outboxError != null) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_outbox_err, report.outboxError),
                            fontSize = tanweerTextSize(11f),
                            color = RubyRed
                        )
                    }
                    if (report.pendingOutboxCount > 0) {
                        Text(
                            text = stringResource(R.string.settings_sync_report_outbox_pending, report.pendingOutboxCount),
                            fontSize = tanweerTextSize(11f),
                            color = WarmAmber
                        )
                    }
                }
            },
            confirmButton = {
                GlassButton(
                    text = stringResource(R.string.settings_sync_report_ok_cta),
                    onClick = { syncReportDialog = null }
                )
            },
            containerColor = MidnightSurface
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
        Text(text = title, fontSize = tanweerTextSize(15f), fontWeight = FontWeight.Bold, color = CyanAccent)
        Text(text = subtitle, fontSize = tanweerTextSize(11f), color = TextSecondary)
    }
}

@Composable
private fun ThemeButton(
    title: String,
    subtitle: String,
    icon: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) CyanGlow else MidnightSurface)
            .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = icon, fontSize = tanweerTextSize(20f))
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = title,
                fontSize = tanweerTextSize(12f),
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = if (isSelected) CyanAccent else TextPrimary
            )
            Text(text = subtitle, fontSize = tanweerTextSize(9f), color = TextSecondary)
        }
    }
}

@Composable
internal fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(CyanGlow),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(text = title, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(text = subtitle, fontSize = tanweerTextSize(11f), color = TextSecondary)
            }
        }

        val switchAccessibilityLabel = listOf(title, subtitle)
            .map { it.trim() }
            .filter(String::isNotEmpty)
            .joinToString(". ")
        val switchStateDescription = stringResource(
            if (checked) R.string.settings_switch_state_on else R.string.settings_switch_state_off
        )

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics {
                contentDescription = switchAccessibilityLabel
                stateDescription = switchStateDescription
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = CyanAccent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = MidnightSurface
            )
        )
    }
}
