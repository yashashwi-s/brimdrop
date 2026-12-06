pub mod error;
pub mod pairing;
pub mod protocol;
pub mod route;
pub mod session;
pub mod transfer;
pub mod transport;

pub use error::{BrimdropError, Result};
pub use pairing::{
    IssuedPairingOffer, PairingPayload, PairingStore, PairingTokenRecord,
    DEFAULT_PAIRING_TTL_SECS, PAIRING_URI_VERSION,
};
pub use protocol::{
    enforce_otp_policy, read_envelope, read_envelope_after_first_byte, validate_open_url,
    validate_recent_media, write_envelope, MediaAction, RecentMediaEntry, WireEnvelope, WireFrame,
    PROTOCOL_VERSION, BRIMDROP_ALPN,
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
    compute_total_chunks, hash_file_handle_and_chunks_sha256, hash_file_sha256, hash_slice_sha256,
    prepare_batch, prepare_folder, sanitize_file_name, sanitize_relative_path, BatchManifest,
    BatchTransferSummary, ChunkFrame, FileManifest, FileReceiver, FileSender, TransferCheckpoint,
    DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE, MAX_FOLDER_FILES,
};
pub use transport::{
    load_or_generate_secret_key, normalize_decline_reason, ping_connection,
    record_transport_telemetry, recv_batch_over_connection, recv_file_on_stream,
    recv_file_on_stream_after_tag, recv_file_on_stream_after_tag_with_progress,
    recv_file_over_connection, recv_file_striped_over_connection, recv_file_striped_with_workers,
    recv_file_striped_with_workers_and_progress, send_batch_over_connection,
    send_batch_over_connection_with_controls, send_file_over_connection,
    send_file_over_connection_with_hooks, send_file_striped_over_connection,
    send_file_striped_over_connection_with_hooks, IrohTransport, SlidingThroughput,
    TransferProgressCallback, TransferRecvOutcome, TransferRecvProgressCallback,
    TransferSendOutcome, TransferWaitingCallback, TransportConfig, TransportRelayMode,
    BULK_STREAM_PRIORITY, CONTROL_STREAM_PRIORITY, WIRE_TAG_OFFER, WIRE_TAG_STRIPED_OFFER,
    WIRE_TAG_STRIPED_WORKER,
};
