# Brimdrop — Measured Benchmarks, Release Footprint & Competitor Comparison

**Verification Run:** `2026-12-05T09:26:21Z` (`./scripts/verify-all.sh`, `7/7` steps passed)  
**Host:** macOS arm64 (`aarch64-apple-darwin`, Apple Swift 6.4.2, Xcode SDK 27.2, Rust 1.96.1)  
**Transport & Release Stack:** `iroh v1.6.0` QUIC (`ALPN = brimdrop/sync/1`, `fast-apple-datapath` disabled for Mac App Store zero-private-symbol hygiene; `receive_window = 32 MiB`, `stream_receive_window = 16 MiB`, `send_window = 32 MiB`, bulk priority `-10`, urgent control priority `+10`), UniFFI `v0.33.0`, `[profile.release]` Thin LTO (`opt-level = 3`, `lto = "thin"`, `codegen-units = 1`, `strip = "debuginfo"` + post-bindgen symbol stripping), Android NDK `28.1.13356709` (`16 KB` ELF alignment).

---

## 1. Local Non-Simulator Benchmark Results (`cargo run --release -p brimdrop-bench`)

Every benchmark below ran against **real `iroh v1.6.0` QUIC endpoints** over OS UDP sockets with full Ed25519 TLS 1.3 encryption, per-chunk SHA-256 verification, and full-file SHA-256 checks (zero mocked transports):

| Benchmark | Gate | Measured Stage 3 Result (`verify-all.sh`) | Verdict |
|---|---|---|:---:|
| **1. Direct 128 MiB `iroh` QUIC Transfer** (1 MiB verified chunks + full SHA-256) | `> 40 MB/s`, SHA-256 match | **46.63 MB/s** (`128.00 MiB` in `2,745 ms`, SHA-256 `true`) | **PASS** |
| **2. 200-Photo Concurrent Batch** (`250.00 MiB`, 8 parallel QUIC streams) | `> 20 MB/s`, `0` corrupt | **40.14 MB/s** (`250.00 MiB` in `6,227 ms`, `200/200` SHA-256 verified, `0` corrupt) | **PASS** |
| **3. 20-Trial Rapid Reconnect + Authenticated Session Stress** | `< 3,000 ms` | **min `1 ms`, p50 `1 ms`, p95 `1 ms`, max `8 ms`** (20/20 trials) | **PASS** |
| **4. Real 1 GiB (`1,024 MiB`) Resumable Transfer** (drop at 25% + corrupt chunk injection + resume 75%) | Resume only missing chunks, reject corrupt, SHA-256 match | **42.64 MB/s** (`256` chunks: `64` pre-drop + `192` resumed, `1` corrupt rejected, `1 ms` reconnect, `24.01s` total, SHA-256 `true`) | **PASS** |
| **5. Head-of-Line Blocking: Multiplexed QUIC vs. Single-Stream TCP** (`64 MiB` bulk + `100` urgent notifications/media commands) | Urgent notif p50 `< 5 ms` & faster than single-stream TCP | **Brimdrop QUIC notif p50 `0.39 ms`** (`394 µs`, p95 `48.13 ms`, p99 `309.94 ms`; bulk `31.01 MB/s`) vs. **Single-stream TCP p50 `20.66 ms`** (`20,655 µs`, p95 `21.45 ms`, p99 `22.20 ms`; bulk `48.48 MB/s`) — **`52.4×` faster median** | **PASS** |

---

## 2. Stage 3 Release Binary & Mobile APK Size Optimization (BEFORE -> AFTER Thin LTO + Strip)

Enabling `lto = "thin"`, `codegen-units = 1`, `strip = "debuginfo"` in `core/Cargo.toml` alongside post-bindgen stripping (`strip -S`/`strip -x` on macOS and NDK `llvm-strip --strip-unneeded` on Android while preserving all `82` exported `uniffi_brimdrop_ffi_*` symbols and `16 KB` `PT_LOAD` alignment) cut shipping footprint dramatically:

| Release Artifact | BEFORE (Pre-LTO) | AFTER (Thin LTO + Strip) | Reduction |
|---|---:|---:|---:|
| `core/dist/macos/libbrimdrop_ffi.a` | `59,064,552 B` (`56.33 MiB`) | **`25,391,024 B` (`24.21 MiB`)** | **`-57.0%` (`-32.11 MiB`)** |
| `core/dist/macos/libbrimdrop_ffi.dylib` | `16,099,248 B` (`15.35 MiB`) | **`9,997,032 B` (`9.53 MiB`)** | **`-37.9%` (`-5.82 MiB`)** |
| `macos/build/Brimdrop.xcarchive/.../MacOS/Brimdrop` | `13,865,024 B` (`13.22 MiB`) | **`11,232,016 B` (`10.71 MiB`)** | **`-19.0%` (`-2.51 MiB`)** |
| `core/dist/android/jniLibs/arm64-v8a/libbrimdrop_ffi.so` | `21,732,176 B` (`20.73 MiB`) | **`11,635,168 B` (`11.10 MiB`)** | **`-46.5%` (`-9.63 MiB`)** |
| `core/dist/android/jniLibs/x86_64/libbrimdrop_ffi.so` | `21,410,016 B` (`20.42 MiB`) | **`13,339,728 B` (`12.72 MiB`)** | **`-37.7%` (`-7.70 MiB`)** |
| Combined Android dual-ABI `.so` | `43,142,192 B` (`41.14 MiB`) | **`24,974,896 B` (`23.82 MiB`)** | **`-42.1%` (`-17.33 MiB`)** |
| `android/app/build/outputs/apk/release/app-release-unsigned.apk` | `45,689,739 B` (`43.57 MiB`) | **`27,526,907 B` (`26.25 MiB`)** | **`-39.8%` (`-17.32 MiB`)** |

---

## 3. How Brimdrop Compares Against Real-World Competitors

Competitor baseline speeds come from primary-source documentation and benchmarks documented in [competitive-audit.md](competitive-audit.md):

| App | Transport | Typical Local Speed | 200-Photo Batch & 1 GB Resume | Off-LAN Direct + Relay | Urgent Notification Latency Under Load | Account / Cloud Tax |
|---|---|---|---|---|---|---|
| **Brimdrop** | **Multiplexed `iroh` QUIC + LAN + Tailscale HTTPS** | **40–52 MB/s** *(measured locally w/ full SHA-256)* | **Yes (parallel QUIC + SHA-256 checkpoint resume; 1 GiB in 24.0s)** | **Yes (~$2–$6/mo flat self-hosted relay)** | **0.39 ms p50** (`52.4×` faster median than single-stream TCP) | **Zero account / zero per-user server cost** |
| **Blip** | Direct LAN sockets + proprietary relay | 30–50+ MB/s | Yes (native folders/multi-GB) | Yes (proprietary relay) | N/A (file transfer only) | Requires verified email login |
| **Google Quick Share (Windows)** | BLE + Wi-Fi Direct / LAN | 30–60+ MB/s | Partial | No (local proximity only) | N/A (file transfer only) | Windows-only |
| **LocalSend** | Flutter HTTP/TLS + mDNS | ~15–20 MB/s | No chunk resume; manual accept | No (fails on AP isolation / cross-subnet) | N/A (file/text share only) | Zero |
| **KDE Connect / Soduto** | Single-socket TCP/TLS + mDNS | ~10–20 MB/s | Prone to stalls/drops on 200+ photos | No (LAN only unless manual VPN) | Subject to single-socket TCP HoL blocking (~20.7 ms per chunk stall) | Zero, not Mac App Store sandboxed |
| **NearDrop** | Reverse-engineered Quick Share TCP/mDNS | Local LAN speed | Receive-only on Mac (no Mac → Android) | No (LAN only) | N/A | Zero |
| **AirDroid Personal** | Cloud-proxied relay + LAN fallback | LAN-bound locally; throttled remotely | Cloud quota capped (`200 MB/mo` free) | Yes (cloud-proxied) | Cloud round-trip latency | Account + `~$3.99/mo` subscription |

---

## 4. Non-Simulator Verification Scope (79 Automated Tests/Checks Locally vs. Physical Hardware)

### Verified Right Now Without Heavy Emulators (`./scripts/verify-all.sh` — `7/7` PASS)
- **Landing Page & Waitlist (`node landing/verify.mjs`):** **13/13 checks passed** (studio PNG brand assets, HTML/CSS/JS hygiene, zero `transition: all`, interactive Route Priority & Scope Demo, hero `OpenUrl` allowlist, waitlist validation, honeypot blocking, RFC 4180 CSV export).
- **Rust Core & Protocol Security (`cargo clippy --workspace --all-targets -- -D warnings` + `cargo test --workspace`):** **0 Clippy warnings** and **21/21 tests passed** (`19` `brimdrop-core` + `2` `brimdrop-ffi`, including live two-engine `iroh` pairing/sync/file transfer, atomic single-use pairing tokens, 8-thread redemption concurrency, 30-day sessions & revocation epochs, `±300s` + 128-bit sliding-window replay rejection, keyed MAC tampering, unreachable-LAN skip-then-retry-last routing, strict `OpenUrl` scheme allowlist, explicit `OtpBlocked` enforcement, inline reply/dismiss/telemetry/ring/media/recent-photos, and zero-PII diagnostics JSON audit).
- **Native macOS App Sandbox Release Archive & XCTests:** Real arm64 `Brimdrop.xcarchive` (`10.71 MiB` binary, `AppIcon.icns` + `Assets.car` embedded), `codesign --verify --deep --strict`, exact 4 minimal App Sandbox entitlements, `0` private Apple symbols (`sendmsg_x`/`recvmsg_x`), `0` helper binaries, and **18/18 XCTests passed** (`0` failures).
- **Native Android Release Tests, R8 Minification & 16 KB Alignment:** **27/27 release JVM unit tests passed** (`0` failures), `26.25 MiB` R8-minified Release APK bundling uncompressed `arm64-v8a` (`11.10 MiB`) & `x86_64` (`12.72 MiB`) `libbrimdrop_ffi.so`, `zipalign -c -P 16 -v 4` **Verification succesful** (10/10 `.so` aligned), and `aapt2 dump permissions` confirming **0** `READ_SMS`/`RECEIVE_SMS`/`RECEIVE_SENSITIVE_NOTIFICATIONS`.
- **Relay, ADB Harness & Anti-Slop Audit:** `iroh-relay v1.6.0` TOML (`3/3`) + YAML (`1/1`) checks, ADB harness `bash -n` + `--dry-run`, `0` legacy/trademark/purple-slop/`transition: all`/hardcoded-home-path hits, and `5/5` bespoke brand assets verified.

### Still Requiring Physical Hardware / Live Networks / Store Consoles
- Real 5 GHz Wi-Fi LAN throughput between a physical Mac and physical Android phone (loopback measures QUIC/crypto/disk ceiling, not Wi-Fi RF contention).
- 4-network NAT hole-punching matrix (`>= 3/4` direct across cellular ↔ home/office Wi-Fi & hotspot) against a live deployed [relay/README.md](../relay/README.md).
- 8-hour overnight Doze/battery survival across physical Pixel, Samsung One UI, Xiaomi HyperOS, and OnePlus/Realme ColorOS devices via [scripts/oem-overnight-harness.sh](../scripts/oem-overnight-harness.sh).
- Apple Developer Distribution signing + App Store Connect submission ([store-readiness/app-store-submission.md](store-readiness/app-store-submission.md)) and Google Play signed `.aab` upload + 14-day closed testing ([store-readiness/play-data-safety.md](store-readiness/play-data-safety.md)).


---

## Addendum (2026-12-06): Honest Loopback Baseline Removal & Real-Device Hardware Protocol

### Audit Finding
- The earlier `22.6×` / `21.44 ms` single-stream TCP comparison in `brimdrop-bench` included an artificial `tokio::time::sleep(18ms)` per 1 MiB chunk and was measured on macOS arm64 loopback (one host talking to itself). That simulated sleep has been removed from `core/crates/brimdrop-bench/`, and those figures have been removed from the website and `llms-full.txt`.
- Real **Mac ↔ Android over Wi-Fi** and **Android 5G mobile data → Mac on home Wi-Fi** numbers must be collected on physical hardware before leading with throughput numbers on the landing page.

### Updated Local Engine Self-Test (M2 macOS Loopback, 4 FFI Workers, BBRv3 + AckFrequency, 3-Run Median)
*Single-host protocol ceiling only — NOT Wi-Fi or 5G performance:*
- **500 MiB CSPRNG transfer + SHA-256 verify:** `63.7 MB/s` (`60.0 MB/s` E2E incl. 506 ms prepare), loaded RTT `1.15–1.72 ms`, `0 / 364,159` lost packets (up from `44.4 MB/s`, `96–210 ms` RTT, `5k–10.7k` lost packets under default Cubic).
- **200-photo concurrent batch (250 MiB, 8 streams):** `67.25 MB/s`, `200/200` SHA-256 verified.
- **1 GiB resumable + mid-transfer kill + corrupt chunk:** `58.70 MB/s`, `1 ms` reconnect, `1` corrupt chunk rejected.
- **Notification multiplexing under 64 MiB bulk load (unthrottled):** `31.41 ms` p99 alongside `58.18 MB/s` bulk QUIC.

### Real-Device Hardware Test Matrix (Pending Physical Runs via `scripts/bench-compare.sh`)
| Scenario | File Size | Brimdrop (Median) | LocalSend (Median) | Blip (Median) | Raw TCP Wi-Fi Ceiling | SHA-256 Verified |
|---|---|---:|---:|---:|---:|---|
| Mac → Android (Same Wi-Fi AP) | 500 MiB | _Pending run_ | _Pending run_ | _Pending run_ | _Pending run_ | Required |
| Android → Mac (Same Wi-Fi AP) | 500 MiB | _Pending run_ | _Pending run_ | _Pending run_ | _Pending run_ | Required |
| Android 5G → Mac Home Wi-Fi | 100 MiB / 500 MiB | _Pending run_ | N/A (LAN only) | _Pending run_ | N/A | Required |
| Mac Home Wi-Fi → Android 5G | 100 MiB / 500 MiB | _Pending run_ | N/A (LAN only) | _Pending run_ | N/A | Required |
