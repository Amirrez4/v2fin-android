"""Automated unit and integration tests for V2Fin Desktop core modules."""

from __future__ import annotations

import base64
import json
import os
import tempfile
import threading
import unittest
from pathlib import Path
from urllib.request import Request, urlopen

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from v2fin_desktop.bootstrap import BootstrapPayload, decrypt_bootstrap_token, is_valid_safe_ip, select_freshest_payload
from v2fin_desktop.config_parser import generate_singbox_config, parse_config_uris, parse_singbox_version
from v2fin_desktop.local_server import DesktopController, create_local_server
from v2fin_desktop.storage import LocalStore


class TestConfigParser(unittest.TestCase):
    def test_parse_all_supported_protocols_and_generate_singbox(self) -> None:
        vmess_obj = {
            "v": "2",
            "ps": "Finland-VMess",
            "add": "185.178.35.169",
            "port": "443",
            "id": "11111111-1111-1111-1111-111111111111",
            "aid": "0",
            "net": "ws",
            "path": "/ws",
            "host": "cdn.example.com",
            "tls": "tls",
            "sni": "cdn.example.com",
        }
        vmess_b64 = base64.b64encode(json.dumps(vmess_obj).encode("utf-8")).decode("ascii")
        ss_userinfo = base64.urlsafe_b64encode(b"aes-256-gcm:secretpass").decode("ascii").rstrip("=")

        uris = [
            "vless://22222222-2222-2222-2222-222222222222@185.178.35.169:443"
            "?encryption=none&security=reality&sni=www.google.com&fp=chrome"
            "&pbk=PUBLICKEY123&sid=abcd&type=tcp&flow=xtls-rprx-vision#Finland-Reality",
            "trojan://trojanpass@185.178.35.169:8443?security=tls&sni=tarazyar.top&type=ws&path=%2Ftj#Finland-Trojan",
            f"vmess://{vmess_b64}",
            f"ss://{ss_userinfo}@185.178.35.169:8388#Finland-SS",
            "hysteria2://hy2pass@185.178.35.169:443?sni=tarazyar.top&insecure=1&mport=20000-20500,30000-30100#Finland-Hy2",
        ]

        parsed = parse_config_uris(uris)
        self.assertEqual(len(parsed), 5)
        by_proto = {p.protocol: p for p in parsed}
        self.assertIn("vless", by_proto)
        self.assertIn("trojan", by_proto)
        self.assertIn("vmess", by_proto)
        self.assertIn("shadowsocks", by_proto)
        self.assertIn("hysteria2", by_proto)

        hy2 = by_proto["hysteria2"].outbound
        self.assertEqual(hy2.get("server_ports"), ["20000:20500", "30000:30100"])

        cfg = generate_singbox_config(
            parsed,
            socks_port=10808,
            mixed_port=10809,
            clash_api_port=19090,
            default_tag=parsed[0].tag,
            iran_bypass_enabled=True,
            iran_bypass_domains=["digikala.com"],
        )
        self.assertEqual(cfg["experimental"]["clash_api"]["external_controller"], "127.0.0.1:19090")
        inbound_types = {inb["type"] for inb in cfg["inbounds"]}
        self.assertEqual(inbound_types, {"socks", "mixed"})
        selector = next(o for o in cfg["outbounds"] if o.get("tag") == "proxy")
        self.assertEqual(selector["type"], "selector")
        self.assertEqual(len(selector["outbounds"]), 5)
        self.assertEqual(selector["default"], parsed[0].tag)

        # Verify sing-box 1.12+/1.13+ modern DNS & route schema (no legacy address/dns-out/outbound:any)
        for srv in cfg["dns"]["servers"]:
            self.assertIn("type", srv)
            self.assertNotIn("address", srv)
        self.assertEqual(cfg["route"].get("default_domain_resolver"), {"server": "local"})
        self.assertFalse(any(o.get("type") == "dns" for o in cfg["outbounds"]))
        self.assertFalse(any(r.get("outbound") == "any" for r in cfg["dns"]["rules"]))
        self.assertTrue(any(r.get("action") == "hijack-dns" for r in cfg["route"]["rules"]))

        # Verify legacy 1.11.x schema still works when requested
        legacy = generate_singbox_config(parsed, modern_schema=False)
        self.assertTrue(all("address" in s for s in legacy["dns"]["servers"]))
        self.assertTrue(any(o.get("type") == "dns" for o in legacy["outbounds"]))

    def test_vless_pq_http_and_xhttp_sidecar_handling(self) -> None:
        uris = [
            "vless://22222222-2222-2222-2222-222222222222@185.178.34.72:443"
            "?encryption=none&security=reality&sni=www.google.com&fp=chrome"
            "&pbk=PUBLICKEY123&sid=abcd&type=tcp&flow=xtls-rprx-vision#REALITY-443",
            "vless://22222222-2222-2222-2222-222222222222@185.178.34.72:8880"
            "?encryption=mlkem768x25519plus.random.0rtt.100-111-1111.abc&security=none"
            "&type=tcp&headerType=http&host=hetzner.com&path=%2F#VLESS-PQ-HTTP",
            "vless://22222222-2222-2222-2222-222222222222@185.178.34.72:6443"
            "?encryption=none&security=reality&sni=www.google.com&fp=chrome"
            "&pbk=PUBLICKEY123&sid=abcd&type=xhttp&path=%2Fxh&mode=stream-one#XHTTP-REALITY",
        ]
        parsed = parse_config_uris(uris)
        self.assertEqual(len(parsed), 3)
        by_tag = {p.tag: p for p in parsed}
        self.assertFalse(by_tag["REALITY-443"].needs_xray)
        self.assertTrue(by_tag["VLESS-PQ-HTTP"].needs_xray)
        self.assertTrue(by_tag["XHTTP-REALITY"].needs_xray)

        # Without sidecar ports: only REALITY-443 included (sing-box never crashes)
        cfg_no_xray = generate_singbox_config(parsed)
        sel1 = next(o for o in cfg_no_xray["outbounds"] if o.get("tag") == "proxy")
        self.assertEqual(sel1["outbounds"], ["REALITY-443"])

        # With sidecar ports: all 3 included as socks wrappers
        cfg_xray = generate_singbox_config(
            parsed,
            xray_port_map={"VLESS-PQ-HTTP": 21100, "XHTTP-REALITY": 21101},
        )
        sel2 = next(o for o in cfg_xray["outbounds"] if o.get("tag") == "proxy")
        self.assertEqual(len(sel2["outbounds"]), 3)

    def test_parse_singbox_version(self) -> None:
        self.assertEqual(parse_singbox_version("sing-box version 1.13.19"), (1, 13, 19))
        self.assertEqual(parse_singbox_version("sing-box version 1.11.4"), (1, 11, 4))
        self.assertTrue(parse_singbox_version("sing-box version 1.13.19") >= (1, 12, 0))
        self.assertFalse(parse_singbox_version("sing-box version 1.11.4") >= (1, 12, 0))

    def test_select_freshest_bootstrap_payload(self) -> None:
        stale = BootstrapPayload(1, ["13.140.86.122"], [], ["https://13.140.86.122"], 1000)
        fresh = BootstrapPayload(1, ["185.178.34.72"], [], ["https://185.178.34.72"], 2000)
        picked = select_freshest_payload([stale, fresh])
        assert picked is not None
        self.assertEqual(picked.api_ips, ["185.178.34.72"])


class TestBootstrapCrypto(unittest.TestCase):
    def test_valid_safe_ip_filter(self) -> None:
        self.assertTrue(is_valid_safe_ip("185.178.35.169"))
        self.assertFalse(is_valid_safe_ip("10.10.34.35"))
        self.assertFalse(is_valid_safe_ip("127.0.0.1"))
        self.assertFalse(is_valid_safe_ip("0.0.0.0"))
        self.assertFalse(is_valid_safe_ip("169.254.1.1"))
        self.assertFalse(is_valid_safe_ip("not-an-ip"))

    def test_aes_gcm_round_trip(self) -> None:
        key = os.urandom(32)
        key_hex = key.hex()
        nonce = os.urandom(12)
        payload = {
            "version": 2,
            "api_ips": ["185.178.35.169", "10.10.34.35", "127.0.0.1"],
            "api_ipv6": [],
            "api_base_urls": ["https://tarazyar.top"],
            "updated_at": 1735430000,
        }
        ciphertext = AESGCM(key).encrypt(nonce, json.dumps(payload).encode("utf-8"), None)
        token = base64.b64encode(nonce + ciphertext).decode("ascii")

        decoded = decrypt_bootstrap_token(token, key_hex)
        self.assertIsNotNone(decoded)
        assert decoded is not None
        self.assertEqual(decoded.api_ips, ["185.178.35.169"])
        self.assertEqual(decoded.api_base_urls, ["https://tarazyar.top"])
        self.assertEqual(decoded.version, 2)
        self.assertEqual(decoded.updated_at, 1735430000)

        # Wrong key must return None
        wrong_key_hex = os.urandom(32).hex()
        self.assertIsNone(decrypt_bootstrap_token(token, wrong_key_hex))


class TestLocalStoreAndHttpServer(unittest.TestCase):
    def test_store_persistence_and_clear_auth(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            data_dir = Path(tmp)
            store = LocalStore(data_dir)
            store.data["access_token"] = "tok_abc"
            store.data["account"] = {"email": "user1"}
            store.save()

            reloaded = LocalStore(data_dir)
            self.assertEqual(reloaded.data["access_token"], "tok_abc")
            self.assertEqual(reloaded.data["account"], {"email": "user1"})

            reloaded.clear_auth()
            self.assertEqual(reloaded.data["access_token"], "")
            self.assertIsNone(reloaded.data["account"])

    def test_local_http_server_ui_and_api(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            controller = DesktopController(Path(tmp))
            server = create_local_server(controller, port=0)
            port = server.server_address[1]
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                base = f"http://127.0.0.1:{port}"
                with urlopen(f"{base}/") as resp:
                    self.assertEqual(resp.status, 200)
                    html = resp.read().decode("utf-8")
                    self.assertIn("V2Fin", html)
                    self.assertIn("btn-connect-fastest", html)

                with urlopen(f"{base}/app.js") as resp:
                    self.assertEqual(resp.status, 200)
                    js = resp.read().decode("utf-8")
                    self.assertIn("/local/state", js)

                with urlopen(f"{base}/local/state") as resp:
                    self.assertEqual(resp.status, 200)
                    state = json.loads(resp.read().decode("utf-8"))
                    self.assertFalse(state["authenticated"])
                    self.assertEqual(state["settings"]["socks_port"], 10808)

                req = Request(
                    f"{base}/local/settings",
                    data=json.dumps({"theme": "light", "iran_bypass_enabled": False}).encode("utf-8"),
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                with urlopen(req) as resp:
                    self.assertEqual(resp.status, 200)
                    updated = json.loads(resp.read().decode("utf-8"))
                    self.assertEqual(updated["settings"]["theme"], "light")
                    self.assertFalse(updated["settings"]["iran_bypass_enabled"])
            finally:
                server.shutdown()
                server.server_close()
                controller.shutdown()



    def test_two_pass_connect_fastest_selects_best(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            controller = DesktopController(Path(tmp))
            controller.store.data["configs"] = [
                "vless://11111111-1111-1111-1111-111111111111@185.178.35.169:443?security=reality&sni=www.google.com&pbk=ABC#Slow-Server",
                "vless://22222222-2222-2222-2222-222222222222@185.178.35.169:443?security=reality&sni=www.google.com&pbk=ABC#Fast-Server",
                "vless://33333333-3333-3333-3333-333333333333@185.178.35.169:443?security=reality&sni=www.google.com&pbk=ABC#Dead-Server",
            ]
            controller.store.save()
            controller.singbox.connected = True

            calls = []
            def fake_ping(*, timeout_ms=4000, test_url="", tags=None):
                calls.append((test_url, list(tags or [])))
                if len(calls) == 1:
                    return {"Slow-Server": 260, "Fast-Server": 110, "Dead-Server": -1}
                return {"Slow-Server": 240, "Fast-Server": 100}

            selected = []
            controller.singbox.ping_all_configs = fake_ping  # type: ignore[method-assign]
            controller.singbox.select_proxy = lambda tag: (selected.append(tag), True)[1]  # type: ignore[method-assign]

            res = controller.singbox.test_all_and_connect_fastest()
            self.assertEqual(len(calls), 2)
            self.assertEqual(res["best_tag"], "Fast-Server")
            self.assertEqual(res["best_latency_ms"], 105)
            self.assertEqual(res["tested_count"], 3)
            self.assertEqual(res["alive_count"], 2)
            self.assertEqual(selected, ["Fast-Server"])


if __name__ == "__main__":
    unittest.main()
