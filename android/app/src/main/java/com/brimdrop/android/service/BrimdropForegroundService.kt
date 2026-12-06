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
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.brimdrop.android.BrimdropApplication
import com.brimdrop.android.MainActivity
import com.brimdrop.android.R
import com.brimdrop.android.bridge.IncomingFileOfferItem
import com.brimdrop.android.bridge.TransferPhase
import com.brimdrop.android.transfer.ReceivedFileExporter
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.brimdrop_ffi.FfiConnectionState
import uniffi.brimdrop_ffi.FfiEventKind
import uniffi.brimdrop_ffi.FfiRouteKind

/**
 * Low-power persistent foreground service keeping Brimdrop's E2E encrypted QUIC session alive
 * with zero busy polling:
 *
 * - Blocks in Rust's kernel Condvar via `waitForEvents(30_000L)` (0% CPU idle, <1ms wakeup).
 * - Uses `registerDefaultNetworkCallback` with `(networkHandle, transportMask)` tracking +
 *   1500ms debounce so Wi-Fi RSSI / 5G signal changes never trigger reconnect storms.
 * - Auto-reconnects on `PEER_DISCONNECTED` or network recovery with exponential backoff
 *   (`2s -> 5s -> 10s -> 30s -> 60s`), paused automatically during screen-off idle mode.
 * - Enters core low-power idle mode 2 minutes after `ACTION_SCREEN_OFF` when no transfer/ring
 *   is active, and exits immediately on `ACTION_SCREEN_ON`.
 * - Coalesces and throttles FGS notification updates to >= 1000ms during transfers.
 */
class BrimdropForegroundService : Service() {

    companion object {
        const val LOG_TAG = "BrimdropSync"
        const val CHANNEL_SYNC = "brimdrop_sync_channel"
        const val CHANNEL_TRANSFER = "brimdrop_transfer_channel"
        const val CHANNEL_RING = "brimdrop_ring_channel"
        const val CHANNEL_OFFERS = "brimdrop_offers_v2"
        private const val LEGACY_CHANNEL_OFFERS = "brimdrop_offers_channel"
        const val CHANNEL_RECEIVED = "brimdrop_received_channel"

        const val NOTIFICATION_ID = 1001
        const val NOTIFICATION_ID_RING = 1002
        private const val NOTIFICATION_ID_OFFER_BASE = 2000
        private const val NOTIFICATION_ID_RECEIVED_BASE = 3000

        const val ACTION_START = "com.brimdrop.android.action.START_SYNC"
        const val ACTION_STOP = "com.brimdrop.android.action.STOP_SYNC"
        const val ACTION_START_TRANSFER = "com.brimdrop.android.action.START_TRANSFER"
        const val ACTION_FINISH_TRANSFER = "com.brimdrop.android.action.FINISH_TRANSFER"
        const val ACTION_TRIGGER_RECONNECT = "com.brimdrop.android.action.TRIGGER_RECONNECT"
        const val ACTION_STOP_RINGING = "com.brimdrop.android.action.STOP_RINGING"
        const val EXTRA_TRANSFER_LABEL = "extra_transfer_label"

        private const val WAIT_EVENTS_TIMEOUT_MS = 30_000L
        private const val NETWORK_DEBOUNCE_MS = 1_500L
        private const val BATTERY_MIN_DELTA_PCT = 5
        private const val BATTERY_MIN_INTERVAL_MS = 5 * 60_000L
        private const val SCREEN_OFF_IDLE_DELAY_MS = 2 * 60_000L
        private const val NOTIFICATION_TRANSFER_THROTTLE_MS = 1_000L
        private const val CLIPBOARD_NOTIF_HIGHLIGHT_MS = 15_000L
        private val RECONNECT_BACKOFF_MS = longArrayOf(2_000L, 5_000L, 10_000L, 30_000L, 60_000L)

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
            val offersChannel = NotificationChannel(
                CHANNEL_OFFERS,
                context.getString(R.string.offers_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.offers_channel_description)
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = longArrayOf(0L, 180L, 90L, 180L)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val receivedChannel = NotificationChannel(
                CHANNEL_RECEIVED,
                context.getString(R.string.received_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.received_channel_description)
                setShowBadge(true)
            }
            // Retire v1.0.5 channel ID so upgrading devices pick up heads-up vibration + public lockscreen visibility.
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_OFFERS) }
            nm.createNotificationChannel(syncChannel)
            nm.createNotificationChannel(transferChannel)
            nm.createNotificationChannel(ringChannel)
            nm.createNotificationChannel(offersChannel)
            nm.createNotificationChannel(receivedChannel)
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

        fun showIncomingFileOfferNotification(context: Context, offer: IncomingFileOfferItem) {
            ensureChannels(context)
            val notifId = offerNotificationId(offer.transferId)
            val acceptIntent = PendingIntent.getBroadcast(
                context,
                notifId * 2,
                Intent(context, FileOfferActionReceiver::class.java)
                    .setAction(FileOfferActionReceiver.ACTION_ACCEPT)
                    .putExtra(FileOfferActionReceiver.EXTRA_TRANSFER_ID, offer.transferId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val declineIntent = PendingIntent.getBroadcast(
                context,
                notifId * 2 + 1,
                Intent(context, FileOfferActionReceiver::class.java)
                    .setAction(FileOfferActionReceiver.ACTION_DECLINE)
                    .putExtra(FileOfferActionReceiver.EXTRA_TRANSFER_ID, offer.transferId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val openIntent = PendingIntent.getActivity(
                context,
                notifId,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val sizeText = Formatter.formatShortFileSize(context, offer.fileSize)
            val saveFolderLabel = ReceivedFileExporter.getCustomSaveFolderLabel(context)
            val remainingMs = (offer.expiresAtMs - System.currentTimeMillis()).coerceIn(5_000L, 300_000L)
            val notification = NotificationCompat.Builder(context, CHANNEL_OFFERS)
                .setSmallIcon(R.drawable.ic_stat_brimdrop)
                .setContentTitle("${offer.senderName} wants to send a file")
                .setContentText("${offer.fileName} ($sizeText)")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "${offer.fileName} ($sizeText)\nSaves to $saveFolderLabel · Respond before timer expires",
                    ),
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setWhen(offer.expiresAtMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(remainingMs)
                .setContentIntent(openIntent)
                .addAction(0, "Accept", acceptIntent)
                .addAction(0, "Decline", declineIntent)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(notifId, notification)
        }

        fun dismissIncomingFileOfferNotification(context: Context, transferId: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(offerNotificationId(transferId))
        }

        fun showFileReceivedNotification(
            context: Context,
            transferId: String,
            fileName: String,
            uriString: String?,
            fallbackPath: String?,
            relativePath: String? = null,
        ) {
            ensureChannels(context)
            val notifId = NOTIFICATION_ID_RECEIVED_BASE + (transferId.hashCode() and 0x3FF)
            val openFileIntent = ReceivedFileExporter.buildOpenIntent(
                context = context,
                uriString = uriString,
                fallbackPath = fallbackPath,
                fileName = fileName,
            ) ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val openPending = PendingIntent.getActivity(
                context,
                notifId,
                openFileIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val baseLabel = ReceivedFileExporter.getCustomSaveFolderLabel(context)
            val subdirs = ReceivedFileExporter.sanitizeRelativeSubdirs(relativePath)
            val saveDest = if (subdirs.isEmpty()) baseLabel else "$baseLabel/${subdirs.joinToString("/")}"
            val notification = NotificationCompat.Builder(context, CHANNEL_RECEIVED)
                .setSmallIcon(R.drawable.ic_stat_brimdrop)
                .setContentTitle("Received $fileName")
                .setContentText("Saved to $saveDest · Tap to open")
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .addAction(0, "Open", openPending)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(notifId, notification)
        }

        private fun offerNotificationId(transferId: String): Int =
            NOTIFICATION_ID_OFFER_BASE + (transferId.hashCode() and 0x3FF)
    }

    private data class NotificationKey(
        val title: String,
        val content: String,
        val percent: Int?,
        val indeterminate: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    private var batteryReceiverRegistered = false
    private var screenReceiverRegistered = false

    private var eventLoopJob: Job? = null
    private var networkReconnectDebounceJob: Job? = null
    private var reconnectJob: Job? = null
    private var idleTimerJob: Job? = null
    private var clipboardNotifResetJob: Job? = null

    @Volatile
    private var lastNetworkHandle: Long = -1L
    @Volatile
    private var lastTransportMask: Int = 0
    @Volatile
    private var reconnectAttempt: Int = 0
    @Volatile
    private var isScreenOn: Boolean = true
    @Volatile
    private var isInIdleMode: Boolean = false

    @Volatile
    private var lastReportedBatteryPct: Int = -1
    @Volatile
    private var lastReportedCharging: Boolean? = null
    @Volatile
    private var lastBatteryReportElapsedMs: Long = 0L

    @Volatile
    private var activeTransferLabel: String? = null
    @Volatile
    private var lastNotifKey: NotificationKey? = null
    @Volatile
    private var lastNotifPostedElapsedMs: Long = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val app = application as? BrimdropApplication ?: return
            if (app.repository.uiState.value.connectionStatus.state != FfiConnectionState.CONNECTED) {
                return
            }
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else return
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            val chargingChanged = lastReportedCharging != null && charging != lastReportedCharging
            val nowElapsed = SystemClock.elapsedRealtime()

            if (!chargingChanged) {
                if (!isScreenOn) return
                val pctDelta = if (lastReportedBatteryPct < 0) BATTERY_MIN_DELTA_PCT else abs(pct - lastReportedBatteryPct)
                val elapsed = nowElapsed - lastBatteryReportElapsedMs
                if (lastReportedBatteryPct >= 0 && (pctDelta < BATTERY_MIN_DELTA_PCT || elapsed < BATTERY_MIN_INTERVAL_MS)) {
                    return
                }
            }

            lastReportedBatteryPct = pct
            lastReportedCharging = charging
            lastBatteryReportElapsedMs = nowElapsed
            scope.launch {
                app.repository.publishPhoneTelemetry(applicationContext)
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val app = application as? BrimdropApplication ?: return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOn = false
                    app.recentMediaScanner.stopObserving()
                    scheduleIdleModeEntry(app)
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOn = true
                    idleTimerJob?.cancel()
                    idleTimerJob = null
                    handleScreenOnWake(app)
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val mask = transportMaskOf(connectivityManager?.getNetworkCapabilities(network))
            lastNetworkHandle = network.networkHandle
            lastTransportMask = mask
            scheduleDebouncedNetworkReconnect("network_available")
        }

        override fun onLost(network: Network) {
            if (network.networkHandle == lastNetworkHandle || lastNetworkHandle == -1L) {
                lastNetworkHandle = -1L
                lastTransportMask = 0
                scheduleDebouncedNetworkReconnect("network_lost")
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val mask = transportMaskOf(networkCapabilities)
            if (network.networkHandle != lastNetworkHandle || mask != lastTransportMask) {
                lastNetworkHandle = network.networkHandle
                lastTransportMask = mask
                scheduleDebouncedNetworkReconnect("transport_changed")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenOn = pm?.isInteractive ?: true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndShutdown()
                return START_NOT_STICKY
            }
            ACTION_STOP_RINGING -> {
                (application as? BrimdropApplication)?.repository?.stopRinging(
                    context = applicationContext,
                    reason = "stopped_on_phone",
                ) ?: run {
                    PhoneActionsExecutor.stopRinging(reason = "stopped_on_phone")
                    dismissRingAlertNotification(applicationContext)
                }
                if (!isRunning) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
            }
            ACTION_START_TRANSFER -> {
                idleTimerJob?.cancel()
                idleTimerJob = null
                activeTransferLabel = intent.getStringExtra(EXTRA_TRANSFER_LABEL) ?: "File Transfer"
                promoteForeground(includeDataSync = true)
            }
            ACTION_FINISH_TRANSFER -> {
                activeTransferLabel = null
                promoteForeground(includeDataSync = false)
                if (!isScreenOn) {
                    (application as? BrimdropApplication)?.let { scheduleIdleModeEntry(it) }
                }
            }
            ACTION_TRIGGER_RECONNECT -> {
                promoteForeground(includeDataSync = activeTransferLabel != null)
                scheduleDebouncedNetworkReconnect("manual_or_wake")
            }
            else -> {
                promoteForeground(includeDataSync = activeTransferLabel != null)
                startEngineAndObservers()
            }
        }
        return START_STICKY
    }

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
        networkReconnectDebounceJob?.cancel()
        reconnectJob?.cancel()
        idleTimerJob?.cancel()
        clipboardNotifResetJob?.cancel()
        unregisterNetworkCallback()
        unregisterBatteryReceiver()
        unregisterScreenReceiver()
        (application as? BrimdropApplication)?.recentMediaScanner?.stopObserving()
        isRunning = false
        (application as? BrimdropApplication)?.repository?.markServiceRunning(false)
        scope.cancel()
        super.onDestroy()
    }

    private fun startEngineAndObservers() {
        isRunning = true
        registerNetworkCallback()
        registerBatteryReceiver()
        registerScreenReceiver()
        ServiceWatchdogWorker.schedule(this)

        val app = application as? BrimdropApplication ?: return
        app.repository.markServiceRunning(true)
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "BRIMDROP_RECONNECT_START trigger=service_start")
            app.repository.startEngine()
            val selectedId = app.repository.uiState.value.selectedDeviceId
            if (selectedId != null && !isInIdleMode) {
                val res = app.repository.connectDevice(selectedId, silentOnFailure = true)
                if (res.isFailure) {
                    scheduleReconnectLoop(app, immediateFirst = false)
                }
            }
            val status = app.repository.uiState.value.connectionStatus
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = status.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "BRIMDROP_RECONNECT_OK ms=$elapsedMs BRIMDROP_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            if (status.state == FfiConnectionState.CONNECTED) {
                onPeerConnectedSideEffects(app, selectedId)
            }
            updateStatusNotification(force = true)
            startEventLoop(app)
        }
    }

    private fun startEventLoop(app: BrimdropApplication) {
        if (eventLoopJob?.isActive == true) return
        eventLoopJob = scope.launch {
            while (isActive && isRunning) {
                try {
                    // Blocks inside Rust's kernel Condvar (0% CPU idle, <1ms wakeup).
                    // CoreRepository.waitForEvents already refreshes state + dispatches all actions canonically.
                    val events = app.repository.waitForEvents(WAIT_EVENTS_TIMEOUT_MS)
                    if (events.isEmpty()) continue

                    var peerConnected = false
                    var peerDisconnected = false
                    var clipboardUpdated = false
                    for (ev in events) {
                        when (ev.kind) {
                            FfiEventKind.PEER_CONNECTED -> peerConnected = true
                            FfiEventKind.PEER_DISCONNECTED -> peerDisconnected = true
                            FfiEventKind.CLIPBOARD_RECEIVED,
                            FfiEventKind.CLIPBOARD_SENT -> clipboardUpdated = true
                            else -> Unit
                        }
                    }

                    if (peerConnected) {
                        reconnectAttempt = 0
                        reconnectJob?.cancel()
                        reconnectJob = null
                        val devId = app.repository.uiState.value.selectedDeviceId
                            ?: app.repository.uiState.value.connectionStatus.activeDeviceId
                        onPeerConnectedSideEffects(app, devId)
                    } else if (peerDisconnected) {
                        app.recentMediaScanner.stopObserving()
                        if (!isInIdleMode && isSyncWanted(applicationContext)) {
                            reconnectAttempt = 0
                            scheduleReconnectLoop(app, immediateFirst = true)
                        }
                    }

                    if (clipboardUpdated) {
                        clipboardNotifResetJob?.cancel()
                        clipboardNotifResetJob = scope.launch {
                            delay(CLIPBOARD_NOTIF_HIGHLIGHT_MS + 1_000L)
                            if (isRunning) updateStatusNotification(force = true)
                        }
                    }

                    updateStatusNotification(force = peerConnected || peerDisconnected || clipboardUpdated)
                } catch (t: Throwable) {
                    Log.w(LOG_TAG, "Event loop iteration error: ${t.message}")
                    delay(1_000L)
                }
            }
        }
    }

    private fun onPeerConnectedSideEffects(app: BrimdropApplication, deviceId: String?) {
        if (deviceId == null) return
        scope.launch {
            if (isScreenOn) {
                app.repository.publishPhoneTelemetry(applicationContext)
                app.recentMediaScanner.scanAndPublish(deviceId)
                app.recentMediaScanner.startObserving(deviceId, scope)
            }
        }
    }

    private fun scheduleIdleModeEntry(app: BrimdropApplication) {
        idleTimerJob?.cancel()
        idleTimerJob = scope.launch {
            delay(SCREEN_OFF_IDLE_DELAY_MS)
            if (isScreenOn) return@launch
            val state = app.repository.uiState.value
            if (state.activeTransfers.isNotEmpty() || state.isRinging || state.pendingFileOffers.isNotEmpty()) {
                return@launch
            }
            isInIdleMode = true
            reconnectJob?.cancel()
            reconnectJob = null
            app.recentMediaScanner.stopObserving()
            Log.i(LOG_TAG, "Entering screen-off low-power idle mode")
            app.repository.enterIdleMode()
            updateStatusNotification(force = true)
        }
    }

    private fun handleScreenOnWake(app: BrimdropApplication) {
        scope.launch {
            val wasIdle = isInIdleMode
            if (wasIdle) {
                isInIdleMode = false
                Log.i(LOG_TAG, "Screen on — exiting low-power idle mode")
                app.repository.exitIdleMode()
            }
            val state = app.repository.uiState.value
            val selectedId = state.selectedDeviceId ?: state.connectionStatus.activeDeviceId
            if (selectedId != null && isSyncWanted(applicationContext)) {
                if (state.connectionStatus.state != FfiConnectionState.CONNECTED) {
                    reconnectAttempt = 0
                    scheduleReconnectLoop(app, immediateFirst = true)
                } else {
                    app.recentMediaScanner.startObserving(selectedId, scope)
                    val snap = PhoneActionsExecutor.readTelemetry(applicationContext)
                    val delta = if (lastReportedBatteryPct < 0) BATTERY_MIN_DELTA_PCT else abs(snap.batteryPercent - lastReportedBatteryPct)
                    if (delta >= BATTERY_MIN_DELTA_PCT || lastReportedCharging != snap.isCharging) {
                        lastReportedBatteryPct = snap.batteryPercent
                        lastReportedCharging = snap.isCharging
                        lastBatteryReportElapsedMs = SystemClock.elapsedRealtime()
                        app.repository.publishPhoneTelemetry(applicationContext)
                    }
                }
            }
            updateStatusNotification(force = wasIdle)
        }
    }

    private fun scheduleReconnectLoop(app: BrimdropApplication, immediateFirst: Boolean) {
        if (isInIdleMode || !isRunning || !isSyncWanted(applicationContext)) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var first = immediateFirst
            while (isActive && isRunning && !isInIdleMode && isSyncWanted(applicationContext)) {
                val state = app.repository.uiState.value
                if (state.connectionStatus.state == FfiConnectionState.CONNECTED) {
                    reconnectAttempt = 0
                    return@launch
                }
                val deviceId = state.selectedDeviceId ?: return@launch
                val waitMs = if (first) {
                    first = false
                    0L
                } else {
                    val idx = reconnectAttempt.coerceIn(0, RECONNECT_BACKOFF_MS.lastIndex)
                    RECONNECT_BACKOFF_MS[idx]
                }
                if (waitMs > 0L) {
                    delay(waitMs)
                }
                if (!isActive || !isRunning || isInIdleMode || !isSyncWanted(applicationContext)) {
                    return@launch
                }
                if (app.repository.uiState.value.connectionStatus.state == FfiConnectionState.CONNECTED) {
                    reconnectAttempt = 0
                    return@launch
                }
                val result = app.repository.connectDevice(deviceId, silentOnFailure = true)
                if (result.isSuccess) {
                    reconnectAttempt = 0
                    onPeerConnectedSideEffects(app, deviceId)
                    updateStatusNotification(force = true)
                    return@launch
                }
                reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)
            }
        }
    }

    private fun scheduleDebouncedNetworkReconnect(trigger: String) {
        if (isInIdleMode) return
        networkReconnectDebounceJob?.cancel()
        networkReconnectDebounceJob = scope.launch {
            delay(NETWORK_DEBOUNCE_MS)
            triggerNetworkReconnect(trigger)
        }
    }

    private fun triggerNetworkReconnect(trigger: String) {
        val app = application as? BrimdropApplication ?: return
        if (isInIdleMode) return
        scope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            Log.i(LOG_TAG, "BRIMDROP_RECONNECT_START trigger=$trigger")
            val result = app.repository.notifyNetworkChanged()
            val status = result.getOrNull()
            val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
            val routeLabel = status?.activeRouteKind?.name ?: "IDLE"
            Log.i(
                LOG_TAG,
                "BRIMDROP_RECONNECT_OK ms=$elapsedMs BRIMDROP_RECONNECT_MS=$elapsedMs route=$routeLabel RECONNECTED",
            )
            if (status?.state == FfiConnectionState.CONNECTED) {
                reconnectAttempt = 0
                if (isScreenOn) {
                    app.repository.publishPhoneTelemetry(applicationContext)
                }
            } else if (trigger != "network_lost" && isSyncWanted(applicationContext)) {
                reconnectAttempt = 0
                scheduleReconnectLoop(app, immediateFirst = true)
            }
            updateStatusNotification(force = true)
        }
    }

    private fun stopAndShutdown() {
        setSyncWanted(this, false)
        ServiceWatchdogWorker.cancel(this)
        eventLoopJob?.cancel()
        eventLoopJob = null
        networkReconnectDebounceJob?.cancel()
        reconnectJob?.cancel()
        idleTimerJob?.cancel()
        clipboardNotifResetJob?.cancel()
        unregisterNetworkCallback()
        unregisterBatteryReceiver()
        unregisterScreenReceiver()
        activeTransferLabel = null
        isRunning = false
        val app = application as? BrimdropApplication
        app?.recentMediaScanner?.stopObserving()
        app?.repository?.stopRinging(applicationContext, reason = "stopped_on_phone")
        app?.repository?.markServiceRunning(false)
        scope.launch {
            app?.repository?.stopEngine()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promoteForeground(includeDataSync: Boolean) {
        val (notification, key) = buildStatusNotificationWithKey()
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
            lastNotifKey = key
            lastNotifPostedElapsedMs = SystemClock.elapsedRealtime()
            isRunning = true
        } catch (t: Throwable) {
            Log.e(LOG_TAG, "Foreground service start failed: ${t.message}")
            isRunning = false
            stopSelf()
        }
    }

    private fun updateStatusNotification(force: Boolean = false) {
        val (notification, key) = buildStatusNotificationWithKey()
        val now = SystemClock.elapsedRealtime()
        val prev = lastNotifKey
        if (!force && prev == key) return
        if (!force && key.percent != null && prev != null && prev.title == key.title) {
            if (now - lastNotifPostedElapsedMs < NOTIFICATION_TRANSFER_THROTTLE_MS) {
                return
            }
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification)
        lastNotifKey = key
        lastNotifPostedElapsedMs = now
    }

    private fun buildStatusNotificationWithKey(): Pair<Notification, NotificationKey> {
        val app = application as? BrimdropApplication
        val state = app?.repository?.uiState?.value
        val connState = state?.connectionStatus?.state
        val activeRoute = when (state?.connectionStatus?.activeRouteKind) {
            FfiRouteKind.LAN_DIRECT -> "Same Wi-Fi"
            FfiRouteKind.TAILSCALE_HTTPS -> "Tailscale"
            FfiRouteKind.IROH_DIRECT -> "Over the internet"
            FfiRouteKind.IROH_RELAY -> "Relay"
            null -> if (isInIdleMode) "Power saver (screen off)" else "Waiting for Mac"
        }
        val deviceName = state?.pairedDevices
            ?.firstOrNull { it.deviceId == state.selectedDeviceId }
            ?.deviceName ?: "No paired Mac"

        val activeTransfer = state?.activeTransfers?.firstOrNull()
        val transfer = activeTransferLabel
        val isWaitingForAccept = activeTransfer?.phase == TransferPhase.WAITING_FOR_ACCEPT
        val isPreparing = activeTransfer?.phase == TransferPhase.PREPARING
        val isVerifying = activeTransfer?.phase == TransferPhase.VERIFYING
        val title = when {
            activeTransfer != null -> when (activeTransfer.phase) {
                TransferPhase.WAITING_FOR_ACCEPT -> "Waiting for $deviceName…"
                TransferPhase.PREPARING -> "Preparing ${activeTransfer.fileName}"
                TransferPhase.VERIFYING -> "Verifying ${activeTransfer.fileName}"
                TransferPhase.TRANSFERRING -> {
                    val verb = if (activeTransfer.isInbound) "Receiving" else "Sending"
                    "$verb ${activeTransfer.fileName}"
                }
            }
            transfer != null -> "Sending $transfer"
            connState == FfiConnectionState.CONNECTED -> "Connected to $deviceName"
            isInIdleMode -> "Brimdrop paused while asleep"
            else -> "Waiting for $deviceName"
        }
        val recentClipboardNote: String? = if (activeTransfer == null && transfer == null && connState == FfiConnectionState.CONNECTED) {
            val clip = state?.clipboardState
            val syncedAt = clip?.lastSyncedAtMs
            if (clip != null && syncedAt != null && (System.currentTimeMillis() - syncedAt) in 0L..CLIPBOARD_NOTIF_HIGHLIGHT_MS) {
                val isImage = ClipboardSyncHelper.isImageMime(clip.mimeType)
                when {
                    isImage && !clip.originIsLocal -> "Photo copied from $deviceName"
                    isImage -> "Photo synced"
                    !clip.originIsLocal -> "Clipboard synced from $deviceName"
                    else -> "Clipboard synced"
                }
            } else {
                null
            }
        } else {
            null
        }
        val content = when {
            activeTransfer != null && isWaitingForAccept -> {
                "${activeTransfer.fileName} · Tap Accept on $deviceName"
            }
            activeTransfer != null && isVerifying -> {
                "Verifying SHA-256 integrity…"
            }
            activeTransfer != null -> {
                val doneStr = Formatter.formatShortFileSize(this, activeTransfer.bytesTransferred)
                val totalStr = Formatter.formatShortFileSize(this, activeTransfer.totalBytes)
                val speed = if (!isPreparing && activeTransfer.throughputMbps >= 0.1) {
                    " · %.1f MB/s".format(activeTransfer.throughputMbps)
                } else {
                    ""
                }
                if (activeTransfer.totalBytes > 0L) {
                    "$doneStr of $totalStr · ${activeTransfer.percent}%$speed"
                } else {
                    if (isPreparing) "Preparing transfer…" else "Transferring…"
                }
            }
            transfer != null -> "Transferring via $activeRoute"
            recentClipboardNote != null -> "$activeRoute · $recentClipboardNote"
            else -> activeRoute
        }
        val indeterminate = isWaitingForAccept || isVerifying || (activeTransfer != null && activeTransfer.totalBytes <= 0L)
        val percent = if (activeTransfer != null && !indeterminate && activeTransfer.totalBytes > 0L) activeTransfer.percent else null

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val clipboardIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, ClipboardSyncActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BrimdropForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = if (transfer != null || activeTransfer != null) CHANNEL_TRANSFER else CHANNEL_SYNC
        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_brimdrop)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent)
        when {
            indeterminate -> builder.setProgress(0, 0, true)
            percent != null -> builder.setProgress(100, percent, false)
        }
        val notification = builder
            .addAction(0, "Send clipboard", clipboardIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
        return notification to NotificationKey(
            title = title,
            content = content,
            percent = percent,
            indeterminate = indeterminate,
        )
    }

    private fun transportMaskOf(caps: NetworkCapabilities?): Int {
        if (caps == null) return 0
        var mask = 0
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) mask = mask or 1
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mask = mask or 2
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) mask = mask or 4
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) mask = mask or 8
        return mask
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        try {
            val active = cm.activeNetwork
            if (active != null) {
                lastNetworkHandle = active.networkHandle
                lastTransportMask = transportMaskOf(cm.getNetworkCapabilities(active))
            }
            cm.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Unable to register default NetworkCallback: ${t.message}")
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

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(screenReceiver, filter)
            screenReceiverRegistered = true
        } catch (t: Throwable) {
            Log.w(LOG_TAG, "Unable to register screen state receiver: ${t.message}")
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        } finally {
            screenReceiverRegistered = false
        }
    }
}
