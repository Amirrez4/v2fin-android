@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

if not exist ".venv\Scripts\python.exe" (
    python -m venv .venv
)

".venv\Scripts\python.exe" -m pip install --upgrade pip
".venv\Scripts\python.exe" -m pip install -r requirements.txt pyinstaller
if errorlevel 1 (
    ".venv\Scripts\python.exe" -m pip install "httpx[socks]>=0.27.0" "cryptography>=42.0.0" pyinstaller
)

if defined V2FIN_BOOTSTRAP_KEY_HEX (
    echo DEFAULT_BOOTSTRAP_KEY_HEX = "%V2FIN_BOOTSTRAP_KEY_HEX%"> v2fin_desktop\_build_config.py
)

echo [V2Fin Desktop] Building standalone Windows executable...
".venv\Scripts\pyinstaller.exe" ^
  --noconfirm ^
  --clean ^
  --onefile ^
  --windowed ^
  --name "V2Fin-Desktop" ^
  --add-data "v2fin_desktop\ui;v2fin_desktop\ui" ^
  --hidden-import "socksio" ^
  --hidden-import "v2fin_desktop._build_config" ^
  main.py

if errorlevel 1 (
    echo [ERROR] Build failed.
    pause
    exit /b 1
)

echo [OK] Built successfully: dist\V2Fin-Desktop.exe
pause
endlocal
