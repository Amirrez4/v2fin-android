from __future__ import annotations

import hashlib
import json
import os
import platform
import re
import subprocess
import uuid
from pathlib import Path
from typing import Any


def get_app_data_dir() -> Path:
    """Return platform-standard writable data directory on Windows, macOS, and Linux."""
    system = platform.system().lower()
    if system == "windows":
        base = Path(os.environ.get("APPDATA") or (Path.home() / "AppData" / "Roaming"))
        target = base / "V2FinDesktop"
    elif system == "darwin":
        target = Path.home() / "Library" / "Application Support" / "V2FinDesktop"
    else:
        xdg = os.environ.get("XDG_CONFIG_HOME")
        base = Path(xdg) if xdg else (Path.home() / ".config")
        target = base / "v2fin-desktop"
    target.mkdir(parents=True, exist_ok=True)
    return target


def get_stable_device_id() -> str:
    """Compute a stable, privacy-safe hardware-derived device ID for free-trial uniqueness."""
    sys_name = platform.system().lower()
    parts: list[str] = [platform.system(), platform.machine(), platform.node()]

    # Linux machine-id
    for mid_path in ("/etc/machine-id", "/var/lib/dbus/machine-id"):
        p = Path(mid_path)
        if p.is_file():
            try:
                val = p.read_text(encoding="utf-8").strip()
                if val:
                    parts.append(val)
                    break
            except OSError:
                pass

    # macOS IOPlatformUUID
    if sys_name == "darwin":
        try:
            out = subprocess.check_output(
                ["ioreg", "-rd1", "-c", "IOPlatformExpertDevice"],
                text=True,
                timeout=3,
            )
            match = re.search(r'"IOPlatformUUID"\s*=\s*"([^"]+)"', out)
            if match:
                parts.append(match.group(1))
        except Exception:
            pass

    # Windows MachineGuid
    if sys_name == "windows":
        try:
            import winreg  # type: ignore[import-not-found]

            with winreg.OpenKey(
                winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Cryptography"
            ) as key:
                guid, _ = winreg.QueryValueEx(key, "MachineGuid")
                if guid:
                    parts.append(str(guid))
        except Exception:
            pass

    parts.append(str(uuid.getnode()))
    raw = "|".join(parts)
    return hashlib.sha256(f"v2fin-desktop:{raw}".encode("utf-8")).hexdigest()[:32]


class LocalStore:
    """JSON-backed persistence for auth session, synced configs, settings, and bootstrap cache."""

    def __init__(self, data_dir: Path | None = None) -> None:
        self.data_dir = data_dir or get_app_data_dir()
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.state_file = self.data_dir / "state.json"
        self._data: dict[str, Any] = self._load()

    def _default_state(self) -> dict[str, Any]:
        baked_key = ""
        try:
            from v2fin_desktop._build_config import DEFAULT_BOOTSTRAP_KEY_HEX  # type: ignore[import-not-found]
            baked_key = str(DEFAULT_BOOTSTRAP_KEY_HEX or "").strip()
        except Exception:
            baked_key = ""
        return {
            "access_token": "",
            "account": None,
            "configs": [],
            "iran_bypass_domains": [],
            "operator_hints": {},
            "selected_tag": "",
            "trial_verify_deadline_ms": 0,
            "trial_bot_url": "",
            "last_sync_at_ms": 0,
            "settings": {
                "api_base_url": os.environ.get("V2FIN_API_BASE_URL", "https://tarazyar.top"),
                "bootstrap_key_hex": os.environ.get("V2FIN_BOOTSTRAP_KEY_HEX", baked_key),
                "socks_port": 10808,
                "mixed_port": 10809,
                "clash_api_port": 19090,
                "system_proxy_enabled": True,
                "iran_bypass_enabled": True,
                "theme": "dark",
            },
            "bootstrap_cache": {
                "ips": [],
                "base_urls": [],
                "updated_at_ms": 0,
            },
        }

    def _load(self) -> dict[str, Any]:
        defaults = self._default_state()
        if not self.state_file.is_file():
            return defaults
        try:
            loaded = json.loads(self.state_file.read_text(encoding="utf-8"))
            if not isinstance(loaded, dict):
                return defaults
            for key, val in defaults.items():
                if key not in loaded:
                    loaded[key] = val
                elif isinstance(val, dict) and isinstance(loaded[key], dict):
                    for sub_k, sub_v in val.items():
                        loaded[key].setdefault(sub_k, sub_v)
            return loaded
        except Exception:
            return defaults

    @property
    def data(self) -> dict[str, Any]:
        return self._data

    def save(self) -> None:
        tmp = self.state_file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._data, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp.replace(self.state_file)

    def get_setting(self, key: str, default: Any = None) -> Any:
        return self._data.get("settings", {}).get(key, default)

    def update_settings(self, updates: dict[str, Any]) -> dict[str, Any]:
        settings = self._data.setdefault("settings", {})
        for k, v in updates.items():
            settings[k] = v
        self.save()
        return settings

    def clear_auth(self) -> None:
        self._data["access_token"] = ""
        self._data["account"] = None
        self._data["configs"] = []
        self._data["selected_tag"] = ""
        self._data["trial_verify_deadline_ms"] = 0
        self._data["trial_bot_url"] = ""
        self.save()
