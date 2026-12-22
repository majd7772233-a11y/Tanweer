package com.magd.tanweer.data.tanboard

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TanBoardWorkManagerAndCleanupTest {

    private lateinit var context: Context
    private lateinit var wm: WorkManager
    private lateinit var resourceManager: TanBoardResourceManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setMinimumLoggingLevel(Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        wm = WorkManager.getInstance(context)
        resourceManager = TanBoardResourceManager(
            context = context,
            isNetworkAvailableProvider = { false },
            isUnmeteredWifiProvider = { false }
        )
        resourceManager.clearResourceCache(includeInstalledPacks = true)
    }

    @After
    fun tearDown() {
        wm.cancelAllWork()
        if (TanBoardResourceManager.GLOBAL_OP_LOCK.isLocked) {
            runCatching { TanBoardResourceManager.GLOBAL_OP_LOCK.unlock() }
        }
    }

    private fun seedMissingCoreManifest() {
        val bytes = "{\"surahs\":[]}".toByteArray(Charsets.UTF_8)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val json = """
            {
              "schemaVersion": 1,
              "packId": "tanboard-resources",
              "version": "1.2.2",
              "minCoreVersion": "1.0.0",
              "integrityAlgorithm": "SHA-256",
              "totalSize": ${bytes.size},
              "files": [
                {
                  "path": "assets/quran.json",
                  "size": ${bytes.size},
                  "sha256": "$sha",
                  "contentType": "application/json",
                  "required": true
                }
              ]
            }
        """.trimIndent()
        assertTrue(resourceManager.acceptManifest(json).isSuccess)
    }

    private fun stateForPack(packId: String): WorkInfo.State? =
        wm.getWorkInfosForUniqueWork(TanBoardResourceWorker.buildUniqueWorkName(packId))
            .get()
            .firstOrNull()
            ?.state

    @Test
    fun queue_threePacks_cancelCore_pauseResumeBackgrounds_cancelMiddle_preserveSiblings() {
        // Because SynchronousExecutor runs only when constraints are met and Robolectric defaults
        // to unmetered=false / offline for UNMETERED WorkManager constraints, jobs stay ENQUEUED.
        val coreRes = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = TanBoardPackId.CORE.id,
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.KEEP
        )
        val bgRes = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = TanBoardPackId.BACKGROUNDS.id,
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.KEEP
        )
        val stickersRes = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = TanBoardPackId.STICKERS.id,
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.KEEP
        )

        assertTrue(coreRes is TanBoardResourceWorker.EnqueueResult.Enqueued)
        assertTrue(bgRes is TanBoardResourceWorker.EnqueueResult.Enqueued)
        assertTrue(stickersRes is TanBoardResourceWorker.EnqueueResult.Enqueued)

        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("core"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("backgrounds"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))
        assertEquals(setOf("core", "backgrounds", "stickers"), TanBoardResourceWorker.getActivePackIds(context))
        assertTrue(TanBoardResourceWorker.hasActiveWork(context))

        // Cancel CORE -> BACKGROUNDS and STICKERS must remain ENQUEUED!
        TanBoardResourceWorker.cancelPack(context, "core")
        assertEquals(WorkInfo.State.CANCELLED, stateForPack("core"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("backgrounds"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))

        // Pause BACKGROUNDS -> STICKERS remains ENQUEUED, then resume BACKGROUNDS cleanly.
        TanBoardResourceWorker.pausePack(context, "backgrounds")
        assertEquals(WorkInfo.State.CANCELLED, stateForPack("backgrounds"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))

        val resumeBg = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "backgrounds",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE
        )
        assertTrue(resumeBg is TanBoardResourceWorker.EnqueueResult.Enqueued)
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("backgrounds"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))

        // Re-enqueue CORE, then cancel middle pack (BACKGROUNDS) -> CORE and STICKERS stay intact.
        val reCore = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "core",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE
        )
        assertTrue(reCore is TanBoardResourceWorker.EnqueueResult.Enqueued)
        TanBoardResourceWorker.cancelPack(context, "backgrounds")
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("core"))
        assertEquals(WorkInfo.State.CANCELLED, stateForPack("backgrounds"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))
    }

    @Test
    fun queue_keepWhileOtherPackActive_enqueuesCore_andDuplicateKeepReturnsAlreadyScheduled() {
        seedMissingCoreManifest()

        // Start BACKGROUNDS first
        val bgRes = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "backgrounds",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.KEEP
        )
        assertTrue(bgRes is TanBoardResourceWorker.EnqueueResult.Enqueued)

        // enqueueRequiredIfMissing must STILL enqueue CORE (old global KEEP bug dropped it!)
        val reqCore = TanBoardResourceWorker.enqueueRequiredIfMissing(context, resourceManager)
        assertTrue("CORE must not be dropped when BACKGROUNDS is active", reqCore is TanBoardResourceWorker.EnqueueResult.Enqueued)
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("core"))
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("backgrounds"))

        // Duplicate KEEP request for CORE returns AlreadyScheduled (not fake Enqueued)
        val dupCore = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "core",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.KEEP
        )
        assertTrue(dupCore is TanBoardResourceWorker.EnqueueResult.AlreadyScheduled)
        assertEquals(
            WorkInfo.State.ENQUEUED,
            (dupCore as TanBoardResourceWorker.EnqueueResult.AlreadyScheduled).existingState
        )

        // Querying by tag simulates fresh observer / restart persistence check
        val persisted = wm.getWorkInfosByTag(TanBoardResourceWorker.TAG_TANBOARD_RESOURCE).get()
        assertEquals(2, persisted.count { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun queue_appendOrReplace_isPreserved_andFailedPackDoesNotBlockOtherPack() {
        val firstBg = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "backgrounds",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE
        ) as TanBoardResourceWorker.EnqueueResult.Enqueued

        val secondBg = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "backgrounds",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE
        ) as TanBoardResourceWorker.EnqueueResult.Enqueued

        assertNotEquals(firstBg.workRequestId, secondBg.workRequestId)

        // Cancel (or simulate failure) on backgrounds via WorkManager, then enqueue stickers independently
        val firstId = UUID.fromString(firstBg.workRequestId)
        val secondId = UUID.fromString(secondBg.workRequestId)
        wm.cancelWorkById(firstId)
        wm.cancelWorkById(secondId)
        assertEquals(WorkInfo.State.CANCELLED, stateForPack("backgrounds"))

        val stickers = TanBoardResourceWorker.enqueueDownloadOutcome(
            context = context,
            packIdFilter = "stickers",
            wifiOnly = true,
            cellularConsentGranted = false,
            policy = ExistingWorkPolicy.APPEND_OR_REPLACE
        )
        assertTrue(stickers is TanBoardResourceWorker.EnqueueResult.Enqueued)
        assertEquals(WorkInfo.State.ENQUEUED, stateForPack("stickers"))
    }

    @Test
    fun queue_awaitAllStopped_cancelsAllAndReturnsTrue() = runBlocking {
        TanBoardResourceWorker.enqueueDownloadOutcome(context, "core", wifiOnly = true, cellularConsentGranted = false)
        TanBoardResourceWorker.enqueueDownloadOutcome(context, "backgrounds", wifiOnly = true, cellularConsentGranted = false)
        assertTrue(TanBoardResourceWorker.hasActiveWork(context))

        assertTrue(TanBoardResourceWorker.awaitAllStopped(context, timeoutMs = 3_000L))
        assertFalse(TanBoardResourceWorker.hasActiveWork(context))
        assertTrue(TanBoardResourceWorker.getActivePackIds(context).isEmpty())
    }

    @Test
    fun safeCleanup_preservesActivePackPartAndStagingFiles_andRespectsGlobalOpLock() = runBlocking {
        // Seed board cache (always safe to clear)
        val cacheThumb = File(resourceManager.boardCacheDir, "thumb.png").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(128) { 1 })
        }
        // Seed active CORE staging & .part file
        val coreStageDir = File(resourceManager.tempDir, "stage-1.2.2-core").apply { mkdirs() }
        val corePart = File(coreStageDir, "assets/quran.json.part").apply {
            parentFile?.mkdirs()
            writeBytes("partial-quran-bytes".toByteArray(Charsets.UTF_8))
        }
        // Seed manifest cache .part file (protected while any pack is active)
        val manifestPart = File(resourceManager.tempDir, "manifest-cache.json.part").apply {
            writeBytes("{}".toByteArray(Charsets.UTF_8))
        }
        // Seed inactive BACKGROUNDS staging & .part file (should be cleaned)
        val bgStageDir = File(resourceManager.tempDir, "stage-1.2.2-backgrounds").apply { mkdirs() }
        val bgPart = File(bgStageDir, "bg/chalk.png.part").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256) { 2 })
        }
        val staleOldDir = File(resourceManager.tempDir, "old-1.0.0-999").apply {
            mkdirs()
            File(this, "old.bin").writeBytes(ByteArray(64) { 3 })
        }

        val expectedDeleted = cacheThumb.length() + bgPart.length() + 64L

        // Verify cleanup blocks while GLOBAL_OP_LOCK is held
        TanBoardResourceManager.GLOBAL_OP_LOCK.lock()
        val deferredCleanup = async {
            resourceManager.clearResourceCacheSafely(
                includeInstalledPacks = false,
                activePackIds = setOf("core")
            )
        }
        delay(80L)
        assertFalse("Cleanup must wait for GLOBAL_OP_LOCK", deferredCleanup.isCompleted)
        TanBoardResourceManager.GLOBAL_OP_LOCK.unlock()

        val deletedBytes = deferredCleanup.await()
        assertEquals(expectedDeleted, deletedBytes)

        // Inactive cache & inactive staging deleted
        assertFalse(cacheThumb.exists())
        assertFalse(bgPart.exists())
        assertFalse(bgStageDir.exists())
        assertFalse(staleOldDir.exists())

        // Active CORE .part and manifest .part preserved intact for Range resume!
        assertTrue(corePart.isFile)
        assertEquals("partial-quran-bytes", corePart.readText(Charsets.UTF_8))
        assertTrue(manifestPart.isFile)

        // When "all" is active, EVERY stage-* directory is protected
        val extraStage = File(resourceManager.tempDir, "stage-1.2.2-stickers").apply {
            mkdirs()
            File(this, "s.png.part").writeBytes(ByteArray(32))
        }
        resourceManager.clearResourceCacheSafely(
            includeInstalledPacks = false,
            activePackIds = setOf("all")
        )
        assertTrue(extraStage.exists())
        assertTrue(corePart.exists())

        // When no pack is active, all staging files are cleaned
        resourceManager.clearResourceCacheSafely(
            includeInstalledPacks = false,
            activePackIds = emptySet()
        )
        assertFalse(corePart.exists())
        assertFalse(extraStage.exists())
        assertFalse(manifestPart.exists())
    }
}
