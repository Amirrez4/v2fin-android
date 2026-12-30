from __future__ import annotations

import platform
import shutil
import subprocess
from dataclasses import dataclass


@dataclass
class ProxyState:
    enabled: bool = False
    host: str = "127.0.0.1"
    port: int = 10809
    platform_name: str = ""
    note: str = ""


class SystemProxyManager:
    """Cross-platform System Proxy setter & clean restorer for Windows, macOS, and Linux."""

    def __init__(self) -> None:
        self.system = platform.system().lower()
        self.active = False
        self._win_prev: dict[str, object] | None = None
        self._gnome_prev_mode: str | None = None
        self._macos_services: list[str] = []

    def enable(self, host: str = "127.0.0.1", port: int = 10809) -> ProxyState:
        if self.system == "windows":
            return self._enable_windows(host, port)
        if self.system == "darwin":
            return self._enable_macos(host, port)
        if self.system == "linux":
            return self._enable_linux(host, port)
        return ProxyState(
            enabled=False,
            host=host,
            port=port,
            platform_name=self.system,
            note=f"Set proxy manually to {host}:{port}",
        )

    def disable(self) -> ProxyState:
        if self.system == "windows":
            return self._disable_windows()
        if self.system == "darwin":
            return self._disable_macos()
        if self.system == "linux":
            return self._disable_linux()
        self.active = False
        return ProxyState(enabled=False, platform_name=self.system)

    # --- Windows (HKCU Internet Settings + WinINet notification) ---

    def _enable_windows(self, host: str, port: int) -> ProxyState:
        try:
            import ctypes
            import winreg  # type: ignore[import-not-found]

            key_path = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings"
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path, 0, winreg.KEY_ALL_ACCESS) as key:
                if self._win_prev is None:
                    self._win_prev = {}
                    for name in ("ProxyEnable", "ProxyServer", "ProxyOverride"):
                        try:
                            self._win_prev[name] = winreg.QueryValueEx(key, name)[0]
                        except FileNotFoundError:
                            self._win_prev[name] = None
                winreg.SetValueEx(key, "ProxyEnable", 0, winreg.REG_DWORD, 1)
                winreg.SetValueEx(key, "ProxyServer", 0, winreg.REG_SZ, f"{host}:{port}")
                winreg.SetValueEx(
                    key,
                    "ProxyOverride",
                    0,
                    winreg.REG_SZ,
                    "localhost;127.*;10.*;172.16.*;192.168.*;*.ir;<local>",
                )
            self._notify_wininet(ctypes)
            self.active = True
            return ProxyState(enabled=True, host=host, port=port, platform_name="windows", note="Windows System Proxy فعال شد")
        except Exception as exc:
            return ProxyState(enabled=False, host=host, port=port, platform_name="windows", note=str(exc))

    def _disable_windows(self) -> ProxyState:
        try:
            import ctypes
            import winreg  # type: ignore[import-not-found]

            key_path = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings"
            with winreg.OpenKey(winreg.HKEY_CURRENT_USER, key_path, 0, winreg.KEY_ALL_ACCESS) as key:
                prev = self._win_prev or {}
                prev_enable = int(prev.get("ProxyEnable") or 0)
                winreg.SetValueEx(key, "ProxyEnable", 0, winreg.REG_DWORD, prev_enable)
                if prev.get("ProxyServer") is not None:
                    winreg.SetValueEx(key, "ProxyServer", 0, winreg.REG_SZ, str(prev["ProxyServer"]))
                if prev.get("ProxyOverride") is not None:
                    winreg.SetValueEx(key, "ProxyOverride", 0, winreg.REG_SZ, str(prev["ProxyOverride"]))
            self._notify_wininet(ctypes)
            self.active = False
            self._win_prev = None
            return ProxyState(enabled=False, platform_name="windows", note="Windows System Proxy غیرفعال شد")
        except Exception as exc:
            self.active = False
            return ProxyState(enabled=False, platform_name="windows", note=str(exc))

    @staticmethod
    def _notify_wininet(ctypes_mod: object) -> None:
        try:
            wininet = ctypes_mod.windll.Wininet  # type: ignore[attr-defined]
            wininet.InternetSetOptionW(0, 39, 0, 0)  # INTERNET_OPTION_SETTINGS_CHANGED
            wininet.InternetSetOptionW(0, 37, 0, 0)  # INTERNET_OPTION_REFRESH
        except Exception:
            pass

    # --- macOS (networksetup for active Wi-Fi / Ethernet services) ---

    @staticmethod
    def _list_macos_services() -> list[str]:
        if not shutil.which("networksetup"):
            return []
        try:
            out = subprocess.check_output(
                ["networksetup", "-listallnetworkservices"],
                text=True,
                timeout=4,
            )
            services: list[str] = []
            for line in out.splitlines():
                line = line.strip()
                if not line or line.startswith("An asterisk") or line.startswith("*"):
                    continue
                services.append(line)
            return services
        except Exception:
            return []

    def _enable_macos(self, host: str, port: int) -> ProxyState:
        services = self._list_macos_services()
        if not services:
            return ProxyState(
                enabled=False,
                host=host,
                port=port,
                platform_name="darwin",
                note=f"پروکسی محلی روی {host}:{port} آماده است (تنظیم دستی macOS)",
            )
        applied: list[str] = []
        for svc in services:
            try:
                cmds = [
                    ["networksetup", "-setwebproxy", svc, host, str(port)],
                    ["networksetup", "-setsecurewebproxy", svc, host, str(port)],
                    ["networksetup", "-setsocksfirewallproxy", svc, host, str(port)],
                    ["networksetup", "-setwebproxystate", svc, "on"],
                    ["networksetup", "-setsecurewebproxystate", svc, "on"],
                    ["networksetup", "-setsocksfirewallproxystate", svc, "on"],
                    [
                        "networksetup",
                        "-setproxybypassdomains",
                        svc,
                        "localhost",
                        "127.0.0.1",
                        "*.local",
                        "*.ir",
                    ],
                ]
                for cmd in cmds:
                    subprocess.run(cmd, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=3)
                applied.append(svc)
            except Exception:
                continue
        self._macos_services = applied
        self.active = bool(applied)
        note = (
            f"macOS System Proxy فعال شد ({', '.join(applied[:2])})"
            if applied
            else f"پروکسی محلی روی {host}:{port} آماده است"
        )
        return ProxyState(enabled=self.active, host=host, port=port, platform_name="darwin", note=note)

    def _disable_macos(self) -> ProxyState:
        targets = self._macos_services or self._list_macos_services()
        for svc in targets:
            for flag in ("-setwebproxystate", "-setsecurewebproxystate", "-setsocksfirewallproxystate"):
                try:
                    subprocess.run(
                        ["networksetup", flag, svc, "off"],
                        check=False,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                        timeout=3,
                    )
                except Exception:
                    pass
        self._macos_services = []
        self.active = False
        return ProxyState(enabled=False, platform_name="darwin", note="macOS System Proxy غیرفعال شد")

    # --- Linux (GNOME gsettings + KDE kwriteconfig5/6) ---

    def _enable_linux(self, host: str, port: int) -> ProxyState:
        notes: list[str] = []
        if shutil.which("gsettings"):
            try:
                if self._gnome_prev_mode is None:
                    out = subprocess.check_output(
                        ["gsettings", "get", "org.gnome.system.proxy", "mode"],
                        text=True,
                        timeout=3,
                    ).strip().strip("'")
                    self._gnome_prev_mode = out
                cmds = [
                    ["gsettings", "set", "org.gnome.system.proxy", "mode", "manual"],
                    ["gsettings", "set", "org.gnome.system.proxy.http", "host", host],
                    ["gsettings", "set", "org.gnome.system.proxy.http", "port", str(port)],
                    ["gsettings", "set", "org.gnome.system.proxy.https", "host", host],
                    ["gsettings", "set", "org.gnome.system.proxy.https", "port", str(port)],
                    ["gsettings", "set", "org.gnome.system.proxy.socks", "host", host],
                    ["gsettings", "set", "org.gnome.system.proxy.socks", "port", str(port)],
                ]
                for cmd in cmds:
                    subprocess.run(cmd, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=3)
                notes.append("GNOME Proxy فعال شد")
            except Exception:
                pass

        kwrite = shutil.which("kwriteconfig6") or shutil.which("kwriteconfig5")
        if kwrite:
            try:
                for key, val in (
                    ("ProxyType", "1"),
                    ("httpProxy", f"http://{host} {port}"),
                    ("httpsProxy", f"http://{host} {port}"),
                    ("socksProxy", f"socks://{host} {port}"),
                ):
                    subprocess.run(
                        [kwrite, "--file", "kioslaverc", "--group", "Proxy Settings", "--key", key, val],
                        check=False,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                        timeout=3,
                    )
                notes.append("KDE Proxy فعال شد")
            except Exception:
                pass

        self.active = True
        note = " · ".join(notes) if notes else f"پروکسی محلی روی {host}:{port} آماده است"
        return ProxyState(enabled=True, host=host, port=port, platform_name="linux", note=note)

    def _disable_linux(self) -> ProxyState:
        if shutil.which("gsettings"):
            try:
                prev = self._gnome_prev_mode or "none"
                subprocess.run(
                    ["gsettings", "set", "org.gnome.system.proxy", "mode", prev],
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=3,
                )
            except Exception:
                pass
        kwrite = shutil.which("kwriteconfig6") or shutil.which("kwriteconfig5")
        if kwrite:
            try:
                subprocess.run(
                    [kwrite, "--file", "kioslaverc", "--group", "Proxy Settings", "--key", "ProxyType", "0"],
                    check=False,
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=3,
                )
            except Exception:
                pass
        self.active = False
        self._gnome_prev_mode = None
        return ProxyState(enabled=False, platform_name="linux", note="System Proxy لینوکس غیرفعال شد")
