use std::cmp::Ordering;
use std::collections::HashMap;
use std::fs;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use tokio::net::TcpStream;
use url::Url;

use crate::error::{BrimdropError, Result};
use crate::session::{RoutePermissions, ScopeKind};

/// EWMA smoothing factor for RTT and throughput observations.
const EWMA_ALPHA: f64 = 0.30;
/// Minimum interval between routine probe / EWMA / network-change disk flushes.
const ROUTINE_SAVE_DEBOUNCE: Duration = Duration::from_secs(60);
/// Route health probe timeout (ms), aligned with T3 Code's connection supervisor.
pub const PROBE_TIMEOUT_MS: u64 = 2_500;
/// Responsive head-start window before falling back to saved order (ms).
pub const RESPONSIVE_HEADSTART_MS: u64 = 500;
/// Wake/resume fast-race threshold (ms): race replacement dial if probe unanswered.
pub const WAKE_RACE_THRESHOLD_MS: u64 = 150;
/// Background interval (s) to probe higher-priority routes while connected on a lower-priority route.
pub const HIGHER_PRIORITY_UPGRADE_INTERVAL_SECS: u64 = 60;
/// Cooldown (s) applied when a route passes probe but fails connect to prevent LAN flapping.
pub const CONNECT_FAIL_COOLDOWN_SECS: u64 = 300;
/// Cap (s) on exponential backoff (`60s * 2^failures`) for silent routes.
pub const SILENT_BACKOFF_CAP_SECS: u64 = 1_800;

/// Returns `true` if `ip` is a private LAN IP suitable for advertising after pairing.
/// Excludes loopback (`127.0.0.0/8`, `::1`), link-local (`169.254.0.0/16`, `fe80::/10`),
/// Tailscale CGNAT (`100.64.0.0/10`) & Tailscale IPv6 (`fd7a:115c:a1e0::/48`), and public IPs.
pub fn is_advertisable_lan_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            let octets = v4.octets();
            if v4.is_loopback() || v4.is_link_local() || v4.is_unspecified() || v4.is_multicast() {
                return false;
            }
            // Exclude CGNAT 100.64.0.0/10 (used by Tailscale / carrier NAT)
            if octets[0] == 100 && (octets[1] & 0b1100_0000) == 64 {
                return false;
            }
            // RFC1918 private LAN ranges
            v4.is_private()
        }
        std::net::IpAddr::V6(v6) => {
            let segs = v6.segments();
            if v6.is_loopback() || v6.is_unspecified() || v6.is_multicast() {
                return false;
            }
            // Exclude link-local fe80::/10
            if (segs[0] & 0xffc0) == 0xfe80 {
                return false;
            }
            // Exclude Tailscale ULA fd7a:115c:a1e0::/48
            if segs[0] == 0xfd7a && segs[1] == 0x115c && segs[2] == 0xa1e0 {
                return false;
            }
            // Accept RFC4193 ULA fc00::/7
            (segs[0] & 0xfe00) == 0xfc00
        }
    }
}

/// Returns `true` if the interface name looks like a virtual/container bridge that should be skipped.
pub fn is_virtual_interface_name(if_name: &str) -> bool {
    let lower = if_name.to_ascii_lowercase();
    lower.starts_with("docker")
        || lower.starts_with("veth")
        || lower.starts_with("vmnet")
        || lower.starts_with("br-")
        || lower.starts_with("bridge100")
        || lower.starts_with("utun")
        || lower.starts_with("lo")
}

/// Returns `true` if the host is a Tailscale MagicDNS hostname (`.ts.net`) or Tailscale IPv6/CGNAT.
pub fn is_tailscale_host(host: &str) -> bool {
    let lower = host.trim().to_ascii_lowercase();
    if lower.ends_with(".ts.net") {
        return true;
    }
    if let Ok(ip) = std::net::IpAddr::from_str(&lower) {
        return match ip {
            std::net::IpAddr::V4(v4) => {
                let o = v4.octets();
                o[0] == 100 && (o[1] & 0b1100_0000) == 64
            }
            std::net::IpAddr::V6(v6) => {
                let s = v6.segments();
                s[0] == 0xfd7a && s[1] == 0x115c && s[2] == 0xa1e0
            }
        };
    }
    false
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RouteKind {
    LanDirect,
    TailscaleHttps,
    IrohDirect,
    IrohRelay,
}

impl RouteKind {
    /// Inherent speed preference used as tie-breaker or before measurements exist.
    pub const fn default_rank(&self) -> u8 {
        match self {
            RouteKind::LanDirect => 0,
            RouteKind::TailscaleHttps => 1,
            RouteKind::IrohDirect => 2,
            RouteKind::IrohRelay => 3,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RouteStatus {
    Unknown,
    Active,
    Reachable,
    Degraded,
    /// Unreachable LAN route: deprioritized and retried ONLY if no other route connects.
    Skipped,
    Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RouteEntry {
    pub route_id: String,
    pub kind: RouteKind,
    pub endpoint: String,
    pub user_priority: u32,
    pub status: RouteStatus,
    pub ewma_rtt_ms: Option<f64>,
    pub ewma_throughput_mbps: Option<f64>,
    pub consecutive_failures: u32,
    pub last_success_unix: Option<u64>,
    pub last_failure_unix: Option<u64>,
    #[serde(default)]
    pub cooldown_until_unix: Option<u64>,
    pub learned_after_pairing: bool,
    pub permissions: RoutePermissions,
}

impl RouteEntry {
    pub fn record_success(
        &mut self,
        rtt_ms: Option<f64>,
        throughput_mbps: Option<f64>,
        now_unix: u64,
    ) {
        if let Some(rtt) = rtt_ms.filter(|v| v.is_finite() && *v >= 0.0) {
            self.ewma_rtt_ms = Some(match self.ewma_rtt_ms {
                Some(prev) => EWMA_ALPHA * rtt + (1.0 - EWMA_ALPHA) * prev,
                None => rtt,
            });
        }
        if let Some(tp) = throughput_mbps.filter(|v| v.is_finite() && *v >= 0.0) {
            self.ewma_throughput_mbps = Some(match self.ewma_throughput_mbps {
                Some(prev) => EWMA_ALPHA * tp + (1.0 - EWMA_ALPHA) * prev,
                None => tp,
            });
        }
        self.consecutive_failures = 0;
        self.cooldown_until_unix = None;
        self.last_success_unix = Some(now_unix);
        if self.status != RouteStatus::Active {
            self.status = RouteStatus::Reachable;
        }
    }

    pub fn record_failure(&mut self, now_unix: u64) {
        self.consecutive_failures = self.consecutive_failures.saturating_add(1);
        self.last_failure_unix = Some(now_unix);
        let backoff = (60u64)
            .saturating_mul(1u64 << self.consecutive_failures.saturating_sub(1).min(5))
            .min(SILENT_BACKOFF_CAP_SECS);
        self.cooldown_until_unix = Some(now_unix.saturating_add(backoff));
        if self.kind == RouteKind::LanDirect {
            // Unreachable LAN routes are marked Skipped so they are skipped during normal
            // selection and retried ONLY if no other route connects.
            self.status = RouteStatus::Skipped;
        } else {
            self.status = RouteStatus::Failed;
        }
    }

    /// Marks a route that passed a probe but failed full session connection with a 300s cooldown
    /// to prevent LAN flapping (matching T3 Code connection supervisor policy).
    pub fn record_probe_ok_connect_failed(&mut self, now_unix: u64) {
        self.consecutive_failures = self.consecutive_failures.saturating_add(1);
        self.last_failure_unix = Some(now_unix);
        self.cooldown_until_unix = Some(now_unix.saturating_add(CONNECT_FAIL_COOLDOWN_SECS));
        if self.kind == RouteKind::LanDirect {
            self.status = RouteStatus::Skipped;
        } else {
            self.status = RouteStatus::Degraded;
        }
    }
}

/// Device-specific route table and ordering preference.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct DeviceRouteTable {
    pub user_pinned_order: bool,
    pub routes: Vec<RouteEntry>,
}

/// Planned connection attempt order separating primary candidates from skipped-LAN retry-last fallbacks.
#[derive(Debug, Clone)]
pub struct RoutePlan {
    pub primary: Vec<RouteEntry>,
    pub retry_last_skipped_lan: Vec<RouteEntry>,
}

impl RoutePlan {
    /// Complete ordered list: all primary candidates first, then skipped LAN routes ONLY if none connect.
    pub fn ordered_all(&self) -> Vec<RouteEntry> {
        let mut out = Vec::with_capacity(self.primary.len() + self.retry_last_skipped_lan.len());
        out.extend(self.primary.iter().cloned());
        out.extend(self.retry_last_skipped_lan.iter().cloned());
        out
    }
}

/// Validates a Tailscale HTTPS route URL (must be `https://` with valid host, no embedded credentials).
pub fn validate_tailscale_https_url(raw: &str) -> Result<String> {
    let trimmed = raw.trim();
    let mut parsed = Url::parse(trimmed)
        .map_err(|e| BrimdropError::InvalidRouteUrl(format!("malformed URL '{trimmed}': {e}")))?;

    if parsed.scheme() != "https" {
        return Err(BrimdropError::InvalidRouteUrl(format!(
            "Tailscale route must use https:// scheme, got '{}://'",
            parsed.scheme()
        )));
    }
    if parsed.host_str().map(str::is_empty).unwrap_or(true) {
        return Err(BrimdropError::InvalidRouteUrl(
            "Tailscale HTTPS URL must include a host".into(),
        ));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(BrimdropError::InvalidRouteUrl(
            "Tailscale HTTPS URL must not contain embedded credentials".into(),
        ));
    }
    parsed.set_fragment(None);
    let mut normalized: String = parsed.into();
    while normalized.ends_with('/') {
        normalized.pop();
    }
    Ok(normalized)
}

/// Result of a live Tailscale HTTPS endpoint health probe.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TailscaleProbeResult {
    pub url: String,
    pub reachable: bool,
    pub rtt_ms: Option<f64>,
    pub error: Option<String>,
}

/// Performs an async TCP reachability probe against a Tailscale HTTPS endpoint's host:port.
pub async fn probe_tailscale_https(raw_url: &str, timeout: Duration) -> Result<TailscaleProbeResult> {
    let normalized = validate_tailscale_https_url(raw_url)?;
    let parsed = Url::parse(&normalized)
        .map_err(|e| BrimdropError::InvalidRouteUrl(e.to_string()))?;
    let host = parsed
        .host_str()
        .ok_or_else(|| BrimdropError::InvalidRouteUrl("missing host".into()))?;
    let port = parsed.port_or_known_default().unwrap_or(443);
    let target = format!("{host}:{port}");

    let start = Instant::now();
    match tokio::time::timeout(timeout, TcpStream::connect(&target)).await {
        Ok(Ok(stream)) => {
            drop(stream);
            Ok(TailscaleProbeResult {
                url: normalized,
                reachable: true,
                rtt_ms: Some(start.elapsed().as_secs_f64() * 1000.0),
                error: None,
            })
        }
        Ok(Err(e)) => Ok(TailscaleProbeResult {
            url: normalized,
            reachable: false,
            rtt_ms: None,
            error: Some(e.to_string()),
        }),
        Err(_) => Ok(TailscaleProbeResult {
            url: normalized,
            reachable: false,
            rtt_ms: None,
            error: Some(format!("timed out after {}ms", timeout.as_millis())),
        }),
    }
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct PersistedRoutes {
    version: u32,
    devices: HashMap<String, DeviceRouteTable>,
}

/// Multi-route connection policy manager persisted to JSON.
#[derive(Debug)]
pub struct RouteManager {
    path: PathBuf,
    devices: HashMap<String, DeviceRouteTable>,
    last_saved: Option<Instant>,
    dirty: bool,
}

impl RouteManager {
    pub fn load_or_create(path: impl AsRef<Path>) -> Result<Self> {
        let path = path.as_ref().to_path_buf();
        if path.exists() {
            let raw = fs::read_to_string(&path)?;
            let persisted: PersistedRoutes = serde_json::from_str(&raw).map_err(|e| {
                BrimdropError::Storage(format!("failed to parse routes JSON: {e}"))
            })?;
            Ok(Self {
                path,
                devices: persisted.devices,
                last_saved: Some(Instant::now()),
                dirty: false,
            })
        } else {
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)?;
            }
            Ok(Self {
                path,
                devices: HashMap::new(),
                last_saved: None,
                dirty: false,
            })
        }
    }

    pub fn save(&self) -> Result<()> {
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        let persisted = PersistedRoutes {
            version: 1,
            devices: self.devices.clone(),
        };
        let json = serde_json::to_vec(&persisted)
            .map_err(|e| BrimdropError::Storage(format!("failed to serialize routes: {e}")))?;
        let tmp = self.path.with_extension("json.tmp");
        fs::write(&tmp, json)?;
        fs::rename(&tmp, &self.path)?;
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

    /// Flushes any debounced routine probe/EWMA updates to disk.
    pub fn flush(&mut self) -> Result<()> {
        if self.dirty {
            self.save_immediate()?;
        }
        Ok(())
    }

    /// Initializes default routes for a newly paired device, including any LAN/Tailscale/relay hints.
    pub fn register_device_routes(
        &mut self,
        device_id: &str,
        lan_addrs: &[String],
        tailscale_url: Option<&str>,
        relay_url: Option<&str>,
        default_permissions: RoutePermissions,
    ) -> Result<Vec<RouteEntry>> {
        let table = self.devices.entry(device_id.to_string()).or_default();

        for lan in lan_addrs {
            if SocketAddr::from_str(lan.trim()).is_ok() {
                Self::upsert_route(
                    table,
                    format!("lan:{}", lan.trim()),
                    RouteKind::LanDirect,
                    lan.trim().to_string(),
                    false,
                    default_permissions,
                );
            }
        }

        if let Some(ts) = tailscale_url {
            if let Ok(normalized) = validate_tailscale_https_url(ts) {
                Self::upsert_route(
                    table,
                    format!("tailscale:{normalized}"),
                    RouteKind::TailscaleHttps,
                    normalized,
                    false,
                    default_permissions,
                );
            }
        }

        Self::upsert_route(
            table,
            "iroh-direct".to_string(),
            RouteKind::IrohDirect,
            device_id.to_string(),
            false,
            default_permissions,
        );

        let relay_endpoint = relay_url
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("default")
            .to_string();
        Self::upsert_route(
            table,
            "iroh-relay".to_string(),
            RouteKind::IrohRelay,
            relay_endpoint,
            false,
            default_permissions,
        );

        self.save_immediate()?;
        Ok(self.list_routes(device_id))
    }

    /// Learns LAN and Tailscale addresses advertised after initial pairing and persists them.
    pub fn learn_addresses(
        &mut self,
        device_id: &str,
        lan_addrs: &[String],
        tailscale_url: Option<&str>,
        relay_url: Option<&str>,
        default_permissions: RoutePermissions,
    ) -> Result<Vec<RouteEntry>> {
        let table = self.devices.entry(device_id.to_string()).or_default();

        for lan in lan_addrs {
            let trimmed = lan.trim();
            SocketAddr::from_str(trimmed).map_err(|e| {
                BrimdropError::InvalidRouteUrl(format!("invalid LAN address '{trimmed}': {e}"))
            })?;
            Self::upsert_route(
                table,
                format!("lan:{trimmed}"),
                RouteKind::LanDirect,
                trimmed.to_string(),
                true,
                default_permissions,
            );
        }

        if let Some(ts) = tailscale_url {
            let normalized = validate_tailscale_https_url(ts)?;
            Self::upsert_route(
                table,
                format!("tailscale:{normalized}"),
                RouteKind::TailscaleHttps,
                normalized,
                true,
                default_permissions,
            );
        }

        if let Some(relay) = relay_url.map(str::trim).filter(|s| !s.is_empty()) {
            if let Some(existing) = table.routes.iter_mut().find(|r| r.route_id == "iroh-relay") {
                existing.endpoint = relay.to_string();
            } else {
                Self::upsert_route(
                    table,
                    "iroh-relay".to_string(),
                    RouteKind::IrohRelay,
                    relay.to_string(),
                    true,
                    default_permissions,
                );
            }
        }

        self.save_immediate()?;
        Ok(self.list_routes(device_id))
    }

    /// Adds or updates a validated Tailscale HTTPS route for a device.
    pub fn add_tailscale_route(
        &mut self,
        device_id: &str,
        https_url: &str,
        default_permissions: RoutePermissions,
    ) -> Result<RouteEntry> {
        let normalized = validate_tailscale_https_url(https_url)?;
        let route_id = format!("tailscale:{normalized}");
        let table = self.devices.entry(device_id.to_string()).or_default();
        Self::upsert_route(
            table,
            route_id.clone(),
            RouteKind::TailscaleHttps,
            normalized,
            true,
            default_permissions,
        );
        let entry = table
            .routes
            .iter()
            .find(|r| r.route_id == route_id)
            .cloned()
            .ok_or(BrimdropError::RouteNotFound(route_id))?;
        self.save_immediate()?;
        Ok(entry)
    }

    fn upsert_route(
        table: &mut DeviceRouteTable,
        route_id: String,
        kind: RouteKind,
        endpoint: String,
        learned_after_pairing: bool,
        default_permissions: RoutePermissions,
    ) {
        if let Some(existing) = table.routes.iter_mut().find(|r| r.route_id == route_id) {
            existing.endpoint = endpoint;
            return;
        }
        let next_priority = table.routes.len() as u32;
        table.routes.push(RouteEntry {
            route_id,
            kind,
            endpoint,
            user_priority: next_priority,
            status: RouteStatus::Unknown,
            ewma_rtt_ms: None,
            ewma_throughput_mbps: None,
            consecutive_failures: 0,
            last_success_unix: None,
            last_failure_unix: None,
            cooldown_until_unix: None,
            learned_after_pairing,
            permissions: default_permissions,
        });
    }

    /// Applies an explicit user-defined priority order for the device's routes.
    /// Requires an exact permutation of all existing route IDs (rejects duplicates or missing IDs)
    /// and preserves every route's existing permissions and trust.
    pub fn reorder_routes(
        &mut self,
        device_id: &str,
        ordered_route_ids: &[String],
    ) -> Result<Vec<RouteEntry>> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;

        if ordered_route_ids.len() != table.routes.len() {
            return Err(BrimdropError::Protocol(format!(
                "reorder_routes requires an exact permutation of all {} routes, got {}",
                table.routes.len(),
                ordered_route_ids.len()
            )));
        }

        let mut seen = std::collections::HashSet::with_capacity(ordered_route_ids.len());
        for id in ordered_route_ids {
            if !seen.insert(id.as_str()) {
                return Err(BrimdropError::Protocol(format!(
                    "duplicate route_id in reorder_routes: {id}"
                )));
            }
            if !table.routes.iter().any(|r| &r.route_id == id) {
                return Err(BrimdropError::RouteNotFound(id.clone()));
            }
        }

        for (idx, id) in ordered_route_ids.iter().enumerate() {
            if let Some(r) = table.routes.iter_mut().find(|r| &r.route_id == id) {
                r.user_priority = idx as u32;
            }
        }

        table.user_pinned_order = true;
        self.save_immediate()?;
        Ok(self.list_routes(device_id))
    }

    /// Resets transient silent backoffs and cooldowns across all devices after an OS network change.
    pub fn on_network_changed(&mut self) -> Result<()> {
        for table in self.devices.values_mut() {
            for r in &mut table.routes {
                r.cooldown_until_unix = None;
                r.consecutive_failures = 0;
                if r.status == RouteStatus::Failed {
                    r.status = RouteStatus::Unknown;
                }
            }
        }
        self.save_debounced()
    }

    /// Removes a single learned route while refusing to leave a device with 0 routes.
    pub fn remove_route(&mut self, device_id: &str, route_id: &str) -> Result<()> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;
        if table.routes.len() <= 1 {
            return Err(BrimdropError::Protocol(
                "cannot remove the last remaining route for a paired device".into(),
            ));
        }
        let before = table.routes.len();
        table.routes.retain(|r| r.route_id != route_id);
        if table.routes.len() == before {
            return Err(BrimdropError::RouteNotFound(route_id.to_string()));
        }
        self.save_immediate()
    }

    /// Resets ordering back to automatic speed-based ordering (measured EWMA RTT/throughput).
    pub fn enable_auto_speed_order(&mut self, device_id: &str) -> Result<Vec<RouteEntry>> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;
        table.user_pinned_order = false;
        self.save_immediate()?;
        Ok(self.list_routes(device_id))
    }

    /// Updates per-route permission scopes (`notifications`, `clipboard`, `files`).
    pub fn set_route_permissions(
        &mut self,
        device_id: &str,
        route_id: &str,
        permissions: RoutePermissions,
    ) -> Result<RouteEntry> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;
        let route = table
            .routes
            .iter_mut()
            .find(|r| r.route_id == route_id)
            .ok_or_else(|| BrimdropError::RouteNotFound(route_id.to_string()))?;
        route.permissions = permissions;
        let updated = route.clone();
        self.save_immediate()?;
        Ok(updated)
    }

    /// Records a probe or connection telemetry observation.
    /// Unreachable `LanDirect` routes are marked `RouteStatus::Skipped` and deprioritized.
    pub fn record_probe(
        &mut self,
        device_id: &str,
        route_id: &str,
        reachable: bool,
        rtt_ms: Option<f64>,
        throughput_mbps: Option<f64>,
        now_unix: u64,
    ) -> Result<RouteEntry> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;
        let route = table
            .routes
            .iter_mut()
            .find(|r| r.route_id == route_id)
            .ok_or_else(|| BrimdropError::RouteNotFound(route_id.to_string()))?;
        if reachable {
            route.record_success(rtt_ms, throughput_mbps, now_unix);
        } else {
            route.record_failure(now_unix);
        }
        let updated = route.clone();
        self.save_debounced()?;
        Ok(updated)
    }

    /// Marks one route as the currently active transport path for a device.
    pub fn set_active_route(
        &mut self,
        device_id: &str,
        route_id: &str,
        rtt_ms: Option<f64>,
        now_unix: u64,
    ) -> Result<RouteEntry> {
        let table = self
            .devices
            .get_mut(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;

        if !table.routes.iter().any(|r| r.route_id == route_id) {
            return Err(BrimdropError::RouteNotFound(route_id.to_string()));
        }

        let mut active_clone = None;
        for r in &mut table.routes {
            if r.route_id == route_id {
                r.status = RouteStatus::Active;
                r.record_success(rtt_ms, None, now_unix);
                r.status = RouteStatus::Active;
                active_clone = Some(r.clone());
            } else if r.status == RouteStatus::Active {
                r.status = RouteStatus::Reachable;
            }
        }
        self.save_debounced()?;
        active_clone.ok_or_else(|| BrimdropError::RouteNotFound(route_id.to_string()))
    }

    /// Builds the route connection attempt plan:
    /// - `primary`: non-skipped routes ordered by user priority (if user-reordered) or EWMA speed.
    /// - `retry_last_skipped_lan`: unreachable LAN routes marked `Skipped`, retried ONLY if no primary route connects.
    pub fn plan_connection_attempts(&self, device_id: &str) -> Result<RoutePlan> {
        let table = self
            .devices
            .get(device_id)
            .ok_or_else(|| BrimdropError::NoAvailableRoute(device_id.to_string()))?;
        if table.routes.is_empty() {
            return Err(BrimdropError::NoAvailableRoute(device_id.to_string()));
        }

        let mut primary: Vec<RouteEntry> = Vec::new();
        let mut skipped_lan: Vec<RouteEntry> = Vec::new();

        for route in &table.routes {
            if route.kind == RouteKind::LanDirect && route.status == RouteStatus::Skipped {
                skipped_lan.push(route.clone());
            } else {
                primary.push(route.clone());
            }
        }

        let cmp_fn = |a: &RouteEntry, b: &RouteEntry| -> Ordering {
            if table.user_pinned_order {
                a.user_priority
                    .cmp(&b.user_priority)
                    .then_with(|| speed_cmp(a, b))
            } else {
                speed_cmp(a, b).then_with(|| a.user_priority.cmp(&b.user_priority))
            }
        };

        primary.sort_by(cmp_fn);
        skipped_lan.sort_by(cmp_fn);

        Ok(RoutePlan {
            primary,
            retry_last_skipped_lan: skipped_lan,
        })
    }

    /// Returns routes in effective connection priority order (with skipped LAN routes at the back).
    pub fn list_routes(&self, device_id: &str) -> Vec<RouteEntry> {
        self.plan_connection_attempts(device_id)
            .map(|p| p.ordered_all())
            .unwrap_or_default()
    }

    pub fn get_route(&self, device_id: &str, route_id: &str) -> Option<&RouteEntry> {
        self.devices
            .get(device_id)?
            .routes
            .iter()
            .find(|r| r.route_id == route_id)
    }

    pub fn active_route(&self, device_id: &str) -> Option<&RouteEntry> {
        self.devices
            .get(device_id)?
            .routes
            .iter()
            .find(|r| r.status == RouteStatus::Active)
            .or_else(|| {
                self.devices
                    .get(device_id)?
                    .routes
                    .iter()
                    .find(|r| r.status != RouteStatus::Skipped && r.status != RouteStatus::Failed)
            })
    }

    pub fn can_send_notification(&self, device_id: &str, route_id: &str) -> bool {
        self.get_route(device_id, route_id)
            .map(|r| r.permissions.notifications)
            .unwrap_or(false)
    }

    pub fn can_sync_clipboard(&self, device_id: &str, route_id: &str) -> bool {
        self.get_route(device_id, route_id)
            .map(|r| r.permissions.clipboard)
            .unwrap_or(false)
    }

    pub fn can_transfer_files(&self, device_id: &str, route_id: &str) -> bool {
        self.get_route(device_id, route_id)
            .map(|r| r.permissions.files)
            .unwrap_or(false)
    }

    pub fn check_permission(
        &self,
        device_id: &str,
        route_id: &str,
        scope: ScopeKind,
    ) -> Result<()> {
        let route = self
            .get_route(device_id, route_id)
            .ok_or_else(|| BrimdropError::RouteNotFound(route_id.to_string()))?;
        if !route.permissions.allows(scope) {
            return Err(BrimdropError::PermissionDenied {
                scope: scope.as_str().to_string(),
                route_id: route_id.to_string(),
            });
        }
        Ok(())
    }

    pub fn remove_device(&mut self, device_id: &str) -> Result<()> {
        self.devices.remove(device_id);
        self.save_immediate()
    }
}

fn health_bucket(status: RouteStatus) -> u8 {
    match status {
        RouteStatus::Active => 0,
        RouteStatus::Reachable => 1,
        RouteStatus::Unknown => 2,
        RouteStatus::Degraded => 3,
        RouteStatus::Failed => 4,
        RouteStatus::Skipped => 5,
    }
}

/// Orders routes by health bucket, then measured EWMA RTT (lowest first),
/// then measured throughput (highest first), then inherent kind rank.
fn speed_cmp(a: &RouteEntry, b: &RouteEntry) -> Ordering {
    health_bucket(a.status)
        .cmp(&health_bucket(b.status))
        .then_with(|| match (a.ewma_rtt_ms, b.ewma_rtt_ms) {
            (Some(ra), Some(rb)) => ra.partial_cmp(&rb).unwrap_or(Ordering::Equal),
            (Some(_), None) => Ordering::Less,
            (None, Some(_)) => Ordering::Greater,
            (None, None) => Ordering::Equal,
        })
        .then_with(|| match (a.ewma_throughput_mbps, b.ewma_throughput_mbps) {
            (Some(ta), Some(tb)) => tb.partial_cmp(&ta).unwrap_or(Ordering::Equal),
            (Some(_), None) => Ordering::Less,
            (None, Some(_)) => Ordering::Greater,
            (None, None) => Ordering::Equal,
        })
        .then_with(|| a.kind.default_rank().cmp(&b.kind.default_rank()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn route_speed_ordering_and_unreachable_lan_skip_then_retry_last() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("routes.json");
        let mut mgr = RouteManager::load_or_create(&path).unwrap();
        let dev = "dev-1";

        mgr.register_device_routes(
            dev,
            &["192.168.1.42:54321".into()],
            Some("https://mac.tail1234.ts.net"),
            Some("https://relay.brimdrop.app"),
            RoutePermissions::all(),
        )
        .unwrap();

        // Measure RTTs: LAN fastest (2ms), Tailscale (12ms), IrohDirect (22ms), IrohRelay (65ms)
        mgr.record_probe(dev, "lan:192.168.1.42:54321", true, Some(2.0), Some(95.0), 100)
            .unwrap();
        mgr.record_probe(
            dev,
            "tailscale:https://mac.tail1234.ts.net",
            true,
            Some(12.0),
            Some(45.0),
            100,
        )
        .unwrap();
        mgr.record_probe(dev, "iroh-direct", true, Some(22.0), Some(60.0), 100)
            .unwrap();
        mgr.record_probe(dev, "iroh-relay", true, Some(65.0), Some(15.0), 100)
            .unwrap();

        let plan = mgr.plan_connection_attempts(dev).unwrap();
        let ids: Vec<_> = plan.primary.iter().map(|r| r.route_id.as_str()).collect();
        assert_eq!(
            ids,
            vec![
                "lan:192.168.1.42:54321",
                "tailscale:https://mac.tail1234.ts.net",
                "iroh-direct",
                "iroh-relay",
            ]
        );
        assert!(plan.retry_last_skipped_lan.is_empty());

        // Phone leaves home Wi-Fi -> LAN becomes unreachable => marked Skipped, removed from primary,
        // placed in retry_last_skipped_lan ONLY!
        let updated = mgr
            .record_probe(dev, "lan:192.168.1.42:54321", false, None, None, 200)
            .unwrap();
        assert_eq!(updated.status, RouteStatus::Skipped);

        let plan_away = mgr.plan_connection_attempts(dev).unwrap();
        let primary_ids: Vec<_> = plan_away
            .primary
            .iter()
            .map(|r| r.route_id.as_str())
            .collect();
        let retry_ids: Vec<_> = plan_away
            .retry_last_skipped_lan
            .iter()
            .map(|r| r.route_id.as_str())
            .collect();
        assert_eq!(
            primary_ids,
            vec![
                "tailscale:https://mac.tail1234.ts.net",
                "iroh-direct",
                "iroh-relay",
            ]
        );
        assert_eq!(retry_ids, vec!["lan:192.168.1.42:54321"]);

        // Ordered list puts skipped LAN dead last (retried only if all primary routes fail)
        let all_ids: Vec<_> = plan_away
            .ordered_all()
            .iter()
            .map(|r| r.route_id.clone())
            .collect();
        assert_eq!(all_ids.last().unwrap(), "lan:192.168.1.42:54321");
    }

    #[test]
    fn route_user_reordering_and_per_route_permissions_persist() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("routes.json");
        let dev = "dev-2";

        {
            let mut mgr = RouteManager::load_or_create(&path).unwrap();
            mgr.register_device_routes(
                dev,
                &["192.168.1.10:5000".into()],
                None,
                None,
                RoutePermissions::all(),
            )
            .unwrap();
            mgr.add_tailscale_route(
                dev,
                "https://studio.tail999.ts.net/",
                RoutePermissions::all(),
            )
            .unwrap();

            // User explicitly pins IrohDirect first, then Tailscale, then LAN, then Relay
            mgr.reorder_routes(
                dev,
                &[
                    "iroh-direct".into(),
                    "tailscale:https://studio.tail999.ts.net".into(),
                    "lan:192.168.1.10:5000".into(),
                    "iroh-relay".into(),
                ],
            )
            .unwrap();

            // Restrict Relay route to notifications only (no clipboard or file transfers over relay)
            mgr.set_route_permissions(dev, "iroh-relay", RoutePermissions::notifications_only())
                .unwrap();
        }

        // Reload and verify ordering + permissions persisted
        let mgr = RouteManager::load_or_create(&path).unwrap();
        let routes = mgr.list_routes(dev);
        assert_eq!(routes[0].route_id, "iroh-direct");
        assert_eq!(routes[1].route_id, "tailscale:https://studio.tail999.ts.net");
        assert_eq!(routes[2].route_id, "lan:192.168.1.10:5000");
        assert_eq!(routes[3].route_id, "iroh-relay");

        assert!(mgr.can_send_notification(dev, "iroh-relay"));
        assert!(!mgr.can_sync_clipboard(dev, "iroh-relay"));
        assert!(!mgr.can_transfer_files(dev, "iroh-relay"));
        assert!(mgr.can_transfer_files(dev, "iroh-direct"));

        assert!(matches!(
            mgr.check_permission(dev, "iroh-relay", ScopeKind::Files),
            Err(BrimdropError::PermissionDenied { .. })
        ));
    }

    #[test]
    fn route_learns_lan_after_pairing_and_validates_tailscale_url() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("routes.json");
        let mut mgr = RouteManager::load_or_create(&path).unwrap();
        let dev = "dev-3";

        mgr.register_device_routes(dev, &[], None, None, RoutePermissions::all())
            .unwrap();
        mgr.learn_addresses(
            dev,
            &["192.168.50.8:49152".into()],
            Some("https://macmini.tail42.ts.net"),
            None,
            RoutePermissions::all(),
        )
        .unwrap();

        let lan = mgr.get_route(dev, "lan:192.168.50.8:49152").unwrap();
        assert!(lan.learned_after_pairing);
        let ts = mgr
            .get_route(dev, "tailscale:https://macmini.tail42.ts.net")
            .unwrap();
        assert!(ts.learned_after_pairing);

        // Reject non-HTTPS Tailscale URL
        assert!(matches!(
            mgr.add_tailscale_route(dev, "http://macmini.tail42.ts.net", RoutePermissions::all()),
            Err(BrimdropError::InvalidRouteUrl(_))
        ));

        // Reject non-permutation reorder (missing or duplicate route IDs)
        assert!(mgr
            .reorder_routes(dev, &["iroh-direct".into(), "iroh-direct".into()])
            .is_err());

        // Host classification rules
        assert!(is_advertisable_lan_ip("192.168.1.42".parse().unwrap()));
        assert!(!is_advertisable_lan_ip("127.0.0.1".parse().unwrap()));
        assert!(!is_advertisable_lan_ip("169.254.10.2".parse().unwrap()));
        assert!(!is_advertisable_lan_ip("100.100.1.5".parse().unwrap()));
        assert!(!is_advertisable_lan_ip("8.8.8.8".parse().unwrap()));
        assert!(is_tailscale_host("mac.tail1234.ts.net"));
        assert!(is_tailscale_host("100.100.1.5"));
        assert!(is_virtual_interface_name("docker0"));
        assert!(!is_virtual_interface_name("en0"));
    }

    #[tokio::test]
    async fn tailscale_https_probe_accepts_https_and_rejects_http_downgrade() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let accept_task = tokio::spawn(async move {
            let _ = listener.accept().await;
        });

        let https_url = format!("https://127.0.0.1:{}/", addr.port());
        let res = probe_tailscale_https(&https_url, Duration::from_secs(2))
            .await
            .expect("https probe must succeed");
        assert!(res.reachable);
        assert!(res.rtt_ms.is_some());
        assert_eq!(res.url, format!("https://127.0.0.1:{}", addr.port()));
        let _ = accept_task.await;

        let http_url = format!("http://127.0.0.1:{}", addr.port());
        assert!(matches!(
            probe_tailscale_https(&http_url, Duration::from_secs(1)).await,
            Err(BrimdropError::InvalidRouteUrl(_))
        ));
    }
}
