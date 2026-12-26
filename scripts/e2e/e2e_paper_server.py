#!/usr/bin/env python3
"""
Real-server check of the Universal Minecraft MCP Connector: starts an actual Paper server with the built plugin
JAR and talks to it over real HTTP. It follows the 16 mandatory tests of section 10 of the specification (S01..S16).

STATUS (26-12-2026): it has run five times against a real Paper 1.21.11 build 133 on GitHub Actions and passed all
    16 items every time (run 50698601232: 113 checks; run 51513442140, which also executes run_command: 143 checks;
    run 51563445538 with --check-empty-pause: the same 143 plus 6 checks on the paused, empty server; runs
    51763788674 and 51881065351, which add the refusals before approval: 154 checks plus the same 6).
    Those servers were headless, in offline mode, on a flat world and had NO real player.
    A green run proves exactly what the individual checks say and nothing more; it says nothing about ChatGPT,
    Claude, Gemini or any other AI platform, and it does not cover in-game AI chat (see e2e_paper_ai_chat.py for that).

What it does (one Paper process, restarted once; five phases):
    1  first start with the sample config.yml: S01 S02 S03 S04 S05 S06 S07 S08
    2  edit config.yml, `umcp restart`, many clients, regenerate / revoke on the running server: S09 S10 S11 S12 S14 S16
    3  stop and start Paper again (with a changed port): S13 S14
    4  approval flow for a write tool, load while polling the console, run_command with the console group on,
       log scan for leaked secrets: S05 S06 S15
    5  (optional, --check-empty-pause) server.properties pause-when-empty-seconds: do tools still work while paused?

Conventions: every request that is *meant to fail* is sent with its own fake X-Forwarded-For address (the sample
config trusts the loopback address as a proxy), so the failed-authentication lockout never hits the address that
the good requests come from. Tokens are never printed; they are masked.

Usage:
    e2e_paper_server.py --plugin-jar umcp-paper/target/UniversalMinecraftMCP.jar --paper-version 1.21.11 \\
        --contact https://github.com/<owner>/<repo> --accept-eula --workdir /tmp/umcp-paper-run
    (or --paper-jar <file> instead of --paper-version/--contact)

    --accept-eula means YOU accept the Minecraft EULA (https://aka.ms/MinecraftEULA). The script never does it for you.
Needs: Python 3.10+, a JDK matching the Paper version (21 for 1.21.x, 25 for 26.x), PyYAML (config edits), and,
optionally, `pip install mcp` for the official-SDK check.
"""
from __future__ import annotations

import argparse
import asyncio
import hashlib
import http.client
import json
import os
import re
import shutil
import socket
import stat
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path
from types import SimpleNamespace

ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
TOKEN_RE = re.compile(r"umcp_[A-Za-z0-9_-]{20,}")
PLUGIN = "UniversalMinecraftMCP"
LEGACY_VERSIONS = {"2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25"}
READ_TOOLS = {"server_info", "list_players", "get_player_info", "list_worlds", "get_block", "get_highest_block",
              "scan_area"}
WORLD_TOOLS = {"set_time", "set_weather", "set_block", "fill_blocks"}
LIST_RE = re.compile(r"There are (\d+) of a max of (\d+) players online")

SPEC = {
    "S01": "Plugin khởi động trên Paper Server",
    "S02": "Tạo Endpoint và Token ban đầu",
    "S03": "Kết nối MCP",
    "S04": "MCP initialize",
    "S05": "tools/list",
    "S06": "tools/call",
    "S07": "Xác thực Token",
    "S08": "Token sai",
    "S09": "Regenerate Token",
    "S10": "Thu hồi Token cũ",
    "S11": "Token cũ không thể kết nối lại",
    "S12": "Ngắt session cũ",
    "S13": "Khởi động lại server",
    "S14": "Dữ liệu cấu hình được lưu",
    "S15": "Server không bị treo khi AI gọi tools",
    "S16": "Nhiều AI client",
}
EXTRA = {"X01": "pause-when-empty-seconds bật: tool còn chạy khi server trống người (Paper mặc định tắt tính năng này)"}

RESULTS: list[dict] = []
SECRETS: set[str] = set()  # every token / endpoint id seen: used to scrub output and to scan the logs


class Abort(Exception):
    """A problem that makes the rest of the run pointless (the server did not start, ...)."""


# --------------------------------------------------------------------------------------------- output helpers

def scrub(text: str) -> str:
    text = TOKEN_RE.sub("umcp_***", text)
    for secret in SECRETS:
        if len(secret) >= 12:
            text = text.replace(secret, "<secret>")
    return text


def log(message: str) -> None:
    print(scrub(message), flush=True)


def info(message: str) -> None:
    log(f"[INFO] {message}")


def record(spec: str, check: str, ok: bool, detail: object = "") -> bool:
    detail = scrub(str(detail)).replace("\n", " ")[:400]
    RESULTS.append({"spec": spec, "check": check, "ok": bool(ok), "detail": detail})
    log(f"[{'PASS' if ok else 'FAIL'}] {spec} {check}" + (f"  -- {detail[:240]}" if detail else ""))
    return bool(ok)


def mask(secret: str | None) -> str:
    """Names a secret in the output without showing any of its characters: a short fingerprint of it."""
    if not secret:
        return "(none)"
    return "<secret sha256:" + hashlib.sha256(secret.encode("utf-8")).hexdigest()[:6] + ">"


# --------------------------------------------------------------------------------------------- the Paper process

class Server:
    """A Paper server process with a console: lines in, lines out (ANSI stripped)."""

    def __init__(self, java: str, jar: Path, root: Path, heap: str) -> None:
        self.java, self.jar, self.root, self.heap = java, jar, root, heap
        self.proc: subprocess.Popen | None = None
        self.lines: list[str] = []      # the current run
        self.history: list[str] = []    # every run
        self._cv = threading.Condition()

    def start(self) -> None:
        self.lines = []
        cmd = [self.java, "-Xms256M", f"-Xmx{self.heap}", "-Dterminal.jline=false", "-Dterminal.ansi=false",
               "-jar", str(self.jar), "--nogui"]
        self.proc = subprocess.Popen(cmd, cwd=self.root, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                                     bufsize=1)
        threading.Thread(target=self._pump, args=(self.proc,), daemon=True).start()

    def _pump(self, proc: subprocess.Popen) -> None:
        assert proc.stdout is not None
        for raw in proc.stdout:
            line = ANSI.sub("", raw.rstrip("\r\n"))
            with self._cv:
                self.lines.append(line)
                self.history.append(line)
                self._cv.notify_all()
            print("    | " + scrub(line)[:300], flush=True)
        with self._cv:
            self._cv.notify_all()

    def alive(self) -> bool:
        return self.proc is not None and self.proc.poll() is None

    def mark(self) -> int:
        with self._cv:
            return len(self.lines)

    def wait_for(self, pattern: str, timeout: float, since: int = 0):
        """(index, match) of the first console line at or after `since` matching `pattern`, or None."""
        rx = re.compile(pattern)
        end = time.monotonic() + timeout
        with self._cv:
            while True:
                for i in range(since, len(self.lines)):
                    m = rx.search(self.lines[i])
                    if m:
                        return i, m
                remaining = end - time.monotonic()
                if remaining <= 0 or not self.alive():
                    # one more look after the process ended, so late lines are not missed
                    for i in range(since, len(self.lines)):
                        m = rx.search(self.lines[i])
                        if m:
                            return i, m
                    return None
                self._cv.wait(min(remaining, 0.5))

    def send(self, command: str) -> None:
        assert self.proc is not None and self.proc.stdin is not None
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def settle(self, since: int, quiet: float = 1.5, timeout: float = 60.0) -> list[str]:
        """Waits until no console line arrived for `quiet` seconds; returns the lines since `since`."""
        end = time.monotonic() + timeout
        last = time.monotonic()
        count = self.mark()
        while time.monotonic() < end:
            time.sleep(0.1)
            now_count = self.mark()
            if now_count != count:
                count, last = now_count, time.monotonic()
            elif time.monotonic() - last >= quiet:
                break
        with self._cv:
            return self.lines[since:]

    def command(self, command: str, expect: str | None = None, timeout: float = 20.0, quiet: float = 1.5):
        """Sends a console command. Returns (new lines, matched, seconds). With `expect` it returns as soon as a
        line matches; without it it returns once the console has been quiet for `quiet` seconds."""
        since = self.mark()
        t0 = time.monotonic()
        self.send(command)
        if expect:
            hit = self.wait_for(expect, timeout, since)
            with self._cv:
                return self.lines[since:], hit is not None, time.monotonic() - t0
        return self.settle(since, quiet, timeout), True, time.monotonic() - t0

    def stop(self, timeout: float = 90.0) -> int | None:
        if not self.alive():
            return self.proc.returncode if self.proc else None
        self.send("stop")
        try:
            assert self.proc is not None
            return self.proc.wait(timeout)
        except subprocess.TimeoutExpired:
            self.kill()
            return None

    def kill(self) -> None:
        if self.proc and self.proc.poll() is None:
            self.proc.kill()
            try:
                self.proc.wait(10)
            except subprocess.TimeoutExpired:
                pass


# --------------------------------------------------------------------------------------------- raw MCP client

def split_url(url: str) -> tuple[str, int, str]:
    p = urllib.parse.urlsplit(url)
    return p.hostname or "127.0.0.1", p.port or (443 if p.scheme == "https" else 80), (p.path or "/") + (
        "?" + p.query if p.query else "")


class Reply:
    def __init__(self, status: int, headers: dict[str, str], text: str) -> None:
        self.status, self.headers, self.text = status, headers, text

    def rpc(self) -> dict | None:
        """The JSON-RPC message in the body: plain JSON, or the first data: event of an event stream."""
        body = self.text.strip()
        if not body:
            return None
        if "text/event-stream" in self.headers.get("content-type", ""):
            for block in re.split(r"\r?\n\r?\n", body):
                data = "".join(line[5:].lstrip() for line in block.splitlines() if line.startswith("data:"))
                if data:
                    try:
                        return json.loads(data)
                    except ValueError:
                        continue
            return None
        try:
            parsed = json.loads(body)
            return parsed if isinstance(parsed, dict) else None
        except ValueError:
            return None


def http_request(method: str, url: str, token: str | None, body: object = None, session: str | None = None,
                 headers: dict[str, str] | None = None, timeout: float = 30.0, auth_scheme: str = "Bearer") -> Reply:
    host, port, path = split_url(url)
    h = {"Accept": "application/json, text/event-stream"}
    if body is not None:
        h["Content-Type"] = "application/json"
    if token is not None:
        h["Authorization"] = f"{auth_scheme} {token}"
    if session:
        h["Mcp-Session-Id"] = session
    h.update(headers or {})
    conn = http.client.HTTPConnection(host, port, timeout=timeout)
    try:
        conn.request(method, path, body=None if body is None else json.dumps(body), headers=h)
        r = conn.getresponse()
        text = r.read().decode("utf-8", "replace")
        return Reply(r.status, {k.lower(): v for k, v in r.getheaders()}, text)
    finally:
        conn.close()


class Mcp:
    """A minimal raw MCP client: one Streamable HTTP session of the handshake era."""

    def __init__(self, url: str, token: str | None, ip: str | None = None, name: str = "umcp-e2e-paper") -> None:
        self.url, self.token, self.ip, self.name = url, token, ip, name
        self.session: str | None = None
        self.protocol: str | None = None
        self.server_info: dict | None = None
        self.capabilities: dict | None = None
        self.last: Reply | None = None  # the reply to the last initialize()
        self._id = 0

    def _headers(self) -> dict[str, str]:
        return {"X-Forwarded-For": self.ip} if self.ip else {}

    def initialize(self, version: str = "2025-06-18") -> Reply:
        self._id += 1
        body = {"jsonrpc": "2.0", "id": self._id, "method": "initialize",
                "params": {"protocolVersion": version, "capabilities": {},
                           "clientInfo": {"name": self.name, "version": "1"}}}
        r = http_request("POST", self.url, self.token, body, headers=self._headers())
        result = (r.rpc() or {}).get("result") or {}
        self.session = r.headers.get("mcp-session-id")
        self.protocol = result.get("protocolVersion")
        self.server_info = result.get("serverInfo")
        self.capabilities = result.get("capabilities")
        if r.status == 200 and self.session:
            http_request("POST", self.url, self.token, {"jsonrpc": "2.0", "method": "notifications/initialized"},
                         session=self.session, headers=self._headers())
        self.last = r
        return r

    def call(self, method: str, params: dict | None = None, timeout: float = 30.0) -> Reply:
        self._id += 1
        body: dict = {"jsonrpc": "2.0", "id": self._id, "method": method}
        if params is not None:
            body["params"] = params
        return http_request("POST", self.url, self.token, body, session=self.session, headers=self._headers(),
                            timeout=timeout)

    def tools_list(self) -> tuple[Reply, list[dict]]:
        r = self.call("tools/list")
        return r, ((r.rpc() or {}).get("result") or {}).get("tools") or []

    def tool(self, name: str, args: dict | None = None, timeout: float = 30.0):
        """(reply, CallToolResult or None, JSON-RPC error or None)"""
        r = self.call("tools/call", {"name": name, "arguments": args or {}}, timeout)
        msg = r.rpc() or {}
        return r, msg.get("result"), msg.get("error")

    def close(self) -> None:
        if self.session:
            try:
                http_request("DELETE", self.url, self.token, session=self.session, headers=self._headers(), timeout=10)
            except OSError:
                pass


def tool_text(result: dict | None) -> str:
    if not result:
        return ""
    return "".join(b.get("text", "") for b in result.get("content", []) if isinstance(b, dict))


def tool_data(result: dict | None) -> dict:
    if not result:
        return {}
    if isinstance(result.get("structuredContent"), dict):
        return result["structuredContent"]
    try:
        parsed = json.loads(tool_text(result))
        return parsed if isinstance(parsed, dict) else {}
    except ValueError:
        return {}


def tool_ok(reply: Reply, result: dict | None) -> bool:
    return reply.status == 200 and result is not None and not result.get("isError")


class SseStream:
    """The legacy SSE stream (GET <endpoint>/sse). `closed` is set when the server ends the stream."""

    def __init__(self, endpoint_url: str, token: str, ip: str | None = None) -> None:
        self.url = endpoint_url.rstrip("/") + "/sse"
        self.token, self.ip = token, ip
        self.status: int | None = None
        self.error: str | None = None
        self.opened = threading.Event()
        self.closed = threading.Event()

    def start(self, timeout: float = 10.0) -> bool:
        threading.Thread(target=self._run, daemon=True).start()
        return self.opened.wait(timeout) and self.status == 200

    def _run(self) -> None:
        try:
            host, port, path = split_url(self.url)
            conn = http.client.HTTPConnection(host, port, timeout=120)
            headers = {"Accept": "text/event-stream", "Authorization": f"Bearer {self.token}"}
            if self.ip:
                headers["X-Forwarded-For"] = self.ip
            conn.request("GET", path, headers=headers)
            r = conn.getresponse()
            self.status = r.status
            if r.status != 200:
                return
            while True:
                line = r.readline()
                if not line:
                    break  # the server closed the stream
                if line.startswith(b"data:"):
                    self.opened.set()
        except Exception as exc:  # noqa: BLE001 - recorded, the check decides
            self.error = repr(exc)
        finally:
            self.opened.set()
            self.closed.set()


def sdk_check(url: str, token: str, tool: str = "server_info"):
    """One session with the OFFICIAL MCP Python SDK. Returns ((protocol, tool names, is_error, text), '') or
    (None, why-not)."""
    try:
        import httpx2
        from mcp import Client, Implementation
        from mcp.client.streamable_http import streamable_http_client
    except ImportError as exc:
        return None, f"the official SDK is not installed ({exc}); pip install mcp"

    async def go():
        async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {token}"}, timeout=httpx2.Timeout(30.0),
                                      trust_env=False) as http:
            transport = streamable_http_client(url, http_client=http)
            async with Client(transport, mode="auto", client_info=Implementation(name="umcp-e2e-paper-sdk",
                                                                                 version="1")) as client:
                tools = await client.list_tools()
                result = await client.call_tool(tool, {})
                text = "".join(getattr(b, "text", "") or "" for b in result.content)
                return (client.protocol_version, sorted(t.name for t in tools.tools),
                        bool(getattr(result, "is_error", False)), text)

    try:
        return asyncio.run(asyncio.wait_for(go(), 90)), ""
    except BaseException as exc:  # noqa: BLE001 - anyio wraps errors in groups
        return None, f"{type(exc).__name__}: {exc}"[:300]


# --------------------------------------------------------------------------------------------- files and setup

class Creds:
    def __init__(self, url: str, token: str | None, auth: str, mode: int | None) -> None:
        self.url, self.token, self.auth, self.mode = url, token, auth, mode
        SECRETS.add(self.endpoint_id)
        if token:
            SECRETS.add(token)

    @property
    def endpoint_id(self) -> str:
        return urllib.parse.urlsplit(self.url).path.rstrip("/").rsplit("/", 1)[-1]

    def with_url(self, url: str) -> "Creds":
        return Creds(url, self.token, self.auth, self.mode)


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def rebase_url(url: str, port: int) -> str:
    """The same URL with another port (the host stays 127.0.0.1)."""
    p = urllib.parse.urlsplit(url)
    return urllib.parse.urlunsplit((p.scheme, f"{p.hostname}:{port}", p.path, p.query, p.fragment))


def tcp_open(port: int, timeout: float = 2.0) -> bool:
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout):
            return True
    except OSError:
        return False


def wait_port(port: int, want_open: bool, timeout: float) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if tcp_open(port) == want_open:
            return True
        time.sleep(0.3)
    return tcp_open(port) == want_open


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def java_version(java: str) -> str:
    p = subprocess.run([java, "-version"], capture_output=True, text=True, check=False)
    return ((p.stderr or p.stdout).strip().splitlines() or ["unknown"])[0]


def fetch_paper(version: str, dest_dir: Path, contact: str) -> tuple[Path, dict]:
    """Downloads the newest STABLE Paper build of `version` from the PaperMC Downloads Service
    (https://fill.papermc.io). That service wants a User-Agent with a contact address."""
    ua = f"UniversalMinecraftMCP-e2e/1.0 ({contact})"

    def get(url: str) -> bytes:
        req = urllib.request.Request(url, headers={"User-Agent": ua})
        with urllib.request.urlopen(req, timeout=120) as r:  # noqa: S310 - fixed https host
            return r.read()

    builds = json.loads(get(f"https://fill.papermc.io/v3/projects/paper/versions/{version}/builds"))
    stable = [b for b in builds if b.get("channel") == "STABLE"]
    if not stable:
        raise Abort(f"no STABLE Paper build for {version} (channels seen: "
                    f"{sorted({str(b.get('channel')) for b in builds})})")
    best = max(stable, key=lambda b: b.get("id", 0))
    dl = best["downloads"]["server:default"]
    data = get(dl["url"])
    digest = hashlib.sha256(data).hexdigest()
    expected = (dl.get("checksums") or {}).get("sha256")
    if expected and expected.lower() != digest:
        raise Abort(f"sha256 mismatch for the Paper download: expected {expected}, got {digest}")
    dest_dir.mkdir(parents=True, exist_ok=True)
    jar = dest_dir / (dl.get("name") or f"paper-{version}-{best.get('id')}.jar")
    jar.write_bytes(data)
    return jar, {"version": version, "build": best.get("id"), "sha256": digest,
                 "checksum_from_service": bool(expected), "url": dl["url"]}


def inspect_plugin_jar(jar: Path) -> list[tuple[str, bool, str]]:
    out: list[tuple[str, bool, str]] = []
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
        yml = z.read("plugin.yml").decode("utf-8", "replace") if "plugin.yml" in names else ""
        main = re.search(r"^main:\s*(\S+)", yml, re.M)
        out.append(("plugin.yml is in the JAR", bool(yml), ""))
        out.append(("plugin.yml main class is in the JAR", bool(main) and main.group(1).replace(".", "/") + ".class"
                    in names, main.group(1) if main else "no main:"))
        out.append(("config.yml is in the JAR", "config.yml" in names, ""))
        out.append(("umcp-core is shaded in", "vn/uiacat/umcp/core/UmcpCore.class" in names, ""))
        foreign = sorted(n for n in names if n.startswith(("org/bukkit/", "io/papermc/", "net/kyori/")))[:3]
        out.append(("Paper/Bukkit/Adventure classes are not bundled", not foreign, ", ".join(foreign)))
    return out


def seed_server(root: Path, plugin_jar: Path, mc_port: int, eula: bool) -> None:
    (root / "plugins").mkdir(parents=True, exist_ok=True)
    shutil.copy2(plugin_jar, root / "plugins" / f"{PLUGIN}.jar")
    props = ["server-ip=127.0.0.1", f"server-port={mc_port}", "online-mode=false", "level-type=minecraft\\:flat",
             "view-distance=4", "simulation-distance=4", "spawn-protection=0", "enable-query=false",
             "enable-rcon=false", "motd=UMCP end-to-end test"]
    (root / "server.properties").write_text("\n".join(props) + "\n", encoding="utf-8")
    if eula:
        (root / "eula.txt").write_text("eula=true\n", encoding="utf-8")


def patch_server_properties(root: Path, changes: dict[str, str]) -> None:
    path = root / "server.properties"
    kept = [ln for ln in path.read_text(encoding="utf-8").splitlines()
            if not any(ln.startswith(k + "=") for k in changes)]
    kept += [f"{k}={v}" for k, v in changes.items()]
    path.write_text("\n".join(kept) + "\n", encoding="utf-8")


def patch_config(path: Path, changes: dict[tuple[str, ...], object]) -> None:
    """Edits config.yml with PyYAML (comments are lost - fine for a throw-away test server)."""
    try:
        import yaml
    except ImportError as exc:
        raise Abort("PyYAML is needed to edit config.yml: pip install pyyaml") from exc
    data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    for keys, value in changes.items():
        node = data
        for key in keys[:-1]:
            node = node.setdefault(key, {})
        node[keys[-1]] = value
    path.write_text(yaml.safe_dump(data, sort_keys=False, allow_unicode=True), encoding="utf-8")


def read_json(path: Path) -> dict:
    try:
        parsed = json.loads(path.read_text(encoding="utf-8"))
        return parsed if isinstance(parsed, dict) else {}
    except (OSError, ValueError):
        return {}


# --------------------------------------------------------------------------------------------- shared steps

_fake_ip = [10]


def fake_ip() -> str:
    """A fresh documentation-range address (RFC 5737), used as X-Forwarded-For for requests that should fail."""
    _fake_ip[0] += 1
    return f"198.51.100.{_fake_ip[0]}"


def refused(reply: Reply) -> bool:
    return reply.status in (401, 403, 404, 429)


def snapshot(c: SimpleNamespace) -> str:
    f = c.data / "credentials.json"
    return sha256_file(f) if f.exists() else ""


def wait_credentials_changed(c: SimpleNamespace, before: str, timeout: float = 20.0) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if snapshot(c) != before:
            time.sleep(0.5)
            return True
        time.sleep(0.2)
    return False


def export_creds(c: SimpleNamespace) -> Creds | None:
    """`umcp export` from the console, then read the private connection-info.txt it writes."""
    f = c.data / "connection-info.txt"
    if f.exists():
        f.unlink()
    c.server.send("umcp export")
    end = time.monotonic() + 20
    while time.monotonic() < end and not f.exists():
        time.sleep(0.1)
    if not f.exists():
        return None
    time.sleep(0.3)
    mode = stat.S_IMODE(f.stat().st_mode) if os.name == "posix" else None
    text = f.read_text(encoding="utf-8")
    url = re.search(r"^Endpoint URL\s*:\s*(\S+)", text, re.M)
    tok = re.search(r"^Access token\s*:\s*(.+)$", text, re.M)
    auth = re.search(r"^Auth mode\s*:\s*(\S+)", text, re.M)
    if not url:
        return None
    token = tok.group(1).strip() if tok else ""
    if token.startswith("(") or not token:  # "(unchanged - ...)": the previous token still applies
        token = c.creds.token if getattr(c, "creds", None) else None
    return Creds(url.group(1), token, auth.group(1) if auth else "?", mode)


def rotate(c: SimpleNamespace, command: str) -> Creds | None:
    """Runs a console rotation command, waits for it to reach the disk, then exports the new details."""
    before = snapshot(c)
    c.server.send(command)
    if not wait_credentials_changed(c, before):
        return None
    creds = export_creds(c)
    if creds is None:  # the reveal may have been stashed a moment after the file was written
        time.sleep(1.5)
        creds = export_creds(c)
    return creds


def wait_mcp(url: str, token: str | None, name: str, timeout: float) -> Mcp:
    """Opens a session, retrying until the service answers (right after a restart). `.last` is the last reply."""
    end = time.monotonic() + timeout
    while True:
        m = Mcp(url, token, name=name)
        try:
            m.initialize()
        except OSError as exc:
            m.last = Reply(0, {}, str(exc))
        assert m.last is not None
        if (m.last.status == 200 and m.session) or time.monotonic() >= end:
            return m
        time.sleep(1.0)


def main_world(c: SimpleNamespace) -> dict:
    m = Mcp(c.creds.url, c.creds.token, ip=fake_ip(), name="probe-worlds")
    m.initialize()
    r, res, _ = m.tool("list_worlds")
    m.close()
    for w in tool_data(res).get("worlds", []):
        if w.get("environment") == "NORMAL":
            return w
    return {}


# --------------------------------------------------------------------------------------------- phase 1

def phase1(c: SimpleNamespace) -> None:
    s = c.server
    s.start()
    ready = s.wait_for(r"Done \(", c.args.start_timeout)
    if not record("S01", "the server finished starting ('Done')", ready is not None,
                  "" if ready else f"no 'Done' within {c.args.start_timeout}s"):
        raise Abort("the server did not start")
    text = "\n".join(s.lines)
    record("S01", f"Paper logged 'Enabling {PLUGIN}'", f"Enabling {PLUGIN}" in text)
    bad = [ln for ln in s.lines if ("Could not load" in ln and PLUGIN in ln)
           or f"Error occurred while enabling {PLUGIN}" in ln]
    record("S01", "no plugin load/enable error in the console", not bad, bad[:1])
    record("S01", f"the MCP listener accepts TCP connections on 127.0.0.1:{c.port}", tcp_open(c.port))
    _, hit, _ = s.command("plugins", expect=PLUGIN, timeout=15)
    record("S01", "`plugins` lists the plugin", hit)

    since = s.mark()
    s.send("umcp test")
    s.wait_for(r"\[(PASS|WARN|FAIL)\]", 60, since)
    lines = s.settle(since, quiet=3.0, timeout=60)  # the self-test prints asynchronously: wait until it is quiet
    tags = {}
    for ln in lines:
        m = re.search(r"\[(PASS|WARN|FAIL|INFO)\]\s+(\S+?):", ln)
        if m:
            tags[m.group(2)] = m.group(1)
    info(f"/umcp test: {tags}")
    record("S01", "`umcp test`: no check failed", bool(tags) and "FAIL" not in tags.values(), tags)
    for must in ("listener", "http-probe", "mcp-initialize", "mcp-tools-list"):
        if must in tags:
            record("S01", f"`umcp test` check '{must}' passed", tags[must] == "PASS", tags[must])

    # ------------------------------------------------------------------------------------------------ S02
    creds = export_creds(c)
    if not record("S02", "`umcp export` (console) produced connection-info.txt with an endpoint URL", creds is not None):
        raise Abort("no credentials: cannot continue")
    c.creds = creds
    c.all_creds.append(creds)
    record("S02", "the access token has the documented shape (umcp_ + 43 url-safe characters)",
           bool(creds.token and re.fullmatch(r"umcp_[A-Za-z0-9_-]{43}", creds.token)), mask(creds.token))
    record("S02", "the endpoint id is 24 url-safe characters",
           bool(re.fullmatch(r"[A-Za-z0-9_-]{24}", creds.endpoint_id)))
    record("S02", f"the URL points at the configured address (127.0.0.1:{c.port}/mcp/...)",
           urllib.parse.urlsplit(creds.url).netloc == f"127.0.0.1:{c.port}"
           and urllib.parse.urlsplit(creds.url).path.startswith("/mcp/"), re.sub(r"/mcp/.*", "/mcp/<id>", creds.url))
    if creds.mode is not None:
        record("S02", "connection-info.txt is private (mode 600)", creds.mode == 0o600, oct(creds.mode))
    cj = c.data / "credentials.json"
    cj_text = cj.read_text(encoding="utf-8") if cj.exists() else ""
    record("S02", "credentials.json exists and holds NO plaintext token",
           bool(cj_text) and creds.token not in cj_text and not TOKEN_RE.search(cj_text))
    if os.name == "posix" and cj.exists():
        record("S02", "credentials.json is private (mode 600)", stat.S_IMODE(cj.stat().st_mode) == 0o600,
               oct(stat.S_IMODE(cj.stat().st_mode)))
    lines, _, _ = s.command("umcp credentials", quiet=2.0)
    joined = "\n".join(lines)
    record("S02", "`umcp credentials` on the console shows neither the token nor the endpoint id",
           creds.token not in joined and creds.endpoint_id not in joined)
    cfg = c.data / "config.yml"
    record("S14", "the sample config.yml was written on first start", cfg.exists())
    if c.args.plugin_jar:
        for name, ok, detail in inspect_plugin_jar(c.args.plugin_jar):
            record("S01", f"JAR: {name}", ok, detail)

    # make sure the spawn chunk is loaded (tools never load chunks) and learn where it is
    world = main_world(c)
    spawn = world.get("spawn") or {}
    c.spawn = (int(spawn.get("x", 0)), int(spawn.get("z", 0)), int(world.get("min_y", -64)))
    info(f"main world {world.get('name')} spawn={spawn} min_y={world.get('min_y')} max_y={world.get('max_y')}")
    s.command(f"execute in minecraft:overworld run forceload add {c.spawn[0]} {c.spawn[1]}", quiet=1.5)

    # ------------------------------------------------------------------------------------------------ S03 S04
    m = Mcp(creds.url, creds.token, name="e2e-main")
    r = m.initialize()
    record("S03", "initialize with the bearer token is accepted and starts a session",
           r.status == 200 and bool(m.session), f"HTTP {r.status}")
    record("S04", "initialize returns a known protocol version, serverInfo and tools capability",
           m.protocol in LEGACY_VERSIONS and bool(m.server_info and m.server_info.get("name"))
           and "tools" in (m.capabilities or {}), f"{m.protocol} {m.server_info}")
    result, why = sdk_check(creds.url, creds.token)
    if result is None:
        info(f"official SDK check skipped: {why}")
    else:
        proto, names, is_err, text = result
        record("S03", "the OFFICIAL MCP Python SDK connects, lists tools and calls server_info",
               not is_err and READ_TOOLS <= set(names), f"protocol={proto} tools={len(names)}")

    # ------------------------------------------------------------------------------------------------ S05
    r, tools = m.tools_list()
    names = {t.get("name") for t in tools}
    record("S05", "tools/list returns exactly the read tools with the sample config", r.status == 200
           and names == READ_TOOLS, f"{sorted(names ^ READ_TOOLS) or 'ok'}")
    record("S05", "every tool carries an object inputSchema", all(
        isinstance(t.get("inputSchema"), dict) and t["inputSchema"].get("type") == "object" for t in tools))
    record("S05", "every listed read tool is annotated readOnlyHint=true", all(
        (t.get("annotations") or {}).get("readOnlyHint") is True for t in tools))

    # ------------------------------------------------------------------------------------------------ S06
    r, res, _ = m.tool("server_info")
    d = tool_data(res)
    record("S06", "server_info returns real server data", tool_ok(r, res) and bool(d.get("version"))
           and d.get("online_players") == 0 and len(d.get("tps_1m_5m_15m") or []) == 3, str(d)[:200])
    mc = str(d.get("minecraft_version") or "")
    record("S06", "server_info's Minecraft version is the one the server logged at startup",
           bool(mc) and any(mc in ln for ln in s.lines), mc)
    lines, hit, _ = s.command("list", expect=LIST_RE.pattern, timeout=15)
    m2 = next((LIST_RE.search(ln) for ln in lines if LIST_RE.search(ln)), None)
    r, res, _ = m.tool("list_players")
    lp = tool_data(res)
    record("S06", "list_players agrees with the console `list` command", tool_ok(r, res) and m2 is not None
           and lp.get("online") == int(m2.group(1)) == d.get("online_players")
           and d.get("max_players") == int(m2.group(2)), f"tool={lp.get('online')} console={m2.group(0) if m2 else None}")
    r, res, _ = m.tool("list_worlds")
    ws = tool_data(res).get("worlds") or []
    record("S06", "list_worlds reports the loaded worlds, including a NORMAL one with a spawn point",
           tool_ok(r, res) and len(ws) == d.get("worlds") and any(w.get("environment") == "NORMAL" for w in ws),
           ", ".join(f"{w.get('name')}:{w.get('environment')}" for w in ws))
    sx, sz, miny = c.spawn
    r, res, _ = m.tool("get_block", {"x": sx, "y": miny, "z": sz})
    gb = tool_data(res)
    lines, hit, _ = s.command(f"execute in minecraft:overworld if block {sx} {miny} {sz} {gb.get('type', 'minecraft:air')}",
                              expect=r"Test (passed|failed)", timeout=15)
    record("S06", "get_block returns bedrock at the world floor, confirmed by the server's own `execute if block`",
           tool_ok(r, res) and gb.get("type") == "minecraft:bedrock" and any("Test passed" in ln for ln in lines),
           f"{gb.get('type')} / console: {[ln for ln in lines if 'Test' in ln][:1]}")
    r, res, _ = m.tool("get_highest_block", {"x": sx, "z": sz})
    hb = tool_data(res)
    record("S06", "get_highest_block returns a solid block above the floor",
           tool_ok(r, res) and isinstance(hb.get("highest_y"), int) and hb["highest_y"] > miny
           and hb.get("type") not in (None, "minecraft:air"), str(hb)[:160])
    r, res, _ = m.tool("scan_area", {"x": sx, "y": miny + 1, "z": sz, "radius": 2})
    sa = tool_data(res)
    record("S06", "scan_area counts real blocks (bedrock is in the scanned cube)",
           tool_ok(r, res) and (sa.get("blocks_scanned") or 0) > 0 and "minecraft:bedrock" in (sa.get("counts") or {}),
           str(sa)[:160])
    r, res, err = m.tool("get_player_info", {"player": "NoSuchPlayer"})
    record("S06", "asking for an offline player is a tool error, not a crash",
           (err is not None or (res or {}).get("isError") is True) and r.status in (200, 400), tool_text(res)[:100])
    r, res, err = m.tool("get_block", {"x": "not-a-number", "y": 1, "z": 2})
    record("S06", "invalid arguments are rejected before the tool runs", err is not None or (res or {}).get("isError") is True)
    r, res, err = m.tool("no_such_tool")
    record("S06", "an unknown tool is rejected", err is not None or (res or {}).get("isError") is True)
    r, res, err = m.tool("set_time", {"time": "day"})
    record("S06", "a tool of a disabled group (set_time) is refused with the sample config",
           err is not None or (res or {}).get("isError") is True, tool_text(res)[:100])
    r, res, _ = m.tool("server_info")
    record("S06", "the server still answers after those error cases", tool_ok(r, res))
    m.close()

    # ------------------------------------------------------------------------------------------------ S07 S08
    good = Mcp(creds.url, creds.token, name="e2e-auth")
    r = good.initialize()
    record("S07", "the right token and endpoint are accepted", r.status == 200 and bool(good.session))
    r2 = http_request("POST", creds.url, creds.token, {"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                      session=good.session, auth_scheme="bearer")
    record("S07", "the scheme word of the Authorization header is case-insensitive (lower case works)", r2.status == 200,
           f"HTTP {r2.status}")
    good.close()
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
    r = http_request("POST", creds.url, None, body, headers={"X-Forwarded-For": fake_ip()})
    record("S08", "no credentials -> 401 with a WWW-Authenticate challenge", r.status == 401
           and "bearer" in r.headers.get("www-authenticate", "").lower(), f"HTTP {r.status}")
    wrong = "umcp_" + ("A" * 43)
    r = http_request("POST", creds.url, wrong, body, headers={"X-Forwarded-For": fake_ip()})
    record("S08", "a wrong token of the right shape -> 401", r.status == 401, f"HTTP {r.status}")
    r = http_request("POST", creds.url, (creds.token or "")[:20], body, headers={"X-Forwarded-For": fake_ip()})
    record("S08", "a truncated real token -> 401", r.status == 401, f"HTTP {r.status}")
    other = creds.url.rsplit("/", 1)[0] + "/" + "B" * 24
    r = http_request("POST", other, creds.token, body, headers={"X-Forwarded-For": fake_ip()})
    record("S08", "a wrong endpoint id with the right token -> 404", r.status == 404, f"HTTP {r.status}")
    r = http_request("POST", creds.url + "?access_token=" + (creds.token or ""), None, body,
                     headers={"X-Forwarded-For": fake_ip()})
    record("S08", "a token in the query string is NOT accepted as credentials", r.status == 401, f"HTTP {r.status}")
    ip = fake_ip()
    codes = [http_request("POST", creds.url, "umcp_" + chr(66 + i % 20) * 43, body, headers={"X-Forwarded-For": ip}).status
             for i in range(12)]
    after = http_request("POST", creds.url, creds.token, body, headers={"X-Forwarded-For": ip})
    record("S08", "repeated wrong tokens lock that address out (even for the right token)",
           429 in codes and after.status == 429, f"{sorted(set(codes))} then HTTP {after.status}")
    record("S08", "the lockout did not affect the other (real) client",
           Mcp(creds.url, creds.token, name="e2e-after-lockout").initialize().status == 200)


# --------------------------------------------------------------------------------------------- phase 2

def check_dead(c: SimpleNamespace, spec: str, label: str, old: Creds, new: Creds | None) -> None:
    """The old credentials must be useless, alone and mixed with the new ones."""
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
    r = http_request("POST", old.url, old.token, body, headers={"X-Forwarded-For": fake_ip()})
    record(spec, f"{label}: the old token + old endpoint are refused", refused(r), f"HTTP {r.status}")
    if new is not None and old.token != new.token:
        r = http_request("POST", new.url, old.token, body, headers={"X-Forwarded-For": fake_ip()})
        record(spec, f"{label}: the OLD token on the NEW endpoint is refused", r.status == 401, f"HTTP {r.status}")
    if new is not None and old.endpoint_id != new.endpoint_id:
        r = http_request("POST", old.url, new.token, body, headers={"X-Forwarded-For": fake_ip()})
        record(spec, f"{label}: the NEW token on the OLD endpoint is refused", refused(r), f"HTTP {r.status}")


def phase2(c: SimpleNamespace) -> None:
    s = c.server
    cfg = c.data / "config.yml"
    old_session = Mcp(c.creds.url, c.creds.token, name="before-umcp-restart")
    old_session.initialize()
    # ---- S14: change the config on disk and apply it with `umcp restart`
    patch_config(cfg, {("tools", "calls-per-minute"): 0, ("tools", "groups", "world", "enabled"): True})
    s.command("umcp restart", timeout=60, quiet=3.0)
    record("S14", "after `umcp restart` the listener is back", wait_port(c.port, True, 30))
    m = wait_mcp(c.creds.url, c.creds.token, "e2e-after-restart", 30)
    r = m.last
    record("S14", "the same token and endpoint still work after `umcp restart` (credentials persist)",
           r.status == 200 and bool(m.session), f"HTTP {r.status}")
    r, tools = m.tools_list()
    names = {t.get("name") for t in tools}
    record("S14", "the edited config.yml took effect (the world tools are now listed)",
           WORLD_TOOLS <= names, f"{sorted(WORLD_TOOLS - names) or 'ok'}")
    m.close()
    r = http_request("POST", c.creds.url, c.creds.token, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
                     session=old_session.session)
    record("S12", "a session opened before `umcp restart` does not survive it", r.status in (400, 404), f"HTTP {r.status}")

    # ---- S16: several clients at once, each with its own session and its own question
    sx, sz, miny = c.spawn
    outcomes: dict[int, tuple[bool, str, str]] = {}
    clients: list[Mcp] = []

    def client(i: int) -> None:
        mm = Mcp(c.creds.url, c.creds.token, ip=fake_ip(), name=f"parallel-client-{i}")
        rr = mm.initialize()
        if rr.status != 200 or not mm.session:
            outcomes[i] = (False, "", f"initialize HTTP {rr.status}")
            return
        good = True
        for _ in range(3):
            r1, res1, _ = mm.tool("get_block", {"x": sx + i, "y": miny, "z": sz})
            good = good and tool_ok(r1, res1) and tool_data(res1).get("x") == sx + i
        r2, res2, _ = mm.tool("server_info")
        good = good and tool_ok(r2, res2)
        outcomes[i] = (good, mm.session or "", "")
        clients.append(mm)  # the session stays open until the console check below

    threads = [threading.Thread(target=client, args=(i,)) for i in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(120)
    sessions = {v[1] for v in outcomes.values() if v[1]}
    record("S16", "8 parallel clients each got their own session", len(sessions) == 8, f"{len(sessions)} distinct ids")
    record("S16", "every client got its own, correct answers (no cross-talk)",
           len(outcomes) == 8 and all(v[0] for v in outcomes.values()),
           [i for i, v in outcomes.items() if not v[0]])
    lines, _, _ = s.command("umcp sessions", quiet=2.0)
    seen = sum(1 for i in range(8) if any(f"parallel-client-{i}" in ln for ln in lines))
    record("S16", "`umcp sessions` on the console lists the connected clients", seen == 8, f"{seen}/8 names seen")
    for mm in clients:
        mm.close()

    # ---- S09 S10 S11 S12: regenerate everything while a session and an event stream are open
    old = c.creds
    victim = Mcp(old.url, old.token, name="victim-before-regenerate")
    victim.initialize()
    stream = SseStream(old.url, old.token)
    stream_open = stream.start()
    record("S12", "setup: a session and a legacy SSE stream are open before regenerate",
           bool(victim.session) and stream_open, f"stream status {stream.status}")
    new = rotate(c, "umcp regenerate all confirm")
    if not record("S09", "`umcp regenerate all confirm` produced new credentials", new is not None):
        raise Abort("regenerate did not produce new credentials")
    c.creds = new
    c.all_creds.append(new)
    record("S09", "the token and the endpoint id are both new", new.token != old.token
           and new.endpoint_id != old.endpoint_id)
    gen = read_json(c.data / "credentials.json").get("generation")
    record("S09", "the new credentials work", Mcp(new.url, new.token, name="after-regenerate").initialize().status == 200)
    check_dead(c, "S10", "regenerate all", old, new)
    ok_old = Mcp(old.url, old.token, name="old-token-reconnect")
    r = ok_old.initialize()
    record("S11", "a client holding the OLD credentials cannot reconnect", refused(r) and not ok_old.session,
           f"HTTP {r.status}")
    result, why = sdk_check(old.url, old.token or "")
    if result is None and "not installed" not in why:
        record("S11", "the official SDK cannot connect with the OLD credentials", True, why)
    elif result is not None:
        record("S11", "the official SDK cannot connect with the OLD credentials", False, "it connected")
    r = http_request("POST", old.url, old.token, {"jsonrpc": "2.0", "id": 5, "method": "tools/list"},
                     session=victim.session, headers={"X-Forwarded-For": fake_ip()})
    record("S12", "the old session with the old credentials is refused", refused(r), f"HTTP {r.status}")
    r = http_request("POST", new.url, new.token, {"jsonrpc": "2.0", "id": 6, "method": "tools/list"},
                     session=victim.session)
    record("S12", "the old SESSION ID is dead even when sent with the NEW valid credentials",
           r.status in (400, 404), f"HTTP {r.status}")
    closed = stream.closed.wait(15)
    record("S12", "the open event stream was closed by the server", closed,
           (stream.error or "ended") if closed else "still open after 15 s")
    lines, _, _ = s.command("umcp sessions", quiet=2.0)
    record("S12", "`umcp sessions` no longer lists the old client", not any("victim-before-regenerate" in ln for ln in lines))
    cj_text = (c.data / "credentials.json").read_text(encoding="utf-8")
    record("S09", "credentials.json holds none of the plaintext tokens issued so far",
           not any(cr.token and cr.token in cj_text for cr in c.all_creds),
           f"generation {gen} -> {read_json(c.data / 'credentials.json').get('generation')}")

    # token only
    prev = c.creds
    new = rotate(c, "umcp regenerate token confirm")
    if record("S09", "`regenerate token` issues a new token and keeps the endpoint", new is not None
              and new.token != prev.token and new.endpoint_id == prev.endpoint_id):
        c.creds = new
        c.all_creds.append(new)
        check_dead(c, "S10", "regenerate token", prev, new)
        record("S09", "the new token works", Mcp(new.url, new.token, name="after-token-rotation").initialize().status == 200)
    # endpoint only
    prev = c.creds
    new = rotate(c, "umcp regenerate endpoint confirm")
    if record("S09", "`regenerate endpoint` moves the URL and keeps the token", new is not None
              and new.endpoint_id != prev.endpoint_id and new.token == prev.token):
        c.creds = new
        c.all_creds.append(new)
        check_dead(c, "S10", "regenerate endpoint", prev, new)
        record("S09", "the new URL works", Mcp(new.url, new.token, name="after-endpoint-rotation").initialize().status == 200)

    # revoke
    prev = c.creds
    before = snapshot(c)
    s.send("umcp revoke all confirm")
    wait_credentials_changed(c, before)
    r = http_request("POST", prev.url, prev.token, {"jsonrpc": "2.0", "id": 7, "method": "tools/list"},
                     headers={"X-Forwarded-For": fake_ip()})
    record("S10", "`umcp revoke all confirm`: the revoked credentials are refused at once", refused(r), f"HTTP {r.status}")
    fresh = rotate(c, "umcp regenerate all confirm")
    if record("S09", "after a revoke, `regenerate all` brings the service back with new credentials",
              fresh is not None and fresh.token != prev.token):
        c.creds = fresh
        c.all_creds.append(fresh)
        record("S09", "and they work", Mcp(fresh.url, fresh.token, name="after-revoke").initialize().status == 200)
    c.generation = read_json(c.data / "credentials.json").get("generation")


# --------------------------------------------------------------------------------------------- phase 3

def phase3(c: SimpleNamespace) -> None:
    s = c.server
    creds = c.creds
    # an open session and stream that the shutdown must end
    keep = Mcp(creds.url, creds.token, name="open-during-shutdown")
    keep.initialize()
    stream = SseStream(creds.url, creds.token)
    stream.start()
    cj_before = (c.data / "credentials.json").read_bytes()
    code = s.stop()
    record("S13", "`stop` shuts the server down cleanly (exit code 0)", code == 0, f"exit code {code}")
    record("S13", "the plugin was disabled in an orderly way ('Disabling ...')",
           any(f"Disabling {PLUGIN}" in ln for ln in s.lines))
    record("S13", "the MCP port is closed after shutdown", wait_port(c.port, False, 15))
    record("S13", "the open event stream ended with the server", stream.closed.wait(10))
    record("S14", "credentials.json is unchanged by the shutdown", (c.data / "credentials.json").read_bytes() == cj_before)

    # change the port in config.yml while the server is down: it must be picked up at the next start
    new_port = free_port()
    patch_config(c.data / "config.yml", {("server", "port"): new_port})
    c.port = new_port
    s.start()
    ready = s.wait_for(r"Done \(", c.args.start_timeout)
    if not record("S13", "the server starts again", ready is not None):
        raise Abort("the server did not restart")
    record("S13", "the plugin is enabled again", any(f"Enabling {PLUGIN}" in ln for ln in s.lines))
    record("S14", "the changed server.port from config.yml is used after the restart", wait_port(new_port, True, 30),
           f"port {new_port}")
    new_url = rebase_url(creds.url, new_port)
    c.creds = creds.with_url(new_url)
    m = wait_mcp(new_url, creds.token, "after-server-restart", 30)
    r = m.last
    record("S13", "the SAME token and endpoint id still work after a full server restart",
           r.status == 200 and bool(m.session), f"HTTP {r.status}")
    record("S14", "credentials (token hash, endpoint) were loaded from disk, not re-created (same generation, same file)",
           r.status == 200 and read_json(c.data / "credentials.json").get("generation") == c.generation
           and (c.data / "credentials.json").read_bytes() == cj_before)
    r, tools = m.tools_list()
    record("S14", "the edited tools.groups settings are still in force after the restart (world tools listed)",
           WORLD_TOOLS <= {t.get("name") for t in tools})
    r2 = http_request("POST", new_url, creds.token, {"jsonrpc": "2.0", "id": 3, "method": "tools/list"},
                      session=keep.session)
    record("S13", "a session from before the restart is gone", r2.status in (400, 404), f"HTTP {r2.status}")
    record("S13", "no connection-info.txt is left over from the previous run",
           not (c.data / "connection-info.txt").exists())
    m.close()
    stale = [o for o in c.all_creds[:-1] if o.token != creds.token or o.endpoint_id != creds.endpoint_id]
    alive = []
    for old in stale:
        r = http_request("POST", rebase_url(old.url, new_port), old.token,
                         {"jsonrpc": "2.0", "id": 4, "method": "tools/list"}, headers={"X-Forwarded-For": fake_ip()})
        if not refused(r):
            alive.append(f"{mask(old.token)} -> HTTP {r.status}")
    record("S11", "every credential set invalidated before the restart is still invalid after it", not alive,
           alive[:2] or f"{len(stale)} old credential sets checked")


# --------------------------------------------------------------------------------------------- phase 4

def phase4(c: SimpleNamespace) -> None:
    s = c.server
    creds = c.creds
    sx, sz, miny = c.spawn
    # ---- approval flow of the external gateway for a write tool (world.require-confirmation is true)
    s.command("time set 1000", quiet=1.0)  # a known starting point, far from the 18000 the test will set
    m = Mcp(creds.url, creds.token, name="approval-client")
    m.initialize()

    def normal_world() -> dict:
        worlds = tool_data(m.tool("list_worlds")[1]).get("worlds", [])
        return next((w for w in worlds if w.get("environment") == "NORMAL"), {})

    r, res, _ = m.tool("set_time", {"time": "18000"})
    text = tool_text(res)
    mid = re.search(r"Approval id: ([A-Z0-9]{6})", text)
    record("S06", "a write tool is NOT executed on the first call; an approval id is returned",
           (res or {}).get("isError") is True and "NOT EXECUTED" in text and mid is not None, text[:100])
    if mid:
        approval = mid.group(1)
        before = normal_world()
        record("S06", "...and the world time was not changed", 0 <= (before.get("time") or 0) < 5000, str(before.get("time")))
        lines, _, _ = s.command("umcp pending", quiet=2.0)
        record("S06", "`umcp pending` on the console lists the waiting approval", any(approval in ln for ln in lines))
        r, res, _ = m.tool("set_time", {"time": "18000", "confirmation_id": approval})
        record("S06", "retrying before the admin approved is refused", (res or {}).get("isError") is True, tool_text(res)[:80])
        s.command(f"umcp confirm {approval}", quiet=2.0)
        r, res, _ = m.tool("set_time", {"time": "18000", "confirmation_id": approval})
        record("S06", "after `umcp confirm` the same call executes on the server", tool_ok(r, res)
               and tool_data(res).get("time") == 18000, tool_text(res)[:100])
        world = normal_world()
        record("S06", "list_worlds shows the new time of day (18000 plus the ticks that passed since)",
               18000 <= (world.get("time") or 0) <= 18000 + 3000, str(world.get("time")))
        lines, hit, _ = s.command("time query daytime", expect=r"The time is (\d+)", timeout=15)
        mt = next((re.search(r"The time is (\d+)", ln) for ln in lines if re.search(r"The time is (\d+)", ln)), None)
        record("S06", "the server's own `time query daytime` agrees (the change really happened in the game)",
               mt is not None and 18000 <= int(mt.group(1)) <= 18000 + 3000, mt.group(0) if mt else "no answer")
        r, res, _ = m.tool("set_time", {"time": "18000", "confirmation_id": approval})
        record("S06", "an approval works exactly once", (res or {}).get("isError") is True, tool_text(res)[:80])
    r, res, err = m.tool("run_command", {"command": "say hi"})
    record("S06", "run_command (console group, disabled) is refused", err is not None or (res or {}).get("isError") is True)
    m.close()

    # ---- S15: many clients hammer the server thread while the console is polled
    calls = [("server_info", {}), ("list_worlds", {}), ("list_players", {}),
             ("scan_area", {"x": sx, "y": miny + 2, "z": sz, "radius": 8}),
             ("get_block", {"x": sx, "y": miny, "z": sz}), ("get_highest_block", {"x": sx, "z": sz})]
    stats = {"ok": 0, "busy": 0, "error": 0, "exception": 0}
    latencies: list[float] = []
    lock = threading.Lock()
    clients_n, rounds = c.args.load_clients, c.args.load_rounds

    def worker(i: int) -> None:
        mm = Mcp(creds.url, creds.token, ip=fake_ip(), name=f"load-{i}")
        if mm.initialize().status != 200:
            with lock:
                stats["error"] += rounds
            return
        for k in range(rounds):
            name, args = calls[(i + k) % len(calls)]
            t0 = time.monotonic()
            try:
                rr, res_, err_ = mm.tool(name, args, timeout=45)
                dt = time.monotonic() - t0
                kind = "ok" if tool_ok(rr, res_) else ("busy" if "busy" in tool_text(res_).lower() else "error")
            except Exception:  # noqa: BLE001 - timeouts and resets are what this test looks for
                dt, kind = time.monotonic() - t0, "exception"
            with lock:
                stats[kind] += 1
                latencies.append(dt)
        mm.close()

    probes: list[float | None] = []
    stop = threading.Event()

    def probe() -> None:
        while not stop.is_set():
            _, hit, dt = s.command("list", expect=LIST_RE.pattern, timeout=30)
            probes.append(dt if hit else None)
            time.sleep(0.3)

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(clients_n)]
    pt = threading.Thread(target=probe)
    pt.start()
    t0 = time.monotonic()
    for t in threads:
        t.start()
    for t in threads:
        t.join(300)
    elapsed = time.monotonic() - t0
    stop.set()
    pt.join(60)
    total = sum(stats.values())
    info(f"load: {clients_n} clients x {rounds} calls in {elapsed:.1f}s -> {stats}; tool latency "
         f"median {statistics.median(latencies) if latencies else 0:.3f}s max {max(latencies, default=0):.3f}s")
    answered = [p for p in probes if p is not None]
    record("S15", f"{total} tool calls from {clients_n} clients all came back (none timed out or reset)",
           total == clients_n * rounds and stats["exception"] == 0, str(stats))
    record("S15", "at least half of the calls succeeded (the rest may be refused as 'busy', which is by design)",
           stats["ok"] >= total / 2 and stats["error"] == 0, str(stats))
    record("S15", "the console kept answering while the tools were being called (no probe lost, none slower than 15 s)",
           len(probes) > 0 and len(answered) == len(probes) and max(answered, default=0) < 15,
           f"{len(probes)} probes, max {max(answered, default=0):.2f}s, median "
           f"{statistics.median(answered) if answered else 0:.2f}s")
    record("S15", "Paper's watchdog never fired ('A single server tick took ...')",
           not any("single server tick took" in ln for ln in s.lines))
    after = Mcp(creds.url, creds.token, name="after-load")
    after.initialize()
    r, res, _ = after.tool("server_info")
    record("S15", "the server answers normally after the load", tool_ok(r, res), str(tool_data(res).get("tps_1m_5m_15m")))
    after.close()
    behind = sum(1 for ln in s.lines if "Can't keep up" in ln)
    info(f"'Can't keep up' warnings during the whole run: {behind} (informational; a CI runner is slow)")

    run_command_checks(c)

    # ---- secrets must not show up in the console or in any log file
    leaks = []
    files = list((c.root / "logs").glob("*.log")) + list(c.data.glob("*.log"))
    blobs = {"console": "\n".join(s.history)}
    for f in files:
        try:
            blobs[f.name] = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            pass
    for secret in SECRETS:
        for where, blob in blobs.items():
            if secret in blob:
                leaks.append(f"{where}: {mask(secret)}")
    record("S02", "no token or endpoint id appears in the console output or in any log file of the whole run",
           not leaks, leaks[:3])
    audit = "\n".join(v for k, v in blobs.items() if k.startswith("audit"))
    if audit:
        record("S09", "the audit log records credential changes", "credentials" in audit.lower(), "")


# --------------------------------------------------------------------------------------------- run_command

def run_command_checks(c: SimpleNamespace) -> None:
    """run_command for real, through the external gateway only (AI Chat never gets it): the console group is switched on
    with an allow-list, every command that could run still waits for an admin's approval, and what ran is judged by the
    server's own console and files, not by the tool's answer. What can never run (the hard-deny list, the block and item
    deny-lists, the allow-list, the limits) has to be refused at once, without an approval request."""
    s = c.server
    cfg = c.data / "config.yml"
    sx, sz, miny = c.spawn
    settings = {("tools", "groups", "console", "enabled"): True,
                ("tools", "groups", "world", "enabled"): True,
                ("tools", "groups", "player", "enabled"): True,
                # stop, op and return are listed on purpose: the hard-deny list has to win over the allow-list
                ("tools", "run-command", "allowed"): ["say", "me", "time set", "setblock", "stop", "op", "return"],
                ("tools", "run-command", "capture-output"): False}
    patch_config(cfg, settings)
    s.command("umcp restart", timeout=60, quiet=3.0)
    if not record("S06", "run_command: the MCP service is back after switching the console group on",
                  wait_port(c.port, True, 30)):
        return
    m = wait_mcp(c.creds.url, c.creds.token, "run-command-client", 30)
    _, tools = m.tools_list()
    record("S05", "with the console group enabled, tools/list offers run_command",
           "run_command" in {t.get("name") for t in tools})

    def said(text: str) -> list[str]:
        """Console lines showing that `say <text>` really ran: "[Sender] <text>" at the end of the line."""
        rx = re.compile(r"\]\s*" + re.escape(text) + r"\s*$")
        return [ln for ln in s.lines if rx.search(ln)]

    def dispatched(command: str) -> bool:
        # only the first line: a console line ends at a line break, so a two-line command could never match as a whole
        first = command.splitlines()[0]
        return any(f"AI run_command: {first}" in ln for ln in s.lines)

    def call(command: str, approval: str | None = None) -> tuple[dict | None, str]:
        args = {"command": command} if approval is None else {"command": command, "confirmation_id": approval}
        _, res, err = m.tool("run_command", args)
        return res, tool_text(res) if res else str(err)

    def ask_approval(command: str) -> str | None:
        res, text = call(command)
        found = re.search(r"Approval id: ([A-Z0-9]{6})", text)
        ok = (res or {}).get("isError") is True and "NOT EXECUTED" in text and found is not None
        record("S06", f"run_command {command!r}: the first call runs nothing and returns an approval id",
               ok and not dispatched(command), text[:90])
        return found.group(1) if found else None

    def approved_run(command: str) -> tuple[dict | None, str]:
        approval = ask_approval(command)
        if approval is None:
            return None, "no approval id"
        s.command(f"umcp confirm {approval}", quiet=1.5)
        return call(command, approval)

    # ---- an allowed command: nothing before the approval, exactly one run after it
    command = "say e2e-run-approved"
    approval = ask_approval(command)
    if approval is not None:
        res, text = call(command, approval)
        record("S06", "retrying run_command before the admin approved is refused and nothing runs",
               (res or {}).get("isError") is True and "not approved" in text and not said("e2e-run-approved"), text[:90])
        s.command(f"umcp confirm {approval}", quiet=1.5)
        res, text = call(command, approval)
        data = tool_data(res)
        hit = s.wait_for(r"\]\s*e2e-run-approved\s*$", 15)
        record("S06", "after `umcp confirm` the command really runs: the server's own console shows the message",
               (res or {}).get("isError") is not True and data.get("success") is True and data.get("command") == command
               and hit is not None and dispatched(command), (said("e2e-run-approved") or ["no line"])[-1][-70:])
        res, text = call(command, approval)
        time.sleep(1.0)
        record("S06", "the approval works once: a second use is refused and the command does not run again",
               (res or {}).get("isError") is True and len(said("e2e-run-approved")) == 1,
               f"{len(said('e2e-run-approved'))} run(s); {text[:60]}")

    # ---- a denied request
    command = "say e2e-run-denied"
    approval = ask_approval(command)
    if approval is not None:
        s.command(f"umcp deny {approval}", quiet=1.5)
        res, text = call(command, approval)
        time.sleep(1.0)
        record("S06", "after `umcp deny` the command is refused and never runs",
               (res or {}).get("isError") is True and "denied" in text and not said("e2e-run-denied")
               and not dispatched(command), text[:90])

    # ---- what can never run is refused at once: no approval request, nothing waiting for an admin
    def waiting() -> list[str]:
        """The entries `umcp pending` lists on the console."""
        lines, _, _ = s.command("umcp pending", quiet=2.0)
        return [ln for ln in lines if "| tool " in ln]

    def weather() -> tuple[bool, bool]:
        worlds = tool_data(m.tool("list_worlds")[1]).get("worlds", [])
        w = next((w for w in worlds if w.get("environment") == "NORMAL"), {})
        return bool(w.get("raining")), bool(w.get("thundering"))

    # the premise for refusing `return`: on this server the console runs any command through it
    lines, hit, _ = s.command("return run say e2e-return-probe", expect=r"\]\s*e2e-return-probe\s*$", timeout=10)
    record("S06", "`return run` really runs a command on this server, which is why run_command refuses it", hit,
           (said("e2e-return-probe") or ["no line"])[-1][-70:])

    before_weather = weather()
    cj_before = (c.data / "credentials.json").read_bytes()
    ops = c.root / "ops.json"
    ops_before = ops.read_bytes() if ops.exists() else b""
    # one legitimate request stays waiting meanwhile, so an empty listing cannot pass for the wrong reason
    legit = ask_approval("say e2e-still-waiting")
    listed_before = waiting()
    record("S06", "`umcp pending` lists a legitimate request that is waiting",
           legit is not None and len(listed_before) == 1 and legit in listed_before[0], listed_before[-2:])
    mark = s.mark()
    never = [
        ("weather thunder", "not in tools.run-command.allowed"),
        ("time add 5000", "not in tools.run-command.allowed"),
        ("stop", "can never be run"),
        ("minecraft:stop", "can never be run"),
        ("op E2eMallory", "can never be run"),
        ("umcp regenerate all confirm", "can never be run"),
        ("return run stop", "can never be run"),
        (f"setblock {sx} {miny + 5} {sz} command_block", "can never be run"),
        ("say e2e-injected\nstop", "control, line-break"),
    ]
    for command, reason in never:
        res, text = call(command)
        record("S06", f"run_command {command!r}: refused at once ({reason}), no approval id, not dispatched",
               (res or {}).get("isError") is True and reason in text and "Approval id" not in text
               and not dispatched(command), text[:110])

    spot = {"x": sx, "y": miny + 5, "z": sz}
    area = {"x1": sx, "y1": miny + 5, "z1": sz, "x2": sx + 1, "y2": miny + 5, "z2": sz + 1}
    for tool, args, reason, what in [
        ("set_block", {**spot, "block": "command_block"}, "can never be placed", "set_block command_block"),
        ("set_block", {**spot, "block": "minecraft:chain_command_block[facing=up]"}, "can never be placed",
         "set_block chain_command_block[facing=up]"),
        ("fill_blocks", {**area, "block": "repeating_command_block"}, "can never be placed",
         "fill_blocks repeating_command_block"),
        ("fill_blocks", {"x1": 0, "y1": miny + 5, "z1": 0, "x2": 40, "y2": miny + 25, "z2": 40, "block": "stone"},
         "the limit is", "fill_blocks over the size limit"),
        ("give_item", {"player": "E2eNobody", "item": "command_block"}, "can never be given",
         "give_item command_block"),
        ("set_time", {"time": "25000"}, "'time' must be", "set_time 25000"),
    ]:
        _, res, err = m.tool(tool, args)
        text = tool_text(res) if res else str(err)
        record("S06", f"{what}: refused at once ({reason}), no approval id",
               (res or {}).get("isError") is True and reason in text and "Approval id" not in text, text[:110])

    still = waiting()
    record("S06", "`umcp pending` still lists only the legitimate request: none of the refused calls is waiting",
           legit is not None and len(still) == 1 and legit in still[0], still[-3:])
    asked = [ln for ln in s.lines[mark:] if re.search(r"xin phê duyệt|requested by an external MCP client", ln)]
    record("S06", "...and the admins were asked about none of them", not asked, asked[-2:])
    if legit:
        s.command(f"umcp deny {legit}", quiet=1.5)

    # an allowed block on the same server still asks: the early check refuses only what cannot run
    _, res, err = m.tool("set_block", {**spot, "block": "stone"})
    text = tool_text(res) if res else str(err)
    found = re.search(r"Approval id: ([A-Z0-9]{6})", text)
    entries = waiting()
    record("S06", "an allowed set_block still asks for approval and is listed",
           found is not None and len(entries) == 1 and found.group(1) in entries[0] and "set_block" in entries[0],
           text[:90])
    if found:
        s.command(f"umcp deny {found.group(1)}", quiet=1.5)

    time.sleep(2.0)
    _, listed, _ = s.command("list", expect=LIST_RE.pattern, timeout=20)
    record("S06", "after all those refusals the server is still running and nothing they asked for happened",
           listed and not any("Stopping server" in ln for ln in s.lines) and not said("e2e-injected")
           and weather() == before_weather, f"weather {before_weather} -> {weather()}")
    record("S09", "the refused `umcp regenerate` changed no credentials and the refused `op` made nobody an operator",
           (c.data / "credentials.json").read_bytes() == cj_before
           and (ops.read_bytes() if ops.exists() else b"") == ops_before)
    m.close()

    # ---- capture-output: true sends the command's output back to the AI (a different server API)
    settings[("tools", "run-command", "capture-output")] = True
    patch_config(cfg, settings)
    s.command("umcp restart", timeout=60, quiet=3.0)
    if not record("S06", "run_command: the MCP service is back with capture-output on", wait_port(c.port, True, 30)):
        return
    m = wait_mcp(c.creds.url, c.creds.token, "run-command-capture", 30)
    res, text = approved_run("time set 6000")
    data = tool_data(res)
    output = data.get("output") or []
    lines, _, _ = s.command("time query daytime", expect=r"The time is (\d+)", timeout=15)
    mt = next((m_ for m_ in (re.search(r"The time is (\d+)", ln) for ln in lines) if m_), None)
    record("S06", "with capture-output the approved `time set 6000` changes the server's time and returns its output",
           (res or {}).get("isError") is not True and data.get("success") is True and any("6000" in o for o in output)
           and mt is not None and 6000 <= int(mt.group(1)) <= 9000,
           f"output {output[:2]}; {mt.group(0) if mt else 'no answer'}")
    res, text = approved_run("say e2e-run-captured")
    s.wait_for(r"\]\s*e2e-run-captured\s*$", 15)
    shown = said("e2e-run-captured")
    record("S06", "with capture-output an approved `say` reaches the chat once, in the name of Server",
           (res or {}).get("isError") is not True and len(shown) == 1 and "[Server] e2e-run-captured" in shown[0],
           (shown or ["no line"])[-1][-90:])
    res, text = approved_run("me e2e-me-captured")
    emote = re.compile(r"\*\s*Server\s+e2e-me-captured\s*$")
    s.wait_for(emote.pattern, 15)
    emotes = [ln for ln in s.lines if emote.search(ln)]
    record("S06", "...and so does `me`", (res or {}).get("isError") is not True and len(emotes) == 1,
           (emotes or ["no line"])[-1][-90:])
    m.close()
    named = [ln for ln in s.history if "FeedbackForwardingSender" in ln]
    record("S06", "no console line of the whole run shows the name FeedbackForwardingSender", not named, named[-2:])

    # ---- the audit log: every attempt is recorded, and "ok" only for the three commands that ran
    rows = []
    for f in sorted(c.data.glob("audit*.log")):
        for ln in f.read_text(encoding="utf-8", errors="replace").splitlines():
            try:
                rows.append(json.loads(ln))
            except ValueError:
                pass
    calls = [r for r in rows if r.get("event") == "tool.call" and r.get("tool") == "run_command"]
    ran = [r for r in calls if r.get("status") == "ok"]
    refused = [r for r in calls if r.get("status") == "refused"]
    asked = [r for r in rows if r.get("event") == "approval.requested" and r.get("tool") == "run_command"]
    wanted = ["e2e-run-approved", "time set 6000", "e2e-run-captured", "e2e-me-captured"]
    record("S06", "the audit log records every run_command call: ok only for the four that ran",
           len(ran) == len(wanted) and all(any(w in str(r.get("args")) for r in ran) for w in wanted),
           f"{len(calls)} calls, {len(ran)} ok")
    record("S06", "...refused for every command that can never run, and approval requested only for the others",
           len(refused) == len(never) and len(asked) == 6,
           f"{len(refused)} refused of {len(never)}, {len(asked)} approval requests")


# --------------------------------------------------------------------------------------------- phase 5

def phase5(c: SimpleNamespace) -> None:
    """Paper (not vanilla) leaves pause-when-empty-seconds off because it is 'incompatible with what plugins expect'.
    If an admin turns it on, do tool calls still get served while nobody is online?"""
    s = c.server
    s.stop()
    written = re.search(r"(?m)^pause-when-empty-seconds=(.*)$",
                        (c.root / "server.properties").read_text(encoding="utf-8"))
    info("pause-when-empty-seconds as Paper itself wrote it: " + (written.group(1) if written else "(not there)"))
    patch_server_properties(c.root, {"pause-when-empty-seconds": "10"})
    s.start()
    if s.wait_for(r"Done \(", c.args.start_timeout) is None:
        record("X01", "pause-when-empty: the server starts with pause-when-empty-seconds=10", False)
        return
    announced = s.wait_for(r"(?i)\bpausing\b", 40)
    info("console line about pausing: " + (announced[1].string if announced else "(none within 40 s)"))

    def console_time(command: str) -> int | None:
        lines, _, _ = s.command(command, expect=r"The time is (\d+)", timeout=20)
        found = re.search(r"The time is (\d+)", "\n".join(lines))
        return int(found.group(1)) if found else None

    def frozen() -> tuple[bool, str]:
        """A running server adds about 100 game ticks in 5 seconds; a paused one adds none."""
        first = console_time("time query gametime")
        time.sleep(5)
        second = console_time("time query gametime")
        still = first is not None and second is not None and second - first < 20
        return still, f"gametime {first} -> {second} in 5 s"

    still, detail = frozen()
    record("X01", "with pause-when-empty-seconds=10 and nobody online the server really is paused", still, detail)
    m = wait_mcp(c.creds.url, c.creds.token, "while-paused", 30)

    def served(what: str, name: str, args: dict, good) -> None:
        t0 = time.monotonic()
        r, res, _ = m.tool(name, args, timeout=30)
        record("X01", what, tool_ok(r, res) and good(tool_data(res)),
               f"{time.monotonic() - t0:.2f}s; {tool_text(res)[:110]}")

    sx, sz, miny = c.spawn
    served("while paused, server_info is answered", "server_info", {}, bool)
    served("while paused, get_block reads the world", "get_block", {"x": sx, "y": miny, "z": sz},
           lambda d: d.get("type") == "minecraft:bedrock")
    r, res, _ = m.tool("set_time", {"time": "13000"}, timeout=30)
    asked = re.search(r"Approval id: ([A-Z0-9]{6})", tool_text(res))
    if asked:
        s.command(f"umcp confirm {asked.group(1)}", timeout=20)
        served("while paused, an approved set_time is executed", "set_time",
               {"time": "13000", "confirmation_id": asked.group(1)}, lambda d: d.get("time") == 13000)
        daytime = console_time("time query daytime")
        record("X01", "while paused, the server's own clock shows the time that was set",
               daytime is not None and 13000 <= daytime < 13100, str(daytime))
    else:
        record("X01", "while paused, a write tool asks for approval", False, tool_text(res)[:110])
    still, detail = frozen()
    record("X01", "the server was still paused after serving those calls", still, detail)
    m.close()


# --------------------------------------------------------------------------------------------- main

def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--plugin-jar", type=Path, required=True, help="the built UniversalMinecraftMCP.jar")
    g = p.add_mutually_exclusive_group(required=True)
    g.add_argument("--paper-jar", type=Path, help="an existing Paper server jar")
    g.add_argument("--paper-version", help="download the newest STABLE Paper build of this version (needs --contact)")
    p.add_argument("--contact", help="URL or e-mail put into the User-Agent for the PaperMC download service")
    p.add_argument("--workdir", type=Path, help="server folder (must not exist or be empty); default: a temp dir")
    p.add_argument("--java", default="java")
    p.add_argument("--heap", default="1536M")
    p.add_argument("--start-timeout", type=float, default=420.0)
    p.add_argument("--load-clients", type=int, default=10)
    p.add_argument("--load-rounds", type=int, default=20)
    p.add_argument("--check-empty-pause", action="store_true", help="phase 5: pause-when-empty-seconds=10")
    p.add_argument("--accept-eula", action="store_true",
                   help="you accept the Minecraft EULA (https://aka.ms/MinecraftEULA); required")
    p.add_argument("--report", type=Path, help="write a JSON report here")
    return p.parse_args()


def summary(meta: dict, report: Path | None) -> int:
    log("\n==================== SUMMARY ====================")
    failed = False
    for key, title in SPEC.items():
        rows = [r for r in RESULTS if r["spec"] == key]
        if not rows:
            status = "NOT RUN"
            failed = True
        elif all(r["ok"] for r in rows):
            status = "PASS"
        else:
            status = "FAIL"
            failed = True
        log(f"{key}  {status:8} {title}  ({sum(r['ok'] for r in rows)}/{len(rows)} checks)")
    for key, title in EXTRA.items():
        rows = [r for r in RESULTS if r["spec"] == key]
        if rows:
            log(f"{key}  {'PASS' if all(r['ok'] for r in rows) else 'FAIL':8} {title}  (extra, does not decide the exit code)")
    bad = [r for r in RESULTS if not r["ok"]]
    log(f"{len(RESULTS) - len(bad)} checks passed, {len(bad)} failed")
    for r in bad:
        log(f"  FAIL {r['spec']} {r['check']}  -- {r['detail'][:160]}")
    if report:
        report.write_text(json.dumps({"meta": meta, "specs": SPEC, "extra": EXTRA, "results": RESULTS},
                                     indent=2, ensure_ascii=False), encoding="utf-8")
        log(f"report written to {report}")
    return 1 if failed else 0


def main() -> int:
    args = parse_args()
    if not args.accept_eula:
        print("The Minecraft EULA (https://aka.ms/MinecraftEULA) has to be accepted by YOU before a server may run.\n"
              "Read it, and if you accept, pass --accept-eula. This script never accepts it for you.", file=sys.stderr)
        return 2
    if args.paper_version and not args.contact:
        print("--contact is required with --paper-version (the PaperMC download service wants a contact in the "
              "User-Agent).", file=sys.stderr)
        return 2
    if not args.plugin_jar.is_file():
        print(f"plugin jar not found: {args.plugin_jar}", file=sys.stderr)
        return 2
    root = (args.workdir or Path(tempfile.mkdtemp(prefix="umcp-paper-"))).resolve()
    if root.exists() and any(root.iterdir()):
        print(f"work directory {root} is not empty", file=sys.stderr)
        return 2
    root.mkdir(parents=True, exist_ok=True)
    meta: dict = {"started": time.strftime("%Y-%m-%d %H:%M:%S %z"), "python": sys.version.split()[0],
                  "java": java_version(args.java), "plugin_jar_sha256": sha256_file(args.plugin_jar)}
    server: Server | None = None
    try:
        if args.paper_jar:
            paper_jar = args.paper_jar.resolve()
            meta["paper"] = {"jar": paper_jar.name, "sha256": sha256_file(paper_jar)}
        else:
            paper_jar, meta["paper"] = fetch_paper(args.paper_version, root.parent / (root.name + "-download"), args.contact)
        info(f"Paper: {meta['paper']}")
        info(f"Java: {meta['java']}")
        mc_port = free_port()
        c = SimpleNamespace(args=args, root=root, data=root / "plugins" / PLUGIN, port=8765, all_creds=[],
                            creds=None, spawn=(0, 0, -64), generation=None)
        if not wait_port(c.port, False, 1):
            raise Abort(f"port {c.port} (the sample config's MCP port) is already in use on this machine")
        seed_server(root, args.plugin_jar, mc_port, eula=True)
        server = Server(args.java, paper_jar, root, args.heap)
        c.server = server
        phase1(c)
        phase2(c)
        phase3(c)
        phase4(c)
        if args.check_empty_pause:
            phase5(c)
    except Abort as exc:
        log(f"[ABORT] {exc}")
        record("S01", "the run could be completed", False, str(exc))
    except Exception as exc:  # noqa: BLE001 - report it, do not lose the results gathered so far
        import traceback
        log("[ABORT] unexpected error:\n" + scrub(traceback.format_exc()))
        record("S01", "the run could be completed", False, f"{type(exc).__name__}: {exc}")
    finally:
        if server is not None:
            server.stop(60)
            server.kill()
    meta["finished"] = time.strftime("%Y-%m-%d %H:%M:%S %z")
    return summary(meta, args.report)


if __name__ == "__main__":
    sys.exit(main())
