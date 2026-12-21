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
        assertFalse(committed.cloudSynced)
        assertNotNull(committed.cloudSyncError)
        assertNotNull(coordinator.cloudSyncError.value)
        assertEquals(0, coordinator.getActiveCount())
        assertNotNull(db.tanBoardDao().getBoardById("board-cloud-fail"))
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

        val screenSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardScreen.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Local WebView must not load external share URLs directly", screenSrc.contains("webViewRef?.loadUrl(extUrl)"))
        assertFalse("Local WebView must not load shareUrl directly", screenSrc.contains("webViewRef?.loadUrl(shareUrl)"))
        assertTrue(screenSrc.contains("TanBoardExternalRoomWebView("))

        val resourceSheetSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardResourceSheet.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Resource sheet must use WorkManager only", resourceSheetSrc.contains("resourceManager.startDownload("))
        assertTrue(resourceSheetSrc.contains("TanBoardResourceWorker.observeAllWorkInfos"))

        val shareSheetSrc = stripComments(
            File("src/main/java/com/magd/tanweer/ui/screens/tanboard/TanBoardShareSheet.kt")
                .readText(Charsets.UTF_8)
        )
        assertFalse("Share sheet must not fall back to fake createShareSession", shareSheetSrc.contains("createShareSession("))
        assertFalse("Share sheet must not expose fake updateShareMode controls", shareSheetSrc.contains("updateShareMode("))

        val workerSrc = File("src/main/java/com/magd/tanweer/data/tanboard/TanBoardResourceWorker.kt")
            .readText(Charsets.UTF_8)
        assertTrue(workerSrc.contains("cancelAllWorkByTag(TAG_TANBOARD_RESOURCE)"))

        val adapterJs = stripComments(
            File("src/main/assets/board/src/tanboard-bridge-adapter.js").readText(Charsets.UTF_8)
        )
        assertFalse(adapterJs.contains("window.getFirebaseDb"))
        assertFalse(adapterJs.contains("window.firebaseDb"))
        assertTrue(adapterJs.contains("startOfficialShare"))

        val mainJsLines = File("src/main/assets/board/src/main.js").readLines(Charsets.UTF_8)
        val mainJsCode = stripComments(mainJsLines.dropWhile { it.length > 5_000 }.joinToString("\n"))
        assertFalse("Legacy firebase.initializeApp must be removed", mainJsCode.contains("firebase.initializeApp"))
        assertFalse("Legacy _tbNoopDb must be removed", mainJsCode.contains("_tbNoopDb"))
        assertFalse("Legacy _0xpixabayRequest must be removed", mainJsCode.contains("_0xpixabayRequest"))
        assertFalse("Legacy unsplash fallback must be removed", mainJsCode.contains("unsplash", ignoreCase = true))
        assertTrue("Official room share entry must be present", mainJsCode.contains("TanBoardOfficialCreateRoom"))
    }
}
