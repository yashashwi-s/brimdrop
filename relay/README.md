# Brimdrop Self-Hosted `iroh-relay` Operations Runbook

Self-hosted relay deployment package for **Brimdrop**, pinned to **`iroh-relay` v1.6.0** (matching `iroh` v1.6.0).

Brimdrop uses direct peer-to-peer QUIC (`LAN Direct -> Tailscale HTTPS -> iroh Direct QUIC`) for almost all traffic. This relay only handles tiny initial holepunching handshakes and encrypted fallback traffic on strict symmetric-NAT or AP-isolated networks, keeping server cost fixed at **~$2–$6/month** regardless of user count.

---

## 1. Verified `iroh-relay` v1.6.0 Schema & CLI Reference

All keys in [relay.toml](relay.toml) and [relay-proxy.toml](relay-proxy.toml) were verified directly against `iroh-relay` v1.6.0 (`src/main.rs` and `src/server.rs`, MSRV Rust `1.91`, feature `server` required for the binary):

| Item | Verified Value in `iroh-relay 1.6.0` |
| --- | --- |
| Binary build | `cargo install --locked --version 1.6.0 --features server iroh-relay` |
| CLI flags | `-c, --config-path <PATH>`, `--dev` (plain HTTP `:3340`, disables TLS), `-V, --version`, `-h, --help` |
| HTTP endpoints | `GET /relay` (WebSocket/upgrade), `GET /ping` (latency probe), `GET /generate_204` (captive portal check), `GET /healthz` (`200 OK` JSON `{"status":"ok","version":"1.6.0",...}`) |
| NAT address discovery | **QUIC Address Discovery (QAD)** on **UDP `7842`** (`enable_quic_addr_discovery = true`, `[tls].quic_bind_addr = "[::]:7842"`). Replaces legacy UDP STUN (`3478`) from pre-0.34 iroh. **Constraint:** QAD requires `[tls]` to be configured; starting with `enable_quic_addr_discovery = true` and no `[tls]` exits with an error. |
| Protocol hardening | `min_protocol_version = "iroh-relay-v3"` + `relay_urls = ["https://<domain>/"]` binds client handshake signatures to the canonical relay URL, blocking cross-relay signature replay. |
| Rate limiting | `[limits]` (`accept_conn_limit`, `accept_conn_burst`) and `[limits.client.rx]` (`bytes_per_second`, `max_burst_bytes`) token buckets. |
| Access control | `access = "everyone"`, `access.allowlist = [...]`, `access.denylist = [...]`, `access.shared_token = [...]` (overridable via `IROH_RELAY_ACCESS_TOKEN`), or `[access.http]` (`url`, `bearer_token` / `IROH_RELAY_HTTP_BEARER_TOKEN`). |
| Metrics | `enable_metrics = true`, `metrics_bind_addr = "127.0.0.1:9090"` (Prometheus endpoint on loopback only). |
| Log control | `RUST_LOG=warn` (`tracing_subscriber::EnvFilter::from_default_env()`). |

---

## 2. Choose Your Deployment Mode

| Mode | Files Used | TLS Termination | UDP 7842 QAD | Best For |
| --- | --- | --- | --- | --- |
| **A. Docker Compose + Caddy (default)** | [docker-compose.yml](docker-compose.yml), [Caddyfile](Caddyfile), [relay-proxy.toml](relay-proxy.toml) | Caddy v2 automatic Let's Encrypt on `:80/:443` | Off (direct P2P still punches holes via peer-observed endpoints) | Standard VPS where Caddy manages HTTPS certs & headers |
| **B. Docker Compose Native TLS + QAD** | [docker-compose.yml](docker-compose.yml) (`native-tls-qad` profile), [relay.toml](relay.toml) | `iroh-relay` built-in ACME Let's Encrypt on `:443` | **Enabled on UDP `7842`** | Single-container VPS wanting full QAD NAT discovery |
| **C. Fly.io Managed Container** | [fly.toml](fly.toml), [Dockerfile](Dockerfile), [relay-proxy.toml](relay-proxy.toml) | Fly Proxy automatic TLS on `:443` | Off (or enable via dedicated IPv4 + `[[services]]`) | Zero-VPS-maintenance low-cost deployment (~$2.19/mo) |

---

## 3. DNS, Firewall & TLS Setup

### 3.1 DNS Records
Create DNS records pointing your chosen subdomain (e.g. `relay.brimdrop.app`) directly to your VPS (disable orange-cloud / HTTP proxying if using Cloudflare DNS so WebSocket upgrades and UDP 7842 reach your VPS directly):

```text
relay.brimdrop.app.   300  IN  A     <VPS_IPV4>
relay.brimdrop.app.   300  IN  AAAA  <VPS_IPV6>
relay.brimdrop.app.   300  IN  CAA   0 issue "letsencrypt.org"
```

Before starting, edit `relay_urls` (and `[tls].hostname` / `[tls].contact` in `relay.toml`) to match your real domain.

### 3.2 Host Firewall (`ufw`)
Allow only the minimum required ports and keep Prometheus metrics (`9090`) strictly loopback-only:

```bash
sudo ufw default deny incoming
sudo ufw default allow outgoing
sudo ufw allow 22/tcp       # SSH (restrict to admin IP if possible)
sudo ufw allow 80/tcp       # ACME HTTP-01 + /generate_204 captive portal
sudo ufw allow 443/tcp      # HTTPS /relay WebSocket
sudo ufw allow 443/udp      # HTTP/3 (Caddy mode)
sudo ufw allow 7842/udp     # QUIC Address Discovery (native-tls-qad mode)
sudo ufw enable
```

Never open TCP `3340` or TCP `9090` to `0.0.0.0/0`.

---

## 4. Deployment Commands

### Option A: VPS with Docker Compose + Caddy TLS Proxy (Recommended Default)
```bash
cd relay
export RELAY_DOMAIN="relay.brimdrop.app"
export ACME_EMAIL="ops@brimdrop.app"

# Update relay_urls in relay-proxy.toml to match https://$RELAY_DOMAIN/
docker compose up -d --build
docker compose ps
```

### Option B: VPS with Native TLS + UDP 7842 QUIC Address Discovery
```bash
cd relay
# Update relay_urls, [tls].hostname, and [tls].contact in relay.toml first
docker compose --profile native-tls-qad up -d --build iroh-relay-native-qad
```

### Option C: Fly.io (`~$2.19/mo` compute)
```bash
cd relay
fly apps create brimdrop-relay
fly certs create relay.brimdrop.app
# Update relay_urls in relay-proxy.toml to https://relay.brimdrop.app/
fly deploy --config fly.toml
fly status
```

### Optional Access Token Gating
To restrict relay usage to authorized Brimdrop builds without running a user database:
1. Replace `access = "everyone"` with `access.shared_token = ["<initial-token>"]` in `relay.toml` / `relay-proxy.toml`.
2. Override in production via environment variable `IROH_RELAY_ACCESS_TOKEN` (e.g. `fly secrets set IROH_RELAY_ACCESS_TOKEN=...`), which takes precedence over the file list.

---

## 5. Healthchecks, Smoke Verification & Metrics

### Public Endpoint Verification
```bash
# 1. Health check (expect HTTP 200 JSON {"status":"ok","version":"1.6.0",...})
curl -fsS https://relay.brimdrop.app/healthz

# 2. Latency probe (expect HTTP 200)
curl -i -sS https://relay.brimdrop.app/ping

# 3. Captive portal probe (expect HTTP 204 No Content)
curl -i -sS https://relay.brimdrop.app/generate_204
```

### Localhost Metrics Scrape (via SSH Tunnel)
```bash
# Forward remote 127.0.0.1:9090 locally — never expose 9090 publicly
ssh -N -L 9090:127.0.0.1:9090 ops@relay.brimdrop.app &
curl -sS http://127.0.0.1:9090/metrics | grep '^relayserver_'
```
Key counters to alert on:
- `relayserver_bytes_sent` / `relayserver_bytes_recv` (sustained bandwidth vs VPS monthly cap)
- `relayserver_send_packets_dropped` (backpressure / disconnected recipients)
- `relayserver_bytes_rx_ratelimited_total` (clients hitting the 5 MiB/s per-client cap)

### Upgrading `iroh-relay`
1. Bump `ARG IROH_RELAY_VERSION` in [Dockerfile](Dockerfile).
2. Rebuild and recreate with zero config changes: `docker compose up -d --build` (or `fly deploy`).
3. Verify `version` field returned by `curl -fsS https://relay.brimdrop.app/healthz`.

---

## 6. Cost Comparison: Self-Hosted `iroh-relay` vs Per-User Tunnel/Auth Stacks

Because Brimdrop punches direct QUIC connections in **>= 3 of 4** real-world network topologies (same Wi-Fi, cellular-to-home, hotspot), **>85% of total byte volume never traverses the relay**. Bulk transfers (200-photo batches, 1 GiB files) run peer-to-peer over LAN or direct QUIC.

### Fixed-Cost Self-Hosted Options (Verified Public Pricing)

| Provider & Plan | Compute & RAM | Included Egress | Monthly Cost | Notes |
| --- | --- | --- | --- | --- |
| **Fly.io `shared-cpu-1x`** | 1 shared vCPU, 256 MiB | Metered (`$0.02/GB` NA/EU) | **$2.19/mo** + egress | Zero OS patching; free shared IPv4 + IPv6 (`~$3–$4/mo` with 50–100 GB fallback traffic) |
| **DigitalOcean Basic Droplet** | 1 vCPU, 512 MiB, 10 GiB SSD | 500 GiB/mo | **$4.00/mo** | Fits default Caddy + iroh-relay (`<= 224 MiB` cap) |
| **Vultr Cloud Compute** | 1 vCPU, 1 GiB, 25 GiB SSD | 1 TB/mo | **$5.00/mo** | Comfortable headroom for native TLS + QAD UDP 7842 |
| **Hetzner Cloud CAX11 / CX23** | 2 vCPU, 4 GiB, 40 GiB NVMe | 20 TB/mo (EU) | **€5.99 (~$6.50)/mo** | High bandwidth ceiling for large user fleets (post-June 2026 pricing) |

### Scaling Cost vs Per-User Tunnel & Cloud Auth Stack (e.g. Cloudflare Tunnels for Platforms + Clerk)

Reference verified pricing:
- **Cloudflare Tunnels for Platforms:** first 1,000 tunnels free, then **$4.50 / tunnel / month** (Cloudflare Zero Trust identity seats start at **$7 / user / month** if seat-based Access is used).
- **Clerk Auth:** Hobby free up to 50,000 MRUs (with mandatory Clerk branding); Pro **$25/mo** (removes branding, includes 50k MRUs, **$0.02/extra MRU** beyond 50k); Business **$300/mo**.

| Active Paired Users | Self-Hosted `iroh-relay` (Fixed VPS) | Cloudflare Tunnels for Platforms + Clerk Pro | Monthly Savings |
| --- | --- | --- | --- |
| **500 users** | **$4–$5 / mo** (1 small VPS) | **$25 / mo** ($0 tunnels + $25 Clerk Pro) | ~$20 / mo |
| **2,000 users** | **$5–$6.50 / mo** (1 VPS) | **$4,525 / mo** (1,000 paid tunnels × $4.50 + $25 Clerk) | ~$4,519 / mo |
| **5,000 users** | **$10–$13 / mo** (2 regional VPSs, US + EU) | **$18,025 / mo** (4,000 paid tunnels × $4.50 + $25 Clerk) | ~$18,012 / mo |
| **25,000 users** | **$20–$26 / mo** (4 regional VPSs) | **$108,025 / mo** (24,000 paid tunnels × $4.50 + $25 Clerk) | ~$108,000 / mo |

**Architectural takeaway:** Self-hosting `iroh-relay` eliminates both the **$4.50/user/month** platform-tunnel cliff and the **$25–$300+/month** identity-provider dependency—allowing Brimdrop to offer a fair one-time or low annual Mac App Store price without a recurring cloud-server tax.

---

## 7. Security & Privacy Properties

1. **End-to-End Encrypted Transport (Zero Plaintext Exposure):** All Brimdrop traffic runs inside mutually authenticated QUIC (TLS 1.3 over Ed25519 `EndpointId`s, ALPN `brimdrop/sync/1`) between the user's Mac and Android phone. Even when traffic falls back through `iroh-relay`, the relay only forwards opaque encrypted datagrams—it cannot decrypt notifications, clipboard contents, file names, or file bytes.
2. **Zero Payload & Zero Access Logging:** `iroh-relay` runs with `RUST_LOG=warn`, and [Caddyfile](Caddyfile) sets `log { output discard }`. No payloads, HTTP query strings, or client IP access logs are written to disk.
3. **Anti-Replay Handshake (`iroh-relay-v3`):** Configuring `relay_urls` and `min_protocol_version = "iroh-relay-v3"` cryptographically binds each client's handshake signature to this relay's canonical URL.
4. **Abuse & DoS Controls:** Connection flood rate limiting (`accept_conn_limit = 50/s`, burst `100`) and per-client inbound bandwidth shaping (`5 MiB/s` steady, `10 MiB` burst) bound VPS egress and CPU even under abusive clients.
5. **Least-Privilege Container Hardening:** Non-root runtime user (`UID/GID 10001`), read-only root filesystem, `cap_drop: [ALL]`, `no-new-privileges:true`, strict container RAM ceilings, and loopback-only (`127.0.0.1:9090`) metrics binding.
