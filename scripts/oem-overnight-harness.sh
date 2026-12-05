#!/usr/bin/env bash
# =============================================================================
# Brimdrop Real-Device / OEM Overnight & Transport Verification ADB Harness
# =============================================================================
# Portable Bash 3.2+ script (macOS /bin/bash and Linux bash compatible).
#
# Modes:
#   --mode overnight   Polls adb at --interval for --duration (default 8h),
#                      logging FGS state, PID, OOM adj, Doze state, standby
#                      bucket, memory RSS, and battery level into CSV + summary.
#   --mode reconnect   Forces Doze/network cycles, parses logcat reconnect
#                      timestamps, and validates against --reconnect-gate-ms
#                      (default < 3000ms).
#   --mode file-1gb    Generates deterministic 1 GiB payload with SHA-256,
#                      pushes to device via adb, and verifies on-device SHA-256.
#   --dry-run          Verifies CLI parsing, adb auto-detection, deterministic
#                      hashing, CSV generation, and pass/fail summary locally
#                      with no physical Android device connected.
#
# Defaults match the Android app: package com.brimdrop.android, service
# .service.BrimdropForegroundService, logcat tag BrimdropSync, and markers
# BRIMDROP_RECONNECT_START / BRIMDROP_RECONNECT_OK ms=<n> / BRIMDROP_RECONNECT_MS=<n>.
# Real overnight runs should use wireless adb (adb tcpip 5555) so USB charging
# does not keep the phone out of Doze.
# =============================================================================

set -euo pipefail

# Defaults
MODE=""
MODE_EXPLICIT=0
DRY_RUN=0
PACKAGE="com.brimdrop.android"
SERVICE=".service.BrimdropForegroundService"
ADB_BIN=""
ADB_SERIAL=""
INTERVAL_SECS=300
DURATION_SECS=28800
CYCLES=5
RECONNECT_TRIGGER="both"
RECONNECT_GATE_MS=3000
RECONNECT_TIMEOUT_SECS=15
PAYLOAD_MB=1024
PAYLOAD_MB_EXPLICIT=0
PAYLOAD_SEED="brimdrop-1gb-deterministic-v1"
REMOTE_DIR="/sdcard/Download/BrimdropTest"
LOG_TAG="BrimdropSync"
OUT_DIR=""
KEEP_PAYLOAD=0
MAX_OVERNIGHT_BATTERY_DRAIN=5

# Runtime tracking (for safe cleanup traps)
DEVICE_MODIFIED=0
TEMP_PAYLOAD_FILE=""
OVERNIGHT_SUMMARY_WRITTEN=0

# Globals used by overnight mode so signal trap can finalize report
OV_CSV=""
OV_SAMPLES=0
OV_FG_DROPS=0
OV_DEAD_SAMPLES=0
OV_PID_CHANGES=0
OV_FIRST_PID=""
OV_LAST_PID=""
OV_PEAK_RSS_KB=0
OV_START_BATT=""
OV_END_BATT=""
OV_DEVICE_INFO="unknown"

usage() {
    cat <<'EOF'
Usage: oem-overnight-harness.sh [OPTIONS]

Modes:
  --mode <overnight|reconnect|file-1gb>
                                Test mode to run (default: overnight; in --dry-run
                                without --mode, validates all 3 modes).
  --dry-run                     Run locally without a connected Android device to
                                verify CLI parsing, hashing, CSV, and summary output.

Device & App Options:
  --adb <path>                  Explicit path to adb binary (default: auto-detect
                                from PATH or $HOME/Library/Android/sdk/platform-tools/adb).
  -s, --serial <serial>         Target adb device serial (required if >1 device connected).
  --package <pkg>               Android package name (default: com.brimdrop.android).
  --service <class>             Foreground service class suffix (default: .service.BrimdropForegroundService).
  --log-tag <tag>               Logcat tag for reconnect markers (default: BrimdropSync).

Overnight Mode Options:
  --interval <seconds>          Poll interval in seconds (default: 300).
  --duration <seconds>          Total soak duration in seconds (default: 28800 = 8h).
  --max-battery-drain <pct>     Max acceptable overnight battery drain % (default: 5).

Reconnect Mode Options:
  --cycles <count>              Number of disconnect/Doze cycles (default: 5).
  --trigger <doze|wifi|both>    Disconnect trigger type (default: both).
  --reconnect-gate-ms <ms>      Maximum passing reconnect latency in ms (default: 3000).
  --reconnect-timeout <secs>    Seconds to wait for reconnect log per cycle (default: 15).

File-1GB Mode Options:
  --payload-mb <mib>            Deterministic payload size in MiB (default: 1024 = 1 GiB;
                                defaults to 4 MiB in --dry-run unless specified).
  --seed <string>               Deterministic payload seed (default: brimdrop-1gb-deterministic-v1).
  --remote-dir <path>           On-device destination directory (default: /sdcard/Download/BrimdropTest).
  --keep-payload                Keep generated local/remote payload after verification.

Output Options:
  --out-dir <path>              Directory for CSV logs and summary.md report.
  -h, --help                    Show this help message and exit.
EOF
}

log_info() {
    printf '[%s] [INFO] %s\n' "$(date -u +"%Y-%m-%dT%H:%M:%SZ")" "$*"
}

log_warn() {
    printf '[%s] [WARN] %s\n' "$(date -u +"%Y-%m-%dT%H:%M:%SZ")" "$*" >&2
}

log_err() {
    printf '[%s] [ERROR] %s\n' "$(date -u +"%Y-%m-%dT%H:%M:%SZ")" "$*" >&2
}

die() {
    log_err "$*"
    exit 1
}

require_pos_int() {
    local name="$1"
    local val="$2"
    case "$val" in
        ''|*[!0-9]*)
            die "Option ${name} must be a positive integer (got: '${val}')"
            ;;
    esac
    if [ "$val" -le 0 ]; then
        die "Option ${name} must be > 0 (got: '${val}')"
    fi
}

require_nonneg_int() {
    local name="$1"
    local val="$2"
    case "$val" in
        ''|*[!0-9]*)
            die "Option ${name} must be a non-negative integer (got: '${val}')"
            ;;
    esac
}

now_epoch_ms() {
    if command -v python3 >/dev/null 2>&1; then
        python3 -c 'import time; print(int(time.time() * 1000))'
    else
        printf '%s000\n' "$(date +%s)"
    fi
}

sha256_file() {
    local file_path="$1"
    if command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$file_path" | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$file_path" | awk '{print $1}'
    elif command -v python3 >/dev/null 2>&1; then
        python3 - "$file_path" <<'PY'
import hashlib, sys
h = hashlib.sha256()
with open(sys.argv[1], "rb") as f:
    for chunk in iter(lambda: f.read(1048576), b""):
        h.update(chunk)
print(h.hexdigest())
PY
    else
        die "No SHA-256 tool found (need shasum, sha256sum, or python3)"
    fi
}

detect_adb() {
    if [ -n "$ADB_BIN" ]; then
        if [ -x "$ADB_BIN" ]; then
            return 0
        fi
        die "Specified --adb path is not executable: $ADB_BIN"
    fi

    if command -v adb >/dev/null 2>&1; then
        ADB_BIN="$(command -v adb)"
        return 0
    fi

    local candidates=(
        "${HOME}/Library/Android/sdk/platform-tools/adb"
        "${ANDROID_HOME:-}/platform-tools/adb"
        "${ANDROID_SDK_ROOT:-}/platform-tools/adb"
        "/usr/local/bin/adb"
        "/opt/homebrew/bin/adb"
    )
    local c
    for c in "${candidates[@]}"; do
        if [ -n "$c" ] && [ -x "$c" ]; then
            ADB_BIN="$c"
            return 0
        fi
    done

    ADB_BIN=""
    return 1
}

adb_cmd() {
    if [ -n "$ADB_SERIAL" ]; then
        "$ADB_BIN" -s "$ADB_SERIAL" "$@"
    else
        "$ADB_BIN" "$@"
    fi
}

adb_shell() {
    adb_cmd shell "$@" | tr -d '\r'
}

verify_device_ready() {
    if ! detect_adb; then
        die "adb not found in PATH or \$HOME/Library/Android/sdk/platform-tools/adb (pass --adb or use --dry-run)"
    fi
    log_info "Using adb: ${ADB_BIN}"

    local devices_out
    devices_out="$("$ADB_BIN" devices | awk 'NR>1 && $2=="device" {print $1}')"
    local count
    count="$(printf '%s\n' "$devices_out" | awk 'NF>0 {c++} END {print c+0}')"

    if [ "$count" -eq 0 ]; then
        die "No authorized Android device detected via adb. Connect a device (or use --dry-run)."
    fi

    if [ -z "$ADB_SERIAL" ]; then
        if [ "$count" -gt 1 ]; then
            die "Multiple adb devices connected (${count}); specify one with -s / --serial."
        fi
        ADB_SERIAL="$(printf '%s\n' "$devices_out" | awk 'NF>0 {print; exit}')"
    else
        if ! printf '%s\n' "$devices_out" | grep -qx "$ADB_SERIAL"; then
            die "Device serial '${ADB_SERIAL}' is not connected/authorized."
        fi
    fi

    local mfr model rel sdk skin
    mfr="$(adb_shell getprop ro.product.manufacturer 2>/dev/null || echo unknown)"
    model="$(adb_shell getprop ro.product.model 2>/dev/null || echo unknown)"
    rel="$(adb_shell getprop ro.build.version.release 2>/dev/null || echo unknown)"
    sdk="$(adb_shell getprop ro.build.version.sdk 2>/dev/null || echo unknown)"
    skin="$(adb_shell getprop ro.miui.ui.version.name 2>/dev/null || true)"
    if [ -z "$skin" ]; then
        skin="$(adb_shell getprop ro.build.version.oneui 2>/dev/null || true)"
    fi
    if [ -z "$skin" ]; then
        skin="$(adb_shell getprop ro.rom.version 2>/dev/null || true)"
    fi
    if [ -z "$skin" ]; then
        skin="stock"
    fi
    OV_DEVICE_INFO="${mfr} ${model} (Android ${rel} / API ${sdk} / skin=${skin} / serial=${ADB_SERIAL})"
    log_info "Target device: ${OV_DEVICE_INFO}"
}

cleanup() {
    local exit_code=$?
    if [ "$DEVICE_MODIFIED" -eq 1 ] && [ "$DRY_RUN" -eq 0 ] && [ -n "$ADB_BIN" ]; then
        log_info "Restoring device Doze, battery, and Wi-Fi state..."
        adb_shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
        adb_shell dumpsys battery reset >/dev/null 2>&1 || true
        adb_shell svc wifi enable >/dev/null 2>&1 || true
        DEVICE_MODIFIED=0
    fi

    if [ "$KEEP_PAYLOAD" -eq 0 ] && [ -n "$TEMP_PAYLOAD_FILE" ] && [ -f "$TEMP_PAYLOAD_FILE" ]; then
        rm -f "$TEMP_PAYLOAD_FILE"
    fi

    if [ "$MODE" = "overnight" ] && [ "$OVERNIGHT_SUMMARY_WRITTEN" -eq 0 ] && [ "$OV_SAMPLES" -gt 0 ]; then
        write_overnight_summary "INTERRUPTED"
    fi

    exit "$exit_code"
}
trap cleanup EXIT

handle_interrupt() {
    log_warn "Received interrupt signal; finalizing report..."
    exit 130
}
trap handle_interrupt INT TERM

# -----------------------------------------------------------------------------
# Deterministic payload generator (fast, non-zero, incompressible stream)
# -----------------------------------------------------------------------------
generate_deterministic_payload() {
    local target_file="$1"
    local size_mb="$2"
    local seed="$3"

    if command -v python3 >/dev/null 2>&1; then
        python3 - "$target_file" "$size_mb" "$seed" <<'PY'
import hashlib, struct, sys

out_path = sys.argv[1]
size_mb = int(sys.argv[2])
seed = sys.argv[3].encode("utf-8")

# Build a deterministic 1 MiB base pattern using SHA-256 counter blocks,
# then XOR each MiB block index header so every MiB is unique & incompressible.
base_blocks = []
for i in range(32768):  # 32768 * 32B = 1 MiB
    base_blocks.append(hashlib.sha256(seed + struct.pack("<I", i)).digest())
base_mib = bytearray(b"".join(base_blocks))

with open(out_path, "wb") as f:
    for m in range(size_mb):
        hdr = hashlib.sha256(seed + struct.pack("<Q", m)).digest()
        base_mib[0:32] = hdr
        base_mib[-32:] = hdr[::-1]
        f.write(base_mib)
PY
    elif command -v openssl >/dev/null 2>&1; then
        local key_hex
        key_hex="$(printf '%s' "$seed" | openssl dgst -sha256 -r | awk '{print $1}')"
        dd if=/dev/zero bs=1048576 count="$size_mb" 2>/dev/null \
            | openssl enc -aes-256-ctr -K "$key_hex" -iv 00000000000000000000000000000000 -nosalt \
            > "$target_file"
    else
        die "Need python3 or openssl to generate deterministic payload"
    fi
}

# -----------------------------------------------------------------------------
# Mode 1: Overnight OEM Battery / Doze / FGS Survival Soak
# -----------------------------------------------------------------------------
poll_overnight_sample_live() {
    local pid fgs_state oom_adj doze_deep doze_light standby_bucket rss_kb batt_pct batt_temp_raw batt_temp_c
    local svc_dump mem_dump batt_dump

    pid="$(adb_shell pidof "$PACKAGE" 2>/dev/null | awk '{print $1}' || true)"
    if [ -z "$pid" ]; then
        pid="NONE"
    fi

    svc_dump="$(adb_shell dumpsys activity services "$PACKAGE" 2>/dev/null || true)"
    if [ "$pid" = "NONE" ]; then
        fgs_state="DEAD"
    elif printf '%s\n' "$svc_dump" | grep -q "isForeground=true"; then
        fgs_state="RUNNING_FG"
    elif printf '%s\n' "$svc_dump" | grep -q "ServiceRecord{"; then
        fgs_state="RUNNING_BG"
    else
        fgs_state="NO_SERVICE"
    fi

    if [ "$pid" != "NONE" ]; then
        oom_adj="$(adb_shell dumpsys activity oom 2>/dev/null \
            | awk -v p="$pid" '$0 ~ p {for(i=1;i<=NF;i++) if($i ~ /adj=|PERCEPTIBLE|FOREGROUND|CACHED|SERVICE/) print $i; exit}' || true)"
        if [ -z "$oom_adj" ]; then
            oom_adj="$(adb_shell cat "/proc/${pid}/oom_score_adj" 2>/dev/null || echo "UNKNOWN")"
        fi
    else
        oom_adj="NONE"
    fi

    doze_deep="$(adb_shell dumpsys deviceidle get deep 2>/dev/null | head -n 1 || echo "UNKNOWN")"
    doze_light="$(adb_shell dumpsys deviceidle get light 2>/dev/null | head -n 1 || echo "UNKNOWN")"
    standby_bucket="$(adb_shell am get-standby-bucket "$PACKAGE" 2>/dev/null | head -n 1 || echo "UNKNOWN")"

    if [ "$pid" != "NONE" ]; then
        mem_dump="$(adb_shell dumpsys meminfo "$PACKAGE" 2>/dev/null || true)"
        rss_kb="$(printf '%s\n' "$mem_dump" | awk '/TOTAL RSS:/ {print $3; found=1; exit} /TOTAL PSS:/ {pss=$3} END {if(!found && pss!="") print pss}' || true)"
        if [ -z "$rss_kb" ]; then
            rss_kb="0"
        fi
    else
        rss_kb="0"
    fi

    batt_dump="$(adb_shell dumpsys battery 2>/dev/null || true)"
    batt_pct="$(printf '%s\n' "$batt_dump" | awk '/level:/ {print $2; exit}' || echo "0")"
    batt_temp_raw="$(printf '%s\n' "$batt_dump" | awk '/temperature:/ {print $2; exit}' || echo "0")"
    batt_temp_c="$(awk -v t="${batt_temp_raw:-0}" 'BEGIN {printf "%.1f", t / 10.0}')"

    printf '%s|%s|%s|%s|%s|%s|%s|%s|%s\n' \
        "$fgs_state" "$pid" "$oom_adj" "$doze_deep" "$doze_light" \
        "$standby_bucket" "$rss_kb" "$batt_pct" "$batt_temp_c"
}

record_overnight_row() {
    local ts_utc="$1"
    local elapsed_s="$2"
    local row_pipe="$3"

    local fgs_state pid oom_adj doze_deep doze_light standby_bucket rss_kb batt_pct batt_temp_c
    IFS='|' read -r fgs_state pid oom_adj doze_deep doze_light standby_bucket rss_kb batt_pct batt_temp_c <<EOF
$row_pipe
EOF

    printf '%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s\n' \
        "$ts_utc" "$elapsed_s" "$fgs_state" "$pid" "$oom_adj" \
        "$doze_deep" "$doze_light" "$standby_bucket" "$rss_kb" \
        "$batt_pct" "$batt_temp_c" >> "$OV_CSV"

    OV_SAMPLES=$((OV_SAMPLES + 1))

    if [ "$fgs_state" != "RUNNING_FG" ]; then
        OV_FG_DROPS=$((OV_FG_DROPS + 1))
    fi
    if [ "$pid" = "NONE" ] || [ "$fgs_state" = "DEAD" ]; then
        OV_DEAD_SAMPLES=$((OV_DEAD_SAMPLES + 1))
    else
        if [ -z "$OV_FIRST_PID" ]; then
            OV_FIRST_PID="$pid"
            OV_LAST_PID="$pid"
        elif [ "$pid" != "$OV_LAST_PID" ]; then
            OV_PID_CHANGES=$((OV_PID_CHANGES + 1))
            OV_LAST_PID="$pid"
        fi
    fi

    case "$rss_kb" in
        ''|*[!0-9]*) ;;
        *)
            if [ "$rss_kb" -gt "$OV_PEAK_RSS_KB" ]; then
                OV_PEAK_RSS_KB="$rss_kb"
            fi
            ;;
    esac

    if [ -z "$OV_START_BATT" ]; then
        OV_START_BATT="$batt_pct"
    fi
    OV_END_BATT="$batt_pct"
}

write_overnight_summary() {
    local completion_state="${1:-COMPLETE}"
    local summary_md="${OUT_DIR}/overnight_summary.md"

    local batt_drain=0
    case "${OV_START_BATT:-}" in
        ''|*[!0-9]*) batt_drain=0 ;;
        *)
            case "${OV_END_BATT:-}" in
                ''|*[!0-9]*) batt_drain=0 ;;
                *) batt_drain=$((OV_START_BATT - OV_END_BATT)) ;;
            esac
            ;;
    esac

    local verdict="PASS"
    local reasons=""
    if [ "$OV_FG_DROPS" -gt 0 ]; then
        verdict="FAIL"
        reasons="${reasons}- Foreground service dropped on ${OV_FG_DROPS}/${OV_SAMPLES} samples.\n"
    fi
    if [ "$OV_DEAD_SAMPLES" -gt 0 ]; then
        verdict="FAIL"
        reasons="${reasons}- Process was dead on ${OV_DEAD_SAMPLES}/${OV_SAMPLES} samples.\n"
    fi
    if [ "$OV_PID_CHANGES" -gt 0 ]; then
        verdict="FAIL"
        reasons="${reasons}- Unexpected PID restarts detected (${OV_PID_CHANGES}).\n"
    fi
    if [ "$batt_drain" -gt "$MAX_OVERNIGHT_BATTERY_DRAIN" ]; then
        verdict="FAIL"
        reasons="${reasons}- Battery drain ${batt_drain}% exceeded threshold (${MAX_OVERNIGHT_BATTERY_DRAIN}%).\n"
    fi
    if [ -z "$reasons" ]; then
        reasons="- All overnight OEM Doze/FGS gates satisfied.\n"
    fi

    cat > "$summary_md" <<EOF
# Brimdrop Overnight OEM Survival Summary

- **Verdict:** **${verdict}** (${completion_state})
- **Mode:** \`overnight\` (dry_run=${DRY_RUN})
- **Device:** ${OV_DEVICE_INFO}
- **Package / Service:** \`${PACKAGE}\` / \`${SERVICE}\`
- **Samples Collected:** ${OV_SAMPLES} (interval=${INTERVAL_SECS}s, target duration=${DURATION_SECS}s)
- **Foreground Service Drops:** ${OV_FG_DROPS} (gate: \`0\`)
- **Dead Process Samples:** ${OV_DEAD_SAMPLES} (gate: \`0\`)
- **PID Restarts:** ${OV_PID_CHANGES} (initial PID=${OV_FIRST_PID:-NONE}, final PID=${OV_LAST_PID:-NONE}, gate: \`0\`)
- **Peak Memory RSS:** ${OV_PEAK_RSS_KB} KiB
- **Battery Level:** ${OV_START_BATT:-N/A}% -> ${OV_END_BATT:-N/A}% (delta: ${batt_drain}%, gate: \`<= ${MAX_OVERNIGHT_BATTERY_DRAIN}%\`)
- **CSV Log:** \`${OV_CSV}\`

## Gate Notes
$(printf '%b' "$reasons")
EOF

    OVERNIGHT_SUMMARY_WRITTEN=1
    log_info "Overnight verdict: ${verdict} (report: ${summary_md})"
    if [ "$verdict" != "PASS" ]; then
        return 1
    fi
    return 0
}

run_overnight_mode() {
    OV_CSV="${OUT_DIR}/overnight_metrics.csv"
    OV_SAMPLES=0
    OV_FG_DROPS=0
    OV_DEAD_SAMPLES=0
    OV_PID_CHANGES=0
    OV_FIRST_PID=""
    OV_LAST_PID=""
    OV_PEAK_RSS_KB=0
    OV_START_BATT=""
    OV_END_BATT=""
    OVERNIGHT_SUMMARY_WRITTEN=0

    printf 'timestamp_utc,elapsed_s,fgs_state,pid,oom_adj,doze_deep,doze_light,standby_bucket,rss_kb,battery_pct,battery_temp_c\n' > "$OV_CSV"

    if [ "$DRY_RUN" -eq 1 ]; then
        OV_DEVICE_INFO="Synthetic Dry-Run Pixel 9 Pro (Android 15 / API 35 / skin=stock)"
        log_info "[DRY-RUN] Simulating 5 overnight Doze soak samples (0h -> 8h)..."
        local synthetic_rows=(
            "0|RUNNING_FG|14210|200|ACTIVE|ACTIVE|5|68420|98|28.4"
            "7200|RUNNING_FG|14210|200|IDLE|IDLE|5|69104|97|26.1"
            "14400|RUNNING_FG|14210|200|IDLE|IDLE|5|69312|96|25.4"
            "21600|RUNNING_FG|14210|200|IDLE_MAINTENANCE|IDLE|5|70140|95|25.2"
            "28800|RUNNING_FG|14210|200|IDLE|IDLE|5|69888|94|25.5"
        )
        local entry elapsed rest ts_utc
        for entry in "${synthetic_rows[@]}"; do
            elapsed="${entry%%|*}"
            rest="${entry#*|}"
            ts_utc="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
            record_overnight_row "$ts_utc" "$elapsed" "$rest"
        done
        write_overnight_summary "DRY_RUN_COMPLETE"
        return $?
    fi

    log_info "Starting live overnight soak for ${DURATION_SECS}s (interval=${INTERVAL_SECS}s)..."
    local start_epoch now_epoch elapsed_s ts_utc row_pipe remaining sleep_for
    start_epoch="$(date +%s)"

    while true; do
        now_epoch="$(date +%s)"
        elapsed_s=$((now_epoch - start_epoch))
        ts_utc="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
        row_pipe="$(poll_overnight_sample_live)"
        record_overnight_row "$ts_utc" "$elapsed_s" "$row_pipe"

        log_info "Sample #${OV_SAMPLES} (t+${elapsed_s}s): ${row_pipe}"

        if [ "$elapsed_s" -ge "$DURATION_SECS" ]; then
            break
        fi
        remaining=$((DURATION_SECS - elapsed_s))
        sleep_for="$INTERVAL_SECS"
        if [ "$remaining" -lt "$sleep_for" ]; then
            sleep_for="$remaining"
        fi
        sleep "$sleep_for"
    done

    write_overnight_summary "COMPLETE"
}

# -----------------------------------------------------------------------------
# Mode 2: Reconnect Latency Under Forced Doze / Network Flap (< 3000ms Gate)
# -----------------------------------------------------------------------------
parse_reconnect_ms_from_log() {
    local log_file="$1"
    local trigger_ms="$2"
    local parsed=""

    # Markers emitted by the Android BrimdropForegroundService (tag BrimdropSync):
    #   BRIMDROP_RECONNECT_START trigger=<trigger>
    #   BRIMDROP_RECONNECT_OK ms=<n> BRIMDROP_RECONNECT_MS=<n> route=<route> RECONNECTED

    # Tier 1: explicit structured metric "BRIMDROP_RECONNECT_MS=<n>".
    parsed="$(grep -Eo 'BRIMDROP_RECONNECT_MS=[0-9]+' "$log_file" | head -n 1 | cut -d= -f2 || true)"
    if [ -n "$parsed" ]; then
        printf '%s\n' "$parsed"
        return 0
    fi

    # Tier 2: "BRIMDROP_RECONNECT_OK ms=<n>".
    parsed="$(grep -Eo 'BRIMDROP_RECONNECT_OK ms=[0-9]+' "$log_file" | head -n 1 | sed 's/.*ms=//' || true)"
    if [ -n "$parsed" ]; then
        printf '%s\n' "$parsed"
        return 0
    fi

    # Tier 3 & 4 need `logcat -v epoch` timestamps (first column, seconds.millis).
    local ok_epoch start_epoch
    ok_epoch="$(grep -E 'BRIMDROP_RECONNECT_OK|RECONNECTED|session_authenticated|route_connected' "$log_file" \
        | head -n 1 | awk '{print $1}' || true)"
    case "$ok_epoch" in
        ''|*[!0-9.]*) printf '%s\n' ""; return 0 ;;
    esac

    # Tier 3: on-device START -> OK delta.
    start_epoch="$(grep -E 'BRIMDROP_RECONNECT_START' "$log_file" | head -n 1 | awk '{print $1}' || true)"
    case "$start_epoch" in
        ''|*[!0-9.]*) ;;
        *)
            awk -v a="$start_epoch" -v b="$ok_epoch" 'BEGIN {d = int((b - a) * 1000 + 0.5); if (d < 0) d = 0; print d}'
            return 0
            ;;
    esac

    # Tier 4: OK epoch minus host-side trigger time (includes adb + detection lag).
    case "$trigger_ms" in
        ''|*[!0-9]*) printf '%s\n' ""; return 0 ;;
    esac
    awk -v b="$ok_epoch" -v t="$trigger_ms" 'BEGIN {d = int(b * 1000 - t + 0.5); if (d < 0) d = 0; print d}'
}

run_reconnect_mode() {
    local csv_file="${OUT_DIR}/reconnect_metrics.csv"
    local summary_md="${OUT_DIR}/reconnect_summary.md"
    printf 'cycle,timestamp_utc,trigger,reconnect_ms,gate_ms,verdict,log_excerpt\n' > "$csv_file"

    local passed=0
    local failed=0
    local min_ms=9999999
    local max_ms=0
    local sum_ms=0
    local measured_count=0

    local c trigger ts_utc cycle_log reconnect_ms verdict excerpt
    c=1
    while [ "$c" -le "$CYCLES" ]; do
        case "$RECONNECT_TRIGGER" in
            doze) trigger="doze" ;;
            wifi) trigger="wifi" ;;
            both)
                if [ $((c % 2)) -eq 1 ]; then
                    trigger="doze"
                else
                    trigger="wifi"
                fi
                ;;
        esac

        ts_utc="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
        cycle_log="${OUT_DIR}/reconnect_cycle_${c}.log"

        if [ "$DRY_RUN" -eq 1 ]; then
            # Deterministic synthetic logcat lines that rotate through every
            # parser tier so the real parsing code is exercised in dry-run.
            local sim_ms=$((480 + (c * 215)))
            local ok_epoch_s
            ok_epoch_s="$(awk -v ms="$sim_ms" 'BEGIN {printf "%.3f", 1764900000.000 + ms / 1000.0}')"
            case $((c % 4)) in
                1)  # Exact format emitted by BrimdropForegroundService
                    printf '1764900000.000 14210 14255 I %s: BRIMDROP_RECONNECT_START trigger=%s\n%s 14210 14255 I %s: BRIMDROP_RECONNECT_OK ms=%s BRIMDROP_RECONNECT_MS=%s route=LanDirect RECONNECTED\n' \
                        "$LOG_TAG" "$trigger" "$ok_epoch_s" "$LOG_TAG" "$sim_ms" "$sim_ms" > "$cycle_log"
                    ;;
                2)  # Tier 2: OK marker only
                    printf '%s 14210 14255 I %s: BRIMDROP_RECONNECT_OK ms=%s route=IrohDirect\n' \
                        "$ok_epoch_s" "$LOG_TAG" "$sim_ms" > "$cycle_log"
                    ;;
                3)  # Tier 3: START -> RECONNECTED epoch delta
                    printf '1764900000.000 14210 14255 I %s: BRIMDROP_RECONNECT_START trigger=%s\n%s 14210 14255 I %s: route=TailscaleHttps RECONNECTED\n' \
                        "$LOG_TAG" "$trigger" "$ok_epoch_s" "$LOG_TAG" > "$cycle_log"
                    ;;
                0)  # Tier 4: RECONNECTED epoch minus host trigger time
                    printf '%s 14210 14255 I %s: route=IrohRelay session_authenticated\n' \
                        "$ok_epoch_s" "$LOG_TAG" > "$cycle_log"
                    ;;
            esac
            reconnect_ms="$(parse_reconnect_ms_from_log "$cycle_log" "1764900000000")"
            if [ "$reconnect_ms" != "$sim_ms" ]; then
                log_err "[DRY-RUN] Parser mismatch on cycle ${c}: expected ${sim_ms}, got '${reconnect_ms}'"
                reconnect_ms=""
            fi
            excerpt="$(tail -n 1 "$cycle_log" | tr ',' ';')"
        else
            DEVICE_MODIFIED=1
            adb_cmd logcat -c >/dev/null 2>&1 || true

            if [ "$trigger" = "doze" ]; then
                log_info "Cycle ${c}/${CYCLES}: forcing deep Doze idle..."
                adb_shell dumpsys battery unplug >/dev/null
                adb_shell dumpsys deviceidle force-idle >/dev/null
                sleep 4
                local trig_ms
                trig_ms="$(now_epoch_ms)"
                adb_shell dumpsys deviceidle unforce >/dev/null
                adb_shell dumpsys battery reset >/dev/null
            else
                log_info "Cycle ${c}/${CYCLES}: toggling Wi-Fi off -> on..."
                adb_shell svc wifi disable >/dev/null
                sleep 4
                local trig_ms
                trig_ms="$(now_epoch_ms)"
                adb_shell svc wifi enable >/dev/null
            fi

            # Poll logcat up to RECONNECT_TIMEOUT_SECS for reconnect marker
            local waited=0
            reconnect_ms=""
            while [ "$waited" -lt "$RECONNECT_TIMEOUT_SECS" ]; do
                adb_cmd logcat -d -v epoch -s "${LOG_TAG}:*" > "$cycle_log" 2>/dev/null || true
                reconnect_ms="$(parse_reconnect_ms_from_log "$cycle_log" "$trig_ms")"
                if [ -n "$reconnect_ms" ]; then
                    break
                fi
                sleep 1
                waited=$((waited + 1))
            done

            excerpt="$(grep -E 'BRIMDROP_RECONNECT_OK|BRIMDROP_RECONNECT_MS=|RECONNECTED|session_authenticated|route_connected' "$cycle_log" \
                | head -n 1 | tr ',' ';' || true)"
            if [ -z "$excerpt" ]; then
                excerpt="TIMEOUT_AFTER_${RECONNECT_TIMEOUT_SECS}s"
            fi
        fi

        if [ -n "$reconnect_ms" ] && [ "$reconnect_ms" -lt "$RECONNECT_GATE_MS" ]; then
            verdict="PASS"
            passed=$((passed + 1))
        else
            verdict="FAIL"
            failed=$((failed + 1))
            if [ -z "$reconnect_ms" ]; then
                reconnect_ms="TIMEOUT"
            fi
        fi

        case "$reconnect_ms" in
            ''|*[!0-9]*) ;;
            *)
                measured_count=$((measured_count + 1))
                sum_ms=$((sum_ms + reconnect_ms))
                if [ "$reconnect_ms" -lt "$min_ms" ]; then min_ms="$reconnect_ms"; fi
                if [ "$reconnect_ms" -gt "$max_ms" ]; then max_ms="$reconnect_ms"; fi
                ;;
        esac

        printf '%s,%s,%s,%s,%s,%s,"%s"\n' \
            "$c" "$ts_utc" "$trigger" "$reconnect_ms" "$RECONNECT_GATE_MS" "$verdict" "$excerpt" >> "$csv_file"
        log_info "Cycle ${c}/${CYCLES} [${trigger}]: reconnect_ms=${reconnect_ms} (gate < ${RECONNECT_GATE_MS}ms) -> ${verdict}"

        c=$((c + 1))
    done

    local avg_ms="N/A"
    if [ "$measured_count" -gt 0 ]; then
        avg_ms=$((sum_ms / measured_count))
    else
        min_ms="N/A"
        max_ms="N/A"
    fi

    local overall="PASS"
    if [ "$failed" -gt 0 ]; then
        overall="FAIL"
    fi

    cat > "$summary_md" <<EOF
# Brimdrop Reconnect Latency Summary

- **Verdict:** **${overall}**
- **Mode:** \`reconnect\` (dry_run=${DRY_RUN}, trigger=${RECONNECT_TRIGGER})
- **Device:** ${OV_DEVICE_INFO}
- **Cycles Passed / Total:** ${passed} / ${CYCLES}
- **Reconnect Gate:** \`< ${RECONNECT_GATE_MS} ms\`
- **Measured Latency:** min=${min_ms} ms | avg=${avg_ms} ms | max=${max_ms} ms
- **CSV Log:** \`${csv_file}\`
EOF

    log_info "Reconnect verdict: ${overall} (report: ${summary_md})"
    if [ "$overall" != "PASS" ]; then
        return 1
    fi
    return 0
}

# -----------------------------------------------------------------------------
# Mode 3: Deterministic 1 GiB Payload Push + On-Device SHA-256 Verification
# -----------------------------------------------------------------------------
run_file_1gb_mode() {
    local csv_file="${OUT_DIR}/file_1gb_metrics.csv"
    local summary_md="${OUT_DIR}/file_1gb_summary.md"
    printf 'timestamp_utc,payload_mib,payload_bytes,seed,local_sha256,remote_sha256,push_ms,throughput_mb_s,verdict\n' > "$csv_file"

    local actual_mb="$PAYLOAD_MB"
    if [ "$DRY_RUN" -eq 1 ] && [ "$PAYLOAD_MB_EXPLICIT" -eq 0 ]; then
        actual_mb=4
    fi

    TEMP_PAYLOAD_FILE="${OUT_DIR}/brimdrop_payload_${actual_mb}mib.bin"
    local remote_file="${REMOTE_DIR}/brimdrop_payload_${actual_mb}mib.bin"
    local ts_utc
    ts_utc="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

    log_info "Generating deterministic ${actual_mb} MiB payload (seed=${PAYLOAD_SEED})..."
    generate_deterministic_payload "$TEMP_PAYLOAD_FILE" "$actual_mb" "$PAYLOAD_SEED"

    local payload_bytes
    payload_bytes="$(wc -c < "$TEMP_PAYLOAD_FILE" | tr -d ' ')"
    local local_sha
    local_sha="$(sha256_file "$TEMP_PAYLOAD_FILE")"
    log_info "Local payload ready: ${payload_bytes} bytes, SHA-256=${local_sha}"

    local start_ms end_ms push_ms throughput_mbs remote_sha verdict

    if [ "$DRY_RUN" -eq 1 ]; then
        # Dry-run verifies a real copy + SHA-256 verification locally without adb
        local sim_copy="${OUT_DIR}/brimdrop_payload_${actual_mb}mib.verified_copy.bin"
        start_ms="$(now_epoch_ms)"
        cp "$TEMP_PAYLOAD_FILE" "$sim_copy"
        end_ms="$(now_epoch_ms)"
        push_ms=$((end_ms - start_ms))
        if [ "$push_ms" -le 0 ]; then push_ms=1; fi
        remote_sha="$(sha256_file "$sim_copy")"
        if [ "$KEEP_PAYLOAD" -eq 0 ]; then
            rm -f "$sim_copy"
        fi
    else
        adb_shell mkdir -p "$REMOTE_DIR" >/dev/null
        log_info "Pushing ${actual_mb} MiB payload to ${remote_file} via adb..."
        start_ms="$(now_epoch_ms)"
        adb_cmd push "$TEMP_PAYLOAD_FILE" "$remote_file" >/dev/null
        end_ms="$(now_epoch_ms)"
        push_ms=$((end_ms - start_ms))
        if [ "$push_ms" -le 0 ]; then push_ms=1; fi

        log_info "Computing on-device SHA-256..."
        remote_sha="$(adb_shell sha256sum "$remote_file" 2>/dev/null | awk '{print $1}' || true)"
        if [ -z "$remote_sha" ]; then
            remote_sha="$(adb_shell toybox sha256sum "$remote_file" 2>/dev/null | awk '{print $1}' || true)"
        fi
        if [ -z "$remote_sha" ]; then
            die "Could not compute SHA-256 on target Android device"
        fi

        if [ "$KEEP_PAYLOAD" -eq 0 ]; then
            adb_shell rm -f "$remote_file" >/dev/null 2>&1 || true
        fi
    fi

    throughput_mbs="$(awk -v bytes="$payload_bytes" -v ms="$push_ms" 'BEGIN {printf "%.2f", (bytes / 1048576.0) / (ms / 1000.0)}')"

    if [ "$local_sha" = "$remote_sha" ]; then
        verdict="PASS"
    else
        verdict="FAIL"
    fi

    printf '%s,%s,%s,%s,%s,%s,%s,%s,%s\n' \
        "$ts_utc" "$actual_mb" "$payload_bytes" "$PAYLOAD_SEED" \
        "$local_sha" "$remote_sha" "$push_ms" "$throughput_mbs" "$verdict" >> "$csv_file"

    cat > "$summary_md" <<EOF
# Brimdrop Deterministic File Transfer Checksum Summary

- **Verdict:** **${verdict}**
- **Mode:** \`file-1gb\` (dry_run=${DRY_RUN})
- **Device:** ${OV_DEVICE_INFO}
- **Payload Size:** ${actual_mb} MiB (${payload_bytes} bytes)
- **Seed:** \`${PAYLOAD_SEED}\`
- **Local SHA-256:** \`${local_sha}\`
- **Remote SHA-256:** \`${remote_sha}\`
- **Transfer Time / Speed:** ${push_ms} ms (${throughput_mbs} MiB/s)
- **CSV Log:** \`${csv_file}\`
EOF

    log_info "File-1GB verdict: ${verdict} (SHA-256 match=${local_sha}, speed=${throughput_mbs} MiB/s, report=${summary_md})"
    if [ "$verdict" != "PASS" ]; then
        return 1
    fi
    return 0
}

# -----------------------------------------------------------------------------
# CLI Parsing
# -----------------------------------------------------------------------------
while [ $# -gt 0 ]; do
    case "$1" in
        --mode)
            [ $# -ge 2 ] || die "--mode requires a value"
            MODE="$2"
            MODE_EXPLICIT=1
            shift 2
            ;;
        --dry-run)
            DRY_RUN=1
            shift
            ;;
        --adb)
            [ $# -ge 2 ] || die "--adb requires a path"
            ADB_BIN="$2"
            shift 2
            ;;
        -s|--serial)
            [ $# -ge 2 ] || die "--serial requires a device serial"
            ADB_SERIAL="$2"
            shift 2
            ;;
        --package)
            [ $# -ge 2 ] || die "--package requires a package name"
            PACKAGE="$2"
            shift 2
            ;;
        --service)
            [ $# -ge 2 ] || die "--service requires a service class"
            SERVICE="$2"
            shift 2
            ;;
        --log-tag)
            [ $# -ge 2 ] || die "--log-tag requires a tag"
            LOG_TAG="$2"
            shift 2
            ;;
        --interval)
            [ $# -ge 2 ] || die "--interval requires seconds"
            INTERVAL_SECS="$2"
            require_pos_int "--interval" "$INTERVAL_SECS"
            shift 2
            ;;
        --duration)
            [ $# -ge 2 ] || die "--duration requires seconds"
            DURATION_SECS="$2"
            require_pos_int "--duration" "$DURATION_SECS"
            shift 2
            ;;
        --max-battery-drain)
            [ $# -ge 2 ] || die "--max-battery-drain requires a percentage"
            MAX_OVERNIGHT_BATTERY_DRAIN="$2"
            require_nonneg_int "--max-battery-drain" "$MAX_OVERNIGHT_BATTERY_DRAIN"
            shift 2
            ;;
        --cycles)
            [ $# -ge 2 ] || die "--cycles requires an integer"
            CYCLES="$2"
            require_pos_int "--cycles" "$CYCLES"
            shift 2
            ;;
        --trigger)
            [ $# -ge 2 ] || die "--trigger requires doze|wifi|both"
            RECONNECT_TRIGGER="$2"
            shift 2
            ;;
        --reconnect-gate-ms)
            [ $# -ge 2 ] || die "--reconnect-gate-ms requires milliseconds"
            RECONNECT_GATE_MS="$2"
            require_pos_int "--reconnect-gate-ms" "$RECONNECT_GATE_MS"
            shift 2
            ;;
        --reconnect-timeout)
            [ $# -ge 2 ] || die "--reconnect-timeout requires seconds"
            RECONNECT_TIMEOUT_SECS="$2"
            require_pos_int "--reconnect-timeout" "$RECONNECT_TIMEOUT_SECS"
            shift 2
            ;;
        --payload-mb)
            [ $# -ge 2 ] || die "--payload-mb requires MiB size"
            PAYLOAD_MB="$2"
            PAYLOAD_MB_EXPLICIT=1
            require_pos_int "--payload-mb" "$PAYLOAD_MB"
            shift 2
            ;;
        --seed)
            [ $# -ge 2 ] || die "--seed requires a value"
            PAYLOAD_SEED="$2"
            shift 2
            ;;
        --remote-dir)
            [ $# -ge 2 ] || die "--remote-dir requires a path"
            REMOTE_DIR="$2"
            shift 2
            ;;
        --keep-payload)
            KEEP_PAYLOAD=1
            shift
            ;;
        --out-dir)
            [ $# -ge 2 ] || die "--out-dir requires a directory path"
            OUT_DIR="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            die "Unknown option: $1 (use --help for usage)"
            ;;
    esac
done

case "$RECONNECT_TRIGGER" in
    doze|wifi|both) ;;
    *) die "Invalid --trigger '${RECONNECT_TRIGGER}' (expected: doze, wifi, or both)" ;;
esac

if [ "$MODE_EXPLICIT" -eq 0 ] && [ "$DRY_RUN" -eq 0 ]; then
    MODE="overnight"
fi

if [ -n "$MODE" ]; then
    case "$MODE" in
        overnight|reconnect|file-1gb) ;;
        *) die "Invalid --mode '${MODE}' (expected: overnight, reconnect, or file-1gb)" ;;
    esac
fi

TIMESTAMP_SLUG="$(date -u +"%Y%m%dT%H%M%SZ")"
if [ -z "$OUT_DIR" ]; then
    if [ "$DRY_RUN" -eq 1 ]; then
        OUT_DIR="${TMPDIR:-/tmp}/brimdrop-oem-harness-dryrun-${TIMESTAMP_SLUG}"
    else
        OUT_DIR="${TMPDIR:-/tmp}/brimdrop-oem-harness-${MODE}-${TIMESTAMP_SLUG}"
    fi
fi
mkdir -p "$OUT_DIR"

# -----------------------------------------------------------------------------
# Main Dispatch
# -----------------------------------------------------------------------------
if [ "$DRY_RUN" -eq 1 ]; then
    if detect_adb; then
        log_info "[DRY-RUN] Auto-detected adb binary: ${ADB_BIN}"
    else
        log_info "[DRY-RUN] adb binary not installed locally (skipped in dry-run)"
    fi
    log_info "[DRY-RUN] Output directory: ${OUT_DIR}"

    overall_status=0
    if [ "$MODE_EXPLICIT" -eq 1 ]; then
        case "$MODE" in
            overnight) run_overnight_mode || overall_status=1 ;;
            reconnect)
                OV_DEVICE_INFO="Synthetic Dry-Run Pixel 9 Pro (Android 15 / API 35 / skin=stock)"
                run_reconnect_mode || overall_status=1
                ;;
            file-1gb)
                OV_DEVICE_INFO="Synthetic Dry-Run Pixel 9 Pro (Android 15 / API 35 / skin=stock)"
                run_file_1gb_mode || overall_status=1
                ;;
        esac
    else
        MODE="overnight"
        run_overnight_mode || overall_status=1
        MODE="reconnect"
        run_reconnect_mode || overall_status=1
        MODE="file-1gb"
        run_file_1gb_mode || overall_status=1
        MODE="dry-run-all"
    fi

    cat > "${OUT_DIR}/summary.md" <<EOF
# Brimdrop OEM Harness Dry-Run Report

- **Timestamp (UTC):** ${TIMESTAMP_SLUG}
- **Detected ADB:** ${ADB_BIN:-not-installed}
- **Package / Service:** \`${PACKAGE}\` / \`${SERVICE}\`
- **Executed Scope:** \`${MODE}\`
- **Overall Verdict:** **$([ "$overall_status" -eq 0 ] && echo PASS || echo FAIL)**
- **Artifacts Directory:** \`${OUT_DIR}\`
EOF
    log_info "[DRY-RUN] Combined summary written to ${OUT_DIR}/summary.md"
    exit "$overall_status"
fi

verify_device_ready
log_info "Output directory: ${OUT_DIR}"

case "$MODE" in
    overnight) run_overnight_mode ;;
    reconnect) run_reconnect_mode ;;
    file-1gb)  run_file_1gb_mode ;;
esac
