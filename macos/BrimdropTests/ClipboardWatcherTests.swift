import AppKit
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import Brimdrop

@MainActor
private final class MockPasteboardClient: PasteboardClient {
    var changeCount: Int = 1
    var storedString: String?
    var storedImagePNG: Data?
    var storedImageMimeType: String = "image/png"
    var sensitiveFlag: Bool = false
    var preferImageFlag: Bool?

    func hasSensitiveMarkers() -> Bool {
        sensitiveFlag
    }

    func readString() -> String? {
        storedString
    }

    func writeString(_ string: String) {
        storedString = string
        storedImagePNG = nil
        preferImageFlag = nil
        sensitiveFlag = false
        changeCount += 1
    }

    func readImagePNG() -> Data? {
        storedImagePNG
    }

    func writeImagePNG(_ data: Data) {
        writeImage(data, mimeType: "image/png")
    }

    func prefersImageOverText() -> Bool {
        if let preferImageFlag {
            return preferImageFlag
        }
        return storedImagePNG != nil
    }

    func readImagePayload() -> ClipboardImagePayload? {
        guard let data = storedImagePNG, !data.isEmpty else { return nil }
        return ClipboardImagePayload(data: data, mimeType: storedImageMimeType)
    }

    func writeImage(_ data: Data, mimeType: String) {
        storedImagePNG = data
        storedImageMimeType = mimeType
        storedString = nil
        preferImageFlag = nil
        sensitiveFlag = false
        changeCount += 1
    }

    func simulateLocalUserCopy(_ string: String, sensitive: Bool = false) {
        storedString = string
        storedImagePNG = nil
        preferImageFlag = false
        sensitiveFlag = sensitive
        changeCount += 1
    }

    func simulateLocalScreenshotCopy(_ pngData: Data) {
        storedString = nil
        storedImagePNG = pngData
        storedImageMimeType = "image/png"
        preferImageFlag = true
        sensitiveFlag = false
        changeCount += 1
    }

    func simulateLocalPhotoWithAccompanyingText(
        _ imageData: Data,
        mimeType: String = "image/jpeg",
        accompanyingString: String
    ) {
        storedString = accompanyingString
        storedImagePNG = imageData
        storedImageMimeType = mimeType
        preferImageFlag = true
        sensitiveFlag = false
        changeCount += 1
    }
}

@MainActor
final class ClipboardWatcherTests: XCTestCase {
    func testLoopPreventionSuppressesEchoOfRemoteClipboard() {
        let pasteboard = MockPasteboardClient()
        var sentItems: [String] = []

        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { true },
            onLocalClipboardChanged: { sentItems.append($0) }
        )

        // Incoming clipboard from Android should write to pasteboard WITHOUT triggering outbound sync
        let applied = watcher.applyRemoteClipboard("Copied from Pixel 9 Pro")
        XCTAssertTrue(applied)
        XCTAssertEqual(pasteboard.storedString, "Copied from Pixel 9 Pro")

        // Polling after remote apply must NOT echo back
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertTrue(sentItems.isEmpty)

        // Even if the OS increments changeCount with identical text, SHA-256 loop guard suppresses echo
        pasteboard.changeCount += 1
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertTrue(sentItems.isEmpty)

        // Genuine new local copy IS forwarded exactly once
        pasteboard.simulateLocalUserCopy("Copied on MacBook Pro")
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentItems, ["Copied on MacBook Pro"])

        // Polling again without change or with same hash does not re-send
        XCTAssertFalse(watcher.pollOnce())
        pasteboard.changeCount += 1
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertEqual(sentItems.count, 1)
    }

    func testPerRouteClipboardScopeEnforcement() {
        let pasteboard = MockPasteboardClient()
        var scopeAllowed = false
        var sentItems: [String] = []
        var blockedReasons: [String] = []

        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { scopeAllowed },
            onLocalClipboardChanged: { sentItems.append($0) }
        )
        watcher.onScopeBlocked = { blockedReasons.append($0) }

        // Inbound remote clipboard blocked when route scope is false
        XCTAssertFalse(watcher.applyRemoteClipboard("Phone text"))
        XCTAssertNil(pasteboard.storedString)
        XCTAssertEqual(blockedReasons.count, 1)

        // Outbound local copy blocked when route scope is false
        pasteboard.simulateLocalUserCopy("Mac text")
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertTrue(sentItems.isEmpty)
        XCTAssertEqual(blockedReasons.count, 2)

        // Re-enabling route clipboard scope restores sync immediately
        scopeAllowed = true
        pasteboard.simulateLocalUserCopy("Mac text allowed")
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentItems, ["Mac text allowed"])
    }

    func testPasswordManagerConcealedClipboardIsNeverSynced() {
        let pasteboard = MockPasteboardClient()
        var sentItems: [String] = []
        var sensitiveBlocks: [String] = []

        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { true },
            onLocalClipboardChanged: { sentItems.append($0) }
        )
        watcher.onSensitiveClipboardBlocked = { sensitiveBlocks.append($0) }

        // 1Password / Bitwarden / Apple Passwords concealed copy MUST be dropped before read/sync
        pasteboard.simulateLocalUserCopy("s3cr3t-P@ssw0rd!", sensitive: true)
        XCTAssertTrue(watcher.isCurrentPasteboardSensitive())
        XCTAssertNil(watcher.currentPasteboardText())
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertTrue(sentItems.isEmpty)
        XCTAssertEqual(watcher.blockedSensitiveCount, 1)
        XCTAssertEqual(sensitiveBlocks.count, 1)

        // Normal non-sensitive copy right afterward works normally
        pasteboard.simulateLocalUserCopy("https://brimdrop.app", sensitive: false)
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentItems, ["https://brimdrop.app"])
    }

    func testBidirectionalScreenshotImageClipboardWithLoopPrevention() {
        let pasteboard = MockPasteboardClient()
        var sentImages: [Data] = []
        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { true },
            onLocalClipboardImageChanged: { sentImages.append($0) }
        )

        let androidPng = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02])
        XCTAssertTrue(watcher.applyRemoteClipboardImage(androidPng))
        XCTAssertEqual(pasteboard.storedImagePNG, androidPng)

        // Echo suppression after remote image apply
        XCTAssertFalse(watcher.pollOnce())
        pasteboard.changeCount += 1
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertTrue(sentImages.isEmpty)

        // Genuine local macOS screenshot copy IS forwarded once
        let macScreenshot = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0xAA, 0xBB, 0xCC])
        pasteboard.simulateLocalScreenshotCopy(macScreenshot)
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentImages, [macScreenshot])
        XCTAssertFalse(watcher.pollOnce())
    }

    func testDisabledWatcherGatesInboundAndClearLastSentDigestDoesNotBurnOfflineCopy() {
        let pasteboard = MockPasteboardClient()
        var sentItems: [String] = []
        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { true },
            onLocalClipboardChanged: { sentItems.append($0) }
        )

        // Disabled watcher gates both outbound and inbound clipboard sync
        watcher.isEnabled = false
        XCTAssertFalse(watcher.applyRemoteClipboard("From phone while off"))
        XCTAssertNil(pasteboard.storedString)

        // Re-enabled watcher: if offline send clears digest, re-copying same string is not suppressed
        watcher.isEnabled = true
        pasteboard.simulateLocalUserCopy("Offline copy")
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentItems, ["Offline copy"])

        watcher.clearLastSentDigest(ifMatchesText: "Offline copy")
        pasteboard.simulateLocalUserCopy("Offline copy")
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertEqual(sentItems, ["Offline copy", "Offline copy"])
    }

    func testNotificationSmartLinkExtractionEnforcesStrictAllowlist() {
        let safe = NotificationFeedItem(
            appName: "Messages",
            title: "Alex",
            body: "Review PR at https://github.com/yashashwi-s/brimdrop, looks clean!"
        )
        XCTAssertEqual(safe.firstSafeURL?.absoluteString, "https://github.com/yashashwi-s/brimdrop")

        let malicious = NotificationFeedItem(
            appName: "Browser",
            title: "Alert",
            body: "Tap javascript:alert(1) or file:///etc/passwd or https://user:pass@evil.example/x"
        )
        XCTAssertNil(malicious.firstSafeURL)

        let otp = NotificationFeedItem(
            appName: "Bank",
            title: "Code",
            body: "Visit https://bank.example/verify",
            isOtpRedacted: true
        )
        XCTAssertNil(otp.firstSafeURL)
    }

    func testImageTakesPriorityOverAccompanyingFilenameOrUrlString() {
        let pasteboard = MockPasteboardClient()
        var sentTexts: [String] = []
        var sentPayloads: [ClipboardImagePayload] = []

        let watcher = ClipboardWatcher(
            pasteboard: pasteboard,
            canSyncClipboard: { true },
            onLocalClipboardChanged: { sentTexts.append($0) }
        )
        watcher.onLocalClipboardImagePayloadChanged = { sentPayloads.append($0) }

        let photoBytes = Self.makeTestImageData(width: 64, height: 48, utType: UTType.jpeg.identifier)
        pasteboard.simulateLocalPhotoWithAccompanyingText(
            photoBytes,
            mimeType: "image/jpeg",
            accompanyingString: "https://example.com/vacation.jpg"
        )

        XCTAssertTrue(watcher.pollOnce())
        XCTAssertTrue(sentTexts.isEmpty, "Accompanying URL/filename string must NOT steal photo clipboard sync")
        XCTAssertEqual(sentPayloads.count, 1)
        XCTAssertEqual(sentPayloads.first?.mimeType, "image/jpeg")
        XCTAssertEqual(sentPayloads.first?.data, photoBytes)
        XCTAssertTrue(watcher.shouldPreferImageOnCurrentPasteboard())
    }

    func testOversizedPhotoCompressesAndDownscalesUnderLimitAsJPEG() throws {
        // Build a noisy high-resolution PNG that exceeds 3.0 MiB uncompressed/PNG
        let largeNoisyPNG = Self.makeNoisyPNGData(width: 2400, height: 1800)
        XCTAssertGreaterThan(largeNoisyPNG.count, ClipboardImageEncoder.defaultTargetMaxBytes)

        let encoded = try XCTUnwrap(
            ClipboardImageEncoder.encodeForSync(
                rawData: largeNoisyPNG,
                preferredMimeType: "image/png"
            )
        )
        XCTAssertEqual(encoded.mimeType, "image/jpeg")
        XCTAssertLessThanOrEqual(encoded.data.count, ClipboardImageEncoder.defaultTargetMaxBytes)
        XCTAssertGreaterThanOrEqual(encoded.data.count, 3)
        XCTAssertEqual(encoded.data[0], 0xFF)
        XCTAssertEqual(encoded.data[1], 0xD8)
        XCTAssertEqual(encoded.data[2], 0xFF)
        XCTAssertNotNil(NSImage(data: encoded.data))

        // Tight cap forces downscaling to <= 2048px while keeping valid JPEG output
        let tightlyCapped = try XCTUnwrap(
            ClipboardImageEncoder.encodeForSync(
                rawData: largeNoisyPNG,
                preferredMimeType: "image/png",
                maxBytes: 220 * 1024
            )
        )
        XCTAssertEqual(tightlyCapped.mimeType, "image/jpeg")
        XCTAssertLessThanOrEqual(tightlyCapped.data.count, 220 * 1024)
        let rep = try XCTUnwrap(NSBitmapImageRep(data: tightlyCapped.data))
        XCTAssertLessThanOrEqual(max(rep.pixelsWide, rep.pixelsHigh), 2048)
    }

    func testSystemPasteboardFinderImageFileURLCaptureAndRemoteImageApply() throws {
        let pb = NSPasteboard(name: NSPasteboard.Name("com.brimdrop.tests.pb.\(UUID().uuidString)"))
        defer { pb.releaseGlobally() }

        let client = SystemPasteboardClient(pasteboard: pb)
        var sentTexts: [String] = []
        var sentPayloads: [ClipboardImagePayload] = []

        let watcher = ClipboardWatcher(
            pasteboard: client,
            canSyncClipboard: { true },
            onLocalClipboardChanged: { sentTexts.append($0) }
        )
        watcher.onLocalClipboardImagePayloadChanged = { sentPayloads.append($0) }

        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("brimdrop-pb-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        // 1. Simulate Finder Cmd+C on a JPEG photo (puts both fileURL and filename string on pasteboard)
        let photoURL = tempDir.appendingPathComponent("beach_sunset.jpg")
        let jpegBytes = Self.makeTestImageData(width: 120, height: 90, utType: UTType.jpeg.identifier)
        try jpegBytes.write(to: photoURL)

        pb.clearContents()
        let finderItem = NSPasteboardItem()
        finderItem.setString(photoURL.absoluteString, forType: .fileURL)
        finderItem.setString("beach_sunset.jpg", forType: .string)
        XCTAssertTrue(pb.writeObjects([finderItem]))

        XCTAssertTrue(client.prefersImageOverText())
        XCTAssertTrue(watcher.pollOnce())
        XCTAssertTrue(sentTexts.isEmpty, "Finder photo copy must send image bytes, not filename string")
        XCTAssertEqual(sentPayloads.count, 1)
        XCTAssertEqual(sentPayloads.first?.mimeType, "image/jpeg")
        XCTAssertEqual(sentPayloads.first?.data, jpegBytes)

        // 2. Finder Cmd+C on a plain text file must NOT be treated as an image
        let textURL = tempDir.appendingPathComponent("notes.txt")
        try Data("hello".utf8).write(to: textURL)
        pb.clearContents()
        let textFileItem = NSPasteboardItem()
        textFileItem.setString(textURL.absoluteString, forType: .fileURL)
        textFileItem.setString("notes.txt", forType: .string)
        XCTAssertTrue(pb.writeObjects([textFileItem]))
        XCTAssertFalse(client.prefersImageOverText())

        // 3. Incoming binary JPEG from Android applies onto NSPasteboard with zero echo loop
        let remoteJpeg = Self.makeTestImageData(width: 96, height: 64, utType: UTType.jpeg.identifier)
        XCTAssertTrue(watcher.applyRemoteClipboardImage(remoteJpeg, mimeType: "image/jpeg"))
        let readBack = try XCTUnwrap(client.readImagePayload())
        XCTAssertEqual(readBack.mimeType, "image/jpeg")
        XCTAssertEqual(readBack.data, remoteJpeg)
        XCTAssertNotNil(pb.data(forType: .tiff), "Remote JPEG should also populate .tiff for native Cocoa paste")

        // Polling immediately after remote apply must NOT echo back
        XCTAssertFalse(watcher.pollOnce())
        XCTAssertEqual(sentPayloads.count, 1)
    }

    private static func makeTestImageData(width: Int, height: Int, utType: String) -> Data {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let ctx = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        )!
        ctx.setFillColor(CGColor(red: 0.25, green: 0.55, blue: 0.85, alpha: 1.0))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let cgImage = ctx.makeImage()!
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, utType as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, cgImage, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    private static func makeNoisyPNGData(width: Int, height: Int) -> Data {
        let pixelCount = width * height
        var pixels = [UInt8](repeating: 255, count: pixelCount * 4)
        var state: UInt64 = 0x1234_5678_9ABC_DEF0
        for i in 0..<pixelCount {
            // Deterministic xorshift64 pseudo-random noise that defeats PNG zlib compression
            state ^= state << 13
            state ^= state >> 7
            state ^= state << 17
            let base = i * 4
            pixels[base] = UInt8(truncatingIfNeeded: state)
            pixels[base + 1] = UInt8(truncatingIfNeeded: state >> 8)
            pixels[base + 2] = UInt8(truncatingIfNeeded: state >> 16)
            pixels[base + 3] = 255
        }
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let provider = CGDataProvider(data: Data(pixels) as CFData)!
        let cgImage = CGImage(
            width: width,
            height: height,
            bitsPerComponent: 8,
            bitsPerPixel: 32,
            bytesPerRow: width * 4,
            space: colorSpace,
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
            provider: provider,
            decode: nil,
            shouldInterpolate: false,
            intent: .defaultIntent
        )!
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.png.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, cgImage, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }
}
