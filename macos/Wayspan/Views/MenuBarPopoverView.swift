import AppKit
import SwiftUI
import UniformTypeIdentifiers

struct MenuBarPopoverView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager

    @Environment(\.openSettings) private var openSettings
    @State private var showingPairingSheet = false
    @State private var showingPaywallSheet = false
    @State private var replyDrafts: [String: String] = [:]
    @State private var urlDraft: String = ""
    @State private var isDropTargeted: Bool = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            headerSection

            if let errorMessage = bridge.lastErrorMessage {
                bannerView(text: errorMessage, tint: .red, icon: "exclamationmark.triangle.fill")
            } else if let banner = bridge.isDemoMode ? bridge.demoMode.lastBannerMessage : bridge.lastBannerMessage {
                bannerView(text: banner, tint: .blue, icon: "info.circle.fill")
            }

            if !bridge.isDemoMode && bridge.displayedDevices.isEmpty {
                onboardingCard
            }

            quickActionsSection

            if bridge.activeDevice != nil {
                phoneControlsStrip
            }

            if !bridge.displayedRecentMedia.isEmpty {
                recentMediaStrip
            }

            if bridge.isDemoMode {
                demoControlsBar
            }

            if let report = bridge.latestSelftestReport {
                selftestResultCard(report)
            }

            Divider()

            notificationsSection

            if !bridge.displayedTransfers.isEmpty {
                Divider()
                transfersSection
            }

            Divider()
            footerSection
        }
        .padding(14)
        .frame(width: 420)
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(Color.accentColor, style: StrokeStyle(lineWidth: 2, dash: [6]))
                .opacity(isDropTargeted ? 1 : 0)
                .padding(4)
        )
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            handleDroppedFiles(providers)
        }
        .sheet(isPresented: $showingPairingSheet) {
            PairingSheetView(bridge: bridge, isModal: true)
                .frame(width: 440, height: 540)
        }
        .sheet(isPresented: $showingPaywallSheet) {
            PaywallView(store: store, isModal: true)
                .frame(width: 500, height: 560)
        }
    }

    // MARK: - Header

    private var headerSection: some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Circle()
                        .fill(bridge.displayedConnectionStatus.state.indicatorColor)
                        .frame(width: 9, height: 9)
                    Text(headerTitle)
                        .font(.headline)
                        .lineLimit(1)
                }

                HStack(spacing: 6) {
                    if let route = bridge.activeRoute {
                        Label {
                            Text(activeRouteSummary(route))
                                .font(.caption)
                        } icon: {
                            Image(systemName: route.kind.systemImage)
                                .font(.caption2)
                        }
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(route.status.tintColor.opacity(0.16), in: Capsule())
                        .foregroundStyle(route.status.tintColor)
                    } else {
                        Text(bridge.displayedConnectionStatus.state.displayLabel)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    if let telemetry = bridge.displayedTelemetry {
                        Label {
                            Text("\(telemetry.batteryPercent)%")
                                .font(.caption2.monospacedDigit())
                        } icon: {
                            Image(systemName: telemetry.isCharging ? "battery.100percent.bolt" : "battery.75percent")
                                .font(.caption2)
                        }
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.green.opacity(0.14), in: Capsule())
                        .foregroundStyle(telemetry.batteryPercent <= 20 ? .orange : .green)
                        .help("Phone battery \(telemetry.batteryPercent)% (\(telemetry.networkType), \(telemetry.freeStorageMb / 1024) GB free)")
                    }
                }
            }

            Spacer()

            Button {
                bridge.toggleDemoMode()
                store.setDemoModeActive(bridge.isDemoMode)
            } label: {
                Label(bridge.isDemoMode ? "Demo On" : "Demo Mode", systemImage: bridge.isDemoMode ? "sparkles" : "play.circle")
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 9)
                    .padding(.vertical, 4)
                    .background(
                        bridge.isDemoMode ? Color.purple.opacity(0.22) : Color.secondary.opacity(0.14),
                        in: Capsule()
                    )
                    .foregroundStyle(bridge.isDemoMode ? Color.purple : Color.primary)
            }
            .buttonStyle(.plain)
            .help("Toggle App Review Demo Mode (offline Pixel 9 Pro simulation)")
        }
    }

    private var headerTitle: String {
        if let device = bridge.activeDevice {
            return device.deviceName
        }
        return "Wayspan"
    }

    private func activeRouteSummary(_ route: RouteRecord) -> String {
        if let rtt = route.formattedLatency {
            return "\(route.kind.displayName) · \(rtt)"
        }
        return route.kind.displayName
    }

    // MARK: - Onboarding Card

    private var onboardingCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("No Android Device Paired Yet")
                .font(.subheadline.weight(.semibold))
            Text("Scan a one-time QR code with Wayspan for Android, or launch Demo Mode to explore every sync, route failover, and transfer feature without a phone.")
                .font(.caption)
                .foregroundStyle(.secondary)
            HStack(spacing: 8) {
                Button {
                    showingPairingSheet = true
                } label: {
                    Label("Pair Device", systemImage: "qrcode")
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)

                Button {
                    bridge.enableDemoMode()
                    store.setDemoModeActive(true)
                } label: {
                    Label("Try Demo Mode", systemImage: "sparkles")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
    }

    // MARK: - Quick Actions

    private var quickActionsSection: some View {
        VStack(spacing: 6) {
            HStack(spacing: 6) {
                quickActionButton(title: "Send Clipboard", icon: "doc.on.clipboard") {
                    bridge.sendCurrentPasteboard()
                }
                quickActionButton(title: "Send File", icon: "arrow.up.doc") {
                    pickAndSendFile()
                }
                quickActionButton(title: "Pair Device", icon: "qrcode") {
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
                        Text(bridge.isRunningSelftest ? "Running iroh Self-Test…" : "Run iroh Loopback Self-Test")
                            .lineLimit(1)
                    }
                    .font(.caption.weight(.medium))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                }
                .buttonStyle(.bordered)
                .disabled(bridge.isRunningSelftest)

                Button {
                    NSApp.activate(ignoringOtherApps: true)
                    openSettings()
                } label: {
                    Label("Settings", systemImage: "gearshape")
                        .font(.caption.weight(.medium))
                        .padding(.vertical, 6)
                }
                .buttonStyle(.bordered)
            }
        }
    }

    private func quickActionButton(title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 14, weight: .medium))
                Text(title)
                    .font(.caption2.weight(.medium))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 7)
        }
        .buttonStyle(.bordered)
    }

    // MARK: - Phone Controls Strip (Ring, Media Remote, Open URL, Trusted Auto-Accept)

    private var phoneControlsStrip: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Button {
                    bridge.ringPhone(durationSecs: 20, stop: bridge.displayedIsRinging)
                } label: {
                    Label(
                        bridge.displayedIsRinging ? "Stop Ring" : "Ring Phone",
                        systemImage: bridge.displayedIsRinging ? "bell.slash.fill" : "bell.and.waves.left.and.right.fill"
                    )
                    .font(.caption2.weight(.semibold))
                }
                .buttonStyle(.bordered)
                .tint(bridge.displayedIsRinging ? .red : .accentColor)
                .controlSize(.small)

                Spacer()

                HStack(spacing: 4) {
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
            }

            HStack(spacing: 6) {
                TextField("Open https:// URL on phone…", text: $urlDraft)
                    .textFieldStyle(.roundedBorder)
                    .font(.caption)
                    .onSubmit { submitOpenUrl() }

                Button("Open") { submitOpenUrl() }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                    .disabled(urlDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                Toggle("Auto-Accept", isOn: Binding(
                    get: { bridge.displayedTrustedAutoAccept },
                    set: { bridge.setTrustedAutoAccept($0) }
                ))
                .toggleStyle(.checkbox)
                .font(.caption2)
                .help("Automatically accept files dropped from this trusted paired device")
            }
        }
        .padding(8)
        .background(Color.secondary.opacity(0.06), in: RoundedRectangle(cornerRadius: 8))
    }

    // MARK: - Recent Photos Instant Strip

    private var recentMediaStrip: some View {
        VStack(alignment: .leading, spacing: 5) {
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
                HStack(spacing: 6) {
                    ForEach(bridge.displayedRecentMedia.prefix(8), id: \.mediaId) { media in
                        Button {
                            bridge.pullRecentMedia(mediaId: media.mediaId)
                        } label: {
                            VStack(spacing: 3) {
                                Image(systemName: media.mimeType.hasPrefix("video/") ? "video.fill" : "photo.fill")
                                    .font(.system(size: 16))
                                    .foregroundStyle(Color.accentColor)
                                Text(media.fileName)
                                    .font(.system(size: 9, weight: .medium))
                                    .lineLimit(1)
                                    .frame(width: 68)
                            }
                            .padding(.vertical, 6)
                            .padding(.horizontal, 6)
                            .background(Color.secondary.opacity(0.09), in: RoundedRectangle(cornerRadius: 7))
                        }
                        .buttonStyle(.plain)
                        .help("Pull \(media.fileName) (\(ByteCountFormatter.string(fromByteCount: Int64(media.sizeBytes), countStyle: .file)))")
                    }
                }
            }
        }
    }

    // MARK: - Demo Controls

    private var demoControlsBar: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Demo Controls")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.purple)

            HStack(spacing: 6) {
                Button("Simulate Notif + OTP") {
                    do {
                        try bridge.demoMode.simulateNotificationPair()
                    } catch {
                        // Banner already updated by DemoModeService
                    }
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

                Button("Interrupt Transfer") {
                    _ = try? bridge.demoMode.simulateFileTransfer(
                        fileName: "Vacation_RAW_Batch.zip",
                        fileSize: 24 * 1024 * 1024,
                        startInterrupted: true
                    )
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
            }

            HStack(spacing: 6) {
                Button(lanIsSkipped ? "Restore LAN Wi-Fi" : "Simulate LAN Unreachable") {
                    bridge.demoMode.toggleLanUnreachable()
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)

                Spacer()

                Text("Pro Preview Active")
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.purple)
            }
        }
        .padding(9)
        .background(Color.purple.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
    }

    private var lanIsSkipped: Bool {
        bridge.activeRoutes.first(where: { $0.kind == .lanDirect })?.status == .skipped
    }

    // MARK: - Self-Test Card

    private func selftestResultCard(_ report: LoopbackSelftestReport) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Label(
                    report.passed ? "iroh QUIC Self-Test Passed" : "iroh QUIC Self-Test Failed",
                    systemImage: report.passed ? "checkmark.seal.fill" : "xmark.seal.fill"
                )
                .font(.caption.weight(.semibold))
                .foregroundStyle(report.passed ? .green : .red)
                Spacer()
                Text(String(format: "%.1f MB/s · %llu ms", report.throughputMbps, report.reconnectMs))
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
            Text(report.summary)
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
        .padding(8)
        .background((report.passed ? Color.green : Color.red).opacity(0.1), in: RoundedRectangle(cornerRadius: 8))
    }

    // MARK: - Notifications Feed

    private var notificationsSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("Notifications")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Text("OTP / 2FA codes blocked by policy")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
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
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 5) {
                                    if item.isOtpRedacted {
                                        Image(systemName: "lock.slash.fill")
                                            .font(.caption2)
                                            .foregroundStyle(.orange)
                                    }
                                    Text(item.appName)
                                        .font(.caption2.weight(.semibold))
                                        .foregroundStyle(item.isOtpRedacted ? .orange : .secondary)
                                    if item.isOtpRedacted {
                                        Text("OTP Redacted")
                                            .font(.caption2.weight(.semibold))
                                            .padding(.horizontal, 5)
                                            .padding(.vertical, 1)
                                            .background(Color.orange.opacity(0.18), in: Capsule())
                                            .foregroundStyle(.orange)
                                    }
                                    Spacer()
                                    Text(item.timestamp, style: .relative)
                                        .font(.caption2)
                                        .foregroundStyle(.tertiary)
                                }
                                Text(item.title)
                                    .font(.caption.weight(.medium))
                                Text(item.body)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)

                                if !item.isOtpRedacted {
                                    HStack(spacing: 5) {
                                        TextField(
                                            "Quick reply…",
                                            text: Binding(
                                                get: { replyDrafts[item.id] ?? "" },
                                                set: { replyDrafts[item.id] = $0 }
                                            )
                                        )
                                        .textFieldStyle(.roundedBorder)
                                        .font(.caption2)
                                        .onSubmit { submitReply(for: item) }

                                        Button("Reply") { submitReply(for: item) }
                                            .buttonStyle(.borderedProminent)
                                            .controlSize(.mini)
                                            .disabled((replyDrafts[item.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                                        Button {
                                            try? bridge.dismissNotification(id: item.id)
                                        } label: {
                                            Image(systemName: "xmark")
                                        }
                                        .buttonStyle(.bordered)
                                        .controlSize(.mini)
                                        .help("Dismiss on Mac and Android")
                                    }
                                    .padding(.top, 2)
                                }
                            }
                            .padding(8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(
                                (item.isOtpRedacted ? Color.orange.opacity(0.08) : Color.secondary.opacity(0.07)),
                                in: RoundedRectangle(cornerRadius: 7)
                            )
                        }
                    }
                }
                .frame(maxHeight: 165)
            }
        }
    }

    // MARK: - Transfers Feed

    private var transfersSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Transfers")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)

            ForEach(bridge.displayedTransfers.prefix(3)) { item in
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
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

                    HStack {
                        Text(item.status.label)
                            .font(.caption2)
                            .foregroundStyle(transferTint(item.status))
                        Spacer()
                        if case .interrupted = item.status, bridge.isDemoMode {
                            Button("Resume") {
                                _ = try? bridge.demoMode.resumeInterruptedTransfer(id: item.id)
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.mini)
                        } else if !item.shortHash.isEmpty {
                            Text("SHA-256 \(item.shortHash)…")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.tertiary)
                        }
                    }
                }
                .padding(7)
                .background(Color.secondary.opacity(0.06), in: RoundedRectangle(cornerRadius: 7))
            }
        }
    }

    private func transferTint(_ status: TransferItemStatus) -> Color {
        switch status {
        case .verified, .queued: return .green
        case .inProgress: return .blue
        case .interrupted: return .orange
        case .blocked, .failed: return .red
        }
    }

    // MARK: - Footer

    private var footerSection: some View {
        HStack {
            Button {
                showingPaywallSheet = true
            } label: {
                Label(store.entitlementState.badgeTitle, systemImage: store.isProUnlocked ? "crown.fill" : "sparkles")
                    .font(.caption2.weight(.semibold))
            }
            .buttonStyle(.plain)
            .foregroundStyle(store.isProUnlocked ? .orange : .accentColor)

            Spacer()

            Button {
                let diag = bridge.exportDiagnosticsJson()
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(diag, forType: .string)
            } label: {
                Label("Diagnostics", systemImage: "doc.text.magnifyingglass")
                    .font(.caption2)
            }
            .buttonStyle(.plain)
            .foregroundStyle(.secondary)
            .help("Copy zero-PII diagnostics JSON to clipboard for beta feedback")

            Button("Quit Wayspan") {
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
        .padding(7)
        .background(tint.opacity(0.11), in: RoundedRectangle(cornerRadius: 7))
    }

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
            replyDrafts[item.id] = nil
        }
    }

    private func submitOpenUrl() {
        let trimmed = urlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if (try? bridge.openUrlOnPhone(trimmed)) != nil {
            urlDraft = ""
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
