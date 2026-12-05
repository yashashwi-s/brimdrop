import Foundation
import Observation
import StoreKit

/// Pure value representation of a verified StoreKit 2 transaction for offline entitlement evaluation & unit testing.
public struct VerifiedEntitlementRecord: Equatable, Hashable, Sendable {
    public let productID: String
    public let revocationDate: Date?
    public let expirationDate: Date?
    public let isIntroductoryTrial: Bool

    public init(
        productID: String,
        revocationDate: Date? = nil,
        expirationDate: Date? = nil,
        isIntroductoryTrial: Bool = false
    ) {
        self.productID = productID
        self.revocationDate = revocationDate
        self.expirationDate = expirationDate
        self.isIntroductoryTrial = isIntroductoryTrial
    }
}

public enum ProEntitlementState: Equatable, Hashable, Sendable {
    case free
    case trial(expiresAt: Date?)
    case annualPro(expiresAt: Date?)
    case lifetimePro
    case demoPreview

    public var isProUnlocked: Bool {
        switch self {
        case .free:
            return false
        case .trial, .annualPro, .lifetimePro, .demoPreview:
            return true
        }
    }

    public var badgeTitle: String {
        switch self {
        case .free: return "Free Tier"
        case .trial: return "Pro Trial Active"
        case .annualPro: return "Brimdrop Pro (Annual)"
        case .lifetimePro: return "Brimdrop Pro (Lifetime)"
        case .demoPreview: return "Pro Preview (Demo Mode)"
        }
    }
}

public enum EntitlementEvaluator {
    public static let annualProductID = "com.brimdrop.pro.annual"
    public static let lifetimeProductID = "com.brimdrop.pro.lifetime"
    public static let allProductIDs: Set<String> = [annualProductID, lifetimeProductID]

    /// Evaluates verified StoreKit 2 entitlement records deterministically (supports offline verification & Demo Mode preview).
    public static func evaluate(
        records: [VerifiedEntitlementRecord],
        demoModeActive: Bool,
        now: Date = Date()
    ) -> ProEntitlementState {
        let activeRecords = records.filter { record in
            guard allProductIDs.contains(record.productID) else { return false }
            if record.revocationDate != nil {
                return false
            }
            if let expiration = record.expirationDate, expiration <= now {
                return false
            }
            return true
        }

        if activeRecords.contains(where: { $0.productID == lifetimeProductID }) {
            return .lifetimePro
        }

        if let annual = activeRecords
            .filter({ $0.productID == annualProductID })
            .sorted(by: { ($0.expirationDate ?? .distantFuture) > ($1.expirationDate ?? .distantFuture) })
            .first
        {
            if annual.isIntroductoryTrial {
                return .trial(expiresAt: annual.expirationDate)
            }
            return .annualPro(expiresAt: annual.expirationDate)
        }

        if demoModeActive {
            return .demoPreview
        }

        return .free
    }
}

/// Manages StoreKit 2 products, background `Transaction.updates`, offline `Transaction.currentEntitlements`,
/// and explicit user-triggered `AppStore.sync()` Restore Purchases.
@MainActor
@Observable
public final class StoreManager {
    public static let annualProductID = EntitlementEvaluator.annualProductID
    public static let lifetimeProductID = EntitlementEvaluator.lifetimeProductID
    public static let allProductIDs = EntitlementEvaluator.allProductIDs

    public private(set) var products: [Product] = []
    public private(set) var entitlementState: ProEntitlementState = .free
    public private(set) var verifiedRecords: [VerifiedEntitlementRecord] = []
    public private(set) var isLoadingProducts: Bool = false
    public private(set) var isPurchasing: Bool = false
    public private(set) var isRestoring: Bool = false
    public private(set) var statusMessage: String?
    public private(set) var errorMessage: String?
    public private(set) var demoModeUnlocked: Bool = false

    @ObservationIgnored
    private var updatesTask: Task<Void, Never>?

    public init() {}

    deinit {
        updatesTask?.cancel()
    }

    public var isProUnlocked: Bool {
        entitlementState.isProUnlocked
    }

    public var annualProduct: Product? {
        products.first { $0.id == Self.annualProductID }
    }

    public var lifetimeProduct: Product? {
        products.first { $0.id == Self.lifetimeProductID }
    }

    /// Starts the global StoreKit 2 `Transaction.updates` listener at app launch
    /// and reads offline-cached `Transaction.currentEntitlements` (never calls `AppStore.sync()` on launch).
    public func startObservingTransactions() {
        guard updatesTask == nil else { return }
        updatesTask = Task.detached(priority: .background) { [weak self] in
            for await verificationResult in Transaction.updates {
                await self?.handle(verificationResult: verificationResult)
            }
        }
        Task { [weak self] in
            await self?.refreshEntitlements()
            await self?.loadProducts()
        }
    }

    public func stopObservingTransactions() {
        updatesTask?.cancel()
        updatesTask = nil
    }

    public func setDemoModeActive(_ active: Bool) {
        demoModeUnlocked = active
        recomputeEntitlement()
    }

    /// Loads products from App Store / local `Products.storekit`.
    public func loadProducts() async {
        guard !isLoadingProducts else { return }
        isLoadingProducts = true
        defer { isLoadingProducts = false }

        do {
            let fetched = try await Product.products(for: Self.allProductIDs)
            self.products = fetched.sorted { lhs, rhs in
                if lhs.id == Self.annualProductID { return true }
                if rhs.id == Self.annualProductID { return false }
                return lhs.id < rhs.id
            }
            if fetched.isEmpty && !isProUnlocked {
                statusMessage = "Connect to the internet once to load pricing or restore entitlements."
            } else {
                errorMessage = nil
            }
        } catch {
            // Non-blocking offline resilience: preserve offline cached entitlements and Demo Mode.
            statusMessage = "Offline mode: cached entitlements remain active. Connect once to load store pricing."
        }
    }

    /// Evaluates Apple-signed JWS transactions cached locally in `storekitd` (zero network required offline).
    public func refreshEntitlements() async {
        var records: [VerifiedEntitlementRecord] = []
        for await result in Transaction.currentEntitlements {
            if case .verified(let transaction) = result {
                records.append(Self.mapTransaction(transaction))
            }
        }
        verifiedRecords = records
        recomputeEntitlement()
    }

    /// Initiates a StoreKit 2 purchase for the selected product.
    public func purchase(_ product: Product) async {
        guard !isPurchasing else { return }
        isPurchasing = true
        errorMessage = nil
        statusMessage = nil
        defer { isPurchasing = false }

        do {
            let result = try await product.purchase()
            switch result {
            case .success(let verification):
                switch verification {
                case .verified(let transaction):
                    await transaction.finish()
                    await refreshEntitlements()
                    statusMessage = "Purchase verified. Thank you for supporting Brimdrop!"
                case .unverified(_, let verificationError):
                    errorMessage = "Could not verify purchase signature: \(verificationError.localizedDescription)"
                }
            case .userCancelled:
                statusMessage = "Purchase cancelled."
            case .pending:
                statusMessage = "Purchase pending approval (Ask to Buy)."
            @unknown default:
                errorMessage = "Unexpected StoreKit purchase result."
            }
        } catch {
            errorMessage = "Purchase failed: \(error.localizedDescription)"
        }
    }

    /// User-initiated Restore Purchases using `AppStore.sync()` (never called automatically on launch).
    public func restorePurchases() async {
        guard !isRestoring else { return }
        isRestoring = true
        errorMessage = nil
        statusMessage = nil
        defer { isRestoring = false }

        do {
            try await AppStore.sync()
            await refreshEntitlements()
            if isProUnlocked {
                statusMessage = "Purchases restored: \(entitlementState.badgeTitle)."
            } else {
                statusMessage = "No active Brimdrop Pro purchases found for this Apple Account."
            }
        } catch {
            errorMessage = "Restore failed: \(error.localizedDescription)"
        }
    }

    /// Applies synthetic records directly (used by unit tests to verify state transitions cleanly).
    public func applyVerifiedRecordsForTesting(_ records: [VerifiedEntitlementRecord], now: Date = Date()) {
        verifiedRecords = records
        entitlementState = EntitlementEvaluator.evaluate(
            records: records,
            demoModeActive: demoModeUnlocked,
            now: now
        )
    }

    private func handle(verificationResult: VerificationResult<Transaction>) async {
        switch verificationResult {
        case .verified(let transaction):
            await transaction.finish()
            await refreshEntitlements()
        case .unverified:
            break
        }
    }

    private func recomputeEntitlement() {
        entitlementState = EntitlementEvaluator.evaluate(
            records: verifiedRecords,
            demoModeActive: demoModeUnlocked
        )
    }

    private static func mapTransaction(_ transaction: Transaction) -> VerifiedEntitlementRecord {
        let isTrial: Bool
        if #available(macOS 14.2, *) {
            isTrial = transaction.offer?.type == .introductory && transaction.offer?.paymentMode == .freeTrial
        } else {
            isTrial = transaction.offerType == .introductory
        }
        return VerifiedEntitlementRecord(
            productID: transaction.productID,
            revocationDate: transaction.revocationDate,
            expirationDate: transaction.expirationDate,
            isIntroductoryTrial: isTrial
        )
    }
}
