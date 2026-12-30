// Regression check for agent workbench load time:
//   - opening #agent and the 五智能体闭环 tab must not auto-run the (LLM-capable) closed loop
//   - clicking "运行五智能体闭环" without LLM enhancement must render in under a second or two
//   - the LLM enrichment toggle exists and is opt-in (unchecked)
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const OUT = path.join(__dirname, "out", "ui");
fs.mkdirSync(OUT, { recursive: true });
const CHROME = "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe";
const PORT = 9333;
const PROFILE = path.join(process.env.TEMP || ".", `afs-agent-load-${Date.now()}`);
const BASE = "http://127.0.0.1:9901";
const KEY = fs.readFileSync(path.join(__dirname, "..", "..", "data", "local-admin.key"), "utf8").trim();
const sleep = ms => new Promise(r => setTimeout(r, ms));
const chrome = spawn(CHROME, ["--headless=new", `--remote-debugging-port=${PORT}`, `--user-data-dir=${PROFILE}`,
  "--no-first-run", "--no-default-browser-check", "--disable-gpu", "--disable-dev-shm-usage", "--hide-scrollbars",
  "--mute-audio", "--window-size=1440,960", "about:blank"], { stdio: "ignore", detached: false });
async function waitFor(fn, timeout = 30000, interval = 100) {
  const start = Date.now();
  while (Date.now() - start < timeout) { try { const v = await fn(); if (v) return v; } catch { /* retry */ } await sleep(interval); }
  throw new Error("timeout");
}
async function json(p, init) { const r = await fetch(`http://127.0.0.1:${PORT}${p}`, init); return r.json(); }
class Cdp {
  constructor(url) { this.url = url; this.id = 0; this.pending = new Map(); this.events = []; }
  async connect() {
    this.ws = new WebSocket(this.url);
    await new Promise((res, rej) => { this.ws.onopen = res; this.ws.onerror = rej; });
    this.ws.onmessage = ev => { const m = JSON.parse(ev.data);
      if (m.id && this.pending.has(m.id)) { const { resolve, reject } = this.pending.get(m.id); this.pending.delete(m.id); m.error ? reject(new Error(JSON.stringify(m.error))) : resolve(m.result); }
      else if (m.method) this.events.push(m); };
  }
  send(method, params = {}) { const id = ++this.id; this.ws.send(JSON.stringify({ id, method, params })); return new Promise((res, rej) => this.pending.set(id, { resolve: res, reject: rej })); }
  async eval(expr, awaitPromise = true) { const r = await this.send("Runtime.evaluate", { expression: expr, awaitPromise, returnByValue: true }); if (r.exceptionDetails) throw new Error(r.exceptionDetails.text); return r.result?.value; }
}
let failed = 0;
const check = (name, ok, detail = "") => {
  if (!ok) failed++;
  console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " :: " + detail : ""}`);
};
try {
  await waitFor(() => json("/json/version").then(() => true).catch(() => false), 20000);
  const target = await json(`/json/new?${encodeURIComponent("about:blank")}`, { method: "PUT" });
  const cdp = new Cdp(target.webSocketDebuggerUrl);
  await cdp.connect();
  await cdp.send("Page.enable"); await cdp.send("Runtime.enable"); await cdp.send("Network.enable");
  await cdp.send("Emulation.setDeviceMetricsOverride", { width: 1440, height: 960, deviceScaleFactor: 1, mobile: false });
  await cdp.send("Page.navigate", { url: `${BASE}/console` });
  await waitFor(() => cdp.eval("document.readyState === 'complete'"));
  // A fresh profile shows the login screen once bootstrap settles. Wait for that (or a real
  // authenticated page), not the transient loading shell rendered while /console/mode is pending.
  await waitFor(() => cdp.eval("!!document.querySelector('#login-screen') || !!document.querySelector('#main .page-head')"), 25000);
  if (await cdp.eval("!!document.querySelector('#login-screen')")) {
    await cdp.eval(`(() => { const set = (el, v) => { const d = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value'); d.set.call(el, v); el.dispatchEvent(new Event('input', {bubbles:true})); };
      set(document.querySelector('input[name=name]'), 'local-admin'); set(document.querySelector('input[name=secret]'), ${JSON.stringify(KEY)}); document.querySelector('.login-form').requestSubmit(); })()`);
    await waitFor(() => cdp.eval("!!document.querySelector('#workspace.shell') && !document.querySelector('#login-screen') && !!document.querySelector('#main .page-head')"), 25000);
    await sleep(500);
  }
  const requests = () => cdp.events.filter(e => e.method === "Network.requestWillBeSent").map(e => e.params.request.url).filter(u => u.includes("/cms/agent/"));
  cdp.events.length = 0;
  const t0 = Date.now();
  await cdp.eval(`location.hash = '#agent'`);
  await waitFor(() => cdp.eval("!!document.querySelector('[data-agent-tab=five-agent]')"), 15000);
  await sleep(600);
  const tabsReadyMs = Date.now() - t0;
  check("agent workbench opens quickly", tabsReadyMs < 3000, `${tabsReadyMs} ms; requests=${requests().map(u => u.replace(BASE, "")).join(",")}`);
  cdp.events.length = 0;
  const t1 = Date.now();
  await cdp.eval(`document.querySelector('[data-agent-tab="five-agent"]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#five-agent-form')"), 10000);
  await sleep(800);
  const idleMs = Date.now() - t1;
  const idleText = await cdp.eval(`(document.querySelector('#five-agent-output')?.innerText || '').trim()`);
  const idleReqs = requests().filter(u => u.includes("five-agent/run"));
  check("five-agent tab opens without running the loop", idleReqs.length === 0, `${idleMs} ms; /five-agent/run calls=${idleReqs.length}`);
  check("idle state explains how to run", /运行五智能体闭环/.test(idleText) && /确定性/.test(idleText), idleText.slice(0, 70));
  await cdp.send("Page.captureScreenshot", { format: "png" }).then(r => fs.writeFileSync(path.join(OUT, "agent-five-agent-idle.png"), Buffer.from(r.data, "base64")));
  cdp.events.length = 0;
  const t2 = Date.now();
  await cdp.eval(`document.querySelector('#five-agent-form button[type=submit]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#five-agent-output .five-agent-strip')"), 15000);
  const runMs = Date.now() - t2;
  const resultText = await cdp.eval(`(document.querySelector('#five-agent-output')?.innerText || '').trim()`);
  const runReqs = requests().filter(u => u.includes("five-agent/run"));
  check("explicit deterministic run renders fast", runMs < 3000 && runReqs.length === 1, `${runMs} ms; calls=${runReqs.length}; chars=${resultText.length}`);
  await cdp.send("Page.captureScreenshot", { format: "png" }).then(r => fs.writeFileSync(path.join(OUT, "agent-five-agent-result.png"), Buffer.from(r.data, "base64")));
  const toggle = await cdp.eval(`(() => { const el = document.querySelector('#five-agent-form input[name=useLlmForCreative]'); return el ? { present: true, checked: el.checked } : { present: false }; })()`);
  check("LLM enrichment is opt-in", toggle.present && toggle.checked === false, JSON.stringify(toggle));
  const autoCalls = requests().filter(u => u.includes("five-agent/run"));
  console.log(`\n${failed === 0 ? "ALL PASSED" : failed + " FAILED"} -> tools/qa/agent_load_test.mjs`);
  if (failed > 0) process.exitCode = 1;
} finally {
  try { chrome.kill(); } catch { /* ignore */ }
  process.exit(failed ? 1 : 0);
}
