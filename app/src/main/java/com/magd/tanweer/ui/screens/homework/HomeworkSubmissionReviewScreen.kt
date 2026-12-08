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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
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
                rosterError = it.message ?: "تعذر تحميل قائمة التسليمات"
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
                    Toast.makeText(context, it.message ?: "تعذر تحميل تسليم الطالب", Toast.LENGTH_SHORT).show()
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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = CyanAccent)
                }
                Column {
                    Text("التسليمات والمراجعة 📋", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                    Text(homeworkTitle, color = TextSecondary, fontSize = tanweerTextSize(12f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { loadRoster(currentPage) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Default.Refresh, contentDescription = "تحديث التسليمات", tint = CyanAccent)
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("ابحث باسم الطالب...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                GlassButton(
                    text = "بحث",
                    size = GlassButtonSize.COMPACT,
                    onClick = { loadRoster(1) }
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val statuses = listOf(
                    null to "الكل",
                    "NEEDS_REVIEW" to "بانتظار المراجعة",
                    "SUBMITTED" to "مسلّم",
                    "GRADED" to "مقيّم",
                    "RETURNED" to "مُعاد",
                    "NOT_STARTED" to "لم يبدأ",
                    "MISSED" to "فائت"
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
                    title = "تعذر تحميل القائمة",
                    subtitle = rosterError!!,
                    icon = "⚠️",
                    actionButtonText = "إعادة المحاولة",
                    onActionClick = { loadRoster(currentPage) }
                )
            }
        } else {
            val rows = rosterResponse?.submissions.orEmpty()
            if (rows.isEmpty()) {
                Box(modifier = Modifier.weight(1f).padding(16.dp), contentAlignment = Alignment.Center) {
                    EmptyStateGlass(
                        title = "لا توجد تسليمات مطابقة",
                        subtitle = "جرّب إزالة الفلاتر أو تحديث القائمة.",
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
                                            GlassPill(text = "متأخر", color = RubyRed, bgColor = RubyRed.copy(alpha = 0.14f))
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
                                        Text("غير مقيّم", color = WarmAmber, fontSize = tanweerTextSize(12f), fontWeight = FontWeight.Bold)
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
                    text = "السابق",
                    enabled = resp.page > 1,
                    onClick = { loadRoster(resp.page - 1) }
                )
                Text("صفحة ${resp.page} من ${resp.totalPages} (${resp.totalCount})", color = TextSecondary, fontSize = tanweerTextSize(12f))
                GlassOutlinedButton(
                    text = "التالي",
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
    var isSavingReview by remember { mutableStateOf(false) }
    var showReturnDialog by remember { mutableStateOf(false) }

    val latestAttempt = detail?.attempts?.firstOrNull()
    val latestHandwritten = detail?.handwrittenSubmissions?.firstOrNull()

    fun submitReview(action: String, reason: String? = null) {
        val studentId = detail?.student?.studentId ?: return
        isSavingReview = true
        scope.launch {
            val overrides = latestAttempt?.answers?.mapNotNull { ans ->
                val sc = perAnswerScores[ans.id]?.toDoubleOrNull() ?: return@mapNotNull null
                AnswerOverrideInput(
                    answerId = ans.id,
                    awardedScore = sc.coerceIn(0.0, ans.maxScore),
                    reviewNote = perAnswerNotes[ans.id]?.trim()?.ifBlank { null }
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
                answerOverrides = if (!overrides.isNullOrEmpty() && action == "OVERRIDE_GRADE") overrides else null
            )
            val res = viewModel.homeworkV2Repository.reviewStudentSubmission(homeworkId, studentId, req)
            isSavingReview = false
            res.onSuccess {
                Toast.makeText(context, it.message ?: "تم حفظ قرار المراجعة ✅", Toast.LENGTH_SHORT).show()
                onReviewed()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "تعذر حفظ المراجعة", Toast.LENGTH_LONG).show()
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
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = CyanAccent)
            }
            Column {
                Text(detail?.student?.fullName ?: "مراجعة تسليم الطالب", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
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
                Text("صور الحل اليدوي / الدفتر:", color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                detail.handwrittenSubmissions.forEach { sub ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = WarmAmber.copy(alpha = 0.5f)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("تسليم رقم #${sub.submissionNumber}", color = TextPrimary, fontWeight = FontWeight.Bold)
                                GlassPill(
                                    text = HomeworkV2StatusLabels.studentStatusLabel(sub.status),
                                    color = WarmAmber,
                                    bgColor = WarmAmber.copy(alpha = 0.16f)
                                )
                            }
                            if (!sub.studentNote.isNullOrBlank()) {
                                Text("ملاحظة الطالب: ${sub.studentNote}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(sub.pages, key = { it.url }) { page ->
                                    AsyncImage(
                                        model = NetworkModule.resolveApiUrl(page.url),
                                        contentDescription = "صفحة الدفتر ${page.pageOrder}",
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
                Text("إجابات المحاولة #${latestAttempt.attemptNumber} والتحليل الذكي:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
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
                            Text("إجابة الطالب الأصلية: ${ans.originalAnswerText ?: "—"}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            if (!ans.normalizedAnswerText.isNullOrBlank()) {
                                Text("بعد التطبيع: ${ans.normalizedAnswerText}", color = TextMuted, fontSize = tanweerTextSize(11f))
                            }
                            if (!ans.decisionReason.isNullOrBlank()) {
                                Text("تعليل المحرك: ${ans.decisionReason}", color = CyanAccent, fontSize = tanweerTextSize(11f))
                            }
                            if (ans.similarityScore != null) {
                                Text("نسبة التشابه: ${(ans.similarityScore * 100).toInt()}%", color = TextSecondary, fontSize = tanweerTextSize(11f))
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = perAnswerScores[ans.id].orEmpty(),
                                    onValueChange = { perAnswerScores[ans.id] = it },
                                    label = { Text("الدرجة / ${ans.maxScore}") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = Modifier.width(120.dp)
                                )
                                OutlinedTextField(
                                    value = perAnswerNotes[ans.id].orEmpty(),
                                    onValueChange = { perAnswerNotes[ans.id] = it },
                                    label = { Text("ملاحظة على السؤال") },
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
                    Text("قرار المعلم النهائي", color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(14f))
                    OutlinedTextField(
                        value = overallScoreStr,
                        onValueChange = { overallScoreStr = it },
                        label = { Text("الدرجة النهائية (من ${latestAttempt?.maxScore ?: latestHandwritten?.maxScore ?: homeworkMaxPoints})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("review_overall_score_input")
                    )
                    OutlinedTextField(
                        value = overallFeedback,
                        onValueChange = { overallFeedback = it },
                        label = { Text("تغذية راجعة للطالب") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        GlassButton(
                            text = "اعتماد ✅",
                            color = EmeraldGreen,
                            textColor = TextOnAccent,
                            enabled = !isSavingReview,
                            onClick = { submitReview("APPROVE") },
                            modifier = Modifier.weight(1f).testTag("review_approve_btn")
                        )
                        GlassButton(
                            text = "تعديل الدرجة ✏️",
                            color = CyanAccent,
                            textColor = TextOnAccent,
                            enabled = !isSavingReview,
                            onClick = { submitReview("OVERRIDE_GRADE") },
                            modifier = Modifier.weight(1f).testTag("review_override_btn")
                        )
                    }

                    GlassOutlinedButton(
                        text = "إرجاع للطالب للتعديل وإعادة التسليم ↩️",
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
                Text("سجل المراجعات السابق:", color = TextSecondary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(13f))
                detail.reviews.forEach { rev ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("الإجراء: ${rev.action} (${rev.reviewerRole})", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                            if (rev.previousScore != null || rev.newScore != null) {
                                Text("الدرجة: ${rev.previousScore ?: "—"} ← ${rev.newScore ?: "—"}", color = TextPrimary, fontSize = tanweerTextSize(12f))
                            }
                            if (!rev.feedback.isNullOrBlank()) Text("ملاحظة: ${rev.feedback}", color = TextSecondary, fontSize = tanweerTextSize(11f))
                            if (!rev.reason.isNullOrBlank()) Text("السبب: ${rev.reason}", color = WarmAmber, fontSize = tanweerTextSize(11f))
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
            title = { Text("سبب إرجاع الواجب للطالب", color = WarmAmber, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = returnReason,
                    onValueChange = { returnReason = it },
                    label = { Text("اكتب سبب الإرجاع المطلوب تصحيحه *") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = returnReason.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = WarmAmber),
                    onClick = {
                        showReturnDialog = false
                        submitReview("RETURN", reason = returnReason)
                    }
                ) {
                    Text("إرسال قرار الإرجاع", color = TextOnAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReturnDialog = false }) {
                    Text("إلغاء", color = TextSecondary)
                }
            }
        )
    }

    if (zoomedImageUrl != null) {
        Dialog(onDismissRequest = { zoomedImageUrl = null }) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MidnightSurface)
                    .padding(10.dp)
            ) {
                AsyncImage(
                    model = NetworkModule.resolveApiUrl(zoomedImageUrl!!),
                    contentDescription = "عرض صورة الدفتر مكبرة",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                )
            }
        }
    }
}
