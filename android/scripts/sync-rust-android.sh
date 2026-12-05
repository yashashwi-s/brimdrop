#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$ANDROID_DIR/.." && pwd)"
CORE_DIST="$REPO_ROOT/core/dist/android"
TARGET_MAIN="$ANDROID_DIR/app/src/main"

ARM64_SO="$CORE_DIST/jniLibs/arm64-v8a/libbrimdrop_ffi.so"
X86_64_SO="$CORE_DIST/jniLibs/x86_64/libbrimdrop_ffi.so"
UNIFFI_KT="$CORE_DIST/kotlin/uniffi/brimdrop_ffi/brimdrop_ffi.kt"

if [[ ! -f "$ARM64_SO" || ! -f "$X86_64_SO" || ! -f "$UNIFFI_KT" ]]; then
    echo "==> [sync-rust-android] Prebuilt Rust Android artifacts missing; invoking core/scripts/build-android.sh..."
    if [[ ! -x "$REPO_ROOT/core/scripts/build-android.sh" ]]; then
        echo "ERROR: $REPO_ROOT/core/scripts/build-android.sh not found or not executable." >&2
        exit 1
    fi
    "$REPO_ROOT/core/scripts/build-android.sh"
fi

for required in "$ARM64_SO" "$X86_64_SO" "$UNIFFI_KT"; do
    if [[ ! -f "$required" ]]; then
        echo "ERROR: Expected Rust artifact still missing after build: $required" >&2
        exit 1
    fi
done

echo "==> [sync-rust-android] Copying JNI shared libraries to $TARGET_MAIN/jniLibs/..."
mkdir -p "$TARGET_MAIN/jniLibs/arm64-v8a" "$TARGET_MAIN/jniLibs/x86_64"
cp -f "$ARM64_SO" "$TARGET_MAIN/jniLibs/arm64-v8a/libbrimdrop_ffi.so"
cp -f "$X86_64_SO" "$TARGET_MAIN/jniLibs/x86_64/libbrimdrop_ffi.so"

echo "==> [sync-rust-android] Copying UniFFI Kotlin bindings to $TARGET_MAIN/java/uniffi/..."
rm -rf "$TARGET_MAIN/java/uniffi"
mkdir -p "$TARGET_MAIN/java/uniffi"
cp -R "$CORE_DIST/kotlin/uniffi/." "$TARGET_MAIN/java/uniffi/"

# UniFFI 0.33.0 Kotlin codegen emits both `val message: kotlin.String` and `override val message`
# on Throwable subclasses when a Rust uniffi::Error variant names its field `message`.
# Normalize the synced Kotlin copy to `override val message: kotlin.String` (ABI/checksum untouched).
SYNCED_KT="$TARGET_MAIN/java/uniffi/brimdrop_ffi/brimdrop_ffi.kt"
python3 - "$SYNCED_KT" <<'PY'
import re, sys
path = sys.argv[1]
with open(path, "r", encoding="utf-8") as f:
    src = f.read()
pattern = re.compile(
    r'val `message`: kotlin\.String\s*\)\s*:\s*FfiException\(\)\s*\{\s*override val message\s+get\(\)\s*=\s*"message=\$\{\s*`message`\s*\}"\s*\}',
    re.MULTILINE,
)
patched, count = pattern.subn('override val `message`: kotlin.String\n    ) : FfiException()', src)
if count > 0:
    with open(path, "w", encoding="utf-8") as f:
        f.write(patched)
    print(f"==> [sync-rust-android] Normalized {count} FfiException message override(s) for Kotlin 2.x")
PY

echo "==> [sync-rust-android] Synced successfully:"
ls -lh "$TARGET_MAIN/jniLibs/arm64-v8a/libbrimdrop_ffi.so" \
       "$TARGET_MAIN/jniLibs/x86_64/libbrimdrop_ffi.so" \
       "$TARGET_MAIN/java/uniffi/brimdrop_ffi/brimdrop_ffi.kt"
