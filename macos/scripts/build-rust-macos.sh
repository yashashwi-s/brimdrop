#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MACOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MACOS_DIR/.." && pwd)"
CORE_DIST_DIR="$REPO_ROOT/core/dist/macos"
GENERATED_DIR="$MACOS_DIR/Brimdrop/Bridge/Generated"

FORCE_REBUILD=0
if [[ "${1:-}" == "--rebuild" ]]; then
    FORCE_REBUILD=1
fi

needs_build() {
    if [[ "$FORCE_REBUILD" -eq 1 ]]; then
        return 0
    fi
    if [[ ! -f "$CORE_DIST_DIR/libbrimdrop_ffi.a" ]] \
        || [[ ! -f "$CORE_DIST_DIR/brimdrop_ffi.swift" ]] \
        || [[ ! -f "$CORE_DIST_DIR/brimdrop_ffiFFI.h" ]] \
        || [[ ! -f "$CORE_DIST_DIR/module.modulemap" ]]; then
        return 0
    fi
    return 1
}

if needs_build; then
    echo "==> [Brimdrop macOS] Building Rust FFI static library via core/scripts/build-macos.sh..."
    "$REPO_ROOT/core/scripts/build-macos.sh"
else
    echo "==> [Brimdrop macOS] Using fresh prebuilt Rust artifacts from $CORE_DIST_DIR"
fi

mkdir -p "$GENERATED_DIR"

cp "$CORE_DIST_DIR/libbrimdrop_ffi.a" "$GENERATED_DIR/libbrimdrop_ffi.a"
cp "$CORE_DIST_DIR/brimdrop_ffi.swift" "$GENERATED_DIR/brimdrop_ffi.swift"
cp "$CORE_DIST_DIR/brimdrop_ffiFFI.h" "$GENERATED_DIR/brimdrop_ffiFFI.h"
cp "$CORE_DIST_DIR/module.modulemap" "$GENERATED_DIR/module.modulemap"

echo "==> [Brimdrop macOS] Synced Rust/iroh UniFFI artifacts into $GENERATED_DIR:"
ls -lh "$GENERATED_DIR"
