# Multi-stage Dockerfile for self-hosted Brimdrop iroh-relay (v1.6.0)
# Verified against crates.io iroh-relay 1.6.0 (MSRV: Rust 1.91, required bin feature: server)

ARG RUST_VERSION=1.91
ARG IROH_RELAY_VERSION=1.6.0

FROM rust:${RUST_VERSION}-slim-bookworm AS builder

ARG IROH_RELAY_VERSION

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        build-essential \
        pkg-config \
    && rm -rf /var/lib/apt/lists/*

# Build release iroh-relay binary with the required "server" feature enabled
# (includes tokio multi-thread runtime, clap CLI, rustls/ring TLS, ACME, QAD, and metrics).
RUN cargo install \
        --locked \
        --version "${IROH_RELAY_VERSION}" \
        --features server \
        --root /opt/iroh-relay \
        iroh-relay \
    && strip /opt/iroh-relay/bin/iroh-relay

FROM debian:bookworm-slim AS runtime

LABEL org.opencontainers.image.title="brimdrop-iroh-relay" \
      org.opencontainers.image.description="Hardened self-hosted iroh-relay server for Brimdrop" \
      org.opencontainers.image.source="https://github.com/n0-computer/iroh" \
      org.opencontainers.image.licenses="MIT OR Apache-2.0"

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ca-certificates \
        curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 --system iroh \
    && useradd --uid 10001 --gid 10001 --system --home-dir /var/lib/iroh-relay --shell /usr/sbin/nologin iroh \
    && mkdir -p /etc/iroh-relay /var/lib/iroh-relay/certs \
    && chown -R iroh:iroh /etc/iroh-relay /var/lib/iroh-relay

COPY --from=builder /opt/iroh-relay/bin/iroh-relay /usr/local/bin/iroh-relay
COPY --chown=iroh:iroh relay.toml /etc/iroh-relay/relay.toml
COPY --chown=iroh:iroh relay-proxy.toml /etc/iroh-relay/relay-proxy.toml

# Zero payload logging: keep tracing strictly at warn level in production.
ENV RUST_LOG="warn" \
    HEALTHCHECK_URL="http://127.0.0.1:3340/healthz"

# Ports:
#   80/tcp   - HTTP captive-portal (/generate_204) in native TLS mode
#   443/tcp  - HTTPS relay (/relay, /ping, /healthz) in native TLS mode
#   3340/tcp - Internal HTTP relay behind TLS proxy (Caddy / Fly Proxy)
#   7842/udp - QUIC Address Discovery (QAD, replaces legacy STUN 3478 in iroh 1.x)
#   9090/tcp - Localhost-only Prometheus metrics (bound to 127.0.0.1:9090 in config)
EXPOSE 80/tcp 443/tcp 3340/tcp 7842/udp 9090/tcp

USER 10001:10001
WORKDIR /var/lib/iroh-relay

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD ["sh", "-c", "curl -fsS --max-time 3 \"${HEALTHCHECK_URL}\" >/dev/null || exit 1"]

ENTRYPOINT ["/usr/local/bin/iroh-relay"]
CMD ["--config-path", "/etc/iroh-relay/relay.toml"]
