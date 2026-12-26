#!/usr/bin/env python3
"""
Encrypts or verifies `bootstrap.enc` for V2Fin using AES-256-GCM.
Wire format: Base64(12-byte random IV || ciphertext || 16-byte GCM tag).

Usage:
  1) Generate a new 256-bit hex key (do this once and store in local.properties / CI secrets):
     python3 tools/encrypt_bootstrap.py --generate-key

  2) Create `bootstrap.enc` to commit/push to GitHub:
     python3 tools/encrypt_bootstrap.py \
       --key "<64-hex-char-key>" \
       --ipv4 13.140.95.158 \
       --ipv6 2a13:7c00:9:16:f816:3eff:fec1:acf6 \
       --out ../bootstrap.enc

  3) Verify/decrypt an existing `bootstrap.enc`:
     python3 tools/encrypt_bootstrap.py --key "<64-hex-char-key>" --decrypt ../bootstrap.enc
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import secrets
import sys
import time
from pathlib import Path

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
except ImportError:
    print("Missing dependency: run `pip install cryptography` first.", file=sys.stderr)
    sys.exit(1)


def encrypt_bootstrap(
    key_hex: str,
    ipv4_list: list[str],
    ipv6_list: list[str],
    base_url_list: list[str] | None = None,
) -> str:
    key = bytes.fromhex(key_hex.strip())
    if len(key) != 32:
        raise ValueError("Key must be exactly 64 hex characters (32 bytes / 256 bits).")
    payload = {
        "version": 1,
        "api_ips": [ip.strip() for ip in ipv4_list if ip.strip()],
        "api_ipv6": [ip.strip() for ip in ipv6_list if ip.strip()],
        "api_base_urls": [u.strip().rstrip("/") for u in (base_url_list or []) if u.strip()],
        "updated_at": int(time.time()),
    }
    plaintext = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    iv = os.urandom(12)
    ciphertext_with_tag = AESGCM(key).encrypt(iv, plaintext, None)
    return base64.b64encode(iv + ciphertext_with_tag).decode("ascii")


def decrypt_bootstrap(key_hex: str, token_b64: str) -> dict:
    key = bytes.fromhex(key_hex.strip())
    raw = base64.b64decode(token_b64.strip())
    iv, ct = raw[:12], raw[12:]
    plaintext = AESGCM(key).decrypt(iv, ct, None)
    return json.loads(plaintext.decode("utf-8"))


def main() -> None:
    parser = argparse.ArgumentParser(description="V2Fin Encrypted Bootstrap Generator (AES-256-GCM)")
    parser.add_argument("--generate-key", action="store_true", help="Print a new random 64-hex-char AES-256 key")
    parser.add_argument("--key", default="", help="64-hex-char AES-256 key")
    parser.add_argument("--ipv4", action="append", default=[], help="Active server IPv4 (repeatable)")
    parser.add_argument("--ipv6", action="append", default=[], help="Active server IPv6 (repeatable)")
    parser.add_argument("--base-url", action="append", default=[], help="Fallback HTTPS API base URL (repeatable)")
    parser.add_argument("--out", default="bootstrap.enc", help="Output file path")
    parser.add_argument("--decrypt", default="", help="Decrypt and inspect an existing bootstrap.enc file")
    args = parser.parse_args()

    if args.generate_key:
        print(secrets.token_hex(32))
        return

    if not args.key:
        parser.error("--key is required (or use --generate-key)")

    if args.decrypt:
        token = Path(args.decrypt).read_text(encoding="utf-8")
        print(json.dumps(decrypt_bootstrap(args.key, token), indent=2))
        return

    if not args.ipv4 and not args.ipv6:
        parser.error("Provide at least one --ipv4 or --ipv6 address")

    token = encrypt_bootstrap(args.key, args.ipv4, args.ipv6, args.base_url)
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(token + "\n", encoding="utf-8")
    # Self-verify round trip
    verified = decrypt_bootstrap(args.key, token)
    print(f"Wrote and verified {out_path}: {json.dumps(verified)}")


if __name__ == "__main__":
    main()
