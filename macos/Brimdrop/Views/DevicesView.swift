import AppKit
import SwiftUI

struct DevicesView: View {
    @Bindable var bridge: CoreBridge

    @State private var navigator = SettingsNavigator.shared
    @State private var showingPairingSheet = false
    @State private var devicePendingForget: PairedDeviceRecord?
    @State private var connectingDeviceId: String?
    @State private var errorMessage: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            BrimSettingsPaneHeader(
                title: "Phone",
                subtitle: "Manage your paired Android phone, live telemetry, and pairing keys."
            )

            // Paired Phone Hero Card(s)
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Paired Phone")

                if bridge.displayedDevices.isEmpty {
                    emptyPhoneCard
                } else {
                    VStack(spacing: 12) {
                        ForEach(bridge.displayedDevices) { device in
                            PairedPhoneHeroCard(
                                bridge: bridge,
                                device: device,
                                isConnected: isDeviceConnected(device),
                                isConnecting: connectingDeviceId == device.deviceId,
                                activeRoute: isDeviceConnected(device) ? bridge.activeRoute : nil,
                                telemetry: isDeviceConnected(device) ? bridge.displayedTelemetry : nil,
                                onConnect: { connect(device) },
                                onRingToggle: { bridge.ringPhone(stop: bridge.displayedIsRinging) },
                                onForget: { devicePendingForget = device }
                            )
                        }
                    }
                }

                if let errorMessage {
                    HStack(spacing: 6) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.system(size: 11))
                        Text(errorMessage)
                            .font(.system(size: 11.5, weight: .medium))
                    }
                    .foregroundStyle(Brim.danger)
                    .padding(.leading, 4)
                }
            }

            // Pair Another Phone Card
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Add Device")

                BrimSettingsCard {
                    BrimSettingsRow(
                        icon: "qrcode",
                        tint: Brim.accent,
                        title: "Pair Another Android Phone",
                        subtitle: "Show a fresh single-use QR code to link an additional phone."
                    ) {
                        Button("Show QR Code…") {
                            showingPairingSheet = true
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: .accent))
                    }
                }
            }
        }
        .onAppear {
            if navigator.shouldPresentPairingSheet {
                navigator.shouldPresentPairingSheet = false
                showingPairingSheet = true
            }
        }
        .onChange(of: navigator.shouldPresentPairingSheet) { _, shouldPresent in
            if shouldPresent {
                navigator.shouldPresentPairingSheet = false
                showingPairingSheet = true
            }
        }
        .sheet(isPresented: $showingPairingSheet) {
            VStack(spacing: 16) {
                VStack(spacing: 4) {
                    Text("Pair Android Phone")
                        .font(.system(size: 16, weight: .semibold))
                    Text("Open Brimdrop on your phone and scan this code.")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                }

                PairingQRView(bridge: bridge) {
                    showingPairingSheet = false
                }

                HStack {
                    Spacer()
                    Button("Done") {
                        showingPairingSheet = false
                    }
                    .buttonStyle(BrimPillButtonStyle())
                    .keyboardShortcut(.cancelAction)
                }
            }
            .padding(20)
            .frame(width: 360)
        }
        .confirmationDialog(
            "Forget \(devicePendingForget?.deviceName ?? "this phone")?",
            isPresented: Binding(
                get: { devicePendingForget != nil },
                set: { if !$0 { devicePendingForget = nil } }
            ),
            titleVisibility: .visible
        ) {
            Button("Forget Phone", role: .destructive) {
                if let device = devicePendingForget {
                    do {
                        try bridge.revokeDevice(deviceId: device.deviceId)
                        errorMessage = nil
                    } catch {
                        errorMessage = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
                    }
                }
                devicePendingForget = nil
            }
            Button("Cancel", role: .cancel) {
                devicePendingForget = nil
            }
        } message: {
            Text("This disconnects the phone immediately and revokes its pairing key. You can pair again anytime with a new QR code.")
        }
    }

    private var emptyPhoneCard: some View {
        BrimSettingsCard {
            VStack(spacing: 12) {
                BrimIconWell(systemName: "iphone.radiowaves.left.and.right", tint: Brim.accent, size: 44, iconSize: 20)

                VStack(spacing: 4) {
                    Text("No Android phone paired yet")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text("Pair your phone once to share files, folders, photos, notifications, and clipboard directly over encrypted QUIC.")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 340)
                }

                Button("Pair Android Phone…") {
                    showingPairingSheet = true
                }
                .buttonStyle(BrimPrimaryButtonStyle(height: 32))
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 22)
            .padding(.horizontal, 16)
        }
    }

    private func isDeviceConnected(_ device: PairedDeviceRecord) -> Bool {
        bridge.displayedConnectionStatus.state == .connected &&
            (bridge.displayedConnectionStatus.activeDeviceId == device.deviceId || bridge.activeDevice?.deviceId == device.deviceId)
    }

    private func connect(_ device: PairedDeviceRecord) {
        guard connectingDeviceId == nil else { return }
        connectingDeviceId = device.deviceId
        Task {
            defer { connectingDeviceId = nil }
            do {
                _ = try await bridge.connectDevice(deviceId: device.deviceId)
                errorMessage = nil
            } catch {
                errorMessage = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
            }
        }
    }
}

private struct PairedPhoneHeroCard: View {
    @Bindable var bridge: CoreBridge
    let device: PairedDeviceRecord
    let isConnected: Bool
    let isConnecting: Bool
    let activeRoute: RouteRecord?
    let telemetry: DeviceTelemetryRecord?
    let onConnect: () -> Void
    let onRingToggle: () -> Void
    let onForget: () -> Void

    var body: some View {
        BrimSettingsCard {
            VStack(alignment: .leading, spacing: 14) {
                // Hero Identity Row
                HStack(spacing: 13) {
                    ZStack(alignment: .bottomTrailing) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(isConnected ? Brim.emerald.opacity(0.11) : Brim.surfaceWell)
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .strokeBorder(isConnected ? Brim.emerald.opacity(0.32) : Brim.borderSubtle, lineWidth: 1)
                            Image(systemName: "iphone")
                                .font(.system(size: 20, weight: .medium))
                                .foregroundStyle(isConnected ? Brim.emerald : .secondary)
                        }
                        .frame(width: 48, height: 48)

                        BrimPulsingDot(
                            color: isConnected ? Brim.emerald : Color.secondary.opacity(0.55),
                            size: 8,
                            isPulsing: isConnected
                        )
                        .background(Circle().fill(Brim.canvasBackground).frame(width: 12, height: 12))
                        .offset(x: 4, y: 4)
                    }

                    VStack(alignment: .leading, spacing: 5) {
                        Text(device.deviceName)
                            .font(.system(size: 16, weight: .semibold))
                            .tracking(-0.2)
                            .foregroundStyle(.primary)

                        HStack(spacing: 6) {
                            if isConnected {
                                HStack(spacing: 4) {
                                    Image(systemName: activeRoute?.kind.systemImage ?? "wifi")
                                        .font(.system(size: 9.5, weight: .semibold))
                                    if let rtt = activeRoute?.formattedLatency {
                                        Text("\(activeRoute?.kind.plainName ?? "Connected") · \(rtt)")
                                    } else {
                                        Text(activeRoute?.kind.plainName ?? "Connected")
                                    }
                                }
                                .font(.system(size: 11, weight: .semibold).monospacedDigit())
                                .foregroundStyle(Brim.emerald)
                                .padding(.horizontal, 7)
                                .frame(height: 20)
                                .background(Brim.emerald.opacity(0.13), in: Capsule())
                            } else {
                                Text("Last seen \(device.lastSeenDate.formatted(date: .abbreviated, time: .shortened))")
                                    .font(.system(size: 11.5))
                                    .foregroundStyle(.secondary)
                            }

                            HStack(spacing: 4) {
                                Image(systemName: "key.fill")
                                    .font(.system(size: 9))
                                Text(device.shortNodeFingerprint)
                                    .font(.system(size: 10.5).monospaced())
                            }
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(Brim.surfaceWell, in: Capsule())
                            .help("Ed25519 Node Fingerprint: \(device.nodeId)")
                        }
                    }

                    Spacer(minLength: 0)
                }

                // 3-Metric Inline Telemetry Strip
                if let telemetry {
                    HStack(spacing: 8) {
                        telemetryMetricTile(
                            icon: telemetry.isCharging ? "battery.100.bolt" : "battery.75",
                            tint: telemetry.isCharging ? Brim.emerald : (telemetry.batteryPercent <= 15 ? Brim.danger : .secondary),
                            label: "Battery",
                            value: "\(telemetry.batteryPercent)%\(telemetry.isCharging ? " ⚡" : "")"
                        )

                        telemetryMetricTile(
                            icon: "wifi",
                            tint: Brim.cyan,
                            label: "Network",
                            value: telemetry.networkType.isEmpty ? "Connected" : telemetry.networkType
                        )

                        telemetryMetricTile(
                            icon: "internaldrive",
                            tint: Brim.accentText,
                            label: "Free Storage",
                            value: formatStorage(mb: telemetry.freeStorageMb)
                        )
                    }
                }

                BrimDivider()

                // Action Bar
                HStack(spacing: 8) {
                    if isConnected || bridge.displayedIsRinging {
                        Button {
                            onRingToggle()
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: bridge.displayedIsRinging ? "bell.slash.fill" : "bell.fill")
                                    .font(.system(size: 11))
                                Text(bridge.displayedIsRinging ? "Stop Ringing" : "Ring Phone")
                            }
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: bridge.displayedIsRinging ? .danger : .neutral))
                    }

                    if !isConnected {
                        Button {
                            onConnect()
                        } label: {
                            HStack(spacing: 5) {
                                if isConnecting {
                                    ProgressView().controlSize(.mini)
                                } else {
                                    Image(systemName: "arrow.triangle.2.circlepath")
                                        .font(.system(size: 11, weight: .semibold))
                                }
                                Text(isConnecting ? "Connecting…" : "Reconnect")
                            }
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: .accent))
                        .disabled(isConnecting)
                    }

                    Spacer()

                    Button("Forget Phone…") {
                        onForget()
                    }
                    .buttonStyle(BrimPillButtonStyle(tone: .danger))
                }
            }
            .padding(14)
        }
    }

    private func telemetryMetricTile(icon: String, tint: Color, label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(tint)
                Text(label)
                    .font(.system(size: 10.5, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            Text(value)
                .font(.system(size: 13, weight: .semibold).monospacedDigit())
                .foregroundStyle(.primary)
                .lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func formatStorage(mb: UInt64) -> String {
        if mb >= 1024 {
            let gb = Double(mb) / 1024.0
            return String(format: "%.1f GB", gb)
        }
        return "\(mb) MB"
    }
}
