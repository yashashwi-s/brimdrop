use std::collections::HashMap;
use std::net::SocketAddr;
use std::str::FromStr;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use iroh::EndpointId;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use url::Url;

use crate::error::{BrimdropError, Result};
use crate::session::RoutePermissions;

/// Default one-time pairing token TTL (5 minutes).
pub const DEFAULT_PAIRING_TTL_SECS: u64 = 300;
/// Minimum allowed pairing TTL (10 seconds).
pub const MIN_PAIRING_TTL_SECS: u64 = 10;
/// Maximum allowed pairing TTL (15 minutes).
pub const MAX_PAIRING_TTL_SECS: u64 = 900;
/// Pairing URI protocol version.
pub const PAIRING_URI_VERSION: u8 = 1;
/// Raw token length in bytes (256-bit cryptographic entropy).
pub const PAIRING_TOKEN_BYTES: usize = 32;

pub fn now_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn now_unix_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Constant-time equality check for equal-length byte slices.
pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher.finalize().into()
}

pub fn generate_random_bytes<const N: usize>() -> Result<[u8; N]> {
    let mut buf = [0u8; N];
    getrandom::fill(&mut buf)
        .map_err(|e| BrimdropError::Storage(format!("CSPRNG error: {e}")))?;
    Ok(buf)
}

pub fn generate_token_b64url() -> Result<String> {
    let bytes = generate_random_bytes::<PAIRING_TOKEN_BYTES>()?;
    Ok(URL_SAFE_NO_PAD.encode(bytes))
}

/// Metadata stored locally for an issued one-time pairing token.
/// The raw secret token is never stored in plain text — only its SHA-256 digest.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingTokenRecord {
    pub token_id: String,
    pub token_hash: [u8; 32],
    pub issued_at_unix: u64,
    pub expires_at_unix: u64,
    pub consumed: bool,
    pub consumed_at_unix: Option<u64>,
    pub consumed_by_node_id: Option<String>,
    pub default_permissions: RoutePermissions,
}

/// Structured pairing payload encoded into `brimdrop://pair?...` QR URIs.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairingPayload {
    pub version: u8,
    pub node_id: String,
    pub token: String,
    pub device_name: String,
    pub relay_url: Option<String>,
    pub lan_addrs: Vec<String>,
    pub tailscale_url: Option<String>,
    pub expires_at_unix: u64,
}

impl PairingPayload {
    /// Encodes the pairing payload into an `brimdrop://pair?...` QR URI.
    pub fn encode_uri(&self) -> Result<String> {
        self.validate()?;
        let mut url = Url::parse("brimdrop://pair")
            .map_err(|e| BrimdropError::InvalidPairingUri(e.to_string()))?;
        {
            let mut pairs = url.query_pairs_mut();
            pairs.append_pair("v", &self.version.to_string());
            pairs.append_pair("node", &self.node_id);
            pairs.append_pair("token", &self.token);
            pairs.append_pair("name", &self.device_name);
            pairs.append_pair("exp", &self.expires_at_unix.to_string());
            if let Some(relay) = &self.relay_url {
                if !relay.trim().is_empty() {
                    pairs.append_pair("relay", relay.trim());
                }
            }
            for lan in &self.lan_addrs {
                if !lan.trim().is_empty() {
                    pairs.append_pair("lan", lan.trim());
                }
            }
            if let Some(ts) = &self.tailscale_url {
                if !ts.trim().is_empty() {
                    pairs.append_pair("ts", ts.trim());
                }
            }
        }
        Ok(url.into())
    }

    /// Decodes and validates an `brimdrop://pair?...` QR URI.
    pub fn decode_uri(uri: &str) -> Result<Self> {
        let parsed = Url::parse(uri.trim())
            .map_err(|e| BrimdropError::InvalidPairingUri(format!("malformed URI: {e}")))?;
        if parsed.scheme() != "brimdrop" {
            return Err(BrimdropError::InvalidPairingUri(format!(
                "unsupported scheme '{}', expected 'brimdrop'",
                parsed.scheme()
            )));
        }
        if parsed.host_str() != Some("pair") {
            return Err(BrimdropError::InvalidPairingUri(format!(
                "unsupported host '{:?}', expected 'pair'",
                parsed.host_str()
            )));
        }

        let mut version: Option<u8> = None;
        let mut node_id: Option<String> = None;
        let mut token: Option<String> = None;
        let mut device_name: Option<String> = None;
        let mut relay_url: Option<String> = None;
        let mut lan_addrs: Vec<String> = Vec::new();
        let mut tailscale_url: Option<String> = None;
        let mut expires_at_unix: Option<u64> = None;

        for (k, v) in parsed.query_pairs() {
            match k.as_ref() {
                "v" => {
                    version = Some(v.parse::<u8>().map_err(|_| {
                        BrimdropError::InvalidPairingUri("invalid version parameter".into())
                    })?);
                }
                "node" => node_id = Some(v.into_owned()),
                "token" => token = Some(v.into_owned()),
                "name" => device_name = Some(v.into_owned()),
                "relay" => {
                    let s = v.trim();
                    if !s.is_empty() {
                        relay_url = Some(s.to_string());
                    }
                }
                "lan" => {
                    for part in v.split(',') {
                        let s = part.trim();
                        if !s.is_empty() {
                            lan_addrs.push(s.to_string());
                        }
                    }
                }
                "ts" => {
                    let s = v.trim();
                    if !s.is_empty() {
                        tailscale_url = Some(s.to_string());
                    }
                }
                "exp" => {
                    expires_at_unix = Some(v.parse::<u64>().map_err(|_| {
                        BrimdropError::InvalidPairingUri("invalid exp timestamp".into())
                    })?);
                }
                _ => {} // Ignore unknown future optional query parameters gracefully.
            }
        }

        let payload = Self {
            version: version.unwrap_or(PAIRING_URI_VERSION),
            node_id: node_id
                .ok_or_else(|| BrimdropError::InvalidPairingUri("missing 'node' param".into()))?,
            token: token
                .ok_or_else(|| BrimdropError::InvalidPairingUri("missing 'token' param".into()))?,
            device_name: device_name.unwrap_or_else(|| "Brimdrop Device".to_string()),
            relay_url,
            lan_addrs,
            tailscale_url,
            expires_at_unix: expires_at_unix
                .ok_or_else(|| BrimdropError::InvalidPairingUri("missing 'exp' param".into()))?,
        };
        payload.validate()?;
        Ok(payload)
    }

    pub fn validate(&self) -> Result<()> {
        if self.version != PAIRING_URI_VERSION {
            return Err(BrimdropError::InvalidPairingUri(format!(
                "unsupported pairing URI version {}",
                self.version
            )));
        }
        EndpointId::from_str(&self.node_id).map_err(|e| {
            BrimdropError::InvalidPairingUri(format!("invalid iroh node_id '{}': {e}", self.node_id))
        })?;

        let raw_token = URL_SAFE_NO_PAD
            .decode(self.token.as_bytes())
            .map_err(|e| BrimdropError::InvalidPairingUri(format!("invalid base64url token: {e}")))?;
        if raw_token.len() != PAIRING_TOKEN_BYTES {
            return Err(BrimdropError::InvalidPairingUri(format!(
                "token must be {} bytes (256-bit), got {}",
                PAIRING_TOKEN_BYTES,
                raw_token.len()
            )));
        }

        if let Some(relay) = &self.relay_url {
            let parsed = Url::parse(relay).map_err(|e| {
                BrimdropError::InvalidPairingUri(format!("invalid relay URL '{relay}': {e}"))
            })?;
            if !matches!(parsed.scheme(), "https" | "http") || parsed.host_str().is_none() {
                return Err(BrimdropError::InvalidPairingUri(format!(
                    "relay URL must be http(s) with valid host: {relay}"
                )));
            }
        }

        for lan in &self.lan_addrs {
            SocketAddr::from_str(lan).map_err(|e| {
                BrimdropError::InvalidPairingUri(format!("invalid LAN socket addr '{lan}': {e}"))
            })?;
        }

        if let Some(ts) = &self.tailscale_url {
            crate::route::validate_tailscale_https_url(ts)?;
        }

        if self.expires_at_unix == 0 {
            return Err(BrimdropError::InvalidPairingUri(
                "expires_at_unix must be non-zero".into(),
            ));
        }

        Ok(())
    }
}

/// Output returned to the UI when creating a QR pairing offer.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct IssuedPairingOffer {
    pub token_id: String,
    pub raw_token: String,
    pub uri: String,
    pub issued_at_unix: u64,
    pub expires_at_unix: u64,
}

/// In-memory atomic store for one-time pairing tokens.
/// Enforces cryptographic entropy, TTL expiration, and strict single-use redemption.
#[derive(Debug, Default)]
pub struct PairingStore {
    tokens: HashMap<String, PairingTokenRecord>,
}

impl PairingStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Issues a new 256-bit cryptographic one-time pairing token and QR URI.
    #[allow(clippy::too_many_arguments)]
    pub fn issue_offer(
        &mut self,
        local_node_id: &str,
        device_name: &str,
        ttl_secs: u64,
        relay_url: Option<String>,
        lan_addrs: Vec<String>,
        tailscale_url: Option<String>,
        default_permissions: RoutePermissions,
        now_unix: u64,
    ) -> Result<IssuedPairingOffer> {
        let clamped_ttl = ttl_secs.clamp(MIN_PAIRING_TTL_SECS, MAX_PAIRING_TTL_SECS);
        let raw_token = generate_token_b64url()?;
        let token_hash = sha256_bytes(raw_token.as_bytes());
        let token_id = hex::encode(&token_hash[..8]);
        let expires_at_unix = now_unix.saturating_add(clamped_ttl);

        let payload = PairingPayload {
            version: PAIRING_URI_VERSION,
            node_id: local_node_id.to_string(),
            token: raw_token.clone(),
            device_name: device_name.to_string(),
            relay_url,
            lan_addrs,
            tailscale_url,
            expires_at_unix,
        };
        let uri = payload.encode_uri()?;

        let record = PairingTokenRecord {
            token_id: token_id.clone(),
            token_hash,
            issued_at_unix: now_unix,
            expires_at_unix,
            consumed: false,
            consumed_at_unix: None,
            consumed_by_node_id: None,
            default_permissions,
        };
        self.tokens.insert(token_id.clone(), record);

        Ok(IssuedPairingOffer {
            token_id,
            raw_token,
            uri,
            issued_at_unix: now_unix,
            expires_at_unix,
        })
    }

    /// Atomically verifies and consumes a one-time pairing token.
    ///
    /// Security invariants (aligned with T3 Code `PairingGrantStore` semantics):
    /// - Constant-time comparison against stored SHA-256 digests.
    /// - Validates expiry, consumed state, peer identity binding, and scope overlap BEFORE
    ///   consuming so rejected scope/identity checks NEVER burn the one-time token.
    /// - Narrowing only: returns the intersection of `requested_permissions` with the token's
    ///   `default_permissions`, rejecting an empty intersection without consuming the token.
    /// - Marks the token consumed atomically before returning so no second caller can reuse it.
    pub fn redeem_with_scopes(
        &mut self,
        raw_token: &str,
        peer_node_id: &str,
        requested_permissions: Option<RoutePermissions>,
        now_unix: u64,
    ) -> Result<(PairingTokenRecord, RoutePermissions)> {
        if peer_node_id.trim().is_empty() {
            return Err(BrimdropError::PairingTokenInvalid);
        }

        let candidate_hash = sha256_bytes(raw_token.as_bytes());

        // Scan all tokens with constant-time compare to avoid early-exit timing oracle.
        let mut matched_id: Option<String> = None;
        for (id, rec) in &self.tokens {
            if constant_time_eq(&rec.token_hash, &candidate_hash) {
                matched_id = Some(id.clone());
            }
        }

        let token_id = matched_id.ok_or(BrimdropError::PairingTokenInvalid)?;
        let rec = self
            .tokens
            .get_mut(&token_id)
            .ok_or(BrimdropError::PairingTokenInvalid)?;

        if rec.consumed {
            return Err(BrimdropError::PairingTokenAlreadyUsed);
        }

        if now_unix > rec.expires_at_unix {
            return Err(BrimdropError::PairingTokenExpired);
        }

        // Scope narrowing check BEFORE consuming token: rejected scope checks must not burn token.
        let granted_scopes = match requested_permissions {
            Some(req) => {
                let narrowed = rec.default_permissions.intersect(req);
                if narrowed.is_empty() {
                    return Err(BrimdropError::PermissionDenied {
                        scope: "pairing_scope_intersection_empty".into(),
                        route_id: format!("pairing:{token_id}"),
                    });
                }
                narrowed
            }
            None => rec.default_permissions,
        };

        rec.consumed = true;
        rec.consumed_at_unix = Some(now_unix);
        rec.consumed_by_node_id = Some(peer_node_id.to_string());

        Ok((rec.clone(), granted_scopes))
    }

    /// Convenience wrapper redeeming with the token's full default permissions.
    pub fn redeem(
        &mut self,
        raw_token: &str,
        peer_node_id: &str,
        now_unix: u64,
    ) -> Result<PairingTokenRecord> {
        let (rec, _) = self.redeem_with_scopes(raw_token, peer_node_id, None, now_unix)?;
        Ok(rec)
    }

    /// Lists pairing token metadata without ever exposing raw tokens.
    pub fn list_metadata(&self) -> Vec<PairingTokenRecord> {
        let mut out: Vec<_> = self.tokens.values().cloned().collect();
        out.sort_by_key(|r| r.issued_at_unix);
        out
    }

    /// Explicitly revokes an active pairing token before redemption.
    pub fn revoke(&mut self, token_id: &str) -> bool {
        self.tokens.remove(token_id).is_some()
    }

    /// Removes expired unconsumed tokens while preserving recently consumed audit markers
    /// briefly (until `expires_at_unix + 3600`) so replay/reuse returns `PairingTokenAlreadyUsed`.
    pub fn prune(&mut self, now_unix: u64) -> usize {
        let before = self.tokens.len();
        self.tokens.retain(|_, rec| {
            if rec.consumed {
                now_unix <= rec.expires_at_unix.saturating_add(3600)
            } else {
                now_unix <= rec.expires_at_unix
            }
        });
        before - self.tokens.len()
    }

    pub fn get(&self, token_id: &str) -> Option<&PairingTokenRecord> {
        self.tokens.get(token_id)
    }

    pub fn active_count(&self, now_unix: u64) -> usize {
        self.tokens
            .values()
            .filter(|r| !r.consumed && now_unix <= r.expires_at_unix)
            .count()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Arc, Mutex};
    use std::thread;

    fn test_node_id() -> String {
        iroh::SecretKey::generate().public().to_string()
    }

    #[test]
    fn pairing_uri_roundtrip_with_hints() {
        let node = test_node_id();
        let mut store = PairingStore::new();
        let offer = store
            .issue_offer(
                &node,
                "Yash MacBook Pro",
                300,
                Some("https://relay.brimdrop.app".into()),
                vec!["192.168.1.42:54321".into(), "10.0.0.5:54321".into()],
                Some("https://macbook.tail1234.ts.net".into()),
                RoutePermissions::all(),
                1_700_000_000,
            )
            .expect("issue offer");

        assert!(offer.uri.starts_with("brimdrop://pair?"));
        let decoded = PairingPayload::decode_uri(&offer.uri).expect("decode uri");
        assert_eq!(decoded.version, 1);
        assert_eq!(decoded.node_id, node);
        assert_eq!(decoded.token, offer.raw_token);
        assert_eq!(decoded.device_name, "Yash MacBook Pro");
        assert_eq!(decoded.relay_url.as_deref(), Some("https://relay.brimdrop.app"));
        assert_eq!(
            decoded.lan_addrs,
            vec!["192.168.1.42:54321", "10.0.0.5:54321"]
        );
        assert_eq!(
            decoded.tailscale_url.as_deref(),
            Some("https://macbook.tail1234.ts.net")
        );
        assert_eq!(decoded.expires_at_unix, 1_700_000_300);
    }

    #[test]
    fn pairing_token_single_use_rejects_reuse() {
        let node = test_node_id();
        let peer = test_node_id();
        let mut store = PairingStore::new();
        let offer = store
            .issue_offer(
                &node,
                "Mac",
                120,
                None,
                vec![],
                None,
                RoutePermissions::all(),
                1_700_000_000,
            )
            .unwrap();

        let rec = store
            .redeem(&offer.raw_token, &peer, 1_700_000_010)
            .expect("first redeem succeeds");
        assert!(rec.consumed);
        assert_eq!(rec.consumed_by_node_id.as_deref(), Some(peer.as_str()));

        let err = store
            .redeem(&offer.raw_token, &peer, 1_700_000_011)
            .expect_err("second redeem must fail");
        assert!(matches!(err, BrimdropError::PairingTokenAlreadyUsed));
    }

    #[test]
    fn pairing_token_rejects_expired_and_invalid() {
        let node = test_node_id();
        let peer = test_node_id();
        let mut store = PairingStore::new();
        let offer = store
            .issue_offer(
                &node,
                "Mac",
                60,
                None,
                vec![],
                None,
                RoutePermissions::all(),
                1_700_000_000,
            )
            .unwrap();

        let bad = store.redeem("not-a-valid-token", &peer, 1_700_000_005);
        assert!(matches!(bad, Err(BrimdropError::PairingTokenInvalid)));

        let expired = store.redeem(&offer.raw_token, &peer, 1_700_000_061);
        assert!(matches!(expired, Err(BrimdropError::PairingTokenExpired)));
    }

    #[test]
    fn pairing_token_concurrent_redemption_only_one_wins() {
        let node = test_node_id();
        let store = Arc::new(Mutex::new(PairingStore::new()));
        let offer = store
            .lock()
            .unwrap()
            .issue_offer(
                &node,
                "Mac",
                300,
                None,
                vec![],
                None,
                RoutePermissions::all(),
                1_700_000_000,
            )
            .unwrap();

        let mut handles = Vec::new();
        for _ in 0..8 {
            let store = Arc::clone(&store);
            let tok = offer.raw_token.clone();
            let peer = test_node_id();
            handles.push(thread::spawn(move || {
                store.lock().unwrap().redeem(&tok, &peer, 1_700_000_010)
            }));
        }

        let mut successes = 0usize;
        let mut already_used = 0usize;
        for h in handles {
            match h.join().unwrap() {
                Ok(_) => successes += 1,
                Err(BrimdropError::PairingTokenAlreadyUsed) => already_used += 1,
                Err(other) => panic!("unexpected error: {other}"),
            }
        }
        assert_eq!(successes, 1);
        assert_eq!(already_used, 7);
    }

    #[test]
    fn pairing_uri_rejects_bad_tailscale_http_and_bad_node() {
        let node = test_node_id();
        let tok = generate_token_b64url().unwrap();
        let bad_ts = format!(
            "brimdrop://pair?v=1&node={node}&token={tok}&exp=1700000100&ts=http://insecure.ts.net"
        );
        assert!(PairingPayload::decode_uri(&bad_ts).is_err());

        let bad_node = format!("brimdrop://pair?v=1&node=invalidnode&token={tok}&exp=1700000100");
        assert!(PairingPayload::decode_uri(&bad_node).is_err());
    }

    #[test]
    fn rejected_scope_check_does_not_burn_one_time_token() {
        let node = test_node_id();
        let peer = test_node_id();
        let mut store = PairingStore::new();
        let offer = store
            .issue_offer(
                &node,
                "Mac",
                300,
                None,
                vec![],
                None,
                RoutePermissions::notifications_only(),
                1_700_000_000,
            )
            .unwrap();

        // Requesting only files when grant only allows notifications must fail WITHOUT consuming token
        let empty_intersection = store.redeem_with_scopes(
            &offer.raw_token,
            &peer,
            Some(RoutePermissions {
                notifications: false,
                clipboard: false,
                files: true,
            }),
            1_700_000_010,
        );
        assert!(matches!(
            empty_intersection,
            Err(BrimdropError::PermissionDenied { .. })
        ));
        assert!(!store.get(&offer.token_id).unwrap().consumed);

        // Subsequent valid narrowed request succeeds!
        let (rec, granted) = store
            .redeem_with_scopes(
                &offer.raw_token,
                &peer,
                Some(RoutePermissions::all()),
                1_700_000_011,
            )
            .expect("token still usable after rejected scope check");
        assert!(rec.consumed);
        assert_eq!(granted, RoutePermissions::notifications_only());
    }
}
