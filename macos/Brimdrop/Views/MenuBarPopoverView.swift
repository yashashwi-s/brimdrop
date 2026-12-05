import AppKit
import SwiftUI
import UniformTypeIdentifiers

struct MenuBarPopoverView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager

    @Environment(\.openSettings) private var openSettings
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showingPairingSheet = false
    @State private var showingPaywallSheet = false
    @State private var expandedReplyNotificationId: String?
    @State private var replyDrafts: [String: String] = [:]
    @State private var isUrlDrawerOpen: Bool = false
    @State private var urlDraft: String = ""
    @State private var urlValidationError: String?
    @State private var isDropTargeted: Bool = false
    @State private var hoveredMediaId: String?
    @State private var hoveredNotificationId: String?
    @State private var copiedDiagnostics: Bool = false

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            headerSection

            if let errorMessage = bridge.lastErrorMessage {
                bannerView(text: errorMessage, tint: BrimdropPalette.crimson, icon: "exclamationmark.triangle.fill")
                    .transition(.opacity.combined(with: .move(edge: .top)))
            } else if let banner = bridge.isDemoMode ? bridge.demoMode.lastBannerMessage : bridge.lastBannerMessage {
                bannerView(text: banner, tint: BrimdropPalette.signalCobalt, icon: "info.circle.fill")
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }

            if !bridge.isDemoMode && bridge.displayedDevices.isEmpty {
                onboardingCard
            }

            quickActionsSection

            if isUrlDrawerOpen {
                urlDrawerCard
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }

            if bridge.activeDevice != nil {
                phoneControlsStrip
            }

            if !bridge.displayedRecentMedia.isEmpty {
                recentMediaStrip
            }

            if bridge.isDemoMode {
                demoControlsBar
                    .transition(.opacity.combined(with: .scale(scale: 0.98, anchor: .top)))
            }

            if let report = bridge.latestSelftestReport {
                selftestResultCard(report)
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }

            Divider()
                .overlay(BrimdropPalette.hairline)

            notificationsSection

            if !bridge.displayedTransfers.isEmpty {
                Divider()
                    .overlay(BrimdropPalette.hairline)
                transfersSection
            }

            Divider()
                .overlay(BrimdropPalette.hairline)
            footerSection
        }
        .padding(14)
        .frame(width: 424)
        .animation(BrimdropMotion.snappy(reduceMotion: reduceMotion), value: isUrlDrawerOpen)
        .animation(BrimdropMotion.snappy(reduceMotion: reduceMotion), value: expandedReplyNotificationId)
        .animation(BrimdropMotion.snappy(reduceMotion: reduceMotion), value: bridge.isDemoMode)
        .animation(BrimdropMotion.snappy(reduceMotion: reduceMotion), value: bridge.displayedIsRinging)
        .overlay(
            RoundedRectangle(cornerRadius: 11, style: .continuous)
                .stroke(BrimdropPalette.spanCyan, style: StrokeStyle(lineWidth: 1.75, dash: [6, 4]))
                .background(
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .fill(BrimdropPalette.spanCyan.opacity(isDropTargeted ? 0.06 : 0))
                )
                .opacity(isDropTargeted ? 1 : 0)
                .padding(4)
                .animation(BrimdropMotion.tactile(reduceMotion: reduceMotion), value: isDropTargeted)
        )
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            handleDroppedFiles(providers)
        }
        .sheet(isPresented: $showingPairingSheet) {
            PairingSheetView(bridge: bridge, isModal: true)
                .frame(width: 452, height: 540)
        }
        .sheet(isPresented: $showingPaywallSheet) {
            PaywallView(store: store, isModal: true)
                .frame(width: 500, height: 560)
        }
    }

    // MARK: - Header

    private var headerSection: some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 7) {
                    Circle()
                        .fill(bridge.displayedConnectionStatus.state.indicatorColor)
                        .frame(width: 8, height: 8)
                        .shadow(
                            color: bridge.displayedConnectionStatus.state.indicatorColor.opacity(0.45),
                            radius: 3
                        )
                    Text(headerTitle)
                        .font(.system(.headline, design: .default, weight: .semibold))
                        .lineLimit(1)
                }

                HStack(spacing: 6) {
                    if let route = bridge.activeRoute {
                        HStack(spacing: 4) {
                            Image(systemName: route.kind.systemImage)
                                .font(.caption2)
                            Text(route.kind.displayName)
                                .font(.caption2.weight(.medium))
                            if let rtt = route.formattedLatency {
                                Text("·")
                                    .font(.caption2)
                                    .opacity(0.6)
                                Text(rtt)
                                    .font(.caption2.monospacedDigit().weight(.medium))
                                    .contentTransition(.numericText())
                            }
                        }
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2.5)
                        .background(route.status.tintColor.opacity(0.14), in: Capsule())
                        .overlay(Capsule().strokeBorder(route.status.tintColor.opacity(0.24), lineWidth: 0.5))
                        .foregroundStyle(route.status.tintColor)
                    } else {
                        Text(bridge.displayedConnectionStatus.state.displayLabel)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    if let telemetry = bridge.displayedTelemetry {
                        let batteryColor = telemetry.batteryPercent <= 20 ? BrimdropPalette.amberInk : BrimdropPalette.emerald
                        HStack(spacing: 3.5) {
                            Image(systemName: telemetry.isCharging ? "battery.100percent.bolt" : "battery.75percent")
                                .font(.caption2)
                            Text("\(telemetry.batteryPercent)%")
                                .font(.caption2.monospacedDigit().weight(.medium))
                                .contentTransition(.numericText())
                        }
                        .padding(.horizontal, 6.5)
                        .padding(.vertical, 2.5)
                        .background(batteryColor.opacity(0.13), in: Capsule())
                        .overlay(Capsule().strokeBorder(batteryColor.opacity(0.22), lineWidth: 0.5))
                        .foregroundStyle(batteryColor)
                        .help("Phone battery \(telemetry.batteryPercent)% (\(telemetry.networkType), \(telemetry.freeStorageMb / 1024) GB free)")
                    }
                }
            }

            Spacer()

            Button {
                withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                    bridge.toggleDemoMode()
                    store.setDemoModeActive(bridge.isDemoMode)
                }
            } label: {
                HStack(spacing: 4) {
                    Image(systemName: bridge.isDemoMode ? "waveform.badge.magnifyingglass" : "play.circle")
                        .font(.caption2.weight(.semibold))
                    Text(bridge.isDemoMode ? "Demo On" : "Demo")
                        .font(.caption2.weight(.semibold))
                }
                .padding(.horizontal, 9)
                .padding(.vertical, 4.5)
                .background {
                    Capsule()
                        .fill(bridge.isDemoMode ? BrimdropPalette.amber.opacity(0.18) : Color.primary.opacity(0.06))
                }
                .overlay {
                    Capsule()
                        .strokeBorder(
                            bridge.isDemoMode ? BrimdropPalette.amber.opacity(0.42) : BrimdropPalette.hairline,
                            lineWidth: 0.75
                        )
                }
                .foregroundStyle(bridge.isDemoMode ? BrimdropPalette.amberInk : Color.primary)
            }
            .buttonStyle(.plain)
            .help("Toggle App Review Demo Mode (offline Pixel 9 Pro simulation)")
        }
    }

    private var headerTitle: String {
        if let device = bridge.activeDevice {
            return device.deviceName
        }
        return "Brimdrop"
    }

    // MARK: - Onboarding Card

    private var onboardingCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Pair Your Android Phone")
                .font(.subheadline.weight(.semibold))
            Text("Scan a single-use QR code with Brimdrop for Android for direct E2E encrypted QUIC sync, or open Demo Mode to inspect every route and transfer flow.")
                .font(.caption)
                .foregroundStyle(.secondary)
            HStack(spacing: 8) {
                Button {
                    showingPairingSheet = true
                } label: {
                    Label("Pair Device", systemImage: "qrcode")
                }
                .buttonStyle(.borderedProminent)
                .tint(BrimdropPalette.signalCobalt)
                .controlSize(.small)

                Button {
                    withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                        bridge.enableDemoMode()
                        store.setDemoModeActive(true)
                    }
                } label: {
                    Label("Try Demo Mode", systemImage: "play.circle")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
        }
        .padding(11)
        .frame(maxWidth: .infinity, alignment: .leading)
        .brimdropSurface(tint: BrimdropPalette.signalCobalt, tintOpacity: 0.06)
    }

    // MARK: - Quick Actions

    private var quickActionsSection: some View {
        VStack(spacing: 6) {
            HStack(spacing: 6) {
                quickActionTile(title: "Clipboard", icon: "doc.on.clipboard", shortcutHint: "⌘⇧V") {
                    bridge.sendCurrentPasteboard()
                }
                .keyboardShortcut("v", modifiers: [.command, .shift])

                quickActionTile(title: "Send File", icon: "arrow.up.doc") {
                    pickAndSendFile()
                }

                quickActionTile(
                    title: "Open URL",
                    icon: "safari",
                    isActive: isUrlDrawerOpen
                ) {
                    withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                        isUrlDrawerOpen.toggle()
                        urlValidationError = nil
                    }
                }

                quickActionTile(title: "Pair", icon: "qrcode") {
                    showingPairingSheet = true
                }
            }

            HStack(spacing: 6) {
                Button {
                    Task {
                        _ = try? await bridge.runLoopbackSelfTest()
                    }
                } label: {
                    HStack(spacing: 5) {
                        if bridge.isRunningSelftest {
                            ProgressView()
                                .controlSize(.mini)
                        } else {
                            Image(systemName: "speedometer")
                        }
                        Text(bridge.isRunningSelftest ? "Running iroh Self-Test…" : "iroh QUIC Self-Test")
                            .lineLimit(1)
                    }
                    .font(.caption.weight(.medium))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 5)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .disabled(bridge.isRunningSelftest)

                Button {
                    NSApp.activate(ignoringOtherApps: true)
                    openSettings()
                } label: {
                    Label("Settings", systemImage: "gearshape")
                        .font(.caption.weight(.medium))
                        .padding(.vertical, 5)
                        .padding(.horizontal, 4)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
                .keyboardShortcut(",", modifiers: [.command])
            }
        }
    }

    private func quickActionTile(
        title: String,
        icon: String,
        shortcutHint: String? = nil,
        isActive: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(spacing: 3.5) {
                Image(systemName: icon)
                    .font(.system(size: 13.5, weight: .medium))
                    .foregroundStyle(isActive ? BrimdropPalette.signalCobalt : Color.primary)
                Text(title)
                    .font(.caption2.weight(.medium))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 7)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(isActive ? BrimdropPalette.signalCobalt.opacity(0.14) : Color.primary.opacity(0.04))
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        isActive ? BrimdropPalette.signalCobalt.opacity(0.38) : BrimdropPalette.hairline,
                        lineWidth: 0.75
                    )
            }
        }
        .buttonStyle(.plain)
        .help(shortcutHint.map { "\(title) (\($0))" } ?? title)
    }

    // MARK: - Expandable Send URL Drawer

    private var urlDrawerCard: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: "link")
                    .font(.caption)
                    .foregroundStyle(BrimdropPalette.signalCobalt)
                TextField("https://example.com", text: $urlDraft)
                    .textFieldStyle(.plain)
                    .font(.caption)
                    .onSubmit { submitOpenUrl() }

                Button("Open on Phone") {
                    submitOpenUrl()
                }
                .buttonStyle(.borderedProminent)
                .tint(BrimdropPalette.signalCobalt)
                .controlSize(.mini)
                .disabled(urlDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                Button {
                    withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                        isUrlDrawerOpen = false
                        urlValidationError = nil
                    }
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .help("Close URL drawer")
            }

            if let urlValidationError {
                Text(urlValidationError)
                    .font(.caption2)
                    .foregroundStyle(BrimdropPalette.crimson)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .brimdropSurface(tint: BrimdropPalette.signalCobalt, tintOpacity: 0.05)
    }

    // MARK: - Phone Controls Strip

    private var phoneControlsStrip: some View {
        HStack(spacing: 8) {
            Button {
                withAnimation(BrimdropMotion.tactile(reduceMotion: reduceMotion)) {
                    bridge.ringPhone(durationSecs: 20, stop: bridge.displayedIsRinging)
                }
            } label: {
                Label(
                    bridge.displayedIsRinging ? "Stop Ring" : "Ring Phone",
                    systemImage: bridge.displayedIsRinging ? "bell.slash.fill" : "bell.and.waves.left.and.right.fill"
                )
                .font(.caption2.weight(.semibold))
            }
            .buttonStyle(.bordered)
            .tint(bridge.displayedIsRinging ? BrimdropPalette.crimson : BrimdropPalette.signalCobalt)
            .controlSize(.small)
            .keyboardShortcut("r", modifiers: [.command, .shift])
            .help("Find My Phone (⌘⇧R)")

            HStack(spacing: 3) {
                Button { bridge.sendMediaControl(.previous) } label: { Image(systemName: "backward.fill") }
                    .help("Previous track")
                Button { bridge.sendMediaControl(.playPause) } label: { Image(systemName: "playpause.fill") }
                    .help("Play / Pause")
                Button { bridge.sendMediaControl(.next) } label: { Image(systemName: "forward.fill") }
                    .help("Next track")
                Button { bridge.sendMediaControl(.volumeUp) } label: { Image(systemName: "speaker.wave.2.fill") }
                    .help("Volume up")
            }
            .buttonStyle(.bordered)
            .controlSize(.small)

            Spacer()

            Toggle("Auto-Accept", isOn: Binding(
                get: { bridge.displayedTrustedAutoAccept },
                set: { bridge.setTrustedAutoAccept($0) }
            ))
            .toggleStyle(.checkbox)
            .controlSize(.mini)
            .font(.caption2)
            .help("Automatically accept files from this trusted paired device")
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 7)
        .brimdropSurface(cornerRadius: 8)
    }

    // MARK: - Recent Photos Instant Strip (Real Rendered Thumbnails + Hover Elevation)

    private var recentMediaStrip: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("Recent Phone Photos")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Text("Click to pull via QUIC")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(bridge.displayedRecentMedia.prefix(8), id: \.mediaId) { media in
                        recentMediaTile(media)
                    }
                }
                .padding(.vertical, 2)
            }
        }
    }

    private func recentMediaTile(_ media: RecentMediaRecord) -> some View {
        let isHovered = hoveredMediaId == media.mediaId
        let decoded = BrimdropThumbnailDecoder.decodeImage(fromBase64: media.thumbnailB64)
        let isVideo = media.mimeType.hasPrefix("video/")

        return Button {
            bridge.pullRecentMedia(mediaId: media.mediaId)
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                ZStack(alignment: .bottomTrailing) {
                    Group {
                        if let decoded {
                            Image(nsImage: decoded)
                                .resizable()
                                .aspectRatio(contentMode: .fill)
                        } else {
                            ZStack {
                                Color.primary.opacity(0.06)
                                Image(systemName: isVideo ? "video.fill" : "photo.fill")
                                    .font(.system(size: 16, weight: .medium))
                                    .foregroundStyle(BrimdropPalette.signalCobalt)
                            }
                        }
                    }
                    .frame(width: 82, height: 58)
                    .clipped()
                    .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))

                    if isVideo {
                        HStack(spacing: 2) {
                            Image(systemName: "play.fill")
                                .font(.system(size: 7, weight: .bold))
                            Text("MP4")
                                .font(.system(size: 7.5, weight: .semibold, design: .monospaced))
                        }
                        .padding(.horizontal, 4.5)
                        .padding(.vertical, 2)
                        .background(.black.opacity(0.68), in: Capsule())
                        .foregroundStyle(.white)
                        .padding(4)
                    } else if isHovered {
                        Image(systemName: "arrow.down.circle.fill")
                            .font(.system(size: 13))
                            .foregroundStyle(.white)
                            .shadow(radius: 2)
                            .padding(4)
                    }
                }

                Text(media.fileName)
                    .font(.system(size: 9.5, weight: .medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .frame(width: 82, alignment: .leading)
            }
            .padding(4)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(.ultraThinMaterial)
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(
                        isHovered ? BrimdropPalette.spanCyan.opacity(0.55) : BrimdropPalette.hairline,
                        lineWidth: isHovered ? 1 : 0.75
                    )
            }
            .scaleEffect(isHovered && !reduceMotion ? 1.03 : 1.0)
            .shadow(color: .black.opacity(isHovered ? 0.14 : 0.04), radius: isHovered ? 6 : 2, y: isHovered ? 2 : 1)
            .animation(BrimdropMotion.tactile(reduceMotion: reduceMotion), value: isHovered)
        }
        .buttonStyle(.plain)
        .onHover { hovering in
            hoveredMediaId = hovering ? media.mediaId : (hoveredMediaId == media.mediaId ? nil : hoveredMediaId)
        }
        .help("Pull \(media.fileName) (\(ByteCountFormatter.string(fromByteCount: Int64(media.sizeBytes), countStyle: .file)))")
    }

    // MARK: - Demo Controls (Status Amber + Native Vibrancy)

    private var demoControlsBar: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Label("Demo Controls", systemImage: "slider.horizontal.below.rectangle")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(BrimdropPalette.amberInk)
                Spacer()
                Text("Pro Preview")
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 1.5)
                    .background(BrimdropPalette.amber.opacity(0.16), in: Capsule())
                    .foregroundStyle(BrimdropPalette.amberInk)
            }

            HStack(spacing: 5) {
                Button("Notif + OTP") {
                    _ = try? bridge.demoMode.simulateNotificationPair()
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)

                Button("Phone Copy") {
                    if let record = try? bridge.demoMode.simulateClipboardSync(
                        text: "Copied from Pixel 9 Pro (Demo) at \(Date().formatted(date: .omitted, time: .shortened))",
                        direction: .inbound
                    ) {
                        _ = bridge.clipboardWatcher.applyRemoteClipboard(record.preview)
                    }
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)

                Button("Interrupt File") {
                    _ = try? bridge.demoMode.simulateFileTransfer(
                        fileName: "Vacation_RAW_Batch.zip",
                        fileSize: 24 * 1024 * 1024,
                        startInterrupted: true
                    )
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)

                Button(lanIsSkipped ? "Restore LAN" : "Drop LAN") {
                    withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                        bridge.demoMode.toggleLanUnreachable()
                    }
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
            }
        }
        .padding(9)
        .brimdropSurface(tint: BrimdropPalette.amber, tintOpacity: 0.08, cornerRadius: 9, material: .regularMaterial)
    }

    private var lanIsSkipped: Bool {
        bridge.activeRoutes.first(where: { $0.kind == .lanDirect })?.status == .skipped
    }

    // MARK: - Self-Test Card

    private func selftestResultCard(_ report: LoopbackSelftestReport) -> some View {
        let tint = report.passed ? BrimdropPalette.emerald : BrimdropPalette.crimson
        return VStack(alignment: .leading, spacing: 3) {
            HStack {
                Label(
                    report.passed ? "iroh QUIC Self-Test Passed" : "iroh QUIC Self-Test Failed",
                    systemImage: report.passed ? "checkmark.seal.fill" : "xmark.seal.fill"
                )
                .font(.caption.weight(.semibold))
                .foregroundStyle(tint)
                Spacer()
                Text(String(format: "%.1f MB/s · %llu ms", report.throughputMbps, report.reconnectMs))
                    .font(.caption2.monospacedDigit().weight(.medium))
                    .contentTransition(.numericText())
                    .foregroundStyle(.secondary)
            }
            Text(report.summary)
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
        .padding(8)
        .brimdropSurface(tint: tint, tintOpacity: 0.08, cornerRadius: 8)
    }

    // MARK: - Notifications Feed (On-Demand Expandable Quick Reply)

    private var notificationsSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("Notifications")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Text("OTP / 2FA blocked by policy")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }

            if bridge.displayedNotifications.isEmpty {
                Text("No mirrored Android notifications yet.")
                    .font(.caption)
                    .foregroundStyle(.tertiary)
                    .padding(.vertical, 6)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 6) {
                        ForEach(bridge.displayedNotifications.prefix(6)) { item in
                            notificationCard(item)
                        }
                    }
                }
                .frame(maxHeight: 185)
            }
        }
    }

    private func notificationCard(_ item: NotificationFeedItem) -> some View {
        let isReplyExpanded = expandedReplyNotificationId == item.id
        let isHovered = hoveredNotificationId == item.id

        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 5) {
                if item.isOtpRedacted {
                    Image(systemName: "lock.shield.fill")
                        .font(.caption2)
                        .foregroundStyle(BrimdropPalette.amberInk)
                }
                Text(item.appName)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(item.isOtpRedacted ? BrimdropPalette.amberInk : .secondary)

                if item.isOtpRedacted {
                    Text("OTP Redacted")
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 5.5)
                        .padding(.vertical, 1)
                        .background(BrimdropPalette.amber.opacity(0.18), in: Capsule())
                        .foregroundStyle(BrimdropPalette.amberInk)
                }

                Spacer()

                Text(item.timestamp, style: .relative)
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.tertiary)

                if !item.isOtpRedacted {
                    if let safeURL = item.firstSafeURL {
                        Button {
                            NSWorkspace.shared.open(safeURL)
                        } label: {
                            Label("Open", systemImage: "arrow.up.right")
                                .font(.caption2.weight(.medium))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(BrimdropPalette.spanCyan.opacity(0.14), in: Capsule())
                                .foregroundStyle(BrimdropPalette.spanCyan)
                        }
                        .buttonStyle(.plain)
                        .help("Open \(safeURL.absoluteString)")
                    }

                    Button {
                        withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                            expandedReplyNotificationId = isReplyExpanded ? nil : item.id
                        }
                    } label: {
                        Label("Reply", systemImage: "arrowshape.turn.up.left")
                            .font(.caption2.weight(.medium))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(
                                (isReplyExpanded ? BrimdropPalette.signalCobalt.opacity(0.16) : Color.primary.opacity(0.06)),
                                in: Capsule()
                            )
                            .foregroundStyle(isReplyExpanded ? BrimdropPalette.signalCobalt : Color.secondary)
                    }
                    .buttonStyle(.plain)
                    .help("Reply inline to Android notification")

                    Button {
                        withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                            if expandedReplyNotificationId == item.id {
                                expandedReplyNotificationId = nil
                            }
                            try? bridge.dismissNotification(id: item.id)
                        }
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 9, weight: .semibold))
                            .foregroundStyle(.secondary)
                            .padding(4)
                            .background(Color.primary.opacity(isHovered ? 0.08 : 0.04), in: Circle())
                    }
                    .buttonStyle(.plain)
                    .help("Dismiss on Mac & Android")
                }
            }

            Text(item.title)
                .font(.caption.weight(.semibold))
                .lineLimit(1)

            Text(item.body)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(2)

            if isReplyExpanded && !item.isOtpRedacted {
                HStack(spacing: 6) {
                    TextField(
                        "Reply to \(item.title)…",
                        text: Binding(
                            get: { replyDrafts[item.id] ?? "" },
                            set: { replyDrafts[item.id] = $0 }
                        )
                    )
                    .textFieldStyle(.roundedBorder)
                    .font(.caption2)
                    .onSubmit { submitReply(for: item) }

                    Button("Send") {
                        submitReply(for: item)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(BrimdropPalette.signalCobalt)
                    .controlSize(.mini)
                    .disabled((replyDrafts[item.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .padding(.top, 3)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .padding(8.5)
        .frame(maxWidth: .infinity, alignment: .leading)
        .brimdropSurface(
            tint: item.isOtpRedacted ? BrimdropPalette.amber : nil,
            tintOpacity: item.isOtpRedacted ? 0.08 : 0,
            cornerRadius: 8
        )
        .overlay {
            if isHovered && !item.isOtpRedacted {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(BrimdropPalette.hairlineFocused, lineWidth: 0.75)
            }
        }
        .onHover { hovering in
            hoveredNotificationId = hovering ? item.id : (hoveredNotificationId == item.id ? nil : hoveredNotificationId)
        }
    }

    // MARK: - Transfers Feed (with Show in Finder)

    private var transfersSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Transfers")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            ForEach(bridge.displayedTransfers.prefix(3)) { item in
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Image(systemName: item.status.isTerminalSuccess ? "checkmark.circle.fill" : "arrow.up.arrow.down.circle")
                            .foregroundStyle(transferTint(item.status))
                            .font(.caption)
                        Text(item.fileName)
                            .font(.caption.weight(.medium))
                            .lineLimit(1)
                        Spacer()
                        Text(item.formattedSize)
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }

                    HStack(spacing: 6) {
                        Text(item.status.label)
                            .font(.caption2)
                            .foregroundStyle(transferTint(item.status))
                        Spacer()
                        if case .inProgress(let pct) = item.status {
                            ProgressView(value: pct)
                                .progressViewStyle(.linear)
                                .frame(width: 64)
                            Button("Pause") {
                                _ = bridge.cancelTransfer(transferId: item.id)
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                        } else if case .interrupted = item.status, bridge.isDemoMode {
                            Button("Resume") {
                                withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                                    _ = try? bridge.demoMode.resumeInterruptedTransfer(id: item.id)
                                }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(BrimdropPalette.signalCobalt)
                            .controlSize(.mini)
                        } else if item.direction == .inbound,
                                  item.status.isTerminalSuccess,
                                  let savedPath = item.savedFilePath,
                                  !savedPath.isEmpty
                        {
                            Button {
                                bridge.revealInFinder(path: savedPath)
                            } label: {
                                Label("Show in Finder", systemImage: "folder")
                                    .font(.caption2.weight(.medium))
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.mini)
                        } else if !item.shortHash.isEmpty {
                            Text("SHA-256 \(item.shortHash)…")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.tertiary)
                        }
                    }
                }
                .padding(8)
                .brimdropSurface(cornerRadius: 8)
            }
        }
    }

    private func transferTint(_ status: TransferItemStatus) -> Color {
        switch status {
        case .verified, .queued: return BrimdropPalette.emerald
        case .inProgress: return BrimdropPalette.spanCyan
        case .interrupted: return BrimdropPalette.amberInk
        case .blocked, .failed: return BrimdropPalette.crimson
        }
    }

    // MARK: - Footer

    private var footerSection: some View {
        HStack {
            Button {
                showingPaywallSheet = true
            } label: {
                Label(
                    store.entitlementState.badgeTitle,
                    systemImage: store.isProUnlocked ? "checkmark.seal.fill" : "crown"
                )
                .font(.caption2.weight(.semibold))
            }
            .buttonStyle(.plain)
            .foregroundStyle(store.isProUnlocked ? BrimdropPalette.amberInk : BrimdropPalette.signalCobalt)

            Spacer()

            Button {
                let diag = bridge.exportDiagnosticsJson()
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(diag, forType: .string)
                copiedDiagnostics = true
                Task {
                    try? await Task.sleep(for: .seconds(1.8))
                    copiedDiagnostics = false
                }
            } label: {
                Label(
                    copiedDiagnostics ? "Copied JSON" : "Diagnostics",
                    systemImage: copiedDiagnostics ? "checkmark" : "doc.text.magnifyingglass"
                )
                .font(.caption2)
            }
            .buttonStyle(.plain)
            .foregroundStyle(copiedDiagnostics ? BrimdropPalette.emerald : .secondary)
            .help("Copy zero-PII diagnostics JSON to clipboard for beta feedback")

            Text("·")
                .foregroundStyle(.quaternary)

            Button("Quit") {
                Task {
                    await bridge.stop()
                    NSApp.terminate(nil)
                }
            }
            .font(.caption)
            .buttonStyle(.plain)
            .foregroundStyle(.secondary)
        }
    }

    private func bannerView(text: String, tint: Color, icon: String) -> some View {
        HStack(spacing: 6) {
            Image(systemName: icon)
                .foregroundStyle(tint)
                .font(.caption)
            Text(text)
                .font(.caption2)
                .foregroundStyle(.primary)
                .lineLimit(2)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 7)
        .brimdropSurface(tint: tint, tintOpacity: 0.09, cornerRadius: 8)
    }

    // MARK: - Actions

    private func pickAndSendFile() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        panel.prompt = "Send to Android"
        NSApp.activate(ignoringOtherApps: true)
        if panel.runModal() == .OK, let url = panel.url {
            Task {
                _ = try? await bridge.sendFile(url: url)
            }
        }
    }

    private func submitReply(for item: NotificationFeedItem) {
        let draft = (replyDrafts[item.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !draft.isEmpty else { return }
        if (try? bridge.replyToNotification(id: item.id, text: draft)) != nil {
            withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                replyDrafts[item.id] = nil
                expandedReplyNotificationId = nil
            }
        }
    }

    private func submitOpenUrl() {
        let trimmed = urlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parsed = URL(string: trimmed),
              let scheme = parsed.scheme?.lowercased(),
              (scheme == "https" || scheme == "http"),
              parsed.host != nil
        else {
            urlValidationError = "Enter a valid https:// or http:// URL."
            return
        }
        do {
            try bridge.openUrlOnPhone(trimmed)
            withAnimation(BrimdropMotion.snappy(reduceMotion: reduceMotion)) {
                urlDraft = ""
                urlValidationError = nil
                isUrlDrawerOpen = false
            }
        } catch {
            urlValidationError = (error as? FfiError)?.userFriendlyMessage ?? error.localizedDescription
        }
    }

    private func handleDroppedFiles(_ providers: [NSItemProvider]) -> Bool {
        var handled = false
        for provider in providers where provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            handled = true
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                let resolvedURL: URL?
                if let data = item as? Data {
                    resolvedURL = URL(dataRepresentation: data, relativeTo: nil)
                } else if let url = item as? URL {
                    resolvedURL = url
                } else {
                    resolvedURL = nil
                }
                guard let fileURL = resolvedURL else { return }
                Task { @MainActor in
                    _ = try? await bridge.sendFile(url: fileURL)
                }
            }
        }
        return handled
    }
}
