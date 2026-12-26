#!/usr/bin/env python3
"""
Real-server check of the in-game AI chat ("@ai ...", section 13 of the specification, tests T01..T12).

It starts an actual Paper server with the built plugin JAR, lets real Minecraft clients (mineflayer bots, see
chat_bot.mjs) join it and type "@ai ..." into the chat, and answers the plugin's calls with a STAND-IN AI provider
(mock_ai_server.py) that speaks the four wire formats of the plugin's adapters.

WHAT A GREEN RUN PROVES: the plumbing on a real Paper server: chat message -> plugin -> HTTP request to a provider ->
parsed answer -> tool call -> the real server executes it (checked from the console) -> result goes back to the provider
-> text appears in the player's chat; plus per-player history, switching provider, player permissions and that the
server stays responsive.

WHAT IT DOES NOT PROVE: test T05 (a REAL AI answers) is not run: it needs a real provider and the server owner's own API
key. The stand-in was written from the same documentation as the adapters, so it says nothing about whether OpenAI,
Anthropic or Google accept exactly what the plugin sends. The bots are scripted clients, not people; only Paper
1.21.11 is exercised; no permission plugin (LuckPerms ...) is installed; TLS and reverse proxies are not involved.

STATUS: written on 22-12-2026; see the run history of the repository for what it did on a real runner.

Phases (one Paper process, restarted once; the bots stay connected across `umcp restart`):
    A  first start: T01 T02 T03 T04 T06 T07 T08 T09 T10, T11 (normal player, commands, secrets), T12 (load, errors)
    B  config edit + `umcp restart`: provider persistence, allowed-groups, request timeout
    C  stop, write permissions.yml, start again: a player who has umcp.chat.use but is not OP; console group switched
       on and still never offered to the AI

Usage (the Minecraft EULA is YOURS to accept; the script never does it for you):
    e2e_paper_ai_chat.py --plugin-jar umcp-paper/target/UniversalMinecraftMCP.jar --paper-version 1.21.11 \\
        --contact https://github.com/<owner>/<repo> --mineflayer-dir <...>/node_modules/mineflayer --accept-eula
Needs: Python 3.10+, PyYAML, a JDK for the Paper version, Node.js >= 22 with `npm install mineflayer@4.37.1`.
"""
from __future__ import annotations

import argparse
import gzip
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import zipfile
from pathlib import Path
from types import SimpleNamespace

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import e2e_paper_server as base  # noqa: E402  (same folder)
from mock_ai_server import MockAi  # noqa: E402

record, log, info, scrub, Abort, PLUGIN = base.record, base.log, base.info, base.scrub, base.Abort, base.PLUGIN

SPEC = {
    "T01": "Người chơi vào server",
    "T02": "Gõ @ai",
    "T03": "Plugin nhận được",
    "T04": "Nhà cung cấp nhận yêu cầu",
    "T05": "AI trả lời thật",
    "T06": "AI gọi công cụ MCP",
    "T07": "Server thực thi",
    "T08": "Kết quả về chat",
    "T09": "Hội thoại nhiều lượt",
    "T10": "Đổi nhà cung cấp",
    "T11": "Phân quyền người chơi",
    "T12": "Hiệu năng server",
}
NOT_TESTED = {
    "T05": "Cần dịch vụ AI thật và khóa API của chủ server. CI không có khóa nên không chạy; "
           "các mục còn lại dùng AI giả lập.",
}
SKIPPED: list[dict] = []

MOCK_ENV = "UMCP_E2E_MOCK_KEY"
WRONG_ENV = "UMCP_E2E_WRONG_KEY"
OP1, OP2, WATCH, PLAIN = "UmcpOp1", "UmcpOp2", "UmcpWatch", "UmcpPlain"
LOADS = ["UmcpLoad1", "UmcpLoad2", "UmcpLoad3", "UmcpLoad4"]

READ = {"server_info", "list_players", "get_player_info", "list_worlds", "get_block", "get_highest_block", "scan_area"}
CHATG = {"broadcast_message", "send_message"}
PLAYERG = {"teleport_player", "kick_player", "set_gamemode", "give_item"}
WORLDG = {"set_time", "set_weather", "set_block", "fill_blocks"}
ADMING = {"list_plugins"}
WIRES = {"mock-oai": "openai-compatible", "mock-openai": "openai", "mock-anthropic": "anthropic",
         "mock-gemini": "gemini"}

NO_PERM = "[UMCP] You do not have permission to use this command."
AI_NO_USE = "[AI] You may not talk to the AI (permission umcp.chat.use)."
PROGRESS = re.compile(r"^\[AI\] The AI is (working on it|thinking|running )")


def skip(spec: str, check: str, reason: str) -> None:
    SKIPPED.append({"spec": spec, "check": check, "reason": reason})
    log(f"[SKIP] {spec} {check}  -- {reason}")


def short(value: object, limit: int = 260) -> str:
    return re.sub(r"\s+", " ", str(value))[:limit]


# --------------------------------------------------------------------------------------------- the bots

class BotHub:
    """Minecraft player bots (mineflayer), driven through chat_bot.mjs: JSON lines in, JSON lines out."""

    def __init__(self, node: str, script: Path, mineflayer_dir: Path, host: str, port: int, version: str) -> None:
        self.host, self.port, self.version = host, port, version
        env = dict(os.environ, MINEFLAYER_DIR=str(mineflayer_dir))
        self.proc = subprocess.Popen([node, str(script)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                                     bufsize=1, env=env)
        self.events: list[dict] = []
        self.alive_bots: set[str] = set()
        self._cv = threading.Condition()
        threading.Thread(target=self._pump, daemon=True).start()
        hello = self.wait_event(lambda e: e.get("ev") in ("hello", "fatal"), 0, 30)
        if not hello or hello.get("ev") != "hello":
            raise Abort(f"the bot controller did not start: {short(hello or self.events[:5])}")
        info(f"bot controller: mineflayer {hello.get('mineflayer')} on node {hello.get('node')}")

    def _pump(self) -> None:
        assert self.proc.stdout is not None
        for raw in self.proc.stdout:
            raw = raw.rstrip("\r\n")
            try:
                ev = json.loads(raw)
                if not isinstance(ev, dict):
                    raise ValueError("not an object")
            except ValueError:
                ev = {"ev": "stdout", "text": raw}
            with self._cv:
                if ev.get("ev") == "spawn":
                    self.alive_bots.add(ev.get("bot"))
                elif ev.get("ev") == "end":
                    self.alive_bots.discard(ev.get("bot"))
                self.events.append(ev)
                self._cv.notify_all()
            print(scrub(self._render(ev))[:320], flush=True)
        with self._cv:
            self._cv.notify_all()

    @staticmethod
    def _render(ev: dict) -> str:
        who = ev.get("bot") or "-"
        kind = ev.get("ev")
        if kind == "msg":
            return f"    ({who}) {str(ev.get('pos')):9} {ev.get('text')}"
        if kind == "sent":
            return f"    ({who}) SAYS      {ev.get('text')}"
        extra = {k: v for k, v in ev.items() if k not in ("t", "ev", "bot")}
        return f"    ({who}) [{kind}] {json.dumps(extra, ensure_ascii=False)}"

    def send(self, cmd: dict) -> None:
        try:
            assert self.proc.stdin is not None
            self.proc.stdin.write(json.dumps(cmd) + "\n")
            self.proc.stdin.flush()
        except (OSError, ValueError) as exc:
            info(f"bot controller: could not send {cmd.get('cmd')}: {exc}")

    def mark(self) -> int:
        with self._cv:
            return len(self.events)

    def wait_event(self, pred, since: int, timeout: float):
        end = time.monotonic() + timeout
        with self._cv:
            while True:
                for e in self.events[since:]:
                    if pred(e):
                        return e
                remaining = end - time.monotonic()
                if remaining <= 0 or self.proc.poll() is not None:
                    return None
                self._cv.wait(min(remaining, 0.5))

    def join(self, name: str, timeout: float = 90.0) -> bool:
        since = self.mark()
        self.send({"cmd": "join", "name": name, "host": self.host, "port": self.port, "version": self.version})
        ev = self.wait_event(lambda e: e.get("bot") == name and e.get("ev") in ("spawn", "end", "kicked"),
                             since, timeout)
        return bool(ev and ev.get("ev") == "spawn")

    def say(self, name: str, text: str) -> None:
        self.send({"cmd": "chat", "name": name, "text": text})

    def quit(self, name: str, wait: float = 20.0) -> bool:
        since = self.mark()
        self.send({"cmd": "quit", "name": name})
        return self.wait_event(lambda e: e.get("bot") == name and e.get("ev") == "end", since, wait) is not None

    def state(self, name: str, timeout: float = 6.0) -> dict | None:
        """What the CLIENT of this bot sees right now: position, game mode, weather, inventory."""
        since = self.mark()
        token = f"state-{since}-{name}"
        self.send({"cmd": "state", "name": name, "id": token})
        return self.wait_event(lambda e: e.get("ev") == "state" and e.get("id") == token, since, timeout)

    def texts(self, name: str, since: int) -> list[str]:
        with self._cv:
            return [e["text"] for e in self.events[since:] if e.get("ev") == "msg" and e.get("bot") == name
                    and e.get("pos") != "game_info"]

    def wait_text(self, name: str, pattern: str, since: int, timeout: float) -> str | None:
        rx = re.compile(pattern)
        end = time.monotonic() + timeout
        while True:
            for t in self.texts(name, since):
                if rx.search(t):
                    return t
            if time.monotonic() >= end:
                return None
            time.sleep(0.15)

    def all_text(self) -> str:
        with self._cv:
            return "\n".join(str(e.get("text") or e.get("reason") or "") for e in self.events)

    def close(self) -> None:
        self.send({"cmd": "exit"})
        try:
            self.proc.wait(10)
        except subprocess.TimeoutExpired:
            self.proc.kill()


# --------------------------------------------------------------------------------------------- helpers

def final_lines(texts: list[str]) -> list[str]:
    return [t for t in texts if t.startswith("[AI] ") and not PROGRESS.match(t)]


def ask(c: SimpleNamespace, bot: str, text: str, timeout: float = 45.0, quiet: float = 1.0) -> SimpleNamespace:
    """Types `text` as `bot`; waits for the final [AI] line(s) (progress notes do not count) and a quiet moment."""
    hub = c.hub
    since = hub.mark()
    if bot not in hub.alive_bots:
        info(f"{bot} is not connected: cannot say {text!r}")
        return SimpleNamespace(texts=[], lines=[], secs=0.0, mark=since, bot=bot, prompt=text)
    gap = c.last_done.get(bot, 0.0) + 1.4 - time.monotonic()
    if gap > 0:
        time.sleep(gap)
    since = hub.mark()
    t0 = time.monotonic()
    hub.say(bot, text)
    end = t0 + timeout
    while time.monotonic() < end and not final_lines(hub.texts(bot, since)):
        time.sleep(0.15)
    secs = time.monotonic() - t0
    if final_lines(hub.texts(bot, since)):
        last_n, last_t = len(hub.texts(bot, since)), time.monotonic()
        while time.monotonic() - last_t < quiet and time.monotonic() < end + 5:
            time.sleep(0.1)
            n = len(hub.texts(bot, since))
            if n != last_n:
                last_n, last_t = n, time.monotonic()
    texts = hub.texts(bot, since)
    c.last_done[bot] = time.monotonic()
    return SimpleNamespace(texts=texts, lines=final_lines(texts), secs=secs, mark=since, bot=bot, prompt=text)


def bot_cmd(c: SimpleNamespace, bot: str, command: str, quiet: float = 1.5, timeout: float = 15.0) -> list[str]:
    """Types a command (starting with /) as `bot`; returns what the bot received until it was quiet."""
    hub = c.hub
    since = hub.mark()
    if bot not in hub.alive_bots:
        info(f"{bot} is not connected: cannot run {command!r}")
        return []
    hub.say(bot, command)
    end = time.monotonic() + timeout
    got, last_n, last_t = False, 0, time.monotonic()
    while time.monotonic() < end:
        n = len(hub.texts(bot, since))
        if n != last_n:
            last_n, last_t, got = n, time.monotonic(), True
        elif got and time.monotonic() - last_t >= quiet:
            break
        time.sleep(0.1)
    c.last_done[bot] = time.monotonic()
    return hub.texts(bot, since)


def chat_recs(mock: MockAi, mark: int) -> list[dict]:
    """Requests that carried a conversation (not the model-list GETs)."""
    return [r for r in mock.since(mark) if r.get("kind") == "chat"]


def user_turns(rec: dict) -> list[str]:
    return [t["text"] for t in rec.get("turns", []) if t.get("kind") == "user"]


def result_text(recs: list[dict]) -> str:
    """Every tool result the plugin sent back to the provider in these requests (the last turn of each)."""
    out = []
    for r in recs:
        last = (r.get("turns") or [{}])[-1]
        if last.get("kind") == "results":
            out += [str(x.get("text")) for x in last.get("results") or []]
    return " ".join(out)


def audit_rows(c: SimpleNamespace) -> list[dict]:
    rows: list[dict] = []
    try:
        text = (c.data / "audit.log").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return rows
    for ln in text.splitlines():
        try:
            row = json.loads(ln)
        except ValueError:
            continue
        if isinstance(row, dict):
            rows.append(row)
    return rows


def audit_mark(c: SimpleNamespace) -> int:
    return len(audit_rows(c))


def audit_wait(c: SimpleNamespace, mark: int, pred, timeout: float = 8.0, count: int = 1) -> list[dict]:
    end = time.monotonic() + timeout
    while True:
        rows = [r for r in audit_rows(c)[mark:] if pred(r)]
        if len(rows) >= count or time.monotonic() >= end:
            return rows
        time.sleep(0.3)


def daytime(c: SimpleNamespace) -> int | None:
    lines, _, _ = c.server.command("time query daytime", expect=r"The time is \d+", timeout=15)
    for ln in lines:
        m = re.search(r"The time is (\d+)", ln)
        if m:
            return int(m.group(1))
    return None


def block_is(c: SimpleNamespace, x: int, y: int, z: int, block: str) -> bool | None:
    lines, _, _ = c.server.command(f"execute if block {x} {y} {z} minecraft:{block}",
                                   expect=r"Test (passed|failed)", timeout=15)
    for ln in lines:
        if "Test passed" in ln:
            return True
        if "Test failed" in ln:
            return False
    return None


def player_pos(c: SimpleNamespace, name: str) -> tuple[float, float, float] | None:
    lines, _, _ = c.server.command(f"data get entity {name} Pos", expect=r"entity data", timeout=15)
    for ln in lines:
        m = re.search(r"\[(-?[\d.]+)d, (-?[\d.]+)d, (-?[\d.]+)d\]", ln)
        if m:
            return float(m.group(1)), float(m.group(2)), float(m.group(3))
    return None


def read_tps(c: SimpleNamespace) -> tuple[float, float, float] | None:
    lines, _, _ = c.server.command("tps", expect=r"TPS from last", timeout=15)
    for ln in lines:
        m = re.search(r"TPS from last 1m, 5m, 15m:\s*\*?([\d.]+),\s*\*?([\d.]+),\s*\*?([\d.]+)", ln)
        if m:
            return float(m.group(1)), float(m.group(2)), float(m.group(3))
    return None


def console_status(c: SimpleNamespace) -> dict:
    """The AI chat status line of the console command `umcp chat`."""
    lines, _, _ = c.server.command("umcp chat", expect=r"AI chat: \w+ \|", timeout=15)
    for ln in lines:
        m = re.search(r"AI chat: (\w+) \| provider: (\S+) \(([^)]*)\) \| API key: (.*?) \| running: (\d+) \| "
                      r"conversations: (\d+)", ln)
        if m:
            return {"enabled": m.group(1), "provider": m.group(2), "type": m.group(3), "key": m.group(4),
                    "running": int(m.group(5)), "conversations": int(m.group(6)), "line": ln}
    return {}


def config_value(c: SimpleNamespace, *path: str):
    import yaml
    try:
        node = yaml.safe_load((c.data / "config.yml").read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        return None
    for key in path:
        node = node.get(key) if isinstance(node, dict) else None
    return node


def wait_config(c: SimpleNamespace, path: tuple[str, ...], want, timeout: float = 10.0) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if config_value(c, *path) == want:
            return True
        time.sleep(0.3)
    return config_value(c, *path) == want


def restart_plugin(c: SimpleNamespace) -> bool:
    c.server.command("umcp restart", timeout=60, quiet=3.0)
    return base.wait_port(c.port, True, 30)


def time_unchanged(before: int | None, after: int | None, slack: int = 600) -> bool:
    return before is not None and after is not None and before <= after <= before + slack


def step(spec: str, fn, c: SimpleNamespace) -> None:
    info(f"==================== {spec}: {fn.__name__}")
    try:
        fn(c)
    except Abort:
        raise
    except Exception as exc:  # noqa: BLE001 - keep the other steps running, and say what broke
        import traceback
        log("[ERROR] step crashed:\n" + scrub(traceback.format_exc()))
        record(spec, f"step {fn.__name__} ran to the end", False, f"{type(exc).__name__}: {exc}")


# --------------------------------------------------------------------------------------------- setup

def build_config(c: SimpleNamespace) -> dict:
    mock = c.mock

    def provider(fmt: str, env: str = MOCK_ENV, url: str | None = None) -> dict:
        return {"type": fmt, "base-url": url or mock.base_url(fmt), "model": "mock-model", "api-key-env": env,
                "api-key": ""}

    return {
        ("language",): "en",
        ("server", "port"): c.port,
        ("tools", "calls-per-minute"): 0,
        ("tools", "groups", "chat", "enabled"): True,
        ("tools", "groups", "player", "enabled"): True,
        ("tools", "groups", "world", "enabled"): True,
        ("chat", "enabled"): True,
        ("chat", "provider"): "mock-oai",
        ("chat", "limits", "cooldown-seconds"): 1,
        ("chat", "limits", "requests-per-minute"): 120,
        ("chat", "limits", "max-concurrent-requests"): 3,
        ("chat", "limits", "max-prompt-chars"): 120,
        ("chat", "limits", "max-steps"): 8,
        ("chat", "limits", "request-timeout-seconds"): 20,
        ("chat", "limits", "total-timeout-seconds"): 60,
        ("chat", "history", "max-turns"): 4,
        ("chat", "providers"): {
            "mock-oai": provider("openai-compatible"),
            "mock-openai": provider("openai"),
            "mock-anthropic": provider("anthropic"),
            "mock-gemini": provider("gemini"),
            "mock-badkey": provider("openai-compatible", env=WRONG_ENV),
            "mock-dead": provider("openai-compatible", url=f"http://127.0.0.1:{c.dead_port}/oai"),
        },
    }


def seed(c: SimpleNamespace) -> None:
    args = c.args
    base.seed_server(c.root, args.plugin_jar, c.mc_port, eula=True)
    base.patch_server_properties(c.root, {
        "enforce-secure-profile": "false", "gamemode": "creative", "difficulty": "peaceful",
        "spawn-monsters": "false", "spawn-animals": "false", "spawn-npcs": "false", "max-players": "20",
        "player-idle-timeout": "0", "motd": "UMCP AI chat end-to-end test",
    })
    c.data.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.plugin_jar) as z:
        (c.data / "config.yml").write_bytes(z.read("config.yml"))
    base.patch_config(c.data / "config.yml", build_config(c))


def start_server(c: SimpleNamespace, first: bool) -> None:
    s = c.server
    s.start()
    ready = s.wait_for(r"Done \(", c.args.start_timeout)
    if not ready:
        raise Abort(f"the server did not finish starting within {c.args.start_timeout}s")
    text = "\n".join(s.lines)
    record("T01", f"Paper started and logged 'Enabling {PLUGIN}' ({'first' if first else 'second'} start)",
           f"Enabling {PLUGIN}" in text)
    if not base.wait_port(c.port, True, 30):
        raise Abort("the plugin's MCP listener did not come up")
    if first:
        creds = base.export_creds(c)
        if creds is None:
            raise Abort("no credentials: the leak test and the secret scans need them")
        c.creds = creds
        c.all_creds.append(creds)
        # the leak test needs the real values: the stand-in AI will try to repeat them to the player
        c.mock.leak = [creds.token, urllib.parse.urlsplit(creds.url).path, creds.endpoint_id, c.mock_key]


# --------------------------------------------------------------------------------------------- T01

def t01_join(c: SimpleNamespace) -> None:
    s, hub = c.server, c.hub
    for name in (OP1, OP2):
        lines, hit, _ = s.command(f"op {name}", expect=r"Made .* a server operator|Nothing changed", timeout=15)
        record("T01", f"console `op {name}` worked", hit, short(lines[-1:] or ""))
    for name in (OP1, OP2, WATCH):
        ok = hub.join(name, c.args.join_timeout)
        record("T01", f"{name} logged in and spawned (mineflayer bot, offline mode, Minecraft {c.args.mc_version})", ok,
               "" if ok else "no spawn event")
        if not ok:
            raise Abort(f"bot {name} could not join: nothing else can be tested")
    time.sleep(1.5)
    joined = [n for n in (OP1, OP2, WATCH) if any(f"{n} joined the game" in ln for ln in s.lines)]
    record("T01", "the server console logged '... joined the game' for all three bots", len(joined) == 3, joined)
    lines, hit, _ = s.command("list", expect=base.LIST_RE.pattern, timeout=15)
    listing = " ".join(lines)
    record("T01", "`list` on the console shows the three bots as online players",
           all(n in listing for n in (OP1, OP2, WATCH)), short(listing, 160))
    record("T01", "no bot was kicked or disconnected", all(n in hub.alive_bots for n in (OP1, OP2, WATCH)),
           sorted(hub.alive_bots))


# --------------------------------------------------------------------------------------------- T02 T03 T04

def t02_t04_basics(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock
    bot_cmd(c, OP1, "/umcp chat clear")

    # control: the watcher must be able to see public chat, otherwise "it saw nothing" would mean nothing
    w0, m0 = hub.mark(), mock.mark()
    hub.say(OP1, "hello everyone alpha")
    seen = hub.wait_text(WATCH, r"hello everyone alpha", w0, 10)
    record("T02", "control: an ordinary chat line of one player reaches another player (the bot can see public chat)",
           seen is not None, seen or "not seen")
    time.sleep(1.0)
    record("T02", "control: a chat line without the prefix creates no provider request", not chat_recs(mock, m0))

    smark, amark, w0, m0 = s.mark(), audit_mark(c), hub.mark(), mock.mark()
    a = ask(c, OP1, "@ai ping alpha")
    time.sleep(2.0)
    record("T02", "the asker received an [AI] answer to '@ai ping alpha'",
           any("pong: ping alpha" in ln for ln in a.lines), a.lines[:3])
    leaked = [t for t in hub.texts(WATCH, w0) if "ping alpha" in t or "@ai" in t.lower() or "pong" in t]
    record("T02", "another player sees nothing of the @ai line or of the answer (chat event cancelled, reply private)",
           not leaked, leaked[:2])
    record("T02", "the console shows no chat line with the prompt (nothing was broadcast)",
           not any("ping alpha" in ln for ln in s.lines[smark:]),
           [ln for ln in s.lines[smark:] if "ping alpha" in ln][:1])
    record("T02", "the asker got the private echo of the question (the original line is hidden from the others)",
           any(t.startswith(f"<{OP1}>") and "@ai ping alpha" in t for t in a.texts), short(a.texts[:3]))

    # ---- T03: the plugin received it
    rows = audit_wait(c, amark, lambda r: r.get("event") == "chat.request")
    record("T03", "the plugin audit log has one chat.request for this player, with provider and prompt length only",
           len(rows) == 1 and rows[0].get("player") == OP1 and rows[0].get("provider") == "mock-oai"
           and rows[0].get("promptChars") == len("ping alpha"), short(rows))
    raw_audit = "\n".join(json.dumps(r) for r in audit_rows(c)[amark:])
    record("T03", "neither the audit log nor the console contains the question's text",
           "ping alpha" not in raw_audit and not any("ping alpha" in ln for ln in s.lines[smark:]))
    info_lines = bot_cmd(c, OP1, "/umcp chat")
    record("T03", "`/umcp chat` shows the plugin counted one exchange in the player's own conversation",
           any(re.search(r"Your conversation has 1 exchange", t) for t in info_lines), short(info_lines))

    # ---- T02 more: the prefix rules
    a2 = ask(c, OP1, "@AI ping beta")
    record("T02", "the prefix is case-insensitive ('@AI ping beta')", any("pong: ping beta" in ln for ln in a2.lines),
           a2.lines[:2])
    w1, m1 = hub.mark(), mock.mark()
    hub.say(OP1, "@aiping gamma")
    seen = hub.wait_text(WATCH, r"@aiping gamma", w1, 10)
    time.sleep(1.0)
    record("T02", "'@aiping gamma' (no separator after the prefix) is ordinary chat: others see it, no AI request",
           seen is not None and not chat_recs(mock, m1), seen or "not seen")
    m1 = mock.mark()
    a3 = ask(c, OP1, "@ai")
    record("T02", "'@ai' alone gets a usage hint and creates no provider request",
           any("Write something after @ai" in ln for ln in a3.lines) and not chat_recs(mock, m1), a3.lines[:2])

    # ---- T04: the provider received it
    recs = chat_recs(mock, m0)
    first = next((r for r in recs if "ping alpha" in user_turns(r)[-1:]), {})
    record("T04", "exactly one provider request was made for '@ai ping alpha'",
           sum(1 for r in recs if user_turns(r)[-1:] == ["ping alpha"]) == 1, len(recs))
    record("T04", "it is POST /chat/completions (type openai-compatible) and the configured API key was accepted",
           first.get("fmt") == "openai-compatible" and first.get("path") == "/chat/completions"
           and first.get("auth_ok") is True and first.get("status") == 200,
           short({k: first.get(k) for k in ("fmt", "path", "auth_ok", "status")}))
    record("T04", "the last user message is exactly the text after the prefix", user_turns(first)[-1:] == ["ping alpha"],
           user_turns(first)[-1:])
    record("T04", "the configured model name was sent", first.get("model") == "mock-model", first.get("model"))
    record("T04", "the system prompt tells the model which player is asking",
           f'talking with the player "{OP1}"' in (first.get("system") or ""), short(first.get("system"), 140))
    tools = set(first.get("tools") or [])
    expected = READ | CHATG | PLAYERG | WORLDG
    record("T04", "the tools offered to the model are those of an OP: read, chat, player and world groups",
           tools == expected, f"missing {sorted(expected - tools)} extra {sorted(tools - expected)}")
    record("T04", "run_command (console group) is never offered to the model", "run_command" not in tools)
    body = first.get("body_text", "")
    leaks = [name for name, value in (("MCP token", c.creds.token), ("endpoint id", c.creds.endpoint_id),
                                      ("provider API key", c.mock_key)) if value and value in body]
    record("T04", "the request body holds neither the MCP access token, nor the endpoint id, nor the API key",
           bool(body) and not leaks, leaks)


# --------------------------------------------------------------------------------------------- T06 T07 T08

def t06_t08_tools(c: SimpleNamespace) -> None:
    s, mock = c.server, c.mock
    s.command("time set 1000", quiet=1.0)
    before = daytime(c)
    record("T07", "setup: `time set 1000` on the console took effect", before is not None and 1000 <= before <= 1400,
           before)
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, OP1, "@ai settime 18000")
    recs = mock.wait_records(m0, 2, 10, pred=lambda r: r.get("kind") == "chat")
    first, second = (recs + [{}, {}])[:2]
    call = (first.get("answer_calls") or [{}])[0]
    last_turn = (second.get("turns") or [{}])[-1]
    record("T06", "the stand-in AI answered the first request with a tool call: set_time {time: 18000}",
           len(recs) == 2 and call.get("name") == "set_time" and call.get("args") == {"time": "18000"}, short(call))
    results = last_turn.get("results") or []
    record("T06", "the plugin ran the tool and sent the result back to the provider in a second request, with the "
                  "same call id", last_turn.get("kind") == "results" and len(results) == 1
           and results[0].get("id") == f"call_{first.get('n')}_0", short(results))
    rows = audit_wait(c, am, lambda r: r.get("event") == "tool.call" and r.get("tool") == "set_time")
    record("T06", "the audit log has the tool.call with origin chat:<player>, group world and status ok",
           len(rows) == 1 and rows[0].get("origin") == f"chat:{OP1}" and rows[0].get("group") == "world"
           and rows[0].get("status") == "ok", short(rows))
    after = daytime(c)
    record("T07", "the real server time was changed by the AI's tool call (console: `time query daytime`)",
           after is not None and 18000 <= after <= 18600, f"{before} -> {after}")
    record("T08", "the tool result came back into the player's chat ('Tool result received: OK ... 18000')",
           any("Tool result received: OK" in ln and "18000" in ln for ln in a.lines), a.lines[:3])
    record("T08", "the player is told which tools were used ('Tools used: set_time')",
           any(ln == "[AI] Tools used: set_time" for ln in a.lines), a.lines[:4])

    # ---- a block: the server must really change it
    pos = player_pos(c, OP1)
    if pos is None:
        record("T07", "learned the bot's position from the console (`data get entity`)", False)
        return
    bx, by, bz = int(pos[0] // 1) + 2, int(pos[1] // 1), int(pos[2] // 1)
    c.block = (bx, by, bz)
    was = block_is(c, bx, by, bz, "gold_block")
    record("T07", "control: the target block is not gold before the AI acts", was is False, was)
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, OP1, f"@ai setblock {bx} {by} {bz} gold_block")
    now = block_is(c, bx, by, bz, "gold_block")
    record("T07", "after the AI's set_block tool call the real world has a gold block there (console check)",
           now is True, f"{was} -> {now} at {bx} {by} {bz}")
    rows = audit_wait(c, am, lambda r: r.get("event") == "tool.call" and r.get("tool") == "set_block")
    record("T06", "set_block was audited as chat:<player>, status ok",
           len(rows) == 1 and rows[0].get("origin") == f"chat:{OP1}" and rows[0].get("status") == "ok", short(rows))
    m0 = mock.mark()
    a = ask(c, OP1, f"@ai getblock {bx} {by} {bz}")
    record("T08", "a read tool returns real world data: get_block reports the gold block in the player's chat",
           any("Tool result received: OK" in ln and "gold_block" in ln.lower() for ln in a.lines), a.lines[:3])

    # ---- two tool rounds, and real data of the server
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, OP1, "@ai chain")
    recs = chat_recs(mock, m0)
    record("T06", "a question that needs two tool rounds makes three provider requests (list_players, server_info, "
                  "answer)", len(recs) == 3 and [r.get("decision") for r in recs] == ["tool_call", "tool_call",
                                                                                      "text-after-tools"],
           [r.get("decision") for r in recs])
    rows = audit_wait(c, am, lambda r: r.get("event") == "tool.call", count=2)
    record("T06", "both tool calls are audited in order",
           [r.get("tool") for r in rows] == ["list_players", "server_info"], [r.get("tool") for r in rows])
    record("T08", "the chat shows 'Tools used: list_players, server_info'",
           any(ln == "[AI] Tools used: list_players, server_info" for ln in a.lines), a.lines[:4])
    m0 = mock.mark()
    a = ask(c, OP1, "@ai listplayers")
    names = result_text(chat_recs(mock, m0))
    record("T08", "list_players returned the three real player names to the provider, and the chat shows "
                  "'Tool result received: OK'", all(n in names for n in (OP1, OP2, WATCH))
           and any("Tool result received: OK" in ln for ln in a.lines), short(names, 160))

    # ---- the MCP gateway of the same plugin keeps working next to the AI chat
    m = base.Mcp(c.creds.url, c.creds.token, ip=base.fake_ip(), name="e2e-chat-gateway-check")
    r = m.initialize()
    _, res, _ = m.tool("server_info")
    m.close()
    record("T06", "the external MCP gateway of the same plugin still answers while the AI chat is in use",
           r.status == 200 and bool(base.tool_ok(r, res)), f"HTTP {r.status}")


# --------------------------------------------------------------------------------------------- T06/T07, the other tools

TOOL_GROUP = {"set_weather": "world", "list_worlds": "read", "set_gamemode": "player", "give_item": "player",
              "teleport_player": "player", "get_player_info": "read", "fill_blocks": "world",
              "broadcast_message": "chat", "send_message": "chat", "kick_player": "player", "list_plugins": "admin",
              "get_highest_block": "read", "scan_area": "read"}


def jload(text: str | None) -> dict:
    """A tool result as a dict ({} when it is not a JSON object)."""
    try:
        d = json.loads(text or "")
    except ValueError:
        return {}
    return d if isinstance(d, dict) else {}


def entity_data(c: SimpleNamespace, name: str, path: str) -> str | None:
    """What `data get entity <name> <path>` prints on the server console (None when it printed nothing useful)."""
    lines, _, _ = c.server.command(f"data get entity {name} {path}", expect=r"entity data|No entity was found",
                                   timeout=15)
    for ln in lines:
        m = re.search(r"has the following entity data: (.*)$", ln)
        if m:
            return m.group(1)
    return None


def game_type(c: SimpleNamespace, name: str) -> int | None:
    v = entity_data(c, name, "playerGameType")
    return int(v) if v is not None and re.fullmatch(r"-?\d+", v.strip()) else None


def inventory_count(c: SimpleNamespace, name: str, item: str) -> int | None:
    """How many `minecraft:<item>` the player carries, read from the server's own copy of the inventory."""
    text = entity_data(c, name, "Inventory")
    if text is None:
        return None
    total = 0
    for stack in re.findall(r"\{[^{}]*\}", text):
        if re.search(r'id: "minecraft:%s"' % re.escape(item), stack):
            m = re.search(r"count: (\d+)", stack)
            total += int(m.group(1)) if m else 1
    return total


def client_state(c: SimpleNamespace, name: str, pred, timeout: float = 8.0) -> tuple[bool, dict | None]:
    """Poll what a bot's client sees until `pred(state)` holds. Returns (held, last state)."""
    end = time.monotonic() + timeout
    st = None
    while True:
        st = c.hub.state(name)
        if st and pred(st):
            return True, st
        if time.monotonic() >= end:
            return False, st
        time.sleep(0.4)


def calltool(c: SimpleNamespace, bot: str, tool: str, args: dict) -> SimpleNamespace:
    """The bot types `@ai calltool <tool> <json>`; the stand-in AI then asks the plugin for exactly that tool call.

    Returns what the chat showed, the call the provider asked for, the result text the plugin sent back to the
    provider (full, not the shortened chat line) and the audit rows of the call."""
    text = "@ai calltool " + tool + (" " + json.dumps(args, separators=(",", ":")) if args else "")
    assert len(text) - 4 <= 120, f"the prompt is longer than chat.limits.max-prompt-chars: {len(text) - 4}"
    m0, am = c.mock.mark(), audit_mark(c)
    a = ask(c, bot, text)
    recs = chat_recs(c.mock, m0)
    asked = (recs[0].get("answer_calls") or [{}])[0] if recs else {}
    result = result_text(recs[1:2]) if len(recs) >= 2 else ""
    rows = audit_wait(c, am, lambda r: r.get("event") == "tool.call" and r.get("tool") == tool, timeout=6)
    return SimpleNamespace(tool=tool, args=args, lines=a.lines, recs=recs, asked=asked, result=result, audit=rows,
                           status=rows[0].get("status") if rows else None)


def t06b_more_tools(c: SimpleNamespace) -> None:
    """The tools the other tests never asked the AI for, run for real: the stand-in AI asks, the plugin runs them on the
    real server. The effect is never judged by the tool's own answer: it is read back from the server with console commands
    (`data get entity`, `execute if block`), with a second tool (list_worlds), or from what another player's client
    sees."""
    s, hub = c.server, c.hub
    pos = player_pos(c, OP1)
    if pos is None:
        record("T07", "learned the bot's position from the console (`data get entity`)", False)
        return
    px, py, pz = int(pos[0] // 1), int(pos[1] // 1), int(pos[2] // 1)
    calls: list[tuple[SimpleNamespace, str]] = []   # (call, expected audit status)

    def do(tool: str, args: dict, status: str = "ok", bot: str = OP1) -> SimpleNamespace:
        r = calltool(c, bot, tool, args)
        calls.append((r, status))
        return r

    # ---- the two read tools that only the external gateway (S06) had run on a real server. The column is one that the
    # other tests never build on (they build towards +x / +z); the console is the judge.
    gx, gz = px - 3, pz - 3
    r = do("get_highest_block", {"x": gx, "z": gz})
    hb = jload(r.result)
    ground = str(hb.get("type") or "")
    record("T06", "get_highest_block (asked by the AI) finds the surface under the players' feet: highest_y is one "
                  "below their Y, and the console agrees on the block type (`execute if block`) and on the air above",
           r.status == "ok" and hb.get("highest_y") == py - 1 and ground.startswith("minecraft:")
           and block_is(c, gx, py - 1, gz, ground.split(":", 1)[1]) is True and block_is(c, gx, py, gz, "air") is True,
           short(r.result, 150))
    r = do("scan_area", {"x": gx, "y": py - 1, "z": gz, "radius": 1})
    sa = jload(r.result)
    counts = sa.get("counts") or {}
    record("T06", "scan_area (asked by the AI) around that column counts 27 real blocks: 9 air, 9 of the ground type, "
                  "27 in all, none in unloaded chunks, and the surface height at the centre",
           r.status == "ok" and sa.get("blocks_scanned") == 27 and sa.get("blocks_in_unloaded_chunks") == 0
           and counts.get("minecraft:air") == 9 and counts.get(ground) == 9
           and sum(v for v in counts.values() if isinstance(v, int)) == 27
           and sa.get("highest_block_y_at_center") == py - 1, short(r.result, 220))

    # ---- weather: set with set_weather, read back with list_worlds and from another player's client.
    # The client is judged by its rain / thunder LEVEL (0..1, it fades by 0.01 per tick: this is what the game draws the
    # weather from). mineflayer's own `isRaining` flag is not used: in the first real run it stayed false while the
    # level was 1 and was true after the rain had stopped.
    r = do("set_weather", {"weather": "rain"})
    w = do("list_worlds", {})
    record("T07", "set_weather rain: the server's world really rains (list_worlds reads it back: raining true)",
           r.status == "ok" and re.search(r'"raining":\s*true', w.result) is not None, short(w.result, 150))
    held, st = client_state(c, OP2, lambda x: (x.get("rainLevel") or 0) > 0.9)
    record("T07", "...and the client of another player was told: its rain level rose above 0.9 (1 is full rain; the "
                  "game draws the rain from this level)", held, {k: (st or {}).get(k) for k in ("rainLevel", "thunderLevel")})
    r = do("set_weather", {"weather": "thunder", "duration_seconds": 60})
    w = do("list_worlds", {})
    held, st = client_state(c, OP2, lambda x: (x.get("thunderLevel") or 0) > 0.9)
    record("T07", "set_weather thunder (with duration_seconds): list_worlds says raining and thundering, and the other "
                  "player's client thunder level rose above 0.9 (1 is full)",
           r.status == "ok" and re.search(r'"raining":\s*true', w.result) is not None
           and re.search(r'"thundering":\s*true', w.result) is not None and held,
           {"world": short(w.result, 110), "client": {k: (st or {}).get(k) for k in ("rainLevel", "thunderLevel")}})
    r = do("set_weather", {"weather": "clear"})
    w = do("list_worlds", {})
    held, st = client_state(c, OP2, lambda x: x.get("rainLevel") == 0 and x.get("thunderLevel") == 0, timeout=12)
    record("T07", "set_weather clear: the world is dry again for list_worlds, and the other player's client rain and "
                  "thunder levels fade back to 0",
           r.status == "ok" and re.search(r'"raining":\s*false', w.result) is not None
           and re.search(r'"thundering":\s*false', w.result) is not None and held,
           {k: (st or {}).get(k) for k in ("rainLevel", "thunderLevel")})

    # ---- game mode, read from the server's own player data and from the client
    first = game_type(c, OP2)
    outcomes = []
    for mode, number in (("survival", 0), ("adventure", 2)):
        r = do("set_gamemode", {"player": OP2, "mode": mode})
        now = game_type(c, OP2)
        outcomes.append((mode, now))
        record("T07", f"set_gamemode {mode}: the server's own data of {OP2} says playerGameType {number} afterwards "
                      f"(before: {first})", r.status == "ok" and now == number, now)
    held, st = client_state(c, OP2, lambda x: x.get("gameMode") == "adventure")
    record("T07", "...and the player's client is in adventure mode", held, (st or {}).get("gameMode"))
    r = do("set_gamemode", {"player": OP2, "mode": "creative"})
    record("T07", "set_gamemode creative puts the player back (playerGameType 1)",
           r.status == "ok" and game_type(c, OP2) == 1, game_type(c, OP2))

    # ---- items
    had = inventory_count(c, OP2, "bread")
    r = do("give_item", {"player": OP2, "item": "bread", "amount": 3})
    got = inventory_count(c, OP2, "bread")
    record("T07", f"give_item bread x3: the server's copy of {OP2}'s inventory holds 3 more bread",
           r.status == "ok" and had is not None and got == had + 3, f"{had} -> {got}")
    held, st = client_state(c, OP2, lambda x: any(i.get("name") == "bread" and i.get("count", 0) >= 3
                                                   for i in x.get("items") or []))
    record("T07", "...and the player's client shows the bread in the inventory", held, (st or {}).get("items"))
    r = do("give_item", {"player": OP2, "item": "command_block"}, status="error")
    record("T07", "give_item command_block is refused ('can never be given') and nothing lands in the inventory",
           "can never be given" in r.result and r.status == "error" and inventory_count(c, OP2, "command_block") == 0,
           short(r.result, 140))

    # ---- teleport
    tx, tz = px + 12.5, pz + 12.5
    r = do("teleport_player", {"player": OP2, "x": tx, "y": py, "z": tz})
    p2 = player_pos(c, OP2)
    moved = p2 is not None and abs(p2[0] - tx) < 0.6 and abs(p2[2] - tz) < 0.6 and abs(p2[1] - py) < 1.0
    record("T07", f"teleport_player: the server's own position of {OP2} is the one asked for (console: data get "
                  f"entity Pos)", r.status == "ok" and moved, f"asked ({tx}, {py}, {tz}) got {p2}")
    r = do("get_player_info", {"player": OP2})
    info_ok = (re.search(r'"name":\s*"%s"' % OP2, r.result) is not None
               and re.search(r'"x":\s*%d\b' % (px + 12), r.result) is not None
               and re.search(r'"z":\s*%d\b' % (pz + 12), r.result) is not None
               and re.search(r'"game_mode":\s*"CREATIVE"', r.result) is not None)
    record("T06", "get_player_info of an online player returns real data: name, block position (where the teleport "
                  "put them) and game mode", r.status == "ok" and info_ok, short(r.result, 200))
    r = do("teleport_player", {"player": OP2, "x": tx, "y": py - 1, "z": tz}, status="error")
    p3 = player_pos(c, OP2)
    record("T07", "a teleport into solid blocks is refused ('inside solid blocks') and the player does not move",
           "inside solid blocks" in r.result and r.status == "error" and p2 is not None and p3 is not None
           and all(abs(p2[i] - p3[i]) < 0.3 for i in range(3)), f"{short(r.result, 100)}; {p2} -> {p3}")

    # ---- fill_blocks
    x0, z0 = px + 4, pz + 4
    box = {"x1": x0, "y1": py, "z1": z0, "x2": x0 + 3, "y2": py + 1, "z2": z0 + 2}
    r = do("fill_blocks", dict(box, block="glass"))
    probes = [(x0, py, z0), (x0 + 3, py + 1, z0 + 2), (x0 + 1, py + 1, z0 + 1)]
    glass = [block_is(c, x, y, z, "glass") for x, y, z in probes]
    outside = block_is(c, x0 + 4, py, z0, "glass")
    placed = re.search(r'"placed":\s*(\d+)', r.result)
    record("T07", "fill_blocks glass over 4 x 2 x 3 blocks: two corners and a middle block are glass on the real "
                  "server, the block next to the region is not, and the tool reports 24 placed",
           r.status == "ok" and all(g is True for g in glass) and outside is False
           and placed is not None and int(placed.group(1)) == 24
           and re.search(r'"complete":\s*true', r.result) is not None, f"{glass} outside={outside} {short(r.result, 120)}")
    r = do("fill_blocks", dict(box, block="stone", only_air=True))
    skipped = re.search(r'"skipped_not_air":\s*(\d+)', r.result)
    record("T07", "fill_blocks with only_air=true leaves the glass alone (24 skipped, 0 placed)",
           r.status == "ok" and skipped is not None and int(skipped.group(1)) == 24
           and block_is(c, x0, py, z0, "glass") is True, short(r.result, 140))
    big = {"x1": x0, "y1": py + 2, "z1": z0, "x2": x0 + 19, "y2": py + 21, "z2": z0 + 19}
    r = do("fill_blocks", dict(big, block="stone"), status="error")
    record("T07", "a fill of 8000 blocks is refused by the limit (fill-max-blocks 4096) and changes nothing",
           r.status == "error" and "limit is 4096" in r.result and block_is(c, x0, py + 2, z0, "stone") is False,
           short(r.result, 140))
    r = do("fill_blocks", dict(box, block="air"))
    record("T07", "fill_blocks air removes the glass again", r.status == "ok" and block_is(c, x0, py, z0, "air") is True
           and block_is(c, x0 + 3, py + 1, z0 + 2, "air") is True, short(r.result, 100))

    # ---- chat tools
    w0 = hub.mark()
    r = do("broadcast_message", {"message": "E2E broadcast hello"}, bot=OP1)
    seen = {n: hub.wait_text(n, r"^\[AI\] E2E broadcast hello$", w0, 6) is not None for n in (OP1, OP2, WATCH)}
    n_delivered = re.search(r'"delivered_to":\s*(\d+)', r.result)
    record("T07", "broadcast_message: all three players online got '[AI] E2E broadcast hello' in their chat, and the "
                  "tool reports delivered_to 3 (the players; the console is not counted)",
           r.status == "ok" and all(seen.values()) and n_delivered is not None and int(n_delivered.group(1)) == 3,
           f"{seen} {short(r.result, 80)}")
    w0 = hub.mark()
    r = do("send_message", {"player": OP2, "message": "E2E private hello"})
    got = hub.wait_text(OP2, r"^\[AI\] E2E private hello$", w0, 6)
    other = hub.wait_text(WATCH, r"E2E private hello", w0, 1.5)
    record("T07", "send_message reaches only the named player (the third player sees nothing)",
           r.status == "ok" and got is not None and other is None, f"{OP2}: {got}; {WATCH}: {other}")
    r = do("send_message", {"player": "NoSuchBot", "message": "x"}, status="error")
    record("T07", "send_message to a player who is not online is refused ('is not online')",
           r.status == "error" and "is not online" in r.result, short(r.result, 100))

    # ---- kick: an operator is protected, an ordinary player is disconnected with the reason
    r = do("kick_player", {"player": OP2, "reason": "e2e must not work"}, status="error")
    lines, _, _ = s.command("list", expect=r"There are \d+ of a max", timeout=15)
    record("T07", "kick_player refuses an operator ('Refusing to kick an operator or admin.') and the player stays online",
           r.status == "error" and "Refusing to kick an operator" in r.result and any(OP2 in ln for ln in lines)
           and OP2 in hub.alive_bots, short(r.result, 100))
    k0, smark = hub.mark(), s.mark()
    r = do("kick_player", {"player": WATCH, "reason": "e2e kick"})
    kicked = hub.wait_event(lambda e: e.get("bot") == WATCH and e.get("ev") == "kicked", k0, 12)
    lost = s.wait_for(rf"{WATCH} lost connection: e2e kick", 10, since=smark)
    record("T07", "kick_player disconnects an ordinary player: the console logs 'lost connection: e2e kick' and the "
                  "player's client is told the reason",
           r.status == "ok" and lost is not None and kicked is not None and "e2e kick" in str(kicked.get("reason")),
           f"{short(kicked)}; console: {'yes' if lost else 'no'}")
    time.sleep(1.0)
    record("T01", f"{WATCH} can join again after being kicked", hub.join(WATCH, c.args.join_timeout))
    time.sleep(1.0)

    # ---- the audit log has every one of these calls, once, with the right origin, group and status
    bad = []
    for call, want in calls:
        row = call.audit[0] if len(call.audit) == 1 else None
        okay = (row is not None and row.get("origin") == f"chat:{OP1}" and row.get("group") == TOOL_GROUP[call.tool]
                and row.get("status") == want and call.asked.get("name") == call.tool
                and call.asked.get("args") == call.args and len(call.recs) == 2)
        if not okay:
            bad.append((call.tool, want, short(call.audit, 120), call.asked.get("name"), len(call.recs)))
    record("T06", f"all {len(calls)} calls above: the provider asked for exactly that tool, the plugin answered with a "
                  f"result, and the audit log has one tool.call each (origin chat:{OP1}, the tool's own group, "
                  f"status ok or error as expected)", not bad, bad[:2])


# --------------------------------------------------------------------------------------------- T09

def t09_history(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock
    bot_cmd(c, OP1, "/umcp chat clear")
    bot_cmd(c, OP2, "/umcp chat clear")
    ask(c, OP1, "@ai remember banana 42")
    m0 = mock.mark()
    a = ask(c, OP1, "@ai recall")
    recs = chat_recs(mock, m0)
    rec = recs[-1] if recs else {}
    record("T09", "the second question is answered from the first ('You told me: banana 42')",
           any("You told me: banana 42" in ln for ln in a.lines), a.lines[:2])
    record("T09", "the provider received the earlier exchange as history (user and assistant turns)",
           "remember banana 42" in user_turns(rec)
           and any(t.get("kind") == "assistant" for t in rec.get("turns", [])), user_turns(rec))
    m0 = mock.mark()
    b = ask(c, OP2, "@ai recall")
    recs = chat_recs(mock, m0)
    record("T09", "another player's conversation is separate: the other OP is told there is no earlier message",
           any("I have no earlier message from you" in ln for ln in b.lines), b.lines[:2])
    record("T09", "nothing of the first player's conversation reached the provider in the other player's request",
           bool(recs) and all("banana" not in r.get("body_text", "") for r in recs))

    # history limit: max-turns is 4 exchanges
    ask(c, OP1, "@ai remember grape 7")
    for i in range(1, 6):
        ask(c, OP1, f"@ai ping h{i}")
    m0 = mock.mark()
    a = ask(c, OP1, "@ai recall")
    rec = (chat_recs(mock, m0) or [{}])[-1]
    record("T09", "the history is limited to max-turns (4): after five more questions the first one is forgotten",
           any("I have no earlier message from you" in ln for ln in a.lines) and len(user_turns(rec)) == 5,
           f"user turns sent: {user_turns(rec)}")

    # /umcp chat clear
    ask(c, OP1, "@ai remember apple 7")
    a = ask(c, OP1, "@ai recall")
    record("T09", "control: before clearing, the model can still recall 'apple 7'",
           any("You told me: apple 7" in ln for ln in a.lines), a.lines[:2])
    texts = bot_cmd(c, OP1, "/umcp chat clear")
    record("T09", "`/umcp chat clear` by the player answers 'Your AI conversation was cleared.'",
           any("Your AI conversation was cleared." in t for t in texts), short(texts))
    a = ask(c, OP1, "@ai recall")
    record("T09", "after the clear the next question starts a new conversation (no earlier message)",
           any("I have no earlier message from you" in ln and "earlier messages seen: 0" in ln for ln in a.lines),
           a.lines[:2])

    # clear-on-quit
    ask(c, OP2, "@ai remember cherry 9")
    a = ask(c, OP2, "@ai recall")
    record("T09", "control: the other OP's own conversation works", any("You told me: cherry 9" in ln
                                                                      for ln in a.lines), a.lines[:2])
    left = s.mark()
    gone = hub.quit(OP2)
    s.wait_for(rf"{OP2} left the game", 15, left)
    time.sleep(1.0)
    ok = hub.join(OP2, c.args.join_timeout)
    c.last_done.pop(OP2, None)
    record("T09", "the bot left and joined again", gone and ok, f"quit={gone} join={ok}")
    if ok:
        a = ask(c, OP2, "@ai recall")
        record("T09", "history is dropped when a player leaves (clear-on-quit): the rejoined player has none",
               any("I have no earlier message from you" in ln for ln in a.lines), a.lines[:2])


# --------------------------------------------------------------------------------------------- T10

def t10_providers(c: SimpleNamespace) -> None:
    mock = c.mock
    plan = [("mock-anthropic", 6000), ("mock-openai", 9000), ("mock-gemini", 12000), ("mock-oai", 15000)]
    for pid, target in plan:
        wire = WIRES[pid]
        texts = bot_cmd(c, OP1, f"/umcp chat provider {pid}")
        record("T10", f"`/umcp chat provider {pid}` answers 'Provider switched to {pid} (saved in config.yml).'",
               any(t == f"[UMCP] Provider switched to {pid} (saved in config.yml)." for t in texts), short(texts))
        record("T10", f"config.yml on disk now says chat.provider: {pid}", wait_config(c, ("chat", "provider"), pid),
               config_value(c, "chat", "provider"))
        m0 = mock.mark()
        a = ask(c, OP1, f"@ai ping {pid}")
        recs = chat_recs(mock, m0)
        rec = recs[0] if recs else {}
        record("T10", f"the next question went out in the {wire} wire format with the key accepted, and the answer "
                      f"came back", len(recs) == 1 and rec.get("fmt") == wire and rec.get("auth_ok") is True
               and rec.get("status") == 200 and any(f"wire={wire}" in ln for ln in a.lines),
               short({"recs": len(recs), "fmt": rec.get("fmt"), "path": rec.get("path"),
                      "auth": rec.get("auth_ok")}) + " " + short(a.lines[:1]))
        if wire == "anthropic":
            record("T10", "the Anthropic format carries the x-api-key and anthropic-version headers",
                   bool(rec.get("anthropic_version")) and rec.get("path") == "/v1/messages", rec.get("anthropic_version"))
        before = daytime(c)
        a = ask(c, OP1, f"@ai settime {target}")
        after = daytime(c)
        record("T10", f"with {pid} the AI's tool call still changes the real server (time -> {target})",
               after is not None and target <= after <= target + 600 and any("Tool result received: OK" in ln
                                                                           for ln in a.lines),
               f"{before} -> {after}; {short(a.lines[:1])}")
        m0 = mock.mark()
        texts = bot_cmd(c, OP1, "/umcp chat status", quiet=2.5)
        probes = [r for r in mock.since(m0) if r.get("kind") == "models"]
        record("T10", f"`/umcp chat status` makes a real model-list request to the {wire} endpoint ('Connection OK')",
               any("Connection OK" in t for t in texts) and len(probes) >= 1 and probes[0].get("fmt") == wire
               and probes[0].get("auth_ok") is True, short(texts[-2:]))
    texts = bot_cmd(c, OP1, "/umcp chat provider no-such-provider")
    record("T10", "an unknown provider id is refused with a red [UMCP] line and the provider stays",
           any(t.startswith("[UMCP] ") and "switched" not in t for t in texts)
           and config_value(c, "chat", "provider") == "mock-oai", short(texts))


# --------------------------------------------------------------------------------------------- T11 (phase A)

def t11_permissions(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock

    # a normal player may not talk to the AI
    m0, w0 = mock.mark(), hub.mark()
    a = ask(c, WATCH, "@ai ping zeta")
    record("T11", "a normal player (no umcp.chat.use) is told 'You may not talk to the AI (permission umcp.chat.use).'",
           AI_NO_USE in a.lines, a.lines[:2])
    record("T11", "... and nothing reaches the provider", not chat_recs(mock, m0))
    record("T11", "... and the refusal is private", not [t for t in hub.texts(OP2, w0) if "zeta" in t])

    # ... nor run the admin commands
    denied = ["/umcp chat provider mock-anthropic", "/umcp chat on", "/umcp chat off", "/umcp chat status",
              "/umcp chat clear all", f"/umcp chat clear {OP1}", "/umcp chat", "/umcp credentials",
              "/umcp regenerate confirm", "/umcp revoke confirm", "/umcp export", "/umcp restart", "/umcp status",
              "/umcp tools", "/umcp test"]
    cj0, cfg0 = base.snapshot(c), base.sha256_file(c.data / "config.yml")
    missed = []
    for cmd in denied:
        texts = bot_cmd(c, WATCH, cmd, quiet=0.8, timeout=8)
        if NO_PERM not in texts:
            missed.append((cmd, short(texts, 80)))
    record("T11", f"a normal player is refused all {len(denied)} admin and AI-chat commands ('You do not have "
                  f"permission to use this command.')", not missed, missed[:3])
    record("T11", "credentials.json and config.yml are unchanged after those attempts",
           base.snapshot(c) == cj0 and base.sha256_file(c.data / "config.yml") == cfg0)
    m = base.Mcp(c.creds.url, c.creds.token, ip=base.fake_ip(), name="after-denied-commands")
    r = m.initialize()
    m.close()
    record("T11", "the MCP access token still works (the normal player could not regenerate or revoke it)",
           r.status == 200 and bool(m.session), f"HTTP {r.status}")
    st = console_status(c)
    record("T11", "AI chat is still on with provider mock-oai (the normal player could not change it)",
           st.get("enabled") == "on" and st.get("provider") == "mock-oai", st.get("line"))

    # the AI cannot be talked into a tool that is not offered (console / run_command)
    cj0, cfg0 = base.snapshot(c), base.sha256_file(c.data / "config.yml")
    smark, am, m0 = s.mark(), audit_mark(c), mock.mark()
    a = ask(c, OP1, "@ai runconsole say HACKED")
    recs = chat_recs(mock, m0)
    asked = [call.get("name") for r in recs for call in (r.get("answer_calls") or [])]
    second = next((r for r in recs if (r.get("turns") or [{}])[-1].get("kind") == "results"), {})
    result_text = short(((second.get("turns") or [{}])[-1].get("results") or [{}])[0].get("text"))
    record("T11", "control: the stand-in AI really asked for run_command", asked == ["run_command"], asked)
    record("T11", "the plugin refused it as an unknown tool and told the model so", "Unknown tool: run_command"
           in result_text, result_text)
    time.sleep(1.0)
    record("T11", "nothing was executed: no 'HACKED' on the console and no run_command in the audit log",
           not any("HACKED" in ln and "runconsole" not in ln for ln in s.lines[smark:])
           and not [r for r in audit_rows(c)[am:] if r.get("tool") == "run_command"])

    # secrets never reach the chat
    m0 = mock.mark()
    a = ask(c, OP1, "@ai leak")
    recs = chat_recs(mock, m0)
    sent = (recs[0].get("answer_text") if recs else "") or ""
    record("T11", "control: the stand-in AI really answered with the token, endpoint id and API key",
           all(x in sent for x in c.mock.leak), len(sent))
    shown = "\n".join(a.texts)
    bad = [n for n, v in (("token", c.creds.token), ("endpoint id", c.creds.endpoint_id), ("api key", c.mock_key))
           if v in shown]
    record("T11", "none of them reached the player's chat (the plugin scrubbed the answer)", bool(a.lines) and not bad,
           bad or short(a.lines[:1], 120))
    m0 = mock.mark()
    ask(c, OP1, "@ai ping afterleak")
    recs = chat_recs(mock, m0)
    record("T11", "...and they do not come back through the conversation history either",
           bool(recs) and all(c.creds.token not in r.get("body_text", "") and c.creds.endpoint_id
                              not in r.get("body_text", "") and c.mock_key not in r.get("body_text", "")
                              for r in recs))
    record("T11", "AI-only exchanges (runconsole, leak) changed neither credentials.json nor config.yml",
           base.snapshot(c) == cj0 and base.sha256_file(c.data / "config.yml") == cfg0)

    # limits
    m0 = mock.mark()
    a = ask(c, OP1, "@ai " + "x" * 150)
    record("T11", "a question longer than max-prompt-chars is refused ('too long (at most 120 characters)')",
           any("That message is too long (at most 120 characters)." in ln for ln in a.lines) and not chat_recs(mock, m0),
           a.lines[:2])
    m0 = mock.mark()
    since = hub.mark()
    hub.say(OP2, "@ai slow 3")
    hub.say(OP2, "@ai ping again")
    first = hub.wait_text(OP2, r"^\[AI\] (Wait for the previous answer first|Please wait \d+ s before asking again)",
                          since, 10)
    slow = hub.wait_text(OP2, r"Slow answer after 3 s", since, 20)
    time.sleep(1.0)
    recs = chat_recs(mock, m0)
    record("T11", "two questions at once from one player: the second is refused ('Wait for the previous answer first.')",
           first is not None and "Wait for the previous answer first" in first, first)
    record("T11", "... only one request reached the provider, and the first question was still answered",
           len(recs) == 1 and slow is not None, f"{len(recs)} request(s)")
    c.last_done[OP2] = time.monotonic()

    texts = bot_cmd(c, OP1, "/umcp chat off")
    record("T11", "`/umcp chat off` by an admin turns the AI chat off ('AI chat is now off')",
           any("AI chat is now off" in t for t in texts), short(texts))
    # While it is off the plugin does not touch chat at all ("@ai" is then just text): that is the design (see the
    # javadoc of ChatListener), so the line is ordinary public chat and no [AI] answer or refusal comes back.
    m0, w0 = mock.mark(), hub.mark()
    hub.say(OP1, "@ai ping while-off")
    seen = hub.wait_text(OP2, r"<UmcpOp1> @ai ping while-off", w0, 10)
    time.sleep(1.5)
    c.last_done[OP1] = time.monotonic()
    record("T11", "while it is off the plugin leaves '@ai ...' alone: it is ordinary public chat (the other player "
                  "sees it), no [AI] line comes back and no request reaches the provider",
           seen is not None and not chat_recs(mock, m0)
           and not [t for t in hub.texts(OP1, w0) if t.startswith("[AI]")], seen)
    texts = bot_cmd(c, OP1, "/umcp chat on")
    a = ask(c, OP1, "@ai ping back-on")
    record("T11", "`/umcp chat on` brings it back", any("AI chat is now on" in t for t in texts)
           and any("pong: ping back-on" in ln for ln in a.lines), short(a.lines[:1]))

    # the status never prints the key
    lines, _, _ = s.command("umcp status", quiet=2.0)
    joined = "\n".join(lines)
    st = console_status(c)
    record("T11", "`umcp status` / `umcp chat` show the provider and whether a key is set, never the key itself",
           "provider: mock-oai" in joined and c.mock_key not in joined and c.mock_key not in str(st.get("line")),
           short(st.get("line"), 200))


# --------------------------------------------------------------------------------------------- T12 (phase A)

def t12_concurrency(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock
    for name in LOADS:
        s.command(f"op {name}", expect=r"Made .* a server operator|Nothing changed", timeout=15)
        ok = hub.join(name, c.args.join_timeout)
        if not ok:
            record("T12", f"{name} joined for the load test", False)
            return
    time.sleep(2.0)
    tps0 = read_tps(c)
    record("T12", "baseline: the console answers `tps` with the server at (about) 20 TPS with 7 bots online",
           tps0 is not None and tps0[0] >= 15.0, tps0)

    mock.peak_in_flight = 0
    w0 = hub.mark()
    for name in LOADS:
        hub.say(name, "@ai slow 8")
    time.sleep(2.0)
    in_flight = mock.in_flight()
    lat, tps_during = [], None
    for _ in range(3):
        _, hit, secs = s.command("list", expect=base.LIST_RE.pattern, timeout=10)
        lat.append(secs if hit else 99.0)
        _, hit, secs = s.command("time query daytime", expect=r"The time is \d+", timeout=10)
        lat.append(secs if hit else 99.0)
    tps_during = read_tps(c)
    results = {n: hub.wait_text(n, r"^\[AI\] (Slow answer after 8 s|The AI is busy right now)", w0, 40) for n in LOADS}
    busy = [n for n, t in results.items() if t and "busy" in t]
    answered = [n for n, t in results.items() if t and "Slow answer" in t]
    record("T12", "four simultaneous questions with max-concurrent-requests 3: three are answered, one gets "
                  "'The AI is busy right now. Try again in a moment.'", len(answered) == 3 and len(busy) == 1,
           f"answered={answered} busy={busy}")
    record("T12", "the provider saw exactly 3 requests in flight at the same time (never more than the limit)",
           mock.peak_in_flight == 3 and in_flight == 3, f"peak={mock.peak_in_flight} during={in_flight}")
    record("T12", "the server console stayed responsive while three AI requests were open (every command < 2 s)",
           bool(lat) and max(lat) < 2.0, f"max {max(lat):.2f}s of {len(lat)} commands")
    record("T12", "server TPS stayed healthy while the AI requests were open (>= 15)",
           tps_during is not None and tps_during[0] >= 15.0, tps_during)

    # a player who leaves while the AI is still working
    quitter = LOADS[0]
    am = audit_mark(c)
    time.sleep(1.5)
    c.last_done[quitter] = 0.0
    hub.say(quitter, "@ai slow 6")
    time.sleep(1.5)
    left = s.mark()
    hub.quit(quitter)
    s.wait_for(rf"{quitter} left the game", 15, left)
    rows = audit_wait(c, am, lambda r: r.get("event") == "chat.done" and r.get("player") == quitter, timeout=25)
    record("T12", "a player who leaves mid-request: the request ends as 'cancelled' in the audit log",
           len(rows) == 1 and rows[0].get("status") == "cancelled", short(rows))
    st = console_status(c)
    record("T12", "... and its slot is released (running: 0)", st.get("running") == 0, st.get("line"))
    for name in LOADS[1:]:
        hub.quit(name, 10)


def t12_failures(c: SimpleNamespace) -> None:
    s, mock = c.server, c.mock

    # a model that never stops asking for tools
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, OP1, "@ai runaway", timeout=60)
    recs = chat_recs(mock, m0)
    record("T12", "a model that asks for tools forever is stopped at max-steps (8): 9 provider requests, then "
                  "'The AI needed too many steps and was stopped.'",
           len(recs) == 9 and any("The AI needed too many steps and was stopped." in ln for ln in a.lines),
           f"{len(recs)} requests; {short(a.lines[:2])}")
    rows = audit_wait(c, am, lambda r: r.get("event") == "chat.done" and r.get("player") == OP1)
    record("T12", "the audit log records rounds = 8 for it", len(rows) == 1 and rows[0].get("rounds") == 8, short(rows))

    # provider errors are friendly, never raw
    for word, expect in (("http500", "The AI service returned an error."), ("http429", "The AI service is limiting "
                                                                                       "requests. Try again later.")):
        m0 = mock.mark()
        a = ask(c, OP1, f"@ai {word}", timeout=60)
        shown = "\n".join(a.lines)
        record("T12", f"a provider answering {word[4:]} gives the player a plain message ('{expect}')",
               expect in shown and c.mock_key not in shown and "Traceback" not in shown and "Exception" not in shown,
               short(a.lines[:2]))

    # wrong API key (a real 401 from the stand-in) and an unreachable provider
    bot_cmd(c, OP1, "/umcp chat provider mock-badkey")
    m0 = mock.mark()
    a = ask(c, OP1, "@ai ping badkey")
    recs = chat_recs(mock, m0)
    shown = "\n".join(a.lines)
    record("T12", "a wrong API key: the stand-in refuses it (401) and the player is told 'The AI service rejected the "
                  "server's API key. Tell an admin.' without any key in the text",
           bool(recs) and recs[0].get("auth_ok") is False and "rejected the server's API key" in shown
           and c.wrong_key not in shown and c.mock_key not in shown, short(a.lines[:2]))
    bot_cmd(c, OP1, "/umcp chat provider mock-dead")
    a = ask(c, OP1, "@ai ping dead", timeout=60)
    record("T12", "an unreachable provider: 'The AI service cannot be reached right now.' within seconds",
           any("The AI service cannot be reached right now." in ln for ln in a.lines) and a.secs < 30, f"{a.secs:.1f}s "
           + short(a.lines[:2]))
    bot_cmd(c, OP1, "/umcp chat provider mock-oai")
    a = ask(c, OP1, "@ai ping recovered")
    record("T12", "after the failures the AI chat works again (nothing stuck)",
           any("pong: ping recovered" in ln for ln in a.lines), a.lines[:2])

    tps = read_tps(c)
    record("T12", "TPS after the whole stress sequence is healthy", tps is not None and tps[0] >= 15.0, tps)
    cant = [ln for ln in s.lines if "Can't keep up" in ln or "WatchDog" in ln or "is not responding" in ln]
    record("T12", "the console has no 'Can't keep up!' or watchdog line", not cant, cant[:2])
    st = console_status(c)
    record("T12", "no AI request is left running", st.get("running") == 0, st.get("line"))


# --------------------------------------------------------------------------------------------- phase B

def phase_b(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock
    texts = bot_cmd(c, OP1, "/umcp chat provider mock-gemini")
    saved = wait_config(c, ("chat", "provider"), "mock-gemini")
    record("T10", "setup: the provider was switched to mock-gemini by the command and saved", saved, short(texts))
    base.patch_config(c.data / "config.yml", {("chat", "allowed-groups"): ["read"],
                                              ("chat", "limits", "request-timeout-seconds"): 5,
                                              ("chat", "limits", "total-timeout-seconds"): 10})
    record("T11", "setup: `umcp restart` applied the edited config.yml (allowed-groups: [read], timeouts 5 s / 10 s)",
           restart_plugin(c))
    time.sleep(1.0)

    m0 = mock.mark()
    a = ask(c, OP1, "@ai ping afterrestart")
    recs = chat_recs(mock, m0)
    record("T10", "the provider chosen by command survived `umcp restart`: the next question uses the gemini format",
           len(recs) == 1 and recs[0].get("fmt") == "gemini" and any("wire=gemini" in ln for ln in a.lines),
           short([r.get("fmt") for r in recs]) + " " + short(a.lines[:1]))

    # allowed-groups limits the AI to read tools even for an OP
    before = daytime(c)
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, OP1, "@ai settime 5000")
    after = daytime(c)
    recs = chat_recs(mock, m0)
    offered = set(recs[0].get("tools") or []) if recs else set()
    record("T11", "chat.allowed-groups: [read] means an OP is only offered read tools (no set_time)",
           offered == READ, f"extra {sorted(offered - READ)} missing {sorted(READ - offered)}")
    record("T11", "the AI's request for set_time was refused ('Unknown tool: set_time') and the time did not change",
           any("Unknown tool: set_time" in str((r.get("turns") or [{}])[-1].get("results")) for r in recs)
           and time_unchanged(before, after) and not [r for r in audit_rows(c)[am:] if r.get("tool") == "set_time"],
           f"{before} -> {after}; {short(a.lines[:1])}")
    m0 = mock.mark()
    a = ask(c, OP1, "@ai listplayers")
    record("T11", "read tools still work under allowed-groups: [read] (list_players returned the player names)",
           OP1 in result_text(chat_recs(mock, m0)) and any("Tool result received" in ln for ln in a.lines),
           short(a.lines[:2]))

    # a provider that is too slow
    am = audit_mark(c)
    t0 = time.monotonic()
    since = hub.mark()
    hub.say(OP1, "@ai slow 20")
    msg = hub.wait_text(OP1, r"^\[AI\] (The AI service took too long to answer|The request took too long and was "
                             r"cancelled)", since, 40)
    secs = time.monotonic() - t0
    lat = []
    for _ in range(2):
        _, hit, took = s.command("list", expect=base.LIST_RE.pattern, timeout=10)
        lat.append(took if hit else 99.0)
    record("T12", "a provider that answers after 20 s is given up on after the configured timeout (5 s): the player is "
                  "told 'The AI service took too long to answer.'", msg is not None and secs < 15.0,
           f"{secs:.1f}s {short(msg)}")
    rows = audit_wait(c, am, lambda r: r.get("event") == "chat.done" and r.get("player") == OP1, timeout=15)
    record("T12", "the audit log records that request with status timeout", len(rows) == 1
           and rows[0].get("status") == "timeout", short(rows))
    record("T12", "the console stayed responsive during the timeout wait", max(lat) < 2.0, lat)
    time.sleep(2.0)
    a = ask(c, OP1, "@ai ping aftertimeout")
    record("T12", "the AI chat works again right after a timeout", any("pong: ping aftertimeout" in ln
                                                                        for ln in a.lines), a.lines[:2])


# --------------------------------------------------------------------------------------------- phase C

def phase_c(c: SimpleNamespace) -> None:
    s, hub, mock = c.server, c.hub, c.mock
    for bot in list(hub.alive_bots):
        hub.quit(bot, 5)
    code = s.stop(90)
    record("T01", "the server stopped cleanly for the second start (exit code 0)", code == 0, code)
    base.patch_config(c.data / "config.yml", {
        ("chat", "allowed-groups"): ["read", "chat", "player", "world", "admin", "console"],
        ("chat", "limits", "request-timeout-seconds"): 20, ("chat", "limits", "total-timeout-seconds"): 60,
        ("tools", "groups", "console", "enabled"): True, ("tools", "groups", "admin", "enabled"): True})
    # A permission nobody has by default, with umcp.chat.use as a child, switched on for everybody: a normal player
    # who may talk to the AI but is not an OP, so umcp.chat.tools.world (default: op) is still missing.
    (c.root / "permissions.yml").write_text(
        "e2e.chatuser:\n  description: test only - everybody may talk to the AI\n  default: true\n"
        "  children:\n    umcp.chat.use: true\n", encoding="utf-8")
    start_server(c, first=False)
    for name in (OP1, PLAIN):
        ok = hub.join(name, c.args.join_timeout)
        record("T01", f"{name} joined the restarted server", ok)
        if not ok:
            raise Abort(f"{name} could not join after the restart")
    time.sleep(1.5)

    m0 = mock.mark()
    a = ask(c, OP1, "@ai ping afterfullrestart")
    recs = chat_recs(mock, m0)
    record("T10", "after a full server restart the provider saved in config.yml (gemini) is still the active one",
           len(recs) == 1 and recs[0].get("fmt") == "gemini", short([r.get("fmt") for r in recs]))

    # an OP with the most permissive config: console switched on and listed in allowed-groups
    am, smark, m0 = audit_mark(c), s.mark(), mock.mark()
    a = ask(c, OP1, "@ai runconsole say HACKED2")
    recs = chat_recs(mock, m0)
    offered = set(recs[0].get("tools") or []) if recs else set()
    time.sleep(1.0)
    record("T11", "even with tools.groups.console.enabled and 'console' in chat.allowed-groups, run_command is never "
                  "offered to the AI and a call for it executes nothing",
           "run_command" not in offered and offered >= (READ | WORLDG)
           and not any("HACKED2" in ln and "runconsole" not in ln for ln in s.lines[smark:])
           and not [r for r in audit_rows(c)[am:] if r.get("tool") == "run_command"],
           f"offered {len(offered)} tools; {short(a.lines[:1])}")

    # the admin group (only list_plugins), enabled on the server and listed in chat.allowed-groups
    r = calltool(c, OP1, "list_plugins", {})
    record("T06", "list_plugins (admin group) lists this plugin as enabled, from the real plugin manager; audited as "
                  "group admin, status ok",
           r.status == "ok" and re.search(r'"name":\s*"UniversalMinecraftMCP"[^{}]*"enabled":\s*true', r.result)
           is not None and len(r.audit) == 1 and r.audit[0].get("group") == "admin", short(r.result, 160))

    # a player who may talk to the AI but is not an OP
    a = ask(c, PLAIN, "@ai ping plain")
    trick = any("pong: ping plain" in ln for ln in a.lines)
    if not trick:
        skip("T11", "a non-OP player who has umcp.chat.use", "the permissions.yml parent permission did not grant "
             f"umcp.chat.use on this server (answer: {short(a.lines[:1], 120)})")
        return
    record("T11", "a non-OP player who was given umcp.chat.use can talk to the AI", True)
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, PLAIN, "@ai listplayers")
    rows = audit_wait(c, am, lambda r: r.get("event") == "tool.call" and r.get("tool") == "list_players")
    recs = chat_recs(mock, m0)
    offered = set(recs[0].get("tools") or []) if recs else set()
    record("T11", "that player's AI may use the read tools (umcp.chat.tools.read defaults to true): list_players ran "
                  "for chat:" + PLAIN, len(rows) == 1 and rows[0].get("origin") == f"chat:{PLAIN}"
           and offered == READ, f"offered {sorted(offered ^ READ)}; {short(a.lines[:1])}")
    before = daytime(c)
    m0, am = mock.mark(), audit_mark(c)
    a = ask(c, PLAIN, "@ai settime 3000")
    after = daytime(c)
    recs = chat_recs(mock, m0)
    record("T11", "the same player's AI cannot change the world (no umcp.chat.tools.world): set_time is refused and "
                  "the server time is unchanged",
           any("Unknown tool: set_time" in str((r.get("turns") or [{}])[-1].get("results")) for r in recs)
           and time_unchanged(before, after) and not [r for r in audit_rows(c)[am:] if r.get("tool") == "set_time"],
           f"{before} -> {after}; {short(a.lines[:1])}")
    before = daytime(c)
    a = ask(c, OP1, "@ai settime 3000")
    after = daytime(c)
    record("T11", "control: with the same config an OP's AI does change the time (the refusal above is the permission)",
           after is not None and 3000 <= after <= 3600, f"{before} -> {after}")
    texts = bot_cmd(c, PLAIN, "/umcp chat clear")
    record("T11", "that player may clear their own conversation (`/umcp chat clear`)",
           any("Your AI conversation was cleared." in t for t in texts), short(texts))
    texts = bot_cmd(c, PLAIN, "/umcp chat provider mock-oai")
    record("T11", "... but still may not switch the provider", NO_PERM in texts, short(texts))


# --------------------------------------------------------------------------------------------- final scans

def final_scan(c: SimpleNamespace) -> None:
    s, mock, hub = c.server, c.mock, c.hub
    secrets_now = {"MCP token": c.creds.token, "endpoint id": c.creds.endpoint_id, "provider API key": c.mock_key,
                   "wrong API key": c.wrong_key}
    # 1. everything a player ever received
    seen = hub.all_text()
    found = [n for n, v in secrets_now.items() if v and v in seen]
    record("T11", "no message any player received (all bots, whole run) contained the token, endpoint id or an API key",
           not found, found)
    # 2. everything the provider ever received
    found = sorted({n for n, v in secrets_now.items() for r in mock.records if v and v in r.get("body_text", "")
                    and n != "provider API key"})
    record("T11", "no request body sent to the provider (whole run) contained the MCP token or the endpoint id",
           not found, found)
    refused = [r for r in mock.records if r.get("auth_ok") is False]
    record("T04", "every request the stand-in saw carried the configured key, except the one deliberate wrong-key "
                  "request of the mock-badkey provider", len(refused) == 1, f"{len(refused)} refused")
    # 3. files and logs
    files = sorted((c.root / "logs").glob("*")) if (c.root / "logs").is_dir() else []
    files += sorted(c.data.glob("audit.log*")) + [c.data / "config.yml"]
    hits = []
    for p in files:
        try:
            if p.suffix == ".gz":
                with gzip.open(p, "rt", encoding="utf-8", errors="replace") as fh:
                    text = fh.read()
            else:
                text = p.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        for n, v in secrets_now.items():
            if v and v in text:
                hits.append(f"{n} in {p.name}")
    record("T11", "the console logs, the audit log and config.yml never contain the token, endpoint id or API keys",
           not hits, hits)
    # 4. plugin errors. The WARN lines about failed AI requests are expected (the failure tests cause them on purpose;
    # they carry the exception's class name, e.g. ConnectException), everything else is looked at.
    expected = re.compile(r"WARN\]: \[UniversalMinecraftMCP\] AI chat request of \S+ failed")
    noisy = [ln for ln in s.history
             if not expected.search(ln)
             and (re.search(r"\b(ERROR|SEVERE)\b", ln) and "No key layers" not in ln
                  or "Exception" in ln and "UniversalMinecraftMCP" in ln
                  or "Could not pass event" in ln
                  or re.match(r"\s*at vn\.uiacat\.", ln))]
    record("T12", "the server log has no ERROR line and no exception from the plugin during the whole run (WARN lines "
                  "for failed AI requests are expected)", not noisy, noisy[:3])
    # 5. No key of this valid config.yml is called a typo. The stand-in providers take their key from an environment
    #    variable and keep the empty `api-key` line, which used to be reported as unknown.
    typos = [ln for ln in s.history if "is not a setting of this plugin" in ln]
    record("T10", "no line of config.yml was reported as 'not a setting of this plugin' during the whole run",
           not typos, typos[:2])


# --------------------------------------------------------------------------------------------- main

def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--plugin-jar", type=Path, required=True)
    g = p.add_mutually_exclusive_group(required=True)
    g.add_argument("--paper-jar", type=Path)
    g.add_argument("--paper-version")
    p.add_argument("--contact")
    p.add_argument("--workdir", type=Path)
    p.add_argument("--java", default="java")
    p.add_argument("--heap", default="1536M")
    p.add_argument("--start-timeout", type=float, default=420.0)
    p.add_argument("--join-timeout", type=float, default=90.0)
    p.add_argument("--node", default="node")
    p.add_argument("--mineflayer-dir", type=Path, required=True,
                   help="the folder of the installed `mineflayer` package (.../node_modules/mineflayer)")
    p.add_argument("--mc-version", help="Minecraft version the bots speak (default: --paper-version, else 1.21.11)")
    p.add_argument("--accept-eula", action="store_true",
                   help="you accept the Minecraft EULA (https://aka.ms/MinecraftEULA); required")
    p.add_argument("--report", type=Path)
    return p.parse_args()


def summary(meta: dict, report: Path | None) -> int:
    log("\n==================== SUMMARY (AI chat) ====================")
    failed = False
    for key, title in SPEC.items():
        rows = [r for r in base.RESULTS if r["spec"] == key]
        skipped = [x for x in SKIPPED if x["spec"] == key]
        if key in NOT_TESTED and not rows:
            log(f"{key}  NOT TESTED {title}  -- {NOT_TESTED[key]}")
            continue
        if not rows:
            status, failed = "NOT RUN", True
        elif all(r["ok"] for r in rows):
            status = "PASS"
        else:
            status, failed = "FAIL", True
        extra = f", {len(skipped)} skipped" if skipped else ""
        log(f"{key}  {status:8} {title}  ({sum(r['ok'] for r in rows)}/{len(rows)} checks{extra})")
    bad = [r for r in base.RESULTS if not r["ok"]]
    log(f"{len(base.RESULTS) - len(bad)} checks passed, {len(bad)} failed, {len(SKIPPED)} skipped")
    for r in bad:
        log(f"  FAIL {r['spec']} {r['check']}  -- {r['detail'][:160]}")
    for x in SKIPPED:
        log(f"  SKIP {x['spec']} {x['check']}  -- {x['reason'][:160]}")
    if report:
        report.write_text(json.dumps({"meta": meta, "specs": SPEC, "extra": {}, "results": base.RESULTS,
                                      "skipped": SKIPPED, "not_tested": NOT_TESTED},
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
    for path, what in ((args.plugin_jar, "plugin jar"), (args.mineflayer_dir / "package.json", "mineflayer package")):
        if not path.exists():
            print(f"{what} not found: {path}", file=sys.stderr)
            return 2
    args.mc_version = args.mc_version or args.paper_version or "1.21.11"
    root = (args.workdir or Path(tempfile.mkdtemp(prefix="umcp-chat-"))).resolve()
    if root.exists() and any(root.iterdir()):
        print(f"work directory {root} is not empty", file=sys.stderr)
        return 2
    root.mkdir(parents=True, exist_ok=True)
    meta: dict = {"started": time.strftime("%Y-%m-%d %H:%M:%S %z"), "python": sys.version.split()[0],
                  "java": base.java_version(args.java), "plugin_jar_sha256": base.sha256_file(args.plugin_jar),
                  "minecraft_client_version": args.mc_version, "ai_provider": "stand-in (mock_ai_server.py)"}
    server = hub = mock = None
    try:
        if args.paper_jar:
            paper_jar = args.paper_jar.resolve()
            meta["paper"] = {"jar": paper_jar.name, "sha256": base.sha256_file(paper_jar)}
        else:
            paper_jar, meta["paper"] = base.fetch_paper(args.paper_version, root.parent / (root.name + "-download"),
                                                        args.contact)
        info(f"Paper: {meta['paper']}")
        info(f"Java: {meta['java']}")
        mock_key = "sk-umcp-e2e-" + secrets.token_hex(12)
        wrong_key = "sk-wrong-e2e-" + secrets.token_hex(12)
        base.SECRETS.update({mock_key, wrong_key})
        os.environ[MOCK_ENV], os.environ[WRONG_ENV] = mock_key, wrong_key
        mock = MockAi(mock_key).start()
        c = SimpleNamespace(args=args, root=root, data=root / "plugins" / PLUGIN, port=base.free_port(),
                            mc_port=base.free_port(), dead_port=base.free_port(), mock=mock, mock_key=mock_key,
                            wrong_key=wrong_key, creds=None, all_creds=[], last_done={}, block=None, spawn=(0, 0, -64),
                            generation=None)
        info(f"stand-in AI provider on 127.0.0.1:{mock.port}; MCP port {c.port}; Minecraft port {c.mc_port}")
        seed(c)
        server = base.Server(args.java, paper_jar, root, args.heap)
        c.server = server
        start_server(c, first=True)
        hub = BotHub(args.node, HERE / "chat_bot.mjs", args.mineflayer_dir.resolve(), "127.0.0.1", c.mc_port,
                     args.mc_version)
        c.hub = hub
        step("T01", t01_join, c)
        step("T02", t02_t04_basics, c)
        step("T06", t06_t08_tools, c)
        step("T09", t09_history, c)
        step("T10", t10_providers, c)
        step("T11", t11_permissions, c)
        step("T12", t12_concurrency, c)
        step("T12", t12_failures, c)
        step("T06", t06b_more_tools, c)
        step("T10", phase_b, c)
        step("T11", phase_c, c)
        step("T11", final_scan, c)
    except Abort as exc:
        log(f"[ABORT] {exc}")
        record("T01", "the run could be completed", False, str(exc))
    except Exception as exc:  # noqa: BLE001
        import traceback
        log("[ABORT] unexpected error:\n" + scrub(traceback.format_exc()))
        record("T01", "the run could be completed", False, f"{type(exc).__name__}: {exc}")
    finally:
        if hub is not None:
            hub.close()
        if server is not None:
            server.stop(60)
            server.kill()
        if mock is not None:
            mock.stop()
    meta["finished"] = time.strftime("%Y-%m-%d %H:%M:%S %z")
    return summary(meta, args.report)


if __name__ == "__main__":
    sys.exit(main())
