import StoreKit
import SwiftUI

struct PaywallView: View {
    @Bindable var store: StoreManager
    var isModal: Bool = false

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Wayspan Pro")
                            .font(.title2.weight(.bold))
                        Text("Fast, private Android-to-Mac sync with zero cloud accounts.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    statusPill
                    if isModal {
                        Button("Done") { dismiss() }
                            .keyboardShortcut(.cancelAction)
                    }
                }

                featureHighlights

                HStack(spacing: 12) {
                    annualCard
                    lifetimeCard
                }

                if let status = store.statusMessage {
                    Label(status, systemImage: "info.circle")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if let error = store.errorMessage {
                    Label(error, systemImage: "exclamationmark.triangle.fill")
                        .font(.caption)
                        .foregroundStyle(.red)
                }

                HStack {
                    Button {
                        Task { await store.restorePurchases() }
                    } label: {
                        HStack(spacing: 6) {
                            if store.isRestoring {
                                ProgressView().controlSize(.mini)
                            }
                            Text("Restore Purchases")
                        }
                    }
                    .buttonStyle(.bordered)
                    .disabled(store.isRestoring || store.isPurchasing)

                    Button("Reload Pricing") {
                        Task { await store.loadProducts() }
                    }
                    .buttonStyle(.borderless)
                    .font(.caption)
                    .disabled(store.isLoadingProducts)

                    Spacer()

                    Link("Privacy Policy", destination: URL(string: "https://wayspan.app/privacy")!)
                        .font(.caption2)
                    Text("·").foregroundStyle(.tertiary)
                    Link("Terms (EULA)", destination: URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!)
                        .font(.caption2)
                }

                Text("Annual subscription starts with a 7-day free trial for eligible accounts, then renews annually at the displayed price unless canceled at least 24 hours before the end of the current period in Apple Account settings. Offline entitlements verify locally via StoreKit 2.")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }
            .padding(18)
        }
        .task {
            if store.products.isEmpty {
                await store.loadProducts()
            }
        }
    }

    private var statusPill: some View {
        Label(store.entitlementState.badgeTitle, systemImage: store.isProUnlocked ? "checkmark.seal.fill" : "sparkles")
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background((store.isProUnlocked ? Color.green : Color.secondary).opacity(0.16), in: Capsule())
            .foregroundStyle(store.isProUnlocked ? .green : .secondary)
    }

    private var featureHighlights: some View {
        VStack(alignment: .leading, spacing: 6) {
            featureRow(icon: "bolt.horizontal.fill", text: "Direct LAN Wi-Fi, optional Tailscale HTTPS, iroh Direct QUIC & E2E relay fallback")
            featureRow(icon: "photo.stack", text: "Unlimited SHA-256 verified file & 200-photo batch transfers with checkpoint resume")
            featureRow(icon: "slider.horizontal.3", text: "Custom route priority reordering & per-route Notifications / Clipboard / Files scopes")
            featureRow(icon: "lock.shield.fill", text: "Zero cloud accounts, Android companion app is 100% free on Google Play")
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.07), in: RoundedRectangle(cornerRadius: 10))
    }

    private func featureRow(icon: String, text: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: icon)
                .foregroundStyle(Color.accentColor)
                .frame(width: 16)
            Text(text)
                .font(.caption)
        }
    }

    private var annualCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Annual")
                    .font(.headline)
                Spacer()
                Text("7-Day Free Trial")
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.accentColor.opacity(0.18), in: Capsule())
                    .foregroundStyle(Color.accentColor)
            }

            Text(store.annualProduct?.displayPrice ?? "$19.99")
                .font(.title2.weight(.bold))
            Text("per year after 7-day free trial")
                .font(.caption2)
                .foregroundStyle(.secondary)

            Spacer(minLength: 4)

            Button {
                if let product = store.annualProduct {
                    Task { await store.purchase(product) }
                }
            } label: {
                Text(store.annualProduct != nil ? "Start 7-Day Free Trial" : "Unavailable Offline")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(store.annualProduct == nil || store.isPurchasing)
        }
        .padding(12)
        .frame(maxWidth: .infinity, minHeight: 150, alignment: .leading)
        .background(Color.accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(Color.accentColor.opacity(0.35), lineWidth: 1)
        )
    }

    private var lifetimeCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Lifetime")
                    .font(.headline)
                Spacer()
                Text("One-Time")
                    .font(.caption2.weight(.semibold))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Color.green.opacity(0.16), in: Capsule())
                    .foregroundStyle(.green)
            }

            Text(store.lifetimeProduct?.displayPrice ?? "$39.99")
                .font(.title2.weight(.bold))
            Text("pay once, own Wayspan Pro forever")
                .font(.caption2)
                .foregroundStyle(.secondary)

            Spacer(minLength: 4)

            Button {
                if let product = store.lifetimeProduct {
                    Task { await store.purchase(product) }
                }
            } label: {
                Text(store.lifetimeProduct != nil ? "Buy Lifetime" : "Unavailable Offline")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .disabled(store.lifetimeProduct == nil || store.isPurchasing)
        }
        .padding(12)
        .frame(maxWidth: .infinity, minHeight: 150, alignment: .leading)
        .background(Color.secondary.opacity(0.06), in: RoundedRectangle(cornerRadius: 10))
        .overlay(
            RoundedRectangle(cornerRadius: 10)
                .stroke(Color.secondary.opacity(0.22), lineWidth: 1)
        )
    }
}
