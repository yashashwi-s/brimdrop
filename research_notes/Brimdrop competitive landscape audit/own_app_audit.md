# Brimdrop Own-Product Audit (v1.0.7, commit 7fc3c56): What It Actually Does vs. What It Claims

Scope and method: a read-only audit of `/Users/yashashwisinghania/AndMac` at HEAD `7fc3c56` (2026-12-06). Every source below is a repo-relative path, with a line number where useful, or a commit hash. The one network call was `curl https://brimdrop.vercel.app/`, which returned HTTP 200, 59,337 bytes. It is byte-identical to `landing/index.html` (empty `diff`), so the landing-page claims quoted below are the live claims.

Status labels used throughout:
- **[IMPL+TESTED]**: implemented, and an automated test exercises it.
- **[IMPL, UNTESTED]**: implemented, but no automated test covers it.
- **[CLAIM ONLY / STUB]**: claimed or plumbed, but not functional end to end.
- **[ABSENT]**: not present.

Project age context: the entire product history is 20 commits on `main`, all dated 2026-12-05 and 2026-12-06 (`git log --format=%ad`). Versions v1.0.1 through v1.0.7 shipped within about 11 hours: `32e1f39` was at 23:10 on Dec 5 and `7fc3c56` at 10:26 on Dec 6. No commit has a message body.

---

## 1. Feature inventory as actually implemented

### Takeaway
Brimdrop has a real, unusually broad feature set behind a genuine Rust/iroh QUIC core. That covers bidirectional files, folders and photos, text and image clipboard, notification mirroring with inline reply, ring, media keys, URL handoff, telemetry, a recent-photos strip, Share Sheet and drag-drop. However, several headline behaviours are narrower than advertised:
- Dismiss sync is one-way (Mac to phone only).
- Transfers do not resume automatically; they resume only when the user re-sends.
- "Tailscale" is never used as a data route.
- Phone-to-Mac clipboard is not automatic in the background.
- SMS, calls, screen mirroring and per-app notification filters are absent.

### Cited Findings

**Architecture**
- Rust workspace on `iroh = 1.6.0` (features `portmapper` and `tls-ring`) with `uniffi = 0.33.0`. The crates are `brimdrop-core`, `brimdrop-ffi`, `uniffi-bindgen` and `brimdrop-bench` — [core/Cargo.toml](core/Cargo.toml).
- The FFI facade is a single 6,572-line file exposing `BrimdropEngine` with about 60 exported methods, including:
  - `create_pairing_qr`, `redeem_pairing_uri`, `send_file`, `send_file_fd`, `send_folder`, `send_folder_entries`, `send_photo_batch`;
  - `set_local_clipboard`, `reply_notification`, `dismiss_notification`, `ring_phone`, `open_url`, `send_media_control`;
  - `publish_recent_media`, `request_media_pull`, `set_trusted_auto_accept`, `export_diagnostics_json`, `enter_idle_mode`.
  - Source: [core/crates/brimdrop-ffi/src/lib.rs:3164-5148](core/crates/brimdrop-ffi/src/lib.rs).
- The wire protocol is the ALPN `brimdrop/sync/1`, carrying postcard-encoded `WireFrame` variants, with a max frame of 8 MiB — [core/crates/brimdrop-core/src/protocol.rs:10-160](core/crates/brimdrop-core/src/protocol.rs).

**File transfer: both directions, folders, photos**
- Mac to phone: Send Files… and Send Folder… buttons — [macos/Brimdrop/Views/Popover/ActionRow.swift:90,104](macos/Brimdrop/Views/Popover/ActionRow.swift).
  - Drag-drop onto the popover — [MenuBarPopoverView.swift `.onDrop`](macos/Brimdrop/Views/Popover/MenuBarPopoverView.swift).
  - Drop onto the menu-bar status item — [macos/Brimdrop/Views/StatusItemDropView.swift](macos/Brimdrop/Views/StatusItemDropView.swift).
  - Finder Services menu item "Send to Phone via Brimdrop" — [macos/Brimdrop/Resources/Info.plist `NSServices`](macos/Brimdrop/Resources/Info.plist) and [AppDelegate.swift:380](macos/Brimdrop/AppDelegate.swift).
- Phone to Mac: a multi-document picker, a folder picker (`OpenDocumentTree`) and a Photo Picker (`PickMultipleVisualMedia`) — [android/.../ui/screens/HomeScreen.kt:157,163,178](android/app/src/main/java/com/brimdrop/android/ui/screens/HomeScreen.kt).
  - Android Share Sheet target accepting `SEND` and `SEND_MULTIPLE` for `*/*` — [AndroidManifest.xml `ShareReceiveActivity`](android/app/src/main/AndroidManifest.xml). Added in `e34963c` (v1.0.6).
- Chunking: 256 KiB default chunks, 1 MiB large chunks and a 4 MiB maximum. Folders are capped at 2,000 files and 16 levels of depth, with path-traversal blocking — [core/crates/brimdrop-core/src/transfer.rs:14-18,318,676](core/crates/brimdrop-core/src/transfer.rs). **[IMPL+TESTED]** by `folder_transfer_preserves_directory_tree_and_blocks_path_traversal` (transfer.rs:1263) and by FFI `send_folder_entries_unix_fd_and_hybrid_preserves_nested_paths...` (lib.rs:6365).
- There is no explicit per-file size cap in core (only the chunk and frame caps) — transfer.rs. Files are SHA-256 hashed and verified per chunk and per file — [transfer.rs:1102](core/crates/brimdrop-core/src/transfer.rs) (test `chunked_transfer_rejects_corrupt_chunk_and_resumes_cleanly_with_sha256`).
- The 4-stripe parallel `pread` send path is **[IMPL+TESTED]** — lib.rs test `four_stripe_pread_send_file_fd_large_file_sha256_verified` (lib.rs:6169) and transfer.rs:1304.

**Resume and dedup**
- Resume uses content-addressed checkpoint files, `<transfer_id>.checkpoint.json`, which persist across app restart — [transfer.rs:189-273,330,806](core/crates/brimdrop-core/src/transfer.rs). An identical file already received completes as a "0-byte" dedup — transfer.rs:1191 test `deterministic_resume_across_fresh_sender_and_instant_dedup_skip`. **[IMPL+TESTED]** in core.
- **Resume is not automatic.** `send_file_impl` has no retry or reconnect loop. On interruption it emits "Transfer paused — checkpoint retained for instant resume" — [lib.rs:1474-1856, message at ~1814](core/crates/brimdrop-ffi/src/lib.rs).
  - Neither app has retry or resume UI or logic. A grep for `retry|resend|resume` finds nothing relevant in `macos/Brimdrop/Views/Popover/TransferRow.swift` or the Android HomeScreen.
  - Resume therefore happens only if the user manually re-sends the same file.

**Speed**
- All published numbers are single-host macOS loopback (Apple M2):
  - 46.63 MB/s for 128 MiB, 40.14 MB/s for the 200-photo batch, 42.64 MB/s for 1 GiB resume — [docs/benchmarks.md:15-19](docs/benchmarks.md);
  - the landing self-test shows 63.7, 67.25 and 58.70 MB/s — [landing/index.html, "Local Engine Self-Test" block](landing/index.html).
- The real-device Mac↔Android Wi-Fi and 5G→Wi-Fi benchmark rows are labelled **"In progress"** on the live site — [landing/index.html](landing/index.html). The docs list "Real 5 GHz Wi-Fi LAN throughput between a physical Mac and physical Android phone" as not yet measured — [docs/benchmarks.md:65-67,77](docs/benchmarks.md).

**Clipboard sync**
- Payloads are text and images (PNG/JPEG), capped at 1 MiB text and 4 MiB decoded image — [protocol.rs:200-203](core/crates/brimdrop-core/src/protocol.rs). The Mac re-encodes images down to a 3 MiB target via JPEG quality steps — [macos/Brimdrop/Services/ClipboardWatcher.swift:23,74-99](macos/Brimdrop/Services/ClipboardWatcher.swift).
- Mac side: polls `NSPasteboard.changeCount` every 0.75 s — [ClipboardWatcher.swift:348](macos/Brimdrop/Services/ClipboardWatcher.swift).
  - Auto-sync defaults to ON — [macos/Brimdrop/Bridge/CoreBridge.swift:276-281](macos/Brimdrop/Bridge/CoreBridge.swift).
  - It skips `org.nspasteboard.ConcealedType`, `TransientType` and `AutoGeneratedType`, which are what password managers set — [ClipboardWatcher.swift:173-177](macos/Brimdrop/Services/ClipboardWatcher.swift).
- Echo prevention: newer-wins reconciliation using `ClipboardSync { updated_at_ms, origin_device_id, sha256_hex }` — [protocol.rs:146-156](core/crates/brimdrop-core/src/protocol.rs) and lib.rs `clip_is_newer` (lib.rs:344). **[IMPL+TESTED]**: FFI test `two_engines_clipboard_echo_newer_wins_and_reconnect_reconcile` (lib.rs:5801), plus 9 Mac `ClipboardWatcherTests`.
- Android 10+ background-read restriction:
  - Phone→Mac auto-sync only fires while `MainActivity` is in the foreground, via an `OnPrimaryClipChangedListener` registered in MainActivity — [android/.../MainActivity.kt:61-62,97,108](android/app/src/main/java/com/brimdrop/android/MainActivity.kt).
  - Otherwise the user must use the transparent `ClipboardSyncActivity` (which grabs focus to read the clip) via a Quick Settings tile, or use Share → Brimdrop — [service/ClipboardSyncActivity.kt:18-27](android/app/src/main/java/com/brimdrop/android/service/ClipboardSyncActivity.kt) and [service/ClipboardQuickSettingsTile.kt](android/app/src/main/java/com/brimdrop/android/service/ClipboardQuickSettingsTile.kt).
  - The app's own copy admits this: "Mac → phone syncs text and photos automatically. Phone → Mac syncs on open, Quick Settings, or Share → Brimdrop." — SettingsScreen.kt subtitle.
  - Mac→phone writes work in the background, with an OEM `SecurityException` fallback — [service/ClipboardSyncHelper.kt:167-188,244](android/app/src/main/java/com/brimdrop/android/service/ClipboardSyncHelper.kt).
- Photo/image clipboard sync was rewritten in v1.0.7. The `7fc3c56` stat shows +325 lines in ClipboardSyncHelper.kt and +418 in ClipboardWatcher.swift; version.json notes "bidirectional photo/image clipboard sync" — [landing/android/version.json](landing/android/version.json).
- History: the Mac keeps per-device clipboard history (`clipboard_history`, lib.rs:4450). README says "10-item history" — README.md:18.

**Notification mirroring (phone → Mac only)**
- The `NotificationListenerService` forwards title and body text. It skips ongoing notifications and group summaries, and it is gated by the user toggle and the active route's `notifications` scope — [service/BrimdropNotificationListener.kt `onNotificationPosted`](android/app/src/main/java/com/brimdrop/android/service/BrimdropNotificationListener.kt).
  - No app icons, images or action buttons are forwarded; the wire frame has only `id, app_name, title, body, timestamp, is_sensitive_otp` — [protocol.rs:43-50](core/crates/brimdrop-core/src/protocol.rs).
- Inline reply: the first `RemoteInput` action is cached and fired from the Mac — `performInlineReply` in BrimdropNotificationListener.kt. **[IMPL, UNTESTED]** on Android: no listener tests exist, and the FFI round-trip of notification IDs is tested in lib.rs:5760.
  - Reply is available only inside the popover. Native macOS banners are posted without a reply action: `deliverLocalUserNotification` sets only title, subtitle and body, and the only registered category is file-offer Accept/Decline — [CoreBridge.swift:2697-2735](macos/Brimdrop/Bridge/CoreBridge.swift).
- Dismiss sync is **one-way**, Mac→phone:
  - The phone handles a Mac-initiated dismiss with `cancelNotification` (`dismissMirroredNotification`).
  - The phone's `onNotificationRemoved` only clears local caches and never sends a dismiss to the Mac.
  - Android code never calls `dismissNotification` outside the generated binding (grep of `android/app/src/main/java`).
  - So "bi-directional dismiss sync" (README.md:16; landing "dismiss alerts on both devices at once") is **[CLAIM ONLY]** for the phone→Mac direction.
- OTP and sensitive-content drop:
  - Rust `enforce_otp_policy` — [protocol.rs ~L395](core/crates/brimdrop-core/src/protocol.rs) — **[IMPL+TESTED]** by `otp_guard_blocks_sensitive_notifications`.
  - Kotlin `OtpFilter` uses English-only phrase lists plus a 4–8-digit regex — [service/OtpFilter.kt:43-96](android/app/src/main/java/com/brimdrop/android/service/OtpFilter.kt) — **[IMPL+TESTED]** with 5 tests in OtpFilterTest.kt.
  - Users cannot opt in to OTP forwarding.
- Per-app allow/block filtering is **[ABSENT]**; a grep for `blocklist|allowlist|excludedApps|mutedApps` in the Android sources returns nothing. Mirroring is all apps or nothing.
- Mac→phone notification mirroring is **[ABSENT]**: there is no frame or UI for it.
- Default: auto-enabled if notification access is already granted — [CoreRepository.kt:456-462](android/app/src/main/java/com/brimdrop/android/bridge/CoreRepository.kt).

**Find My Phone (ring)**
- Plays the default alarm ringtone with `USAGE_ALARM` attributes and looping, clamped to 1–120 s. Stop works from the Mac or the phone, and the state is reported back via `RingState` — [service/PhoneActionsExecutor.kt:81-125](android/app/src/main/java/com/brimdrop/android/service/PhoneActionsExecutor.kt) and [protocol.rs:139-143](core/crates/brimdrop-core/src/protocol.rs).
- It does **not** raise alarm volume. If the user's alarm volume is 0 it will be silent, so "alarm-volume ring override" (README.md:19) is partially true at best.
- **[IMPL+TESTED]** at the FFI level (`two_engines_ring_state_and_notification_id_roundtrip`, lib.rs:5760).

**Media remote, URL handoff, telemetry, recent photos**
- Media remote: Play/Pause, Next, Previous, Vol+/−, Mute via `AudioManager.dispatchMediaKeyEvent` and `adjustStreamVolume` — [PhoneActionsExecutor.kt:143-171](android/app/src/main/java/com/brimdrop/android/service/PhoneActionsExecutor.kt). It reaches the Mac UI through the footer "Phone Media" menu — [PopoverFooter.swift](macos/Brimdrop/Views/Popover/PopoverFooter.swift).
  - There is no now-playing metadata or artwork, and media control is one-way.
- URL handoff (Mac→phone): only http/https, no credentials, at most 4,096 bytes — [protocol.rs validate_open_url](core/crates/brimdrop-core/src/protocol.rs). **[IMPL+TESTED]** (`open_url_strict_scheme_allowlist`).
- Telemetry (phone→Mac): battery %, charging state, network type and free storage — [protocol.rs:70-76](core/crates/brimdrop-core/src/protocol.rs) and [PhoneActionsExecutor.kt:178-185](android/app/src/main/java/com/brimdrop/android/service/PhoneActionsExecutor.kt).
- Recent photos strip: up to 12 photos, 160 px thumbnails of at most 32 KB, published only when the gallery fingerprint changes. Full-resolution pull goes through `MediaPullRequest` — [transfer/RecentMediaScanner.kt:47-49,151-162](android/app/src/main/java/com/brimdrop/android/transfer/RecentMediaScanner.kt). **[IMPL+TESTED]** (3 RecentMediaScannerTest).

**Pairing, sessions and devices**
- QR or URI `brimdrop://pair?...` carries the node ID, a 32-byte one-time token, an expiry (default 300 s, clamped 10–900 s), LAN hints and the Mac's home relay URL — [core/crates/brimdrop-core/src/pairing.rs:16-25,100-131](core/crates/brimdrop-core/src/pairing.rs). The home relay URL in the QR was added in `5713061`.
- Android can scan the QR with CameraX + ZXing or paste the link — [ui/screens/onboarding/ScanScreen.kt](android/app/src/main/java/com/brimdrop/android/ui/screens/onboarding/ScanScreen.kt) and app/build.gradle.kts:103-107.
- **[IMPL+TESTED]**: 6 pairing tests (single-use, expiry, concurrent redemption, scope check doesn't burn the token) at pairing.rs:465-610, plus 6 PairingUriParserTest on Android.
- Sessions: 1 h renewable token with a 30-day inactivity window and a revocation epoch — [core/crates/brimdrop-core/src/session.rs:13-25](core/crates/brimdrop-core/src/session.rs). Revoke or forget is available in the UI ("Forget ${deviceName}?", SettingsScreen.kt).

**Route policy**
- Route kinds are `LanDirect`, `TailscaleHttps`, `IrohDirect` and `IrohRelay`. Users can reorder them and set per-route `notifications/clipboard/files` scopes — [core/crates/brimdrop-core/src/route.rs](core/crates/brimdrop-core/src/route.rs) (4 tests) and the Mac [RoutesSettingsView.swift](macos/Brimdrop/Views/RoutesSettingsView.swift) and Android [RoutesScreen.kt](android/app/src/main/java/com/brimdrop/android/ui/screens/RoutesScreen.kt).
- Per-pairing defaults are `RoutePermissions::all()` on every route, including relay — [lib.rs:3747,3897](core/crates/brimdrop-ffi/src/lib.rs). The landing demo's "Relay: Notifications only" is just the demo's default.
- **The Tailscale route never carries data.** `connect_device` skips it, with the comment "Tailscale HTTPS routes are probed over HTTPS/TCP, not raw QUIC dialing" — [lib.rs:3393-3396,3405,3445](core/crates/brimdrop-ffi/src/lib.rs). Nothing on the Mac serves HTTPS for it to reach. Only URL validation and a probe are tested (route.rs:1087). **[CLAIM ONLY / STUB]** as a transport.
- LAN discovery uses Bonjour/NSD `_brimdrop._udp` — [macos/Brimdrop/Bridge/LocalNetworkDiscovery.swift](macos/Brimdrop/Bridge/LocalNetworkDiscovery.swift), [service/LanDiscoveryManager.kt](android/app/src/main/java/com/brimdrop/android/service/LanDiscoveryManager.kt) and Info.plist `NSBonjourServices`.
- Dial timeouts are LAN 1.5 s, iroh direct 8 s and relay 10 s — [lib.rs:3398-3410](core/crates/brimdrop-ffi/src/lib.rs).

**Incoming-file acceptance**
- "Trusted auto-accept" defaults to **ON** (`unwrap_or(true)`) — [lib.rs:1254-1271](core/crates/brimdrop-ffi/src/lib.rs) and [CoreBridge.swift `trustedAutoAccept = true`](macos/Brimdrop/Bridge/CoreBridge.swift).
- When it is off, the Mac shows a native notification with Accept and Decline actions — [CoreBridge.swift:2697-2716](macos/Brimdrop/Bridge/CoreBridge.swift). The offer times out after 60 s — lib.rs:320.
- **[IMPL+TESTED]** (lib.rs:5908 and 6220).

**Updates**
- Android has a manual in-app updater in Settings → About & updates:
  - It fetches `https://brimdrop.vercel.app/android/version.json`, downloads the APK, verifies SHA-256 (verification is skipped if the manifest hash is blank) and launches the system installer through FileProvider — [android/.../update/InAppUpdater.kt:40,~120-135](android/app/src/main/java/com/brimdrop/android/update/InAppUpdater.kt) and SettingsScreen.kt:502-538.
  - It needs `REQUEST_INSTALL_PACKAGES`. **[IMPL, UNTESTED]**.
- There is no Mac updater (no Sparkle). The plan relies on the App Store.

**Other**
- Diagnostics export (opt-in, said to contain zero PII) — `export_diagnostics_json` (lib.rs:4712).
- Low-power idle 2 minutes after screen-off — [BrimdropForegroundService.kt:52-55,665-677](android/app/src/main/java/com/brimdrop/android/service/BrimdropForegroundService.kt).
- WorkManager watchdog — [service/ServiceWatchdogWorker.kt](android/app/src/main/java/com/brimdrop/android/service/ServiceWatchdogWorker.kt).
- Boot and package-replaced restart — [service/BootReceiver.kt](android/app/src/main/java/com/brimdrop/android/service/BootReceiver.kt).
- OEM battery-settings deep links for Samsung, Xiaomi, OnePlus and Pixel — [util/OemBatteryAdvisor.kt](android/app/src/main/java/com/brimdrop/android/util/OemBatteryAdvisor.kt) (5 tests).
- **[ABSENT]**:
  - SMS read/send and an SMS bridge: the manifest has no SMS permissions, and the support page and landing page advertise this as a privacy feature.
  - Call notifications, answering or dialing.
  - Contacts.
  - Screen mirroring or remote control.
  - Phone filesystem browsing.
  - Mac→phone notification mirroring.
  - Per-app notification filters.
  - Launch-at-login: a grep for `SMAppService|LaunchAtLogin` in `macos/Brimdrop` finds nothing.
  - Windows, Linux and iOS clients.
  - A 32-bit ARM (`armeabi-v7a`) build: `abiFilters` is only `arm64-v8a` and `x86_64` — [android/app/build.gradle.kts:23](android/app/build.gradle.kts).

### Inferences
- The core primitives (pairing, replay window, chunked SHA-256 transfer and resume, striping, clipboard reconciliation) are the most mature and best-tested part of the product. Platform integrations are mostly untested: notification listener, FGS, updater, clipboard helper and exporter.
- Compared with KDE Connect, Brimdrop lacks SMS, run-commands, remote input, filesystem browse and per-app filtering. Compared with Phone Link, it lacks calls, SMS and screen/app mirroring. Its differentiation is off-LAN P2P plus macOS-native polish, not feature count.
- "Resumable" is accurate at the protocol level, but the user experience is "re-send the same file". A user whose Wi-Fi blips mid-transfer sees a failed or paused transfer, not an automatic continuation.

### Gaps
- Whether the phone-side dismiss → Mac removal happens through some other path, such as the Mac pruning on its own. Nothing was found by grep; real-device behaviour was not verified.
- Actual throughput between a physical Mac and phone over Wi-Fi: unmeasured even by the project.
- Whether Android 11+ package visibility limits `resolveAppLabel()`, so that package names show instead of app names. No `<queries>` or `QUERY_ALL_PACKAGES` appears in [AndroidManifest.xml](android/app/src/main/AndroidManifest.xml). The real behaviour for notification-listener apps was not verified.

---

## 2. Landing-page claims vs. code; pricing and business model

### Takeaway
The live landing page (identical to `landing/index.html`) sells a paid Mac App Store product ($19.99/yr after a 7-day trial, or $39.99 lifetime) that cannot currently be obtained: the "Download on the Mac App Store" badge links to the `#install` anchor and the page says "listing pending". Several claims exceed the code:
- a self-hosted relay that the apps do not use;
- Tailscale failover that never carries data;
- "automatic resume";
- "both devices" dismiss;
- an open-source repo with no LICENSE file.

The competitor table also has a broken row. No paywall gating exists in code, so even after launch nothing stops use after the trial.

### Cited Findings

**Pricing**
- JSON-LD offers "Annual (after 7-day free trial)" at 19.99 USD and "Lifetime Unlock" at 39.99 USD, with Android `isAccessibleForFree: true` — [landing/index.html JSON-LD](landing/index.html). Hero copy: "7-day free trial $19.99/yr or $39.99 one-time". The FAQ says "The Android companion is free with no ads."
- The StoreKit config defines `com.brimdrop.pro.annual` (P1Y, $19.99, introductory P1W free) and `com.brimdrop.pro.lifetime` (NonConsumable, $39.99), with a placeholder team ID `BRIMDROP00` — [macos/Brimdrop/Resources/Products.storekit](macos/Brimdrop/Resources/Products.storekit).
- Product descriptions promise Pro gating of "unlimited transfers, custom route priorities, and multi-device pairing" (Products.storekit). **No such gating exists**:
  - `isProUnlocked` is read only by `PopoverFooter.swift:11` (shows "Upgrade to Pro"), `SettingsView.swift:75` (badge) and `PaywallView.swift`.
  - No feature checks the entitlement (grep of `macos/Brimdrop`).
  - Entitlement logic itself is **[IMPL+TESTED]** (2 StoreManagerTests) — [macos/Brimdrop/Services/StoreManager.swift](macos/Brimdrop/Services/StoreManager.swift).

**Availability of the Mac app**
- The Mac App Store CTA is `<a id="mac-appstore-cta" ... href="#install">` — landing/index.html:266.
- The install section reads "Mac App Store listing pending" — landing/index.html:811.
- No DMG, ZIP or TestFlight link exists anywhere in `landing/` (grep).
- The Mac project is ad-hoc signed (`CODE_SIGN_IDENTITY: "-"`, `DEVELOPMENT_TEAM: ""`) — [macos/project.yml:63-88](macos/project.yml).
- The README checklist "Apple Developer Signing & Mac App Store Submission" is unchecked — README.md, "Remaining Manual ... Checklist".

**Relay claim vs. reality**
- Landing FAQ: "relay.brimdrop.app forwards opaque encrypted packets." The privacy policy names `relay.brimdrop.app` as the fallback relay — [landing/privacy/index.html](landing/privacy/index.html). README: "self-hosted iroh-relay v1.6.0 (~$2–$6/month total for thousands of users)."
- Code: both apps start the engine with **no relay URLs**:
  - Mac: `bridge.start(localOnly: false)` → `engine.start()` — [macos/Brimdrop/AppDelegate.swift:51](macos/Brimdrop/AppDelegate.swift) and [CoreBridge.swift:336-344](macos/Brimdrop/Bridge/CoreBridge.swift).
  - Android: `app.repository.startEngine()` → `client.start()` — [BrimdropForegroundService.kt:563](android/app/src/main/java/com/brimdrop/android/service/BrimdropForegroundService.kt) and [CoreRepository.kt:344-353](android/app/src/main/java/com/brimdrop/android/bridge/CoreRepository.kt).
  - `start()` calls `start_with_options(vec![], false)`, giving `TransportConfig::production(dir, None)`, giving `TransportRelayMode::Default` with `enable_n0_discovery: true` — [lib.rs:3256-3285](core/crates/brimdrop-ffi/src/lib.rs) and [transport.rs:126-140,186-224](core/crates/brimdrop-core/src/transport.rs).
  - That path uses iroh's `RelayMode::Default` and the `presets::N0` / `PkarrPublisher::n0_dns()` address lookup.
- `relay.brimdrop.app` appears in app code only:
  - in the Android **Demo** client (BrimdropEngineClient.kt:459);
  - as a display fallback string (BrimdropEngineClient.kt:657);
  - in DemoModeService.swift:110.
- The relay deployment files exist ([relay/fly.toml](relay/fly.toml), [relay/docker-compose.yml](relay/docker-compose.yml)). The README checklist item "Live Self-Hosted iroh-relay ... Deploy ... to a real VPS or Fly.io" is unchecked.

**Tailscale**
- Landing: "4 routes — Automatic failover across Same Wi-Fi, Tailscale, Direct Internet QUIC, and encrypted Relay." Code skips Tailscale when dialing — [lib.rs:3393-3396](core/crates/brimdrop-ffi/src/lib.rs). See Section 1.

**Resume**
- Landing: "resume automatically after interruptions"; FAQ: "automatic resume after interruptions." Code has no automatic retry — see Section 1.

**Dismiss**
- Landing: "dismiss alerts on both devices at once." The hero mock says "Dismissed on Mac & Pixel." Code is one-way — see Section 1. Dismissing from the Mac does reach the phone, so the mock's specific flow (Mac→Pixel) is accurate. The reverse is not.

**"Open source"**
- Landing comparison: "Yes — Open Rust core · per-route". FAQ: "APK is built from the public GitHub repository"; llms.txt also says "Open-source repository" — [landing/llms.txt:13](landing/llms.txt). The remote is `https://github.com/yashashwi-s/brimdrop.git` (`git remote -v`).
- There is **no LICENSE file** in the repo (`git ls-files | grep -i licen` is empty). Only `license = "MIT OR Apache-2.0"` appears in [core/Cargo.toml](core/Cargo.toml). Info.plist says "Copyright © 2026 Brimdrop. All rights reserved."

**Entitlement count inconsistency**
- Landing and FAQ say "5 minimal entitlements". The entitlements file indeed has 5, including `files.bookmarks.app-scope`, added in `2d675fa` — [macos/Brimdrop/Resources/Brimdrop.entitlements](macos/Brimdrop/Resources/Brimdrop.entitlements).
- The README and docs/benchmarks.md:60 still say "only 4 minimal ... entitlements".

**Broken competitor table**
- The comparison header has 9 product columns (Brimdrop, AndroMeld, AirSync, LinkMyMac, EasyJoin, Synqed, LocalSend, Blip, KDE Connect). The "One-time or free option" row has only **7** cells (cell-count script over landing/index.html:677-684).
- As a result:
  - AndroMeld, AirSync and LinkMyMac are all labelled "Free open source";
  - Synqed's column shows "Partial — Proprietary relay";
  - LocalSend's column shows "Partial — Microsoft cloud tied", which is apparently a leftover Phone Link cell;
  - Blip and KDE Connect cells are missing.
- The table footnote still claims "Verified against primary vendor documentation."

**Benchmarks presentation**
- `ffa0252` removed loopback numbers from the hero and removed the simulated-TCP comparison. The live page now labels loopback as "Single-host protocol ceiling · NOT Wi-Fi/5G" and real-device rows as "In progress" — [landing/index.html](landing/index.html) and [docs/benchmarks.md:76-80](docs/benchmarks.md).
- README.md:23 and docs/spike-report.md:24,52,116 still cite "52.4× faster median" QUIC vs. TCP notification latency. In that same run:
  - QUIC p95/p99 were 48.13 ms / 309.94 ms vs. TCP 21.45 ms / 22.20 ms;
  - QUIC bulk was 31.01 MB/s vs. TCP 48.48 MB/s — [docs/benchmarks.md:19](docs/benchmarks.md).
  - spike-report labels the figure `quic_p99_speedup_x: 52.42` although it is a p50 ratio.
- The landing "31.4 ms p99 notification latency under active 64 MiB load" comes from a later loopback run.

**Version labels**
- Landing hero: "Brimdrop for Mac · v1.0"; JSON-LD `softwareVersion: "1.0.0"`; Mac `CFBundleShortVersionString` 1.0.0 — [Info.plist](macos/Brimdrop/Resources/Info.plist).
- Android is 1.0.7 / versionCode 8 — [android/app/build.gradle.kts:15-16](android/app/build.gradle.kts).

**Domain**
- All canonical URLs, the sitemap, the Mac app's Android-download QR (`https://brimdrop.app/android`, [QRCodeGenerator.swift:9](macos/Brimdrop/Services/QRCodeGenerator.swift)) and the paywall privacy link use `brimdrop.app`.
- The updater manifest and the APK URL use `brimdrop.vercel.app` — [landing/android/version.json](landing/android/version.json) and [InAppUpdater.kt:40](android/app/src/main/java/com/brimdrop/android/update/InAppUpdater.kt).

### Inferences
- The live site sells a product that cannot be bought or downloaded. For a visitor comparing against free alternatives, only the Android APK is obtainable, and it is useless without the Mac app.
- If the apps ship as-is, the privacy policy is inaccurate. Relay traffic and pkarr/DNS address publishing would go to number0's public iroh infrastructure (`RelayMode::Default`, `n0_dns`), not `relay.brimdrop.app`. number0 is not disclosed as a third party in [landing/privacy/index.html](landing/privacy/index.html).
  - This is based on iroh API semantics: `RelayMode::Default` is n0's default relay map. That mapping is standard iroh behaviour, but it was not verified at runtime here.
- Because the trial and subscription gate nothing, the business model is currently unenforced. Monetisation would rely on goodwill unless gating is added.
- The broken comparison row is a credibility risk, because the table claims vendor-verified accuracy.

### Gaps
- Whether `brimdrop.app` resolves and is owned. Only one curl, to `brimdrop.vercel.app`, was allowed. The Mac's "Get Android APK" QR depends on it.
- Whether the GitHub repo `yashashwi-s/brimdrop` is public. Not checked, to stay within the network constraint.
- Whether `relay.brimdrop.app` is live (and, if so, its hosting cost). Not checked. The code doesn't use it either way.

---

## 3. Engineering quality: tests, architecture, security, reliability, store readiness

### Takeaway
The engineering core is solid for a two-day-old project:
- Rust iroh QUIC with TLS 1.3 and Ed25519 node identity;
- session tokens bound to the authenticated peer node ID;
- a replay window, SHA-256 verified chunks, path-traversal guards and URL allowlisting;
- about 115 automated tests.

Weaknesses:
- the envelope MAC is a homemade keyed SHA-256, not HMAC;
- secrets are stored as plaintext files;
- platform glue is untested, with no instrumented Android tests and no UI tests;
- stated test counts are stale;
- Play Store readiness has real policy blockers (`REQUEST_INSTALL_PACKAGES`, `READ_MEDIA_IMAGES`, a persistent `connectedDevice` FGS justification);
- App Store review would hit a Demo Mode that is unreachable from the UI.

### Cited Findings

**Test inventory (counted from source at HEAD)**
- Rust: 25 `brimdrop-core` tests (protocol 3, pairing 6, session 3, route 4, transport 3, transfer 6) and 11 `brimdrop-ffi` tests, **36 total**. Several FFI tests spin up two live iroh engines: pair, sync, transfer, clipboard reconcile, decline/accept, interrupt, folder — [lib.rs:5262-6365](core/crates/brimdrop-ffi/src/lib.rs).
- macOS XCTest: **36** `func test`. CoreBridgeIntegrationTests 15, ClipboardWatcherTests 9, DemoModeServiceTests 6, QRCodeGeneratorTests 4, StoreManagerTests 2 — [macos/BrimdropTests/](macos/BrimdropTests).
- Android JVM unit tests: **43** `@Test` across 10 files (V2TransferAndShareTest 8, PairingUriParserTest 6, OtpFilterTest 5, OemBatteryAdvisorTest 5, DemoModeRepositoryTest 5, ClipboardPrivacyGuardTest 4, RoutePolicyViewModelTest 3, RecentMediaScannerTest 3, LanDiscoveryManagerTest 2, PhoneActionsExecutorTest 2) — [android/app/src/test/](android/app/src/test/java/com/brimdrop/android). There is **no `androidTest`** directory, so no instrumented or device tests.
- Stale documentation: README claims "79/79" = 13 landing + 21 Rust + 18 XCTest + 27 Android (README.md Stage 3 scorecard, dated 2026-12-05). The actual counts are now 36/36/43.
- Untested platform code (no test files reference it):
  - `BrimdropNotificationListener`, `BrimdropForegroundService` (1,053 lines), `ClipboardSyncHelper` (486), `ClipboardSyncActivity`, `InAppUpdater`, `ReceivedFileExporter`, `FileTransferManager` beyond V2 tests, and all Compose UI;
  - all SwiftUI views.
- Real-device testing:
  - The OEM soak harness exists ([scripts/oem-overnight-harness.sh](scripts/oem-overnight-harness.sh)), but the physical OEM matrix, the 4-network NAT matrix and the 8-hour Doze soak are all unchecked — README.md checklist and [docs/benchmarks.md:65-67](docs/benchmarks.md).
  - The v1.0.1–v1.0.4 commit messages show device crashes found after shipping: "fix Photo Picker & FGS crashes" (`ce9a939`), "Fix Android iroh JNI DNS context" (`32e1f39`), "Fix Android package parse error" (`ea2e370`).
- TODO/FIXME/`unimplemented!`/`todo!` in Rust: **none** (grep of `brimdrop-core/src` and `brimdrop-ffi/src`).

**Architecture**
- Rust core, UniFFI-generated Swift and Kotlin bindings. Mac statically links `libbrimdrop_ffi.a`; Android loads `libbrimdrop_ffi.so` via JNA 5.17 — [android/app/build.gradle.kts:78](android/app/build.gradle.kts) and README.
- Events are surfaced by polling (`poll_events` / `wait_for_events`), not callbacks — [lib.rs:5040-5075](core/crates/brimdrop-ffi/src/lib.rs). The Mac runs a polling task in `startEventPolling` — [CoreBridge.swift:2639](macos/Brimdrop/Bridge/CoreBridge.swift).
- Code concentration: `brimdrop-ffi/src/lib.rs` (6,572 lines), `CoreBridge.swift` (2,826), `CoreRepository.kt` (1,821), `BrimdropEngineClient.kt` (1,436) and `transport.rs` (2,234) — `wc -l`. Much business logic lives in the FFI layer rather than core.
- Persistence is plain JSON files in the app data dir: `sessions.json`, `routes.json`, `clipboard_meta.json`, `device_prefs.json`, and `node.key` (raw 32-byte Ed25519 secret) — [lib.rs:3182-3185,1042,1074](core/crates/brimdrop-ffi/src/lib.rs) and [transport.rs:146-160](core/crates/brimdrop-core/src/transport.rs). No Keychain or Android Keystore is used.

**Security model**
- Transport: iroh QUIC (TLS 1.3, `tls-ring`) with endpoint identity = Ed25519 node key — [transport.rs:82,147-183](core/crates/brimdrop-core/src/transport.rs).
- Incoming `SessionAuth` is verified against the TLS-authenticated `conn.remote_id()` (`verify_session_auth(&remote_clone, session_token)`) plus the envelope MAC — [lib.rs:2133,2671-2690](core/crates/brimdrop-ffi/src/lib.rs). So a stolen session token alone is insufficient without the peer's node key.
- Envelope MAC = `SHA256("brimdrop-envelope-mac-v1" || session_token || version || device_id || seq || nonce || ts || frame)`. This is a prefix-keyed hash, not HMAC — [protocol.rs `compute_mac`](core/crates/brimdrop-core/src/protocol.rs).
- Replay protection: a 128-entry sliding sequence window, a 512-entry nonce cache and ±300 s timestamp skew — [session.rs:11-25,151-195](core/crates/brimdrop-core/src/session.rs). **[IMPL+TESTED]** (`replay_window_rejects_duplicates_old_seqs_reused_nonces_and_skew`).
- Pairing: 32-byte random single-use token, TTL 10–900 s, constant-time compare — [pairing.rs:16-25,42](core/crates/brimdrop-core/src/pairing.rs).
  - Pair frames are unauthenticated bootstrap envelopes (MAC zeroed) — [protocol.rs `unauthenticated`](core/crates/brimdrop-core/src/protocol.rs).
  - Confirmation is explicit: "Security invariant: prefill confirmation screen for explicit user tap — never auto-redeem!" — [MainActivity.kt:71](android/app/src/main/java/com/brimdrop/android/MainActivity.kt).
- Relay trust: payloads stay inside end-to-end QUIC/TLS, so the relay sees ciphertext plus node IDs and IPs. With `RelayMode::Default` that relay is n0's (Section 2).
- The updater trusts `version.json` and the APK from the same Vercel origin. The SHA-256 adds integrity against transport corruption, not against origin compromise. Android's same-signature upgrade rule is the real protection — [InAppUpdater.kt](android/app/src/main/java/com/brimdrop/android/update/InAppUpdater.kt).
- Release signing is not configured in Gradle: there is no `signingConfig` in [android/app/build.gradle.kts](android/app/build.gradle.kts). The APK is signed out-of-band (`ea2e370` "signing cleanly"), and the signed 28.8 MB APK is committed into git at `landing/downloads/brimdrop-android.apk` and re-committed every release (git stat of `7fc3c56` and `e34963c`).
- Auto-accept of incoming files defaults to ON (lib.rs:1271). That is fine between paired devices, but it means any paired device can write files without a prompt.

**Android background survival**
- A single `BrimdropForegroundService` with `foregroundServiceType="connectedDevice|dataSync"` — [AndroidManifest.xml](android/app/src/main/AndroidManifest.xml).
  - It is promoted as `connectedDevice` only when idle, and adds `dataSync` during transfers — [BrimdropForegroundService.kt:803-815](android/app/src/main/java/com/brimdrop/android/service/BrimdropForegroundService.kt).
  - It handles Android 15's `onTimeout` for dataSync — BrimdropForegroundService.kt:515-530 — and returns `START_STICKY` (line 512).
- Also present: a battery-optimisation exemption request (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), OEM deep links, the WorkManager watchdog and a boot receiver. **[IMPL, mostly UNTESTED]**: only OemBatteryAdvisor has tests.
- `docs/store-readiness/play-data-safety.md:55` describes a separate `BrimdropTransferService` for dataSync. **No such service exists** in the manifest. The docs are out of sync with the code.

**Play Store readiness (permissions in [AndroidManifest.xml](android/app/src/main/AndroidManifest.xml))**
- `REQUEST_INSTALL_PACKAGES`: a Play-restricted permission, used only for the self-updater.
- `READ_MEDIA_IMAGES`: subject to Play's photo/video permission policy; used for the recent-photos strip.
- `BIND_NOTIFICATION_LISTENER_SERVICE`; `CAMERA` (QR); `POST_NOTIFICATIONS`; `RECEIVE_BOOT_COMPLETED`; `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; `FOREGROUND_SERVICE_CONNECTED_DEVICE` and `FOREGROUND_SERVICE_DATA_SYNC`.
- No `QUERY_ALL_PACKAGES`, no SMS permissions, no `RECEIVE_SENSITIVE_NOTIFICATIONS`.
- targetSdk/compileSdk 35, minSdk 26 — [build.gradle.kts:9-14](android/app/build.gradle.kts). Native libraries are 16 KB aligned (README step 5).
- Play prerequisites (release keystore/AAB, Data Safety form, FGS demo video, 14-day closed test with ≥12 testers) are all listed as not done — README checklist and [docs/store-readiness/play-data-safety.md](docs/store-readiness/play-data-safety.md).

**Mac App Store readiness**
- Sandbox entitlements are limited to `app-sandbox`, `network.client`, `network.server`, `files.user-selected.read-write` and `files.bookmarks.app-scope` — [Brimdrop.entitlements](macos/Brimdrop/Resources/Brimdrop.entitlements).
- Other relevant settings:
  - Hardened runtime YES ([project.yml:16](macos/project.yml));
  - `LSUIElement` true;
  - a `NSLocalNetworkUsageDescription` is present;
  - `ITSAppUsesNonExemptEncryption = false` — [Info.plist](macos/Brimdrop/Resources/Info.plist). This is arguably questionable for an app whose core function is custom encrypted transport, although it uses standard TLS via rustls/ring.
- The App Review runbook depends on a "**Try Demo Mode**" button on the onboarding card and in Settings → Demo Mode — [docs/store-readiness/app-store-submission.md:49-80](docs/store-readiness/app-store-submission.md).
  - `enableDemoMode()` / `toggleDemoMode()` exist in [CoreBridge.swift:444-462](macos/Brimdrop/Bridge/CoreBridge.swift), but **no view calls them**: a grep for `demo` in `macos/Brimdrop/Views`, `AppDelegate.swift` and `BrimdropApp.swift` returns nothing.
  - Demo Mode was removed from the UI in `f643a30` ("Redesign macOS menu bar, Settings, and Android app without Demo Mode").
  - `DemoModeService` construction sits inside `#if DEBUG` — [CoreBridge.swift:282-284](macos/Brimdrop/Bridge/CoreBridge.swift).
- Signing: ad-hoc only, no team ID (project.yml). The StoreKit file uses a placeholder team ID.

**Protocol compatibility**
- `PROTOCOL_VERSION = 1` with an "append-only" postcard enum: "v1.0.4 append-only extensions (never reorder: postcard discriminants)" — [protocol.rs:11,137](core/crates/brimdrop-core/src/protocol.rs).
- There is no capability negotiation. A peer that is older than the sender will fail to deserialize new variants such as `RingState` and `ClipboardSync`.
- The Mac (1.0.0, eventually App-Store-gated updates) and Android (sideloaded, manually updated) version independently.

### Inferences
- The security design is above average for this category. KDE Connect and LocalSend use TLS with TOFU fingerprints, whereas Brimdrop adds token-based pairing, replay windows and node-ID binding.
- The MAC construction is redundant with QUIC/TLS integrity, so its non-HMAC design is low practical risk. It would still draw criticism in a security review.
- Plaintext secret files inside the sandbox container or app-private storage are typical for this class of app, but weaker than Keychain/Keystore.
- Play submission as-is is likely to face policy friction:
  - `REQUEST_INSTALL_PACKAGES` is permitted only for core functionality such as app stores or file managers, not self-updating.
  - `READ_MEDIA_IMAGES` broad access may be challenged when the Photo Picker could suffice.
  - A permanent `connectedDevice` FGS needs a strong declaration.
- A Play build would likely need a flavor that strips the updater. This is inference based on Play policies; the specific policy texts were not fetched in this audit.
- Mac App Review is at material risk under Guideline 2.1 (reviewers cannot evaluate without an Android phone). The documented Demo Mode path no longer exists in the shipped UI.
- Rapid same-night releases with crash fixes, combined with no device CI, suggest field reliability, especially Android background survival, is unproven.

### Gaps
- Actual line coverage percentages: no coverage tooling or reports were found in the repo.
- Whether `node.key` and `sessions.json` file permissions are restricted (for example, 0600) was not checked beyond the sandbox and app-private locations.
- Whether the committed APK is signed with a persistent, backed-up key: the key's location is not in the repo, and losing it would break updates for all sideload users.

---

## 4. UX audit: onboarding, popover, settings, copy, recent complaints

### Takeaway
The UX is a Mac-first flow with sensible copy:
1. Install the Mac app.
2. Scan the QR code to get the APK.
3. Sideload it.
4. Grant permissions.
5. Scan the pairing QR.

It is a long sideload funnel, though: Play Protect warnings, Samsung Auto Blocker, restricted-settings unlock for notification access on Android 15, and OEM battery settings. The v1.0.6–1.0.7 commits were almost entirely UI rework: monochrome restyle, removing neon "AI slop" accents and fixing layout shift. That points to visual-quality complaints in early builds.

### Cited Findings
- **Mac onboarding**:
  - The unpaired popover shows "Pair your Android phone" / "Open Brimdrop on your phone and scan this QR code." — [macos/Brimdrop/Views/Popover/UnpairedView.swift:13-18](macos/Brimdrop/Views/Popover/UnpairedView.swift).
  - A secondary link, "Don't have the app yet?", shows the APK-download QR ("Scan with your phone's camera to download Brimdrop for Android.") — [PairingQRView.swift:83,117](macos/Brimdrop/Views/PairingQRView.swift).
- **Popover structure** (fixed width 368 pt, max height 620 pt), per [MenuBarPopoverView.swift](macos/Brimdrop/Views/Popover/MenuBarPopoverView.swift) and [BrimdropDesign.swift:79-80](macos/Brimdrop/Views/BrimdropDesign.swift):
  1. Fixed-height device header with ring Stop and Reconnect buttons ("0pt shift on ring / offline").
  2. Incoming file-offer cards.
  3. Action row: Send Files…, Send Folder…, Clipboard and Link.
  4. Transfers from the last 5 minutes.
  5. Recent photos strip.
  6. Notifications.
  7. Footer with "Upgrade to Pro" and a media/controls menu.
  - Toasts float as an overlay that "NEVER pushes popover layout down!" (MenuBarPopoverView.swift overlay comment).
  - Only one active device is shown in the popover (`bridge.activeDevice`).
- **Mac Settings window**: a sidebar with General, Phone, Connection (Advanced) and Brimdrop Pro (paywall), plus a live status footer — [SettingsView.swift:60-95,180-200](macos/Brimdrop/Views/SettingsView.swift).
- **Android onboarding**: Welcome → Setup → Scan → ConfirmPair — [ui/screens/onboarding/](android/app/src/main/java/com/brimdrop/android/ui/screens/onboarding).
  - Setup copy: "Turn these on so notifications, clipboard, and file transfers keep working smoothly in the background."
  - Confirm copy: "Pair this phone with ${deviceName}? You can disconnect it any time in Settings."
- **Android Settings sections**: Paired Mac, Sync & transfers, Show notifications on Mac, Auto-sync clipboard, Accept files automatically, Sync recent photos, Quick clipboard tile, Keep Brimdrop running / Unrestricted battery, OEM battery guide, Advanced connection, and About & updates — [ui/screens/SettingsScreen.kt](android/app/src/main/java/com/brimdrop/android/ui/screens/SettingsScreen.kt) (strings extracted by grep).
- **Sideload friction** documented on the live Android page:
  - "Allow from this source";
  - Samsung Auto Blocker must be switched off;
  - Play Protect "Unrecognized app";
  - Android 15+ "Restricted setting" for notification access requires App info → ⋮ → Allow restricted settings;
  - Xiaomi autostart, OnePlus background activity.
  - Source: [landing/android/index.html](landing/android/index.html).
- **UI churn and complaints in history**:
  - v1.0.7 is titled "monochrome native UI, zero-shift popover & photo clipboard sync" (`7fc3c56`). It touched 39 files (+2,489/−2,140), mostly views: PopoverHeader −372/+…, TransferRow, ActionRow, BrimdropDesign −333/+…, and Android Theme/Home/Settings.
  - version.json notes: "Restrained monochrome UI without neon accents, zero-shift macOS popover layout, and bidirectional photo/image clipboard sync." — [landing/android/version.json](landing/android/version.json).
  - Code comments enshrine the fix: "never loud neon fills" ([BrimdropDesign.swift:29](macos/Brimdrop/Views/BrimdropDesign.swift)), "zero neon/rainbow fills" (BrimdropDesign.swift:213), "Zero vertical layout shift!" ([PopoverHeader.swift:97](macos/Brimdrop/Views/Popover/PopoverHeader.swift)).
  - The verification script audits for "zero purple/magenta AI slop" — [scripts/verify-all.sh:269-283](scripts/verify-all.sh).
  - v1.0.6 (`e34963c`, 61 files, +10,233/−2,337) added "UI craft", the Share Sheet, folders and drag-drop.
  - Earlier: `f643a30` "Redesign macOS menu bar, Settings, and Android app without Demo Mode"; `b6aa014` "De-clutter Brimdrop UI"; `c1871a1` "Elevate Brimdrop website UI via Sol design review".
- **Empty and offline states**:
  - The popover conditionally hides the transfers and photos sections when empty (MenuBarPopoverView.swift).
  - Header shows Reconnect when offline (PopoverHeader.swift:125).
  - Detailed empty-state copy was not exhaustively audited.

### Inferences
- First-run time-to-value is long for Android users: a Mac install (currently impossible), then an APK sideload with multiple OS warnings, then 3–5 permission grants, then pairing. Quick Share and Phone Link have zero sideload steps; LocalSend and KDE Connect are on Play and F-Droid.
- The repeated full-UI rewrites within hours, plus the anti-"slop" lint, suggest the visual design was AI-generated and then corrected after feedback. The UI may still be settling; v1.0.7 is the first monochrome iteration.
- Reply exists only in the popover, not in native macOS notification banners. That is a UX gap against Phone Link-style quick reply from toast notifications.

### Gaps
- No screenshots or a running app were inspected; the audit is from source only. No user feedback channel data (GitHub issues, emails) is in the repo.

---

## 5. Distribution state and relay hosting

### Takeaway
- Android: v1.0.7 is a signed APK sideloaded from the Vercel-hosted site, with an in-app updater; it is not on Google Play.
- Mac: not distributed in any form — no App Store listing, notarized DMG or Developer ID signing.
- Relay: a self-hosted iroh-relay is fully scripted (Fly.io, est. ~$2.19/mo, or VPS) but not wired into the apps; the apps fall back to iroh's default public relays.

### Cited Findings
- **Android APK**:
  - `landing/downloads/brimdrop-android.apk`, 28,785,880 bytes, SHA-256 `b68b5991…7f68`, versionCode 8 / 1.0.7 — [landing/android/version.json](landing/android/version.json) and `ls -la landing/downloads`.
  - The page shows "v1.0.7 · 27.5 MiB · Android 8–16 · Direct download · Zero Play Store account required" — [landing/android/index.html](landing/android/index.html).
  - Served with `Content-Disposition: attachment` — [vercel.json](vercel.json).
  - First hosted in `b6dca1f` ("Host signed Android APK directly on website with SHA-256 checksum").
- **Not on Play**: FAQ "Why is the Android app a direct APK instead of on Google Play right now?" ([landing/index.html](landing/index.html)); README "Google Play Release Signing ... 14-Day Closed Test" is unchecked.
- **Mac**: ad-hoc signing (project.yml:63-88); App Store CTA → `#install`; "Mac App Store listing pending" (landing/index.html:266,811). No notarization step or Developer ID config was found. [macos/scripts/validate-sandbox-archive.sh](macos/scripts/validate-sandbox-archive.sh) validates a local archive only.
- **Website**: a static Vercel deployment of `landing/` — [vercel.json](vercel.json) `outputDirectory: "landing"`. It is live at `brimdrop.vercel.app` (curl 200, content identical to the repo).
- **Relay**:
  - [relay/fly.toml](relay/fly.toml): "Estimated cost: ~$2.19/mo continuous compute (shared-cpu-1x, 256mb RAM) plus $0.02/GB outbound egress", `primary_region = "iad"`, `min_machines_running = 1`.
  - [relay/README.md](relay/README.md) claims "~$2–$6/month regardless of user count" and offers Docker+Caddy or native TLS on a VPS.
  - The apps are not configured to use it (Section 2).

### Inferences
- Today, a prospective user can only obtain half of the product. Any competitive comparison should treat Brimdrop as pre-release or unavailable on macOS.
- The "regardless of user count" relay cost claim is unvalidated: relay egress scales with relayed bytes, and file transfers are allowed over relay by default (`RoutePermissions::all()`).
- Today relay costs fall on number0's public relays, which iroh describes as intended for development and testing at modest scale. That is a scaling and terms risk at launch. This rests on general knowledge of n0's public relay terms; it was not fetched here.

### Gaps
- Whether a Developer ID–notarized Mac build exists outside the repo, for example for beta testers: no evidence was found.
- Actual relay hosting status and bills: not determinable from the repo.

---

## 6. Gaps and weaknesses ranked by severity (for a user choosing Brimdrop vs. free alternatives)

### Takeaway
The biggest problems are availability and honesty, not core technology:
- the Mac app cannot be obtained;
- the Android app is sideload-only;
- several marketing claims (relay, Tailscale, auto-resume, bi-directional dismiss, open source, the competitor table) overstate the code.

After that come feature gaps against free incumbents: no SMS or calls, no per-app filters, manual phone→Mac clipboard and no automatic transfer resume. Last are unproven real-world reliability and store-policy risks.

### Cited Findings (ranked)

**Critical (blocks adoption or misleads)**

1. **The Mac app is not obtainable.** The App Store badge goes to `#install`, the listing is "pending", and builds are ad-hoc signed — landing/index.html:266,811 and macos/project.yml:63-88. The paid half of the product cannot be installed.
2. **Relay claims vs. code.** The privacy policy and FAQ name `relay.brimdrop.app`, but the apps start with no relay URLs and use iroh `RelayMode::Default` plus n0 discovery — AppDelegate.swift:51, CoreRepository.kt:350-351, lib.rs:3256-3285 and transport.rs:133-140,186-224. The privacy disclosure is inaccurate if shipped.
3. **Tailscale route is non-functional as a transport** but is advertised as one of "4 routes ... automatic failover" — lib.rs:3393-3396 and the landing "4 routes" tile.
4. **"Automatic resume" is not automatic.** There is no retry or resume loop, so the user must re-send — lib.rs:1474-1856 (no retry) and the "paused — checkpoint retained" message.
5. **The competitor comparison table is corrupted.** The last row has 7 of 9 cells, mislabelling LocalSend as "Microsoft cloud tied" and others as "Free open source" — landing/index.html:677-684.

**High (feature gaps vs. free alternatives)**

6. **No SMS, calls, contacts, screen mirroring, remote input or filesystem browsing.** The manifest has no such permissions ([AndroidManifest.xml](android/app/src/main/AndroidManifest.xml)), and the landing page markets "0 SMS perms" as a virtue.
7. **Notification dismiss is one-way.** The phone→Mac direction is missing — BrimdropNotificationListener.kt `onNotificationRemoved`, and Android never calls `dismissNotification`.
   - There is no per-app notification filter and no forwarding of app icons or actions.
   - Reply works only in the popover; macOS banners have no reply action — CoreBridge.swift:2697-2735.
8. **Phone→Mac clipboard is manual in the background**, via the QS tile, Share or opening the app (MainActivity.kt:61-108, SettingsScreen copy). This is an OS limit shared by most rivals, but it contradicts "Sync text and screenshots both ways". OTP filtering is English-only, and OTPs can never be forwarded by choice (OtpFilter.kt:43-96).
9. **Android is sideload-only**, with Play Protect, Samsung Auto Blocker and Android 15 restricted-settings hurdles — landing/android/index.html. There is no `armeabi-v7a` build (build.gradle.kts:23).
10. **The business model is unenforced and unclear.** The trial and subscription gate nothing (`isProUnlocked` is only used for badges), yet the StoreKit descriptions promise Pro-only "unlimited transfers / multi-device / custom routes" — Products.storekit, PopoverFooter.swift:11 and SettingsView.swift:75. Paying $19.99/yr is a hard sell against free KDE Connect and LocalSend, and against free Quick Share/Phone Link on Windows.

**Medium (reliability and engineering risk)**

11. **Zero real-device validation**: no Wi-Fi or 5G benchmarks, NAT matrix or overnight OEM soak — landing "In progress" rows and README checklist. Same-night crash-fix releases followed (`ce9a939`, `32e1f39`, `ea2e370`).
12. **No instrumented Android tests or UI tests.** The FGS, notification listener, updater and clipboard helper are untested (android/app/src/test only), and test counts in the README are stale (79 claimed vs. about 115 actual plus landing checks).
13. **Store-policy risk**: `REQUEST_INSTALL_PACKAGES`, `READ_MEDIA_IMAGES` and a persistent `connectedDevice` FGS for Play (AndroidManifest.xml). App Review's Demo Mode path is gone from the UI (app-store-submission.md:49-80 vs. no Views reference and `f643a30`). The docs reference a nonexistent `BrimdropTransferService` (play-data-safety.md:55).
14. **No protocol capability negotiation** across independently updated Mac and Android apps — protocol.rs:11,137.

**Low (polish and hygiene)**

15. A prefix-keyed SHA-256 MAC instead of HMAC (protocol.rs `compute_mac`), and plaintext `node.key` / `sessions.json` (transport.rs:146-160, lib.rs:3182-3185).
16. No LICENSE file despite "open source" claims (`git ls-files`).
17. A 28.8 MB APK is committed to git every release.
18. Inconsistent docs: 4 vs. 5 entitlements; "52.4×" HoL claim in README and spike-report while p95/p99 are worse than TCP (docs/benchmarks.md:19); Mac version 1.0.0 vs. Android 1.0.7.
19. No launch-at-login on the Mac (no `SMAppService`). Auto-accept of incoming files is ON by default (lib.rs:1271).

### Inferences
- Brimdrop's defensible strengths are:
  - native macOS menu-bar UX;
  - account-free off-LAN P2P via iroh (but on n0 relays, not its own);
  - multi-stream QUIC with per-chunk verification and resume primitives;
  - OTP and password-manager-aware privacy defaults;
  - a single app combining files, clipboard, notifications, ring, media and photos.
- Against KDE Connect (free, mature, LAN-only, broader features including SMS) and LocalSend (free, files only, LAN-only, on every store), Brimdrop's credible wedges are off-LAN connectivity and Mac-native polish. Neither is shippable or proven on real devices yet.
- Fastest credibility wins:
  - fix the comparison row;
  - correct the relay, Tailscale, auto-resume and dismiss wording, or implement them;
  - wire `relay.brimdrop.app` into `start_with_options`;
  - restore a reviewer-reachable Demo Mode;
  - publish real-device benchmarks.

### Gaps
- Competitor facts in Brimdrop's own docs (for example, the KDE Connect "macOS unsigned/beta" claim and LocalSend "~15–20 MB/s" in [docs/competitive-audit.md](docs/competitive-audit.md) and [docs/benchmarks.md:48-49](docs/benchmarks.md)) were not verified here. Other researchers should treat them as Brimdrop's internal assertions, not facts.
- There are no user reviews, download counts or analytics. The apps contain no analytics SDKs (grep), so adoption data does not exist in the repo.
