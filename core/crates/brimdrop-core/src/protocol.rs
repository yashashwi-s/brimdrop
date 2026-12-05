use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

use crate::error::{BrimdropError, Result};
use crate::pairing::{constant_time_eq, generate_random_bytes};
use crate::session::DeviceRole;
use crate::transfer::{BatchManifest, FileManifest};

/// Wire protocol version.
pub const PROTOCOL_VERSION: u16 = 1;
/// iroh QUIC ALPN identifier for Brimdrop sync protocol.
pub const BRIMDROP_ALPN: &[u8] = b"brimdrop/sync/1";
/// Maximum framed message size (8 MiB, safely accommodates 4 MiB chunks + metadata).
pub const MAX_FRAME_BYTES: usize = 8 * 1024 * 1024;

/// Versioned typed wire frames carried inside replay-protected `WireEnvelope`s.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum WireFrame {
    PairRequest {
        token: String,
        device_name: String,
        role: DeviceRole,
        lan_addrs: Vec<String>,
        tailscale_url: Option<String>,
    },
    PairAccept {
        accepted: bool,
        device_id: String,
        session_token: Option<String>,
        error: Option<String>,
        lan_addrs: Vec<String>,
        tailscale_url: Option<String>,
    },
    SessionAuth {
        session_token: String,
        device_name: String,
    },
    SessionAuthAck {
        ok: bool,
        reason: Option<String>,
    },
    NotificationEvent {
        id: String,
        app_name: String,
        title: String,
        body: String,
        timestamp_unix: u64,
        is_sensitive_otp: bool,
    },
    /// Universal clipboard item: plain text (`text/*`) or image (`image/png`, `image/jpeg`) payload.
    /// `sha256_hex` is the content digest used for loop prevention on both peers.
    ClipboardEvent {
        id: String,
        mime_type: String,
        text: Option<String>,
        payload_b64: Option<String>,
        sha256_hex: String,
        timestamp_unix: u64,
    },
    /// Inline reply typed on the Mac for a notification previously forwarded by the phone.
    NotificationReply {
        notification_id: String,
        reply_text: String,
    },
    /// Bi-directional dismiss sync for a forwarded notification.
    NotificationDismiss {
        notification_id: String,
    },
    /// Live phone telemetry (battery, charging, network, free storage).
    DeviceTelemetry {
        battery_percent: u8,
        is_charging: bool,
        network_type: String,
        free_storage_mb: u64,
        updated_at_unix: u64,
    },
    /// Find My Phone: ring at alarm volume for `duration_secs`, or stop ringing.
    RingPhone {
        duration_secs: u32,
        stop: bool,
    },
    /// 1-click URL handoff. Only `https://` and `http://` are ever accepted.
    OpenUrl {
        url: String,
    },
    /// Media playback remote control.
    MediaControl {
        action: MediaAction,
    },
    /// Recent photos strip metadata + small thumbnails published by the phone.
    RecentMediaPublish {
        items: Vec<RecentMediaEntry>,
    },
    /// Request the phone to push a specific recent media item as a file transfer.
    MediaPullRequest {
        media_id: String,
    },
    /// Authenticated acknowledgement echoing the request nonce.
    Ack {
        echoed_nonce: [u8; 16],
        ok: bool,
        error: Option<String>,
    },
    FileOffer {
        manifest: FileManifest,
    },
    FileResume {
        transfer_id: String,
        missing_chunks: Vec<u32>,
    },
    FileChunk {
        transfer_id: String,
        chunk_index: u32,
        offset: u64,
        sha256: [u8; 32],
        data: Vec<u8>,
    },
    FileAck {
        transfer_id: String,
        ok: bool,
        sha256_verified: bool,
        error: Option<String>,
    },
    BatchOffer {
        manifest: BatchManifest,
    },
    RouteAdvertise {
        lan_addrs: Vec<String>,
        tailscale_url: Option<String>,
        relay_url: Option<String>,
    },
    Ping {
        sent_at_millis: u64,
        nonce: u64,
    },
    Pong {
        echoed_sent_at_millis: u64,
        echoed_nonce: u64,
        responder_millis: u64,
    },
    // ---- v1.0.4 append-only extensions (never reorder: postcard discriminants) ----
    /// Ring status report (phone -> Mac). `reason`: `started` | `stopped_on_phone` |
    /// `stopped_from_mac` | `timeout` | `error`.
    RingState {
        ringing: bool,
        reason: String,
    },
    /// Timestamped clipboard state used for newer-wins reconciliation (supersedes `ClipboardEvent`).
    ClipboardSync {
        id: String,
        mime_type: String,
        text: Option<String>,
        payload_b64: Option<String>,
        sha256_hex: String,
        updated_at_ms: i64,
        origin_device_id: String,
    },
}

/// Media playback remote control actions.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum MediaAction {
    PlayPause,
    Next,
    Previous,
    VolumeUp,
    VolumeDown,
    Mute,
}

impl MediaAction {
    pub const fn as_str(&self) -> &'static str {
        match self {
            MediaAction::PlayPause => "play_pause",
            MediaAction::Next => "next",
            MediaAction::Previous => "previous",
            MediaAction::VolumeUp => "volume_up",
            MediaAction::VolumeDown => "volume_down",
            MediaAction::Mute => "mute",
        }
    }
}

/// One entry of the recent photos strip.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecentMediaEntry {
    pub media_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub captured_at_unix: u64,
    pub thumbnail_b64: String,
}

/// Maximum entries in one recent media strip.
pub const MAX_RECENT_MEDIA_ITEMS: usize = 60;
/// Maximum base64 thumbnail length per entry (~96 KiB of base64 text).
pub const MAX_THUMBNAIL_B64_LEN: usize = 96 * 1024;
/// Maximum decoded clipboard image payload (4 MiB).
pub const MAX_CLIPBOARD_IMAGE_BYTES: usize = 4 * 1024 * 1024;
/// Maximum clipboard text length in bytes (1 MiB).
pub const MAX_CLIPBOARD_TEXT_BYTES: usize = 1024 * 1024;
/// Maximum URL length accepted for handoff.
pub const MAX_URL_LEN: usize = 4096;
/// Maximum inline reply length in bytes.
pub const MAX_REPLY_BYTES: usize = 4096;
/// Maximum ring duration in seconds.
pub const MAX_RING_SECS: u32 = 120;

/// Strict URL handoff allowlist: only absolute `https://` or `http://` URLs with a host.
/// Rejects `javascript:`, `file:`, `data:`, `intent:`, custom schemes, credentials and control characters.
pub fn validate_open_url(raw: &str) -> Result<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > MAX_URL_LEN {
        return Err(BrimdropError::Protocol(format!(
            "URL must be 1..={MAX_URL_LEN} bytes"
        )));
    }
    if trimmed.chars().any(|c| c.is_control()) {
        return Err(BrimdropError::Protocol("URL contains control characters".into()));
    }
    let parsed = url::Url::parse(trimmed)
        .map_err(|e| BrimdropError::Protocol(format!("malformed URL: {e}")))?;
    match parsed.scheme() {
        "https" | "http" => {}
        other => {
            return Err(BrimdropError::Protocol(format!(
                "URL scheme '{other}' is not allowed (only https/http)"
            )));
        }
    }
    if parsed.host_str().map(str::is_empty).unwrap_or(true) {
        return Err(BrimdropError::Protocol("URL must include a host".into()));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(BrimdropError::Protocol("URL must not embed credentials".into()));
    }
    Ok(parsed.into())
}

/// Validates a recent media strip (size caps keep frames well under `MAX_FRAME_BYTES`).
pub fn validate_recent_media(items: &[RecentMediaEntry]) -> Result<()> {
    if items.len() > MAX_RECENT_MEDIA_ITEMS {
        return Err(BrimdropError::Protocol(format!(
            "recent media strip exceeds {MAX_RECENT_MEDIA_ITEMS} items"
        )));
    }
    for item in items {
        if item.media_id.trim().is_empty() || item.media_id.len() > 256 {
            return Err(BrimdropError::Protocol("invalid media_id".into()));
        }
        if item.thumbnail_b64.len() > MAX_THUMBNAIL_B64_LEN {
            return Err(BrimdropError::Protocol(format!(
                "thumbnail for {} exceeds {MAX_THUMBNAIL_B64_LEN} bytes",
                item.media_id
            )));
        }
        if !item.mime_type.starts_with("image/") && !item.mime_type.starts_with("video/") {
            return Err(BrimdropError::Protocol(format!(
                "unsupported recent media mime type '{}'",
                item.mime_type
            )));
        }
    }
    Ok(())
}

/// Replay-protected, session-authenticated wire envelope.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WireEnvelope {
    pub version: u16,
    pub device_id: String,
    pub seq: u64,
    pub nonce: [u8; 16],
    pub timestamp_unix: u64,
    /// Keyed SHA-256 commitment over `(session_token, version, device_id, seq, nonce, timestamp_unix, frame_bytes)`.
    /// Zeroed for unauthenticated `PairRequest`/`PairAccept` frames prior to session establishment.
    pub session_mac: [u8; 32],
    pub frame: WireFrame,
}

impl WireEnvelope {
    pub fn compute_mac(
        session_token: &str,
        version: u16,
        device_id: &str,
        seq: u64,
        nonce: &[u8; 16],
        timestamp_unix: u64,
        frame: &WireFrame,
    ) -> Result<[u8; 32]> {
        let frame_bytes = postcard::to_allocvec(frame)
            .map_err(|e| BrimdropError::Protocol(format!("encode frame for mac: {e}")))?;
        let mut hasher = Sha256::new();
        hasher.update(b"brimdrop-envelope-mac-v1");
        hasher.update(session_token.as_bytes());
        hasher.update(version.to_be_bytes());
        hasher.update(device_id.as_bytes());
        hasher.update(seq.to_be_bytes());
        hasher.update(nonce);
        hasher.update(timestamp_unix.to_be_bytes());
        hasher.update(&frame_bytes);
        Ok(hasher.finalize().into())
    }

    /// Constructs a replay-protected, MAC-authenticated envelope for an established session.
    pub fn seal(
        device_id: String,
        session_token: &str,
        seq: u64,
        timestamp_unix: u64,
        frame: WireFrame,
    ) -> Result<Self> {
        let nonce = generate_random_bytes::<16>()?;
        let session_mac = Self::compute_mac(
            session_token,
            PROTOCOL_VERSION,
            &device_id,
            seq,
            &nonce,
            timestamp_unix,
            &frame,
        )?;
        Ok(Self {
            version: PROTOCOL_VERSION,
            device_id,
            seq,
            nonce,
            timestamp_unix,
            session_mac,
            frame,
        })
    }

    /// Constructs an unauthenticated bootstrap envelope (for `PairRequest` / `PairAccept`).
    pub fn unauthenticated(device_id: String, seq: u64, timestamp_unix: u64, frame: WireFrame) -> Result<Self> {
        let nonce = generate_random_bytes::<16>()?;
        Ok(Self {
            version: PROTOCOL_VERSION,
            device_id,
            seq,
            nonce,
            timestamp_unix,
            session_mac: [0u8; 32],
            frame,
        })
    }

    /// Verifies protocol version and keyed session MAC in constant time.
    pub fn verify_mac(&self, session_token: &str) -> Result<()> {
        if self.version != PROTOCOL_VERSION {
            return Err(BrimdropError::Protocol(format!(
                "unsupported wire protocol version {}",
                self.version
            )));
        }
        let expected = Self::compute_mac(
            session_token,
            self.version,
            &self.device_id,
            self.seq,
            &self.nonce,
            self.timestamp_unix,
            &self.frame,
        )?;
        if !constant_time_eq(&self.session_mac, &expected) {
            return Err(BrimdropError::SessionAuthFailed(
                "wire envelope MAC verification failed".into(),
            ));
        }
        Ok(())
    }

    pub fn to_bytes(&self) -> Result<Vec<u8>> {
        let bytes = postcard::to_allocvec(self)
            .map_err(|e| BrimdropError::Protocol(format!("serialize envelope: {e}")))?;
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(BrimdropError::Protocol(format!(
                "envelope exceeds max frame size ({} > {})",
                bytes.len(),
                MAX_FRAME_BYTES
            )));
        }
        Ok(bytes)
    }

    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(BrimdropError::Protocol(format!(
                "incoming frame exceeds max size ({} > {})",
                bytes.len(),
                MAX_FRAME_BYTES
            )));
        }
        postcard::from_bytes(bytes)
            .map_err(|e| BrimdropError::Protocol(format!("deserialize envelope: {e}")))
    }
}

/// Explicit OTP-redaction guard: Android 13+/15 blocks sensitive OTP notifications for non-companion apps.
/// Brimdrop strictly honors this by refusing to forward any notification marked `is_sensitive_otp == true`
/// or carrying Android's sensitive OTP redaction marker.
pub fn enforce_otp_policy(title: &str, body: &str, is_sensitive_otp: bool) -> Result<()> {
    if is_sensitive_otp {
        return Err(BrimdropError::OtpNotificationBlocked);
    }
    let combined = format!("{title} {body}").to_ascii_lowercase();
    if combined.contains("sensitive notification content hidden") {
        return Err(BrimdropError::OtpNotificationBlocked);
    }
    Ok(())
}

/// Writes a length-prefixed postcard frame (`[u32 BE len][payload]`) to an async stream.
pub async fn write_framed<W: AsyncWrite + Unpin>(writer: &mut W, payload: &[u8]) -> Result<()> {
    if payload.len() > MAX_FRAME_BYTES {
        return Err(BrimdropError::Protocol(format!(
            "frame size {} exceeds max {}",
            payload.len(),
            MAX_FRAME_BYTES
        )));
    }
    let len_be = (payload.len() as u32).to_be_bytes();
    writer
        .write_all(&len_be)
        .await
        .map_err(|e| BrimdropError::Transport(format!("write frame length: {e}")))?;
    writer
        .write_all(payload)
        .await
        .map_err(|e| BrimdropError::Transport(format!("write frame payload: {e}")))?;
    Ok(())
}

/// Reads a length-prefixed postcard frame (`[u32 BE len][payload]`) from an async stream.
pub async fn read_framed<R: AsyncRead + Unpin>(reader: &mut R) -> Result<Vec<u8>> {
    let mut len_buf = [0u8; 4];
    reader
        .read_exact(&mut len_buf)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read frame length: {e}")))?;
    let len = u32::from_be_bytes(len_buf) as usize;
    if len == 0 || len > MAX_FRAME_BYTES {
        return Err(BrimdropError::Protocol(format!(
            "invalid incoming frame length {len} (max {MAX_FRAME_BYTES})"
        )));
    }
    let mut buf = vec![0u8; len];
    reader
        .read_exact(&mut buf)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read frame payload: {e}")))?;
    Ok(buf)
}

pub async fn write_envelope<W: AsyncWrite + Unpin>(
    writer: &mut W,
    envelope: &WireEnvelope,
) -> Result<()> {
    let bytes = envelope.to_bytes()?;
    write_framed(writer, &bytes).await
}

pub async fn read_envelope<R: AsyncRead + Unpin>(reader: &mut R) -> Result<WireEnvelope> {
    let bytes = read_framed(reader).await?;
    WireEnvelope::from_bytes(&bytes)
}

/// Reads a length-prefixed `WireEnvelope` after the caller has already read and inspected
/// the first byte of the 4-byte big-endian length prefix (`0x00` for valid frames `<= 8 MiB`)
/// to demux control envelopes from binary file transfer streams (`0x01`).
pub async fn read_envelope_after_first_byte<R: AsyncRead + Unpin>(
    first_byte: u8,
    reader: &mut R,
) -> Result<WireEnvelope> {
    let mut rest = [0u8; 3];
    reader
        .read_exact(&mut rest)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read frame length remainder: {e}")))?;
    let len = u32::from_be_bytes([first_byte, rest[0], rest[1], rest[2]]) as usize;
    if len == 0 || len > MAX_FRAME_BYTES {
        return Err(BrimdropError::Protocol(format!(
            "invalid incoming frame length {len} (max {MAX_FRAME_BYTES})"
        )));
    }
    let mut buf = vec![0u8; len];
    reader
        .read_exact(&mut buf)
        .await
        .map_err(|e| BrimdropError::Transport(format!("read frame payload: {e}")))?;
    WireEnvelope::from_bytes(&buf)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn envelope_roundtrip_and_mac_tamper_rejection() {
        let frame = WireFrame::ClipboardEvent {
            id: "clip-1".into(),
            mime_type: "text/plain".into(),
            text: Some("https://brimdrop.app".into()),
            payload_b64: None,
            sha256_hex: hex::encode(Sha256::digest(b"https://brimdrop.app")),
            timestamp_unix: 1_700_000_000,
        };
        let env = WireEnvelope::seal(
            "dev-1".into(),
            "super-secret-session-token",
            42,
            1_700_000_000,
            frame,
        )
        .unwrap();

        let encoded = env.to_bytes().unwrap();
        let mut decoded = WireEnvelope::from_bytes(&encoded).unwrap();
        decoded
            .verify_mac("super-secret-session-token")
            .expect("valid MAC");
        assert!(decoded.verify_mac("wrong-token").is_err());

        // Tamper with seq -> MAC must fail
        decoded.seq = 43;
        assert!(decoded.verify_mac("super-secret-session-token").is_err());
    }

    #[test]
    fn open_url_strict_scheme_allowlist() {
        assert!(validate_open_url("https://brimdrop.app/docs").is_ok());
        assert!(validate_open_url("http://192.168.1.10:8080/health").is_ok());
        assert!(validate_open_url("javascript:alert(1)").is_err());
        assert!(validate_open_url("file:///etc/passwd").is_err());
        assert!(validate_open_url("data:text/html,<script>alert(1)</script>").is_err());
        assert!(validate_open_url("https://user:pass@example.com").is_err());
        assert!(validate_open_url("intent://scan/#Intent;end").is_err());
    }

    #[test]
    fn otp_guard_blocks_sensitive_notifications() {
        assert!(matches!(
            enforce_otp_policy("Bank", "Code: 123456", true),
            Err(BrimdropError::OtpNotificationBlocked)
        ));
        assert!(matches!(
            enforce_otp_policy("Messages", "Sensitive notification content hidden", false),
            Err(BrimdropError::OtpNotificationBlocked)
        ));
        assert!(enforce_otp_policy("Slack", "Standup starts in 5 min", false).is_ok());
    }
}
