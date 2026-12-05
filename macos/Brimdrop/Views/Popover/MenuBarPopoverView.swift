import AppKit
import SwiftUI
import UniformTypeIdentifiers

struct MenuBarPopoverView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isDropTargeted = false
    @State private var transientFeedback: String?
    @State private var feedbackTask: Task<Void, Never>?
    @State private var clockNow: Date = Date()

    private var isConnected: Bool {
        bridge.displayedConnectionStatus.state == .connected
    }

    private var activeOrRecentTransfers: [TransferFeedItem] {
        let cutoff = clockNow.addingTimeInterval(-300)
        return bridge.displayedTransfers.filter { item in
            item.status.isInProgress || item.timestamp >= cutoff
        }
    }

    var body: some View {
        Group {
            if let device = bridge.activeDevice {
                pairedContent(for: device)
            } else {
                UnpairedView(bridge: bridge)
            }
        }
        .task {
            // Update relative timestamps once per minute — never tick every second.
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(60))
                guard !Task.isCancelled else { break }
                clockNow = Date()
            }
        }
    }

    private func pairedContent(for device: PairedDeviceRecord) -> some View {
        ZStack {
            VStack(spacing: 0) {
                PopoverHeader(
                    bridge: bridge,
                    device: device,
                    transientFeedback: transientFeedback,
                    isConnected: isConnected
                )

                BrimDivider()

                ActionRow(
                    bridge: bridge,
                    isConnected: isConnected,
                    onSendFiles: sendDroppedOrPickedFiles,
                    onShowFeedback: showTransientFeedback
                )

                if !activeOrRecentTransfers.isEmpty {
                    BrimDivider()
                    TransferSection(bridge: bridge, transfers: activeOrRecentTransfers)
                }

                if !bridge.displayedRecentMedia.isEmpty {
                    BrimDivider()
                    RecentPhotosStrip(
                        bridge: bridge,
                        media: bridge.displayedRecentMedia,
                        onShowFeedback: showTransientFeedback
                    )
                }

                BrimDivider()

                NotificationsSection(
                    bridge: bridge,
                    notifications: bridge.displayedNotifications,
                    now: clockNow,
                    onShowFeedback: showTransientFeedback
                )

                BrimDivider()

                PopoverFooter(store: store)
            }
            .frame(width: Brim.popoverWidth)
            .frame(maxHeight: Brim.popoverMaxHeight)

            if isDropTargeted {
                DropOverlay(deviceName: device.deviceName)
                    .transition(.opacity)
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            handleFileDrop(providers: providers)
        }
        .onChange(of: isDropTargeted) { oldValue, newValue in
            if !oldValue && newValue {
                NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .default)
            }
        }
        .animation(Brim.fade(reduceMotion: reduceMotion), value: isDropTargeted)
    }

    private func handleFileDrop(providers: [NSItemProvider]) -> Bool {
        guard bridge.activeDevice != nil else { return false }
        let fileProviders = providers.filter { $0.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) }
        guard !fileProviders.isEmpty else { return false }

        for provider in fileProviders {
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                let resolvedURL: URL?
                if let data = item as? Data {
                    resolvedURL = URL(dataRepresentation: data, relativeTo: nil)
                } else if let url = item as? URL {
                    resolvedURL = url
                } else if let str = item as? String {
                    resolvedURL = URL(string: str)
                } else {
                    resolvedURL = nil
                }

                guard let url = resolvedURL, url.isFileURL else { return }
                Task { @MainActor in
                    sendDroppedOrPickedFiles([url])
                }
            }
        }
        return true
    }

    private func sendDroppedOrPickedFiles(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        Task {
            for url in urls {
                do {
                    _ = try await bridge.sendFile(url: url)
                    showTransientFeedback("Sent \(url.lastPathComponent)")
                } catch {
                    showTransientFeedback((error as? FfiError)?.userFriendlyMessage ?? "Couldn't send \(url.lastPathComponent)")
                }
            }
        }
    }

    private func showTransientFeedback(_ message: String) {
        feedbackTask?.cancel()
        transientFeedback = message
        feedbackTask = Task {
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled else { return }
            transientFeedback = nil
        }
    }
}
