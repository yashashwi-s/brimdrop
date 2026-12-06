import AppKit
import SwiftUI
import UniformTypeIdentifiers

struct MenuBarPopoverView: View {
    @Bindable var bridge: CoreBridge
    @Bindable var store: StoreManager

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isDropTargeted = false
    @State private var transientFeedback: String?
    @State private var transientFeedbackIsError = false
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
        .onAppear {
            bridge.isPopoverOpen = true
            bridge.refreshStateFromEngine()
            consumePendingBridgeFeedback()
        }
        .onDisappear {
            bridge.isPopoverOpen = false
        }
        .onChange(of: bridge.lastBannerMessage) { _, newValue in
            guard let message = newValue, !message.isEmpty else { return }
            showTransientFeedback(message, isError: false)
            bridge.clearBannerMessage()
        }
        .onChange(of: bridge.lastErrorMessage) { _, newValue in
            guard let message = newValue, !message.isEmpty else { return }
            showTransientFeedback(message, isError: true)
            bridge.clearErrorMessage()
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
                // 1. Fixed-height monochrome Device Header (0pt shift on ring / offline!)
                PopoverHeader(
                    bridge: bridge,
                    device: device,
                    isConnected: isConnected
                )

                BrimDivider()

                // 2. Top-Priority Incoming File Offer Cards (conditional)
                if !bridge.displayedPendingFileOffers.isEmpty {
                    IncomingOfferStack(
                        bridge: bridge,
                        pendingOffers: bridge.displayedPendingFileOffers
                    )
                    .transition(.opacity)
                }

                // 3. Clean 2-Row Actions (Files / Folder + Clipboard / Link)
                ActionRow(
                    bridge: bridge,
                    isConnected: isConnected,
                    now: clockNow,
                    onSendFiles: sendDroppedOrPickedFiles,
                    onShowFeedback: { showTransientFeedback($0, isError: false) }
                )

                // 4. Live & Recent Transfers (conditional)
                if !activeOrRecentTransfers.isEmpty {
                    BrimDivider()
                    TransferSection(
                        bridge: bridge,
                        transfers: activeOrRecentTransfers
                    )
                }

                // 5. Recent Photos Strip (conditional)
                if !bridge.displayedRecentMedia.isEmpty {
                    BrimDivider()
                    RecentPhotosStrip(
                        bridge: bridge,
                        media: bridge.displayedRecentMedia,
                        onShowFeedback: { showTransientFeedback($0, isError: false) }
                    )
                }

                BrimDivider()

                // 6. Notifications Section
                NotificationsSection(
                    bridge: bridge,
                    notifications: bridge.displayedNotifications,
                    now: clockNow,
                    onShowFeedback: { showTransientFeedback($0, isError: false) }
                )

                BrimDivider()

                // 7. Restrained Utility Footer
                PopoverFooter(
                    bridge: bridge,
                    store: store,
                    isConnected: isConnected
                )
            }
            .frame(width: Brim.popoverWidth)
            .frame(maxHeight: Brim.popoverMaxHeight)
            .background(.regularMaterial)

            if isDropTargeted {
                DropOverlay(deviceName: device.deviceName)
                    .transition(.opacity)
            }
        }
        // Floating bottom toast overlay — NEVER pushes popover layout down!
        .overlay(alignment: .bottom) {
            if let feedback = transientFeedback, !feedback.isEmpty {
                floatingToastCapsule(message: feedback, isError: transientFeedbackIsError)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 44)
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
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
        .animation(Brim.fade(reduceMotion: reduceMotion), value: transientFeedback)
        .animation(Brim.snap(reduceMotion: reduceMotion), value: bridge.displayedPendingFileOffers.count)
    }

    private func floatingToastCapsule(message: String, isError: Bool) -> some View {
        HStack(spacing: 7) {
            Image(systemName: isError ? "exclamationmark.circle" : "checkmark")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(isError ? Brim.danger : .secondary)

            Text(message)
                .font(.system(size: 11.5, weight: .medium))
                .foregroundStyle(isError ? Brim.danger : .primary)
                .lineLimit(2)

            Spacer(minLength: 4)

            Button {
                feedbackTask?.cancel()
                transientFeedback = nil
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(.tertiary)
            }
            .buttonStyle(.plain)
            .help("Dismiss")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(.regularMaterial, in: Capsule())
        .overlay {
            Capsule()
                .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
        }
        .shadow(color: Color.black.opacity(0.16), radius: 8, y: 2)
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
                    await bridge.sendItems([url])
                }
            }
        }
        return true
    }

    private func sendDroppedOrPickedFiles(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        Task {
            await bridge.sendItems(urls)
        }
    }

    private func consumePendingBridgeFeedback() {
        if let err = bridge.lastErrorMessage, !err.isEmpty {
            showTransientFeedback(err, isError: true)
            bridge.clearErrorMessage()
        } else if let banner = bridge.lastBannerMessage, !banner.isEmpty {
            showTransientFeedback(banner, isError: false)
            bridge.clearBannerMessage()
        }
    }

    private func showTransientFeedback(_ message: String, isError: Bool = false) {
        feedbackTask?.cancel()
        transientFeedbackIsError = isError
        transientFeedback = message
        feedbackTask = Task {
            try? await Task.sleep(for: .seconds(isError ? 3.5 : 2.5))
            guard !Task.isCancelled else { return }
            transientFeedback = nil
        }
    }
}
