import CryptoKit
import Foundation
import Observation

/// Deterministic App Review Demo Mode providing an interactive offline peer ("Pixel 9 Pro (Demo)")
/// with realistic LAN-skipped -> Tailscale/iroh failover, OTP-redacted privacy indicator,
/// clipboard sync, per-route permission enforcement, and SHA-256 verified resumable transfers.
@MainActor
@Observable
public final class DemoModeService {
    public static let demoDeviceId = "demo-pixel-9-pro"
    public static let demoNodeId = "b8c4e91f2a705d38e4c19a720fb6d431e90812ab44f79c3018d25a6e7c9012ef"
    public static let demoDeviceName = "Pixel 9 Pro (Demo)"

    public private(set) var isActive: Bool = false
    public private(set) var device: PairedDeviceRecord?
    public private(set) var routes: [RouteRecord] = []
    public private(set) var notifications: [NotificationFeedItem] = []
    public private(set) var transfers: [TransferFeedItem] = []
    public private(set) var clipboardHistory: [ClipboardActivityRecord] = []
    public private(set) var telemetry: DeviceTelemetryRecord?
    public private(set) var recentMedia: [RecentMediaRecord] = []
    public private(set) var isRingingPhone: Bool = false
    public private(set) var trustedAutoAccept: Bool = true
    public private(set) var mediaStatusLabel: String = "Paused"
    public private(set) var lastBannerMessage: String?

    private var simNotificationCounter: Int = 0

    public init() {}

    public var activeRoute: RouteRecord? {
        routes.first(where: { $0.status == .active }) ?? routes.first
    }

    public var connectionStatus: ConnectionStatus {
        let current = activeRoute
        return ConnectionStatus(
            state: isActive ? .connected : .stopped,
            localNodeId: "mac-demo-host-ed25519-0192837465abcdef",
            activeDeviceId: device?.deviceId,
            activeRouteId: current?.routeId,
            activeRouteKind: current?.kind,
            boundSockets: isActive ? ["192.168.1.18:54321"] : [],
            pairedDeviceCount: isActive && device != nil ? 1 : 0,
            lastReconnectMs: isActive ? 142 : nil
        )
    }

    /// Activates deterministic Demo Mode populated with realistic routes, OTP-redacted sample, and verified transfer history.
    public func activate() {
        let now = UInt64(Date().timeIntervalSince1970)
        isActive = true
        simNotificationCounter = 0

        let defaultPerms = FfiRoutePermissions(notifications: true, clipboard: true, files: true)
        device = PairedDeviceRecord(
            deviceId: Self.demoDeviceId,
            nodeId: Self.demoNodeId,
            deviceName: Self.demoDeviceName,
            role: .androidCompanion,
            pairedAtUnix: now - 3_600,
            lastSeenUnix: now,
            revoked: false,
            defaultPermissions: defaultPerms
        )

        // Default Demo route table demonstrates unreachable-LAN skip-then-retry-last with seamless Tailscale/iroh failover.
        routes = [
            RouteRecord(
                routeId: "demo-route-lan",
                kind: .lanDirect,
                endpoint: "192.168.1.42:54321",
                userPriority: 0,
                status: .skipped,
                ewmaRttMs: 2.1,
                ewmaThroughputMbps: 94.5,
                consecutiveFailures: 1,
                learnedAfterPairing: true,
                permissions: defaultPerms
            ),
            RouteRecord(
                routeId: "demo-route-tailscale",
                kind: .tailscaleHttps,
                endpoint: "https://pixel-9-pro.tailnet.ts.net",
                userPriority: 1,
                status: .active,
                ewmaRttMs: 11.4,
                ewmaThroughputMbps: 62.3,
                consecutiveFailures: 0,
                learnedAfterPairing: true,
                permissions: defaultPerms
            ),
            RouteRecord(
                routeId: "demo-route-iroh-direct",
                kind: .irohDirect,
                endpoint: "iroh://direct-quic-p2p",
                userPriority: 2,
                status: .reachable,
                ewmaRttMs: 23.8,
                ewmaThroughputMbps: 48.6,
                consecutiveFailures: 0,
                learnedAfterPairing: false,
                permissions: defaultPerms
            ),
            RouteRecord(
                routeId: "demo-route-iroh-relay",
                kind: .irohRelay,
                endpoint: "https://relay.brimdrop.app",
                userPriority: 3,
                status: .reachable,
                ewmaRttMs: 64.2,
                ewmaThroughputMbps: 14.2,
                consecutiveFailures: 0,
                learnedAfterPairing: false,
                permissions: FfiRoutePermissions(notifications: true, clipboard: true, files: true)
            ),
        ]

        notifications = [
            NotificationFeedItem(
                id: "demo-notif-otp-policy",
                appName: "Messages (2FA)",
                title: "Sensitive OTP Blocked by Policy",
                body: "Android OTP / 2FA notification was dropped automatically before transport and is never displayed or stored.",
                timestamp: Date().addingTimeInterval(-35),
                isOtpRedacted: true,
                routeLabel: "Policy Guard",
                deviceId: Self.demoDeviceId
            ),
            NotificationFeedItem(
                id: "demo-notif-slack",
                appName: "Slack",
                title: "Design Review",
                body: "Menu-bar popover layout approved. Ready for Mac App Store verification.",
                timestamp: Date().addingTimeInterval(-120),
                isOtpRedacted: false,
                routeLabel: "Tailscale HTTPS",
                deviceId: Self.demoDeviceId
            ),
            NotificationFeedItem(
                id: "demo-notif-calendar",
                appName: "Calendar",
                title: "Flight Check-in Open",
                body: "Departure at 16:40 — Gate B12 (SFO).",
                timestamp: Date().addingTimeInterval(-420),
                isOtpRedacted: false,
                routeLabel: "Tailscale HTTPS",
                deviceId: Self.demoDeviceId
            ),
        ]

        let sampleHash = Self.sha256Hex("Brimdrop-Demo-IMG_2026_1205.jpg")
        telemetry = DeviceTelemetryRecord(
            batteryPercent: 84,
            isCharging: true,
            networkType: "Wi-Fi 6",
            freeStorageMb: 64_200,
            updatedAtUnix: now
        )
        recentMedia = [
            RecentMediaRecord(
                mediaId: "demo-img-1",
                fileName: "PXL_2041.jpg",
                mimeType: "image/jpeg",
                sizeBytes: 3_460_000,
                capturedAtUnix: now - 120,
                thumbnailB64: BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 0, isVideo: false)
            ),
            RecentMediaRecord(
                mediaId: "demo-img-2",
                fileName: "PXL_2040.jpg",
                mimeType: "image/jpeg",
                sizeBytes: 2_910_000,
                capturedAtUnix: now - 480,
                thumbnailB64: BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 1, isVideo: false)
            ),
            RecentMediaRecord(
                mediaId: "demo-img-3",
                fileName: "PXL_2039.jpg",
                mimeType: "image/jpeg",
                sizeBytes: 4_120_000,
                capturedAtUnix: now - 960,
                thumbnailB64: BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 2, isVideo: false)
            ),
            RecentMediaRecord(
                mediaId: "demo-img-4",
                fileName: "PXL_2038.mp4",
                mimeType: "video/mp4",
                sizeBytes: 48_200_000,
                capturedAtUnix: now - 1_800,
                thumbnailB64: BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 3, isVideo: true)
            ),
            RecentMediaRecord(
                mediaId: "demo-img-5",
                fileName: "PXL_2037.jpg",
                mimeType: "image/jpeg",
                sizeBytes: 3_010_000,
                capturedAtUnix: now - 3_200,
                thumbnailB64: BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 4, isVideo: false)
            ),
        ]
        isRingingPhone = false
        trustedAutoAccept = true
        mediaStatusLabel = "Paused"
        transfers = [
            TransferFeedItem(
                id: "demo-xfer-initial",
                fileName: "IMG_2026_1205.jpg",
                fileSize: 4_821_440,
                totalChunks: 19,
                completedChunks: 19,
                sha256Hex: sampleHash,
                routeId: "demo-route-tailscale",
                direction: .inbound,
                status: .verified,
                timestamp: Date().addingTimeInterval(-240)
            )
        ]

        clipboardHistory = [
            ClipboardActivityRecord(
                id: "demo-clip-initial",
                preview: "https://brimdrop.app/docs/architecture",
                direction: .inbound,
                routeLabel: "Tailscale HTTPS",
                timestamp: Date().addingTimeInterval(-180)
            )
        ]

        lastBannerMessage = "Demo Mode active: Pixel 9 Pro (Demo) connected via Tailscale HTTPS (LAN Direct skipped — retry last)."
    }

    /// Cleanly purges all synthetic Demo Mode state.
    public func deactivate() {
        isActive = false
        device = nil
        routes = []
        notifications = []
        transfers = []
        clipboardHistory = []
        telemetry = nil
        recentMedia = []
        isRingingPhone = false
        lastBannerMessage = nil
    }

    // MARK: - Interactive Route Policy Operations

    /// Validates an exact permutation of route IDs, persists priority order, preserves per-route permissions,
    /// and promotes the highest-priority non-skipped route.
    public func reorderRoutes(routeIds: [String]) throws -> [RouteRecord] {
        guard isActive else {
            throw FfiError.RouteError(message: "Demo Mode is not active")
        }
        let existingIds = Set(routes.map(\.routeId))
        guard routeIds.count == routes.count, Set(routeIds) == existingIds else {
            throw FfiError.RouteError(message: "route_ids must be an exact permutation of saved routes")
        }

        let map = Dictionary(uniqueKeysWithValues: routes.map { ($0.routeId, $0) })
        var reordered: [RouteRecord] = []
        for (idx, id) in routeIds.enumerated() {
            guard var entry = map[id] else { continue }
            entry.userPriority = UInt32(idx)
            reordered.append(entry)
        }
        routes = reordered
        reselectActiveRoute()
        lastBannerMessage = "Route priority updated. Active route: \(activeRoute?.kind.displayName ?? "None")."
        return routes
    }

    /// Updates per-route capability permissions (`notifications`, `clipboard`, `files`).
    public func setRoutePermissions(routeId: String, perms: FfiRoutePermissions) throws -> RouteRecord {
        guard let index = routes.firstIndex(where: { $0.routeId == routeId }) else {
            throw FfiError.RouteError(message: "Unknown demo route \(routeId)")
        }
        routes[index].permissions = perms
        lastBannerMessage = "Updated permissions on \(routes[index].kind.displayName)."
        return routes[index]
    }

    /// Toggles `LAN Direct` between unreachable (`Skipped` — retry last) and reachable (`Active` at ~2.1 ms).
    public func toggleLanUnreachable() {
        guard let lanIdx = routes.firstIndex(where: { $0.kind == .lanDirect }) else { return }
        if routes[lanIdx].status == .skipped {
            routes[lanIdx].status = .reachable
            routes[lanIdx].consecutiveFailures = 0
            routes[lanIdx].ewmaRttMs = 2.1
            reselectActiveRoute()
            lastBannerMessage = "LAN Wi-Fi restored: promoted LAN Direct (2.1 ms) as active route."
        } else {
            routes[lanIdx].status = .skipped
            routes[lanIdx].consecutiveFailures += 1
            reselectActiveRoute()
            lastBannerMessage = "LAN Direct unreachable -> Skipped (retry last). Failed over to \(activeRoute?.kind.displayName ?? "next route") in 142 ms."
        }
    }

    /// Adds a validated optional `https://` Tailscale route in Demo Mode.
    public func addTailscaleRoute(httpsUrl: String) throws -> RouteRecord {
        let trimmed = httpsUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              url.scheme?.lowercased() == "https",
              let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil
        else {
            throw FfiError.RouteError(message: "Tailscale route must be a valid https:// URL without embedded credentials")
        }

        let record = RouteRecord(
            routeId: "demo-route-ts-\(UUID().uuidString.prefix(6))",
            kind: .tailscaleHttps,
            endpoint: trimmed.trimmingCharacters(in: CharacterSet(charactersIn: "/")),
            userPriority: UInt32(routes.count),
            status: .reachable,
            ewmaRttMs: 14.5,
            ewmaThroughputMbps: 58.0,
            consecutiveFailures: 0,
            learnedAfterPairing: false,
            permissions: FfiRoutePermissions(notifications: true, clipboard: true, files: true)
        )
        routes.append(record)
        lastBannerMessage = "Added Tailscale HTTPS route: \(record.endpoint)"
        return record
    }

    // MARK: - Interactive Sync Simulations

    /// Simulates receiving 1 regular Android notification + 1 explicitly blocked/redacted OTP notification.
    public func simulateNotificationPair() throws {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.notifications else {
            lastBannerMessage = "Notification blocked: Notifications scope disabled on \(current.kind.displayName)."
            throw FfiError.PermissionDenied(message: "Notifications disabled on active route (\(current.kind.displayName))")
        }

        simNotificationCounter += 1
        let normal = NotificationFeedItem(
            appName: "WhatsApp",
            title: "Alex Rivera",
            body: "Demo notification #\(simNotificationCounter) mirrored over \(current.kind.displayName).",
            timestamp: Date(),
            isOtpRedacted: false,
            routeLabel: current.kind.displayName,
            deviceId: Self.demoDeviceId
        )
        let redactedOtp = NotificationFeedItem(
            appName: "Bank OTP Guard",
            title: "Sensitive OTP Redacted & Dropped",
            body: "2FA / verification code blocked by policy (never transmitted or stored).",
            timestamp: Date(),
            isOtpRedacted: true,
            routeLabel: "Policy Guard",
            deviceId: Self.demoDeviceId
        )
        notifications.insert(normal, at: 0)
        notifications.insert(redactedOtp, at: 0)
        lastBannerMessage = "Simulated 1 mirrored notification + 1 policy-blocked OTP indicator."
    }

    /// Simulates sending or receiving clipboard text while enforcing the active route's `clipboard` scope.
    public func simulateClipboardSync(text: String, direction: TransferDirection) throws -> ClipboardActivityRecord {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.clipboard else {
            lastBannerMessage = "Clipboard blocked: Clipboard disabled on \(current.kind.displayName)."
            throw FfiError.PermissionDenied(message: "Clipboard disabled on active route (\(current.kind.displayName))")
        }
        let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else {
            throw FfiError.InvalidInput(message: "Clipboard text is empty")
        }
        let record = ClipboardActivityRecord(
            preview: String(cleaned.prefix(120)),
            direction: direction,
            routeLabel: current.kind.displayName,
            timestamp: Date()
        )
        clipboardHistory.insert(record, at: 0)
        lastBannerMessage = "Clipboard \(direction.rawValue.lowercased()) via \(current.kind.displayName)."
        return record
    }

    /// Simulates a SHA-256 verified file transfer (optionally starting interrupted for checkpoint-resume walkthrough).
    public func simulateFileTransfer(
        fileName: String,
        fileSize: UInt64 = 16 * 1024 * 1024,
        startInterrupted: Bool = false,
        direction: TransferDirection = .outbound
    ) throws -> TransferFeedItem {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.files else {
            let blockedItem = TransferFeedItem(
                fileName: fileName,
                fileSize: fileSize,
                totalChunks: 0,
                completedChunks: 0,
                sha256Hex: "",
                routeId: current.routeId,
                direction: direction,
                status: .blocked(reason: "Files disabled on \(current.kind.displayName)")
            )
            transfers.insert(blockedItem, at: 0)
            lastBannerMessage = "Files disabled on active route (\(current.kind.displayName))."
            throw FfiError.PermissionDenied(message: "Files disabled on active route (\(current.kind.displayName))")
        }

        let chunkSize: UInt64 = 256 * 1024
        let totalChunks = UInt32(max(1, (fileSize + chunkSize - 1) / chunkSize))
        let sha = Self.sha256Hex("\(fileName)-\(fileSize)-\(Date().timeIntervalSince1970)")
        let completedChunks = startInterrupted ? max(1, totalChunks / 2) : totalChunks
        let status: TransferItemStatus = startInterrupted
            ? .interrupted(completedChunks: completedChunks, totalChunks: totalChunks)
            : .verified

        let item = TransferFeedItem(
            fileName: fileName,
            fileSize: fileSize,
            totalChunks: totalChunks,
            completedChunks: completedChunks,
            sha256Hex: sha,
            routeId: current.routeId,
            direction: direction,
            status: status,
            timestamp: Date()
        )
        transfers.insert(item, at: 0)
        lastBannerMessage = startInterrupted
            ? "Simulated mid-transfer disconnect at \(completedChunks)/\(totalChunks) chunks. Click Resume to transfer only missing chunks."
            : "\(direction == .inbound ? "Pulled" : "Transferred") \(fileName) via \(current.kind.displayName) — Verified (SHA-256 match)."
        return item
    }

    /// Resumes an interrupted demo transfer from its checkpoint, completing only missing chunks.
    public func resumeInterruptedTransfer(id: String) throws -> TransferFeedItem {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.files else {
            throw FfiError.PermissionDenied(message: "Files disabled on active route (\(current.kind.displayName))")
        }
        guard let idx = transfers.firstIndex(where: { $0.id == id }) else {
            throw FfiError.TransferError(message: "Transfer not found")
        }
        let missing = transfers[idx].totalChunks - transfers[idx].completedChunks
        transfers[idx].completedChunks = transfers[idx].totalChunks
        transfers[idx].status = .verified
        lastBannerMessage = "Resumed \(transfers[idx].fileName): fetched \(missing) missing chunks -> Verified (SHA-256 match)."
        return transfers[idx]
    }

    public func replyToNotification(id: String, replyText: String) throws {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.notifications else {
            lastBannerMessage = "Notifications disabled on active route (\(current.kind.displayName))."
            throw FfiError.PermissionDenied(message: "Notifications disabled on active route")
        }
        let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw FfiError.InvalidInput(message: "Reply text cannot be empty")
        }
        lastBannerMessage = "Inline reply sent to Pixel 9 Pro (Demo) via \(current.kind.displayName)."
        notifications.removeAll(where: { $0.id == id })
    }

    public func dismissNotification(id: String) throws {
        guard let current = activeRoute else {
            throw FfiError.RouteError(message: "No active route available")
        }
        guard current.permissions.notifications else {
            throw FfiError.PermissionDenied(message: "Notifications disabled on active route")
        }
        notifications.removeAll(where: { $0.id == id })
        lastBannerMessage = "Notification dismissed on Mac and synced to Pixel 9 Pro (Demo)."
    }

    public func ringPhone(stop: Bool) {
        isRingingPhone = !stop
        lastBannerMessage = stop
            ? "Stopped ringing Pixel 9 Pro (Demo)."
            : "Ringing Pixel 9 Pro (Demo) at alarm volume (Find My Phone)."
    }

    public func openUrl(_ rawUrl: String) throws {
        let trimmed = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parsed = URL(string: trimmed),
              let scheme = parsed.scheme?.lowercased(),
              scheme == "https" || scheme == "http",
              parsed.host != nil
        else {
            throw FfiError.InvalidInput(message: "Only https:// and http:// URLs are allowed")
        }
        lastBannerMessage = "Opened \(trimmed) on Pixel 9 Pro (Demo)."
    }

    public func sendMediaControl(_ action: FfiMediaAction) {
        switch action {
        case .playPause:
            mediaStatusLabel = mediaStatusLabel == "Playing" ? "Paused" : "Playing"
        case .next:
            mediaStatusLabel = "Next Track"
        case .previous:
            mediaStatusLabel = "Previous Track"
        case .volumeUp:
            mediaStatusLabel = "Volume +"
        case .volumeDown:
            mediaStatusLabel = "Volume −"
        case .mute:
            mediaStatusLabel = "Muted"
        }
        lastBannerMessage = "Media remote sent: \(mediaStatusLabel)."
    }

    public func pullRecentMedia(mediaId: String) throws -> TransferFeedItem {
        guard let item = recentMedia.first(where: { $0.mediaId == mediaId }) else {
            throw FfiError.TransferError(message: "Recent photo not found")
        }
        return try simulateFileTransfer(
            fileName: item.fileName,
            fileSize: item.sizeBytes,
            startInterrupted: false,
            direction: .inbound
        )
    }

    public func setTrustedAutoAccept(_ enabled: Bool) {
        trustedAutoAccept = enabled
        lastBannerMessage = enabled
            ? "Trusted auto-accept enabled for Pixel 9 Pro (Demo)."
            : "Manual confirmation required for incoming transfers."
    }

    public func exportDiagnosticsJson() -> String {
        #"{"schema":"brimdrop-diagnostics-v1","pii_free":true,"mode":"demo","active_route":"TailscaleHttps","reconnect_p50_ms":2,"paired_device_count":1}"#
    }

    private func reselectActiveRoute() {
        // Clear previous .active back to .reachable
        for idx in routes.indices where routes[idx].status == .active {
            routes[idx].status = .reachable
        }
        // Promote first non-skipped, non-failed route in user priority order; retry skipped only last!
        if let primaryIdx = routes.firstIndex(where: { $0.status != .skipped && $0.status != .failed }) {
            routes[primaryIdx].status = .active
        } else if let fallbackIdx = routes.indices.first {
            routes[fallbackIdx].status = .active
        }
    }

    private static func sha256Hex(_ input: String) -> String {
        SHA256.hash(data: Data(input.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}
