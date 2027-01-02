/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Remote page (ManageRemote) with its real script and its real CSP, from the mockup, against a fake panel on
// loopback, in headless Chrome over CDP: what a click, a drag and a wheel send, and every way control ends. Made-up
// values only; a temporary Chrome profile, and no real panel.
//
//   ./gradlew :kiosk:testDebugUnitTest --tests '*ManagePageMockups*' -Ps1MockupDir=/tmp/shots
//   node core/src/test/js/remote-shots.mjs /tmp/shots/manage/14-remote.html /tmp/shots/remote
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
if (!pageFile || !out) throw new Error('usage: remote-shots.mjs <14-remote.html> <out dir>');
mkdirSync(out, { recursive: true });
const page = readFileSync(pageFile, 'utf8');
const csp = readFileSync(pageFile.replace(/\.html$/, '.csp'), 'utf8').trim();
const csrf = /data-csrf="([^"]+)"/.exec(page)[1];
const assets = join(dirname(fileURLToPath(import.meta.url)), '../../main/assets/manage');
const chrome = process.env.CHROME || (process.platform === 'win32' ? 'C:/Program Files/Google/Chrome/Application/chrome.exe' : '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');

/** What the page sent, in order; and what the fake panel answers. */
const got = [];
let picture = null;
let asleep = false;
let control = false;
let touchProblem = null;
/** While a list, each picture waits in it until the test lets it go. */
let held = null;
/** The same for touches. */
let touchHeld = null;
/** While set, Home Assistant has to say who this is first; and what the panel answers Continue with, as `[status, body]`. */
let asks = false;
let goes = [200, {}];
const server = http.createServer(async (req, res) => {
  const path = new URL(req.url, 'http://x').pathname;
  const send = (status, body, type = 'application/json', more = {}) => { res.writeHead(status, { 'Content-Type': type, 'Cache-Control': 'no-store', ...more }); res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body)); };
  if (path === '/login') return send(200, '<p>Home Assistant</p>', 'text/html');
  if (path === '/remote' && req.method === 'GET') return send(200, page.replace('data-signin=""', 'data-signin="' + (asks ? '1' : '') + '"'), 'text/html; charset=utf-8', { 'Content-Security-Policy': csp });
  if (path.startsWith('/manage/font/')) return send(200, readFileSync(join(assets, 'inter.woff2')), 'font/woff2');
  if (path.startsWith('/manage/js/')) return send(200, readFileSync(join(assets, path.slice(11))), 'text/javascript');
  if (req.method !== 'POST') return send(404, 'no', 'text/plain');
  let body = '';
  for await (const c of req) body += c;
  const f = new URLSearchParams(body);
  assert.equal(f.get('csrf'), csrf, path + ' carries the form token');
  const what = path.split('/').pop();
  if (path === '/manage/ha') {
    got.push('continue ' + f.get('next') + ' ' + f.get('go'));
    return send(...goes);
  }
  if (asks) return send(403, { problem: 'Continue with Home Assistant to see this panel.', signIn: true });
  got.push([what, f.get('g') ?? f.get('k') ?? f.get('live') ?? ''].join(' ').trim());
  if (what === 'start') { control = true; return send(200, { ok: true }); }
  if (what === 'stop') { control = false; return send(200, { ok: true }); }
  if (what === 'picture' && held) await new Promise((ok) => held.push(ok));
  if (what === 'picture' && (!f.get('live') || control)) return send(200, picture, 'image/jpeg', { 'X-Glassworks-Asleep': asleep ? '1' : '0' });
  if (!control) return send(410, { problem: 'Remote control has ended. Take control again to go on.', ended: true });
  if (what === 'touch' && touchHeld) await new Promise((ok) => touchHeld.push(ok));
  if (what === 'touch' && touchProblem) return send(409, { problem: touchProblem });
  return send(200, { ok: true });
});
await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
const PAGE = 'http://127.0.0.1:' + server.address().port + '/remote';

const profile = mkdtempSync(join(tmpdir(), 'gw-remote-shots-'));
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
const until = async (test, what) => { for (let i = 0; i < 100; i++) { if (typeof test === 'string' ? await js(test) : test()) return; await sleep(50); } throw new Error('never: ' + what + '; sent: ' + got.slice(-6).join(' | ') + '; page: ' + (await js("document.querySelector('.rmb p')?.textContent"))); };
const status = () => js("document.querySelector('.rmb p').textContent");
const click = (word) => js(`[...document.querySelectorAll('#gw-remote button')].find((b) => !b.hidden && b.textContent === '${word}').click()`);
/** A button by its word, pressed from the keyboard. */
const enter = async (word) => {
  await js(`[...document.querySelectorAll('#gw-remote button')].find((b) => !b.hidden && b.textContent === '${word}').focus()`);
  for (const type of ['keyDown', 'keyUp']) await call('Input.dispatchKeyEvent', { type, key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, text: type === 'keyDown' ? '\r' : undefined });
};
const focused = () => js("document.activeElement.textContent.slice(0, 40)");
const look = (width, scheme) => call('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: width < 600 }).then(() => call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] }));
const shot = async (name) => { await sleep(150); writeFileSync(join(out, name + '.png'), Buffer.from((await call('Page.captureScreenshot', { format: 'png' })).data, 'base64')); console.log('wrote', name); };
/** Where [x], [y] (0 to 1 of the picture) is on the page. */
const place = async (x, y) => { const b = await js("(() => { const b = document.querySelector('.rms img').getBoundingClientRect(); return [b.left, b.top, b.width, b.height]; })()"); return { x: b[0] + x * b[2], y: b[1] + y * b[3] }; };
const mouse = async (type, x, y, more = {}) => call('Input.dispatchMouseEvent', { type, ...(await place(x, y)), button: 'left', clickCount: 1, ...more });
const touches = () => got.filter((g) => g.startsWith('touch ')).map((g) => g.slice(6).split(';').map((p) => p.split(',').map(Number)));
const near = (a, b) => Math.abs(a - b) < 0.02;

try {
  await call('Page.enable');
  await call('Log.enable');
  await call('Runtime.enable');
  // The page's clock, which a test can put ahead: a picture grows old at once. Before the page's scripts, which keep the clock.
  await call('Page.addScriptToEvaluateOnNewDocument', { source: '{ const now = Date.now; window.ahead = 0; Date.now = () => now() + window.ahead; }' });
  await look(1440, 'dark');
  // A made-up dashboard for the panel's screen, drawn by the browser.
  picture = Buffer.from((await js(`(() => { const c = document.createElement('canvas'); c.width = 1280; c.height = 640; const x = c.getContext('2d'); x.fillStyle = '#111318'; x.fillRect(0, 0, 1280, 640);
    [['Ceiling', 'On · 80%', '#fbbf24'], ['Island', 'Off', '#3f3f46'], ['Oven', '180 °C', '#fb7185'], ['Dishwasher', '24 min left', '#38bdf8'], ['Window', 'Closed', '#34d399'], ['Timer', 'None', '#3f3f46'], ['Radio', 'Playing', '#a78bfa'], ['Fridge', '4 °C', '#38bdf8']].forEach(([n, s, k], i) => {
      const X = 32 + (i % 4) * 306, Y = 40 + Math.floor(i / 4) * 190; x.fillStyle = '#1c1f26'; x.beginPath(); x.roundRect(X, Y, 288, 170, 18); x.fill(); x.fillStyle = k; x.beginPath(); x.arc(X + 48, Y + 52, 24, 0, 7); x.fill();
      x.fillStyle = '#f4f4f5'; x.font = '500 26px sans-serif'; x.fillText(n, X + 24, Y + 116); x.fillStyle = '#a1a1aa'; x.font = '22px sans-serif'; x.fillText(s, X + 24, Y + 148); }); return c.toDataURL('image/jpeg', 0.85); })()`)).split(',')[1], 'base64');
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page');
  await sleep(300);
  assert.deepEqual(got, [], 'opening the page asks the panel for nothing');
  await click('Look now');
  await until("document.querySelector('.rms img')?.naturalWidth === 1280", 'the picture');
  await sleep(1_000);
  assert.deepEqual(got, ['picture'], 'one look is one picture');
  assert.ok((await status()).startsWith('As it was at'));
  await shot('01-look');
  // Without control, a click on the picture sends nothing.
  await mouse('mousePressed', 0.5, 0.5);
  await mouse('mouseReleased', 0.5, 0.5);
  await sleep(200);
  assert.deepEqual(got, ['picture']);

  await click('Take control');
  await until("document.querySelector('.rms').classList.contains('on')", 'control');
  await until(() => got.filter((g) => g === 'picture 1').length >= 3, 'pictures one after another');
  const seen = () => js("[...document.querySelectorAll('.rmb button')].filter((b) => b.offsetParent).map((b) => b.textContent)");
  assert.deepEqual(await seen(), ['Back', 'Dashboard', 'Wake the screen', 'Stop'], 'only what works while in control');
  await shot('02-in-control');
  await mouse('mousePressed', 0.25, 0.75);
  await mouse('mouseReleased', 0.25, 0.75);
  await until(() => touches().length === 1, 'the tap');
  const tap = touches()[0];
  assert.ok(tap.every(([x, y]) => near(x, 0.25) && near(y, 0.75)), 'where it was clicked: ' + JSON.stringify(tap));
  await mouse('mousePressed', 0.8, 0.5);
  for (const x of [0.7, 0.5, 0.3, 0.2]) { await mouse('mouseMoved', x, 0.5, { buttons: 1 }); await sleep(30); }
  await mouse('mouseReleased', 0.2, 0.5);
  await until(() => touches().length === 2, 'the drag');
  const drag = touches()[1];
  assert.ok(near(drag[0][0], 0.8) && near(drag.at(-1)[0], 0.2) && drag.length > 3, JSON.stringify(drag));
  for (let i = 0; i < 4; i++) await call('Input.dispatchMouseEvent', { type: 'mouseWheel', ...(await place(0.5, 0.5)), deltaX: 0, deltaY: 60 });
  await until(() => touches().length === 3, 'the wheel');
  await sleep(400);
  assert.equal(touches().length, 3, 'one turn of the wheel is one swipe');
  assert.ok(touches()[2][0][1] > touches()[2].at(-1)[1], 'scrolling down moves the finger up');
  await click('Back');
  await until(() => got.includes('key back'), 'Back');
  // The panel's own reason shows, and control goes on.
  touchProblem = 'Someone is using the panel right now. Try again in a few seconds.';
  await mouse('mousePressed', 0.5, 0.5);
  await mouse('mouseReleased', 0.5, 0.5);
  await until("document.querySelector('.rmb p').textContent.startsWith('Someone is using')", 'the reason');
  touchProblem = null;
  assert.ok(await js("document.querySelector('.rms').classList.contains('on')"));
  // Stopped at the panel: the page says so, asks for no more pictures, and a click sends nothing.
  control = false;
  await until("document.querySelector('.rmb p').textContent.startsWith('Remote control has ended')", 'the end');
  assert.deepEqual(await seen(), ['Look now', 'Take control']);
  await shot('03-ended');
  const after = got.length;
  await mouse('mousePressed', 0.5, 0.5);
  await mouse('mouseReleased', 0.5, 0.5);
  await sleep(2_500);
  assert.equal(got.length, after, 'nothing more after it ended');
  // Stop here; then leaving the page says so too.
  await click('Take control');
  await until("document.querySelector('.rms').classList.contains('on')", 'control again');
  asleep = true;
  await until("document.querySelector('.rmb p').textContent.startsWith('The screen is dark')", 'the dark screen');
  asleep = false;
  await click('Stop');
  await until(() => got.at(-1) === 'stop' && !control, 'Stop');
  await click('Take control');
  await until("document.querySelector('.rms').classList.contains('on')", 'control once more');
  await call('Page.navigate', { url: 'about:blank' });
  await until(() => !control, 'leaving the page stops it');
  // The picture from before control stands there until the first live one: a tap on it goes nowhere, by finger or wheel.
  const old = "document.querySelector('.rms').classList.contains('old')";
  const tapAt = async () => { await mouse('mousePressed', 0.25, 0.25); await mouse('mouseReleased', 0.25, 0.25); await call('Input.dispatchMouseEvent', { type: 'mouseWheel', ...(await place(0.5, 0.5)), deltaX: 0, deltaY: 90 }); await sleep(250); };
  const free = () => { const now = held; held = null; for (const go of now) go(); };
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page before a slow start');
  await click('Look now');
  await until("document.querySelector('.rms img')?.naturalWidth === 1280", 'the picture from before');
  held = [];
  await click('Take control');
  await until("document.querySelector('.rms').classList.contains('on')", 'control, no live picture yet');
  const had = touches().length;
  await until(() => held.length === 1, 'the first live picture asked for');
  await tapAt();
  assert.equal(touches().length, had, 'a tap on the old picture was sent');
  assert.ok(await js(old), 'and it looks like one');
  assert.equal(await status(), 'Getting the picture…');
  await shot('05-not-live-yet');
  // Ended and taken again meanwhile: the first control's late picture doesn't count for the second.
  await click('Stop');
  await until(() => !control, 'Stop before a picture came');
  const late = held;
  held = [];
  await click('Take control');
  await until(() => held.length === 1, 'the second control asks for its own');
  for (const go of late) go();
  await sleep(300);
  assert.ok(await js(old), "the first control's picture is not live");
  free();
  await until('!' + old, 'the live picture');
  await until("document.querySelector('.rmb p').textContent.startsWith(\"You're in control\")", 'in control');
  await mouse('mousePressed', 0.25, 0.25);
  await mouse('mouseReleased', 0.25, 0.25);
  await until(() => touches().length === had + 1, 'a tap on the live picture');
  // A tap waits for the one before it. By then the picture it was made on is long gone, though a newer one is live: it's dropped.
  const later = (ms) => js('window.ahead += ' + ms);
  const press = async () => { await mouse('mousePressed', 0.25, 0.25); await mouse('mouseReleased', 0.25, 0.25); };
  touchHeld = [];
  await press();
  await until(() => touchHeld.length === 1, 'a tap the panel is slow to answer');
  await press();
  await later(9000);
  await sleep(300);
  await until('!' + old, 'a newer picture, live');
  const sentBefore = touches().length;
  const waiting = touchHeld;
  touchHeld = null;
  for (const go of waiting) go();
  await sleep(400);
  assert.equal(touches().length, sentBefore, 'the tap on the older picture was sent');
  // The same for one that began on a picture that was nearly old, with a newer one there by the time it ended.
  held = [];
  await until(() => held.length === 1, 'a picture on its way');
  await later(5000);
  touchHeld = [];
  await press();
  await until(() => touchHeld.length === 1, 'a tap under way');
  await mouse('mousePressed', 0.25, 0.25);
  free();
  await until(() => got.at(-1).startsWith('picture'), 'newer pictures');
  await sleep(500);
  await mouse('mouseReleased', 0.25, 0.25);
  const begun = touches().length;
  await later(4000);
  const first = touchHeld;
  touchHeld = null;
  for (const go of first) go();
  await sleep(400);
  assert.equal(touches().length, begun, 'a tap that began on the older picture was sent');
  await until('!' + old, 'live again');
  // Each picture is old by the time it's here: the page says why nothing can be touched, and what still works.
  held = [];
  await until(() => held.length === 1, 'a picture on a slow network');
  await later(9000);
  const slowOne = held;
  held = [];
  for (const go of slowOne) go();
  await until("document.querySelector('.rmb p').textContent.startsWith('The connection is too slow')", 'why there is no touch');
  assert.ok(await js(old));
  await shot('06-too-slow');
  // The next one is a little faster, and no use either: the page goes on saying the same, and Back works.
  await until(() => held.length === 1, 'the next picture');
  await js("window.said = 0; new MutationObserver(() => window.said++).observe(document.querySelector('.rmb p'), { childList: true, characterData: true, subtree: true })");
  await later(5000);
  for (const go of held.splice(0)) go();
  await until(() => held.length === 1, 'the one after');
  assert.ok(await js(old));
  const keys = () => got.filter((g) => g === 'key back').length;
  const pressed = keys();
  await click('Back');
  await until(() => keys() === pressed + 1, 'Back on a slow connection');
  assert.equal(await js('window.said'), 0, 'said once');
  free();
  await until('!' + old, 'fast enough again');
  // Pictures stop coming: what stands there grows old, and takes no more touches.
  held = [];
  await until(() => held.length === 1, 'a picture that does not come');
  for (let i = 0; i < 100 && !(await js(old)); i++) await sleep(100);
  assert.ok(await js(old), 'old after a while');
  await tapAt();
  assert.equal(touches().length, begun, 'a tap while nothing comes was sent');
  free();
  await until('!' + old, 'live again once they come');
  await click('Stop');
  await until(() => !control, 'Stop');
  await look(390, 'light');
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page on a phone');
  await click('Take control');
  await until("document.querySelector('.rms img')?.naturalWidth", 'the picture on a phone');
  await shot('04-phone');
  assert.ok(await js('document.documentElement.scrollWidth <= 390'), 'no sideways scrolling on a phone');
  // From the keyboard, the focus follows to a button that's there, and stays where it was put meanwhile.
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page once more');
  const looks = got.filter((g) => g === 'picture').length;
  await enter('Look now');
  await until("document.querySelector('.rms img')?.naturalWidth && !document.querySelector('.rms button')", 'the picture');
  assert.equal(await focused(), 'Look now', 'after the first picture');
  await enter('Look now');
  await until(() => got.filter((g) => g === 'picture').length === looks + 2, 'a second look');
  await sleep(200);
  assert.equal(await focused(), 'Look now', 'after another picture');
  await enter('Take control');
  await until("document.querySelector('.rms').classList.contains('on')", 'control from the keyboard');
  assert.equal(await focused(), 'Wake the screen', 'after Take control');
  await enter('Stop');
  await until("!document.querySelector('.rms').classList.contains('on')", 'Stop from the keyboard');
  assert.equal(await focused(), 'Take control', 'after Stop');
  await call('Page.navigate', { url: 'about:blank' });
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page a last time');
  await click('Look now');
  await js("document.querySelector('.rmb button:not([hidden])').focus()");
  await until("document.querySelector('.rms img')?.naturalWidth && !document.querySelector('.rms button')", 'the picture again');
  assert.equal(await focused(), 'Take control', "a focus that's elsewhere stays");

  // The sign-in the panel kept is over while the page is open: Continue takes the buttons' place.
  const words = () => js("[...document.querySelectorAll('#gw-remote button')].filter((b) => b.checkVisibility()).map((b) => b.textContent)");
  asks = true;
  await click('Take control');
  await until("document.querySelector('.rmb p').textContent.startsWith('Continue with Home Assistant')", 'why it stops');
  assert.deepEqual(await words(), ['Continue with Home Assistant']);
  // Opened then: it starts with it, asks for nothing, and Home Assistant down is said right here.
  got.length = 0;
  await look(1440, 'dark');
  await call('Page.navigate', { url: 'about:blank' });
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelectorAll('#gw-remote button').length > 2", 'the page that starts with Continue');
  assert.deepEqual(await words(), ['Continue with Home Assistant']);
  assert.deepEqual(got, []);
  await shot('07-continue');
  goes = [503, { problem: "Can't reach Home Assistant. Try again in a moment." }];
  await click('Continue with Home Assistant');
  await until("document.querySelector('.rmb p').textContent.startsWith(\"Can't reach Home Assistant\")", 'Home Assistant down');
  assert.deepEqual(await words(), ['Continue with Home Assistant'], 'to try again');
  goes = [200, { url: PAGE.replace('/remote', '/login') }];
  await click('Continue with Home Assistant');
  await until("location.pathname === '/login'", "Home Assistant's login");
  assert.deepEqual(got, ['continue /remote json', 'continue /remote json'], 'and back to this page');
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
