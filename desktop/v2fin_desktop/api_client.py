from __future__ import annotations

import json
import mimetypes
import uuid
from typing import Any, Callable
from urllib.parse import urlparse

import httpx

from v2fin_desktop.bootstrap import BootstrapResolver, fragmented_https_request
from v2fin_desktop.storage import LocalStore


class ApiError(RuntimeError):
    def __init__(self, status_code: int, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.message = message


class V2FinApiClient:
    """HTTP client for V2Fin server-api with automatic VPN SOCKS5 routing and pre-VPN DPI fallback."""

    def __init__(
        self,
        store: LocalStore,
        bootstrap: BootstrapResolver,
        is_vpn_connected: Callable[[], bool],
    ) -> None:
        self.store = store
        self.bootstrap = bootstrap
        self.is_vpn_connected = is_vpn_connected

    def _base_url(self) -> str:
        return str(self.store.get_setting("api_base_url", "https://tarazyar.top")).strip().rstrip("/")

    def _build_client(self, *, use_socks: bool) -> httpx.Client:
        if use_socks:
            socks_port = int(self.store.get_setting("socks_port", 10808))
            proxy_url = f"socks5://127.0.0.1:{socks_port}"
            try:
                return httpx.Client(
                    proxy=proxy_url,
                    timeout=httpx.Timeout(12.0, connect=4.0),
                    follow_redirects=True,
                )
            except Exception:
                pass
        return httpx.Client(timeout=httpx.Timeout(8.0, connect=3.5), follow_redirects=True)

    @staticmethod
    def _is_blocked_domain(base_url: str) -> bool:
        host = (urlparse(base_url).hostname or "").lower()
        return host == "tarazyar.top" or host.endswith(".tarazyar.top")

    def _request_json(
        self,
        method: str,
        path: str,
        *,
        token: str = "",
        json_body: dict[str, Any] | None = None,
        params: dict[str, str] | None = None,
    ) -> Any:
        base = self._base_url()
        headers = {"Accept": "application/json"}
        if token:
            headers["Authorization"] = f"Bearer {token}"

        vpn_up = self.is_vpn_connected()
        last_err: Exception | None = None

        # FAST PATH when VPN is off & domain is blocked: dial direct bootstrap IP URLs FIRST (~250ms, no blocked SNI!)
        if not vpn_up and self._is_blocked_domain(base):
            ips, alt_urls = self.bootstrap.resolve(force_refresh=False)
            tried_bases: list[str] = []
            for alt in alt_urls:
                clean_alt = alt.rstrip("/")
                tried_bases.append(clean_alt)
                try:
                    with self._build_client(use_socks=False) as hc:
                        resp = hc.request(method, f"{clean_alt}{path}", headers=headers, json=json_body, params=params)
                        return self._parse_httpx_response(resp)
                except ApiError:
                    raise
                except Exception as exc:
                    last_err = exc

            # Cached direct IP failed (e.g. rotated) -> force parallel refresh across mirrors
            ips, fresh_urls = self.bootstrap.resolve(force_refresh=True)
            for alt in fresh_urls:
                clean_alt = alt.rstrip("/")
                if clean_alt in tried_bases:
                    continue
                try:
                    with self._build_client(use_socks=False) as hc:
                        resp = hc.request(method, f"{clean_alt}{path}", headers=headers, json=json_body, params=params)
                        return self._parse_httpx_response(resp)
                except ApiError:
                    raise
                except Exception as exc:
                    last_err = exc

            # Fallback: try original hostname with TLS ClientHello fragmentation
            body_bytes = json.dumps(json_body).encode("utf-8") if json_body is not None else b""
            if json_body is not None:
                headers["Content-Type"] = "application/json"
            full_path = f"{path}?{'&'.join(f'{k}={v}' for k, v in params.items())}" if params else path
            for ip in ips:
                try:
                    code, _, raw = fragmented_https_request(
                        method, f"{base}{full_path}", headers=headers, body=body_bytes, resolved_ip=ip, timeout=5.0
                    )
                    return self._parse_raw_response(code, raw)
                except ApiError:
                    raise
                except Exception as exc:
                    last_err = exc
            raise ApiError(0, f"عدم دسترسی به سرور (بدون فیلترشکن): {last_err}") from last_err

        # VPN connected (or custom non-blocked base URL): direct through SOCKS5/normal HTTP
        try:
            with self._build_client(use_socks=vpn_up) as hc:
                resp = hc.request(method, f"{base}{path}", headers=headers, json=json_body, params=params)
                return self._parse_httpx_response(resp)
        except ApiError:
            raise
        except Exception as first_err:
            if vpn_up:
                raise ApiError(0, f"خطا در ارتباط با سرور: {first_err}") from first_err
            _, fresh_urls = self.bootstrap.resolve(force_refresh=True)
            for alt in fresh_urls:
                try:
                    with self._build_client(use_socks=False) as hc:
                        resp = hc.request(method, f"{alt.rstrip('/')}{path}", headers=headers, json=json_body, params=params)
                        return self._parse_httpx_response(resp)
                except ApiError:
                    raise
                except Exception:
                    continue
            raise ApiError(0, f"عدم دسترسی به سرور (بدون فیلترشکن): {first_err}") from first_err

    @staticmethod
    def _parse_httpx_response(resp: httpx.Response) -> Any:
        if resp.status_code >= 400:
            detail = ""
            try:
                detail = str(resp.json().get("detail") or "")
            except Exception:
                detail = resp.text[:200]
            raise ApiError(resp.status_code, detail or f"خطای سرور ({resp.status_code})")
        return resp.json()

    @staticmethod
    def _parse_raw_response(code: int, raw: bytes) -> Any:
        text = raw.decode("utf-8", errors="replace")
        if code >= 400:
            detail = ""
            try:
                detail = str(json.loads(text).get("detail") or "")
            except Exception:
                detail = text[:200]
            raise ApiError(code, detail or f"خطای سرور ({code})")
        return json.loads(text)

    # --- Auth & Trial ---

    def login(self, username: str, password: str) -> dict[str, Any]:
        return self._request_json(
            "POST", "/api/v1/auth/login", json_body={"username": username.strip(), "password": password}
        )

    def telegram_init(self) -> dict[str, Any]:
        return self._request_json("POST", "/api/v1/auth/telegram/init", json_body={})

    def telegram_poll(self, nonce: str) -> dict[str, Any]:
        return self._request_json("GET", "/api/v1/auth/telegram/poll", params={"nonce": nonce})

    def start_free_trial(self, device_id: str) -> dict[str, Any]:
        return self._request_json("POST", "/api/v1/auth/trial/start", json_body={"device_id": device_id})

    def get_trial_status(self, token: str) -> dict[str, Any]:
        return self._request_json("GET", "/api/v1/auth/trial/status", token=token)

    def sync_client(self, token: str) -> dict[str, Any]:
        return self._request_json("GET", "/api/v1/client/sync", token=token)

    # --- Wallet, OCR Receipt & Dynamic Rial Plans ---

    def get_wallet(self, token: str) -> dict[str, Any]:
        return self._request_json("GET", "/api/v1/wallet", token=token)

    def get_card_info(self, token: str) -> dict[str, Any]:
        return self._request_json("GET", "/api/v1/wallet/card-info", token=token)

    def get_rial_plans(self) -> list[dict[str, Any]]:
        return self._request_json("GET", "/api/v1/wallet/rial-plans")

    def purchase_rial_plan(self, token: str, plan_code: str) -> dict[str, Any]:
        return self._request_json(
            "POST", "/api/v1/wallet/purchase-rial", token=token, json_body={"plan_code": plan_code}
        )

    def submit_receipt(
        self,
        token: str,
        *,
        amount_toman: int,
        tracking_code: str,
        image_bytes: bytes | None,
        filename: str = "receipt.jpg",
    ) -> dict[str, Any]:
        vpn_up = self.is_vpn_connected()
        bases = [self._base_url()]
        if not vpn_up and self._is_blocked_domain(bases[0]):
            _, alt_urls = self.bootstrap.resolve(force_refresh=False)
            bases = [u.rstrip("/") for u in alt_urls] + bases
        last_exc: Exception | None = None
        for b in bases:
            url = f"{b}/api/v1/wallet/receipts"
            headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}
            data = {"amount_toman": str(amount_toman), "tracking_code": tracking_code.strip()}
            files = None
            if image_bytes:
                mime = mimetypes.guess_type(filename)[0] or "image/jpeg"
                files = {"image": (filename or "receipt.jpg", image_bytes, mime)}
            try:
                with self._build_client(use_socks=vpn_up) as hc:
                    resp = hc.post(url, headers=headers, data=data, files=files, timeout=30.0)
                    return self._parse_httpx_response(resp)
            except ApiError:
                raise
            except Exception as exc:
                last_exc = exc
        raise ApiError(0, f"خطا در ارسال رسید: {last_exc}") from last_exc
