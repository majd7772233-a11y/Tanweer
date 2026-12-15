package com.magd.tanweer.ui.screens

import com.magd.tanweer.util.AcademicAttachmentPolicy
import com.magd.tanweer.util.ClassKnowledgeBasePresentationPolicy
import com.magd.tanweer.data.remote.NetworkModule
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.magd.tanweer.R
import com.magd.tanweer.data.model.*
import com.magd.tanweer.ui.GroupSyncSource
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import com.magd.tanweer.util.HomeworkPageReferencePolicy

@Composable
fun ClassKnowledgeBaseScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId ?: "" }
    val groupSyncScopeIds by viewModel.groupSyncScopeIds.collectAsStateWithLifecycle()
    val sectionContentsSyncState by viewModel.sectionContentsSyncState.collectAsStateWithLifecycle()
    val homeworkSyncState by viewModel.homeworkSyncState.collectAsStateWithLifecycle()
    val examsSyncState by viewModel.examsSyncState.collectAsStateWithLifecycle()
    val issuesSyncState by viewModel.issuesSyncState.collectAsStateWithLifecycle()
    val librarySyncState by viewModel.librarySyncState.collectAsStateWithLifecycle()
    val librarySyncGradeId by viewModel.librarySyncGradeId.collectAsStateWithLifecycle()
    val scopedContentsSyncState = syncStateForScope(sectionContentsSyncState, groupSyncScopeIds[GroupSyncSource.CONTENTS], activeGroupId)
    val scopedHomeworkSyncState = syncStateForScope(homeworkSyncState, groupSyncScopeIds[GroupSyncSource.HOMEWORKS], activeGroupId)
    val scopedExamsSyncState = syncStateForScope(examsSyncState, groupSyncScopeIds[GroupSyncSource.EXAMS], activeGroupId)
    val scopedIssuesSyncState = syncStateForScope(issuesSyncState, groupSyncScopeIds[GroupSyncSource.ISSUES], activeGroupId)

    val hasContentsSnapshot = hasAuthoritativeSnapshot(scopedContentsSyncState)
    val hasHomeworkSnapshot = hasAuthoritativeSnapshot(scopedHomeworkSyncState)
    val hasExamsSnapshot = hasAuthoritativeSnapshot(scopedExamsSyncState)
    val hasIssuesSnapshot = hasAuthoritativeSnapshot(scopedIssuesSyncState)

    val selectedSubjectId by viewModel.selectedKnowledgeBaseSubjectId.collectAsStateWithLifecycle()

    val gradeSubjects = remember(currentUser?.gradeId) {
        SchoolHierarchy.getSubjectsForGrade(currentUser?.gradeId ?: 11)
    }

    val currentSubject = remember(selectedSubjectId, gradeSubjects) {
        gradeSubjects.find { it.id == selectedSubjectId }
    }

    if (currentSubject == null) {
        // Show comprehensive Subject Catalog Grid for selecting any subject without forcing Math
        SubjectHubCatalog(
            subjects = gradeSubjects,
            gradeName = currentUser?.gradeName ?: stringResource(R.string.kb_default_grade_name),
            onSelectSubject = { subjId ->
                viewModel.openSubjectKnowledgeBase(subjId)
            },
        )
        return
    }

    // Load data for active subject
    val contents by viewModel.repository.getContentsBySubject(activeGroupId, currentSubject.id)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val subjectContents = remember(contents, currentSubject) {
        contents.filter { it.subjectId == currentSubject.id }
    }

    val homeworks by viewModel.repository.getHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val subjectHomeworks = remember(homeworks, currentSubject) {
        homeworks.filter { it.subjectId == currentSubject.id }
    }

    val exams by viewModel.repository.getExams(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val subjectExams = remember(exams, currentSubject) {
        exams.filter { it.subjectId == currentSubject.id }
    }

    val issues by viewModel.repository.getIssues(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val subjectIssues = remember(issues, currentSubject) {
        issues.filter { it.subjectId == currentSubject.id }
    }

    val allBooks by viewModel.repository.getBooks(currentUser?.gradeId ?: 11)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val subjectBook = remember(allBooks, currentSubject) {
        allBooks.find { it.subjectId == currentSubject.id }
    }
    val contentProgressMap by viewModel.homeworkV2Repository
        .observeContentProgress(currentUser?.id.orEmpty(), activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyMap())

    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0: الدروس, 1: الواجبات, 2: الاختبارات, 3: الأسئلة, 4: الكتاب
    var correctionDialogContent by remember { mutableStateOf<ContentItem?>(null) }

    val themeColor = try {
        Color(android.graphics.Color.parseColor(currentSubject.colorHex))
    } catch (_: Exception) {
        CyanAccent
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
    ) {
        // Top Header — the single Back action is owned by TanweerApp.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = stringResource(R.string.kb_header_title),
                    fontSize = tanweerTextSize(15f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Text(
                    text = "${currentUser?.gradeName ?: ""} • ${currentSubject.name}",
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary
                )
            }
        }

        // Horizontal Subject Selector Row
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(GlassSurface)
                        .border(1.dp, GlassBorderSubtle, RoundedCornerShape(20.dp))
                        .clickable { viewModel.openSubjectKnowledgeBase(null) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.kb_all_subjects_chip),
                        fontSize = tanweerTextSize(13f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                }
            }
            items(gradeSubjects, key = { it.id }) { subj ->
                val isSelected = subj.id == currentSubject.id
                val subjColor = try {
                    Color(android.graphics.Color.parseColor(subj.colorHex))
                } catch (_: Exception) {
                    CyanAccent
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isSelected) subjColor.copy(alpha = 0.25f) else GlassSurface)
                        .border(
                            1.dp,
                            if (isSelected) subjColor else GlassBorderSubtle,
                            RoundedCornerShape(20.dp)
                        )
                        .clickable { viewModel.openSubjectKnowledgeBase(subj.id) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(subj.icon, fontSize = tanweerTextSize(16f))
                        Text(
                            text = subj.name,
                            fontSize = tanweerTextSize(13f),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) subjColor else TextSecondary
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Hero Subject Card
        GlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            backgroundColor = themeColor.copy(alpha = 0.12f),
            borderColor = themeColor.copy(alpha = 0.4f)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(themeColor.copy(alpha = 0.25f))
                                .border(1.dp, themeColor, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(currentSubject.icon, fontSize = tanweerTextSize(22f))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = currentSubject.name,
                                fontSize = tanweerTextSize(18f),
                                fontWeight = FontWeight.Black,
                                color = TextPrimary
                            )
                            Text(
                                text = stringResource(R.string.kb_official_section_subtitle, currentUser?.gradeName ?: ""),
                                fontSize = tanweerTextSize(12f),
                                color = TextSecondary
                            )
                        }
                    }

                    if (subjectBook != null) {
                        Button(
                            onClick = { viewModel.openBookInPdfReader(subjectBook) },
                            colors = ButtonDefaults.buttonColors(containerColor = themeColor),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Book, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.kb_book_btn), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Stats Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    KnowledgeStatItem(stringResource(R.string.kb_stat_lessons), ClassKnowledgeBasePresentationPolicy.countLabel(subjectContents.size, hasContentsSnapshot), themeColor)
                    KnowledgeStatItem(stringResource(R.string.kb_stat_homework), ClassKnowledgeBasePresentationPolicy.countLabel(subjectHomeworks.size, hasHomeworkSnapshot), WarmAmber)
                    KnowledgeStatItem(stringResource(R.string.kb_stat_exams), ClassKnowledgeBasePresentationPolicy.countLabel(subjectExams.size, hasExamsSnapshot), RubyRed)
                    KnowledgeStatItem(stringResource(R.string.kb_stat_questions), ClassKnowledgeBasePresentationPolicy.countLabel(subjectIssues.size, hasIssuesSnapshot), EmeraldGreen)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Tabs Row
        ScrollableTabRow(
            selectedTabIndex = activeTab,
            containerColor = Color.Transparent,
            contentColor = CyanAccent,
            edgePadding = 16.dp,
            divider = {}
        ) {
            Tab(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                text = { Text(stringResource(R.string.kb_tab_lessons, ClassKnowledgeBasePresentationPolicy.countLabel(subjectContents.size, hasContentsSnapshot)), fontSize = tanweerTextSize(13f)) }
            )
            Tab(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                text = { Text(stringResource(R.string.kb_tab_homework, ClassKnowledgeBasePresentationPolicy.countLabel(subjectHomeworks.size, hasHomeworkSnapshot)), fontSize = tanweerTextSize(13f)) }
            )
            Tab(
                selected = activeTab == 2,
                onClick = { activeTab = 2 },
                text = { Text(stringResource(R.string.kb_tab_exams, ClassKnowledgeBasePresentationPolicy.countLabel(subjectExams.size, hasExamsSnapshot)), fontSize = tanweerTextSize(13f)) }
            )
            Tab(
                selected = activeTab == 3,
                onClick = { activeTab = 3 },
                text = { Text(stringResource(R.string.kb_tab_issues, ClassKnowledgeBasePresentationPolicy.countLabel(subjectIssues.size, hasIssuesSnapshot)), fontSize = tanweerTextSize(13f)) }
            )
            Tab(
                selected = activeTab == 4,
                onClick = { activeTab = 4 },
                text = { Text(stringResource(R.string.kb_tab_book), fontSize = tanweerTextSize(13f)) }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Tab Content
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (activeTab) {
                0 -> {
                    if (subjectContents.isEmpty()) {
                        item {
                            if (hasAuthoritativeSnapshot(scopedContentsSyncState)) {
                                EmptyStateKnowledge(stringResource(R.string.kb_empty_lessons, currentSubject.name))
                            } else {
                                PendingSyncEmptyState(stringResource(R.string.kb_pending_lessons, currentSubject.name), scopedContentsSyncState)
                            }
                        }
                    } else {
                        item {
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = GlassSurface
                            ) {
                                Text(
                                    text = stringResource(R.string.hw_v2_lesson_progress_disclaimer),
                                    color = TextMuted,
                                    fontSize = tanweerTextSize(10.5f),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        items(subjectContents, key = { it.id }) { item ->
                            val progress = contentProgressMap[item.id]
                            KnowledgeContentCard(
                                item = item,
                                progress = progress,
                                onMarkOpened = {
                                    viewModel.recordLessonProgress(
                                        contentId = item.id,
                                        groupId = activeGroupId,
                                        viewedPageIds = emptyList(),
                                        totalPagesCount = item.media.size
                                    )
                                },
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
                                },
                                onRequestCorrection = { correctionDialogContent = item }
                            )
                        }
                    }
                }
                1 -> {
                    if (subjectHomeworks.isEmpty()) {
                        item {
                            if (hasAuthoritativeSnapshot(scopedHomeworkSyncState)) {
                                EmptyStateKnowledge(stringResource(R.string.kb_empty_homework))
                            } else {
                                PendingSyncEmptyState(stringResource(R.string.kb_pending_homework, currentSubject.name), scopedHomeworkSyncState)
                            }
                        }
                    } else {
                        items(subjectHomeworks, key = { it.id }) { hw ->
                            KnowledgeHomeworkCard(
                                homework = hw,
                                onOpenPdfPage = { page ->
                                    if (subjectBook != null) {
                                        viewModel.openBookInPdfReader(subjectBook, targetPage = page)
                                    } else {
                                        Toast.makeText(context, context.getString(R.string.kb_book_not_found_toast), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                }
                2 -> {
                    if (subjectExams.isEmpty()) {
                        item {
                            if (hasAuthoritativeSnapshot(scopedExamsSyncState)) {
                                EmptyStateKnowledge(stringResource(R.string.kb_empty_exams))
                            } else {
                                PendingSyncEmptyState(stringResource(R.string.kb_pending_exams, currentSubject.name), scopedExamsSyncState)
                            }
                        }
                    } else {
                        items(subjectExams, key = { it.id }) { exam ->
                            KnowledgeExamCard(exam)
                        }
                    }
                }
                3 -> {
                    if (subjectIssues.isEmpty()) {
                        item {
                            if (hasAuthoritativeSnapshot(scopedIssuesSyncState)) {
                                EmptyStateKnowledge(stringResource(R.string.kb_empty_issues))
                            } else {
                                PendingSyncEmptyState(stringResource(R.string.kb_pending_issues, currentSubject.name), scopedIssuesSyncState)
                            }
                        }
                    } else {
                        items(subjectIssues, key = { it.id }) { issue ->
                            KnowledgeIssueCard(issue, currentUserId = currentUser?.id.orEmpty())
                        }
                    }
                }
                4 -> {
                    item {
                        if (subjectBook != null) {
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
                                                text = subjectBook.title,
                                                fontSize = tanweerTextSize(16f),
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary
                                            )
                                            Text(
                                                text = stringResource(R.string.kb_book_edition_size, subjectBook.fileSizeMb.toString()),
                                                fontSize = tanweerTextSize(12f),
                                                color = TextSecondary
                                            )
                                        }
                                        Button(
                                            onClick = { viewModel.openBookInPdfReader(subjectBook) },
                                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent)
                                        ) {
                                            Text(stringResource(R.string.kb_open_reader_btn), color = Color.Black, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        } else {
                            if (hasAuthoritativeGradeSnapshot(currentUser?.gradeId, librarySyncGradeId, librarySyncState)) {
                                EmptyStateKnowledge(stringResource(R.string.kb_empty_book))
                            } else {
                                PendingSyncEmptyState(stringResource(R.string.kb_pending_book, currentSubject.name), librarySyncState)
                            }
                        }
                    }
                }
            }
        }
    }

    // Correction Modal
    if (correctionDialogContent != null) {
        val item = correctionDialogContent!!
        CorrectionRequestModal(
            contentItem = item,
            onDismiss = { correctionDialogContent = null },
            onSubmit = { field, orig, prop, reason ->
                viewModel.submitCorrection(item.id, activeGroupId, field, orig, prop, reason) { ok, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (ok) correctionDialogContent = null
                }
            }
        )
    }
}

@Composable
fun KnowledgeStatItem(label: String, value: String, color: Color) {
    Column(
        modifier = Modifier.widthIn(min = 58.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(value, fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Black, color = color)
        Text(
            label,
            fontSize = tanweerTextSize(11f),
            color = TextMuted,
            maxLines = 2,
            softWrap = true,
            textAlign = TextAlign.Center
        )
    }
}
@Composable
internal fun KnowledgeContentCard(
    item: ContentItem,
    progress: com.magd.tanweer.data.model.ContentProgressItem? = null,
    onMarkOpened: (() -> Unit)? = null,
    onAttachmentOpened: ((com.magd.tanweer.util.AcademicAttachmentItem, String?) -> Unit)? = null,
    onRequestCorrection: () -> Unit
) {
    val hasPages = item.media.isNotEmpty()
    val stageLabel = progress?.let {
        HomeworkV2StatusLabels.lessonProgressStageLabel(it.progressStage, it.completionPolicy)
    }
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.title,
                        fontSize = tanweerTextSize(14f),
                        fontWeight = FontWeight.Bold,
                        color = CyanAccent
                    )
                    Text(
                        text = stringResource(R.string.kb_doc_date, item.studyDate),
                        fontSize = tanweerTextSize(11f),
                        color = TextMuted,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!stageLabel.isNullOrBlank()) {
                        Text(
                            text = if (hasPages && progress != null) {
                                stringResource(R.string.kb_pages_progress, stageLabel, progress.viewedPagesCount, maxOf(progress.totalPagesCount, item.media.size))
                            } else {
                                stageLabel
                            },
                            fontSize = tanweerTextSize(10.5f),
                            color = if (progress?.isCompleted == true) EmeraldGreen else WarmAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (onMarkOpened != null && !hasPages) {
                    TextButton(onClick = onMarkOpened) {
                        Text(
                            text = if (progress != null) stringResource(R.string.kb_opened_btn) else stringResource(R.string.kb_mark_opened_btn),
                            fontSize = tanweerTextSize(11f),
                            color = CyanAccent
                        )
                    }
                }
                TextButton(onClick = onRequestCorrection) {
                    Text(stringResource(R.string.kb_correction_btn), fontSize = tanweerTextSize(11f), color = RubyRed)
                }
            }
            if (!item.description.isNull_or_empty()) {
                Text(
                    text = item.description!!,
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            val attachments = remember(item.media) {
                AcademicAttachmentPolicy.fromMedia(item.media, NetworkModule.apiBaseUrl)
            }
            AcademicAttachmentStrip(
                attachments = attachments,
                lessonContentId = item.id,
                onAttachmentOpenedWithReceipt = onAttachmentOpened
            )

        }
    }
}

@Composable
fun KnowledgeHomeworkCard(
    homework: HomeworkItem,
    onOpenPdfPage: (Int) -> Unit
) {
    val pageReference = remember(homework.pageNumbers, homework.details) {
        HomeworkPageReferencePolicy.parse(homework.pageNumbers, homework.details)
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = homework.title,
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
                Text(
                    text = stringResource(R.string.kb_due_date_label, homework.dueDate),
                    fontSize = tanweerTextSize(11f),
                    color = WarmAmber,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (!homework.details.isNull_or_empty()) {
                Text(
                    text = homework.details!!,
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (pageReference != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (pageReference.isRange) {
                        stringResource(R.string.kb_pages_range_label, pageReference.firstPage, pageReference.lastPage)
                    } else {
                        stringResource(R.string.kb_page_single_label, pageReference.firstPage)
                    },
                    fontSize = tanweerTextSize(11f),
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = { onOpenPdfPage(pageReference.firstPageIndex) },
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent.copy(alpha = 0.2f)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    val actionLabel = if (pageReference.isRange) {
                        stringResource(R.string.kb_open_range_start_btn, pageReference.firstPage)
                    } else {
                        stringResource(R.string.kb_open_page_btn, pageReference.firstPage)
                    }
                    Text(actionLabel, fontSize = tanweerTextSize(11f), color = CyanAccent, fontWeight = FontWeight.Bold)
                }
            }
            val attachments = remember(homework.mediaUrls) {
                AcademicAttachmentPolicy.fromUrls(homework.mediaUrls, NetworkModule.apiBaseUrl)
            }
            AcademicAttachmentStrip(attachments = attachments)

        }
    }
}

@Composable
fun KnowledgeExamCard(exam: ExamItem) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = GlassSurface,
        borderColor = RubyRed.copy(alpha = 0.4f)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    exam.title,
                    fontSize = tanweerTextSize(14f),
                    fontWeight = FontWeight.Bold,
                    color = RubyRed
                )
                Text(
                    stringResource(R.string.kb_exam_date_label, exam.examDate),
                    fontSize = tanweerTextSize(11f),
                    color = TextMuted,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (!exam.requiredChapters.isNull_or_empty()) {
                Text(stringResource(R.string.kb_exam_required_label, localizedChapterListLabel(exam.requiredChapters)), fontSize = tanweerTextSize(12f), color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
fun KnowledgeIssueCard(
    issue: IssueItem,
    currentUserId: String = ""
) {
    val statusLabel = ClassKnowledgeBasePresentationPolicy.issueStatusLabel(issue.status)
    val statusColor = when (issue.status.trim().uppercase()) {
        "SOLVED", "CLOSED" -> EmeraldGreen
        "IN_DISCUSSION" -> WarmAmber
        else -> CyanAccent
    }
    val ownerLabel = ClassKnowledgeBasePresentationPolicy.issueOwnerLabel(
        createdByUserId = issue.createdByUserId,
        currentUserId = currentUserId,
        authorName = issue.authorName
    )

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = GlassSurface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                issue.title,
                fontSize = tanweerTextSize(14f),
                fontWeight = FontWeight.Bold,
                color = TextPrimary
            )
            if (!issue.description.isNull_or_empty()) {
                Text(
                    issue.description!!,
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            GlassMetadataBlock(
                badges = {
                    GlassPill(
                        text = statusLabel,
                        color = statusColor,
                        bgColor = statusColor.copy(alpha = 0.15f)
                    )
                    GlassPill(
                        text = ownerLabel,
                        color = PurpleAccent,
                        bgColor = PurpleAccent.copy(alpha = 0.15f)
                    )
                },
                supportingContent = {
                    Text(
                        text = stringResource(R.string.kb_issue_replies_count, issue.commentsCount.coerceAtLeast(0)),
                        fontSize = tanweerTextSize(11f),
                        color = CyanAccent,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            )
        }
    }
}
@Composable
fun EmptyStateKnowledge(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(message, fontSize = tanweerTextSize(13f), color = TextMuted)
    }
}

@Composable
fun CorrectionRequestModal(
    contentItem: ContentItem,
    onDismiss: () -> Unit,
    onSubmit: (String, String, String, String?) -> Unit
) {
    var fieldName by remember { mutableStateOf("TITLE") }
    var proposedValue by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kb_correction_modal_title), fontSize = tanweerTextSize(16f), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.kb_correction_lesson_title, contentItem.title), fontSize = tanweerTextSize(12f), color = TextSecondary)

                Text(stringResource(R.string.kb_correction_field_prompt), fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = fieldName == "TITLE",
                        onClick = { fieldName = "TITLE" },
                        label = { Text(stringResource(R.string.kb_correction_field_title), fontSize = tanweerTextSize(11f)) }
                    )
                    FilterChip(
                        selected = fieldName == "DESCRIPTION",
                        onClick = { fieldName = "DESCRIPTION" },
                        label = { Text(stringResource(R.string.kb_correction_field_desc), fontSize = tanweerTextSize(11f)) }
                    )
                    FilterChip(
                        selected = fieldName == "STUDY_DATE",
                        onClick = { fieldName = "STUDY_DATE" },
                        label = { Text(stringResource(R.string.kb_correction_field_date), fontSize = tanweerTextSize(11f)) }
                    )
                    FilterChip(
                        selected = fieldName == "PAGE_NUMBERS",
                        onClick = { fieldName = "PAGE_NUMBERS" },
                        label = { Text(stringResource(R.string.kb_correction_field_pages), fontSize = tanweerTextSize(11f)) }
                    )
                }

                OutlinedTextField(
                    value = proposedValue,
                    onValueChange = { proposedValue = it },
                    label = { Text(stringResource(R.string.kb_correction_value_label)) },
                    placeholder = {
                        Text(
                            when (fieldName) {
                                "TITLE" -> stringResource(R.string.kb_correction_placeholder_title)
                                "DESCRIPTION" -> stringResource(R.string.kb_correction_placeholder_desc)
                                "STUDY_DATE" -> "YYYY-MM-DD"
                                else -> stringResource(R.string.kb_correction_placeholder_pages)
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(stringResource(R.string.kb_correction_reason_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (proposedValue.isNotBlank()) {
                        val orig = when (fieldName) {
                            "TITLE" -> contentItem.title
                            "DESCRIPTION" -> contentItem.description ?: ""
                            "STUDY_DATE" -> contentItem.studyDate
                            else -> ""
                        }
                        onSubmit(fieldName, orig, proposedValue.trim(), reason.trim().ifBlank { null })
                    }
                },
                enabled = proposedValue.isNotBlank()
            ) {
                Text(stringResource(R.string.kb_correction_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.academic_close_btn)) }
        }
    )
}

private fun String?.isNull_or_empty(): Boolean = this == null || this.trim().isEmpty()

@Composable
private fun SubjectHubCatalog(
    subjects: List<com.magd.tanweer.data.model.SubjectItem>,
    gradeName: String,
    onSelectSubject: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(16.dp)
    ) {
        Column {
            Text(
                text = stringResource(R.string.kb_catalog_title),
                fontSize = tanweerTextSize(18f),
                fontWeight = FontWeight.Black,
                color = CyanAccent
            )
            Text(
                text = stringResource(R.string.kb_catalog_subtitle, gradeName),
                fontSize = tanweerTextSize(12f),
                color = TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(subjects.size) { index ->
                val subj = subjects[index]
                val subjColor = try {
                    Color(android.graphics.Color.parseColor(subj.colorHex))
                } catch (_: Exception) {
                    CyanAccent
                }

                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = subjColor.copy(alpha = 0.12f),
                    borderColor = subjColor.copy(alpha = 0.4f),
                    onClick = { onSelectSubject(subj.id) }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(text = subj.icon, fontSize = tanweerTextSize(32f))
                        Text(
                            text = subj.name,
                            fontSize = tanweerTextSize(14f),
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        GlassPill(
                            text = stringResource(R.string.kb_browse_repo_pill),
                            color = subjColor,
                            bgColor = subjColor.copy(alpha = 0.2f)
                        )
                    }
                }
            }
        }
    }
}
