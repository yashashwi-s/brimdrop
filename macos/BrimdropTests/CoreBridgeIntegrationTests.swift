import AppKit
import Foundation
import XCTest
@testable import Brimdrop

@MainActor
final class CoreBridgeIntegrationTests: XCTestCase {
    private var tempDir: URL!

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("brimdrop-tests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    func testEnginePairingSingleUseRoutesScopesOtpAndRevocation() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Test MacBook Pro",
            enableSystemObservers: false
        )

        await bridge.start(localOnly: true)
        XCTAssertTrue(bridge.isEngineRunning)
        XCTAssertFalse(bridge.localNodeId().isEmpty)
        XCTAssertTrue(bridge.receivedFilesDir.hasSuffix("/Received"))

        // 1. Generate real one-time QR offer with optional Tailscale HTTPS hint
        let offer = try bridge.createPairingQR(
            ttlSecs: 300,
            tailscaleUrl: "https://mac.tail1234.ts.net"
        )
        XCTAssertTrue(offer.uri.hasPrefix("brimdrop://pair?"))
        XCTAssertFalse(offer.tokenId.isEmpty)

        // 2. Redeem one-time URI once -> succeeds
        let paired = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9 Pro")
        XCTAssertEqual(paired.deviceName, "Pixel 9 Pro")
        XCTAssertFalse(paired.revoked)
        XCTAssertEqual(bridge.devices.count, 1)

        // 3. Second redemption of same single-use URI MUST fail
        do {
            _ = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9 Pro Clone")
            XCTFail("Expected second redemption of single-use pairing URI to fail")
        } catch let error as FfiError {
            guard case .PairingError = error else {
                XCTFail("Expected FfiError.PairingError, got \(error)")
                return
            }
        }

        // 4. Add an explicit LAN/Tailscale route set and test exact-permutation route reordering
        let initialRoutes = bridge.activeRoutes
        XCTAssertGreaterThanOrEqual(initialRoutes.count, 2)

        let reversedIds = Array(initialRoutes.map(\.routeId).reversed())
        let reordered = try bridge.reorderRoutes(deviceId: paired.deviceId, routeIds: reversedIds)
        XCTAssertEqual(reordered.map(\.routeId), reversedIds)

        // Invalid partial permutation MUST be rejected
        do {
            _ = try bridge.reorderRoutes(deviceId: paired.deviceId, routeIds: [reversedIds[0]])
            XCTFail("Expected partial route permutation to be rejected")
        } catch let error as FfiError {
            XCTAssertTrue(
                error.userFriendlyMessage.localizedCaseInsensitiveContains("exact permutation"),
                "Expected exact permutation error, got \(error)"
            )
        }

        // 5. Unreachable LAN skip-then-retry behavior via recordRouteProbe
        if let lanRoute = bridge.activeRoutes.first(where: { $0.kind == .lanDirect }) {
            let probed = try bridge.recordRouteProbe(
                deviceId: paired.deviceId,
                routeId: lanRoute.routeId,
                reachable: false,
                rttMs: nil
            )
            XCTAssertEqual(probed.status, .skipped)
            XCTAssertGreaterThanOrEqual(probed.consecutiveFailures, 1)
        } else {
            // If CI/sandbox had no physical LAN IPv4, verify Tailscale route probe recording instead
            let firstRoute = try XCTUnwrap(bridge.activeRoutes.first)
            let probed = try bridge.recordRouteProbe(
                deviceId: paired.deviceId,
                routeId: firstRoute.routeId,
                reachable: true,
                rttMs: 12.5
            )
            XCTAssertEqual(probed.status, .reachable)
            XCTAssertNotNil(probed.ewmaRttMs)
        }

        // 6. Enforce per-route scopes on the currently active route
        let currentRoute = try XCTUnwrap(bridge.activeRoute)
        let restricted = FfiRoutePermissions(notifications: true, clipboard: false, files: false)
        let updatedRoute = try bridge.setRoutePermissions(
            deviceId: paired.deviceId,
            routeId: currentRoute.routeId,
            perms: restricted
        )
        XCTAssertTrue(updatedRoute.permissions.notifications)
        XCTAssertFalse(updatedRoute.permissions.clipboard)
        XCTAssertFalse(updatedRoute.permissions.files)

        // Clipboard must be rejected with PermissionDenied
        do {
            try bridge.sendClipboard(text: "secret snippet", deviceId: paired.deviceId)
            XCTFail("Expected clipboard send to fail when clipboard scope is disabled")
        } catch let error as FfiError {
            guard case .PermissionDenied = error else {
                XCTFail("Expected FfiError.PermissionDenied, got \(error)")
                return
            }
        }

        // File transfer must be rejected with PermissionDenied
        let sampleFile = tempDir.appendingPathComponent("sample.txt")
        try Data("hello brimdrop".utf8).write(to: sampleFile)
        do {
            _ = try await bridge.sendFile(url: sampleFile, deviceId: paired.deviceId)
            XCTFail("Expected file send to fail when files scope is disabled")
        } catch let error as FfiError {
            guard case .PermissionDenied = error else {
                XCTFail("Expected FfiError.PermissionDenied, got \(error)")
                return
            }
        }

        // Non-OTP notification when offline honestly returns NotConnected (scope allowed, no live peer)
        do {
            try bridge.sendNotification(
                deviceId: paired.deviceId,
                appName: "Slack",
                title: "Standup",
                body: "Starts in 5 minutes",
                isSensitiveOtp: false
            )
            XCTFail("Expected offline sendNotification to throw FfiError.NotConnected")
        } catch let error as FfiError {
            guard case .NotConnected = error else {
                XCTFail("Expected FfiError.NotConnected when offline, got \(error)")
                return
            }
        }

        // 7. Sensitive OTP notification MUST throw FfiError.OtpBlocked
        do {
            try bridge.sendNotification(
                deviceId: paired.deviceId,
                appName: "Messages",
                title: "Bank Verification",
                body: "Your OTP code is 482910",
                isSensitiveOtp: true
            )
            XCTFail("Expected OTP notification to be blocked by Rust core policy")
        } catch let error as FfiError {
            guard case .OtpBlocked = error else {
                XCTFail("Expected FfiError.OtpBlocked, got \(error)")
                return
            }
        }

        // 8. Re-enable files scope -> offline file transfer honestly returns NotConnected before prepare
        _ = try bridge.setRoutePermissions(
            deviceId: paired.deviceId,
            routeId: currentRoute.routeId,
            perms: FfiRoutePermissions(notifications: true, clipboard: true, files: true)
        )
        do {
            _ = try await bridge.sendFile(url: sampleFile, deviceId: paired.deviceId)
            XCTFail("Expected offline sendFile to throw FfiError.NotConnected")
        } catch let error as FfiError {
            guard case .NotConnected = error else {
                XCTFail("Expected FfiError.NotConnected when offline, got \(error)")
                return
            }
        }

        // 9. Network change & wake notifications execute cleanly
        await bridge.notifyNetworkChanged()
        await bridge.notifySystemWake()

        // 10. Revoke device session cleanly
        try bridge.revokeDevice(deviceId: paired.deviceId)
        XCTAssertTrue(bridge.devices.isEmpty)

        await bridge.stop()
        XCTAssertFalse(bridge.isEngineRunning)
    }

    func testRealIrohLocalLoopbackSelftest() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Selftest Mac",
            enableSystemObservers: false
        )

        let report = try await bridge.runLoopbackSelfTest()
        XCTAssertTrue(report.passed, "Expected iroh loopback selftest to pass: \(report.summary)")
        XCTAssertTrue(report.sha256Verified)
        XCTAssertEqual(report.rejectedCorruptChunks, 1)
        XCTAssertEqual(report.payloadMib, 16.0, accuracy: 0.01)
        XCTAssertGreaterThan(report.throughputMbps, 0.0)
        XCTAssertLessThan(report.reconnectMs, 3_000)
        XCTAssertEqual(bridge.latestSelftestReport, report)
    }

    func testLanSkipThenRetryWithExplicitLanHintInOffer() async throws {
        // Test directly against BrimdropEngine using an explicit RFC1918 LAN hint + Tailscale hint
        let engine = try BrimdropEngine(
            dataDir: tempDir.path,
            deviceName: "LAN Skip Test Mac",
            role: .macHost
        )
        try engine.startWithOptions(relayUrls: [], localOnly: true)
        defer { try? engine.stop() }

        let offer = try engine.createPairingQr(
            ttlSecs: 300,
            lanAddrs: ["192.168.1.99:54321"],
            tailscaleUrl: "https://mac.tail9999.ts.net"
        )
        let device = try engine.redeemPairingUri(uri: offer.uri, deviceName: "Pixel 9")
        let routes = engine.listRoutes(deviceId: device.deviceId)
        let lanRoute = try XCTUnwrap(routes.first(where: { $0.kind == .lanDirect }))

        let failedLan = try engine.recordRouteProbe(
            deviceId: device.deviceId,
            routeId: lanRoute.routeId,
            reachable: false,
            rttMs: nil
        )
        XCTAssertEqual(failedLan.status, .skipped)

        let afterRoutes = engine.listRoutes(deviceId: device.deviceId)
        // Skipped LAN route must be moved to the tail (retry last!)
        XCTAssertEqual(afterRoutes.last?.routeId, lanRoute.routeId)
        XCTAssertNotEqual(afterRoutes.first?.kind, .lanDirect)

        // Direct Rust FFI scope check on the next active route (Tailscale)
        let activeFallback = try XCTUnwrap(afterRoutes.first)
        _ = try engine.setRoutePermissions(
            deviceId: device.deviceId,
            routeId: activeFallback.routeId,
            perms: FfiRoutePermissions(notifications: true, clipboard: false, files: false)
        )
        do {
            try engine.sendClipboard(deviceId: device.deviceId, text: "blocked in rust")
            XCTFail("Expected Rust FFI to enforce clipboard=false permission")
        } catch let error as FfiError {
            guard case .PermissionDenied = error else {
                XCTFail("Expected FfiError.PermissionDenied from Rust FFI, got \(error)")
                return
            }
        }
    }

    func testLocalNetworkDiscoveryFilteringRules() {
        // Virtual / container interfaces rejected
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("lo0"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("docker0"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("vmnet8"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("br-abcdef"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("bridge100"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("utun3"))
        XCTAssertTrue(LocalNetworkDiscovery.isVirtualInterfaceName("awdl0"))
        XCTAssertFalse(LocalNetworkDiscovery.isVirtualInterfaceName("en0"))
        XCTAssertFalse(LocalNetworkDiscovery.isVirtualInterfaceName("en1"))

        // IPv4 filtering
        XCTAssertTrue(LocalNetworkDiscovery.isAdvertisableLanIPv4("192.168.1.42"))
        XCTAssertTrue(LocalNetworkDiscovery.isAdvertisableLanIPv4("10.0.1.5"))
        XCTAssertTrue(LocalNetworkDiscovery.isAdvertisableLanIPv4("172.16.0.9"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv4("127.0.0.1"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv4("169.254.12.34"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv4("100.64.0.10"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv4("100.100.100.100"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv4("8.8.8.8"))

        // IPv6 & Tailscale host classification
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv6("::1"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv6("fe80::1"))
        XCTAssertFalse(LocalNetworkDiscovery.isAdvertisableLanIPv6("fd7a:115c:a1e0::1"))
        XCTAssertTrue(LocalNetworkDiscovery.isAdvertisableLanIPv6("fd12:3456:789a::1"))

        XCTAssertTrue(LocalNetworkDiscovery.isTailscaleHost("my-mac.tail1234.ts.net"))
        XCTAssertTrue(LocalNetworkDiscovery.isTailscaleHost("fd7a:115c:a1e0::42"))
        XCTAssertFalse(LocalNetworkDiscovery.isTailscaleHost("100.64.1.5"))
        XCTAssertFalse(LocalNetworkDiscovery.isTailscaleHost("example.com"))
    }

    func testFileReceivedEventPopulatesVerifiedTransferWithSavedPath() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Receive Event Mac",
            enableSystemObservers: false
        )
        await bridge.start(localOnly: true)
        defer { Task { await bridge.stop() } }

        let receivedDir = URL(fileURLWithPath: bridge.receivedFilesDir, isDirectory: true)
        XCTAssertEqual(receivedDir.lastPathComponent, "Received")
        try FileManager.default.createDirectory(at: receivedDir, withIntermediateDirectories: true)

        let savedFile = receivedDir.appendingPathComponent("sunset.jpg")
        try Data(repeating: 0xAB, count: 4096).write(to: savedFile)

        let sha = String(repeating: "a1", count: 32)
        let payloadJson = """
        {"transfer_id":"xfer-live-42","file_name":"sunset.jpg","file_size":4096,"sha256_hex":"\(sha)","saved_path":"\(savedFile.path)","verified":true}
        """
        let event = CoreEvent(
            eventId: 77,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .fileReceived,
            deviceId: "peer-android",
            routeId: "iroh-direct",
            title: "sunset.jpg",
            body: savedFile.path,
            payloadJson: payloadJson
        )

        bridge.processEngineEvent(event)

        let received = try XCTUnwrap(bridge.transfers.first)
        XCTAssertEqual(received.id, "xfer-live-42")
        XCTAssertEqual(received.fileName, "sunset.jpg")
        XCTAssertEqual(received.fileSize, 4096)
        XCTAssertEqual(received.sha256Hex, sha)
        XCTAssertEqual(received.direction, .inbound)
        XCTAssertEqual(received.status, .verified)
        XCTAssertEqual(received.savedFilePath, savedFile.path)
    }

    func testLiveTwoEngineLocalOnlyPairingConnectAndFileReceived() async throws {
        let macDir = tempDir.appendingPathComponent("mac", isDirectory: true)
        let phoneDir = tempDir.appendingPathComponent("phone", isDirectory: true)
        try FileManager.default.createDirectory(at: macDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: phoneDir, withIntermediateDirectories: true)

        let macBridge = CoreBridge(
            dataDir: macDir.path,
            deviceName: "Live Mac",
            enableSystemObservers: false
        )
        await macBridge.start(localOnly: true)
        defer { Task { await macBridge.stop() } }

        let phoneEngine = try BrimdropEngine(
            dataDir: phoneDir.path,
            deviceName: "Live Pixel",
            role: .androidCompanion
        )
        try phoneEngine.startWithOptions(relayUrls: [], localOnly: true)
        defer { try? phoneEngine.stop() }

        // Mac creates QR with its bound local loopback socket hints; Phone redeems live over iroh QUIC
        let macSockets = macBridge.connectionStatus.boundSockets
        XCTAssertFalse(macSockets.isEmpty)
        let offer = try macBridge.createPairingQR(ttlSecs: 300, tailscaleUrl: nil, lanAddrs: macSockets)
        let phonePaired = try phoneEngine.redeemPairingUri(uri: offer.uri, deviceName: "Live Mac")
        XCTAssertFalse(phonePaired.deviceId.isEmpty)

        // Wait for Mac accept loop to process PairRequest and register device
        for _ in 0..<40 {
            _ = macBridge.drainEngineEvents()
            if !macBridge.devices.isEmpty { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertEqual(macBridge.devices.count, 1)

        // Send a real file from Phone -> Mac over iroh QUIC and verify FileReceived on macBridge
        let srcFile = tempDir.appendingPathComponent("live_shot.bin")
        let bytes = Data((0..<65_536).map { UInt8(($0 * 31) & 0xFF) })
        try bytes.write(to: srcFile)

        let receipt = try phoneEngine.sendFile(deviceId: phonePaired.deviceId, filePath: srcFile.path)
        XCTAssertTrue(receipt.delivered, "Live loopback QUIC file transfer must deliver")
        XCTAssertEqual(receipt.fileName, "live_shot.bin")
        XCTAssertEqual(receipt.fileSize, UInt64(bytes.count))

        for _ in 0..<40 {
            _ = macBridge.drainEngineEvents()
            if macBridge.transfers.contains(where: { $0.fileName == "live_shot.bin" && $0.direction == .inbound }) {
                break
            }
            try await Task.sleep(for: .milliseconds(50))
        }
        let received = try XCTUnwrap(macBridge.transfers.first(where: { $0.fileName == "live_shot.bin" }))
        XCTAssertEqual(received.status, .verified)
        let savedPath = try XCTUnwrap(received.savedFilePath)
        XCTAssertTrue(savedPath.hasPrefix(macBridge.receivedFilesDir))
        XCTAssertEqual(try Data(contentsOf: URL(fileURLWithPath: savedPath)), bytes)

        // Verify live connectDevice re-dial succeeds over loopback QUIC
        let reconnectedRoute = try phoneEngine.connectDevice(deviceId: phonePaired.deviceId)
        XCTAssertEqual(reconnectedRoute.status, .active)
    }

    func testRingStateBidirectionalEventsAndPeerDisconnectClearsRinging() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Ring Test Mac",
            enableSystemObservers: false
        )
        await bridge.start(localOnly: true)
        defer { Task { await bridge.stop() } }

        let offer = try bridge.createPairingQR(ttlSecs: 300)
        let paired = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9")

        // Ringing while disconnected shows clear offline error
        bridge.ringPhone(durationSecs: 20, stop: false)
        for _ in 0..<20 {
            if bridge.lastErrorMessage != nil { break }
            try await Task.sleep(for: .milliseconds(25))
        }
        XCTAssertFalse(bridge.isRingingPhone)
        XCTAssertEqual(bridge.lastErrorMessage, "Pixel 9 isn't connected")

        // Phone reports started -> Mac enters ringing state
        let startedEvent = CoreEvent(
            eventId: 101,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .ringStateChanged,
            deviceId: paired.deviceId,
            routeId: nil,
            title: nil,
            body: nil,
            payloadJson: #"{"ringing":true,"reason":"started"}"#
        )
        bridge.processEngineEvent(startedEvent)
        XCTAssertTrue(bridge.isRingingPhone)
        XCTAssertTrue(bridge.displayedIsRinging)

        // Phone reports stopped_on_phone -> clears immediately with feedback
        let stoppedOnPhone = CoreEvent(
            eventId: 102,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .ringStateChanged,
            deviceId: paired.deviceId,
            routeId: nil,
            title: nil,
            body: nil,
            payloadJson: #"{"ringing":false,"reason":"stopped_on_phone"}"#
        )
        bridge.processEngineEvent(stoppedOnPhone)
        XCTAssertFalse(bridge.isRingingPhone)
        XCTAssertEqual(bridge.lastBannerMessage, "Stopped ringing on Pixel 9")

        // Timeout reason feedback
        bridge.processEngineEvent(startedEvent)
        XCTAssertTrue(bridge.isRingingPhone)
        let timeoutEvent = CoreEvent(
            eventId: 103,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .ringStateChanged,
            deviceId: paired.deviceId,
            routeId: nil,
            title: nil,
            body: nil,
            payloadJson: #"{"ringing":false,"reason":"timeout"}"#
        )
        bridge.processEngineEvent(timeoutEvent)
        XCTAssertFalse(bridge.isRingingPhone)
        XCTAssertEqual(bridge.lastBannerMessage, "Pixel 9 stopped ringing (timed out)")

        // Peer disconnect while ringing clears ringing and sets connection-lost error
        bridge.processEngineEvent(startedEvent)
        XCTAssertTrue(bridge.isRingingPhone)
        let disconnectedEvent = CoreEvent(
            eventId: 104,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .peerDisconnected,
            deviceId: paired.deviceId,
            routeId: nil,
            title: nil,
            body: nil,
            payloadJson: #"{"device_id":"\#(paired.deviceId)"}"#
        )
        bridge.processEngineEvent(disconnectedEvent)
        XCTAssertFalse(bridge.isRingingPhone)
        XCTAssertEqual(bridge.lastErrorMessage, "Lost connection to Pixel 9")
    }

    func testAutoAcceptPersistsAndIncomingFileOfferLifecycle() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "AutoAccept Mac",
            enableSystemObservers: false
        )
        await bridge.start(localOnly: true)

        let offer = try bridge.createPairingQR(ttlSecs: 300)
        let paired = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9")
        XCTAssertTrue(bridge.displayedTrustedAutoAccept)

        // Turn OFF auto-accept -> sets banner and persists in Rust engine
        bridge.setTrustedAutoAccept(false)
        XCTAssertFalse(bridge.displayedTrustedAutoAccept)
        XCTAssertEqual(bridge.lastBannerMessage, "Auto-accept off — you'll be asked for each file")

        // Wait briefly for off-main FFI persistence to settle
        try await Task.sleep(for: .milliseconds(100))
        await bridge.stop()

        // Reload new bridge from same dataDir -> must still be false!
        let reloaded = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "AutoAccept Mac",
            enableSystemObservers: false
        )
        XCTAssertEqual(reloaded.activeDevice?.deviceId, paired.deviceId)
        XCTAssertFalse(reloaded.displayedTrustedAutoAccept)

        // Incoming file offer event creates pending offer card
        let offerEvent = CoreEvent(
            eventId: 201,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .incomingFileOffer,
            deviceId: paired.deviceId,
            routeId: nil,
            title: "report.pdf",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-offer-1","file_name":"report.pdf","file_size":204800,"expires_in_secs":60}"#
        )
        reloaded.processEngineEvent(offerEvent)
        XCTAssertEqual(reloaded.pendingFileOffers.count, 1)
        XCTAssertEqual(reloaded.pendingFileOffers.first?.transferId, "xfer-offer-1")
        XCTAssertEqual(reloaded.pendingFileOffers.first?.fileName, "report.pdf")

        // Responding removes pending offer immediately
        reloaded.respondToFileOffer(transferId: "xfer-offer-1", accept: false)
        XCTAssertTrue(reloaded.pendingFileOffers.isEmpty)
    }

    func testClipboardTogglePersistenceInboundGatingAndOfflinePending() async throws {
        let suiteName = "com.brimdrop.tests.clip.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Clip Mac",
            enableSystemObservers: false,
            userDefaults: defaults
        )
        await bridge.start(localOnly: true)
        defer { Task { await bridge.stop() } }

        // Default autoSyncClipboard is true
        XCTAssertTrue(bridge.autoSyncClipboard)
        XCTAssertTrue(bridge.clipboardWatcher.isEnabled)

        let offer = try bridge.createPairingQR(ttlSecs: 300)
        let paired = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9")

        // Sync while offline returns .pendingOffline, does NOT add history, sets waiting status
        let outcome = await bridge.syncLocalClipboardToEngine(
            mimeType: "text/plain",
            text: "Offline draft note",
            payloadB64: nil,
            preview: "Offline draft note",
            explicit: true,
            deviceId: paired.deviceId
        )
        XCTAssertEqual(outcome, .pendingOffline)
        XCTAssertTrue(bridge.clipboardHistory.isEmpty)
        XCTAssertEqual(bridge.lastBannerMessage, "Will sync when Pixel 9 reconnects")

        // Disabling autoSyncClipboard persists to UserDefaults & blocks inbound clipboardReceived
        bridge.autoSyncClipboard = false
        XCTAssertFalse(bridge.clipboardWatcher.isEnabled)

        let inboundEvent = CoreEvent(
            eventId: 301,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .clipboardReceived,
            deviceId: paired.deviceId,
            routeId: nil,
            title: nil,
            body: "Should be gated",
            payloadJson: #"{"id":"c1","mime_type":"text/plain","has_binary":false}"#
        )
        bridge.processEngineEvent(inboundEvent)
        XCTAssertTrue(bridge.clipboardHistory.isEmpty)

        // New bridge with same UserDefaults reads persisted false
        let secondBridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Clip Mac",
            enableSystemObservers: false,
            userDefaults: defaults
        )
        XCTAssertFalse(secondBridge.autoSyncClipboard)
        XCTAssertFalse(secondBridge.clipboardWatcher.isEnabled)
    }

    func testNotificationUsesRealNotificationIdAndKeepsRowOnOfflineError() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Notif Mac",
            enableSystemObservers: false
        )
        await bridge.start(localOnly: true)
        defer { Task { await bridge.stop() } }

        let offer = try bridge.createPairingQR(ttlSecs: 300)
        let paired = try bridge.redeemPairingURI(offer.uri, deviceName: "Pixel 9")

        let realId = "0|com.whatsapp|42|null|10234"
        let notifEvent = CoreEvent(
            eventId: 401,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .notificationReceived,
            deviceId: paired.deviceId,
            routeId: nil,
            title: "WhatsApp: Alex",
            body: "See you at 5!",
            payloadJson: #"{"notification_id":"\#(realId)","app_name":"WhatsApp"}"#
        )
        bridge.processEngineEvent(notifEvent)

        let item = try XCTUnwrap(bridge.notifications.first)
        XCTAssertEqual(item.id, realId)
        XCTAssertEqual(item.appName, "WhatsApp")

        // Offline reply must fail with NotConnected and KEEP the notification row
        do {
            try await bridge.replyToNotification(id: realId, text: "On my way")
            XCTFail("Expected offline reply to fail")
        } catch {
            XCTAssertNotNil(bridge.lastErrorMessage)
            XCTAssertEqual(bridge.notifications.count, 1)
            XCTAssertEqual(bridge.notifications.first?.id, realId)
        }
    }

    func testTransferTerminalStatesDropLateProgressClearPrepIdAndReapStalled() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Transfer Mac",
            enableSystemObservers: false
        )

        // 1. Two preparing rows with identical fileName must stay distinct by prep_id
        let prep1 = CoreEvent(
            eventId: 501,
            timestampUnix: 1_700_000_000,
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"prep-1111aaaa","prep_id":"prep-1111aaaa","file_name":"photo.jpg","direction":"outbound","phase":"preparing","bytes_transferred":0,"total_bytes":1000,"throughput_mbps":0,"eta_secs":0}"#
        )
        let prep2 = CoreEvent(
            eventId: 502,
            timestampUnix: 1_700_000_000,
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"prep-2222bbbb","prep_id":"prep-2222bbbb","file_name":"photo.jpg","direction":"outbound","phase":"preparing","bytes_transferred":0,"total_bytes":2000,"throughput_mbps":0,"eta_secs":0}"#
        )
        bridge.processEngineEvent(prep1)
        bridge.processEngineEvent(prep2)
        XCTAssertEqual(bridge.transfers.count, 2)

        // 2. Real transfer progress for prep-1111aaaa replaces ONLY prep-1111aaaa, keeping prep-2222bbbb
        let prog1 = CoreEvent(
            eventId: 503,
            timestampUnix: 1_700_000_001,
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-real-1","prep_id":"prep-1111aaaa","file_name":"photo.jpg","direction":"outbound","phase":"transferring","bytes_transferred":500,"total_bytes":1000,"throughput_mbps":12.5,"eta_secs":1}"#
        )
        bridge.processEngineEvent(prog1)
        XCTAssertEqual(bridge.transfers.count, 2)
        XCTAssertTrue(bridge.transfers.contains(where: { $0.id == "xfer-real-1" }))
        XCTAssertTrue(bridge.transfers.contains(where: { $0.id == "prep-2222bbbb" }))

        // 3. FileSent transitions xfer-real-1 to .verified and marks it terminal
        let sent1 = CoreEvent(
            eventId: 504,
            timestampUnix: 1_700_000_002,
            kind: .fileSent,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-real-1","prep_id":"prep-1111aaaa","file_name":"photo.jpg","file_size":1000,"sha256_hex":"deadbeef","direction":"outbound"}"#
        )
        bridge.processEngineEvent(sent1)
        XCTAssertEqual(bridge.transfers.first(where: { $0.id == "xfer-real-1" })?.status, .verified)

        // 4. Late TransferProgress for xfer-real-1 MUST be dropped (never resurrects Sending 100%)
        let lateProg1 = CoreEvent(
            eventId: 505,
            timestampUnix: 1_700_000_003,
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-real-1","prep_id":"prep-1111aaaa","file_name":"photo.jpg","direction":"outbound","phase":"transferring","bytes_transferred":1000,"total_bytes":1000,"throughput_mbps":15.0,"eta_secs":0}"#
        )
        bridge.processEngineEvent(lateProg1)
        XCTAssertEqual(bridge.transfers.first(where: { $0.id == "xfer-real-1" })?.status, .verified)

        // 5. TransferFailed for prep-2222bbbb clears preparing row and shows Interrupted if resumable
        let failed2 = CoreEvent(
            eventId: 506,
            timestampUnix: 1_700_000_004,
            kind: .transferFailed,
            deviceId: "peer-1",
            routeId: "lan",
            title: "photo.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"prep-2222bbbb","prep_id":"prep-2222bbbb","file_name":"photo.jpg","direction":"outbound","reason":"connection reset","resumable":true}"#
        )
        bridge.processEngineEvent(failed2)
        let failedRow = try XCTUnwrap(bridge.transfers.first(where: { $0.id == "prep-2222bbbb" }))
        XCTAssertFalse(failedRow.isPreparing)
        XCTAssertEqual(failedRow.status, .failed(reason: "Interrupted"))

        // 6. Stalled transfer reaper marks stuck in-progress transfer after 30s
        let stalledProg = CoreEvent(
            eventId: 507,
            timestampUnix: 1_700_000_010,
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "video.mp4",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-stall-1","file_name":"video.mp4","direction":"inbound","phase":"transferring","bytes_transferred":100,"total_bytes":10000,"throughput_mbps":1.0,"eta_secs":10}"#
        )
        bridge.processEngineEvent(stalledProg)
        XCTAssertTrue(bridge.transfers.first(where: { $0.id == "xfer-stall-1" })?.status.isInProgress == true)

        bridge.reapStalledTransfers(now: Date().addingTimeInterval(35), timeout: 30)
        XCTAssertEqual(
            bridge.transfers.first(where: { $0.id == "xfer-stall-1" })?.status,
            .failed(reason: "Stalled")
        )

        // 7. Queued status is never labeled Sent/Done
        XCTAssertEqual(TransferItemStatus.queued.label, "Queued")
        XCTAssertFalse(TransferItemStatus.queued.isTerminalSuccess)
    }

    func testWaitingForAcceptPhaseAnd75SecondStallExemption() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "WaitAccept Mac",
            enableSystemObservers: false
        )

        let waitProg = CoreEvent(
            eventId: 601,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "presentation.key",
            body: "Waiting for Pixel 9 to accept…",
            payloadJson: #"{"transfer_id":"xfer-wait-1","prep_id":"prep-wait-1","file_name":"presentation.key","direction":"outbound","phase":"waiting_for_accept","bytes_transferred":0,"total_bytes":5000000,"throughput_mbps":0,"eta_secs":0}"#
        )
        bridge.processEngineEvent(waitProg)

        let row = try XCTUnwrap(bridge.transfers.first(where: { $0.id == "xfer-wait-1" }))
        XCTAssertEqual(row.phase, .waitingForAccept)
        XCTAssertFalse(row.isPreparing)
        XCTAssertTrue(row.status.isInProgress)

        // Exempt from standard 30s stall timeout (still waiting at 35s and 65s)
        bridge.reapStalledTransfers(now: Date().addingTimeInterval(35), timeout: 30)
        XCTAssertTrue(
            bridge.transfers.first(where: { $0.id == "xfer-wait-1" })?.status.isInProgress == true,
            "waiting_for_accept must not be reaped at 35s"
        )

        bridge.reapStalledTransfers(now: Date().addingTimeInterval(65), timeout: 30)
        XCTAssertTrue(
            bridge.transfers.first(where: { $0.id == "xfer-wait-1" })?.status.isInProgress == true,
            "waiting_for_accept must not be reaped at 65s"
        )

        // Reaped cleanly after 75s safety bound
        bridge.reapStalledTransfers(now: Date().addingTimeInterval(80), timeout: 30)
        XCTAssertEqual(
            bridge.transfers.first(where: { $0.id == "xfer-wait-1" })?.status,
            .failed(reason: "Stalled")
        )
    }

    func testRelativePathSanitizationAndOffMainNestedFolderRelocation() async throws {
        // 1. Strict sanitization rules
        XCTAssertEqual(
            CoreBridge.sanitizedRelativePathComponents("TripAlbum/Day1/IMG_01.jpg"),
            ["TripAlbum", "Day1", "IMG_01.jpg"]
        )
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("../evil.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("TripAlbum/../evil.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("./a.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("/etc/passwd"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("a\\b.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("C:/evil.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("a\0b.txt"), [])
        XCTAssertEqual(CoreBridge.sanitizedRelativePathComponents("a//b.txt"), [])

        // 2. End-to-end off-main-actor nested folder relocation on .fileReceived
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Relocate Mac",
            enableSystemObservers: false
        )

        let sourceDir = tempDir.appendingPathComponent("StagingSource", isDirectory: true)
        let customSaveDir = tempDir.appendingPathComponent("CustomDownloads", isDirectory: true)
        try FileManager.default.createDirectory(at: sourceDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: customSaveDir, withIntermediateDirectories: true)
        bridge.setCustomSaveFolderForTesting(customSaveDir)

        let payloadBytes = Data("nested folder payload bytes".utf8)
        let stagedFile = sourceDir.appendingPathComponent("IMG_01.jpg")
        try payloadBytes.write(to: stagedFile)

        let payloadJson = """
        {"transfer_id":"xfer-nested-1","file_name":"IMG_01.jpg","file_size":\(payloadBytes.count),"sha256_hex":"\(String(repeating: "cd", count: 32))","saved_path":"\(stagedFile.path)","verified":true,"relative_path":"TripAlbum/Day1/IMG_01.jpg","batch_id":"batch-trip-1"}
        """
        let rxEvent = CoreEvent(
            eventId: 701,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .fileReceived,
            deviceId: "peer-android",
            routeId: "lan",
            title: "IMG_01.jpg",
            body: stagedFile.path,
            payloadJson: payloadJson
        )

        bridge.processEngineEvent(rxEvent)

        let initialRow = try XCTUnwrap(bridge.transfers.first(where: { $0.id == "xfer-nested-1" }))
        XCTAssertEqual(initialRow.relativePath, "TripAlbum/Day1/IMG_01.jpg")
        XCTAssertEqual(initialRow.displaySubfolder, "TripAlbum/Day1")
        XCTAssertEqual(initialRow.batchId, "batch-trip-1")

        let expectedRelocated = customSaveDir
            .appendingPathComponent("TripAlbum", isDirectory: true)
            .appendingPathComponent("Day1", isDirectory: true)
            .appendingPathComponent("IMG_01.jpg")

        for _ in 0..<40 {
            if bridge.transfers.first(where: { $0.id == "xfer-nested-1" })?.savedFilePath == expectedRelocated.path {
                break
            }
            try await Task.sleep(for: .milliseconds(50))
        }

        XCTAssertEqual(
            bridge.transfers.first(where: { $0.id == "xfer-nested-1" })?.savedFilePath,
            expectedRelocated.path
        )
        XCTAssertTrue(FileManager.default.fileExists(atPath: expectedRelocated.path))
        XCTAssertEqual(try Data(contentsOf: expectedRelocated), payloadBytes)

        // 3. Traversal relative_path safely falls back flat inside customSaveDir
        let safeBytes = Data("safe fallback".utf8)
        let stagedTraversal = sourceDir.appendingPathComponent("safe.txt")
        try safeBytes.write(to: stagedTraversal)
        let relocatedFallback = CoreBridge.relocateFileOffMain(
            sourcePath: stagedTraversal.path,
            destDirURL: customSaveDir,
            fileName: "safe.txt",
            relativePath: "../../escape.txt"
        )
        XCTAssertEqual(relocatedFallback, customSaveDir.appendingPathComponent("safe.txt").path)
        XCTAssertFalse(FileManager.default.fileExists(atPath: tempDir.appendingPathComponent("escape.txt").path))
    }

    func testDeduplicatedFileSentBatchCompletedAndIncomingOfferCallback() async throws {
        let bridge = CoreBridge(
            dataDir: tempDir.path,
            deviceName: "Dedup Mac",
            enableSystemObservers: false
        )

        // 1. Deduplicated FileSent shows 0 B sent + deduplicated flag
        let dedupEvent = CoreEvent(
            eventId: 801,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .fileSent,
            deviceId: "peer-1",
            routeId: "lan",
            title: "already_there.zip",
            body: nil,
            payloadJson: #"{"transfer_id":"xfer-dedup-1","prep_id":"prep-dedup-1","file_name":"already_there.zip","file_size":10485760,"deduplicated":true,"sha256_hex":"abcd","direction":"outbound"}"#
        )
        bridge.processEngineEvent(dedupEvent)

        let dedupRow = try XCTUnwrap(bridge.transfers.first(where: { $0.id == "xfer-dedup-1" }))
        XCTAssertTrue(dedupRow.deduplicated)
        XCTAssertEqual(dedupRow.bytesTransferred, 0)
        XCTAssertEqual(dedupRow.status, .verified)
        XCTAssertTrue(bridge.lastBannerMessage?.contains("0 B sent") == true)

        // 2. BatchCompleted coalesces in-progress folder batch into one clean verified row and drops late progress
        let batchProg = CoreEvent(
            eventId: 802,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .transferProgress,
            deviceId: "peer-1",
            routeId: "lan",
            title: "TripAlbum/ (3 files)",
            body: nil,
            payloadJson: #"{"transfer_id":"batch-99","prep_id":"prep-batch-99","file_name":"TripAlbum/ (3 files)","direction":"outbound","phase":"transferring","bytes_transferred":6000,"total_bytes":12000,"throughput_mbps":25.0,"eta_secs":1}"#
        )
        bridge.processEngineEvent(batchProg)
        XCTAssertTrue(bridge.transfers.contains(where: { $0.id == "batch-99" && $0.status.isInProgress }))

        let batchDone = CoreEvent(
            eventId: 803,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .batchCompleted,
            deviceId: "peer-1",
            routeId: "lan",
            title: "TripAlbum/ (3 files)",
            body: "3/3 files, 12000 bytes",
            payloadJson: #"{"transfer_id":"batch-99","batch_id":"batch-99","prep_id":"prep-batch-99","file_name":"TripAlbum/ (3 files)","total_files":3,"delivered_files":3,"corrupt_files":0,"total_bytes":12000,"direction":"outbound"}"#
        )
        bridge.processEngineEvent(batchDone)

        let batchRows = bridge.transfers.filter { $0.id == "batch-99" }
        XCTAssertEqual(batchRows.count, 1)
        XCTAssertEqual(batchRows.first?.status, .verified)
        XCTAssertEqual(batchRows.first?.completedChunks, 3)

        // Late batch progress must be dropped
        bridge.processEngineEvent(batchProg)
        XCTAssertEqual(bridge.transfers.first(where: { $0.id == "batch-99" })?.status, .verified)

        // 3. IncomingFileOffer invokes auto-open callback & populates countdown + relativePath
        var callbackOffer: PendingFileOffer?
        bridge.onIncomingFileOffer = { offer in
            callbackOffer = offer
        }
        let offerEv = CoreEvent(
            eventId: 804,
            timestampUnix: UInt64(Date().timeIntervalSince1970),
            kind: .incomingFileOffer,
            deviceId: "peer-1",
            routeId: nil,
            title: "IMG_01.jpg",
            body: nil,
            payloadJson: #"{"transfer_id":"offer-v2-1","file_name":"IMG_01.jpg","file_size":409600,"expires_in_secs":60,"relative_path":"TripAlbum/Day1/IMG_01.jpg","batch_id":"batch-in-1"}"#
        )
        bridge.processEngineEvent(offerEv)

        let receivedOffer = try XCTUnwrap(callbackOffer)
        XCTAssertEqual(receivedOffer.transferId, "offer-v2-1")
        XCTAssertEqual(receivedOffer.expiresInSecs, 60)
        XCTAssertEqual(receivedOffer.relativePath, "TripAlbum/Day1/IMG_01.jpg")
        XCTAssertEqual(receivedOffer.batchId, "batch-in-1")
        XCTAssertGreaterThan(receivedOffer.remainingFraction(at: Date()), 0.5)
    }

    func testLiveTwoEngineIncomingBinaryImageClipboardAppliesToMacPasteboard() async throws {
        let macDir = tempDir.appendingPathComponent("mac-img-clip", isDirectory: true)
        let phoneDir = tempDir.appendingPathComponent("phone-img-clip", isDirectory: true)
        try FileManager.default.createDirectory(at: macDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: phoneDir, withIntermediateDirectories: true)

        let isolatedPB = NSPasteboard(name: NSPasteboard.Name("com.brimdrop.tests.clipimg.\(UUID().uuidString)"))
        defer { isolatedPB.releaseGlobally() }
        let pbClient = SystemPasteboardClient(pasteboard: isolatedPB)

        let macBridge = CoreBridge(
            dataDir: macDir.path,
            deviceName: "ClipImg Mac",
            pasteboard: pbClient,
            enableSystemObservers: false
        )
        await macBridge.start(localOnly: true)
        defer { Task { await macBridge.stop() } }

        let phoneEngine = try BrimdropEngine(
            dataDir: phoneDir.path,
            deviceName: "ClipImg Pixel",
            role: .androidCompanion
        )
        try phoneEngine.startWithOptions(relayUrls: [], localOnly: true)
        defer { try? phoneEngine.stop() }

        let macSockets = macBridge.connectionStatus.boundSockets
        let offer = try macBridge.createPairingQR(ttlSecs: 300, tailscaleUrl: nil, lanAddrs: macSockets)
        let phonePaired = try phoneEngine.redeemPairingUri(uri: offer.uri, deviceName: "ClipImg Mac")

        for _ in 0..<40 {
            _ = macBridge.drainEngineEvents()
            if !macBridge.devices.isEmpty { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertEqual(macBridge.devices.count, 1)

        // Generate real small JPEG payload and send from Android -> Mac
        let jpegB64 = BrimdropThumbnailDecoder.makeDemoThumbnailBase64(seed: 2, width: 64, height: 48)
        let jpegBytes = try XCTUnwrap(Data(base64Encoded: jpegB64))
        try phoneEngine.sendClipboardItem(
            deviceId: phonePaired.deviceId,
            mimeType: "image/jpeg",
            text: nil,
            payloadB64: jpegB64
        )

        for _ in 0..<40 {
            _ = macBridge.drainEngineEvents()
            if pbClient.readImagePayload() != nil { break }
            try await Task.sleep(for: .milliseconds(50))
        }

        let applied = try XCTUnwrap(pbClient.readImagePayload())
        XCTAssertEqual(applied.mimeType, "image/jpeg")
        XCTAssertEqual(applied.data, jpegBytes)
        XCTAssertNil(pbClient.readString(), "Incoming binary image must never write '[image/jpeg]' text onto NSPasteboard")
        XCTAssertEqual(macBridge.clipboardHistory.first?.preview, "Photo")
    }
}
