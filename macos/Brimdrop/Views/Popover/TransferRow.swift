import AppKit
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Top-of-Popover Incoming File Offer Stack

struct IncomingOfferStack: View {
    @Bindable var bridge: CoreBridge
    let pendingOffers: [PendingFileOffer]

    var body: some View {
        VStack(spacing: 8) {
            ForEach(pendingOffers) { offer in
                IncomingOfferCard(bridge: bridge, offer: offer)
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 10)
        .padding(.bottom, 2)
    }
}

private struct IncomingOfferCard: View {
    @Bindable var bridge: CoreBridge
    let offer: PendingFileOffer

    private var saveFolderName: String {
        URL(fileURLWithPath: bridge.effectiveSaveFolderPath).lastPathComponent
    }

    private var folderHint: String? {
        guard let rel = offer.relativePath, !rel.isEmpty else { return nil }
        let parts = rel.split(separator: "/").map(String.init)
        guard parts.count >= 2 else { return nil }
        return parts.dropLast().joined(separator: "/")
    }

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1.0)) { context in
            let remaining = Int(ceil(offer.remainingSeconds(at: context.date)))
            let fraction = offer.remainingFraction(at: context.date)

            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 6) {
                    Circle()
                        .fill(offer.expiredMessage == nil ? Color.primary.opacity(0.75) : Brim.danger)
                        .frame(width: 6, height: 6)

                    Text("INCOMING FROM \(bridge.activePhoneName.uppercased())")
                        .font(.system(size: 10, weight: .semibold))
                        .tracking(0.55)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)

                    Spacer(minLength: 4)

                    if offer.expiredMessage == nil {
                        Text("\(remaining)s")
                            .font(.system(size: 11, weight: .medium).monospacedDigit())
                            .foregroundStyle(remaining <= 10 ? Brim.danger : .secondary)
                            .contentTransition(.numericText())
                    }
                }

                HStack(spacing: 10) {
                    Image(nsImage: fileIcon(for: offer.fileName))
                        .resizable()
                        .interpolation(.high)
                        .frame(width: 28, height: 28)

                    VStack(alignment: .leading, spacing: 2) {
                        Text(offer.fileName)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .truncationMode(.middle)

                        if let expired = offer.expiredMessage {
                            Text(expired)
                                .font(.system(size: 11.5))
                                .foregroundStyle(Brim.danger)
                        } else if let folderHint {
                            Text("\(offer.formattedSize) · \(saveFolderName)/\(folderHint)")
                                .font(.system(size: 11.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        } else {
                            Text("\(offer.formattedSize) · Saves to \(saveFolderName)")
                                .font(.system(size: 11.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        }
                    }

                    Spacer(minLength: 0)
                }

                if offer.expiredMessage == nil {
                    BrimProgressTrack(progress: fraction, height: 3)

                    HStack(spacing: 8) {
                        Button("Decline") {
                            NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                            bridge.respondToFileOffer(transferId: offer.transferId, accept: false)
                        }
                        .frame(maxWidth: .infinity)
                        .buttonStyle(BrimSecondaryButtonStyle(height: 30))

                        Button("Accept") {
                            NSHapticFeedbackManager.defaultPerformer.perform(.generic, performanceTime: .default)
                            bridge.respondToFileOffer(transferId: offer.transferId, accept: true)
                        }
                        .frame(maxWidth: .infinity)
                        .buttonStyle(BrimPrimaryButtonStyle(height: 30))
                    }
                }
            }
            .padding(12)
            .background {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(Brim.surfaceCardElevated)
            }
            .overlay {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.20), lineWidth: 0.75)
            }
        }
    }

    private func fileIcon(for fileName: String) -> NSImage {
        let ext = (fileName as NSString).pathExtension
        if let utType = ext.isEmpty ? nil : UTType(filenameExtension: ext) {
            return NSWorkspace.shared.icon(for: utType)
        }
        return NSWorkspace.shared.icon(for: .data)
    }
}

// MARK: - Live & Recent Transfers Section

struct TransferSection: View {
    @Bindable var bridge: CoreBridge
    let transfers: [TransferFeedItem]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            BrimSectionHeader("Transfers", count: transfers.count)
                .padding(.horizontal, 14)

            BrimSettingsCard(cornerRadius: 9) {
                VStack(spacing: 0) {
                    ForEach(Array(transfers.prefix(4).enumerated()), id: \.element.id) { idx, item in
                        if idx > 0 {
                            BrimDivider(leadingInset: 44)
                        }
                        TransferRow(bridge: bridge, item: item)
                    }
                }
            }
            .padding(.horizontal, 14)
        }
        .padding(.vertical, 10)
    }
}

private struct TransferRow: View {
    @Bindable var bridge: CoreBridge
    let item: TransferFeedItem

    @State private var isHovered = false

    private var phoneName: String {
        bridge.activePhoneName
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                Image(nsImage: fileIcon(for: item))
                    .resizable()
                    .interpolation(.high)
                    .frame(width: 24, height: 24)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(item.fileName)
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .truncationMode(.middle)

                        Spacer(minLength: 4)

                        trailingAccessory
                    }

                    subtitleRow
                }
            }

            if case .inProgress(let progress) = item.status {
                progressBar(progress: progress)
                    .padding(.leading, 34)
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(isHovered ? Brim.fillQuiet : Color.clear)
        .onHover { hovering in
            isHovered = hovering
        }
    }

    @ViewBuilder
    private var trailingAccessory: some View {
        switch item.status {
        case .inProgress(let progress):
            HStack(spacing: 6) {
                if item.phase == .transferring {
                    let pct = Int((min(max(progress, 0), 1) * 100).rounded())
                    Text("\(pct)%")
                        .font(.system(size: 11, weight: .medium).monospacedDigit())
                        .foregroundStyle(.secondary)
                        .contentTransition(.numericText())
                }

                if item.direction == .outbound && item.phase != .preparing {
                    Button {
                        _ = bridge.cancelTransfer(transferId: item.id)
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 9.5, weight: .semibold))
                    }
                    .buttonStyle(BrimIconButtonStyle(size: 20))
                    .help("Cancel transfer")
                }
            }

        case .verified:
            if item.direction == .inbound, let savedPath = item.savedFilePath {
                Button("Reveal") {
                    bridge.revealInFinder(path: savedPath)
                }
                .buttonStyle(BrimPillButtonStyle(compact: true))
                .help("Show saved file in Finder")
            } else {
                Image(systemName: "checkmark")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(.secondary)
            }

        case .queued:
            Image(systemName: "clock")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)

        case .interrupted:
            Image(systemName: "minus.circle")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)

        case .blocked, .failed:
            Image(systemName: "exclamationmark.circle")
                .font(.system(size: 12))
                .foregroundStyle(Brim.danger)
        }
    }

    @ViewBuilder
    private var subtitleRow: some View {
        switch item.status {
        case .inProgress(let progress):
            switch item.phase {
            case .preparing:
                Text("Preparing · \(item.formattedSize)")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)

            case .waitingForAccept:
                Text("Waiting for \(phoneName) to accept…")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)

            case .verifying:
                Text("Verifying…")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)

            case .transferring:
                Text(liveProgressLabel(progress: progress))
                    .font(.system(size: 11).monospacedDigit())
                    .foregroundStyle(.secondary)
                    .contentTransition(.numericText())
                    .lineLimit(1)
            }

        case .verified:
            if item.deduplicated {
                Text(
                    item.direction == .inbound
                        ? "Already saved · 0 B sent"
                        : "Already on \(phoneName) · 0 B sent"
                )
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .lineLimit(1)
            } else if let subfolder = item.displaySubfolder {
                Text("\(item.direction == .inbound ? "Saved" : "Sent") · \(item.formattedSize) · \(subfolder)")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            } else {
                Text(
                    item.direction == .inbound
                        ? "Saved · \(item.formattedSize)"
                        : "Sent · \(item.formattedSize)"
                )
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }

        case .queued:
            Text("Queued · \(item.formattedSize)")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .lineLimit(1)

        case .interrupted:
            Text("Cancelled")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)

        case .blocked(let reason), .failed(let reason):
            Text(reason)
                .font(.system(size: 11))
                .foregroundStyle(Brim.danger)
                .lineLimit(1)
        }
    }

    @ViewBuilder
    private func progressBar(progress: Double) -> some View {
        switch item.phase {
        case .waitingForAccept, .preparing:
            BrimProgressTrack(progress: nil, height: 3)
        case .verifying:
            BrimProgressTrack(progress: 1.0, height: 3)
        case .transferring:
            BrimProgressTrack(progress: progress, height: 3)
        }
    }

    private func liveProgressLabel(progress: Double) -> String {
        let verb = item.direction == .inbound ? "Receiving" : "Sending"
        let pct = Int((min(max(progress, 0), 1) * 100).rounded())
        let speed = item.throughputMbps >= 0.1 ? " · \(String(format: "%.1f", item.throughputMbps)) MB/s" : ""
        return "\(verb) · \(item.formattedTransferred) of \(item.formattedSize) · \(pct)%\(speed)"
    }

    private func fileIcon(for item: TransferFeedItem) -> NSImage {
        if item.fileName.contains("/ (") || item.fileName.hasSuffix("/") {
            return NSWorkspace.shared.icon(for: .folder)
        }
        let ext = (item.fileName as NSString).pathExtension
        if ext.isEmpty {
            return NSWorkspace.shared.icon(for: .folder)
        }
        if let utType = UTType(filenameExtension: ext) {
            return NSWorkspace.shared.icon(for: utType)
        }
        return NSWorkspace.shared.icon(for: .data)
    }
}
