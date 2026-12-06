import StoreKit
import SwiftUI

struct PaywallView: View {
    @Bindable var store: StoreManager

    @State private var selectedPlan: PlanOption = .annual

    private enum PlanOption {
        case annual
        case lifetime
    }

    private var selectedProduct: Product? {
        switch selectedPlan {
        case .annual: return store.annualProduct
        case .lifetime: return store.lifetimeProduct
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            BrimSettingsPaneHeader(
                title: "Brimdrop Pro",
                subtitle: "Unlimited file & folder transfers and custom routes. Android companion is always free."
            )

            if store.isProUnlocked {
                BrimSettingsCard {
                    BrimSettingsRow(
                        icon: "checkmark.seal.fill",
                        tint: Brim.emerald,
                        title: "\(store.entitlementState.badgeTitle) Active",
                        subtitle: "Thank you for supporting independent macOS software."
                    ) {
                        Text("UNLOCKED")
                            .font(.system(size: 10, weight: .bold))
                            .tracking(0.5)
                            .foregroundStyle(Brim.emerald)
                            .padding(.horizontal, 8)
                            .frame(height: 22)
                            .background(Brim.emerald.opacity(0.14), in: Capsule())
                    }
                }
            } else {
                benefitsCard
                pricingSection
            }

            if let status = store.statusMessage {
                Text(status)
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            if let error = store.errorMessage, !store.products.isEmpty {
                Text(error)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(Brim.danger)
            }

            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 12) {
                    Button {
                        Task { await store.restorePurchases() }
                    } label: {
                        if store.isRestoring {
                            ProgressView().controlSize(.mini)
                        } else {
                            Text("Restore Purchase")
                        }
                    }
                    .buttonStyle(BrimPillButtonStyle(compact: true))
                    .disabled(store.isRestoring || store.isPurchasing)

                    Spacer()

                    Link("Terms", destination: URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)

                    Text("·").foregroundStyle(.tertiary)

                    Link("Privacy", destination: URL(string: "https://brimdrop.app/privacy")!)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                }

                Text("Annual plans start with a 7-day free trial for eligible Apple Accounts and renew automatically unless cancelled at least 24 hours before the end of the current period in Apple Account settings.")
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .task {
            if store.products.isEmpty {
                await store.loadProducts()
            }
        }
    }

    private var benefitsCard: some View {
        BrimSettingsCard {
            benefitRow(
                icon: "folder.fill",
                tint: Brim.accent,
                title: "Unlimited Files & Nested Folders",
                subtitle: "Full-speed striped transfers and lossless photo batches with SHA-256 verification."
            )
            BrimDivider(leadingInset: 54)
            benefitRow(
                icon: "network",
                tint: Brim.emerald,
                title: "Custom Route Priority & Tailscale",
                subtitle: "Pin LAN Wi-Fi, Tailscale HTTPS, and direct peer-to-peer failover in your exact order."
            )
            BrimDivider(leadingInset: 54)
            benefitRow(
                icon: "lock.shield.fill",
                tint: Brim.cyan,
                title: "Private, Local-First Architecture",
                subtitle: "Zero accounts, zero cloud staging, end-to-end encrypted directly between your devices."
            )
        }
    }

    private func benefitRow(icon: String, tint: Color, title: String, subtitle: String) -> some View {
        HStack(spacing: 12) {
            BrimIconWell(systemName: icon, tint: tint)

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundStyle(.primary)
                Text(subtitle)
                    .font(.system(size: 11.5))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }

    @ViewBuilder
    private var pricingSection: some View {
        if store.isLoadingProducts {
            BrimSettingsCard {
                HStack(spacing: 10) {
                    ProgressView().controlSize(.small)
                    Text("Loading App Store plans…")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                .padding(14)
            }
        } else if store.annualProduct == nil && store.lifetimeProduct == nil {
            BrimSettingsCard {
                HStack(spacing: 12) {
                    Text("Couldn't load App Store prices right now.")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("Try Again") {
                        Task { await store.loadProducts() }
                    }
                    .buttonStyle(BrimPillButtonStyle())
                }
                .padding(14)
            }
        } else {
            VStack(spacing: 10) {
                HStack(spacing: 10) {
                    if let annual = store.annualProduct {
                        planCard(
                            title: "Annual",
                            badge: "7-Day Free Trial",
                            subtitle: "Then \(annual.displayPrice) / year",
                            price: annual.displayPrice,
                            isSelected: selectedPlan == .annual
                        ) {
                            selectedPlan = .annual
                        }
                    }

                    if let lifetime = store.lifetimeProduct {
                        planCard(
                            title: "Lifetime",
                            badge: "One-Time",
                            subtitle: "Pay once, own forever",
                            price: lifetime.displayPrice,
                            isSelected: selectedPlan == .lifetime
                        ) {
                            selectedPlan = .lifetime
                        }
                    }
                }

                Button {
                    if let product = selectedProduct ?? store.annualProduct ?? store.lifetimeProduct {
                        Task { await store.purchase(product) }
                    }
                } label: {
                    HStack(spacing: 8) {
                        if store.isPurchasing {
                            ProgressView().controlSize(.small).colorScheme(.dark)
                        }
                        Text(primaryButtonTitle)
                    }
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(BrimPrimaryButtonStyle(height: 36))
                .disabled(store.isPurchasing || (selectedProduct ?? store.annualProduct ?? store.lifetimeProduct) == nil)
            }
        }
    }

    private var primaryButtonTitle: String {
        switch selectedPlan {
        case .annual:
            return "Start 7-Day Free Trial"
        case .lifetime:
            if let price = store.lifetimeProduct?.displayPrice {
                return "Unlock Lifetime for \(price)"
            }
            return "Unlock Lifetime"
        }
    }

    private func planCard(
        title: String,
        badge: String,
        subtitle: String,
        price: String,
        isSelected: Bool,
        onSelect: @escaping () -> Void
    ) -> some View {
        Button(action: onSelect) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(badge)
                        .font(.system(size: 10, weight: .bold))
                        .foregroundStyle(isSelected ? Brim.accentText : .secondary)
                        .padding(.horizontal, 7)
                        .frame(height: 19)
                        .background(
                            isSelected ? Brim.accent.opacity(0.14) : Brim.surfaceWell,
                            in: Capsule()
                        )

                    Spacer()

                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 15))
                        .foregroundStyle(isSelected ? Brim.accent : Color.secondary.opacity(0.6))
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text(price)
                        .font(.system(size: 18, weight: .bold).monospacedDigit())
                        .foregroundStyle(.primary)
                    Text(subtitle)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(isSelected ? Brim.accent.opacity(0.08) : Brim.surfaceCard)
            }
            .overlay {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(
                        isSelected ? Brim.accent : Brim.borderSubtle,
                        lineWidth: isSelected ? 1.5 : 0.75
                    )
            }
        }
        .buttonStyle(.plain)
    }
}
