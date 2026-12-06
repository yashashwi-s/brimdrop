import AppKit
import CoreGraphics
import CryptoKit
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Encoded image payload ready for cross-device clipboard sync (always <= `ClipboardWatcher.maxImageBytes`).
public struct ClipboardImagePayload: Equatable, Hashable, Sendable {
    public let data: Data
    public let mimeType: String

    public init(data: Data, mimeType: String) {
        self.data = data
        self.mimeType = mimeType
    }
}

/// Pure, deterministic image compressor & downscaler ensuring screenshots, HEIC/WebP photos,
/// and Finder image files fit safely under Rust's 4 MiB `MAX_CLIPBOARD_IMAGE_BYTES` budget.
public enum ClipboardImageEncoder {
    /// Target ceiling (3.0 MiB) leaving comfortable headroom under core's 4 MiB wire cap.
    public static let defaultTargetMaxBytes = 3 * 1024 * 1024

    public nonisolated static func encodeForSync(
        rawData: Data,
        preferredMimeType: String = "image/png",
        maxBytes: Int = defaultTargetMaxBytes
    ) -> ClipboardImagePayload? {
        guard !rawData.isEmpty else { return nil }
        let normalizedMime = preferredMimeType.lowercased()

        // Fast path: already PNG or JPEG within budget — zero transcoding overhead.
        if rawData.count <= maxBytes {
            if normalizedMime == "image/png", hasPNGMagic(rawData) {
                return ClipboardImagePayload(data: rawData, mimeType: "image/png")
            }
            if (normalizedMime == "image/jpeg" || normalizedMime == "image/jpg"), hasJPEGMagic(rawData) {
                return ClipboardImagePayload(data: rawData, mimeType: "image/jpeg")
            }
        }

        guard let source = CGImageSourceCreateWithData(rawData as CFData, nil) else {
            // If bytes aren't decodable by ImageIO (e.g. minimal synthetic bytes in unit tests),
            // preserve them only if they fit the budget.
            if rawData.count <= maxBytes {
                let fallbackMime = normalizedMime.hasPrefix("image/") ? normalizedMime : "image/png"
                return ClipboardImagePayload(data: rawData, mimeType: fallbackMime)
            }
            return nil
        }

        // Decode with EXIF orientation applied so portrait phone/Finder photos stay upright.
        let fullOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let fullImage = CGImageSourceCreateThumbnailAtIndex(source, 0, fullOptions as CFDictionary)
            ?? CGImageSourceCreateImageAtIndex(source, 0, nil)
        else {
            return nil
        }

        // Keep PNG for lossless screenshots when already <= maxBytes.
        if normalizedMime == "image/png" {
            if let pngData = encodeImage(fullImage, utType: UTType.png.identifier, quality: nil),
               pngData.count <= maxBytes
            {
                return ClipboardImagePayload(data: pngData, mimeType: "image/png")
            }
        }

        // Try full-resolution JPEG compression first (0.84 -> 0.70).
        for quality in [0.84, 0.70] {
            if let jpegData = encodeImage(fullImage, utType: UTType.jpeg.identifier, quality: quality),
               jpegData.count <= maxBytes
            {
                return ClipboardImagePayload(data: jpegData, mimeType: "image/jpeg")
            }
        }

        // Downscale progressively (2048px -> 1280px -> 800px) so any high-res Retina screenshot
        // or DSLR/phone photo fits cleanly under 3 MiB.
        for maxDimension in [2048, 1280, 800] {
            let thumbOptions: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: maxDimension,
                kCGImageSourceShouldCacheImmediately: true,
            ]
            guard let scaled = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOptions as CFDictionary) else {
                continue
            }
            for quality in [0.82, 0.68, 0.55] {
                if let jpegData = encodeImage(scaled, utType: UTType.jpeg.identifier, quality: quality),
                   jpegData.count <= maxBytes
                {
                    return ClipboardImagePayload(data: jpegData, mimeType: "image/jpeg")
                }
            }
        }

        return nil
    }

    private nonisolated static func encodeImage(
        _ cgImage: CGImage,
        utType: String,
        quality: Double?
    ) -> Data? {
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, utType as CFString, 1, nil) else {
            return nil
        }
        if let quality {
            let props: [CFString: Any] = [kCGImageDestinationLossyCompressionQuality: quality]
            CGImageDestinationAddImage(dest, cgImage, props as CFDictionary)
        } else {
            CGImageDestinationAddImage(dest, cgImage, nil)
        }
        guard CGImageDestinationFinalize(dest) else { return nil }
        return out as Data
    }

    private nonisolated static func hasPNGMagic(_ data: Data) -> Bool {
        data.count >= 8
            && data[0] == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
    }

    private nonisolated static func hasJPEGMagic(_ data: Data) -> Bool {
        data.count >= 3
            && data[0] == 0xFF && data[1] == 0xD8 && data[2] == 0xFF
    }
}

/// Abstraction over `NSPasteboard` enabling deterministic unit testing without mutating the user's system clipboard.
@MainActor
public protocol PasteboardClient: AnyObject {
    var changeCount: Int { get }
    func hasSensitiveMarkers() -> Bool
    func readString() -> String?
    func writeString(_ string: String)
    func readImagePNG() -> Data?
    func writeImagePNG(_ data: Data)
    func prefersImageOverText() -> Bool
    func readImagePayload() -> ClipboardImagePayload?
    func writeImage(_ data: Data, mimeType: String)
}

public extension PasteboardClient {
    func hasSensitiveMarkers() -> Bool { false }
    func readImagePNG() -> Data? { nil }
    func writeImagePNG(_ data: Data) {}

    func prefersImageOverText() -> Bool {
        readImagePayload() != nil
    }

    func readImagePayload() -> ClipboardImagePayload? {
        guard let png = readImagePNG(), !png.isEmpty else { return nil }
        return ClipboardImagePayload(data: png, mimeType: "image/png")
    }

    func writeImage(_ data: Data, mimeType: String) {
        writeImagePNG(data)
    }
}

@MainActor
public final class SystemPasteboardClient: PasteboardClient {
    /// Standard macOS pasteboard markers set by 1Password, Bitwarden, Apple Passwords,
    /// KeePassXC, Raycast, and password-manager extensions to forbid clipboard history & cloud sync.
    public static let sensitiveTypeIdentifiers: Set<String> = [
        "org.nspasteboard.ConcealedType",
        "org.nspasteboard.TransientType",
        "org.nspasteboard.AutoGeneratedType",
        "com.agilebits.onepassword",
        "de.petermaurer.TransientPasteboardType",
    ]

    private static let jpegPasteboardType = NSPasteboard.PasteboardType(UTType.jpeg.identifier)
    private static let heicPasteboardType = NSPasteboard.PasteboardType(UTType.heic.identifier)
    private static let maxLocalImageFileBytes = 50 * 1024 * 1024

    private let pasteboard: NSPasteboard

    public init(pasteboard: NSPasteboard = .general) {
        self.pasteboard = pasteboard
    }

    public var changeCount: Int {
        pasteboard.changeCount
    }

    public func hasSensitiveMarkers() -> Bool {
        guard let types = pasteboard.types else { return false }
        return types.contains { Self.sensitiveTypeIdentifiers.contains($0.rawValue) }
    }

    public func readString() -> String? {
        pasteboard.string(forType: .string)
    }

    public func writeString(_ string: String) {
        pasteboard.clearContents()
        pasteboard.setString(string, forType: .string)
    }

    public func prefersImageOverText() -> Bool {
        let types = Set(pasteboard.types ?? [])
        let hasRichTextDoc = types.contains(.rtf) || types.contains(.rtfd)
        let hasDirectImage = types.contains(.png)
            || types.contains(.tiff)
            || types.contains(Self.jpegPasteboardType)
            || types.contains(Self.heicPasteboardType)
        if hasDirectImage && !hasRichTextDoc {
            return true
        }
        return singleImageFileURL() != nil
    }

    public func readImagePNG() -> Data? {
        guard let payload = readImagePayload() else { return nil }
        return payload.data
    }

    public func readImagePayload() -> ClipboardImagePayload? {
        if let png = pasteboard.data(forType: .png), !png.isEmpty {
            return ClipboardImageEncoder.encodeForSync(rawData: png, preferredMimeType: "image/png")
        }
        if let jpeg = pasteboard.data(forType: Self.jpegPasteboardType), !jpeg.isEmpty {
            return ClipboardImageEncoder.encodeForSync(rawData: jpeg, preferredMimeType: "image/jpeg")
        }
        if let tiff = pasteboard.data(forType: .tiff), !tiff.isEmpty {
            return ClipboardImageEncoder.encodeForSync(rawData: tiff, preferredMimeType: "image/png")
        }
        if let heic = pasteboard.data(forType: Self.heicPasteboardType), !heic.isEmpty {
            return ClipboardImageEncoder.encodeForSync(rawData: heic, preferredMimeType: "image/jpeg")
        }
        if let fileURL = singleImageFileURL(),
           let fileData = try? Data(contentsOf: fileURL),
           !fileData.isEmpty
        {
            let ext = fileURL.pathExtension.lowercased()
            let preferredMime = (ext == "png") ? "image/png" : "image/jpeg"
            return ClipboardImageEncoder.encodeForSync(rawData: fileData, preferredMimeType: preferredMime)
        }
        return nil
    }

    public func writeImagePNG(_ data: Data) {
        writeImage(data, mimeType: "image/png")
    }

    public func writeImage(_ data: Data, mimeType: String) {
        pasteboard.clearContents()
        let item = NSPasteboardItem()
        let normalized = mimeType.lowercased()

        if normalized.contains("jpeg") || normalized.contains("jpg") {
            item.setData(data, forType: Self.jpegPasteboardType)
            if let nsImage = NSImage(data: data), let tiff = nsImage.tiffRepresentation {
                item.setData(tiff, forType: .tiff)
            }
        } else if normalized.contains("png") {
            item.setData(data, forType: .png)
            if let nsImage = NSImage(data: data), let tiff = nsImage.tiffRepresentation {
                item.setData(tiff, forType: .tiff)
            }
        } else if let encoded = ClipboardImageEncoder.encodeForSync(rawData: data, preferredMimeType: "image/png") {
            let primaryType: NSPasteboard.PasteboardType =
                encoded.mimeType == "image/jpeg" ? Self.jpegPasteboardType : .png
            item.setData(encoded.data, forType: primaryType)
            if let nsImage = NSImage(data: encoded.data), let tiff = nsImage.tiffRepresentation {
                item.setData(tiff, forType: .tiff)
            }
        } else {
            item.setData(data, forType: .png)
        }

        pasteboard.writeObjects([item])
    }

    /// Detects Finder `Cmd+C` on a single image file (`.png`, `.jpg`, `.jpeg`, `.webp`, `.heic`, `.gif`, `.tiff`).
    private func singleImageFileURL() -> URL? {
        guard let urls = pasteboard.readObjects(
            forClasses: [NSURL.self],
            options: [.urlReadingFileURLsOnly: true]
        ) as? [URL], urls.count == 1 else {
            return nil
        }
        let url = urls[0]
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir),
              !isDir.boolValue,
              FileManager.default.isReadableFile(atPath: url.path)
        else {
            return nil
        }
        let ext = url.pathExtension
        guard !ext.isEmpty,
              let utType = UTType(filenameExtension: ext),
              utType.conforms(to: .image)
        else {
            return nil
        }
        if let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
           let fileSize = attrs[.size] as? Int,
           fileSize > Self.maxLocalImageFileBytes
        {
            return nil
        }
        return url
    }
}

/// Polls `NSPasteboard` for local text and photo/screenshot changes with:
/// 1. Password-manager concealed/transient clipboard shielding (1Password, Bitwarden, Apple Passwords, KeePassXC).
/// 2. Image-first priority when copying photos from Photos, Chrome/Safari, Preview, Screenshots, or Finder.
/// 3. Automatic JPEG compression & downscaling so high-res photos always fit under Rust's 4 MiB cap.
/// 4. SHA-256 bidirectional echo-loop prevention for both UTF-8 text and images.
/// 5. Per-route `clipboard` scope enforcement.
@MainActor
public final class ClipboardWatcher {
    public static let maxClipboardBytes = 256 * 1024
    public static let maxImageBytes = 4 * 1024 * 1024

    private let pasteboard: PasteboardClient
    private let pollInterval: TimeInterval
    private var timer: Timer?

    private var lastObservedChangeCount: Int
    private var lastSuppressedDigests: Set<String> = []
    private var lastSentDigest: String?

    public private(set) var blockedSensitiveCount: Int = 0
    public var isEnabled: Bool = true
    public var canSyncClipboard: () -> Bool
    public var onLocalClipboardChanged: (String) -> Void
    public var onLocalClipboardImageChanged: (Data) -> Void
    public var onLocalClipboardImagePayloadChanged: ((ClipboardImagePayload) -> Void)?
    public var onScopeBlocked: ((String) -> Void)?
    public var onSensitiveClipboardBlocked: ((String) -> Void)?

    public init(
        pasteboard: PasteboardClient? = nil,
        pollInterval: TimeInterval = 0.75,
        canSyncClipboard: @escaping () -> Bool = { true },
        onLocalClipboardChanged: @escaping (String) -> Void = { _ in },
        onLocalClipboardImageChanged: @escaping (Data) -> Void = { _ in }
    ) {
        let client = pasteboard ?? SystemPasteboardClient()
        self.pasteboard = client
        self.pollInterval = pollInterval
        self.lastObservedChangeCount = client.changeCount
        self.canSyncClipboard = canSyncClipboard
        self.onLocalClipboardChanged = onLocalClipboardChanged
        self.onLocalClipboardImageChanged = onLocalClipboardImageChanged
    }

    /// Computes canonical SHA-256 hex digest of raw bytes for loop prevention.
    public nonisolated static func sha256Hex(of data: Data) -> String {
        let digest = SHA256.hash(data: data)
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    /// Computes canonical SHA-256 hex digest of UTF-8 clipboard text for loop prevention.
    public nonisolated static func sha256Hex(of text: String) -> String {
        sha256Hex(of: Data(text.utf8))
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
        guard isEnabled else {
            return false
        }
        guard !text.isEmpty, text.utf8.count <= Self.maxClipboardBytes else {
            return false
        }
        guard canSyncClipboard() else {
            onScopeBlocked?("Clipboard permission disabled on active route")
            return false
        }
        let digest = Self.sha256Hex(of: text)
        lastSuppressedDigests = [digest]
        lastSentDigest = digest
        pasteboard.writeString(text)
        lastObservedChangeCount = pasteboard.changeCount
        return true
    }

    /// Writes an image/photo received from Android onto the Mac pasteboard
    /// with SHA-256 echo-loop prevention across both raw and normalized representations.
    @discardableResult
    public func applyRemoteClipboardImage(_ imageData: Data, mimeType: String = "image/png") -> Bool {
        guard isEnabled else {
            return false
        }
        guard !imageData.isEmpty, imageData.count <= Self.maxImageBytes else {
            return false
        }
        guard canSyncClipboard() else {
            onScopeBlocked?("Clipboard permission disabled on active route")
            return false
        }
        let rawDigest = "img:" + Self.sha256Hex(of: imageData)
        var suppressed: Set<String> = [rawDigest]
        pasteboard.writeImage(imageData, mimeType: mimeType)
        if let readBack = pasteboard.readImagePayload() {
            suppressed.insert("img:" + Self.sha256Hex(of: readBack.data))
        }
        lastSuppressedDigests = suppressed
        lastSentDigest = rawDigest
        lastObservedChangeCount = pasteboard.changeCount
        return true
    }

    /// Polls `NSPasteboard.changeCount` once. Returns `true` if a new local clipboard text or image was forwarded.
    @discardableResult
    public func pollOnce() -> Bool {
        guard isEnabled else { return false }

        let currentCount = pasteboard.changeCount
        guard currentCount != lastObservedChangeCount else {
            return false
        }
        lastObservedChangeCount = currentCount

        // Zero-leak Password-Manager Shield: never read or transmit concealed/transient clipboard items.
        if pasteboard.hasSensitiveMarkers() {
            blockedSensitiveCount += 1
            onSensitiveClipboardBlocked?("Protected password-manager clipboard item (not synced).")
            return false
        }

        // Image-first priority: when copying photos from Photos, Chrome/Safari, Preview, Screenshots,
        // or Finder, send the image payload BEFORE any accompanying filename/URL string steals it.
        if pasteboard.prefersImageOverText() {
            return tryForwardLocalImage() ?? false
        }

        if let textHandled = tryForwardLocalText() {
            return textHandled
        }

        if let imageHandled = tryForwardLocalImage() {
            return imageHandled
        }

        return false
    }

    /// Returns `true` if the current pasteboard is tagged concealed/transient by a password manager.
    public func isCurrentPasteboardSensitive() -> Bool {
        pasteboard.hasSensitiveMarkers()
    }

    /// Returns `true` when the current pasteboard holds a photo/image that should take priority over text.
    public func shouldPreferImageOnCurrentPasteboard() -> Bool {
        guard !pasteboard.hasSensitiveMarkers() else { return false }
        return pasteboard.prefersImageOverText()
    }

    /// Reads the current pasteboard text for explicit user-triggered "Send Clipboard" action.
    public func currentPasteboardText() -> String? {
        guard !pasteboard.hasSensitiveMarkers(),
              let text = pasteboard.readString(),
              !text.isEmpty,
              text.utf8.count <= Self.maxClipboardBytes
        else {
            return nil
        }
        return text
    }

    /// Reads the current pasteboard screenshot/photo payload (PNG or compressed JPEG <= 3 MiB).
    public func currentPasteboardImagePayload() -> ClipboardImagePayload? {
        guard !pasteboard.hasSensitiveMarkers(),
              let payload = pasteboard.readImagePayload(),
              !payload.data.isEmpty,
              payload.data.count <= Self.maxImageBytes
        else {
            return nil
        }
        return payload
    }

    /// Reads the current pasteboard screenshot/image bytes for explicit "Send Clipboard" action.
    public func currentPasteboardImagePNG() -> Data? {
        currentPasteboardImagePayload()?.data
    }

    /// Records an explicitly sent clipboard text payload so the next poll doesn't duplicate it.
    public func markExplicitlySent(_ text: String) {
        let digest = Self.sha256Hex(of: text)
        lastSentDigest = digest
        lastObservedChangeCount = pasteboard.changeCount
    }

    /// Records an explicitly sent clipboard image payload so the next poll doesn't duplicate it.
    public func markExplicitlySentImage(_ imageData: Data) {
        let digest = "img:" + Self.sha256Hex(of: imageData)
        lastSentDigest = digest
        lastObservedChangeCount = pasteboard.changeCount
    }

    /// Clears `lastSentDigest` when an offline/failed sync did not deliver, so the digest is never burned.
    public func clearLastSentDigest(ifMatchesText text: String? = nil) {
        if let text {
            let digest = Self.sha256Hex(of: text)
            if lastSentDigest == digest {
                lastSentDigest = nil
            }
        } else {
            lastSentDigest = nil
        }
    }

    /// Clears `lastSentDigest` for an image payload when an offline/failed sync did not deliver.
    public func clearLastSentDigest(ifMatchesImage imageData: Data) {
        let digest = "img:" + Self.sha256Hex(of: imageData)
        if lastSentDigest == digest {
            lastSentDigest = nil
        }
    }

    // MARK: - Internal Forwarding Helpers

    private func tryForwardLocalText() -> Bool? {
        guard let rawText = pasteboard.readString(),
              !rawText.isEmpty,
              rawText.utf8.count <= Self.maxClipboardBytes
        else {
            return nil
        }
        let digest = Self.sha256Hex(of: rawText)
        if lastSuppressedDigests.contains(digest) {
            lastSuppressedDigests.removeAll()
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

    private func tryForwardLocalImage() -> Bool? {
        guard let payload = pasteboard.readImagePayload(),
              !payload.data.isEmpty,
              payload.data.count <= Self.maxImageBytes
        else {
            return nil
        }
        let digest = "img:" + Self.sha256Hex(of: payload.data)
        if lastSuppressedDigests.contains(digest) {
            lastSuppressedDigests.removeAll()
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
        if let payloadHandler = onLocalClipboardImagePayloadChanged {
            payloadHandler(payload)
        }
        onLocalClipboardImageChanged(payload.data)
        return true
    }
}
