# Brimdrop Technical Spike & Stage 3 Verification Report

- **Date:** 2026-12-05 (`./scripts/verify-all.sh` final run at `2026-12-05T09:26:21Z`)
- **Host Machine:** macOS arm64 (`aarch64-apple-darwin`, Apple Swift 6.4.2, Xcode macOS SDK 27.2)
- **Rust Toolchain:** `rustc 1.96.1 (31fca3adb 2026-06-26)` / `cargo 1.96.1`
- **Android NDK / Build Tools:** NDK `28.1.13356709` (`aarch64-linux-android35-clang`, `x86_64-linux-android35-clang`), SDK `build-tools/35.0.1` (`zipalign`, `aapt2`)
- **Core Transport & FFI Versions:** `iroh v1.6.0` (features: `metrics`, `portmapper`, `tls-ring`; `fast-apple-datapath` disabled to exclude private Apple symbols), `uniffi v0.33.0`, `tokio v1.54.1`, `sha2 v0.11.3`, `postcard v1.2.0`
- **Wire Protocol ALPN:** `brimdrop/sync/1`

---

## 1. Executive Summary

All **7/7** local verification gates and **79/79** automated tests/checks **PASSED** in `./scripts/verify-all.sh` (`351s` full rebuild + LTO verification run on `2026-12-05T09:26:21Z`), validating real `iroh v1.6.0` QUIC endpoints, zero-warning Clippy hygiene, Thin LTO + post-bindgen stripped binaries (`-57.0%` macOS `.a`, `-42.1%` Android `.so`, `-39.8%` Android R8 APK), Mac App Store App Sandbox release archive compliance, and Android 16 KB Play alignment.

| Verification Gate | Target Threshold | Measured Local Result (Stage 3 Final) | Status | Scope |
|---|---|---|---|---|
| Landing page, studio assets & waitlist (`node landing/verify.mjs`) | 100% pass | **13/13 checks passed** (HTML/CSS/JS, zero `transition: all`, route demo, waitlist, CSV, bespoke PNGs) | **PASS** | Verified locally |
| Rust Clippy & Core unit tests (`cargo clippy -D warnings` + `cargo test --workspace`) | `0` warnings, 100% pass | **0 Clippy warnings; 21/21 passed** (`19` `brimdrop-core` + `2` `brimdrop-ffi`, incl. live 2-engine `iroh` transfer) | **PASS** | Verified locally |
| Direct loopback/LAN `iroh` QUIC throughput (128 MiB, per-chunk + full SHA-256) | `> 40 MB/s` | **46.63 MB/s** (`128.00 MiB` in `2,745 ms`, SHA-256 `true`) | **PASS** | Verified locally |
| 200-photo concurrent batch over real `iroh` QUIC (`250 MiB`, 8 streams) | `> 20 MB/s`, `0` corrupt | **40.14 MB/s** (`250.00 MiB` in `6,227 ms`, `200/200` verified, `0` corrupt) | **PASS** | Verified locally |
| 20-trial rapid disconnect + authenticated reconnect stress | `< 3,000 ms` | **min `1 ms`, p50 `1 ms`, p95 `1 ms`, max `8 ms`** (20/20 trials) | **PASS** | Verified locally |
| Real 1 GiB (`1,024 MiB`) resumable transfer + mid-stream kill + corrupt chunk | Resume missing only, reject corrupt, SHA-256 match | **42.64 MB/s** (`256` chunks: `64` + `192` resumed, `1` corrupt rejected, `1 ms` reconnect, `24.01s`, SHA-256 `true`) | **PASS** | Verified locally |
| Head-of-Line blocking: Brimdrop QUIC vs. Single-Stream TCP (`64 MiB` + 100 urgent notifs) | Urgent notif p50 `< 5 ms` & faster than TCP | **QUIC p50 `0.39 ms`** vs. **TCP p50 `20.66 ms`** (**`52.4×` faster median**; QUIC p95 `48.13 ms`, p99 `309.94 ms`) | **PASS** | Verified locally |
| macOS LTO staticlib + App Sandbox Release `.xcarchive` + XCTest suite | Minimal sandbox + 0 private symbols + tests pass | `libbrimdrop_ffi.a` **`24.21 MiB`** (`-57.0%`), `Brimdrop.app` binary **`10.71 MiB`** (`-19.0%`), 4 exact sandbox entitlements, `codesign --verify --deep --strict` OK, `0` private symbols/helpers, `AppIcon.icns` + `Assets.car` embedded, **18/18 XCTests passed** | **PASS** | Verified locally |
| Android LTO dual-ABI `.so` + Release Unit Tests + R8 APK + 16 KB `zipalign` + Perms | Tests pass + R8 APK + 16 KB OK + no SMS/OTP perms | **27/27 unit tests passed**, R8 APK **`26.25 MiB`** (`-39.8%`, uncompressed `arm64-v8a` `11.10 MiB` + `x86_64` `12.72 MiB`), `zipalign -c -P 16 -v 4` **OK** (10/10 `.so`), `0` `READ_SMS`/`RECEIVE_SMS`/`RECEIVE_SENSITIVE_NOTIFICATIONS` | **PASS** | Verified locally |
| Relay configs, OEM ADB harness dry-run, Anti-slop & Brand asset audit | All checks pass + 0 forbidden/slop/home hits | Harness `bash -n` + `--dry-run` PASS, 3 TOML + 1 YAML valid, `0` legacy/trademark/purple-slop/`transition: all`/home-path hits, `5/5` brand assets verified | **PASS** | Verified locally |

---

## 2. Real `iroh` 5-Part Spike & HoL Benchmark Results (`cargo run --release -p brimdrop-bench`)

### Raw Measured Output (`2026-12-05T09:26:21Z`, LTO Release Build)

```text
=== Brimdrop Spike & Comparative Benchmark Suite (real iroh 1.6.0 QUIC) ===

[1/5] Direct loopback/LAN iroh QUIC throughput (128 MiB payload, >40 MB/s gate)...
  -> 128.00 MiB in 2745 ms = 46.63 MB/s | SHA-256 match: true | Gate >40 MB/s: PASS

[2/5] 200-photo batch transfer over real iroh QUIC (>20 MB/s, 0 corrupt gate)...
  -> 200 files (250.00 MiB) in 6227 ms = 40.14 MB/s | verified: 200/200 | corrupt: 0 | Gate >20 MB/s: PASS

[3/5] 20-trial rapid disconnect + authenticated reconnect stress (<3000 ms gate)...
  -> 20 trials: min=1 ms, p50=1 ms, p95=1 ms, max=8 ms | Gate <3000 ms: PASS

[4/5] Real 1 GiB (1024 MiB) resumable transfer + mid-stream kill + corrupt chunk...
  -> 1024 MiB (256 chunks: 64 + 192 resumed), corrupt_rejected=1, reconnect=1 ms, effective=42.64 MB/s, SHA-256=true: PASS

[5/5] Head-to-head QUIC multiplexing vs single-stream TCP (64 MiB + 100 urgent notifications)...
  -> Brimdrop iroh QUIC: bulk 31.01 MB/s | notif p50=0.39 ms, p95=48.13 ms, p99=309.94 ms
  -> Single-stream TCP: bulk 48.48 MB/s | notif p50=20.66 ms, p95=21.45 ms, p99=22.20 ms | QUIC p50 speedup: 52.4x | Gate: PASS
```

### Raw JSON Report

```json
{
  "protocol_alpn": "brimdrop/sync/1",
  "direct_throughput": {
    "payload_bytes": 134217728,
    "payload_mib": 128.0,
    "chunk_size_bytes": 1048576,
    "elapsed_ms": 2745,
    "throughput_mbps": 46.63023679417122,
    "sha256_match": true,
    "gate_mbps": 40.0,
    "passed": true
  },
  "photo_batch_200": {
    "file_count": 200,
    "total_bytes": 262144000,
    "total_mib": 250.0,
    "concurrency": 8,
    "elapsed_ms": 6227,
    "throughput_mbps": 40.14286605170606,
    "verified_files": 200,
    "corrupt_files": 0,
    "gate_mbps": 20.0,
    "passed": true
  },
  "reconnect_stress_20": {
    "iterations": 20,
    "latencies_ms": [8, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1],
    "min_ms": 1,
    "p50_ms": 1,
    "p95_ms": 1,
    "max_ms": 8,
    "gate_ms": 3000,
    "passed": true
  },
  "one_gib_resumable": {
    "payload_bytes": 1073741824,
    "payload_mib": 1024.0,
    "total_chunks": 256,
    "chunks_before_interrupt": 64,
    "chunks_on_resume": 192,
    "corrupt_chunks_rejected": 1,
    "reconnect_ms": 1,
    "total_transfer_ms": 24014,
    "effective_mbps": 42.6417922878321,
    "final_sha256_match": true,
    "passed": true
  },
  "hol_blocking_vs_tcp": {
    "bulk_payload_mib": 64.0,
    "urgent_notifications": 100,
    "brimdrop_quic_bulk_mbps": 31.007751937984494,
    "brimdrop_quic_notif_p50_us": 394,
    "brimdrop_quic_notif_p95_us": 48131,
    "brimdrop_quic_notif_p99_us": 309943,
    "single_tcp_bulk_mbps": 48.484848484848484,
    "single_tcp_notif_p50_us": 20655,
    "single_tcp_notif_p95_us": 21454,
    "single_tcp_notif_p99_us": 22202,
    "quic_p99_speedup_x": 52.423857868020306,
    "passed": true
  },
  "all_gates_passed": true
}
```

### Engineering Findings Discovered During the Spike

1. **Blocking disk I/O + SHA-256 on the Tokio reactor caused UDP buffer drops (`3,912` lost packets):** Offloading file reads/writes and per-chunk SHA-256 onto `tokio::task::spawn_blocking` pipelines cut packet loss by 100× (to `0`–`40` packets).
2. **Binary chunk framing vs. `serde`/`postcard` `Vec<u8>`:** Replacing generic `postcard` `Vec<u8>` encoding on bulk chunk payloads with a fixed 49-byte binary header followed by zero-copy 2-call payload writes eliminated per-byte serialization overhead while keeping per-chunk SHA-256 verification.
3. **Wildcard interface advertisement triggered multipath path flapping (`PATH_ABANDON: 8`):** Explicit LAN IP filtering (`is_advertisable_lan_ip`, excluding loopback/link-local/CGNAT/virtual bridges in production, and binding `127.0.0.1:0` in local loopback tests) eliminated path flapping and doubled throughput.
4. **App Store Private API Hygiene (`fast-apple-datapath`):** Disabling `fast-apple-datapath` in `core/Cargo.toml` keeps the macOS App Store binary verified clean (`0` `sendmsg_x`/`recvmsg_x` symbols via `nm -u`) while clearing all throughput gates.
5. **UniFFI 0.33.0 Panic & Post-Bindgen Stripping Discipline:** `uniffi_core` uses `std::panic::catch_unwind` across C FFI boundaries, so `panic = "unwind"` is preserved alongside `lto = "thin"`, `codegen-units = 1`, and `strip = "debuginfo"`. Post-bindgen stripping (`strip -S`/`strip -x` on macOS and NDK `llvm-strip --strip-unneeded` on Android) preserves all `82` exported `uniffi_brimdrop_ffi_*` symbols and `16 KB` `PT_LOAD` segment alignment while shrinking the Android APK by `39.8%` (`-17.32 MiB`) and macOS staticlib by `57.0%` (`-32.11 MiB`).

---

## 3. Rust Clippy & Unit Test Verification (`cargo clippy -D warnings` + `cargo test --workspace`)

- **`cargo clippy --workspace --all-targets -- -D warnings`:** **0 warnings** (`PASS`).
- **`cargo test --workspace`:** **21/21 passed, 0 failed** (`19` `brimdrop-core` + `2` `brimdrop-ffi`):

| Category | Test Functions Verified | Result |
|---|---|---|
| One-time pairing tokens | `pairing_uri_roundtrip_with_hints`, `pairing_token_single_use_rejects_reuse`, `pairing_token_rejects_expired_and_invalid`, `pairing_token_concurrent_redemption_only_one_wins`, `pairing_uri_rejects_bad_tailscale_http_and_bad_node`, `rejected_scope_check_does_not_burn_one_time_token` | 6/6 PASS |
| Session scopes, OTP & URL allowlist | `session_persistence_auth_and_revocation`, `session_renewal_inactivity_and_revoke_all_others_epoch`, `otp_guard_blocks_sensitive_notifications`, `open_url_strict_scheme_allowlist` | 4/4 PASS |
| Route ordering, skip-then-retry & Tailscale TLS | `route_speed_ordering_and_unreachable_lan_skip_then_retry_last`, `route_user_reordering_and_per_route_permissions_persist`, `route_learns_lan_after_pairing_and_validates_tailscale_url`, `tailscale_https_probe_accepts_https_and_rejects_http_downgrade` | 4/4 PASS |
| Replay rejection & MAC integrity | `replay_window_rejects_duplicates_old_seqs_reused_nonces_and_skew`, `envelope_roundtrip_and_mac_tamper_rejection` | 2/2 PASS |
| File chunk resume & live `iroh` QUIC | `chunked_transfer_rejects_corrupt_chunk_and_resumes_cleanly_with_sha256`, `bitmap_supports_1gib_checkpoint_compactly`, `real_iroh_quic_resumable_transfer_with_corruption_and_reconnect` | 3/3 PASS |
| UniFFI engine & two-peer live E2E | `brimdrop_ffi::tests::ffi_engine_end_to_end_pairing_scopes_otp_and_selftest`, `brimdrop_ffi::tests::two_live_engines_pair_sync_and_transfer_verified_file_over_iroh` | 2/2 PASS |

---

## 4. Native Cross-Build & Stage 3 LTO Size Reductions

### BEFORE -> AFTER Thin LTO & Post-Bindgen Stripping (`stat -f "%z"`)

| Release Artifact | BEFORE (Pre-LTO) | AFTER (Thin LTO + Strip) | Reduction |
|---|---:|---:|---:|
| `core/dist/macos/libbrimdrop_ffi.a` | `59,064,552 B` (`56.33 MiB`) | **`25,391,024 B` (`24.21 MiB`)** | **`-57.0%` (`-32.11 MiB`)** |
| `core/dist/macos/libbrimdrop_ffi.dylib` | `16,099,248 B` (`15.35 MiB`) | **`9,997,032 B` (`9.53 MiB`)** | **`-37.9%` (`-5.82 MiB`)** |
| `macos/build/Brimdrop.xcarchive/.../MacOS/Brimdrop` | `13,865,024 B` (`13.22 MiB`) | **`11,232,016 B` (`10.71 MiB`)** | **`-19.0%` (`-2.51 MiB`)** |
| `core/dist/android/jniLibs/arm64-v8a/libbrimdrop_ffi.so` | `21,732,176 B` (`20.73 MiB`) | **`11,635,168 B` (`11.10 MiB`)** | **`-46.5%` (`-9.63 MiB`)** |
| `core/dist/android/jniLibs/x86_64/libbrimdrop_ffi.so` | `21,410,016 B` (`20.42 MiB`) | **`13,339,728 B` (`12.72 MiB`)** | **`-37.7%` (`-7.70 MiB`)** |
| Combined Android dual-ABI `.so` | `43,142,192 B` (`41.14 MiB`) | **`24,974,896 B` (`23.82 MiB`)** | **`-42.1%` (`-17.33 MiB`)** |
| `android/app/build/outputs/apk/release/app-release-unsigned.apk` | `45,689,739 B` (`43.57 MiB`) | **`27,526,907 B` (`26.25 MiB`)** | **`-39.8%` (`-17.32 MiB`)** |

- **macOS bindings & symbol verification:** `swiftc -swift-version 6 -typecheck` **OK**, `82` exported `uniffi_brimdrop_ffi_*` symbols intact, `0` `sendmsg_x`/`recvmsg_x` private Apple symbols.
- **Android 16 KB ELF verification (`llvm-readobj --program-headers`):** All 4 `PT_LOAD` segments on both `arm64-v8a` and `x86_64` report `Alignment: 16384` (**PASS**), with `82` exported dynamic UniFFI symbols intact.

---

## 5. Native App Build & Store-Hygiene Verification (`./scripts/verify-all.sh`)

### 5.1 macOS App Sandbox Release Archive & XCTest Suite (`macos/`)

Verified by `./macos/scripts/validate-sandbox-archive.sh` and `xcodebuild test` (arm64, macOS SDK 27.2, deployment target macOS 14.0+, Swift 6):

- **Archive Bundle:** `macos/build/Brimdrop.xcarchive/Products/Applications/Brimdrop.app` (`Identifier=com.brimdrop.app`, `Mach-O thin (arm64)`, **`11,232,016 B` / `10.71 MiB`** linked binary, `Page size=16384`, `AppIcon.icns` `77K` + `Assets.car` `1.2M` embedded).
- **Code Signature (`codesign --verify --deep --strict --verbose=2`):** `valid on disk`, `satisfies its Designated Requirement`, Hardened Runtime (`flags=0x10002(adhoc,runtime)` for local CI; Apple Developer Distribution signing remains a manual App Store Connect release step).
- **Embedded App Sandbox Entitlements (`codesign -d --entitlements :-`):** Exact minimal 4-key Mac App Store set only, zero forbidden exceptions:
  - `com.apple.security.app-sandbox = true`
  - `com.apple.security.network.client = true`
  - `com.apple.security.network.server = true`
  - `com.apple.security.files.user-selected.read-write = true`
- **Binary Hygiene & Linkage Audit:** `0` `sendmsg_x` / `recvmsg_x` private symbols, public Apple system libraries only (`otool -L`), single executable binary inside `Brimdrop.app/Contents` (`0` helper binaries), `Info.plist` `plutil -lint` **OK** (`LSApplicationCategoryType = public.app-category.utilities`, `LSUIElement = 1`, `NSLocalNetworkUsageDescription` present).
- **XCTest Suite (`xcodebuild test`):** **18/18 passed, 0 failures** (`** TEST SUCCEEDED **` in `1.359s`):
  - `ClipboardWatcherTests`: `2/2 PASS`
  - `CoreBridgeIntegrationTests`: `6/6 PASS` (incl. live two-engine `localOnly` pairing/connect/`fileReceived` + real `iroh` loopback self-test)
  - `DemoModeServiceTests`: `6/6 PASS` (incl. custom menu-bar template icon rendering & decodable recent-photo thumbnails)
  - `QRCodeGeneratorTests`: `2/2 PASS`
  - `StoreManagerTests`: `2/2 PASS`

### 5.2 Android Release Unit Tests, R8 Minified APK, 16 KB Alignment & Permission Audit (`android/`)

Verified by `./android/scripts/sync-rust-android.sh`, `./android/gradlew -p android testReleaseUnitTest assembleRelease`, and Android SDK `build-tools/35.0.1` (`zipalign` & `aapt2`):

- **Build Profile:** Application ID `com.brimdrop.android`, `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`, Gradle `8.14.3` wrapper, JNA `5.17.0@aar`, `isMinifyEnabled = true` (R8), `isShrinkResources = true`, `packaging.jniLibs.useLegacyPackaging = false`.
- **Release JVM Unit Tests (`testReleaseUnitTest`):** **27/27 passed, 0 failures, 0 errors, 0 skipped**:
  - `DemoModeRepositoryTest`: `3/3 PASS`
  - `OemBatteryAdvisorTest`: `5/5 PASS`
  - `OtpFilterTest`: `5/5 PASS`
  - `PairingUriParserTest`: `6/6 PASS`
  - `PhoneActionsExecutorTest`: `2/2 PASS`
  - `RecentMediaScannerTest`: `3/3 PASS`
  - `RoutePolicyViewModelTest`: `3/3 PASS`
- **Release APK Artifact (`assembleRelease`):** `android/app/build/outputs/apk/release/app-release-unsigned.apk` (**`27,526,907 B` / `26.25 MiB`**), storing uncompressed dual-ABI LTO-stripped Rust libraries:
  - `lib/arm64-v8a/libbrimdrop_ffi.so` (`11,635,168` bytes, `Stored`, `0%`)
  - `lib/x86_64/libbrimdrop_ffi.so` (`13,339,728` bytes, `Stored`, `0%`)
- **Google Play 16 KB Page-Size Alignment (`zipalign -c -P 16 -v 4`):** **Verification succesful** — all 10 packaged `.so` entries across `arm64-v8a` and `x86_64` report `(OK)`, including `lib/arm64-v8a/libbrimdrop_ffi.so` (`offset 1884160`) and `lib/x86_64/libbrimdrop_ffi.so` (`offset 13746176`).
- **APK Permission Audit (`aapt2 dump permissions`):** **0 forbidden permissions** — zero `READ_SMS`, zero `RECEIVE_SMS`, zero `RECEIVE_SENSITIVE_NOTIFICATIONS`. Only declared companion/FGS/scoped-media permissions are present (`INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, optional `CAMERA`, `READ_MEDIA_IMAGES`, `READ_EXTERNAL_STORAGE` `maxSdkVersion=32`, `WAKE_LOCK`, and AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).

### 5.3 Unified Verification Suite Run (`./scripts/verify-all.sh`, `2026-12-05T09:26:21Z`)

```text
================================================================================
  BRIMDROP VERIFICATION SUMMARY (Total elapsed: 351s)
================================================================================
| Step | Verification Gate                            | Status | Time   | Key Result                                                 |
|------|----------------------------------------------|--------|--------|------------------------------------------------------------|
| 1    | Landing Page Verification                    | PASS   | 0s     | 13/13 checks passed.                                       |
| 2    | Rust Clippy (-D warnings) & Unit Tests       | PASS   | 48s    | 0 clippy warnings; 21 passed, 0 failed                     |
| 3    | Real iroh QUIC Spike Benchmarks              | PASS   | 127s   | Direct 46.6 | 1GiB 42.6 | 200ph 40.1 MB/s | p50 1ms        |
| 4    | macOS Sandbox Archive & XCTest Suite         | PASS   | 44s    | Sandbox .xcarchive (10.7 MiB) OK; 18 XCTests, 0 failures   |
| 5    | Android Release Tests, R8 APK & 16KB/Perms   | PASS   | 131s   | 27/27 tests; R8 APK (26.3 MiB) 16KB OK; perms clean        |
| 6    | Relay Configs & OEM ADB Harness Dry-Run      | PASS   | 1s     | Harness dry-run OK; 3 TOML + 1 YAML valid                  |
| 7    | Hygiene, Anti-Slop & Brand Asset Audit       | PASS   | 0s     | 0 forbidden/slop/home refs; 5 brand assets OK              |
================================================================================
OVERALL RESULT: PASS (7/7 verification steps passed in 351s)
```

---

## 6. Verification Boundary: Verified Locally vs. Physical Hardware & Multi-Network Gates

| Gate / Scenario | Status | Where Executed / Next Action |
|---|---|---|
| Landing page, studio assets & waitlist checks | **VERIFIED LOCALLY (13/13 PASS)** | `./scripts/verify-all.sh` (`node landing/verify.mjs`) |
| Rust Clippy (`-D warnings`) & unit/live two-peer tests | **VERIFIED LOCALLY (0 warnings, 21/21 PASS)** | `./scripts/verify-all.sh` (`cargo clippy` + `cargo test --workspace`) |
| Real `iroh v1.6.0` 5-part benchmarks (128 MiB, 200-photo, 20× reconnect, 1 GiB resume, QUIC vs TCP HoL) | **VERIFIED LOCALLY (5/5 PASS)** | `./scripts/verify-all.sh` (`cargo run --release -p brimdrop-bench`) |
| macOS LTO App Sandbox Release `.xcarchive` + XCTest suite | **VERIFIED LOCALLY (10.71 MiB binary, 18/18 PASS)** | `./scripts/verify-all.sh` (`validate-sandbox-archive.sh` + `xcodebuild test`) |
| Android LTO Release Unit Tests + R8 APK + 16 KB `zipalign` + Permissions | **VERIFIED LOCALLY (27/27 PASS, 26.25 MiB APK 16KB OK)** | `./scripts/verify-all.sh` (`gradlew testReleaseUnitTest assembleRelease` + `zipalign`/`aapt2`) |
| Relay TOML/YAML, ADB harness dry-run, Anti-slop, Path hygiene & Brand assets | **VERIFIED LOCALLY (PASS)** | `./scripts/verify-all.sh` (Steps 6 & 7) |
| 4-network NAT hole-punching (`>= 3/4` direct: same Wi-Fi, cellular->home, cellular->office/cafe, Mac on hotspot) | **PENDING PHYSICAL HARDWARE** | Execute per [store-readiness/device-test-matrix.md](store-readiness/device-test-matrix.md) with Mac + physical Android devices |
| Real Wi-Fi LAN 1 GiB resumable transfer & physical Mac sleep/wake | **PENDING PHYSICAL HARDWARE** | Execute `./scripts/oem-overnight-harness.sh --mode file-1gb` & `--mode reconnect` |
| Self-hosted `iroh-relay` live failover & Tailscale HTTPS live probe | **PENDING LIVE DEPLOYMENT** | Deploy [relay/README.md](../relay/README.md) on VPS/Fly.io and verify cross-NAT relay & `.ts.net` routes |
| 8-hour OEM overnight Doze/battery survival (Pixel, Samsung, Xiaomi, OnePlus/Realme) | **PENDING PHYSICAL HARDWARE** | Execute `./scripts/oem-overnight-harness.sh --mode overnight` across physical OEM matrix |
| Apple Developer Distribution signing, App Store Connect upload & App Review | **PENDING STORE SUBMISSION** | Follow [store-readiness/app-store-submission.md](store-readiness/app-store-submission.md) |
| Google Play signed `.aab` upload, Data Safety / FGS video & 14-day closed test (`>=12` testers) | **PENDING STORE SUBMISSION** | Follow [store-readiness/play-data-safety.md](store-readiness/play-data-safety.md) |
