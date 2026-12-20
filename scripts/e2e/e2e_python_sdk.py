#!/usr/bin/env python3
"""
End-to-end check of the Universal Minecraft MCP Connector gateway with the OFFICIAL MCP Python SDK
(PyPI package ``mcp``) as the client.

What this is
    A real, independent MCP client library speaking real HTTP to the real gateway, in a separate OS process
    (``HarnessMain``): authentication, both protocol eras (legacy handshake and the stateless 2026-07-28 era),
    both transports (Streamable HTTP, legacy SSE), tool listing and calling, the approval flow, credential
    regeneration/revocation, restart persistence and concurrent clients.

What this is NOT
    * It is not a Minecraft test: the tools are the ``test_*`` tools and the "main thread" is a stand-in thread.
      Nothing here proves behaviour on a Paper server.
    * It says nothing about ChatGPT, Claude, Gemini or any other AI platform: it only shows that one independent
      client implementation (the official Python SDK) interoperates with the gateway.

Usage:  e2e_python_sdk.py --classpath <main-classes>:<test-classes> [--report result.json]
"""
from __future__ import annotations

import argparse
import asyncio
import json
import os
import sys
import time
import warnings
from contextlib import AsyncExitStack, asynccontextmanager
from importlib import metadata

import httpx2
from mcp import Client, Implementation, MCPError
from mcp.client.sse import sse_client
from mcp.client.streamable_http import streamable_http_client

RESULTS: list[dict] = []
LEGACY_VERSIONS = {"2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25"}
MODERN_VERSION = "2026-07-28"
SERVER_NAME = "universal-minecraft-mcp"


def record(name: str, ok: bool, detail: str = "") -> bool:
    RESULTS.append({"check": name, "ok": bool(ok), "detail": detail})
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f"  -- {detail}" if detail else ""), flush=True)
    return bool(ok)


def flatten(exc: BaseException) -> list[BaseException]:
    """Unwraps (nested) exception groups, which anyio task groups produce."""
    if isinstance(exc, BaseExceptionGroup):
        out: list[BaseException] = []
        for inner in exc.exceptions:
            out.extend(flatten(inner))
        return out
    return [exc]


def describe(exc: BaseException) -> str:
    parts = []
    for e in flatten(exc):
        if isinstance(e, MCPError):
            parts.append(f"MCPError(code={e.code}, message={e.message!r})")
        else:
            parts.append(f"{type(e).__name__}: {e}"[:200])
    return "; ".join(parts)


# ----------------------------------------------------------------------------------------- Java harness control


class JavaHarness:
    """Starts HarnessMain and talks to it with one JSON line per command/event."""

    def __init__(self, classpath: str, args: list[str] | None = None) -> None:
        self.classpath = classpath
        self.args = args or []
        self.proc: asyncio.subprocess.Process | None = None
        self.log: list[dict] = []
        self.port = 0
        self.token: str | None = None
        self.endpoint: str | None = None
        self._pump_task: asyncio.Task | None = None

    async def start(self) -> None:
        self.proc = await asyncio.create_subprocess_exec(
            "java", "-cp", self.classpath, "vn.uiacat.umcp.core.HarnessMain", *self.args,
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
        self._pump_task = asyncio.create_task(self._pump())
        ready = await self.take("ready", 60)
        self.port = int(ready["port"])
        self.token = ready["token"]
        self.endpoint = ready["endpoint"]

    async def _pump(self) -> None:
        assert self.proc and self.proc.stdout
        while True:
            line = await self.proc.stdout.readline()
            if not line:
                return
            try:
                self.log.append(json.loads(line))
            except ValueError:
                continue  # not one of ours

    async def take(self, name: str, timeout: float = 15.0) -> dict:
        deadline = time.monotonic() + timeout
        while True:
            for ev in self.log:
                if ev.get("event") in (name, "error") and not ev.get("_used"):
                    ev["_used"] = True
                    if ev["event"] == "error":
                        raise RuntimeError(f"harness error: {ev.get('message')}")
                    return ev
            if time.monotonic() > deadline:
                raise TimeoutError(f"no '{name}' event within {timeout}s")
            await asyncio.sleep(0.02)

    async def ask(self, command: str, expect: str, timeout: float = 20.0) -> dict:
        assert self.proc and self.proc.stdin
        self.proc.stdin.write((command + "\n").encode())
        await self.proc.stdin.drain()
        return await self.take(expect, timeout)

    # -- convenience wrappers that keep the harness' idea of the current credentials
    async def regenerate(self, scope: str = "all") -> dict:
        ev = await self.ask(f"regenerate {scope}", "regenerated")
        if ev.get("token"):
            self.token = ev["token"]
        if ev.get("endpoint"):
            self.endpoint = ev["endpoint"]
        return ev

    async def metrics(self) -> dict:
        return await self.ask("metrics", "metrics")

    async def restart(self) -> None:
        ev = await self.ask("restart", "restarted", 40)
        self.endpoint = ev.get("endpoint")

    def url(self, endpoint: str | None = None) -> str:
        e = self.endpoint if endpoint is None else endpoint
        return f"http://127.0.0.1:{self.port}/mcp" + (f"/{e}" if e else "")

    async def stop(self) -> None:
        if self.proc and self.proc.returncode is None:
            try:
                assert self.proc.stdin
                self.proc.stdin.write(b"quit\n")
                await self.proc.stdin.drain()
                await asyncio.wait_for(self.proc.wait(), 15)
            except Exception:
                self.proc.kill()
        if self._pump_task:
            self._pump_task.cancel()


# ----------------------------------------------------------------------------------------- client helpers

CLIENT_INFO = Implementation(name="umcp-e2e-python-sdk", version="1")


def bearer(token: str | None) -> dict:
    return {"Authorization": f"Bearer {token}"} if token else {}


@asynccontextmanager
async def connect(kind: str, url: str, token: str | None, mode: str):
    """An initialised official-SDK Client. kind: 'http' (Streamable HTTP) or 'sse' (legacy SSE)."""
    if kind == "http":
        async with httpx2.AsyncClient(headers=bearer(token), timeout=httpx2.Timeout(20.0), trust_env=False) as http:
            transport = streamable_http_client(url, http_client=http)
            async with Client(transport, mode=mode, client_info=CLIENT_INFO) as client:
                yield client
    elif kind == "sse":
        transport = sse_client(url + "/sse", headers=bearer(token), timeout=10, sse_read_timeout=60)
        async with Client(transport, mode=mode, client_info=CLIENT_INFO) as client:
            yield client
    else:
        raise ValueError(kind)


def text_of(result) -> str:
    return "\n".join(getattr(b, "text", "") or "" for b in result.content)


def is_error(result) -> bool:
    return bool(getattr(result, "is_error", False))


def data_of(result) -> dict:
    try:
        return json.loads(text_of(result))
    except ValueError:
        return {}


async def must_fail(coro, timeout: float = 20.0) -> tuple[bool, str]:
    """Runs ``coro`` expecting it to be rejected. Returns (rejected, description)."""
    try:
        await asyncio.wait_for(coro, timeout)
    except asyncio.TimeoutError:
        return False, "timed out (no rejection observed)"
    except BaseException as exc:  # noqa: BLE001 - any failure counts, the description says which
        return True, describe(exc)
    return False, "it succeeded"


async def try_connect(kind: str, url: str, token: str | None, mode: str) -> tuple[bool, str]:
    """True if a client could connect, list tools and call a tool."""
    try:
        async with connect(kind, url, token, mode) as c:
            await asyncio.wait_for(c.list_tools(), 15)
            r = await asyncio.wait_for(c.call_tool("test_echo", {"text": "probe"}), 15)
            return (not is_error(r)), "connected and called a tool"
    except BaseException as exc:  # noqa: BLE001
        return False, describe(exc)


# ----------------------------------------------------------------------------------------- scenarios


async def scenario_legacy_streamable_http(h: JavaHarness) -> None:
    section = "legacy Streamable HTTP"
    async with connect("http", h.url(), h.token, "legacy") as c:
        record(f"{section}: initialize handshake", c.protocol_version in LEGACY_VERSIONS
               and c.server_info is not None and c.server_info.name == SERVER_NAME,
               f"protocol={c.protocol_version} server={c.server_info.name if c.server_info else None}")
        tools = await c.list_tools()
        names = sorted(t.name for t in tools.tools)
        record(f"{section}: tools/list returns the registered tools",
               {"test_echo", "test_thread", "test_slow", "test_block_main", "test_write"} <= set(names),
               ", ".join(names))
        echo_tool = next((t for t in tools.tools if t.name == "test_echo"), None)
        schema = getattr(echo_tool, "input_schema", None) or getattr(echo_tool, "inputSchema", None) or {}
        record(f"{section}: tool schema is delivered", "text" in (schema.get("properties") or {}), json.dumps(schema)[:160])

        r = await c.call_tool("test_echo", {"text": "xin chào Mèo 🐱"})
        record(f"{section}: tools/call returns the real result",
               not is_error(r) and data_of(r).get("echo") == "xin chào Mèo 🐱", text_of(r)[:120])

        r = await c.call_tool("test_thread", {})
        d = data_of(r)
        record(f"{section}: game-side work runs on the game thread, not the HTTP thread",
               d.get("gameSide") == "fake-main-thread" and d.get("callerIsGameThread") is False, text_of(r)[:120])

        bad, why = await must_fail(c.call_tool("test_slow", {"ms": 10}))  # required 'text' is missing
        if not bad:  # a tool-level error result is the other legitimate way to refuse
            r = await c.call_tool("test_slow", {"ms": 10})
            bad = is_error(r)
            why = text_of(r)[:120]
        record(f"{section}: arguments are validated against the schema", bad, why)

        bad, why = await must_fail(c.call_tool("no_such_tool", {}))
        if not bad:
            r = await c.call_tool("no_such_tool", {})
            bad = is_error(r)
            why = text_of(r)[:120]
        record(f"{section}: unknown tool is refused", bad, why)

        ok = True
        try:
            with warnings.catch_warnings():  # the SDK notes that ping no longer exists in the 2026 era; this is legacy
                warnings.simplefilter("ignore")
                await asyncio.wait_for(c.send_ping(), 10)
        except BaseException as exc:  # noqa: BLE001
            ok = False
            why = describe(exc)
        record(f"{section}: ping", ok, "" if ok else why)


async def scenario_approval(h: JavaHarness) -> None:
    section = "approval flow"
    async with connect("http", h.url(), h.token, "legacy") as c:
        first = await c.call_tool("test_write", {"value": "x"})
        text = text_of(first)
        import re
        m = re.search(r"Approval id: ([A-Z0-9]{6})", text)
        record(f"{section}: a high-impact tool is NOT executed on the first call",
               is_error(first) and "NOT EXECUTED" in text and m is not None, text[:100].replace("\n", " "))
        if not m:
            return
        approval_id = m.group(1)
        ev = await h.take("confirmation", 10)
        record(f"{section}: the admin is notified out of band", ev.get("id") == approval_id and ev.get("tool") == "test_write",
               f"id={ev.get('id')} tool={ev.get('tool')}")
        early = await c.call_tool("test_write", {"value": "x", "confirmation_id": approval_id})
        record(f"{section}: retrying before the admin decides is refused", is_error(early), text_of(early)[:80])
        await h.ask(f"approve {approval_id}", "approved")
        other = await c.call_tool("test_write", {"value": "DIFFERENT", "confirmation_id": approval_id})
        record(f"{section}: the approval cannot be reused for other arguments", is_error(other), text_of(other)[:80])
        done = await c.call_tool("test_write", {"value": "x", "confirmation_id": approval_id})
        record(f"{section}: after approval the same call executes", not is_error(done) and text_of(done) == "done:x",
               text_of(done)[:80])
        again = await c.call_tool("test_write", {"value": "x", "confirmation_id": approval_id})
        record(f"{section}: an approval works exactly once", is_error(again), text_of(again)[:80])


async def scenario_modern(h: JavaHarness) -> None:
    for mode, label in ((MODERN_VERSION, "pinned 2026-07-28"), ("auto", "auto-negotiated")):
        section = f"modern stateless era ({label})"
        async with connect("http", h.url(), h.token, mode) as c:
            record(f"{section}: negotiated protocol", c.protocol_version == MODERN_VERSION,
                   f"protocol={c.protocol_version}")
            tools = await c.list_tools()
            record(f"{section}: tools/list", any(t.name == "test_echo" for t in tools.tools),
                   f"{len(tools.tools)} tools")
            r = await c.call_tool("test_echo", {"text": "modern"})
            record(f"{section}: tools/call", not is_error(r) and data_of(r).get("echo") == "modern", text_of(r)[:100])
            r = await c.call_tool("test_thread", {})
            record(f"{section}: runs on the game thread", data_of(r).get("gameSide") == "fake-main-thread",
                   text_of(r)[:100])


async def scenario_legacy_sse(h: JavaHarness) -> None:
    section = "legacy SSE transport"
    async with connect("sse", h.url(), h.token, "legacy") as c:
        record(f"{section}: initialize handshake over SSE", c.protocol_version in LEGACY_VERSIONS,
               f"protocol={c.protocol_version}")
        tools = await c.list_tools()
        record(f"{section}: tools/list", any(t.name == "test_echo" for t in tools.tools), f"{len(tools.tools)} tools")
        r = await c.call_tool("test_echo", {"text": "sse"})
        record(f"{section}: tools/call (result arrives over the event stream)",
               not is_error(r) and data_of(r).get("echo") == "sse", text_of(r)[:100])


async def scenario_wrong_credentials(h: JavaHarness) -> None:
    section = "authentication"
    before = (await h.metrics())["authFailures"]
    ok, why = await try_connect("http", h.url(), "umcp_" + "A" * 43, "legacy")
    after = (await h.metrics())["authFailures"]
    record(f"{section}: a wrong token cannot connect", not ok, why)
    record(f"{section}: the server counted the wrong token as an auth failure", after > before,
           f"authFailures {before} -> {after}")
    ok, why = await try_connect("http", h.url(), None, "legacy")
    record(f"{section}: no token cannot connect", not ok, why)
    ok, why = await try_connect("http", h.url(), h.token, "legacy")
    record(f"{section}: the right token connects", ok, why)
    ok, why = await try_connect("http", h.url("A" * 24), h.token, "legacy")
    record(f"{section}: a wrong endpoint id cannot connect even with the right token", not ok, why)
    ok, why = await try_connect("http", h.url(), "umcp_" + "B" * 43, MODERN_VERSION)
    record(f"{section}: a wrong token cannot connect in the modern era either", not ok, why)


async def raw_post_status(url: str, token: str | None, session_id: str | None = None) -> int:
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
    headers.update(bearer(token))
    if session_id:
        headers["Mcp-Session-Id"] = session_id
    body = {"jsonrpc": "2.0", "id": 99, "method": "tools/list"}
    async with httpx2.AsyncClient(timeout=10.0, trust_env=False) as http:
        r = await http.post(url, headers=headers, json=body)
        return r.status_code


async def scenario_regenerate(h: JavaHarness) -> None:
    """The central requirement: regenerate must really invalidate old credentials and already open sessions."""
    section = "regenerate"
    old_token, old_endpoint = h.token, h.endpoint
    old_url = h.url()
    stack = AsyncExitStack()
    try:
        s_http = await stack.enter_async_context(connect("http", old_url, old_token, "legacy"))
        s_sse = await stack.enter_async_context(connect("sse", old_url, old_token, "legacy"))
        s_modern = await stack.enter_async_context(connect("http", old_url, old_token, MODERN_VERSION))
        for label, c in (("Streamable HTTP", s_http), ("SSE", s_sse), ("modern", s_modern)):
            r = await c.call_tool("test_echo", {"text": "before"})
            record(f"{section}: {label} session works before regenerate", not is_error(r), text_of(r)[:60])

        cut_before = (await h.metrics())["sessionsCut"]
        issued = await h.regenerate("all")
        record(f"{section}: a new token and a new endpoint are issued",
               issued["token"] != old_token and issued["endpoint"] != old_endpoint
               and issued["token"].startswith("umcp_"), "token/endpoint changed")
        m = await h.metrics()
        record(f"{section}: the server cut the open sessions", m["sessionsCut"] > cut_before and m["sessions"] == 0,
               f"sessionsCut {cut_before} -> {m['sessionsCut']}, open sessions now {m['sessions']}")

        # the three already-authenticated clients keep their old headers/URL: they must all be rejected
        for label, c in (("Streamable HTTP", s_http), ("SSE", s_sse), ("modern", s_modern)):
            rejected, why = await must_fail(c.call_tool("test_echo", {"text": "after"}), 25)
            record(f"{section}: the already-authenticated {label} client is cut", rejected, why)

        # the raw HTTP view of the same fact: old token on old URL, old token on new URL, new token on old URL
        record(f"{section}: old token + old endpoint -> 4xx", 400 <= await raw_post_status(old_url, old_token) < 500)
        record(f"{section}: old token + new endpoint -> 401", await raw_post_status(h.url(), old_token) == 401)
        record(f"{section}: new token + old endpoint -> 404", await raw_post_status(old_url, h.token) == 404)

        ok, why = await try_connect("http", old_url, old_token, "legacy")
        record(f"{section}: old credentials cannot reconnect (legacy)", not ok, why)
        ok, why = await try_connect("http", old_url, old_token, MODERN_VERSION)
        record(f"{section}: old credentials cannot reconnect (modern)", not ok, why)
        ok, why = await try_connect("sse", old_url, old_token, "legacy")
        record(f"{section}: old credentials cannot reconnect (SSE)", not ok, why)
        ok, why = await try_connect("http", h.url(), h.token, "legacy")
        record(f"{section}: the AI reconnects with the NEW credentials", ok, why)
    finally:
        try:
            await asyncio.wait_for(stack.aclose(), 20)
        except BaseException:  # noqa: BLE001 - the transports are already dead, that is the point
            pass


async def scenario_token_only_cuts_open_sessions(h: JavaHarness) -> None:
    """Same URL, new token: the cut must come from the credential change alone, not from a vanished endpoint."""
    section = "token-only regenerate cuts open sessions"
    endpoint, old_token = h.endpoint, h.token
    stack = AsyncExitStack()
    try:
        clients = [("Streamable HTTP", await stack.enter_async_context(connect("http", h.url(), old_token, "legacy"))),
                   ("SSE", await stack.enter_async_context(connect("sse", h.url(), old_token, "legacy"))),
                   ("modern", await stack.enter_async_context(connect("http", h.url(), old_token, MODERN_VERSION)))]
        for label, c in clients:
            r = await c.call_tool("test_echo", {"text": "before"})
            record(f"{section}: {label} session works before", not is_error(r), text_of(r)[:60])
        await h.regenerate("token")
        record(f"{section}: the endpoint URL did not change", h.endpoint == endpoint and h.token != old_token)
        for label, c in clients:
            rejected, why = await must_fail(c.call_tool("test_echo", {"text": "after"}), 25)
            record(f"{section}: the already-authenticated {label} client is cut", rejected, why)
        record(f"{section}: old token on the SAME url -> 401", await raw_post_status(h.url(), old_token) == 401)
        ok, why = await try_connect("sse", h.url(), old_token, "legacy")
        record(f"{section}: the old token cannot open a new SSE stream", not ok, why)
        ok, why = await try_connect("http", h.url(), h.token, "legacy")
        record(f"{section}: the new token works on the same url", ok, why)
    finally:
        try:
            await asyncio.wait_for(stack.aclose(), 20)
        except BaseException:  # noqa: BLE001
            pass


async def scenario_endpoint_secret_mode(classpath: str) -> None:
    """auth.mode=endpoint-secret: the secret is the URL itself (for clients that cannot send a header)."""
    section = "endpoint-secret mode"
    h = JavaHarness(classpath, ["--set", "auth.mode=endpoint-secret"])
    await h.start()
    stack = AsyncExitStack()
    try:
        old_url = h.url()
        for kind, mode, label in (("http", "legacy", "legacy"), ("http", MODERN_VERSION, "modern"),
                                  ("sse", "legacy", "SSE")):
            ok, why = await try_connect(kind, old_url, None, mode)
            record(f"{section}: {label} client connects with the URL alone (no Authorization header)", ok, why)
        ok, why = await try_connect("http", h.url("A" * 24), None, "legacy")
        record(f"{section}: a guessed endpoint id is rejected", not ok, why)
        ok, why = await try_connect("http", h.url(""), None, "legacy")
        record(f"{section}: the bare /mcp path does not exist", not ok, why)

        open_clients = [("Streamable HTTP", await stack.enter_async_context(connect("http", old_url, None, "legacy"))),
                        ("SSE", await stack.enter_async_context(connect("sse", old_url, None, "legacy")))]
        await h.regenerate("endpoint")
        record(f"{section}: regenerate issues a different URL", h.url() != old_url)
        for label, c in open_clients:
            rejected, why = await must_fail(c.call_tool("test_echo", {"text": "after"}), 25)
            record(f"{section}: the already-connected {label} client is cut", rejected, why)
        ok, why = await try_connect("http", old_url, None, "legacy")
        record(f"{section}: the old URL is dead", not ok, why)
        ok, why = await try_connect("http", h.url(), None, "legacy")
        record(f"{section}: the new URL works", ok, why)
    finally:
        try:
            await asyncio.wait_for(stack.aclose(), 20)
        except BaseException:  # noqa: BLE001
            pass
        await h.stop()



async def scenario_token_only_and_revoke_and_restart(h: JavaHarness) -> None:
    section = "token-only regenerate, revoke, restart"
    endpoint = h.endpoint
    old_token = h.token
    await h.regenerate("token")
    record(f"{section}: regenerate token keeps the endpoint", h.endpoint == endpoint and h.token != old_token)
    ok, why = await try_connect("http", h.url(), old_token, "legacy")
    record(f"{section}: the old token is dead after a token-only regenerate", not ok, why)
    ok, why = await try_connect("http", h.url(), h.token, "legacy")
    record(f"{section}: the new token works", ok, why)

    await h.restart()
    ok, why = await try_connect("http", h.url(), h.token, "legacy")
    record(f"{section}: the credentials persisted across a connector restart", ok, why)
    ok, why = await try_connect("http", h.url(), old_token, "legacy")
    record(f"{section}: the old token is still dead after the restart", not ok, why)

    revoked_token = h.token
    await h.ask("revoke token", "revoked")
    ok, why = await try_connect("http", h.url(), revoked_token, "legacy")
    record(f"{section}: a revoked token is rejected", not ok, why)
    await h.restart()
    ok, why = await try_connect("http", h.url(), revoked_token, "legacy")
    record(f"{section}: a revoked token stays revoked after a restart", not ok, why)
    await h.regenerate("token")
    ok, why = await try_connect("http", h.url(), h.token, "legacy")
    record(f"{section}: a new token can be issued after a revoke", ok, why)


async def scenario_concurrent_clients(h: JavaHarness) -> None:
    section = "multiple AI clients"
    kinds = [("http", "legacy"), ("http", MODERN_VERSION), ("sse", "legacy"), ("http", "auto")]
    n = 8

    async def one(i: int) -> tuple[bool, str]:
        kind, mode = kinds[i % len(kinds)]
        try:
            async with connect(kind, h.url(), h.token, mode) as c:
                for k in range(3):
                    text = f"client-{i}-call-{k}"
                    r = await c.call_tool("test_slow", {"ms": 250, "text": text})
                    if is_error(r) or data_of(r).get("echo") != text:
                        return False, f"client {i}: wrong or missing result {text_of(r)[:60]}"
            return True, ""
        except BaseException as exc:  # noqa: BLE001
            return False, f"client {i}: {describe(exc)}"

    started = time.monotonic()
    outcomes = await asyncio.gather(*(one(i) for i in range(n)))
    elapsed = time.monotonic() - started
    failures = [msg for ok, msg in outcomes if not ok]
    serial = n * 3 * 0.25
    record(f"{section}: {n} clients of four kinds at once all get their own correct results", not failures,
           "; ".join(failures) or f"{n} clients x 3 calls")
    record(f"{section}: the calls ran in parallel, not one after another", elapsed < serial * 0.6,
           f"{elapsed:.1f}s elapsed vs {serial:.1f}s if serialised")


# ----------------------------------------------------------------------------------------- main


async def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--report", default=None)
    args = parser.parse_args()

    # loopback only: never route this through an outbound proxy
    os.environ["NO_PROXY"] = os.environ["no_proxy"] = "127.0.0.1,localhost"

    versions = {"mcp": metadata.version("mcp"), "httpx2": metadata.version("httpx2"),
                "python": sys.version.split()[0]}
    print(f"official MCP Python SDK {versions['mcp']} (httpx2 {versions['httpx2']}), Python {versions['python']}", flush=True)

    h = JavaHarness(args.classpath)
    await h.start()
    print(f"connector under test on 127.0.0.1:{h.port} (token and endpoint id not printed)", flush=True)
    scenarios = [scenario_legacy_streamable_http, scenario_approval, scenario_modern, scenario_legacy_sse,
                 scenario_wrong_credentials, scenario_concurrent_clients, scenario_regenerate,
                 scenario_token_only_cuts_open_sessions, scenario_token_only_and_revoke_and_restart]
    try:
        for scenario in scenarios:
            try:
                await asyncio.wait_for(scenario(h), 240)
            except BaseException as exc:  # noqa: BLE001 - a crashed scenario is a failed check, not a crashed run
                record(f"{scenario.__name__} ran to completion", False, describe(exc))
        try:
            await asyncio.wait_for(scenario_endpoint_secret_mode(args.classpath), 240)
        except BaseException as exc:  # noqa: BLE001
            record("scenario_endpoint_secret_mode ran to completion", False, describe(exc))
    finally:
        await h.stop()

    failed = [r for r in RESULTS if not r["ok"]]
    print(f"\n{len(RESULTS) - len(failed)} passed, {len(failed)} failed, {len(RESULTS)} checks", flush=True)
    if args.report:
        with open(args.report, "w", encoding="utf-8") as fh:
            json.dump({"sdk": versions, "scope": "official Python MCP SDK against the real gateway with test_* tools "
                       "and a stand-in main thread; NOT a Paper server test; no AI platform was involved",
                       "passed": len(RESULTS) - len(failed), "failed": len(failed), "checks": RESULTS},
                      fh, ensure_ascii=False, indent=2)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
