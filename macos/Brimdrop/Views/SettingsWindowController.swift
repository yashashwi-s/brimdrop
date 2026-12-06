import AppKit
import SwiftUI

/// Dedicated native macOS Settings window (`680×500`) with full-size content view,
/// transparent titlebar for the vibrancy sidebar, and instant activation from `NSPopover`.
@MainActor
final class SettingsWindowController: NSWindowController, NSWindowDelegate {
    private var hasPositionedInitially = false

    init(bridge: CoreBridge, store: StoreManager) {
        let hostingController = NSHostingController(
            rootView: SettingsView(bridge: bridge, store: store)
        )
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 680, height: 500),
            styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        window.title = "Brimdrop Settings"
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.isMovableByWindowBackground = true
        window.isReleasedWhenClosed = false
        window.minSize = NSSize(width: 640, height: 460)
        window.maxSize = NSSize(width: 960, height: 760)
        window.collectionBehavior = [.moveToActiveSpace]
        window.contentViewController = hostingController
        window.setContentSize(NSSize(width: 680, height: 500))

        super.init(window: window)
        window.delegate = self
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func showSettings() {
        guard let window else { return }
        if !hasPositionedInitially {
            window.center()
            hasPositionedInitially = true
        }
        NSApp.activate(ignoringOtherApps: true)
        showWindow(nil)
        window.makeKeyAndOrderFront(nil)
    }
}
