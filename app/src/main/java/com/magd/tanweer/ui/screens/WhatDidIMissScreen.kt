package com.magd.tanweer.ui.screens

import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.annotation.StringRes
import com.magd.tanweer.R
import com.magd.tanweer.data.local.HomeworkToggleResult
import com.magd.tanweer.data.model.*
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.NavigationTab
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.HomeworkTaskKind
import com.magd.tanweer.util.HomeworkTaskTypePolicy
import java.util.*

enum class CatchupCategoryFilter(@StringRes val labelRes: Int, val icon: String) {
    ALL(R.string.catchup_filter_all, "✨"),
    LESSONS(R.string.catchup_filter_lessons, "📝"),
    HOMEWORK(R.string.catchup_filter_homework, "📋"),
    EXAMS(R.string.catchup_filter_exams, "🔴"),
    EVENTS(R.string.catchup_filter_events, "🎪")
}

@Composable
private fun AssignmentTypePill(homework: HomeworkItem) {
    val kind = HomeworkTaskTypePolicy.classify(homework.taskType)
    val labelRes = when (kind) {
        HomeworkTaskKind.HOMEWORK -> R.string.homework_type_label_homework
        HomeworkTaskKind.TASK -> R.string.homework_type_label_project
        HomeworkTaskKind.UNKNOWN -> R.string.homework_type_label_other
    }
    val color = when (kind) {
        HomeworkTaskKind.HOMEWORK -> WarmAmber
        HomeworkTaskKind.TASK -> PurpleAccent
        HomeworkTaskKind.UNKNOWN -> TextMuted
    }
    GlassPill(
        text = stringResource(labelRes),
        color = color,
        bgColor = color.copy(alpha = 0.15f)
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WhatDidIMissScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val lastOpenDate by viewModel.lastOpenDate.collectAsStateWithLifecycle()
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()
    val sectionContentsSyncState by viewModel.sectionContentsSyncState.collectAsStateWithLifecycle()
    val homeworkSyncState by viewModel.homeworkSyncState.collectAsStateWithLifecycle()
    val examsSyncState by viewModel.examsSyncState.collectAsStateWithLifecycle()
    val eventsSyncState by viewModel.eventsSyncState.collectAsStateWithLifecycle()
    val catchupSourceStates = listOf(
        syncStateForScope(sectionContentsSyncState, groupSyncScopeIds[GroupSyncSource.CONTENTS], activeGroupId),
        syncStateForScope(homeworkSyncState, groupSyncScopeIds[GroupSyncSource.HOMEWORKS], activeGroupId),
        syncStateForScope(examsSyncState, groupSyncScopeIds[GroupSyncSource.EXAMS], activeGroupId),
        syncStateForScope(eventsSyncState, groupSyncScopeIds[GroupSyncSource.EVENTS], activeGroupId)
    )
    val hasCatchupSnapshot = catchupSourceStates.all(::hasAuthoritativeSnapshot)
    val catchupSyncState = aggregateSyncStates(catchupSourceStates)

    var selectedRange by remember { mutableStateOf(MissedTimeRange.SINCE_LAST_VISIT) }
    var selectedCategoryFilter by remember { mutableStateOf(CatchupCategoryFilter.ALL) }
    var activeTranscriptionContent by remember { mutableStateOf<ContentItem?>(null) }

    val resolvedDateRange = MissedDateRangePolicy.resolve(
        range = selectedRange,
        lastOpenDate = lastOpenDate,
        nowMillis = System.currentTimeMillis()
    )
    val startDateStr = resolvedDateRange.startDate
    val endDateStr = resolvedDateRange.endDate

    val allContents by viewModel.repository.getAllContents(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allHomeworks by viewModel.repository.getHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allExams by viewModel.repository.getExams(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allEvents by viewModel.repository.getEvents(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // 1. Lessons documented strictly in the absence window
    val missedLessons = remember(allContents, startDateStr, endDateStr) {
        allContents.filter { it.studyDate in startDateStr..endDateStr }
    }

    // 2. Homework assigned OR due strictly in the absence window (Point 26: accounts for assignment and due date)
    val missedHomeworks = remember(allHomeworks, startDateStr, endDateStr) {
        allHomeworks.filter { hw ->
            (hw.studyDate in startDateStr..endDateStr) || (hw.dueDate in startDateStr..endDateStr)
        }.distinctBy { it.id }
    }
    val upcomingHomeworks = remember(allHomeworks, endDateStr) {
        allHomeworks.filter { hw ->
            hw.dueDate > endDateStr && hw.studyDate > endDateStr
        }.distinctBy { it.id }
    }

    // 3. Exams: Distinguish between exams missed during absence vs upcoming future exams
    val missedExams = remember(allExams, startDateStr, endDateStr) {
        allExams.filter { it.examDate in startDateStr..endDateStr }
    }
    val upcomingExams = remember(allExams, endDateStr) {
        allExams.filter { it.examDate > endDateStr }
    }

    // 4. Events: Distinguish between events that took place during absence vs upcoming future events
    val missedEvents = remember(allEvents, startDateStr, endDateStr) {
        allEvents.filter { it.eventDate in startDateStr..endDateStr }
    }
    val upcomingEvents = remember(allEvents, endDateStr) {
        allEvents.filter { it.eventDate > endDateStr }
    }

    val totalCatchupItems = missedLessons.size + missedHomeworks.size + upcomingHomeworks.size + missedExams.size + upcomingExams.size + missedEvents.size + upcomingEvents.size


    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero Header Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundColor = GlassSurface
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(CyanGlow),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.HelpOutline,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.catchup_hero_title),
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            val lastVisitStr = lastOpenDate.ifBlank { stringResource(R.string.catchup_previously) }
                            Text(
                                text = stringResource(R.string.catchup_hero_subtitle, lastVisitStr),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Time Range Selector Filter Pills
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(MissedTimeRange.values()) { range ->
                            val isSelected = range == selectedRange
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (isSelected) CyanAccent else GlassSurface)
                                    .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(20.dp))
                                    .clickable { selectedRange = range }
                                    .padding(horizontal = 14.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = stringResource(range.labelRes),
                                    fontSize = tanweerTextSize(12f),
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) TextOnAccent else TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // Summary Statistics Grid: two readable columns on phones.
        item {
            CatchupStatsGrid(
                items = listOf(
                    CatchupStatItem("LESSONS", "📝", missedLessons.size, stringResource(R.string.catchup_stat_lessons), CyanAccent,
                        selectedCategoryFilter == CatchupCategoryFilter.LESSONS),
                    CatchupStatItem("HOMEWORK", "📋", missedHomeworks.size,
                        stringResource(R.string.homework_and_projects_label), WarmAmber,
                        selectedCategoryFilter == CatchupCategoryFilter.HOMEWORK),
                    CatchupStatItem("EXAMS", "🔴", missedExams.size + upcomingExams.size,
                        stringResource(R.string.catchup_stat_exams), RubyRed, selectedCategoryFilter == CatchupCategoryFilter.EXAMS),
                    CatchupStatItem("EVENTS", "🎪", missedEvents.size + upcomingEvents.size,
                        stringResource(R.string.catchup_stat_events), EmeraldGreen, selectedCategoryFilter == CatchupCategoryFilter.EVENTS)
                ),
                onItemClick = { key ->
                    val category = CatchupCategoryFilter.values().firstOrNull { it.name == key }
                        ?: CatchupCategoryFilter.ALL
                    selectedCategoryFilter =
                        if (selectedCategoryFilter == category) CatchupCategoryFilter.ALL else category
                }
            )
        }

        if (totalCatchupItems == 0) {
            item {
                if (hasCatchupSnapshot) {
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(text = "✨", fontSize = tanweerTextSize(32f))
                            Text(
                                text = stringResource(R.string.catchup_empty_title),
                                fontSize = tanweerTextSize(14f),
                                color = EmeraldGreen,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.catchup_empty_subtitle),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }
                } else {
                    PendingSyncEmptyState(
                        dataLabel = stringResource(R.string.catchup_pending_label),
                        syncState = catchupSyncState
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // 1. LESSONS & BOARD DOCUMENTATION SECTION
        // -------------------------------------------------------------
        if (selectedCategoryFilter in listOf(CatchupCategoryFilter.ALL, CatchupCategoryFilter.LESSONS) && missedLessons.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "📝", fontSize = tanweerTextSize(18f))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.catchup_section_lessons, missedLessons.size),
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent
                        )
                    }
                    TextButton(onClick = { viewModel.setTab(NavigationTab.TODAY) }) {
                        Text(text = stringResource(R.string.catchup_view_all), color = CyanAccent, fontSize = tanweerTextSize(12f))
                    }
                }
            }

            items(missedLessons) { lesson ->
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface,
                    onClick = { activeTranscriptionContent = lesson }
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        GlassMetadataBlock(
                            badges = {
                                GlassPill(
                                    text = lesson.subjectName,
                                    color = CyanAccent,
                                    bgColor = CyanGlow
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = "📅 " + lesson.studyDate,
                                    fontSize = tanweerTextSize(11f),
                                    color = TextMuted,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = lesson.title,
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        if (!lesson.description.isNullOrBlank()) {
                            Text(
                                text = lesson.description,
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary,
                                maxLines = 2
                            )
                        }
                        if (lesson.media.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.catchup_lesson_photos_count, lesson.media.size),
                                fontSize = tanweerTextSize(11f),
                                color = CyanAccent,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // 2. HOMEWORK SECTION
        // -------------------------------------------------------------
        if (selectedCategoryFilter in listOf(CatchupCategoryFilter.ALL, CatchupCategoryFilter.HOMEWORK) && missedHomeworks.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "📋", fontSize = tanweerTextSize(18f))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.catchup_section_homework, missedHomeworks.size),
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = WarmAmber
                        )
                    }
                    TextButton(onClick = { viewModel.setTab(NavigationTab.HOMEWORK) }) {
                        Text(text = stringResource(R.string.catchup_view_all), color = CyanAccent, fontSize = tanweerTextSize(12f))
                    }
                }
            }

            items(missedHomeworks) { hw ->
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = hw.subjectName,
                                        color = WarmAmber,
                                        bgColor = WarmAmber.copy(alpha = 0.15f)
                                    )
                                    AssignmentTypePill(hw)
                                    val isDueInWindow = hw.dueDate in startDateStr..endDateStr
                                    val isAssignedInWindow = hw.studyDate in startDateStr..endDateStr
                                    if (isDueInWindow && !isAssignedInWindow) {
                                        GlassPill(
                                            text = stringResource(R.string.catchup_hw_due_during_absence),
                                            color = RubyRed,
                                            bgColor = RubyRed.copy(alpha = 0.15f)
                                        )
                                    } else if (isDueInWindow && isAssignedInWindow) {
                                        GlassPill(
                                            text = stringResource(R.string.catchup_hw_assigned_and_due_during_absence),
                                            color = WarmAmber,
                                            bgColor = WarmAmber.copy(alpha = 0.15f)
                                        )
                                    } else if (isAssignedInWindow) {
                                        GlassPill(
                                            text = stringResource(R.string.catchup_hw_assigned_during_absence),
                                            color = CyanAccent,
                                            bgColor = CyanGlow
                                        )
                                    }
                                },
                                supportingContent = {
                                    Text(
                                        text = stringResource(R.string.catchup_lesson_date_prefix, hw.studyDate),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextMuted,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = hw.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            if (!hw.details.isNullOrBlank()) {
                                Text(
                                    text = hw.details,
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    maxLines = 2
                                )
                            }
                            if (hw.dueDate.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.catchup_due_date_prefix, hw.dueDate),
                                    fontSize = tanweerTextSize(11f),
                                    color = WarmAmber,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                viewModel.toggleHomework(hw.id, hw.isCompleted) { res ->
                                    when (res) {
                                        is HomeworkToggleResult.SyncedWithServer -> {
                                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                        }
                                        is HomeworkToggleResult.QueuedOffline -> {
                                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                        }
                                        is HomeworkToggleResult.Failed -> {
                                            Toast.makeText(context, res.error, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(GlassSurface)
                        ) {
                            Icon(
                                imageVector = if (hw.isCompleted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = stringResource(
                                    when (HomeworkTaskTypePolicy.classify(hw.taskType)) {
                                        HomeworkTaskKind.HOMEWORK -> R.string.homework_complete_homework
                                        HomeworkTaskKind.TASK -> R.string.homework_complete_project
                                        HomeworkTaskKind.UNKNOWN -> R.string.homework_complete_other
                                    }
                                ),
                                tint = if (hw.isCompleted) EmeraldGreen else TextMuted
                            )
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // 2.5 UPCOMING HOMEWORK SECTION
        // -------------------------------------------------------------
        if (selectedCategoryFilter in listOf(CatchupCategoryFilter.ALL, CatchupCategoryFilter.HOMEWORK) && upcomingHomeworks.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "⏳", fontSize = tanweerTextSize(18f))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.catchup_section_upcoming_hw, upcomingHomeworks.size),
                            fontSize = tanweerTextSize(15f),
                            fontWeight = FontWeight.Bold,
                            color = CyanAccent
                        )
                    }
                    TextButton(onClick = { viewModel.setTab(NavigationTab.HOMEWORK) }) {
                        Text(text = stringResource(R.string.catchup_view_all), color = CyanAccent, fontSize = tanweerTextSize(12f))
                    }
                }
            }

            items(upcomingHomeworks) { hw ->
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = hw.subjectName,
                                        color = CyanAccent,
                                        bgColor = CyanGlow
                                    )
                                    AssignmentTypePill(hw)
                                    GlassPill(
                                        text = stringResource(R.string.catchup_upcoming_pill),
                                        color = EmeraldGreen,
                                        bgColor = EmeraldGreen.copy(alpha = 0.15f)
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = stringResource(R.string.catchup_lesson_date_prefix, hw.studyDate),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextMuted,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = hw.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            if (!hw.details.isNullOrBlank()) {
                                Text(
                                    text = hw.details,
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    maxLines = 2
                                )
                            }
                            if (hw.dueDate.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.catchup_due_date_prefix, hw.dueDate),
                                    fontSize = tanweerTextSize(11f),
                                    color = CyanAccent,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                viewModel.toggleHomework(hw.id, hw.isCompleted) { res ->
                                    when (res) {
                                        is HomeworkToggleResult.SyncedWithServer -> {
                                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                        }
                                        is HomeworkToggleResult.QueuedOffline -> {
                                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                        }
                                        is HomeworkToggleResult.Failed -> {
                                            Toast.makeText(context, res.error, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(GlassSurface)
                        ) {
                            Icon(
                                imageVector = if (hw.isCompleted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = stringResource(
                                    when (HomeworkTaskTypePolicy.classify(hw.taskType)) {
                                        HomeworkTaskKind.HOMEWORK -> R.string.homework_complete_homework
                                        HomeworkTaskKind.TASK -> R.string.homework_complete_project
                                        HomeworkTaskKind.UNKNOWN -> R.string.homework_complete_other
                                    }
                                ),
                                tint = if (hw.isCompleted) EmeraldGreen else TextMuted
                            )
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // 3. EXAMS SECTION (Missed during absence + Upcoming announced)
        // -------------------------------------------------------------
        if (selectedCategoryFilter in listOf(CatchupCategoryFilter.ALL, CatchupCategoryFilter.EXAMS)) {
            if (missedExams.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "🔴", fontSize = tanweerTextSize(18f))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.catchup_section_missed_exams, missedExams.size),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = RubyRed
                            )
                        }
                        TextButton(onClick = { viewModel.setTab(NavigationTab.EXAMS) }) {
                            Text(text = stringResource(R.string.catchup_view_all), color = CyanAccent, fontSize = tanweerTextSize(12f))
                        }
                    }
                }

                items(missedExams) { exam ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = exam.subjectName,
                                        color = RubyRed,
                                        bgColor = RubyRed.copy(alpha = 0.15f)
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = stringResource(R.string.catchup_exam_past_date, exam.examDate),
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = RubyRed,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = exam.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            if (!exam.requiredChapters.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.catchup_exam_syllabus_prefix, localizedChapterListLabel(exam.requiredChapters)),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }
            }

            if (upcomingExams.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "🗓️", fontSize = tanweerTextSize(18f))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.catchup_section_upcoming_exams, upcomingExams.size),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = WarmAmber
                            )
                        }
                    }
                }

                items(upcomingExams) { exam ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = exam.subjectName,
                                        color = WarmAmber,
                                        bgColor = WarmAmber.copy(alpha = 0.15f)
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = stringResource(R.string.catchup_exam_upcoming_date, exam.examDate),
                                        fontSize = tanweerTextSize(12f),
                                        fontWeight = FontWeight.Bold,
                                        color = WarmAmber,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = exam.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            if (!exam.requiredChapters.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.catchup_exam_syllabus_prefix, localizedChapterListLabel(exam.requiredChapters)),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // 4. EVENTS & ACTIVITIES SECTION (Missed during absence + Upcoming)
        // -------------------------------------------------------------
        if (selectedCategoryFilter in listOf(CatchupCategoryFilter.ALL, CatchupCategoryFilter.EVENTS)) {
            if (missedEvents.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "🎪", fontSize = tanweerTextSize(18f))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.catchup_section_missed_events, missedEvents.size),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = EmeraldGreen
                            )
                        }
                    }
                }

                items(missedEvents) { event ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = localizedEventCategoryLabel(event.category),
                                        color = EmeraldGreen,
                                        bgColor = EmeraldGreen.copy(alpha = 0.15f)
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = ("📅 " + event.eventDate + " " + (event.timeStr ?: "")).trim(),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextMuted,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = event.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                        }
                    }
                }
            }

            if (upcomingEvents.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "🎪", fontSize = tanweerTextSize(18f))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.catchup_section_upcoming_events, upcomingEvents.size),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = CyanAccent
                            )
                        }
                        TextButton(onClick = { viewModel.setSubScreen(SubScreen.EVENTS) }) {
                            Text(text = stringResource(R.string.catchup_view_all), color = CyanAccent, fontSize = tanweerTextSize(12f))
                        }
                    }
                }

                items(upcomingEvents) { event ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            GlassMetadataBlock(
                                badges = {
                                    GlassPill(
                                        text = localizedEventCategoryLabel(event.category),
                                        color = CyanAccent,
                                        bgColor = CyanGlow
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = ("📅 " + event.eventDate + " " + (event.timeStr ?: "")).trim(),
                                        fontSize = tanweerTextSize(11f),
                                        color = TextMuted,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = event.title,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // Quick Navigation Shortcuts
        item {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassButton(
                    text = stringResource(R.string.catchup_cta_log_lesson),
                    onClick = { viewModel.openUploadDialog() },
                    modifier = Modifier.weight(1f)
                )
                GlassOutlinedButton(
                    text = stringResource(R.string.catchup_cta_schedule),
                    onClick = { viewModel.setSubScreen(SubScreen.SCHEDULE) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    activeTranscriptionContent?.let { content ->
        NotebookTranscriptionDialog(
            content = content,
            onDismiss = { activeTranscriptionContent = null }
        )
    }
}
