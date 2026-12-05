# Wayspan Days 3–5 Technical Spike Report

- **Date:** 2026-12-05
- **Host Machine:** macOS arm64 (`aarch64-apple-darwin`, Apple Swift 6.4.2, macOS SDK 27.2)
- **Rust Toolchain:** `rustc 1.96.1 (31fca3adb 2026-06-26)` / `cargo 1.96.1`
- **Android NDK:** `28.1.13356709` (`aarch64-linux-android35-clang`, `x86_64-linux-android35-clang`)
- **Core Transport & FFI Versions:** `iroh v1.6.0` (features: `metrics`, `portmapper`, `tls-ring`; `fast-apple-datapath` disabled to exclude private Apple symbols), `uniffi v0.33.0`, `tokio v1.54.1`, `sha2 v0.11.3`, `postcard v1.2.0`
- **Wire Protocol ALPN:** `wayspan/sync/1`

---

## 1. Executive Summary

All local technical spike and Wave 2 native app build gates **PASSED** via `./scripts/verify-all.sh` (`7/7` steps passed in `50s` warm run on `2026-12-05T04:50:38Z`), validating real `iroh v1.6.0` QUIC endpoints, full Rust/Swift/Kotlin unit test suites, deterministic UniFFI bindings, a Mac App Store App Sandbox release `.xcarchive`, and an R8-minified 16 KB page-aligned Android release APK.

| Verification Gate | Target Threshold | Measured Local Result | Status | Scope |
|---|---|---|---|---|
| Direct loopback/LAN `iroh` QUIC throughput (128 MiB, per-chunk + full SHA-256) | `> 40 MB/s` | **46.42 MB/s** (`128.00 MiB` in `2,757 ms`, SHA-256 match; Wave 1 baseline `44.57 MB/s`) | **PASS** | Verified locally |
| 200-photo batch transfer over real `iroh` QUIC (~250 MiB, 8 concurrent streams) | `> 20 MB/s`, `0` corrupt | **52.16 MB/s** (`250.00 MiB` in `4,792 ms`, `200/200` SHA-256 verified, `0` corrupt; Wave 1 baseline `42.54 MB/s`) | **PASS** | Verified locally |
| Forced disconnect + authenticated reconnect latency (5 trials) | `< 3,000 ms` | **2 ms median** (`[2, 2, 6, 2, 2] ms`, min `2 ms`, max `6 ms`) | **PASS** | Verified locally |
| Mid-stream interrupted resumable transfer + corrupt chunk rejection | Resume missing only, reject corrupt, SHA-256 match | `64` chunks (`20` pre-drop + `44` resumed), `1` corrupt rejected, `1 ms` reconnect, SHA-256 `true` | **PASS** | Verified locally |
| Core unit tests (pairing, sessions/scopes, routing/skip-retry, replay, chunk resume) | 100% pass | **18/18 passed** (`17` `wayspan-core` + `1` `wayspan-ffi` end-to-end) | **PASS** | Verified locally |
| macOS arm64 staticlib + Swift 6 bindings + zero private Apple symbols | Builds + Swift 6 typechecks | `libwayspan_ffi.a` (`56M`), `swiftc -swift-version 6 -typecheck` **OK**, `0` `sendmsg_x`/`recvmsg_x` symbols | **PASS** | Verified locally |
| Android arm64-v8a & x86_64 `.so` + 16 KB Play alignment + Kotlin bindings | Builds + `16384` `PT_LOAD` align | Both ABIs `20M`, all 4 `PT_LOAD` segments `Alignment: 16384`, `wayspan_ffi.kt` generated | **PASS** | Verified locally |
| **Wave 2:** macOS App Sandbox Release `.xcarchive` + XCTest suite | Minimal sandbox + 0 private symbols + tests pass | `13M` arm64 `Wayspan.app`, 4 exact sandbox entitlements, `codesign --verify --deep --strict` OK, `0` private symbols/helpers, **13/13 XCTests passed** | **PASS** | Verified locally |
| **Wave 2:** Android Release Unit Tests + R8 APK + 16 KB `zipalign` + Permissions | Tests pass + R8 APK + 16 KB OK + no SMS/OTP perms | **20/20 unit tests passed**, `43M` R8 APK (`arm64-v8a` + `x86_64` stored uncompressed), `zipalign -c -P 16 -v 4` **OK**, `0` `READ_SMS`/`RECEIVE_SMS`/`RECEIVE_SENSITIVE_NOTIFICATIONS` | **PASS** | Verified locally |
| **Wave 3:** Landing, Relay Configs, OEM ADB Harness Dry-Run & Hygiene | All checks pass + 0 forbidden refs | Landing `11/11` PASS, harness `bash -n` + `--dry-run` PASS, 3 TOML + 1 YAML valid, `0` `t3code`/`T3 Code`/`cloudflared` refs in app/UI | **PASS** | Verified locally |

---

## 2. Real `iroh` Spike Benchmark Results (`cargo run --release -p wayspan-bench`)

### Raw Measured Output

```text
=== Wayspan Days 3-5 Spike Benchmark Suite (real iroh 1.6.0 QUIC) ===

[1/4] Direct loopback/LAN iroh QUIC throughput (128 MiB payload, >40 MB/s gate)...
  -> 128.00 MiB in 2872 ms = 44.57 MB/s | SHA-256 match: true | Gate >40 MB/s: PASS

[2/4] 200-photo batch transfer over real iroh QUIC (>20 MB/s, 0 corrupt gate)...
  -> 200 files (250.00 MiB) in 5876 ms = 42.54 MB/s | verified: 200/200 | corrupt: 0 | Gate >20 MB/s: PASS

[3/4] Forced disconnect + authenticated reconnect latency (<3000 ms gate)...
  -> 5 trials: [2, 2, 2, 2, 2] ms (min=2 ms, median=2 ms, max=2 ms) | Gate <3000 ms: PASS

[4/4] Mid-stream interrupted resumable transfer + corrupt chunk injection...
  -> total_chunks=64, phase1_sent=20, resumed_sent=44, corrupt_rejected=1, reconnect=1 ms, SHA-256=true: PASS
```

### Raw JSON Report

```json
{
  "direct_throughput": {
    "payload_bytes": 134217728,
    "payload_mib": 128.0,
    "chunk_size_bytes": 1048576,
    "elapsed_ms": 2872,
    "throughput_mbps": 44.567837140318154,
    "sha256_match": true,
    "gate_mbps": 40.0,
    "passed": true
  },
  "photo_batch_200": {
    "file_count": 200,
    "total_bytes": 262144000,
    "total_mib": 250.0,
    "concurrency": 8,
    "elapsed_ms": 5876,
    "throughput_mbps": 42.54389700564992,
    "verified_files": 200,
    "corrupt_files": 0,
    "gate_mbps": 20.0,
    "passed": true
  },
  "reconnect_latency": {
    "iterations": 5,
    "latencies_ms": [2, 2, 2, 2, 2],
    "min_ms": 2,
    "median_ms": 2,
    "max_ms": 2,
    "gate_ms": 3000,
    "passed": true
  },
  "resumable_transfer_integrity": {
    "payload_bytes": 16777216,
    "total_chunks": 64,
    "chunks_before_interrupt": 20,
    "chunks_on_resume": 44,
    "corrupt_chunks_injected": 1,
    "corrupt_chunks_rejected": 1,
    "reconnect_ms": 1,
    "final_sha256_match": true,
    "passed": true
  },
  "all_gates_passed": true
}
```

### Wave 3 Unified Verification Confirmation (`./scripts/verify-all.sh`, `2026-12-05T04:50:38Z`)

Re-running `cargo run --release -p wayspan-bench` inside the end-to-end verification suite confirmed repeatable margin above every threshold:

- Direct 128 MiB `iroh` QUIC: **46.42 MB/s** (`128.00 MiB` in `2,757 ms`, SHA-256 match `true`, gate `> 40 MB/s`: **PASS**)
- 200-photo batch (`250.00 MiB`, 8 streams): **52.16 MB/s** (`200 files` in `4,792 ms`, `200/200` verified, `0` corrupt, gate `> 20 MB/s`: **PASS**)
- Forced disconnect + authenticated reconnect (5 trials): **`[2, 2, 6, 2, 2] ms`** (`min=2 ms`, `median=2 ms`, `max=6 ms`, gate `< 3,000 ms`: **PASS**)
- Mid-stream interrupted resume + corrupt chunk injection: `total_chunks=64`, `phase1_sent=20`, `resumed_sent=44`, `corrupt_rejected=1`, `reconnect=1 ms`, `SHA-256=true` (**PASS**)

### Engineering Findings Discovered During the Spike

Running real `iroh v1.6.0` benchmarks surfaced four concrete systems findings that directly hardened the production core:

1. **Blocking disk I/O + SHA-256 on the Tokio reactor caused UDP buffer drops (`3,912` lost packets):** Initial synchronous `File::read`/`File::write` + `Sha256` inside the QUIC stream loop stalled the UDP recv task long enough to overflow macOS's `786,896`-byte UDP `recvspace`. Offloading file reads/writes and per-chunk SHA-256 onto `tokio::task::spawn_blocking` pipelines cut packet loss by 100× (to `0`–`40` packets).
2. **Binary chunk framing vs. `serde`/`postcard` `Vec<u8>`:** Replacing generic `postcard` `Vec<u8>` encoding on bulk chunk payloads with a fixed 49-byte binary header (`tag + chunk_index + offset + sha256 + len`) followed by raw payload bytes eliminated per-byte serialization overhead without relaxing per-chunk SHA-256 verification.
3. **Wildcard interface advertisement triggered multipath path flapping (`PATH_ABANDON: 8`):** Advertising every host interface (including external IPv6 and VPN/corporate routes at `35.5 ms` RTT) caused `iroh` multipath to abandon paths repeatedly and collapse `cwnd` to `19,987` bytes (`23.2 MB/s` cap). Explicit LAN IP filtering (`is_advertisable_lan_ip`, excluding loopback/link-local/CGNAT/virtual bridges in production, and binding `127.0.0.1:0` in local loopback tests) eliminated path flapping and doubled throughput (`23.2 MB/s -> 44.57 MB/s` direct; `22.0 MB/s -> 42.54 MB/s` 200-photo batch).
4. **App Store Private API Hygiene (`fast-apple-datapath`):** Inspection of `noq-udp v1.6.0` revealed `fast-apple-datapath` dynamically resolves Apple private `sendmsg_x`/`recvmsg_x` symbols. Disabling `fast-apple-datapath` in `core/Cargo.toml` (`default-features = false, features = ["metrics", "portmapper", "tls-ring"]`) keeps the macOS App Store binary verified clean (`0` `sendmsg_x`/`recvmsg_x` symbols via `nm -u`) while still clearing all throughput gates.

---

## 3. Unit Test Verification (`cargo test --workspace`)

All **18/18** workspace tests pass covering all 5 required policy and integrity categories (aligned with T3 Code's verified policy semantics from `docs/t3-audit.md`):

| Category | Test Functions Verified | Result |
|---|---|---|
| One-time pairing tokens | `pairing_uri_roundtrip_with_hints`, `pairing_token_single_use_rejects_reuse`, `pairing_token_rejects_expired_and_invalid`, `pairing_token_concurrent_redemption_only_one_wins`, `pairing_uri_rejects_bad_tailscale_http_and_bad_node`, `rejected_scope_check_does_not_burn_one_time_token` | 6/6 PASS |
| Session scopes & lifecycle | `session_persistence_auth_and_revocation`, `session_renewal_inactivity_and_revoke_all_others_epoch`, `otp_guard_blocks_sensitive_notifications` | 3/3 PASS |
| Route ordering & skip-then-retry | `route_speed_ordering_and_unreachable_lan_skip_then_retry_last`, `route_user_reordering_and_per_route_permissions_persist`, `route_learns_lan_after_pairing_and_validates_tailscale_url` | 3/3 PASS |
| Replay rejection & MAC integrity | `replay_window_rejects_duplicates_old_seqs_reused_nonces_and_skew`, `envelope_roundtrip_and_mac_tamper_rejection` | 2/2 PASS |
| File chunk resume & SHA-256 | `chunked_transfer_rejects_corrupt_chunk_and_resumes_cleanly_with_sha256`, `bitmap_supports_1gib_checkpoint_compactly`, `real_iroh_quic_resumable_transfer_with_corruption_and_reconnect` | 3/3 PASS |
| UniFFI engine end-to-end | `wayspan_ffi::tests::ffi_engine_end_to_end_pairing_scopes_otp_and_selftest` | 1/1 PASS |

---

## 4. Native Cross-Build & Binding Verification

### macOS (`./core/scripts/build-macos.sh`)

- Target: `aarch64-apple-darwin` (release)
- Artifacts generated in `core/dist/macos/`:
  - `libwayspan_ffi.a` (`56M`)
  - `libwayspan_ffi.dylib` (`15M`)
  - `wayspan_ffi.swift` (`81K`)
  - `wayspan_ffiFFI.h` (`32K`)
  - `wayspan_ffiFFI.modulemap` & `module.modulemap` (`136B`)
- Swift 6 strict concurrency verification:
  - `swiftc -swift-version 6 -typecheck core/dist/macos/wayspan_ffi.swift -I core/dist/macos -module-name WayspanCoreTest6` -> **exit 0 (`SWIFT6_STRICT_OK`)** on Apple Swift `6.4.2`.
- Private API symbol check:
  - `nm -u core/dist/macos/libwayspan_ffi.dylib | grep -E "sendmsg_x|recvmsg_x"` -> **0 matches (`CLEAN`)**.

### Android (`./core/scripts/build-android.sh`)

- NDK: `$ANDROID_HOME/ndk/28.1.13356709`
- Linker flags: `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`
- Artifacts generated in `core/dist/android/`:
  - `jniLibs/arm64-v8a/libwayspan_ffi.so` (`20M`)
  - `jniLibs/x86_64/libwayspan_ffi.so` (`20M`)
  - `kotlin/uniffi/wayspan_ffi/wayspan_ffi.kt`
- 16 KB Google Play ELF alignment check (`llvm-readobj --program-headers`):
  - `arm64-v8a/libwayspan_ffi.so`: all 4 `PT_LOAD` segments `Alignment: 16384` (**PASS**)
  - `x86_64/libwayspan_ffi.so`: all 4 `PT_LOAD` segments `Alignment: 16384` (**PASS**)

---

## 5. Wave 2 Native App Verification (`./scripts/verify-all.sh`)

### 5.1 macOS App Sandbox Release Archive & XCTest Suite (`macos/`)

Verified by `./macos/scripts/validate-sandbox-archive.sh` and `xcodebuild test` (arm64, macOS SDK 27.2, deployment target macOS 14.0+, Swift 6):

- **Archive Bundle:** `macos/build/Wayspan.xcarchive/Products/Applications/Wayspan.app` (`Identifier=com.wayspan.app`, `Mach-O thin (arm64)`, `13M` linked binary embedding `libwayspan_ffi.a`, `Page size=16384`).
- **Code Signature (`codesign --verify --deep --strict --verbose=2`):** `valid on disk`, `satisfies its Designated Requirement`, Hardened Runtime enabled (`flags=0x10002(adhoc,runtime)` for local CI; Apple Developer Distribution signing remains a manual App Store Connect release step).
- **Embedded App Sandbox Entitlements (`codesign -d --entitlements :-`):** Exact minimal Mac App Store set only, with zero forbidden temporary or runtime exceptions:
  - `com.apple.security.app-sandbox = true`
  - `com.apple.security.network.client = true`
  - `com.apple.security.network.server = true`
  - `com.apple.security.files.user-selected.read-write = true`
- **Binary Hygiene & Linkage Audit:**
  - `nm -u` private networking symbol check: **0** `sendmsg_x` / `recvmsg_x` matches.
  - `otool -L`: **Public Apple system libraries only** (`/usr/lib/*`, `/System/Library/Frameworks/*`, `/usr/lib/swift/*`); zero PrivateFrameworks or Homebrew dylibs.
  - Bundle executable audit: **1 executable only** (`Contents/MacOS/Wayspan`); zero `cloudflared` or unexpected helper binaries.
  - `Info.plist`: `plutil -lint` **OK**, `LSApplicationCategoryType = public.app-category.utilities`, `LSUIElement = 1`, `NSLocalNetworkUsageDescription` present.
- **XCTest Suite (`xcodebuild test`):** **13/13 passed, 0 failures** (`** TEST SUCCEEDED **`):
  - `ClipboardWatcherTests`: `2/2 PASS` (echo loop prevention, per-route clipboard scope)
  - `CoreBridgeIntegrationTests`: `4/4 PASS` (pairing single-use + routes + scopes + OTP block + revocation, LAN skip-then-retry, local network IP filtering, real `iroh` local loopback self-test)
  - `DemoModeServiceTests`: `3/3 PASS` (Demo Mode Pixel fixture + skipped LAN + OTP redaction, route reorder + LAN toggle, per-route scope enforcement)
  - `QRCodeGeneratorTests`: `2/2 PASS` (pairing URI QR image generation, empty payload rejection)
  - `StoreManagerTests`: `2/2 PASS` (StoreKit 2 entitlement state machine + Demo unlock, product ID parity with `Products.storekit`)

### 5.2 Android Release Unit Tests, R8 Minified APK, 16 KB Alignment & Permission Audit (`android/`)

Verified by `./android/scripts/sync-rust-android.sh`, `./android/gradlew -p android testReleaseUnitTest assembleRelease`, and Android SDK `build-tools/35.0.1` (`zipalign` & `aapt2`):

- **Build Profile:** Application ID `com.wayspan.android`, `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`, Gradle `8.14.3` wrapper, JNA `5.17.0@aar`, `isMinifyEnabled = true` (R8), `isShrinkResources = true`, `packaging.jniLibs.useLegacyPackaging = false`.
- **Release JVM Unit Tests (`testReleaseUnitTest`):** **20/20 passed, 0 failures, 0 errors, 0 skipped**:
  - `DemoModeRepositoryTest`: `1/1 PASS`
  - `OemBatteryAdvisorTest`: `5/5 PASS`
  - `OtpFilterTest`: `5/5 PASS`
  - `PairingUriParserTest`: `6/6 PASS`
  - `RoutePolicyViewModelTest`: `3/3 PASS`
- **Release APK Artifact (`assembleRelease`):** `android/app/build/outputs/apk/release/app-release-unsigned.apk` (`43M`), storing uncompressed dual-ABI Rust libraries:
  - `lib/arm64-v8a/libwayspan_ffi.so` (`21,427,384` bytes, `Stored`, `0%` compression)
  - `lib/x86_64/libwayspan_ffi.so` (`21,082,344` bytes, `Stored`, `0%` compression)
- **Google Play 16 KB Page-Size Alignment (`zipalign -c -P 16 -v 4`):** **Verification succesful** — all 10 packaged `.so` libraries across `arm64-v8a` and `x86_64` report `(OK)`, including `lib/arm64-v8a/libwayspan_ffi.so` (`offset 1589248`) and `lib/x86_64/libwayspan_ffi.so` (`offset 23265280`).
- **APK Permission Audit (`aapt2 dump permissions`):** **0 forbidden permissions** — confirmed zero `READ_SMS`, zero `RECEIVE_SMS`, and zero `RECEIVE_SENSITIVE_NOTIFICATIONS`. Only declared companion/FGS permissions are present (`INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, optional `CAMERA`, `WAKE_LOCK`, and AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).

### 5.3 Unified Verification Suite Run (`./scripts/verify-all.sh`)

```text
================================================================================
  ANDMAC VERIFICATION SUMMARY (Total elapsed: 50s)
================================================================================
| Step | Verification Gate                            | Status | Time   | Key Result                                                 |
|------|----------------------------------------------|--------|--------|------------------------------------------------------------|
| 1    | Landing Page Verification                    | PASS   | 1s     | 11/11 checks passed.                                       |
| 2    | Rust Core Workspace Unit Tests               | PASS   | 4s     | 18 passed, 0 failed                                        |
| 3    | Real iroh QUIC Spike Benchmarks              | PASS   | 10s    | Direct 46.42 MB/s | 200-photo 52.16 MB/s | Reconnect 2 ms  |
| 4    | macOS Sandbox Archive & XCTest Suite         | PASS   | 31s    | Sandbox .xcarchive OK; 13 XCTests, 0 failures              |
| 5    | Android Release Tests, R8 APK & 16KB/Perms   | PASS   | 2s     | 20/20 unit tests; R8 APK 16KB OK; perms clean              |
| 6    | Relay Configs & OEM ADB Harness Dry-Run      | PASS   | 1s     | Harness dry-run OK; 3 TOML + 1 YAML valid                  |
| 7    | Trademark & Hygiene Audit                    | PASS   | 0s     | 0 forbidden refs; bundle IDs clean                         |
================================================================================
OVERALL RESULT: PASS (7/7 verification steps passed in 50s)
```

---

## 6. Verification Boundary: Verified Locally vs. Physical Hardware & Multi-Network Gates

| Gate / Scenario | Status | Where Executed / Next Action |
|---|---|---|
| Local loopback `iroh` QUIC 128 MiB throughput (`>40 MB/s`) | **VERIFIED LOCALLY (46.42 MB/s)** | `./scripts/verify-all.sh` (`cargo run --release -p wayspan-bench`) |
| Local 200-photo batch transfer (`>20 MB/s`, `0` corrupt) | **VERIFIED LOCALLY (52.16 MB/s, 200/200)** | `./scripts/verify-all.sh` (`cargo run --release -p wayspan-bench`) |
| Local forced disconnect + authenticated reconnect (`<3s`) | **VERIFIED LOCALLY (2 ms median)** | `./scripts/verify-all.sh` (`cargo run --release -p wayspan-bench`) |
| Local interrupted resume + corrupt chunk injection | **VERIFIED LOCALLY (1 rejected, SHA-256 match)** | `./scripts/verify-all.sh` (`cargo run --release -p wayspan-bench`) |
| Rust core policy/security/resume unit test suites | **VERIFIED LOCALLY (18/18 PASS)** | `./scripts/verify-all.sh` (`cargo test --workspace`) |
| macOS Swift 6 bindings + Android dual-ABI 16 KB `.so` | **VERIFIED LOCALLY (PASS)** | `core/scripts/build-macos.sh`, `core/scripts/build-android.sh` |
| macOS App Sandbox Release `.xcarchive` + XCTest suite | **VERIFIED LOCALLY (Archive OK, 13/13 PASS)** | `./scripts/verify-all.sh` (`validate-sandbox-archive.sh` + `xcodebuild test`) |
| Android Release Unit Tests + R8 APK + 16 KB `zipalign` + Permissions | **VERIFIED LOCALLY (20/20 PASS, 43M APK 16KB OK)** | `./scripts/verify-all.sh` (`gradlew testReleaseUnitTest assembleRelease` + `zipalign`/`aapt2`) |
| Landing page, Relay TOML/YAML, ADB harness dry-run, Trademark hygiene | **VERIFIED LOCALLY (PASS)** | `./scripts/verify-all.sh` (Steps 1, 6, 7) |
| 4-network NAT hole-punching (`>= 3/4` direct: same Wi-Fi, cellular->home, cellular->office/cafe, Mac on hotspot) | **PENDING PHYSICAL HARDWARE** | Execute per `docs/store-readiness/device-test-matrix.md` with Mac + physical Android devices |
| Real Wi-Fi LAN 1 GiB resumable transfer & physical Mac sleep/wake | **PENDING PHYSICAL HARDWARE** | Execute `./scripts/oem-overnight-harness.sh --package com.wayspan.android --service .service.WayspanForegroundService --mode file-1gb` & `--mode reconnect` |
| Self-hosted `iroh-relay` live failover & Tailscale HTTPS live probe | **PENDING LIVE DEPLOYMENT** | Deploy `relay/` VPS or Fly.io (`relay/README.md`) and verify cross-NAT relay & `.ts.net` routes |
| 8-hour OEM overnight Doze/battery survival (Pixel, Samsung, Xiaomi, OnePlus/Realme) | **PENDING PHYSICAL HARDWARE** | Execute `./scripts/oem-overnight-harness.sh --package com.wayspan.android --service .service.WayspanForegroundService --mode overnight` across OEM matrix |
| Apple Developer Distribution signing, App Store Connect upload & App Review | **PENDING STORE SUBMISSION** | Follow `docs/store-readiness/app-store-submission.md` (sign with Apple Distribution cert, test StoreKit sandbox, submit with Demo Mode notes) |
| Google Play signed `.aab` upload, Data Safety / FGS video & 14-day closed test (`>=12` testers) | **PENDING STORE SUBMISSION** | Follow `docs/store-readiness/play-data-safety.md` (upload signed release `.aab`, run 14-day closed testing across OEM cohort) |
