package com.magd.tanweer.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.magd.tanweer.R
import com.magd.tanweer.util.AppLocaleManager

@Entity(tableName = "cached_user")
data class UserEntity(
    @PrimaryKey val id: String,
    val fullName: String,
    val phoneNumber: String,
    val gradeId: Int? = null,
    val sectionId: String? = null,
    val role: String,
    val defaultGroupId: String = "",
    val token: String,
    val lessonsCount: Int = 0,
    val homeworksCount: Int = 0,
    val issuesCount: Int = 0,
    val photosCount: Int = 0
)

@Entity(tableName = "cached_groups")
data class GroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String,
    val description: String?,
    val icon: String?,
    val role: String,
    val memberCount: Int,
    val isDiscoverable: Boolean = false,
    val isOfficial: Boolean = false,
    val visibility: String = "PUBLIC",
    val chatPolicy: String = "MEMBERS"
)

@Entity(tableName = "cached_schedule_slots")
data class ScheduleSlotEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val dayOfWeek: Int,
    val slotOrder: Int,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String?,
    val startTime: String?,
    val endTime: String?,
    val syncStatus: String = "SYNCED"
)

@Entity(tableName = "cached_contents")
data class ContentEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val studyDate: String,
    val subjectId: String,
    val type: String,
    val title: String,
    val description: String?,
    val createdBy: String = "",
    val authorName: String,
    val authorGradeSection: String,
    val viewsCount: Int,
    val usefulCount: Int,
    val createdAt: Long,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String,
    val mediaUrlsJson: String = "[]",
    val syncStatus: String = "SYNCED"
)

@Entity(tableName = "cached_homeworks")
data class HomeworkEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val studyDate: String,
    val dueDate: String,
    val subjectId: String,
    val title: String,
    val details: String?,
    val pageNumbers: String?,
    val questionNumbers: String?,
    val taskType: String,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String,
    val mediaUrlsJson: String = "[]",
    val createdAt: Long,
    val syncStatus: String = "SYNCED",
    val isOfficial: Boolean = false,
    @ColumnInfo(defaultValue = "''")
    val createdBy: String = ""
)

@Entity(tableName = "cached_homework_completions", primaryKeys = ["homeworkId", "userId"])
data class HomeworkCompletionEntity(
    val homeworkId: String,
    val userId: String,
    val completedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cached_daily_plan")
data class DailyPlanEntity(
    @PrimaryKey val id: String,
    val userId: String,
    val homeworkId: String?,
    val title: String,
    val subjectName: String?,
    val planDate: String, // YYYY-MM-DD
    val isCompleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cached_exams")
data class ExamEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val examDate: String,
    val subjectId: String,
    val title: String,
    val requiredChapters: String?,
    val notes: String?,
    val subjectName: String,
    val subjectIcon: String,
    val colorHex: String,
    val isCompleted: Boolean = false,
    val examType: String = "MONTHLY",
    val syncStatus: String = "SYNCED",
    val isOfficial: Boolean = false,
    @ColumnInfo(defaultValue = "''")
    val createdBy: String = ""
)

@Entity(tableName = "cached_events")
data class EventEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val eventDate: String,
    val timeStr: String?,
    val title: String,
    val description: String?,
    val category: String,
    val location: String?,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "''")
    val createdBy: String = "",
    val syncStatus: String = "SYNCED",
    val sourceName: String? = null,
    val isOfficial: Boolean = false
)

@Entity(tableName = "cached_issues")
data class IssueEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val subjectId: String?,
    val homeworkId: String?,
    val examId: String?,
    val title: String,
    val description: String?,
    val status: String,
    val bestCommentId: String?,
    val authorName: String,
    val subjectName: String?,
    val subjectIcon: String?,
    val commentsCount: Int,
    val createdAt: Long,
    val syncStatus: String = "SYNCED",
    @ColumnInfo(defaultValue = "''")
    val createdByUserId: String = ""
)

@Entity(tableName = "cached_issue_comments")
data class IssueCommentEntity(
    @PrimaryKey val id: String,
    val issueId: String,
    val userId: String,
    val authorName: String,
    val comment: String,
    val isBestAnswer: Boolean = false,
    val isTeacherAnswer: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "SYNCED"
)

@Entity(tableName = "cached_books")
data class BookEntity(
    @PrimaryKey val id: String,
    val gradeId: Int,
    val subjectId: String,
    val title: String,
    val edition: String?,
    val fileSizeMb: Double,
    val fileUrl: String,
    val thumbnailUrl: String?,
    val subjectName: String,
    val subjectIcon: String
)

@Entity(tableName = "chat_drafts", primaryKeys = ["userId", "groupId"])
data class ChatDraftEntity(
    val userId: String,
    val groupId: String,
    val text: String,
    val updatedAt: Long
)
@Entity(tableName = "cached_chat_messages")
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val senderId: String,
    val senderName: String,
    val senderGradeSection: String,
    val text: String,
    val timestamp: Long,
    val status: String = "SENT_TO_SERVER", // "SENDING", "SENT", "FAILED"
    val replyToMessageId: String? = null,
    val messageType: String = "USER",
    val systemEventType: String? = null,
    val systemEventPayload: String? = null,
    val editedAt: Long? = null,
    val deletedAt: Long? = null,
    val recipientCount: Int? = null,
    val deliveredCount: Int? = null,
    val readCount: Int? = null,
    val readReceiptEligibleCount: Int? = null,
    val reactionsJson: String? = null,
    val isPinned: Boolean = false,
    val pinnedAt: Long? = null,
    val attachmentId: String? = null,
    val attachmentFileName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentFileSize: Long? = null,
    val topicId: String? = null,
    val attachmentDurationMs: Long? = null
)

@Entity(tableName = "book_reading_state", primaryKeys = ["userId", "bookId"])
data class BookReadingStateEntity(
    val bookId: String,
    val lastPage: Int = 0,
    val zoom: Float = 1.0f,
    val theme: String = "LIGHT",
    val totalStudySeconds: Long = 0L,
    val uniquePagesCount: Int = 1,
    val lastReadAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'__legacy_unassigned__'")
    val userId: String = LEGACY_UNASSIGNED_USER_ID,
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "book_drawings")
data class BookDrawingEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val pageIndex: Int,
    val strokesJson: String,
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'__legacy_unassigned__'")
    val userId: String = LEGACY_UNASSIGNED_USER_ID,
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "book_bookmarks")
data class BookBookmarkEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val pageIndex: Int,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'__legacy_unassigned__'")
    val userId: String = LEGACY_UNASSIGNED_USER_ID,
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "book_notes")
data class BookNoteEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val pageIndex: Int,
    val noteText: String,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'__legacy_unassigned__'")
    val userId: String = LEGACY_UNASSIGNED_USER_ID,
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "book_vocabulary")
data class BookVocabularyEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val word: String,
    val meaning: String,
    val pageIndex: Int,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'__legacy_unassigned__'")
    val userId: String = LEGACY_UNASSIGNED_USER_ID,
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "book_extracted_pages")
data class BookExtractedPageEntity(
    @PrimaryKey val id: String, // "${editionId}_${pageIndex}"
    val bookId: String,
    val pageIndex: Int,
    val extractedText: String,
    val extractionType: String = "PDFBOX",
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''")
    val editionId: String = ""
)

@Entity(tableName = "cached_sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val key: String,
    val lastSyncedAt: Long,
    val etag: String? = null
)

@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey val id: String,
    val entityType: String, // "CONTENT", "HOMEWORK", "EXAM", "ISSUE", "COMMENT", "CHAT_MESSAGE", "CORRECTION"
    val entityId: String,
    val operation: String, // "CREATE", "UPDATE", "DELETE"
    val payloadJson: String,
    val attempts: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val lastAttemptAt: Long = 0L,
    val error: String? = null,
    val status: String = "PENDING" // "PENDING", "SYNCING", "FAILED", "SYNCED"
)

@Entity(tableName = "correction_requests")
data class CorrectionRequestEntity(
    @PrimaryKey val id: String,
    val contentId: String,
    val groupId: String,
    val fieldName: String,
    val originalValue: String,
    val proposedValue: String,
    val reason: String?,
    val authorName: String,
    val status: String = "PENDING_REVIEW",
    val upvotes: Int = 1,
    val createdAt: Long = System.currentTimeMillis()
)

sealed class ScheduleMutationResult(val message: String) {
    class SavedDirectly(message: String = AppLocaleManager.str(R.string.entity_schedule_saved_directly, "تم حفظ وتثبيت الحصة في الجدول بنجاح ✓")) : ScheduleMutationResult(message)
    class SubmittedAsProposal(message: String = AppLocaleManager.str(R.string.entity_schedule_submitted_proposal, "تم إرسال التعديل كاقتراح بانتظار اعتماد المشرفين/الإدارة 📋")) : ScheduleMutationResult(message)
    class QueuedOffline(message: String = AppLocaleManager.str(R.string.entity_schedule_queued_offline, "تم الحفظ محلياً بانتظار المزامنة مع السيرفر عند توفر الإنترنت ⏳")) : ScheduleMutationResult(message)
}

sealed class HomeworkToggleResult(val isCompleted: Boolean) {
    class SyncedWithServer(isCompleted: Boolean, val message: String = AppLocaleManager.str(R.string.entity_hw_toggle_synced, "تم تأكيد الحالة على السيرفر بنجاح ✓")) : HomeworkToggleResult(isCompleted)
    class QueuedOffline(isCompleted: Boolean, val message: String = AppLocaleManager.str(R.string.entity_hw_toggle_queued, "تم الحفظ محلياً بانتظار الرفع إلى السيرفر 🟡")) : HomeworkToggleResult(isCompleted)
    class Failed(isCompleted: Boolean, val error: String) : HomeworkToggleResult(isCompleted)
}

sealed class ExamDeleteResult(val message: String) {
    class Synced(message: String = AppLocaleManager.str(R.string.entity_exam_del_synced, "✅ تم حذف الاختبار من السيرفر والجدول بنجاح")) : ExamDeleteResult(message)
    class QueuedOffline(message: String = AppLocaleManager.str(R.string.entity_exam_del_queued, "🟡 حُفظ طلب الحذف؛ سيبقى الاختبار ظاهراً حتى يؤكد السيرفر حذفه عند عودة الاتصال")) : ExamDeleteResult(message)
    class Failed(message: String = AppLocaleManager.str(R.string.entity_exam_del_failed, "❌ تعذر حذف نسخة السيرفر، يرجى المحاولة لاحقاً")) : ExamDeleteResult(message)
}

sealed class CommentAddResult(val message: String) {
    class Synced(message: String = AppLocaleManager.str(R.string.entity_comment_add_synced, "✅ تم نشر تعليقك على السيرفر بنجاح ✨")) : CommentAddResult(message)
    class QueuedOffline(message: String = AppLocaleManager.str(R.string.entity_comment_add_queued, "🟡 تم حفظ التعليق محلياً وسيتم رفعه للسيرفر تلقائياً عند توفر الإنترنت")) : CommentAddResult(message)
    class Failed(message: String = AppLocaleManager.str(R.string.entity_comment_add_failed, "❌ تعذر إرسال التعليق إلى السيرفر")) : CommentAddResult(message)
}

sealed class ExamAddResult(val isSynced: Boolean, val message: String) {
    class Synced(val id: String, message: String = AppLocaleManager.str(R.string.entity_exam_add_synced, "✅ تمت إضافة الاختبار إلى السيرفر والجدول بنجاح")) : ExamAddResult(true, message)
    class QueuedOffline(val id: String, message: String = AppLocaleManager.str(R.string.entity_exam_add_queued, "🟡 تم حفظ الاختبار في جهازك وسيتم رفعه للسيرفر تلقائياً عند توفر الإنترنت")) : ExamAddResult(false, message)
    class Failed(val error: String) : ExamAddResult(false, error)
}

sealed class EventAddResult(val isSynced: Boolean, val message: String) {
    class Synced(val id: String, message: String = AppLocaleManager.str(R.string.entity_event_add_synced, "✅ تم توثيق الفعالية على السيرفر بنجاح")) : EventAddResult(true, message)
    class QueuedOffline(val id: String, message: String = AppLocaleManager.str(R.string.entity_event_add_queued, "🟡 تم حفظ الفعالية محلياً وسيتم رفعها للسيرفر تلقائياً عند توفر الإنترنت")) : EventAddResult(false, message)
    class Failed(val error: String) : EventAddResult(false, error)
}

sealed class IssueAddResult(val isSynced: Boolean, val message: String) {
    class Synced(val id: String, message: String = AppLocaleManager.str(R.string.entity_issue_add_synced, "✅ تم نشر الاستفسار على السيرفر بنجاح")) : IssueAddResult(true, message)
    class QueuedOffline(val id: String, message: String = AppLocaleManager.str(R.string.entity_issue_add_queued, "🟡 تم حفظ الاستفسار محلياً وسيتم رفعه للسيرفر تلقائياً عند توفر الإنترنت")) : IssueAddResult(false, message)
    class Failed(val error: String) : IssueAddResult(false, error)
}

sealed class HomeworkAddResult(val isSynced: Boolean, val message: String) {
    class Synced(val id: String, message: String = AppLocaleManager.str(R.string.entity_hw_add_synced, "✅ تم حفظ ونشر الواجب على السيرفر بنجاح")) : HomeworkAddResult(true, message)
    class QueuedOffline(val id: String, message: String = AppLocaleManager.str(R.string.entity_hw_add_queued, "🟡 تم حفظ الواجب في جهازك وسيتم رفعه للسيرفر تلقائياً عند توفر الإنترنت")) : HomeworkAddResult(false, message)
    class Failed(val error: String) : HomeworkAddResult(false, error)
}

sealed class LessonAddResult(val isSynced: Boolean, val message: String) {
    class Synced(val id: String, message: String = AppLocaleManager.str(R.string.entity_lesson_add_synced, "✅ تم توثيق ونشر الدرس على السيرفر بنجاح")) : LessonAddResult(true, message)
    class QueuedOffline(val id: String, message: String = AppLocaleManager.str(R.string.entity_lesson_add_queued, "🟡 تم حفظ الدرس محلياً بجهازك وسيتم رفعه للسيرفر تلقائياً عند توفر الإنترنت")) : LessonAddResult(false, message)
    class Failed(val error: String) : LessonAddResult(false, error)
}

sealed class ScheduleSlotDeleteResult(val isSynced: Boolean, val message: String) {
    class Synced(message: String = AppLocaleManager.str(R.string.entity_slot_del_synced, "✅ تم تفريغ الحصة من السيرفر والجدول بنجاح")) : ScheduleSlotDeleteResult(true, message)
    class QueuedOffline(message: String = AppLocaleManager.str(R.string.entity_slot_del_queued, "🟡 فُرغت من جهازك وسيتم حذفها من السيرفر تلقائياً عند عودة الاتصال")) : ScheduleSlotDeleteResult(false, message)
    class Failed(val error: String) : ScheduleSlotDeleteResult(false, error)
}
