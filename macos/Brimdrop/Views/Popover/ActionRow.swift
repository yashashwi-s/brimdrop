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
    @FocusState private var linkFieldFocused: Bool

    private var phoneName: String {
        bridge.activeDevice?.deviceName ?? "phone"
    }

    private var clipboardStatusLine: String {
        if !bridge.autoSyncClipboard {
            return "Clipboard auto-sync off"
        }
        if let state = bridge.displayedClipboardState {
            if !state.peerInSync {
                return "Clipboard waiting for \(phoneName)…"
            }
            let tsMs = state.lastSyncedAtMs ?? state.updatedAtMs
            let date = Date(timeIntervalSince1970: TimeInterval(tsMs) / 1000.0)
            let rel = BrimTimeFormatter.compactRelative(from: date, now: now)
            let timeLabel = rel == "now" ? "just now" : "\(rel) ago"
            let trimmedPreview = state.preview
                .replacingOccurrences(of: "\n", with: " ")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedPreview.isEmpty {
                let shortPreview = trimmedPreview.count > 26
                    ? "\(trimmedPreview.prefix(26))…"
                    : trimmedPreview
                return "Synced · \"\(shortPreview)\" · \(timeLabel)"
            }
            return "Clipboard synced · \(timeLabel)"
        }
        if let status = bridge.clipboardStatusText, !status.isEmpty {
            return status
        }
        return isConnected ? "or drop files anywhere here" : "Clipboard will sync when \(phoneName) reconnects"
    }

    var body: some View {
        VStack(spacing: Brim.sp8) {
            HStack(spacing: Brim.sp8) {
                Button {
                    presentFilePicker()
                } label: {
                    Label("Send File…", systemImage: "arrow.up.doc")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
                .buttonStyle(BrimTileButtonStyle())
                .disabled(!isConnected)

                Button {
                    bridge.sendCurrentPasteboard()
                } label: {
                    Label("Sync clipboard", systemImage: "doc.on.clipboard")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
                        .minimumScaleFactor(0.82)
                }
                .buttonStyle(BrimTileButtonStyle())
                .disabled(bridge.activeDevice == nil)
                .help("Sync your Mac clipboard to \(phoneName)")

                Button {
                    toggleLinkField()
                } label: {
                    Label("Link", systemImage: "link")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
                .buttonStyle(BrimTileButtonStyle(isActive: showingLinkField))
                .disabled(!isConnected)
            }

            if showingLinkField {
                HStack(spacing: Brim.sp8) {
                    TextField("Paste a link…", text: $linkText)
                        .textFieldStyle(.roundedBorder)
                        .font(.callout)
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
                    .buttonStyle(BrimPrimaryButtonStyle())
                    .disabled(linkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .transition(.opacity.combined(with: .move(edge: .top)))
            } else {
                Text(clipboardStatusLine)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
        }
        .padding(.horizontal, Brim.sp16)
        .padding(.vertical, Brim.sp12)
    }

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

    private func presentFilePicker() {
        NSApp.activate(ignoringOtherApps: true)
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.prompt = "Send"
        if panel.runModal() == .OK, !panel.urls.isEmpty {
            onSendFiles(panel.urls)
        }
    }
}
