import AppKit
import SwiftUI

/// Cross-surface navigation router allowing the menu-bar popover, right-click menu,
/// and keyboard shortcuts to open the dedicated Settings window to any pane cleanly.
@MainActor
@Observable
final class SettingsNavigator {
    enum Tab: Hashable {
        case general
        case phone
        case pro
        case advanced
    }

    static let shared = SettingsNavigator()

    var selectedTab: Tab = .general
    var shouldPresentPairingSheet: Bool = false

    @ObservationIgnored
    var openHandler: (() -> Void)?

    func open(tab: Tab, startPairing: Bool = false) {
        selectedTab = tab
        shouldPresentPairingSheet = startPairing
        NSApp.activate(ignoringOtherApps: true)
        openHandler?()
    }

    func open(tab: Tab, startPairing: Bool = false, using openSettings: OpenSettingsAction) {
        selectedTab = tab
        shouldPresentPairingSheet = startPairing
        NSApp.activate(ignoringOtherApps: true)
        if let openHandler {
            openHandler()
        } else {
            openSettings()
        }
    }
}
