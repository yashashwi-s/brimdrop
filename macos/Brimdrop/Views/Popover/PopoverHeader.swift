import SwiftUI

struct PopoverHeader: View {
    @Bindable var bridge: CoreBridge
    let device: PairedDeviceRecord
    let transientFeedback: String?
    let isConnected: Bool

    @State private var isReconnecting = false

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: Brim.sp12) {
                ZStack {
                    Circle()
                        .fill(Brim.fillQuiet)
                        .frame(width: 32, height: 32)
                    Image(systemName: "iphone")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(isConnected ? .primary : .secondary)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(device.deviceName)
                        .font(.headline)
                        .foregroundStyle(.primary)
                        .lineLimit(1)

                    Text(statusSubtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }

                Spacer(minLength: Brim.sp8)

                HStack(spacing: Brim.sp4) {
                    Button {
                        bridge.ringPhone(stop: bridge.displayedIsRinging)
                    } label: {
                        Image(systemName: bridge.displayedIsRinging ? "bell.slash.fill" : "bell")
                            .font(.system(size: 13))
                    }
                    .buttonStyle(BrimIconButtonStyle(isTinted: bridge.displayedIsRinging))
                    .disabled(!isConnected && !bridge.displayedIsRinging)
                    .help(bridge.displayedIsRinging ? "Stop ringing" : "Ring phone")

                    Menu {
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

                        Divider()

                        Button {
                            bridge.setTrustedAutoAccept(!bridge.displayedTrustedAutoAccept)
                        } label: {
                            if bridge.displayedTrustedAutoAccept {
                                Label("Accept files automatically", systemImage: "checkmark")
                            } else {
                                Text("Accept files automatically")
                            }
                        }
                    } label: {
                        Image(systemName: "ellipsis")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 28, height: 28)
                    }
                    .menuStyle(.borderlessButton)
                    .menuIndicator(.hidden)
                    .frame(width: 28, height: 28)
                    .help("More phone controls")
                }
            }
            .padding(.horizontal, Brim.sp16)
            .frame(height: 52)

            if bridge.displayedIsRinging {
                BrimDivider()
                HStack(spacing: Brim.sp8) {
                    Image(systemName: "bell.and.waves.left.and.right.fill")
                        .font(.system(size: 12))
                        .foregroundStyle(Brim.danger)

                    Text("Ringing \(device.deviceName)…")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)

                    Spacer()

                    Button("Stop") {
                        bridge.ringPhone(stop: true)
                    }
                    .buttonStyle(.plain)
                    .font(.callout.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Brim.danger, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                }
                .padding(.horizontal, Brim.sp16)
                .padding(.vertical, Brim.sp8)
                .background(Brim.danger.opacity(0.08))
            }

            if !isConnected && !bridge.displayedIsRinging {
                BrimDivider()
                HStack(spacing: Brim.sp8) {
                    Text("Make sure Brimdrop is open on your phone.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)

                    Spacer(minLength: Brim.sp8)

                    Button {
                        guard !isReconnecting else { return }
                        isReconnecting = true
                        Task {
                            defer { isReconnecting = false }
                            _ = try? await bridge.connectDevice(deviceId: device.deviceId)
                        }
                    } label: {
                        if isReconnecting {
                            ProgressView()
                                .controlSize(.mini)
                        } else {
                            Text("Try Again")
                                .font(.subheadline.weight(.medium))
                        }
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(isReconnecting)
                }
                .padding(.horizontal, Brim.sp16)
                .padding(.vertical, Brim.sp8)
                .background(Brim.fillQuiet)
            }
        }
    }

    private var statusSubtitle: String {
        if let transientFeedback, !transientFeedback.isEmpty {
            return transientFeedback
        }
        switch bridge.displayedConnectionStatus.state {
        case .connected:
            if let telemetry = bridge.displayedTelemetry {
                let bolt = telemetry.isCharging ? " ⚡︎" : ""
                return "Connected · \(telemetry.batteryPercent)%\(bolt)"
            }
            return "Connected"
        case .connecting:
            return "Connecting…"
        case .reconnecting:
            return "Reconnecting…"
        case .idle, .stopped:
            return "Not connected"
        }
    }
}
