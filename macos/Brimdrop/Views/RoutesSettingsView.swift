import AppKit
import SwiftUI

/// Monochrome numbered connection priority list with live RTT/throughput readouts and
/// interactive per-route permission toggles (`Notifications`, `Clipboard`, `Files`).
struct RoutesSettingsView: View {
    @Bindable var bridge: CoreBridge

    @State private var tailscaleUrlInput: String = ""
    @State private var formError: String?
    @State private var formSuccess: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            BrimSettingsSectionHeader(title: "Connection Priority")

            if let device = bridge.activeDevice {
                let routes = bridge.activeRoutes

                BrimSettingsCard {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("Brimdrop tries routes top-to-bottom and switches automatically on network changes.")
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)

                        BrimDivider()

                        ForEach(Array(routes.enumerated()), id: \.element.routeId) { index, route in
                            if index > 0 {
                                BrimDivider(leadingInset: 52)
                            }
                            routeCardRow(
                                route: route,
                                index: index,
                                totalCount: routes.count,
                                deviceId: device.deviceId
                            )
                        }

                        BrimDivider()

                        HStack(spacing: 8) {
                            BrimIconWell(systemName: "lock.shield", size: 26, iconSize: 12)

                            TextField("https://your-phone.tailnet.ts.net", text: $tailscaleUrlInput)
                                .textFieldStyle(.plain)
                                .font(.system(size: 12))
                                .padding(.horizontal, 9)
                                .frame(height: 27)
                                .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                        .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
                                }
                                .onSubmit {
                                    if !tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                        addTailscaleRoute(deviceId: device.deviceId)
                                    }
                                }

                            Button("Add") {
                                addTailscaleRoute(deviceId: device.deviceId)
                            }
                            .buttonStyle(BrimPillButtonStyle())
                            .disabled(tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                    }
                }

                if let formError {
                    Text(formError)
                        .font(.system(size: 11.5))
                        .foregroundStyle(Brim.danger)
                        .padding(.leading, 4)
                } else if let formSuccess {
                    Text(formSuccess)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .padding(.leading, 4)
                }
            } else {
                BrimSettingsCard {
                    HStack(spacing: 10) {
                        BrimIconWell(systemName: "network")
                        Text("Pair an Android phone to customize connection priority and per-route permissions.")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                        Spacer()
                    }
                    .padding(14)
                }
            }
        }
    }

    private func routeCardRow(
        route: RouteRecord,
        index: Int,
        totalCount: Int,
        deviceId: String
    ) -> some View {
        let metadataParts: [String] = {
            var parts: [String] = [route.status.displayLabel]
            if let rtt = route.formattedLatency { parts.append(rtt) }
            if let throughput = route.formattedThroughput { parts.append(throughput) }
            return parts
        }()

        return HStack(alignment: .top, spacing: 10) {
            Text("\(index + 1)")
                .font(.system(size: 11, weight: .medium).monospacedDigit())
                .foregroundStyle(route.status == .active ? .primary : .secondary)
                .frame(width: 20, height: 20)
                .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 5, style: .continuous))
                .padding(.top, 3)

            BrimIconWell(systemName: route.kind.systemImage, emphasized: route.status == .active)

            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Text(route.kind.plainName)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.primary)

                    if route.status == .active {
                        Circle()
                            .fill(Brim.statusOnline)
                            .frame(width: 5.5, height: 5.5)
                    }

                    Text(metadataParts.joined(separator: " · "))
                        .font(.system(size: 11).monospacedDigit())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }

                HStack(spacing: 5) {
                    permissionChip(
                        label: "Notifications",
                        enabled: route.permissions.notifications
                    ) {
                        updatePermissions(
                            deviceId: deviceId,
                            route: route,
                            notifications: !route.permissions.notifications,
                            clipboard: route.permissions.clipboard,
                            files: route.permissions.files
                        )
                    }

                    permissionChip(
                        label: "Clipboard",
                        enabled: route.permissions.clipboard
                    ) {
                        updatePermissions(
                            deviceId: deviceId,
                            route: route,
                            notifications: route.permissions.notifications,
                            clipboard: !route.permissions.clipboard,
                            files: route.permissions.files
                        )
                    }

                    permissionChip(
                        label: "Files",
                        enabled: route.permissions.files
                    ) {
                        updatePermissions(
                            deviceId: deviceId,
                            route: route,
                            notifications: route.permissions.notifications,
                            clipboard: route.permissions.clipboard,
                            files: !route.permissions.files
                        )
                    }
                }
            }

            Spacer(minLength: 6)

            HStack(spacing: 2) {
                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index - 1)
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 10, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle(size: 24))
                .disabled(index == 0)
                .help("Move up")

                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index + 1)
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 10, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle(size: 24))
                .disabled(index >= totalCount - 1)
                .help("Move down")
            }
            .padding(.top, 2)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    private func permissionChip(
        label: String,
        enabled: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
            action()
        } label: {
            HStack(spacing: 3.5) {
                Image(systemName: enabled ? "checkmark" : "xmark")
                    .font(.system(size: 8, weight: .semibold))
                Text(label)
                    .font(.system(size: 10.5, weight: .medium))
            }
            .foregroundStyle(enabled ? .primary : .tertiary)
            .padding(.horizontal, 7)
            .frame(height: 20)
            .background(
                enabled ? Color.primary.opacity(0.08) : Color.clear,
                in: RoundedRectangle(cornerRadius: 5, style: .continuous)
            )
            .overlay {
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .strokeBorder(
                        enabled ? Brim.borderSubtle : Brim.hairline,
                        lineWidth: 0.5
                    )
            }
        }
        .buttonStyle(.plain)
        .help(enabled ? "Disable \(label) on this route" : "Allow \(label) on this route")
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
