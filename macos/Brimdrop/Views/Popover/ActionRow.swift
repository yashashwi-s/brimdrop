import AppKit
import SwiftUI

struct ActionRow: View {
    @Bindable var bridge: CoreBridge
    let isConnected: Bool
    let isDropTargeted: Bool
    let now: Date
    let onSendFiles: ([URL]) -> Void
    let onShowFeedback: (String) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showingLinkField = false
    @State private var linkText = ""
    @State private var isClipboardHovered = false
    @FocusState private var linkFieldFocused: Bool

    private var phoneName: String {
        bridge.activePhoneName
    }

    private var clipboardPrimaryLine: String {
        if !bridge.autoSyncClipboard {
            return "Clipboard auto-sync off"
        }
        if let state = bridge.displayedClipboardState {
            if !state.peerInSync {
                return "Waiting for \(phoneName)…"
            }
            let trimmed = state.preview
                .replacingOccurrences(of: "\n", with: " ")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                let shortPreview = trimmed.count > 24 ? "\(trimmed.prefix(24))…" : trimmed
                return "Synced · \"\(shortPreview)\""
            }
            return "Clipboard synced"
        }
        if let latest = bridge.displayedClipboardHistory.first {
            let trimmed = latest.preview
                .replacingOccurrences(of: "\n", with: " ")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                let shortPreview = trimmed.count > 24 ? "\(trimmed.prefix(24))…" : trimmed
                return "Synced · \"\(shortPreview)\""
            }
        }
        return "Sync clipboard"
    }

    private var clipboardSecondaryLine: String {
        if let state = bridge.displayedClipboardState {
            if !state.peerInSync {
                return "Click to push now"
            }
            let tsMs = state.lastSyncedAtMs ?? state.updatedAtMs
            let date = Date(timeIntervalSince1970: TimeInterval(tsMs) / 1000.0)
            let rel = BrimTimeFormatter.compactRelative(from: date, now: now)
            return rel == "now" ? "just now · click to resync" : "\(rel) ago · click to resync"
        }
        if let status = bridge.clipboardStatusText, !status.isEmpty {
            return status
        }
        return isConnected ? "Click to send Mac clipboard" : "Will sync when reconnected"
    }

    var body: some View {
        VStack(spacing: 8) {
            dropAndSendZone
            quickUtilityStrip

            if showingLinkField {
                inlineLinkDrawer
                    .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
    }

    // MARK: - Interactive Drop & Send Zone

    private var dropAndSendZone: some View {
        VStack(spacing: 9) {
            HStack(spacing: 6) {
                Image(systemName: isDropTargeted ? "arrow.down.circle.fill" : "arrow.up.circle.fill")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(isDropTargeted || isConnected ? Brim.accent : .secondary)

                Text(isDropTargeted ? "Release to send to \(phoneName)" : "Drop files or folders to send")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(isDropTargeted ? Brim.accentText : .primary)
                    .lineLimit(1)

                Spacer(minLength: 4)

                if bridge.isPopoverPinned {
                    HStack(spacing: 3) {
                        Image(systemName: "pin.fill")
                            .font(.system(size: 8.5, weight: .bold))
                        Text("Pinned")
                            .font(.system(size: 10, weight: .semibold))
                    }
                    .foregroundStyle(Brim.accentText)
                    .padding(.horizontal, 6)
                    .frame(height: 17)
                    .background(Brim.accent.opacity(0.14), in: Capsule())
                } else {
                    Text("or menu bar icon")
                        .font(.system(size: 10.5))
                        .foregroundStyle(.tertiary)
                        .lineLimit(1)
                }
            }

            HStack(spacing: 8) {
                Button {
                    presentFilesPicker()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "doc.badge.plus")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(isConnected ? Brim.accentText : .secondary)
                        Text("Send Files…")
                            .lineLimit(1)
                    }
                }
                .buttonStyle(BrimTileButtonStyle(height: 32))
                .disabled(!isConnected)

                Button {
                    presentFolderPicker()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "folder.badge.plus")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(isConnected ? Brim.accentText : .secondary)
                        Text("Send Folder…")
                            .lineLimit(1)
                    }
                }
                .buttonStyle(BrimTileButtonStyle(height: 32))
                .disabled(!isConnected)
            }
        }
        .padding(10)
        .background {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(isDropTargeted ? Brim.accent.opacity(0.11) : Brim.surfaceWell)
        }
        .overlay {
            if isDropTargeted {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Brim.accent, lineWidth: 1.5)
            } else {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(
                        Brim.borderSubtle,
                        style: StrokeStyle(lineWidth: 1, dash: [5, 4])
                    )
            }
        }
        .animation(Brim.fade(reduceMotion: reduceMotion), value: isDropTargeted)
    }

    // MARK: - Quick Utility Strip (Clipboard Preview Pill + Open Link Pill)

    private var quickUtilityStrip: some View {
        HStack(spacing: 8) {
            Button {
                NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                bridge.sendCurrentPasteboard()
            } label: {
                HStack(spacing: 9) {
                    BrimIconWell(systemName: "doc.on.clipboard", tint: Brim.cyan, size: 26, iconSize: 11.5)

                    VStack(alignment: .leading, spacing: 1) {
                        Text(clipboardPrimaryLine)
                            .font(.system(size: 11.5, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .truncationMode(.tail)

                        Text(clipboardSecondaryLine)
                            .font(.system(size: 10.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }

                    Spacer(minLength: 4)

                    Image(systemName: "arrow.up.forward.circle")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(isClipboardHovered ? Brim.cyan : .secondary)
                }
                .padding(.horizontal, 9)
                .frame(maxWidth: .infinity)
                .frame(height: 40)
                .background {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(isClipboardHovered ? Brim.surfaceCardElevated : Brim.surfaceCard)
                }
                .overlay {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .strokeBorder(
                            LinearGradient(
                                colors: [Brim.specularTop, Brim.borderSubtle],
                                startPoint: .top,
                                endPoint: .bottom
                            ),
                            lineWidth: 0.75
                        )
                }
            }
            .buttonStyle(.plain)
            .disabled(bridge.activeDevice == nil)
            .opacity(bridge.activeDevice == nil ? 0.45 : 1.0)
            .onHover { hovering in
                isClipboardHovered = hovering
            }
            .help("Sync your Mac clipboard to \(phoneName)")

            Button {
                toggleLinkField()
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: "link")
                        .font(.system(size: 12, weight: .semibold))
                    Text("Link")
                        .font(.system(size: 12, weight: .medium))
                }
            }
            .buttonStyle(BrimTileButtonStyle(isActive: showingLinkField, height: 40))
            .frame(width: 78)
            .disabled(!isConnected)
            .help("Open a URL on \(phoneName)")
        }
    }

    // MARK: - Expandable Inline Link Drawer

    private var inlineLinkDrawer: some View {
        HStack(spacing: 8) {
            TextField("https://example.com…", text: $linkText)
                .textFieldStyle(.plain)
                .font(.system(size: 12.5))
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
                }
                .focused($linkFieldFocused)
                .onSubmit {
                    submitLink()
                }
                .onExitCommand {
                    closeLinkField()
                }

            Button("Open") {
                submitLink()
            }
            .buttonStyle(BrimPrimaryButtonStyle(height: 32))
            .disabled(linkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .padding(8)
        .background(Brim.surfaceCard, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
        }
    }

    // MARK: - Actions

    private func toggleLinkField() {
        withAnimation(Brim.snap(reduceMotion: reduceMotion)) {
            if showingLinkField {
                showingLinkField = false
                linkText = ""
            } else {
                if let clip = bridge.clipboardWatcher.currentPasteboardText(),
                   let parsed = URL(string: clip.trimmingCharacters(in: .whitespacesAndNewlines)),
                   let scheme = parsed.scheme?.lowercased(),
                   scheme == "https" || scheme == "http",
                   parsed.host != nil
                {
                    linkText = clip.trimmingCharacters(in: .whitespacesAndNewlines)
                } else {
                    linkText = ""
                }
                showingLinkField = true
                linkFieldFocused = true
            }
        }
    }

    private func closeLinkField() {
        withAnimation(Brim.snap(reduceMotion: reduceMotion)) {
            showingLinkField = false
            linkText = ""
        }
    }

    private func submitLink() {
        let trimmed = linkText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let normalized = trimmed.contains("://") ? trimmed : "https://\(trimmed)"
        Task {
            do {
                try await bridge.openUrlOnPhone(normalized)
                closeLinkField()
            } catch {
                onShowFeedback((error as? FfiError)?.userFriendlyMessage ?? "Enter a valid web link")
            }
        }
    }

    private func presentFilesPicker() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = true
        panel.prompt = "Send Files"
        if panel.runModal() == .OK, !panel.urls.isEmpty {
            onSendFiles(panel.urls)
        }
    }

    private func presentFolderPicker() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.prompt = "Send Folder"
        if panel.runModal() == .OK, !panel.urls.isEmpty {
            onSendFiles(panel.urls)
        }
    }
}
