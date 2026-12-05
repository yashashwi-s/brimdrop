# Brimdrop — Mac App Store Submission & Review Readiness Guide

Submission runbook for the native SwiftUI macOS menu-bar app (**Brimdrop**), covering App Sandbox entitlements, App Review Notes + Demo Mode walkthrough, StoreKit 2 configuration & offline verification, and pre-upload archive validation.

---

## 1. App Sandbox Entitlements Justification

Brimdrop ships as a **100% sandboxed native SwiftUI + embedded Rust (`libbrimdrop_ffi.a`) macOS app** with **zero helper daemons**, **zero embedded `cloudflared` or third-party tunnel binaries**, **zero Accessibility/Input Monitoring TCC hacks**, and **zero private APIs**.

### Required Entitlements (`Brimdrop.entitlements`)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>com.apple.security.app-sandbox</key>
    <true/>
    <key>com.apple.security.network.client</key>
    <true/>
    <key>com.apple.security.network.server</key>
    <true/>
    <key>com.apple.security.files.user-selected.read-write</key>
    <true/>
</dict>
</plist>
```

### Entitlement-by-Entitlement App Review Justification

| Entitlement Key | Value | Why It Is Required | Least-Privilege Scope |
| --- | --- | --- | --- |
| `com.apple.security.app-sandbox` | `true` | Mandatory Mac App Store App Sandbox containerization. | App state (`SessionStore`, route config, transfer checkpoints) stays strictly inside the app container (`~/Library/Containers/<bundle-id>/Data/Library/Application Support/Brimdrop/`). |
| `com.apple.security.network.client` | `true` | Outbound QUIC/UDP & HTTPS connections to the user's paired Android device (LAN, Tailscale HTTPS, iroh direct QUIC, or self-hosted `iroh-relay`) and StoreKit 2 entitlement verification. | Uses macOS-verified TLS / mutually authenticated Ed25519 QUIC (`brimdrop/sync/1`). No `NSAllowsArbitraryLoads` exception. |
| `com.apple.security.network.server` | `true` | Binds a local QUIC UDP listener socket so the paired Android phone can dial the Mac directly over LAN Wi-Fi (`LAN Direct`) or holepunched P2P (`iroh Direct QUIC`) without routing traffic through a cloud server. | Accepts connections **only** from paired Android `EndpointId`s presenting a valid session token within a `±300s` replay window. Unpaired peers are dropped before application framing. |
| `com.apple.security.files.user-selected.read-write` | `true` | Allows the user to explicitly pick files/photos via `NSOpenPanel` (or drag-and-drop onto the menu-bar popover) to send to Android, and pick a save destination via `NSSavePanel` / user-selected folder bookmark for received files. | Never requests Full Disk Access, `files.downloads.read-write`, or broad home-directory access. Only touches files/folders explicitly chosen by the user. |

### Explicitly Excluded (Zero-Risk Audit)
- **No `cloudflared` or child-process helper binaries:** Unlike Electron/tunnel bridges, Brimdrop compiles `iroh` directly into `libbrimdrop_ffi.a` inside the signed main app binary. No `posix_spawn`, no `NSTask`/`Process`, no Login Item helper daemon outside `SMAppService`.
- **No private Apple frameworks or undocumented APIs:** Only public Apple SDK frameworks (`SwiftUI`, `AppKit`, `StoreKit`, `UserNotifications`, `Network`, `CoreImage`, `UniformTypeIdentifiers`).
- **No `com.apple.security.temporary-exception.*` keys:** Zero temporary sandbox exceptions.
- **macOS 15+ Local Network Privacy:** Include `NSLocalNetworkUsageDescription` (e.g., *"Brimdrop connects directly to your paired Android phone over local Wi-Fi for fast encrypted file, clipboard, and notification sync."*) in `Info.plist`.

---

## 2. App Review Notes & Demo Mode Walkthrough

Because Apple App Store reviewers evaluate macOS apps without pairing a physical Android phone, Brimdrop includes a built-in **Demo Mode** accessible directly from the menu-bar popover (and via **Settings -> Enable Demo Mode**). Demo Mode uses the exact same Rust `brimdrop-core` engine over an in-process simulated Android peer so every production feature can be evaluated end-to-end.

### Copy-Pasteable App Review Notes (App Store Connect)

> **App Review Notes — Brimdrop**
>
> Brimdrop is a native Mac menu-bar companion for Android phones using end-to-end encrypted peer-to-peer QUIC sync (no cloud account required).
>
> **Evaluating Without an Android Phone (Demo Mode):**
> 1. Launch **Brimdrop** — its icon appears in the macOS menu bar (top-right).
> 2. Click the Brimdrop menu-bar icon and click **"Try Demo Mode"** on the onboarding card (or open **Settings -> Demo Mode -> Enable Demo Mode**).
> 3. Demo Mode pairs a simulated Android device (*"Pixel 9 Pro (Demo)"*) using the real local `brimdrop-core` routing, permission, and hash-verified transfer engine — no physical phone or external account is required.
>
> **StoreKit 2 Purchases:**
> - All StoreKit 2 products (7-day Free Trial, Annual, and Lifetime Unlock) are testable with a standard Sandbox Apple Account directly from **Settings -> Upgrade / License**, including the **Restore Purchases** button (`AppStore.sync()`).
>
> **Entitlements & Privacy:**
> - `network.server` is used solely to accept local Wi-Fi / direct QUIC connections from paired Android devices.
> - `files.user-selected.read-write` is used solely for files/folders explicitly selected by the user for transfer.
> - No third-party tunnel binaries, no background daemons, no analytics, and no cloud user accounts.

### Step-by-Step Reviewer Demo Mode Walkthrough

| Step | Reviewer Action | Expected Verifiable Result |
| --- | --- | --- |
| **1. Enter Demo Mode** | Click Brimdrop menu-bar icon -> **Try Demo Mode**. | Status badge switches to **Connected (`Pixel 9 Pro (Demo)`)** via `LAN Direct` with live RTT readout (`~2 ms`). |
| **2. Notification Mirroring & OTP Guard** | Click **Simulate Notification** in Demo Controls (triggers 1 normal message + 1 simulated bank OTP notification). | Normal notification renders in the popover & macOS Notification Center. The simulated OTP notification is **explicitly dropped / marked redacted by policy** (never displayed or stored), demonstrating Brimdrop's OTP safety posture. |
| **3. Bidirectional Clipboard Sync** | Copy any text on macOS (`Cmd+C`) and click **Send Clipboard**, or click **Simulate Phone Copy**. | Popover shows clipboard sync confirmation and timestamp; simulated phone copy updates the Mac pasteboard when `Clipboard` permission is enabled on the active route. |
| **4. Route Priority & Unreachable LAN Skip** | Open **Routes** tab. Drag `Tailscale HTTPS` or `iroh Direct QUIC` above/below `LAN Direct`. Then click **Simulate LAN Unreachable**. | Reordering immediately updates active priority order (preserving per-route scopes). When LAN becomes unreachable, `LAN Direct` transitions to **`Skipped (retry last)`**, active traffic fails over cleanly to the next reachable route in `< 3s`, and LAN is not repeatedly hammered until all higher-availability routes fail or network changes. |
| **5. Per-Route Permission Scopes** | On the currently active route (e.g. `iroh Relay` or `Tailscale HTTPS`), toggle **Files = OFF** while keeping **Notifications = ON**. Attempt a demo file send. | File transfer is **blocked by route policy** with a clear UI notice (*"Files disabled on active route"*), while simulated notifications continue delivering normally. Re-enabling **Files = ON** restores transfers immediately. |
| **6. Resumable Hash-Verified File Transfer** | Select a local file via `NSOpenPanel` (or click **Run Demo Transfer**) and click **Simulate Mid-Transfer Interrupt -> Resume**. | Progress pauses mid-stream, resumes strictly from the remaining missing chunks using `TransferCheckpoint`, and displays **`Verified (SHA-256 match)`** on completion. |
| **7. Exit Demo Mode** | Click **Exit Demo Mode** in Settings. | Demo device and synthetic events are purged cleanly; real QR pairing view returns with zero leftover state. |

---

## 3. StoreKit 2 Configuration & Verification Guide

### 3.1 Product Catalog

Configure the following products in App Store Connect (and mirror them identically in `macos/Brimdrop/Brimdrop.storekit` for local Xcode StoreKit Testing):

| Product ID | Type | Price Tier (Suggested) | Introductory Offer | Entitlement Granted |
| --- | --- | --- | --- | --- |
| `com.brimdrop.pro.annual` | Auto-Renewable Subscription (1 Year) | $19.99 / year | **7-Day Free Trial** (eligible new subscribers) | Full Pro unlock (all routes, unlimited transfers, multi-device) |
| `com.brimdrop.pro.lifetime` | Non-Consumable | $39.99 one-time | None | Permanent Pro unlock (no recurring renewal) |

*(Exact bundle prefix `com.brimdrop.*` matches the macOS target's `PRODUCT_BUNDLE_IDENTIFIER = com.brimdrop.app` and `macos/Brimdrop/Resources/Products.storekit`.)*

### 3.2 StoreKit 2 Implementation Requirements

1. **Global Transaction Listener at Launch:** Start a detached `Task` observing `Transaction.updates` inside `App.init()` (not only when the paywall opens) so renewals, Ask-to-Buy approvals, refunds/revocations, and cross-Mac syncs are processed and `await transaction.finish()` is always called.
2. **Cryptographic Verification (`VerificationResult`):** Only unlock Pro when `case .verified(let tx)` succeeds and `tx.revocationDate == nil` (and for subscriptions, `tx.expirationDate == nil || tx.expirationDate! > Date()`). Never trust `.unverified` payloads.
3. **Offline Entitlement Handling:**
   - StoreKit 2 caches Apple-signed JWS transactions locally inside `storekitd`.
   - On launch (even with Wi-Fi disabled), iterate `for await result in Transaction.currentEntitlements`: both active `com.brimdrop.pro.annual` (including active 7-day trial) and `com.brimdrop.pro.lifetime` verify offline with **zero network calls** once previously cached on that Mac.
   - **Cold-offline edge case:** If a user installs Brimdrop on a brand-new Mac and launches it while completely offline before any `storekitd` cache exists, `currentEntitlements` is empty until online; display a non-blocking banner (*"Connect to the internet once to verify your purchase or restore entitlements"*) while preserving Demo Mode and free-tier pairing.
   - **Reconciliation on reconnect:** Expired or refunded subscriptions stay cached until `storekitd` reconnects; `Transaction.updates` automatically re-evaluates entitlement state once online.
4. **Restore Purchases (`AppStore.sync()`):**
   - Provide an explicit **"Restore Purchases"** button in both the Paywall sheet and Settings -> License.
   - Wire it to `try await AppStore.sync()` followed by refreshing `Transaction.currentEntitlements`.
   - **Never call `AppStore.sync()` automatically on app launch** — it triggers an Apple Account password prompt and causes App Review rejection.
5. **Subscription Disclosures (Guideline 3.1.2):**
   - Paywall UI must clearly display subscription title, length (1 year), trial duration (7 days free, then billed annually unless cancelled at least 24 hours before renewal), price loaded dynamically from `Product.displayPrice`, Privacy Policy link, and Terms of Use (Apple Standard EULA) link.

### 3.3 StoreKit 2 Verification Checklist

- [ ] **Local Xcode StoreKit Testing:** Run scheme with `Brimdrop.storekit` enabled; verify 7-day trial purchase, upgrade from Annual -> Lifetime, simulated refund/revocation, and interrupted purchase (`Ask to Buy`).
- [ ] **Offline Test:** Purchase `com.brimdrop.pro.lifetime` (or `annual`), quit Brimdrop, disable Wi-Fi/Ethernet, relaunch Brimdrop -> confirm Pro stays unlocked via `Transaction.currentEntitlements` with zero errors or login prompts.
- [ ] **Restore Purchases Test:** Delete local app container or switch to a second Mac signed into the same Sandbox Apple ID, click **Restore Purchases** -> confirm `AppStore.sync()` restores entitlement cleanly.
- [ ] **Sandbox Environment Test:** Archive signed with Mac Development/Distribution cert and test against a real Sandbox Apple Account before App Store Connect submission.

---

## 4. Sandbox Archive Validation Checklist

Run every command below locally on the Release `.xcarchive` **before** uploading to App Store Connect / Transporter.

### 4.1 Build Release Archive
```bash
xcodebuild \
  -project macos/Brimdrop.xcodeproj \
  -scheme Brimdrop \
  -configuration Release \
  -destination 'generic/platform=macOS' \
  -archivePath build/Brimdrop.xcarchive \
  archive
```
*(Replace `-project` with `-workspace` if using an Xcode workspace.)*

### 4.2 Verify Code Signature (Deep + Strict)
```bash
APP_PATH="build/Brimdrop.xcarchive/Products/Applications/Brimdrop.app"

codesign --verify --deep --strict --verbose=2 "$APP_PATH"
codesign -dv --verbose=4 "$APP_PATH"
```
**Pass criteria:** `valid on disk` and `satisfies its Designated Requirement`, signed with `Apple Distribution` (for App Store upload) and hardened runtime enabled.

### 4.3 Inspect Embedded Entitlements (Exact Match Audit)
```bash
codesign -d --entitlements :- "$APP_PATH"
```
**Pass criteria:** Output contains **ONLY**:
- `com.apple.security.app-sandbox = true`
- `com.apple.security.network.client = true`
- `com.apple.security.network.server = true`
- `com.apple.security.files.user-selected.read-write = true`
- Standard App Store provisioning keys (`com.apple.application-identifier`, `com.apple.developer.team-identifier`)

Zero `temporary-exception.*`, zero `disable-library-validation`, zero `allow-unsigned-executable-memory`.

### 4.4 Audit Linked Libraries & Bundled Binaries (Zero Helper / Private API Check)
```bash
# 1. Verify no unexpected executables or helper binaries (e.g. cloudflared) exist in the bundle
find "$APP_PATH/Contents" -type f -perm +111

# 2. Verify only public Apple system frameworks are dynamically linked
otool -L "$APP_PATH/Contents/MacOS/Brimdrop"
```
**Pass criteria:**
- `find` returns **only** `Contents/MacOS/Brimdrop` (Rust core is statically linked via `libbrimdrop_ffi.a`).
- `otool -L` lists **zero** `/System/Library/PrivateFrameworks/*`, zero Homebrew `/opt/homebrew/*` dylibs, and zero `@rpath` missing libraries.

### 4.5 Verify `Info.plist` & Archive Export
```bash
plutil -lint "$APP_PATH/Contents/Info.plist"
defaults read "$APP_PATH/Contents/Info.plist" LSApplicationCategoryType
defaults read "$APP_PATH/Contents/Info.plist" NSLocalNetworkUsageDescription
```
- [ ] `LSApplicationCategoryType` is set (e.g. `public.app-category.utilities` or `public.app-category.productivity`).
- [ ] `CFBundleShortVersionString` and `CFBundleVersion` incremented cleanly.
- [ ] `ITSAppUsesNonExemptEncryption` evaluated accurately (Brimdrop uses standard TLS 1.3 / QUIC / Ed25519 authentication and encryption; declare standard encryption / French compliance / BIS exemption as applicable in App Store Connect).
- [ ] Export `.pkg` with `xcodebuild -exportArchive` (method `app-store-connect`) and validate via **Transporter** (`Validate` passes with 0 errors and 0 sandbox/entitlement warnings).
