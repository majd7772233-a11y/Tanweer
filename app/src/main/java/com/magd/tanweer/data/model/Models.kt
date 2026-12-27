package com.magd.tanweer.data.model

import com.magd.tanweer.R
import com.magd.tanweer.util.AppLocaleManager
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class User(
    val id: String,
    val fullName: String,
    val phoneNumber: String,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val role: String = "MEMBER",
    val defaultGroupId: String = "",
    val gradeName: String = "",
    val stats: UserStats? = null
)

@JsonClass(generateAdapter = true)
data class UserStats(
    val lessonsCount: Int = 0,
    val homeworksCount: Int = 0,
    val issuesCount: Int = 0,
    val photosCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class AuthResponse(
    val success: Boolean,
    val token: String? = null,
    val recoveryCode: String? = null,
    val user: User? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class ApiError(
    val code: String,
    val message: String
)

@JsonClass(generateAdapter = true)
data class UpdateStudentStatusRequest(
    val status: String
)

data class GradeInfo(
    val id: Int,
    val name: String,
    val allowedSections: List<String>
)

@JsonClass(generateAdapter = true)
data class SubjectItem(
    val id: String,
    val name: String,
    val icon: String,
    val colorHex: String
)

object SchoolHierarchy {
    val grades: List<GradeInfo>
        get() = listOf(
            GradeInfo(7, getGradeName(7), listOf("A")),
            GradeInfo(8, getGradeName(8), listOf("A", "B")),
            GradeInfo(9, getGradeName(9), listOf("A", "B")),
            GradeInfo(10, getGradeName(10), listOf("A", "B", "C", "D")),
            GradeInfo(11, getGradeName(11), listOf("A", "B", "C", "D")),
            GradeInfo(12, getGradeName(12), listOf("A", "B", "C"))
        )

    val curriculumGradeIds: List<Int> = (0..12).toList()

    fun getSectionArabicName(sectionCode: String): String {
        return when (sectionCode.uppercase()) {
            "A" -> AppLocaleManager.str(R.string.school_section_a, "أ")
            "B" -> AppLocaleManager.str(R.string.school_section_b, "ب")
            "C" -> AppLocaleManager.str(R.string.school_section_c, "ج")
            "D" -> AppLocaleManager.str(R.string.school_section_d, "د")
            else -> sectionCode
        }
    }

    fun getGradeName(gradeId: Int): String {
        return when (gradeId) {
            0 -> AppLocaleManager.str(R.string.school_grade_0, "رياض الأطفال")
            1 -> AppLocaleManager.str(R.string.school_grade_1, "الصف الأول")
            2 -> AppLocaleManager.str(R.string.school_grade_2, "الصف الثاني")
            3 -> AppLocaleManager.str(R.string.school_grade_3, "الصف الثالث")
            4 -> AppLocaleManager.str(R.string.school_grade_4, "الصف الرابع")
            5 -> AppLocaleManager.str(R.string.school_grade_5, "الصف الخامس")
            6 -> AppLocaleManager.str(R.string.school_grade_6, "الصف السادس")
            7 -> AppLocaleManager.str(R.string.school_grade_7, "الصف السابع")
            8 -> AppLocaleManager.str(R.string.school_grade_8, "الصف الثامن")
            9 -> AppLocaleManager.str(R.string.school_grade_9, "الصف التاسع")
            10 -> AppLocaleManager.str(R.string.school_grade_10, "الأول الثانوي")
            11 -> AppLocaleManager.str(R.string.school_grade_11, "الثاني الثانوي")
            12 -> AppLocaleManager.str(R.string.school_grade_12, "الثالث الثانوي")
            else -> AppLocaleManager.str(R.string.school_grade_generic, "الصف %1\$d", gradeId)
        }
    }

    // Official subject mappings per grade requirement
    private fun subjectsGrades7to9(): List<SubjectItem> = listOf(
        SubjectItem("quran", AppLocaleManager.str(R.string.school_subject_quran, "القرآن الكريم"), "✨", "#1DE9B6"),
        SubjectItem("islamic", AppLocaleManager.str(R.string.school_subject_islamic, "التربية الإسلامية"), "🕌", "#00B0FF"),
        SubjectItem("arabic", AppLocaleManager.str(R.string.school_subject_arabic, "اللغة العربية"), "📖", "#FFB300"),
        SubjectItem("english", AppLocaleManager.str(R.string.school_subject_english, "اللغة الإنجليزية"), "🇬🇧", "#2979FF"),
        SubjectItem("math", AppLocaleManager.str(R.string.school_subject_math, "الرياضيات"), "📐", "#00E5FF"),
        SubjectItem("science", AppLocaleManager.str(R.string.school_subject_science, "العلوم"), "🔬", "#69F0AE"),
        SubjectItem("social", AppLocaleManager.str(R.string.school_subject_social, "الاجتماعيات"), "🌍", "#FF9100")
    )

    private fun subjectsGrade10(): List<SubjectItem> = listOf(
        SubjectItem("quran", AppLocaleManager.str(R.string.school_subject_quran, "القرآن الكريم"), "✨", "#1DE9B6"),
        SubjectItem("islamic", AppLocaleManager.str(R.string.school_subject_islamic, "التربية الإسلامية"), "🕌", "#00B0FF"),
        SubjectItem("arabic", AppLocaleManager.str(R.string.school_subject_arabic, "اللغة العربية"), "📖", "#FFB300"),
        SubjectItem("english", AppLocaleManager.str(R.string.school_subject_english, "اللغة الإنجليزية"), "🇬🇧", "#2979FF"),
        SubjectItem("math", AppLocaleManager.str(R.string.school_subject_math, "الرياضيات"), "📐", "#00E5FF"),
        SubjectItem("chemistry", AppLocaleManager.str(R.string.school_subject_chemistry, "الكيمياء"), "🧪", "#00E676"),
        SubjectItem("physics", AppLocaleManager.str(R.string.school_subject_physics, "الفيزياء"), "⚡", "#7C4DFF"),
        SubjectItem("biology", AppLocaleManager.str(R.string.school_subject_biology, "الأحياء"), "🧬", "#69F0AE"),
        SubjectItem("geography", AppLocaleManager.str(R.string.school_subject_geography, "الجغرافيا"), "🧭", "#FFAB00"),
        SubjectItem("history", AppLocaleManager.str(R.string.school_subject_history, "التاريخ"), "🏛️", "#FF6D00"),
        SubjectItem("civics", AppLocaleManager.str(R.string.school_subject_civics, "التربية الوطنية"), "🇾🇪", "#E040FB")
    )

    private fun subjectsGrades11and12(): List<SubjectItem> = listOf(
        SubjectItem("quran", AppLocaleManager.str(R.string.school_subject_quran, "القرآن الكريم"), "✨", "#1DE9B6"),
        SubjectItem("islamic", AppLocaleManager.str(R.string.school_subject_islamic, "التربية الإسلامية"), "🕌", "#00B0FF"),
        SubjectItem("arabic", AppLocaleManager.str(R.string.school_subject_arabic, "اللغة العربية"), "📖", "#FFB300"),
        SubjectItem("english", AppLocaleManager.str(R.string.school_subject_english, "اللغة الإنجليزية"), "🇬🇧", "#2979FF"),
        SubjectItem("math", AppLocaleManager.str(R.string.school_subject_math, "الرياضيات"), "📐", "#00E5FF"),
        SubjectItem("chemistry", AppLocaleManager.str(R.string.school_subject_chemistry, "الكيمياء"), "🧪", "#00E676"),
        SubjectItem("physics", AppLocaleManager.str(R.string.school_subject_physics, "الفيزياء"), "⚡", "#7C4DFF"),
        SubjectItem("biology", AppLocaleManager.str(R.string.school_subject_biology, "الأحياء"), "🧬", "#69F0AE"),
        SubjectItem("geography", AppLocaleManager.str(R.string.school_subject_geography, "الجغرافيا"), "🧭", "#FFAB00"),
        SubjectItem("history", AppLocaleManager.str(R.string.school_subject_history, "التاريخ"), "🏛️", "#FF6D00"),
        SubjectItem("civics", AppLocaleManager.str(R.string.school_subject_civics, "التربية الوطنية"), "🇾🇪", "#E040FB"),
        SubjectItem("computer", AppLocaleManager.str(R.string.school_subject_computer, "الحاسوب وتكنولوجيا المعلومات"), "💻", "#00B0FF")
    )

    fun getSubjectsForGrade(gradeId: Int): List<SubjectItem> {
        return when (gradeId) {
            7, 8, 9 -> subjectsGrades7to9()
            10 -> subjectsGrade10()
            11, 12 -> subjectsGrades11and12()
            else -> subjectsGrades11and12()
        }
    }
}

// Global default list for search/filter fallbacks
val DefaultSubjects: List<SubjectItem>
    get() = SchoolHierarchy.getSubjectsForGrade(11)

@JsonClass(generateAdapter = true)
data class GroupItem(
    val id: String,
    val name: String,
    val type: String, // 'CLASS', 'SHARED', 'OPTIONAL'
    val description: String? = null,
    val icon: String? = null,
    val role: String = "MEMBER",
    val memberCount: Int = 1,
    val visibility: String = "PUBLIC",
    val chatPolicy: String = "MEMBERS",
    val membershipStatus: String? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleSlot(
    val id: String,
    val dayOfWeek: Int, // 0 = Sunday, 1 = Monday, 2 = Tuesday, 3 = Wednesday, 4 = Thursday
    val slotOrder: Int, // 1 to 6
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val syncStatus: String = "SYNCED"
)

@JsonClass(generateAdapter = true)
data class ScheduleVersionItem(
    val id: String,
    val versionNumber: Int = 1,
    val validFrom: String = "",
    val validUntil: String? = null,
    val createdBy: String? = null,
    val createdAt: Long = 0L,
    val creatorName: String? = null,
    val creatorRole: String? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleMeta(
    val isInitialSetup: Boolean = false,
    val canEditDirectly: Boolean = false,
    val canPropose: Boolean = true,
    val pendingProposalsCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ScheduleResponse(
    val success: Boolean = true,
    val version: ScheduleVersionItem? = null,
    val slots: List<ScheduleSlot> = emptyList(),
    val meta: ScheduleMeta? = null
)

@JsonClass(generateAdapter = true)
data class ScheduleProposalItem(
    val id: String,
    val groupId: String,
    val proposedBy: String,
    val proposerName: String = AppLocaleManager.str(R.string.model_default_proposer_name, "طالب في الشعبة"),
    val proposerRole: String = "STUDENT",
    val dayOfWeek: Int,
    val slotOrder: Int,
    val oldSubjectId: String? = null,
    val oldSubjectName: String? = null,
    val newSubjectId: String,
    val newSubjectName: String? = null,
    val newSubjectIcon: String = "📚",
    val reason: String,
    val status: String = "PENDING", // PENDING, ACCEPTED, REJECTED, EXPIRED, CONFLICTED, REVIEW_REQUIRED
    val votesFor: Int = 0,
    val votesAgainst: Int = 0,
    val totalEligibleVoters: Int = 1,
    val thresholdPercent: Int = 60,
    val requiredVotes: Int = 1,
    val myVote: String? = null, // "FOR", "AGAINST", null
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class ScheduleProposalsResponse(
    val success: Boolean = true,
    val canReviewProposals: Boolean = false,
    val proposals: List<ScheduleProposalItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ScheduleVersionsResponse(
    val success: Boolean = true,
    val versions: List<ScheduleVersionItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GroupMemberItem(
    val userId: String,
    val fullName: String,
    val phoneNumber: String? = null,
    val memberRole: String = "STUDENT",
    val globalRole: String = "STUDENT",
    val status: String = "ACTIVE", // ACTIVE, PENDING, BANNED
    val joinedAt: Long = 0L,
    val gradeId: Int = 0,
    val sectionId: String = "",
    val requestReason: String? = null
)

@JsonClass(generateAdapter = true)
data class JoinGroupBody(
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class CreateGroupRequest(
    val name: String,
    val description: String? = null,
    val icon: String? = "👥",
    val visibility: String = "PUBLIC",
    val chatPolicy: String = "MEMBERS"
)

@JsonClass(generateAdapter = true)
data class UpdateGroupMetadataRequest(
    val name: String,
    val description: String,
    val icon: String
)

@JsonClass(generateAdapter = true)
data class GroupMembersResponse(
    val success: Boolean = true,
    val canManageMembers: Boolean = false,
    val members: List<GroupMemberItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BatchScheduleRequest(
    val slots: List<ScheduleSlot>,
    val validFrom: String? = null
)

@JsonClass(generateAdapter = true)
data class VoteProposalRequest(
    val voteType: String = "FOR" // "FOR" or "AGAINST"
)

@JsonClass(generateAdapter = true)
data class UpdateMemberRoleRequest(
    val newRole: String
)

@JsonClass(generateAdapter = true)
data class ContentCorrectionItem(
    val id: String,
    val contentId: String,
    val groupId: String,
    val userId: String,
    val authorName: String? = null,
    val fieldName: String,
    val originalValue: String? = null,
    val proposedValue: String,
    val reason: String,
    val status: String = "PENDING", // PENDING, APPROVED, REJECTED, APPLIED
    val contentTitle: String? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class GroupCorrectionsResponse(
    val success: Boolean = true,
    val corrections: List<ContentCorrectionItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CommunityDecisionItem(
    val id: String,
    val groupId: String,
    val requestType: String, // DELETION, CORRECTION, SCHEDULE, VERIFICATION
    val targetId: String,
    val title: String,
    val description: String? = null,
    val requestedBy: String,
    val requesterName: String = AppLocaleManager.str(R.string.model_default_requester_name, "عضو في الشعبة"),
    val totalEligibleVoters: Int = 1,
    val thresholdPercent: Int = 50,
    val votesFor: Int = 0,
    val votesAgainst: Int = 0,
    val status: String = "PENDING", // PENDING, APPROVED, REJECTED, APPLIED, EXPIRED, REVIEW_REQUIRED
    val myVote: Int? = null, // 1 = For, 0 = Against
    val expiresAt: Long? = null,
    val createdAt: Long = 0L
)

@JsonClass(generateAdapter = true)
data class CommunityDecisionsResponse(
    val success: Boolean = true,
    val decisions: List<CommunityDecisionItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class VoteDecisionRequest(
    val voteChoice: Int // 1 = For, 0 = Against
)

@JsonClass(generateAdapter = true)
data class TeacherDashboardResponse(
    val success: Boolean = true,
    val teacher: TeacherInfo? = null,
    val stats: TeacherStats? = null,
    val recentHomeworks: List<HomeworkItem> = emptyList(),
    val recentExams: List<ExamItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class TeacherInfo(
    val fullName: String,
    val phoneNumber: String,
    val role: String,
    val verified: Boolean = true
)

@JsonClass(generateAdapter = true)
data class TeacherStats(
    val officialHomeworksCount: Int = 0,
    val officialExamsCount: Int = 0,
    val teacherAnswersCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ModeratorDashboardResponse(
    val success: Boolean = true,
    val groupId: String = "",
    val stats: ModeratorStats? = null,
    val pendingCorrections: List<ContentCorrectionItem> = emptyList(),
    val pendingProposals: List<ScheduleProposalItem> = emptyList(),
    val pendingDecisions: List<CommunityDecisionItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ModeratorStats(
    val pendingCorrectionsCount: Int = 0,
    val pendingProposalsCount: Int = 0,
    val pendingDecisionsCount: Int = 0,
    val totalMembers: Int = 0
)

@JsonClass(generateAdapter = true)
data class AppNotification(
    val id: String,
    val type: String,
    val title: String,
    val body: String,
    val createdAt: Long = 0L,
    val readAt: Long? = null,
    val archivedAt: Long? = null,
    val relatedId: String? = null,
    val groupId: String? = null,
    val recoveryCode: String? = null
)

@JsonClass(generateAdapter = true)
data class NotificationsResponse(
    val success: Boolean = true,
    val notifications: List<AppNotification> = emptyList()
)

@JsonClass(generateAdapter = true)
data class NotificationMutationResponse(
    val success: Boolean = false,
    val notificationId: String? = null,
    val readAt: Long? = null,
    val archivedAt: Long? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class RecoveryCodeResponse(
    val success: Boolean = false,
    val recoveryCode: String? = null,
    val message: String? = null,
    val error: ApiError? = null
)

@JsonClass(generateAdapter = true)
data class AdminDashboardResponse(
    val success: Boolean = false,
    val school: SchoolAdminInfo? = null,
    val stats: SchoolStats? = null,
    val teachers: List<UserBrief> = emptyList(),
    val moderators: List<UserBrief> = emptyList(),
    val students: List<UserBrief> = emptyList(),
    val admins: List<UserBrief> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SchoolAdminInfo(
    val name: String,
    val adminName: String,
    val adminPhone: String
)

@JsonClass(generateAdapter = true)
data class SchoolStats(
    val totalUsers: Int = 0,
    val totalStudents: Int = 0,
    val totalTeachers: Int = 0,
    val totalModerators: Int = 0,
    val totalAdmins: Int = 0,
    val totalDisabledUsers: Int = 0,
    val totalGroups: Int = 0,
    val totalActiveMemberships: Int = 0,
    val totalLessons: Int = 0,
    val totalHomeworks: Int = 0,
    val totalExams: Int = 0,
    val totalEvents: Int = 0,
    val totalAnnouncements: Int = 0,
    val totalIssues: Int = 0,
    val totalMedia: Int = 0,
    val totalMediaBytes: Long = 0L
)

@JsonClass(generateAdapter = true)
data class UserBrief(
    val id: String,
    val full_name: String,
    val phone_number: String,
    val role: String,
    val grade_id: Int = 0,
    val section_id: String = "",
    val active_group_count: Int = 0,
    val status: String = "ACTIVE",
    val last_seen: Long? = null,
    val created_at: Long? = null
)

@JsonClass(generateAdapter = true)
data class ContentItem(
    val id: String,
    val groupId: String,
    val studyDate: String,
    val subjectId: String,
    val type: String = "LESSON", // 'LESSON', 'SUMMARY', 'NOTE', 'FILE'
    val title: String,
    val description: String? = null,
    val createdBy: String = "",
    val authorName: String,
    val authorGradeSection: String,
    val viewsCount: Int = 0,
    val usefulCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val subjectName: String = "",
    val subjectIcon: String = "📚",
    val colorHex: String = "#00E5FF",
    val media: List<MediaItem> = emptyList(),
    val syncStatus: String = "SYNCED" // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED'
)

@JsonClass(generateAdapter = true)
data class MediaItem(
    val id: String,
    val pageOrder: Int = 1,
    val url: String,
    val mimeType: String = "image/jpeg",
    val fileSize: Int = 0,
    val checksum: String? = null
)

@JsonClass(generateAdapter = true)
data class HomeworkItem(
    val id: String,
    val groupId: String,
    val studyDate: String,
    val dueDate: String,
    val subjectId: String,
    val title: String,
    val details: String? = null,
    val pageNumbers: String? = null,
    val questionNumbers: String? = null,
    val taskType: String = "HOMEWORK", // 'HOMEWORK', 'TASK'
    val subjectName: String = "",
    val subjectIcon: String = "📝",
    val colorHex: String = "#00E5FF",
    val mediaUrls: List<String> = emptyList(),
    val isCompleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "SYNCED", // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED'
    val isOfficial: Boolean = false,
    val createdBy: String = ""
)

@JsonClass(generateAdapter = true)
data class ExamItem(
    val id: String,
    val groupId: String,
    val examDate: String,
    val subjectId: String,
    val title: String,
    val requiredChapters: String? = null,
    val notes: String? = null,
    val subjectName: String = "",
    val subjectIcon: String = "🔴",
    val colorHex: String = "#FF3366",
    val isCompleted: Boolean = false,
    val examType: String = "MONTHLY",
    val syncStatus: String = "SYNCED", // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED'
    val isOfficial: Boolean = false,
    val createdBy: String = ""
)

@JsonClass(generateAdapter = true)
data class SchoolEventItem(
    val id: String,
    val groupId: String,
    val eventDate: String,
    val timeStr: String? = null,
    val title: String,
    val description: String? = null,
    val category: String = "ACTIVITY", // 'ACTIVITY', 'COMPETITION', 'TRIP', 'ANNOUNCEMENT', 'HOLIDAY'
    val location: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val createdBy: String = "",
    val syncStatus: String = "SYNCED", // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED'
    val sourceName: String? = null,
    val isOfficial: Boolean = false
)

@JsonClass(generateAdapter = true)
data class IssueItem(
    val id: String,
    val groupId: String,
    val subjectId: String? = null,
    val homeworkId: String? = null,
    val examId: String? = null,
    val title: String,
    val description: String? = null,
    val status: String = "OPEN", // 'OPEN', 'IN_DISCUSSION', 'SOLVED', 'CLOSED'
    val bestCommentId: String? = null,
    val authorName: String,
    val createdByUserId: String = "",
    val subjectName: String? = null,
    val subjectIcon: String? = null,
    val commentsCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "SYNCED" // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED', 'DELETE_PENDING', 'DELETE_REJECTED'
)

@JsonClass(generateAdapter = true)
data class IssueCommentItem(
    val id: String,
    val issueId: String,
    val userId: String,
    val authorName: String,
    val comment: String,
    val isBestAnswer: Boolean = false,
    val isTeacherAnswer: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "SYNCED" // 'SYNCED', 'SYNCING', 'LOCAL', 'FAILED'
)

@JsonClass(generateAdapter = true)
data class BookItem(
    val id: String,
    val gradeId: Int,
    val subjectId: String,
    val title: String,
    val edition: String? = null,
    val fileSizeMb: Double = 0.0,
    val fileUrl: String = "",
    val thumbnailUrl: String? = null,
    val subjectName: String = "",
    val subjectIcon: String = "📕",
    val bookFamilyId: String = "",
    val editionId: String = "",
    val editionLabel: String = "",
    val publicationYear: Int? = null,
    val curriculumYear: String? = null,
    val track: String = "GENERAL",
    val partNumber: Int? = null,
    val bookType: String = "STUDENT",
    val language: String = "ar",
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    val pageCount: Int = 0,
    val originalFileName: String? = null,
    val originalTitle: String = "",
    val sourceName: String? = null,
    val releaseTag: String? = null,
    val reviewStatus: String = "CONFIRMED",
    val reviewReason: String? = null,
    val needsReview: Boolean = false,
    val isDefaultEdition: Boolean = true,
    val supersededByEditionId: String? = null,
    val availableEditionsCount: Int = 1,
    val hasNewerEdition: Boolean = false,
    val readingProgressPercent: Int = 0,
    val isFavorite: Boolean = false,
    val isPinnedOffline: Boolean = false,
    val isDownloadedOffline: Boolean = false,
    val lastOpenedAt: Long = 0L,
    val curriculumId: String = "yemen-national-curriculum",
    val curriculumName: String = "المنهج اليمني",
    val volumeKind: String? = null,
    val containsParts: List<Int> = emptyList(),
    val ageRangeYears: String? = null,
    val sourceNote: String? = null,
    val partDetectionNote: String? = null,
    val anomalyTreatment: String? = null,
    val alternateEditionDownloaded: Boolean = false,
    val anyFamilyEditionDownloaded: Boolean = false,
    val alternateDownloadedEditionId: String? = null,
    val alternateDownloadedEditionLabel: String? = null,
    val availableEditionYears: List<Int> = emptyList()
)

// GitHub auto-generated catalog.json models for tanweer-books
@JsonClass(generateAdapter = true)
data class BooksCatalogResponse(
    val version: Int = 1,
    val generated_at: String? = null,
    val total_books: Int = 0,
    val books: List<CatalogBookItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CatalogBookItem(
    val id: String,
    val grade_id: Int = 0,
    val subject_id: String = "",
    val subject_name: String = "",
    val subject_icon: String = "📕",
    val title: String = "",
    val edition: String? = null,
    val part_number: Int? = null,
    val asset_name: String? = null,
    val size_bytes: Long = 0L,
    val size_mb: Double = 0.0,
    val download_url: String = "",
    val updated_at: String? = null
)

// GitHub Releases models for tanweer-books
@JsonClass(generateAdapter = true)
data class GitHubRelease(
    val id: Long = 0,
    val tag_name: String? = null,
    val name: String? = null,
    val body: String? = null,
    val published_at: String? = null,
    val created_at: String? = null,
    val html_url: String? = null,
    val assets: List<GitHubReleaseAsset> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GitHubReleaseAsset(
    val id: Long = 0,
    val name: String = "",
    val size: Long = 0,
    val browser_download_url: String = "",
    val updated_at: String? = null
)

// Parser for filename pattern: المادة-الصف-الجزء.pdf (e.g. Arabic-9-1.pdf, Geography-10.pdf, Chemistryactivities-10.pdf)
object BookParser {
    fun parseAsset(asset: GitHubReleaseAsset): BookItem? {
        val rawName = asset.name.trim()
        if (!rawName.endsWith(".pdf", ignoreCase = true)) return null

        val baseName = rawName.substringBeforeLast(".pdf")
        val parts = baseName.split("-", "_")
        if (parts.isEmpty()) return null

        val subjectPart = parts[0].trim().lowercase()
        val gradePart = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return null
        val partNumber = parts.getOrNull(2)?.trim()?.toIntOrNull()

        val (subjectId, subjectName, subjectIcon) = mapSubject(subjectPart)
        val partAr = when {
            subjectPart.contains("activities") -> AppLocaleManager.str(R.string.book_part_activities, "كتاب الأنشطة والتجارب العملية")
            subjectPart.contains("pupil") || subjectPart.contains("pubil") -> AppLocaleManager.str(R.string.book_part_pupil, "كتاب الطالب (Pupils Book)")
            subjectPart.contains("work") -> AppLocaleManager.str(R.string.book_part_workbook, "كتاب التدريبات (Workbook)")
            partNumber == null -> AppLocaleManager.str(R.string.book_part_full, "كتاب المنهج الكامل")
            partNumber == 1 -> AppLocaleManager.str(R.string.book_part_1, "الجزء الأول")
            partNumber == 2 -> AppLocaleManager.str(R.string.book_part_2, "الجزء الثاني")
            partNumber == 3 -> AppLocaleManager.str(R.string.book_part_3, "الجزء الثالث")
            else -> AppLocaleManager.str(R.string.book_part_numbered, "الجزء %1\$d", partNumber)
        }

        SchoolHierarchy.getGradeName(gradePart)
        val title = AppLocaleManager.str(R.string.book_title_pattern, "كتاب %1\$s (%2\$s)", subjectName, partAr)
        val sizeMb = Math.round((asset.size.toDouble() / (1024.0 * 1024.0)) * 10.0) / 10.0
        val canonicalId = com.magd.tanweer.util.BookCatalogResolver.getCanonicalBookId(gradePart, subjectId, partNumber)

        return BookItem(
            id = canonicalId,
            gradeId = gradePart,
            subjectId = subjectId,
            title = title,
            edition = AppLocaleManager.str(R.string.book_official_edition, "إصدار رسمي - تنوير"),
            fileSizeMb = sizeMb,
            fileUrl = asset.browser_download_url,
            thumbnailUrl = null,
            subjectName = subjectName,
            subjectIcon = subjectIcon
        )
    }

    private fun mapSubject(sub: String): Triple<String, String, String> {
        val s = sub.lowercase()
        return when {
            s.contains("neighborhoodsactivities") -> Triple("biology_act", AppLocaleManager.str(R.string.book_subject_biology_act, "الأنشطة والتجارب - الأحياء"), "🧬")
            s.contains("neighborhoods") -> Triple("biology", AppLocaleManager.str(R.string.book_subject_biology_full, "الأحياء (علم الأحياء)"), "🧬")
            s.contains("chemistryactivities") -> Triple("chemistry_act", AppLocaleManager.str(R.string.book_subject_chemistry_act, "الأنشطة والتجارب - الكيمياء"), "🧪")
            s.contains("chemistry") -> Triple("chemistry", AppLocaleManager.str(R.string.school_subject_chemistry, "الكيمياء"), "🧪")
            s.contains("physicsactivities") -> Triple("physics_act", AppLocaleManager.str(R.string.book_subject_physics_act, "الأنشطة والتجارب - الفيزياء"), "⚡")
            s.contains("physics") || s.contains("فيز") -> Triple("physics", AppLocaleManager.str(R.string.school_subject_physics, "الفيزياء"), "⚡")
            s.contains("englishpubils") || s.contains("englishpupils") -> Triple("english", AppLocaleManager.str(R.string.book_subject_english_pupil, "اللغة الإنجليزية (كتاب الطالب)"), "🇬🇧")
            s.contains("englishwork") -> Triple("english_work", AppLocaleManager.str(R.string.book_subject_english_work, "اللغة الإنجليزية (كتاب الأنشطة)"), "🇬🇧")
            s.contains("english") || s.contains("إنجليز") || s.contains("انجليز") -> Triple("english", AppLocaleManager.str(R.string.school_subject_english, "اللغة الإنجليزية"), "🇬🇧")
            s.contains("syntax") -> Triple("syntax", AppLocaleManager.str(R.string.book_subject_syntax, "النحو والصرف والقواعد"), "📖")
            s.contains("literature") -> Triple("literature", AppLocaleManager.str(R.string.book_subject_literature, "الأدب والنصوص والبلاغة"), "📖")
            s.contains("reading") -> Triple("reading", AppLocaleManager.str(R.string.book_subject_reading, "القراءة والمطالعة"), "📖")
            s.contains("arabic") || s.contains("عرب") -> Triple("arabic", AppLocaleManager.str(R.string.school_subject_arabic, "اللغة العربية"), "📖")
            s.contains("sirprophet") -> Triple("sirah", AppLocaleManager.str(R.string.book_subject_sirah, "السيرة النبوية الشريفة"), "🕌")
            s.contains("hadith") -> Triple("hadith", AppLocaleManager.str(R.string.book_subject_hadith, "الحديث الشريف وعلومه"), "🕌")
            s.contains("eman") -> Triple("eman", AppLocaleManager.str(R.string.book_subject_eman, "الإيمان والتربية الإيمانية"), "✨")
            s.contains("quran") || s.contains("قرآن") || s.contains("قران") -> Triple("quran", AppLocaleManager.str(R.string.book_subject_quran_recitation, "القرآن الكريم وتلاوته"), "✨")
            s.contains("islam") || s.contains("إسلام") || s.contains("اسلام") -> Triple("islamic", AppLocaleManager.str(R.string.school_subject_islamic, "التربية الإسلامية"), "🕌")
            s.contains("nationaleducation") -> Triple("civics", AppLocaleManager.str(R.string.school_subject_civics, "التربية الوطنية"), "🇾🇪")
            s.contains("ymenisociety") -> Triple("yemen_society", AppLocaleManager.str(R.string.book_subject_yemen_society, "المجتمع اليمني والقضايا المعاصرة"), "🇾🇪")
            s.contains("civic") || s.contains("وطن") -> Triple("civics", AppLocaleManager.str(R.string.school_subject_civics, "التربية الوطنية"), "🇾🇪")
            s.contains("geographic") || s.contains("geography") || s.contains("جغراف") -> Triple("geography", AppLocaleManager.str(R.string.school_subject_geography, "الجغرافيا"), "🧭")
            s.contains("history") || s.contains("تاريخ") -> Triple("history", AppLocaleManager.str(R.string.school_subject_history, "التاريخ"), "🏛️")
            s.contains("math") || s.contains("رياض") -> Triple("math", AppLocaleManager.str(R.string.school_subject_math, "الرياضيات"), "📐")
            s.contains("science") || s.contains("علوم") -> Triple("science", AppLocaleManager.str(R.string.school_subject_science, "العلوم"), "🔬")
            s.contains("computer") || s.contains("حاس") -> Triple("computer", AppLocaleManager.str(R.string.school_subject_computer, "الحاسوب وتكنولوجيا المعلومات"), "💻")
            s.contains("bio") || s.contains("أحياء") || s.contains("احياء") -> Triple("biology", AppLocaleManager.str(R.string.school_subject_biology, "الأحياء"), "🧬")
            else -> Triple(sub, sub.replaceFirstChar { it.uppercase() }, "📕")
        }
    }
}

@JsonClass(generateAdapter = true)
data class DeletionRequestItem(
    val id: String,
    val contentId: String,
    val requestedBy: String,
    val reason: String,
    val totalEligibleVoters: Int,
    val votesInFavor: Int,
    val votesAgainst: Int,
    val status: String,
    val createdAt: Long
)

@JsonClass(generateAdapter = true)
data class ChatReactionItem(
    val emoji: String,
    val count: Int = 0,
    val reactedByMe: Boolean = false
)

@JsonClass(generateAdapter = true)
data class ChatMessageItem(
    val id: String,
    val groupId: String,
    val senderId: String,
    val senderName: String,
    val senderGradeSection: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isMe: Boolean = false,
    val status: String = "SENT_TO_SERVER",
    val replyToMessageId: String? = null,
    val topicId: String? = null,
    val messageType: String = "USER",
    val systemEventType: String? = null,
    val systemEventPayload: String? = null,
    val editedAt: Long? = null,
    val deletedAt: Long? = null,
    val recipientCount: Int = 0,
    val deliveredCount: Int = 0,
    val readCount: Int = 0,
    val readReceiptEligibleCount: Int = 0,
    val reactions: List<ChatReactionItem> = emptyList(),
    val isPinned: Boolean = false,
    val pinnedAt: Long? = null,
    val attachmentId: String? = null,
    val attachmentFileName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentFileSize: Long? = null,
    val attachmentDurationMs: Long? = null
)

@JsonClass(generateAdapter = true)
data class GroupChatTopicItem(
    val id: String,
    val groupId: String,
    val rootMessageId: String,
    val title: String,
    val createdBy: String,
    val createdAt: Long = 0L,
    val lastActivityAt: Long = 0L,
    val closedAt: Long? = null,
    val messageCount: Int = 0,
    val rootSenderName: String = "",
    val rootText: String = ""
)

@JsonClass(generateAdapter = true)
data class GroupChatTopicsResponse(
    val success: Boolean = false,
    val topics: List<GroupChatTopicItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateGroupChatTopicRequest(val title: String, val rootMessageId: String)

@JsonClass(generateAdapter = true)
data class CreateGroupChatTopicResponse(
    val success: Boolean = false,
    val topic: GroupChatTopicItem? = null
)

@JsonClass(generateAdapter = true)
data class GroupChatTopicMessagesResponse(
    val success: Boolean = false,
    val topic: GroupChatTopicItem? = null,
    val messages: List<ChatMessageItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GroupChatPollVoterItem(
    val userId: String,
    val fullName: String
)

@JsonClass(generateAdapter = true)
data class GroupChatPollOptionItem(
    val id: String,
    val text: String,
    val position: Int = 0,
    val voteCount: Int = 0,
    val votedByMe: Boolean = false,
    val voters: List<GroupChatPollVoterItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GroupChatPollItem(
    val id: String,
    val groupId: String,
    val messageId: String,
    val question: String,
    val allowMultiple: Boolean = false,
    val hideVoters: Boolean = false,
    val closesAt: Long? = null,
    val closedAt: Long? = null,
    val createdBy: String,
    val createdAt: Long = 0L,
    val senderName: String = "",
    val isClosed: Boolean = false,
    val totalVotes: Int = 0,
    val options: List<GroupChatPollOptionItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GroupChatPollsResponse(
    val success: Boolean = false,
    val polls: List<GroupChatPollItem> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateGroupChatPollRequest(
    val question: String,
    val options: List<String>,
    val allowMultiple: Boolean = false,
    val hideVoters: Boolean = false,
    val closesAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class CreateGroupChatPollResponse(
    val success: Boolean = false,
    val pollId: String? = null,
    val message: ChatMessageItem? = null
)

@JsonClass(generateAdapter = true)
data class VoteGroupChatPollRequest(val optionIds: List<String>)

@JsonClass(generateAdapter = true)
data class DailyPlanItem(
    val id: String,
    val userId: String,
    val homeworkId: String?,
    val title: String,
    val subjectName: String?,
    val planDate: String,
    val isCompleted: Boolean,
    val createdAt: Long = System.currentTimeMillis()
)

enum class PublicationState {
    SYNCED,
    PENDING,
    FAILED
}

data class PublicationResult(
    val id: String,
    val state: PublicationState,
    val message: String,
    val isOfficial: Boolean = false
) {
    val isSynced: Boolean get() = state == PublicationState.SYNCED
    val isPending: Boolean get() = state == PublicationState.PENDING
}

data class ComprehensiveSyncReport(
    val succeededSections: List<String>,
    val failedSections: List<Pair<String, String>>,
    val offlineSections: List<String>,
    val pendingOutboxCount: Int,
    val processedOutboxCount: Int = 0,
    val outboxError: String? = null,
    val isAllSucceeded: Boolean,
    val summaryMessage: String
)
