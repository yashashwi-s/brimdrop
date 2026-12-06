import AppKit
import SwiftUI

struct PopoverFooter: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager
    let isConnected: Bool

    var body: some View {
        HStack(spacing: 8) {
            if !store.isProUnlocked {
                Button {
                    SettingsNavigator.shared.open(tab: .pro)
                } label: {
                    HStack(spacing: 3) {
                        Text("Upgrade to Pro")
                            .font(.system(size: 11.5, weight: .medium))
                        Image(systemName: "arrow.up.right")
                            .font(.system(size: 9.5, weight: .medium))
                    }
                    .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            } else {
                Text("Brimdrop Pro")
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
            }

            Spacer()

            Menu {
                Section("Phone Media") {
                    Button {
                        bridge.sendMediaControl(.playPause)
                    } label: {
                        Label("Play / Pause", systemImage: "playpause")
                    }
                    .disabled(!isConnected)

                    Button {
                        bridge.sendMediaControl(.next)
                    } label: {
                        Label("Next Track", systemImage: "forward.end")
                    }
                    .disabled(!isConnected)

                    Button {
                        bridge.sendMediaControl(.previous)
                    } label: {
                        Label("Previous Track", systemImage: "backward.end")
                    }
                    .disabled(!isConnected)
                }

                Divider()

                Toggle(
                    "Accept files automatically",
                    isOn: Binding(
                        get: { bridge.displayedTrustedAutoAccept },
                        set: { bridge.setTrustedAutoAccept($0) }
                    )
                )

                Button {
                    SettingsNavigator.shared.open(tab: .phone, startPairing: true)
                } label: {
                    Label("Pair Another Phone…", systemImage: "qrcode")
                }

                Button("About Brimdrop") {
                    NSApp.activate(ignoringOtherApps: true)
                    NSApp.orderFrontStandardAboutPanel(nil)
                }
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .frame(width: 24, height: 24)
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .frame(width: 24, height: 24)
            .help("Media controls & options")

            Button("Quit") {
                NSApp.terminate(nil)
            }
            .buttonStyle(.plain)
            .font(.system(size: 11.5, weight: .medium))
            .foregroundStyle(.secondary)
            .help("Quit Brimdrop (⌘Q)")
        }
        .padding(.horizontal, 14)
        .frame(height: 36)
    }
}
