import AppKit
import SwiftUI

struct AdvancedSettingsView: View {
    @Bindable var bridge: CoreBridge

    @State private var copiedSupportInfo = false
    @State private var testStatusMessage: String?
    @State private var testFailed = false

    var body: some View {
        Form {
            RoutesSettingsView(bridge: bridge)

            Section("Troubleshooting") {
                HStack {
                    Button {
                        runConnectionTest()
                    } label: {
                        HStack(spacing: 6) {
                            if bridge.isRunningSelftest {
                                ProgressView().controlSize(.mini)
                            }
                            Text("Test Connection")
                        }
                    }
                    .disabled(bridge.isRunningSelftest)

                    if let testStatusMessage {
                        Text(testStatusMessage)
                            .font(.subheadline)
                            .foregroundStyle(testFailed ? Brim.danger : .secondary)
                    }

                    Spacer()

                    Button(copiedSupportInfo ? "Copied" : "Copy Support Info") {
                        copySupportInfo()
                    }
                }
            }

            Section("This Mac") {
                LabeledContent("Device ID") {
                    Text(bridge.localNodeId().isEmpty ? "Starting…" : bridge.localNodeId())
                        .font(.subheadline.monospaced())
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
            }
        }
        .formStyle(.grouped)
    }

    private func runConnectionTest() {
        testStatusMessage = nil
        testFailed = false
        Task {
            do {
                let report = try await bridge.runLoopbackSelfTest()
                testFailed = !report.passed
                testStatusMessage = report.passed ? "Connection working" : "Test failed"
            } catch {
                testFailed = true
                testStatusMessage = "Test failed"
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
}
