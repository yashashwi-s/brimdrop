import XCTest
@testable import Brimdrop

@MainActor
private final class MockPasteboardClient: PasteboardClient {
    var changeCount: Int = 1
    var storedString: String?

    func readString() -> String? {
        storedString
    }

    func writeString(_ string: String) {
        storedString = string
        changeCount += 1
    }

    func simulateLocalUserCopy(_ string: String) {
        storedString = string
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
}
