use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::error::{BrimdropError, Result};
use crate::pairing::generate_random_bytes;

/// Default chunk size (256 KiB).
pub const DEFAULT_CHUNK_SIZE: u32 = 256 * 1024;
/// High-throughput chunk size (1 MiB) for LAN / large 1 GiB transfers.
pub const LARGE_CHUNK_SIZE: u32 = 1024 * 1024;
/// Maximum permitted chunk size (4 MiB) to keep memory bounded per stream.
pub const MAX_CHUNK_SIZE: u32 = 4 * 1024 * 1024;

pub fn hash_slice_sha256(data: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher.finalize().into()
}

/// Streams a file through SHA-256 in 1 MiB buffers so even 1+ GiB files use constant RAM.
pub fn hash_file_sha256(path: impl AsRef<Path>) -> Result<([u8; 32], u64)> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 1024 * 1024];
    let mut total_bytes = 0u64;
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
        total_bytes += n as u64;
    }
    Ok((hasher.finalize().into(), total_bytes))
}

#[cfg(unix)]
fn read_exact_at(file: &File, mut buf: &mut [u8], mut offset: u64) -> std::io::Result<()> {
    use std::os::unix::fs::FileExt;
    while !buf.is_empty() {
        match file.read_at(buf, offset) {
            Ok(0) => {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::UnexpectedEof,
                    "unexpected EOF during positional read_at",
                ));
            }
            Ok(n) => {
                buf = &mut buf[n..];
                offset += n as u64;
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

#[cfg(unix)]
fn read_up_to_at(file: &File, buf: &mut [u8], mut offset: u64) -> std::io::Result<usize> {
    use std::os::unix::fs::FileExt;
    let mut filled = 0usize;
    while filled < buf.len() {
        match file.read_at(&mut buf[filled..], offset) {
            Ok(0) => break,
            Ok(n) => {
                filled += n;
                offset += n as u64;
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(filled)
}

/// One positional read pass over an already-open file handle computing full-file SHA-256 plus
/// every `chunk_size`-aligned chunk digest without mutating the descriptor's seek cursor.
pub fn hash_file_handle_and_chunks_sha256(
    file: &File,
    chunk_size: u32,
) -> Result<([u8; 32], u64, Vec<[u8; 32]>)> {
    let cs = chunk_size.max(1) as usize;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; cs];
    let mut total_bytes = 0u64;
    let mut chunk_hashes = Vec::new();
    #[cfg(unix)]
    {
        loop {
            let filled = read_up_to_at(file, &mut buf, total_bytes)?;
            if filled == 0 {
                break;
            }
            hasher.update(&buf[..filled]);
            chunk_hashes.push(hash_slice_sha256(&buf[..filled]));
            total_bytes += filled as u64;
            if filled < cs {
                break;
            }
        }
    }
    #[cfg(not(unix))]
    {
        let mut cloned = file.try_clone()?;
        cloned.seek(SeekFrom::Start(0))?;
        loop {
            let mut filled = 0usize;
            while filled < cs {
                let n = cloned.read(&mut buf[filled..])?;
                if n == 0 {
                    break;
                }
                filled += n;
            }
            if filled == 0 {
                break;
            }
            hasher.update(&buf[..filled]);
            chunk_hashes.push(hash_slice_sha256(&buf[..filled]));
            total_bytes += filled as u64;
            if filled < cs {
                break;
            }
        }
    }
    Ok((hasher.finalize().into(), total_bytes, chunk_hashes))
}

/// One read pass computing the full-file SHA-256 plus every `chunk_size`-aligned chunk digest.
pub fn hash_file_and_chunks_sha256(
    path: impl AsRef<Path>,
    chunk_size: u32,
) -> Result<([u8; 32], u64, Vec<[u8; 32]>)> {
    let file = File::open(path)?;
    hash_file_handle_and_chunks_sha256(&file, chunk_size)
}

/// Computes `ceil(file_size / chunk_size)`, returning at least 1 for a 0-byte file
/// (or 0 if we treat 0-byte as zero chunks — using 0 chunks for empty files makes indexing exact).
pub fn compute_total_chunks(file_size: u64, chunk_size: u32) -> u32 {
    if file_size == 0 {
        return 0;
    }
    let cs = chunk_size.max(1) as u64;
    file_size.div_ceil(cs) as u32
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileManifest {
    pub transfer_id: String,
    pub batch_id: Option<String>,
    pub file_name: String,
    /// Optional safe relative path inside a dropped folder (e.g. `"Photos/Day1/img.jpg"`).
    #[serde(default)]
    pub relative_path: Option<String>,
    pub file_size: u64,
    pub chunk_size: u32,
    pub total_chunks: u32,
    pub file_sha256_hex: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BatchManifest {
    pub batch_id: String,
    pub total_files: u32,
    pub total_bytes: u64,
    pub files: Vec<FileManifest>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChunkFrame {
    pub transfer_id: String,
    pub chunk_index: u32,
    pub offset: u64,
    pub sha256: [u8; 32],
    pub data: Vec<u8>,
}

/// Persistent resume bitmap & integrity statistics stored alongside an in-flight transfer.
/// For a 1 GiB file with 256 KiB chunks (4,096 chunks), `received_bitmap` is just 512 bytes.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TransferCheckpoint {
    pub manifest: FileManifest,
    pub dest_path: PathBuf,
    pub part_path: PathBuf,
    pub received_bitmap: Vec<u8>,
    pub received_chunks: u32,
    pub received_bytes: u64,
    pub rejected_corrupt_chunks: u64,
    pub completed: bool,
}

impl TransferCheckpoint {
    pub fn new(manifest: FileManifest, dest_path: PathBuf, part_path: PathBuf) -> Self {
        let bitmap_bytes = (manifest.total_chunks as usize).div_ceil(8);
        Self {
            manifest,
            dest_path,
            part_path,
            received_bitmap: vec![0u8; bitmap_bytes],
            received_chunks: 0,
            received_bytes: 0,
            rejected_corrupt_chunks: 0,
            completed: false,
        }
    }

    pub fn is_chunk_received(&self, chunk_index: u32) -> bool {
        if chunk_index >= self.manifest.total_chunks {
            return false;
        }
        let byte_idx = (chunk_index / 8) as usize;
        let bit_mask = 1u8 << (chunk_index % 8);
        self.received_bitmap
            .get(byte_idx)
            .map(|b| (b & bit_mask) != 0)
            .unwrap_or(false)
    }

    pub fn mark_chunk_received(&mut self, chunk_index: u32, chunk_len: u64) -> bool {
        if chunk_index >= self.manifest.total_chunks {
            return false;
        }
        let byte_idx = (chunk_index / 8) as usize;
        let bit_mask = 1u8 << (chunk_index % 8);
        if let Some(slot) = self.received_bitmap.get_mut(byte_idx) {
            if (*slot & bit_mask) != 0 {
                return false;
            }
            *slot |= bit_mask;
            self.received_chunks = self.received_chunks.saturating_add(1);
            self.received_bytes = self.received_bytes.saturating_add(chunk_len);
            true
        } else {
            false
        }
    }

    pub fn missing_chunks(&self) -> Vec<u32> {
        let mut missing = Vec::new();
        for idx in 0..self.manifest.total_chunks {
            if !self.is_chunk_received(idx) {
                missing.push(idx);
            }
        }
        missing
    }

    pub fn save_to(&self, path: &Path) -> Result<()> {
        if let Some(parent) = path.parent() {
            if !parent.exists() {
                fs::create_dir_all(parent)?;
            }
        }
        let json = serde_json::to_vec(self)
            .map_err(|e| BrimdropError::Storage(format!("serialize checkpoint: {e}")))?;
        let tmp = path.with_extension("checkpoint.tmp");
        fs::write(&tmp, json)?;
        fs::rename(&tmp, path)?;
        Ok(())
    }

    pub fn load_from(path: &Path) -> Result<Self> {
        let raw = fs::read_to_string(path)?;
        serde_json::from_str(&raw)
            .map_err(|e| BrimdropError::Storage(format!("parse checkpoint: {e}")))
    }
}

/// Sanitizes an untrusted remote filename so path traversal (`../`, slashes) is impossible.
pub fn sanitize_file_name(raw: &str) -> String {
    let base = Path::new(raw)
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("file.bin");
    let cleaned: String = base
        .chars()
        .map(|c| match c {
            '/' | '\\' | '\0' => '_',
            _ => c,
        })
        .collect();
    if cleaned.is_empty() || cleaned == "." || cleaned == ".." {
        "file.bin".to_string()
    } else {
        cleaned
    }
}

/// Strictly validates and sanitizes a relative path for structure-preserving folder transfers.
/// Rejects absolute paths, `..` / `.` traversal segments, Windows drive prefixes (`C:`), NUL bytes,
/// empty segments, and excessive nesting (`> 16` levels).
pub fn sanitize_relative_path(raw: &str) -> Result<PathBuf> {
    if raw.is_empty() || raw.contains('\0') || raw.starts_with('/') || raw.starts_with('\\') {
        return Err(BrimdropError::Protocol(format!(
            "invalid relative path '{raw}'"
        )));
    }
    let normalized = raw.replace('\\', "/");
    let mut out = PathBuf::new();
    let mut depth = 0usize;
    for seg in normalized.split('/') {
        if seg.is_empty() || seg == "." || seg == ".." || seg.contains(':') {
            return Err(BrimdropError::Protocol(format!(
                "unsafe path segment '{seg}' in '{raw}'"
            )));
        }
        depth += 1;
        if depth > 16 {
            return Err(BrimdropError::Protocol(
                "relative path exceeds maximum folder depth (16)".into(),
            ));
        }
        out.push(seg);
    }
    if out.as_os_str().is_empty() {
        return Err(BrimdropError::Protocol("empty relative path".into()));
    }
    Ok(out)
}

/// Derives a deterministic content-addressed transfer ID so re-sending an interrupted
/// file (even after app restart) automatically matches its persisted resume checkpoint.
pub fn derive_transfer_id(
    file_sha256_hex: &str,
    file_size: u64,
    chunk_size: u32,
    safe_name: &str,
    batch_id: Option<&str>,
) -> String {
    let mut hasher = Sha256::new();
    hasher.update(b"brimdrop-xfer-v1:");
    hasher.update(file_sha256_hex.as_bytes());
    hasher.update(b":");
    hasher.update(file_size.to_be_bytes());
    hasher.update(b":");
    hasher.update(chunk_size.to_be_bytes());
    hasher.update(b":");
    hasher.update(safe_name.as_bytes());
    if let Some(batch) = batch_id {
        hasher.update(b":batch:");
        hasher.update(batch.as_bytes());
    }
    let digest = hasher.finalize();
    hex::encode(&digest[..16])
}

/// Resolves a non-destructive destination path when another file with different contents
/// already occupies `desired` (macOS Finder style: `photo.jpg` -> `photo (2).jpg`).
fn resolve_non_destructive_dest_path(
    desired: &Path,
    expected_sha256_hex: &str,
    expected_size: Option<u64>,
) -> PathBuf {
    if !desired.exists() {
        return desired.to_path_buf();
    }
    // Only hash candidates whose size matches (cheap metadata check first), so repeated large
    // sends never re-hash every `name (n).ext` sibling.
    let same_content = |candidate: &Path| -> bool {
        if let Some(expected) = expected_size {
            match fs::metadata(candidate) {
                Ok(m) if m.len() == expected => {}
                _ => return false,
            }
        }
        matches!(hash_file_sha256(candidate), Ok((h, _)) if hex::encode(h) == expected_sha256_hex)
    };
    // If the existing file already has the exact same SHA-256, keep the canonical path idempotently.
    if same_content(desired) {
        return desired.to_path_buf();
    }
    let parent = desired.parent().unwrap_or_else(|| Path::new("."));
    let stem = desired
        .file_stem()
        .and_then(|s| s.to_str())
        .filter(|s| !s.is_empty())
        .unwrap_or("file");
    let ext = desired.extension().and_then(|e| e.to_str());
    for n in 2..=9999u32 {
        let candidate_name = match ext {
            Some(e) if !e.is_empty() => format!("{stem} ({n}).{e}"),
            _ => format!("{stem} ({n})"),
        };
        let candidate = parent.join(candidate_name);
        if !candidate.exists() {
            return candidate;
        }
        if same_content(&candidate) {
            return candidate;
        }
    }
    desired.to_path_buf()
}

/// Streaming sender that computes manifests and reads chunks on demand in O(chunk_size) RAM.
#[derive(Debug, Clone)]
pub struct FileSender {
    pub path: PathBuf,
    /// Optional already-open handle (e.g. duplicated Android SAF `ParcelFileDescriptor`) read
    /// concurrently across stripes via stateless positional `pread` (`FileExt::read_at`) with zero
    /// `/proc/self/fd` re-opens and zero seek races.
    pub shared_file: Option<Arc<File>>,
    pub manifest: FileManifest,
    /// Per-chunk SHA-256 digests computed in the same pass as the full-file hash during
    /// `prepare`, so the send path never hashes a chunk a second time. Empty = compute on read.
    pub chunk_hashes: Arc<Vec<[u8; 32]>>,
}

impl FileSender {
    pub fn prepare(
        path: impl AsRef<Path>,
        chunk_size: u32,
        batch_id: Option<String>,
    ) -> Result<Self> {
        Self::prepare_with_relative_path(path, chunk_size, batch_id, None)
    }

    pub fn prepare_with_relative_path(
        path: impl AsRef<Path>,
        chunk_size: u32,
        batch_id: Option<String>,
        relative_path: Option<String>,
    ) -> Result<Self> {
        Self::prepare_inner(path.as_ref(), chunk_size, batch_id, relative_path, None)
    }

    /// Prepares a file whose on-disk path carries no meaningful name (e.g. `/proc/self/fd/42`
    /// for an Android SAF descriptor), using `display_name` for the manifest and transfer id.
    pub fn prepare_with_display_name(
        path: impl AsRef<Path>,
        chunk_size: u32,
        display_name: &str,
    ) -> Result<Self> {
        Self::prepare_inner(path.as_ref(), chunk_size, None, None, Some(display_name))
    }

    /// Prepares a file directly from an already-open `Arc<File>` (e.g. a `dup()`ed Unix FD from
    /// Android SAF/Photo Picker). Uses `fstat` (`file.metadata()`) and stateless positional `pread`
    /// (`read_at`) so it never touches `/proc/self/fd`, never hits scoped-storage `EACCES`, and
    /// supports lock-free concurrent 4-stripe reads.
    pub fn prepare_from_file(
        file: Arc<File>,
        chunk_size: u32,
        display_name: &str,
        batch_id: Option<String>,
        relative_path: Option<String>,
    ) -> Result<Self> {
        let meta = file.metadata()?;
        if !meta.is_file() {
            return Err(BrimdropError::Storage(
                "descriptor is not a seekable regular file".into(),
            ));
        }
        let clamped_chunk = chunk_size.clamp(4096, MAX_CHUNK_SIZE);
        let (digest, file_size, chunk_hashes) =
            hash_file_handle_and_chunks_sha256(&file, clamped_chunk)?;
        let total_chunks = compute_total_chunks(file_size, clamped_chunk);
        let file_sha256_hex = hex::encode(digest);
        let file_name = if !display_name.trim().is_empty() {
            sanitize_file_name(display_name.trim())
        } else {
            "file.bin".to_string()
        };
        let safe_rel = match relative_path {
            Some(rel) => Some(sanitize_relative_path(&rel)?.to_string_lossy().replace('\\', "/")),
            None => None,
        };
        let identity_name = safe_rel.as_deref().unwrap_or(&file_name);
        let transfer_id = derive_transfer_id(
            &file_sha256_hex,
            file_size,
            clamped_chunk,
            identity_name,
            batch_id.as_deref(),
        );
        let manifest = FileManifest {
            transfer_id,
            batch_id,
            file_name,
            relative_path: safe_rel,
            file_size,
            chunk_size: clamped_chunk,
            total_chunks,
            file_sha256_hex,
        };
        let chunk_hashes = if chunk_hashes.len() == total_chunks as usize {
            chunk_hashes
        } else {
            Vec::new()
        };
        Ok(Self {
            path: PathBuf::new(),
            shared_file: Some(file),
            manifest,
            chunk_hashes: Arc::new(chunk_hashes),
        })
    }

    fn prepare_inner(
        path: &Path,
        chunk_size: u32,
        batch_id: Option<String>,
        relative_path: Option<String>,
        display_name: Option<&str>,
    ) -> Result<Self> {
        let path = path.to_path_buf();
        let clamped_chunk = chunk_size.clamp(4096, MAX_CHUNK_SIZE);
        let (digest, file_size, chunk_hashes) = hash_file_and_chunks_sha256(&path, clamped_chunk)?;
        let total_chunks = compute_total_chunks(file_size, clamped_chunk);
        let file_sha256_hex = hex::encode(digest);
        let file_name = match display_name {
            Some(name) if !name.trim().is_empty() => sanitize_file_name(name.trim()),
            _ => path
                .file_name()
                .and_then(|n| n.to_str())
                .map(sanitize_file_name)
                .unwrap_or_else(|| "file.bin".to_string()),
        };
        let safe_rel = match relative_path {
            Some(rel) => Some(sanitize_relative_path(&rel)?.to_string_lossy().replace('\\', "/")),
            None => None,
        };
        let identity_name = safe_rel.as_deref().unwrap_or(&file_name);
        let transfer_id = derive_transfer_id(
            &file_sha256_hex,
            file_size,
            clamped_chunk,
            identity_name,
            batch_id.as_deref(),
        );

        let manifest = FileManifest {
            transfer_id,
            batch_id,
            file_name,
            relative_path: safe_rel,
            file_size,
            chunk_size: clamped_chunk,
            total_chunks,
            file_sha256_hex,
        };
        let chunk_hashes = if chunk_hashes.len() == total_chunks as usize {
            chunk_hashes
        } else {
            Vec::new()
        };
        Ok(Self {
            path,
            shared_file: None,
            manifest,
            chunk_hashes: Arc::new(chunk_hashes),
        })
    }

    /// Returns a shared read handle for concurrent positional `pread` across stripes.
    pub fn open_shared_file(&self) -> Result<Arc<File>> {
        if let Some(ref f) = self.shared_file {
            return Ok(Arc::clone(f));
        }
        Ok(Arc::new(File::open(&self.path)?))
    }

    /// Stateless positional chunk read using Unix `pread` (`FileExt::read_at`) — zero seek
    /// syscalls and zero shared-offset races across concurrent stripe workers.
    #[cfg(unix)]
    pub fn read_chunk_at(&self, file: &File, chunk_index: u32) -> Result<ChunkFrame> {
        if chunk_index >= self.manifest.total_chunks {
            return Err(BrimdropError::InvalidChunkIndex {
                chunk_index,
                total_chunks: self.manifest.total_chunks,
            });
        }
        let offset = (chunk_index as u64) * (self.manifest.chunk_size as u64);
        let remaining = self.manifest.file_size.saturating_sub(offset);
        let len = remaining.min(self.manifest.chunk_size as u64) as usize;

        let mut data = vec![0u8; len];
        read_exact_at(file, &mut data, offset)?;
        let sha256 = match self.chunk_hashes.get(chunk_index as usize) {
            Some(cached) => *cached,
            None => hash_slice_sha256(&data),
        };

        Ok(ChunkFrame {
            transfer_id: self.manifest.transfer_id.clone(),
            chunk_index,
            offset,
            sha256,
            data,
        })
    }

    /// Reads and hashes a specific chunk from an already-open file handle.
    /// On Unix, delegates to stateless positional `pread` (`read_at`) with zero seek syscalls.
    pub fn read_chunk_from(&self, file: &mut File, chunk_index: u32) -> Result<ChunkFrame> {
        #[cfg(unix)]
        {
            self.read_chunk_at(file, chunk_index)
        }
        #[cfg(not(unix))]
        {
            if chunk_index >= self.manifest.total_chunks {
                return Err(BrimdropError::InvalidChunkIndex {
                    chunk_index,
                    total_chunks: self.manifest.total_chunks,
                });
            }
            let offset = (chunk_index as u64) * (self.manifest.chunk_size as u64);
            let remaining = self.manifest.file_size.saturating_sub(offset);
            let len = remaining.min(self.manifest.chunk_size as u64) as usize;

            file.seek(SeekFrom::Start(offset))?;
            let mut data = vec![0u8; len];
            file.read_exact(&mut data)?;
            let sha256 = match self.chunk_hashes.get(chunk_index as usize) {
                Some(cached) => *cached,
                None => hash_slice_sha256(&data),
            };

            Ok(ChunkFrame {
                transfer_id: self.manifest.transfer_id.clone(),
                chunk_index,
                offset,
                sha256,
                data,
            })
        }
    }

    /// Reads and hashes a specific chunk from disk (or from the attached shared FD).
    pub fn read_chunk(&self, chunk_index: u32) -> Result<ChunkFrame> {
        #[cfg(unix)]
        {
            let file = self.open_shared_file()?;
            self.read_chunk_at(&file, chunk_index)
        }
        #[cfg(not(unix))]
        {
            let mut file = File::open(&self.path)?;
            self.read_chunk_from(&mut file, chunk_index)
        }
    }
}

/// Prepares a multi-file batch manifest (e.g. 200-photo batch transfer).
pub fn prepare_batch(paths: &[PathBuf], chunk_size: u32) -> Result<(BatchManifest, Vec<FileSender>)> {
    let batch_id = hex::encode(generate_random_bytes::<12>()?);
    let mut senders = Vec::with_capacity(paths.len());
    let mut manifests = Vec::with_capacity(paths.len());
    let mut total_bytes = 0u64;

    for path in paths {
        let sender = FileSender::prepare(path, chunk_size, Some(batch_id.clone()))?;
        total_bytes = total_bytes.saturating_add(sender.manifest.file_size);
        manifests.push(sender.manifest.clone());
        senders.push(sender);
    }

    let batch = BatchManifest {
        batch_id,
        total_files: manifests.len() as u32,
        total_bytes,
        files: manifests,
    };
    Ok((batch, senders))
}

pub const MAX_FOLDER_FILES: usize = 2000;

/// Recursively prepares a structure-preserving folder drop batch (skipping symlinks & `.DS_Store`).
/// Every file's manifest carries a sanitized `relative_path` rooted at the dropped folder name.
pub fn prepare_folder(
    folder_path: impl AsRef<Path>,
    chunk_size: u32,
) -> Result<(BatchManifest, Vec<FileSender>)> {
    let root = folder_path.as_ref();
    let meta = fs::symlink_metadata(root)?;
    if !meta.is_dir() {
        return Err(BrimdropError::Protocol(format!(
            "not a directory: {}",
            root.display()
        )));
    }
    let root_name = root
        .file_name()
        .and_then(|n| n.to_str())
        .map(sanitize_file_name)
        .unwrap_or_else(|| "Folder".to_string());

    let mut collected: Vec<(PathBuf, String)> = Vec::new();
    let mut stack: Vec<(PathBuf, String, usize)> = vec![(root.to_path_buf(), root_name, 1)];
    while let Some((dir, rel_prefix, depth)) = stack.pop() {
        if depth > 15 {
            continue;
        }
        let mut entries: Vec<_> = fs::read_dir(&dir)?.filter_map(|e| e.ok()).collect();
        entries.sort_by_key(|e| e.file_name());
        for entry in entries {
            let name_os = entry.file_name();
            let Some(name_str) = name_os.to_str() else {
                continue;
            };
            if name_str == ".DS_Store" || name_str == "Thumbs.db" || name_str.starts_with("._") {
                continue;
            }
            let path = entry.path();
            let Ok(md) = fs::symlink_metadata(&path) else {
                continue;
            };
            // Never follow symlinks to prevent escaping the dropped directory.
            if md.file_type().is_symlink() {
                continue;
            }
            let safe_seg = sanitize_file_name(name_str);
            let rel = format!("{rel_prefix}/{safe_seg}");
            if md.is_dir() {
                stack.push((path, rel, depth + 1));
            } else if md.is_file() {
                if collected.len() >= MAX_FOLDER_FILES {
                    return Err(BrimdropError::Protocol(format!(
                        "folder exceeds maximum of {MAX_FOLDER_FILES} files"
                    )));
                }
                collected.push((path, rel));
            }
        }
    }

    if collected.is_empty() {
        return Err(BrimdropError::Protocol(
            "dropped folder contains no transferable files".into(),
        ));
    }

    let batch_id = hex::encode(generate_random_bytes::<12>()?);
    let mut senders = Vec::with_capacity(collected.len());
    let mut manifests = Vec::with_capacity(collected.len());
    let mut total_bytes = 0u64;
    for (file_path, rel_path) in collected {
        let sender = FileSender::prepare_with_relative_path(
            &file_path,
            chunk_size,
            Some(batch_id.clone()),
            Some(rel_path),
        )?;
        total_bytes = total_bytes.saturating_add(sender.manifest.file_size);
        manifests.push(sender.manifest.clone());
        senders.push(sender);
    }
    Ok((
        BatchManifest {
            batch_id,
            total_files: manifests.len() as u32,
            total_bytes,
            files: manifests,
        },
        senders,
    ))
}

/// Resumable, hash-verifying file receiver with atomic checkpoint persistence,
/// instant 0-byte verified deduplication, and non-destructive collision naming.
pub struct FileReceiver {
    checkpoint_path: PathBuf,
    checkpoint: TransferCheckpoint,
    part_file: Option<File>,
    chunks_since_checkpoint_flush: u32,
    last_checkpoint_flush: Instant,
    already_verified_on_disk: bool,
}

impl FileReceiver {
    /// Opens an existing matching checkpoint to resume, instantaneously deduplicates if the exact
    /// verified file already exists on disk, or starts a fresh `.brimdrop.part` file.
    pub fn open_or_resume(
        manifest: FileManifest,
        dest_dir: impl AsRef<Path>,
        checkpoint_dir: impl AsRef<Path>,
    ) -> Result<Self> {
        let dest_dir = dest_dir.as_ref();
        let checkpoint_dir = checkpoint_dir.as_ref();
        fs::create_dir_all(dest_dir)?;
        fs::create_dir_all(checkpoint_dir)?;

        let safe_name = sanitize_file_name(&manifest.file_name);
        let dest_path = if let Some(ref rel) = manifest.relative_path {
            let safe_rel = sanitize_relative_path(rel)?;
            let joined = dest_dir.join(safe_rel);
            if let Some(parent) = joined.parent() {
                fs::create_dir_all(parent)?;
            }
            joined
        } else {
            dest_dir.join(&safe_name)
        };
        let part_parent = dest_path.parent().unwrap_or(dest_dir);
        let part_path = part_parent.join(format!("{}.{}.brimdrop.part", safe_name, manifest.transfer_id));
        let checkpoint_path = checkpoint_dir.join(format!("{}.checkpoint.json", manifest.transfer_id));

        // Fast-path content-addressed deduplication: if the exact file (same size + SHA-256)
        // is already saved at dest_path, mark all chunks complete immediately (0 network bytes).
        if dest_path.exists() {
            if let Ok(meta) = fs::metadata(&dest_path) {
                if meta.len() == manifest.file_size {
                    if let Ok((existing_hash, _)) = hash_file_sha256(&dest_path) {
                        if hex::encode(existing_hash) == manifest.file_sha256_hex {
                            let mut ckpt = TransferCheckpoint::new(
                                manifest.clone(),
                                dest_path.clone(),
                                part_path,
                            );
                            for idx in 0..manifest.total_chunks {
                                let offset = (idx as u64) * (manifest.chunk_size as u64);
                                let len = manifest
                                    .file_size
                                    .saturating_sub(offset)
                                    .min(manifest.chunk_size as u64);
                                ckpt.mark_chunk_received(idx, len);
                            }
                            ckpt.completed = true;
                            ckpt.save_to(&checkpoint_path)?;
                            return Ok(Self {
                                checkpoint_path,
                                checkpoint: ckpt,
                                part_file: None,
                                chunks_since_checkpoint_flush: 0,
                                last_checkpoint_flush: Instant::now(),
                                already_verified_on_disk: true,
                            });
                        }
                    }
                }
            }
        }

        let checkpoint = if checkpoint_path.exists() {
            match TransferCheckpoint::load_from(&checkpoint_path) {
                Ok(existing)
                    if existing.manifest.transfer_id == manifest.transfer_id
                        && existing.manifest.file_sha256_hex == manifest.file_sha256_hex
                        && existing.manifest.file_size == manifest.file_size
                        && existing.manifest.chunk_size == manifest.chunk_size
                        && existing.part_path.exists() =>
                {
                    existing
                }
                _ => TransferCheckpoint::new(manifest, dest_path, part_path),
            }
        } else {
            TransferCheckpoint::new(manifest, dest_path, part_path)
        };

        let part_file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .truncate(false)
            .open(&checkpoint.part_path)?;
        part_file.set_len(checkpoint.manifest.file_size)?;

        checkpoint.save_to(&checkpoint_path)?;

        Ok(Self {
            checkpoint_path,
            checkpoint,
            part_file: Some(part_file),
            chunks_since_checkpoint_flush: 0,
            last_checkpoint_flush: Instant::now(),
            already_verified_on_disk: false,
        })
    }

    pub fn is_already_verified_on_disk(&self) -> bool {
        self.already_verified_on_disk
    }

    pub fn checkpoint(&self) -> &TransferCheckpoint {
        &self.checkpoint
    }

    pub fn missing_chunks(&self) -> Vec<u32> {
        self.checkpoint.missing_chunks()
    }

    /// Records a rejected corrupt chunk detected on a parallel verification worker.
    pub fn record_corrupt_chunk(&mut self) -> Result<()> {
        self.checkpoint.rejected_corrupt_chunks =
            self.checkpoint.rejected_corrupt_chunks.saturating_add(1);
        self.checkpoint.save_to(&self.checkpoint_path)?;
        Ok(())
    }

    /// Writes a chunk whose SHA-256 hash has already been verified on a parallel worker thread.
    pub fn write_preverified_chunk(&mut self, chunk: &ChunkFrame) -> Result<bool> {
        if self.already_verified_on_disk {
            return Ok(false);
        }
        if chunk.transfer_id != self.checkpoint.manifest.transfer_id {
            return Err(BrimdropError::TransferNotFound(chunk.transfer_id.clone()));
        }
        if chunk.chunk_index >= self.checkpoint.manifest.total_chunks {
            return Err(BrimdropError::InvalidChunkIndex {
                chunk_index: chunk.chunk_index,
                total_chunks: self.checkpoint.manifest.total_chunks,
            });
        }

        let expected_offset =
            (chunk.chunk_index as u64) * (self.checkpoint.manifest.chunk_size as u64);
        let expected_len = self
            .checkpoint
            .manifest
            .file_size
            .saturating_sub(expected_offset)
            .min(self.checkpoint.manifest.chunk_size as u64) as usize;
        if chunk.offset != expected_offset || chunk.data.len() != expected_len {
            return Err(BrimdropError::Protocol(format!(
                "chunk {} bounds mismatch (offset={} expected={}, len={} expected={})",
                chunk.chunk_index,
                chunk.offset,
                expected_offset,
                chunk.data.len(),
                expected_len
            )));
        }

        if self.checkpoint.is_chunk_received(chunk.chunk_index) {
            return Ok(false);
        }

        let part_file = self.part_file.as_mut().ok_or_else(|| {
            BrimdropError::Storage("receiver part file handle missing".into())
        })?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::FileExt;
            part_file.write_all_at(&chunk.data, expected_offset)?;
        }
        #[cfg(not(unix))]
        {
            part_file.seek(SeekFrom::Start(expected_offset))?;
            part_file.write_all(&chunk.data)?;
        }
        self.checkpoint
            .mark_chunk_received(chunk.chunk_index, chunk.data.len() as u64);

        self.chunks_since_checkpoint_flush += 1;
        if self.chunks_since_checkpoint_flush >= 64
            && self.last_checkpoint_flush.elapsed() >= Duration::from_secs(2)
            && self.checkpoint.received_chunks < self.checkpoint.manifest.total_chunks
        {
            self.flush_checkpoint()?;
        }

        Ok(true)
    }

    /// Validates per-chunk SHA-256 hash BEFORE writing bytes to disk.
    /// Rejects tampered/corrupted chunks immediately without mutating `.part` file.
    /// Returns `Ok(true)` if newly written, `Ok(false)` if chunk was already received.
    pub fn write_chunk(&mut self, chunk: &ChunkFrame) -> Result<bool> {
        if self.already_verified_on_disk {
            return Ok(false);
        }
        if chunk.transfer_id != self.checkpoint.manifest.transfer_id {
            return Err(BrimdropError::TransferNotFound(chunk.transfer_id.clone()));
        }
        if chunk.chunk_index >= self.checkpoint.manifest.total_chunks {
            return Err(BrimdropError::InvalidChunkIndex {
                chunk_index: chunk.chunk_index,
                total_chunks: self.checkpoint.manifest.total_chunks,
            });
        }

        let expected_offset =
            (chunk.chunk_index as u64) * (self.checkpoint.manifest.chunk_size as u64);
        let expected_len = self
            .checkpoint
            .manifest
            .file_size
            .saturating_sub(expected_offset)
            .min(self.checkpoint.manifest.chunk_size as u64) as usize;
        if chunk.offset != expected_offset || chunk.data.len() != expected_len {
            return Err(BrimdropError::Protocol(format!(
                "chunk {} bounds mismatch (offset={} expected={}, len={} expected={})",
                chunk.chunk_index,
                chunk.offset,
                expected_offset,
                chunk.data.len(),
                expected_len
            )));
        }

        // Per-chunk SHA-256 verification BEFORE touching disk!
        let actual_hash = hash_slice_sha256(&chunk.data);
        if actual_hash != chunk.sha256 {
            self.record_corrupt_chunk()?;
            return Err(BrimdropError::ChunkHashMismatch {
                chunk_index: chunk.chunk_index,
                expected: hex::encode(chunk.sha256),
                actual: hex::encode(actual_hash),
            });
        }

        self.write_preverified_chunk(chunk)
    }

    pub fn flush_checkpoint(&mut self) -> Result<()> {
        if let Some(ref mut f) = self.part_file {
            f.flush()?;
        }
        self.checkpoint.save_to(&self.checkpoint_path)?;
        self.chunks_since_checkpoint_flush = 0;
        self.last_checkpoint_flush = Instant::now();
        Ok(())
    }

    /// Verifies completeness and full-file SHA-256 before atomically promoting `.part` to a
    /// non-destructive final destination (auto-renaming `name (2).ext` if a different file exists).
    pub fn finalize(&mut self) -> Result<PathBuf> {
        if self.already_verified_on_disk {
            self.checkpoint.completed = true;
            self.checkpoint.save_to(&self.checkpoint_path)?;
            return Ok(self.checkpoint.dest_path.clone());
        }
        let missing = self.checkpoint.missing_chunks();
        if !missing.is_empty() {
            return Err(BrimdropError::TransferIncomplete {
                missing: missing.len(),
            });
        }
        let part_file = self.part_file.as_mut().ok_or_else(|| {
            BrimdropError::Storage("receiver part file handle missing during finalize".into())
        })?;
        part_file.flush()?;

        // Stream the already-open part_file from offset 0 through SHA-256 (avoids extra open/fsync stalls).
        part_file.seek(SeekFrom::Start(0))?;
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; 1024 * 1024];
        let mut actual_size = 0u64;
        loop {
            let n = part_file.read(&mut buf)?;
            if n == 0 {
                break;
            }
            hasher.update(&buf[..n]);
            actual_size += n as u64;
        }
        let actual_digest: [u8; 32] = hasher.finalize().into();
        let actual_hex = hex::encode(actual_digest);
        if actual_size != self.checkpoint.manifest.file_size
            || actual_hex != self.checkpoint.manifest.file_sha256_hex
        {
            return Err(BrimdropError::FileHashMismatch {
                expected: self.checkpoint.manifest.file_sha256_hex.clone(),
                actual: actual_hex,
            });
        }

        // Release file handle before atomic rename.
        self.part_file = None;
        let final_dest = resolve_non_destructive_dest_path(
            &self.checkpoint.dest_path,
            &self.checkpoint.manifest.file_sha256_hex,
            Some(self.checkpoint.manifest.file_size),
        );
        self.checkpoint.dest_path = final_dest.clone();
        fs::rename(&self.checkpoint.part_path, &final_dest)?;
        self.checkpoint.completed = true;
        self.checkpoint.save_to(&self.checkpoint_path)?;
        Ok(final_dest)
    }
}

/// Summary accounting returned after completing a multi-file batch transfer.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BatchTransferSummary {
    pub batch_id: String,
    pub files_completed: u32,
    pub total_bytes: u64,
    pub corrupt_files: u32,
    pub rejected_corrupt_chunks: u64,
    pub elapsed_ms: u64,
    pub throughput_mbps: f64,
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn chunked_transfer_rejects_corrupt_chunk_and_resumes_cleanly_with_sha256() {
        let src_dir = tempdir().unwrap();
        let dst_dir = tempdir().unwrap();
        let ckpt_dir = tempdir().unwrap();

        // Create a deterministic 2.5 MiB test file (10 chunks at 256 KiB)
        let src_path = src_dir.path().join("vacation_video.mp4");
        let payload: Vec<u8> = (0..2_500_000usize)
            .map(|i| ((i * 31 + 17) & 0xff) as u8)
            .collect();
        fs::write(&src_path, &payload).unwrap();

        let sender = FileSender::prepare(&src_path, DEFAULT_CHUNK_SIZE, None).unwrap();
        assert_eq!(sender.manifest.total_chunks, 10);

        // Phase 1: Receive chunks 0..5, then inject a corrupted chunk 5, then drop receiver (simulate disconnect!)
        {
            let mut receiver =
                FileReceiver::open_or_resume(sender.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                    .unwrap();
            for idx in 0..5 {
                let chunk = sender.read_chunk(idx).unwrap();
                assert!(receiver.write_chunk(&chunk).unwrap());
            }

            // Tamper with chunk 5 payload without updating its sha256 -> MUST reject immediately
            let mut tampered = sender.read_chunk(5).unwrap();
            tampered.data[128] ^= 0xff;
            let err = receiver.write_chunk(&tampered).expect_err("corrupt chunk must fail");
            assert!(matches!(err, BrimdropError::ChunkHashMismatch { chunk_index: 5, .. }));
            assert_eq!(receiver.checkpoint().rejected_corrupt_chunks, 1);
            assert!(!receiver.checkpoint().is_chunk_received(5));

            receiver.flush_checkpoint().unwrap();
        }

        // Phase 2: Re-open receiver from persisted checkpoint -> only chunks 5..10 should be missing!
        let mut resumed =
            FileReceiver::open_or_resume(sender.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                .unwrap();
        let missing = resumed.missing_chunks();
        assert_eq!(missing, vec![5, 6, 7, 8, 9]);
        assert_eq!(resumed.checkpoint().rejected_corrupt_chunks, 1);

        // Re-sending an already received chunk is idempotent (Ok(false))
        let dup = sender.read_chunk(0).unwrap();
        assert!(!resumed.write_chunk(&dup).unwrap());

        // Send only missing chunks
        for idx in missing {
            let chunk = sender.read_chunk(idx).unwrap();
            assert!(resumed.write_chunk(&chunk).unwrap());
        }

        // Finalize verifies full-file SHA-256 and promotes atomically
        let final_path = resumed.finalize().unwrap();
        assert_eq!(fs::read(&final_path).unwrap(), payload);
        let (final_hash, _) = hash_file_sha256(&final_path).unwrap();
        assert_eq!(hex::encode(final_hash), sender.manifest.file_sha256_hex);
    }

    #[test]
    fn bitmap_supports_1gib_checkpoint_compactly() {
        let manifest = FileManifest {
            transfer_id: "big-1gb".into(),
            batch_id: None,
            file_name: "archive.tar".into(),
            relative_path: None,
            file_size: 1024 * 1024 * 1024, // 1 GiB
            chunk_size: DEFAULT_CHUNK_SIZE, // 256 KiB -> 4096 chunks
            total_chunks: compute_total_chunks(1024 * 1024 * 1024, DEFAULT_CHUNK_SIZE),
            file_sha256_hex: "00".repeat(32),
        };
        assert_eq!(manifest.total_chunks, 4096);
        let mut ckpt = TransferCheckpoint::new(
            manifest,
            PathBuf::from("/tmp/archive.tar"),
            PathBuf::from("/tmp/archive.tar.part"),
        );
        assert_eq!(ckpt.received_bitmap.len(), 512);
        ckpt.mark_chunk_received(0, DEFAULT_CHUNK_SIZE as u64);
        ckpt.mark_chunk_received(4095, DEFAULT_CHUNK_SIZE as u64);
        assert!(ckpt.is_chunk_received(0));
        assert!(!ckpt.is_chunk_received(1));
        assert!(ckpt.is_chunk_received(4095));
        assert_eq!(ckpt.missing_chunks().len(), 4094);
    }

    #[test]
    fn deterministic_resume_across_fresh_sender_and_instant_dedup_skip() {
        let src_dir = tempdir().unwrap();
        let dst_dir = tempdir().unwrap();
        let ckpt_dir = tempdir().unwrap();

        let src_path = src_dir.path().join("clip.mov");
        let payload: Vec<u8> = (0..1_200_000usize).map(|i| ((i * 19 + 5) & 0xff) as u8).collect();
        fs::write(&src_path, &payload).unwrap();

        // First sender delivers 2 of 5 chunks then "crashes"
        let sender_a = FileSender::prepare(&src_path, DEFAULT_CHUNK_SIZE, None).unwrap();
        {
            let mut rx =
                FileReceiver::open_or_resume(sender_a.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                    .unwrap();
            for idx in 0..2 {
                rx.write_chunk(&sender_a.read_chunk(idx).unwrap()).unwrap();
            }
            rx.flush_checkpoint().unwrap();
        }

        // Brand-new sender instance after app restart produces identical content-addressed transfer_id!
        let sender_b = FileSender::prepare(&src_path, DEFAULT_CHUNK_SIZE, None).unwrap();
        assert_eq!(sender_a.manifest.transfer_id, sender_b.manifest.transfer_id);

        let mut rx_resumed =
            FileReceiver::open_or_resume(sender_b.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                .unwrap();
        let missing = rx_resumed.missing_chunks();
        assert_eq!(missing, vec![2, 3, 4]);
        for idx in missing {
            rx_resumed.write_chunk(&sender_b.read_chunk(idx).unwrap()).unwrap();
        }
        let saved = rx_resumed.finalize().unwrap();
        assert_eq!(saved, dst_dir.path().join("clip.mov"));

        // Re-sending the exact same already-delivered file triggers instant 0-byte verified dedup skip!
        let mut rx_dedup =
            FileReceiver::open_or_resume(sender_b.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                .unwrap();
        assert!(rx_dedup.is_already_verified_on_disk());
        assert!(rx_dedup.missing_chunks().is_empty());
        assert_eq!(rx_dedup.finalize().unwrap(), saved);
    }

    #[test]
    fn finalize_disambiguates_colliding_filenames_without_overwriting() {
        let src_dir = tempdir().unwrap();
        let dst_dir = tempdir().unwrap();
        let ckpt_dir = tempdir().unwrap();

        let p1 = src_dir.path().join("Screenshot.png");
        fs::write(&p1, b"first screenshot bytes").unwrap();
        let s1 = FileSender::prepare(&p1, DEFAULT_CHUNK_SIZE, None).unwrap();
        let mut rx1 = FileReceiver::open_or_resume(s1.manifest.clone(), dst_dir.path(), ckpt_dir.path()).unwrap();
        rx1.write_chunk(&s1.read_chunk(0).unwrap()).unwrap();
        let saved1 = rx1.finalize().unwrap();
        assert_eq!(saved1.file_name().unwrap(), "Screenshot.png");

        // Second DIFFERENT screenshot with the same filename must NEVER overwrite the first!
        fs::write(&p1, b"second different screenshot bytes").unwrap();
        let s2 = FileSender::prepare(&p1, DEFAULT_CHUNK_SIZE, None).unwrap();
        assert_ne!(s1.manifest.transfer_id, s2.manifest.transfer_id);
        let mut rx2 = FileReceiver::open_or_resume(s2.manifest.clone(), dst_dir.path(), ckpt_dir.path()).unwrap();
        rx2.write_chunk(&s2.read_chunk(0).unwrap()).unwrap();
        let saved2 = rx2.finalize().unwrap();
        assert_eq!(saved2.file_name().unwrap(), "Screenshot (2).png");
        assert_eq!(fs::read(&saved1).unwrap(), b"first screenshot bytes");
        assert_eq!(fs::read(&saved2).unwrap(), b"second different screenshot bytes");
    }

    #[test]
    fn folder_transfer_preserves_directory_tree_and_blocks_path_traversal() {
        assert!(sanitize_relative_path("../etc/passwd").is_err());
        assert!(sanitize_relative_path("/etc/passwd").is_err());
        assert!(sanitize_relative_path("Trip/../../escape.txt").is_err());
        assert!(sanitize_relative_path("C:/Windows/win.ini").is_err());
        assert_eq!(
            sanitize_relative_path("Trip/Day1/photo.jpg").unwrap(),
            PathBuf::from("Trip/Day1/photo.jpg")
        );

        let src_root = tempdir().unwrap();
        let trip_dir = src_root.path().join("KyotoTrip");
        fs::create_dir_all(trip_dir.join("Day1/RAW")).unwrap();
        fs::write(trip_dir.join("notes.txt"), b"ramen spots").unwrap();
        fs::write(trip_dir.join("Day1/RAW/shrine.jpg"), b"jpeg-bytes-12345").unwrap();
        fs::write(trip_dir.join(".DS_Store"), b"skip me").unwrap();

        let (batch, senders) = prepare_folder(&trip_dir, DEFAULT_CHUNK_SIZE).unwrap();
        assert_eq!(batch.total_files, 2);

        let dst_dir = tempdir().unwrap();
        let ckpt_dir = tempdir().unwrap();
        for sender in &senders {
            let mut rx =
                FileReceiver::open_or_resume(sender.manifest.clone(), dst_dir.path(), ckpt_dir.path())
                    .unwrap();
            for idx in rx.missing_chunks() {
                rx.write_chunk(&sender.read_chunk(idx).unwrap()).unwrap();
            }
            rx.finalize().unwrap();
        }
        assert_eq!(fs::read(dst_dir.path().join("KyotoTrip/notes.txt")).unwrap(), b"ramen spots");
        assert_eq!(
            fs::read(dst_dir.path().join("KyotoTrip/Day1/RAW/shrine.jpg")).unwrap(),
            b"jpeg-bytes-12345"
        );
        assert!(!dst_dir.path().join("KyotoTrip/.DS_Store").exists());
    }

    #[cfg(unix)]
    #[test]
    fn prepare_from_file_and_concurrent_pread_four_stripes_zero_corruption() {
        let src_dir = tempdir().unwrap();
        let src_path = src_dir.path().join("striped_5m.bin");
        let payload_len = 5 * 1024 * 1024 + 1337usize;
        let payload: Vec<u8> = (0..payload_len)
            .map(|i| ((i.wrapping_mul(131) ^ (i >> 7) ^ 0x5A) & 0xff) as u8)
            .collect();
        fs::write(&src_path, &payload).unwrap();

        let mut raw_file = File::open(&src_path).unwrap();
        // Move the shared open-file-description offset far from 0 to prove stateless `pread`
        // ignores and never races on the kernel seek cursor.
        raw_file.seek(SeekFrom::Start(123_456)).unwrap();
        let shared = Arc::new(raw_file);

        let sender = FileSender::prepare_from_file(
            Arc::clone(&shared),
            LARGE_CHUNK_SIZE,
            "striped_5m.bin",
            None,
            None,
        )
        .unwrap();
        assert_eq!(sender.manifest.file_size, payload_len as u64);
        assert_eq!(sender.manifest.total_chunks, 6);

        let expected_sha = hex::encode(hash_slice_sha256(&payload));
        assert_eq!(sender.manifest.file_sha256_hex, expected_sha);

        // Read all 6 chunks concurrently across 4 OS threads sharing the exact same Arc<File>.
        let sender_arc = Arc::new(sender);
        let payload_arc = Arc::new(payload);
        let mut handles = Vec::new();
        for stripe in 0..4u32 {
            let s = Arc::clone(&sender_arc);
            let f = Arc::clone(&shared);
            let p = Arc::clone(&payload_arc);
            handles.push(std::thread::spawn(move || {
                let mut idx = stripe;
                while idx < s.manifest.total_chunks {
                    let frame = s.read_chunk_at(&f, idx).unwrap();
                    let start = frame.offset as usize;
                    let end = start + frame.data.len();
                    assert_eq!(frame.data, &p[start..end], "chunk {idx} bytes corrupted");
                    assert_eq!(hash_slice_sha256(&frame.data), frame.sha256);
                    idx += 4;
                }
            }));
        }
        for h in handles {
            h.join().unwrap();
        }
    }
}
