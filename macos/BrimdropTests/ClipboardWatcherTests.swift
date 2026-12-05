import XCTest
@testable import Brimdrop

@MainActor
private final class MockPasteboardClient: PasteboardClient {
    var changeCount: Int = 1
    var storedString: String?
    var storedImagePNG: Data?
    var sensitiveFlag: Bool = false

    func hasSensitiveMarkers() -> Bool {
        sensitiveFlag
    }

    func readString() -> String? {
        storedString
    }

    func writeString(_ string: String) {
        storedString = string
        storedImagePNG = nil
        sensitiveFlag = false
        changeCount += 1
    }

    func readImagePNG() -> Data? {
        storedImagePNG
    }

    func writeImagePNG(_ data: Data) {
        storedImagePNG = data
        storedString = nil
        sensitiveFlag = false
        changeCount += 1
    }

    func simulateLocalUserCopy(_ string: String, sensitive: Bool = false) {
        storedString = string
        storedImagePNG = nil
        sensitiveFlag = sensitive
        changeCount += 1
    }

    func simulateLocalScreenshotCopy(_ pngData: Data) {
        storedString = nil
        storedImagePNG = pngData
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
}
