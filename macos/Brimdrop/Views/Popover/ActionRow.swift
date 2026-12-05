import AppKit
import SwiftUI

struct ActionRow: View {
    @Bindable var bridge: CoreBridge
    let isConnected: Bool
    let onSendFiles: ([URL]) -> Void
    let onShowFeedback: (String) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showingLinkField = false
    @State private var linkText = ""
    @FocusState private var linkFieldFocused: Bool

    var body: some View {
        VStack(spacing: Brim.sp8) {
            HStack(spacing: Brim.sp8) {
                Button {
                    presentFilePicker()
                } label: {
                    Label("Send File…", systemImage: "arrow.up.doc")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
                }
                .buttonStyle(BrimTileButtonStyle())
                .disabled(!isConnected)

                Button {
                    bridge.sendCurrentPasteboard()
                    if let error = bridge.lastErrorMessage {
                        onShowFeedback(error)
                    } else if let banner = bridge.lastBannerMessage {
                        onShowFeedback(banner)
                    }
                } label: {
                    Label("Clipboard", systemImage: "doc.on.clipboard")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
                }
                .buttonStyle(BrimTileButtonStyle())
                .disabled(!isConnected)

                Button {
                    toggleLinkField()
                } label: {
                    Label("Link", systemImage: "link")
                        .labelStyle(.titleAndIcon)
                        .lineLimit(1)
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
            } else if isConnected {
                Text("or drop files anywhere here")
                    .font(.subheadline)
                    .foregroundStyle(.tertiary)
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
        do {
            try bridge.openUrlOnPhone(normalized)
            onShowFeedback("Opened link on phone")
            closeLinkField()
        } catch {
            onShowFeedback((error as? FfiError)?.userFriendlyMessage ?? "Enter a valid web link")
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
