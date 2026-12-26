# Universal Minecraft MCP Connector (UMCP)

A Java plugin for **Paper** that connects AI platforms to a Minecraft server through the **Model Context Protocol (MCP)**,
using an **Endpoint URL + Access Token** that the admin can view, rotate and revoke in game. Players can also type
`@ai <question>` in chat to talk to an AI that can act on the server through the same tools.

Author: **King Cat Uia** (UIA CAT community). The full documentation is written in Vietnamese (see [README.md](README.md)
and [docs/](docs/)); this file is a short English summary.

## Status — read this first

This project is **not finished**. It has been built and **run on a real Paper 1.21.11 server in CI**: all 16 mandatory
tests passed (most recently on 24 Dec 2026), and **11 of the 12 in-game AI Chat tests passed on 22 and 23 Dec 2026** (scripted Minecraft clients and
a stand-in AI provider). **One mandatory test has not run: no. 5, "a real AI answers"**, because it needs your own API key.
The honest state:

| Item | State |
|---|---|
| Java source (MCP gateway, authentication, `/umcp regenerate`, AI Chat, Minecraft tools, `/umcp` commands) | Written |
| Core module `umcp-core` (plain Java, no Minecraft dependency) | Compiles without warnings; 196 unit tests plus end-to-end tests using the official MCP SDKs (Python 76/76, TypeScript 47/47) pass, including on GitHub Actions with Maven, but against a **simulated** server. Numbers: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) |
| Paper module: pure logic (command permissions, config, game-thread executor, ...) | 132 unit tests (green with Maven on GitHub Actions) and mutation tests |
| Paper module: classes that call Bukkit/Paper directly | Compiles against the real `paper-api` 1.21.11 and **has run on Paper 1.21.11** for the code paths the 16 tests and the 11 AI Chat tests exercise (including the `@ai` chat listener, Bukkit permissions, `/umcp` typed by a player, and all 19 Minecraft tools: the 18 AI Chat may use through `@ai`, and `run_command` through the external MCP gateway). **Not run yet:** real players' permissions through LuckPerms |
| `UniversalMinecraftMCP.jar` | **Built on GitHub Actions** (Artifacts of the `build` run, about 418 KB) and **loaded into Paper 1.21.11 build 133** in CI. How to get or build it: [docs/build-va-ci.md](docs/build-va-ci.md) |
| The 16 mandatory real-server tests | **16/16 passed** (154 checks, plus 6 extra checks with the server paused; 0 failures) on Paper 1.21.11 build 133, automatically on GitHub Actions, most recently on 26 Dec 2026 (including the real execution of `run_command` and the immediate refusal of forbidden commands). Limits: no real player joined, offline mode, flat world; through the external gateway only the `read` group, `set_time` and `run_command` have been executed successfully (both writes through approval), while `set_block`, `fill_blocks` and `give_item` were only tried there for their refusals; no TLS or reverse proxy. Details: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) (Vietnamese) |
| The 12 AI Chat tests | **11/12 passed** (172 checks, 0 failures) on Paper 1.21.11 build 133, automatically on GitHub Actions, most recently on 26 Dec 2026: Minecraft clients driven by a script (mineflayer) type `@ai` and `/umcp` commands themselves, and the AI provider is a **stand-in HTTP server**. **Test 5 (a real AI answers) has not run.** Details and limits: [docs/bao-cao-kiem-thu.md](docs/bao-cao-kiem-thu.md) (Vietnamese) |
| Compatibility with ChatGPT / Claude / Gemini | **Not claimed.** The connection guides follow the official documentation and were not tried against the real products |
| AI Chat calls to OpenAI / Anthropic / Gemini | **Never called a real service**; tested against a mock HTTP server only, on a real Paper server as well |
| Tested Paper version | Only **Paper 1.21.11 build 133** (Java 21). It also compiles against the 26.4.1 API (an alpha build) but has not been loaded on a 26.x server |

Do not treat this as a finished release until those "not yet" items are done.

## What it does

- **MCP gateway:** embedded HTTP server speaking MCP (`initialize`, `tools/list`, `tools/call`) over Streamable HTTP, plus
  legacy SSE for older clients. Several clients can connect at once.
- **Admin-managed endpoint and token:** generated with a cryptographically secure RNG, stored only as a salted SHA-256 hash.
  `/umcp regenerate` creates new credentials and invalidates the old ones immediately, including sessions that were already
  authenticated. `/umcp revoke` withdraws them without creating new ones.
- **19 real Minecraft tools** in permission groups; only the read-only group is enabled by default.
- **In-game AI Chat** (`@ai ...`): the AI calls tools and they run at once, with no admin approval step. What it may do is
  decided by the server configuration and permissions (`umcp.chat.tools.<group>`); the AI is never given more than that.
  External MCP clients keep the separate approval flow for high-impact tools.
- **Network work never runs on the server thread;** Minecraft operations are handed to the main thread with time limits.

## Install (once you have a JAR)

1. Get it from the GitHub Actions run (artifact `UniversalMinecraftMCP-jar`) or build it locally with `mvn -B -ntp package`
   (Maven 3.9+, JDK 21). The result is `umcp-paper/target/UniversalMinecraftMCP.jar`.
2. Copy it into the server's `plugins/` folder and start Paper. The plugin writes `plugins/UniversalMinecraftMCP/config.yml`
   and creates the first credentials.
3. As an OP, run `/umcp export` and read the private, self-deleting `connection-info.txt` (the token cannot be shown again
   later), or `/umcp credentials` in game. Run `/umcp test` for the automatic self-check.
4. Cloud AI platforms need a public HTTPS address: put a reverse proxy or tunnel in front
   ([docs/https-reverse-proxy.md](docs/https-reverse-proxy.md), in Vietnamese). By default the plugin listens on
   `127.0.0.1` only.

## Security highlights

- The token is `umcp_` + 256 random bits; only a salted hash is stored. It is never written to the console or to logs and
  never sent to third parties.
- Admin commands require `umcp.admin*` permissions. The console shows the endpoint masked and never prints the token.
- Per-IP rate limiting, lockout after repeated wrong credentials, `Origin` checks, request size limits.
- `run_command` (group `console`) is off by default, can never be used from AI Chat, and always refuses dangerous commands
  (`op`, `stop`, `execute`, `return`, ...) and, outside chat commands, any command naming a forbidden block or item such
  as a command block.
- A call that can never be allowed (a forbidden command, block or item, or a value over a limit) is refused at once; it
  never waits for an admin's approval.
- `audit.log` records important events with secrets filtered out.

## Real-server test

`scripts/e2e/e2e_paper_server.py` downloads Paper, loads the JAR and runs the real-server checks (S01–S16). It needs you to
accept the **Minecraft EULA** explicitly (`--accept-eula`, or the `accept_eula` box in the manual GitHub Actions run). It
has passed on Paper 1.21.11 build 133 every time since 21 Dec 2026; the latest run, on 26 Dec 2026, passed 160
checks (154 for the 16 tests and 6 extra ones with the server paused) with 0 failures.

`scripts/e2e/e2e_paper_ai_chat.py` does the same for the in-game AI Chat (tests T01–T12): scripted Minecraft clients
(mineflayer) join a real Paper server and type `@ai ...`, while a stand-in HTTP server plays the AI provider in the four wire
formats the plugin supports. 172 checks passed on 26 Dec 2026; test T05 ("a real AI answers") is reported as *not tested*.
In GitHub Actions: *Run workflow*, tick `run_chat_test` and `accept_eula`.

## License

UMCP Free Redistribution License (UMCP-FRL) v1.0, the author's own license (not an OSI-approved open-source license).
See [LICENSE](LICENSE) for the terms.
