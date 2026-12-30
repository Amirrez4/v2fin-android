#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if ! command -v python3 >/dev/null 2>&1; then
  echo "[ERROR] Python 3.10+ is required. Install it from https://www.python.org/downloads/macos/ or via Homebrew: brew install python"
  read -r -p "Press Enter to close..."
  exit 1
fi

if [ ! -d ".venv" ]; then
  echo "[V2Fin Desktop] Creating virtual environment..."
  python3 -m venv .venv
fi

echo "[V2Fin Desktop] Installing/updating dependencies..."
.venv/bin/python -m pip install --upgrade pip >/dev/null 2>&1 || true
if ! .venv/bin/python -m pip install -r requirements.txt; then
  echo "[WARN] Optional pywebview install failed; installing core dependencies..."
  .venv/bin/python -m pip install "httpx[socks]>=0.27.0" "cryptography>=42.0.0"
fi

echo "[V2Fin Desktop] Launching application on macOS..."
exec .venv/bin/python main.py
