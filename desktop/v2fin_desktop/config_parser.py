from __future__ import annotations

import base64
import ipaddress
import json
import re
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import parse_qs, unquote, urlparse


@dataclass
class ParsedConfig:
    tag: str
    protocol: str
    server: str
    port: int
    raw_uri: str
    outbound: dict[str, Any]
    needs_xray: bool = False
    xray_meta: dict[str, Any] = field(default_factory=dict)


def parse_singbox_version(version_output: str) -> tuple[int, int, int]:
    """Parse `sing-box version` output into (major, minor, patch); defaults to (1, 13, 0)."""
    m = re.search(r"version\s+v?(\d+)\.(\d+)\.(\d+)", version_output or "", flags=re.IGNORECASE)
    if not m:
        return (1, 13, 0)
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)))


def _is_ip_literal(host: str) -> bool:
    clean = host.strip().strip("[]")
    try:
        ipaddress.ip_address(clean)
        return True
    except ValueError:
        return False


def _b64_decode_padded(raw: str) -> bytes:
    cleaned = raw.strip().replace("-", "+").replace("_", "/")
    pad = (-len(cleaned)) % 4
    return base64.b64decode(cleaned + ("=" * pad))


def _sanitize_tag(name: str, fallback: str, used: set[str]) -> str:
    base = unquote(name or "").strip() or fallback
    base = re.sub(r"[\r\n\t]+", " ", base)[:64].strip() or fallback
    candidate = base
    idx = 2
    while candidate in used:
        candidate = f"{base} #{idx}"
        idx += 1
    used.add(candidate)
    return candidate


def _q(params: dict[str, list[str]], key: str, default: str = "") -> str:
    vals = params.get(key)
    return vals[0] if vals else default


def _build_tls(params: dict[str, list[str]], server: str, default_enabled: bool = False) -> dict[str, Any] | None:
    sec = _q(params, "security").lower()
    enabled = default_enabled or sec in ("tls", "reality", "xtls")
    if not enabled:
        return None
    sni = _q(params, "sni") or _q(params, "peer") or ("" if _is_ip_literal(server) else server)
    tls: dict[str, Any] = {"enabled": True}
    if sni and not _is_ip_literal(sni):
        tls["server_name"] = sni
    if _q(params, "allowInsecure") in ("1", "true") or _q(params, "insecure") in ("1", "true"):
        tls["insecure"] = True
    alpn_raw = _q(params, "alpn")
    if alpn_raw:
        tls["alpn"] = [a.strip() for a in alpn_raw.split(",") if a.strip()]
    fp = _q(params, "fp")
    if fp:
        tls["utls"] = {"enabled": True, "fingerprint": fp}
    if sec == "reality":
        tls["reality"] = {
            "enabled": True,
            "public_key": _q(params, "pbk"),
            "short_id": _q(params, "sid"),
        }
        if "utls" not in tls:
            tls["utls"] = {"enabled": True, "fingerprint": "chrome"}
    return tls


def _build_transport(params: dict[str, list[str]]) -> dict[str, Any] | None:
    net = (_q(params, "type") or _q(params, "net") or "tcp").lower()
    if net == "ws":
        t: dict[str, Any] = {"type": "ws", "path": _q(params, "path", "/")}
        host = _q(params, "host")
        if host:
            t["headers"] = {"Host": host}
        return t
    if net == "grpc":
        return {"type": "grpc", "service_name": _q(params, "serviceName") or _q(params, "path")}
    if net == "httpupgrade":
        t = {"type": "httpupgrade", "path": _q(params, "path", "/")}
        host = _q(params, "host")
        if host:
            t["host"] = host
        return t
    if net in ("h2", "http"):
        t = {"type": "http", "path": _q(params, "path", "/")}
        host = _q(params, "host")
        if host:
            t["host"] = [h.strip() for h in host.split(",") if h.strip()]
        return t
    return None


def parse_single_uri(uri: str, used_tags: set[str]) -> ParsedConfig | None:
    uri = uri.strip()
    if not uri or "://" not in uri:
        return None
    scheme = uri.split("://", 1)[0].lower()

    try:
        if scheme == "vless":
            u = urlparse(uri)
            params = parse_qs(u.query)
            server = u.hostname or ""
            port = u.port or 443
            if not server:
                return None
            tag = _sanitize_tag(u.fragment, f"VLESS-{server}", used_tags)
            out: dict[str, Any] = {
                "type": "vless",
                "tag": tag,
                "server": server,
                "server_port": port,
                "uuid": unquote(u.username or ""),
            }
            flow = _q(params, "flow")
            if flow:
                out["flow"] = flow
            tls = _build_tls(params, server)
            if tls:
                out["tls"] = tls
            net_type = (_q(params, "type") or _q(params, "net") or "tcp").lower()
            encryption = (_q(params, "encryption") or "none").strip()
            header_type = (_q(params, "headerType") or "").lower()
            needs_xray = net_type == "xhttp" or (encryption != "" and encryption.lower() != "none")
            xray_meta: dict[str, Any] = {}
            if needs_xray:
                xray_meta = {
                    "type": net_type,
                    "encryption": encryption or "none",
                    "header_type": header_type,
                    "host": _q(params, "host"),
                    "path": _q(params, "path", "/"),
                    "mode": _q(params, "mode", "auto"),
                    "security": _q(params, "security", "none").lower(),
                    "sni": _q(params, "sni") or _q(params, "peer"),
                    "fp": _q(params, "fp", "chrome"),
                    "alpn": _q(params, "alpn"),
                    "pbk": _q(params, "pbk"),
                    "sid": _q(params, "sid"),
                    "spx": _q(params, "spx", "/"),
                    "insecure": _q(params, "insecure") in ("1", "true") or _q(params, "allowInsecure") in ("1", "true"),
                }
            else:
                tr = _build_transport(params)
                if tr:
                    out["transport"] = tr
            return ParsedConfig(
                tag=tag,
                protocol="vless",
                server=server,
                port=port,
                raw_uri=uri,
                outbound=out,
                needs_xray=needs_xray,
                xray_meta=xray_meta,
            )

        if scheme == "trojan":
            u = urlparse(uri)
            params = parse_qs(u.query)
            server = u.hostname or ""
            port = u.port or 443
            if not server:
                return None
            tag = _sanitize_tag(u.fragment, f"Trojan-{server}", used_tags)
            out = {
                "type": "trojan",
                "tag": tag,
                "server": server,
                "server_port": port,
                "password": unquote(u.username or ""),
            }
            tls = _build_tls(params, server, default_enabled=True)
            if tls:
                out["tls"] = tls
            tr = _build_transport(params)
            if tr:
                out["transport"] = tr
            return ParsedConfig(tag=tag, protocol="trojan", server=server, port=port, raw_uri=uri, outbound=out)

        if scheme in ("hysteria2", "hy2"):
            u = urlparse(uri)
            params = parse_qs(u.query)
            server = u.hostname or ""
            port = u.port or 443
            if not server:
                return None
            tag = _sanitize_tag(u.fragment, f"Hysteria2-{server}", used_tags)
            password = unquote(u.username or "")
            if u.password:
                password = f"{password}:{unquote(u.password)}"
            out = {
                "type": "hysteria2",
                "tag": tag,
                "server": server,
                "password": password,
            }
            # Hysteria2 port hopping (sing-box v1.11.4 requires colon-delimited server_ports, omitting server_port)
            mport = _q(params, "mport").strip()
            valid_ranges: list[str] = []
            if mport:
                for token in mport.split(","):
                    token = token.strip()
                    m = re.fullmatch(r"(\d{1,5})-(\d{1,5})", token)
                    if m:
                        lo, hi = int(m.group(1)), int(m.group(2))
                        if 1 <= lo < hi <= 65535:
                            valid_ranges.append(f"{lo}:{hi}")
            if valid_ranges:
                out["server_ports"] = valid_ranges
                hop = _q(params, "hop_interval") or _q(params, "hop") or "30s"
                out["hop_interval"] = f"{hop}s" if hop.isdigit() else hop
            else:
                out["server_port"] = port

            obfs = _q(params, "obfs")
            obfs_pw = _q(params, "obfs-password")
            if obfs == "salamander" and obfs_pw:
                out["obfs"] = {"type": "salamander", "password": obfs_pw}

            tls = _build_tls(params, server, default_enabled=True) or {"enabled": True}
            if "alpn" not in tls:
                tls["alpn"] = ["h3"]
            out["tls"] = tls
            return ParsedConfig(tag=tag, protocol="hysteria2", server=server, port=port, raw_uri=uri, outbound=out)

        if scheme == "vmess":
            raw_json = _b64_decode_padded(uri[len("vmess://"):]).decode("utf-8", errors="replace")
            obj = json.loads(raw_json)
            server = str(obj.get("add") or "").strip()
            port = int(obj.get("port") or 443)
            if not server:
                return None
            tag = _sanitize_tag(str(obj.get("ps") or ""), f"VMess-{server}", used_tags)
            out = {
                "type": "vmess",
                "tag": tag,
                "server": server,
                "server_port": port,
                "uuid": str(obj.get("id") or ""),
                "security": str(obj.get("scy") or "auto"),
                "alter_id": int(obj.get("aid") or 0),
            }
            if str(obj.get("tls") or "").lower() == "tls":
                sni = str(obj.get("sni") or obj.get("host") or "")
                tls: dict[str, Any] = {"enabled": True}
                if sni and not _is_ip_literal(sni):
                    tls["server_name"] = sni
                out["tls"] = tls
            net = str(obj.get("net") or "tcp").lower()
            if net == "ws":
                ws: dict[str, Any] = {"type": "ws", "path": str(obj.get("path") or "/")}
                if obj.get("host"):
                    ws["headers"] = {"Host": str(obj["host"])}
                out["transport"] = ws
            elif net == "grpc":
                out["transport"] = {"type": "grpc", "service_name": str(obj.get("path") or "")}
            return ParsedConfig(tag=tag, protocol="vmess", server=server, port=port, raw_uri=uri, outbound=out)

        if scheme == "ss":
            u = urlparse(uri)
            server = u.hostname or ""
            port = u.port or 8388
            method = ""
            password = ""
            if u.username and u.password:
                method = unquote(u.username)
                password = unquote(u.password)
            elif u.username:
                decoded = _b64_decode_padded(unquote(u.username)).decode("utf-8", errors="replace")
                if ":" in decoded:
                    method, password = decoded.split(":", 1)
            if not server or not method:
                return None
            tag = _sanitize_tag(u.fragment, f"SS-{server}", used_tags)
            out = {
                "type": "shadowsocks",
                "tag": tag,
                "server": server,
                "server_port": port,
                "method": method,
                "password": password,
            }
            return ParsedConfig(tag=tag, protocol="shadowsocks", server=server, port=port, raw_uri=uri, outbound=out)
    except Exception:
        return None
    return None


def parse_config_uris(uris: list[str]) -> list[ParsedConfig]:
    used: set[str] = set()
    parsed: list[ParsedConfig] = []
    for raw in uris:
        cfg = parse_single_uri(raw, used)
        if cfg is not None:
            parsed.append(cfg)
    return parsed


def generate_singbox_config(
    configs: list[ParsedConfig],
    *,
    socks_port: int = 10808,
    mixed_port: int = 10809,
    clash_api_port: int = 19090,
    default_tag: str = "",
    iran_bypass_enabled: bool = True,
    iran_bypass_domains: list[str] | None = None,
    modern_schema: bool = True,
    xray_port_map: dict[str, int] | None = None,
) -> dict[str, Any]:
    """Generate a complete sing-box desktop config supporting both 1.12+/1.13+ (modern) and 1.11.x (legacy)."""
    if not configs:
        raise ValueError("No valid proxy configurations available")

    xmap = xray_port_map or {}
    outbound_list: list[dict[str, Any]] = []
    tags: list[str] = []
    for c in configs:
        if c.needs_xray:
            sidecar_port = xmap.get(c.tag)
            if sidecar_port is None:
                continue
            outbound_list.append({
                "type": "socks",
                "tag": c.tag,
                "server": "127.0.0.1",
                "server_port": int(sidecar_port),
                "version": "5",
            })
            tags.append(c.tag)
        else:
            outbound_list.append(c.outbound)
            tags.append(c.tag)

    if not tags:
        raise ValueError("No sing-box compatible proxy configurations available (install xray sidecar for XHTTP/PQ-HTTP)")

    chosen = default_tag if default_tag in tags else tags[0]

    selector = {
        "type": "selector",
        "tag": "proxy",
        "outbounds": tags,
        "default": chosen,
        "interrupt_exist_connections": True,
    }

    bypass_suffixes = [".ir"]
    for d in (iran_bypass_domains or []):
        clean = d.strip().lstrip(".")
        if clean and clean not in bypass_suffixes:
            bypass_suffixes.append(clean)

    if modern_schema:
        outbounds: list[dict[str, Any]] = [selector] + outbound_list + [
            {"type": "direct", "tag": "direct"},
        ]
        rules: list[dict[str, Any]] = [
            {"action": "sniff"},
            {"protocol": "dns", "action": "hijack-dns"},
            {"ip_is_private": True, "outbound": "direct"},
        ]
        if iran_bypass_enabled:
            rules.append({"domain_suffix": bypass_suffixes, "outbound": "direct"})
        dns_block: dict[str, Any] = {
            "servers": [
                {
                    "type": "https",
                    "tag": "remote",
                    "server": "1.1.1.1",
                    "server_port": 443,
                    "path": "/dns-query",
                    "detour": "proxy",
                },
                {
                    "type": "udp",
                    "tag": "local",
                    "server": "223.5.5.5",
                },
            ],
            "rules": [
                {"domain_suffix": bypass_suffixes if iran_bypass_enabled else [".ir"], "server": "local"},
            ],
            "final": "remote",
            "strategy": "prefer_ipv4",
        }
        route_block: dict[str, Any] = {
            "rules": rules,
            "final": "proxy",
            "auto_detect_interface": True,
            "default_domain_resolver": {"server": "local"},
        }
    else:
        outbounds = [selector] + outbound_list + [
            {"type": "direct", "tag": "direct"},
            {"type": "block", "tag": "block"},
            {"type": "dns", "tag": "dns-out"},
        ]
        rules = [
            {"protocol": "dns", "outbound": "dns-out"},
            {"ip_is_private": True, "outbound": "direct"},
        ]
        if iran_bypass_enabled:
            rules.append({"domain_suffix": bypass_suffixes, "outbound": "direct"})
        dns_block = {
            "servers": [
                {"tag": "remote", "address": "https://1.1.1.1/dns-query", "detour": "proxy"},
                {"tag": "local", "address": "223.5.5.5", "detour": "direct"},
            ],
            "rules": [
                {"outbound": "any", "server": "local"},
                {"domain_suffix": [".ir"], "server": "local"},
            ],
            "final": "remote",
            "strategy": "prefer_ipv4",
        }
        route_block = {
            "rules": rules,
            "final": "proxy",
            "auto_detect_interface": True,
        }

    return {
        "log": {"level": "info", "timestamp": True},
        "dns": dns_block,
        "inbounds": [
            {
                "type": "socks",
                "tag": "socks-in",
                "listen": "127.0.0.1",
                "listen_port": socks_port,
            },
            {
                "type": "mixed",
                "tag": "mixed-in",
                "listen": "127.0.0.1",
                "listen_port": mixed_port,
            },
        ],
        "outbounds": outbounds,
        "route": route_block,
        "experimental": {
            "clash_api": {
                "external_controller": f"127.0.0.1:{clash_api_port}",
                "secret": "",
            }
        },
    }
