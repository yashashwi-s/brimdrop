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
                subtitle: "Manage your paired Android phone, live status, and encryption keys."
            )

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
                    Text(errorMessage)
                        .font(.system(size: 11.5))
                        .foregroundStyle(Brim.danger)
                        .padding(.leading, 4)
                }
            }

            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Add Device")

                BrimSettingsCard {
                    BrimSettingsRow(
                        icon: "qrcode",
                        title: "Pair Another Android Phone",
                        subtitle: "Show a single-use QR code to link an additional phone."
                    ) {
                        Button("Show QR Code…") {
                            showingPairingSheet = true
                        }
                        .buttonStyle(BrimPillButtonStyle())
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
                        .font(.system(size: 15.5, weight: .semibold))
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
                BrimIconWell(systemName: "iphone", size: 40, iconSize: 18)

                VStack(spacing: 4) {
                    Text("No Android phone paired yet")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text("Pair your phone once to share files, folders, photos, notifications, and clipboard over encrypted QUIC.")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 340)
                }

                Button("Pair Android Phone…") {
                    showingPairingSheet = true
                }
                .buttonStyle(BrimPrimaryButtonStyle(height: 31))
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

    private var connectionLine: String {
        if isConnected {
            if let route = activeRoute, let rtt = route.formattedLatency {
                return "\(route.kind.plainName) · \(rtt)"
            }
            return activeRoute?.kind.plainName ?? "Connected"
        }
        return "Last seen \(device.lastSeenDate.formatted(date: .abbreviated, time: .shortened))"
    }

    var body: some View {
        BrimSettingsCard {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 12) {
                    BrimIconWell(systemName: "iphone", size: 42, iconSize: 19, emphasized: isConnected)

                    VStack(alignment: .leading, spacing: 4) {
                        Text(device.deviceName)
                            .font(.system(size: 15, weight: .semibold))
                            .tracking(-0.15)
                            .foregroundStyle(.primary)

                        HStack(spacing: 6) {
                            Circle()
                                .fill(isConnected ? Brim.statusOnline : Color.primary.opacity(0.24))
                                .frame(width: 6, height: 6)

                            Text(connectionLine)
                                .font(.system(size: 11.5).monospacedDigit())
                                .foregroundStyle(.secondary)

                            Text("·")
                                .foregroundStyle(.tertiary)

                            Text(device.shortNodeFingerprint)
                                .font(.system(size: 11).monospaced())
                                .foregroundStyle(.tertiary)
                                .help("Ed25519 Node Fingerprint: \(device.nodeId)")
                        }
                    }

                    Spacer(minLength: 0)
                }

                if let telemetry {
                    HStack(spacing: 8) {
                        telemetryMetricTile(
                            label: "Battery",
                            value: "\(telemetry.batteryPercent)%\(telemetry.isCharging ? " ⚡︎" : "")"
                        )
                        telemetryMetricTile(
                            label: "Network",
                            value: telemetry.networkType.isEmpty ? "Connected" : telemetry.networkType
                        )
                        telemetryMetricTile(
                            label: "Free Storage",
                            value: formatStorage(mb: telemetry.freeStorageMb)
                        )
                    }
                }

                BrimDivider()

                HStack(spacing: 8) {
                    if isConnected || bridge.displayedIsRinging {
                        Button(bridge.displayedIsRinging ? "Stop Ringing" : "Ring Phone") {
                            onRingToggle()
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: bridge.displayedIsRinging ? .destructive : .neutral))
                    }

                    if !isConnected {
                        Button {
                            onConnect()
                        } label: {
                            HStack(spacing: 5) {
                                if isConnecting {
                                    ProgressView().controlSize(.mini)
                                }
                                Text(isConnecting ? "Connecting…" : "Reconnect")
                            }
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: .prominent))
                        .disabled(isConnecting)
                    }

                    Spacer()

                    Button("Forget Phone…") {
                        onForget()
                    }
                    .buttonStyle(.plain)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(Brim.danger)
                }
            }
            .padding(14)
        }
    }

    private func telemetryMetricTile(label: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.system(size: 10.5))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.system(size: 12.5, weight: .medium).monospacedDigit())
                .foregroundStyle(.primary)
                .lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
    }

    private func formatStorage(mb: UInt64) -> String {
        if mb >= 1024 {
            let gb = Double(mb) / 1024.0
            return String(format: "%.1f GB", gb)
        }
        return "\(mb) MB"
    }
}
