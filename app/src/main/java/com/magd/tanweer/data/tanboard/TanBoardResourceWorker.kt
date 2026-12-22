package com.magd.tanweer.data.tanboard

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Sole persistent WorkManager download path for TanBoard resource packs.
 * - Uses a per-pack unique work name ([buildUniqueWorkName]) so unrelated packs never
 *   drop `CORE` via `KEEP` and cancelling/failing one pack never cascade-cancels others.
 * - Concurrent disk/staging safety is enforced globally in-process by
 *   [TanBoardResourceManager.GLOBAL_OP_LOCK] (cancellable while waiting).
 * - Preserves `KEEP`, `REPLACE`, `APPEND`, and `APPEND_OR_REPLACE` faithfully.
 * - Tags every request with both [TAG_TANBOARD_RESOURCE] and a per-pack tag so
 *   [cancelAll] stops everything and [cancelPack]/[pausePack] target one pack accurately.
 * - Distinguishes [EnqueueResult.Enqueued], [EnqueueResult.AlreadyScheduled],
 *   [EnqueueResult.Ignored], and [EnqueueResult.Failed] honestly.
 * - Exposes [hasActiveWork], [getActivePackIds], and [awaitAllStopped] so cache cleanup
 *   never deletes active staging or `.part` files.
 */
class TanBoardResourceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    /**
     * Explicit result of attempting to schedule a TanBoard resource pack download.
     */
    sealed class EnqueueResult {
        data class Enqueued(
            val uniqueWorkName: String,
            val packId: String,
            val workRequestId: String
        ) : EnqueueResult()

        data class AlreadyScheduled(
            val uniqueWorkName: String,
            val packId: String,
            val existingState: WorkInfo.State
        ) : EnqueueResult()

        data class Ignored(
            val uniqueWorkName: String,
            val packId: String,
            val reason: String
        ) : EnqueueResult()

        data class Failed(
            val uniqueWorkName: String,
            val packId: String,
            val error: Throwable
        ) : EnqueueResult()
    }

    override suspend fun doWork(): Result {
        val manager = TanBoardResourceManager(applicationContext)
        val packFilter = inputData.getString(KEY_PACK_ID)?.takeIf { it.isNotBlank() && it != "all" }
        val allowCellular = inputData.getBoolean(KEY_ALLOW_CELLULAR, false)
        val prefs = manager.readPrefsInternal()
        val lastProgressPushMs = AtomicLong(0L)

        val result = manager.downloadPackBlocking(
            packIdFilter = packFilter,
            allowCellularThisTime = allowCellular && prefs.cellularConsentGranted,
            onProgressUpdate = { progress ->
                val now = System.currentTimeMillis()
                val shouldPush = progress.status != TanBoardDownloadStatus.DOWNLOADING ||
                    now - lastProgressPushMs.get() >= PROGRESS_THROTTLE_MS ||
                    progress.completedFiles == progress.totalFiles
                if (shouldPush) {
                    lastProgressPushMs.set(now)
                    setProgressAsync(progressToData(progress))
                }
            }
        )

        val finalProgress = manager.progress.value
        val outputData = progressToData(finalProgress)
        return if (result.isSuccess) {
            Result.success(outputData)
        } else {
            when (finalProgress.status) {
                TanBoardDownloadStatus.WAITING_FOR_WIFI,
                TanBoardDownloadStatus.FAILED ->
                    if (runAttemptCount < MAX_WORKER_RETRIES) Result.retry() else Result.failure(outputData)
                TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED,
                TanBoardDownloadStatus.CANCELLED,
                TanBoardDownloadStatus.PAUSED -> Result.failure(outputData)
                else -> Result.failure(outputData)
            }
        }
    }

    companion object {
        const val TAG_TANBOARD_RESOURCE = "tanboard_resource_download"
        const val KEY_PACK_ID = "pack_id"
        const val KEY_ALLOW_CELLULAR = "allow_cellular"

        const val KEY_PROGRESS_STATUS = "progress_status"
        const val KEY_PROGRESS_PACK_ID = "progress_pack_id"
        const val KEY_PROGRESS_VERSION = "progress_version"
        const val KEY_PROGRESS_DOWNLOADED_BYTES = "progress_downloaded_bytes"
        const val KEY_PROGRESS_TOTAL_BYTES = "progress_total_bytes"
        const val KEY_PROGRESS_COMPLETED_FILES = "progress_completed_files"
        const val KEY_PROGRESS_TOTAL_FILES = "progress_total_files"
        const val KEY_PROGRESS_CURRENT_FILE = "progress_current_file"
        const val KEY_PROGRESS_ERROR = "progress_error"

        private const val WORK_NAME_PREFIX = "tanboard_resource_sync_"
        private const val PACK_TAG_PREFIX = "tanboard_pack_"
        private const val MAX_WORKER_RETRIES = 3
        private const val PROGRESS_THROTTLE_MS = 250L

        fun buildUniqueWorkName(packId: String?): String =
            WORK_NAME_PREFIX + normalizePackKey(packId)

        fun buildPackTag(packId: String?): String =
            PACK_TAG_PREFIX + normalizePackKey(packId)

        private fun normalizePackKey(packId: String?): String =
            packId?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "all" } ?: "all"

        fun progressToData(progress: TanBoardDownloadProgress): Data =
            Data.Builder()
                .putString(KEY_PROGRESS_STATUS, progress.status.name)
                .putString(KEY_PROGRESS_PACK_ID, progress.activePackId.orEmpty().ifBlank { "all" })
                .putString(KEY_PROGRESS_VERSION, progress.targetVersion.orEmpty())
                .putLong(KEY_PROGRESS_DOWNLOADED_BYTES, progress.downloadedBytes)
                .putLong(KEY_PROGRESS_TOTAL_BYTES, progress.totalBytes)
                .putInt(KEY_PROGRESS_COMPLETED_FILES, progress.completedFiles)
                .putInt(KEY_PROGRESS_TOTAL_FILES, progress.totalFiles)
                .putString(KEY_PROGRESS_CURRENT_FILE, progress.currentFile.orEmpty())
                .putString(KEY_PROGRESS_ERROR, progress.errorMessage.orEmpty())
                .build()

        fun workInfoToProgress(info: WorkInfo, pausedPackId: String? = null): TanBoardDownloadProgress {
            val data = when {
                info.progress.keyValueMap.isNotEmpty() -> info.progress
                info.outputData.keyValueMap.isNotEmpty() -> info.outputData
                else -> Data.EMPTY
            }
            val rawStatus = data.getString(KEY_PROGRESS_STATUS)
            val parsedStatus = rawStatus?.let {
                runCatching { TanBoardDownloadStatus.valueOf(it) }.getOrNull()
            }
            val packFromTag = info.tags
                .firstOrNull { it.startsWith(PACK_TAG_PREFIX) }
                ?.removePrefix(PACK_TAG_PREFIX)
            val packId = data.getString(KEY_PROGRESS_PACK_ID)?.takeIf { it.isNotBlank() }
                ?: packFromTag?.takeIf { it.isNotBlank() }
                ?: "all"

            val normalizedPaused = pausedPackId?.trim()?.lowercase(Locale.ROOT)
            val mappedStatus = when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> when {
                    parsedStatus == TanBoardDownloadStatus.WAITING_FOR_WIFI -> TanBoardDownloadStatus.WAITING_FOR_WIFI
                    info.runAttemptCount > 0 -> TanBoardDownloadStatus.RETRYING
                    else -> TanBoardDownloadStatus.QUEUED
                }
                WorkInfo.State.RUNNING -> parsedStatus ?: TanBoardDownloadStatus.CHECKING
                WorkInfo.State.SUCCEEDED -> TanBoardDownloadStatus.COMPLETED
                WorkInfo.State.CANCELLED ->
                    if (normalizedPaused != null && normalizedPaused == packId.lowercase(Locale.ROOT)) {
                        TanBoardDownloadStatus.PAUSED
                    } else {
                        TanBoardDownloadStatus.CANCELLED
                    }
                WorkInfo.State.FAILED -> parsedStatus ?: TanBoardDownloadStatus.FAILED
            }
            return TanBoardDownloadProgress(
                status = mappedStatus,
                activePackId = packId,
                targetVersion = data.getString(KEY_PROGRESS_VERSION)?.takeIf { it.isNotBlank() },
                downloadedBytes = data.getLong(KEY_PROGRESS_DOWNLOADED_BYTES, 0L),
                totalBytes = data.getLong(KEY_PROGRESS_TOTAL_BYTES, 0L),
                completedFiles = data.getInt(KEY_PROGRESS_COMPLETED_FILES, 0),
                totalFiles = data.getInt(KEY_PROGRESS_TOTAL_FILES, 0),
                currentFile = data.getString(KEY_PROGRESS_CURRENT_FILE)?.takeIf { it.isNotBlank() },
                errorMessage = data.getString(KEY_PROGRESS_ERROR)?.takeIf { it.isNotBlank() },
                retryCount = info.runAttemptCount
            )
        }

        fun observeAllWorkInfos(context: Context): Flow<List<WorkInfo>> =
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .getWorkInfosByTagFlow(TAG_TANBOARD_RESOURCE)
            }.getOrDefault(emptyFlow())

        /**
         * Returns the set of normalized pack IDs that currently have active WorkManager jobs
         * (`RUNNING`, `ENQUEUED`, or `BLOCKED`).
         */
        fun getActivePackIds(context: Context): Set<String> {
            val wm = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull()
                ?: return emptySet()
            val infos = runCatching { wm.getWorkInfosByTag(TAG_TANBOARD_RESOURCE).get() }
                .getOrDefault(emptyList())
            return infos
                .filter { isActiveState(it.state) }
                .mapNotNull { info ->
                    info.tags
                        .firstOrNull { it.startsWith(PACK_TAG_PREFIX) }
                        ?.removePrefix(PACK_TAG_PREFIX)
                        ?.trim()
                        ?.lowercase(Locale.ROOT)
                        ?.takeIf { it.isNotEmpty() }
                }
                .toSet()
        }

        /**
         * Returns true if any TanBoard resource download worker is currently `RUNNING`,
         * `ENQUEUED`, or `BLOCKED`.
         */
        fun hasActiveWork(context: Context): Boolean = getActivePackIds(context).isNotEmpty()

        private fun isActiveState(state: WorkInfo.State): Boolean =
            state == WorkInfo.State.RUNNING ||
                state == WorkInfo.State.ENQUEUED ||
                state == WorkInfo.State.BLOCKED

        /**
         * Enqueues a pack download under its own per-pack unique work name and returns
         * an honest [EnqueueResult] distinguishing newly enqueued work from already-scheduled,
         * ignored, or failed requests. Preserves all [ExistingWorkPolicy] values verbatim,
         * including [ExistingWorkPolicy.APPEND_OR_REPLACE].
         */
        fun enqueueDownloadOutcome(
            context: Context,
            packIdFilter: String? = null,
            wifiOnly: Boolean = true,
            cellularConsentGranted: Boolean = false,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
        ): EnqueueResult {
            val cleanPack = packIdFilter?.trim()?.lowercase(Locale.ROOT)?.takeIf {
                it.isNotEmpty() && it != "all" && it != TanBoardManifestParser.EXPECTED_PACK_ID
            }
            val normalizedPack = cleanPack ?: "all"
            val uniqueName = buildUniqueWorkName(cleanPack)
            return try {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (policy == ExistingWorkPolicy.KEEP) {
                    val existing = wm.getWorkInfosForUniqueWork(uniqueName).get()
                    val activeExisting = existing.firstOrNull { isActiveState(it.state) }
                    if (activeExisting != null) {
                        return EnqueueResult.AlreadyScheduled(
                            uniqueWorkName = uniqueName,
                            packId = normalizedPack,
                            existingState = activeExisting.state
                        )
                    }
                }

                val networkType = if (wifiOnly && !cellularConsentGranted) {
                    NetworkType.UNMETERED
                } else {
                    NetworkType.CONNECTED
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()

                val data = Data.Builder()
                    .putString(KEY_PACK_ID, cleanPack.orEmpty())
                    .putBoolean(KEY_ALLOW_CELLULAR, cellularConsentGranted)
                    .build()

                val packTag = buildPackTag(cleanPack)
                val request = OneTimeWorkRequestBuilder<TanBoardResourceWorker>()
                    .addTag(TAG_TANBOARD_RESOURCE)
                    .addTag(packTag)
                    .setConstraints(constraints)
                    .setInputData(data)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()

                wm.enqueueUniqueWork(uniqueName, policy, request)
                EnqueueResult.Enqueued(
                    uniqueWorkName = uniqueName,
                    packId = normalizedPack,
                    workRequestId = request.id.toString()
                )
            } catch (t: Throwable) {
                EnqueueResult.Failed(
                    uniqueWorkName = uniqueName,
                    packId = normalizedPack,
                    error = t
                )
            }
        }

        /**
         * Enqueues a pack download and returns [kotlin.Result] honestly without swallowing
         * WorkManager failures. Callers needing to distinguish `Enqueued` from `AlreadyScheduled`
         * should call [enqueueDownloadOutcome].
         */
        fun enqueueDownloadResult(
            context: Context,
            packIdFilter: String? = null,
            wifiOnly: Boolean = true,
            cellularConsentGranted: Boolean = false,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
        ): kotlin.Result<String> = when (
            val outcome = enqueueDownloadOutcome(
                context = context,
                packIdFilter = packIdFilter,
                wifiOnly = wifiOnly,
                cellularConsentGranted = cellularConsentGranted,
                policy = policy
            )
        ) {
            is EnqueueResult.Enqueued -> kotlin.Result.success(outcome.uniqueWorkName)
            is EnqueueResult.AlreadyScheduled -> kotlin.Result.success(outcome.uniqueWorkName)
            is EnqueueResult.Ignored -> kotlin.Result.failure(IllegalStateException(outcome.reason))
            is EnqueueResult.Failed -> kotlin.Result.failure(outcome.error)
        }

        fun enqueueDownload(
            context: Context,
            packIdFilter: String? = null,
            wifiOnly: Boolean = true,
            cellularConsentGranted: Boolean = false,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
        ): String = enqueueDownloadResult(
            context = context,
            packIdFilter = packIdFilter,
            wifiOnly = wifiOnly,
            cellularConsentGranted = cellularConsentGranted,
            policy = policy
        ).getOrDefault("")

        /**
         * Cancels ALL TanBoard resource downloads regardless of pack ID.
         */
        fun cancelAll(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelAllWorkByTag(TAG_TANBOARD_RESOURCE)
            }
        }

        fun cancelPack(context: Context, packId: String?) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                wm.cancelAllWorkByTag(buildPackTag(packId))
            }
        }

        /**
         * Honest pause: cancels only the targeted pack WorkManager job while preserving `.part` and
         * staging files in app-private storage so Resume continues via HTTP Range without affecting
         * other queued packs.
         */
        fun pausePack(context: Context, packId: String?) {
            cancelPack(context, packId)
        }

        /**
         * Cancels all TanBoard workers and waits until none remain RUNNING, ENQUEUED, or BLOCKED.
         * Callers should only delete active/installed files when this returns true.
         */
        suspend fun awaitAllStopped(context: Context, timeoutMs: Long = 10_000L): Boolean {
            cancelAll(context)
            return withTimeoutOrNull(timeoutMs) {
                val wm = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull()
                    ?: return@withTimeoutOrNull true
                while (true) {
                    val infos = runCatching { wm.getWorkInfosByTag(TAG_TANBOARD_RESOURCE).get() }.getOrDefault(emptyList())
                    val stillActive = infos.any { isActiveState(it.state) }
                    if (!stillActive) return@withTimeoutOrNull true
                    delay(150L)
                }
                @Suppress("UNREACHABLE_CODE")
                true
            } == true
        }

        /**
         * Auto-checks manifest and enqueues missing SHA-256-verified required files (`core`)
         * on `core`'s own unique work name so active optional packs (e.g. `backgrounds`)
         * never cause `KEEP` to silently drop `core`.
         */
        fun enqueueRequiredIfMissing(
            context: Context,
            resourceManager: TanBoardResourceManager
        ): EnqueueResult? {
            val missingRequired = resourceManager.getMissingRequiredFiles()
            if (missingRequired.isEmpty() && resourceManager.cachedManifest.value != null) {
                return null
            }
            val prefs = resourceManager.readPrefsInternal()
            return enqueueDownloadOutcome(
                context = context,
                packIdFilter = TanBoardPackId.CORE.id,
                wifiOnly = prefs.wifiOnly,
                cellularConsentGranted = prefs.cellularConsentGranted,
                policy = ExistingWorkPolicy.KEEP
            )
        }
    }
}
