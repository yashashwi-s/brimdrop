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
    public private(set) var ringState: RingState = .idle
    public var isRingingPhone: Bool { ringState.isRinging }
    public private(set) var trustedAutoAccept: Bool = true
    public private(set) var pendingFileOffers: [PendingFileOffer] = []
    public var autoSyncClipboard: Bool {
        didSet {
            userDefaults.set(autoSyncClipboard, forKey: Self.autoSyncClipboardKey)
            clipboardWatcher.isEnabled = autoSyncClipboard
            if autoSyncClipboard && isEngineRunning {
                seedCurrentPasteboardIfNeeded()
            }
        }
    }
    public private(set) var clipboardState: FfiClipboardState?
    public private(set) var clipboardStatusText: String?
    public var isPopoverOpen: Bool = false
    public var isPopoverPinned: Bool = false
    @ObservationIgnored
    public var onIncomingFileOffer: ((PendingFileOffer) -> Void)?
    @ObservationIgnored
    public var onRequestOpenPopover: (() -> Void)?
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

    private static let autoSyncClipboardKey = "brimdrop.autoSyncClipboard"
    private static let maxTerminalTransferIds = 128

    @ObservationIgnored
    private let engine: BrimdropEngine?
    @ObservationIgnored
    private let dataDirPath: String
    @ObservationIgnored
    private let enableSystemObservers: Bool
    @ObservationIgnored
    private let userDefaults: UserDefaults
    @ObservationIgnored
    private var pathMonitor: NWPathMonitor?
    @ObservationIgnored
    private let pathMonitorQueue = DispatchQueue(label: "com.brimdrop.network.pathmonitor")
    @ObservationIgnored
    private var wakeObserver: NSObjectProtocol?
    @ObservationIgnored
    private var pollTask: Task<Void, Never>?
    @ObservationIgnored
    private var ringSafetyTimerTask: Task<Void, Never>?
    @ObservationIgnored
    private var offerExpiryTasks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored
    private var terminalTransferTimestamps: [String: Date] = [:]
    private static let terminalSuppressionWindow: TimeInterval = 2.0
    @ObservationIgnored
    private var customSaveFolderURL: URL?
    public private(set) var customSaveFolderPath: String?
    public var effectiveSaveFolderPath: String {
        customSaveFolderPath ?? receivedFilesDir
    }
    public var formattedSaveFolderPath: String {
        let path = effectiveSaveFolderPath
        let home = FileManager.default.homeDirectoryForCurrentUser.path
        if path == home {
            return "~"
        }
        if path.hasPrefix(home + "/") {
            return "~" + String(path.dropFirst(home.count))
        }
        return path
    }
    private static let customSaveBookmarkDefaultsKey = "brimdrop.customSaveFolderBookmark"
    private static let customSavePathDefaultsKey = "brimdrop.customSaveFolderPath"
    @ObservationIgnored
    private var notificationDelegate: FileOfferNotificationDelegate?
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
        return ringState.isRinging
    }

    public var displayedTrustedAutoAccept: Bool {
        #if DEBUG
        if demoMode.isActive { return demoMode.trustedAutoAccept }
        #endif
        return trustedAutoAccept
    }

    public var displayedPendingFileOffers: [PendingFileOffer] {
        #if DEBUG
        if demoMode.isActive { return [] }
        #endif
        return pendingFileOffers
    }

    public var displayedClipboardState: FfiClipboardState? {
        #if DEBUG
        if demoMode.isActive { return nil }
        #endif
        return clipboardState
    }

    public var activePhoneName: String {
        activeDevice?.deviceName ?? "Phone"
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
        enableSystemObservers: Bool = true,
        userDefaults: UserDefaults = .standard
    ) {
        let resolvedDir = dataDir ?? Self.defaultAppSupportDir()
        let resolvedName = deviceName ?? Host.current().localizedName ?? "Mac"
        self.dataDirPath = resolvedDir
        self.enableSystemObservers = enableSystemObservers
        self.userDefaults = userDefaults
        let savedAutoSync: Bool
        if userDefaults.object(forKey: Self.autoSyncClipboardKey) == nil {
            savedAutoSync = true
        } else {
            savedAutoSync = userDefaults.bool(forKey: Self.autoSyncClipboardKey)
        }
        self.autoSyncClipboard = savedAutoSync
        #if DEBUG
        self.demoMode = DemoModeService()
        #endif
        let watcher = ClipboardWatcher(pasteboard: pasteboard)
        watcher.isEnabled = savedAutoSync
        self.clipboardWatcher = watcher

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
        restoreCustomSaveFolderBookmark()
        refreshStateFromEngine()
    }

    deinit {
        pollTask?.cancel()
        ringSafetyTimerTask?.cancel()
        for task in offerExpiryTasks.values {
            task.cancel()
        }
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
            configureUserNotificationCategories()
            requestNotificationAuthorizationIfInteractive()
            if autoSyncClipboard {
                seedCurrentPasteboardIfNeeded()
            }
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
        if let activeId = activeDevice?.deviceId {
            trustedAutoAccept = engine.isTrustedAutoAccept(deviceId: activeId)
            clipboardState = engine.clipboardState(deviceId: activeId)
        } else {
            clipboardState = nil
        }
        discoveredLanAddrs = LocalNetworkDiscovery.discoverLanSocketAddrs(boundSockets: status.boundSockets)
    }

    private func refreshConnectionStatusOnly() {
        guard let engine else { return }
        let status = engine.connectionStatus()
        if status.state != connectionStatus.state
            || status.activeDeviceId != connectionStatus.activeDeviceId
            || status.activeRouteId != connectionStatus.activeRouteId
            || status.pairedDeviceCount != connectionStatus.pairedDeviceCount
        {
            refreshStateFromEngine()
            return
        }
        connectionStatus = status
        if let activeId = activeDevice?.deviceId {
            clipboardState = engine.clipboardState(deviceId: activeId)
        }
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
        try sendClipboardImage(data: pngData, mimeType: "image/png", deviceId: deviceId)
    }

    public func sendClipboardImage(data: Data, mimeType: String, deviceId: String? = nil) throws {
        guard !data.isEmpty, data.count <= ClipboardWatcher.maxImageBytes else {
            throw FfiError.InvalidInput(message: "Clipboard image must be 1 byte to 4 MiB.")
        }
        #if DEBUG
        if demoMode.isActive {
            _ = try demoMode.simulateClipboardSync(text: "Photo", direction: .outbound)
            clipboardWatcher.markExplicitlySentImage(data)
            lastBannerMessage = "Photo sent to clipboard"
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
            mimeType: mimeType,
            text: nil,
            payloadB64: data.base64EncodedString()
        )
        clipboardWatcher.markExplicitlySentImage(data)
        let routeName = activeRoute?.kind.plainName ?? "Connection"
        clipboardHistory.insert(
            ClipboardActivityRecord(
                preview: "Photo",
                direction: .outbound,
                routeLabel: routeName
            ),
            at: 0
        )
        drainEngineEvents()
        lastBannerMessage = "Photo sent to clipboard"
        lastErrorMessage = nil
    }

    public func sendCurrentPasteboard() {
        if clipboardWatcher.isCurrentPasteboardSensitive() {
            lastBannerMessage = "Protected password-manager item not sent"
            lastErrorMessage = nil
            return
        }
        // Image-first when pasteboard holds a photo (Photos, Chrome/Safari, Screenshots, Finder Cmd+C)
        if clipboardWatcher.shouldPreferImageOnCurrentPasteboard(),
           let imagePayload = clipboardWatcher.currentPasteboardImagePayload()
        {
            dispatchImageClipboardSync(payload: imagePayload, explicit: true)
            return
        }
        if let text = clipboardWatcher.currentPasteboardText() {
            #if DEBUG
            if demoMode.isActive {
                do {
                    try sendClipboard(text: text)
                } catch {
                    lastErrorMessage = Self.describe(error)
                }
                return
            }
            #endif
            Task { @MainActor [weak self] in
                _ = await self?.syncLocalClipboardToEngine(
                    mimeType: "text/plain",
                    text: text,
                    payloadB64: nil,
                    rawImageData: nil,
                    preview: String(text.prefix(120)),
                    explicit: true
                )
            }
            return
        }
        if let imagePayload = clipboardWatcher.currentPasteboardImagePayload() {
            dispatchImageClipboardSync(payload: imagePayload, explicit: true)
            return
        }
        lastErrorMessage = "Your Mac clipboard is empty."
    }

    private func dispatchImageClipboardSync(payload: ClipboardImagePayload, explicit: Bool) {
        #if DEBUG
        if demoMode.isActive {
            do {
                try sendClipboardImage(data: payload.data, mimeType: payload.mimeType)
            } catch {
                lastErrorMessage = Self.describe(error)
            }
            return
        }
        #endif
        Task { @MainActor [weak self] in
            _ = await self?.syncLocalClipboardToEngine(
                mimeType: payload.mimeType,
                text: nil,
                payloadB64: payload.data.base64EncodedString(),
                rawImageData: payload.data,
                preview: "Photo",
                explicit: explicit
            )
        }
    }

    @discardableResult
    internal func syncLocalClipboardToEngine(
        mimeType: String,
        text: String?,
        payloadB64: String?,
        rawImageData: Data? = nil,
        preview: String,
        explicit: Bool,
        deviceId: String? = nil
    ) async -> FfiClipboardSyncOutcome? {
        guard let engine else {
            if explicit {
                lastErrorMessage = "Brimdrop engine not initialized"
            }
            return nil
        }
        guard let targetId = deviceId ?? activeDevice?.deviceId else {
            if explicit {
                lastErrorMessage = "No paired Android device available"
            }
            return nil
        }
        if let current = activeRoute, !current.permissions.clipboard {
            if let text {
                clipboardWatcher.clearLastSentDigest(ifMatchesText: text)
            } else if let rawImageData {
                clipboardWatcher.clearLastSentDigest(ifMatchesImage: rawImageData)
            }
            if explicit {
                lastErrorMessage = "Clipboard disabled on \(current.kind.plainName)"
            }
            return nil
        }

        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        do {
            let outcome = try await Self.runOffMain {
                try engine.setLocalClipboard(
                    deviceId: targetId,
                    mimeType: mimeType,
                    text: text,
                    payloadB64: payloadB64,
                    updatedAtMs: nowMs
                )
            }
            clipboardState = engine.clipboardState(deviceId: targetId)
            switch outcome {
            case .sent:
                if let text {
                    clipboardWatcher.markExplicitlySent(text)
                } else if let rawImageData {
                    clipboardWatcher.markExplicitlySentImage(rawImageData)
                }
                let routeName = activeRoute?.kind.plainName ?? "Connection"
                clipboardHistory.insert(
                    ClipboardActivityRecord(
                        preview: preview,
                        direction: .outbound,
                        routeLabel: routeName
                    ),
                    at: 0
                )
                if clipboardHistory.count > 50 {
                    clipboardHistory.removeLast(clipboardHistory.count - 50)
                }
                clipboardStatusText = "Clipboard synced · just now"
                if explicit {
                    lastBannerMessage = "Clipboard synced · just now"
                }
                lastErrorMessage = nil

            case .pendingOffline:
                // Never burn a digest when offline so offline copies stay cleanly retryable
                // and auto-sync on reconnect via core reconciliation.
                if let text {
                    clipboardWatcher.clearLastSentDigest(ifMatchesText: text)
                } else if let rawImageData {
                    clipboardWatcher.clearLastSentDigest(ifMatchesImage: rawImageData)
                }
                let msg = "Will sync when \(activePhoneName) reconnects"
                clipboardStatusText = msg
                if explicit {
                    lastBannerMessage = msg
                }
                lastErrorMessage = nil

            case .unchanged:
                if explicit {
                    lastBannerMessage = "Clipboard already in sync"
                    lastErrorMessage = nil
                }
            }
            return outcome
        } catch {
            if let text {
                clipboardWatcher.clearLastSentDigest(ifMatchesText: text)
            } else if let rawImageData {
                clipboardWatcher.clearLastSentDigest(ifMatchesImage: rawImageData)
            }
            if explicit {
                lastErrorMessage = Self.describe(error)
            }
            return nil
        }
    }

    internal func seedCurrentPasteboardIfNeeded() {
        guard autoSyncClipboard, !isDemoMode, activeDevice != nil else { return }
        guard !clipboardWatcher.isCurrentPasteboardSensitive() else { return }
        if clipboardWatcher.shouldPreferImageOnCurrentPasteboard(),
           let imagePayload = clipboardWatcher.currentPasteboardImagePayload()
        {
            dispatchImageClipboardSync(payload: imagePayload, explicit: false)
        } else if let text = clipboardWatcher.currentPasteboardText() {
            Task { @MainActor [weak self] in
                _ = await self?.syncLocalClipboardToEngine(
                    mimeType: "text/plain",
                    text: text,
                    payloadB64: nil,
                    rawImageData: nil,
                    preview: String(text.prefix(120)),
                    explicit: false
                )
            }
        } else if let imagePayload = clipboardWatcher.currentPasteboardImagePayload() {
            dispatchImageClipboardSync(payload: imagePayload, explicit: false)
        }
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

        do {
            let receipt = try await Self.runOffMain {
                try engine.sendFile(deviceId: targetId, filePath: path)
            }
            markTransferTerminal(receipt.transferId)
            drainEngineEvents()
            if !transfers.contains(where: { $0.id == receipt.transferId }) {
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
                        status: receipt.delivered ? .verified : .queued,
                        bytesTransferred: receipt.fileSize
                    ),
                    at: 0
                )
                if transfers.count > 50 {
                    transfers.removeLast(transfers.count - 50)
                }
            }
            lastBannerMessage = receipt.delivered ? "Sent \(receipt.fileName)" : "Queued \(receipt.fileName)"
            lastErrorMessage = nil
            return receipt
        } catch {
            drainEngineEvents()
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    /// Unified entry point for sending mixed files and folders from menu bar drops,
    /// popover drops, Finder Services, and file/folder pickers.
    public func sendItems(_ urls: [URL], deviceId: String? = nil) async {
        guard !urls.isEmpty else { return }
        guard activeDevice != nil else {
            lastErrorMessage = "Pair an Android phone first."
            return
        }
        if !isDemoMode && displayedConnectionStatus.state != .connected {
            lastErrorMessage = "Connect to \(activePhoneName) first."
            return
        }

        for url in urls {
            let accessed = url.startAccessingSecurityScopedResource()
            var isDir: ObjCBool = false
            let exists = FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir)
            if accessed {
                url.stopAccessingSecurityScopedResource()
            }
            guard exists else {
                lastErrorMessage = "Couldn't access \(url.lastPathComponent)."
                continue
            }
            do {
                if isDir.boolValue {
                    _ = try await sendFolder(url: url, deviceId: deviceId)
                } else {
                    _ = try await sendFile(url: url, deviceId: deviceId)
                }
            } catch {
                lastErrorMessage = Self.describe(error)
            }
        }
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
        do {
            let receipt = try await Self.runOffMain {
                try engine.sendFolder(deviceId: targetId, folderPath: path)
            }
            markTransferTerminal(receipt.batchId)
            drainEngineEvents()
            if !transfers.contains(where: { $0.id == receipt.batchId }) {
                let fileWord = receipt.totalFiles == 1 ? "file" : "files"
                transfers.insert(
                    TransferFeedItem(
                        id: receipt.batchId,
                        fileName: "\(url.lastPathComponent)/ (\(receipt.totalFiles) \(fileWord))",
                        fileSize: receipt.totalBytes,
                        totalChunks: max(1, receipt.totalFiles),
                        completedChunks: receipt.deliveredFiles,
                        sha256Hex: "",
                        routeId: receipt.routeId,
                        direction: .outbound,
                        status: receipt.deliveredFiles == receipt.totalFiles ? .verified : .queued,
                        bytesTransferred: receipt.totalBytes,
                        batchId: receipt.batchId
                    ),
                    at: 0
                )
                if transfers.count > 50 {
                    transfers.removeLast(transfers.count - 50)
                }
            }
            let fileWord = receipt.totalFiles == 1 ? "file" : "files"
            lastBannerMessage = "Sent \(url.lastPathComponent) (\(receipt.totalFiles) \(fileWord))"
            lastErrorMessage = nil
            return receipt
        } catch {
            drainEngineEvents()
            lastErrorMessage = Self.describe(error)
            throw error
        }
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
            let meta = Self.parseNotificationReceivedMetadata(from: event.payloadJson)
            let rawTitle = event.title ?? "Android"
            let parts = rawTitle.split(separator: ":", maxSplits: 1).map {
                $0.trimmingCharacters(in: .whitespaces)
            }
            let parsedApp = (meta?.appName?.isEmpty == false) ? meta!.appName! : (parts.count == 2 ? parts[0] : "Android")
            let title = parts.count == 2 ? parts[1] : rawTitle
            let body = event.body ?? ""
            let notifId = (meta?.notificationId?.isEmpty == false) ? meta!.notificationId! : "evt-\(event.eventId)"
            let item = NotificationFeedItem(
                id: notifId,
                appName: parsedApp,
                title: title,
                body: body,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix)),
                isOtpRedacted: false,
                routeLabel: activeRoute?.kind.displayName,
                deviceId: event.deviceId
            )
            notifications.removeAll(where: { $0.id == notifId })
            notifications.insert(item, at: 0)
            if notifications.count > 100 {
                notifications.removeLast(notifications.count - 100)
            }
            deliverLocalUserNotification(item)

        case .clipboardReceived:
            guard autoSyncClipboard else {
                if let engine, let devId = event.deviceId ?? activeDevice?.deviceId {
                    clipboardState = engine.clipboardState(deviceId: devId)
                }
                break
            }
            let clipMeta = Self.parseClipboardEventMetadata(from: event.payloadJson)
            let isBinary = clipMeta?.hasBinary == true || (clipMeta?.mimeType?.lowercased().hasPrefix("image/") == true)
            if isBinary,
               let engine,
               let devId = event.deviceId ?? activeDevice?.deviceId
            {
                let history = engine.clipboardHistory(deviceId: devId)
                let matched: ClipboardHistoryRecord? = {
                    if let sha = clipMeta?.sha256Hex, !sha.isEmpty,
                       let exact = history.first(where: { $0.sha256Hex == sha && $0.payloadB64 != nil })
                    {
                        return exact
                    }
                    if let id = clipMeta?.id, !id.isEmpty,
                       let byId = history.first(where: { $0.id == id && $0.payloadB64 != nil })
                    {
                        return byId
                    }
                    return history.first(where: { $0.payloadB64 != nil })
                }()
                if let matched,
                   let b64 = matched.payloadB64,
                   let imageData = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
                   !imageData.isEmpty
                {
                    let mimeType = clipMeta?.mimeType ?? matched.mimeType
                    if clipboardWatcher.applyRemoteClipboardImage(imageData, mimeType: mimeType) {
                        clipboardHistory.insert(
                            ClipboardActivityRecord(
                                id: "evt-\(event.eventId)",
                                preview: "Photo",
                                direction: .inbound,
                                routeLabel: activeRoute?.kind.displayName ?? "QUIC"
                            ),
                            at: 0
                        )
                        clipboardStatusText = "Photo synced · just now"
                        lastBannerMessage = "Photo copied to Mac clipboard"
                    }
                }
            } else if !isBinary, let text = event.body, !text.isEmpty {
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
                    clipboardStatusText = "Clipboard synced · just now"
                }
            }
            if let engine, let devId = event.deviceId ?? activeDevice?.deviceId {
                clipboardState = engine.clipboardState(deviceId: devId)
            }

        case .fileReceived:
            let metadata = Self.parseReceivedFileMetadata(from: event.payloadJson)
            let fileName = metadata?.fileName ?? event.title ?? "Received File"
            let rawSavedPath = metadata?.savedPath ?? event.body
            let transferId = metadata?.transferId ?? "recv-\(event.eventId)"
            let fileSize = metadata?.fileSize ?? Self.fileSizeAtPath(rawSavedPath)
            let sha256Hex = metadata?.sha256Hex ?? ""
            let isVerified = metadata?.verified ?? true
            let relativePath = metadata?.relativePath
            let batchId = metadata?.batchId
            let chunkCount = UInt32(max(1, (fileSize + 262_143) / 262_144))

            markTransferTerminal(transferId)
            removePendingOffer(transferId: transferId)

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
                savedFilePath: (rawSavedPath?.isEmpty == false) ? rawSavedPath : nil,
                bytesTransferred: fileSize,
                relativePath: relativePath,
                batchId: batchId,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix))
            )
            transfers.removeAll(where: { $0.id == transfer.id })
            transfers.insert(transfer, at: 0)
            if transfers.count > 50 {
                transfers.removeLast(transfers.count - 50)
            }
            if let destDir = customSaveFolderURL, let sourcePath = rawSavedPath, !sourcePath.isEmpty {
                Task { @MainActor [weak self] in
                    let relocated = try? await Self.runOffMain {
                        Self.relocateFileOffMain(
                            sourcePath: sourcePath,
                            destDirURL: destDir,
                            fileName: fileName,
                            relativePath: relativePath
                        )
                    }
                    guard let self, let relocated,
                          let idx = self.transfers.firstIndex(where: { $0.id == transferId })
                    else { return }
                    self.transfers[idx].savedFilePath = relocated
                }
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

        case .fileSent:
            let meta = Self.parseFileSentMetadata(from: event.payloadJson)
            let tid = meta?.transferId ?? "sent-\(event.eventId)"
            let prepId = meta?.prepId
            let fileName = meta?.fileName ?? event.title ?? "Sent File"
            let fileSize = meta?.fileSize ?? 0
            let sha256Hex = meta?.sha256Hex ?? ""
            let chunkCount = UInt32(max(1, (fileSize + 262_143) / 262_144))

            markTransferTerminal(tid, prepId)
            removeMatchingTransferRows(transferId: tid, prepId: prepId)

            let deduplicated = meta?.deduplicated ?? false
            let item = TransferFeedItem(
                id: tid,
                prepId: prepId,
                fileName: fileName,
                fileSize: fileSize,
                totalChunks: chunkCount,
                completedChunks: chunkCount,
                sha256Hex: sha256Hex,
                routeId: event.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                direction: .outbound,
                status: .verified,
                bytesTransferred: deduplicated ? 0 : fileSize,
                deduplicated: deduplicated,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix))
            )
            transfers.insert(item, at: 0)
            if deduplicated {
                lastBannerMessage = "Already on \(activePhoneName) · 0 B sent"
            }
            if transfers.count > 50 {
                transfers.removeLast(transfers.count - 50)
            }

        case .devicePaired, .deviceRevoked, .routeUpdated, .engineStarted, .engineStopped, .networkChanged, .systemWake:
            refreshStateFromEngine()

        case .peerConnected:
            let meta = Self.parsePeerLifecycleMetadata(from: event.payloadJson)
            let devId = meta?.deviceId ?? event.deviceId
            refreshStateFromEngine()
            let phoneName = deviceName(for: devId)
            lastBannerMessage = "Connected to \(phoneName)"
            lastErrorMessage = nil

        case .peerDisconnected:
            let meta = Self.parsePeerLifecycleMetadata(from: event.payloadJson)
            let devId = meta?.deviceId ?? event.deviceId
            let phoneName = deviceName(for: devId)
            refreshStateFromEngine()
            if ringState != .idle {
                ringSafetyTimerTask?.cancel()
                ringSafetyTimerTask = nil
                ringState = .idle
                lastErrorMessage = "Lost connection to \(phoneName)"
            } else {
                lastBannerMessage = "\(phoneName) disconnected"
            }

        case .ringStateChanged:
            guard let meta = Self.parseRingStateMetadata(from: event.payloadJson) else { break }
            let phoneName = deviceName(for: event.deviceId)
            if meta.ringing {
                if !ringState.isRinging {
                    ringState = .ringing(since: Date())
                    scheduleRingSafetyTimer(durationSecs: 20, phoneName: phoneName)
                }
            } else {
                ringSafetyTimerTask?.cancel()
                ringSafetyTimerTask = nil
                ringState = .idle
                switch meta.reason {
                case "stopped_on_phone", "stopped_from_mac":
                    lastBannerMessage = "Stopped ringing on \(phoneName)"
                    lastErrorMessage = nil
                case "timeout":
                    lastBannerMessage = "\(phoneName) stopped ringing (timed out)"
                    lastErrorMessage = nil
                case "error":
                    lastErrorMessage = "Couldn't ring \(phoneName)"
                default:
                    lastBannerMessage = "\(phoneName) stopped ringing"
                    lastErrorMessage = nil
                }
            }

        case .incomingFileOffer:
            guard let meta = Self.parseIncomingFileOfferMetadata(from: event.payloadJson),
                  let tid = meta.transferId, !tid.isEmpty
            else { break }
            let fileName = meta.fileName ?? event.title ?? "Incoming file"
            let fileSize = meta.fileSize ?? 0
            let expiresIn = max(UInt64(5), meta.expiresInSecs ?? 60)
            let now = Date()
            let offer = PendingFileOffer(
                transferId: tid,
                fileName: fileName,
                fileSize: fileSize,
                expiresAt: now.addingTimeInterval(TimeInterval(expiresIn)),
                createdAt: now,
                expiresInSecs: expiresIn,
                relativePath: meta.relativePath,
                batchId: meta.batchId
            )
            pendingFileOffers.removeAll(where: { $0.transferId == tid })
            pendingFileOffers.insert(offer, at: 0)
            scheduleOfferExpiry(transferId: tid, expiresInSecs: expiresIn)
            deliverIncomingFileOfferNotification(offer)
            onIncomingFileOffer?(offer)
            lastBannerMessage = "Incoming file: \(fileName)"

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
                if isTransferTerminal(tid) || isTransferTerminal(meta.prepId) {
                    break
                }
                let total = max(UInt64(1), meta.totalBytes ?? 1)
                let done = min(total, meta.bytesTransferred ?? 0)
                let pct = Double(done) / Double(total)
                let direction: TransferDirection = (meta.direction == "inbound") ? .inbound : .outbound
                let phase = TransferPhase.fromCorePhase(meta.phase)
                let name = meta.fileName ?? event.title ?? "Transfer"
                let effectivePrepId = meta.prepId ?? (phase == .preparing ? tid : nil)
                let now = Date()
                let item = TransferFeedItem(
                    id: tid,
                    prepId: effectivePrepId,
                    fileName: name,
                    fileSize: total,
                    totalChunks: UInt32(max(1, (total + 262_143) / 262_144)),
                    completedChunks: UInt32((done + 262_143) / 262_144),
                    sha256Hex: "",
                    routeId: event.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                    direction: direction,
                    status: .inProgress(progress: pct),
                    bytesTransferred: done,
                    throughputMbps: meta.throughputMbps ?? 0,
                    phase: phase,
                    timestamp: now,
                    lastUpdatedAt: now
                )
                removeMatchingTransferRows(
                    transferId: tid,
                    prepId: phase == .preparing ? nil : effectivePrepId
                )
                transfers.insert(item, at: 0)
            }

        case .transferCancelled:
            if let meta = Self.parseTransferCancelledMetadata(from: event.payloadJson),
               let tid = meta.transferId
            {
                markTransferTerminal(tid, meta.prepId)
                let direction: TransferDirection = (meta.direction == "inbound") ? .inbound : .outbound
                if let idx = matchingTransferIndex(transferId: tid, prepId: meta.prepId) {
                    let old = transfers[idx]
                    removeMatchingTransferRows(transferId: tid, prepId: meta.prepId)
                    transfers.insert(
                        TransferFeedItem(
                            id: tid,
                            prepId: meta.prepId ?? old.prepId,
                            fileName: meta.fileName ?? old.fileName,
                            fileSize: old.fileSize,
                            totalChunks: old.totalChunks,
                            completedChunks: old.completedChunks,
                            sha256Hex: old.sha256Hex,
                            routeId: old.routeId,
                            direction: direction,
                            status: .interrupted(completedChunks: old.completedChunks, totalChunks: old.totalChunks),
                            isPreparing: false
                        ),
                        at: 0
                    )
                }
                lastBannerMessage = "Transfer cancelled"
            }

        case .transferFailed:
            let meta = Self.parseTransferFailedMetadata(from: event.payloadJson)
            let tid = meta?.transferId ?? "failed-\(event.eventId)"
            let prepId = meta?.prepId
            markTransferTerminal(tid, prepId)
            removePendingOffer(transferId: tid)

            let existing = matchingTransferIndex(transferId: tid, prepId: prepId).map { transfers[$0] }
            let fileName = meta?.fileName ?? existing?.fileName ?? event.title ?? "Transfer"
            let direction: TransferDirection = (meta?.direction == "inbound") ? .inbound : (existing?.direction ?? .outbound)
            let reasonText: String
            if meta?.resumable == true {
                reasonText = "Interrupted"
            } else if let reason = meta?.reason, !reason.isEmpty {
                reasonText = reason
            } else {
                reasonText = "Transfer failed"
            }
            removeMatchingTransferRows(transferId: tid, prepId: prepId)
            let failedItem = TransferFeedItem(
                id: tid,
                prepId: nil,
                fileName: fileName,
                fileSize: existing?.fileSize ?? 0,
                totalChunks: existing?.totalChunks ?? 1,
                completedChunks: existing?.completedChunks ?? 0,
                sha256Hex: existing?.sha256Hex ?? "",
                routeId: event.routeId ?? existing?.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                direction: direction,
                status: .failed(reason: reasonText),
                bytesTransferred: existing?.bytesTransferred ?? 0,
                isPreparing: false,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix))
            )
            transfers.insert(failedItem, at: 0)
            if transfers.count > 50 {
                transfers.removeLast(transfers.count - 50)
            }
            lastErrorMessage = "\(fileName): \(reasonText)"

        case .batchCompleted:
            let meta = Self.parseBatchCompletedMetadata(from: event.payloadJson)
            let batchId = meta?.batchId ?? meta?.transferId ?? "batch-\(event.eventId)"
            let prepId = meta?.prepId
            markTransferTerminal(batchId, meta?.transferId, prepId)
            removeMatchingTransferRows(transferId: batchId, prepId: prepId)
            if let tid = meta?.transferId, tid != batchId {
                removeMatchingTransferRows(transferId: tid, prepId: prepId)
            }
            let totalFiles = meta?.totalFiles ?? 1
            let deliveredFiles = meta?.deliveredFiles ?? totalFiles
            let corruptFiles = meta?.corruptFiles ?? 0
            let totalBytes = meta?.totalBytes ?? 0
            let direction: TransferDirection = (meta?.direction == "inbound") ? .inbound : .outbound
            let fileName = meta?.fileName ?? event.title ?? "Folder (\(totalFiles) files)"
            let status: TransferItemStatus
            if corruptFiles > 0 {
                status = .failed(reason: "\(corruptFiles) file(s) failed verification")
            } else if deliveredFiles >= totalFiles {
                status = .verified
            } else {
                status = .queued
            }
            let item = TransferFeedItem(
                id: batchId,
                prepId: prepId,
                fileName: fileName,
                fileSize: totalBytes,
                totalChunks: max(1, totalFiles),
                completedChunks: deliveredFiles,
                sha256Hex: "",
                routeId: event.routeId ?? activeRoute?.routeId ?? "iroh-direct",
                direction: direction,
                status: status,
                bytesTransferred: totalBytes,
                batchId: batchId,
                timestamp: Date(timeIntervalSince1970: TimeInterval(event.timestampUnix))
            )
            transfers.insert(item, at: 0)
            if transfers.count > 50 {
                transfers.removeLast(transfers.count - 50)
            }
            if status == .verified {
                lastBannerMessage = "Sent \(fileName)"
            }

        case .notificationSent, .notificationReplyReceived, .clipboardSent,
             .ringPhoneRequested, .mediaControlRequested, .mediaPullRequested:
            break
        }
    }

    internal func reapStalledTransfers(now: Date = Date(), timeout: TimeInterval = 30) {
        for idx in transfers.indices {
            let item = transfers[idx]
            let effectiveTimeout: TimeInterval = (item.phase == .waitingForAccept) ? 75.0 : timeout
            guard item.status.isInProgress,
                  now.timeIntervalSince(item.lastUpdatedAt) >= effectiveTimeout
            else { continue }
            markTransferTerminal(item.id, item.prepId)
            transfers[idx] = TransferFeedItem(
                id: item.id,
                prepId: nil,
                fileName: item.fileName,
                fileSize: item.fileSize,
                totalChunks: item.totalChunks,
                completedChunks: item.completedChunks,
                sha256Hex: item.sha256Hex,
                routeId: item.routeId,
                direction: item.direction,
                status: .failed(reason: "Stalled"),
                savedFilePath: item.savedFilePath,
                bytesTransferred: item.bytesTransferred,
                throughputMbps: 0,
                phase: .transferring,
                relativePath: item.relativePath,
                batchId: item.batchId,
                timestamp: item.timestamp,
                lastUpdatedAt: now
            )
        }
    }

    private func markTransferTerminal(_ ids: String?...) {
        let now = Date()
        for maybeId in ids {
            guard let id = maybeId, !id.isEmpty else { continue }
            terminalTransferTimestamps[id] = now
        }
        if terminalTransferTimestamps.count > Self.maxTerminalTransferIds {
            let cutoff = now.addingTimeInterval(-Self.terminalSuppressionWindow)
            terminalTransferTimestamps = terminalTransferTimestamps.filter { $0.value > cutoff }
        }
    }

    private func isTransferTerminal(_ id: String?) -> Bool {
        guard let id, !id.isEmpty, let finishedAt = terminalTransferTimestamps[id] else { return false }
        if Date().timeIntervalSince(finishedAt) > Self.terminalSuppressionWindow {
            terminalTransferTimestamps.removeValue(forKey: id)
            return false
        }
        return true
    }

    public func chooseDefaultSaveFolder() {
        let panel = NSOpenPanel()
        panel.title = "Choose Default Save Folder"
        panel.message = "Incoming files from your Android phone will be saved here."
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        if let current = customSaveFolderPath {
            panel.directoryURL = URL(fileURLWithPath: current)
        } else if !receivedFilesDir.isEmpty {
            panel.directoryURL = URL(fileURLWithPath: receivedFilesDir)
        }
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let url = panel.url else { return }
        customSaveFolderURL?.stopAccessingSecurityScopedResource()
        if let bookmark = try? url.bookmarkData(
            options: [.withSecurityScope],
            includingResourceValuesForKeys: nil,
            relativeTo: nil
        ) {
            userDefaults.set(bookmark, forKey: Self.customSaveBookmarkDefaultsKey)
        } else {
            userDefaults.removeObject(forKey: Self.customSaveBookmarkDefaultsKey)
        }
        userDefaults.set(url.path, forKey: Self.customSavePathDefaultsKey)
        customSaveFolderURL = url
        customSaveFolderPath = url.path
        lastBannerMessage = "Incoming files will save to \(url.lastPathComponent)"
    }

    public func resetDefaultSaveFolder() {
        customSaveFolderURL?.stopAccessingSecurityScopedResource()
        customSaveFolderURL = nil
        customSaveFolderPath = nil
        userDefaults.removeObject(forKey: Self.customSaveBookmarkDefaultsKey)
        userDefaults.removeObject(forKey: Self.customSavePathDefaultsKey)
        lastBannerMessage = "Save folder reset to default"
    }

    private func restoreCustomSaveFolderBookmark() {
        if let bookmark = userDefaults.data(forKey: Self.customSaveBookmarkDefaultsKey) {
            var isStale = false
            if let resolved = try? URL(
                resolvingBookmarkData: bookmark,
                options: [.withSecurityScope],
                relativeTo: nil,
                bookmarkDataIsStale: &isStale
            ) {
                customSaveFolderURL = resolved
                customSaveFolderPath = resolved.path
                if isStale, let fresh = try? resolved.bookmarkData(
                    options: [.withSecurityScope],
                    includingResourceValuesForKeys: nil,
                    relativeTo: nil
                ) {
                    userDefaults.set(fresh, forKey: Self.customSaveBookmarkDefaultsKey)
                }
                return
            }
        }
        if let saved = userDefaults.string(forKey: Self.customSavePathDefaultsKey),
           FileManager.default.fileExists(atPath: saved)
        {
            customSaveFolderURL = URL(fileURLWithPath: saved)
            customSaveFolderPath = saved
        }
    }

    internal func setCustomSaveFolderForTesting(_ url: URL?) {
        customSaveFolderURL = url
        customSaveFolderPath = url?.path
    }

    /// Validates and decomposes a relative path from a peer (e.g. `"TripAlbum/Day1/photo.jpg"`)
    /// into safe path segments, rejecting traversal (`..`, `.`), absolute paths, backslashes,
    /// NUL bytes, Windows drive prefixes, and excessive nesting (> 16 levels).
    internal nonisolated static func sanitizedRelativePathComponents(_ relativePath: String?) -> [String] {
        guard let raw = relativePath, !raw.isEmpty else { return [] }
        if raw.hasPrefix("/") || raw.contains("\\") || raw.contains("\0") {
            return []
        }
        let parts = raw.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard !parts.isEmpty, parts.count <= 16 else { return [] }
        for part in parts {
            if part.isEmpty || part == "." || part == ".." || part.contains(":") {
                return []
            }
        }
        return parts
    }

    /// Relocates a received file off `@MainActor` into `destDirURL`, recreating sanitized nested
    /// `relativePath` subdirectories cleanly and preferring instant same-volume `moveItem` over `copyItem`.
    internal nonisolated static func relocateFileOffMain(
        sourcePath: String,
        destDirURL: URL,
        fileName: String,
        relativePath: String?
    ) -> String? {
        let sourceURL = URL(fileURLWithPath: sourcePath)
        let fm = FileManager.default
        guard fm.fileExists(atPath: sourceURL.path) else { return nil }

        let accessed = destDirURL.startAccessingSecurityScopedResource()
        defer {
            if accessed { destDirURL.stopAccessingSecurityScopedResource() }
        }

        let safeComponents = sanitizedRelativePathComponents(relativePath)
        let targetDir: URL
        let safeFileName: String

        if safeComponents.count >= 2 {
            targetDir = safeComponents.dropLast().reduce(destDirURL) { partial, segment in
                partial.appendingPathComponent(segment, isDirectory: true)
            }
            safeFileName = safeComponents.last ?? URL(fileURLWithPath: fileName).lastPathComponent
        } else if let single = safeComponents.first {
            targetDir = destDirURL
            safeFileName = single
        } else {
            targetDir = destDirURL
            safeFileName = URL(fileURLWithPath: fileName).lastPathComponent
        }

        do {
            try fm.createDirectory(at: targetDir, withIntermediateDirectories: true)
        } catch {
            return nil
        }

        var candidate = targetDir.appendingPathComponent(safeFileName)
        let base = candidate.deletingPathExtension().lastPathComponent
        let ext = candidate.pathExtension
        var idx = 1
        while fm.fileExists(atPath: candidate.path), idx < 1000 {
            let numbered = ext.isEmpty ? "\(base) (\(idx))" : "\(base) (\(idx)).\(ext)"
            candidate = targetDir.appendingPathComponent(numbered)
            idx += 1
        }

        do {
            try fm.moveItem(at: sourceURL, to: candidate)
            return candidate.path
        } catch {
            do {
                try fm.copyItem(at: sourceURL, to: candidate)
                try? fm.removeItem(at: sourceURL)
                return candidate.path
            } catch {
                return nil
            }
        }
    }

    private func matchingTransferIndex(transferId: String, prepId: String?) -> Int? {
        transfers.firstIndex(where: { item in
            if item.id == transferId { return true }
            if let prepId, !prepId.isEmpty {
                return item.id == prepId || item.prepId == prepId
            }
            return false
        })
    }

    private func removeMatchingTransferRows(transferId: String, prepId: String?) {
        transfers.removeAll(where: { item in
            if item.id == transferId { return true }
            if let prepId, !prepId.isEmpty {
                return item.id == prepId || item.prepId == prepId
            }
            return false
        })
    }

    private func deviceName(for deviceId: String?) -> String {
        if let deviceId, let match = devices.first(where: { $0.deviceId == deviceId }) {
            return match.deviceName
        }
        return activePhoneName
    }

    private struct NotificationReceivedPayload: Decodable {
        let notificationId: String?
        let appName: String?

        enum CodingKeys: String, CodingKey {
            case notificationId = "notification_id"
            case appName = "app_name"
        }
    }

    private static func parseNotificationReceivedMetadata(from payloadJson: String?) -> NotificationReceivedPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(NotificationReceivedPayload.self, from: data)
    }

    private struct RingStateEventPayload: Decodable {
        let ringing: Bool
        let reason: String?
    }

    private static func parseRingStateMetadata(from payloadJson: String?) -> RingStateEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(RingStateEventPayload.self, from: data)
    }

    private struct IncomingFileOfferEventPayload: Decodable {
        let transferId: String?
        let fileName: String?
        let fileSize: UInt64?
        let expiresInSecs: UInt64?
        let relativePath: String?
        let batchId: String?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case fileName = "file_name"
            case fileSize = "file_size"
            case expiresInSecs = "expires_in_secs"
            case relativePath = "relative_path"
            case batchId = "batch_id"
        }
    }

    private static func parseIncomingFileOfferMetadata(from payloadJson: String?) -> IncomingFileOfferEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(IncomingFileOfferEventPayload.self, from: data)
    }

    private struct PeerLifecycleEventPayload: Decodable {
        let deviceId: String?
        let routeId: String?

        enum CodingKeys: String, CodingKey {
            case deviceId = "device_id"
            case routeId = "route_id"
        }
    }

    private static func parsePeerLifecycleMetadata(from payloadJson: String?) -> PeerLifecycleEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(PeerLifecycleEventPayload.self, from: data)
    }

    private struct ReceivedClipboardEventPayload: Decodable {
        let id: String?
        let mimeType: String?
        let sha256Hex: String?
        let hasBinary: Bool?

        enum CodingKeys: String, CodingKey {
            case id
            case mimeType = "mime_type"
            case sha256Hex = "sha256_hex"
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
        let prepId: String?
        let fileName: String?
        let direction: String?
        let phase: String?
        let bytesTransferred: UInt64?
        let totalBytes: UInt64?
        let throughputMbps: Double?
        let etaSecs: UInt64?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case prepId = "prep_id"
            case fileName = "file_name"
            case direction
            case phase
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

    private struct FileSentEventPayload: Decodable {
        let transferId: String?
        let prepId: String?
        let fileName: String?
        let fileSize: UInt64?
        let deduplicated: Bool?
        let sha256Hex: String?
        let direction: String?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case prepId = "prep_id"
            case fileName = "file_name"
            case fileSize = "file_size"
            case deduplicated
            case sha256Hex = "sha256_hex"
            case direction
        }
    }

    private static func parseFileSentMetadata(from payloadJson: String?) -> FileSentEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(FileSentEventPayload.self, from: data)
    }

    private struct TransferCancelledEventPayload: Decodable {
        let transferId: String?
        let prepId: String?
        let fileName: String?
        let direction: String?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case prepId = "prep_id"
            case fileName = "file_name"
            case direction
        }
    }

    private static func parseTransferCancelledMetadata(from payloadJson: String?) -> TransferCancelledEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(TransferCancelledEventPayload.self, from: data)
    }

    private struct TransferFailedEventPayload: Decodable {
        let transferId: String?
        let prepId: String?
        let fileName: String?
        let direction: String?
        let reason: String?
        let resumable: Bool?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case prepId = "prep_id"
            case fileName = "file_name"
            case direction
            case reason
            case resumable
        }
    }

    private static func parseTransferFailedMetadata(from payloadJson: String?) -> TransferFailedEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(TransferFailedEventPayload.self, from: data)
    }

    private struct BatchCompletedEventPayload: Decodable {
        let transferId: String?
        let batchId: String?
        let prepId: String?
        let fileName: String?
        let totalFiles: UInt32?
        let deliveredFiles: UInt32?
        let corruptFiles: UInt32?
        let totalBytes: UInt64?
        let direction: String?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case batchId = "batch_id"
            case prepId = "prep_id"
            case fileName = "file_name"
            case totalFiles = "total_files"
            case deliveredFiles = "delivered_files"
            case corruptFiles = "corrupt_files"
            case totalBytes = "total_bytes"
            case direction
        }
    }

    private static func parseBatchCompletedMetadata(from payloadJson: String?) -> BatchCompletedEventPayload? {
        guard let json = payloadJson, let data = json.data(using: .utf8) else {
            return nil
        }
        return try? JSONDecoder().decode(BatchCompletedEventPayload.self, from: data)
    }

    private struct ReceivedFileEventPayload: Decodable {
        let transferId: String?
        let fileName: String?
        let fileSize: UInt64?
        let sha256Hex: String?
        let savedPath: String?
        let verified: Bool?
        let relativePath: String?
        let batchId: String?

        enum CodingKeys: String, CodingKey {
            case transferId = "transfer_id"
            case fileName = "file_name"
            case fileSize = "file_size"
            case sha256Hex = "sha256_hex"
            case savedPath = "saved_path"
            case verified
            case relativePath = "relative_path"
            case batchId = "batch_id"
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

    public func replyToNotification(id: String, text: String) async throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.replyToNotification(id: id, replyText: text)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            let err = FfiError.SessionError(message: "No paired device active")
            lastErrorMessage = Self.describe(err)
            throw err
        }
        do {
            try await Self.runOffMain {
                try engine.replyNotification(deviceId: deviceId, notificationId: id, replyText: text)
            }
            notifications.removeAll(where: { $0.id == id })
            lastBannerMessage = "Reply sent"
        } catch {
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    public func dismissNotification(id: String) async throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.dismissNotification(id: id)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            let err = FfiError.SessionError(message: "No paired device active")
            lastErrorMessage = Self.describe(err)
            throw err
        }
        do {
            try await Self.runOffMain {
                try engine.dismissNotification(deviceId: deviceId, notificationId: id)
            }
            notifications.removeAll(where: { $0.id == id })
        } catch {
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    public func clearAllNotifications() {
        let items = displayedNotifications
        Task { @MainActor [weak self] in
            guard let self else { return }
            for item in items {
                try? await self.dismissNotification(id: item.id)
            }
        }
    }

    public func ringPhone(durationSecs: UInt32 = 20, stop: Bool = false) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            demoMode.ringPhone(stop: stop)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        let phoneName = activePhoneName
        if stop {
            ringSafetyTimerTask?.cancel()
            ringSafetyTimerTask = nil
            ringState = .stopping
            Task { @MainActor [weak self] in
                guard let self else { return }
                do {
                    try await Self.runOffMain {
                        try engine.ringPhone(deviceId: deviceId, durationSecs: durationSecs, stop: true)
                    }
                    self.ringState = .idle
                    self.lastBannerMessage = "Stopped ringing on \(phoneName)"
                } catch FfiError.NotConnected {
                    self.ringState = .idle
                    self.lastErrorMessage = "\(phoneName) isn't connected"
                } catch {
                    self.ringState = .idle
                    self.lastErrorMessage = Self.describe(error)
                }
            }
        } else {
            Task { @MainActor [weak self] in
                guard let self else { return }
                do {
                    try await Self.runOffMain {
                        try engine.ringPhone(deviceId: deviceId, durationSecs: durationSecs, stop: false)
                    }
                    self.ringState = .ringing(since: Date())
                    self.lastBannerMessage = "Ringing \(phoneName)…"
                    self.scheduleRingSafetyTimer(durationSecs: durationSecs, phoneName: phoneName)
                } catch FfiError.NotConnected {
                    self.ringState = .idle
                    self.lastErrorMessage = "\(phoneName) isn't connected"
                } catch {
                    self.ringState = .idle
                    self.lastErrorMessage = Self.describe(error)
                }
            }
        }
    }

    public func openUrlOnPhone(_ urlString: String) async throws {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            try demoMode.openUrl(urlString)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            let err = FfiError.SessionError(message: "No paired device active")
            lastErrorMessage = Self.describe(err)
            throw err
        }
        let phoneName = activePhoneName
        do {
            _ = try await Self.runOffMain {
                try engine.openUrl(deviceId: deviceId, url: urlString)
            }
            lastBannerMessage = "Opened link on \(phoneName)"
        } catch FfiError.NotConnected {
            let err = FfiError.NotConnected(message: "\(phoneName) isn't connected")
            lastErrorMessage = err.userFriendlyMessage
            throw err
        } catch {
            lastErrorMessage = Self.describe(error)
            throw error
        }
    }

    public func sendMediaControl(_ action: FfiMediaAction) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            demoMode.sendMediaControl(action)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        let phoneName = activePhoneName
        let label: String
        switch action {
        case .playPause: label = "Play/Pause sent"
        case .next: label = "Next track sent"
        case .previous: label = "Previous track sent"
        case .volumeUp: label = "Volume up sent"
        case .volumeDown: label = "Volume down sent"
        case .mute: label = "Mute sent"
        }
        Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                try await Self.runOffMain {
                    try engine.sendMediaControl(deviceId: deviceId, action: action)
                }
                self.lastBannerMessage = label
            } catch FfiError.NotConnected {
                self.lastErrorMessage = "\(phoneName) isn't connected"
            } catch {
                self.lastErrorMessage = Self.describe(error)
            }
        }
    }

    public func pullRecentMedia(mediaId: String) {
        lastErrorMessage = nil
        #if DEBUG
        if demoMode.isActive {
            _ = try? demoMode.pullRecentMedia(mediaId: mediaId)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        guard let engine, let deviceId = activeDevice?.deviceId else {
            lastErrorMessage = "Connect an Android phone first."
            return
        }
        let phoneName = activePhoneName
        Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                try await Self.runOffMain {
                    try engine.requestMediaPull(deviceId: deviceId, mediaId: mediaId)
                }
                self.lastBannerMessage = "Downloading photo…"
            } catch FfiError.NotConnected {
                self.lastErrorMessage = "\(phoneName) isn't connected"
            } catch {
                self.lastErrorMessage = Self.describe(error)
            }
        }
    }

    public func setTrustedAutoAccept(_ enabled: Bool) {
        #if DEBUG
        if demoMode.isActive {
            demoMode.setTrustedAutoAccept(enabled)
            lastBannerMessage = demoMode.lastBannerMessage
            return
        }
        #endif
        let previous = trustedAutoAccept
        trustedAutoAccept = enabled
        lastBannerMessage = enabled
            ? "Auto-accept files turned on"
            : "Auto-accept off — you'll be asked for each file"
        lastErrorMessage = nil
        guard let engine, let deviceId = activeDevice?.deviceId else { return }
        Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                try await Self.runOffMain {
                    try engine.setTrustedAutoAccept(deviceId: deviceId, enabled: enabled)
                }
            } catch {
                self.trustedAutoAccept = previous
                self.lastErrorMessage = Self.describe(error)
            }
        }
    }

    public func respondToFileOffer(transferId: String, accept: Bool) {
        let offerName = pendingFileOffers.first(where: { $0.transferId == transferId })?.fileName ?? "file"
        removePendingOffer(transferId: transferId)
        if Self.canUseUserNotifications {
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["file-offer-\(transferId)"])
        }
        guard let engine else { return }
        Task { @MainActor [weak self] in
            guard let self else { return }
            let resolved = (try? await Self.runOffMain {
                engine.respondToFileOffer(transferId: transferId, accept: accept)
            }) ?? false
            if !resolved {
                self.lastBannerMessage = "File offer expired"
            } else if accept {
                self.lastBannerMessage = "Accepting \(offerName)…"
            } else {
                self.lastBannerMessage = "Declined \(offerName)"
            }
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

    public func clearBannerMessage() {
        lastBannerMessage = nil
    }

    public func clearErrorMessage() {
        lastErrorMessage = nil
    }

    // MARK: - Private Helpers

    private func scheduleRingSafetyTimer(durationSecs: UInt32, phoneName: String) {
        ringSafetyTimerTask?.cancel()
        let safetySecs = UInt64(durationSecs) + 5
        ringSafetyTimerTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(safetySecs))
            guard !Task.isCancelled, let self, self.ringState.isRinging else { return }
            self.ringState = .idle
            self.lastBannerMessage = "\(phoneName) stopped ringing"
        }
    }

    private func scheduleOfferExpiry(transferId: String, expiresInSecs: UInt64) {
        offerExpiryTasks[transferId]?.cancel()
        offerExpiryTasks[transferId] = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(expiresInSecs))
            guard !Task.isCancelled, let self else { return }
            if let idx = self.pendingFileOffers.firstIndex(where: { $0.transferId == transferId }) {
                self.pendingFileOffers[idx].expiredMessage = "Declined (no response)"
                try? await Task.sleep(for: .seconds(5))
                guard !Task.isCancelled else { return }
                self.pendingFileOffers.removeAll(where: { $0.transferId == transferId })
            }
            self.offerExpiryTasks[transferId] = nil
        }
    }

    private func removePendingOffer(transferId: String) {
        offerExpiryTasks[transferId]?.cancel()
        offerExpiryTasks[transferId] = nil
        pendingFileOffers.removeAll(where: { $0.transferId == transferId })
    }

    private func configureClipboardCallbacks() {
        clipboardWatcher.canSyncClipboard = { [weak self] in
            guard let self else { return false }
            guard self.autoSyncClipboard else { return false }
            return self.activeRoute?.permissions.clipboard ?? true
        }
        clipboardWatcher.onLocalClipboardChanged = { [weak self] text in
            guard let self else { return }
            guard self.autoSyncClipboard else { return }
            #if DEBUG
            if self.demoMode.isActive {
                do {
                    try self.sendClipboard(text: text)
                } catch {
                    self.lastErrorMessage = Self.describe(error)
                }
                return
            }
            #endif
            guard self.activeDevice != nil else {
                self.clipboardWatcher.clearLastSentDigest(ifMatchesText: text)
                return
            }
            Task { @MainActor [weak self] in
                _ = await self?.syncLocalClipboardToEngine(
                    mimeType: "text/plain",
                    text: text,
                    payloadB64: nil,
                    rawImageData: nil,
                    preview: String(text.prefix(120)),
                    explicit: false
                )
            }
        }
        clipboardWatcher.onLocalClipboardImagePayloadChanged = { [weak self] payload in
            guard let self else { return }
            guard self.autoSyncClipboard else { return }
            #if DEBUG
            if self.demoMode.isActive {
                do {
                    try self.sendClipboardImage(data: payload.data, mimeType: payload.mimeType)
                } catch {
                    self.lastErrorMessage = Self.describe(error)
                }
                return
            }
            #endif
            guard self.activeDevice != nil else {
                self.clipboardWatcher.clearLastSentDigest(ifMatchesImage: payload.data)
                return
            }
            Task { @MainActor [weak self] in
                _ = await self?.syncLocalClipboardToEngine(
                    mimeType: payload.mimeType,
                    text: nil,
                    payloadB64: payload.data.base64EncodedString(),
                    rawImageData: payload.data,
                    preview: "Photo",
                    explicit: false
                )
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
            var lastStatusRefresh = Date.distantPast
            while !Task.isCancelled {
                let hasActiveTransfer = self?.transfers.contains(where: { $0.status.isInProgress }) ?? false
                let popoverOpen = self?.isPopoverOpen ?? false
                let sleepMs: Int
                if hasActiveTransfer {
                    sleepMs = 200
                } else if popoverOpen {
                    sleepMs = 500
                } else {
                    sleepMs = 1000
                }
                try? await Task.sleep(for: .milliseconds(sleepMs))
                guard !Task.isCancelled, let self else { break }
                _ = self.drainEngineEvents()
                self.reapStalledTransfers()
                if self.isPopoverOpen && Date().timeIntervalSince(lastStatusRefresh) >= 2.0 {
                    self.refreshConnectionStatusOnly()
                    lastStatusRefresh = Date()
                }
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

    private func configureUserNotificationCategories() {
        guard Self.canUseUserNotifications else { return }
        let acceptAction = UNNotificationAction(
            identifier: FileOfferNotificationDelegate.acceptActionId,
            title: "Accept",
            options: []
        )
        let declineAction = UNNotificationAction(
            identifier: FileOfferNotificationDelegate.declineActionId,
            title: "Decline",
            options: [.destructive]
        )
        let offerCategory = UNNotificationCategory(
            identifier: FileOfferNotificationDelegate.offerCategoryId,
            actions: [acceptAction, declineAction],
            intentIdentifiers: [],
            options: []
        )
        let center = UNUserNotificationCenter.current()
        center.setNotificationCategories([offerCategory])
        let delegate = FileOfferNotificationDelegate(bridge: self)
        notificationDelegate = delegate
        center.delegate = delegate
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

    private func deliverIncomingFileOfferNotification(_ offer: PendingFileOffer) {
        guard Self.canUseUserNotifications else { return }
        let saveFolderName = URL(fileURLWithPath: effectiveSaveFolderPath).lastPathComponent
        let content = UNMutableNotificationContent()
        content.title = "Incoming File from \(activePhoneName)"
        content.subtitle = "\(offer.fileName) · \(offer.formattedSize)"
        content.body = "Tap Accept to save to \(saveFolderName)."
        content.sound = .default
        content.interruptionLevel = .timeSensitive
        content.categoryIdentifier = FileOfferNotificationDelegate.offerCategoryId
        content.userInfo = ["transfer_id": offer.transferId]
        let request = UNNotificationRequest(
            identifier: "file-offer-\(offer.transferId)",
            content: content,
            trigger: nil
        )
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

private final class FileOfferNotificationDelegate: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    static let offerCategoryId = "BRIMDROP_INCOMING_FILE_OFFER"
    static let acceptActionId = "ACCEPT_FILE_OFFER"
    static let declineActionId = "DECLINE_FILE_OFFER"

    private weak var bridge: CoreBridge?

    init(bridge: CoreBridge) {
        self.bridge = bridge
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound, .list])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let userInfo = response.notification.request.content.userInfo
        let transferId = userInfo["transfer_id"] as? String
        let actionId = response.actionIdentifier
        if let transferId,
           actionId == Self.acceptActionId || actionId == Self.declineActionId
        {
            let accept = (actionId == Self.acceptActionId)
            Task { @MainActor [weak bridge] in
                bridge?.respondToFileOffer(transferId: transferId, accept: accept)
            }
        } else if actionId == UNNotificationDefaultActionIdentifier {
            Task { @MainActor [weak bridge] in
                bridge?.onRequestOpenPopover?()
            }
        }
        completionHandler()
    }
}
