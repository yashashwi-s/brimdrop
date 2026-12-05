use thiserror::Error;

#[derive(Debug, Error)]
pub enum BrimdropError {
    #[error("pairing token has expired")]
    PairingTokenExpired,

    #[error("pairing token has already been used")]
    PairingTokenAlreadyUsed,

    #[error("pairing token is invalid")]
    PairingTokenInvalid,

    #[error("invalid pairing URI: {0}")]
    InvalidPairingUri(String),

    #[error("device session not found: {0}")]
    SessionNotFound(String),

    #[error("device session has been revoked: {0}")]
    SessionRevoked(String),

    #[error("session authentication failed: {0}")]
    SessionAuthFailed(String),

    #[error("replay packet rejected: {reason}")]
    ReplayRejected { reason: String },

    #[error("packet timestamp skew {skew_secs}s exceeds allowed {max_skew_secs}s")]
    TimestampSkewRejected { skew_secs: i64, max_skew_secs: i64 },

    #[error("permission denied for scope '{scope}' on route '{route_id}'")]
    PermissionDenied { scope: String, route_id: String },

    #[error("OTP / sensitive verification code notifications are blocked by policy")]
    OtpNotificationBlocked,

    #[error("route not found: {0}")]
    RouteNotFound(String),

    #[error("invalid route URL: {0}")]
    InvalidRouteUrl(String),

    #[error("no available route for device {0}")]
    NoAvailableRoute(String),

    #[error("transfer not found: {0}")]
    TransferNotFound(String),

    #[error("chunk {chunk_index} SHA-256 mismatch (expected {expected}, got {actual})")]
    ChunkHashMismatch {
        chunk_index: u32,
        expected: String,
        actual: String,
    },

    #[error("full-file SHA-256 mismatch (expected {expected}, got {actual})")]
    FileHashMismatch { expected: String, actual: String },

    #[error("invalid chunk index {chunk_index} (total chunks: {total_chunks})")]
    InvalidChunkIndex { chunk_index: u32, total_chunks: u32 },

    #[error("transfer incomplete: {missing} chunk(s) remaining")]
    TransferIncomplete { missing: usize },

    #[error("protocol error: {0}")]
    Protocol(String),

    #[error("transport error: {0}")]
    Transport(String),

    #[error("storage error: {0}")]
    Storage(String),

    #[error("transfer declined by receiver: {0}")]
    TransferDeclined(String),

    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
}

pub type Result<T> = std::result::Result<T, BrimdropError>;
