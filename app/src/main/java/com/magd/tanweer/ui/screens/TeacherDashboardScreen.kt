package com.magd.tanweer.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.ExamItem
import com.magd.tanweer.data.model.HomeworkItem
import com.magd.tanweer.ui.NavigationTab
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*

@Composable
fun TeacherDashboardScreen(
    viewModel: TanweerViewModel
) {
    val dashboardData by viewModel.teacherDashboard.collectAsStateWithLifecycle()
    val dashboardError by viewModel.teacherDashboardError.collectAsStateWithLifecycle()
    val isLoading by viewModel.isTeacherDashboardLoading.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) } // 0: Overview & Stats, 1: Official Homeworks, 2: Official Exams
    var showCreateOfficialExamSheet by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
    ) {
        item {
            AttendanceDashboardEntryCard(isAdmin = false) {
                viewModel.setSubScreen(SubScreen.ATTENDANCE)
            }
        }

        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = EmeraldGreen.copy(alpha = 0.55f),
                onClick = { viewModel.setSubScreen(SubScreen.TANBOARD) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(EmeraldGreen.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Draw, contentDescription = null, tint = EmeraldGreen)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.tanboard_teacher_card_title),
                            fontSize = tanweerTextSize(14f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(R.string.tanboard_teacher_card_subtitle),
                            fontSize = tanweerTextSize(11f),
                            color = TextSecondary
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = EmeraldGreen)
                }
            }
        }

        // Teacher Hero Header
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = MidnightSurface,
                borderColor = CyanAccent.copy(alpha = 0.6f)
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
                                        Brush.linearGradient(listOf(CyanAccent.copy(alpha = 0.25f), EmeraldGreen.copy(alpha = 0.25f)))
                                    )
                                    .border(1.5.dp, CyanAccent, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("🎓", fontSize = tanweerTextSize(26f))
                            }
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = dashboardData?.teacher?.fullName ?: currentUser?.fullName ?: stringResource(R.string.teacher_default_name),
                                        fontSize = tanweerTextSize(17f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    GlassPill(
                                        text = stringResource(R.string.teacher_verified_badge),
                                        color = EmeraldGreen,
                                        bgColor = EmeraldGreen.copy(alpha = 0.15f)
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.teacher_subtitle),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary
                                )
                            }
                        }

                        IconButton(
                            onClick = { viewModel.loadTeacherDashboard() },
                            enabled = !isLoading,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(GlassSurface)
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.teacher_refresh_cd), tint = CyanAccent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Stats Grid
                    val stats = dashboardData?.stats
                    if (dashboardData != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TeacherStatCard(
                                title = stringResource(R.string.teacher_stat_homeworks),
                                count = formatVerifiedCount(stats?.officialHomeworksCount, stats != null),
                                icon = "📝",
                                color = CyanAccent,
                                modifier = Modifier.weight(1f)
                            )
                            TeacherStatCard(
                                title = stringResource(R.string.teacher_stat_exams),
                                count = formatVerifiedCount(stats?.officialExamsCount, stats != null),
                                icon = "📑",
                                color = WarmAmber,
                                modifier = Modifier.weight(1f)
                            )
                            TeacherStatCard(
                                title = stringResource(R.string.teacher_stat_answers),
                                count = formatVerifiedCount(stats?.teacherAnswersCount, stats != null),
                                icon = "⭐",
                                color = EmeraldGreen,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        if (dashboardData == null && isLoading) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                    Text(stringResource(R.string.teacher_loading), color = TextSecondary, modifier = Modifier.padding(12.dp))
                }
            }
        }
        if (!dashboardError.isNullOrBlank()) {
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.55f)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.teacher_load_error), color = WarmAmber, fontWeight = FontWeight.Bold)
                        Text(dashboardError ?: "", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        GlassButton(text = stringResource(R.string.common_retry), color = CyanAccent, textColor = TextOnAccent, onClick = { viewModel.loadTeacherDashboard() })
                    }
                }
            }
        }

        // Assigned profile-change requests are shown before teaching actions.
        item {
            ProfileChangeInboxSection(viewModel)
        }

        // Action Buttons Row
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassButton(
                        text = stringResource(R.string.teacher_add_hw_btn),
                        color = CyanAccent,
                        textColor = TextOnAccent,
                        onClick = { viewModel.openHomeworkComposer() },
                        modifier = Modifier.weight(1f)
                    )
                    GlassButton(
                        text = stringResource(R.string.teacher_add_exam_btn),
                        color = WarmAmber,
                        textColor = TextOnAccent,
                        onClick = { showCreateOfficialExamSheet = true },
                        modifier = Modifier.weight(1f)
                    )
                }
                GlassOutlinedButton(
                    text = stringResource(R.string.teacher_reports_btn),
                    borderColor = EmeraldGreen,
                    textColor = EmeraldGreen,
                    onClick = { viewModel.openTeacherReports() },
                    modifier = Modifier.fillMaxWidth()
                )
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
                    stringResource(R.string.teacher_tab_overview),
                    stringResource(R.string.teacher_tab_homeworks),
                    stringResource(R.string.teacher_tab_exams)
                ).forEachIndexed { index, title ->
                    val isSelected = selectedTab == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) CyanAccent else Color.Transparent)
                            .clickable { selectedTab = index }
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

        // Content based on selected Tab
        when (selectedTab) {
            0 -> {
                // Overview & Guidance
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = MidnightSurface
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = stringResource(R.string.teacher_guidelines_header),
                                fontSize = tanweerTextSize(14f),
                                fontWeight = FontWeight.Bold,
                                color = WarmAmber
                            )
                            TeacherGuidelineItem(
                                icon = "📌",
                                title = stringResource(R.string.teacher_guide_1_title),
                                desc = stringResource(R.string.teacher_guide_1_desc)
                            )
                            TeacherGuidelineItem(
                                icon = "💬",
                                title = stringResource(R.string.teacher_guide_2_title),
                                desc = stringResource(R.string.teacher_guide_2_desc)
                            )
                            TeacherGuidelineItem(
                                icon = "📅",
                                title = stringResource(R.string.teacher_guide_3_title),
                                desc = stringResource(R.string.teacher_guide_3_desc)
                            )
                            TeacherGuidelineItem(
                                icon = "✍️",
                                title = stringResource(R.string.teacher_guide_4_title),
                                desc = stringResource(R.string.teacher_guide_4_desc)
                            )
                        }
                    }
                }

                item {
                    Text(
                        text = stringResource(R.string.teacher_recent_hw_header),
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                }

                val recentHw = dashboardData?.recentHomeworks ?: emptyList()
                if (recentHw.isEmpty() && shouldShowConfirmedEmptyState(dashboardData != null, isLoading, dashboardError)) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Text(
                                text = stringResource(R.string.teacher_empty_hw_overview),
                                fontSize = tanweerTextSize(12f),
                                color = TextMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(12.dp)
                            )
                        }
                    }
                } else {
                    items(recentHw) { hw ->
                        OfficialHomeworkCard(hw = hw)
                    }
                }
            }

            1 -> {
                // Official Homeworks
                val recentHw = dashboardData?.recentHomeworks ?: emptyList()
                if (recentHw.isEmpty() && shouldShowConfirmedEmptyState(dashboardData != null, isLoading, dashboardError)) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Text(
                                text = stringResource(R.string.teacher_empty_hw_tab),
                                fontSize = tanweerTextSize(13f),
                                color = TextMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(recentHw) { hw ->
                        OfficialHomeworkCard(hw = hw)
                    }
                }
            }

            2 -> {
                // Official Exams
                val recentExams = dashboardData?.recentExams ?: emptyList()
                if (recentExams.isEmpty() && shouldShowConfirmedEmptyState(dashboardData != null, isLoading, dashboardError)) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                            Text(
                                text = stringResource(R.string.teacher_empty_exam_tab),
                                fontSize = tanweerTextSize(13f),
                                color = TextMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(recentExams) { exam ->
                        OfficialExamCard(exam = exam)
                    }
                }
            }
        }
    }

    if (showCreateOfficialExamSheet) {
        CreateOfficialExamSheet(
            onDismiss = { showCreateOfficialExamSheet = false },
            onCreated = {
                viewModel.loadTeacherDashboard()
                showCreateOfficialExamSheet = false
            },
            viewModel = viewModel
        )
    }
}

@Composable
fun TeacherStatCard(
    title: String,
    count: String,
    icon: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MidnightBackground.copy(alpha = 0.6f))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(icon, fontSize = tanweerTextSize(20f))
            Text(
                text = count,
                fontSize = tanweerTextSize(18f),
                fontWeight = FontWeight.Black,
                color = color
            )
            Text(
                text = title,
                fontSize = tanweerTextSize(10f),
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun TeacherGuidelineItem(
    icon: String,
    title: String,
    desc: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(icon, fontSize = tanweerTextSize(16f), modifier = Modifier.padding(top = 2.dp))
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(text = title, fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(text = desc, fontSize = tanweerTextSize(11f), color = TextSecondary, lineHeight = tanweerLineHeight(15f))
        }
    }
}

@Composable
fun OfficialHomeworkCard(hw: HomeworkItem) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = CyanAccent.copy(alpha = 0.4f)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(hw.subjectIcon, fontSize = tanweerTextSize(18f))
                    Text(
                        text = hw.subjectName.ifBlank { stringResource(R.string.teacher_hw_subject_fallback) },
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                }
                GlassPill(
                    text = stringResource(R.string.teacher_hw_official_badge),
                    color = EmeraldGreen,
                    bgColor = EmeraldGreen.copy(alpha = 0.15f)
                )
            }

            Text(
                text = hw.title,
                fontSize = tanweerTextSize(13f),
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )

            if (!hw.details.isNullOrBlank()) {
                Text(
                    text = hw.details,
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(15f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.teacher_hw_due, hw.dueDate),
                    fontSize = tanweerTextSize(10f),
                    color = WarmAmber
                )
                if (!hw.pageNumbers.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.teacher_hw_pages, hw.pageNumbers),
                        fontSize = tanweerTextSize(10f),
                        color = TextMuted
                    )
                }
            }
        }
    }
}

@Composable
fun OfficialExamCard(exam: ExamItem) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MidnightSurface,
        borderColor = WarmAmber.copy(alpha = 0.4f)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(exam.subjectIcon, fontSize = tanweerTextSize(18f))
                    Text(
                        text = exam.subjectName.ifBlank { stringResource(R.string.teacher_exam_subject_fallback) },
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = WarmAmber
                    )
                }
                GlassPill(
                    text = stringResource(R.string.teacher_exam_official_badge),
                    color = EmeraldGreen,
                    bgColor = EmeraldGreen.copy(alpha = 0.15f)
                )
            }

            Text(
                text = exam.title,
                fontSize = tanweerTextSize(13f),
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
            )

            if (!exam.requiredChapters.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.teacher_exam_chapters, localizedChapterListLabel(exam.requiredChapters)),
                    fontSize = tanweerTextSize(11f),
                    color = TextSecondary,
                    lineHeight = tanweerLineHeight(15f)
                )
            }

            Text(
                text = stringResource(R.string.teacher_exam_date, exam.examDate),
                fontSize = tanweerTextSize(10f),
                color = CyanAccent
            )
        }
    }
}



@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateOfficialExamSheet(
    onDismiss: () -> Unit,
    onCreated: () -> Unit,
    viewModel: TanweerViewModel
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val gradeSubjects = remember(currentUser?.gradeId) {
        com.magd.tanweer.data.model.SchoolHierarchy.getSubjectsForGrade(currentUser?.gradeId ?: 11)
    }

    var selectedSubjectId by remember { mutableStateOf(gradeSubjects.firstOrNull()?.id ?: "math") }
    var title by remember { mutableStateOf("") }
    var requiredChapters by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    val todayStr = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    var examDate by remember { mutableStateOf(todayStr) }
    var examType by remember { mutableStateOf("MONTHLY") }
    var isSubmitting by remember { mutableStateOf(false) }

    val examTypes = listOf(
        Pair("MONTHLY", stringResource(R.string.teacher_exam_type_monthly)),
        Pair("ORAL", stringResource(R.string.teacher_exam_type_oral)),
        Pair("MIDTERM", stringResource(R.string.teacher_exam_type_midterm)),
        Pair("FINAL", stringResource(R.string.teacher_exam_type_final))
    )

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isBlank()) {
                        android.widget.Toast.makeText(context, context.getString(R.string.teacher_exam_title_required), android.widget.Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    isSubmitting = true
                    viewModel.addExam(
                        subjectId = selectedSubjectId,
                        title = title.trim(),
                        requiredChapters = requiredChapters.trim().ifEmpty { null },
                        notes = notes.trim().ifEmpty { null },
                        examDate = examDate,
                        examType = examType,
                        isOfficial = true,
                        onResult = { res ->
                            isSubmitting = false
                            if (res.isSuccess) {
                                android.widget.Toast.makeText(context, context.getString(R.string.teacher_exam_created_toast), android.widget.Toast.LENGTH_LONG).show()
                                onCreated()
                            } else {
                                android.widget.Toast.makeText(context, res.exceptionOrNull()?.message ?: context.getString(R.string.teacher_exam_save_error), android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = WarmAmber),
                enabled = !isSubmitting
            ) {
                Text(stringResource(if (isSubmitting) R.string.teacher_exam_inserting else R.string.teacher_exam_insert_btn), color = TextOnAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) {
                Text(stringResource(R.string.common_cancel), color = TextSecondary)
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("📑", fontSize = tanweerTextSize(22f))
                Column {
                    Text(stringResource(R.string.teacher_exam_sheet_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold, color = TextPrimary)
                    Text(stringResource(R.string.teacher_exam_sheet_subtitle), fontSize = tanweerTextSize(11f), color = WarmAmber)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Subject selector
                Text(stringResource(R.string.teacher_exam_choose_subject), fontSize = tanweerTextSize(12f), color = TextMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    gradeSubjects.forEach { subj ->
                        val isSelected = subj.id == selectedSubjectId
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) WarmAmber else GlassSurface)
                                .clickable { selectedSubjectId = subj.id }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${subj.icon} ${subj.name}",
                                fontSize = tanweerTextSize(12f),
                                color = if (isSelected) TextOnAccent else TextSecondary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                // Exam Type Selector
                Text(stringResource(R.string.teacher_exam_choose_type), fontSize = tanweerTextSize(12f), color = TextMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    examTypes.forEach { (typeKey, typeLabel) ->
                        val isSelected = examType == typeKey
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSelected) RubyRed else GlassSurface)
                                .clickable { examType = typeKey }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = typeLabel,
                                fontSize = tanweerTextSize(11f),
                                color = if (isSelected) TextOnAccent else TextSecondary,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.teacher_exam_title_label)) },
                    placeholder = { Text(stringResource(R.string.teacher_exam_title_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = examDate,
                    onValueChange = { examDate = it },
                    label = { Text(stringResource(R.string.teacher_exam_date_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = requiredChapters,
                    onValueChange = { requiredChapters = it },
                    label = { Text(stringResource(R.string.teacher_exam_chapters_label)) },
                    placeholder = { Text(stringResource(R.string.teacher_exam_chapters_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.teacher_exam_notes_label)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(16.dp)
    )
}

