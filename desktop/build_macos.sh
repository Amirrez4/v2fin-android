#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if ! command -v python3 >/dev/null 2>&1; then
  echo "[ERROR] python3 (3.10+) is required."
  exit 1
fi

if [ ! -d ".venv" ]; then
  python3 -m venv .venv
fi

.venv/bin/python -m pip install --upgrade pip
if ! .venv/bin/python -m pip install -r requirements.txt pyinstaller; then
  .venv/bin/python -m pip install "httpx[socks]>=0.27.0" "cryptography>=42.0.0" pyinstaller
fi

if [ -n "${V2FIN_BOOTSTRAP_KEY_HEX:-}" ]; then
  printf 'DEFAULT_BOOTSTRAP_KEY_HEX = "%s"\n' "${V2FIN_BOOTSTRAP_KEY_HEX}" > v2fin_desktop/_build_config.py
fi

echo "[V2Fin Desktop] Building standalone macOS .app bundle..."
.venv/bin/pyinstaller \
  --noconfirm \
  --clean \
  --windowed \
  --name "V2Fin-Desktop" \
  --osx-bundle-identifier "com.v2fin.desktop" \
  --add-data "v2fin_desktop/ui:v2fin_desktop/ui" \
  --hidden-import "socksio" \
  --hidden-import "v2fin_desktop._build_config" \
  main.py

echo "[OK] Built successfully: dist/V2Fin-Desktop.app"
echo "Tip: Move dist/V2Fin-Desktop.app into /Applications to launch from Spotlight/Launchpad."
