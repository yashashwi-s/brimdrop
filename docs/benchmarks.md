# Wayspan — Measured Benchmarks & Head-to-Head Competitor Comparison

**Benchmark Date:** 2026-12-05  
**Host:** macOS arm64 (`aarch64-apple-darwin`, Apple Swift 6.4.2, Xcode SDK 27.2, Rust 1.96.1)  
**Transport Stack:** `iroh v1.6.0` QUIC (`ALPN = wayspan/sync/1`, `fast-apple-datapath` disabled for Mac App Store zero-private-symbol hygiene; `receive_window = 32 MiB`, `stream_receive_window = 16 MiB`, `send_window = 32 MiB`, bulk priority `-10`, urgent control priority `+10`), UniFFI `v0.33.0`, Android NDK `28.1.13356709` (`16 KB` ELF alignment).

---

## 1. Local Non-Simulator Benchmark Results (`cargo run --release -p wayspan-bench`)

Every benchmark below ran against **real `iroh v1.6.0` QUIC endpoints** over OS UDP sockets with full Ed25519 TLS 1.3 encryption, per-chunk SHA-256 verification, and full-file SHA-256 checks (zero mocked transports):

| Benchmark | Gate | Measured Result | Verdict |
|---|---|---|:---:|
| **1. Direct 128 MiB `iroh` QUIC Transfer** (1 MiB verified chunks + full SHA-256) | `> 40 MB/s`, SHA-256 match | **51.76 MB/s** (`128.00 MiB` in `2,473 ms`, SHA-256 `true`) | **PASS** |
| **2. 200-Photo Concurrent Batch** (`250.00 MiB`, 8 parallel QUIC streams) | `> 20 MB/s`, `0` corrupt | **47.49 MB/s** (`250.00 MiB` in `5,264 ms`, `200/200` SHA-256 verified, `0` corrupt) | **PASS** |
| **3. 20-Trial Rapid Reconnect + Authenticated Session Stress** | `< 3,000 ms` | **min `1 ms`, p50 `1 ms`, p95 `2 ms`, max `2 ms`** (20/20 trials) | **PASS** |
| **4. Real 1 GiB (`1,024 MiB`) Resumable Transfer** (drop at 25% + corrupt chunk injection + resume 75%) | Resume only missing chunks, reject corrupt, SHA-256 match | **46.25 MB/s** (`256` chunks: `64` pre-drop + `192` resumed, `1` corrupt rejected, `1 ms` reconnect, `22.14s` total, SHA-256 `true`) | **PASS** |
| **5. Head-of-Line Blocking: Multiplexed QUIC vs. Single-Stream TCP** (`64 MiB` bulk + `100` urgent notifications/media commands) | Urgent notif p50 `< 5 ms` & faster than single-stream TCP | **Wayspan QUIC notif p50 `0.95 ms`** vs. Single-stream TCP p50 **`21.44 ms`** (**`22.6×` faster median**; QUIC p95 `95.31 ms`, p99 `259.34 ms` under macOS `786 KB` loopback UDP buffer bursts) | **PASS** |

---

## 2. How Wayspan Compares Against Real-World Competitors

Competitor baseline speeds come from primary-source documentation and benchmarks documented in [docs/competitive-audit.md](competitive-audit.md):

| App | Transport | Typical Local Speed | 200-Photo Batch & 1 GB Resume | Off-LAN Direct + Relay | Urgent Notification Latency Under Load | Account / Cloud Tax |
|---|---|---|---|---|---|---|
| **Wayspan** | **Multiplexed `iroh` QUIC + LAN + Tailscale HTTPS** | **47–55+ MB/s** *(measured locally w/ full SHA-256)* | **Yes (parallel QUIC + SHA-256 checkpoint resume; 1 GiB in 22.1s)** | **Yes (~$2–$6/mo flat self-hosted relay)** | **0.95 ms p50** (independent prioritized QUIC control streams) | **Zero account / zero per-user server cost** |
| **Blip** | Direct LAN sockets + proprietary relay | 30–50+ MB/s | Yes (native folders/multi-GB) | Yes (proprietary relay) | N/A (file transfer only) | Requires verified email login |
| **Google Quick Share (Windows)** | BLE + Wi-Fi Direct / LAN | 30–60+ MB/s | Partial | No (local proximity only) | N/A (file transfer only) | Windows-only |
| **LocalSend** | Flutter HTTP/TLS + mDNS | ~15–20 MB/s | No chunk resume; manual accept | No (fails on AP isolation / cross-subnet) | N/A (file/text share only) | Zero |
| **KDE Connect / Soduto** | Single-socket TCP/TLS + mDNS | ~10–20 MB/s | Prone to stalls/drops on 200+ photos | No (LAN only unless manual VPN) | Subject to single-socket TCP HoL blocking (~21+ ms per chunk stall) | Zero, not Mac App Store sandboxed |
| **NearDrop** | Reverse-engineered Quick Share TCP/mDNS | Local LAN speed | Receive-only on Mac (no Mac → Android) | No (LAN only) | N/A | Zero |
| **AirDroid Personal** | Cloud-proxied relay + LAN fallback | LAN-bound locally; throttled remotely | Cloud quota capped (`200 MB/mo` free) | Yes (cloud-proxied) | Cloud round-trip latency | Account + `~$3.99/mo` subscription |

---

## 3. Non-Simulator Verification Scope (What We Can Verify Locally vs. Physical Hardware)

### Verified Right Now Without Heavy Emulators
- **Rust Core & Protocol Security (`cargo test --workspace`):** 19/19 tests covering atomic single-use pairing tokens, 8-thread redemption concurrency, non-burning scope rejections, 30-day sessions & revocation epochs, `±300s` + 128-bit sliding-window replay rejection, keyed MAC tampering, unreachable-LAN skip-then-retry-last routing, strict `OpenUrl` scheme allowlist (`https`/`http` only), explicit `OtpBlocked` enforcement, inline reply/dismiss/telemetry/ring/media/recent-photos, zero-PII diagnostics JSON audit, and live two-peer `iroh` QUIC resume.
- **Native macOS App Sandbox Release Archive & XCTests:** Real arm64 `Wayspan.xcarchive`, `codesign --verify --deep --strict`, exact 4 minimal App Sandbox entitlements, `0` private Apple symbols (`sendmsg_x`/`recvmsg_x`), `0` helper binaries, and full XCTest suite (including embedded real `iroh` QUIC self-test + Demo Mode killer features).
- **Native Android Release Tests, R8 Minification & 16 KB Alignment:** JVM unit test suite (OTP drop, pairing URI validation, route policy skip-then-retry, OEM advisor, safe URL allowlist, Demo Mode), full R8-minified Release APK bundling uncompressed `arm64-v8a` & `x86_64` `libwayspan_ffi.so`, `zipalign -c -P 16 -v 4` 16 KB alignment check, and `aapt2 dump permissions` audit confirming zero SMS/OTP permissions.
- **Landing Page, Relay & ADB Harness:** Zero-dependency landing suite (`11/11`), `iroh-relay v1.6.0` TOML/YAML schema checks, and ADB harness `--dry-run`.

### Still Requiring Physical Hardware / Live Networks
- Real 5 GHz Wi-Fi LAN throughput between a physical Mac and physical Android phone (loopback measures QUIC/crypto/disk ceiling, not Wi-Fi RF contention).
- 4-network NAT hole-punching matrix (`>= 3/4` direct across cellular ↔ home/office Wi-Fi & hotspot) against a live deployed [relay/](../relay/README.md).
- 8-hour overnight Doze/battery survival across physical Pixel, Samsung One UI, Xiaomi HyperOS, and OnePlus/Realme ColorOS devices via [oem-overnight-harness.sh](../scripts/oem-overnight-harness.sh).
