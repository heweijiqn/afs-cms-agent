// Verify agent workbench analysis survives page switches and reloads.
import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const CHROME = "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe";
const PORT = 9333;
const PROFILE = path.join(process.env.TEMP || ".", `afs-persist-verify-${Date.now()}`);
const BASE = "http://127.0.0.1:9901";
const KEY = fs.readFileSync(path.join(__dirname, "..", "..", "data", "local-admin.key"), "utf8").trim();
const sleep = ms => new Promise(r => setTimeout(r, ms));
const chrome = spawn(CHROME, ["--headless=new", `--remote-debugging-port=${PORT}`, `--user-data-dir=${PROFILE}`,
  "--no-first-run", "--no-default-browser-check", "--disable-gpu", "--disable-dev-shm-usage", "--hide-scrollbars",
  "--window-size=1440,960", "about:blank"], { stdio: "ignore", detached: false });
async function waitFor(fn, timeout = 30000, interval = 150) { const s = Date.now(); while (Date.now() - s < timeout) { try { const v = await fn(); if (v) return v; } catch {} await sleep(interval); } throw new Error("timeout after " + timeout); }
async function json(p, init) { const r = await fetch(`http://127.0.0.1:${PORT}${p}`, init); return r.json(); }
class Cdp {
  constructor(url) { this.url = url; this.id = 0; this.pending = new Map(); }
  async connect() { this.ws = new WebSocket(this.url); await new Promise((res, rej) => { this.ws.onopen = res; this.ws.onerror = rej; }); this.ws.onmessage = ev => { const m = JSON.parse(ev.data); if (m.id && this.pending.has(m.id)) { const { resolve, reject } = this.pending.get(m.id); this.pending.delete(m.id); m.error ? reject(new Error(JSON.stringify(m.error))) : resolve(m.result); } }; }
  send(method, params = {}) { const id = ++this.id; this.ws.send(JSON.stringify({ id, method, params })); return new Promise((res, rej) => this.pending.set(id, { resolve: res, reject: rej })); }
  async eval(expr, awaitPromise = true) { const r = await this.send("Runtime.evaluate", { expression: expr, awaitPromise, returnByValue: true }); if (r.exceptionDetails) throw new Error(r.exceptionDetails.text); return r.result?.value; }
}
let failed = 0;
const check = (name, ok, detail = "") => { if (!ok) failed++; console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " :: " + detail : ""}`); };
try {
  await waitFor(() => json("/json/version").then(() => true).catch(() => false), 20000);
  const target = await json(`/json/new?${encodeURIComponent("about:blank")}`, { method: "PUT" });
  const cdp = new Cdp(target.webSocketDebuggerUrl);
  await cdp.connect();
  await cdp.send("Page.enable"); await cdp.send("Runtime.enable");
  await cdp.send("Emulation.setDeviceMetricsOverride", { width: 1440, height: 960, deviceScaleFactor: 1, mobile: false });
  await cdp.send("Page.navigate", { url: `${BASE}/console` });
  await waitFor(() => cdp.eval("document.readyState === 'complete'"));
  await waitFor(() => cdp.eval("!!document.querySelector('#login-screen') || !!document.querySelector('#main .page-head')"), 25000);
  if (await cdp.eval("!!document.querySelector('#login-screen')")) {
    await cdp.eval(`(() => { const set = (el, v) => { const d = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value'); d.set.call(el, v); el.dispatchEvent(new Event('input', {bubbles:true})); };
      set(document.querySelector('input[name=name]'), 'local-admin'); set(document.querySelector('input[name=secret]'), ${JSON.stringify(KEY)}); document.querySelector('.login-form').requestSubmit(); })()`);
    await waitFor(() => cdp.eval("!!document.querySelector('#workspace.shell') && !document.querySelector('#login-screen') && !!document.querySelector('#main .page-head')"), 25000);
    await sleep(1000);
  }
  const goto = async (hash, wait = 1400) => { await cdp.eval(`location.hash = ${JSON.stringify(hash)}`); await sleep(wait); };
  const clickTab = async (tab, wait = 900) => { await cdp.eval(`document.querySelector('[data-agent-tab="${tab}"]').click()`); await sleep(wait); };
  const reload = async () => { await cdp.send("Page.reload", { ignoreCache: true }); await waitFor(() => cdp.eval("document.readyState === 'complete'"), 20000); await waitFor(() => cdp.eval("!!document.querySelector('#workspace.shell') || !!document.querySelector('#login-screen')"), 20000); await sleep(1800); };

  // ---------- five-agent ----------
  await goto("#agent");
  await waitFor(() => cdp.eval("!!document.querySelector('[data-agent-tab=five-agent]')"), 15000);
  await clickTab("five-agent");
  await waitFor(() => cdp.eval("!!document.querySelector('#five-agent-form')"), 10000);
  await cdp.eval(`document.querySelector('#five-agent-form button[type=submit]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#five-agent-output .five-agent-strip')"), 15000);
  const fa0 = await cdp.eval(`(document.querySelector('#five-agent-output')?.innerText || '').length`);
  await goto("#overview"); await goto("#agent", 1600);
  await waitFor(() => cdp.eval("!!document.querySelector('#agent-tab-body')"), 10000); await sleep(900);
  const fa1 = await cdp.eval(`({ len: (document.querySelector('#five-agent-output')?.innerText || '').length, tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab') })`);
  check("five-agent result survives page switch", fa1.len === fa0 && fa1.tab === 'five-agent', `before=${fa0} after=${JSON.stringify(fa1)}`);
  await reload();
  const fa2 = await cdp.eval(`({ len: (document.querySelector('#five-agent-output')?.innerText || '').length, tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab') })`);
  check("five-agent result survives reload", fa2.len === fa0 && fa2.tab === 'five-agent', `afterReload=${JSON.stringify(fa2)}`);

  // ---------- scan + AI interpretation ----------
  await clickTab("scan", 1200);
  await waitFor(() => cdp.eval("!!document.querySelector('#btn-ai-scan-interpret')"), 15000);
  await cdp.eval(`document.querySelector('#btn-ai-scan-interpret').click()`);
  await goto("#overview", 300);
  await goto("#agent", 1500);
  await waitFor(() => cdp.eval("!!document.querySelector('#scan-ai-box')"), 15000);
  const scanInFlight = await cdp.eval(`(() => ({
    text: (document.querySelector('#scan-ai-box')?.innerText || '').trim(),
    disabled: document.querySelector('#btn-ai-scan-interpret')?.disabled === true,
    hasResult: !!document.querySelector('#scan-ai-box .memory-lessons .analysis-text')
  }))()`);
  check("scan AI interpretation remains attached after switching pages",
    scanInFlight.hasResult || (/正在调用/.test(scanInFlight.text) && scanInFlight.disabled),
    JSON.stringify(scanInFlight).slice(0, 180));
  await waitFor(() => cdp.eval(`
    ((document.querySelector('#scan-ai-box .analysis-text')?.innerText || '').trim().length > 40) &&
    !document.querySelector('#btn-ai-scan-interpret')?.disabled
  `), 120000);
  const scan0 = await cdp.eval(`({
    scan: (document.querySelector('#scan-output')?.innerText || '').length,
    ai: (document.querySelector('#scan-ai-box')?.innerText || '').length,
    analysis: (document.querySelector('#scan-ai-box .analysis-text')?.innerText || '').trim().length
  })`);
  check("scan AI interpretation renders its report after in-flight page switch",
    scan0.analysis > 40, `analysisChars=${scan0.analysis} boxChars=${scan0.ai}`);
  await goto("#overview"); await goto("#agent", 1500);
  await waitFor(() => cdp.eval("!!document.querySelector('#agent-tab-body')"), 10000); await sleep(1000);
  const scan1 = await cdp.eval(`({ tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab'), scan: (document.querySelector('#scan-output')?.innerText || '').length, ai: (document.querySelector('#scan-ai-box')?.innerText || '').length })`);
  check("scan AI interpretation survives page switch", scan1.tab === 'scan' && scan1.scan === scan0.scan && scan1.ai === scan0.ai, `before=${JSON.stringify(scan0)} after=${JSON.stringify(scan1)}`);
  await reload();
  const scan2 = await cdp.eval(`({ tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab'), scan: (document.querySelector('#scan-output')?.innerText || '').length, ai: (document.querySelector('#scan-ai-box')?.innerText || '').length })`);
  check("scan AI interpretation survives reload", scan2.tab === 'scan' && scan2.scan === scan0.scan && scan2.ai === scan0.ai, `afterReload=${JSON.stringify(scan2)}`);

  // ---------- CSV diagnosis ----------
  await clickTab("toolbox", 1200);
  await cdp.eval(`document.querySelector('#agent-tab-body [data-tool="csv"]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#csv-analyze-form')"), 10000);
  await cdp.eval(`document.querySelector('#btn-load-sample-csv').click()`); await sleep(300);
  await cdp.eval(`document.querySelector('#csv-analyze-form button[type=submit]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#csv-result-wrap .csv-kpi-strip')"), 120000);
  const csv0 = await cdp.eval(`({ text: document.querySelector('#csv-analyze-form textarea[name=csvText]')?.value.length, result: document.querySelector('#csv-result-wrap')?.innerText.length })`);
  await goto("#overview"); await goto("#agent", 1500);
  await waitFor(() => cdp.eval("!!document.querySelector('#agent-tab-body')"), 10000); await sleep(800);
  const csv1 = await cdp.eval(`({ tool: document.querySelector('#agent-tab-body [data-tool][aria-pressed=true]')?.dataset.tool, text: document.querySelector('#csv-analyze-form textarea[name=csvText]')?.value.length, result: (document.querySelector('#csv-result-wrap')?.innerText || '').length })`);
  check("CSV diagnosis survives page switch", csv1.tool === 'csv' && csv1.text === csv0.text && csv1.result === csv0.result, `before=${JSON.stringify(csv0)} after=${JSON.stringify(csv1)}`);
  await reload();
  const csv2 = await cdp.eval(`({ tool: document.querySelector('#agent-tab-body [data-tool][aria-pressed=true]')?.dataset.tool, text: document.querySelector('#csv-analyze-form textarea[name=csvText]')?.value.length, result: (document.querySelector('#csv-result-wrap')?.innerText || '').length })`);
  check("CSV diagnosis survives reload", csv2.tool === 'csv' && csv2.text === csv0.text && csv2.result === csv0.result, `afterReload=${JSON.stringify(csv2)}`);

  // ---------- compliance radar ----------
  await cdp.eval(`document.querySelector('#agent-tab-body [data-tool="localization"]').click()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#radar-input-text')"), 15000);
  await cdp.eval(`(() => { const el = document.querySelector('#radar-input-text'); const d = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value'); d.set.call(el, 'Best guaranteed weight loss in 7 days, doctor approved, 100% safe'); el.dispatchEvent(new Event('input', {bubbles:true})); document.querySelector('#btn-run-radar').click(); })()`);
  await waitFor(() => cdp.eval("!!document.querySelector('#radar-result-box .radar-box')"), 120000);
  const radar0 = await cdp.eval(`({ text: document.querySelector('#radar-input-text')?.value.length, result: document.querySelector('#radar-result-box')?.innerText.length })`);
  await goto("#overview"); await goto("#agent", 1500);
  await waitFor(() => cdp.eval("!!document.querySelector('#agent-tab-body')"), 10000); await sleep(800);
  const radar1 = await cdp.eval(`({ tool: document.querySelector('#agent-tab-body [data-tool][aria-pressed=true]')?.dataset.tool, text: document.querySelector('#radar-input-text')?.value.length, result: (document.querySelector('#radar-result-box')?.innerText || '').length })`);
  check("radar result survives page switch", radar1.tool === 'localization' && radar1.text === radar0.text && radar1.result === radar0.result, `before=${JSON.stringify(radar0)} after=${JSON.stringify(radar1)}`);
  await reload();
  const radar2 = await cdp.eval(`({ tool: document.querySelector('#agent-tab-body [data-tool][aria-pressed=true]')?.dataset.tool, text: document.querySelector('#radar-input-text')?.value.length, result: (document.querySelector('#radar-result-box')?.innerText || '').length })`);
  check("radar result survives reload", radar2.tool === 'localization' && radar2.text === radar0.text && radar2.result === radar0.result, `afterReload=${JSON.stringify(radar2)}`);

  // ---------- workflow selected run ----------
  await clickTab("workflow", 1500);
  await waitFor(() => cdp.eval("document.querySelectorAll('#agent-tab-body [data-run]').length > 1"), 15000);
  await cdp.eval(`document.querySelectorAll('#agent-tab-body [data-run]')[1].click()`); await sleep(1200);
  const wf0 = await cdp.eval(`({ run: document.querySelector('#agent-tab-body [data-run][aria-pressed=true]')?.dataset.run, detail: (document.querySelector('#run-detail')?.innerText || '').slice(0, 40) })`);
  await goto("#overview"); await goto("#agent", 1600);
  await waitFor(() => cdp.eval("document.querySelectorAll('#agent-tab-body [data-run]').length > 0"), 15000); await sleep(800);
  const wf1 = await cdp.eval(`({ tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab'), run: document.querySelector('#agent-tab-body [data-run][aria-pressed=true]')?.dataset.run, detail: (document.querySelector('#run-detail')?.innerText || '').slice(0, 40) })`);
  check("selected workflow run survives page switch", wf1.tab === 'workflow' && wf1.run === wf0.run && wf1.detail === wf0.detail, `before=${JSON.stringify(wf0)} after=${JSON.stringify(wf1)}`);
  await reload();
  await waitFor(() => cdp.eval("document.querySelectorAll('#agent-tab-body [data-run]').length > 0"), 15000); await sleep(1000);
  const wf2 = await cdp.eval(`({ tab: document.querySelector('[data-agent-tab][aria-pressed=true]')?.getAttribute('data-agent-tab'), run: document.querySelector('#agent-tab-body [data-run][aria-pressed=true]')?.dataset.run, detail: (document.querySelector('#run-detail')?.innerText || '').slice(0, 40) })`);
  check("selected workflow run survives reload", wf2.tab === 'workflow' && wf2.run === wf0.run && wf2.detail === wf0.detail, `afterReload=${JSON.stringify(wf2)}`);

  console.log(`\n${failed === 0 ? "ALL PASSED" : failed + " FAILED"} -> tools/qa/agent_persist_test.mjs`);
  if (failed > 0) process.exitCode = 1;
} finally {
  try { chrome.kill(); } catch { /* ignore */ }
  process.exit(failed ? 1 : 0);
}
