import SwiftUI

struct DevicesView: View {
    @Bindable var bridge: CoreBridge

    @State private var navigator = SettingsNavigator.shared
    @State private var showingPairingSheet = false
    @State private var devicePendingForget: PairedDeviceRecord?
    @State private var connectingDeviceId: String?
    @State private var errorMessage: String?

    var body: some View {
        Form {
            Section {
                if bridge.displayedDevices.isEmpty {
                    VStack(spacing: Brim.sp8) {
                        Text("No phone connected yet")
                            .font(.body.weight(.medium))
                            .foregroundStyle(.primary)
                        Text("Pair your Android phone to share files, photos, notifications, and your clipboard.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, Brim.sp16)
                } else {
                    ForEach(bridge.displayedDevices) { device in
                        DeviceSettingsRow(
                            device: device,
                            isConnected: isDeviceConnected(device),
                            isConnecting: connectingDeviceId == device.deviceId,
                            onConnect: { connect(device) },
                            onForget: { devicePendingForget = device }
                        )
                    }
                }
            } header: {
                Text("Connected Phone")
            } footer: {
                if let errorMessage {
                    Text(errorMessage)
                        .foregroundStyle(Brim.danger)
                }
            }

            Section {
                Button("Pair Another Phone…") {
                    showingPairingSheet = true
                }
            }
        }
        .formStyle(.grouped)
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
            VStack(spacing: Brim.sp16) {
                VStack(spacing: Brim.sp4) {
                    Text("Connect your Android phone")
                        .font(.title3.weight(.semibold))
                    Text("Open Brimdrop on your phone and scan this code.")
                        .font(.callout)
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
            Button("Forget", role: .destructive) {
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
            Text("This disconnects the phone immediately. You can pair it again any time with a new QR code.")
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

private struct DeviceSettingsRow: View {
    let device: PairedDeviceRecord
    let isConnected: Bool
    let isConnecting: Bool
    let onConnect: () -> Void
    let onForget: () -> Void

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: Brim.sp12) {
            Image(systemName: "iphone")
                .font(.system(size: 16))
                .foregroundStyle(isConnected ? .primary : .secondary)
                .frame(width: 24)

            VStack(alignment: .leading, spacing: 2) {
                Text(device.deviceName)
                    .font(.body.weight(.medium))
                Text(isConnected ? "Connected" : "Last seen \(device.lastSeenDate.formatted(date: .abbreviated, time: .shortened))")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            if !isConnected {
                Button {
                    onConnect()
                } label: {
                    if isConnecting {
                        ProgressView().controlSize(.mini)
                    } else {
                        Text("Connect")
                    }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(isConnecting)
            }

            Button("Forget…", role: .destructive) {
                onForget()
            }
            .buttonStyle(.borderless)
            .font(.callout)
            .foregroundStyle(Brim.danger)
            .opacity(isHovered ? 1.0 : 0.72)
        }
        .padding(.vertical, 2)
        .onHover { hovering in
            isHovered = hovering
        }
    }
}
