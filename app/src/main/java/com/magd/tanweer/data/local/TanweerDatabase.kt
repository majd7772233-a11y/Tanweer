package com.magd.tanweer.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserEntity::class,
        GroupEntity::class,
        ScheduleSlotEntity::class,
        ContentEntity::class,
        HomeworkEntity::class,
        HomeworkCompletionEntity::class,
        ExamEntity::class,
        EventEntity::class,
        IssueEntity::class,
        IssueCommentEntity::class,
        BookEntity::class,
        ChatMessageEntity::class,
        ChatDraftEntity::class,
        CachedPrivateConversationEntity::class,
        CachedPrivateMessageEntity::class,
        CachedPrivateAttachmentOutboxEntity::class,
        CachedGroupAttachmentOutboxEntity::class,
        GroupChatTopicEntity::class,
        BookReadingStateEntity::class,
        BookBookmarkEntity::class,
        BookNoteEntity::class,
        BookVocabularyEntity::class,
        BookDrawingEntity::class,
        SyncMetaEntity::class,
        OutboxEntity::class,
        CorrectionRequestEntity::class,
        DailyPlanEntity::class,
        BookExtractedPageEntity::class,
        HomeworkV2CacheEntity::class,
        HomeworkAttemptDraftEntity::class,
        HandwrittenSubmissionQueueEntity::class,
        HomeworkComposerDraftEntity::class,
        StudentContentProgressEntity::class,
        TanBoardEntity::class,
        TanBoardPendingOpEntity::class,
        BookCatalogSnapshotEntity::class,
        BookFamilyEntity::class,
        BookEditionEntity::class,
        LegacyBookMappingEntity::class,
        SnapshotLegacyBookMappingEntity::class,
        UserBookEditionPreferenceEntity::class,
        UserBookFlagEntity::class,
        DownloadedEditionFileEntity::class
    ],
    version = 35,
    exportSchema = false
)
abstract class TanweerDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun groupDao(): GroupDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun contentDao(): ContentDao
    abstract fun homeworkDao(): HomeworkDao
    abstract fun examDao(): ExamDao
    abstract fun eventDao(): EventDao
    abstract fun issueDao(): IssueDao
    abstract fun bookDao(): BookDao
    abstract fun chatDao(): ChatDao
    abstract fun privateChatDao(): PrivateChatDao
    abstract fun groupChatAttachmentDao(): GroupChatAttachmentDao
    abstract fun groupChatTopicDao(): GroupChatTopicDao
    abstract fun bookReadingDao(): BookReadingDao
    abstract fun syncMetaDao(): SyncMetaDao
    abstract fun outboxDao(): OutboxDao
    abstract fun correctionDao(): CorrectionDao
    abstract fun dailyPlanDao(): DailyPlanDao
    abstract fun homeworkV2Dao(): HomeworkV2Dao
    abstract fun tanBoardDao(): TanBoardDao
    abstract fun libraryCatalogDao(): LibraryCatalogDao

    companion object {
        @Volatile
        private var INSTANCE: TanweerDatabase? = null

        private fun applyUniversalSchemaUpgrades(database: SupportSQLiteDatabase) {
            // 1. Migrate / Create cached_daily_plan (preserving any rows from legacy daily_plans)
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `cached_daily_plan` (" +
                "`id` TEXT NOT NULL, `userId` TEXT NOT NULL, `homeworkId` TEXT, " +
                "`title` TEXT NOT NULL, `subjectName` TEXT, `planDate` TEXT NOT NULL, " +
                "`isCompleted` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
            )
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `book_extracted_pages` (" +
                "`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, " +
                "`extractedText` TEXT NOT NULL, `extractionType` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
            )
            // Preserve all existing homework rows while adding the official-publication flag.
            try {
                database.execSQL("ALTER TABLE `cached_homeworks` ADD COLUMN `isOfficial` INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_exams` ADD COLUMN `isOfficial` INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_groups` ADD COLUMN `visibility` TEXT NOT NULL DEFAULT 'PUBLIC'")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_groups` ADD COLUMN `chatPolicy` TEXT NOT NULL DEFAULT 'MEMBERS'")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_events` ADD COLUMN `sourceName` TEXT")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_events` ADD COLUMN `isOfficial` INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                // If legacy table daily_plans exists, migrate rows to cached_daily_plan
                val cursor = database.query("SELECT name FROM sqlite_master WHERE type='table' AND name='daily_plans'")
                if (cursor.count > 0) {
                    database.execSQL(
                        "INSERT OR IGNORE INTO `cached_daily_plan` (`id`, `userId`, `homeworkId`, `title`, `subjectName`, `planDate`, `isCompleted`, `createdAt`) " +
                        "SELECT `id`, `userId`, `relatedHomeworkId`, `title`, NULL, `date`, `isDone`, `createdAt` FROM `daily_plans`"
                    )
                    database.execSQL("DROP TABLE IF EXISTS `daily_plans`")
                }
                cursor.close()
            } catch (_: Exception) {}

            // 2. Migrate / Create correction_requests (with upvotes and createdAt)
            database.execSQL(
                "CREATE TABLE IF NOT EXISTS `correction_requests` (" +
                "`id` TEXT NOT NULL, `contentId` TEXT NOT NULL, `groupId` TEXT NOT NULL, " +
                "`fieldName` TEXT NOT NULL, `originalValue` TEXT NOT NULL, `proposedValue` TEXT NOT NULL, " +
                "`reason` TEXT, `authorName` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                "`upvotes` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
            )
            try {
                database.execSQL("ALTER TABLE `correction_requests` ADD COLUMN `upvotes` INTEGER NOT NULL DEFAULT 1")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `correction_requests` ADD COLUMN `createdAt` INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}

            // 3. Non-destructive migration for outbox matching OutboxEntity exactly
            val outboxCursor = database.query("SELECT name FROM sqlite_master WHERE type='table' AND name='outbox'")
            val outboxExists = outboxCursor.count > 0
            outboxCursor.close()

            if (!outboxExists) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`id` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
                    "`operation` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL, `lastAttemptAt` INTEGER NOT NULL, " +
                    "`error` TEXT, `status` TEXT NOT NULL, PRIMARY KEY(`id`))"
                )
            } else {
                // Check if current outbox table has the modern schema with payloadJson and attempts
                val pragmaCursor = database.query("PRAGMA table_info(`outbox`)")
                val existingCols = mutableSetOf<String>()
                while (pragmaCursor.moveToNext()) {
                    val colName = pragmaCursor.getString(1)
                    existingCols.add(colName)
                }
                pragmaCursor.close()

                val needsRebuild = !existingCols.contains("payloadJson") || !existingCols.contains("operation") || !existingCols.contains("attempts")

                if (needsRebuild) {
                    database.execSQL(
                        "CREATE TABLE `outbox_v12_temp` (" +
                        "`id` TEXT NOT NULL, `entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
                        "`operation` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `lastAttemptAt` INTEGER NOT NULL, " +
                        "`error` TEXT, `status` TEXT NOT NULL, PRIMARY KEY(`id`))"
                    )

                    val payloadCol = if (existingCols.contains("payloadJson")) "`payloadJson`" else if (existingCols.contains("payload")) "`payload`" else "''"
                    val attemptsCol = if (existingCols.contains("attempts")) "`attempts`" else if (existingCols.contains("retryCount")) "`retryCount`" else "0"
                    val errorCol = if (existingCols.contains("error")) "`error`" else if (existingCols.contains("lastError")) "`lastError`" else "NULL"
                    val opCol = if (existingCols.contains("operation")) "COALESCE(NULLIF(`operation`, ''), 'CREATE')" else "'CREATE'"
                    val lastAttemptCol = if (existingCols.contains("lastAttemptAt")) "`lastAttemptAt`" else "0"

                    database.execSQL(
                        "INSERT INTO `outbox_v12_temp` (`id`, `entityType`, `entityId`, `operation`, `payloadJson`, `attempts`, `createdAt`, `lastAttemptAt`, `error`, `status`) " +
                        "SELECT `id`, `entityType`, `entityId`, $opCol, $payloadCol, $attemptsCol, `createdAt`, $lastAttemptCol, $errorCol, `status` FROM `outbox`"
                    )
                    database.execSQL("DROP TABLE `outbox`")
                    database.execSQL("ALTER TABLE `outbox_v12_temp` RENAME TO `outbox`")
                }
            }

            // 4. Ensure all newly added columns in legacy tables
            try {
                database.execSQL("ALTER TABLE `cached_exams` ADD COLUMN `isCompleted` INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_exams` ADD COLUMN `examType` TEXT NOT NULL DEFAULT 'MONTHLY'")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_schedule_slots` ADD COLUMN `syncStatus` TEXT NOT NULL DEFAULT 'SYNCED'")
            } catch (_: Exception) {}
            try {
                database.execSQL("ALTER TABLE `cached_contents` ADD COLUMN `createdBy` TEXT NOT NULL DEFAULT ''")
            } catch (_: Exception) {}

            // 5. Ensure cached_user matches UserEntity (allow nullable gradeId/sectionId, remove recoveryCode for security)
            try {
                val userPragma = database.query("PRAGMA table_info(`cached_user`)")
                var needsUserRebuild = false
                var hasRecoveryCode = false
                while (userPragma.moveToNext()) {
                    val name = userPragma.getString(1)
                    val notNull = userPragma.getInt(3) == 1
                    if (name == "recoveryCode") hasRecoveryCode = true
                    if ((name == "gradeId" || name == "sectionId") && notNull) needsUserRebuild = true
                }
                userPragma.close()

                if (hasRecoveryCode || needsUserRebuild) {
                    database.execSQL(
                        "CREATE TABLE `cached_user_v13_temp` (" +
                        "`id` TEXT NOT NULL, `fullName` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, " +
                        "`gradeId` INTEGER, `sectionId` TEXT, `role` TEXT NOT NULL, " +
                        "`defaultGroupId` TEXT NOT NULL, `token` TEXT NOT NULL, `lessonsCount` INTEGER NOT NULL, " +
                        "`homeworksCount` INTEGER NOT NULL, `issuesCount` INTEGER NOT NULL, `photosCount` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                    )
                    database.execSQL(
                        "INSERT INTO `cached_user_v13_temp` (`id`, `fullName`, `phoneNumber`, `gradeId`, `sectionId`, `role`, `defaultGroupId`, `token`, `lessonsCount`, `homeworksCount`, `issuesCount`, `photosCount`) " +
                        "SELECT `id`, `fullName`, `phoneNumber`, `gradeId`, `sectionId`, `role`, `defaultGroupId`, `token`, `lessonsCount`, `homeworksCount`, `issuesCount`, `photosCount` FROM `cached_user`"
                    )
                    database.execSQL("DROP TABLE `cached_user`")
                    database.execSQL("ALTER TABLE `cached_user_v13_temp` RENAME TO `cached_user`")
                }
            } catch (_: Exception) {}
        }

        val MIGRATION_PRESERVE_ALL = object : Migration(1, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATIONS_FROM_LEGACY_VERSIONS: Array<Migration> = (2..12).map { fromVer ->
            object : Migration(fromVer, 13) {
                override fun migrate(database: SupportSQLiteDatabase) {
                    applyUniversalSchemaUpgrades(database)
                }
            }
        }.toTypedArray()

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                try {
                    database.execSQL(
                        "ALTER TABLE `cached_exams` " +
                        "ADD COLUMN `isCompleted` INTEGER NOT NULL DEFAULT 0"
                    )
                } catch (e: Exception) {
                    // Column might already exist
                }
            }
        }

        val MIGRATION_10_12 = object : Migration(10, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                applyUniversalSchemaUpgrades(database)
            }
        }
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE cached_issue_comments " +
                        "ADD COLUMN isTeacherAnswer INTEGER NOT NULL DEFAULT 0"
                )
            }
        }
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE cached_events ADD COLUMN createdBy TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE cached_exams " +
                        "ADD COLUMN createdBy TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE cached_homeworks " +
                        "ADD COLUMN createdBy TEXT NOT NULL DEFAULT ''"
                )
            }
        }
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE cached_issues " +
                        "ADD COLUMN createdByUserId TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN replyToMessageId TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN messageType TEXT NOT NULL DEFAULT 'USER'")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN systemEventType TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN systemEventPayload TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN editedAt INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN deletedAt INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN recipientCount INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN deliveredCount INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN readCount INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN readReceiptEligibleCount INTEGER")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN reactionsJson TEXT")
                db.execSQL("UPDATE cached_chat_messages SET status = 'SENT_TO_SERVER' WHERE status = 'SENT'")
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN isPinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS chat_drafts (" +
                        "userId TEXT NOT NULL, " +
                        "groupId TEXT NOT NULL, " +
                        "text TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(userId, groupId))"
                )
            }
        }
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_private_conversations (" +
                        "accountId TEXT NOT NULL, id TEXT NOT NULL, peerUserId TEXT NOT NULL, " +
                        "peerName TEXT NOT NULL, lastMessage TEXT, lastMessageAt INTEGER, " +
                        "unreadCount INTEGER NOT NULL, mutedUntil INTEGER, archivedAt INTEGER, " +
                        "notificationsEnabled INTEGER NOT NULL, blockedByMe INTEGER NOT NULL, " +
                        "blockedByPeer INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(accountId, id))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_private_conversations_accountId_updatedAt " +
                        "ON cached_private_conversations(accountId, updatedAt)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_private_messages (" +
                        "accountId TEXT NOT NULL, id TEXT NOT NULL, conversationId TEXT NOT NULL, " +
                        "senderId TEXT NOT NULL, body TEXT NOT NULL, clientNonce TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, editedAt INTEGER, deletedAt INTEGER, " +
                        "deliveredAt INTEGER, readAt INTEGER, status TEXT NOT NULL, " +
                        "PRIMARY KEY(accountId, id))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_private_messages_accountId_conversationId_createdAt " +
                        "ON cached_private_messages(accountId, conversationId, createdAt)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_cached_private_messages_accountId_clientNonce " +
                        "ON cached_private_messages(accountId, clientNonce)"
                )
            }
        }
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_private_messages ADD COLUMN attachmentId TEXT")
                db.execSQL("ALTER TABLE cached_private_messages ADD COLUMN attachmentFileName TEXT")
                db.execSQL("ALTER TABLE cached_private_messages ADD COLUMN attachmentMimeType TEXT")
                db.execSQL("ALTER TABLE cached_private_messages ADD COLUMN attachmentFileSize INTEGER")
            }
        }

        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_private_attachment_outbox (" +
                        "accountId TEXT NOT NULL, clientNonce TEXT NOT NULL, conversationId TEXT NOT NULL, " +
                        "fileName TEXT NOT NULL, mimeType TEXT NOT NULL, bytes BLOB NOT NULL, " +
                        "createdAt INTEGER NOT NULL, status TEXT NOT NULL, " +
                        "PRIMARY KEY(accountId, clientNonce))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_private_attachment_outbox_accountId_conversationId_createdAt " +
                        "ON cached_private_attachment_outbox(accountId, conversationId, createdAt)"
                )
            }
        }

        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN attachmentId TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN attachmentFileName TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN attachmentMimeType TEXT")
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN attachmentFileSize INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS cached_group_attachment_outbox (" +
                        "accountId TEXT NOT NULL, clientNonce TEXT NOT NULL, groupId TEXT NOT NULL, " +
                        "fileName TEXT NOT NULL, mimeType TEXT NOT NULL, bytes BLOB NOT NULL, " +
                        "createdAt INTEGER NOT NULL, status TEXT NOT NULL, " +
                        "PRIMARY KEY(accountId, clientNonce))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cached_group_attachment_outbox_accountId_groupId_createdAt " +
                        "ON cached_group_attachment_outbox(accountId, groupId, createdAt)"
                )
            }
        }
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN pinnedAt INTEGER")
            }
        }
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN topicId TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS cached_group_chat_topics (id TEXT NOT NULL PRIMARY KEY, groupId TEXT NOT NULL, rootMessageId TEXT NOT NULL, title TEXT NOT NULL, createdBy TEXT NOT NULL, createdAt INTEGER NOT NULL, lastActivityAt INTEGER NOT NULL, closedAt INTEGER, messageCount INTEGER NOT NULL, rootSenderName TEXT NOT NULL, rootText TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_cached_group_chat_topics_groupId_lastActivityAt ON cached_group_chat_topics(groupId, lastActivityAt)")
            }
        }
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chat_messages ADD COLUMN attachmentDurationMs INTEGER")
                db.execSQL("ALTER TABLE cached_group_attachment_outbox ADD COLUMN durationMs INTEGER")
            }
        }
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cached_homeworks_v2` (" +
                        "`id` TEXT NOT NULL, `groupId` TEXT NOT NULL, `subjectId` TEXT NOT NULL, " +
                        "`subjectName` TEXT NOT NULL, `subjectIcon` TEXT, `colorHex` TEXT, " +
                        "`title` TEXT NOT NULL, `details` TEXT, `studyDate` TEXT NOT NULL, " +
                        "`dueDate` TEXT NOT NULL, `dueAt` INTEGER, `homeworkMode` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `hwStatus` TEXT NOT NULL, `studentStatus` TEXT NOT NULL, " +
                        "`isNew` INTEGER NOT NULL, `isLate` INTEGER NOT NULL, `questionCount` INTEGER NOT NULL, " +
                        "`totalPoints` REAL NOT NULL, `durationMinutes` INTEGER, `maxAttempts` INTEGER NOT NULL, " +
                        "`attemptsUsed` INTEGER NOT NULL, `allowRetry` INTEGER NOT NULL, `allowLateSubmission` INTEGER NOT NULL, " +
                        "`allowResubmission` INTEGER NOT NULL, `allowMultipleFiles` INTEGER NOT NULL, " +
                        "`resultVisibility` TEXT NOT NULL, `publishedAt` INTEGER, `submittedAt` INTEGER, " +
                        "`approvedScore` REAL, `approvedPercentage` REAL, `gradeVisible` INTEGER NOT NULL, " +
                        "`mediaUrlsJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `homework_attempt_drafts` (" +
                        "`attemptId` TEXT NOT NULL, `homeworkId` TEXT NOT NULL, `studentId` TEXT NOT NULL, " +
                        "`answersJson` TEXT NOT NULL, `syncState` TEXT NOT NULL, `idempotencyKey` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`attemptId`, `homeworkId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `homework_composer_drafts` (" +
                        "`draftId` TEXT NOT NULL, `teacherId` TEXT NOT NULL, `groupId` TEXT NOT NULL, " +
                        "`subjectId` TEXT NOT NULL, `stepIndex` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`draftId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `student_content_progress` (" +
                        "`contentId` TEXT NOT NULL, `studentId` TEXT NOT NULL, `groupId` TEXT NOT NULL, " +
                        "`progressPercent` REAL NOT NULL, `viewedPagesCount` INTEGER NOT NULL, " +
                        "`totalPagesCount` INTEGER NOT NULL, `isCompleted` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`contentId`, `studentId`))"
                )
            }
        }
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cached_homeworks_v2_new` (" +
                        "`id` TEXT NOT NULL, `studentId` TEXT NOT NULL, `groupId` TEXT NOT NULL, `subjectId` TEXT NOT NULL, " +
                        "`subjectName` TEXT NOT NULL, `subjectIcon` TEXT, `colorHex` TEXT, " +
                        "`title` TEXT NOT NULL, `details` TEXT, `studyDate` TEXT NOT NULL, " +
                        "`dueDate` TEXT NOT NULL, `dueAt` INTEGER, `availableFrom` INTEGER, `homeworkMode` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `hwStatus` TEXT NOT NULL, `studentStatus` TEXT NOT NULL, " +
                        "`isNew` INTEGER NOT NULL, `isLate` INTEGER NOT NULL, `questionCount` INTEGER NOT NULL, " +
                        "`totalPoints` REAL NOT NULL, `durationMinutes` INTEGER, `maxAttempts` INTEGER NOT NULL, " +
                        "`attemptsUsed` INTEGER NOT NULL, `allowRetry` INTEGER NOT NULL, `allowLateSubmission` INTEGER NOT NULL, " +
                        "`allowResubmission` INTEGER NOT NULL, `allowMultipleFiles` INTEGER NOT NULL, " +
                        "`resultVisibility` TEXT NOT NULL, `versionNumber` INTEGER, `publishedAt` INTEGER, `submittedAt` INTEGER, " +
                        "`approvedScore` REAL, `approvedPercentage` REAL, `gradeVisible` INTEGER NOT NULL, " +
                        "`offlinePendingSync` INTEGER NOT NULL, `mediaUrlsJson` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`, `studentId`))"
                )
                db.execSQL(
                    "INSERT INTO `cached_homeworks_v2_new` (" +
                        "`id`, `studentId`, `groupId`, `subjectId`, `subjectName`, `subjectIcon`, `colorHex`, " +
                        "`title`, `details`, `studyDate`, `dueDate`, `dueAt`, `availableFrom`, `homeworkMode`, " +
                        "`kind`, `hwStatus`, `studentStatus`, `isNew`, `isLate`, `questionCount`, `totalPoints`, " +
                        "`durationMinutes`, `maxAttempts`, `attemptsUsed`, `allowRetry`, `allowLateSubmission`, " +
                        "`allowResubmission`, `allowMultipleFiles`, `resultVisibility`, `versionNumber`, " +
                        "`publishedAt`, `submittedAt`, `approvedScore`, `approvedPercentage`, `gradeVisible`, " +
                        "`offlinePendingSync`, `mediaUrlsJson`, `updatedAt`" +
                        ") SELECT " +
                        "`id`, '', `groupId`, `subjectId`, `subjectName`, `subjectIcon`, `colorHex`, " +
                        "`title`, `details`, `studyDate`, `dueDate`, `dueAt`, NULL, `homeworkMode`, " +
                        "`kind`, `hwStatus`, `studentStatus`, `isNew`, `isLate`, `questionCount`, `totalPoints`, " +
                        "`durationMinutes`, `maxAttempts`, `attemptsUsed`, `allowRetry`, `allowLateSubmission`, " +
                        "`allowResubmission`, `allowMultipleFiles`, `resultVisibility`, NULL, " +
                        "`publishedAt`, `submittedAt`, `approvedScore`, `approvedPercentage`, `gradeVisible`, " +
                        "0, `mediaUrlsJson`, `updatedAt` " +
                        "FROM `cached_homeworks_v2`"
                )
                db.execSQL("DROP TABLE `cached_homeworks_v2`")
                db.execSQL("ALTER TABLE `cached_homeworks_v2_new` RENAME TO `cached_homeworks_v2`")

                db.execSQL("ALTER TABLE `homework_attempt_drafts` ADD COLUMN `versionNumber` INTEGER")
                db.execSQL("ALTER TABLE `homework_attempt_drafts` ADD COLUMN `attemptNumber` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `homework_attempt_drafts` ADD COLUMN `queuedAt` INTEGER")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `handwritten_submission_queue` (" +
                        "`idempotencyKey` TEXT NOT NULL, `homeworkId` TEXT NOT NULL, `studentId` TEXT NOT NULL, " +
                        "`localFilePathsJson` TEXT NOT NULL, `studentNote` TEXT, `syncState` TEXT NOT NULL, " +
                        "`lastError` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`idempotencyKey`))"
                )

                db.execSQL("ALTER TABLE `student_content_progress` ADD COLUMN `progressStage` TEXT NOT NULL DEFAULT 'OPENED'")
                db.execSQL("ALTER TABLE `student_content_progress` ADD COLUMN `completionPolicy` TEXT NOT NULL DEFAULT 'SERVER_VERIFIED_PAGES'")
                db.execSQL("ALTER TABLE `student_content_progress` ADD COLUMN `lastVerifiedPageId` TEXT")
                db.execSQL("ALTER TABLE `student_content_progress` ADD COLUMN `verifiedPageIdsJson` TEXT NOT NULL DEFAULT '[]'")
            }
        }

        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tanboard_boards` (" +
                        "`id` TEXT NOT NULL, `ownerId` TEXT NOT NULL, `groupId` TEXT, `subjectId` TEXT, " +
                        "`title` TEXT NOT NULL, `snapshotJson` TEXT NOT NULL, `pageCount` INTEGER NOT NULL, " +
                        "`version` INTEGER NOT NULL, `isSynced` INTEGER NOT NULL, `isLocalOnly` INTEGER NOT NULL, " +
                        "`hasConflict` INTEGER NOT NULL, `activeSessionId` TEXT, `shareMode` TEXT, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tanboard_pending_ops` (" +
                        "`clientOpId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `boardId` TEXT NOT NULL, " +
                        "`opType` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `baseVersion` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`clientOpId`))"
                )
            }
        }

        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Catalog v2 snapshot, families, editions, legacy mapping, preferences, flags, and downloaded files.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_catalog_snapshots` (" +
                        "`snapshotId` TEXT NOT NULL, `schemaVersion` INTEGER NOT NULL, `catalogVersion` TEXT NOT NULL, " +
                        "`generatedAt` TEXT NOT NULL, `contentHash` TEXT NOT NULL, `etag` TEXT, `lastModified` TEXT, " +
                        "`releaseTag` TEXT, `totalFamilies` INTEGER NOT NULL, `totalEditions` INTEGER NOT NULL, " +
                        "`needsReviewCount` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `isPreviousValid` INTEGER NOT NULL, " +
                        "`downloadedAt` INTEGER NOT NULL, `validationSummary` TEXT NOT NULL, PRIMARY KEY(`snapshotId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_catalog_snapshots_isActive` ON `book_catalog_snapshots` (`isActive`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_catalog_snapshots_isPreviousValid` ON `book_catalog_snapshots` (`isPreviousValid`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_families` (" +
                        "`bookFamilyId` TEXT NOT NULL, `curriculum` TEXT NOT NULL, `gradeId` INTEGER NOT NULL, " +
                        "`track` TEXT NOT NULL, `subjectId` TEXT NOT NULL, `subjectNameAr` TEXT NOT NULL, " +
                        "`subjectNameEn` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `titleAr` TEXT NOT NULL, " +
                        "`titleEn` TEXT NOT NULL, `partNumber` INTEGER, `bookType` TEXT NOT NULL, " +
                        "`language` TEXT NOT NULL, `status` TEXT NOT NULL, `snapshotId` TEXT NOT NULL, " +
                        "PRIMARY KEY(`bookFamilyId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_snapshotId` ON `book_families` (`snapshotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_gradeId_subjectId` ON `book_families` (`gradeId`, `subjectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_track` ON `book_families` (`track`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_editions` (" +
                        "`editionId` TEXT NOT NULL, `bookFamilyId` TEXT NOT NULL, `legacyBookId` TEXT, " +
                        "`editionLabel` TEXT NOT NULL, `title` TEXT NOT NULL, `originalTitle` TEXT NOT NULL, " +
                        "`titleEn` TEXT, `publicationYear` INTEGER, `curriculumYear` TEXT, `track` TEXT NOT NULL, " +
                        "`gradeId` INTEGER NOT NULL, `subjectId` TEXT NOT NULL, `subjectName` TEXT NOT NULL, " +
                        "`subjectIcon` TEXT NOT NULL, `partNumber` INTEGER, `bookType` TEXT NOT NULL, " +
                        "`originalFileName` TEXT, `sourceName` TEXT, `downloadUrl` TEXT NOT NULL, " +
                        "`sizeBytes` INTEGER NOT NULL, `sha256` TEXT, `pageCount` INTEGER NOT NULL, " +
                        "`language` TEXT NOT NULL, `coverUrl` TEXT, `reviewStatus` TEXT NOT NULL, " +
                        "`reviewReason` TEXT, `needsReview` INTEGER NOT NULL, `releaseTag` TEXT, " +
                        "`isDefault` INTEGER NOT NULL, `previousEditionId` TEXT, `supersededByEditionId` TEXT, " +
                        "`updatedAt` TEXT, `snapshotId` TEXT NOT NULL, PRIMARY KEY(`editionId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_bookFamilyId` ON `book_editions` (`bookFamilyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_snapshotId` ON `book_editions` (`snapshotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_gradeId_subjectId` ON `book_editions` (`gradeId`, `subjectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_publicationYear` ON `book_editions` (`publicationYear`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_sha256` ON `book_editions` (`sha256`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `legacy_book_id_mappings` (" +
                        "`legacyBookId` TEXT NOT NULL, `confirmedEditionId` TEXT, `mappingStatus` TEXT NOT NULL, " +
                        "`reason` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`legacyBookId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_legacy_book_id_mappings_confirmedEditionId` ON `legacy_book_id_mappings` (`confirmedEditionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_legacy_book_id_mappings_mappingStatus` ON `legacy_book_id_mappings` (`mappingStatus`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_book_edition_preferences` (" +
                        "`userId` TEXT NOT NULL, `bookFamilyId` TEXT NOT NULL, `selectedEditionId` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`userId`, `bookFamilyId`))"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_book_flags` (" +
                        "`userId` TEXT NOT NULL, `editionId` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, " +
                        "`isPinnedOffline` INTEGER NOT NULL, `lastOpenedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`userId`, `editionId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_book_flags_userId_isFavorite` ON `user_book_flags` (`userId`, `isFavorite`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_book_flags_userId_lastOpenedAt` ON `user_book_flags` (`userId`, `lastOpenedAt`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `downloaded_edition_files` (" +
                        "`editionId` TEXT NOT NULL, `localPath` TEXT NOT NULL, `sha256` TEXT, " +
                        "`sizeBytes` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isPinnedOffline` INTEGER NOT NULL, " +
                        "`lastAccessedAt` INTEGER NOT NULL, `verificationStatus` TEXT NOT NULL, " +
                        "`verifiedAt` INTEGER NOT NULL, `failureReason` TEXT, PRIMARY KEY(`editionId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_edition_files_sha256` ON `downloaded_edition_files` (`sha256`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloaded_edition_files_verificationStatus` ON `downloaded_edition_files` (`verificationStatus`)")

                // 2. Rebuild book_reading_state with composite PK(userId, bookId), quarantining legacy rows safely.
                val readingCols = mutableSetOf<String>()
                db.query("PRAGMA table_info(`book_reading_state`)").use { c ->
                    while (c.moveToNext()) readingCols.add(c.getString(1))
                }
                if (!readingCols.contains("userId") || !readingCols.contains("editionId")) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `book_reading_state_v34` (" +
                            "`bookId` TEXT NOT NULL, `lastPage` INTEGER NOT NULL, `zoom` REAL NOT NULL, " +
                            "`theme` TEXT NOT NULL, `totalStudySeconds` INTEGER NOT NULL, `uniquePagesCount` INTEGER NOT NULL, " +
                            "`lastReadAt` INTEGER NOT NULL, `userId` TEXT NOT NULL DEFAULT '__legacy_unassigned__', " +
                            "`editionId` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`userId`, `bookId`))"
                    )
                    if (readingCols.isNotEmpty()) {
                        db.execSQL(
                            "INSERT OR IGNORE INTO `book_reading_state_v34` " +
                                "(`bookId`, `lastPage`, `zoom`, `theme`, `totalStudySeconds`, `uniquePagesCount`, `lastReadAt`, `userId`, `editionId`) " +
                                "SELECT `bookId`, `lastPage`, `zoom`, `theme`, `totalStudySeconds`, `uniquePagesCount`, `lastReadAt`, '__legacy_unassigned__', '' " +
                                "FROM `book_reading_state`"
                        )
                    }
                    db.execSQL("DROP TABLE IF EXISTS `book_reading_state`")
                    db.execSQL("ALTER TABLE `book_reading_state_v34` RENAME TO `book_reading_state`")
                }

                // 3. Add non-destructive userId/editionId isolation columns to all annotation & extraction tables.
                val scopedTables = listOf("book_drawings", "book_bookmarks", "book_notes", "book_vocabulary")
                for (tbl in scopedTables) {
                    try {
                        db.execSQL("ALTER TABLE `$tbl` ADD COLUMN `userId` TEXT NOT NULL DEFAULT '__legacy_unassigned__'")
                    } catch (_: Exception) {}
                    try {
                        db.execSQL("ALTER TABLE `$tbl` ADD COLUMN `editionId` TEXT NOT NULL DEFAULT ''")
                    } catch (_: Exception) {}
                }
                try {
                    db.execSQL("ALTER TABLE `book_extracted_pages` ADD COLUMN `editionId` TEXT NOT NULL DEFAULT ''")
                } catch (_: Exception) {}
            }
        }
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Rebuild book_families with composite PRIMARY KEY(bookFamilyId, snapshotId), preserving all rows.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_families_v35` (" +
                        "`bookFamilyId` TEXT NOT NULL, `curriculum` TEXT NOT NULL, `gradeId` INTEGER NOT NULL, " +
                        "`track` TEXT NOT NULL, `subjectId` TEXT NOT NULL, `subjectNameAr` TEXT NOT NULL, " +
                        "`subjectNameEn` TEXT NOT NULL, `subjectIcon` TEXT NOT NULL, `titleAr` TEXT NOT NULL, " +
                        "`titleEn` TEXT NOT NULL, `partNumber` INTEGER, `bookType` TEXT NOT NULL, " +
                        "`language` TEXT NOT NULL, `status` TEXT NOT NULL, `snapshotId` TEXT NOT NULL, " +
                        "PRIMARY KEY(`bookFamilyId`, `snapshotId`))"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO `book_families_v35` (" +
                        "`bookFamilyId`, `curriculum`, `gradeId`, `track`, `subjectId`, `subjectNameAr`, " +
                        "`subjectNameEn`, `subjectIcon`, `titleAr`, `titleEn`, `partNumber`, `bookType`, " +
                        "`language`, `status`, `snapshotId`) " +
                        "SELECT `bookFamilyId`, `curriculum`, `gradeId`, `track`, `subjectId`, `subjectNameAr`, " +
                        "`subjectNameEn`, `subjectIcon`, `titleAr`, `titleEn`, `partNumber`, `bookType`, " +
                        "`language`, `status`, `snapshotId` FROM `book_families`"
                )
                db.execSQL("DROP TABLE `book_families`")
                db.execSQL("ALTER TABLE `book_families_v35` RENAME TO `book_families`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_snapshotId` ON `book_families` (`snapshotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_gradeId_subjectId` ON `book_families` (`gradeId`, `subjectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_families_track` ON `book_families` (`track`)")

                // 2. Rebuild book_editions with composite PRIMARY KEY(editionId, snapshotId), preserving all rows.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_editions_v35` (" +
                        "`editionId` TEXT NOT NULL, `bookFamilyId` TEXT NOT NULL, `legacyBookId` TEXT, " +
                        "`editionLabel` TEXT NOT NULL, `title` TEXT NOT NULL, `originalTitle` TEXT NOT NULL, " +
                        "`titleEn` TEXT, `publicationYear` INTEGER, `curriculumYear` TEXT, `track` TEXT NOT NULL, " +
                        "`gradeId` INTEGER NOT NULL, `subjectId` TEXT NOT NULL, `subjectName` TEXT NOT NULL, " +
                        "`subjectIcon` TEXT NOT NULL, `partNumber` INTEGER, `bookType` TEXT NOT NULL, " +
                        "`originalFileName` TEXT, `sourceName` TEXT, `downloadUrl` TEXT NOT NULL, " +
                        "`sizeBytes` INTEGER NOT NULL, `sha256` TEXT, `pageCount` INTEGER NOT NULL, " +
                        "`language` TEXT NOT NULL, `coverUrl` TEXT, `reviewStatus` TEXT NOT NULL, " +
                        "`reviewReason` TEXT, `needsReview` INTEGER NOT NULL, `releaseTag` TEXT, " +
                        "`isDefault` INTEGER NOT NULL, `previousEditionId` TEXT, `supersededByEditionId` TEXT, " +
                        "`updatedAt` TEXT, `snapshotId` TEXT NOT NULL, PRIMARY KEY(`editionId`, `snapshotId`))"
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO `book_editions_v35` (" +
                        "`editionId`, `bookFamilyId`, `legacyBookId`, `editionLabel`, `title`, `originalTitle`, " +
                        "`titleEn`, `publicationYear`, `curriculumYear`, `track`, `gradeId`, `subjectId`, `subjectName`, " +
                        "`subjectIcon`, `partNumber`, `bookType`, `originalFileName`, `sourceName`, `downloadUrl`, " +
                        "`sizeBytes`, `sha256`, `pageCount`, `language`, `coverUrl`, `reviewStatus`, `reviewReason`, " +
                        "`needsReview`, `releaseTag`, `isDefault`, `previousEditionId`, `supersededByEditionId`, " +
                        "`updatedAt`, `snapshotId`) " +
                        "SELECT `editionId`, `bookFamilyId`, `legacyBookId`, `editionLabel`, `title`, `originalTitle`, " +
                        "`titleEn`, `publicationYear`, `curriculumYear`, `track`, `gradeId`, `subjectId`, `subjectName`, " +
                        "`subjectIcon`, `partNumber`, `bookType`, `originalFileName`, `sourceName`, `downloadUrl`, " +
                        "`sizeBytes`, `sha256`, `pageCount`, `language`, `coverUrl`, `reviewStatus`, `reviewReason`, " +
                        "`needsReview`, `releaseTag`, `isDefault`, `previousEditionId`, `supersededByEditionId`, " +
                        "`updatedAt`, `snapshotId` FROM `book_editions`"
                )
                db.execSQL("DROP TABLE `book_editions`")
                db.execSQL("ALTER TABLE `book_editions_v35` RENAME TO `book_editions`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_bookFamilyId` ON `book_editions` (`bookFamilyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_snapshotId` ON `book_editions` (`snapshotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_gradeId_subjectId` ON `book_editions` (`gradeId`, `subjectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_publicationYear` ON `book_editions` (`publicationYear`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_editions_sha256` ON `book_editions` (`sha256`)")

                // 3. Create per-snapshot legacy mappings history table and seed from active snapshot if present.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `snapshot_legacy_book_mappings` (" +
                        "`snapshotId` TEXT NOT NULL, `legacyBookId` TEXT NOT NULL, `confirmedEditionId` TEXT, " +
                        "`mappingStatus` TEXT NOT NULL, `reason` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`snapshotId`, `legacyBookId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_snapshot_legacy_book_mappings_snapshotId` ON `snapshot_legacy_book_mappings` (`snapshotId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_snapshot_legacy_book_mappings_confirmedEditionId` ON `snapshot_legacy_book_mappings` (`confirmedEditionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_snapshot_legacy_book_mappings_mappingStatus` ON `snapshot_legacy_book_mappings` (`mappingStatus`)")

                var activeSnapshotId: String? = null
                db.query("SELECT `snapshotId` FROM `book_catalog_snapshots` WHERE `isActive` = 1 LIMIT 1").use { c ->
                    if (c.moveToFirst()) activeSnapshotId = c.getString(0)
                }
                if (!activeSnapshotId.isNullOrBlank()) {
                    db.execSQL(
                        "INSERT OR IGNORE INTO `snapshot_legacy_book_mappings` " +
                            "(`snapshotId`, `legacyBookId`, `confirmedEditionId`, `mappingStatus`, `reason`, `createdAt`) " +
                            "SELECT ?, `legacyBookId`, `confirmedEditionId`, `mappingStatus`, `reason`, `createdAt` " +
                            "FROM `legacy_book_id_mappings`",
                        arrayOf(activeSnapshotId)
                    )
                }
            }
        }

        fun getInstance(context: Context): TanweerDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    TanweerDatabase::class.java,
                    "tanweer_local.db"
                )
                    .addMigrations(
                        MIGRATION_PRESERVE_ALL,
                        *MIGRATIONS_FROM_LEGACY_VERSIONS,
                        MIGRATION_10_11,
                        MIGRATION_10_12,
                        MIGRATION_11_12,
                        MIGRATION_12_13,
                        MIGRATION_13_14,
                        MIGRATION_14_15,
                        MIGRATION_15_16,
                        MIGRATION_16_17,
                        MIGRATION_17_18,
                        MIGRATION_18_19,
                        MIGRATION_19_20,
                        MIGRATION_20_21,
                        MIGRATION_21_22,
                        MIGRATION_22_23,
                        MIGRATION_23_24,
                        MIGRATION_24_25,
                        MIGRATION_25_26,
                        MIGRATION_26_27,
                        MIGRATION_27_28,
                        MIGRATION_28_29,
                        MIGRATION_29_30,
                        MIGRATION_30_31,
                        MIGRATION_31_32,
                        MIGRATION_32_33,
                        MIGRATION_33_34,
                        MIGRATION_34_35,
                    )
                    // Never silently erase a user's academic cache on an app downgrade.
                    // Unsupported schema transitions must fail visibly until a preserving
                    // migration is provided for the target database version.
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
