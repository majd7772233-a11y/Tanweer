package com.magd.tanweer.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.ui.theme.*

/**
 * The global sync banner stays completely silent during background loading, refreshing, and success
 * so cached data stays front and center without distracting banners on every screen entry.
 * Only offline and error states remain visible for recovery.
 */
fun shouldShowSyncStatusBar(syncState: SyncState): Boolean = when (syncState) {
    is SyncState.OfflineCached,
    is SyncState.Error -> true
    is SyncState.Idle,
    is SyncState.Loading,
    is SyncState.Refreshing,
    is SyncState.Success -> false
}

@Composable
fun SyncStatusBar(
    syncState: SyncState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenConnectionHelp: (() -> Unit)? = null
) {
    val isBusy = syncState.isBusy()

    val infiniteTransition = rememberInfiniteTransition(label = "syncRotation")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )

    AnimatedVisibility(
        // Background/entry Loading and steady Success are silent. Only an explicit
        // Refreshing state is transient; actionable offline/error states stay visible.
        visible = shouldShowSyncStatusBar(syncState),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier.fillMaxWidth()
    ) {
        val (bgColor, borderColor, textColor, icon, labelText) = when (syncState) {
            is SyncState.Loading, is SyncState.Refreshing -> {
                Quintet(
                    Color(0x2200E5FF),
                    CyanAccent.copy(alpha = 0.5f),
                    CyanAccent,
                    Icons.Default.Refresh,
                    stringResource(R.string.sync_bar_syncing)
                )
            }
            is SyncState.OfflineCached -> {
                val timeStr = formatRelativeTime(syncState.lastSyncedAt)
                Quintet(
                    Color(0x22FFB300),
                    WarmAmber.copy(alpha = 0.6f),
                    WarmAmber,
                    Icons.Default.CloudOff,
                    stringResource(R.string.sync_bar_offline, timeStr)
                )
            }
            is SyncState.Error -> {
                Quintet(
                    Color(0x22FF3366),
                    RubyRed.copy(alpha = 0.6f),
                    RubyRed,
                    Icons.Default.Warning,
                    if (syncState.isOffline) stringResource(R.string.sync_bar_error_offline) else syncState.message
                )
            }
            is SyncState.Success -> {
                val timeStr = formatRelativeTime(syncState.lastSyncedAt)
                Quintet(
                    Color(0x1800E676),
                    EmeraldGreen.copy(alpha = 0.4f),
                    EmeraldGreen,
                    Icons.Default.Done,
                    stringResource(R.string.sync_bar_success, timeStr)
                )
            }
            is SyncState.Idle -> {
                Quintet(
                    GlassSurface,
                    GlassBorderSubtle,
                    TextSecondary,
                    Icons.Default.Refresh,
                    stringResource(R.string.sync_bar_idle)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = textColor,
                        modifier = Modifier
                            .size(16.dp)
                            .then(if (isBusy) Modifier.rotate(rotation) else Modifier)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = labelText,
                        color = textColor,
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if ((syncState is SyncState.Error || syncState is SyncState.OfflineCached) && onOpenConnectionHelp != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(CyanGlow)
                                .border(1.dp, CyanAccent.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable { onOpenConnectionHelp() }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .testTag("sync_status_connection_help_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.NetworkCheck,
                                contentDescription = stringResource(R.string.conn_help_banner_chip),
                                tint = CyanAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.conn_help_banner_chip),
                                color = CyanAccent,
                                fontSize = tanweerTextSize(10f),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Refresh Action Button
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !isBusy) { onRefresh() }
                            .padding(6.dp)
                            .testTag("sync_status_refresh_btn"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.sync_bar_refresh_cd),
                            tint = if (isBusy) textColor.copy(alpha = 0.4f) else textColor,
                            modifier = Modifier
                                .size(15.dp)
                                .then(if (isBusy) Modifier.rotate(rotation) else Modifier)
                        )
                    }
                }
            }
        }
    }
}


@Composable
fun PendingSyncEmptyState(
    dataLabel: String,
    syncState: SyncState,
    modifier: Modifier = Modifier
) {
    if (syncState is SyncState.Success) return

    val accent = when (syncState) {
        is SyncState.Error -> RubyRed
        is SyncState.OfflineCached -> WarmAmber
        else -> CyanAccent
    }
    val message = when (syncState) {
        is SyncState.Loading, is SyncState.Refreshing ->
            stringResource(R.string.sync_pending_loading, dataLabel)
        is SyncState.OfflineCached ->
            stringResource(R.string.sync_pending_offline, dataLabel)
        is SyncState.Error ->
            stringResource(R.string.sync_pending_error, dataLabel)
        is SyncState.Idle ->
            stringResource(R.string.sync_pending_idle, dataLabel)
        is SyncState.Success -> return
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(GlassSurface)
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (syncState.isBusy()) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = accent
                )
            } else {
                Icon(
                    imageVector = if (syncState is SyncState.Error) Icons.Default.Warning else Icons.Default.CloudOff,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = message,
                color = TextSecondary,
                fontSize = tanweerTextSize(11f),
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * Resolves several source sync states into one truthful screen-level status.
 * A failed source is never hidden by another source completing successfully.
 */
fun aggregateSyncStates(states: List<SyncState>): SyncState {
    if (states.isEmpty()) return SyncState.Idle

    states.filterIsInstance<SyncState.Error>().firstOrNull()?.let { return it }
    if (states.any { it is SyncState.Loading }) return SyncState.Loading
    if (states.any { it is SyncState.Refreshing }) return SyncState.Refreshing

    states.filterIsInstance<SyncState.OfflineCached>()
        .minByOrNull { it.lastSyncedAt }
        ?.let { return it }

    if (states.all { it is SyncState.Success }) {
        val oldestIncludedSync = states.filterIsInstance<SyncState.Success>().minOfOrNull { it.lastSyncedAt }
        return SyncState.Success(oldestIncludedSync ?: System.currentTimeMillis())
    }

    return SyncState.Idle
}
private data class Quintet<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E
)

fun formatRelativeTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    val seconds = diff / 1000
    val minutes = seconds / 60
    val hours = minutes / 60

    return when {
        diff < 0 -> com.magd.tanweer.util.AppLocaleManager.str(R.string.sync_time_now, "الآن")
        seconds < 60 -> com.magd.tanweer.util.AppLocaleManager.str(R.string.sync_time_moments, "منذ لحظات")
        minutes < 60 -> com.magd.tanweer.util.AppLocaleManager.str(R.string.sync_time_minutes, "منذ $minutes دقيقة", minutes)
        hours < 24 -> com.magd.tanweer.util.AppLocaleManager.str(R.string.sync_time_hours, "منذ $hours ساعة", hours)
        else -> com.magd.tanweer.util.AppLocaleManager.str(R.string.sync_time_days_plus, "منذ أكثر من يوم")
    }
}
