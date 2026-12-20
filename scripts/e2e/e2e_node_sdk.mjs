#!/usr/bin/env node
/*
 * End-to-end check of the Universal Minecraft MCP Connector gateway with the OFFICIAL MCP TypeScript SDK
 * (npm package @modelcontextprotocol/sdk) as the client - a second, independent client implementation next to
 * e2e_python_sdk.py.
 *
 * Scope, stated plainly:
 *   - It speaks real HTTP to the real gateway running in a separate process (HarnessMain). The tools are the
 *     test_* tools and the "main thread" is a stand-in thread. It is NOT a Minecraft/Paper test.
 *   - It says nothing about ChatGPT, Claude, Gemini or any other AI platform.
 *   - SDK 1.x speaks the legacy protocol era (2024-11-05 .. 2025-11-25) only; the stateless 2026-07-28 era is
 *     covered by the Python SDK script.
 *
 * Usage: node e2e_node_sdk.mjs --classpath <main-classes>:<test-classes> [--report result.json]
 *        MCP_TS_SDK_DIR=<dir of @modelcontextprotocol/sdk> overrides ./node_modules/@modelcontextprotocol/sdk
 */
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL, fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

process.env.NO_PROXY = process.env.no_proxy = '127.0.0.1,localhost'; // loopback only

const here = dirname(fileURLToPath(import.meta.url));
const sdkDir = process.env.MCP_TS_SDK_DIR || join(here, 'node_modules', '@modelcontextprotocol', 'sdk');
const load = (rel) => import(pathToFileURL(join(sdkDir, 'dist', 'esm', rel)).href);
const { Client } = await load('client/index.js');
const { StreamableHTTPClientTransport } = await load('client/streamableHttp.js');
const { SSEClientTransport } = await load('client/sse.js');
const sdkVersion = JSON.parse(readFileSync(join(sdkDir, 'package.json'), 'utf8')).version;

const args = process.argv.slice(2);
const opt = (name) => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const classpath = opt('--classpath');
const reportPath = opt('--report');
if (!classpath) { console.error('--classpath is required'); process.exit(2); }

const results = [];
function record(name, ok, detail = '') {
  results.push({ check: name, ok: !!ok, detail });
  console.log(`[${ok ? 'PASS' : 'FAIL'}] ${name}${detail ? '  -- ' + detail : ''}`);
  return !!ok;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const describe = (e) => `${e?.constructor?.name ?? 'Error'}: ${String(e?.message ?? e).slice(0, 160)}`;

// ------------------------------------------------------------------ Java harness control
class Harness {
  constructor(extra = []) { this.extra = extra; this.log = []; this.port = 0; this.token = null; this.endpoint = null; }
  async start() {
    this.proc = spawn('java', ['-cp', classpath, 'vn.uiacat.umcp.core.HarnessMain', ...this.extra],
      { stdio: ['pipe', 'pipe', 'ignore'] });
    createInterface({ input: this.proc.stdout }).on('line', (line) => {
      try { this.log.push(JSON.parse(line)); } catch { /* not ours */ }
    });
    const ready = await this.take('ready', 60000);
    this.port = ready.port; this.token = ready.token; this.endpoint = ready.endpoint;
  }
  async take(name, timeout = 15000) {
    const end = Date.now() + timeout;
    for (;;) {
      const ev = this.log.find((e) => (e.event === name || e.event === 'error') && !e.used);
      if (ev) {
        ev.used = true;
        if (ev.event === 'error') throw new Error(`harness error: ${ev.message}`);
        return ev;
      }
      if (Date.now() > end) throw new Error(`no '${name}' event within ${timeout} ms`);
      await sleep(20);
    }
  }
  async ask(command, expect, timeout = 20000) { this.proc.stdin.write(command + '\n'); return this.take(expect, timeout); }
  async regenerate(scope = 'all') {
    const ev = await this.ask(`regenerate ${scope}`, 'regenerated');
    if (ev.token) this.token = ev.token;
    if (ev.endpoint) this.endpoint = ev.endpoint;
    return ev;
  }
  metrics() { return this.ask('metrics', 'metrics'); }
  async restart() { const ev = await this.ask('restart', 'restarted', 40000); this.endpoint = ev.endpoint; }
  url(endpoint) { const e = endpoint === undefined ? this.endpoint : endpoint; return `http://127.0.0.1:${this.port}/mcp${e ? '/' + e : ''}`; }
  async stop() {
    try { this.proc.stdin.write('quit\n'); await Promise.race([new Promise((r) => this.proc.once('exit', r)), sleep(15000)]); }
    finally { this.proc.kill(); }
  }
}

// ------------------------------------------------------------------ client helpers
const headersFor = (token) => (token ? { Authorization: `Bearer ${token}` } : {});

async function connect(kind, url, token) {
  const client = new Client({ name: 'umcp-e2e-typescript-sdk', version: '1' }, { capabilities: {} });
  const requestInit = { headers: headersFor(token) };
  const transport = kind === 'sse'
    ? new SSEClientTransport(new URL(url + '/sse'), { requestInit })
    : new StreamableHTTPClientTransport(new URL(url), { requestInit });
  await client.connect(transport);
  return { client, transport };
}
async function closeQuietly(c) { try { await Promise.race([c.client.close(), sleep(5000)]); } catch { /* already dead */ } }
const withTimeout = (p, ms, what = 'operation') =>
  Promise.race([p, sleep(ms).then(() => { throw new Error(`timeout: ${what} did not finish in ${ms} ms`); })]);
const textOf = (r) => (r.content || []).map((b) => b.text || '').join('\n');
const dataOf = (r) => { try { return JSON.parse(textOf(r)); } catch { return {}; } };

/** Expects the promise to be rejected. A timeout does not count as a rejection. */
async function mustFail(promise, ms = 20000) {
  try { await withTimeout(promise, ms); } catch (e) {
    if (String(e.message).startsWith('timeout:')) return [false, describe(e)];
    return [true, describe(e)];
  }
  return [false, 'it succeeded'];
}
async function tryConnect(kind, url, token) {
  let c;
  try {
    c = await withTimeout(connect(kind, url, token), 20000, 'connect');
    const r = await withTimeout(c.client.callTool({ name: 'test_echo', arguments: { text: 'probe' } }), 15000, 'call');
    return [!r.isError, 'connected and called a tool'];
  } catch (e) { return [false, describe(e)]; } finally { if (c) await closeQuietly(c); }
}
async function rawPostStatus(url, token) {
  const r = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream', ...headersFor(token) },
    body: JSON.stringify({ jsonrpc: '2.0', id: 99, method: 'tools/list' }),
  });
  await r.arrayBuffer();
  return r.status;
}

// ------------------------------------------------------------------ scenarios
async function basics(h) {
  for (const [kind, label] of [['http', 'Streamable HTTP'], ['sse', 'legacy SSE']]) {
    const s = `TS SDK ${label}`;
    const c = await connect(kind, h.url(), h.token);
    try {
      const v = c.client.getServerVersion();
      record(`${s}: initialize handshake`, v?.name === 'universal-minecraft-mcp', `server=${v?.name} ${v?.version}`);
      const tools = (await c.client.listTools()).tools.map((t) => t.name).sort();
      record(`${s}: tools/list returns the registered tools`,
        ['test_block_main', 'test_echo', 'test_slow', 'test_thread', 'test_write'].every((n) => tools.includes(n)), tools.join(', '));
      const echo = await c.client.callTool({ name: 'test_echo', arguments: { text: 'xin chào Mèo 🐱' } });
      record(`${s}: tools/call returns the real result`, !echo.isError && dataOf(echo).echo === 'xin chào Mèo 🐱', textOf(echo).slice(0, 100));
      const thr = dataOf(await c.client.callTool({ name: 'test_thread', arguments: {} }));
      record(`${s}: game-side work runs on the game thread, not the HTTP thread`,
        thr.gameSide === 'fake-main-thread' && thr.callerIsGameThread === false, JSON.stringify(thr));
      const [bad, why] = await mustFail(c.client.callTool({ name: 'test_slow', arguments: { ms: 10 } }));
      let refused = bad, detail = why;
      if (!bad) { const r = await c.client.callTool({ name: 'test_slow', arguments: { ms: 10 } }); refused = !!r.isError; detail = textOf(r).slice(0, 100); }
      record(`${s}: arguments are validated against the schema`, refused, detail);
      const write = await c.client.callTool({ name: 'test_write', arguments: { value: 'x' } });
      const m = /Approval id: ([A-Z0-9]{6})/.exec(textOf(write));
      record(`${s}: a high-impact tool is NOT executed without approval`, !!write.isError && /NOT EXECUTED/.test(textOf(write)) && !!m, textOf(write).slice(0, 80).replace(/\n/g, ' '));
      if (m) {
        const ev = await h.take('confirmation', 10000);
        record(`${s}: the admin is notified out of band`, ev.id === m[1], `id=${ev.id}`);
        await h.ask(`approve ${m[1]}`, 'approved');
        const done = await c.client.callTool({ name: 'test_write', arguments: { value: 'x', confirmation_id: m[1] } });
        record(`${s}: after approval the same call executes`, !done.isError && textOf(done) === 'done:x', textOf(done));
      }
    } finally { await closeQuietly(c); }
  }
}

async function authentication(h) {
  const s = 'TS SDK authentication';
  const before = (await h.metrics()).authFailures;
  let [ok, why] = await tryConnect('http', h.url(), 'umcp_' + 'A'.repeat(43));
  const after = (await h.metrics()).authFailures;
  record(`${s}: a wrong token cannot connect`, !ok, why);
  record(`${s}: the server counted it as an auth failure`, after > before, `authFailures ${before} -> ${after}`);
  [ok, why] = await tryConnect('http', h.url(), null);
  record(`${s}: no token cannot connect`, !ok, why);
  [ok, why] = await tryConnect('sse', h.url(), 'umcp_' + 'B'.repeat(43));
  record(`${s}: a wrong token cannot open an SSE stream`, !ok, why);
  [ok, why] = await tryConnect('http', h.url('A'.repeat(24)), h.token);
  record(`${s}: a wrong endpoint id cannot connect even with the right token`, !ok, why);
  [ok, why] = await tryConnect('http', h.url(), h.token);
  record(`${s}: the right token connects`, ok, why);
}

async function concurrency(h) {
  const s = 'TS SDK multiple clients';
  const n = 6;
  const started = Date.now();
  const outcomes = await Promise.all(Array.from({ length: n }, async (_, i) => {
    let c;
    try {
      c = await connect(i % 2 ? 'sse' : 'http', h.url(), h.token);
      for (let k = 0; k < 3; k++) {
        const text = `ts-client-${i}-call-${k}`;
        const r = await c.client.callTool({ name: 'test_slow', arguments: { ms: 250, text } });
        if (r.isError || dataOf(r).echo !== text) return `client ${i}: wrong result ${textOf(r).slice(0, 60)}`;
      }
      return null;
    } catch (e) { return `client ${i}: ${describe(e)}`; } finally { if (c) await closeQuietly(c); }
  }));
  const elapsed = (Date.now() - started) / 1000;
  const failures = outcomes.filter(Boolean);
  record(`${s}: ${n} clients at once all get their own correct results`, failures.length === 0, failures.join('; ') || `${n} clients x 3 calls`);
  record(`${s}: the calls ran in parallel`, elapsed < n * 3 * 0.25 * 0.6, `${elapsed.toFixed(1)}s vs ${(n * 3 * 0.25).toFixed(1)}s serialised`);
}

async function regenerate(h, scope) {
  const s = `TS SDK regenerate ${scope}`;
  const oldToken = h.token, oldEndpoint = h.endpoint, oldUrl = h.url();
  const clients = [['Streamable HTTP', await connect('http', oldUrl, oldToken)], ['SSE', await connect('sse', oldUrl, oldToken)]];
  try {
    for (const [label, c] of clients) {
      const r = await c.client.callTool({ name: 'test_echo', arguments: { text: 'before' } });
      record(`${s}: ${label} session works before`, !r.isError, textOf(r).slice(0, 60));
    }
    const cutBefore = (await h.metrics()).sessionsCut;
    await h.regenerate(scope);
    const m = await h.metrics();
    record(`${s}: credentials changed as asked`, h.token !== oldToken && (scope === 'token' ? h.endpoint === oldEndpoint : h.endpoint !== oldEndpoint),
      scope === 'token' ? 'token changed, url kept' : 'token and url changed');
    record(`${s}: the server cut the open sessions`, m.sessionsCut > cutBefore && m.sessions === 0, `sessionsCut ${cutBefore} -> ${m.sessionsCut}, open now ${m.sessions}`);
    for (const [label, c] of clients) {
      const [rej, why] = await mustFail(c.client.callTool({ name: 'test_echo', arguments: { text: 'after' } }), 25000);
      record(`${s}: the already-authenticated ${label} client is cut`, rej, why);
    }
    record(`${s}: old token -> 401 on the current url`, (await rawPostStatus(h.url(), oldToken)) === 401);
    let [ok, why] = await tryConnect('http', oldUrl, oldToken);
    record(`${s}: old credentials cannot reconnect (Streamable HTTP)`, !ok, why);
    [ok, why] = await tryConnect('sse', oldUrl, oldToken);
    record(`${s}: old credentials cannot reconnect (SSE)`, !ok, why);
    [ok, why] = await tryConnect('http', h.url(), h.token);
    record(`${s}: the AI reconnects with the NEW credentials`, ok, why);
  } finally { for (const [, c] of clients) await closeQuietly(c); }
}

async function restartPersistence(h) {
  const s = 'TS SDK restart';
  const token = h.token;
  await h.restart();
  let [ok, why] = await tryConnect('http', h.url(), token);
  record(`${s}: credentials persisted across a connector restart`, ok, why);
  await h.ask('revoke token', 'revoked');
  [ok, why] = await tryConnect('http', h.url(), token);
  record(`${s}: a revoked token is rejected`, !ok, why);
  await h.restart();
  [ok, why] = await tryConnect('http', h.url(), token);
  record(`${s}: a revoked token stays revoked after a restart`, !ok, why);
}

// ------------------------------------------------------------------ main
console.log(`official MCP TypeScript SDK ${sdkVersion}, Node ${process.versions.node}`);
const h = new Harness();
await h.start();
console.log(`connector under test on 127.0.0.1:${h.port} (token and endpoint id not printed)`);
try {
  for (const scenario of [() => basics(h), () => authentication(h), () => concurrency(h),
    () => regenerate(h, 'all'), () => regenerate(h, 'token'), () => restartPersistence(h)]) {
    try { await withTimeout(scenario(), 240000, 'scenario'); } catch (e) { record(`scenario ran to completion (${scenario})`, false, describe(e)); }
  }
} finally { await h.stop(); }

const failed = results.filter((r) => !r.ok);
console.log(`\n${results.length - failed.length} passed, ${failed.length} failed, ${results.length} checks`);
if (reportPath) {
  writeFileSync(reportPath, JSON.stringify({
    sdk: { '@modelcontextprotocol/sdk': sdkVersion, node: process.versions.node },
    scope: 'official TypeScript MCP SDK (legacy protocol era) against the real gateway with test_* tools and a stand-in main thread; NOT a Paper server test; no AI platform was involved',
    passed: results.length - failed.length, failed: failed.length, checks: results,
  }, null, 2));
}
process.exit(failed.length ? 1 : 0);
