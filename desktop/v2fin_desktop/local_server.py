from __future__ import annotations

import base64
import json
import mimetypes
import threading
import time
import webbrowser
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from v2fin_desktop import __version__
from v2fin_desktop.api_client import ApiError, V2FinApiClient
from v2fin_desktop.bootstrap import BootstrapResolver
from v2fin_desktop.singbox_manager import SingBoxManager
from v2fin_desktop.storage import LocalStore, get_stable_device_id
from v2fin_desktop.system_proxy import SystemProxyManager

UI_DIR = Path(__file__).resolve().parent / "ui"


class DesktopController:
    """Central state coordinator shared by the local HTTP API and desktop window."""

    def __init__(self, data_dir: Path | None = None) -> None:
        self.store = LocalStore(data_dir)
        self.proxy_manager = SystemProxyManager()
        self.singbox = SingBoxManager(self.store, self.proxy_manager)
        self.bootstrap = BootstrapResolver(self.store)
        self.api = V2FinApiClient(self.store, self.bootstrap, lambda: self.singbox.connected)
        self.device_id = get_stable_device_id()

    def apply_auth_payload(self, payload: dict[str, Any], *, keep_token: bool = False) -> dict[str, Any]:
        if not keep_token and payload.get("access_token"):
            self.store.data["access_token"] = str(payload["access_token"])
        if payload.get("account") is not None:
            self.store.data["account"] = payload["account"]
        if isinstance(payload.get("configs"), list):
            self.store.data["configs"] = payload["configs"]
        if isinstance(payload.get("iran_bypass_domains"), list):
            self.store.data["iran_bypass_domains"] = payload["iran_bypass_domains"]
        if isinstance(payload.get("operator_hints"), dict):
            self.store.data["operator_hints"] = payload["operator_hints"]
        if payload.get("is_trial") and int(payload.get("trial_verify_deadline_ms") or 0) > 0:
            self.store.data["trial_verify_deadline_ms"] = int(payload["trial_verify_deadline_ms"])
            self.store.data["trial_bot_url"] = str(payload.get("trial_bot_url") or "")
        self.store.data["last_sync_at_ms"] = int(time.time() * 1000)
        self.store.save()
        return self.get_state()

    def get_state(self) -> dict[str, Any]:
        configs = self.singbox.parsed_configs()
        return {
            "app_version": __version__,
            "authenticated": bool(self.store.data.get("access_token")),
            "account": self.store.data.get("account"),
            "configs": [
                {
                    "tag": c.tag,
                    "protocol": c.protocol,
                    "server": c.server,
                    "port": c.port,
                    "latency_ms": self.singbox.latencies_ms.get(c.tag, 0),
                }
                for c in configs
            ],
            "trial_verify_deadline_ms": int(self.store.data.get("trial_verify_deadline_ms") or 0),
            "trial_bot_url": str(self.store.data.get("trial_bot_url") or ""),
            "last_sync_at_ms": int(self.store.data.get("last_sync_at_ms") or 0),
            "settings": dict(self.store.data.get("settings", {})),
            "vpn": self.singbox.status(),
        }

    def shutdown(self) -> None:
        self.singbox.disconnect()


def create_local_server(controller: DesktopController, port: int = 0) -> ThreadingHTTPServer:
    """Create a loopback-only HTTP server serving the desktop UI and /local/* API."""

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:  # noqa: A003
            return

        def _send_json(self, data: Any, status: int = 200) -> None:
            raw = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> dict[str, Any]:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0:
                return {}
            raw = self.rfile.read(length)
            return json.loads(raw.decode("utf-8"))

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path

            if path == "/local/state":
                self._send_json(controller.get_state())
                return

            if path == "/local/wallet":
                token = str(controller.store.data.get("access_token") or "")
                if not token:
                    self._send_json({"error": "وارد حساب کاربری نشده‌اید"}, 401)
                    return
                out: dict[str, Any] = {"wallet": None, "card_info": None, "rial_plans": [], "error": ""}
                try:
                    out["wallet"] = controller.api.get_wallet(token)
                except Exception as exc:
                    out["error"] = str(exc)
                try:
                    out["card_info"] = controller.api.get_card_info(token)
                except Exception:
                    pass
                try:
                    out["rial_plans"] = controller.api.get_rial_plans()
                except Exception:
                    pass
                self._send_json(out)
                return

            if path == "/local/trial/status":
                token = str(controller.store.data.get("access_token") or "")
                if not token:
                    self._send_json({"status": "none"})
                    return
                try:
                    res = controller.api.get_trial_status(token)
                    st = str(res.get("status") or "pending_verify").lower()
                    if st == "verified":
                        controller.store.data["trial_verify_deadline_ms"] = 0
                        controller.store.data["trial_bot_url"] = ""
                        controller.store.save()
                    elif st == "switched_to_existing" and res.get("switched_login"):
                        controller.store.data["trial_verify_deadline_ms"] = 0
                        controller.store.data["trial_bot_url"] = ""
                        controller.apply_auth_payload(res["switched_login"])
                        if controller.singbox.connected:
                            controller.singbox.disconnect()
                            try:
                                controller.singbox.connect()
                            except Exception:
                                pass
                    elif st.startswith("revoked"):
                        controller.singbox.disconnect()
                        controller.store.clear_auth()
                    self._send_json(res)
                except Exception as exc:
                    self._send_json({"status": "pending_verify", "error": str(exc)})
                return

            # Static UI files
            rel = "index.html" if path in ("/", "") else path.lstrip("/")
            file_path = (UI_DIR / rel).resolve()
            if not str(file_path).startswith(str(UI_DIR.resolve())) or not file_path.is_file():
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            mime = mimetypes.guess_type(str(file_path))[0] or "application/octet-stream"
            data = file_path.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", f"{mime}; charset=utf-8" if mime.startswith("text/") or mime.endswith("javascript") else mime)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_POST(self) -> None:
            path = urlparse(self.path).path
            try:
                body = self._read_json()

                if path == "/local/auth/login":
                    resp = controller.api.login(str(body.get("username") or ""), str(body.get("password") or ""))
                    self._send_json(controller.apply_auth_payload(resp))
                    return

                if path == "/local/auth/telegram/init":
                    resp = controller.api.telegram_init()
                    if resp.get("bot_url"):
                        webbrowser.open(str(resp["bot_url"]))
                    self._send_json(resp)
                    return

                if path == "/local/auth/telegram/poll":
                    resp = controller.api.telegram_poll(str(body.get("nonce") or ""))
                    if str(resp.get("status") or "").lower() == "approved" and resp.get("access_token"):
                        controller.apply_auth_payload(resp)
                    self._send_json(resp)
                    return

                if path == "/local/auth/trial/start":
                    resp = controller.api.start_free_trial(controller.device_id)
                    self._send_json(controller.apply_auth_payload(resp))
                    return

                if path == "/local/auth/logout":
                    controller.singbox.disconnect()
                    controller.store.clear_auth()
                    self._send_json(controller.get_state())
                    return

                if path == "/local/sync":
                    token = str(controller.store.data.get("access_token") or "")
                    if not token:
                        raise ApiError(401, "ابتدا وارد حساب کاربری شوید.")
                    resp = controller.api.sync_client(token)
                    self._send_json(controller.apply_auth_payload(resp, keep_token=True))
                    return

                if path == "/local/vpn/connect":
                    tag = str(body.get("tag") or "")
                    controller.singbox.connect(preferred_tag=tag)
                    self._send_json(controller.get_state())
                    return

                if path == "/local/vpn/disconnect":
                    controller.singbox.disconnect()
                    self._send_json(controller.get_state())
                    return

                if path == "/local/vpn/select":
                    tag = str(body.get("tag") or "")
                    controller.singbox.select_proxy(tag)
                    self._send_json(controller.get_state())
                    return

                if path == "/local/vpn/ping":
                    results = controller.singbox.ping_all_configs()
                    self._send_json({"latencies_ms": results, "state": controller.get_state()})
                    return

                if path == "/local/vpn/connect-fastest":
                    result = controller.singbox.test_all_and_connect_fastest()
                    result["state"] = controller.get_state()
                    self._send_json(result)
                    return

                if path == "/local/singbox/download":
                    p = controller.singbox.download_singbox_binary()
                    self._send_json({"ok": True, "path": str(p), "state": controller.get_state()})
                    return

                if path == "/local/wallet/receipt":
                    token = str(controller.store.data.get("access_token") or "")
                    img_b64 = str(body.get("image_base64") or "")
                    img_bytes = base64.b64decode(img_b64) if img_b64 else None
                    resp = controller.api.submit_receipt(
                        token,
                        amount_toman=int(body.get("amount_toman") or 0),
                        tracking_code=str(body.get("tracking_code") or ""),
                        image_bytes=img_bytes,
                        filename=str(body.get("filename") or "receipt.jpg"),
                    )
                    self._send_json(resp)
                    return

                if path == "/local/wallet/purchase-rial":
                    token = str(controller.store.data.get("access_token") or "")
                    resp = controller.api.purchase_rial_plan(token, str(body.get("plan_code") or ""))
                    self._send_json(resp)
                    return

                if path == "/local/settings":
                    controller.store.update_settings(body)
                    self._send_json(controller.get_state())
                    return

                if path == "/local/open-url":
                    url = str(body.get("url") or "")
                    if url.startswith(("https://", "http://")):
                        webbrowser.open(url)
                    self._send_json({"ok": True})
                    return

                self.send_error(HTTPStatus.NOT_FOUND)
            except ApiError as exc:
                self._send_json({"error": exc.message}, status=exc.status_code if exc.status_code >= 400 else 502)
            except Exception as exc:
                self._send_json({"error": str(exc)}, status=400)

    return ThreadingHTTPServer(("127.0.0.1", port), Handler)
