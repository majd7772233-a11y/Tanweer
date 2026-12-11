package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.IssueCommentItem
import com.magd.tanweer.data.model.IssueItem
import com.magd.tanweer.data.model.SubjectItem
import com.magd.tanweer.data.repository.SyncResult
import com.magd.tanweer.R
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.IssueFilter
import com.magd.tanweer.util.IssueStatus
import com.magd.tanweer.util.IssueStatusPolicy
import com.magd.tanweer.util.IssueOwnershipPolicy


private val IssueFilter.icon: String
    get() = when (this) {
        IssueFilter.ALL -> "📋"
        IssueFilter.DISCUSSING -> "💬"
        IssueFilter.SOLVED -> "✅"
        IssueFilter.CLOSED -> "🔒"
    }

@Composable
fun IssuesScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()

    val issues by viewModel.repository.getIssues(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val issuesSyncState by viewModel.issuesSyncState.collectAsStateWithLifecycle()
    val scopedIssuesSyncState = syncStateForScope(issuesSyncState, groupSyncScopeIds[GroupSyncSource.ISSUES], activeGroupId)
    val hasIssuesSnapshot = issues.isNotEmpty() || hasAuthoritativeSnapshot(scopedIssuesSyncState)

    val gradeSubjects = remember(currentUser?.gradeId) {
        viewModel.getSubjectsForCurrentGrade()
    }

    var selectedIssueId by remember { mutableStateOf<String?>(null) }
    var selectedFilter by remember { mutableStateOf(IssueFilter.ALL) }
    val issueFilterListState = rememberLazyListState()
    var isAddModalOpen by remember { mutableStateOf(false) }

    LaunchedEffect(activeGroupId) {
        if (activeGroupId.isNotBlank()) {
            viewModel.syncIssues(activeGroupId, isRefresh = false)
        }
    }

    // If an issue is selected, show Issue Details screen
    if (selectedIssueId != null) {
        IssueDetailView(
            issueId = selectedIssueId!!,
            viewModel = viewModel,
            onBack = { selectedIssueId = null }
        )
        return
    }

    val filteredIssues = remember(issues, selectedFilter) {
        issues.filter { IssueStatusPolicy.matches(selectedFilter, it.status) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.issue_screen_title),
                            fontSize = tanweerTextSize(20f),
                            fontWeight = FontWeight.Black,
                            color = CyanAccent
                        )
                        Text(
                            text = if (hasIssuesSnapshot) {
                                stringResource(R.string.issue_screen_subtitle_count, issues.size)
                            } else {
                                stringResource(R.string.issue_screen_subtitle_checking)
                            },
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary
                        )
                    }
                    GlassButton(
                        text = stringResource(R.string.issue_screen_ask_btn),
                        icon = Icons.Default.Add,
                        onClick = { isAddModalOpen = true },
                        modifier = Modifier.height(40.dp)
                    )
                }
            }

            // Filters
            item {
                HorizontalFilterStrip(
                    state = issueFilterListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MidnightSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(14.dp)),
                    edgeColor = MidnightSurface,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    itemSpacing = 6.dp
                ) {
                    items(IssueFilter.values()) { filter ->
                        val isSelected = selectedFilter == filter
                        GlassFilterChip(
                            selected = isSelected,
                            onClick = { selectedFilter = filter },
                            modifier = Modifier,
                            containerColor = Color.Transparent,
                            selectedContainerColor = CyanGlow,
                            labelColor = TextPrimary,
                            selectedLabelColor = CyanAccent
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = filter.icon,
                                    modifier = Modifier.clearAndSetSemantics {},
                                    fontSize = tanweerTextSize(12f)
                                )
                                Text(
                                    text = stringResource(filter.labelRes),
                                    fontSize = tanweerTextSize(12f),
                                    color = if (isSelected) CyanAccent else TextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                                if (isSelected) {
                                    Text(
                                        text = "✓",
                                        modifier = Modifier.clearAndSetSemantics {},
                                        fontSize = tanweerTextSize(12f),
                                        color = CyanAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (filteredIssues.isEmpty()) {
                item {
                    if (hasIssuesSnapshot) {
                        EmptyStateGlass(
                            title = stringResource(
                                if (issues.isEmpty()) R.string.issue_screen_empty_title
                                else R.string.issue_screen_filter_empty_title
                            ),
                            subtitle = stringResource(R.string.issue_screen_empty_subtitle),
                            icon = "❓",
                            actionButtonText = stringResource(
                                if (issues.isEmpty()) R.string.issue_screen_empty_cta
                                else R.string.issue_screen_show_all_cta
                            ),
                            onActionClick = {
                                if (issues.isEmpty()) isAddModalOpen = true else selectedFilter = IssueFilter.ALL
                            }
                        )
                    } else {
                        PendingSyncEmptyState(
                            dataLabel = stringResource(R.string.issue_screen_pending_label),
                            syncState = scopedIssuesSyncState
                        )
                    }
                }
            } else {
                items(filteredIssues, key = { it.id }) { issue ->
                    IssueListItemCard(
                        issue = issue,
                        currentUserId = currentUser?.id.orEmpty(),
                        onClick = { selectedIssueId = issue.id }
                    )
                }
            }
        }

        if (isAddModalOpen) {
            AddIssueDialog(
                subjects = gradeSubjects,
                onDismiss = { isAddModalOpen = false },
                onAdd = { title, desc, subjId ->
                    viewModel.addIssue(
                        title = title,
                        description = desc,
                        subjectId = subjId
                    ) { res ->
                        if (res.isSuccess) {
                            val outcome = res.getOrNull()
                            val msg = outcome?.message ?: context.getString(R.string.issue_add_success_toast)
                            Toast.makeText(context, msg, if (outcome?.isSynced == true) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(context, res.exceptionOrNull()?.message ?: context.getString(R.string.issue_add_failed_toast), Toast.LENGTH_LONG).show()
                        }
                    }
                    isAddModalOpen = false
                }
            )
        }
    }
}

@Composable
fun IssueListItemCard(
    issue: IssueItem,
    currentUserId: String = "",
    onClick: () -> Unit
) {
    val status = IssueStatusPolicy.fromApiValue(issue.status)
    val borderColor = if (status.isResolved) EmeraldGreen.copy(alpha = 0.5f) else GlassBorderSubtle

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        borderColor = borderColor,
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val statusColor = when (status) {
                        IssueStatus.OPEN -> CyanAccent
                        IssueStatus.IN_DISCUSSION -> WarmAmber
                        IssueStatus.SOLVED, IssueStatus.VERIFIED -> EmeraldGreen
                        IssueStatus.CLOSED -> TextMuted
                        IssueStatus.UNKNOWN -> TextSecondary
                    }
                    val statusText = stringResource(status.labelRes)

                    GlassPill(
                        text = statusText,
                        color = statusColor,
                        bgColor = statusColor.copy(alpha = 0.15f)
                    )

                    if (!issue.subjectName.isNullOrBlank()) {
                        Text(
                            text = "${issue.subjectIcon ?: "📚"} ${issue.subjectName}",
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary,
                            maxLines = 2,
                            softWrap = true
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (issue.commentsCount > 0) CyanGlow else MidnightSurface)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = stringResource(R.string.issue_card_answers_count, issue.commentsCount),
                        fontSize = tanweerTextSize(11f),
                        fontWeight = FontWeight.Bold,
                        color = if (issue.commentsCount > 0) CyanAccent else TextMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = issue.title,
                fontSize = tanweerTextSize(15f),
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )

            if (!issue.description.isNullOrBlank()) {
                Text(
                    text = issue.description,
                    fontSize = tanweerTextSize(13f),
                    color = TextSecondary,
                    maxLines = 2,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (issue.syncStatus != "SYNCED") {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = when (issue.syncStatus) {
                        "DELETE_REJECTED" -> stringResource(R.string.issue_delete_rejected_restored)
                        "FAILED" -> stringResource(R.string.issue_saved_locally_only)
                        else -> stringResource(R.string.issue_syncing_status)
                    },
                    fontSize = tanweerTextSize(10f),
                    color = if (issue.syncStatus in setOf("FAILED", "DELETE_REJECTED")) Color(0xFFFF8A80) else CyanAccent
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (IssueOwnershipPolicy.isOwner(issue.createdByUserId, currentUserId)) {
                        stringResource(R.string.issue_asked_by_you)
                    } else {
                        stringResource(R.string.issue_asked_by, issue.authorName)
                    },
                    color = TextSecondary
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.issue_card_view_answers),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                    Icon(
                        Icons.Default.ChevronLeft,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun IssueDetailView(
    issueId: String,
    viewModel: TanweerViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    var detailsSyncState by remember(issueId) { mutableStateOf(IssueDetailsSyncState.LOADING) }
    var detailsSyncMessage by remember(issueId) { mutableStateOf<String?>(null) }
    var detailsRetryNonce by remember(issueId) { mutableIntStateOf(0) }
    LaunchedEffect(issueId, detailsRetryNonce) {
        detailsSyncState = IssueDetailsSyncState.LOADING
        detailsSyncMessage = null
        val result = viewModel.refreshIssueDetails(issueId)
        detailsSyncState = IssueDetailsPresentationPolicy.stateFor(result)
        detailsSyncMessage = when (result) {
            is SyncResult.Success -> null
            is SyncResult.Offline -> result.reason
            is SyncResult.Error -> result.message
        }
    }

    val issue by viewModel.repository.getIssue(issueId)
        .collectAsStateWithLifecycle(initialValue = null)

    val comments by viewModel.repository.getIssueComments(issueId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val detailsPresentation = IssueDetailsPresentationPolicy.resolve(detailsSyncState, comments.isNotEmpty())
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val currentRole = currentUser?.role?.trim()?.uppercase().orEmpty()
    var isApprovedGroupTeacher by remember(issueId) { mutableStateOf(false) }

    LaunchedEffect(issue?.groupId, currentUser?.id, currentRole) {
        isApprovedGroupTeacher = false
        val groupId = issue?.groupId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val userId = currentUser?.id ?: return@LaunchedEffect
        val hasGlobalApproval = currentRole in setOf(
            "TEACHER", "VERIFIED_TEACHER", "ADMIN", "ADMINISTRATOR", "SYSTEM_OWNER", "OWNER"
        )
        val isIssueAuthor = IssueOwnershipPolicy.isOwner(issue?.createdByUserId, userId)
        if (hasGlobalApproval || isIssueAuthor) return@LaunchedEffect

        viewModel.repository.getGroupMembers(groupId).onSuccess { response ->
            isApprovedGroupTeacher = response.members.any { member ->
                member.userId == userId &&
                    member.status.equals("ACTIVE", ignoreCase = true) &&
                    member.memberRole.equals("TEACHER", ignoreCase = true)
            }
        }
    }

    val canApproveBestAnswer =
        IssueOwnershipPolicy.isOwner(issue?.createdByUserId, currentUser?.id) ||
            isApprovedGroupTeacher ||
            currentRole in setOf("TEACHER", "VERIFIED_TEACHER", "ADMIN", "ADMINISTRATOR", "SYSTEM_OWNER", "OWNER")
    val context = LocalContext.current
    val canDeleteIssue = IssueOwnershipPolicy.isOwner(issue?.createdByUserId, currentUser?.id)
    var showDeleteConfirmation by remember(issueId) { mutableStateOf(false) }
    var replyText by remember(issueId) { mutableStateOf("") }

    val bestComment = remember(comments) {
        comments.find { it.isBestAnswer }
    }
    val otherComments = remember(comments) {
        comments.filter { !it.isBestAnswer }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            // Top App Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.issue_detail_back_cd),
                            tint = CyanAccent
                        )
                    }
                    Text(
                        text = stringResource(R.string.issue_detail_title),
                        fontSize = tanweerTextSize(18f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                }

                if (canDeleteIssue) {
                    IconButton(onClick = { showDeleteConfirmation = true }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.issue_delete_action), tint = RubyRed)
                    }
                }
                issue?.let { iss ->
                    val status = IssueStatusPolicy.fromApiValue(iss.status)
                    val statusColor = when (status) {
                        IssueStatus.OPEN -> CyanAccent
                        IssueStatus.IN_DISCUSSION -> WarmAmber
                        IssueStatus.SOLVED, IssueStatus.VERIFIED -> EmeraldGreen
                        IssueStatus.CLOSED -> TextMuted
                        IssueStatus.UNKNOWN -> TextSecondary
                    }
                    GlassPill(
                        text = stringResource(status.labelRes),
                        color = statusColor,
                        bgColor = statusColor.copy(alpha = 0.15f)
                    )
                }
            }

            // Scrollable Content
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Issue Question Card
                item {
                    if (issue != null) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = MidnightSurface,
                            borderColor = CyanGlow
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (!issue!!.subjectName.isNullOrBlank()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.padding(bottom = 6.dp)
                                    ) {
                                        Text(issue!!.subjectIcon ?: "📚", fontSize = tanweerTextSize(16f))
                                        Text(
                                            text = issue!!.subjectName ?: "",
                                            fontSize = tanweerTextSize(12f),
                                            fontWeight = FontWeight.Bold,
                                            color = CyanAccent
                                        )
                                    }
                                }

                                Text(
                                    text = issue!!.title,
                                    fontSize = tanweerTextSize(18f),
                                    fontWeight = FontWeight.Black,
                                    color = TextPrimary
                                )

                                if (!issue!!.description.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = issue!!.description ?: "",
                                        fontSize = tanweerTextSize(14f),
                                        color = TextSecondary,
                                        lineHeight = tanweerLineHeight(22f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(12.dp))
                                HorizontalDivider(color = GlassBorderSubtle)
                                Spacer(modifier = Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (IssueOwnershipPolicy.isOwner(issue!!.createdByUserId, currentUser?.id)) {
                                            stringResource(R.string.issue_asked_by_you)
                                        } else {
                                            stringResource(R.string.issue_asked_by, issue!!.authorName)
                                        },
                                        color = TextMuted
                                    )
                                    Text(
                                        text = stringResource(R.string.issue_registered_answers_count, comments.size),
                                        fontSize = tanweerTextSize(11f),
                                        fontWeight = FontWeight.Bold,
                                        color = CyanAccent
                                    )
                                }
                            }
                        }
                    }
                }

                // Best Answer Pinned Section (if exists)
                if (bestComment != null) {
                    item {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Star, contentDescription = null, tint = WarmAmber, modifier = Modifier.size(18.dp))
                                Text(
                                    text = stringResource(R.string.issue_best_answer_heading),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Black,
                                    color = WarmAmber
                                )
                            }

                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = WarmAmber.copy(alpha = 0.08f),
                                borderColor = WarmAmber.copy(alpha = 0.6f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = bestComment.authorName,
                                            fontSize = tanweerTextSize(13f),
                                            fontWeight = FontWeight.Bold,
                                            color = WarmAmber
                                        )
                                        GlassPill(
                                            text = stringResource(R.string.issue_best_answer_badge),
                                            color = EmeraldGreen,
                                            bgColor = EmeraldGreen.copy(alpha = 0.15f)
                                        )
                                    }
                                    if (bestComment.isTeacherAnswer) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        GlassPill(
                                            text = stringResource(R.string.issue_teacher_answer_badge),
                                            color = CyanAccent,
                                            bgColor = CyanAccent.copy(alpha = 0.12f)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = bestComment.comment,
                                        fontSize = tanweerTextSize(14f),
                                        color = TextPrimary,
                                        lineHeight = tanweerLineHeight(22f)
                                    )
                                }
                            }
                        }
                    }
                }

                if (detailsPresentation.showCachedCommentsNotice) {
                    item(key = "issue_details_refresh_status") {
                        Text(
                            text = if (detailsSyncState == IssueDetailsSyncState.LOADING) stringResource(R.string.issue_answers_refreshing_cache) else stringResource(R.string.issue_answers_showing_cache),
                            fontSize = tanweerTextSize(10f),
                            color = TextMuted
                        )
                    }
                }

                // Other Answers
                item {
                    Text(
                        text = if (bestComment != null) {
                            stringResource(R.string.issue_detail_other_answers, otherComments.size)
                        } else {
                            stringResource(R.string.issue_detail_all_answers, comments.size)
                        },
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = TextSecondary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                if (otherComments.isEmpty() && bestComment == null) {
                    item(key = "issue_comments_state_$detailsSyncState") {
                        when (detailsPresentation.bodyState) {
                            IssueDetailsBodyState.LOADING -> Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(color = CyanAccent)
                                Text(stringResource(R.string.issue_answers_loading), color = TextSecondary)
                            }
                            IssueDetailsBodyState.EMPTY -> EmptyStateGlass(
                                title = stringResource(R.string.issue_answers_empty_title),
                                subtitle = stringResource(R.string.issue_answers_empty_description),
                                icon = "\uD83D\uDCA1"
                            )
                            IssueDetailsBodyState.OFFLINE, IssueDetailsBodyState.ERROR -> Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (detailsPresentation.bodyState == IssueDetailsBodyState.OFFLINE) stringResource(R.string.issue_answers_offline) else stringResource(R.string.issue_answers_load_failed),
                                    color = WarmAmber,
                                    fontWeight = FontWeight.Bold
                                )
                                detailsSyncMessage?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, color = TextSecondary, fontSize = tanweerTextSize(11f))
                                }
                                TextButton(onClick = { detailsRetryNonce++ }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.issue_answers_retry))
                                }
                            }
                            IssueDetailsBodyState.CACHED_COMMENTS -> Unit
                        }
                    }
                } else {
                    items(otherComments, key = { it.id }) { comment ->
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = GlassSurface
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = comment.authorName,
                                        fontSize = tanweerTextSize(13f),
                                        fontWeight = FontWeight.Bold,
                                        color = CyanAccent
                                    )

                                    // Mark as Best Answer button if issue not solved or if this can be chosen
                                    if (bestComment == null && canApproveBestAnswer) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.markBestAnswer(issueId, comment.id) { res ->
                                                    if (res.isFailure) {
                                                        val err = res.exceptionOrNull()?.message ?: context.getString(R.string.issue_best_approve_err)
                                                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        Toast.makeText(context, context.getString(R.string.issue_best_approve_ok), Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            modifier = Modifier.height(28.dp),
                                            shape = RoundedCornerShape(8.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = WarmAmber),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, WarmAmber.copy(alpha = 0.5f)),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(12.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(stringResource(R.string.issue_best_approve_btn), fontSize = tanweerTextSize(10f), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }

                                if (comment.isTeacherAnswer) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    GlassPill(
                                        text = stringResource(R.string.issue_teacher_answer_badge),
                                        color = CyanAccent,
                                        bgColor = CyanAccent.copy(alpha = 0.12f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = comment.comment,
                                    fontSize = tanweerTextSize(13f),
                                    color = TextPrimary,
                                    lineHeight = tanweerLineHeight(20f)
                                )

                                if (comment.syncStatus != "SYNCED") {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (comment.syncStatus == "FAILED") R.string.issue_comment_sync_failed
                                                else R.string.issue_comment_sync_sending
                                            ),
                                            fontSize = tanweerTextSize(10f),
                                            color = if (comment.syncStatus == "FAILED") Color(0xFFFF8A80) else CyanAccent
                                        )
                                        if (comment.syncStatus == "FAILED") {
                                            Text(
                                                text = stringResource(R.string.issue_comment_retry),
                                                fontSize = tanweerTextSize(10f),
                                                fontWeight = FontWeight.Bold,
                                                color = CyanAccent,
                                                modifier = Modifier.clickable {
                                                    viewModel.retrySyncComment(issueId, comment.id, comment.comment)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Reply Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassTextField(
                    value = replyText,
                    onValueChange = { replyText = it },
                    label = "",
                    placeholder = stringResource(R.string.issue_reply_placeholder),
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = {
                        if (replyText.isNotBlank()) {
                            val textToSend = replyText.trim()
                            viewModel.addIssueComment(issueId, textToSend) { res ->
                                if (res.isSuccess) {
                                    replyText = ""
                                    val commentResult = res.getOrNull()
                                    val msg = commentResult?.message ?: context.getString(R.string.issue_reply_success_toast)
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } else {
                                    val err = res.exceptionOrNull()?.message ?: context.getString(R.string.issue_reply_failed_default)
                                    Toast.makeText(context, context.getString(R.string.issue_reply_failed_toast, err), Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(CyanAccent)
                ) {
                    Icon(Icons.Default.Send, contentDescription = stringResource(R.string.issue_reply_send_cd), tint = TextOnAccent)
                }
            }
        }
    }

    if (showDeleteConfirmation && canDeleteIssue) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text(stringResource(R.string.issue_delete_confirm_title), color = RubyRed, fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.issue_delete_confirm_description), color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmation = false
                        viewModel.queueDeleteIssue(issueId) { result ->
                            if (result.isSuccess) {
                                Toast.makeText(context, R.string.issue_delete_queued, Toast.LENGTH_SHORT).show()
                                onBack()
                            } else {
                                Toast.makeText(
                                    context,
                                    result.exceptionOrNull()?.message ?: context.getString(R.string.issue_delete_failed),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
                ) { Text(stringResource(R.string.issue_delete_confirm_action), color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text(stringResource(R.string.issue_delete_cancel), color = TextSecondary)
                }
            },
            containerColor = MidnightSurface
        )
    }
}

@Composable
fun AddIssueDialog(
    subjects: List<SubjectItem>,
    onDismiss: () -> Unit,
    onAdd: (title: String, description: String?, subjectId: String?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedSubjId by remember { mutableStateOf<String?>(subjects.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.issue_add_dialog_title),
                color = CyanAccent,
                fontWeight = FontWeight.Bold,
                fontSize = tanweerTextSize(18f)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(stringResource(R.string.issue_add_subject_label), fontSize = tanweerTextSize(12f), color = TextSecondary)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(subjects) { subj ->
                        val isSelected = subj.id == selectedSubjId
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) CyanGlow else MidnightSurface)
                                .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                                .clickable { selectedSubjId = subj.id }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${subj.icon} ${subj.name}",
                                fontSize = tanweerTextSize(11f),
                                color = if (isSelected) CyanAccent else TextPrimary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                GlassTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = stringResource(R.string.issue_add_title_label),
                    placeholder = stringResource(R.string.issue_add_title_placeholder)
                )

                GlassTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = stringResource(R.string.issue_add_desc_label),
                    placeholder = stringResource(R.string.issue_add_desc_placeholder)
                )
            }
        },
        confirmButton = {
            GlassButton(
                text = stringResource(R.string.issue_add_submit_btn),
                enabled = title.isNotBlank(),
                onClick = {
                    if (title.isNotBlank()) {
                        onAdd(title, description, selectedSubjId)
                    }
                }
            )
        },
        dismissButton = {
            GlassOutlinedButton(text = stringResource(R.string.common_cancel), onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(20.dp)
    )
}
