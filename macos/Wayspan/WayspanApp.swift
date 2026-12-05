import AppKit
import SwiftUI

@main
struct WayspanApp: App {
    @State private var bridge: CoreBridge
    @State private var store: StoreManager

    private static var isRunningUnderXCTest: Bool {
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
    }

    private static var launchedWithDemoModeFlag: Bool {
        ProcessInfo.processInfo.arguments.contains("--demo-mode")
    }

    init() {
        let runningTests = Self.isRunningUnderXCTest
        let coreBridge = CoreBridge(enableSystemObservers: !runningTests)
        let storeManager = StoreManager()

        if Self.launchedWithDemoModeFlag && !runningTests {
            coreBridge.enableDemoMode()
            storeManager.setDemoModeActive(true)
        }

        _bridge = State(initialValue: coreBridge)
        _store = State(initialValue: storeManager)

        if !runningTests {
            storeManager.startObservingTransactions()
            Task { @MainActor in
                await coreBridge.start()
            }
        }
    }

    var body: some Scene {
        MenuBarExtra("Wayspan", systemImage: bridge.menuBarSymbolName) {
            MenuBarPopoverView(bridge: bridge, store: store)
        }
        .menuBarExtraStyle(.window)

        Settings {
            SettingsView(bridge: bridge, store: store)
        }
    }
}
