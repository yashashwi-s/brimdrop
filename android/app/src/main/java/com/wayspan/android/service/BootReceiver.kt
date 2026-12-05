package com.wayspan.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Restores [ServiceWatchdogWorker] and [WayspanForegroundService] after device reboot or app
 * upgrade if the user had companion sync enabled.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "WayspanSync"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        if (!WayspanForegroundService.isSyncWanted(context)) {
            return
        }
        Log.i(TAG, "BootReceiver ($action): scheduling watchdog and restarting sync service")
        ServiceWatchdogWorker.schedule(context)
        try {
            WayspanForegroundService.startService(context)
        } catch (t: Throwable) {
            Log.w(TAG, "Deferred FGS restart after boot (will retry via watchdog): ${t.message}")
        }
    }
}
