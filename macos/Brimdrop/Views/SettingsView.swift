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
            // Clears macOS traffic-light window controls cleanly
            Spacer()
                .frame(height: 36)

            // Brand Lockup
            HStack(spacing: 10) {
                BrimBrandMark(size: 28)

                VStack(alignment: .leading, spacing: 1) {
                    Text("Brimdrop")
                        .font(.system(size: 14, weight: .semibold))
                        .tracking(-0.2)
                        .foregroundStyle(.primary)
                    Text("macOS Companion")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 14)
            .padding(.bottom, 16)

            // Navigation Items
            VStack(spacing: 3) {
                sidebarNavItem(
                    tab: .general,
                    title: "General",
                    icon: "gearshape.fill"
                )

                sidebarNavItem(
                    tab: .phone,
                    title: "Phone",
                    icon: "iphone"
                ) {
                    Circle()
                        .fill(phoneStatusDotColor)
                        .frame(width: 7, height: 7)
                }

                sidebarNavItem(
                    tab: .advanced,
                    title: "Connection",
                    icon: "network"
                )

                sidebarNavItem(
                    tab: .pro,
                    title: "Brimdrop Pro",
                    icon: "checkmark.seal.fill"
                ) {
                    if store.isProUnlocked {
                        Text("PRO")
                            .font(.system(size: 9, weight: .bold))
                            .tracking(0.5)
                            .foregroundStyle(Brim.emerald)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(Brim.emerald.opacity(0.14), in: Capsule())
                    } else {
                        Circle()
                            .fill(Brim.accent)
                            .frame(width: 6, height: 6)
                    }
                }
            }
            .padding(.horizontal, 10)

            Spacer(minLength: 12)

            // Bottom Pinned Live Status Mini-Card
            liveStatusMiniCard
                .padding(12)
        }
        .frame(width: 192)
        .frame(maxHeight: .infinity)
        .background(.ultraThinMaterial)
    }

    private var phoneStatusDotColor: Color {
        switch bridge.displayedConnectionStatus.state {
        case .connected: return Brim.emerald
        case .connecting, .reconnecting: return Brim.amber
        case .idle, .stopped: return Color.secondary.opacity(0.45)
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
                    .foregroundStyle(isSelected ? Brim.accentText : .secondary)
                    .frame(width: 18)

                Text(title)
                    .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                    .foregroundStyle(isSelected ? .primary : .secondary)
                    .lineLimit(1)

                Spacer(minLength: 4)

                accessory()
            }
            .padding(.horizontal, 10)
            .frame(height: 34)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                if isSelected {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(Brim.accent.opacity(0.14))
                }
            }
            .overlay {
                if isSelected {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(Brim.accent.opacity(0.28), lineWidth: 0.75)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private var liveStatusMiniCard: some View {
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
            BrimPulsingDot(
                color: phoneStatusDotColor,
                size: 6.5,
                isPulsing: isConnected
            )

            VStack(alignment: .leading, spacing: 1) {
                Text(bridge.activeDevice?.deviceName ?? "No phone paired")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundStyle(.primary)
                    .lineLimit(1)

                Text(statusLabel)
                    .font(.system(size: 10.5))
                    .foregroundStyle(isConnected ? Brim.emerald : .secondary)
                    .lineLimit(1)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 9)
        .background(Brim.surfaceCard, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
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
                        tint: Brim.cyan,
                        title: "Automatic Clipboard Sync",
                        subtitle: "Sync copied text and screenshots between your Mac and phone."
                    ) {
                        Toggle("", isOn: $bridge.autoSyncClipboard)
                            .labelsHidden()
                            .toggleStyle(.switch)
                            .tint(Brim.accent)
                    }

                    BrimDivider(leadingInset: 54)

                    BrimSettingsRow(
                        icon: "arrow.down.circle.fill",
                        tint: Brim.emerald,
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
                        .tint(Brim.accent)
                    }
                }
            }

            // Section 2: Downloads & Folders
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Downloads & Folders")

                BrimSettingsCard {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .top, spacing: 12) {
                            BrimIconWell(systemName: "folder.fill", tint: Brim.accent)

                            VStack(alignment: .leading, spacing: 5) {
                                Text("Save Received Files To")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(.primary)

                                HStack(spacing: 6) {
                                    Image(systemName: "folder")
                                        .font(.system(size: 10.5, weight: .medium))
                                        .foregroundStyle(.secondary)
                                    Text(bridge.formattedSaveFolderPath)
                                        .font(.system(size: 11.5).monospaced())
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                        .truncationMode(.middle)
                                }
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
                            .buttonStyle(BrimPillButtonStyle(tone: .accent))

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
                        .padding(.leading, 40)

                        Text("Folders sent from your phone automatically recreate their nested subfolders here.")
                            .font(.system(size: 11))
                            .foregroundStyle(.tertiary)
                            .padding(.leading, 40)
                    }
                    .padding(14)
                }
            }

            // Section 3: Quick Send Shortcuts
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Quick Send Shortcuts")

                BrimSettingsCard {
                    shortcutRow(
                        icon: "menubar.arrow.up.rectangle",
                        tint: Brim.accent,
                        title: "Menu Bar Icon Drop",
                        detail: "Drag any file or folder directly onto the Brimdrop menu bar icon — hold 0.65s to open."
                    )

                    BrimDivider(leadingInset: 54)

                    shortcutRow(
                        icon: "pin.fill",
                        tint: Brim.amber,
                        title: "Pin Window Open",
                        detail: "Click the pin icon in the popover header so dragging from Finder never collapses it."
                    )

                    BrimDivider(leadingInset: 54)

                    shortcutRow(
                        icon: "cursorarrow.click.2",
                        tint: Brim.cyan,
                        title: "Finder Right-Click Service",
                        detail: "Right-click files or folders in Finder → Services → Send to Phone via Brimdrop."
                    )
                }
            }
        }
    }

    private func shortcutRow(icon: String, tint: Color, title: String, detail: String) -> some View {
        HStack(spacing: 12) {
            BrimIconWell(systemName: icon, tint: tint)

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 12.5, weight: .semibold))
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
