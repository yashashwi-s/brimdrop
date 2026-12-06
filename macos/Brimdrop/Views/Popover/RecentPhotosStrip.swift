import AppKit
import SwiftUI

struct RecentPhotosStrip: View {
    @Bindable var bridge: CoreBridge
    let media: [RecentMediaRecord]
    let onShowFeedback: (String) -> Void

    @State private var downloadingIds: Set<String> = []

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            BrimSectionHeader("Recent Photos") {
                Text("\(media.count) from phone")
                    .font(.system(size: 10.5))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14)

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
            .padding(.horizontal, 14)
        }
        .padding(.vertical, 10)
        .onChange(of: bridge.displayedTransfers.count) { _, _ in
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

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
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
                        .scaleEffect(isHovered && !reduceMotion ? 1.05 : 1.0)
                        .animation(Brim.fade(reduceMotion: reduceMotion), value: isHovered)
                } else {
                    Rectangle()
                        .fill(Brim.surfaceWell)
                    Image(systemName: isVideo ? "video" : "photo")
                        .font(.system(size: 15))
                        .foregroundStyle(.secondary)
                }

                if isHovered && !isDownloading {
                    Color.black.opacity(0.32)
                    Image(systemName: downloadedPath != nil ? "folder" : "arrow.down")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.white)
                }

                if isDownloading {
                    Color.black.opacity(0.38)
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
                                .font(.system(size: 12.5))
                                .foregroundStyle(.white, Color.black.opacity(0.75))
                                .padding(4)
                        }
                        Spacer()
                    }
                }
            }
            .frame(width: 63, height: 63)
            .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .strokeBorder(isHovered ? Color.primary.opacity(0.35) : Brim.borderSubtle, lineWidth: 0.5)
            }
        }
        .buttonStyle(.plain)
        .onHover { hovering in
            isHovered = hovering
        }
        .help(downloadedPath != nil ? "Reveal in Finder" : "Download \(item.fileName)")
    }
}
