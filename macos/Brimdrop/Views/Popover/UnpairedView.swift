import AppKit
import SwiftUI

struct UnpairedView: View {
    @Bindable var bridge: CoreBridge
    @Environment(\.openSettings) private var openSettings

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: Brim.sp12) {
                BrimBrandMark(size: 40)

                VStack(spacing: Brim.sp4) {
                    Text("Connect your Android phone")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.primary)

                    Text("Open Brimdrop on your phone and scan this code.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }

                PairingQRView(bridge: bridge)
                    .padding(.top, Brim.sp4)
            }
            .padding(.horizontal, Brim.sp16)
            .padding(.vertical, Brim.sp16)

            BrimDivider()

            HStack {
                Text("Brimdrop")
                    .font(.subheadline)
                    .foregroundStyle(.tertiary)

                Spacer()

                Menu {
                    Button("Settings…") {
                        SettingsNavigator.shared.open(tab: .general, using: openSettings)
                    }
                    .keyboardShortcut(",", modifiers: .command)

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
                .help("Settings & Quit")
            }
            .padding(.horizontal, Brim.sp16)
            .padding(.vertical, Brim.sp8)
        }
        .frame(width: Brim.popoverWidth)
    }
}
