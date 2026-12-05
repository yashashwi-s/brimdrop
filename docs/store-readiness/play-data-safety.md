# Brimdrop — Google Play Data Safety, Permissions & Closed Testing Guide

Submission and compliance guide for the free native Kotlin Android companion app (**Brimdrop**, package `com.brimdrop.android`).

---

## 1. Google Play Data Safety Form Answer Table

Brimdrop is strictly peer-to-peer: **zero user accounts**, **zero developer cloud storage**, **zero analytics / telemetry / crash-reporting / advertising SDKs**. All sync traffic between Android and macOS is end-to-end encrypted with mutually authenticated QUIC (TLS 1.3 over Ed25519 `EndpointId`s, ALPN `brimdrop/sync/1`). When direct NAT traversal is blocked and traffic falls back through Brimdrop's self-hosted `iroh-relay`, the relay processes only opaque encrypted datagrams and ephemeral routing identifiers (`EndpointId`s) in memory with zero disk persistence and zero payload logging.

### Section 1: Data Collection and Security Overview

| Play Console Prompt | Exact Answer | Justification / Compliance Note |
| --- | --- | --- |
| Does your app collect or share any of the required user data types? | **No** *(see ephemeral-transit disclosure below)* | Under Google Play's Data Safety policy, data that is **only transferred directly between user-owned devices (P2P)** or **processed ephemerally in transit while end-to-end encrypted so the developer cannot read or store it** is not "collected" by the developer. Zero data is stored on developer servers or shared with third parties. |
| Is all of the user data collected by your app encrypted in transit? | **Yes** *(if "Yes" is ever selected for diagnostics/relay metadata)* | Every frame sent over LAN Direct, Tailscale HTTPS, iroh Direct QUIC, or self-hosted `iroh-relay` is end-to-end encrypted via TLS 1.3 / QUIC (`brimdrop/sync/1`). |
| Do you provide a way for users to request that their data is deleted? | **Not applicable** (no account / no developer cloud data) | Users can revoke any paired Mac or clear all local pairing/session state in one tap inside Android app Settings -> Unpair / Clear Local Data. |
| Privacy Policy URL | Required (e.g. `https://brimdrop.app/privacy`) | Must explicitly state: (a) zero cloud storage/accounts, (b) E2E encrypted P2P sync, (c) self-hosted relay sees only encrypted packets and ephemeral `EndpointId` routing metadata with zero payload/IP logging, (d) OTP/sensitive notifications are dropped on-device. |

### Section 2: Per-Category Data Safety Audit Table

| Play Data Category | Collected? | Shared? | Local / P2P Handling Details |
| --- | --- | --- | --- |
| **Location** | No | No | Never requested (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` not in manifest). |
| **Personal info** (Name, Email, Phone, User IDs) | No | No | No login, no email, no account creation. Pairing uses a local 5-minute one-time QR token (`brimdrop://pair?...`). |
| **Financial info** | No | No | Android app is **100% free** with zero Play Billing SDK or payments; all licensing is on Mac App Store. |
| **Health and fitness** | No | No | Not accessed. |
| **Messages** (Emails, SMS, In-app messages) | No | No | Non-OTP notifications are mirrored strictly peer-to-peer to the user's own paired Mac only when the user enables `NotificationListenerService` and grants the `notifications` scope on the active route. Never sent to developer servers. Sensitive/OTP notifications are explicitly dropped. |
| **Photos and videos** | No | No | User-selected files/photos transfer directly over E2E encrypted QUIC to the paired Mac; never uploaded to developer infrastructure. |
| **Files and docs** | No | No | User-selected files transfer peer-to-peer with per-chunk + full-file SHA-256 verification; zero cloud staging. |
| **App activity / App info and performance** | No | No | No Firebase Analytics, no Crashlytics, no Sentry, no third-party telemetry SDKs. |
| **Device or other IDs** | No | No | App generates a random local Ed25519 keypair (`EndpointId`) stored inside app-private storage (not linked to Advertising ID, Android ID, IMEI, or user identity) and resets on unpair/reinstall. |

> **Conservative Review Note:** If Google Play's automated pre-launch scanner flags the presence of `iroh-relay` HTTPS traffic and requests disclosure of transient relay routing metadata, declare **only** `Device or other IDs` -> *Processed ephemerally* -> *App functionality* -> *Encrypted in transit* -> *Not shared*, noting that only random Ed25519 public keys (`EndpointId`s) traverse the stateless relay in memory and zero plaintext user content is accessible.

---

## 2. Android Foreground Service Declaration (`connectedDevice` & `dataSync`)

Android 14+ (API 34) and Android 15 (API 35) enforce strict runtime prerequisites and mandatory Play Console declarations (with a physical-device video demo) for every `android:foregroundServiceType` declared in `AndroidManifest.xml`.

### 2.1 Manifest Permissions & Android 15 Compliance Architecture

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />
<uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

| Service | `foregroundServiceType` | Qualifying Runtime Prerequisite | Android 15 Timeout Rule & Handling |
| --- | --- | --- | --- |
| `BrimdropForegroundService` (persistent peer link) | `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` + `CHANGE_NETWORK_STATE` (valid qualifying transport permission for network-connected companion devices; avoids `SecurityException` on `startForeground()`). | **No 6-hour background cap.** Maintains the live encrypted QUIC session with the paired Mac, displaying a clear persistent notification (*"Connected to MacBook Pro via LAN Direct"* with Pause/Disconnect action). |
| `BrimdropTransferService` (active file/photo batch transfer) | `dataSync` | `FOREGROUND_SERVICE_DATA_SYNC` | **Android 15 6-hour/24h cumulative background limit.** Started **only** during explicit user-initiated file or 200-photo batch transfers, stopped immediately when transfer finishes, AND implements `Service.onTimeout(int startId, int fgsType)` to checkpoint progress (`TransferCheckpoint`) and call `stopSelf()` within seconds to prevent fatal `RemoteServiceException`. |

*(Audit merged manifest with `./gradlew :app:processReleaseMainManifest` to confirm no library silently injects unused FGS types.)*

### 2.2 Play Console Foreground Service Declaration Text (Copy-Paste)

**1. `connectedDevice` Declaration**
- **Functionality description:**
  > Brimdrop maintains a persistent, user-initiated, end-to-end encrypted local/peer-to-peer QUIC network connection between the user's Android phone and their paired macOS computer so notifications, clipboard updates, and incoming file transfers arrive in real time. The foreground service starts only after the user explicitly pairs their Mac via QR code and enables Sync, and displays a continuous status notification showing the active route and a one-tap Disconnect button.
- **User impact if deferred or interrupted:**
  > Deferring or batching this connection via WorkManager breaks real-time companion mirroring: notifications from the phone would arrive minutes or hours late on the Mac, bidirectional clipboard copy/paste would stop working, and incoming file transfers initiated from the Mac could not reach the phone.

**2. `dataSync` Declaration**
- **Functionality description:**
  > When a user explicitly selects files or a photo batch (e.g., 200 photos or a 1 GB video) to transfer to their paired Mac, Brimdrop runs a bounded `dataSync` foreground service displaying live byte progress, transfer speed, and a Cancel button while streaming SHA-256 verified chunks over peer-to-peer QUIC. The service terminates immediately upon transfer completion or cancellation and handles Android 15 `onTimeout()` by saving a resumable checkpoint and calling `stopSelf()`.
- **User impact if deferred or interrupted:**
  > Interrupting an active user-initiated multi-hundred-megabyte transfer when the user switches apps or locks the screen causes stalled transfers, incomplete photo batches, and broken user expectations during active file sharing.

### 2.3 Required Physical-Device Demo Video Script (25–30 seconds, Unlisted YouTube)

Record on a real Android 14/15 phone (no emulator) with no login wall on the video URL:
1. **0:00–0:05:** Open **Brimdrop** on the Android device; show paired Mac status card (`Paired: MacBook Pro`) and tap **Connect / Start Sync**.
2. **0:05–0:10:** Show status transitioning to **Connected (`LAN Direct`)**; pull down the Android notification shade to clearly show the persistent `connectedDevice` notification (*"Brimdrop Connected — LAN Direct"*, with Disconnect action).
3. **0:10–0:18:** Return to Brimdrop, tap **Send Files**, select a test file/photo batch, and tap **Send** to trigger the bounded `dataSync` transfer.
4. **0:18–0:25:** Pull down the notification shade again to show the active transfer progress notification (`%`, MB/s, Cancel action), then show transfer completion (`Verified SHA-256`) and automatic removal of the `dataSync` notification while `connectedDevice` remains active.

---

## 3. `NotificationListenerService` Declaration & Explicit OTP Drop Policy

### 3.1 Why Brimdrop Explicitly Drops OTP Interception

Starting in **Android 13** and enforced strictly in **Android 15 (API 35)**, Android System Intelligence automatically identifies sensitive notifications (SMS/app one-time passcodes, 2FA verification codes, banking auth prompts) and redacts their text to `"Sensitive notification content hidden"` for all apps that do not hold the restricted `android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS` permission (`protectionLevel="signature|role"`, reserved strictly for system UI, Android Auto, and privileged `COMPANION_DEVICE_WATCH` roles).

**Brimdrop's explicit product & security design:**
1. **Never request restricted OTP permissions:** `AndroidManifest.xml` does **not** declare `RECEIVE_SENSITIVE_NOTIFICATIONS`, `READ_SMS`, `RECEIVE_SMS`, or `BIND_ACCESSIBILITY_SERVICE`.
2. **Never instruct users to bypass OS security:** Brimdrop never tells users to run `adb shell appops set ... RECEIVE_SENSITIVE_NOTIFICATIONS allow` or disable Android Enhanced Notifications.
3. **Defense-in-depth on-device OTP drop:**
   - **Layer 1 (Android OS):** Respects Android 15 OS redaction unconditionally.
   - **Layer 2 (Kotlin `BrimdropNotificationListener`):** Inspects `StatusBarNotification` flags/metadata (`Notification.CATEGORY_MESSAGE` / redacted text `"Sensitive notification content hidden"` / OTP heuristics like 4–8 digit verification code patterns paired with OTP keywords such as `verification code`, `one-time`, `OTP`, `2FA`, `passcode`, `do not share`) and **drops the event before FFI handoff**.
   - **Layer 3 (Rust `brimdrop-core` `send_notification`):** Enforces a hard policy guard rejecting any frame with `is_sensitive_otp == true` so OTP content can never cross the wire even if a caller misclassifies it.
4. **User transparency:** In-app notification permission onboarding explicitly states: *"For your security, Brimdrop never forwards SMS/2FA one-time passcodes (OTPs) and respects Android's sensitive notification protection."*

### 3.2 Play Console / Permission Justification for `BIND_NOTIFICATION_LISTENER_SERVICE`
- **Opt-in only:** Notification access is **disabled by default**; users must explicitly tap *"Enable Notification Mirroring"*, read the in-app disclosure (including the OTP exclusion), and grant access in Android System Settings (`ACTION_NOTIFICATION_LISTENER_SETTINGS`).
- **Per-app & per-route filtering:** Users can toggle notification mirroring per route (e.g. ON over LAN/Tailscale, OFF over Relay) and exclude specific apps locally.
- **Zero retention:** Mirrored notifications are forwarded ephemerally to the paired Mac in memory and never logged or uploaded to any cloud server.

---

## 4. 14-Day Google Play Closed Testing Rollout Schedule

For personal Google Play Developer accounts created on or after **November 13, 2023**, Google Play locks Production publishing until the app completes **at least 14 consecutive days of Closed Testing with at least 12 continuously opted-in testers** (organization accounts with verified D-U-N-S are exempt from the lock, though running the 14-day OEM soak is still required for Brimdrop quality).

### Critical Rule: Start the Clock in Week 2
Do **not** wait until final polish to upload to Closed Testing. Upload the first signed functional `.aab` at the end of **Week 2** so the mandatory 14-day timer runs in parallel with macOS/Android polish and real-device QA.

### Schedule & Milestones

| Window | Milestone | Concrete Actions | Exit Check |
| --- | --- | --- | --- |
| **Week 1 (Days 1–7)** | Tester Recruitment & Group Setup | Create a Google Group (`brimdrop-beta-testers@googlegroups.com`) and recruit **18–20 testers** (safety buffer of +6–8 above the 12-tester floor so accidental opt-outs never break the 14-day streak). Ensure OEM coverage across Pixel, Samsung, Xiaomi/HyperOS, and OnePlus/Realme. | >= 18 confirmed Google Accounts in tester group covering >= 4 OEMs. |
| **Week 2 (Day 10–12)** | Play Console Compliance & First `.aab` | Complete Store Listing, Content Rating, Privacy Policy URL, Data Safety table (Section 1), FGS declarations + 25s physical-device demo video (Section 2), and 16 KB ELF page-size alignment check (`-Wl,-z,max-page-size=16384` on `arm64-v8a` & `x86_64` `libbrimdrop_ffi.so`). Upload signed `.aab` to **Closed Testing** track. | Closed Testing build status = **"Available to testers"** (initial Play review typically 2–5 days). |
| **Week 2 -> Week 3 (Day 14 = T+0)** | **Start 14-Day Continuous Clock** | Distribute Play opt-in URL to all 18–20 testers; verify every tester clicks opt-in **and installs from Play Store** on a physical phone. | Play Console Closed Testing dashboard shows **`>= 12` opted-in testers (target >= 16)**; Day 1 of 14 begins. |
| **Days 15–21 (T+1 to T+7)** | Active Engagement & OEM Soak Push #1 | Prompt testers to pair with their Mac, run daily clipboard/notification sync, execute at least one 200-photo transfer, and report OEM background kills. Ship Closed Testing update `v0.9.1` fixing any OEM battery or UI rough edges (updating the Closed Testing track does **not** reset the 14-day clock). | Zero drop below 12 opted-in testers; active engagement sessions recorded; crash-free rate >= 99%. |
| **Days 22–27 (T+8 to T+13)** | Final Soak & Overnight Harness Sign-Off | Ship Release Candidate `v1.0.0-rc1` to Closed Testing; run 8-hour overnight OEM harness (`scripts/oem-overnight-harness.sh`) on internal Pixel/Samsung/Xiaomi/OnePlus devices; collect written tester feedback for Play's Production Access questionnaire. | All release gates in [device-test-matrix.md](device-test-matrix.md) green; >= 12 continuous testers intact. |
| **Day 28 (T+14)** | Apply for Production Access | Click **Apply for Production Access** in Play Console; submit thorough, honest answers detailing (a) tester recruitment & OEM mix, (b) concrete feedback received, and (c) exact engineering fixes shipped between `v0.9.0` and `v1.0.0-rc1`. | Production Access approved (typically ~48 hours); promote `v1.0.0` `.aab` to Production. |

### Production Release Exit Criteria
- [ ] **14-day continuous streak complete** with `>= 12` opted-in testers and active daily engagement.
- [ ] **16 KB page-size compliance verified** for both `arm64-v8a` and `x86_64` native libraries (`libbrimdrop_ffi.so`) as required for Android 15/16 Play submissions.
- [ ] **Zero Play Console policy warnings** on Data Safety, `connectedDevice`/`dataSync` FGS, or `NotificationListenerService`.
- [ ] **Crash-free sessions >= 99.5%** and **ANR rate < 0.2%** across Closed Testing Vitals.
- [ ] **Overnight 8h OEM survival passed** on Pixel, Samsung, Xiaomi, and OnePlus/Realme with `scripts/oem-overnight-harness.sh`.
