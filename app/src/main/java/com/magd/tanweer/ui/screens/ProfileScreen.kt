package com.magd.tanweer.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import android.net.Uri
import com.magd.tanweer.data.model.Role
import com.magd.tanweer.data.model.ProfileChangeRequestBody
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.data.model.UserStats
import com.magd.tanweer.data.model.SubmitRoleUpgradeResponse
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.data.model.getRoleEnum
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.data.repository.SyncResult
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.ArabicNameValidator
import com.magd.tanweer.util.NotificationInboxPolicy
import com.magd.tanweer.util.TanweerHapticManager

private fun formatYemeniPhoneForDisplay(rawPhone: String): String {
    val digits = rawPhone.filter { it.isDigit() }
    val local = when {
        digits.startsWith("00967") && digits.length == 14 -> digits.drop(5)
        digits.startsWith("967") && digits.length == 12 -> digits.drop(3)
        digits.startsWith("0") && digits.length == 10 -> digits.drop(1)
        else -> digits
    }
    return if (local.length == 9 && local.startsWith("7")) {
        "${local.substring(0, 3)} ${local.substring(3, 6)} ${local.substring(6, 9)}"
    } else {
        rawPhone
    }
}

data class BadgeDetailInfo(
    val name: String,
    val icon: String,
    val criteria: String,
    val progressText: String,
    val isAchieved: Boolean
)

@Composable
fun ProfileScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val currentUserId = currentUser?.id.orEmpty()
    val isProfileRequestRole = currentUser?.getRoleEnum() == Role.STUDENT ||
        currentUser?.getRoleEnum() == Role.MODERATOR
    var isDataSaverEnabled by remember { mutableStateOf(true) }
    var isEditProfileDialogOpen by remember { mutableStateOf(false) }
    var verifiedProfileStats by remember(currentUserId) { mutableStateOf<UserStats?>(null) }
    var profileStatsSyncState by remember(currentUserId) { mutableStateOf<SyncState>(SyncState.Idle) }
    var profileStatsRetryCount by remember(currentUserId) { mutableIntStateOf(0) }

    val gradeName = currentUser?.gradeId?.let { SchoolHierarchy.getGradeName(it) } ?: stringResource(R.string.home_grade_fallback)
    val sectionAr = currentUser?.sectionId?.let { SchoolHierarchy.getSectionArabicName(it) } ?: ""

    // Edit Profile States
    var editFullName by remember { mutableStateOf("") }
    var editGradeId by remember { mutableIntStateOf(currentUser?.gradeId ?: 11) }
    var editSectionId by remember { mutableStateOf(currentUser?.sectionId ?: "A") }
    var editErrorMessage by remember { mutableStateOf<String?>(null) }
    var isSavingProfile by remember { mutableStateOf(false) }
    var editRequestReason by remember { mutableStateOf("") }
    var showGradeSelector by remember { mutableStateOf(false) }
    var showSectionSelector by remember { mutableStateOf(false) }


    val myRoleRequests by viewModel.myRoleRequests.collectAsStateWithLifecycle()
    val myProfileChangeRequests by viewModel.myProfileChangeRequests.collectAsStateWithLifecycle()
    val isProfileChangeLoading by viewModel.isProfileChangeRequestsLoading.collectAsStateWithLifecycle()

    val myNotifications by viewModel.myNotifications.collectAsStateWithLifecycle()
    var isRecoveryCodeVisible by remember { mutableStateOf(false) }
    var isGeneratingRecoveryCode by remember { mutableStateOf(false) }
    var generatedRecoveryCode by remember { mutableStateOf<String?>(null) }
    var isRoleUpgradeDialogOpen by remember { mutableStateOf(false) }
    var isRedeemCodeDialogOpen by remember { mutableStateOf(false) }
    var requestSuccessInfo by remember { mutableStateOf<SubmitRoleUpgradeResponse?>(null) }
    var selectedBadgeInfo by remember { mutableStateOf<BadgeDetailInfo?>(null) }

    LaunchedEffect(Unit) {
        viewModel.loadMyRoleRequests()
        viewModel.loadMyNotifications()
    }

    LaunchedEffect(currentUserId) {
        if (currentUser?.getRoleEnum() == Role.STUDENT ||
            currentUser?.getRoleEnum() == Role.MODERATOR
        ) {
            viewModel.loadMyProfileChangeRequests()
        }
    }

    LaunchedEffect(currentUserId, profileStatsRetryCount) {
        if (currentUserId.isBlank()) {
            verifiedProfileStats = null
            profileStatsSyncState = SyncState.Idle
            return@LaunchedEffect
        }

        val cachedStats = viewModel.repository.getStoredProfileStats(currentUserId)
        if (cachedStats != null) {
            verifiedProfileStats = cachedStats
            profileStatsSyncState = SyncState.Success()
        } else if (verifiedProfileStats == null) {
            profileStatsSyncState = SyncState.Loading
        }
        when (val result = viewModel.repository.syncProfile()) {
            is SyncResult.Success -> {
                val confirmedStats = viewModel.repository.getStoredProfileStats(currentUserId)
                if (confirmedStats != null) {
                    verifiedProfileStats = confirmedStats
                    profileStatsSyncState = SyncState.Success()
                } else if (verifiedProfileStats == null) {
                    profileStatsSyncState = SyncState.Error(context.getString(R.string.profile_stats_sync_read_error))
                }
            }
            is SyncResult.Offline -> {
                if (verifiedProfileStats == null) {
                    profileStatsSyncState = SyncState.OfflineCached()
                }
            }
            is SyncResult.Error -> {
                if (verifiedProfileStats == null) {
                    profileStatsSyncState = SyncState.Error(result.message, result.isNetworkError)
                }
            }
        }
    }

    LaunchedEffect(currentUser) {
        currentUser?.let {
            editFullName = it.fullName
            editGradeId = it.gradeId ?: 11
            editSectionId = it.sectionId ?: "A"
        }
    }

    val selectedGradeInfo = SchoolHierarchy.grades.find { it.id == editGradeId } ?: SchoolHierarchy.grades[4]

    LaunchedEffect(editGradeId) {
        if (!selectedGradeInfo.allowedSections.contains(editSectionId)) {
            editSectionId = selectedGradeInfo.allowedSections.firstOrNull() ?: "A"
        }
    }

    val editNameValidation = remember(editFullName) {
        if (editFullName.isEmpty()) null else ArabicNameValidator.validate(editFullName)
    }

    val verifiedBestAnswersCount by viewModel.repository.getBestAnswersCountForUser(currentUserId)
        .collectAsStateWithLifecycle(initialValue = 0)
    val userCommentsCount by viewModel.repository.getCommentsCountForUser(currentUserId)
        .collectAsStateWithLifecycle(initialValue = 0)

    val (currentMonthStart, currentMonthEnd) = remember {
        val cal = java.util.Calendar.getInstance()
        val year = cal.get(java.util.Calendar.YEAR)
        val month = cal.get(java.util.Calendar.MONTH) + 1
        val start = String.format(java.util.Locale.US, "%04d-%02d-01", year, month)
        val maxDay = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        val end = String.format(java.util.Locale.US, "%04d-%02d-%02d", year, month, maxDay)
        Pair(start, end)
    }

    val currentUserName = currentUser?.fullName ?: ""
    val monthLessonsCount by viewModel.repository.countContentsForUserBetween(
        userId = currentUserId,
        authorName = currentUserName,
        startDate = currentMonthStart,
        endDate = currentMonthEnd
    ).collectAsStateWithLifecycle(initialValue = 0)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // User Identity Card
        item {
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
                        val roleEnum = currentUser?.getRoleEnum() ?: Role.STUDENT
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(CyanGlow)
                                    .border(1.5.dp, CyanAccent, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = roleEnum.badgeIcon, fontSize = tanweerTextSize(28f))
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = currentUser?.fullName ?: stringResource(R.string.profile_student_fallback),
                                        fontSize = tanweerTextSize(17f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    GlassPill(
                                        text = "${roleEnum.badgeIcon} ${stringResource(roleEnum.displayNameRes)}",
                                        color = when (roleEnum) {
                                            Role.ADMIN -> WarmAmber
                                            Role.TEACHER -> EmeraldGreen
                                            Role.MODERATOR -> CyanAccent
                                            Role.STUDENT -> TextSecondary
                                        },
                                        bgColor = MidnightBackground
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (roleEnum == Role.ADMIN) stringResource(R.string.profile_admin_scope_label) else stringResource(R.string.profile_grade_section_format, gradeName, sectionAr),
                                    fontSize = tanweerTextSize(13f),
                                    color = if (roleEnum == Role.ADMIN) WarmAmber else CyanAccent,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(R.string.profile_phone_label, currentUser?.phoneNumber?.let(::formatYemeniPhoneForDisplay) ?: ""),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextMuted
                                )
                            }
                        }

                        GlassOutlinedButton(
                            text = stringResource(R.string.profile_edit_btn),
                            icon = Icons.Default.Edit,
                            onClick = {
                                editFullName = currentUser?.fullName ?: ""
                                editGradeId = currentUser?.gradeId ?: 11
                                editSectionId = currentUser?.sectionId ?: "A"
                                editErrorMessage = null
                                editRequestReason = ""
                                showGradeSelector = false
                                showSectionSelector = false
                                isEditProfileDialogOpen = true
                            },
                            modifier = Modifier.height(38.dp)
                        )
                    }
                }
            }
        }

        // Unified Role & Authority Card (نواة الصلاحيات)
        item {
            val userRole = currentUser?.getRoleEnum() ?: Role.STUDENT
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(userRole.badgeIcon, fontSize = tanweerTextSize(22f))
                            Column {
                                Text(
                                    text = stringResource(R.string.profile_role_title, stringResource(userRole.displayNameRes)),
                                    fontSize = tanweerTextSize(15f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.profile_role_level, userRole.level),
                                    fontSize = tanweerTextSize(11f),
                                    color = CyanAccent
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassOutlinedButton(
                                text = stringResource(R.string.profile_redeem_code_btn),
                                onClick = { isRedeemCodeDialogOpen = true },
                                modifier = Modifier.height(34.dp)
                            )
                            if (userRole == Role.STUDENT || userRole == Role.MODERATOR) {
                                GlassButton(
                                    text = stringResource(R.string.profile_upgrade_btn),
                                    onClick = { isRoleUpgradeDialogOpen = true },
                                    modifier = Modifier.height(34.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(userRole.descriptionRes),
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary,
                        lineHeight = tanweerLineHeight(16f)
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MidnightBackground.copy(alpha = 0.6f))
                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.profile_philosophy_note),
                            fontSize = tanweerTextSize(10f),
                            color = TextMuted,
                            lineHeight = tanweerLineHeight(14f)
                        )
                    }

                    // Display pending/recent role request status if any
                    if (myRoleRequests.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(stringResource(R.string.profile_role_requests_heading), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = TextPrimary)
                        Spacer(modifier = Modifier.height(4.dp))
                        myRoleRequests.take(2).forEach { req ->
                            val statusLabel = stringResource(
                                when (req.status) {
                                    "APPROVED" -> R.string.profile_role_status_approved
                                    "REJECTED" -> R.string.profile_role_status_rejected
                                    else -> R.string.profile_role_status_pending
                                }
                            )
                            val statusColor = when (req.status) {
                                "APPROVED" -> EmeraldGreen
                                "REJECTED" -> RubyRed
                                else -> WarmAmber
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.profile_role_request_item, stringResource(Role.fromString(req.requestedRole).displayNameRes)),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                                GlassPill(text = statusLabel, color = statusColor, bgColor = statusColor.copy(alpha = 0.15f))
                            }
                        }
                    }

                    // Quick access to Role Dashboard if eligible
                    if (userRole == Role.TEACHER || userRole == Role.MODERATOR || userRole == Role.ADMIN) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val dashboardTitle = stringResource(
                            when (userRole) {
                                Role.TEACHER -> R.string.profile_dashboard_teacher
                                Role.MODERATOR -> R.string.profile_dashboard_moderator
                                Role.ADMIN -> R.string.profile_dashboard_admin
                                else -> R.string.profile_dashboard_default
                            }
                        )
                        val targetSubScreen = when (userRole) {
                            Role.TEACHER -> com.magd.tanweer.ui.SubScreen.TEACHER_DASHBOARD
                            Role.MODERATOR -> com.magd.tanweer.ui.SubScreen.MODERATOR_DASHBOARD
                            Role.ADMIN -> com.magd.tanweer.ui.SubScreen.ADMIN_DASHBOARD
                            else -> com.magd.tanweer.ui.SubScreen.NONE
                        }
                        GlassButton(
                            text = dashboardTitle,
                            color = CyanAccent,
                            textColor = TextOnAccent,
                            onClick = { viewModel.setSubScreen(targetSubScreen) },
                            modifier = Modifier.fillMaxWidth().height(42.dp)
                        )
                    }
                }
            }
        }

        // Account-wide private notification inbox; the recovery credential stays in its protected Profile card.
        item {
            val unreadCount = remember(myNotifications) {
                NotificationInboxPolicy.unreadCount(myNotifications)
            }
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = if (unreadCount > 0) CyanAccent.copy(alpha = 0.45f) else GlassBorderSubtle
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Notifications, contentDescription = null, tint = CyanAccent)
                            Text(
                                text = context.getString(R.string.notifications_title),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                        }
                        GlassPill(
                            text = context.resources.getQuantityString(
                                R.plurals.notifications_unread_count,
                                unreadCount,
                                unreadCount
                            ),
                            color = if (unreadCount > 0) CyanAccent else TextSecondary,
                            bgColor = if (unreadCount > 0) CyanAccent.copy(alpha = 0.14f) else GlassSurface
                        )
                    }
                    Text(
                        text = context.getString(R.string.notifications_profile_description),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary,
                        lineHeight = tanweerLineHeight(16f)
                    )
                    GlassButton(
                        text = context.getString(R.string.notifications_open_center),
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = { viewModel.setSubScreen(SubScreen.NOTIFICATIONS) },
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    )
                }
            }
        }

        // Permanent recovery credential and the encrypted private delivery notification.
        item {
            val recoveryNotification = myNotifications.firstOrNull { it.type == "RECOVERY_CODE_RESET" }
            // The latest server notification wins over any code cached in this screen.
            // This keeps the UI in sync when an administrator rotates the code while the profile is open.
            val activeRecoveryCode = recoveryNotification?.recoveryCode ?: generatedRecoveryCode
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = CyanAccent.copy(alpha = 0.35f)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.profile_recovery_title), fontSize = tanweerTextSize(15f), fontWeight = FontWeight.Bold, color = CyanAccent)
                            Text(
                                stringResource(R.string.profile_recovery_subtitle),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                        IconButton(
                            onClick = { viewModel.loadMyNotifications() },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.profile_recovery_refresh_cd),
                                tint = CyanAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        GlassPill(text = stringResource(R.string.profile_recovery_permanent_badge), color = EmeraldGreen, bgColor = EmeraldGreen.copy(alpha = 0.14f))
                    }

                    if (recoveryNotification != null) {
                        Text(recoveryNotification.title, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)
                        Text(recoveryNotification.body, fontSize = tanweerTextSize(11f), color = TextSecondary, lineHeight = tanweerLineHeight(16f))
                    } else {
                        Text(
                            stringResource(R.string.profile_recovery_empty),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary,
                            lineHeight = tanweerLineHeight(16f)
                        )
                    }

                    if (!activeRecoveryCode.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MidnightBackground.copy(alpha = 0.7f))
                                .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (isRecoveryCodeVisible) activeRecoveryCode else "••••-••••-••••-••••",
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Black,
                                color = EmeraldGreen
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassOutlinedButton(
                            text = stringResource(if (isRecoveryCodeVisible) R.string.profile_recovery_hide_btn else R.string.profile_recovery_show_btn),
                            onClick = {
                                isRecoveryCodeVisible = !isRecoveryCodeVisible
                                if (myNotifications.isEmpty()) viewModel.loadMyNotifications()
                            },
                            modifier = Modifier.weight(1f).height(40.dp),
                            enabled = !activeRecoveryCode.isNullOrBlank()
                        )
                        GlassButton(
                            text = stringResource(if (isGeneratingRecoveryCode) R.string.profile_recovery_rotating_btn else R.string.profile_recovery_rotate_btn),
                            onClick = {
                                if (!isGeneratingRecoveryCode) {
                                    isGeneratingRecoveryCode = true
                                    viewModel.generateMyRecoveryCode { success, value ->
                                        isGeneratingRecoveryCode = false
                                        if (success) {
                                            generatedRecoveryCode = value
                                            isRecoveryCodeVisible = true
                                            Toast.makeText(context, context.getString(R.string.profile_recovery_rotated_toast), Toast.LENGTH_LONG).show()
                                        } else {
                                            Toast.makeText(context, value, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).height(40.dp),
                            enabled = !isGeneratingRecoveryCode
                        )
                    }
                }
            }
        }

        // Contributions Stats
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.profile_stats_title),
                        fontSize = tanweerTextSize(16f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val hasProfileStatsSnapshot = currentUser?.id == currentUserId && verifiedProfileStats != null
                    val stats = verifiedProfileStats.takeIf { hasProfileStatsSnapshot }
                    val lessonsCount = stats?.lessonsCount ?: 0
                    val photosCount = stats?.photosCount ?: 0
                    val homeworksCount = stats?.homeworksCount ?: 0
                    val issuesCount = stats?.issuesCount ?: 0

                    SyncStatusBar(
                        syncState = profileStatsSyncState,
                        onRefresh = { profileStatsRetryCount++ }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceAround
                    ) {
                        StatItem(label = stringResource(R.string.profile_stat_lessons), count = formatVerifiedCount(stats?.lessonsCount, hasProfileStatsSnapshot), icon = "📚")
                        StatItem(label = stringResource(R.string.profile_stat_photos), count = formatVerifiedCount(stats?.photosCount, hasProfileStatsSnapshot), icon = "📷")
                        StatItem(label = stringResource(R.string.profile_stat_homeworks), count = formatVerifiedCount(stats?.homeworksCount, hasProfileStatsSnapshot), icon = "📝")
                        StatItem(label = stringResource(R.string.profile_stat_issues), count = formatVerifiedCount(stats?.issuesCount, hasProfileStatsSnapshot), icon = "❓")
                    }
                }
            }
        }

        // Badges Section (Dynamically computed from actual student activity)
        item {
            val hasProfileStatsSnapshot = currentUser?.id == currentUserId && verifiedProfileStats != null
            val stats = verifiedProfileStats.takeIf { hasProfileStatsSnapshot }
            val lessonsCount = stats?.lessonsCount ?: 0
            val photosCount = stats?.photosCount ?: 0
            val homeworksCount = stats?.homeworksCount ?: 0
            val issuesCount = stats?.issuesCount ?: 0

            val isLessonDoc = hasProfileStatsSnapshot && (lessonsCount >= 1 || photosCount >= 3)
            val isHelper = hasProfileStatsSnapshot && ((userCommentsCount >= 2) || (userCommentsCount >= 1 && homeworksCount >= 2) || (verifiedBestAnswersCount >= 1))
            val isBestAnswerOwner = hasProfileStatsSnapshot && verifiedBestAnswersCount >= 1
            val isMonthContributor = hasProfileStatsSnapshot && monthLessonsCount >= 3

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
                            text = stringResource(R.string.profile_badges_title),
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.profile_badges_subtitle),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BadgeItem(
                            name = stringResource(R.string.profile_badge_lesson_doc_name),
                            icon = "📚",
                            active = hasProfileStatsSnapshot && isLessonDoc,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBadgeInfo = BadgeDetailInfo(
                                    name = context.getString(R.string.profile_badge_lesson_doc_name),
                                    icon = "📚",
                                    criteria = context.getString(R.string.profile_badge_lesson_doc_criteria),
                                    progressText = if (hasProfileStatsSnapshot) context.getString(R.string.profile_badge_lesson_doc_progress, lessonsCount, photosCount) else context.getString(R.string.profile_stats_unverified),
                                    isAchieved = isLessonDoc
                                )
                            }
                        )
                        BadgeItem(
                            name = stringResource(R.string.profile_badge_helper_name),
                            icon = "🛡️",
                            active = hasProfileStatsSnapshot && isHelper,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBadgeInfo = BadgeDetailInfo(
                                    name = context.getString(R.string.profile_badge_helper_name),
                                    icon = "🛡️",
                                    criteria = context.getString(R.string.profile_badge_helper_criteria),
                                    progressText = if (hasProfileStatsSnapshot) context.getString(R.string.profile_badge_helper_progress, userCommentsCount, homeworksCount) else context.getString(R.string.profile_stats_unverified),
                                    isAchieved = isHelper
                                )
                            }
                        )
                        BadgeItem(
                            name = stringResource(R.string.profile_badge_best_answer_name),
                            icon = "⭐",
                            active = hasProfileStatsSnapshot && isBestAnswerOwner,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBadgeInfo = BadgeDetailInfo(
                                    name = context.getString(R.string.profile_badge_best_answer_name),
                                    icon = "⭐",
                                    criteria = context.getString(R.string.profile_badge_best_answer_criteria),
                                    progressText = if (hasProfileStatsSnapshot) context.getString(R.string.profile_badge_best_answer_progress, verifiedBestAnswersCount) else context.getString(R.string.profile_stats_unverified),
                                    isAchieved = isBestAnswerOwner
                                )
                            }
                        )
                        BadgeItem(
                            name = stringResource(R.string.profile_badge_month_name),
                            icon = "🌟",
                            active = hasProfileStatsSnapshot && isMonthContributor,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedBadgeInfo = BadgeDetailInfo(
                                    name = context.getString(R.string.profile_badge_month_name),
                                    icon = "🌟",
                                    criteria = context.getString(R.string.profile_badge_month_criteria),
                                    progressText = if (hasProfileStatsSnapshot) context.getString(R.string.profile_badge_month_progress, monthLessonsCount) else context.getString(R.string.profile_stats_unverified),
                                    isAchieved = isMonthContributor
                                )
                            }
                        )
                    }
                }
            }
        }

        // Navigation shortcuts to Academic History & Knowledge Base
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface,
                    onClick = { viewModel.setSubScreen(com.magd.tanweer.ui.SubScreen.ACADEMIC_HISTORY) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("🏛️", fontSize = tanweerTextSize(20f))
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(stringResource(R.string.profile_shortcut_history_title), fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                Text(stringResource(R.string.profile_shortcut_history_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = CyanAccent)
                    }
                }

                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface,
                    onClick = { viewModel.openSubjectKnowledgeBase(null) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("📚", fontSize = tanweerTextSize(20f))
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(stringResource(R.string.profile_shortcut_kb_title), fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                Text(stringResource(R.string.profile_shortcut_kb_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = CyanAccent)
                    }
                }
            }
        }

        // Version & Update Check Shortcut Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface,
                onClick = { viewModel.setSubScreen(SubScreen.VERSION_CHECK) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🚀", fontSize = tanweerTextSize(20f))
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(stringResource(R.string.profile_shortcut_version_title, com.magd.tanweer.BuildConfig.VERSION_NAME), fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text(stringResource(R.string.profile_shortcut_version_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = EmeraldGreen)
                }
            }
        }

        // Settings Navigation Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface,
                onClick = { viewModel.setSubScreen(com.magd.tanweer.ui.SubScreen.SETTINGS) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(CyanGlow),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(20.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(text = stringResource(R.string.profile_shortcut_settings_title), fontSize = tanweerTextSize(14f), fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text(text = stringResource(R.string.profile_shortcut_settings_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                        }
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = TextSecondary)
                }
            }
        }

        if (isProfileRequestRole) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = MidnightSurface
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                stringResource(R.string.profile_change_my_requests),
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            GlassPill(
                                text = myProfileChangeRequests.size.toString(),
                                color = CyanAccent,
                                bgColor = CyanAccent.copy(alpha = 0.12f)
                            )
                        }
                        if (isProfileChangeLoading && myProfileChangeRequests.isEmpty()) {
                            CircularProgressIndicator(color = CyanAccent)
                        } else if (myProfileChangeRequests.isEmpty()) {
                            Text(
                                stringResource(R.string.profile_change_no_requests),
                                color = TextMuted
                            )
                        } else {
                            myProfileChangeRequests.take(5).forEach { request ->
                                val statusLabel = when (request.status) {
                                    "PENDING_TEACHER" -> stringResource(R.string.profile_change_status_pending_teacher)
                                    "PENDING_ADMIN" -> stringResource(R.string.profile_change_status_pending_admin)
                                    "APPLYING" -> stringResource(R.string.profile_change_status_applying)
                                    "APPLIED" -> stringResource(R.string.profile_change_status_applied)
                                    "REJECTED" -> stringResource(R.string.profile_change_status_rejected)
                                    else -> request.status
                                }
                                val statusColor = when (request.status) {
                                    "APPLIED" -> EmeraldGreen
                                    "REJECTED" -> RubyRed
                                    else -> WarmAmber
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (request.requestType == "ACADEMIC_TRANSFER")
                                                stringResource(R.string.profile_change_request_transfer)
                                            else stringResource(R.string.profile_change_request_personal),
                                            color = TextSecondary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        GlassPill(
                                            text = statusLabel,
                                            color = statusColor,
                                            bgColor = statusColor.copy(alpha = 0.14f)
                                        )
                                    }
                                    Text(request.reason, color = TextMuted)
                                    request.approvals.forEach { approval ->
                                        Text(
                                            text = approval.stage + " • " + approval.decision +
                                                (approval.approverName.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""),
                                            color = TextMuted,
                                            fontSize = tanweerTextSize(10f)
                                        )
                                    }
                                    if (!request.finalNote.isNullOrBlank()) {
                                        Text(request.finalNote.orEmpty(), color = statusColor)
                                    }
                                }
                                if (request.id != myProfileChangeRequests.take(5).lastOrNull()?.id) {
                                    HorizontalDivider(color = GlassBorderSubtle)
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                viewModel.loadMyProfileChangeRequests()
                                editFullName = currentUser?.fullName.orEmpty()
                                editGradeId = currentUser?.gradeId ?: 11
                                editSectionId = currentUser?.sectionId ?: "A"
                                editRequestReason = ""
                                editErrorMessage = null
                                isEditProfileDialogOpen = true
                            }
                        ) {
                            Text(stringResource(R.string.profile_change_submit))
                        }
                    }
                }
            }
        }

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Default.BugReport,
                            contentDescription = null,
                            tint = WarmAmber,
                            modifier = Modifier.size(26.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.bug_report_entry_title),
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                stringResource(R.string.bug_report_entry_body),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(11f)
                            )
                        }
                    }
                    GlassButton(
                        text = stringResource(R.string.bug_report_title),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { viewModel.setSubScreen(SubScreen.BUG_REPORT) }
                    )
                }
            }
        }

        // Logout
        item {
            GlassOutlinedButton(
                text = stringResource(R.string.profile_logout_btn),
                icon = Icons.Default.ExitToApp,
                borderColor = RubyRed.copy(alpha = 0.5f),
                textColor = RubyRed,
                onClick = { viewModel.logout() },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // Badge Details Dialog
    if (selectedBadgeInfo != null) {
        val badge = selectedBadgeInfo!!
        AlertDialog(
            onDismissRequest = { selectedBadgeInfo = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = badge.icon, fontSize = tanweerTextSize(24f))
                    Text(text = badge.name, fontSize = tanweerTextSize(18f), fontWeight = FontWeight.Bold, color = TextPrimary)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(text = stringResource(R.string.profile_badge_criteria_heading), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = CyanAccent)
                    Text(text = badge.criteria, fontSize = tanweerTextSize(12f), color = TextPrimary)
                    HorizontalDivider(color = GlassBorderSubtle)
                    Text(text = stringResource(R.string.profile_badge_progress_heading), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = WarmAmber)
                    Text(text = badge.progressText, fontSize = tanweerTextSize(12f), color = TextSecondary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(if (badge.isAchieved) R.string.profile_badge_status_achieved else R.string.profile_badge_status_pending),
                        fontSize = tanweerTextSize(12f),
                        fontWeight = FontWeight.Bold,
                        color = if (badge.isAchieved) EmeraldGreen else WarmAmber
                    )
                }
            },
            confirmButton = {
                GlassButton(text = stringResource(R.string.homework_close_cd), onClick = { selectedBadgeInfo = null })
            },
            containerColor = MidnightSurface,
            shape = RoundedCornerShape(18.dp)
        )
    }

    // Edit Profile Modal Dialog
    if (isEditProfileDialogOpen) {
        AlertDialog(
            onDismissRequest = { if (!isSavingProfile) isEditProfileDialogOpen = false },
            title = {
                Text(
                    text = stringResource(R.string.profile_edit_dialog_title),
                    fontSize = tanweerTextSize(18f),
                    fontWeight = FontWeight.Bold,
                    color = CyanAccent
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassTextField(
                        value = editFullName,
                        onValueChange = { editFullName = it },
                        label = stringResource(R.string.profile_edit_name_label),
                        placeholder = stringResource(R.string.profile_edit_name_placeholder),
                        leadingIcon = Icons.Default.Person
                    )

                    if (editNameValidation != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 2.dp)
                        ) {
                            Icon(
                                imageVector = if (editNameValidation.isValid) Icons.Default.Check else Icons.Default.Close,
                                contentDescription = null,
                                tint = if (editNameValidation.isValid) EmeraldGreen else RubyRed,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (editNameValidation.isValid) stringResource(
                                    R.string.profile_edit_name_valid,
                                    stringResource(if (editNameValidation.detectedLanguage == "AR") R.string.profile_edit_lang_ar else R.string.profile_edit_lang_en)
                                ) else (editNameValidation.errorMessage ?: ""),
                                fontSize = tanweerTextSize(11f),
                                color = if (editNameValidation.isValid) EmeraldGreen else RubyRed
                            )
                        }
                    }

                    if (isProfileRequestRole) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = GlassSurfaceLight
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    stringResource(R.string.profile_change_proposed_values),
                                    color = WarmAmber,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedButton(
                                    onClick = { showGradeSelector = true },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        stringResource(R.string.profile_change_grade) + ": " +
                                            SchoolHierarchy.getGradeName(editGradeId)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showGradeSelector,
                                    onDismissRequest = { showGradeSelector = false }
                                ) {
                                    SchoolHierarchy.grades.forEach { grade ->
                                        DropdownMenuItem(
                                            text = { Text(SchoolHierarchy.getGradeName(grade.id)) },
                                            onClick = {
                                                editGradeId = grade.id
                                                showGradeSelector = false
                                            }
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { showSectionSelector = true },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        stringResource(R.string.profile_change_section) + ": " +
                                            SchoolHierarchy.getSectionArabicName(editSectionId)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showSectionSelector,
                                    onDismissRequest = { showSectionSelector = false }
                                ) {
                                    selectedGradeInfo.allowedSections.forEach { section ->
                                        DropdownMenuItem(
                                            text = { Text(SchoolHierarchy.getSectionArabicName(section)) },
                                            onClick = {
                                                editSectionId = section
                                                showSectionSelector = false
                                            }
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.profile_change_reason),
                                    color = TextSecondary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                OutlinedTextField(
                                    value = editRequestReason,
                                    onValueChange = { if (it.length <= 500) editRequestReason = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text(stringResource(R.string.profile_change_reason_hint)) },
                                    minLines = 2,
                                    supportingText = {
                                        Text(editRequestReason.length.toString() + "/500")
                                    }
                                )
                                Text(
                                    stringResource(R.string.profile_change_teacher_review),
                                    color = TextMuted,
                                    fontSize = tanweerTextSize(11f)
                                )
                            }
                        }
                    } else {
                    // Academic Affiliation Card (Locked - requires admin approval)
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurfaceLight
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = WarmAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.profile_affiliation_title),
                                    fontSize = tanweerTextSize(12f),
                                    fontWeight = FontWeight.Bold,
                                    color = WarmAmber
                                )
                            }
                            if (currentUser?.getRoleEnum() == Role.ADMIN) {
                                Text(
                                    text = stringResource(R.string.profile_admin_scope_label),
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.SemiBold,
                                    color = WarmAmber
                                )
                                Text(
                                    text = stringResource(R.string.profile_affiliation_admin_desc),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextMuted,
                                    lineHeight = tanweerLineHeight(16f)
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.profile_grade_section_format, gradeName, sectionAr),
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.profile_affiliation_locked_desc),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextMuted,
                                    lineHeight = tanweerLineHeight(16f)
                                )
                            }
                        }
                    }

                    }

                    AnimatedVisibility(visible = editErrorMessage != null) {
                        Text(
                            text = editErrorMessage ?: "",
                            color = RubyRed,
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            },
            confirmButton = {
                GlassButton(
                    text = if (isSavingProfile) stringResource(R.string.profile_saving_btn) else if (isProfileRequestRole)
                        stringResource(R.string.profile_change_submit) else stringResource(R.string.profile_save_name_btn),
                    enabled = !isSavingProfile && (!isProfileRequestRole || editRequestReason.trim().length >= 10),
                    onClick = {
                        val currentName = currentUser?.fullName.orEmpty()
                        val proposedName = editFullName.trim()
                        val nameChanged = proposedName != currentName
                        if (nameChanged) {
                            val nameVal = ArabicNameValidator.validate(proposedName)
                            if (!nameVal.isValid) {
                                editErrorMessage = nameVal.errorMessage
                                return@GlassButton
                            }
                        }

                        if (isProfileRequestRole) {
                            val academicChanged =
                                editGradeId != (currentUser?.gradeId ?: editGradeId) ||
                                    editSectionId != (currentUser?.sectionId ?: editSectionId)
                            if (!nameChanged && !academicChanged) {
                                editErrorMessage = context.getString(R.string.profile_change_no_requests)
                                return@GlassButton
                            }
                            if (editRequestReason.trim().length < 10) {
                                editErrorMessage = context.getString(R.string.profile_change_reason_required)
                                return@GlassButton
                            }

                            isSavingProfile = true
                            editErrorMessage = null
                            viewModel.submitProfileChangeRequest(
                                ProfileChangeRequestBody(
                                    fullName = proposedName.takeIf { nameChanged },
                                    gradeId = editGradeId.takeIf { academicChanged },
                                    sectionId = editSectionId.takeIf { academicChanged },
                                    reason = editRequestReason.trim()
                                )
                            ) { success, message ->
                                isSavingProfile = false
                                if (success) {
                                    isEditProfileDialogOpen = false
                                    editRequestReason = ""
                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                } else {
                                    editErrorMessage = message
                                }
                            }
                        } else {
                            isSavingProfile = true
                            editErrorMessage = null
                            viewModel.updateProfile(
                                fullName = proposedName,
                                gradeId = null,
                                sectionId = null,
                                onSuccess = {
                                    isSavingProfile = false
                                    isEditProfileDialogOpen = false
                                    Toast.makeText(context, context.getString(R.string.profile_save_name_success), Toast.LENGTH_SHORT).show()
                                },
                                onError = { err ->
                                    isSavingProfile = false
                                    editErrorMessage = err
                                }
                            )
                        }
                    }
                )
            },
            dismissButton = {
                GlassOutlinedButton(
                    text = stringResource(R.string.common_cancel),
                    enabled = !isSavingProfile,
                    onClick = { isEditProfileDialogOpen = false }
                )
            },
            containerColor = MidnightSurface,
            shape = RoundedCornerShape(20.dp)
        )
    }

    if (isRoleUpgradeDialogOpen) {
        val userRole = currentUser?.getRoleEnum() ?: Role.STUDENT
        RoleUpgradeRequestDialog(
            currentRole = userRole,
            onDismiss = { isRoleUpgradeDialogOpen = false },
            onSubmit = { targetRole, reason ->
                viewModel.submitRoleUpgradeRequest(targetRole, reason) { success, resp, msg ->
                    if (success && resp != null) {
                        isRoleUpgradeDialogOpen = false
                        requestSuccessInfo = resp
                    } else {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    requestSuccessInfo?.let { info ->
        RoleRequestSuccessDialog(
            info = info,
            onDismiss = { requestSuccessInfo = null },
            onOpenWhatsApp = {
                val url = info.whatsappUrl ?: "https://wa.me/967735465673"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                context.startActivity(intent)
            },
            onOpenRedeemDialog = {
                requestSuccessInfo = null
                isRedeemCodeDialogOpen = true
            }
        )
    }

    if (isRedeemCodeDialogOpen) {
        RedeemRoleCodeDialog(
            onDismiss = { isRedeemCodeDialogOpen = false },
            onRedeem = { code ->
                viewModel.redeemRoleCode(code) { success, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (success) {
                        isRedeemCodeDialogOpen = false
                    }
                }
            }
        )
    }
}

@Composable
fun RoleRequestSuccessDialog(
    info: SubmitRoleUpgradeResponse,
    onDismiss: () -> Unit,
    onOpenWhatsApp: () -> Unit,
    onOpenRedeemDialog: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("📋", fontSize = tanweerTextSize(22f))
                Column {
                    Text(stringResource(R.string.profile_upgrade_success_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(16f))
                    Text(stringResource(R.string.profile_upgrade_requested_role, info.targetRoleNameAr ?: stringResource(R.string.profile_upgrade_default_role)), color = TextSecondary, fontSize = tanweerTextSize(11f))
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MidnightBackground)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.profile_upgrade_request_id_label), fontSize = tanweerTextSize(11f), color = TextMuted)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = info.requestId ?: "TNV-8F294",
                            fontSize = tanweerTextSize(20f),
                            fontWeight = FontWeight.Black,
                            color = CyanAccent
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        GlassPill(text = stringResource(R.string.profile_upgrade_pending_pill), color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.15f))
                    }
                }

                Text(
                    text = stringResource(R.string.profile_upgrade_whatsapp_hint),
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(16f)
                )

                Button(
                    onClick = onOpenWhatsApp,
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("💬", fontSize = tanweerTextSize(16f))
                        Text(stringResource(R.string.profile_upgrade_whatsapp_btn, "+967 735465673"), fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f), color = MidnightBackground)
                    }
                }

                GlassOutlinedButton(
                    text = stringResource(R.string.profile_upgrade_have_code_btn),
                    onClick = onOpenRedeemDialog,
                    modifier = Modifier.fillMaxWidth().height(38.dp)
                )
            }
        },
        confirmButton = {
            GlassButton(text = stringResource(R.string.profile_confirm_ok), onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}

@Composable
fun RedeemRoleCodeDialog(
    onDismiss: () -> Unit,
    onRedeem: (String) -> Unit
) {
    var code by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("🔑", fontSize = tanweerTextSize(22f))
                Column {
                    Text(stringResource(R.string.profile_redeem_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(16f))
                    Text(stringResource(R.string.profile_redeem_subtitle), color = TextSecondary, fontSize = tanweerTextSize(11f))
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.profile_redeem_prompt), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)

                OutlinedTextField(
                    value = code,
                    onValueChange = { 
                        if (it.length <= 10) code = it 
                    },
                    placeholder = { Text(stringResource(R.string.profile_redeem_placeholder), fontSize = tanweerTextSize(14f), color = TextMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = CyanAccent,
                        unfocusedTextColor = TextPrimary
                    )
                )

                Text(
                    text = stringResource(R.string.profile_redeem_security_note),
                    fontSize = tanweerTextSize(10f),
                    color = TextMuted,
                    lineHeight = tanweerLineHeight(14f)
                )
            }
        },
        confirmButton = {
            GlassButton(
                text = stringResource(if (isSubmitting) R.string.profile_redeem_verifying else R.string.profile_redeem_submit),
                enabled = code.trim().replace("-", "").length == 8 && !isSubmitting,
                onClick = {
                    isSubmitting = true
                    onRedeem(code.trim())
                }
            )
        },
        dismissButton = {
            GlassOutlinedButton(text = stringResource(R.string.common_cancel), enabled = !isSubmitting, onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}

@Composable
fun RoleUpgradeRequestDialog(
    currentRole: Role,
    onDismiss: () -> Unit,
    onSubmit: (Role, String) -> Unit
) {
    var targetRole by remember { mutableStateOf(if (currentRole == Role.STUDENT) Role.MODERATOR else Role.TEACHER) }
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("🎓", fontSize = tanweerTextSize(22f))
                Column {
                    Text(stringResource(R.string.profile_upgrade_dialog_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(17f))
                    Text(stringResource(R.string.profile_upgrade_dialog_subtitle), color = TextSecondary, fontSize = tanweerTextSize(11f))
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.profile_upgrade_choose_role), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val isMod = targetRole == Role.MODERATOR
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isMod) CyanGlow else MidnightBackground)
                            .border(1.dp, if (isMod) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                            .clickable { targetRole = Role.MODERATOR }
                            .padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("🛡️", fontSize = tanweerTextSize(20f))
                            Text(stringResource(R.string.profile_upgrade_mod_title), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = if (isMod) CyanAccent else TextPrimary)
                            Text(stringResource(R.string.profile_upgrade_mod_sub), fontSize = tanweerTextSize(9f), color = TextSecondary)
                        }
                    }

                    val isTeacher = targetRole == Role.TEACHER
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isTeacher) CyanGlow else MidnightBackground)
                            .border(1.dp, if (isTeacher) CyanAccent else GlassBorderSubtle, RoundedCornerShape(10.dp))
                            .clickable { targetRole = Role.TEACHER }
                            .padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("🎓", fontSize = tanweerTextSize(20f))
                            Text(stringResource(R.string.profile_upgrade_teacher_title), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold, color = if (isTeacher) CyanAccent else TextPrimary)
                            Text(stringResource(R.string.profile_upgrade_teacher_sub), fontSize = tanweerTextSize(9f), color = TextSecondary)
                        }
                    }
                }

                Text(stringResource(R.string.profile_upgrade_reason_label), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = TextPrimary)
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    placeholder = { Text(stringResource(R.string.profile_upgrade_reason_placeholder), fontSize = tanweerTextSize(11f), color = TextMuted) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = GlassBorderSubtle,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    maxLines = 3
                )

                Text(
                    text = stringResource(R.string.profile_upgrade_equality_note),
                    fontSize = tanweerTextSize(10f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(14f)
                )
            }
        },
        confirmButton = {
            GlassButton(
                text = stringResource(R.string.profile_upgrade_send_btn),
                enabled = reason.isNotBlank(),
                onClick = { onSubmit(targetRole, reason.trim()) }
            )
        },
        dismissButton = {
            GlassOutlinedButton(text = stringResource(R.string.common_cancel), onClick = onDismiss)
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(18.dp)
    )
}

@Composable
fun StatItem(label: String, count: String, icon: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = icon, fontSize = tanweerTextSize(20f))
        Text(text = count, fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold, color = CyanAccent)
        Text(text = label, fontSize = tanweerTextSize(11f), color = TextSecondary)
    }
}

@Composable
fun BadgeItem(
    name: String,
    icon: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MidnightSurface)
            .border(1.dp, if (active) CyanGlow else GlassBorderSubtle, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = icon, fontSize = tanweerTextSize(22f))
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = name,
                fontSize = tanweerTextSize(11f),
                fontWeight = FontWeight.Bold,
                color = if (active) TextPrimary else TextMuted
            )
        }
    }
}
