import AppKit
import Foundation
import Network
import Observation
import UserNotifications

/// `@MainActor` coordinator wrapping the real Rust + `iroh` `BrimdropEngine`,
/// `NWPathMonitor`, `NSWorkspace.didWakeNotification`, `ClipboardWatcher`, and seamless `DemoModeService`.
@MainActor
@Observable
public final class CoreBridge {
    // MARK: - Published UI State

    public private(set) var connectionStatus: ConnectionStatus
    public private(set) var devices: [PairedDeviceRecord] = []
    public private(set) var routesByDevice: [String: [RouteRecord]] = [:]
    public private(set) var selectedDeviceId: String?
    public private(set) var notifications: [NotificationFeedItem] = []
    public private(set) var transfers: [TransferFeedItem] = []
    public private(set) var clipboardHistory: [ClipboardActivityRecord] = []
    public private(set) var telemetryByDevice: [String: DeviceTelemetryRecord] = [:]
    public private(set) var recentMediaByDevice: [String: [RecentMediaRecord]] = [:]
    public private(set) var isRingingPhone: Bool = false
    public private(set) var trustedAutoAccept: Bool = true
    public private(set) var discoveredLanAddrs: [String] = []
    public private(set) var latestSelftestReport: LoopbackSelftestReport?
    public private(set) var isRunningSelftest: Bool = false
    public private(set) var isEngineRunning: Bool = false
    public private(set) var lastBannerMessage: String?
    public private(set) var lastErrorMessage: String?

    #if DEBUG
    public let demoMode: DemoModeService
    #endif
    public let clipboardWatcher: ClipboardWatcher

    // MARK: - Private Engine & Observers

    @ObservationIgnored
    private let engine: BrimdropEngine?
    @ObservationIgnored
    private let dataDirPath: String
    @ObservationIgnored
    private let enableSystemObservers: Bool
    @ObservationIgnored
    private var pathMonitor: NWPathMonitor?
    @ObservationIgnored
    private let pathMonitorQueue = DispatchQueue(label: "com.brimdrop.network.pathmonitor")
    @ObservationIgnored
    private var wakeObserver: NSObjectProtocol?
    @ObservationIgnored
    private var pollTask: Task<Void, Never>?
    @ObservationIgnored
    private var lastPathSignature: String?

    public var isDemoMode: Bool {
        #if DEBUG
        demoMode.isActive
        #else
        false
        #endif
    }

    public var activeDevice: PairedDeviceRecord? {
        #if DEBUG
        if demoMode.isActive {
            return demoMode.device
        }
        #endif
        if let selected = selectedDeviceId, let match = devices.first(where: { $0.deviceId == selected }) {
            return match
        }
        if let activeId = connectionStatus.activeDeviceId, let match = devices.first(where: { $0.deviceId == activeId }) {
            return match
        }
        return devices.first
    }

    public var activeRoutes: [RouteRecord] {
        #if DEBUG
        if demoMode.isActive {
            return demoMode.routes
        }
        #endif
        guard let deviceId = activeDevice?.deviceId else { return [] }
        return routesByDevice[deviceId] ?? []
    }

    public var activeRoute: RouteRecord? {
        #if DEBUG
        if demoMode.isActive {
            return demoMode.activeRoute
        }
        #endif
        let routes = activeRoutes
        if let activeId = connectionStatus.activeRouteId,
           let match = routes.first(where: { $0.routeId == activeId })
        {
            return match
        }
        return routes.first(where: { $0.status == .active }) ?? routes.first
    }

    public var displayedConnectionStatus: ConnectionStatus {
        #if DEBUG
        if demoMode.isActive { return demoMode.connectionStatus }
        #endif
        return connectionStatus
    }

    public var displayedNotifications: [NotificationFeedItem] {
        #if DEBUG
        if demoMode.isActive { return demoMode.notifications }
        #endif
        return notifications
    }

    public var displayedTransfers: [TransferFeedItem] {
        #if DEBUG
        if demoMode.isActive { return demoMode.transfers }
        #endif
        return transfers
    }

    public var displayedClipboardHistory: [ClipboardActivityRecord] {
        #if DEBUG
        if demoMode.isActive { return demoMode.clipboardHistory }
        #endif
        return clipboardHistory
    }

    public var displayedTelemetry: DeviceTelemetryRecord? {
        #if DEBUG
        if demoMode.isActive { return demoMode.telemetry }
        #endif
        guard let deviceId = activeDevice?.deviceId else { return nil }
        return telemetryByDevice[deviceId]
    }

    public var displayedRecentMedia: [RecentMediaRecord] {
        #if DEBUG
        if demoMode.isActive { return demoMode.recentMedia }
        #endif
        guard let deviceId = activeDevice?.deviceId else { return [] }
        return recentMediaByDevice[deviceId] ?? []
    }

    public var displayedIsRinging: Bool {
        #if DEBUG
        if demoMode.isActive { return demoMode.isRingingPhone }
        #endif
        return isRingingPhone
    }

    public var displayedTrustedAutoAccept: Bool {
        #if DEBUG
        if demoMode.isActive { return demoMode.trustedAutoAccept }
        #endif
        return trustedAutoAccept
    }

    public var displayedDevices: [PairedDeviceRecord] {
        #if DEBUG
        if demoMode.isActive { return demoMode.device.map { [$0] } ?? [] }
        #endif
        return devices
    }

    public var menuBarSymbolName: String {
        switch displayedConnectionStatus.state {
        case .connected:
            return "antenna.radiowaves.left.and.right.circle.fill"
        case .idle:
            return "antenna.radiowaves.left.and.right"
        case .connecting, .reconnecting:
            return "arrow.triangle.2.circlepath.circle"
        case .stopped:
            return "bolt.slash.circle"
        }
    }

    public var receivedFilesDir: String {
        engine?.receivedFilesDir() ?? URL(fileURLWithPath: dataDirPath, isDirectory: true)
            .appendingPathComponent("Received", isDirectory: true).path
    }

    public var menuBarIcon: NSImage {
        BrimdropMenuBarIcon.render(state: displayedConnectionStatus.state)
    }

    // MARK: - Init

    public init(
        dataDir: String? = nil,
        deviceName: String? = nil,
        pasteboard: PasteboardClient? = nil,
        enableSystemObservers: Bool = true
    ) {
        let resolvedDir = dataDir ?? Self.defaultAppSupportDir()
        let resolvedName = deviceName ?? Host.current().localizedName ?? "Mac"
        self.dataDirPath = resolvedDir
        self.enableSystemObservers = enableSystemObservers
        #if DEBUG
        self.demoMode = DemoModeService()
        #endif
        self.clipboardWatcher = ClipboardWatcher(pasteboard: pasteboard)

        do {
            try FileManager.default.createDirectory(
                atPath: resolvedDir,
                withIntermediateDirectories: true,
                attributes: nil
            )
            let created = try BrimdropEngine(
                dataDir: resolvedDir,
                deviceName: resolvedName,
                role: .macHost
            )
            self.engine = created
            self.connectionStatus = created.connectionStatus()
        } catch {
            self.engine = nil
            self.connectionStatus = ConnectionStatus(
                state: .stopped,
                localNodeId: "",
                activeDeviceId: nil,
                activeRouteId: nil,
                activeRouteKind: nil,
                boundSockets: [],
                pairedDeviceCount: 0,
                lastReconnectMs: nil
            )
            self.lastErrorMessage = "Failed to initialize Brimdrop Core: \(error.localizedDescription)"
        }

        configureClipboardCallbacks()
        refreshStateFromEngine()
    }

    deinit {
        pollTask?.cancel()
        pathMonitor?.cancel()
    }

    // MARK: - Lifecycle

    /// Starts the embedded Rust + `iroh` engine.
    /// Defaults to real production networking (`localOnly == false`: LAN/Wi-Fi + iroh NAT traversal + relay).
    /// Pass `localOnly: true` in automated tests for fast, deterministic offline loopback operation.
    public func start(localOnly: Bool = false, relayUrls: [String] = []) async {
        guard let engine else { return }
        if !isEngineRunning {
            do {
                try await Self.runOffMain {
                    if !localOnly && relayUrls.isEmpty {
                        try engine.start()
                    } else {
                        try engine.startWithOptions(relayUrls: relayUrls, localOnly: localOnly)
                    }
                }
                isEngineRunning = true
                lastErrorMessage = nil
                refreshStateFromEngine()
            } catch {
                lastErrorMessage = Self.describe(error)
            }
        }

        if enableSystemObservers {
            startNetworkMonitor()
            startWakeObserver()
            startEventPolling()
            clipboardWatcher.start()
            requestNotificationAuthorizationIfInteractive()
        }
    }

    /// Actively dials (or re-establishes) an authenticated `iroh` QUIC session to a paired device
    /// following `RouteManager`'s skip-then-retry-last plan.
    @discardableResult
    public func connectDevice(deviceId: String) async throws -> RouteRecord {
        #if DEBUG
        if demoMode.isActive {
            guard let active = demoMode.activeRoute else {
                throw FfiError.RouteError(message: "No active route available")
            }
            lastBannerMessage = "Connected to \(DemoModeService.demoDeviceName)."
            lastErrorMessage = nil
            return active
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        do {
            let route = try await Self.runOffMain {
                try engine.connectDevice(deviceId: deviceId)
            }
            selectedDeviceId = deviceId
            refreshStateFromEngine()
            drainEngineEvents()
            lastBannerMessage = "Connected via \(route.kind.plainName)."
            lastErrorMessage = nil
            return route
        } catch {
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    /// Reveals a received file (or the Received folder) cleanly in Finder.
    public func revealInFinder(path: String) {
        let url = URL(fileURLWithPath: path)
        if FileManager.default.fileExists(atPath: path) {
            NSWorkspace.shared.activateFileViewerSelecting([url])
        } else {
            let receivedDir = URL(fileURLWithPath: receivedFilesDir, isDirectory: true)
            if FileManager.default.fileExists(atPath: receivedDir.path) {
                NSWorkspace.shared.open(receivedDir)
            } else {
                lastErrorMessage = "File no longer exists at \(url.lastPathComponent)."
            }
        }
    }

    public func stop() async {
        pollTask?.cancel()
        pollTask = nil
        clipboardWatcher.stop()

        pathMonitor?.cancel()
        pathMonitor = nil

        if let wakeObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver)
            self.wakeObserver = nil
        }

        guard let engine, isEngineRunning else { return }
        do {
            try await Self.runOffMain {
                try engine.stop()
            }
            isEngineRunning = false
            refreshStateFromEngine()
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    #if DEBUG
    // MARK: - Debug Test Fixture Switching

    public func enableDemoMode() {
        demoMode.activate()
        selectedDeviceId = DemoModeService.demoDeviceId
        lastErrorMessage = nil
        lastBannerMessage = demoMode.lastBannerMessage
    }

    public func disableDemoMode() {
        demoMode.deactivate()
        selectedDeviceId = devices.first?.deviceId
        lastBannerMessage = nil
        refreshStateFromEngine()
    }

    public func toggleDemoMode() {
        if demoMode.isActive {
            disableDemoMode()
        } else {
            enableDemoMode()
        }
    }
    #endif

    // MARK: - Engine Operations

    public func refreshStateFromEngine() {
        guard let engine else { return }
        let status = engine.connectionStatus()
        let listedDevices = engine.listDevices()
        var routeMap: [String: [RouteRecord]] = [:]
        for dev in listedDevices {
            routeMap[dev.deviceId] = engine.listRoutes(deviceId: dev.deviceId)
        }
        connectionStatus = status
        devices = listedDevices
        routesByDevice = routeMap
        if selectedDeviceId == nil || !listedDevices.contains(where: { $0.deviceId == selectedDeviceId }) {
            selectedDeviceId = status.activeDeviceId ?? listedDevices.first?.deviceId
        }
        discoveredLanAddrs = LocalNetworkDiscovery.discoverLanSocketAddrs(boundSockets: status.boundSockets)
    }

    public func localNodeId() -> String {
        #if DEBUG
        if demoMode.isActive {
            return demoMode.connectionStatus.localNodeId
        }
        #endif
        return engine?.localNodeId() ?? ""
    }

    public func createPairingQR(
        ttlSecs: UInt64 = 300,
        tailscaleUrl: String? = nil,
        lanAddrs: [String]? = nil
    ) throws -> PairingOffer {
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let lanHints = lanAddrs ?? LocalNetworkDiscovery.discoverLanSocketAddrs(
            boundSockets: engine.connectionStatus().boundSockets
        )
        discoveredLanAddrs = lanHints
        let cleanedTs = tailscaleUrl?.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedTs = (cleanedTs?.isEmpty == false) ? cleanedTs : nil
        return try engine.createPairingQr(
            ttlSecs: ttlSecs,
            lanAddrs: lanHints,
            tailscaleUrl: normalizedTs
        )
    }

    @discardableResult
    public func redeemPairingURI(_ uri: String, deviceName: String) throws -> PairedDeviceRecord {
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let device = try engine.redeemPairingUri(uri: uri, deviceName: deviceName)
        selectedDeviceId = device.deviceId
        refreshStateFromEngine()
        drainEngineEvents()
        lastBannerMessage = "Paired with \(device.deviceName)."
        lastErrorMessage = nil
        return device
    }

    @discardableResult
    public func reorderRoutes(deviceId: String, routeIds: [String]) throws -> [RouteRecord] {
        #if DEBUG
        if demoMode.isActive {
            let updated = try demoMode.reorderRoutes(routeIds: routeIds)
            lastBannerMessage = demoMode.lastBannerMessage
            lastErrorMessage = nil
            return updated
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let updated = try engine.reorderRoutes(deviceId: deviceId, routeIds: routeIds)
        refreshStateFromEngine()
        drainEngineEvents()
        lastBannerMessage = "Connection order saved."
        lastErrorMessage = nil
        return updated
    }

    public func moveRoute(deviceId: String, fromOffsets source: IndexSet, toOffset destination: Int) {
        var currentIds = activeRoutes.map(\.routeId)
        currentIds.move(fromOffsets: source, toOffset: destination)
        do {
            _ = try reorderRoutes(deviceId: deviceId, routeIds: currentIds)
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    public func moveRoute(deviceId: String, fromIndex: Int, toIndex: Int) {
        var currentIds = activeRoutes.map(\.routeId)
        guard currentIds.indices.contains(fromIndex), currentIds.indices.contains(toIndex), fromIndex != toIndex else {
            return
        }
        let item = currentIds.remove(at: fromIndex)
        currentIds.insert(item, at: toIndex)
        do {
            _ = try reorderRoutes(deviceId: deviceId, routeIds: currentIds)
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    @discardableResult
    public func setRoutePermissions(
        deviceId: String,
        routeId: String,
        perms: FfiRoutePermissions
    ) throws -> RouteRecord {
        #if DEBUG
        if demoMode.isActive {
            let updated = try demoMode.setRoutePermissions(routeId: routeId, perms: perms)
            lastBannerMessage = demoMode.lastBannerMessage
            lastErrorMessage = nil
            return updated
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let updated = try engine.setRoutePermissions(deviceId: deviceId, routeId: routeId, perms: perms)
        refreshStateFromEngine()
        drainEngineEvents()
        lastErrorMessage = nil
        return updated
    }

    @discardableResult
    public func addTailscaleRoute(deviceId: String, httpsUrl: String) throws -> RouteRecord {
        #if DEBUG
        if demoMode.isActive {
            let added = try demoMode.addTailscaleRoute(httpsUrl: httpsUrl)
            lastBannerMessage = demoMode.lastBannerMessage
            lastErrorMessage = nil
            return added
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let added = try engine.addTailscaleRoute(deviceId: deviceId, httpsUrl: httpsUrl)
        refreshStateFromEngine()
        drainEngineEvents()
        lastBannerMessage = "Tailscale address added."
        lastErrorMessage = nil
        return added
    }

    @discardableResult
    public func recordRouteProbe(
        deviceId: String,
        routeId: String,
        reachable: Bool,
        rttMs: Double?
    ) throws -> RouteRecord {
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let updated = try engine.recordRouteProbe(
            deviceId: deviceId,
            routeId: routeId,
            reachable: reachable,
            rttMs: rttMs
        )
        refreshStateFromEngine()
        drainEngineEvents()
        return updated
    }

    public func revokeDevice(deviceId: String) throws {
        #if DEBUG
        if demoMode.isActive {
            disableDemoMode()
            return
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        try engine.revokeDevice(deviceId: deviceId)
        refreshStateFromEngine()
        drainEngineEvents()
        lastBannerMessage = "Device forgotten."
        lastErrorMessage = nil
    }

    public func sendNotification(
        deviceId: String? = nil,
        appName: String,
        title: String,
        body: String,
        isSensitiveOtp: Bool
    ) throws {
        #if DEBUG
        if demoMode.isActive {
            if isSensitiveOtp {
                throw FfiError.OtpBlocked(message: "Android OTP / 2FA notifications are blocked by policy")
            }
            try demoMode.simulateNotificationPair()
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired Android device available")
        }
        if !isSensitiveOtp, let current = activeRoute, !current.permissions.notifications {
            throw FfiError.PermissionDenied(
                message: "Notifications disabled on \(current.kind.plainName)"
            )
        }
        try engine.sendNotification(
            deviceId: targetId,
            appName: appName,
            title: title,
            body: body,
            isSensitiveOtp: isSensitiveOtp
        )
        drainEngineEvents()
        lastErrorMessage = nil
    }

    public func sendClipboard(text: String, deviceId: String? = nil) throws {
        #if DEBUG
        if demoMode.isActive {
            _ = try demoMode.simulateClipboardSync(text: text, direction: .outbound)
            clipboardWatcher.markExplicitlySent(text)
            lastBannerMessage = "Clipboard sent"
            lastErrorMessage = nil
            return
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired Android device available")
        }
        if let current = activeRoute, !current.permissions.clipboard {
            throw FfiError.PermissionDenied(
                message: "Clipboard disabled on \(current.kind.plainName)"
            )
        }
        try engine.sendClipboard(deviceId: targetId, text: text)
        clipboardWatcher.markExplicitlySent(text)
        let routeName = activeRoute?.kind.plainName ?? "Connection"
        clipboardHistory.insert(
            ClipboardActivityRecord(
                preview: String(text.prefix(120)),
                direction: .outbound,
                routeLabel: routeName
            ),
            at: 0
        )
        drainEngineEvents()
        lastBannerMessage = "Sent clipboard"
        lastErrorMessage = nil
    }

    public func sendClipboardImage(pngData: Data, deviceId: String? = nil) throws {
        guard !pngData.isEmpty, pngData.count <= ClipboardWatcher.maxImageBytes else {
            throw FfiError.InvalidInput(message: "Clipboard image must be 1 byte to 4 MiB.")
        }
        let kb = max(1, pngData.count / 1024)
        #if DEBUG
        if demoMode.isActive {
            _ = try demoMode.simulateClipboardSync(text: "[Image · \(kb) KB]", direction: .outbound)
            clipboardWatcher.markExplicitlySentImage(pngData)
            lastBannerMessage = "Sent image from clipboard"
            lastErrorMessage = nil
            return
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired Android device available")
        }
        if let current = activeRoute, !current.permissions.clipboard {
            throw FfiError.PermissionDenied(
                message: "Clipboard disabled on \(current.kind.plainName)"
            )
        }
        try engine.sendClipboardItem(
            deviceId: targetId,
            mimeType: "image/png",
            text: nil,
            payloadB64: pngData.base64EncodedString()
        )
        clipboardWatcher.markExplicitlySentImage(pngData)
        let routeName = activeRoute?.kind.plainName ?? "Connection"
        clipboardHistory.insert(
            ClipboardActivityRecord(
                preview: "Image (\(kb) KB)",
                direction: .outbound,
                routeLabel: routeName
            ),
            at: 0
        )
        drainEngineEvents()
        lastBannerMessage = "Sent image from clipboard"
        lastErrorMessage = nil
    }

    public func sendCurrentPasteboard() {
        if clipboardWatcher.isCurrentPasteboardSensitive() {
            lastBannerMessage = "Protected password-manager item not sent"
            lastErrorMessage = nil
            return
        }
        if let text = clipboardWatcher.currentPasteboardText() {
            do {
                try sendClipboard(text: text)
            } catch {
                lastErrorMessage = Self.describe(error)
            }
            return
        }
        if let pngData = clipboardWatcher.currentPasteboardImagePNG() {
            do {
                try sendClipboardImage(pngData: pngData)
            } catch {
                lastErrorMessage = Self.describe(error)
            }
            return
        }
        lastErrorMessage = "Your Mac clipboard is empty."
    }

    @discardableResult
    public func sendFile(url: URL, deviceId: String? = nil) async throws -> TransferReceipt {
        let accessed = url.startAccessingSecurityScopedResource()
        defer {
            if accessed {
                url.stopAccessingSecurityScopedResource()
            }
        }

        #if DEBUG
        if demoMode.isActive {
            let fileSize = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? UInt64) ?? 1_048_576
            let item = try demoMode.simulateFileTransfer(fileName: url.lastPathComponent, fileSize: fileSize)
            lastBannerMessage = "Sent \(url.lastPathComponent)"
            lastErrorMessage = nil
            return TransferReceipt(
                transferId: item.id,
                fileName: item.fileName,
                fileSize: item.fileSize,
                totalChunks: item.totalChunks,
                sha256Hex: item.sha256Hex,
                routeId: item.routeId,
                delivered: true
            )
        }
        #endif

        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired Android device available")
        }
        if let current = activeRoute, !current.permissions.files {
            throw FfiError.PermissionDenied(
                message: "Files disabled on \(current.kind.plainName)"
            )
        }

        let path = url.path
        var isDir: ObjCBool = false
        if FileManager.default.fileExists(atPath: path, isDirectory: &isDir), isDir.boolValue {
            let batch = try await sendFolder(url: url, deviceId: targetId)
            return TransferReceipt(
                transferId: batch.batchId,
                fileName: url.lastPathComponent,
                fileSize: batch.totalBytes,
                totalChunks: max(1, batch.totalFiles),
                sha256Hex: "",
                routeId: batch.routeId,
                delivered: batch.deliveredFiles == batch.totalFiles
            )
        }

        let receipt = try await Self.runOffMain {
            try engine.sendFile(deviceId: targetId, filePath: path)
        }
        transfers.removeAll(where: { $0.id == receipt.transferId })
        transfers.insert(
            TransferFeedItem(
                id: receipt.transferId,
                fileName: receipt.fileName,
                fileSize: receipt.fileSize,
                totalChunks: receipt.totalChunks,
                completedChunks: receipt.totalChunks,
                sha256Hex: receipt.sha256Hex,
                routeId: receipt.routeId,
                direction: .outbound,
                status: receipt.delivered ? .verified : .queued
            ),
            at: 0
        )
        drainEngineEvents()
        lastBannerMessage = "Sent \(receipt.fileName)"
        lastErrorMessage = nil
        return receipt
    }

    /// Recursively transfers a folder while preserving its relative directory structure.
    @discardableResult
    public func sendFolder(url: URL, deviceId: String? = nil) async throws -> BatchTransferReceipt {
        let accessed = url.startAccessingSecurityScopedResource()
        defer {
            if accessed {
                url.stopAccessingSecurityScopedResource()
            }
        }
        #if DEBUG
        if demoMode.isActive {
            let item = try demoMode.simulateFileTransfer(
                fileName: "\(url.lastPathComponent)/ (Folder)",
                fileSize: 4 * 1024 * 1024
            )
            lastBannerMessage = "Sent \(url.lastPathComponent)"
            return BatchTransferReceipt(
                batchId: item.id,
                totalFiles: 4,
                totalBytes: item.fileSize,
                deliveredFiles: 4,
                corruptFiles: 0,
                routeId: item.routeId
            )
        }
        #endif
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired Android device available")
        }
        if let current = activeRoute, !current.permissions.files {
            throw FfiError.PermissionDenied(
                message: "Files disabled on \(current.kind.plainName)"
            )
        }
        let path = url.path
        let receipt = try await Self.runOffMain {
            try engine.sendFolder(deviceId: targetId, folderPath: path)
        }
        transfers.insert(
            TransferFeedItem(
                id: receipt.batchId,
                fileName: "\(url.lastPathComponent)/ (\(receipt.totalFiles) files)",
                fileSize: receipt.totalBytes,
                totalChunks: max(1, receipt.totalFiles),
                completedChunks: receipt.deliveredFiles,
                sha256Hex: "",
                routeId: receipt.routeId,
                direction: .outbound,
                status: receipt.deliveredFiles == receipt.totalFiles ? .verified : .queued
            ),
            at: 0
        )
        drainEngineEvents()
        lastBannerMessage = "Sent \(url.lastPathComponent) (\(receipt.totalFiles) files)"
        lastErrorMessage = nil
        return receipt
    }

    /// Cancels an active transfer cleanly.
    @discardableResult
    public func cancelTransfer(transferId: String) -> Bool {
        guard let engine else { return false }
        let cancelled = engine.cancelTransfer(transferId: transferId)
        if cancelled {
            lastBannerMessage = "Transfer cancelled"
        }
        return cancelled
    }

    /// Refreshes a paired Android device's private LAN route (e.g. discovered via `_brimdrop._udp` Bonjour).
    @discardableResult
    public func refreshLanRoute(deviceId: String, lanAddr: String) throws -> RouteRecord {
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        let updated = try engine.refreshLanRoute(deviceId: deviceId, lanAddr: lanAddr)
        refreshStateFromEngine()
        drainEngineEvents()
        return updated
    }

    /// Executes the real embedded Rust + `iroh` 16 MiB QUIC loopback self-test off the main actor.
    @discardableResult
    public func runLoopbackSelfTest() async throws -> LoopbackSelftestReport {
        guard let engine else {
            throw FfiError.TransportError(message: "Brimdrop engine not initialized")
        }
        isRunningSelftest = true
        lastErrorMessage = nil
        defer { isRunningSelftest = false }

        do {
            let report = try await Self.runOffMain {
                try engine.runLocalLoopbackSelftest()
            }
            latestSelftestReport = report
            lastBannerMessage = report.summary
            return report
        } catch {
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    public func notifyNetworkChanged() async {
        guard let engine else { return }
        do {
            try await Self.runOffMain {
                try engine.notifyNetworkChanged()
            }
            refreshStateFromEngine()
            drainEngineEvents()
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    public func notifySystemWake() async {
        guard let engine else { return }
        do {
            try await Self.runOffMain {
                try engine.notifySystemWake()
            }
            refreshStateFromEngine()
            drainEngineEvents()
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    /// Drains pending `CoreEvent` items from Rust and updates SwiftUI state.
    @discardableResult
    public func drainEngineEvents() -> [CoreEvent] {
        guard let engine else { return [] }
        let events = engine.pollEvents()
        guard !events.isEmpty else { return [] }

        for event in events {
            processEngineEvent(event)
        }

        return events
    }

    /// Processes a single `CoreEvent` from Rust into `@Observable` UI state.
    /// Exposed `internal` so unit tests can exercise `FfiEventKind.fileReceived` and other events directly.
    internal func processEngineEvent(_ event: CoreEvent) {
        switch event.kind {
        case .notificationReceived:
            let rawTitle = event.title ?? "Android"
            let parts = rawTitle.split(separator: ":", maxSplits: 1).map {
                $0.trimmingCharacters(in: .whitespaces)
            }
            let appName = parts.count == 2 ? parts[0] : "Android"
            let title = parts.count == 2 ? parts[1] : rawTitle
            let body = event.body ?? ""
            let item = NotificationFeedItem(
                id: "evt-\(event.eventId)",
                appName: appName,
                title: title,
                body: body,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix)),
                isOtpRedacted: false,
                routeLabel: activeRoute?.kind.displayName,
                deviceId: event.deviceId
            )
            notifications.insert(item, at: 0)
            if notifications.count > 100 {
                notifications.removeLast(notifications.count - 100)
            }
            deliverLocalUserNotification(item)

        case .clipboardReceived:
            let clipMeta = Self.parseClipboardEventMetadata(from: event.payloadJson)
            if clipMeta?.hasBinary == true,
               let engine,
               let devId = event.deviceId,
               let latest = engine.clipboardHistory(deviceId: devId).first(where: { $0.payloadB64 != nil }),
               let b64 = latest.payloadB64,
               let imageData = Data(base64Encoded: b64)
            {
                if clipboardWatcher.applyRemoteClipboardImage(imageData) {
                    let kb = max(1, imageData.count / 1024)
                    clipboardHistory.insert(
                        ClipboardActivityRecord(
                            id: "evt-\(event.eventId)",
                            preview: "Image from Android (\(kb) KB)",
                            direction: .inbound,
                            routeLabel: activeRoute?.kind.displayName ?? "QUIC"
                        ),
                        at: 0
                    )
                    lastBannerMessage = "Image copied to Mac clipboard (\(kb) KB)."
                }
            } else if let text = event.body, !text.isEmpty {
                if clipboardWatcher.applyRemoteClipboard(text) {
                    clipboardHistory.insert(
                        ClipboardActivityRecord(
                            id: "evt-\(event.eventId)",
                            preview: String(text.prefix(120)),
                            direction: .inbound,
                            routeLabel: activeRoute?.kind.displayName ?? "QUIC"
                        ),
                        at: 0
                    )
                }
            }

        case .fileReceived:
            let metadata = Self.parseReceivedFileMetadata(from: event.payloadJson)
            let fileName = metadata?.fileName ?? event.title ?? "Received File"
            let savedPath = metadata?.savedPath ?? event.body
            let transferId = metadata?.transferId ?? "recv-\(event.eventId)"
            let fileSize = metadata?.fileSize ?? Self.fileSizeAtPath(savedPath)
            let sha256Hex = metadata?.sha256Hex ?? ""
            let isVerified = metadata?.verified ?? true
            let chunkCount = UInt32(max(1, (fileSize + 262_143) / 262_144))

            let transfer = TransferFeedItem(
                id: transferId,
                fileName: fileName,
                fileSize: fileSize,
                totalChunks: chunkCount,
                completedChunks: chunkCount,
                sha256Hex: sha256Hex,
                routeId: event.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                direction: .inbound,
                status: isVerified ? .verified : .failed(reason: "SHA-256 verification failed"),
                savedFilePath: (savedPath?.isEmpty == false) ? savedPath : nil,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix))
            )
            transfers.removeAll(where: { $0.id == transfer.id })
            transfers.insert(transfer, at: 0)
            if transfers.count > 50 {
                transfers.removeLast(transfers.count - 50)
            }
            lastBannerMessage = "Received \(fileName)"
            deliverLocalUserNotification(
                NotificationFeedItem(
                    id: "file-notif-\(transfer.id)",
                    appName: "Brimdrop",
                    title: "File Received",
                    body: "\(fileName) (\(transfer.formattedSize)) saved.",
                    timestamp: transfer.timestamp
                )
            )

        case .devicePaired, .deviceRevoked, .routeUpdated, .engineStarted, .engineStopped, .networkChanged, .systemWake:
            refreshStateFromEngine()

        case .telemetryUpdated:
            if let engine, let devId = event.deviceId, let t = engine.getDeviceTelemetry(deviceId: devId) {
                telemetryByDevice[devId] = t
            }

        case .recentMediaUpdated:
            if let engine, let devId = event.deviceId {
                recentMediaByDevice[devId] = engine.listRecentMedia(deviceId: devId)
            }

        case .notificationDismissed:
            if let notifId = event.title {
                notifications.removeAll(where: { $0.id == notifId })
            }

        case .openUrlRequested:
            if let urlStr = event.body,
               let url = URL(string: urlStr),
               let scheme = url.scheme?.lowercased(),
               scheme == "https" || scheme == "http"
            {
                NSWorkspace.shared.open(url)
                lastBannerMessage = "Opened URL from Android: \(urlStr)"
            }

        case .transferProgress:
            if let meta = Self.parseTransferProgressMetadata(from: event.payloadJson),
               let tid = meta.transferId
            {
                let total = max(UInt64(1), meta.totalBytes ?? 1)
                let done = min(total, meta.bytesTransferred ?? 0)
                let pct = Double(done) / Double(total)
                let item = TransferFeedItem(
                    id: tid,
                    fileName: meta.fileName ?? event.title ?? "Transfer",
                    fileSize: total,
                    totalChunks: UInt32(max(1, (total + 262_143) / 262_144)),
                    completedChunks: UInt32((done + 262_143) / 262_144),
                    sha256Hex: "",
                    routeId: event.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                    direction: .outbound,
                    status: .inProgress(progress: pct)
                )
                transfers.removeAll(where: { $0.id == tid })
                transfers.insert(item, at: 0)
            }

        case .transferCancelled:
            if let meta = Self.parseTransferProgressMetadata(from: event.payloadJson),
               let tid = meta.transferId
            {
                if let idx = transfers.firstIndex(where: { $0.id == tid }) {
                    let old = transfers[idx]
                    transfers[idx] = TransferFeedItem(
                        id: old.id,
                        fileName: old.fileName,
                        fileSize: old.fileSize,
                        totalChunks: old.totalChunks,
                        completedChunks: old.completedChunks,
                        sha256Hex: old.sha256Hex,
                        routeId: old.routeId,
                        direction: old.direction,
                        status: .interrupted(completedChunks: old.completedChunks, totalChunks: old.totalChunks)
                    )
                }
                lastBannerMessage = "Transfer cancelled"
            }

        case .notificationSent, .notificationReplyReceived, .clipboardSent, .fileSent,
             .batchCompleted, .ringPhoneRequested, .mediaControlRequested, .mediaPullRequested:
            break
        }
    }

    private struct ReceivedClipboardEventPayload: Decodable {
        let id: String?
        let mimeType: String?
        let hasBinary: Bool?

        enum CodingKeys: String, CodingKey {
            case id
            case mimeType = "mime_type"
            case hasBinary = "has_binary"
        }
    }

    private static func parseClipboardEventMetadata(from payloadJson: String?) -> ReceivedClipboardEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(ReceivedClipboardEventPayload.self, from: data)
    }

    private struct TransferProgressEventPayload: Decodable {
        let transferId: String?
        let fileName: String?
        let bytesTransferred: UInt64?
        let totalBytes: UInt64?
        let throughputMbps: Double?
        let etaSecs: UInt64?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case fileName = "file_name"
            case bytesTransferred = "bytes_transferred"
            case totalBytes = "total_bytes"
            case throughputMbps = "throughput_mbps"
            case etaSecs = "eta_secs"
        }
    }

    private static func parseTransferProgressMetadata(from payloadJson: String?) -> TransferProgressEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(TransferProgressEventPayload.self, from: data)
    }

    private struct ReceivedFileEventPayload: Decodable {
        let transferId: String?
        let fileName: String?
        let fileSize: UInt64?
        let sha256Hex: String?
        let savedPath: String?
        let verified: Bool?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case fileName = "file_name"
            case fileSize = "file_size"
            case sha256Hex = "sha256_hex"
            case savedPath = "saved_path"
            case verified
        }
    }

    private static func parseReceivedFileMetadata(from payloadJson: String?) -> ReceivedFileEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(ReceivedFileEventPayload.self, from: data)
    }

    private static func fileSizeAtPath(_ path: String?) -> UInt64 {
        guard let path, !path.isEmpty,
              let attrs = try? FileManager.default.attributesOfItem(atPath: path),
              let size = attrs[.size] as? UInt64
        else {
            return 0
        }
        return size
    }

    // MARK: - Killer Companion Actions (Phone Link / Quick Share / KDE Connect parity+)

    public func replyToNotification(id: String, text: String) throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.replyToNotification(id: id, replyText: text)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired device active")
        }
        try engine.replyNotification(deviceId: deviceId, notificationId: id, replyText: text)
        notifications.removeAll(where: { $0.id == id })
        lastBannerMessage = "Reply sent"
    }

    public func dismissNotification(id: String) throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.dismissNotification(id: id)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired device active")
        }
        try engine.dismissNotification(deviceId: deviceId, notificationId: id)
        notifications.removeAll(where: { $0.id == id })
    }

    public func clearAllNotifications() {
        let items = displayedNotifications
        for item in items {
            try? dismissNotification(id: item.id)
        }
        notifications.removeAll()
    }

    public func ringPhone(durationSecs: UInt32 = 20, stop: Bool = false) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            demoMode.ringPhone(stop: stop)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        do {
            try engine.ringPhone(deviceId: deviceId, durationSecs: durationSecs, stop: stop)
            isRingingPhone = !stop
            lastBannerMessage = stop ? nil : "Ringing phone…"
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    public func openUrlOnPhone(_ urlString: String) throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.openUrl(urlString)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            throw FfiError.SessionError(message: "No paired device active")
        }
        _ = try engine.openUrl(deviceId: deviceId, url: urlString)
        lastBannerMessage = "Opened link on phone"
    }

    public func sendMediaControl(_ action: FfiMediaAction) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            demoMode.sendMediaControl(action)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        do {
            try engine.sendMediaControl(deviceId: deviceId, action: action)
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    public func pullRecentMedia(mediaId: String) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            _ = try? demoMode.pullRecentMedia(mediaId: mediaId)
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        do {
            try engine.requestMediaPull(deviceId: deviceId, mediaId: mediaId)
            lastBannerMessage = "Downloading photo…"
        } catch {
            lastErrorMessage = Self.describe(error)
        }
    }

    public func setTrustedAutoAccept(_ enabled: Bool) {
        #if DEBUG
        if demoMode.isActive {
            demoMode.setTrustedAutoAccept(enabled)
            return
        }
        #endif
        trustedAutoAccept = enabled
        if let engine, let deviceId = activeDevice?.deviceId {
            try? engine.setTrustedAutoAccept(deviceId: deviceId, enabled: enabled)
        }
    }

    public func exportDiagnosticsJson() -> String {
        #if DEBUG
        if demoMode.isActive {
            return demoMode.exportDiagnosticsJson()
        }
        #endif
        return engine?.exportDiagnosticsJson() ?? "{}"
    }

    public func clearBannerAndError() {
        lastBannerMessage = nil
        lastErrorMessage = nil
    }

    // MARK: - Private Helpers

    private func configureClipboardCallbacks() {
        clipboardWatcher.canSyncClipboard = { [weak self] in
            guard let self else { return false }
            return self.activeRoute?.permissions.clipboard ?? false
        }
        clipboardWatcher.onLocalClipboardChanged = { [weak self] text in
            guard let self else { return }
            guard self.isDemoMode || self.activeDevice != nil else { return }
            do {
                try self.sendClipboard(text: text)
            } catch {
                self.lastErrorMessage = Self.describe(error)
            }
        }
        clipboardWatcher.onLocalClipboardImageChanged = { [weak self] pngData in
            guard let self else { return }
            guard self.isDemoMode || self.activeDevice != nil else { return }
            do {
                try self.sendClipboardImage(pngData: pngData)
            } catch {
                self.lastErrorMessage = Self.describe(error)
            }
        }
        clipboardWatcher.onScopeBlocked = { [weak self] reason in
            self?.lastBannerMessage = reason
        }
        clipboardWatcher.onSensitiveClipboardBlocked = { [weak self] reason in
            self?.lastBannerMessage = reason
        }
    }

    private func startEventPolling() {
        guard pollTask == nil else { return }
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard !Task.isCancelled, let self else { break }
                _ = self.drainEngineEvents()
            }
        }
    }

    private func startNetworkMonitor() {
        guard pathMonitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let ifaceNames = path.availableInterfaces.map(\.name).sorted().joined(separator: ",")
            let signature = "\(path.status)-\(ifaceNames)"
            Task { @MainActor [weak self] in
                guard let self else { return }
                let previous = self.lastPathSignature
                self.lastPathSignature = signature
                guard previous != nil, previous != signature else { return }
                await self.notifyNetworkChanged()
            }
        }
        monitor.start(queue: pathMonitorQueue)
        pathMonitor = monitor
    }

    private func startWakeObserver() {
        guard wakeObserver == nil else { return }
        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                await self?.notifySystemWake()
            }
        }
    }

    private func requestNotificationAuthorizationIfInteractive() {
        guard Self.canUseUserNotifications else { return }
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    private func deliverLocalUserNotification(_ item: NotificationFeedItem) {
        guard Self.canUseUserNotifications, !item.isOtpRedacted else { return }
        let content = UNMutableNotificationContent()
        content.title = item.appName
        content.subtitle = item.title
        content.body = item.body
        let request = UNNotificationRequest(identifier: item.id, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request)
    }

    private static var canUseUserNotifications: Bool {
        if ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil {
            return false
        }
        return Bundle.main.bundleURL.pathExtension == "app" && Bundle.main.bundleIdentifier != nil
    }

    private static func defaultAppSupportDir() -> String {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
        return base.appendingPathComponent("Brimdrop", isDirectory: true).path
    }

    private nonisolated static func runOffMain<T: Sendable>(
        _ operation: @escaping @Sendable () throws -> T
    ) async throws -> T {
        try await Task.detached {
            try operation()
        }.value
    }

    private static func describe(_ error: Error) -> String {
        if let ffiError = error as? FfiError {
            return ffiError.userFriendlyMessage
        }
        return error.localizedDescription
    }
}
