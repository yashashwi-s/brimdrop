#!/usr/bin/env bash
# =============================================================================
# Brimdrop Unified End-to-End Verification Suite
# =============================================================================
# Runs all 7 local verification gates from repository root:
#   1. Landing page & waitlist Node verification
#   2. Rust core workspace clippy (-D warnings) + unit tests (brimdrop-core + brimdrop-ffi)
#   3. Real iroh v1.6.0 QUIC spike & HoL benchmarks (brimdrop-bench)
#   4. Native macOS App Sandbox release archive validation + XCTest suite
#   5. Native Android Rust sync, release unit tests, R8 APK, 16 KB align & perms
#   6. Relay TOML/YAML config validation + OEM overnight ADB harness dry-run
#   7. Trademark, anti-slop, path hygiene & bespoke brand asset audit
# =============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

TMP_LOG_DIR="$(mktemp -d "${TMPDIR:-/tmp}/brimdrop-verify-all.XXXXXX")"
cleanup() {
    rm -rf "$TMP_LOG_DIR"
}
trap cleanup EXIT

STEP_NUMS=()
STEP_NAMES=()
STEP_STATUSES=()
STEP_DURATIONS=()
STEP_DETAILS=()
FAILED_COUNT=0
SUITE_START_TS="$(date +%s)"

banner() {
    echo ""
    echo "================================================================================"
    echo "  $1"
    echo "================================================================================"
}

# -----------------------------------------------------------------------------
# Step 1: Landing page verification
# -----------------------------------------------------------------------------
step_1_landing() {
    node "$REPO_ROOT/landing/verify.mjs"
}

# -----------------------------------------------------------------------------
# Step 2: Rust workspace clippy (-D warnings) + unit tests
# -----------------------------------------------------------------------------
step_2_rust_tests() {
    echo "--> [2a] Running cargo clippy --workspace --all-targets -- -D warnings..."
    (cd "$REPO_ROOT/core" && cargo clippy --workspace --all-targets -- -D warnings)
    echo "PASS: cargo clippy exited with 0 warnings."

    echo ""
    echo "--> [2b] Running cargo test --workspace..."
    (cd "$REPO_ROOT/core" && cargo test --workspace)
}

# -----------------------------------------------------------------------------
# Step 3: Real iroh spike benchmarks
# -----------------------------------------------------------------------------
step_3_iroh_bench() {
    (cd "$REPO_ROOT/core" && cargo run --release -p brimdrop-bench)
}

# -----------------------------------------------------------------------------
# Step 4: Native macOS App Sandbox archive validation + XCTest suite
# -----------------------------------------------------------------------------
step_4_macos() {
    echo "--> [4a] Validating macOS App Sandbox Release .xcarchive..."
    DEVELOPER_DIR="$DEVELOPER_DIR" "$REPO_ROOT/macos/scripts/validate-sandbox-archive.sh"

    local mac_bin="$REPO_ROOT/macos/build/Brimdrop.xcarchive/Products/Applications/Brimdrop.app/Contents/MacOS/Brimdrop"
    if [[ -f "$mac_bin" ]]; then
        echo "MACOS_ARCHIVE_BINARY_BYTES=$(stat -f "%z" "$mac_bin")"
        ls -lh "$mac_bin"
    fi

    echo ""
    echo "--> [4b] Running macOS XCTest suite (arm64)..."
    DEVELOPER_DIR="$DEVELOPER_DIR" xcodebuild test \
        -project "$REPO_ROOT/macos/Brimdrop.xcodeproj" \
        -scheme Brimdrop \
        -destination 'platform=macOS,arch=arm64' \
        -derivedDataPath "$REPO_ROOT/macos/DerivedData" \
        CODE_SIGN_IDENTITY="-" \
        CODE_SIGNING_REQUIRED=NO \
        CODE_SIGNING_ALLOWED=YES
}

# -----------------------------------------------------------------------------
# Step 5: Native Android release unit tests + R8 APK + 16 KB align + perms
# -----------------------------------------------------------------------------
step_5_android() {
    echo "--> [5a] Syncing Rust Android JNI libs and UniFFI Kotlin bindings..."
    "$REPO_ROOT/android/scripts/sync-rust-android.sh"

    echo ""
    echo "--> [5b] Running Gradle testReleaseUnitTest & assembleRelease..."
    ANDROID_HOME="$ANDROID_HOME" "$REPO_ROOT/android/gradlew" -p "$REPO_ROOT/android" \
        testReleaseUnitTest assembleRelease

    local apk_path="$REPO_ROOT/android/app/build/outputs/apk/release/app-release-unsigned.apk"
    if [[ ! -f "$apk_path" ]]; then
        echo "ERROR: Expected release APK not found at $apk_path" >&2
        return 1
    fi
    echo "ANDROID_RELEASE_APK_BYTES=$(stat -f "%z" "$apk_path")"
    ls -lh "$apk_path"

    local build_tools_dir=""
    if [[ -d "$ANDROID_HOME/build-tools" ]]; then
        build_tools_dir="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
    fi
    if [[ -z "$build_tools_dir" || ! -x "$build_tools_dir/zipalign" || ! -x "$build_tools_dir/aapt2" ]]; then
        echo "ERROR: Could not locate zipalign and aapt2 under $ANDROID_HOME/build-tools/" >&2
        return 1
    fi
    echo ""
    echo "--> [5c] Verifying 16 KB page alignment with $build_tools_dir/zipalign..."
    local zipalign_out
    zipalign_out="$("$build_tools_dir/zipalign" -c -P 16 -v 4 "$apk_path")"
    printf '%s\n' "$zipalign_out" | grep -E 'lib/.*\.so|Verification'
    if ! printf '%s\n' "$zipalign_out" | grep -q 'lib/arm64-v8a/libbrimdrop_ffi.so (OK'; then
        echo "ERROR: arm64-v8a libbrimdrop_ffi.so missing or not 16 KB aligned in APK" >&2
        return 1
    fi
    if ! printf '%s\n' "$zipalign_out" | grep -q 'lib/x86_64/libbrimdrop_ffi.so (OK'; then
        echo "ERROR: x86_64 libbrimdrop_ffi.so missing or not 16 KB aligned in APK" >&2
        return 1
    fi

    echo ""
    echo "--> [5d] Auditing APK permissions with $build_tools_dir/aapt2..."
    local perms_out
    perms_out="$("$build_tools_dir/aapt2" dump permissions "$apk_path")"
    printf '%s\n' "$perms_out"
    for forbidden in READ_SMS RECEIVE_SMS RECEIVE_SENSITIVE_NOTIFICATIONS; do
        if printf '%s\n' "$perms_out" | grep -q "$forbidden"; then
            echo "ERROR: Forbidden Android permission found in APK: $forbidden" >&2
            return 1
        fi
    done
    echo "PASS: Zero READ_SMS / RECEIVE_SMS / RECEIVE_SENSITIVE_NOTIFICATIONS permissions in release APK."

    echo ""
    echo "--> [5e] Summarizing JUnit release unit test XML reports..."
    python3 - "$REPO_ROOT/android/app/build/test-results/testReleaseUnitTest" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET
report_dir = sys.argv[1]
files = sorted(glob.glob(os.path.join(report_dir, "TEST-*.xml")))
if not files:
    print(f"ERROR: No JUnit XML reports found in {report_dir}", file=sys.stderr)
    sys.exit(1)
total = failures = errors = skipped = 0
for f in files:
    root = ET.parse(f).getroot()
    t = int(root.attrib.get("tests", 0))
    fl = int(root.attrib.get("failures", 0))
    er = int(root.attrib.get("errors", 0))
    sk = int(root.attrib.get("skipped", 0))
    total += t; failures += fl; errors += er; skipped += sk
    print(f"  - {root.attrib.get('name', os.path.basename(f))}: tests={t} failures={fl} errors={er} skipped={sk}")
print(f"ANDROID_UNIT_TESTS_TOTAL={total} FAILURES={failures} ERRORS={errors} SKIPPED={skipped}")
if total == 0 or failures > 0 or errors > 0:
    sys.exit(1)
PY
}

# -----------------------------------------------------------------------------
# Step 6: Relay config & ADB harness validation
# -----------------------------------------------------------------------------
step_6_relay_and_harness() {
    echo "--> [6a] Checking bash syntax of scripts/oem-overnight-harness.sh..."
    /bin/bash -n "$REPO_ROOT/scripts/oem-overnight-harness.sh"
    echo "PASS: bash -n scripts/oem-overnight-harness.sh"

    echo ""
    echo "--> [6b] Running scripts/oem-overnight-harness.sh --dry-run..."
    "$REPO_ROOT/scripts/oem-overnight-harness.sh" --dry-run

    echo ""
    echo "--> [6c] Validating relay TOML configs via Python tomllib..."
    python3 - "$REPO_ROOT/relay" <<'PY'
import os, sys, tomllib

relay_dir = sys.argv[1]
checks = [
    ("relay.toml", ["http_bind_addr", "min_protocol_version", "relay_urls", "tls", "limits"]),
    ("relay-proxy.toml", ["http_bind_addr", "min_protocol_version", "relay_urls", "limits"]),
    ("fly.toml", ["app", "primary_region", "http_service"]),
]
for filename, required_keys in checks:
    path = os.path.join(relay_dir, filename)
    with open(path, "rb") as f:
        data = tomllib.load(f)
    missing = [k for k in required_keys if k not in data]
    if missing:
        print(f"ERROR: {filename} missing required keys: {missing}", file=sys.stderr)
        sys.exit(1)
    if filename.startswith("relay") and data.get("min_protocol_version") != "iroh-relay-v3":
        print(f"ERROR: {filename} expected min_protocol_version=iroh-relay-v3", file=sys.stderr)
        sys.exit(1)
    print(f"PASS: {filename} parsed cleanly via tomllib ({len(data)} top-level keys)")
PY

    echo ""
    echo "--> [6d] Validating relay/docker-compose.yml YAML..."
    if command -v ruby >/dev/null 2>&1; then
        ruby -ryaml -e '
            data = YAML.safe_load(File.read(ARGV[0]))
            abort("ERROR: docker-compose.yml did not parse to a mapping") unless data.is_a?(Hash)
            services = data["services"]
            abort("ERROR: docker-compose.yml missing services mapping") unless services.is_a?(Hash) && !services.empty?
            puts "PASS: docker-compose.yml parsed cleanly via Ruby Psych YAML (services: #{services.keys.join(", ")})"
        ' "$REPO_ROOT/relay/docker-compose.yml"
    else
        python3 - "$REPO_ROOT/relay/docker-compose.yml" <<'PY'
import sys, yaml
with open(sys.argv[1], "r", encoding="utf-8") as f:
    data = yaml.safe_load(f)
assert isinstance(data, dict) and isinstance(data.get("services"), dict) and data["services"]
print(f"PASS: docker-compose.yml parsed cleanly via PyYAML (services: {', '.join(data['services'].keys())})")
PY
    fi
}

# -----------------------------------------------------------------------------
# Step 7: Trademark, anti-slop, path hygiene & bespoke brand asset audit
# -----------------------------------------------------------------------------
step_7_trademark_hygiene() {
    echo "--> [7a] Scanning macOS app, Android app, and Landing UI for forbidden terms (wayspan / pairspan / andmac / t3code / T3 Code / cloudflared)..."
    local hits=""
    set +e
    hits="$(grep -rnI -iE 'wayspan|pairspan|andmac|t3code|t3 code|cloudflared' \
        --exclude-dir=jniLibs \
        --exclude-dir=build \
        --exclude-dir=DerivedData \
        --exclude='*.a' \
        --exclude='*.so' \
        "$REPO_ROOT/macos/Brimdrop" \
        "$REPO_ROOT/macos/project.yml" \
        "$REPO_ROOT/android/app/src/main" \
        "$REPO_ROOT/android/app/build.gradle.kts" \
        "$REPO_ROOT/landing/index.html" \
        "$REPO_ROOT/landing/styles.css" \
        "$REPO_ROOT/landing/app.js" 2>/dev/null)"
    local grep_rc=$?
    set -e

    if [[ $grep_rc -eq 0 && -n "$hits" ]]; then
        echo "ERROR: Forbidden legacy, trademark, or helper-binary references detected:" >&2
        printf '%s\n' "$hits" >&2
        return 1
    fi
    echo "PASS: Zero wayspan / pairspan / andmac / t3code / T3 Code / cloudflared references in macos/Brimdrop/, android/app/src/main/, project configs, or landing/ UI."

    echo "--> [7b] Confirming clean Brimdrop bundle & application identifiers..."
    grep -q 'PRODUCT_BUNDLE_IDENTIFIER: com.brimdrop.app' "$REPO_ROOT/macos/project.yml"
    grep -q 'applicationId = "com.brimdrop.android"' "$REPO_ROOT/android/app/build.gradle.kts"
    echo "PASS: Bundle/package IDs verified (com.brimdrop.app, com.brimdrop.android)."

    echo "--> [7c] Auditing macOS & Android UI for zero purple/magenta AI slop..."
    local purple_hits=""
    set +e
    purple_hits="$(grep -rnI -iE 'purple|magenta|#7c3aed|#8b5cf6|#a855f7|#9333ea|#6d28d9|0xff7c3aed|0xff8b5cf6|0xffa855f7|0xff6650a4|0xffd0bcff' \
        --exclude-dir=Generated \
        "$REPO_ROOT/macos/Brimdrop" \
        "$REPO_ROOT/android/app/src/main/java/com/brimdrop/android/ui" 2>/dev/null)"
    local purple_rc=$?
    set -e
    if [[ $purple_rc -eq 0 && -n "$purple_hits" ]]; then
        echo "ERROR: Disallowed purple/magenta UI styling detected:" >&2
        printf '%s\n' "$purple_hits" >&2
        return 1
    fi
    echo "PASS: Zero purple/magenta UI slop in macOS & Android UI."

    echo "--> [7d] Auditing landing/styles.css for zero 'transition: all'..."
    local trans_hits=""
    set +e
    trans_hits="$(grep -rnI -iE 'transition[[:space:]]*:[[:space:]]*all\b' "$REPO_ROOT/landing/styles.css" 2>/dev/null)"
    local trans_rc=$?
    set -e
    if [[ $trans_rc -eq 0 && -n "$trans_hits" ]]; then
        echo "ERROR: Disallowed 'transition: all' found in landing/styles.css:" >&2
        printf '%s\n' "$trans_hits" >&2
        return 1
    fi
    echo "PASS: Zero 'transition: all' rules in landing/styles.css."

    echo "--> [7e] Auditing tracked repo files for zero hardcoded local home paths..."
    local local_home_user
    local_home_user="$(printf '%s%s' 'yashashwi' 'singhania')"
    local home_hits=""
    set +e
    home_hits="$(grep -rnI -E "(${local_home_user}|/Users/[A-Za-z0-9._-]+/)" \
        --exclude-dir=.git \
        --exclude-dir=target \
        --exclude-dir=build \
        --exclude-dir=DerivedData \
        --exclude-dir=.gradle \
        --exclude-dir=jniLibs \
        --exclude-dir=dist \
        --exclude-dir=Generated \
        "$REPO_ROOT/core" \
        "$REPO_ROOT/macos/Brimdrop" \
        "$REPO_ROOT/android/app/src" \
        "$REPO_ROOT/landing" \
        "$REPO_ROOT/docs" \
        "$REPO_ROOT/relay" \
        "$REPO_ROOT/scripts" \
        "$REPO_ROOT/README.md" 2>/dev/null)"
    local home_rc=$?
    set -e
    if [[ $home_rc -eq 0 && -n "$home_hits" ]]; then
        echo "ERROR: Hardcoded local home path detected in tracked repo files:" >&2
        printf '%s\n' "$home_hits" >&2
        return 1
    fi
    echo "PASS: Zero hardcoded local home paths across tracked repo files."

    echo "--> [7f] Verifying bespoke Brimdrop brand assets exist and are non-empty..."
    local asset_rel
    for asset_rel in \
        "assets/brimdrop-icon-1024.png" \
        "assets/brimdrop-mark.svg" \
        "macos/Brimdrop/Resources/Assets.xcassets/AppIcon.appiconset/icon_512x512@2x.png" \
        "android/app/src/main/res/drawable/ic_launcher_monochrome.xml" \
        "landing/assets/brimdrop-icon-512.png"; do
        if [[ ! -s "$REPO_ROOT/$asset_rel" ]]; then
            echo "ERROR: Missing or empty bespoke brand asset: $asset_rel" >&2
            return 1
        fi
    done
    echo "PASS: All 5 bespoke Brimdrop brand assets verified present and non-empty."
}

# -----------------------------------------------------------------------------
# Detail extractor for crisp summary table
# -----------------------------------------------------------------------------
extract_detail() {
    local step_num="$1"
    local log_file="$2"
    local status="$3"

    if [[ "$status" != "PASS" ]]; then
        echo "Failed (inspect output above)"
        return
    fi

    case "$step_num" in
        1)
            grep -E '^Summary:' "$log_file" | tail -n 1 | sed 's/^Summary:[[:space:]]*//' || echo "Passed"
            ;;
        2)
            python3 - "$log_file" <<'PY'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
passed = sum(int(m.group(1)) for m in re.finditer(r'test result: ok\. (\d+) passed;', txt))
failed = sum(int(m.group(1)) for m in re.finditer(r'test result: .*?(\d+) failed;', txt))
print(f"0 clippy warnings; {passed} passed, {failed} failed")
PY
            ;;
        3)
            python3 - "$log_file" <<'PY'
import json, re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
m = re.search(r'(\{\s*"protocol_alpn".*"all_gates_passed":\s*(?:true|false)\s*\})', txt, re.S)
if not m:
    print("All benchmark gates passed")
else:
    d = json.loads(m.group(1))
    print(
        f"Direct {d['direct_throughput']['throughput_mbps']:.1f} | "
        f"1GiB {d['one_gib_resumable']['effective_mbps']:.1f} | "
        f"200ph {d['photo_batch_200']['throughput_mbps']:.1f} MB/s | "
        f"p50 {d['reconnect_stress_20']['p50_ms']}ms"
    )
PY
            ;;
        4)
            python3 - "$log_file" <<'PY'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
m = re.findall(r"Executed (\d+) tests?, with (\d+) failures?", txt)
bm = re.search(r"MACOS_ARCHIVE_BINARY_BYTES=(\d+)", txt)
sz = f" ({int(bm.group(1)) / (1024*1024):.1f} MiB)" if bm else ""
if m:
    # Last line matching BrimdropTests.xctest summary
    t, f = m[-1]
    print(f"Sandbox .xcarchive{sz} OK; {t} XCTests, {f} failures")
else:
    print(f"Sandbox .xcarchive{sz} OK; XCTests passed")
PY
            ;;
        5)
            python3 - "$log_file" <<'PY'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
m = re.search(r'ANDROID_UNIT_TESTS_TOTAL=(\d+) FAILURES=(\d+) ERRORS=(\d+)', txt)
am = re.search(r'ANDROID_RELEASE_APK_BYTES=(\d+)', txt)
sz = f" ({int(am.group(1)) / (1024*1024):.1f} MiB)" if am else ""
if m:
    print(f"{m.group(1)}/{m.group(1)} tests; R8 APK{sz} 16KB OK; perms clean")
else:
    print(f"Unit tests + R8 APK{sz} 16KB + perms OK")
PY
            ;;
        6)
            echo "Harness dry-run OK; 3 TOML + 1 YAML valid"
            ;;
        7)
            echo "0 forbidden/slop/home refs; 5 brand assets OK"
            ;;
        *)
            echo "Passed"
            ;;
    esac
}

run_step() {
    local num="$1"
    local name="$2"
    local fn="$3"
    local log_file="$TMP_LOG_DIR/step_${num}.log"

    banner "Step ${num}/7: ${name}"
    local start_ts
    start_ts="$(date +%s)"

    set +e
    (
        set -euo pipefail
        "$fn"
    ) 2>&1 | tee "$log_file"
    local rc="${PIPESTATUS[0]}"
    set -e

    local end_ts
    end_ts="$(date +%s)"
    local elapsed=$(( end_ts - start_ts ))

    local status="PASS"
    if [[ $rc -ne 0 ]]; then
        status="FAIL"
        FAILED_COUNT=$(( FAILED_COUNT + 1 ))
    fi

    local detail
    detail="$(extract_detail "$num" "$log_file" "$status")"

    STEP_NUMS+=("$num")
    STEP_NAMES+=("$name")
    STEP_STATUSES+=("$status")
    STEP_DURATIONS+=("${elapsed}s")
    STEP_DETAILS+=("$detail")
}

echo "Brimdrop Unified Verification Suite"
echo "Repository: $REPO_ROOT"
echo "Timestamp:  $(date -u '+%Y-%m-%dT%H:%M:%SZ')"

run_step 1 "Landing Page Verification"                 step_1_landing
run_step 2 "Rust Clippy (-D warnings) & Unit Tests"    step_2_rust_tests
run_step 3 "Real iroh QUIC Spike Benchmarks"           step_3_iroh_bench
run_step 4 "macOS Sandbox Archive & XCTest Suite"      step_4_macos
run_step 5 "Android Release Tests, R8 APK & 16KB/Perms" step_5_android
run_step 6 "Relay Configs & OEM ADB Harness Dry-Run"   step_6_relay_and_harness
run_step 7 "Hygiene, Anti-Slop & Brand Asset Audit"    step_7_trademark_hygiene

SUITE_END_TS="$(date +%s)"
TOTAL_ELAPSED=$(( SUITE_END_TS - SUITE_START_TS ))

echo ""
echo "================================================================================"
echo "  BRIMDROP VERIFICATION SUMMARY (Total elapsed: ${TOTAL_ELAPSED}s)"
echo "================================================================================"
printf "| %-4s | %-44s | %-6s | %-6s | %-58s |\n" "Step" "Verification Gate" "Status" "Time" "Key Result"
printf "|-%-4s-|-%-44s-|-%-6s-|-%-6s-|-%-58s-|\n" "----" "--------------------------------------------" "------" "------" "----------------------------------------------------------"

idx=0
total_steps="${#STEP_NUMS[@]}"
while [[ $idx -lt $total_steps ]]; do
    printf "| %-4s | %-44s | %-6s | %-6s | %-58s |\n" \
        "${STEP_NUMS[$idx]}" \
        "${STEP_NAMES[$idx]}" \
        "${STEP_STATUSES[$idx]}" \
        "${STEP_DURATIONS[$idx]}" \
        "${STEP_DETAILS[$idx]}"
    idx=$(( idx + 1 ))
done
echo "================================================================================"

if [[ $FAILED_COUNT -gt 0 ]]; then
    echo "OVERALL RESULT: FAIL (${FAILED_COUNT}/${total_steps} steps failed)" >&2
    exit 1
fi

echo "OVERALL RESULT: PASS (${total_steps}/${total_steps} verification steps passed in ${TOTAL_ELAPSED}s)"
