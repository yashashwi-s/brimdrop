package com.wayspan.android.service

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Periodic 15-minute WorkManager watchdog that detects if an aggressive OEM background killer
 * (Xiaomi HyperOS, ColorOS/OxygenOS, Samsung One UI) stopped [WayspanForegroundService] and
 * recovers connectivity cleanly.
 */
class ServiceWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val UNIQUE_WORK_NAME = "wayspan_fgs_watchdog"
        const val INTERVAL_MINUTES = 15L
        private const val TAG = "WayspanSync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        if (!WayspanForegroundService.isSyncWanted(applicationContext)) {
            return Result.success()
        }
        if (!WayspanForegroundService.isRunning) {
            Log.i(TAG, "Watchdog detected stopped FGS while sync enabled; restarting WayspanForegroundService")
            try {
                WayspanForegroundService.startService(applicationContext)
            } catch (t: Throwable) {
                Log.w(TAG, "Watchdog could not start FGS from background: ${t.message}")
                return Result.retry()
            }
        }
        return Result.success()
    }
}
