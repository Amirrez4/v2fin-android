@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

echo [V2Fin Desktop] Checking Python installation...
where python >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Python 3.10+ not found in PATH. Please install Python from https://www.python.org/downloads/
    pause
    exit /b 1
)

if not exist ".venv\Scripts\python.exe" (
    echo [V2Fin Desktop] Creating virtual environment...
    python -m venv .venv
    if errorlevel 1 (
        echo [ERROR] Failed to create virtual environment.
        pause
        exit /b 1
    )
)

echo [V2Fin Desktop] Installing/updating dependencies...
".venv\Scripts\python.exe" -m pip install --upgrade pip >nul 2>&1
".venv\Scripts\python.exe" -m pip install -r requirements.txt
if errorlevel 1 (
    echo [WARN] Optional pywebview install may have failed; installing core dependencies...
    ".venv\Scripts\python.exe" -m pip install "httpx[socks]>=0.27.0" "cryptography>=42.0.0"
)

echo [V2Fin Desktop] Launching application...
".venv\Scripts\python.exe" main.py
endlocal
