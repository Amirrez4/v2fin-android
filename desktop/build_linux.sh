#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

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

echo "[V2Fin Desktop] Building standalone Linux binary..."
.venv/bin/pyinstaller \
  --noconfirm \
  --clean \
  --onefile \
  --name "v2fin-desktop" \
  --add-data "v2fin_desktop/ui:v2fin_desktop/ui" \
  --hidden-import "socksio" \
  --hidden-import "v2fin_desktop._build_config" \
  main.py

BIN_PATH="$(pwd)/dist/v2fin-desktop"
DESKTOP_DIR="${HOME}/.local/share/applications"
mkdir -p "${DESKTOP_DIR}"
cat > "${DESKTOP_DIR}/v2fin-desktop.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=V2Fin Desktop
Comment=V2Fin Cross-Platform Proxy Client
Exec=${BIN_PATH}
Terminal=false
Categories=Network;Utility;
EOF

echo "[OK] Built successfully: ${BIN_PATH}"
echo "[OK] Installed launcher entry: ${DESKTOP_DIR}/v2fin-desktop.desktop"
