package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigrationTest {

    @Test
    fun `universal schema upgrade migrates legacy outbox and daily_plans non-destructively`() {
        kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_migration_legacy.db"
        context.deleteDatabase(dbName)

        // 1. Create a legacy SQLite database simulating version 1 with older schemas
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    // Create base tables from v1
                    db.execSQL("CREATE TABLE `cached_user` (`id` TEXT NOT NULL, `fullName` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, `gradeId` INTEGER NOT NULL, `sectionId` TEXT NOT NULL, `role` TEXT NOT NULL, `defaultGroupId` TEXT NOT NULL, `token` TEXT NOT NULL, `recoveryCode` TEXT, `lessonsCount` INTEGER NOT NULL, `homeworksCount` INTEGER NOT NULL, `issuesCount` INTEGER NOT NULL, `photosCount` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `description` TEXT, `icon` TEXT, `role` TEXT NOT NULL, `memberCount` INTEGER NOT NULL, `isDiscoverable` INTEGER NOT NULL, `isOfficial` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_schedule_slots` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `dayOfWeek` INTEGER NOT NULL, `slotOrder` INTEGER NOT NULL, `subjectId` TEXT NOT NULL, `subjectName` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `colorHex` TEXT, `startTime` TEXT, `endTime` TEXT, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_contents` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `studyDate` TEXT NOT NULL, `subjectId` TEXT NOT NULL, `type` TEXT NOT NULL, `title` TEXT NOT NULL, `description` TEXT, `authorName` TEXT NOT NULL, `authorGradeSection` TEXT NOT NULL, `viewsCount` INTEGER NOT NULL, `usefulCount` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `subjectName` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `mediaUrlsJson` TEXT NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_homeworks` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `studyDate` TEXT NOT NULL, `dueDate` TEXT NOT NULL, `subjectId` TEXT NOT NULL, `title` TEXT NOT NULL, `details` TEXT, `pageNumbers` TEXT, `questionNumbers` TEXT, `taskType` TEXT NOT NULL, `subjectName` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `mediaUrlsJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_exams` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `examDate` TEXT NOT NULL, `subjectId` TEXT NOT NULL, `title` TEXT NOT NULL, `requiredChapters` TEXT, `notes` TEXT, `subjectName` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `isCompleted` INTEGER NOT NULL, `examType` TEXT NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO `cached_exams` VALUES ('legacy_exam_1', 'class_10_A', '2026-10-25', 'math', 'اختبار محفوظ قبل التحديث', NULL, NULL, 'الرياضيات', '📐', '#00E5FF', 0, 'QUIZ', 'SYNCED')")
                    db.execSQL("INSERT INTO `cached_homeworks` VALUES ('legacy_hw_1', 'class_10_A', '2026-10-20', '2026-10-22', 'math', 'واجب محفوظ قبل التحديث', NULL, '10', '1-2', 'HOMEWORK', 'الرياضيات', '📐', '#00E5FF', '[]', 1700000000000, 'SYNCED')")
                    db.execSQL("CREATE TABLE `cached_homework_completions` (`homeworkId` TEXT NOT NULL, `userId` TEXT NOT NULL, `completedAt` INTEGER NOT NULL, PRIMARY KEY(`homeworkId`, `userId`))")
                    // The legacy cached_exams table is created above with the full pre-upgrade schema.
                    db.execSQL("CREATE TABLE `cached_events` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `eventDate` TEXT NOT NULL, `timeStr` TEXT, `title` TEXT NOT NULL, `description` TEXT, `category` TEXT NOT NULL, `location` TEXT, `createdAt` INTEGER NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO `cached_events` VALUES ('legacy_event_1', 'class_10_A', '2026-11-19', '09:00', 'فعالية قديمة محفوظة', NULL, 'ACTIVITY', NULL, 1700000000000, 'SYNCED')")
                    db.execSQL("CREATE TABLE `cached_issues` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `subjectId` TEXT, `homeworkId` TEXT, `examId` TEXT, `title` TEXT NOT NULL, `description` TEXT, `status` TEXT NOT NULL, `bestCommentId` TEXT, `authorName` TEXT NOT NULL, `subjectName` TEXT, `subjectIcon` TEXT, `commentsCount` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO `cached_issues` (`id`, `groupId`, `title`, `status`, `authorName`, `commentsCount`, `createdAt`, `syncStatus`) VALUES ('legacy_issue_1', 'class_10_A', 'Legacy issue', 'OPEN', 'Student', 1, 1600000000, 'SYNCED')")
                    db.execSQL("CREATE TABLE `cached_issue_comments` (`id` TEXT NOT NULL, `issueId` TEXT NOT NULL, `userId` TEXT NOT NULL, `authorName` TEXT NOT NULL, `comment` TEXT NOT NULL, `isBestAnswer` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO cached_issue_comments VALUES ('legacy_comment_1', 'legacy_issue_1', 'user_1', 'معلم', 'إجابة محفوظة', 0, 1600000000, 'SYNCED')")
                    db.execSQL("CREATE TABLE `cached_books` (`id` TEXT NOT NULL, `gradeId` INTEGER NOT NULL, `subjectId` TEXT NOT NULL, `title` TEXT NOT NULL, `edition` TEXT, `fileSizeMb` REAL NOT NULL, `fileUrl` TEXT NOT NULL, `thumbnailUrl` TEXT, `subjectName` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_chat_messages` (`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `senderId` TEXT NOT NULL, `senderName` TEXT NOT NULL, `senderGradeSection` TEXT NOT NULL, `text` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `status` TEXT NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `book_reading_state` (`bookId` TEXT NOT NULL, `lastPage` INTEGER NOT NULL, `zoom` REAL NOT NULL, `theme` TEXT NOT NULL, `totalStudySeconds` INTEGER NOT NULL, `uniquePagesCount` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`))")
                    db.execSQL("CREATE TABLE `book_bookmarks` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `title` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `book_notes` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `noteText` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `book_vocabulary` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `word` TEXT NOT NULL, `meaning` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `book_drawings` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, `strokesJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("CREATE TABLE `cached_sync_meta` (`key` TEXT NOT NULL, `lastSyncedAt` INTEGER NOT NULL, `etag` TEXT, PRIMARY KEY(`key`))")

                    // Legacy outbox with older columns (payload, retryCount, lastError)
                    db.execSQL("CREATE TABLE `outbox` (`id` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `payload` TEXT NOT NULL, `status` TEXT NOT NULL, `retryCount` INTEGER NOT NULL, `lastError` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO `outbox` VALUES ('legacy_item_1', 'HOMEWORK', 'hw_123', '{\"isCompleted\":true}', 'PENDING', 2, 'Network timeout', 1600000000)")

                    // Legacy daily_plans
                    db.execSQL("CREATE TABLE `daily_plans` (`id` TEXT NOT NULL, `userId` TEXT NOT NULL, `title` TEXT NOT NULL, `category` TEXT NOT NULL, `relatedHomeworkId` TEXT, `date` TEXT NOT NULL, `time` TEXT, `isDone` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                    db.execSQL("INSERT INTO `daily_plans` VALUES ('plan_1', 'user_1', 'حل واجب الرياضيات', 'HOMEWORK', 'hw_123', '2026-10-19', '18:00', 1, 1600000000)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val rawDb = helper.writableDatabase

        // Verify legacy tables before migration
        val cursorOld = rawDb.query("SELECT * FROM outbox WHERE id = 'legacy_item_1'")
        assertTrue(cursorOld.moveToFirst())
        assertEquals("{\"isCompleted\":true}", cursorOld.getString(cursorOld.getColumnIndexOrThrow("payload")))
        assertEquals(2, cursorOld.getInt(cursorOld.getColumnIndexOrThrow("retryCount")))
        cursorOld.close()
        rawDb.close()

        // 2. Open via Room at the current schema with preserving migrations
        val roomDb = Room.databaseBuilder(context, TanweerDatabase::class.java, dbName)
            .addMigrations(
                TanweerDatabase.MIGRATION_PRESERVE_ALL,
                *TanweerDatabase.MIGRATIONS_FROM_LEGACY_VERSIONS,
                TanweerDatabase.MIGRATION_10_11,
                TanweerDatabase.MIGRATION_10_12,
                TanweerDatabase.MIGRATION_11_12,
                TanweerDatabase.MIGRATION_12_13,
                TanweerDatabase.MIGRATION_13_14,
                TanweerDatabase.MIGRATION_14_15,
                TanweerDatabase.MIGRATION_15_16,
                TanweerDatabase.MIGRATION_16_17,
                TanweerDatabase.MIGRATION_17_18,
                TanweerDatabase.MIGRATION_18_19,
                TanweerDatabase.MIGRATION_19_20,
                TanweerDatabase.MIGRATION_20_21,
                TanweerDatabase.MIGRATION_21_22,
                TanweerDatabase.MIGRATION_22_23,
                TanweerDatabase.MIGRATION_23_24,
                TanweerDatabase.MIGRATION_24_25,
                TanweerDatabase.MIGRATION_25_26,
                TanweerDatabase.MIGRATION_26_27,
                TanweerDatabase.MIGRATION_27_28,
                TanweerDatabase.MIGRATION_28_29,
                TanweerDatabase.MIGRATION_29_30,
                TanweerDatabase.MIGRATION_30_31,
                TanweerDatabase.MIGRATION_31_32,
                TanweerDatabase.MIGRATION_32_33,
                TanweerDatabase.MIGRATION_33_34,
                TanweerDatabase.MIGRATION_34_35
            )
            .build()

        // Access DAOs to trigger Room schema validation and ensure no IllegalStateException is thrown
        val outboxDao = roomDb.outboxDao()
        val dailyPlanDao = roomDb.dailyPlanDao()
        val examDao = roomDb.examDao()
        val legacyEventCursor = roomDb.openHelper.readableDatabase.query(
            "SELECT title, createdBy, syncStatus FROM cached_events WHERE id = 'legacy_event_1'"
        )
        assertTrue(legacyEventCursor.moveToFirst())
        assertEquals("فعالية قديمة محفوظة", legacyEventCursor.getString(0))
        assertEquals("", legacyEventCursor.getString(1))
        assertEquals("SYNCED", legacyEventCursor.getString(2))
        legacyEventCursor.close()

        // The new official flag must default to false while preserving pre-existing homework.
        val legacyHomeworkCursor = roomDb.openHelper.readableDatabase.query(
            "SELECT title, isOfficial, createdBy FROM cached_homeworks WHERE id = 'legacy_hw_1'"
        )
        assertTrue(legacyHomeworkCursor.moveToFirst())
        assertEquals("واجب محفوظ قبل التحديث", legacyHomeworkCursor.getString(0))
        assertEquals(0, legacyHomeworkCursor.getInt(1))
        assertEquals("", legacyHomeworkCursor.getString(2))
        legacyHomeworkCursor.close()

        val legacyExamCursor = roomDb.openHelper.readableDatabase.query(
            "SELECT title, isOfficial, examType, createdBy FROM cached_exams WHERE id = 'legacy_exam_1'"
        )
        assertTrue(legacyExamCursor.moveToFirst())
        assertEquals("اختبار محفوظ قبل التحديث", legacyExamCursor.getString(0))
        assertEquals(0, legacyExamCursor.getInt(1))
        assertEquals("QUIZ", legacyExamCursor.getString(2))
        assertEquals("", legacyExamCursor.getString(3))
        legacyExamCursor.close()

        // 3. Verify that legacy outbox data was non-destructively migrated to OutboxEntity schema
        val pendingItems = outboxDao.getPendingItemsSync()
        assertEquals(1, pendingItems.size)
        val migratedItem = pendingItems[0]
        assertEquals("legacy_item_1", migratedItem.id)
        assertEquals("HOMEWORK", migratedItem.entityType)
        assertEquals("hw_123", migratedItem.entityId)
        assertEquals("{\"isCompleted\":true}", migratedItem.payloadJson)
        assertEquals(2, migratedItem.attempts)
        assertEquals("Network timeout", migratedItem.error)
        assertEquals("CREATE", migratedItem.operation)

        val migratedIssueOwnerCursor = roomDb.openHelper.readableDatabase.query(
            "SELECT createdByUserId FROM cached_issues WHERE id = 'legacy_issue_1'"
        )
        assertTrue(migratedIssueOwnerCursor.moveToFirst())
        assertEquals("", migratedIssueOwnerCursor.getString(0))
        migratedIssueOwnerCursor.close()

        val migratedIssueComment = roomDb.issueDao().getCommentById("legacy_comment_1")
        assertNotNull(migratedIssueComment)
        assertFalse(migratedIssueComment!!.isTeacherAnswer)

        val privateConversationColumns = roomDb.openHelper.readableDatabase.query(
            "PRAGMA table_info(cached_private_conversations)"
        )
        val privateConversationColumnNames = mutableSetOf<String>()
        while (privateConversationColumns.moveToNext()) {
            privateConversationColumnNames.add(privateConversationColumns.getString(1))
        }
        privateConversationColumns.close()
        assertTrue(privateConversationColumnNames.containsAll(setOf("accountId", "id", "peerUserId", "unreadCount")))

        val privateMessageColumns = roomDb.openHelper.readableDatabase.query(
            "PRAGMA table_info(cached_private_messages)"
        )
        val privateMessageColumnNames = mutableSetOf<String>()
        while (privateMessageColumns.moveToNext()) {
            privateMessageColumnNames.add(privateMessageColumns.getString(1))
        }
        val pinnedAtColumn = roomDb.openHelper.readableDatabase.query(
            "PRAGMA table_info(cached_chat_messages)"
        )
        val chatMessageColumnNames = mutableSetOf<String>()
        while (pinnedAtColumn.moveToNext()) {
            chatMessageColumnNames.add(pinnedAtColumn.getString(1))
        }
        pinnedAtColumn.close()
        assertTrue(chatMessageColumnNames.contains("pinnedAt"))
        privateMessageColumns.close()
        assertTrue(privateMessageColumnNames.containsAll(setOf("accountId", "id", "conversationId", "clientNonce", "status")))

        val cachedChatColumns = roomDb.openHelper.readableDatabase.query(
            "PRAGMA table_info(cached_chat_messages)"
        )
        val cachedChatColumnNames = mutableSetOf<String>()
        while (cachedChatColumns.moveToNext()) cachedChatColumnNames.add(cachedChatColumns.getString(1))
        cachedChatColumns.close()
        assertTrue(cachedChatColumnNames.containsAll(setOf(
            "attachmentId", "attachmentFileName", "attachmentMimeType", "attachmentFileSize",
            "topicId", "attachmentDurationMs"
        )))

        val topicTable = roomDb.openHelper.readableDatabase.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'cached_group_chat_topics'"
        )
        assertTrue(topicTable.moveToFirst())
        topicTable.close()

        val topicDao = roomDb.groupChatTopicDao()
        topicDao.upsertTopic(
            GroupChatTopicEntity(
                id = "migrated-topic", groupId = "group-a", rootMessageId = "root-a",
                title = "Legacy migration topic", createdBy = "member-a",
                createdAt = 100L, lastActivityAt = 100L
            )
        )
        topicDao.recordTopicMessage("group-a", "migrated-topic", 200L)
        val migratedTopic = topicDao.getTopic("group-a", "migrated-topic")
        assertNotNull(migratedTopic)
        assertEquals(200L, migratedTopic?.lastActivityAt)
        assertEquals(1, migratedTopic?.messageCount)
        topicDao.markTopicClosed("group-a", "migrated-topic", 300L)
        assertEquals(300L, topicDao.getTopic("group-a", "migrated-topic")?.closedAt)

        val topicMessage = ChatMessageEntity(
            id = "topic-ws-message", groupId = "group-a", senderId = "member-b",
            senderName = "Member B", senderGradeSection = "10-A", text = "A topic reply",
            timestamp = 250L, topicId = "migrated-topic"
        )
        assertNotEquals(-1L, roomDb.chatDao().insertMessageIfAbsent(topicMessage))
        assertEquals(-1L, roomDb.chatDao().insertMessageIfAbsent(topicMessage))
        assertEquals(1, roomDb.chatDao().getTopicMessages("group-a", "migrated-topic").first().size)

        val groupAttachmentDao = roomDb.groupChatAttachmentDao()
        val phase6BytesA = byteArrayOf(0x01, 0x02, 0x03)
        val phase6BytesB = byteArrayOf(0x07, 0x08, 0x09)
        groupAttachmentDao.upsertPendingAttachment(
            CachedGroupAttachmentOutboxEntity(
                accountId = "account-a", clientNonce = "migration-nonce-a",
                groupId = "group-a", fileName = "first.pdf", mimeType = "application/pdf",
                bytes = phase6BytesA, createdAt = 100L, status = "FAILED"
            )
        )
        groupAttachmentDao.upsertPendingAttachment(
            CachedGroupAttachmentOutboxEntity(
                accountId = "account-b", clientNonce = "migration-nonce-a",
                groupId = "group-a", fileName = "second.pdf", mimeType = "application/pdf",
                bytes = phase6BytesB, createdAt = 101L, status = "PENDING", durationMs = 45_000L
            )
        )
        val migratedPendingA = groupAttachmentDao.getPendingAttachments("account-a", "group-a").single()
        val migratedPendingB = groupAttachmentDao.getPendingAttachments("account-b", "group-a").single()
        assertTrue(migratedPendingA.bytes.contentEquals(phase6BytesA))
        assertTrue(migratedPendingB.bytes.contentEquals(phase6BytesB))
        assertEquals(45_000L, migratedPendingB.durationMs)
        assertTrue(groupAttachmentDao.getPendingAttachments("account-c", "group-a").isEmpty())
        groupAttachmentDao.updatePendingAttachmentStatus("account-a", "migration-nonce-a", "UPLOADING")
        groupAttachmentDao.deletePendingAttachment("account-a", "migration-nonce-a")
        assertTrue(groupAttachmentDao.getPendingAttachments("account-a", "group-a").isEmpty())
        assertEquals("PENDING", groupAttachmentDao.getPendingAttachments("account-b", "group-a").single().status)
        // 4. Verify that legacy daily_plans data was migrated to cached_daily_plan
        val planItems = dailyPlanDao.getPlanForDateSync("user_1", "2026-10-19")
        assertEquals(1, planItems.size)
        assertEquals("plan_1", planItems[0].id)
        assertEquals("user_1", planItems[0].userId)
        assertEquals("hw_123", planItems[0].homeworkId)
        assertEquals("حل واجب الرياضيات", planItems[0].title)
        assertTrue(planItems[0].isCompleted)

        // 5. Verify MIGRATION_30_31 Homework v2 tables exist with zero answer-key columns and monotonic guard works
        val hwV2Dao = roomDb.homeworkV2Dao()
        val cachedHwV2Columns = mutableSetOf<String>()
        val hwV2Pragma = roomDb.openHelper.readableDatabase.query("PRAGMA table_info(cached_homeworks_v2)")
        while (hwV2Pragma.moveToNext()) cachedHwV2Columns.add(hwV2Pragma.getString(1))
        hwV2Pragma.close()
        assertTrue(cachedHwV2Columns.containsAll(setOf("id", "groupId", "subjectId", "kind", "studentStatus", "approvedScore")))
        assertFalse(cachedHwV2Columns.any { it.contains("answerKey", ignoreCase = true) || it.contains("rubric", ignoreCase = true) })

        val gradedRow = HomeworkV2CacheEntity(
            id = "hw_v2_1",
            studentId = "student_1",
            groupId = "class_10_A",
            subjectId = "sub_math",
            subjectName = "الرياضيات",
            subjectIcon = "📐",
            colorHex = "#00E5FF",
            title = "واجب تفاعلي 1",
            details = null,
            studyDate = "2026-12-10",
            dueDate = "2026-12-20",
            dueAt = null,
            availableFrom = 1_400L,
            homeworkMode = "V2",
            kind = "INTERACTIVE",
            hwStatus = "PUBLISHED",
            studentStatus = "GRADED",
            isNew = false,
            isLate = false,
            questionCount = 3,
            totalPoints = 10.0,
            durationMinutes = null,
            maxAttempts = 1,
            attemptsUsed = 1,
            allowRetry = false,
            allowLateSubmission = true,
            allowResubmission = false,
            allowMultipleFiles = false,
            resultVisibility = "AFTER_REVIEW",
            versionNumber = 2,
            publishedAt = 1_500L,
            submittedAt = 1_800L,
            approvedScore = 9.5,
            approvedPercentage = 95.0,
            gradeVisible = true,
            offlinePendingSync = false,
            mediaUrlsJson = "[]",
            updatedAt = 2_000L
        )
        hwV2Dao.reconcileStudentHomeworksV2("class_10_A", "student_1", listOf(gradedRow))
        // Older stale snapshot attempting to regress status must be ignored by monotonic guard
        val staleRow = gradedRow.copy(studentStatus = "IN_PROGRESS", approvedScore = null, gradeVisible = false, updatedAt = 1_000L)
        hwV2Dao.reconcileStudentHomeworksV2("class_10_A", "student_1", listOf(staleRow))
        val persisted = hwV2Dao.getHomeworkV2ById("hw_v2_1", "student_1")
        assertNotNull(persisted)
        assertEquals("GRADED", persisted?.studentStatus)
        assertEquals(9.5, persisted?.approvedScore ?: 0.0, 0.001)
        assertEquals(2, persisted?.versionNumber)

        // 6. Verify MIGRATION_31_32 multi-account isolation on cached_homeworks_v2, handwritten_submission_queue,
        // homework_attempt_drafts v32 columns, and student_content_progress verified page columns.
        val student2Row = gradedRow.copy(
            studentId = "student_2",
            studentStatus = "NOT_STARTED",
            approvedScore = null,
            gradeVisible = false,
            versionNumber = 1,
            updatedAt = 2_100L
        )
        hwV2Dao.reconcileStudentHomeworksV2("class_10_A", "student_2", listOf(student2Row))
        val student1AfterStudent2Sync = hwV2Dao.getHomeworkV2ById("hw_v2_1", "student_1")
        val student2Persisted = hwV2Dao.getHomeworkV2ById("hw_v2_1", "student_2")
        assertEquals("GRADED", student1AfterStudent2Sync?.studentStatus)
        assertEquals("NOT_STARTED", student2Persisted?.studentStatus)
        assertEquals(1, hwV2Dao.getStudentHomeworksV2Sync("class_10_A", "student_1").size)
        assertEquals(1, hwV2Dao.getStudentHomeworksV2Sync("class_10_A", "student_2").size)

        val hwCacheColumns = mutableSetOf<String>()
        val hwCachePragma = roomDb.openHelper.readableDatabase.query("PRAGMA table_info(cached_homeworks_v2)")
        while (hwCachePragma.moveToNext()) hwCacheColumns.add(hwCachePragma.getString(1))
        hwCachePragma.close()
        assertTrue(hwCacheColumns.containsAll(setOf("studentId", "versionNumber", "availableFrom", "offlinePendingSync")))

        val draftColumns = mutableSetOf<String>()
        val draftPragma = roomDb.openHelper.readableDatabase.query("PRAGMA table_info(homework_attempt_drafts)")
        while (draftPragma.moveToNext()) draftColumns.add(draftPragma.getString(1))
        draftPragma.close()
        assertTrue(draftColumns.containsAll(setOf("versionNumber", "attemptNumber", "queuedAt")))

        hwV2Dao.upsertHandwrittenQueueItem(
            HandwrittenSubmissionQueueEntity(
                idempotencyKey = "idem_hw_queue_1",
                homeworkId = "hw_v2_1",
                studentId = "student_1",
                localFilePathsJson = "[\"/tmp/page1.jpg\"]",
                studentNote = "صفحة 1",
                syncState = "PENDING_UPLOAD",
                lastError = null,
                createdAt = 3_000L,
                updatedAt = 3_000L
            )
        )
        assertEquals(1, hwV2Dao.getPendingHandwrittenQueue("student_1").size)
        assertTrue(hwV2Dao.getPendingHandwrittenQueue("student_2").isEmpty())
        hwV2Dao.deleteHandwrittenQueueItem("idem_hw_queue_1")
        assertTrue(hwV2Dao.getPendingHandwrittenQueue("student_1").isEmpty())

        hwV2Dao.upsertContentProgress(
            StudentContentProgressEntity(
                contentId = "lesson_1",
                studentId = "student_1",
                groupId = "class_10_A",
                progressPercent = 100.0,
                viewedPagesCount = 2,
                totalPagesCount = 2,
                isCompleted = true,
                progressStage = "COMPLETED",
                completionPolicy = "SERVER_VERIFIED_PAGES",
                lastVerifiedPageId = "page_2",
                verifiedPageIdsJson = "[\"page_1\",\"page_2\"]",
                updatedAt = 4_000L
            )
        )
        val progress = hwV2Dao.getContentProgressSync("lesson_1", "student_1")
        assertNotNull(progress)
        assertEquals("COMPLETED", progress?.progressStage)
        assertEquals("page_2", progress?.lastVerifiedPageId)

        // 7. Verify MIGRATION_32_33 TanBoard, MIGRATION_33_34 Library Catalog v2 & MIGRATION_34_35 snapshot isolation
        assertEquals(35, roomDb.openHelper.readableDatabase.version)

        val tanBoardColumns = mutableSetOf<String>()
        val tbPragma = roomDb.openHelper.readableDatabase.query("PRAGMA table_info(tanboard_boards)")
        while (tbPragma.moveToNext()) tanBoardColumns.add(tbPragma.getString(1))
        tbPragma.close()
        assertTrue(
            tanBoardColumns.containsAll(
                setOf("id", "ownerId", "title", "snapshotJson", "pageCount", "version", "isSynced", "isLocalOnly", "hasConflict", "updatedAt")
            )
        )

        val tbPendingOpColumns = mutableSetOf<String>()
        val tbOpPragma = roomDb.openHelper.readableDatabase.query("PRAGMA table_info(tanboard_pending_ops)")
        while (tbOpPragma.moveToNext()) tbPendingOpColumns.add(tbOpPragma.getString(1))
        tbOpPragma.close()
        assertTrue(
            tbPendingOpColumns.containsAll(
                setOf("clientOpId", "sessionId", "boardId", "opType", "payloadJson", "baseVersion", "createdAt")
            )
        )

        val tanBoardDao = roomDb.tanBoardDao()
        tanBoardDao.upsertBoard(
            TanBoardEntity(
                id = "board_mig_33",
                ownerId = "teacher_1",
                groupId = "class_10_A",
                subjectId = "sub_math",
                title = "لوحة ما بعد الترقية 33",
                snapshotJson = "{\"pages\":[]}",
                pageCount = 1,
                version = 1,
                isSynced = false,
                isLocalOnly = true,
                hasConflict = false,
                updatedAt = 5_000L
            )
        )
        val savedBoard = tanBoardDao.getBoardById("board_mig_33")
        assertNotNull(savedBoard)
        assertEquals("لوحة ما بعد الترقية 33", savedBoard?.title)
        assertEquals(1, tanBoardDao.countBoards())

        tanBoardDao.enqueuePendingOp(
            TanBoardPendingOpEntity(
                clientOpId = "op_mig_33",
                sessionId = "sess_mig_33",
                boardId = "board_mig_33",
                opType = "STROKE",
                payloadJson = "{}",
                baseVersion = 1,
                createdAt = 5_100L
            )
        )
        val pendingOps = tanBoardDao.getPendingOps("sess_mig_33")
        assertEquals(1, pendingOps.size)
        assertEquals("op_mig_33", pendingOps[0].clientOpId)
        tanBoardDao.deletePendingOps(listOf("op_mig_33"))
        assertTrue(tanBoardDao.getPendingOps("sess_mig_33").isEmpty())
        tanBoardDao.deleteBoard("board_mig_33")
        assertNull(tanBoardDao.getBoardById("board_mig_33"))

        // Re-confirm previously migrated records remained intact after v34 upgrade
        assertEquals(1, outboxDao.getPendingItemsSync().size)
        assertEquals(1, dailyPlanDao.getPlanForDateSync("user_1", "2026-10-19").size)

        // 8. Verify MIGRATION_33_34 and MIGRATION_34_35 catalog v2 tables exist
        val expectedV35Tables = listOf(
            "book_catalog_snapshots",
            "book_families",
            "book_editions",
            "legacy_book_id_mappings",
            "snapshot_legacy_book_mappings",
            "user_book_edition_preferences",
            "user_book_flags",
            "downloaded_edition_files"
        )
        expectedV35Tables.forEach { table ->
            val cursor = roomDb.openHelper.readableDatabase.query("PRAGMA table_info($table)")
            assertTrue("Expected v35 table $table to exist after migration", cursor.moveToFirst())
            cursor.close()
        }

        // Verify composite primary keys introduced in MIGRATION_34_35
        fun primaryKeyColumnsOf(table: String): List<String> {
            val cols = mutableListOf<Pair<Int, String>>()
            val cursor = roomDb.openHelper.readableDatabase.query("PRAGMA table_info($table)")
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            val pkIdx = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                val pkOrder = cursor.getInt(pkIdx)
                if (pkOrder > 0) cols.add(pkOrder to cursor.getString(nameIdx))
            }
            cursor.close()
            return cols.sortedBy { it.first }.map { it.second }
        }
        assertEquals(listOf("bookFamilyId", "snapshotId"), primaryKeyColumnsOf("book_families"))
        assertEquals(listOf("editionId", "snapshotId"), primaryKeyColumnsOf("book_editions"))
        assertEquals(listOf("snapshotId", "legacyBookId"), primaryKeyColumnsOf("snapshot_legacy_book_mappings"))

        roomDb.close()
        context.deleteDatabase(dbName)
        }
    }
}
