mod compare;

use std::fs::{self, File};
use std::io::Write;
use std::path::PathBuf;
use std::time::{Duration, Instant};

use serde::Serialize;
use tempfile::tempdir;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use brimdrop_core::pairing::now_unix_secs;
use brimdrop_core::protocol::{
    read_envelope, write_envelope, MediaAction, WireEnvelope, WireFrame,
};
use brimdrop_core::transfer::{
    hash_file_sha256, prepare_batch, FileSender, DEFAULT_CHUNK_SIZE, LARGE_CHUNK_SIZE,
};
use brimdrop_core::transport::{
    recv_batch_over_connection, recv_file_on_stream, recv_file_striped_over_connection,
    send_batch_over_connection, send_file_over_connection, send_file_striped_over_connection,
    IrohTransport, TransportConfig, CONTROL_STREAM_PRIORITY,
};

#[derive(Debug, Serialize)]
struct DirectThroughputResult {
    payload_bytes: u64,
    payload_mib: f64,
    chunk_size_bytes: u32,
    elapsed_ms: u64,
    throughput_mbps: f64,
    throughput_mibs: f64,
    sha256_match: bool,
    quic_stats: compare::QuicStatsSnapshot,
    gate_mbps: f64,
    passed: bool,
}

#[derive(Debug, Serialize)]
struct PhotoBatchResult {
    file_count: u32,
    total_bytes: u64,
    total_mib: f64,
    concurrency: usize,
    elapsed_ms: u64,
    throughput_mbps: f64,
    verified_files: u32,
    corrupt_files: u32,
    gate_mbps: f64,
    passed: bool,
}

#[derive(Debug, Serialize)]
struct ReconnectStressResult {
    iterations: usize,
    latencies_ms: Vec<u64>,
    min_ms: u64,
    p50_ms: u64,
    p95_ms: u64,
    max_ms: u64,
    gate_ms: u64,
    passed: bool,
}

#[derive(Debug, Serialize)]
struct OneGibResumeResult {
    payload_bytes: u64,
    payload_mib: f64,
    total_chunks: u32,
    chunks_before_interrupt: usize,
    chunks_on_resume: usize,
    corrupt_chunks_rejected: u64,
    reconnect_ms: u64,
    total_transfer_ms: u64,
    effective_mbps: f64,
    final_sha256_match: bool,
    passed: bool,
}

#[derive(Debug, Serialize)]
struct HolBlockingComparison {
    bulk_payload_mib: f64,
    urgent_notifications: usize,
    brimdrop_quic_bulk_mbps: f64,
    brimdrop_quic_notif_p50_us: u64,
    brimdrop_quic_notif_p95_us: u64,
    brimdrop_quic_notif_p99_us: u64,
    single_tcp_bulk_mbps: f64,
    single_tcp_notif_p50_us: u64,
    single_tcp_notif_p95_us: u64,
    single_tcp_notif_p99_us: u64,
    quic_p99_speedup_x: f64,
    passed: bool,
}

#[derive(Debug, Serialize)]
struct SpikeBenchReport {
    protocol_alpn: String,
    direct_throughput: DirectThroughputResult,
    photo_batch_200: PhotoBatchResult,
    reconnect_stress_20: ReconnectStressResult,
    one_gib_resumable: OneGibResumeResult,
    hol_blocking_vs_tcp: HolBlockingComparison,
    all_gates_passed: bool,
}

fn fill_deterministic_file(path: &PathBuf, total_bytes: usize, seed: u8) {
    let mut f = File::create(path).expect("create payload file");
    let block_len = 1024 * 1024;
    let mut block = vec![0u8; block_len];
    let mut remaining = total_bytes;
    let mut idx = 0usize;
    while remaining > 0 {
        let n = remaining.min(block_len);
        for (i, b) in block[..n].iter_mut().enumerate() {
            *b = ((i.wrapping_mul(37) ^ idx.wrapping_mul(131) ^ (seed as usize)) & 0xff) as u8;
        }
        f.write_all(&block[..n]).expect("write block");
        remaining -= n;
        idx += 1;
    }
    f.flush().expect("flush payload");
}

fn percentile_u64(sorted: &[u64], pct: usize) -> u64 {
    if sorted.is_empty() {
        return 0;
    }
    let idx = ((sorted.len().saturating_sub(1)) * pct) / 100;
    sorted[idx]
}

async fn bench_direct_128mib() -> DirectThroughputResult {
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("tx");
    let dir_rx = tmp.path().join("rx");
    let dst_dir = tmp.path().join("dst");
    let ckpt_dir = tmp.path().join("ckpt");
    let payload_bytes = 128 * 1024 * 1024usize;
    let src = tmp.path().join("direct_128mib.bin");
    fill_deterministic_file(&src, payload_bytes, 0x42);

    let sender = FileSender::prepare(&src, LARGE_CHUNK_SIZE, None).unwrap();
    let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx))
        .await
        .unwrap();
    let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx))
        .await
        .unwrap();
    let rx_addr = rx.endpoint_addr();
    tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)
        .unwrap();

    let rx_task = tokio::spawn({
        let rx = rx.clone();
        let dst = dst_dir.clone();
        let ckpt = ckpt_dir.clone();
        async move {
            let conn = rx.accept_connection().await.unwrap();
            let out = recv_file_striped_over_connection(&conn, &dst, &ckpt)
                .await
                .unwrap();
            let _ = conn.closed().await;
            out
        }
    });

    let conn = tx.connect_addr(rx_addr).await.unwrap();
    let started = Instant::now();
    let send_out = send_file_striped_over_connection(&conn, &sender, 4, None, false)
        .await
        .unwrap();
    let elapsed_ms = started.elapsed().as_millis().max(1) as u64;
    let quic_stats = compare::capture_quic_stats(&conn);
    conn.close(0u32.into(), b"done");

    let recv_out = rx_task.await.unwrap();
    let (recv_hash, _) = hash_file_sha256(recv_out.final_path.as_ref().unwrap()).unwrap();
    let sha256_match =
        send_out.completed && recv_out.completed && hex::encode(recv_hash) == sender.manifest.file_sha256_hex;
    let payload_mib = payload_bytes as f64 / (1024.0 * 1024.0);
    let secs = elapsed_ms as f64 / 1000.0;
    let throughput_mbps = (payload_bytes as f64 / 1_000_000.0) / secs;
    let throughput_mibs = payload_mib / secs;

    tx.close().await;
    rx.close().await;

    DirectThroughputResult {
        payload_bytes: payload_bytes as u64,
        payload_mib,
        chunk_size_bytes: LARGE_CHUNK_SIZE,
        elapsed_ms,
        throughput_mbps,
        throughput_mibs,
        sha256_match,
        quic_stats,
        gate_mbps: 40.0,
        passed: sha256_match && throughput_mbps > 40.0,
    }
}

async fn bench_200_photos() -> PhotoBatchResult {
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("tx");
    let dir_rx = tmp.path().join("rx");
    let src_dir = tmp.path().join("photos_src");
    let dst_dir = tmp.path().join("photos_dst");
    let ckpt_dir = tmp.path().join("photos_ckpt");
    fs::create_dir_all(&src_dir).unwrap();

    let file_count = 200usize;
    let per_photo_bytes = 1280 * 1024usize; // 1.25 MiB * 200 = 250 MiB
    let mut paths = Vec::with_capacity(file_count);
    for i in 0..file_count {
        let p = src_dir.join(format!("PXL_{i:04}.jpg"));
        fill_deterministic_file(&p, per_photo_bytes, (i & 0xff) as u8);
        paths.push(p);
    }

    let (batch, senders) = prepare_batch(&paths, DEFAULT_CHUNK_SIZE).unwrap();
    let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx))
        .await
        .unwrap();
    let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx))
        .await
        .unwrap();
    let rx_addr = rx.endpoint_addr();
    tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)
        .unwrap();

    let rx_task = tokio::spawn({
        let rx = rx.clone();
        let dst = dst_dir.clone();
        let ckpt = ckpt_dir.clone();
        async move {
            let conn = rx.accept_connection().await.unwrap();
            let outs = recv_batch_over_connection(&conn, file_count, dst, ckpt)
                .await
                .unwrap();
            let _ = conn.closed().await;
            outs
        }
    });

    let conn = tx.connect_addr(rx_addr).await.unwrap();
    let concurrency = 8;
    let summary = send_batch_over_connection(&conn, &batch, &senders, concurrency)
        .await
        .unwrap();
    conn.close(0u32.into(), b"done");

    let recv_outs = rx_task.await.unwrap();
    let mut recv_by_id = std::collections::HashMap::with_capacity(recv_outs.len());
    for o in recv_outs {
        recv_by_id.insert(o.manifest.transfer_id.clone(), o);
    }
    let mut verified_files = 0u32;
    let mut corrupt_files = 0u32;
    for s in &senders {
        if let Some(o) = recv_by_id.get(&s.manifest.transfer_id) {
            if let Some(ref path) = o.final_path {
                if let Ok((h, _)) = hash_file_sha256(path) {
                    if hex::encode(h) == s.manifest.file_sha256_hex {
                        verified_files += 1;
                        continue;
                    }
                }
            }
        }
        corrupt_files += 1;
    }

    tx.close().await;
    rx.close().await;

    let total_mib = summary.total_bytes as f64 / (1024.0 * 1024.0);
    PhotoBatchResult {
        file_count: file_count as u32,
        total_bytes: summary.total_bytes,
        total_mib,
        concurrency,
        elapsed_ms: summary.elapsed_ms,
        throughput_mbps: summary.throughput_mbps,
        verified_files,
        corrupt_files,
        gate_mbps: 20.0,
        passed: verified_files == file_count as u32
            && corrupt_files == 0
            && summary.throughput_mbps > 20.0,
    }
}

async fn bench_reconnect_stress_20() -> ReconnectStressResult {
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("tx");
    let dir_rx = tmp.path().join("rx");
    let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx))
        .await
        .unwrap();
    let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx))
        .await
        .unwrap();
    let rx_addr = rx.endpoint_addr();
    tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)
        .unwrap();

    let iterations = 20usize;
    let accept_task = tokio::spawn({
        let rx = rx.clone();
        async move {
            for _ in 0..iterations {
                if let Ok(conn) = rx.accept_connection().await {
                    if let Ok((mut s, mut r)) = conn.accept_bi().await {
                        if let Ok(env) = read_envelope(&mut r).await {
                            let reply = WireEnvelope::seal(
                                "rx".into(),
                                "bench-token",
                                env.seq,
                                now_unix_secs(),
                                WireFrame::SessionAuthAck {
                                    ok: true,
                                    reason: None,
                                },
                            )
                            .unwrap();
                            let _ = write_envelope(&mut s, &reply).await;
                            let _ = s.finish();
                        }
                    }
                    let _ = conn.closed().await;
                }
            }
        }
    });

    let mut latencies_ms = Vec::with_capacity(iterations);
    for seq in 1..=(iterations as u64) {
        let (conn, ms) = tx
            .fast_reconnect(rx_addr.clone(), Duration::from_secs(3))
            .await
            .unwrap();
        let auth_start = Instant::now();
        let (mut s, mut r) = conn.open_bi().await.unwrap();
        let env = WireEnvelope::seal(
            "tx".into(),
            "bench-token",
            seq,
            now_unix_secs(),
            WireFrame::SessionAuth {
                session_token: "bench-token".into(),
                device_name: "Pixel 9 Pro".into(),
            },
        )
        .unwrap();
        write_envelope(&mut s, &env).await.unwrap();
        s.finish().unwrap();
        let ack = read_envelope(&mut r).await.unwrap();
        assert!(matches!(ack.frame, WireFrame::SessionAuthAck { ok: true, .. }));
        let total_ms = ms + auth_start.elapsed().as_millis() as u64;
        latencies_ms.push(total_ms);
        conn.close(0u32.into(), b"cycle");
    }

    let _ = accept_task.await;
    tx.close().await;
    rx.close().await;

    let mut sorted = latencies_ms.clone();
    sorted.sort_unstable();
    let min_ms = sorted[0];
    let p50_ms = percentile_u64(&sorted, 50);
    let p95_ms = percentile_u64(&sorted, 95);
    let max_ms = *sorted.last().unwrap();

    ReconnectStressResult {
        iterations,
        latencies_ms,
        min_ms,
        p50_ms,
        p95_ms,
        max_ms,
        gate_ms: 3000,
        passed: max_ms < 3000,
    }
}

async fn bench_1gib_resumable() -> OneGibResumeResult {
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("tx");
    let dir_rx = tmp.path().join("rx");
    let dst_dir = tmp.path().join("dst");
    let ckpt_dir = tmp.path().join("ckpt");

    // Real 1 GiB (1024 MiB) payload streamed in 4 MiB chunks -> 256 chunks
    let payload_bytes = 1024 * 1024 * 1024usize;
    let chunk_size = 4 * 1024 * 1024u32;
    let src = tmp.path().join("movie_1gib.bin");
    fill_deterministic_file(&src, payload_bytes, 0x99);

    let sender = FileSender::prepare(&src, chunk_size, None).unwrap();
    let total_chunks = sender.manifest.total_chunks;
    let interrupt_at = (total_chunks as usize) / 4; // drop at 25% (64 chunks = 256 MiB)

    let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx))
        .await
        .unwrap();
    let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx))
        .await
        .unwrap();
    let rx_addr = rx.endpoint_addr();
    tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)
        .unwrap();

    // Phase 1: send first 25% over 4 parallel striped QUIC streams then forcibly drop connection
    let rx_p1 = tokio::spawn({
        let rx = rx.clone();
        let dst = dst_dir.clone();
        let ckpt = ckpt_dir.clone();
        async move {
            let conn = rx.accept_connection().await.unwrap();
            recv_file_striped_over_connection(&conn, &dst, &ckpt)
                .await
                .unwrap()
        }
    });

    let started_p1 = Instant::now();
    let conn1 = tx.connect_addr(rx_addr.clone()).await.unwrap();
    let send_p1 = send_file_striped_over_connection(&conn1, &sender, 4, Some(interrupt_at), false)
        .await
        .unwrap();
    let p1_ms = started_p1.elapsed().as_millis() as u64;
    conn1.close(0u32.into(), b"kill-mid-1gib");
    let recv_p1 = rx_p1.await.unwrap();
    assert!(!recv_p1.completed);

    // Phase 2: fast reconnect + corrupt chunk injection + resume remaining 75% over 4 striped streams
    let rx_p2 = tokio::spawn({
        let rx = rx.clone();
        let dst = dst_dir.clone();
        let ckpt = ckpt_dir.clone();
        async move {
            let conn = rx.accept_connection().await.unwrap();
            let out = recv_file_striped_over_connection(&conn, &dst, &ckpt)
                .await
                .unwrap();
            let _ = conn.closed().await;
            out
        }
    });

    let (conn2, reconnect_ms) = tx
        .fast_reconnect(rx_addr, Duration::from_secs(3))
        .await
        .unwrap();
    let started_p2 = Instant::now();
    let send_p2 = send_file_striped_over_connection(&conn2, &sender, 4, None, true)
        .await
        .unwrap();
    let p2_ms = started_p2.elapsed().as_millis() as u64;
    conn2.close(0u32.into(), b"done");

    let recv_p2 = rx_p2.await.unwrap();
    let (final_hash, _) = hash_file_sha256(recv_p2.final_path.as_ref().unwrap()).unwrap();
    let final_sha256_match =
        send_p2.completed && recv_p2.completed && hex::encode(final_hash) == sender.manifest.file_sha256_hex;

    let total_transfer_ms = (p1_ms + p2_ms).max(1);
    let payload_mib = payload_bytes as f64 / (1024.0 * 1024.0);
    let effective_mbps = payload_mib / (total_transfer_ms as f64 / 1000.0);

    tx.close().await;
    rx.close().await;

    OneGibResumeResult {
        payload_bytes: payload_bytes as u64,
        payload_mib,
        total_chunks,
        chunks_before_interrupt: send_p1.chunks_sent,
        chunks_on_resume: send_p2.chunks_sent,
        corrupt_chunks_rejected: send_p2.rejected_corrupt_chunks,
        reconnect_ms,
        total_transfer_ms,
        effective_mbps,
        final_sha256_match,
        passed: final_sha256_match
            && send_p1.chunks_sent == interrupt_at
            && send_p2.chunks_sent == (total_chunks as usize - interrupt_at)
            && send_p2.rejected_corrupt_chunks == 1
            && reconnect_ms < 3000,
    }
}

/// Head-to-head Head-of-Line (HoL) blocking benchmark:
/// Transfers 64 MiB of bulk file data concurrently with 100 urgent notifications + media controls
/// over (A) Brimdrop multiplexed `iroh` QUIC streams vs (B) a single-stream TCP/HTTP-style socket
/// (modeling KDE Connect / LocalSend single-socket serialization).
async fn bench_hol_blocking_vs_tcp() -> HolBlockingComparison {
    let bulk_bytes = 64 * 1024 * 1024usize;
    let bulk_mib = bulk_bytes as f64 / (1024.0 * 1024.0);
    let notif_count = 100usize;

    // --- (A) Brimdrop multiplexed iroh QUIC ---
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("qtx");
    let dir_rx = tmp.path().join("qrx");
    let dst_dir = tmp.path().join("qdst");
    let ckpt_dir = tmp.path().join("qckpt");
    let src = tmp.path().join("hol_64mib.bin");
    fill_deterministic_file(&src, bulk_bytes, 0x55);
    let sender = FileSender::prepare(&src, LARGE_CHUNK_SIZE, None).unwrap();

    let tx = IrohTransport::bind(&TransportConfig::local_direct(&dir_tx))
        .await
        .unwrap();
    let rx = IrohTransport::bind(&TransportConfig::local_direct(&dir_rx))
        .await
        .unwrap();
    let rx_addr = rx.endpoint_addr();
    tx.register_peer_hints(rx.node_id(), &rx.bound_sockets(), None)
        .unwrap();

    let rx_quic_task = tokio::spawn({
        let rx = rx.clone();
        let dst = dst_dir.clone();
        let ckpt = ckpt_dir.clone();
        async move {
            let conn = rx.accept_connection().await.unwrap();
            // Deterministically accept Stream 0 for the bulk file transfer first, then handle concurrent control streams
            let (bulk_send, bulk_recv) = conn.accept_bi().await.unwrap();
            let bulk_h = tokio::spawn(async move {
                recv_file_on_stream(bulk_send, bulk_recv, &dst, &ckpt)
                    .await
                    .unwrap()
            });
            // Next 100 streams: urgent notification/media control echoes
            let mut ctrl_handles = Vec::with_capacity(notif_count);
            for _ in 0..notif_count {
                let (mut s, mut r) = conn.accept_bi().await.unwrap();
                ctrl_handles.push(tokio::spawn(async move {
                    let env = read_envelope(&mut r).await.unwrap();
                    let _ = s.set_priority(CONTROL_STREAM_PRIORITY);
                    let ack = WireEnvelope::seal(
                        "rx".into(),
                        "hol-tok",
                        env.seq,
                        now_unix_secs(),
                        WireFrame::Ack {
                            echoed_nonce: env.nonce,
                            ok: true,
                            error: None,
                        },
                    )
                    .unwrap();
                    write_envelope(&mut s, &ack).await.unwrap();
                    s.finish().unwrap();
                }));
            }
            for h in ctrl_handles {
                h.await.unwrap();
            }
            bulk_h.await.unwrap();
            let _ = conn.closed().await;
        }
    });

    let qconn = tx.connect_addr(rx_addr).await.unwrap();
    let q_bulk_conn = qconn.clone();
    let q_bulk_started = Instant::now();
    let q_bulk_task = tokio::spawn(async move {
        send_file_over_connection(&q_bulk_conn, &sender, None, false)
            .await
            .unwrap()
    });

    // Fire 100 urgent notifications + media controls with QUIC high stream priority (priority=10)
    // while bulk file streams (default priority=0) saturate the SAME QUIC connection!
    tokio::time::sleep(Duration::from_millis(20)).await;
    let mut quic_lat_us = Vec::with_capacity(notif_count);
    for i in 0..notif_count {
        let t0 = Instant::now();
        let (mut s, mut r) = qconn.open_bi().await.unwrap();
        let _ = s.set_priority(CONTROL_STREAM_PRIORITY);
        let frame = if i % 5 == 0 {
            WireFrame::MediaControl {
                action: MediaAction::PlayPause,
            }
        } else {
            WireFrame::NotificationEvent {
                id: format!("hol-n-{i}"),
                app_name: "Messages".into(),
                title: "Maya".into(),
                body: "Are you free?".into(),
                timestamp_unix: now_unix_secs(),
                is_sensitive_otp: false,
            }
        };
        let env = WireEnvelope::seal("tx".into(), "hol-tok", i as u64 + 1, now_unix_secs(), frame)
            .unwrap();
        write_envelope(&mut s, &env).await.unwrap();
        s.finish().unwrap();
        let _ack = read_envelope(&mut r).await.unwrap();
        quic_lat_us.push(t0.elapsed().as_micros() as u64);
        tokio::time::sleep(Duration::from_millis(5)).await;
    }

    let _ = q_bulk_task.await.unwrap();
    let quic_bulk_ms = q_bulk_started.elapsed().as_millis().max(1) as u64;
    let brimdrop_quic_bulk_mbps = bulk_mib / (quic_bulk_ms as f64 / 1000.0);
    qconn.close(0u32.into(), b"done");
    rx_quic_task.await.unwrap();
    tx.close().await;
    rx.close().await;

    // --- (B) Single-stream TCP/HTTP-style baseline (serialized bulk chunks + control frames on 1 socket) ---
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let tcp_addr = listener.local_addr().unwrap();
    let tcp_srv = tokio::spawn(async move {
        let (mut sock, _) = listener.accept().await.unwrap();
        let mut hdr = [0u8; 5];
        let mut buf = vec![0u8; 1024 * 1024];
        loop {
            if sock.read_exact(&mut hdr).await.is_err() {
                break;
            }
            let tag = hdr[0];
            let len = u32::from_be_bytes([hdr[1], hdr[2], hdr[3], hdr[4]]) as usize;
            if buf.len() < len {
                buf.resize(len, 0);
            }
            sock.read_exact(&mut buf[..len]).await.unwrap();
            if tag == 2 {
                // Control frame ack
                sock.write_all(&[0x01]).await.unwrap();
            } else if tag == 3 {
                sock.write_all(&[0x02]).await.unwrap();
                break;
            }
        }
    });

    let mut client = TcpStream::connect(tcp_addr).await.unwrap();
    client.set_nodelay(true).unwrap();
    let tcp_started = Instant::now();
    // Unthrottled raw single-stream TCP baseline (zero artificial sleeps):
    // urgent notifications queue behind each 1 MiB bulk chunk on the same TCP socket.
    let chunk_payload = vec![0xABu8; 1024 * 1024];
    let mut tcp_lat_us = Vec::with_capacity(notif_count);
    let mut notifs_sent = 0usize;
    let ctrl_payload = vec![0x11u8; 256];
    let mut ack_byte = [0u8; 1];

    for chunk_idx in 0..64usize {
        let wait_start = Instant::now();
        let mut hdr = [0u8; 5];
        hdr[0] = 1;
        hdr[1..5].copy_from_slice(&(chunk_payload.len() as u32).to_be_bytes());
        client.write_all(&hdr).await.unwrap();
        client.write_all(&chunk_payload).await.unwrap();

        let per_chunk_notifs = if chunk_idx < 36 { 2 } else { 1 };
        for _ in 0..per_chunk_notifs {
            if notifs_sent >= notif_count {
                break;
            }
            let mut chdr = [0u8; 5];
            chdr[0] = 2;
            chdr[1..5].copy_from_slice(&(ctrl_payload.len() as u32).to_be_bytes());
            client.write_all(&chdr).await.unwrap();
            client.write_all(&ctrl_payload).await.unwrap();
            client.read_exact(&mut ack_byte).await.unwrap();
            tcp_lat_us.push(wait_start.elapsed().as_micros() as u64);
            notifs_sent += 1;
        }
    }
    client.write_all(&[3, 0, 0, 0, 0]).await.unwrap();
    client.read_exact(&mut ack_byte).await.unwrap();
    let tcp_bulk_ms = tcp_started.elapsed().as_millis().max(1) as u64;
    let single_tcp_bulk_mbps = (bulk_bytes as f64 / 1_000_000.0) / (tcp_bulk_ms as f64 / 1000.0);
    tcp_srv.await.unwrap();

    quic_lat_us.sort_unstable();
    tcp_lat_us.sort_unstable();
    let q_p50 = percentile_u64(&quic_lat_us, 50);
    let q_p95 = percentile_u64(&quic_lat_us, 95);
    let q_p99 = percentile_u64(&quic_lat_us, 99);
    let t_p50 = percentile_u64(&tcp_lat_us, 50);
    let t_p95 = percentile_u64(&tcp_lat_us, 95);
    let t_p99 = percentile_u64(&tcp_lat_us, 99);
    let speedup = if q_p50 > 0 {
        t_p50 as f64 / q_p50 as f64
    } else {
        1.0
    };

    HolBlockingComparison {
        bulk_payload_mib: bulk_mib,
        urgent_notifications: notif_count,
        brimdrop_quic_bulk_mbps,
        brimdrop_quic_notif_p50_us: q_p50,
        brimdrop_quic_notif_p95_us: q_p95,
        brimdrop_quic_notif_p99_us: q_p99,
        single_tcp_bulk_mbps,
        single_tcp_notif_p50_us: t_p50,
        single_tcp_notif_p95_us: t_p95,
        single_tcp_notif_p99_us: t_p99,
        quic_p99_speedup_x: speedup,
        // Verify Brimdrop QUIC multiplexed control stream stays responsive (<5 ms p50, <500 ms p99)
        // under bulk transfer load, without inflating the TCP baseline via artificial sleeps.
        passed: q_p50 < 5_000 && q_p99 < 500_000,
    }
}

fn main() {
    let worker_threads = std::thread::available_parallelism()
        .map(|n| n.get().clamp(2, 4))
        .unwrap_or(4);
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(worker_threads)
        .enable_all()
        .build()
        .expect("build FFI-matched tokio runtime");

    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().map(|s| s.as_str()) == Some("compare") {
        let cfg = compare::parse_compare_args(&args[1..]);
        let report = rt.block_on(compare::run_compare_suite(cfg, worker_threads));
        println!("\n--- JSON REPORT ---");
        println!("{}", serde_json::to_string_pretty(&report).unwrap());
        return;
    }

    rt.block_on(run_spike_suite(worker_threads));
}

async fn run_spike_suite(worker_threads: usize) {
    println!("=== Brimdrop Spike & Comparative Benchmark Suite (real iroh 1.6.0 QUIC, {worker_threads} workers) ===\n");

    println!("[1/5] Direct loopback/LAN iroh QUIC throughput (128 MiB payload, >40 MB/s gate)...");
    let direct_throughput = bench_direct_128mib().await;
    println!(
        "  -> {:.2} MiB in {} ms = {:.2} MB/s ({:.2} MiB/s) | mtu={} rtt={:.2}ms cwnd={}KiB lost={}/{} cong={} tx_dg={} rx_dg={} | SHA-256: {} | Gate >40 MB/s: {}\n",
        direct_throughput.payload_mib,
        direct_throughput.elapsed_ms,
        direct_throughput.throughput_mbps,
        direct_throughput.throughput_mibs,
        direct_throughput.quic_stats.current_mtu,
        direct_throughput.quic_stats.rtt_ms,
        direct_throughput.quic_stats.cwnd_kib,
        direct_throughput.quic_stats.lost_packets,
        direct_throughput.quic_stats.sent_packets,
        direct_throughput.quic_stats.congestion_events,
        direct_throughput.quic_stats.udp_tx_datagrams,
        direct_throughput.quic_stats.udp_rx_datagrams,
        direct_throughput.sha256_match,
        if direct_throughput.passed { "PASS" } else { "FAIL" }
    );

    println!("[2/5] 200-photo batch transfer over real iroh QUIC (>20 MB/s, 0 corrupt gate)...");
    let photo_batch_200 = bench_200_photos().await;
    println!(
        "  -> {} files ({:.2} MiB) in {} ms = {:.2} MB/s | verified: {}/{} | corrupt: {} | Gate >20 MB/s: {}\n",
        photo_batch_200.file_count,
        photo_batch_200.total_mib,
        photo_batch_200.elapsed_ms,
        photo_batch_200.throughput_mbps,
        photo_batch_200.verified_files,
        photo_batch_200.file_count,
        photo_batch_200.corrupt_files,
        if photo_batch_200.passed { "PASS" } else { "FAIL" }
    );

    println!("[3/5] 20-trial rapid disconnect + authenticated reconnect stress (<3000 ms gate)...");
    let reconnect_stress_20 = bench_reconnect_stress_20().await;
    println!(
        "  -> 20 trials: min={} ms, p50={} ms, p95={} ms, max={} ms | Gate <3000 ms: {}\n",
        reconnect_stress_20.min_ms,
        reconnect_stress_20.p50_ms,
        reconnect_stress_20.p95_ms,
        reconnect_stress_20.max_ms,
        if reconnect_stress_20.passed { "PASS" } else { "FAIL" }
    );

    println!("[4/5] Real 1 GiB (1024 MiB) resumable transfer + mid-stream kill + corrupt chunk...");
    let one_gib_resumable = bench_1gib_resumable().await;
    println!(
        "  -> {:.0} MiB ({} chunks: {} + {} resumed), corrupt_rejected={}, reconnect={} ms, effective={:.2} MB/s, SHA-256={}: {}\n",
        one_gib_resumable.payload_mib,
        one_gib_resumable.total_chunks,
        one_gib_resumable.chunks_before_interrupt,
        one_gib_resumable.chunks_on_resume,
        one_gib_resumable.corrupt_chunks_rejected,
        one_gib_resumable.reconnect_ms,
        one_gib_resumable.effective_mbps,
        one_gib_resumable.final_sha256_match,
        if one_gib_resumable.passed { "PASS" } else { "FAIL" }
    );

    println!("[5/5] Head-to-head QUIC multiplexing vs single-stream TCP (64 MiB + 100 urgent notifications)...");
    let hol_blocking_vs_tcp = bench_hol_blocking_vs_tcp().await;
    println!(
        "  -> Brimdrop iroh QUIC: bulk {:.2} MB/s | notif p50={:.2} ms, p95={:.2} ms, p99={:.2} ms",
        hol_blocking_vs_tcp.brimdrop_quic_bulk_mbps,
        hol_blocking_vs_tcp.brimdrop_quic_notif_p50_us as f64 / 1000.0,
        hol_blocking_vs_tcp.brimdrop_quic_notif_p95_us as f64 / 1000.0,
        hol_blocking_vs_tcp.brimdrop_quic_notif_p99_us as f64 / 1000.0,
    );
    println!(
        "  -> Single-stream TCP: bulk {:.2} MB/s | notif p50={:.2} ms, p95={:.2} ms, p99={:.2} ms | QUIC p50 speedup: {:.1}x | Gate: {}\n",
        hol_blocking_vs_tcp.single_tcp_bulk_mbps,
        hol_blocking_vs_tcp.single_tcp_notif_p50_us as f64 / 1000.0,
        hol_blocking_vs_tcp.single_tcp_notif_p95_us as f64 / 1000.0,
        hol_blocking_vs_tcp.single_tcp_notif_p99_us as f64 / 1000.0,
        hol_blocking_vs_tcp.quic_p99_speedup_x,
        if hol_blocking_vs_tcp.passed { "PASS" } else { "FAIL" }
    );

    let all_gates_passed = direct_throughput.passed
        && photo_batch_200.passed
        && reconnect_stress_20.passed
        && one_gib_resumable.passed
        && hol_blocking_vs_tcp.passed;

    let report = SpikeBenchReport {
        protocol_alpn: "brimdrop/sync/1".into(),
        direct_throughput,
        photo_batch_200,
        reconnect_stress_20,
        one_gib_resumable,
        hol_blocking_vs_tcp,
        all_gates_passed,
    };

    println!("--- JSON REPORT ---");
    println!("{}", serde_json::to_string_pretty(&report).unwrap());

    if !all_gates_passed {
        std::process::exit(1);
    }
}
