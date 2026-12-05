use std::collections::{BTreeSet, HashMap, VecDeque};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use iroh::endpoint::Connection;
use iroh::{EndpointAddr, EndpointId, RelayUrl, TransportAddr};
use sha2::{Digest, Sha256};
use brimdrop_core::error::BrimdropError;
use brimdrop_core::pairing::{now_unix_secs, PairingPayload, PairingStore, DEFAULT_PAIRING_TTL_SECS};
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
    prepare_batch, prepare_folder, FileSender, DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE,
};
use brimdrop_core::transport::{
    load_or_generate_secret_key, read_striped_offer_header, read_striped_worker_transfer_id,
    recv_file_on_stream_after_tag, recv_file_striped_with_workers, recv_file_over_connection,
    send_batch_over_connection, send_file_over_connection,
    send_file_over_connection_with_controls, send_file_striped_over_connection_with_controls,
    IrohTransport, TransferProgressCallback, TransportConfig, CONTROL_STREAM_PRIORITY,
    WIRE_TAG_OFFER, WIRE_TAG_STRIPED_OFFER, WIRE_TAG_STRIPED_WORKER,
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
}

#[derive(uniffi::Object)]
pub struct BrimdropEngine {
    runtime: tokio::runtime::Runtime,
    state: Arc<Mutex<EngineState>>,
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
        if state.events.len() >= MAX_EVENT_QUEUE {
            state.events.pop_front();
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
                        let dirs = {
                            let guard = match state_clone.lock() {
                                Ok(g) => g,
                                Err(_) => return,
                            };
                            if guard.sessions.get_active(&remote_clone).is_err() {
                                return;
                            }
                            if let Ok(rid) = Self::resolve_active_route_id(&guard, &remote_clone) {
                                if guard
                                    .routes
                                    .check_permission(&remote_clone, &rid, ScopeKind::Files)
                                    .is_err()
                                {
                                    return;
                                }
                            }
                            (
                                guard.data_dir.join("Received"),
                                guard.data_dir.join("Checkpoints"),
                            )
                        };

                        let Ok((stripe_count, manifest)) =
                            read_striped_offer_header(&mut recv).await
                        else {
                            return;
                        };
                        let tid = manifest.transfer_id.clone();
                        let (w_tx, w_rx) = tokio::sync::mpsc::channel(stripe_count.max(1));
                        if let Ok(mut map) = workers_map.lock() {
                            map.insert(tid.clone(), w_tx);
                        }

                        let res = recv_file_striped_with_workers(
                            send,
                            recv,
                            stripe_count,
                            manifest,
                            w_rx,
                            &dirs.0,
                            &dirs.1,
                        )
                        .await;
                        if let Ok(mut map) = workers_map.lock() {
                            map.remove(&tid);
                        }

                        match res {
                            Ok(outcome) if outcome.completed => {
                                let saved_path_str = outcome
                                    .final_path
                                    .as_ref()
                                    .map(|p| p.to_string_lossy().into_owned())
                                    .unwrap_or_default();
                                let payload_json = serde_json::json!({
                                    "transfer_id": outcome.manifest.transfer_id,
                                    "file_name": outcome.manifest.file_name,
                                    "file_size": outcome.manifest.file_size,
                                    "sha256_hex": outcome.manifest.file_sha256_hex,
                                    "saved_path": saved_path_str,
                                    "verified": true,
                                    "striped": true,
                                })
                                .to_string();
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
                            Ok(_) => {}
                            Err(e) => {
                                tracing::warn!(remote = %remote_clone, error = %e, "incoming striped file receive failed");
                            }
                        }
                        return;
                    }

                    // Demux single-stream binary file transfer streams (0x01) from WireEnvelopes (0x00).
                    if first[0] == WIRE_TAG_OFFER {
                        let dirs = {
                            let guard = match state_clone.lock() {
                                Ok(g) => g,
                                Err(_) => return,
                            };
                            if guard.sessions.get_active(&remote_clone).is_err() {
                                return;
                            }
                            if let Ok(rid) = Self::resolve_active_route_id(&guard, &remote_clone) {
                                if guard
                                    .routes
                                    .check_permission(&remote_clone, &rid, ScopeKind::Files)
                                    .is_err()
                                {
                                    return;
                                }
                            }
                            (
                                guard.data_dir.join("Received"),
                                guard.data_dir.join("Checkpoints"),
                            )
                        };

                        match recv_file_on_stream_after_tag(send, recv, &dirs.0, &dirs.1).await {
                            Ok(outcome) if outcome.completed => {
                                let saved_path_str = outcome
                                    .final_path
                                    .as_ref()
                                    .map(|p| p.to_string_lossy().into_owned())
                                    .unwrap_or_default();
                                let payload_json = serde_json::json!({
                                    "transfer_id": outcome.manifest.transfer_id,
                                    "file_name": outcome.manifest.file_name,
                                    "file_size": outcome.manifest.file_size,
                                    "sha256_hex": outcome.manifest.file_sha256_hex,
                                    "saved_path": saved_path_str,
                                    "verified": true,
                                })
                                .to_string();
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
                            Ok(_) => {}
                            Err(e) => {
                                tracing::warn!(remote = %remote_clone, error = %e, "incoming file receive failed");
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
                                                        None,
                                                    );
                                                }
                                                None
                                            }
                                            WireFrame::ClipboardEvent {
                                                id,
                                                mime_type,
                                                text,
                                                payload_b64,
                                                sha256_hex,
                                                timestamp_unix,
                                            } => {
                                                let hist = guard
                                                    .clipboard_history
                                                    .entry(remote_clone.clone())
                                                    .or_default();
                                                if hist.len() >= 10 {
                                                    hist.pop_front();
                                                }
                                                hist.push_back(ClipboardHistoryRecord {
                                                    id: id.clone(),
                                                    mime_type: mime_type.clone(),
                                                    text: text.clone(),
                                                    payload_b64: payload_b64.clone(),
                                                    sha256_hex: sha256_hex.clone(),
                                                    timestamp_unix: *timestamp_unix,
                                                });
                                                let payload_json = serde_json::json!({
                                                    "id": id,
                                                    "mime_type": mime_type,
                                                    "sha256_hex": sha256_hex,
                                                    "has_binary": payload_b64.is_some(),
                                                })
                                                .to_string();
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter_clone,
                                                    FfiEventKind::ClipboardReceived,
                                                    Some(remote_clone.clone()),
                                                    None,
                                                    Some("Clipboard Sync".into()),
                                                    text.clone()
                                                        .or_else(|| Some(format!("[{mime_type}]"))),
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

        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| FfiError::TransportError {
                message: format!("failed to create tokio runtime: {e}"),
            })?;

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
            trusted_auto_accept: HashMap::new(),
            active_transfer_cancels: HashMap::new(),
            active_transfer_progress: HashMap::new(),
            started_at_unix: now_unix_secs(),
            reconnect_samples_ms: Vec::new(),
        };

        Ok(Arc::new(Self {
            runtime,
            state: Arc::new(Mutex::new(state)),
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
                    guard.peer_connections.insert(device_id.clone(), conn);
                    guard.connection_state = FfiConnectionState::Connected;
                    guard.active_device_id = Some(device_id.clone());
                    guard.active_route_id = Some(active_entry.route_id.clone());
                    guard.active_route_kind = Some(active_entry.kind.into());
                    Self::record_reconnect_sample_locked(&mut guard, elapsed_ms);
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
            guard.peer_connections.insert(session.device_id.clone(), conn);
            guard.connection_state = FfiConnectionState::Connected;
            Self::record_reconnect_sample_locked(&mut guard, elapsed_ms);
            if let Some(rid) = guard.active_route_id.clone() {
                let _ = guard.routes.set_active_route(
                    &session.device_id,
                    &rid,
                    Some(elapsed_ms as f64),
                    now,
                );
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
        // Explicit OTP guard: Android blocks sensitive OTP notifications; Brimdrop strictly refuses to forward them.
        enforce_otp_policy(&title, &body, is_sensitive_otp)?;

        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Notifications)?;

            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let now = now_unix_secs();
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now,
                WireFrame::NotificationEvent {
                    id: format!("notif-{seq}"),
                    app_name: app_name.clone(),
                    title: title.clone(),
                    body: body.clone(),
                    timestamp_unix: now,
                    is_sensitive_otp: false,
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::NotificationSent,
                Some(device_id.clone()),
                Some(route_id),
                Some(format!("{app_name}: {title}")),
                Some(body),
                None,
            );
            (env, conn_opt)
        };

        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "notif")?;
        }
        Ok(())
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
        let mut hasher = Sha256::new();
        hasher.update(mime_type.as_bytes());
        if let Some(ref t) = text {
            hasher.update(t.as_bytes());
        }
        if let Some(ref b) = payload_b64 {
            hasher.update(b.as_bytes());
        }
        let sha256_hex = hex::encode(hasher.finalize());

        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Clipboard)?;

            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let now = now_unix_secs();
            let clip_id = format!("clip-{seq}");
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now,
                WireFrame::ClipboardEvent {
                    id: clip_id.clone(),
                    mime_type: mime_type.clone(),
                    text: text.clone(),
                    payload_b64: payload_b64.clone(),
                    sha256_hex: sha256_hex.clone(),
                    timestamp_unix: now,
                },
            )?;
            let hist = guard.clipboard_history.entry(device_id.clone()).or_default();
            if hist.len() >= 10 {
                hist.pop_front();
            }
            hist.push_back(ClipboardHistoryRecord {
                id: clip_id,
                mime_type: mime_type.clone(),
                text: text.clone(),
                payload_b64,
                sha256_hex,
                timestamp_unix: now,
            });
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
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
            (env, conn_opt)
        };

        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "clipboard")?;
        }
        Ok(())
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
        if notification_id.trim().is_empty() || reply_text.trim().is_empty() || reply_text.len() > MAX_REPLY_BYTES {
            return Err(FfiError::InvalidInput {
                message: "invalid notification_id or reply_text".into(),
            });
        }
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Notifications)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::NotificationReply {
                    notification_id: notification_id.clone(),
                    reply_text: reply_text.clone(),
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "reply")?;
        }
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
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Notifications)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::NotificationDismiss {
                    notification_id: notification_id.clone(),
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "dismiss")?;
        }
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
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            guard.telemetry.insert(device_id.clone(), clamped.clone());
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
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "telemetry")?;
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
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::RingPhone {
                    duration_secs: clamped_secs,
                    stop,
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "ring")?;
        }
        Ok(())
    }

    pub fn open_url(&self, device_id: String, url: String) -> Result<String, FfiError> {
        let safe_url = validate_open_url(&url).map_err(|e| FfiError::InvalidInput {
            message: e.to_string(),
        })?;
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::OpenUrl {
                    url: safe_url.clone(),
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "url")?;
        }
        Ok(safe_url)
    }

    pub fn send_media_control(
        &self,
        device_id: String,
        action: FfiMediaAction,
    ) -> Result<(), FfiError> {
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::MediaControl {
                    action: action.into(),
                },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "media")?;
        }
        Ok(())
    }

    pub fn publish_recent_media(
        &self,
        device_id: String,
        items: Vec<RecentMediaRecord>,
    ) -> Result<(), FfiError> {
        let entries: Vec<RecentMediaEntry> = items.iter().cloned().map(RecentMediaEntry::from).collect();
        validate_recent_media(&entries).map_err(|e| FfiError::InvalidInput {
            message: e.to_string(),
        })?;
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Files)?;
            guard.recent_media.insert(device_id.clone(), items);
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::RecentMediaPublish { items: entries },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "recent_media")?;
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
        let (envelope, conn_opt) = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Files)?;
            let (seq, session_token) = guard.sessions.next_outgoing_seq(&device_id)?;
            let env = WireEnvelope::seal(
                guard.local_node_id.clone(),
                &session_token,
                seq,
                now_unix_secs(),
                WireFrame::MediaPullRequest { media_id },
            )?;
            let conn_opt = guard.peer_connections.get(&device_id).cloned();
            (env, conn_opt)
        };
        if let Some(conn) = conn_opt {
            self.dispatch_control_envelope(conn, envelope, "media_pull")?;
        }
        Ok(())
    }

    pub fn set_trusted_auto_accept(&self, device_id: String, enabled: bool) -> Result<(), FfiError> {
        let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
            message: "engine mutex poisoned".into(),
        })?;
        guard.sessions.get_active(&device_id)?;
        guard.trusted_auto_accept.insert(device_id, enabled);
        Ok(())
    }

    pub fn is_trusted_auto_accept(&self, device_id: String) -> bool {
        self.state
            .lock()
            .ok()
            .and_then(|g| g.trusted_auto_accept.get(&device_id).copied())
            .unwrap_or(true)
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
        let (route_id, conn_opt) = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Files)?;
            (route_id, guard.peer_connections.get(&device_id).cloned())
        };

        let file_len = std::fs::metadata(&file_path).map(|m| m.len()).unwrap_or(0);
        let chunk_size = if file_len >= 4 * 1024 * 1024 {
            LARGE_CHUNK_SIZE
        } else {
            DEFAULT_CHUNK_SIZE
        };
        let sender = FileSender::prepare(&file_path, chunk_size, None)?;
        let transfer_id = sender.manifest.transfer_id.clone();
        let file_name = sender.manifest.file_name.clone();
        let total_bytes = sender.manifest.file_size;

        let cancel_flag = Arc::new(AtomicBool::new(false));
        if let Ok(mut guard) = self.state.lock() {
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
        }

        let state_cb = Arc::clone(&self.state);
        let counter_cb = Arc::clone(&self.next_event_id);
        let tid_cb = transfer_id.clone();
        let dev_cb = device_id.clone();
        let route_cb = route_id.clone();
        let fname_cb = file_name.clone();
        let progress_cb: TransferProgressCallback = Arc::new(move |done, total, mbps| {
            let remaining_mib = total.saturating_sub(done) as f64 / (1024.0 * 1024.0);
            let eta_secs = if mbps > 0.01 {
                (remaining_mib / mbps).ceil() as u64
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
                    "file_name": fname_cb,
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

        let delivered = if let Some(conn) = conn_opt {
            let send_res = if file_len >= 4 * 1024 * 1024 {
                self.runtime
                    .block_on(send_file_striped_over_connection_with_controls(
                        &conn,
                        &sender,
                        4,
                        None,
                        false,
                        Some(Arc::clone(&cancel_flag)),
                        Some(progress_cb),
                    ))
            } else {
                self.runtime
                    .block_on(send_file_over_connection_with_controls(
                        &conn,
                        &sender,
                        None,
                        false,
                        Some(Arc::clone(&cancel_flag)),
                        Some(progress_cb),
                    ))
            };
            if let Ok(mut guard) = self.state.lock() {
                guard.active_transfer_cancels.remove(&transfer_id);
                guard.active_transfer_progress.remove(&transfer_id);
            }
            let outcome = send_res?;
            outcome.completed
        } else {
            if let Ok(mut guard) = self.state.lock() {
                guard.active_transfer_cancels.remove(&transfer_id);
                guard.active_transfer_progress.remove(&transfer_id);
            }
            false
        };

        let was_cancelled = cancel_flag.load(Ordering::Relaxed);
        if let Ok(mut guard) = self.state.lock() {
            if was_cancelled && !delivered {
                Self::push_event_locked(
                    &mut guard,
                    &self.next_event_id,
                    FfiEventKind::TransferCancelled,
                    Some(device_id),
                    Some(route_id.clone()),
                    Some(sender.manifest.file_name.clone()),
                    Some("Transfer paused — checkpoint retained for instant resume".into()),
                    Some(
                        serde_json::json!({
                            "transfer_id": sender.manifest.transfer_id,
                            "file_name": sender.manifest.file_name,
                        })
                        .to_string(),
                    ),
                );
            } else {
                Self::push_event_locked(
                    &mut guard,
                    &self.next_event_id,
                    FfiEventKind::FileSent,
                    Some(device_id),
                    Some(route_id.clone()),
                    Some(sender.manifest.file_name.clone()),
                    Some(format!(
                        "{} bytes (SHA-256 {}...)",
                        sender.manifest.file_size,
                        &sender.manifest.file_sha256_hex[..12]
                    )),
                    None,
                );
            }
        }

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
    /// directory tree (skipping symlinks & `.DS_Store`, strictly blocking path traversal).
    pub fn send_folder(
        &self,
        device_id: String,
        folder_path: String,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let (route_id, conn_opt) = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Files)?;
            (route_id, guard.peer_connections.get(&device_id).cloned())
        };

        let (batch, senders) = prepare_folder(&folder_path, DEFAULT_CHUNK_SIZE)?;

        let (delivered_files, corrupt_files) = if let Some(conn) = conn_opt {
            let summary = self
                .runtime
                .block_on(send_batch_over_connection(&conn, &batch, &senders, 6))?;
            (summary.files_completed, summary.corrupt_files)
        } else {
            (0, 0)
        };

        if let Ok(mut guard) = self.state.lock() {
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::BatchCompleted,
                Some(device_id),
                Some(route_id.clone()),
                Some(format!("Folder {} transferred", batch.batch_id)),
                Some(format!(
                    "{} files, {} bytes",
                    batch.total_files, batch.total_bytes
                )),
                None,
            );
        }

        Ok(BatchTransferReceipt {
            batch_id: batch.batch_id,
            total_files: batch.total_files,
            total_bytes: batch.total_bytes,
            delivered_files,
            corrupt_files,
            route_id,
        })
    }

    pub fn send_photo_batch(
        &self,
        device_id: String,
        file_paths: Vec<String>,
    ) -> Result<BatchTransferReceipt, FfiError> {
        let (route_id, conn_opt) = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.sessions.get_active(&device_id)?;
            let route_id = Self::resolve_active_route_id(&guard, &device_id)?;
            guard
                .routes
                .check_permission(&device_id, &route_id, ScopeKind::Files)?;
            (route_id, guard.peer_connections.get(&device_id).cloned())
        };

        let paths: Vec<PathBuf> = file_paths.into_iter().map(PathBuf::from).collect();
        let (batch, senders) = prepare_batch(&paths, DEFAULT_CHUNK_SIZE)?;

        let (delivered_files, corrupt_files) = if let Some(conn) = conn_opt {
            let summary = self
                .runtime
                .block_on(send_batch_over_connection(&conn, &batch, &senders, 6))?;
            (summary.files_completed, summary.corrupt_files)
        } else {
            (0, 0)
        };

        if let Ok(mut guard) = self.state.lock() {
            Self::push_event_locked(
                &mut guard,
                &self.next_event_id,
                FfiEventKind::BatchCompleted,
                Some(device_id),
                Some(route_id.clone()),
                Some(format!("Batch {} prepared", batch.batch_id)),
                Some(format!(
                    "{} files, {} bytes",
                    batch.total_files, batch.total_bytes
                )),
                None,
            );
        }

        Ok(BatchTransferReceipt {
            batch_id: batch.batch_id,
            total_files: batch.total_files,
            total_bytes: batch.total_bytes,
            delivered_files,
            corrupt_files,
            route_id,
        })
    }

    pub fn poll_events(&self) -> Vec<CoreEvent> {
        self.state
            .lock()
            .map(|mut g| g.events.drain(..).collect())
            .unwrap_or_default()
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
            let throughput_mbps = (payload_bytes as f64 / (1024.0 * 1024.0)) / elapsed_secs;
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

        // Non-OTP notification succeeds
        engine
            .send_notification(
                dev.device_id.clone(),
                "Slack".into(),
                "Design Review".into(),
                "Starts at 2pm".into(),
                false,
            )
            .unwrap();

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

        // Verify killer features: inline reply, dismiss, battery telemetry, ring phone, safe open_url,
        // media control, recent photos strip, clipboard history, trusted auto-accept, and zero-PII diagnostics!
        engine
            .reply_notification(dev.device_id.clone(), "notif-1".into(), "On my way!".into())
            .unwrap();
        engine
            .dismiss_notification(dev.device_id.clone(), "notif-1".into())
            .unwrap();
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
        engine.ring_phone(dev.device_id.clone(), 15, false).unwrap();
        assert_eq!(
            engine.open_url(dev.device_id.clone(), "https://brimdrop.app".into()).unwrap(),
            "https://brimdrop.app/"
        );
        assert!(engine
            .open_url(dev.device_id.clone(), "javascript:alert(1)".into())
            .is_err());
        engine
            .send_media_control(dev.device_id.clone(), FfiMediaAction::PlayPause)
            .unwrap();
        engine
            .publish_recent_media(
                dev.device_id.clone(),
                vec![RecentMediaRecord {
                    media_id: "img-42".into(),
                    file_name: "PXL_2026.jpg".into(),
                    mime_type: "image/jpeg".into(),
                    size_bytes: 3_400_000,
                    captured_at_unix: 1_700_000_000,
                    thumbnail_b64: "AAAA".into(),
                }],
            )
            .unwrap();
        assert_eq!(engine.list_recent_media(dev.device_id.clone()).len(), 1);
        engine
            .request_media_pull(dev.device_id.clone(), "img-42".into())
            .unwrap();
        engine
            .send_clipboard(dev.device_id.clone(), "SECRET_CLIPBOARD_TOKEN_XYZ".into())
            .unwrap();
        assert_eq!(engine.clipboard_history(dev.device_id.clone()).len(), 1);
        engine.set_trusted_auto_accept(dev.device_id.clone(), true).unwrap();
        assert!(engine.is_trusted_auto_accept(dev.device_id.clone()));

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
}
