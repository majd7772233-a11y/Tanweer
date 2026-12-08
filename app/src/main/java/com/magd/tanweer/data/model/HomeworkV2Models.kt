package com.magd.tanweer.data.model

import com.squareup.moshi.JsonClass

enum class HomeworkV2Kind(val apiValue: String, val labelAr: String, val subtitleAr: String, val icon: String) {
    INTERACTIVE(
        apiValue = "INTERACTIVE",
        labelAr = "واجب تفاعلي",
        subtitleAr = "أسئلة ذكية وتصحيح آلي مع مراجعة",
        icon = "⚡"
    ),
    IMAGE(
        apiValue = "IMAGE",
        labelAr = "مهمة بصور وأسئلة",
        subtitleAr = "صورة صفحة أو سؤال مع تسليم الطالب",
        icon = "🖼️"
    ),
    NOTEBOOK(
        apiValue = "NOTEBOOK",
        labelAr = "حل في الدفتر",
        subtitleAr = "تصوير صفحات الدفتر ورفعها لمراجعة المعلم",
        icon = "📓"
    ),
    HYBRID(
        apiValue = "HYBRID",
        labelAr = "واجب هجين",
        subtitleAr = "يجمع بين الأسئلة التفاعلية ورفع صور الحل",
        icon = "🧩"
    );

    companion object {
        fun fromApi(raw: String?): HomeworkV2Kind =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) } ?: NOTEBOOK
    }
}

enum class HomeworkV2QuestionType(
    val apiValue: String,
    val labelAr: String,
    val icon: String,
    val subjectScoped: Boolean = false
) {
    TRUE_FALSE("TRUE_FALSE", "صح أو خطأ", "✅"),
    FILL_BLANK("FILL_BLANK", "املأ الفراغ", "✏️"),
    MCQ("MCQ", "اختيار من متعدد", "🔘"),
    MATCHING("MATCHING", "توصيل الأزواج", "🔗"),
    ORDERING("ORDERING", "ترتيب الخطوات", "🔢"),
    TRANSLATION("TRANSLATION", "ترجمة (إنجليزي/عربي)", "🌐", subjectScoped = true),
    HISTORY_DATE("HISTORY_DATE", "حدث أو تاريخ", "🏛️", subjectScoped = true),
    QURAN_MEANING("QURAN_MEANING", "معاني مفردات قرآنية", "📖", subjectScoped = true),
    HADITH_MEANING("HADITH_MEANING", "شرح حديث نبوي", "🕌", subjectScoped = true);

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

object HomeworkV2StatusLabels {
    fun teacherHwStatusLabel(status: String): String = when (status.uppercase()) {
        "DRAFT" -> "مسودة"
        "PUBLISHED" -> "منشور"
        "CLOSED" -> "مغلق"
        "ARCHIVED" -> "مؤرشف"
        else -> status
    }

    fun studentStatusLabel(status: String): String = when (status.uppercase()) {
        "NEW" -> "جديد"
        "NOT_STARTED" -> "لم يبدأ"
        "OPENED" -> "تم الفتح"
        "IN_PROGRESS" -> "جاري الحل"
        "SUBMITTED" -> "تم التسليم"
        "NEEDS_REVIEW" -> "بانتظار المراجعة"
        "PENDING_REVIEW" -> "بانتظار مراجعة المعلم"
        "PENDING_GRADING" -> "بانتظار مراجعة المعلم"
        "GRADED" -> "تم التقييم"
        "RETURNED" -> "مُعاد للتعديل"
        "MISSED" -> "فائت"
        "LEGACY" -> "واجب سابق"
        else -> status
    }

    fun gradeTierLabel(tier: String?): String = when (tier?.uppercase()) {
        "EXCELLENT" -> "ممتاز"
        "VERY_GOOD" -> "جيد جداً"
        "GOOD" -> "جيد"
        "PASS" -> "مقبول"
        "WEAK" -> "يحتاج دعم"
        "INCOMPLETE_EVALUATION", null -> "غير مكتمل التقييم"
        else -> tier
    }

    fun autoDecisionLabel(decision: String?): String = when (decision?.uppercase()) {
        "EXACT_MATCH" -> "تطابق تام"
        "NORMALIZED_MATCH" -> "تطابق بعد التطبيع"
        "SPELL_TOLERANT" -> "سماح إملائي"
        "PARTIAL_RUBRIC" -> "تقييم جزئي بالمعايير"
        "ANTONYM_OR_NEGATION" -> "اختلاف نفي أو ضد"
        "NEEDS_TEACHER_REVIEW" -> "يحتاج مراجعة المعلم"
        "UNANSWERED" -> "لم يُجب"
        "WRONG" -> "إجابة غير صحيحة"
        else -> decision ?: "—"
    }
}

@JsonClass(generateAdapter = true)
data class TeacherAssignmentItem(
    val groupId: String,
    val groupName: String,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String? = null,
    val colorHex: String? = null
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
    val homeworkMode: String = "V2",
    val kind: String = "NOTEBOOK",
    val status: String = "DRAFT",
    val totalPoints: Double = 0.0,
    val durationMinutes: Int? = null,
    val maxAttempts: Int = 1,
    val publishedAt: Long? = null,
    val publishedVersionId: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val questionCount: Int = 0,
    val totalStudents: Int = 0,
    val submittedCount: Int = 0,
    val gradedCount: Int = 0,
    val needsReviewCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class TeacherHomeworksResponse(
    val success: Boolean = true,
    val assignments: List<TeacherAssignmentItem> = emptyList(),
    val homeworks: List<TeacherHomeworkSummary> = emptyList()
)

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

@JsonClass(generateAdapter = true)
data class HomeworkCreateV2Request(
    val groupId: String,
    val subjectId: String,
    val title: String,
    val details: String? = null,
    val studyDate: String? = null,
    val dueDate: String,
    val dueAt: Long? = null,
    val kind: String = "NOTEBOOK",
    val status: String = "DRAFT",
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
    val questions: List<QuestionAuthorInput> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HomeworkUpdateV2Request(
    val title: String? = null,
    val details: String? = null,
    val dueDate: String? = null,
    val dueAt: Long? = null,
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
    val questions: List<QuestionAuthorInput>? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkV2MutationResponse(
    val success: Boolean = false,
    val homeworkId: String? = null,
    val status: String? = null,
    val totalPoints: Double? = null,
    val publishedVersionId: String? = null,
    val versionNumber: Int? = null,
    val versioned: Boolean = false,
    val notifiedCount: Int? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class TeacherHomeworkDetailResponse(
    val success: Boolean = true,
    val homework: TeacherHomeworkSummary? = null,
    val mediaUrls: List<String> = emptyList(),
    val questions: List<QuestionAuthorInput> = emptyList(),
    val versions: List<HomeworkVersionSummary> = emptyList()
)

@JsonClass(generateAdapter = true)
data class HomeworkVersionSummary(
    val id: String,
    val versionNumber: Int,
    val totalPoints: Double = 0.0,
    val createdAt: Long = 0L
)

// ==================== STUDENT V2 MODELS (STRICTLY SANITIZED - NO ANSWER KEYS) ====================

@JsonClass(generateAdapter = true)
data class StudentSubjectFilterChip(
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String? = null,
    val colorHex: String? = null,
    val publishedCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class StudentHomeworkSummaryCounters(
    val total: Int = 0,
    val newCount: Int = 0,
    val notStartedCount: Int = 0,
    val inProgressCount: Int = 0,
    val submittedOrReviewCount: Int = 0,
    val gradedCount: Int = 0,
    val returnedCount: Int = 0,
    val missedCount: Int = 0
)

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
    val homeworkMode: String = "V2",
    val kind: String = "NOTEBOOK",
    val hwStatus: String = "PUBLISHED",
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
    val publishedAt: Long? = null,
    val submittedAt: Long? = null,
    val approvedScore: Double? = null,
    val approvedPercentage: Double? = null,
    val gradeVisible: Boolean = false,
    val mediaUrls: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StudentHomeworksV2Response(
    val success: Boolean = true,
    val homeworks: List<StudentHomeworkCardV2> = emptyList(),
    val subjectFilters: List<StudentSubjectFilterChip> = emptyList(),
    val counters: StudentHomeworkSummaryCounters = StudentHomeworkSummaryCounters()
)

@JsonClass(generateAdapter = true)
data class StudentOptionV2(
    val id: String,
    val text: String
)

@JsonClass(generateAdapter = true)
data class MatchingLeftItemV2(
    val id: String,
    val text: String
)

@JsonClass(generateAdapter = true)
data class MatchingRightItemV2(
    val rightId: String,
    val text: String
)

@JsonClass(generateAdapter = true)
data class OrderingItemV2(
    val id: String,
    val text: String
)

@JsonClass(generateAdapter = true)
data class SanitizedStudentQuestionV2(
    val id: String,
    val questionType: String,
    val promptText: String,
    val promptImageUrl: String? = null,
    val points: Double = 1.0,
    val isRequired: Boolean = true,
    val blankCount: Int? = null,
    val multiSelect: Boolean? = null,
    val eraHint: String? = null,
    val options: List<StudentOptionV2>? = null,
    val leftItems: List<MatchingLeftItemV2>? = null,
    val rightItems: List<MatchingRightItemV2>? = null,
    val items: List<OrderingItemV2>? = null
)

@JsonClass(generateAdapter = true)
data class AttemptSummaryV2(
    val id: String,
    val attemptNumber: Int,
    val status: String,
    val startedAt: Long,
    val submittedAt: Long? = null,
    val isLate: Boolean = false,
    val finalScore: Double? = null,
    val maxScore: Double? = null,
    val percentage: Double? = null,
    val reviewStatus: String? = null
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
    val submissionNumber: Int,
    val status: String,
    val studentNote: String? = null,
    val teacherFeedback: String? = null,
    val returnedReason: String? = null,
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
    val points: Double,
    val explanationText: String? = null,
    val modelAnswerSummary: String? = null
)

@JsonClass(generateAdapter = true)
data class StudentHomeworkDetailV2Response(
    val success: Boolean = true,
    val homework: StudentHomeworkCardV2? = null,
    val mediaUrls: List<String> = emptyList(),
    val attempts: List<AttemptSummaryV2> = emptyList(),
    val activeAttemptId: String? = null,
    val handwrittenSubmissions: List<HandwrittenSubmissionV2> = emptyList(),
    val canStartAttempt: Boolean = false,
    val canSubmitNotebook: Boolean = false,
    val showCorrectAnswersAfterClose: Boolean = false,
    val closedReviewAnswers: List<ClosedReviewAnswerV2> = emptyList()
)

@JsonClass(generateAdapter = true)
data class AttemptMetaV2(
    val id: String,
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
)

@JsonClass(generateAdapter = true)
data class SaveAttemptDraftRequest(
    val answers: List<SavedQuestionDraftV2>
)

@JsonClass(generateAdapter = true)
data class SubmitAttemptV2Request(
    val answers: List<SavedQuestionDraftV2>,
    val handwrittenMediaUrls: List<String> = emptyList(),
    val studentNote: String? = null,
    val idempotencyKey: String? = null
)

@JsonClass(generateAdapter = true)
data class SubmitAttemptV2Response(
    val success: Boolean = true,
    val duplicate: Boolean = false,
    val attemptId: String? = null,
    val status: String? = null,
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
    val status: String,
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
    val similarityScore: Double? = null,
    val autoDecision: String? = null,
    val decisionReason: String? = null,
    val autoScore: Double? = null,
    val awardedScore: Double? = null,
    val maxScore: Double = 0.0,
    val needsReview: Boolean = false,
    val reviewNote: String? = null
)

@JsonClass(generateAdapter = true)
data class TeacherAttemptDetailV2(
    val id: String,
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
    val student: SubmissionRosterRow? = null,
    val attempts: List<TeacherAttemptDetailV2> = emptyList(),
    val handwrittenSubmissions: List<HandwrittenSubmissionV2> = emptyList(),
    val reviews: List<SubmissionReviewAuditItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class AnswerOverrideInput(
    val answerId: String,
    val awardedScore: Double,
    val reviewNote: String? = null
)

@JsonClass(generateAdapter = true)
data class ReviewStudentSubmissionRequest(
    val action: String, // APPROVE | RETURN | OVERRIDE_GRADE
    val attemptId: String? = null,
    val submissionId: String? = null,
    val awardedScore: Double? = null,
    val maxScore: Double? = null,
    val feedback: String? = null,
    val reason: String? = null,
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

// ==================== ANALYTICS & REPORTS MODELS ====================

@JsonClass(generateAdapter = true)
data class GradingThresholdsModel(
    val id: String = "policy_default",
    val name: String = "معيار التقييم المعتمد",
    val excellentMin: Double = 90.0,
    val veryGoodMin: Double = 80.0,
    val goodMin: Double = 65.0,
    val passMin: Double = 50.0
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
    val averagePercentage: Double? = null,
    val lessonCompletionRate: Double? = null
)

@JsonClass(generateAdapter = true)
data class GradeDistributionBucket(
    val tier: String,
    val label: String,
    val count: Int = 0,
    val studentIds: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class StudentCohortItem(
    val studentId: String,
    val fullName: String,
    val groupId: String,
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
    val submittedCount: Int = 0,
    val expectedDenominator: Int = 0,
    val averagePercentage: Double? = null
)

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

// ==================== LESSON PROGRESS & PUSH TOKEN MODELS ====================

@JsonClass(generateAdapter = true)
data class LessonProgressRequest(
    val viewedPagesCount: Int = 0,
    val totalPagesCount: Int = 1,
    val progressPercent: Double? = null,
    val markCompleted: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ContentProgressItem(
    val contentId: String,
    val studentId: String = "",
    val groupId: String = "",
    val progressPercent: Double = 0.0,
    val viewedPagesCount: Int = 0,
    val totalPagesCount: Int = 1,
    val isCompleted: Boolean = false,
    val updatedAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class LessonProgressResponse(
    val success: Boolean = true,
    val progress: ContentProgressItem? = null
)

@JsonClass(generateAdapter = true)
data class MyContentProgressResponse(
    val success: Boolean = true,
    val items: List<ContentProgressItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class RegisterPushTokenRequest(
    val pushToken: String? = null,
    val appVersion: String? = null
)

@JsonClass(generateAdapter = true)
data class RegisterPushTokenResponse(
    val success: Boolean = true,
    val registered: Boolean = false,
    val remotePushProvisioned: Boolean = false,
    val message: String? = null
)
