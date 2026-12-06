import AppKit
import SwiftUI

struct AdvancedSettingsView: View {
    @Bindable var bridge: CoreBridge

    @State private var copiedSupportInfo = false
    @State private var copiedNodeId = false
    @State private var testStatusMessage: String?
    @State private var testFailed = false

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            BrimSettingsPaneHeader(
                title: "Connection",
                subtitle: "Control route priority, per-route permissions, and encrypted transport diagnostics."
            )

            RoutesSettingsView(bridge: bridge)

            // Troubleshooting & Identity
            VStack(alignment: .leading, spacing: 8) {
                BrimSettingsSectionHeader(title: "Troubleshooting & Identity")

                BrimSettingsCard {
                    // Row 1: Loopback Self-Test
                    BrimSettingsRow(
                        icon: "waveform.path.ecg",
                        tint: Brim.cyan,
                        title: "Loopback Self-Test",
                        subtitle: "Verifies local QUIC encryption and SHA-256 transfer integrity."
                    ) {
                        HStack(spacing: 8) {
                            if let testStatusMessage {
                                Text(testStatusMessage)
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundStyle(testFailed ? Brim.danger : Brim.emerald)
                                    .padding(.horizontal, 7)
                                    .frame(height: 22)
                                    .background(
                                        (testFailed ? Brim.danger : Brim.emerald).opacity(0.12),
                                        in: Capsule()
                                    )
                            }

                            Button {
                                runConnectionTest()
                            } label: {
                                HStack(spacing: 5) {
                                    if bridge.isRunningSelftest {
                                        ProgressView().controlSize(.mini)
                                    }
                                    Text(bridge.isRunningSelftest ? "Testing…" : "Run Test")
                                }
                            }
                            .buttonStyle(BrimPillButtonStyle())
                            .disabled(bridge.isRunningSelftest)
                        }
                    }

                    BrimDivider(leadingInset: 54)

                    // Row 2: Support Diagnostics JSON
                    BrimSettingsRow(
                        icon: "doc.text.magnifyingglass",
                        tint: .secondary,
                        title: "Support Diagnostics",
                        subtitle: "Copies zero-PII connection telemetry JSON to your clipboard."
                    ) {
                        Button(copiedSupportInfo ? "Copied ✓" : "Copy JSON") {
                            copySupportInfo()
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: copiedSupportInfo ? .accent : .neutral))
                    }

                    BrimDivider(leadingInset: 54)

                    // Row 3: This Mac Node ID
                    BrimSettingsRow(
                        icon: "cpu",
                        tint: .secondary,
                        title: "This Mac Node ID",
                        subtitle: formattedLocalNodeId
                    ) {
                        Button(copiedNodeId ? "Copied ✓" : "Copy") {
                            copyNodeId()
                        }
                        .buttonStyle(BrimPillButtonStyle(tone: copiedNodeId ? .accent : .neutral))
                        .disabled(bridge.localNodeId().isEmpty)
                    }
                }
            }
        }
    }

    private var formattedLocalNodeId: String {
        let raw = bridge.localNodeId()
        guard !raw.isEmpty else { return "Starting transport engine…" }
        if raw.count > 24 {
            return "\(raw.prefix(12))…\(raw.suffix(12))"
        }
        return raw
    }

    private func runConnectionTest() {
        testStatusMessage = nil
        testFailed = false
        Task {
            do {
                let report = try await bridge.runLoopbackSelfTest()
                testFailed = !report.passed
                if report.passed {
                    testStatusMessage = String(format: "Pass · %.0f MB/s", report.throughputMbps)
                } else {
                    testStatusMessage = "Failed"
                }
            } catch {
                testFailed = true
                testStatusMessage = "Failed"
            }
        }
    }

    private func copySupportInfo() {
        let json = bridge.exportDiagnosticsJson()
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(json, forType: .string)
        copiedSupportInfo = true
        Task {
            try? await Task.sleep(for: .seconds(2))
            copiedSupportInfo = false
        }
    }

    private func copyNodeId() {
        let id = bridge.localNodeId()
        guard !id.isEmpty else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(id, forType: .string)
        copiedNodeId = true
        Task {
            try? await Task.sleep(for: .seconds(2))
            copiedNodeId = false
        }
    }
}
