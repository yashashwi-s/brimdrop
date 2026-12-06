import AppKit
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Top-of-Popover Incoming File Offer Stack (M3)

struct IncomingOfferStack: View {
    @Bindable var bridge: CoreBridge
    let pendingOffers: [PendingFileOffer]

    var body: some View {
        VStack(spacing: 8) {
            ForEach(pendingOffers) { offer in
                IncomingOfferCard(bridge: bridge, offer: offer)
            }
        }
        .padding(.horizontal, 12)
        .padding(.top, 10)
        .padding(.bottom, 4)
    }
}

private struct IncomingOfferCard: View {
    @Bindable var bridge: CoreBridge
    let offer: PendingFileOffer

    @Environment(\.colorScheme) private var colorScheme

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
                // Header micro-row
                HStack(spacing: 6) {
                    BrimPulsingDot(color: Brim.accent, size: 6, isPulsing: offer.expiredMessage == nil)

                    Text("INCOMING FILE FROM \(bridge.activePhoneName.uppercased())")
                        .font(.system(size: 10, weight: .bold))
                        .tracking(0.6)
                        .foregroundStyle(Brim.accentText)
                        .lineLimit(1)

                    Spacer(minLength: 4)

                    if offer.expiredMessage == nil {
                        Text("\(remaining)s")
                            .font(.system(size: 11, weight: .semibold).monospacedDigit())
                            .foregroundStyle(remaining <= 10 ? Brim.danger : Brim.accentText)
                            .contentTransition(.numericText())
                            .padding(.horizontal, 7)
                            .frame(height: 19)
                            .background(
                                (remaining <= 10 ? Brim.danger : Brim.accent).opacity(0.14),
                                in: Capsule()
                            )
                    }
                }

                // Body row
                HStack(spacing: 10) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(Brim.surfaceCardElevated)
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(Brim.borderSubtle, lineWidth: 0.5)
                        Image(nsImage: fileIcon(for: offer.fileName))
                            .resizable()
                            .interpolation(.high)
                            .frame(width: 24, height: 24)
                    }
                    .frame(width: 36, height: 36)

                    VStack(alignment: .leading, spacing: 2) {
                        Text(offer.fileName)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .truncationMode(.middle)

                        if let expired = offer.expiredMessage {
                            Text(expired)
                                .font(.system(size: 11.5, weight: .medium))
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

                // Live countdown progress bar
                if offer.expiredMessage == nil {
                    BrimProgressTrack(
                        progress: fraction,
                        tint: remaining <= 10 ? Brim.danger : Brim.accent,
                        height: 3.5
                    )

                    // Equal-width Decline / Accept CTAs
                    HStack(spacing: 8) {
                        Button {
                            NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
                            bridge.respondToFileOffer(transferId: offer.transferId, accept: false)
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: "xmark")
                                    .font(.system(size: 11, weight: .bold))
                                Text("Decline")
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(BrimSecondaryButtonStyle(height: 32))

                        Button {
                            NSHapticFeedbackManager.defaultPerformer.perform(.generic, performanceTime: .default)
                            bridge.respondToFileOffer(transferId: offer.transferId, accept: true)
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 11, weight: .bold))
                                Text("Accept")
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(BrimPrimaryButtonStyle(height: 32))
                    }
                }
            }
            .padding(12)
            .background {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(Brim.accent.opacity(colorScheme == .dark ? 0.13 : 0.08))
            }
            .overlay {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Brim.accent.opacity(0.68), lineWidth: 1.25)
            }
            .shadow(color: Brim.accent.opacity(0.14), radius: 8, y: 2)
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

// MARK: - Live & Recent Transfers Section (M4 & M5)

struct TransferSection: View {
    @Bindable var bridge: CoreBridge
    let transfers: [TransferFeedItem]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            BrimSectionHeader("Transfers", count: transfers.count)
                .padding(.horizontal, 14)

            VStack(spacing: 6) {
                ForEach(transfers.prefix(4)) { item in
                    TransferRow(bridge: bridge, item: item)
                }
            }
            .padding(.horizontal, 12)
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
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .fill(Brim.surfaceWell)
                    Image(nsImage: fileIcon(for: item))
                        .resizable()
                        .interpolation(.high)
                        .frame(width: 20, height: 20)
                }
                .frame(width: 30, height: 30)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(item.fileName)
                            .font(.system(size: 12.5, weight: .semibold))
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
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 9)
        .background {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(isHovered ? Brim.surfaceCardElevated : Brim.surfaceCard)
        }
        .overlay {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .strokeBorder(
                    item.status.isInProgress && item.phase == .waitingForAccept
                        ? Brim.amber.opacity(0.38)
                        : Brim.borderSubtle,
                    lineWidth: 0.75
                )
        }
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
                        .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                        .foregroundStyle(.primary)
                        .contentTransition(.numericText())
                } else if item.phase == .waitingForAccept {
                    BrimPulsingDot(color: Brim.amber, size: 6, isPulsing: true)
                }

                if item.direction == .outbound && item.phase != .preparing {
                    Button {
                        _ = bridge.cancelTransfer(transferId: item.id)
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 10, weight: .bold))
                    }
                    .buttonStyle(BrimIconButtonStyle(size: 22))
                    .help("Cancel transfer")
                }
            }

        case .verified:
            if item.direction == .inbound, let savedPath = item.savedFilePath {
                Button {
                    bridge.revealInFinder(path: savedPath)
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "folder")
                            .font(.system(size: 10, weight: .semibold))
                        Text("Reveal")
                    }
                }
                .buttonStyle(BrimPillButtonStyle(compact: true))
                .help("Show saved file in Finder")
            } else {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 13))
                    .foregroundStyle(Brim.emerald)
            }

        case .queued:
            Image(systemName: "clock")
                .font(.system(size: 12))
                .foregroundStyle(.secondary)

        case .interrupted:
            Image(systemName: "minus.circle")
                .font(.system(size: 12))
                .foregroundStyle(.secondary)

        case .blocked, .failed:
            Image(systemName: "exclamationmark.circle.fill")
                .font(.system(size: 13))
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
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(Brim.amber)
                    .lineLimit(1)

            case .verifying:
                Text("Verifying SHA-256…")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(Brim.emerald)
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
                HStack(spacing: 4) {
                    Image(systemName: "bolt.fill")
                        .font(.system(size: 9))
                    Text(
                        item.direction == .inbound
                            ? "Already saved · 0 B sent"
                            : "Already on \(phoneName) · 0 B sent"
                    )
                    .font(.system(size: 10.5, weight: .semibold))
                }
                .foregroundStyle(Brim.emerald)
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(Brim.emerald.opacity(0.12), in: Capsule())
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
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(Brim.danger)
                .lineLimit(1)
        }
    }

    @ViewBuilder
    private func progressBar(progress: Double) -> some View {
        switch item.phase {
        case .waitingForAccept:
            BrimProgressTrack(progress: nil, tint: Brim.amber, height: 5)
        case .preparing:
            BrimProgressTrack(progress: nil, tint: Brim.accent, height: 5)
        case .verifying:
            BrimProgressTrack(progress: 1.0, tint: Brim.emerald, height: 5)
        case .transferring:
            BrimProgressTrack(progress: progress, tint: Brim.accent, height: 5)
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
