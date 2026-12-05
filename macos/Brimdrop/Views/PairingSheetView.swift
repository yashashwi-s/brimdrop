import AppKit
import Combine
import SwiftUI

struct PairingSheetView: View {
    enum SetupStep: String, CaseIterable, Identifiable {
        case getAndroidApk = "1. Get Android APK"
        case pairDevice = "2. Pair This Mac"

        var id: String { rawValue }
    }

    @Bindable var bridge: CoreBridge
    var isModal: Bool = false

    @Environment(\.dismiss) private var dismiss
    @State private var activeStep: SetupStep = .pairDevice
    @State private var offer: PairingOffer?
    @State private var qrImage: NSImage?
    @State private var apkQrImage: NSImage?
    @State private var tailscaleHintInput: String = ""
    @State private var errorMessage: String?
    @State private var copiedConfirmation: Bool = false
    @State private var copiedApkLink: Bool = false
    @State private var nowDate: Date = Date()

    private let ticker = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(activeStep == .getAndroidApk ? "Install Brimdrop on Android" : "Pair Android Device")
                        .font(.title3.weight(.semibold))
                    Text(
                        activeStep == .getAndroidApk
                            ? "Scan with your Android camera to open the direct APK download and sideload guide — no Play Store account required."
                            : "Scan this single-use QR code in Brimdrop for Android to establish an E2E encrypted iroh QUIC session."
                    )
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                Spacer()
                if isModal {
                    Button("Done") { dismiss() }
                        .keyboardShortcut(.cancelAction)
                }
            }

            Picker("Setup Step", selection: $activeStep) {
                ForEach(SetupStep.allCases) { step in
                    Text(step.rawValue).tag(step)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()

            if activeStep == .getAndroidApk {
                apkDownloadView
            } else {
                pairDeviceView
            }
        }
        .padding(16)
        .onAppear {
            if apkQrImage == nil {
                apkQrImage = QRCodeGenerator.generate(
                    from: QRCodeGenerator.androidApkDownloadURL,
                    dimension: 220
                )
            }
            if offer == nil {
                generateFreshOffer()
            }
        }
        .onReceive(ticker) { date in
            nowDate = date
        }
    }

    // MARK: - Step 1: Direct Android APK Download QR

    private var apkDownloadView: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 16) {
                VStack(spacing: 8) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 12)
                            .fill(Color.white)
                            .shadow(color: .black.opacity(0.08), radius: 6, y: 2)
                        if let apkQrImage {
                            Image(nsImage: apkQrImage)
                                .interpolation(.none)
                                .resizable()
                                .scaledToFit()
                                .padding(12)
                        } else {
                            ProgressView()
                        }
                    }
                    .frame(width: 210, height: 210)

                    Text(QRCodeGenerator.androidApkDownloadURL)
                        .font(.caption2.monospaced())
                        .foregroundStyle(.secondary)
                }

                VStack(alignment: .leading, spacing: 10) {
                    GroupBox("How to Install on Android") {
                        VStack(alignment: .leading, spacing: 5) {
                            Label("1. Point your Android camera at this QR code", systemImage: "camera.viewfinder")
                            Label("2. Tap Download Brimdrop APK (direct signed build)", systemImage: "arrow.down.circle")
                            Label("3. Enable \"Install unknown apps\" for your browser if prompted", systemImage: "checkmark.shield")
                            Label("4. Open Brimdrop on Android, then switch to Step 2", systemImage: "qrcode.viewfinder")
                        }
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 2)
                    }

                    GroupBox("Direct APK Verification") {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("Free companion · No Google Play setup needed", systemImage: "sparkles")
                            Label("Android 15/16 16 KB page-aligned · 0 SMS/OTP permissions", systemImage: "lock.shield.fill")
                            Label("SHA-256 checksum published on the download page", systemImage: "number.square")
                        }
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 2)
                    }

                    HStack(spacing: 8) {
                        Button {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(QRCodeGenerator.androidApkDownloadURL, forType: .string)
                            copiedApkLink = true
                            Task {
                                try? await Task.sleep(for: .seconds(2))
                                copiedApkLink = false
                            }
                        } label: {
                            Label(
                                copiedApkLink ? "Copied Link" : "Copy Download URL",
                                systemImage: copiedApkLink ? "checkmark" : "doc.on.doc"
                            )
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button {
                            if let url = URL(string: QRCodeGenerator.androidApkDownloadURL) {
                                NSWorkspace.shared.open(url)
                            }
                        } label: {
                            Label("Open Page", systemImage: "safari")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }

                    Button {
                        activeStep = .pairDevice
                    } label: {
                        Label("Installed? Continue to Step 2: Pair This Mac", systemImage: "arrow.right")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(BrimdropPalette.signalCobalt)
                    .controlSize(.small)
                }
            }
        }
    }

    // MARK: - Step 2: Single-Use Cryptographic Pairing QR

    private var pairDeviceView: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 16) {
                qrPanel
                detailsPanel
            }

            Divider()

            HStack(spacing: 8) {
                TextField("Optional Tailscale HTTPS hint (https://mac.tailnet.ts.net)", text: $tailscaleHintInput)
                    .textFieldStyle(.roundedBorder)
                    .font(.caption)
                Button("Regenerate QR") {
                    generateFreshOffer()
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }

            if let errorMessage {
                Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                    .font(.caption)
                    .foregroundStyle(BrimdropPalette.crimson)
            }
        }
    }

    private var qrPanel: some View {
        VStack(spacing: 8) {
            ZStack {
                RoundedRectangle(cornerRadius: 12)
                    .fill(Color.white)
                    .shadow(color: .black.opacity(0.08), radius: 6, y: 2)
                if let qrImage {
                    Image(nsImage: qrImage)
                        .interpolation(.none)
                        .resizable()
                        .scaledToFit()
                        .padding(12)
                        .opacity(isExpired ? 0.25 : 1.0)
                } else {
                    ProgressView()
                }

                if isExpired {
                    VStack(spacing: 6) {
                        Text("QR Expired")
                            .font(.headline)
                            .foregroundStyle(.red)
                        Button("Refresh QR") {
                            generateFreshOffer()
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                    }
                    .padding(12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
                }
            }
            .frame(width: 210, height: 210)

            HStack(spacing: 8) {
                Label(countdownLabel, systemImage: isExpired ? "clock.badge.xmark" : "timer")
                    .font(.caption.monospacedDigit().weight(.medium))
                    .contentTransition(.numericText())
                    .foregroundStyle(isExpired ? BrimdropPalette.crimson : .secondary)

                Button {
                    generateFreshOffer()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .buttonStyle(.borderless)
                .help("Generate a new single-use pairing QR code")
            }
        }
    }

    private var detailsPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            GroupBox("Security") {
                VStack(alignment: .leading, spacing: 4) {
                    Label("256-bit single-use token (5 min TTL)", systemImage: "key.fill")
                    Label("Ed25519 NodeId verified via TLS 1.3", systemImage: "checkmark.shield.fill")
                    Label("Zero cloud accounts", systemImage: "icloud.slash")
                }
                .font(.caption2)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 2)
            }

            GroupBox("Advertised LAN & Tailscale Hints") {
                VStack(alignment: .leading, spacing: 4) {
                    if bridge.discoveredLanAddrs.isEmpty {
                        Text("No private LAN interfaces detected (will use iroh Direct / Relay)")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(bridge.discoveredLanAddrs, id: \.self) { addr in
                            Label(addr, systemImage: "wifi")
                                .font(.caption2.monospaced())
                        }
                    }

                    if !tailscaleHintInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Label(tailscaleHintInput, systemImage: "lock.shield")
                            .font(.caption2.monospaced())
                            .foregroundStyle(.blue)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 2)
            }

            if let offer {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Token ID: \(offer.tokenId)")
                        .font(.caption2.monospaced())
                        .foregroundStyle(.secondary)

                    HStack(spacing: 6) {
                        Button {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(offer.uri, forType: .string)
                            copiedConfirmation = true
                            Task {
                                try? await Task.sleep(for: .seconds(2))
                                copiedConfirmation = false
                            }
                        } label: {
                            Label(copiedConfirmation ? "Copied URI" : "Copy Pairing URI", systemImage: copiedConfirmation ? "checkmark" : "doc.on.doc")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button {
                            activeStep = .getAndroidApk
                        } label: {
                            Label("Need Android APK?", systemImage: "arrow.down.app")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }
            }
        }
    }

    private var remainingSeconds: Int {
        guard let offer else { return 0 }
        let exp = Date(timeIntervalSince1970: TimeInterval(offer.expiresAtUnix))
        return max(0, Int(exp.timeIntervalSince(nowDate).rounded(.down)))
    }

    private var isExpired: Bool {
        offer != nil && remainingSeconds == 0
    }

    private var countdownLabel: String {
        guard offer != nil else { return "Generating…" }
        if remainingSeconds == 0 {
            return "Expired"
        }
        let mins = remainingSeconds / 60
        let secs = remainingSeconds % 60
        return String(format: "Expires in %d:%02d", mins, secs)
    }

    private func generateFreshOffer() {
        errorMessage = nil
        do {
            let newOffer = try bridge.createPairingQR(
                ttlSecs: 300,
                tailscaleUrl: tailscaleHintInput.isEmpty ? nil : tailscaleHintInput
            )
            offer = newOffer
            qrImage = QRCodeGenerator.generate(from: newOffer.uri, dimension: 220)
            nowDate = Date()
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
