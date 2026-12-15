package com.magd.tanweer.ui.screens

import com.magd.tanweer.util.AcademicAttachmentPolicy
import com.magd.tanweer.ui.components.AcademicAttachmentStrip
import com.magd.tanweer.data.remote.NetworkModule
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SchoolHierarchy
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.AcademicArchiveScopeInfo
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassMetadataBlock
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.components.PendingSyncEmptyState
import com.magd.tanweer.ui.components.hasAuthoritativeSnapshot
import com.magd.tanweer.ui.components.localizedExamTypeLabel
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.AcademicArchiveEngine
import com.magd.tanweer.util.AcademicYearManager

@Composable
fun AcademicHistoryScreen(
    viewModel: TanweerViewModel
) {

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val archiveSyncState by viewModel.academicArchiveSyncState.collectAsStateWithLifecycle()
    val hasArchiveSnapshot = hasAuthoritativeSnapshot(archiveSyncState)
    val selectedYear by viewModel.selectedAcademicYear.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }

    val gradeSubjects = remember(currentUser?.gradeId) {
        SchoolHierarchy.getSubjectsForGrade(currentUser?.gradeId ?: 11)
    }

    // Load group-specific and all-historical cross-group content
    val activeGroupContents by viewModel.repository.getAllContents(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeGroupHomeworks by viewModel.repository.getHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val activeGroupExams by viewModel.repository.getExams(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val allHistoricalContents by viewModel.repository.getAllHistoricalContents()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allHistoricalHomeworks by viewModel.repository.getAllHistoricalHomeworks()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val allHistoricalExams by viewModel.repository.getAllHistoricalExams()
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val todayStr = remember { TanweerViewModel.getTodayDateString() }

    val allRecordedDates = remember(
        allHistoricalContents,
        allHistoricalHomeworks,
        allHistoricalExams,
        activeGroupContents,
        activeGroupHomeworks,
        activeGroupExams
    ) {
        buildList {
            allHistoricalContents.forEach { add(it.studyDate) }
            allHistoricalHomeworks.forEach {
                if (it.dueDate.isNotBlank()) add(it.dueDate)
                if (it.studyDate.isNotBlank()) add(it.studyDate)
            }
            allHistoricalExams.forEach { add(it.examDate) }

            // Include active-group snapshots as well. This keeps the year selector
            // accurate even when a current-group item has not yet appeared in the
            // account-wide historical endpoint.
            activeGroupContents.forEach { add(it.studyDate) }
            activeGroupHomeworks.forEach {
                if (it.dueDate.isNotBlank()) add(it.dueDate)
                if (it.studyDate.isNotBlank()) add(it.studyDate)
            }
            activeGroupExams.forEach { add(it.examDate) }
        }
    }

    val academicYears = remember(todayStr, allRecordedDates) {
        AcademicYearManager.resolveAvailableAcademicYears(todayStr, allRecordedDates)
    }

    val currentAcademicYear = remember(todayStr) {
        AcademicYearManager.getAcademicYearForDate(todayStr)
    }

    LaunchedEffect(academicYears) {
        if (selectedYear !in academicYears && academicYears.isNotEmpty()) {
            val defaultYear = if (currentAcademicYear in academicYears) currentAcademicYear else academicYears.first()
            viewModel.setSelectedAcademicYear(defaultYear)
        }
    }

    // Mode: 0 = إنجازاتي الشخصية (الأرشيف الشخصي الشامل عبر كل المجموعات), 1 = أرشيف الشعبة الحالية
    var viewMode by remember { mutableIntStateOf(0) }

    var previewContent by remember { mutableStateOf<com.magd.tanweer.data.model.ContentItem?>(null) }
    var previewHomework by remember { mutableStateOf<com.magd.tanweer.data.model.HomeworkItem?>(null) }
    var previewExam by remember { mutableStateOf<com.magd.tanweer.data.model.ExamItem?>(null) }

    val allContents = remember(viewMode, activeGroupContents, allHistoricalContents) {
        if (viewMode == 0) allHistoricalContents else activeGroupContents
    }
    val allHomeworks = remember(viewMode, activeGroupHomeworks, allHistoricalHomeworks) {
        if (viewMode == 0) allHistoricalHomeworks else activeGroupHomeworks
    }
    val allExams = remember(viewMode, activeGroupExams, allHistoricalExams) {
        if (viewMode == 0) allHistoricalExams else activeGroupExams
    }

    // Generate comprehensive academic archive report
    val archiveReport = remember(selectedYear, allContents, allHomeworks, allExams, currentUser) {
        AcademicArchiveEngine.generateArchiveReport(
            academicYear = selectedYear,
            contents = allContents,
            homeworks = allHomeworks,
            exams = allExams,
            userFullName = currentUser?.fullName,
            currentDate = todayStr,
            userId = currentUser?.id
        )
    }

    // Filtered by selected year using deterministic academic calendar boundaries (Point 20)
    val yearContents = remember(allContents, selectedYear) {
        allContents.filter { AcademicYearManager.isDateInAcademicYear(it.studyDate, selectedYear) }
    }
    val yearHomeworks = remember(allHomeworks, selectedYear) {
        allHomeworks.filter {
            AcademicYearManager.isDateInAcademicYear(it.dueDate, selectedYear) ||
                    AcademicYearManager.isDateInAcademicYear(it.studyDate, selectedYear)
        }
    }
    val yearExams = remember(allExams, selectedYear) {
        allExams.filter { AcademicYearManager.isDateInAcademicYear(it.examDate, selectedYear) }
    }

    // Personal achievements filtering: matches student across all academic groups
    val myPersonalLessons = remember(yearContents, currentUser) {
        val uid = currentUser?.id.orEmpty()
        val uName = currentUser?.fullName.orEmpty()
        yearContents.filter {
            (uid.isNotEmpty() && it.createdBy.isNotBlank() && it.createdBy == uid) ||
            (uName.isNotEmpty() && (it.authorName == uName || it.authorName.contains(uName)))
        }
    }
    val myCompletedHomeworks = remember(yearHomeworks) {
        yearHomeworks.filter { it.isCompleted }
    }

    val totalYearItemsCount = yearContents.size + yearHomeworks.size + yearExams.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.academic_history_title),
                    fontSize = tanweerTextSize(17f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Text(
                    text = stringResource(R.string.academic_history_subtitle),
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary
                )
                if (archiveSyncState.isBusy()) {
                    Text(
                        text = stringResource(R.string.academic_history_syncing),
                        fontSize = tanweerTextSize(10f),
                        color = CyanAccent
                    )
                } else if (archiveSyncState is com.magd.tanweer.data.model.SyncState.OfflineCached) {
                    Text(
                        text = stringResource(R.string.academic_history_offline_notice),
                        fontSize = tanweerTextSize(10f),
                        color = WarmAmber
                    )
                } else if (archiveSyncState is com.magd.tanweer.data.model.SyncState.Error) {
                    Text(
                        text = (archiveSyncState as com.magd.tanweer.data.model.SyncState.Error).message,
                        fontSize = tanweerTextSize(10f),
                        color = RubyRed,
                        maxLines = 2
                    )
                }
            }
            IconButton(
                onClick = { viewModel.syncAcademicArchive(isRefresh = true) },
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(GlassSurface)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.academic_history_refresh_cd),
                    tint = CyanAccent
                )
            }
        }

        // Academic Year Selector (dynamically rendered from AcademicYearManager & available school records)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            academicYears.forEach { yr ->
                val isCurrent = yr == currentAcademicYear
                val isSelected = yr == selectedYear

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSelected) CyanGlow.copy(alpha = 0.25f) else GlassSurface)
                        .border(
                            1.dp,
                            if (isSelected) CyanAccent else GlassBorderSubtle,
                            RoundedCornerShape(14.dp)
                        )
                        .clickable { viewModel.setSelectedAcademicYear(yr) }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = yr,
                            fontSize = tanweerTextSize(13f),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) CyanAccent else TextSecondary
                        )
                        if (isCurrent) {
                            Text(stringResource(R.string.academic_year_current_tag), fontSize = tanweerTextSize(11f), color = CyanAccent)
                        } else {
                            Text(stringResource(R.string.academic_year_archived_tag), fontSize = tanweerTextSize(10f), color = TextMuted)
                        }
                    }
                }
            }
        }

        // Mode Selector: إنجازاتي الشخصية vs أرشيف الشعبة
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (viewMode == 0) PurpleAccent.copy(alpha = 0.2f) else GlassSurface)
                    .border(1.dp, if (viewMode == 0) PurpleAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                .clickable { viewMode = 0 }
                .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.academic_mode_personal),
                    fontSize = tanweerTextSize(12f),
                    fontWeight = if (viewMode == 0) FontWeight.Bold else FontWeight.Normal,
                    color = if (viewMode == 0) PurpleAccent else TextSecondary
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (viewMode == 1) EmeraldGreen.copy(alpha = 0.2f) else GlassSurface)
                    .border(1.dp, if (viewMode == 1) EmeraldGreen else GlassBorderSubtle, RoundedCornerShape(12.dp))
                .clickable { viewMode = 1 }
                .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.academic_mode_section),
                    fontSize = tanweerTextSize(12f),
                    fontWeight = if (viewMode == 1) FontWeight.Bold else FontWeight.Normal,
                    color = if (viewMode == 1) EmeraldGreen else TextSecondary
                )
            }
        }

        AcademicArchiveScopeInfo(
            isPersonalView = viewMode == 0,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )
        // Content
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Summary Card
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.academic_year_card_title, selectedYear),
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = CyanAccent
                            )
                            Text(
                                text = if (selectedYear == currentAcademicYear) stringResource(R.string.academic_year_card_active_sub) else stringResource(R.string.academic_year_card_archived_sub),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                        GlassPill(
                            text = if (!hasArchiveSnapshot && totalYearItemsCount == 0) stringResource(R.string.academic_checking_pill)
                                   else if (viewMode == 0) stringResource(R.string.academic_archive_personal_summary, myCompletedHomeworks.size, myPersonalLessons.size)
                                   else stringResource(R.string.academic_archive_group_summary, totalYearItemsCount),
                            color = if (viewMode == 0) PurpleAccent else EmeraldGreen,
                            bgColor = if (viewMode == 0) PurpleAccent.copy(alpha = 0.15f) else EmeraldGreen.copy(alpha = 0.15f)
                        )
                    }
                }
            }

            // Structured Academic Archive Card (Point 19 & 20)
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = GlassSurface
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
                            Text(
                                text = stringResource(R.string.academic_range_label, archiveReport.startDate, archiveReport.endDate),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                            if (archiveReport.isArchivedPastYear) {
                                GlassPill(text = stringResource(R.string.academic_status_archived_year), color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.15f))
                            } else {
                                GlassPill(text = stringResource(R.string.academic_status_active_year), color = EmeraldGreen, bgColor = EmeraldGreen.copy(alpha = 0.15f))
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CyanGlow.copy(alpha = 0.15f))
                                    .padding(8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(stringResource(R.string.academic_semester_1), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                    Text(if (!hasArchiveSnapshot && totalYearItemsCount == 0) "—" else stringResource(R.string.academic_semester_counts, archiveReport.semester1Lessons, archiveReport.semester1Homeworks), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = CyanAccent)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(PurpleAccent.copy(alpha = 0.15f))
                                    .padding(8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(stringResource(R.string.academic_semester_2), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                    Text(if (!hasArchiveSnapshot && totalYearItemsCount == 0) "—" else stringResource(R.string.academic_semester_counts, archiveReport.semester2Lessons, archiveReport.semester2Homeworks), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = PurpleAccent)
                                }
                            }
                        }
                    }
                }
            }

            // An empty archive requires a successful account-wide archive snapshot.
            if (totalYearItemsCount == 0) {
                item {
                    if (hasArchiveSnapshot) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = GlassSurface.copy(alpha = 0.4f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp, horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("📦", fontSize = tanweerTextSize(32f))
                                Text(
                                    text = stringResource(R.string.academic_empty_year_title, selectedYear),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = stringResource(R.string.academic_empty_year_subtitle, currentAcademicYear),
                                    fontSize = tanweerTextSize(12f),
                                    color = TextSecondary,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        PendingSyncEmptyState(dataLabel = stringResource(R.string.academic_pending_label), syncState = archiveSyncState)
                    }
                }
            } else if (viewMode == 0) {
                // Personal View Mode
                item {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = PurpleAccent.copy(alpha = 0.4f),
                        backgroundColor = GlassSurface
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.academic_personal_summary_title, selectedYear),
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = PurpleAccent
                                )
                                GlassPill(
                                    text = currentUser?.fullName ?: stringResource(R.string.academic_student_fallback),
                                    color = CyanAccent,
                                    bgColor = CyanAccent.copy(alpha = 0.15f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${myCompletedHomeworks.size}", fontSize = tanweerTextSize(18f), fontWeight = FontWeight.Bold, color = EmeraldGreen)
                                    Text(stringResource(R.string.academic_stat_completed_hw), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${myPersonalLessons.size}", fontSize = tanweerTextSize(18f), fontWeight = FontWeight.Bold, color = CyanAccent)
                                    Text(stringResource(R.string.academic_stat_documented_lessons), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${yearHomeworks.size}", fontSize = tanweerTextSize(18f), fontWeight = FontWeight.Bold, color = WarmAmber)
                                    Text(stringResource(R.string.academic_archive_total_homeworks_across_groups), fontSize = tanweerTextSize(11f), color = TextSecondary)
                                }
                            }
                        }
                    }
                }

                // Personal Lessons
                item {
                    Text(
                        text = stringResource(R.string.academic_personal_lessons_heading, myPersonalLessons.size),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                if (myPersonalLessons.isEmpty() && hasArchiveSnapshot) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface.copy(alpha = 0.3f)) {
                            Text(
                                text = stringResource(R.string.academic_personal_lessons_empty),
                                fontSize = tanweerTextSize(12f),
                                color = TextMuted,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                } else {
                    items(myPersonalLessons, key = { it.id }) { lesson ->
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = GlassSurface,
                            onClick = { previewContent = lesson }
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = lesson.subjectIcon + " " + lesson.subjectName + ": " + lesson.title,
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                GlassMetadataBlock(
                                    badges = {
                                        GlassPill(
                                            text = stringResource(R.string.academic_documented_by_you),
                                            color = EmeraldGreen,
                                            bgColor = EmeraldGreen.copy(alpha = 0.12f)
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = stringResource(R.string.academic_lesson_meta_preview, lesson.studyDate, lesson.viewsCount),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                // Personal Completed Homeworks
                item {
                    Text(
                        text = stringResource(R.string.academic_personal_hw_heading, myCompletedHomeworks.size),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = EmeraldGreen,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                if (myCompletedHomeworks.isEmpty() && hasArchiveSnapshot) {
                    item {
                        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface.copy(alpha = 0.3f)) {
                            Text(
                                text = stringResource(R.string.academic_personal_hw_empty),
                                fontSize = tanweerTextSize(12f),
                                color = TextMuted,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                } else {
                    items(myCompletedHomeworks, key = { it.id }) { hw ->
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = GlassSurface,
                            onClick = { previewHomework = hw }
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.academic_hw_item_title, hw.subjectName, hw.title),
                                    fontSize = tanweerTextSize(13f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                GlassMetadataBlock(
                                    badges = {
                                        GlassPill(
                                            text = stringResource(R.string.academic_hw_completed_badge),
                                            color = EmeraldGreen,
                                            bgColor = EmeraldGreen.copy(alpha = 0.15f)
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = stringResource(R.string.academic_hw_due_preview, hw.dueDate),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextSecondary,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            } else {
                // Class Archive Mode (by Subject)
                items(gradeSubjects, key = { it.id }) { subject ->
                    var expanded by remember { mutableStateOf(false) }

                    val subjContents = yearContents.filter { it.subjectId == subject.id }
                    val subjHomeworks = yearHomeworks.filter { it.subjectId == subject.id }
                    val subjExams = yearExams.filter { it.subjectId == subject.id }

                    val subjColor = try {
                        Color(android.graphics.Color.parseColor(subject.colorHex))
                    } catch (_: Exception) {
                        CyanAccent
                    }

                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = GlassSurface,
                        borderColor = if (expanded) subjColor.copy(alpha = 0.6f) else GlassBorderSubtle
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expanded = !expanded },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(subjColor.copy(alpha = 0.2f))
                                            .border(1.dp, subjColor.copy(alpha = 0.4f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(subject.icon, fontSize = tanweerTextSize(18f))
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(subject.name, fontSize = tanweerTextSize(15f), fontWeight = FontWeight.Bold, color = TextPrimary)
                                        Text(
                                            text = stringResource(R.string.academic_subject_counts, subjContents.size, subjHomeworks.size, subjExams.size),
                                            fontSize = tanweerTextSize(11f),
                                            color = TextMuted
                                        )
                                    }
                                }

                                IconButton(onClick = { expanded = !expanded }) {
                                    Icon(
                                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                                        contentDescription = stringResource(R.string.academic_view_details_cd),
                                        tint = subjColor
                                    )
                                }
                            }

                            AnimatedVisibility(visible = expanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(GlassBorderSubtle)
                                    )

                                    Text(stringResource(R.string.academic_subject_lessons_heading, subjContents.size), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = CyanAccent)
                                    if (subjContents.isEmpty() && hasArchiveSnapshot) {
                                        Text(stringResource(R.string.academic_subject_lessons_empty), fontSize = tanweerTextSize(11f), color = TextMuted)
                                    } else {
                                        subjContents.take(5).forEach { c ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(MidnightBackground.copy(alpha = 0.5f))
                                                    .clickable { previewContent = c }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text("  • ${c.studyDate}: ${c.title} (${c.authorName})", fontSize = tanweerTextSize(12f), color = TextSecondary, modifier = Modifier.weight(1f))
                                                Text("👁️", fontSize = tanweerTextSize(12f))
                                            }
                                        }
                                    }

                                    Text(stringResource(R.string.academic_subject_hw_heading, subjHomeworks.size), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = WarmAmber)
                                    if (subjHomeworks.isEmpty() && hasArchiveSnapshot) {
                                        Text(stringResource(R.string.academic_subject_hw_empty), fontSize = tanweerTextSize(11f), color = TextMuted)
                                    } else {
                                        subjHomeworks.take(5).forEach { hw ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(MidnightBackground.copy(alpha = 0.5f))
                                                    .clickable { previewHomework = hw }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(stringResource(R.string.academic_subject_hw_due_item, hw.title, hw.dueDate), fontSize = tanweerTextSize(12f), color = TextSecondary, modifier = Modifier.weight(1f))
                                                Text("👁️", fontSize = tanweerTextSize(12f))
                                            }
                                        }
                                    }

                                    Text(stringResource(R.string.academic_subject_exams_heading, subjExams.size), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold, color = RubyRed)
                                    if (subjExams.isEmpty() && hasArchiveSnapshot) {
                                        Text(stringResource(R.string.academic_subject_exams_empty), fontSize = tanweerTextSize(11f), color = TextMuted)
                                    } else {
                                        subjExams.take(5).forEach { ex ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(MidnightBackground.copy(alpha = 0.5f))
                                                    .clickable { previewExam = ex }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text("  • ${ex.examDate}: ${ex.title}", fontSize = tanweerTextSize(12f), color = TextSecondary, modifier = Modifier.weight(1f))
                                                Text("👁️", fontSize = tanweerTextSize(12f))
                                            }
                                        }
                                    }

                                    Button(
                                        onClick = { viewModel.openSubjectKnowledgeBase(subject.id) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = subjColor.copy(alpha = 0.2f)),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text(stringResource(R.string.academic_open_kb_btn), fontSize = tanweerTextSize(12f), color = subjColor, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Modal Previews for Academic Archive Items
    previewContent?.let { content ->
        AcademicContentPreviewDialog(
            content = content,
            onDismiss = { previewContent = null },
            onAttachmentOpened = { attachment, viewReceipt ->
                if (currentUser?.role.equals("STUDENT", ignoreCase = true)) {
                    viewModel.recordLessonPageView(
                        contentId = content.id,
                        pageId = attachment.id,
                        groupId = content.groupId.ifBlank { activeGroupId },
                        totalPagesCountHint = content.media.size,
                        viewReceipt = viewReceipt,
                        attachmentUrl = attachment.uri
                    )
                }
            }
        )
    }

    previewHomework?.let { hw ->
        AcademicHomeworkPreviewDialog(
            homework = hw,
            onDismiss = { previewHomework = null }
        )
    }

    previewExam?.let { ex ->
        AcademicExamPreviewDialog(
            exam = ex,
            onDismiss = { previewExam = null }
        )
    }
}

@Composable
internal fun AcademicContentPreviewDialog(
    content: com.magd.tanweer.data.model.ContentItem,
    onDismiss: () -> Unit,
    onAttachmentOpened: ((com.magd.tanweer.util.AcademicAttachmentItem, String?) -> Unit)? = null
) {
    val attachments = remember(content.media) {
        AcademicAttachmentPolicy.fromMedia(content.media, NetworkModule.apiBaseUrl)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent)
            ) {
                Text(stringResource(R.string.academic_close_preview), color = TextOnAccent)
            }
        },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(content.subjectIcon.ifEmpty { "📚" }, fontSize = tanweerTextSize(22f))
                    Column {
                        Text(
                            text = content.subjectName,
                            fontSize = tanweerTextSize(13f),
                            color = CyanAccent,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = content.title,
                            fontSize = tanweerTextSize(15f),
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.academic_preview_lesson_date, content.studyDate), fontSize = tanweerTextSize(12f), color = TextSecondary)
                    Text(stringResource(R.string.academic_preview_author, content.authorName), fontSize = tanweerTextSize(12f), color = TextSecondary)
                }

                if (content.authorGradeSection.isNotBlank()) {
                    Text(stringResource(R.string.academic_preview_section, content.authorGradeSection), fontSize = tanweerTextSize(11f), color = TextMuted)
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MidnightBackground.copy(alpha = 0.8f))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.academic_preview_lesson_body_label), fontSize = tanweerTextSize(11f), color = TextMuted)
                        Text(
                            text = (content.description ?: "").ifBlank { stringResource(R.string.academic_preview_lesson_no_desc) },
                            fontSize = tanweerTextSize(13f),
                            color = TextPrimary
                        )
                    }
                }

                if (attachments.isNotEmpty()) {
                    AcademicAttachmentStrip(
                        attachments = attachments,
                        lessonContentId = content.id,
                        onAttachmentOpenedWithReceipt = onAttachmentOpened
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(stringResource(R.string.academic_preview_views, content.viewsCount), fontSize = tanweerTextSize(11f), color = TextMuted)
                    Text(stringResource(R.string.academic_preview_useful, content.usefulCount), fontSize = tanweerTextSize(11f), color = TextMuted)
                }
            }
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
fun AcademicHomeworkPreviewDialog(
    homework: com.magd.tanweer.data.model.HomeworkItem,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = WarmAmber)
            ) {
                Text(stringResource(R.string.academic_close_btn), color = TextOnAccent)
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("📝", fontSize = tanweerTextSize(22f))
                Column {
                    Text(text = stringResource(R.string.academic_preview_hw_subject, homework.subjectName), fontSize = tanweerTextSize(13f), color = WarmAmber, fontWeight = FontWeight.Bold)
                    Text(text = homework.title, fontSize = tanweerTextSize(15f), color = TextPrimary, fontWeight = FontWeight.Bold)
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassMetadataBlock(
                    badges = {
                        val isOfficialHw = homework.taskType == "OFFICIAL" || homework.taskType == "HOMEWORK"
                        GlassPill(
                            text = if (isOfficialHw) stringResource(R.string.academic_preview_hw_official) else stringResource(R.string.academic_preview_hw_shared),
                            color = if (isOfficialHw) WarmAmber else CyanAccent,
                            bgColor = (if (isOfficialHw) WarmAmber else CyanAccent).copy(alpha = 0.15f)
                        )
                    },
                    supportingContent = {
                        Text(
                            text = stringResource(R.string.academic_preview_hw_due, homework.dueDate),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MidnightBackground.copy(alpha = 0.8f))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.academic_preview_hw_questions_label), fontSize = tanweerTextSize(11f), color = TextMuted)
                        val hwDesc = homework.details ?: homework.questionNumbers ?: homework.pageNumbers ?: ""
                        Text(
                            text = hwDesc.ifBlank { stringResource(R.string.academic_preview_hw_no_details) },
                            fontSize = tanweerTextSize(13f),
                            color = TextPrimary
                        )
                    }
                }
                if (homework.mediaUrls.isNotEmpty()) {
                    AcademicAttachmentStrip(
                        attachments = AcademicAttachmentPolicy.fromUrls(homework.mediaUrls, NetworkModule.apiBaseUrl)
                    )
                }
            }
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
fun AcademicExamPreviewDialog(
    exam: com.magd.tanweer.data.model.ExamItem,
    onDismiss: () -> Unit
) {
    val examTypeAr = localizedExamTypeLabel(exam.examType)

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = RubyRed)
            ) {
                Text(stringResource(R.string.academic_close_btn), color = TextOnAccent)
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("📑", fontSize = tanweerTextSize(22f))
                Column {
                    Text(text = stringResource(R.string.academic_preview_exam_subject, exam.subjectName), fontSize = tanweerTextSize(13f), color = RubyRed, fontWeight = FontWeight.Bold)
                    Text(text = exam.title, fontSize = tanweerTextSize(15f), color = TextPrimary, fontWeight = FontWeight.Bold)
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassMetadataBlock(
                    badges = {
                        GlassPill(
                            text = examTypeAr,
                            color = RubyRed,
                            bgColor = RubyRed.copy(alpha = 0.15f)
                        )
                    },
                    supportingContent = {
                        Text(
                            text = stringResource(R.string.academic_preview_exam_date, exam.examDate),
                            fontSize = tanweerTextSize(12f),
                            color = TextSecondary,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MidnightBackground.copy(alpha = 0.8f))
                        .padding(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.academic_preview_exam_syllabus_label), fontSize = tanweerTextSize(11f), color = TextMuted)
                        Text(
                            text = (exam.notes ?: "").ifBlank { stringResource(R.string.academic_preview_exam_default_notes) },
                            fontSize = tanweerTextSize(13f),
                            color = TextPrimary
                        )
                    }
                }
            }
        },
        containerColor = MidnightSurface,
        shape = RoundedCornerShape(16.dp)
    )
}
