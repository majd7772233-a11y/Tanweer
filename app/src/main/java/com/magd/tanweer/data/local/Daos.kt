package com.magd.tanweer.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {
    @Query("SELECT * FROM cached_user LIMIT 1")
    fun getUser(): Flow<UserEntity?>

    @Query("SELECT * FROM cached_user LIMIT 1")
    suspend fun getUserSync(): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Query("DELETE FROM cached_user")
    suspend fun clearUser()
}

@Dao
interface GroupDao {
    @Query("SELECT * FROM cached_groups")
    fun getGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM cached_groups WHERE isDiscoverable = 0")
    fun getMyGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM cached_groups WHERE isDiscoverable = 0")
    suspend fun getMyGroupsSync(): List<GroupEntity>

    @Query("SELECT * FROM cached_groups WHERE isDiscoverable = 1")
    fun getDiscoverGroups(): Flow<List<GroupEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroups(groups: List<GroupEntity>)

    @Query("DELETE FROM cached_groups")
    suspend fun clearGroups()
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM cached_schedule_slots WHERE groupId = :groupId ORDER BY dayOfWeek ASC, slotOrder ASC")
    fun getSlots(groupId: String): Flow<List<ScheduleSlotEntity>>

    @Query("SELECT * FROM cached_schedule_slots WHERE groupId = :groupId AND dayOfWeek = :dayOfWeek ORDER BY slotOrder ASC")
    fun getSlotsForDay(groupId: String, dayOfWeek: Int): Flow<List<ScheduleSlotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSlots(slots: List<ScheduleSlotEntity>)

    @Query("DELETE FROM cached_schedule_slots WHERE groupId = :groupId AND dayOfWeek = :dayOfWeek AND slotOrder = :slotOrder")
    suspend fun deleteSlot(groupId: String, dayOfWeek: Int, slotOrder: Int)

    @Query("DELETE FROM cached_schedule_slots WHERE id = :id")
    suspend fun deleteSlotById(id: String)

    @Query("SELECT * FROM cached_schedule_slots WHERE id = :id LIMIT 1")
    suspend fun getSlotById(id: String): ScheduleSlotEntity?

    @Query("DELETE FROM cached_schedule_slots WHERE groupId = :groupId")
    suspend fun clearSlots(groupId: String)

    @Query("SELECT * FROM cached_schedule_slots WHERE groupId = :groupId")
    suspend fun getSlotsSync(groupId: String): List<ScheduleSlotEntity>

    /**
     * Atomically replaces a server snapshot while retaining local slot mutations.
     * If the app process is killed during sync, Room rolls back the whole replacement
     * instead of leaving the schedule table empty after the DELETE.
     */
    @Transaction
    suspend fun reconcileGroupSchedule(groupId: String, serverSlots: List<ScheduleSlotEntity>) {
        val localMutations = getSlotsSync(groupId).filter { it.syncStatus != "SYNCED" }
        clearSlots(groupId)
        if (serverSlots.isNotEmpty()) insertSlots(serverSlots)
        if (localMutations.isNotEmpty()) insertSlots(localMutations)
    }
}

@Dao
interface ContentDao {
    @Query("SELECT * FROM cached_contents ORDER BY studyDate DESC, createdAt DESC")
    fun getAllHistoricalContents(): Flow<List<ContentEntity>>

    @Query("SELECT * FROM cached_contents WHERE groupId = :groupId ORDER BY studyDate DESC, createdAt DESC")
    fun getAllContents(groupId: String): Flow<List<ContentEntity>>

    @Query("SELECT * FROM cached_contents WHERE groupId = :groupId AND studyDate = :date ORDER BY createdAt ASC")
    fun getContentsByDate(groupId: String, date: String): Flow<List<ContentEntity>>

    @Query("SELECT * FROM cached_contents WHERE groupId = :groupId AND subjectId = :subjectId ORDER BY studyDate DESC, createdAt DESC")
    fun getContentsBySubject(groupId: String, subjectId: String): Flow<List<ContentEntity>>

    @Query("SELECT * FROM cached_contents WHERE groupId = :groupId AND (title LIKE '%' || :query || '%' OR subjectName LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%') ORDER BY studyDate DESC")
    fun searchContents(groupId: String, query: String): Flow<List<ContentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContents(contents: List<ContentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContent(content: ContentEntity)

    @Query("DELETE FROM cached_contents WHERE id = :id")
    suspend fun deleteContentById(id: String)

    @Query("UPDATE cached_contents SET syncStatus = :status WHERE id = :id")
    suspend fun updateSyncStatus(id: String, status: String)

    @Query("UPDATE cached_contents SET mediaUrlsJson = :mediaJson, syncStatus = :status WHERE id = :id")
    suspend fun updateMediaAndSyncStatus(id: String, mediaJson: String, status: String)

    @Query("SELECT * FROM cached_contents WHERE id = :id LIMIT 1")
    suspend fun getContentById(id: String): ContentEntity?

    @Transaction
    suspend fun replaceContentId(oldId: String, newEntity: ContentEntity) {
        deleteContentById(oldId)
        insertContent(newEntity)
    }

    @Query("DELETE FROM cached_contents WHERE groupId = :groupId")
    suspend fun clearContents(groupId: String)

    @Query("DELETE FROM cached_contents WHERE groupId = :groupId AND studyDate = :date AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedContentsForDate(groupId: String, date: String)

    @Query("DELETE FROM cached_contents WHERE groupId = :groupId AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedContents(groupId: String)

    @Query("SELECT * FROM cached_contents WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun getPendingContents(groupId: String): List<ContentEntity>

    @Query("SELECT * FROM cached_contents WHERE syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun getAllPendingContents(): List<ContentEntity>

    @Query("SELECT COUNT(*) FROM cached_contents WHERE authorName = :authorName AND studyDate BETWEEN :startDate AND :endDate")
    fun countContentsForAuthorBetween(authorName: String, startDate: String, endDate: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM cached_contents WHERE ((createdBy != '' AND createdBy = :userId) OR (createdBy = '' AND authorName = :authorName)) AND studyDate BETWEEN :startDate AND :endDate")
    fun countContentsForUserBetween(userId: String, authorName: String, startDate: String, endDate: String): Flow<Int>
}

@Dao
interface HomeworkDao {
    @Query("SELECT * FROM cached_homeworks ORDER BY dueDate ASC")
    fun getAllHistoricalHomeworks(): Flow<List<HomeworkEntity>>

    @Query("SELECT id FROM cached_homeworks")
    suspend fun getAllHomeworkIds(): List<String>

    @Query("SELECT * FROM cached_homeworks WHERE groupId = :groupId ORDER BY dueDate ASC")
    fun getHomeworks(groupId: String): Flow<List<HomeworkEntity>>

    @Query("SELECT * FROM cached_homeworks WHERE groupId = :groupId AND (studyDate = :date OR dueDate = :date)")
    fun getHomeworksByDate(groupId: String, date: String): Flow<List<HomeworkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHomeworks(homeworks: List<HomeworkEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHomework(homework: HomeworkEntity)

    @Query("UPDATE cached_homeworks SET syncStatus = :status WHERE id = :id")
    suspend fun updateSyncStatus(id: String, status: String)

    @Query("SELECT * FROM cached_homeworks WHERE id = :id LIMIT 1")
    suspend fun getHomeworkById(id: String): HomeworkEntity?

    @Query("DELETE FROM cached_homeworks WHERE id = :id")
    suspend fun deleteHomeworkById(id: String)

    @Query("DELETE FROM cached_homeworks WHERE groupId = :groupId AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedHomeworks(groupId: String)

    @Query("SELECT * FROM cached_homeworks WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun getPendingHomeworks(groupId: String): List<HomeworkEntity>

    @Query("DELETE FROM cached_homeworks WHERE groupId = :groupId AND (studyDate = :date OR dueDate = :date) AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedHomeworksForDate(groupId: String, date: String)

    @Query("DELETE FROM cached_homeworks WHERE groupId = :groupId AND (studyDate LIKE :monthPrefix || '%' OR dueDate LIKE :monthPrefix || '%') AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedHomeworksForMonth(groupId: String, monthPrefix: String)

    @Query("SELECT * FROM cached_homework_completions WHERE userId = :userId")
    fun getCompletionsForUser(userId: String): Flow<List<HomeworkCompletionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCompletion(completion: HomeworkCompletionEntity)

    @Query("DELETE FROM cached_homework_completions WHERE homeworkId = :homeworkId AND userId = :userId")
    suspend fun deleteCompletion(homeworkId: String, userId: String)

    @Query("DELETE FROM cached_homework_completions WHERE homeworkId = :homeworkId")
    suspend fun deleteCompletionsForHomework(homeworkId: String)

    @Query("UPDATE cached_homework_completions SET homeworkId = :newId WHERE homeworkId = :oldId")
    suspend fun updateCompletionHomeworkId(oldId: String, newId: String)

    @Transaction
    suspend fun replaceHomeworkId(oldId: String, newEntity: HomeworkEntity) {
        deleteHomeworkById(oldId)
        insertHomework(newEntity)
        updateCompletionHomeworkId(oldId, newEntity.id)
    }

    @Query("DELETE FROM cached_homework_completions WHERE userId = :userId")
    suspend fun clearCompletionsForUser(userId: String)

    @Query("DELETE FROM cached_homeworks WHERE groupId = :groupId")
    suspend fun clearHomeworks(groupId: String)
}

@Dao
interface ExamDao {
    @Query("SELECT * FROM cached_exams WHERE syncStatus = 'SYNCED' ORDER BY examDate ASC")
    fun getAllHistoricalExams(): Flow<List<ExamEntity>>

    @Query("SELECT id FROM cached_exams")
    suspend fun getAllExamIds(): List<String>

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND syncStatus = 'SYNCED' ORDER BY examDate ASC")
    fun getExams(groupId: String): Flow<List<ExamEntity>>

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND examDate = :date AND syncStatus = 'SYNCED'")
    fun getExamsByDate(groupId: String, date: String): Flow<List<ExamEntity>>

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'LOCAL') ORDER BY examDate ASC")
    fun getLocalPendingExams(groupId: String): Flow<List<ExamEntity>>

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND syncStatus = 'FAILED' ORDER BY examDate ASC")
    fun getFailedExams(groupId: String): Flow<List<ExamEntity>>

    @Query("SELECT * FROM cached_exams WHERE id = :id LIMIT 1")
    suspend fun getExamById(id: String): ExamEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExams(exams: List<ExamEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExam(exam: ExamEntity)

    @Query("UPDATE cached_exams SET isCompleted = :isCompleted WHERE id = :id")
    suspend fun updateExamCompletion(id: String, isCompleted: Boolean)

    @Query("UPDATE cached_exams SET syncStatus = :status WHERE id = :id")
    suspend fun updateSyncStatus(id: String, status: String)

    @Query("DELETE FROM cached_exams WHERE id = :id")
    suspend fun deleteExamById(id: String)

    @Transaction
    suspend fun replaceExamId(oldId: String, newEntity: ExamEntity) {
        deleteExamById(oldId)
        insertExam(newEntity)
    }

    @Query("DELETE FROM cached_exams WHERE groupId = :groupId AND syncStatus NOT IN ('PENDING', 'SYNCING', 'LOCAL', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedExams(groupId: String)

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'LOCAL', 'FAILED', 'DELETE_PENDING')")
    suspend fun getPendingExams(groupId: String): List<ExamEntity>

    @Query("SELECT * FROM cached_exams WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'LOCAL', 'DELETE_PENDING')")
    suspend fun getExamSnapshotPreservationRows(groupId: String): List<ExamEntity>

    @Query("DELETE FROM cached_exams WHERE groupId = :groupId AND examDate = :date AND syncStatus NOT IN ('PENDING', 'SYNCING', 'LOCAL', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedExamsForDate(groupId: String, date: String)

    @Query("DELETE FROM cached_exams WHERE groupId = :groupId AND examDate LIKE :monthPrefix || '%' AND syncStatus NOT IN ('PENDING', 'SYNCING', 'LOCAL', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedExamsForMonth(groupId: String, monthPrefix: String)

    @Query("DELETE FROM cached_exams WHERE groupId = :groupId")
    suspend fun clearExams(groupId: String)
}

@Dao
interface EventDao {
    @Query("SELECT * FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') ORDER BY eventDate ASC")
    fun getEvents(groupId: String): Flow<List<EventEntity>>

    @Query("SELECT * FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') AND eventDate = :date")
    fun getEventsByDate(groupId: String, date: String): Flow<List<EventEntity>>

    @Query("SELECT * FROM cached_events WHERE id = :id LIMIT 1")
    suspend fun getEventById(id: String): EventEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<EventEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: EventEntity)

    @Query("UPDATE cached_events SET syncStatus = :status WHERE id = :id")
    suspend fun updateSyncStatus(id: String, status: String)

    @Query("DELETE FROM cached_events WHERE id = :id")
    suspend fun deleteEventById(id: String)

    @Transaction
    suspend fun replaceEventId(oldId: String, newEntity: EventEntity) {
        deleteEventById(oldId)
        insertEvent(newEntity)
    }

    @Query("DELETE FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedEvents(groupId: String)

    @Query("SELECT * FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') AND syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun getPendingEvents(groupId: String): List<EventEntity>

    @Query("DELETE FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') AND eventDate = :date AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedEventsForDate(groupId: String, date: String)

    @Query("DELETE FROM cached_events WHERE (groupId = :groupId OR groupId = 'all') AND eventDate LIKE :monthPrefix || '%' AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING')")
    suspend fun clearSyncedEventsForMonth(groupId: String, monthPrefix: String)

    @Query("DELETE FROM cached_events WHERE groupId = :groupId OR groupId = 'all'")
    suspend fun clearEvents(groupId: String)
}

@Dao
interface IssueDao {
    @Query("SELECT * FROM cached_issues WHERE groupId = :groupId AND syncStatus != 'DELETE_PENDING' ORDER BY createdAt DESC")
    fun getIssues(groupId: String): Flow<List<IssueEntity>>

    @Query("SELECT * FROM cached_issues WHERE id = :issueId LIMIT 1")
    fun getIssue(issueId: String): Flow<IssueEntity?>

    @Query("SELECT * FROM cached_issues WHERE id = :issueId LIMIT 1")
    suspend fun getIssueSync(issueId: String): IssueEntity?

    @Query("DELETE FROM cached_issues WHERE id = :id")
    suspend fun deleteIssueById(id: String)

    @Query("UPDATE cached_issues SET syncStatus = :status WHERE id = :id")
    suspend fun updateIssueSyncStatus(id: String, status: String)

    @Query("DELETE FROM cached_issue_comments WHERE issueId = :issueId")
    suspend fun deleteCommentsForIssue(issueId: String)

    @Query("UPDATE cached_issue_comments SET issueId = :newId WHERE issueId = :oldId")
    suspend fun updateCommentIssueId(oldId: String, newId: String)

    @Transaction
    suspend fun replaceIssueId(oldId: String, newEntity: IssueEntity) {
        deleteIssueById(oldId)
        insertIssue(newEntity)
        updateCommentIssueId(oldId, newEntity.id)
    }

    @Query("SELECT * FROM cached_issue_comments WHERE issueId = :issueId ORDER BY isBestAnswer DESC, createdAt ASC")
    fun getComments(issueId: String): Flow<List<IssueCommentEntity>>

    @Query("SELECT * FROM cached_issue_comments WHERE id = :id LIMIT 1")
    suspend fun getCommentById(id: String): IssueCommentEntity?
    @Query("SELECT * FROM cached_issue_comments WHERE issueId = :issueId AND syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'LOCAL', 'DELETE_PENDING')")
    suspend fun getPendingComments(issueId: String): List<IssueCommentEntity>

    @Query("DELETE FROM cached_issue_comments WHERE issueId = :issueId AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'LOCAL', 'DELETE_PENDING')")
    suspend fun clearSyncedComments(issueId: String)

    @Transaction
    suspend fun replaceSyncedComments(issueId: String, serverComments: List<IssueCommentEntity>): Int {
        val pending = getPendingComments(issueId)
        clearSyncedComments(issueId)
        val serverIds = serverComments.mapTo(mutableSetOf()) { it.id }
        val retainedPending = pending.filterNot { it.id in serverIds }
        val reconciled = serverComments + retainedPending
        if (reconciled.isNotEmpty()) insertComments(reconciled)
        val commentsCount = countSyncedIssueComments(issueId)
        updateIssueCommentsCount(issueId, commentsCount)
        return commentsCount
    }

    @Query("SELECT COUNT(*) FROM cached_issue_comments WHERE issueId = :issueId AND syncStatus = 'SYNCED'")
    suspend fun countSyncedIssueComments(issueId: String): Int

    @Query("UPDATE cached_issues SET commentsCount = :commentsCount WHERE id = :issueId")
    suspend fun updateIssueCommentsCount(issueId: String, commentsCount: Int)

    @Transaction
    suspend fun reconcileIssueCommentsCount(issueId: String): Int {
        val commentsCount = countSyncedIssueComments(issueId)
        updateIssueCommentsCount(issueId, commentsCount)
        return commentsCount
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIssues(issues: List<IssueEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIssue(issue: IssueEntity)

    @Query("UPDATE cached_issues SET syncStatus = :status WHERE id = :id")
    suspend fun updateSyncStatus(id: String, status: String)

    @Query("DELETE FROM cached_issues WHERE groupId = :groupId AND syncStatus NOT IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING', 'DELETE_REJECTED')")
    suspend fun clearSyncedIssues(groupId: String)

    @Query("SELECT * FROM cached_issues WHERE groupId = :groupId AND syncStatus IN ('PENDING', 'SYNCING', 'FAILED', 'DELETE_PENDING', 'DELETE_REJECTED')")
    suspend fun getPendingIssues(groupId: String): List<IssueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertComments(comments: List<IssueCommentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertComment(comment: IssueCommentEntity)

    @Query("UPDATE cached_issue_comments SET syncStatus = :status WHERE id = :id")
    suspend fun updateCommentSyncStatus(id: String, status: String)
    @Query("UPDATE cached_issue_comments SET syncStatus = 'SYNCED', isTeacherAnswer = :isTeacherAnswer WHERE id = :id")
    suspend fun confirmCommentSync(id: String, isTeacherAnswer: Boolean)

    @Query("UPDATE cached_issue_comments SET isBestAnswer = (id = :commentId) WHERE issueId = :issueId")
    suspend fun setBestAnswer(issueId: String, commentId: String)

    @Query("UPDATE cached_issues SET bestCommentId = :commentId, status = 'SOLVED', syncStatus = 'SYNCING' WHERE id = :issueId")
    suspend fun markIssueSolved(issueId: String, commentId: String)

    @Query("UPDATE cached_issues SET status = 'IN_DISCUSSION' WHERE id = :issueId AND status = 'OPEN'")
    suspend fun markIssueInDiscussion(issueId: String)

    @Query("UPDATE cached_issues SET bestCommentId = :bestCommentId, status = :status, syncStatus = :syncStatus WHERE id = :issueId")
    suspend fun revertIssueStatus(issueId: String, bestCommentId: String?, status: String, syncStatus: String)

    @Query("UPDATE cached_issue_comments SET isBestAnswer = (id = :bestCommentId) WHERE issueId = :issueId")
    suspend fun revertCommentBestAnswer(issueId: String, bestCommentId: String?)

    @Query("DELETE FROM cached_issues WHERE groupId = :groupId")
    suspend fun clearIssues(groupId: String)

    @Query("SELECT COUNT(*) FROM cached_issue_comments WHERE userId = :userId AND isBestAnswer = 1")
    fun countBestAnswersForUser(userId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM cached_issue_comments WHERE userId = :userId AND isBestAnswer = 1")
    suspend fun countBestAnswersForUserSync(userId: String): Int

    @Query("SELECT COUNT(*) FROM cached_issue_comments WHERE userId = :userId")
    fun countCommentsForUser(userId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM cached_issue_comments WHERE userId = :userId")
    suspend fun countCommentsForUserSync(userId: String): Int
}

@Dao
interface BookDao {
    @Query("SELECT * FROM cached_books WHERE gradeId = :gradeId")
    fun getBooks(gradeId: Int): Flow<List<BookEntity>>

    @Query("SELECT * FROM cached_books")
    fun getAllBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM cached_books WHERE id = :id LIMIT 1")
    suspend fun getBookById(id: String): BookEntity?

    @Query("SELECT id FROM cached_books")
    suspend fun getAllBookIds(): List<String>

    @Query("DELETE FROM cached_books WHERE id NOT IN (:validIds)")
    suspend fun pruneBooksNotIn(validIds: List<String>)

    @Query("DELETE FROM cached_books WHERE gradeId = :gradeId AND id NOT IN (:validIds)")
    suspend fun pruneBooksForGradeNotIn(gradeId: Int, validIds: List<String>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBooks(books: List<BookEntity>)

    @Transaction
    suspend fun reconcileBooksSnapshot(gradeId: Int, newBooks: List<BookEntity>) {
        val validIds = newBooks.map { it.id }
        if (gradeId == 0) {
            if (validIds.isNotEmpty()) {
                pruneBooksNotIn(validIds)
            }
        } else {
            if (validIds.isNotEmpty()) {
                pruneBooksForGradeNotIn(gradeId, validIds)
            }
        }
        insertBooks(newBooks)
    }

    @Query("DELETE FROM cached_books")
    suspend fun clearBooks()
}

@Dao
interface BookReadingDao {
    @Query("SELECT * FROM book_reading_state WHERE bookId = :bookId AND userId = :userId LIMIT 1")
    fun getReadingStateForUser(bookId: String, userId: String): Flow<BookReadingStateEntity?>

    @Query("SELECT * FROM book_reading_state WHERE bookId = :bookId AND userId = :userId LIMIT 1")
    suspend fun getReadingStateSyncForUser(bookId: String, userId: String): BookReadingStateEntity?

    @Query("SELECT * FROM book_reading_state WHERE userId = :userId ORDER BY lastReadAt DESC")
    fun observeAllReadingStatesForUser(userId: String): Flow<List<BookReadingStateEntity>>

    @Query("SELECT * FROM book_reading_state WHERE bookId = :bookId LIMIT 1")
    fun getReadingState(bookId: String): Flow<BookReadingStateEntity?>

    @Query("SELECT * FROM book_reading_state WHERE bookId = :bookId LIMIT 1")
    suspend fun getReadingStateSync(bookId: String): BookReadingStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveReadingState(state: BookReadingStateEntity)

    @Query("SELECT * FROM book_bookmarks WHERE bookId = :bookId AND userId = :userId ORDER BY pageIndex ASC")
    fun getBookmarksForUser(bookId: String, userId: String): Flow<List<BookBookmarkEntity>>

    @Query("SELECT * FROM book_bookmarks WHERE bookId = :bookId ORDER BY pageIndex ASC")
    fun getBookmarks(bookId: String): Flow<List<BookBookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookBookmarkEntity)

    @Query("DELETE FROM book_bookmarks WHERE id = :id")
    suspend fun deleteBookmark(id: String)

    @Query("SELECT * FROM book_notes WHERE bookId = :bookId AND userId = :userId ORDER BY pageIndex ASC, createdAt ASC, id ASC")
    fun getNotesForUser(bookId: String, userId: String): Flow<List<BookNoteEntity>>

    @Query("SELECT * FROM book_notes WHERE bookId = :bookId ORDER BY pageIndex ASC, createdAt ASC, id ASC")
    fun getNotes(bookId: String): Flow<List<BookNoteEntity>>

    @Query("SELECT * FROM book_notes WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: String): BookNoteEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNote(note: BookNoteEntity)

    @Query("DELETE FROM book_notes WHERE id = :id")
    suspend fun deleteNote(id: String)

    @Query("SELECT * FROM book_vocabulary WHERE bookId = :bookId AND userId = :userId ORDER BY pageIndex ASC")
    fun getVocabularyForUser(bookId: String, userId: String): Flow<List<BookVocabularyEntity>>

    @Query("SELECT * FROM book_vocabulary WHERE bookId = :bookId ORDER BY pageIndex ASC")
    fun getVocabulary(bookId: String): Flow<List<BookVocabularyEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVocabulary(vocab: BookVocabularyEntity)

    @Query("DELETE FROM book_vocabulary WHERE id = :id")
    suspend fun deleteVocabulary(id: String)

    @Query("SELECT * FROM book_drawings WHERE bookId = :bookId AND userId = :userId")
    fun getDrawingsForUser(bookId: String, userId: String): Flow<List<BookDrawingEntity>>

    @Query("SELECT * FROM book_drawings WHERE bookId = :bookId AND userId = :userId")
    suspend fun getDrawingsSyncForUser(bookId: String, userId: String): List<BookDrawingEntity>

    @Query("SELECT * FROM book_drawings WHERE bookId = :bookId")
    fun getDrawings(bookId: String): Flow<List<BookDrawingEntity>>

    @Query("SELECT * FROM book_drawings WHERE bookId = :bookId")
    suspend fun getDrawingsSync(bookId: String): List<BookDrawingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDrawing(drawing: BookDrawingEntity)

    @Query("DELETE FROM book_drawings WHERE bookId = :bookId AND pageIndex = :pageIndex AND userId = :userId")
    suspend fun clearDrawingForPageForUser(bookId: String, pageIndex: Int, userId: String)

    @Query("DELETE FROM book_drawings WHERE bookId = :bookId AND pageIndex = :pageIndex")
    suspend fun clearDrawingForPage(bookId: String, pageIndex: Int)

    @Query("SELECT * FROM book_extracted_pages WHERE bookId = :bookId AND pageIndex = :pageIndex LIMIT 1")
    suspend fun getExtractedPage(bookId: String, pageIndex: Int): BookExtractedPageEntity?

    @Query("SELECT * FROM book_extracted_pages WHERE (editionId = :editionId OR bookId = :editionId) AND instr(LOWER(extractedText), LOWER(:query)) > 0 ORDER BY pageIndex ASC LIMIT 100")
    suspend fun searchExtractedPages(editionId: String, query: String): List<BookExtractedPageEntity>

    @Query("SELECT COUNT(*) FROM book_extracted_pages WHERE editionId = :editionId OR bookId = :editionId")
    suspend fun countExtractedPages(editionId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtractedPage(page: BookExtractedPageEntity)

    @Query("DELETE FROM book_extracted_pages WHERE bookId = :bookId")
    suspend fun clearExtractedPages(bookId: String)

    @Query("SELECT COUNT(*) FROM book_reading_state WHERE userId = '__legacy_unassigned__'")
    suspend fun countLegacyUnassignedReadingStates(): Int

    @Query("SELECT COUNT(*) FROM book_bookmarks WHERE userId = '__legacy_unassigned__'")
    suspend fun countLegacyUnassignedBookmarks(): Int

    @Query("SELECT COUNT(*) FROM book_notes WHERE userId = '__legacy_unassigned__'")
    suspend fun countLegacyUnassignedNotes(): Int

    @Query("SELECT COUNT(*) FROM book_vocabulary WHERE userId = '__legacy_unassigned__'")
    suspend fun countLegacyUnassignedVocabulary(): Int

    @Query("SELECT COUNT(*) FROM book_drawings WHERE userId = '__legacy_unassigned__'")
    suspend fun countLegacyUnassignedDrawings(): Int

    @Query(
        """
        SELECT (
            (SELECT COUNT(*) FROM book_reading_state WHERE userId = '__legacy_unassigned__') +
            (SELECT COUNT(*) FROM book_bookmarks WHERE userId = '__legacy_unassigned__') +
            (SELECT COUNT(*) FROM book_notes WHERE userId = '__legacy_unassigned__') +
            (SELECT COUNT(*) FROM book_vocabulary WHERE userId = '__legacy_unassigned__') +
            (SELECT COUNT(*) FROM book_drawings WHERE userId = '__legacy_unassigned__')
        )
        """
    )
    suspend fun countLegacyUnassignedAllRecords(): Int

    @Query("SELECT editionId FROM book_editions WHERE snapshotId = (SELECT snapshotId FROM book_catalog_snapshots WHERE isActive = 1 LIMIT 1)")
    suspend fun getActiveEditionIds(): List<String>

    @Query("SELECT * FROM legacy_book_id_mappings WHERE mappingStatus = 'CONFIRMED' AND confirmedEditionId IS NOT NULL")
    suspend fun getConfirmedLegacyMappings(): List<LegacyBookMappingEntity>

    @Query("SELECT * FROM book_reading_state WHERE userId = '__legacy_unassigned__'")
    suspend fun getLegacyReadingStates(): List<BookReadingStateEntity>

    @Query("SELECT * FROM book_reading_state WHERE userId = '__legacy_unassigned__' AND bookId = :bookId LIMIT 1")
    suspend fun getLegacyReadingStateForBook(bookId: String): BookReadingStateEntity?

    @Query("DELETE FROM book_reading_state WHERE userId = '__legacy_unassigned__' AND bookId = :bookId")
    suspend fun deleteLegacyReadingState(bookId: String)

    @Query("SELECT * FROM book_reading_state WHERE userId = :userId")
    suspend fun getAllReadingStatesForUserSync(userId: String): List<BookReadingStateEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReadingStateIfAbsent(state: BookReadingStateEntity): Long

    @Query("SELECT * FROM book_bookmarks WHERE userId = '__legacy_unassigned__'")
    suspend fun getLegacyBookmarks(): List<BookBookmarkEntity>

    @Query("SELECT * FROM book_bookmarks WHERE userId = '__legacy_unassigned__' AND bookId = :bookId")
    suspend fun getLegacyBookmarksForBook(bookId: String): List<BookBookmarkEntity>

    @Query("SELECT * FROM book_bookmarks WHERE userId = :userId")
    suspend fun getAllBookmarksForUserSync(userId: String): List<BookBookmarkEntity>

    @Query("SELECT * FROM book_bookmarks WHERE userId = :userId AND bookId = :bookId AND pageIndex = :pageIndex AND title = :title LIMIT 1")
    suspend fun findBookmarkDuplicate(userId: String, bookId: String, pageIndex: Int, title: String): BookBookmarkEntity?

    @Query("UPDATE book_bookmarks SET userId = :targetUserId, bookId = :targetBookId, editionId = :targetEditionId WHERE id = :id")
    suspend fun migrateBookmark(id: String, targetUserId: String, targetBookId: String, targetEditionId: String)

    @Query("SELECT * FROM book_notes WHERE userId = '__legacy_unassigned__'")
    suspend fun getLegacyNotes(): List<BookNoteEntity>

    @Query("SELECT * FROM book_notes WHERE userId = '__legacy_unassigned__' AND bookId = :bookId")
    suspend fun getLegacyNotesForBook(bookId: String): List<BookNoteEntity>

    @Query("SELECT * FROM book_notes WHERE userId = :userId")
    suspend fun getAllNotesForUserSync(userId: String): List<BookNoteEntity>

    @Query("SELECT * FROM book_notes WHERE userId = :userId AND bookId = :bookId AND pageIndex = :pageIndex AND noteText = :noteText LIMIT 1")
    suspend fun findNoteDuplicate(userId: String, bookId: String, pageIndex: Int, noteText: String): BookNoteEntity?

    @Query("UPDATE book_notes SET userId = :targetUserId, bookId = :targetBookId, editionId = :targetEditionId WHERE id = :id")
    suspend fun migrateNote(id: String, targetUserId: String, targetBookId: String, targetEditionId: String)

    @Query("SELECT * FROM book_vocabulary WHERE userId = '__legacy_unassigned__'")
    suspend fun getLegacyVocabulary(): List<BookVocabularyEntity>

    @Query("SELECT * FROM book_vocabulary WHERE userId = '__legacy_unassigned__' AND bookId = :bookId")
    suspend fun getLegacyVocabularyForBook(bookId: String): List<BookVocabularyEntity>

    @Query("SELECT * FROM book_vocabulary WHERE userId = :userId")
    suspend fun getAllVocabularyForUserSync(userId: String): List<BookVocabularyEntity>

    @Query("SELECT * FROM book_vocabulary WHERE userId = :userId AND bookId = :bookId AND pageIndex = :pageIndex AND word = :word AND meaning = :meaning LIMIT 1")
    suspend fun findVocabularyDuplicate(userId: String, bookId: String, pageIndex: Int, word: String, meaning: String): BookVocabularyEntity?

    @Query("UPDATE book_vocabulary SET userId = :targetUserId, bookId = :targetBookId, editionId = :targetEditionId WHERE id = :id")
    suspend fun migrateVocabulary(id: String, targetUserId: String, targetBookId: String, targetEditionId: String)

    @Query("SELECT * FROM book_drawings WHERE userId = '__legacy_unassigned__'")
    suspend fun getLegacyDrawings(): List<BookDrawingEntity>

    @Query("SELECT * FROM book_drawings WHERE userId = '__legacy_unassigned__' AND bookId = :bookId")
    suspend fun getLegacyDrawingsForBook(bookId: String): List<BookDrawingEntity>

    @Query("SELECT * FROM book_drawings WHERE userId = :userId")
    suspend fun getAllDrawingsForUserSync(userId: String): List<BookDrawingEntity>

    @Query("SELECT * FROM book_drawings WHERE userId = :userId AND bookId = :bookId AND pageIndex = :pageIndex LIMIT 1")
    suspend fun findDrawingForUserPage(userId: String, bookId: String, pageIndex: Int): BookDrawingEntity?

    @Query("UPDATE book_drawings SET userId = :targetUserId, bookId = :targetBookId, editionId = :targetEditionId WHERE id = :id")
    suspend fun migrateDrawing(id: String, targetUserId: String, targetBookId: String, targetEditionId: String)

    /**
     * Merges a single legacy ReadingState into an existing user ReadingState:
     * - Cumulative counters (`totalStudySeconds`, `uniquePagesCount`) ALWAYS take `maxOf` independently of timestamp.
     * - Reading position & preferences (`lastPage`, `zoom`, `theme`, `lastReadAt`) come from the newest `lastReadAt`.
     */
    private fun mergeReadingStateEntities(
        existing: BookReadingStateEntity,
        legacy: BookReadingStateEntity,
        targetEditionId: String
    ): BookReadingStateEntity {
        val mergedStudySeconds = maxOf(existing.totalStudySeconds, legacy.totalStudySeconds)
        val mergedUniquePages = maxOf(existing.uniquePagesCount, legacy.uniquePagesCount)
        val preferLegacyPosition = legacy.lastReadAt > existing.lastReadAt
        return if (preferLegacyPosition) {
            existing.copy(
                lastPage = legacy.lastPage,
                zoom = legacy.zoom,
                theme = legacy.theme,
                totalStudySeconds = mergedStudySeconds,
                uniquePagesCount = mergedUniquePages,
                lastReadAt = legacy.lastReadAt,
                editionId = existing.editionId.ifBlank { legacy.editionId.ifBlank { targetEditionId } }
            )
        } else {
            existing.copy(
                totalStudySeconds = mergedStudySeconds,
                uniquePagesCount = mergedUniquePages,
                editionId = existing.editionId.ifBlank { legacy.editionId.ifBlank { targetEditionId } }
            )
        }
    }

    /**
     * Claims all CONFIRMED legacy records (or records whose bookId already matches an active v2 editionId).
     * AMBIGUOUS / unmapped legacy records remain safely under `__legacy_unassigned__` until the user
     * explicitly selects an edition or archives them into their accessible legacy archive.
     * Returns the number of legacy rows still awaiting manual review.
     */
    @Transaction
    suspend fun claimAllLegacyRecordsForUser(targetUserId: String): Int {
        require(targetUserId.isNotBlank() && targetUserId != LEGACY_UNASSIGNED_USER_ID)
        val confirmedMap = getConfirmedLegacyMappings()
            .mapNotNull { mapping ->
                mapping.confirmedEditionId?.takeIf { it.isNotBlank() }?.let { mapping.legacyBookId to it }
            }
            .toMap()
        val activeEditionIds = getActiveEditionIds().toSet()

        fun resolveConfirmedEdition(rawBookId: String): String? {
            confirmedMap[rawBookId]?.let { return it }
            if (rawBookId in activeEditionIds) return rawBookId
            return null
        }

        // 1. Reading states
        for (legacy in getLegacyReadingStates()) {
            val targetEditionId = resolveConfirmedEdition(legacy.bookId) ?: continue
            val existing = getReadingStateSyncForUser(targetEditionId, targetUserId)
            if (existing == null) {
                insertReadingStateIfAbsent(
                    legacy.copy(
                        userId = targetUserId,
                        bookId = targetEditionId,
                        editionId = targetEditionId
                    )
                )
            } else {
                saveReadingState(mergeReadingStateEntities(existing, legacy, targetEditionId))
            }
            deleteLegacyReadingState(legacy.bookId)
        }

        // 2. Bookmarks
        for (bm in getLegacyBookmarks()) {
            val targetEditionId = resolveConfirmedEdition(bm.bookId) ?: continue
            val duplicate = findBookmarkDuplicate(targetUserId, targetEditionId, bm.pageIndex, bm.title)
            if (duplicate != null) {
                deleteBookmark(bm.id)
            } else {
                migrateBookmark(bm.id, targetUserId, targetEditionId, targetEditionId)
            }
        }

        // 3. Notes
        for (note in getLegacyNotes()) {
            val targetEditionId = resolveConfirmedEdition(note.bookId) ?: continue
            val duplicate = findNoteDuplicate(targetUserId, targetEditionId, note.pageIndex, note.noteText)
            if (duplicate != null) {
                deleteNote(note.id)
            } else {
                migrateNote(note.id, targetUserId, targetEditionId, targetEditionId)
            }
        }

        // 4. Vocabulary
        for (vocab in getLegacyVocabulary()) {
            val targetEditionId = resolveConfirmedEdition(vocab.bookId) ?: continue
            val duplicate = findVocabularyDuplicate(targetUserId, targetEditionId, vocab.pageIndex, vocab.word, vocab.meaning)
            if (duplicate != null) {
                deleteVocabulary(vocab.id)
            } else {
                migrateVocabulary(vocab.id, targetUserId, targetEditionId, targetEditionId)
            }
        }

        // 5. Drawings
        for (drawing in getLegacyDrawings()) {
            val targetEditionId = resolveConfirmedEdition(drawing.bookId) ?: continue
            val existing = findDrawingForUserPage(targetUserId, targetEditionId, drawing.pageIndex)
            if (existing == null) {
                migrateDrawing(drawing.id, targetUserId, targetEditionId, targetEditionId)
            } else if (drawing.updatedAt > existing.updatedAt) {
                saveDrawing(existing.copy(strokesJson = drawing.strokesJson, updatedAt = drawing.updatedAt))
                clearDrawingForPageForUser(drawing.bookId, drawing.pageIndex, LEGACY_UNASSIGNED_USER_ID)
            } else {
                clearDrawingForPageForUser(drawing.bookId, drawing.pageIndex, LEGACY_UNASSIGNED_USER_ID)
            }
        }

        return countLegacyUnassignedAllRecords()
    }

    /**
     * Explicitly migrates all legacy records for [legacyBookId] (whether unassigned or previously
     * kept in the user's legacy archive) into [chosenEditionId] using the same lossless merge rules.
     */
    @Transaction
    suspend fun resolveLegacyBookToEdition(
        legacyBookId: String,
        targetUserId: String,
        chosenEditionId: String
    ) {
        require(targetUserId.isNotBlank() && targetUserId != LEGACY_UNASSIGNED_USER_ID)
        require(legacyBookId.isNotBlank() && chosenEditionId.isNotBlank())

        val sourceUsers = listOf(LEGACY_UNASSIGNED_USER_ID, targetUserId)
        for (srcUser in sourceUsers) {
            if (srcUser == targetUserId && legacyBookId == chosenEditionId) continue

            val legacyState = getReadingStateSyncForUser(legacyBookId, srcUser)
            if (legacyState != null) {
                val existing = getReadingStateSyncForUser(chosenEditionId, targetUserId)
                if (existing == null) {
                    insertReadingStateIfAbsent(
                        legacyState.copy(
                            userId = targetUserId,
                            bookId = chosenEditionId,
                            editionId = chosenEditionId
                        )
                    )
                } else {
                    saveReadingState(mergeReadingStateEntities(existing, legacyState, chosenEditionId))
                }
                if (srcUser == LEGACY_UNASSIGNED_USER_ID) {
                    deleteLegacyReadingState(legacyBookId)
                } else {
                    deleteReadingStateForUser(legacyBookId, targetUserId)
                }
            }

            val bms = if (srcUser == LEGACY_UNASSIGNED_USER_ID) {
                getLegacyBookmarksForBook(legacyBookId)
            } else {
                getAllBookmarksForUserSync(targetUserId).filter { it.bookId == legacyBookId }
            }
            for (bm in bms) {
                val dup = findBookmarkDuplicate(targetUserId, chosenEditionId, bm.pageIndex, bm.title)
                if (dup != null && dup.id != bm.id) deleteBookmark(bm.id)
                else migrateBookmark(bm.id, targetUserId, chosenEditionId, chosenEditionId)
            }

            val notes = if (srcUser == LEGACY_UNASSIGNED_USER_ID) {
                getLegacyNotesForBook(legacyBookId)
            } else {
                getAllNotesForUserSync(targetUserId).filter { it.bookId == legacyBookId }
            }
            for (note in notes) {
                val dup = findNoteDuplicate(targetUserId, chosenEditionId, note.pageIndex, note.noteText)
                if (dup != null && dup.id != note.id) deleteNote(note.id)
                else migrateNote(note.id, targetUserId, chosenEditionId, chosenEditionId)
            }

            val vocabs = if (srcUser == LEGACY_UNASSIGNED_USER_ID) {
                getLegacyVocabularyForBook(legacyBookId)
            } else {
                getAllVocabularyForUserSync(targetUserId).filter { it.bookId == legacyBookId }
            }
            for (vocab in vocabs) {
                val dup = findVocabularyDuplicate(targetUserId, chosenEditionId, vocab.pageIndex, vocab.word, vocab.meaning)
                if (dup != null && dup.id != vocab.id) deleteVocabulary(vocab.id)
                else migrateVocabulary(vocab.id, targetUserId, chosenEditionId, chosenEditionId)
            }

            val drawings = if (srcUser == LEGACY_UNASSIGNED_USER_ID) {
                getLegacyDrawingsForBook(legacyBookId)
            } else {
                getAllDrawingsForUserSync(targetUserId).filter { it.bookId == legacyBookId }
            }
            for (drawing in drawings) {
                val existing = findDrawingForUserPage(targetUserId, chosenEditionId, drawing.pageIndex)
                if (existing == null || existing.id == drawing.id) {
                    migrateDrawing(drawing.id, targetUserId, chosenEditionId, chosenEditionId)
                } else if (drawing.updatedAt > existing.updatedAt) {
                    saveDrawing(existing.copy(strokesJson = drawing.strokesJson, updatedAt = drawing.updatedAt))
                    clearDrawingForPageForUser(legacyBookId, drawing.pageIndex, srcUser)
                } else {
                    clearDrawingForPageForUser(legacyBookId, drawing.pageIndex, srcUser)
                }
            }
        }
    }

    @Query("DELETE FROM book_reading_state WHERE userId = :userId AND bookId = :bookId")
    suspend fun deleteReadingStateForUser(bookId: String, userId: String)

    /**
     * Moves an unresolved legacy book's records under [targetUserId] keeping its original [legacyBookId]
     * so it remains visible and re-linkable inside the user's Accessible Legacy Archive without losing data.
     */
    @Transaction
    suspend fun keepLegacyBookAccessibleInArchive(legacyBookId: String, targetUserId: String) {
        require(targetUserId.isNotBlank() && targetUserId != LEGACY_UNASSIGNED_USER_ID)
        require(legacyBookId.isNotBlank())

        val legacyState = getLegacyReadingStateForBook(legacyBookId)
        if (legacyState != null) {
            val existing = getReadingStateSyncForUser(legacyBookId, targetUserId)
            if (existing == null) {
                insertReadingStateIfAbsent(legacyState.copy(userId = targetUserId, bookId = legacyBookId, editionId = legacyBookId))
            } else {
                saveReadingState(mergeReadingStateEntities(existing, legacyState, legacyBookId))
            }
            deleteLegacyReadingState(legacyBookId)
        }
        getLegacyBookmarksForBook(legacyBookId).forEach { migrateBookmark(it.id, targetUserId, legacyBookId, legacyBookId) }
        getLegacyNotesForBook(legacyBookId).forEach { migrateNote(it.id, targetUserId, legacyBookId, legacyBookId) }
        getLegacyVocabularyForBook(legacyBookId).forEach { migrateVocabulary(it.id, targetUserId, legacyBookId, legacyBookId) }
        getLegacyDrawingsForBook(legacyBookId).forEach { migrateDrawing(it.id, targetUserId, legacyBookId, legacyBookId) }
    }
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM cached_chat_messages WHERE groupId = :groupId AND topicId IS NULL ORDER BY timestamp ASC")
    fun getMessages(groupId: String): Flow<List<ChatMessageEntity>>
    @Query("""
        SELECT * FROM cached_chat_messages
        WHERE groupId = :groupId
          AND deletedAt IS NULL
          AND messageType != 'SYSTEM'
          AND (
              instr(LOWER(COALESCE(text, '')), LOWER(:query)) > 0
              OR instr(LOWER(COALESCE(attachmentFileName, '')), LOWER(:query)) > 0
          )
          AND (:senderId IS NULL OR senderId = :senderId)
          AND (:fromTimestamp IS NULL OR timestamp >= :fromTimestamp)
          AND (:toTimestamp IS NULL OR timestamp <= :toTimestamp)
        ORDER BY timestamp DESC, id DESC
        LIMIT :limit
    """)
    suspend fun searchCachedMessages(
        groupId: String,
        query: String,
        senderId: String?,
        fromTimestamp: Long?,
        toTimestamp: Long?,
        limit: Int
    ): List<ChatMessageEntity>

    @Query("""
        SELECT * FROM cached_chat_messages
        WHERE groupId = :groupId
          AND isPinned = 1
          AND deletedAt IS NULL
          AND messageType = 'USER'
        ORDER BY COALESCE(pinnedAt, timestamp) DESC, timestamp DESC, id ASC
        LIMIT 5
    """)
    fun observePinnedMessages(groupId: String): Flow<List<ChatMessageEntity>>

    @Query("""
        UPDATE cached_chat_messages
        SET isPinned = 0, pinnedAt = NULL
        WHERE groupId = :groupId
    """)
    suspend fun clearGroupMessagePins(groupId: String)

    @Query("SELECT * FROM cached_chat_messages WHERE groupId = :groupId AND id = :messageId LIMIT 1")
    suspend fun getGroupMessage(groupId: String, messageId: String): ChatMessageEntity?

    @Query("""
        UPDATE cached_chat_messages
        SET isPinned = 1, pinnedAt = :pinnedAt
        WHERE groupId = :groupId AND id = :messageId
          AND deletedAt IS NULL AND messageType = 'USER'
    """)
    suspend fun updatePinnedMessageSnapshot(groupId: String, messageId: String, pinnedAt: Long)

    @Transaction
    suspend fun replaceGroupMessagePins(groupId: String, pinnedMessages: List<ChatMessageEntity>) {
        clearGroupMessagePins(groupId)
        val safePins = pinnedMessages
            .filter { it.groupId == groupId && it.id.isNotBlank() && it.deletedAt == null && it.messageType == "USER" }
            .distinctBy { it.id }
        for (pin in safePins) {
            val cached = getGroupMessage(groupId, pin.id)
            if (cached == null) {
                insertMessage(pin.copy(isPinned = true, pinnedAt = pin.pinnedAt ?: pin.timestamp))
            } else {
                // Preserve local receipts, reactions, attachment metadata and send state.
                updatePinnedMessageSnapshot(groupId, pin.id, pin.pinnedAt ?: pin.timestamp)
            }
        }
    }
    @Query("SELECT * FROM cached_chat_messages WHERE groupId = :groupId AND topicId = :topicId ORDER BY timestamp ASC, id ASC")
    fun getTopicMessages(groupId: String, topicId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM cached_chat_messages WHERE id = :messageId LIMIT 1")
    suspend fun getMessage(messageId: String): ChatMessageEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessageIfAbsent(msg: ChatMessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(msg: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(msgs: List<ChatMessageEntity>)

    @Query("UPDATE cached_chat_messages SET status = :status WHERE id = :id")
    suspend fun updateMessageStatus(id: String, status: String)

    @Query("UPDATE cached_chat_messages SET status = :status WHERE id = :id AND status NOT IN ('DELIVERED_TO_ALL', 'READ_BY_ALL')")
    suspend fun updateMessageStatusUnlessReceiptConfirmed(id: String, status: String)

    @Query("UPDATE cached_chat_messages SET status = CASE WHEN status = 'READ_BY_ALL' THEN status WHEN status = 'DELIVERED_TO_ALL' AND :status = 'SENT_TO_SERVER' THEN status ELSE :status END, recipientCount = :recipientCount, deliveredCount = :deliveredCount, readCount = :readCount, readReceiptEligibleCount = :readReceiptEligibleCount WHERE id = :id")
    suspend fun updateMessageReceipts(id: String, status: String, recipientCount: Int, deliveredCount: Int, readCount: Int, readReceiptEligibleCount: Int)

    @Query("UPDATE cached_chat_messages SET text = :text, editedAt = :editedAt WHERE id = :id AND groupId = :groupId")
    suspend fun updateMessageText(groupId: String, id: String, text: String, editedAt: Long?)

    @Query("UPDATE cached_chat_messages SET text = '', deletedAt = :deletedAt, reactionsJson = NULL WHERE id = :id AND groupId = :groupId")
    suspend fun markMessageDeleted(groupId: String, id: String, deletedAt: Long)

    @Query("UPDATE cached_chat_messages SET isPinned = :isPinned, pinnedAt = :pinnedAt WHERE id = :id AND groupId = :groupId")
    suspend fun updateMessagePin(groupId: String, id: String, isPinned: Boolean, pinnedAt: Long?)

    @Query("UPDATE cached_chat_messages SET reactionsJson = :reactionsJson WHERE id = :id AND groupId = :groupId")
    suspend fun updateMessageReactions(groupId: String, id: String, reactionsJson: String)

    @Query("DELETE FROM cached_chat_messages WHERE groupId = :groupId AND id = :messageId")
    suspend fun deleteMessage(groupId: String, messageId: String)

    @Query("SELECT * FROM cached_chat_messages WHERE status = 'SENDING' AND timestamp < :threshold")
    suspend fun getSendingMessagesSync(threshold: Long): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_drafts WHERE userId = :userId AND groupId = :groupId LIMIT 1")
    suspend fun getDraft(userId: String, groupId: String): ChatDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDraft(draft: ChatDraftEntity)

    @Query("DELETE FROM chat_drafts WHERE userId = :userId AND groupId = :groupId")
    suspend fun deleteDraft(userId: String, groupId: String)
    @Query("DELETE FROM cached_chat_messages WHERE groupId = :groupId")
    suspend fun clearMessages(groupId: String)
}

@Dao
interface SyncMetaDao {
    @Query("SELECT lastSyncedAt FROM cached_sync_meta WHERE `key` = :key LIMIT 1")
    suspend fun getLastSyncTime(key: String): Long?

    @Query("SELECT etag FROM cached_sync_meta WHERE `key` = :key LIMIT 1")
    suspend fun getSyncEtag(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setLastSyncTime(meta: SyncMetaEntity)
}

@Dao
interface OutboxDao {
    @Query("SELECT COUNT(*) FROM outbox WHERE status IN ('PENDING', 'FAILED')")
    fun getPendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE status = 'PENDING'")
    fun getPendingOnlyCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE status = 'SYNCING'")
    fun getSyncingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE status = 'FAILED'")
    fun getFailedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE status IN ('PENDING', 'SYNCING', 'FAILED')")
    fun getTotalActiveCount(): Flow<Int>

    @Query("SELECT * FROM outbox WHERE status IN ('PENDING', 'FAILED') ORDER BY createdAt ASC")
    fun getPendingItems(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox WHERE status = 'PENDING' ORDER BY createdAt ASC, id ASC")
    suspend fun getPendingItemsSync(): List<OutboxEntity>

    @Query("UPDATE outbox SET status = 'PENDING', attempts = 0, lastAttemptAt = 0, error = NULL WHERE status = 'FAILED' AND (:entityId IS NULL OR entityId = :entityId)")
    suspend fun requeueFailedItems(entityId: String? = null): Int

    @Query("SELECT * FROM outbox WHERE status = 'FAILED' AND entityType IN ('EXAM_CREATE', 'EXAM') AND operation = 'CREATE' AND (:entityId IS NULL OR entityId = :entityId) ORDER BY createdAt ASC")
    suspend fun getFailedExamCreateItems(entityId: String? = null): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE entityId = :entityId AND entityType IN ('EXAM_CREATE', 'EXAM') AND operation = 'CREATE' ORDER BY createdAt ASC LIMIT 1")
    suspend fun getExamCreateMutation(entityId: String): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE entityId = :entityId AND entityType IN ('EXAM_CREATE', 'EXAM') AND operation = 'CREATE' AND status IN ('PENDING', 'SYNCING') ORDER BY createdAt ASC LIMIT 1")
    suspend fun getActiveExamCreateMutation(entityId: String): OutboxEntity?

    @Query("UPDATE outbox SET status = 'PENDING', attempts = 0, lastAttemptAt = 0, error = NULL WHERE status = 'FAILED' AND entityType IN ('EXAM_CREATE', 'EXAM') AND operation = 'CREATE' AND entityId = :entityId")
    suspend fun requeueFailedExamCreate(entityId: String): Int

    @Query("DELETE FROM outbox WHERE status = 'FAILED' AND entityType IN ('EXAM_CREATE', 'EXAM') AND operation = 'CREATE' AND entityId = :entityId")
    suspend fun deleteFailedExamCreate(entityId: String): Int

    @Query("SELECT * FROM outbox WHERE id = :id LIMIT 1")
    suspend fun getOutboxItemById(id: String): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE entityId = :issueId AND ((entityType = 'ISSUE_CREATE' AND operation = 'CREATE') OR (entityType = 'ISSUE' AND operation = 'CREATE')) AND status IN ('PENDING', 'SYNCING', 'FAILED') ORDER BY createdAt ASC LIMIT 1")
    suspend fun getIssueCreateMutation(issueId: String): OutboxEntity?

    @Query("UPDATE outbox SET status = 'PENDING', attempts = 0, lastAttemptAt = 0, error = NULL WHERE entityId = :issueId AND ((entityType = 'ISSUE_CREATE' AND operation = 'CREATE') OR (entityType = 'ISSUE' AND operation = 'CREATE')) AND status = 'FAILED'")
    suspend fun requeueFailedIssueCreate(issueId: String): Int

    @Query("SELECT * FROM outbox WHERE status = 'FAILED' AND entityType = 'ISSUE_DELETE' AND (:entityId IS NULL OR entityId = :entityId)")
    suspend fun getFailedIssueDeleteItems(entityId: String? = null): List<OutboxEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOutbox(item: OutboxEntity)

    @Query("UPDATE outbox SET status = :status, lastAttemptAt = :now, error = :error WHERE id = :id")
    suspend fun updateOutboxStatus(id: String, status: String, now: Long = System.currentTimeMillis(), error: String? = null)

    @Query("UPDATE outbox SET status = 'SYNCING', attempts = attempts + 1, lastAttemptAt = :now WHERE id = :id AND status = 'PENDING'")
    suspend fun claimPendingItem(id: String, now: Long = System.currentTimeMillis()): Int

    @Query("DELETE FROM outbox WHERE id = :id")
    suspend fun deleteOutbox(id: String)

    @Query("DELETE FROM outbox WHERE entityId = :entityId")
    suspend fun deleteByEntityId(entityId: String)

    @Query("DELETE FROM outbox WHERE entityId = :entityId AND entityType = :entityType")
    suspend fun deleteByEntityIdAndType(entityId: String, entityType: String)

    @Query("DELETE FROM outbox WHERE entityId = :entityId AND (entityType = :entityType OR (:entityType = 'EXAM_CREATE' AND entityType = 'EXAM' AND operation = 'CREATE')) AND status IN ('PENDING', 'FAILED')")
    suspend fun deleteUnclaimedMutation(entityId: String, entityType: String): Int

    @Query("SELECT * FROM outbox WHERE entityId = :entityId AND status IN ('PENDING', 'SYNCING', 'FAILED') LIMIT 1")
    suspend fun getPendingByEntityId(entityId: String): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE entityId = :entityId AND (entityType = :entityType OR (:entityType = 'EXAM_CREATE' AND entityType = 'EXAM' AND operation = 'CREATE') OR (:entityType = 'EXAM_DELETE' AND entityType = 'EXAM' AND operation = 'DELETE') OR (:entityType = 'EXAM_TOGGLE' AND entityType = 'EXAM' AND (operation = 'TOGGLE' OR payloadJson LIKE '%isCompleted%'))) AND status IN ('PENDING', 'SYNCING', 'FAILED') ORDER BY createdAt ASC LIMIT 1")
    suspend fun getPendingMutation(entityId: String, entityType: String): OutboxEntity?

    @Query("UPDATE outbox SET entityId = :newEntityId WHERE entityId = :oldEntityId")
    suspend fun updateEntityId(oldEntityId: String, newEntityId: String)

    @Query("DELETE FROM outbox WHERE status = 'SYNCED'")
    suspend fun clearSynced()

    @Query("UPDATE outbox SET status = CASE WHEN attempts >= 5 THEN 'FAILED' ELSE 'PENDING' END WHERE status = 'SYNCING' AND (:now - lastAttemptAt) > :timeoutMs")
    suspend fun recoverStuckSyncingItems(now: Long = System.currentTimeMillis(), timeoutMs: Long = 60_000L): Int

    @Query("UPDATE outbox SET status = CASE WHEN attempts >= 5 THEN 'FAILED' ELSE 'PENDING' END WHERE status = 'SYNCING'")
    suspend fun resetAllStuckSyncingOnStartup(): Int
}

@Dao
interface CorrectionDao {
    @Query("SELECT * FROM correction_requests WHERE groupId = :groupId ORDER BY createdAt DESC")
    fun getCorrections(groupId: String): Flow<List<CorrectionRequestEntity>>

    @Query("SELECT * FROM correction_requests WHERE contentId = :contentId ORDER BY createdAt DESC")
    fun getCorrectionsForContent(contentId: String): Flow<List<CorrectionRequestEntity>>

    @Query("SELECT * FROM correction_requests WHERE id = :id LIMIT 1")
    suspend fun getCorrectionById(id: String): CorrectionRequestEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCorrection(correction: CorrectionRequestEntity)

    @Query("UPDATE correction_requests SET upvotes = upvotes + 1 WHERE id = :id")
    suspend fun upvoteCorrection(id: String)

    @Query("UPDATE correction_requests SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)
}

@Dao
interface DailyPlanDao {
    @Query("SELECT * FROM cached_daily_plan WHERE userId = :userId AND planDate = :date ORDER BY isCompleted ASC, createdAt DESC")
    fun getPlanForDate(userId: String, date: String): Flow<List<DailyPlanEntity>>

    @Query("SELECT * FROM cached_daily_plan WHERE userId = :userId AND planDate = :date ORDER BY isCompleted ASC, createdAt DESC")
    suspend fun getPlanForDateSync(userId: String, date: String): List<DailyPlanEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlanItem(item: DailyPlanEntity)

    @Query("UPDATE cached_daily_plan SET isCompleted = :completed WHERE id = :id")
    suspend fun setItemCompleted(id: String, completed: Boolean)

    @Query("DELETE FROM cached_daily_plan WHERE id = :id")
    suspend fun deletePlanItem(id: String)

    @Query("DELETE FROM cached_daily_plan WHERE homeworkId = :homeworkId AND userId = :userId")
    suspend fun deleteByHomeworkId(homeworkId: String, userId: String)

    @Query("SELECT homeworkId FROM cached_daily_plan WHERE userId = :userId AND planDate = :date AND homeworkId IS NOT NULL")
    fun getPlannedHomeworkIds(userId: String, date: String): Flow<List<String>>
}

@Dao
interface HomeworkV2Dao {
    @Query("SELECT * FROM cached_homeworks_v2 WHERE groupId = :groupId AND studentId = :studentId ORDER BY dueDate ASC, updatedAt DESC")
    fun observeStudentHomeworksV2(groupId: String, studentId: String): Flow<List<HomeworkV2CacheEntity>>

    @Query("SELECT * FROM cached_homeworks_v2 WHERE groupId = :groupId AND studentId = :studentId")
    suspend fun getStudentHomeworksV2Sync(groupId: String, studentId: String): List<HomeworkV2CacheEntity>

    @Query("SELECT * FROM cached_homeworks_v2 WHERE id = :homeworkId AND (:studentId = '' OR studentId = :studentId) LIMIT 1")
    suspend fun getHomeworkV2ById(homeworkId: String, studentId: String = ""): HomeworkV2CacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHomeworksV2(items: List<HomeworkV2CacheEntity>)

    @Query("DELETE FROM cached_homeworks_v2 WHERE groupId = :groupId AND studentId = :studentId AND id NOT IN (:validIds)")
    suspend fun pruneHomeworksV2NotIn(groupId: String, studentId: String, validIds: List<String>)

    @Query("DELETE FROM cached_homeworks_v2 WHERE groupId = :groupId AND studentId = :studentId")
    suspend fun clearHomeworksV2ForGroup(groupId: String, studentId: String)

    @Transaction
    suspend fun reconcileStudentHomeworksV2(
        groupId: String,
        studentId: String,
        incoming: List<HomeworkV2CacheEntity>
    ) {
        // Monotonic guard: never regress an already-confirmed GRADED / SUBMITTED local record
        // if an older/stale snapshot arrives with lower status.
        val existingMap = getStudentHomeworksV2Sync(groupId, studentId).associateBy { it.id }
        val merged = incoming.map { raw ->
            val row = if (raw.studentId != studentId) raw.copy(studentId = studentId) else raw
            val prev = existingMap[row.id]
            if (prev != null && prev.updatedAt > row.updatedAt && statusRank(prev.studentStatus) > statusRank(row.studentStatus)) {
                prev
            } else {
                row
            }
        }
        val validIds = merged.map { it.id }
        if (validIds.isEmpty()) {
            clearHomeworksV2ForGroup(groupId, studentId)
        } else {
            pruneHomeworksV2NotIn(groupId, studentId, validIds)
            upsertHomeworksV2(merged)
        }
    }

    @Query("SELECT * FROM homework_attempt_drafts WHERE attemptId = :attemptId AND homeworkId = :homeworkId LIMIT 1")
    suspend fun getAttemptDraft(attemptId: String, homeworkId: String): HomeworkAttemptDraftEntity?

    @Query("SELECT * FROM homework_attempt_drafts WHERE homeworkId = :homeworkId AND studentId = :studentId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestAttemptDraftForHomework(homeworkId: String, studentId: String): HomeworkAttemptDraftEntity?

    @Query("SELECT * FROM homework_attempt_drafts WHERE studentId = :studentId AND syncState = 'SUBMIT_PENDING' ORDER BY updatedAt ASC")
    suspend fun getPendingSubmitAttemptDrafts(studentId: String): List<HomeworkAttemptDraftEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAttemptDraft(draft: HomeworkAttemptDraftEntity)

    @Query("DELETE FROM homework_attempt_drafts WHERE attemptId = :attemptId AND homeworkId = :homeworkId")
    suspend fun deleteAttemptDraft(attemptId: String, homeworkId: String)

    @Query("SELECT * FROM handwritten_submission_queue WHERE studentId = :studentId AND homeworkId = :homeworkId ORDER BY updatedAt DESC")
    fun observeHandwrittenQueueForHomework(studentId: String, homeworkId: String): Flow<List<HandwrittenSubmissionQueueEntity>>

    @Query("SELECT * FROM handwritten_submission_queue WHERE studentId = :studentId ORDER BY updatedAt ASC")
    suspend fun getPendingHandwrittenQueue(studentId: String): List<HandwrittenSubmissionQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHandwrittenQueueItem(item: HandwrittenSubmissionQueueEntity)

    @Query("DELETE FROM handwritten_submission_queue WHERE idempotencyKey = :idempotencyKey")
    suspend fun deleteHandwrittenQueueItem(idempotencyKey: String)

    @Query("SELECT * FROM homework_composer_drafts WHERE teacherId = :teacherId ORDER BY updatedAt DESC")
    fun observeComposerDrafts(teacherId: String): Flow<List<HomeworkComposerDraftEntity>>

    @Query("SELECT * FROM homework_composer_drafts WHERE draftId = :draftId LIMIT 1")
    suspend fun getComposerDraft(draftId: String): HomeworkComposerDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveComposerDraft(draft: HomeworkComposerDraftEntity)

    @Query("DELETE FROM homework_composer_drafts WHERE draftId = :draftId")
    suspend fun deleteComposerDraft(draftId: String)

    @Query("SELECT * FROM student_content_progress WHERE studentId = :studentId AND groupId = :groupId")
    fun observeStudentContentProgress(studentId: String, groupId: String): Flow<List<StudentContentProgressEntity>>

    @Query("SELECT * FROM student_content_progress WHERE contentId = :contentId AND studentId = :studentId LIMIT 1")
    suspend fun getContentProgressSync(contentId: String, studentId: String): StudentContentProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContentProgressList(items: List<StudentContentProgressEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContentProgress(item: StudentContentProgressEntity)

    private fun statusRank(status: String): Int = when (status.uppercase()) {
        "GRADED" -> 5
        "NEEDS_REVIEW", "PENDING_REVIEW", "PENDING_GRADING" -> 4
        "SUBMITTED", "RETURNED" -> 3
        "IN_PROGRESS" -> 2
        "OPENED", "NOT_STARTED", "NEW" -> 1
        else -> 0
    }
}
