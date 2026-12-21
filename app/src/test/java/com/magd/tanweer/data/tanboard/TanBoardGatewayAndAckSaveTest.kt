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
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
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
}
