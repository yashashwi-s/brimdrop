import AppKit
import SwiftUI

/// Reusable pairing & Android-APK QR code view used inline in the unpaired menu-bar popover
/// and in the "Pair Another Phone…" sheet from Settings.
struct PairingQRView: View {
    @Bindable var bridge: CoreBridge
    var onPaired: (() -> Void)? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var offer: PairingOffer?
    @State private var pairingQRImage: NSImage?
    @State private var apkQRImage: NSImage?
    @State private var showingApkQR: Bool = false
    @State private var errorMessage: String?
    @State private var copiedFeedback: String?
    @State private var initialDeviceCount: Int = 0
    @State private var justConnected: Bool = false

    private let qrDimension: CGFloat = 184

    var body: some View {
        VStack(spacing: Brim.sp12) {
            if justConnected {
                connectedConfirmation
            } else if showingApkQR {
                apkDownloadContent
            } else {
                pairingQRContent
            }
        }
        .task {
            initialDeviceCount = bridge.displayedDevices.count
            if apkQRImage == nil {
                apkQRImage = QRCodeGenerator.generate(
                    from: QRCodeGenerator.androidApkDownloadURL,
                    dimension: qrDimension
                )
            }
            await refreshOfferIfNeeded(force: true)

            // Silently refresh pairing QR before expiry so users never see an anxious countdown.
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(45))
                guard !Task.isCancelled, !showingApkQR, !justConnected else { continue }
                await refreshOfferIfNeeded(force: false)
            }
        }
        .onChange(of: bridge.displayedDevices.count) { _, newCount in
            guard newCount > initialDeviceCount, !justConnected else { return }
            withAnimation(Brim.snap(reduceMotion: reduceMotion)) {
                justConnected = true
            }
            Task {
                try? await Task.sleep(for: .milliseconds(900))
                onPaired?()
            }
        }
    }

    // MARK: - Pairing QR State

    private var pairingQRContent: some View {
        VStack(spacing: Brim.sp12) {
            qrTile(image: pairingQRImage, accessibilityLabel: "Pairing QR code")

            if let errorMessage {
                VStack(spacing: Brim.sp8) {
                    Text(errorMessage)
                        .font(.subheadline)
                        .foregroundStyle(Brim.danger)
                        .multilineTextAlignment(.center)
                    Button("Try Again") {
                        Task { await refreshOfferIfNeeded(force: true) }
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }

            VStack(spacing: 6) {
                HStack(spacing: 4) {
                    Text("Don't have the app yet?")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Button("Get Brimdrop for Android →") {
                        withAnimation(Brim.fade(reduceMotion: reduceMotion)) {
                            showingApkQR = true
                            copiedFeedback = nil
                        }
                    }
                    .buttonStyle(.plain)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Brim.accentText)
                }

                if offer != nil {
                    Button {
                        copyPairingLink()
                    } label: {
                        Text(copiedFeedback ?? "Trouble scanning? Copy pairing link")
                            .font(.subheadline)
                            .foregroundStyle(.tertiary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - Android APK QR State (In-Place Swap)

    private var apkDownloadContent: some View {
        VStack(spacing: Brim.sp12) {
            qrTile(image: apkQRImage, accessibilityLabel: "Download Brimdrop for Android QR code")

            Text("Scan with your phone's camera to download Brimdrop for Android.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, Brim.sp8)

            HStack(spacing: Brim.sp12) {
                Button {
                    withAnimation(Brim.fade(reduceMotion: reduceMotion)) {
                        showingApkQR = false
                        copiedFeedback = nil
                    }
                } label: {
                    Text("← Back to pairing")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(.primary)
                }
                .buttonStyle(.plain)

                Text("·")
                    .foregroundStyle(.tertiary)

                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(QRCodeGenerator.androidApkDownloadURL, forType: .string)
                    copiedFeedback = "Link copied"
                    clearCopiedFeedbackLater()
                } label: {
                    Text(copiedFeedback ?? "Copy link")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(Brim.accentText)
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - Connected Confirmation

    private var connectedConfirmation: some View {
        VStack(spacing: Brim.sp12) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(Brim.fillQuiet)
                    .frame(width: qrDimension + 24, height: qrDimension + 24)
                VStack(spacing: Brim.sp8) {
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 40, weight: .medium))
                        .foregroundStyle(Brim.accent)
                    Text("Connected")
                        .font(.headline)
                        .foregroundStyle(.primary)
                }
            }
        }
    }

    // MARK: - Shared QR Container

    private func qrTile(image: NSImage?, accessibilityLabel: String) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(Color.white)
                .overlay {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .strokeBorder(Brim.hairline, lineWidth: 0.75)
                }

            if let image {
                Image(nsImage: image)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .padding(12)
                    .accessibilityLabel(accessibilityLabel)
            } else {
                ProgressView()
                    .controlSize(.regular)
            }
        }
        .frame(width: qrDimension + 24, height: qrDimension + 24)
    }

    // MARK: - Offer Lifecycle

    private func refreshOfferIfNeeded(force: Bool) async {
        if !force, let offer {
            let remaining = TimeInterval(offer.expiresAtUnix) - Date().timeIntervalSince1970
            if remaining > 60 {
                return
            }
        }

        if !bridge.isEngineRunning {
            await bridge.start(localOnly: false)
        }

        do {
            let fresh = try bridge.createPairingQR(ttlSecs: 300)
            offer = fresh
            pairingQRImage = QRCodeGenerator.generate(from: fresh.uri, dimension: qrDimension)
            errorMessage = nil
        } catch {
            errorMessage = (error as? FfiError)?.userFriendlyMessage ?? "Couldn't generate pairing code."
        }
    }

    private func copyPairingLink() {
        guard let uri = offer?.uri else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(uri, forType: .string)
        copiedFeedback = "Pairing link copied"
        clearCopiedFeedbackLater()
    }

    private func clearCopiedFeedbackLater() {
        Task {
            try? await Task.sleep(for: .seconds(2))
            copiedFeedback = nil
        }
    }
}
