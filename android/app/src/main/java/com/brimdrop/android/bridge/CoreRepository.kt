package com.brimdrop.android.bridge

import android.content.Context
import com.brimdrop.android.service.ClipboardPrivacyGuard
import com.brimdrop.android.service.OtpFilter
import com.brimdrop.android.service.PhoneActionsExecutor
import com.brimdrop.android.service.BrimdropForegroundService
import com.brimdrop.android.service.BrimdropNotificationListener
import com.brimdrop.android.transfer.RecentMediaScanner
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
import org.json.JSONObject
import uniffi.brimdrop_ffi.BatchTransferReceipt
import uniffi.brimdrop_ffi.ConnectionStatus
import uniffi.brimdrop_ffi.CoreEvent
import uniffi.brimdrop_ffi.DeviceTelemetryRecord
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
)

data class CoreUiState(
    val isDemoMode: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isSyncEnabled: Boolean = false,
    val isRinging: Boolean = false,
    val isTrustedAutoAccept: Boolean = false,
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
    val latestTelemetry: DeviceTelemetryRecord? = null,
    val recentMediaCount: Int = 0,
    val receivedFilesDir: String = "",
    val droppedOtpCount: Int = 0,
    val nativeUnavailableReason: String? = null,
    val lastError: String? = null,
)

/**
 * Thread-safe bridge coordinating the real UniFFI Rust + iroh engine and built-in Demo Mode.
 * All FFI invocations are serialized through [engineMutex] on [ioDispatcher] so UI composables,
 * [BrimdropForegroundService], and [BrimdropNotificationListener] share consistent state safely.
 */
class CoreRepository(
    private val nativeFactory: () -> BrimdropEngineClient,
    private val demoClient: DemoBrimdropEngineClient = DemoBrimdropEngineClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialDemoMode: Boolean = false,
) {
    private val engineMutex = Mutex()
    private val demoModeFlag = AtomicBoolean(initialDemoMode)
    @Volatile
    private var nativeClient: BrimdropEngineClient? = null
    @Volatile
    private var nativeInitError: String? = null

    private val _uiState = MutableStateFlow(CoreUiState(isDemoMode = initialDemoMode))
    val uiState: StateFlow<CoreUiState> = _uiState.asStateFlow()

    val isDemoMode: Boolean
        get() = demoModeFlag.get()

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
                _uiState.update { it.copy(isSyncEnabled = false, isServiceRunning = false, lastError = null) }
                refreshLocked(client)
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    private fun ensureStartedLocked(client: BrimdropEngineClient) {
        if (client.connectionStatus().state == FfiConnectionState.STOPPED) {
            client.start()
            _uiState.update { it.copy(isSyncEnabled = true) }
        }
    }

    suspend fun connectDevice(deviceId: String): Result<RouteRecord> = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching {
                val client = activeClientLocked()
                ensureStartedLocked(client)
                val route = client.connectDevice(deviceId)
                _uiState.update { it.copy(selectedDeviceId = deviceId, lastError = null) }
                refreshLocked(client)
                route
            }.onFailure { err ->
                _uiState.update { it.copy(lastError = err.message) }
            }
        }
    }

    suspend fun receivedFilesDir(): String = withContext(ioDispatcher) {
        engineMutex.withLock {
            runCatching { activeClientLocked().receivedFilesDir() }.getOrDefault("")
        }
    }

    fun markServiceRunning(running: Boolean) {
        _uiState.update { it.copy(isServiceRunning = running) }
    }

    fun markRinging(ringing: Boolean) {
        _uiState.update { it.copy(isRinging = ringing) }
    }

    fun setNotificationMirroringEnabled(enabled: Boolean) {
        _uiState.update { it.copy(notificationMirroringEnabled = enabled) }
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
                    _uiState.update { it.copy(lastError = err.message) }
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
                    ensureStartedLocked(client)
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
                        isInbound = false,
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
                    ensureStartedLocked(client)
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

    /**
     * Dispatches incoming Mac companion actions (inline RemoteInput reply, dismiss, Find My Phone
     * alarm ring + Stop Ringing notification, safe OpenUrl, media controls, and Media Pull).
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
                        stopRinging(context)
                    } else {
                        val started = PhoneActionsExecutor.ringPhone(
                            context = context,
                            durationSecs = secs,
                            stop = false,
                            onStopped = {
                                markRinging(false)
                                BrimdropForegroundService.dismissRingAlertNotification(context)
                            },
                        )
                        if (started) {
                            markRinging(true)
                            BrimdropForegroundService.showRingAlertNotification(context, secs)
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
                    if (mediaId != null && targetDevice != null && recentMediaScanner != null) {
                        recentMediaScanner.handleMediaPullRequest(targetDevice, mediaId)
                    }
                }
                else -> Unit
            }
        }
    }

    fun stopRinging(context: Context) {
        PhoneActionsExecutor.stopRinging()
        markRinging(false)
        BrimdropForegroundService.dismissRingAlertNotification(context)
    }

    suspend fun publishPhoneTelemetry(context: Context): Result<DeviceTelemetryRecord?> =
        withContext(ioDispatcher) {
            engineMutex.withLock {
                runCatching {
                    val client = activeClientLocked()
                    val deviceId = _uiState.value.selectedDeviceId
                        ?: _uiState.value.connectionStatus.activeDeviceId
                        ?: return@runCatching null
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
        client: BrimdropEngineClient,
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
        val mediaCount = if (selectedId != null) {
            runCatching { client.listRecentMedia(selectedId).size }.getOrDefault(0)
        } else {
            0
        }
        val receivedDir = runCatching { client.receivedFilesDir() }.getOrDefault("")

        val incomingClipboard = drained
            .lastOrNull { it.kind == FfiEventKind.CLIPBOARD_RECEIVED || it.kind == FfiEventKind.CLIPBOARD_SENT }
            ?.body

        val inboundTransfers = drained
            .filter { it.kind == FfiEventKind.FILE_RECEIVED }
            .mapNotNull { parseInboundTransferHistory(it) }

        _uiState.update { current ->
            val mergedEvents = (drained.reversed() + current.recentEvents).take(40)
            val mergedTransfers = if (inboundTransfers.isEmpty()) {
                current.transferHistory
            } else {
                val existingIds = current.transferHistory.map { it.id }.toSet()
                val fresh = inboundTransfers.filter { it.id !in existingIds }
                (fresh + current.transferHistory).take(50)
            }
            current.copy(
                isDemoMode = demoModeFlag.get(),
                isTrustedAutoAccept = trusted,
                connectionStatus = status,
                pairedDevices = devices,
                selectedDeviceId = selectedId,
                routes = routes,
                recentEvents = mergedEvents,
                transferHistory = mergedTransfers,
                lastClipboardText = incomingClipboard ?: current.lastClipboardText,
                latestTelemetry = telemetry ?: current.latestTelemetry,
                recentMediaCount = if (mediaCount > 0) mediaCount else current.recentMediaCount,
                receivedFilesDir = receivedDir.ifBlank { current.receivedFilesDir },
                nativeUnavailableReason = if (demoModeFlag.get()) null else nativeInitError,
            )
        }
    }

    private fun parseInboundTransferHistory(event: CoreEvent): TransferHistoryItem? {
        val fileName = event.title?.takeIf { it.isNotBlank() } ?: return null
        val json = event.payloadJson?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        val transferId = json?.optString("transfer_id")?.takeIf { it.isNotBlank() }
            ?: "rx-${event.eventId}"
        val fileSize = json?.optLong("file_size", 0L) ?: 0L
        val sha = json?.optString("sha256_hex")?.takeIf { it.isNotBlank() }
        val verified = json?.optBoolean("verified", true) ?: true
        return TransferHistoryItem(
            id = transferId,
            label = "Received: $fileName",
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
        )
    }
}
