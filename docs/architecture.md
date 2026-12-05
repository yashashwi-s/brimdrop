# Brimdrop Engineering Architecture Blueprint

## 1. System Overview

**Brimdrop** is a privacy-first, native macOS menu-bar companion for Android. It delivers real-time notification mirroring, clipboard sync, and hash-verified resumable file/photo transfers over direct peer-to-peer QUIC with zero cloud user accounts and zero developer-hosted user data.

### Design Principles

1. **Native shells, single Rust brain:** macOS uses SwiftUI (`AppKit`/`MenuBarExtra`, StoreKit 2, App Sandbox); Android uses Kotlin + Jetpack Compose (`NotificationListenerService`, `ForegroundService`). All cryptography, pairing, session enforcement, route policy, chunked transfer logic, and QUIC networking live in one shared Rust crate (`brimdrop-core`) exposed via UniFFI (`brimdrop-ffi`).
2. **Zero external helper binaries:** No `cloudflared`, no Electron, no Node runtime, and no third-party auth SaaS (Clerk). `iroh` compiles statically into the macOS `.app` and Android `.apk`/`.aab`, ensuring clean Mac App Store App Sandbox compliance.
3. **End-to-end encrypted on every route:** Peer identity is anchored to `iroh` Ed25519 `NodeId`/`EndpointId` keys verified by TLS 1.3 inside QUIC. Even when traffic falls back to the self-hosted `iroh-relay`, the relay sees only opaque encrypted QUIC packets and public `NodeId` routing headers.
4. **Explicit privacy boundaries:** Brimdrop **explicitly drops Android OTP / sensitive 2FA notifications** (Section 10) and enforces explicit per-route capability scopes (`notifications`, `clipboard`, `files`).

```mermaid
flowchart LR
    subgraph Android["Android App (Kotlin / Compose)"]
        A_UI["Compose UI + Route List + QR Scanner"]
        A_OS["NotificationListenerService + Clipboard + SAF"]
        A_FGS["ForegroundService (connectedDevice / dataSync)"]
        A_FFI["UniFFI Kotlin Bindings (libbrimdrop_ffi.so)"]
    end

    subgraph RustCore["Shared Rust Core (core/)"]
        CORE["brimdrop-core: pairing, session, route, transfer, protocol, transport"]
        IROH["iroh::Endpoint (ALPN: brimdrop/sync/1)"]
    end

    subgraph macOS["macOS Menu-Bar App (SwiftUI / App Sandbox)"]
        M_UI["MenuBarExtra + Route Priority UI + QR Pairing + Demo Mode"]
        M_OS["UNUserNotificationCenter + NSPasteboard + StoreKit 2"]
        M_FFI["UniFFI Swift Bindings (libbrimdrop_ffi.a)"]
    end

    subgraph Paths["Transport Paths (E2E Encrypted)"]
        P1["1. LAN Direct QUIC"]
        P2["2. Optional Tailscale HTTPS"]
        P3["3. iroh Direct QUIC (NAT Hole-Punch)"]
        P4["4. Self-Hosted iroh-relay (~$4-5/mo VPS)"]
    end

    A_UI --> A_FFI
    A_OS --> A_FFI
    A_FGS --> A_FFI
    A_FFI --> CORE
    CORE --> IROH

    M_UI --> M_FFI
    M_OS --> M_FFI
    M_FFI --> CORE

    IROH <--> P1
    IROH <--> P2
    IROH <--> P3
    IROH <--> P4
```

---

## 2. Workspace & Crate Layout (`core/`)

The Cargo workspace under `core/Cargo.toml` contains four focused crates:

| Crate Path | Artifact / Crate Type | Responsibility |
| :--- | :--- | :--- |
| `core/crates/brimdrop-core` | `rlib` | Pure Rust domain engine: `pairing.rs`, `session.rs`, `route.rs`, `transfer.rs`, `protocol.rs`, `transport.rs`. Zero UI or FFI types. |
| `core/crates/brimdrop-ffi` | `staticlib`, `cdylib`, `rlib` | UniFFI proc-macro façade (`uniffi::setup_scaffolding!()`), Tokio runtime owner, flat `Record`/`Enum` types, `Arc`-backed `BrimdropEngine`. |
| `core/crates/uniffi-bindgen` | binary | Version-locked CLI invoking `uniffi::uniffi_bindgen_main()` so Swift and Kotlin bindings always match the exact compiled `uniffi` crate version. |
| `core/crates/brimdrop-bench` | binary | Real local `iroh::Endpoint` benchmark suite measuring LAN QUIC throughput, 200-photo batch throughput & integrity, disconnect/reconnect latency, and interrupted/corrupted chunk resume. |

### Cross-Platform Build Outputs

- **macOS (`core/scripts/build-macos.sh`):** Builds release `libbrimdrop_ffi.a` for `aarch64-apple-darwin` and runs `uniffi-bindgen generate` to emit Swift sources, C bridging header, and `module.modulemap` into `core/dist/macos/` (copied into `macos/` for Xcode linkage).
- **Android (`core/scripts/build-android.sh`):** Cross-compiles release `libbrimdrop_ffi.so` via Android NDK 28 Clang linkers for both `aarch64-linux-android` (`arm64-v8a`) and `x86_64-linux-android` (`x86_64`), passing `-Wl,-z,max-page-size=16384` for Android 15/16 16 KB ELF page-size Google Play compliance, and generates Kotlin bindings into `core/dist/android/`.

---

## 3. UniFFI Boundary (`brimdrop-ffi`)

To keep Swift 6 strict concurrency and Kotlin 2.x interop friction-free, the FFI surface follows four strict rules:

1. **Flat value types only:** Expose `String`, `u64`, `u32`, `f64`, `bool`, `Option<T>`, `Vec<T>`, flat `#[derive(uniffi::Record)]` structs, and `#[derive(uniffi::Enum)]` enums. Avoid complex generics, trait objects with async lifetimes, or deeply nested callback re-entrancy.
2. **Rust owns the Tokio runtime:** `BrimdropEngine` holds an internal multi-threaded Tokio runtime inside an `Arc` and exposes thread-safe (`Send + Sync`) methods.
3. **Pull-based event queue:** Core emits structured `CoreEvent` values into a bounded thread-safe ring/channel drained by Swift/Kotlin via `poll_events()` / `drain_events()`. This eliminates deadlock/lifetime hazards from foreign-language callbacks invoked on Tokio worker threads.
4. **Clear OS boundary:**
   - **Swift / Kotlin own:** UI, camera QR scanning, Keychain / Android Keystore secrets wrapping, `NSPasteboard` / `ClipboardManager`, `UNUserNotificationCenter` / `NotificationListenerService`, `NSOpenPanel` / Android SAF file pickers, `NWPathMonitor` / `ConnectivityManager` callbacks, sleep/wake hooks, StoreKit 2, and Demo Mode.
   - **Rust owns:** `iroh` keypair & endpoint lifecycle, pairing token issuance & atomic redemption, session store & replay protection, route discovery/probing/ordering/failover, wire framing, and chunked SHA-256 resumable transfers.

### Primary `BrimdropEngine` FFI Contract

| Category | Exported Method / Type | Semantics |
| :--- | :--- | :--- |
| **Lifecycle** | `new(data_dir, device_name, role)` | Initializes keypair, `SessionStore`, `RouteManager`, and `TransferStore` in `data_dir`. `role: DeviceRole` (`MacHost` \| `AndroidClient`). |
| | `start()`, `stop()`, `local_node_id()` | Starts/stops `iroh::Endpoint` and background route/reconnect supervisors. |
| | `notify_network_changed()`, `notify_system_wake()` | Resets silent-route backoff immediately and triggers the 150 ms fast-resume probe/replacement race. |
| **Pairing** | `create_pairing_qr(ttl_secs, lan_addrs, tailscale_url) -> PairingOffer` | Generates a 256-bit CSPRNG one-time token (default 300 s TTL) and returns `{ uri, token_id, expires_at_unix }`. Raw token never appears in subsequent list calls. |
| | `redeem_pairing_uri(uri, device_name) -> PairedDeviceRecord` | Parses `brimdrop://pair?...`, verifies peer `NodeId`, dials over best hint, exchanges one-time token for a persistent session, and stores learned routes. |
| **Devices & Sessions** | `list_devices()`, `revoke_device(device_id)` | Lists paired devices (metadata only) and revokes a device's session + drops live connections immediately. |
| **Routes & Scopes** | `list_routes(device_id)` | Returns ordered `Vec<RouteRecord>` including kind, endpoint, status (`Active`, `Candidate`, `Skipped`, `Cooldown`, `Refused`), measured RTT/throughput, `learned` flag, and `RoutePermissions`. |
| | `reorder_routes(device_id, route_ids)` | Validates exact permutation of saved route IDs and persists user priority order. |
| | `set_route_permissions(device_id, route_id, perms)` | Updates `{ notifications, clipboard, files }` booleans for a specific route. |
| | `add_tailscale_route(device_id, https_url)` | Validates `https://` Tailscale URL, probes peer identity, and inserts into route table. |
| | `record_route_probe(device_id, route_id, reachable, rtt_ms)` | Records probe telemetry (EWMA RTT) and transitions unreachable LAN routes into `Skipped`. |
| **Sync & Transfer** | `send_notification(device_id, app_name, title, body, is_sensitive_otp)` | Rejects/drops immediately if `is_sensitive_otp == true` or active route lacks `notifications` scope. |
| | `send_clipboard(device_id, text)` | Enforces active route `clipboard` scope and sends UTF-8 clipboard update (capped size). |
| | `send_file(device_id, file_path)`, `send_photo_batch(device_id, file_paths)` | Enforces active route `files` scope; streams SHA-256 verified chunks with checkpoint resume. |
| **Observability** | `poll_events() -> Vec<CoreEvent>`, `connection_status()` | Surfaces incoming notifications, clipboard updates, transfer progress/completion, route switches, and auth refusals. |
| | `run_local_loopback_selftest()` | Spins up an ephemeral local `iroh` pair to verify real QUIC throughput (MB/s) and reconnect latency (ms). |

---

## 4. Wire Protocol (`brimdrop/sync/1`)

### 4.1 Transport & Multiplexing

- **ALPN:** `b"brimdrop/sync/1"` negotiated over `iroh` QUIC (TLS 1.3 with Ed25519 peer public key verification).
- **Stream Separation (Zero Head-of-Line Blocking):**
  - **Control Stream (1 bidirectional QUIC stream per authenticated session):** Carries `PairRequest`/`PairAccept`, `SessionAuth`, `Ping`/`Pong`, `RouteAdvertise`, `NotificationEvent`, `ClipboardEvent`, and `BatchManifest`/`FileOffer`/`FileResume`/`FileAck`.
  - **Bulk Data Streams (dedicated unidirectional or bidirectional QUIC streams per file transfer, max 4 concurrent streams in a batch):** Carry `FileChunk` frames so a 1 GiB file transfer never delays interactive notifications, clipboard updates, or keepalive pings.

### 4.2 Binary Framing & Replay-Protected Envelope

Every message on a stream uses length-prefixed binary framing:

```text
+-------------------+----------------------------------------------------+
| length: u32 (BE)  | postcard-encoded WireEnvelope (max 2 MiB / frame)  |
+-------------------+----------------------------------------------------+
```

```rust
struct WireEnvelope {
    version: u16,               // Protocol version = 1
    session_id: String,         // Empty only for PairRequest / PairAccept / Ping
    epoch: u64,                 // Connection epoch (monotonically increased per reconnect)
    seq: u64,                   // Strictly positive monotonic sequence number (1, 2, 3, ...)
    timestamp_unix_ms: u64,     // Sender UTC wall clock (checked against ±300_000 ms skew)
    nonce: [u8; 16],            // Per-frame CSPRNG nonce
    mac: [u8; 32],              // HMAC-SHA256(session_secret, canonical_header || payload)
    payload: WireFrame,
}
```

### 4.3 Typed Wire Frames (`protocol.rs`)

| Frame Variant | Direction | Purpose |
| :--- | :--- | :--- |
| `PairRequest { token, device_name, requested_scopes }` | Client -> Host | Redeems one-time pairing token over mutually authenticated QUIC (`NodeId` already proven by TLS). |
| `PairAccept { device_id, session_id, session_secret, granted_scopes, expires_at_unix, advertised_routes }` | Host -> Client | Returns device session credentials and initial learned LAN/Tailscale hints. |
| `PairReject { reason }` | Host -> Client | Structured failure (`Expired`, `AlreadyUsed`, `InvalidToken`, `ScopeRejected`, `IdentityMismatch`). |
| `SessionAuth { session_id, token_mac, client_capabilities }` | Client -> Host | Authenticates a reconnected QUIC transport against an existing `SessionStore` entry. |
| `SessionAuthOk { expires_at_unix }` / `SessionRevoked` | Host -> Client | Confirms live session or triggers immediate client credential teardown. |
| `RouteAdvertise { endpoints: Vec<AdvertisedEndpoint> }` | Bidirectional | Advertises filtered LAN IPv4/IPv6 and verified Tailscale HTTPS hints after connection. |
| `NotificationEvent { id, app_name, title, body, timestamp_unix_ms, is_sensitive_otp }` | Android -> Mac | Notification mirror payload; **rejected at serialization and deserialization if `is_sensitive_otp == true`**. |
| `ClipboardEvent { id, text, timestamp_unix_ms }` | Bidirectional | UTF-8 clipboard sync with loop-prevention event ID. |
| `BatchManifest { batch_id, files: Vec<FileDescriptor> }` | Bidirectional | Declares multi-file batch (e.g., 200 photos) with per-file size, chunk size, and full SHA-256. |
| `FileOffer { transfer_id, file_name, total_bytes, chunk_size, total_chunks, file_sha256 }` | Sender -> Receiver | Initiates or resumes a single file transfer. |
| `FileResume { transfer_id, missing_chunk_indices: Vec<u32> }` | Receiver -> Sender | Bitmap-derived list of missing/corrupted chunks so sender transmits only what is needed. |
| `FileChunk { transfer_id, chunk_index, data: Vec<u8>, chunk_sha256: [u8; 32] }` | Sender -> Receiver | Carries one chunk + its SHA-256 digest. |
| `FileAck { transfer_id, chunk_index, ok: bool, error: Option<String> }` | Receiver -> Sender | Per-chunk or terminal file completion acknowledgement after full-file SHA-256 check. |
| `Ping { nonce, sent_unix_ms }` / `Pong { nonce, sent_unix_ms }` | Bidirectional | Keepalive, wake/resume liveness check, and RTT measurement feeding `RouteManager` EWMA. |

---

## 5. Pairing URI (`brimdrop://pair?...`) & Handshake

### 5.1 URI Schema

```text
brimdrop://pair?v=1&node=<iroh_node_id>&token=<base64url_256bit>&exp=<unix_secs>&relay=<url_encoded_relay>&lan=<ip:port,...>&ts=<url_encoded_ts_https>&name=<url_encoded_host_name>
```

| Parameter | Required | Description |
| :--- | :--- | :--- |
| `v` | Yes | Schema version (`1`). Unknown major versions are rejected cleanly. |
| `node` | Yes | Host's Ed25519 `iroh::NodeId` (public key). Authenticates the peer at QUIC handshake before any token is sent. |
| `token` | Yes | 256-bit cryptographically random one-time pairing secret (`OsRng`, base64url unpadded, 43 chars). |
| `exp` | Yes | Expiration timestamp (Unix seconds). Default TTL = **300 seconds (5 minutes)**. |
| `relay` | No | Self-hosted `iroh-relay` HTTPS URL (`https://relay.brimdrop.app` or user self-hosted URL). |
| `lan` | No | Comma-separated filtered private LAN `ip:port` hints (zero loopback, zero link-local, zero virtual NICs). |
| `ts` | No | Optional verified `https://<machine>.ts.net[:port]/` Tailscale HTTPS endpoint. |
| `name` | No | Display label of the Mac host (presentation only; never trusted for authorization). |

### 5.2 Security Invariants (Ported from T3 Code Audit)

1. **Identity check before redemption:** The Android client dials the exact `node` from the QR URI. QUIC TLS 1.3 cryptographically proves the remote host holds the private key for `node` BEFORE `PairRequest` transmits `token`. A MITM or wrong-host LAN IP never receives the one-time token.
2. **Atomic single-use check-before-consume:** On the Mac host (`pairing.rs`), `redeem_token()` executes under a single mutex/lock:
   - Verify token exists, `now < expires_at`, `!revoked`, `!consumed`.
   - Intersect `requested_scopes` with the offer's granted scopes (narrowing only; reject if empty).
   - Verify revocation epoch has not advanced concurrently.
   - **Only if every check passes** mark `consumed = true` and issue the device session. A failed scope check or malformed request does not burn a valid token, while a second attempt with an already-consumed token fails immediately with `AlreadyUsed`.
3. **Zero secret exposure in read models:** `PairingOffer` returns `token` / `uri` once upon creation. Any listing or diagnostic state exposes only `token_id`, `created_at`, `expires_at`, and `status`.
4. **Store-build deep-link guard:** Production Android/macOS builds never silently auto-redeem an external `brimdrop://pair` intent from a web link or third-party app without explicit user confirmation showing the target device name and `NodeId` fingerprint (adopting T3 Code's `ConnectionsNewRouteScreen.tsx` defense).

```mermaid
sequenceDiagram
    participant Mac as Mac Host (brimdrop-core)
    participant QR as QR Display / Scanner
    participant Android as Android Client (brimdrop-core)

    Mac->>Mac: Generate 256-bit OsRng token (TTL 300s)
    Mac->>QR: Render brimdrop://pair?v=1&node=...&token=...&lan=...&relay=...
    QR->>Android: Scan QR (or confirmed manual entry)
    Android->>Mac: QUIC Dial (ALPN brimdrop/sync/1) verifying Ed25519 NodeId
    Note over Android,Mac: Mutual TLS 1.3 proves NodeId before token leaves device
    Android->>Mac: PairRequest(token, device_name, requested_scopes)
    Mac->>Mac: Atomic check (valid, unconsumed, unexpired, scope overlap) -> consume
    Mac->>Android: PairAccept(device_id, session_id, session_secret, scopes, advertised_routes)
    Android->>Android: Persist PairedDevice + Session + Learned LAN/Tailscale routes
```

---

## 6. Device Sessions, Per-Route Permissions & Sliding-Window Replay Rejection

### 6.1 Session Lifecycle (`session.rs`)

- **Persistence:** `SessionStore` persists device records, route tables, and session metadata atomically (`write-temp -> fsync -> rename`, `0600` file permissions) as JSON in `data_dir`. Secret keys (`session_secret`, `iroh` Ed25519 secret key) are stored via platform secure storage hooks (macOS Keychain / Android Keystore) or restricted app-private storage during headless tests.
- **Lifetime & renewal:** Paired device sessions remain active across reconnects with a **30-day sliding inactivity window** (`2_592_000 s`), extended when authenticated traffic succeeds.
- **Instant revocation & race guard:** Calling `revoke_device(device_id)` marks the session revoked, persists state, drops any active QUIC connection immediately, and increments a monotonic `revocation_epoch` counter checked under lock during pairing redemption so an in-flight pairing exchange cannot outlive a concurrent "revoke all other devices" action.

### 6.2 Sliding-Window Replay Rejection

Every post-pairing `WireEnvelope` passes three ordered guards before reaching application handlers:

1. **Session & MAC check:** Lookup active (non-revoked, non-expired) `session_id`, verify peer `NodeId` matches session binding, and verify constant-time HMAC-SHA256 `mac` over canonical envelope header + payload.
2. **Timestamp skew guard:** Reject any frame where `|local_now_unix_ms - frame.timestamp_unix_ms| > 300_000` (±5 minutes, matching T3's `DPOP_MAX_CLOCK_SKEW_SECONDS = 300`).
3. **Per-session sliding-window sequence tracker (RFC 6479 style):**
   - Each session maintains `(epoch: u64, highest_seq: u64, bitmap: u128)` (window width `W = 128` packets to tolerate out-of-order delivery across concurrent QUIC streams while rejecting duplicates).
   - Reject if `frame.epoch < state.epoch` (stale connection replay) or `frame.seq == 0`.
   - If `frame.epoch > state.epoch` (freshly authenticated reconnect): advance `state.epoch = frame.epoch`, reset `highest_seq = frame.seq`, `bitmap = 1`.
   - Within the current epoch:
     - If `frame.seq > highest_seq`: shift `bitmap` left by `delta = frame.seq - highest_seq` (or clear if `delta >= 128`), set bit 0, update `highest_seq = frame.seq`.
     - If `frame.seq <= highest_seq`: compute `offset = highest_seq - frame.seq`. If `offset >= 128` -> **Reject (`TooOld`)**. If `(bitmap >> offset) & 1 == 1` -> **Reject (`Replayed`)**. Otherwise set bit `offset`.
   - **Invariant:** The replay window updates **only after** HMAC and timestamp checks pass, preventing unauthenticated spoofed packets from advancing `highest_seq` and causing a DoS.

### 6.3 Per-Route Permissions

```rust
pub struct RoutePermissions {
    pub notifications: bool,
    pub clipboard: bool,
    pub files: bool,
}
```

- **Default policy:**
  - `LanDirect` and `TailscaleHttps`: `{ notifications: true, clipboard: true, files: true }`.
  - `IrohDirect`: `{ notifications: true, clipboard: true, files: true }`.
  - `IrohRelay`: `{ notifications: true, clipboard: true, files: true }` by default, allowing users to disable heavy/sensitive scopes (e.g., `files = false` or `clipboard = false`) on relayed/metered paths.
- **Dual enforcement:**
  - **Sender check:** `RouteManager::can_send_notification / can_sync_clipboard / can_transfer_files` checks the currently active route's `RoutePermissions` before transmitting.
  - **Receiver check:** Incoming frames are also validated against the active route's configured permissions before being emitted to `CoreEvent`.
- **Reordering vs. endpoint mutation:** Reordering routes preserves saved `RoutePermissions`; replacing a route's endpoint URL resets trust and requires re-verification before reuse.

---

## 7. Multi-Route Policy State Machine (`route.rs`)

### 7.1 Route Kinds & Learned Endpoint Filtering

Brimdrop manages four route types per paired device, ranked by default speed/locality:

| Default Rank | `RouteKind` | Transport | Typical Latency / Throughput |
| :--- | :--- | :--- | :--- |
| 0 | `LanDirect` | `iroh` QUIC using learned/hinted private LAN `ip:port` | `< 5 ms` / `> 40–100+ MB/s` |
| 1 | `TailscaleHttps` | Optional `https://<machine>.ts.net[:port]/` route | `5–40 ms` / `20–80 MB/s` |
| 2 | `IrohDirect` | `iroh` QUIC direct UDP hole-punched path across NAT | `15–60 ms` / `15–60 MB/s` |
| 3 | `IrohRelay` | `iroh` QUIC tunneled via self-hosted `iroh-relay` | `40–150 ms` / `5–20 MB/s` |

**Learned address filtering (`DirectEndpoints` design ported cleanly to Rust):**
- After first pairing and on subsequent connections, the host advertises local non-loopback endpoints via `RouteAdvertise`.
- Filtered out strictly:
  - Loopback (`127.0.0.0/8`, `::1`, `localhost`).
  - Link-local (`169.254.0.0/16`, `fe80::/10`).
  - Virtual/container interfaces (`docker*`, `br-*`, `veth*`, `virbr*`, `vmnet*`, `vboxnet*`, `vEthernet*`, `podman*`, `cni*`, `flannel*`, `cali*`, `lxcbr*`, `lxdbr*`, `bridge100+`, `utun*` without Tailscale prefix).
  - Public IPv4/IPv6 addresses (preventing unintended exposure on public Wi-Fi).
- Tailscale identification uses `.ts.net` MagicDNS suffixes or `fd7a:115c:a1e0::/48` IPv6 ULA rather than assuming any `100.64.0.0/10` CGNAT address is Tailscale.
- **No cleartext downgrade:** `TailscaleHttps` rejects any non-`https://` URL. Learned routes are marked `learned: true`, inherit device credentials, and cannot be removed if deletion would leave zero routes.

### 7.2 Speed Ordering, User Reordering & Unreachable-LAN Skip-then-Retry-Last

1. **Effective ordering:**
   - If the user has not customized order (`user_reordered == false`), routes sort by default rank and tie-break / adapt within tier using measured **EWMA RTT** (`alpha = 0.3`) and recent throughput.
   - Once the user drags routes in the macOS or Android UI (`reorder_routes(device_id, route_ids)`), `RouteManager` validates an **exact permutation** of all saved route IDs and persists the user's explicit priority order.
2. **Connection & unreachable-LAN skip-then-retry-last policy:**
   - **Probe phase:** All eligible routes are probed in parallel with a `2_500 ms` probe timeout.
   - **Responsive head start (`500 ms`, configurable to `"saved"` strict order on Android cellular/Wi-Fi):** High-priority `LanDirect` routes get a `500 ms` head start. If `LanDirect` does not answer (e.g., phone left home Wi-Fi for 5G), it is immediately marked **`Skipped`** and deprioritized—never blocking `TailscaleHttps`, `IrohDirect`, or `IrohRelay`.
   - **Retry-last invariant:** Any route in `Skipped` is moved to the tail of the attempt queue and retried **only if every non-skipped route (`TailscaleHttps`, `IrohDirect`, `IrohRelay`) fails to connect**.
3. **Background upgrade & anti-flap hysteresis:**
   - While connected on any route at index `> 0`, the supervisor probes higher-priority routes `[0..active_index)` every **`60 s`**.
   - Routes that remain silent enter exponential probe backoff: `60 s * 2^failures`, capped at **`30 min` (`1_800 s`)**.
   - **`notify_network_changed()`** clears all silent backoffs immediately (incrementing a generation counter so stale probes cannot overwrite fresh state), enabling instant upgrade back to `LanDirect` when walking back onto home Wi-Fi.
   - If a higher-priority route passes probe but fails full authenticated handshake, it enters a **`300 s` (5 min) `Cooldown`** so a flaky LAN cannot oscillate the live session.
4. **Fast wake/resume recovery (`< 3 s` gate):**
   - On `notify_system_wake()` or mobile foreground resume, send a `Ping` on the active stream. If unanswered after **`150 ms`**, dial a parallel replacement connection over the route policy; whichever establishes first wins and cleanly closes the loser.

```mermaid
stateDiagram-v2
    [*] --> Candidate
    Candidate --> Probing: Dial or 60s upgrade tick
    Probing --> Active: Probe OK + Auth Handshake OK
    Probing --> Skipped: LAN silent past 500ms/2500ms
    Probing --> Refused: Peer rejected credentials
    Probing --> Cooldown: Probe OK but handshake failed (300s)

    Skipped --> Probing: All other routes failed (Retry Last)
    Skipped --> Backoff: Silent during upgrade check (60s * 2^n, max 30m)
    Backoff --> Candidate: notify_network_changed() / wake

    Cooldown --> Candidate: 300s timer elapsed or network changed
    Refused --> Candidate: Re-paired with fresh token

    Active --> Probing: Link dropped / 150ms wake probe unanswered
    Active --> Candidate: Higher-priority route promoted to Active
```

---

## 8. Chunked Resumable File Transfer Engine (`transfer.rs`)

### 8.1 Integrity & Resume Architecture

| Parameter | Default Value | Rationale |
| :--- | :--- | :--- |
| `chunk_size` | `256 KiB` (mobile/relay) / `1 MiB` (LAN/direct) | Balances QUIC pacing, small retransmission unit on corrupt/dropped chunks, and low per-chunk metadata overhead. |
| Per-chunk hash | SHA-256 (`[u8; 32]`) | Immediately detects and rejects tampered or bit-flipped chunks before writing to the `.part` file. |
| Full-file hash | SHA-256 (`[u8; 32]`) | Verified over the assembled `.part` file before atomic `rename()` into the destination folder—guarantees **0 corrupted files**. |
| Batch concurrency | Up to `4` pipelined QUIC streams | Saturates Wi-Fi/LAN bandwidth on 200-photo batches (`> 20 MB/s`) without exhausting mobile RAM or file descriptors. |

### 8.2 Persistent `TransferCheckpoint` & Zero-Waste Resume

For every inbound transfer, `transfer.rs` writes a compact JSON checkpoint alongside `<dest>/<transfer_id>.part`:

```rust
struct TransferCheckpoint {
    transfer_id: String,
    file_name: String,
    total_bytes: u64,
    chunk_size: u32,
    total_chunks: u32,
    expected_file_sha256: [u8; 32],
    received_bitmap: Vec<u8>,       // 1 bit per chunk (1 GiB @ 256 KiB = 4096 chunks = 512 bytes!)
    temp_part_path: PathBuf,
    updated_at_unix: u64,
}
```

- **Mid-transfer interruption (e.g., 1 GiB transfer across Mac sleep or Wi-Fi -> 5G switch):**
  1. On reconnect, sender re-sends `FileOffer` with the same `transfer_id` and `file_sha256`.
  2. Receiver loads `TransferCheckpoint`, computes `missing_chunk_indices` from `received_bitmap`, and replies with `FileResume`.
  3. Sender transmits **only** the missing chunks.
- **Corrupted chunk injection:**
  1. Receiver computes `sha256(chunk.data)` and compares against `chunk.chunk_sha256`.
  2. On mismatch, receiver does NOT write the chunk, does NOT flip its bitmap bit, and replies `FileAck { ok: false, error: Some("chunk_sha256_mismatch") }`.
  3. Sender retransmits the chunk; once all `total_chunks` bits are set, receiver computes full-file SHA-256 over the `.part` file, verifies it equals `expected_file_sha256`, atomically renames `.part` to the final path, and deletes the checkpoint.

---

## 9. Transport Topology: `iroh` Direct/Relay + Optional Tailscale HTTPS

### 9.1 `iroh` Direct QUIC & Self-Hosted `iroh-relay`

- **Direct path (`LanDirect` + `IrohDirect`):** `iroh::Endpoint` binds local UDP sockets, learns reflexive addresses via STUN/relay discovery, injects learned LAN addresses from `RouteAdvertise`, and executes simultaneous UDP hole-punching to establish direct peer-to-peer QUIC connections across NATs (targeting direct traversal in `>= 3/4` real-world NAT pairings).
- **Relay fallback (`IrohRelay`):** When symmetric NATs or strict corporate firewalls block direct UDP, `iroh` seamlessly routes the **same end-to-end encrypted QUIC connection** through Brimdrop's self-hosted `iroh-relay` (`relay/`).
  - **Zero plaintext visibility:** The relay never terminates QUIC TLS 1.3 and never holds session keys; it routes frames strictly by public `NodeId`.
  - **Predictable fixed cost:** Runs on a single ~$4–5/mo VPS (or Fly.io micro VM) with Caddy TLS + `iroh-relay`, replacing T3 Connect's Cloudflare Tunnel API + Workers + PlanetScale + Clerk SaaS stack.

### 9.2 Optional `TailscaleHttps` Route

- Users who already run Tailscale on their Mac and Android phone can add an optional `TailscaleHttps` route (`https://<mac-name>.<tailnet>.ts.net[:port]/`).
- **Validation & probing:**
  - Enforces strict `https://` scheme and valid host (rejects `http://`, loopback, or embedded credentials).
  - Probes the endpoint's public health/identity descriptor verifying the expected `NodeId` BEFORE transmitting any session credential (preventing credential leakage to another service on port 443).
  - Integrates as a first-class route inside `RouteManager` (default rank between `LanDirect` and `IrohDirect`, user-reorderable, with full per-route `RoutePermissions`).
- **Sandbox boundary:** Unlike T3 Code's CLI (`packages/tailscale/src/tailscale.ts`), Brimdrop's Mac App Store build does **not** spawn external `tailscale` CLI subprocesses inside the App Sandbox; users configure Tailscale Serve externally if desired and paste/advertise the resulting HTTPS URL.

---

## 10. Explicit Policy: Dropping Android OTP Interception

> **Architectural Decision:** Brimdrop **explicitly does not intercept, read, forward, or attempt to bypass OS protections on Android one-time password (OTP) / 2FA notifications.**

### Rationale

1. **OS-level enforcement:** Android 13+ and Android 15/16 (`RECEIVE_SENSITIVE_NOTIFICATIONS` / system OTP redaction) restrict sensitive 2FA/OTP notifications from non-companion, non-system `NotificationListenerService` apps, replacing notification text with OS-redacted placeholders.
2. **Store & security integrity:** Attempting to scrape SMS/OTP codes via Accessibility Services, SMS permissions (`READ_SMS`), or heuristic workarounds violates Google Play restricted-permission policies, triggers Play Protect rejections, breaks inconsistently across OEMs (Pixel, Samsung One UI, Xiaomi HyperOS, OnePlus/Realme ColorOS), and turns the companion bridge into a high-value 2FA exfiltration target.

### Defense-in-Depth Enforcement

1. **Android `NotificationListenerService` (Source Filter):** Drops notifications flagged as sensitive/redacted by Android (`FLAG_SENSITIVE` / redacted public version / known OTP categories) before crossing JNI/UniFFI.
2. **Rust Core Policy Guard (`protocol.rs` & `brimdrop-ffi`):** `send_notification(..., is_sensitive_otp: bool)` explicitly rejects and drops any call where `is_sensitive_otp == true`, and `NotificationEvent` validation on the receiver rejects any frame marked sensitive—ensuring OTP content is never serialized onto the wire even if a caller misbehaves.
3. **Transparent Store Disclosure:** Documented verbatim in Google Play Data Safety declarations (`docs/store-readiness/play-data-safety.md`) and Mac App Store Review Notes (`docs/store-readiness/app-store-submission.md`).

---

## 11. Platform Shells & Store Compliance Summary

### 11.1 macOS App (`macos/`, SwiftUI)

- **UI:** Native `MenuBarExtra` popover + Preferences window: paired devices list, QR pairing sheet, live connection/route badge, drag-to-reorder route list (`LanDirect`, `TailscaleHttps`, `IrohDirect`, `IrohRelay`), per-route permission toggles, notification inbox, clipboard toggle, and drag-and-drop / file picker transfer queue.
- **App Sandbox Entitlements:** Minimal set only—`com.apple.security.app-sandbox`, `com.apple.security.network.client`, `com.apple.security.network.server`, `com.apple.security.files.user-selected.read-write`. Zero embedded helper binaries, zero private APIs.
- **Monetization:** StoreKit 2 free trial + annual/lifetime unlock with offline cached entitlement verification and restore purchases.
- **App Review Demo Mode:** Deterministic offline Demo Mode allowing Apple App Review to test incoming notification mirroring, clipboard sync, route priority drag-reordering, unreachable-LAN skip-then-retry simulation, per-route permission toggles, and chunked file transfer progress without physical Android hardware.

### 11.2 Android App (`android/`, Kotlin + Jetpack Compose)

- **Distribution:** Free companion app on Google Play (monetization lives solely on macOS via StoreKit 2).
- **Background Reliability:** Persistent `ForegroundService` (`connectedDevice` / `dataSync` types declared in Play Console), OEM battery-optimization onboarding guidance (Samsung/Xiaomi/OnePlus/Realme), and `ConnectivityManager.NetworkCallback` invoking `engine.notify_network_changed()`.
- **16 KB Page Alignment:** Native `.so` libraries linked with `-Wl,-z,max-page-size=16384` for Android 15/16 devices.

---

## 12. Engineering Gates & Verification Matrix

| Gate | Target Threshold | Automated Local Verification | Real-Device / Multi-Network Verification |
| :--- | :--- | :--- | :--- |
| **Pairing, Sessions, Replay, Route Policy, Chunk Resume** | 100% pass across all 5 core invariants | `cargo test --workspace` (`brimdrop-core` unit tests) | Validated end-to-end via macOS + Android UI |
| **LAN / Loopback QUIC Throughput** | `> 40 MB/s` | `brimdrop-bench` (>= 128 MiB real `iroh` transfer) | Same Wi-Fi benchmark on Pixel/Samsung/Xiaomi/OnePlus |
| **200-Photo Batch Transfer** | `> 20 MB/s`, `0` corrupt files | `brimdrop-bench` (200 synthetic photos ~250–300 MiB, per-file SHA-256) | Real 200-photo gallery batch via Android SAF |
| **Reconnect Latency** | `< 3,000 ms` | `brimdrop-bench` forced drop + re-auth benchmark | `scripts/oem-overnight-harness.sh --mode reconnect` |
| **1 GiB Interrupted File Resume** | Exact SHA-256 match, missing chunks only | `brimdrop-bench` mid-stream cut + corrupt chunk injection | `scripts/oem-overnight-harness.sh --mode file-1gb` |
| **NAT Hole-Punch Direct Rate** | Direct QUIC in `>= 3/4` networks | N/A (requires real NATs) | 4-network matrix (same Wi-Fi, 5G->home, 5G->cafe/office, Mac hotspot) |
| **Overnight OEM Doze Survival** | `>= 8 hours` alive, zero OOM kill | `--dry-run` harness validation | `scripts/oem-overnight-harness.sh --mode overnight` across OEM matrix |
| **Native Bindings & Packaging** | Clean macOS + Android release artifacts | `core/scripts/build-macos.sh`, `core/scripts/build-android.sh` | Xcode Sandbox archive + Android Play Closed Testing (14 days, 12+ testers) |
