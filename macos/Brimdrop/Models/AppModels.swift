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

public enum RingState: Equatable, Hashable, Sendable {
    case idle
    case ringing(since: Date)
    case stopping

    public var isRinging: Bool {
        if case .ringing = self { return true }
        return false
    }
}

public struct PendingFileOffer: Identifiable, Equatable, Hashable, Sendable {
    public let transferId: String
    public let fileName: String
    public let fileSize: UInt64
    public let expiresAt: Date
    public let createdAt: Date
    public let expiresInSecs: UInt64
    public let relativePath: String?
    public let batchId: String?
    public var expiredMessage: String?

    public var id: String { transferId }

    public init(
        transferId: String,
        fileName: String,
        fileSize: UInt64,
        expiresAt: Date,
        createdAt: Date = Date(),
        expiresInSecs: UInt64 = 60,
        relativePath: String? = nil,
        batchId: String? = nil,
        expiredMessage: String? = nil
    ) {
        self.transferId = transferId
        self.fileName = fileName
        self.fileSize = fileSize
        self.expiresAt = expiresAt
        self.createdAt = createdAt
        self.expiresInSecs = max(1, expiresInSecs)
        self.relativePath = relativePath
        self.batchId = batchId
        self.expiredMessage = expiredMessage
    }

    public var formattedSize: String {
        ByteCountFormatter.string(fromByteCount: Int64(clamping: fileSize), countStyle: .file)
    }

    public func remainingSeconds(at now: Date) -> TimeInterval {
        max(0, expiresAt.timeIntervalSince(now))
    }

    public func remainingFraction(at now: Date) -> Double {
        let total = max(1.0, TimeInterval(expiresInSecs))
        return min(1.0, max(0.0, remainingSeconds(at: now) / total))
    }
}

public enum TransferPhase: String, Equatable, Hashable, Sendable {
    case preparing
    case waitingForAccept
    case transferring
    case verifying

    public static func fromCorePhase(_ raw: String?) -> TransferPhase {
        switch raw {
        case "preparing":
            return .preparing
        case "waiting_for_accept":
            return .waitingForAccept
        case "verifying":
            return .verifying
        default:
            return .transferring
        }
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
            return "\(Int(progress * 100))%"
        case .interrupted:
            return "Cancelled"
        case .verified:
            return "Done"
        case .queued:
            return "Queued"
        case .blocked(let reason):
            return reason
        case .failed(let reason):
            return reason
        }
    }

    public var isInProgress: Bool {
        if case .inProgress = self { return true }
        return false
    }

    public var isTerminalSuccess: Bool {
        switch self {
        case .verified:
            return true
        default:
            return false
        }
    }
}

public struct TransferFeedItem: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let prepId: String?
    public let fileName: String
    public let fileSize: UInt64
    public let totalChunks: UInt32
    public var completedChunks: UInt32
    public let sha256Hex: String
    public let routeId: String
    public let direction: TransferDirection
    public var status: TransferItemStatus
    public var savedFilePath: String?
    public let bytesTransferred: UInt64
    public let throughputMbps: Double
    public let phase: TransferPhase
    public let deduplicated: Bool
    public let relativePath: String?
    public let batchId: String?
    public let timestamp: Date
    public let lastUpdatedAt: Date

    public var isPreparing: Bool {
        phase == .preparing
    }

    public init(
        id: String = UUID().uuidString,
        prepId: String? = nil,
        fileName: String,
        fileSize: UInt64,
        totalChunks: UInt32,
        completedChunks: UInt32,
        sha256Hex: String,
        routeId: String,
        direction: TransferDirection = .outbound,
        status: TransferItemStatus,
        savedFilePath: String? = nil,
        bytesTransferred: UInt64 = 0,
        throughputMbps: Double = 0,
        phase: TransferPhase? = nil,
        isPreparing: Bool = false,
        deduplicated: Bool = false,
        relativePath: String? = nil,
        batchId: String? = nil,
        timestamp: Date = Date(),
        lastUpdatedAt: Date? = nil
    ) {
        self.id = id
        self.prepId = prepId
        self.fileName = fileName
        self.fileSize = fileSize
        self.totalChunks = totalChunks
        self.completedChunks = completedChunks
        self.sha256Hex = sha256Hex
        self.routeId = routeId
        self.direction = direction
        self.status = status
        self.savedFilePath = savedFilePath
        self.bytesTransferred = bytesTransferred
        self.throughputMbps = throughputMbps
        self.phase = phase ?? (isPreparing ? .preparing : .transferring)
        self.deduplicated = deduplicated
        self.relativePath = relativePath
        self.batchId = batchId
        self.timestamp = timestamp
        self.lastUpdatedAt = lastUpdatedAt ?? timestamp
    }

    public var shortHash: String {
        String(sha256Hex.prefix(12))
    }

    public var formattedSize: String {
        ByteCountFormatter.string(fromByteCount: Int64(clamping: fileSize), countStyle: .file)
    }

    public var formattedTransferred: String {
        ByteCountFormatter.string(fromByteCount: Int64(clamping: bytesTransferred), countStyle: .file)
    }

    /// Returns the parent subfolder path if `relativePath` carries nested directories (e.g. `"TripAlbum/Day1"`).
    public var displaySubfolder: String? {
        guard let relativePath, !relativePath.isEmpty else { return nil }
        let parts = relativePath.split(separator: "/").map(String.init)
        guard parts.count >= 2 else { return nil }
        return parts.dropLast().joined(separator: "/")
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

// MARK: - Plain-Language FFI Display Helpers

extension FfiRouteKind {
    /// Human-readable route label used across UI.
    public var plainName: String {
        switch self {
        case .lanDirect: return "Same Wi-Fi"
        case .tailscaleHttps: return "Tailscale"
        case .irohDirect: return "Internet"
        case .irohRelay: return "Relay"
        }
    }

    public var displayName: String {
        plainName
    }

    public var systemImage: String {
        switch self {
        case .lanDirect: return "wifi"
        case .tailscaleHttps: return "lock.shield"
        case .irohDirect: return "globe"
        case .irohRelay: return "cloud"
        }
    }

    public var subtitle: String {
        switch self {
        case .lanDirect: return "Fastest when on the same network"
        case .tailscaleHttps: return "Your private Tailscale address"
        case .irohDirect: return "Direct encrypted connection"
        case .irohRelay: return "Encrypted fallback when direct is blocked"
        }
    }
}

extension FfiRouteStatus {
    public var displayLabel: String {
        switch self {
        case .active: return "Active"
        case .reachable: return "Ready"
        case .degraded: return "Slow"
        case .skipped: return "Unavailable"
        case .failed: return "Unavailable"
        case .unknown: return "Standby"
        }
    }
}

extension FfiConnectionState {
    public var displayLabel: String {
        switch self {
        case .stopped: return "Not connected"
        case .idle: return "Ready"
        case .connecting: return "Connecting…"
        case .connected: return "Connected"
        case .reconnecting: return "Reconnecting…"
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
        case .PairingError(let message): return "Couldn't pair: \(message)"
        case .SessionError(let message): return message
        case .PermissionDenied(let message): return message
        case .OtpBlocked: return "Verification codes are kept private on your phone."
        case .RouteError(let message): return message
        case .TransferError(let message): return "Transfer failed: \(message)"
        case .TransportError(let message): return "Connection error: \(message)"
        case .StorageError(let message): return "Couldn't save file: \(message)"
        case .NotConnected(let message): return message.isEmpty ? "Phone isn't connected." : message
        }
    }
}
