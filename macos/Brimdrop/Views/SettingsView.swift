import SwiftUI

struct SettingsView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager

    var body: some View {
        TabView {
            RoutesSettingsView(bridge: bridge)
                .tabItem {
                    Label("Routes", systemImage: "arrow.triangle.branch")
                }

            DevicesView(bridge: bridge)
                .tabItem {
                    Label("Devices", systemImage: "iphone")
                }

            PairingSheetView(bridge: bridge, isModal: false)
                .tabItem {
                    Label("Pair", systemImage: "qrcode")
                }

            PaywallView(store: store, isModal: false)
                .tabItem {
                    Label("License", systemImage: "crown")
                }

            GeneralSettingsView(bridge: bridge, store: store)
                .tabItem {
                    Label("General", systemImage: "gearshape")
                }
        }
        .frame(width: 640, height: 520)
    }
}

private struct GeneralSettingsView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager
    @State private var clipboardAutoSync: Bool = true

    var body: some View {
        Form {
            Section("App Review Demo Mode") {
                Toggle(
                    "Enable Demo Mode (Offline Pixel 9 Pro Simulation)",
                    isOn: Binding(
                        get: { bridge.isDemoMode },
                        set: { enabled in
                            if enabled {
                                bridge.enableDemoMode()
                            } else {
                                bridge.disableDemoMode()
                            }
                            store.setDemoModeActive(enabled)
                        }
                    )
                )
                Text("Evaluates route priority reordering, LAN-skipped failover, per-route permission enforcement, OTP-redacted notification policy, clipboard sync, and SHA-256 resumable transfers without a physical Android phone.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section("Clipboard Sync") {
                Toggle("Automatically sync local clipboard changes to active Android device", isOn: $clipboardAutoSync)
                    .onChange(of: clipboardAutoSync) { _, newValue in
                        bridge.clipboardWatcher.isEnabled = newValue
                    }
                Text("SHA-256 loop prevention ensures clipboard updates received from Android are never echoed back. Enforces the active route's Clipboard permission.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section("Embedded Rust + iroh Engine") {
                LabeledContent("Status", value: bridge.displayedConnectionStatus.state.displayLabel)
                LabeledContent("Local Ed25519 NodeId") {
                    Text(bridge.localNodeId().isEmpty ? "Not initialized" : bridge.localNodeId())
                        .font(.caption.monospaced())
                        .textSelection(.enabled)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                LabeledContent("Received Files Folder") {
                    HStack(spacing: 6) {
                        Text(bridge.receivedFilesDir)
                            .font(.caption2.monospaced())
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                        Button("Show") {
                            bridge.revealInFinder(path: bridge.receivedFilesDir)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)
                    }
                }

                HStack {
                    Button {
                        Task { _ = try? await bridge.runLoopbackSelfTest() }
                    } label: {
                        HStack(spacing: 6) {
                            if bridge.isRunningSelftest {
                                ProgressView().controlSize(.mini)
                            }
                            Text("Run 16 MiB iroh QUIC Loopback Self-Test")
                        }
                    }
                    .disabled(bridge.isRunningSelftest)

                    if let report = bridge.latestSelftestReport {
                        Text(report.passed ? "PASS (\(String(format: "%.1f", report.throughputMbps)) MB/s, \(report.reconnectMs) ms)" : "FAIL")
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .contentTransition(.numericText())
                            .foregroundStyle(report.passed ? BrimdropPalette.emerald : BrimdropPalette.crimson)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .padding(12)
    }
}
