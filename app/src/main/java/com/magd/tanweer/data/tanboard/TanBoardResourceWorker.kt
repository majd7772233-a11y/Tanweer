package com.magd.tanweer.data.tanboard

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Persistent WorkManager worker for downloading TanBoard resource packs.
 * Survives screen exit, app backgrounding, and process death while strictly
 * honoring the user's Wi-Fi-only default vs explicit cellular consent policy.
 */
class TanBoardResourceWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val manager = TanBoardResourceManager(applicationContext)
        val packFilter = inputData.getString(KEY_PACK_ID)?.takeIf { it.isNotBlank() }
        val allowCellular = inputData.getBoolean(KEY_ALLOW_CELLULAR, false)
        val prefs = manager.readPrefsInternal()

        val result = manager.downloadPackBlocking(
            packIdFilter = packFilter,
            allowCellularThisTime = allowCellular && prefs.cellularConsentGranted
        )
        return if (result.isSuccess) {
            Result.success()
        } else {
            val status = manager.progress.value.status
            when (status) {
                TanBoardDownloadStatus.WAITING_FOR_WIFI,
                TanBoardDownloadStatus.FAILED -> if (runAttemptCount < MAX_WORKER_RETRIES) Result.retry() else Result.failure()
                TanBoardDownloadStatus.CELLULAR_CONSENT_REQUIRED,
                TanBoardDownloadStatus.CANCELLED,
                TanBoardDownloadStatus.PAUSED -> Result.failure()
                else -> Result.failure()
            }
        }
    }

    companion object {
        const val KEY_PACK_ID = "pack_id"
        const val KEY_ALLOW_CELLULAR = "allow_cellular"
        private const val WORK_NAME_PREFIX = "tanboard_resource_sync_"
        private const val MAX_WORKER_RETRIES = 3

        fun buildUniqueWorkName(packId: String?): String =
            WORK_NAME_PREFIX + (packId?.trim()?.lowercase()?.ifBlank { "all" } ?: "all")

        fun enqueueDownload(
            context: Context,
            packIdFilter: String? = null,
            wifiOnly: Boolean = true,
            cellularConsentGranted: Boolean = false,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
        ): String {
            val networkType = if (wifiOnly && !cellularConsentGranted) {
                NetworkType.UNMETERED
            } else {
                NetworkType.CONNECTED
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build()

            val data = Data.Builder()
                .putString(KEY_PACK_ID, packIdFilter.orEmpty())
                .putBoolean(KEY_ALLOW_CELLULAR, cellularConsentGranted)
                .build()

            val request = OneTimeWorkRequestBuilder<TanBoardResourceWorker>()
                .setConstraints(constraints)
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            val uniqueName = buildUniqueWorkName(packIdFilter)
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(uniqueName, policy, request)
            }
            return uniqueName
        }

        fun cancelAll(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(buildUniqueWorkName("core"))
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(buildUniqueWorkName("all"))
            }
        }

        /**
         * Auto-checks manifest and enqueues missing required files (`assets/quran.json`, etc.)
         * under Wi-Fi-only default (or cellular when explicitly consented).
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
