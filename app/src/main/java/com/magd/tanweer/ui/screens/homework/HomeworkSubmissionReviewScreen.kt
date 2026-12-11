package com.magd.tanweer.ui.screens.homework

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.magd.tanweer.R
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun HomeworkSubmissionReviewScreen(
    viewModel: TanweerViewModel,
    homeworkId: String,
    homeworkTitle: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var rosterResponse by remember { mutableStateOf<HomeworkSubmissionsRosterResponse?>(null) }
    var isLoadingRoster by remember { mutableStateOf(true) }
    var rosterError by remember { mutableStateOf<String?>(null) }
    var selectedStatusFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var currentPage by rememberSaveable { mutableIntStateOf(1) }

    var inspectedStudentId by rememberSaveable { mutableStateOf<String?>(null) }
    var studentDetail by remember { mutableStateOf<StudentSubmissionDetailResponse?>(null) }
    var isLoadingDetail by remember { mutableStateOf(false) }

    fun loadRoster(page: Int = currentPage) {
        scope.launch {
            isLoadingRoster = true
            rosterError = null
            val res = viewModel.homeworkV2Repository.getSubmissionsRoster(
                homeworkId = homeworkId,
                status = selectedStatusFilter,
                query = searchQuery.trim().ifBlank { null },
                page = page,
                pageSize = 20
            )
            isLoadingRoster = false
            res.onSuccess {
                rosterResponse = it
                currentPage = it.page
            }.onFailure {
                rosterError = it.message ?: context.getString(R.string.hw_review_roster_load_err)
            }
        }
    }

    fun inspectStudent(studentId: String) {
        inspectedStudentId = studentId
        scope.launch {
            isLoadingDetail = true
            val res = viewModel.homeworkV2Repository.getStudentSubmissionDetail(homeworkId, studentId)
            isLoadingDetail = false
            res.onSuccess { studentDetail = it }
                .onFailure {
                    Toast.makeText(context, it.message ?: context.getString(R.string.hw_review_student_load_err), Toast.LENGTH_SHORT).show()
                }
        }
    }

    LaunchedEffect(homeworkId, selectedStatusFilter) {
        loadRoster(page = 1)
    }

    BackHandler {
        if (inspectedStudentId != null) {
            inspectedStudentId = null
            studentDetail = null
        } else {
            onClose()
        }
    }

    if (inspectedStudentId != null) {
        StudentSubmissionInspectPane(
            viewModel = viewModel,
            homeworkId = homeworkId,
            homeworkMaxPoints = rosterResponse?.homework?.totalPoints ?: 10.0,
            detail = studentDetail,
            isLoading = isLoadingDetail,
            onBack = {
                inspectedStudentId = null
                studentDetail = null
            },
            onReviewed = {
                inspectStudent(inspectedStudentId!!)
                loadRoster(currentPage)
            }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("teacher_submissions_roster_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onClose, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = CyanAccent)
                }
                Column {
                    Text(stringResource(R.string.hw_review_title), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                    Text(homeworkTitle, color = TextSecondary, fontSize = tanweerTextSize(12f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { loadRoster(currentPage) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.hw_review_refresh_cd), tint = CyanAccent)
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.hw_table_search_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                GlassButton(
                    text = stringResource(R.string.common_search),
                    size = GlassButtonSize.COMPACT,
                    onClick = { loadRoster(1) }
                )
            }

            val allLabel = stringResource(R.string.common_all)
            val reviewLabel = stringResource(R.string.hw_student_kpi_review)
            val submittedLabel = stringResource(R.string.hw_review_filter_submitted)
            val gradedLabel = stringResource(R.string.hw_student_kpi_graded)
            val returnedLabel = stringResource(R.string.hw_review_filter_returned)
            val notStartedLabel = stringResource(R.string.hw_review_filter_not_started)
            val missedLabel = stringResource(R.string.hw_student_kpi_missed)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val statuses = listOf(
                    null to allLabel,
                    "NEEDS_REVIEW" to reviewLabel,
                    "SUBMITTED" to submittedLabel,
                    "GRADED" to gradedLabel,
                    "RETURNED" to returnedLabel,
                    "NOT_STARTED" to notStartedLabel,
                    "MISSED" to missedLabel
                )
                items(statuses) { (key, label) ->
                    FilterChip(
                        selected = selectedStatusFilter == key,
                        onClick = { selectedStatusFilter = key },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (isLoadingRoster) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CyanAccent)
            }
        } else if (rosterError != null) {
            Box(modifier = Modifier.weight(1f).padding(16.dp), contentAlignment = Alignment.Center) {
                EmptyStateGlass(
                    title = stringResource(R.string.hw_review_empty_error_title),
                    subtitle = rosterError!!,
                    icon = "⚠️",
                    actionButtonText = stringResource(R.string.common_retry),
                    onActionClick = { loadRoster(currentPage) }
                )
            }
        } else {
            val rows = rosterResponse?.submissions.orEmpty()
            if (rows.isEmpty()) {
                Box(modifier = Modifier.weight(1f).padding(16.dp), contentAlignment = Alignment.Center) {
                    EmptyStateGlass(
                        title = stringResource(R.string.hw_review_empty_title),
                        subtitle = stringResource(R.string.hw_review_empty_sub),
                        icon = "📭"
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(rows, key = { it.studentId }) { row ->
                        val statusColor = when (row.status.uppercase()) {
                            "GRADED" -> EmeraldGreen
                            "RETURNED" -> WarmAmber
                            "NEEDS_REVIEW", "SUBMITTED" -> ElectricBlue
                            "MISSED" -> RubyRed
                            else -> TextSecondary
                        }
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("roster_student_${row.studentId}")
                                .clickable { inspectStudent(row.studentId) },
                            backgroundColor = MidnightSurface,
                            borderColor = statusColor.copy(alpha = 0.4f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(row.fullName, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        GlassPill(
                                            text = HomeworkV2StatusLabels.studentStatusLabel(row.status),
                                            color = statusColor,
                                            bgColor = statusColor.copy(alpha = 0.16f)
                                        )
                                        if (row.isLate) {
                                            GlassPill(text = stringResource(R.string.hw_review_late_pill), color = RubyRed, bgColor = RubyRed.copy(alpha = 0.14f))
                                        }
                                        if (row.submissionMediaCount > 0) {
                                            GlassPill(text = "📷 ${row.submissionMediaCount}", color = CyanAccent, bgColor = GlassSurface)
                                        }
                                    }
                                }

                                Column(horizontalAlignment = Alignment.End) {
                                    if (row.approvedScore != null && row.maxScore != null) {
                                        Text(
                                            text = "${row.approvedScore}/${row.maxScore}",
                                            color = EmeraldGreen,
                                            fontWeight = FontWeight.Black,
                                            fontSize = tanweerTextSize(14f)
                                        )
                                        Text(
                                            text = "${row.approvedPercentage?.toInt() ?: 0}% • ${HomeworkV2StatusLabels.gradeTierLabel(row.gradeTier)}",
                                            color = TextSecondary,
                                            fontSize = tanweerTextSize(11f)
                                        )
                                    } else {
                                        Text(stringResource(R.string.hw_review_ungraded), color = WarmAmber, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val resp = rosterResponse
        if (resp != null && resp.totalPages > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MidnightSurface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassOutlinedButton(
                    text = stringResource(R.string.common_previous),
                    enabled = resp.page > 1,
                    onClick = { loadRoster(resp.page - 1) }
                )
                Text(stringResource(R.string.hw_review_page_summary, resp.page, resp.totalPages, resp.totalCount), color = TextSecondary, fontSize = tanweerTextSize(12f))
                GlassOutlinedButton(
                    text = stringResource(R.string.common_next),
                    enabled = resp.page < resp.totalPages,
                    onClick = { loadRoster(resp.page + 1) }
                )
            }
        }
    }
}

@Composable
private fun StudentSubmissionInspectPane(
    viewModel: TanweerViewModel,
    homeworkId: String,
    homeworkMaxPoints: Double,
    detail: StudentSubmissionDetailResponse?,
    isLoading: Boolean,
    onBack: () -> Unit,
    onReviewed: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var zoomedImageUrl by remember { mutableStateOf<String?>(null) }
    var overallScoreStr by remember(detail?.student?.studentId, detail?.student?.approvedScore) {
        mutableStateOf(
            detail?.student?.approvedScore?.toString()
                ?: detail?.attempts?.firstOrNull()?.finalScore?.toString()
                ?: ""
        )
    }
    var overallFeedback by rememberSaveable(detail?.student?.studentId) { mutableStateOf("") }
    var returnReason by rememberSaveable(detail?.student?.studentId) { mutableStateOf("") }
    val perAnswerScores = remember(detail?.student?.studentId, detail?.attempts) {
        mutableStateMapOf<String, String>().apply {
            detail?.attempts?.forEach { att ->
                att.answers.forEach { ans ->
                    put(ans.id, (ans.awardedScore ?: ans.autoScore ?: 0.0).toString())
                }
            }
        }
    }
    val perAnswerNotes = remember(detail?.student?.studentId, detail?.attempts) {
        mutableStateMapOf<String, String>().apply {
            detail?.attempts?.forEach { att ->
                att.answers.forEach { ans ->
                    if (!ans.reviewNote.isNullOrBlank()) put(ans.id, ans.reviewNote)
                }
            }
        }
    }
    val perAnswerDecisions = remember(detail?.student?.studentId, detail?.attempts) {
        mutableStateMapOf<String, String?>()
    }
    val perAnswerLocks = remember(detail?.student?.studentId, detail?.attempts) {
        mutableStateMapOf<String, Boolean>().apply {
            detail?.attempts?.forEach { att ->
                att.answers.forEach { ans ->
                    put(ans.id, ans.isTeacherLocked)
                }
            }
        }
    }
    val selectedPagesToRetake = remember(detail?.student?.studentId) { mutableStateListOf<Int>() }
    var isSavingReview by remember { mutableStateOf(false) }
    var showReturnDialog by remember { mutableStateOf(false) }

    val latestAttempt = detail?.attempts?.firstOrNull()
    val latestHandwritten = detail?.handwrittenSubmissions?.firstOrNull()

    fun submitReview(action: String, reason: String? = null, pagesToRetake: List<Int>? = null) {
        val studentId = detail?.student?.studentId ?: return
        isSavingReview = true
        scope.launch {
            val overrides = latestAttempt?.answers?.mapNotNull { ans ->
                val sc = perAnswerScores[ans.id]?.toDoubleOrNull() ?: return@mapNotNull null
                val chosenDecision = perAnswerDecisions[ans.id]
                val isAccepted = when (chosenDecision) {
                    "TEACHER_ACCEPTED" -> true
                    "TEACHER_REJECTED" -> false
                    else -> null
                }
                val note = perAnswerNotes[ans.id]?.trim()?.ifBlank { null }
                AnswerOverrideInput(
                    answerId = ans.id,
                    awardedScore = sc.coerceIn(0.0, ans.maxScore),
                    decision = chosenDecision,
                    isAccepted = isAccepted,
                    isTeacherLocked = perAnswerLocks[ans.id] ?: true,
                    note = note,
                    reviewNote = note
                )
            }
            val parsedOverall = overallScoreStr.toDoubleOrNull()
            val req = ReviewStudentSubmissionRequest(
                action = action,
                attemptId = latestAttempt?.id,
                submissionId = latestHandwritten?.id,
                awardedScore = parsedOverall,
                maxScore = latestAttempt?.maxScore ?: latestHandwritten?.maxScore ?: homeworkMaxPoints,
                feedback = overallFeedback.trim().ifBlank { null },
                reason = reason?.trim()?.ifBlank { null },
                pagesToRetake = pagesToRetake?.takeIf { it.isNotEmpty() },
                answerOverrides = if (!overrides.isNullOrEmpty() && (action == "OVERRIDE_GRADE" || action == "APPROVE")) overrides else null
            )
            val res = viewModel.homeworkV2Repository.reviewStudentSubmission(homeworkId, studentId, req)
            isSavingReview = false
            res.onSuccess {
                Toast.makeText(context, it.message ?: context.getString(R.string.hw_review_saved_toast), Toast.LENGTH_SHORT).show()
                onReviewed()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: context.getString(R.string.hw_review_save_err), Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("student_submission_inspect_pane")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = CyanAccent)
            }
            Column {
                Text(detail?.student?.fullName ?: stringResource(R.string.hw_review_inspect_fallback_title), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                Text(
                    text = detail?.student?.let { HomeworkV2StatusLabels.studentStatusLabel(it.status) } ?: "",
                    color = CyanAccent,
                    fontSize = tanweerTextSize(12f)
                )
            }
        }

        if (isLoading || detail == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CyanAccent)
            }
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Handwritten Notebook Submissions (Multi-page viewer)
            if (detail.handwrittenSubmissions.isNotEmpty()) {
                Text(stringResource(R.string.hw_review_notebook_section), color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                detail.handwrittenSubmissions.forEach { sub ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.5f)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.hw_review_submission_num, sub.submissionNumber), color = TextPrimary, fontWeight = FontWeight.Bold)
                                GlassPill(
                                    text = HomeworkV2StatusLabels.studentStatusLabel(sub.status),
                                    color = WarmAmber,
                                    bgColor = WarmAmber.copy(alpha = 0.16f)
                                )
                            }
                            if (!sub.studentNote.isNullOrBlank()) {
                                Text(stringResource(R.string.hw_review_student_note, sub.studentNote), color = TextSecondary, fontSize = tanweerTextSize(12f))
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(sub.pages, key = { it.url }) { page ->
                                    AsyncImage(
                                        model = NetworkModule.resolveApiUrl(page.url),
                                        contentDescription = stringResource(R.string.hw_review_page_cd, page.pageOrder),
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(140.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(1.dp, CyanAccent, RoundedCornerShape(10.dp))
                                            .clickable { zoomedImageUrl = page.url }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Interactive Attempt & Smart Grading Audit Cards
            if (latestAttempt != null) {
                Text(stringResource(R.string.hw_review_attempt_section, latestAttempt.attemptNumber), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                latestAttempt.answers.forEach { ans ->
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        backgroundColor = MidnightSurface,
                        borderColor = if (ans.needsReview) WarmAmber else GlassBorderSubtle
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(ans.promptText.ifBlank { ans.questionType }, color = TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                GlassPill(
                                    text = HomeworkV2StatusLabels.autoDecisionLabel(ans.autoDecision),
                                    color = if (ans.needsReview) WarmAmber else CyanAccent,
                                    bgColor = GlassSurface
                                )
                            }
                            if (ans.hasSemanticConflict) {
                                GlassPill(
                                    text = stringResource(R.string.hw_v2_semantic_conflict_badge),
                                    color = RubyRed,
                                    bgColor = RubyRed.copy(alpha = 0.14f)
                                )
                            }
                            if (perAnswerLocks[ans.id] == true || ans.isTeacherLocked) {
                                GlassPill(
                                    text = stringResource(R.string.hw_v2_teacher_locked_badge),
                                    color = EmeraldGreen,
                                    bgColor = EmeraldGreen.copy(alpha = 0.14f)
                                )
                            }
                            Text(stringResource(R.string.hw_review_orig_answer, ans.originalAnswerText ?: "—"), color = TextSecondary, fontSize = tanweerTextSize(12f))
                            if (!ans.normalizedAnswerText.isNullOrBlank()) {
                                Text(stringResource(R.string.hw_review_norm_answer, ans.normalizedAnswerText), color = TextMuted, fontSize = tanweerTextSize(11f))
                            }
                            if (!ans.matchedAlternateText.isNullOrBlank()) {
                                Text(stringResource(R.string.hw_review_matched_alt, ans.matchedAlternateText), color = EmeraldGreen, fontSize = tanweerTextSize(11f))
                            }
                            if (ans.matchedKeywords.isNotEmpty()) {
                                Text(stringResource(R.string.hw_review_matched_kw, ans.matchedKeywords.joinToString(", ")), color = CyanAccent, fontSize = tanweerTextSize(11f))
                            }
                            if (ans.achievedPoints.isNotEmpty()) {
                                Text(stringResource(R.string.hw_review_achieved_pts, ans.achievedPoints.joinToString(", ")), color = EmeraldGreen, fontSize = tanweerTextSize(11f))
                            }
                            if (ans.missingPoints.isNotEmpty()) {
                                Text(stringResource(R.string.hw_review_missing_pts, ans.missingPoints.joinToString(", ")), color = WarmAmber, fontSize = tanweerTextSize(11f))
                            }
                            if (!ans.decisionReason.isNullOrBlank()) {
                                Text(stringResource(R.string.hw_review_engine_reason, ans.decisionReason), color = CyanAccent, fontSize = tanweerTextSize(11f))
                            }
                            if (ans.similarityScore != null) {
                                Text(stringResource(R.string.hw_review_similarity, (ans.similarityScore * 100).toInt()), color = TextSecondary, fontSize = tanweerTextSize(11f))
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                GlassOutlinedButton(
                                    text = stringResource(R.string.hw_review_accept_btn),
                                    size = GlassButtonSize.COMPACT,
                                    borderColor = EmeraldGreen,
                                    textColor = EmeraldGreen,
                                    onClick = {
                                        perAnswerDecisions[ans.id] = "TEACHER_ACCEPTED"
                                        perAnswerScores[ans.id] = ans.maxScore.toString()
                                        perAnswerLocks[ans.id] = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                GlassOutlinedButton(
                                    text = stringResource(R.string.hw_review_reject_btn),
                                    size = GlassButtonSize.COMPACT,
                                    borderColor = RubyRed,
                                    textColor = RubyRed,
                                    onClick = {
                                        perAnswerDecisions[ans.id] = "TEACHER_REJECTED"
                                        perAnswerScores[ans.id] = "0.0"
                                        perAnswerLocks[ans.id] = true
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                GlassOutlinedButton(
                                    text = if (perAnswerLocks[ans.id] == true) stringResource(R.string.hw_review_locked_btn) else stringResource(R.string.hw_review_lock_btn),
                                    size = GlassButtonSize.COMPACT,
                                    onClick = {
                                        perAnswerLocks[ans.id] = !(perAnswerLocks[ans.id] ?: false)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = perAnswerScores[ans.id].orEmpty(),
                                    onValueChange = {
                                        perAnswerScores[ans.id] = it
                                        perAnswerDecisions[ans.id] = "TEACHER_OVERRIDE"
                                    },
                                    label = { Text(stringResource(R.string.hw_review_q_score_label, ans.maxScore.toString())) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = Modifier.width(120.dp)
                                )
                                OutlinedTextField(
                                    value = perAnswerNotes[ans.id].orEmpty(),
                                    onValueChange = { perAnswerNotes[ans.id] = it },
                                    label = { Text(stringResource(R.string.hw_review_q_note_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // Teacher Overall Review Panel
            GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = EmeraldGreen.copy(alpha = 0.6f)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.hw_review_final_decision_title), color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                    OutlinedTextField(
                        value = overallScoreStr,
                        onValueChange = { overallScoreStr = it },
                        label = { Text(stringResource(R.string.hw_review_final_score_label, (latestAttempt?.maxScore ?: latestHandwritten?.maxScore ?: homeworkMaxPoints).toString())) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("review_overall_score_input")
                    )
                    OutlinedTextField(
                        value = overallFeedback,
                        onValueChange = { overallFeedback = it },
                        label = { Text(stringResource(R.string.hw_review_feedback_label)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GlassButton(
                            text = stringResource(R.string.hw_review_approve_btn),
                            color = EmeraldGreen,
                            textColor = TextOnAccent,
                            enabled = !isSavingReview,
                            onClick = { submitReview("APPROVE") },
                            modifier = Modifier.weight(1f).testTag("review_approve_btn")
                        )
                        GlassButton(
                            text = stringResource(R.string.hw_review_override_btn),
                            color = CyanAccent,
                            textColor = TextOnAccent,
                            enabled = !isSavingReview,
                            onClick = { submitReview("OVERRIDE_GRADE") },
                            modifier = Modifier.weight(1f).testTag("review_override_btn")
                        )
                    }

                    GlassOutlinedButton(
                        text = stringResource(R.string.hw_review_return_btn),
                        borderColor = WarmAmber,
                        textColor = WarmAmber,
                        enabled = !isSavingReview,
                        onClick = { showReturnDialog = true },
                        modifier = Modifier.fillMaxWidth().testTag("review_return_btn")
                    )
                }
            }

            // Audit Log
            if (detail.reviews.isNotEmpty()) {
                Text(stringResource(R.string.hw_review_audit_header), color = TextSecondary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                detail.reviews.forEach { rev ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(stringResource(R.string.hw_review_audit_action, rev.action, rev.reviewerRole), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                            if (rev.previousScore != null || rev.newScore != null) {
                                Text(
                                    stringResource(
                                        R.string.hw_review_audit_score_change,
                                        rev.previousScore?.toString() ?: "—",
                                        rev.newScore?.toString() ?: "—"
                                    ),
                                    color = TextPrimary,
                                    fontSize = tanweerTextSize(12f)
                                )
                            }
                            if (!rev.feedback.isNullOrBlank()) Text(stringResource(R.string.hw_review_audit_note, rev.feedback), color = TextSecondary, fontSize = tanweerTextSize(11f))
                            if (!rev.reason.isNullOrBlank()) Text(stringResource(R.string.hw_review_audit_reason, rev.reason), color = WarmAmber, fontSize = tanweerTextSize(11f))
                        }
                    }
                }
            }
        }
    }

    if (showReturnDialog) {
        AlertDialog(
            onDismissRequest = { showReturnDialog = false },
            containerColor = MidnightSurface,
            title = { Text(stringResource(R.string.hw_review_return_dialog_title), color = WarmAmber, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = returnReason,
                        onValueChange = { returnReason = it },
                        label = { Text(stringResource(R.string.hw_review_return_reason_label)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val pages = latestHandwritten?.pages.orEmpty()
                    if (pages.isNotEmpty()) {
                        Text(stringResource(R.string.hw_v2_pages_to_retake_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(pages, key = { it.pageOrder }) { pg ->
                                val isSel = pg.pageOrder in selectedPagesToRetake
                                FilterChip(
                                    selected = isSel,
                                    onClick = {
                                        if (isSel) selectedPagesToRetake.remove(pg.pageOrder)
                                        else selectedPagesToRetake.add(pg.pageOrder)
                                    },
                                    label = { Text(stringResource(R.string.hw_notebook_page_item, pg.pageOrder)) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = returnReason.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = WarmAmber),
                    onClick = {
                        showReturnDialog = false
                        submitReview(
                            action = "RETURN_FOR_REVISION",
                            reason = returnReason,
                            pagesToRetake = selectedPagesToRetake.sorted()
                        )
                    }
                ) {
                    Text(stringResource(R.string.hw_review_send_return_btn), color = TextOnAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReturnDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            }
        )
    }

    if (zoomedImageUrl != null) {
        var scale by remember(zoomedImageUrl) { mutableFloatStateOf(1f) }
        var offset by remember(zoomedImageUrl) { mutableStateOf(Offset.Zero) }
        Dialog(onDismissRequest = { zoomedImageUrl = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MidnightSurface)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { scale = (scale + 0.5f).coerceAtMost(4f) }) {
                            Text(stringResource(R.string.hw_review_zoom_in), color = CyanAccent)
                        }
                        TextButton(onClick = {
                            scale = (scale - 0.5f).coerceAtLeast(1f)
                            if (scale == 1f) offset = Offset.Zero
                        }) {
                            Text(stringResource(R.string.hw_review_zoom_out), color = CyanAccent)
                        }
                        TextButton(onClick = { scale = 1f; offset = Offset.Zero }) {
                            Text(stringResource(R.string.hw_review_zoom_reset), color = TextSecondary)
                        }
                    }
                    IconButton(onClick = { zoomedImageUrl = null }, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_close), tint = TextPrimary)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MidnightBackground)
                        .pointerInput(zoomedImageUrl) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = nextScale
                                offset = if (nextScale > 1f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = NetworkModule.resolveApiUrl(zoomedImageUrl!!),
                        contentDescription = stringResource(R.string.hw_review_zoom_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 500.dp)
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                }
            }
        }
    }
}
