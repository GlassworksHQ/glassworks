/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Overview's live screen (ManageRemote) with its real script and its real CSP, from the mockup, against a fake panel on
// loopback, in headless Chrome over CDP: what it asks for, and that a hidden tab, a page left and every no stop it. Made-up
// values only; a temporary Chrome profile, and no real panel.
//
//   ./gradlew :kiosk:testDebugUnitTest --tests '*ManagePageMockups*' -Ps1MockupDir=/tmp/shots
//   node core/src/test/js/overview-shots.mjs /tmp/shots/manage/17-overview-live.html /tmp/shots/overview
//
// Chrome: CHROME=<path>, else Google Chrome's usual path on macOS or Windows.

import { spawn } from 'node:child_process';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const [pageFile, out] = process.argv.slice(2);
if (!pageFile || !out) throw new Error('usage: overview-shots.mjs <17-overview-live.html> <out dir>');
mkdirSync(out, { recursive: true });
const page = readFileSync(pageFile, 'utf8');
const csp = readFileSync(pageFile.replace(/\.html$/, '.csp'), 'utf8').trim();
const csrf = /id="gw-live" data-csrf="([^"]+)"/.exec(page)[1];
const assets = join(dirname(fileURLToPath(import.meta.url)), '../../main/assets/manage');
const chrome = process.env.CHROME || (process.platform === 'win32' ? 'C:/Program Files/Google/Chrome/Application/chrome.exe' : '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');

/** What the page sent, in order; and what the fake panel answers: [problem] instead of a picture. */
const got = [];
let picture = null;
let watching = false;
/** The live views begun: each has its own number, which its pictures and its Stop name. */
let views = 0;
let problem = null;
/** While set, Home Assistant has to say who this is first. */
let asks = false;
const server = http.createServer(async (req, res) => {
  const path = new URL(req.url, 'http://x').pathname;
  const send = (status, body, type = 'application/json', more = {}) => { res.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store', ...more }); res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body)); };
  if (path === '/login') return send(200, '<p>Home Assistant</p>', 'text/html');
  if (path === '/' && req.method === 'GET') return send(200, page, 'text/html; charset=utf-8', { 'Content-Security-Policy': csp });
  if (path.startsWith('/manage/font/')) return send(200, readFileSync(join(assets, 'inter.woff2')), 'font/woff2');
  if (path.startsWith('/manage/js/')) return send(200, readFileSync(join(assets, path.slice(11))), 'text/javascript');
  if (req.method !== 'POST') return send(404, 'no', 'text/plain');
  let body = '';
  for await (const c of req) body += c;
  const f = new URLSearchParams(body);
  assert.equal(f.get('csrf'), csrf, path + ' carries the form token');
  const what = path.split('/').pop();
  if (path === '/manage/ha') { got.push('continue ' + f.get('next') + ' ' + f.get('go')); return send(200, { url: PAGE + 'login' }); }
  if (asks) { got.push(what); return send(403, { problem: 'Continue with Home Assistant to see this panel.', signIn: true }); }
  assert.equal(f.get('watch'), what === 'start' ? '1' : 'view-' + views, path + ' only watches, in the view that is on');
  got.push(what);
  if (what === 'start') { watching = true; return send(200, { ok: true, watch: 'view-' + ++views }); }
  if (what === 'stop') { watching = false; return send(200, { ok: true }); }
  if (!watching) return send(410, { problem: 'over', ended: true });
  if (problem) return send(409, { problem });
  return send(200, picture, 'image/jpeg');
});
await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
const PAGE = 'http://127.0.0.1:' + server.address().port + '/';

const profile = mkdtempSync(join(tmpdir(), 'gw-overview-shots-'));
const browser = spawn(chrome, ['--headless=new', '--remote-debugging-port=0', '--user-data-dir=' + profile, '--no-first-run', 'about:blank'], { stdio: ['ignore', 'ignore', 'pipe'] });
const wsUrl = await new Promise((ok, no) => {
  const late = setTimeout(() => no(new Error("Chrome didn't start within 30 s")), 30_000);
  browser.on('error', no);
  browser.on('exit', (code) => no(new Error('Chrome exited before it started (' + code + ')')));
  browser.stderr.on('data', (d) => { const m = /ws:\/\/\S+/.exec(String(d)); if (m) { clearTimeout(late); ok(m[0]); } });
});
const targets = await (await fetch(wsUrl.replace('ws://', 'http://').replace(/\/devtools.*/, '/json/list'))).json();
const cdp = new WebSocket(targets.find((t) => t.type === 'page').webSocketDebuggerUrl);
await new Promise((ok) => cdp.addEventListener('open', ok));
let id = 0;
const pending = new Map();
const refused = [];
cdp.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.method === 'Log.entryAdded' && /Content Security Policy/i.test(m.params.entry.text)) refused.push(m.params.entry.text);
  if (m.method === 'Runtime.exceptionThrown') refused.push(JSON.stringify(m.params.exceptionDetails));
  pending.get(m.id)?.(m);
  pending.delete(m.id);
});
const call = (method, params = {}) => new Promise((ok, no) => { pending.set(++id, (m) => (m.error ? no(new Error(method + ': ' + m.error.message)) : ok(m.result))); cdp.send(JSON.stringify({ id, method, params })); });
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
const js = async (expression) => (await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true })).result.value;
const until = async (test, what) => { for (let i = 0; i < 100; i++) { if (typeof test === 'string' ? await js(test) : test()) return; await sleep(50); } throw new Error('never: ' + what + '; sent: ' + got.slice(-6).join(' | ') + '; page: ' + (await js("document.querySelector('#gw-live span')?.textContent"))); };
const look = (width, scheme) => call('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: width < 600 }).then(() => call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] }));
const shot = async (name) => { await sleep(150); writeFileSync(join(out, name + '.png'), Buffer.from((await call('Page.captureScreenshot', { format: 'png' })).data, 'base64')); console.log('wrote', name); };
const line = () => js("document.querySelector('#gw-live span').textContent");
const click = (word) => js(`[...document.querySelectorAll('#gw-live button')].find((b) => b.textContent === '${word}').click()`);
const drawn = () => js("document.querySelector('.scrn').firstElementChild.tagName.toLowerCase() === 'svg' && !document.querySelector('.scrn img')");
const shows = "document.querySelector('.scrn img')?.naturalWidth === 640";
const pictures = () => got.filter((g) => g === 'picture').length;
const open = async () => { await call('Page.navigate', { url: PAGE }); await until("document.querySelector('#gw-live button')", 'the page'); };
/** A hidden tab, as the page sees one. */
const hide = (hidden) => js(`(() => { Object.defineProperty(document, 'hidden', { configurable: true, get: () => ${hidden} }); document.dispatchEvent(new Event('visibilitychange')); })()`);

try {
  await call('Page.enable');
  await call('Log.enable');
  await call('Runtime.enable');
  await look(1440, 'dark');
  // A made-up dashboard for the panel's screen, drawn by the browser.
  picture = Buffer.from((await js(`(() => { const c = document.createElement('canvas'); c.width = 640; c.height = 320; const x = c.getContext('2d'); x.scale(0.5, 0.5); x.fillStyle = '#111318'; x.fillRect(0, 0, 1280, 640);
    [['Ceiling', 'On · 80%', '#fbbf24'], ['Island', 'Off', '#3f3f46'], ['Oven', '180 °C', '#fb7185'], ['Dishwasher', '24 min left', '#38bdf8'], ['Window', 'Closed', '#34d399'], ['Timer', 'None', '#3f3f46'], ['Radio', 'Playing', '#a78bfa'], ['Fridge', '4 °C', '#38bdf8']].forEach(([n, s, k], i) => {
      const X = 32 + (i % 4) * 306, Y = 40 + Math.floor(i / 4) * 190; x.fillStyle = '#1c1f26'; x.beginPath(); x.roundRect(X, Y, 288, 170, 18); x.fill(); x.fillStyle = k; x.beginPath(); x.arc(X + 48, Y + 52, 24, 0, 7); x.fill();
      x.fillStyle = '#f4f4f5'; x.font = '500 26px sans-serif'; x.fillText(n, X + 24, Y + 116); x.fillStyle = '#a1a1aa'; x.font = '22px sans-serif'; x.fillText(s, X + 24, Y + 148); }); return c.toDataURL('image/jpeg', 0.85); })()`)).split(',')[1], 'base64');
  await open();
  await sleep(2_500);
  assert.deepEqual(got, [], 'an open page asks the panel for nothing');
  assert.ok(await drawn(), 'the drawing first');
  await shot('01-drawing');

  await click('Show it live');
  await until(shows, 'the picture');
  await until(() => pictures() >= 2, 'the next one, a little later');
  assert.ok((await line()).startsWith('Live'));
  await shot('02-live');
  await click('Stop');
  await until(() => got.at(-1) === 'stop' && !watching, 'Stop');
  assert.ok(await drawn(), 'the drawing again');
  assert.equal(await js('document.images.length'), 0, 'no picture stays on the page');
  let before = got.length;
  await sleep(3_000);
  assert.equal(got.length, before, 'nothing is asked for once it has stopped');

  // A dark screen: the drawing, with the reason; the picture once it's on.
  problem = "The panel's screen is dark now. It shows here once it's on.";
  await click('Show it live');
  await until("document.querySelector('#gw-live span').textContent.includes('dark')", 'the reason');
  assert.ok(await drawn());
  await shot('03-dark');
  problem = null;
  for (let i = 0; i < 60 && !(await js(shows)); i++) await sleep(100);
  assert.ok(await js(shows), 'on again, it shows');

  // Another tab: it stops by itself, and doesn't start again without a tap.
  await hide(true);
  await until(() => !watching, 'a hidden tab stops it');
  assert.ok(await drawn());
  before = got.length;
  await hide(false);
  await sleep(2_500);
  assert.equal(got.length, before, 'coming back asks for nothing');

  // The panel says it's over (Stop there, or its time is up).
  await click('Show it live');
  await until(shows, 'the picture once more');
  watching = false;
  for (let i = 0; i < 60 && !(await drawn()); i++) await sleep(100);
  assert.ok(await drawn(), "the panel's own end ends it here");
  assert.ok((await line()).includes('stopped'));

  await click('Show it live');
  await until(shows, 'the picture before leaving');
  await call('Page.navigate', { url: 'about:blank' });
  await until(() => !watching, 'leaving the page stops it');

  await look(390, 'light');
  await open();
  await click('Show it live');
  await until(shows, 'the picture on a phone');
  await shot('04-phone');
  assert.ok(await js('document.documentElement.scrollWidth <= 390'), 'no sideways scrolling on a phone');
  asks = true;
  await open();
  got.length = 0;
  await click('Show it live');
  await until("document.querySelector('#gw-live span').textContent.startsWith('Continue with Home Assistant')", 'why not');
  await click('Continue with Home Assistant');
  await until("location.pathname === '/login'", "Home Assistant's login");
  assert.deepEqual(got, ['start', 'continue / json'], 'and back to the Overview');
  assert.deepEqual(refused, [], 'the CSP blocked nothing, and no script failed');
  console.log('ok');
} finally {
  cdp.close();
  // Its folder can go only once it has: on Windows a file in use can't be deleted.
  const closed = new Promise((ok) => browser.once('exit', ok));
  browser.kill();
  await Promise.race([closed, sleep(5_000)]);
  server.close();
  server.closeAllConnections();
  await sleep(300);
  rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 300 });
}
