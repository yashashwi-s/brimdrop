package com.brimdrop.android.bridge

import android.os.SystemClock

import android.content.Context
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.service.BrimdropNotificationListener
import com.brimdrop.android.service.ClipboardPrivacyGuard
import com.brimdrop.android.service.ClipboardSyncHelper
import com.brimdrop.android.service.OtpFilter
import com.brimdrop.android.service.PhoneActionsExecutor
import com.brimdrop.android.transfer.RecentMediaScanner
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.util.OemBatteryAdvisor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.brimdrop_ffi.BatchTransferReceipt
import uniffi.brimdrop_ffi.ConnectionStatus
import uniffi.brimdrop_ffi.CoreEvent
import uniffi.brimdrop_ffi.DeviceTelemetryRecord
import uniffi.brimdrop_ffi.FfiClipboardState
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome
import uniffi.brimdrop_ffi.FfiConnectionState
import uniffi.brimdrop_ffi.FfiEventKind
import uniffi.brimdrop_ffi.FfiException
import uniffi.brimdrop_ffi.FfiRoutePermissions
import uniffi.brimdrop_ffi.LoopbackSelftestReport
import uniffi.brimdrop_ffi.PairedDeviceRecord
import uniffi.brimdrop_ffi.RecentMediaRecord
import uniffi.brimdrop_ffi.RouteRecord
import uniffi.brimdrop_ffi.TransferReceipt

data class TransferHistoryItem(
    val id: String,
    val label: String,
    val isBatch: Boolean,
    val totalFiles: Int,
    val deliveredFiles: Int,
    val corruptFiles: Int,
    val totalBytes: Long,
    val sha256Preview: String?,
    val routeId: String,
    val verified: Boolean,
    val timestampUnix: Long,
    val isInbound: Boolean = false,
    val deduplicated: Boolean = false,
    val exportedUri: String? = null,
    val savedPath: String? = null,
)

data class IncomingFileOfferItem(
    val transferId: String,
    val deviceId: String?,
    val fileName: String,
    val fileSize: Long,
    val expiresAtMs: Long,
)

data class ActiveTransferProgress(
    val id: String,
    val fileName: String,
    val isInbound: Boolean,
    val isPreparing: Boolean = false,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val throughputMbps: Double = 0.0,
    val prepId: String? = null,
) {
    val progress: Float
        get() = if (totalBytes > 0L) {
            (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    val percent: Int
        get() = (progress * 100f).toInt().coerceIn(0, 100)
}

data class CoreUiState(
    val isDemoMode: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isSyncEnabled: Boolean = false,
    val isRinging: Boolean = false,
    val isTrustedAutoAccept: Boolean = false,
    val notificationMirroringEnabled: Boolean = false,
    val autoSyncClipboard: Boolean = true,
    val clipboardState: FfiClipboardState? = null,
    val pendingFileOffers: List<IncomingFileOfferItem> = emptyList(),
    val connectionStatus: ConnectionStatus = ConnectionStatus(
        state = FfiConnectionState.STOPPED,
        localNodeId = "",
        activeDeviceId = null,
        activeRouteId = null,
        activeRouteKind = null,
        boundSockets = emptyList(),
        pairedDeviceCount = 0u,
        lastReconnectMs = null,
    ),
    val pairedDevices: List<PairedDeviceRecord> = emptyList(),
    val selectedDeviceId: String? = null,
    val routes: List<RouteRecord> = emptyList(),
    val recentEvents: List<CoreEvent> = emptyList(),
    val activeTransfers: List<ActiveTransferProgress> = emptyList(),
    val transferHistory: List<TransferHistoryItem> = emptyList(),
    val lastSelftest: LoopbackSelftestReport? = null,
    val lastClipboardText: String? = null,
    val latestTelemetry: DeviceTelemetryRecord? = null,
    val recentMediaCount: Int = 0,
    val receivedFilesDir: String = "",
    val droppedOtpCount: Int = 0,
    val nativeUnavailableReason: String? = null,
    val lastError: String? = null,
)

/**
 * Thread-safe bridge coordinating the real UniFFI Rust + iroh engine and built-in Demo Mode.
 * All FFI invocations are serialized through [engineMutex] on [ioDispatcher] (except blocking
 * [waitForEvents] and active streaming transfers, which run outside the mutex so UI actions and
 * cancels stay responsive).
 */
class CoreRepository(
    private val nativeFactory: () -> BrimdropEngineClient,
    private val demoClient: DemoBrimdropEngineClient = DemoBrimdropEngineClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialDemoMode: Boolean = false,
    private val appContext: Context? = null,
) {
    companion object {
        private const val USER_PREFS_NAME = "brimdrop_user_prefs"
        private const val KEY_NOTIF_MIRRORING = "notification_mirroring_enabled"
        private const val MAX_TERMINAL_TRANSFER_IDS = 128
        private const val TERMINAL_SUPPRESS_WINDOW_MS = 2_000L

        private val CLIPBOARD_REFRESH_KINDS = setOf(
            FfiEventKind.CLIPBOARD_RECEIVED,
            FfiEventKind.CLIPBOARD_SENT,
            FfiEventKind.PEER_CONNECTED,
            FfiEventKind.PEER_DISCONNECTED,
        )
    }

    private val engineMutex = Mutex()
    private val demoModeFlag = AtomicBoolean(initialDemoMode)
    private val internalScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var nativeClient: BrimdropEngineClient? = null
    @Volatile
    private var nativeInitError: String? = null
    @Volatile
    private var cachedReceivedFilesDir: String = ""
    @Volatile
    private var ringingDeviceId: String? = null
    @Volatile
    private var attachedMediaScanner: RecentMediaScanner? = null

    private val terminalLock = Any()
    private val terminalTransferTimestamps = LinkedHashMap<String, Long>()
    private val deduplicatedTransferIds = LinkedHashSet<String>()
    private val offerExpiryJobs = ConcurrentHashMap<String, Job>()

    private val initialNotifMirroring: Boolean = appContext?.let { ctx ->
        val prefs = ctx.getSharedPreferences(USER_PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_NOTIF_MIRRORING)) {
            prefs.getBoolean(KEY_NOTIF_MIRRORING, false)
        } else {
            OemBatteryAdvisor.isNotificationListenerEnabled(ctx)
        }
    } ?: false

    private val initialAutoSyncClipboard: Boolean = appContext?.let { ctx ->
        ClipboardSyncHelper.isAutoSyncEnabled(ctx)
    } ?: true

    private val _uiState = MutableStateFlow(
        CoreUiState(
            isDemoMode = initialDemoMode,
            notificationMirroringEnabled = initialNotifMirroring,
            autoSyncClipboard = initialAutoSyncClipboard,
        ),
    )
    val uiState: StateFlow<CoreUiState> = _uiState.asStateFlow()

    val isDemoMode: Boolean
        get() = demoModeFlag.get()

    fun attachRecentMediaScanner(scanner: RecentMediaScanner) {
        attachedMediaScanner = scanner
    }

    private fun activeClientLocked(): BrimdropEngineClient {
        if (demoModeFlag.get()) {
            return demoClient
        }
        val existing = nativeClient
        if (existing != null) return existing
        return try {
            val created = nativeFactory()
            nativeClient = created
            nativeInitError = null
            created
        } catch (t: Throwable) {
            nativeInitError = t.message ?: t::class.java.simpleName
            throw t
        }
    }

    private fun recordTerminalId(id: String?) {
        val clean = id?.takeIf { it.isNotBlank() } ?: return
        val now = SystemClock.elapsedRealtime()
        synchronized(terminalLock) {
            terminalTransferTimestamps.remove(clean)
            terminalTransferTimestamps[clean] = now
            while (terminalTransferTimestamps.size > MAX_TERMINAL_TRANSFER_IDS) {
                val oldest = terminalTransferTimestamps.keys.iterator().next()
                terminalTransferTimestamps.remove(oldest)
            }
        }
    }

    private fun isTerminalId(id: String?): Boolean {
        val clean = id?.takeIf { it.isNotBlank() } ?: return false
        val now = SystemClock.elapsedRealtime()
        synchronized(terminalLock) {
            val finishedAt = terminalTransferTimestamps[clean] ?: return false
            if (now - finishedAt > TERMINAL_SUPPRESS_WINDOW_MS) {
                terminalTransferTimestamps.remove(clean)
                return false
            }
            return true
        }
    }

    private fun recordDeduplicatedId(id: String?) {
        val clean = id?.takeIf { it.isNotBlank() } ?: return
        synchronized(terminalLock) {
            deduplicatedTransferIds.remove(clean)
            deduplicatedTransferIds.add(clean)
            while (deduplicatedTransferIds.size > MAX_TERMINAL_TRANSFER_IDS) {
                val oldest = deduplicatedTransferIds.iterator().next()
                deduplicatedTransferIds.remove(oldest)
            }
        }
    }

    private fun isDeduplicatedId(id: String?): Boolean {
        val clean = id?.takeIf { it.isNotBlank() } ?: return false
        synchronized(terminalLock) {
            return clean in deduplicatedTransferIds
        }
    }

    private fun pairedMacDisplayName(deviceId: String?): String {
        val state = _uiState.value
        val match = state.pairedDevices.firstOrNull { it.deviceId == deviceId }
            ?: state.pairedDevices.firstOrNull { it.deviceId == state.selectedDeviceId }
            ?: state.pairedDevices.firstOrNull()
        return match?.deviceName ?: "your Mac"
    }

    private fun userFriendlyError(err: Throwable, deviceId: String? = null): String =
        if (err is FfiException.NotConnected) {
            "Not connected to ${pairedMacDisplayName(deviceId)}"
        } else {
            err.message ?: "Something went wrong."
        }

    suspend fun initialize(): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                refreshLocked(activeClientLocked())
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        nativeUnavailableReason = nativeInitError,
                        lastError = err.message ?: "Failed to initialize Brimdrop core",
                    )
                }
            }
        }
    }

    suspend fun setDemoMode(enabled: Boolean): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                demoModeFlag.set(enabled)
                cachedReceivedFilesDir = ""
                val client = activeClientLocked()
                if (enabled) {
                    client.start()
                }
                _uiState.update { it.copy(isDemoMode = enabled, lastError = null) }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun startEngine(
        relayUrls: List<String> = emptyList(),
        localOnly: Boolean = false,
    ): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                if (relayUrls.isEmpty() && !localOnly) {
                    client.start()
                } else {
                    client.startWithOptions(relayUrls, localOnly)
                }
                _uiState.update { it.copy(isSyncEnabled = true, lastError = null) }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun stopEngine(): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.stop()
                _uiState.update {
                    it.copy(
                        isSyncEnabled = false,
                        isServiceRunning = false,
                        pendingFileOffers = emptyList(),
                        lastError = null,
                    )
                }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun enterIdleMode() = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.enterIdleMode()
                refreshLocked(client)
            }
        }
    }

    suspend fun exitIdleMode() = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.exitIdleMode()
                refreshLocked(client)
            }
        }
    }

    private fun ensureStartedLocked(client: BrimdropEngineClient) {
        if (client.connectionStatus().state == FfiConnectionState.STOPPED) {
            client.start()
            _uiState.update { it.copy(isSyncEnabled = true) }
        }
    }

    suspend fun connectDevice(deviceId: String, silentOnFailure: Boolean = false): Result<RouteRecord> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    ensureStartedLocked(client)
                    val route = client.connectDevice(deviceId)
                    _uiState.update { it.copy(selectedDeviceId = deviceId, lastError = null) }
                    refreshLocked(client)
                    route
                }.onFailure { err ->
                    if (!silentOnFailure) {
                        _uiState.update { it.copy(lastError = userFriendlyError(err, deviceId)) }
                    }
                }
            }
        }

    suspend fun receivedFilesDir(): String = withContext(ioDispatcher) {
        val cached = cachedReceivedFilesDir
        if (cached.isNotBlank()) return@withContext cached
        engineMutex.withLock {
            val resolved = runCatching { activeClientLocked().receivedFilesDir() }.getOrDefault("")
            if (resolved.isNotBlank()) {
                cachedReceivedFilesDir = resolved
            }
            resolved
        }
    }

    fun markServiceRunning(running: Boolean) {
        _uiState.update { if (it.isServiceRunning == running) it else it.copy(isServiceRunning = running) }
    }

    fun markRinging(ringing: Boolean) {
        _uiState.update { if (it.isRinging == ringing) it else it.copy(isRinging = ringing) }
    }

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        appContext?.getSharedPreferences(USER_PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean(KEY_NOTIF_MIRRORING, enabled)
            ?.apply()
        _uiState.update { it.copy(notificationMirroringEnabled = enabled) }
    }

    fun syncNotificationMirroringDefaultFromPermission(context: Context) {
        val prefs = context.getSharedPreferences(USER_PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_NOTIF_MIRRORING) && OemBatteryAdvisor.isNotificationListenerEnabled(context)) {
            prefs.edit().putBoolean(KEY_NOTIF_MIRRORING, true).apply()
            _uiState.update { it.copy(notificationMirroringEnabled = true) }
        }
    }

    fun setAutoSyncClipboard(enabled: Boolean) {
        appContext?.let { ClipboardSyncHelper.setAutoSyncEnabled(it, enabled) }
        _uiState.update { it.copy(autoSyncClipboard = enabled) }
    }

    suspend fun setTrustedAutoAccept(deviceId: String, enabled: Boolean): Result<Unit> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    client.setTrustedAutoAccept(deviceId, enabled)
                    _uiState.update { it.copy(isTrustedAutoAccept = enabled, lastError = null) }
                    refreshLocked(client)
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    suspend fun respondToFileOffer(transferId: String, accept: Boolean): Result<Boolean> =
        withContext(ioDispatcher) {
            offerExpiryJobs.remove(transferId)?.cancel()
            _uiState.update { current ->
                current.copy(pendingFileOffers = current.pendingFileOffers.filterNot { it.transferId == transferId })
            }
            appContext?.let { BrimdropForegroundService.dismissIncomingFileOfferNotification(it, transferId) }
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    client.respondToFileOffer(transferId, accept)
                }
            }
        }

    suspend fun publishRecentMedia(deviceId: String, items: List<RecentMediaRecord>): Result<Int> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    client.publishRecentMedia(deviceId, items)
                    _uiState.update { it.copy(recentMediaCount = items.size, lastError = null) }
                    refreshLocked(client)
                    items.size
                }.onFailure { err ->
                    if (err !is FfiException.NotConnected) {
                        _uiState.update { it.copy(lastError = err.message) }
                    }
                }
            }
        }

    suspend fun notifyNetworkChanged(): Result<ConnectionStatus> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.notifyNetworkChanged()
                refreshLocked(client)
                client.connectionStatus()
            }.onFailure { err ->
                if (err !is FfiException.NotConnected) {
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }
    }

    suspend fun notifySystemWake(): Result<ConnectionStatus> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.notifySystemWake()
                refreshLocked(client)
                client.connectionStatus()
            }.onFailure { err ->
                if (err !is FfiException.NotConnected) {
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }
    }

    suspend fun redeemPairingUri(uri: String, deviceName: String = ""): Result<PairedDeviceRecord> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    ensureStartedLocked(client)
                    val record = client.redeemPairingUri(uri.trim(), deviceName.trim())
                    _uiState.update { it.copy(selectedDeviceId = record.deviceId, lastError = null) }
                    refreshLocked(client)
                    record
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    suspend fun revokeDevice(deviceId: String): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.revokeDevice(deviceId)
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun selectDevice(deviceId: String) = withContext(ioDispatcher) {
        engineMutex.withLock {
            _uiState.update { it.copy(selectedDeviceId = deviceId) }
            runCatching { refreshLocked(activeClientLocked()) }
        }
    }

    suspend fun reorderRoutes(deviceId: String, routeIds: List<String>): Result<List<RouteRecord>> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val updated = client.reorderRoutes(deviceId, routeIds)
                    refreshLocked(client)
                    updated
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    suspend fun setRoutePermissions(
        deviceId: String,
        routeId: String,
        perms: FfiRoutePermissions,
    ): Result<RouteRecord> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                val updated = client.setRoutePermissions(deviceId, routeId, perms)
                refreshLocked(client)
                updated
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun addTailscaleRoute(deviceId: String, httpsUrl: String): Result<RouteRecord> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val added = client.addTailscaleRoute(deviceId, httpsUrl.trim())
                    refreshLocked(client)
                    added
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    suspend fun recordRouteProbe(
        deviceId: String,
        routeId: String,
        reachable: Boolean,
        rttMs: Double?,
    ): Result<RouteRecord> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                val updated = client.recordRouteProbe(deviceId, routeId, reachable, rttMs)
                refreshLocked(client)
                updated
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun sendClipboard(
        deviceId: String,
        text: String,
        clipLabel: String? = null,
        isSensitiveExtra: Boolean = false,
    ): Result<Unit> = withContext(ioDispatcher) {
        val guard = ClipboardPrivacyGuard.evaluate(
            text = text,
            clipLabel = clipLabel,
            isSensitiveExtra = isSensitiveExtra,
        )
        if (guard.shouldBlock) {
            return@withContext Result.failure(
                SecurityException("Sensitive clipboard blocked (${guard.reason})"),
            )
        }
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                ensureStartedLocked(client)
                client.sendClipboard(deviceId, text)
                val clipState = runCatching { client.clipboardState(deviceId) }.getOrNull()
                _uiState.update {
                    it.copy(
                        lastClipboardText = text,
                        clipboardState = clipState ?: it.clipboardState,
                        lastError = null,
                    )
                }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = userFriendlyError(err, deviceId)) }
            }
        }
    }

    suspend fun setLocalClipboard(
        deviceId: String,
        text: String,
        mimeType: String = "text/plain",
        payloadB64: String? = null,
        updatedAtMs: Long = System.currentTimeMillis(),
        clipLabel: String? = null,
        isSensitiveExtra: Boolean = false,
    ): Result<FfiClipboardSyncOutcome> = withContext(ioDispatcher) {
        val guard = ClipboardPrivacyGuard.evaluate(
            text = text,
            clipLabel = clipLabel,
            isSensitiveExtra = isSensitiveExtra,
        )
        if (guard.shouldBlock) {
            return@withContext Result.failure(
                SecurityException("Sensitive clipboard blocked (${guard.reason})"),
            )
        }
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                ensureStartedLocked(client)
                val outcome = client.setLocalClipboard(
                    deviceId = deviceId,
                    mimeType = mimeType,
                    text = text,
                    payloadB64 = payloadB64,
                    updatedAtMs = updatedAtMs,
                )
                val clipState = runCatching { client.clipboardState(deviceId) }.getOrNull()
                _uiState.update { current ->
                    current.copy(
                        lastClipboardText = if (outcome != FfiClipboardSyncOutcome.UNCHANGED) text else current.lastClipboardText,
                        clipboardState = clipState ?: current.clipboardState,
                        lastError = null,
                    )
                }
                outcome
            }.onFailure { err ->
                if (err !is FfiException.NotConnected) {
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }
    }

    /**
     * Forwards a non-OTP notification to the target paired Mac.
     * Enforces defense-in-depth OTP filtering BEFORE invoking FFI AND passes `isSensitiveOtp`
     * into the Rust core policy guard. Uses [notificationId] (`sbn.key`) so Mac Reply & Dismiss
     * act on the exact Android notification.
     */
    suspend fun forwardNotification(
        deviceId: String,
        packageName: String?,
        appName: String,
        title: String,
        body: String,
        isFlaggedSensitive: Boolean = false,
        notificationId: String? = null,
    ): Result<Boolean> = withContext(ioDispatcher) {
        val filterDecision = OtpFilter.evaluate(
            packageName = packageName,
            title = title,
            body = body,
            isFlaggedSensitive = isFlaggedSensitive,
        )
        if (filterDecision.shouldDrop) {
            _uiState.update { it.copy(droppedOtpCount = it.droppedOtpCount + 1) }
            return@withContext Result.success(false)
        }

        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                if (!notificationId.isNullOrBlank()) {
                    client.sendNotificationWithId(
                        deviceId = deviceId,
                        notificationId = notificationId.take(256),
                        appName = appName,
                        title = title,
                        body = body,
                        isSensitiveOtp = false,
                    )
                } else {
                    client.sendNotification(
                        deviceId = deviceId,
                        appName = appName,
                        title = title,
                        body = body,
                        isSensitiveOtp = false,
                    )
                }
                true
            }.recoverCatching { err ->
                when (err) {
                    is FfiException.OtpBlocked -> {
                        _uiState.update { it.copy(droppedOtpCount = it.droppedOtpCount + 1) }
                        false
                    }
                    is FfiException.NotConnected -> {
                        // Background telemetry/notification paths swallow NotConnected quietly (A9).
                        false
                    }
                    else -> {
                        _uiState.update { it.copy(lastError = err.message) }
                        throw err
                    }
                }
            }
        }
    }

    fun updateStagingProgress(
        id: String,
        fileName: String,
        bytesCopied: Long,
        totalBytes: Long,
    ) {
        val entry = ActiveTransferProgress(
            id = id,
            fileName = fileName,
            isInbound = false,
            isPreparing = true,
            bytesTransferred = bytesCopied,
            totalBytes = totalBytes,
            throughputMbps = 0.0,
        )
        _uiState.update { current ->
            val filtered = current.activeTransfers.filterNot { it.id == id }
            current.copy(activeTransfers = listOf(entry) + filtered)
        }
    }

    fun clearStagingProgress(id: String) {
        _uiState.update { current ->
            val next = current.activeTransfers.filterNot { it.id == id }
            if (next.size == current.activeTransfers.size) current else current.copy(activeTransfers = next)
        }
    }

    suspend fun cancelTransfer(transferId: String): Boolean = withContext(ioDispatcher) {
        val client = engineMutex.withLock { runCatching { activeClientLocked() }.getOrNull() }
            ?: return@withContext false
        val cancelled = runCatching { client.cancelTransfer(transferId) }.getOrDefault(false)
        if (cancelled) {
            recordTerminalId(transferId)
            _uiState.update { current ->
                current.copy(activeTransfers = current.activeTransfers.filterNot { it.id == transferId })
            }
        }
        cancelled
    }

    suspend fun sendFile(deviceId: String, filePath: String): Result<TransferReceipt> =
        executeOutboundFileSend(deviceId) { client ->
            client.sendFile(deviceId, filePath)
        }

    suspend fun sendFileFd(deviceId: String, fd: Int, displayName: String): Result<TransferReceipt> =
        executeOutboundFileSend(deviceId) { client ->
            client.sendFileFd(deviceId, fd, displayName)
        }

    private suspend fun executeOutboundFileSend(
        deviceId: String,
        invokeSend: (BrimdropEngineClient) -> TransferReceipt,
    ): Result<TransferReceipt> = withContext(ioDispatcher) {
        val client = engineMutex.withLock {
            runCatching {
                val c = activeClientLocked()
                ensureStartedLocked(c)
                c
            }
        }.getOrElse { err ->
            val msg = userFriendlyError(err, deviceId)
            _uiState.update { it.copy(lastError = msg) }
            return@withContext Result.failure(err)
        }

        // Stream outside engineMutex so waitForEvents() and cancelTransfer() stay instant.
        runCatching {
            val receipt = invokeSend(client)
            recordTerminalId(receipt.transferId)
            val historyEntry = TransferHistoryItem(
                id = receipt.transferId.ifBlank { UUID.randomUUID().toString() },
                label = receipt.fileName,
                isBatch = false,
                totalFiles = 1,
                deliveredFiles = if (receipt.delivered) 1 else 0,
                corruptFiles = 0,
                totalBytes = receipt.fileSize.toLong(),
                sha256Preview = receipt.sha256Hex.take(16),
                routeId = receipt.routeId,
                verified = receipt.sha256Hex.isNotBlank(),
                timestampUnix = System.currentTimeMillis() / 1000L,
                isInbound = false,
                deduplicated = isDeduplicatedId(receipt.transferId),
            )
            _uiState.update {
                it.copy(
                    activeTransfers = it.activeTransfers.filterNot { active ->
                        active.id == receipt.transferId || (active.isPreparing && active.fileName == receipt.fileName)
                    },
                    transferHistory = listOf(historyEntry) + it.transferHistory.filterNot { h -> h.id == historyEntry.id }.take(49),
                    lastError = null,
                )
            }
            engineMutex.withLock { runCatching { refreshLocked(client) } }
            receipt
        }.onFailure { err ->
            val msg = userFriendlyError(err, deviceId)
            _uiState.update {
                it.copy(
                    activeTransfers = it.activeTransfers.filterNot { active -> !active.isInbound },
                    lastError = msg,
                )
            }
        }
    }

    suspend fun sendPhotoBatch(deviceId: String, filePaths: List<String>): Result<BatchTransferReceipt> =
        withContext(ioDispatcher) {
            val client = engineMutex.withLock {
                runCatching {
                    val c = activeClientLocked()
                    ensureStartedLocked(c)
                    c
                }
            }.getOrElse { err ->
                val msg = userFriendlyError(err, deviceId)
                _uiState.update { it.copy(lastError = msg) }
                return@withContext Result.failure(err)
            }

            runCatching {
                val receipt = client.sendPhotoBatch(deviceId, filePaths)
                val historyEntry = TransferHistoryItem(
                    id = receipt.batchId.ifBlank { UUID.randomUUID().toString() },
                    label = "Photo Batch (${receipt.totalFiles} items)",
                    isBatch = true,
                    totalFiles = receipt.totalFiles.toInt(),
                    deliveredFiles = receipt.deliveredFiles.toInt(),
                    corruptFiles = receipt.corruptFiles.toInt(),
                    totalBytes = receipt.totalBytes.toLong(),
                    sha256Preview = "Per-file SHA-256 verified (${receipt.corruptFiles} corrupt)",
                    routeId = receipt.routeId,
                    verified = receipt.corruptFiles == 0u,
                    timestampUnix = System.currentTimeMillis() / 1000L,
                    isInbound = false,
                )
                _uiState.update {
                    it.copy(
                        transferHistory = listOf(historyEntry) + it.transferHistory.take(49),
                        lastError = null,
                    )
                }
                engineMutex.withLock { runCatching { refreshLocked(client) } }
                receipt
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = userFriendlyError(err, deviceId)) }
            }
        }

    suspend fun runLocalLoopbackSelftest(): Result<LoopbackSelftestReport> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val report = client.runLocalLoopbackSelftest()
                    _uiState.update { it.copy(lastSelftest = report, lastError = null) }
                    refreshLocked(client)
                    report
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    /**
     * Blocks in Rust's kernel Condvar until an event arrives or [timeoutMs] elapses (0% CPU idle,
     * <1ms wakeup). Never holds [engineMutex] while blocked, never calls [refreshLocked] when empty,
     * and routes all drained events through the single canonical handler.
     */
    suspend fun waitForEvents(timeoutMs: Long = 30_000L): List<CoreEvent> = withContext(ioDispatcher) {
        val client = engineMutex.withLock { runCatching { activeClientLocked() }.getOrNull() }
            ?: return@withContext emptyList()
        val newEvents = runCatching { client.waitForEvents(timeoutMs) }.getOrDefault(emptyList())
        if (newEvents.isEmpty()) {
            return@withContext emptyList()
        }
        engineMutex.withLock {
            runCatching { refreshLocked(client, preDrainedEvents = newEvents) }
        }
        appContext?.let { ctx ->
            handleIncomingMacActionEvents(
                context = ctx,
                events = newEvents,
                recentMediaScanner = attachedMediaScanner,
            )
        }
        newEvents
    }

    /**
     * Non-blocking event drain (used in tests or immediate flushes). Returns immediately without
     * touching JNI state refresh when no events are queued, and routes drained events canonically.
     */
    suspend fun pollEvents(): List<CoreEvent> = withContext(ioDispatcher) {
        val newEvents = engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                val drained = client.pollEvents()
                if (drained.isNotEmpty()) {
                    refreshLocked(client, preDrainedEvents = drained)
                }
                drained
            }.getOrDefault(emptyList())
        }
        if (newEvents.isNotEmpty()) {
            appContext?.let { ctx ->
                handleIncomingMacActionEvents(
                    context = ctx,
                    events = newEvents,
                    recentMediaScanner = attachedMediaScanner,
                )
            }
        }
        newEvents
    }

    /**
     * Canonical handler for all incoming Mac actions & lifecycle events (Ring, Reply, Dismiss,
     * OpenUrl, Media, MediaPull, Clipboard write-to-system, IncomingFileOffer, FileReceived export).
     */
    suspend fun handleIncomingMacActionEvents(
        context: Context,
        events: List<CoreEvent>,
        recentMediaScanner: RecentMediaScanner? = null,
    ) {
        for (event in events) {
            when (event.kind) {
                FfiEventKind.NOTIFICATION_REPLY_RECEIVED -> {
                    val key = event.title.orEmpty()
                    val reply = event.body.orEmpty()
                    if (key.isNotEmpty() && reply.isNotEmpty()) {
                        BrimdropNotificationListener.performInlineReply(key, reply)
                    }
                }
                FfiEventKind.NOTIFICATION_DISMISSED -> {
                    val key = event.title.orEmpty()
                    if (key.isNotEmpty()) {
                        BrimdropNotificationListener.dismissMirroredNotification(key)
                    }
                }
                FfiEventKind.RING_PHONE_REQUESTED -> {
                    val stop = event.payloadJson?.contains("\"stop\":true") == true
                    val secs = event.body?.removeSuffix("s")?.toIntOrNull() ?: 20
                    if (stop) {
                        stopRinging(context, reason = "stopped_from_mac")
                    } else {
                        val targetDevice = event.deviceId
                            ?: _uiState.value.selectedDeviceId
                            ?: _uiState.value.connectionStatus.activeDeviceId
                        ringingDeviceId = targetDevice
                        val started = PhoneActionsExecutor.ringPhone(
                            context = context,
                            durationSecs = secs,
                            stop = false,
                            onStopped = { reason ->
                                markRinging(false)
                                BrimdropForegroundService.dismissRingAlertNotification(context)
                                val dev = targetDevice ?: ringingDeviceId
                                ringingDeviceId = null
                                reportRingStateAsync(dev, ringing = false, reason = reason)
                            },
                        )
                        if (started) {
                            markRinging(true)
                            BrimdropForegroundService.showRingAlertNotification(context, secs)
                            reportRingStateAsync(targetDevice, ringing = true, reason = "started")
                        } else {
                            markRinging(false)
                            ringingDeviceId = null
                            reportRingStateAsync(targetDevice, ringing = false, reason = "error")
                        }
                    }
                }
                FfiEventKind.OPEN_URL_REQUESTED -> {
                    val url = event.body.orEmpty()
                    if (url.isNotEmpty()) {
                        PhoneActionsExecutor.openSafeUrl(context, url)
                    }
                }
                FfiEventKind.MEDIA_CONTROL_REQUESTED -> {
                    val action = event.title.orEmpty()
                    if (action.isNotEmpty()) {
                        PhoneActionsExecutor.dispatchMediaAction(context, action)
                    }
                }
                FfiEventKind.MEDIA_PULL_REQUESTED -> {
                    val mediaId = RecentMediaScanner.extractMediaIdFromEvent(
                        title = event.title,
                        payloadJson = event.payloadJson,
                    )
                    val targetDevice = event.deviceId ?: _uiState.value.selectedDeviceId
                    val scanner = recentMediaScanner ?: attachedMediaScanner
                    if (mediaId != null && targetDevice != null && scanner != null) {
                        scanner.handleMediaPullRequest(targetDevice, mediaId)
                    }
                }
                FfiEventKind.CLIPBOARD_RECEIVED -> {
                    val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
                    val sha = json?.optString("sha256_hex")?.takeIf { it.isNotBlank() }
                    ClipboardSyncHelper.applyRemoteClipboard(
                        context = context,
                        text = event.body,
                        sha256Hex = sha,
                    )
                }
                FfiEventKind.INCOMING_FILE_OFFER -> {
                    handleIncomingFileOfferEvent(context, event)
                }
                FfiEventKind.FILE_RECEIVED -> {
                    handleFileReceivedExport(context, event)
                }
                else -> Unit
            }
        }
    }

    private fun handleIncomingFileOfferEvent(context: Context, event: CoreEvent) {
        val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?: return
        val transferId = json.optString("transfer_id").takeIf { it.isNotBlank() } ?: return
        val fileName = json.optString("file_name").takeIf { it.isNotBlank() }
            ?: event.title
            ?: "Incoming file"
        val fileSize = json.optLong("file_size", 0L).coerceAtLeast(0L)
        val expiresSecs = json.optLong("expires_in_secs", 60L).coerceIn(5L, 300L)
        val offer = IncomingFileOfferItem(
            transferId = transferId,
            deviceId = event.deviceId ?: _uiState.value.selectedDeviceId,
            fileName = fileName,
            fileSize = fileSize,
            expiresAtMs = System.currentTimeMillis() + expiresSecs * 1000L,
        )
        _uiState.update { current ->
            val filtered = current.pendingFileOffers.filterNot { it.transferId == transferId }
            current.copy(pendingFileOffers = listOf(offer) + filtered)
        }
        BrimdropForegroundService.showIncomingFileOfferNotification(context, offer)

        offerExpiryJobs.remove(transferId)?.cancel()
        offerExpiryJobs[transferId] = internalScope.launch {
            delay(expiresSecs * 1000L)
            offerExpiryJobs.remove(transferId)
            _uiState.update { current ->
                current.copy(pendingFileOffers = current.pendingFileOffers.filterNot { it.transferId == transferId })
            }
            BrimdropForegroundService.dismissIncomingFileOfferNotification(context, transferId)
        }
    }

    private suspend fun handleFileReceivedExport(context: Context, event: CoreEvent) {
        val fileName = event.title?.takeIf { it.isNotBlank() } ?: return
        val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        val transferId = json?.optString("transfer_id")?.takeIf { it.isNotBlank() }
            ?: "rx-${event.eventId}"
        val savedPath = json?.optString("saved_path")?.takeIf { it.isNotBlank() }
            ?: event.body?.takeIf { it.isNotBlank() }

        val exported = withContext(ioDispatcher) {
            ReceivedFileExporter.exportToDownloads(
                context = context,
                sourcePath = savedPath,
                displayName = fileName,
            )
        }
        val uriString = exported?.uriString
        val fallbackPath = exported?.fallbackPath ?: savedPath

        _uiState.update { current ->
            val updatedHistory = current.transferHistory.map { item ->
                if (item.id == transferId) {
                    item.copy(exportedUri = uriString, savedPath = fallbackPath)
                } else {
                    item
                }
            }
            if (updatedHistory == current.transferHistory) current else current.copy(transferHistory = updatedHistory)
        }

        BrimdropForegroundService.showFileReceivedNotification(
            context = context,
            transferId = transferId,
            fileName = fileName,
            uriString = uriString,
            fallbackPath = fallbackPath,
        )
    }

    fun stopRinging(context: Context, reason: String = "stopped_on_phone") {
        PhoneActionsExecutor.stopRinging(reason)
        markRinging(false)
        BrimdropForegroundService.dismissRingAlertNotification(context)
    }

    private fun reportRingStateAsync(deviceId: String?, ringing: Boolean, reason: String) {
        val target = deviceId ?: return
        internalScope.launch {
            engineMutex.withLock {
                runCatching {
                    activeClientLocked().reportRingState(target, ringing, reason)
                }
            }
        }
    }

    suspend fun publishPhoneTelemetry(context: Context): Result<DeviceTelemetryRecord?> =
        withContext(ioDispatcher) {
            val currentState = _uiState.value
            if (currentState.connectionStatus.state != FfiConnectionState.CONNECTED) {
                return@withContext Result.success(null)
            }
            val deviceId = currentState.selectedDeviceId
                ?: currentState.connectionStatus.activeDeviceId
                ?: return@withContext Result.success(null)
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val snap = PhoneActionsExecutor.readTelemetry(context)
                    val record = DeviceTelemetryRecord(
                        batteryPercent = snap.batteryPercent.toUByte(),
                        isCharging = snap.isCharging,
                        networkType = snap.networkType,
                        freeStorageMb = snap.freeStorageMb.toULong(),
                        updatedAtUnix = snap.updatedAtUnix.toULong(),
                    )
                    client.updateDeviceTelemetry(deviceId, record)
                    _uiState.update { it.copy(latestTelemetry = record) }
                    record
                }.recoverCatching { err ->
                    if (err is FfiException.NotConnected) null else throw err
                }
            }
        }

    suspend fun exportDiagnosticsJson(): String = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching { activeClientLocked().exportDiagnosticsJson() }.getOrDefault("{}")
        }
    }

    fun clearError() {
        _uiState.update { if (it.lastError == null) it else it.copy(lastError = null) }
    }

    suspend fun close() = withContext(ioDispatcher) {
        offerExpiryJobs.values.forEach { it.cancel() }
        offerExpiryJobs.clear()
        internalScope.cancel()
        engineMutex.withLock {
            nativeClient?.close()
            nativeClient = null
        }
    }

    /**
     * Refreshes repository UI state from the engine WITHOUT draining events (A1: single drain).
     * Never invokes `listRecentMedia` (P-A2: kills 384 KB/s thumbnail JNI churn), caches static
     * `receivedFilesDir`, and skips `_uiState` emission when unchanged.
     */
    private fun refreshLocked(
        client: BrimdropEngineClient,
        preDrainedEvents: List<CoreEvent> = emptyList(),
    ) {
        val current = _uiState.value
        val status = client.connectionStatus()
        val devices = client.listDevices()
        val currentSelected = current.selectedDeviceId
        val selectedId = when {
            currentSelected != null && devices.any { it.deviceId == currentSelected } -> currentSelected
            status.activeDeviceId != null && devices.any { it.deviceId == status.activeDeviceId } -> status.activeDeviceId
            else -> devices.firstOrNull()?.deviceId
        }
        val routes = if (selectedId != null) client.listRoutes(selectedId) else emptyList()
        val drained = preDrainedEvents

        val trusted = if (selectedId != null) {
            runCatching { client.isTrustedAutoAccept(selectedId) }.getOrDefault(false)
        } else {
            false
        }
        val telemetry = if (selectedId != null) {
            runCatching { client.getDeviceTelemetry(selectedId) }.getOrNull()
        } else {
            null
        }

        if (cachedReceivedFilesDir.isBlank()) {
            val dir = runCatching { client.receivedFilesDir() }.getOrDefault("")
            if (dir.isNotBlank()) cachedReceivedFilesDir = dir
        }

        val refreshedClipboardState = if (selectedId == null) {
            null
        } else if (
            current.clipboardState == null ||
            current.selectedDeviceId != selectedId ||
            drained.any { it.kind in CLIPBOARD_REFRESH_KINDS }
        ) {
            runCatching { client.clipboardState(selectedId) }.getOrNull()
        } else {
            current.clipboardState
        }

        val incomingClipboard = drained
            .lastOrNull { it.kind == FfiEventKind.CLIPBOARD_RECEIVED || it.kind == FfiEventKind.CLIPBOARD_SENT }
            ?.body

        val inboundTransfers = drained
            .filter { it.kind == FfiEventKind.FILE_RECEIVED }
            .mapNotNull { parseInboundTransferHistory(it) }

        val progressUpdates = drained
            .filter { it.kind == FfiEventKind.TRANSFER_PROGRESS }
            .mapNotNull { parseTransferProgressEvent(it) }

        var failedError: String? = null
        val deduplicatedIds = mutableSetOf<String>()
        val completedIds = buildSet {
            inboundTransfers.forEach {
                add(it.id)
                recordTerminalId(it.id)
            }
            drained.filter {
                it.kind == FfiEventKind.FILE_SENT ||
                    it.kind == FfiEventKind.TRANSFER_CANCELLED ||
                    it.kind == FfiEventKind.TRANSFER_FAILED
            }.forEach { ev ->
                val json = ev.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
                val tid = json?.optString("transfer_id")?.takeIf { it.isNotBlank() }
                tid?.let {
                    add(it)
                    recordTerminalId(it)
                }
                if (ev.kind == FfiEventKind.FILE_SENT && json?.optBoolean("deduplicated", false) == true && tid != null) {
                    deduplicatedIds.add(tid)
                    recordDeduplicatedId(tid)
                }
                json?.optString("prep_id")?.takeIf { it.isNotBlank() }?.let {
                    add(it)
                    recordTerminalId(it)
                }
                if (ev.kind == FfiEventKind.TRANSFER_FAILED) {
                    val reason = json?.optString("reason")?.takeIf { it.isNotBlank() }
                        ?: ev.body?.takeIf { it.isNotBlank() }
                    if (reason != null) {
                        failedError = if (reason.contains("declined", ignoreCase = true)) {
                            reason
                        } else {
                            "Transfer failed: $reason"
                        }
                    }
                }
            }
        }

        val updatedMediaCount = drained
            .lastOrNull { it.kind == FfiEventKind.RECENT_MEDIA_UPDATED }
            ?.title
            ?.substringBefore(' ')
            ?.toIntOrNull()

        val mergedEvents = if (drained.isEmpty()) {
            current.recentEvents
        } else {
            (drained.reversed() + current.recentEvents).take(40)
        }
        val baseTransfers = if (inboundTransfers.isEmpty()) {
            current.transferHistory
        } else {
            val existingIds = current.transferHistory.map { it.id }.toSet()
            val fresh = inboundTransfers.filter { it.id !in existingIds }
            if (fresh.isEmpty()) current.transferHistory else (fresh + current.transferHistory).take(50)
        }
        val mergedTransfers = if (deduplicatedIds.isEmpty()) {
            baseTransfers
        } else {
            baseTransfers.map { item ->
                if (item.id in deduplicatedIds && !item.deduplicated) item.copy(deduplicated = true) else item
            }
        }

        val activeMap = LinkedHashMap<String, ActiveTransferProgress>()
        current.activeTransfers.forEach { item ->
            if (item.id !in completedIds &&
                !isTerminalId(item.id) &&
                (item.prepId == null || (item.prepId !in completedIds && !isTerminalId(item.prepId)))
            ) {
                activeMap[item.id] = item
            }
        }
        for (upd in progressUpdates) {
            if (upd.id in completedIds || isTerminalId(upd.id)) continue
            if (upd.prepId != null && (upd.prepId in completedIds || isTerminalId(upd.prepId))) continue
            // Drop preparing placeholder by prep_id (and fallback fileName for local staging rows).
            if (!upd.isPreparing) {
                upd.prepId?.let { activeMap.remove(it) }
                val staleKeys = activeMap.values
                    .filter { it.isPreparing && (it.id == upd.prepId || it.fileName == upd.fileName) }
                    .map { it.id }
                staleKeys.forEach { activeMap.remove(it) }
            }
            activeMap[upd.id] = upd
        }

        val nextActiveTransfers = activeMap.values.toList()
        val nextState = current.copy(
            isDemoMode = demoModeFlag.get(),
            isTrustedAutoAccept = trusted,
            clipboardState = refreshedClipboardState,
            connectionStatus = status,
            pairedDevices = devices,
            selectedDeviceId = selectedId,
            routes = routes,
            recentEvents = mergedEvents,
            activeTransfers = nextActiveTransfers,
            transferHistory = mergedTransfers,
            lastClipboardText = incomingClipboard ?: current.lastClipboardText,
            latestTelemetry = telemetry ?: current.latestTelemetry,
            recentMediaCount = updatedMediaCount ?: current.recentMediaCount,
            receivedFilesDir = cachedReceivedFilesDir.ifBlank { current.receivedFilesDir },
            nativeUnavailableReason = if (demoModeFlag.get()) null else nativeInitError,
            lastError = failedError ?: current.lastError,
        )
        if (nextState != current) {
            _uiState.value = nextState
        }
    }

    private fun parseTransferProgressEvent(event: CoreEvent): ActiveTransferProgress? {
        val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?: return null
        val id = json.optString("transfer_id").takeIf { it.isNotBlank() } ?: return null
        val prepId = json.optString("prep_id").takeIf { it.isNotBlank() }
        val fileName = json.optString("file_name").takeIf { it.isNotBlank() }
            ?: event.title
            ?: "Transfer"
        val isInbound = json.optString("direction").equals("inbound", ignoreCase = true)
        val isPreparing = json.optString("phase").equals("preparing", ignoreCase = true)
        val done = json.optLong("bytes_transferred", 0L).coerceAtLeast(0L)
        val total = json.optLong("total_bytes", 0L).coerceAtLeast(0L)
        val mbps = json.optDouble("throughput_mbps", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0
        return ActiveTransferProgress(
            id = id,
            fileName = fileName,
            isInbound = isInbound,
            isPreparing = isPreparing,
            bytesTransferred = done,
            totalBytes = total,
            throughputMbps = mbps,
            prepId = prepId,
        )
    }

    private fun parseInboundTransferHistory(event: CoreEvent): TransferHistoryItem? {
        val fileName = event.title?.takeIf { it.isNotBlank() } ?: return null
        val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        val transferId = json?.optString("transfer_id")?.takeIf { it.isNotBlank() }
            ?: "rx-${event.eventId}"
        val fileSize = json?.optLong("file_size", 0L) ?: 0L
        val sha = json?.optString("sha256_hex")?.takeIf { it.isNotBlank() }
        val verified = json?.optBoolean("verified", true) ?: true
        val savedPath = json?.optString("saved_path")?.takeIf { it.isNotBlank() }
            ?: event.body?.takeIf { it.isNotBlank() }
        return TransferHistoryItem(
            id = transferId,
            label = fileName,
            isBatch = false,
            totalFiles = 1,
            deliveredFiles = 1,
            corruptFiles = 0,
            totalBytes = fileSize,
            sha256Preview = sha?.take(16),
            routeId = event.routeId ?: "iroh-quic",
            verified = verified,
            timestampUnix = event.timestampUnix.toLong(),
            isInbound = true,
            savedPath = savedPath,
        )
    }
}
