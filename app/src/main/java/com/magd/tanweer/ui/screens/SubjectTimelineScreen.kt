package com.magd.tanweer.ui.screens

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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.SubjectItem
import com.magd.tanweer.data.model.ContentItem
import com.magd.tanweer.data.model.HomeworkItem
import com.magd.tanweer.data.model.ExamItem
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.SubScreen
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*

data class RealTimelineItem(
    val id: String,
    val rawDate: String,
    val formattedDate: String,
    val title: String,
    val description: String,
    val author: String,
    val type: String, // "LESSON", "HOMEWORK", "EXAM"
    val isCompleted: Boolean = false,
    val content: ContentItem? = null,
    val homework: HomeworkItem? = null,
    val exam: ExamItem? = null
)

@Composable
fun SubjectTimelineScreen(
    viewModel: TanweerViewModel
) {

    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()
    val sectionContentsSyncState by viewModel.sectionContentsSyncState.collectAsStateWithLifecycle()
    val homeworkSyncState by viewModel.homeworkSyncState.collectAsStateWithLifecycle()
    val examsSyncState by viewModel.examsSyncState.collectAsStateWithLifecycle()
    val scopedContentsSyncState = syncStateForScope(sectionContentsSyncState, groupSyncScopeIds[GroupSyncSource.CONTENTS], activeGroupId)
    val scopedHomeworkSyncState = syncStateForScope(homeworkSyncState, groupSyncScopeIds[GroupSyncSource.HOMEWORKS], activeGroupId)
    val scopedExamsSyncState = syncStateForScope(examsSyncState, groupSyncScopeIds[GroupSyncSource.EXAMS], activeGroupId)
    val timelineSourceStates = listOf(scopedContentsSyncState, scopedHomeworkSyncState, scopedExamsSyncState)
    val timelineSyncState = aggregateSyncStates(timelineSourceStates)
    val hasTimelineSnapshot = timelineSourceStates.all(::hasAuthoritativeSnapshot)

    val gradeSubjects = remember(currentUser?.gradeId) {
        viewModel.getScheduleSubjectsForCurrentGrade()
    }

    val context = LocalContext.current
    val defaultMathSubject = stringResource(R.string.timeline_default_subject_math)
    var selectedSubject by remember {
        mutableStateOf(gradeSubjects.firstOrNull() ?: SubjectItem("math", defaultMathSubject, "📐", "#00E5FF"))
    }

    var sortDescending by remember { mutableStateOf(true) }
    var previewContent by remember { mutableStateOf<ContentItem?>(null) }
    var previewHomework by remember { mutableStateOf<HomeworkItem?>(null) }
    var previewExam by remember { mutableStateOf<ExamItem?>(null) }

    // Fetch ALL lessons for the selected subject
    val subjectContents by viewModel.repository.getContentsBySubject(activeGroupId, selectedSubject.id)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val homeworks by viewModel.repository.getHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val exams by viewModel.repository.getExams(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val todayStr = remember { TanweerViewModel.getTodayDateString() }

    // Build real chronological timeline across all historical and upcoming events of this subject
    val realTimelineEvents = remember(selectedSubject, subjectContents, homeworks, exams, sortDescending, context) {
        val list = mutableListOf<RealTimelineItem>()

        subjectContents.forEach { c ->
            list.add(
                RealTimelineItem(
                    id = "lesson:${c.id}",
                    rawDate = c.studyDate,
                    formattedDate = TanweerViewModel.getFormattedArabicDate(c.studyDate),
                    title = context.getString(R.string.timeline_lesson_prefix, c.title),
                    description = c.description ?: context.getString(R.string.timeline_lesson_default_desc),
                    author = c.authorName.ifBlank { context.getString(R.string.timeline_lesson_default_author) },
                    type = "LESSON",
                    content = c
                )
            )
        }

        homeworks.filter { it.subjectId == selectedSubject.id }.forEach { h ->
            list.add(
                RealTimelineItem(
                    id = "homework:${h.id}",
                    rawDate = h.dueDate.ifBlank { h.studyDate },
                    formattedDate = context.getString(R.string.timeline_hw_due_prefix, h.dueDate),
                    title = context.getString(R.string.timeline_hw_prefix, h.title),
                    description = h.details ?: (h.pageNumbers?.let { context.getString(R.string.timeline_hw_pages, it) } ?: context.getString(R.string.timeline_hw_default_desc)),
                    author = if (h.isCompleted) context.getString(R.string.timeline_hw_completed_author) else context.getString(R.string.timeline_hw_section_task),
                    type = "HOMEWORK",
                    isCompleted = h.isCompleted,
                    homework = h
                )
            )
        }

        exams.filter { it.subjectId == selectedSubject.id }.forEach { e ->
            list.add(
                RealTimelineItem(
                    id = "exam:${e.id}",
                    rawDate = e.examDate,
                    formattedDate = context.getString(R.string.timeline_exam_date_prefix, e.examDate),
                    title = context.getString(R.string.timeline_exam_prefix, e.title),
                    description = e.requiredChapters ?: context.getString(R.string.timeline_exam_default_desc),
                    author = e.notes ?: context.getString(R.string.timeline_exam_default_author),
                    type = "EXAM",
                    exam = e
                )
            )
        }

        if (sortDescending) {
            list.sortedByDescending { it.rawDate }
        } else {
            list.sortedBy { it.rawDate }
        }
    }

    val subjectThemeColor = try {
        Color(android.graphics.Color.parseColor(selectedSubject.colorHex))
    } catch (_: Exception) {
        CyanAccent
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.timeline_header_title),
                        fontSize = tanweerTextSize(18f),
                        fontWeight = FontWeight.Black,
                        color = CyanAccent
                    )
                    Text(
                        text = stringResource(R.string.timeline_header_subtitle),
                        fontSize = tanweerTextSize(11f),
                        color = TextSecondary
                    )
                }

                // Sort toggle button
                IconButton(
                    onClick = { sortDescending = !sortDescending },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(GlassSurface)
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapVert,
                        contentDescription = stringResource(R.string.timeline_sort_cd),
                        tint = CyanAccent
                    )
                }
            }
        }

        // Horizontal Subject Selector
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(gradeSubjects, key = { it.id }) { subj ->
                    val isSelected = subj.id == selectedSubject.id
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) CyanGlow else MidnightSurface)
                            .border(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle, RoundedCornerShape(12.dp))
                            .clickable { selectedSubject = subj }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(text = subj.icon, fontSize = tanweerTextSize(16f))
                            Text(
                                text = subj.name,
                                fontSize = tanweerTextSize(12f),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) CyanAccent else TextPrimary,
                                modifier = Modifier.widthIn(max = 180.dp),
                                maxLines = 2,
                                softWrap = true,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Subject Overview Card
        item {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = subjectThemeColor.copy(alpha = 0.5f),
                backgroundColor = GlassSurface
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(selectedSubject.icon, fontSize = tanweerTextSize(24f))
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = selectedSubject.name,
                                fontSize = tanweerTextSize(15f),
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            Text(
                                text = stringResource(
                                    R.string.timeline_overview_counts,
                                    formatVerifiedCount(subjectContents.size, hasTimelineSnapshot),
                                    formatVerifiedCount(homeworks.count { it.subjectId == selectedSubject.id }, hasTimelineSnapshot),
                                    formatVerifiedCount(exams.count { it.subjectId == selectedSubject.id }, hasTimelineSnapshot)
                                ),
                                fontSize = tanweerTextSize(11f),
                                color = TextSecondary
                            )
                        }
                    }
                    GlassPill(
                        text = if (sortDescending) stringResource(R.string.timeline_sort_newest) else stringResource(R.string.timeline_sort_oldest),
                        color = subjectThemeColor,
                        bgColor = subjectThemeColor.copy(alpha = 0.15f)
                    )
                }
            }
        }

        // Timeline Section
        if (realTimelineEvents.isEmpty()) {
            item {
                if (hasTimelineSnapshot) {
                    EmptyStateGlass(
                        title = stringResource(R.string.timeline_empty_title, selectedSubject.name),
                        subtitle = stringResource(R.string.timeline_empty_subtitle),
                        icon = selectedSubject.icon,
                        actionButtonText = stringResource(R.string.timeline_empty_action, selectedSubject.name),
                        onActionClick = { viewModel.openUploadDialog(selectedSubject.id) }
                    )
                } else {
                    PendingSyncEmptyState(
                        dataLabel = stringResource(R.string.timeline_pending_label, selectedSubject.name),
                        syncState = timelineSyncState
                    )
                }
            }
        } else {
            items(realTimelineEvents, key = { it.id }) { event ->
                val isToday = event.rawDate == todayStr
                val isFuture = event.rawDate > todayStr

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    // Node indicator with vertical line
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(end = 12.dp, top = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(
                                    when (event.type) {
                                        "EXAM" -> RubyRed
                                        "HOMEWORK" -> if (event.isCompleted) EmeraldGreen else WarmAmber
                                        else -> subjectThemeColor
                                    }
                                )
                                .border(
                                    2.dp,
                                    if (isToday) Color.White else Color.Transparent,
                                    CircleShape
                                )
                        )
                        Box(
                            modifier = Modifier
                                .width(2.dp)
                                .height(56.dp)
                                .background(GlassBorderSubtle)
                        )
                    }

                    // Event Details Card
                    GlassCard(
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 6.dp)
                            .clickable {
                                when (event.type) {
                                    "LESSON" -> event.content?.let { lesson ->
                                        previewContent = lesson
                                        viewModel.recordLessonProgress(
                                            contentId = lesson.id,
                                            groupId = activeGroupId,
                                            viewedPageIds = emptyList(),
                                            totalPagesCount = lesson.media.size
                                        )
                                    }
                                    "HOMEWORK" -> event.homework?.let { previewHomework = it }
                                    "EXAM" -> event.exam?.let { previewExam = it }
                                }
                            },
                        backgroundColor = GlassSurface,
                        borderColor = if (isToday) CyanAccent else GlassBorderSubtle
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = event.title,
                                    fontSize = tanweerTextSize(14f),
                                    fontWeight = FontWeight.Bold,
                                    color = TextPrimary
                                )
                                GlassPill(
                                    text = when (event.type) {
                                        "EXAM" -> stringResource(R.string.timeline_pill_exam)
                                        "HOMEWORK" -> if (event.isCompleted) stringResource(R.string.timeline_pill_hw_done) else stringResource(R.string.timeline_pill_hw)
                                        else -> stringResource(R.string.timeline_pill_lesson)
                                    },
                                    color = when (event.type) {
                                        "EXAM" -> RubyRed
                                        "HOMEWORK" -> if (event.isCompleted) EmeraldGreen else WarmAmber
                                        else -> subjectThemeColor
                                    },
                                    bgColor = when (event.type) {
                                        "EXAM" -> RubyRed.copy(alpha = 0.15f)
                                        "HOMEWORK" -> if (event.isCompleted) EmeraldGreen.copy(alpha = 0.15f) else WarmAmber.copy(alpha = 0.15f)
                                        else -> subjectThemeColor.copy(alpha = 0.15f)
                                    }
                                )
                            }
                            Text(
                                text = event.description,
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.timeline_by_author, event.author),
                                    fontSize = tanweerTextSize(10f),
                                    color = TextMuted
                                )
                                Text(
                                    text = event.formattedDate,
                                    fontSize = tanweerTextSize(11f),
                                    color = if (isToday) CyanAccent else TextSecondary,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Reuse the detail previews already used by the academic archive.
    previewContent?.let { item ->
        AcademicContentPreviewDialog(
            content = item,
            onDismiss = { previewContent = null },
            onAttachmentOpened = { attachment, viewReceipt ->
                if (currentUser?.role.equals("STUDENT", ignoreCase = true)) {
                    viewModel.recordLessonPageView(
                        contentId = item.id,
                        pageId = attachment.id,
                        groupId = activeGroupId,
                        totalPagesCountHint = item.media.size,
                        viewReceipt = viewReceipt,
                        attachmentUrl = attachment.uri
                    )
                }
            }
        )
    }
    previewHomework?.let { item ->
        AcademicHomeworkPreviewDialog(
            homework = item,
            onDismiss = { previewHomework = null }
        )
    }
    previewExam?.let { item ->
        AcademicExamPreviewDialog(
            exam = item,
            onDismiss = { previewExam = null }
        )
    }
}
