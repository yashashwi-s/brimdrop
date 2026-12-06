import AppKit
import SwiftUI

struct UnpairedView: View {
    @Bindable var bridge: CoreBridge

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: 14) {
                BrimBrandMark(size: 40)

                VStack(spacing: 4) {
                    Text("Pair your Android phone")
                        .font(.system(size: 15, weight: .semibold))
                        .tracking(-0.2)
                        .foregroundStyle(.primary)

                    Text("Open Brimdrop on your phone and scan this QR code.")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }

                PairingQRView(bridge: bridge)
                    .padding(.top, 2)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 18)

            BrimDivider()

            HStack {
                Text("Brimdrop")
                    .font(.system(size: 11.5))
                    .foregroundStyle(.tertiary)

                Spacer()

                Button {
                    SettingsNavigator.shared.open(tab: .general)
                } label: {
                    Image(systemName: "gearshape")
                        .font(.system(size: 12.5, weight: .medium))
                }
                .buttonStyle(BrimIconButtonStyle(size: 26))
                .help("Settings (⌘,)")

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
        .frame(width: Brim.popoverWidth)
        .background(.regularMaterial)
    }
}
