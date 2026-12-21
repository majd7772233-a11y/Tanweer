package com.magd.tanweer.data.tanboard

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.magd.tanweer.data.local.TanBoardEntity
import com.magd.tanweer.data.local.TanBoardPendingOpEntity
import com.magd.tanweer.data.local.TanweerDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TanBoardResourceAndPersistenceTest {

    private lateinit var context: Context
    private lateinit var db: TanweerDatabase
    private lateinit var resourceManager: TanBoardResourceManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TanweerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        resourceManager = TanBoardResourceManager(
            context = context,
            isNetworkAvailableProvider = { true },
            isUnmeteredWifiProvider = { false }
        )
        resourceManager.clearResourceCache(includeInstalledPacks = true)
    }

    @After
    fun tearDown() {
        db.close()
        resourceManager.clearResourceCache(includeInstalledPacks = true)
    }

    @Test
    fun networkPolicy_defaultsToWifiOnly_andRequiresExplicitCellularConsent() {
        assertTrue(resourceManager.resourcePrefs.value.wifiOnly)
        assertFalse(resourceManager.resourcePrefs.value.cellularConsentGranted)
        assertEquals(
            TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED,
            resourceManager.canDownloadNow(allowCellularThisTime = false)
        )

        resourceManager.setCellularConsentGranted(true)
        assertNull(resourceManager.canDownloadNow(allowCellularThisTime = false))

        resourceManager.setCellularConsentGranted(false)
        resourceManager.setWifiOnly(false)
        assertNull(resourceManager.canDownloadNow(allowCellularThisTime = false))
    }

    @Test
    fun atomicActivation_rollback_andSafeCacheClear_preserveUserBoards() = runTest {
        // Persist a user board in Room
        val board = TanBoardEntity(
            id = "local-board-1",
            ownerId = "stu_1",
            title = "My Saved Geometry Board",
            snapshotJson = "{\"pages\":[{\"id\":\"p1\",\"strokes\":[1,2,3]}]}",
            pageCount = 1,
            version = 1
        )
        db.tanBoardDao().upsertBoard(board)

        // Stage and activate version 1.0.0
        val stageV1 = File(resourceManager.tempDir, "stage-1.0.0").apply { mkdirs() }
        File(stageV1, "assets").mkdirs()
        File(stageV1, "assets/sample.txt").writeText("v1-data")
        resourceManager.activateStagingVersion("1.0.0", stageV1, isPartialPack = false)
        assertEquals("1.0.0", resourceManager.activeVersion.value)
        assertEquals("v1-data", resourceManager.resolveInstalledFile("assets/sample.txt")?.readText())

        // Stage and activate version 1.1.0 -> retains 1.0.0 as previous
        val stageV2 = File(resourceManager.tempDir, "stage-1.1.0").apply { mkdirs() }
        File(stageV2, "assets").mkdirs()
        File(stageV2, "assets/sample.txt").writeText("v2-data")
        resourceManager.activateStagingVersion("1.1.0", stageV2, isPartialPack = false)
        assertEquals("1.1.0", resourceManager.activeVersion.value)
        assertEquals("1.0.0", resourceManager.previousVersion.value)
        assertEquals("v2-data", resourceManager.resolveInstalledFile("assets/sample.txt")?.readText())

        // Rollback restores 1.0.0 cleanly
        assertTrue(resourceManager.rollbackToPreviousVersion())
        assertEquals("1.0.0", resourceManager.activeVersion.value)
        assertEquals("v1-data", resourceManager.resolveInstalledFile("assets/sample.txt")?.readText())

        // Clear all resource packs NEVER deletes user Room boards!
        resourceManager.clearResourceCache(includeInstalledPacks = true)
        assertNull(resourceManager.activeVersion.value)
        val retainedBoards = db.tanBoardDao().observeMyBoards("stu_1").first()
        assertEquals(1, retainedBoards.size)
        assertEquals("My Saved Geometry Board", retainedBoards.first().title)
    }

    @Test
    fun pendingOpsQueue_persistsAndAcknowledgesIdempotently() = runTest {
        db.tanBoardDao().enqueuePendingOp(
            TanBoardPendingOpEntity("op-1", "sess-1", "b-1", "STROKE", "{\"x\":1}", 1, 100L)
        )
        db.tanBoardDao().enqueuePendingOp(
            TanBoardPendingOpEntity("op-2", "sess-1", "b-1", "STROKE", "{\"x\":2}", 2, 200L)
        )
        assertEquals(2, db.tanBoardDao().getPendingOps("sess-1").size)
        db.tanBoardDao().deletePendingOps(listOf("op-1"))
        val remaining = db.tanBoardDao().getPendingOps("sess-1")
        assertEquals(1, remaining.size)
        assertEquals("op-2", remaining.first().clientOpId)
    }

    @Test
    fun rangeHeaderParser_handlesOpenEnded_bounded_suffix_andInvalidRanges() {
        assertEquals(0L to 9L, TanBoardAssetInterceptor.parseSingleByteRange("bytes=0-9", 100L))
        assertEquals(50L to 99L, TanBoardAssetInterceptor.parseSingleByteRange("bytes=50-", 100L))
        assertEquals(80L to 99L, TanBoardAssetInterceptor.parseSingleByteRange("bytes=-20", 100L))
        assertNull(TanBoardAssetInterceptor.parseSingleByteRange("bytes=120-150", 100L))
        assertNull(TanBoardAssetInterceptor.parseSingleByteRange("bytes=50-10", 100L))
    }

    @Test
    fun jsBridge_exposesNoTokensOrSecrets_andRejectsInvalidPaths() {
        var saved = false
        val bridge = TanBoardJsBridge(
            resourceManager = resourceManager,
            sessionContextProvider = {
                TanBoardJsBridge.TanBoardHostContext(
                    boardId = "board-42",
                    role = "TEACHER",
                    language = "ar",
                    theme = "DARK",
                    fontScale = 1.0f,
                    readOnly = false,
                    online = true
                )
            },
            onSaveBoardStateAsync = { _, _, _ -> saved = true; true },
            onLoadBoardState = { "{\"pages\":[]}" },
            onOpenResourceSettings = {},
            onRequestShareBoard = {}
        )
        val ctxJson = bridge.getSessionContext().lowercase()
        assertFalse(ctxJson.contains("token"))
        assertFalse(ctxJson.contains("password"))
        assertFalse(ctxJson.contains("apikey"))
        assertFalse(ctxJson.contains("secret"))
        assertEquals("", bridge.getResourceUrl("../escape.txt"))
        assertEquals("", bridge.getResourceUrl("assets/missing.png"))
        assertTrue(bridge.saveBoardState("board-42", "{\"pages\":[]}"))
        assertTrue(saved)
    }

    @Test
    fun assetBundle_hasRemovedAiProxy_legacyConfigs_andOldBranding() {
        val boardDir = File("src/main/assets/board")
        assertTrue("Expected board assets directory", boardDir.isDirectory)
        assertFalse("api-proxy.js must be deleted", File(boardDir, "src/api-proxy.js").exists())

        val indexHtml = File(boardDir, "index.html").readText(Charsets.UTF_8)
        assertFalse(indexHtml.contains("sapah-board-95e6d"))
        assertFalse(indexHtml.contains("AIzaSy"))
        assertFalse(indexHtml.contains("tool-ai-assistant-btn"))
        assertFalse(indexHtml.contains("ai-assistant-modal"))
        assertFalse(indexHtml.contains("pixabay-bg-modal"))
        assertFalse(indexHtml.contains("سبورة الصباح"))
        assertTrue(indexHtml.contains("appassets.androidplatform.net"))
        assertTrue(indexHtml.contains("tanboard-bridge-adapter.js"))

        val envExample = File(boardDir, ".env.example").readText(Charsets.UTF_8)
        assertFalse(envExample.contains("GEMINI_API_KEY"))
        assertFalse(envExample.contains("PIXABAY_API_KEY"))

        val manifestJson = File(boardDir, "manifest.json").readText(Charsets.UTF_8)
        assertTrue(manifestJson.contains("TanBoard"))
        assertFalse(manifestJson.contains("سبورة الصباح"))
        assertNotNull(File(boardDir, "games/إكس أو.html").takeIf { it.isFile })
        assertNotNull(File(boardDir, "room/الجدول الدوري الحديث.html").takeIf { it.isFile })
    }
}
