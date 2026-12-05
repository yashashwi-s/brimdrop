import AppKit
import SwiftUI

struct TransferSection: View {
    @Bindable var bridge: CoreBridge
    let pendingOffers: [PendingFileOffer]
    let transfers: [TransferFeedItem]

    var body: some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            BrimSectionLabel(title: "Transfers")
                .padding(.horizontal, Brim.sp16)

            if !pendingOffers.isEmpty {
                VStack(spacing: Brim.sp8) {
                    ForEach(pendingOffers) { offer in
                        IncomingOfferCard(bridge: bridge, offer: offer)
                    }
                }
                .padding(.horizontal, Brim.sp12)
            }

            if !transfers.isEmpty {
                VStack(spacing: 2) {
                    ForEach(transfers.prefix(3)) { item in
                        TransferRow(bridge: bridge, item: item)
                    }
                }
                .padding(.horizontal, Brim.sp8)
            }
        }
        .padding(.vertical, Brim.sp12)
    }
}

private struct IncomingOfferCard: View {
    @Bindable var bridge: CoreBridge
    let offer: PendingFileOffer

    var body: some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            HStack(spacing: Brim.sp8) {
                Image(systemName: "arrow.down.doc.fill")
                    .font(.system(size: 16))
                    .foregroundStyle(Brim.accent)

                VStack(alignment: .leading, spacing: 2) {
                    Text(offer.fileName)
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .truncationMode(.middle)

                    if let expired = offer.expiredMessage {
                        Text(expired)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    } else {
                        Text("Incoming file · \(offer.formattedSize)")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer(minLength: Brim.sp4)
            }

            if offer.expiredMessage == nil {
                HStack(spacing: Brim.sp8) {
                    Button("Decline") {
                        bridge.respondToFileOffer(transferId: offer.transferId, accept: false)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    Spacer()

                    Button("Accept") {
                        bridge.respondToFileOffer(transferId: offer.transferId, accept: true)
                    }
                    .buttonStyle(BrimPrimaryButtonStyle())
                    .controlSize(.small)
                }
            }
        }
        .padding(Brim.sp12)
        .background {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(Brim.fillQuiet)
        }
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(Brim.hairline, lineWidth: 0.5)
        }
    }
}

private struct TransferRow: View {
    @Bindable var bridge: CoreBridge
    let item: TransferFeedItem
    @State private var isHovered = false

    var body: some View {
        HStack(spacing: Brim.sp12) {
            Image(nsImage: fileIcon(for: item.fileName))
                .resizable()
                .interpolation(.high)
                .frame(width: 24, height: 24)

            VStack(alignment: .leading, spacing: 3) {
                Text(item.fileName)
                    .font(.body)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .truncationMode(.middle)

                switch item.status {
                case .inProgress(let progress):
                    VStack(alignment: .leading, spacing: 3) {
                        if item.isPreparing {
                            ProgressView()
                                .progressViewStyle(.linear)
                                .tint(Brim.accent)
                                .frame(maxWidth: .infinity)
                            Text("Preparing · \(item.formattedSize)")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        } else {
                            ProgressView(value: min(max(progress, 0), 1))
                                .progressViewStyle(.linear)
                                .tint(Brim.accent)
                                .frame(maxWidth: .infinity)

                            Text(liveProgressLabel(progress: progress))
                                .font(.subheadline.monospacedDigit())
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }

                case .verified:
                    Text(
                        item.deduplicated
                            ? (item.direction == .inbound ? "Already saved · 0 B sent" : "Already on phone · 0 B sent")
                            : (item.direction == .inbound ? "Saved · \(item.formattedSize)" : "Sent · \(item.formattedSize)")
                    )
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)

                case .queued:
                    Text("Queued · \(item.formattedSize)")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)

                case .interrupted:
                    Text("Cancelled")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)

                case .blocked(let reason), .failed(let reason):
                    Text(reason)
                        .font(.subheadline)
                        .foregroundStyle(Brim.danger)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: Brim.sp4)

            if item.status.isInProgress && !item.isPreparing && item.direction == .outbound {
                Button {
                    _ = bridge.cancelTransfer(transferId: item.id)
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle())
                .help("Cancel")
            } else if item.direction == .inbound, item.status == .verified, let savedPath = item.savedFilePath {
                Button {
                    bridge.revealInFinder(path: savedPath)
                } label: {
                    Text("Show in Finder")
                        .font(.caption.weight(.medium))
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
                .help("Reveal saved file in Finder")
            }
        }
        .padding(.horizontal, Brim.sp8)
        .padding(.vertical, 6)
        .background {
            RoundedRectangle(cornerRadius: 7, style: .continuous)
                .fill(isHovered ? Brim.fillQuiet : Color.clear)
        }
        .onHover { hovering in
            isHovered = hovering
        }
    }

    private func liveProgressLabel(progress: Double) -> String {
        let verb = item.direction == .inbound ? "Receiving" : "Sending"
        let pct = Int((min(max(progress, 0), 1) * 100).rounded())
        let speed = item.throughputMbps >= 0.1 ? " · \(String(format: "%.1f", item.throughputMbps)) MB/s" : ""
        return "\(verb) · \(item.formattedTransferred) of \(item.formattedSize) · \(pct)%\(speed)"
    }

    private func fileIcon(for fileName: String) -> NSImage {
        let ext = (fileName as NSString).pathExtension
        if ext.isEmpty {
            return NSWorkspace.shared.icon(for: .folder)
        }
        return NSWorkspace.shared.icon(forFileType: ext)
    }
}
