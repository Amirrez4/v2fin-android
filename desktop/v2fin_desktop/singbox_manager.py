from __future__ import annotations

import json
import platform
import re
import shutil
import stat
import subprocess
import tarfile
import threading
import time
import zipfile
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx

from v2fin_desktop.config_parser import (
    ParsedConfig,
    generate_singbox_config,
    parse_config_uris,
    parse_singbox_version,
)
from v2fin_desktop.storage import LocalStore
from v2fin_desktop.system_proxy import SystemProxyManager

SINGBOX_VERSION = "1.13.19"
_ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")


def _strip_ansi(text: str) -> str:
    return _ANSI_RE.sub("", text or "").strip()


class SingBoxManager:
    """Manages cross-platform sing-box binary (Windows/Linux/macOS), Clash API probing, and System Proxy."""

    def __init__(self, store: LocalStore, proxy_manager: SystemProxyManager) -> None:
        self.store = store
        self.proxy_manager = proxy_manager
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._xray_proc: subprocess.Popen[str] | None = None
        self.connected = False
        self.connecting = False
        self.testing_fastest = False
        self.test_progress_msg = ""
        self.active_tag = ""
        self.connected_at_ms = 0
        self.last_error = ""
        self.latencies_ms: dict[str, int] = {}
        self.proxy_note = ""
        self._active_tags: list[str] = []

    def bin_dir(self) -> Path:
        d = self.store.data_dir / "bin"
        d.mkdir(parents=True, exist_ok=True)
        return d

    def find_singbox_binary(self) -> Path | None:
        exe_name = "sing-box.exe" if platform.system().lower() == "windows" else "sing-box"
        candidates = [
            Path(__file__).resolve().parent.parent / "bin" / exe_name,
            self.bin_dir() / exe_name,
        ]
        for c in candidates:
            if c.is_file():
                return c
        found = shutil.which(exe_name)
        return Path(found) if found else None

    def download_singbox_binary(self) -> Path:
        """Download official sing-box v1.11.4 binary for Windows, Linux, or macOS (amd64/arm64)."""
        sys_name = platform.system().lower()
        arch_raw = platform.machine().lower()
        arch = "arm64" if arch_raw in ("aarch64", "arm64") else "amd64"

        if sys_name == "windows":
            asset = f"sing-box-{SINGBOX_VERSION}-windows-{arch}.zip"
            exe_name = "sing-box.exe"
        elif sys_name == "darwin":
            asset = f"sing-box-{SINGBOX_VERSION}-darwin-{arch}.tar.gz"
            exe_name = "sing-box"
        elif sys_name == "linux":
            asset = f"sing-box-{SINGBOX_VERSION}-linux-{arch}.tar.gz"
            exe_name = "sing-box"
        else:
            raise RuntimeError(f"Unsupported OS for auto-download: {sys_name}")

        url = f"https://github.com/SagerNet/sing-box/releases/download/v{SINGBOX_VERSION}/{asset}"
        archive_path = self.bin_dir() / asset
        dest_bin = self.bin_dir() / exe_name

        with httpx.Client(timeout=120.0, follow_redirects=True) as hc:
            with hc.stream("GET", url) as resp:
                resp.raise_for_status()
                with archive_path.open("wb") as out:
                    for chunk in resp.iter_bytes(chunk_size=65536):
                        out.write(chunk)

        if asset.endswith(".zip"):
            with zipfile.ZipFile(archive_path, "r") as zf:
                member = next((n for n in zf.namelist() if n.endswith(exe_name)), None)
                if not member:
                    raise RuntimeError("sing-box.exe not found inside archive")
                with zf.open(member) as src, dest_bin.open("wb") as dst:
                    shutil.copyfileobj(src, dst)
        else:
            with tarfile.open(archive_path, "r:gz") as tf:
                member = next((m for m in tf.getmembers() if m.name.endswith(exe_name)), None)
                if not member:
                    raise RuntimeError("sing-box binary not found inside tar.gz")
                src = tf.extractfile(member)
                assert src is not None
                with dest_bin.open("wb") as dst:
                    shutil.copyfileobj(src, dst)
            dest_bin.chmod(dest_bin.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
            if sys_name == "darwin" and shutil.which("xattr"):
                subprocess.run(
                    ["xattr", "-d", "com.apple.quarantine", str(dest_bin)],
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )

        archive_path.unlink(missing_ok=True)
        return dest_bin

    def parsed_configs(self) -> list[ParsedConfig]:
        raw_uris = [str(u) for u in self.store.data.get("configs", []) if str(u).strip()]
        return parse_config_uris(raw_uris)

    def _detect_singbox_version(self, sb_bin: Path) -> tuple[int, int, int]:
        try:
            out = subprocess.check_output(
                [str(sb_bin), "version"],
                text=True,
                stderr=subprocess.STDOUT,
                timeout=4,
            )
            return parse_singbox_version(out)
        except Exception:
            return (1, 13, 0)

    def find_xray_binary(self) -> Path | None:
        exe_name = "xray.exe" if platform.system().lower() == "windows" else "xray"
        for c in (
            Path(__file__).resolve().parent.parent / "bin" / exe_name,
            self.bin_dir() / exe_name,
        ):
            if c.is_file():
                return c
        found = shutil.which(exe_name)
        return Path(found) if found else None

    def _start_xray_sidecar(self, configs: list[ParsedConfig]) -> tuple[subprocess.Popen[str] | None, dict[str, int]]:
        xray_configs = [c for c in configs if c.needs_xray]
        if not xray_configs:
            return None, {}
        xray_bin = self.find_xray_binary()
        if xray_bin is None:
            return None, {}

        inbounds: list[dict[str, Any]] = []
        outbounds: list[dict[str, Any]] = []
        rules: list[dict[str, Any]] = []
        port_map: dict[str, int] = {}
        base_port = 21100

        for idx, cfg in enumerate(xray_configs):
            meta = cfg.xray_meta
            lport = base_port + idx
            itag = f"in-{idx}"
            otag = f"out-{idx}"
            port_map[cfg.tag] = lport
            inbounds.append({"listen": "127.0.0.1", "port": lport, "protocol": "socks", "tag": itag, "settings": {"udp": True}})

            sec = str(meta.get("security") or "none").lower()
            net = str(meta.get("type") or "tcp").lower()
            stream: dict[str, Any] = {"network": net, "security": sec}
            if net == "xhttp":
                xh: dict[str, Any] = {"path": meta.get("path") or "/", "mode": meta.get("mode") or "auto"}
                if meta.get("host"):
                    xh["host"] = meta["host"]
                stream["xhttpSettings"] = xh
            elif net == "tcp" and meta.get("header_type") == "http":
                headers: dict[str, list[str]] = {}
                if meta.get("host"):
                    headers["Host"] = [h.strip() for h in str(meta["host"]).split(",") if h.strip()]
                stream["tcpSettings"] = {
                    "header": {
                        "type": "http",
                        "request": {
                            "path": [meta.get("path") or "/"],
                            "headers": headers,
                        },
                    }
                }
            if sec == "reality":
                stream["realitySettings"] = {
                    "serverName": meta.get("sni") or "",
                    "fingerprint": meta.get("fp") or "chrome",
                    "publicKey": meta.get("pbk") or "",
                    "shortId": meta.get("sid") or "",
                    "spiderX": meta.get("spx") or "/",
                }
            elif sec == "tls":
                tls_s: dict[str, Any] = {"fingerprint": meta.get("fp") or "chrome"}
                if meta.get("sni"):
                    tls_s["serverName"] = meta["sni"]
                if meta.get("alpn"):
                    tls_s["alpn"] = [a.strip() for a in str(meta["alpn"]).split(",") if a.strip()]
                if meta.get("insecure"):
                    tls_s["allowInsecure"] = True
                stream["tlsSettings"] = tls_s

            user: dict[str, Any] = {"id": cfg.outbound.get("uuid", ""), "encryption": meta.get("encryption") or "none"}
            if cfg.outbound.get("flow"):
                user["flow"] = cfg.outbound["flow"]
            outbounds.append({
                "tag": otag,
                "protocol": "vless",
                "settings": {"vnext": [{"address": cfg.server, "port": cfg.port, "users": [user]}]},
                "streamSettings": stream,
            })
            rules.append({"type": "field", "inboundTag": [itag], "outboundTag": otag})

        cfg_path = self.store.data_dir / "xray_sidecar.json"
        cfg_path.write_text(
            json.dumps({"inbounds": inbounds, "outbounds": outbounds, "routing": {"rules": rules}}, indent=2),
            encoding="utf-8",
        )
        creationflags = 0x08000000 if platform.system().lower() == "windows" else 0
        proc = subprocess.Popen(
            [str(xray_bin), "run", "-c", str(cfg_path)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            text=True,
            creationflags=creationflags,
        )
        time.sleep(0.5)
        if proc.poll() is not None:
            return None, {}
        return proc, port_map

    def connect(self, *, preferred_tag: str = "", skip_auto_race: bool = False) -> dict[str, Any]:
        with self._lock:
            self._stop_locked()
            self.connecting = True
            self.last_error = ""

        try:
            configs = self.parsed_configs()
            if not configs:
                raise RuntimeError("هیچ کانفیگی یافت نشد. ابتدا روی «همگام‌سازی سرورها» بزنید.")

            sb_bin = self.find_singbox_binary()
            if sb_bin is None:
                raise RuntimeError(
                    "هسته sing-box نصب نیست. در تب تنظیمات روی «دانلود خودکار sing-box» بزنید یا فایل sing-box را در پوشه bin قرار دهید."
                )

            sb_ver = self._detect_singbox_version(sb_bin)
            modern_schema = sb_ver >= (1, 12, 0)
            xray_proc, xray_port_map = self._start_xray_sidecar(configs)
            if xray_proc is not None:
                self._xray_proc = xray_proc

            compatible_configs = [c for c in configs if (not c.needs_xray) or (c.tag in xray_port_map)]
            if not compatible_configs:
                raise RuntimeError("هیچ کانفیگ سازگار با sing-box پیدا نشد.")

            socks_port = int(self.store.get_setting("socks_port", 10808))
            mixed_port = int(self.store.get_setting("mixed_port", 10809))
            clash_port = int(self.store.get_setting("clash_api_port", 19090))
            iran_bypass = bool(self.store.get_setting("iran_bypass_enabled", True))
            bypass_domains = list(self.store.data.get("iran_bypass_domains", []))

            chosen = preferred_tag or str(self.store.data.get("selected_tag", ""))
            sb_cfg = generate_singbox_config(
                compatible_configs,
                socks_port=socks_port,
                mixed_port=mixed_port,
                clash_api_port=clash_port,
                default_tag=chosen,
                iran_bypass_enabled=iran_bypass,
                iran_bypass_domains=bypass_domains,
                modern_schema=modern_schema,
                xray_port_map=xray_port_map,
            )
            cfg_path = self.store.data_dir / "singbox_active.json"
            cfg_path.write_text(json.dumps(sb_cfg, ensure_ascii=False, indent=2), encoding="utf-8")

            creationflags = 0x08000000 if platform.system().lower() == "windows" else 0
            proc = subprocess.Popen(
                [str(sb_bin), "run", "-c", str(cfg_path)],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                creationflags=creationflags,
            )

            ready = False
            for _ in range(25):
                if proc.poll() is not None:
                    err_out = _strip_ansi(proc.stderr.read() if proc.stderr else "")
                    raise RuntimeError(f"sing-box متوقف شد: {err_out[:280]}")
                try:
                    r = httpx.get(f"http://127.0.0.1:{clash_port}/proxies", timeout=0.4)
                    if r.status_code == 200:
                        ready = True
                        break
                except Exception:
                    time.sleep(0.2)

            if not ready:
                proc.terminate()
                raise RuntimeError("پاسخی از هسته sing-box دریافت نشد.")

            with self._lock:
                self._proc = proc
                self.connected = True
                self.connecting = False
                self.connected_at_ms = int(time.time() * 1000)
                self._active_tags = [c.tag for c in compatible_configs]
                self.active_tag = chosen if chosen in self._active_tags else compatible_configs[0].tag

            if not skip_auto_race and not preferred_tag and len(compatible_configs) > 1:
                results = self.ping_all_configs(timeout_ms=3500)
                reachable = [(tag, ms) for tag, ms in results.items() if ms > 0]
                if reachable:
                    best_tag, _ = min(reachable, key=lambda x: x[1])
                    self.select_proxy(best_tag)

            if bool(self.store.get_setting("system_proxy_enabled", True)):
                pstate = self.proxy_manager.enable("127.0.0.1", mixed_port)
                self.proxy_note = pstate.note
            else:
                self.proxy_note = f"پروکسی دستی: SOCKS5 127.0.0.1:{socks_port} | HTTP 127.0.0.1:{mixed_port}"

            return self.status()
        except Exception as exc:
            with self._lock:
                self._stop_locked()
                self.last_error = str(exc)
            raise

    def disconnect(self) -> dict[str, Any]:
        with self._lock:
            self._stop_locked()
        return self.status()

    def _stop_locked(self) -> None:
        if self._proc is not None:
            try:
                self._proc.terminate()
                self._proc.wait(timeout=3)
            except Exception:
                try:
                    self._proc.kill()
                except Exception:
                    pass
            self._proc = None
        if self._xray_proc is not None:
            try:
                self._xray_proc.terminate()
                self._xray_proc.wait(timeout=3)
            except Exception:
                try:
                    self._xray_proc.kill()
                except Exception:
                    pass
            self._xray_proc = None
        if self.proxy_manager.active:
            pstate = self.proxy_manager.disable()
            self.proxy_note = pstate.note
        self.connected = False
        self.connecting = False
        self.connected_at_ms = 0
        self._active_tags = []

    def select_proxy(self, tag: str) -> bool:
        if not self.connected:
            self.store.data["selected_tag"] = tag
            self.store.save()
            self.active_tag = tag
            return True
        clash_port = int(self.store.get_setting("clash_api_port", 19090))
        r = httpx.put(
            f"http://127.0.0.1:{clash_port}/proxies/proxy",
            json={"name": tag},
            timeout=3.0,
        )
        if r.status_code in (200, 204):
            self.active_tag = tag
            self.store.data["selected_tag"] = tag
            self.store.save()
            return True
        return False

    def _probe_single_tag(self, clash_port: int, tag: str, test_url: str, timeout_ms: int) -> int:
        try:
            enc = quote(tag, safe="")
            r = httpx.get(
                f"http://127.0.0.1:{clash_port}/proxies/{enc}/delay",
                params={"url": test_url, "timeout": str(timeout_ms)},
                timeout=(timeout_ms / 1000.0) + 1.5,
            )
            if r.status_code == 200:
                delay = int(r.json().get("delay") or 0)
                return delay if delay > 0 else -1
        except Exception:
            pass
        return -1

    def ping_all_configs(
        self,
        *,
        timeout_ms: int = 4000,
        test_url: str = "https://www.gstatic.com/generate_204",
        tags: list[str] | None = None,
    ) -> dict[str, int]:
        """Test every outbound independently via Clash API without mutating active selector."""
        configs = self.parsed_configs()
        if not self.connected or not configs:
            return {}
        loaded_set = set(self._active_tags) if self._active_tags else {c.tag for c in configs if not c.needs_xray}
        target_tags = [t for t in (tags if tags is not None else [c.tag for c in configs]) if t in loaded_set]
        if not target_tags:
            return {}
        clash_port = int(self.store.get_setting("clash_api_port", 19090))

        results: dict[str, int] = {}
        with ThreadPoolExecutor(max_workers=min(6, len(target_tags))) as pool:
            futs = {
                pool.submit(self._probe_single_tag, clash_port, tag, test_url, timeout_ms): tag
                for tag in target_tags
            }
            for fut in as_completed(futs):
                tag = futs[fut]
                results[tag] = fut.result()
        if tags is None:
            self.latencies_ms = results
        else:
            self.latencies_ms.update(results)
        return results

    def test_all_and_connect_fastest(self, *, timeout_ms: int = 4500) -> dict[str, Any]:
        """Accurately test ALL configs in 2 passes (warmup + verification) and connect to the fastest."""
        configs = self.parsed_configs()
        if not configs:
            raise RuntimeError("هیچ کانفیگی یافت نشد. ابتدا روی «همگام‌سازی سرورها» بزنید.")

        self.testing_fastest = True
        self.last_error = ""
        try:
            if not self.connected:
                self.test_progress_msg = "در حال راه‌اندازی هسته برای تست دقیق همه کانفیگ‌ها..."
                self.connect(skip_auto_race=True)

            all_tags = list(self._active_tags) if self._active_tags else [c.tag for c in configs if not c.needs_xray]
            if not all_tags:
                raise RuntimeError("هیچ کانفیگ سازگار با هسته فعلی در دسترس نیست.")
            self.test_progress_msg = f"مرحله ۱/۲: تست اولیه {len(all_tags)} کانفیگ..."
            pass1 = self.ping_all_configs(
                timeout_ms=timeout_ms,
                test_url="https://www.gstatic.com/generate_204",
                tags=all_tags,
            )
            alive_tags = [t for t, ms in pass1.items() if ms > 0]
            if not alive_tags:
                self.latencies_ms = pass1
                raise RuntimeError("هیچ کانفیگ سالمی پاسخ نداد. اینترنت خود را بررسی کنید یا سرورها را همگام‌سازی کنید.")

            self.test_progress_msg = f"مرحله ۲/۲: تایید دقیق سرعت {len(alive_tags)} کانفیگ سالم..."
            pass2 = self.ping_all_configs(
                timeout_ms=timeout_ms,
                test_url="https://cp.cloudflare.com/generate_204",
                tags=alive_tags,
            )

            # Combine Pass 1 & Pass 2 for accurate latency ranking (prefer configs stable in both passes)
            final_latencies: dict[str, int] = dict(pass1)
            ranked: list[tuple[int, int, str]] = []
            for tag in alive_tags:
                m1 = pass1.get(tag, -1)
                m2 = pass2.get(tag, -1)
                if m1 > 0 and m2 > 0:
                    avg_ms = int(round((m1 + m2) / 2.0))
                    final_latencies[tag] = avg_ms
                    ranked.append((0, avg_ms, tag))  # tier 0: passed both probes
                elif m1 > 0:
                    final_latencies[tag] = m1
                    ranked.append((1, m1, tag))  # tier 1: passed 1 probe

            self.latencies_ms = final_latencies
            ranked.sort(key=lambda item: (item[0], item[1]))
            _, best_ms, best_tag = ranked[0]

            self.select_proxy(best_tag)
            return {
                "best_tag": best_tag,
                "best_latency_ms": best_ms,
                "tested_count": len(all_tags),
                "alive_count": len(alive_tags),
                "latencies_ms": final_latencies,
            }
        finally:
            self.testing_fastest = False
            self.test_progress_msg = ""

    def status(self) -> dict[str, Any]:
        if self.connected and self._proc is not None and self._proc.poll() is not None:
            with self._lock:
                self._stop_locked()
                self.last_error = "اتصال sing-box به صورت غیرمنتظره قطع شد."

        sb_bin = self.find_singbox_binary()
        return {
            "connected": self.connected,
            "connecting": self.connecting,
            "testing_fastest": self.testing_fastest,
            "test_progress_msg": self.test_progress_msg,
            "active_tag": self.active_tag,
            "connected_at_ms": self.connected_at_ms,
            "last_error": self.last_error,
            "latencies_ms": dict(self.latencies_ms),
            "system_proxy_active": self.proxy_manager.active,
            "proxy_note": self.proxy_note,
            "singbox_installed": sb_bin is not None,
            "singbox_path": str(sb_bin) if sb_bin else "",
            "xray_installed": self.find_xray_binary() is not None,
            "socks_port": int(self.store.get_setting("socks_port", 10808)),
            "mixed_port": int(self.store.get_setting("mixed_port", 10809)),
        }
