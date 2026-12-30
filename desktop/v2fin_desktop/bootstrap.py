from __future__ import annotations

import base64
import ipaddress
import json
import socket
import ssl
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass
from typing import Any
from urllib.parse import urlparse

import httpx
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from v2fin_desktop.storage import LocalStore

BOOTSTRAP_MIRRORS = [
    "https://raw.githubusercontent.com/Amirrez4/v2fin-android/main/bootstrap.enc",
    "https://fastly.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc",
    "https://cdn.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc",
    "https://testingcf.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc",
]

CACHE_TTL_MS = 30 * 60 * 1000  # 30 minutes


def select_freshest_payload(candidates: list[BootstrapPayload]) -> BootstrapPayload | None:
    """Return the payload with the highest updated_at timestamp so stale CDN caches never win."""
    valid = [c for c in candidates if c.api_ips or c.api_ipv6 or c.api_base_urls]
    if not valid:
        return None
    return max(valid, key=lambda c: c.updated_at)


@dataclass
class BootstrapPayload:
    version: int
    api_ips: list[str]
    api_ipv6: list[str]
    api_base_urls: list[str]
    updated_at: int


def is_valid_safe_ip(raw_ip: str) -> bool:
    clean = raw_ip.strip().strip("[]")
    if not clean or clean.startswith("10.10.34."):
        return False
    try:
        addr = ipaddress.ip_address(clean)
        return not (addr.is_loopback or addr.is_unspecified or addr.is_link_local)
    except ValueError:
        return False


def decrypt_bootstrap_token(base64_token: str, key_hex: str) -> BootstrapPayload | None:
    """Decrypt Base64(12-byte IV || ciphertext || 16-byte GCM tag) using AES-256-GCM."""
    clean_key = key_hex.strip()
    if len(clean_key) != 64:
        return None
    try:
        key_bytes = bytes.fromhex(clean_key)
        raw = base64.b64decode(base64_token.strip())
        if len(raw) <= 28:
            return None
        iv, ct = raw[:12], raw[12:]
        plain = AESGCM(key_bytes).decrypt(iv, ct, None)
        data = json.loads(plain.decode("utf-8"))
        return BootstrapPayload(
            version=int(data.get("version", 1)),
            api_ips=[ip for ip in data.get("api_ips", []) if is_valid_safe_ip(str(ip))],
            api_ipv6=[ip for ip in data.get("api_ipv6", []) if is_valid_safe_ip(str(ip))],
            api_base_urls=[
                str(u).strip().rstrip("/")
                for u in data.get("api_base_urls", [])
                if str(u).strip().startswith(("https://", "http://"))
            ],
            updated_at=int(data.get("updated_at", 0)),
        )
    except Exception:
        return None


def fragmented_https_request(
    method: str,
    url: str,
    *,
    headers: dict[str, str] | None = None,
    body: bytes = b"",
    resolved_ip: str | None = None,
    timeout: float = 6.0,
    chunk_size: int = 16,
    chunk_delay_s: float = 0.002,
) -> tuple[int, dict[str, str], bytes]:
    """Minimal raw TLS ClientHello-fragmenting HTTPS/1.1 request for pre-VPN DPI bypass."""
    parsed = urlparse(url)
    host = parsed.hostname or ""
    port = parsed.port or (443 if parsed.scheme == "https" else 80)
    path = parsed.path or "/"
    if parsed.query:
        path = f"{path}?{parsed.query}"

    target_host = resolved_ip or host
    family = socket.AF_INET6 if ":" in target_host else socket.AF_INET
    raw_sock = socket.socket(family, socket.SOCK_STREAM)
    raw_sock.settimeout(timeout)
    raw_sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    raw_sock.connect((target_host, port))

    try:
        if parsed.scheme == "https":
            # Use a memory BIO to fragment ONLY the initial TLS ClientHello record
            ctx = ssl.create_default_context()
            in_bio = ssl.MemoryBIO()
            out_bio = ssl.MemoryBIO()
            ssl_obj = ctx.wrap_bio(in_bio, out_bio, server_hostname=host)
            first_flight = True
            while True:
                try:
                    ssl_obj.do_handshake()
                    break
                except ssl.SSLWantReadError:
                    outgoing = out_bio.read()
                    if outgoing:
                        if first_flight and len(outgoing) > 40 and outgoing[0] == 0x16:
                            first_flight = False
                            for i in range(0, len(outgoing), chunk_size):
                                raw_sock.sendall(outgoing[i : i + chunk_size])
                                if i + chunk_size < len(outgoing):
                                    time.sleep(chunk_delay_s)
                        else:
                            raw_sock.sendall(outgoing)
                    incoming = raw_sock.recv(16384)
                    if not incoming:
                        raise ConnectionResetError("EOF during TLS handshake")
                    in_bio.write(incoming)

            # Build HTTP/1.1 request
            req_headers = {
                "Host": host,
                "Connection": "close",
                "User-Agent": "V2Fin-Desktop/2.3.0",
                **(headers or {}),
            }
            if body:
                req_headers.setdefault("Content-Length", str(len(body)))
            head_lines = [f"{method.upper()} {path} HTTP/1.1"] + [
                f"{k}: {v}" for k, v in req_headers.items()
            ]
            http_bytes = ("\r\n".join(head_lines) + "\r\n\r\n").encode("utf-8") + body

            ssl_obj.write(http_bytes)
            pending = out_bio.read()
            if pending:
                raw_sock.sendall(pending)

            chunks: list[bytes] = []
            while True:
                try:
                    data = ssl_obj.read(16384)
                    if not data:
                        break
                    chunks.append(data)
                except ssl.SSLWantReadError:
                    incoming = raw_sock.recv(16384)
                    if not incoming:
                        break
                    in_bio.write(incoming)
                except ssl.SSLEOFError:
                    break
            raw_resp = b"".join(chunks)
        else:
            req_headers = {"Host": host, "Connection": "close", **(headers or {})}
            if body:
                req_headers.setdefault("Content-Length", str(len(body)))
            head_lines = [f"{method.upper()} {path} HTTP/1.1"] + [
                f"{k}: {v}" for k, v in req_headers.items()
            ]
            raw_sock.sendall(("\r\n".join(head_lines) + "\r\n\r\n").encode("utf-8") + body)
            chunks = []
            while True:
                data = raw_sock.recv(16384)
                if not data:
                    break
                chunks.append(data)
            raw_resp = b"".join(chunks)
    finally:
        raw_sock.close()

    header_blob, _, resp_body = raw_resp.partition(b"\r\n\r\n")
    lines = header_blob.decode("iso-8859-1", errors="replace").split("\r\n")
    status_code = int(lines[0].split(" ", 2)[1]) if lines and len(lines[0].split(" ")) >= 2 else 500
    resp_headers: dict[str, str] = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            resp_headers[k.strip().lower()] = v.strip()

    if resp_headers.get("transfer-encoding", "").lower() == "chunked":
        resp_body = _decode_chunked(resp_body)
    return status_code, resp_headers, resp_body


def _decode_chunked(data: bytes) -> bytes:
    out = bytearray()
    idx = 0
    while idx < len(data):
        rn = data.find(b"\r\n", idx)
        if rn == -1:
            break
        size_hex = data[idx:rn].split(b";", 1)[0].strip()
        try:
            size = int(size_hex, 16)
        except ValueError:
            break
        if size == 0:
            break
        start = rn + 2
        out.extend(data[start : start + size])
        idx = start + size + 2
    return bytes(out)


class BootstrapResolver:
    """Parallel-race encrypted GitHub bootstrap resolver (matches Android v2.3.0)."""

    def __init__(self, store: LocalStore) -> None:
        self.store = store

    def get_cached(self) -> tuple[list[str], list[str]]:
        cache = self.store.data.get("bootstrap_cache", {})
        return list(cache.get("ips", [])), list(cache.get("base_urls", []))

    def resolve(self, *, force_refresh: bool = False) -> tuple[list[str], list[str]]:
        now_ms = int(time.time() * 1000)
        cache = self.store.data.get("bootstrap_cache", {})
        ips = list(cache.get("ips", []))
        urls = list(cache.get("base_urls", []))
        updated_at = int(cache.get("updated_at_ms", 0))

        if not force_refresh and ips and (now_ms - updated_at) < CACHE_TTL_MS:
            return ips, urls

        key_hex = str(self.store.get_setting("bootstrap_key_hex", "") or "").strip()
        if len(key_hex) != 64:
            return ips, urls

        payload = self._race_mirrors(key_hex, bypass_cache=force_refresh)
        if payload is not None:
            fresh_ips = list(dict.fromkeys(payload.api_ips + payload.api_ipv6))
            fresh_urls = list(dict.fromkeys(payload.api_base_urls))
            self.store.data["bootstrap_cache"] = {
                "ips": fresh_ips or ips,
                "base_urls": fresh_urls or urls,
                "payload_updated_at": payload.updated_at,
                "updated_at_ms": now_ms,
            }
            self.store.save()
            return fresh_ips or ips, fresh_urls or urls
        return ips, urls

    def _fetch_one(self, url: str, key_hex: str, *, bypass_cache: bool = False) -> BootstrapPayload | None:
        target = f"{url}?t={int(time.time())}" if bypass_cache else url
        hdrs = {"Cache-Control": "no-cache"}
        try:
            with httpx.Client(timeout=3.5, follow_redirects=True) as hc:
                r = hc.get(target, headers=hdrs)
                if r.status_code == 200 and r.text.strip():
                    p = decrypt_bootstrap_token(r.text.strip(), key_hex)
                    if p is not None:
                        return p
        except Exception:
            pass
        # Fallback to TLS ClientHello-fragmented HTTPS
        try:
            code, _, body = fragmented_https_request("GET", target, headers=hdrs, timeout=4.0)
            if code == 200 and body.strip():
                return decrypt_bootstrap_token(body.decode("utf-8", errors="replace").strip(), key_hex)
        except Exception:
            return None
        return None

    def _race_mirrors(self, key_hex: str, *, bypass_cache: bool = False) -> BootstrapPayload | None:
        collected: list[BootstrapPayload] = []
        first_hit_ts = 0.0
        start_ts = time.monotonic()
        with ThreadPoolExecutor(max_workers=len(BOOTSTRAP_MIRRORS)) as pool:
            futs = [pool.submit(self._fetch_one, url, key_hex, bypass_cache=bypass_cache) for url in BOOTSTRAP_MIRRORS]
            pending = set(futs)
            while pending:
                elapsed = time.monotonic() - start_ts
                if elapsed >= 4.5:
                    break
                if first_hit_ts > 0.0 and (time.monotonic() - first_hit_ts) >= 0.9:
                    break
                done, pending = set(), pending
                try:
                    for fut in as_completed(list(pending), timeout=0.25):
                        done.add(fut)
                        try:
                            res = fut.result()
                            if res is not None and (res.api_ips or res.api_ipv6 or res.api_base_urls):
                                collected.append(res)
                                if first_hit_ts == 0.0:
                                    first_hit_ts = time.monotonic()
                        except Exception:
                            pass
                        if first_hit_ts > 0.0 and (time.monotonic() - first_hit_ts) >= 0.9:
                            break
                except TimeoutError:
                    pass
                pending -= done
        return select_freshest_payload(collected)
