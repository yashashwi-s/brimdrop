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
        ScrollView {
            VStack(alignment: .leading, spacing: Brim.sp16) {
                HStack(spacing: Brim.sp12) {
                    BrimBrandMark(size: 52)

                    VStack(alignment: .leading, spacing: 3) {
                        Text("Brimdrop Pro")
                            .font(.title2.weight(.semibold))
                        Text("Unlimited file transfers and custom connections. The Android app is free.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }

                if store.isProUnlocked {
                    HStack(spacing: Brim.sp8) {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(Brim.accent)
                        Text("\(store.entitlementState.badgeTitle) is active on this Mac.")
                            .font(.body.weight(.medium))
                    }
                    .padding(Brim.sp12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Brim.fillQuiet, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                } else {
                    benefitsList
                    pricingSection
                }

                if let status = store.statusMessage {
                    Text(status)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                if let error = store.errorMessage, !store.products.isEmpty {
                    Text(error)
                        .font(.subheadline)
                        .foregroundStyle(Brim.danger)
                }

                HStack(spacing: Brim.sp12) {
                    Button {
                        Task { await store.restorePurchases() }
                    } label: {
                        if store.isRestoring {
                            ProgressView().controlSize(.mini)
                        } else {
                            Text("Restore Purchase")
                        }
                    }
                    .buttonStyle(.plain)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .disabled(store.isRestoring || store.isPurchasing)

                    Text("·").foregroundStyle(.tertiary)

                    Link("Terms", destination: URL(string: "https://www.apple.com/legal/internet-services/itunes/dev/stdeula/")!)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)

                    Text("·").foregroundStyle(.tertiary)

                    Link("Privacy", destination: URL(string: "https://brimdrop.app/privacy")!)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }

                Text("Annual plans start with a 7-day free trial for eligible Apple Accounts and renew automatically unless cancelled at least 24 hours before the end of the current period in Apple Account settings.")
                    .font(.subheadline)
                    .foregroundStyle(.tertiary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(20)
        }
        .task {
            if store.products.isEmpty {
                await store.loadProducts()
            }
        }
    }

    private var benefitsList: some View {
        VStack(alignment: .leading, spacing: 6) {
            benefitLine("Send unlimited files, folders, and full-resolution photo batches")
            benefitLine("Choose connection priority across Wi-Fi, Tailscale, and internet")
            benefitLine("No account required — works directly between your phone and Mac")
        }
    }

    private func benefitLine(_ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Brim.sp8) {
            Image(systemName: "checkmark")
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(Brim.accentText)
            Text(text)
                .font(.callout)
                .foregroundStyle(.primary)
        }
    }

    @ViewBuilder
    private var pricingSection: some View {
        if store.isLoadingProducts {
            HStack(spacing: Brim.sp8) {
                ProgressView().controlSize(.small)
                Text("Loading plans…")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
            .padding(.vertical, Brim.sp8)
        } else if store.annualProduct == nil && store.lifetimeProduct == nil {
            HStack(spacing: Brim.sp12) {
                Text("Couldn't load prices.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                Button("Try Again") {
                    Task { await store.loadProducts() }
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
            .padding(Brim.sp12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Brim.fillQuiet, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        } else {
            VStack(spacing: Brim.sp8) {
                if let annual = store.annualProduct {
                    planRow(
                        title: "Annual",
                        subtitle: "7-day free trial, then \(annual.displayPrice) per year",
                        price: annual.displayPrice,
                        isSelected: selectedPlan == .annual
                    ) {
                        selectedPlan = .annual
                    }
                }

                if let lifetime = store.lifetimeProduct {
                    planRow(
                        title: "Lifetime",
                        subtitle: "Pay once, own Brimdrop Pro forever",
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
                HStack(spacing: Brim.sp8) {
                    if store.isPurchasing {
                        ProgressView().controlSize(.small).colorScheme(.dark)
                    }
                    Text(primaryButtonTitle)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(BrimPrimaryButtonStyle())
            .disabled(store.isPurchasing || (selectedProduct ?? store.annualProduct ?? store.lifetimeProduct) == nil)
        }
    }

    private var primaryButtonTitle: String {
        switch selectedPlan {
        case .annual:
            return "Start Free Trial"
        case .lifetime:
            if let price = store.lifetimeProduct?.displayPrice {
                return "Buy for \(price)"
            }
            return "Buy Lifetime"
        }
    }

    private func planRow(
        title: String,
        subtitle: String,
        price: String,
        isSelected: Bool,
        onSelect: @escaping () -> Void
    ) -> some View {
        Button(action: onSelect) {
            HStack(spacing: Brim.sp12) {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.system(size: 16))
                    .foregroundStyle(isSelected ? Brim.accent : .secondary)

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.body.weight(.medium))
                        .foregroundStyle(.primary)
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Text(price)
                    .font(.body.weight(.semibold).monospacedDigit())
                    .foregroundStyle(.primary)
            }
            .padding(.horizontal, Brim.sp12)
            .padding(.vertical, 10)
            .background {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(isSelected ? Brim.accent.opacity(0.08) : Brim.fillQuiet)
            }
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(isSelected ? Brim.accent : Brim.hairline, lineWidth: isSelected ? 1.25 : 0.75)
            }
        }
        .buttonStyle(.plain)
    }
}
