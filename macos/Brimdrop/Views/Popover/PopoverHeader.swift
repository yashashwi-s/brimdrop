import AppKit
import SwiftUI

struct PopoverHeader: View {
    @Bindable var bridge: CoreBridge
    let device: PairedDeviceRecord
    let isConnected: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isReconnecting = false

    private var connectionState: FfiConnectionState {
        bridge.displayedConnectionStatus.state
    }

    private var statusDotColor: Color {
        switch connectionState {
        case .connected:
            return Brim.statusOnline
        case .connecting, .reconnecting:
            return Brim.statusWarning
        case .idle, .stopped:
            return Color.primary.opacity(0.26)
        }
    }

    private var statusLineText: String {
        if bridge.displayedIsRinging {
            return "Ringing…"
        }
        switch connectionState {
        case .connected:
            var parts: [String] = []
            if let route = bridge.activeRoute {
                parts.append(route.kind.plainName)
                if let rtt = route.formattedLatency {
                    parts.append(rtt)
                }
            } else {
                parts.append("Connected")
            }
            if let telemetry = bridge.displayedTelemetry {
                let bolt = telemetry.isCharging ? " ⚡︎" : ""
                parts.append("\(telemetry.batteryPercent)%\(bolt)")
            }
            return parts.joined(separator: " · ")

        case .connecting:
            return "Connecting…"

        case .reconnecting:
            return "Reconnecting…"

        case .idle, .stopped:
            return "Offline"
        }
    }

    var body: some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(Brim.surfaceWell)
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(Brim.hairline, lineWidth: 0.5)
                Image(systemName: "iphone")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(isConnected ? .primary : .secondary)
            }
            .frame(width: 32, height: 32)

            VStack(alignment: .leading, spacing: 2) {
                Text(device.deviceName)
                    .font(.system(size: 13.5, weight: .semibold))
                    .tracking(-0.15)
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                HStack(spacing: 5) {
                    Circle()
                        .fill(bridge.displayedIsRinging ? Brim.danger : statusDotColor)
                        .frame(width: 6, height: 6)

                    Text(statusLineText)
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundStyle(bridge.displayedIsRinging ? Brim.danger : .secondary)
                        .contentTransition(.numericText())
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }

            Spacer(minLength: 6)

            HStack(spacing: 3) {
                // In-place morphing control: Ring -> Stop (when ringing) or Reconnect (when offline).
                // Zero vertical layout shift!
                if bridge.displayedIsRinging {
                    Button {
                        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                        bridge.ringPhone(stop: true)
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "bell.slash.fill")
                                .font(.system(size: 10.5, weight: .medium))
                            Text("Stop")
                        }
                    }
                    .buttonStyle(BrimPillButtonStyle(tone: .destructive, compact: true))
                    .help("Stop ringing \(device.deviceName)")
                } else if !isConnected {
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
                                .frame(width: 48)
                        } else {
                            Text("Reconnect")
                        }
                    }
                    .buttonStyle(BrimPillButtonStyle(compact: true))
                    .disabled(isReconnecting)
                    .help("Reconnect to \(device.deviceName)")
                } else {
                    Button {
                        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                        bridge.ringPhone(stop: false)
                    } label: {
                        Image(systemName: "bell")
                            .font(.system(size: 12.5, weight: .medium))
                    }
                    .buttonStyle(BrimIconButtonStyle())
                    .help("Ring \(device.deviceName)")
                }

                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    withAnimation(Brim.snap(reduceMotion: reduceMotion)) {
                        bridge.isPopoverPinned.toggle()
                    }
                } label: {
                    Image(systemName: bridge.isPopoverPinned ? "pin.fill" : "pin")
                        .font(.system(size: 12, weight: .medium))
                        .rotationEffect(.degrees(bridge.isPopoverPinned ? 0 : 25))
                }
                .buttonStyle(BrimIconButtonStyle(isActive: bridge.isPopoverPinned))
                .help(
                    bridge.isPopoverPinned
                        ? "Unpin window"
                        : "Pin window open for dragging files from Finder"
                )

                Button {
                    SettingsNavigator.shared.open(tab: .general)
                } label: {
                    Image(systemName: "gearshape")
                        .font(.system(size: 12.5, weight: .medium))
                }
                .buttonStyle(BrimIconButtonStyle())
                .help("Settings (⌘,)")
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 56)
        .animation(Brim.fade(reduceMotion: reduceMotion), value: bridge.displayedIsRinging)
        .animation(Brim.fade(reduceMotion: reduceMotion), value: isConnected)
    }
}
