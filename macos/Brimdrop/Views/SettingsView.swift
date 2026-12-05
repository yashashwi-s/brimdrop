import SwiftUI

struct SettingsView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager
    @State private var navigator = SettingsNavigator.shared

    var body: some View {
        TabView(selection: $navigator.selectedTab) {
            GeneralSettingsView(bridge: bridge)
                .tabItem {
                    Label("General", systemImage: "gearshape")
                }
                .tag(SettingsNavigator.Tab.general)

            DevicesView(bridge: bridge)
                .tabItem {
                    Label("Phone", systemImage: "iphone")
                }
                .tag(SettingsNavigator.Tab.phone)

            PaywallView(store: store)
                .tabItem {
                    Label("Pro", systemImage: "checkmark.seal")
                }
                .tag(SettingsNavigator.Tab.pro)

            AdvancedSettingsView(bridge: bridge)
                .tabItem {
                    Label("Advanced", systemImage: "slider.horizontal.3")
                }
                .tag(SettingsNavigator.Tab.advanced)
        }
        .frame(width: 520, height: 480)
    }
}

private struct GeneralSettingsView: View {
    @Bindable var bridge: CoreBridge

    var body: some View {
        Form {
            Section("Sync") {
                Toggle(
                    "Share clipboard automatically",
                    isOn: Binding(
                        get: { bridge.clipboardWatcher.isEnabled },
                        set: { bridge.clipboardWatcher.isEnabled = $0 }
                    )
                )

                Toggle(
                    "Accept files from your phone without asking",
                    isOn: Binding(
                        get: { bridge.displayedTrustedAutoAccept },
                        set: { bridge.setTrustedAutoAccept($0) }
                    )
                )
            }

            Section("Files") {
                LabeledContent("Save received files to") {
                    HStack(spacing: Brim.sp8) {
                        Text(URL(fileURLWithPath: bridge.receivedFilesDir).lastPathComponent)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .help(bridge.receivedFilesDir)

                        Button("Show in Finder") {
                            bridge.revealInFinder(path: bridge.receivedFilesDir)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }
            }
        }
        .formStyle(.grouped)
    }
}
