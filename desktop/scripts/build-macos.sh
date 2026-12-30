#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APP_DST="/Applications/FinVault.app"
LSREG="/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister"

echo "Running clean Maven backend build..."
(cd "$ROOT/backend" && ./mvnw -q clean package -DskipTests)

echo "Building FinVault frontend..."
npm --prefix "$ROOT/frontend" ci
npm --prefix "$ROOT/frontend" run build

echo "Installing desktop dependencies & running checks..."
npm --prefix "$ROOT/desktop" install
npm --prefix "$ROOT/desktop" test

echo "Packaging macOS app..."
npm --prefix "$ROOT/desktop" run dist:mac:dir

APP_SRC="$ROOT/desktop/release/mac-arm64/FinVault.app"
[ -d "$APP_SRC" ] || APP_SRC="$ROOT/desktop/release/mac/FinVault.app"

# Replace /Applications/FinVault.app in place so only one copy exists on the Mac
osascript -e 'tell application "FinVault" to quit' 2>/dev/null || true
pkill -f "$APP_DST/Contents/MacOS/FinVault" 2>/dev/null || true
sleep 1
rm -rf "$APP_DST"
ditto "$APP_SRC" "$APP_DST"
xattr -dr com.apple.quarantine "$APP_DST" 2>/dev/null || true

# Unregister and remove the staged build copy so Spotlight never shows duplicates
[ -x "$LSREG" ] && "$LSREG" -u "$APP_SRC" 2>/dev/null || true
rm -rf "$ROOT/desktop/release/mac-arm64" "$ROOT/desktop/release/mac" "$ROOT/desktop/release/"FinVault-*.dmg "$ROOT/desktop/release/"FinVault-*.zip "$ROOT/desktop/release/"FinVault-*.blockmap
echo "Installed single copy at $APP_DST"
