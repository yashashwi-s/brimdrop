import AppKit
import SwiftUI

struct SettingsView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager
    @State private var navigator = SettingsNavigator.shared

    var body: some View {
        HStack(spacing: 0) {
            sidebar
            BrimDivider()
                .frame(width: 0.5)
                .frame(maxHeight: .infinity)
            detailCanvas
        }
        .frame(minWidth: 640, minHeight: 460)
        .frame(idealWidth: 680, idealHeight: 500)
        .ignoresSafeArea(.all, edges: .top)
    }

    // MARK: - Vibrancy Sidebar (`192pt`)

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 0) {
            Spacer()
                .frame(height: 36)

            // Brand Lockup
            HStack(spacing: 10) {
                BrimBrandMark(size: 26)

                VStack(alignment: .leading, spacing: 1) {
                    Text("Brimdrop")
                        .font(.system(size: 13.5, weight: .semibold))
                        .tracking(-0.15)
                        .foregroundStyle(.primary)
                    Text("macOS")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 14)
            .padding(.bottom, 16)

            // Navigation Items
            VStack(spacing: 2) {
                sidebarNavItem(
                    tab: .general,
                    title: "General",
                    icon: "gearshape"
                )

                sidebarNavItem(
                    tab: .phone,
                    title: "Phone",
                    icon: "iphone"
                ) {
                    Circle()
                        .fill(phoneStatusDotColor)
                        .frame(width: 6, height: 6)
                }

                sidebarNavItem(
                    tab: .advanced,
                    title: "Connection",
                    icon: "network"
                )

                sidebarNavItem(
                    tab: .pro,
                    title: "Brimdrop Pro",
                    icon: "checkmark.seal"
                ) {
                    if store.isProUnlocked {
                        Text("Pro")
                            .font(.system(size: 10, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding(.horizontal, 10)

            Spacer(minLength: 12)

            liveStatusFooter
                .padding(12)
        }
        .frame(width: 192)
        .frame(maxHeight: .infinity)
        .background(.ultraThinMaterial)
    }

    private var phoneStatusDotColor: Color {
        switch bridge.displayedConnectionStatus.state {
        case .connected: return Brim.statusOnline
        case .connecting, .reconnecting: return Brim.statusWarning
        case .idle, .stopped: return Color.primary.opacity(0.24)
        }
    }

    private func sidebarNavItem<Accessory: View>(
        tab: SettingsNavigator.Tab,
        title: String,
        icon: String,
        @ViewBuilder accessory: () -> Accessory = { EmptyView() }
    ) -> some View {
        let isSelected = navigator.selectedTab == tab
        return Button {
            navigator.selectedTab = tab
        } label: {
            HStack(spacing: 9) {
                Image(systemName: icon)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(isSelected ? .primary : .secondary)
                    .frame(width: 18)

                Text(title)
                    .font(.system(size: 13, weight: isSelected ? .semibold : .regular))
                    .foregroundStyle(isSelected ? .primary : .secondary)
                    .lineLimit(1)

                Spacer(minLength: 4)

                accessory()
            }
            .padding(.horizontal, 10)
            .frame(height: 32)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                if isSelected {
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .fill(Color.primary.opacity(0.09))
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private var liveStatusFooter: some View {
        let isConnected = bridge.displayedConnectionStatus.state == .connected
        let statusLabel: String
        if isConnected {
            statusLabel = bridge.activeRoute?.kind.plainName ?? "Connected"
        } else if bridge.displayedConnectionStatus.state == .connecting || bridge.displayedConnectionStatus.state == .reconnecting {
            statusLabel = "Connecting…"
        } else {
            statusLabel = bridge.activeDevice != nil ? "Offline" : "Unpaired"
        }

        return HStack(spacing: 8) {
            Circle()
                .fill(phoneStatusDotColor)
                .frame(width: 6, height: 6)

            VStack(alignment: .leading, spacing: 1) {
                Text(bridge.activeDevice?.deviceName ?? "No phone paired")
                    .font(.system(size: 11.5, weight: .medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                Text(statusLabel)
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(Brim.hairline, lineWidth: 0.5)
        }
    }

    // MARK: - Right Detail Canvas

    private var detailCanvas: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                switch navigator.selectedTab {
                case .general:
                    GeneralSettingsPane(bridge: bridge)
                case .phone:
                    DevicesView(bridge: bridge)
                case .advanced:
                    AdvancedSettingsView(bridge: bridge)
                case .pro:
                    PaywallView(store: store)
                }
            }
            .padding(.top, 28)
            .padding(.horizontal, 24)
            .padding(.bottom, 24)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Brim.canvasBackground)
    }
}

// MARK: - Pane 1: General

private struct GeneralSettingsPane: View {
    @Bindable var bridge: CoreBridge

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            BrimSettingsPaneHeader(
                title: "General",
                subtitle: "Configure clipboard sync, incoming files, and quick-send workflows."
            )

            // Section 1: Sync & Transfers
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Sync & Transfers")

                BrimSettingsCard {
                    BrimSettingsRow(
                        icon: "doc.on.clipboard",
                        title: "Automatic Clipboard Sync",
                        subtitle: "Sync copied text, screenshots, and photos between your Mac and phone."
                    ) {
                        Toggle("", isOn: $bridge.autoSyncClipboard)
                            .labelsHidden()
                            .toggleStyle(.switch)
                    }

                    BrimDivider(leadingInset: 52)

                    BrimSettingsRow(
                        icon: "arrow.down.circle",
                        title: "Accept Files Automatically",
                        subtitle: "Save incoming files from your paired phone without prompting each time."
                    ) {
                        Toggle(
                            "",
                            isOn: Binding(
                                get: { bridge.displayedTrustedAutoAccept },
                                set: { bridge.setTrustedAutoAccept($0) }
                            )
                        )
                        .labelsHidden()
                        .toggleStyle(.switch)
                    }
                }
            }

            // Section 2: Downloads & Folders
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Downloads & Folders")

                BrimSettingsCard {
                    VStack(alignment: .leading, spacing: 11) {
                        HStack(alignment: .top, spacing: 12) {
                            BrimIconWell(systemName: "folder")

                            VStack(alignment: .leading, spacing: 5) {
                                Text("Save Received Files To")
                                    .font(.system(size: 13, weight: .medium))
                                    .foregroundStyle(.primary)

                                Text(bridge.formattedSaveFolderPath)
                                    .font(.system(size: 11.5).monospaced())
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                                    .padding(.horizontal, 8)
                                    .padding(.vertical, 4)
                                    .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                                    .help(bridge.effectiveSaveFolderPath)
                            }

                            Spacer(minLength: 8)
                        }

                        HStack(spacing: 8) {
                            Button("Choose…") {
                                bridge.chooseDefaultSaveFolder()
                            }
                            .buttonStyle(BrimPillButtonStyle())

                            Button("Show in Finder") {
                                bridge.revealInFinder(path: bridge.effectiveSaveFolderPath)
                            }
                            .buttonStyle(BrimPillButtonStyle())

                            if bridge.customSaveFolderPath != nil {
                                Button("Reset") {
                                    bridge.resetDefaultSaveFolder()
                                }
                                .buttonStyle(BrimPillButtonStyle())
                            }

                            Spacer()
                        }
                        .padding(.leading, 38)

                        Text("Folders sent from your phone recreate their nested subfolders automatically.")
                            .font(.system(size: 11))
                            .foregroundStyle(.tertiary)
                            .padding(.leading, 38)
                    }
                    .padding(14)
                }
            }

            // Section 3: Quick Send Shortcuts
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Quick Send")

                BrimSettingsCard {
                    shortcutRow(
                        icon: "menubar.arrow.up.rectangle",
                        title: "Menu Bar Icon Drop",
                        detail: "Drag any file or folder onto the menu bar icon — hold briefly to open."
                    )

                    BrimDivider(leadingInset: 52)

                    shortcutRow(
                        icon: "pin",
                        title: "Pin Window Open",
                        detail: "Click the pin icon in the popover header to keep Brimdrop open while browsing Finder."
                    )

                    BrimDivider(leadingInset: 52)

                    shortcutRow(
                        icon: "cursorarrow.click.2",
                        title: "Finder Right-Click Service",
                        detail: "Right-click files or folders in Finder → Services → Send to Phone via Brimdrop."
                    )
                }
            }
        }
    }

    private func shortcutRow(icon: String, title: String, detail: String) -> some View {
        HStack(spacing: 12) {
            BrimIconWell(systemName: icon)

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(.primary)
                Text(detail)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }
}
