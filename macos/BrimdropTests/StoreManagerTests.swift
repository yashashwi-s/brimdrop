import XCTest
@testable import Brimdrop

@MainActor
final class StoreManagerTests: XCTestCase {
    func testProductIdentifiersMatchStoreKitConfiguration() {
        XCTAssertEqual(StoreManager.annualProductID, "com.brimdrop.pro.annual")
        XCTAssertEqual(StoreManager.lifetimeProductID, "com.brimdrop.pro.lifetime")
        XCTAssertEqual(StoreManager.allProductIDs, ["com.brimdrop.pro.annual", "com.brimdrop.pro.lifetime"])
    }

    func testEntitlementStateMachineTransitionsAndDemoUnlock() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let future = now.addingTimeInterval(86_400 * 30)
        let past = now.addingTimeInterval(-3_600)

        let manager = StoreManager()
        XCTAssertEqual(manager.entitlementState, .free)
        XCTAssertFalse(manager.isProUnlocked)

        // Demo Mode unlocks Pro preview while free
        manager.setDemoModeActive(true)
        XCTAssertEqual(manager.entitlementState, .demoPreview)
        XCTAssertTrue(manager.isProUnlocked)

        manager.setDemoModeActive(false)
        XCTAssertEqual(manager.entitlementState, .free)
        XCTAssertFalse(manager.isProUnlocked)

        // Active 7-day introductory trial unlocks Pro
        manager.applyVerifiedRecordsForTesting(
            [
                VerifiedEntitlementRecord(
                    productID: StoreManager.annualProductID,
                    expirationDate: future,
                    isIntroductoryTrial: true
                )
            ],
            now: now
        )
        XCTAssertEqual(manager.entitlementState, .trial(expiresAt: future))
        XCTAssertTrue(manager.isProUnlocked)

        // Expired annual subscription returns to free
        manager.applyVerifiedRecordsForTesting(
            [
                VerifiedEntitlementRecord(
                    productID: StoreManager.annualProductID,
                    expirationDate: past,
                    isIntroductoryTrial: false
                )
            ],
            now: now
        )
        XCTAssertEqual(manager.entitlementState, .free)
        XCTAssertFalse(manager.isProUnlocked)

        // Revoked lifetime transaction is ignored
        manager.applyVerifiedRecordsForTesting(
            [
                VerifiedEntitlementRecord(
                    productID: StoreManager.lifetimeProductID,
                    revocationDate: past
                )
            ],
            now: now
        )
        XCTAssertEqual(manager.entitlementState, .free)
        XCTAssertFalse(manager.isProUnlocked)

        // Lifetime takes precedence over annual subscription
        manager.applyVerifiedRecordsForTesting(
            [
                VerifiedEntitlementRecord(
                    productID: StoreManager.annualProductID,
                    expirationDate: future
                ),
                VerifiedEntitlementRecord(
                    productID: StoreManager.lifetimeProductID
                ),
            ],
            now: now
        )
        XCTAssertEqual(manager.entitlementState, .lifetimePro)
        XCTAssertTrue(manager.isProUnlocked)
    }
}
