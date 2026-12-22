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

    var pausedPackId by remember(resourceManager) { mutableStateOf(resourceManager.getPausedPackId()) }
    var isClearing by remember { mutableStateOf(false) }
    var showClearTempConfirm by remember { mutableStateOf(false) }

    fun updatePausedPack(packId: String?) {
        pausedPackId = packId
        resourceManager.setPausedPackId(packId)
    }

    fun enqueuePack(packId: String?, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        updatePausedPack(null)
        when (
            TanBoardResourceWorker.enqueueDownloadOutcome(
                context = context,
                packIdFilter = packId,
                wifiOnly = prefs.wifiOnly,
                cellularConsentGranted = prefs.cellularConsentGranted,
                policy = policy
            )
        ) {
            is TanBoardResourceWorker.EnqueueResult.Enqueued -> {
                Toast.makeText(
                    context,
                    context.getString(R.string.tanboard_background_download_enqueued),
                    Toast.LENGTH_SHORT
                ).show()
            }
            is TanBoardResourceWorker.EnqueueResult.AlreadyScheduled -> {
                Toast.makeText(
                    context,
                    context.getString(R.string.tanboard_download_already_queued),
                    Toast.LENGTH_SHORT
                ).show()
            }
            is TanBoardResourceWorker.EnqueueResult.Ignored -> {
                Toast.makeText(
                    context,
                    context.getString(R.string.tanboard_download_ignored_msg),
                    Toast.LENGTH_SHORT
                ).show()
            }
            is TanBoardResourceWorker.EnqueueResult.Failed -> {
                Toast.makeText(
                    context,
                    context.getString(R.string.tanboard_enqueue_failed_msg),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // Show ALL active, queued, retrying, failed, and paused WorkInfos (not just firstOrNull).
    val visibleProgressItems: List<TanBoardDownloadProgress> = remember(workInfos, pausedPackId) {
        workInfos
            .sortedWith(
                compareBy {
                    when (it.state) {
                        WorkInfo.State.RUNNING -> 0
                        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> 1
                        WorkInfo.State.FAILED -> 2
                        WorkInfo.State.CANCELLED -> 3
                        WorkInfo.State.SUCCEEDED -> 4
                    }
                }
            )
            .map { TanBoardResourceWorker.workInfoToProgress(it, pausedPackId) }
            .filter { it.status != TanBoardDownloadStatus.IDLE }
            .distinctBy { "${it.activePackId}:${it.status}" }
            .filterIndexed { index, item ->
                item.status != TanBoardDownloadStatus.COMPLETED || index == 0
            }
    }

    val statusSignature = remember(visibleProgressItems) {
        visibleProgressItems.joinToString("|") { "${it.activePackId}:${it.status}:${it.completedFiles}" }
    }

    var showDownloadAllConfirm by remember { mutableStateOf(false) }
    var packs by remember(manifest, activeVersion, statusSignature) {
        mutableStateOf(resourceManager.getPackSummaries())
    }
    var storage by remember(activeVersion, previousVersion, statusSignature, userBoardsCount) {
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

    if (showClearTempConfirm) {
        AlertDialog(
            onDismissRequest = { showClearTempConfirm = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.tanboard_clear_temp_confirm_title), color = TextPrimary) },
            text = {
                Text(
                    stringResource(R.string.tanboard_clear_temp_confirm_body),
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearTempConfirm = false
                        scope.launch {
                            isClearing = true
                            updatePausedPack(null)
                            val stopped = TanBoardResourceWorker.awaitAllStopped(context)
                            if (stopped) {
                                val stillActive = TanBoardResourceWorker.getActivePackIds(context)
                                resourceManager.clearResourceCacheSafely(
                                    includeInstalledPacks = false,
                                    activePackIds = stillActive
                                )
                                storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                packs = resourceManager.getPackSummaries()
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_cache_cleared_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tanboard_clear_wait_failed_msg),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            isClearing = false
                        }
                    },
                    modifier = Modifier.testTag("tanboard_confirm_clear_temp_btn")
                ) {
                    Text(stringResource(R.string.tanboard_clear_cache_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearTempConfirm = false }) {
                    Text(stringResource(R.string.tanboard_cancel_btn), color = TextSecondary)
                }
            }
        )
    }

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
                        enqueuePack(null, ExistingWorkPolicy.REPLACE)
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

        // Render ALL active/queued/retrying/paused/failed WorkInfos honestly
        items(visibleProgressItems, key = { "work_${it.activePackId}_${it.status.name}" }) { progress ->
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = when (progress.status) {
                    TanBoardDownloadStatus.FAILED,
                    TanBoardDownloadStatus.RETRYING,
                    TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> WarmAmber
                    TanBoardDownloadStatus.COMPLETED -> EmeraldGreen
                    else -> CyanAccent
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val statusText = when (progress.status) {
                        TanBoardDownloadStatus.QUEUED -> stringResource(R.string.tanboard_status_queued)
                        TanBoardDownloadStatus.CHECKING -> stringResource(R.string.tanboard_status_checking)
                        TanBoardDownloadStatus.WAITING_FOR_WIFI -> stringResource(R.string.tanboard_status_waiting_wifi)
                        TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> stringResource(R.string.tanboard_status_cellular_blocked)
                        TanBoardDownloadStatus.DOWNLOADING -> stringResource(
                            R.string.tanboard_status_downloading,
                            progress.completedFiles,
                            progress.totalFiles
                        )
                        TanBoardDownloadStatus.RETRYING -> stringResource(R.string.tanboard_status_retrying, progress.retryCount)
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            statusText,
                            fontSize = tanweerTextSize(13f),
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        progress.activePackId?.takeIf { it.isNotBlank() }?.let { pid ->
                            GlassPill(text = pid, color = CyanAccent, bgColor = CyanAccent.copy(alpha = 0.12f))
                        }
                    }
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
                                        val target = progress.activePackId ?: "all"
                                        updatePausedPack(target)
                                        TanBoardResourceWorker.pausePack(context, target)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_pause_btn")
                                ) {
                                    Text(stringResource(R.string.tanboard_pause_btn))
                                }
                                TextButton(
                                    onClick = {
                                        updatePausedPack(null)
                                        TanBoardResourceWorker.cancelAll(context)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_cancel_dl_btn")
                                ) {
                                    Text(stringResource(R.string.tanboard_cancel_download_btn), color = RubyRed)
                                }
                            }
                            TanBoardDownloadStatus.QUEUED,
                            TanBoardDownloadStatus.RETRYING,
                            TanBoardDownloadStatus.WAITING_FOR_WIFI -> {
                                TextButton(
                                    onClick = {
                                        updatePausedPack(null)
                                        TanBoardResourceWorker.cancelPack(context, progress.activePackId)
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
                                        enqueuePack(target, ExistingWorkPolicy.APPEND_OR_REPLACE)
                                    },
                                    enabled = !isClearing,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_resume_btn")
                                ) {
                                    Text(stringResource(R.string.tanboard_resume_btn))
                                }
                                TextButton(
                                    onClick = {
                                        updatePausedPack(null)
                                        TanBoardResourceWorker.cancelPack(context, progress.activePackId)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_cancel_dl_btn")
                                ) {
                                    Text(stringResource(R.string.tanboard_cancel_download_btn), color = RubyRed)
                                }
                            }
                            TanBoardDownloadStatus.FAILED,
                            TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED -> {
                                Button(
                                    onClick = { enqueuePack(progress.activePackId, ExistingWorkPolicy.APPEND_OR_REPLACE) },
                                    enabled = !isClearing,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("tanboard_retry_btn")
                                ) {
                                    Text(stringResource(R.string.tanboard_retry_btn))
                                }
                            }
                            else -> Unit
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
                    enabled = !isClearing,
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
                enabled = !isClearing,
                onDownload = { enqueuePack(pack.packId.id, ExistingWorkPolicy.KEEP) }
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

                    if (isClearing) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tanboard_clearing_status"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = CyanAccent
                            )
                            Text(
                                stringResource(R.string.tanboard_clearing_status),
                                fontSize = tanweerTextSize(12f),
                                color = CyanAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                if (TanBoardResourceWorker.hasActiveWork(context)) {
                                    showClearTempConfirm = true
                                } else {
                                    scope.launch {
                                        isClearing = true
                                        val stillActive = TanBoardResourceWorker.getActivePackIds(context)
                                        resourceManager.clearResourceCacheSafely(
                                            includeInstalledPacks = false,
                                            activePackIds = stillActive
                                        )
                                        storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                        packs = resourceManager.getPackSummaries()
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.tanboard_cache_cleared_toast),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        isClearing = false
                                    }
                                }
                            },
                            enabled = !isClearing,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("tanboard_clear_temp_btn")
                        ) {
                            Text(stringResource(R.string.tanboard_clear_cache_btn), fontSize = tanweerTextSize(11f))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    isClearing = true
                                    updatePausedPack(null)
                                    val stopped = TanBoardResourceWorker.awaitAllStopped(context)
                                    if (stopped) {
                                        resourceManager.clearResourceCacheSafely(includeInstalledPacks = true)
                                        storage = resourceManager.calculateStorageUsage(userBoardsCount)
                                        packs = resourceManager.getPackSummaries()
                                        Toast.makeText(context, context.getString(R.string.tanboard_cache_cleared_toast), Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, context.getString(R.string.tanboard_clear_wait_failed_msg), Toast.LENGTH_SHORT).show()
                                    }
                                    isClearing = false
                                }
                            },
                            enabled = !isClearing,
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
    enabled: Boolean = true,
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
                    enabled = enabled,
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
