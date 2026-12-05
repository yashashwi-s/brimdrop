import AppKit
import SwiftUI

/// Lightweight cross-scene navigation router so the menu-bar popover can open Settings
/// directly to a specific tab (Pro or Phone + Pairing) without fragile `.sheet` modals on `MenuBarExtra`.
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

    func open(tab: Tab, startPairing: Bool = false, using openSettings: OpenSettingsAction) {
        selectedTab = tab
        shouldPresentPairingSheet = startPairing
        NSApp.activate(ignoringOtherApps: true)
        openSettings()
    }
}
