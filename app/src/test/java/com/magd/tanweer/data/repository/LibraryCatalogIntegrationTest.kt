package com.magd.tanweer.data.repository

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.magd.tanweer.data.local.BookBookmarkEntity
import com.magd.tanweer.data.local.BookDrawingEntity
import com.magd.tanweer.data.local.BookNoteEntity
import com.magd.tanweer.data.local.BookReadingStateEntity
import com.magd.tanweer.data.local.BookVocabularyEntity
import com.magd.tanweer.data.local.DownloadedEditionFileEntity
import com.magd.tanweer.data.local.LEGACY_UNASSIGNED_USER_ID
import com.magd.tanweer.data.local.LegacyBookMappingEntity
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.model.CatalogV2ParserAndValidator
import com.magd.tanweer.data.model.CatalogV2ValidationResult
import com.magd.tanweer.data.pdf.BookCatalogSyncWorker
import com.magd.tanweer.data.pdf.PdfBookManager
import com.magd.tanweer.data.remote.GitHubApiService
import com.magd.tanweer.data.remote.TanweerApiService
import com.magd.tanweer.util.BookCatalogResolver
import com.magd.tanweer.util.EditionDownloadState
import com.magd.tanweer.util.ReadingPageActivityPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryCatalogIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase
    private lateinit var dummyApi: TanweerApiService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dummyApi = Proxy.newProxyInstance(
            TanweerApiService::class.java.classLoader,
            arrayOf(TanweerApiService::class.java)
        ) { _, _, _ -> throw UnsupportedOperationException("Not used in catalog integration test") } as TanweerApiService
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun loadBundledCatalogJson(): String =
        context.assets.open(CatalogV2ParserAndValidator.BUNDLED_CATALOG_ASSET_PATH)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    private suspend fun seedBundledCatalog(): com.magd.tanweer.data.model.ParsedCatalogV2 {
        val parsed = (CatalogV2ParserAndValidator.parseAndValidate(
            rawJson = loadBundledCatalogJson(),
            etag = "\"etag-v2-initial\""
        ) as CatalogV2ValidationResult.Valid).catalog
        val defaults = parsed.editions.filter { it.isDefault }
        db.libraryCatalogDao().swapCatalogSnapshotAtomically(
            snapshot = parsed.snapshot,
            families = parsed.families,
            editions = parsed.editions,
            legacyMappings = parsed.legacyMappings,
            projectedLegacyBooks = defaults.map { BookCatalogResolver.projectEditionToBookEntity(it) }
        )
        com.magd.tanweer.data.model.CatalogV2MetadataStore.put(parsed, context)
        return parsed
    }

    private fun fakeGitHubApi(
        onCatalogV2Raw: (ifNoneMatch: String?, ifModifiedSince: String?) -> Response<okhttp3.ResponseBody>
    ): GitHubApiService = Proxy.newProxyInstance(
        GitHubApiService::class.java.classLoader,
        arrayOf(GitHubApiService::class.java)
    ) { _, method, args ->
        when (method.name) {
            "getBooksLatestRelease" -> throw IOException("offline release tag")
            "getCatalogV2Raw" -> onCatalogV2Raw(args?.getOrNull(1) as? String, args?.getOrNull(2) as? String)
            else -> throw UnsupportedOperationException("Unexpected GitHubApiService call: ${method.name}")
        }
    } as GitHubApiService

    @Test
    fun `scenario 5 - legacy migration remaps confirmed ids keeps ambiguous safely and is idempotent`() = runBlocking {
        val dao = db.bookReadingDao()
        val snap = com.magd.tanweer.data.local.BookCatalogSnapshotEntity(
            snapshotId = "snap-s5",
            schemaVersion = 2,
            catalogVersion = "2",
            generatedAt = "2026-12-27T00:00:00Z",
            contentHash = "hash-s5",
            totalFamilies = 1,
            totalEditions = 2,
            isActive = true
        )
        val fam = com.magd.tanweer.data.local.BookFamilyEntity(
            bookFamilyId = "fam-s5",
            gradeId = 10,
            subjectId = "math",
            subjectNameAr = "الرياضيات",
            titleAr = "الرياضيات",
            snapshotId = "snap-s5"
        )
        val edConfirmed = com.magd.tanweer.data.local.BookEditionEntity(
            editionId = "book-confirmed-2017",
            bookFamilyId = "fam-s5",
            editionLabel = "نسخة الغلاف 2017",
            gradeId = 10,
            subjectId = "math",
            subjectName = "الرياضيات",
            title = "الرياضيات 2017",
            downloadUrl = "https://github.com/example/a.pdf",
            sha256 = "a".repeat(64),
            sizeBytes = 2048L,
            isDefault = true,
            snapshotId = "snap-s5"
        )
        val edChosen = edConfirmed.copy(
            editionId = "book-chosen-2017",
            editionLabel = "نسخة الغلاف 2014",
            title = "الرياضيات بديل",
            isDefault = false
        )
        db.libraryCatalogDao().swapCatalogSnapshotAtomically(
            snapshot = snap,
            families = listOf(fam),
            editions = listOf(edConfirmed, edChosen),
            legacyMappings = listOf(
                LegacyBookMappingEntity(
                    legacyBookId = "legacy_confirmed_1",
                    confirmedEditionId = "book-confirmed-2017",
                    mappingStatus = "CONFIRMED"
                ),
                LegacyBookMappingEntity(
                    legacyBookId = "legacy_ambiguous_1",
                    confirmedEditionId = null,
                    mappingStatus = "AMBIGUOUS"
                )
            ),
            projectedLegacyBooks = emptyList()
        )

        dao.saveReadingState(
            BookReadingStateEntity(
                bookId = "legacy_confirmed_1",
                lastPage = 12,
                totalStudySeconds = 120L,
                uniquePagesCount = 8,
                lastReadAt = 100L,
                userId = LEGACY_UNASSIGNED_USER_ID,
                editionId = ""
            )
        )
        dao.saveReadingState(
            BookReadingStateEntity(
                bookId = "legacy_ambiguous_1",
                lastPage = 5,
                totalStudySeconds = 60L,
                uniquePagesCount = 3,
                lastReadAt = 100L,
                userId = LEGACY_UNASSIGNED_USER_ID,
                editionId = ""
            )
        )
        dao.insertBookmark(BookBookmarkEntity("bm-leg-1", "legacy_confirmed_1", 4, "مهم", 100L, LEGACY_UNASSIGNED_USER_ID, ""))
        dao.insertNote(BookNoteEntity("nt-leg-1", "legacy_confirmed_1", 4, "ملخص الدرس", 100L, LEGACY_UNASSIGNED_USER_ID, ""))
        dao.insertVocabulary(BookVocabularyEntity("vc-leg-1", "legacy_confirmed_1", "gravity", "الجاذبية", 4, 100L, LEGACY_UNASSIGNED_USER_ID, ""))
        dao.saveDrawing(BookDrawingEntity("dr-leg-1", "legacy_confirmed_1", 4, "[]", 100L, LEGACY_UNASSIGNED_USER_ID, ""))

        // Pre-existing newer progress for target user must NOT be overwritten by older legacy state.
        dao.saveReadingState(
            BookReadingStateEntity(
                bookId = "book-confirmed-2017",
                lastPage = 30,
                totalStudySeconds = 600L,
                uniquePagesCount = 20,
                lastReadAt = 999L,
                userId = "user-a",
                editionId = "book-confirmed-2017"
            )
        )

        // First run + second idempotent run.
        val remainingFirst = dao.claimAllLegacyRecordsForUser("user-a")
        val remainingSecond = dao.claimAllLegacyRecordsForUser("user-a")
        assertEquals(1, remainingFirst)
        assertEquals(1, remainingSecond)

        val preservedState = dao.getReadingStateSyncForUser("book-confirmed-2017", "user-a")
        assertNotNull(preservedState)
        assertEquals(30, preservedState!!.lastPage)
        assertEquals(600L, preservedState.totalStudySeconds)

        // Ambiguous legacy book MUST stay under LEGACY_UNASSIGNED_USER_ID (never randomly assigned or silently claimed).
        assertNull(dao.getReadingStateSyncForUser("legacy_ambiguous_1", "user-a"))
        val unassignedAmbiguous = dao.getReadingStateSyncForUser("legacy_ambiguous_1", LEGACY_UNASSIGNED_USER_ID)
        assertNotNull(unassignedAmbiguous)
        assertEquals(5, unassignedAmbiguous!!.lastPage)

        // Confirmed bookmarks, notes, vocabulary, and drawings remapped without duplicates.
        val bookmarks = dao.getBookmarksForUser("book-confirmed-2017", "user-a").first()
        assertEquals(1, bookmarks.size)
        assertEquals("book-confirmed-2017", bookmarks.single().editionId)

        val notes = dao.getNotesForUser("book-confirmed-2017", "user-a").first()
        assertEquals(1, notes.size)
        assertEquals("book-confirmed-2017", notes.single().editionId)

        val vocab = dao.getVocabularyForUser("book-confirmed-2017", "user-a").first()
        assertEquals(1, vocab.size)
        assertEquals("book-confirmed-2017", vocab.single().editionId)

        val drawings = dao.getDrawingsSyncForUser("book-confirmed-2017", "user-a")
        assertEquals(1, drawings.size)
        assertEquals("book-confirmed-2017", drawings.single().editionId)

        // Explicit archive keeps ambiguous records accessible in the user's recovery snapshot.
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        repo.keepLegacyBookInArchive("user-a", "legacy_ambiguous_1")
        val afterArchive = repo.loadLegacyRecoverySnapshot("user-a", readingPrefs = null)
        assertTrue(afterArchive.ambiguousGroups.isEmpty())
        assertEquals(1, afterArchive.archivedGroups.size)
        assertEquals("legacy_ambiguous_1", afterArchive.archivedGroups.single().legacyBookId)

        // Explicit edition assignment moves archived record cleanly onto chosen edition.
        repo.resolveLegacyBookToEdition("user-a", "legacy_ambiguous_1", "book-chosen-2017", readingPrefs = null)
        val assigned = dao.getReadingStateSyncForUser("book-chosen-2017", "user-a")
        assertNotNull(assigned)
        assertEquals(5, assigned!!.lastPage)
        assertTrue(repo.loadLegacyRecoverySnapshot("user-a", readingPrefs = null).archivedGroups.isEmpty())
    }

    @Test
    fun `scenario 6 - reading stats keys and Room records are isolated per user and edition`() = runBlocking {
        val kUser1Ed1 = ReadingPageActivityPolicy.lifetimeStorageKey("user-1", "book-ed-2017")
        val kUser2Ed1 = ReadingPageActivityPolicy.lifetimeStorageKey("user-2", "book-ed-2017")
        val kUser1Ed2 = ReadingPageActivityPolicy.lifetimeStorageKey("user-1", "book-ed-2014")
        assertNotEquals(kUser1Ed1, kUser2Ed1)
        assertNotEquals(kUser1Ed1, kUser1Ed2)

        val dUser1 = ReadingPageActivityPolicy.dailyStorageKey("user-1", "book-ed-2017", "2026-12-27")
        val dUser2 = ReadingPageActivityPolicy.dailyStorageKey("user-2", "book-ed-2017", "2026-12-27")
        assertNotEquals(dUser1, dUser2)

        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        repo.saveBookReadingState("book-ed-2017", lastPage = 7, userId = "user-1", editionId = "book-ed-2017")
        repo.saveBookReadingState("book-ed-2017", lastPage = 42, userId = "user-2", editionId = "book-ed-2017")
        assertEquals(7, repo.getBookReadingStateSync("book-ed-2017", "user-1")?.lastPage)
        assertEquals(42, repo.getBookReadingStateSync("book-ed-2017", "user-2")?.lastPage)
        assertNull(repo.getBookReadingStateSync("book-ed-2014", "user-1"))
    }

    @Test
    fun `scenarios 7 8 9 10 - alternate download detection download states family years and user vs global pin separation`() = runBlocking {
        seedBundledCatalog()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        // Download ONLY the 2014 edition of family-2-general-math-p1 while default is 2017 using a REAL disk file.
        val ed2014 = "book-8059d4163d0fcca2b0f6"
        val ed2017 = "book-e9806bcafb536091912b"
        val realFile2014 = File(context.cacheDir, "$ed2014.pdf").apply {
            writeBytes(ByteArray(2048) { 7 })
        }
        try {
            db.libraryCatalogDao().upsertDownloadedEditionFile(
                DownloadedEditionFileEntity(
                    editionId = ed2014,
                    localPath = realFile2014.absolutePath,
                    sha256 = "a".repeat(64),
                    sizeBytes = realFile2014.length(),
                    isPinnedOffline = true,
                    verificationStatus = "VERIFIED"
                )
            )

            // (10) User A pins default 2017 edition; User B must NOT inherit User A's pin, and global file flag stays false.
            val pinnedByA = repo.toggleBookPinOffline("user-a", ed2017)
            assertTrue(pinnedByA)
            assertTrue(repo.getUserBookFlagSync("user-a", ed2017)?.isPinnedOffline == true)
            assertFalse(repo.getUserBookFlagSync("user-b", ed2017)?.isPinnedOffline == true)
            assertNull(repo.getDownloadedEditionFileSync(ed2017))

            // Global file pin on 2014 must NOT leak into User B's personal pin preference.
            val familiesForB = repo.observeLibraryBookFamilies("user-b").first()
            val mathFamilyForB = familiesForB.first { it.bookFamilyId == "family-2-general-math-p1" }
            assertEquals(ed2017, mathFamilyForB.id)
            assertFalse(mathFamilyForB.isDownloadedOffline) // selected 2017 is NOT downloaded
            assertFalse(mathFamilyForB.isPinnedOffline)     // user B did NOT pin 2017
            assertTrue(mathFamilyForB.alternateEditionDownloaded)
            assertTrue(mathFamilyForB.anyFamilyEditionDownloaded)
            assertEquals(ed2014, mathFamilyForB.alternateDownloadedEditionId)
            assertEquals("نسخة الغلاف 2014", mathFamilyForB.alternateDownloadedEditionLabel)
            // (9) Family exposes ALL edition years so filtering by 2014 still matches this family.
            assertEquals(listOf(2017, 2014), mathFamilyForB.availableEditionYears)

            // Storage Manager MUST list alternate downloaded edition with isAlternateEdition = true.
            val storageItems = repo.getStorageManagerItems("user-b")
            assertEquals(1, storageItems.size)
            assertEquals(ed2014, storageItems.single().editionId)
            assertTrue(storageItems.single().isAlternateEdition)

            // Deleting single edition removes both disk file and DB record.
            val deleted = repo.deleteDownloadedEditionAndFile(ed2014) { realFile2014.delete() }
            assertTrue(deleted)
            assertFalse(realFile2014.exists())
            assertNull(repo.getDownloadedEditionFileSync(ed2014))
            assertTrue(repo.getStorageManagerItems("user-b").isEmpty())

            // A stale VERIFIED DB row whose disk file is missing MUST NOT be treated as downloaded.
            val ghostPath = File(context.cacheDir, "missing-$ed2014.pdf").apply { delete() }
            db.libraryCatalogDao().upsertDownloadedEditionFile(
                DownloadedEditionFileEntity(
                    editionId = ed2014,
                    localPath = ghostPath.absolutePath,
                    sha256 = "b".repeat(64),
                    sizeBytes = 4096L,
                    verificationStatus = "VERIFIED"
                )
            )
            assertFalse(repo.isLocalEditionFilePresent(repo.getDownloadedEditionFileSync(ed2014)))
            val ghostItems = repo.getStorageManagerItems("user-b")
            assertEquals(1, ghostItems.size)
            assertEquals(TanweerRepository.StorageItemStatus.MISSING_FILE, ghostItems.single().status)
            assertFalse(ghostItems.single().bookItem.isDownloadedOffline)

            // Bulk delete cleans up remaining DB row as well.
            repo.deleteAllDownloadedEditionsAndFiles { 0 }
            assertNull(repo.getDownloadedEditionFileSync(ed2014))

            // (8) All 5 EditionDownloadState transitions.
            assertEquals(EditionDownloadState.NONE_DOWNLOADED, BookCatalogResolver.resolveEditionDownloadState(false, false, false))
            assertEquals(EditionDownloadState.SELECTED_DOWNLOADED, BookCatalogResolver.resolveEditionDownloadState(true, false, false))
            assertEquals(EditionDownloadState.ALTERNATE_DOWNLOADED_ONLY, BookCatalogResolver.resolveEditionDownloadState(false, true, false))
            assertEquals(EditionDownloadState.BOTH_DOWNLOADED, BookCatalogResolver.resolveEditionDownloadState(true, true, false))
            assertEquals(EditionDownloadState.SELECTED_MISSING_WITH_ALTERNATE_LOCAL, BookCatalogResolver.resolveEditionDownloadState(false, true, true))
        } finally {
            if (realFile2014.exists()) realFile2014.delete()
        }
    }

    @Test
    fun `scenario 11 - pdf cache path isolates v2 book ids from legacy flat files`() {
        val manager = PdfBookManager(context)
        val rootDir = File(context.filesDir, "pdf_books").apply { mkdirs() }
        val legacyFlat = File(rootDir, "book_test_legacy.pdf").apply { writeBytes(ByteArray(2048) { 1 }) }

        val v2Path = manager.getCachedFile("book-deadbeef1234567890ab")
        assertTrue(v2Path.absolutePath.contains("book-deadbeef1234567890ab"))
        assertNotEquals(legacyFlat.absolutePath, v2Path.absolutePath)
        legacyFlat.delete()
    }

    @Test
    fun `scenarios 12 and 13 - conditional sync honors 304 and matching hash and preserves snapshot on failure`() = runBlocking {
        val rawJson = loadBundledCatalogJson()
        val seeded = seedBundledCatalog()
        // Force past debounce window.
        db.syncMetaDao().setLastSyncTime(
            com.magd.tanweer.data.local.SyncMetaEntity(
                key = "books_catalog_v2_meta",
                lastSyncedAt = 1L,
                etag = "\"etag-v2-initial\""
            )
        )

        // (12a) HTTP 304 skips swap and preserves snapshot.
        var sentIfNoneMatch: String? = null
        val repo304 = TanweerRepository(
            db = db,
            api = dummyApi,
            gitHubApi = fakeGitHubApi { ifNoneMatch, _ ->
                sentIfNoneMatch = ifNoneMatch
                val raw304 = okhttp3.Response.Builder()
                    .request(okhttp3.Request.Builder().url(CatalogV2ParserAndValidator.CATALOG_V2_URL).build())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(304)
                    .message("Not Modified")
                    .build()
                Response.error("".toResponseBody("application/json".toMediaType()), raw304)
            }
        )
        val res304 = repo304.syncBooks(gradeId = 0, forceRefresh = false)
        assertTrue(res304 is SyncResult.Success)
        assertEquals("\"etag-v2-initial\"", sentIfNoneMatch)
        assertEquals(seeded.snapshot.snapshotId, db.libraryCatalogDao().getActiveSnapshot()?.snapshotId)

        // (12b) HTTP 200 with identical contentHash skips swap.
        db.syncMetaDao().setLastSyncTime(
            com.magd.tanweer.data.local.SyncMetaEntity(key = "books_catalog_v2_meta", lastSyncedAt = 1L, etag = "\"etag-v2-initial\"")
        )
        val repoSameHash = TanweerRepository(
            db = db,
            api = dummyApi,
            gitHubApi = fakeGitHubApi { _, _ ->
                Response.success(rawJson.toResponseBody("application/json".toMediaType()))
            }
        )
        val resSame = repoSameHash.syncBooks(gradeId = 0, forceRefresh = false)
        assertTrue(resSame is SyncResult.Success)
        assertEquals(362, (resSame as SyncResult.Success).count)
        assertEquals(seeded.snapshot.snapshotId, db.libraryCatalogDao().getActiveSnapshot()?.snapshotId)

        // (13) Network failure / invalid remote JSON preserves valid active snapshot.
        db.syncMetaDao().setLastSyncTime(
            com.magd.tanweer.data.local.SyncMetaEntity(key = "books_catalog_v2_meta", lastSyncedAt = 1L, etag = "\"etag-v2-initial\"")
        )
        val repoBroken = TanweerRepository(
            db = db,
            api = dummyApi,
            gitHubApi = fakeGitHubApi { _, _ ->
                Response.success("{\"version\":2,\"books\":[{\"id\":\"bad\"}]}".toResponseBody("application/json".toMediaType()))
            }
        )
        val resBroken = repoBroken.syncBooks(gradeId = 0, forceRefresh = false)
        assertTrue(resBroken is SyncResult.Offline)
        assertEquals(seeded.snapshot.snapshotId, db.libraryCatalogDao().getActiveSnapshot()?.snapshotId)
        assertEquals(362, db.libraryCatalogDao().getActiveSnapshot()?.totalEditions)
    }

    @Test
    fun `scenario 14 - periodic catalog sync worker schedules unique keep policy work`() {
        val config = Configuration.Builder()
            .setMinimumLoggingLevel(Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        val wm = WorkManager.getInstance(context)

        BookCatalogSyncWorker.schedulePeriodicRefresh(context)
        val firstInfos = wm.getWorkInfosForUniqueWork(BookCatalogSyncWorker.WORK_NAME).get()
        assertEquals(1, firstInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, firstInfos.single().state)
        val firstId = firstInfos.single().id

        // Re-scheduling with KEEP policy keeps the exact same unique work ID.
        BookCatalogSyncWorker.schedulePeriodicRefresh(context)
        val secondInfos = wm.getWorkInfosForUniqueWork(BookCatalogSyncWorker.WORK_NAME).get()
        assertEquals(1, secondInfos.size)
        assertEquals(firstId, secondInfos.single().id)
    }

    @Test
    fun `legacy recovery counts notes-only and drawings-only records across all 5 tables`() = runBlocking {
        val dao = db.bookReadingDao()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        // Notes-only (zero reading states).
        dao.insertNote(BookNoteEntity("n-only-1", "book_9_math_1", 2, "ملاحظة قديمة", 10L, LEGACY_UNASSIGNED_USER_ID, ""))
        val countNotesOnly = repo.countLegacyUnassignedReadingRecords(readingPrefs = null)
        assertEquals(1, countNotesOnly)
        val snapNotesOnly = repo.loadLegacyRecoverySnapshot("user-a", readingPrefs = null)
        assertEquals(1, snapNotesOnly.totalUnassignedCount)

        // Drawings-only after clearing notes.
        dao.deleteNote("n-only-1")
        dao.saveDrawing(BookDrawingEntity("d-only-1", "book_9_math_1", 3, "[]", 10L, LEGACY_UNASSIGNED_USER_ID, ""))
        val countDrawingsOnly = repo.countLegacyUnassignedReadingRecords(readingPrefs = null)
        assertEquals(1, countDrawingsOnly)
        val snapDrawingsOnly = repo.loadLegacyRecoverySnapshot("user-a", readingPrefs = null)
        assertEquals(1, snapDrawingsOnly.totalUnassignedCount)
    }

    @Test
    fun `reading state merge keeps max study counters independently of lastReadAt timestamp`() = runBlocking {
        val dao = db.bookReadingDao()
        db.libraryCatalogDao().insertLegacyMappings(
            listOf(LegacyBookMappingEntity("leg_merge_book", "ed_merge_target", "CONFIRMED"))
        )

        // Legacy row is OLDER (lastReadAt = 100) yet has HIGHER counters (900s, 50 pages).
        dao.saveReadingState(
            BookReadingStateEntity(
                bookId = "leg_merge_book",
                lastPage = 12,
                zoom = 1.8f,
                theme = "SEPIA",
                totalStudySeconds = 900L,
                uniquePagesCount = 50,
                lastReadAt = 100L,
                userId = LEGACY_UNASSIGNED_USER_ID,
                editionId = ""
            )
        )
        // Existing user row is NEWER (lastReadAt = 999) yet has LOWER counters (300s, 15 pages).
        dao.saveReadingState(
            BookReadingStateEntity(
                bookId = "ed_merge_target",
                lastPage = 30,
                zoom = 1.2f,
                theme = "NIGHT",
                totalStudySeconds = 300L,
                uniquePagesCount = 15,
                lastReadAt = 999L,
                userId = "user-a",
                editionId = "ed_merge_target"
            )
        )

        dao.claimAllLegacyRecordsForUser("user-a")
        dao.claimAllLegacyRecordsForUser("user-a")

        val merged = dao.getReadingStateSyncForUser("ed_merge_target", "user-a")
        assertNotNull(merged)
        assertEquals(900L, merged!!.totalStudySeconds)
        assertEquals(50, merged.uniquePagesCount)
        assertEquals(30, merged.lastPage)
        assertEquals(1.2f, merged.zoom, 0.001f)
        assertEquals("NIGHT", merged.theme)
        assertEquals(999L, merged.lastReadAt)
        assertNull(dao.getReadingStateSyncForUser("leg_merge_book", LEGACY_UNASSIGNED_USER_ID))
    }

    @Test
    fun `legacy SharedPreferences stats are detected migrated with page union and preserve ambiguous keys`() {
        val prefs = context.getSharedPreferences("test_legacy_stats_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val confirmedLegacy = "book_10_physics_1"
        val ambiguousLegacy = "book_10_ambig"
        val targetEd = "book-phys-2017"
        val targetKey = ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEd)
        val dailyTargetKey = ReadingPageActivityPolicy.dailyStorageKey("user-a", targetEd, "2026-12-20")

        prefs.edit()
            .putString("unique_pages_$confirmedLegacy", "1,2,3")
            .putString("daily_human_unique_pages_${confirmedLegacy}_2026-12-20", "2,4")
            .putString("unique_pages_$ambiguousLegacy", "7,8")
            .putString(targetKey, "3,5")
            .commit()

        val found = ReadingPageActivityPolicy.findLegacyUnassignedPrefsKeys(
            prefs = prefs,
            confirmedLegacyIds = setOf(confirmedLegacy),
            ambiguousLegacyIds = setOf(ambiguousLegacy)
        )
        assertEquals(3, found.size)

        val result = ReadingPageActivityPolicy.migrateLegacyPrefsForUser(
            prefs = prefs,
            targetUserId = "user-a",
            confirmedLegacyToEdition = mapOf(confirmedLegacy to targetEd)
        )
        assertEquals(2, result.migratedCount)
        assertEquals(1, result.preservedUnmappedCount)

        // Union of existing {3,5} and legacy {1,2,3} => {1,2,3,5}.
        assertEquals(
            setOf(1, 2, 3, 5),
            ReadingPageActivityPolicy.parsePageIndices(prefs.getString(targetKey, null))
        )
        assertEquals(
            setOf(2, 4),
            ReadingPageActivityPolicy.parsePageIndices(prefs.getString(dailyTargetKey, null))
        )
        assertNull(prefs.getString("unique_pages_$confirmedLegacy", null))
        assertNull(prefs.getString("daily_human_unique_pages_${confirmedLegacy}_2026-12-20", null))
        assertEquals("7,8", prefs.getString("unique_pages_$ambiguousLegacy", null))
    }

    @Test
    fun `real catalog v2 metadata flows into BookItem through CatalogV2MetadataStore`() = runBlocking {
        seedBundledCatalog()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        val books = repo.observeLibraryBookFamilies("user-a").first()

        // KG age range.
        val kgBook = books.first { it.id == "book-071093209910df9b0987" }
        assertEquals("5-6", kgBook.ageRangeYears)
        assertEquals("المنهج اليمني", kgBook.curriculumName)
        assertNull(kgBook.curriculumYear)

        // Source anomalies.
        val science3 = books.first { it.id == "book-178ff7b802e41083df4a" }
        assertEquals("combined_full_copy", science3.volumeKind)
        assertEquals("combined_full_copy", science3.anomalyTreatment)
        assertEquals(listOf(1, 2), science3.containsParts)

        val science2 = books.first { it.id == "book-89d1191a0ca49deb02bb" }
        assertEquals("unsegmented_complete", science2.volumeKind)
        assertEquals("unsegmented_complete_with_part_1_only", science2.anomalyTreatment)

        val science7 = books.first { it.id == "book-33e55b8fc79463f3527a" }
        assertEquals("inferred_part_1", science7.anomalyTreatment)

        // Every projected BookItem keeps curriculumYear null (never defaulted to printYear).
        assertTrue(books.all { it.curriculumYear == null })
    }

    @Test
    fun `findCandidates returns empty for excluded source records and hash IDs and deduplicates by family`() = runBlocking {
        seedBundledCatalog()
        val dao = db.bookReadingDao()
        val excludedIds = listOf(
            "book-cee05c12ee9acae287f4",
            "book-c0a3b2054e7e6e784d96",
            "book-60ad8362c373b1feefbd",
            "book-bcf9a82ad155861f7ab5",
            "book_9_nonexistent_subject",
            "book-0123456789abcdef0123",
            "totally_unparseable_legacy_id"
        )
        excludedIds.forEachIndexed { idx, id ->
            dao.insertNote(
                BookNoteEntity(
                    id = "note-excl-$idx",
                    bookId = id,
                    pageIndex = 0,
                    noteText = "Note for $id",
                    userId = LEGACY_UNASSIGNED_USER_ID
                )
            )
        }
        // Structured key that matches a real grade+subject with 2014 & 2017 editions.
        dao.insertNote(
            BookNoteEntity(
                id = "note-track-test",
                bookId = "book_9_arabic_scientific",
                pageIndex = 0,
                noteText = "Track filter test",
                userId = LEGACY_UNASSIGNED_USER_ID
            )
        )
        dao.insertNote(
            BookNoteEntity(
                id = "note-dedup-test",
                bookId = "book_1_science_1",
                pageIndex = 0,
                noteText = "Family dedup test",
                userId = LEGACY_UNASSIGNED_USER_ID
            )
        )

        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        val snapshot = repo.loadLegacyRecoverySnapshot("user-a", readingPrefs = null)

        for (id in excludedIds) {
            val group = snapshot.ambiguousGroups.firstOrNull { it.legacyBookId == id }
            assertNotNull("Expected ambiguous group for $id", group)
            assertTrue(
                "Expected empty candidates for $id, got ${group!!.candidateEditions.map { it.editionId }}",
                group.candidateEditions.isEmpty()
            )
        }

        // Track mismatch (grade 9 arabic has GENERAL track, not SCIENTIFIC) returns empty instead of unrelated books.
        val wrongTrack = snapshot.ambiguousGroups.firstOrNull { it.legacyBookId == "book_9_arabic_scientific" }
        if (wrongTrack != null) {
            assertTrue(wrongTrack.candidateEditions.isEmpty())
        }

        // Any group with candidates must never contain duplicate bookFamilyIds.
        snapshot.ambiguousGroups.forEach { group ->
            val familyIds = group.candidateEditions.map { it.bookFamilyId }
            assertEquals(
                "Duplicate families in candidates for ${group.legacyBookId}",
                familyIds.distinct().size,
                familyIds.size
            )
        }
    }

    @Test
    fun `swapCatalogSnapshotAtomically migrates user_book_edition_preferences across changed book_family_id`() = runBlocking {
        val parsed = seedBundledCatalog()
        val catalogDao = db.libraryCatalogDao()
        // Pick a real family that has both 2014 and 2017 editions.
        val pairFamily = parsed.editions.groupBy { it.bookFamilyId }.entries.first { (_, eds) ->
            eds.any { it.publicationYear == 2014 } && eds.any { it.publicationYear == 2017 }
        }
        val ed2014 = pairFamily.value.first { it.publicationYear == 2014 }
        val ed2017 = pairFamily.value.first { it.publicationYear == 2017 }

        // Seed an "old" snapshot where the family IDs are completely different.
        val oldSnapshotId = "old-snap-v1"
        val oldFam2014 = "old_fam_alpha_for_2014"
        val oldFam2017 = "old_fam_beta_for_2017"
        val oldFamilies = parsed.families.map { f ->
            if (f.bookFamilyId == pairFamily.key) f.copy(bookFamilyId = oldFam2014, snapshotId = oldSnapshotId)
            else f.copy(snapshotId = oldSnapshotId)
        } + parsed.families.first { it.bookFamilyId == pairFamily.key }.copy(
            bookFamilyId = oldFam2017,
            snapshotId = oldSnapshotId
        )
        val oldEditions = parsed.editions.map { e ->
            when (e.editionId) {
                ed2014.editionId -> e.copy(bookFamilyId = oldFam2014, snapshotId = oldSnapshotId)
                ed2017.editionId -> e.copy(bookFamilyId = oldFam2017, snapshotId = oldSnapshotId)
                else -> e.copy(snapshotId = oldSnapshotId)
            }
        }
        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = parsed.snapshot.copy(snapshotId = oldSnapshotId),
            families = oldFamilies,
            editions = oldEditions,
            legacyMappings = emptyList(),
            projectedLegacyBooks = emptyList()
        )

        // User A chose 2014 (newer updatedAt=2000) under oldFam2014 AND has an older stale 2017 pref (updatedAt=1000) under oldFam2017.
        // User B chose 2014 under oldFam2014.
        // User C has an unmapped editionId that must NOT be deleted.
        catalogDao.saveUserEditionPreference(
            com.magd.tanweer.data.local.UserBookEditionPreferenceEntity("user-a", oldFam2014, ed2014.editionId, 2000L)
        )
        catalogDao.saveUserEditionPreference(
            com.magd.tanweer.data.local.UserBookEditionPreferenceEntity("user-a", oldFam2017, ed2017.editionId, 1000L)
        )
        catalogDao.saveUserEditionPreference(
            com.magd.tanweer.data.local.UserBookEditionPreferenceEntity("user-b", oldFam2014, ed2014.editionId, 1500L)
        )
        catalogDao.saveUserEditionPreference(
            com.magd.tanweer.data.local.UserBookEditionPreferenceEntity("user-c", "old_unmapped_fam", "nonexistent-ed", 500L)
        )

        // Swap to the new real catalog v2 snapshot.
        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = parsed.snapshot,
            families = parsed.families,
            editions = parsed.editions,
            legacyMappings = parsed.legacyMappings,
            projectedLegacyBooks = emptyList()
        )

        // User A: conflict resolved deterministically to newest updatedAt (2014) under NEW family ID; old rows deleted.
        val userANew = catalogDao.getUserEditionPreference("user-a", pairFamily.key)
        assertNotNull(userANew)
        assertEquals(ed2014.editionId, userANew!!.selectedEditionId)
        assertEquals(2000L, userANew.updatedAt)
        assertNull(catalogDao.getUserEditionPreference("user-a", oldFam2014))
        assertNull(catalogDao.getUserEditionPreference("user-a", oldFam2017))

        // User B: 2014 choice preserved under NEW family ID.
        val userBNew = catalogDao.getUserEditionPreference("user-b", pairFamily.key)
        assertNotNull(userBNew)
        assertEquals(ed2014.editionId, userBNew!!.selectedEditionId)
        assertEquals(1500L, userBNew.updatedAt)
        assertNull(catalogDao.getUserEditionPreference("user-b", oldFam2014))

        // User C: unmapped preference preserved safely (never deleted).
        val userC = catalogDao.getUserEditionPreference("user-c", "old_unmapped_fam")
        assertNotNull(userC)
        assertEquals("nonexistent-ed", userC!!.selectedEditionId)
    }

    @Test
    fun `migrateLegacyPrefsForUser unions multiple legacy keys mapping to same edition and archive keeps prefs linked`() = runBlocking {
        seedBundledCatalog()
        val prefs = context.getSharedPreferences("test_multi_legacy_union", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val legA = "book_9_arabic_1"
        val legB = "book_9_ar_1"
        val ambigId = "book_9_ambig_arch"
        val targetEd = "book-target-union-2017"
        val lifeKey = ReadingPageActivityPolicy.lifetimeStorageKey("user-u", targetEd)
        val dailyKey1 = ReadingPageActivityPolicy.dailyStorageKey("user-u", targetEd, "2026-12-21")
        val dailyKey2 = ReadingPageActivityPolicy.dailyStorageKey("user-u", targetEd, "2026-12-22")

        prefs.edit()
            .putString("unique_pages_$legA", "1,2,3")
            .putString("unique_pages_$legB", "3,4,5")
            .putString("daily_human_unique_pages_${legA}_2026-12-21", "10,11")
            .putString("daily_human_unique_pages_${legB}_2026-12-21", "11,12")
            .putString("daily_human_unique_pages_${legB}_2026-12-22", "20")
            .putString("unique_pages_$ambigId", "7,8")
            .putString("daily_human_unique_pages_${ambigId}_2026-12-21", "9")
            .commit()

        val mapping = mapOf(legA to targetEd, legB to targetEd)
        val res1 = ReadingPageActivityPolicy.migrateLegacyPrefsForUser(prefs, "user-u", mapping)
        assertEquals(5, res1.migratedCount)
        assertEquals(2, res1.preservedUnmappedCount)

        // Must be the FULL union (NOT last-write-wins).
        assertEquals(setOf(1, 2, 3, 4, 5), ReadingPageActivityPolicy.parsePageIndices(prefs.getString(lifeKey, null)))
        assertEquals(setOf(10, 11, 12), ReadingPageActivityPolicy.parsePageIndices(prefs.getString(dailyKey1, null)))
        assertEquals(setOf(20), ReadingPageActivityPolicy.parsePageIndices(prefs.getString(dailyKey2, null)))
        assertNull(prefs.getString("unique_pages_$legA", null))
        assertNull(prefs.getString("unique_pages_$legB", null))

        // Repeat run is idempotent.
        val res2 = ReadingPageActivityPolicy.migrateLegacyPrefsForUser(prefs, "user-u", mapping)
        assertEquals(0, res2.migratedCount)
        assertEquals(setOf(1, 2, 3, 4, 5), ReadingPageActivityPolicy.parsePageIndices(prefs.getString(lifeKey, null)))

        // Keep ambiguous book in archive: prefs must remain preserved AND linked on archived group.
        db.bookReadingDao().insertNote(
            BookNoteEntity(id = "note-arch-1", bookId = ambigId, pageIndex = 0, noteText = "Keep me", userId = LEGACY_UNASSIGNED_USER_ID)
        )
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        repo.keepLegacyBookInArchive("user-u", ambigId)
        assertEquals("7,8", prefs.getString("unique_pages_$ambigId", null))
        assertEquals("9", prefs.getString("daily_human_unique_pages_${ambigId}_2026-12-21", null))

        val snap = repo.loadLegacyRecoverySnapshot("user-u", readingPrefs = prefs)
        val archived = snap.archivedGroups.firstOrNull { it.legacyBookId == ambigId }
        assertNotNull(archived)
        assertEquals(2, archived!!.linkedPrefsKeysCount)
    }

    @Test
    fun `storage deletion preserves DB row on disk failure reports missing and cleans orphan files`() = runBlocking {
        seedBundledCatalog()
        val catalogDao = db.libraryCatalogDao()
        val pdfManager = PdfBookManager(context)
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        val booksDir = File(context.filesDir, "pdf_books").apply { mkdirs() }
        booksDir.listFiles()?.forEach { it.deleteRecursively() }

        val okFile = File(File(booksDir, "ed-ok").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        val failFile = File(File(booksDir, "ed-fail").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(2048) { 2 })
        }
        val corruptFile = File(File(booksDir, "ed-corrupt").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(256) { 3 })
        }
        val missingPath = File(File(booksDir, "ed-missing").apply { mkdirs() }, "book.pdf").absolutePath
        val orphanFile = File(File(booksDir, "ed-orphan").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(4096) { 4 })
        }

        catalogDao.upsertDownloadedEditionFile(
            DownloadedEditionFileEntity(
                editionId = "ed-ok",
                localPath = okFile.absolutePath,
                sha256 = "a".repeat(64),
                sizeBytes = okFile.length(),
                pageCount = 10,
                verificationStatus = "VERIFIED"
            )
        )
        catalogDao.upsertDownloadedEditionFile(
            DownloadedEditionFileEntity(
                editionId = "ed-fail",
                localPath = failFile.absolutePath,
                sha256 = "b".repeat(64),
                sizeBytes = failFile.length(),
                pageCount = 10,
                verificationStatus = "VERIFIED"
            )
        )
        catalogDao.upsertDownloadedEditionFile(
            DownloadedEditionFileEntity(
                editionId = "ed-corrupt",
                localPath = corruptFile.absolutePath,
                sha256 = "c".repeat(64),
                sizeBytes = 5000L,
                pageCount = 10,
                verificationStatus = "CORRUPT"
            )
        )
        catalogDao.upsertDownloadedEditionFile(
            DownloadedEditionFileEntity(
                editionId = "ed-missing",
                localPath = missingPath,
                sha256 = "d".repeat(64),
                sizeBytes = 2048L,
                pageCount = 10,
                verificationStatus = "VERIFIED"
            )
        )

        // Storage Manager must NOT hide missing or corrupt DB rows.
        val items = repo.getStorageManagerItems("user-a").associateBy { it.editionId }
        assertEquals(TanweerRepository.StorageItemStatus.OK, items["ed-ok"]?.status)
        assertEquals(TanweerRepository.StorageItemStatus.MISSING_FILE, items["ed-missing"]?.status)
        assertEquals(TanweerRepository.StorageItemStatus.CORRUPT, items["ed-corrupt"]?.status)

        // Single delete failure keeps DB row intact.
        val failedSingle = repo.deleteDownloadedEditionAndFileDetailed("ed-fail") { id, path ->
            pdfManager.deleteBookFileDetailed(id, path) { false }
        }
        assertEquals(PdfBookManager.FileDeleteStatus.FAILED, failedSingle.status)
        assertFalse(failedSingle.dbRowRemoved)
        assertNotNull(catalogDao.getDownloadedEditionFile("ed-fail"))
        assertTrue(failFile.exists())

        // Bulk delete with mixed outcomes reports exact real counts (never maxOf).
        val bulk = repo.deleteAllDownloadedEditionsAndFilesDetailed { id, path ->
            pdfManager.deleteBookFileDetailed(id, path) { file ->
                if (file.canonicalPath == failFile.canonicalPath) false else file.delete()
            }
        }
        assertEquals(2, bulk.deletedFiles) // ed-ok + ed-corrupt deleted on disk
        assertEquals(1, bulk.missingAlready) // ed-missing
        assertEquals(1, bulk.failedFiles) // ed-fail stayed on disk
        assertEquals(3, bulk.deletedDbRows)
        assertNotNull(catalogDao.getDownloadedEditionFile("ed-fail"))
        assertNull(catalogDao.getDownloadedEditionFile("ed-ok"))
        assertNull(catalogDao.getDownloadedEditionFile("ed-missing"))

        // Orphan detection & cleanup.
        val tracked = repo.getTrackedDownloadedPaths()
        val orphans = pdfManager.listOrphanedBookFiles(tracked)
        assertEquals(listOf(orphanFile.canonicalPath), orphans.map { it.canonicalPath })
        val cleanup = pdfManager.deleteOrphanedBookFiles(tracked)
        assertEquals(1, cleanup.deletedFiles)
        assertEquals(0, cleanup.failedFiles)
        assertEquals(4096L, cleanup.reclaimedBytes)
        assertFalse(orphanFile.exists())
        assertTrue(failFile.exists())
    }

    @Test
    fun `projectEditionWithMetadata updates metadata independently when switching editions`() = runBlocking {
        val parsed = seedBundledCatalog()
        val edA = parsed.editions.first { it.editionId == "book-178ff7b802e41083df4a" } // combined_full_copy
        val edB = parsed.editions.first { it.editionId == "book-071093209910df9b0987" } // KG ageRangeYears 5-6

        val snapshotMeta = com.magd.tanweer.data.model.CatalogV2MetadataStore.getForSnapshot(
            parsed.snapshot.snapshotId,
            context
        )
        assertNotNull(snapshotMeta)

        val itemA = BookCatalogResolver.projectEditionWithMetadata(
            edition = edA,
            familyEditions = listOf(edA, edB),
            snapshotMeta = snapshotMeta,
            isDownloadedOffline = false
        )
        assertEquals("combined_full_copy", itemA.volumeKind)
        assertEquals("combined_full_copy", itemA.anomalyTreatment)
        assertNull(itemA.ageRangeYears)

        val itemB = BookCatalogResolver.projectEditionWithMetadata(
            edition = edB,
            familyEditions = listOf(edA, edB),
            snapshotMeta = snapshotMeta,
            isDownloadedOffline = true
        )
        assertEquals("5-6", itemB.ageRangeYears)
        assertNull(itemB.anomalyTreatment)
        assertNull(itemB.volumeKind)
        assertEquals("yemen-national-curriculum", itemB.curriculumId)
    }

    @Test
    fun `prefs-only legacy IDs are discoverable archivable isolated per account and recoverable after restart`() = runBlocking {
        seedBundledCatalog()
        val prefs = context.getSharedPreferences("test_prefs_only_legacy_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val hashId = "book-deadbeef1234"
        val structId = "book_99_mystery_1"
        prefs.edit()
            .putString("unique_pages_$hashId", "1,3,5")
            .putString("daily_human_unique_pages_${hashId}_2026-12-20", "1,3")
            .putString("daily_human_unique_pages_${hashId}_2026-12-21", "5,8")
            .putString("unique_pages_$structId", "2,4")
            .commit()

        val repo1 = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        // Zero Room rows exist; both prefs-only IDs must still appear in ambiguousGroups with real page indices.
        val initialA = repo1.loadLegacyRecoverySnapshot("user-a", readingPrefs = prefs)
        val hashGroupA = initialA.ambiguousGroups.firstOrNull { it.legacyBookId == hashId }
        assertNotNull(hashGroupA)
        assertTrue(hashGroupA!!.isPrefsOnly)
        assertEquals(3, hashGroupA.linkedPrefsKeysCount)
        assertEquals(setOf(1, 3, 5), hashGroupA.lifetimePages)
        assertEquals(setOf(1, 3), hashGroupA.dailyPagesByDate["2026-12-20"])
        assertEquals(setOf(5, 8), hashGroupA.dailyPagesByDate["2026-12-21"])
        assertTrue(initialA.ambiguousGroups.any { it.legacyBookId == structId && it.isPrefsOnly })
        assertTrue(initialA.archivedGroups.isEmpty())

        // Archive prefs-only ID for user-a without deleting raw keys.
        repo1.keepLegacyBookInArchive("user-a", hashId, readingPrefs = prefs)
        assertEquals("1,3,5", prefs.getString("unique_pages_$hashId", null))
        assertEquals("1,3", prefs.getString("daily_human_unique_pages_${hashId}_2026-12-20", null))
        assertEquals("5,8", prefs.getString("daily_human_unique_pages_${hashId}_2026-12-21", null))

        // Simulate restart with a fresh repository instance.
        val repoAfterRestart = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })
        val snapA = repoAfterRestart.loadLegacyRecoverySnapshot("user-a", readingPrefs = prefs)
        assertFalse(snapA.ambiguousGroups.any { it.legacyBookId == hashId })
        val archA = snapA.archivedGroups.firstOrNull { it.legacyBookId == hashId }
        assertNotNull(archA)
        assertTrue(archA!!.isPrefsOnly)
        assertEquals(setOf(1, 3, 5), archA.lifetimePages)
        assertEquals(setOf(5, 8), archA.dailyPagesByDate["2026-12-21"])

        // Per-account isolation: user-b must NOT inherit user-a's archive entry or stats.
        val snapB = repoAfterRestart.loadLegacyRecoverySnapshot("user-b", readingPrefs = prefs)
        assertTrue(snapB.archivedGroups.none { it.legacyBookId == hashId })
        assertTrue(snapB.ambiguousGroups.any { it.legacyBookId == hashId && it.isPrefsOnly })
        assertNull(prefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-b", "book-071093209910df9b0987"), null))

        // Explicit assignment by user-a migrates full page sets and clears archive marker.
        val targetEd = "book-071093209910df9b0987"
        prefs.edit().putString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEd), "1,9").commit()
        repoAfterRestart.resolveLegacyBookToEdition("user-a", hashId, targetEd, readingPrefs = prefs)

        assertEquals(
            setOf(1, 3, 5, 9),
            ReadingPageActivityPolicy.parsePageIndices(
                prefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEd), null)
            )
        )
        assertEquals(
            setOf(1, 3),
            ReadingPageActivityPolicy.parsePageIndices(
                prefs.getString(ReadingPageActivityPolicy.dailyStorageKey("user-a", targetEd, "2026-12-20"), null)
            )
        )
        assertEquals(
            setOf(5, 8),
            ReadingPageActivityPolicy.parsePageIndices(
                prefs.getString(ReadingPageActivityPolicy.dailyStorageKey("user-a", targetEd, "2026-12-21"), null)
            )
        )
        assertNull(prefs.getString("unique_pages_$hashId", null))
        assertTrue(ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(prefs, "user-a").isEmpty())
        assertEquals("2,4", prefs.getString("unique_pages_$structId", null))
        assertNull(prefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-b", targetEd), null))
    }

    @Test
    fun `pdf safe orphan cleanup protects active resumable and corrupt backups handles race and reports exact counts`() = runBlocking {
        val pdfManager = PdfBookManager(context)
        val booksDir = File(context.filesDir, "pdf_books").apply { mkdirs() }
        booksDir.listFiles()?.forEach { it.deleteRecursively() }

        // 1. Tracked valid book
        val trackedFile = File(File(booksDir, "ed-tracked").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        // 2. Active download with .pdf.part and .pdf.part.meta
        val activeDir = File(booksDir, "ed-active").apply { mkdirs() }
        val activePart = File(activeDir, "book.pdf.part").apply { writeBytes(ByteArray(512) { 2 }) }
        val activeMeta = File(activeDir, "book.pdf.part.meta").apply { writeText("\"etag-active\"") }
        // 3. Resumable (inactive) download with .pdf.part and .pdf.part.meta
        val resumableDir = File(booksDir, "ed-resumable").apply { mkdirs() }
        val resumablePart = File(resumableDir, "book.pdf.part").apply { writeBytes(ByteArray(768) { 3 }) }
        val resumableMeta = File(resumableDir, "book.pdf.part.meta").apply { writeText("\"etag-resume\"") }
        // 4. Preserved corrupt backup
        val corruptBackup = File(File(booksDir, "ed-corrupt-bak").apply { mkdirs() }, "book.pdf.corrupt-12345").apply {
            writeBytes(ByteArray(1024) { 4 })
        }
        // 5. Genuine abandoned completed PDF
        val orphanDone = File(File(booksDir, "ed-orphan-done").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(4096) { 5 })
        }
        // 6. Genuine orphan where disk deletion fails
        val orphanFail = File(File(booksDir, "ed-orphan-fail").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(2048) { 6 })
        }
        // 7. Race-condition PDF that registers as active right before deletion
        val orphanRace = File(File(booksDir, "ed-orphan-race").apply { mkdirs() }, "book.pdf").apply {
            writeBytes(ByteArray(1024) { 7 })
        }

        val trackedPaths = setOf(trackedFile.absolutePath)
        PdfBookManager.markDownloadActive("ed-active", listOf(activePart.absolutePath, activeMeta.absolutePath))
        try {
            // listOrphanedBookFiles returns ONLY completed orphan PDFs.
            val listedOrphans = pdfManager.listOrphanedBookFiles(trackedPaths).map { it.canonicalPath }.toSet()
            assertEquals(
                setOf(orphanDone.canonicalPath, orphanFail.canonicalPath, orphanRace.canonicalPath),
                listedOrphans
            )

            // Default cleanup keeps active, resumable, corrupt backup, race-protected, and reports exact failure.
            val report = pdfManager.deleteOrphanedBookFilesDetailed(
                trackedPaths = trackedPaths,
                includeCorruptBackups = false,
                isPathProtectedNow = { file ->
                    if (file.canonicalPath == orphanRace.canonicalPath) {
                        PdfBookManager.markDownloadActive("ed-orphan-race", listOf(file.absolutePath))
                        true
                    } else false
                },
                fileDeleter = { file ->
                    if (file.canonicalPath == orphanFail.canonicalPath) false else file.delete()
                }
            )
            assertEquals(1, report.deletedFiles)
            assertEquals(1, report.failedFiles)
            assertEquals(6, report.keptFiles) // activePart, activeMeta, resumablePart, resumableMeta, corruptBackup, orphanRace
            assertEquals(4096L, report.reclaimedBytes)
            assertFalse(orphanDone.exists())
            assertTrue(orphanFail.exists())
            assertTrue(orphanRace.exists())
            assertTrue(activePart.exists())
            assertTrue(activeMeta.exists())
            assertTrue(resumablePart.exists())
            assertTrue(resumableMeta.exists())
            assertTrue(corruptBackup.exists())
            assertTrue(trackedFile.exists())

            assertTrue(report.keptItems.any { it.path == activePart.absolutePath && it.category == PdfBookManager.DiskFileCategory.ACTIVE_DOWNLOAD })
            assertTrue(report.keptItems.any { it.path == resumablePart.absolutePath && it.category == PdfBookManager.DiskFileCategory.RESUMABLE_PARTIAL })
            assertTrue(report.keptItems.any { it.path == corruptBackup.absolutePath && it.category == PdfBookManager.DiskFileCategory.CORRUPT_BACKUP })

            // cleanupOrphanedDownloadFiles with maxAgeMillis=0 must still protect active downloads and corrupt backups.
            val oldTime = System.currentTimeMillis() - 10_000L
            activePart.setLastModified(oldTime)
            resumablePart.setLastModified(oldTime)
            pdfManager.cleanupOrphanedDownloadFiles(maxAgeMillis = 0L)
            assertTrue("Active .part must NEVER be deleted by cleanupOrphanedDownloadFiles", activePart.exists())
            assertTrue("Corrupt backup must NEVER be deleted by cleanupOrphanedDownloadFiles", corruptBackup.exists())

            // Recreate a fresh resumable partial to ensure explicit corrupt discard never touches partials.
            resumablePart.writeBytes(ByteArray(256) { 9 })
            resumableMeta.writeText("\"etag-resume-2\"")
            val discardCorruptReport = pdfManager.deleteOrphanedBookFilesDetailed(
                trackedPaths = trackedPaths + orphanFail.absolutePath,
                includeCorruptBackups = true
            )
            assertEquals(1, discardCorruptReport.deletedFiles)
            assertFalse(corruptBackup.exists())
            assertTrue(activePart.exists())
            assertTrue(resumablePart.exists())
            assertTrue(resumableMeta.exists())
        } finally {
            PdfBookManager.unmarkDownloadActive("ed-active", listOf(activePart.absolutePath, activeMeta.absolutePath))
            PdfBookManager.unmarkDownloadActive("ed-orphan-race", listOf(orphanRace.absolutePath))
        }
    }

    private class FaultInjectableSharedPreferences(
        private val delegate: android.content.SharedPreferences,
        var failPutCommit: Boolean = false,
        var failRemoveCommit: Boolean = false
    ) : android.content.SharedPreferences by delegate {
        override fun edit(): android.content.SharedPreferences.Editor {
            val inner = delegate.edit()
            var hasPut = false
            var hasRemove = false
            return object : android.content.SharedPreferences.Editor by inner {
                override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor {
                    hasPut = true
                    inner.putString(key, value)
                    return this
                }

                override fun putStringSet(key: String?, values: MutableSet<String>?): android.content.SharedPreferences.Editor {
                    hasPut = true
                    inner.putStringSet(key, values)
                    return this
                }

                override fun remove(key: String?): android.content.SharedPreferences.Editor {
                    hasRemove = true
                    inner.remove(key)
                    return this
                }

                override fun commit(): Boolean {
                    if (hasPut && failPutCommit) return false
                    if (hasRemove && failRemoveCommit) return false
                    return inner.commit()
                }
            }
        }
    }

    @Test
    fun `sharedPreferences commit failures never report success preserve old stats and retry idempotently`() = runBlocking {
        seedBundledCatalog()
        val rawPrefs = context.getSharedPreferences("test_commit_fail_${System.nanoTime()}", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val confirmedLegacyId = "book_12_confirmed_test"
        val targetEditionId = "book-071093209910df9b0987"
        val archivedPrefsOnlyId = "book-deadbeef9999"

        db.libraryCatalogDao().insertLegacyMappings(
            listOf(
                com.magd.tanweer.data.local.LegacyBookMappingEntity(
                    legacyBookId = confirmedLegacyId,
                    confirmedEditionId = targetEditionId,
                    mappingStatus = "CONFIRMED",
                    reason = "test confirmed"
                )
            )
        )

        rawPrefs.edit()
            .putString("unique_pages_$confirmedLegacyId", "1,2,3")
            .putString("daily_human_unique_pages_${confirmedLegacyId}_2026-12-22", "2,3")
            .putString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEditionId), "3,7")
            .putString("unique_pages_$archivedPrefsOnlyId", "4,5")
            .commit()

        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        // 1. writeEditor.commit() returns false -> no old keys deleted, migratedCount == 0, remaining > 0.
        val writeFailPrefs = FaultInjectableSharedPreferences(rawPrefs, failPutCommit = true)
        val writeFailOutcome = repo.claimLegacyReadingRecordsDetailed("user-a", writeFailPrefs)
        assertFalse(writeFailOutcome.isSuccess)
        assertFalse(writeFailOutcome.writeCommitted)
        assertFalse(writeFailOutcome.deleteCommitted)
        assertEquals(0, writeFailOutcome.migratedPrefsCount)
        assertEquals(2, writeFailOutcome.failedPrefsCount)
        assertEquals(3, writeFailOutcome.remainingCount) // 2 failed confirmed + 1 unmapped
        assertEquals("1,2,3", rawPrefs.getString("unique_pages_$confirmedLegacyId", null))
        assertEquals("3,7", rawPrefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEditionId), null))

        // 2. deleteEditor.commit() returns false -> union written, old keys remain visible & recoverable.
        val deleteFailPrefs = FaultInjectableSharedPreferences(rawPrefs, failRemoveCommit = true)
        val deleteFailOutcome = repo.claimLegacyReadingRecordsDetailed("user-a", deleteFailPrefs)
        assertFalse(deleteFailOutcome.isSuccess)
        assertTrue(deleteFailOutcome.writeCommitted)
        assertFalse(deleteFailOutcome.deleteCommitted)
        assertEquals(0, deleteFailOutcome.migratedPrefsCount)
        assertEquals(2, deleteFailOutcome.failedPrefsCount)
        assertEquals(3, deleteFailOutcome.remainingCount)
        assertEquals("1,2,3", rawPrefs.getString("unique_pages_$confirmedLegacyId", null))
        assertEquals(
            setOf(1, 2, 3, 7),
            ReadingPageActivityPolicy.parsePageIndices(
                rawPrefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEditionId), null)
            )
        )

        // 3. Retry after commit failure succeeds idempotently with exact page-set union.
        val retryOutcome = repo.claimLegacyReadingRecordsDetailed("user-a", rawPrefs)
        assertTrue(retryOutcome.isSuccess)
        assertTrue(retryOutcome.writeCommitted)
        assertTrue(retryOutcome.deleteCommitted)
        assertEquals(2, retryOutcome.migratedPrefsCount)
        assertEquals(0, retryOutcome.failedPrefsCount)
        assertEquals(1, retryOutcome.remainingCount) // only archivedPrefsOnlyId remains
        assertNull(rawPrefs.getString("unique_pages_$confirmedLegacyId", null))
        assertEquals(
            setOf(1, 2, 3, 7),
            ReadingPageActivityPolicy.parsePageIndices(
                rawPrefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEditionId), null)
            )
        )

        // 4. keepLegacyBookInArchive commit failure returns false and leaves record unassigned.
        val archiveFailPrefs = FaultInjectableSharedPreferences(rawPrefs, failPutCommit = true)
        assertFalse(repo.keepLegacyBookInArchive("user-a", archivedPrefsOnlyId, archiveFailPrefs))
        assertTrue(ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, "user-a").isEmpty())
        val afterArchiveFail = repo.loadLegacyRecoverySnapshot("user-a", rawPrefs)
        assertTrue(afterArchiveFail.ambiguousGroups.any { it.legacyBookId == archivedPrefsOnlyId })

        // Archive succeeds now.
        assertTrue(repo.keepLegacyBookInArchive("user-a", archivedPrefsOnlyId, rawPrefs))
        assertTrue(archivedPrefsOnlyId in ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, "user-a"))

        // 5. Archived prefs-only record assignment fails when commit returns false -> stays archived & raw keys preserved.
        val assignFailPrefs = FaultInjectableSharedPreferences(rawPrefs, failPutCommit = true)
        assertFalse(repo.resolveLegacyBookToEdition("user-a", archivedPrefsOnlyId, targetEditionId, assignFailPrefs))
        assertTrue(archivedPrefsOnlyId in ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, "user-a"))
        assertEquals("4,5", rawPrefs.getString("unique_pages_$archivedPrefsOnlyId", null))

        // Retry assignment succeeds and preserves full page-set union.
        assertTrue(repo.resolveLegacyBookToEdition("user-a", archivedPrefsOnlyId, targetEditionId, rawPrefs))
        assertTrue(ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, "user-a").isEmpty())
        assertNull(rawPrefs.getString("unique_pages_$archivedPrefsOnlyId", null))
        assertEquals(
            setOf(1, 2, 3, 4, 5, 7),
            ReadingPageActivityPolicy.parsePageIndices(
                rawPrefs.getString(ReadingPageActivityPolicy.lifetimeStorageKey("user-a", targetEditionId), null)
            )
        )
    }

    @Test
    fun `resolveLegacyBookToEdition aborts without updating Room when unarchive commit fails for Room-only archived record`() = runBlocking {
        seedBundledCatalog()
        val rawPrefs = context.getSharedPreferences("test_unarchive_room_only_${System.nanoTime()}", Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val roomOnlyLegacyId = "book_88_room_only_archived"
        val targetEditionId = "book-071093209910df9b0987"
        val userId = "user-a"

        // Seed Room-only reading record under legacy ID (NO raw reading-stat prefs keys).
        val secondArchivedId = "book_89_room_only_archived_two"
        db.bookReadingDao().saveReadingState(
            com.magd.tanweer.data.local.BookReadingStateEntity(
                bookId = roomOnlyLegacyId,
                userId = userId,
                lastPage = 12,
                uniquePagesCount = 5,
                lastReadAt = 1000L,
                editionId = ""
            )
        )
        db.bookReadingDao().saveReadingState(
            com.magd.tanweer.data.local.BookReadingStateEntity(
                bookId = secondArchivedId,
                userId = userId,
                lastPage = 7,
                uniquePagesCount = 3,
                lastReadAt = 900L,
                editionId = ""
            )
        )
        // Only the archive marker exists in SharedPreferences (2 items -> putStringSet path first).
        assertTrue(ReadingPageActivityPolicy.archiveLegacyPrefsForUser(rawPrefs, userId, roomOnlyLegacyId))
        assertTrue(ReadingPageActivityPolicy.archiveLegacyPrefsForUser(rawPrefs, userId, secondArchivedId))
        assertTrue(roomOnlyLegacyId in ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, userId))

        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        // 1a. Inject putStringSet commit() failure (2 -> 1 archived ID) -> MUST return false & leave Room untouched.
        val failPutPrefs = FaultInjectableSharedPreferences(rawPrefs, failPutCommit = true)
        assertFalse(repo.resolveLegacyBookToEdition(userId, roomOnlyLegacyId, targetEditionId, failPutPrefs))
        assertTrue(roomOnlyLegacyId in ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, userId))
        assertNotNull(db.bookReadingDao().getReadingStateSyncForUser(roomOnlyLegacyId, userId))
        assertNull(db.bookReadingDao().getReadingStateSyncForUser(targetEditionId, userId))

        // 1b. Retry first record with healthy prefs -> migrates first record, leaves only secondArchivedId in marker.
        assertTrue(repo.resolveLegacyBookToEdition(userId, roomOnlyLegacyId, targetEditionId, rawPrefs))
        assertEquals(setOf(secondArchivedId), ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, userId))
        assertNull(db.bookReadingDao().getReadingStateSyncForUser(roomOnlyLegacyId, userId))
        assertEquals(12, db.bookReadingDao().getReadingStateSyncForUser(targetEditionId, userId)?.lastPage)

        // 2a. Inject remove commit() failure (1 -> 0 archived ID) -> MUST return false & leave Room untouched.
        val failRemovePrefs = FaultInjectableSharedPreferences(rawPrefs, failRemoveCommit = true)
        assertFalse(repo.resolveLegacyBookToEdition(userId, secondArchivedId, targetEditionId, failRemovePrefs))
        assertEquals(setOf(secondArchivedId), ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, userId))
        assertNotNull(db.bookReadingDao().getReadingStateSyncForUser(secondArchivedId, userId))

        // 2b. Retry second record with healthy prefs -> removes marker & merges Room row idempotently.
        assertTrue(repo.resolveLegacyBookToEdition(userId, secondArchivedId, targetEditionId, rawPrefs))
        assertTrue(ReadingPageActivityPolicy.getArchivedLegacyPrefsIdsForUser(rawPrefs, userId).isEmpty())
        assertNull(db.bookReadingDao().getReadingStateSyncForUser(secondArchivedId, userId))
        val migrated = db.bookReadingDao().getReadingStateSyncForUser(targetEditionId, userId)
        assertNotNull(migrated)
        assertEquals(12, migrated?.lastPage)
    }

    @Test
    fun `archived prefs-only records are excluded from unassigned counts and isolated per account`() = runBlocking {
        seedBundledCatalog()
        val prefs = context.getSharedPreferences("test_archive_counts_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val archivableId = "book-aabbccdd1111"
        val otherUnassignedId = "book_99_other_unmapped_1"
        prefs.edit()
            .putString("unique_pages_$archivableId", "1,2")
            .putString("daily_human_unique_pages_${archivableId}_2026-12-23", "2")
            .putString("unique_pages_$otherUnassignedId", "9")
            .commit()

        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        val beforeA = repo.loadLegacyRecoverySnapshot("user-a", prefs)
        assertEquals(3, beforeA.unassignedPrefsKeysCount)
        assertEquals(0, beforeA.archivedPrefsKeysCount)
        assertEquals(0, beforeA.confirmedPrefsKeysCount)
        assertEquals(3, beforeA.totalUnassignedCount)

        // Archive archivableId (2 keys) for user-a.
        assertTrue(repo.keepLegacyBookInArchive("user-a", archivableId, prefs))

        val afterA = repo.loadLegacyRecoverySnapshot("user-a", prefs)
        assertEquals(1, afterA.unassignedPrefsKeysCount)
        assertEquals(2, afterA.archivedPrefsKeysCount)
        assertEquals(0, afterA.confirmedPrefsKeysCount)
        assertEquals(1, afterA.totalUnassignedCount)
        assertEquals(1, afterA.archivedGroups.size)
        assertEquals(1, repo.countLegacyUnassignedReadingRecords(prefs, userId = "user-a"))

        // Another account (user-b) still sees all 3 genuinely unassigned keys.
        val snapB = repo.loadLegacyRecoverySnapshot("user-b", prefs)
        assertEquals(3, snapB.unassignedPrefsKeysCount)
        assertEquals(0, snapB.archivedPrefsKeysCount)
        assertEquals(3, snapB.totalUnassignedCount)
        assertEquals(3, repo.countLegacyUnassignedReadingRecords(prefs, userId = "user-b"))

        // Archive the remaining prefs-only record for user-a -> totalUnassignedCount drops to 0.
        assertTrue(repo.keepLegacyBookInArchive("user-a", otherUnassignedId, prefs))
        val allArchivedA = repo.loadLegacyRecoverySnapshot("user-a", prefs)
        assertEquals(0, allArchivedA.unassignedPrefsKeysCount)
        assertEquals(3, allArchivedA.archivedPrefsKeysCount)
        assertEquals(0, allArchivedA.confirmedPrefsKeysCount)
        assertEquals(0, allArchivedA.totalUnassignedCount)
        assertEquals(0, repo.countLegacyUnassignedReadingRecords(prefs, userId = "user-a"))
    }

    @Test
    fun `pdf resumable partials older than 30 days are preserved by default and cleaned only explicitly`() = runBlocking {
        val pdfManager = PdfBookManager(context)
        val booksDir = File(context.filesDir, "pdf_books").apply { mkdirs() }
        booksDir.listFiles()?.forEach { it.deleteRecursively() }

        val now = System.currentTimeMillis()
        val fortyDaysAgo = now - (40L * 24 * 60 * 60 * 1000)

        // 1. Stale resumable partial + meta (>40 days old, inactive)
        val staleDir = File(booksDir, "ed-stale-partial").apply { mkdirs() }
        val stalePart = File(staleDir, "book.pdf.part").apply {
            writeBytes(ByteArray(1500) { 1 })
            setLastModified(fortyDaysAgo)
        }
        val staleMeta = File(staleDir, "book.pdf.part.meta").apply {
            writeText("\"etag-stale\"")
            setLastModified(fortyDaysAgo)
        }

        // 2. Active download partial + meta (>40 days old, currently active)
        val activeDir = File(booksDir, "ed-active-old").apply { mkdirs() }
        val activePart = File(activeDir, "book.pdf.part").apply {
            writeBytes(ByteArray(900) { 2 })
            setLastModified(fortyDaysAgo)
        }
        val activeMeta = File(activeDir, "book.pdf.part.meta").apply {
            writeText("\"etag-active-old\"")
            setLastModified(fortyDaysAgo)
        }

        // 3. Recent interrupted download partial + meta
        val recentDir = File(booksDir, "ed-recent-interrupted").apply { mkdirs() }
        val recentPart = File(recentDir, "book.pdf.part").apply {
            writeBytes(ByteArray(600) { 3 })
            setLastModified(now)
        }
        val recentMeta = File(recentDir, "book.pdf.part.meta").apply {
            writeText("\"etag-recent\"")
            setLastModified(now)
        }

        PdfBookManager.markDownloadActive("ed-active-old", listOf(activePart.absolutePath, activeMeta.absolutePath))
        try {
            // Default cleanup MUST NOT remove resumable partials or metadata even when >30 days old.
            val autoCleaned = pdfManager.cleanupOrphanedDownloadFiles()
            assertEquals(0, autoCleaned)
            assertTrue(stalePart.exists())
            assertTrue(staleMeta.exists())
            assertTrue(activePart.exists())
            assertTrue(activeMeta.exists())
            assertTrue(recentPart.exists())
            assertTrue(recentMeta.exists())

            val defaultReport = pdfManager.deleteOrphanedBookFilesDetailed(trackedPaths = emptySet())
            assertEquals(0, defaultReport.deletedFiles)
            assertEquals(0, defaultReport.failedFiles)
            assertEquals(6, defaultReport.keptFiles)
            assertTrue(stalePart.exists())
            assertTrue(staleMeta.exists())

            // Simulate app restart with fresh manager instance -> interrupted partials remain intact.
            val restartedManager = PdfBookManager(context)
            val staleList = restartedManager.listStaleResumablePartials(nowMillis = now).map { it.canonicalPath }.toSet()
            assertEquals(setOf(stalePart.canonicalPath, staleMeta.canonicalPath), staleList)

            // Explicit user-confirmed stale partial cleanup deletes ONLY inactive stale partial + meta.
            val expectedStaleBytes = stalePart.length() + staleMeta.length()
            val explicitReport = restartedManager.deleteStalePartialDownloadsDetailed(
                trackedPaths = emptySet(),
                nowMillis = now
            )
            assertEquals(2, explicitReport.deletedFiles)
            assertEquals(0, explicitReport.failedFiles)
            assertEquals(4, explicitReport.keptFiles)
            assertEquals(expectedStaleBytes, explicitReport.reclaimedBytes)
            assertFalse(stalePart.exists())
            assertFalse(staleMeta.exists())
            assertTrue(activePart.exists())
            assertTrue(activeMeta.exists())
            assertTrue(recentPart.exists())
            assertTrue(recentMeta.exists())
        } finally {
            PdfBookManager.unmarkDownloadActive("ed-active-old", listOf(activePart.absolutePath, activeMeta.absolutePath))
        }
    }

    @Test
    fun `observeEditionsForFamily excludes inactive snapshot editions and setUserPreferredEdition validates active snapshot`() = runBlocking {
        val catalogDao = db.libraryCatalogDao()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        val familyId = "fam-snapshot-filter"
        val otherFamilyId = "fam-other"
        val oldSnap = com.magd.tanweer.data.local.BookCatalogSnapshotEntity(
            snapshotId = "snap-old",
            schemaVersion = 2,
            catalogVersion = "2",
            generatedAt = "2026-01-01T00:00:00Z",
            contentHash = "hash-old",
            totalFamilies = 1,
            totalEditions = 1,
            isActive = true
        )
        val famOld = com.magd.tanweer.data.local.BookFamilyEntity(
            bookFamilyId = familyId,
            gradeId = 5,
            subjectId = "math",
            subjectNameAr = "الرياضيات",
            titleAr = "الرياضيات",
            snapshotId = "snap-old"
        )
        val edOld2014 = com.magd.tanweer.data.local.BookEditionEntity(
            editionId = "ed-deprecated-2014",
            bookFamilyId = familyId,
            editionLabel = "طبعة قديمة 2014",
            gradeId = 5,
            subjectId = "math",
            subjectName = "الرياضيات",
            title = "الرياضيات 2014",
            downloadUrl = "https://github.com/example/old.pdf",
            sha256 = "1".repeat(64),
            sizeBytes = 1024L,
            publicationYear = 2014,
            isDefault = true,
            snapshotId = "snap-old"
        )
        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = oldSnap,
            families = listOf(famOld),
            editions = listOf(edOld2014),
            legacyMappings = emptyList(),
            projectedLegacyBooks = emptyList()
        )

        // New active snapshot keeps ONLY ed-active-2017 for familyId and adds a second family for mismatch test.
        // Old snapshot MUST stay retained in book_editions for rollback.
        val newSnap = oldSnap.copy(
            snapshotId = "snap-new",
            generatedAt = "2026-12-28T00:00:00Z",
            contentHash = "hash-new",
            totalFamilies = 2,
            totalEditions = 2
        )
        val edNew2017 = edOld2014.copy(
            editionId = "ed-active-2017",
            editionLabel = "طبعة 2017",
            title = "الرياضيات 2017",
            publicationYear = 2017,
            isDefault = true,
            snapshotId = "snap-new"
        )
        val edOther = edOld2014.copy(
            editionId = "ed-other-2017",
            bookFamilyId = otherFamilyId,
            editionLabel = "طبعة أخرى",
            title = "علوم 2017",
            publicationYear = 2017,
            isDefault = true,
            snapshotId = "snap-new"
        )
        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = newSnap,
            families = listOf(
                famOld.copy(snapshotId = "snap-new"),
                famOld.copy(bookFamilyId = otherFamilyId, subjectId = "science", subjectNameAr = "العلوم", titleAr = "العلوم", snapshotId = "snap-new")
            ),
            editions = listOf(edNew2017, edOther),
            legacyMappings = emptyList(),
            projectedLegacyBooks = emptyList()
        )

        // 1. Previous snapshot edition is retained in DB for rollback, but excluded from observeEditionsForFamily().
        assertNotNull(catalogDao.getEditionById("ed-deprecated-2014"))
        val visibleEditions = repo.observeEditionsForFamily(familyId).first()
        assertEquals(listOf("ed-active-2017"), visibleEditions.map { it.editionId })

        // 2. Saving preference for inactive edition or mismatched family MUST be rejected without mutating DB.
        assertFalse(repo.setUserPreferredEdition("user-a", familyId, "ed-deprecated-2014"))
        assertNull(catalogDao.getUserEditionPreference("user-a", familyId))
        assertFalse(repo.setUserPreferredEdition("user-a", familyId, "ed-other-2017"))
        assertNull(catalogDao.getUserEditionPreference("user-a", familyId))

        // 3. Valid active edition/family pair succeeds.
        assertTrue(repo.setUserPreferredEdition("user-a", familyId, "ed-active-2017"))
        assertEquals("ed-active-2017", catalogDao.getUserEditionPreference("user-a", familyId)?.selectedEditionId)

        // 4. When BOTH 2014 and 2017 exist in the ACTIVE snapshot, BOTH appear together and can be selected.
        val bothSnap = newSnap.copy(
            snapshotId = "snap-both",
            generatedAt = "2026-12-29T00:00:00Z",
            contentHash = "hash-both",
            totalFamilies = 1,
            totalEditions = 2
        )
        val edBoth2014 = edOld2014.copy(editionId = "ed-both-2014", isDefault = false, snapshotId = "snap-both")
        val edBoth2017 = edNew2017.copy(editionId = "ed-both-2017", isDefault = true, snapshotId = "snap-both")
        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = bothSnap,
            families = listOf(famOld.copy(snapshotId = "snap-both")),
            editions = listOf(edBoth2014, edBoth2017),
            legacyMappings = emptyList(),
            projectedLegacyBooks = emptyList()
        )
        val bothVisible = repo.observeEditionsForFamily(familyId).first()
        assertEquals(listOf("ed-both-2017", "ed-both-2014"), bothVisible.map { it.editionId })
        assertTrue(repo.setUserPreferredEdition("user-a", familyId, "ed-both-2014"))
        assertEquals("ed-both-2014", catalogDao.getUserEditionPreference("user-a", familyId)?.selectedEditionId)
    }

    @Test
    fun `composite primary keys isolate reused IDs across snapshots and rollback restores compatibility tables atomically`() = runBlocking {
        val catalogDao = db.libraryCatalogDao()
        val bookDao = db.bookDao()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        val sharedFamilyId = "fam-shared"
        val sharedEditionId = "ed-shared"
        val famRenamedId = "fam-renamed-in-b"

        val snapA = com.magd.tanweer.data.local.BookCatalogSnapshotEntity(
            snapshotId = "snap-a",
            schemaVersion = 2,
            catalogVersion = "2.0-a",
            generatedAt = "2026-01-01T00:00:00Z",
            contentHash = "hash-a",
            totalFamilies = 1,
            totalEditions = 1
        )
        val famA = com.magd.tanweer.data.local.BookFamilyEntity(
            bookFamilyId = sharedFamilyId,
            gradeId = 5,
            subjectId = "math",
            subjectNameAr = "الرياضيات",
            titleAr = "الرياضيات A",
            snapshotId = "snap-a"
        )
        val edA = com.magd.tanweer.data.local.BookEditionEntity(
            editionId = sharedEditionId,
            bookFamilyId = sharedFamilyId,
            editionLabel = "طبعة A 2014",
            gradeId = 5,
            subjectId = "math",
            subjectName = "الرياضيات",
            title = "الرياضيات نسخة A",
            downloadUrl = "https://github.com/example/a.pdf",
            sha256 = "a".repeat(64),
            sizeBytes = 1000L,
            publicationYear = 2014,
            isDefault = true,
            snapshotId = "snap-a"
        )
        val mappingA = com.magd.tanweer.data.local.LegacyBookMappingEntity(
            legacyBookId = "legacy_only_a",
            confirmedEditionId = sharedEditionId,
            mappingStatus = "CONFIRMED",
            reason = "snap-a-mapping"
        )
        val famMovedA = famA.copy(
            bookFamilyId = "fam-moved-a",
            subjectId = "history",
            subjectNameAr = "التاريخ",
            titleAr = "التاريخ A",
            snapshotId = "snap-a"
        )
        val edMovedA = edA.copy(
            editionId = "ed-moved",
            bookFamilyId = "fam-moved-a",
            subjectId = "history",
            subjectName = "التاريخ",
            title = "التاريخ نسخة A",
            sha256 = "f".repeat(64),
            snapshotId = "snap-a"
        )
        val projectedA = listOf(
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(edA),
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(edMovedA)
        )

        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = snapA,
            families = listOf(famA, famMovedA),
            editions = listOf(edA, edMovedA),
            legacyMappings = listOf(mappingA),
            projectedLegacyBooks = projectedA
        )

        // Save user preferences under Snapshot A's families.
        assertTrue(repo.setUserPreferredEdition("user-1", sharedFamilyId, sharedEditionId))
        assertEquals(sharedEditionId, catalogDao.getUserEditionPreference("user-1", sharedFamilyId)?.selectedEditionId)
        assertTrue(repo.setUserPreferredEdition("user-3", "fam-moved-a", "ed-moved"))

        // Snapshot B reuses BOTH sharedFamilyId and sharedEditionId with updated metadata,
        // renames fam-moved-a -> fam-moved-b for ed-moved, AND adds a B-only family/edition.
        val snapB = snapA.copy(
            snapshotId = "snap-b",
            catalogVersion = "2.0-b",
            generatedAt = "2026-06-01T00:00:00Z",
            contentHash = "hash-b",
            totalFamilies = 3,
            totalEditions = 3
        )
        val famBShared = famA.copy(titleAr = "الرياضيات B", snapshotId = "snap-b")
        val edBShared = edA.copy(
            editionLabel = "طبعة B 2017",
            title = "الرياضيات نسخة B",
            publicationYear = 2017,
            sha256 = "b".repeat(64),
            snapshotId = "snap-b"
        )
        val famMovedB = famMovedA.copy(
            bookFamilyId = "fam-moved-b",
            titleAr = "التاريخ B",
            snapshotId = "snap-b"
        )
        val edMovedB = edMovedA.copy(
            bookFamilyId = "fam-moved-b",
            title = "التاريخ نسخة B",
            snapshotId = "snap-b"
        )
        val famBExtra = famA.copy(
            bookFamilyId = famRenamedId,
            subjectId = "physics",
            subjectNameAr = "الفيزياء",
            titleAr = "الفيزياء B",
            snapshotId = "snap-b"
        )
        val edBExtra = edBShared.copy(
            editionId = "ed-only-b",
            bookFamilyId = famRenamedId,
            subjectId = "physics",
            subjectName = "الفيزياء",
            title = "الفيزياء نسخة B",
            sha256 = "c".repeat(64),
            snapshotId = "snap-b"
        )
        val mappingB = com.magd.tanweer.data.local.LegacyBookMappingEntity(
            legacyBookId = "legacy_only_b",
            confirmedEditionId = "ed-only-b",
            mappingStatus = "CONFIRMED",
            reason = "snap-b-mapping"
        )
        val projectedB = listOf(
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(edBShared),
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(edMovedB),
            com.magd.tanweer.util.BookCatalogResolver.projectEditionToBookEntity(edBExtra)
        )

        catalogDao.swapCatalogSnapshotAtomically(
            snapshot = snapB,
            families = listOf(famBShared, famMovedB, famBExtra),
            editions = listOf(edBShared, edMovedB, edBExtra),
            legacyMappings = listOf(mappingB),
            projectedLegacyBooks = projectedB
        )

        // 1. Both snapshots MUST coexist independently even with identical familyId and editionId.
        val snapAFam = catalogDao.getFamiliesForSnapshot("snap-a")
        val snapBFam = catalogDao.getFamiliesForSnapshot("snap-b")
        assertEquals(setOf("الرياضيات A", "التاريخ A"), snapAFam.map { it.titleAr }.toSet())
        assertEquals(setOf("الرياضيات B", "التاريخ B", "الفيزياء B"), snapBFam.map { it.titleAr }.toSet())

        assertEquals("الرياضيات نسخة A", catalogDao.getEditionInSnapshot(sharedEditionId, "snap-a")?.title)
        assertEquals("الرياضيات نسخة B", catalogDao.getEditionInSnapshot(sharedEditionId, "snap-b")?.title)
        assertEquals("الرياضيات نسخة B", catalogDao.getEditionById(sharedEditionId)?.title)
        assertEquals(
            listOf("الرياضيات نسخة B"),
            repo.observeEditionsForFamily(sharedFamilyId).first().map { it.title }
        )

        // user-3 migrated forward from fam-moved-a -> fam-moved-b on swap.
        assertEquals("ed-moved", catalogDao.getUserEditionPreference("user-3", "fam-moved-b")?.selectedEditionId)
        assertNull(catalogDao.getUserEditionPreference("user-3", "fam-moved-a"))

        // Also confirm Snapshot B compatibility tables reflect B.
        assertEquals(listOf("legacy_only_b"), catalogDao.getAllLegacyMappings().map { it.legacyBookId })
        assertEquals(setOf("ed-shared", "ed-moved", "ed-only-b"), bookDao.getAllBooks().first().map { it.id }.toSet())
        assertEquals("الرياضيات نسخة B", bookDao.getBookById(sharedEditionId)?.title)

        // Save user-2 preference on B-only family/edition (does not exist in Snapshot A).
        assertTrue(repo.setUserPreferredEdition("user-2", famRenamedId, "ed-only-b"))
        assertTrue(repo.setUserPreferredEdition("user-1", sharedFamilyId, sharedEditionId))

        // 2. Rollback from B -> A MUST atomically restore snapshot flags AND all compatibility tables.
        assertTrue(catalogDao.rollbackToPreviousSnapshot())
        assertEquals("snap-a", catalogDao.getActiveSnapshot()?.snapshotId)
        assertNull(catalogDao.getPreviousValidSnapshot())

        assertEquals(listOf("الرياضيات نسخة A"), repo.observeEditionsForFamily(sharedFamilyId).first().map { it.title })
        assertEquals("الرياضيات نسخة A", catalogDao.getEditionById(sharedEditionId)?.title)

        // cached_books rebuilt strictly from Snapshot A's default editions.
        val booksAfterRollback = bookDao.getAllBooks().first()
        assertEquals(setOf(sharedEditionId, "ed-moved"), booksAfterRollback.map { it.id }.toSet())
        assertEquals("الرياضيات نسخة A", booksAfterRollback.first { it.id == sharedEditionId }.title)

        // legacy_book_id_mappings restored strictly to Snapshot A's mappings.
        assertEquals(listOf("legacy_only_a"), catalogDao.getAllLegacyMappings().map { it.legacyBookId })

        // user-1 stays mapped to sharedFamilyId, user-3 migrates BACK to fam-moved-a (stale fam-moved-b removed),
        // and unmapped user-2 preference is preserved safely (never silently deleted).
        assertEquals(sharedEditionId, catalogDao.getUserEditionPreference("user-1", sharedFamilyId)?.selectedEditionId)
        assertEquals("ed-moved", catalogDao.getUserEditionPreference("user-3", "fam-moved-a")?.selectedEditionId)
        assertNull(catalogDao.getUserEditionPreference("user-3", "fam-moved-b"))
        assertEquals("ed-only-b", catalogDao.getUserEditionPreference("user-2", famRenamedId)?.selectedEditionId)
    }

    @Test
    fun `rollback refuses empty previous snapshot and setUserPreferredEdition rejects orphaned active edition`() = runBlocking {
        val catalogDao = db.libraryCatalogDao()
        val repo = TanweerRepository(db, dummyApi, fakeGitHubApi { _, _ -> throw IOException("offline") })

        val activeSnap = com.magd.tanweer.data.local.BookCatalogSnapshotEntity(
            snapshotId = "snap-active",
            schemaVersion = 2,
            catalogVersion = "2.1",
            generatedAt = "2026-07-01T00:00:00Z",
            contentHash = "hash-active",
            totalFamilies = 1,
            totalEditions = 1,
            isActive = true
        )
        val validFam = com.magd.tanweer.data.local.BookFamilyEntity(
            bookFamilyId = "fam-valid",
            gradeId = 6,
            subjectId = "arabic",
            subjectNameAr = "العربية",
            titleAr = "العربية",
            snapshotId = "snap-active"
        )
        val validEd = com.magd.tanweer.data.local.BookEditionEntity(
            editionId = "ed-valid",
            bookFamilyId = "fam-valid",
            editionLabel = "2017",
            gradeId = 6,
            subjectId = "arabic",
            subjectName = "العربية",
            title = "العربية 2017",
            downloadUrl = "https://github.com/example/ar.pdf",
            sha256 = "d".repeat(64),
            sizeBytes = 500L,
            publicationYear = 2017,
            isDefault = true,
            snapshotId = "snap-active"
        )
        // Orphaned edition inside active snapshot whose parent bookFamilyId does NOT exist in book_families.
        val orphanEd = validEd.copy(
            editionId = "ed-orphan",
            bookFamilyId = "fam-missing-parent",
            title = "كتاب بلا عائلة",
            isDefault = false,
            sha256 = "e".repeat(64)
        )
        // Insert an empty previous snapshot record (no families, no editions).
        val emptyPrevSnap = activeSnap.copy(
            snapshotId = "snap-prev-empty",
            contentHash = "hash-empty",
            totalFamilies = 0,
            totalEditions = 0,
            isActive = false,
            isPreviousValid = true
        )

        catalogDao.insertSnapshot(emptyPrevSnap)
        catalogDao.insertSnapshot(activeSnap)
        catalogDao.insertFamilies(listOf(validFam))
        catalogDao.insertEditions(listOf(validEd, orphanEd))

        // 1. Orphaned active edition MUST be rejected because parent family is missing from active snapshot.
        assertNull(catalogDao.getActiveEditionForFamily("fam-missing-parent", "ed-orphan"))
        assertFalse(repo.setUserPreferredEdition("user-orphan", "fam-missing-parent", "ed-orphan"))
        assertNull(catalogDao.getUserEditionPreference("user-orphan", "fam-missing-parent"))

        // Valid edition with present parent family succeeds.
        assertTrue(repo.setUserPreferredEdition("user-valid", "fam-valid", "ed-valid"))

        // 2. Rollback to empty/incomplete previous snapshot MUST return false and keep active snapshot untouched.
        assertFalse(catalogDao.rollbackToPreviousSnapshot())
        assertEquals("snap-active", catalogDao.getActiveSnapshot()?.snapshotId)
        assertEquals("ed-valid", catalogDao.getUserEditionPreference("user-valid", "fam-valid")?.selectedEditionId)
    }
}


