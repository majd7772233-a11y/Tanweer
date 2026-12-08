package com.magd.tanweer.ui.screens.homework

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.data.model.*
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.ui.TanweerViewModel
import com.magd.tanweer.ui.components.*
import com.magd.tanweer.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun HomeworkQuizScreen(
    viewModel: TanweerViewModel,
    homework: StudentHomeworkCardV2,
    onClose: (submitted: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val studentId = currentUser?.id.orEmpty()

    var attemptResponse by remember { mutableStateOf<AttemptStartV2Response?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    val answersState = remember { mutableStateMapOf<String, SavedQuestionDraftV2>() }
    var draftStatusText by remember { mutableStateOf("يتم الحفظ تلقائياً...") }
    var showingReviewStep by remember { mutableStateOf(false) }
    var showConfirmDialog by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var submissionResult by remember { mutableStateOf<SubmitAttemptV2Response?>(null) }
    var remainingSeconds by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(homework.id, studentId) {
        isLoading = true
        val res = viewModel.homeworkV2Repository.startOrResumeAttempt(homework.id, studentId)
        isLoading = false
        res.onSuccess { started ->
            attemptResponse = started
            answersState.clear()
            started.savedDraftAnswers.forEach { (qId, draft) ->
                answersState[qId] = draft
            }
            draftStatusText = if (started.resumed) "تم استئناف محاولتك بنفس ترتيب الأسئلة" else "محفوظ محلياً"
        }.onFailure {
            loadError = it.message ?: "تعذر بدء المحاولة"
        }
    }

    // Countdown timer if timed homework
    val expiresAt = attemptResponse?.attempt?.expiresAt
    LaunchedEffect(expiresAt, submissionResult) {
        if (expiresAt != null && submissionResult == null) {
            while (true) {
                val secs = ((expiresAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                remainingSeconds = secs
                if (secs <= 0L) break
                delay(1000L)
            }
        }
    }

    fun persistDraft(syncRemote: Boolean) {
        val attemptId = attemptResponse?.attempt?.id ?: return
        scope.launch {
            val synced = viewModel.homeworkV2Repository.saveAttemptDraft(
                homeworkId = homework.id,
                attemptId = attemptId,
                studentId = studentId,
                answers = answersState.values.toList(),
                syncRemote = syncRemote
            ).getOrDefault(false)
            draftStatusText = if (synced) "تم حفظ المسودة على الخادم (لم تُرسل بعد)" else "محفوظ محلياً على جهازك (لم يُرسل بعد)"
        }
    }

    BackHandler {
        if (submissionResult != null) {
            onClose(true)
        } else if (showingReviewStep) {
            showingReviewStep = false
        } else {
            persistDraft(syncRemote = true)
            onClose(false)
        }
    }

    if (submissionResult != null) {
        HomeworkAttemptReceiptView(
            homeworkTitle = homework.title,
            result = submissionResult!!,
            onDone = { onClose(true) }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .testTag("homework_quiz_screen")
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(
                    onClick = {
                        if (showingReviewStep) showingReviewStep = false
                        else {
                            persistDraft(syncRemote = true)
                            onClose(false)
                        }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = CyanAccent)
                }
                Column {
                    Text(homework.title, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(15f))
                    Text(draftStatusText, color = TextMuted, fontSize = tanweerTextSize(11f))
                }
            }
            if (remainingSeconds != null) {
                val mins = remainingSeconds!! / 60
                val secs = remainingSeconds!! % 60
                GlassPill(
                    text = "⏱️ ${mins}:${secs.toString().padStart(2, '0')}",
                    color = if (remainingSeconds!! < 60) RubyRed else WarmAmber,
                    bgColor = (if (remainingSeconds!! < 60) RubyRed else WarmAmber).copy(alpha = 0.16f)
                )
            }
        }

        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CyanAccent)
                }
            }
            loadError != null -> {
                Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(loadError!!, color = RubyRed)
                            GlassButton(text = "رجوع", onClick = { onClose(false) })
                        }
                    }
                }
            }
            attemptResponse != null -> {
                val questions = attemptResponse!!.questions
                val answeredCount = questions.count { q -> isQuestionAnswered(q, answersState[q.id]) }

                // Progress Strip
                LinearProgressIndicator(
                    progress = { if (questions.isNotEmpty()) answeredCount.toFloat() / questions.size else 0f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = CyanAccent,
                    trackColor = GlassSurface
                )

                if (showingReviewStep) {
                    QuizPreSubmitReview(
                        questions = questions,
                        answersState = answersState,
                        answeredCount = answeredCount,
                        isSubmitting = isSubmitting,
                        onBackToEdit = { showingReviewStep = false },
                        onConfirmClick = { showConfirmDialog = true }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(questions, key = { _, q -> q.id }) { index, q ->
                            StudentQuestionCard(
                                index = index + 1,
                                question = q,
                                draft = answersState[q.id],
                                onUpdateDraft = { updated ->
                                    answersState[q.id] = updated
                                    persistDraft(syncRemote = false)
                                }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MidnightSurface)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        GlassOutlinedButton(
                            text = "حفظ المسودة 💾",
                            onClick = {
                                persistDraft(syncRemote = true)
                                Toast.makeText(context, "تم حفظ المسودة دون تسليم نهائي", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        GlassButton(
                            text = "مراجعة قبل الإرسال ($answeredCount/${questions.size})",
                            color = CyanAccent,
                            textColor = TextOnAccent,
                            onClick = {
                                persistDraft(syncRemote = true)
                                showingReviewStep = true
                            },
                            modifier = Modifier.weight(1.3f).testTag("quiz_go_to_review_btn")
                        )
                    }
                }
            }
        }
    }

    if (showConfirmDialog && attemptResponse?.attempt != null) {
        val totalQ = attemptResponse!!.questions.size
        val answeredQ = attemptResponse!!.questions.count { q -> isQuestionAnswered(q, answersState[q.id]) }
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showConfirmDialog = false },
            containerColor = MidnightSurface,
            title = { Text("تأكيد تسليم الواجب النهائي", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "أجبت على $answeredQ من أصل $totalQ سؤال. هل أنت متأكد من إرسال الإجابات للخادم؟",
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting,
                    onClick = {
                        isSubmitting = true
                        scope.launch {
                            val res = viewModel.homeworkV2Repository.submitAttempt(
                                homeworkId = homework.id,
                                attemptId = attemptResponse!!.attempt!!.id,
                                studentId = studentId,
                                answers = answersState.values.toList()
                            )
                            isSubmitting = false
                            showConfirmDialog = false
                            res.onSuccess { submissionResult = it }
                                .onFailure { err ->
                                    Toast.makeText(context, err.message ?: "تعذر التسليم", Toast.LENGTH_LONG).show()
                                }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen),
                    modifier = Modifier.testTag("quiz_confirm_submit_btn")
                ) {
                    Text(if (isSubmitting) "جاري الإرسال..." else "تأكيد وإرسال ✅", color = TextOnAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(enabled = !isSubmitting, onClick = { showConfirmDialog = false }) {
                    Text("تراجع", color = TextSecondary)
                }
            }
        )
    }
}

private fun isQuestionAnswered(q: SanitizedStudentQuestionV2, draft: SavedQuestionDraftV2?): Boolean {
    if (draft == null) return false
    return when (HomeworkV2QuestionType.fromApi(q.questionType)) {
        HomeworkV2QuestionType.TRUE_FALSE -> draft.booleanValue != null
        HomeworkV2QuestionType.MCQ -> !draft.selectedOptionIds.isNullOrEmpty()
        HomeworkV2QuestionType.MATCHING -> !draft.pairs.isNullOrEmpty()
        HomeworkV2QuestionType.ORDERING -> !draft.orderedItemIds.isNullOrEmpty()
        HomeworkV2QuestionType.FILL_BLANK -> {
            !draft.textValue.isNullOrBlank() || draft.blanks?.any { it.isNotBlank() } == true
        }
        else -> !draft.textValue.isNullOrBlank()
    }
}

@Composable
private fun StudentQuestionCard(
    index: Int,
    question: SanitizedStudentQuestionV2,
    draft: SavedQuestionDraftV2?,
    onUpdateDraft: (SavedQuestionDraftV2) -> Unit
) {
    val qType = HomeworkV2QuestionType.fromApi(question.questionType)
    val base = draft ?: SavedQuestionDraftV2(questionId = question.id)

    GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "س$index • ${qType.icon} ${qType.labelAr}",
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(12f)
                )
                GlassPill(
                    text = "${question.points} درجة",
                    color = WarmAmber,
                    bgColor = WarmAmber.copy(alpha = 0.14f)
                )
            }

            Text(
                text = question.promptText,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = tanweerTextSize(14f)
            )

            if (!question.promptImageUrl.isNullOrBlank()) {
                AsyncImage(
                    model = NetworkModule.resolveApiUrl(question.promptImageUrl),
                    contentDescription = "صورة السؤال",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }

            when (qType) {
                HomeworkV2QuestionType.TRUE_FALSE -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(true to "صح ✅", false to "خطأ ❌").forEach { (value, label) ->
                            val selected = base.booleanValue == value
                            Surface(
                                onClick = { onUpdateDraft(base.copy(booleanValue = value)) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) CyanAccent.copy(alpha = 0.22f) else GlassSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) CyanAccent else GlassBorderSubtle),
                                modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                            ) {
                                Box(modifier = Modifier.padding(12.dp), contentAlignment = Alignment.Center) {
                                    Text(label, color = if (selected) CyanAccent else TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                HomeworkV2QuestionType.MCQ -> {
                    val selectedIds = base.selectedOptionIds.orEmpty().toSet()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        question.options.orEmpty().forEach { opt ->
                            val isSelected = opt.id in selectedIds
                            Surface(
                                onClick = {
                                    val next = if (question.multiSelect == true) {
                                        if (isSelected) selectedIds - opt.id else selectedIds + opt.id
                                    } else {
                                        setOf(opt.id)
                                    }
                                    onUpdateDraft(base.copy(selectedOptionIds = next.toList()))
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) CyanAccent.copy(alpha = 0.18f) else GlassSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (isSelected) CyanAccent else GlassBorderSubtle),
                                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isSelected) CyanAccent else TextMuted
                                    )
                                    Text(opt.text, color = TextPrimary, fontSize = tanweerTextSize(13f))
                                }
                            }
                        }
                    }
                }

                HomeworkV2QuestionType.FILL_BLANK -> {
                    val count = (question.blankCount ?: 1).coerceAtLeast(1)
                    val currentBlanks = MutableList(count) { idx ->
                        base.blanks?.getOrNull(idx) ?: if (idx == 0) base.textValue.orEmpty() else ""
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        currentBlanks.forEachIndexed { idx, value ->
                            OutlinedTextField(
                                value = value,
                                onValueChange = { txt ->
                                    val next = currentBlanks.toMutableList()
                                    next[idx] = txt
                                    onUpdateDraft(
                                        base.copy(
                                            blanks = next,
                                            textValue = if (count == 1) txt else next.joinToString(" | ")
                                        )
                                    )
                                },
                                label = { Text(if (count == 1) "الإجابة" else "الفراغ ${idx + 1}") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                HomeworkV2QuestionType.MATCHING -> {
                    val rightChoices = question.rightItems.orEmpty()
                    val currentPairs = base.pairs.orEmpty().toMutableMap()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        question.leftItems.orEmpty().forEach { left ->
                            var expanded by remember { mutableStateOf(false) }
                            val chosenRightId = currentPairs[left.id]
                            val chosenLabel = rightChoices.firstOrNull { it.rightId == chosenRightId }?.text ?: "اختر الإجابة المقابلة"
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(left.text, color = TextPrimary, modifier = Modifier.weight(1f), fontSize = tanweerTextSize(13f))
                                Box(modifier = Modifier.weight(1f)) {
                                    GlassOutlinedButton(
                                        text = chosenLabel,
                                        onClick = { expanded = true },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                        rightChoices.forEach { r ->
                                            DropdownMenuItem(
                                                text = { Text(r.text) },
                                                onClick = {
                                                    currentPairs[left.id] = r.rightId
                                                    onUpdateDraft(base.copy(pairs = currentPairs.toMap()))
                                                    expanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HomeworkV2QuestionType.ORDERING -> {
                    val itemsById = question.items.orEmpty().associateBy { it.id }
                    val orderedIds = base.orderedItemIds?.takeIf { it.isNotEmpty() }
                        ?: question.items.orEmpty().map { it.id }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        orderedIds.forEachIndexed { idx, itemId ->
                            val item = itemsById[itemId] ?: return@forEachIndexed
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(GlassSurface)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${idx + 1}. ${item.text}", color = TextPrimary, modifier = Modifier.weight(1f), fontSize = tanweerTextSize(13f))
                                Row {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val next = orderedIds.toMutableList()
                                            val tmp = next[idx - 1]
                                            next[idx - 1] = next[idx]
                                            next[idx] = tmp
                                            onUpdateDraft(base.copy(orderedItemIds = next))
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = "أعلى", tint = CyanAccent)
                                    }
                                    IconButton(
                                        enabled = idx < orderedIds.lastIndex,
                                        onClick = {
                                            val next = orderedIds.toMutableList()
                                            val tmp = next[idx + 1]
                                            next[idx + 1] = next[idx]
                                            next[idx] = tmp
                                            onUpdateDraft(base.copy(orderedItemIds = next))
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = "أسفل", tint = CyanAccent)
                                    }
                                }
                            }
                        }
                    }
                }

                HomeworkV2QuestionType.HISTORY_DATE,
                HomeworkV2QuestionType.TRANSLATION,
                HomeworkV2QuestionType.QURAN_MEANING,
                HomeworkV2QuestionType.HADITH_MEANING -> {
                    val hint = when (qType) {
                        HomeworkV2QuestionType.HISTORY_DATE -> "أدخل السنة / التاريخ (${question.eraHint ?: "مثال: 622 م أو 1 هـ"})"
                        HomeworkV2QuestionType.TRANSLATION -> "اكتب الترجمة الدقيقة"
                        HomeworkV2QuestionType.QURAN_MEANING -> "اكتب معنى المفردة القرآنية"
                        HomeworkV2QuestionType.HADITH_MEANING -> "اشرح دلالة الحديث أو المقصود به"
                        else -> "اكتب إجابتك"
                    }
                    OutlinedTextField(
                        value = base.textValue.orEmpty(),
                        onValueChange = { onUpdateDraft(base.copy(textValue = it)) },
                        label = { Text(hint) },
                        minLines = if (qType == HomeworkV2QuestionType.HADITH_MEANING) 2 else 1,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun QuizPreSubmitReview(
    questions: List<SanitizedStudentQuestionV2>,
    answersState: Map<String, SavedQuestionDraftV2>,
    answeredCount: Int,
    isSubmitting: Boolean,
    onBackToEdit: () -> Unit,
    onConfirmClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = CyanAccent) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("مراجعة قبل التسليم", color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(16f))
                Text(
                    text = "تمت الإجابة على $answeredCount من ${questions.size} سؤال" +
                        if (answeredCount < questions.size) " (توجد أسئلة لم تُجب عليها)" else "",
                    color = if (answeredCount < questions.size) WarmAmber else EmeraldGreen,
                    fontSize = tanweerTextSize(13f)
                )
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(questions) { idx, q ->
                val done = isQuestionAnswered(q, answersState[q.id])
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MidnightSurface)
                        .border(1.dp, if (done) EmeraldGreen.copy(alpha = 0.5f) else WarmAmber.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("س${idx + 1}: ${q.promptText}", color = TextPrimary, modifier = Modifier.weight(1f), maxLines = 1)
                    GlassPill(
                        text = if (done) "مجاب ✓" else "فارغ !",
                        color = if (done) EmeraldGreen else WarmAmber,
                        bgColor = (if (done) EmeraldGreen else WarmAmber).copy(alpha = 0.14f)
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassOutlinedButton(
                text = "تعديل الإجابات",
                onClick = onBackToEdit,
                modifier = Modifier.weight(1f)
            )
            GlassButton(
                text = if (isSubmitting) "جاري الإرسال..." else "إرسال نهائي ✅",
                color = EmeraldGreen,
                textColor = TextOnAccent,
                onClick = onConfirmClick,
                modifier = Modifier.weight(1.3f).testTag("quiz_review_submit_button")
            )
        }
    }
}

@Composable
internal fun HomeworkAttemptReceiptView(
    homeworkTitle: String,
    result: SubmitAttemptV2Response,
    onDone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MidnightBackground)
            .padding(20.dp)
            .testTag("homework_attempt_summary"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = EmeraldGreen) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(48.dp))
                Text("تم استلام تسليمك بنجاح", color = TextPrimary, fontWeight = FontWeight.Black, fontSize = tanweerTextSize(18f))
                Text(homeworkTitle, color = CyanAccent, fontSize = tanweerTextSize(14f))

                if (result.gradeVisible && result.finalScore != null) {
                    Text(
                        text = "الدرجة: ${result.finalScore} / ${result.maxScore ?: 0.0} (${result.percentage?.toInt() ?: 0}%)",
                        color = EmeraldGreen,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(16f)
                    )
                } else {
                    Text(
                        text = result.message ?: "إجاباتك بانتظار مراجعة واعتماد المعلم قبل ظهور الدرجة النهائية.",
                        color = WarmAmber,
                        fontSize = tanweerTextSize(13f)
                    )
                }

                GlassButton(
                    text = "العودة للواجبات",
                    color = CyanAccent,
                    textColor = TextOnAccent,
                    onClick = onDone,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
