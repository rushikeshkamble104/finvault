#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
echo "Building FinVault frontend..."
npm --prefix "$ROOT/frontend" ci
npm --prefix "$ROOT/frontend" run build
echo "Installing desktop dependencies..."
npm --prefix "$ROOT/desktop" install
echo "Packaging macOS app..."
npm --prefix "$ROOT/desktop" run dist:mac:dir
echo "Done! Output under $ROOT/desktop/release/"
