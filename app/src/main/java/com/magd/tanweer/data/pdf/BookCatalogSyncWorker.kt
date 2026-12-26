package com.magd.tanweer.data.pdf

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.repository.SyncResult
import com.magd.tanweer.data.repository.TanweerRepository
import java.util.concurrent.TimeUnit

/**
 * Conditional background refresh of `catalog.v2.json`.
 * Uses ETag / Last-Modified / content hash checks so unchanged catalogs use minimal bandwidth
 * and never overwrite a valid snapshot on failure.
 */
class BookCatalogSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val db = TanweerDatabase.getInstance(applicationContext)
            val repo = TanweerRepository(db, appContext = applicationContext)
            when (val res = repo.syncBooks(gradeId = 0, forceRefresh = false)) {
                is SyncResult.Success -> Result.success()
                is SyncResult.Offline -> Result.retry()
                is SyncResult.Error -> {
                    Log.w(TAG, "Background catalog sync error: ${res.message}")
                    Result.retry()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Background catalog sync exception: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "BookCatalogSyncWorker"
        const val WORK_NAME = "tanweer_book_catalog_v2_sync"

        fun schedulePeriodicRefresh(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<BookCatalogSyncWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
