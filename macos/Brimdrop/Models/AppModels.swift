import Foundation
import SwiftUI

// MARK: - Feed Models

public struct NotificationFeedItem: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let appName: String
    public let title: String
    public let body: String
    public let timestamp: Date
    public let isOtpRedacted: Bool
    public let routeLabel: String?
    public let deviceId: String?

    public init(
        id: String = UUID().uuidString,
        appName: String,
        title: String,
        body: String,
        timestamp: Date = Date(),
        isOtpRedacted: Bool = false,
        routeLabel: String? = nil,
        deviceId: String? = nil
    ) {
        self.id = id
        self.appName = appName
        self.title = title
        self.body = body
        self.timestamp = timestamp
        self.isOtpRedacted = isOtpRedacted
        self.routeLabel = routeLabel
        self.deviceId = deviceId
    }

    /// Extracts the first safe `https://` or `http://` link from a non-OTP notification body/title.
    /// Strictly rejects `javascript:`, `file:`, `data:`, `intent:`, and URLs with embedded credentials.
    public var firstSafeURL: URL? {
        guard !isOtpRedacted else { return nil }
        let combined = "\(title) \(body)"
        let tokens = combined.split(whereSeparator: { $0.isWhitespace })
        let trimChars = CharacterSet(charactersIn: ".,;:!?()[]{}<>\"'")
        for raw in tokens {
            let cleaned = String(raw).trimmingCharacters(in: trimChars)
            guard cleaned.count <= 2048,
                  let comps = URLComponents(string: cleaned),
                  let scheme = comps.scheme?.lowercased(),
                  scheme == "https" || scheme == "http",
                  let host = comps.host, !host.isEmpty,
                  comps.user == nil, comps.password == nil,
                  let url = comps.url
            else {
                continue
            }
            return url
        }
        return nil
    }
}

public enum TransferDirection: String, Equatable, Hashable, Sendable {
    case outbound = "Sent"
    case inbound = "Received"
}

public enum TransferItemStatus: Equatable, Hashable, Sendable {
    case inProgress(progress: Double)
    case interrupted(completedChunks: UInt32, totalChunks: UInt32)
    case verified
    case queued
    case blocked(reason: String)
    case failed(reason: String)

    public var label: String {
        switch self {
        case .inProgress(let progress):
            return "Transferring \(Int(progress * 100))%"
        case .interrupted(let done, let total):
            return "Interrupted (\(done)/\(total) chunks) — Resume Ready"
        case .verified:
            return "Verified (SHA-256 match)"
        case .queued:
            return "Prepared (SHA-256 verified)"
        case .blocked(let reason):
            return "Blocked: \(reason)"
        case .failed(let reason):
            return "Failed: \(reason)"
        }
    }

    public var isTerminalSuccess: Bool {
        switch self {
        case .verified, .queued:
            return true
        default:
            return false
        }
    }
}

public struct TransferFeedItem: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let fileName: String
    public let fileSize: UInt64
    public let totalChunks: UInt32
    public var completedChunks: UInt32
    public let sha256Hex: String
    public let routeId: String
    public let direction: TransferDirection
    public var status: TransferItemStatus
    public let savedFilePath: String?
    public let timestamp: Date

    public init(
        id: String = UUID().uuidString,
        fileName: String,
        fileSize: UInt64,
        totalChunks: UInt32,
        completedChunks: UInt32,
        sha256Hex: String,
        routeId: String,
        direction: TransferDirection = .outbound,
        status: TransferItemStatus,
        savedFilePath: String? = nil,
        timestamp: Date = Date()
    ) {
        self.id = id
        self.fileName = fileName
        self.fileSize = fileSize
        self.totalChunks = totalChunks
        self.completedChunks = completedChunks
        self.sha256Hex = sha256Hex
        self.routeId = routeId
        self.direction = direction
        self.status = status
        self.savedFilePath = savedFilePath
        self.timestamp = timestamp
    }

    public var shortHash: String {
        String(sha256Hex.prefix(12))
    }

    public var formattedSize: String {
        ByteCountFormatter.string(fromByteCount: Int64(clamping: fileSize), countStyle: .file)
    }
}

public struct ClipboardActivityRecord: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let preview: String
    public let direction: TransferDirection
    public let routeLabel: String
    public let timestamp: Date

    public init(
        id: String = UUID().uuidString,
        preview: String,
        direction: TransferDirection,
        routeLabel: String,
        timestamp: Date = Date()
    ) {
        self.id = id
        self.preview = preview
        self.direction = direction
        self.routeLabel = routeLabel
        self.timestamp = timestamp
    }
}

// MARK: - FFI Display Helpers

extension FfiRouteKind {
    public var displayName: String {
        switch self {
        case .lanDirect: return "LAN Direct"
        case .tailscaleHttps: return "Tailscale HTTPS"
        case .irohDirect: return "iroh Direct QUIC"
        case .irohRelay: return "iroh Relay"
        }
    }

    public var systemImage: String {
        switch self {
        case .lanDirect: return "wifi"
        case .tailscaleHttps: return "lock.shield"
        case .irohDirect: return "bolt.horizontal.fill"
        case .irohRelay: return "cloud.fill"
        }
    }

    public var subtitle: String {
        switch self {
        case .lanDirect: return "Direct local Wi-Fi QUIC"
        case .tailscaleHttps: return "Optional encrypted tailnet HTTPS"
        case .irohDirect: return "Direct NAT-traversed QUIC"
        case .irohRelay: return "E2E encrypted relay fallback"
        }
    }
}

extension FfiRouteStatus {
    public var displayLabel: String {
        switch self {
        case .active: return "In Use"
        case .reachable: return "Reachable"
        case .degraded: return "Degraded"
        case .skipped: return "Skipped (retry last)"
        case .failed: return "Failed"
        case .unknown: return "Standby"
        }
    }

    public var tintColor: Color {
        switch self {
        case .active: return BrimdropPalette.emerald
        case .reachable: return BrimdropPalette.signalCobalt
        case .degraded: return BrimdropPalette.amberInk
        case .skipped: return BrimdropPalette.amberInk
        case .failed: return BrimdropPalette.crimson
        case .unknown: return .secondary
        }
    }
}

extension FfiConnectionState {
    public var displayLabel: String {
        switch self {
        case .stopped: return "Stopped"
        case .idle: return "Ready"
        case .connecting: return "Connecting"
        case .connected: return "Connected"
        case .reconnecting: return "Reconnecting"
        }
    }

    public var indicatorColor: Color {
        switch self {
        case .stopped: return .secondary
        case .idle: return BrimdropPalette.signalCobalt
        case .connecting, .reconnecting: return BrimdropPalette.amber
        case .connected: return BrimdropPalette.emerald
        }
    }
}

extension RouteRecord: Identifiable {
    public var id: String { routeId }

    public var formattedLatency: String? {
        guard let rtt = ewmaRttMs else { return nil }
        if rtt < 10 {
            return String(format: "%.1f ms", rtt)
        }
        return String(format: "%.0f ms", rtt)
    }

    public var formattedThroughput: String? {
        guard let mbps = ewmaThroughputMbps else { return nil }
        return String(format: "%.1f MB/s", mbps)
    }
}

extension PairedDeviceRecord: Identifiable {
    public var id: String { deviceId }

    public var shortNodeFingerprint: String {
        guard nodeId.count > 16 else { return nodeId }
        return "\(nodeId.prefix(8))…\(nodeId.suffix(8))"
    }

    public var pairedDate: Date {
        Date(timeIntervalSince1970: TimeInterval(pairedAtUnix))
    }

    public var lastSeenDate: Date {
        Date(timeIntervalSince1970: TimeInterval(lastSeenUnix))
    }
}

extension FfiError {
    public var userFriendlyMessage: String {
        switch self {
        case .InvalidInput(let message): return message
        case .PairingError(let message): return "Pairing failed: \(message)"
        case .SessionError(let message): return "Session error: \(message)"
        case .PermissionDenied(let message): return "Blocked by route policy: \(message)"
        case .OtpBlocked(let message): return "OTP blocked by privacy policy: \(message)"
        case .RouteError(let message): return "Route error: \(message)"
        case .TransferError(let message): return "Transfer error: \(message)"
        case .TransportError(let message): return "Transport error: \(message)"
        case .StorageError(let message): return "Storage error: \(message)"
        }
    }
}
