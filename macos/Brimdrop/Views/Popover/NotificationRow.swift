import AppKit
import SwiftUI

struct NotificationsSection: View {
    @Bindable var bridge: CoreBridge
    let notifications: [NotificationFeedItem]
    let now: Date
    let onShowFeedback: (String) -> Void

    @State private var replyingToId: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            BrimSectionHeader("Notifications", count: notifications.count) {
                if !notifications.isEmpty {
                    Button("Clear All") {
                        bridge.clearAllNotifications()
                    }
                    .buttonStyle(.plain)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 14)

            if notifications.isEmpty {
                emptyStateCard
                    .padding(.horizontal, 12)
            } else {
                BrimSettingsCard(cornerRadius: 11) {
                    ScrollView {
                        LazyVStack(spacing: 0) {
                            ForEach(Array(notifications.enumerated()), id: \.element.id) { idx, item in
                                if idx > 0 {
                                    BrimDivider(leadingInset: 40)
                                }
                                NotificationRow(
                                    bridge: bridge,
                                    item: item,
                                    now: now,
                                    isReplying: replyingToId == item.id,
                                    onToggleReply: {
                                        replyingToId = (replyingToId == item.id) ? nil : item.id
                                    },
                                    onShowFeedback: onShowFeedback
                                )
                            }
                        }
                    }
                    .frame(maxHeight: 204)
                }
                .padding(.horizontal, 12)
            }
        }
        .padding(.vertical, 10)
    }

    private var emptyStateCard: some View {
        BrimSettingsCard(cornerRadius: 11) {
            VStack(spacing: 6) {
                ZStack {
                    Circle()
                        .fill(Brim.emerald.opacity(0.12))
                        .frame(width: 26, height: 26)
                    Image(systemName: "checkmark")
                        .font(.system(size: 11.5, weight: .bold))
                        .foregroundStyle(Brim.emerald)
                }

                Text("All caught up")
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundStyle(.secondary)

                Text("Phone notifications appear here automatically")
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
                    .multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .padding(.horizontal, 12)
        }
    }
}

private struct NotificationRow: View {
    @Bindable var bridge: CoreBridge
    let item: NotificationFeedItem
    let now: Date
    let isReplying: Bool
    let onToggleReply: () -> Void
    let onShowFeedback: (String) -> Void

    @State private var isHovered = false
    @State private var replyText = ""
    @FocusState private var replyFocused: Bool

    private var appInitial: String {
        String(item.appName.trimmingCharacters(in: .whitespacesAndNewlines).prefix(1)).uppercased()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 9) {
                if item.isOtpRedacted {
                    BrimIconWell(systemName: "lock.shield.fill", tint: Brim.amber, size: 22, iconSize: 10.5)
                        .padding(.top, 1)
                } else {
                    ZStack {
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .fill(Brim.surfaceWell)
                        Text(appInitial.isEmpty ? "A" : appInitial)
                            .font(.system(size: 10.5, weight: .bold))
                            .foregroundStyle(.secondary)
                    }
                    .frame(width: 22, height: 22)
                    .padding(.top, 1)
                }

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        Text("\(item.appName) · \(BrimTimeFormatter.compactRelative(from: item.timestamp, now: now))")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(item.isOtpRedacted ? Brim.amber : .secondary)
                            .lineLimit(1)

                        Spacer(minLength: 4)

                        if isHovered && !isReplying {
                            hoverActions
                        }
                    }

                    if item.isOtpRedacted {
                        Text("Verification code shielded on phone")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    } else {
                        if !item.title.isEmpty {
                            Text(item.title)
                                .font(.system(size: 12.5, weight: .semibold))
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                        }
                        if !item.body.isEmpty {
                            Text(item.body)
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                                .lineLimit(2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            }
            .contentShape(Rectangle())
            .onTapGesture {
                guard !item.isOtpRedacted else { return }
                onToggleReply()
                if !isReplying {
                    replyFocused = true
                }
            }

            if isReplying && !item.isOtpRedacted {
                HStack(spacing: 6) {
                    TextField("Reply…", text: $replyText)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .padding(.horizontal, 9)
                        .frame(height: 28)
                        .background(Brim.surfaceWell, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
                        }
                        .focused($replyFocused)
                        .onSubmit {
                            sendReply()
                        }
                        .onExitCommand {
                            replyText = ""
                            onToggleReply()
                        }

                    Button("Send") {
                        sendReply()
                    }
                    .buttonStyle(BrimPrimaryButtonStyle(height: 28))
                    .disabled(replyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .padding(.leading, 31)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 9)
        .background(isHovered || isReplying ? Brim.fillQuiet : Color.clear)
        .onHover { hovering in
            isHovered = hovering
        }
    }

    private var hoverActions: some View {
        HStack(spacing: 2) {
            if !item.isOtpRedacted {
                Button {
                    onToggleReply()
                    replyFocused = true
                } label: {
                    Image(systemName: "arrowshape.turn.up.left")
                        .font(.system(size: 10.5, weight: .medium))
                }
                .buttonStyle(BrimIconButtonStyle(size: 20))
                .help("Reply")

                if let url = item.firstSafeURL {
                    Button {
                        NSWorkspace.shared.open(url)
                    } label: {
                        Image(systemName: "safari")
                            .font(.system(size: 10.5, weight: .medium))
                    }
                    .buttonStyle(BrimIconButtonStyle(size: 20))
                    .help("Open link")
                }
            }

            Button {
                Task {
                    try? await bridge.dismissNotification(id: item.id)
                }
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 9.5, weight: .bold))
            }
            .buttonStyle(BrimIconButtonStyle(size: 20))
            .help("Dismiss")
        }
    }

    private func sendReply() {
        let trimmed = replyText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task {
            do {
                try await bridge.replyToNotification(id: item.id, text: trimmed)
                replyText = ""
                onToggleReply()
            } catch {
                onShowFeedback((error as? FfiError)?.userFriendlyMessage ?? "Couldn't send reply")
            }
        }
    }
}
