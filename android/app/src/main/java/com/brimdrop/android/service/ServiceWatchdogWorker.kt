package com.brimdrop.android.service

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Periodic 60-minute WorkManager watchdog (15-minute flex window) that detects if an aggressive
 * OEM background killer stopped [BrimdropForegroundService] and recovers connectivity cleanly
 * while batching into Android Doze maintenance windows.
 */
class ServiceWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val UNIQUE_WORK_NAME = "brimdrop_fgs_watchdog"
        const val INTERVAL_MINUTES = 60L
        const val FLEX_INTERVAL_MINUTES = 15L
        private const val TAG = "BrimdropSync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                INTERVAL_MINUTES,
                TimeUnit.MINUTES,
                FLEX_INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        if (!BrimdropForegroundService.isSyncWanted(applicationContext)) {
            return Result.success()
        }
        if (!BrimdropForegroundService.isRunning) {
            Log.i(TAG, "Watchdog detected stopped FGS while sync enabled; restarting BrimdropForegroundService")
            try {
                BrimdropForegroundService.startService(applicationContext)
            } catch (t: Throwable) {
                Log.w(TAG, "Watchdog could not start FGS from background: ${t.message}")
                return Result.retry()
            }
        }
        return Result.success()
    }
}
