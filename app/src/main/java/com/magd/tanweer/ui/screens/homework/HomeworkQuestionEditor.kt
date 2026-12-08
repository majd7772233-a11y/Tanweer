package com.magd.tanweer.ui.screens.homework

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.magd.tanweer.data.model.*
import com.magd.tanweer.ui.components.GlassButton
import com.magd.tanweer.ui.components.GlassCard
import com.magd.tanweer.ui.components.GlassOutlinedButton
import com.magd.tanweer.ui.components.GlassPill
import com.magd.tanweer.ui.theme.*
import java.util.UUID

fun defaultQuestionAuthorInput(type: HomeworkV2QuestionType): QuestionAuthorInput {
    val optA = QuestionOptionAuthorInput(id = "opt_${UUID.randomUUID().toString().take(8)}", text = "الخيار الأول")
    val optB = QuestionOptionAuthorInput(id = "opt_${UUID.randomUUID().toString().take(8)}", text = "الخيار الثاني")
    return when (type) {
        HomeworkV2QuestionType.TRUE_FALSE -> QuestionAuthorInput(
            id = "q_${UUID.randomUUID().toString().take(8)}",
            questionType = type.apiValue,
            promptText = "",
            points = 1.0,
            answerMode = "BOOLEAN",
            answerKey = AnswerKeyAuthorInput(booleanValue = true)
        )
        HomeworkV2QuestionType.MCQ -> QuestionAuthorInput(
            id = "q_${UUID.randomUUID().toString().take(8)}",
            questionType = type.apiValue,
            promptText = "",
            points = 1.0,
            options = listOf(optA, optB),
            answerMode = "OPTION_SINGLE",
            answerKey = AnswerKeyAuthorInput(correctOptionIds = listOf(optA.id!!))
        )
        HomeworkV2QuestionType.FILL_BLANK -> QuestionAuthorInput(
            id = "q_${UUID.randomUUID().toString().take(8)}",
            questionType = type.apiValue,
            promptText = "أكمل الفراغ: _____",
            points = 1.0,
            answerMode = "BLANKS",
            answerKey = AnswerKeyAuthorInput(blanks = listOf(listOf("")))
        )
        HomeworkV2QuestionType.MATCHING -> {
            val left1 = "l_${UUID.randomUUID().toString().take(6)}"
            val right1 = "r_${UUID.randomUUID().toString().take(6)}"
            val left2 = "l_${UUID.randomUUID().toString().take(6)}"
            val right2 = "r_${UUID.randomUUID().toString().take(6)}"
            QuestionAuthorInput(
                id = "q_${UUID.randomUUID().toString().take(8)}",
                questionType = type.apiValue,
                promptText = "صل كل عنصر بما يناسبه:",
                points = 2.0,
                options = listOf(
                    QuestionOptionAuthorInput(id = left1, text = "", rightId = right1, rightText = ""),
                    QuestionOptionAuthorInput(id = left2, text = "", rightId = right2, rightText = "")
                ),
                answerMode = "MATCHING_PAIRS",
                answerKey = AnswerKeyAuthorInput(
                    pairs = listOf(
                        mapOf("leftId" to left1, "rightId" to right1),
                        mapOf("leftId" to left2, "rightId" to right2)
                    )
                )
            )
        }
        HomeworkV2QuestionType.ORDERING -> {
            val item1 = QuestionOptionAuthorInput(id = "ord_${UUID.randomUUID().toString().take(6)}", text = "")
            val item2 = QuestionOptionAuthorInput(id = "ord_${UUID.randomUUID().toString().take(6)}", text = "")
            QuestionAuthorInput(
                id = "q_${UUID.randomUUID().toString().take(8)}",
                questionType = type.apiValue,
                promptText = "رتب الخطوات التالية بالترتيب الصحيح:",
                points = 2.0,
                orderingItems = listOf(item1, item2),
                answerMode = "ORDERED_LIST",
                answerKey = AnswerKeyAuthorInput(orderedItemIds = listOf(item1.id!!, item2.id!!))
            )
        }
        HomeworkV2QuestionType.HISTORY_DATE -> QuestionAuthorInput(
            id = "q_${UUID.randomUUID().toString().take(8)}",
            questionType = type.apiValue,
            promptText = "",
            points = 2.0,
            answerMode = "HISTORICAL_YEAR",
            answerKey = AnswerKeyAuthorInput(expectedYear = 1900, toleranceYears = 0, era = "م")
        )
        HomeworkV2QuestionType.TRANSLATION,
        HomeworkV2QuestionType.QURAN_MEANING,
        HomeworkV2QuestionType.HADITH_MEANING -> QuestionAuthorInput(
            id = "q_${UUID.randomUUID().toString().take(8)}",
            questionType = type.apiValue,
            promptText = "",
            points = 2.0,
            answerMode = "TEXT_RUBRIC",
            answerKey = AnswerKeyAuthorInput(acceptedTexts = listOf("")),
            rubricPoints = listOf(RubricPointInput(id = "rb_${UUID.randomUUID().toString().take(6)}", label = "الفكرة الأساسية", keywords = emptyList(), points = 2.0))
        )
    }
}

@Composable
fun HomeworkQuestionsStepEditor(
    subjectId: String,
    questions: List<QuestionAuthorInput>,
    onQuestionsChanged: (List<QuestionAuthorInput>) -> Unit,
    onPreviewQuestion: (QuestionAuthorInput) -> Unit
) {
    val allowedTypes = remember(subjectId) {
        SubjectAllowedQuestionTypesPolicy.allowedTypesForSubject(subjectId)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = MidnightSurface, borderColor = CyanAccent.copy(alpha = 0.45f)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "إضافة سؤال جديد (مخصص لمادة ${subjectId.removePrefix("sub_")})",
                    color = CyanAccent,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(13f)
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("question_type_palette")
                ) {
                    items(allowedTypes, key = { it.apiValue }) { type ->
                        Surface(
                            onClick = {
                                onQuestionsChanged(questions + defaultQuestionAuthorInput(type))
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (type.subjectScoped) WarmAmber.copy(alpha = 0.16f) else GlassSurface,
                            border = BorderStroke(
                                1.dp,
                                if (type.subjectScoped) WarmAmber else CyanAccent.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("add_q_type_${type.apiValue}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(type.icon, fontSize = tanweerTextSize(14f))
                                Text(
                                    text = "+ ${type.labelAr}",
                                    color = if (type.subjectScoped) WarmAmber else TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = tanweerTextSize(12f)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (questions.isEmpty()) {
            GlassCard(modifier = Modifier.fillMaxWidth(), backgroundColor = GlassSurface) {
                Text(
                    text = "لم تتم إضافة أسئلة بعد. اختر نوع السؤال أعلاه لبناء الأسئلة التفاعلية.",
                    color = TextSecondary,
                    fontSize = tanweerTextSize(13f)
                )
            }
        } else {
            questions.forEachIndexed { index, q ->
                HomeworkQuestionCardEditor(
                    index = index,
                    totalCount = questions.size,
                    question = q,
                    onUpdate = { updated ->
                        onQuestionsChanged(questions.mapIndexed { i, old -> if (i == index) updated else old })
                    },
                    onMoveUp = {
                        if (index > 0) {
                            val next = questions.toMutableList()
                            val tmp = next[index - 1]
                            next[index - 1] = next[index]
                            next[index] = tmp
                            onQuestionsChanged(next)
                        }
                    },
                    onMoveDown = {
                        if (index < questions.lastIndex) {
                            val next = questions.toMutableList()
                            val tmp = next[index + 1]
                            next[index + 1] = next[index]
                            next[index] = tmp
                            onQuestionsChanged(next)
                        }
                    },
                    onDuplicate = {
                        val copy = q.copy(id = "q_${UUID.randomUUID().toString().take(8)}")
                        val next = questions.toMutableList()
                        next.add(index + 1, copy)
                        onQuestionsChanged(next)
                    },
                    onDelete = {
                        onQuestionsChanged(questions.filterIndexed { i, _ -> i != index })
                    },
                    onPreview = { onPreviewQuestion(q) }
                )
            }
        }
    }
}

@Composable
private fun HomeworkQuestionCardEditor(
    index: Int,
    totalCount: Int,
    question: QuestionAuthorInput,
    onUpdate: (QuestionAuthorInput) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onPreview: () -> Unit
) {
    val qType = HomeworkV2QuestionType.fromApi(question.questionType)
    var pointsText by remember(question.id, question.points) {
        mutableStateOf(
            if (question.points % 1.0 == 0.0) question.points.toInt().toString()
            else question.points.toString()
        )
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_question_card_$index"),
        backgroundColor = MidnightSurface,
        borderColor = GlassBorderSubtle
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassPill(
                        text = "س${index + 1} • ${qType.icon} ${qType.labelAr}",
                        color = CyanAccent,
                        bgColor = CyanAccent.copy(alpha = 0.14f)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPreview, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Visibility, contentDescription = "معاينة السؤال", tint = ElectricBlue)
                    }
                    IconButton(onClick = onMoveUp, enabled = index > 0, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "رفع السؤال", tint = TextSecondary)
                    }
                    IconButton(onClick = onMoveDown, enabled = index < totalCount - 1, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "خفض السؤال", tint = TextSecondary)
                    }
                    IconButton(onClick = onDuplicate, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "نسخ السؤال", tint = WarmAmber)
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Delete, contentDescription = "حذف السؤال", tint = RubyRed)
                    }
                }
            }

            OutlinedTextField(
                value = question.promptText,
                onValueChange = { onUpdate(question.copy(promptText = it)) },
                label = { Text("نص السؤال *") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("q_prompt_input_$index")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = pointsText,
                    onValueChange = { raw ->
                        pointsText = raw
                        val parsed = raw.toDoubleOrNull()
                        if (parsed != null && parsed > 0.0) {
                            onUpdate(question.copy(points = parsed))
                        }
                    },
                    label = { Text("الدرجة") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.width(110.dp)
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onUpdate(question.copy(isRequired = !question.isRequired)) }
                ) {
                    Checkbox(
                        checked = question.isRequired,
                        onCheckedChange = { onUpdate(question.copy(isRequired = it)) }
                    )
                    Text("إلزامي", color = TextPrimary, fontSize = tanweerTextSize(12f))
                }
            }

            // Question-type specific authoring controls
            when (qType) {
                HomeworkV2QuestionType.TRUE_FALSE -> {
                    val isTrue = question.answerKey.booleanValue != false
                    Text("الإجابة الصحيحة:", color = TextSecondary, fontSize = tanweerTextSize(12f))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(
                            selected = isTrue,
                            onClick = {
                                onUpdate(question.copy(answerKey = question.answerKey.copy(booleanValue = true)))
                            },
                            label = { Text("صح ✅") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isTrue,
                            onClick = {
                                onUpdate(question.copy(answerKey = question.answerKey.copy(booleanValue = false)))
                            },
                            label = { Text("خطأ ❌") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HomeworkV2QuestionType.MCQ -> {
                    val isMulti = question.answerMode == "OPTION_MULTI"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("الخيارات (حدد الصحيح):", color = TextSecondary, fontSize = tanweerTextSize(12f))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = isMulti,
                                onCheckedChange = { multi ->
                                    val firstCorrect = question.answerKey.correctOptionIds.take(1)
                                    onUpdate(
                                        question.copy(
                                            answerMode = if (multi) "OPTION_MULTI" else "OPTION_SINGLE",
                                            answerKey = if (multi) question.answerKey else question.answerKey.copy(correctOptionIds = firstCorrect)
                                        )
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("اختيار متعدد", color = TextSecondary, fontSize = tanweerTextSize(11f))
                        }
                    }

                    question.options.forEachIndexed { optIdx, opt ->
                        val optId = opt.id ?: "opt_$optIdx"
                        val isCorrect = question.answerKey.correctOptionIds.contains(optId)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isMulti) {
                                Checkbox(
                                    checked = isCorrect,
                                    onCheckedChange = { checked ->
                                        val nextIds = if (checked) {
                                            (question.answerKey.correctOptionIds + optId).distinct()
                                        } else {
                                            question.answerKey.correctOptionIds.filterNot { it == optId }
                                        }
                                        onUpdate(question.copy(answerKey = question.answerKey.copy(correctOptionIds = nextIds)))
                                    }
                                )
                            } else {
                                RadioButton(
                                    selected = isCorrect,
                                    onClick = {
                                        onUpdate(question.copy(answerKey = question.answerKey.copy(correctOptionIds = listOf(optId))))
                                    }
                                )
                            }

                            OutlinedTextField(
                                value = opt.text,
                                onValueChange = { txt ->
                                    val nextOpts = question.options.mapIndexed { i, o ->
                                        if (i == optIdx) o.copy(id = optId, text = txt) else o
                                    }
                                    onUpdate(question.copy(options = nextOpts))
                                },
                                label = { Text("خيار ${optIdx + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )

                            if (question.options.size > 2) {
                                IconButton(
                                    onClick = {
                                        val nextOpts = question.options.filterIndexed { i, _ -> i != optIdx }
                                        val nextCorrect = question.answerKey.correctOptionIds.filterNot { it == optId }
                                        onUpdate(
                                            question.copy(
                                                options = nextOpts,
                                                answerKey = question.answerKey.copy(correctOptionIds = nextCorrect)
                                            )
                                        )
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "حذف خيار", tint = RubyRed)
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = {
                            val newId = "opt_${UUID.randomUUID().toString().take(8)}"
                            onUpdate(question.copy(options = question.options + QuestionOptionAuthorInput(id = newId, text = "")))
                        }
                    ) {
                        Text("+ إضافة خيار", color = CyanAccent)
                    }
                }

                HomeworkV2QuestionType.FILL_BLANK -> {
                    val blanks = question.answerKey.blanks.ifEmpty { listOf(listOf("")) }
                    Text("ملاحظة: استخدم _____ في نص السؤال لتحديد موضع كل فراغ.", color = TextMuted, fontSize = tanweerTextSize(11f))
                    blanks.forEachIndexed { bIdx, acceptedList ->
                        val joined = acceptedList.joinToString(" | ")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = joined,
                                onValueChange = { raw ->
                                    val alts = raw.split("|", "،").map { it.trim() }.filter { it.isNotEmpty() }
                                    val nextBlanks = blanks.mapIndexed { i, existing ->
                                        if (i == bIdx) (if (alts.isEmpty()) listOf(raw) else alts) else existing
                                    }
                                    onUpdate(question.copy(answerKey = question.answerKey.copy(blanks = nextBlanks)))
                                },
                                label = { Text("إجابة الفراغ ${bIdx + 1} (افصل البدائل بـ |)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            if (blanks.size > 1) {
                                IconButton(
                                    onClick = {
                                        onUpdate(
                                            question.copy(
                                                answerKey = question.answerKey.copy(
                                                    blanks = blanks.filterIndexed { i, _ -> i != bIdx }
                                                )
                                            )
                                        )
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "حذف فراغ", tint = RubyRed)
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            onUpdate(question.copy(answerKey = question.answerKey.copy(blanks = blanks + listOf(listOf("")))))
                        }
                    ) {
                        Text("+ إضافة فراغ آخر", color = CyanAccent)
                    }
                }

                HomeworkV2QuestionType.MATCHING -> {
                    Text("أزواج التوصيل (العمود الأيمن ↔ المقابل):", color = TextSecondary, fontSize = tanweerTextSize(12f))
                    question.options.forEachIndexed { pIdx, item ->
                        val leftId = item.id ?: "l_$pIdx"
                        val rightId = item.rightId ?: "r_$pIdx"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = item.text,
                                onValueChange = { txt ->
                                    val nextOpts = question.options.mapIndexed { i, o ->
                                        if (i == pIdx) o.copy(id = leftId, rightId = rightId, text = txt) else o
                                    }
                                    val nextPairs = nextOpts.map { mapOf("leftId" to (it.id ?: ""), "rightId" to (it.rightId ?: "")) }
                                    onUpdate(question.copy(options = nextOpts, answerKey = question.answerKey.copy(pairs = nextPairs)))
                                },
                                label = { Text("عنصر ${pIdx + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = item.rightText.orEmpty(),
                                onValueChange = { txt ->
                                    val nextOpts = question.options.mapIndexed { i, o ->
                                        if (i == pIdx) o.copy(id = leftId, rightId = rightId, rightText = txt) else o
                                    }
                                    val nextPairs = nextOpts.map { mapOf("leftId" to (it.id ?: ""), "rightId" to (it.rightId ?: "")) }
                                    onUpdate(question.copy(options = nextOpts, answerKey = question.answerKey.copy(pairs = nextPairs)))
                                },
                                label = { Text("المقابل ${pIdx + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            if (question.options.size > 2) {
                                IconButton(
                                    onClick = {
                                        val nextOpts = question.options.filterIndexed { i, _ -> i != pIdx }
                                        val nextPairs = nextOpts.map { mapOf("leftId" to (it.id ?: ""), "rightId" to (it.rightId ?: "")) }
                                        onUpdate(question.copy(options = nextOpts, answerKey = question.answerKey.copy(pairs = nextPairs)))
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "حذف زوج", tint = RubyRed)
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            val lId = "l_${UUID.randomUUID().toString().take(6)}"
                            val rId = "r_${UUID.randomUUID().toString().take(6)}"
                            val nextOpts = question.options + QuestionOptionAuthorInput(id = lId, text = "", rightId = rId, rightText = "")
                            val nextPairs = nextOpts.map { mapOf("leftId" to (it.id ?: ""), "rightId" to (it.rightId ?: "")) }
                            onUpdate(question.copy(options = nextOpts, answerKey = question.answerKey.copy(pairs = nextPairs)))
                        }
                    ) {
                        Text("+ إضافة زوج جديد", color = CyanAccent)
                    }
                }

                HomeworkV2QuestionType.ORDERING -> {
                    Text("أدخل الخطوات بالترتيب الصحيح من الأعلى للأسفل:", color = TextSecondary, fontSize = tanweerTextSize(12f))
                    question.orderingItems.forEachIndexed { oIdx, item ->
                        val itemId = item.id ?: "ord_$oIdx"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("${oIdx + 1}.", color = CyanAccent, fontWeight = FontWeight.Bold)
                            OutlinedTextField(
                                value = item.text,
                                onValueChange = { txt ->
                                    val nextItems = question.orderingItems.mapIndexed { i, o ->
                                        if (i == oIdx) o.copy(id = itemId, text = txt) else o
                                    }
                                    onUpdate(
                                        question.copy(
                                            orderingItems = nextItems,
                                            answerKey = question.answerKey.copy(orderedItemIds = nextItems.mapNotNull { it.id })
                                        )
                                    )
                                },
                                label = { Text("الخطوة ${oIdx + 1}") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            if (question.orderingItems.size > 2) {
                                IconButton(
                                    onClick = {
                                        val nextItems = question.orderingItems.filterIndexed { i, _ -> i != oIdx }
                                        onUpdate(
                                            question.copy(
                                                orderingItems = nextItems,
                                                answerKey = question.answerKey.copy(orderedItemIds = nextItems.mapNotNull { it.id })
                                            )
                                        )
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "حذف خطوة", tint = RubyRed)
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            val newId = "ord_${UUID.randomUUID().toString().take(6)}"
                            val nextItems = question.orderingItems + QuestionOptionAuthorInput(id = newId, text = "")
                            onUpdate(
                                question.copy(
                                    orderingItems = nextItems,
                                    answerKey = question.answerKey.copy(orderedItemIds = nextItems.mapNotNull { it.id })
                                )
                            )
                        }
                    ) {
                        Text("+ إضافة خطوة", color = CyanAccent)
                    }
                }

                HomeworkV2QuestionType.HISTORY_DATE -> {
                    var yearStr by remember(question.id, question.answerKey.expectedYear) {
                        mutableStateOf(question.answerKey.expectedYear?.toString().orEmpty())
                    }
                    var tolStr by remember(question.id, question.answerKey.toleranceYears) {
                        mutableStateOf((question.answerKey.toleranceYears ?: 0).toString())
                    }
                    val currentEra = question.answerKey.era ?: "م"
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = yearStr,
                            onValueChange = { raw ->
                                yearStr = raw
                                val yr = raw.toIntOrNull()
                                if (yr != null) {
                                    onUpdate(question.copy(answerKey = question.answerKey.copy(expectedYear = yr)))
                                }
                            },
                            label = { Text("السنة المطلوبة *") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = tolStr,
                            onValueChange = { raw ->
                                tolStr = raw
                                val tol = raw.toIntOrNull() ?: 0
                                onUpdate(question.copy(answerKey = question.answerKey.copy(toleranceYears = tol.coerceAtLeast(0))))
                            },
                            label = { Text("هامش التسامح (سنوات)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("م", "هـ", "ق.م").forEach { era ->
                            FilterChip(
                                selected = currentEra == era,
                                onClick = {
                                    onUpdate(question.copy(answerKey = question.answerKey.copy(era = era)))
                                },
                                label = { Text(era) }
                            )
                        }
                    }
                }

                HomeworkV2QuestionType.TRANSLATION,
                HomeworkV2QuestionType.QURAN_MEANING,
                HomeworkV2QuestionType.HADITH_MEANING -> {
                    val primaryText = question.answerKey.acceptedTexts.joinToString(" | ")
                    OutlinedTextField(
                        value = primaryText,
                        onValueChange = { raw ->
                            val list = raw.split("|", "،").map { it.trim() }.filter { it.isNotEmpty() }
                            onUpdate(
                                question.copy(
                                    answerKey = question.answerKey.copy(
                                        acceptedTexts = if (list.isEmpty()) listOf(raw) else list
                                    )
                                )
                            )
                        },
                        label = { Text("الإجابة النموذجية والبدائل المقبولة (افصل بـ |)") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val rubricJoined = question.rubricPoints
                        .flatMap { it.keywords }
                        .joinToString("، ")
                    OutlinedTextField(
                        value = rubricJoined,
                        onValueChange = { raw ->
                            val kws = raw.split("،", ",", "|").map { it.trim() }.filter { it.isNotEmpty() }
                            val firstPoint = question.rubricPoints.firstOrNull()
                                ?: RubricPointInput(id = "rb_main", label = "معيار التقييم", points = question.points)
                            onUpdate(
                                question.copy(
                                    rubricPoints = listOf(
                                        firstPoint.copy(keywords = kws, points = question.points)
                                    )
                                )
                            )
                        },
                        label = { Text("الكلمات المفتاحية لمعيار التصحيح الجزئي (افصل بفاصلة)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            OutlinedTextField(
                value = question.explanationText.orEmpty(),
                onValueChange = { onUpdate(question.copy(explanationText = it.ifBlank { null })) },
                label = { Text("شرح أو تغذية راجعة تُعرض بعد التقييم (اختياري)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun HomeworkQuestionPreviewDialog(
    question: QuestionAuthorInput,
    onDismiss: () -> Unit
) {
    val qType = HomeworkV2QuestionType.fromApi(question.questionType)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightSurface,
        title = {
            Text(
                text = "معاينة الطالب — ${qType.labelAr}",
                color = CyanAccent,
                fontWeight = FontWeight.Bold,
                fontSize = tanweerTextSize(15f)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = question.promptText.ifBlank { "(بدون نص سؤال)" },
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = tanweerTextSize(14f)
                )
                Text("الدرجة: ${question.points} • الإجابة المخفية محجوبة عن الطالب 🔒", color = TextMuted, fontSize = tanweerTextSize(11f))

                when (qType) {
                    HomeworkV2QuestionType.TRUE_FALSE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassPill(text = "صح", color = CyanAccent, bgColor = GlassSurface)
                            GlassPill(text = "خطأ", color = CyanAccent, bgColor = GlassSurface)
                        }
                    }
                    HomeworkV2QuestionType.MCQ -> {
                        question.options.forEach { opt ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(GlassSurface)
                                    .border(1.dp, GlassBorderSubtle, RoundedCornerShape(10.dp))
                                    .padding(10.dp)
                            ) {
                                Text(opt.text.ifBlank { "خيار" }, color = TextPrimary, fontSize = tanweerTextSize(12f))
                            }
                        }
                    }
                    HomeworkV2QuestionType.MATCHING -> {
                        question.options.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(pair.text.ifBlank { "—" }, color = TextPrimary, fontSize = tanweerTextSize(12f))
                                Text("↔  ${pair.rightText.orEmpty().ifBlank { "—" }}", color = TextSecondary, fontSize = tanweerTextSize(12f))
                            }
                        }
                    }
                    HomeworkV2QuestionType.ORDERING -> {
                        question.orderingItems.forEachIndexed { idx, item ->
                            Text("${idx + 1}. ${item.text.ifBlank { "—" }}", color = TextPrimary, fontSize = tanweerTextSize(12f))
                        }
                    }
                    else -> {
                        OutlinedTextField(
                            value = "",
                            onValueChange = {},
                            enabled = false,
                            placeholder = { Text("هنا سيكتب الطالب إجابته...") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("إغلاق", color = CyanAccent)
            }
        }
    )
}
