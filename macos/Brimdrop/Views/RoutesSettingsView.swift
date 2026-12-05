import SwiftUI

/// Clean, plain-language connection priority and per-route permission controls,
/// embedded inside Settings › Advanced.
struct RoutesSettingsView: View {
    @Bindable var bridge: CoreBridge

    @State private var tailscaleUrlInput: String = ""
    @State private var formError: String?
    @State private var formSuccess: String?
    @State private var permissionsPopoverRouteId: String?

    var body: some View {
        if let device = bridge.activeDevice {
            let routes = bridge.activeRoutes

            Section {
                ForEach(Array(routes.enumerated()), id: \.element.routeId) { index, route in
                    routeRow(route: route, index: index, totalCount: routes.count, deviceId: device.deviceId)
                }
                .onMove { source, destination in
                    bridge.moveRoute(deviceId: device.deviceId, fromOffsets: source, toOffset: destination)
                }

                HStack(spacing: Brim.sp8) {
                    TextField("https://your-phone.tailnet.ts.net", text: $tailscaleUrlInput)
                        .textFieldStyle(.roundedBorder)
                        .font(.callout)

                    Button("Add Tailscale") {
                        addTailscaleRoute(deviceId: device.deviceId)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            } header: {
                Text("Connection Order")
            } footer: {
                if let formError {
                    Text(formError)
                        .foregroundStyle(Brim.danger)
                } else if let formSuccess {
                    Text(formSuccess)
                        .foregroundStyle(.secondary)
                } else {
                    Text("Brimdrop tries these in order and switches automatically if your network changes.")
                }
            }
        } else {
            Section("Connection Order") {
                Text("Connect an Android phone to customize connection priority.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private func routeRow(route: RouteRecord, index: Int, totalCount: Int, deviceId: String) -> some View {
        HStack(spacing: Brim.sp12) {
            Image(systemName: route.kind.systemImage)
                .font(.system(size: 13))
                .foregroundStyle(route.status == .active ? Brim.accentText : .secondary)
                .frame(width: 18)

            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 6) {
                    Text(route.kind.plainName)
                        .font(.body)
                    if route.status == .active {
                        Text("Active")
                            .font(.subheadline)
                            .foregroundStyle(Brim.accentText)
                    } else if route.status == .skipped || route.status == .failed {
                        Text("Unavailable")
                            .font(.subheadline)
                            .foregroundStyle(.tertiary)
                    }
                }

                Text(permissionSummary(for: route.permissions))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            HStack(spacing: 2) {
                Button {
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index - 1)
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 11))
                }
                .buttonStyle(BrimIconButtonStyle())
                .disabled(index == 0)
                .help("Move up")

                Button {
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index + 1)
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 11))
                }
                .buttonStyle(BrimIconButtonStyle())
                .disabled(index >= totalCount - 1)
                .help("Move down")

                Button {
                    permissionsPopoverRouteId = route.routeId
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 12))
                }
                .buttonStyle(BrimIconButtonStyle())
                .help("Allowed on \(route.kind.plainName)")
                .popover(
                    isPresented: Binding(
                        get: { permissionsPopoverRouteId == route.routeId },
                        set: { if !$0 { permissionsPopoverRouteId = nil } }
                    ),
                    arrowEdge: .trailing
                ) {
                    routePermissionsPopover(deviceId: deviceId, route: route)
                }
            }
        }
        .padding(.vertical, 2)
    }

    private func routePermissionsPopover(deviceId: String, route: RouteRecord) -> some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            Text("Allowed on \(route.kind.plainName)")
                .font(.callout.weight(.semibold))

            Toggle("Notifications", isOn: Binding(
                get: { route.permissions.notifications },
                set: { updatePermissions(deviceId: deviceId, route: route, notifications: $0, clipboard: route.permissions.clipboard, files: route.permissions.files) }
            ))

            Toggle("Clipboard", isOn: Binding(
                get: { route.permissions.clipboard },
                set: { updatePermissions(deviceId: deviceId, route: route, notifications: route.permissions.notifications, clipboard: $0, files: route.permissions.files) }
            ))

            Toggle("Files", isOn: Binding(
                get: { route.permissions.files },
                set: { updatePermissions(deviceId: deviceId, route: route, notifications: route.permissions.notifications, clipboard: route.permissions.clipboard, files: $0) }
            ))
        }
        .toggleStyle(.checkbox)
        .padding(Brim.sp12)
        .frame(width: 210, alignment: .leading)
    }

    private func permissionSummary(for perms: FfiRoutePermissions) -> String {
        var enabled: [String] = []
        if perms.notifications { enabled.append("Notifications") }
        if perms.clipboard { enabled.append("Clipboard") }
        if perms.files { enabled.append("Files") }
        if enabled.count == 3 { return "Notifications, clipboard, and files" }
        if enabled.isEmpty { return "Nothing allowed on this connection" }
        return enabled.joined(separator: ", ")
    }

    private func updatePermissions(
        deviceId: String,
        route: RouteRecord,
        notifications: Bool,
        clipboard: Bool,
        files: Bool
    ) {
        let perms = FfiRoutePermissions(notifications: notifications, clipboard: clipboard, files: files)
        do {
            _ = try bridge.setRoutePermissions(deviceId: deviceId, routeId: route.routeId, perms: perms)
            formError = nil
        } catch {
            formError = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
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
