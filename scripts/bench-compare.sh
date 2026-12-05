#!/usr/bin/env bash
# =============================================================================
# Brimdrop Honest Cross-Device Benchmark Harness (Brimdrop vs LocalSend vs Blip)
# =============================================================================
# Reproducible real-hardware benchmark toolkit for macOS <-> Android transfers.
# Never fabricates numbers: every row in the output CSV comes from a real run
# with millisecond timestamps and SHA-256 verification on the receiver.
#
# Subcommands:
#   protocol   Print the fair side-by-side testing checklist
#   gen        Generate incompressible /dev/urandom 50MiB / 500MiB / 1GiB files
#              (+ SHA256SUMS, and optionally push to Android via adb)
#   env        Capture Mac + Android hardware & Wi-Fi link conditions
#   ceiling    Measure raw single-stream TCP Wi-Fi ceiling (Mac -> Android)
#   watch      Time one real transfer (press Enter when tapping Send) with
#              millisecond receiver polling + SHA-256 verification -> CSV
#   summary    Summarize a recorded CSV into a Markdown table (median/min/max)
# =============================================================================
set -euo pipefail

BENCH_DIR="${BRIMDROP_BENCH_DIR:-$HOME/BrimdropBench}"
ANDROID_BENCH_DIR="/sdcard/Download/brimdrop-bench"
CSV_FILE="${BRIMDROP_BENCH_CSV:-$BENCH_DIR/results.csv}"

usage() {
  cat <<'EOF'
Usage: scripts/bench-compare.sh <command> [args]

Commands:
  protocol
      Print the exact fair-test protocol (alternating runs, Wi-Fi lock, verification).

  gen [--push]
      Generate incompressible /dev/urandom test payloads in $BRIMDROP_BENCH_DIR:
        bench_50MiB.bin   (52,428,800 bytes)
        bench_500MiB.bin  (524,288,000 bytes)
        bench_1GiB.bin    (1,073,741,824 bytes)
      Writes SHA256SUMS. With --push, copies files to Android via adb.

  env
      Record Mac + Android hardware and Wi-Fi link conditions to $BRIMDROP_BENCH_DIR/env.txt.

  ceiling [size_mib]
      Measure raw single-stream TCP throughput ceiling Mac -> Android over Wi-Fi
      (default: 250 MiB). Requires adb + toybox nc on Android and Android LAN IP.

  watch <mac|android> <app> <direction> <size_label> <dest_dir> [run_idx]
      Measure one real transfer end-to-end and append a verified row to CSV.
      Example (Android -> Mac, 500 MiB, Brimdrop, run 1):
        scripts/bench-compare.sh watch mac brimdrop android_to_mac 500MiB "$HOME/Downloads" 1
      Example (Mac -> Android, 500 MiB, LocalSend, run 1):
        scripts/bench-compare.sh watch android localsend mac_to_android 500MiB "/sdcard/Download" 1

      size_label: 50MiB | 500MiB | 1GiB
      app:        brimdrop | localsend | blip | <other>
      direction:  mac_to_android | android_to_mac

  summary [csv_path]
      Print a Markdown comparison table (median / min / max) from recorded CSV rows.

Environment overrides:
  BRIMDROP_BENCH_DIR   (default: ~/BrimdropBench)
  BRIMDROP_BENCH_CSV   (default: ~/BrimdropBench/results.csv)
EOF
}

now_ms() {
  python3 -c 'import time; print(int(time.time() * 1000))'
}

payload_filename() {
  case "$1" in
    50MiB)  echo "bench_50MiB.bin" ;;
    500MiB) echo "bench_500MiB.bin" ;;
    1GiB)   echo "bench_1GiB.bin" ;;
    *)
      echo "ERROR: unknown size_label '$1' (expected 50MiB, 500MiB, or 1GiB)" >&2
      exit 1
      ;;
  esac
}

payload_bytes() {
  case "$1" in
    50MiB)  echo $((50 * 1024 * 1024)) ;;
    500MiB) echo $((500 * 1024 * 1024)) ;;
    1GiB)   echo $((1024 * 1024 * 1024)) ;;
    *)
      echo "ERROR: unknown size_label '$1'" >&2
      exit 1
      ;;
  esac
}

cmd_protocol() {
  cat <<'EOF'
=== Brimdrop Honest Cross-Device Benchmark Protocol ===

1. Pre-conditions (hold constant across ALL apps):
   - Same Wi-Fi AP, same 5 GHz / 6 GHz band & channel, devices stationary (~1–2 m from router).
   - Phone plugged into power, screen awake, app in foreground; Mac plugged in.
   - Close other heavy transfers / cloud backups / iCloud sync during the run.
   - Record environment first:
       scripts/bench-compare.sh env
   - Measure raw Wi-Fi TCP ceiling (optional but recommended reference):
       scripts/bench-compare.sh ceiling 250

2. Generate identical incompressible test files (once):
     scripts/bench-compare.sh gen --push
   (Uses /dev/urandom so neither TLS nor any proprietary protocol can cheat with compression.)

3. Run 5 trials per app & direction, ALTERNATING app order each round:
   Round 1: Brimdrop -> LocalSend -> Blip
   Round 2: LocalSend -> Blip -> Brimdrop
   Round 3: Blip -> Brimdrop -> LocalSend
   Round 4: Brimdrop -> Blip -> LocalSend
   Round 5: LocalSend -> Brimdrop -> Blip
   (Delete the previously received copy from the receiver directory between runs so
    content deduplication or collision-renaming never skews timing.)

4. Timing procedure (`watch` subcommand):
   - Start `scripts/bench-compare.sh watch ...` BEFORE tapping Send.
   - Press ENTER at the exact moment you tap Send (or drop the file).
   - The script snapshots existing files in the destination directory, polls for the new
     file reaching the exact expected byte count with millisecond timestamps, computes:
       * ttfb_ms     = time from Send tap until first bytes appear on receiver
       * transfer_ms = time from first bytes until final byte count stabilizes
       * e2e_ms      = total time from Send tap until complete on disk
     and verifies the receiver's SHA-256 against SHA256SUMS.
   - Screen-record both devices as raw visual evidence if publishing externally.

5. Report results honestly:
     scripts/bench-compare.sh summary
   - Publish median, min, and max across all 5 runs in BOTH MB/s (10^6) and MiB/s (2^20),
     along with exact Wi-Fi link conditions and the raw CSV file.
   - Never publish a number that is not in the CSV.
EOF
}

cmd_gen() {
  local push_android=false
  if [[ "${1:-}" == "--push" ]]; then
    push_android=true
  fi
  mkdir -p "$BENCH_DIR"
  echo "Generating incompressible /dev/urandom payloads in $BENCH_DIR ..."
  for label in 50MiB 500MiB 1GiB; do
    local fname mib path
    fname=$(payload_filename "$label")
    path="$BENCH_DIR/$fname"
    case "$label" in
      50MiB)  mib=50 ;;
      500MiB) mib=500 ;;
      1GiB)   mib=1024 ;;
    esac
    if [[ -f "$path" ]] && [[ $(stat -f %z "$path") -eq $((mib * 1024 * 1024)) ]]; then
      echo "  [exists] $fname ($mib MiB)"
    else
      echo "  [create] $fname ($mib MiB)..."
      dd if=/dev/urandom of="$path" bs=1048576 count="$mib" status=progress 2>&1 || \
        dd if=/dev/urandom of="$path" bs=1048576 count="$mib"
    fi
  done

  echo "Computing SHA-256 checksums -> $BENCH_DIR/SHA256SUMS ..."
  (cd "$BENCH_DIR" && shasum -a 256 bench_50MiB.bin bench_500MiB.bin bench_1GiB.bin > SHA256SUMS)
  cat "$BENCH_DIR/SHA256SUMS"

  if [[ "$push_android" == true ]]; then
    if ! command -v adb >/dev/null 2>&1; then
      echo "ERROR: adb not found in PATH" >&2
      exit 1
    fi
    echo "Pushing payloads to Android ($ANDROID_BENCH_DIR)..."
    adb shell "mkdir -p '$ANDROID_BENCH_DIR'"
    for label in 50MiB 500MiB 1GiB; do
      local fname
      fname=$(payload_filename "$label")
      adb push "$BENCH_DIR/$fname" "$ANDROID_BENCH_DIR/$fname"
    done
    adb push "$BENCH_DIR/SHA256SUMS" "$ANDROID_BENCH_DIR/SHA256SUMS"
    echo "Done pushing payloads to Android."
  fi
}

cmd_env() {
  mkdir -p "$BENCH_DIR"
  local out="$BENCH_DIR/env.txt"
  {
    echo "=== Benchmark Environment Snapshot ==="
    echo "Timestamp (UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo ""
    echo "--- macOS Host ---"
    echo "Model/CPU: $(sysctl -n machdep.cpu.brand_string 2>/dev/null || uname -m)"
    echo "RAM bytes: $(sysctl -n hw.memsize 2>/dev/null || echo unknown)"
    echo "macOS:     $(sw_vers -productVersion 2>/dev/null || uname -r) ($(sw_vers -buildVersion 2>/dev/null || true))"
    echo "Wi-Fi (system_profiler SPAirPortDataType, Current Network Information):"
    system_profiler SPAirPortDataType 2>/dev/null | awk '/Current Network Information:/,/Other Local Wi-Fi Networks:/' | head -25 || true
    echo ""
    echo "--- Android Device (via adb) ---"
    if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
      echo "Model:   $(adb shell getprop ro.product.manufacturer | tr -d '\r') $(adb shell getprop ro.product.model | tr -d '\r')"
      echo "Android: $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r'))"
      echo "Wi-Fi link:"
      adb shell dumpsys wifi 2>/dev/null | grep -iE "mWifiInfo|SSID:|RSSI:|Link speed:|Frequency:|Rx Link speed:|Tx Link speed:" | head -12 || true
      echo "IPv4 wlan0:"
      adb shell ip -4 addr show wlan0 2>/dev/null | grep inet || true
    else
      echo "(No adb device connected)"
    fi
  } | tee "$out"
  echo ""
  echo "Saved environment snapshot to $out"
}

cmd_ceiling() {
  local size_mib="${1:-250}"
  local port=54321
  if ! command -v adb >/dev/null 2>&1 || ! adb get-state >/dev/null 2>&1; then
    echo "ERROR: Connect Android via adb first to detect LAN IP and start sink." >&2
    exit 1
  fi
  local phone_ip
  phone_ip=$(adb shell ip -4 addr show wlan0 | awk '/inet /{print $2}' | cut -d/ -f1 | tr -d '\r' | head -1)
  if [[ -z "$phone_ip" ]]; then
    echo "ERROR: Could not determine Android wlan0 IPv4 address." >&2
    exit 1
  fi
  if ! adb shell 'command -v toybox >/dev/null 2>&1 && toybox nc --help >/dev/null 2>&1'; then
    echo "ERROR: Android device lacks 'toybox nc'. Install iperf3/termux or run a TCP sink manually." >&2
    exit 1
  fi

  echo "Measuring raw single-stream TCP ceiling Mac -> Android ($phone_ip:$port), ${size_mib} MiB..."
  adb shell "toybox nc -l -p $port > /dev/null" &
  local sink_pid=$!
  sleep 1

  local start_ms end_ms elapsed_ms
  start_ms=$(now_ms)
  dd if=/dev/zero bs=1048576 count="$size_mib" 2>/dev/null | nc -w 5 "$phone_ip" "$port"
  wait "$sink_pid" || true
  end_ms=$(now_ms)
  elapsed_ms=$((end_ms - start_ms))
  if [[ "$elapsed_ms" -le 0 ]]; then elapsed_ms=1; fi

  python3 - "$size_mib" "$elapsed_ms" <<'PY'
import sys
mib = int(sys.argv[1])
ms = int(sys.argv[2])
total_bytes = mib * 1024 * 1024
secs = ms / 1000.0
mb_s = (total_bytes / 1_000_000.0) / secs
mib_s = (total_bytes / (1024.0 * 1024.0)) / secs
print(f"Raw TCP Wi-Fi ceiling: {mib} MiB in {secs:.3f}s = {mb_s:.1f} MB/s ({mib_s:.1f} MiB/s)")
PY
}

ensure_csv_header() {
  mkdir -p "$(dirname "$CSV_FILE")"
  if [[ ! -f "$CSV_FILE" ]]; then
    echo "app,direction,size_label,size_bytes,run_idx,ttfb_ms,transfer_ms,e2e_ms,mbps_decimal,mibs_binary,sha256_ok,timestamp_utc" > "$CSV_FILE"
  fi
}

lookup_expected_sha() {
  local fname="$1"
  local sums="$BENCH_DIR/SHA256SUMS"
  if [[ ! -f "$sums" ]]; then
    echo "ERROR: $sums not found. Run 'scripts/bench-compare.sh gen' first." >&2
    exit 1
  fi
  awk -v f="$fname" '$2 == f {print $1; exit}' "$sums"
}

cmd_watch() {
  if [[ $# -lt 5 ]]; then
    echo "Usage: scripts/bench-compare.sh watch <mac|android> <app> <direction> <size_label> <dest_dir> [run_idx]" >&2
    exit 1
  fi
  local target="$1"
  local app="$2"
  local direction="$3"
  local size_label="$4"
  local dest_dir="$5"
  local run_idx="${6:-1}"

  local fname expected_bytes expected_sha
  fname=$(payload_filename "$size_label")
  expected_bytes=$(payload_bytes "$size_label")
  expected_sha=$(lookup_expected_sha "$fname")
  if [[ -z "$expected_sha" ]]; then
    echo "ERROR: Could not find $fname in $BENCH_DIR/SHA256SUMS" >&2
    exit 1
  fi

  ensure_csv_header
  echo "=== Watch: app=$app dir=$direction size=$size_label ($expected_bytes bytes) run=#$run_idx ==="
  echo "Receiver target: $target ($dest_dir)"
  echo "Expected SHA-256: $expected_sha"
  echo ""
  echo "Make sure any previous copy of $fname is deleted from $dest_dir."
  read -r -p "Press ENTER at the exact moment you tap Send... "

  local start_ms first_byte_ms=0 end_ms=0 found_path=""
  start_ms=$(now_ms)
  echo "Watching $dest_dir for incoming file reaching $expected_bytes bytes (Ctrl+C to abort)..."

  if [[ "$target" == "mac" ]]; then
    read -r first_byte_ms end_ms found_path < <(
      python3 - "$dest_dir" "$expected_bytes" "$start_ms" <<'PY'
import os, sys, time

dest_dir = os.path.expanduser(sys.argv[1])
expected = int(sys.argv[2])
start_ms = int(sys.argv[3])

def snapshot():
    out = {}
    for root, _, files in os.walk(dest_dir):
        for f in files:
            p = os.path.join(root, f)
            try:
                st = os.stat(p)
                out[p] = (st.st_size, st.st_mtime_ns)
            except OSError:
                pass
    return out

before = snapshot()
first_byte_ms = 0
found = ""
while True:
    now = int(time.time() * 1000)
    cur = snapshot()
    for p, (sz, mt) in cur.items():
        prev = before.get(p)
        if prev is None or prev != (sz, mt):
            if sz > 0 and first_byte_ms == 0:
                first_byte_ms = now
            if sz == expected and not p.endswith(".part") and not p.endswith(".tmp") and not p.endswith(".crdownload"):
                found = p
                end_ms = now
                print(f"{first_byte_ms} {end_ms} {found}")
                sys.exit(0)
    time.sleep(0.02)
PY
    )
    local actual_sha
    actual_sha=$(shasum -a 256 "$found_path" | awk '{print $1}')
  elif [[ "$target" == "android" ]]; then
    if ! command -v adb >/dev/null 2>&1 || ! adb get-state >/dev/null 2>&1; then
      echo "ERROR: Android device not connected via adb" >&2
      exit 1
    fi
    local stem="${fname%.bin}"
    while true; do
      local now
      now=$(now_ms)
      # Inspect matching files (including .part temp files for accurate TTFB detection)
      local line
      line=$(adb shell "for f in '$dest_dir'/*'$stem'* '$dest_dir'/Brimdrop/*'$stem'*; do [ -f \"\$f\" ] && echo \"\$(stat -c %s \"\$f\" 2>/dev/null) \$f\"; done" 2>/dev/null | tr -d '\r' | awk '$1 > 0' | sort -nr | head -1 || true)
      if [[ -n "$line" ]]; then
        local sz fpath
        sz=$(echo "$line" | awk '{print $1}')
        fpath=$(echo "$line" | cut -d' ' -f2-)
        if [[ "$sz" -gt 0 && "$first_byte_ms" -eq 0 ]]; then
          first_byte_ms="$now"
        fi
        if [[ "$sz" -eq "$expected_bytes" && "$fpath" != *.part && "$fpath" != *.tmp ]]; then
          end_ms="$now"
          found_path="$fpath"
          break
        fi
      fi
      sleep 0.05
    done
    local actual_sha
    actual_sha=$(adb shell "sha256sum '$found_path'" | tr -d '\r' | awk '{print $1}')
  else
    echo "ERROR: target must be 'mac' or 'android'" >&2
    exit 1
  fi

  local sha_ok="false"
  if [[ "$actual_sha" == "$expected_sha" ]]; then
    sha_ok="true"
  fi
  if [[ "$first_byte_ms" -eq 0 ]]; then
    first_byte_ms="$start_ms"
  fi

  local ttfb_ms=$((first_byte_ms - start_ms))
  local transfer_ms=$((end_ms - first_byte_ms))
  local e2e_ms=$((end_ms - start_ms))
  if [[ "$transfer_ms" -le 0 ]]; then transfer_ms=1; fi
  if [[ "$e2e_ms" -le 0 ]]; then e2e_ms=1; fi

  local mbps_dec mibs_bin ts_utc
  ts_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  read -r mbps_dec mibs_bin < <(
    python3 - "$expected_bytes" "$e2e_ms" <<'PY'
import sys
b = int(sys.argv[1]); ms = int(sys.argv[2]); s = ms / 1000.0
print(f"{(b/1_000_000.0)/s:.2f} {(b/(1024.0*1024.0))/s:.2f}")
PY
  )

  echo ""
  echo "Completed: $found_path"
  echo "  TTFB:        ${ttfb_ms} ms"
  echo "  Transfer:    ${transfer_ms} ms"
  echo "  End-to-End:  ${e2e_ms} ms  ->  ${mbps_dec} MB/s (${mibs_bin} MiB/s)"
  echo "  SHA-256 ok:  ${sha_ok} (${actual_sha:0:16}...)"

  echo "${app},${direction},${size_label},${expected_bytes},${run_idx},${ttfb_ms},${transfer_ms},${e2e_ms},${mbps_dec},${mibs_bin},${sha_ok},${ts_utc}" >> "$CSV_FILE"
  echo "Appended row to $CSV_FILE"
}

cmd_summary() {
  local csv="${1:-$CSV_FILE}"
  if [[ ! -f "$csv" ]]; then
    echo "No CSV found at $csv" >&2
    exit 1
  fi
  python3 - "$csv" <<'PY'
import csv, statistics, sys
from collections import defaultdict

rows = defaultdict(list)
with open(sys.argv[1], newline="") as f:
    for r in csv.DictReader(f):
        key = (r["direction"], r["size_label"], r["app"])
        rows[key].append(r)

print("| Direction | Size | App | Runs | Verified | Median (s) | Min..Max (s) | Median MB/s (10^6) | Median MiB/s (2^20) |")
print("|---|---|---|---:|---:|---:|---|---:|---:|")
for (direction, size_label, app), items in sorted(rows.items()):
    e2e_s = [int(x["e2e_ms"]) / 1000.0 for x in items]
    mbps = [float(x["mbps_decimal"]) for x in items]
    mibs = [float(x["mibs_binary"]) for x in items]
    ok = sum(1 for x in items if x["sha256_ok"].lower() == "true")
    med_s = statistics.median(e2e_s)
    med_mb = statistics.median(mbps)
    med_mib = statistics.median(mibs)
    print(
        f"| {direction} | {size_label} | {app} | {len(items)} | {ok}/{len(items)} "
        f"| {med_s:.2f} | {min(e2e_s):.2f}..{max(e2e_s):.2f} | {med_mb:.1f} | {med_mib:.1f} |"
    )
PY
}

main() {
  local cmd="${1:-help}"
  shift || true
  case "$cmd" in
    protocol) cmd_protocol "$@" ;;
    gen)      cmd_gen "$@" ;;
    env)      cmd_env "$@" ;;
    ceiling)  cmd_ceiling "$@" ;;
    watch)    cmd_watch "$@" ;;
    summary)  cmd_summary "$@" ;;
    help|-h|--help) usage ;;
    *)
      echo "Unknown command: $cmd" >&2
      usage
      exit 1
      ;;
  esac
}

main "$@"
