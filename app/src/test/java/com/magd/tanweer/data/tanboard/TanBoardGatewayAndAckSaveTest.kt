package com.magd.tanweer.data.tanboard

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.remote.TanweerApiService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TanBoardGatewayAndAckSaveTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase
    private lateinit var resourceManager: TanBoardResourceManager
    private lateinit var dummyApi: TanweerApiService

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        resourceManager = TanBoardResourceManager(
            context = context,
            isNetworkAvailableProvider = { false },
            isUnmeteredWifiProvider = { false }
        )
        dummyApi = Proxy.newProxyInstance(
            TanweerApiService::class.java.classLoader,
            arrayOf(TanweerApiService::class.java)
        ) { _, _, _ -> throw UnsupportedOperationException("Offline test") } as TanweerApiService
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun pathPolicy_allowsOnlyOfficialHttpsSharePaths_andBlocksLegacyHosts() {
        assertTrue(
            TanBoardPathPolicy.isAllowedExternalShareNavigation(
                "https",
                "spahboard-meeting.ninjascribe.workers.dev",
                "/share"
            )
        )
        assertTrue(
            TanBoardPathPolicy.isAllowedExternalShareNavigation(
                "https",
                "spahboard-meeting.ninjascribe.workers.dev",
                "/share.html"
            )
        )
        // Reject HTTP downgrade, wrong path, or spoofed host
        assertFalse(
            TanBoardPathPolicy.isAllowedExternalShareNavigation(
                "http",
                "spahboard-meeting.ninjascribe.workers.dev",
                "/share"
            )
        )
        assertFalse(
            TanBoardPathPolicy.isAllowedExternalShareNavigation(
                "https",
                "spahboard-meeting.ninjascribe.workers.dev",
                "/admin"
            )
        )
        assertFalse(
            TanBoardPathPolicy.isAllowedExternalShareNavigation(
                "https",
                "evil.example.com",
                "/share.html"
            )
        )
        // Official share host must NOT be blocked by isBlockedHost
        assertFalse(TanBoardPathPolicy.isBlockedHost("spahboard-meeting.ninjascribe.workers.dev"))
        // Removed AI/Pixabay/legacy hosts MUST remain blocked
        assertTrue(TanBoardPathPolicy.isBlockedHost("generativelanguage.googleapis.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("pixabay.com"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("morningboard-api.magd.workers.dev"))
        assertTrue(TanBoardPathPolicy.isBlockedHost("sapah-board-95e6d-default-rtdb.firebaseio.com"))
    }

    @Test
    fun pathPolicy_extractsRoomCode_andBuildsCanonicalUrl() {
        assertEquals(
            "ABC123",
            TanBoardPathPolicy.extractExternalRoomCode(
                null,
                "https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=room_abc123"
            )
        )
        assertEquals(
            "ROOM-99",
            TanBoardPathPolicy.extractExternalRoomCode("room-99")
        )
        assertNull(TanBoardPathPolicy.extractExternalRoomCode("bad code!"))
        assertEquals(
            "https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=XYZ789",
            TanBoardPathPolicy.buildCanonicalShareUrl("xyz789")
        )
    }

    @Test
    fun jsBridge_enforcesUnified512KiBSnapshotLimit_andAutoCapturesRoomCode() {
        var skippedReason: String? = null
        var capturedCode: String? = null
        var capturedUrl: String? = null

        val bridge = TanBoardJsBridge(
            resourceManager = resourceManager,
            sessionContextProvider = {
                TanBoardJsBridge.TanBoardHostContext(
                    boardId = "b1",
                    role = "TEACHER",
                    language = "ar",
                    theme = "DARK",
                    fontScale = 1.0f,
                    readOnly = false,
                    online = true
                )
            },
            onSaveBoardStateAsync = { _, _, _ -> true },
            onSaveSkipped = { _, reason -> skippedReason = reason },
            onLoadBoardState = { "" },
            onOpenResourceSettings = {},
            onRequestShareBoard = {},
            onShareRoomCreatedCallback = { code, url ->
                capturedCode = code
                capturedUrl = url
            }
        )

        val oversized = "{\"data\":\"" + "a".repeat(TanBoardPathPolicy.MAX_SNAPSHOT_BYTES + 10) + "\"}"
        assertFalse(bridge.saveBoardStateAsync("req-big", "b1", oversized))
        assertEquals("PAYLOAD_TOO_LARGE", skippedReason)

        assertTrue(bridge.saveBoardStateAsync("req-ok", "b1", "{\"pages\":[{}]}"))
        assertTrue(
            bridge.onShareRoomCreated(
                "rm_42",
                "https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=rm_42"
            )
        )
        assertEquals("RM_42", capturedCode)
        assertEquals("https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=RM_42", capturedUrl)
        assertFalse(bridge.onShareRoomCreated("x", "https://evil.example.com/share"))
    }

    @Test
    fun saveCoordinator_commitsAckOnlyAfterRoomWrite_andRejectsOversized() = runBlocking {
        val repo = TanBoardRepository(db.tanBoardDao(), dummyApi)
        val coordinator = TanBoardSaveCoordinator(
            repository = repo,
            isOnlineProvider = { false }
        )

        var ackResult: TanBoardSaveCoordinator.SaveAck? = null
        val accepted = coordinator.enqueueSave(
            requestId = "req-1",
            boardId = "board-ack-1",
            snapshotJson = "{\"pages\":[{\"id\":\"p1\"}]}",
            ownerId = "teacher-1",
            defaultTitle = "Lesson Board",
            allowCloudSync = false,
            onComplete = { ackResult = it }
        )
        assertTrue(accepted)
        assertTrue(coordinator.awaitPendingSaves(timeoutMs = 5_000L))
        assertTrue(ackResult is TanBoardSaveCoordinator.SaveAck.Committed)
        assertNotNull(db.tanBoardDao().getBoardById("board-ack-1"))

        var failAck: TanBoardSaveCoordinator.SaveAck? = null
        val oversized = "{\"x\":\"" + "z".repeat(TanBoardPathPolicy.MAX_SNAPSHOT_BYTES + 64) + "\"}"
        assertFalse(
            coordinator.enqueueSave(
                requestId = "req-2",
                boardId = "board-ack-2",
                snapshotJson = oversized,
                ownerId = "teacher-1",
                defaultTitle = "Oversized",
                allowCloudSync = false,
                onComplete = { failAck = it }
            )
        )
        assertTrue(failAck is TanBoardSaveCoordinator.SaveAck.Failed)
        assertEquals("PAYLOAD_TOO_LARGE", (failAck as TanBoardSaveCoordinator.SaveAck.Failed).errorCode)
        assertNull(db.tanBoardDao().getBoardById("board-ack-2"))
    }

    @Test
    fun resourceManager_detectsMissingRequiredFiles_andWorkManagerNameIsDeterministic() {
        val content = "{\"surahs\":[]}".toByteArray(Charsets.UTF_8)
        val sha = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val manifestJson = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.0.0",
              "minCoreVersion": "1.0.0",
              "integrityAlgorithm": "SHA-256",
              "totalSize": ${content.size},
              "files": [
                {
                  "path": "assets/quran.json",
                  "size": ${content.size},
                  "sha256": "$sha",
                  "contentType": "application/json",
                  "required": true
                }
              ]
            }
        """.trimIndent()
        assertTrue(resourceManager.acceptManifest(manifestJson).isSuccess)
        assertEquals(1, resourceManager.getMissingRequiredFiles().size)

        val stageDir = File(resourceManager.tempDir, "stage-1.0.0").apply { mkdirs() }
        val quranFile = File(stageDir, "assets/quran.json")
        quranFile.parentFile?.mkdirs()
        quranFile.writeBytes(content)
        resourceManager.activateStagingVersion("1.0.0", stageDir, isPartialPack = false)

        assertEquals(0, resourceManager.getMissingRequiredFiles().size)
        assertEquals("tanboard_resource_sync_core", TanBoardResourceWorker.buildUniqueWorkName("CORE"))
        assertEquals("tanboard_resource_sync_all", TanBoardResourceWorker.buildUniqueWorkName(null))
    }

    @Test
    fun saveCoordinator_preRegistersRequestId_guardsDuplicates_andSeparatesCloudSyncError() = runBlocking {
        val repo = TanBoardRepository(db.tanBoardDao(), dummyApi)
        // Simulate online device with failing cloud API so local Room commit succeeds while cloudSyncError is recorded
        val coordinator = TanBoardSaveCoordinator(
            repository = repo,
            isOnlineProvider = { true }
        )

        assertTrue(coordinator.registerPendingRequest("req-pre"))
        assertFalse(coordinator.registerPendingRequest("req-pre"))

        val timeoutAck = coordinator.awaitSaveRequest("req-pre", timeoutMs = 150L)
        assertTrue(timeoutAck is TanBoardSaveCoordinator.SaveAck.Failed)
        assertEquals("SAVE_TIMEOUT", (timeoutAck as TanBoardSaveCoordinator.SaveAck.Failed).errorCode)
        assertFalse(coordinator.hasPendingSaves())

        assertTrue(coordinator.registerPendingRequest("req-skip"))
        coordinator.failRequest("req-skip", "EMPTY_SNAPSHOT")
        assertFalse(coordinator.hasPendingSaves())

        assertTrue(coordinator.registerPendingRequest("req-local-ok"))
        val accepted = coordinator.enqueueSave(
            requestId = "req-local-ok",
            boardId = "board-cloud-fail",
            snapshotJson = "{\"pages\":[{\"id\":\"p1\"}]}",
            ownerId = "teacher-1",
            defaultTitle = "Offline Fallback",
            allowCloudSync = true
        )
        assertTrue(accepted)
        // Duplicate requestId must be rejected cleanly without corrupting activeCount
        assertFalse(
            coordinator.enqueueSave(
                requestId = "req-local-ok",
                boardId = "board-cloud-fail",
                snapshotJson = "{\"pages\":[{\"id\":\"p2\"}]}",
                ownerId = "teacher-1",
                defaultTitle = "Duplicate",
                allowCloudSync = false
            )
        )
        val commitAck = coordinator.awaitSaveRequest("req-local-ok", timeoutMs = 5_000L)
        assertTrue(commitAck is TanBoardSaveCoordinator.SaveAck.Committed)
        val committed = commitAck as TanBoardSaveCoordinator.SaveAck.Committed
        assertEquals("board-cloud-fail", committed.boardId)
        assertFalse(committed.cloudSynced)
        assertEquals(0, coordinator.getActiveCount())
        assertNotNull(db.tanBoardDao().getBoardById("board-cloud-fail"))

        // Cloud sync runs independently in background; wait briefly for dummyApi failure to update cloudSyncError.
        var attempts = 0
        while (coordinator.cloudSyncError.value == null && attempts < 20) {
            kotlinx.coroutines.delay(50L)
            attempts++
        }
        assertNotNull(coordinator.cloudSyncError.value)
        assertEquals(TanBoardSyncStatus.CLOUD_PENDING, coordinator.syncStatus.value)
    }

    @Test
    fun saveCoordinator_fastFinishBeforeAwait_returnsAckFromRecentCache_andBoardIdScoped() = runBlocking {
        val repo = TanBoardRepository(db.tanBoardDao(), dummyApi)
        val coordinator = TanBoardSaveCoordinator(
            repository = repo,
            isOnlineProvider = { false }
        )

        assertTrue(coordinator.registerPendingRequest("req-fast", "board-fast-1"))
        assertTrue(
            coordinator.enqueueSave(
                requestId = "req-fast",
                boardId = "board-fast-1",
                snapshotJson = "{\"pages\":[{\"id\":\"p1\"}]}",
                ownerId = "teacher-1",
                defaultTitle = "Fast Board",
                allowCloudSync = false
            )
        )
        // Wait until inFlight drains BEFORE calling awaitSaveRequest to simulate fast save race
        assertTrue(coordinator.awaitPendingSaves(timeoutMs = 5_000L))
        assertFalse(coordinator.hasPendingSaves())

        val lateAck = coordinator.awaitSaveRequest("req-fast", timeoutMs = 200L)
        assertTrue("Fast-finished request must still resolve via recentAcks", lateAck is TanBoardSaveCoordinator.SaveAck.Committed)
        assertEquals("board-fast-1", lateAck.boardId)
        assertEquals(TanBoardSyncStatus.LOCAL_SAVED, coordinator.syncStatus.value)
    }

    @Test
    fun shareMode_fromApi_returnsNullForMissingOrUnknown_andPendingStorePersistsPerOwnerAndBoard() {
        assertNull(TanBoardShareMode.fromApi(null))
        assertNull(TanBoardShareMode.fromApi(""))
        assertNull(TanBoardShareMode.fromApi("UNKNOWN_MODE"))
        assertEquals(TanBoardShareMode.INTERACTIVE, TanBoardShareMode.fromApi("interactive"))

        val store1 = TanBoardPendingRegistrationStore(context)
        val entry = TanBoardPendingRegistration(
            ownerId = "teacher-A",
            boardId = "board-1",
            roomCode = "ROOM123",
            shareUrl = "https://spahboard-meeting.ninjascribe.workers.dev/share.html?room=ROOM123",
            createdAt = 1000L,
            lastError = "HTTP 503"
        )
        store1.save(entry)

        // Fresh instance simulates screen recreation / process restart
        val store2 = TanBoardPendingRegistrationStore(context)
        val recovered = store2.get("teacher-A", "board-1")
        assertNotNull(recovered)
        assertEquals("ROOM123", recovered!!.roomCode)
        assertEquals("HTTP 503", recovered.lastError)
        // Isolated across owners
        assertNull(store2.get("teacher-B", "board-1"))
        assertEquals("ROOM123", store2.findLatestForOwner("teacher-A")?.roomCode)

        store2.clear("teacher-A", "board-1")
        assertNull(store2.get("teacher-A", "board-1"))
    }

    @Test
    fun resourceManager_resolveVerifiedInstalledFile_rejectsUnlistedAndCorruptedAndPartFiles() {
        val validContent = "{\"surahs\":[1]}".toByteArray(Charsets.UTF_8)
        val corruptedSameSize = "{\"surahs\":[9]}".toByteArray(Charsets.UTF_8)
        val sha = MessageDigest.getInstance("SHA-256").digest(validContent).joinToString("") { "%02x".format(it) }
        val manifestJson = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "2.0.0",
              "minCoreVersion": "1.0.0",
              "integrityAlgorithm": "SHA-256",
              "totalSize": ${validContent.size},
              "files": [
                {
                  "path": "assets/quran.json",
                  "size": ${validContent.size},
                  "sha256": "$sha",
                  "contentType": "application/json",
                  "required": true
                }
              ]
            }
        """.trimIndent()
        assertTrue(resourceManager.acceptManifest(manifestJson).isSuccess)

        val stageDir = File(resourceManager.tempDir, "stage-2.0.0-core").apply { mkdirs() }
        File(stageDir, "assets").mkdirs()
        File(stageDir, "assets/quran.json").writeBytes(corruptedSameSize)
        File(stageDir, "assets/unlisted.txt").writeText("evil")
        File(stageDir, "assets/quran.json.part").writeBytes(validContent)
        resourceManager.activateStagingVersion("2.0.0", stageDir, isPartialPack = false)

        assertNull("Corrupted same-size file must NOT be served", resourceManager.resolveVerifiedInstalledFile("assets/quran.json"))
        assertNull("Unlisted file must NOT be served", resourceManager.resolveVerifiedInstalledFile("assets/unlisted.txt"))
        assertNull(".part file must NOT be served", resourceManager.resolveVerifiedInstalledFile("assets/quran.json.part"))

        // Replace with valid content -> now strictly accepted
        File(resourceManager.versionsDir, "2.0.0/assets/quran.json").writeBytes(validContent)
        assertNotNull(resourceManager.resolveVerifiedInstalledFile("assets/quran.json"))

        // Verify persisted pausedPackId across instances
        resourceManager.setPausedPackId("backgrounds")
        val freshManager = TanBoardResourceManager(context, isNetworkAvailableProvider = { false }, isUnmeteredWifiProvider = { false })
        assertEquals("backgrounds", freshManager.getPausedPackId())
        freshManager.setPausedPackId(null)
        assertNull(resourceManager.getPausedPackId())
    }

    @Test
    fun resourceWorker_workInfoToProgress_distinguishesQueuedWifiRetryingPausedCancelled() {
        val baseId = java.util.UUID.randomUUID()
        val packTag = TanBoardResourceWorker.buildPackTag("backgrounds")
        val queuedInfo = androidx.work.WorkInfo(
            id = baseId,
            state = androidx.work.WorkInfo.State.ENQUEUED,
            tags = setOf(TanBoardResourceWorker.TAG_TANBOARD_RESOURCE, packTag),
            outputData = androidx.work.Data.EMPTY,
            progress = androidx.work.Data.EMPTY,
            runAttemptCount = 0,
            generation = 0
        )
        assertEquals(TanBoardDownloadStatus.QUEUED, TanBoardResourceWorker.workInfoToProgress(queuedInfo).status)

        val wifiInfo = androidx.work.WorkInfo(
            id = baseId,
            state = androidx.work.WorkInfo.State.ENQUEUED,
            tags = setOf(TanBoardResourceWorker.TAG_TANBOARD_RESOURCE, packTag),
            outputData = androidx.work.Data.EMPTY,
            progress = TanBoardResourceWorker.progressToData(
                TanBoardDownloadProgress(status = TanBoardDownloadStatus.WAITING_FOR_WIFI, activePackId = "backgrounds")
            ),
            runAttemptCount = 0,
            generation = 0
        )
        assertEquals(TanBoardDownloadStatus.WAITING_FOR_WIFI, TanBoardResourceWorker.workInfoToProgress(wifiInfo).status)

        val retryInfo = androidx.work.WorkInfo(
            id = baseId,
            state = androidx.work.WorkInfo.State.ENQUEUED,
            tags = setOf(TanBoardResourceWorker.TAG_TANBOARD_RESOURCE, packTag),
            outputData = androidx.work.Data.EMPTY,
            progress = androidx.work.Data.EMPTY,
            runAttemptCount = 2,
            generation = 0
        )
        assertEquals(TanBoardDownloadStatus.RETRYING, TanBoardResourceWorker.workInfoToProgress(retryInfo).status)

        val cancelledInfo = androidx.work.WorkInfo(
            id = baseId,
            state = androidx.work.WorkInfo.State.CANCELLED,
            tags = setOf(TanBoardResourceWorker.TAG_TANBOARD_RESOURCE, packTag),
            outputData = androidx.work.Data.EMPTY,
            progress = androidx.work.Data.EMPTY,
            runAttemptCount = 0,
            generation = 0
        )
        assertEquals(TanBoardDownloadStatus.CANCELLED, TanBoardResourceWorker.workInfoToProgress(cancelledInfo, null).status)
        assertEquals(TanBoardDownloadStatus.PAUSED, TanBoardResourceWorker.workInfoToProgress(cancelledInfo, "backgrounds").status)
    }

    @Test
    fun resourceManager_sha256RejectsSameSizeCorruptedFile_inMissingAndPackSummaries() {
        val validContent = "{\"surahs\":[1]}".toByteArray(Charsets.UTF_8)
        val corruptedSameSize = "{\"surahs\":[9]}".toByteArray(Charsets.UTF_8)
        assertEquals(validContent.size, corruptedSameSize.size)
        val sha = MessageDigest.getInstance("SHA-256").digest(validContent).joinToString("") { "%02x".format(it) }
        val manifestJson = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.0.1",
              "minCoreVersion": "1.0.0",
              "integrityAlgorithm": "SHA-256",
              "totalSize": ${validContent.size},
              "files": [
                {
                  "path": "assets/quran.json",
                  "size": ${validContent.size},
                  "sha256": "$sha",
                  "contentType": "application/json",
                  "required": true
                }
              ]
            }
        """.trimIndent()
        assertTrue(resourceManager.acceptManifest(manifestJson).isSuccess)

        val stageDir = File(resourceManager.tempDir, "stage-1.0.1").apply { mkdirs() }
        val quranFile = File(stageDir, "assets/quran.json")
        quranFile.parentFile?.mkdirs()
        quranFile.writeBytes(corruptedSameSize)
        resourceManager.activateStagingVersion("1.0.1", stageDir, isPartialPack = false)

        // Same-size corrupted file MUST fail SHA-256 check in both getMissingRequiredFiles and getPackSummaries
        assertEquals(1, resourceManager.getMissingRequiredFiles().size)
        val coreSummary = resourceManager.getPackSummaries().firstOrNull { it.packId == TanBoardPackId.CORE }
        assertNotNull(coreSummary)
        assertEquals(0, coreSummary!!.installedFileCount)
        assertFalse(coreSummary.isInstalled)
    }

    @Test
    fun resourceWorker_progressDataContract_andTagAreDefined() {
        assertEquals("tanboard_resource_download", TanBoardResourceWorker.TAG_TANBOARD_RESOURCE)
        val data = TanBoardResourceWorker.progressToData(
            TanBoardDownloadProgress(
                status = TanBoardDownloadStatus.DOWNLOADING,
                activePackId = "core",
                targetVersion = "1.2.0",
                downloadedBytes = 1024L,
                totalBytes = 2048L,
                completedFiles = 1,
                totalFiles = 2,
                currentFile = "assets/quran.json"
            )
        )
        assertEquals("DOWNLOADING", data.getString(TanBoardResourceWorker.KEY_PROGRESS_STATUS))
        assertEquals("core", data.getString(TanBoardResourceWorker.KEY_PROGRESS_PACK_ID))
        assertEquals("1.2.0", data.getString(TanBoardResourceWorker.KEY_PROGRESS_VERSION))
        assertEquals(1024L, data.getLong(TanBoardResourceWorker.KEY_PROGRESS_DOWNLOADED_BYTES, -1L))
        assertEquals(2048L, data.getLong(TanBoardResourceWorker.KEY_PROGRESS_TOTAL_BYTES, -1L))
        assertEquals(1, data.getInt(TanBoardResourceWorker.KEY_PROGRESS_COMPLETED_FILES, -1))
        assertEquals(2, data.getInt(TanBoardResourceWorker.KEY_PROGRESS_TOTAL_FILES, -1))
        assertEquals("assets/quran.json", data.getString(TanBoardResourceWorker.KEY_PROGRESS_CURRENT_FILE))
    }

    @Test
    fun hardeningInvariants_webviewIsolation_workManagerOnly_noFakeSession_andCleanJs() {
        fun stripComments(src: String): String =
            src.replace(Regex("""/\*[\s\S]*?\*/"""), "")
                .lineSequence()
                .filterNot { it.trimStart().startsWith("//") }
                .joinToString("\n")

        val extWebViewSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardExternalRoomWebView.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse(
            "External WebView must never call addJavascriptInterface",
            extWebViewSrc.contains("addJavascriptInterface(")
        )
        assertTrue(
            "External WebView must enforce strict default-deny HTTPS allowlist",
            extWebViewSrc.contains("isAllowedExternalRoomResource(")
        )

        val interceptorSrc = stripComments(
            File("src/main/java/com/magd/tanweer/data/tanboard/TanBoardAssetInterceptor.kt")
                .readText(Charsets.UTF_8)
        )
        assertTrue(
            "Asset interceptor must call resolveVerifiedInstalledFile",
            interceptorSrc.contains("resolveVerifiedInstalledFile(")
        )

        val boardsSheetSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardBoardsSheet.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Boards sheet must not fall back to legacy sharedSessions", boardsSheetSrc.contains("sharedSessions"))
        assertFalse("Boards sheet must not display room.mode", boardsSheetSrc.contains("room.mode"))
        assertTrue("Boards sheet must filter hasExternalRoom", boardsSheetSrc.contains("hasExternalRoom"))

        val screenSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardScreen.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Local WebView must not load external share URLs directly", screenSrc.contains("webViewRef?.loadUrl(extUrl)"))
        assertFalse("Local WebView must not load shareUrl directly", screenSrc.contains("webViewRef?.loadUrl(shareUrl)"))
        assertFalse("Screen must not match arbitrary local-* boards on save commit", screenSrc.contains("activeBoard?.id?.startsWith(\"local-\") == true"))
        assertTrue(screenSrc.contains("TanBoardExternalRoomWebView("))
        assertTrue(screenSrc.contains("rememberUpdatedState"))
        assertTrue(screenSrc.contains("TanBoardPendingRegistrationStore"))
        assertTrue(screenSrc.contains("UUID.randomUUID()"))

        val resourceSheetSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardResourceSheet.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Resource sheet must use WorkManager only", resourceSheetSrc.contains("resourceManager.startDownload("))
        assertTrue(resourceSheetSrc.contains("TanBoardResourceWorker.observeAllWorkInfos"))
        assertTrue(resourceSheetSrc.contains("awaitAllStopped("))
        assertTrue(resourceSheetSrc.contains("enqueueDownloadOutcome("))
        assertTrue(resourceSheetSrc.contains("clearResourceCacheSafely("))
        assertTrue(resourceSheetSrc.contains("tanboard_clearing_status"))
        assertTrue(resourceSheetSrc.contains("showClearTempConfirm"))

        val shareSheetSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardShareSheet.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Share sheet must not fall back to fake createShareSession", shareSheetSrc.contains("createShareSession("))
        assertFalse("Share sheet must not expose fake updateShareMode controls", shareSheetSrc.contains("updateShareMode("))
        assertFalse("Share sheet must not display recordedMode", shareSheetSrc.contains("recordedMode"))
        assertFalse("Share sheet must not display tanboard_share_mode_current", shareSheetSrc.contains("tanboard_share_mode_current"))
        assertFalse("Share sheet must not display live participantCount", shareSheetSrc.contains("participantCount"))
        assertFalse("Share sheet must not initialize registrationCount to 1", shareSheetSrc.contains("registrationCount = 1"))
        assertTrue("Share sheet must initialize registrationCount to 0", shareSheetSrc.contains("registrationCount = 0"))
        assertTrue("Share sheet must allow discarding pending room", shareSheetSrc.contains("onDiscardPendingRoom"))

        val workerSrc = File("src/main/java/com/magd/tanweer/data/tanboard/TanBoardResourceWorker.kt")
            .readText(Charsets.UTF_8)
        assertTrue(workerSrc.contains("cancelAllWorkByTag(TAG_TANBOARD_RESOURCE)"))
        assertTrue(workerSrc.contains("sealed class EnqueueResult"))
        assertTrue(workerSrc.contains("wm.enqueueUniqueWork(uniqueName, policy, request)"))
        assertFalse("Worker must not coerce policies onto a shared GLOBAL_WORK_NAME", workerSrc.contains("GLOBAL_WORK_NAME"))

        val adapterJs = stripComments(
            File("src/main/assets/board/src/tanboard-bridge-adapter.js").readText(Charsets.UTF_8)
        )
        assertFalse(adapterJs.contains("window.getFirebaseDb"))
        assertFalse(adapterJs.contains("window.firebaseDb"))
        assertTrue(adapterJs.contains("startOfficialShare"))
        assertTrue("Bridge adapter must scope pendingSaves by boardId", adapterJs.contains("entry.boardId === state.boardId"))

        // Scan the ENTIRE main.js file without skipping long lines.
        val mainJsCode = stripComments(File("src/main/assets/board/src/main.js").readText(Charsets.UTF_8))
        assertFalse("Legacy firebase.initializeApp must be removed", mainJsCode.contains("firebase.initializeApp"))
        assertFalse("Legacy _tbNoopDb must be removed", mainJsCode.contains("_tbNoopDb"))
        assertFalse("Legacy _0xpixabayRequest must be removed", mainJsCode.contains("_0xpixabayRequest"))
        assertFalse("Legacy unsplash fallback must be removed", mainJsCode.contains("unsplash", ignoreCase = true))
        assertTrue("Official room share entry must be present", mainJsCode.contains("TanBoardOfficialCreateRoom"))
    }

    @Test
    fun oversizedSnapshot_compressesLosslesslyLocally_marksLocalOnlyOversized_andPreservesPreviousOnFailure() = runBlocking {
        // Compressible board snapshot > 512 KiB (simulates stamp-heavy lesson board)
        val stampChunk = "{\"type\":\"stamp\",\"label\":\"Bravo!\",\"x\":120,\"y\":240},"
        val largeJson = "{\"pages\":[{\"items\":[" + stampChunk.repeat(12_000) + "{\"type\":\"end\"}]}]}"
        val rawSize = largeJson.toByteArray(Charsets.UTF_8).size
        assertTrue("Snapshot must exceed 512 KiB cloud cap, got $rawSize", rawSize > TanBoardPathPolicy.MAX_SNAPSHOT_BYTES)

        val encoded = TanBoardSnapshotCodec.encodeForLocalStorage(largeJson)
        assertTrue(TanBoardSnapshotCodec.isCompressed(encoded))
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= TanBoardPathPolicy.MAX_LOCAL_STORED_SNAPSHOT_BYTES)
        assertEquals(largeJson, TanBoardSnapshotCodec.decode(encoded))

        val repo = TanBoardRepository(db.tanBoardDao(), dummyApi)
        val coordinator = TanBoardSaveCoordinator(
            repository = repo,
            isOnlineProvider = { true }
        )

        var ack: TanBoardSaveCoordinator.SaveAck? = null
        val accepted = coordinator.enqueueSave(
            requestId = "req-oversized-ok",
            boardId = "board-oversized-1",
            snapshotJson = largeJson,
            ownerId = "teacher-1",
            defaultTitle = "Stamp Board",
            allowCloudSync = true,
            allowCompressedLocal = true,
            onComplete = { ack = it }
        )
        assertTrue(accepted)
        assertTrue(coordinator.awaitPendingSaves(timeoutMs = 5_000L))
        assertTrue("Expected Committed ACK, got $ack", ack is TanBoardSaveCoordinator.SaveAck.Committed)
        val committed = ack as TanBoardSaveCoordinator.SaveAck.Committed
        assertEquals("LOCAL_ONLY_OVERSIZED", committed.cloudSyncError)
        assertEquals("LOCAL_ONLY_OVERSIZED", coordinator.cloudSyncError.value)
        assertEquals(TanBoardSyncStatus.LOCAL_SAVED, coordinator.syncStatus.value)
        assertNull(coordinator.lastError.value)

        val stored = db.tanBoardDao().getBoardById("board-oversized-1")
        assertNotNull(stored)
        assertEquals(largeJson, TanBoardSnapshotCodec.decode(stored!!.snapshotJson))

        // Cloud push must explicitly refuse oversized snapshots instead of failing silently
        val cloudRes = repo.syncBoardToCloud("board-oversized-1")
        assertTrue(cloudRes.isFailure)
        assertTrue(cloudRes.exceptionOrNull()?.message?.startsWith("LOCAL_ONLY_OVERSIZED") == true)

        // An uncompressible snapshot beyond raw cap must fail cleanly WITHOUT overwriting the valid board
        val hugeRaw = "{\"x\":\"" + "a".repeat(TanBoardPathPolicy.MAX_LOCAL_RAW_SNAPSHOT_BYTES + 128) + "\"}"
        var failAck: TanBoardSaveCoordinator.SaveAck? = null
        val acceptedHuge = coordinator.enqueueSave(
            requestId = "req-oversized-huge",
            boardId = "board-oversized-1",
            snapshotJson = hugeRaw,
            ownerId = "teacher-1",
            defaultTitle = "Too Huge",
            allowCloudSync = false,
            allowCompressedLocal = true,
            onComplete = { failAck = it }
        )
        assertFalse(acceptedHuge)
        assertTrue(failAck is TanBoardSaveCoordinator.SaveAck.Failed)
        assertEquals("PAYLOAD_TOO_LARGE", (failAck as TanBoardSaveCoordinator.SaveAck.Failed).errorCode)

        val stillIntact = db.tanBoardDao().getBoardById("board-oversized-1")
        assertNotNull(stillIntact)
        assertEquals(largeJson, TanBoardSnapshotCodec.decode(stillIntact!!.snapshotJson))
    }

    @Test
    fun corruptCompressedSnapshot_throwsExplicitly_andNeverCallsCloudApi() = runBlocking {
        var apiInvoked = false
        val trackingApi = Proxy.newProxyInstance(
            TanweerApiService::class.java.classLoader,
            arrayOf(TanweerApiService::class.java)
        ) { _, method, _ ->
            apiInvoked = true
            throw AssertionError("Cloud API must not be called for corrupt snapshot (called ${method.name})")
        } as TanweerApiService

        val repo = TanBoardRepository(db.tanBoardDao(), trackingApi)
        val validLarge = "{\"p\":\"" + "z".repeat(TanBoardPathPolicy.MAX_SNAPSHOT_BYTES + 2048) + "\"}"
        val encoded = TanBoardSnapshotCodec.encodeForLocalStorage(validLarge)
        val truncatedGzip = encoded.substring(0, encoded.length / 2)

        val corruptCases = listOf(
            "invalid_base64" to (TanBoardSnapshotCodec.GZIP_PREFIX + "!!!not-base64!!!"),
            "empty_payload" to TanBoardSnapshotCodec.GZIP_PREFIX,
            "truncated_gzip" to truncatedGzip
        )

        for ((label, corruptValue) in corruptCases) {
            val decodeFailed = runCatching { TanBoardSnapshotCodec.decode(corruptValue) }.isFailure
            assertTrue("Expected decode failure for $label", decodeFailed)
            assertTrue("Expected tryDecode failure for $label", TanBoardSnapshotCodec.tryDecode(corruptValue).isFailure)
            assertNull("Expected null size for $label", TanBoardSnapshotCodec.tryRawUtf8SizeOrNull(corruptValue))

            val sizeFailed = runCatching { TanBoardSnapshotCodec.rawUtf8Size(corruptValue) }
            assertTrue("Expected rawUtf8Size to throw for $label", sizeFailed.isFailure)
            assertTrue(
                "Expected TanBoardSnapshotCorruptionException for $label, got ${sizeFailed.exceptionOrNull()}",
                sizeFailed.exceptionOrNull() is TanBoardSnapshotCorruptionException
            )

            val boardId = "corrupt-$label"
            db.tanBoardDao().upsertBoard(
                com.magd.tanweer.data.local.TanBoardEntity(
                    id = boardId,
                    ownerId = "teacher-1",
                    title = "Corrupt $label",
                    snapshotJson = corruptValue,
                    pageCount = 1,
                    version = 1,
                    isLocalOnly = true,
                    isSynced = false,
                    updatedAt = 100L
                )
            )
            val syncRes = repo.syncBoardToCloud(boardId)
            assertTrue("Expected sync failure for $label", syncRes.isFailure)
            assertTrue(
                "Expected corruption exception for $label",
                syncRes.exceptionOrNull() is TanBoardSnapshotCorruptionException
            )
            assertFalse("API must NEVER be called for $label", apiInvoked)
        }
    }

    @Test
    fun loadGuard_preventsCrossBoardContamination_preservesCorruptSnapshot_andAllowsExplicitOverwrite() = runBlocking {
        val api = Proxy.newProxyInstance(
            TanweerApiService::class.java.classLoader,
            arrayOf(TanweerApiService::class.java)
        ) { _, method, _ ->
            throw AssertionError("Network must not be called (called ${method.name})")
        } as TanweerApiService
        val repo = TanBoardRepository(db.tanBoardDao(), api)
        val guard = TanBoardLoadGuard()

        val boardAContent = "{\"pages\":[{\"id\":\"page-a\",\"text\":\"Board A\"}]}"
        val corruptBContent = TanBoardSnapshotCodec.GZIP_PREFIX + "!!!corrupt-gzip-payload!!!"

        val boardA = repo.createLocalBoard(
            ownerId = "teacher-1",
            title = "Valid Board A",
            groupId = null,
            initialSnapshotJson = boardAContent
        )
        db.tanBoardDao().upsertBoard(
            com.magd.tanweer.data.local.TanBoardEntity(
                id = "board-b",
                ownerId = "teacher-1",
                title = "Corrupt Board B",
                snapshotJson = corruptBContent,
                pageCount = 1,
                version = 2,
                isLocalOnly = true,
                isSynced = false,
                updatedAt = 200L
            )
        )

        // 1. Load valid board A
        val resA = guard.resolve(boardA.id, boardA.snapshotJson)
        assertTrue(resA is BoardLoadResolution.Loaded)
        assertEquals(boardAContent, (resA as BoardLoadResolution.Loaded).decodedSnapshot)
        assertTrue(guard.canSaveToBoard(boardA.id, boardA.id))
        assertFalse("Mismatched boardId must be rejected", guard.canSaveToBoard("board-b", boardA.id))

        // Local-to-remote alias for the exact same board is allowed
        val aliases = mapOf("local-alias" to "remote-alias")
        assertTrue(guard.canSaveToBoard("remote-alias", "local-alias", aliases))
        assertTrue(guard.canSaveToBoard("local-alias", "remote-alias", aliases))
        assertFalse(guard.canSaveToBoard("other-board", "local-alias", aliases))

        // 2. Switch to corrupt board B -> locks saves immediately
        val boardB = repo.getBoard("board-b")!!
        val resB = guard.resolve(boardB.id, boardB.snapshotJson)
        assertTrue(resB is BoardLoadResolution.Corrupt)
        assertTrue(guard.isAnyCorruptLocked())
        assertTrue(guard.isSaveBlocked("board-b"))
        assertFalse("Board A canvas must NOT save into corrupt board B", guard.canSaveToBoard("board-b", "board-b"))
        assertFalse("Stale save for board A must NOT run while corrupt board B is active", guard.canSaveToBoard(boardA.id, "board-b"))

        // Repository also refuses to overwrite corrupt B unless allowOverwriteCorrupt=true
        val overwriteAttempt = runCatching {
            repo.saveLocalSnapshot("board-b", boardAContent, "teacher-1", allowOverwriteCorrupt = false)
        }
        assertTrue(overwriteAttempt.isFailure)
        assertTrue(overwriteAttempt.exceptionOrNull() is TanBoardSnapshotCorruptionException)
        assertEquals(corruptBContent, repo.getBoard("board-b")?.snapshotJson)

        // 3. Normal switching back to valid board A still works cleanly
        val resAAgain = guard.resolve(boardA.id, boardA.snapshotJson)
        assertTrue(resAAgain is BoardLoadResolution.Loaded)
        assertFalse(guard.isAnyCorruptLocked())
        assertTrue(guard.canSaveToBoard(boardA.id, boardA.id))
        assertTrue("Corrupt board B must stay flagged even after switching away", guard.isBoardKnownCorrupt("board-b"))
        assertFalse("Saving to known-corrupt B from A must stay blocked", guard.canSaveToBoard("board-b", boardA.id))

        // 4. Returning to B locks again; explicit user-confirmed replacement unlocks it
        assertTrue(guard.resolve(boardB.id, repo.getBoard("board-b")!!.snapshotJson) is BoardLoadResolution.Corrupt)
        assertTrue(guard.isAnyCorruptLocked())
        val replaced = repo.saveLocalSnapshot(
            boardId = "board-b",
            snapshotJson = "{}",
            ownerId = "teacher-1",
            defaultTitle = "Corrupt Board B",
            allowOverwriteCorrupt = true
        )
        guard.clearCorruptState("board-b")
        val afterReplace = guard.resolve(replaced.id, replaced.snapshotJson)
        assertTrue(afterReplace is BoardLoadResolution.Loaded)
        assertEquals("{}", (afterReplace as BoardLoadResolution.Loaded).decodedSnapshot)
        assertTrue(guard.canSaveToBoard("board-b", "board-b"))
    }

    @Test
    fun screenSourceInvariants_corruptRecoveryOverlay_andTwoStepReplaceConfirmation() {
        val screenSrc = File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardScreen.kt")
            .readText(Charsets.UTF_8)
        assertTrue(screenSrc.contains("TanBoardLoadGuard()"))
        assertTrue(screenSrc.contains("clearWebViewCanvas("))
        assertTrue(screenSrc.contains("canSaveToBoard("))
        assertTrue(screenSrc.contains("tanboard_corrupt_recovery_overlay"))
        assertTrue(screenSrc.contains("tanboard_corrupt_replace_confirm_button"))
        assertTrue(screenSrc.contains("allowOverwriteCorrupt = true"))
        assertTrue(screenSrc.contains("tanboard_corrupt_retry_button"))
        assertTrue(screenSrc.contains("tanboard_corrupt_switch_button"))
        assertTrue(screenSrc.contains("resolveAndAwaitAck("))
        assertTrue(screenSrc.contains("onBoardLoadAck ="))
        assertTrue(screenSrc.contains("BOARD_LOAD_PENDING"))
        assertTrue(screenSrc.contains(".put(\"reset\", true)"))

        val jsSrc = File("src/main/assets/board/src/tanboard-bridge-adapter.js")
            .readText(Charsets.UTF_8)
        assertTrue(jsSrc.contains("function resetBoardState("))
        assertTrue(jsSrc.contains("function validateStorageWrapperRaw("))
        assertTrue(jsSrc.contains("function verifyRestoredState("))
        assertTrue(jsSrc.contains("function rollbackBoardState("))
        assertTrue(jsSrc.contains("function canonicalEqual("))
        assertTrue(jsSrc.contains("function executeResetWithRollback("))
        assertTrue(jsSrc.contains("function parseAndValidateSnapshotInput("))
        assertTrue(jsSrc.contains("STATE_MANAGER_PDF_DOC_NOT_NULL"))
        assertTrue(jsSrc.contains("tanboard:rollback-failed"))
        assertTrue(jsSrc.contains("saveBlocked"))
        assertTrue(jsSrc.contains("getPendingTimerCount"))
        assertTrue(jsSrc.contains("host.onBoardLoadAck("))
        assertTrue(jsSrc.contains("tanboard:reset-board"))
        assertTrue(jsSrc.contains("INVALID_JSON"))
        assertTrue(jsSrc.contains("NULL_SNAPSHOT"))
    }

    @Test
    fun snapshotCodec_validatesRawJsonAndStructure_andRejectsInvalidPayloads() {
        // Valid empty board triggers real reset; valid structured snapshots pass.
        assertEquals("{}", TanBoardSnapshotCodec.decode("{}"))
        assertTrue(TanBoardSnapshotCodec.isEmptySnapshot("{}"))
        val validPages = "{\"pages\":[{\"id\":\"p1\",\"strokes\":[]}]}"
        assertEquals(validPages, TanBoardSnapshotCodec.decode(validPages))
        assertFalse(TanBoardSnapshotCodec.isEmptySnapshot(validPages))
        val validObjects = "{\"objects\":[{\"type\":\"rect\"}],\"pdfSlides\":[],\"currentSlideIndex\":0}"
        assertEquals(validObjects, TanBoardSnapshotCodec.decode(validObjects))
        val validStorage = "{\"storageKey\":\"tanboard_pages\",\"raw\":\"[]\"}"
        assertEquals(validStorage, TanBoardSnapshotCodec.decode(validStorage))
        val validStorageObj = "{\"storageKey\":\"boardState\",\"raw\":\"{\\\"objects\\\":[{\\\"id\\\":\\\"o1\\\"}],\\\"pdfSlides\\\":[]}\"}"
        assertEquals(validStorageObj, TanBoardSnapshotCodec.decode(validStorageObj))
        val validFloatZero = "{\"pages\":[],\"currentPageIndex\":0.0}"
        assertEquals(validFloatZero, TanBoardSnapshotCodec.decode(validFloatZero))
        val validFloatOne = "{\"objects\":[],\"currentSlideIndex\":1.0,\"updatedAt\":9007199254740991}"
        assertEquals(validFloatOne, TanBoardSnapshotCodec.decode(validFloatOne))
        val validStateManager = "{" +
            "\"version\":\"1.0.0\"," +
            "\"viewport\":{\"zoom\":1,\"panX\":0,\"panY\":0}," +
            "\"background\":{\"type\":\"white\",\"customBgColor\":\"#ffffff\",\"layoutLines\":\"none\",\"gridSize\":40}," +
            "\"backgroundPdfData\":null," +
            "\"objects\":[{\"id\":\"o1\"}]," +
            "\"pdfSlides\":[]," +
            "\"currentSlideIndex\":0," +
            "\"todoList\":null," +
            "\"honorBoard\":null," +
            "\"encouragementGames\":null" +
            "}"
        assertEquals(validStateManager, TanBoardSnapshotCodec.decode(validStateManager))

        // Valid compressed JSON (>512 KiB) decodes cleanly.
        val largeJson = "{\"pages\":[{\"id\":\"big\",\"blob\":\"" + "x".repeat(550 * 1024) + "\"}]}"
        val compressed = TanBoardSnapshotCodec.encodeForLocalStorage(largeJson)
        assertTrue(TanBoardSnapshotCodec.isCompressed(compressed))
        assertEquals(largeJson, TanBoardSnapshotCodec.decode(compressed))

        // Invalid raw JSON, primitives, arrays, null, blank, trailing tokens, unknown keys,
        // non-nullable null fields, invalid/corrupt storage wrappers, missing structural keys,
        // out-of-range numbers, and bad field types MUST fail.
        val invalidRawCases = listOf(
            "empty" to "",
            "whitespace" to "   \n\t ",
            "null_literal" to "null",
            "malformed_json" to "{broken",
            "plain_text" to "not-json",
            "array_root" to "[1,2,3]",
            "number_root" to "123",
            "string_root" to "\"hello\"",
            "boolean_root" to "true",
            "trailing_garbage" to "{\"pages\":[]} trailing",
            "unknown_only_object" to "{\"unexpected\":true}",
            "unknown_extra_field" to "{\"pages\":[],\"unexpected\":1}",
            "pages_null" to "{\"pages\":null}",
            "objects_null" to "{\"objects\":null}",
            "pdfSlides_null" to "{\"pdfSlides\":null}",
            "storageKey_null" to "{\"storageKey\":null,\"raw\":\"[]\"}",
            "raw_null" to "{\"storageKey\":\"tanboard_pages\",\"raw\":null}",
            "storageKey_without_raw" to "{\"storageKey\":\"tanboard_pages\"}",
            "raw_without_storageKey" to "{\"raw\":\"[]\"}",
            "blank_storageKey" to "{\"storageKey\":\"   \",\"raw\":\"[]\"}",
            "unknown_storageKey" to "{\"storageKey\":\"other_key\",\"raw\":\"[]\"}",
            "wrapper_raw_malformed_json" to "{\"storageKey\":\"tanboard_pages\",\"raw\":\"{invalid-json\"}",
            "wrapper_raw_blank" to "{\"storageKey\":\"tanboard_pages\",\"raw\":\"   \"}",
            "wrapper_raw_null_literal" to "{\"storageKey\":\"tanboard_pages\",\"raw\":\"null\"}",
            "wrapper_raw_primitive" to "{\"storageKey\":\"tanboard_pages\",\"raw\":\"123\"}",
            "wrapper_raw_array_of_primitives" to "{\"storageKey\":\"tanboard_pages\",\"raw\":\"[1,2]\"}",
            "wrapper_raw_unknown_object" to "{\"storageKey\":\"boardState\",\"raw\":\"{\\\"unexpected\\\":true}\"}",
            "wrapper_raw_nested_wrapper" to "{\"storageKey\":\"boardState\",\"raw\":\"{\\\"storageKey\\\":\\\"tanboard_pages\\\",\\\"raw\\\":\\\"[]\\\"}\"}",
            "wrapper_raw_trailing_data" to "{\"storageKey\":\"boardState\",\"raw\":\"{} extra\"}",
            "missing_structural_key" to "{\"version\":\"1.0.0\"}",
            "pages_not_array" to "{\"pages\":\"bad\"}",
            "objects_not_array" to "{\"objects\":42}",
            "pdfSlides_not_array" to "{\"pdfSlides\":{}}",
            "storageKey_not_string" to "{\"storageKey\":99,\"raw\":\"[]\"}",
            "currentPageIndex_negative" to "{\"pages\":[],\"currentPageIndex\":-1}",
            "currentPageIndex_negative_float" to "{\"pages\":[],\"currentPageIndex\":-1.0}",
            "currentPageIndex_string" to "{\"pages\":[],\"currentPageIndex\":\"0\"}",
            "currentPageIndex_fraction" to "{\"pages\":[],\"currentPageIndex\":1.5}",
            "currentPageIndex_over_int_max" to "{\"pages\":[],\"currentPageIndex\":2147483648}",
            "currentSlideIndex_over_safe_int" to "{\"objects\":[],\"currentSlideIndex\":9007199254740992}",
            "currentSlideIndex_boolean" to "{\"objects\":[],\"currentSlideIndex\":true}",
            "title_not_string" to "{\"pages\":[],\"title\":123}",
            "background_not_obj_or_str" to "{\"objects\":[],\"background\":123}",
            "viewport_array" to "{\"objects\":[],\"viewport\":[]}",
            "updatedAt_negative" to "{\"pages\":[],\"updatedAt\":-5}",
            "updatedAt_fraction" to "{\"pages\":[],\"updatedAt\":1.5}",
            "updatedAt_over_safe_int" to "{\"pages\":[],\"updatedAt\":9007199254740992}",
            "version_huge_float" to "{\"pages\":[],\"version\":1e30}"
        )
        for ((label, payload) in invalidRawCases) {
            val result = TanBoardSnapshotCodec.tryDecode(payload)
            assertTrue("Expected decode failure for $label ($payload)", result.isFailure)
            assertTrue(
                "Expected TanBoardSnapshotCorruptionException for $label, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is TanBoardSnapshotCorruptionException
            )
        }
    }

    @Test
    fun loadGuard_ackGatedUnlock_corruptRawBoard_andBoardAToEmptyB_preventContamination() = runBlocking {
        val api = Proxy.newProxyInstance(
            TanweerApiService::class.java.classLoader,
            arrayOf(TanweerApiService::class.java)
        ) { _, method, _ ->
            throw AssertionError("Network must not be called (called ${method.name})")
        } as TanweerApiService
        val repo = TanBoardRepository(db.tanBoardDao(), api)
        val guard = TanBoardLoadGuard()

        val boardA = repo.createLocalBoard(
            ownerId = "teacher-1",
            title = "Board A",
            initialSnapshotJson = "{\"pages\":[{\"id\":\"a1\"}]}"
        )
        val boardB = repo.createLocalBoard(
            ownerId = "teacher-1",
            title = "Empty Board B",
            initialSnapshotJson = "{}"
        )

        // 1. Load valid board A -> stays save-locked until matching JS ACK arrives.
        val resA = guard.resolveAndAwaitAck(boardA.id, boardA.snapshotJson, "load-a-1")
        assertTrue(resA is BoardLoadResolution.Loaded)
        assertTrue(guard.isAwaitingLoadAck(boardA.id))
        assertTrue(guard.isSaveBlocked(boardA.id))
        assertFalse("Immediate save before load ACK must be blocked", guard.canSaveToBoard(boardA.id, boardA.id))

        // Matching ACK unlocks board A.
        assertTrue(guard.acknowledgeLoad("load-a-1", boardA.id, ok = true))
        assertFalse(guard.isAwaitingLoadAck())
        assertTrue(guard.canSaveToBoard(boardA.id, boardA.id))

        // 2. Switch valid board A -> empty board B -> blocked until B's reset ACK arrives.
        val resB = guard.resolveAndAwaitAck(boardB.id, boardB.snapshotJson, "load-b-2")
        assertTrue(resB is BoardLoadResolution.Loaded)
        assertEquals("{}", (resB as BoardLoadResolution.Loaded).decodedSnapshot)
        assertFalse("Stale save from board A must be blocked while B waits for reset ACK", guard.canSaveToBoard(boardA.id, boardB.id))
        assertFalse("Immediate save into board B before reset ACK must be blocked", guard.canSaveToBoard(boardB.id, boardB.id))

        // Stale ACK from board A must NOT unlock board B.
        assertFalse(guard.acknowledgeLoad("load-a-1", boardA.id, ok = true))
        assertTrue(guard.isAwaitingLoadAck(boardB.id))
        assertFalse(guard.canSaveToBoard(boardB.id, boardB.id))

        // Matching reset ACK unlocks board B (and still rejects saves targeting board A).
        assertTrue(guard.acknowledgeLoad("load-b-2", boardB.id, ok = true))
        assertTrue(guard.canSaveToBoard(boardB.id, boardB.id))
        assertFalse(guard.canSaveToBoard(boardA.id, boardB.id))

        // 3. Corrupt raw malformed JSON on board A is protected from silent overwrite.
        val corruptRaw = "{corrupt-raw-json"
        db.tanBoardDao().upsertBoard(boardA.copy(snapshotJson = corruptRaw))
        val corruptRes = guard.resolveAndAwaitAck(boardA.id, corruptRaw, "load-a-corrupt")
        assertTrue(corruptRes is BoardLoadResolution.Corrupt)
        assertTrue(guard.isAnyCorruptLocked())
        assertFalse(guard.canSaveToBoard(boardA.id, boardA.id))
        val blockedOverwrite = runCatching {
            repo.saveLocalSnapshot(boardA.id, "{\"pages\":[{\"id\":\"leak\"}]}", "teacher-1", allowOverwriteCorrupt = false)
        }
        assertTrue(blockedOverwrite.isFailure)
        assertTrue(blockedOverwrite.exceptionOrNull() is TanBoardSnapshotCorruptionException)
        assertEquals(corruptRaw, repo.getBoard(boardA.id)?.snapshotJson)

        // Explicit confirmed replacement with empty board resets & unlocks ONLY after ACK.
        val replaced = repo.saveLocalSnapshot(boardA.id, "{}", "teacher-1", allowOverwriteCorrupt = true)
        guard.clearCorruptState(boardA.id)
        val afterReplace = guard.resolveAndAwaitAck(replaced.id, replaced.snapshotJson, "load-a-reset")
        assertTrue(afterReplace is BoardLoadResolution.Loaded)
        assertFalse(guard.canSaveToBoard(boardA.id, boardA.id))
        assertTrue(guard.acknowledgeLoad("load-a-reset", boardA.id, ok = true))
        assertTrue(guard.canSaveToBoard(boardA.id, boardA.id))

        // 4. If JS reports load/reset failure via onBoardLoadAck(ok=false), board locks as corrupt.
        val failLoad = guard.resolveAndAwaitAck(boardB.id, boardB.snapshotJson, "load-b-fail")
        assertTrue(failLoad is BoardLoadResolution.Loaded)
        assertFalse(guard.acknowledgeLoad("load-b-fail", boardB.id, ok = false, errorCode = "STATE_MANAGER_CLEAR_FAILED"))
        assertTrue(guard.isAnyCorruptLocked())
        assertTrue(guard.isBoardKnownCorrupt(boardB.id))
        assertEquals("STATE_MANAGER_CLEAR_FAILED", guard.currentCorruptError())
        assertFalse(guard.canSaveToBoard(boardB.id, boardB.id))

        val failVerify = guard.resolveAndAwaitAck(boardB.id, boardB.snapshotJson, "load-b-verify-fail")
        assertTrue(failVerify is BoardLoadResolution.Loaded)
        assertFalse(guard.acknowledgeLoad("load-b-verify-fail", boardB.id, ok = false, errorCode = "RESET_VERIFICATION_FAILED"))
        assertTrue(guard.isAnyCorruptLocked())
        assertEquals("RESET_VERIFICATION_FAILED", guard.currentCorruptError())
        assertFalse(guard.canSaveToBoard(boardB.id, boardB.id))
    }
}
