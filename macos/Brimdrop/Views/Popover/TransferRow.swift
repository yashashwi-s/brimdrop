import AppKit
import SwiftUI

struct TransferSection: View {
    @Bindable var bridge: CoreBridge
    let transfers: [TransferFeedItem]

    var body: some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            BrimSectionLabel(title: "Transfers")
                .padding(.horizontal, Brim.sp16)

            VStack(spacing: 2) {
                ForEach(transfers.prefix(3)) { item in
                    TransferRow(bridge: bridge, item: item)
                }
            }
            .padding(.horizontal, Brim.sp8)
        }
        .padding(.vertical, Brim.sp12)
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
                    HStack(spacing: Brim.sp8) {
                        ProgressView(value: min(max(progress, 0), 1))
                            .progressViewStyle(.linear)
                            .tint(Brim.accent)
                            .frame(maxWidth: .infinity)

                        Text("\(Int(progress * 100))%")
                            .font(.subheadline.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }

                case .verified, .queued:
                    Text(item.direction == .inbound ? "Saved to Downloads · \(item.formattedSize)" : "Sent · \(item.formattedSize)")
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

            if item.status.isInProgress {
                Button {
                    _ = bridge.cancelTransfer(transferId: item.id)
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .semibold))
                }
                .buttonStyle(BrimIconButtonStyle())
                .help("Cancel")
            } else if item.direction == .inbound, let savedPath = item.savedFilePath {
                Button {
                    bridge.revealInFinder(path: savedPath)
                } label: {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12))
                }
                .buttonStyle(BrimIconButtonStyle())
                .help("Show in Finder")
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

    private func fileIcon(for fileName: String) -> NSImage {
        let ext = (fileName as NSString).pathExtension
        if ext.isEmpty {
            return NSWorkspace.shared.icon(for: .folder)
        }
        return NSWorkspace.shared.icon(forFileType: ext)
    }
}
