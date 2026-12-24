#!/usr/bin/env python3
"""Bounded live MangaFire v2 probe.

Uses a real Chrome session only to clear a managed browser challenge, read the
site's rotating keys the same way the Keiyoushi client does, and fetch one
search plus one chapter page list. Prints a JSON result. Exit 2 means the
probe was skipped because the site or browser was unavailable.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zlib

ORIGIN = "https://mangafire.to"
SCRIPT_RE = re.compile(r'https:[^"]+/polyfill-[^"]+\.js')


def skip(reason: str) -> None:
    print(json.dumps({"status": "SKIPPED", "reason": reason}))
    raise SystemExit(2)


def chrome_binary() -> str:
    for candidate in ("/opt/google/chrome/chrome", "/usr/bin/google-chrome-stable"):
        if os.path.exists(candidate):
            return candidate
    skip("chrome_missing")


def free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class Cdp:
    def __init__(self, ws_url: str):
        import websocket  # type: ignore

        self.ws = websocket.create_connection(ws_url, timeout=30)
        self.next_id = 0

    def call(self, method: str, params: dict | None = None, timeout: float = 30) -> dict:
        self.next_id += 1
        message_id = self.next_id
        self.ws.send(json.dumps({"id": message_id, "method": method, "params": params or {}}))
        deadline = time.time() + timeout
        while time.time() < deadline:
            raw = self.ws.recv()
            payload = json.loads(raw)
            if payload.get("id") == message_id:
                if "error" in payload:
                    raise RuntimeError(payload["error"].get("message", "cdp_error"))
                return payload.get("result") or {}
        raise TimeoutError(method)

    def close(self) -> None:
        self.ws.close()


def page_ws(port: int) -> str:
    with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=5) as response:
        pages = json.loads(response.read().decode())
    for page in pages:
        if page.get("type") == "page" and page.get("webSocketDebuggerUrl"):
            return page["webSocketDebuggerUrl"]
    raise RuntimeError("no_page")


def evaluate(cdp: Cdp, expression: str, timeout: float = 30) -> object:
    result = cdp.call(
        "Runtime.evaluate",
        {"expression": expression, "awaitPromise": True, "returnByValue": True},
        timeout=timeout,
    )
    if result.get("exceptionDetails"):
        raise RuntimeError("evaluate_failed")
    return (result.get("result") or {}).get("value")


def wait_homepage(cdp: Cdp, timeout: float = 70) -> str:
    deadline = time.time() + timeout
    html = ""
    while time.time() < deadline:
        html = evaluate(cdp, "document.documentElement.outerHTML") or ""
        if SCRIPT_RE.search(html) and "Just a moment" not in html:
            return html
        time.sleep(1)
    return html


def keys_from_page(cdp: Cdp, script_url: str) -> dict:
    expression = f"""
    (async () => {{
      const keys = {{}};
      const importKey = SubtleCrypto.prototype.importKey;
      SubtleCrypto.prototype.importKey = function (format, key, algorithm) {{
        keys[algorithm.name ?? algorithm] = Array.from(new Uint8Array(key), (byte) => byte.toString(16).padStart(2, '0')).join('');
        return importKey.apply(this, arguments);
      }};
      const site = await import({json.dumps(script_url)});
      const sign = Object.values(site).find((value) => typeof value === 'function' && value.length === 2);
      const {{ url }} = await sign({{ url: location.origin + '/api/v2/me' }}, (config) => config.url);
      const prefix = new URL(url).searchParams.get('vrf').split('.')[0];
      return JSON.stringify({{ prefix, sign: keys['HMAC'], data: keys['AES-GCM'] }});
    }})()
    """
    raw = evaluate(cdp, expression, timeout=30)
    if not isinstance(raw, str):
        raise RuntimeError("keys_missing")
    return json.loads(raw)


def sign(prefix: str, signing_hex: str, target: str) -> str:
    period = base36(int(time.time()) // 600)
    mac = hmac.new(bytes.fromhex(signing_hex), f"{period}\n{target}".encode(), hashlib.sha256).digest()
    signature = base64.urlsafe_b64encode(mac).decode().rstrip("=")[:16]
    return f"{prefix}.{period}.{signature}"


def base36(value: int) -> str:
    alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
    if value == 0:
        return "0"
    digits = []
    while value:
        value, rem = divmod(value, 36)
        digits.append(alphabet[rem])
    return "".join(reversed(digits))


def decode_body(body: bytes, encrypted: bool, response_hex: str) -> str:
    if not encrypted:
        return body.decode()
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    iv, payload = body[:12], body[12:]
    plain = AESGCM(bytes.fromhex(response_hex)).decrypt(iv, payload, None)
    return zlib.decompress(plain, -15).decode()


def fetch_api(cdp: Cdp, url: str) -> dict:
    expression = f"""
    (async () => {{
      const response = await fetch({json.dumps(url)}, {{ headers: {{ Accept: 'application/json' }} }});
      const buffer = await response.arrayBuffer();
      const bytes = Array.from(new Uint8Array(buffer));
      return JSON.stringify({{
        status: response.status,
        encrypted: response.headers.get('x-enc') === '1',
        body: bytes
      }});
    }})()
    """
    raw = evaluate(cdp, expression, timeout=30)
    if not isinstance(raw, str):
        raise RuntimeError("fetch_failed")
    return json.loads(raw)


def main() -> None:
    try:
        import websocket  # noqa: F401
    except ImportError:
        skip("websocket_missing")
    try:
        socket.getaddrinfo("mangafire.to", 443)
    except OSError:
        skip("offline")

    port = free_port()
    profile = tempfile.mkdtemp(prefix="mangafire-live-")
    chrome_args = [
        chrome_binary(),
        "--disable-gpu",
        "--no-sandbox",
        "--no-first-run",
        "--no-default-browser-check",
        f"--user-data-dir={profile}",
        f"--remote-debugging-port={port}",
        "--remote-allow-origins=*",
        "about:blank",
    ]
    if not os.environ.get("DISPLAY"):
        chrome_args[1:1] = ["--headless=new"]
    chrome = subprocess.Popen(
        chrome_args,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        env=os.environ.copy(),
    )
    try:
        deadline = time.time() + 20
        ws_url = None
        while time.time() < deadline:
            try:
                ws_url = page_ws(port)
                break
            except Exception:
                time.sleep(0.2)
        if not ws_url:
            skip("chrome_debug_unavailable")
        cdp = Cdp(ws_url)
        cdp.call("Page.enable")
        cdp.call("Runtime.enable")
        cdp.call("Page.navigate", {"url": ORIGIN + "/"})
        html = wait_homepage(cdp)
        match = SCRIPT_RE.search(html or "")
        if not match:
            blocked = any(marker in (html or "") for marker in ("Just a moment", "Attention Required", "cf-mitigated"))
            skip("challenge_uncleared" if blocked else "script_missing")
        keys = keys_from_page(cdp, match.group(0))
        search_target = "/api/v2/titles?keyword=Chainsaw%20Man&languages%5B%5D=en&page=1&limit=5"
        search_url = ORIGIN + search_target + "&vrf=" + sign(keys["prefix"], keys["sign"], search_target)
        search = fetch_api(cdp, search_url)
        search_text = decode_body(bytes(search["body"]), search["encrypted"], keys["data"])
        search_json = json.loads(search_text)
        titles = search_json.get("data") or []
        if search["status"] != 200 or not titles:
            print(json.dumps({
                "status": "FAILED",
                "stage": "search",
                "httpStatus": search["status"],
                "titleCount": len(titles),
                "captcha": "captcha_required" in search_text,
            }))
            raise SystemExit(1)
        hid = titles[0]["id"]
        chapters_target = f"/api/v2/titles/{hid}/chapters?language=en&order=desc&page=1&limit=5&with_total=1"
        chapters_url = ORIGIN + chapters_target + "&vrf=" + sign(keys["prefix"], keys["sign"], chapters_target)
        chapters = fetch_api(cdp, chapters_url)
        chapters_text = decode_body(bytes(chapters["body"]), chapters["encrypted"], keys["data"])
        chapter_items = (json.loads(chapters_text).get("data") or [])
        if chapters["status"] != 200 or not chapter_items:
            print(json.dumps({
                "status": "FAILED",
                "stage": "chapters",
                "httpStatus": chapters["status"],
                "chapterCount": len(chapter_items),
            }))
            raise SystemExit(1)
        chapter_id = chapter_items[0]["id"]
        pages_target = f"/api/v2/chapters/{chapter_id}"
        pages_url = ORIGIN + pages_target + "&vrf=" + sign(keys["prefix"], keys["sign"], pages_target)
        pages = fetch_api(cdp, pages_url)
        pages_text = decode_body(bytes(pages["body"]), pages["encrypted"], keys["data"])
        page_items = (((json.loads(pages_text).get("data") or {}).get("pages") or {}).get("items") or [])
        if pages["status"] != 200 or not page_items:
            print(json.dumps({
                "status": "FAILED",
                "stage": "pages",
                "httpStatus": pages["status"],
                "pageCount": len(page_items),
                "captcha": "captcha_required" in pages_text,
            }))
            raise SystemExit(1)
        print(json.dumps({
            "status": "PASSED",
            "searchTitles": len(titles),
            "pageCount": len(page_items),
            "encryptedSearch": search["encrypted"],
            "encryptedPages": pages["encrypted"],
        }))
    finally:
        chrome.terminate()
        try:
            chrome.wait(timeout=5)
        except subprocess.TimeoutExpired:
            chrome.kill()
        shutil.rmtree(profile, ignore_errors=True)


if __name__ == "__main__":
    main()
