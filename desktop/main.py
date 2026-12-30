#!/usr/bin/env python3
"""V2Fin Desktop — Cross-platform Windows, macOS & Linux VPN client entrypoint."""

from __future__ import annotations

import atexit
import os
import platform
import shutil
import signal
import subprocess
import sys
import threading
import webbrowser

from v2fin_desktop import APP_NAME, __version__
from v2fin_desktop.local_server import DesktopController, create_local_server


def _find_chromium_app_browser() -> str | None:
    """Locate Chrome/Edge/Brave/Chromium across Windows, macOS, and Linux."""
    for browser in (
        "google-chrome",
        "chromium",
        "chromium-browser",
        "msedge",
        "microsoft-edge",
        "brave-browser",
    ):
        exe = shutil.which(browser)
        if exe:
            return exe

    if platform.system().lower() == "darwin":
        mac_candidates = (
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
            "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
            "/Applications/Chromium.app/Contents/MacOS/Chromium",
        )
        for path in mac_candidates:
            if os.path.isfile(path):
                return path
    return None


def _launch_app_window(url: str) -> bool:
    """Try pywebview native window first; fall back to frameless Chromium/Edge --app mode or default browser."""
    try:
        import webview  # type: ignore[import-not-found]

        webview.create_window(
            f"{APP_NAME} v{__version__}",
            url,
            width=980,
            height=680,
            min_size=(820, 560),
        )
        webview.start()
        return True
    except Exception:
        pass

    exe = _find_chromium_app_browser()
    if exe:
        try:
            proc = subprocess.Popen([exe, f"--app={url}", "--window-size=980,680"])
            proc.wait()
            return True
        except Exception:
            pass

    webbrowser.open(url)
    return False


def main() -> None:
    controller = DesktopController()
    server = create_local_server(controller, port=0)
    port = server.server_address[1]
    url = f"http://127.0.0.1:{port}/"

    def _cleanup(*_args: object) -> None:
        controller.shutdown()
        try:
            server.shutdown()
        except Exception:
            pass

    atexit.register(_cleanup)
    signal.signal(signal.SIGINT, lambda *_: sys.exit(0))
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))

    srv_thread = threading.Thread(target=server.serve_forever, daemon=True)
    srv_thread.start()
    print(f"{APP_NAME} v{__version__} running at {url}")

    if "--headless" in sys.argv:
        try:
            srv_thread.join()
        except KeyboardInterrupt:
            pass
        return

    blocked_by_window = _launch_app_window(url)
    if not blocked_by_window:
        print("Press Ctrl+C to stop V2Fin Desktop and restore System Proxy...")
        try:
            srv_thread.join()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
