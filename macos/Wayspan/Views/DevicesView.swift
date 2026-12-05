import SwiftUI

struct DevicesView: View {
    @Bindable var bridge: CoreBridge

    @State private var showingPairingSheet = false
    @State private var devicePendingRevoke: PairedDeviceRecord?
    @State private var errorMessage: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Paired Android Devices")
                        .font(.title3.weight(.semibold))
                    Text("Each device authenticates using its pinned Ed25519 NodeId and replay-protected session key.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    showingPairingSheet = true
                } label: {
                    Label("Pair Device", systemImage: "qrcode")
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }

            if let errorMessage {
                Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            if bridge.displayedDevices.isEmpty {
                ContentUnavailableView(
                    "No Paired Devices",
                    systemImage: "iphone.slash",
                    description: Text("Click Pair Device to generate a single-use QR code, or turn on Demo Mode in General Settings.")
                )
            } else {
                List(bridge.displayedDevices) { device in
                    HStack(alignment: .center, spacing: 12) {
                        Image(systemName: "smartphone")
                            .font(.title2)
                            .foregroundStyle(Color.accentColor)
                            .frame(width: 28)

                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(device.deviceName)
                                    .font(.headline)
                                if bridge.isDemoMode {
                                    Text("Demo")
                                        .font(.caption2.weight(.semibold))
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 1)
                                        .background(Color.purple.opacity(0.18), in: Capsule())
                                        .foregroundStyle(.purple)
                                }
                                if !device.revoked {
                                    Text("Trusted")
                                        .font(.caption2.weight(.semibold))
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 1)
                                        .background(Color.green.opacity(0.16), in: Capsule())
                                        .foregroundStyle(.green)
                                }
                            }

                            Text("NodeId: \(device.shortNodeFingerprint)")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)

                            HStack(spacing: 12) {
                                Text("Paired \(device.pairedDate, style: .relative) ago")
                                Text("Last seen \(device.lastSeenDate, style: .relative) ago")
                            }
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                        }

                        Spacer()

                        Button(role: .destructive) {
                            devicePendingRevoke = device
                        } label: {
                            Text("Revoke")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.inset(alternatesRowBackgrounds: true))
            }
        }
        .padding(16)
        .sheet(isPresented: $showingPairingSheet) {
            PairingSheetView(bridge: bridge, isModal: true)
                .frame(width: 440, height: 540)
        }
        .confirmationDialog(
            "Revoke \(devicePendingRevoke?.deviceName ?? "Device")?",
            isPresented: Binding(
                get: { devicePendingRevoke != nil },
                set: { if !$0 { devicePendingRevoke = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("Revoke Session", role: .destructive) {
                if let device = devicePendingRevoke {
                    do {
                        try bridge.revokeDevice(deviceId: device.deviceId)
                        errorMessage = nil
                    } catch {
                        errorMessage = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
                    }
                }
                devicePendingRevoke = nil
            }
            Button("Cancel", role: .cancel) {
                devicePendingRevoke = nil
            }
        } message: {
            Text("This immediately disconnects the device and invalidates its session token. You can pair it again later with a fresh QR code.")
        }
    }
}
