use std::collections::{BTreeSet, VecDeque};
use std::fs;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Live transfer progress callback receiving `(bytes_transferred, total_bytes, throughput_mbps)`.
pub type TransferProgressCallback = Arc<dyn Fn(u64, u64, f64) + Send + Sync>;

/// Callback invoked on the sender right after sending an offer (and periodically while waiting)
/// so the UI can show `"Waiting for <device> to accept…"` instead of `0%`.
pub type TransferWaitingCallback = Arc<dyn Fn() + Send + Sync>;

/// Live incoming transfer progress callback receiving `(transfer_id, file_name, bytes_received, total_bytes, throughput_mbps)`.
pub type TransferRecvProgressCallback = Arc<dyn Fn(&str, &str, u64, u64, f64) + Send + Sync>;

/// Rolling sliding-window throughput estimator (decimal MB/s) covering the trailing 2 seconds.
/// Avoids artificial speed decay caused by pre-accept waits, initial QUIC send-buffer bursts,
/// or end-of-transfer SHA-256 finalization tails.
#[derive(Debug)]
pub struct SlidingThroughput {
    window: Duration,
    started: Instant,
    samples: VecDeque<(Instant, u64)>,
}

impl SlidingThroughput {
    pub const DEFAULT_WINDOW: Duration = Duration::from_secs(2);

    pub fn new(started: Instant) -> Self {
        Self::with_window(started, Self::DEFAULT_WINDOW)
    }

    pub fn with_window(started: Instant, window: Duration) -> Self {
        let mut samples = VecDeque::with_capacity(32);
        samples.push_back((started, 0));
        Self {
            window,
            started,
            samples,
        }
    }

    /// Records `cumulative_bytes` observed at `now` and returns instantaneous decimal MB/s over
    /// the trailing sliding window.
    pub fn record(&mut self, now: Instant, cumulative_bytes: u64) -> f64 {
        self.samples.push_back((now, cumulative_bytes));
        let cutoff = now.checked_sub(self.window).unwrap_or(self.started);
        while self.samples.len() > 2 && self.samples[1].0 <= cutoff {
            self.samples.pop_front();
        }
        let (base_t, base_bytes) = self.samples.front().copied().unwrap_or((self.started, 0));
        let dt = now.saturating_duration_since(base_t).as_secs_f64();
        if dt < 0.001 {
            return 0.0;
        }
        let delta_bytes = cumulative_bytes.saturating_sub(base_bytes);
        (delta_bytes as f64 / 1_000_000.0) / dt
    }

    /// Overall average decimal MB/s since `started`.
    pub fn overall_mbps(&self, now: Instant, total_bytes: u64) -> f64 {
        let dt = now
            .saturating_duration_since(self.started)
            .as_secs_f64()
            .max(0.001);
        (total_bytes as f64 / 1_000_000.0) / dt
    }
}

use iroh::address_lookup::memory::MemoryLookup;
use iroh::endpoint::{
    presets, AckFrequencyConfig, Connection, IdleTimeout, MtuDiscoveryConfig, QuicTransportConfig,
};
#[cfg(target_os = "android")]
use iroh::address_lookup::{DnsAddressLookup, PkarrPublisher, PkarrResolver};
#[cfg(target_os = "android")]
use iroh::endpoint::{NetReportConfig, PortmapperConfig};
use iroh::{Endpoint, EndpointAddr, EndpointId, RelayMode, RelayUrl, SecretKey, TransportAddr};
use tokio::io::AsyncWriteExt;
use tokio::sync::Semaphore;

/// High QUIC stream priority for latency-sensitive control streams (notifications, replies, media, clipboard).
pub const CONTROL_STREAM_PRIORITY: i32 = 10;
/// Low QUIC stream priority for bulk file transfers so control streams preempt immediately.
pub const BULK_STREAM_PRIORITY: i32 = -10;

use crate::error::{BrimdropError, Result};
use crate::pairing::{now_unix_millis, now_unix_secs};
use crate::protocol::{
    read_envelope, read_framed, write_envelope, write_framed, WireEnvelope, WireFrame, BRIMDROP_ALPN,
};
use crate::route::{RouteManager, WAKE_RACE_THRESHOLD_MS};
use crate::transfer::{
    BatchManifest, BatchTransferSummary, ChunkFrame, FileManifest, FileReceiver, FileSender,
    TransferCheckpoint,
};

#[derive(Debug, Clone)]
pub enum TransportRelayMode {
    /// Use iroh's default relay servers.
    Default,
    /// Disable relay completely (pure direct LAN/loopback, ideal for local tests & offline LAN).
    Disabled,
    /// Use self-hosted Brimdrop relay URL(s).
    Custom(Vec<String>),
}

#[derive(Debug, Clone)]
pub struct TransportConfig {
    pub data_dir: PathBuf,
    pub relay_mode: TransportRelayMode,
    /// Enables public n0 DNS/Pkarr address lookup when `true`; `false` uses local `MemoryLookup` only.
    pub enable_n0_discovery: bool,
    /// Optional explicit IPv4/IPv6 bind socket address (e.g. `127.0.0.1:0` for isolated loopback).
    pub bind_addr: Option<SocketAddr>,
}

impl TransportConfig {
    pub fn local_direct(data_dir: impl AsRef<Path>) -> Self {
        Self {
            data_dir: data_dir.as_ref().to_path_buf(),
            relay_mode: TransportRelayMode::Disabled,
            enable_n0_discovery: false,
            bind_addr: Some(SocketAddr::from(([127, 0, 0, 1], 0))),
        }
    }

    pub fn production(data_dir: impl AsRef<Path>, custom_relays: Option<Vec<String>>) -> Self {
        let relay_mode = match custom_relays {
            Some(urls) if !urls.is_empty() => TransportRelayMode::Custom(urls),
            _ => TransportRelayMode::Default,
        };
        Self {
            data_dir: data_dir.as_ref().to_path_buf(),
            relay_mode,
            enable_n0_discovery: true,
            bind_addr: None,
        }
    }
}

/// Loads an existing 32-byte Ed25519 iroh `SecretKey` from `<data_dir>/node.key`, or creates one.
pub fn load_or_generate_secret_key(data_dir: &Path) -> Result<SecretKey> {
    fs::create_dir_all(data_dir)?;
    let key_path = data_dir.join("node.key");
    if key_path.exists() {
        let raw = fs::read_to_string(&key_path)?;
        let bytes = hex::decode(raw.trim())
            .map_err(|e| BrimdropError::Storage(format!("corrupt node.key hex: {e}")))?;
        let arr: [u8; 32] = bytes
            .try_into()
            .map_err(|_| BrimdropError::Storage("node.key must be 32 bytes".into()))?;
        Ok(SecretKey::from_bytes(&arr))
    } else {
        let key = SecretKey::generate();
        let encoded = hex::encode(key.to_bytes());
        let tmp = key_path.with_extension("key.tmp");
        fs::write(&tmp, encoded)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600));
        }
        fs::rename(&tmp, &key_path)?;
        Ok(key)
    }
}

/// Real `iroh` QUIC transport wrapper with learned-address injection (`MemoryLookup`),
/// fast reconnect targeting `<3s`, and streaming file/batch transfers.
#[derive(Clone)]
pub struct IrohTransport {
    endpoint: Endpoint,
    memory_lookup: MemoryLookup,
}

impl IrohTransport {
    pub async fn bind(config: &TransportConfig) -> Result<Self> {
        let secret_key = load_or_generate_secret_key(&config.data_dir)?;
        let memory_lookup = MemoryLookup::new();

        let relay_mode = match &config.relay_mode {
            TransportRelayMode::Default => RelayMode::Default,
            TransportRelayMode::Disabled => RelayMode::Disabled,
            TransportRelayMode::Custom(urls) => {
                let mut parsed = Vec::with_capacity(urls.len());
                for u in urls {
                    let r = RelayUrl::from_str(u.trim()).map_err(|e| {
                        BrimdropError::InvalidRouteUrl(format!("invalid relay URL '{u}': {e}"))
                    })?;
                    parsed.push(r);
                }
                RelayMode::custom(parsed)
            }
        };

        let mut builder = {
            #[cfg(target_os = "android")]
            {
                // On Android: disable UPnP/NAT-PMP portmapper multicast, use minimal net reports
                // (no periodic HTTPS/captive-portal probes), and extend Pkarr republish from 5m
                // to 30m so the cellular/Wi-Fi radio can sleep (paired peers use MemoryLookup).
                let mut b = Endpoint::builder(presets::Minimal)
                    .portmapper_config(PortmapperConfig::Disabled)
                    .net_report_config(NetReportConfig::minimal());
                if config.enable_n0_discovery {
                    b = b
                        .address_lookup(
                            PkarrPublisher::n0_dns()
                                .republish_interval(Duration::from_secs(1800)),
                        )
                        .address_lookup(PkarrResolver::n0_dns())
                        .address_lookup(DnsAddressLookup::n0_dns());
                }
                b
            }
            #[cfg(not(target_os = "android"))]
            {
                if config.enable_n0_discovery {
                    Endpoint::builder(presets::N0)
                } else {
                    Endpoint::builder(presets::Minimal)
                }
            }
        };

        if let Some(sock) = config.bind_addr {
            builder = builder
                .clear_ip_transports()
                .bind_addr(sock)
                .map_err(|e| BrimdropError::Transport(format!("invalid bind_addr {sock}: {e}")))?;
        }

        // RFC 8899 DPLPMTUD: cap at 1452 on Android (avoids wasted jumbo probes on Wi-Fi/5G),
        // and 1472 on desktop (matches iroh 1.6.0's internal noq max_udp_payload_size=1472).
        let mut mtu_cfg = MtuDiscoveryConfig::default();
        #[cfg(target_os = "android")]
        mtu_cfg.upper_bound(1452);
        #[cfg(not(target_os = "android"))]
        mtu_cfg.upper_bound(1472);

        // Request peer to batch ACKs (1 ACK per 10 packets or 1ms max delay) instead of default
        // 1 ACK per 2 packets — reduces UDP ACK datagrams by 5x on macOS (without private sendmsg_x)
        // while keeping BBRv3 delivery-rate samples & loss feedback 3x fresher than threshold=32
        // over real Wi-Fi (preventing cwnd/pacing decay when Android GSO sends to Mac single-packet RX).
        let mut ack_cfg = AckFrequencyConfig::default();
        ack_cfg
            .ack_eliciting_threshold(10u32.into())
            .max_ack_delay(Some(Duration::from_millis(1)));

        // BBRv3 with 256 KiB initial window prevents Android's Linux UDP GSO from blasting an
        // unpaced 1 MiB Startup cliff (2.9 GB/s nominal pacing rate) into Wi-Fi AP buffers on RTT #1
        // — avoiding early Startup loss exit & repeated BETA=0.7 decay while still ramping to full
        // LAN/Wi-Fi speed within ~2 RTTs (~6ms) and keeping loaded RTT ~1-2ms.
        let mut bbr_cfg = noq_proto::congestion::Bbr3Config::default();
        bbr_cfg.initial_window(256 * 1024);

        // Keep both connection-wide and per-path keepalives at 5s (matching iroh's HEARTBEAT_INTERVAL)
        // with a 90s idle timeout so waiting up to 60s for Accept/Decline never drops the connection.
        let quic_cfg = QuicTransportConfig::builder()
            .receive_window((24 * 1024 * 1024u32).into())
            .stream_receive_window((12 * 1024 * 1024u32).into())
            .send_window(16 * 1024 * 1024u64)
            .max_concurrent_bidi_streams(128u32.into())
            .mtu_discovery_config(Some(mtu_cfg))
            .ack_frequency_config(Some(ack_cfg))
            .congestion_controller_factory(Arc::new(bbr_cfg))
            .keep_alive_interval(Duration::from_secs(5))
            .max_idle_timeout(IdleTimeout::try_from(Duration::from_secs(90)).ok())
            .build();

        let endpoint = builder
            .secret_key(secret_key)
            .alpns(vec![BRIMDROP_ALPN.to_vec()])
            .relay_mode(relay_mode)
            .transport_config(quic_cfg)
            .address_lookup(memory_lookup.clone())
            .bind()
            .await
            .map_err(|e| BrimdropError::Transport(format!("failed to bind iroh endpoint: {e}")))?;

        // In production mode with relays enabled, briefly wait for the endpoint to attach to its
        // nearest home relay so its relay URL is immediately available for QR codes and WAN dials.
        if !matches!(config.relay_mode, TransportRelayMode::Disabled) {
            let _ = tokio::time::timeout(Duration::from_secs(3), endpoint.online()).await;
        }

        Ok(Self {
            endpoint,
            memory_lookup,
        })
    }

    pub fn endpoint(&self) -> &Endpoint {
        &self.endpoint
    }

    pub fn node_id(&self) -> EndpointId {
        self.endpoint.id()
    }

    pub fn endpoint_addr(&self) -> EndpointAddr {
        self.endpoint.addr()
    }

    /// Returns the endpoint's active home relay URL normalized without trailing dots/slashes
    /// so it parses cleanly in both Rust `RelayUrl` and Android/Java `URI`.
    pub fn home_relay_url(&self) -> Option<String> {
        let raw = self.endpoint.addr().relay_urls().next()?.to_string();
        let trimmed = raw.trim().trim_end_matches('/');
        if let Ok(mut parsed) = url::Url::parse(trimmed) {
            if let Some(host) = parsed.host_str().map(|h| h.trim_end_matches('.').to_string()) {
                let _ = parsed.set_host(Some(&host));
            }
            return Some(parsed.to_string().trim_end_matches('/').to_string());
        }
        Some(trimmed.to_string())
    }

    pub fn bound_sockets(&self) -> Vec<SocketAddr> {
        self.endpoint.bound_sockets()
    }

    /// Injects learned LAN socket addresses and optional relay URL into iroh's `MemoryLookup`.
    pub fn register_peer_hints(
        &self,
        peer_id: EndpointId,
        lan_addrs: &[SocketAddr],
        relay_url: Option<&str>,
    ) -> Result<EndpointAddr> {
        let mut addrs: BTreeSet<TransportAddr> = BTreeSet::new();
        for &sock in lan_addrs {
            addrs.insert(TransportAddr::Ip(sock));
        }
        if let Some(r) = relay_url.map(str::trim).filter(|s| !s.is_empty()) {
            let parsed = RelayUrl::from_str(r).map_err(|e| {
                BrimdropError::InvalidRouteUrl(format!("invalid peer relay URL '{r}': {e}"))
            })?;
            addrs.insert(TransportAddr::Relay(parsed));
        }
        let ep_addr = EndpointAddr { id: peer_id, addrs };
        self.memory_lookup.add_endpoint_info(ep_addr.clone());
        Ok(ep_addr)
    }

    /// Connects directly to a peer using `BRIMDROP_ALPN` and returns the established QUIC `Connection`.
    pub async fn connect_addr(&self, addr: EndpointAddr) -> Result<Connection> {
        self.endpoint
            .connect(addr, BRIMDROP_ALPN)
            .await
            .map_err(|e| BrimdropError::Transport(format!("iroh connect failed: {e}")))
    }

    /// Accepts the next incoming QUIC connection for `BRIMDROP_ALPN`.
    pub async fn accept_connection(&self) -> Result<Connection> {
        let incoming = self
            .endpoint
            .accept()
            .await
            .ok_or_else(|| BrimdropError::Transport("iroh endpoint closed".into()))?;
        incoming
            .await
            .map_err(|e| BrimdropError::Transport(format!("iroh accept failed: {e}")))
    }

    /// Notifies the underlying QUIC socket stack of a network interface change or system wake.
    pub async fn notify_network_change(&self) {
        self.endpoint.network_change().await;
    }

    /// Fast reconnect state machine targeting `<3s` recovery after sleep/wake or network change.
    /// Triggers `network_change()`, uses tight backoff (25ms -> 50ms -> 100ms -> 200ms),
    /// and returns `(Connection, elapsed_ms)`.
    pub async fn fast_reconnect(
        &self,
        target: EndpointAddr,
        budget: Duration,
    ) -> Result<(Connection, u64)> {
        let started = Instant::now();
        self.endpoint.network_change().await;

        let mut backoff_ms = 25u64;
        let mut last_err = String::new();

        while started.elapsed() < budget {
            let remaining = budget.saturating_sub(started.elapsed());
            let attempt_timeout = remaining.min(Duration::from_millis(1200));
            match tokio::time::timeout(attempt_timeout, self.connect_addr(target.clone())).await {
                Ok(Ok(conn)) => {
                    let elapsed_ms = started.elapsed().as_millis() as u64;
                    return Ok((conn, elapsed_ms));
                }
                Ok(Err(e)) => {
                    last_err = e.to_string();
                }
                Err(_) => {
                    last_err = format!("attempt timed out after {}ms", attempt_timeout.as_millis());
                }
            }
            if started.elapsed() >= budget {
                break;
            }
            tokio::time::sleep(Duration::from_millis(backoff_ms.min(250))).await;
            backoff_ms = (backoff_ms * 2).min(250);
        }

        Err(BrimdropError::Transport(format!(
            "fast_reconnect exhausted {}ms budget: {last_err}",
            budget.as_millis()
        )))
    }

    /// Performs a wake-resume probe race: if an existing connection doesn't answer Ping within
    /// `WAKE_RACE_THRESHOLD_MS` (150ms), immediately dials a replacement connection in parallel.
    pub async fn probe_or_race_reconnect(
        &self,
        existing: Option<&Connection>,
        target: EndpointAddr,
        device_id: &str,
        session_token: &str,
        budget: Duration,
    ) -> Result<(Connection, f64, bool)> {
        if let Some(conn) = existing {
            let ping_fut = ping_connection(conn, device_id, session_token, 1);
            if let Ok(Ok(rtt_ms)) =
                tokio::time::timeout(Duration::from_millis(WAKE_RACE_THRESHOLD_MS), ping_fut).await
            {
                return Ok((conn.clone(), rtt_ms, false));
            }
        }
        let (conn, elapsed_ms) = self.fast_reconnect(target, budget).await?;
        Ok((conn, elapsed_ms as f64, true))
    }

    /// Gracefully closes the iroh endpoint.
    pub async fn close(self) {
        self.endpoint.close().await;
    }
}

/// Sends a Ping envelope over a fresh bidirectional QUIC stream and measures RTT in ms.
pub async fn ping_connection(
    conn: &Connection,
    device_id: &str,
    session_token: &str,
    seq: u64,
) -> Result<f64> {
    let started = Instant::now();
    let (mut send, mut recv) = conn
        .open_bi()
        .await
        .map_err(|e| BrimdropError::Transport(format!("open_bi ping: {e}")))?;
    let _ = send.set_priority(CONTROL_STREAM_PRIORITY);

    let sent_at = now_unix_millis();
    let env = WireEnvelope::seal(
        device_id.to_string(),
        session_token,
        seq,
        now_unix_secs(),
        WireFrame::Ping {
            sent_at_millis: sent_at,
            nonce: seq,
        },
    )?;
    write_envelope(&mut send, &env).await?;
    send.finish()
        .map_err(|e| BrimdropError::Transport(format!("finish ping stream: {e}")))?;

    let reply = read_envelope(&mut recv).await?;
    reply.verify_mac(session_token)?;
    match reply.frame {
        WireFrame::Pong { echoed_nonce, .. } if echoed_nonce == seq => {
            Ok(started.elapsed().as_secs_f64() * 1000.0)
        }
        other => Err(BrimdropError::Protocol(format!(
            "unexpected ping reply frame: {other:?}"
        ))),
    }
}

/// Feeds measured RTT/throughput telemetry back into `RouteManager`.
pub fn record_transport_telemetry(
    routes: &mut RouteManager,
    device_id: &str,
    route_id: &str,
    rtt_ms: Option<f64>,
    throughput_mbps: Option<f64>,
) -> Result<()> {
    routes.record_probe(
        device_id,
        route_id,
        true,
        rtt_ms,
        throughput_mbps,
        now_unix_secs(),
    )?;
    Ok(())
}

/// Zero-copy binary wire tags for high-throughput file transfer QUIC streams.
/// Avoids serde/postcard byte-by-byte iteration on chunk payloads.
/// Note: `WireEnvelope` control streams start with a 4-byte BE length whose first byte is always `0x00`
/// (since `MAX_FRAME_BYTES = 8 MiB < 16 MiB`), cleanly demuxing from `WIRE_TAG_OFFER = 0x01`.
pub const WIRE_TAG_OFFER: u8 = 0x01;
const WIRE_TAG_RESUME: u8 = 0x02;
const WIRE_TAG_CHUNK: u8 = 0x03;
const WIRE_TAG_DONE: u8 = 0x04;
const WIRE_TAG_ACK: u8 = 0x05;
pub const WIRE_TAG_STRIPED_OFFER: u8 = 0x06;
pub const WIRE_TAG_STRIPED_WORKER: u8 = 0x07;
/// Written by a receiver instead of `RESUME` when the user (or auto-accept policy) declines an
/// incoming file. Followed by a framed UTF-8 reason. The sender maps it to `TransferDeclined`.
pub const WIRE_TAG_DECLINE: u8 = 0x08;

/// Async accept/decline decision for one incoming file offer. `Ok(())` accepts; `Err(reason)`
/// declines and the receiver answers with `WIRE_TAG_DECLINE` instead of `RESUME`.
pub type FileAcceptGate = Box<
    dyn FnOnce(
            FileManifest,
        ) -> std::pin::Pin<
            Box<dyn std::future::Future<Output = std::result::Result<(), String>> + Send>,
        > + Send,
>;

/// Normalizes wire decline/timeout tokens (including legacy v1.0.5 `"declined"` / `"timeout"`)
/// into clear, user-facing reasons.
pub fn normalize_decline_reason(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("declined") {
        return "Declined by recipient".to_string();
    }
    if trimmed.eq_ignore_ascii_case("timeout") || trimmed.eq_ignore_ascii_case("timed out") {
        return "No response (timed out)".to_string();
    }
    trimmed.to_string()
}

/// Answers an incoming offer with `[WIRE_TAG_DECLINE] + framed utf8 reason`, finishes the stream,
/// and briefly awaits peer delivery before dropping so the sender reliably receives the clean
/// decline reason rather than a stream reset.
pub async fn write_decline(send: &mut iroh::endpoint::SendStream, reason: &str) -> Result<()> {
    send.write_all(&[WIRE_TAG_DECLINE])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write decline tag: {e}")))?;
    write_framed(send, reason.as_bytes()).await?;
    let _ = send.finish();
    let _ = tokio::time::timeout(Duration::from_secs(2), send.stopped()).await;
    Ok(())
}

enum ResumeWaitOutcome {
    Resume,
    Cancelled,
}

/// Reads the receiver's answer to an offer while firing `waiting_cb` immediately (and every 10s
/// during long manual accept waits so UI stall watchdogs stay alive) and honoring `cancel_flag`.
async fn read_resume_or_decline_cancellable(
    recv: &mut iroh::endpoint::RecvStream,
    label: &str,
    cancel_flag: Option<&Arc<AtomicBool>>,
    waiting_cb: Option<&TransferWaitingCallback>,
) -> Result<ResumeWaitOutcome> {
    if let Some(cb) = waiting_cb {
        cb();
    }
    let mut tag = [0u8; 1];
    let read_res = {
        let read_fut = recv.read_exact(&mut tag);
        tokio::pin!(read_fut);

        let mut tick = tokio::time::interval(Duration::from_millis(100));
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut last_wait_ping = Instant::now();

        loop {
            tokio::select! {
                res = &mut read_fut => break res,
                _ = tick.tick() => {
                    if cancel_flag.is_some_and(|f| f.load(Ordering::Relaxed)) {
                        return Ok(ResumeWaitOutcome::Cancelled);
                    }
                    if let Some(cb) = waiting_cb {
                        if last_wait_ping.elapsed() >= Duration::from_secs(10) {
                            last_wait_ping = Instant::now();
                            cb();
                        }
                    }
                }
            }
        }
    };

    if let Err(e) = read_res {
        if cancel_flag.is_some_and(|f| f.load(Ordering::Relaxed)) {
            return Ok(ResumeWaitOutcome::Cancelled);
        }
        return Err(BrimdropError::Transport(format!(
            "read {label} resume tag: {e}"
        )));
    }
    match tag[0] {
        WIRE_TAG_RESUME => Ok(ResumeWaitOutcome::Resume),
        WIRE_TAG_DECLINE => {
            let raw_reason = read_framed(recv)
                .await
                .ok()
                .and_then(|b| String::from_utf8(b).ok())
                .unwrap_or_default();
            Err(BrimdropError::TransferDeclined(normalize_decline_reason(
                &raw_reason,
            )))
        }
        other => Err(BrimdropError::Protocol(format!(
            "expected Resume tag (0x02), got {other:#x}"
        ))),
    }
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
struct TransferAckPayload {
    ok: bool,
    sha256_verified: bool,
    rejected_corrupt_chunks: u64,
    error: Option<String>,
}

async fn write_chunk_binary<W: tokio::io::AsyncWrite + Unpin>(
    writer: &mut W,
    chunk: &ChunkFrame,
) -> Result<()> {
    let mut header = [0u8; 1 + 4 + 8 + 32 + 4];
    header[0] = WIRE_TAG_CHUNK;
    header[1..5].copy_from_slice(&chunk.chunk_index.to_be_bytes());
    header[5..13].copy_from_slice(&chunk.offset.to_be_bytes());
    header[13..45].copy_from_slice(&chunk.sha256);
    header[45..49].copy_from_slice(&(chunk.data.len() as u32).to_be_bytes());
    writer
        .write_all(&header)
        .await
        .map_err(|e| BrimdropError::Transport(format!("write chunk header: {e}")))?;
    writer
        .write_all(&chunk.data)
        .await
        .map_err(|e| BrimdropError::Transport(format!("write chunk data: {e}")))?;
    Ok(())
}

/// Streams a single file over a bidirectional `iroh` QUIC stream using Offer -> Resume(missing) -> raw binary Chunks -> Ack.
/// Supports resuming mid-transfer and optional test fault injection (for verification benchmarks).
pub async fn send_file_over_connection(
    conn: &Connection,
    sender: &FileSender,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
) -> Result<TransferSendOutcome> {
    send_file_over_connection_with_controls(
        conn,
        sender,
        max_chunks_before_interrupt,
        corrupt_first_chunk_once,
        None,
        None,
    )
    .await
}

/// Streams a single file over `iroh` QUIC with live byte/MB/s progress reporting and
/// graceful mid-transfer cancellation (preserving receiver checkpoint for instant resume).
pub async fn send_file_over_connection_with_controls(
    conn: &Connection,
    sender: &FileSender,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
    cancel_flag: Option<Arc<AtomicBool>>,
    progress_cb: Option<TransferProgressCallback>,
) -> Result<TransferSendOutcome> {
    send_file_over_connection_with_hooks(
        conn,
        sender,
        max_chunks_before_interrupt,
        corrupt_first_chunk_once,
        cancel_flag,
        progress_cb,
        None,
    )
    .await
}

/// Like [`send_file_over_connection_with_controls`], plus an `on_waiting_for_accept` callback
/// invoked right after sending the offer (before blocking for receiver Accept/Decline).
pub async fn send_file_over_connection_with_hooks(
    conn: &Connection,
    sender: &FileSender,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
    cancel_flag: Option<Arc<AtomicBool>>,
    progress_cb: Option<TransferProgressCallback>,
    waiting_cb: Option<TransferWaitingCallback>,
) -> Result<TransferSendOutcome> {
    let (mut send, mut recv) = conn
        .open_bi()
        .await
        .map_err(|e| BrimdropError::Transport(format!("open_bi file send: {e}")))?;
    // Deprioritize bulk file transfers so urgent control streams (notifications, replies, media, clipboard) preempt immediately.
    let _ = send.set_priority(BULK_STREAM_PRIORITY);

    send.write_all(&[WIRE_TAG_OFFER])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write offer tag: {e}")))?;
    let offer_bytes = postcard::to_allocvec(&sender.manifest)
        .map_err(|e| BrimdropError::Protocol(format!("encode offer: {e}")))?;
    write_framed(&mut send, &offer_bytes).await?;

    if matches!(
        read_resume_or_decline_cancellable(
            &mut recv,
            "file",
            cancel_flag.as_ref(),
            waiting_cb.as_ref(),
        )
        .await?,
        ResumeWaitOutcome::Cancelled
    ) {
        let _ = send.finish();
        return Ok(TransferSendOutcome {
            transfer_id: sender.manifest.transfer_id.clone(),
            completed: false,
            chunks_sent: 0,
            bytes_sent: 0,
            elapsed_ms: 0,
            rejected_corrupt_chunks: 0,
        });
    }
    let resume_bytes = read_framed(&mut recv).await?;
    let missing: Vec<u32> = postcard::from_bytes(&resume_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode resume: {e}")))?;

    // Start the transfer throughput clock AFTER the receiver accepted & sent RESUME so waiting
    // on a manual Accept prompt never tanks reported MB/s.
    let started = Instant::now();
    let mut throughput = SlidingThroughput::new(started);

    let total_file_bytes = sender.manifest.file_size;
    let already_received_chunks = sender.manifest.total_chunks.saturating_sub(missing.len() as u32);
    let already_received_bytes = (already_received_chunks as u64)
        .saturating_mul(sender.manifest.chunk_size as u64)
        .min(total_file_bytes);

    // Pipeline disk reads + per-chunk SHA-256 on a blocking worker thread so the async QUIC
    // event loop never stalls while draining/pacing UDP packets.
    let to_send: Vec<u32> = match max_chunks_before_interrupt {
        Some(limit) => missing.into_iter().take(limit).collect(),
        None => missing,
    };
    let mut interrupted = max_chunks_before_interrupt
        .map(|limit| to_send.len() >= limit)
        .unwrap_or(false);

    let (chunk_tx, mut chunk_rx) = tokio::sync::mpsc::channel::<Result<ChunkFrame>>(4);
    let sender_clone = sender.clone();
    let cancel_io = cancel_flag.clone();
    let producer_task = tokio::task::spawn_blocking(move || {
        #[cfg(unix)]
        let src_file = match sender_clone.open_shared_file() {
            Ok(f) => f,
            Err(e) => {
                let _ = chunk_tx.blocking_send(Err(e));
                return;
            }
        };
        #[cfg(not(unix))]
        let mut src_file = match fs::File::open(&sender_clone.path) {
            Ok(f) => f,
            Err(e) => {
                let _ = chunk_tx.blocking_send(Err(BrimdropError::Io(e)));
                return;
            }
        };
        for chunk_idx in to_send {
            if cancel_io
                .as_ref()
                .map(|f| f.load(Ordering::Relaxed))
                .unwrap_or(false)
            {
                break;
            }
            #[cfg(unix)]
            let res = sender_clone.read_chunk_at(&src_file, chunk_idx);
            #[cfg(not(unix))]
            let res = sender_clone.read_chunk_from(&mut src_file, chunk_idx);
            if chunk_tx.blocking_send(res).is_err() {
                break;
            }
        }
    });

    let mut chunks_sent = 0usize;
    let mut bytes_sent = 0u64;
    let mut injected_corruption = false;
    let mut last_report = Instant::now();

    while let Some(chunk_res) = chunk_rx.recv().await {
        if cancel_flag
            .as_ref()
            .map(|f| f.load(Ordering::Relaxed))
            .unwrap_or(false)
        {
            interrupted = true;
            break;
        }
        let chunk = chunk_res?;
        if corrupt_first_chunk_once && !injected_corruption {
            injected_corruption = true;
            let mut bad = chunk.clone();
            if let Some(first) = bad.data.first_mut() {
                *first ^= 0xAA;
            }
            write_chunk_binary(&mut send, &bad).await?;
            // Immediately follow with the authentic chunk so receiver rejects the corrupt one and accepts the valid one!
        }

        bytes_sent += chunk.data.len() as u64;
        write_chunk_binary(&mut send, &chunk).await?;
        chunks_sent += 1;

        if let Some(ref cb) = progress_cb {
            if last_report.elapsed() >= Duration::from_millis(250) {
                let now = Instant::now();
                let mbps = throughput.record(now, bytes_sent);
                cb(
                    already_received_bytes.saturating_add(bytes_sent).min(total_file_bytes),
                    total_file_bytes,
                    mbps,
                );
                last_report = now;
            }
        }
    }
    drop(chunk_rx);
    let _ = producer_task.await;

    if !interrupted
        && cancel_flag
            .as_ref()
            .map(|f| f.load(Ordering::Relaxed))
            .unwrap_or(false)
    {
        interrupted = true;
    }

    if interrupted {
        // Finish stream cleanly WITHOUT sending `Done` so the receiver persists the
        // checkpoint for all delivered chunks and sees a mid-transfer EOF.
        let _ = send.finish();
        let mut eof_buf = [0u8; 1];
        let _ = recv.read(&mut eof_buf).await;
        return Ok(TransferSendOutcome {
            transfer_id: sender.manifest.transfer_id.clone(),
            completed: false,
            chunks_sent,
            bytes_sent,
            elapsed_ms: started.elapsed().as_millis() as u64,
            rejected_corrupt_chunks: 0,
        });
    }

    if let Some(ref cb) = progress_cb {
        let now = Instant::now();
        let mbps = throughput.record(now, bytes_sent);
        cb(total_file_bytes, total_file_bytes, mbps);
    }

    send.write_all(&[WIRE_TAG_DONE])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write done tag: {e}")))?;
    send.finish()
        .map_err(|e| BrimdropError::Transport(format!("finish file send stream: {e}")))?;

    let mut ack_tag = [0u8; 1];
    recv.read_exact(&mut ack_tag)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read ack tag: {e}")))?;
    if ack_tag[0] != WIRE_TAG_ACK {
        return Err(BrimdropError::Protocol(format!(
            "expected Ack tag (0x05), got {:#x}",
            ack_tag[0]
        )));
    }
    let ack_bytes = read_framed(&mut recv).await?;
    let ack: TransferAckPayload = postcard::from_bytes(&ack_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode ack: {e}")))?;
    if !ack.ok || !ack.sha256_verified {
        return Err(BrimdropError::Protocol(format!(
            "remote file verification failed: {:?}",
            ack.error
        )));
    }
    Ok(TransferSendOutcome {
        transfer_id: sender.manifest.transfer_id.clone(),
        completed: true,
        chunks_sent,
        bytes_sent,
        elapsed_ms: started.elapsed().as_millis() as u64,
        rejected_corrupt_chunks: ack.rejected_corrupt_chunks,
    })
}

#[derive(Debug, Clone)]
pub struct TransferSendOutcome {
    pub transfer_id: String,
    pub completed: bool,
    pub chunks_sent: usize,
    pub bytes_sent: u64,
    pub elapsed_ms: u64,
    pub rejected_corrupt_chunks: u64,
}

#[derive(Debug, Clone)]
pub struct TransferRecvOutcome {
    pub manifest: FileManifest,
    pub final_path: Option<PathBuf>,
    pub completed: bool,
    pub checkpoint: TransferCheckpoint,
}

/// Accepts and processes one resumable file transfer stream on an `iroh` QUIC `Connection`.
/// Rejects tampered/corrupted chunks immediately (recording count in checkpoint) and verifies full-file SHA-256 on completion.
pub async fn recv_file_over_connection(
    conn: &Connection,
    dest_dir: &Path,
    checkpoint_dir: &Path,
) -> Result<TransferRecvOutcome> {
    let (send, recv) = conn
        .accept_bi()
        .await
        .map_err(|e| BrimdropError::Transport(format!("accept_bi file recv: {e}")))?;
    recv_file_on_stream(send, recv, dest_dir, checkpoint_dir).await
}

pub async fn recv_file_on_stream(
    send: iroh::endpoint::SendStream,
    mut recv: iroh::endpoint::RecvStream,
    dest_dir: &Path,
    checkpoint_dir: &Path,
) -> Result<TransferRecvOutcome> {
    let mut offer_tag = [0u8; 1];
    recv.read_exact(&mut offer_tag)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read offer tag: {e}")))?;
    if offer_tag[0] != WIRE_TAG_OFFER {
        return Err(BrimdropError::Protocol(format!(
            "expected Offer tag (0x01), got {:#x}",
            offer_tag[0]
        )));
    }
    recv_file_on_stream_after_tag(send, recv, dest_dir, checkpoint_dir).await
}

/// Processes a single-file binary transfer stream after the caller has already read
/// and verified the leading `WIRE_TAG_OFFER` (`0x01`) byte during stream demuxing.
pub async fn recv_file_on_stream_after_tag(
    send: iroh::endpoint::SendStream,
    recv: iroh::endpoint::RecvStream,
    dest_dir: &Path,
    checkpoint_dir: &Path,
) -> Result<TransferRecvOutcome> {
    recv_file_on_stream_after_tag_with_progress(send, recv, dest_dir, checkpoint_dir, None).await
}

/// Processes a single-file binary transfer stream with live byte/speed progress callbacks.
pub async fn recv_file_on_stream_after_tag_with_progress(
    send: iroh::endpoint::SendStream,
    recv: iroh::endpoint::RecvStream,
    dest_dir: &Path,
    checkpoint_dir: &Path,
    progress_cb: Option<TransferRecvProgressCallback>,
) -> Result<TransferRecvOutcome> {
    recv_file_on_stream_after_tag_with_gate(send, recv, dest_dir, checkpoint_dir, progress_cb, None)
        .await
}

/// Like [`recv_file_on_stream_after_tag_with_progress`], but consults `accept_gate` after decoding
/// the offer and before opening any `.part` file or sending `RESUME`. A declined offer is answered
/// with `WIRE_TAG_DECLINE` and returns `Err(TransferDeclined)`.
pub async fn recv_file_on_stream_after_tag_with_gate(
    mut send: iroh::endpoint::SendStream,
    mut recv: iroh::endpoint::RecvStream,
    dest_dir: &Path,
    checkpoint_dir: &Path,
    progress_cb: Option<TransferRecvProgressCallback>,
    accept_gate: Option<FileAcceptGate>,
) -> Result<TransferRecvOutcome> {
    let offer_bytes = read_framed(&mut recv).await?;
    let manifest: FileManifest = postcard::from_bytes(&offer_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode offer: {e}")))?;
    if let Some(gate) = accept_gate {
        if let Err(reason) = gate(manifest.clone()).await {
            let _ = write_decline(&mut send, &reason).await;
            return Err(BrimdropError::TransferDeclined(reason));
        }
    }

    let dest_dir_owned = dest_dir.to_path_buf();
    let ckpt_dir_owned = checkpoint_dir.to_path_buf();
    let manifest_for_open = manifest.clone();
    let mut receiver = tokio::task::spawn_blocking(move || {
        FileReceiver::open_or_resume(manifest_for_open, &dest_dir_owned, &ckpt_dir_owned)
    })
    .await
    .map_err(|e| BrimdropError::Transport(format!("open receiver join: {e}")))??;
    let missing_chunks = receiver.missing_chunks();
    let total_bytes = manifest.file_size;
    let initial_done = receiver.checkpoint().received_bytes.min(total_bytes);
    let recv_started = Instant::now();
    if let Some(ref cb) = progress_cb {
        cb(&manifest.transfer_id, &manifest.file_name, initial_done, total_bytes, 0.0);
    }

    send.write_all(&[WIRE_TAG_RESUME])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write resume tag: {e}")))?;
    let resume_bytes = postcard::to_allocvec(&missing_chunks)
        .map_err(|e| BrimdropError::Protocol(format!("encode resume: {e}")))?;
    write_framed(&mut send, &resume_bytes).await?;

    // Offload SHA-256 verification, disk writes, and finalization to a blocking worker thread
    // so the async QUIC UDP receiver loop never stalls and drops packets.
    enum WriterCmd {
        Chunk(ChunkFrame),
        Done,
        Interrupted,
    }
    let (writer_tx, mut writer_rx) = tokio::sync::mpsc::channel::<WriterCmd>(32);
    let manifest_id = manifest.transfer_id.clone();
    let manifest_name = manifest.file_name.clone();
    let writer_cb = progress_cb.clone();
    let writer_task = tokio::task::spawn_blocking(move || -> Result<(Option<PathBuf>, bool, TransferCheckpoint)> {
        let mut received_bytes = initial_done;
        let mut last_emit = Instant::now();
        let mut throughput = SlidingThroughput::new(recv_started);
        while let Some(cmd) = writer_rx.blocking_recv() {
            match cmd {
                WriterCmd::Chunk(chunk) => {
                    let chunk_len = chunk.data.len() as u64;
                    match receiver.write_chunk(&chunk) {
                        Ok(_) => {
                            received_bytes = (received_bytes + chunk_len).min(total_bytes);
                            if let Some(ref cb) = writer_cb {
                                if last_emit.elapsed() >= Duration::from_millis(250)
                                    || received_bytes >= total_bytes
                                {
                                    let now = Instant::now();
                                    last_emit = now;
                                    let mbps = throughput.record(
                                        now,
                                        received_bytes.saturating_sub(initial_done),
                                    );
                                    cb(&manifest_id, &manifest_name, received_bytes, total_bytes, mbps);
                                }
                            }
                        }
                        Err(BrimdropError::ChunkHashMismatch { .. }) => {
                            tracing::warn!(
                                transfer_id = %manifest_id,
                                chunk_index = chunk.chunk_index,
                                "rejected corrupted chunk (SHA-256 mismatch)"
                            );
                        }
                        Err(e) => return Err(e),
                    }
                }
                WriterCmd::Done => {
                    let final_path = receiver.finalize()?;
                    if let Some(ref cb) = writer_cb {
                        let mbps = throughput.overall_mbps(
                            Instant::now(),
                            total_bytes.saturating_sub(initial_done),
                        );
                        cb(&manifest_id, &manifest_name, total_bytes, total_bytes, mbps);
                    }
                    return Ok((Some(final_path), true, receiver.checkpoint().clone()));
                }
                WriterCmd::Interrupted => {
                    receiver.flush_checkpoint()?;
                    return Ok((None, false, receiver.checkpoint().clone()));
                }
            }
        }
        receiver.flush_checkpoint()?;
        Ok((None, false, receiver.checkpoint().clone()))
    });

    let mut tag = [0u8; 1];
    let mut hdr = [0u8; 4 + 8 + 32 + 4];
    let mut saw_done = false;
    loop {
        if recv.read_exact(&mut tag).await.is_err() {
            let _ = writer_tx.send(WriterCmd::Interrupted).await;
            break;
        }

        match tag[0] {
            WIRE_TAG_CHUNK => {
                if recv.read_exact(&mut hdr).await.is_err() {
                    let _ = writer_tx.send(WriterCmd::Interrupted).await;
                    break;
                }
                let chunk_index = u32::from_be_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]);
                let offset = u64::from_be_bytes([
                    hdr[4], hdr[5], hdr[6], hdr[7], hdr[8], hdr[9], hdr[10], hdr[11],
                ]);
                let mut sha256 = [0u8; 32];
                sha256.copy_from_slice(&hdr[12..44]);
                let data_len = u32::from_be_bytes([hdr[44], hdr[45], hdr[46], hdr[47]]) as usize;
                if data_len > crate::transfer::MAX_CHUNK_SIZE as usize {
                    return Err(BrimdropError::Protocol(format!(
                        "incoming chunk size {data_len} exceeds max"
                    )));
                }
                let mut data = vec![0u8; data_len];
                if recv.read_exact(&mut data).await.is_err() {
                    let _ = writer_tx.send(WriterCmd::Interrupted).await;
                    break;
                }

                let chunk = ChunkFrame {
                    transfer_id: manifest.transfer_id.clone(),
                    chunk_index,
                    offset,
                    sha256,
                    data,
                };
                if writer_tx.send(WriterCmd::Chunk(chunk)).await.is_err() {
                    break;
                }
            }
            WIRE_TAG_DONE => {
                saw_done = true;
                let _ = writer_tx.send(WriterCmd::Done).await;
                break;
            }
            other => {
                return Err(BrimdropError::Protocol(format!(
                    "unexpected transfer stream tag: {other:#x}"
                )));
            }
        }
    }
    drop(writer_tx);

    let writer_res = writer_task
        .await
        .map_err(|e| BrimdropError::Transport(format!("receiver writer join: {e}")))?;

    if !saw_done {
        let (_, _, ckpt) = writer_res?;
        return Ok(TransferRecvOutcome {
            manifest,
            final_path: None,
            completed: false,
            checkpoint: ckpt,
        });
    }

    match writer_res {
        Ok((final_path, true, ckpt)) => {
            let ack = TransferAckPayload {
                ok: true,
                sha256_verified: true,
                rejected_corrupt_chunks: ckpt.rejected_corrupt_chunks,
                error: None,
            };
            send.write_all(&[WIRE_TAG_ACK])
                .await
                .map_err(|e| BrimdropError::Transport(format!("write ack tag: {e}")))?;
            let ack_bytes = postcard::to_allocvec(&ack)
                .map_err(|e| BrimdropError::Protocol(format!("encode ack: {e}")))?;
            write_framed(&mut send, &ack_bytes).await?;
            send.finish()
                .map_err(|e| BrimdropError::Transport(format!("finish ack stream: {e}")))?;
            Ok(TransferRecvOutcome {
                manifest,
                final_path,
                completed: true,
                checkpoint: ckpt,
            })
        }
        Ok((_, false, ckpt)) => Ok(TransferRecvOutcome {
            manifest,
            final_path: None,
            completed: false,
            checkpoint: ckpt,
        }),
        Err(e) => {
            let ack = TransferAckPayload {
                ok: false,
                sha256_verified: false,
                rejected_corrupt_chunks: 0,
                error: Some(e.to_string()),
            };
            let _ = send.write_all(&[WIRE_TAG_ACK]).await;
            if let Ok(ack_bytes) = postcard::to_allocvec(&ack) {
                let _ = write_framed(&mut send, &ack_bytes).await;
            }
            let _ = send.finish();
            Err(e)
        }
    }
}

/// Streams a single large file over `stripes` parallel QUIC bidirectional worker streams
/// coordinated by one control stream (`WIRE_TAG_STRIPED_OFFER`), preserving per-chunk SHA-256
/// verification, resumable checkpoints, and final full-file SHA-256 verification.
pub async fn send_file_striped_over_connection(
    conn: &Connection,
    sender: &FileSender,
    stripes: usize,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
) -> Result<TransferSendOutcome> {
    send_file_striped_over_connection_with_controls(
        conn,
        sender,
        stripes,
        max_chunks_before_interrupt,
        corrupt_first_chunk_once,
        None,
        None,
    )
    .await
}

/// Striped parallel QUIC file sender with live byte/MB/s progress reporting and mid-transfer cancel.
pub async fn send_file_striped_over_connection_with_controls(
    conn: &Connection,
    sender: &FileSender,
    stripes: usize,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
    cancel_flag: Option<Arc<AtomicBool>>,
    progress_cb: Option<TransferProgressCallback>,
) -> Result<TransferSendOutcome> {
    send_file_striped_over_connection_with_hooks(
        conn,
        sender,
        stripes,
        max_chunks_before_interrupt,
        corrupt_first_chunk_once,
        cancel_flag,
        progress_cb,
        None,
    )
    .await
}

/// Striped parallel QUIC file sender with `on_waiting_for_accept` callback, stateless Unix `pread`
/// across all stripes, and 2-second sliding-window throughput reporting.
#[allow(clippy::too_many_arguments)]
pub async fn send_file_striped_over_connection_with_hooks(
    conn: &Connection,
    sender: &FileSender,
    stripes: usize,
    max_chunks_before_interrupt: Option<usize>,
    corrupt_first_chunk_once: bool,
    cancel_flag: Option<Arc<AtomicBool>>,
    progress_cb: Option<TransferProgressCallback>,
    waiting_cb: Option<TransferWaitingCallback>,
) -> Result<TransferSendOutcome> {
    let stripe_count = stripes.clamp(1, 8);
    if stripe_count == 1 || sender.manifest.total_chunks < 4 {
        return send_file_over_connection_with_hooks(
            conn,
            sender,
            max_chunks_before_interrupt,
            corrupt_first_chunk_once,
            cancel_flag,
            progress_cb,
            waiting_cb,
        )
        .await;
    }

    let (mut ctrl_send, mut ctrl_recv) = conn
        .open_bi()
        .await
        .map_err(|e| BrimdropError::Transport(format!("open_bi striped ctrl: {e}")))?;
    let _ = ctrl_send.set_priority(BULK_STREAM_PRIORITY);

    ctrl_send
        .write_all(&[WIRE_TAG_STRIPED_OFFER, stripe_count as u8])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write striped offer tag: {e}")))?;
    let offer_bytes = postcard::to_allocvec(&sender.manifest)
        .map_err(|e| BrimdropError::Protocol(format!("encode striped offer: {e}")))?;
    write_framed(&mut ctrl_send, &offer_bytes).await?;

    if matches!(
        read_resume_or_decline_cancellable(
            &mut ctrl_recv,
            "striped",
            cancel_flag.as_ref(),
            waiting_cb.as_ref(),
        )
        .await?,
        ResumeWaitOutcome::Cancelled
    ) {
        let _ = ctrl_send.finish();
        return Ok(TransferSendOutcome {
            transfer_id: sender.manifest.transfer_id.clone(),
            completed: false,
            chunks_sent: 0,
            bytes_sent: 0,
            elapsed_ms: 0,
            rejected_corrupt_chunks: 0,
        });
    }
    let resume_bytes = read_framed(&mut ctrl_recv).await?;
    let missing: Vec<u32> = postcard::from_bytes(&resume_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode striped resume: {e}")))?;

    // Start the throughput timer AFTER acceptance so manual Accept wait time never depresses speed.
    let started = Instant::now();
    let throughput = Arc::new(Mutex::new((
        SlidingThroughput::new(started),
        started - Duration::from_secs(1),
    )));

    let total_file_bytes = sender.manifest.file_size;
    let already_received_chunks = sender.manifest.total_chunks.saturating_sub(missing.len() as u32);
    let already_received_bytes = (already_received_chunks as u64)
        .saturating_mul(sender.manifest.chunk_size as u64)
        .min(total_file_bytes);

    let to_send: Vec<u32> = match max_chunks_before_interrupt {
        Some(limit) => missing.into_iter().take(limit).collect(),
        None => missing,
    };
    let mut interrupted = max_chunks_before_interrupt
        .map(|limit| to_send.len() >= limit)
        .unwrap_or(false);

    // Fast-path dedup: if receiver already has every verified chunk on disk, skip opening worker streams!
    let mut total_chunks_sent = 0usize;
    let mut total_bytes_sent = 0u64;
    let shared_bytes_sent = Arc::new(AtomicU64::new(0));
    if !to_send.is_empty() {
        // Open ONE shared file handle on Unix and use stateless positional `pread` (`read_at`)
        // across all stripe readers — zero `/proc/self/fd` re-opens, zero seek syscalls, zero races.
        #[cfg(unix)]
        let shared_src_file = sender.open_shared_file()?;

        // Partition chunks round-robin across `stripe_count` worker streams.
        let mut buckets: Vec<Vec<u32>> = vec![Vec::new(); stripe_count];
        for (i, chunk_idx) in to_send.into_iter().enumerate() {
            buckets[i % stripe_count].push(chunk_idx);
        }

        let mut worker_handles = Vec::with_capacity(stripe_count);
        for (worker_idx, bucket) in buckets.into_iter().enumerate() {
            let conn_clone = conn.clone();
            let sender_clone = sender.clone();
            let corrupt_this_worker = corrupt_first_chunk_once && worker_idx == 0;
            let cancel_w = cancel_flag.clone();
            let cb_w = progress_cb.clone();
            let shared_b = Arc::clone(&shared_bytes_sent);
            let tp_w = Arc::clone(&throughput);
            #[cfg(unix)]
            let file_w = Arc::clone(&shared_src_file);
            worker_handles.push(tokio::spawn(async move {
                let (mut w_send, _w_recv) = conn_clone
                    .open_bi()
                    .await
                    .map_err(|e| BrimdropError::Transport(format!("open_bi striped worker: {e}")))?;
                let _ = w_send.set_priority(BULK_STREAM_PRIORITY);
                let tid_bytes = sender_clone.manifest.transfer_id.as_bytes();
                if tid_bytes.len() > u8::MAX as usize {
                    return Err(BrimdropError::Protocol("transfer_id exceeds 255 bytes".into()));
                }
                let mut w_hdr = Vec::with_capacity(2 + tid_bytes.len());
                w_hdr.push(WIRE_TAG_STRIPED_WORKER);
                w_hdr.push(tid_bytes.len() as u8);
                w_hdr.extend_from_slice(tid_bytes);
                w_send
                    .write_all(&w_hdr)
                    .await
                    .map_err(|e| BrimdropError::Transport(format!("write worker header: {e}")))?;

                let (chunk_tx, mut chunk_rx) = tokio::sync::mpsc::channel::<Result<ChunkFrame>>(4);
                let s_for_io = sender_clone.clone();
                let cancel_io = cancel_w.clone();
                let io_task = tokio::task::spawn_blocking(move || {
                    #[cfg(not(unix))]
                    let mut src_file = match fs::File::open(&s_for_io.path) {
                        Ok(f) => f,
                        Err(e) => {
                            let _ = chunk_tx.blocking_send(Err(BrimdropError::Io(e)));
                            return;
                        }
                    };
                    for chunk_idx in bucket {
                        if cancel_io
                            .as_ref()
                            .map(|f| f.load(Ordering::Relaxed))
                            .unwrap_or(false)
                        {
                            break;
                        }
                        #[cfg(unix)]
                        let res = s_for_io.read_chunk_at(&file_w, chunk_idx);
                        #[cfg(not(unix))]
                        let res = s_for_io.read_chunk_from(&mut src_file, chunk_idx);
                        if chunk_tx.blocking_send(res).is_err() {
                            break;
                        }
                    }
                });

                let mut sent_chunks = 0usize;
                let mut sent_bytes = 0u64;
                let mut injected = false;
                while let Some(chunk_res) = chunk_rx.recv().await {
                    if cancel_w
                        .as_ref()
                        .map(|f| f.load(Ordering::Relaxed))
                        .unwrap_or(false)
                    {
                        break;
                    }
                    let chunk = chunk_res?;
                    if corrupt_this_worker && !injected {
                        injected = true;
                        let mut bad = chunk.clone();
                        if let Some(first) = bad.data.first_mut() {
                            *first ^= 0xAA;
                        }
                        write_chunk_binary(&mut w_send, &bad).await?;
                    }
                    let clen = chunk.data.len() as u64;
                    sent_bytes += clen;
                    write_chunk_binary(&mut w_send, &chunk).await?;
                    sent_chunks += 1;
                    let cumulative = shared_b.fetch_add(clen, Ordering::Relaxed) + clen;
                    if let Some(ref cb) = cb_w {
                        let mbps_opt = tp_w.lock().ok().and_then(|mut guard| {
                            let now = Instant::now();
                            if guard.1.elapsed() >= Duration::from_millis(250) {
                                guard.1 = now;
                                Some(guard.0.record(now, cumulative))
                            } else {
                                None
                            }
                        });
                        if let Some(mbps) = mbps_opt {
                            cb(
                                already_received_bytes
                                    .saturating_add(cumulative)
                                    .min(total_file_bytes),
                                total_file_bytes,
                                mbps,
                            );
                        }
                    }
                }
                drop(chunk_rx);
                let _ = io_task.await;
                w_send
                    .write_all(&[WIRE_TAG_DONE])
                    .await
                    .map_err(|e| BrimdropError::Transport(format!("write worker done: {e}")))?;
                w_send
                    .finish()
                    .map_err(|e| BrimdropError::Transport(format!("finish worker stream: {e}")))?;
                Ok::<(usize, u64), BrimdropError>((sent_chunks, sent_bytes))
            }));
        }

        for h in worker_handles {
            let (c, b) = h
                .await
                .map_err(|e| BrimdropError::Transport(format!("striped worker join: {e}")))??;
            total_chunks_sent += c;
            total_bytes_sent += b;
        }
    }

    if !interrupted
        && cancel_flag
            .as_ref()
            .map(|f| f.load(Ordering::Relaxed))
            .unwrap_or(false)
    {
        interrupted = true;
    }

    if !interrupted {
        if let Some(ref cb) = progress_cb {
            let mbps = throughput
                .lock()
                .ok()
                .map(|mut g| g.0.record(Instant::now(), total_bytes_sent))
                .unwrap_or(0.0);
            cb(total_file_bytes, total_file_bytes, mbps);
        }
    }

    if interrupted {
        let _ = ctrl_send.finish();
        let mut eof_buf = [0u8; 1];
        let _ = ctrl_recv.read(&mut eof_buf).await;
        return Ok(TransferSendOutcome {
            transfer_id: sender.manifest.transfer_id.clone(),
            completed: false,
            chunks_sent: total_chunks_sent,
            bytes_sent: total_bytes_sent,
            elapsed_ms: started.elapsed().as_millis() as u64,
            rejected_corrupt_chunks: 0,
        });
    }

    ctrl_send
        .write_all(&[WIRE_TAG_DONE])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write striped ctrl done: {e}")))?;
    ctrl_send
        .finish()
        .map_err(|e| BrimdropError::Transport(format!("finish striped ctrl: {e}")))?;

    let mut ack_tag = [0u8; 1];
    ctrl_recv
        .read_exact(&mut ack_tag)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read striped ack tag: {e}")))?;
    if ack_tag[0] != WIRE_TAG_ACK {
        return Err(BrimdropError::Protocol(format!(
            "expected Ack tag (0x05), got {:#x}",
            ack_tag[0]
        )));
    }
    let ack_bytes = read_framed(&mut ctrl_recv).await?;
    let ack: TransferAckPayload = postcard::from_bytes(&ack_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode striped ack: {e}")))?;
    if !ack.ok || !ack.sha256_verified {
        return Err(BrimdropError::Protocol(format!(
            "remote striped verification failed: {:?}",
            ack.error
        )));
    }

    Ok(TransferSendOutcome {
        transfer_id: sender.manifest.transfer_id.clone(),
        completed: true,
        chunks_sent: total_chunks_sent,
        bytes_sent: total_bytes_sent,
        elapsed_ms: started.elapsed().as_millis() as u64,
        rejected_corrupt_chunks: ack.rejected_corrupt_chunks,
    })
}

/// Reads `(stripe_count, FileManifest)` after the caller has already read `WIRE_TAG_STRIPED_OFFER`.
pub async fn read_striped_offer_header(
    ctrl_recv: &mut iroh::endpoint::RecvStream,
) -> Result<(usize, FileManifest)> {
    let mut sc = [0u8; 1];
    ctrl_recv
        .read_exact(&mut sc)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read stripe count: {e}")))?;
    let stripe_count = (sc[0] as usize).clamp(1, 8);
    let offer_bytes = read_framed(ctrl_recv).await?;
    let manifest: FileManifest = postcard::from_bytes(&offer_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("decode striped offer: {e}")))?;
    Ok((stripe_count, manifest))
}

/// Reads the `transfer_id` routed header immediately following `WIRE_TAG_STRIPED_WORKER` (`0x07`).
pub async fn read_striped_worker_transfer_id(
    w_recv: &mut iroh::endpoint::RecvStream,
) -> Result<String> {
    let mut len_buf = [0u8; 1];
    w_recv
        .read_exact(&mut len_buf)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read striped worker tid len: {e}")))?;
    let tid_len = len_buf[0] as usize;
    if tid_len == 0 {
        return Err(BrimdropError::Protocol("empty striped worker transfer_id".into()));
    }
    let mut tid_bytes = vec![0u8; tid_len];
    w_recv
        .read_exact(&mut tid_bytes)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read striped worker tid: {e}")))?;
    String::from_utf8(tid_bytes)
        .map_err(|e| BrimdropError::Protocol(format!("invalid utf8 transfer_id: {e}")))
}

/// Processes a striped single-file transfer whose worker streams are routed via `worker_rx`
/// (already stripped of their `[0x07][tid_len][tid_bytes]` header). Verifies per-chunk SHA-256
/// in parallel across all worker stripes before writing sequentially to disk.
pub async fn recv_file_striped_with_workers(
    ctrl_send: iroh::endpoint::SendStream,
    ctrl_recv: iroh::endpoint::RecvStream,
    stripe_count: usize,
    manifest: FileManifest,
    worker_rx: tokio::sync::mpsc::Receiver<iroh::endpoint::RecvStream>,
    dest_dir: &Path,
    checkpoint_dir: &Path,
) -> Result<TransferRecvOutcome> {
    recv_file_striped_with_workers_and_progress(
        ctrl_send,
        ctrl_recv,
        stripe_count,
        manifest,
        worker_rx,
        dest_dir,
        checkpoint_dir,
        None,
    )
    .await
}

/// Processes a striped single-file transfer with live byte/speed progress callbacks.
#[allow(clippy::too_many_arguments)]
pub async fn recv_file_striped_with_workers_and_progress(
    mut ctrl_send: iroh::endpoint::SendStream,
    mut ctrl_recv: iroh::endpoint::RecvStream,
    stripe_count: usize,
    manifest: FileManifest,
    mut worker_rx: tokio::sync::mpsc::Receiver<iroh::endpoint::RecvStream>,
    dest_dir: &Path,
    checkpoint_dir: &Path,
    progress_cb: Option<TransferRecvProgressCallback>,
) -> Result<TransferRecvOutcome> {
    let dest_owned = dest_dir.to_path_buf();
    let ckpt_owned = checkpoint_dir.to_path_buf();
    let manifest_open = manifest.clone();
    let receiver = tokio::task::spawn_blocking(move || {
        FileReceiver::open_or_resume(manifest_open, &dest_owned, &ckpt_owned)
    })
    .await
    .map_err(|e| BrimdropError::Transport(format!("open striped receiver join: {e}")))??;
    let missing_chunks = receiver.missing_chunks();
    let expected_workers = if missing_chunks.is_empty() { 0 } else { stripe_count };
    let total_bytes = manifest.file_size;
    let initial_done = receiver.checkpoint().received_bytes.min(total_bytes);
    let recv_started = Instant::now();
    if let Some(ref cb) = progress_cb {
        cb(&manifest.transfer_id, &manifest.file_name, initial_done, total_bytes, 0.0);
    }

    ctrl_send
        .write_all(&[WIRE_TAG_RESUME])
        .await
        .map_err(|e| BrimdropError::Transport(format!("write striped resume tag: {e}")))?;
    let resume_bytes = postcard::to_allocvec(&missing_chunks)
        .map_err(|e| BrimdropError::Protocol(format!("encode striped resume: {e}")))?;
    write_framed(&mut ctrl_send, &resume_bytes).await?;

    enum StripedWriterCmd {
        Verified(ChunkFrame),
        Corrupt,
    }

    let (writer_tx, mut writer_rx) = tokio::sync::mpsc::channel::<StripedWriterCmd>(64);
    let writer_tid = manifest.transfer_id.clone();
    let writer_name = manifest.file_name.clone();
    let writer_cb = progress_cb.clone();
    let writer_task = tokio::task::spawn_blocking(move || -> Result<FileReceiver> {
        let mut rec = receiver;
        let mut received_bytes = initial_done;
        let mut last_emit = Instant::now();
        let mut throughput = SlidingThroughput::new(recv_started);
        while let Some(cmd) = writer_rx.blocking_recv() {
            match cmd {
                StripedWriterCmd::Verified(chunk) => {
                    let chunk_len = chunk.data.len() as u64;
                    rec.write_preverified_chunk(&chunk)?;
                    received_bytes = (received_bytes + chunk_len).min(total_bytes);
                    if let Some(ref cb) = writer_cb {
                        if last_emit.elapsed() >= Duration::from_millis(250)
                            || received_bytes >= total_bytes
                        {
                            let now = Instant::now();
                            last_emit = now;
                            let mbps = throughput.record(
                                now,
                                received_bytes.saturating_sub(initial_done),
                            );
                            cb(&writer_tid, &writer_name, received_bytes, total_bytes, mbps);
                        }
                    }
                }
                StripedWriterCmd::Corrupt => {
                    rec.record_corrupt_chunk()?;
                }
            }
        }
        Ok(rec)
    });

    let mut worker_handles = Vec::with_capacity(expected_workers);
    for _ in 0..expected_workers {
        let Some(mut w_recv) = worker_rx.recv().await else {
            break;
        };
        let tx_chan = writer_tx.clone();
        let tid = manifest.transfer_id.clone();
        worker_handles.push(tokio::spawn(async move {
            let mut btag = [0u8; 1];
            let mut hdr = [0u8; 4 + 8 + 32 + 4];
            loop {
                if w_recv.read_exact(&mut btag).await.is_err() {
                    break;
                }
                match btag[0] {
                    WIRE_TAG_CHUNK => {
                        if w_recv.read_exact(&mut hdr).await.is_err() {
                            break;
                        }
                        let chunk_index = u32::from_be_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]);
                        let offset = u64::from_be_bytes([
                            hdr[4], hdr[5], hdr[6], hdr[7], hdr[8], hdr[9], hdr[10], hdr[11],
                        ]);
                        let mut sha256 = [0u8; 32];
                        sha256.copy_from_slice(&hdr[12..44]);
                        let data_len =
                            u32::from_be_bytes([hdr[44], hdr[45], hdr[46], hdr[47]]) as usize;
                        if data_len > crate::transfer::MAX_CHUNK_SIZE as usize {
                            return Err(BrimdropError::Protocol(format!(
                                "striped chunk size {data_len} exceeds max"
                            )));
                        }
                        let mut data = vec![0u8; data_len];
                        if w_recv.read_exact(&mut data).await.is_err() {
                            break;
                        }
                        let chunk = ChunkFrame {
                            transfer_id: tid.clone(),
                            chunk_index,
                            offset,
                            sha256,
                            data,
                        };
                        // Verify chunk SHA-256 in parallel across worker CPU cores before hitting the disk writer!
                        let (verified_chunk, hash_ok) = tokio::task::spawn_blocking(move || {
                            let actual = crate::transfer::hash_slice_sha256(&chunk.data);
                            let ok = actual == chunk.sha256;
                            (chunk, ok)
                        })
                        .await
                        .map_err(|e| BrimdropError::Transport(format!("parallel sha256 join: {e}")))?;

                        if hash_ok {
                            if tx_chan.send(StripedWriterCmd::Verified(verified_chunk)).await.is_err() {
                                break;
                            }
                        } else {
                            tracing::warn!(
                                transfer_id = %tid,
                                chunk_index,
                                "rejected corrupted striped chunk (parallel SHA-256 mismatch)"
                            );
                            if tx_chan.send(StripedWriterCmd::Corrupt).await.is_err() {
                                break;
                            }
                        }
                    }
                    WIRE_TAG_DONE => break,
                    other => {
                        return Err(BrimdropError::Protocol(format!(
                            "unexpected striped worker tag {other:#x}"
                        )));
                    }
                }
            }
            Ok::<(), BrimdropError>(())
        }));
    }
    drop(writer_tx);

    for h in worker_handles {
        h.await
            .map_err(|e| BrimdropError::Transport(format!("striped recv worker join: {e}")))??;
    }

    let mut ctrl_done = [0u8; 1];
    let saw_done = ctrl_recv.read_exact(&mut ctrl_done).await.is_ok() && ctrl_done[0] == WIRE_TAG_DONE;

    let mut rec = writer_task
        .await
        .map_err(|e| BrimdropError::Transport(format!("striped writer join: {e}")))??;

    if !saw_done {
        let ckpt = tokio::task::spawn_blocking(move || -> Result<TransferCheckpoint> {
            rec.flush_checkpoint()?;
            Ok(rec.checkpoint().clone())
        })
        .await
        .map_err(|e| BrimdropError::Transport(format!("striped flush join: {e}")))??;
        return Ok(TransferRecvOutcome {
            manifest,
            final_path: None,
            completed: false,
            checkpoint: ckpt,
        });
    }

    let finalize_res = tokio::task::spawn_blocking(move || -> Result<(PathBuf, TransferCheckpoint)> {
        let final_path = rec.finalize()?;
        Ok((final_path, rec.checkpoint().clone()))
    })
    .await
    .map_err(|e| BrimdropError::Transport(format!("striped finalize join: {e}")))?;

    match finalize_res {
        Ok((final_path, ckpt)) => {
            let ack = TransferAckPayload {
                ok: true,
                sha256_verified: true,
                rejected_corrupt_chunks: ckpt.rejected_corrupt_chunks,
                error: None,
            };
            ctrl_send
                .write_all(&[WIRE_TAG_ACK])
                .await
                .map_err(|e| BrimdropError::Transport(format!("write striped ack tag: {e}")))?;
            let ack_bytes = postcard::to_allocvec(&ack)
                .map_err(|e| BrimdropError::Protocol(format!("encode striped ack: {e}")))?;
            write_framed(&mut ctrl_send, &ack_bytes).await?;
            ctrl_send
                .finish()
                .map_err(|e| BrimdropError::Transport(format!("finish striped ack: {e}")))?;
            Ok(TransferRecvOutcome {
                manifest,
                final_path: Some(final_path),
                completed: true,
                checkpoint: ckpt,
            })
        }
        Err(e) => {
            let ack = TransferAckPayload {
                ok: false,
                sha256_verified: false,
                rejected_corrupt_chunks: 0,
                error: Some(e.to_string()),
            };
            let _ = ctrl_send.write_all(&[WIRE_TAG_ACK]).await;
            if let Ok(ack_bytes) = postcard::to_allocvec(&ack) {
                let _ = write_framed(&mut ctrl_send, &ack_bytes).await;
            }
            let _ = ctrl_send.finish();
            Err(e)
        }
    }
}

/// Accepts and processes a multi-stream striped single-file transfer (or transparently falls back
/// to single-stream if the sender opens a `WIRE_TAG_OFFER` stream).
pub async fn recv_file_striped_over_connection(
    conn: &Connection,
    dest_dir: &Path,
    checkpoint_dir: &Path,
) -> Result<TransferRecvOutcome> {
    let (ctrl_send, mut ctrl_recv) = conn
        .accept_bi()
        .await
        .map_err(|e| BrimdropError::Transport(format!("accept_bi striped ctrl: {e}")))?;
    let mut tag = [0u8; 1];
    ctrl_recv
        .read_exact(&mut tag)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read striped offer tag: {e}")))?;
    if tag[0] == WIRE_TAG_OFFER {
        return recv_file_on_stream_after_tag(ctrl_send, ctrl_recv, dest_dir, checkpoint_dir).await;
    }
    if tag[0] != WIRE_TAG_STRIPED_OFFER {
        return Err(BrimdropError::Protocol(format!(
            "expected StripedOffer (0x06) or Offer (0x01), got {:#x}",
            tag[0]
        )));
    }
    let (stripe_count, manifest) = read_striped_offer_header(&mut ctrl_recv).await?;
    let (worker_tx, worker_rx) = tokio::sync::mpsc::channel(stripe_count.max(1));
    let conn_clone = conn.clone();
    let expected_tid = manifest.transfer_id.clone();

    let acceptor = tokio::spawn(async move {
        for _ in 0..stripe_count {
            let Ok((_ws, mut wr)) = conn_clone.accept_bi().await else {
                break;
            };
            let mut wtag = [0u8; 1];
            if wr.read_exact(&mut wtag).await.is_err() || wtag[0] != WIRE_TAG_STRIPED_WORKER {
                continue;
            }
            if let Ok(tid) = read_striped_worker_transfer_id(&mut wr).await {
                if tid == expected_tid && worker_tx.send(wr).await.is_err() {
                    break;
                }
            }
        }
    });

    let result = recv_file_striped_with_workers(
        ctrl_send,
        ctrl_recv,
        stripe_count,
        manifest,
        worker_rx,
        dest_dir,
        checkpoint_dir,
    )
    .await;
    acceptor.abort();
    result
}

/// Streams a multi-file batch (e.g. 200 photos) concurrently over multiplexed QUIC bidirectional streams.
pub async fn send_batch_over_connection(
    conn: &Connection,
    batch: &BatchManifest,
    senders: &[FileSender],
    concurrency: usize,
) -> Result<BatchTransferSummary> {
    send_batch_over_connection_with_controls(conn, batch, senders, concurrency, None, None, None)
        .await
}

/// Streams a multi-file batch (folders or photo batches) concurrently over multiplexed QUIC
/// streams with aggregate live progress (2-second sliding window), cancellation, and accept-wait hooks.
pub async fn send_batch_over_connection_with_controls(
    conn: &Connection,
    batch: &BatchManifest,
    senders: &[FileSender],
    concurrency: usize,
    cancel_flag: Option<Arc<AtomicBool>>,
    progress_cb: Option<TransferProgressCallback>,
    waiting_cb: Option<TransferWaitingCallback>,
) -> Result<BatchTransferSummary> {
    let started = Instant::now();
    let sem = Arc::new(Semaphore::new(concurrency.clamp(1, 16)));
    let mut handles = Vec::with_capacity(senders.len());
    let total_batch_bytes = batch.total_bytes;
    let aggregate_done = Arc::new(AtomicU64::new(0));
    let throughput = Arc::new(Mutex::new((
        SlidingThroughput::new(started),
        started - Duration::from_secs(1),
    )));

    for sender in senders {
        if cancel_flag.as_ref().is_some_and(|f| f.load(Ordering::Relaxed)) {
            break;
        }
        let permit = Arc::clone(&sem)
            .acquire_owned()
            .await
            .map_err(|e| BrimdropError::Transport(format!("semaphore closed: {e}")))?;
        let conn = conn.clone();
        let sender = sender.clone();
        let cancel_f = cancel_flag.clone();
        let wait_f: Option<TransferWaitingCallback> = waiting_cb.as_ref().map(|cb| {
            let cb = Arc::clone(cb);
            let agg = Arc::clone(&aggregate_done);
            Arc::new(move || {
                if agg.load(Ordering::Relaxed) == 0 {
                    cb();
                }
            }) as TransferWaitingCallback
        });
        let file_progress_cb: Option<TransferProgressCallback> = progress_cb.as_ref().map(|cb| {
            let cb = Arc::clone(cb);
            let agg = Arc::clone(&aggregate_done);
            let tp = Arc::clone(&throughput);
            let prev_file_done = Arc::new(AtomicU64::new(0));
            Arc::new(move |file_done: u64, _file_total: u64, _file_mbps: f64| {
                let prev = prev_file_done.fetch_max(file_done, Ordering::Relaxed);
                let delta = file_done.saturating_sub(prev);
                if delta == 0 {
                    return;
                }
                let cumulative = agg.fetch_add(delta, Ordering::Relaxed) + delta;
                let mbps_opt = tp.lock().ok().and_then(|mut guard| {
                    let now = Instant::now();
                    if guard.1.elapsed() >= Duration::from_millis(250)
                        || cumulative >= total_batch_bytes
                    {
                        guard.1 = now;
                        Some(guard.0.record(now, cumulative))
                    } else {
                        None
                    }
                });
                if let Some(mbps) = mbps_opt {
                    cb(cumulative.min(total_batch_bytes), total_batch_bytes, mbps);
                }
            }) as TransferProgressCallback
        });
        handles.push(tokio::spawn(async move {
            let _permit = permit;
            send_file_over_connection_with_hooks(
                &conn,
                &sender,
                None,
                false,
                cancel_f,
                file_progress_cb,
                wait_f,
            )
            .await
        }));
    }

    let mut files_completed = 0u32;
    let mut total_bytes = 0u64;
    let mut corrupt_files = 0u32;
    let mut rejected_corrupt_chunks = 0u64;

    for h in handles {
        match h
            .await
            .map_err(|e| BrimdropError::Transport(format!("batch send task panicked: {e}")))?
        {
            Ok(outcome) if outcome.completed => {
                files_completed += 1;
                total_bytes += outcome.bytes_sent;
                rejected_corrupt_chunks += outcome.rejected_corrupt_chunks;
            }
            _ => {
                corrupt_files += 1;
            }
        }
    }

    if let Some(ref cb) = progress_cb {
        if !cancel_flag.as_ref().is_some_and(|f| f.load(Ordering::Relaxed)) {
            let done_final = aggregate_done.load(Ordering::Relaxed).min(total_batch_bytes);
            let mbps = throughput
                .lock()
                .ok()
                .map(|g| g.0.overall_mbps(Instant::now(), total_bytes))
                .unwrap_or(0.0);
            cb(done_final, total_batch_bytes, mbps);
        }
    }

    let elapsed_secs = started.elapsed().as_secs_f64().max(1e-6);
    let throughput_mbps = (total_bytes as f64 / 1_000_000.0) / elapsed_secs;

    Ok(BatchTransferSummary {
        batch_id: batch.batch_id.clone(),
        files_completed,
        total_bytes,
        corrupt_files,
        rejected_corrupt_chunks,
        elapsed_ms: started.elapsed().as_millis() as u64,
        throughput_mbps,
    })
}

/// Receives `expected_files` concurrent file streams on a single `iroh` QUIC `Connection`.
pub async fn recv_batch_over_connection(
    conn: &Connection,
    expected_files: usize,
    dest_dir: PathBuf,
    checkpoint_dir: PathBuf,
) -> Result<Vec<TransferRecvOutcome>> {
    let mut handles = Vec::with_capacity(expected_files);
    for _ in 0..expected_files {
        let (send, recv) = conn
            .accept_bi()
            .await
            .map_err(|e| BrimdropError::Transport(format!("accept_bi batch recv: {e}")))?;
        let d = dest_dir.clone();
        let c = checkpoint_dir.clone();
        handles.push(tokio::spawn(async move {
            recv_file_on_stream(send, recv, &d, &c).await
        }));
    }

    let mut outcomes = Vec::with_capacity(expected_files);
    for h in handles {
        let res = h
            .await
            .map_err(|e| BrimdropError::Transport(format!("batch recv task panicked: {e}")))??;
        outcomes.push(res);
    }
    Ok(outcomes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::transfer::DEFAULT_CHUNK_SIZE;
    use tempfile::tempdir;

    #[tokio::test]
    async fn real_iroh_quic_resumable_transfer_with_corruption_and_reconnect() {
        let dir_a = tempdir().unwrap();
        let dir_b = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let dst_dir = tempdir().unwrap();
        let ckpt_dir = tempdir().unwrap();

        let tx = IrohTransport::bind(&TransportConfig::local_direct(dir_a.path()))
            .await
            .unwrap();
        let rx = IrohTransport::bind(&TransportConfig::local_direct(dir_b.path()))
            .await
            .unwrap();

        let rx_addr = rx.endpoint_addr();
        let rx_sockets = rx.bound_sockets();
        tx.register_peer_hints(rx.node_id(), &rx_sockets, None)
            .unwrap();

        // Create 2 MiB test file
        let src_file = src_dir.path().join("sample.bin");
        let data: Vec<u8> = (0..(2 * 1024 * 1024usize))
            .map(|i| ((i.wrapping_mul(131) ^ (i >> 5)) & 0xff) as u8)
            .collect();
        fs::write(&src_file, &data).unwrap();
        let sender = FileSender::prepare(&src_file, DEFAULT_CHUNK_SIZE, None).unwrap();

        // Phase 1: Connect, send 3 chunks then interrupt mid-stream
        let accept_task = tokio::spawn({
            let rx = rx.clone();
            let dst = dst_dir.path().to_path_buf();
            let ckpt = ckpt_dir.path().to_path_buf();
            async move {
                let conn = rx.accept_connection().await.unwrap();
                recv_file_over_connection(&conn, &dst, &ckpt).await.unwrap()
            }
        });

        let conn1 = tx.connect_addr(rx_addr.clone()).await.unwrap();
        let partial = send_file_over_connection(&conn1, &sender, Some(3), false)
            .await
            .unwrap();
        assert!(!partial.completed);
        assert_eq!(partial.chunks_sent, 3);
        conn1.close(0u32.into(), b"simulate-drop");

        let recv_partial = accept_task.await.unwrap();
        assert!(!recv_partial.completed);
        assert_eq!(recv_partial.checkpoint.received_chunks, 3);

        // Phase 2: Fast reconnect (<3s gate) + corrupt chunk injection + resume completion
        let accept_task2 = tokio::spawn({
            let rx = rx.clone();
            let dst = dst_dir.path().to_path_buf();
            let ckpt = ckpt_dir.path().to_path_buf();
            async move {
                let conn = rx.accept_connection().await.unwrap();
                let out = recv_file_over_connection(&conn, &dst, &ckpt).await.unwrap();
                let _ = conn.closed().await;
                out
            }
        });

        let (conn2, reconnect_ms) = tx
            .fast_reconnect(rx_addr, Duration::from_secs(3))
            .await
            .unwrap();
        assert!(reconnect_ms < 3000, "reconnect took {reconnect_ms}ms");

        let resumed = send_file_over_connection(&conn2, &sender, None, true)
            .await
            .unwrap();
        assert!(resumed.completed);
        // Only the remaining 5 chunks (8 total - 3 already received) should be transmitted!
        assert_eq!(resumed.chunks_sent, 5);
        assert_eq!(resumed.rejected_corrupt_chunks, 1);

        conn2.close(0u32.into(), b"done");
        let recv_done = accept_task2.await.unwrap();
        assert!(recv_done.completed);
        let final_path = recv_done.final_path.unwrap();
        assert_eq!(fs::read(final_path).unwrap(), data);

        tx.close().await;
        rx.close().await;
    }

    #[test]
    fn sliding_throughput_tracks_recent_window_without_wait_decay() {
        let t0 = Instant::now();
        let mut tp = SlidingThroughput::with_window(t0, Duration::from_secs(2));

        // Phase 1: slow 10 MB/s ramp for 2 seconds (20 MB total)
        let mut bytes = 0u64;
        for step in 1..=8u64 {
            bytes += 2_500_000;
            let _ = tp.record(t0 + Duration::from_millis(step * 250), bytes);
        }

        // Phase 2: steady 35 MB/s for 2.5 seconds (8.75 MB per 250ms)
        let mut last_mbps = 0.0;
        for step in 9..=18u64 {
            bytes += 8_750_000;
            last_mbps = tp.record(t0 + Duration::from_millis(step * 250), bytes);
        }
        assert!(
            (last_mbps - 35.0).abs() < 0.5,
            "expected ~35.0 MB/s in 2s sliding window, got {last_mbps:.2}"
        );

        // Phase 3: shifts to 20 MB/s for 2.5 seconds (5.0 MB per 250ms)
        for step in 19..=28u64 {
            bytes += 5_000_000;
            last_mbps = tp.record(t0 + Duration::from_millis(step * 250), bytes);
        }
        assert!(
            (last_mbps - 20.0).abs() < 0.5,
            "expected ~20.0 MB/s after rate change, got {last_mbps:.2}"
        );
    }

    #[test]
    fn normalize_decline_reason_maps_legacy_and_explicit_reasons() {
        assert_eq!(normalize_decline_reason("declined"), "Declined by recipient");
        assert_eq!(normalize_decline_reason(""), "Declined by recipient");
        assert_eq!(normalize_decline_reason("timeout"), "No response (timed out)");
        assert_eq!(
            normalize_decline_reason("File transfers disabled on this route"),
            "File transfers disabled on this route"
        );
    }
}
