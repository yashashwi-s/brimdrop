package com.brimdrop.android.bridge

import android.util.Log
import com.brimdrop.android.service.OtpFilter
import com.brimdrop.android.util.PairingUriParser
import com.brimdrop.android.util.PairingUriValidationResult
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import uniffi.brimdrop_ffi.BatchTransferReceipt
import uniffi.brimdrop_ffi.ClipboardHistoryRecord
import uniffi.brimdrop_ffi.ConnectionStatus
import uniffi.brimdrop_ffi.CoreEvent
import uniffi.brimdrop_ffi.DeviceTelemetryRecord
import uniffi.brimdrop_ffi.FfiClipboardState
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome
import uniffi.brimdrop_ffi.FfiConnectionState
import uniffi.brimdrop_ffi.FfiDeviceRole
import uniffi.brimdrop_ffi.FfiEventKind
import uniffi.brimdrop_ffi.FfiException
import uniffi.brimdrop_ffi.FfiFolderFileEntry
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.FfiRoutePermissions
import uniffi.brimdrop_ffi.FfiRouteStatus
import uniffi.brimdrop_ffi.LoopbackSelftestReport
import uniffi.brimdrop_ffi.PairedDeviceRecord
import uniffi.brimdrop_ffi.PairingOffer
import uniffi.brimdrop_ffi.RecentMediaRecord
import uniffi.brimdrop_ffi.RouteRecord
import uniffi.brimdrop_ffi.TransferProgressRecord
import uniffi.brimdrop_ffi.TransferReceipt
import uniffi.brimdrop_ffi.BrimdropEngine

/**
 * Clean abstraction over UniFFI `BrimdropEngine` so native device builds run the real Rust + iroh
 * core while JVM unit tests and Demo Mode execute cleanly without loading `.so` binaries.
 */
interface BrimdropEngineClient {
    fun start()
    fun startWithOptions(relayUrls: List<String>, localOnly: Boolean)
    fun stop()
    fun localNodeId(): String
    fun receivedFilesDir(): String
    fun connectDevice(deviceId: String): RouteRecord
    fun notifyNetworkChanged()
    fun notifySystemWake()
    fun createPairingQr(
        ttlSecs: ULong,
        lanAddrs: List<String>,
        tailscaleUrl: String?,
    ): PairingOffer
    fun redeemPairingUri(uri: String, deviceName: String): PairedDeviceRecord
    fun listDevices(): List<PairedDeviceRecord>
    fun revokeDevice(deviceId: String)
    fun listRoutes(deviceId: String): List<RouteRecord>
    fun reorderRoutes(deviceId: String, routeIds: List<String>): List<RouteRecord>
    fun setRoutePermissions(
        deviceId: String,
        routeId: String,
        perms: FfiRoutePermissions,
    ): RouteRecord
    fun addTailscaleRoute(deviceId: String, httpsUrl: String): RouteRecord
    fun recordRouteProbe(
        deviceId: String,
        routeId: String,
        reachable: Boolean,
        rttMs: Double?,
    ): RouteRecord
    fun sendNotification(
        deviceId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    )
    fun sendNotificationWithId(
        deviceId: String,
        notificationId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    )
    fun sendClipboard(deviceId: String, text: String)
    fun setLocalClipboard(
        deviceId: String,
        mimeType: String,
        text: String?,
        payloadB64: String?,
        updatedAtMs: Long,
    ): FfiClipboardSyncOutcome
    fun clipboardState(deviceId: String): FfiClipboardState?
    fun clipboardHistory(deviceId: String): List<ClipboardHistoryRecord>
    fun reportRingState(deviceId: String, ringing: Boolean, reason: String)
    fun respondToFileOffer(transferId: String, accept: Boolean): Boolean
    fun sendFile(deviceId: String, filePath: String): TransferReceipt
    fun sendFileFd(deviceId: String, fd: Int, displayName: String): TransferReceipt
    fun sendFolder(deviceId: String, folderPath: String): BatchTransferReceipt
    fun sendFolderEntries(
        deviceId: String,
        folderName: String,
        entries: List<FfiFolderFileEntry>,
    ): BatchTransferReceipt
    fun sendPhotoBatch(deviceId: String, filePaths: List<String>): BatchTransferReceipt
    fun cancelTransfer(transferId: String): Boolean
    fun activeTransfers(): List<TransferProgressRecord>
    fun refreshLanRoute(deviceId: String, lanAddr: String): RouteRecord
    fun publishRecentMedia(deviceId: String, items: List<RecentMediaRecord>)
    fun listRecentMedia(deviceId: String): List<RecentMediaRecord>
    fun pollEvents(): List<CoreEvent>
    fun waitForEvents(timeoutMs: Long): List<CoreEvent>
    fun enterIdleMode()
    fun exitIdleMode()
    fun connectionStatus(): ConnectionStatus
    fun runLocalLoopbackSelftest(): LoopbackSelftestReport
    fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord)
    fun getDeviceTelemetry(deviceId: String): DeviceTelemetryRecord?
    fun isTrustedAutoAccept(deviceId: String): Boolean
    fun setTrustedAutoAccept(deviceId: String, enabled: Boolean)
    fun exportDiagnosticsJson(): String
    fun close()
}

/**
 * Production native client wrapping the real Rust + iroh UniFFI `BrimdropEngine`.
 */
class NativeBrimdropEngineClient(
    private val dataDir: String,
    private val deviceName: String,
) : BrimdropEngineClient {

    private val lock = Any()
    @Volatile
    private var engine: BrimdropEngine? = null

    private fun requireEngine(): BrimdropEngine {
        val current = engine
        if (current != null && !current.uniffiIsDestroyed) return current
        synchronized(lock) {
            val again = engine
            if (again != null && !again.uniffiIsDestroyed) return again
            val created = BrimdropEngine(
                dataDir = dataDir,
                deviceName = deviceName,
                role = FfiDeviceRole.ANDROID_COMPANION,
            )
            engine = created
            return created
        }
    }

    override fun start() {
        requireEngine().start()
    }

    override fun startWithOptions(relayUrls: List<String>, localOnly: Boolean) {
        requireEngine().startWithOptions(relayUrls, localOnly)
    }

    override fun stop() {
        synchronized(lock) {
            engine?.takeIf { !it.uniffiIsDestroyed }?.stop()
        }
    }

    override fun localNodeId(): String = requireEngine().localNodeId()

    override fun receivedFilesDir(): String = requireEngine().receivedFilesDir()

    override fun connectDevice(deviceId: String): RouteRecord =
        requireEngine().connectDevice(deviceId)

    override fun notifyNetworkChanged() {
        requireEngine().notifyNetworkChanged()
    }

    override fun notifySystemWake() {
        requireEngine().notifySystemWake()
    }

    override fun createPairingQr(
        ttlSecs: ULong,
        lanAddrs: List<String>,
        tailscaleUrl: String?,
    ): PairingOffer = requireEngine().createPairingQr(ttlSecs, lanAddrs, tailscaleUrl)

    override fun redeemPairingUri(uri: String, deviceName: String): PairedDeviceRecord =
        requireEngine().redeemPairingUri(uri, deviceName)

    override fun listDevices(): List<PairedDeviceRecord> = requireEngine().listDevices()

    override fun revokeDevice(deviceId: String) {
        requireEngine().revokeDevice(deviceId)
    }

    override fun listRoutes(deviceId: String): List<RouteRecord> = requireEngine().listRoutes(deviceId)

    override fun reorderRoutes(deviceId: String, routeIds: List<String>): List<RouteRecord> =
        requireEngine().reorderRoutes(deviceId, routeIds)

    override fun setRoutePermissions(
        deviceId: String,
        routeId: String,
        perms: FfiRoutePermissions,
    ): RouteRecord = requireEngine().setRoutePermissions(deviceId, routeId, perms)

    override fun addTailscaleRoute(deviceId: String, httpsUrl: String): RouteRecord =
        requireEngine().addTailscaleRoute(deviceId, httpsUrl)

    override fun recordRouteProbe(
        deviceId: String,
        routeId: String,
        reachable: Boolean,
        rttMs: Double?,
    ): RouteRecord = requireEngine().recordRouteProbe(deviceId, routeId, reachable, rttMs)

    override fun sendNotification(
        deviceId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    ) {
        requireEngine().sendNotification(deviceId, appName, title, body, isSensitiveOtp)
    }

    override fun sendNotificationWithId(
        deviceId: String,
        notificationId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    ) {
        requireEngine().sendNotificationWithId(
            deviceId,
            notificationId,
            appName,
            title,
            body,
            isSensitiveOtp,
        )
    }

    override fun sendClipboard(deviceId: String, text: String) {
        requireEngine().sendClipboard(deviceId, text)
    }

    override fun setLocalClipboard(
        deviceId: String,
        mimeType: String,
        text: String?,
        payloadB64: String?,
        updatedAtMs: Long,
    ): FfiClipboardSyncOutcome =
        requireEngine().setLocalClipboard(deviceId, mimeType, text, payloadB64, updatedAtMs)

    override fun clipboardState(deviceId: String): FfiClipboardState? =
        requireEngine().clipboardState(deviceId)

    override fun clipboardHistory(deviceId: String): List<ClipboardHistoryRecord> =
        requireEngine().clipboardHistory(deviceId)

    override fun reportRingState(deviceId: String, ringing: Boolean, reason: String) {
        requireEngine().reportRingState(deviceId, ringing, reason)
    }

    override fun respondToFileOffer(transferId: String, accept: Boolean): Boolean =
        requireEngine().respondToFileOffer(transferId, accept)

    override fun sendFile(deviceId: String, filePath: String): TransferReceipt =
        requireEngine().sendFile(deviceId, filePath)

    override fun sendFileFd(deviceId: String, fd: Int, displayName: String): TransferReceipt =
        requireEngine().sendFileFd(deviceId, fd, displayName)

    override fun sendFolder(deviceId: String, folderPath: String): BatchTransferReceipt =
        requireEngine().sendFolder(deviceId, folderPath)

    override fun sendFolderEntries(
        deviceId: String,
        folderName: String,
        entries: List<FfiFolderFileEntry>,
    ): BatchTransferReceipt = requireEngine().sendFolderEntries(deviceId, folderName, entries)

    override fun sendPhotoBatch(deviceId: String, filePaths: List<String>): BatchTransferReceipt =
        requireEngine().sendPhotoBatch(deviceId, filePaths)

    override fun cancelTransfer(transferId: String): Boolean =
        requireEngine().cancelTransfer(transferId)

    override fun activeTransfers(): List<TransferProgressRecord> =
        requireEngine().activeTransfers()

    override fun refreshLanRoute(deviceId: String, lanAddr: String): RouteRecord =
        requireEngine().refreshLanRoute(deviceId, lanAddr)

    override fun publishRecentMedia(deviceId: String, items: List<RecentMediaRecord>) {
        requireEngine().publishRecentMedia(deviceId, items)
    }

    override fun listRecentMedia(deviceId: String): List<RecentMediaRecord> =
        requireEngine().listRecentMedia(deviceId)

    override fun pollEvents(): List<CoreEvent> = requireEngine().pollEvents()

    override fun waitForEvents(timeoutMs: Long): List<CoreEvent> =
        requireEngine().waitForEvents(timeoutMs.coerceAtLeast(0L).toULong())

    override fun enterIdleMode() {
        requireEngine().enterIdleMode()
    }

    override fun exitIdleMode() {
        requireEngine().exitIdleMode()
    }

    override fun connectionStatus(): ConnectionStatus = requireEngine().connectionStatus()

    override fun runLocalLoopbackSelftest(): LoopbackSelftestReport =
        requireEngine().runLocalLoopbackSelftest()

    override fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord) {
        requireEngine().updateDeviceTelemetry(deviceId, telemetry)
    }

    override fun getDeviceTelemetry(deviceId: String): DeviceTelemetryRecord? =
        requireEngine().getDeviceTelemetry(deviceId)

    override fun isTrustedAutoAccept(deviceId: String): Boolean =
        requireEngine().isTrustedAutoAccept(deviceId)

    override fun setTrustedAutoAccept(deviceId: String, enabled: Boolean) {
        requireEngine().setTrustedAutoAccept(deviceId, enabled)
    }

    override fun exportDiagnosticsJson(): String = requireEngine().exportDiagnosticsJson()

    override fun close() {
        synchronized(lock) {
            try {
                engine?.close()
            } catch (e: Throwable) {
                Log.w("BrimdropCore", "Failed to close native BrimdropEngine cleanly: ${e.message}")
            } finally {
                engine = null
            }
        }
    }
}

/**
 * Deterministic in-memory Demo Mode engine implementing the exact Brimdrop core policy semantics:
 * - Pre-paired Demo MacBook Pro + live pairing redemption & revocation
 * - Exact-permutation route priority reordering
 * - Unreachable-LAN skip-then-retry-last failover policy
 * - Per-route permission enforcement (notifications / clipboard / files)
 * - Explicit OTP notification rejection (OtpBlocked)
 * - Telemetry, Recent Media strip, Trusted Auto-Accept, Zero-PII diagnostics & SHA-256 receipts
 */
class DemoBrimdropEngineClient(
    private val clockUnixSecs: () -> Long = { System.currentTimeMillis() / 1000L },
) : BrimdropEngineClient {

    companion object {
        const val DEMO_LOCAL_NODE_ID =
            "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        const val DEMO_MAC_DEVICE_ID = "demo-macbook-pro"
        const val DEMO_MAC_NODE_ID =
            "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a0"
        const val DEMO_RECEIVED_DIR = "/data/user/0/com.brimdrop.android/files/brimdrop_core/Received"
    }

    private val lock = Any()
    private val eventIdCounter = AtomicLong(0)
    private var state: FfiConnectionState = FfiConnectionState.CONNECTED
    private var activeDeviceId: String? = DEMO_MAC_DEVICE_ID
    private var lastReconnectMs: ULong? = 2UL
    private var localOnlyMode: Boolean = false
    private val devices = LinkedHashMap<String, PairedDeviceRecord>()
    private val routesByDevice = LinkedHashMap<String, MutableList<RouteRecord>>()
    private val telemetryByDevice = LinkedHashMap<String, DeviceTelemetryRecord>()
    private val recentMediaByDevice = LinkedHashMap<String, List<RecentMediaRecord>>()
    private val trustedAutoAcceptByDevice = LinkedHashMap<String, Boolean>()
    private val clipboardStateByDevice = LinkedHashMap<String, FfiClipboardState>()
    private val clipboardHistoryByDevice = LinkedHashMap<String, MutableList<ClipboardHistoryRecord>>()
    private val consumedTokens = HashSet<String>()
    private val events = ArrayDeque<CoreEvent>()
    private var idleMode: Boolean = false

    init {
        synchronized(lock) {
            seedDemoMac()
        }
    }

    private fun seedDemoMac() {
        val now = clockUnixSecs().toULong()
        val fullPerms = FfiRoutePermissions(notifications = true, clipboard = true, files = true)
        devices[DEMO_MAC_DEVICE_ID] = PairedDeviceRecord(
            deviceId = DEMO_MAC_DEVICE_ID,
            nodeId = DEMO_MAC_NODE_ID,
            deviceName = "MacBook Pro (Demo)",
            role = FfiDeviceRole.MAC_HOST,
            pairedAtUnix = now,
            lastSeenUnix = now,
            revoked = false,
            defaultPermissions = fullPerms,
        )
        trustedAutoAcceptByDevice[DEMO_MAC_DEVICE_ID] = true
        telemetryByDevice[DEMO_MAC_DEVICE_ID] = DeviceTelemetryRecord(
            batteryPercent = 87u,
            isCharging = false,
            networkType = "Wi-Fi",
            freeStorageMb = 48_320UL,
            updatedAtUnix = now,
        )
        routesByDevice[DEMO_MAC_DEVICE_ID] = mutableListOf(
            RouteRecord(
                routeId = "lan-direct-1",
                kind = FfiRouteKind.LAN_DIRECT,
                endpoint = "192.168.1.42:54321",
                userPriority = 0u,
                status = FfiRouteStatus.ACTIVE,
                ewmaRttMs = 2.1,
                ewmaThroughputMbps = 55.6,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(true, true, true),
            ),
            RouteRecord(
                routeId = "tailscale-https-1",
                kind = FfiRouteKind.TAILSCALE_HTTPS,
                endpoint = "https://macbook-pro.tailnet.ts.net",
                userPriority = 1u,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 14.8,
                ewmaThroughputMbps = 48.0,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(true, true, true),
            ),
            RouteRecord(
                routeId = "iroh-direct-1",
                kind = FfiRouteKind.IROH_DIRECT,
                endpoint = "iroh://direct/$DEMO_MAC_NODE_ID",
                userPriority = 2u,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 24.5,
                ewmaThroughputMbps = 39.4,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(true, true, true),
            ),
            RouteRecord(
                routeId = "iroh-relay-1",
                kind = FfiRouteKind.IROH_RELAY,
                endpoint = "https://relay.brimdrop.app",
                userPriority = 3u,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 58.0,
                ewmaThroughputMbps = 14.2,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(true, true, false),
            ),
        )
        pushEvent(
            kind = FfiEventKind.ENGINE_STARTED,
            deviceId = DEMO_MAC_DEVICE_ID,
            routeId = "lan-direct-1",
            title = "Demo Mode Active",
            body = "Connected to MacBook Pro (Demo) via LAN Direct",
        )
    }

    override fun start() {
        startWithOptions(emptyList(), localOnly = false)
    }

    override fun startWithOptions(relayUrls: List<String>, localOnly: Boolean) {
        synchronized(lock) {
            localOnlyMode = localOnly
            state = if (activeDeviceId != null) FfiConnectionState.CONNECTED else FfiConnectionState.IDLE
            pushEvent(
                FfiEventKind.ENGINE_STARTED,
                activeDeviceId,
                activeRouteLocked()?.routeId,
                "Demo Engine Started",
                if (localOnly) "local_only=true" else "production-simulated",
            )
        }
    }

    override fun stop() {
        synchronized(lock) {
            state = FfiConnectionState.STOPPED
            pushEvent(FfiEventKind.ENGINE_STOPPED, activeDeviceId, null, "Demo Engine Stopped", null)
            (lock as Object).notifyAll()
        }
    }

    override fun localNodeId(): String = DEMO_LOCAL_NODE_ID

    override fun receivedFilesDir(): String = DEMO_RECEIVED_DIR

    override fun connectDevice(deviceId: String): RouteRecord = synchronized(lock) {
        val dev = devices[deviceId]
        if (dev == null || dev.revoked) {
            throw FfiException.SessionException("Device '$deviceId' is not paired or has been revoked.")
        }
        val routes = routesByDevice[deviceId]
            ?: throw FfiException.RouteException("No routes registered for device '$deviceId'.")
        electActiveRouteLocked(routes)
        val elected = routes.firstOrNull { it.status == FfiRouteStatus.ACTIVE }
            ?: throw FfiException.RouteException("No available route for device '$deviceId'.")
        activeDeviceId = deviceId
        state = FfiConnectionState.CONNECTED
        lastReconnectMs = 2UL
        pushEvent(
            FfiEventKind.ROUTE_UPDATED,
            deviceId,
            elected.routeId,
            "Connected via ${elected.kind.name}",
            elected.endpoint,
        )
        elected.copy()
    }

    override fun notifyNetworkChanged() {
        synchronized(lock) {
            for ((_, routeList) in routesByDevice) {
                for (i in routeList.indices) {
                    val r = routeList[i]
                    if (r.status == FfiRouteStatus.SKIPPED || r.status == FfiRouteStatus.FAILED) {
                        routeList[i] = r.copy(status = FfiRouteStatus.REACHABLE, consecutiveFailures = 0u)
                    }
                }
                electActiveRouteLocked(routeList)
            }
            lastReconnectMs = 2UL
            state = if (activeDeviceId != null) FfiConnectionState.CONNECTED else FfiConnectionState.IDLE
            pushEvent(
                FfiEventKind.NETWORK_CHANGED,
                activeDeviceId,
                activeRouteLocked()?.routeId,
                "Network changed (Demo)",
                "Cleared skipped route backoff and re-evaluated LAN priority",
            )
        }
    }

    override fun notifySystemWake() {
        synchronized(lock) {
            lastReconnectMs = 2UL
            state = if (activeDeviceId != null) FfiConnectionState.CONNECTED else FfiConnectionState.IDLE
            pushEvent(
                FfiEventKind.SYSTEM_WAKE,
                activeDeviceId,
                activeRouteLocked()?.routeId,
                "System wake recovery (Demo)",
                "Recovered in 2 ms",
            )
        }
    }

    override fun createPairingQr(
        ttlSecs: ULong,
        lanAddrs: List<String>,
        tailscaleUrl: String?,
    ): PairingOffer {
        val now = clockUnixSecs()
        val exp = now + ttlSecs.toLong().coerceIn(10L, 900L)
        val token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        val lanParam = lanAddrs.joinToString(",") { "&lan=$it" }
        val tsParam = tailscaleUrl?.let { "&ts=$it" }.orEmpty()
        return PairingOffer(
            uri = "brimdrop://pair?v=1&node=$DEMO_LOCAL_NODE_ID&token=$token&exp=$exp&name=Android%20Demo$lanParam$tsParam",
            tokenId = "demo-${UUID.randomUUID().toString().take(8)}",
            expiresAtUnix = exp.toULong(),
        )
    }

    override fun redeemPairingUri(uri: String, deviceName: String): PairedDeviceRecord {
        val now = clockUnixSecs()
        val parsed = when (val result = PairingUriParser.parse(uri, now)) {
            is PairingUriValidationResult.Valid -> result.payload
            is PairingUriValidationResult.Invalid -> throw FfiException.PairingException(result.reason)
        }

        synchronized(lock) {
            if (!consumedTokens.add(parsed.token)) {
                throw FfiException.PairingException("Pairing token already consumed (single-use enforced).")
            }
            val id = "mac-${parsed.nodeId.take(10)}"
            val label = deviceName.trim().ifEmpty { parsed.deviceName }
            val perms = FfiRoutePermissions(notifications = true, clipboard = true, files = true)
            val record = PairedDeviceRecord(
                deviceId = id,
                nodeId = parsed.nodeId,
                deviceName = label,
                role = FfiDeviceRole.MAC_HOST,
                pairedAtUnix = now.toULong(),
                lastSeenUnix = now.toULong(),
                revoked = false,
                defaultPermissions = perms,
            )
            devices[id] = record
            trustedAutoAcceptByDevice[id] = false

            val routes = mutableListOf<RouteRecord>()
            var prio = 0u
            parsed.lanAddrs.forEachIndexed { idx, lan ->
                routes += RouteRecord(
                    routeId = "lan-$idx-${id.takeLast(4)}",
                    kind = FfiRouteKind.LAN_DIRECT,
                    endpoint = lan,
                    userPriority = prio++,
                    status = FfiRouteStatus.REACHABLE,
                    ewmaRttMs = 3.1,
                    ewmaThroughputMbps = 55.0,
                    consecutiveFailures = 0u,
                    learnedAfterPairing = false,
                    permissions = perms.copy(),
                )
            }
            parsed.tailscaleUrl?.let { ts ->
                routes += RouteRecord(
                    routeId = "ts-${id.takeLast(4)}",
                    kind = FfiRouteKind.TAILSCALE_HTTPS,
                    endpoint = ts,
                    userPriority = prio++,
                    status = FfiRouteStatus.REACHABLE,
                    ewmaRttMs = 19.0,
                    ewmaThroughputMbps = 45.0,
                    consecutiveFailures = 0u,
                    learnedAfterPairing = false,
                    permissions = perms.copy(),
                )
            }
            routes += RouteRecord(
                routeId = "iroh-direct-${id.takeLast(4)}",
                kind = FfiRouteKind.IROH_DIRECT,
                endpoint = "iroh://direct/${parsed.nodeId}",
                userPriority = prio++,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 28.0,
                ewmaThroughputMbps = 38.0,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = perms.copy(),
            )
            routes += RouteRecord(
                routeId = "iroh-relay-${id.takeLast(4)}",
                kind = FfiRouteKind.IROH_RELAY,
                endpoint = parsed.relayUrl ?: "https://relay.brimdrop.app",
                userPriority = prio,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 68.0,
                ewmaThroughputMbps = 12.0,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(notifications = true, clipboard = true, files = false),
            )
            electActiveRouteLocked(routes)
            routesByDevice[id] = routes
            activeDeviceId = id
            state = FfiConnectionState.CONNECTED
            pushEvent(
                FfiEventKind.DEVICE_PAIRED,
                id,
                routes.firstOrNull { it.status == FfiRouteStatus.ACTIVE }?.routeId,
                "Paired with $label",
                "${routes.size} routes configured",
            )
            return record
        }
    }

    override fun listDevices(): List<PairedDeviceRecord> = synchronized(lock) {
        devices.values.filter { !it.revoked }.toList()
    }

    override fun revokeDevice(deviceId: String) {
        synchronized(lock) {
            val existing = devices[deviceId]
                ?: throw FfiException.SessionException("Unknown device '$deviceId'")
            devices[deviceId] = existing.copy(revoked = true)
            if (activeDeviceId == deviceId) {
                activeDeviceId = devices.values.firstOrNull { !it.revoked }?.deviceId
                if (activeDeviceId == null) {
                    state = FfiConnectionState.IDLE
                }
            }
            pushEvent(FfiEventKind.DEVICE_REVOKED, deviceId, null, "Revoked ${existing.deviceName}", null)
        }
    }

    override fun listRoutes(deviceId: String): List<RouteRecord> = synchronized(lock) {
        routesByDevice[deviceId]?.map { it.copy() } ?: emptyList()
    }

    override fun reorderRoutes(deviceId: String, routeIds: List<String>): List<RouteRecord> {
        synchronized(lock) {
            val existing = routesByDevice[deviceId]
                ?: throw FfiException.RouteException("No routes found for device '$deviceId'")
            val existingIds = existing.map { it.routeId }
            if (routeIds.size != existingIds.size || routeIds.toSet() != existingIds.toSet()) {
                throw FfiException.InvalidInput(
                    "reorderRoutes requires an exact permutation of saved route IDs.",
                )
            }
            val byId = existing.associateBy { it.routeId }
            val reordered = routeIds.mapIndexed { index, id ->
                byId.getValue(id).copy(userPriority = index.toUInt())
            }.toMutableList()
            electActiveRouteLocked(reordered)
            routesByDevice[deviceId] = reordered
            pushEvent(
                FfiEventKind.ROUTE_UPDATED,
                deviceId,
                reordered.firstOrNull { it.status == FfiRouteStatus.ACTIVE }?.routeId,
                "Route priority updated",
                null,
            )
            return reordered.map { it.copy() }
        }
    }

    override fun setRoutePermissions(
        deviceId: String,
        routeId: String,
        perms: FfiRoutePermissions,
    ): RouteRecord {
        synchronized(lock) {
            val routes = routesByDevice[deviceId]
                ?: throw FfiException.RouteException("No routes for device '$deviceId'")
            val idx = routes.indexOfFirst { it.routeId == routeId }
            if (idx < 0) {
                throw FfiException.RouteException("Route '$routeId' not found")
            }
            val updated = routes[idx].copy(permissions = perms.copy())
            routes[idx] = updated
            pushEvent(FfiEventKind.ROUTE_UPDATED, deviceId, routeId, "Route permissions updated", null)
            return updated.copy()
        }
    }

    override fun addTailscaleRoute(deviceId: String, httpsUrl: String): RouteRecord {
        val normalized = PairingUriParser.validateTailscaleHttpsUrl(httpsUrl).getOrElse {
            throw FfiException.RouteException(it.message ?: "Invalid Tailscale HTTPS URL")
        }
        synchronized(lock) {
            val routes = routesByDevice.getOrPut(deviceId) { mutableListOf() }
            val existingIdx = routes.indexOfFirst {
                it.kind == FfiRouteKind.TAILSCALE_HTTPS && it.endpoint.equals(normalized, ignoreCase = true)
            }
            if (existingIdx >= 0) {
                return routes[existingIdx].copy()
            }
            val record = RouteRecord(
                routeId = "tailscale-${routes.size + 1}",
                kind = FfiRouteKind.TAILSCALE_HTTPS,
                endpoint = normalized,
                userPriority = routes.size.toUInt(),
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 16.5,
                ewmaThroughputMbps = 52.0,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(notifications = true, clipboard = true, files = true),
            )
            routes.add(record)
            electActiveRouteLocked(routes)
            pushEvent(FfiEventKind.ROUTE_UPDATED, deviceId, record.routeId, "Tailscale HTTPS route added", normalized)
            return record.copy()
        }
    }

    override fun recordRouteProbe(
        deviceId: String,
        routeId: String,
        reachable: Boolean,
        rttMs: Double?,
    ): RouteRecord {
        synchronized(lock) {
            val routes = routesByDevice[deviceId]
                ?: throw FfiException.RouteException("No routes for device '$deviceId'")
            val idx = routes.indexOfFirst { it.routeId == routeId }
            if (idx < 0) {
                throw FfiException.RouteException("Route '$routeId' not found")
            }
            val current = routes[idx]
            val updated = if (reachable) {
                val nextRtt = when {
                    rttMs == null -> current.ewmaRttMs
                    current.ewmaRttMs == null -> rttMs
                    else -> 0.3 * rttMs + 0.7 * current.ewmaRttMs!!
                }
                current.copy(
                    status = FfiRouteStatus.REACHABLE,
                    ewmaRttMs = nextRtt,
                    consecutiveFailures = 0u,
                )
            } else {
                val nextStatus = if (current.kind == FfiRouteKind.LAN_DIRECT) {
                    FfiRouteStatus.SKIPPED
                } else {
                    FfiRouteStatus.FAILED
                }
                current.copy(
                    status = nextStatus,
                    consecutiveFailures = current.consecutiveFailures + 1u,
                )
            }
            routes[idx] = updated
            electActiveRouteLocked(routes)
            val result = routes[idx]
            pushEvent(
                FfiEventKind.ROUTE_UPDATED,
                deviceId,
                routeId,
                if (reachable) "Route reachable (${result.kind.name})" else "Route unreachable -> ${result.status.name}",
                null,
            )
            return result.copy()
        }
    }

    override fun sendNotification(
        deviceId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    ) {
        sendNotificationWithId(
            deviceId = deviceId,
            notificationId = "demo-notif-${eventIdCounter.incrementAndGet()}",
            appName = appName,
            title = title,
            body = body,
            isSensitiveOtp = isSensitiveOtp,
        )
    }

    override fun sendNotificationWithId(
        deviceId: String,
        notificationId: String,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Boolean,
    ) {
        if (isSensitiveOtp || OtpFilter.evaluate(null, title, body, isFlaggedSensitive = false).shouldDrop) {
            throw FfiException.OtpBlocked("OTP / sensitive notifications are explicitly dropped by Brimdrop.")
        }
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.notifications }
            pushEvent(
                FfiEventKind.NOTIFICATION_SENT,
                deviceId,
                route.routeId,
                "$appName: $title",
                body,
                payloadJson = """{"notification_id":"$notificationId","app_name":"$appName"}""",
            )
        }
    }

    override fun sendClipboard(deviceId: String, text: String) {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.clipboard }
            val nowMs = clockUnixSecs() * 1000L
            val sha = sha256Hex(text.toByteArray(Charsets.UTF_8))
            clipboardStateByDevice[deviceId] = FfiClipboardState(
                mimeType = "text/plain",
                preview = text.take(120),
                sha256Hex = sha,
                updatedAtMs = nowMs,
                originIsLocal = true,
                peerInSync = true,
                lastSyncedAtMs = nowMs,
            )
            pushEvent(
                FfiEventKind.CLIPBOARD_SENT,
                deviceId,
                route.routeId,
                "Clipboard synced",
                text,
            )
        }
    }

    override fun setLocalClipboard(
        deviceId: String,
        mimeType: String,
        text: String?,
        payloadB64: String?,
        updatedAtMs: Long,
    ): FfiClipboardSyncOutcome {
        synchronized(lock) {
            val material = (text ?: payloadB64 ?: "").toByteArray(Charsets.UTF_8)
            val sha = sha256Hex(material)
            val existing = clipboardStateByDevice[deviceId]
            if (existing != null && existing.sha256Hex == sha) {
                return FfiClipboardSyncOutcome.UNCHANGED
            }
            val preview = text?.take(120) ?: "[$mimeType]"
            val historyList = clipboardHistoryByDevice.getOrPut(deviceId) { mutableListOf() }
            if (historyList.size >= 10) historyList.removeAt(0)
            historyList.add(
                ClipboardHistoryRecord(
                    id = "clip-${UUID.randomUUID().toString().take(8)}",
                    mimeType = mimeType,
                    text = text,
                    payloadB64 = payloadB64,
                    sha256Hex = sha,
                    timestampUnix = (updatedAtMs.coerceAtLeast(0L) / 1000L).toULong(),
                ),
            )
            if (state != FfiConnectionState.CONNECTED) {
                clipboardStateByDevice[deviceId] = FfiClipboardState(
                    mimeType = mimeType,
                    preview = preview,
                    sha256Hex = sha,
                    updatedAtMs = updatedAtMs,
                    originIsLocal = true,
                    peerInSync = false,
                    lastSyncedAtMs = null,
                )
                return FfiClipboardSyncOutcome.PENDING_OFFLINE
            }
            val route = requireActiveRouteForScopeLocked(deviceId) { it.clipboard }
            clipboardStateByDevice[deviceId] = FfiClipboardState(
                mimeType = mimeType,
                preview = preview,
                sha256Hex = sha,
                updatedAtMs = updatedAtMs,
                originIsLocal = true,
                peerInSync = true,
                lastSyncedAtMs = updatedAtMs,
            )
            pushEvent(
                FfiEventKind.CLIPBOARD_SENT,
                deviceId,
                route.routeId,
                "Clipboard synced",
                text ?: "[$mimeType]",
            )
            return FfiClipboardSyncOutcome.SENT
        }
    }

    override fun clipboardState(deviceId: String): FfiClipboardState? = synchronized(lock) {
        clipboardStateByDevice[deviceId]?.copy()
    }

    override fun clipboardHistory(deviceId: String): List<ClipboardHistoryRecord> = synchronized(lock) {
        clipboardHistoryByDevice[deviceId]?.asReversed()?.map { it.copy() } ?: emptyList()
    }

    internal fun seedRemoteClipboardHistoryForTest(
        deviceId: String = DEMO_MAC_DEVICE_ID,
        record: ClipboardHistoryRecord,
    ) {
        synchronized(lock) {
            val historyList = clipboardHistoryByDevice.getOrPut(deviceId) { mutableListOf() }
            if (historyList.size >= 10) historyList.removeAt(0)
            historyList.add(record)
            val nowMs = (record.timestampUnix.toLong() * 1000L).coerceAtLeast(1_000L)
            clipboardStateByDevice[deviceId] = FfiClipboardState(
                mimeType = record.mimeType,
                preview = record.text?.take(120) ?: "[${record.mimeType}]",
                sha256Hex = record.sha256Hex,
                updatedAtMs = nowMs,
                originIsLocal = false,
                peerInSync = true,
                lastSyncedAtMs = nowMs,
            )
        }
    }

    override fun reportRingState(deviceId: String, ringing: Boolean, reason: String) {
        synchronized(lock) {
            if (state != FfiConnectionState.CONNECTED) {
                throw FfiException.NotConnected("Not connected to '$deviceId'.")
            }
            pushEvent(
                FfiEventKind.RING_STATE_CHANGED,
                deviceId,
                activeRouteLocked()?.routeId,
                if (ringing) "Ringing" else "Stopped",
                reason,
                payloadJson = """{"ringing":$ringing,"reason":"$reason"}""",
            )
        }
    }

    override fun respondToFileOffer(transferId: String, accept: Boolean): Boolean = true

    override fun sendFile(deviceId: String, filePath: String): TransferReceipt {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            val file = File(filePath)
            val fileName = file.name.ifBlank { "demo-file.bin" }
            val (size, sha) = computeFileSizeAndSha256(file, filePath)
            val chunkSize = 262_144L
            val chunks = ((size + chunkSize - 1L) / chunkSize).coerceAtLeast(1L).toUInt()
            val receipt = TransferReceipt(
                transferId = "tx-${UUID.randomUUID().toString().take(8)}",
                fileName = fileName,
                fileSize = size.toULong(),
                totalChunks = chunks,
                sha256Hex = sha,
                routeId = route.routeId,
                delivered = true,
            )
            pushEvent(
                FfiEventKind.FILE_SENT,
                deviceId,
                route.routeId,
                fileName,
                "$size bytes (SHA-256 ${sha.take(12)}…)",
                payloadJson = """{"transfer_id":"${receipt.transferId}","file_name":"$fileName","file_size":$size,"sha256_hex":"$sha","direction":"outbound"}""",
            )
            return receipt
        }
    }

    override fun sendFileFd(deviceId: String, fd: Int, displayName: String): TransferReceipt {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            val safeName = displayName.ifBlank { "demo-file.bin" }
            val sha = sha256Hex("fd:$fd:$safeName".toByteArray(Charsets.UTF_8))
            val size = 1_048_576L
            val receipt = TransferReceipt(
                transferId = "tx-${UUID.randomUUID().toString().take(8)}",
                fileName = safeName,
                fileSize = size.toULong(),
                totalChunks = 4u,
                sha256Hex = sha,
                routeId = route.routeId,
                delivered = true,
            )
            pushEvent(
                FfiEventKind.FILE_SENT,
                deviceId,
                route.routeId,
                safeName,
                "$size bytes (SHA-256 ${sha.take(12)}…)",
                payloadJson = """{"transfer_id":"${receipt.transferId}","file_name":"$safeName","file_size":$size,"sha256_hex":"$sha","direction":"outbound"}""",
            )
            return receipt
        }
    }

    override fun sendPhotoBatch(deviceId: String, filePaths: List<String>): BatchTransferReceipt {
        if (filePaths.isEmpty()) {
            throw FfiException.InvalidInput("Photo batch must contain at least one file.")
        }
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            var totalBytes = 0L
            for (path in filePaths) {
                val file = File(path)
                totalBytes += if (file.exists() && file.isFile) file.length() else 1_450_000L
            }
            val receipt = BatchTransferReceipt(
                batchId = "batch-${UUID.randomUUID().toString().take(8)}",
                totalFiles = filePaths.size.toUInt(),
                totalBytes = totalBytes.toULong(),
                deliveredFiles = filePaths.size.toUInt(),
                corruptFiles = 0u,
                routeId = route.routeId,
            )
            pushEvent(
                FfiEventKind.BATCH_COMPLETED,
                deviceId,
                route.routeId,
                "Photo batch ${receipt.batchId}",
                "${filePaths.size} photos verified (0 corrupt)",
            )
            return receipt
        }
    }

    override fun sendFolder(deviceId: String, folderPath: String): BatchTransferReceipt {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            val root = File(folderPath)
            val files = if (root.isDirectory) {
                root.walkTopDown().filter { it.isFile && it.name != ".DS_Store" }.toList()
            } else {
                emptyList()
            }
            var totalBytes = 0L
            for (f in files) {
                totalBytes += f.length()
            }
            val receipt = BatchTransferReceipt(
                batchId = "folder-${UUID.randomUUID().toString().take(8)}",
                totalFiles = files.size.toUInt(),
                totalBytes = totalBytes.toULong(),
                deliveredFiles = files.size.toUInt(),
                corruptFiles = 0u,
                routeId = route.routeId,
            )
            pushEvent(
                FfiEventKind.BATCH_COMPLETED,
                deviceId,
                route.routeId,
                "Folder ${receipt.batchId}",
                "${files.size} files verified (tree preserved)",
                payloadJson = """{"transfer_id":"${receipt.batchId}","batch_id":"${receipt.batchId}","file_name":"${root.name.ifBlank { "Folder" }}","total_files":${files.size},"delivered_files":${files.size},"corrupt_files":0,"total_bytes":$totalBytes,"direction":"outbound"}""",
            )
            return receipt
        }
    }

    override fun sendFolderEntries(
        deviceId: String,
        folderName: String,
        entries: List<FfiFolderFileEntry>,
    ): BatchTransferReceipt {
        if (entries.isEmpty()) {
            throw FfiException.InvalidInput("Folder contains no transferable files.")
        }
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            var totalBytes = 0L
            for (entry in entries) {
                val rel = entry.relativePath.trim()
                if (rel.isEmpty() ||
                    rel.startsWith("/") ||
                    rel.contains("\\") ||
                    rel.contains('\u0000') ||
                    rel.contains(':') ||
                    rel.split('/').any { seg -> seg.isEmpty() || seg == "." || seg == ".." }
                ) {
                    throw FfiException.InvalidInput("Invalid relative path '${entry.relativePath}'.")
                }
                if (entry.fd == null && entry.filePath.isNullOrBlank()) {
                    throw FfiException.InvalidInput("Folder entry '${entry.relativePath}' has neither fd nor filePath.")
                }
                val diskFile = entry.filePath?.let { File(it) }
                totalBytes += if (diskFile != null && diskFile.exists() && diskFile.isFile) {
                    diskFile.length()
                } else {
                    1_048_576L
                }
            }
            val batchId = "folder-${UUID.randomUUID().toString().take(8)}"
            val label = folderName.trim().ifBlank { "${entries.size} files" }
            val receipt = BatchTransferReceipt(
                batchId = batchId,
                totalFiles = entries.size.toUInt(),
                totalBytes = totalBytes.toULong(),
                deliveredFiles = entries.size.toUInt(),
                corruptFiles = 0u,
                routeId = route.routeId,
            )
            pushEvent(
                FfiEventKind.BATCH_COMPLETED,
                deviceId,
                route.routeId,
                label,
                "${entries.size}/${entries.size} files, $totalBytes bytes",
                payloadJson = """{"transfer_id":"$batchId","batch_id":"$batchId","file_name":"$label","total_files":${entries.size},"delivered_files":${entries.size},"corrupt_files":0,"total_bytes":$totalBytes,"direction":"outbound"}""",
            )
            return receipt
        }
    }

    internal fun enqueueTestEvent(
        kind: FfiEventKind,
        deviceId: String? = DEMO_MAC_DEVICE_ID,
        routeId: String? = "lan-direct-1",
        title: String? = null,
        body: String? = null,
        payloadJson: String? = null,
    ) {
        synchronized(lock) {
            pushEvent(
                kind = kind,
                deviceId = deviceId,
                routeId = routeId,
                title = title,
                body = body,
                payloadJson = payloadJson,
            )
        }
    }

    override fun cancelTransfer(transferId: String): Boolean = false

    override fun activeTransfers(): List<TransferProgressRecord> = emptyList()

    override fun refreshLanRoute(deviceId: String, lanAddr: String): RouteRecord {
        synchronized(lock) {
            val routes = routesByDevice[deviceId]
                ?: throw FfiException.RouteException("No routes registered for device '$deviceId'.")
            val routeId = "lan:$lanAddr"
            val updated = RouteRecord(
                routeId = routeId,
                kind = FfiRouteKind.LAN_DIRECT,
                endpoint = lanAddr,
                userPriority = 0u,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 4.0,
                ewmaThroughputMbps = null,
                consecutiveFailures = 0u,
                learnedAfterPairing = true,
                permissions = routes.firstOrNull()?.permissions
                    ?: FfiRoutePermissions(notifications = true, clipboard = true, files = true),
            )
            routes.removeAll { it.routeId == routeId }
            routes.add(0, updated)
            return updated
        }
    }

    override fun publishRecentMedia(deviceId: String, items: List<RecentMediaRecord>) {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.files }
            recentMediaByDevice[deviceId] = items.take(12).map { it.copy() }
            pushEvent(
                FfiEventKind.RECENT_MEDIA_UPDATED,
                deviceId,
                route.routeId,
                "${items.size.coerceAtMost(12)} recent photos",
                null,
            )
        }
    }

    override fun listRecentMedia(deviceId: String): List<RecentMediaRecord> = synchronized(lock) {
        recentMediaByDevice[deviceId]?.map { it.copy() } ?: emptyList()
    }

    override fun pollEvents(): List<CoreEvent> = synchronized(lock) {
        val drained = events.toList()
        events.clear()
        drained
    }

    override fun waitForEvents(timeoutMs: Long): List<CoreEvent> = synchronized(lock) {
        if (events.isEmpty() && state != FfiConnectionState.STOPPED && timeoutMs > 0L) {
            try {
                (lock as Object).wait(timeoutMs.coerceIn(1L, 60_000L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        val drained = events.toList()
        events.clear()
        drained
    }

    override fun enterIdleMode() {
        synchronized(lock) {
            idleMode = true
            if (state == FfiConnectionState.CONNECTED) {
                state = FfiConnectionState.IDLE
            }
        }
    }

    override fun exitIdleMode() {
        synchronized(lock) {
            idleMode = false
        }
    }

    override fun connectionStatus(): ConnectionStatus = synchronized(lock) {
        val active = activeRouteLocked()
        ConnectionStatus(
            state = state,
            localNodeId = DEMO_LOCAL_NODE_ID,
            activeDeviceId = activeDeviceId,
            activeRouteId = active?.routeId,
            activeRouteKind = active?.kind,
            boundSockets = listOf("192.168.1.99:54321"),
            pairedDeviceCount = devices.values.count { !it.revoked }.toUInt(),
            lastReconnectMs = lastReconnectMs,
        )
    }

    override fun runLocalLoopbackSelftest(): LoopbackSelftestReport = LoopbackSelftestReport(
        passed = true,
        payloadMib = 16.0,
        throughputMbps = 55.6,
        reconnectMs = 2UL,
        sha256Verified = true,
        rejectedCorruptChunks = 1UL,
        summary = "[Demo] 16 MiB 4-stripe iroh QUIC: 55.6 MB/s, reconnect 2 ms, corrupt chunk rejected (1), SHA-256 PASS",
    )

    override fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord) = synchronized(lock) {
        telemetryByDevice[deviceId] = telemetry.copy()
        pushEvent(
            FfiEventKind.TELEMETRY_UPDATED,
            deviceId,
            activeRouteLocked()?.routeId,
            "${telemetry.batteryPercent}%${if (telemetry.isCharging) " ⚡" else ""}",
            telemetry.networkType,
        )
    }

    override fun getDeviceTelemetry(deviceId: String): DeviceTelemetryRecord? = synchronized(lock) {
        telemetryByDevice[deviceId]?.copy()
    }

    override fun isTrustedAutoAccept(deviceId: String): Boolean = synchronized(lock) {
        trustedAutoAcceptByDevice[deviceId] ?: false
    }

    override fun setTrustedAutoAccept(deviceId: String, enabled: Boolean) = synchronized(lock) {
        trustedAutoAcceptByDevice[deviceId] = enabled
    }

    /**
     * Strictly zero-PII diagnostics JSON: NEVER includes notification titles/bodies,
     * clipboard contents, file paths/names, or raw IP addresses.
     */
    override fun exportDiagnosticsJson(): String = synchronized(lock) {
        val activeCount = devices.values.count { !it.revoked }
        val activeRoute = activeRouteLocked()
        val routeKind = activeRoute?.kind?.name ?: "NONE"
        val rtt = activeRoute?.ewmaRttMs ?: 0.0
        val reconnect = lastReconnectMs?.toLong() ?: 0L
        """{"schema":"brimdrop-diagnostics-v1","pii_free":true,"engine_version":"1.0.0","role":"android_companion","mode":"demo","local_only":$localOnlyMode,"alpn":"brimdrop/sync/1","paired_device_count":$activeCount,"active_route_kind":"$routeKind","active_rtt_ms":$rtt,"reconnect_ms":{"min":$reconnect,"p50":$reconnect,"p95":$reconnect,"max":$reconnect}}"""
    }

    override fun close() = Unit

    private fun electActiveRouteLocked(routes: MutableList<RouteRecord>) {
        if (routes.isEmpty()) return
        for (i in routes.indices) {
            if (routes[i].status == FfiRouteStatus.ACTIVE) {
                routes[i] = routes[i].copy(status = FfiRouteStatus.REACHABLE)
            }
        }
        val primaryIdx = routes.indexOfFirst {
            it.status != FfiRouteStatus.SKIPPED && it.status != FfiRouteStatus.FAILED
        }
        if (primaryIdx >= 0) {
            routes[primaryIdx] = routes[primaryIdx].copy(status = FfiRouteStatus.ACTIVE)
            return
        }
        val skippedLanIdx = routes.indexOfFirst {
            it.kind == FfiRouteKind.LAN_DIRECT && it.status == FfiRouteStatus.SKIPPED
        }
        if (skippedLanIdx >= 0) {
            routes[skippedLanIdx] = routes[skippedLanIdx].copy(status = FfiRouteStatus.ACTIVE)
        }
    }

    private fun activeRouteLocked(): RouteRecord? {
        val dev = activeDeviceId ?: return null
        val routes = routesByDevice[dev] ?: return null
        return routes.firstOrNull { it.status == FfiRouteStatus.ACTIVE }
            ?: routes.firstOrNull { it.status != FfiRouteStatus.SKIPPED && it.status != FfiRouteStatus.FAILED }
            ?: routes.firstOrNull()
    }

    private fun requireActiveRouteForScopeLocked(
        deviceId: String,
        scopeCheck: (FfiRoutePermissions) -> Boolean,
    ): RouteRecord {
        val dev = devices[deviceId]
        if (dev == null || dev.revoked) {
            throw FfiException.SessionException("Device '$deviceId' is not paired or has been revoked.")
        }
        val routes = routesByDevice[deviceId]
            ?: throw FfiException.RouteException("No routes registered for device '$deviceId'.")
        val active = routes.firstOrNull { it.status == FfiRouteStatus.ACTIVE }
            ?: throw FfiException.RouteException("No active route available for device '$deviceId'.")
        if (!scopeCheck(active.permissions)) {
            throw FfiException.PermissionDenied(
                "Active route '${active.routeId}' (${active.kind.name}) does not permit this capability.",
            )
        }
        return active
    }

    private fun computeFileSizeAndSha256(file: File, fallbackSeed: String): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        if (file.exists() && file.isFile) {
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return file.length() to digest.digest().joinToString("") { "%02x".format(it) }
        }
        digest.update(fallbackSeed.toByteArray(Charsets.UTF_8))
        return 1_048_576L to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun pushEvent(
        kind: FfiEventKind,
        deviceId: String?,
        routeId: String?,
        title: String?,
        body: String?,
        payloadJson: String? = null,
    ) {
        if (events.size >= 128) {
            events.removeFirst()
        }
        events.addLast(
            CoreEvent(
                eventId = eventIdCounter.incrementAndGet().toULong(),
                timestampUnix = clockUnixSecs().toULong(),
                kind = kind,
                deviceId = deviceId,
                routeId = routeId,
                title = title,
                body = body,
                payloadJson = payloadJson,
            ),
        )
        (lock as Object).notifyAll()
    }
}
