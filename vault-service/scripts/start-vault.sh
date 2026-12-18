#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
PORT="${VAULT_PORT:-8002}"
exec python3 -m uvicorn app.main:app --host 127.0.0.1 --port "$PORT"
