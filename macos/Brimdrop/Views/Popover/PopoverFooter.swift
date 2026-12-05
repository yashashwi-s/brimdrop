import AppKit
import SwiftUI

struct PopoverFooter: View {
    @Bindable var store: StoreManager
    @Environment(\.openSettings) private var openSettings

    var body: some View {
        HStack {
            if !store.isProUnlocked {
                Button("Upgrade to Pro") {
                    SettingsNavigator.shared.open(tab: .pro, using: openSettings)
                }
                .buttonStyle(.plain)
                .font(.callout.weight(.medium))
                .foregroundStyle(Brim.accentText)
            }

            Spacer()

            Menu {
                Button("Settings…") {
                    SettingsNavigator.shared.open(tab: .general, using: openSettings)
                }
                .keyboardShortcut(",", modifiers: .command)

                Button("Pair Another Phone…") {
                    SettingsNavigator.shared.open(tab: .phone, startPairing: true, using: openSettings)
                }

                Button("About Brimdrop") {
                    NSApp.activate(ignoringOtherApps: true)
                    NSApp.orderFrontStandardAboutPanel(nil)
                }

                Divider()

                Button("Quit Brimdrop") {
                    NSApp.terminate(nil)
                }
                .keyboardShortcut("q", modifiers: .command)
            } label: {
                Image(systemName: "gearshape")
                    .font(.system(size: 13))
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .frame(width: 28, height: 28)
            .help("Settings & More")
        }
        .padding(.horizontal, Brim.sp16)
        .padding(.vertical, Brim.sp8)
    }
}
