use std::collections::{HashMap, VecDeque};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use crate::error::{BrimdropError, Result};
use crate::pairing::{constant_time_eq, generate_token_b64url, now_unix_secs, sha256_bytes};

/// Default maximum allowed clock skew (in seconds) for replay-protected envelopes
/// (aligned with T3 Code's `DPOP_MAX_CLOCK_SKEW_SECONDS = 300`).
pub const DEFAULT_MAX_TIMESTAMP_SKEW_SECS: i64 = 300;
/// Short-lived renewable session token TTL (1 hour).
pub const SESSION_TOKEN_TTL_SECS: u64 = 3600;
/// Sliding inactivity window for session renewal (30 days).
pub const SESSION_INACTIVITY_WINDOW_SECS: u64 = 30 * 24 * 3600;
/// Sliding replay window size in sequence numbers (128-bit bitmap).
pub const REPLAY_WINDOW_SIZE: u64 = 128;
/// Maximum number of recent nonces retained per session for duplicate-nonce detection.
const MAX_TRACKED_NONCES: usize = 512;
/// Pre-allocated outgoing sequence stride persisted upfront so normal packets never rewrite disk.
const SEQ_PERSIST_STRIDE: u64 = 1_000;
/// Minimum interval between routine `last_seen` / replay-window disk flushes.
const ROUTINE_SAVE_DEBOUNCE: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceRole {
    MacHost,
    AndroidCompanion,
}

/// Per-route (and default session) permission scopes.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct RoutePermissions {
    pub notifications: bool,
    pub clipboard: bool,
    pub files: bool,
}

impl RoutePermissions {
    pub const fn all() -> Self {
        Self {
            notifications: true,
            clipboard: true,
            files: true,
        }
    }

    pub const fn notifications_only() -> Self {
        Self {
            notifications: true,
            clipboard: false,
            files: false,
        }
    }

    pub const fn none() -> Self {
        Self {
            notifications: false,
            clipboard: false,
            files: false,
        }
    }

    pub const fn allows(&self, scope: ScopeKind) -> bool {
        match scope {
            ScopeKind::Notifications => self.notifications,
            ScopeKind::Clipboard => self.clipboard,
            ScopeKind::Files => self.files,
        }
    }

    pub const fn intersect(&self, other: Self) -> Self {
        Self {
            notifications: self.notifications && other.notifications,
            clipboard: self.clipboard && other.clipboard,
            files: self.files && other.files,
        }
    }

    pub const fn is_empty(&self) -> bool {
        !self.notifications && !self.clipboard && !self.files
    }
}

impl Default for RoutePermissions {
    fn default() -> Self {
        Self::all()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ScopeKind {
    Notifications,
    Clipboard,
    Files,
}

impl ScopeKind {
    pub const fn as_str(&self) -> &'static str {
        match self {
            ScopeKind::Notifications => "notifications",
            ScopeKind::Clipboard => "clipboard",
            ScopeKind::Files => "files",
        }
    }
}

/// Per-session sliding-window replay tracker with timestamp skew guard and nonce cache.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ReplayWindow {
    pub highest_seq: u64,
    pub bitmap_hi: u64,
    pub bitmap_lo: u64,
    pub max_skew_secs: i64,
    #[serde(default)]
    recent_nonces: VecDeque<[u8; 16]>,
}

impl Default for ReplayWindow {
    fn default() -> Self {
        Self::new(DEFAULT_MAX_TIMESTAMP_SKEW_SECS)
    }
}

impl ReplayWindow {
    pub fn new(max_skew_secs: i64) -> Self {
        Self {
            highest_seq: 0,
            bitmap_hi: 0,
            bitmap_lo: 0,
            max_skew_secs: max_skew_secs.max(1),
            recent_nonces: VecDeque::new(),
        }
    }

    fn bitmap(&self) -> u128 {
        ((self.bitmap_hi as u128) << 64) | (self.bitmap_lo as u128)
    }

    fn set_bitmap(&mut self, value: u128) {
        self.bitmap_hi = (value >> 64) as u64;
        self.bitmap_lo = value as u64;
    }

    /// Validates `(seq, nonce, timestamp_unix)` against the sliding window and skew limit,
    /// recording it atomically on acceptance.
    pub fn check_and_record(
        &mut self,
        seq: u64,
        nonce: [u8; 16],
        timestamp_unix: u64,
        now_unix: u64,
    ) -> Result<()> {
        if seq == 0 {
            return Err(BrimdropError::ReplayRejected {
                reason: "sequence number 0 is invalid".into(),
            });
        }

        let skew = (timestamp_unix as i64).saturating_sub(now_unix as i64);
        if skew.abs() > self.max_skew_secs {
            return Err(BrimdropError::TimestampSkewRejected {
                skew_secs: skew,
                max_skew_secs: self.max_skew_secs,
            });
        }

        if self.recent_nonces.iter().any(|n| constant_time_eq(n, &nonce)) {
            return Err(BrimdropError::ReplayRejected {
                reason: "duplicate nonce detected".into(),
            });
        }

        let mut bits = self.bitmap();
        if seq > self.highest_seq {
            let shift = seq - self.highest_seq;
            if shift >= REPLAY_WINDOW_SIZE {
                bits = 1u128;
            } else {
                bits = (bits << shift) | 1u128;
            }
            self.highest_seq = seq;
            self.set_bitmap(bits);
        } else {
            let diff = self.highest_seq - seq;
            if diff >= REPLAY_WINDOW_SIZE {
                return Err(BrimdropError::ReplayRejected {
                    reason: format!(
                        "sequence {seq} is behind replay window (highest={})",
                        self.highest_seq
                    ),
                });
            }
            let mask = 1u128 << diff;
            if (bits & mask) != 0 {
                return Err(BrimdropError::ReplayRejected {
                    reason: format!("duplicate sequence number {seq}"),
                });
            }
            bits |= mask;
            self.set_bitmap(bits);
        }

        if self.recent_nonces.len() >= MAX_TRACKED_NONCES {
            self.recent_nonces.pop_front();
        }
        self.recent_nonces.push_back(nonce);

        Ok(())
    }
}

/// Persisted long-lived paired device session issued after one-time pairing token consumption.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DeviceSession {
    pub device_id: String,
    pub node_id: String,
    pub device_name: String,
    pub role: DeviceRole,
    /// Long-lived shared session token exchanged over QUIC TLS during pairing.
    pub session_token: String,
    /// SHA-256 digest of `session_token` for constant-time verification.
    pub session_token_hash: [u8; 32],
    pub paired_at_unix: u64,
    pub last_seen_unix: u64,
    #[serde(default)]
    pub token_expires_at_unix: u64,
    #[serde(default)]
    pub inactivity_deadline_unix: u64,
    #[serde(default)]
    pub revocation_epoch: u64,
    pub revoked: bool,
    pub revoked_at_unix: Option<u64>,
    pub default_permissions: RoutePermissions,
    pub outgoing_seq: u64,
    pub replay_window: ReplayWindow,
}

impl DeviceSession {
    pub fn verify_token(&self, candidate_token: &str) -> Result<()> {
        if self.revoked {
            return Err(BrimdropError::SessionRevoked(self.device_id.clone()));
        }
        let candidate_hash = sha256_bytes(candidate_token.as_bytes());
        if !constant_time_eq(&self.session_token_hash, &candidate_hash) {
            return Err(BrimdropError::SessionAuthFailed(format!(
                "invalid session token for device {}",
                self.device_id
            )));
        }
        Ok(())
    }
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct PersistedSessions {
    version: u32,
    #[serde(default)]
    revocation_epoch: u64,
    sessions: HashMap<String, DeviceSession>,
}

/// Persistent store of paired device sessions backed by atomic JSON writes.
#[derive(Debug)]
pub struct SessionStore {
    path: PathBuf,
    revocation_epoch: u64,
    sessions: HashMap<String, DeviceSession>,
    /// Highest `outgoing_seq` already persisted per device (allocated in `+1000` strides).
    persisted_seq_ceil: HashMap<String, u64>,
    last_saved: Option<Instant>,
    dirty: bool,
}

impl SessionStore {
    pub fn load_or_create(path: impl AsRef<Path>) -> Result<Self> {
        let path = path.as_ref().to_path_buf();
        if path.exists() {
            let raw = fs::read_to_string(&path)?;
            let persisted: PersistedSessions = serde_json::from_str(&raw).map_err(|e| {
                BrimdropError::Storage(format!("failed to parse sessions JSON: {e}"))
            })?;
            let persisted_seq_ceil = persisted
                .sessions
                .iter()
                .map(|(k, v)| (k.clone(), v.outgoing_seq))
                .collect();
            Ok(Self {
                path,
                revocation_epoch: persisted.revocation_epoch,
                sessions: persisted.sessions,
                persisted_seq_ceil,
                last_saved: Some(Instant::now()),
                dirty: false,
            })
        } else {
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)?;
            }
            Ok(Self {
                path,
                revocation_epoch: 0,
                sessions: HashMap::new(),
                persisted_seq_ceil: HashMap::new(),
                last_saved: None,
                dirty: false,
            })
        }
    }

    pub fn revocation_epoch(&self) -> u64 {
        self.revocation_epoch
    }

    pub fn save(&self) -> Result<()> {
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        let mut snapshot = self.sessions.clone();
        for (dev, sess) in &mut snapshot {
            if let Some(&ceil) = self.persisted_seq_ceil.get(dev) {
                if ceil > sess.outgoing_seq {
                    sess.outgoing_seq = ceil;
                }
            }
        }
        let persisted = PersistedSessions {
            version: 1,
            revocation_epoch: self.revocation_epoch,
            sessions: snapshot,
        };
        let json = serde_json::to_vec(&persisted)
            .map_err(|e| BrimdropError::Storage(format!("failed to serialize sessions: {e}")))?;
        let tmp_path = self.path.with_extension("json.tmp");
        fs::write(&tmp_path, json)?;
        fs::rename(&tmp_path, &self.path)?;
        Ok(())
    }

    fn save_immediate(&mut self) -> Result<()> {
        self.save()?;
        self.last_saved = Some(Instant::now());
        self.dirty = false;
        Ok(())
    }

    fn save_debounced(&mut self) -> Result<()> {
        self.dirty = true;
        let should_flush = self
            .last_saved
            .map(|t| t.elapsed() >= ROUTINE_SAVE_DEBOUNCE)
            .unwrap_or(true);
        if should_flush {
            self.save_immediate()?;
        }
        Ok(())
    }

    /// Flushes any debounced routine updates (`last_seen`, replay window) to disk.
    pub fn flush(&mut self) -> Result<()> {
        if self.dirty {
            self.save_immediate()?;
        }
        Ok(())
    }

    /// Creates or replaces a device session after successful pairing.
    /// If `provided_session_token` is `None`, generates a fresh 256-bit token.
    pub fn create_session(
        &mut self,
        node_id: String,
        device_name: String,
        role: DeviceRole,
        default_permissions: RoutePermissions,
        provided_session_token: Option<String>,
        now_unix: u64,
    ) -> Result<DeviceSession> {
        let session_token = match provided_session_token {
            Some(tok) if !tok.is_empty() => tok,
            _ => generate_token_b64url()?,
        };
        let session_token_hash = sha256_bytes(session_token.as_bytes());
        let device_id = node_id.clone();

        let session = DeviceSession {
            device_id: device_id.clone(),
            node_id,
            device_name,
            role,
            session_token,
            session_token_hash,
            paired_at_unix: now_unix,
            last_seen_unix: now_unix,
            token_expires_at_unix: now_unix.saturating_add(SESSION_TOKEN_TTL_SECS),
            inactivity_deadline_unix: now_unix.saturating_add(SESSION_INACTIVITY_WINDOW_SECS),
            revocation_epoch: self.revocation_epoch,
            revoked: false,
            revoked_at_unix: None,
            default_permissions,
            outgoing_seq: 0,
            replay_window: ReplayWindow::default(),
        };

        self.sessions.insert(device_id, session.clone());
        self.save_immediate()?;
        Ok(session)
    }

    pub fn get(&self, device_id: &str) -> Option<&DeviceSession> {
        self.sessions.get(device_id)
    }

    pub fn get_active(&self, device_id: &str) -> Result<&DeviceSession> {
        let session = self
            .sessions
            .get(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        if session.revoked {
            return Err(BrimdropError::SessionRevoked(device_id.to_string()));
        }
        Ok(session)
    }

    pub fn list_active(&self) -> Vec<DeviceSession> {
        let mut list: Vec<_> = self
            .sessions
            .values()
            .filter(|s| !s.revoked)
            .cloned()
            .collect();
        list.sort_by_key(|a| a.paired_at_unix);
        list
    }

    pub fn list_all(&self) -> Vec<DeviceSession> {
        let mut list: Vec<_> = self.sessions.values().cloned().collect();
        list.sort_by_key(|a| a.paired_at_unix);
        list
    }

    pub fn revoke(&mut self, device_id: &str, now_unix: u64) -> Result<DeviceSession> {
        let session = self
            .sessions
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        session.revoked = true;
        session.revoked_at_unix = Some(now_unix);
        let cloned = session.clone();
        self.save_immediate()?;
        Ok(cloned)
    }

    /// Revokes every session except `keep_device_id` and bumps `revocation_epoch`
    /// so in-flight pairing exchanges captured before revocation cannot race past it.
    pub fn revoke_all_others(&mut self, keep_device_id: Option<&str>, now_unix: u64) -> Result<usize> {
        self.revocation_epoch = self.revocation_epoch.saturating_add(1);
        let mut count = 0usize;
        for (id, session) in &mut self.sessions {
            if keep_device_id == Some(id.as_str()) {
                session.revocation_epoch = self.revocation_epoch;
                continue;
            }
            if !session.revoked {
                session.revoked = true;
                session.revoked_at_unix = Some(now_unix);
                count += 1;
            }
        }
        self.save_immediate()?;
        Ok(count)
    }

    /// Renews a non-revoked session's short-lived token (1h) within its 30-day sliding inactivity window.
    pub fn renew_session(&mut self, device_id: &str, now_unix: u64) -> Result<DeviceSession> {
        let session = self
            .sessions
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        if session.revoked {
            return Err(BrimdropError::SessionRevoked(device_id.to_string()));
        }
        if session.inactivity_deadline_unix > 0 && now_unix > session.inactivity_deadline_unix {
            session.revoked = true;
            session.revoked_at_unix = Some(now_unix);
            self.save_immediate()?;
            return Err(BrimdropError::SessionRevoked(format!(
                "{device_id} expired after inactivity window"
            )));
        }
        let fresh_token = generate_token_b64url()?;
        session.session_token_hash = sha256_bytes(fresh_token.as_bytes());
        session.session_token = fresh_token;
        session.last_seen_unix = now_unix;
        session.token_expires_at_unix = now_unix.saturating_add(SESSION_TOKEN_TTL_SECS);
        session.inactivity_deadline_unix = now_unix.saturating_add(SESSION_INACTIVITY_WINDOW_SECS);
        let cloned = session.clone();
        self.save_immediate()?;
        Ok(cloned)
    }

    pub fn verify_session_auth(&self, device_id: &str, token: &str) -> Result<&DeviceSession> {
        let session = self
            .sessions
            .get(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        session.verify_token(token)?;
        Ok(session)
    }

    pub fn next_outgoing_seq(&mut self, device_id: &str) -> Result<(u64, String)> {
        let session = self
            .sessions
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        if session.revoked {
            return Err(BrimdropError::SessionRevoked(device_id.to_string()));
        }
        session.outgoing_seq = session.outgoing_seq.saturating_add(1);
        session.last_seen_unix = now_unix_secs();
        let seq = session.outgoing_seq;
        let tok = session.session_token.clone();
        let ceil = self.persisted_seq_ceil.get(device_id).copied().unwrap_or(0);
        if seq > ceil {
            self.persisted_seq_ceil
                .insert(device_id.to_string(), seq.saturating_add(SEQ_PERSIST_STRIDE));
            self.save_immediate()?;
        } else {
            self.save_debounced()?;
        }
        Ok((seq, tok))
    }

    pub fn validate_incoming_packet(
        &mut self,
        device_id: &str,
        seq: u64,
        nonce: [u8; 16],
        timestamp_unix: u64,
        now_unix: u64,
    ) -> Result<()> {
        let session = self
            .sessions
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        if session.revoked {
            return Err(BrimdropError::SessionRevoked(device_id.to_string()));
        }
        session
            .replay_window
            .check_and_record(seq, nonce, timestamp_unix, now_unix)?;
        session.last_seen_unix = now_unix;
        self.save_debounced()?;
        Ok(())
    }

    pub fn check_session_scope(&self, device_id: &str, scope: ScopeKind) -> Result<()> {
        let session = self.get_active(device_id)?;
        if !session.default_permissions.allows(scope) {
            return Err(BrimdropError::PermissionDenied {
                scope: scope.as_str().to_string(),
                route_id: format!("session:{device_id}"),
            });
        }
        Ok(())
    }

    pub fn update_default_permissions(
        &mut self,
        device_id: &str,
        perms: RoutePermissions,
    ) -> Result<DeviceSession> {
        let session = self
            .sessions
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::SessionNotFound(device_id.to_string()))?;
        if session.revoked {
            return Err(BrimdropError::SessionRevoked(device_id.to_string()));
        }
        session.default_permissions = perms;
        let cloned = session.clone();
        self.save_immediate()?;
        Ok(cloned)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    fn mk_nonce(v: u8) -> [u8; 16] {
        [v; 16]
    }

    #[test]
    fn session_persistence_auth_and_revocation() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("sessions.json");
        let node = iroh::SecretKey::generate().public().to_string();

        let created = {
            let mut store = SessionStore::load_or_create(&path).unwrap();
            store
                .create_session(
                    node.clone(),
                    "Pixel 9 Pro".into(),
                    DeviceRole::AndroidCompanion,
                    RoutePermissions::notifications_only(),
                    None,
                    1_700_000_000,
                )
                .unwrap()
        };

        // Reload from disk and verify session + scopes persisted.
        let mut reloaded = SessionStore::load_or_create(&path).unwrap();
        assert_eq!(reloaded.list_active().len(), 1);
        reloaded
            .verify_session_auth(&created.device_id, &created.session_token)
            .expect("valid token succeeds");
        assert!(matches!(
            reloaded.verify_session_auth(&created.device_id, "wrong-token"),
            Err(BrimdropError::SessionAuthFailed(_))
        ));

        // Scope check
        reloaded
            .check_session_scope(&created.device_id, ScopeKind::Notifications)
            .expect("notifications allowed");
        assert!(matches!(
            reloaded.check_session_scope(&created.device_id, ScopeKind::Clipboard),
            Err(BrimdropError::PermissionDenied { .. })
        ));
        assert!(matches!(
            reloaded.check_session_scope(&created.device_id, ScopeKind::Files),
            Err(BrimdropError::PermissionDenied { .. })
        ));

        // Revoke session
        reloaded.revoke(&created.device_id, 1_700_000_500).unwrap();
        assert!(reloaded.list_active().is_empty());
        assert!(matches!(
            reloaded.verify_session_auth(&created.device_id, &created.session_token),
            Err(BrimdropError::SessionRevoked(_))
        ));
    }

    #[test]
    fn session_renewal_inactivity_and_revoke_all_others_epoch() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("sessions.json");
        let mut store = SessionStore::load_or_create(&path).unwrap();
        let n1 = iroh::SecretKey::generate().public().to_string();
        let n2 = iroh::SecretKey::generate().public().to_string();

        let s1 = store
            .create_session(
                n1,
                "Phone A".into(),
                DeviceRole::AndroidCompanion,
                RoutePermissions::all(),
                None,
                1_700_000_000,
            )
            .unwrap();
        let s2 = store
            .create_session(
                n2,
                "Phone B".into(),
                DeviceRole::AndroidCompanion,
                RoutePermissions::all(),
                None,
                1_700_000_000,
            )
            .unwrap();

        // Renew within 30d window rotates token
        let renewed = store
            .renew_session(&s1.device_id, 1_700_004_000)
            .expect("renew within 30d window");
        assert_ne!(renewed.session_token, s1.session_token);
        assert!(store
            .verify_session_auth(&s1.device_id, &s1.session_token)
            .is_err());
        assert!(store
            .verify_session_auth(&s1.device_id, &renewed.session_token)
            .is_ok());

        // Revoke all others keeps s1, revokes s2, bumps epoch
        let epoch_before = store.revocation_epoch();
        let revoked_count = store
            .revoke_all_others(Some(&s1.device_id), 1_700_005_000)
            .unwrap();
        assert_eq!(revoked_count, 1);
        assert_eq!(store.revocation_epoch(), epoch_before + 1);
        assert!(matches!(
            store.renew_session(&s2.device_id, 1_700_005_001),
            Err(BrimdropError::SessionRevoked(_))
        ));

        // Renewal past 30d sliding inactivity deadline revokes session
        assert!(matches!(
            store.renew_session(
                &s1.device_id,
                1_700_004_000 + SESSION_INACTIVITY_WINDOW_SECS + 10
            ),
            Err(BrimdropError::SessionRevoked(_))
        ));
    }

    #[test]
    fn replay_window_rejects_duplicates_old_seqs_reused_nonces_and_skew() {
        let mut w = ReplayWindow::new(60);
        let now = 1_700_000_100;

        // Seq 0 rejected
        assert!(matches!(
            w.check_and_record(0, mk_nonce(0), now, now),
            Err(BrimdropError::ReplayRejected { .. })
        ));

        // Out-of-order within window accepted
        w.check_and_record(1, mk_nonce(1), now, now).unwrap();
        w.check_and_record(5, mk_nonce(5), now, now).unwrap();
        w.check_and_record(3, mk_nonce(3), now, now).unwrap();

        // Duplicate seq rejected
        assert!(matches!(
            w.check_and_record(3, mk_nonce(30), now, now),
            Err(BrimdropError::ReplayRejected { .. })
        ));

        // Duplicate nonce even with new seq rejected
        assert!(matches!(
            w.check_and_record(6, mk_nonce(5), now, now),
            Err(BrimdropError::ReplayRejected { .. })
        ));

        // Timestamp skew > 60s rejected (both past and future)
        assert!(matches!(
            w.check_and_record(7, mk_nonce(7), now - 61, now),
            Err(BrimdropError::TimestampSkewRejected { .. })
        ));
        assert!(matches!(
            w.check_and_record(8, mk_nonce(8), now + 61, now),
            Err(BrimdropError::TimestampSkewRejected { .. })
        ));

        // Advance window past 128 and verify old seq falls behind window
        w.check_and_record(200, mk_nonce(200), now, now).unwrap();
        assert!(matches!(
            w.check_and_record(70, mk_nonce(70), now, now),
            Err(BrimdropError::ReplayRejected { .. })
        ));
        // Seq 73 is within 128 (200 - 73 = 127 < 128) and should be accepted once
        w.check_and_record(73, mk_nonce(73), now, now).unwrap();
        assert!(matches!(
            w.check_and_record(73, mk_nonce(74), now, now),
            Err(BrimdropError::ReplayRejected { .. })
        ));
    }
}
