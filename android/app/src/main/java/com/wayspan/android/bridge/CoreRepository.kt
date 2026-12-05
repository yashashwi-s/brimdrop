package com.wayspan.android.bridge

import com.wayspan.android.service.OtpFilter
import com.wayspan.android.service.PhoneActionsExecutor
import com.wayspan.android.service.WayspanNotificationListener
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.wayspan_ffi.BatchTransferReceipt
import uniffi.wayspan_ffi.ConnectionStatus
import uniffi.wayspan_ffi.CoreEvent
import uniffi.wayspan_ffi.DeviceTelemetryRecord
import uniffi.wayspan_ffi.FfiConnectionState
import uniffi.wayspan_ffi.FfiEventKind
import uniffi.wayspan_ffi.FfiException
import uniffi.wayspan_ffi.FfiRoutePermissions
import uniffi.wayspan_ffi.LoopbackSelftestReport
import uniffi.wayspan_ffi.PairedDeviceRecord
import uniffi.wayspan_ffi.RouteRecord
import uniffi.wayspan_ffi.TransferReceipt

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
)

data class CoreUiState(
    val isDemoMode: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isSyncEnabled: Boolean = false,
    val notificationMirroringEnabled: Boolean = false,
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
    val transferHistory: List<TransferHistoryItem> = emptyList(),
    val lastSelftest: LoopbackSelftestReport? = null,
    val lastClipboardText: String? = null,
    val droppedOtpCount: Int = 0,
    val nativeUnavailableReason: String? = null,
    val lastError: String? = null,
)

/**
 * Thread-safe bridge coordinating the real UniFFI Rust + iroh engine and built-in Demo Mode.
 * All FFI invocations are serialized through [engineMutex] on [ioDispatcher] so UI composables,
 * [WayspanForegroundService], and [WayspanNotificationListener] share consistent state safely.
 */
class CoreRepository(
    private val nativeFactory: () -> WayspanEngineClient,
    private val demoClient: DemoWayspanEngineClient = DemoWayspanEngineClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialDemoMode: Boolean = false,
) {
    private val engineMutex = Mutex()
    private val demoModeFlag = AtomicBoolean(initialDemoMode)
    @Volatile
    private var nativeClient: WayspanEngineClient? = null
    @Volatile
    private var nativeInitError: String? = null

    private val _uiState = MutableStateFlow(CoreUiState(isDemoMode = initialDemoMode))
    val uiState: StateFlow<CoreUiState> = _uiState.asStateFlow()

    val isDemoMode: Boolean
        get() = demoModeFlag.get()

    private fun activeClientLocked(): WayspanEngineClient {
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

    suspend fun initialize(): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                refreshLocked(activeClientLocked())
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        nativeUnavailableReason = nativeInitError,
                        lastError = err.message ?: "Failed to initialize Wayspan core",
                    )
                }
            }
        }
    }

    suspend fun setDemoMode(enabled: Boolean): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                demoModeFlag.set(enabled)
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

    suspend fun startEngine(): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.start()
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
                _uiState.update { it.copy(isSyncEnabled = false, isServiceRunning = false, lastError = null) }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    fun markServiceRunning(running: Boolean) {
        _uiState.update { it.copy(isServiceRunning = running) }
    }

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        _uiState.update { it.copy(notificationMirroringEnabled = enabled) }
    }

    suspend fun notifyNetworkChanged(): Result<ConnectionStatus> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.notifyNetworkChanged()
                refreshLocked(client)
                client.connectionStatus()
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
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
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun redeemPairingUri(uri: String, deviceName: String = ""): Result<PairedDeviceRecord> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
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

    suspend fun sendClipboard(deviceId: String, text: String): Result<Unit> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                client.sendClipboard(deviceId, text)
                _uiState.update { it.copy(lastClipboardText = text, lastError = null) }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    /**
     * Forwards a non-OTP notification to the target paired Mac.
     * Enforces defense-in-depth OTP filtering BEFORE invoking FFI AND passes `isSensitiveOtp`
     * into the Rust core policy guard.
     */
    suspend fun forwardNotification(
        deviceId: String,
        packageName: String?,
        appName: String,
        title: String,
        body: String,
        isFlaggedSensitive: Boolean = false,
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
                client.sendNotification(
                    deviceId = deviceId,
                    appName = appName,
                    title = title,
                    body = body,
                    isSensitiveOtp = false,
                )
                refreshLocked(client)
                true
            }.recoverCatching { err ->
                if (err is FfiException.OtpBlocked) {
                    _uiState.update { it.copy(droppedOtpCount = it.droppedOtpCount + 1) }
                    false
                } else {
                    _uiState.update { it.copy(lastError = err.message) }
                    throw err
                }
            }
        }
    }

    suspend fun sendFile(deviceId: String, filePath: String): Result<TransferReceipt> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val receipt = client.sendFile(deviceId, filePath)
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
                    )
                    _uiState.update {
                        it.copy(
                            transferHistory = listOf(historyEntry) + it.transferHistory.take(49),
                            lastError = null,
                        )
                    }
                    refreshLocked(client)
                    receipt
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
            }
        }

    suspend fun sendPhotoBatch(deviceId: String, filePaths: List<String>): Result<BatchTransferReceipt> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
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
                    )
                    _uiState.update {
                        it.copy(
                            transferHistory = listOf(historyEntry) + it.transferHistory.take(49),
                            lastError = null,
                        )
                    }
                    refreshLocked(client)
                    receipt
                }.onFailure { err ->
                    _uiState.update { it.copy(lastError = err.message) }
                }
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

    suspend fun pollEvents(): List<CoreEvent> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                val newEvents = client.pollEvents()
                refreshLocked(client, preDrainedEvents = newEvents)
                newEvents
            }.getOrDefault(emptyList())
        }
    }

    /** Dispatches incoming Mac companion actions (inline reply, dismiss, ring, safe URL, media). */
    fun handleIncomingMacActionEvents(context: android.content.Context, events: List<CoreEvent>) {
        for (event in events) {
            when (event.kind) {
                FfiEventKind.NOTIFICATION_REPLY_RECEIVED -> {
                    val key = event.title.orEmpty()
                    val reply = event.body.orEmpty()
                    if (key.isNotEmpty() && reply.isNotEmpty()) {
                        WayspanNotificationListener.performInlineReply(key, reply)
                    }
                }
                FfiEventKind.NOTIFICATION_DISMISSED -> {
                    val key = event.title.orEmpty()
                    if (key.isNotEmpty()) {
                        WayspanNotificationListener.dismissMirroredNotification(key)
                    }
                }
                FfiEventKind.RING_PHONE_REQUESTED -> {
                    val stop = event.payloadJson?.contains("\"stop\":true") == true
                    val secs = event.body?.removeSuffix("s")?.toIntOrNull() ?: 20
                    PhoneActionsExecutor.ringPhone(context, secs, stop)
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
                else -> Unit
            }
        }
    }

    suspend fun publishPhoneTelemetry(context: android.content.Context): Result<Unit> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val deviceId = _uiState.value.selectedDeviceId
                        ?: _uiState.value.connectionStatus.activeDeviceId
                        ?: return@runCatching
                    val snap = PhoneActionsExecutor.readTelemetry(context)
                    client.updateDeviceTelemetry(
                        deviceId,
                        DeviceTelemetryRecord(
                            batteryPercent = snap.batteryPercent.toUByte(),
                            isCharging = snap.isCharging,
                            networkType = snap.networkType,
                            freeStorageMb = snap.freeStorageMb.toULong(),
                            updatedAtUnix = snap.updatedAtUnix.toULong(),
                        ),
                    )
                }
            }
        }

    suspend fun exportDiagnosticsJson(): String = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching { activeClientLocked().exportDiagnosticsJson() }.getOrDefault("{}")
        }
    }

    fun clearError() {
        _uiState.update { it.copy(lastError = null) }
    }

    suspend fun close() = withContext(ioDispatcher) {
        engineMutex.withLock {
            nativeClient?.close()
            nativeClient = null
        }
    }

    private fun refreshLocked(
        client: WayspanEngineClient,
        preDrainedEvents: List<CoreEvent>? = null,
    ) {
        val status = client.connectionStatus()
        val devices = client.listDevices()
        val currentSelected = _uiState.value.selectedDeviceId
        val selectedId = when {
            currentSelected != null && devices.any { it.deviceId == currentSelected } -> currentSelected
            status.activeDeviceId != null && devices.any { it.deviceId == status.activeDeviceId } -> status.activeDeviceId
            else -> devices.firstOrNull()?.deviceId
        }
        val routes = if (selectedId != null) client.listRoutes(selectedId) else emptyList()
        val drained = preDrainedEvents ?: client.pollEvents()

        val incomingClipboard = drained
            .lastOrNull { it.kind == FfiEventKind.CLIPBOARD_RECEIVED || it.kind == FfiEventKind.CLIPBOARD_SENT }
            ?.body

        _uiState.update { current ->
            val mergedEvents = (drained.reversed() + current.recentEvents).take(40)
            current.copy(
                isDemoMode = demoModeFlag.get(),
                connectionStatus = status,
                pairedDevices = devices,
                selectedDeviceId = selectedId,
                routes = routes,
                recentEvents = mergedEvents,
                lastClipboardText = incomingClipboard ?: current.lastClipboardText,
                nativeUnavailableReason = if (demoModeFlag.get()) null else nativeInitError,
            )
        }
    }
}
