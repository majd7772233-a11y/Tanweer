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
            assertTrue(repo.getStorageManagerItems("user-b").isEmpty())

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
}
