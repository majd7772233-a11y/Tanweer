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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Sole persistent WorkManager download path for TanBoard resource packs.
 * - Tags every request with [TAG_TANBOARD_RESOURCE] so [cancelAll] cancels ALL packs.
 * - Emits live progress via [setProgress] and final details in output [Data].
 * - Implements honest pause/resume by cancelling unique work while keeping `.part`/staging
 *   files intact so resuming re-enqueues with HTTP Range continuation.
 */
class TanBoardResourceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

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
        private const val MAX_WORKER_RETRIES = 3
        private const val PROGRESS_THROTTLE_MS = 250L

        fun buildUniqueWorkName(packId: String?): String =
            WORK_NAME_PREFIX + (packId?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "all" } ?: "all")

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

        fun workInfoToProgress(info: WorkInfo): TanBoardDownloadProgress? {
            val data = when {
                info.progress.keyValueMap.isNotEmpty() -> info.progress
                info.outputData.keyValueMap.isNotEmpty() -> info.outputData
                else -> Data.EMPTY
            }
            val rawStatus = data.getString(KEY_PROGRESS_STATUS)
            val parsedStatus = rawStatus?.let {
                runCatching { TanBoardDownloadStatus.valueOf(it) }.getOrNull()
            }
            val mappedStatus = when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                    if (parsedStatus == TanBoardDownloadStatus.WAITING_FOR_WIFI) parsedStatus
                    else TanBoardDownloadStatus.WAITING_FOR_WIFI
                WorkInfo.State.RUNNING -> parsedStatus ?: TanBoardDownloadStatus.CHECKING
                WorkInfo.State.SUCCEEDED -> TanBoardDownloadStatus.COMPLETED
                WorkInfo.State.CANCELLED -> TanBoardDownloadStatus.CANCELLED
                WorkInfo.State.FAILED -> parsedStatus ?: TanBoardDownloadStatus.FAILED
            }
            val packId = data.getString(KEY_PROGRESS_PACK_ID)?.takeIf { it.isNotBlank() } ?: "all"
            return TanBoardDownloadProgress(
                status = mappedStatus,
                activePackId = packId,
                targetVersion = data.getString(KEY_PROGRESS_VERSION)?.takeIf { it.isNotBlank() },
                downloadedBytes = data.getLong(KEY_PROGRESS_DOWNLOADED_BYTES, 0L),
                totalBytes = data.getLong(KEY_PROGRESS_TOTAL_BYTES, 0L),
                completedFiles = data.getInt(KEY_PROGRESS_COMPLETED_FILES, 0),
                totalFiles = data.getInt(KEY_PROGRESS_TOTAL_FILES, 0),
                currentFile = data.getString(KEY_PROGRESS_CURRENT_FILE)?.takeIf { it.isNotBlank() },
                errorMessage = data.getString(KEY_PROGRESS_ERROR)?.takeIf { it.isNotBlank() }
            )
        }

        fun observeAllWorkInfos(context: Context): Flow<List<WorkInfo>> =
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .getWorkInfosByTagFlow(TAG_TANBOARD_RESOURCE)
            }.getOrDefault(emptyFlow())

        fun enqueueDownload(
            context: Context,
            packIdFilter: String? = null,
            wifiOnly: Boolean = true,
            cellularConsentGranted: Boolean = false,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
        ): String {
            val cleanPack = packIdFilter?.trim()?.lowercase(Locale.ROOT)?.takeIf {
                it.isNotEmpty() && it != "all" && it != TanBoardManifestParser.EXPECTED_PACK_ID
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

            val request = OneTimeWorkRequestBuilder<TanBoardResourceWorker>()
                .addTag(TAG_TANBOARD_RESOURCE)
                .setConstraints(constraints)
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            val uniqueName = buildUniqueWorkName(cleanPack)
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(uniqueName, policy, request)
            }
            return uniqueName
        }

        /**
         * Cancels ALL TanBoard resource downloads regardless of pack ID (core, backgrounds,
         * stickers, games, rooms, tutorial-media, templates, other, or all).
         */
        fun cancelAll(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelAllWorkByTag(TAG_TANBOARD_RESOURCE)
            }
        }

        fun cancelPack(context: Context, packId: String?) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(buildUniqueWorkName(packId))
            }
        }

        /**
         * Honest pause: cancels the active WorkManager job while preserving `.part` and
         * staging files in app-private storage so Resume continues via HTTP Range.
         */
        fun pausePack(context: Context, packId: String?) {
            cancelPack(context, packId)
        }

        /**
         * Auto-checks manifest and enqueues missing SHA-256-verified required files
         * (`assets/quran.json`, etc.) under Wi-Fi-only default (or cellular when consented).
         */
        fun enqueueRequiredIfMissing(
            context: Context,
            resourceManager: TanBoardResourceManager
        ): String? {
            val missingRequired = resourceManager.getMissingRequiredFiles()
            if (missingRequired.isEmpty() && resourceManager.cachedManifest.value != null) {
                return null
            }
            val prefs = resourceManager.readPrefsInternal()
            return enqueueDownload(
                context = context,
                packIdFilter = TanBoardPackId.CORE.id,
                wifiOnly = prefs.wifiOnly,
                cellularConsentGranted = prefs.cellularConsentGranted,
                policy = ExistingWorkPolicy.KEEP
            )
        }
    }
}
