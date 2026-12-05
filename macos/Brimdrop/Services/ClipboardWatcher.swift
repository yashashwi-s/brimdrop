import AppKit
import CryptoKit
import Foundation

/// Abstraction over `NSPasteboard` enabling deterministic unit testing without mutating the user's system clipboard.
@MainActor
public protocol PasteboardClient: AnyObject {
    var changeCount: Int { get }
    func readString() -> String?
    func writeString(_ string: String)
}

@MainActor
public final class SystemPasteboardClient: PasteboardClient {
    private let pasteboard: NSPasteboard

    public init(pasteboard: NSPasteboard = .general) {
        self.pasteboard = pasteboard
    }

    public var changeCount: Int {
        pasteboard.changeCount
    }

    public func readString() -> String? {
        pasteboard.string(forType: .string)
    }

    public func writeString(_ string: String) {
        pasteboard.clearContents()
        pasteboard.setString(string, forType: .string)
    }
}

/// Polls `NSPasteboard` for local changes with SHA-256 loop-prevention and per-route `clipboard` scope enforcement.
@MainActor
public final class ClipboardWatcher {
    public static let maxClipboardBytes = 256 * 1024

    private let pasteboard: PasteboardClient
    private let pollInterval: TimeInterval
    private var timer: Timer?

    private var lastObservedChangeCount: Int
    private var lastSuppressedDigest: String?
    private var lastSentDigest: String?

    public var isEnabled: Bool = true
    public var canSyncClipboard: () -> Bool
    public var onLocalClipboardChanged: (String) -> Void
    public var onScopeBlocked: ((String) -> Void)?

    public init(
        pasteboard: PasteboardClient? = nil,
        pollInterval: TimeInterval = 0.75,
        canSyncClipboard: @escaping () -> Bool = { true },
        onLocalClipboardChanged: @escaping (String) -> Void = { _ in }
    ) {
        let client = pasteboard ?? SystemPasteboardClient()
        self.pasteboard = client
        self.pollInterval = pollInterval
        self.lastObservedChangeCount = client.changeCount
        self.canSyncClipboard = canSyncClipboard
        self.onLocalClipboardChanged = onLocalClipboardChanged
    }

    /// Computes canonical SHA-256 hex digest of UTF-8 clipboard text for loop prevention.
    public nonisolated static func sha256Hex(of text: String) -> String {
        let digest = SHA256.hash(data: Data(text.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    public func start() {
        guard timer == nil else { return }
        lastObservedChangeCount = pasteboard.changeCount
        timer = Timer.scheduledTimer(withTimeInterval: pollInterval, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.pollOnce()
            }
        }
    }

    public func stop() {
        timer?.invalidate()
        timer = nil
    }

    /// Writes clipboard text received from Android while recording its SHA-256 digest
    /// so the watcher never echoes it back to Android.
    @discardableResult
    public func applyRemoteClipboard(_ text: String) -> Bool {
        guard !text.isEmpty, text.utf8.count <= Self.maxClipboardBytes else {
            return false
        }
        guard canSyncClipboard() else {
            onScopeBlocked?("Clipboard permission disabled on active route")
            return false
        }
        let digest = Self.sha256Hex(of: text)
        lastSuppressedDigest = digest
        lastSentDigest = digest
        pasteboard.writeString(text)
        lastObservedChangeCount = pasteboard.changeCount
        return true
    }

    /// Polls `NSPasteboard.changeCount` once. Returns `true` if a new local clipboard string was forwarded.
    @discardableResult
    public func pollOnce() -> Bool {
        guard isEnabled else { return false }

        let currentCount = pasteboard.changeCount
        guard currentCount != lastObservedChangeCount else {
            return false
        }
        lastObservedChangeCount = currentCount

        guard let rawText = pasteboard.readString(),
              !rawText.isEmpty,
              rawText.utf8.count <= Self.maxClipboardBytes
        else {
            return false
        }

        let digest = Self.sha256Hex(of: rawText)
        if digest == lastSuppressedDigest {
            // Suppress echo of text that just arrived from Android.
            lastSuppressedDigest = nil
            return false
        }
        if digest == lastSentDigest {
            return false
        }

        guard canSyncClipboard() else {
            onScopeBlocked?("Clipboard sync blocked: active route has Clipboard disabled")
            return false
        }

        lastSentDigest = digest
        onLocalClipboardChanged(rawText)
        return true
    }

    /// Reads the current pasteboard text for explicit user-triggered "Send Clipboard" action.
    public func currentPasteboardText() -> String? {
        guard let text = pasteboard.readString(),
              !text.isEmpty,
              text.utf8.count <= Self.maxClipboardBytes
        else {
            return nil
        }
        return text
    }

    /// Records an explicitly sent clipboard payload so the next poll doesn't duplicate it.
    public func markExplicitlySent(_ text: String) {
        let digest = Self.sha256Hex(of: text)
        lastSentDigest = digest
        lastObservedChangeCount = pasteboard.changeCount
    }
}
