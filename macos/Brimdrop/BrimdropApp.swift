import AppKit
import SwiftUI

@main
struct BrimdropApp: App {
    @State private var bridge: CoreBridge
    @State private var store: StoreManager

    private static var isRunningUnderXCTest: Bool {
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
    }

    init() {
        let runningTests = Self.isRunningUnderXCTest
        let coreBridge = CoreBridge(enableSystemObservers: !runningTests)
        let storeManager = StoreManager()

        _bridge = State(initialValue: coreBridge)
        _store = State(initialValue: storeManager)

        if !runningTests {
            storeManager.startObservingTransactions()
            Task { @MainActor in
                await coreBridge.start(localOnly: false)
            }
        }
    }

    var body: some Scene {
        MenuBarExtra {
            MenuBarPopoverView(bridge: bridge, store: store)
        } label: {
            Image(nsImage: bridge.menuBarIcon)
                .accessibilityLabel("Brimdrop")
        }
        .menuBarExtraStyle(.window)

        Settings {
            SettingsView(bridge: bridge, store: store)
        }
    }
}
