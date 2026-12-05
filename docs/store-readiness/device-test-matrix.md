# Brimdrop — Real-Device & Multi-Network QA Test Matrix

Release sign-off QA matrix covering Android OEMs × macOS versions, the 4-network NAT holepunching spike, and high-risk real-world edge cases. Automated telemetry capture uses [oem-overnight-harness.sh](../../scripts/oem-overnight-harness.sh).

---

## 1. Release Pass Gates (Hard Blocking Criteria)

Every release candidate (`v1.0.0-rc*`) must satisfy **all** hard gates below before Mac App Store / Google Play Production promotion:

| Gate ID | Metric / Test | Pass Threshold | Measurement Tool / Method |
| --- | --- | --- | --- |
| **G1** | Direct P2P success across 4-network NAT matrix | **Direct (no relay data path) in >= 3 / 4 networks** | Active route badge + `brimdrop-core` telemetry (`LanDirect` or `IrohDirect` or `TailscaleHttps`) |
| **G2** | LAN direct throughput (same Wi-Fi 5/6) | **> 40 MB/s** sustained (128 MiB+ stream) | `brimdrop-bench` & real-device 1 GiB transfer log |
| **G3** | Reconnect latency (Doze wake / Wi-Fi toggle / Mac sleep-wake) | **< 3,000 ms (< 3s)** on every cycle | `./scripts/oem-overnight-harness.sh --mode reconnect` |
| **G4** | 200-photo batch transfer (~250–400 MiB total) | **> 20 MB/s** AND **0 corrupt files** (200/200 SHA-256 match) | Batch transfer manifest summary + `shasum -a 256` audit |
| **G5** | 1 GiB resumable file transfer under forced disconnect | Resumes from missing chunks only; **exact SHA-256 match** | `./scripts/oem-overnight-harness.sh --mode file-1gb` + mid-stream Wi-Fi toggle |
| **G6** | Overnight 8-hour OEM battery/Doze soak | **0 silent FGS kills**, PID alive, morning notification delivered in `< 3s`, overnight idle battery drain `<= 5%` | `./scripts/oem-overnight-harness.sh --mode overnight --duration 28800` |
| **G7** | OTP notification safety | **0 OTPs leaked** to macOS (dropped on Android + rejected in Rust core) | Simulated & real 2FA SMS/app OTP test on Android 15 |

---

## 2. OEM × macOS Compatibility Matrix

### 2.1 Device Pairing Matrix

| Android OEM / Skin | Target Android API | macOS 14 (Sonoma) | macOS 15 (Sequoia) | macOS 26 / 27 (Tahoe / Next) | OEM-Specific Focus |
| --- | --- | --- | --- | --- | --- |
| **Google Pixel** (Stock Pixel UI, e.g. Pixel 8 / 9) | Android 14 / 15 / 16 (API 34–36) | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | Baseline Doze + Android 15 `RECEIVE_SENSITIVE_NOTIFICATIONS` OTP redaction + 16 KB page size |
| **Samsung Galaxy** (One UI 6.1 / 7.x, e.g. S23 / S24 / S25) | Android 14 / 15 (API 34–35) | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | Samsung "Sleeping apps" / "Deep sleeping apps" / Adaptive Battery background restrictions |
| **Xiaomi / Redmi / POCO** (HyperOS / MIUI) | Android 14 / 15 (API 34–35) | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | Aggressive MIUI/HyperOS process killer: Autostart, "No restrictions" battery mode, Lock in Recents |
| **OnePlus / Realme / OPPO** (OxygenOS / ColorOS) | Android 14 / 15 (API 34–35) | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | `[ ] Pair / Sync / 8h` | ColorOS/OxygenOS "Allow foreground activity", "Allow auto-launch", "Freeze apps when in background" |

### 2.2 macOS Version-Specific Checks
- **macOS 14 (Sonoma):** `MenuBarExtra` popover rendering, StoreKit 2 `Transaction.currentEntitlements` offline verification, App Sandbox `network.server` UDP bind.
- **macOS 15 (Sequoia):** **Local Network Privacy Prompt** (`NSLocalNetworkUsageDescription`) triggers cleanly on first LAN discovery; denying Local Network gracefully marks `LAN Direct` as `Skipped` and connects via `Tailscale HTTPS` / `iroh Direct` / `iroh Relay` with a clear Settings guidance banner.
- **macOS 26 / 27:** SwiftUI menu-bar layout, dark/light/tinted appearance parity, `NSOpenPanel` / `NSSavePanel` security-scoped file access, sleep/wake `NSWorkspace.didWakeNotification` triggering `notify_system_wake()`.

### 2.3 Per-OEM Background Survival Checklist (In-App Guided Setup)

Verify that Brimdrop's in-app OEM Battery Helper guides the user accurately and survives 8+ hours idle:

| OEM | Required User Setting for 8h Survival | How to Verify via ADB |
| --- | --- | --- |
| **Pixel** | Battery usage -> **Unrestricted** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` / system battery settings) | `adb shell dumpsys deviceidle whitelist \| grep com.brimdrop.android` |
| **Samsung (One UI)** | Settings -> Battery -> Background usage limits -> add Brimdrop to **Never auto sleeping apps**; App info -> Battery -> **Unrestricted** | `adb shell am get-standby-bucket com.brimdrop.android` (expect `5` EXEMPTED or `10` ACTIVE) |
| **Xiaomi (HyperOS / MIUI)** | App info -> **Autostart = ON**; Battery saver -> **No restrictions**; Recents -> **Lock Brimdrop card** | Verify `isForeground=true` and stable PID across 8h overnight CSV |
| **OnePlus / Realme (OxygenOS / ColorOS)** | App info -> Battery usage -> **Allow foreground activity = ON**, **Allow background activity = ON**, **Allow auto-launch = ON** | Verify `isForeground=true`, `oom_adj <= 200`, zero silent kills over 8h |

---

## 3. 4-Network NAT Spike Matrix

Execute all 4 real-world network scenarios with a physical Android phone and physical Mac running release builds configured against our self-hosted `iroh-relay` (see [relay/README.md](../../relay/README.md)).

| # | Network Topology | Android Network | Mac Network | Expected Winning Route | Direct P2P Expected? | Quantitative Target | Status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **N1** | **Same Wi-Fi (LAN)** | Home Wi-Fi (5/6 GHz) | Same Home Wi-Fi | `LAN Direct` (or `iroh Direct` LAN) | **Yes (Direct)** | Throughput **> 40 MB/s**; 200-photo **> 20 MB/s**, 0 corrupt; RTT `< 10 ms` | `[ ]` |
| **N2** | **Mobile Data -> Home Wi-Fi** | 4G/5G Carrier CGNAT | Residential NAT Wi-Fi (endpoint-independent / cone) | `iroh Direct QUIC` (holepunched via QAD/relay) | **Yes (Direct)** | Direct upgrade within `< 5s` of initial relay handshake; reconnect **< 3s** | `[ ]` |
| **N3** | **Mobile Data -> Cafe / Office Wi-Fi** | 4G/5G Carrier CGNAT | Restrictive corporate / cafe Wi-Fi (symmetric NAT or UDP-blocked) | `iroh Direct QUIC` (if cone) OR `iroh Relay` fallback (if double-symmetric/UDP-blocked) | Acceptable fallback (counts toward 1/4 allowed relay) | `LAN Direct` immediately marked `Skipped` (never blocks); clean fallback **< 3s**; notifications + clipboard intact; per-route scopes enforced | `[ ]` |
| **N4** | **Mac on Phone Hotspot** | 4G/5G Phone sharing Wi-Fi / USB hotspot | Mac tethered to Phone Hotspot | `LAN Direct` / `iroh Direct QUIC` over hotspot subnet | **Yes (Direct)** | Direct path active; throughput **> 40 MB/s** (5 GHz hotspot / USB); reconnect **< 3s** | `[ ]` |

**Aggregate NAT Spike Pass Rule:**
- Direct P2P active (zero sustained relay data path) in **>= 3 of 4** scenarios (`N1`, `N2`, `N4` MUST be Direct; `N3` may fall back to self-hosted `iroh-relay` if enterprise firewall blocks UDP).
- `N1` LAN throughput **> 40 MB/s**.
- `N1` 200-photo batch **> 20 MB/s** with **0 corrupt files** (`200/200` SHA-256 matches).
- All 4 scenarios reconnect in **< 3,000 ms** on network flap.

---

## 4. Edge-Case Verification Matrix

| ID | Edge Case | Exact Reproduction Steps | Expected Behavior & Pass Criteria | Status |
| --- | --- | --- | --- | --- |
| **E1** | **VPN Active** (WireGuard / Tailscale / commercial VPN) | 1. Enable commercial VPN on Android, Mac, or both.<br>2. Also test with Tailscale active + `Tailscale HTTPS` route configured.<br>3. Send notification, clipboard, and 50 MiB file. | - With Tailscale: `Tailscale HTTPS` route connects over verified HTTPS (never cleartext), respects user priority & per-route scopes.<br>- With commercial VPN: `LAN Direct` skipped cleanly if unreachable; `iroh Direct` or `iroh Relay` succeeds in `< 3s`; zero crash or socket bind loop. | `[ ]` |
| **E2** | **Wi-Fi AP / Client Isolation** (Cafe / Hotel / Guest SSID) | 1. Connect both Mac and Android to a router/hotspot with AP Isolation enabled (same subnet, peer-to-peer packets silently dropped).<br>2. Trigger sync and inspect route state machine. | - Learned `LAN Direct` probe times out (`2500ms` max) and transitions to **`Skipped (retry last)`**.<br>- Connection succeeds immediately via `Tailscale HTTPS` / `iroh Direct` / `iroh Relay`.<br>- `LAN Direct` is NOT re-probed aggressively (exponential backoff `60s -> 120s -> ... -> 30m` until `notify_network_changed()`). | `[ ]` |
| **E3** | **Android App Force-Killed / Swiped from Recents** | 1. Swipe Brimdrop away from Android Recents (and separately test `adb shell am force-stop com.brimdrop.android`).<br>2. Observe OEM behavior and relaunch. | - Swipe from Recents: `connectedDevice` foreground service (`START_STICKY`) remains alive on Pixel/Samsung/OnePlus (and locked Xiaomi) with persistent notification.<br>- Hard `am force-stop`: OS terminates process cleanly; upon manual relaunch, `SessionStore` reloads paired device automatically (no re-pairing needed) and reconnects in `< 3s`. | `[ ]` |
| **E4** | **Mac Sleep / Lid Close -> Wake** | 1. Keep Android connected on `LAN Direct` or `iroh Direct`.<br>2. Close MacBook lid for 5 minutes (`pmset sleepnow`).<br>3. Open lid, unlock Mac, immediately send a notification from Android. | - `NSWorkspace.didWakeNotification` calls `notify_system_wake()`.<br>- Engine races fresh connection if probe unanswered after `150ms`.<br>- Reconnect completes in **< 3,000 ms** with zero manual intervention and zero duplicate/replayed notification frames. | `[ ]` |
| **E5** | **1 GiB Resumable File Transfer + Interrupt** | 1. Generate deterministic 1 GiB payload via `./scripts/oem-overnight-harness.sh --mode file-1gb`.<br>2. Start transfer from Android -> Mac (and Mac -> Android).<br>3. At ~40% progress, toggle Wi-Fi OFF for 10 seconds, then ON.<br>4. Also inject a corrupted chunk in unit/integration test. | - Transfer pauses cleanly without deleting partial file.<br>- On reconnect, `TransferCheckpoint` bitmap resumes **only missing chunks** (no restart from 0%).<br>- Corrupted chunk fails per-chunk SHA-256 and is re-requested automatically.<br>- Final file matches full-file SHA-256 bit-for-bit (`0` byte delta). | `[ ]` |
| **E6** | **Overnight OEM Battery & Doze Survival (8+ Hours)** | 1. Charge phone to ~90–100%, unplug USB (use `adb tcpip 5555` wireless ADB so USB charging does NOT mask Doze!).<br>2. Run `./scripts/oem-overnight-harness.sh --mode overnight --interval 300 --duration 28800`.<br>3. Leave screen off overnight; send test notification + clipboard at hour 8. | - `overnight_metrics.csv` records `>= 96` samples across 8 hours.<br>- `fg_drops == 0` (`isForeground=true` throughout Deep Doze `IDLE`).<br>- `pid_changes == 0` (no silent OEM kill/restarts).<br>- Battery drain `<= 5%` overnight on idle phone.<br>- Morning notification arrives on Mac in `< 3s`. | `[ ]` |
| **E7** | **Per-Route Permission Enforcement** | 1. Set `iroh Relay` scopes to `Notifications=ON, Clipboard=OFF, Files=OFF` while `LAN Direct` has all `ON`.<br>2. Switch phone off Wi-Fi to cellular (forcing relay fallback).<br>3. Trigger notification, clipboard copy, and file send. | - Notification delivers over relay.<br>- Clipboard sync and file send are **blocked locally before transmit** with clear status indicator.<br>- Returning to Wi-Fi upgrades route back to `LAN Direct` and restores all scopes automatically. | `[ ]` |
| **E8** | **Security & Replay Rejection** | 1. Attempt to reuse an already-redeemed `brimdrop://pair?...` QR code.<br>2. Attempt to redeem an expired (`> 5m`) QR code.<br>3. Revoke device from Mac and attempt to reconnect from Android. | - Single-use QR reuse rejected immediately.<br>- Expired QR rejected without creating session.<br>- Revoked Android device immediately disconnected and blocked from reconnecting until freshly paired. | `[ ]` |

---

## 5. QA Execution Ledger Template

Record completed real-device sign-off runs before submitting to Mac App Store & Google Play Production:

| Run Date | Commit SHA | Android Device / OS / Skin | macOS Version | N1–N4 Direct Count | LAN MB/s | 200-Photo MB/s / Corrupt | Reconnect Max ms | 1 GiB Resume SHA-256 | 8h Overnight FGS Drops | Verdict |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `YYYY-MM-DD` | `<sha>` | Pixel 9 / Android 15 | macOS 15.x | `_/4` | `_ MB/s` | `_ MB/s / _` | `_ ms` | `PASS/FAIL` | `_` | `PENDING` |
| `YYYY-MM-DD` | `<sha>` | Samsung S24 / One UI 7 | macOS 15.x | `_/4` | `_ MB/s` | `_ MB/s / _` | `_ ms` | `PASS/FAIL` | `_` | `PENDING` |
| `YYYY-MM-DD` | `<sha>` | Xiaomi 14 / HyperOS 2 | macOS 26.x | `_/4` | `_ MB/s` | `_ MB/s / _` | `_ ms` | `PASS/FAIL` | `_` | `PENDING` |
| `YYYY-MM-DD` | `<sha>` | OnePlus 12 / OxygenOS 15 | macOS 14.x | `_/4` | `_ MB/s` | `_ MB/s / _` | `_ ms` | `PASS/FAIL` | `_` | `PENDING` |
