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

    private var statusColor: Color {
        switch connectionState {
        case .connected:
            return Brim.emerald
        case .connecting, .reconnecting:
            return Brim.amber
        case .idle, .stopped:
            return .secondary
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 11) {
                deviceAvatar

                VStack(alignment: .leading, spacing: 4) {
                    Text(device.deviceName)
                        .font(.system(size: 14, weight: .semibold))
                        .tracking(-0.2)
                        .foregroundStyle(.primary)
                        .lineLimit(1)

                    HStack(spacing: 6) {
                        routeStatusPill

                        if isConnected, let telemetry = bridge.displayedTelemetry {
                            batteryPill(telemetry: telemetry)
                        }
                    }
                }

                Spacer(minLength: 4)

                HStack(spacing: 4) {
                    Button {
                        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                        bridge.ringPhone(stop: bridge.displayedIsRinging)
                    } label: {
                        Image(systemName: bridge.displayedIsRinging ? "bell.slash.fill" : "bell")
                            .font(.system(size: 13, weight: .medium))
                    }
                    .buttonStyle(BrimIconButtonStyle(isTinted: bridge.displayedIsRinging, activeTint: Brim.danger))
                    .disabled(!isConnected && !bridge.displayedIsRinging)
                    .help(bridge.displayedIsRinging ? "Stop ringing" : "Ring \(device.deviceName)")

                    Button {
                        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                        withAnimation(Brim.snap(reduceMotion: reduceMotion)) {
                            bridge.isPopoverPinned.toggle()
                        }
                    } label: {
                        Image(systemName: bridge.isPopoverPinned ? "pin.fill" : "pin")
                            .font(.system(size: 12.5, weight: .medium))
                            .rotationEffect(.degrees(bridge.isPopoverPinned ? 0 : 25))
                    }
                    .buttonStyle(BrimIconButtonStyle(isTinted: bridge.isPopoverPinned, activeTint: Brim.accent))
                    .help(
                        bridge.isPopoverPinned
                            ? "Unpin window"
                            : "Pin window open for dragging files from Finder"
                    )

                    Button {
                        SettingsNavigator.shared.open(tab: .general)
                    } label: {
                        Image(systemName: "gearshape")
                            .font(.system(size: 13, weight: .medium))
                    }
                    .buttonStyle(BrimIconButtonStyle())
                    .help("Settings (⌘,)")
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)

            if bridge.displayedIsRinging {
                BrimDivider()
                ringingAlertStrip
            }

            if !isConnected && !bridge.displayedIsRinging {
                BrimDivider()
                offlineReconnectStrip
            }
        }
    }

    // MARK: - Subcomponents

    private var deviceAvatar: some View {
        ZStack(alignment: .bottomTrailing) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Brim.surfaceCardElevated)
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(
                        LinearGradient(
                            colors: [Brim.specularTop, Brim.borderSubtle],
                            startPoint: .top,
                            endPoint: .bottom
                        ),
                        lineWidth: 0.75
                    )
                Image(systemName: "iphone")
                    .font(.system(size: 15, weight: .medium))
                    .foregroundStyle(isConnected ? .primary : .secondary)
            }
            .frame(width: 36, height: 36)

            BrimPulsingDot(
                color: statusColor,
                size: 7.5,
                isPulsing: connectionState == .connected || connectionState == .connecting || connectionState == .reconnecting
            )
            .background {
                Circle()
                    .fill(Color(nsColor: .windowBackgroundColor))
                    .frame(width: 11, height: 11)
            }
            .offset(x: 4, y: 4)
        }
    }

    private var routeStatusPill: some View {
        let icon: String
        let text: String
        let fg: Color
        let bg: Color

        switch connectionState {
        case .connected:
            let route = bridge.activeRoute
            icon = route?.kind.systemImage ?? "wifi"
            if let rtt = route?.formattedLatency {
                text = "\(route?.kind.plainName ?? "Connected") · \(rtt)"
            } else {
                text = route?.kind.plainName ?? "Connected"
            }
            fg = Brim.emerald
            bg = Brim.emerald.opacity(0.13)

        case .connecting:
            icon = "arrow.triangle.2.circlepath"
            text = "Connecting…"
            fg = Brim.amber
            bg = Brim.amber.opacity(0.13)

        case .reconnecting:
            icon = "arrow.triangle.2.circlepath"
            text = "Reconnecting…"
            fg = Brim.amber
            bg = Brim.amber.opacity(0.13)

        case .idle, .stopped:
            icon = "wifi.slash"
            text = "Offline"
            fg = .secondary
            bg = Brim.fillQuiet
        }

        return HStack(spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 9.5, weight: .semibold))
            Text(text)
                .font(.system(size: 10.5, weight: .semibold).monospacedDigit())
                .contentTransition(.numericText())
                .lineLimit(1)
        }
        .foregroundStyle(fg)
        .padding(.horizontal, 7)
        .frame(height: 19)
        .background(bg, in: Capsule())
    }

    private func batteryPill(telemetry: DeviceTelemetryRecord) -> some View {
        let pct = Int(telemetry.batteryPercent)
        let symbolName: String
        if telemetry.isCharging {
            symbolName = "battery.100.bolt"
        } else if pct >= 85 {
            symbolName = "battery.100"
        } else if pct >= 60 {
            symbolName = "battery.75"
        } else if pct >= 35 {
            symbolName = "battery.50"
        } else if pct >= 15 {
            symbolName = "battery.25"
        } else {
            symbolName = "battery.0"
        }

        let tint: Color
        if telemetry.isCharging {
            tint = Brim.emerald
        } else if pct <= 15 {
            tint = Brim.danger
        } else {
            tint = .secondary
        }

        return HStack(spacing: 3) {
            Image(systemName: symbolName)
                .font(.system(size: 10.5, weight: .medium))
                .foregroundStyle(tint)
            Text("\(pct)%")
                .font(.system(size: 10.5, weight: .medium).monospacedDigit())
                .foregroundStyle(pct <= 15 ? Brim.danger : .secondary)
                .contentTransition(.numericText())
        }
        .padding(.horizontal, 6)
        .frame(height: 19)
        .background(Brim.fillQuiet, in: Capsule())
    }

    private var ringingAlertStrip: some View {
        HStack(spacing: 8) {
            Image(systemName: "bell.and.waves.left.and.right.fill")
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundStyle(Brim.danger)

            Text("Ringing \(device.deviceName)…")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(.primary)
                .lineLimit(1)

            Spacer(minLength: 6)

            Button("Stop Ringing") {
                bridge.ringPhone(stop: true)
            }
            .buttonStyle(.plain)
            .font(.system(size: 11.5, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 10)
            .frame(height: 24)
            .background(Brim.danger, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(Brim.danger.opacity(0.10))
    }

    private var offlineReconnectStrip: some View {
        HStack(spacing: 8) {
            Image(systemName: "antenna.radiowaves.left.and.right.slash")
                .font(.system(size: 11.5))
                .foregroundStyle(.secondary)

            Text("Open Brimdrop on \(device.deviceName) to connect.")
                .font(.system(size: 11.5))
                .foregroundStyle(.secondary)
                .lineLimit(1)

            Spacer(minLength: 6)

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
            .buttonStyle(BrimPillButtonStyle(tone: .accent, compact: true))
            .disabled(isReconnecting)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(Brim.surfaceWell)
    }
}
