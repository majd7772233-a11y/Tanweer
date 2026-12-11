package com.magd.tanweer.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.data.model.ContentItem
import com.magd.tanweer.data.model.ScheduleSlot
import com.magd.tanweer.data.model.SyncState
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.ui.NavigationTab
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.HomeworkTaskKind
import com.magd.tanweer.util.HomeworkTaskTypePolicy
import com.magd.tanweer.util.ExtraLessonGroup
import com.magd.tanweer.util.HomeLessonSectionsPolicy
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun HomeScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val homeSyncState by viewModel.homeSyncState.collectAsStateWithLifecycle()
    val scheduleSyncState by viewModel.scheduleSyncState.collectAsStateWithLifecycle()
    val homeworkSyncState by viewModel.homeworkSyncState.collectAsStateWithLifecycle()
    val examsSyncState by viewModel.examsSyncState.collectAsStateWithLifecycle()
    var activeViewingContent by remember { mutableStateOf<ContentItem?>(null) }
    val todayDate = remember { TanweerViewModel.getTodayDateString() }
    val isWeekend = remember { TanweerViewModel.isWeekend() }
    val dayOfWeek = remember { TanweerViewModel.getDayOfWeekIndex() }
    val effectiveDayForSlots = if (isWeekend) -1 else dayOfWeek

    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()
    val scopedHomeSyncState = syncStateForScope(homeSyncState, groupSyncScopeIds[GroupSyncSource.HOME], activeGroupId)
    val scopedScheduleSyncState = syncStateForScope(scheduleSyncState, groupSyncScopeIds[GroupSyncSource.SCHEDULE], activeGroupId)
    val scopedHomeworkSyncState = syncStateForScope(homeworkSyncState, groupSyncScopeIds[GroupSyncSource.HOMEWORKS], activeGroupId)
    val scopedExamsSyncState = syncStateForScope(examsSyncState, groupSyncScopeIds[GroupSyncSource.EXAMS], activeGroupId)
    val shouldShowCatchUpCard by viewModel.shouldShowCatchUpCard.collectAsStateWithLifecycle()
    val lastOpenDate by viewModel.lastOpenDate.collectAsStateWithLifecycle()

    val slots: List<ScheduleSlot> by remember(activeGroupId, effectiveDayForSlots, isWeekend) {
        if (isWeekend) {
            kotlinx.coroutines.flow.flowOf(emptyList<ScheduleSlot>())
        } else {
            viewModel.repository.getScheduleSlots(activeGroupId, effectiveDayForSlots)
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val todayContents by viewModel.repository.getDayContents(activeGroupId, todayDate)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val homeworks by viewModel.repository.getHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val exams by viewModel.repository.getExams(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val events by viewModel.repository.getEvents(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val hasHomeworkSnapshot = homeworks.isNotEmpty() || hasAuthoritativeSnapshot(scopedHomeworkSyncState)
    val hasExamSnapshot = exams.isNotEmpty() || hasAuthoritativeSnapshot(scopedExamsSyncState)
    val hasDocumentationSnapshot =
        hasAuthoritativeSnapshot(scopedHomeSyncState) && hasAuthoritativeSnapshot(scopedScheduleSyncState)

    val schoolAnnouncements = remember(events) {
        events.asSequence()
            .filter { it.groupId == "all" && it.category.equals("ANNOUNCEMENT", ignoreCase = true) }
            .sortedByDescending { it.createdAt }
            .take(3)
            .toList()
    }

    val dailyPlanItems by viewModel.getDailyPlanForDate(todayDate)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // Group academic subjects scheduled for today by subjectId (distinct subjects)
    val scheduledAcademicSubjects = remember(slots) {
        slots.filter { isAcademicSubjectRequiringDocumentation(it) }
            .groupBy { it.subjectId }
    }

    // Room/API reconciliation can briefly expose the same content row twice.
    // Deduplicate once so it cannot inflate either the scheduled or extra section.
    val uniqueTodayContents = remember(todayContents) {
        HomeLessonSectionsPolicy.uniqueByContentId(todayContents)
    }

    val documentedSubjectIds = remember(uniqueTodayContents) {
        uniqueTodayContents.map { it.subjectId }.toSet()
    }

    val documentedSubjectsMap = remember(scheduledAcademicSubjects, documentedSubjectIds) {
        scheduledAcademicSubjects.filterKeys { documentedSubjectIds.contains(it) }
    }

    val pendingSubjectsMap = remember(scheduledAcademicSubjects, documentedSubjectIds) {
        scheduledAcademicSubjects.filterKeys { !documentedSubjectIds.contains(it) }
    }

    val extraLessonGroups = remember(scheduledAcademicSubjects, uniqueTodayContents) {
        HomeLessonSectionsPolicy.extraLessons(
            scheduledSubjectIds = scheduledAcademicSubjects.keys,
            contents = uniqueTodayContents
        )
    }

    val totalSubjectsCount = scheduledAcademicSubjects.size
    val docCount = documentedSubjectsMap.size
    val progressPercent = if (totalSubjectsCount == 0) 0f else (docCount.toFloat() / totalSubjectsCount.toFloat())

    val pendingHomeworkCount = homeworks.count {
        !it.isCompleted && HomeworkTaskTypePolicy.isHomework(it.taskType)
    }
    val pendingProjectCount = homeworks.count {
        !it.isCompleted && HomeworkTaskTypePolicy.isTask(it.taskType)
    }
    val pendingOtherAssignmentCount = homeworks.count {
        !it.isCompleted && HomeworkTaskTypePolicy.classify(it.taskType) == HomeworkTaskKind.UNKNOWN
    }
    val upcomingExamsCount = remember(exams, todayDate) {
        exams.count { it.examDate >= todayDate }
    }

    val nearestExam = remember(exams, todayDate) {
        exams.filter { it.examDate >= todayDate }.minByOrNull { it.examDate }
    }

    val nearestExamDaysLeft = remember(nearestExam, todayDate) {
        if (nearestExam == null) null
        else {
            try {
                val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val d1 = sdf.parse(todayDate)
                val d2 = sdf.parse(nearestExam.examDate)
                if (d1 != null && d2 != null) {
                    val diff = (d2.time - d1.time) / (1000 * 60 * 60 * 24)
                    diff.toInt()
                } else null
            } catch (_: Exception) { null }
        }
    }

    val gradeName = currentUser?.gradeId?.let { SchoolHierarchy.getGradeName(it) }
        ?: stringResource(R.string.home_grade_fallback)
    val sectionAr = currentUser?.sectionId?.let { SchoolHierarchy.getSectionArabicName(it) } ?: ""
    val studentFirstName = currentUser?.fullName?.split(" ")?.firstOrNull()
        ?: stringResource(R.string.home_student_fallback)

    // Time of day dynamic greeting ticker
    var currentTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            currentTimeMs = System.currentTimeMillis()
        }
    }

    val currentCalendar = remember(currentTimeMs) {
        val cal = Calendar.getInstance()
        cal.timeInMillis = currentTimeMs
        cal
    }
    val currentHour = remember(currentCalendar) { currentCalendar.get(Calendar.HOUR_OF_DAY) }
    val greeting = stringResource(
        when (currentHour) {
            in 5..11 -> R.string.home_greeting_morning
            in 12..16 -> R.string.home_greeting_afternoon
            else -> R.string.home_greeting_evening
        }
    )

    // Determine current & next period dynamically from single source of truth (AcademicTimeEngine)
    val academicStatus = remember(slots, currentCalendar, isWeekend) {
        com.magd.tanweer.util.AcademicTimeEngine.computeDayStatus(slots, currentCalendar, isWeekend)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            StudentAttendanceHomeCard(viewModel)
        }
        // Hero Command Center Header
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
                        Column {
                            Text(
                                text = stringResource(R.string.home_header_greeting, greeting, studentFirstName),
                                fontSize = tanweerTextSize(20f),
                                fontWeight = FontWeight.Black,
                                color = CyanAccent
                            )
                            Text(
                                text = if (sectionAr.isNotBlank()) {
                                    stringResource(R.string.home_header_class_with_section, gradeName, sectionAr)
                                } else {
                                    stringResource(R.string.home_header_class_no_section, gradeName)
                                },
                                fontSize = tanweerTextSize(13f),
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        GlassPill(
                            text = TanweerViewModel.getFormattedArabicDate(todayDate),
                            color = WarmAmber,
                            bgColor = WarmAmber.copy(alpha = 0.12f)
                        )
                    }

                    // Active & Next Class Live Status
                    when (val status = academicStatus) {
                        is com.magd.tanweer.util.AcademicDayStatus.InSession -> {
                            Spacer(modifier = Modifier.height(14.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MidnightSurface)
                                    .border(1.dp, CyanGlow, RoundedCornerShape(14.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Current Period
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(stringResource(R.string.home_status_now), fontSize = tanweerTextSize(11f), color = TextMuted, fontWeight = FontWeight.Bold)
                                            Text(
                                                text = "${status.activeSlot.subjectIcon} ${status.activeSlot.subjectName}",
                                                fontSize = tanweerTextSize(14f),
                                                fontWeight = FontWeight.Black,
                                                color = CyanAccent
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.home_status_period_range, status.activeSlot.slotOrder, status.startTime, status.endTime),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary
                                        )
                                    }

                                    // Next Period
                                    if (status.nextSlot != null) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(32.dp)
                                                .background(GlassBorderSubtle)
                                        )
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(start = 12.dp)
                                        ) {
                                            val (nextStart, _) = com.magd.tanweer.util.AcademicTimeEngine.getSlotEffectiveTimes(status.nextSlot)
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(stringResource(R.string.home_status_next), fontSize = tanweerTextSize(11f), color = TextMuted, fontWeight = FontWeight.Bold)
                                                Text(
                                                    text = "${status.nextSlot.subjectIcon} ${status.nextSlot.subjectName}",
                                                    fontSize = tanweerTextSize(13f),
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextPrimary
                                                )
                                            }
                                            Text(
                                                text = stringResource(R.string.home_status_period_start, status.nextSlot.slotOrder, nextStart),
                                                fontSize = tanweerTextSize(11f),
                                                color = TextSecondary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is com.magd.tanweer.util.AcademicDayStatus.BreakTime -> {
                            Spacer(modifier = Modifier.height(14.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MidnightSurface)
                                    .border(1.dp, WarmAmber.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.home_status_break_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = WarmAmber)
                                        Text(stringResource(R.string.home_status_break_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = stringResource(R.string.home_status_break_next_subject, status.nextSlot.slotOrder, status.nextSlot.subjectName),
                                            fontSize = tanweerTextSize(12f),
                                            fontWeight = FontWeight.Bold,
                                            color = TextPrimary
                                        )
                                        Text(stringResource(R.string.home_status_break_starts_at, status.nextStartTime), fontSize = tanweerTextSize(11f), color = CyanAccent)
                                    }
                                }
                            }
                        }
                        is com.magd.tanweer.util.AcademicDayStatus.BeforeSchool -> {
                            Spacer(modifier = Modifier.height(14.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MidnightSurface)
                                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(14.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(stringResource(R.string.home_status_before_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                        Text(stringResource(R.string.home_status_before_first, status.firstSlot.subjectName), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                    }
                                    GlassPill(
                                        text = stringResource(R.string.home_status_before_start, status.startTime),
                                        color = CyanAccent,
                                        bgColor = CyanGlow
                                    )
                                }
                            }
                        }
                        is com.magd.tanweer.util.AcademicDayStatus.AfterSchool -> {
                            Spacer(modifier = Modifier.height(14.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MidnightSurface)
                                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(14.dp))
                                    .padding(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text("🏁", fontSize = tanweerTextSize(20f))
                                    Column {
                                        Text(stringResource(R.string.home_status_after_title), fontSize = tanweerTextSize(13f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                        Text(stringResource(R.string.home_status_after_subtitle), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                    }
                                }
                            }
                        }
                        else -> { /* Weekend or NoSchedule: Clean, no misleading first period */ }
                    }
                }
            }
        }

        // Student Obligations 3-Card Command Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Homeworks
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(16.dp))
                        .clickable { viewModel.setTab(NavigationTab.HOMEWORK) }
                        .padding(10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("📝", fontSize = tanweerTextSize(20f))
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = when {
                                !hasHomeworkSnapshot -> "—"
                                pendingHomeworkCount + pendingProjectCount + pendingOtherAssignmentCount == 0 ->
                                    stringResource(R.string.home_tasks_none_pending)
                                else -> stringResource(
                                    R.string.home_tasks_pending_summary,
                                    pendingHomeworkCount,
                                    pendingProjectCount,
                                    pendingOtherAssignmentCount
                                )
                            },
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Bold,
                            color = if (!hasHomeworkSnapshot) TextSecondary
                                else if (pendingHomeworkCount + pendingProjectCount + pendingOtherAssignmentCount > 0) WarmAmber
                                else EmeraldGreen,
                            maxLines = 2,
                            textAlign = TextAlign.Center
                        )
                        Text(text = stringResource(R.string.home_tasks_card_label), fontSize = tanweerTextSize(10f), color = TextMuted)
                    }
                }

                // 2. Exams
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(16.dp))
                        .clickable { viewModel.setTab(NavigationTab.EXAMS) }
                        .padding(10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("🎯", fontSize = tanweerTextSize(20f))
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (!hasExamSnapshot) "—" else when (nearestExamDaysLeft) {
                                null -> stringResource(R.string.home_exam_none_upcoming)
                                0 -> stringResource(R.string.home_exam_today)
                                1 -> stringResource(R.string.home_exam_tomorrow)
                                else -> stringResource(R.string.home_exam_in_days, nearestExamDaysLeft)
                            },
                            fontSize = tanweerTextSize(11f),
                            fontWeight = FontWeight.Bold,
                            color = RubyRed,
                            maxLines = 2,
                            softWrap = true
                        )
                        Text(text = stringResource(R.string.home_exam_card_label), fontSize = tanweerTextSize(10f), color = TextMuted)
                    }
                }

                // 3. Documentation
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(16.dp))
                        .clickable { viewModel.openUploadDialog() }
                        .padding(10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text("📷", fontSize = tanweerTextSize(20f))
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = when {
                                !hasDocumentationSnapshot -> "—"
                                totalSubjectsCount == 0 -> stringResource(R.string.home_doc_no_classes)
                                pendingSubjectsMap.isNotEmpty() -> stringResource(R.string.home_doc_pending_count, pendingSubjectsMap.size)
                                else -> stringResource(R.string.home_doc_completed)
                            },
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = if (hasDocumentationSnapshot) CyanAccent else TextMuted
                        )
                        Text(text = stringResource(R.string.home_doc_card_label), fontSize = tanweerTextSize(10f), color = TextMuted)
                    }
                }
            }
        }

        // Official school announcements are published by the school admin to group "all".
        if (schoolAnnouncements.isNotEmpty()) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth().clickable {
                        viewModel.setSubScreen(SubScreen.EVENTS)
                    },
                    borderColor = WarmAmber.copy(alpha = 0.7f),
                    backgroundColor = GlassSurface
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("📢", fontSize = tanweerTextSize(20f))
                                Column {
                                    Text(
                                        text = stringResource(R.string.home_announcement_title),
                                        fontSize = tanweerTextSize(14f),
                                        fontWeight = FontWeight.Bold,
                                        color = WarmAmber
                                    )
                                    Text(
                                        text = stringResource(R.string.home_announcement_subtitle),
                                        fontSize = tanweerTextSize(10f),
                                        color = TextSecondary
                                    )
                                }
                            }
                            GlassPill(text = stringResource(R.string.home_announcement_official_pill), color = EmeraldGreen, bgColor = EmeraldGreen.copy(alpha = 0.12f))
                        }
                        schoolAnnouncements.forEachIndexed { index, announcement ->
                            if (index > 0) HorizontalDivider(color = GlassBorderSubtle, thickness = 0.5.dp)
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = announcement.title,
                                        modifier = Modifier.weight(1f),
                                        fontSize = tanweerTextSize(13f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    IconButton(
                                        onClick = {
                                            viewModel.dismissSchoolAnnouncement(announcement.id) { success, message ->
                                                if (!success) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.home_announcement_dismiss_cd),
                                            tint = TextMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                if (!announcement.description.isNullOrBlank()) {
                                    Text(
                                        text = announcement.description,
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary,
                                        lineHeight = tanweerLineHeight(16f),
                                        maxLines = 3
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        R.string.home_announcement_meta,
                                        announcement.sourceName ?: stringResource(R.string.home_announcement_default_source),
                                        announcement.eventDate
                                    ),
                                    fontSize = tanweerTextSize(9f),
                                    color = TextMuted
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.home_announcement_view_all),
                            fontSize = tanweerTextSize(10f),
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent,
                            modifier = Modifier.align(Alignment.End)
                        )
                    }
                }
            }
        }

        // Daily Plan (خطة إنجاز اليوم)
        if (dailyPlanItems.isNotEmpty()) {
            item {
                val completedPlanCount = dailyPlanItems.count { it.isCompleted }
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = WarmAmber.copy(alpha = 0.5f),
                    backgroundColor = MidnightSurface
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("📌", fontSize = tanweerTextSize(18f))
                                Text(
                                    text = stringResource(R.string.home_plan_title, completedPlanCount, dailyPlanItems.size),
                                    fontSize = tanweerTextSize(15f),
                                    fontWeight = FontWeight.Bold,
                                    color = WarmAmber
                                )
                            }
                            Text(
                                text = "${((completedPlanCount.toFloat() / dailyPlanItems.size.toFloat()) * 100).toInt()}%",
                                fontSize = tanweerTextSize(12f),
                                fontWeight = FontWeight.Bold,
                                color = if (completedPlanCount == dailyPlanItems.size) EmeraldGreen else WarmAmber
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        dailyPlanItems.forEach { planItem ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Checkbox(
                                        checked = planItem.isCompleted,
                                        onCheckedChange = { viewModel.toggleDailyPlanItem(planItem.id, planItem.isCompleted) },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = EmeraldGreen,
                                            uncheckedColor = TextSecondary
                                        )
                                    )
                                    Column {
                                        Text(
                                            text = planItem.title,
                                            fontSize = tanweerTextSize(13f),
                                            fontWeight = if (planItem.isCompleted) FontWeight.Normal else FontWeight.Medium,
                                            color = if (planItem.isCompleted) TextMuted else TextPrimary,
                                            style = if (planItem.isCompleted) androidx.compose.ui.text.TextStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough) else androidx.compose.ui.text.TextStyle()
                                        )
                                        if (!planItem.subjectName.isNullOrBlank()) {
                                            Text(
                                                text = planItem.subjectName,
                                                fontSize = tanweerTextSize(11f),
                                                color = CyanAccent
                                            )
                                        }
                                    }
                                }

                                IconButton(
                                    onClick = { viewModel.removeDailyPlanItem(planItem.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.home_plan_remove_cd),
                                        tint = TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Today Study Day Progress & Schedule Summary
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (isWeekend) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(text = "🌴", fontSize = tanweerTextSize(24f))
                            Column {
                                Text(
                                    text = stringResource(R.string.home_weekend_title),
                                    fontSize = tanweerTextSize(15f),
                                    fontWeight = FontWeight.Bold,
                                    color = CyanAccent
                                )
                                Text(
                                    text = stringResource(R.string.home_weekend_subtitle, TanweerViewModel.getNextSchoolDayName()),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary
                                )
                            }
                        }
                    } else if (!hasDocumentationSnapshot) {
                        PendingSyncEmptyState(
                            dataLabel = stringResource(R.string.home_doc_pending_data_label),
                            syncState = aggregateSyncStates(listOf(scopedHomeSyncState, scopedScheduleSyncState))
                        )
                    } else if (totalSubjectsCount == 0) {
                        Text(
                            text = stringResource(R.string.home_doc_no_academic_subjects),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(text = "📚", fontSize = tanweerTextSize(20f))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = stringResource(R.string.home_doc_progress_title),
                                        fontSize = tanweerTextSize(15f),
                                        fontWeight = FontWeight.Bold,
                                        color = TextPrimary
                                    )
                                    Text(
                                        text = stringResource(R.string.home_doc_progress_subtitle, docCount, totalSubjectsCount),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.home_doc_progress_percent, (progressPercent * 100).toInt()),
                                fontSize = tanweerTextSize(13f),
                                fontWeight = FontWeight.Bold,
                                color = if (progressPercent >= 0.8f) EmeraldGreen else WarmAmber
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        GlassProgressBar(
                            progress = progressPercent,
                            primaryColor = if (progressPercent >= 0.8f) EmeraldGreen else CyanAccent
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.home_doc_slots_summary, slots.size, totalSubjectsCount),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = stringResource(R.string.home_doc_done_badge, docCount),
                                    fontSize = tanweerTextSize(11f),
                                    color = EmeraldGreen,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.home_doc_remaining_badge, pendingSubjectsMap.size),
                                    fontSize = tanweerTextSize(11f),
                                    color = WarmAmber,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Quick Catch-up Banner (Displayed ONLY when student was absent on previous days)
        if (shouldShowCatchUpCard) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = CyanGlow.copy(alpha = 0.08f),
                    borderColor = CyanAccent.copy(alpha = 0.3f),
                    onClick = { viewModel.setSubScreen(SubScreen.WHAT_DID_I_MISS) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = "🎒", fontSize = tanweerTextSize(22f))
                            Column {
                                Text(
                                    text = stringResource(R.string.home_catchup_title),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = CyanAccent
                                )
                                Text(
                                    text = stringResource(R.string.home_catchup_subtitle, lastOpenDate ?: ""),
                                    fontSize = tanweerTextSize(11f),
                                    color = TextSecondary
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { viewModel.dismissCatchUpCard() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.home_catchup_hide_cd),
                                    tint = TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.home_catchup_open_cd),
                                tint = CyanAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Section: Documented Subjects (المواد الموثقة)
        if (documentedSubjectsMap.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.home_documented_section_title, documentedSubjectsMap.size, totalSubjectsCount),
                    fontSize = tanweerTextSize(15f),
                    fontWeight = FontWeight.Bold,
                    color = EmeraldGreen,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(documentedSubjectsMap.entries.toList(), key = { it.key }) { (subjectId, slotList) ->
                val periodsJoiner = stringResource(R.string.home_periods_joiner)
                val consolidatedSlot = if (slotList.size > 1) {
                    val orders = slotList.map { it.slotOrder }.sorted().joinToString(periodsJoiner)
                    slotList.first().copy(
                        subjectName = stringResource(R.string.home_documented_consolidated_name, slotList.first().subjectName, orders)
                    )
                } else {
                    slotList.first()
                }
                val lessons = uniqueTodayContents.filter { it.subjectId == subjectId }
                DocumentedSubjectCard(
                    slot = consolidatedSlot,
                    lessons = lessons,
                    hasDocumentationSnapshot = hasDocumentationSnapshot,
                    documentationSyncState = aggregateSyncStates(listOf(scopedHomeSyncState, scopedScheduleSyncState)),
                    onAddMore = { viewModel.openUploadDialog(subjectId) },
                    onViewLesson = { activeViewingContent = it },
                    onRetryLesson = { lessonId -> viewModel.retrySyncContent(lessonId) }
                )
            }
        }

        // Section: Needs Contribution (تحتاج مساهمة)
        if (pendingSubjectsMap.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.home_pending_section_title),
                        fontSize = tanweerTextSize(15f),
                        fontWeight = FontWeight.Bold,
                        color = WarmAmber
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.home_pending_section_count, pendingSubjectsMap.size),
                        fontSize = tanweerTextSize(12f),
                        color = TextMuted
                    )
                }
            }

            items(pendingSubjectsMap.entries.toList(), key = { it.key }) { (subjectId, slotList) ->
                val periodsJoiner = stringResource(R.string.home_periods_joiner)
                val consolidatedPendingSlot = if (slotList.size > 1) {
                    val orders = slotList.map { it.slotOrder }.sorted().joinToString(periodsJoiner)
                    slotList.first().copy(
                        subjectName = stringResource(R.string.home_pending_consolidated_name, slotList.first().subjectName, orders)
                    )
                } else {
                    slotList.first()
                }
                NeedsContributionSubjectCard(
                    slot = consolidatedPendingSlot,
                    onContribute = { viewModel.openUploadDialog(subjectId) }
                )
            }
        }

        // Lessons outside today's schedule are visible, but never affect schedule progress.
        if (extraLessonGroups.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.home_extra_lessons_title),
                    fontSize = tanweerTextSize(15f),
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFB388FF),
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            items(extraLessonGroups, key = { it.key }) { group ->
                ExtraLessonsSubjectCard(
                    group = group,
                    onViewLesson = { activeViewingContent = it },
                    onAddMore = group.subjectId?.let { subjectId ->
                        { viewModel.openUploadDialog(subjectId) }
                    },
                    onRetryLesson = { lessonId -> viewModel.retrySyncContent(lessonId) }
                )
            }
        }
    }

    activeViewingContent?.let { content ->
        NotebookTranscriptionDialog(
            content = content,
            onDismiss = { activeViewingContent = null }
        )
    }
}

@Composable
fun ExtraLessonsSubjectCard(
    group: ExtraLessonGroup,
    onViewLesson: (ContentItem) -> Unit,
    onAddMore: (() -> Unit)?,
    onRetryLesson: (String) -> Unit
) {
    var expanded by remember(group.key) { mutableStateOf(false) }
    val subjectName = group.subjectName.ifBlank {
        stringResource(R.string.home_extra_lessons_unknown_subject)
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        borderColor = Color(0xFFB388FF).copy(alpha = 0.38f),
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFB388FF).copy(alpha = 0.14f))
                        .border(1.dp, Color(0xFFB388FF).copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(group.subjectIcon, fontSize = tanweerTextSize(18f))
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = subjectName,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.home_extra_lessons_count, group.lessons.size),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                }
                onAddMore?.let { add ->
                    IconButton(onClick = add) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.home_extra_lessons_add_more),
                            tint = CyanAccent
                        )
                    }
                }
                IconButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "\u25B2" else "\u25BC", color = Color(0xFFB388FF), fontSize = tanweerTextSize(12f))
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = GlassBorderSubtle.copy(alpha = 0.6f))
                    group.lessons.forEach { lesson ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onViewLesson(lesson) },
                            backgroundColor = MidnightSurface,
                            borderColor = Color(0xFFB388FF).copy(alpha = 0.22f)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = lesson.title.ifBlank { stringResource(R.string.home_extra_lessons_untitled) },
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                                val metadata = listOf(lesson.authorName, lesson.studyDate)
                                    .filter(String::isNotBlank)
                                    .joinToString("\u2022")
                                if (metadata.isNotBlank()) {
                                    Text(metadata, fontSize = tanweerTextSize(10f), color = TextMuted)
                                }
                                if (!lesson.description.isNullOrBlank()) {
                                    Text(
                                        lesson.description,
                                        fontSize = tanweerTextSize(11f),
                                        color = TextSecondary,
                                        maxLines = 2
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.home_extra_lessons_open_lesson),
                                        fontSize = tanweerTextSize(11f),
                                        color = CyanAccent,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (lesson.syncStatus.equals("FAILED", ignoreCase = true) ||
                                        lesson.syncStatus.equals("LOCAL", ignoreCase = true)) {
                                        TextButton(onClick = { onRetryLesson(lesson.id) }) {
                                            Text(stringResource(R.string.home_extra_lessons_retry), color = WarmAmber)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DocumentedSubjectCard(
    slot: ScheduleSlot,
    lessons: List<ContentItem>,
    hasDocumentationSnapshot: Boolean,
    documentationSyncState: SyncState,
    onAddMore: () -> Unit,
    onViewLesson: (ContentItem) -> Unit,
    onRetryLesson: ((String) -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        borderColor = EmeraldGreen.copy(alpha = 0.4f),
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(EmeraldGreen.copy(alpha = 0.15f))
                            .border(1.dp, EmeraldGreen.copy(alpha = 0.4f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = slot.subjectIcon, fontSize = tanweerTextSize(18f))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = slot.subjectName,
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = stringResource(
                                if (expanded) R.string.home_lesson_slot_expanded else R.string.home_lesson_slot_collapsed,
                                slot.slotOrder,
                                lessons.size
                            ),
                            fontSize = tanweerTextSize(11f),
                            color = if (expanded) CyanAccent else TextSecondary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onAddMore) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.home_lesson_add_page_cd),
                            tint = CyanAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = { expanded = !expanded }) {
                        Text(
                            text = if (expanded) "▲" else "▼",
                            color = CyanAccent,
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = GlassBorderSubtle.copy(alpha = 0.6f))
                Spacer(modifier = Modifier.height(10.dp))

                if (lessons.isEmpty()) {
                    if (hasDocumentationSnapshot) {
                        Text(
                            text = stringResource(R.string.home_lesson_empty_pages),
                            fontSize = tanweerTextSize(12f),
                            color = TextMuted,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    } else {
                        PendingSyncEmptyState(
                            dataLabel = stringResource(R.string.home_lesson_pending_pages_label, slot.subjectName),
                            syncState = documentationSyncState
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        lessons.forEach { lesson ->
                            val photoCount = lesson.media.size
                            GlassCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onViewLesson(lesson) },
                                backgroundColor = MidnightSurface,
                                borderColor = CyanAccent.copy(alpha = 0.25f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = lesson.title.ifBlank { stringResource(R.string.home_lesson_default_title, slot.subjectName) },
                                            fontSize = tanweerTextSize(14f),
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextPrimary
                                        )
                                        if (lesson.authorName.isNotBlank()) {
                                            Text(
                                                text = stringResource(R.string.home_lesson_author, lesson.authorName),
                                                fontSize = tanweerTextSize(11f),
                                                color = TextMuted,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        GlassMetadataBlock(
                                            badges = {
                                                GlassPill(
                                                    text = if (photoCount > 0) {
                                                        stringResource(R.string.home_lesson_photos_pill, photoCount)
                                                    } else {
                                                        stringResource(R.string.home_lesson_summary_pill)
                                                    },
                                                    color = if (photoCount > 0) CyanAccent else EmeraldGreen
                                                )
                                            },
                                            supportingContent = {
                                                if (lesson.studyDate.isNotBlank()) {
                                                    Text(
                                                        text = stringResource(R.string.home_lesson_date, lesson.studyDate),
                                                        fontSize = tanweerTextSize(11f),
                                                        color = TextMuted,
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }
                                        )
                                    }

                                    if (!lesson.description.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = lesson.description,
                                            fontSize = tanweerTextSize(12f),
                                            color = TextSecondary,
                                            maxLines = 2
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        GlassButton(
                                            text = stringResource(R.string.home_lesson_open_board_btn),
                                            onClick = { onViewLesson(lesson) },
                                            color = CyanAccent,
                                            textColor = TextOnAccent,
                                            modifier = Modifier.height(34.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NeedsContributionSubjectCard(
    slot: ScheduleSlot,
    onContribute: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = WarmAmber.copy(alpha = 0.35f),
        backgroundColor = GlassSurface
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(WarmAmber.copy(alpha = 0.15f))
                        .border(1.dp, WarmAmber.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = slot.subjectIcon, fontSize = tanweerTextSize(18f))
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = slot.subjectName,
                        fontSize = tanweerTextSize(15f),
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.home_pending_slot_subtitle, slot.slotOrder),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                }
            }

            GlassButton(
                text = stringResource(R.string.home_pending_contribute_btn),
                onClick = onContribute,
                modifier = Modifier.height(34.dp),
                color = CyanAccent
            )
        }
    }
}

private fun isAcademicSubjectRequiringDocumentation(slot: ScheduleSlot): Boolean {
    val nonAcademic = setOf("sports", "art", "activity", "break", "library")
    return !nonAcademic.contains(slot.subjectId.lowercase())
}
