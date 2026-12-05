#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CORE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$CORE_DIR/.." && pwd)"
DIST_DIR="$CORE_DIR/dist/android"

# Resolve Android NDK 28+ toolchain
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    if [[ -d "$HOME/Library/Android/sdk/ndk/28.1.13356709" ]]; then
        ANDROID_NDK_HOME="$HOME/Library/Android/sdk/ndk/28.1.13356709"
    elif [[ -d "$HOME/Library/Android/sdk/ndk" ]]; then
        ANDROID_NDK_HOME="$(ls -d "$HOME/Library/Android/sdk/ndk"/* 2>/dev/null | sort -V | tail -n 1 || true)"
    fi
fi

if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "$ANDROID_NDK_HOME" ]]; then
    echo "ERROR: ANDROID_NDK_HOME not found. Install Android NDK r28+ and set ANDROID_NDK_HOME." >&2
    exit 1
fi

HOST_TAG="darwin-x86_64"
if [[ ! -d "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST_TAG" ]]; then
    HOST_TAG="darwin-arm64"
fi
TOOLCHAIN_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST_TAG/bin"

ARM64_CLANG="$TOOLCHAIN_BIN/aarch64-linux-android35-clang"
X86_64_CLANG="$TOOLCHAIN_BIN/x86_64-linux-android35-clang"
LLVM_AR="$TOOLCHAIN_BIN/llvm-ar"
LLVM_READOBJ="$TOOLCHAIN_BIN/llvm-readobj"
LLVM_STRIP="$TOOLCHAIN_BIN/llvm-strip"
LLVM_NM="$TOOLCHAIN_BIN/llvm-nm"

for tool in "$ARM64_CLANG" "$X86_64_CLANG" "$LLVM_AR"; do
    if [[ ! -x "$tool" ]]; then
        echo "ERROR: Required NDK binary missing or not executable: $tool" >&2
        exit 1
    fi
done

# Export cross-compilation env vars including 16 KB ELF page alignment for Android 15/16 Play compliance
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ARM64_CLANG"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$X86_64_CLANG"
export CC_aarch64_linux_android="$ARM64_CLANG"
export AR_aarch64_linux_android="$LLVM_AR"
export RANLIB_aarch64_linux_android="$TOOLCHAIN_BIN/llvm-ranlib"
export CC_x86_64_linux_android="$X86_64_CLANG"
export AR_x86_64_linux_android="$LLVM_AR"
export RANLIB_x86_64_linux_android="$TOOLCHAIN_BIN/llvm-ranlib"

PAGE_ALIGN_FLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${PAGE_ALIGN_FLAGS}"
export CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="${PAGE_ALIGN_FLAGS}"

cd "$CORE_DIR"

echo "==> [Android] Using NDK: $ANDROID_NDK_HOME"
echo "==> [Android] Building release libbrimdrop_ffi.so for aarch64-linux-android (arm64-v8a)..."
cargo build --release --target aarch64-linux-android -p brimdrop-ffi

echo "==> [Android] Building release libbrimdrop_ffi.so for x86_64-linux-android (x86_64)..."
cargo build --release --target x86_64-linux-android -p brimdrop-ffi

echo "==> [Android] Building host uniffi-bindgen..."
cargo build --release -p uniffi-bindgen

ARM64_SO="$CORE_DIR/target/aarch64-linux-android/release/libbrimdrop_ffi.so"
X86_64_SO="$CORE_DIR/target/x86_64-linux-android/release/libbrimdrop_ffi.so"
BINDGEN="$CORE_DIR/target/release/uniffi-bindgen"

rm -rf "$DIST_DIR"
mkdir -p "$DIST_DIR/jniLibs/arm64-v8a" "$DIST_DIR/jniLibs/x86_64" "$DIST_DIR/kotlin"

cp "$ARM64_SO" "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so"
cp "$X86_64_SO" "$DIST_DIR/jniLibs/x86_64/libbrimdrop_ffi.so"

echo "==> [Android] Generating Kotlin bindings via uniffi-bindgen..."
"$BINDGEN" generate \
    --library "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so" \
    --language kotlin \
    --out-dir "$DIST_DIR/kotlin"

# Strip unneeded local symbols from copied Android .so files AFTER uniffi-bindgen metadata extraction
# so exported `uniffi_brimdrop_ffi_*` / `ffi_brimdrop_ffi_*` dynamic symbols remain intact while cutting APK size.
if [[ -x "$LLVM_STRIP" ]]; then
    echo "==> [Android] Stripping unneeded local symbols with llvm-strip..."
    "$LLVM_STRIP" --strip-unneeded "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so"
    "$LLVM_STRIP" --strip-unneeded "$DIST_DIR/jniLibs/x86_64/libbrimdrop_ffi.so"
fi

# Verify exported UniFFI symbols survived stripping
if [[ -x "$LLVM_NM" ]]; then
    for so in "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so" "$DIST_DIR/jniLibs/x86_64/libbrimdrop_ffi.so"; do
        SYM_COUNT="$("$LLVM_NM" -D --defined-only "$so" | grep -c 'uniffi_brimdrop_ffi_' || true)"
        if [[ "$SYM_COUNT" -lt 10 ]]; then
            echo "ERROR: Expected exported uniffi_brimdrop_ffi_* symbols in $so, found $SYM_COUNT" >&2
            exit 1
        fi
        echo "  -> Verified $SYM_COUNT exported UniFFI dynamic symbols in $so"
    done
fi

# Verify 16 KB (0x4000) ELF PT_LOAD alignment on both shared objects
if [[ -x "$LLVM_READOBJ" ]]; then
    echo "==> [Android] Verifying 16 KB (0x4000) ELF PT_LOAD alignment..."
    for so in "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so" "$DIST_DIR/jniLibs/x86_64/libbrimdrop_ffi.so"; do
        echo "  -> Checking $so"
        "$LLVM_READOBJ" --program-headers "$so" | awk '/Type: PT_LOAD/{f=1} f && /Alignment:/{print "     " $0; f=0}'
    done
fi

# Optional sync into Android app workspace when explicitly requested (`BRIMDROP_SYNC_APPS=1`).
# App-level `android/scripts/sync-rust-android.sh` performs its own sync (including Kotlin 2.x override normalization).
ANDROID_MAIN="$REPO_ROOT/android/app/src/main"
if [[ "${BRIMDROP_SYNC_APPS:-0}" == "1" && -d "$ANDROID_MAIN" ]]; then
    echo "==> [Android] Syncing jniLibs and Kotlin bindings into $ANDROID_MAIN..."
    mkdir -p "$ANDROID_MAIN/jniLibs/arm64-v8a" "$ANDROID_MAIN/jniLibs/x86_64" "$ANDROID_MAIN/java"
    cp "$DIST_DIR/jniLibs/arm64-v8a/libbrimdrop_ffi.so" "$ANDROID_MAIN/jniLibs/arm64-v8a/libbrimdrop_ffi.so"
    cp "$DIST_DIR/jniLibs/x86_64/libbrimdrop_ffi.so" "$ANDROID_MAIN/jniLibs/x86_64/libbrimdrop_ffi.so"
    cp -R "$DIST_DIR/kotlin/uniffi" "$ANDROID_MAIN/java/"
fi

echo "==> [Android] Build complete. Artifacts in $DIST_DIR:"
ls -lh "$DIST_DIR/jniLibs/arm64-v8a" "$DIST_DIR/jniLibs/x86_64"
find "$DIST_DIR/kotlin" -type f -maxdepth 4
