package com.magd.tanweer.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Student-safe cached Homework v2 card summary.
 * Answer keys, rubrics, and teacher notes are NEVER persisted on student devices.
 */
@Entity(tableName = "cached_homeworks_v2")
data class HomeworkV2CacheEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val subjectId: String,
    val subjectName: String,
    val subjectIcon: String?,
    val colorHex: String?,
    val title: String,
    val details: String?,
    val studyDate: String,
    val dueDate: String,
    val dueAt: Long?,
    val homeworkMode: String,
    val kind: String,
    val hwStatus: String,
    val studentStatus: String,
    val isNew: Boolean,
    val isLate: Boolean,
    val questionCount: Int,
    val totalPoints: Double,
    val durationMinutes: Int?,
    val maxAttempts: Int,
    val attemptsUsed: Int,
    val allowRetry: Boolean,
    val allowLateSubmission: Boolean,
    val allowResubmission: Boolean,
    val allowMultipleFiles: Boolean,
    val resultVisibility: String,
    val publishedAt: Long?,
    val submittedAt: Long?,
    val approvedScore: Double?,
    val approvedPercentage: Double?,
    val gradeVisible: Boolean,
    val mediaUrlsJson: String,
    val updatedAt: Long
)

/**
 * Local answer draft for an active student homework attempt.
 * Keeps idempotencyKey persistent across retries so a submitted attempt never double-submits.
 */
@Entity(
    tableName = "homework_attempt_drafts",
    primaryKeys = ["attemptId", "homeworkId"]
)
data class HomeworkAttemptDraftEntity(
    val attemptId: String,
    val homeworkId: String,
    val studentId: String,
    val answersJson: String,
    val syncState: String, // LOCAL_DRAFT | SYNCED_DRAFT | SUBMIT_PENDING
    val idempotencyKey: String,
    val updatedAt: Long
)

/**
 * Teacher's local composer draft so partial questions & settings survive configuration/app restart.
 */
@Entity(tableName = "homework_composer_drafts")
data class HomeworkComposerDraftEntity(
    @PrimaryKey val draftId: String,
    val teacherId: String,
    val groupId: String,
    val subjectId: String,
    val stepIndex: Int,
    val payloadJson: String,
    val updatedAt: Long
)

/**
 * Cached per-student lesson completion state, completely isolated from views_count counters.
 */
@Entity(tableName = "student_content_progress", primaryKeys = ["contentId", "studentId"])
data class StudentContentProgressEntity(
    val contentId: String,
    val studentId: String,
    val groupId: String,
    val progressPercent: Double,
    val viewedPagesCount: Int,
    val totalPagesCount: Int,
    val isCompleted: Boolean,
    val updatedAt: Long
)
