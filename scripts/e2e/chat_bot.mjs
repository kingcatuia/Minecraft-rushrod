#!/usr/bin/env node
/*
 * Drives Minecraft player bots (mineflayer) for scripts/e2e/e2e_paper_ai_chat.py.
 *
 * It is a thin remote control: commands come in as JSON lines on stdin, everything a bot sees leaves as JSON lines on
 * stdout (one object per line, always with "t" = epoch milliseconds, and "bot" = the bot's name when it concerns one).
 * It knows nothing about the plugin; all judgement is in the Python script.
 *
 *   in :  {"cmd":"join","name":"Alice","host":"127.0.0.1","port":25565,"version":"1.21.11"}
 *         {"cmd":"chat","name":"Alice","text":"@ai hello"}          (a text starting with "/" is sent as a command)
 *         {"cmd":"quit","name":"Alice"}
 *         {"cmd":"state","name":"Alice","id":"any-string"}          (asks what the CLIENT of that bot sees)
 *         {"cmd":"exit"}
 *   out:  {"ev":"hello","mineflayer":"4.37.1","node":"v22..."}
 *         {"ev":"login"|"spawn"|"kicked"|"end"|"error"|"sent"|"msg"|"state"|"fatal", ...}
 *         msg: {"ev":"msg","bot":"Alice","text":"[AI] pong","pos":"system"|"chat"|"game_info"}
 *         state: {"ev":"state","bot":"Alice","id":"...","pos":{x,y,z},"gameMode":"creative",
 *                 "rainLevel":0,"thunderLevel":0,"health":20,"food":20,"items":[{"name":"bread","count":3}]}
 *                (rainLevel / thunderLevel are the 0..1 fade levels the game draws the weather from; mineflayer's
 *                 `isRaining` flag is left out on purpose: it came out inverted against Paper 1.21.11.)
 *
 * Environment: MINEFLAYER_DIR = the folder of the installed `mineflayer` package (…/node_modules/mineflayer),
 *              BOT_DEBUG=1 also reports raw chat packets (names only plus a short, truncated body).
 *
 * Bots join in offline mode (the test server runs with online-mode=false): no Microsoft account is involved.
 */
import path from "node:path";
import readline from "node:readline";
import { createRequire } from "node:module";

const emit = (o) => process.stdout.write(JSON.stringify({ t: Date.now(), ...o }) + "\n");

const dir = process.env.MINEFLAYER_DIR;
if (!dir) {
  emit({ ev: "fatal", error: "MINEFLAYER_DIR is not set" });
  process.exit(2);
}
const requireFrom = createRequire(path.join(path.resolve(dir), "package.json"));
const mineflayer = requireFrom("./index.js");
const pkg = requireFrom("./package.json");
const DEBUG = process.env.BOT_DEBUG === "1";

const bots = new Map();

function join({ name, host, port, version }) {
  if (bots.has(name)) {
    emit({ bot: name, ev: "error", error: "a bot with this name is already joined" });
    return;
  }
  let bot;
  try {
    bot = mineflayer.createBot({
      host, port, username: name, auth: "offline", version,
      viewDistance: "tiny", checkTimeoutInterval: 120000, hideErrors: false,
    });
  } catch (e) {
    emit({ bot: name, ev: "error", error: String(e && e.message ? e.message : e) });
    return;
  }
  bots.set(name, bot);
  bot.once("login", () => emit({ bot: name, ev: "login" }));
  bot.once("spawn", () => {
    const p = bot.entity && bot.entity.position;
    emit({ bot: name, ev: "spawn", pos: p ? { x: p.x, y: p.y, z: p.z } : null, version: bot.version });
  });
  // messagestr: the plain text of every chat line (position "chat" = a player's message, "system" = a message the
  // server or a plugin sent to this player, "game_info" = the action bar).
  bot.on("messagestr", (text, position) => emit({ bot: name, ev: "msg", text, pos: position }));
  // The reason is a chat component: a JSON string in older protocols, an object in newer ones.
  bot.on("kicked", (reason) => emit({
    bot: name, ev: "kicked",
    reason: (typeof reason === "string" ? reason : JSON.stringify(reason)).slice(0, 500),
  }));
  bot.on("error", (err) => emit({ bot: name, ev: "error", error: String(err && err.message ? err.message : err) }));
  bot.on("end", (reason) => {
    bots.delete(name);
    emit({ bot: name, ev: "end", reason: String(reason) });
  });
  if (DEBUG && bot._client) {
    bot._client.on("packet", (data, meta) => {
      if (meta && /chat/i.test(meta.name)) {
        emit({ bot: name, ev: "rawpacket", name: meta.name, body: JSON.stringify(data).slice(0, 300) });
      }
    });
  }
}

function handle(cmd) {
  switch (cmd.cmd) {
    case "join":
      join(cmd);
      break;
    case "chat": {
      const bot = bots.get(cmd.name);
      if (!bot) {
        emit({ bot: cmd.name, ev: "error", error: "chat: no such bot" });
        break;
      }
      try {
        bot.chat(String(cmd.text));
        emit({ bot: cmd.name, ev: "sent", text: String(cmd.text) });
      } catch (e) {
        emit({ bot: cmd.name, ev: "error", error: "chat failed: " + String(e && e.message ? e.message : e) });
      }
      break;
    }
    case "quit": {
      const bot = bots.get(cmd.name);
      if (bot) bot.quit();
      else emit({ bot: cmd.name, ev: "error", error: "quit: no such bot" });
      break;
    }
    case "state": {
      const bot = bots.get(cmd.name);
      if (!bot) {
        emit({ bot: cmd.name, ev: "error", error: "state: no such bot" });
        break;
      }
      const p = bot.entity && bot.entity.position;
      let items = [];
      try {
        items = bot.inventory ? bot.inventory.items().map((i) => ({ name: i.name, count: i.count })) : [];
      } catch { /* the inventory is not ready yet */ }
      emit({
        bot: cmd.name, ev: "state", id: cmd.id === undefined ? null : cmd.id,
        pos: p ? { x: p.x, y: p.y, z: p.z } : null,
        gameMode: bot.game ? bot.game.gameMode : null,
        rainLevel: bot.rainState, thunderLevel: bot.thunderState,
        health: bot.health, food: bot.food, items,
      });
      break;
    }
    case "exit":
      shutdown();
      break;
    default:
      emit({ ev: "error", error: "unknown command: " + JSON.stringify(cmd).slice(0, 100) });
  }
}

function shutdown() {
  for (const bot of bots.values()) {
    try { bot.quit(); } catch { /* already gone */ }
  }
  setTimeout(() => process.exit(0), 600);
}

process.on("uncaughtException", (e) => emit({ ev: "fatal", error: String(e && e.stack ? e.stack : e).slice(0, 800) }));
process.on("unhandledRejection", (e) => emit({ ev: "fatal", error: "unhandled rejection: " + String(e).slice(0, 400) }));

emit({ ev: "hello", mineflayer: pkg.version, node: process.version });
const rl = readline.createInterface({ input: process.stdin });
rl.on("line", (line) => {
  if (!line.trim()) return;
  let cmd;
  try {
    cmd = JSON.parse(line);
  } catch {
    emit({ ev: "error", error: "not JSON: " + line.slice(0, 100) });
    return;
  }
  handle(cmd);
});
rl.on("close", shutdown);
