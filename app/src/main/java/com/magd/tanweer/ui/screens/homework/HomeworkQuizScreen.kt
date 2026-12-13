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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.magd.tanweer.R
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
    var draftStatusText by remember { mutableStateOf(context.getString(R.string.hw_quiz_autosaving)) }
    var showingReviewStep by remember { mutableStateOf(false) }
    var showConfirmDialog by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var submissionResult by remember { mutableStateOf<SubmitAttemptV2Response?>(null) }
    var remainingSeconds by remember { mutableStateOf<Long?>(null) }
    var attemptExpiredPermanently by remember { mutableStateOf(false) }
    var attemptExpiryBanner by remember { mutableStateOf<String?>(null) }

    val isTimerZero = remainingSeconds != null && remainingSeconds!! <= 0L
    val isQuizInputsEnabled = !attemptExpiredPermanently && !isTimerZero && !isSubmitting

    LaunchedEffect(homework.id, studentId) {
        isLoading = true
        val res = viewModel.homeworkV2Repository.startOrResumeAttempt(homework.id, studentId)
        isLoading = false
        res.onSuccess { started ->
            attemptResponse = started
            answersState.clear()
            started.mergedSavedDraftAnswers().forEach { (qId, draft) ->
                answersState[qId] = draft
            }
            draftStatusText = if (started.resumed) {
                context.getString(R.string.hw_quiz_resumed_status)
            } else {
                context.getString(R.string.hw_quiz_saved_local_status)
            }
        }.onFailure {
            loadError = it.message ?: context.getString(R.string.hw_quiz_start_error)
        }
    }

    // Countdown timer if timed homework
    val expiresAt = attemptResponse?.attempt?.expiresAt
    LaunchedEffect(expiresAt, submissionResult) {
        if (expiresAt != null && submissionResult == null) {
            while (true) {
                val secs = ((expiresAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                remainingSeconds = secs
                if (secs <= 0L) {
                    draftStatusText = context.getString(R.string.hw_quiz_draft_locked_status)
                    break
                }
                delay(1000L)
            }
        }
    }

    fun submitCurrentAnswersNow() {
        val meta = attemptResponse?.attempt ?: return
        if (isSubmitting || attemptExpiredPermanently) return
        isSubmitting = true
        scope.launch {
            val res = viewModel.homeworkV2Repository.submitAttempt(
                homeworkId = homework.id,
                attemptId = meta.id,
                studentId = studentId,
                answers = answersState.values.toList(),
                questions = attemptResponse?.questions.orEmpty(),
                versionNumber = meta.versionNumber,
                attemptNumber = meta.attemptNumber
            )
            isSubmitting = false
            showConfirmDialog = false
            res.onSuccess { submissionResult = it }
                .onFailure { err ->
                    val apiErr = err as? HomeworkV2ApiException
                    if (apiErr?.errorCode == "ATTEMPT_EXPIRED" || apiErr?.errorCode == "ATTEMPT_NOT_OPEN") {
                        attemptExpiredPermanently = true
                        remainingSeconds = 0L
                        attemptExpiryBanner = apiErr.message
                        draftStatusText = context.getString(R.string.hw_quiz_draft_locked_status)
                        showingReviewStep = false
                    } else {
                        Toast.makeText(context, err.message ?: context.getString(R.string.hw_quiz_submit_fail), Toast.LENGTH_LONG).show()
                    }
                }
        }
    }

    fun persistDraft(syncRemote: Boolean) {
        val meta = attemptResponse?.attempt ?: return
        if (attemptExpiredPermanently || isTimerZero) return
        scope.launch {
            val res = viewModel.homeworkV2Repository.saveAttemptDraft(
                homeworkId = homework.id,
                attemptId = meta.id,
                studentId = studentId,
                answers = answersState.values.toList(),
                questions = attemptResponse?.questions.orEmpty(),
                versionNumber = meta.versionNumber,
                attemptNumber = meta.attemptNumber,
                syncRemote = syncRemote
            )
            res.onSuccess { synced ->
                draftStatusText = if (synced) {
                    context.getString(R.string.hw_quiz_draft_synced)
                } else {
                    context.getString(R.string.hw_quiz_draft_local)
                }
            }.onFailure { err ->
                val apiErr = err as? HomeworkV2ApiException
                if (apiErr?.errorCode == "ATTEMPT_EXPIRED" || apiErr?.errorCode == "ATTEMPT_NOT_OPEN") {
                    attemptExpiredPermanently = true
                    remainingSeconds = 0L
                    attemptExpiryBanner = apiErr.message
                    draftStatusText = context.getString(R.string.hw_quiz_draft_locked_status)
                    showingReviewStep = false
                } else {
                    draftStatusText = context.getString(R.string.hw_quiz_draft_local)
                }
            }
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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = CyanAccent)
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
            } else {
                attemptResponse?.attempt?.versionNumber?.let { ver ->
                    GlassPill(
                        text = stringResource(R.string.hw_v2_version_badge, ver),
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.14f)
                    )
                }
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
                            GlassButton(text = stringResource(R.string.common_back), onClick = { onClose(false) })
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

                if (attemptExpiredPermanently || isTimerZero) {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("quiz_expired_banner"),
                        backgroundColor = RubyRed.copy(alpha = 0.14f),
                        borderColor = RubyRed
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.hw_quiz_expired_banner_title),
                                color = RubyRed,
                                fontWeight = FontWeight.Bold,
                                fontSize = tanweerTextSize(13f)
                            )
                            Text(
                                text = if (attemptExpiredPermanently) {
                                    attemptExpiryBanner ?: stringResource(R.string.hw_quiz_expired_locked_msg)
                                } else {
                                    stringResource(R.string.hw_quiz_expired_grace_msg)
                                },
                                color = TextPrimary,
                                fontSize = tanweerTextSize(12f)
                            )
                            if (!attemptExpiredPermanently) {
                                GlassButton(
                                    text = if (isSubmitting) stringResource(R.string.hw_quiz_submitting) else stringResource(R.string.hw_quiz_submit_now_btn),
                                    color = EmeraldGreen,
                                    textColor = TextOnAccent,
                                    enabled = !isSubmitting,
                                    onClick = { submitCurrentAnswersNow() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("quiz_expired_submit_now_btn")
                                )
                            } else {
                                GlassOutlinedButton(
                                    text = stringResource(R.string.hw_notebook_back_to_list),
                                    borderColor = RubyRed,
                                    textColor = RubyRed,
                                    onClick = { onClose(false) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .testTag("quiz_expired_exit_btn")
                                )
                            }
                        }
                    }
                }

                if (showingReviewStep) {
                    QuizPreSubmitReview(
                        questions = questions,
                        answersState = answersState,
                        answeredCount = answeredCount,
                        isSubmitting = isSubmitting,
                        submitEnabled = !attemptExpiredPermanently && !isSubmitting,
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
                                enabled = isQuizInputsEnabled,
                                onUpdateDraft = { updated ->
                                    if (isQuizInputsEnabled) {
                                        answersState[q.id] = updated
                                        persistDraft(syncRemote = false)
                                    }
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
                            text = stringResource(R.string.hw_quiz_save_draft_btn),
                            enabled = isQuizInputsEnabled,
                            onClick = {
                                persistDraft(syncRemote = true)
                                Toast.makeText(context, context.getString(R.string.hw_quiz_draft_saved_toast), Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        GlassButton(
                            text = stringResource(R.string.hw_quiz_review_before_submit, answeredCount, questions.size),
                            color = CyanAccent,
                            textColor = TextOnAccent,
                            enabled = !attemptExpiredPermanently && !isSubmitting,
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
            title = { Text(stringResource(R.string.hw_quiz_confirm_title), color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = stringResource(R.string.hw_quiz_confirm_msg, answeredQ, totalQ),
                    color = TextSecondary
                )
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting && !attemptExpiredPermanently,
                    onClick = { submitCurrentAnswersNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen),
                    modifier = Modifier.testTag("quiz_confirm_submit_btn")
                ) {
                    Text(
                        if (isSubmitting) stringResource(R.string.hw_quiz_submitting) else stringResource(R.string.hw_quiz_confirm_submit_btn),
                        color = TextOnAccent,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !isSubmitting, onClick = { showConfirmDialog = false }) {
                    Text(stringResource(R.string.hw_quiz_back_to_edit_short), color = TextSecondary)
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
    enabled: Boolean = true,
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
                    text = stringResource(R.string.hw_quiz_q_header, index, qType.icon, qType.labelAr),
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(12f)
                )
                GlassPill(
                    text = stringResource(R.string.hw_quiz_q_points, question.points.toString()),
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

            val imgUrl = question.effectivePromptImageUrl
            if (!imgUrl.isNullOrBlank()) {
                AsyncImage(
                    model = NetworkModule.resolveApiUrl(imgUrl),
                    contentDescription = stringResource(R.string.hw_quiz_q_image_cd),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }

            when (qType) {
                HomeworkV2QuestionType.TRUE_FALSE -> {
                    val trueLabel = stringResource(R.string.hw_quiz_tf_true)
                    val falseLabel = stringResource(R.string.hw_quiz_tf_false)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(true to trueLabel, false to falseLabel).forEach { (value, label) ->
                            val selected = base.booleanValue == value
                            Surface(
                                enabled = enabled,
                                onClick = {
                                    val opts = question.options.orEmpty()
                                    val matchedOpt = opts.firstOrNull { opt ->
                                        if (value) opt.optionKey.equals("true", ignoreCase = true) || opt.displayText.contains("صح") || opt.displayText.contains("true", ignoreCase = true)
                                        else opt.optionKey.equals("false", ignoreCase = true) || opt.displayText.contains("خطأ") || opt.displayText.contains("false", ignoreCase = true)
                                    } ?: opts.getOrNull(if (value) 0 else 1)
                                    onUpdateDraft(
                                        base.copy(
                                            booleanValue = value,
                                            selectedOptionIds = matchedOpt?.let { listOf(it.id) }
                                        )
                                    )
                                },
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
                                enabled = enabled,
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
                                    Text(opt.displayText, color = TextPrimary, fontSize = tanweerTextSize(13f))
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
                                enabled = enabled,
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
                                label = { Text(if (count == 1) stringResource(R.string.hw_quiz_answer_label) else stringResource(R.string.hw_quiz_blank_label, idx + 1)) },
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
                            val chosenLabel = rightChoices.firstOrNull { it.rightId == chosenRightId }?.text ?: stringResource(R.string.hw_quiz_matching_placeholder)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(left.text, color = TextPrimary, modifier = Modifier.weight(1f), fontSize = tanweerTextSize(13f))
                                Box(modifier = Modifier.weight(1f)) {
                                    GlassOutlinedButton(
                                        text = chosenLabel,
                                        enabled = enabled,
                                        onClick = { if (enabled) expanded = true },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    DropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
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
                    val sourceItems = question.effectiveOrderItems
                    val itemsById = sourceItems.associateBy { it.id }
                    val orderedIds = base.orderedItemIds?.takeIf { it.isNotEmpty() }
                        ?: sourceItems.map { it.id }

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
                                        enabled = enabled && idx > 0,
                                        onClick = {
                                            val next = orderedIds.toMutableList()
                                            val tmp = next[idx - 1]
                                            next[idx - 1] = next[idx]
                                            next[idx] = tmp
                                            onUpdateDraft(base.copy(orderedItemIds = next))
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = stringResource(R.string.hw_quiz_up_cd), tint = CyanAccent)
                                    }
                                    IconButton(
                                        enabled = enabled && idx < orderedIds.lastIndex,
                                        onClick = {
                                            val next = orderedIds.toMutableList()
                                            val tmp = next[idx + 1]
                                            next[idx + 1] = next[idx]
                                            next[idx] = tmp
                                            onUpdateDraft(base.copy(orderedItemIds = next))
                                        },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = stringResource(R.string.hw_quiz_down_cd), tint = CyanAccent)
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
                        HomeworkV2QuestionType.HISTORY_DATE -> stringResource(
                            R.string.hw_quiz_hint_history,
                            question.eraHint ?: stringResource(R.string.hw_quiz_hint_history_example)
                        )
                        HomeworkV2QuestionType.TRANSLATION -> stringResource(R.string.hw_quiz_hint_translation)
                        HomeworkV2QuestionType.QURAN_MEANING -> stringResource(R.string.hw_quiz_hint_quran)
                        HomeworkV2QuestionType.HADITH_MEANING -> stringResource(R.string.hw_quiz_hint_hadith)
                        else -> stringResource(R.string.hw_quiz_hint_default)
                    }
                    OutlinedTextField(
                        value = base.textValue.orEmpty(),
                        enabled = enabled,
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
    submitEnabled: Boolean = true,
    onBackToEdit: () -> Unit,
    onConfirmClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = CyanAccent) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.hw_quiz_review_title), color = CyanAccent, fontWeight = FontWeight.Bold, fontSize = tanweerTextSize(16f))
                val unansweredSuffix = if (answeredCount < questions.size) stringResource(R.string.hw_quiz_review_unanswered_suffix) else ""
                Text(
                    text = stringResource(R.string.hw_quiz_review_progress, answeredCount, questions.size, unansweredSuffix),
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
                    Text(stringResource(R.string.hw_quiz_review_q_prefix, idx + 1, q.promptText), color = TextPrimary, modifier = Modifier.weight(1f), maxLines = 1)
                    GlassPill(
                        text = if (done) stringResource(R.string.hw_quiz_review_answered_pill) else stringResource(R.string.hw_quiz_review_empty_pill),
                        color = if (done) EmeraldGreen else WarmAmber,
                        bgColor = (if (done) EmeraldGreen else WarmAmber).copy(alpha = 0.14f)
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassOutlinedButton(
                text = stringResource(R.string.hw_quiz_review_edit_btn),
                onClick = onBackToEdit,
                modifier = Modifier.weight(1f)
            )
            GlassButton(
                text = if (isSubmitting) stringResource(R.string.hw_quiz_submitting) else stringResource(R.string.hw_quiz_review_submit_btn),
                color = EmeraldGreen,
                textColor = TextOnAccent,
                enabled = submitEnabled,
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
                Text(stringResource(R.string.hw_quiz_receipt_title), color = TextPrimary, fontWeight = FontWeight.Black, fontSize = tanweerTextSize(18f))
                Text(homeworkTitle, color = CyanAccent, fontSize = tanweerTextSize(14f))
                result.versionNumber?.let { ver ->
                    GlassPill(
                        text = stringResource(R.string.hw_v2_version_badge, ver),
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.14f)
                    )
                }

                if (result.gradeVisible && result.finalScore != null) {
                    Text(
                        text = stringResource(
                            R.string.hw_quiz_receipt_score,
                            result.finalScore.toString(),
                            (result.maxScore ?: 0.0).toString(),
                            result.percentage?.toInt() ?: 0
                        ),
                        color = EmeraldGreen,
                        fontWeight = FontWeight.Bold,
                        fontSize = tanweerTextSize(16f)
                    )
                } else {
                    Text(
                        text = result.message ?: stringResource(R.string.hw_quiz_receipt_pending_review),
                        color = WarmAmber,
                        fontSize = tanweerTextSize(13f)
                    )
                }

                GlassButton(
                    text = stringResource(R.string.hw_notebook_back_to_list),
                    color = CyanAccent,
                    textColor = TextOnAccent,
                    onClick = onDone,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
