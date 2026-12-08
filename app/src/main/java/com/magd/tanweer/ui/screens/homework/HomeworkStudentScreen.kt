package com.magd.tanweer.ui.screens.homework

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun HomeworkStudentScreen(
    viewModel: TanweerViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val selectedGroupId by viewModel.selectedGroupId.collectAsStateWithLifecycle()
    val pendingDeepLinkHwId by viewModel.pendingHomeworkDeepLinkId.collectAsStateWithLifecycle()
    val activeGroupId = selectedGroupId.ifEmpty { currentUser?.defaultGroupId.orEmpty() }

    val cachedCards by viewModel.homeworkV2Repository
        .observeCachedStudentHomeworks(activeGroupId)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var remoteResponse by remember { mutableStateOf<StudentHomeworksV2Response?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var selectedSubjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedStatusFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortByDueAsc by rememberSaveable { mutableStateOf(true) }

    var activeDetailHomeworkId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeQuizHomework by remember { mutableStateOf<StudentHomeworkCardV2?>(null) }
    var activeNotebookHomework by remember { mutableStateOf<StudentHomeworkCardV2?>(null) }
    var notebookReturnReason by remember { mutableStateOf<String?>(null) }

    fun reloadStudentHomeworks() {
        scope.launch {
            isLoading = true
            errorMessage = null
            val res = viewModel.homeworkV2Repository.syncStudentHomeworks(
                groupId = activeGroupId.ifBlank { null }
            )
            isLoading = false
            res.onSuccess { remoteResponse = it }
                .onFailure { errorMessage = it.message ?: "تعذر مزامنة الواجبات" }
        }
    }

    LaunchedEffect(activeGroupId) {
        reloadStudentHomeworks()
    }

    LaunchedEffect(pendingDeepLinkHwId) {
        val hwId = pendingDeepLinkHwId
        if (!hwId.isNullOrBlank()) {
            activeDetailHomeworkId = hwId
            viewModel.consumeHomeworkDeepLink()
        }
    }

    if (activeQuizHomework != null) {
        HomeworkQuizScreen(
            viewModel = viewModel,
            homework = activeQuizHomework!!,
            onClose = { submitted ->
                activeQuizHomework = null
                if (submitted) reloadStudentHomeworks()
            }
        )
        return
    }

    if (activeNotebookHomework != null) {
        HomeworkSubmissionScreen(
            viewModel = viewModel,
            homework = activeNotebookHomework!!,
            returnedReason = notebookReturnReason,
            onClose = { submitted ->
                activeNotebookHomework = null
                notebookReturnReason = null
                if (submitted) reloadStudentHomeworks()
            }
        )
        return
    }

    val allCards = remoteResponse?.homeworks ?: cachedCards
    val subjectFilters = remember(remoteResponse, allCards) {
        remoteResponse?.subjectFilters ?: allCards
            .groupBy { it.subjectId }
            .map { (subId, list) ->
                StudentSubjectFilterChip(
                    subjectId = subId,
                    subjectName = list.first().subjectName.ifBlank { subId },
                    subjectIcon = list.first().subjectIcon,
                    colorHex = list.first().colorHex,
                    publishedCount = list.size
                )
            }
    }

    val filteredCards = remember(allCards, selectedSubjectId, selectedStatusFilter, searchQuery, sortByDueAsc) {
        allCards.filter { card ->
            val matchSub = selectedSubjectId == null || card.subjectId.equals(selectedSubjectId, ignoreCase = true)
            val matchStatus = when (selectedStatusFilter) {
                null -> true
                "NEW" -> card.isNew || card.studentStatus == "NOT_STARTED"
                "PENDING" -> card.studentStatus in listOf("NOT_STARTED", "OPENED", "IN_PROGRESS", "RETURNED")
                "REVIEW" -> card.studentStatus in listOf("SUBMITTED", "NEEDS_REVIEW")
                "GRADED" -> card.studentStatus == "GRADED"
                "MISSED" -> card.studentStatus == "MISSED"
                else -> card.studentStatus.equals(selectedStatusFilter, ignoreCase = true)
            }
            val q = searchQuery.trim()
            val matchQ = q.isEmpty() ||
                card.title.contains(q, ignoreCase = true) ||
                card.subjectName.contains(q, ignoreCase = true)
            matchSub && matchStatus && matchQ
        }.let { list ->
            if (sortByDueAsc) list.sortedBy { it.dueDate }
            else list.sortedByDescending { it.publishedAt ?: 0L }
        }
    }

    val counters = remoteResponse?.counters ?: StudentHomeworkSummaryCounters(
        total = allCards.size,
        newCount = allCards.count { it.isNew },
        notStartedCount = allCards.count { it.studentStatus == "NOT_STARTED" },
        inProgressCount = allCards.count { it.studentStatus == "IN_PROGRESS" },
        submittedOrReviewCount = allCards.count { it.studentStatus in listOf("SUBMITTED", "NEEDS_REVIEW") },
        gradedCount = allCards.count { it.studentStatus == "GRADED" },
        returnedCount = allCards.count { it.studentStatus == "RETURNED" },
        missedCount = allCards.count { it.studentStatus == "MISSED" }
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(horizontal = 16.dp)
            .testTag("student_homework_screen"),
        contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Student Header (Strictly NO Create/Edit/Teacher controls)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "📚 واجباتي ومهامي",
                        style = AppTypography.SectionHeader.copy(color = CyanAccent)
                    )
                    Text(
                        text = "المتاح في شعبتك: ${counters.total} • قيد الانتظار: ${counters.notStartedCount + counters.inProgressCount + counters.returnedCount}",
                        fontSize = tanweerTextSize(12f),
                        color = TextSecondary
                    )
                }
                IconButton(
                    onClick = { reloadStudentHomeworks() },
                    enabled = !isLoading,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = "تحديث الواجبات" }
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CyanAccent)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = CyanAccent)
                    }
                }
            }
        }

        // Summary KPI Row
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    StudentKpiChip(
                        label = "الكل",
                        count = counters.total,
                        color = CyanAccent,
                        selected = selectedStatusFilter == null,
                        onClick = { selectedStatusFilter = null }
                    )
                }
                item {
                    StudentKpiChip(
                        label = "مطلوب حله",
                        count = counters.notStartedCount + counters.inProgressCount + counters.returnedCount,
                        color = WarmAmber,
                        selected = selectedStatusFilter == "PENDING",
                        onClick = { selectedStatusFilter = if (selectedStatusFilter == "PENDING") null else "PENDING" }
                    )
                }
                item {
                    StudentKpiChip(
                        label = "بانتظار المراجعة",
                        count = counters.submittedOrReviewCount,
                        color = ElectricBlue,
                        selected = selectedStatusFilter == "REVIEW",
                        onClick = { selectedStatusFilter = if (selectedStatusFilter == "REVIEW") null else "REVIEW" }
                    )
                }
                item {
                    StudentKpiChip(
                        label = "مقيّم",
                        count = counters.gradedCount,
                        color = EmeraldGreen,
                        selected = selectedStatusFilter == "GRADED",
                        onClick = { selectedStatusFilter = if (selectedStatusFilter == "GRADED") null else "GRADED" }
                    )
                }
                item {
                    StudentKpiChip(
                        label = "فائت",
                        count = counters.missedCount,
                        color = RubyRed,
                        selected = selectedStatusFilter == "MISSED",
                        onClick = { selectedStatusFilter = if (selectedStatusFilter == "MISSED") null else "MISSED" }
                    )
                }
            }
        }

        // Dynamic Subject Filter Chips (ONLY subjects that actually have published homeworks)
        if (subjectFilters.isNotEmpty()) {
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("student_subject_filter_row")
                ) {
                    item {
                        FilterChip(
                            selected = selectedSubjectId == null,
                            onClick = { selectedSubjectId = null },
                            label = { Text("كل المواد (${counters.total})") }
                        )
                    }
                    items(subjectFilters, key = { it.subjectId }) { sub ->
                        FilterChip(
                            selected = selectedSubjectId.equals(sub.subjectId, ignoreCase = true),
                            onClick = {
                                selectedSubjectId =
                                    if (selectedSubjectId.equals(sub.subjectId, ignoreCase = true)) null
                                    else sub.subjectId
                            },
                            label = { Text("${sub.subjectIcon ?: "📘"} ${sub.subjectName} (${sub.publishedCount})") }
                        )
                    }
                }
            }
        }

        // Search & Sort Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("ابحث عن واجب أو مادة...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("student_homework_search")
                )
                FilterChip(
                    selected = !sortByDueAsc,
                    onClick = { sortByDueAsc = !sortByDueAsc },
                    label = { Text(if (sortByDueAsc) "الأقرب" else "الأحدث") },
                    leadingIcon = { Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            item {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    backgroundColor = MidnightSurface,
                    borderColor = WarmAmber.copy(alpha = 0.5f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(errorMessage!!, color = WarmAmber, fontSize = tanweerTextSize(12f), modifier = Modifier.weight(1f))
                        TextButton(onClick = { reloadStudentHomeworks() }) {
                            Text("إعادة المحاولة", color = CyanAccent)
                        }
                    }
                }
            }
        }

        if (!isLoading && filteredCards.isEmpty()) {
            item {
                EmptyStateGlass(
                    title = "لا توجد واجبات مطابقة",
                    subtitle = if (allCards.isEmpty()) "لم ينشر المعلمون واجبات في هذه الشعبة بعد." else "جرّب تغيير الفلتر أو عبارة البحث.",
                    icon = "📭"
                )
            }
        } else {
            items(filteredCards, key = { it.id }) { card ->
                StudentHomeworkCardItem(
                    card = card,
                    onClick = { activeDetailHomeworkId = card.id }
                )
            }
        }
    }

    if (activeDetailHomeworkId != null) {
        StudentHomeworkDetailDialog(
            viewModel = viewModel,
            homeworkId = activeDetailHomeworkId!!,
            onDismiss = { activeDetailHomeworkId = null },
            onStartInteractiveQuiz = { card ->
                activeDetailHomeworkId = null
                activeQuizHomework = card
            },
            onOpenNotebookSubmission = { card, returnedReason ->
                activeDetailHomeworkId = null
                notebookReturnReason = returnedReason
                activeNotebookHomework = card
            }
        )
    }
}

@Composable
private fun StudentKpiChip(
    label: String,
    count: Int,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) color.copy(alpha = 0.24f) else GlassSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) color else GlassBorderSubtle),
        modifier = Modifier.minimumInteractiveComponentSize()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(label, fontSize = tanweerTextSize(12f), color = if (selected) color else TextPrimary, fontWeight = FontWeight.Bold)
            Text(count.toString(), fontSize = tanweerTextSize(12f), color = color, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
internal fun StudentHomeworkCardItem(
    card: StudentHomeworkCardV2,
    onClick: () -> Unit
) {
    val kind = HomeworkV2Kind.fromApi(card.kind)
    val statusColor = when (card.studentStatus.uppercase()) {
        "GRADED" -> EmeraldGreen
        "RETURNED" -> WarmAmber
        "SUBMITTED", "NEEDS_REVIEW" -> ElectricBlue
        "MISSED" -> RubyRed
        "IN_PROGRESS" -> CyanAccent
        else -> TextSecondary
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("student_hw_card_${card.id}")
            .clickable(onClick = onClick),
        backgroundColor = MidnightSurface,
        borderColor = if (card.studentStatus == "RETURNED") WarmAmber.copy(alpha = 0.7f) else GlassBorderSubtle
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassPill(
                        text = "${card.subjectIcon ?: "📘"} ${card.subjectName.ifBlank { card.subjectId }}",
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.14f)
                    )
                    GlassPill(
                        text = "${kind.icon} ${kind.labelAr}",
                        color = TextSecondary,
                        bgColor = GlassSurface
                    )
                    if (card.isNew) {
                        GlassPill(text = "جديد ✨", color = WarmAmber, bgColor = WarmAmber.copy(alpha = 0.18f))
                    }
                }
                GlassPill(
                    text = HomeworkV2StatusLabels.studentStatusLabel(card.studentStatus),
                    color = statusColor,
                    bgColor = statusColor.copy(alpha = 0.16f)
                )
            }

            Text(
                text = card.title,
                fontSize = tanweerTextSize(15f),
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (!card.details.isNullOrBlank()) {
                Text(
                    text = card.details,
                    fontSize = tanweerTextSize(12f),
                    color = TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "📅 التسليم: ${card.dueDate}" + if (card.isLate) " (متأخر)" else "",
                    fontSize = tanweerTextSize(11f),
                    color = if (card.isLate) RubyRed else TextMuted
                )

                when {
                    card.gradeVisible && card.approvedScore != null -> {
                        Text(
                            text = "الدرجة: ${card.approvedScore} / ${card.totalPoints} (${card.approvedPercentage?.toInt() ?: 0}%)",
                            fontSize = tanweerTextSize(12f),
                            fontWeight = FontWeight.Bold,
                            color = EmeraldGreen
                        )
                    }
                    card.studentStatus in listOf("SUBMITTED", "NEEDS_REVIEW") -> {
                        Text(
                            text = "بانتظار مراجعة المعلم",
                            fontSize = tanweerTextSize(11f),
                            color = WarmAmber
                        )
                    }
                    card.questionCount > 0 -> {
                        Text(
                            text = "${card.questionCount} سؤال • ${card.totalPoints} درجة",
                            fontSize = tanweerTextSize(11f),
                            color = CyanAccent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudentHomeworkDetailDialog(
    viewModel: TanweerViewModel,
    homeworkId: String,
    onDismiss: () -> Unit,
    onStartInteractiveQuiz: (StudentHomeworkCardV2) -> Unit,
    onOpenNotebookSubmission: (StudentHomeworkCardV2, returnedReason: String?) -> Unit
) {
    val context = LocalContext.current
    var detail by remember { mutableStateOf<StudentHomeworkDetailV2Response?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(homeworkId) {
        isLoading = true
        val res = viewModel.homeworkV2Repository.getStudentHomeworkDetail(homeworkId)
        isLoading = false
        res.onSuccess { detail = it }
            .onFailure { errorMsg = it.message }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightSurface,
        title = {
            Text(
                text = detail?.homework?.title ?: "تفاصيل الواجب",
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = tanweerTextSize(16f)
            )
        },
        text = {
            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CyanAccent)
                    }
                }
                errorMsg != null -> {
                    Text(errorMsg!!, color = RubyRed, fontSize = tanweerTextSize(13f))
                }
                detail?.homework != null -> {
                    val hw = detail!!.homework!!
                    val latestHandwritten = detail!!.handwrittenSubmissions.lastOrNull()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassPill(
                                text = HomeworkV2StatusLabels.studentStatusLabel(hw.studentStatus),
                                color = CyanAccent,
                                bgColor = CyanAccent.copy(alpha = 0.16f)
                            )
                            GlassPill(
                                text = HomeworkV2Kind.fromApi(hw.kind).labelAr,
                                color = TextSecondary,
                                bgColor = GlassSurface
                            )
                        }

                        if (!hw.details.isNullOrBlank()) {
                            Text(hw.details, color = TextSecondary, fontSize = tanweerTextSize(13f))
                        }

                        Text(
                            text = "📅 موعد التسليم: ${hw.dueDate} • المحاولات المستخدمة: ${hw.attemptsUsed}/${hw.maxAttempts}",
                            color = TextMuted,
                            fontSize = tanweerTextSize(11f)
                        )

                        if (latestHandwritten?.returnedReason?.isNotBlank() == true) {
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = WarmAmber.copy(alpha = 0.12f),
                                borderColor = WarmAmber
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("ملاحظة المعلم لإعادة التعديل:", color = WarmAmber, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                                    Text(latestHandwritten.returnedReason, color = TextPrimary, fontSize = tanweerTextSize(12f))
                                }
                            }
                        }

                        if (hw.gradeVisible && hw.approvedScore != null) {
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = EmeraldGreen.copy(alpha = 0.14f),
                                borderColor = EmeraldGreen
                            ) {
                                Text(
                                    text = "الدرجة المعتمدة: ${hw.approvedScore} / ${hw.totalPoints} (${hw.approvedPercentage?.toInt() ?: 0}%)",
                                    color = EmeraldGreen,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = tanweerTextSize(13f)
                                )
                            }
                        } else if (hw.studentStatus in listOf("SUBMITTED", "NEEDS_REVIEW")) {
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = GlassSurface,
                                borderColor = WarmAmber.copy(alpha = 0.45f)
                            ) {
                                Text(
                                    text = "تم استلام إجابتك وهي بانتظار مراجعة واعتماد المعلم.",
                                    color = WarmAmber,
                                    fontSize = tanweerTextSize(12f)
                                )
                            }
                        }

                        // Teacher reference media
                        if (detail!!.mediaUrls.isNotEmpty()) {
                            Text("المرفقات والصور المرجعية:", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(detail!!.mediaUrls) { url ->
                                    AsyncImage(
                                        model = NetworkModule.resolveApiUrl(url),
                                        contentDescription = "صورة مرفقة بالواجب",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(110.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                                    )
                                }
                            }
                        }

                        // Closed review answers if teacher enabled them after closing
                        if (detail!!.showCorrectAnswersAfterClose && detail!!.closedReviewAnswers.isNotEmpty()) {
                            Text("الإجابات النموذجية بعد الإغلاق:", color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                            detail!!.closedReviewAnswers.forEach { ans ->
                                GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(ans.promptText, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(12f))
                                        if (!ans.modelAnswerSummary.isNullOrBlank()) {
                                            Text("الإجابة: ${ans.modelAnswerSummary}", color = EmeraldGreen, fontSize = tanweerTextSize(12f))
                                        }
                                        if (!ans.explanationText.isNullOrBlank()) {
                                            Text(ans.explanationText, color = TextSecondary, fontSize = tanweerTextSize(11f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val d = detail
            val hw = d?.homework
            if (d != null && hw != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d.canStartAttempt) {
                        Button(
                            onClick = { onStartInteractiveQuiz(hw) },
                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent),
                            modifier = Modifier.testTag("student_start_quiz_btn")
                        ) {
                            Text(
                                text = if (d.activeAttemptId != null) "متابعة الحل ⚡" else "بدء الحل ⚡",
                                color = TextOnAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (d.canSubmitNotebook) {
                        Button(
                            onClick = {
                                onOpenNotebookSubmission(hw, d.handwrittenSubmissions.lastOrNull()?.returnedReason)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = WarmAmber),
                            modifier = Modifier.testTag("student_submit_notebook_btn")
                        ) {
                            Text(
                                text = if (hw.studentStatus == "RETURNED") "إعادة رفع الدفتر 📷" else "رفع صور الدفتر 📷",
                                color = TextOnAccent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (detail?.homework?.kind == "LEGACY") {
                    Toast.makeText(context, "واجب سابق محفوظ للأرشفة", Toast.LENGTH_SHORT).show()
                }
                onDismiss()
            }) {
                Text("إغلاق", color = TextSecondary)
            }
        }
    )
}
