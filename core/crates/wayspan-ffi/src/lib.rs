use std::collections::{HashMap, VecDeque};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::str::FromStr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use wayspan_core::error::WayspanError;
use wayspan_core::pairing::{now_unix_secs, PairingPayload, PairingStore, DEFAULT_PAIRING_TTL_SECS};
use wayspan_core::protocol::{
    enforce_otp_policy, read_envelope, validate_open_url, validate_recent_media, write_envelope,
    MediaAction, RecentMediaEntry, WireEnvelope, WireFrame, MAX_CLIPBOARD_IMAGE_BYTES,
    MAX_CLIPBOARD_TEXT_BYTES, MAX_REPLY_BYTES, MAX_RING_SECS,
};
use sha2::{Digest, Sha256};
use wayspan_core::route::{RouteEntry, RouteKind, RouteManager, RouteStatus};
use wayspan_core::session::{DeviceRole, DeviceSession, RoutePermissions, ScopeKind, SessionStore};
use wayspan_core::transfer::{
    prepare_batch, FileSender, DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE,
};
use wayspan_core::transport::{
    load_or_generate_secret_key, recv_file_over_connection, send_batch_over_connection,
    send_file_over_connection, IrohTransport, TransportConfig,
};
use iroh::endpoint::Connection;
use iroh::EndpointId;

uniffi::setup_scaffolding!();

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

impl From<WayspanError> for FfiError {
    fn from(err: WayspanError) -> Self {
        match err {
            WayspanError::PairingTokenExpired
            | WayspanError::PairingTokenAlreadyUsed
            | WayspanError::PairingTokenInvalid
            | WayspanError::InvalidPairingUri(_) => FfiError::PairingError {
                message: err.to_string(),
            },
            WayspanError::SessionNotFound(_)
            | WayspanError::SessionRevoked(_)
            | WayspanError::SessionAuthFailed(_)
            | WayspanError::ReplayRejected { .. }
            | WayspanError::TimestampSkewRejected { .. } => FfiError::SessionError {
                message: err.to_string(),
            },
            WayspanError::PermissionDenied { .. } => FfiError::PermissionDenied {
                message: err.to_string(),
            },
            WayspanError::OtpNotificationBlocked => FfiError::OtpBlocked {
                message: err.to_string(),
            },
            WayspanError::RouteNotFound(_)
            | WayspanError::InvalidRouteUrl(_)
            | WayspanError::NoAvailableRoute(_) => FfiError::RouteError {
                message: err.to_string(),
            },
            WayspanError::TransferNotFound(_)
            | WayspanError::ChunkHashMismatch { .. }
            | WayspanError::FileHashMismatch { .. }
            | WayspanError::InvalidChunkIndex { .. }
            | WayspanError::TransferIncomplete { .. } => FfiError::TransferError {
                message: err.to_string(),
            },
            WayspanError::Protocol(_) | WayspanError::Transport(_) => FfiError::TransportError {
                message: err.to_string(),
            },
            WayspanError::Storage(_) | WayspanError::Io(_) => FfiError::StorageError {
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
    started_at_unix: u64,
    reconnect_samples_ms: Vec<u64>,
}

#[derive(uniffi::Object)]
pub struct WayspanEngine {
    runtime: tokio::runtime::Runtime,
    state: Arc<Mutex<EngineState>>,
    next_event_id: Arc<AtomicU64>,
}

impl WayspanEngine {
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

    fn handle_incoming_connection(
        conn: Connection,
        state: Arc<Mutex<EngineState>>,
        counter: Arc<AtomicU64>,
    ) {
        tokio::spawn(async move {
            let remote_id = conn.remote_id().to_string();
            loop {
                let (mut send, mut recv) = match conn.accept_bi().await {
                    Ok(pair) => pair,
                    Err(_) => break,
                };
                let env = match read_envelope(&mut recv).await {
                    Ok(e) => e,
                    Err(_) => continue,
                };

                let response = {
                    let mut guard = match state.lock() {
                        Ok(g) => g,
                        Err(_) => break,
                    };
                    let now = now_unix_secs();
                    match &env.frame {
                        WireFrame::PairRequest {
                            token,
                            device_name,
                            role,
                            lan_addrs,
                            tailscale_url,
                        } => match guard.pairing.redeem(token, &remote_id, now) {
                            Ok(rec) => match guard.sessions.create_session(
                                remote_id.clone(),
                                device_name.clone(),
                                *role,
                                rec.default_permissions,
                                None,
                                now,
                            ) {
                                Ok(sess) => {
                                    let _ = guard.routes.register_device_routes(
                                        &sess.device_id,
                                        lan_addrs,
                                        tailscale_url.as_deref(),
                                        None,
                                        rec.default_permissions,
                                    );
                                    guard
                                        .peer_connections
                                        .insert(sess.device_id.clone(), conn.clone());
                                    Self::push_event_locked(
                                        &mut guard,
                                        &counter,
                                        FfiEventKind::DevicePaired,
                                        Some(sess.device_id.clone()),
                                        None,
                                        Some(device_name.clone()),
                                        Some("Paired over iroh QUIC".into()),
                                        None,
                                    );
                                    let local_id = guard.local_node_id.clone();
                                    let bound: Vec<String> = guard
                                        .transport
                                        .as_ref()
                                        .map(|t| {
                                            t.bound_sockets()
                                                .into_iter()
                                                .map(|s| s.to_string())
                                                .collect()
                                        })
                                        .unwrap_or_default();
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
                                            device_id: remote_id.clone(),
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
                                        device_id: remote_id.clone(),
                                        session_token: None,
                                        error: Some(e.to_string()),
                                        lan_addrs: vec![],
                                        tailscale_url: None,
                                    },
                                )
                                .ok()
                            }
                        },
                        _ => {
                            // Verify session token MAC + replay window for all non-pairing frames!
                            let token_opt = guard
                                .sessions
                                .get_active(&remote_id)
                                .ok()
                                .map(|s| s.session_token.clone());
                            if let Some(session_token) = token_opt {
                                if env.verify_mac(&session_token).is_ok()
                                    && guard
                                        .sessions
                                        .validate_incoming_packet(
                                            &remote_id,
                                            env.seq,
                                            env.nonce,
                                            env.timestamp_unix,
                                            now,
                                        )
                                        .is_ok()
                                {
                                    guard
                                        .peer_connections
                                        .insert(remote_id.clone(), conn.clone());
                                    match &env.frame {
                                        WireFrame::NotificationEvent {
                                            app_name,
                                            title,
                                            body,
                                            is_sensitive_otp,
                                            ..
                                        } => {
                                            if enforce_otp_policy(title, body, *is_sensitive_otp)
                                                .is_ok()
                                            {
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter,
                                                    FfiEventKind::NotificationReceived,
                                                    Some(remote_id.clone()),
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
                                                .entry(remote_id.clone())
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
                                                &counter,
                                                FfiEventKind::ClipboardReceived,
                                                Some(remote_id.clone()),
                                                None,
                                                Some("Clipboard Sync".into()),
                                                text.clone().or_else(|| Some(format!("[{mime_type}]"))),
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
                                                &counter,
                                                FfiEventKind::NotificationReplyReceived,
                                                Some(remote_id.clone()),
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
                                                &counter,
                                                FfiEventKind::NotificationDismissed,
                                                Some(remote_id.clone()),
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
                                            guard.telemetry.insert(remote_id.clone(), rec.clone());
                                            let payload_json = serde_json::json!({
                                                "battery_percent": rec.battery_percent,
                                                "is_charging": rec.is_charging,
                                                "network_type": rec.network_type,
                                                "free_storage_mb": rec.free_storage_mb,
                                            })
                                            .to_string();
                                            Self::push_event_locked(
                                                &mut guard,
                                                &counter,
                                                FfiEventKind::TelemetryUpdated,
                                                Some(remote_id.clone()),
                                                None,
                                                Some(format!("{}%{}", rec.battery_percent, if rec.is_charging { " ⚡" } else { "" })),
                                                Some(rec.network_type),
                                                Some(payload_json),
                                            );
                                            None
                                        }
                                        WireFrame::RingPhone { duration_secs, stop } => {
                                            let payload_json = serde_json::json!({
                                                "duration_secs": duration_secs,
                                                "stop": stop,
                                            })
                                            .to_string();
                                            Self::push_event_locked(
                                                &mut guard,
                                                &counter,
                                                FfiEventKind::RingPhoneRequested,
                                                Some(remote_id.clone()),
                                                None,
                                                Some(if *stop { "Stop Ringing".into() } else { "Find My Phone".into() }),
                                                Some(format!("{duration_secs}s")),
                                                Some(payload_json),
                                            );
                                            None
                                        }
                                        WireFrame::OpenUrl { url } => {
                                            if let Ok(safe_url) = validate_open_url(url) {
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter,
                                                    FfiEventKind::OpenUrlRequested,
                                                    Some(remote_id.clone()),
                                                    None,
                                                    Some("Open URL".into()),
                                                    Some(safe_url.clone()),
                                                    Some(serde_json::json!({ "url": safe_url }).to_string()),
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
                                                &counter,
                                                FfiEventKind::MediaControlRequested,
                                                Some(remote_id.clone()),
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
                                                guard.recent_media.insert(remote_id.clone(), converted);
                                                Self::push_event_locked(
                                                    &mut guard,
                                                    &counter,
                                                    FfiEventKind::RecentMediaUpdated,
                                                    Some(remote_id.clone()),
                                                    None,
                                                    Some(format!("{count} recent photos")),
                                                    None,
                                                    Some(serde_json::json!({ "count": count }).to_string()),
                                                );
                                            }
                                            None
                                        }
                                        WireFrame::MediaPullRequest { media_id } => {
                                            Self::push_event_locked(
                                                &mut guard,
                                                &counter,
                                                FfiEventKind::MediaPullRequested,
                                                Some(remote_id.clone()),
                                                None,
                                                Some(media_id.clone()),
                                                None,
                                                Some(serde_json::json!({ "media_id": media_id }).to_string()),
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
                                                .get(&remote_id)
                                                .map(|s| s.default_permissions)
                                                .unwrap_or_default();
                                            let _ = guard.routes.learn_addresses(
                                                &remote_id,
                                                lan_addrs,
                                                tailscale_url.as_deref(),
                                                relay_url.as_deref(),
                                                perms,
                                            );
                                            Self::push_event_locked(
                                                &mut guard,
                                                &counter,
                                                FfiEventKind::RouteUpdated,
                                                Some(remote_id.clone()),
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
                                                        wayspan_core::pairing::now_unix_millis(),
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
                    let _ = write_envelope(&mut send, &reply).await;
                    let _ = send.finish();
                }
            }
        });
    }
}

#[uniffi::export]
impl WayspanEngine {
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
            started_at_unix: now_unix_secs(),
            reconnect_samples_ms: Vec::new(),
        };

        Ok(Arc::new(Self {
            runtime,
            state: Arc::new(Mutex::new(state)),
            next_event_id: Arc::new(AtomicU64::new(0)),
        }))
    }

    pub fn start(&self) -> Result<(), FfiError> {
        let data_dir = {
            let guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            if guard.transport.is_some() {
                return Ok(());
            }
            guard.data_dir.clone()
        };

        let cfg = TransportConfig::local_direct(&data_dir);
        let transport = self.runtime.block_on(IrohTransport::bind(&cfg))?;
        let node_id = transport.node_id().to_string();

        let state_arc = Arc::clone(&self.state);
        let counter_arc = Arc::clone(&self.next_event_id);
        let accept_transport = transport.clone();

        let accept_task = self.runtime.spawn(async move {
            loop {
                match accept_transport.accept_connection().await {
                    Ok(conn) => {
                        Self::handle_incoming_connection(
                            conn,
                            Arc::clone(&state_arc),
                            Arc::clone(&counter_arc),
                        );
                    }
                    Err(_) => break,
                }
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
            Some("Wayspan Core Started".into()),
            Some(format!("iroh node {node_id}")),
            None,
        );
        Ok(())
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
                Some("Wayspan Core Stopped".into()),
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
        let transport = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.routes.on_network_changed()?;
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
            guard.transport.clone()
        };

        if let Some(t) = transport {
            self.runtime.block_on(t.notify_network_change());
        }
        Ok(())
    }

    pub fn notify_system_wake(&self) -> Result<(), FfiError> {
        let started = Instant::now();
        let transport = {
            let mut guard = self.state.lock().map_err(|_| FfiError::TransportError {
                message: "engine mutex poisoned".into(),
            })?;
            guard.routes.on_network_changed()?;
            guard.connection_state = FfiConnectionState::Reconnecting;
            guard.transport.clone()
        };

        if let Some(t) = transport {
            self.runtime.block_on(t.notify_network_change());
        }

        let elapsed = started.elapsed().as_millis() as u64;
        if let Ok(mut guard) = self.state.lock() {
            guard.last_reconnect_ms = Some(elapsed);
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
        let node_id = guard.local_node_id.clone();
        let device_name = guard.device_name.clone();
        let offer = guard.pairing.issue_offer(
            &node_id,
            &device_name,
            ttl,
            None,
            lan_addrs,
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
        let payload = PairingPayload::decode_uri(&uri)?;
        let now = now_unix_secs();
        if now > payload.expires_at_unix {
            return Err(WayspanError::PairingTokenExpired.into());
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
            None,
            now,
        )?;

        let routes = guard.routes.register_device_routes(
            &session.device_id,
            &payload.lan_addrs,
            payload.tailscale_url.as_deref(),
            payload.relay_url.as_deref(),
            granted_perms,
        )?;

        if let (Some(transport), Ok(ep_id)) = (
            guard.transport.as_ref(),
            EndpointId::from_str(&payload.node_id),
        ) {
            let socks: Vec<SocketAddr> = payload
                .lan_addrs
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
        // Explicit OTP guard: Android blocks sensitive OTP notifications; Wayspan strictly refuses to forward them.
        enforce_otp_policy(&title, &body, is_sensitive_otp)?;

        let (envelope, conn_opt, route_id) = {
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
                Some(route_id.clone()),
                Some(format!("{app_name}: {title}")),
                Some(body),
                None,
            );
            (env, conn_opt, route_id)
        };

        if let Some(conn) = conn_opt {
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi notif: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish notif: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
        }
        let _ = route_id;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi clipboard: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish clipboard: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi reply: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish reply: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi dismiss: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish dismiss: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi telemetry: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish telemetry: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi ring: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish ring: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi url: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish url: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi media: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish media: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi recent_media: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish recent_media: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            self.runtime.block_on(async move {
                let (mut send, _recv) = conn
                    .open_bi()
                    .await
                    .map_err(|e| WayspanError::Transport(format!("open_bi media_pull: {e}")))?;
                write_envelope(&mut send, &envelope).await?;
                send.finish()
                    .map_err(|e| WayspanError::Transport(format!("finish media_pull: {e}")))?;
                Ok::<(), WayspanError>(())
            })?;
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
            "schema": "wayspan-diagnostics-v1",
            "pii_free": true,
            "engine_version": env!("CARGO_PKG_VERSION"),
            "alpn": "wayspan/sync/1",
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

        let sender = FileSender::prepare(&file_path, DEFAULT_CHUNK_SIZE, None)?;
        let delivered = if let Some(conn) = conn_opt {
            let outcome = self
                .runtime
                .block_on(send_file_over_connection(&conn, &sender, None, false))?;
            outcome.completed
        } else {
            false
        };

        if let Ok(mut guard) = self.state.lock() {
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
                    Ok::<_, WayspanError>(out)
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
                .map_err(|e| WayspanError::Transport(format!("selftest accept join: {e}")))??;
            let sha256_verified = recv_outcome.completed
                && recv_outcome
                    .final_path
                    .as_ref()
                    .map(|p| {
                        wayspan_core::transfer::hash_file_sha256(p)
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

            Ok::<LoopbackSelftestReport, WayspanError>(LoopbackSelftestReport {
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
        let engine = WayspanEngine::new(
            dir.path().to_string_lossy().into_owned(),
            "Yash MacBook Pro".into(),
            FfiDeviceRole::MacHost,
        )
        .unwrap();

        engine.start().unwrap();
        let offer = engine
            .create_pairing_qr(
                300,
                vec!["192.168.1.42:54321".into()],
                Some("https://mac.tail1234.ts.net".into()),
            )
            .unwrap();
        assert!(offer.uri.starts_with("wayspan://pair?"));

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
            engine.open_url(dev.device_id.clone(), "https://wayspan.app".into()).unwrap(),
            "https://wayspan.app/"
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
}
