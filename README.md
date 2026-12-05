# Wayspan

**Your Android, native in the Mac menu bar. Direct QUIC sync, zero cloud account, zero monthly server tax.**

Wayspan pairs a native SwiftUI macOS menu-bar app (`com.wayspan.app`) with a free native Kotlin + Jetpack Compose Android companion app (`com.wayspan.android`), sharing a single Rust + `iroh v1.6.0` QUIC transport core via UniFFI `v0.33.0`. It combines the best daily companion features from Windows Phone Link and KDE Connect with Blip/Quick Share-class direct speed and zero per-user relay spend.

---

## Why Wayspan Wins (Mac + Windows Competitive Edge)

See the full primary-source comparison against KDE Connect/Soduto, NearDrop, LocalSend, Blip, AirDroid, Microsoft Phone Link, Google Quick Share (Windows), Intel Unison (discontinued 2025/2026), Motorola Smart Connect, Samsung Flow, and Syncthing in [docs/competitive-audit.md](docs/competitive-audit.md) and [docs/benchmarks.md](docs/benchmarks.md).

- **Native macOS Menu-Bar Experience (App Sandbox Clean):** SwiftUI `MenuBarExtra` linking `libwayspan_ffi.a` statically with only 4 minimal Mac App Store entitlements (`app-sandbox`, `network.client`, `network.server`, `files.user-selected.read-write`), zero private Apple symbols (`fast-apple-datapath` disabled), and zero embedded helper daemons.
- **Best-in-Class Everyday Companion Features:**
  - **Inline Notification Reply & Bi-Directional Dismiss Sync** (native Android `RemoteInput` reply + `cancelNotification` sync; strictly OTP-safe — sensitive OTPs are dropped on-device, zero `READ_SMS`/`RECEIVE_SMS`).
  - **Live Phone Telemetry Pill** (battery %, charging state, network type, free storage in the Mac menu bar).
  - **Instant Recent Photos Strip + 1-Click Full-Res Pull** over `iroh` QUIC.
  - **Universal Clipboard** (text + image support, 10-item history, SHA-256 loop prevention).
  - **Find My Phone** (alarm-volume ring override + instant Stop), **1-Click Open URL** (strict `https://`/`http://` allowlist), and **Media Playback Remote** (Play/Pause, Next, Previous, Volume).
  - **Drag-and-Drop Trusted Auto-Accept Dropzone** + resumable SHA-256 verified 200-photo batches & 1 GiB transfers.
  - **Opt-In Zero-PII Beta Diagnostics Export** (route stats, reconnect latency percentiles, uptime — zero notification/clipboard/file content).
- **Zero Head-of-Line Blocking & Smart Multi-Route Policy:** Independent prioritized QUIC streams (`wayspan/sync/1`) keep urgent notifications at `~0.95 ms` p50 even during full-speed file transfers (vs. `~21.4 ms` p50 on single-stream TCP), with speed-ordered, drag-to-reorder routes (`LanDirect` > `TailscaleHttps` > `IrohDirect` > `IrohRelay`), unreachable-LAN skip-then-retry-last failover, and per-route scopes (`notifications`, `clipboard`, `files`).
- **No Per-User Server Spend:** Replaces Cloudflare Tunnels + Clerk with `iroh` hole-punching + a self-hosted `iroh-relay v1.6.0` (`~$2–$6/month` total for thousands of users).

---

## Monorepo Layout

```text
.
├── core/                         # Shared Rust + iroh v1.6.0 workspace & UniFFI bindings
│   ├── crates/
│   │   ├── wayspan-core/         # Pairing, sessions, replay guard, route policy, SHA-256 resume, iroh QUIC
│   │   ├── wayspan-ffi/          # UniFFI v0.33.0 flat API facade (staticlib, cdylib, rlib)
│   │   ├── uniffi-bindgen/       # Version-locked Swift 6 & Kotlin binding generator
│   │   └── wayspan-bench/        # 5-part real iroh QUIC benchmark (128 MiB, 200-photo, 20x reconnect, 1 GiB resume, QUIC vs TCP HoL)
│   └── scripts/                  # build-macos.sh, build-android.sh (16 KB ELF aligned)
├── macos/                        # Native SwiftUI macOS menu-bar app (com.wayspan.app)
│   ├── project.yml               # XcodeGen spec (Swift 6, macOS 14.0+, App Sandbox, StoreKit 2)
│   ├── Wayspan/                  # MenuBarPopoverView, CoreBridge, StoreManager, DemoModeService, Resources
│   ├── WayspanTests/             # XCTest suite (real iroh loopback + killer features + Demo Mode)
│   └── scripts/                  # build-rust-macos.sh, validate-sandbox-archive.sh
├── android/                      # Native Kotlin + Jetpack Compose companion (com.wayspan.android)
│   ├── gradlew                   # Standalone Gradle 8.14.3 wrapper
│   ├── app/                      # Compose UI, FGS, NotificationListener (RemoteInput + OtpFilter), PhoneActionsExecutor, R8 rules
│   └── scripts/                  # sync-rust-android.sh
├── relay/                        # Self-hosted iroh-relay v1.6.0 deployment (Docker + Caddy + Fly.io)
├── landing/                      # Zero-dependency landing page, route demo, competitor comparison & waitlist
├── scripts/
│   ├── verify-all.sh             # Unified 7-step local end-to-end verification suite
│   └── oem-overnight-harness.sh  # Real-device ADB harness (overnight Doze, reconnect, 1 GiB transfer)
└── docs/
    ├── competitive-audit.md      # Primary-source Mac + Windows rival architecture & feature teardown
    ├── benchmarks.md             # Measured Wayspan benchmarks & head-to-head comparisons
    ├── architecture.md           # System blueprint, UniFFI contract & wire protocol
    ├── spike-report.md           # Spike telemetry, systems findings & local vs. physical gate split
    ├── t3-audit.md               # Upstream pingdotgg/t3code MIT license, trademark & design audit
    └── store-readiness/          # App Store submission, Play Data Safety & physical OEM test matrix
```

---

## Quickstart Commands

```bash
# 1. Run all 7 local verification gates end-to-end (no heavy simulators required):
./scripts/verify-all.sh

# 2. Rust core tests, 5-part real iroh QUIC benchmarks & native cross-builds:
(cd core && cargo test --workspace)
(cd core && cargo run --release -p wayspan-bench)
./core/scripts/build-macos.sh
./core/scripts/build-android.sh

# 3. Native macOS App Sandbox Release Archive & XCTests:
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer ./macos/scripts/validate-sandbox-archive.sh
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer xcodebuild test \
  -project macos/Wayspan.xcodeproj -scheme Wayspan \
  -destination 'platform=macOS,arch=arm64' -derivedDataPath macos/DerivedData \
  CODE_SIGN_IDENTITY="-" CODE_SIGNING_REQUIRED=NO CODE_SIGNING_ALLOWED=YES

# 4. Native Android Release Unit Tests, R8 APK & 16 KB Alignment:
./android/scripts/sync-rust-android.sh
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ./android/gradlew -p android testReleaseUnitTest assembleRelease

# 5. Real-device ADB harness (dry-run locally, or plug in an Android phone over USB):
./scripts/oem-overnight-harness.sh --dry-run
./scripts/oem-overnight-harness.sh --mode reconnect --cycles 5
./scripts/oem-overnight-harness.sh --mode overnight --duration 28800 --interval 300
```

---

## Real-Life Testing Roadmap (Without Buying 6 Phones and 3 Macs)

1. **Desk Spike (`$0`):** Pair your Mac + your personal Android phone over USB/Wi-Fi (`same Wi-Fi`, `cellular → home Wi-Fi`, `cafe Wi-Fi`, `Mac on hotspot`, VPN on, lid sleep/wake, overnight `oem-overnight-harness.sh`).
2. **Free Remote Real Devices (`$0`):** Samsung Remote Test Lab (real Galaxy One UI phones via browser + ADB from macOS) & Firebase Test Lab Spark free tier (5 physical device runs/day).
3. **Turn Google Play's Mandatory 14-Day Closed Test Into Your OEM Lab (`$0`):** Recruit 18–20 waitlist testers spanning Pixel, Samsung, Xiaomi/Redmi/POCO, and OnePlus/Realme; use Wayspan's built-in **Zero-PII Diagnostics Export** to collect real overnight survival and reconnect percentiles.
4. **macOS 14 & 15 Compatibility (`$0`):** Run macOS 14 Sonoma & 15 Sequoia VMs on Apple Silicon using UTM / Tart + Apple IPSW restore images.

---

## Third-Party Design Acknowledgments

Wayspan is an independent native Rust/Swift/Kotlin project and is not affiliated with or endorsed by T3 Tools, Inc. Architectural invariants studied during Day 1–2 design (atomic single-use pairing tokens, sliding-window replay bounds, unreachable-LAN skip-then-retry-last routing, and per-route scopes) were informed by auditing [`pingdotgg/t3code`](https://github.com/pingdotgg/t3code) (MIT License, `Copyright (c) 2026 T3 Tools Inc.`) as documented in [docs/t3-audit.md](docs/t3-audit.md), with zero upstream source code copied and zero T3 trademarks reused.
