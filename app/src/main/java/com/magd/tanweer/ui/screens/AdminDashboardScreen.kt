package com.magd.tanweer.ui.screens

import com.magd.tanweer.R

import com.magd.tanweer.ui.theme.tanweerTextSize
import com.magd.tanweer.ui.theme.tanweerLineHeight

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.SchoolStats
import com.magd.tanweer.data.model.TeacherAssignmentItem
import com.magd.tanweer.data.model.UserBrief
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.GlassSurface
import com.magd.tanweer.ui.theme.MidnightBackground
import com.magd.tanweer.ui.theme.MidnightSurface
import com.magd.tanweer.ui.theme.TextMuted
import com.magd.tanweer.ui.theme.TextPrimary
import com.magd.tanweer.ui.theme.TextSecondary
import com.magd.tanweer.ui.theme.WarmAmber

private enum class AdminStudentActionType {
    CHANGE_STATUS,
    REMOVE_FROM_CLASS
}

private data class AdminStudentAction(
    val student: UserBrief,
    val type: AdminStudentActionType,
    val newStatus: String = ""
)

@Composable
fun AdminDashboardScreen(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val dashboardData by viewModel.adminDashboard.collectAsStateWithLifecycle()
    val dashboardError by viewModel.adminDashboardError.collectAsStateWithLifecycle()
    val isLoading by viewModel.isAdminDashboardLoading.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showBroadcastDialog by rememberSaveable { mutableStateOf(false) }
    var broadcastTitle by rememberSaveable { mutableStateOf("") }
    var broadcastContent by rememberSaveable { mutableStateOf("") }
    var isPublishingBroadcast by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<AdminStudentAction?>(null) }
    var isActionInProgress by remember { mutableStateOf(false) }

    val allStudents = dashboardData?.students.orEmpty()
    val filteredStudents = remember(allStudents, searchQuery) {
        allStudents.filter { student -> student.matchesAdminSearch(searchQuery) }
    }
    val totalStudents = dashboardData?.stats?.totalStudents
    val studentCountSummary = dashboardData?.let {
        "${filteredStudents.size} / ${totalStudents?.toString() ?: "—"}"
    } ?: "—"

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 64.dp)
    ) {
        item {
            AttendanceDashboardEntryCard(isAdmin = true) {
                viewModel.setSubScreen(com.magd.tanweer.ui.SubScreen.ATTENDANCE)
            }
        }
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = Color(0xFFFFD700).copy(alpha = 0.55f)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dashboardData?.school?.name ?: stringResource(R.string.event_school_admin_name),
                                color = WarmAmber,
                                fontSize = tanweerTextSize(17f),
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.admin_dashboard_subtitle),
                                color = TextPrimary,
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = currentUser?.fullName?.let { stringResource(R.string.admin_welcome_user, it) }
                                    ?: stringResource(R.string.admin_manage_students_subtitle),
                                color = TextSecondary,
                                fontSize = tanweerTextSize(10f)
                            )
                        }
                        IconButton(
                            onClick = { viewModel.loadAdminDashboard() },
                            enabled = !isLoading,
                            modifier = Modifier.size(38.dp)
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(19.dp),
                                    strokeWidth = 2.dp,
                                    color = CyanAccent
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.admin_refresh_cd),
                                    tint = CyanAccent
                                )
                            }
                        }
                    }

                    val stats = dashboardData?.stats
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard(
                            title = stringResource(R.string.admin_stat_students),
                            value = stats?.totalStudents?.toString() ?: "—",
                            modifier = Modifier.weight(1f),
                            accent = CyanAccent
                        )
                        AdminStatCard(
                            title = stringResource(R.string.admin_stat_disabled),
                            value = stats?.totalDisabledUsers?.toString() ?: "—",
                            modifier = Modifier.weight(1f),
                            accent = WarmAmber
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminStatCard(
                            title = stringResource(R.string.admin_stat_all_accounts),
                            value = stats?.totalUsers?.toString() ?: "—",
                            modifier = Modifier.weight(1f),
                            accent = TextPrimary
                        )
                        AdminStatCard(
                            title = stringResource(R.string.admin_stat_groups),
                            value = stats?.totalGroups?.toString() ?: "—",
                            modifier = Modifier.weight(1f),
                            accent = EmeraldGreen
                        )
                    }

                    GlassButton(
                        text = stringResource(R.string.admin_broadcast_cta),
                        onClick = { showBroadcastDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            ProfileChangeInboxSection(viewModel)
        }

        item {
            AdminTeacherAssignmentsSection(viewModel)
        }

        val schoolTeachers = dashboardData?.teachers.orEmpty()
        val schoolModerators = dashboardData?.moderators.orEmpty()
        val schoolAdmins = dashboardData?.admins.orEmpty()

        adminStaffSection(R.string.admin_staff_teachers, R.string.admin_staff_teacher, schoolTeachers, CyanAccent, "teacher")
        adminStaffSection(R.string.admin_staff_moderators, R.string.admin_staff_moderator, schoolModerators, EmeraldGreen, "moderator")
        adminStaffSection(R.string.admin_staff_admins, R.string.admin_staff_admin, schoolAdmins, WarmAmber, "admin")

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.admin_students_section_title),
                            color = TextPrimary,
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold
                        )
                        GlassPill(
                            text = studentCountSummary,
                            color = CyanAccent,
                            bgColor = CyanAccent.copy(alpha = 0.12f)
                        )
                    }
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.admin_students_search_label)) }
                    )
                    Text(
                        text = stringResource(R.string.admin_students_hint),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(10f)
                    )
                }
            }
        }

        if (isLoading && dashboardData == null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            }
        }

        if (!dashboardError.isNullOrBlank()) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = MidnightSurface,
                    borderColor = WarmAmber.copy(alpha = 0.55f)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.admin_load_error_title), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(dashboardError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        OutlinedButton(onClick = { viewModel.loadAdminDashboard() }) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                }
            }
        } else if (dashboardData != null && filteredStudents.isEmpty()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                    Text(
                        text = if (allStudents.isEmpty()) stringResource(R.string.admin_no_students_server)
                        else stringResource(R.string.admin_no_search_results),
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        color = TextSecondary,
                        textAlign = TextAlign.Center,
                        fontSize = tanweerTextSize(12f)
                    )
                }
            }
        } else if (dashboardData != null) {
            items(filteredStudents, key = { it.id }) { student ->
                AdminStudentCard(
                    student = student,
                    onToggleStatus = {
                        val nextStatus = if (student.status.equals("DISABLED", ignoreCase = true)) "ACTIVE" else "DISABLED"
                        pendingAction = AdminStudentAction(
                            student = student,
                            type = AdminStudentActionType.CHANGE_STATUS,
                            newStatus = nextStatus
                        )
                    },
                    onRemoveFromClass = {
                        pendingAction = AdminStudentAction(
                            student = student,
                            type = AdminStudentActionType.REMOVE_FROM_CLASS
                        )
                    }
                )
            }
            if (totalStudents != null && totalStudents > allStudents.size) {
                item {
                    Text(
                        text = stringResource(R.string.admin_students_truncated_notice, allStudents.size, totalStudents),
                        color = TextMuted,
                        fontSize = tanweerTextSize(10f),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showBroadcastDialog) {
        AlertDialog(
            onDismissRequest = { if (!isPublishingBroadcast) showBroadcastDialog = false },
            title = { Text(stringResource(R.string.admin_broadcast_dialog_title), color = WarmAmber) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = broadcastTitle,
                        onValueChange = { broadcastTitle = it },
                        label = { Text(stringResource(R.string.admin_broadcast_title_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = broadcastContent,
                        onValueChange = { broadcastContent = it },
                        label = { Text(stringResource(R.string.admin_broadcast_body_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val title = broadcastTitle.trim()
                        val body = broadcastContent.trim()
                        if (title.isBlank() || body.isBlank() || isPublishingBroadcast) return@Button
                        isPublishingBroadcast = true
                        viewModel.publishSchoolAnnouncement(title, body) { success, message ->
                            isPublishingBroadcast = false
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            if (success) {
                                showBroadcastDialog = false
                                broadcastTitle = ""
                                broadcastContent = ""
                                viewModel.loadAdminDashboard()
                            }
                        }
                    },
                    enabled = !isPublishingBroadcast && broadcastTitle.isNotBlank() && broadcastContent.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFFD700),
                        contentColor = MidnightBackground
                    )
                ) {
                    if (isPublishingBroadcast) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MidnightBackground
                        )
                    } else {
                        Text(stringResource(R.string.admin_broadcast_publish_btn))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showBroadcastDialog = false },
                    enabled = !isPublishingBroadcast
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            containerColor = MidnightSurface
        )
    }

    pendingAction?.let { action ->
        val isRemoving = action.type == AdminStudentActionType.REMOVE_FROM_CLASS
        val isDisabling = action.newStatus == "DISABLED"
        AlertDialog(
            onDismissRequest = { if (!isActionInProgress) pendingAction = null },
            title = {
                Text(
                    text = when {
                        isRemoving -> stringResource(R.string.admin_remove_student_title)
                        isDisabling -> stringResource(R.string.admin_disable_student_title)
                        else -> stringResource(R.string.admin_enable_student_title)
                    },
                    color = WarmAmber
                )
            },
            text = {
                Text(
                    text = when {
                        isRemoving -> stringResource(R.string.admin_remove_student_msg, action.student.full_name)
                        isDisabling -> stringResource(R.string.admin_disable_student_msg, action.student.full_name)
                        else -> stringResource(R.string.admin_enable_student_msg, action.student.full_name)
                    },
                    color = TextSecondary,
                    fontSize = tanweerTextSize(12f)
                )
            },
            confirmButton = {
                Button(
                    enabled = !isActionInProgress,
                    onClick = {
                        isActionInProgress = true
                        val callback: (Boolean, String) -> Unit = { success, message ->
                            isActionInProgress = false
                            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            if (success) pendingAction = null
                        }
                        when (action.type) {
                            AdminStudentActionType.CHANGE_STATUS ->
                                viewModel.setSchoolStudentStatus(action.student.id, action.newStatus, callback)
                            AdminStudentActionType.REMOVE_FROM_CLASS ->
                                viewModel.removeStudentFromClass(action.student.id, callback)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRemoving) WarmAmber else CyanAccent,
                        contentColor = MidnightBackground
                    )
                ) {
                    if (isActionInProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MidnightBackground
                        )
                    } else {
                        Text(stringResource(R.string.common_confirm))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingAction = null },
                    enabled = !isActionInProgress
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            containerColor = MidnightSurface
        )
    }
}

@Composable
private fun AdminStatCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    accent: Color
) {
    GlassCard(
        modifier = modifier,
        backgroundColor = GlassSurface
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = TextSecondary, fontSize = tanweerTextSize(10f))
            Text(value, color = accent, fontSize = tanweerTextSize(19f), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AdminStudentCard(
    student: UserBrief,
    onToggleStatus: () -> Unit,
    onRemoveFromClass: () -> Unit
) {
    val isDisabled = student.status.equals("DISABLED", ignoreCase = true)
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = if (isDisabled) WarmAmber.copy(alpha = 0.45f) else CyanAccent.copy(alpha = 0.25f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(CyanAccent.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = student.full_name.take(1),
                        color = CyanAccent,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(16f)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(student.full_name, color = TextPrimary, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.admin_staff_phone, student.phone_number), color = TextSecondary, fontSize = tanweerTextSize(10f))
                    Text(
                        text = if (student.grade_id > 0 && student.section_id.isNotBlank())
                            stringResource(R.string.admin_staff_class_scope, student.grade_id, student.section_id)
                        else stringResource(R.string.admin_student_incomplete_class),
                        color = TextMuted,
                        fontSize = tanweerTextSize(10f)
                    )
                }
                GlassPill(
                    text = stringResource(if (isDisabled) R.string.admin_status_disabled else R.string.admin_status_active),
                    color = if (isDisabled) WarmAmber else EmeraldGreen,
                    bgColor = (if (isDisabled) WarmAmber else EmeraldGreen).copy(alpha = 0.12f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TextButton(
                    onClick = onToggleStatus,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (isDisabled) EmeraldGreen else WarmAmber
                    )
                ) {
                    Text(stringResource(if (isDisabled) R.string.admin_reactivate_btn else R.string.admin_disable_btn), fontSize = tanweerTextSize(11f))
                }
                OutlinedButton(
                    onClick = onRemoveFromClass,
                    modifier = Modifier.weight(1f),
                    enabled = student.grade_id > 0 && student.section_id.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(stringResource(R.string.admin_remove_from_class_btn), fontSize = tanweerTextSize(11f))
                }
            }
        }
    }
}

private fun LazyListScope.adminStaffSection(
    titleRes: Int,
    roleLabelRes: Int,
    staff: List<UserBrief>,
    accent: Color,
    keyPrefix: String
) {
    if (staff.isEmpty()) return

    item(key = "$keyPrefix-section") {
        val title = stringResource(titleRes)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = accent, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold)
            GlassPill(
                text = staff.size.toString(),
                color = accent,
                bgColor = accent.copy(alpha = 0.12f)
            )
        }
    }

    items(staff, key = { "$keyPrefix-${it.id}" }) { member ->
        AdminStaffCard(member = member, roleLabelRes = roleLabelRes, accent = accent)
    }
}

@Composable
private fun AdminStaffCard(member: UserBrief, roleLabelRes: Int, accent: Color) {
    val roleLabel = stringResource(roleLabelRes)
    val subtitle = if (member.grade_id > 0 && member.section_id.isNotBlank()) {
        stringResource(R.string.admin_staff_class_scope, member.grade_id, member.section_id)
    } else {
        stringResource(R.string.admin_staff_group_scope, member.active_group_count)
    }
    val isDisabled = member.status.equals("DISABLED", ignoreCase = true)

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = accent.copy(alpha = 0.22f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(accent.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = member.full_name.take(1),
                    color = accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(15f)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(member.full_name, color = TextPrimary, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.admin_staff_phone, member.phone_number), color = TextSecondary, fontSize = tanweerTextSize(10f))
                Text(subtitle, color = TextMuted, fontSize = tanweerTextSize(10f))
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                GlassPill(text = roleLabel, color = accent, bgColor = accent.copy(alpha = 0.12f))
                GlassPill(
                    text = stringResource(if (isDisabled) R.string.admin_status_disabled else R.string.admin_status_active),
                    color = if (isDisabled) WarmAmber else EmeraldGreen,
                    bgColor = (if (isDisabled) WarmAmber else EmeraldGreen).copy(alpha = 0.12f)
                )
            }
        }
    }
}
private fun UserBrief.matchesAdminSearch(query: String): Boolean {
    val value = query.trim()
    if (value.isBlank()) return true
    return full_name.contains(value, ignoreCase = true) ||
        phone_number.contains(value, ignoreCase = true) ||
        grade_id.toString().contains(value, ignoreCase = true) ||
        section_id.contains(value, ignoreCase = true) ||
        status.contains(value, ignoreCase = true)
}

@Composable
private fun AdminTeacherAssignmentsSection(viewModel: TanweerViewModel) {
    val context = LocalContext.current
    val meta by viewModel.adminTaMeta.collectAsStateWithLifecycle()
    val assignments by viewModel.adminTeacherAssignments.collectAsStateWithLifecycle()
    val auditReport by viewModel.adminTaAuditReport.collectAsStateWithLifecycle()
    val isLoading by viewModel.isAdminTaLoading.collectAsStateWithLifecycle()
    val errorMsg by viewModel.adminTaError.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadAdminTeacherAssignments()
    }

    var showAddDialog by remember { mutableStateOf(false) }
    var showAuditExpanded by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TeacherAssignmentItem?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    var selectedTeacherId by remember { mutableStateOf("") }
    var selectedGroupId by remember { mutableStateOf("") }
    var selectedSubjectId by remember { mutableStateOf("") }
    var assignReason by remember { mutableStateOf("") }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_teacher_assignments_section"),
        backgroundColor = MidnightSurface,
        borderColor = CyanAccent.copy(alpha = 0.35f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.hw_v2_admin_assignments_title),
                        color = CyanAccent,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.admin_ta_subtitle),
                        color = TextSecondary,
                        fontSize = tanweerTextSize(10f)
                    )
                }
                IconButton(
                    onClick = { viewModel.loadAdminTeacherAssignments() },
                    enabled = !isLoading,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.admin_ta_refresh_cd), tint = CyanAccent)
                    }
                }
            }

            if (!errorMsg.isNullOrBlank()) {
                Text(errorMsg.orEmpty(), color = WarmAmber, fontSize = tanweerTextSize(11f))
            }

            val audit = auditReport
            if (audit != null) {
                val uncoveredCount = audit.uncoveredSubjectsInActiveSchedules.size
                val unassignedCount = audit.unassignedTeachers.size
                val missingMemberCount = audit.assignmentsMissingMembership.size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GlassPill(
                        text = stringResource(R.string.admin_ta_assigned_pill, assignments.size),
                        color = EmeraldGreen,
                        bgColor = EmeraldGreen.copy(alpha = 0.12f)
                    )
                    GlassPill(
                        text = stringResource(R.string.admin_ta_uncovered_pill, uncoveredCount),
                        color = if (uncoveredCount > 0) WarmAmber else EmeraldGreen,
                        bgColor = (if (uncoveredCount > 0) WarmAmber else EmeraldGreen).copy(alpha = 0.12f)
                    )
                    GlassPill(
                        text = stringResource(R.string.admin_ta_unassigned_pill, unassignedCount),
                        color = if (unassignedCount > 0) WarmAmber else CyanAccent,
                        bgColor = (if (unassignedCount > 0) WarmAmber else CyanAccent).copy(alpha = 0.12f)
                    )
                }
                if (missingMemberCount > 0) {
                    GlassPill(
                        text = stringResource(R.string.admin_ta_missing_member_pill, missingMemberCount),
                        color = WarmAmber,
                        bgColor = WarmAmber.copy(alpha = 0.12f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val currentMeta = meta
                        if (selectedTeacherId.isBlank()) {
                            selectedTeacherId = currentMeta?.teachers?.firstOrNull()?.id.orEmpty()
                        }
                        if (selectedGroupId.isBlank()) {
                            selectedGroupId = currentMeta?.groups?.firstOrNull()?.id.orEmpty()
                        }
                        if (selectedSubjectId.isBlank()) {
                            selectedSubjectId = currentMeta?.subjects?.firstOrNull()?.id.orEmpty()
                        }
                        showAddDialog = true
                    },
                    enabled = (meta?.teachers?.isNotEmpty() == true) && (meta?.groups?.isNotEmpty() == true),
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("admin_add_teacher_assignment_btn")
                ) {
                    Text(stringResource(R.string.hw_v2_admin_assignments_add), fontSize = tanweerTextSize(11f), fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { showAuditExpanded = !showAuditExpanded },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("admin_toggle_audit_report_btn")
                ) {
                    Text(stringResource(if (showAuditExpanded) R.string.admin_ta_hide_audit else R.string.admin_ta_show_audit), fontSize = tanweerTextSize(11f))
                }
            }

            if (assignments.isEmpty() && !isLoading) {
                Text(
                    text = stringResource(R.string.admin_ta_empty),
                    color = TextMuted,
                    fontSize = tanweerTextSize(11f)
                )
            } else {
                assignments.take(15).forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(GlassSurface, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${item.teacherName.ifBlank { item.teacherId }} • ${item.subjectName.ifBlank { item.subjectId }}",
                                color = TextPrimary,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.groupName.ifBlank { stringResource(R.string.admin_ta_group_fallback, item.groupId) },
                                color = TextSecondary,
                                fontSize = tanweerTextSize(10f)
                            )
                        }
                        TextButton(
                            onClick = { pendingDelete = item },
                            modifier = Modifier.minimumInteractiveComponentSize(),
                            colors = ButtonDefaults.textButtonColors(contentColor = WarmAmber)
                        ) {
                            Text(stringResource(R.string.admin_ta_remove_btn), fontSize = tanweerTextSize(11f))
                        }
                    }
                }
            }

            if (showAuditExpanded && audit != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MidnightBackground.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(stringResource(R.string.admin_ta_audit_details_title), color = WarmAmber, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                    if (audit.uncoveredSubjectsInActiveSchedules.isNotEmpty()) {
                        Text(stringResource(R.string.admin_ta_audit_uncovered_header), color = TextSecondary, fontSize = tanweerTextSize(11f), fontWeight = FontWeight.SemiBold)
                        audit.uncoveredSubjectsInActiveSchedules.take(8).forEach { gap ->
                            Text("• ${gap.groupName} — ${gap.subjectName}", color = TextPrimary, fontSize = tanweerTextSize(10.5f))
                        }
                    }
                    if (audit.unassignedTeachers.isNotEmpty()) {
                        Text(stringResource(R.string.admin_ta_audit_unassigned_header), color = TextSecondary, fontSize = tanweerTextSize(11f), fontWeight = FontWeight.SemiBold)
                        audit.unassignedTeachers.take(8).forEach { teacher ->
                            Text("• ${teacher.fullName}", color = TextPrimary, fontSize = tanweerTextSize(10.5f))
                        }
                    }
                    if (audit.assignmentsMissingMembership.isNotEmpty()) {
                        Text(stringResource(R.string.admin_ta_audit_missing_header), color = TextSecondary, fontSize = tanweerTextSize(11f), fontWeight = FontWeight.SemiBold)
                        audit.assignmentsMissingMembership.take(6).forEach { miss ->
                            Text("• ${miss.teacherName.ifBlank { miss.teacherId }} (${miss.groupName.ifBlank { miss.groupId }})", color = TextPrimary, fontSize = tanweerTextSize(10.5f))
                        }
                    }
                    if (audit.recentAuditLogs.isNotEmpty()) {
                        Text(stringResource(R.string.admin_ta_audit_logs_header), color = TextSecondary, fontSize = tanweerTextSize(11f), fontWeight = FontWeight.SemiBold)
                        audit.recentAuditLogs.take(5).forEach { log ->
                            Text("• ${log.action}: ${log.actorName.ifBlank { log.actorId }} ${log.details.orEmpty()}", color = TextMuted, fontSize = tanweerTextSize(10f))
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        val currentMeta = meta
        val teachers = currentMeta?.teachers.orEmpty()
        val groups = currentMeta?.groups.orEmpty()
        val subjects = currentMeta?.subjects.orEmpty()
        AlertDialog(
            onDismissRequest = { if (!isSaving) showAddDialog = false },
            title = { Text(stringResource(R.string.hw_v2_admin_assignments_add), color = CyanAccent) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.admin_ta_choose_teacher), color = TextSecondary, fontSize = tanweerTextSize(11f))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(teachers, key = { it.id }) { t ->
                            val selected = t.id == selectedTeacherId
                            OutlinedButton(
                                onClick = { selectedTeacherId = t.id },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) CyanAccent.copy(alpha = 0.2f) else Color.Transparent,
                                    contentColor = if (selected) CyanAccent else TextPrimary
                                )
                            ) {
                                Text(t.fullName, fontSize = tanweerTextSize(11f))
                            }
                        }
                    }
                    Text(stringResource(R.string.admin_ta_choose_group), color = TextSecondary, fontSize = tanweerTextSize(11f))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(groups, key = { it.id }) { g ->
                            val selected = g.id == selectedGroupId
                            OutlinedButton(
                                onClick = { selectedGroupId = g.id },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) CyanAccent.copy(alpha = 0.2f) else Color.Transparent,
                                    contentColor = if (selected) CyanAccent else TextPrimary
                                )
                            ) {
                                Text(g.name, fontSize = tanweerTextSize(11f))
                            }
                        }
                    }
                    Text(stringResource(R.string.admin_ta_choose_subject), color = TextSecondary, fontSize = tanweerTextSize(11f))
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(subjects, key = { it.id }) { s ->
                            val selected = s.id == selectedSubjectId
                            OutlinedButton(
                                onClick = { selectedSubjectId = s.id },
                                modifier = Modifier.minimumInteractiveComponentSize(),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) CyanAccent.copy(alpha = 0.2f) else Color.Transparent,
                                    contentColor = if (selected) CyanAccent else TextPrimary
                                )
                            ) {
                                Text(s.nameAr, fontSize = tanweerTextSize(11f))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = assignReason,
                        onValueChange = { assignReason = it },
                        label = { Text(stringResource(R.string.admin_ta_reason_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSaving && selectedTeacherId.isNotBlank() && selectedGroupId.isNotBlank() && selectedSubjectId.isNotBlank(),
                    onClick = {
                        isSaving = true
                        viewModel.createAdminTeacherAssignment(
                            teacherId = selectedTeacherId,
                            groupId = selectedGroupId,
                            subjectId = selectedSubjectId,
                            reason = assignReason.trim().takeIf { it.isNotBlank() }
                        ) { ok, msg ->
                            isSaving = false
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (ok) {
                                showAddDialog = false
                                assignReason = ""
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = MidnightBackground)
                ) {
                    Text(stringResource(if (isSaving) R.string.admin_ta_saving else R.string.admin_ta_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }, enabled = !isSaving) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            containerColor = MidnightSurface
        )
    }

    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!isSaving) pendingDelete = null },
            title = { Text(stringResource(R.string.admin_ta_delete_title), color = WarmAmber) },
            text = {
                Text(
                    stringResource(
                        R.string.admin_ta_delete_confirm_msg,
                        item.teacherName.ifBlank { item.teacherId },
                        item.subjectName.ifBlank { item.subjectId },
                        item.groupName.ifBlank { item.groupId }
                    ),
                    color = TextSecondary,
                    fontSize = tanweerTextSize(12f)
                )
            },
            confirmButton = {
                Button(
                    enabled = !isSaving,
                    onClick = {
                        isSaving = true
                        viewModel.deleteAdminTeacherAssignment(item.id) { ok, msg ->
                            isSaving = false
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (ok) pendingDelete = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = WarmAmber, contentColor = MidnightBackground)
                ) {
                    Text(stringResource(R.string.admin_ta_delete_confirm_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }, enabled = !isSaving) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            containerColor = MidnightSurface
        )
    }
}
