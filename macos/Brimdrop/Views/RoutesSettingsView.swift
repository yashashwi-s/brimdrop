import AppKit
import SwiftUI

/// Numbered connection priority list with live RTT/throughput pills and direct interactive
/// per-route permission chips (`Notifications`, `Clipboard`, `Files`), embedded in Settings › Connection.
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
                                BrimDivider(leadingInset: 54)
                            }
                            routeCardRow(
                                route: route,
                                index: index,
                                totalCount: routes.count,
                                deviceId: device.deviceId
                            )
                        }

                        BrimDivider()

                        // Inline Add Tailscale HTTPS Route
                        HStack(spacing: 8) {
                            BrimIconWell(systemName: "lock.shield", tint: Brim.cyan, size: 26, iconSize: 11.5)

                            TextField("https://your-phone.tailnet.ts.net", text: $tailscaleUrlInput)
                                .textFieldStyle(.plain)
                                .font(.system(size: 12))
                                .padding(.horizontal, 9)
                                .frame(height: 28)
                                .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                                        .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
                                }
                                .onSubmit {
                                    if !tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                        addTailscaleRoute(deviceId: device.deviceId)
                                    }
                                }

                            Button("Add") {
                                addTailscaleRoute(deviceId: device.deviceId)
                            }
                            .buttonStyle(BrimPillButtonStyle(tone: .accent))
                            .disabled(tailscaleUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                    }
                }

                if let formError {
                    Text(formError)
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundStyle(Brim.danger)
                        .padding(.leading, 4)
                } else if let formSuccess {
                    Text(formSuccess)
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundStyle(Brim.emerald)
                        .padding(.leading, 4)
                }
            } else {
                BrimSettingsCard {
                    HStack(spacing: 10) {
                        BrimIconWell(systemName: "network", tint: .secondary)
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
        let iconTint: Color = {
            switch route.status {
            case .active: return Brim.emerald
            case .reachable: return Brim.cobalt
            case .degraded: return Brim.amber
            case .skipped, .failed, .unknown: return .secondary
            }
        }()

        return HStack(alignment: .top, spacing: 10) {
            // Priority Rank Badge
            Text("\(index + 1)")
                .font(.system(size: 11, weight: .bold).monospacedDigit())
                .foregroundStyle(route.status == .active ? Brim.emerald : .secondary)
                .frame(width: 20, height: 20)
                .background(
                    route.status == .active ? Brim.emerald.opacity(0.13) : Brim.surfaceWell,
                    in: RoundedRectangle(cornerRadius: 5, style: .continuous)
                )
                .padding(.top, 4)

            // Route Icon Well
            BrimIconWell(systemName: route.kind.systemImage, tint: iconTint, size: 28, iconSize: 13)

            // Route Details + Direct Permission Chips
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Text(route.kind.plainName)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.primary)

                    statusBadge(for: route.status)

                    if let latency = route.formattedLatency {
                        metricBadge(latency)
                    }

                    if let throughput = route.formattedThroughput {
                        metricBadge(throughput)
                    }
                }

                // Direct Interactive Permission Chips
                HStack(spacing: 5) {
                    permissionChip(
                        label: "Notifications",
                        icon: "bell.fill",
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
                        icon: "doc.on.clipboard.fill",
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
                        icon: "doc.fill",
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

            // Reorder Buttons
            HStack(spacing: 2) {
                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index - 1)
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 10.5, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle(size: 24))
                .disabled(index == 0)
                .help("Move up in priority")

                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    bridge.moveRoute(deviceId: deviceId, fromIndex: index, toIndex: index + 1)
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 10.5, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle(size: 24))
                .disabled(index >= totalCount - 1)
                .help("Move down in priority")
            }
            .padding(.top, 2)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    private func statusBadge(for status: FfiRouteStatus) -> some View {
        let tint: Color = {
            switch status {
            case .active: return Brim.emerald
            case .reachable: return Brim.cobalt
            case .degraded: return Brim.amber
            case .skipped, .failed: return .secondary
            case .unknown: return .secondary
            }
        }()

        return Text(status.displayLabel)
            .font(.system(size: 10, weight: .semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 6)
            .frame(height: 18)
            .background(tint.opacity(0.13), in: Capsule())
    }

    private func metricBadge(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 10, weight: .medium).monospacedDigit())
            .foregroundStyle(.secondary)
            .padding(.horizontal, 6)
            .frame(height: 18)
            .background(Brim.surfaceWell, in: Capsule())
    }

    private func permissionChip(
        label: String,
        icon: String,
        enabled: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
            action()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: enabled ? icon : "nosign")
                    .font(.system(size: 8.5, weight: .semibold))
                Text(label)
                    .font(.system(size: 10.5, weight: .medium))
            }
            .foregroundStyle(enabled ? .primary : .tertiary)
            .padding(.horizontal, 7)
            .frame(height: 21)
            .background(
                enabled ? Brim.surfaceCardElevated : Color.clear,
                in: Capsule()
            )
            .overlay {
                Capsule()
                    .strokeBorder(
                        enabled ? Brim.borderSubtle : Brim.hairline,
                        lineWidth: 0.75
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
