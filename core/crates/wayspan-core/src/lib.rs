pub mod error;
pub mod pairing;
pub mod protocol;
pub mod route;
pub mod session;
pub mod transfer;
pub mod transport;

pub use error::{WayspanError, Result};
pub use pairing::{
    IssuedPairingOffer, PairingPayload, PairingStore, PairingTokenRecord,
    DEFAULT_PAIRING_TTL_SECS, PAIRING_URI_VERSION,
};
pub use protocol::{
    enforce_otp_policy, WireEnvelope, WireFrame, WAYSPAN_ALPN, PROTOCOL_VERSION,
};
pub use route::{
    is_advertisable_lan_ip, is_tailscale_host, is_virtual_interface_name, probe_tailscale_https,
    validate_tailscale_https_url, DeviceRouteTable, RouteEntry, RouteKind, RouteManager, RoutePlan,
    RouteStatus, TailscaleProbeResult, CONNECT_FAIL_COOLDOWN_SECS,
    HIGHER_PRIORITY_UPGRADE_INTERVAL_SECS, PROBE_TIMEOUT_MS, RESPONSIVE_HEADSTART_MS,
    SILENT_BACKOFF_CAP_SECS, WAKE_RACE_THRESHOLD_MS,
};
pub use session::{
    DeviceRole, DeviceSession, ReplayWindow, RoutePermissions, ScopeKind, SessionStore,
    DEFAULT_MAX_TIMESTAMP_SKEW_SECS, REPLAY_WINDOW_SIZE, SESSION_INACTIVITY_WINDOW_SECS,
    SESSION_TOKEN_TTL_SECS,
};
pub use transfer::{
    compute_total_chunks, hash_file_sha256, hash_slice_sha256, prepare_batch, sanitize_file_name,
    BatchManifest, BatchTransferSummary, ChunkFrame, FileManifest, FileReceiver, FileSender,
    TransferCheckpoint, DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE,
};
pub use transport::{
    load_or_generate_secret_key, ping_connection, record_transport_telemetry,
    recv_batch_over_connection, recv_file_over_connection, send_batch_over_connection,
    send_file_over_connection, IrohTransport, TransferRecvOutcome, TransferSendOutcome,
    TransportConfig, TransportRelayMode,
};
