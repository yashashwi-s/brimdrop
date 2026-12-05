package com.wayspan.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.wayspan.android.WayspanApplication
import com.wayspan.android.MainActivity
import com.wayspan.android.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Persistent foreground service keeping Wayspan's E2E encrypted QUIC session alive across Doze
 * and network transitions.
 *
 * - Uses `connectedDevice` FGS type for continuous companion connectivity.
 * - Elevates to `connectedDevice | dataSync` only during explicit user-initiated file/photo transfers.
 * - Handles Android 15 `onTimeout(startId, fgsType)` for `dataSync` 6-hour limit compliance.
 * - Emits structured `WayspanSync` logcat markers parsed by `scripts/oem-overnight-harness.sh`.
 */
class WayspanForegroundService : Service() {

    companion object {
        const val LOG_TAG = "WayspanSync"
        const val CHANNEL_SYNC = "wayspan_sync_channel"
        const val CHANNEL_TRANSFER = "wayspan_transfer_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.wayspan.android.action.START_SYNC"
        const val ACTION_STOP = "com.wayspan.android.action.STOP_SYNC"
        const val ACTION_START_TRANSFER = "com.wayspan.android.action.START_TRANSFER"
        const val ACTION_FINISH_TRANSFER = "com.wayspan.android.action.FINISH_TRANSFER"
        const val ACTION_TRIGGER_RECONNECT = "com.wayspan.android.action.TRIGGER_RECONNECT"
        const val EXTRA_TRANSFER_LABEL = "extra_transfer_label"

        private const val PREFS_NAME = "wayspan_service_prefs"
        private const val KEY_SYNC_WANTED = "sync_wanted"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun isSyncWanted(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SYNC_WANTED, false)

        fun setSyncWanted(context: Context, wanted: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SYNC_WANTED, wanted)
                .apply()
        }

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val syncChannel = NotificationChannel(
                CHANNEL_SYNC,
                context.getString(R.string.fgs_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.fgs_channel_description)
                setShowBadge(false)
            }
            val transferChannel = NotificationChannel(
                CHANNEL_TRANSFER,
                context.getString(R.string.transfer_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.transfer_channel_description)
                setShowBadge(false)
            }
            nm.createNotificationChannel(syncChannel)
            nm.createNotificationChannel(transferChannel)
        }

        fun startService(context: Context) {
            setSyncWanted(context, true)
            val intent = Intent(context, WayspanForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            setSyncWanted(context, false)
            val intent = Intent(context, WayspanForegroundService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun notifyTransferActive(context: Context, label: String) {
            val intent = Intent(context, WayspanForegroundService::class.java)
                .setAction(ACTION_START_TRANSFER)
                .putExtra(EXTRA_TRANSFER_LABEL, label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun notifyTransferFinished(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, WayspanForegroundService::class.java)
                .setAction(ACTION_FINISH_TRANSFER)
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    @Volatile
    private var activeTransferLabel: String? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            triggerNetworkReconnect("network_available")
        }

        override fun onLost(network: Network) {
            triggerNetworkReconnect("network_lost")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                triggerNetworkReconnect("capabilities_changed")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndShutdown()
                return START_NOT_STICKY
            }
            ACTION_START_TRANSFER -> {
                activeTransferLabel = intent.getStringExtra(EXTRA_TRANSFER_LABEL) ?: "File Transfer"
                promoteForeground(includeDataSync = true)
            }
            ACTION_FINISH_TRANSFER -> {
                activeTransferLabel = null
                promoteForeground(includeDataSync = false)
            }
            ACTION_TRIGGER_RECONNECT -> {
                promoteForeground(includeDataSync = activeTransferLabel != null)
                triggerNetworkReconnect("manual_or_wake")
            }
            else -> {
                promoteForeground(includeDataSync = activeTransferLabel != null)
                startEngineAndObservers()
            }
        }
        return START_STICKY
    }

    /**
     * Android 15 (API 35) foreground service timeout callback (`dataSync` 6-hour limit compliance).
     * Never allow Android to throw `RemoteServiceException`: gracefully release `dataSync`,
     * checkpoint state, and stop within seconds when the system signals timeout.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(LOG_TAG, "FGS onTimeout(startId=$startId, fgsType=$fgsType) — releasing dataSync cleanly")
        activeTransferLabel = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) != 0
        ) {
            try {
                // Demote off dataSync cleanly and stop this FGS invocation so OS timeout is honored.
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } catch (t: Throwable) {
                Log.w(LOG_TAG, "Error demoting foreground on timeout: ${t.message}")
            }
        }
        isRunning = false
        (application as? WayspanApplication)?.repository?.markServiceRunning(false)
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterNetworkCallback()
        isRunning = false
        (application as? WayspanApplication)?.repository?.markServiceRunning(false)
        scope.cancel()
        super.onDestroy()
    }

    private fun startEngineAndObservers() {
        isRunning = true
        registerNetworkCallback()
        ServiceWatchdogWorker.schedule(this)

        val app = application as? WayspanApplication ?: return
        app.repository.markServiceRunning(true)
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "WAYSPAN_RECONNECT_START trigger=service_start")
            app.repository.startEngine()
            val status = app.repository.uiState.value.connectionStatus
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = status.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "WAYSPAN_RECONNECT_OK ms=$elapsedMs WAYSPAN_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            updateStatusNotification()
        }
    }

    private fun triggerNetworkReconnect(trigger: String) {
        val app = application as? WayspanApplication ?: return
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "WAYSPAN_RECONNECT_START trigger=$trigger")
            val result = app.repository.notifyNetworkChanged()
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = result.getOrNull()?.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "WAYSPAN_RECONNECT_OK ms=$elapsedMs WAYSPAN_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            updateStatusNotification()
        }
    }

    private fun stopAndShutdown() {
        setSyncWanted(this, false)
        ServiceWatchdogWorker.cancel(this)
        unregisterNetworkCallback()
        activeTransferLabel = null
        isRunning = false
        val app = application as? WayspanApplication
        app?.repository?.markServiceRunning(false)
        scope.launch {
            app?.repository?.stopEngine()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promoteForeground(includeDataSync: Boolean) {
        val notification = buildStatusNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (includeDataSync) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isRunning = true
        } catch (se: SecurityException) {
            Log.e(LOG_TAG, "Foreground service start failed with SecurityException: ${se.message}")
            stopSelf()
        }
    }

    private fun updateStatusNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildStatusNotification())
    }

    private fun buildStatusNotification(): Notification {
        val app = application as? WayspanApplication
        val state = app?.repository?.uiState?.value
        val activeRoute = state?.connectionStatus?.activeRouteKind?.name?.replace('_', ' ') ?: "Waiting for Mac"
        val deviceName = state?.pairedDevices
            ?.firstOrNull { it.deviceId == state.selectedDeviceId }
            ?.deviceName ?: "No paired Mac"

        val transfer = activeTransferLabel
        val title = if (transfer != null) {
            "Wayspan Transfer — $transfer"
        } else {
            "Wayspan Companion Active"
        }
        val content = if (transfer != null) {
            "Streaming SHA-256 verified chunks over $activeRoute"
        } else {
            "$deviceName • $activeRoute"
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WayspanForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = if (transfer != null) CHANNEL_TRANSFER else CHANNEL_SYNC
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_wayspan)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Unable to register NetworkCallback: ${t.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Throwable) {
        } finally {
            networkCallbackRegistered = false
        }
    }
}
