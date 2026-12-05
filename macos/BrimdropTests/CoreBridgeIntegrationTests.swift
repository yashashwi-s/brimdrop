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

        // Non-OTP notification still succeeds when notifications scope is enabled
        try bridge.sendNotification(
            deviceId: paired.deviceId,
            appName: "Slack",
            title: "Standup",
            body: "Starts in 5 minutes",
            isSensitiveOtp: false
        )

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

        // 8. Re-enable files scope -> file transfer prepares cleanly with SHA-256
        _ = try bridge.setRoutePermissions(
            deviceId: paired.deviceId,
            routeId: currentRoute.routeId,
            perms: FfiRoutePermissions(notifications: true, clipboard: true, files: true)
        )
        let receipt = try await bridge.sendFile(url: sampleFile, deviceId: paired.deviceId)
        XCTAssertEqual(receipt.fileName, "sample.txt")
        XCTAssertEqual(receipt.fileSize, 14)
        XCTAssertEqual(receipt.sha256Hex.count, 64)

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
}
