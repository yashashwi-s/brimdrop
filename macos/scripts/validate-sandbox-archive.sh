#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MACOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ARCHIVE_PATH="$MACOS_DIR/build/Brimdrop.xcarchive"
APP_PATH="$ARCHIVE_PATH/Products/Applications/Brimdrop.app"
BINARY_PATH="$APP_PATH/Contents/MacOS/Brimdrop"

export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
XCODEGEN_BIN="${XCODEGEN_BIN:-$(command -v xcodegen || echo /opt/homebrew/bin/xcodegen)}"

echo "==> [1/7] Syncing Rust/iroh UniFFI static library & Swift bindings..."
"$SCRIPT_DIR/build-rust-macos.sh"

echo "==> [2/7] Generating Xcode project via XcodeGen..."
if [[ ! -x "$XCODEGEN_BIN" ]]; then
    echo "ERROR: xcodegen not found at $XCODEGEN_BIN" >&2
    exit 1
fi
(cd "$MACOS_DIR" && "$XCODEGEN_BIN" generate)

echo "==> [3/7] Building Release .xcarchive (arm64, App Sandbox entitlements embedded)..."
rm -rf "$ARCHIVE_PATH"
mkdir -p "$MACOS_DIR/build"
xcodebuild \
    -project "$MACOS_DIR/Brimdrop.xcodeproj" \
    -scheme Brimdrop \
    -configuration Release \
    -destination 'platform=macOS,arch=arm64' \
    -archivePath "$ARCHIVE_PATH" \
    ARCHS=arm64 \
    ONLY_ACTIVE_ARCH=NO \
    CODE_SIGN_IDENTITY="-" \
    CODE_SIGNING_REQUIRED=NO \
    CODE_SIGNING_ALLOWED=YES \
    archive

if [[ ! -d "$APP_PATH" || ! -x "$BINARY_PATH" ]]; then
    echo "ERROR: Missing archived app bundle at $APP_PATH" >&2
    exit 1
fi

echo "==> [4/7] Verifying code signature (deep + strict)..."
codesign --verify --deep --strict --verbose=2 "$APP_PATH"
codesign -dv --verbose=4 "$APP_PATH" 2>&1 | head -n 20

echo "==> [5/7] Verifying embedded App Sandbox entitlements..."
ENTITLEMENTS_XML="$(codesign -d --entitlements :- "$APP_PATH" 2>/dev/null)"
echo "$ENTITLEMENTS_XML"

require_entitlement_true() {
    local key="$1"
    if ! printf '%s\n' "$ENTITLEMENTS_XML" | grep -A1 "<key>${key}</key>" | grep -q "<true/>"; then
        echo "ERROR: Missing or non-true entitlement: $key" >&2
        exit 1
    fi
}

require_entitlement_true "com.apple.security.app-sandbox"
require_entitlement_true "com.apple.security.network.client"
require_entitlement_true "com.apple.security.network.server"
require_entitlement_true "com.apple.security.files.user-selected.read-write"

for forbidden in "temporary-exception" "disable-library-validation" "allow-unsigned-executable-memory"; do
    if printf '%s\n' "$ENTITLEMENTS_XML" | grep -q "$forbidden"; then
        echo "ERROR: Forbidden entitlement found: $forbidden" >&2
        exit 1
    fi
done
echo "PASS: Embedded entitlements match minimal Mac App Store App Sandbox set."

echo "==> [6/7] Auditing private symbols, linked dylibs, and helper binaries..."
PRIVATE_SYMS="$(nm -u "$BINARY_PATH" 2>/dev/null | grep -E '(^|_)sendmsg_x|(^|_)recvmsg_x' || true)"
if [[ -n "$PRIVATE_SYMS" ]]; then
    echo "ERROR: Private Apple networking symbols detected in $BINARY_PATH:" >&2
    echo "$PRIVATE_SYMS" >&2
    exit 1
fi
echo "PASS: Zero sendmsg_x / recvmsg_x private symbols in Brimdrop binary."

OTOOL_OUT="$(otool -L "$BINARY_PATH")"
echo "$OTOOL_OUT"
if printf '%s\n' "$OTOOL_OUT" | grep -qE '/System/Library/PrivateFrameworks|/opt/homebrew|/usr/local/Cellar'; then
    echo "ERROR: Disallowed private or non-system dynamic library linked!" >&2
    exit 1
fi
echo "PASS: Only public Apple system libraries dynamically linked."

EXECUTABLES="$(find "$APP_PATH/Contents" -type f -perm +111)"
echo "Executables in bundle:"
echo "$EXECUTABLES"
if [[ "$EXECUTABLES" != "$BINARY_PATH" ]]; then
    echo "ERROR: Unexpected helper/executable binaries found inside app bundle!" >&2
    exit 1
fi
if find "$APP_PATH" -iname '*cloudflared*' | grep -q .; then
    echo "ERROR: Forbidden cloudflared artifact found inside app bundle!" >&2
    exit 1
fi
echo "PASS: Zero cloudflared or unexpected helper binaries inside Brimdrop.app."

echo "==> [7/7] Validating Info.plist metadata & embedded AppIcon..."
plutil -lint "$APP_PATH/Contents/Info.plist"
defaults read "$APP_PATH/Contents/Info.plist" LSApplicationCategoryType
defaults read "$APP_PATH/Contents/Info.plist" NSLocalNetworkUsageDescription
defaults read "$APP_PATH/Contents/Info.plist" LSUIElement
if [[ ! -f "$APP_PATH/Contents/Resources/AppIcon.icns" && ! -f "$APP_PATH/Contents/Resources/Assets.car" ]]; then
    echo "ERROR: Missing compiled AppIcon.icns / Assets.car inside archived app bundle!" >&2
    exit 1
fi
ls -lh "$APP_PATH/Contents/Resources/AppIcon.icns" "$APP_PATH/Contents/Resources/Assets.car" 2>/dev/null || true
echo "PASS: Embedded AppIcon resources present."

echo ""
echo "ALL MAC APP STORE SANDBOX ARCHIVE CHECKS PASSED: $ARCHIVE_PATH"
