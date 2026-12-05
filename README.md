# Brimdrop

**Your Android, native in the Mac menu bar. Direct QUIC sync, zero cloud account, zero monthly server tax.**

Brimdrop pairs a native SwiftUI macOS menu-bar app (`com.brimdrop.app`) with a free native Kotlin + Jetpack Compose Android companion app (`com.brimdrop.android`), sharing a single Rust + `iroh v1.6.0` QUIC transport core via UniFFI `v0.33.0`. It combines the best daily companion features from Windows Phone Link and KDE Connect with Blip/Quick Share-class direct speed and zero per-user relay spend.

---

## Why Brimdrop Wins (Mac + Windows Competitive Edge)

See the full primary-source comparison against KDE Connect/Soduto, NearDrop, LocalSend, Blip, AirDroid, Microsoft Phone Link, Google Quick Share (Windows), Intel Unison (discontinued 2025/2026), Motorola Smart Connect, Samsung Flow, and Syncthing in [docs/competitive-audit.md](docs/competitive-audit.md) and [docs/benchmarks.md](docs/benchmarks.md).

- **Native macOS Menu-Bar Experience (App Sandbox Clean):** SwiftUI `MenuBarExtra` with bespoke template icon statically linking `libbrimdrop_ffi.a` (`10.71 MiB` arm64 release binary), only 4 minimal Mac App Store entitlements (`app-sandbox`, `network.client`, `network.server`, `files.user-selected.read-write`), zero private Apple symbols (`fast-apple-datapath` disabled), and zero embedded helper daemons.
- **Best-in-Class Everyday Companion Features:**
  - **Inline Notification Reply & Bi-Directional Dismiss Sync** (native Android `RemoteInput` reply + `cancelNotification` sync; strictly OTP-safe — sensitive OTPs are dropped on-device, zero `READ_SMS`/`RECEIVE_SMS`/`RECEIVE_SENSITIVE_NOTIFICATIONS`).
  - **Live Phone Telemetry Pill** (battery %, charging state, network type, free storage in the Mac menu bar).
  - **Instant Recent Photos Strip + 1-Click Full-Res Pull** (`MediaStore` thumbnails + full-res `iroh` QUIC pull + "Show in Finder").
  - **Password-Safe Universal Clipboard** (bi-directional text + PNG/TIFF screenshot sync, 10-item history, SHA-256 loop prevention, strict 1Password/Bitwarden/Apple Passwords/Android 13+ sensitive shield).
  - **Find My Phone** (alarm-volume ring override + actionable Stop Ringing control), **Smart Safe-Link 1-Click Open** (strict `https://`/`http://` allowlist), and **Media Playback Remote** (Play/Pause, Next, Previous, Volume).
  - **Direct Folder Drop, 4-Stripe Parallel QUIC & Live Cancel/Resume** — drop nested directories with path-traversal blocking, stream 4+ MiB files across 4 parallel QUIC stripes (`55.0 MB/s` 1 GiB resumable), pause/cancel cleanly preserving deterministic content-addressed checkpoints, and skip identical files in 0 bytes.
  - **Zero-Config mDNS/Bonjour LAN Refresh (`_brimdrop._udp`)** + built-in macOS **Step 1: Get Android APK** QR code pointing directly to `https://brimdrop.app/android/`.
  - **Opt-In Zero-PII Beta Diagnostics Export** (route stats, reconnect latency percentiles, uptime — zero notification/clipboard/file content).
- **Zero Head-of-Line Blocking & Smart Multi-Route Policy:** Independent prioritized QUIC streams (`brimdrop/sync/1`) keep urgent notifications at `0.39 ms` p50 even during full-speed file transfers (`52.4×` faster median than `20.66 ms` p50 on single-stream TCP), with speed-ordered, drag-to-reorder routes (`LanDirect` > `TailscaleHttps` > `IrohDirect` > `IrohRelay`), unreachable-LAN skip-then-retry-last failover, and per-route scopes (`notifications`, `clipboard`, `files`).
- **No Per-User Server Spend:** Replaces Cloudflare Tunnels + Clerk with `iroh` hole-punching + a self-hosted `iroh-relay v1.6.0` (`~$2–$6/month` total for thousands of users).

---

## Monorepo Layout

```text
.
├── assets/                       # Bespoke Brimdrop SVG mark & 1024px master PNG app icon
├── core/                         # Shared Rust + iroh v1.6.0 workspace & UniFFI bindings (Thin LTO + strip)
│   ├── crates/
│   │   ├── brimdrop-core/         # Pairing, sessions, replay guard, route policy, SHA-256 resume, iroh QUIC
│   │   ├── brimdrop-ffi/          # UniFFI v0.33.0 flat API facade (staticlib, cdylib, rlib)
│   │   ├── uniffi-bindgen/       # Version-locked Swift 6 & Kotlin binding generator
│   │   └── brimdrop-bench/        # 5-part real iroh QUIC benchmark (128 MiB, 200-photo, 20x reconnect, 1 GiB resume, QUIC vs TCP HoL)
│   └── scripts/                  # build-macos.sh, build-android.sh (16 KB ELF aligned + post-bindgen strip)
├── macos/                        # Native SwiftUI macOS menu-bar app (com.brimdrop.app)
│   ├── project.yml               # XcodeGen spec (Swift 6, macOS 14.0+, App Sandbox, StoreKit 2)
│   ├── Brimdrop/                  # MenuBarPopoverView, CoreBridge, StoreManager, DemoModeService, Resources
│   ├── BrimdropTests/             # XCTest suite (18 tests: real iroh loopback, live 2-engine sync, Demo Mode)
│   └── scripts/                  # build-rust-macos.sh, validate-sandbox-archive.sh
├── android/                      # Native Kotlin + Jetpack Compose companion (com.brimdrop.android)
│   ├── gradlew                   # Standalone Gradle 8.14.3 wrapper
│   ├── app/                      # Compose UI, FGS, NotificationListener (RemoteInput + OtpFilter), RecentMediaScanner, R8 rules, 27 tests
│   └── scripts/                  # sync-rust-android.sh
├── relay/                        # Self-hosted iroh-relay v1.6.0 deployment (Docker + Caddy + Fly.io)
├── landing/                      # Minimal Swiss website, /android/ APK sideload page, SEO JSON-LD, robots/sitemap/llms.txt & 16-check verifier
├── .agents/skills/               # 5 brand-neutral reusable website craft, SEO & AEO Antigravity skills
├── scripts/
│   ├── verify-all.sh             # Unified 7-step local end-to-end verification, Clippy & anti-slop suite
│   └── oem-overnight-harness.sh  # Real-device ADB harness (overnight Doze, reconnect, 1 GiB transfer)
└── docs/
    ├── competitive-audit.md      # Primary-source Mac + Windows rival architecture & feature teardown
    ├── benchmarks.md             # Measured Brimdrop benchmarks, LTO size table & head-to-head comparisons
    ├── architecture.md           # System blueprint, UniFFI contract & wire protocol
    ├── design-system.md          # Brand design tokens, typography & spring motion spec
    ├── website-seo-aeo-playbook.md # Brand-neutral reusable website, SEO & AEO launch playbook
    ├── spike-report.md           # Spike telemetry, systems findings & local vs. physical gate split
    ├── t3-audit.md               # Upstream pingdotgg/t3code MIT license, trademark & design audit
    └── store-readiness/          # App Store submission, Play Data Safety & physical OEM test matrix
```

---

## Quickstart Commands

```bash
# 1. Run all 7 local verification gates end-to-end (79 automated tests/checks + 5 real iroh benchmarks):
./scripts/verify-all.sh

# 2. Rust core Clippy (-D warnings), unit tests, 5-part real iroh QUIC benchmarks & LTO cross-builds:
(cd core && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)
(cd core && cargo run --release -p brimdrop-bench)
./core/scripts/build-macos.sh
./core/scripts/build-android.sh

# 3. Native macOS App Sandbox Release Archive & XCTests:
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer ./macos/scripts/validate-sandbox-archive.sh
DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer xcodebuild test \
  -project macos/Brimdrop.xcodeproj -scheme Brimdrop \
  -destination 'platform=macOS,arch=arm64' -derivedDataPath macos/DerivedData \
  CODE_SIGN_IDENTITY="-" CODE_SIGNING_REQUIRED=NO CODE_SIGNING_ALLOWED=YES

# 4. Native Android Release Unit Tests, R8 APK, 16 KB Alignment & Permission Check:
./android/scripts/sync-rust-android.sh
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}" ./android/gradlew -p android testReleaseUnitTest assembleRelease
"$ANDROID_HOME/build-tools/35.0.1/zipalign" -c -P 16 -v 4 android/app/build/outputs/apk/release/app-release-unsigned.apk
"$ANDROID_HOME/build-tools/35.0.1/aapt2" dump permissions android/app/build/outputs/apk/release/app-release-unsigned.apk

# 5. Static Landing Page Verification & Local Preview:
node landing/verify.mjs
python3 -m http.server 8080 --directory landing

# 6. Self-Hosted iroh-relay v1.6.0 Deployment (see relay/README.md for DNS & ufw):
(cd relay && RELAY_DOMAIN="relay.brimdrop.app" ACME_EMAIL="ops@brimdrop.app" docker compose up -d --build)

# 7. Real-Device ADB Harness (dry-run locally, or plug in an Android phone over USB):
./scripts/oem-overnight-harness.sh --dry-run
./scripts/oem-overnight-harness.sh --mode reconnect --cycles 5
./scripts/oem-overnight-harness.sh --mode file-1gb
./scripts/oem-overnight-harness.sh --mode overnight --duration 28800 --interval 300
```

---

## Stage 3 Verification Scorecard (`79/79` Automated Tests & Checks + `5/5` Real `iroh` Benchmarks)

Measured locally via `./scripts/verify-all.sh` on `2026-12-05T09:26:21Z` (macOS arm64, Rust `1.96.1`, Swift `6.4.2`, Xcode SDK `27.2`, Android NDK `28.1.13356709`, Android `build-tools/35.0.1`):

| Step | Verification Gate | Status | Duration | Measured Local Result |
|---:|---|:---:|---:|---|
| 1 | Landing Page Verification (`node landing/verify.mjs`) | **PASS** | `0s` | **13/13 checks passed** (bespoke PNG assets, HTML/CSS/JS hygiene, zero `transition: all`, route demo, `OpenUrl` allowlist, waitlist, honeypot, RFC 4180 CSV) |
| 2 | Rust Clippy (`-D warnings`) & Unit Tests | **PASS** | `48s` | **0 Clippy warnings**; **21/21 passed** (`19` `brimdrop-core` + `2` `brimdrop-ffi`, incl. live 2-engine `iroh` pairing/sync/file transfer) |
| 3 | Real `iroh v1.6.0` QUIC Spike Benchmarks (`brimdrop-bench`) | **PASS** | `127s` | Direct 128 MiB: **46.63 MB/s**; 200-photo (250 MiB): **40.14 MB/s** (`200/200`, `0` corrupt); 20× reconnect: **`1 ms` p50** (`max 8 ms`); 1 GiB resume: **42.64 MB/s** (`1` corrupt rejected, SHA-256 `true`); HoL vs TCP: **QUIC `0.39 ms` p50 vs TCP `20.66 ms` p50** (**`52.4×`** faster median) |
| 4 | macOS Sandbox Archive & XCTest Suite | **PASS** | `44s` | **`10.71 MiB`** arm64 `Brimdrop.app`, `codesign --verify --deep --strict` OK, exact 4 minimal sandbox entitlements, `0` `sendmsg_x`/`recvmsg_x`, public Apple dylibs only, `0` helpers, `AppIcon.icns` + `Assets.car` embedded; **18/18 XCTests passed** (`0` failures) |
| 5 | Android Release Tests, R8 APK & 16 KB/Perms | **PASS** | `131s` | **27/27 release unit tests passed** (`0` failures); **`26.25 MiB`** R8-minified APK storing uncompressed `arm64-v8a` (`11.10 MiB`) + `x86_64` (`12.72 MiB`); `zipalign -c -P 16 -v 4` **OK** (10/10 `.so`); `aapt2` **0** `READ_SMS`/`RECEIVE_SMS`/`RECEIVE_SENSITIVE_NOTIFICATIONS` |
| 6 | Relay Configs & OEM ADB Harness Dry-Run | **PASS** | `1s` | `bash -n` OK; `--dry-run` PASS; `tomllib` PASS (`relay.toml`, `relay-proxy.toml`, `fly.toml`); Ruby Psych YAML PASS (`docker-compose.yml`) |
| 7 | Hygiene, Anti-Slop & Brand Asset Audit | **PASS** | `0s` | `0` legacy/trademark/helper hits (`andmac`/`t3code`/`T3 Code`/`cloudflared`), `0` purple/magenta UI slop, `0` `transition: all`, `0` hardcoded local home paths, `5/5` bespoke brand assets verified, bundle IDs verified (`com.brimdrop.app`, `com.brimdrop.android`) |

**Overall Local Result:** `7/7` verification steps passed (`351s` full rebuild + benchmark run), **79/79** automated tests/checks passed (`13 + 21 + 18 + 27`).

### Stage 3 LTO & Stripping Footprint Reductions (BEFORE -> AFTER)

| Release Artifact | BEFORE (Pre-LTO) | AFTER (Thin LTO + Strip) | Reduction |
|---|---:|---:|---:|
| `core/dist/macos/libbrimdrop_ffi.a` | `59,064,552 B` (`56.33 MiB`) | **`25,391,024 B` (`24.21 MiB`)** | **`-57.0%` (`-32.11 MiB`)** |
| `core/dist/macos/libbrimdrop_ffi.dylib` | `16,099,248 B` (`15.35 MiB`) | **`9,997,032 B` (`9.53 MiB`)** | **`-37.9%` (`-5.82 MiB`)** |
| `macos/build/Brimdrop.xcarchive/.../MacOS/Brimdrop` | `13,865,024 B` (`13.22 MiB`) | **`11,232,016 B` (`10.71 MiB`)** | **`-19.0%` (`-2.51 MiB`)** |
| `core/dist/android/jniLibs/arm64-v8a/libbrimdrop_ffi.so` | `21,732,176 B` (`20.73 MiB`) | **`11,635,168 B` (`11.10 MiB`)** | **`-46.5%` (`-9.63 MiB`)** |
| `core/dist/android/jniLibs/x86_64/libbrimdrop_ffi.so` | `21,410,016 B` (`20.42 MiB`) | **`13,339,728 B` (`12.72 MiB`)** | **`-37.7%` (`-7.70 MiB`)** |
| Combined Android dual-ABI `.so` | `43,142,192 B` (`41.14 MiB`) | **`24,974,896 B` (`23.82 MiB`)** | **`-42.1%` (`-17.33 MiB`)** |
| `android/app/build/outputs/apk/release/app-release-unsigned.apk` | `45,689,739 B` (`43.57 MiB`) | **`27,526,907 B` (`26.25 MiB`)** | **`-39.8%` (`-17.32 MiB`)** |

See [docs/benchmarks.md](docs/benchmarks.md) and [docs/spike-report.md](docs/spike-report.md) for raw JSON outputs and per-suite breakdowns.

---

## Remaining Manual Hardware, Network & Store Release Checklist

Local automated gates cannot substitute for physical OEM radios, real NAT topologies, live VPS deployment, or Apple/Google store review. Complete these steps before public launch:

- [ ] **Physical OEM Device Matrix Testing** ([docs/store-readiness/device-test-matrix.md](docs/store-readiness/device-test-matrix.md)): Pair and test on physical **Google Pixel**, **Samsung (One UI)**, **Xiaomi/Redmi/POCO (HyperOS/MIUI)**, and **OnePlus/Realme (OxygenOS/ColorOS)** phones across **macOS 14 Sonoma, 15 Sequoia, and 26/27** (supplement with free Samsung Remote Test Lab, Firebase Test Lab Spark tier, and macOS 14/15 UTM/Tart Apple Silicon VMs).
- [ ] **4-Network NAT Traversal Matrix (`>= 3/4` direct QUIC target):** Verify direct hole-punching and relay failover across (1) same Wi-Fi LAN, (2) Android cellular to Mac on home Wi-Fi, (3) Android cellular to Mac on office/cafe Wi-Fi, and (4) Mac on mobile hotspot.
- [ ] **Live Self-Hosted `iroh-relay` & Tailscale HTTPS Probe:** Deploy [relay/README.md](relay/README.md) to a real VPS or Fly.io with valid TLS certificates and DNS, verify `/healthz` and cross-NAT relay failover, and test an explicit `https://<host>.ts.net` Tailscale route.
- [ ] **8-Hour Overnight Strict-OEM Doze Soak & 1 GiB Wi-Fi Resume:** Run `./scripts/oem-overnight-harness.sh` in `--mode overnight`, `--mode reconnect`, and `--mode file-1gb` against physical phones (plus physical Mac lid-close sleep/wake).
- [ ] **Apple Developer Signing & Mac App Store Submission** ([docs/store-readiness/app-store-submission.md](docs/store-readiness/app-store-submission.md)): Configure Apple Distribution certificate & provisioning profile, verify StoreKit 2 sandbox purchases/restores in App Store Connect, archive with distribution signing, and submit with the Demo Mode reviewer notes.
- [ ] **Google Play Release Signing, Console Declarations & 14-Day Closed Test** ([docs/store-readiness/play-data-safety.md](docs/store-readiness/play-data-safety.md)): Generate a release upload keystore, build a signed `.aab` (`./android/gradlew -p android bundleRelease`), submit the Play Data Safety form + `connectedDevice`/`dataSync` FGS physical-device demo video, and complete Google Play's mandatory **14-day closed test** with `>= 12` opted-in testers (recommended 18–20 buffer across OEMs using Brimdrop's Zero-PII Beta Diagnostics Export).

---

## Third-Party Design Acknowledgments

Brimdrop is an independent native Rust/Swift/Kotlin project and is not affiliated with or endorsed by T3 Tools, Inc. Architectural invariants studied during Day 1–2 design (atomic single-use pairing tokens, sliding-window replay bounds, unreachable-LAN skip-then-retry-last routing, and per-route scopes) were informed by auditing [`pingdotgg/t3code`](https://github.com/pingdotgg/t3code) (MIT License, `Copyright (c) 2026 T3 Tools Inc.`) as documented in [docs/t3-audit.md](docs/t3-audit.md), with zero upstream source code copied and zero T3 trademarks reused.
