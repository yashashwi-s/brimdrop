import AppKit
import SwiftUI

struct NotificationsSection: View {
    @Bindable var bridge: CoreBridge
    let notifications: [NotificationFeedItem]
    let now: Date
    let onShowFeedback: (String) -> Void

    @State private var replyingToId: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            HStack {
                BrimSectionLabel(title: "Notifications")
                Spacer()
                if !notifications.isEmpty {
                    Button("Clear All") {
                        bridge.clearAllNotifications()
                    }
                    .buttonStyle(.plain)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, Brim.sp16)

            if notifications.isEmpty {
                Text("You're all caught up")
                    .font(.callout)
                    .foregroundStyle(.tertiary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 24)
            } else {
                ScrollView {
                    LazyVStack(spacing: 2) {
                        ForEach(notifications) { item in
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
                    .padding(.horizontal, Brim.sp8)
                    .padding(.bottom, Brim.sp4)
                }
                .frame(maxHeight: 260)
            }
        }
        .padding(.top, Brim.sp12)
        .padding(.bottom, Brim.sp8)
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
        VStack(alignment: .leading, spacing: Brim.sp8) {
            HStack(alignment: .top, spacing: Brim.sp8) {
                ZStack {
                    Circle()
                        .fill(Brim.fillQuiet)
                        .frame(width: 20, height: 20)
                    if item.isOtpRedacted {
                        Image(systemName: "lock.fill")
                            .font(.system(size: 10))
                            .foregroundStyle(.secondary)
                    } else {
                        Text(appInitial.isEmpty ? "A" : appInitial)
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.top, 1)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: Brim.sp4) {
                        Text("\(item.appName) · \(BrimTimeFormatter.compactRelative(from: item.timestamp, now: now))")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)

                        Spacer(minLength: Brim.sp4)

                        if isHovered && !isReplying {
                            hoverActions
                        }
                    }

                    if item.isOtpRedacted {
                        Text("Code hidden for your security")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    } else {
                        if !item.title.isEmpty {
                            Text(item.title)
                                .font(.body.weight(.semibold))
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                        }
                        if !item.body.isEmpty {
                            Text(item.body)
                                .font(.callout)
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
                HStack(spacing: Brim.sp8) {
                    TextField("Reply…", text: $replyText)
                        .textFieldStyle(.roundedBorder)
                        .font(.callout)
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
                    .buttonStyle(BrimPrimaryButtonStyle())
                    .disabled(replyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .padding(.leading, 28)
            }
        }
        .padding(.horizontal, Brim.sp8)
        .padding(.vertical, Brim.sp8)
        .background {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(isHovered || isReplying ? Brim.fillQuiet : Color.clear)
        }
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
                        .font(.system(size: 11))
                }
                .buttonStyle(BrimIconButtonStyle())
                .frame(width: 22, height: 22)
                .help("Reply")

                if let url = item.firstSafeURL {
                    Button {
                        NSWorkspace.shared.open(url)
                    } label: {
                        Image(systemName: "safari")
                            .font(.system(size: 11))
                    }
                    .buttonStyle(BrimIconButtonStyle())
                    .frame(width: 22, height: 22)
                    .help("Open link")
                }
            }

            Button {
                Task {
                    try? await bridge.dismissNotification(id: item.id)
                }
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 10, weight: .semibold))
            }
            .buttonStyle(BrimIconButtonStyle())
            .frame(width: 22, height: 22)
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
