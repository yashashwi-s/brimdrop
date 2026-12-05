import AppKit
import SwiftUI

struct RecentPhotosStrip: View {
    @Bindable var bridge: CoreBridge
    let media: [RecentMediaRecord]
    let onShowFeedback: (String) -> Void

    @State private var downloadingIds: Set<String> = []

    var body: some View {
        VStack(alignment: .leading, spacing: Brim.sp8) {
            BrimSectionLabel(title: "Recent Photos")

            HStack(spacing: 6) {
                ForEach(Array(media.prefix(5)), id: \.mediaId) { item in
                    PhotoThumbTile(
                        item: item,
                        downloadedPath: downloadedPath(for: item),
                        isDownloading: downloadingIds.contains(item.mediaId)
                    ) {
                        handleTap(item)
                    }
                }
                if media.count < 5 {
                    Spacer(minLength: 0)
                }
            }
        }
        .padding(.horizontal, Brim.sp16)
        .padding(.vertical, Brim.sp12)
        .onChange(of: bridge.displayedTransfers.count) { _, _ in
            // Clear spinner once a matching inbound transfer arrives.
            for item in media where downloadedPath(for: item) != nil {
                downloadingIds.remove(item.mediaId)
            }
        }
    }

    private func downloadedPath(for item: RecentMediaRecord) -> String? {
        bridge.displayedTransfers.first(where: {
            $0.direction == .inbound && $0.fileName == item.fileName && $0.status.isTerminalSuccess
        })?.savedFilePath
    }

    private func handleTap(_ item: RecentMediaRecord) {
        if let savedPath = downloadedPath(for: item) {
            bridge.revealInFinder(path: savedPath)
            return
        }
        downloadingIds.insert(item.mediaId)
        bridge.pullRecentMedia(mediaId: item.mediaId)
        onShowFeedback("Downloading \(item.fileName)…")
        Task {
            try? await Task.sleep(for: .seconds(6))
            downloadingIds.remove(item.mediaId)
        }
    }
}

private struct PhotoThumbTile: View {
    let item: RecentMediaRecord
    let downloadedPath: String?
    let isDownloading: Bool
    let onTap: () -> Void

    @State private var isHovered = false

    private var isVideo: Bool {
        item.mimeType.lowercased().hasPrefix("video/")
    }

    var body: some View {
        Button(action: onTap) {
            ZStack {
                if let image = BrimdropThumbnailDecoder.decodeImage(fromBase64: item.thumbnailB64) {
                    Image(nsImage: image)
                        .resizable()
                        .scaledToFill()
                } else {
                    Rectangle()
                        .fill(Brim.fillQuiet)
                    Image(systemName: isVideo ? "video" : "photo")
                        .font(.system(size: 16))
                        .foregroundStyle(.secondary)
                }

                if isHovered && !isDownloading {
                    Color.black.opacity(0.28)
                    Image(systemName: downloadedPath != nil ? "magnifyingglass" : "arrow.down")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white)
                }

                if isDownloading {
                    Color.black.opacity(0.35)
                    ProgressView()
                        .controlSize(.small)
                        .colorScheme(.dark)
                }

                if isVideo && !isHovered && !isDownloading {
                    VStack {
                        Spacer()
                        HStack {
                            Image(systemName: "play.fill")
                                .font(.system(size: 9))
                                .foregroundStyle(.white)
                                .shadow(color: .black.opacity(0.6), radius: 2, y: 1)
                                .padding(5)
                            Spacer()
                        }
                    }
                }

                if downloadedPath != nil && !isHovered && !isDownloading {
                    VStack {
                        HStack {
                            Spacer()
                            Image(systemName: "checkmark.circle.fill")
                                .font(.system(size: 13))
                                .foregroundStyle(.white, Brim.accent)
                                .padding(4)
                        }
                        Spacer()
                    }
                }
            }
            .frame(width: 60, height: 60)
            .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(Brim.hairline, lineWidth: 0.5)
            }
        }
        .buttonStyle(.plain)
        .onHover { hovering in
            isHovered = hovering
        }
        .help(downloadedPath != nil ? "Show in Finder" : "Download to Mac")
    }
}
