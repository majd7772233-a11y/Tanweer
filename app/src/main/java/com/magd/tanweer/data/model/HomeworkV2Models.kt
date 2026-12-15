package com.magd.tanweer.data.model

import com.magd.tanweer.R
import com.magd.tanweer.util.AppLocaleManager
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

enum class HomeworkV2Kind(val apiValue: String, val icon: String) {
    INTERACTIVE(
        apiValue = "INTERACTIVE",
        icon = "⚡"
    ),
    IMAGE(
        apiValue = "IMAGE",
        icon = "🖼️"
    ),
    NOTEBOOK(
        apiValue = "NOTEBOOK",
        icon = "📓"
    ),
    HYBRID(
        apiValue = "HYBRID",
        icon = "🧩"
    );

    val labelAr: String
        get() = when (this) {
            INTERACTIVE -> AppLocaleManager.str(R.string.hw_kind_interactive, "واجب تفاعلي")
            IMAGE -> AppLocaleManager.str(R.string.hw_kind_image_qa, "مهمة بصور وأسئلة")
            NOTEBOOK -> AppLocaleManager.str(R.string.hw_kind_notebook, "حل في الدفتر")
            HYBRID -> AppLocaleManager.str(R.string.hw_kind_hybrid, "واجب هجين")
        }

    val subtitleAr: String
        get() = when (this) {
            INTERACTIVE -> AppLocaleManager.str(R.string.hw_kind_interactive_sub, "أسئلة ذكية وتصحيح آلي مع مراجعة")
            IMAGE -> AppLocaleManager.str(R.string.hw_kind_image_qa_sub, "صورة صفحة أو سؤال مع تسليم الطالب")
            NOTEBOOK -> AppLocaleManager.str(R.string.hw_kind_notebook_sub, "تصوير صفحات الدفتر ورفعها لمراجعة المعلم")
            HYBRID -> AppLocaleManager.str(R.string.hw_kind_hybrid_sub, "يجمع بين الأسئلة التفاعلية ورفع صور الحل")
        }

    companion object {
        fun fromApi(raw: String?): HomeworkV2Kind =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) } ?: NOTEBOOK
    }
}

enum class HomeworkV2QuestionType(
    val apiValue: String,
    val icon: String,
    val subjectScoped: Boolean = false
) {
    TRUE_FALSE("TRUE_FALSE", "✅"),
    FILL_BLANK("FILL_BLANK", "✏️"),
    MCQ("MCQ", "🔘"),
    MATCHING("MATCHING", "🔗"),
    ORDERING("ORDERING", "🔢"),
    TRANSLATION("TRANSLATION", "🌐", subjectScoped = true),
    HISTORY_DATE("HISTORY_DATE", "🏛️", subjectScoped = true),
    QURAN_MEANING("QURAN_MEANING", "📖", subjectScoped = true),
    HADITH_MEANING("HADITH_MEANING", "🕌", subjectScoped = true);

    val labelAr: String
        get() = when (this) {
            TRUE_FALSE -> AppLocaleManager.str(R.string.hw_qtype_true_false, "صح أو خطأ")
            FILL_BLANK -> AppLocaleManager.str(R.string.hw_qtype_fill_blank, "املأ الفراغ")
            MCQ -> AppLocaleManager.str(R.string.hw_qtype_mcq, "اختيار من متعدد")
            MATCHING -> AppLocaleManager.str(R.string.hw_qtype_matching, "توصيل الأزواج")
            ORDERING -> AppLocaleManager.str(R.string.hw_qtype_ordering, "ترتيب الخطوات")
            TRANSLATION -> AppLocaleManager.str(R.string.hw_qtype_translation, "ترجمة (إنجليزي/عربي)")
            HISTORY_DATE -> AppLocaleManager.str(R.string.hw_qtype_history_date, "حدث أو تاريخ")
            QURAN_MEANING -> AppLocaleManager.str(R.string.hw_qtype_quran_meaning, "معاني مفردات قرآنية")
            HADITH_MEANING -> AppLocaleManager.str(R.string.hw_qtype_hadith_meaning, "شرح حديث نبوي")
        }

    companion object {
        fun fromApi(raw: String?): HomeworkV2QuestionType =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) } ?: MCQ
    }
}

object SubjectAllowedQuestionTypesPolicy {
    private val universal = listOf(
        HomeworkV2QuestionType.TRUE_FALSE,
        HomeworkV2QuestionType.FILL_BLANK,
        HomeworkV2QuestionType.MCQ,
        HomeworkV2QuestionType.MATCHING,
        HomeworkV2QuestionType.ORDERING
    )

    fun canonicalSubjectKey(subjectId: String?): String {
        return subjectId
            ?.trim()
            ?.removePrefix("sub_")
            ?.lowercase()
            .orEmpty()
    }

    fun allowedTypesForSubject(subjectId: String?): List<HomeworkV2QuestionType> {
        val canonical = canonicalSubjectKey(subjectId)
        val scoped = when (canonical) {
            "english" -> listOf(HomeworkV2QuestionType.TRANSLATION)
            "history", "geography", "social" -> listOf(HomeworkV2QuestionType.HISTORY_DATE)
            "quran" -> listOf(HomeworkV2QuestionType.QURAN_MEANING)
            "islamic" -> listOf(HomeworkV2QuestionType.HADITH_MEANING)
            else -> emptyList()
        }
        return universal + scoped
    }
}

class HomeworkV2ApiException(
    val errorCode: String?,
    override val message: String,
    val expiredAt: Long? = null
) : Exception(message)

object HomeworkV2StatusLabels {
    fun teacherHwStatusLabel(status: String): String = when (status.uppercase()) {
        "DRAFT" -> AppLocaleManager.str(R.string.hw_status_draft, "مسودة")
        "SCHEDULED" -> AppLocaleManager.str(R.string.hw_status_scheduled, "مجدول للإرسال")
        "PUBLISHED" -> AppLocaleManager.str(R.string.hw_status_published, "منشور")
        "CLOSED" -> AppLocaleManager.str(R.string.hw_status_closed, "مغلق")
        "ARCHIVED" -> AppLocaleManager.str(R.string.hw_status_archived, "مؤرشف")
        else -> status
    }

    fun versionStatusLabel(status: String?): String = when (status?.uppercase()) {
        "DRAFT" -> AppLocaleManager.str(R.string.hw_ver_draft, "مسودة إصدار")
        "PUBLISHED" -> AppLocaleManager.str(R.string.hw_ver_published, "منشور حالياً")
        "SUPERSEDED" -> AppLocaleManager.str(R.string.hw_ver_superseded, "إصدار سابق محفوظ")
        else -> status ?: AppLocaleManager.str(R.string.hw_ver_saved, "محفوظ")
    }

    fun studentStatusLabel(status: String): String = when (status.uppercase()) {
        "NEW" -> AppLocaleManager.str(R.string.hw_st_new, "جديد")
        "NOT_STARTED" -> AppLocaleManager.str(R.string.hw_st_not_started, "لم يبدأ")
        "OPENED" -> AppLocaleManager.str(R.string.hw_st_opened, "تم الفتح")
        "IN_PROGRESS" -> AppLocaleManager.str(R.string.hw_st_in_progress, "جاري الحل")
        "SUBMITTED" -> AppLocaleManager.str(R.string.hw_st_submitted, "تم التسليم")
        "NEEDS_REVIEW" -> AppLocaleManager.str(R.string.hw_st_needs_review, "بانتظار المراجعة")
        "PENDING_REVIEW" -> AppLocaleManager.str(R.string.hw_st_pending_review, "بانتظار مراجعة المعلم")
        "PENDING_GRADING" -> AppLocaleManager.str(R.string.hw_st_pending_review, "بانتظار مراجعة المعلم")
        "GRADED" -> AppLocaleManager.str(R.string.hw_st_graded, "تم التقييم")
        "RETURNED" -> AppLocaleManager.str(R.string.hw_st_returned, "مُعاد للتعديل")
        "MISSED" -> AppLocaleManager.str(R.string.hw_st_missed, "فائت")
        "LEGACY" -> AppLocaleManager.str(R.string.hw_st_legacy, "واجب سابق")
        else -> status
    }

    fun gradeTierLabel(tier: String?): String = when (tier?.uppercase()) {
        "EXCELLENT" -> AppLocaleManager.str(R.string.hw_tier_excellent, "ممتاز")
        "VERY_GOOD" -> AppLocaleManager.str(R.string.hw_tier_very_good, "جيد جداً")
        "GOOD" -> AppLocaleManager.str(R.string.hw_tier_good, "جيد")
        "PASS" -> AppLocaleManager.str(R.string.hw_tier_pass, "مقبول")
        "WEAK" -> AppLocaleManager.str(R.string.hw_tier_weak, "يحتاج دعم")
        "INCOMPLETE_EVALUATION", null -> AppLocaleManager.str(R.string.hw_tier_incomplete_eval, "غير مكتمل التقييم")
        else -> tier
    }

    fun autoDecisionLabel(decision: String?): String = when (decision?.uppercase()) {
        "AUTO_CORRECT", "EXACT_MATCH" -> AppLocaleManager.str(R.string.hw_auto_exact, "تطابق تام")
        "NORMALIZED_MATCH" -> AppLocaleManager.str(R.string.hw_auto_normalized, "تطابق بعد التطبيع")
        "SPELL_TOLERANT" -> AppLocaleManager.str(R.string.hw_auto_spell, "سماح إملائي")
        "PARTIAL_RUBRIC" -> AppLocaleManager.str(R.string.hw_auto_partial, "تقييم جزئي بالمعايير")
        "ANTONYM_OR_NEGATION" -> AppLocaleManager.str(R.string.hw_auto_negation, "اختلاف نفي أو ضد")
        "NEEDS_TEACHER_REVIEW" -> AppLocaleManager.str(R.string.hw_auto_needs_review, "يحتاج مراجعة المعلم")
        "TEACHER_ACCEPTED" -> AppLocaleManager.str(R.string.hw_auto_teacher_accepted, "معتمد من المعلم")
        "TEACHER_REJECTED" -> AppLocaleManager.str(R.string.hw_auto_teacher_rejected, "مرفوض من المعلم")
        "TEACHER_OVERRIDE" -> AppLocaleManager.str(R.string.hw_auto_teacher_override, "تعديل درجة المعلم")
        "UNANSWERED" -> AppLocaleManager.str(R.string.hw_auto_unanswered, "لم يُجب")
        "INCORRECT", "WRONG" -> AppLocaleManager.str(R.string.hw_auto_incorrect, "إجابة غير صحيحة")
        else -> decision ?: "—"
    }

    fun lessonProgressStageLabel(stage: String?, completionPolicy: String?): String = when {
        completionPolicy == "READING_ONLY_NO_PAGES" -> AppLocaleManager.str(R.string.hw_lesson_reading_only, "درس للقراءة (بلا صفحات)")
        stage.equals("COMPLETED", ignoreCase = true) -> AppLocaleManager.str(R.string.hw_lesson_completed, "مكتمل التصفح")
        stage.equals("IN_PROGRESS", ignoreCase = true) -> AppLocaleManager.str(R.string.hw_lesson_in_progress, "قيد التصفح")
        else -> AppLocaleManager.str(R.string.hw_lesson_open, "مفتوح للقراءة")
    }
}

@JsonClass(generateAdapter = true)
data class TeacherAssignmentItem(
    val id: String = "",
    val teacherId: String = "",
    val teacherName: String = "",
    val groupId: String,
    val groupName: String,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String? = null,
    val colorHex: String? = null,
    val assignedByName: String? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TeacherHomeworkSummary(
    val id: String,
    val groupId: String,
    val groupName: String = "",
    val subjectId: String,
    val subjectName: String = "",
    val subjectIcon: String? = null,
    val colorHex: String? = null,
    val title: String,
    val details: String? = null,
    val studyDate: String = "",
    val dueDate: String,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val homeworkMode: String = "V2",
    val kind: String = "NOTEBOOK",
    val status: String = "DRAFT",
    val totalPoints: Double = 0.0,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val allowRetry: Boolean = false,
    val allowLateSubmission: Boolean = true,
    val shuffleQuestions: Boolean = true,
    val shuffleOptions: Boolean = true,
    val resultVisibility: String = "AFTER_REVIEW",
    val showCorrectAnswersAfterClose: Boolean = false,
    val allowResubmission: Boolean = true,
    val allowMultipleFiles: Boolean = true,
    val scheduledPublishAt: Long? = null,
    val scheduledBy: String? = null,
    val publishedAt: Long? = null,
    val publishedVersionId: String? = null,
    val versionNumber: Int? = null,
    val draftVersionId: String? = null,
    val draftVersionNumber: Int? = null,
    val attemptsCount: Int = 0,
    val allowedQuestionTypes: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val questionCount: Int = 0,
    val questionsCount: Int = 0,
    val totalStudents: Int = 0,
    val targetStudentsCount: Int = 0,
    val submittedCount: Int = 0,
    val gradedCount: Int = 0,
    val needsReviewCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val mediaUrls: List<String> = emptyList()
) {
    val effectiveQuestionCount: Int get() = if (questionCount > 0) questionCount else questionsCount
    val effectiveTotalStudents: Int get() = if (totalStudents > 0) totalStudents else targetStudentsCount
    val effectiveNeedsReviewCount: Int get() = if (needsReviewCount > 0) needsReviewCount else pendingReviewCount
}

@JsonClass(generateAdapter = true)
data class TeacherHomeworksResponse(
    val success: Boolean = true,
    val assignments: List<TeacherAssignmentItem> = emptyList(),
    val homeworks: List<TeacherHomeworkSummary> = emptyList()
)

// ==================== AUTHORING UI + WIRE QUESTION MODELS ====================

@JsonClass(generateAdapter = true)
data class QuestionOptionAuthorInput(
    val id: String? = null,
    val text: String,
    val rightId: String? = null,
    val rightText: String? = null
)

@JsonClass(generateAdapter = true)
data class RubricPointInput(
    val id: String? = null,
    val label: String = "",
    val keywords: List<String> = emptyList(),
    val points: Double = 1.0
)

@JsonClass(generateAdapter = true)
data class AnswerKeyAuthorInput(
    val booleanValue: Boolean? = null,
    val acceptedTexts: List<String> = emptyList(),
    val blanks: List<List<String>> = emptyList(),
    val correctOptionIds: List<String> = emptyList(),
    val pairs: List<Map<String, String>> = emptyList(),
    val orderedItemIds: List<String> = emptyList(),
    val expectedYear: Int? = null,
    val toleranceYears: Int? = null,
    val era: String? = null,
    val numericValue: Double? = null
)

@JsonClass(generateAdapter = true)
data class QuestionAuthorInput(
    val id: String? = null,
    val questionType: String,
    val promptText: String,
    val promptImageUrl: String? = null,
    val explanationText: String? = null,
    val points: Double = 1.0,
    val isRequired: Boolean = true,
    val options: List<QuestionOptionAuthorInput> = emptyList(),
    val orderingItems: List<QuestionOptionAuthorInput> = emptyList(),
    val answerMode: String = "TEXT_NORMALIZED",
    val answerKey: AnswerKeyAuthorInput = AnswerKeyAuthorInput(),
    val rubricPoints: List<RubricPointInput> = emptyList(),
    val acceptedAlternates: List<String> = emptyList()
)

// Wire DTOs aligned with server/src/services/homeworkV2Teacher.ts QuestionInput

@JsonClass(generateAdapter = true)
data class ServerQuestionOptionPayload(
    val id: String? = null,
    val optionKey: String? = null,
    val optionText: String? = null,
    val rightId: String? = null,
    val rightText: String? = null,
    val sortOrder: Int? = null,
    val mediaUrl: String? = null,
    val isCorrect: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class ServerRubricPointPayload(
    val text: String = "",
    val alternates: List<String> = emptyList(),
    val weight: Double = 1.0
)

@JsonClass(generateAdapter = true)
data class ServerBlankSpecPayload(
    val accepted: List<String> = emptyList(),
    val allowFuzzy: Boolean = true
)

@JsonClass(generateAdapter = true)
data class ServerAnswerKeyInnerPayload(
    val booleanValue: Boolean? = null,
    val correctOptionIds: List<String>? = null,
    val correctAnswer: String? = null,
    val acceptedAnswers: List<String>? = null,
    val blanks: List<ServerBlankSpecPayload>? = null,
    val pairs: Map<String, String>? = null,
    val correctOrderIds: List<String>? = null,
    val correctDate: String? = null,
    val acceptedDates: List<String>? = null,
    val expectedYear: Int? = null,
    val toleranceYears: Int? = null,
    val era: String? = null,
    val numericValue: Double? = null
)

@JsonClass(generateAdapter = true)
data class ServerAnswerKeyEnvelope(
    val answerMode: String? = null,
    val key: ServerAnswerKeyInnerPayload? = null,
    val rubricPoints: List<ServerRubricPointPayload>? = null,
    val acceptedAlternates: List<String>? = null,
    val explanationText: String? = null
)

@JsonClass(generateAdapter = true)
data class ServerQuestionPayload(
    val id: String? = null,
    val sortOrder: Int? = null,
    val questionType: String,
    val promptText: String,
    val promptMediaUrl: String? = null,
    val hintText: String? = null,
    val points: Double = 1.0,
    val isRequired: Boolean = true,
    val config: Map<String, Any>? = null,
    val options: List<ServerQuestionOptionPayload> = emptyList(),
    val answerKey: ServerAnswerKeyEnvelope? = null
)

object HomeworkQuestionMapper {

    fun toServerPayload(q: QuestionAuthorInput, sortOrder: Int): ServerQuestionPayload {
        val type = HomeworkV2QuestionType.fromApi(q.questionType)
        val cleanAlternates = q.acceptedAlternates.map { it.trim() }.filter { it.isNotEmpty() }

        return when (type) {
            HomeworkV2QuestionType.TRUE_FALSE -> {
                val expectedBool = q.answerKey.booleanValue != false
                val opts = if (q.options.size >= 2) {
                    q.options.mapIndexed { idx, opt ->
                        val isTrueOpt = (opt.id == "true" || idx == 0)
                        val isCorr = if (q.answerKey.correctOptionIds.isNotEmpty()) {
                            opt.id in q.answerKey.correctOptionIds
                        } else {
                            isTrueOpt == expectedBool
                        }
                        ServerQuestionOptionPayload(
                            id = opt.id,
                            optionKey = if (idx == 0) "true" else "false",
                            optionText = opt.text.ifBlank { if (idx == 0) "صح" else "خطأ" },
                            sortOrder = idx + 1,
                            isCorrect = isCorr
                        )
                    }
                } else {
                    listOf(
                        ServerQuestionOptionPayload(
                            optionKey = "true",
                            optionText = "صح",
                            sortOrder = 1,
                            isCorrect = expectedBool
                        ),
                        ServerQuestionOptionPayload(
                            optionKey = "false",
                            optionText = "خطأ",
                            sortOrder = 2,
                            isCorrect = !expectedBool
                        )
                    )
                }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    options = opts,
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "BOOLEAN" },
                        key = ServerAnswerKeyInnerPayload(booleanValue = expectedBool),
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.MCQ -> {
                val correctSet = q.answerKey.correctOptionIds.toSet()
                val isMulti = q.answerMode == "OPTION_MULTI" || correctSet.size > 1
                val opts = q.options.mapIndexed { idx, opt ->
                    val key = opt.id?.takeIf { it.isNotBlank() } ?: "opt_${idx + 1}"
                    ServerQuestionOptionPayload(
                        id = opt.id,
                        optionKey = key,
                        optionText = opt.text.trim(),
                        sortOrder = idx + 1,
                        isCorrect = opt.id != null && opt.id in correctSet
                    )
                }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    config = mapOf("multiSelect" to isMulti),
                    options = opts,
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = if (isMulti) "OPTION_MULTI" else "OPTION_SINGLE",
                        key = ServerAnswerKeyInnerPayload(correctOptionIds = q.answerKey.correctOptionIds),
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.FILL_BLANK -> {
                val rawBlanks = q.answerKey.blanks.ifEmpty {
                    listOf(q.answerKey.acceptedTexts.ifEmpty { listOf("") })
                }
                val specs = rawBlanks.map { alts ->
                    ServerBlankSpecPayload(
                        accepted = alts.map { it.trim() }.filter { it.isNotEmpty() },
                        allowFuzzy = true
                    )
                }
                val firstAnswer = specs.firstOrNull()?.accepted?.firstOrNull()
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    config = mapOf("blankCount" to specs.size.coerceAtLeast(1)),
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "BLANKS" },
                        key = ServerAnswerKeyInnerPayload(
                            correctAnswer = firstAnswer,
                            blanks = specs
                        ),
                        acceptedAlternates = cleanAlternates,
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.MATCHING -> {
                val opts = q.options.mapIndexed { idx, opt ->
                    ServerQuestionOptionPayload(
                        id = opt.id,
                        optionKey = opt.id ?: "left_${idx + 1}",
                        optionText = opt.text.trim(),
                        rightId = opt.rightId,
                        rightText = opt.rightText?.trim(),
                        sortOrder = idx + 1
                    )
                }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    options = opts,
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "MATCHING_PAIRS" },
                        key = ServerAnswerKeyInnerPayload(
                            pairs = q.options
                                .filter { !it.id.isNullOrBlank() && !it.rightId.isNullOrBlank() }
                                .associate { it.id!! to it.rightId!! }
                        ),
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.ORDERING -> {
                val source = q.orderingItems.ifEmpty { q.options }
                val opts = source.mapIndexed { idx, item ->
                    ServerQuestionOptionPayload(
                        id = item.id,
                        optionKey = item.id ?: "ord_${idx + 1}",
                        optionText = item.text.trim(),
                        sortOrder = idx + 1
                    )
                }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    options = opts,
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "ORDERED_LIST" },
                        key = ServerAnswerKeyInnerPayload(
                            correctOrderIds = source.mapIndexed { idx, item -> item.id ?: "ord_${idx + 1}" }
                        ),
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.HISTORY_DATE -> {
                val year = q.answerKey.expectedYear
                val era = q.answerKey.era?.trim().orEmpty()
                val formattedDate = if (year != null) {
                    if (era.isNotEmpty()) "$year $era" else year.toString()
                } else {
                    q.answerKey.acceptedTexts.firstOrNull()?.trim().orEmpty()
                }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    config = mapOf("era" to era),
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "HISTORICAL_YEAR" },
                        key = ServerAnswerKeyInnerPayload(
                            correctDate = formattedDate,
                            correctAnswer = formattedDate,
                            acceptedDates = cleanAlternates,
                            expectedYear = year,
                            toleranceYears = q.answerKey.toleranceYears ?: 0,
                            era = era
                        ),
                        acceptedAlternates = cleanAlternates,
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }

            HomeworkV2QuestionType.TRANSLATION,
            HomeworkV2QuestionType.QURAN_MEANING,
            HomeworkV2QuestionType.HADITH_MEANING -> {
                val acceptedTexts = q.answerKey.acceptedTexts.map { it.trim() }.filter { it.isNotEmpty() }
                val primary = acceptedTexts.firstOrNull() ?: ""
                val extra = (acceptedTexts.drop(1) + cleanAlternates).distinct()
                val rubrics = q.rubricPoints
                    .filter { it.label.isNotBlank() }
                    .map { rp ->
                        ServerRubricPointPayload(
                            text = rp.label.trim(),
                            alternates = rp.keywords.map { it.trim() }.filter { it.isNotEmpty() },
                            weight = rp.points
                        )
                    }
                ServerQuestionPayload(
                    id = q.id,
                    sortOrder = sortOrder,
                    questionType = type.apiValue,
                    promptText = q.promptText.trim(),
                    promptMediaUrl = q.promptImageUrl?.trim()?.ifEmpty { null },
                    points = q.points,
                    isRequired = q.isRequired,
                    answerKey = ServerAnswerKeyEnvelope(
                        answerMode = q.answerMode.ifBlank { "TEXT_RUBRIC" },
                        key = ServerAnswerKeyInnerPayload(
                            correctAnswer = primary,
                            acceptedAnswers = extra
                        ),
                        rubricPoints = rubrics,
                        acceptedAlternates = cleanAlternates,
                        explanationText = q.explanationText?.trim()?.ifEmpty { null }
                    )
                )
            }
        }
    }

    fun fromServerPayload(s: ServerQuestionPayload): QuestionAuthorInput {
        val type = HomeworkV2QuestionType.fromApi(s.questionType)
        val ak = s.answerKey
        val inner = ak?.key
        val mappedOptions = s.options.sortedBy { it.sortOrder ?: 0 }.map { opt ->
            QuestionOptionAuthorInput(
                id = opt.id,
                text = opt.optionText.orEmpty(),
                rightId = opt.rightId,
                rightText = opt.rightText
            )
        }
        val correctIds = inner?.correctOptionIds.orEmpty()
        val mappedBool = inner?.booleanValue ?: run {
            val correctOpt = s.options.firstOrNull { it.id in correctIds }
            if (correctOpt != null) correctOpt.optionKey?.equals("false", ignoreCase = true) != true else true
        }
        val blanks = inner?.blanks?.map { spec ->
            spec.accepted.ifEmpty { listOf("") }
        }.orEmpty().ifEmpty {
            if (!inner?.correctAnswer.isNullOrBlank()) listOf(listOf(inner!!.correctAnswer!!)) else emptyList()
        }
        val acceptedTexts = buildList {
            if (!inner?.correctAnswer.isNullOrBlank()) add(inner!!.correctAnswer!!)
            inner?.acceptedAnswers?.forEach { if (it.isNotBlank() && it !in this) add(it) }
        }
        val rubrics = ak?.rubricPoints?.mapIndexed { idx, rp ->
            RubricPointInput(
                id = "rb_${idx + 1}",
                label = rp.text,
                keywords = rp.alternates,
                points = rp.weight
            )
        }.orEmpty()

        val parsedYear = inner?.expectedYear ?: inner?.correctDate
            ?.replace(Regex("[^0-9]"), "")
            ?.takeIf { it.isNotBlank() }
            ?.toIntOrNull()

        return QuestionAuthorInput(
            id = s.id,
            questionType = type.apiValue,
            promptText = s.promptText,
            promptImageUrl = s.promptMediaUrl,
            explanationText = ak?.explanationText,
            points = s.points,
            isRequired = s.isRequired,
            options = if (type == HomeworkV2QuestionType.ORDERING) emptyList() else mappedOptions,
            orderingItems = if (type == HomeworkV2QuestionType.ORDERING) mappedOptions else emptyList(),
            answerMode = ak?.answerMode ?: type.apiValue,
            answerKey = AnswerKeyAuthorInput(
                booleanValue = if (type == HomeworkV2QuestionType.TRUE_FALSE) mappedBool else null,
                acceptedTexts = acceptedTexts,
                blanks = blanks,
                correctOptionIds = correctIds,
                pairs = inner?.pairs?.entries?.map { mapOf("leftId" to it.key, "rightId" to it.value) }.orEmpty(),
                orderedItemIds = inner?.correctOrderIds.orEmpty(),
                expectedYear = parsedYear,
                toleranceYears = inner?.toleranceYears,
                era = inner?.era ?: if (inner?.correctDate?.contains("هـ") == true) "هـ" else "م",
                numericValue = inner?.numericValue
            ),
            rubricPoints = rubrics,
            acceptedAlternates = ak?.acceptedAlternates.orEmpty()
        )
    }
}

@JsonClass(generateAdapter = true)
data class HomeworkCreateV2Request(
    val groupId: String,
    val subjectId: String,
    val title: String,
    val details: String? = null,
    val studyDate: String? = null,
    val dueDate: String,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val kind: String = "NOTEBOOK",
    val status: String = "DRAFT",
    val scheduledPublishAt: Long? = null,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val allowRetry: Boolean = false,
    val allowLateSubmission: Boolean = true,
    val shuffleQuestions: Boolean = true,
    val shuffleOptions: Boolean = true,
    val resultVisibility: String = "AFTER_REVIEW",
    val showCorrectAnswersAfterClose: Boolean = false,
    val allowResubmission: Boolean = true,
    val allowMultipleFiles: Boolean = true,
    val mediaUrls: List<String> = emptyList(),
    val questions: List<QuestionAuthorInput> = emptyList(),
    val publishReason: String? = null,
    val idempotencyKey: String? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkCreateV2WireRequest(
    val groupId: String,
    val subjectId: String,
    val title: String,
    val details: String? = null,
    val studyDate: String? = null,
    val dueDate: String,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val kind: String = "NOTEBOOK",
    val status: String = "DRAFT",
    val scheduledPublishAt: Long? = null,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val allowRetry: Boolean = false,
    val allowLateSubmission: Boolean = true,
    val shuffleQuestions: Boolean = true,
    val shuffleOptions: Boolean = true,
    val resultVisibility: String = "AFTER_REVIEW",
    val showCorrectAnswersAfterClose: Boolean = false,
    val allowResubmission: Boolean = true,
    val allowMultipleFiles: Boolean = true,
    val mediaUrls: List<String> = emptyList(),
    val questions: List<ServerQuestionPayload> = emptyList(),
    val publishReason: String? = null,
    val idempotencyKey: String? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkUpdateV2Request(
    val title: String? = null,
    val details: String? = null,
    val dueDate: String? = null,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val scheduledPublishAt: Long? = null,
    val status: String? = null,
    val kind: String? = null,
    val durationMinutes: Int? = null,
    val maxAttempts: Int? = null,
    val allowRetry: Boolean? = null,
    val allowLateSubmission: Boolean? = null,
    val shuffleQuestions: Boolean? = null,
    val shuffleOptions: Boolean? = null,
    val resultVisibility: String? = null,
    val showCorrectAnswersAfterClose: Boolean? = null,
    val allowResubmission: Boolean? = null,
    val allowMultipleFiles: Boolean? = null,
    val mediaUrls: List<String>? = null,
    val questions: List<QuestionAuthorInput>? = null,
    val publishReason: String? = null,
    val confirmPublishNewVersion: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkUpdateV2WireRequest(
    val title: String? = null,
    val details: String? = null,
    val dueDate: String? = null,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val scheduledPublishAt: Long? = null,
    val status: String? = null,
    val kind: String? = null,
    val durationMinutes: Int? = null,
    val maxAttempts: Int? = null,
    val allowRetry: Boolean? = null,
    val allowLateSubmission: Boolean? = null,
    val shuffleQuestions: Boolean? = null,
    val shuffleOptions: Boolean? = null,
    val resultVisibility: String? = null,
    val showCorrectAnswersAfterClose: Boolean? = null,
    val allowResubmission: Boolean? = null,
    val allowMultipleFiles: Boolean? = null,
    val mediaUrls: List<String>? = null,
    val questions: List<ServerQuestionPayload>? = null,
    val publishReason: String? = null,
    val confirmPublishNewVersion: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class PublishHomeworkV2Request(
    val publishReason: String? = null,
    val idempotencyKey: String? = null,
    val previewToken: String? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleHomeworkRequest(
    val scheduledPublishAt: Long
)

@JsonClass(generateAdapter = true)
data class HomeworkV2MutationResponse(
    val success: Boolean = false,
    val homeworkId: String? = null,
    val status: String? = null,
    val scheduledPublishAt: Long? = null,
    val totalPoints: Double? = null,
    val publishedVersionId: String? = null,
    val draftVersionId: String? = null,
    val draftVersionNumber: Int? = null,
    val versionNumber: Int? = null,
    val versioned: Boolean = false,
    val stagedDraft: Boolean = false,
    val notifiedCount: Int? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkVersionSummary(
    val id: String,
    val versionNumber: Int,
    val versionStatus: String = "PUBLISHED",
    val title: String = "",
    val dueDate: String = "",
    val kind: String = "NOTEBOOK",
    val totalPoints: Double = 0.0,
    val questionsCount: Int = 0,
    val publishedBy: String? = null,
    val publishedByName: String? = null,
    val publishedAt: Long? = null,
    val publishReason: String? = null,
    val attemptsCount: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class StagedDraftVersionDetail(
    val id: String,
    val versionNumber: Int,
    val versionStatus: String = "DRAFT",
    val title: String,
    val details: String? = null,
    val kind: String = "NOTEBOOK",
    val dueDate: String,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val allowRetry: Boolean = false,
    val allowLateSubmission: Boolean = true,
    val shuffleQuestions: Boolean = true,
    val shuffleOptions: Boolean = true,
    val resultVisibility: String = "AFTER_REVIEW",
    val showCorrectAnswersAfterClose: Boolean = false,
    val allowResubmission: Boolean = true,
    val allowMultipleFiles: Boolean = true,
    val totalPoints: Double = 0.0,
    val mediaUrls: List<String> = emptyList(),
    val publishReason: String? = null,
    val updatedAt: Long = 0L,
    val questions: List<ServerQuestionPayload> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TeacherHomeworkDetailResponse(
    val success: Boolean = true,
    val homework: TeacherHomeworkSummary? = null,
    val mediaUrls: List<String> = emptyList(),
    val questions: List<ServerQuestionPayload> = emptyList(),
    val draftVersion: StagedDraftVersionDetail? = null,
    val versions: List<HomeworkVersionSummary> = emptyList()
) {
    val parsedQuestions: List<QuestionAuthorInput>
        get() = questions.map(HomeworkQuestionMapper::fromServerPayload)

    val parsedDraftQuestions: List<QuestionAuthorInput>
        get() = draftVersion?.questions?.map(HomeworkQuestionMapper::fromServerPayload).orEmpty()
}

@JsonClass(generateAdapter = true)
data class HomeworkVersionsResponse(
    val success: Boolean = true,
    val homeworkId: String = "",
    val publishedVersionId: String? = null,
    val draftVersionId: String? = null,
    val versions: List<HomeworkVersionSummary> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DraftVersionPreviewMeta(
    val id: String? = null,
    val versionNumber: Int = 1,
    val title: String = "",
    val dueDate: String = "",
    val kind: String = "NOTEBOOK",
    val totalPoints: Double = 0.0,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val allowRetry: Boolean = false,
    val questionsCount: Int = 0,
    val publishReason: String? = null
)

@JsonClass(generateAdapter = true)
data class DraftVersionQuestionDiff(
    val addedQuestionIds: List<String> = emptyList(),
    val removedQuestionIds: List<String> = emptyList(),
    val modifiedQuestionIds: List<String> = emptyList(),
    val previousCount: Int = 0,
    val draftCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class StudentImpactWarning(
    val hasImpact: Boolean = false,
    val attemptsCount: Int = 0,
    val inProgressAttemptsCount: Int = 0,
    val submissionsCount: Int = 0,
    val activeStudentsCount: Int = 0,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class DraftVersionPreviewResponse(
    val success: Boolean = true,
    val homeworkId: String = "",
    val previewToken: String? = null,
    val previewExpiresAt: Long? = null,
    val draftHash: String? = null,
    val activeVersion: DraftVersionPreviewMeta? = null,
    val draftVersion: DraftVersionPreviewMeta? = null,
    val changedFields: List<String> = emptyList(),
    val questionDiff: DraftVersionQuestionDiff? = null,
    val studentImpactWarning: StudentImpactWarning? = null,
    val studentPreviewQuestions: List<SanitizedStudentQuestionV2> = emptyList(),
    val error: ApiError? = null
)

// ==================== STUDENT V2 MODELS (STRICTLY SANITIZED - NO ANSWER KEYS) ====================

@JsonClass(generateAdapter = true)
data class StudentSubjectFilterChip(
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String? = null,
    val colorHex: String? = null,
    val publishedCount: Int = 0,
    val count: Int = 0
) {
    val effectiveCount: Int get() = if (count > 0) count else publishedCount
}

@JsonClass(generateAdapter = true)
data class StudentHomeworkSummaryCounters(
    val total: Int = 0,
    val newCount: Int = 0,
    @Json(name = "notStarted") val notStarted: Int = 0,
    @Json(name = "inProgress") val inProgress: Int = 0,
    val submitted: Int = 0,
    val pendingReview: Int = 0,
    val graded: Int = 0,
    val returned: Int = 0,
    val missed: Int = 0,
    val notStartedCountFallback: Int = 0,
    val inProgressCountFallback: Int = 0,
    val submittedOrReviewCountFallback: Int = 0,
    val gradedCountFallback: Int = 0,
    val returnedCountFallback: Int = 0,
    val missedCountFallback: Int = 0
) {
    val notStartedCount: Int get() = if (notStarted > 0) notStarted else notStartedCountFallback
    val inProgressCount: Int get() = if (inProgress > 0) inProgress else inProgressCountFallback
    val submittedOrReviewCount: Int
        get() = (submitted + pendingReview).let { if (it > 0) it else submittedOrReviewCountFallback }
    val gradedCount: Int get() = if (graded > 0) graded else gradedCountFallback
    val returnedCount: Int get() = if (returned > 0) returned else returnedCountFallback
    val missedCount: Int get() = if (missed > 0) missed else missedCountFallback
}

@JsonClass(generateAdapter = true)
data class StudentHomeworkCardV2(
    val id: String,
    val groupId: String,
    val subjectId: String,
    val subjectName: String = "",
    val subjectIcon: String? = null,
    val colorHex: String? = null,
    val title: String,
    val details: String? = null,
    val studyDate: String = "",
    val dueDate: String,
    val dueAt: Long? = null,
    val availableFrom: Long? = null,
    val homeworkMode: String = "V2",
    val kind: String = "NOTEBOOK",
    val hwStatus: String = "PUBLISHED",
    val status: String = "",
    val studentStatus: String = "NOT_STARTED",
    val isNew: Boolean = false,
    val isLate: Boolean = false,
    val questionCount: Int = 0,
    val totalPoints: Double = 0.0,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val attemptsUsed: Int = 0,
    val allowRetry: Boolean = false,
    val allowLateSubmission: Boolean = true,
    val allowResubmission: Boolean = true,
    val allowMultipleFiles: Boolean = true,
    val resultVisibility: String = "AFTER_REVIEW",
    val showCorrectAnswersAfterClose: Boolean = false,
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val activeVersionId: String? = null,
    val activeVersionNumber: Int? = null,
    val publishedAt: Long? = null,
    val submittedAt: Long? = null,
    val approvedScore: Double? = null,
    val approvedPercentage: Double? = null,
    val gradeVisible: Boolean = false,
    val offlinePendingSync: Boolean = false,
    val mediaUrls: List<String> = emptyList()
) {
    val effectiveHwStatus: String get() = status.ifBlank { hwStatus }
}

@JsonClass(generateAdapter = true)
data class StudentHomeworksV2Response(
    val success: Boolean = true,
    val groupId: String? = null,
    val homeworks: List<StudentHomeworkCardV2> = emptyList(),
    val availableSubjects: List<StudentSubjectFilterChip> = emptyList(),
    val subjectFilters: List<StudentSubjectFilterChip> = emptyList(),
    val summary: StudentHomeworkSummaryCounters? = null,
    val counters: StudentHomeworkSummaryCounters = StudentHomeworkSummaryCounters()
) {
    val effectiveSubjectFilters: List<StudentSubjectFilterChip>
        get() = availableSubjects.ifEmpty { subjectFilters }

    val effectiveCounters: StudentHomeworkSummaryCounters
        get() = summary ?: counters
}

@JsonClass(generateAdapter = true)
data class StudentOptionV2(
    val id: String,
    val optionKey: String? = null,
    val optionText: String = "",
    val text: String = "",
    val mediaUrl: String? = null
) {
    val displayText: String get() = optionText.ifBlank { text }
}

@JsonClass(generateAdapter = true)
data class MatchingLeftItemV2(
    val id: String,
    val text: String,
    val mediaUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class MatchingRightItemV2(
    val rightId: String,
    val text: String
)

@JsonClass(generateAdapter = true)
data class OrderingItemV2(
    val id: String,
    val text: String,
    val mediaUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class ServerSavedDraftQuestionPayload(
    val text: String? = null,
    val booleanValue: Boolean? = null,
    val blanks: List<String>? = null,
    val selectedIds: List<String>? = null,
    val pairs: List<Map<String, String>>? = null,
    val orderedIds: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class ServerSavedQuestionDraftWrapper(
    val text: String? = null,
    val selectedIds: List<String> = emptyList(),
    val payload: ServerSavedDraftQuestionPayload? = null
)

@JsonClass(generateAdapter = true)
data class SanitizedStudentQuestionV2(
    val id: String,
    val displayOrder: Int = 0,
    val questionType: String,
    val promptText: String,
    val promptMediaUrl: String? = null,
    val promptImageUrl: String? = null,
    val hintText: String? = null,
    val points: Double = 1.0,
    val isRequired: Boolean = true,
    val blankCount: Int? = null,
    val multiSelect: Boolean? = null,
    val eraHint: String? = null,
    val options: List<StudentOptionV2>? = null,
    val leftItems: List<MatchingLeftItemV2>? = null,
    val rightItems: List<MatchingRightItemV2>? = null,
    val orderItems: List<OrderingItemV2>? = null,
    val items: List<OrderingItemV2>? = null,
    val savedDraft: ServerSavedQuestionDraftWrapper? = null
) {
    val effectivePromptImageUrl: String? get() = promptMediaUrl?.takeIf { it.isNotBlank() } ?: promptImageUrl
    val effectiveOrderItems: List<OrderingItemV2> get() = orderItems ?: items ?: emptyList()

    fun extractSavedDraft(): SavedQuestionDraftV2? {
        val sd = savedDraft ?: return null
        val p = sd.payload
        val pairMap = p?.pairs?.mapNotNull { m ->
            val l = m["leftId"]
            val r = m["rightId"]
            if (!l.isNullOrBlank() && !r.isNullOrBlank()) l to r else null
        }?.toMap()?.takeIf { it.isNotEmpty() }
        val selIds = p?.selectedIds?.takeIf { it.isNotEmpty() } ?: sd.selectedIds.takeIf { it.isNotEmpty() }
        val matchedTrueFalseBool = if (questionType.equals("TRUE_FALSE", ignoreCase = true) && !selIds.isNullOrEmpty()) {
            val chosen = options?.firstOrNull { it.id in selIds }
            when {
                chosen?.optionKey.equals("true", ignoreCase = true) -> true
                chosen?.optionKey.equals("false", ignoreCase = true) -> false
                else -> p?.booleanValue
            }
        } else p?.booleanValue

        return SavedQuestionDraftV2(
            questionId = id,
            booleanValue = matchedTrueFalseBool,
            textValue = p?.text ?: sd.text,
            blanks = p?.blanks,
            selectedOptionIds = selIds,
            pairs = pairMap,
            orderedItemIds = p?.orderedIds
        )
    }
}

@JsonClass(generateAdapter = true)
data class AttemptSummaryV2(
    val id: String,
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val attemptNumber: Int,
    val status: String,
    val startedAt: Long,
    val expiresAt: Long? = null,
    val submittedAt: Long? = null,
    val isLate: Boolean = false,
    val finalScore: Double? = null,
    val maxScore: Double? = null,
    val percentage: Double? = null,
    val reviewStatus: String? = null,
    val gradingStatus: String? = null,
    val teacherFeedback: String? = null
)

@JsonClass(generateAdapter = true)
data class SubmissionMediaPageV2(
    val id: String = "",
    val mediaId: String = "",
    val url: String,
    val pageOrder: Int,
    val mimeType: String? = null,
    val fileSize: Long? = null
)

@JsonClass(generateAdapter = true)
data class HandwrittenSubmissionV2(
    val id: String,
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val submissionNumber: Int = 1,
    val status: String = "PENDING_REVIEW",
    val studentNote: String? = null,
    val teacherFeedback: String? = null,
    val returnedReason: String? = null,
    val pagesToRetake: List<Int> = emptyList(),
    val awardedScore: Double? = null,
    val maxScore: Double? = null,
    val submittedAt: Long = 0L,
    val isLate: Boolean = false,
    val pages: List<SubmissionMediaPageV2> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ClosedReviewAnswerV2(
    val questionId: String,
    val promptText: String,
    val questionType: String,
    val originalAnswerText: String? = null,
    val selectedIds: List<String> = emptyList(),
    val similarityScore: Double? = null,
    val decision: String? = null,
    val decisionReason: String? = null,
    val awardedScore: Double? = null,
    val maxScore: Double = 0.0,
    val reviewNote: String? = null,
    val matchedAlternateText: String? = null,
    val matchedKeywords: List<String> = emptyList(),
    val achievedPoints: List<String> = emptyList(),
    val missingPoints: List<String> = emptyList(),
    val hasSemanticConflict: Boolean = false,
    val isTeacherLocked: Boolean = false,
    val explanationText: String? = null,
    val modelAnswerSummary: String? = null
)

@JsonClass(generateAdapter = true)
data class StudentHomeworkProgressDto(
    val status: String = "NOT_STARTED",
    val openedAt: Long? = null,
    val startedAt: Long? = null,
    val submittedAt: Long? = null,
    val attemptsUsed: Int = 0,
    val approvedScore: Double? = null,
    val approvedPercentage: Double? = null,
    val gradeVisible: Boolean = false,
    val canStartAttempt: Boolean = false,
    val canSubmitNotebook: Boolean = false,
    val hasInProgressAttempt: Boolean = false
)

@JsonClass(generateAdapter = true)
data class StudentHomeworkDetailV2Response(
    val success: Boolean = true,
    val homework: StudentHomeworkCardV2? = null,
    val progress: StudentHomeworkProgressDto? = null,
    val mediaUrls: List<String> = emptyList(),
    val attempts: List<AttemptSummaryV2> = emptyList(),
    val activeAttemptId: String? = null,
    val handwrittenSubmissions: List<HandwrittenSubmissionV2> = emptyList(),
    val canStartAttempt: Boolean = false,
    val canSubmitNotebook: Boolean = false,
    val showCorrectAnswersAfterClose: Boolean = false,
    val closedReviewAnswers: List<ClosedReviewAnswerV2> = emptyList()
) {
    val effectiveCanStartAttempt: Boolean get() = progress?.canStartAttempt ?: canStartAttempt
    val effectiveCanSubmitNotebook: Boolean get() = progress?.canSubmitNotebook ?: canSubmitNotebook
    val effectiveStudentStatus: String get() = progress?.status ?: homework?.studentStatus ?: "NOT_STARTED"
    val effectiveAttemptsUsed: Int get() = progress?.attemptsUsed ?: homework?.attemptsUsed ?: attempts.size
    val effectiveApprovedScore: Double? get() = progress?.approvedScore ?: homework?.approvedScore
    val effectiveApprovedPercentage: Double? get() = progress?.approvedPercentage ?: homework?.approvedPercentage
    val effectiveGradeVisible: Boolean get() = progress?.gradeVisible ?: homework?.gradeVisible ?: false
    val effectiveMediaUrls: List<String> get() = mediaUrls.ifEmpty { homework?.mediaUrls.orEmpty() }
    val effectiveShowCorrectAnswersAfterClose: Boolean
        get() = showCorrectAnswersAfterClose || (homework?.showCorrectAnswersAfterClose == true)
    val effectiveActiveAttemptId: String?
        get() = activeAttemptId ?: attempts.firstOrNull { it.status == "IN_PROGRESS" }?.id
}

@JsonClass(generateAdapter = true)
data class AttemptMetaV2(
    val id: String,
    val homeworkId: String = "",
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val attemptNumber: Int,
    val status: String,
    val startedAt: Long,
    val expiresAt: Long? = null,
    val maxScore: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class SavedQuestionDraftV2(
    val questionId: String,
    val booleanValue: Boolean? = null,
    val textValue: String? = null,
    val blanks: List<String>? = null,
    val selectedOptionIds: List<String>? = null,
    val pairs: Map<String, String>? = null,
    val orderedItemIds: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class AttemptStartV2Response(
    val success: Boolean = true,
    val resumed: Boolean = false,
    val attempt: AttemptMetaV2? = null,
    val questions: List<SanitizedStudentQuestionV2> = emptyList(),
    val savedDraftAnswers: Map<String, SavedQuestionDraftV2> = emptyMap(),
    val error: ApiError? = null
) {
    fun mergedSavedDraftAnswers(): Map<String, SavedQuestionDraftV2> {
        val out = savedDraftAnswers.toMutableMap()
        questions.forEach { q ->
            if (!out.containsKey(q.id)) {
                q.extractSavedDraft()?.let { out[q.id] = it }
            }
        }
        return out
    }
}

@JsonClass(generateAdapter = true)
data class ServerAttemptAnswerEntryPayload(
    val text: String? = null,
    val booleanValue: Boolean? = null,
    val blanks: List<String>? = null,
    val selectedIds: List<String>? = null,
    val pairs: List<Map<String, String>>? = null,
    val orderedIds: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class ServerAttemptAnswerItem(
    val questionId: String,
    val payload: ServerAttemptAnswerEntryPayload
)

@JsonClass(generateAdapter = true)
data class SaveAttemptDraftRequest(
    val answers: List<ServerAttemptAnswerItem>
)

@JsonClass(generateAdapter = true)
data class SubmitAttemptV2Request(
    val answers: List<ServerAttemptAnswerItem>,
    val handwrittenMediaUrls: List<String> = emptyList(),
    val studentNote: String? = null,
    val idempotencyKey: String? = null
)

object AttemptAnswerWireMapper {
    fun toWireItems(
        drafts: List<SavedQuestionDraftV2>,
        questions: List<SanitizedStudentQuestionV2> = emptyList()
    ): List<ServerAttemptAnswerItem> {
        val qMap = questions.associateBy { it.id }
        return drafts.map { d ->
            val q = qMap[d.questionId]
            val qType = q?.questionType?.uppercase()
            val resolvedSelectedIds = when {
                !d.selectedOptionIds.isNullOrEmpty() -> d.selectedOptionIds
                qType == "TRUE_FALSE" && d.booleanValue != null -> {
                    val opts = q.options.orEmpty()
                    val wantTrue = d.booleanValue
                    val match = opts.firstOrNull { opt ->
                        if (wantTrue) opt.optionKey.equals("true", ignoreCase = true) || opt.displayText.contains("صح") || opt.displayText.equals("true", ignoreCase = true)
                        else opt.optionKey.equals("false", ignoreCase = true) || opt.displayText.contains("خطأ") || opt.displayText.equals("false", ignoreCase = true)
                    } ?: opts.getOrNull(if (wantTrue) 0 else 1)
                    if (match != null) listOf(match.id) else null
                }
                else -> d.selectedOptionIds
            }
            val resolvedPairs = d.pairs?.entries?.map { (l, r) ->
                mapOf("leftId" to l, "rightId" to r)
            }
            ServerAttemptAnswerItem(
                questionId = d.questionId,
                payload = ServerAttemptAnswerEntryPayload(
                    text = d.textValue,
                    booleanValue = d.booleanValue,
                    blanks = d.blanks,
                    selectedIds = resolvedSelectedIds,
                    pairs = resolvedPairs,
                    orderedIds = d.orderedItemIds
                )
            )
        }
    }
}

@JsonClass(generateAdapter = true)
data class SubmitAttemptV2Response(
    val success: Boolean = true,
    val duplicate: Boolean = false,
    val idempotentReplay: Boolean = false,
    val attemptId: String? = null,
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val status: String? = null,
    val reviewStatus: String? = null,
    val isLate: Boolean = false,
    val gradeVisible: Boolean = false,
    val autoScore: Double? = null,
    val finalScore: Double? = null,
    val maxScore: Double? = null,
    val percentage: Double? = null,
    val needsTeacherReviewCount: Int = 0,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class SubmitHandwrittenNotebookRequest(
    val mediaUrls: List<String>,
    val studentNote: String? = null,
    val idempotencyKey: String? = null
)

@JsonClass(generateAdapter = true)
data class SubmitHandwrittenNotebookResponse(
    val success: Boolean = true,
    val duplicate: Boolean = false,
    val idempotentReplay: Boolean = false,
    val submissionId: String? = null,
    val status: String? = null,
    val submittedAt: Long? = null,
    val isLate: Boolean = false,
    val pagesCount: Int = 0,
    val message: String? = null,
    val error: ApiError? = null
)

// ==================== TEACHER SUBMISSIONS & REVIEW MODELS ====================

@JsonClass(generateAdapter = true)
data class SubmissionRosterRow(
    val studentId: String,
    val fullName: String,
    val status: String = "NOT_STARTED",
    val openedAt: Long? = null,
    val startedAt: Long? = null,
    val submittedAt: Long? = null,
    val gradedAt: Long? = null,
    val isLate: Boolean = false,
    val attemptsUsed: Int = 0,
    val approvedScore: Double? = null,
    val maxScore: Double? = null,
    val approvedPercentage: Double? = null,
    val gradeTier: String? = null,
    val reviewStatus: String? = null,
    val submissionMediaCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class HomeworkSubmissionsRosterResponse(
    val success: Boolean = true,
    val homework: TeacherHomeworkSummary? = null,
    val page: Int = 1,
    val pageSize: Int = 20,
    val totalCount: Int = 0,
    val totalPages: Int = 1,
    val submissions: List<SubmissionRosterRow> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TeacherAnswerAuditV2(
    val id: String,
    val questionId: String,
    val promptText: String = "",
    val questionType: String,
    val originalAnswerText: String? = null,
    val normalizedAnswerText: String? = null,
    val selectedIds: List<String> = emptyList(),
    val similarityScore: Double? = null,
    val autoDecision: String? = null,
    val decisionReason: String? = null,
    val autoScore: Double? = null,
    val awardedScore: Double? = null,
    val maxScore: Double = 0.0,
    val needsReview: Boolean = false,
    val reviewNote: String? = null,
    val matchedAlternateText: String? = null,
    val matchedKeywords: List<String> = emptyList(),
    val achievedPoints: List<String> = emptyList(),
    val missingPoints: List<String> = emptyList(),
    val hasSemanticConflict: Boolean = false,
    val isTeacherLocked: Boolean = false
)

@JsonClass(generateAdapter = true)
data class TeacherAttemptDetailV2(
    val id: String,
    val versionId: String? = null,
    val versionNumber: Int? = null,
    val attemptNumber: Int,
    val status: String,
    val startedAt: Long,
    val submittedAt: Long? = null,
    val isLate: Boolean = false,
    val autoScore: Double? = null,
    val manualScore: Double? = null,
    val finalScore: Double? = null,
    val maxScore: Double? = null,
    val percentage: Double? = null,
    val reviewStatus: String? = null,
    val teacherFeedback: String? = null,
    val returnedReason: String? = null,
    val answers: List<TeacherAnswerAuditV2> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SubmissionReviewAuditItem(
    val id: String,
    val reviewerId: String,
    val reviewerRole: String,
    val action: String,
    val previousScore: Double? = null,
    val newScore: Double? = null,
    val feedback: String? = null,
    val reason: String? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class StudentSubmissionDetailResponse(
    val success: Boolean = true,
    val homework: TeacherHomeworkSummary? = null,
    val student: SubmissionRosterRow? = null,
    val attempts: List<TeacherAttemptDetailV2> = emptyList(),
    val handwrittenSubmissions: List<HandwrittenSubmissionV2> = emptyList(),
    val reviews: List<SubmissionReviewAuditItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class AnswerOverrideInput(
    val answerId: String,
    val awardedScore: Double,
    val decision: String? = null,
    val isAccepted: Boolean? = null,
    val isTeacherLocked: Boolean = true,
    val note: String? = null,
    val reviewNote: String? = null
)

@JsonClass(generateAdapter = true)
data class ReviewStudentSubmissionRequest(
    val action: String, // APPROVE | RETURN_FOR_REVISION | OVERRIDE_GRADE | ADD_NOTE
    val attemptId: String? = null,
    val submissionId: String? = null,
    val awardedScore: Double? = null,
    val maxScore: Double? = null,
    val feedback: String? = null,
    val reason: String? = null,
    val pagesToRetake: List<Int>? = null,
    val answerOverrides: List<AnswerOverrideInput>? = null
)

@JsonClass(generateAdapter = true)
data class ReviewStudentSubmissionResponse(
    val success: Boolean = true,
    val action: String? = null,
    val approvedScore: Double? = null,
    val maxScore: Double? = null,
    val approvedPercentage: Double? = null,
    val message: String? = null,
    val error: ApiError? = null
)

// ==================== ANALYTICS, GRADING POLICIES & REPORTS MODELS ====================

@JsonClass(generateAdapter = true)
data class GradingThresholdsModel(
    val id: String = "policy_default",
    val groupId: String? = null,
    val name: String = AppLocaleManager.str(R.string.hw_grading_default_name, "معيار التقييم المعتمد"),
    val excellentMin: Double = 90.0,
    val veryGoodMin: Double = 80.0,
    val goodMin: Double = 65.0,
    val passMin: Double = 50.0,
    val isActive: Boolean = true
)

@JsonClass(generateAdapter = true)
data class GradingPoliciesResponse(
    val success: Boolean = true,
    val activePolicy: GradingThresholdsModel = GradingThresholdsModel(),
    val policies: List<GradingThresholdsModel> = emptyList()
)

@JsonClass(generateAdapter = true)
data class UpsertGradingPolicyRequest(
    val groupId: String? = null,
    val name: String,
    val excellentMin: Double,
    val veryGoodMin: Double,
    val goodMin: Double,
    val passMin: Double,
    val isActive: Boolean = true
)

@JsonClass(generateAdapter = true)
data class UpsertGradingPolicyResponse(
    val success: Boolean = true,
    val policy: GradingThresholdsModel? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class ReportsOverviewMetrics(
    val publishedHomeworksCount: Int = 0,
    val activeStudentsCount: Int = 0,
    val expectedSubmissionsDenominator: Int = 0,
    val submittedCount: Int = 0,
    val submissionRate: Double? = null,
    val onTimeCount: Int = 0,
    val onTimeRate: Double? = null,
    val lateCount: Int = 0,
    val lateRate: Double? = null,
    val missingCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val gradedCount: Int = 0,
    val gradedDenominator: Int = 0,
    val averagePercentage: Double? = null,
    val totalLessonsExpected: Int = 0,
    val totalLessonsCompleted: Int = 0,
    val lessonCompletionRate: Double? = null,
    val lessonProgressDisclaimer: String? = null
)

@JsonClass(generateAdapter = true)
data class GradeBucketStudentItem(
    val studentId: String,
    val fullName: String = "",
    val averagePercentage: Double? = null
)

@JsonClass(generateAdapter = true)
data class GradeDistributionBucket(
    val tier: String,
    val label: String? = null,
    val count: Int = 0,
    val denominator: Int = 0,
    val percentage: Double? = null,
    val students: List<GradeBucketStudentItem> = emptyList()
) {
    val displayLabel: String
        get() = label?.takeIf { it.isNotBlank() } ?: HomeworkV2StatusLabels.gradeTierLabel(tier)
}

@JsonClass(generateAdapter = true)
data class StudentCohortItem(
    val studentId: String,
    val fullName: String,
    val groupId: String = "",
    val averagePercentage: Double? = null,
    val gradeTier: String? = null,
    val submittedCount: Int = 0,
    val missingCount: Int = 0,
    val trendDelta: Double? = null
)

@JsonClass(generateAdapter = true)
data class SubjectAnalyticsBreakdown(
    val subjectId: String,
    val subjectName: String,
    val homeworksCount: Int = 0,
    val submittedNumerator: Int = 0,
    val submittedCountFallback: Int = 0,
    val expectedDenominator: Int = 0,
    val gradedCount: Int = 0,
    val submissionRate: Double? = null,
    val averagePercentage: Double? = null
) {
    val submittedCount: Int
        get() = if (submittedNumerator > 0) submittedNumerator else submittedCountFallback
}

@JsonClass(generateAdapter = true)
data class TeacherReportsOverviewResponse(
    val success: Boolean = true,
    val thresholds: GradingThresholdsModel = GradingThresholdsModel(),
    val assignments: List<TeacherAssignmentItem> = emptyList(),
    val overview: ReportsOverviewMetrics = ReportsOverviewMetrics(),
    val gradeDistribution: List<GradeDistributionBucket> = emptyList(),
    val subjectBreakdown: List<SubjectAnalyticsBreakdown> = emptyList(),
    val topStudents: List<StudentCohortItem> = emptyList(),
    val bottomStudents: List<StudentCohortItem> = emptyList(),
    val improvedStudents: List<StudentCohortItem> = emptyList(),
    val decliningStudents: List<StudentCohortItem> = emptyList(),
    val highMissingStudents: List<StudentCohortItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class QuestionAnalyticsItem(
    val questionId: String,
    val sortOrder: Int,
    val questionType: String,
    val promptText: String,
    val points: Double = 1.0,
    val responsesCount: Int = 0,
    val correctCount: Int = 0,
    val wrongCount: Int = 0,
    val needsReviewCount: Int = 0,
    val correctRate: Double? = null,
    val averageScorePercentage: Double? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkAnalyticsSummaryMetrics(
    val totalStudents: Int = 0,
    val submittedCount: Int = 0,
    val submissionRate: Double? = null,
    val lateCount: Int = 0,
    val missingCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val gradedCount: Int = 0,
    val averagePercentage: Double? = null,
    val minPercentage: Double? = null,
    val maxPercentage: Double? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkAnalyticsDetailResponse(
    val success: Boolean = true,
    val homework: TeacherHomeworkSummary? = null,
    val thresholds: GradingThresholdsModel = GradingThresholdsModel(),
    val gradingPolicySource: String? = null,
    val summary: HomeworkAnalyticsSummaryMetrics = HomeworkAnalyticsSummaryMetrics(),
    val statusFunnel: Map<String, Int> = emptyMap(),
    val questionAnalytics: List<QuestionAnalyticsItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StudentPerformanceTableRow(
    val studentId: String,
    val fullName: String,
    val groupId: String,
    val groupName: String,
    val assignedCount: Int = 0,
    val submittedCount: Int = 0,
    val onTimeCount: Int = 0,
    val lateCount: Int = 0,
    val missingCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val gradedCount: Int = 0,
    val completionRate: Double? = null,
    val averagePercentage: Double? = null,
    val gradeTier: String? = null,
    val lessonsCompletedCount: Int = 0,
    val totalLessonsCount: Int = 0,
    val lessonProgressRate: Double? = null
)

@JsonClass(generateAdapter = true)
data class TeacherStudentsTableResponse(
    val success: Boolean = true,
    val page: Int = 1,
    val pageSize: Int = 10,
    val totalCount: Int = 0,
    val totalPages: Int = 1,
    val thresholds: GradingThresholdsModel = GradingThresholdsModel(),
    val rows: List<StudentPerformanceTableRow> = emptyList()
)

// ==================== ADMIN TEACHER ASSIGNMENTS MODELS ====================

@JsonClass(generateAdapter = true)
data class AdminTeacherMetaTeacher(
    val id: String,
    val fullName: String,
    val phoneNumber: String? = null,
    val status: String = "ACTIVE"
)

@JsonClass(generateAdapter = true)
data class AdminTeacherMetaGroup(
    val id: String,
    val name: String,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val isOfficial: Boolean = false
)

@JsonClass(generateAdapter = true)
data class AdminTeacherMetaSubject(
    val id: String,
    val nameAr: String,
    val icon: String? = null,
    val colorHex: String? = null
)

@JsonClass(generateAdapter = true)
data class AdminTeacherAssignmentsMetaResponse(
    val success: Boolean = true,
    val teachers: List<AdminTeacherMetaTeacher> = emptyList(),
    val groups: List<AdminTeacherMetaGroup> = emptyList(),
    val subjects: List<AdminTeacherMetaSubject> = emptyList()
)

@JsonClass(generateAdapter = true)
data class AdminTeacherAssignmentsListResponse(
    val success: Boolean = true,
    val assignments: List<TeacherAssignmentItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateTeacherAssignmentRequest(
    val teacherId: String,
    val groupId: String,
    val subjectId: String,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class TeacherAssignmentMutationResponse(
    val success: Boolean = true,
    val id: String? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class UncoveredSubjectScheduleGap(
    val groupId: String,
    val groupName: String,
    val subjectId: String,
    val subjectName: String
)

@JsonClass(generateAdapter = true)
data class TeacherAssignmentAuditLogEntry(
    val id: String,
    val actorId: String = "",
    val actorName: String = "",
    val action: String,
    val targetId: String? = null,
    val details: String? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class TeacherAssignmentsAuditReport(
    val unassignedTeachers: List<AdminTeacherMetaTeacher> = emptyList(),
    val assignmentsMissingMembership: List<TeacherAssignmentItem> = emptyList(),
    val uncoveredSubjectsInActiveSchedules: List<UncoveredSubjectScheduleGap> = emptyList(),
    val recentAuditLogs: List<TeacherAssignmentAuditLogEntry> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TeacherAssignmentsAuditReportResponse(
    val success: Boolean = true,
    val auditReport: TeacherAssignmentsAuditReport = TeacherAssignmentsAuditReport()
)

// ==================== LESSON PROGRESS & PUSH TOKEN MODELS ====================

@JsonClass(generateAdapter = true)
data class LessonProgressRequest(
    val pageId: String? = null,
    val viewedPageIds: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ContentProgressItem(
    val contentId: String,
    val studentId: String = "",
    val groupId: String = "",
    val progressPercent: Double = 0.0,
    val viewedPagesCount: Int = 0,
    val totalPagesCount: Int = 0,
    val isCompleted: Boolean = false,
    val progressStage: String = "OPENED",
    val completionPolicy: String = "SERVER_VERIFIED_PAGES",
    val lastVerifiedPageId: String? = null,
    val verifiedPageIds: List<String> = emptyList(),
    val updatedAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class LessonProgressResponse(
    val success: Boolean = true,
    val progress: ContentProgressItem? = null,
    val disclaimer: String? = null
)

@JsonClass(generateAdapter = true)
data class MyContentProgressResponse(
    val success: Boolean = true,
    val items: List<ContentProgressItem> = emptyList(),
    val disclaimer: String? = null
)

@JsonClass(generateAdapter = true)
data class LessonPageOpenResponse(
    val success: Boolean = true,
    val verifiedPageId: String = "",
    val receiptId: String = "",
    val viewReceipt: String = "",
    val expiresAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class LessonPageViewRequest(
    val viewReceipt: String
)

@JsonClass(generateAdapter = true)
data class RegisterPushTokenRequest(
    val pushToken: String? = null,
    val appVersion: String? = null,
    val language: String? = null
)

@JsonClass(generateAdapter = true)
data class RegisterPushTokenResponse(
    val success: Boolean = true,
    val registered: Boolean = false,
    val remotePushProvisioned: Boolean = false,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class NotificationPreferencesDto(
    val notifyHomework: Boolean = true,
    val notifyExams: Boolean = true,
    val notifySchedule: Boolean = true
)

@JsonClass(generateAdapter = true)
data class NotificationPreferencesResponse(
    val success: Boolean = true,
    val preferences: NotificationPreferencesDto = NotificationPreferencesDto()
)

@JsonClass(generateAdapter = true)
data class UpdateNotificationPreferencesRequest(
    val notifyHomework: Boolean? = null,
    val notifyExams: Boolean? = null,
    val notifySchedule: Boolean? = null
)
