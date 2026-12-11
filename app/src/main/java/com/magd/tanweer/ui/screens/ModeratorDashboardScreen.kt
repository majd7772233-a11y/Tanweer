package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.CommunityDecisionItem
import com.magd.tanweer.data.model.ContentCorrectionItem
import com.magd.tanweer.data.model.GroupMemberItem
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*

@Composable
fun ModeratorDashboardScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId.orEmpty() }
    val dashboardData by viewModel.moderatorDashboard.collectAsStateWithLifecycle()
    val dashboardError by viewModel.moderatorDashboardError.collectAsStateWithLifecycle()
    val isDashboardLoading by viewModel.isModeratorDashboardLoading.collectAsStateWithLifecycle()
    val groupCorrections by viewModel.groupCorrections.collectAsStateWithLifecycle()
    val groupCorrectionsSnapshotGroupId by viewModel.groupCorrectionsSnapshotGroupId.collectAsStateWithLifecycle()
    val hasGroupCorrectionsSnapshot = isSnapshotForScope(groupCorrectionsSnapshotGroupId, activeGroupId)
    val scopedGroupCorrections = itemsForSnapshotScope(groupCorrections, groupCorrectionsSnapshotGroupId, activeGroupId)
    val groupCorrectionsError by viewModel.groupCorrectionsError.collectAsStateWithLifecycle()
    val isGroupCorrectionsLoading by viewModel.isGroupCorrectionsLoading.collectAsStateWithLifecycle()
    val communityDecisions by viewModel.communityDecisions.collectAsStateWithLifecycle()
    val communityDecisionsSnapshotGroupId by viewModel.communityDecisionsSnapshotGroupId.collectAsStateWithLifecycle()
    val hasCommunityDecisionsSnapshot = isSnapshotForScope(communityDecisionsSnapshotGroupId, activeGroupId)
    val scopedCommunityDecisions = itemsForSnapshotScope(communityDecisions, communityDecisionsSnapshotGroupId, activeGroupId)
    val communityDecisionsError by viewModel.communityDecisionsError.collectAsStateWithLifecycle()
    val isCommunityDecisionsLoading by viewModel.isCommunityDecisionsLoading.collectAsStateWithLifecycle()
    val groupMembers by viewModel.groupMembersState.collectAsStateWithLifecycle()
    val groupMembersSnapshotGroupId by viewModel.groupMembersSnapshotGroupId.collectAsStateWithLifecycle()
    val hasGroupMembersSnapshot = isSnapshotForScope(groupMembersSnapshotGroupId, activeGroupId)
    val groupMembersError by viewModel.groupMembersError.collectAsStateWithLifecycle()
    val isGroupMembersLoading by viewModel.isGroupMembersLoading.collectAsStateWithLifecycle()

    var selectedSection by rememberSaveable { mutableIntStateOf(0) } // 0: Corrections, 1: Decisions & Schedule Proposals, 2: Members
    var decisionFilter by rememberSaveable { mutableStateOf("ALL") } // "ALL", "SCHEDULE", "COMMUNITY"

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
    ) {
        // Moderator Header Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = WarmAmber.copy(alpha = 0.6f)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(listOf(WarmAmber.copy(alpha = 0.25f), CyanAccent.copy(alpha = 0.25f)))
                                    )
                                    .border(1.5.dp, WarmAmber, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("🛡️", fontSize = tanweerTextSize(26f))
                            }
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.mod_title),
                                        fontSize = tanweerTextSize(17f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    GlassPill(
                                        text = stringResource(R.string.mod_badge),
                                        color = WarmAmber,
                                        bgColor = WarmAmber.copy(alpha = 0.15f)
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.mod_subtitle),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                viewModel.loadModeratorDashboard()
                                viewModel.loadGroupCorrections(activeGroupId)
                                viewModel.loadCommunityDecisions(activeGroupId)
                                viewModel.loadGroupMembers(activeGroupId)
                            },
                            enabled = !(isDashboardLoading || isGroupCorrectionsLoading || isCommunityDecisionsLoading || isGroupMembersLoading),
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(GlassSurface)
                        ) {
                            if (isDashboardLoading || isGroupCorrectionsLoading || isCommunityDecisionsLoading || isGroupMembersLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.mod_refresh_cd), tint = CyanAccent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Summary Stats Row
                    val stats = dashboardData?.stats
                    val isDashboardSnapshotForActiveGroup = isSnapshotForScope(dashboardData?.groupId, activeGroupId)
                    // Corrections are counted from the validated list snapshot for the group currently displayed.
                    val pendingCorrectionsCount = if (hasGroupCorrectionsSnapshot && groupCorrectionsError.isNullOrBlank() && !isGroupCorrectionsLoading) {
                        scopedGroupCorrections.count { it.status == "PENDING" }
                    } else null
                    // Default-group dashboard statistics must not be reused for another selected group.
                    val activeGroupMembersCount = when {
                        isDashboardSnapshotForActiveGroup && stats != null -> stats.totalMembers
                        hasGroupMembersSnapshot && groupMembers?.success == true ->
                            groupMembers?.members?.count { it.status.equals("ACTIVE", ignoreCase = true) }
                        else -> null
                    }
                    // Schedule proposals already exist as unified community decisions.
                    // Count each record once instead of counting both backing tables.
                    val totalDecisionsAndProposals = scopedCommunityDecisions.count { it.status == "PENDING" }
                    if (dashboardData != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TeacherStatCard(
                                title = stringResource(R.string.mod_stat_pending_corrections),
                                count = formatVerifiedCount(pendingCorrectionsCount, pendingCorrectionsCount != null),
                                icon = "✍️",
                                color = WarmAmber,
                                modifier = Modifier.weight(1f)
                            )
                            TeacherStatCard(
                                title = stringResource(R.string.mod_stat_decisions_schedule),
                                count = if (hasCommunityDecisionsSnapshot && communityDecisionsError.isNullOrBlank() && !isCommunityDecisionsLoading) "$totalDecisionsAndProposals" else "—",
                                icon = "🗳️",
                                color = EmeraldGreen,
                                modifier = Modifier.weight(1f)
                            )
                            TeacherStatCard(
                                title = stringResource(R.string.mod_stat_members),
                                count = formatVerifiedCount(activeGroupMembersCount, activeGroupMembersCount != null && groupMembersError.isNullOrBlank() && !isGroupMembersLoading),
                                icon = "👥",
                                color = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        if (dashboardData == null && isDashboardLoading) {
            item { GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) { Text(stringResource(R.string.mod_loading_dashboard), color = TextSecondary, modifier = Modifier.padding(12.dp)) } }
        }
        if (!dashboardError.isNullOrBlank()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.mod_error_dashboard), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(dashboardError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        GlassButton(text = stringResource(R.string.common_retry), color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadModeratorDashboard() })
                    }
                }
            }
        }
        if (!groupCorrectionsError.isNullOrBlank()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.mod_error_corrections), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(groupCorrectionsError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        GlassButton(text = stringResource(R.string.mod_retry_corrections), color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadGroupCorrections(activeGroupId) })
                    }
                }
            }
        }
        if (!communityDecisionsError.isNullOrBlank()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.mod_error_decisions), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(communityDecisionsError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        GlassButton(text = stringResource(R.string.mod_retry_decisions), color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadCommunityDecisions(activeGroupId) })
                    }
                }
            }
        }

        if (isGroupMembersLoading && groupMembers == null) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                        Text(stringResource(R.string.mod_loading_members), color = TextSecondary)
                    }
                }
            }
        }
        if (!groupMembersError.isNullOrBlank()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.mod_error_members), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(groupMembersError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        GlassButton(text = stringResource(R.string.mod_retry_members), color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadGroupMembers(activeGroupId) })
                    }
                }
            }
        }

        // Section Tabs
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GlassSurface)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    stringResource(R.string.mod_tab_corrections),
                    stringResource(R.string.mod_tab_decisions),
                    stringResource(R.string.mod_tab_members)
                ).forEachIndexed { index, title ->
                    val isSelected = selectedSection == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) WarmAmber else Color.Transparent)
                            .clickable { selectedSection = index }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = title,
                            fontSize = tanweerTextSize(12f),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) TextOnAccent else TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Section Content
        when (selectedSection) {
            0 -> {
                // Corrections Queue
                val pending = scopedGroupCorrections.filter { it.status == "PENDING" }
                if (pending.isEmpty() && !hasGroupCorrectionsSnapshot) {
                    item {
                        PendingSyncEmptyState(
                            dataLabel = stringResource(R.string.mod_pending_sync_corrections_label),
                            syncState = when {
                                isGroupCorrectionsLoading -> com.magd.tanweer.data.model.SyncState.Loading
                                !groupCorrectionsError.isNullOrBlank() -> com.magd.tanweer.data.model.SyncState.Error(groupCorrectionsError ?: stringResource(R.string.mod_sync_err_corrections), false)
                                else -> com.magd.tanweer.data.model.SyncState.Idle
                            }
                        )
                    }
                } else if (pending.isEmpty() && groupCorrectionsError.isNullOrBlank()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("✨", fontSize = tanweerTextSize(32f))
                                Text(
                                    text = stringResource(R.string.mod_empty_corrections_title),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.mod_empty_corrections_desc),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(pending) { corr ->
                        CorrectionItemCard(
                            corr = corr,
                            onApprove = {
                                viewModel.approveCorrection(corr.id) { success, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onReject = {
                                viewModel.rejectCorrection(corr.id) { success, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                }
            }

            1 -> {
                // One authoritative list: schedule proposals are filtered from community_decisions.
                val decisions = scopedCommunityDecisions
                val scheduleDecisions = decisions.filter {
                    it.requestType == "SCHEDULE" || it.requestType == "SCHEDULE_CHANGE"
                }
                val communityOnlyDecisions = decisions.filterNot {
                    it.requestType == "SCHEDULE" || it.requestType == "SCHEDULE_CHANGE"
                }
                val showSchedule = decisionFilter == "ALL" || decisionFilter == "SCHEDULE"
                val showCommunity = decisionFilter == "ALL" || decisionFilter == "COMMUNITY"

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            Triple("ALL", stringResource(R.string.mod_filter_all), decisions.size),
                            Triple("SCHEDULE", stringResource(R.string.mod_filter_schedule), scheduleDecisions.size),
                            Triple("COMMUNITY", stringResource(R.string.mod_filter_community), communityOnlyDecisions.size)
                        ).forEach { (key, label, count) ->
                            val isSel = decisionFilter == key
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (isSel) EmeraldGreen.copy(alpha = 0.25f) else GlassSurface)
                                    .border(1.dp, if (isSel) EmeraldGreen else GlassBorderSubtle, RoundedCornerShape(20.dp))
                                    .clickable { decisionFilter = key }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "$label ($count)",
                                    fontSize = tanweerTextSize(11f),
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSel) EmeraldGreen else TextSecondary
                                )
                            }
                        }
                    }
                }

                val visibleCount = when (decisionFilter) {
                    "SCHEDULE" -> scheduleDecisions.size
                    "COMMUNITY" -> communityOnlyDecisions.size
                    else -> decisions.size
                }

                if (visibleCount == 0 && !hasCommunityDecisionsSnapshot) {
                    item {
                        PendingSyncEmptyState(
                            dataLabel = stringResource(R.string.mod_pending_sync_decisions_label),
                            syncState = when {
                                isCommunityDecisionsLoading -> com.magd.tanweer.data.model.SyncState.Loading
                                !communityDecisionsError.isNullOrBlank() -> com.magd.tanweer.data.model.SyncState.Error(communityDecisionsError ?: stringResource(R.string.mod_sync_err_decisions), false)
                                else -> com.magd.tanweer.data.model.SyncState.Idle
                            }
                        )
                    }
                } else if (visibleCount == 0 && communityDecisionsError.isNullOrBlank()) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("🗳️", fontSize = tanweerTextSize(32f))
                                Text(
                                    text = stringResource(R.string.mod_empty_decisions_title),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.mod_empty_decisions_desc),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    if (showSchedule && scheduleDecisions.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.mod_section_schedule_decisions, scheduleDecisions.size),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = CyanAccent,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        items(scheduleDecisions, key = { it.id }) { decision ->
                            CommunityDecisionModeratorCard(
                                decision = decision,
                                onVote = { choice ->
                                    viewModel.voteCommunityDecision(decision.id, choice) { _, msg ->
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }

                    if (showCommunity && communityOnlyDecisions.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.mod_section_community_decisions, communityOnlyDecisions.size),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = EmeraldGreen,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        items(communityOnlyDecisions, key = { it.id }) { decision ->
                            CommunityDecisionModeratorCard(
                                decision = decision,
                                onVote = { choice ->
                                    viewModel.voteCommunityDecision(decision.id, choice) { _, msg ->
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            2 -> {
                // Group Members Management Shortcut
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = MidnightSurface,
                        onClick = { viewModel.openGroupsFromModeratorDashboard() }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("👥", fontSize = tanweerTextSize(24f))
                                Column {
                                    Text(
                                        text = stringResource(R.string.mod_members_shortcut_title),
                                        fontSize = tanweerTextSize(14f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = stringResource(R.string.mod_members_shortcut_desc),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary
                                    )
                                }
                            }
                            Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = CyanAccent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CorrectionItemCard(
    corr: ContentCorrectionItem,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = WarmAmber.copy(alpha = 0.4f)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("✍️", fontSize = tanweerTextSize(18f))
                    Text(
                        text = stringResource(R.string.mod_corr_title, corr.fieldName),
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = WarmAmber
                    )
                }
                GlassPill(
                    text = stringResource(R.string.mod_corr_status_pending),
                    color = WarmAmber,
                    bgColor = WarmAmber.copy(alpha = 0.15f)
                )
            }

            if (!corr.contentTitle.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.mod_corr_lesson, corr.contentTitle),
                    fontSize = tanweerTextSize(12f),
                    fontWeight = FontWeight.SemiBold,
                    color = CyanAccent
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MidnightBackground.copy(alpha = 0.7f))
                    .padding(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.mod_corr_proposed_label),
                        fontSize = tanweerTextSize(11f),
                        color = TextMuted
                    )
                    Text(
                        text = corr.proposedValue,
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.mod_corr_reason, corr.reason),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.mod_corr_by, corr.authorName ?: stringResource(R.string.mod_corr_default_author)),
                    fontSize = tanweerTextSize(11f),
                    color = TextMuted
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassOutlinedButton(
                        text = stringResource(R.string.mod_corr_reject_btn),
                        borderColor = RubyRed,
                        textColor = RubyRed,
                        onClick = onReject,
                        modifier = Modifier.height(34.dp)
                    )
                    GlassButton(
                        text = stringResource(R.string.mod_corr_approve_btn),
                        color = EmeraldGreen,
                        textColor = TextOnAccent,
                        onClick = onApprove,
                        modifier = Modifier.height(34.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CommunityDecisionModeratorCard(
    decision: CommunityDecisionItem,
    onVote: (Int) -> Unit
) {
    val reqTypeLabel = when (decision.requestType) {
        "DELETION", "CONTENT_DELETION" -> stringResource(R.string.mod_dec_type_deletion)
        "CORRECTION" -> stringResource(R.string.mod_dec_type_correction)
        "SCHEDULE", "SCHEDULE_CHANGE" -> stringResource(R.string.mod_dec_type_schedule)
        else -> stringResource(R.string.mod_dec_type_general)
    }

    val totalVotes = decision.votesFor + decision.votesAgainst
    val calculatedThreshold = kotlin.math.ceil(
        (decision.totalEligibleVoters * decision.thresholdPercent) / 100.0
    ).toInt()
    // Keep the UI identical to the server quorum rule: at least two approvals
    // whenever more than one eligible voter exists.
    val requiredVotes = if (decision.totalEligibleVoters > 1) {
        maxOf(2, calculatedThreshold)
    } else {
        1
    }
    val progress = if (requiredVotes > 0) (decision.votesFor.toFloat() / requiredVotes.toFloat()).coerceIn(0f, 1f) else 0f

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = if (decision.status == "APPLIED" || decision.status == "APPROVED") EmeraldGreen.copy(alpha = 0.5f) else GlassBorder
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = reqTypeLabel,
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = WarmAmber
                )
                val statusColor = when (decision.status) {
                    "APPLIED", "APPROVED" -> EmeraldGreen
                    "REJECTED" -> RubyRed
                    "EXPIRED" -> TextMuted
                    else -> WarmAmber
                }
                val statusText = when (decision.status) {
                    "APPLIED" -> stringResource(R.string.mod_dec_status_applied)
                    "APPROVED" -> stringResource(R.string.mod_dec_status_approved)
                    "REJECTED" -> stringResource(R.string.mod_dec_status_rejected)
                    "EXPIRED" -> stringResource(R.string.mod_dec_status_expired)
                    else -> stringResource(R.string.mod_dec_status_pending)
                }
                GlassPill(text = statusText, color = statusColor, bgColor = statusColor.copy(alpha = 0.15f))
            }

            Text(
                text = decision.title,
                fontSize = tanweerTextSize(13f),
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )

            if (!decision.description.isNullOrBlank()) {
                Text(
                    text = decision.description,
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(15f)
                )
            }

            // Unified voting totals and quorum progress
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.mod_dec_votes_for, decision.votesFor),
                        fontSize = tanweerTextSize(10f),
                        color = EmeraldGreen,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.mod_dec_votes_against, decision.votesAgainst),
                        fontSize = tanweerTextSize(10f),
                        color = RubyRed,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.mod_dec_votes_total, totalVotes, decision.totalEligibleVoters),
                        fontSize = tanweerTextSize(10f),
                        color = TextMuted
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.mod_dec_quorum_required, requiredVotes),
                        fontSize = tanweerTextSize(10f),
                        color = CyanAccent
                    )
                    Text(
                        text = stringResource(R.string.mod_dec_quorum_percent, (progress * 100).toInt()),
                        fontSize = tanweerTextSize(10f),
                        color = TextMuted
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = if (progress >= 1f) EmeraldGreen else CyanAccent,
                    trackColor = GlassSurface
                )
            }

            if (decision.status == "PENDING") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassButton(
                        text = stringResource(R.string.mod_dec_vote_for_btn, decision.votesFor),
                        color = if (decision.myVote == 1) EmeraldGreen else GlassSurface,
                        textColor = if (decision.myVote == 1) TextOnAccent else EmeraldGreen,
                        onClick = { onVote(1) },
                        modifier = Modifier.weight(1f).height(36.dp)
                    )
                    GlassOutlinedButton(
                        text = stringResource(R.string.mod_dec_vote_against_btn, decision.votesAgainst),
                        borderColor = if (decision.myVote == 0) RubyRed else GlassBorder,
                        textColor = if (decision.myVote == 0) RubyRed else TextSecondary,
                        onClick = { onVote(0) },
                        modifier = Modifier.weight(1f).height(36.dp)
                    )
                }
            }
        }
    }
}
