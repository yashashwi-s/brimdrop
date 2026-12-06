import AppKit
import SwiftUI

struct ActionRow: View {
    @Bindable var bridge: CoreBridge
    let isConnected: Bool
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

    private var clipboardTitleText: String {
        if !bridge.autoSyncClipboard {
            return "Clipboard sync off"
        }
        if let state = bridge.displayedClipboardState {
            if !state.peerInSync {
                return "Waiting for \(phoneName)…"
            }
            if Self.isImagePreview(mimeType: state.mimeType, preview: state.preview) {
                return "Synced · Photo"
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
            if Self.isImagePreview(mimeType: nil, preview: trimmed) {
                return "Synced · Photo"
            }
            if !trimmed.isEmpty {
                let shortPreview = trimmed.count > 24 ? "\(trimmed.prefix(24))…" : trimmed
                return "Synced · \"\(shortPreview)\""
            }
        }
        return "Sync clipboard"
    }

    private var clipboardTimeHint: String? {
        guard bridge.autoSyncClipboard, let state = bridge.displayedClipboardState, state.peerInSync else {
            return nil
        }
        let tsMs = state.lastSyncedAtMs ?? state.updatedAtMs
        let date = Date(timeIntervalSince1970: TimeInterval(tsMs) / 1000.0)
        return BrimTimeFormatter.compactRelative(from: date, now: now)
    }

    private static func isImagePreview(mimeType: String?, preview: String) -> Bool {
        if let mime = mimeType?.lowercased(), mime.hasPrefix("image/") {
            return true
        }
        let lower = preview.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return lower == "[image/png]"
            || lower == "[image/jpeg]"
            || lower == "[image/jpg]"
            || lower == "[image/webp]"
            || lower == "photo"
            || lower.hasPrefix("image (")
            || lower.hasPrefix("image from ")
    }

    var body: some View {
        VStack(spacing: 8) {
            // Row 1: Clean 2-column native Files & Folder buttons (zero nested boxes)
            HStack(spacing: 8) {
                Button {
                    presentFilesPicker()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "doc.badge.plus")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        Text("Send Files…")
                            .lineLimit(1)
                    }
                }
                .buttonStyle(BrimTileButtonStyle(height: 34))
                .disabled(!isConnected)

                Button {
                    presentFolderPicker()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "folder.badge.plus")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)
                        Text("Send Folder…")
                            .lineLimit(1)
                    }
                }
                .buttonStyle(BrimTileButtonStyle(height: 34))
                .disabled(!isConnected)
            }

            // Row 2: Clean single-row Clipboard + Link utility bar
            HStack(spacing: 8) {
                Button {
                    NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                    bridge.sendCurrentPasteboard()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "doc.on.clipboard")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.secondary)

                        Text(clipboardTitleText)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .truncationMode(.tail)

                        Spacer(minLength: 4)

                        if let timeHint = clipboardTimeHint {
                            Text(timeHint)
                                .font(.system(size: 10.5).monospacedDigit())
                                .foregroundStyle(.tertiary)
                        }

                        Image(systemName: "arrow.up.forward")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundStyle(isClipboardHovered ? .primary : .tertiary)
                    }
                    .padding(.horizontal, 10)
                    .frame(maxWidth: .infinity)
                    .frame(height: 34)
                    .background {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(isClipboardHovered ? Brim.fillHover : Brim.fillQuiet)
                    }
                    .overlay {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
                    }
                }
                .buttonStyle(.plain)
                .disabled(bridge.activeDevice == nil)
                .opacity(bridge.activeDevice == nil ? 0.40 : 1.0)
                .onHover { hovering in
                    isClipboardHovered = hovering
                }
                .help("Sync your Mac clipboard (text or photo) to \(phoneName)")

                Button {
                    toggleLinkField()
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "link")
                            .font(.system(size: 11.5, weight: .medium))
                            .foregroundStyle(showingLinkField ? .primary : .secondary)
                        Text("Link")
                            .font(.system(size: 12, weight: .medium))
                    }
                }
                .buttonStyle(BrimTileButtonStyle(isActive: showingLinkField, height: 34))
                .frame(width: 72)
                .disabled(!isConnected)
                .help("Open a URL on \(phoneName)")
            }

            if showingLinkField {
                HStack(spacing: 6) {
                    TextField("https://example.com…", text: $linkText)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .padding(.horizontal, 9)
                        .frame(height: 30)
                        .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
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
                    .buttonStyle(BrimPrimaryButtonStyle(height: 30))
                    .disabled(linkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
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
