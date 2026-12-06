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
                    HStack(spacing: 4) {
                        Text("Brimdrop Pro")
                            .font(.system(size: 11.5, weight: .semibold))
                        Image(systemName: "arrow.up.right")
                            .font(.system(size: 9.5, weight: .bold))
                    }
                    .foregroundStyle(Brim.accentText)
                    .padding(.horizontal, 8)
                    .frame(height: 24)
                    .background(Brim.accent.opacity(0.11), in: Capsule())
                    .overlay {
                        Capsule()
                            .strokeBorder(Brim.accent.opacity(0.24), lineWidth: 0.5)
                    }
                }
                .buttonStyle(.plain)
            } else {
                HStack(spacing: 5) {
                    Image(systemName: "checkmark.seal.fill")
                        .font(.system(size: 11))
                        .foregroundStyle(Brim.emerald)
                    Text("Brimdrop Pro")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                }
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
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .frame(width: 26, height: 24)
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .frame(width: 26, height: 24)
            .help("Media controls & options")

            Button {
                NSApp.terminate(nil)
            } label: {
                Text("Quit")
                    .font(.system(size: 11.5, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(BrimPillButtonStyle(compact: true))
            .help("Quit Brimdrop (⌘Q)")
        }
        .padding(.horizontal, 12)
        .frame(height: 38)
    }
}
