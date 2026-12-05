package com.wayspan.android.bridge

import android.util.Log
import com.wayspan.android.service.OtpFilter
import com.wayspan.android.util.PairingUriParser
import com.wayspan.android.util.PairingUriValidationResult
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import uniffi.wayspan_ffi.WayspanEngine
import uniffi.wayspan_ffi.BatchTransferReceipt
import uniffi.wayspan_ffi.ConnectionStatus
import uniffi.wayspan_ffi.CoreEvent
import uniffi.wayspan_ffi.DeviceTelemetryRecord
import uniffi.wayspan_ffi.FfiConnectionState
import uniffi.wayspan_ffi.FfiDeviceRole
import uniffi.wayspan_ffi.FfiEventKind
import uniffi.wayspan_ffi.FfiException
import uniffi.wayspan_ffi.FfiRouteKind
import uniffi.wayspan_ffi.FfiRoutePermissions
import uniffi.wayspan_ffi.FfiRouteStatus
import uniffi.wayspan_ffi.LoopbackSelftestReport
import uniffi.wayspan_ffi.PairedDeviceRecord
import uniffi.wayspan_ffi.PairingOffer
import uniffi.wayspan_ffi.RouteRecord
import uniffi.wayspan_ffi.TransferReceipt

/**
 * Clean abstraction over UniFFI `WayspanEngine` so native device builds run the real Rust + iroh
 * core while JVM unit tests and Demo Mode can execute cleanly without loading `.so` binaries.
 */
interface WayspanEngineClient {
    fun start()
    fun stop()
    fun localNodeId(): String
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
    fun sendClipboard(deviceId: String, text: String)
    fun sendFile(deviceId: String, filePath: String): TransferReceipt
    fun sendPhotoBatch(deviceId: String, filePaths: List<String>): BatchTransferReceipt
    fun pollEvents(): List<CoreEvent>
    fun connectionStatus(): ConnectionStatus
    fun runLocalLoopbackSelftest(): LoopbackSelftestReport
    fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord)
    fun setTrustedAutoAccept(deviceId: String, enabled: Boolean)
    fun exportDiagnosticsJson(): String
    fun close()
}

/**
 * Production native client wrapping the real Rust + iroh UniFFI `WayspanEngine`.
 */
class NativeWayspanEngineClient(
    private val dataDir: String,
    private val deviceName: String,
) : WayspanEngineClient {

    private val lock = Any()
    @Volatile
    private var engine: WayspanEngine? = null

    private fun requireEngine(): WayspanEngine {
        val current = engine
        if (current != null && !current.uniffiIsDestroyed) return current
        synchronized(lock) {
            val again = engine
            if (again != null && !again.uniffiIsDestroyed) return again
            val created = WayspanEngine(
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

    override fun stop() {
        synchronized(lock) {
            engine?.takeIf { !it.uniffiIsDestroyed }?.stop()
        }
    }

    override fun localNodeId(): String = requireEngine().localNodeId()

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

    override fun sendClipboard(deviceId: String, text: String) {
        requireEngine().sendClipboard(deviceId, text)
    }

    override fun sendFile(deviceId: String, filePath: String): TransferReceipt =
        requireEngine().sendFile(deviceId, filePath)

    override fun sendPhotoBatch(deviceId: String, filePaths: List<String>): BatchTransferReceipt =
        requireEngine().sendPhotoBatch(deviceId, filePaths)

    override fun pollEvents(): List<CoreEvent> = requireEngine().pollEvents()

    override fun connectionStatus(): ConnectionStatus = requireEngine().connectionStatus()

    override fun runLocalLoopbackSelftest(): LoopbackSelftestReport =
        requireEngine().runLocalLoopbackSelftest()

    override fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord) {
        requireEngine().updateDeviceTelemetry(deviceId, telemetry)
    }

    override fun setTrustedAutoAccept(deviceId: String, enabled: Boolean) {
        requireEngine().setTrustedAutoAccept(deviceId, enabled)
    }

    override fun exportDiagnosticsJson(): String = requireEngine().exportDiagnosticsJson()

    override fun close() {
        synchronized(lock) {
            try {
                engine?.close()
            } catch (e: Throwable) {
                Log.w("WayspanCore", "Failed to close native WayspanEngine cleanly: ${e.message}")
            } finally {
                engine = null
            }
        }
    }
}

/**
 * Deterministic in-memory Demo Mode engine implementing the exact Wayspan core policy semantics:
 * - Pre-paired Demo MacBook Pro + live pairing redemption & revocation
 * - Exact-permutation route priority reordering
 * - Unreachable-LAN skip-then-retry-last failover policy
 * - Per-route permission enforcement (notifications / clipboard / files)
 * - Explicit OTP notification rejection (OtpBlocked)
 * - SHA-256 verified file & multi-photo batch receipts + loopback selftest report
 */
class DemoWayspanEngineClient(
    private val clockUnixSecs: () -> Long = { System.currentTimeMillis() / 1000L },
) : WayspanEngineClient {

    companion object {
        const val DEMO_LOCAL_NODE_ID =
            "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        const val DEMO_MAC_DEVICE_ID = "demo-macbook-pro"
        const val DEMO_MAC_NODE_ID =
            "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a0"
    }

    private val lock = Any()
    private val eventIdCounter = AtomicLong(0)
    private var state: FfiConnectionState = FfiConnectionState.CONNECTED
    private var activeDeviceId: String? = DEMO_MAC_DEVICE_ID
    private var lastReconnectMs: ULong? = 42UL
    private val devices = LinkedHashMap<String, PairedDeviceRecord>()
    private val routesByDevice = LinkedHashMap<String, MutableList<RouteRecord>>()
    private val consumedTokens = HashSet<String>()
    private val events = ArrayDeque<CoreEvent>()

    init {
        seedDemoMac()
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
        routesByDevice[DEMO_MAC_DEVICE_ID] = mutableListOf(
            RouteRecord(
                routeId = "lan-direct-1",
                kind = FfiRouteKind.LAN_DIRECT,
                endpoint = "192.168.1.42:54321",
                userPriority = 0u,
                status = FfiRouteStatus.ACTIVE,
                ewmaRttMs = 2.4,
                ewmaThroughputMbps = 86.5,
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
                ewmaRttMs = 18.2,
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
                ewmaRttMs = 27.6,
                ewmaThroughputMbps = 39.4,
                consecutiveFailures = 0u,
                learnedAfterPairing = false,
                permissions = FfiRoutePermissions(true, true, true),
            ),
            RouteRecord(
                routeId = "iroh-relay-1",
                kind = FfiRouteKind.IROH_RELAY,
                endpoint = "https://relay.wayspan.app",
                userPriority = 3u,
                status = FfiRouteStatus.REACHABLE,
                ewmaRttMs = 64.0,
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
        synchronized(lock) {
            state = if (activeDeviceId != null) FfiConnectionState.CONNECTED else FfiConnectionState.IDLE
            pushEvent(FfiEventKind.ENGINE_STARTED, activeDeviceId, activeRouteLocked()?.routeId, "Demo Engine Started", null)
        }
    }

    override fun stop() {
        synchronized(lock) {
            state = FfiConnectionState.STOPPED
            pushEvent(FfiEventKind.ENGINE_STOPPED, activeDeviceId, null, "Demo Engine Stopped", null)
        }
    }

    override fun localNodeId(): String = DEMO_LOCAL_NODE_ID

    override fun notifyNetworkChanged() {
        synchronized(lock) {
            // Reset skipped LAN routes back to REACHABLE when network switches (matching Rust core).
            for ((_, routeList) in routesByDevice) {
                for (i in routeList.indices) {
                    val r = routeList[i]
                    if (r.status == FfiRouteStatus.SKIPPED || r.status == FfiRouteStatus.FAILED) {
                        routeList[i] = r.copy(status = FfiRouteStatus.REACHABLE, consecutiveFailures = 0u)
                    }
                }
                electActiveRouteLocked(routeList)
            }
            lastReconnectMs = 38UL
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
            lastReconnectMs = 41UL
            state = if (activeDeviceId != null) FfiConnectionState.CONNECTED else FfiConnectionState.IDLE
            pushEvent(
                FfiEventKind.SYSTEM_WAKE,
                activeDeviceId,
                activeRouteLocked()?.routeId,
                "System wake recovery (Demo)",
                "Recovered in 41 ms",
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
            uri = "wayspan://pair?v=1&node=$DEMO_LOCAL_NODE_ID&token=$token&exp=$exp&name=Android%20Demo$lanParam$tsParam",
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
                    ewmaThroughputMbps = 75.0,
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
                endpoint = parsed.relayUrl ?: "https://relay.wayspan.app",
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
                // Unreachable LAN routes become SKIPPED (skip-then-retry-last policy).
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
        if (isSensitiveOtp || OtpFilter.evaluate(null, title, body, isFlaggedSensitive = false).shouldDrop) {
            throw FfiException.OtpBlocked("OTP / sensitive notifications are explicitly dropped by Wayspan.")
        }
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.notifications }
            pushEvent(
                FfiEventKind.NOTIFICATION_SENT,
                deviceId,
                route.routeId,
                "$appName: $title",
                body,
            )
        }
    }

    override fun sendClipboard(deviceId: String, text: String) {
        synchronized(lock) {
            val route = requireActiveRouteForScopeLocked(deviceId) { it.clipboard }
            pushEvent(
                FfiEventKind.CLIPBOARD_SENT,
                deviceId,
                route.routeId,
                "Clipboard synced",
                text,
            )
        }
    }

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

    override fun pollEvents(): List<CoreEvent> = synchronized(lock) {
        val drained = events.toList()
        events.clear()
        drained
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
        throughputMbps = 68.4,
        reconnectMs = 39UL,
        sha256Verified = true,
        rejectedCorruptChunks = 1UL,
        summary = "[Demo] 16 MiB iroh QUIC: 68.4 MB/s, reconnect 39 ms, corrupt chunk rejected (1), SHA-256 PASS",
    )

    override fun updateDeviceTelemetry(deviceId: String, telemetry: DeviceTelemetryRecord) = synchronized(lock) {
        pushEvent(
            FfiEventKind.TELEMETRY_UPDATED,
            deviceId,
            activeRouteLocked()?.routeId,
            "${telemetry.batteryPercent}%${if (telemetry.isCharging) " ⚡" else ""}",
            telemetry.networkType,
        )
    }

    override fun setTrustedAutoAccept(deviceId: String, enabled: Boolean) = Unit

    override fun exportDiagnosticsJson(): String =
        """{"schema":"wayspan-diagnostics-v1","pii_free":true,"mode":"demo","alpn":"wayspan/sync/1","paired_device_count":1}"""

    override fun close() = Unit

    /**
     * Implements the skip-then-retry-last election rule:
     * 1. Pick highest-priority route whose status is not SKIPPED and not FAILED.
     * 2. Only if EVERY non-skipped route has FAILED, fall back (retry last) to a SKIPPED LAN route.
     */
    private fun electActiveRouteLocked(routes: MutableList<RouteRecord>) {
        if (routes.isEmpty()) return
        // Demote previous ACTIVE -> REACHABLE while preserving SKIPPED/FAILED statuses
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
        // Retry-last: only retry skipped LAN route if every other route failed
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

    private fun pushEvent(
        kind: FfiEventKind,
        deviceId: String?,
        routeId: String?,
        title: String?,
        body: String?,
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
                payloadJson = null,
            ),
        )
    }
}
