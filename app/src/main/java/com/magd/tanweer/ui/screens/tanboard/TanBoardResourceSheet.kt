package com.magd.tanweer.ui.screens.tanboard

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import com.magd.tanweer.R
import com.magd.tanweer.data.tanboard.TanBoardDownloadProgress
import com.magd.tanweer.data.tanboard.TanBoardDownloadStatus
import com.magd.tanweer.data.tanboard.TanBoardPackId
import com.magd.tanweer.data.tanboard.TanBoardPackInfo
import com.magd.tanweer.data.tanboard.TanBoardResourceManager
import com.magd.tanweer.data.tanboard.TanBoardResourceWorker
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TanBoardResourceSheet(
    resourceManager: TanBoardResourceManager,
    userBoardsCount: Int,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MidnightSurface,
        contentColor = TextPrimary
    ) {
        TanBoardResourceManagerContent(
            resourceManager = resourceManager,
            userBoardsCount = userBoardsCount,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        )
    }
}

@Composable
fun TanBoardResourceManagerContent(
    resourceManager: TanBoardResourceManager,
    userBoardsCount: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manifest by resourceManager.cachedManifest.collectAsStateWithLifecycle()
    val prefs by resourceManager.resourcePrefs.collectAsStateWithLifecycle()
    val activeVersion by resourceManager.activeVersion.collectAsStateWithLifecycle()
    val previousVersion by resourceManager.previousVersion.collectAsStateWithLifecycle()

    val workInfos by remember(context) {
        TanBoardResourceWorker.observeAllWorkInfos(context)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var pausedPackId by remember { mutableStateOf<String?>(null) }

    val selectedWorkInfo: WorkInfo? = remember(workInfos) {
        workInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            ?: workInfos.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            ?: workInfos.firstOrNull { it.state == WorkInfo.State.FAILED }
            ?: workInfos.firstOrNull { it.state == WorkInfo.State.CANCELLED }
            ?: workInfos.firstOrNull { it.state == WorkInfo.State.SUCCEEDED }
    }

    val progress: TanBoardDownloadProgress = remember(selectedWorkInfo, pausedPackId) {
        val mapped = selectedWorkInfo?.let { TanBoardResourceWorker.workInfoToProgress(it) }
        when {
            mapped == null -> TanBoardDownloadProgress()
            selectedWorkInfo.state == WorkInfo.State.CANCELLED && pausedPackId != null ->
                mapped.copy(status = TanBoardDownloadStatus.PAUSED, activePackId = pausedPackId)
            else -> mapped
        }
    }

    var showDownloadAllConfirm by remember { mutableStateOf(false) }
    var packs by remember(manifest, activeVersion, progress.status) {
        mutableStateOf(resourceManager.getPackSummaries())
    }
    var storage by remember(activeVersion, previousVersion, progress.status, userBoardsCount) {
        mutableStateOf(resourceManager.calculateStorageUsage(userBoardsCount))
    }

    val succeededCount = workInfos.count { it.state == WorkInfo.State.SUCCEEDED }
    LaunchedEffect(succeededCount) {
        if (succeededCount > 0) {
            resourceManager.refreshVersionsFromPrefs()
            packs = resourceManager.getPackSummaries()
            storage = resourceManager.calculateStorageUsage(userBoardsCount)
        }
    }

    LaunchedEffect(Unit) {
        if (manifest == null && resourceManager.isOnline()) {
            resourceManager.refreshManifest(forceRemote = true)
            packs = resourceManager.getPackSummaries()
            storage = resourceManager.calculateStorageUsage(userBoardsCount)
        }
    }

    val totalManifestBytes = manifest?.totalSizeBytes ?: 0L

    if (showDownloadAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDownloadAllConfirm = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.tanboard_download_all_confirm_title), color = TextPrimary) },
            text = {
                Text(
                    stringResource(R.string.tanboard_download_all_confirm_body, formatBytes(totalManifestBytes)),
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDownloadAllConfirm = false
                        pausedPackId = null
                        TanBoardResourceWorker.enqueueDownload(
                            context = context,
                            packIdFilter = null,
                            wifiOnly = prefs.wifiOnly,
                            cellularConsentGranted = prefs.cellularConsentGranted,
                            policy = ExistingWorkPolicy.REPLACE
                        )
                        Toast.makeText(context, context.getString(R.string.tanboard_background_download_enqueued), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.testTag("tanboard_confirm_download_all_btn")
                ) {
                    Text(stringResource(R.string.tanboard_download_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDownloadAllConfirm = false }) {
                    Text(stringResource(R.string.tanboard_cancel_btn), color = TextSecondary)
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.tanboard_resources_title),
                    fontSize = tanweerTextSize(17f),
                    fontWeight = FontWeight.Bold,
                    color = CyanAccent
                )
                Text(
                    text = stringResource(R.string.tanboard_resources_subtitle),
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary
                )
            }
        }

        // Active download status & controls
        if (progress.status != TanBoardDownloadStatus.IDLE) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = when (progress.status) {
                        TanBoardDownloadStatus.FAILED,
                        TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> WarmAmber
                        TanBoardDownloadStatus.COMPLETED -> EmeraldGreen
                        else -> CyanAccent
                    }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val statusText = when (progress.status) {
                            TanBoardDownloadStatus.CHECKING -> stringResource(R.string.tanboard_status_checking)
                            TanBoardDownloadStatus.WAITING_FOR_WIFI -> stringResource(R.string.tanboard_status_waiting_wifi)
                            TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> stringResource(R.string.tanboard_status_cellular_blocked)
                            TanBoardDownloadStatus.DOWNLOADING -> stringResource(
                                R.string.tanboard_status_downloading,
                                progress.completedFiles,
                                progress.totalFiles
                            )
                            TanBoardDownloadStatus.VERIFYING -> stringResource(R.string.tanboard_status_verifying)
                            TanBoardDownloadStatus.PAUSED -> stringResource(R.string.tanboard_status_paused)
                            TanBoardDownloadStatus.COMPLETED -> stringResource(R.string.tanboard_status_completed)
                            TanBoardDownloadStatus.CANCELLED -> stringResource(R.string.tanboard_status_cancelled)
                            TanBoardDownloadStatus.FAILED -> stringResource(
                                R.string.tanboard_status_failed,
                                progress.errorMessage ?: "error"
                            )
                            TanBoardDownloadStatus.IDLE -> ""
                        }
                        Text(statusText, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        if (progress.status == TanBoardDownloadStatus.DOWNLOADING ||
                            progress.status == TanBoardDownloadStatus.VERIFYING ||
                            progress.status == TanBoardDownloadStatus.PAUSED
                        ) {
                            LinearProgressIndicator(
                                progress = { progress.progressFraction },
                                modifier = Modifier.fillMaxWidth(),
                                color = CyanAccent,
                                trackColor = GlassBorder
                            )
                            Text(
                                "${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}",
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (progress.status) {
                                TanBoardDownloadStatus.DOWNLOADING,
                                TanBoardDownloadStatus.CHECKING -> {
                                    OutlinedButton(
                                        onClick = {
                                            pausedPackId = progress.activePackId ?: "all"
                                            TanBoardResourceWorker.pausePack(context, progress.activePackId)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_pause_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_pause_btn))
                                    }
                                    TextButton(
                                        onClick = {
                                            pausedPackId = null
                                            TanBoardResourceWorker.cancelAll(context)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_cancel_dl_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_cancel_download_btn), color = RubyRed)
                                    }
                                }
                                TanBoardDownloadStatus.PAUSED -> {
                                    Button(
                                        onClick = {
                                            val target = pausedPackId ?: progress.activePackId
                                            pausedPackId = null
                                            TanBoardResourceWorker.enqueueDownload(
                                                context = context,
                                                packIdFilter = target,
                                                wifiOnly = prefs.wifiOnly,
                                                cellularConsentGranted = prefs.cellularConsentGranted,
                                                policy = ExistingWorkPolicy.REPLACE
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_resume_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_resume_btn))
                                    }
                                    TextButton(
                                        onClick = {
                                            pausedPackId = null
                                            TanBoardResourceWorker.cancelAll(context)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_cancel_dl_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_cancel_download_btn), color = RubyRed)
                                    }
                                }
                                TanBoardDownloadStatus.FAILED,
                                TanBoardDownloadStatus.WAITING_FOR_WIFI,
                                TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> {
                                    Button(
                                        onClick = {
                                            pausedPackId = null
                                            TanBoardResourceWorker.enqueueDownload(
                                                context = context,
                                                packIdFilter = progress.activePackId,
                                                wifiOnly = prefs.wifiOnly,
                                                cellularConsentGranted = prefs.cellularConsentGranted,
                                                policy = ExistingWorkPolicy.REPLACE
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_retry_btn")
                                    ) {
                                        Text(stringResource(R.string.tanboard_retry_btn))
                                    }
                                    if (progress.status == TanBoardDownloadStatus.WAITING_FOR_WIFI) {
                                        TextButton(
                                            onClick = {
                                                pausedPackId = null
                                                TanBoardResourceWorker.cancelAll(context)
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_cancel_dl_btn")
                                        ) {
                                            Text(stringResource(R.string.tanboard_cancel_download_btn), color = RubyRed)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }

        // Network policy switches
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                stringResource(R.string.tanboard_wifi_only_title),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                stringResource(R.string.tanboard_wifi_only_desc),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                        Switch(
                            checked = prefs.wifiOnly,
                            onCheckedChange = { resourceManager.setWifiOnly(it) },
                            modifier = Modifier.testTag("tanboard_wifi_only_switch")
                        )
                    }
                    HorizontalDivider(color = GlassBorder)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                stringResource(R.string.tanboard_cellular_consent_title),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                stringResource(R.string.tanboard_cellular_consent_desc),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                        Switch(
                            checked = prefs.cellularConsentGranted,
                            onCheckedChange = { resourceManager.setCellularConsentGranted(it) },
                            modifier = Modifier.testTag("tanboard_cellular_consent_switch")
                        )
                    }
                }
            }
        }

        // Primary actions: Refresh manifest + Download all offline
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { showDownloadAllConfirm = true },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("tanboard_download_all_btn"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.tanboard_download_all_btn),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            resourceManager.refreshManifest(forceRemote = true)
                            packs = resourceManager.getPackSummaries()
                            storage = resourceManager.calculateStorageUsage(userBoardsCount)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("tanboard_refresh_manifest_btn"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.tanboard_refresh_manifest_btn))
                }
            }
        }

        // Categorized resource packs
        items(packs, key = { it.packId.id }) { pack ->
            TanBoardPackRow(
                pack = pack,
                onDownload = {
                    pausedPackId = null
                    TanBoardResourceWorker.enqueueDownload(
                        context = context,
                        packIdFilter = pack.packId.id,
                        wifiOnly = prefs.wifiOnly,
                        cellularConsentGranted = prefs.cellularConsentGranted,
                        policy = ExistingWorkPolicy.REPLACE
                    )
                    Toast.makeText(context, context.getString(R.string.tanboard_background_download_enqueued), Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Storage usage & safe cache cleanup
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.tanboard_storage_usage_title),
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        if (storage.activeVersion != null) {
                            stringResource(
                                R.string.tanboard_storage_active,
                                storage.activeVersion.orEmpty(),
                                formatBytes(storage.activeBytes)
                            )
                        } else {
                            stringResource(R.string.tanboard_storage_none)
                        },
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary
                    )
                    Text(
                        stringResource(R.string.tanboard_storage_temp, formatBytes(storage.tempCacheBytes)),
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary
                    )
                    Text(
                        stringResource(R.string.tanboard_storage_boards_safe, storage.userBoardsCount),
                        fontSize = tanweerTextSize(12f),
                        color = EmeraldGreen,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (storage.previousVersion != null) {
                        OutlinedButton(
                            onClick = {
                                if (resourceManager.rollbackToPreviousVersion()) {
                                    storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                    packs = resourceManager.getPackSummaries()
                                    Toast.makeText(context, context.getString(R.string.tanboard_rollback_done_toast), Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tanboard_rollback_btn")
                        ) {
                            Text(stringResource(R.string.tanboard_rollback_btn, storage.previousVersion.orEmpty()))
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                resourceManager.clearResourceCache(includeInstalledPacks = false)
                                storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                Toast.makeText(context, context.getString(R.string.tanboard_cache_cleared_toast), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_clear_temp_btn")
                        ) {
                            Text(stringResource(R.string.tanboard_clear_cache_btn), fontSize = tanweerTextSize(11f))
                        }
                        OutlinedButton(
                            onClick = {
                                pausedPackId = null
                                TanBoardResourceWorker.cancelAll(context)
                                resourceManager.clearResourceCache(includeInstalledPacks = true)
                                storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                packs = resourceManager.getPackSummaries()
                                Toast.makeText(context, context.getString(R.string.tanboard_cache_cleared_toast), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_clear_packs_btn"),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = RubyRed),
                            border = BorderStroke(1.dp, RubyRed.copy(alpha = 0.6f))
                        ) {
                            Text(stringResource(R.string.tanboard_clear_packs_btn), fontSize = tanweerTextSize(11f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TanBoardPackRow(
    pack: TanBoardPackInfo,
    onDownload: () -> Unit
) {
    val labelRes = when (pack.packId) {
        TanBoardPackId.CORE -> R.string.tanboard_pack_core
        TanBoardPackId.BACKGROUNDS -> R.string.tanboard_pack_backgrounds
        TanBoardPackId.STICKERS -> R.string.tanboard_pack_stickers
        TanBoardPackId.GAMES -> R.string.tanboard_pack_games
        TanBoardPackId.ROOMS -> R.string.tanboard_pack_rooms
        TanBoardPackId.TUTORIAL_MEDIA -> R.string.tanboard_pack_tutorial_media
        TanBoardPackId.TEMPLATES -> R.string.tanboard_pack_templates
        TanBoardPackId.OTHER -> R.string.tanboard_pack_other
    }
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(labelRes),
                    fontSize = tanweerTextSize(13f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${formatBytes(pack.totalSizeBytes)} • ${pack.fileCount}",
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                    GlassPill(
                        text = stringResource(
                            if (pack.isInstalled) R.string.tanboard_installed_badge
                            else R.string.tanboard_not_installed_badge
                        ),
                        color = if (pack.isInstalled) EmeraldGreen else WarmAmber,
                        bgColor = (if (pack.isInstalled) EmeraldGreen else WarmAmber).copy(alpha = 0.14f)
                    )
                    if (pack.isRequired) {
                        GlassPill(
                            text = stringResource(R.string.tanboard_required_badge),
                            color = CyanAccent,
                            bgColor = CyanAccent.copy(alpha = 0.14f)
                        )
                    }
                }
            }
            if (!pack.isInstalled) {
                Button(
                    onClick = onDownload,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_download_pack_${pack.packId.id}"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.tanboard_download_btn), fontSize = tanweerTextSize(12f))
                }
            } else {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldGreen)
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb)
    else String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
}
