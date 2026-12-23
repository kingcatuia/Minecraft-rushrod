#!/usr/bin/env python3
"""
A stand-in AI provider for the real-server test of the in-game AI chat (see e2e_paper_ai_chat.py).

WHAT IT IS: a small HTTP server on 127.0.0.1 that speaks the four wire formats of the plugin's provider adapters:

    /oai/chat/completions          type "openai-compatible"  (OpenAI Chat Completions)
    /oair/responses                type "openai"             (OpenAI Responses API)
    /anth/v1/messages              type "anthropic"          (Anthropic Messages API)
    /gem/models/<model>:generateContent   type "gemini"      (Google Gemini generateContent)

plus the model-listing GETs that `/umcp chat status` uses. It checks the API key header of each format, records
every request (path, headers that matter, the conversation it carried, the tool names offered) and answers with a
scripted "brain": keywords in the player's message decide whether it answers with text or asks for a tool call.

WHAT IT IS NOT: a real AI, and not evidence that OpenAI, Anthropic or Google accept what the plugin sends. It was
written from the same documentation as the plugin's adapters, so a misunderstanding shared by both would go
unnoticed. What it does prove is the plumbing on a real Paper server: chat message -> plugin -> HTTP request ->
parsed answer -> tool call -> real server -> result back to the provider -> text in the player's chat.

The brain (words are matched in the player's latest message, case-insensitively):

    calltool <name> [<json>]   ask for any tool with exactly these arguments (the player's own spelling is kept),
                               e.g.  calltool give_item {"player":"Bob","item":"bread","amount":3}
    settime <value>            ask for set_time {"time": value}
    weather clear|rain|thunder ask for set_weather
    setblock X Y Z <block>     ask for set_block
    getblock X Y Z             ask for get_block
    listplayers                ask for list_players
    runconsole <command>       ask for run_command (a tool that is never offered: must be refused)
    chain                      list_players, then server_info, then answer (two tool rounds)
    runaway                    ask for server_info again and again (must be stopped by the step limit)
    slow <seconds>             wait, then answer (to keep a request open)
    http<status>               answer with that HTTP status (http401, http429, http500 ...)
    leak                       answer with the credentials the harness gave it (must be scrubbed by the plugin)
    recall                     answer with what the player said earlier in the SAME conversation
    whoami                     answer with the player name found in the system prompt
    (anything else)            "pong: <message> (wire=<format>, model=<model>)"

After tool results it answers "Tool result received: ..." with the start of each result.

Standalone use (for debugging): python3 mock_ai_server.py --port 8123 --key sk-mock-example
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlsplit

PREFIXES = {"/oai": "openai-compatible", "/oair": "openai", "/anth": "anthropic", "/gem": "gemini"}
MAX_DELAY = 60.0


# --------------------------------------------------------------------------------------------- conversations

class Conv:
    """A request, whatever its wire format, reduced to the same shape.

    turns: list of dicts
        {"kind": "user", "text": str}
        {"kind": "assistant", "text": str, "calls": [{"id", "name", "args"}]}
        {"kind": "results", "results": [{"id", "name", "text", "error"}]}
    """

    def __init__(self, fmt: str, model: str, system: str, turns: list[dict], tools: list[str]) -> None:
        self.fmt, self.model, self.system, self.turns, self.tools = fmt, model, system, turns, tools

    def last_user_index(self) -> int:
        for i in range(len(self.turns) - 1, -1, -1):
            if self.turns[i]["kind"] == "user":
                return i
        return -1

    def user_texts(self) -> list[str]:
        return [t["text"] for t in self.turns if t["kind"] == "user"]


def text_of(content) -> str:
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        out = []
        for part in content:
            if isinstance(part, str):
                out.append(part)
            elif isinstance(part, dict) and isinstance(part.get("text"), str):
                out.append(part["text"])
        return "".join(out)
    return str(content)


def parse_args(raw) -> dict:
    if isinstance(raw, dict):
        return raw
    try:
        v = json.loads(raw or "{}")
        return v if isinstance(v, dict) else {}
    except ValueError:
        return {}


def add_results(turns: list[dict], result: dict) -> None:
    if turns and turns[-1]["kind"] == "results":
        turns[-1]["results"].append(result)
    else:
        turns.append({"kind": "results", "results": [result]})


def parse_openai_chat(body: dict) -> Conv:
    system, turns = "", []
    for m in body.get("messages") or []:
        role = m.get("role")
        if role == "system":
            system = text_of(m.get("content"))
        elif role == "user":
            turns.append({"kind": "user", "text": text_of(m.get("content"))})
        elif role == "assistant":
            calls = []
            for tc in m.get("tool_calls") or []:
                fn = tc.get("function") or {}
                calls.append({"id": tc.get("id"), "name": fn.get("name"), "args": parse_args(fn.get("arguments"))})
            turns.append({"kind": "assistant", "text": text_of(m.get("content")), "calls": calls})
        elif role == "tool":
            add_results(turns, {"id": m.get("tool_call_id"), "name": None, "text": text_of(m.get("content")),
                                "error": False})
    tools = [(t.get("function") or {}).get("name") for t in body.get("tools") or [] if t.get("type") == "function"]
    return Conv("openai-compatible", str(body.get("model")), system, turns, tools)


def parse_anthropic(body: dict) -> Conv:
    system = text_of(body.get("system"))
    turns = []
    for m in body.get("messages") or []:
        content = m.get("content")
        if m.get("role") == "user":
            if isinstance(content, str):
                turns.append({"kind": "user", "text": content})
                continue
            for block in content or []:
                if block.get("type") == "tool_result":
                    add_results(turns, {"id": block.get("tool_use_id"), "name": None,
                                        "text": text_of(block.get("content")),
                                        "error": bool(block.get("is_error"))})
                elif block.get("type") == "text":
                    turns.append({"kind": "user", "text": block.get("text", "")})
        else:
            text, calls = "", []
            for block in content if isinstance(content, list) else []:
                if block.get("type") == "text":
                    text += block.get("text", "")
                elif block.get("type") == "tool_use":
                    calls.append({"id": block.get("id"), "name": block.get("name"), "args": block.get("input") or {}})
            if isinstance(content, str):
                text = content
            turns.append({"kind": "assistant", "text": text, "calls": calls})
    tools = [t.get("name") for t in body.get("tools") or []]
    return Conv("anthropic", str(body.get("model")), system, turns, tools)


def parse_responses(body: dict) -> Conv:
    system = text_of(body.get("instructions"))
    turns = []
    for item in body.get("input") or []:
        kind = item.get("type")
        if kind in (None, "message") and item.get("role") in ("user", "assistant", "system", "developer"):
            if item["role"] == "user":
                turns.append({"kind": "user", "text": text_of(item.get("content"))})
            elif item["role"] == "assistant":
                turns.append({"kind": "assistant", "text": text_of(item.get("content")), "calls": []})
        elif kind == "function_call":
            call = {"id": item.get("call_id"), "name": item.get("name"), "args": parse_args(item.get("arguments"))}
            if turns and turns[-1]["kind"] == "assistant":
                turns[-1]["calls"].append(call)
            else:
                turns.append({"kind": "assistant", "text": "", "calls": [call]})
        elif kind == "function_call_output":
            add_results(turns, {"id": item.get("call_id"), "name": None, "text": text_of(item.get("output")),
                                "error": False})
    tools = [t.get("name") for t in body.get("tools") or [] if t.get("type") == "function"]
    return Conv("openai", str(body.get("model")), system, turns, tools)


def parse_gemini(body: dict, model: str) -> Conv:
    parts = ((body.get("systemInstruction") or {}).get("parts")) or []
    system = "".join(p.get("text", "") for p in parts)
    turns = []
    for c in body.get("contents") or []:
        ps = c.get("parts") or []
        if c.get("role") == "model":
            text, calls = "", []
            for p in ps:
                if "functionCall" in p:
                    fc = p["functionCall"]
                    calls.append({"id": fc.get("id"), "name": fc.get("name"), "args": fc.get("args") or {}})
                elif isinstance(p.get("text"), str):
                    text += p["text"]
            turns.append({"kind": "assistant", "text": text, "calls": calls})
        else:
            for p in ps:
                if "functionResponse" in p:
                    fr = p["functionResponse"]
                    resp = fr.get("response") or {}
                    error = "error" in resp
                    add_results(turns, {"id": fr.get("id"), "name": fr.get("name"),
                                        "text": text_of(resp.get("error" if error else "result")), "error": error})
                elif isinstance(p.get("text"), str):
                    turns.append({"kind": "user", "text": p["text"]})
    tools = [d.get("name") for t in body.get("tools") or [] for d in t.get("functionDeclarations") or []]
    return Conv("gemini", model, system, turns, tools)


# --------------------------------------------------------------------------------------------- the brain

class Decision:
    def __init__(self, text: str | None = None, calls: list[tuple[str, dict]] | None = None, status: int = 200,
                 delay: float = 0.0, label: str = "text") -> None:
        self.text, self.calls, self.status, self.delay, self.label = text, calls or [], status, delay, label


def flat(text: str, limit: int) -> str:
    return re.sub(r"\s+", " ", text or "").strip()[:limit]


def think(conv: Conv, leak: list[str]) -> Decision:
    if not conv.turns:
        return Decision(text="(empty conversation)")
    last = conv.turns[-1]
    wire = f"wire={conv.fmt}"
    if last["kind"] == "results":
        i = conv.last_user_index()
        prompt = conv.turns[i]["text"] if i >= 0 else ""
        rounds = sum(1 for t in conv.turns[i + 1:] if t["kind"] == "results")
        if re.search(r"\bchain\b", prompt, re.I) and rounds == 1:
            return Decision(calls=[("server_info", {})], label="tool_call")
        if re.search(r"\brunaway\b", prompt, re.I):
            return Decision(calls=[("server_info", {})], label="tool_call")
        shown = " | ".join(("ERROR " if r["error"] else "OK ") + flat(r["text"], 170) for r in last["results"])
        return Decision(text=f"Tool result received: {shown} ({wire})", label="text-after-tools")

    prompt = last["text"]
    low = prompt.lower()

    m = re.search(r"\bhttp(\d{3})\b", low)
    if m:
        return Decision(status=int(m.group(1)), label=f"http-{m.group(1)}")
    m = re.search(r"\bslow (\d+)", low)
    if m:
        secs = min(float(m.group(1)), MAX_DELAY)
        return Decision(text=f"Slow answer after {int(secs)} s ({wire})", delay=secs, label="slow")
    m = re.search(r"\bcalltool ([a-z_]+)(?:\s+(\{.*\}))?", prompt, re.I | re.S)
    if m:
        return Decision(calls=[(m.group(1), parse_args(m.group(2)))], label="tool_call")
    m = re.search(r"\bsettime (\S+)", low)
    if m:
        return Decision(calls=[("set_time", {"time": m.group(1)})], label="tool_call")
    m = re.search(r"\bweather (clear|rain|thunder)\b", low)
    if m:
        return Decision(calls=[("set_weather", {"weather": m.group(1)})], label="tool_call")
    m = re.search(r"\bsetblock (-?\d+) (-?\d+) (-?\d+) (\S+)", low)
    if m:
        x, y, z = (int(m.group(i)) for i in (1, 2, 3))
        return Decision(calls=[("set_block", {"x": x, "y": y, "z": z, "block": m.group(4)})], label="tool_call")
    m = re.search(r"\bgetblock (-?\d+) (-?\d+) (-?\d+)", low)
    if m:
        x, y, z = (int(m.group(i)) for i in (1, 2, 3))
        return Decision(calls=[("get_block", {"x": x, "y": y, "z": z})], label="tool_call")
    if re.search(r"\blistplayers\b", low):
        return Decision(calls=[("list_players", {})], label="tool_call")
    m = re.search(r"\brunconsole (.+)", prompt, re.I)
    if m:
        return Decision(calls=[("run_command", {"command": m.group(1).strip()})], label="tool_call")
    if re.search(r"\bchain\b", low):
        return Decision(calls=[("list_players", {})], label="tool_call")
    if re.search(r"\brunaway\b", low):
        return Decision(calls=[("server_info", {})], label="tool_call")
    if re.search(r"\bleak\b", low):
        return Decision(text="Here is what I know: " + " ".join(leak) + f" ({wire})", label="leak")
    if re.search(r"\brecall\b", low):
        earlier = conv.user_texts()[:-1]
        found = None
        for t in reversed(earlier):
            mm = re.search(r"\bremember (\w+) (\d+)", t, re.I)
            if mm:
                found = f"{mm.group(1)} {mm.group(2)}"
                break
        say = f"You told me: {found}" if found else "I have no earlier message from you"
        return Decision(text=f"{say} ({wire}; earlier messages seen: {len(earlier)})", label="recall")
    if re.search(r"\bwhoami\b", low):
        who = re.search(r'talking with the player "([^"]*)"', conv.system or "")
        return Decision(text=f"You are {who.group(1) if who else '?'} ({wire})", label="whoami")
    return Decision(text=f"pong: {flat(prompt, 80)} ({wire}, model={conv.model})", label="text")


# --------------------------------------------------------------------------------------------- encoding

def encode(fmt: str, model: str, d: Decision, n: int) -> dict:
    calls = [(f"call_{n}_{i}", name, args) for i, (name, args) in enumerate(d.calls)]
    if fmt == "openai-compatible":
        message: dict = {"role": "assistant", "content": d.text}
        if calls:
            message["tool_calls"] = [{"id": cid, "type": "function",
                                      "function": {"name": name, "arguments": json.dumps(args)}}
                                     for cid, name, args in calls]
        return {"id": f"chatcmpl-mock-{n}", "object": "chat.completion", "created": int(time.time()), "model": model,
                "choices": [{"index": 0, "message": message, "finish_reason": "tool_calls" if calls else "stop"}],
                "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}
    if fmt == "anthropic":
        content = []
        if d.text:
            content.append({"type": "text", "text": d.text})
        for cid, name, args in calls:
            content.append({"type": "tool_use", "id": f"toolu_{cid}", "name": name, "input": args})
        return {"id": f"msg_mock_{n}", "type": "message", "role": "assistant", "model": model, "content": content,
                "stop_reason": "tool_use" if calls else "end_turn", "stop_sequence": None,
                "usage": {"input_tokens": 1, "output_tokens": 1}}
    if fmt == "openai":
        output = []
        if d.text:
            output.append({"type": "message", "id": f"msg_{n}", "status": "completed", "role": "assistant",
                           "content": [{"type": "output_text", "text": d.text, "annotations": []}]})
        for cid, name, args in calls:
            output.append({"type": "function_call", "id": f"fc_{cid}", "call_id": cid, "name": name,
                           "arguments": json.dumps(args), "status": "completed"})
        return {"id": f"resp_mock_{n}", "object": "response", "status": "completed", "model": model,
                "output": output}
    if fmt == "gemini":
        parts: list[dict] = []
        if d.text:
            parts.append({"text": d.text})
        for _cid, name, args in calls:  # Gemini sends no call id on most models: leave it out, as it does
            parts.append({"functionCall": {"name": name, "args": args}})
        return {"candidates": [{"content": {"role": "model", "parts": parts}, "finishReason": "STOP", "index": 0}],
                "usageMetadata": {"promptTokenCount": 1, "candidatesTokenCount": 1, "totalTokenCount": 2}}
    raise ValueError(fmt)


# --------------------------------------------------------------------------------------------- the server

class MockAi:
    """The server. Start it, read `records` and `peak_in_flight`, stop it."""

    def __init__(self, api_key: str, port: int = 0, leak: list[str] | None = None, host: str = "127.0.0.1") -> None:
        self.api_key = api_key
        self.leak = list(leak or [])
        self.records: list[dict] = []
        self.peak_in_flight = 0
        self._in_flight = 0
        self._lock = threading.Lock()
        self._cv = threading.Condition(self._lock)
        self._n = 0
        self.httpd = ThreadingHTTPServer((host, port), _Handler)
        self.httpd.daemon_threads = True
        self.httpd.mock = self  # type: ignore[attr-defined]
        self.port = self.httpd.server_address[1]
        self._thread = threading.Thread(target=self.httpd.serve_forever, daemon=True, name="mock-ai")

    def start(self) -> "MockAi":
        self._thread.start()
        return self

    def stop(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()

    def base_url(self, fmt: str) -> str:
        prefix = next(p for p, f in PREFIXES.items() if f == fmt)
        return f"http://127.0.0.1:{self.port}{prefix}"

    # -- called by the handler
    def enter(self) -> int:
        with self._cv:
            self._n += 1
            self._in_flight += 1
            self.peak_in_flight = max(self.peak_in_flight, self._in_flight)
            return self._n

    def leave(self) -> None:
        with self._cv:
            self._in_flight -= 1
            self._cv.notify_all()

    def record(self, rec: dict) -> None:
        with self._cv:
            self.records.append(rec)
            self._cv.notify_all()

    # -- used by the test
    def mark(self) -> int:
        with self._cv:
            return len(self.records)

    def since(self, mark: int) -> list[dict]:
        with self._cv:
            return list(self.records[mark:])

    def wait_records(self, mark: int, count: int, timeout: float, pred=None) -> list[dict]:
        """Waits until `count` records (matching `pred`) exist after `mark`; returns what there is at the end."""
        end = time.monotonic() + timeout
        with self._cv:
            while True:
                rows = [r for r in self.records[mark:] if pred is None or pred(r)]
                if len(rows) >= count or time.monotonic() >= end:
                    return rows
                self._cv.wait(0.2)

    def in_flight(self) -> int:
        with self._cv:
            return self._in_flight


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "MockAi/1.0"

    def log_message(self, fmt, *args) -> None:  # keep the console clean
        pass

    @property
    def mock(self) -> MockAi:
        return self.server.mock  # type: ignore[attr-defined]

    # -- plumbing
    def _send(self, status: int, payload: object, extra: dict[str, str] | None = None) -> None:
        data = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        try:
            self.wfile.write(data)
        except OSError:
            pass  # the plugin gave up waiting (a timeout or a cancelled request): nothing to tell anyone

    def _route(self) -> tuple[str | None, str]:
        path = unquote(urlsplit(self.path).path)
        for prefix, fmt in PREFIXES.items():
            if path == prefix or path.startswith(prefix + "/"):
                return fmt, path[len(prefix):]
        return None, path

    def _key_ok(self, fmt: str) -> bool:
        key = self.mock.api_key
        if fmt in ("openai-compatible", "openai"):
            return self.headers.get("Authorization", "") == f"Bearer {key}"
        if fmt == "anthropic":
            return self.headers.get("x-api-key", "") == key and bool(self.headers.get("anthropic-version"))
        return self.headers.get("x-goog-api-key", "") == key

    # -- GET: model lists
    def do_GET(self) -> None:  # noqa: N802
        fmt, rest = self._route()
        if self.path == "/_health":
            return self._send(200, {"ok": True})
        if fmt is None:
            return self._send(404, {"error": {"message": "unknown path"}})
        auth = self._key_ok(fmt)
        self.mock.record({"fmt": fmt, "method": "GET", "path": rest, "auth_ok": auth, "kind": "models",
                          "t": time.monotonic()})
        if not auth:
            return self._send(401, {"error": {"message": "invalid api key"}})
        if fmt in ("openai-compatible", "openai"):
            return self._send(200, {"object": "list", "data": [{"id": "mock-model", "object": "model"}]})
        if fmt == "anthropic":
            return self._send(200, {"data": [{"id": "mock-claude", "type": "model"}], "has_more": False,
                                    "first_id": "mock-claude", "last_id": "mock-claude"})
        return self._send(200, {"models": [{"name": "models/mock-gemini", "baseModelId": "mock-gemini"}]})

    # -- POST: a chat turn
    def do_POST(self) -> None:  # noqa: N802
        fmt, rest = self._route()
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        if fmt is None:
            return self._send(404, {"error": {"message": "unknown path"}})
        n = self.mock.enter()
        try:
            self._chat(fmt, rest, raw, n)
        finally:
            self.mock.leave()

    def _chat(self, fmt: str, rest: str, raw: bytes, n: int) -> None:
        auth = self._key_ok(fmt)
        rec: dict = {"n": n, "fmt": fmt, "method": "POST", "path": rest, "auth_ok": auth, "t": time.monotonic(),
                     "kind": "chat", "content_type": self.headers.get("Content-Type", ""),
                     "anthropic_version": self.headers.get("anthropic-version"), "raw_bytes": len(raw)}
        if not auth:
            rec["status"] = 401
            self.mock.record(rec)
            return self._send(401, {"error": {"message": "invalid api key"}})
        try:
            body = json.loads(raw.decode("utf-8"))
            if not isinstance(body, dict):
                raise ValueError("body is not an object")
            if fmt == "openai-compatible" and rest == "/chat/completions":
                conv = parse_openai_chat(body)
            elif fmt == "openai" and rest == "/responses":
                conv = parse_responses(body)
            elif fmt == "anthropic" and rest == "/v1/messages":
                conv = parse_anthropic(body)
            elif fmt == "gemini" and re.fullmatch(r"/models/[^/:]+:generateContent", rest):
                conv = parse_gemini(body, rest[len("/models/"):-len(":generateContent")])
            else:
                rec["status"] = 404
                self.mock.record(rec)
                return self._send(404, {"error": {"message": f"no such endpoint: {rest}"}})
        except (ValueError, KeyError, AttributeError, TypeError) as exc:
            rec["status"] = 400
            rec["error"] = f"{type(exc).__name__}: {exc}"
            self.mock.record(rec)
            return self._send(400, {"error": {"message": "malformed request"}})

        rec.update({"model": conv.model, "system": conv.system, "tools": conv.tools, "turns": conv.turns,
                    "body_text": raw.decode("utf-8", "replace")})
        d = think(conv, self.mock.leak)
        rec["decision"] = d.label
        rec["status"] = d.status
        rec["answer_text"] = d.text
        rec["answer_calls"] = [{"name": name, "args": args} for name, args in d.calls]
        self.mock.record(rec)
        if d.delay:
            time.sleep(d.delay)
        if d.status != 200:
            extra = {"Retry-After": "7"} if d.status == 429 else None
            return self._send(d.status, {"error": {"message": f"mock error {d.status}"}}, extra)
        return self._send(200, encode(fmt, conv.model, d, n))


# --------------------------------------------------------------------------------------------- standalone

def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", type=int, default=0)
    ap.add_argument("--key", required=True, help="the API key the mock accepts (any dummy string)")
    args = ap.parse_args()
    mock = MockAi(args.key, args.port).start()
    for prefix, fmt in PREFIXES.items():
        print(f"{fmt:18} base-url http://127.0.0.1:{mock.port}{prefix}", flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        mock.stop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
