use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Instant;

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, ServerConfig, SignatureScheme};
use serde::Serialize;
use sha2::{Digest, Sha256};
use tempfile::tempdir;
use tokio::fs::File as AsyncFile;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio_rustls::{TlsAcceptor, TlsConnector};

use brimdrop_core::transfer::{hash_file_sha256, FileSender, LARGE_CHUNK_SIZE};
use brimdrop_core::transport::{
    recv_file_striped_over_connection, send_file_striped_over_connection, IrohTransport,
    TransportConfig,
};

// Self-signed ECDSA P-256 localhost certificate + PKCS#8 private key (valid for loopback benchmarking only).
const BENCH_CERT_DER: &[u8] = &[
    0x30, 0x82, 0x01, 0x9c, 0x30, 0x82, 0x01, 0x41, 0xa0, 0x03, 0x02, 0x01, 0x02, 0x02, 0x14, 0x52,
    0x3d, 0x14, 0x08, 0x79, 0x7f, 0xa4, 0x75, 0x77, 0x90, 0x86, 0xff, 0xfe, 0xa5, 0x4b, 0xbd, 0x93,
    0x0e, 0x92, 0xb3, 0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02, 0x30,
    0x14, 0x31, 0x12, 0x30, 0x10, 0x06, 0x03, 0x55, 0x04, 0x03, 0x0c, 0x09, 0x6c, 0x6f, 0x63, 0x61,
    0x6c, 0x68, 0x6f, 0x73, 0x74, 0x30, 0x20, 0x17, 0x0d, 0x32, 0x36, 0x31, 0x32, 0x30, 0x35, 0x31,
    0x38, 0x34, 0x37, 0x32, 0x34, 0x5a, 0x18, 0x0f, 0x32, 0x31, 0x32, 0x36, 0x31, 0x31, 0x31, 0x31,
    0x31, 0x38, 0x34, 0x37, 0x32, 0x34, 0x5a, 0x30, 0x14, 0x31, 0x12, 0x30, 0x10, 0x06, 0x03, 0x55,
    0x04, 0x03, 0x0c, 0x09, 0x6c, 0x6f, 0x63, 0x61, 0x6c, 0x68, 0x6f, 0x73, 0x74, 0x30, 0x59, 0x30,
    0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce,
    0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00, 0x04, 0x3b, 0xc4, 0xde, 0xd8, 0x6b, 0x54, 0xaf, 0x60,
    0x13, 0xb6, 0xdf, 0xf0, 0x1a, 0x8b, 0x9d, 0x0b, 0xc3, 0x6a, 0x49, 0xdb, 0x65, 0x0c, 0xd4, 0xee,
    0xc9, 0x97, 0xc4, 0x10, 0x19, 0x7d, 0xaa, 0x4d, 0x2b, 0x65, 0x6e, 0xed, 0xee, 0x02, 0x73, 0xa3,
    0x16, 0x06, 0x3b, 0x7a, 0x92, 0x52, 0xb9, 0x3c, 0xcf, 0x0c, 0x66, 0xc6, 0xca, 0x85, 0xb8, 0xc7,
    0xaa, 0xbc, 0xf1, 0x9c, 0xf1, 0xba, 0xdc, 0x87, 0xa3, 0x6f, 0x30, 0x6d, 0x30, 0x1d, 0x06, 0x03,
    0x55, 0x1d, 0x0e, 0x04, 0x16, 0x04, 0x14, 0xc0, 0x9a, 0xce, 0x2f, 0x94, 0x68, 0x73, 0x8a, 0x45,
    0x24, 0xad, 0xc5, 0x45, 0xae, 0xf1, 0x49, 0x98, 0x72, 0x52, 0x6b, 0x30, 0x1f, 0x06, 0x03, 0x55,
    0x1d, 0x23, 0x04, 0x18, 0x30, 0x16, 0x80, 0x14, 0xc0, 0x9a, 0xce, 0x2f, 0x94, 0x68, 0x73, 0x8a,
    0x45, 0x24, 0xad, 0xc5, 0x45, 0xae, 0xf1, 0x49, 0x98, 0x72, 0x52, 0x6b, 0x30, 0x0f, 0x06, 0x03,
    0x55, 0x1d, 0x13, 0x01, 0x01, 0xff, 0x04, 0x05, 0x30, 0x03, 0x01, 0x01, 0xff, 0x30, 0x1a, 0x06,
    0x03, 0x55, 0x1d, 0x11, 0x04, 0x13, 0x30, 0x11, 0x82, 0x09, 0x6c, 0x6f, 0x63, 0x61, 0x6c, 0x68,
    0x6f, 0x73, 0x74, 0x87, 0x04, 0x7f, 0x00, 0x00, 0x01, 0x30, 0x0a, 0x06, 0x08, 0x2a, 0x86, 0x48,
    0xce, 0x3d, 0x04, 0x03, 0x02, 0x03, 0x49, 0x00, 0x30, 0x46, 0x02, 0x21, 0x00, 0xdb, 0xc8, 0xd7,
    0x20, 0x46, 0xb7, 0xfa, 0x8a, 0x20, 0x34, 0x1d, 0x8f, 0x31, 0x81, 0x59, 0xe2, 0x08, 0xd1, 0xa4,
    0x37, 0xe4, 0xa7, 0xe5, 0x54, 0x4e, 0xbc, 0x12, 0xfc, 0xad, 0x1a, 0x31, 0x92, 0x02, 0x21, 0x00,
    0x94, 0x43, 0xa8, 0xb0, 0xd6, 0x95, 0x10, 0x36, 0xa6, 0xa4, 0xde, 0xa8, 0x9d, 0x72, 0x30, 0x78,
    0xb6, 0x10, 0xb7, 0xd2, 0x8d, 0x18, 0x57, 0xf4, 0xac, 0x5f, 0x87, 0xce, 0xff, 0xbe, 0xc0, 0x08,
];

const BENCH_KEY_DER: &[u8] = &[
    0x30, 0x81, 0x87, 0x02, 0x01, 0x00, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02,
    0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x04, 0x6d, 0x30, 0x6b, 0x02,
    0x01, 0x01, 0x04, 0x20, 0x95, 0x69, 0xcf, 0x5e, 0x0f, 0x23, 0x5b, 0x07, 0xd9, 0xf7, 0xbb, 0x85,
    0x22, 0xff, 0xf6, 0xf3, 0x80, 0xa9, 0x91, 0xaa, 0xf9, 0x99, 0x96, 0x9f, 0x54, 0xdc, 0xba, 0xd2,
    0x96, 0x26, 0xc9, 0x86, 0xa1, 0x44, 0x03, 0x42, 0x00, 0x04, 0x3b, 0xc4, 0xde, 0xd8, 0x6b, 0x54,
    0xaf, 0x60, 0x13, 0xb6, 0xdf, 0xf0, 0x1a, 0x8b, 0x9d, 0x0b, 0xc3, 0x6a, 0x49, 0xdb, 0x65, 0x0c,
    0xd4, 0xee, 0xc9, 0x97, 0xc4, 0x10, 0x19, 0x7d, 0xaa, 0x4d, 0x2b, 0x65, 0x6e, 0xed, 0xee, 0x02,
    0x73, 0xa3, 0x16, 0x06, 0x3b, 0x7a, 0x92, 0x52, 0xb9, 0x3c, 0xcf, 0x0c, 0x66, 0xc6, 0xca, 0x85,
    0xb8, 0xc7, 0xaa, 0xbc, 0xf1, 0x9c, 0xf1, 0xba, 0xdc, 0x87,
];

#[derive(Debug, Clone, Serialize)]
pub struct QuicStatsSnapshot {
    pub current_mtu: u16,
    pub rtt_ms: f64,
    pub cwnd_kib: u64,
    pub lost_packets: u64,
    pub sent_packets: u64,
    pub congestion_events: u64,
    pub udp_tx_datagrams: u64,
    pub udp_rx_datagrams: u64,
}

pub fn capture_quic_stats(conn: &iroh::endpoint::Connection) -> QuicStatsSnapshot {
    let cstats = conn.stats();
    let mut best = None;
    for p in conn.paths().iter() {
        let ps = p.stats();
        if p.is_selected() || best.is_none() {
            best = Some(ps);
            if p.is_selected() {
                break;
            }
        }
    }
    if let Some(ps) = best {
        QuicStatsSnapshot {
            current_mtu: ps.current_mtu,
            rtt_ms: (ps.rtt.as_secs_f64() * 1000.0 * 100.0).round() / 100.0,
            cwnd_kib: ps.cwnd / 1024,
            lost_packets: cstats.lost_packets,
            sent_packets: cstats.sent_packets,
            congestion_events: ps.congestion_events,
            udp_tx_datagrams: cstats.udp_tx.datagrams,
            udp_rx_datagrams: cstats.udp_rx.datagrams,
        }
    } else {
        QuicStatsSnapshot {
            current_mtu: 0,
            rtt_ms: 0.0,
            cwnd_kib: 0,
            lost_packets: cstats.lost_packets,
            sent_packets: cstats.sent_packets,
            congestion_events: 0,
            udp_tx_datagrams: cstats.udp_tx.datagrams,
            udp_rx_datagrams: cstats.udp_rx.datagrams,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct SingleTrial {
    pub transport: String,
    pub payload_mib: usize,
    pub payload_bytes: u64,
    pub run_idx: usize,
    pub prepare_ms: u64,
    pub transfer_verify_ms: u64,
    pub e2e_ms: u64,
    pub transfer_mbps_decimal: f64,
    pub transfer_mibs_binary: f64,
    pub e2e_mbps_decimal: f64,
    pub e2e_mibs_binary: f64,
    pub sha256_ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub quic_stats: Option<QuicStatsSnapshot>,
}

#[derive(Debug, Clone, Serialize)]
pub struct AggregateRow {
    pub transport: String,
    pub payload_mib: usize,
    pub runs: usize,
    pub verified_runs: usize,
    pub median_prepare_ms: u64,
    pub median_transfer_ms: u64,
    pub median_e2e_ms: u64,
    pub min_e2e_ms: u64,
    pub max_e2e_ms: u64,
    pub median_transfer_mbps: f64,
    pub median_transfer_mibs: f64,
    pub median_e2e_mbps: f64,
    pub median_e2e_mibs: f64,
}

#[derive(Debug, Serialize)]
pub struct CompareReport {
    pub os: String,
    pub arch: String,
    pub git_sha: String,
    pub tokio_worker_threads: usize,
    pub sizes_mib: Vec<usize>,
    pub runs_per_size: usize,
    pub summary: Vec<AggregateRow>,
    pub trials: Vec<SingleTrial>,
}

fn fill_random_file(path: &Path, total_bytes: usize) -> String {
    let mut f = File::create(path).expect("create random payload");
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 1024 * 1024];
    let mut remaining = total_bytes;
    while remaining > 0 {
        let n = remaining.min(buf.len());
        getrandom::fill(&mut buf[..n]).expect("OS CSPRNG fill");
        hasher.update(&buf[..n]);
        f.write_all(&buf[..n]).expect("write random payload");
        remaining -= n;
    }
    f.flush().expect("flush random payload");
    hex::encode(hasher.finalize())
}

fn decimal_mbps(bytes: u64, ms: u64) -> f64 {
    let secs = (ms.max(1) as f64) / 1000.0;
    ((bytes as f64 / 1_000_000.0) / secs * 100.0).round() / 100.0
}

fn binary_mibs(bytes: u64, ms: u64) -> f64 {
    let secs = (ms.max(1) as f64) / 1000.0;
    ((bytes as f64 / (1024.0 * 1024.0)) / secs * 100.0).round() / 100.0
}

async fn run_brimdrop_trial(
    src: &Path,
    expected_sha: &str,
    payload_mib: usize,
    run_idx: usize,
) -> SingleTrial {
    let tmp = tempdir().unwrap();
    let dir_tx = tmp.path().join("tx");
    let dir_rx = tmp.path().join("rx");
    let dst_dir = tmp.path().join("dst");
    let ckpt_dir = tmp.path().join("ckpt");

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

    let prep_t0 = Instant::now();
    let src_owned = src.to_path_buf();
    let sender = tokio::task::spawn_blocking(move || FileSender::prepare(&src_owned, LARGE_CHUNK_SIZE, None))
        .await
        .unwrap()
        .unwrap();
    let prepare_ms = prep_t0.elapsed().as_millis().max(1) as u64;

    let xfer_t0 = Instant::now();
    let send_out = send_file_striped_over_connection(&conn, &sender, 4, None, false)
        .await
        .unwrap();
    let transfer_verify_ms = xfer_t0.elapsed().as_millis().max(1) as u64;

    let qstats = capture_quic_stats(&conn);
    conn.close(0u32.into(), b"done");

    let recv_out = rx_task.await.unwrap();
    let sha256_ok = if let Some(ref final_path) = recv_out.final_path {
        let (h, _) = hash_file_sha256(final_path).unwrap();
        send_out.completed && recv_out.completed && hex::encode(h) == expected_sha
    } else {
        false
    };

    tx.close().await;
    rx.close().await;

    let payload_bytes = sender.manifest.file_size;
    let e2e_ms = prepare_ms + transfer_verify_ms;
    SingleTrial {
        transport: "brimdrop_quic_4stripe".into(),
        payload_mib,
        payload_bytes,
        run_idx,
        prepare_ms,
        transfer_verify_ms,
        e2e_ms,
        transfer_mbps_decimal: decimal_mbps(payload_bytes, transfer_verify_ms),
        transfer_mibs_binary: binary_mibs(payload_bytes, transfer_verify_ms),
        e2e_mbps_decimal: decimal_mbps(payload_bytes, e2e_ms),
        e2e_mibs_binary: binary_mibs(payload_bytes, e2e_ms),
        sha256_ok,
        quic_stats: Some(qstats),
    }
}

#[derive(Debug)]
struct PinnedBenchCertVerifier {
    expected_der: Vec<u8>,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ServerCertVerifier for PinnedBenchCertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        if end_entity.as_ref() == self.expected_der.as_slice() {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::InvalidCertificate(
                rustls::CertificateError::UnknownIssuer,
            ))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

fn build_tls_pair() -> (TlsAcceptor, TlsConnector) {
    #[allow(deprecated)]
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let cert = CertificateDer::from(BENCH_CERT_DER.to_vec());
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(BENCH_KEY_DER.to_vec()));

    let server_cfg = ServerConfig::builder_with_provider(Arc::clone(&provider))
        .with_protocol_versions(&[&rustls::version::TLS13])
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(vec![cert], key)
        .unwrap();

    let verifier = Arc::new(PinnedBenchCertVerifier {
        expected_der: BENCH_CERT_DER.to_vec(),
        provider: Arc::clone(&provider),
    });
    let client_cfg = ClientConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13])
        .unwrap()
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();

    (
        TlsAcceptor::from(Arc::new(server_cfg)),
        TlsConnector::from(Arc::new(client_cfg)),
    )
}

async fn run_tcp_tls13_trial(
    src: &Path,
    expected_sha: &str,
    payload_bytes: u64,
    payload_mib: usize,
    run_idx: usize,
) -> SingleTrial {
    let tmp = tempdir().unwrap();
    let dst = tmp.path().join("rx_tls13.bin");
    let (acceptor, connector) = build_tls_pair();

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    let dst_rx = dst.clone();
    let expected_rx = expected_sha.to_string();
    let rx_task = tokio::spawn(async move {
        let (tcp, _) = listener.accept().await.unwrap();
        let _ = tcp.set_nodelay(true);
        let mut tls = acceptor.accept(tcp).await.unwrap();

        let mut len_buf = [0u8; 8];
        tls.read_exact(&mut len_buf).await.unwrap();
        let mut remaining = u64::from_be_bytes(len_buf);

        let mut out_file = AsyncFile::create(&dst_rx).await.unwrap();
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; 1024 * 1024];
        while remaining > 0 {
            let want = (remaining as usize).min(buf.len());
            let n = tls.read(&mut buf[..want]).await.unwrap();
            if n == 0 {
                break;
            }
            out_file.write_all(&buf[..n]).await.unwrap();
            hasher.update(&buf[..n]);
            remaining -= n as u64;
        }
        out_file.flush().await.unwrap();
        let got_sha = hex::encode(hasher.finalize());
        let ok = remaining == 0 && got_sha == expected_rx;
        let ack = if ok { [1u8] } else { [0u8] };
        tls.write_all(&ack).await.unwrap();
        let _ = tls.shutdown().await;
        ok
    });

    let t0 = Instant::now();
    let tcp = TcpStream::connect(addr).await.unwrap();
    let _ = tcp.set_nodelay(true);
    let server_name = ServerName::try_from("localhost").unwrap();
    let mut tls = connector.connect(server_name, tcp).await.unwrap();

    tls.write_all(&payload_bytes.to_be_bytes()).await.unwrap();
    let mut in_file = AsyncFile::open(src).await.unwrap();
    let mut buf = vec![0u8; 1024 * 1024];
    loop {
        let n = in_file.read(&mut buf).await.unwrap();
        if n == 0 {
            break;
        }
        tls.write_all(&buf[..n]).await.unwrap();
    }
    tls.flush().await.unwrap();
    let mut ack = [0u8; 1];
    tls.read_exact(&mut ack).await.unwrap();
    let elapsed_ms = t0.elapsed().as_millis().max(1) as u64;
    let rx_ok = rx_task.await.unwrap();

    SingleTrial {
        transport: "tcp_tls13_localsend_model".into(),
        payload_mib,
        payload_bytes,
        run_idx,
        prepare_ms: 0,
        transfer_verify_ms: elapsed_ms,
        e2e_ms: elapsed_ms,
        transfer_mbps_decimal: decimal_mbps(payload_bytes, elapsed_ms),
        transfer_mibs_binary: binary_mibs(payload_bytes, elapsed_ms),
        e2e_mbps_decimal: decimal_mbps(payload_bytes, elapsed_ms),
        e2e_mibs_binary: binary_mibs(payload_bytes, elapsed_ms),
        sha256_ok: rx_ok && ack[0] == 1,
        quic_stats: None,
    }
}

async fn run_tcp_raw_trial(
    src: &Path,
    expected_sha: &str,
    payload_bytes: u64,
    payload_mib: usize,
    run_idx: usize,
) -> SingleTrial {
    let tmp = tempdir().unwrap();
    let dst = tmp.path().join("rx_raw.bin");

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    let dst_rx = dst.clone();
    let expected_rx = expected_sha.to_string();
    let rx_task = tokio::spawn(async move {
        let (mut tcp, _) = listener.accept().await.unwrap();
        let _ = tcp.set_nodelay(true);

        let mut len_buf = [0u8; 8];
        tcp.read_exact(&mut len_buf).await.unwrap();
        let mut remaining = u64::from_be_bytes(len_buf);

        let mut out_file = AsyncFile::create(&dst_rx).await.unwrap();
        let mut hasher = Sha256::new();
        let mut buf = vec![0u8; 1024 * 1024];
        while remaining > 0 {
            let want = (remaining as usize).min(buf.len());
            let n = tcp.read(&mut buf[..want]).await.unwrap();
            if n == 0 {
                break;
            }
            out_file.write_all(&buf[..n]).await.unwrap();
            hasher.update(&buf[..n]);
            remaining -= n as u64;
        }
        out_file.flush().await.unwrap();
        let got_sha = hex::encode(hasher.finalize());
        let ok = remaining == 0 && got_sha == expected_rx;
        let ack = if ok { [1u8] } else { [0u8] };
        tcp.write_all(&ack).await.unwrap();
        ok
    });

    let t0 = Instant::now();
    let mut tcp = TcpStream::connect(addr).await.unwrap();
    let _ = tcp.set_nodelay(true);
    tcp.write_all(&payload_bytes.to_be_bytes()).await.unwrap();
    let mut in_file = AsyncFile::open(src).await.unwrap();
    let mut buf = vec![0u8; 1024 * 1024];
    loop {
        let n = in_file.read(&mut buf).await.unwrap();
        if n == 0 {
            break;
        }
        tcp.write_all(&buf[..n]).await.unwrap();
    }
    tcp.flush().await.unwrap();
    let mut ack = [0u8; 1];
    tcp.read_exact(&mut ack).await.unwrap();
    let elapsed_ms = t0.elapsed().as_millis().max(1) as u64;
    let rx_ok = rx_task.await.unwrap();

    SingleTrial {
        transport: "tcp_raw_unencrypted".into(),
        payload_mib,
        payload_bytes,
        run_idx,
        prepare_ms: 0,
        transfer_verify_ms: elapsed_ms,
        e2e_ms: elapsed_ms,
        transfer_mbps_decimal: decimal_mbps(payload_bytes, elapsed_ms),
        transfer_mibs_binary: binary_mibs(payload_bytes, elapsed_ms),
        e2e_mbps_decimal: decimal_mbps(payload_bytes, elapsed_ms),
        e2e_mibs_binary: binary_mibs(payload_bytes, elapsed_ms),
        sha256_ok: rx_ok && ack[0] == 1,
        quic_stats: None,
    }
}

fn median_u64(mut v: Vec<u64>) -> u64 {
    v.sort_unstable();
    v[v.len() / 2]
}

fn median_f64(mut v: Vec<f64>) -> f64 {
    v.sort_by(|a, b| a.total_cmp(b));
    v[v.len() / 2]
}

fn git_sha_short() -> String {
    std::process::Command::new("git")
        .args(["rev-parse", "--short", "HEAD"])
        .output()
        .ok()
        .and_then(|o| {
            if o.status.success() {
                String::from_utf8(o.stdout).ok().map(|s| s.trim().to_string())
            } else {
                None
            }
        })
        .unwrap_or_else(|| "unknown".into())
}

pub struct CompareArgs {
    pub sizes_mib: Vec<usize>,
    pub runs: usize,
    pub csv_out: Option<PathBuf>,
    pub json_out: Option<PathBuf>,
}

pub fn parse_compare_args(args: &[String]) -> CompareArgs {
    let mut sizes_mib = vec![50usize, 500usize];
    let mut runs = 3usize;
    let mut csv_out = None;
    let mut json_out = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--sizes" => {
                if let Some(val) = args.get(i + 1) {
                    sizes_mib = val
                        .split(',')
                        .filter_map(|s| s.trim().parse::<usize>().ok())
                        .filter(|&n| n > 0)
                        .collect();
                    i += 2;
                    continue;
                }
            }
            "--runs" => {
                if let Some(val) = args.get(i + 1) {
                    if let Ok(r) = val.parse::<usize>() {
                        runs = r.max(1);
                    }
                    i += 2;
                    continue;
                }
            }
            "--csv" => {
                if let Some(val) = args.get(i + 1) {
                    csv_out = Some(PathBuf::from(val));
                    i += 2;
                    continue;
                }
            }
            "--json" => {
                if let Some(val) = args.get(i + 1) {
                    json_out = Some(PathBuf::from(val));
                    i += 2;
                    continue;
                }
            }
            _ => {}
        }
        i += 1;
    }
    if sizes_mib.is_empty() {
        sizes_mib = vec![50, 500];
    }
    CompareArgs {
        sizes_mib,
        runs,
        csv_out,
        json_out,
    }
}

pub async fn run_compare_suite(cfg: CompareArgs, worker_threads: usize) -> CompareReport {
    println!(
        "=== Brimdrop Honest Loopback Compare Suite (FFI runtime: {worker_threads} tokio workers) ==="
    );
    println!(
        "Sizes: {:?} MiB | Runs per transport: {} | Payloads: CSPRNG random (incompressible)\n",
        cfg.sizes_mib, cfg.runs
    );

    let payload_dir = tempdir().unwrap();
    let mut trials = Vec::new();
    let mut summary = Vec::new();

    for &mib in &cfg.sizes_mib {
        let payload_bytes = (mib as u64) * 1024 * 1024;
        let payload_path = payload_dir.path().join(format!("random_{mib}MiB.bin"));
        print!("Generating {mib} MiB CSPRNG payload... ");
        let _ = std::io::stdout().flush();
        let expected_sha = fill_random_file(&payload_path, payload_bytes as usize);
        println!("done (SHA-256 {}...)", &expected_sha[..16]);

        let mut brim_runs = Vec::with_capacity(cfg.runs);
        let mut tls_runs = Vec::with_capacity(cfg.runs);
        let mut raw_runs = Vec::with_capacity(cfg.runs);

        for r in 1..=cfg.runs {
            let t_brim = run_brimdrop_trial(&payload_path, &expected_sha, mib, r).await;
            if let Some(ref qs) = t_brim.quic_stats {
                println!(
                    "  [run {r}/{}] brimdrop_quic_4stripe ({mib} MiB): prep={}ms xfer+ver={}ms e2e={}ms -> xfer={:.1} MB/s ({:.1} MiB/s) e2e={:.1} MB/s | mtu={} rtt={:.2}ms lost={}/{} tx_dg={} rx_dg={} ok={}",
                    cfg.runs,
                    t_brim.prepare_ms,
                    t_brim.transfer_verify_ms,
                    t_brim.e2e_ms,
                    t_brim.transfer_mbps_decimal,
                    t_brim.transfer_mibs_binary,
                    t_brim.e2e_mbps_decimal,
                    qs.current_mtu,
                    qs.rtt_ms,
                    qs.lost_packets,
                    qs.sent_packets,
                    qs.udp_tx_datagrams,
                    qs.udp_rx_datagrams,
                    t_brim.sha256_ok,
                );
            }
            brim_runs.push(t_brim.clone());
            trials.push(t_brim);

            let t_tls =
                run_tcp_tls13_trial(&payload_path, &expected_sha, payload_bytes, mib, r).await;
            println!(
                "  [run {r}/{}] tcp_tls13_localsend   ({mib} MiB): e2e={}ms -> {:.1} MB/s ({:.1} MiB/s) ok={}",
                cfg.runs,
                t_tls.e2e_ms,
                t_tls.e2e_mbps_decimal,
                t_tls.e2e_mibs_binary,
                t_tls.sha256_ok,
            );
            tls_runs.push(t_tls.clone());
            trials.push(t_tls);

            let t_raw =
                run_tcp_raw_trial(&payload_path, &expected_sha, payload_bytes, mib, r).await;
            println!(
                "  [run {r}/{}] tcp_raw_unencrypted   ({mib} MiB): e2e={}ms -> {:.1} MB/s ({:.1} MiB/s) ok={}",
                cfg.runs,
                t_raw.e2e_ms,
                t_raw.e2e_mbps_decimal,
                t_raw.e2e_mibs_binary,
                t_raw.sha256_ok,
            );
            raw_runs.push(t_raw.clone());
            trials.push(t_raw);
        }

        for group in [brim_runs, tls_runs, raw_runs] {
            let transport = group[0].transport.clone();
            let verified_runs = group.iter().filter(|t| t.sha256_ok).count();
            let e2es: Vec<u64> = group.iter().map(|t| t.e2e_ms).collect();
            summary.push(AggregateRow {
                transport,
                payload_mib: mib,
                runs: group.len(),
                verified_runs,
                median_prepare_ms: median_u64(group.iter().map(|t| t.prepare_ms).collect()),
                median_transfer_ms: median_u64(
                    group.iter().map(|t| t.transfer_verify_ms).collect(),
                ),
                median_e2e_ms: median_u64(e2es.clone()),
                min_e2e_ms: *e2es.iter().min().unwrap_or(&0),
                max_e2e_ms: *e2es.iter().max().unwrap_or(&0),
                median_transfer_mbps: median_f64(
                    group.iter().map(|t| t.transfer_mbps_decimal).collect(),
                ),
                median_transfer_mibs: median_f64(
                    group.iter().map(|t| t.transfer_mibs_binary).collect(),
                ),
                median_e2e_mbps: median_f64(group.iter().map(|t| t.e2e_mbps_decimal).collect()),
                median_e2e_mibs: median_f64(group.iter().map(|t| t.e2e_mibs_binary).collect()),
            });
        }
        println!();
    }

    println!("| Size (MiB) | Transport | Runs | Verified | Med Prep (ms) | Med Xfer+Ver (ms) | Med E2E (ms) | Min..Max E2E (ms) | Xfer MB/s | E2E MB/s | E2E MiB/s |");
    println!("|---:|---|---:|---:|---:|---:|---:|---|---:|---:|---:|");
    for row in &summary {
        println!(
            "| {} | {} | {} | {}/{} | {} | {} | {} | {}..{} | {:.1} | {:.1} | {:.1} |",
            row.payload_mib,
            row.transport,
            row.runs,
            row.verified_runs,
            row.runs,
            row.median_prepare_ms,
            row.median_transfer_ms,
            row.median_e2e_ms,
            row.min_e2e_ms,
            row.max_e2e_ms,
            row.median_transfer_mbps,
            row.median_e2e_mbps,
            row.median_e2e_mibs,
        );
    }

    let report = CompareReport {
        os: std::env::consts::OS.into(),
        arch: std::env::consts::ARCH.into(),
        git_sha: git_sha_short(),
        tokio_worker_threads: worker_threads,
        sizes_mib: cfg.sizes_mib,
        runs_per_size: cfg.runs,
        summary,
        trials,
    };

    if let Some(ref csv_path) = cfg.csv_out {
        let mut csv = String::from(
            "transport,payload_mib,payload_bytes,run_idx,prepare_ms,transfer_verify_ms,e2e_ms,transfer_mbps_decimal,transfer_mibs_binary,e2e_mbps_decimal,e2e_mibs_binary,sha256_ok\n",
        );
        for t in &report.trials {
            csv.push_str(&format!(
                "{},{},{},{},{},{},{},{:.2},{:.2},{:.2},{:.2},{}\n",
                t.transport,
                t.payload_mib,
                t.payload_bytes,
                t.run_idx,
                t.prepare_ms,
                t.transfer_verify_ms,
                t.e2e_ms,
                t.transfer_mbps_decimal,
                t.transfer_mibs_binary,
                t.e2e_mbps_decimal,
                t.e2e_mibs_binary,
                t.sha256_ok,
            ));
        }
        fs::write(csv_path, csv).expect("write CSV report");
        println!("\nWrote CSV report to {}", csv_path.display());
    }

    if let Some(ref json_path) = cfg.json_out {
        fs::write(json_path, serde_json::to_string_pretty(&report).unwrap())
            .expect("write JSON report");
        println!("Wrote JSON report to {}", json_path.display());
    }

    report
}
