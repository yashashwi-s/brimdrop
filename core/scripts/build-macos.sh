#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CORE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$CORE_DIR/.." && pwd)"
DIST_DIR="$CORE_DIR/dist/macos"

TARGET="aarch64-apple-darwin"

echo "==> [macOS] Building release libwayspan_ffi for ${TARGET}..."
cd "$CORE_DIR"
cargo build --release --target "$TARGET" -p wayspan-ffi

echo "==> [macOS] Building uniffi-bindgen..."
cargo build --release -p uniffi-bindgen

LIB_A="$CORE_DIR/target/${TARGET}/release/libwayspan_ffi.a"
LIB_DYLIB="$CORE_DIR/target/${TARGET}/release/libwayspan_ffi.dylib"
BINDGEN="$CORE_DIR/target/release/uniffi-bindgen"

if [[ ! -f "$LIB_A" ]]; then
    echo "ERROR: Missing static library at $LIB_A" >&2
    exit 1
fi
if [[ ! -f "$LIB_DYLIB" ]]; then
    echo "ERROR: Missing dylib for metadata inspection at $LIB_DYLIB" >&2
    exit 1
fi

rm -rf "$DIST_DIR"
mkdir -p "$DIST_DIR/generated"

echo "==> [macOS] Generating Swift bindings via uniffi-bindgen..."
"$BINDGEN" generate \
    --library "$LIB_DYLIB" \
    --language swift \
    --out-dir "$DIST_DIR/generated"

cp "$LIB_A" "$DIST_DIR/libwayspan_ffi.a"
cp "$LIB_DYLIB" "$DIST_DIR/libwayspan_ffi.dylib"

# Normalize modulemap filename so both Xcode and SwiftPM find module.modulemap directly
if [[ -f "$DIST_DIR/generated/wayspan_ffiFFI.modulemap" ]]; then
    cp "$DIST_DIR/generated/wayspan_ffiFFI.modulemap" "$DIST_DIR/generated/module.modulemap"
fi

# Flatten convenience copies at top of dist/macos/
cp "$DIST_DIR/generated/"* "$DIST_DIR/"

# Sync into macOS app workspace automatically when present (Wave 2)
MACOS_BRIDGE_DIR="$REPO_ROOT/macos/Wayspan/Bridge"
if [[ -d "$MACOS_BRIDGE_DIR" ]]; then
    echo "==> [macOS] Syncing generated bindings and static library into $MACOS_BRIDGE_DIR/Generated..."
    mkdir -p "$MACOS_BRIDGE_DIR/Generated"
    cp "$DIST_DIR/libwayspan_ffi.a" "$MACOS_BRIDGE_DIR/Generated/libwayspan_ffi.a"
    cp "$DIST_DIR/generated/"* "$MACOS_BRIDGE_DIR/Generated/"
fi

echo "==> [macOS] Build complete. Artifacts in $DIST_DIR:"
ls -lh "$DIST_DIR"
