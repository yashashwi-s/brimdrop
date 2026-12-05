import SwiftUI

struct RoutesSettingsView: View {
    @Bindable var bridge: CoreBridge

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var tailscaleUrlInput: String = ""
    @State private var formError: String?
    @State private var formSuccess: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            headerBar

            policyExplanationBox

            if let device = bridge.activeDevice {
                routesList(for: device)
                addTailscaleSection(for: device)
            } else {
                ContentUnavailableView(
                    "No Paired Device Selected",
                    systemImage: "arrow.triangle.branch",
                    description: Text("Pair an Android phone or enable Demo Mode to inspect and reorder transport routes and per-route scopes.")
                )
            }
        }
        .padding(16)
    }

    private var headerBar: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("Transport Route Priority & Scopes")
                    .font(.title3.weight(.semibold))
                Text("Drag or use the arrows to set your preferred path order. Per-route permissions are preserved when reordering.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            if bridge.isDemoMode {
                let lanSkipped = bridge.activeRoutes.first(where: { $0.kind == .lanDirect })?.status == .skipped
                Button(lanSkipped ? "Restore LAN Wi-Fi" : "Simulate LAN Unreachable") {
                    withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                        bridge.demoMode.toggleLanUnreachable()
                    }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
        }
    }

    private var policyExplanationBox: some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: "arrow.uturn.right.circle.fill")
                .foregroundStyle(BrimdropPalette.amberInk)
            VStack(alignment: .leading, spacing: 2) {
                Text("Unreachable LAN Skip-then-Retry-Last Policy")
                    .font(.caption.weight(.semibold))
                Text("When your phone leaves home Wi-Fi, unresponsive LAN Direct routes are marked Skipped (retry last) after 500 ms so traffic fails over immediately to Tailscale HTTPS, iroh Direct QUIC, or iroh Relay. Skipped LAN routes are retried only if all other routes fail or when your network changes.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .brimdropSurface(tint: BrimdropPalette.amber, tintOpacity: 0.08, cornerRadius: 9)
    }

    private func routesList(for device: PairedDeviceRecord) -> some View {
        let routes = bridge.activeRoutes
        return List {
            ForEach(Array(routes.enumerated()), id: \.element.routeId) { index, route in
                routeRow(route: route, index: index, totalCount: routes.count, deviceId: device.deviceId)
            }
            .onMove { source, destination in
                bridge.moveRoute(deviceId: device.deviceId, fromOffsets: source, toOffset: destination)
            }
        }
        .listStyle(.inset(alternatesRowBackgrounds: true))
        .frame(minHeight: 240)
    }

    private func routeRow(route: RouteRecord, index: Int, totalCount: Int, deviceId: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Text("#\(index + 1)")
                    .font(.caption.monospacedDigit().weight(.bold))
                    .foregroundStyle(.secondary)
                    .frame(width: 24, alignment: .leading)

                Image(systemName: route.kind.systemImage)
                    .foregroundStyle(route.status.tintColor)
                    .frame(width: 18)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(route.kind.displayName)
                            .font(.subheadline.weight(.semibold))

                        Text(route.status.displayLabel)
                            .font(.caption2.weight(.semibold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(route.status.tintColor.opacity(0.16), in: Capsule())
                            .foregroundStyle(route.status.tintColor)

                        if route.learnedAfterPairing {
                            Text("found automatically")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Text(route.endpoint)
                        .font(.caption2.monospaced())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }

                Spacer()

                HStack(spacing: 6) {
                    if let rtt = route.formattedLatency {
                        Label(rtt, systemImage: "gauge.medium")
                            .font(.caption2.monospacedDigit())
                            .contentTransition(.numericText())
                            .foregroundStyle(.secondary)
                    }
                    if let throughput = route.formattedThroughput {
                        Label(throughput, systemImage: "arrow.up.arrow.down")
                            .font(.caption2.monospacedDigit())
                            .contentTransition(.numericText())
                            .foregroundStyle(.secondary)
                    }
                }

                HStack(spacing: 2) {
                    Button {
                        withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                            bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index - 1)
                        }
                    } label: {
                        Image(systemName: "chevron.up")
                    }
                    .buttonStyle(.borderless)
                    .disabled(index == 0)
                    .help("Move route higher in priority")

                    Button {
                        withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                            bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index + 1)
                        }
                    } label: {
                        Image(systemName: "chevron.down")
                    }
                    .buttonStyle(.borderless)
                    .disabled(index >= totalCount - 1)
                    .help("Move route lower in priority")
                }
            }

            // Per-route permission toggles
            HStack(spacing: 14) {
                Text("Allowed on this route:")
                    .font(.caption2)
                    .foregroundStyle(.secondary)

                permissionToggle(
                    title: "Notifications",
                    isOn: route.permissions.notifications
                ) { newValue in
                    updatePermissions(
                        deviceId: deviceId,
                        route: route,
                        notifications: newValue,
                        clipboard: route.permissions.clipboard,
                        files: route.permissions.files
                    )
                }

                permissionToggle(
                    title: "Clipboard",
                    isOn: route.permissions.clipboard
                ) { newValue in
                    updatePermissions(
                        deviceId: deviceId,
                        route: route,
                        notifications: route.permissions.notifications,
                        clipboard: newValue,
                        files: route.permissions.files
                    )
                }

                permissionToggle(
                    title: "Files",
                    isOn: route.permissions.files
                ) { newValue in
                    updatePermissions(
                        deviceId: deviceId,
                        route: route,
                        notifications: route.permissions.notifications,
                        clipboard: route.permissions.clipboard,
                        files: newValue
                    )
                }

                Spacer()
            }
            .padding(.leading, 34)
        }
        .padding(.vertical, 4)
    }

    private func permissionToggle(title: String, isOn: Bool, onChange: @escaping @MainActor @Sendable (Bool) -> Void) -> some View {
        Toggle(title, isOn: Binding(get: { isOn }, set: { newValue in
            MainActor.assumeIsolated {
                onChange(newValue)
            }
        }))
            .toggleStyle(.checkbox)
            .controlSize(.small)
            .font(.caption2)
    }

    private func updatePermissions(
        deviceId: String,
        route: RouteRecord,
        notifications: Bool,
        clipboard: Bool,
        files: Bool
    ) {
        let perms = FfiRoutePermissions(
            notifications: notifications,
            clipboard: clipboard,
            files: files
        )
        do {
            _ = try bridge.setRoutePermissions(deviceId: deviceId, routeId: route.routeId, perms: perms)
            formError = nil
        } catch {
            formError = error.localizedDescription
        }
    }

    private func addTailscaleSection(for device: PairedDeviceRecord) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Add Optional Tailscale HTTPS Route")
                .font(.caption.weight(.semibold))
            HStack(spacing: 8) {
                TextField("https://your-phone.tailnet.ts.net", text: $tailscaleUrlInput)
                    .textFieldStyle(.roundedBorder)
                Button("Add Route") {
                    addTailscaleRoute(deviceId: device.deviceId)
                }
                .buttonStyle(.borderedProminent)
                .disabled(tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }

            if let formError {
                Label(formError, systemImage: "exclamationmark.triangle.fill")
                    .font(.caption2)
                    .foregroundStyle(BrimdropPalette.crimson)
            } else if let formSuccess {
                Label(formSuccess, systemImage: "checkmark.circle.fill")
                    .font(.caption2)
                    .foregroundStyle(BrimdropPalette.emerald)
            }
        }
    }

    private func addTailscaleRoute(deviceId: String) {
        formError = nil
        formSuccess = nil
        do {
            let added = try bridge.addTailscaleRoute(deviceId: deviceId, httpsUrl: tailscaleUrlInput)
            tailscaleUrlInput = ""
            formSuccess = "Added \(added.endpoint)"
        } catch {
            formError = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
        }
    }
}
