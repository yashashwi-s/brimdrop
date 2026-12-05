import XCTest
@testable import Brimdrop

@MainActor
final class DemoModeServiceTests: XCTestCase {
    func testActivatePopulatesPixelDemoSkippedLanAndOtpRedaction() {
        let demo = DemoModeService()
        XCTAssertFalse(demo.isActive)

        demo.activate()
        XCTAssertTrue(demo.isActive)
        XCTAssertEqual(demo.device?.deviceName, "Pixel 9 Pro (Demo)")
        XCTAssertEqual(demo.routes.count, 4)

        // Default demo state showcases LAN Direct skipped -> Tailscale HTTPS active fallback
        XCTAssertEqual(demo.routes.first?.kind, .lanDirect)
        XCTAssertEqual(demo.routes.first?.status, .skipped)
        XCTAssertEqual(demo.activeRoute?.kind, .tailscaleHttps)
        XCTAssertEqual(demo.activeRoute?.status, .active)

        // Includes explicit OTP-redacted privacy indicator
        XCTAssertTrue(demo.notifications.contains(where: { $0.isOtpRedacted }))
        XCTAssertFalse(demo.transfers.isEmpty)
    }

    func testRouteReorderingAndLanToggle() throws {
        let demo = DemoModeService()
        demo.activate()

        // Move irohDirect ahead of Tailscale
        let lanId = demo.routes[0].routeId
        let tsId = demo.routes[1].routeId
        let irohDirectId = demo.routes[2].routeId
        let irohRelayId = demo.routes[3].routeId

        let updated = try demo.reorderRoutes(routeIds: [lanId, irohDirectId, tsId, irohRelayId])
        XCTAssertEqual(updated.map(\.routeId), [lanId, irohDirectId, tsId, irohRelayId])
        // Since LAN is still skipped, highest-priority reachable route (irohDirect) becomes active!
        XCTAssertEqual(demo.activeRoute?.routeId, irohDirectId)

        // Invalid non-permutation must fail
        XCTAssertThrowsError(try demo.reorderRoutes(routeIds: [lanId, irohDirectId]))

        // Restore LAN Wi-Fi -> LAN Direct promoted to active
        demo.toggleLanUnreachable()
        XCTAssertEqual(demo.activeRoute?.kind, .lanDirect)
        XCTAssertEqual(demo.activeRoute?.status, .active)

        // Simulate LAN unreachable again -> skipped & falls back to irohDirect
        demo.toggleLanUnreachable()
        XCTAssertEqual(demo.routes.first(where: { $0.kind == .lanDirect })?.status, .skipped)
        XCTAssertEqual(demo.activeRoute?.routeId, irohDirectId)
    }

    func testScopeToggleBlocksFilesAndAllowsNotificationsThenResumesTransfer() throws {
        let demo = DemoModeService()
        demo.activate()

        let active = try XCTUnwrap(demo.activeRoute)
        _ = try demo.setRoutePermissions(
            routeId: active.routeId,
            perms: FfiRoutePermissions(notifications: true, clipboard: true, files: false)
        )

        // File send blocked by route policy
        do {
            _ = try demo.simulateFileTransfer(fileName: "blocked.zip")
            XCTFail("Expected PermissionDenied when files scope is OFF")
        } catch let error as FfiError {
            guard case .PermissionDenied = error else {
                XCTFail("Expected PermissionDenied, got \(error)")
                return
            }
        }

        // Notifications still succeed while files are disabled
        let beforeNotifs = demo.notifications.count
        try demo.simulateNotificationPair()
        XCTAssertEqual(demo.notifications.count, beforeNotifs + 2)

        // Re-enable files -> interrupted transfer resumes cleanly to Verified (SHA-256 match)
        _ = try demo.setRoutePermissions(
            routeId: active.routeId,
            perms: FfiRoutePermissions(notifications: true, clipboard: true, files: true)
        )
        let interrupted = try demo.simulateFileTransfer(
            fileName: "archive.tar",
            fileSize: 8 * 1024 * 1024,
            startInterrupted: true
        )
        if case .interrupted(let done, let total) = interrupted.status {
            XCTAssertLessThan(done, total)
        } else {
            XCTFail("Expected interrupted status")
        }

        let completed = try demo.resumeInterruptedTransfer(id: interrupted.id)
        XCTAssertEqual(completed.status, .verified)
        XCTAssertEqual(completed.completedChunks, completed.totalChunks)
        XCTAssertEqual(completed.sha256Hex.count, 64)

        // Deactivate purges all synthetic demo state
        demo.deactivate()
        XCTAssertFalse(demo.isActive)
        XCTAssertNil(demo.device)
        XCTAssertTrue(demo.routes.isEmpty)
        XCTAssertTrue(demo.notifications.isEmpty)
    }

    func testKillerCompanionFeaturesReplyDismissRingUrlMediaPhotosAndDiagnostics() throws {
        let demo = DemoModeService()
        demo.activate()

        // Live phone battery telemetry & recent photos strip populated
        XCTAssertEqual(demo.telemetry?.batteryPercent, 84)
        XCTAssertEqual(demo.telemetry?.isCharging, true)
        XCTAssertEqual(demo.recentMedia.count, 5)

        // Inline reply removes handled notification
        let slackId = try XCTUnwrap(demo.notifications.first(where: { !$0.isOtpRedacted })?.id)
        try demo.replyToNotification(id: slackId, replyText: "Sounds great!")
        XCTAssertFalse(demo.notifications.contains(where: { $0.id == slackId }))

        // Dismiss syncs & removes notification
        let calId = try XCTUnwrap(demo.notifications.first(where: { !$0.isOtpRedacted })?.id)
        try demo.dismissNotification(id: calId)
        XCTAssertFalse(demo.notifications.contains(where: { $0.id == calId }))

        // Ring phone toggle
        XCTAssertFalse(demo.isRingingPhone)
        demo.ringPhone(stop: false)
        XCTAssertTrue(demo.isRingingPhone)
        demo.ringPhone(stop: true)
        XCTAssertFalse(demo.isRingingPhone)

        // Open URL allowlist accepts https and rejects javascript:
        try demo.openUrl("https://brimdrop.app")
        XCTAssertThrowsError(try demo.openUrl("javascript:alert(1)"))

        // Media remote & recent photo pull
        demo.sendMediaControl(.playPause)
        XCTAssertEqual(demo.mediaStatusLabel, "Playing")
        let pulled = try demo.pullRecentMedia(mediaId: "demo-img-1")
        XCTAssertEqual(pulled.fileName, "PXL_2041.jpg")
        XCTAssertEqual(pulled.status, .verified)

        // Zero-PII diagnostics
        let diag = demo.exportDiagnosticsJson()
        XCTAssertTrue(diag.contains("\"pii_free\":true"))
        XCTAssertFalse(diag.contains("Sounds great!"))
    }

    func testDemoModeGeneratesRealDecodableRecentPhotoThumbnails() {
        let demo = DemoModeService()
        demo.activate()

        XCTAssertEqual(demo.recentMedia.count, 5)
        for media in demo.recentMedia {
            XCTAssertFalse(media.thumbnailB64.isEmpty, "Missing base64 thumbnail for \(media.fileName)")
            let image = BrimdropThumbnailDecoder.decodeImage(fromBase64: media.thumbnailB64)
            XCTAssertNotNil(image, "Failed to decode thumbnail for \(media.fileName)")
            XCTAssertGreaterThan(image?.size.width ?? 0, 0)
            XCTAssertGreaterThan(image?.size.height ?? 0, 0)
        }
    }

    func testCustomMenuBarTemplateIconRendersNonZeroAcrossStates() {
        let states: [(FfiConnectionState, Bool)] = [
            (.idle, false),
            (.connected, false),
            (.connecting, false),
            (.reconnecting, false),
            (.stopped, false),
            (.connected, true),
        ]

        for (state, demo) in states {
            let icon = BrimdropMenuBarIcon.render(state: state, isDemoMode: demo)
            XCTAssertTrue(icon.isTemplate, "Menu-bar icon must be a monochrome template image")
            XCTAssertEqual(icon.size.width, 18)
            XCTAssertEqual(icon.size.height, 18)
            XCTAssertNotNil(icon.tiffRepresentation)
            XCTAssertGreaterThan(icon.tiffRepresentation?.count ?? 0, 0)
        }
    }
}
