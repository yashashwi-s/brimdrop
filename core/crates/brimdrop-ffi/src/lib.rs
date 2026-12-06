use std::collections::{BTreeSet, HashMap, VecDeque};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

use iroh::endpoint::Connection;
use iroh::{EndpointAddr, EndpointId, RelayUrl, TransportAddr};
use sha2::{Digest, Sha256};
use brimdrop_core::error::BrimdropError;
use brimdrop_core::pairing::{
    generate_random_bytes, now_unix_secs, PairingPayload, PairingStore, DEFAULT_PAIRING_TTL_SECS,
};
use brimdrop_core::protocol::{
    enforce_otp_policy, read_envelope, read_envelope_after_first_byte, validate_open_url,
    validate_recent_media, write_envelope, MediaAction, RecentMediaEntry, WireEnvelope, WireFrame,
    MAX_CLIPBOARD_IMAGE_BYTES, MAX_CLIPBOARD_TEXT_BYTES, MAX_REPLY_BYTES, MAX_RING_SECS,
};
use brimdrop_core::route::{
    is_advertisable_lan_ip, RouteEntry, RouteKind, RouteManager, RouteStatus,
};
use brimdrop_core::session::{DeviceRole, DeviceSession, RoutePermissions, ScopeKind, SessionStore};
use brimdrop_core::transfer::{
    prepare_batch, prepare_folder, sanitize_file_name, sanitize_relative_path, BatchManifest,
    FileManifest, FileSender, DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE, MAX_FOLDER_FILES,
};
use brimdrop_core::transport::{
    load_or_generate_secret_key, normalize_decline_reason, read_striped_offer_header,
    read_striped_worker_transfer_id, recv_file_on_stream_after_tag_with_gate,
    recv_file_over_connection, recv_file_striped_with_workers_and_progress,
    send_batch_over_connection_with_controls, send_file_over_connection,
    send_file_over_connection_with_hooks, send_file_striped_over_connection_with_hooks,
    write_decline, FileAcceptGate, IrohTransport, TransferProgressCallback,
    TransferRecvProgressCallback, TransferWaitingCallback, TransportConfig,
    CONTROL_STREAM_PRIORITY, WIRE_TAG_OFFER, WIRE_TAG_STRIPED_OFFER, WIRE_TAG_STRIPED_WORKER,
};

uniffi::setup_scaffolding!();

#[cfg(target_os = "android")]
static ANDROID_JNI_INIT: std::sync::Once = std::sync::Once::new();

/// Initializes `iroh`'s Android JNI context (`ndk_context`) from `BrimdropApplication.onCreate()`
/// so `iroh`'s DNS resolver reads the phone's active network DNS servers via `ConnectivityManager`
/// instead of hitting an uninitialized `ndk_context`.
#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "system" fn Java_com_brimdrop_android_bridge_AndroidJniBridge_nativeInitContext(
    env: jni::JNIEnv<'_>,
    _class: jni::objects::JClass<'_>,
    app_context: jni::objects::JObject<'_>,
) {
    ANDROID_JNI_INIT.call_once(|| {
        if let (Ok(vm), Ok(global_ref)) = (env.get_java_vm(), env.new_global_ref(app_context)) {
            let vm_ptr = vm.get_java_vm_pointer().cast::<std::ffi::c_void>();
            let ctx_ptr = global_ref.as_raw().cast::<std::ffi::c_void>();
            // Intentionally leak the GlobalRef for the lifetime of the Android process as required
            // by `iroh::dns::install_android_jni_context` / `ndk_context`.
            std::mem::forget(global_ref);
            unsafe {
                iroh::dns::install_android_jni_context(vm_ptr, ctx_ptr);
            }
        }
    });
}

const MAX_EVENT_QUEUE: usize = 512;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("invalid input: {message}")]
    InvalidInput { message: String },
    #[error("pairing failed: {message}")]
    PairingError { message: String },
    #[error("session error: {message}")]
    SessionError { message: String },
    #[error("permission denied: {message}")]
    PermissionDenied { message: String },
    #[error("OTP notification blocked: {message}")]
    OtpBlocked { message: String },
    #[error("route error: {message}")]
    RouteError { message: String },
    #[error("transfer error: {message}")]
    TransferError { message: String },
    #[error("transport error: {message}")]
    TransportError { message: String },
    #[error("storage error: {message}")]
    StorageError { message: String },
    /// The device is paired but has no live connection right now. Nothing was sent.
    #[error("not connected: {message}")]
    NotConnected { message: String },
}

impl From<BrimdropError> for FfiError {
    fn from(err: BrimdropError) -> Self {
        match err {
            BrimdropError::PairingTokenExpired
            | BrimdropError::PairingTokenAlreadyUsed
            | BrimdropError::PairingTokenInvalid
            | BrimdropError::InvalidPairingUri(_) => FfiError::PairingError {
                message: err.to_string(),
            },
            BrimdropError::SessionNotFound(_)
            | BrimdropError::SessionRevoked(_)
            | BrimdropError::SessionAuthFailed(_)
            | BrimdropError::ReplayRejected { .. }
            | BrimdropError::TimestampSkewRejected { .. } => FfiError::SessionError {
                message: err.to_string(),
            },
            BrimdropError::PermissionDenied { .. } => FfiError::PermissionDenied {
                message: err.to_string(),
            },
            BrimdropError::OtpNotificationBlocked => FfiError::OtpBlocked {
                message: err.to_string(),
            },
            BrimdropError::RouteNotFound(_)
            | BrimdropError::InvalidRouteUrl(_)
            | BrimdropError::NoAvailableRoute(_) => FfiError::RouteError {
                message: err.to_string(),
            },
            BrimdropError::TransferNotFound(_)
            | BrimdropError::ChunkHashMismatch { .. }
            | BrimdropError::FileHashMismatch { .. }
            | BrimdropError::InvalidChunkIndex { .. }
            | BrimdropError::TransferIncomplete { .. } => FfiError::TransferError {
                message: err.to_string(),
            },
            BrimdropError::Protocol(_) | BrimdropError::Transport(_) => FfiError::TransportError {
                message: err.to_string(),
            },
            BrimdropError::Storage(_) | BrimdropError::Io(_) => FfiError::StorageError {
                message: err.to_string(),
            },
            BrimdropError::TransferDeclined(reason) => {
                let clean = normalize_decline_reason(&reason);
                let message = if clean.to_ascii_lowercase().contains("declined") {
                    clean
                } else {
                    format!("Declined — {clean}")
                };
                FfiError::TransferError { message }
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiDeviceRole {
    MacHost,
    AndroidCompanion,
}

impl From<FfiDeviceRole> for DeviceRole {
    fn from(value: FfiDeviceRole) -> Self {
        match value {
            FfiDeviceRole::MacHost => DeviceRole::MacHost,
            FfiDeviceRole::AndroidCompanion => DeviceRole::AndroidCompanion,
        }
    }
}

impl From<DeviceRole> for FfiDeviceRole {
    fn from(value: DeviceRole) -> Self {
        match value {
            DeviceRole::MacHost => FfiDeviceRole::MacHost,
            DeviceRole::AndroidCompanion => FfiDeviceRole::AndroidCompanion,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiRouteKind {
    LanDirect,
    TailscaleHttps,
    IrohDirect,
    IrohRelay,
}

impl From<RouteKind> for FfiRouteKind {
    fn from(value: RouteKind) -> Self {
        match value {
            RouteKind::LanDirect => FfiRouteKind::LanDirect,
            RouteKind::TailscaleHttps => FfiRouteKind::TailscaleHttps,
            RouteKind::IrohDirect => FfiRouteKind::IrohDirect,
            RouteKind::IrohRelay => FfiRouteKind::IrohRelay,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiRouteStatus {
    Unknown,
    Active,
    Reachable,
    Degraded,
    Skipped,
    Failed,
}

impl From<RouteStatus> for FfiRouteStatus {
    fn from(value: RouteStatus) -> Self {
        match value {
            RouteStatus::Unknown => FfiRouteStatus::Unknown,
            RouteStatus::Active => FfiRouteStatus::Active,
            RouteStatus::Reachable => FfiRouteStatus::Reachable,
            RouteStatus::Degraded => FfiRouteStatus::Degraded,
            RouteStatus::Skipped => FfiRouteStatus::Skipped,
            RouteStatus::Failed => FfiRouteStatus::Failed,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiConnectionState {
    Stopped,
    Idle,
    Connecting,
    Connected,
    Reconnecting,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiEventKind {
    EngineStarted,
    EngineStopped,
    DevicePaired,
    DeviceRevoked,
    RouteUpdated,
    NotificationSent,
    NotificationReceived,
    NotificationReplyReceived,
    NotificationDismissed,
    ClipboardSent,
    ClipboardReceived,
    FileSent,
    FileReceived,
    TransferProgress,
    TransferCancelled,
    BatchCompleted,
    TelemetryUpdated,
    RingPhoneRequested,
    OpenUrlRequested,
    MediaControlRequested,
    RecentMediaUpdated,
    MediaPullRequested,
    NetworkChanged,
    SystemWake,
    // ---- v1.0.4 append-only (never reorder) ----
    /// payload `{"ringing":bool,"reason":str}`
    RingStateChanged,
    /// payload `{transfer_id, prep_id?, file_name, direction, reason, resumable}`
    TransferFailed,
    /// payload `{transfer_id, file_name, file_size, expires_in_secs}`
    IncomingFileOffer,
    /// payload `{device_id, route_id?}`
    PeerConnected,
    /// payload `{device_id}`
    PeerDisconnected,
}

/// Result of [`BrimdropEngine::set_local_clipboard`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiClipboardSyncOutcome {
    /// Delivered to the connected peer.
    Sent,
    /// Same content as the latest known clip (from either side), or older than it. Nothing sent.
    Unchanged,
    /// Stored as latest; it is pushed automatically when the peer reconnects.
    PendingOffline,
}

/// Reconciled clipboard state for one paired device (content previews are in-memory only).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiClipboardState {
    pub mime_type: String,
    /// At most 120 characters of text, `"[image/png]"` for binary clips, or empty after a restart.
    pub preview: String,
    pub sha256_hex: String,
    pub updated_at_ms: i64,
    pub origin_is_local: bool,
    pub peer_in_sync: bool,
    pub last_synced_at_ms: Option<i64>,
}

/// Latest reconciled clip per device. Content lives in memory only; `clipboard_meta.json`
/// persists only hash/timestamp/origin metadata.
#[derive(Debug, Clone)]
struct ClipLatest {
    mime_type: String,
    text: Option<String>,
    payload_b64: Option<String>,
    sha256_hex: String,
    updated_at_ms: i64,
    origin_local: bool,
    origin_device_id: String,
    peer_has: bool,
    last_synced_at_ms: Option<i64>,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
struct ClipMeta {
    sha256_hex: String,
    updated_at_ms: i64,
    /// `"local"` or `"remote"`.
    origin: String,
    #[serde(default)]
    origin_device_id: String,
    #[serde(default)]
    mime_type: String,
}

#[derive(Debug, Clone, Default, serde::Serialize, serde::Deserialize)]
struct DevicePrefs {
    #[serde(default)]
    trusted_auto_accept: HashMap<String, bool>,
}

const FILE_OFFER_TIMEOUT_SECS: u64 = 60;
const MAX_NOTIFICATION_ID_BYTES: usize = 256;

fn now_millis_i64() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Content digest shared by both peers for echo prevention (mime + text + base64 payload).
fn clip_sha256_hex(mime_type: &str, text: Option<&str>, payload_b64: Option<&str>) -> String {
    let mut hasher = Sha256::new();
    hasher.update(mime_type.as_bytes());
    if let Some(t) = text {
        hasher.update(t.as_bytes());
    }
    if let Some(b) = payload_b64 {
        hasher.update(b.as_bytes());
    }
    hex::encode(hasher.finalize())
}

/// Newer `updated_at_ms` wins; on a tie the lexicographically larger origin device id wins.
fn clip_is_newer(a_ms: i64, a_origin: &str, b_ms: i64, b_origin: &str) -> bool {
    a_ms > b_ms || (a_ms == b_ms && a_origin > b_origin)
}

fn validate_clip_input(text: &Option<String>, payload_b64: &Option<String>) -> Result<(), FfiError> {
    if let Some(ref t) = text {
        if t.len() > MAX_CLIPBOARD_TEXT_BYTES {
            return Err(FfiError::InvalidInput {
                message: format!("clipboard text exceeds {MAX_CLIPBOARD_TEXT_BYTES} bytes"),
            });
        }
    }
    if let Some(ref b) = payload_b64 {
        if b.len() > (MAX_CLIPBOARD_IMAGE_BYTES * 4 / 3 + 16) {
            return Err(FfiError::InvalidInput {
                message: format!("clipboard binary payload exceeds {MAX_CLIPBOARD_IMAGE_BYTES} bytes"),
            });
        }
    }
    if text.is_none() && payload_b64.is_none() {
        return Err(FfiError::InvalidInput {
            message: "clipboard item requires text or payload_b64".into(),
        });
    }
    Ok(())
}

fn new_prep_id() -> String {
    let bytes = brimdrop_core::pairing::generate_random_bytes::<4>()
        .unwrap_or_else(|_| (now_millis_i64() as u32).to_be_bytes());
    format!("prep-{}", hex::encode(bytes))
}

fn write_json_atomically<T: serde::Serialize>(path: &std::path::Path, value: &T) {
    if let Ok(bytes) = serde_json::to_vec_pretty(value) {
        let tmp = path.with_extension("json.tmp");
        if std::fs::write(&tmp, bytes).is_ok() {
            let _ = std::fs::rename(&tmp, path);
        }
    }
}

fn not_connected(device_id: &str) -> FfiError {
    FfiError::NotConnected {
        message: format!("device {device_id} is not connected"),
    }
}

/// Duplicates a caller-owned descriptor so the caller may close its copy immediately.
#[cfg(unix)]
fn dup_caller_fd(fd: i32) -> Result<std::os::fd::OwnedFd, FfiError> {
    use std::os::fd::BorrowedFd;
    if fd < 0 {
        return Err(FfiError::InvalidInput {
            message: format!("invalid file descriptor {fd}"),
        });
    }
    // SAFETY: the FFI contract requires `fd` to be open for the duration of this call. We only
    // borrow it long enough to `dup` it into an `OwnedFd` that we close ourselves.
    let borrowed = unsafe { BorrowedFd::borrow_raw(fd) };
    borrowed
        .try_clone_to_owned()
        .map_err(|e| FfiError::InvalidInput {
            message: format!("cannot duplicate file descriptor {fd}: {e}"),
        })
}

/// Duplicates a caller-owned Unix file descriptor into an owned `Arc<std::fs::File>` verified
/// via `fstat` (`file.metadata().is_file()`). All chunk reads use stateless positional `pread`
/// (`FileExt::read_at`), avoiding `/proc/self/fd` re-opens (and Android scoped-storage `EACCES`)
/// as well as any shared-offset seek races across parallel stripes.
#[cfg(unix)]
fn dup_caller_file(fd: i32) -> Result<Arc<std::fs::File>, FfiError> {
    let owned = dup_caller_fd(fd)?;
    let file = std::fs::File::from(owned);
    let meta = file.metadata().map_err(|e| FfiError::InvalidInput {
        message: format!("cannot inspect file descriptor {fd}: {e}"),
    })?;
    if !meta.is_file() {
        return Err(FfiError::InvalidInput {
            message: "descriptor is not a seekable regular file; stage a copy instead".into(),
        });
    }
    Ok(Arc::new(file))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiMediaAction {
    PlayPause,
    Next,
    Previous,
    VolumeUp,
    VolumeDown,
    Mute,
}

impl From<FfiMediaAction> for MediaAction {
    fn from(value: FfiMediaAction) -> Self {
        match value {
            FfiMediaAction::PlayPause => MediaAction::PlayPause,
            FfiMediaAction::Next => MediaAction::Next,
            FfiMediaAction::Previous => MediaAction::Previous,
            FfiMediaAction::VolumeUp => MediaAction::VolumeUp,
            FfiMediaAction::VolumeDown => MediaAction::VolumeDown,
            FfiMediaAction::Mute => MediaAction::Mute,
        }
    }
}

impl From<MediaAction> for FfiMediaAction {
    fn from(value: MediaAction) -> Self {
        match value {
            MediaAction::PlayPause => FfiMediaAction::PlayPause,
            MediaAction::Next => FfiMediaAction::Next,
            MediaAction::Previous => FfiMediaAction::Previous,
            MediaAction::VolumeUp => FfiMediaAction::VolumeUp,
            MediaAction::VolumeDown => FfiMediaAction::VolumeDown,
            MediaAction::Mute => FfiMediaAction::Mute,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DeviceTelemetryRecord {
    pub battery_percent: u8,
    pub is_charging: bool,
    pub network_type: String,
    pub free_storage_mb: u64,
    pub updated_at_unix: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RecentMediaRecord {
    pub media_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub captured_at_unix: u64,
    pub thumbnail_b64: String,
}

impl From<RecentMediaEntry> for RecentMediaRecord {
    fn from(e: RecentMediaEntry) -> Self {
        Self {
            media_id: e.media_id,
            file_name: e.file_name,
            mime_type: e.mime_type,
            size_bytes: e.size_bytes,
            captured_at_unix: e.captured_at_unix,
            thumbnail_b64: e.thumbnail_b64,
        }
    }
}

impl From<RecentMediaRecord> for RecentMediaEntry {
    fn from(r: RecentMediaRecord) -> Self {
        Self {
            media_id: r.media_id,
            file_name: r.file_name,
            mime_type: r.mime_type,
            size_bytes: r.size_bytes,
            captured_at_unix: r.captured_at_unix,
            thumbnail_b64: r.thumbnail_b64,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ClipboardHistoryRecord {
    pub id: String,
    pub mime_type: String,
    pub text: Option<String>,
    pub payload_b64: Option<String>,
    pub sha256_hex: String,
    pub timestamp_unix: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiRoutePermissions {
    pub notifications: bool,
    pub clipboard: bool,
    pub files: bool,
}

impl From<RoutePermissions> for FfiRoutePermissions {
    fn from(p: RoutePermissions) -> Self {
        Self {
            notifications: p.notifications,
            clipboard: p.clipboard,
            files: p.files,
        }
    }
}

impl From<FfiRoutePermissions> for RoutePermissions {
    fn from(p: FfiRoutePermissions) -> Self {
        Self {
            notifications: p.notifications,
            clipboard: p.clipboard,
            files: p.files,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PairingOffer {
    pub uri: String,
    pub token_id: String,
    pub expires_at_unix: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PairedDeviceRecord {
    pub device_id: String,
    pub node_id: String,
    pub device_name: String,
    pub role: FfiDeviceRole,
    pub paired_at_unix: u64,
    pub last_seen_unix: u64,
    pub revoked: bool,
    pub default_permissions: FfiRoutePermissions,
}

impl From<DeviceSession> for PairedDeviceRecord {
    fn from(s: DeviceSession) -> Self {
        Self {
            device_id: s.device_id,
            node_id: s.node_id,
            device_name: s.device_name,
            role: s.role.into(),
            paired_at_unix: s.paired_at_unix,
            last_seen_unix: s.last_seen_unix,
            revoked: s.revoked,
            default_permissions: s.default_permissions.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RouteRecord {
    pub route_id: String,
    pub kind: FfiRouteKind,
    pub endpoint: String,
    pub user_priority: u32,
    pub status: FfiRouteStatus,
    pub ewma_rtt_ms: Option<f64>,
    pub ewma_throughput_mbps: Option<f64>,
    pub consecutive_failures: u32,
    pub learned_after_pairing: bool,
    pub permissions: FfiRoutePermissions,
}

impl From<RouteEntry> for RouteRecord {
    fn from(r: RouteEntry) -> Self {
        Self {
            route_id: r.route_id,
            kind: r.kind.into(),
            endpoint: r.endpoint,
            user_priority: r.user_priority,
            status: r.status.into(),
            ewma_rtt_ms: r.ewma_rtt_ms,
            ewma_throughput_mbps: r.ewma_throughput_mbps,
            consecutive_failures: r.consecutive_failures,
            learned_after_pairing: r.learned_after_pairing,
            permissions: r.permissions.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ConnectionStatus {
    pub state: FfiConnectionState,
    pub local_node_id: String,
    pub active_device_id: Option<String>,
    pub active_route_id: Option<String>,
    pub active_route_kind: Option<FfiRouteKind>,
    pub bound_sockets: Vec<String>,
    pub paired_device_count: u32,
    pub last_reconnect_ms: Option<u64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CoreEvent {
    pub event_id: u64,
    pub timestamp_unix: u64,
    pub kind: FfiEventKind,
    pub device_id: Option<String>,
    pub route_id: Option<String>,
    pub title: Option<String>,
    pub body: Option<String>,
    pub payload_json: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TransferReceipt {
    pub transfer_id: String,
    pub file_name: String,
    pub file_size: u64,
    pub total_chunks: u32,
    pub sha256_hex: String,
    pub route_id: String,
    pub delivered: bool,
}

/// One file entry inside a structure-preserving folder transfer (`send_folder_entries`),
/// supporting zero-copy Unix FDs (e.g. Android SAF DocumentTree descriptors) or disk paths.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiFolderFileEntry {
    pub relative_path: String,
    pub file_path: Option<String>,
    pub fd: Option<i32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BatchTransferReceipt {
    pub batch_id: String,
    pub total_files: u32,
    pub total_bytes: u64,
    pub delivered_files: u32,
    pub corrupt_files: u32,
    pub route_id: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TransferProgressRecord {
    pub transfer_id: String,
    pub device_id: String,
    pub file_name: String,
    pub bytes_transferred: u64,
    pub total_bytes: u64,
    pub throughput_mbps: f64,
    pub eta_secs: u64,
    pub cancelled: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LoopbackSelftestReport {
    pub passed: bool,
    pub payload_mib: f64,
    pub throughput_mbps: f64,
    pub reconnect_ms: u64,
    pub sha256_verified: bool,
    pub rejected_corrupt_chunks: u64,
    pub summary: String,
}

struct EngineState {
    data_dir: PathBuf,
    device_name: String,
    role: DeviceRole,
    local_node_id: String,
    pairing: PairingStore,
    sessions: SessionStore,
    routes: RouteManager,
    events: VecDeque<CoreEvent>,
    connection_state: FfiConnectionState,
    active_device_id: Option<String>,
    active_route_id: Option<String>,
    active_route_kind: Option<FfiRouteKind>,
    last_reconnect_ms: Option<u64>,
    transport: Option<IrohTransport>,
    peer_connections: HashMap<String, Connection>,
    accept_task: Option<tokio::task::JoinHandle<()>>,
    telemetry: HashMap<String, DeviceTelemetryRecord>,
    recent_media: HashMap<String, Vec<RecentMediaRecord>>,
    clipboard_history: HashMap<String, VecDeque<ClipboardHistoryRecord>>,
    trusted_auto_accept: HashMap<String, bool>,
    active_transfer_cancels: HashMap<String, Arc<AtomicBool>>,
    active_transfer_progress: HashMap<String, TransferProgressRecord>,
    started_at_unix: u64,
    reconnect_samples_ms: Vec<u64>,
    clipboard_latest: HashMap<String, ClipLatest>,
    pending_file_offers: HashMap<String, Vec<tokio::sync::oneshot::Sender<bool>>>,
    event_cv: Arc<Condvar>,
    idle_mode: bool,
}

#[derive(uniffi::Object)]
pub struct BrimdropEngine {
    runtime: tokio::runtime::Runtime,
    state: Arc<Mutex<EngineState>>,
    event_cv: Arc<Condvar>,
    next_event_id: Arc<AtomicU64>,
}

impl BrimdropEngine {
    #[allow(clippy::too_many_arguments)]
    fn push_event_locked(
        state: &mut EngineState,
        counter: &AtomicU64,
        kind: FfiEventKind,
        device_id: Option<String>,
        route_id: Option<String>,
        title: Option<String>,
        body: Option<String>,
        payload_json: Option<String>,
    ) {
        let id = counter.fetch_add(1, Ordering::Relaxed) + 1;
        // Coalesce: a new progress event (or a terminal transfer event) supersedes every queued
        // TransferProgress for the same transfer_id / prep_id, so slow pollers never replay stale
        // progress after completion and the queue cannot fill up with progress spam.
        if matches!(
            kind,
            FfiEventKind::TransferProgress
                | FfiEventKind::FileSent
                | FfiEventKind::FileReceived
                | FfiEventKind::BatchCompleted
                | FfiEventKind::TransferFailed
                | FfiEventKind::TransferCancelled
        ) {
            if let Some(v) = payload_json
                .as_deref()
                .and_then(|p| serde_json::from_str::<serde_json::Value>(p).ok())
            {
                let mut needles = Vec::new();
                for key in ["transfer_id", "prep_id"] {
                    if let Some(val) = v.get(key).and_then(|t| t.as_str()) {
                        needles.push(format!(
                            "\"transfer_id\":{}",
                            serde_json::Value::String(val.to_string())
                        ));
                    }
                }
                if !needles.is_empty() {
                    state.events.retain(|e| {
                        !(e.kind == FfiEventKind::TransferProgress
                            && e.payload_json
                                .as_deref()
                                .is_some_and(|p| needles.iter().any(|n| p.contains(n.as_str()))))
                    });
                }
            }
        }
        if state.events.len() >= MAX_EVENT_QUEUE {
            // Evict the oldest progress event first so terminal events (FileReceived, Ring) survive.
            match state
                .events
                .iter()
                .position(|e| e.kind == FfiEventKind::TransferProgress)
            {
                Some(pos) => {
                    state.events.remove(pos);
                }
                None => {
                    state.events.pop_front();
                }
            }
        }
        state.events.push_back(CoreEvent {
            event_id: id,
            timestamp_unix: now_unix_secs(),
            kind,
            device_id,
            route_id,
            title,
            body,
            payload_json,
        });
        state.event_cv.notify_all();
    }

    fn resolve_active_route_id(state: &EngineState, device_id: &str) -> Result<String, FfiError> {
        if let Some(route) = state.routes.active_route(device_id) {
            return Ok(route.route_id.clone());
        }
        let plan = state.routes.plan_connection_attempts(device_id)?;
        plan.ordered_all()
            .first()
            .map(|r| r.route_id.clone())
            .ok_or_else(|| FfiError::RouteError {
                message: format!("no route registered for device {device_id}"),
            })
    }

    fn record_reconnect_sample_locked(state: &mut EngineState, elapsed_ms: u64) {
        if state.reconnect_samples_ms.len() >= 256 {
            state.reconnect_samples_ms.remove(0);
        }
        state.reconnect_samples_ms.push(elapsed_ms);
        state.last_reconnect_ms = Some(elapsed_ms);
    }

    fn local_endpoint_hints_locked(state: &EngineState) -> Vec<String> {
        let Some(transport) = state.transport.as_ref() else {
            return vec![];
        };
        let ep_addr = transport.endpoint_addr();
        let all_ips: Vec<SocketAddr> = ep_addr
            .ip_addrs()
            .copied()
            .filter(|a| !a.ip().is_unspecified())
            .collect();
        let advertisable: Vec<String> = all_ips
            .iter()
            .filter(|a| is_advertisable_lan_ip(a.ip()))
            .map(ToString::to_string)
            .collect();
        if !advertisable.is_empty() {
            return advertisable;
        }
        if !all_ips.is_empty() {
            return all_ips.into_iter().map(|a| a.to_string()).collect();
        }
        transport
            .bound_sockets()
            .into_iter()
            .filter(|a| !a.ip().is_unspecified())
            .map(|a| a.to_string())
            .collect()
    }

    fn dispatch_control_envelope(
        &self,
        conn: Connection,
        envelope: WireEnvelope,
        label: &'static str,
    ) -> Result<(), FfiError> {
        self.runtime.block_on(async move {
            let (mut send, _recv) = conn
                .open_bi()
                .await
                .map_err(|e| BrimdropError::Transport(format!("open_bi {label}: {e}")))?;
            let _ = send.set_priority(CONTROL_STREAM_PRIORITY);
            write_envelope(&mut send, &envelope).await?;
            send.finish()
                .map_err(|e| BrimdropError::Transport(format!("finish {label}: {e}")))?;
            Ok::<(), BrimdropError>(())
        })?;
        Ok(())
    }

    fn lock_state(&self) -> Result<std::sync::MutexGuard<'_, EngineState>, FfiError> {
        self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })
    }

    /// Returns the live (not closed) connection for `device_id`, if any.
    fn live_conn_locked(state: &EngineState, device_id: &str) -> Option<Connection> {
        state
            .peer_connections
            .get(device_id)
            .filter(|c| c.close_reason().is_none())
            .cloned()
    }

    /// Removes `device_id`'s connection if it is still the one identified by `stable_id`, resets
    /// clipboard sync flags, updates the connection state and pushes `PeerDisconnected`.
    fn drop_peer_connection_locked(
        state: &mut EngineState,
        counter: &AtomicU64,
        device_id: &str,
        stable_id: usize,
    ) -> bool {
        let matches = state
            .peer_connections
            .get(device_id)
            .map(|c| c.stable_id() == stable_id)
            .unwrap_or(false);
        if !matches {
            return false;
        }
        state.peer_connections.remove(device_id);
        if let Some(latest) = state.clipboard_latest.get_mut(device_id) {
            latest.peer_has = false;
        }
        if state.peer_connections.is_empty()
            && state.connection_state != FfiConnectionState::Stopped
        {
            state.connection_state = FfiConnectionState::Idle;
            state.active_device_id = None;
            state.active_route_id = None;
            state.active_route_kind = None;
        }
        Self::push_event_locked(
            state,
            counter,
            FfiEventKind::PeerDisconnected,
            Some(device_id.to_string()),
            None,
            Some("Peer disconnected".into()),
            None,
            Some(serde_json::json!({ "device_id": device_id }).to_string()),
        );
        true
    }

    /// Pushes `PeerConnected` and, when our latest clip has not reached the peer yet, returns a
    /// sealed `ClipboardSync` envelope (plus its sha) for the caller to send on a new stream.
    fn on_peer_established_locked(
        state: &mut EngineState,
        counter: &AtomicU64,
        device_id: &str,
        route_id: Option<String>,
    ) -> Option<(WireEnvelope, String)> {
        Self::push_event_locked(
            state,
            counter,
            FfiEventKind::PeerConnected,
            Some(device_id.to_string()),
            route_id.clone(),
            Some("Peer connected".into()),
            None,
            Some(serde_json::json!({ "device_id": device_id, "route_id": route_id }).to_string()),
        );
        let needs_push = state
            .clipboard_latest
            .get(device_id)
            .map(|l| !l.peer_has && (l.text.is_some() || l.payload_b64.is_some()))
            .unwrap_or(false);
        if !needs_push {
            return None;
        }
        let sha = state.clipboard_latest.get(device_id)?.sha256_hex.clone();
        Self::clip_sync_envelope_locked(state, device_id).map(|env| (env, sha))
    }

    /// Seals our latest clip for `device_id` as a `ClipboardSync` frame (None without content).
    fn clip_sync_envelope_locked(state: &mut EngineState, device_id: &str) -> Option<WireEnvelope> {
        let latest = state.clipboard_latest.get(device_id)?.clone();
        if latest.text.is_none() && latest.payload_b64.is_none() {
            return None;
        }
        let (seq, token) = state.sessions.next_outgoing_seq(device_id).ok()?;
        WireEnvelope::seal(
            state.local_node_id.clone(),
            &token,
            seq,
            now_unix_secs(),
            WireFrame::ClipboardSync {
                id: format!("clip-{seq}"),
                mime_type: latest.mime_type,
                text: latest.text,
                payload_b64: latest.payload_b64,
                sha256_hex: latest.sha256_hex,
                updated_at_ms: latest.updated_at_ms,
                origin_device_id: latest.origin_device_id,
            },
        )
        .ok()
    }

    async fn send_envelope_async(
        conn: &Connection,
        envelope: &WireEnvelope,
        label: &str,
    ) -> Result<(), BrimdropError> {
        let (mut send, _recv) = conn
            .open_bi()
            .await
            .map_err(|e| BrimdropError::Transport(format!("open_bi {label}: {e}")))?;
        let _ = send.set_priority(CONTROL_STREAM_PRIORITY);
        write_envelope(&mut send, envelope).await?;
        send.finish()
            .map_err(|e| BrimdropError::Transport(format!("finish {label}: {e}")))?;
        Ok(())
    }

    /// Background clipboard push used by reconnect reconciliation and older-incoming push-back.
    async fn push_clip_task(
        conn: Connection,
        envelope: WireEnvelope,
        state: Arc<Mutex<EngineState>>,
        device_id: String,
        sha: String,
    ) {
        if Self::send_envelope_async(&conn, &envelope, "clipboard_sync")
            .await
            .is_ok()
        {
            if let Ok(mut guard) = state.lock() {
                if let Some(l) = guard.clipboard_latest.get_mut(&device_id) {
                    if l.sha256_hex == sha {
                        l.peer_has = true;
                        l.last_synced_at_ms = Some(now_millis_i64());
                    }
                }
            }
        }
    }

    fn save_clipboard_meta_locked(state: &EngineState) {
        let meta: HashMap<String, ClipMeta> = state
            .clipboard_latest
            .iter()
            .map(|(dev, l)| {
                (
                    dev.clone(),
                    ClipMeta {
                        sha256_hex: l.sha256_hex.clone(),
                        updated_at_ms: l.updated_at_ms,
                        origin: if l.origin_local { "local" } else { "remote" }.into(),
                        origin_device_id: l.origin_device_id.clone(),
                        mime_type: l.mime_type.clone(),
                    },
                )
            })
            .collect();
        write_json_atomically(&state.data_dir.join("clipboard_meta.json"), &meta);
    }

    fn load_clipboard_meta(dir: &std::path::Path) -> HashMap<String, ClipLatest> {
        let Ok(raw) = std::fs::read(dir.join("clipboard_meta.json")) else {
            return HashMap::new();
        };
        let meta: HashMap<String, ClipMeta> = serde_json::from_slice(&raw).unwrap_or_default();
        meta.into_iter()
            .map(|(dev, m)| {
                (
                    dev,
                    ClipLatest {
                        mime_type: m.mime_type,
                        text: None,
                        payload_b64: None,
                        sha256_hex: m.sha256_hex,
                        updated_at_ms: m.updated_at_ms,
                        origin_local: m.origin == "local",
                        origin_device_id: m.origin_device_id,
                        peer_has: false,
                        last_synced_at_ms: None,
                    },
                )
            })
            .collect()
    }

    fn save_device_prefs_locked(state: &EngineState) {
        let prefs = DevicePrefs {
            trusted_auto_accept: state.trusted_auto_accept.clone(),
        };
        write_json_atomically(&state.data_dir.join("device_prefs.json"), &prefs);
    }

    fn load_device_prefs(dir: &std::path::Path) -> DevicePrefs {
        std::fs::read(dir.join("device_prefs.json"))
            .ok()
            .and_then(|raw| serde_json::from_slice(&raw).ok())
            .unwrap_or_default()
    }

    /// Reconciles an incoming clip (newer wins, ties -> larger origin id). Returns our own newer
    /// clip as an envelope when the incoming one is older, so the caller can push it back.
    #[allow(clippy::too_many_arguments)]
    fn apply_incoming_clip_locked(
        state: &mut EngineState,
        counter: &AtomicU64,
        remote: &str,
        id: &str,
        mime_type: &str,
        text: &Option<String>,
        payload_b64: &Option<String>,
        updated_at_ms: i64,
        origin_device_id: &str,
    ) -> Option<(WireEnvelope, String)> {
        let sha = clip_sha256_hex(mime_type, text.as_deref(), payload_b64.as_deref());
        let now = now_millis_i64();
        enum Decision {
            Same,
            OursNewer,
            Adopt,
        }
        let decision = match state.clipboard_latest.get(remote) {
            Some(l) if l.sha256_hex == sha => Decision::Same,
            Some(l)
                if !clip_is_newer(updated_at_ms, origin_device_id, l.updated_at_ms, &l.origin_device_id) =>
            {
                Decision::OursNewer
            }
            _ => Decision::Adopt,
        };
        match decision {
            Decision::Same => {
                if let Some(l) = state.clipboard_latest.get_mut(remote) {
                    l.peer_has = true;
                    l.last_synced_at_ms = Some(now);
                    if l.text.is_none() && l.payload_b64.is_none() {
                        l.text = text.clone();
                        l.payload_b64 = payload_b64.clone();
                        l.mime_type = mime_type.to_string();
                    }
                }
                None
            }
            Decision::OursNewer => {
                let ours = state.clipboard_latest.get_mut(remote)?;
                ours.peer_has = false;
                let our_sha = ours.sha256_hex.clone();
                Self::clip_sync_envelope_locked(state, remote).map(|env| (env, our_sha))
            }
            Decision::Adopt => {
                state.clipboard_latest.insert(
                    remote.to_string(),
                    ClipLatest {
                        mime_type: mime_type.to_string(),
                        text: text.clone(),
                        payload_b64: payload_b64.clone(),
                        sha256_hex: sha.clone(),
                        updated_at_ms,
                        origin_local: false,
                        origin_device_id: origin_device_id.to_string(),
                        peer_has: true,
                        last_synced_at_ms: Some(now),
                    },
                );
                Self::save_clipboard_meta_locked(state);
                let hist = state.clipboard_history.entry(remote.to_string()).or_default();
                if hist.len() >= 10 {
                    hist.pop_front();
                }
                hist.push_back(ClipboardHistoryRecord {
                    id: id.to_string(),
                    mime_type: mime_type.to_string(),
                    text: text.clone(),
                    payload_b64: payload_b64.clone(),
                    sha256_hex: sha.clone(),
                    timestamp_unix: (updated_at_ms.max(0) / 1000) as u64,
                });
                let payload_json = serde_json::json!({
                    "id": id,
                    "mime_type": mime_type,
                    "sha256_hex": sha,
                    "has_binary": payload_b64.is_some(),
                    "updated_at_ms": updated_at_ms,
                    "origin_device_id": origin_device_id,
                })
                .to_string();
                Self::push_event_locked(
                    state,
                    counter,
                    FfiEventKind::ClipboardReceived,
                    Some(remote.to_string()),
                    None,
                    Some("Clipboard Sync".into()),
                    text.clone().or_else(|| Some(format!("[{mime_type}]"))),
                    Some(payload_json),
                );
                None
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn push_transfer_failed_locked(
        state: &mut EngineState,
        counter: &AtomicU64,
        device_id: &str,
        route_id: Option<String>,
        transfer_id: &str,
        prep_id: Option<&str>,
        file_name: &str,
        direction: &str,
        reason: &str,
        resumable: bool,
    ) {
        let payload_json = serde_json::json!({
            "transfer_id": transfer_id,
            "prep_id": prep_id,
            "file_name": file_name,
            "direction": direction,
            "reason": reason,
            "resumable": resumable,
        })
        .to_string();
        Self::push_event_locked(
            state,
            counter,
            FfiEventKind::TransferFailed,
            Some(device_id.to_string()),
            route_id,
            Some(file_name.to_string()),
            Some(reason.to_string()),
            Some(payload_json),
        );
    }

    fn failure_reason(err: &BrimdropError) -> (String, bool) {
        match err {
            BrimdropError::TransferDeclined(r) => (normalize_decline_reason(r), false),
            BrimdropError::FileHashMismatch { .. } => (err.to_string(), false),
            _ => (err.to_string(), true),
        }
    }

    fn build_file_received_payload(
        manifest: &FileManifest,
        saved_path_str: &str,
        striped: bool,
    ) -> String {
        let mut map = serde_json::Map::new();
        map.insert("transfer_id".into(), serde_json::json!(manifest.transfer_id));
        map.insert("file_name".into(), serde_json::json!(manifest.file_name));
        map.insert("file_size".into(), serde_json::json!(manifest.file_size));
        map.insert(
            "sha256_hex".into(),
            serde_json::json!(manifest.file_sha256_hex),
        );
        map.insert("saved_path".into(), serde_json::json!(saved_path_str));
        map.insert("verified".into(), serde_json::json!(true));
        if striped {
            map.insert("striped".into(), serde_json::json!(true));
        }
        if let Some(ref rel) = manifest.relative_path {
            map.insert("relative_path".into(), serde_json::json!(rel));
        }
        if let Some(ref bid) = manifest.batch_id {
            map.insert("batch_id".into(), serde_json::json!(bid));
        }
        serde_json::Value::Object(map).to_string()
    }

    /// Accept gate for incoming files: auto-accepts when `trusted_auto_accept` is on (default),
    /// otherwise pushes `IncomingFileOffer` and waits up to 60 s for `respond_to_file_offer`.
    fn make_accept_gate(
        state: Arc<Mutex<EngineState>>,
        counter: Arc<AtomicU64>,
        remote: String,
        seen: Arc<Mutex<Option<(String, String)>>>,
    ) -> FileAcceptGate {
        Box::new(move |manifest: FileManifest| {
            Box::pin(async move {
                if let Ok(mut slot) = seen.lock() {
                    *slot = Some((manifest.transfer_id.clone(), manifest.file_name.clone()));
                }
                let rx = {
                    let mut guard = state
                        .lock()
                        .map_err(|_| "engine mutex poisoned".to_string())?;
                    if guard.trusted_auto_accept.get(&remote).copied().unwrap_or(true) {
                        return Ok(());
                    }
                    let (tx, rx) = tokio::sync::oneshot::channel::<bool>();
                    guard
                        .pending_file_offers
                        .entry(manifest.transfer_id.clone())
                        .or_default()
                        .push(tx);
                    let mut offer_map = serde_json::Map::new();
                    offer_map.insert("transfer_id".into(), serde_json::json!(manifest.transfer_id));
                    offer_map.insert("file_name".into(), serde_json::json!(manifest.file_name));
                    offer_map.insert("file_size".into(), serde_json::json!(manifest.file_size));
                    offer_map.insert(
                        "expires_in_secs".into(),
                        serde_json::json!(FILE_OFFER_TIMEOUT_SECS),
                    );
                    if let Some(ref rel) = manifest.relative_path {
                        offer_map.insert("relative_path".into(), serde_json::json!(rel));
                    }
                    if let Some(ref bid) = manifest.batch_id {
                        offer_map.insert("batch_id".into(), serde_json::json!(bid));
                    }
                    let payload_json = serde_json::Value::Object(offer_map).to_string();
                    Self::push_event_locked(
                        &mut guard,
                        &counter,
                        FfiEventKind::IncomingFileOffer,
                        Some(remote.clone()),
                        None,
                        Some(manifest.file_name.clone()),
                        Some(format!("{} bytes", manifest.file_size)),
                        Some(payload_json),
                    );
                    rx
                };
                let decision =
                    tokio::time::timeout(Duration::from_secs(FILE_OFFER_TIMEOUT_SECS), rx).await;
                if let Ok(mut guard) = state.lock() {
                    if let Some(waiters) = guard.pending_file_offers.get_mut(&manifest.transfer_id) {
                        waiters.retain(|s| !s.is_closed());
                        if waiters.is_empty() {
                            guard.pending_file_offers.remove(&manifest.transfer_id);
                        }
                    }
                }
                match decision {
                    Ok(Ok(true)) => Ok(()),
                    Ok(_) => Err("Declined by recipient".to_string()),
                    Err(_) => Err("No response (timed out)".to_string()),
                }
            })
        })
    }

    /// Seals `frame_for_seq(seq)` and dispatches it on the live connection. Returns
    /// `NotConnected` (without consuming a sequence number) when the peer is offline.
    fn send_control_frame(
        &self,
        device_id: &str,
        scope: Option<ScopeKind>,
        label: &'static str,
        frame_for_seq: impl FnOnce(u64) -> WireFrame,
    ) -> Result<Option<String>, FfiError> {
        let (envelope, conn, route_id) = {
            let mut guard = self.lock_state()?;
            guard.sessions.get_active(device_id)?;
            let route_id = match scope {
                Some(scope) => {
                    let rid = Self::resolve_active_route_id(&guard, device_id)?;
                    guard.routes.check_permission(device_id, &rid, scope)?;
                    Some(rid)
                }
                None => None,
            };
            let conn =
                Self::live_conn_locked(&guard, device_id).ok_or_else(|| not_connected(device_id))?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                frame_for_seq(seq),
            )?;
            (env, conn, route_id)
        };
        self.dispatch_on(device_id, conn, envelope, label)?;
        Ok(route_id)
    }

    /// Dispatches on `conn`; when the connection turns out to be closed, drops it and returns
    /// `NotConnected` instead of a generic transport error.
    fn dispatch_on(
        &self,
        device_id: &str,
        conn: Connection,
        envelope: WireEnvelope,
        label: &'static str,
    ) -> Result<(), FfiError> {
        match self.dispatch_control_envelope(conn.clone(), envelope, label) {
            Ok(()) => Ok(()),
            Err(e) => {
                if conn.close_reason().is_some() {
                    if let Ok(mut guard) = self.state.lock() {
                        Self::drop_peer_connection_locked(
                            &mut guard,
                            &self.next_event_id,
                            device_id,
                            conn.stable_id(),
                        );
                    }
                    Err(not_connected(device_id))
                } else {
                    Err(e)
                }
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn send_notification_impl(
        &self,
        device_id: String,
        notification_id: Option<String>,
        app_name: String,
        title: String,
        body: String,
        is_sensitive_otp: bool,
    ) -> Result<(), FfiError> {
        // Explicit OTP guard: Android blocks sensitive OTP notifications; Brimdrop strictly refuses to forward them.
        enforce_otp_policy(&title, &body, is_sensitive_otp)?;
        let now = now_unix_secs();
        let (a, t, b) = (app_name.clone(), title.clone(), body.clone());
        let route_id = self.send_control_frame(
            &device_id,
            Some(ScopeKind::Notifications),
            "notif",
            move |seq| WireFrame::NotificationEvent {
                id: notification_id.unwrap_or_else(|| format!("notif-{seq}")),
                app_name: a,
                title: t,
                body: b,
                timestamp_unix: now,
                is_sensitive_otp: false,
            },
        )?;
        let mut guard = self.lock_state()?;
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::NotificationSent,
            Some(device_id),
            route_id,
            Some(format!("{app_name}: {title}")),
            Some(body),
            None,
        );
        Ok(())
    }

    /// Makes sure the peer holds our latest clip (manual "Sync now" path).
    fn ensure_clip_pushed(&self, device_id: &str) -> Result<(), FfiError> {
        let (conn, env, sha) = {
            let mut guard = self.lock_state()?;
            let Some(latest) = guard.clipboard_latest.get(device_id) else {
                return Ok(());
            };
            if latest.peer_has {
                return Ok(());
            }
            let sha = latest.sha256_hex.clone();
            let conn =
                Self::live_conn_locked(&guard, device_id).ok_or_else(|| not_connected(device_id))?;
            let Some(env) = Self::clip_sync_envelope_locked(&mut guard, device_id) else {
                return Ok(());
            };
            (conn, env, sha)
        };
        self.dispatch_on(device_id, conn, env, "clipboard")?;
        if let Ok(mut guard) = self.state.lock() {
            if let Some(l) = guard.clipboard_latest.get_mut(device_id) {
                if l.sha256_hex == sha {
                    l.peer_has = true;
                    l.last_synced_at_ms = Some(now_millis_i64());
                }
            }
        }
        Ok(())
    }

    /// Requires a live connection (checked before any expensive prepare work).
    fn require_files_route(&self, device_id: &str) -> Result<(String, Connection), FfiError> {
        let guard = self.lock_state()?;
        guard.sessions.get_active(device_id)?;
        let route_id = Self::resolve_active_route_id(&guard, device_id)?;
        guard
            .routes
            .check_permission(device_id, &route_id, ScopeKind::Files)?;
        let conn = Self::live_conn_locked(&guard, device_id).ok_or_else(|| not_connected(device_id))?;
        Ok((route_id, conn))
    }

    fn send_file_impl(
        &self,
        device_id: String,
        path: PathBuf,
        shared_file: Option<Arc<std::fs::File>>,
        display_name: Option<String>,
    ) -> Result<TransferReceipt, FfiError> {
        let (route_id, conn) = self.require_files_route(&device_id)?;

        let file_len = if let Some(ref f) = shared_file {
            let meta = f.metadata().map_err(|e| FfiError::InvalidInput {
                message: format!("cannot inspect file descriptor: {e}"),
            })?;
            if !meta.is_file() {
                return Err(FfiError::InvalidInput {
                    message: "descriptor is not a seekable regular file; stage a copy instead"
                        .into(),
                });
            }
            meta.len()
        } else {
            let meta = std::fs::metadata(&path).ok();
            if display_name.is_some() && !meta.as_ref().map(|m| m.is_file()).unwrap_or(false) {
                return Err(FfiError::InvalidInput {
                    message: "descriptor is not a seekable regular file; stage a copy instead"
                        .into(),
                });
            }
            meta.map(|m| m.len()).unwrap_or(0)
        };
        let raw_name = display_name.clone().unwrap_or_else(|| {
            path.file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("file")
                .to_string()
        });
        let prep_id = new_prep_id();
        if file_len >= 4 * 1024 * 1024 {
            if let Ok(mut guard) = self.state.lock() {
                let payload_json = serde_json::json!({
                    "transfer_id": prep_id,
                    "prep_id": prep_id,
                    "file_name": raw_name,
                    "direction": "outbound",
                    "phase": "preparing",
                    "bytes_transferred": 0u64,
                    "total_bytes": file_len,
                    "throughput_mbps": 0.0,
                    "eta_secs": 0u64,
                })
                .to_string();
                Self::push_event_locked(
                    &mut guard,
                    &self.next_event_id,
                    FfiEventKind::TransferProgress,
                    Some(device_id.clone()),
                    Some(route_id.clone()),
                    Some(raw_name.clone()),
                    Some("Preparing".into()),
                    Some(payload_json),
                );
            }
        }
        let chunk_size = if file_len >= 4 * 1024 * 1024 {
            LARGE_CHUNK_SIZE
        } else {
            DEFAULT_CHUNK_SIZE
        };
        let prepared = if let Some(file) = shared_file {
            FileSender::prepare_from_file(
                file,
                chunk_size,
                display_name.as_deref().unwrap_or(&raw_name),
                None,
                None,
            )
        } else {
            match display_name.as_deref() {
                Some(name) => FileSender::prepare_with_display_name(&path, chunk_size, name),
                None => FileSender::prepare(&path, chunk_size, None),
            }
        };
        let sender = match prepared {
            Ok(s) => s,
            Err(e) => {
                if let Ok(mut guard) = self.state.lock() {
                    Self::push_transfer_failed_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        Some(route_id.clone()),
                        &prep_id,
                        Some(&prep_id),
                        &raw_name,
                        "outbound",
                        &e.to_string(),
                        false,
                    );
                }
                return Err(e.into());
            }
        };
        let transfer_id = sender.manifest.transfer_id.clone();
        let file_name = sender.manifest.file_name.clone();
        let total_bytes = sender.manifest.file_size;

        let cancel_flag = Arc::new(AtomicBool::new(false));
        let peer_display_name = if let Ok(mut guard) = self.state.lock() {
            guard
                .active_transfer_cancels
                .insert(transfer_id.clone(), Arc::clone(&cancel_flag));
            guard.active_transfer_progress.insert(
                transfer_id.clone(),
                TransferProgressRecord {
                    transfer_id: transfer_id.clone(),
                    device_id: device_id.clone(),
                    file_name: file_name.clone(),
                    bytes_transferred: 0,
                    total_bytes,
                    throughput_mbps: 0.0,
                    eta_secs: 0,
                    cancelled: false,
                },
            );
            guard
                .sessions
                .get(&device_id)
                .map(|s| s.device_name.clone())
                .unwrap_or_else(|| "recipient".into())
        } else {
            "recipient".into()
        };

        let state_w = Arc::clone(&self.state);
        let counter_w = Arc::clone(&self.next_event_id);
        let tid_w = transfer_id.clone();
        let prep_w = prep_id.clone();
        let dev_w = device_id.clone();
        let route_w = route_id.clone();
        let fname_w = file_name.clone();
        let wait_body = format!("Waiting for {peer_display_name} to accept…");
        let waiting_cb: TransferWaitingCallback = Arc::new(move || {
            if let Ok(mut guard) = state_w.lock() {
                let payload_json = serde_json::json!({
                    "transfer_id": tid_w,
                    "prep_id": prep_w,
                    "file_name": fname_w,
                    "direction": "outbound",
                    "phase": "waiting_for_accept",
                    "bytes_transferred": 0u64,
                    "total_bytes": total_bytes,
                    "throughput_mbps": 0.0,
                    "eta_secs": 0u64,
                })
                .to_string();
                Self::push_event_locked(
                    &mut guard,
                    &counter_w,
                    FfiEventKind::TransferProgress,
                    Some(dev_w.clone()),
                    Some(route_w.clone()),
                    Some(fname_w.clone()),
                    Some(wait_body.clone()),
                    Some(payload_json),
                );
            }
        });

        let state_cb = Arc::clone(&self.state);
        let counter_cb = Arc::clone(&self.next_event_id);
        let tid_cb = transfer_id.clone();
        let prep_cb = prep_id.clone();
        let dev_cb = device_id.clone();
        let route_cb = route_id.clone();
        let fname_cb = file_name.clone();
        let last_emit = Arc::new(Mutex::new(Instant::now() - Duration::from_secs(1)));
        let progress_cb: TransferProgressCallback = Arc::new(move |done, total, mbps| {
            let should_emit = if done == 0 || done >= total {
                true
            } else if let Ok(mut ts) = last_emit.lock() {
                if ts.elapsed() >= Duration::from_millis(250) {
                    *ts = Instant::now();
                    true
                } else {
                    false
                }
            } else {
                true
            };
            if !should_emit {
                return;
            }
            let remaining_mb = total.saturating_sub(done) as f64 / 1_000_000.0;
            let eta_secs = if mbps > 0.01 {
                (remaining_mb / mbps).ceil() as u64
            } else {
                0
            };
            if let Ok(mut guard) = state_cb.lock() {
                guard.active_transfer_progress.insert(
                    tid_cb.clone(),
                    TransferProgressRecord {
                        transfer_id: tid_cb.clone(),
                        device_id: dev_cb.clone(),
                        file_name: fname_cb.clone(),
                        bytes_transferred: done,
                        total_bytes: total,
                        throughput_mbps: mbps,
                        eta_secs,
                        cancelled: false,
                    },
                );
                let payload_json = serde_json::json!({
                    "transfer_id": tid_cb,
                    "prep_id": prep_cb,
                    "file_name": fname_cb,
                    "direction": "outbound",
                    "phase": "transferring",
                    "bytes_transferred": done,
                    "total_bytes": total,
                    "throughput_mbps": (mbps * 10.0).round() / 10.0,
                    "eta_secs": eta_secs,
                })
                .to_string();
                Self::push_event_locked(
                    &mut guard,
                    &counter_cb,
                    FfiEventKind::TransferProgress,
                    Some(dev_cb.clone()),
                    Some(route_cb.clone()),
                    Some(fname_cb.clone()),
                    Some(format!("{:.1} MB/s", mbps)),
                    Some(payload_json),
                );
            }
        });

        let send_res = if file_len >= 4 * 1024 * 1024 {
            self.runtime
                .block_on(send_file_striped_over_connection_with_hooks(
                    &conn,
                    &sender,
                    4,
                    None,
                    false,
                    Some(Arc::clone(&cancel_flag)),
                    Some(progress_cb),
                    Some(waiting_cb),
                ))
        } else {
            self.runtime
                .block_on(send_file_over_connection_with_hooks(
                    &conn,
                    &sender,
                    None,
                    false,
                    Some(Arc::clone(&cancel_flag)),
                    Some(progress_cb),
                    Some(waiting_cb),
                ))
        };
        let was_cancelled = cancel_flag.load(Ordering::Relaxed);
        let mut guard = self.lock_state()?;
        guard.active_transfer_cancels.remove(&transfer_id);
        guard.active_transfer_progress.remove(&transfer_id);

        let delivered = match send_res {
            Err(e) => {
                let (reason, resumable) = Self::failure_reason(&e);
                let conn_closed = conn.close_reason().is_some();
                if conn_closed {
                    Self::drop_peer_connection_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        conn.stable_id(),
                    );
                }
                Self::push_transfer_failed_locked(
                    &mut guard,
                    &self.next_event_id,
                    &device_id,
                    Some(route_id.clone()),
                    &transfer_id,
                    Some(&prep_id),
                    &file_name,
                    "outbound",
                    &reason,
                    resumable,
                );
                if conn_closed {
                    return Err(not_connected(&device_id));
                }
                return Err(e.into());
            }
            Ok(outcome) if outcome.completed => {
                let deduplicated = sender.manifest.file_size > 0 && outcome.bytes_sent == 0;
                let payload_json = serde_json::json!({
                    "transfer_id": transfer_id,
                    "prep_id": prep_id,
                    "file_name": file_name,
                    "file_size": sender.manifest.file_size,
                    "bytes_sent": outcome.bytes_sent,
                    "deduplicated": deduplicated,
                    "sha256_hex": sender.manifest.file_sha256_hex,
                    "direction": "outbound",
                })
                .to_string();
                let summary_body = if deduplicated {
                    format!(
                        "Already on peer · 0 B sent (SHA-256 {}...)",
                        &sender.manifest.file_sha256_hex[..12]
                    )
                } else {
                    format!(
                        "{} bytes (SHA-256 {}...)",
                        sender.manifest.file_size,
                        &sender.manifest.file_sha256_hex[..12]
                    )
                };
                Self::push_event_locked(
                    &mut guard,
                    &self.next_event_id,
                    FfiEventKind::FileSent,
                    Some(device_id.clone()),
                    Some(route_id.clone()),
                    Some(file_name.clone()),
                    Some(summary_body),
                    Some(payload_json),
                );
                true
            }
            Ok(_) if was_cancelled => {
                Self::push_event_locked(
                    &mut guard,
                    &self.next_event_id,
                    FfiEventKind::TransferCancelled,
                    Some(device_id.clone()),
                    Some(route_id.clone()),
                    Some(file_name.clone()),
                    Some("Transfer paused — checkpoint retained for instant resume".into()),
                    Some(
                        serde_json::json!({
                            "transfer_id": transfer_id,
                            "prep_id": prep_id,
                            "file_name": file_name,
                            "direction": "outbound",
                        })
                        .to_string(),
                    ),
                );
                false
            }
            Ok(_) => {
                Self::push_transfer_failed_locked(
                    &mut guard,
                    &self.next_event_id,
                    &device_id,
                    Some(route_id.clone()),
                    &transfer_id,
                    Some(&prep_id),
                    &file_name,
                    "outbound",
                    "interrupted",
                    true,
                );
                false
            }
        };
        drop(guard);

        Ok(TransferReceipt {
            transfer_id: sender.manifest.transfer_id,
            file_name: sender.manifest.file_name,
            file_size: sender.manifest.file_size,
            total_chunks: sender.manifest.total_chunks,
            sha256_hex: sender.manifest.file_sha256_hex,
            route_id,
            delivered,
        })
    }

    fn push_batch_preparing(
        &self,
        device_id: &str,
        route_id: &str,
        prep_id: &str,
        label: &str,
    ) {
        if let Ok(mut guard) = self.state.lock() {
            let payload_json = serde_json::json!({
                "transfer_id": prep_id,
                "prep_id": prep_id,
                "file_name": label,
                "direction": "outbound",
                "phase": "preparing",
                "bytes_transferred": 0u64,
                "total_bytes": 0u64,
                "throughput_mbps": 0.0,
                "eta_secs": 0u64,
            })
            .to_string();
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::TransferProgress,
                Some(device_id.to_string()),
                Some(route_id.to_string()),
                Some(label.to_string()),
                Some("Preparing".into()),
                Some(payload_json),
            );
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn send_batch_impl(
        &self,
        device_id: String,
        route_id: String,
        conn: Connection,
        batch: BatchManifest,
        senders: Vec<FileSender>,
        display_label: String,
        prep_id: Option<String>,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let batch_id = batch.batch_id.clone();
        let total_bytes = batch.total_bytes;
        let cancel_flag = Arc::new(AtomicBool::new(false));

        let peer_display_name = if let Ok(mut guard) = self.state.lock() {
            guard
                .active_transfer_cancels
                .insert(batch_id.clone(), Arc::clone(&cancel_flag));
            guard.active_transfer_progress.insert(
                batch_id.clone(),
                TransferProgressRecord {
                    transfer_id: batch_id.clone(),
                    device_id: device_id.clone(),
                    file_name: display_label.clone(),
                    bytes_transferred: 0,
                    total_bytes,
                    throughput_mbps: 0.0,
                    eta_secs: 0,
                    cancelled: false,
                },
            );
            guard
                .sessions
                .get(&device_id)
                .map(|s| s.device_name.clone())
                .unwrap_or_else(|| "recipient".into())
        } else {
            "recipient".into()
        };

        let state_w = Arc::clone(&self.state);
        let counter_w = Arc::clone(&self.next_event_id);
        let bid_w = batch_id.clone();
        let prep_w = prep_id.clone();
        let dev_w = device_id.clone();
        let route_w = route_id.clone();
        let label_w = display_label.clone();
        let wait_body = format!("Waiting for {peer_display_name} to accept…");
        let waiting_cb: TransferWaitingCallback = Arc::new(move || {
            if let Ok(mut guard) = state_w.lock() {
                let payload_json = serde_json::json!({
                    "transfer_id": bid_w,
                    "batch_id": bid_w,
                    "prep_id": prep_w,
                    "file_name": label_w,
                    "direction": "outbound",
                    "phase": "waiting_for_accept",
                    "bytes_transferred": 0u64,
                    "total_bytes": total_bytes,
                    "throughput_mbps": 0.0,
                    "eta_secs": 0u64,
                })
                .to_string();
                Self::push_event_locked(
                    &mut guard,
                    &counter_w,
                    FfiEventKind::TransferProgress,
                    Some(dev_w.clone()),
                    Some(route_w.clone()),
                    Some(label_w.clone()),
                    Some(wait_body.clone()),
                    Some(payload_json),
                );
            }
        });

        let state_cb = Arc::clone(&self.state);
        let counter_cb = Arc::clone(&self.next_event_id);
        let bid_cb = batch_id.clone();
        let prep_cb = prep_id.clone();
        let dev_cb = device_id.clone();
        let route_cb = route_id.clone();
        let label_cb = display_label.clone();
        let progress_cb: TransferProgressCallback = Arc::new(move |done, total, mbps| {
            let remaining_mb = total.saturating_sub(done) as f64 / 1_000_000.0;
            let eta_secs = if mbps > 0.01 {
                (remaining_mb / mbps).ceil() as u64
            } else {
                0
            };
            if let Ok(mut guard) = state_cb.lock() {
                guard.active_transfer_progress.insert(
                    bid_cb.clone(),
                    TransferProgressRecord {
                        transfer_id: bid_cb.clone(),
                        device_id: dev_cb.clone(),
                        file_name: label_cb.clone(),
                        bytes_transferred: done,
                        total_bytes: total,
                        throughput_mbps: mbps,
                        eta_secs,
                        cancelled: false,
                    },
                );
                let payload_json = serde_json::json!({
                    "transfer_id": bid_cb,
                    "batch_id": bid_cb,
                    "prep_id": prep_cb,
                    "file_name": label_cb,
                    "direction": "outbound",
                    "phase": "transferring",
                    "bytes_transferred": done,
                    "total_bytes": total,
                    "throughput_mbps": (mbps * 10.0).round() / 10.0,
                    "eta_secs": eta_secs,
                })
                .to_string();
                Self::push_event_locked(
                    &mut guard,
                    &counter_cb,
                    FfiEventKind::TransferProgress,
                    Some(dev_cb.clone()),
                    Some(route_cb.clone()),
                    Some(label_cb.clone()),
                    Some(format!("{:.1} MB/s", mbps)),
                    Some(payload_json),
                );
            }
        });

        let batch_res = self.runtime.block_on(send_batch_over_connection_with_controls(
            &conn,
            &batch,
            &senders,
            6,
            Some(Arc::clone(&cancel_flag)),
            Some(progress_cb),
            Some(waiting_cb),
        ));

        let was_cancelled = cancel_flag.load(Ordering::Relaxed);
        let mut guard = self.lock_state()?;
        guard.active_transfer_cancels.remove(&batch_id);
        guard.active_transfer_progress.remove(&batch_id);

        let summary = match batch_res {
            Ok(s) => s,
            Err(e) => {
                let (reason, resumable) = Self::failure_reason(&e);
                let conn_closed = conn.close_reason().is_some();
                if conn_closed {
                    Self::drop_peer_connection_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        conn.stable_id(),
                    );
                }
                Self::push_transfer_failed_locked(
                    &mut guard,
                    &self.next_event_id,
                    &device_id,
                    Some(route_id.clone()),
                    &batch_id,
                    prep_id.as_deref(),
                    &display_label,
                    "outbound",
                    &reason,
                    resumable,
                );
                if conn_closed {
                    return Err(not_connected(&device_id));
                }
                return Err(e.into());
            }
        };

        if was_cancelled && summary.files_completed < batch.total_files {
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::TransferCancelled,
                Some(device_id),
                Some(route_id.clone()),
                Some(display_label),
                Some("Batch transfer cancelled".into()),
                Some(
                    serde_json::json!({
                        "transfer_id": batch_id,
                        "batch_id": batch_id,
                        "prep_id": prep_id,
                        "direction": "outbound",
                    })
                    .to_string(),
                ),
            );
        } else {
            let payload_json = serde_json::json!({
                "transfer_id": batch.batch_id,
                "batch_id": batch.batch_id,
                "prep_id": prep_id,
                "file_name": display_label,
                "total_files": batch.total_files,
                "delivered_files": summary.files_completed,
                "corrupt_files": summary.corrupt_files,
                "total_bytes": batch.total_bytes,
                "direction": "outbound",
            })
            .to_string();
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::BatchCompleted,
                Some(device_id),
                Some(route_id.clone()),
                Some(display_label),
                Some(format!(
                    "{}/{} files, {} bytes",
                    summary.files_completed, batch.total_files, batch.total_bytes
                )),
                Some(payload_json),
            );
        }
        drop(guard);

        Ok(BatchTransferReceipt {
            batch_id: batch.batch_id,
            total_files: batch.total_files,
            total_bytes: batch.total_bytes,
            delivered_files: summary.files_completed,
            corrupt_files: summary.corrupt_files,
            route_id,
        })
    }

    fn handle_incoming_connection(
        rt: tokio::runtime::Handle,
        conn: Connection,
        state: Arc<Mutex<EngineState>>,
        counter: Arc<AtomicU64>,
    ) {
        let spawn_handle = rt.clone();
        rt.spawn(async move {
            let remote_id = conn.remote_id().to_string();
            let striped_workers: Arc<
                Mutex<HashMap<String, tokio::sync::mpsc::Sender<iroh::endpoint::RecvStream>>>,
            > = Arc::new(Mutex::new(HashMap::new()));
            loop {
                let (mut send, mut recv) = match conn.accept_bi().await {
                    Ok(pair) => pair,
                    Err(_) => break,
                };
                let conn_clone = conn.clone();
                let state_clone = Arc::clone(&state);
                let counter_clone = Arc::clone(&counter);
                let remote_clone = remote_id.clone();
                let workers_map = Arc::clone(&striped_workers);

                // Spawn each stream independently so bulk file receives never HoL-block control streams.
                spawn_handle.spawn(async move {
                    let mut first = [0u8; 1];
                    if recv.read_exact(&mut first).await.is_err() {
                        return;
                    }

                    // Route striped worker streams (0x07) to their active striped receiver task.
                    if first[0] == WIRE_TAG_STRIPED_WORKER {
                        if let Ok(tid) = read_striped_worker_transfer_id(&mut recv).await {
                            let tx_opt = workers_map.lock().ok().and_then(|m| m.get(&tid).cloned());
                            if let Some(tx) = tx_opt {
                                let _ = tx.send(recv).await;
                            }
                        }
                        return;
                    }

                    // Demux multi-stream striped file transfers (0x06) with parallel SHA-256 verification.
                    if first[0] == WIRE_TAG_STRIPED_OFFER {
                        let perm_check = {
                            let guard = match state_clone.lock() {
                                Ok(g) => g,
                                Err(_) => return,
                            };
                            if guard.sessions.get_active(&remote_clone).is_err() {
                                Err("Device is not paired")
                            } else if let Ok(rid) = Self::resolve_active_route_id(&guard, &remote_clone) {
                                if guard
                                    .routes
                                    .check_permission(&remote_clone, &rid, ScopeKind::Files)
                                    .is_err()
                                {
                                    Err("File transfers disabled on this route")
                                } else {
                                    Ok((
                                        guard.data_dir.join("Received"),
                                        guard.data_dir.join("Checkpoints"),
                                    ))
                                }
                            } else {
                                Ok((
                                    guard.data_dir.join("Received"),
                                    guard.data_dir.join("Checkpoints"),
                                ))
                            }
                        };
                        let dirs = match perm_check {
                            Ok(d) => d,
                            Err(reason) => {
                                let _ = write_decline(&mut send, reason).await;
                                return;
                            }
                        };

                        let Ok((stripe_count, manifest)) =
                            read_striped_offer_header(&mut recv).await
                        else {
                            return;
                        };
                        let gate = Self::make_accept_gate(
                            Arc::clone(&state_clone),
                            Arc::clone(&counter_clone),
                            remote_clone.clone(),
                            Arc::new(Mutex::new(None)),
                        );
                        if let Err(reason) = gate(manifest.clone()).await {
                            let _ = write_decline(&mut send, &reason).await;
                            if let Ok(mut guard) = state_clone.lock() {
                                Self::push_transfer_failed_locked(
                                    &mut guard,
                                    &counter_clone,
                                    &remote_clone,
                                    None,
                                    &manifest.transfer_id,
                                    None,
                                    &manifest.file_name,
                                    "inbound",
                                    &reason,
                                    false,
                                );
                            }
                            return;
                        }
                        let tid = manifest.transfer_id.clone();
                        let tid_name = manifest.file_name.clone();
                        let (w_tx, w_rx) = tokio::sync::mpsc::channel(stripe_count.max(1));
                        if let Ok(mut map) = workers_map.lock() {
                            map.insert(tid.clone(), w_tx);
                        }

                        let state_recv_cb = Arc::clone(&state_clone);
                        let counter_recv_cb = Arc::clone(&counter_clone);
                        let remote_recv_cb = remote_clone.clone();
                        let recv_cb: TransferRecvProgressCallback =
                            Arc::new(move |t_id, f_name, done, total, mbps| {
                                let remaining_mb =
                                    total.saturating_sub(done) as f64 / 1_000_000.0;
                                let eta_secs = if mbps > 0.01 {
                                    (remaining_mb / mbps).ceil() as u64
                                } else {
                                    0
                                };
                                if let Ok(mut guard) = state_recv_cb.lock() {
                                    guard.active_transfer_progress.insert(
                                        t_id.to_string(),
                                        TransferProgressRecord {
                                            transfer_id: t_id.to_string(),
                                            device_id: remote_recv_cb.clone(),
                                            file_name: f_name.to_string(),
                                            bytes_transferred: done,
                                            total_bytes: total,
                                            throughput_mbps: mbps,
                                            eta_secs,
                                            cancelled: false,
                                        },
                                    );
                                    let payload_json = serde_json::json!({
                                        "transfer_id": t_id,
                                        "file_name": f_name,
                                        "direction": "inbound",
                                        "phase": "transferring",
                                        "bytes_transferred": done,
                                        "total_bytes": total,
                                        "throughput_mbps": (mbps * 10.0).round() / 10.0,
                                        "eta_secs": eta_secs,
                                    })
                                    .to_string();
                                    Self::push_event_locked(
                                        &mut guard,
                                        &counter_recv_cb,
                                        FfiEventKind::TransferProgress,
                                        Some(remote_recv_cb.clone()),
                                        None,
                                        Some(f_name.to_string()),
                                        Some(format!("{:.1} MB/s", mbps)),
                                        Some(payload_json),
                                    );
                                }
                            });

                        let res = recv_file_striped_with_workers_and_progress(
                            send,
                            recv,
                            stripe_count,
                            manifest,
                            w_rx,
                            &dirs.0,
                            &dirs.1,
                            Some(recv_cb),
                        )
                        .await;
                        if let Ok(mut map) = workers_map.lock() {
                            map.remove(&tid);
                        }
                        if let Ok(mut guard) = state_clone.lock() {
                            guard.active_transfer_progress.remove(&tid);
                        }

                        match res {
                            Ok(outcome) if outcome.completed => {
                                let saved_path_str = outcome
                                    .final_path
                                    .as_ref()
                                    .map(|p| p.to_string_lossy().into_owned())
                                    .unwrap_or_default();
                                let payload_json = Self::build_file_received_payload(
                                    &outcome.manifest,
                                    &saved_path_str,
                                    true,
                                );
                                if let Ok(mut guard) = state_clone.lock() {
                                    Self::push_event_locked(
                                        &mut guard,
                                        &counter_clone,
                                        FfiEventKind::FileReceived,
                                        Some(remote_clone),
                                        None,
                                        Some(outcome.manifest.file_name),
                                        Some(saved_path_str),
                                        Some(payload_json),
                                    );
                                }
                            }
                            Ok(outcome) => {
                                if let Ok(mut guard) = state_clone.lock() {
                                    Self::push_transfer_failed_locked(
                                        &mut guard,
                                        &counter_clone,
                                        &remote_clone,
                                        None,
                                        &outcome.manifest.transfer_id,
                                        None,
                                        &outcome.manifest.file_name,
                                        "inbound",
                                        "interrupted",
                                        true,
                                    );
                                }
                            }
                            Err(e) => {
                                tracing::warn!(remote = %remote_clone, error = %e, "incoming striped file receive failed");
                                let (reason, resumable) = Self::failure_reason(&e);
                                if let Ok(mut guard) = state_clone.lock() {
                                    Self::push_transfer_failed_locked(
                                        &mut guard,
                                        &counter_clone,
                                        &remote_clone,
                                        None,
                                        &tid,
                                        None,
                                        &tid_name,
                                        "inbound",
                                        &reason,
                                        resumable,
                                    );
                                }
                            }
                        }
                        return;
                    }

                    // Demux single-stream binary file transfer streams (0x01) from WireEnvelopes (0x00).
                    if first[0] == WIRE_TAG_OFFER {
                        let perm_check = {
                            let guard = match state_clone.lock() {
                                Ok(g) => g,
                                Err(_) => return,
                            };
                            if guard.sessions.get_active(&remote_clone).is_err() {
                                Err("Device is not paired")
                            } else if let Ok(rid) = Self::resolve_active_route_id(&guard, &remote_clone) {
                                if guard
                                    .routes
                                    .check_permission(&remote_clone, &rid, ScopeKind::Files)
                                    .is_err()
                                {
                                    Err("File transfers disabled on this route")
                                } else {
                                    Ok((
                                        guard.data_dir.join("Received"),
                                        guard.data_dir.join("Checkpoints"),
                                    ))
                                }
                            } else {
                                Ok((
                                    guard.data_dir.join("Received"),
                                    guard.data_dir.join("Checkpoints"),
                                ))
                            }
                        };
                        let dirs = match perm_check {
                            Ok(d) => d,
                            Err(reason) => {
                                let _ = write_decline(&mut send, reason).await;
                                return;
                            }
                        };

                        let state_recv_cb = Arc::clone(&state_clone);
                        let counter_recv_cb = Arc::clone(&counter_clone);
                        let remote_recv_cb = remote_clone.clone();
                        let last_tid = Arc::new(Mutex::new(None::<String>));
                        let last_tid_cb = Arc::clone(&last_tid);
                        let recv_cb: TransferRecvProgressCallback =
                            Arc::new(move |t_id, f_name, done, total, mbps| {
                                if let Ok(mut slot) = last_tid_cb.lock() {
                                    *slot = Some(t_id.to_string());
                                }
                                let remaining_mb =
                                    total.saturating_sub(done) as f64 / 1_000_000.0;
                                let eta_secs = if mbps > 0.01 {
                                    (remaining_mb / mbps).ceil() as u64
                                } else {
                                    0
                                };
                                if let Ok(mut guard) = state_recv_cb.lock() {
                                    guard.active_transfer_progress.insert(
                                        t_id.to_string(),
                                        TransferProgressRecord {
                                            transfer_id: t_id.to_string(),
                                            device_id: remote_recv_cb.clone(),
                                            file_name: f_name.to_string(),
                                            bytes_transferred: done,
                                            total_bytes: total,
                                            throughput_mbps: mbps,
                                            eta_secs,
                                            cancelled: false,
                                        },
                                    );
                                    let payload_json = serde_json::json!({
                                        "transfer_id": t_id,
                                        "file_name": f_name,
                                        "direction": "inbound",
                                        "phase": "transferring",
                                        "bytes_transferred": done,
                                        "total_bytes": total,
                                        "throughput_mbps": (mbps * 10.0).round() / 10.0,
                                        "eta_secs": eta_secs,
                                    })
                                    .to_string();
                                    Self::push_event_locked(
                                        &mut guard,
                                        &counter_recv_cb,
                                        FfiEventKind::TransferProgress,
                                        Some(remote_recv_cb.clone()),
                                        None,
                                        Some(f_name.to_string()),
                                        Some(format!("{:.1} MB/s", mbps)),
                                        Some(payload_json),
                                    );
                                }
                            });

                        let seen = Arc::new(Mutex::new(None::<(String, String)>));
                        let gate = Self::make_accept_gate(
                            Arc::clone(&state_clone),
                            Arc::clone(&counter_clone),
                            remote_clone.clone(),
                            Arc::clone(&seen),
                        );
                        let single_res = recv_file_on_stream_after_tag_with_gate(
                            send,
                            recv,
                            &dirs.0,
                            &dirs.1,
                            Some(recv_cb),
                            Some(gate),
                        )
                        .await;
                        if let (Ok(slot), Ok(mut guard)) = (last_tid.lock(), state_clone.lock()) {
                            if let Some(ref tid_done) = *slot {
                                guard.active_transfer_progress.remove(tid_done);
                            }
                        }
                        match single_res {
                            Ok(outcome) if outcome.completed => {
                                let saved_path_str = outcome
                                    .final_path
                                    .as_ref()
                                    .map(|p| p.to_string_lossy().into_owned())
                                    .unwrap_or_default();
                                let payload_json = Self::build_file_received_payload(
                                    &outcome.manifest,
                                    &saved_path_str,
                                    false,
                                );
                                if let Ok(mut guard) = state_clone.lock() {
                                    Self::push_event_locked(
                                        &mut guard,
                                        &counter_clone,
                                        FfiEventKind::FileReceived,
                                        Some(remote_clone),
                                        None,
                                        Some(outcome.manifest.file_name),
                                        Some(saved_path_str),
                                        Some(payload_json),
                                    );
                                }
                            }
                            Ok(outcome) => {
                                if let Ok(mut guard) = state_clone.lock() {
                                    Self::push_transfer_failed_locked(
                                        &mut guard,
                                        &counter_clone,
                                        &remote_clone,
                                        None,
                                        &outcome.manifest.transfer_id,
                                        None,
                                        &outcome.manifest.file_name,
                                        "inbound",
                                        "interrupted",
                                        true,
                                    );
                                }
                            }
                            Err(e) => {
                                tracing::warn!(remote = %remote_clone, error = %e, "incoming file receive failed");
                                let seen_offer = seen.lock().ok().and_then(|s| s.clone());
                                if let Some((tid, name)) = seen_offer {
                                    let (reason, resumable) = Self::failure_reason(&e);
                                    if let Ok(mut guard) = state_clone.lock() {
                                        Self::push_transfer_failed_locked(
                                            &mut guard,
                                            &counter_clone,
                                            &remote_clone,
                                            None,
                                            &tid,
                                            None,
                                            &name,
                                            "inbound",
                                            &reason,
                                            resumable,
                                        );
                                    }
                                }
                            }
                        }
                        return;
                    }

                    if first[0] != 0x00 {
                        return;
                    }

                    let env = match read_envelope_after_first_byte(first[0], &mut recv).await {
                        Ok(e) => e,
                        Err(_) => return,
                    };

                    let response = {
                        let mut guard = match state_clone.lock() {
                            Ok(g) => g,
                            Err(_) => return,
                        };
                        let now = now_unix_secs();
                        match &env.frame {
                            WireFrame::PairRequest {
                                token,
                                device_name,
                                role,
                                lan_addrs,
                                tailscale_url,
                            } => match guard.pairing.redeem(token, &remote_clone, now) {
                                Ok(rec) => match guard.sessions.create_session(
                                    remote_clone.clone(),
                                    device_name.clone(),
                                    *role,
                                    rec.default_permissions,
                                    None,
                                    now,
                                ) {
                                    Ok(sess) => {
                                        let routes = guard
                                            .routes
                                            .register_device_routes(
                                                &sess.device_id,
                                                lan_addrs,
                                                tailscale_url.as_deref(),
                                                None,
                                                rec.default_permissions,
                                            )
                                            .unwrap_or_default();
                                        guard
                                            .peer_connections
                                            .insert(sess.device_id.clone(), conn_clone.clone());
                                        guard.connection_state = FfiConnectionState::Connected;
                                        guard.active_device_id = Some(sess.device_id.clone());
                                        if let Some(first_route) = routes.first() {
                                            guard.active_route_id =
                                                Some(first_route.route_id.clone());
                                            guard.active_route_kind = Some(first_route.kind.into());
                                        }
                                        let active_rid = guard.active_route_id.clone();
                                        let _ = Self::on_peer_established_locked(
                                            &mut guard,
                                            &counter_clone,
                                            &sess.device_id,
                                            active_rid.clone(),
                                        );
                                        Self::push_event_locked(
                                            &mut guard,
                                            &counter_clone,
                                            FfiEventKind::DevicePaired,
                                            Some(sess.device_id.clone()),
                                            active_rid,
                                            Some(device_name.clone()),
                                            Some("Paired over iroh QUIC".into()),
                                            None,
                                        );
                                        let local_id = guard.local_node_id.clone();
                                        let bound = Self::local_endpoint_hints_locked(&guard);
                                        WireEnvelope::unauthenticated(
                                            local_id,
                                            1,
                                            now,
                                            WireFrame::PairAccept {
                                                accepted: true,
                                                device_id: sess.device_id,
                                                session_token: Some(sess.session_token),
                                                error: None,
                                                lan_addrs: bound,
                                                tailscale_url: None,
                                            },
                                        )
                                        .ok()
                                    }
                                    Err(e) => {
                                        let local_id = guard.local_node_id.clone();
                                        WireEnvelope::unauthenticated(
                                            local_id,
                                            1,
                                            now,
                                            WireFrame::PairAccept {
                                                accepted: false,
                                                device_id: remote_clone.clone(),
                                                session_token: None,
                                                error: Some(e.to_string()),
                                                lan_addrs: vec![],
                                                tailscale_url: None,
                                            },
                                        )
                                        .ok()
                                    }
                                },
                                Err(e) => {
                                    let local_id = guard.local_node_id.clone();
                                    WireEnvelope::unauthenticated(
                                        local_id,
                                        1,
                                        now,
                                        WireFrame::PairAccept {
                                            accepted: false,
                                            device_id: remote_clone.clone(),
                                            session_token: None,
                                            error: Some(e.to_string()),
                                            lan_addrs: vec![],
                                            tailscale_url: None,
                                        },
                                    )
                                    .ok()
                                }
                            },
                            WireFrame::SessionAuth { session_token, .. } => {
                                let local_id = guard.local_node_id.clone();
                                let auth_ok = guard
                                    .sessions
                                    .verify_session_auth(&remote_clone, session_token)
                                    .is_ok()
                                    && env.verify_mac(session_token).is_ok()
                                    && guard
                                        .sessions
                                        .validate_incoming_packet(
                                            &remote_clone,
                                            env.seq,
                                            env.nonce,
                                            env.timestamp_unix,
                                            now,
                                        )
                                        .is_ok();
                                if auth_ok {
                                    guard
                                        .peer_connections
                                        .insert(remote_clone.clone(), conn_clone.clone());
                                    guard.connection_state = FfiConnectionState::Connected;
                                    guard.active_device_id = Some(remote_clone.clone());
                                    if let Some(first_route) =
                                        guard.routes.list_routes(&remote_clone).first()
                                    {
                                        guard.active_route_id = Some(first_route.route_id.clone());
                                        guard.active_route_kind = Some(first_route.kind.into());
                                    }
                                    let active_rid = guard.active_route_id.clone();
                                    if let Some((clip_env, clip_sha)) = Self::on_peer_established_locked(
                                        &mut guard,
                                        &counter_clone,
                                        &remote_clone,
                                        active_rid,
                                    ) {
                                        tokio::spawn(Self::push_clip_task(
                                            conn_clone.clone(),
                                            clip_env,
                                            Arc::clone(&state_clone),
                                            remote_clone.clone(),
                                            clip_sha,
                                        ));
                                    }
                                    WireEnvelope::seal(
                                        local_id,
                                        session_token,
                                        env.seq,
                                        now,
                                        WireFrame::SessionAuthAck {
                                            ok: true,
                                            reason: None,
                                        },
                                    )
                                    .ok()
                                } else {
                                    WireEnvelope::unauthenticated(
                                        local_id,
                                        env.seq,
                                        now,
                                        WireFrame::SessionAuthAck {
                                            ok: false,
                                            reason: Some(
                                                "session authentication or replay check failed"
                                                    .into(),
                                            ),
                                        },
                                    )
                                    .ok()
                                }
                            }
                            _ => {
                                // Verify session token MAC + replay window for all non-pairing frames!
                                let token_opt = guard
                                    .sessions
                                    .get_active(&remote_clone)
                                    .ok()
                                    .map(|s| s.session_token.clone());
                                if let Some(session_token) = token_opt {
                                    if env.verify_mac(&session_token).is_ok()
                                        && guard
                                            .sessions
                                            .validate_incoming_packet(
                                                &remote_clone,
                                                env.seq,
                                                env.nonce,
                                                env.timestamp_unix,
                                                now,
                                            )
                                            .is_ok()
                                    {
                                        guard
                                            .peer_connections
                                            .insert(remote_clone.clone(), conn_clone.clone());
                                        match &env.frame {
                                            WireFrame::NotificationEvent {
                                                id,
                                                app_name,
                                                title,
                                                body,
                                                is_sensitive_otp,
                                                ..
                                            } => {
                                                if enforce_otp_policy(
                                                    title,
                                                    body,
                                                    *is_sensitive_otp,
                                                )
                                                .is_ok()
                                                {
                                                    Self::push_event_locked(
                                                        &mut guard,
                                                        &counter_clone,
                                                        FfiEventKind::NotificationReceived,
                                                        Some(remote_clone.clone()),
                                                        None,
                                                        Some(format!("{app_name}: {title}")),
                                                        Some(body.clone()),
                                                        Some(
                                                            serde_json::json!({
                                                                "notification_id": id,
                                                                "app_name": app_name,
                                                            })
                                                            .to_string(),
                                                        ),
                                                    );
                                                }
                                                None
                                            }
                                            WireFrame::ClipboardEvent {
                                                id,
                                                mime_type,
                                                text,
                                                payload_b64,
                                                timestamp_unix,
                                                ..
                                            } => {
                                                // Legacy peers: map seconds to ms, origin = sender.
                                                let ts_ms = (*timestamp_unix as i64).saturating_mul(1000);
                                                if let Some((clip_env, clip_sha)) =
                                                    Self::apply_incoming_clip_locked(
                                                        &mut guard,
                                                        &counter_clone,
                                                        &remote_clone,
                                                        id,
                                                        mime_type,
                                                        text,
                                                        payload_b64,
                                                        ts_ms,
                                                        &remote_clone,
                                                    )
                                                {
                                                    tokio::spawn(Self::push_clip_task(
                                                        conn_clone.clone(),
                                                        clip_env,
                                                        Arc::clone(&state_clone),
                                                        remote_clone.clone(),
                                                        clip_sha,
                                                    ));
                                                }
                                                None
                                            }
                                            WireFrame::ClipboardSync {
                                                id,
                                                mime_type,
                                                text,
                                                payload_b64,
                                                updated_at_ms,
                                                origin_device_id,
                                                ..
                                            } => {
                                                let text_ok = text
                                                    .as_ref()
                                                    .map(|t| t.len() <= MAX_CLIPBOARD_TEXT_BYTES)
                                                    .unwrap_or(true);
                                                let bin_ok = payload_b64
                                                    .as_ref()
                                                    .map(|b| b.len() <= MAX_CLIPBOARD_IMAGE_BYTES * 4 / 3 + 16)
                                                    .unwrap_or(true);
                                                if text_ok && bin_ok && (text.is_some() || payload_b64.is_some()) {
                                                    if let Some((clip_env, clip_sha)) =
                                                        Self::apply_incoming_clip_locked(
                                                            &mut guard,
                                                            &counter_clone,
                                                            &remote_clone,
                                                            id,
                                                            mime_type,
                                                            text,
                                                            payload_b64,
                                                            *updated_at_ms,
                                                            origin_device_id,
                                                        )
                                                    {
                                                        tokio::spawn(Self::push_clip_task(
                                                            conn_clone.clone(),
                                                            clip_env,
                                                            Arc::clone(&state_clone),
                                                            remote_clone.clone(),
                                                            clip_sha,
                                                        ));
                                                    }
                                                }
                                                None
                                            }
                                            WireFrame::RingState { ringing, reason } => {
                                                let reason: String = reason.chars().take(64).collect();
                                                let payload_json = serde_json::json!({
                                                    "ringing": ringing,
                                                    "reason": reason,
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::RingStateChanged,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(if *ringing {
                                                        "Ringing".into()
                                                    } else {
                                                        "Stopped ringing".into()
                                                    }),
                                                    Some(reason),
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::NotificationReply {
                                                notification_id,
                                                reply_text,
                                            } => {
                                                let payload_json = serde_json::json!({
                                                    "notification_id": notification_id,
                                                    "reply_text": reply_text,
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::NotificationReplyReceived,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(notification_id.clone()),
                                                    Some(reply_text.clone()),
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::NotificationDismiss { notification_id } => {
                                                let payload_json = serde_json::json!({
                                                    "notification_id": notification_id,
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::NotificationDismissed,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(notification_id.clone()),
                                                    None,
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::DeviceTelemetry {
                                                battery_percent,
                                                is_charging,
                                                network_type,
                                                free_storage_mb,
                                                updated_at_unix,
                                            } => {
                                                let rec = DeviceTelemetryRecord {
                                                    battery_percent: (*battery_percent).min(100),
                                                    is_charging: *is_charging,
                                                    network_type: network_type.clone(),
                                                    free_storage_mb: *free_storage_mb,
                                                    updated_at_unix: *updated_at_unix,
                                                };
                                                guard
                                                    .telemetry
                                                    .insert(remote_clone.clone(), rec.clone());
                                                let payload_json = serde_json::json!({
                                                    "battery_percent": rec.battery_percent,
                                                    "is_charging": rec.is_charging,
                                                    "network_type": rec.network_type,
                                                    "free_storage_mb": rec.free_storage_mb,
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::TelemetryUpdated,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(format!(
                                                        "{}%{}",
                                                        rec.battery_percent,
                                                        if rec.is_charging { " ⚡" } else { "" }
                                                    )),
                                                    Some(rec.network_type),
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::RingPhone {
                                                duration_secs,
                                                stop,
                                            } => {
                                                let payload_json = serde_json::json!({
                                                    "duration_secs": duration_secs,
                                                    "stop": stop,
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::RingPhoneRequested,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(if *stop {
                                                        "Stop Ringing".into()
                                                    } else {
                                                        "Find My Phone".into()
                                                    }),
                                                    Some(format!("{duration_secs}s")),
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::OpenUrl { url } => {
                                                if let Ok(safe_url) = validate_open_url(url) {
                                                    Self::push_event_locked(
                                                        &mut guard,
                                                        &counter_clone,
                                                        FfiEventKind::OpenUrlRequested,
                                                        Some(remote_clone.clone()),
                                                        None,
                                                        Some("Open URL".into()),
                                                        Some(safe_url.clone()),
                                                        Some(
                                                            serde_json::json!({ "url": safe_url })
                                                                .to_string(),
                                                        ),
                                                    );
                                                }
                                                None
                                            }
                                            WireFrame::MediaControl { action } => {
                                                let payload_json = serde_json::json!({
                                                    "action": action.as_str(),
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::MediaControlRequested,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(action.as_str().into()),
                                                    None,
                                                    Some(payload_json),
                                                );
                                                None
                                            }
                                            WireFrame::RecentMediaPublish { items } => {
                                                if validate_recent_media(items).is_ok() {
                                                    let count = items.len();
                                                    let converted: Vec<RecentMediaRecord> = items
                                                        .iter()
                                                        .cloned()
                                                        .map(RecentMediaRecord::from)
                                                        .collect();
                                                    guard
                                                        .recent_media
                                                        .insert(remote_clone.clone(), converted);
                                                    Self::push_event_locked(
                                                        &mut guard,
                                                        &counter_clone,
                                                        FfiEventKind::RecentMediaUpdated,
                                                        Some(remote_clone.clone()),
                                                        None,
                                                        Some(format!("{count} recent photos")),
                                                        None,
                                                        Some(
                                                            serde_json::json!({ "count": count })
                                                                .to_string(),
                                                        ),
                                                    );
                                                }
                                                None
                                            }
                                            WireFrame::MediaPullRequest { media_id } => {
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::MediaPullRequested,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some(media_id.clone()),
                                                    None,
                                                    Some(
                                                        serde_json::json!({ "media_id": media_id })
                                                            .to_string(),
                                                    ),
                                                );
                                                None
                                            }
                                            WireFrame::RouteAdvertise {
                                                lan_addrs,
                                                tailscale_url,
                                                relay_url,
                                            } => {
                                                let perms = guard
                                                    .sessions
                                                    .get(&remote_clone)
                                                    .map(|s| s.default_permissions)
                                                    .unwrap_or_default();
                                                let _ = guard.routes.learn_addresses(
                                                    &remote_clone,
                                                    lan_addrs,
                                                    tailscale_url.as_deref(),
                                                    relay_url.as_deref(),
                                                    perms,
                                                );
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::RouteUpdated,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some("Learned peer routes".into()),
                                                    None,
                                                    None,
                                                );
                                                None
                                            }
                                            WireFrame::Ping {
                                                sent_at_millis,
                                                nonce,
                                            } => {
                                                let local_id = guard.local_node_id.clone();
                                                WireEnvelope::seal(
                                                    local_id,
                                                    &session_token,
                                                    env.seq,
                                                    now,
                                                    WireFrame::Pong {
                                                        echoed_sent_at_millis: *sent_at_millis,
                                                        echoed_nonce: *nonce,
                                                        responder_millis:
                                                            brimdrop_core::pairing::now_unix_millis(),
                                                    },
                                                )
                                                .ok()
                                            }
                                            _ => None,
                                        }
                                    } else {
                                        None
                                    }
                                } else {
                                    None
                                }
                            }
                        }
                    };

                    if let Some(reply) = response {
                        let _ = send.set_priority(CONTROL_STREAM_PRIORITY);
                        let _ = write_envelope(&mut send, &reply).await;
                        let _ = send.finish();
                    }
                });
            }
            // The connection is gone (peer closed, idle timeout, or network loss): drop it from
            // `peer_connections` (only if it is still the registered one) and tell the UI.
            let stable = conn.stable_id();
            if let Ok(mut guard) = state.lock() {
                let devices: Vec<String> = guard
                    .peer_connections
                    .iter()
                    .filter(|(_, c)| c.stable_id() == stable)
                    .map(|(k, _)| k.clone())
                    .collect();
                for dev in devices {
                    Self::drop_peer_connection_locked(&mut guard, &counter, &dev, stable);
                }
            }
        });
    }
}

#[uniffi::export]
impl BrimdropEngine {
    #[uniffi::constructor]
    pub fn new(
        data_dir: String,
        device_name: String,
        role: FfiDeviceRole,
    ) -> Result<Arc<Self>, FfiError> {
        if data_dir.trim().is_empty() {
            return Err(FfiError::InvalidInput {
                message: "data_dir must not be empty".into(),
            });
        }
        let dir = PathBuf::from(&data_dir);
        std::fs::create_dir_all(&dir).map_err(|e| FfiError::StorageError {
            message: format!("failed to create data_dir: {e}"),
        })?;

        let secret = load_or_generate_secret_key(&dir)?;
        let local_node_id = secret.public().to_string();
        let sessions = SessionStore::load_or_create(dir.join("sessions.json"))?;
        let routes = RouteManager::load_or_create(dir.join("routes.json"))?;

        let runtime = {
            let workers = std::thread::available_parallelism()
                .map(|n| n.get().clamp(2, 4))
                .unwrap_or(4);
            #[cfg(target_os = "android")]
            {
                tokio::runtime::Builder::new_multi_thread()
                    .worker_threads(workers)
                    .max_blocking_threads(12)
                    .thread_keep_alive(Duration::from_secs(5))
                    .enable_all()
                    .build()
            }
            #[cfg(not(target_os = "android"))]
            {
                tokio::runtime::Builder::new_multi_thread()
                    .worker_threads(workers)
                    .enable_all()
                    .build()
            }
        }
        .map_err(|e| FfiError::TransportError {
            message: format!("failed to create tokio runtime: {e}"),
        })?;

        let clipboard_latest = Self::load_clipboard_meta(&dir);
        let device_prefs = Self::load_device_prefs(&dir);
        let event_cv = Arc::new(Condvar::new());

        let state = EngineState {
            data_dir: dir,
            device_name,
            role: role.into(),
            local_node_id,
            pairing: PairingStore::new(),
            sessions,
            routes,
            events: VecDeque::new(),
            connection_state: FfiConnectionState::Stopped,
            active_device_id: None,
            active_route_id: None,
            active_route_kind: None,
            last_reconnect_ms: None,
            transport: None,
            peer_connections: HashMap::new(),
            accept_task: None,
            telemetry: HashMap::new(),
            recent_media: HashMap::new(),
            clipboard_history: HashMap::new(),
            trusted_auto_accept: device_prefs.trusted_auto_accept,
            active_transfer_cancels: HashMap::new(),
            active_transfer_progress: HashMap::new(),
            started_at_unix: now_unix_secs(),
            reconnect_samples_ms: Vec::new(),
            clipboard_latest,
            pending_file_offers: HashMap::new(),
            event_cv: Arc::clone(&event_cv),
            idle_mode: false,
        };

        Ok(Arc::new(Self {
            runtime,
            state: Arc::new(Mutex::new(state)),
            event_cv,
            next_event_id: Arc::new(AtomicU64::new(0)),
        }))
    }

    /// Starts the Brimdrop core in real production networking mode (LAN/Wi-Fi + iroh NAT traversal + relay).
    pub fn start(&self) -> Result<(), FfiError> {
        self.start_with_options(vec![], false)
    }

    /// Starts the Brimdrop core with explicit relay URLs and optional isolated loopback mode (`local_only == true`).
    pub fn start_with_options(
        &self,
        relay_urls: Vec<String>,
        local_only: bool,
    ) -> Result<(), FfiError> {
        let data_dir = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            if guard.transport.is_some() {
                return Ok(());
            }
            guard.data_dir.clone()
        };

        let cfg = if local_only {
            TransportConfig::local_direct(&data_dir)
        } else {
            let relays = if relay_urls.is_empty() {
                None
            } else {
                Some(relay_urls)
            };
            TransportConfig::production(&data_dir, relays)
        };
        let transport = self.runtime.block_on(IrohTransport::bind(&cfg))?;
        let node_id = transport.node_id().to_string();

        let state_arc = Arc::clone(&self.state);
        let counter_arc = Arc::clone(&self.next_event_id);
        let accept_transport = transport.clone();

        let rt_handle = self.runtime.handle().clone();
        let accept_task = self.runtime.spawn(async move {
            while let Ok(conn) = accept_transport.accept_connection().await {
                Self::handle_incoming_connection(
                    rt_handle.clone(),
                    conn,
                    Arc::clone(&state_arc),
                    Arc::clone(&counter_arc),
                );
            }
        });

        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        guard.local_node_id = node_id.clone();
        guard.transport = Some(transport);
        guard.accept_task = Some(accept_task);
        guard.connection_state = FfiConnectionState::Idle;
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::EngineStarted,
            None,
            None,
            Some("Brimdrop Core Started".into()),
            Some(format!(
                "iroh node {node_id} ({})",
                if local_only { "local-only" } else { "production" }
            )),
            None,
        );
        Ok(())
    }

    /// Returns the directory where verified incoming files are saved (`<data_dir>/Received`).
    pub fn received_files_dir(&self) -> String {
        self.state
            .lock()
            .map(|g| g.data_dir.join("Received").to_string_lossy().into_owned())
            .unwrap_or_default()
    }

    /// Establishes (or re-establishes) an authenticated `iroh` QUIC connection to a paired device
    /// following `RouteManager`'s skip-then-retry-last plan.
    /// Automatically starts the engine if it is currently stopped.
    pub fn connect_device(&self, device_id: String) -> Result<RouteRecord, FfiError> {
        let started = Instant::now();
        let needs_start = self
            .state
            .lock()
            .map(|g| g.transport.is_none())
            .unwrap_or(false);
        if needs_start {
            self.start()?;
        }
        let (transport, peer_id, session_token, local_node_id, local_name, candidates, seq) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            let sess = guard.sessions.get_active(&device_id)?.clone();
            let transport = guard
                .transport
                .clone()
                .ok_or_else(|| FfiError::TransportError {
                    message: "engine is not started".into(),
                })?;
            let peer_id =
                EndpointId::from_str(&sess.node_id).map_err(|e| FfiError::InvalidInput {
                    message: format!("invalid peer node_id '{}': {e}", sess.node_id),
                })?;
            let plan = guard.routes.plan_connection_attempts(&device_id)?;
            let candidates = plan.ordered_all();
            let (seq, tok) = guard.sessions.next_outgoing_seq(&device_id)?;
            guard.idle_mode = false;
            guard.connection_state = FfiConnectionState::Connecting;
            (
                transport,
                peer_id,
                tok,
                guard.local_node_id.clone(),
                guard.device_name.clone(),
                candidates,
                seq,
            )
        };

        // Collect all known LAN sockets & relay URLs as fallback hints for IrohDirect/IrohRelay.
        let all_lan_socks: Vec<SocketAddr> = candidates
            .iter()
            .filter(|r| r.kind == RouteKind::LanDirect)
            .filter_map(|r| SocketAddr::from_str(&r.endpoint).ok())
            .collect();
        let known_relay: Option<String> = candidates
            .iter()
            .find(|r| r.kind == RouteKind::IrohRelay && r.endpoint != "default")
            .map(|r| r.endpoint.clone());

        let mut last_err = String::from("no dialable routes");

        for route in &candidates {
            if route.kind == RouteKind::TailscaleHttps {
                // Tailscale HTTPS routes are probed over HTTPS/TCP, not raw QUIC dialing.
                continue;
            }

            // Use a fast 1.5s timeout on LAN so unreachable Wi-Fi fails over quickly on cellular,
            // while giving WAN NAT traversal (8s) and encrypted relay (10s) enough headroom over 5G.
            let attempt_timeout = match route.kind {
                RouteKind::LanDirect => Duration::from_millis(1_500),
                RouteKind::IrohDirect => Duration::from_millis(8_000),
                RouteKind::IrohRelay => Duration::from_millis(10_000),
                RouteKind::TailscaleHttps => continue,
            };

            let mut addrs = BTreeSet::new();
            match route.kind {
                RouteKind::LanDirect => {
                    if let Ok(sock) = SocketAddr::from_str(&route.endpoint) {
                        addrs.insert(TransportAddr::Ip(sock));
                        let _ = transport.register_peer_hints(peer_id, &[sock], None);
                    }
                }
                RouteKind::IrohDirect => {
                    for &s in &all_lan_socks {
                        addrs.insert(TransportAddr::Ip(s));
                    }
                    if let Some(ref relay_str) = known_relay {
                        if let Ok(rurl) = RelayUrl::from_str(relay_str) {
                            addrs.insert(TransportAddr::Relay(rurl));
                        }
                    }
                    let _ = transport.register_peer_hints(
                        peer_id,
                        &all_lan_socks,
                        known_relay.as_deref(),
                    );
                }
                RouteKind::IrohRelay => {
                    if route.endpoint != "default" {
                        if let Ok(rurl) = RelayUrl::from_str(&route.endpoint) {
                            addrs.insert(TransportAddr::Relay(rurl));
                        }
                        let _ =
                            transport.register_peer_hints(peer_id, &[], Some(&route.endpoint));
                    } else if let Some(ref relay_str) = known_relay {
                        if let Ok(rurl) = RelayUrl::from_str(relay_str) {
                            addrs.insert(TransportAddr::Relay(rurl));
                        }
                        let _ = transport.register_peer_hints(peer_id, &[], Some(relay_str));
                    }
                }
                RouteKind::TailscaleHttps => continue,
            }

            let target = EndpointAddr { id: peer_id, addrs };
            let auth_env = WireEnvelope::seal(
                local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::SessionAuth {
                    session_token: session_token.clone(),
                    device_name: local_name.clone(),
                },
            )?;

            let dial_res = self.runtime.block_on(async {
                let conn = tokio::time::timeout(attempt_timeout, transport.connect_addr(target))
                    .await
                    .map_err(|_| {
                        BrimdropError::Transport(format!(
                            "route {} connect timed out after {}ms",
                            route.route_id,
                            attempt_timeout.as_millis()
                        ))
                    })??;
                let (mut send, mut recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| BrimdropError::Transport(format!("open_bi SessionAuth: {e}")))?;
                let _ = send.set_priority(CONTROL_STREAM_PRIORITY);
                write_envelope(&mut send, &auth_env).await?;
                send.finish()
                    .map_err(|e| BrimdropError::Transport(format!("finish SessionAuth: {e}")))?;
                let ack = tokio::time::timeout(attempt_timeout, read_envelope(&mut recv))
                    .await
                    .map_err(|_| BrimdropError::Transport("SessionAuthAck timed out".into()))??;
                match ack.frame {
                    WireFrame::SessionAuthAck { ok: true, .. } => {
                        ack.verify_mac(&session_token)?;
                        Ok::<Connection, BrimdropError>(conn)
                    }
                    WireFrame::SessionAuthAck { ok: false, reason } => {
                        conn.close(1u32.into(), b"auth-rejected");
                        Err(BrimdropError::SessionAuthFailed(
                            reason.unwrap_or_else(|| "rejected by peer".into()),
                        ))
                    }
                    other => {
                        conn.close(1u32.into(), b"unexpected-frame");
                        Err(BrimdropError::Protocol(format!(
                            "expected SessionAuthAck, got {other:?}"
                        )))
                    }
                }
            });

            match dial_res {
                Ok(conn) => {
                    let elapsed_ms = started.elapsed().as_millis() as u64;
                    // Spawn full-duplex incoming stream handler on the dialed connection too.
                    Self::handle_incoming_connection(
                        self.runtime.handle().clone(),
                        conn.clone(),
                        Arc::clone(&self.state),
                        Arc::clone(&self.next_event_id),
                    );
                    let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                        message: "engine mutex poisoned".into(),
                    })?;
                    let active_entry = guard.routes.set_active_route(
                        &device_id,
                        &route.route_id,
                        Some(elapsed_ms as f64),
                        now_unix_secs(),
                    )?;
                    guard.peer_connections.insert(device_id.clone(), conn.clone());
                    guard.connection_state = FfiConnectionState::Connected;
                    guard.active_device_id = Some(device_id.clone());
                    guard.active_route_id = Some(active_entry.route_id.clone());
                    guard.active_route_kind = Some(active_entry.kind.into());
                    Self::record_reconnect_sample_locked(&mut guard, elapsed_ms);
                    if let Some((clip_env, clip_sha)) = Self::on_peer_established_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        Some(active_entry.route_id.clone()),
                    ) {
                        self.runtime.spawn(Self::push_clip_task(
                            conn,
                            clip_env,
                            Arc::clone(&self.state),
                            device_id.clone(),
                            clip_sha,
                        ));
                    }
                    Self::push_event_locked(
                        &mut guard,
                        &self.next_event_id,
                        FfiEventKind::RouteUpdated,
                        Some(device_id),
                        Some(active_entry.route_id.clone()),
                        Some("Connected over iroh QUIC".into()),
                        Some(format!("{} ({elapsed_ms} ms)", active_entry.route_id)),
                        None,
                    );
                    return Ok(active_entry.into());
                }
                Err(BrimdropError::SessionAuthFailed(msg)) => {
                    if let Ok(mut guard) = self.state.lock() {
                        guard.connection_state = FfiConnectionState::Idle;
                    }
                    return Err(FfiError::SessionError { message: msg });
                }
                Err(e) => {
                    last_err = e.to_string();
                    if let Ok(mut guard) = self.state.lock() {
                        let _ = guard.routes.record_probe(
                            &device_id,
                            &route.route_id,
                            false,
                            None,
                            None,
                            now_unix_secs(),
                        );
                    }
                }
            }
        }

        if let Ok(mut guard) = self.state.lock() {
            guard.connection_state = FfiConnectionState::Idle;
        }
        Err(FfiError::TransportError {
            message: format!("all routes failed for {device_id}: {last_err}"),
        })
    }

    pub fn stop(&self) -> Result<(), FfiError> {
        let (transport, accept_task) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.peer_connections.clear();
            guard.pending_file_offers.clear();
            guard.idle_mode = false;
            for latest in guard.clipboard_latest.values_mut() {
                latest.peer_has = false;
            }
            let _ = guard.sessions.flush();
            let _ = guard.routes.flush();
            guard.connection_state = FfiConnectionState::Stopped;
            guard.active_device_id = None;
            guard.active_route_id = None;
            guard.active_route_kind = None;
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::EngineStopped,
                None,
                None,
                Some("Brimdrop Core Stopped".into()),
                None,
                None,
            );
            guard.event_cv.notify_all();
            (guard.transport.take(), guard.accept_task.take())
        };

        if let Some(handle) = accept_task {
            handle.abort();
        }
        if let Some(t) = transport {
            self.runtime.block_on(t.close());
        }
        Ok(())
    }

    pub fn local_node_id(&self) -> String {
        self.state
            .lock()
            .map(|g| g.local_node_id.clone())
            .unwrap_or_default()
    }

    pub fn notify_network_changed(&self) -> Result<(), FfiError> {
        let started = Instant::now();
        let (transport, reconnect_target) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.routes.on_network_changed()?;
            let need_redial = guard.active_device_id.clone().filter(|dev| {
                guard
                    .peer_connections
                    .get(dev)
                    .map(|c| c.close_reason().is_some())
                    .unwrap_or(true)
            });
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::NetworkChanged,
                None,
                None,
                Some("Network changed".into()),
                Some("Cleared route backoff and notified iroh endpoint".into()),
                None,
            );
            (guard.transport.clone(), need_redial)
        };

        if let Some(t) = transport {
            self.runtime.block_on(t.notify_network_change());
        }
        if let Some(dev_id) = reconnect_target {
            if self.connect_device(dev_id).is_ok() {
                return Ok(());
            }
        }
        let elapsed = started.elapsed().as_millis() as u64;
        if let Ok(mut guard) = self.state.lock() {
            Self::record_reconnect_sample_locked(&mut guard, elapsed);
        }
        Ok(())
    }

    pub fn notify_system_wake(&self) -> Result<(), FfiError> {
        let started = Instant::now();
        let (transport, reconnect_target) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.routes.on_network_changed()?;
            guard.connection_state = FfiConnectionState::Reconnecting;
            let need_redial = guard.active_device_id.clone().filter(|dev| {
                guard
                    .peer_connections
                    .get(dev)
                    .map(|c| c.close_reason().is_some())
                    .unwrap_or(true)
            });
            (guard.transport.clone(), need_redial)
        };

        if let Some(t) = transport {
            self.runtime.block_on(t.notify_network_change());
        }
        if let Some(dev_id) = reconnect_target {
            let _ = self.connect_device(dev_id);
        }

        let elapsed = started.elapsed().as_millis() as u64;
        if let Ok(mut guard) = self.state.lock() {
            Self::record_reconnect_sample_locked(&mut guard, elapsed);
            guard.connection_state = if guard.peer_connections.is_empty() {
                FfiConnectionState::Idle
            } else {
                FfiConnectionState::Connected
            };
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::SystemWake,
                None,
                None,
                Some("System wake recovery".into()),
                Some(format!("QUIC socket refreshed in {elapsed}ms")),
                None,
            );
        }
        Ok(())
    }

    pub fn create_pairing_qr(
        &self,
        ttl_secs: u64,
        lan_addrs: Vec<String>,
        tailscale_url: Option<String>,
    ) -> Result<PairingOffer, FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let ttl = if ttl_secs == 0 {
            DEFAULT_PAIRING_TTL_SECS
        } else {
            ttl_secs
        };
        let effective_lan_addrs = if lan_addrs.is_empty() {
            Self::local_endpoint_hints_locked(&guard)
        } else {
            lan_addrs
        };
        let node_id = guard.local_node_id.clone();
        let device_name = guard.device_name.clone();
        let relay_url = guard.transport.as_ref().and_then(|t| t.home_relay_url());
        let offer = guard.pairing.issue_offer(
            &node_id,
            &device_name,
            ttl,
            relay_url,
            effective_lan_addrs,
            tailscale_url,
            RoutePermissions::all(),
            now_unix_secs(),
        )?;

        Ok(PairingOffer {
            uri: offer.uri,
            token_id: offer.token_id,
            expires_at_unix: offer.expires_at_unix,
        })
    }

    pub fn redeem_pairing_uri(
        &self,
        uri: String,
        device_name: String,
    ) -> Result<PairedDeviceRecord, FfiError> {
        let started = Instant::now();
        let payload = PairingPayload::decode_uri(&uri)?;
        let now = now_unix_secs();
        if now > payload.expires_at_unix {
            return Err(BrimdropError::PairingTokenExpired.into());
        }

        let needs_start = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            payload.node_id != guard.local_node_id && guard.transport.is_none()
        };
        if needs_start {
            // Auto-start the transport before pairing so the live PairRequest/PairAccept
            // handshake runs immediately and the remote Mac learns about this phone.
            let _ = self.start();
        }

        let (local_node_id, local_name, local_role, transport_opt, local_lan_hints) = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            (
                guard.local_node_id.clone(),
                guard.device_name.clone(),
                guard.role,
                guard.transport.clone(),
                Self::local_endpoint_hints_locked(&guard),
            )
        };

        // Attempt real live `PairRequest` / `PairAccept` handshake over `iroh` when pairing
        // with a distinct peer (uses LAN hints, relay URL, and iroh N0 discovery).
        let mut live_conn: Option<Connection> = None;
        let mut remote_session_token: Option<String> = None;
        let mut merged_lan_addrs = payload.lan_addrs.clone();

        if payload.node_id != local_node_id {
            if let (Some(transport), Ok(ep_id)) =
                (transport_opt.as_ref(), EndpointId::from_str(&payload.node_id))
            {
                let socks: Vec<SocketAddr> = payload
                    .lan_addrs
                    .iter()
                    .filter_map(|s| SocketAddr::from_str(s).ok())
                    .collect();
                let target =
                    transport.register_peer_hints(ep_id, &socks, payload.relay_url.as_deref())?;
                let pair_req = WireEnvelope::unauthenticated(
                    local_node_id.clone(),
                    1,
                    now,
                    WireFrame::PairRequest {
                        token: payload.token.clone(),
                        device_name: local_name,
                        role: local_role,
                        lan_addrs: local_lan_hints,
                        tailscale_url: None,
                    },
                )?;

                let handshake_timeout = Duration::from_millis(10_000);
                let live_res = self.runtime.block_on(async {
                    let conn =
                        tokio::time::timeout(handshake_timeout, transport.connect_addr(target))
                            .await
                            .map_err(|_| {
                                BrimdropError::Transport("live pair connect timed out".into())
                            })??;
                    let (mut send, mut recv) = conn.open_bi().await.map_err(|e| {
                        BrimdropError::Transport(format!("open_bi PairRequest: {e}"))
                    })?;
                    let _ = send.set_priority(CONTROL_STREAM_PRIORITY);
                    write_envelope(&mut send, &pair_req).await?;
                    send.finish().map_err(|e| {
                        BrimdropError::Transport(format!("finish PairRequest: {e}"))
                    })?;
                    let reply =
                        tokio::time::timeout(handshake_timeout, read_envelope(&mut recv))
                            .await
                            .map_err(|_| {
                                BrimdropError::Transport("PairAccept timed out".into())
                            })??;
                    Ok::<(Connection, WireEnvelope), BrimdropError>((conn, reply))
                });

                if let Ok((conn, reply)) = live_res {
                    match reply.frame {
                        WireFrame::PairAccept {
                            accepted: true,
                            session_token,
                            lan_addrs: peer_lans,
                            ..
                        } => {
                            remote_session_token = session_token;
                            for lan in peer_lans {
                                if !merged_lan_addrs.contains(&lan) {
                                    merged_lan_addrs.push(lan);
                                }
                            }
                            live_conn = Some(conn);
                        }
                        WireFrame::PairAccept {
                            accepted: false,
                            error,
                            ..
                        } => {
                            conn.close(1u32.into(), b"pair-rejected");
                            return Err(FfiError::PairingError {
                                message: error
                                    .unwrap_or_else(|| "pairing rejected by remote host".into()),
                            });
                        }
                        _ => {
                            conn.close(1u32.into(), b"unexpected-pair-reply");
                        }
                    }
                }
            }
        }

        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;

        // If redeeming an offer created on this same engine (e.g. loopback/demo mode),
        // enforce strict atomic single-use redemption directly against local PairingStore!
        let granted_perms = if payload.node_id == guard.local_node_id {
            let (_, perms) = guard
                .pairing
                .redeem_with_scopes(&payload.token, &payload.node_id, None, now)?;
            perms
        } else {
            RoutePermissions::all()
        };

        let peer_role = match guard.role {
            DeviceRole::MacHost => DeviceRole::AndroidCompanion,
            DeviceRole::AndroidCompanion => DeviceRole::MacHost,
        };
        let display_name = if device_name.trim().is_empty() {
            payload.device_name.clone()
        } else {
            device_name
        };

        let session = guard.sessions.create_session(
            payload.node_id.clone(),
            display_name.clone(),
            peer_role,
            granted_perms,
            remote_session_token,
            now,
        )?;

        let routes = guard.routes.register_device_routes(
            &session.device_id,
            &merged_lan_addrs,
            payload.tailscale_url.as_deref(),
            payload.relay_url.as_deref(),
            granted_perms,
        )?;

        if let (Some(transport), Ok(ep_id)) = (
            guard.transport.as_ref(),
            EndpointId::from_str(&payload.node_id),
        ) {
            let socks: Vec<SocketAddr> = merged_lan_addrs
                .iter()
                .filter_map(|s| SocketAddr::from_str(s).ok())
                .collect();
            let _ = transport.register_peer_hints(ep_id, &socks, payload.relay_url.as_deref());
        }

        if let Some(first_route) = routes.first() {
            guard.active_device_id = Some(session.device_id.clone());
            guard.active_route_id = Some(first_route.route_id.clone());
            guard.active_route_kind = Some(first_route.kind.into());
        }

        if let Some(conn) = live_conn {
            let elapsed_ms = started.elapsed().as_millis() as u64;
            Self::handle_incoming_connection(
                self.runtime.handle().clone(),
                conn.clone(),
                Arc::clone(&self.state),
                Arc::clone(&self.next_event_id),
            );
            guard.peer_connections.insert(session.device_id.clone(), conn.clone());
            guard.connection_state = FfiConnectionState::Connected;
            Self::record_reconnect_sample_locked(&mut guard, elapsed_ms);
            let active_rid = guard.active_route_id.clone();
            if let Some(ref rid) = active_rid {
                let _ = guard.routes.set_active_route(
                    &session.device_id,
                    rid,
                    Some(elapsed_ms as f64),
                    now,
                );
            }
            if let Some((clip_env, clip_sha)) = Self::on_peer_established_locked(
                &mut guard,
                &self.next_event_id,
                &session.device_id,
                active_rid,
            ) {
                self.runtime.spawn(Self::push_clip_task(
                    conn,
                    clip_env,
                    Arc::clone(&self.state),
                    session.device_id.clone(),
                    clip_sha,
                ));
            }
        }

        let active_route_id = guard.active_route_id.clone();
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::DevicePaired,
            Some(session.device_id.clone()),
            active_route_id,
            Some(format!("Paired with {display_name}")),
            Some(format!("{} route(s) configured", routes.len())),
            None,
        );

        Ok(session.into())
    }

    pub fn list_devices(&self) -> Vec<PairedDeviceRecord> {
        self.state
            .lock()
            .map(|g| {
                g.sessions
                    .list_active()
                    .into_iter()
                    .map(PairedDeviceRecord::from)
                    .collect()
            })
            .unwrap_or_default()
    }

    pub fn revoke_device(&self, device_id: String) -> Result<(), FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        guard.sessions.revoke(&device_id, now_unix_secs())?;
        if let Some(conn) = guard.peer_connections.remove(&device_id) {
            conn.close(1u32.into(), b"revoked");
        }
        if guard.active_device_id.as_deref() == Some(device_id.as_str()) {
            guard.active_device_id = None;
            guard.active_route_id = None;
            guard.active_route_kind = None;
        }
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::DeviceRevoked,
            Some(device_id),
            None,
            Some("Device session revoked".into()),
            None,
            None,
        );
        Ok(())
    }

    pub fn list_routes(&self, device_id: String) -> Vec<RouteRecord> {
        self.state
            .lock()
            .map(|g| {
                g.routes
                    .list_routes(&device_id)
                    .into_iter()
                    .map(RouteRecord::from)
                    .collect()
            })
            .unwrap_or_default()
    }

    pub fn reorder_routes(
        &self,
        device_id: String,
        route_ids: Vec<String>,
    ) -> Result<Vec<RouteRecord>, FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let updated = guard.routes.reorder_routes(&device_id, &route_ids)?;
        if let Some(first) = updated.first() {
            if guard.active_device_id.as_deref() == Some(device_id.as_str()) {
                guard.active_route_id = Some(first.route_id.clone());
                guard.active_route_kind = Some(first.kind.into());
            }
        }
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::RouteUpdated,
            Some(device_id),
            updated.first().map(|r| r.route_id.clone()),
            Some("Route priority updated".into()),
            None,
            None,
        );
        Ok(updated.into_iter().map(RouteRecord::from).collect())
    }

    pub fn set_route_permissions(
        &self,
        device_id: String,
        route_id: String,
        perms: FfiRoutePermissions,
    ) -> Result<RouteRecord, FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let updated = guard
            .routes
            .set_route_permissions(&device_id, &route_id, perms.into())?;
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::RouteUpdated,
            Some(device_id),
            Some(route_id),
            Some("Route permissions updated".into()),
            None,
            None,
        );
        Ok(updated.into())
    }

    /// Refreshes a paired device's private LAN route (e.g. discovered via mDNS/Bonjour `_brimdrop._udp`),
    /// clears stale subnet backoff, and injects the updated address directly into iroh's `MemoryLookup`.
    pub fn refresh_lan_route(
        &self,
        device_id: String,
        lan_addr: String,
    ) -> Result<RouteRecord, FfiError> {
        let trimmed = lan_addr.trim();
        let sock = SocketAddr::from_str(trimmed).map_err(|e| FfiError::InvalidInput {
            message: format!("invalid LAN socket '{trimmed}': {e}"),
        })?;
        if !is_advertisable_lan_ip(sock.ip()) {
            return Err(FfiError::InvalidInput {
                message: format!("LAN route '{}' is not a private RFC1918/ULA address", sock.ip()),
            });
        }

        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let sess = guard.sessions.get_active(&device_id)?.clone();
        let default_perms = sess.default_permissions;
        let updated_routes = guard.routes.learn_addresses(
            &device_id,
            &[sock.to_string()],
            None,
            None,
            default_perms,
        )?;
        guard.routes.on_network_changed()?;

        if let Some(ref transport) = guard.transport {
            if let Ok(peer_id) = EndpointId::from_str(&sess.node_id) {
                let _ = transport.register_peer_hints(peer_id, &[sock], None);
            }
        }

        let route_id = format!("lan:{sock}");
        let entry = updated_routes
            .into_iter()
            .find(|r| r.route_id == route_id)
            .ok_or_else(|| FfiError::RouteError {
                message: format!("failed to persist LAN route {route_id}"),
            })?;

        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::RouteUpdated,
            Some(device_id),
            Some(entry.route_id.clone()),
            Some("LAN route refreshed via mDNS".into()),
            Some(entry.endpoint.clone()),
            None,
        );
        Ok(entry.into())
    }

    pub fn add_tailscale_route(
        &self,
        device_id: String,
        https_url: String,
    ) -> Result<RouteRecord, FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let default_perms = guard
            .sessions
            .get_active(&device_id)
            .map(|s| s.default_permissions)
            .unwrap_or_default();
        let entry = guard
            .routes
            .add_tailscale_route(&device_id, &https_url, default_perms)?;
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::RouteUpdated,
            Some(device_id),
            Some(entry.route_id.clone()),
            Some("Tailscale HTTPS route added".into()),
            Some(entry.endpoint.clone()),
            None,
        );
        Ok(entry.into())
    }

    pub fn record_route_probe(
        &self,
        device_id: String,
        route_id: String,
        reachable: bool,
        rtt_ms: Option<f64>,
    ) -> Result<RouteRecord, FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        let entry = guard.routes.record_probe(
            &device_id,
            &route_id,
            reachable,
            rtt_ms,
            None,
            now_unix_secs(),
        )?;
        let planned = guard.routes.list_routes(&device_id);
        if let Some(best) = planned.first() {
            if guard.active_device_id.as_deref() == Some(device_id.as_str()) {
                guard.active_route_id = Some(best.route_id.clone());
                guard.active_route_kind = Some(best.kind.into());
            }
        }
        Self::push_event_locked(
            &mut guard,
            &self.next_event_id,
            FfiEventKind::RouteUpdated,
            Some(device_id),
            Some(entry.route_id.clone()),
            Some(if reachable {
                "Route probe reachable".into()
            } else {
                "Route probe failed / skipped".into()
            }),
            None,
            None,
        );
        Ok(entry.into())
    }

    pub fn send_notification(
        &self,
        device_id: String,
        app_name: String,
        title: String,
        body: String,
        is_sensitive_otp: bool,
    ) -> Result<(), FfiError> {
        self.send_notification_impl(device_id, None, app_name, title, body, is_sensitive_otp)
    }

    /// Forwards a phone notification using the platform's own key (e.g. Android `sbn.key`, <= 256 B)
    /// so inline reply & dismiss events from Mac round-trip with the exact same ID.
    pub fn send_notification_with_id(
        &self,
        device_id: String,
        notification_id: String,
        app_name: String,
        title: String,
        body: String,
        is_sensitive_otp: bool,
    ) -> Result<(), FfiError> {
        let trimmed = notification_id.trim();
        if trimmed.is_empty() || trimmed.len() > MAX_NOTIFICATION_ID_BYTES {
            return Err(FfiError::InvalidInput {
                message: format!(
                    "notification_id must be 1..={MAX_NOTIFICATION_ID_BYTES} bytes"
                ),
            });
        }
        self.send_notification_impl(
            device_id,
            Some(trimmed.to_string()),
            app_name,
            title,
            body,
            is_sensitive_otp,
        )
    }

    /// Updates local clipboard state for `device_id` with echo prevention & offline queueing.
    /// Returns `Unchanged` when the content hash matches the latest known clip (local or remote),
    /// `Sent` when delivered immediately, or `PendingOffline` when stored for push on reconnect.
    pub fn set_local_clipboard(
        &self,
        device_id: String,
        mime_type: String,
        text: Option<String>,
        payload_b64: Option<String>,
        updated_at_ms: i64,
    ) -> Result<FfiClipboardSyncOutcome, FfiError> {
        validate_clip_input(&text, &payload_b64)?;
        let sha = clip_sha256_hex(&mime_type, text.as_deref(), payload_b64.as_deref());
        let ts_ms = if updated_at_ms <= 0 {
            now_millis_i64()
        } else {
            updated_at_ms
        };

        let (conn_opt, env_opt, route_id, clip_id) = {
            let mut guard = self.lock_state()?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Clipboard)?;

            if let Some(existing) = guard.clipboard_latest.get_mut(&device_id) {
                if existing.sha256_hex == sha {
                    // Hydrate in-memory content if loaded from `clipboard_meta.json` after restart.
                    if existing.text.is_none() && existing.payload_b64.is_none() {
                        existing.text = text;
                        existing.payload_b64 = payload_b64;
                        existing.mime_type = mime_type;
                    }
                    return Ok(FfiClipboardSyncOutcome::Unchanged);
                }
            }

            let local_origin = guard.local_node_id.clone();
            guard.clipboard_latest.insert(
                device_id.clone(),
                ClipLatest {
                    mime_type: mime_type.clone(),
                    text: text.clone(),
                    payload_b64: payload_b64.clone(),
                    sha256_hex: sha.clone(),
                    updated_at_ms: ts_ms,
                    origin_local: true,
                    origin_device_id: local_origin.clone(),
                    peer_has: false,
                    last_synced_at_ms: None,
                },
            );
            Self::save_clipboard_meta_locked(&guard);

            let conn_opt = Self::live_conn_locked(&guard, &device_id);
            if conn_opt.is_some() {
                let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
                let clip_id = format!("clip-{seq}");
                let env = WireEnvelope::seal(
                    guard.local_node_id.clone(),
                    &session_token,
                    seq,
                    now_unix_secs(),
                    WireFrame::ClipboardSync {
                        id: clip_id.clone(),
                        mime_type: mime_type.clone(),
                        text: text.clone(),
                        payload_b64: payload_b64.clone(),
                        sha256_hex: sha.clone(),
                        updated_at_ms: ts_ms,
                        origin_device_id: local_origin,
                    },
                )?;
                (conn_opt, Some(env), route_id, clip_id)
            } else {
                (None, None, route_id, String::new())
            }
        };

        let Some((conn, env)) = conn_opt.zip(env_opt) else {
            return Ok(FfiClipboardSyncOutcome::PendingOffline);
        };

        match self.dispatch_on(&device_id, conn, env, "clipboard") {
            Ok(()) => {
                let synced_at = now_millis_i64();
                if let Ok(mut guard) = self.state.lock() {
                    if let Some(l) = guard.clipboard_latest.get_mut(&device_id) {
                        if l.sha256_hex == sha {
                            l.peer_has = true;
                            l.last_synced_at_ms = Some(synced_at);
                        }
                    }
                    let hist = guard.clipboard_history.entry(device_id.clone()).or_default();
                    if hist.len() >= 10 {
                        hist.pop_front();
                    }
                    hist.push_back(ClipboardHistoryRecord {
                        id: clip_id,
                        mime_type: mime_type.clone(),
                        text: text.clone(),
                        payload_b64,
                        sha256_hex: sha,
                        timestamp_unix: (ts_ms.max(0) / 1000) as u64,
                    });
                    Self::push_event_locked(
                        &mut guard,
                        &self.next_event_id,
                        FfiEventKind::ClipboardSent,
                        Some(device_id),
                        Some(route_id),
                        Some("Clipboard synced".into()),
                        text.or_else(|| Some(format!("[{mime_type}]"))),
                        None,
                    );
                }
                Ok(FfiClipboardSyncOutcome::Sent)
            }
            Err(FfiError::NotConnected { .. }) => Ok(FfiClipboardSyncOutcome::PendingOffline),
            Err(e) => Err(e),
        }
    }

    /// Returns the reconciled clipboard status for `device_id`, if any clip has been seen.
    pub fn clipboard_state(&self, device_id: String) -> Option<FfiClipboardState> {
        let guard = self.state.lock().ok()?;
        let latest = guard.clipboard_latest.get(&device_id)?;
        let preview = match (&latest.text, &latest.payload_b64) {
            (Some(t), _) => t.chars().take(120).collect(),
            (None, Some(_)) => format!("[{}]", latest.mime_type),
            (None, None) => String::new(),
        };
        Some(FfiClipboardState {
            mime_type: latest.mime_type.clone(),
            preview,
            sha256_hex: latest.sha256_hex.clone(),
            updated_at_ms: latest.updated_at_ms,
            origin_is_local: latest.origin_local,
            peer_in_sync: latest.peer_has,
            last_synced_at_ms: latest.last_synced_at_ms,
        })
    }

    pub fn send_clipboard(&self, device_id: String, text: String) -> Result<(), FfiError> {
        self.send_clipboard_item(device_id, "text/plain".into(), Some(text), None)
    }

    pub fn send_clipboard_item(
        &self,
        device_id: String,
        mime_type: String,
        text: Option<String>,
        payload_b64: Option<String>,
    ) -> Result<(), FfiError> {
        match self.set_local_clipboard(
            device_id.clone(),
            mime_type,
            text,
            payload_b64,
            now_millis_i64(),
        )? {
            FfiClipboardSyncOutcome::Sent => Ok(()),
            FfiClipboardSyncOutcome::PendingOffline => Err(not_connected(&device_id)),
            FfiClipboardSyncOutcome::Unchanged => {
                // If already known, still verify we are connected and push if peer missed it.
                let is_connected = self
                    .state
                    .lock()
                    .ok()
                    .and_then(|g| Self::live_conn_locked(&g, &device_id))
                    .is_some();
                if !is_connected {
                    return Err(not_connected(&device_id));
                }
                self.ensure_clip_pushed(&device_id)
            }
        }
    }

    pub fn clipboard_history(&self, device_id: String) -> Vec<ClipboardHistoryRecord> {
        self.state
            .lock()
            .ok()
            .and_then(|g| g.clipboard_history.get(&device_id).cloned())
            .map(|d| d.into_iter().rev().collect())
            .unwrap_or_default()
    }

    pub fn reply_notification(
        &self,
        device_id: String,
        notification_id: String,
        reply_text: String,
    ) -> Result<(), FfiError> {
        if notification_id.trim().is_empty()
            || reply_text.trim().is_empty()
            || reply_text.len() > MAX_REPLY_BYTES
        {
            return Err(FfiError::InvalidInput {
                message: "invalid notification_id or reply_text".into(),
            });
        }
        self.send_control_frame(
            &device_id,
            Some(ScopeKind::Notifications),
            "reply",
            move |_| WireFrame::NotificationReply {
                notification_id,
                reply_text,
            },
        )?;
        Ok(())
    }

    pub fn dismiss_notification(
        &self,
        device_id: String,
        notification_id: String,
    ) -> Result<(), FfiError> {
        if notification_id.trim().is_empty() {
            return Err(FfiError::InvalidInput {
                message: "notification_id must not be empty".into(),
            });
        }
        self.send_control_frame(
            &device_id,
            Some(ScopeKind::Notifications),
            "dismiss",
            move |_| WireFrame::NotificationDismiss { notification_id },
        )?;
        Ok(())
    }

    pub fn update_device_telemetry(
        &self,
        device_id: String,
        telemetry: DeviceTelemetryRecord,
    ) -> Result<(), FfiError> {
        let clamped = DeviceTelemetryRecord {
            battery_percent: telemetry.battery_percent.min(100),
            is_charging: telemetry.is_charging,
            network_type: telemetry.network_type,
            free_storage_mb: telemetry.free_storage_mb,
            updated_at_unix: if telemetry.updated_at_unix == 0 {
                now_unix_secs()
            } else {
                telemetry.updated_at_unix
            },
        };
        let (envelope_opt, conn_opt) = {
            let mut guard = self.lock_state()?;
            guard.sessions.get_active(&device_id)?;
            guard.telemetry.insert(device_id.clone(), clamped.clone());
            if let Some(conn) = Self::live_conn_locked(&guard, &device_id) {
                let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
                let env = WireEnvelope::seal(
                    guard.local_node_id.clone(),
                    &session_token,
                    seq,
                    now_unix_secs(),
                    WireFrame::DeviceTelemetry {
                        battery_percent: clamped.battery_percent,
                        is_charging: clamped.is_charging,
                        network_type: clamped.network_type,
                        free_storage_mb: clamped.free_storage_mb,
                        updated_at_unix: clamped.updated_at_unix,
                    },
                )?;
                (Some(env), Some(conn))
            } else {
                (None, None)
            }
        };
        if let (Some(conn), Some(envelope)) = (conn_opt, envelope_opt) {
            if let Err(e) = self.dispatch_on(&device_id, conn, envelope, "telemetry") {
                if !matches!(e, FfiError::NotConnected { .. }) {
                    return Err(e);
                }
            }
        }
        Ok(())
    }

    pub fn get_device_telemetry(&self, device_id: String) -> Option<DeviceTelemetryRecord> {
        self.state
            .lock()
            .ok()
            .and_then(|g| g.telemetry.get(&device_id).cloned())
    }

    pub fn ring_phone(
        &self,
        device_id: String,
        duration_secs: u32,
        stop: bool,
    ) -> Result<(), FfiError> {
        let clamped_secs = duration_secs.clamp(1, MAX_RING_SECS);
        self.send_control_frame(&device_id, None, "ring", move |_| WireFrame::RingPhone {
            duration_secs: clamped_secs,
            stop,
        })?;
        Ok(())
    }

    /// Reports live phone ring status back to the Mac (`started` | `stopped_on_phone` |
    /// `stopped_from_mac` | `timeout` | `error`). Returns `NotConnected` when offline.
    pub fn report_ring_state(
        &self,
        device_id: String,
        ringing: bool,
        reason: String,
    ) -> Result<(), FfiError> {
        let trimmed = reason.trim();
        if trimmed.is_empty() {
            return Err(FfiError::InvalidInput {
                message: "reason must not be empty".into(),
            });
        }
        let reason_clamped: String = trimmed.chars().take(64).collect();
        self.send_control_frame(&device_id, None, "ring_state", move |_| {
            WireFrame::RingState {
                ringing,
                reason: reason_clamped,
            }
        })?;
        Ok(())
    }

    pub fn open_url(&self, device_id: String, url: String) -> Result<String, FfiError> {
        let safe_url = validate_open_url(&url).map_err(|e| FfiError::InvalidInput {
            message: e.to_string(),
        })?;
        let url_wire = safe_url.clone();
        self.send_control_frame(&device_id, None, "url", move |_| WireFrame::OpenUrl {
            url: url_wire,
        })?;
        Ok(safe_url)
    }

    pub fn send_media_control(
        &self,
        device_id: String,
        action: FfiMediaAction,
    ) -> Result<(), FfiError> {
        self.send_control_frame(&device_id, None, "media", move |_| {
            WireFrame::MediaControl {
                action: action.into(),
            }
        })?;
        Ok(())
    }

    pub fn publish_recent_media(
        &self,
        device_id: String,
        items: Vec<RecentMediaRecord>,
    ) -> Result<(), FfiError> {
        let entries: Vec<RecentMediaEntry> =
            items.iter().cloned().map(RecentMediaEntry::from).collect();
        validate_recent_media(&entries).map_err(|e| FfiError::InvalidInput {
            message: e.to_string(),
        })?;
        self.send_control_frame(
            &device_id,
            Some(ScopeKind::Files),
            "recent_media",
            move |_| WireFrame::RecentMediaPublish { items: entries },
        )?;
        if let Ok(mut guard) = self.state.lock() {
            guard.recent_media.insert(device_id, items);
        }
        Ok(())
    }

    pub fn list_recent_media(&self, device_id: String) -> Vec<RecentMediaRecord> {
        self.state
            .lock()
            .ok()
            .and_then(|g| g.recent_media.get(&device_id).cloned())
            .unwrap_or_default()
    }

    pub fn request_media_pull(
        &self,
        device_id: String,
        media_id: String,
    ) -> Result<(), FfiError> {
        if media_id.trim().is_empty() {
            return Err(FfiError::InvalidInput {
                message: "media_id must not be empty".into(),
            });
        }
        self.send_control_frame(
            &device_id,
            Some(ScopeKind::Files),
            "media_pull",
            move |_| WireFrame::MediaPullRequest { media_id },
        )?;
        Ok(())
    }

    pub fn set_trusted_auto_accept(&self, device_id: String, enabled: bool) -> Result<(), FfiError> {
        let mut guard = self.lock_state()?;
        guard.sessions.get_active(&device_id)?;
        guard.trusted_auto_accept.insert(device_id, enabled);
        Self::save_device_prefs_locked(&guard);
        Ok(())
    }

    pub fn is_trusted_auto_accept(&self, device_id: String) -> bool {
        self.state
            .lock()
            .ok()
            .and_then(|g| g.trusted_auto_accept.get(&device_id).copied())
            .unwrap_or(true)
    }

    /// Accepts or declines a pending `IncomingFileOffer` gated when auto-accept is disabled.
    /// Returns `true` if a waiting offer was resolved, `false` if it already expired or finished.
    pub fn respond_to_file_offer(&self, transfer_id: String, accept: bool) -> bool {
        let senders = self
            .state
            .lock()
            .ok()
            .and_then(|mut g| g.pending_file_offers.remove(&transfer_id));
        match senders {
            Some(waiters) => {
                let mut resolved = false;
                for tx in waiters {
                    if tx.send(accept).is_ok() {
                        resolved = true;
                    }
                }
                resolved
            }
            None => false,
        }
    }

    /// Exports opt-in zero-PII diagnostics JSON (contains ZERO notification text, ZERO clipboard
    /// payloads, ZERO file names, and ZERO raw IP addresses).
    pub fn export_diagnostics_json(&self) -> String {
        let guard = match self.state.lock() {
            Ok(g) => g,
            Err(_) => return "{}".into(),
        };
        let now = now_unix_secs();
        let uptime_secs = now.saturating_sub(guard.started_at_unix);
        let mut samples = guard.reconnect_samples_ms.clone();
        samples.sort_unstable();
        let reconnect_stats = if samples.is_empty() {
            serde_json::json!({ "count": 0 })
        } else {
            let p50 = samples[samples.len() / 2];
            let p95 = samples[((samples.len() * 95) / 100).min(samples.len() - 1)];
            serde_json::json!({
                "count": samples.len(),
                "min_ms": samples[0],
                "p50_ms": p50,
                "p95_ms": p95,
                "max_ms": samples[samples.len() - 1],
            })
        };
        let active_devices = guard.sessions.list_active();
        let mut route_summaries = Vec::new();
        for dev in &active_devices {
            for r in guard.routes.list_routes(&dev.device_id) {
                route_summaries.push(serde_json::json!({
                    "kind": format!("{:?}", r.kind),
                    "status": format!("{:?}", r.status),
                    "ewma_rtt_ms": r.ewma_rtt_ms,
                    "consecutive_failures": r.consecutive_failures,
                    "learned_after_pairing": r.learned_after_pairing,
                }));
            }
        }
        serde_json::json!({
            "schema": "brimdrop-diagnostics-v1",
            "pii_free": true,
            "engine_version": env!("CARGO_PKG_VERSION"),
            "alpn": "brimdrop/sync/1",
            "role": format!("{:?}", guard.role),
            "connection_state": format!("{:?}", guard.connection_state),
            "uptime_secs": uptime_secs,
            "paired_device_count": active_devices.len(),
            "active_route_kind": guard.active_route_kind.map(|k| format!("{k:?}")),
            "last_reconnect_ms": guard.last_reconnect_ms,
            "reconnect_stats": reconnect_stats,
            "route_summaries": route_summaries,
        })
        .to_string()
    }

    pub fn send_file(
        &self,
        device_id: String,
        file_path: String,
    ) -> Result<TransferReceipt, FfiError> {
        self.send_file_impl(device_id, PathBuf::from(file_path), None, None)
    }

    /// Sends a seekable file directly from an open Unix file descriptor (e.g. an Android SAF
    /// `ParcelFileDescriptor`) without a staging copy. Duplicates `fd` internally into an owned
    /// `Arc<File>` and streams concurrently via stateless `pread` (`FileExt::read_at`), never
    /// re-opening `/proc/self/fd`.
    pub fn send_file_fd(
        &self,
        device_id: String,
        fd: i32,
        display_name: String,
    ) -> Result<TransferReceipt, FfiError> {
        #[cfg(unix)]
        {
            let file = dup_caller_file(fd)?;
            self.send_file_impl(device_id, PathBuf::new(), Some(file), Some(display_name))
        }
        #[cfg(not(unix))]
        {
            let _ = (device_id, fd, display_name);
            Err(FfiError::InvalidInput {
                message: "send_file_fd is only supported on Unix platforms".into(),
            })
        }
    }

    /// Signals an active transfer to pause/cancel cleanly while preserving its resume checkpoint.
    pub fn cancel_transfer(&self, transfer_id: String) -> bool {
        let Ok(mut guard) = self.state.lock() else {
            return false;
        };
        if let Some(flag) = guard.active_transfer_cancels.get(&transfer_id) {
            flag.store(true, Ordering::Relaxed);
            if let Some(rec) = guard.active_transfer_progress.get_mut(&transfer_id) {
                rec.cancelled = true;
            }
            return true;
        }
        false
    }

    /// Lists all currently active outbound file transfers with live MB/s and ETA telemetry.
    pub fn active_transfers(&self) -> Vec<TransferProgressRecord> {
        self.state
            .lock()
            .map(|g| g.active_transfer_progress.values().cloned().collect())
            .unwrap_or_default()
    }

    /// Recursively transfers a folder over multiplexed QUIC streams while preserving its relative
    /// directory tree (skipping symlinks & `.DS_Store`, strictly blocking path traversal) and
    /// emitting live `TransferProgress` events.
    pub fn send_folder(
        &self,
        device_id: String,
        folder_path: String,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let (route_id, conn) = self.require_files_route(&device_id)?;
        let root_name = PathBuf::from(&folder_path)
            .file_name()
            .and_then(|s| s.to_str())
            .map(sanitize_file_name)
            .unwrap_or_else(|| "Folder".to_string());
        let prep_id = new_prep_id();
        self.push_batch_preparing(&device_id, &route_id, &prep_id, &root_name);
        let (batch, senders) = match prepare_folder(&folder_path, DEFAULT_CHUNK_SIZE) {
            Ok(pair) => pair,
            Err(e) => {
                if let Ok(mut guard) = self.state.lock() {
                    Self::push_transfer_failed_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        Some(route_id.clone()),
                        &prep_id,
                        Some(&prep_id),
                        &root_name,
                        "outbound",
                        &e.to_string(),
                        false,
                    );
                }
                return Err(e.into());
            }
        };
        let label = format!("{root_name} ({} files)", batch.total_files);
        self.send_batch_impl(device_id, route_id, conn, batch, senders, label, Some(prep_id))
    }

    /// Transfers a structure-preserving folder constructed from explicit entries (e.g. Android SAF
    /// `OpenDocumentTree` file descriptors and/or local paths). Every `relative_path` is strictly
    /// sanitized against path traversal (`..`, leading `/`, NUL bytes, drive prefixes, depth > 16).
    /// `folder_name` is prepended as the root directory when non-empty.
    pub fn send_folder_entries(
        &self,
        device_id: String,
        folder_name: String,
        entries: Vec<FfiFolderFileEntry>,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let (route_id, conn) = self.require_files_route(&device_id)?;
        if entries.is_empty() {
            return Err(FfiError::InvalidInput {
                message: "folder contains no transferable files".into(),
            });
        }
        if entries.len() > MAX_FOLDER_FILES {
            return Err(FfiError::InvalidInput {
                message: format!("folder exceeds maximum of {MAX_FOLDER_FILES} files"),
            });
        }
        let trimmed_root = folder_name.trim();
        let root_prefix = if trimmed_root.is_empty() {
            None
        } else {
            Some(sanitize_file_name(trimmed_root))
        };
        let display_root = root_prefix.clone().unwrap_or_else(|| "Folder".into());
        let prep_id = new_prep_id();
        self.push_batch_preparing(&device_id, &route_id, &prep_id, &display_root);

        let batch_id = hex::encode(generate_random_bytes::<12>()?);
        let mut senders = Vec::with_capacity(entries.len());
        let mut manifests = Vec::with_capacity(entries.len());
        let mut total_bytes = 0u64;

        let prepare_res: Result<(), FfiError> = (|| {
            for entry in entries {
                let rel_checked =
                    sanitize_relative_path(&entry.relative_path).map_err(|e| FfiError::InvalidInput {
                        message: e.to_string(),
                    })?;
                let rel_norm = rel_checked.to_string_lossy().replace('\\', "/");
                let full_rel_raw = match &root_prefix {
                    Some(root) => format!("{root}/{rel_norm}"),
                    None => rel_norm,
                };
                let full_rel_path =
                    sanitize_relative_path(&full_rel_raw).map_err(|e| FfiError::InvalidInput {
                        message: e.to_string(),
                    })?;
                let full_rel = full_rel_path.to_string_lossy().replace('\\', "/");
                let leaf_name = full_rel_path
                    .file_name()
                    .and_then(|n| n.to_str())
                    .map(sanitize_file_name)
                    .unwrap_or_else(|| "file.bin".to_string());

                let sender = if let Some(raw_fd) = entry.fd {
                    #[cfg(unix)]
                    {
                        let file = dup_caller_file(raw_fd)?;
                        let len = file.metadata().map(|m| m.len()).unwrap_or(0);
                        let chunk_size = if len >= 4 * 1024 * 1024 {
                            LARGE_CHUNK_SIZE
                        } else {
                            DEFAULT_CHUNK_SIZE
                        };
                        FileSender::prepare_from_file(
                            file,
                            chunk_size,
                            &leaf_name,
                            Some(batch_id.clone()),
                            Some(full_rel),
                        )?
                    }
                    #[cfg(not(unix))]
                    {
                        let _ = raw_fd;
                        return Err(FfiError::InvalidInput {
                            message: "Unix file descriptors are not supported on this platform"
                                .into(),
                        });
                    }
                } else if let Some(ref fpath) = entry.file_path {
                    if fpath.trim().is_empty() {
                        return Err(FfiError::InvalidInput {
                            message: format!("empty file_path for folder entry '{full_rel}'"),
                        });
                    }
                    let len = std::fs::metadata(fpath).map(|m| m.len()).unwrap_or(0);
                    let chunk_size = if len >= 4 * 1024 * 1024 {
                        LARGE_CHUNK_SIZE
                    } else {
                        DEFAULT_CHUNK_SIZE
                    };
                    FileSender::prepare_with_relative_path(
                        fpath,
                        chunk_size,
                        Some(batch_id.clone()),
                        Some(full_rel),
                    )?
                } else {
                    return Err(FfiError::InvalidInput {
                        message: format!(
                            "folder entry '{}' must provide either fd or file_path",
                            entry.relative_path
                        ),
                    });
                };

                total_bytes = total_bytes.saturating_add(sender.manifest.file_size);
                manifests.push(sender.manifest.clone());
                senders.push(sender);
            }
            Ok(())
        })();

        if let Err(err) = prepare_res {
            if let Ok(mut guard) = self.state.lock() {
                Self::push_transfer_failed_locked(
                    &mut guard,
                    &self.next_event_id,
                    &device_id,
                    Some(route_id.clone()),
                    &prep_id,
                    Some(&prep_id),
                    &display_root,
                    "outbound",
                    &err.to_string(),
                    false,
                );
            }
            return Err(err);
        }

        let batch = BatchManifest {
            batch_id,
            total_files: manifests.len() as u32,
            total_bytes,
            files: manifests,
        };
        let label = format!("{display_root} ({} files)", batch.total_files);
        self.send_batch_impl(device_id, route_id, conn, batch, senders, label, Some(prep_id))
    }

    pub fn send_photo_batch(
        &self,
        device_id: String,
        file_paths: Vec<String>,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let (route_id, conn) = self.require_files_route(&device_id)?;
        let count = file_paths.len();
        let prep_label = format!("Photo Batch ({count} items)");
        let prep_id = new_prep_id();
        self.push_batch_preparing(&device_id, &route_id, &prep_id, &prep_label);
        let paths: Vec<PathBuf> = file_paths.into_iter().map(PathBuf::from).collect();
        let (batch, senders) = match prepare_batch(&paths, DEFAULT_CHUNK_SIZE) {
            Ok(pair) => pair,
            Err(e) => {
                if let Ok(mut guard) = self.state.lock() {
                    Self::push_transfer_failed_locked(
                        &mut guard,
                        &self.next_event_id,
                        &device_id,
                        Some(route_id.clone()),
                        &prep_id,
                        Some(&prep_id),
                        &prep_label,
                        "outbound",
                        &e.to_string(),
                        false,
                    );
                }
                return Err(e.into());
            }
        };
        let label = format!("Photo Batch ({} items)", batch.total_files);
        self.send_batch_impl(device_id, route_id, conn, batch, senders, label, Some(prep_id))
    }

    pub fn poll_events(&self) -> Vec<CoreEvent> {
        self.state
            .lock()
            .map(|mut g| g.events.drain(..).collect())
            .unwrap_or_default()
    }

    /// Blocks until at least one event is queued, the engine stops, or `timeout_ms` elapses
    /// (capped at 60,000 ms). Sleeps in the OS futex at ~0% CPU when idle and wakes in <1 ms on
    /// any pushed event.
    pub fn wait_for_events(&self, timeout_ms: u64) -> Vec<CoreEvent> {
        let clamped_ms = timeout_ms.min(60_000);
        let Ok(mut guard) = self.state.lock() else {
            return Vec::new();
        };
        if guard.events.is_empty()
            && clamped_ms > 0
            && guard.connection_state != FfiConnectionState::Stopped
        {
            match self.event_cv.wait_timeout_while(
                guard,
                Duration::from_millis(clamped_ms),
                |g| g.events.is_empty() && g.connection_state != FfiConnectionState::Stopped,
            ) {
                Ok((g, _)) => guard = g,
                Err(poisoned) => guard = poisoned.into_inner().0,
            }
        }
        guard.events.drain(..).collect()
    }

    /// Enters low-power idle mode (e.g. Android screen off with no active transfer): gracefully
    /// closes idle QUIC peer connections so 5s per-path keepalives stop waking the mobile radio,
    /// flushes pending persistence, and leaves paired state clean for instant reconnect.
    /// No-op if any transfer or pending file offer is currently in flight.
    pub fn enter_idle_mode(&self) {
        let Ok(mut guard) = self.state.lock() else {
            return;
        };
        if !guard.active_transfer_progress.is_empty() || !guard.pending_file_offers.is_empty() {
            return;
        }
        guard.idle_mode = true;
        let conns: Vec<Connection> = guard.peer_connections.drain().map(|(_, c)| c).collect();
        for latest in guard.clipboard_latest.values_mut() {
            latest.peer_has = false;
        }
        if guard.connection_state != FfiConnectionState::Stopped {
            guard.connection_state = FfiConnectionState::Idle;
            guard.active_device_id = None;
            guard.active_route_id = None;
            guard.active_route_kind = None;
        }
        let _ = guard.sessions.flush();
        let _ = guard.routes.flush();
        drop(guard);
        for conn in conns {
            conn.close(0u32.into(), b"idle");
        }
    }

    /// Exits low-power idle mode so the app/service can immediately reconnect on screen wake or
    /// user interaction.
    pub fn exit_idle_mode(&self) {
        if let Ok(mut guard) = self.state.lock() {
            guard.idle_mode = false;
        }
    }

    pub fn connection_status(&self) -> ConnectionStatus {
        match self.state.lock() {
            Ok(g) => {
                let bound_sockets = g
                    .transport
                    .as_ref()
                    .map(|t| {
                        t.bound_sockets()
                            .into_iter()
                            .map(|s| s.to_string())
                            .collect()
                    })
                    .unwrap_or_default();
                ConnectionStatus {
                    state: g.connection_state,
                    local_node_id: g.local_node_id.clone(),
                    active_device_id: g.active_device_id.clone(),
                    active_route_id: g.active_route_id.clone(),
                    active_route_kind: g.active_route_kind,
                    bound_sockets,
                    paired_device_count: g.sessions.list_active().len() as u32,
                    last_reconnect_ms: g.last_reconnect_ms,
                }
            }
            Err(_) => ConnectionStatus {
                state: FfiConnectionState::Stopped,
                local_node_id: String::new(),
                active_device_id: None,
                active_route_id: None,
                active_route_kind: None,
                bound_sockets: vec![],
                paired_device_count: 0,
                last_reconnect_ms: None,
            },
        }
    }

    /// Runs a real embedded local `iroh` QUIC loopback self-test transferring a 16 MiB payload
    /// with per-chunk SHA-256 verification, corrupted-chunk rejection, and forced disconnect/reconnect.
    pub fn run_local_loopback_selftest(&self) -> Result<LoopbackSelftestReport, FfiError> {
        let base_dir = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.data_dir.join(format!("selftest-{}", now_unix_secs()))
        };

        let result = self.runtime.block_on(async move {
            let dir_tx = base_dir.join("tx");
            let dir_rx = base_dir.join("rx");
            let dst_dir = base_dir.join("dst");
            let ckpt_dir = base_dir.join("ckpt");
            std::fs::create_dir_all(&dir_tx)?;
            std::fs::create_dir_all(&dir_rx)?;

            let payload_bytes = 16 * 1024 * 1024usize;
            let src_file = base_dir.join("selftest_16m.bin");
            let mut buf = vec![0u8; payload_bytes];
            for (i, b) in buf.iter_mut().enumerate() {
                *b = ((i.wrapping_mul(73) ^ (i >> 7)) & 0xff) as u8;
            }
            std::fs::write(&src_file, &buf)?;

            let sender = FileSender::prepare(&src_file, LARGE_CHUNK_SIZE, None)?;
            let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx)).await?;
            let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx)).await?;
            let rx_addr = rx.endpoint_addr();
            tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)?;

            // Phase 1: Transfer full 16 MiB payload with 1 injected corrupt chunk to verify hash rejection & throughput
            let accept_h = tokio::spawn({
                let rx = rx.clone();
                let dst = dst_dir.clone();
                let ckpt = ckpt_dir.clone();
                async move {
                    let conn = rx.accept_connection().await?;
                    let out = recv_file_over_connection(&conn, &dst, &ckpt).await?;
                    let _ = conn.closed().await;
                    Ok::<_, BrimdropError>(out)
                }
            });

            let conn = tx.connect_addr(rx_addr.clone()).await?;
            let transfer_start = Instant::now();
            let send_outcome = send_file_over_connection(&conn, &sender, None, true).await?;
            let elapsed_secs = transfer_start.elapsed().as_secs_f64().max(1e-6);
            let throughput_mbps = (payload_bytes as f64 / 1_000_000.0) / elapsed_secs;
            conn.close(0u32.into(), b"selftest-drop");

            let recv_outcome = accept_h
                .await
                .map_err(|e| BrimdropError::Transport(format!("selftest accept join: {e}")))??;
            let sha256_verified = recv_outcome.completed
                && recv_outcome
                    .final_path
                    .as_ref()
                    .map(|p| {
                        brimdrop_core::transfer::hash_file_sha256(p)
                            .map(|(h, _)| hex::encode(h) == sender.manifest.file_sha256_hex)
                            .unwrap_or(false)
                    })
                    .unwrap_or(false);

            // Phase 2: Forced disconnect + fast reconnect latency test
            let accept_reconnect = tokio::spawn({
                let rx = rx.clone();
                async move {
                    if let Ok(c) = rx.accept_connection().await {
                        let _ = c.closed().await;
                    }
                }
            });
            let (conn2, reconnect_ms) = tx
                .fast_reconnect(rx_addr, Duration::from_secs(3))
                .await?;
            conn2.close(0u32.into(), b"selftest-done");
            let _ = accept_reconnect.await;

            tx.close().await;
            rx.close().await;
            let _ = std::fs::remove_dir_all(&base_dir);

            let passed =
                sha256_verified && send_outcome.rejected_corrupt_chunks == 1 && reconnect_ms < 3000;
            let summary = format!(
                "16 MiB iroh QUIC: {:.1} MB/s, reconnect {} ms, corrupt chunk rejected ({}), SHA-256 {}",
                throughput_mbps,
                reconnect_ms,
                send_outcome.rejected_corrupt_chunks,
                if sha256_verified { "PASS" } else { "FAIL" }
            );

            Ok::<LoopbackSelftestReport, BrimdropError>(LoopbackSelftestReport {
                passed,
                payload_mib: 16.0,
                throughput_mbps,
                reconnect_ms,
                sha256_verified,
                rejected_corrupt_chunks: send_outcome.rejected_corrupt_chunks,
                summary,
            })
        })?;

        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn ffi_engine_end_to_end_pairing_scopes_otp_and_selftest() {
        let dir = tempdir().unwrap();
        let engine = BrimdropEngine::new(
            dir.path().to_string_lossy().into_owned(),
            "Yash MacBook Pro".into(),
            FfiDeviceRole::MacHost,
        )
        .unwrap();

        engine.start_with_options(vec![], true).unwrap();
        let offer = engine
            .create_pairing_qr(
                300,
                vec!["192.168.1.42:54321".into()],
                Some("https://mac.tail1234.ts.net".into()),
            )
            .unwrap();
        assert!(offer.uri.starts_with("brimdrop://pair?"));

        let dev = engine
            .redeem_pairing_uri(offer.uri.clone(), "Pixel 9 Pro".into())
            .unwrap();
        // Second redemption of same one-time URI must fail!
        assert!(engine
            .redeem_pairing_uri(offer.uri, "Pixel 9 Pro".into())
            .is_err());

        // OTP notification must be blocked
        let otp_err = engine.send_notification(
            dev.device_id.clone(),
            "Messages".into(),
            "Bank OTP".into(),
            "123456".into(),
            true,
        );
        assert!(matches!(otp_err, Err(FfiError::OtpBlocked { .. })));

        // Offline control sends MUST honestly return NotConnected (no silent success)!
        assert!(matches!(
            engine.send_notification(
                dev.device_id.clone(),
                "Slack".into(),
                "Design Review".into(),
                "Starts at 2pm".into(),
                false,
            ),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.send_notification_with_id(
                dev.device_id.clone(),
                "0|com.slack|1|null|100".into(),
                "Slack".into(),
                "Design Review".into(),
                "Starts at 2pm".into(),
                false,
            ),
            Err(FfiError::NotConnected { .. })
        ));

        // Mark LAN route unreachable -> skipped & moved to end
        let routes = engine.list_routes(dev.device_id.clone());
        let lan_id = routes
            .iter()
            .find(|r| r.kind == FfiRouteKind::LanDirect)
            .unwrap()
            .route_id
            .clone();
        let probed = engine
            .record_route_probe(dev.device_id.clone(), lan_id.clone(), false, None)
            .unwrap();
        assert_eq!(probed.status, FfiRouteStatus::Skipped);
        let after_skip = engine.list_routes(dev.device_id.clone());
        assert_eq!(after_skip.last().unwrap().route_id, lan_id);

        // Verify offline control sends return NotConnected while telemetry stays Ok offline,
        // invalid inputs still return InvalidInput, and set_local_clipboard returns PendingOffline/Unchanged.
        assert!(matches!(
            engine.reply_notification(dev.device_id.clone(), "notif-1".into(), "On my way!".into()),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.dismiss_notification(dev.device_id.clone(), "notif-1".into()),
            Err(FfiError::NotConnected { .. })
        ));
        engine
            .update_device_telemetry(
                dev.device_id.clone(),
                DeviceTelemetryRecord {
                    battery_percent: 84,
                    is_charging: true,
                    network_type: "Wi-Fi 6".into(),
                    free_storage_mb: 64200,
                    updated_at_unix: 0,
                },
            )
            .unwrap();
        assert_eq!(
            engine.get_device_telemetry(dev.device_id.clone()).unwrap().battery_percent,
            84
        );
        assert!(matches!(
            engine.ring_phone(dev.device_id.clone(), 15, false),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.report_ring_state(dev.device_id.clone(), false, "timeout".into()),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.open_url(dev.device_id.clone(), "https://brimdrop.app".into()),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.open_url(dev.device_id.clone(), "javascript:alert(1)".into()),
            Err(FfiError::InvalidInput { .. })
        ));
        assert!(matches!(
            engine.send_media_control(dev.device_id.clone(), FfiMediaAction::PlayPause),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.publish_recent_media(
                dev.device_id.clone(),
                vec![RecentMediaRecord {
                    media_id: "img-42".into(),
                    file_name: "PXL_2026.jpg".into(),
                    mime_type: "image/jpeg".into(),
                    size_bytes: 3_400_000,
                    captured_at_unix: 1_700_000_000,
                    thumbnail_b64: "AAAA".into(),
                }],
            ),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.request_media_pull(dev.device_id.clone(), "img-42".into()),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.send_file(dev.device_id.clone(), "/nonexistent/not_prepared.bin".into()),
            Err(FfiError::NotConnected { .. })
        ));
        assert!(matches!(
            engine.send_clipboard(dev.device_id.clone(), "SECRET_CLIPBOARD_TOKEN_XYZ".into()),
            Err(FfiError::NotConnected { .. })
        ));
        // Second identical set_local_clipboard is Unchanged (echo/dup prevention)
        assert_eq!(
            engine
                .set_local_clipboard(
                    dev.device_id.clone(),
                    "text/plain".into(),
                    Some("SECRET_CLIPBOARD_TOKEN_XYZ".into()),
                    None,
                    1_700_000_000_000,
                )
                .unwrap(),
            FfiClipboardSyncOutcome::Unchanged
        );
        let clip_st = engine.clipboard_state(dev.device_id.clone()).unwrap();
        assert!(!clip_st.peer_in_sync);
        assert!(clip_st.origin_is_local);
        assert_eq!(clip_st.preview, "SECRET_CLIPBOARD_TOKEN_XYZ");
        // History is NOT polluted while offline
        assert_eq!(engine.clipboard_history(dev.device_id.clone()).len(), 0);
        // Persisted trusted_auto_accept + clipboard_meta survive restart
        engine.set_trusted_auto_accept(dev.device_id.clone(), false).unwrap();
        assert!(!engine.is_trusted_auto_accept(dev.device_id.clone()));
        assert!(dir.path().join("device_prefs.json").exists());
        let meta_raw = std::fs::read_to_string(dir.path().join("clipboard_meta.json")).unwrap();
        assert!(!meta_raw.contains("SECRET_CLIPBOARD_TOKEN_XYZ"));

        // Zero-PII diagnostics must NEVER contain notification bodies, clipboard secrets, or filenames!
        let diag = engine.export_diagnostics_json();
        assert!(diag.contains("\"pii_free\":true"));
        assert!(!diag.contains("SECRET_CLIPBOARD_TOKEN_XYZ"));
        assert!(!diag.contains("Starts at 2pm"));
        assert!(!diag.contains("PXL_2026.jpg"));
        assert!(!diag.contains("192.168.1.42"));

        // Run embedded real iroh loopback self-test
        let report = engine.run_local_loopback_selftest().unwrap();
        assert!(report.passed, "selftest failed: {}", report.summary);
        assert!(report.sha256_verified);
        assert!(report.reconnect_ms < 3000);

        engine.stop().unwrap();
    }

    fn wait_for_event(
        engine: &BrimdropEngine,
        kind: FfiEventKind,
        timeout: Duration,
    ) -> Option<CoreEvent> {
        let deadline = Instant::now() + timeout;
        while Instant::now() < deadline {
            for ev in engine.poll_events() {
                if ev.kind == kind {
                    return Some(ev);
                }
            }
            std::thread::sleep(Duration::from_millis(15));
        }
        None
    }

    #[test]
    fn two_live_engines_pair_sync_and_transfer_verified_file_over_iroh() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();

        let mac = BrimdropEngine::new(
            dir_mac.path().to_string_lossy().into_owned(),
            "Yash MacBook Pro".into(),
            FfiDeviceRole::MacHost,
        )
        .unwrap();
        let phone = BrimdropEngine::new(
            dir_phone.path().to_string_lossy().into_owned(),
            "Pixel 9 Pro".into(),
            FfiDeviceRole::AndroidCompanion,
        )
        .unwrap();

        mac.start_with_options(vec![], true).unwrap();
        phone.start_with_options(vec![], true).unwrap();

        // 1. Mac generates QR with auto-populated local socket hint; Phone redeems over real iroh QUIC!
        let offer = mac.create_pairing_qr(300, vec![], None).unwrap();
        assert!(offer.uri.starts_with("brimdrop://pair?"));
        let paired_mac = phone
            .redeem_pairing_uri(offer.uri.clone(), "Yash MacBook Pro".into())
            .unwrap();
        assert_eq!(paired_mac.device_id, mac.local_node_id());
        assert_eq!(phone.connection_status().state, FfiConnectionState::Connected);

        // One-time token reuse over live iroh MUST be rejected by Mac!
        assert!(matches!(
            phone.redeem_pairing_uri(offer.uri, "Duplicate".into()),
            Err(FfiError::PairingError { .. })
        ));

        let mac_paired_ev = wait_for_event(&mac, FfiEventKind::DevicePaired, Duration::from_secs(2))
            .expect("Mac should receive DevicePaired event");
        let phone_id = mac_paired_ev.device_id.unwrap();
        assert_eq!(phone_id, phone.local_node_id());

        // 2. Phone -> Mac live notification (OTP still blocked locally!)
        assert!(matches!(
            phone.send_notification(
                mac.local_node_id(),
                "Messages".into(),
                "Bank OTP".into(),
                "Code 992817".into(),
                true,
            ),
            Err(FfiError::OtpBlocked { .. })
        ));
        phone
            .send_notification(
                mac.local_node_id(),
                "Signal".into(),
                "Maya".into(),
                "Coffee in 10?".into(),
                false,
            )
            .unwrap();
        let notif_ev =
            wait_for_event(&mac, FfiEventKind::NotificationReceived, Duration::from_secs(2))
                .expect("Mac should receive live notification");
        assert_eq!(notif_ev.body.as_deref(), Some("Coffee in 10?"));

        // 3. Mac -> Phone inline reply + dismiss sync
        mac.reply_notification(phone_id.clone(), "notif-1".into(), "Be right there!".into())
            .unwrap();
        let reply_ev = wait_for_event(
            &phone,
            FfiEventKind::NotificationReplyReceived,
            Duration::from_secs(2),
        )
        .expect("Phone should receive inline reply");
        assert_eq!(reply_ev.body.as_deref(), Some("Be right there!"));

        mac.dismiss_notification(phone_id.clone(), "notif-1".into())
            .unwrap();
        let dismiss_ev = wait_for_event(
            &phone,
            FfiEventKind::NotificationDismissed,
            Duration::from_secs(2),
        )
        .expect("Phone should receive dismiss sync");
        assert_eq!(dismiss_ev.title.as_deref(), Some("notif-1"));

        // 4. Phone -> Mac live battery telemetry
        phone
            .update_device_telemetry(
                mac.local_node_id(),
                DeviceTelemetryRecord {
                    battery_percent: 91,
                    is_charging: true,
                    network_type: "Wi-Fi 6E".into(),
                    free_storage_mb: 128_000,
                    updated_at_unix: 0,
                },
            )
            .unwrap();
        let telem_ev =
            wait_for_event(&mac, FfiEventKind::TelemetryUpdated, Duration::from_secs(2))
                .expect("Mac should receive battery telemetry");
        assert_eq!(telem_ev.body.as_deref(), Some("Wi-Fi 6E"));
        assert_eq!(
            mac.get_device_telemetry(phone_id.clone())
                .unwrap()
                .battery_percent,
            91
        );

        // 5. Mac -> Phone Find My Phone ring, Media remote, safe URL (+ malicious URL rejection)
        mac.ring_phone(phone_id.clone(), 12, false).unwrap();
        wait_for_event(&phone, FfiEventKind::RingPhoneRequested, Duration::from_secs(2))
            .expect("Phone should receive RingPhone");

        mac.send_media_control(phone_id.clone(), FfiMediaAction::Next)
            .unwrap();
        let media_ev = wait_for_event(
            &phone,
            FfiEventKind::MediaControlRequested,
            Duration::from_secs(2),
        )
        .expect("Phone should receive MediaControl");
        assert_eq!(media_ev.title.as_deref(), Some("next"));

        assert!(matches!(
            mac.open_url(phone_id.clone(), "javascript:alert(1)".into()),
            Err(FfiError::InvalidInput { .. })
        ));
        mac.open_url(phone_id.clone(), "https://brimdrop.app/docs".into())
            .unwrap();
        let url_ev = wait_for_event(&phone, FfiEventKind::OpenUrlRequested, Duration::from_secs(2))
            .expect("Phone should receive OpenUrl");
        assert_eq!(url_ev.body.as_deref(), Some("https://brimdrop.app/docs"));

        // 6. Mac -> Phone real 2 MiB file transfer via send_file(), verified into <phone>/Received/
        let src_file = src_dir.path().join("demo_photo_2m.bin");
        let payload: Vec<u8> = (0..2 * 1024 * 1024usize)
            .map(|i| ((i.wrapping_mul(53) ^ (i >> 4)) & 0xff) as u8)
            .collect();
        std::fs::write(&src_file, &payload).unwrap();

        let receipt = mac
            .send_file(phone_id.clone(), src_file.to_string_lossy().into_owned())
            .unwrap();
        assert!(receipt.delivered, "file transfer must be delivered live");
        assert_eq!(receipt.file_size, payload.len() as u64);

        let file_ev = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(5))
            .expect("Phone accept loop must emit FileReceived");
        assert_eq!(file_ev.title.as_deref(), Some("demo_photo_2m.bin"));
        let saved_path = PathBuf::from(file_ev.body.expect("saved_path in event body"));
        assert!(
            saved_path.starts_with(PathBuf::from(phone.received_files_dir())),
            "file must be saved inside received_files_dir"
        );
        assert_eq!(std::fs::read(&saved_path).unwrap(), payload);
        let meta: serde_json::Value =
            serde_json::from_str(file_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(meta["verified"], serde_json::json!(true));
        assert_eq!(meta["sha256_hex"], serde_json::json!(receipt.sha256_hex));

        // 6b. Mac -> Phone real 5 MiB 4-stripe parallel transfer + instant 0-byte verified dedup re-send
        let big_file = src_dir.path().join("camera_clip_5m.mp4");
        let big_payload: Vec<u8> = (0..5 * 1024 * 1024usize)
            .map(|i| ((i.wrapping_mul(29) ^ (i >> 6)) & 0xff) as u8)
            .collect();
        std::fs::write(&big_file, &big_payload).unwrap();

        let big_receipt = mac
            .send_file(phone_id.clone(), big_file.to_string_lossy().into_owned())
            .unwrap();
        assert!(big_receipt.delivered, "5 MiB striped transfer must be delivered live");
        let big_ev = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(5))
            .expect("Phone accept loop must emit FileReceived for 4-stripe transfer");
        assert_eq!(big_ev.title.as_deref(), Some("camera_clip_5m.mp4"));
        let big_saved = PathBuf::from(big_ev.body.expect("saved_path for 5 MiB file"));
        assert_eq!(std::fs::read(&big_saved).unwrap(), big_payload);
        let big_meta: serde_json::Value =
            serde_json::from_str(big_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(big_meta["striped"], serde_json::json!(true));

        // Re-send identical 5 MiB file -> instant 0-byte verified dedup completes cleanly without duplicating
        let dedup_receipt = mac
            .send_file(phone_id.clone(), big_file.to_string_lossy().into_owned())
            .unwrap();
        assert!(dedup_receipt.delivered);
        assert_eq!(dedup_receipt.transfer_id, big_receipt.transfer_id);
        let dedup_ev = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(5))
            .expect("Dedup transfer must emit FileReceived");
        assert_eq!(dedup_ev.body.as_deref(), Some(big_saved.to_string_lossy().as_ref()));

        // 6c. Mac -> Phone direct folder drop preserving nested subdirectory structure over QUIC
        let drop_folder = src_dir.path().join("DesignKit");
        std::fs::create_dir_all(drop_folder.join("Icons")).unwrap();
        std::fs::write(drop_folder.join("README.txt"), b"Brimdrop Folder Drop").unwrap();
        std::fs::write(drop_folder.join("Icons/mark.svg"), b"<svg/>").unwrap();
        let folder_receipt = mac
            .send_folder(phone_id.clone(), drop_folder.to_string_lossy().into_owned())
            .unwrap();
        assert_eq!(folder_receipt.total_files, 2);
        assert_eq!(folder_receipt.delivered_files, 2);
        assert_eq!(folder_receipt.corrupt_files, 0);
        // Both files were ACKed by send_folder; drain FileReceived events (possibly batched in one poll)
        let mut received_folder_events = 0usize;
        let deadline = Instant::now() + Duration::from_secs(5);
        while received_folder_events < 2 && Instant::now() < deadline {
            for ev in phone.poll_events() {
                if ev.kind == FfiEventKind::FileReceived {
                    received_folder_events += 1;
                }
            }
            if received_folder_events < 2 {
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        assert_eq!(received_folder_events, 2, "Both folder files must emit FileReceived");
        let phone_recv_root = PathBuf::from(phone.received_files_dir());
        assert_eq!(
            std::fs::read(phone_recv_root.join("DesignKit/README.txt")).unwrap(),
            b"Brimdrop Folder Drop"
        );
        assert_eq!(
            std::fs::read(phone_recv_root.join("DesignKit/Icons/mark.svg")).unwrap(),
            b"<svg/>"
        );

        // 6d. Zero-config mDNS LAN route refresh (accepts RFC1918, rejects public IP)
        let lan_route = mac
            .refresh_lan_route(phone_id.clone(), "192.168.42.19:54321".into())
            .unwrap();
        assert_eq!(lan_route.kind, FfiRouteKind::LanDirect);
        assert_eq!(lan_route.endpoint, "192.168.42.19:54321");
        assert!(mac
            .refresh_lan_route(phone_id.clone(), "8.8.8.8:54321".into())
            .is_err());

        // 7. Explicit connect_device reconnect & zero-PII diagnostics check
        let active_route = phone.connect_device(mac.local_node_id()).unwrap();
        assert_eq!(active_route.status, FfiRouteStatus::Active);
        let diag = phone.export_diagnostics_json();
        assert!(diag.contains("\"pii_free\":true"));
        assert!(!diag.contains("Coffee in 10?"));
        assert!(!diag.contains("Be right there!"));
        assert!(!diag.contains("demo_photo_2m.bin"));

        // 8. Revocation blocks subsequent operations
        mac.revoke_device(phone_id.clone()).unwrap();
        assert!(mac
            .ring_phone(phone_id, 5, false)
            .is_err());

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    fn pair_two_engines(
        dir_mac: &std::path::Path,
        dir_phone: &std::path::Path,
    ) -> (Arc<BrimdropEngine>, Arc<BrimdropEngine>, String, String) {
        let mac = BrimdropEngine::new(
            dir_mac.to_string_lossy().into_owned(),
            "Test Mac".into(),
            FfiDeviceRole::MacHost,
        )
        .unwrap();
        let phone = BrimdropEngine::new(
            dir_phone.to_string_lossy().into_owned(),
            "Test Phone".into(),
            FfiDeviceRole::AndroidCompanion,
        )
        .unwrap();
        mac.start_with_options(vec![], true).unwrap();
        phone.start_with_options(vec![], true).unwrap();
        let offer = mac.create_pairing_qr(300, vec![], None).unwrap();
        phone
            .redeem_pairing_uri(offer.uri, "Test Mac".into())
            .unwrap();
        let ev = wait_for_event(&mac, FfiEventKind::DevicePaired, Duration::from_secs(3))
            .expect("Mac should receive DevicePaired");
        let phone_id = ev.device_id.unwrap();
        let mac_id = mac.local_node_id();
        // Drain initial events
        let _ = mac.poll_events();
        let _ = phone.poll_events();
        (mac, phone, mac_id, phone_id)
    }

    #[test]
    fn two_engines_ring_state_and_notification_id_roundtrip() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let (mac, phone, mac_id, _phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        // Phone reports RingState(false, "timeout") -> Mac emits RingStateChanged
        phone
            .report_ring_state(mac_id.clone(), false, "timeout".into())
            .unwrap();
        let ring_ev = wait_for_event(&mac, FfiEventKind::RingStateChanged, Duration::from_secs(3))
            .expect("Mac must receive RingStateChanged");
        let meta: serde_json::Value =
            serde_json::from_str(ring_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(meta["ringing"], serde_json::json!(false));
        assert_eq!(meta["reason"], serde_json::json!("timeout"));

        // Phone forwards notification with explicit Android sbn.key -> Mac payload preserves it
        let sbn_key = "0|com.whatsapp|99|null|10234";
        phone
            .send_notification_with_id(
                mac_id,
                sbn_key.into(),
                "WhatsApp".into(),
                "Alex".into(),
                "See you at 5".into(),
                false,
            )
            .unwrap();
        let notif_ev =
            wait_for_event(&mac, FfiEventKind::NotificationReceived, Duration::from_secs(3))
                .expect("Mac must receive NotificationReceived");
        let nmeta: serde_json::Value =
            serde_json::from_str(notif_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(nmeta["notification_id"], serde_json::json!(sbn_key));
        assert_eq!(nmeta["app_name"], serde_json::json!("WhatsApp"));

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[test]
    fn two_engines_clipboard_echo_newer_wins_and_reconnect_reconcile() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let (mac, phone, mac_id, phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        // 1. Live send + echo prevention
        let outcome = mac
            .set_local_clipboard(
                phone_id.clone(),
                "text/plain".into(),
                Some("hello from mac".into()),
                None,
                1_000,
            )
            .unwrap();
        assert_eq!(outcome, FfiClipboardSyncOutcome::Sent);
        let rx_ev = wait_for_event(&phone, FfiEventKind::ClipboardReceived, Duration::from_secs(3))
            .expect("Phone must receive ClipboardReceived");
        assert_eq!(rx_ev.body.as_deref(), Some("hello from mac"));

        // Phone echoes same content -> Unchanged (no loop!)
        let echo = phone
            .set_local_clipboard(
                mac_id.clone(),
                "text/plain".into(),
                Some("hello from mac".into()),
                None,
                1_005,
            )
            .unwrap();
        assert_eq!(echo, FfiClipboardSyncOutcome::Unchanged);
        assert!(phone.clipboard_state(mac_id.clone()).unwrap().peer_in_sync);

        // 2. Disconnect phone -> verify Mac emits PeerDisconnected
        phone.stop().unwrap();
        let disc = wait_for_event(&mac, FfiEventKind::PeerDisconnected, Duration::from_secs(3))
            .expect("Mac must emit PeerDisconnected when phone stops");
        assert_eq!(disc.device_id.as_deref(), Some(phone_id.as_str()));
        assert_eq!(mac.connection_status().state, FfiConnectionState::Idle);

        // 3. Offline divergence: Mac sets older clip (2000), Phone restarts and sets newer clip (3000)
        assert_eq!(
            mac.set_local_clipboard(
                phone_id.clone(),
                "text/plain".into(),
                Some("older mac clip".into()),
                None,
                2_000,
            )
            .unwrap(),
            FfiClipboardSyncOutcome::PendingOffline
        );

        let phone2 = BrimdropEngine::new(
            dir_phone.path().to_string_lossy().into_owned(),
            "Test Phone".into(),
            FfiDeviceRole::AndroidCompanion,
        )
        .unwrap();
        // After restart, metadata from clipboard_meta.json keeps old text Unchanged!
        assert_eq!(
            phone2
                .set_local_clipboard(
                    mac_id.clone(),
                    "text/plain".into(),
                    Some("hello from mac".into()),
                    None,
                    1_006,
                )
                .unwrap(),
            FfiClipboardSyncOutcome::Unchanged
        );
        // Set newer clip while offline
        assert_eq!(
            phone2
                .set_local_clipboard(
                    mac_id.clone(),
                    "text/plain".into(),
                    Some("newer phone clip".into()),
                    None,
                    3_000,
                )
                .unwrap(),
            FfiClipboardSyncOutcome::PendingOffline
        );

        phone2.start_with_options(vec![], true).unwrap();
        phone2.connect_device(mac_id.clone()).unwrap();

        // Both sides emit PeerConnected and Mac converges on "newer phone clip"
        wait_for_event(&phone2, FfiEventKind::PeerConnected, Duration::from_secs(3))
            .expect("Phone2 should emit PeerConnected");
        let mac_clip =
            wait_for_event(&mac, FfiEventKind::ClipboardReceived, Duration::from_secs(3))
                .expect("Mac should receive newer clip on reconnect");
        assert_eq!(mac_clip.body.as_deref(), Some("newer phone clip"));
        assert_eq!(
            mac.clipboard_state(phone_id.clone()).unwrap().preview,
            "newer phone clip"
        );
        assert!(mac.clipboard_state(phone_id).unwrap().peer_in_sync);

        mac.stop().unwrap();
        phone2.stop().unwrap();
    }

    #[test]
    fn two_engines_auto_accept_off_decline_accept_and_send_file_fd() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let (mac, phone, _mac_id, phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        let src_file = src_dir.path().join("proposal.pdf");
        let payload = vec![0x42u8; 128 * 1024];
        std::fs::write(&src_file, &payload).unwrap();

        // Disable auto-accept on phone (and confirm persistence across engine reload)
        phone.set_trusted_auto_accept(_mac_id.clone(), false).unwrap();
        assert!(!phone.is_trusted_auto_accept(_mac_id.clone()));

        // 1. Decline flow
        let mac_c = Arc::clone(&mac);
        let pid_c = phone_id.clone();
        let path_c = src_file.to_string_lossy().into_owned();
        let send_thread = std::thread::spawn(move || mac_c.send_file(pid_c, path_c));

        let offer_ev = wait_for_event(
            &phone,
            FfiEventKind::IncomingFileOffer,
            Duration::from_secs(4),
        )
        .expect("Phone must emit IncomingFileOffer when auto-accept is OFF");
        let offer_meta: serde_json::Value =
            serde_json::from_str(offer_ev.payload_json.as_deref().unwrap()).unwrap();
        let offer_tid = offer_meta["transfer_id"].as_str().unwrap().to_string();
        assert_eq!(offer_meta["file_name"], serde_json::json!("proposal.pdf"));
        assert_eq!(offer_meta["expires_in_secs"], serde_json::json!(60));
        assert!(phone.respond_to_file_offer(offer_tid, false));

        let send_err = send_thread.join().unwrap().unwrap_err();
        assert!(
            matches!(send_err, FfiError::TransferError { ref message } if message.contains("Declined")),
            "expected Declined TransferError, got {send_err:?}"
        );
        let fail_ev = wait_for_event(&mac, FfiEventKind::TransferFailed, Duration::from_secs(3))
            .expect("Mac must emit TransferFailed on decline");
        let fail_meta: serde_json::Value =
            serde_json::from_str(fail_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(fail_meta["direction"], serde_json::json!("outbound"));
        assert_eq!(fail_meta["resumable"], serde_json::json!(false));

        // 2. Accept flow + verify FileSent payload carries transfer_id & prep_id
        let mac_c = Arc::clone(&mac);
        let pid_c = phone_id.clone();
        let path_c = src_file.to_string_lossy().into_owned();
        let send_thread = std::thread::spawn(move || mac_c.send_file(pid_c, path_c));

        let offer_ev2 = wait_for_event(
            &phone,
            FfiEventKind::IncomingFileOffer,
            Duration::from_secs(4),
        )
        .expect("Phone must emit second IncomingFileOffer");
        let offer_meta2: serde_json::Value =
            serde_json::from_str(offer_ev2.payload_json.as_deref().unwrap()).unwrap();
        let offer_tid2 = offer_meta2["transfer_id"].as_str().unwrap().to_string();
        assert!(phone.respond_to_file_offer(offer_tid2, true));

        let receipt = send_thread.join().unwrap().unwrap();
        assert!(receipt.delivered);
        let sent_ev = wait_for_event(&mac, FfiEventKind::FileSent, Duration::from_secs(3))
            .expect("Mac must emit FileSent");
        let sent_meta: serde_json::Value =
            serde_json::from_str(sent_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(sent_meta["transfer_id"], serde_json::json!(receipt.transfer_id));
        assert!(sent_meta["prep_id"].as_str().unwrap().starts_with("prep-"));
        assert_eq!(sent_meta["direction"], serde_json::json!("outbound"));

        let recv_ev = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(4))
            .expect("Phone must emit FileReceived after accept");
        let saved = PathBuf::from(recv_ev.body.unwrap());
        assert_eq!(std::fs::read(saved).unwrap(), payload);

        // 3. send_file_fd (zero-staging-copy Unix FD send)
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            phone.set_trusted_auto_accept(_mac_id, true).unwrap();
            let fd_file = std::fs::File::open(&src_file).unwrap();
            let fd_receipt = mac
                .send_file_fd(phone_id, fd_file.as_raw_fd(), "saf_picked.pdf".into())
                .unwrap();
            assert!(fd_receipt.delivered);
            assert_eq!(fd_receipt.file_name, "saf_picked.pdf");
            let fd_ev = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(4))
                .expect("Phone must receive file sent via send_file_fd");
            assert_eq!(fd_ev.title.as_deref(), Some("saf_picked.pdf"));
            assert_eq!(std::fs::read(fd_ev.body.unwrap()).unwrap(), payload);
        }

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[test]
    fn two_engines_inbound_interrupt_emits_transfer_failed_and_progress_coalesces() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let (mac, phone, _mac_id, phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        // Interrupt a real 1 MiB file mid-transfer by sending only 1 of 4 chunks without DONE.
        let src_file = src_dir.path().join("interrupted.bin");
        std::fs::write(&src_file, vec![0x5Au8; 1024 * 1024]).unwrap();
        let sender = FileSender::prepare(&src_file, DEFAULT_CHUNK_SIZE, None).unwrap();
        let conn = {
            let guard = mac.state.lock().unwrap();
            guard.peer_connections.get(&phone_id).cloned().unwrap()
        };
        let outcome = mac
            .runtime
            .block_on(send_file_over_connection(&conn, &sender, Some(1), false))
            .unwrap();
        assert!(!outcome.completed);

        let fail_ev = wait_for_event(&phone, FfiEventKind::TransferFailed, Duration::from_secs(4))
            .expect("Phone must emit TransferFailed when inbound transfer is interrupted");
        let meta: serde_json::Value =
            serde_json::from_str(fail_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(meta["transfer_id"], serde_json::json!(sender.manifest.transfer_id));
        assert_eq!(meta["direction"], serde_json::json!("inbound"));
        assert_eq!(meta["resumable"], serde_json::json!(true));

        // Verify progress coalescing in push_event_locked: 100 updates for one tid collapse to 1,
        // and a terminal FileSent clears that queued progress event.
        {
            let mut guard = mac.state.lock().unwrap();
            guard.events.clear();
            for i in 1..=100u64 {
                BrimdropEngine::push_event_locked(
                    &mut guard,
                    &mac.next_event_id,
                    FfiEventKind::TransferProgress,
                    None,
                    None,
                    Some("big.bin".into()),
                    None,
                    Some(
                        serde_json::json!({
                            "transfer_id": "tid-coalesce",
                            "bytes_transferred": i * 1000,
                        })
                        .to_string(),
                    ),
                );
            }
            assert_eq!(guard.events.len(), 1, "TransferProgress must coalesce by transfer_id");
            BrimdropEngine::push_event_locked(
                &mut guard,
                &mac.next_event_id,
                FfiEventKind::FileSent,
                None,
                None,
                Some("big.bin".into()),
                None,
                Some(serde_json::json!({ "transfer_id": "tid-coalesce" }).to_string()),
            );
            assert_eq!(guard.events.len(), 1);
            assert_eq!(guard.events[0].kind, FfiEventKind::FileSent);
        }

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[test]
    fn wait_for_events_wakes_immediately_and_times_out_cleanly() {
        let dir = tempdir().unwrap();
        let engine = BrimdropEngine::new(
            dir.path().to_string_lossy().into_owned(),
            "Power Test Mac".into(),
            FfiDeviceRole::MacHost,
        )
        .unwrap();
        engine.start_with_options(vec![], true).unwrap();
        let _ = engine.poll_events();

        // 1. Short timeout returns empty without blocking past the bound
        let t0 = Instant::now();
        let empty = engine.wait_for_events(40);
        assert!(empty.is_empty());
        assert!(t0.elapsed() >= Duration::from_millis(30));

        // 2. Event pushed from another thread wakes a 10s waiter in well under 500ms
        let eng_clone = Arc::clone(&engine);
        let waiter = std::thread::spawn(move || {
            let start = Instant::now();
            let evs = eng_clone.wait_for_events(10_000);
            (evs, start.elapsed())
        });
        std::thread::sleep(Duration::from_millis(25));
        {
            let mut guard = engine.state.lock().unwrap();
            BrimdropEngine::push_event_locked(
                &mut guard,
                &engine.next_event_id,
                FfiEventKind::NetworkChanged,
                None,
                None,
                Some("Wake!".into()),
                None,
                None,
            );
        }
        let (evs, waited) = waiter.join().unwrap();
        assert_eq!(evs.len(), 1);
        assert_eq!(evs[0].kind, FfiEventKind::NetworkChanged);
        assert!(
            waited < Duration::from_millis(500),
            "wait_for_events should wake immediately on event push, took {waited:?}"
        );

        // 3. stop() wakes any blocked waiter immediately
        let eng_clone = Arc::clone(&engine);
        let waiter2 = std::thread::spawn(move || {
            let start = Instant::now();
            let evs = eng_clone.wait_for_events(10_000);
            (evs, start.elapsed())
        });
        std::thread::sleep(Duration::from_millis(25));
        engine.stop().unwrap();
        let (evs2, waited2) = waiter2.join().unwrap();
        assert!(evs2.iter().any(|e| e.kind == FfiEventKind::EngineStopped));
        assert!(
            waited2 < Duration::from_millis(500),
            "wait_for_events should wake immediately on stop(), took {waited2:?}"
        );
    }

    #[test]
    fn enter_and_exit_idle_mode_closes_idle_connections_without_spurious_disconnect() {
        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let (mac, phone, mac_id, _phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        assert_eq!(phone.connection_status().state, FfiConnectionState::Connected);
        phone.enter_idle_mode();
        assert_eq!(phone.connection_status().state, FfiConnectionState::Idle);
        // Phone itself should NOT emit spurious PeerDisconnected errors when entering idle mode
        assert!(
            !phone
                .poll_events()
                .iter()
                .any(|e| e.kind == FfiEventKind::PeerDisconnected),
            "enter_idle_mode must not emit spurious PeerDisconnected locally"
        );
        // Reconnecting after exit_idle_mode works cleanly
        phone.exit_idle_mode();
        phone.connect_device(mac_id).unwrap();
        assert_eq!(phone.connection_status().state, FfiConnectionState::Connected);

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn four_stripe_pread_send_file_fd_large_file_sha256_verified() {
        use std::io::{Seek, SeekFrom};
        use std::os::fd::AsRawFd;

        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let (mac, phone, mac_id, _phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        // > 4 MiB triggers 4-stripe parallel transfer with LARGE_CHUNK_SIZE (1 MiB) + trailing partial chunk.
        let payload_len = 6 * 1024 * 1024 + 4099usize;
        let payload: Vec<u8> = (0..payload_len)
            .map(|i| ((i.wrapping_mul(97) ^ (i >> 5) ^ 0xA3) & 0xff) as u8)
            .collect();
        let src_path = src_dir.path().join("camera_4k.mp4");
        std::fs::write(&src_path, &payload).unwrap();

        // Seek caller FD to a non-zero offset to prove stateless `pread` across 4 stripes
        // neither corrupts offsets nor depends on /proc/self/fd re-opens.
        let mut fd_file = std::fs::File::open(&src_path).unwrap();
        fd_file.seek(SeekFrom::Start(999_999)).unwrap();

        let receipt = phone
            .send_file_fd(mac_id, fd_file.as_raw_fd(), "camera_4k.mp4".into())
            .unwrap();
        assert!(receipt.delivered, "6 MiB 4-stripe FD send must succeed");
        assert_eq!(receipt.file_size, payload_len as u64);
        assert_eq!(receipt.file_name, "camera_4k.mp4");

        // Caller's FD remains open and untouched at its original seek offset.
        assert_eq!(fd_file.stream_position().unwrap(), 999_999);

        let recv_ev = wait_for_event(&mac, FfiEventKind::FileReceived, Duration::from_secs(6))
            .expect("Mac must receive 4-stripe FD file");
        let meta: serde_json::Value =
            serde_json::from_str(recv_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(meta["striped"], serde_json::json!(true));
        assert_eq!(meta["verified"], serde_json::json!(true));
        assert_eq!(meta["sha256_hex"], serde_json::json!(receipt.sha256_hex));
        // Single non-folder file must NOT carry a bogus null relative_path key.
        assert!(meta.get("relative_path").is_none());

        let saved_path = PathBuf::from(recv_ev.body.unwrap());
        assert_eq!(std::fs::read(&saved_path).unwrap(), payload);

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn auto_accept_off_waits_5s_without_premature_failure_emits_waiting_phase_and_clean_decline() {
        use std::os::fd::AsRawFd;

        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let (mac, phone, mac_id, phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        // Disable auto-accept on Mac (Android -> Mac manual accept scenario).
        mac.set_trusted_auto_accept(phone_id, false).unwrap();

        let payload_len = 5 * 1024 * 1024 + 512usize;
        let payload: Vec<u8> = (0..payload_len)
            .map(|i| ((i.wrapping_mul(41) ^ (i >> 6)) & 0xff) as u8)
            .collect();
        let src_path = src_dir.path().join("delayed_accept.bin");
        std::fs::write(&src_path, &payload).unwrap();

        // 1. Wait 5.5s on Mac before accepting -> phone MUST emit waiting_for_accept,
        // MUST NOT fail prematurely, and MUST complete with SHA-256 verification!
        let phone_c = Arc::clone(&phone);
        let mac_id_c = mac_id.clone();
        let src_c = src_path.clone();
        let send_thread = std::thread::spawn(move || {
            let f = std::fs::File::open(&src_c).unwrap();
            phone_c.send_file_fd(mac_id_c, f.as_raw_fd(), "delayed_accept.bin".into())
        });

        let offer_ev = wait_for_event(
            &mac,
            FfiEventKind::IncomingFileOffer,
            Duration::from_secs(4),
        )
        .expect("Mac must emit IncomingFileOffer");
        let offer_meta: serde_json::Value =
            serde_json::from_str(offer_ev.payload_json.as_deref().unwrap()).unwrap();
        let offer_tid = offer_meta["transfer_id"].as_str().unwrap().to_string();

        // Verify phone emitted waiting_for_accept phase right after sending the offer.
        let mut saw_waiting = false;
        let wait_check_deadline = Instant::now() + Duration::from_secs(3);
        while !saw_waiting && Instant::now() < wait_check_deadline {
            for ev in phone.poll_events() {
                assert_ne!(
                    ev.kind,
                    FfiEventKind::TransferFailed,
                    "Phone must NOT fail while waiting for Mac accept: {ev:?}"
                );
                if ev.kind == FfiEventKind::TransferProgress {
                    if let Some(p) = ev.payload_json.as_deref() {
                        if let Ok(v) = serde_json::from_str::<serde_json::Value>(p) {
                            if v["phase"] == serde_json::json!("waiting_for_accept") {
                                saw_waiting = true;
                                assert!(
                                    ev.body.as_deref().unwrap_or("").contains("Waiting for"),
                                    "waiting_for_accept body should mention Waiting for, got {:?}",
                                    ev.body
                                );
                            }
                        }
                    }
                }
            }
            if !saw_waiting {
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        assert!(
            saw_waiting,
            "Phone must emit TransferProgress with phase=waiting_for_accept"
        );

        // Hold Mac decision for 5.5 seconds — verify phone stays healthy with zero failures.
        let hold_until = Instant::now() + Duration::from_millis(5500);
        while Instant::now() < hold_until {
            for ev in phone.poll_events() {
                assert_ne!(
                    ev.kind,
                    FfiEventKind::TransferFailed,
                    "Premature TransferFailed during 5.5s accept wait: {ev:?}"
                );
            }
            std::thread::sleep(Duration::from_millis(100));
        }

        // Now accept on Mac -> transfer completes cleanly with SHA-256 match!
        assert!(mac.respond_to_file_offer(offer_tid, true));
        let receipt = send_thread.join().unwrap().unwrap();
        assert!(receipt.delivered);
        let recv_ev = wait_for_event(&mac, FfiEventKind::FileReceived, Duration::from_secs(8))
            .expect("Mac must emit FileReceived after delayed accept");
        assert_eq!(std::fs::read(recv_ev.body.unwrap()).unwrap(), payload);

        // Drain residual events before testing decline.
        let _ = phone.poll_events();
        let _ = mac.poll_events();

        // 2. Wait 1s then Decline on Mac -> phone gets clean "Declined by recipient" reason!
        let decline_path = src_dir.path().join("will_decline.bin");
        std::fs::write(&decline_path, vec![0x77u8; 256 * 1024]).unwrap();
        let phone_c = Arc::clone(&phone);
        let mac_id_c = mac_id.clone();
        let decline_c = decline_path.clone();
        let decline_thread = std::thread::spawn(move || {
            let f = std::fs::File::open(&decline_c).unwrap();
            phone_c.send_file_fd(mac_id_c, f.as_raw_fd(), "will_decline.bin".into())
        });

        let offer_ev2 = wait_for_event(
            &mac,
            FfiEventKind::IncomingFileOffer,
            Duration::from_secs(4),
        )
        .expect("Mac must emit second IncomingFileOffer");
        let offer_meta2: serde_json::Value =
            serde_json::from_str(offer_ev2.payload_json.as_deref().unwrap()).unwrap();
        let offer_tid2 = offer_meta2["transfer_id"].as_str().unwrap().to_string();

        std::thread::sleep(Duration::from_secs(1));
        assert!(mac.respond_to_file_offer(offer_tid2, false));

        let send_err = decline_thread.join().unwrap().unwrap_err();
        assert!(
            matches!(
                send_err,
                FfiError::TransferError { ref message } if message == "Declined by recipient"
            ),
            "expected clean 'Declined by recipient' error, got {send_err:?}"
        );
        let fail_ev = wait_for_event(&phone, FfiEventKind::TransferFailed, Duration::from_secs(4))
            .expect("Phone must emit TransferFailed on decline");
        let fail_meta: serde_json::Value =
            serde_json::from_str(fail_ev.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(
            fail_meta["reason"],
            serde_json::json!("Declined by recipient")
        );
        assert_eq!(fail_meta["resumable"], serde_json::json!(false));

        mac.stop().unwrap();
        phone.stop().unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn send_folder_entries_unix_fd_and_hybrid_preserves_nested_paths_and_emits_progress() {
        use std::os::fd::AsRawFd;

        let dir_mac = tempdir().unwrap();
        let dir_phone = tempdir().unwrap();
        let src_dir = tempdir().unwrap();
        let (mac, phone, mac_id, phone_id) = pair_two_engines(dir_mac.path(), dir_phone.path());

        let f1_path = src_dir.path().join("file1.bin");
        let f2_path = src_dir.path().join("notes.txt");
        let f3_path = src_dir.path().join("clip.dat");
        let f1_bytes: Vec<u8> = (0..512 * 1024usize).map(|i| (i.wrapping_mul(17) & 0xff) as u8).collect();
        let f2_bytes = b"Kyoto itinerary: Fushimi Inari at sunrise".to_vec();
        let f3_bytes: Vec<u8> = (0..128 * 1024usize).map(|i| (i.wrapping_mul(31) & 0xff) as u8).collect();
        std::fs::write(&f1_path, &f1_bytes).unwrap();
        std::fs::write(&f2_path, &f2_bytes).unwrap();
        std::fs::write(&f3_path, &f3_bytes).unwrap();

        // 1. Strict path-traversal validation blocks unsafe relative paths!
        for bad_rel in ["../escape.txt", "/etc/passwd", "sub/../../evil.bin", "C:/Windows/win.ini"] {
            let err = phone
                .send_folder_entries(
                    mac_id.clone(),
                    "TripAlbum".into(),
                    vec![FfiFolderFileEntry {
                        relative_path: bad_rel.into(),
                        file_path: Some(f2_path.to_string_lossy().into_owned()),
                        fd: None,
                    }],
                )
                .expect_err("unsafe relative_path must be rejected");
            assert!(
                matches!(err, FfiError::InvalidInput { .. }),
                "expected InvalidInput for '{bad_rel}', got {err:?}"
            );
        }
        let _ = phone.poll_events();

        // 2. Android -> Mac: send_folder_entries using real Unix FDs + hybrid disk path!
        let f1_handle = std::fs::File::open(&f1_path).unwrap();
        let f2_handle = std::fs::File::open(&f2_path).unwrap();
        let entries = vec![
            FfiFolderFileEntry {
                relative_path: "sub/dir/file.bin".into(),
                file_path: None,
                fd: Some(f1_handle.as_raw_fd()),
            },
            FfiFolderFileEntry {
                relative_path: "notes.txt".into(),
                file_path: None,
                fd: Some(f2_handle.as_raw_fd()),
            },
            FfiFolderFileEntry {
                relative_path: "sub/media/clip.dat".into(),
                file_path: Some(f3_path.to_string_lossy().into_owned()),
                fd: None,
            },
        ];

        // Observe live outbound TransferProgress events concurrently before BatchCompleted coalesces them.
        let saw_progress = Arc::new(AtomicBool::new(false));
        let stop_poll = Arc::new(AtomicBool::new(false));
        let saw_batch_completed = Arc::new(AtomicBool::new(false));
        let phone_poller = Arc::clone(&phone);
        let saw_p = Arc::clone(&saw_progress);
        let saw_bc = Arc::clone(&saw_batch_completed);
        let stop_p = Arc::clone(&stop_poll);
        let observed_batch_ids = Arc::new(Mutex::new(Vec::<String>::new()));
        let obs_b = Arc::clone(&observed_batch_ids);
        let poll_handle = std::thread::spawn(move || {
            while !stop_p.load(Ordering::Relaxed) {
                for ev in phone_poller.poll_events() {
                    if ev.kind == FfiEventKind::TransferProgress {
                        saw_p.store(true, Ordering::Relaxed);
                    }
                    if ev.kind == FfiEventKind::BatchCompleted {
                        if let Some(bid) = ev
                            .payload_json
                            .as_deref()
                            .and_then(|p| serde_json::from_str::<serde_json::Value>(p).ok())
                            .and_then(|v| v["batch_id"].as_str().map(ToString::to_string))
                        {
                            obs_b.lock().unwrap().push(bid);
                        }
                        saw_bc.store(true, Ordering::Relaxed);
                    }
                }
                std::thread::sleep(Duration::from_millis(5));
            }
        });

        let receipt = phone
            .send_folder_entries(mac_id, "TripAlbum".into(), entries)
            .unwrap();
        std::thread::sleep(Duration::from_millis(40));
        stop_poll.store(true, Ordering::Relaxed);
        poll_handle.join().unwrap();
        for ev in phone.poll_events() {
            if ev.kind == FfiEventKind::TransferProgress {
                saw_progress.store(true, Ordering::Relaxed);
            }
            if ev.kind == FfiEventKind::BatchCompleted {
                if let Some(bid) = ev
                    .payload_json
                    .as_deref()
                    .and_then(|p| serde_json::from_str::<serde_json::Value>(p).ok())
                    .and_then(|v| v["batch_id"].as_str().map(ToString::to_string))
                {
                    observed_batch_ids.lock().unwrap().push(bid);
                }
                saw_batch_completed.store(true, Ordering::Relaxed);
            }
        }

        assert_eq!(receipt.total_files, 3);
        assert_eq!(receipt.delivered_files, 3);
        assert_eq!(receipt.corrupt_files, 0);
        assert_eq!(
            receipt.total_bytes,
            (f1_bytes.len() + f2_bytes.len() + f3_bytes.len()) as u64
        );
        assert!(
            saw_progress.load(Ordering::Relaxed),
            "send_folder_entries must emit live TransferProgress events"
        );
        assert!(
            saw_batch_completed.load(Ordering::Relaxed)
                && observed_batch_ids.lock().unwrap().contains(&receipt.batch_id),
            "Phone must emit BatchCompleted with batch_id"
        );

        // Mac must emit 3 FileReceived events, each carrying its full nested relative_path & batch_id!
        let mut received_rel_paths = std::collections::BTreeSet::new();
        let deadline = Instant::now() + Duration::from_secs(6);
        while received_rel_paths.len() < 3 && Instant::now() < deadline {
            for ev in mac.poll_events() {
                if ev.kind == FfiEventKind::FileReceived {
                    let meta: serde_json::Value =
                        serde_json::from_str(ev.payload_json.as_deref().unwrap()).unwrap();
                    assert_eq!(meta["batch_id"], serde_json::json!(receipt.batch_id));
                    let rel = meta["relative_path"]
                        .as_str()
                        .expect("FileReceived must include relative_path for folder transfers")
                        .to_string();
                    received_rel_paths.insert(rel);
                }
            }
            if received_rel_paths.len() < 3 {
                std::thread::sleep(Duration::from_millis(20));
            }
        }
        assert_eq!(
            received_rel_paths,
            [
                "TripAlbum/notes.txt".to_string(),
                "TripAlbum/sub/dir/file.bin".to_string(),
                "TripAlbum/sub/media/clip.dat".to_string(),
            ]
            .into_iter()
            .collect()
        );

        let mac_recv = PathBuf::from(mac.received_files_dir());
        assert_eq!(
            std::fs::read(mac_recv.join("TripAlbum/sub/dir/file.bin")).unwrap(),
            f1_bytes
        );
        assert_eq!(
            std::fs::read(mac_recv.join("TripAlbum/notes.txt")).unwrap(),
            f2_bytes
        );
        assert_eq!(
            std::fs::read(mac_recv.join("TripAlbum/sub/media/clip.dat")).unwrap(),
            f3_bytes
        );

        // 3. Mac -> Android: send_folder also includes relative_path & batch_id in phone's FileReceived!
        let mac_folder = src_dir.path().join("MacExport");
        std::fs::create_dir_all(mac_folder.join("Nested")).unwrap();
        std::fs::write(mac_folder.join("Nested/readme.md"), b"Hello Android").unwrap();
        let mac_receipt = mac
            .send_folder(phone_id, mac_folder.to_string_lossy().into_owned())
            .unwrap();
        assert_eq!(mac_receipt.delivered_files, 1);
        let phone_rx = wait_for_event(&phone, FfiEventKind::FileReceived, Duration::from_secs(5))
            .expect("Phone must receive Mac folder file");
        let phone_meta: serde_json::Value =
            serde_json::from_str(phone_rx.payload_json.as_deref().unwrap()).unwrap();
        assert_eq!(
            phone_meta["relative_path"],
            serde_json::json!("MacExport/Nested/readme.md")
        );
        assert_eq!(
            phone_meta["batch_id"],
            serde_json::json!(mac_receipt.batch_id)
        );
        assert_eq!(
            std::fs::read(
                PathBuf::from(phone.received_files_dir()).join("MacExport/Nested/readme.md")
            )
            .unwrap(),
            b"Hello Android"
        );

        mac.stop().unwrap();
        phone.stop().unwrap();
    }
}
