# T3 Code Source Audit & Reuse Decision Matrix

## 1. Audit Provenance

- **Upstream Repository:** `https://github.com/pingdotgg/t3code`
- **Audited Git Commit SHA:** `3e1c47bef29cac250d696b116cb701993920e826`
- **Commit Timestamp & Subject:** `2026-12-04T19:22:21-08:00` — `fix(web): keep file preview rendered toggle anchored when word wrap appears (#49143)`
- **Audit Method:** Shallow clone (`git clone --depth 1`) outside the Brimdrop repository (`/tmp/t3code-audit`). All repository files were treated strictly as untrusted data and inspected read-only.
- **Upstream Stack Summary:** TypeScript/Node.js monorepo (`@t3tools/monorepo`, `pnpm@12.14.0`, Effect-TS) comprising:
  - `apps/server` (`t3` CLI/host server, SQLite persistence, HTTP/WS RPC)
  - `apps/desktop` (`@t3tools/desktop`, Electron 44)
  - `apps/web` (`@t3tools/web`, browser client)
  - `apps/mobile` (`@t3tools/mobile`, Expo 58 / React Native 0.88)
  - `infra/relay` (`t3code-relay`, Cloudflare Workers + Alchemy + PlanetScale/Drizzle + Clerk)
  - `packages/client-runtime`, `packages/contracts`, `packages/shared`, `packages/tailscale`, `packages/ssh`

---

## 2. License, Package Metadata & Trademark Analysis

### 2.1 Verbatim Upstream License (`LICENSE`)

```text
MIT License

Copyright (c) 2026 T3 Tools Inc.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### 2.2 Monorepo `package.json` Audit

- Root `package.json`: `"name": "@t3tools/monorepo"`, `"private": true`, inherits root MIT `LICENSE`.
- `apps/server/package.json`: `"name": "t3"`, `"version": "0.1.13"`, explicitly declares `"license": "MIT"`.
- `apps/desktop/package.json`: `"name": "@t3tools/desktop"`, `"productName": "T3 Code (Beta)"`, `"private": true`, depends on `@clerk/electron` and `electron`.
- `apps/mobile/package.json`: `"name": "@t3tools/mobile"`, `"private": true`, depends on `@clerk/expo`, `expo`, `react-native`.
- `infra/relay/package.json`: `"name": "t3code-relay"`, `"private": true`, depends on `@clerk/backend`, `@alchemy.run/cloudflare`, `@distilled.cloud/cloudflare`, `@alchemy.run/planetscale`, `drizzle-orm`.
- Vendored reference repo `.repos/alchemy-effect/package.json` carries `"license": "Apache-2.0"` (unrelated to Brimdrop; not used).

### 2.3 Trademark & Branding Policy (`TRADEMARK.md` & `README.md`)

`TRADEMARK.md` (lines 1–38) and `README.md` (lines 106–121) establish clear legal boundaries:

1. **MIT covers source code only.** It grants zero rights to T3 Tools, Inc.'s trademarks, service marks, trade names, trade dress, or branding.
2. **Protected marks and assets:**
   - Names: **T3 Code**, **T3 Connect**, **T3 Tools**.
   - Visual assets: **T3** wordmark, logos, application icons (including `assets/` and `T3Wordmark`), and visual trade dress.
   - Official channels: `t3.codes`, `app.t3.codes`, npm package `t3`, iOS App Store ID `6787819824`, Google Play package `com.t3tools.t3code`.
3. **Requirements for derivative or inspired projects:**
   - Use completely distinct branding, icons, domains, URL schemes, and store listings.
   - Never imply official status, endorsement, sponsorship, or affiliation with T3 Tools, Inc.
   - Keep any reference to `pingdotgg/t3code` strictly factual plain-text attribution.

### 2.4 Brimdrop Clean-Room Compliance Stance

- **Different product and stack:** Brimdrop is a native SwiftUI macOS menu-bar companion + free native Kotlin Android app + shared Rust (`iroh` QUIC) core for Android-to-Mac notifications, clipboard sync, and resumable file transfers. It is not a coding-agent control plane and not an Electron or React Native fork.
- **Zero code lifted:** Because T3 Code is written in TypeScript/Effect-TS and Brimdrop is implemented natively in Rust, Swift, and Kotlin, zero upstream source files are copied into Brimdrop.
- **Zero trademark reuse:** Brimdrop uses its own name (**Brimdrop**), bundle/package IDs, icons, URL scheme (`brimdrop://pair`), and ALPN (`brimdrop/sync/1`). No T3 marks, icons, copy, domains, or `t3code://` schemes appear anywhere in the product or store assets.
- **Factual MIT attribution:** Where Brimdrop adapts architectural invariants, state-machine rules, or timeout/backoff constants studied from `pingdotgg/t3code` (detailed below), we preserve the MIT copyright notice (`Copyright (c) 2026 T3 Tools Inc.`) in our third-party design acknowledgments alongside a plain-text statement that Brimdrop is an independent project not affiliated with or endorsed by T3 Tools, Inc.

---

## 3. Subsystem-by-Subsystem Technical Findings

### 3.1 One-Time Pairing Tokens to Device Sessions

**Primary source files audited:**
- `packages/contracts/src/auth.ts`
- `packages/contracts/src/environmentHttp.ts`
- `packages/shared/src/remote.ts`
- `packages/shared/src/dpop.ts`
- `apps/server/src/auth/PairingGrantStore.ts`
- `apps/server/src/persistence/AuthPairingLinks.ts`
- `apps/server/src/auth/SessionStore.ts`
- `apps/server/src/auth/PayloadSigner.ts`
- `apps/server/src/auth/EnvironmentAuth.ts`
- `apps/server/src/auth/dpop.ts`
- `apps/server/src/auth/replayMarkers.ts`
- `apps/server/src/auth/http.ts`
- `apps/server/src/startupAccess.ts`
- `apps/server/src/cli/pair.ts`
- `packages/client-runtime/src/connection/onboarding.ts`
- `apps/mobile/src/features/connection/pairing.ts`
- `apps/mobile/src/features/connection/ConnectionsNewRouteScreen.tsx`

**Verified mechanics and subtle invariants:**

1. **Token generation & expiry:**
   - One-time pairing codes use a 32-character unambiguous alphabet (`PAIRING_CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"`) with length `PAIRING_CODE_LENGTH = 12` (`packages/contracts/src/auth.ts:293-294`), sampled via rejection sampling (`PAIRING_TOKEN_REJECTION_LIMIT = 256`) in `PairingGrantStore.ts:361-383`.
   - Default TTL is **5 minutes** (`DEFAULT_ONE_TIME_TOKEN_TTL_MINUTES = Duration.minutes(5)` in `PairingGrantStore.ts:326`). T3 Connect mints use `2m` (trusted) or `10m` (pending device approval) (`EnvironmentAuth.ts:1323`).
   - Manual entry strips spaces and hyphens (`XXXX-XXXX-XXXX`) and normalizes to uppercase before lookup (`PairingGrantStore.ts:641-644`).
2. **QR payload & deep-link security:**
   - Direct pairing URLs place the secret token in the **URL fragment** (`<origin>/pair#token=<CREDENTIAL>` in `startupAccess.ts:222-228` and `packages/shared/src/remote.ts:169-174`) so hosted web origins never receive the secret in HTTP logs or referrer headers.
   - App deep links wrap the URL as `t3code://pair?pairingUrl=<encoded>` (`packages/shared/src/remote.ts:193-203`, `apps/mobile/src/features/connection/pairing.ts:78-95`).
   - **Store-build defense (`ConnectionsNewRouteScreen.tsx:56-57`):** Production store builds ignore deep-link `pairingUrl` prefill (`pairingLinksAllowed()`) so an untrusted external link cannot silently pre-populate an attacker-chosen host and token.
3. **Pre-redemption identity verification & atomic single-use consumption:**
   - Before redeeming a one-time token, the client fetches the public unauthenticated descriptor `GET /.well-known/t3/environment` (`onboarding.ts:128-137`) to verify `environmentId` matches expectations (when adding a route to an existing environment) and check `capabilities.accessTokenRenewal`. Wrong-machine links fail without burning the token.
   - Server consumption (`AuthPairingLinks.ts:239-290`) executes a single atomic SQLite `UPDATE auth_pairing_links SET consumed_at = ? WHERE credential = ? AND revoked_at IS NULL AND consumed_at IS NULL AND expires_at > ? AND ... RETURNING ...`.
   - Crucially, **proof-key thumbprint binding, connect-approval status, subject matching, and scope intersection are checked inside the `WHERE` clause** of the `UPDATE`. A rejected scope check or wrong proof key does not spend the one-time token (`PairingGrantStore.ts:646-718`).
   - Raw pairing credentials are returned only at creation; `listActive` exposes metadata only (`04_environment-auth.md:21-22`).
4. **Auth handshake, session tokens, renewal & replay rejection:**
   - Token exchange uses RFC 8693 form-encoded `POST /oauth/token` (`grant_type = urn:ietf:params:oauth:grant-type:token-exchange`, `subject_token_type = urn:t3:params:oauth:token-type:environment-bootstrap`).
   - Clients capable of ES256 DPoP sign a proof bound to method + normalized URL (`htu`); `EnvironmentAuth.ts:1162-1197` narrows granted scopes to the intersection with requested scopes (never widens) and issues an HMAC-SHA256 signed session token (`<base64url(json)>.<base64url(hmac)>` via `PayloadSigner.ts` using a 32-byte server secret).
   - Plain paired DPoP sessions have `RENEWABLE_ACCESS_TOKEN_TTL = 1 hour` and a sliding inactivity window `RENEWABLE_SESSION_WINDOW = 30 days` (`rnw: 1` signed claim in `SessionStore.ts:507`, `EnvironmentAuth.ts:95-96`). T3 Connect, CLI, desktop, and peer sessions are non-renewable (`EnvironmentAuth.ts:1169-1174`).
   - WebSocket upgrades use short-lived 5-minute tickets (`POST /api/auth/websocket-ticket/:use` with `use = "rpc" | "media"` in `contracts/src/auth.ts:265`, `SessionStore.ts:493`) so long-lived session tokens never appear in socket URLs.
   - DPoP proofs enforce `DPOP_MAX_CLOCK_SKEW_SECONDS = 300` (±5 minutes, `packages/shared/src/dpop.ts:19`) and atomic replay prevention by creating a file per `sha256(thumbprint:jti)` (`apps/server/src/auth/dpop.ts:93-128`), pruned hourly when older than `REPLAY_MARKER_MAX_AGE = 1 day` (`replayMarkers.ts:22`).
   - Revoking "all other sessions" increments `otherSessionRevocations` under `connectTrustLock` (`EnvironmentAuth.ts:961-978`), preventing an in-flight pairing exchange started prior to revocation from issuing a surviving session.

### 3.2 Learning LAN and Tailscale Addresses After First Pairing

**Primary source files audited:**
- `apps/server/src/environment/DirectEndpoints.ts`
- `apps/server/src/startupAccess.ts`
- `apps/server/src/ws.ts`
- `packages/shared/src/hostClassification.ts`
- `packages/client-runtime/src/connection/routes.ts`
- `packages/client-runtime/src/connection/supervisor.ts`
- `packages/client-runtime/src/connection/registry.ts`

**Verified mechanics:**

1. **Server endpoint discovery (`DirectEndpoints.ts`, `startupAccess.ts`):**
   - When the server binds a non-loopback address (`0.0.0.0` / `::` / explicit LAN IP), `resolveBoundEndpoints` inspects `os.networkInterfaces()` and filters aggressively:
     - Excludes loopback (`127.0.0.0/8`, `::1`, `localhost`), link-local (`169.254.0.0/16`), and public IPs (`isAdvertisableAddress`, `DirectEndpoints.ts:50-51`).
     - Excludes virtual/container interfaces via regex `/^(docker|br-|veth|virbr|vmnet|vboxnet|vEthernet|podman|cni|flannel|cali|lxcbr|lxdbr|bridge[1-9]\d\d)/`, Linux container prefixes `/^(ve-|vb-|vz-)/`, Windows VirtualBox/VMware host-only MAC prefixes (`0a:00:27`, `00:50:56:c0:00`), and isolated Linux bridges without physical NIC uplinks in `/sys/class/net` (`startupAccess.ts:51-65`, `DirectEndpoints.ts:110-142`).
     - Detects cloud VMs via a 300 ms raw TCP connect to `169.254.169.254:80` and suppresses unroutable cloud-provider LAN IPs while keeping Tailscale addresses (`DirectEndpoints.ts:96,149-169`).
   - Tailscale interface classification (`DirectEndpoints.ts:54-59`, `hostClassification.ts:83-88`): identifies Tailscale by `/^tailscale/i` interface name, `.ts.net` MagicDNS suffix, or Tailscale's IPv6 ULA prefix `fd7a:115c:a1e0::/48` — deliberately **not** treating bare `100.64.0.0/10` as Tailscale because Cloudflare WARP and CGNAT share that IPv4 range (`catalog.ts:28-31`).
   - If Tailscale Serve HTTPS is enabled, `DirectEndpoints.resolve()` probes `https://<magicDnsName>[:port]/.well-known/t3/environment` (3 s timeout) and appends `{ kind: "tailnet", httpBaseUrl }` only if it answers with the server's own `environmentId`.
2. **Client ingestion & cleartext-downgrade prevention (`routes.ts:272-423`, `supervisor.ts:406-510`, `registry.ts:958-1017`):**
   - The server pushes `config.directEndpoints` on `subscribeServerConfig` snapshots (`ws.ts:392-425`).
   - `makeRouteLearner` deduplicates endpoint fingerprints and retries persistence with exponential backoff (`LEARNED_ROUTE_SAVE_RETRY_DELAY_MS = 1_000` up to `300_000`).
   - `mergeLearnedRoutes` rejects loopback addresses, skips plain `http:` endpoints when `allowInsecure` is false (HTTPS web mixed-content guard), and enforces **`sendsTokenInClear`** (`routes.ts:383-423`): a token paired over HTTPS, loopback, or Tailscale is **never** sent over a learned plain-HTTP LAN route.
   - Learned routes receive IDs `learned:<environmentId>:<origin>[@<sharedCredentialId>]`, set `learned: true`, borrow the parent route's credential, and are cascade-deleted if the parent route is removed (`routesAfterRemoving`, `routes.ts:488-502`).

### 3.3 Route Ordering, User Reordering, Unreachable-LAN Skip-then-Retry-Last & Route List UI

**Primary source files audited:**
- `packages/client-runtime/src/connection/routes.ts`
- `packages/client-runtime/src/connection/driver.ts`
- `packages/client-runtime/src/connection/supervisor.ts`
- `packages/client-runtime/src/connection/registry.ts`
- `apps/mobile/src/connection/runtime.ts`
- `apps/mobile/src/features/settings/EnvironmentRoutesSection.tsx`

**Verified mechanics:**

1. **Default priority ranks (`routes.ts:152-160`):**
   - `loopback: 0`, `lan: 1`, `tailnet: 2`, `vpn: 2`, `public: 3`, `ssh: 4`, `relay: 5`.
   - New routes are inserted via `insertRoute` according to rank; a freshly paired route of the same kind goes ahead (`aheadOfSameKind: true`, `routes.ts:178-188`).
2. **Two route-selection modes (`driver.ts:62-200`):**
   - `ROUTE_CHECK_TIMEOUT_MS = 2_500` (2.5 s unauthenticated `GET /.well-known/t3/environment` probe with `cache: "no-store"`).
   - `ROUTE_CHECK_HEAD_START_MS = 500` (500 ms shared head start).
   - **`"responsive"` mode** (default on desktop, web, iOS):
     1. Forks parallel probes for all `usableRoutes(entry)`.
     2. Iterates routes in saved priority order, racing each route's probe against the shared 500 ms `headStart` timer. Any route answering within 500 ms is attempted immediately in saved order.
     3. Routes still silent after 500 ms are **skipped for now** into `silent` (preventing an unreachable LAN from blocking Tailscale/relay for 2.5 s).
     4. If no head-start route connected, `Effect.raceAllFirst` drains `silent` as probes resolve up to 2.5 s; any that time out move to `stillSilent`.
     5. **`stillSilent` retry-last:** sorted back into original saved order and tried **last** only if nothing else connected — and short-circuited (`if (transient !== undefined) break;`) if another route already returned a retryable transient failure so the supervisor retries faster.
   - **`"saved"` mode** (used on Android in `apps/mobile/src/connection/runtime.ts:41` — `routeOrder: Platform.OS === "android" ? "saved" : "responsive"`):
     - Omits the 500 ms head start and waits up to 2.5 s per route in saved order so LAN and Tailscale direct routes get full time to respond on Android before falling back to relay; unreachable routes still defer to `stillSilent`.
3. **Automatic upgrade back to faster/higher-priority routes & anti-flap (`supervisor.ts:95-103, 210-217, 551-587, 1422-1431`):**
   - While connected on route index `> 0`, `checkBetterRoutes` probes routes `[0..current)` every `BETTER_ROUTE_CHECK_INTERVAL_MS = 60_000` (60 s).
   - Routes that stay `"silent"` back off exponentially: `60_000 * 2^failures` capped at `SILENT_ROUTE_BACKOFF_MAX_MS = 1_800_000` (30 min). A network change calls `forgetSilentRoutes` (bumping generation to discard stale in-flight results) so returning home upgrades immediately.
   - If a better route passes preflight (`"ready"`) but fails the subsequent connect attempt, it enters a `BETTER_ROUTE_COOLDOWN_MS = 300_000` (5 min) cooldown so a flaky LAN cannot bounce the session.
   - On mobile wake/resume (`supervisor.ts:76, 1183-1233`), if the live-socket health probe is still unanswered after `RESUME_REPLACEMENT_AFTER = 150 ms`, the supervisor races a fresh replacement connection beside the probe; whichever answers first wins.
4. **User reordering (`registry.ts:1043-1064`):**
   - `reorderRoutes(environmentId, routeIds)` validates that `routeIds` is an exact permutation of all saved routes (no duplicates, no omissions) under the per-environment lease lock.
5. **Route list UI (`EnvironmentRoutesSection.tsx`):**
   - Displays ordered routes with kind-specific icons (`wifi`, `point.3.connected.trianglepath.dotted`, `lock`, `globe`, `terminal`, `cloud`).
   - Edit mode exposes drag handles (`SettingsDragHandle`) with animated re-ordering (`react-native-reanimated`), optimistic `pendingRouteOrder` state (`routes.ts:524-532`) that auto-clears once persisted order catches up, and removal buttons gated by `canRemoveRoute` (forbids removing learned routes or the last remaining route).
   - Status badges: **`In use`** on the active route, **`Sign-in refused`** on any route in `refusedRouteIds` with recovery hint, and **`· found automatically`** subtitle on learned routes.

### 3.4 Per-Route and Per-Device Permissions

**Primary source files audited:**
- `packages/contracts/src/auth.ts`
- `packages/shared/src/authScopeOptions.ts`
- `apps/server/src/auth/RpcAuthorization.ts`
- `apps/server/src/auth/http.ts`
- `packages/client-runtime/src/connection/pullRequestRoutingPermissions.ts`
- `apps/mobile/src/features/settings/EnvironmentRoutesSection.tsx`

**Verified mechanics:**

- **17 active granular scopes** (`AuthGrantScope` in `contracts/src/auth.ts:31-80`): `orchestration:read/operate`, `settings:write`, `providers:manage`, `environment:maintain`, `preview:operate`, `diagnostics:read`, `terminal:read/operate`, `source-control:write`, `filesystem:read/write`, `access:read/write`, `relay:read/write/configure` (plus retired `review:write` decoded for backward compatibility only).
- **Static + payload-aware per-RPC enforcement (`RpcAuthorization.ts`):** Every WebSocket RPC declares a required scope in `RPC_REQUIRED_SCOPES` (missing declaration throws). Certain payloads require additional scopes (e.g., `providers:manage` when referencing secrets; `orchestration:operate` when saving executable project scripts).
- **Per-route credential & permission scoping:** Because each manually paired route can hold its own token minted with distinct scopes, `EnvironmentRoutesSection.tsx:164-175` inspects the active session's scopes and explicitly warns: *"Applies to the route marked In use. Other routes may have different permissions and have not been checked."*
- **Route-set trust key (`pullRequestRoutingPermissions.ts:29-40`):** Client-side PR routing permissions (`"off" | "read" | "read-write"`) are keyed to a sorted canonical serialization of all non-learned route endpoints—so **reordering routes keeps trust**, while **adding or changing an address revokes it**.
- **Per-device trust & revocation (`EnvironmentAuth.ts:1302-1379`, `contracts/src/auth.ts:343-350`):** When `requireConnectDeviceApproval` is enabled, untrusted DPoP keys receive a pending credential and display an 8-character `XXXX-XXXX` verification code derived from the key thumbprint; revoking a device key immediately revokes all sessions and pending links bound to that key.

### 3.5 T3 Connect, Cloudflare Tunnel, `cloudflared` Binary Management & Clerk Relay (Replaced by `iroh`)

**Exact modules audited and targeted for full replacement:**

| Subsystem | Audited T3 Code Files | What T3 Does | Why Brimdrop Replaces It |
| :--- | :--- | :--- | :--- |
| **`cloudflared` downloader & verifier** | `packages/shared/src/relayClient.ts` | Downloads pinned `cloudflared` `2026.10.4` (min `2026.10.3`) from GitHub Releases for 6 OS/arch targets, verifies SHA-256, manages directory install locks, runs `cloudflared version` probe, atomically activates under `tools/cloudflared/`. | Mac App Store App Sandbox forbids downloading and executing unbundled third-party binaries; adds ~35–50 MB Go daemon overhead. |
| **`cloudflared` process supervisor** | `apps/server/src/cloud/ManagedEndpointRuntime.ts`, `apps/server/src/cloud/managedTunnelStartup.ts`, `apps/server/src/cloud/RelayClientLedger.ts` | Spawns `cloudflared tunnel --no-autoupdate --metrics 127.0.0.1:0 run` with `TUNNEL_POST_QUANTUM=true` and `TUNNEL_TOKEN`, polls `/ready` + `/config` metrics, detects QUIC stalls (30 stalls/5m or 3 startup failures) and persists 24 h HTTP/2 fallback. | Replaced by in-process Rust `iroh::Endpoint` library linked statically into macOS & Android binaries (zero child processes). |
| **Cloud link & edge diagnostics** | `apps/server/src/cloud/CloudLink.ts`, `apps/server/src/cloud/ConnectReachability.ts`, `apps/server/src/cloud/CliTokenManager.ts` | Mutual Ed25519 JWT link proofs, probes `region1/2.v2.argotunnel.com:7844`, DoH `1.1.1.1`, Cloudflare HTTP `530` error codes `1033`/`1016`, restarts wedged `cloudflared`. | Replaced by native `iroh` direct QUIC path telemetry and self-hosted `iroh-relay` health checks. |
| **Cloudflare Tunnel + DNS provisioning** | `infra/relay/src/environments/ManagedEndpointProvider.ts`, `ManagedEndpointAllocations.ts`, `ManagedEndpointReaper.ts`, `CloudflareApiPause.ts`, `ManagedTunnelLimits.ts` | Provisions per-host Cloudflare Tunnels and proxied CNAME DNS records via Cloudflare API, manages account-wide HTTP 429 pause gates, reaps idle tunnels after 5–10 min offline, enforces 3-host free cap (10/100 via T3 Chat). | Eliminated completely. `iroh` needs zero DNS records, zero per-user tunnels, and zero Cloudflare API quotas. |
| **Clerk identity & cloud relay Worker** | `infra/relay/package.json`, `infra/relay/src/http/Api.ts`, `infra/relay/src/auth/RelayTokens.ts`, `CloudMintSigner.ts`, `EnvironmentConnector.ts`, `infra/relay/src/accounts/AccountDeletion.ts`, `infra/relay/src/t3chat/T3ChatAccounts.ts`, `apps/mobile/src/features/cloud/CloudAuthProvider.tsx`, `apps/desktop/package.json` (`@clerk/electron`) | Authenticates users via Clerk (`@clerk/backend`, `@clerk/expo`, `@clerk/electron`), verifies Svix Clerk webhooks, brokers DPoP-bound bootstrap mints through Cloudflare Workers + PlanetScale Postgres + Durable Objects. | Eliminated completely. Brimdrop requires zero cloud accounts; peers authenticate directly via Ed25519 `NodeId` + one-time QR pairing, with a stateless ~$4–5/mo `iroh-relay` forwarding only E2E-encrypted QUIC packets. |

### 3.6 Tailscale HTTPS Route Support

**Primary source files audited:**
- `packages/tailscale/src/tailscale.ts`
- `apps/server/src/cli/pair.ts`
- `apps/server/src/environment/DirectEndpoints.ts`

**Verified mechanics:**

- Executes `tailscale status --json` (`TAILSCALE_STATUS_TIMEOUT = 3_500 ms`, `TAILSCALE_KILL_GRACE = 500 ms`) to parse `BackendState === "Running"`, `Self.DNSName` (trailing dot stripped), `Self.TailscaleIPs` (`100.64.0.0/10`), and `Self.CapMap.https` (`httpsServeEnabled`).
- Redacts/classifies CLI stderr into structured enum values (`no-existing-handler`, `not-logged-in`, `not-running`, `permission-denied`, `unsupported-target`, `unknown`) so `tskey-…` auth keys or node names never leak into logs (`tailscale.ts:45-76`).
- Checks `tailscale serve status --json` (`parseTailscaleServeRootHolders`, `readTailscaleServeRootHolder`) before configuring Serve, classifying the root handler on port 443 as `"none" | "ours" | "dead" | "other"` so it never overwrites another live service.
- Enables Serve via `tailscale serve --bg --https=<port> http://127.0.0.1:<localPort>` and removes only its own mount via `tailscale serve --https=<port> --set-path=/ off` (avoiding wiping unrelated handlers).
- Verifies reachability via `probeTailscaleHttpsEndpoint` (`GET /.well-known/t3/environment`, 2.5 s timeout, retried 5× at 1 s intervals in `cli/pair.ts:56-57` to accommodate first-time ACME cert provisioning) and checks `environmentId` match.

---

## 4. Module-by-Module Reuse Decision Table

> **Decision categories:**
> - **Liftable:** Source code can be copied directly into Brimdrop under MIT. *(None of T3's TypeScript/Electron/RN runtime modules qualify for literal code lifting because Brimdrop's stack is native Rust + Swift + Kotlin.)*
> - **Port-Design-Only:** Clean-room reimplementation of proven state machines, security invariants, and constants in Rust/Swift/Kotlin, with factual MIT design attribution and zero T3 branding.
> - **Replace:** Removed entirely and replaced with Brimdrop's `iroh` QUIC + self-hosted `iroh-relay` + native OS architecture.

| T3 Code Module / Relative Path(s) | Audited Capability | Decision | Brimdrop Target Module | Rationale & License/Trademark Notes |
| :--- | :--- | :--- | :--- | :--- |
| `apps/server/src/auth/PairingGrantStore.ts`, `apps/server/src/persistence/AuthPairingLinks.ts`, `packages/contracts/src/auth.ts` | 5-min TTL one-time pairing tokens, atomic single-use consume-only-if-valid, scope narrowing, metadata-only listing | **Port-Design-Only** | `core/crates/brimdrop-core/src/pairing.rs` | Reimplemented in Rust with 256-bit CSPRNG tokens (upgrading from 60-bit 12-char codes) and atomic check-before-consume invariant. MIT design attribution; zero T3 code copied. |
| `packages/shared/src/remote.ts`, `apps/mobile/src/features/connection/pairing.ts`, `ConnectionsNewRouteScreen.tsx` | QR URI parsing, token-in-fragment discipline, store-build guard against unsolicited deep-link prefill | **Port-Design-Only** | `core/crates/brimdrop-core/src/pairing.rs`, `android/` & `macos/` UI | Replaced `t3code://pair` with brand-clean `brimdrop://pair?...` carrying `NodeId`, 256-bit token, relay URL, and LAN/Tailscale hints. Retain store-build anti-injection confirmation guard. |
| `apps/server/src/auth/SessionStore.ts`, `EnvironmentAuth.ts`, `dpop.ts`, `replayMarkers.ts`, `packages/shared/src/dpop.ts` | Device-key-bound sessions, 30-day inactivity window, ±300 s clock skew guard, atomic replay rejection, revocation-epoch race guard | **Port-Design-Only** | `core/crates/brimdrop-core/src/session.rs` | Reimplemented in Rust for persistent QUIC sessions (`SessionStore` JSON + sliding-window sequence bitmap + ±300 s timestamp skew check + instant revocation). |
| `apps/server/src/environment/DirectEndpoints.ts`, `startupAccess.ts`, `packages/shared/src/hostClassification.ts` | Advertising LAN & Tailscale endpoints while excluding loopback, link-local, virtual/container NICs, public IPs; distinguishing `.ts.net` / `fd7a:115c:a1e0::/48` from CGNAT | **Port-Design-Only** | `core/crates/brimdrop-core/src/route.rs`, `transport.rs` | Crucial interface-filtering and host-classification heuristics reimplemented in Rust so Brimdrop never advertises Docker/VMware/`bridge100` IPs or confuses WARP with Tailscale. |
| `packages/client-runtime/src/connection/routes.ts`, `driver.ts`, `supervisor.ts`, `registry.ts`, `apps/mobile/src/connection/runtime.ts` | Route priority rank, 2.5 s probe + 500 ms responsive head start vs Android saved-order, unreachable-LAN skip-then-retry-last, 60 s upgrade probe + 30 m silent backoff + 5 m flap cooldown + 150 ms wake race, exact-permutation reorder | **Port-Design-Only** | `core/crates/brimdrop-core/src/route.rs`, `transport.rs` | Core multi-route resilience design reimplemented in Rust with EWMA RTT/throughput ordering and `iroh` direct/relay integration. |
| `apps/mobile/src/features/settings/EnvironmentRoutesSection.tsx` | Route priority drag-to-reorder UI, `In use` / `Sign-in refused` pills, `found automatically` labels, active-route permissions display, last-route removal guard | **Port-Design-Only** | `macos/` (SwiftUI) & `android/` (Jetpack Compose) | Native SwiftUI and Compose views inspired by the UX clarity (route list, drag handles, status badges, per-route permission toggles), built 100% natively with Brimdrop visual identity. |
| `apps/server/src/auth/RpcAuthorization.ts`, `packages/client-runtime/src/connection/pullRequestRoutingPermissions.ts` | Per-operation scope checks, route-set trust preservation across reordering, revocation on address change | **Port-Design-Only** | `core/crates/brimdrop-core/src/session.rs`, `route.rs`, `protocol.rs` | Simplified from 17 coding-agent RPC scopes to Brimdrop's 3 per-route capability scopes (`notifications`, `clipboard`, `files`) enforced on both sender and receiver. |
| `packages/tailscale/src/tailscale.ts`, `apps/server/src/cli/pair.ts` | Tailscale HTTPS endpoint URL validation, peer-identity probe before auth, optional Serve integration | **Port-Design-Only** | `core/crates/brimdrop-core/src/route.rs` | Brimdrop supports optional user-configured or learned `TailscaleHttps` (`https://*.ts.net`) routes with strict HTTPS-only validation and identity probe; macOS sandboxed app does **not** spawn external `tailscale` CLI binaries directly. |
| `packages/shared/src/relayClient.ts`, `apps/server/src/cloud/ManagedEndpointRuntime.ts`, `managedTunnelStartup.ts`, `RelayClientLedger.ts` | Downloading, checksum-verifying, spawning, and supervising `cloudflared` daemon | **Replace** | `core/crates/brimdrop-core/src/transport.rs` (`iroh`) | Completely replaced by embedded Rust `iroh` QUIC endpoint. Zero helper binaries; clean Mac App Store Sandbox compliance. |
| `apps/server/src/cloud/CloudLink.ts`, `ConnectReachability.ts`, `CliTokenManager.ts` | T3 Connect cloud-link JWTs, Cloudflare edge reachability probes, CLI OAuth device flow | **Replace** | `core/crates/brimdrop-core/src/transport.rs` | Replaced by direct peer-to-peer `iroh` NodeId authentication and local health telemetry. |
| `infra/relay/**` (`Api.ts`, `ManagedEndpointProvider.ts`, `EnvironmentConnector.ts`, `RelayTokens.ts`, `T3ChatAccounts.ts`, `AccountDeletion.ts`, etc.) | Cloudflare Worker broker, Cloudflare Tunnel + DNS API provisioning, PlanetScale DB, Durable Objects, Clerk JWT/webhook verification | **Replace** | `relay/` (self-hosted `iroh-relay` Docker / Fly.io package) | Replaced by stateless self-hosted `iroh-relay` (~$4–5/mo fixed VPS) carrying only E2E-encrypted QUIC packets with zero accounts or user DB. |
| `apps/mobile/src/features/cloud/CloudAuthProvider.tsx`, `@clerk/expo`, `@clerk/electron` | Clerk cloud user authentication on mobile & desktop | **Replace** | None (removed) | Brimdrop has zero cloud user accounts. Pairing is purely device-to-device. |
| `apps/desktop/**`, `apps/mobile/**`, `apps/web/**`, `apps/server/**` (agent providers, PTY, git worktrees, browser preview, MCP) | Electron/Expo/Web shells & coding-agent orchestration | **Replace** | `macos/` (SwiftUI), `android/` (Kotlin), `core/` (Rust) | Out of scope for Brimdrop; native SwiftUI + Kotlin + Rust yields dramatically lower RAM/battery usage and first-class OS integration. |
| `assets/**`, `T3Wordmark`, `t3code://`, `t3.codes`, `com.t3tools.t3code` | Brand assets, wordmarks, icons, domains, URL schemes | **Replace (Strictly Prohibited)** | Brimdrop brand assets, `brimdrop://` | Explicitly excluded from MIT by `TRADEMARK.md`. Zero reuse. |

---

## 5. Key Takeaways Applied to Brimdrop Architecture

1. **Never burn a pairing token on validation failure:** Verify peer `NodeId`, expiry, revocation, and scope intersection atomically before marking a one-time pairing token consumed.
2. **Never leak or downgrade credentials:** Never send credentials to an unverified LAN IP, never allow plain-HTTP fallback on Tailscale routes, and never return raw pairing secrets in read/list APIs.
3. **Skip dead LANs fast, retry them last, upgrade cleanly when home:** Probe routes in parallel (2.5 s timeout, 500 ms head start in responsive mode / saved-order option on Android), skip unreachable LANs into a retry-last bucket, probe higher-priority routes every 60 s with exponential silent backoff (max 30 m, instant reset on network change), and enforce a 5-minute cooldown if a probed route fails handshake.
4. **Race wake/resume reconnects:** After sleep/Doze wake, if a live-link probe does not answer within 150 ms, dial a replacement connection in parallel to stay comfortably under the `<3s` reconnect gate.
5. **Eliminate all external daemon and SaaS tax:** Replacing `cloudflared` + Cloudflare Tunnel API + Clerk with embedded Rust `iroh` + a stateless self-hosted `iroh-relay` removes Mac App Store sandbox blockers, eliminates per-user SaaS cost, and guarantees end-to-end encryption across every route.
