package com.brimdrop.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.brimdrop.android.MainActivity
import com.brimdrop.android.R
import com.brimdrop.android.BrimdropApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Persistent foreground service keeping Brimdrop's E2E encrypted QUIC session alive across Doze
 * and network transitions.
 *
 * - Uses `connectedDevice` FGS type for continuous companion connectivity.
 * - Elevates to `connectedDevice | dataSync` only during explicit user-initiated file/photo transfers.
 * - Handles Android 15 `onTimeout(startId, fgsType)` for `dataSync` 6-hour limit compliance.
 * - Polls incoming Mac companion actions (inline reply, dismiss, Find My Phone ring + Stop Ringing
 *   alert notification, safe OpenUrl, Media Remote, Media Pull) and publishes live phone telemetry.
 * - Emits structured `BrimdropSync` logcat markers parsed by `scripts/oem-overnight-harness.sh`.
 */
class BrimdropForegroundService : Service() {

    companion object {
        const val LOG_TAG = "BrimdropSync"
        const val CHANNEL_SYNC = "brimdrop_sync_channel"
        const val CHANNEL_TRANSFER = "brimdrop_transfer_channel"
        const val CHANNEL_RING = "brimdrop_ring_channel"
        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_ID_RING = 1002

        const val ACTION_START = "com.brimdrop.android.action.START_SYNC"
        const val ACTION_STOP = "com.brimdrop.android.action.STOP_SYNC"
        const val ACTION_START_TRANSFER = "com.brimdrop.android.action.START_TRANSFER"
        const val ACTION_FINISH_TRANSFER = "com.brimdrop.android.action.FINISH_TRANSFER"
        const val ACTION_TRIGGER_RECONNECT = "com.brimdrop.android.action.TRIGGER_RECONNECT"
        const val ACTION_STOP_RINGING = "com.brimdrop.android.action.STOP_RINGING"
        const val EXTRA_TRANSFER_LABEL = "extra_transfer_label"

        private const val EVENT_POLL_INTERVAL_MS = 1_000L
        private const val TELEMETRY_INTERVAL_MS = 60_000L
        private const val PREFS_NAME = "brimdrop_service_prefs"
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
            val ringChannel = NotificationChannel(
                CHANNEL_RING,
                context.getString(R.string.ring_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.ring_channel_description)
                setShowBadge(true)
            }
            nm.createNotificationChannel(syncChannel)
            nm.createNotificationChannel(transferChannel)
            nm.createNotificationChannel(ringChannel)
        }

        fun startService(context: Context) {
            setSyncWanted(context, true)
            val intent = Intent(context, BrimdropForegroundService::class.java).setAction(ACTION_START)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { err ->
                Log.w(LOG_TAG, "Unable to start foreground service: ${err.message}")
            }
        }

        fun stopService(context: Context) {
            setSyncWanted(context, false)
            val intent = Intent(context, BrimdropForegroundService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun notifyTransferActive(context: Context, label: String) {
            val intent = Intent(context, BrimdropForegroundService::class.java)
                .setAction(ACTION_START_TRANSFER)
                .putExtra(EXTRA_TRANSFER_LABEL, label)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { err ->
                Log.w(LOG_TAG, "Unable to promote transfer foreground service: ${err.message}")
            }
        }

        fun notifyTransferFinished(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, BrimdropForegroundService::class.java)
                .setAction(ACTION_FINISH_TRANSFER)
            runCatching { context.startService(intent) }
        }

        fun showRingAlertNotification(context: Context, durationSecs: Int) {
            ensureChannels(context)
            val stopIntent = PendingIntent.getService(
                context,
                202,
                Intent(context, BrimdropForegroundService::class.java).setAction(ACTION_STOP_RINGING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val openIntent = PendingIntent.getActivity(
                context,
                203,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_RING)
                .setSmallIcon(R.drawable.ic_stat_brimdrop)
                .setContentTitle("Find My Phone Active")
                .setContentText("Ringing from your paired Mac (${durationSecs}s). Tap Stop Ringing to silence.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setContentIntent(openIntent)
                .addAction(0, "Stop Ringing", stopIntent)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIFICATION_ID_RING, notification)
        }

        fun dismissRingAlertNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID_RING)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    private var batteryReceiverRegistered = false
    private var eventLoopJob: Job? = null
    @Volatile
    private var lastReportedBatteryPct: Int = -1
    @Volatile
    private var lastReportedCharging: Boolean? = null
    @Volatile
    private var activeTransferLabel: String? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else return
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            if (pct != lastReportedBatteryPct || charging != lastReportedCharging) {
                lastReportedBatteryPct = pct
                lastReportedCharging = charging
                val app = application as? BrimdropApplication ?: return
                scope.launch {
                    app.repository.publishPhoneTelemetry(applicationContext)
                }
            }
        }
    }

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
            ACTION_STOP_RINGING -> {
                (application as? BrimdropApplication)?.repository?.stopRinging(applicationContext)
                    ?: run {
                        PhoneActionsExecutor.stopRinging()
                        dismissRingAlertNotification(applicationContext)
                    }
                if (!isRunning) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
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
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            } catch (t: Throwable) {
                Log.w(LOG_TAG, "Error demoting foreground on timeout: ${t.message}")
            }
        }
        isRunning = false
        (application as? BrimdropApplication)?.repository?.markServiceRunning(false)
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        eventLoopJob?.cancel()
        eventLoopJob = null
        unregisterNetworkCallback()
        unregisterBatteryReceiver()
        isRunning = false
        (application as? BrimdropApplication)?.repository?.markServiceRunning(false)
        scope.cancel()
        super.onDestroy()
    }

    private fun startEngineAndObservers() {
        isRunning = true
        registerNetworkCallback()
        registerBatteryReceiver()
        ServiceWatchdogWorker.schedule(this)

        val app = application as? BrimdropApplication ?: return
        app.repository.markServiceRunning(true)
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "BRIMDROP_RECONNECT_START trigger=service_start")
            app.repository.startEngine()
            val selectedId = app.repository.uiState.value.selectedDeviceId
            if (selectedId != null) {
                app.repository.connectDevice(selectedId)
            }
            val status = app.repository.uiState.value.connectionStatus
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = status.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "BRIMDROP_RECONNECT_OK ms=$elapsedMs BRIMDROP_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            app.repository.publishPhoneTelemetry(applicationContext)
            if (selectedId != null) {
                app.recentMediaScanner.scanAndPublish(selectedId)
            }
            updateStatusNotification()
            startEventAndTelemetryLoop(app)
        }
    }

    private fun startEventAndTelemetryLoop(app: BrimdropApplication) {
        if (eventLoopJob?.isActive == true) return
        eventLoopJob = scope.launch {
            var lastTelemetryElapsed = SystemClock.elapsedRealtime()
            while (isActive && isRunning) {
                try {
                    val events = app.repository.pollEvents()
                    if (events.isNotEmpty()) {
                        app.repository.handleIncomingMacActionEvents(
                            context = applicationContext,
                            events = events,
                            recentMediaScanner = app.recentMediaScanner,
                        )
                        updateStatusNotification()
                    }
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (nowElapsed - lastTelemetryElapsed >= TELEMETRY_INTERVAL_MS) {
                        lastTelemetryElapsed = nowElapsed
                        app.repository.publishPhoneTelemetry(applicationContext)
                        val selectedId = app.repository.uiState.value.selectedDeviceId
                        if (selectedId != null) {
                            app.recentMediaScanner.scanAndPublish(selectedId)
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(LOG_TAG, "Event/telemetry loop iteration error: ${t.message}")
                }
                delay(EVENT_POLL_INTERVAL_MS)
            }
        }
    }

    private fun triggerNetworkReconnect(trigger: String) {
        val app = application as? BrimdropApplication ?: return
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "BRIMDROP_RECONNECT_START trigger=$trigger")
            val result = app.repository.notifyNetworkChanged()
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = result.getOrNull()?.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "BRIMDROP_RECONNECT_OK ms=$elapsedMs BRIMDROP_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            app.repository.publishPhoneTelemetry(applicationContext)
            updateStatusNotification()
        }
    }

    private fun stopAndShutdown() {
        setSyncWanted(this, false)
        ServiceWatchdogWorker.cancel(this)
        eventLoopJob?.cancel()
        eventLoopJob = null
        unregisterNetworkCallback()
        unregisterBatteryReceiver()
        activeTransferLabel = null
        isRunning = false
        val app = application as? BrimdropApplication
        app?.repository?.stopRinging(applicationContext)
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
        } catch (t: Throwable) {
            Log.e(LOG_TAG, "Foreground service start failed: ${t.message}")
            isRunning = false
            stopSelf()
        }
    }

    private fun updateStatusNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildStatusNotification())
    }

    private fun buildStatusNotification(): Notification {
        val app = application as? BrimdropApplication
        val state = app?.repository?.uiState?.value
        val activeRoute = state?.connectionStatus?.activeRouteKind?.name?.replace('_', ' ') ?: "Waiting for Mac"
        val deviceName = state?.pairedDevices
            ?.firstOrNull { it.deviceId == state.selectedDeviceId }
            ?.deviceName ?: "No paired Mac"

        val transfer = activeTransferLabel
        val title = if (transfer != null) {
            "Brimdrop Transfer — $transfer"
        } else {
            "Brimdrop Companion Active"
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
            Intent(this, BrimdropForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = if (transfer != null) CHANNEL_TRANSFER else CHANNEL_SYNC
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_brimdrop)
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

    private fun registerBatteryReceiver() {
        if (batteryReceiverRegistered) return
        try {
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batteryReceiverRegistered = true
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Unable to register battery receiver: ${t.message}")
        }
    }

    private fun unregisterBatteryReceiver() {
        if (!batteryReceiverRegistered) return
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Throwable) {
        } finally {
            batteryReceiverRegistered = false
        }
    }
}
