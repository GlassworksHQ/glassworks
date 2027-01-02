/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Manage's pages without a script of their own, from the mockups, in headless Chrome over CDP: what only a browser can measure
// (six digits in their boxes, a hint that fits, what a finger can hit), on a phone and a computer. Made-up values only; a
// temporary Chrome profile, and no real panel.
//
//   ./gradlew :kiosk:testDebugUnitTest --tests '*ManagePageMockups*' --tests '*ManageLookMockups*' -Ps1MockupDir=/tmp/shots
//   node core/src/test/js/pages-shots.mjs /tmp/shots/manage /tmp/shots/pages
//
// Chrome: CHROME=<path>, else Google Chrome's usual path on macOS or Windows.

import { spawn } from 'node:child_process';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const [dir, out] = process.argv.slice(2);
if (!dir || !out) throw new Error('usage: pages-shots.mjs <the mockups\' manage folder> <out dir>');
mkdirSync(out, { recursive: true });
const assets = join(dirname(fileURLToPath(import.meta.url)), '../../main/assets/manage');
const chrome = process.env.CHROME || (process.platform === 'win32' ? 'C:/Program Files/Google/Chrome/Application/chrome.exe' : '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');

/** The pages and scripts this serves, read up front: a request only names one of them. */
const PAGES = ['01c-code-sign-in', '07b-reboot-code', '14-remote', '30-failed', '30-failed-de', '31-reboot', '31-reboot-de', '32-installing', '33-password', '33-password-de', '33-password-fr', '33-password-es', '34-menu-de'];
/** The pages with what fits least (ManageLookMockups), in a folder next to the others. */
const LANGUAGES = ['en', 'de', 'pl'];
const LOOK = ['shards', 'long-name', 'security', 'token-made', 'secret'].flatMap((name) => LANGUAGES.map((lang) => name + '-' + lang));
const files = new Map();
for (const [folder, names] of [[dir, PAGES], [join(dir, '../look'), LOOK]]) for (const name of names) {
  const csp = join(folder, name + '.csp');
  files.set('/' + name, { body: readFileSync(join(folder, name + '.html')), type: 'text/html; charset=utf-8', csp: existsSync(csp) ? readFileSync(csp, 'utf8').trim() : null });
}
for (const name of ['remote.js', 'panels-bits.js', 'panels-core.js', 'copy.js']) files.set('/manage/js/' + name, { body: readFileSync(join(assets, name)), type: 'text/javascript' });
const font = { body: readFileSync(join(assets, 'inter.woff2')), type: 'font/woff2' };
const server = http.createServer((req, res) => {
  const path = new URL(req.url, 'http://x').pathname;
  // remote-core.js never arrives: the connection drops, as on a bad network.
  if (path === '/manage/js/remote-core.js') return req.socket.destroy();
  const f = path.startsWith('/manage/font/') ? font : files.get(path);
  if (!f) { res.writeHead(404); return res.end(); }
  res.writeHead(200, { 'Content-Type': f.type, 'Cache-Control': 'no-store', ...(f.csp ? { 'Content-Security-Policy': f.csp } : {}) });
  res.end(f.body);
});
await new Promise((ok) => server.listen(0, '127.0.0.1', ok));

const profile = mkdtempSync(join(tmpdir(), 'gw-pages-shots-'));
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
cdp.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  pending.get(m.id)?.(m);
  pending.delete(m.id);
});
const call = (method, params = {}) => new Promise((ok, no) => { pending.set(++id, (m) => (m.error ? no(new Error(method + ': ' + m.error.message)) : ok(m.result))); cdp.send(JSON.stringify({ id, method, params })); });
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
const js = async (expression) => {
  const r = await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description ?? r.exceptionDetails.text);
  return r.result.value;
};
/** [name] at [width] in [scheme], loaded with its font. */
async function open(name, width, scheme) {
  await call('Emulation.setDeviceMetricsOverride', { width, height: 800, deviceScaleFactor: 1, mobile: width < 600 });
  await call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] });
  await call('Page.navigate', { url: 'http://127.0.0.1:' + server.address().port + '/' + name });
  for (let i = 0; i < 100 && !(await js("document.readyState !== 'loading' && !!document.querySelector('main, form')")); i++) await sleep(50);
  await js('document.fonts.ready.then(() => 0)');
}
const shot = async (name) => writeFileSync(join(out, name + '.png'), Buffer.from((await call('Page.captureScreenshot', { format: 'png' })).data, 'base64'));
/** Every page is looked at, also after one that's wrong: the end says which. */
const failed = [];
const check = async (name, f) => { try { await f(); } catch (e) { failed.push(name); console.log('FAILED ' + name + ': ' + e.message.split('\n')[0].slice(0, 200)); } };

const SIZES = [[360, 'light'], [1280, 'dark']];

try {
  await call('Page.enable');

  // Six digits, each in the middle of its box: none scrolled away, the first included.
  for (const [width, scheme] of [...SIZES, [320, 'light'], [601, 'light']]) for (const page of ['01c-code-sign-in', '07b-reboot-code']) await check(page + ' ' + width, async () => {
    await open(page, width, scheme);
    await js("document.querySelector('.code input').focus()");
    for (const d of '482913') await call('Input.dispatchKeyEvent', { type: 'char', text: d });
    await sleep(100);
    if (page === '01c-code-sign-in') await shot('code-' + width);
    const at = await js(`(() => { const i = document.querySelector('.code input'), s = getComputedStyle(i), x = document.createElement('canvas').getContext('2d'); x.font = s.font;
      const ch = x.measureText('0').width, left = i.getBoundingClientRect().left + parseFloat(s.paddingLeft) - i.scrollLeft, step = ch + parseFloat(s.letterSpacing);
      return { value: i.value, scrolled: i.scrollLeft, off: [...document.querySelectorAll('.code span')].map((b, n) => { const r = b.getBoundingClientRect(); return Math.abs(left + n * step + ch / 2 - (r.left + r.right) / 2); }),
        sideways: document.querySelector('.dlg').scrollWidth - document.querySelector('.dlg').clientWidth }; })()`);
    assert.equal(at.value, '482913');
    assert.equal(at.scrolled, 0, 'the digits scrolled by ' + at.scrolled);
    assert.ok(Math.max(...at.off) < 2, 'digits off their boxes by ' + at.off.map((v) => v.toFixed(1)));
    assert.equal(at.sideways, 0, 'the dialog scrolls sideways');
  });

  // How to keep the password that's set is there to read, whole, and so is what the field itself says.
  for (const [width, scheme] of SIZES) for (const lang of ['', '-de', '-fr', '-es']) await check('password' + lang + ' ' + width, async () => {
    await open('33-password' + lang, width, scheme);
    await js("document.querySelector('input[name=password]').focus()");
    await shot('password' + lang + '-' + width);
    const at = await js(`(() => { const i = document.querySelector('input[name=password]'), s = getComputedStyle(i), x = document.createElement('canvas').getContext('2d'); x.font = s.font;
      const p = document.getElementById('dlg-k'), r = p?.getBoundingClientRect();
      return { needs: x.measureText(i.placeholder).width, has: i.clientWidth - parseFloat(s.paddingLeft) - parseFloat(s.paddingRight), hint: r && r.right <= innerWidth && r.bottom <= innerHeight && p.scrollWidth <= p.clientWidth }; })()`);
    assert.ok(at.needs <= at.has, 'the field cuts ' + Math.round(at.needs - at.has) + ' px of its text off');
    assert.ok(at.hint, 'how to keep it is under the field');
  });

  // What an action came to: a failure doesn't look like a success, and a link leads on from a restart.
  const dot = "getComputedStyle(document.querySelector('.notice .dot')).backgroundColor";
  const color = (v) => `(() => { const e = document.createElement('i'); e.style.background = 'var(--${v})'; document.body.append(e); const c = getComputedStyle(e).backgroundColor; e.remove(); return c; })()`;
  for (const [width, scheme] of SIZES) for (const lang of ['', '-de']) {
    await check('failed' + lang + ' ' + width, async () => {
      await open('30-failed' + lang, width, scheme);
      await shot('failed' + lang + '-' + width);
      assert.equal(await js(dot), await js(color('rose')));
    });
    await check('reboot' + lang + ' ' + width, async () => {
      await open('31-reboot' + lang, width, scheme);
      await shot('reboot' + lang + '-' + width);
      assert.ok(await js("new URL(document.querySelector('.notice a').href).pathname === '/'"));
      assert.ok(await js('document.documentElement.scrollWidth <= innerWidth'), 'no sideways scrolling');
    });
  }
  for (const [width, scheme] of SIZES) await check('installing ' + width, async () => {
    await open('32-installing', width, scheme);
    await shot('installing-' + width);
    assert.ok(!(await js("document.querySelector('.vit').textContent")).includes('ready'));
  });

  // The phone's menu: its button, and every row in it, takes a finger.
  for (const scheme of ['light', 'dark']) await check('menu ' + scheme, async () => {
    await open('34-menu-de', 360, scheme);
    await js("document.querySelector('.menu').open = true");
    await shot('menu-open-' + scheme);
    await js("document.querySelector('.menu').open = false");
    const head = await js("document.querySelector('.top').getBoundingClientRect().height");
    assert.equal(head, 52, 'the header is as high as ever');
    // Where the button answers, around the middle of its two lines.
    const hit = await js(`(() => { const s = document.querySelector('.menu > summary'), r = s.getBoundingClientRect(), x = (r.left + r.right) / 2, y = (r.top + r.bottom) / 2;
      return [[-21, -21], [21, -21], [-21, 21], [21, 21]].every(([a, b]) => s.contains(document.elementFromPoint(x + a, y + b))); })()`);
    assert.ok(hit, '44 px to hit');
    await js("document.querySelector('.menu').open = true; for (const d of document.querySelectorAll('.drop details')) d.open = true");
    const low = await js("[...document.querySelectorAll('.drop .ni, .drop summary, .drop .who button')].map((e) => [e.textContent, e.getBoundingClientRect().height]).filter(([, h]) => h < 44)");
    assert.deepEqual(low, []);
  });

  // Every category can be read whole and tapped: none over another, none past the card's edge, also with text twice as big.
  const bigger = "for (const [e, f] of [...document.querySelectorAll('body, body *')].map((e) => [e, parseFloat(getComputedStyle(e).fontSize)])) e.style.fontSize = f * 2 + 'px'";
  for (const lang of LANGUAGES) for (const [width, scheme, twice] of [[320, 'light'], [390, 'dark'], [768, 'light'], [1440, 'dark'], [390, 'light', true], [1440, 'light', true]]) await check('categories ' + lang + ' ' + width + (twice ? ' twice' : ''), async () => {
    await open('shards-' + lang, width, scheme);
    if (twice) await js(bigger);
    await shot('categories-' + lang + '-' + width + (twice ? '-twice' : ''));
    const wrong = await js(`(() => { const card = document.querySelector('.shm').getBoundingClientRect(), all = [...document.querySelectorAll('.shm .seg a')].map((e) => [e, e.getBoundingClientRect()]), over = (a, b) => Math.min(a.right, b.right) - Math.max(a.left, b.left) > 1 && Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > 1;
      return { links: all.length, cut: all.filter(([e, r]) => e.scrollWidth > e.clientWidth + 1 || r.left < card.left - 1 || r.right > card.right + 1).map(([e]) => e.textContent),
        overlap: all.flatMap(([a, r], n) => all.slice(n + 1).filter(([, q]) => over(r, q)).map(([b]) => a.textContent + ' and ' + b.textContent)) }; })()`);
    assert.deepEqual(wrong, { links: 9, cut: [], overlap: [] });
    const hint = await js(`(() => { const i = document.querySelector('.search input'), s = getComputedStyle(i), x = document.createElement('canvas').getContext('2d'); x.font = s.font; return i.clientWidth - parseFloat(s.paddingLeft) - parseFloat(s.paddingRight) - x.measureText(i.placeholder).width; })()`);
    if (width > 390) assert.ok(hint >= 0, 'the search field cuts ' + Math.round(-hint) + ' px of its hint off');
    assert.ok(await js('document.documentElement.scrollWidth') <= width, 'no sideways scrolling');
  });

  // A long name of the panel, and a token to copy, stay inside the page, and the menu's button stays in reach.
  for (const lang of LANGUAGES) for (const page of ['long-name', 'security', 'token-made']) for (const width of [320, 1440]) await check(page + ' ' + lang + ' ' + width, async () => {
    await open(page + '-' + lang, width, 'light');
    await shot(page + '-' + lang + '-' + width);
    assert.ok(await js('document.documentElement.scrollWidth') <= width, 'no sideways scrolling');
    assert.ok(await js("[...document.querySelectorAll('.side, .top')].every((e) => e.scrollWidth <= e.clientWidth)"), 'the menu and the header hold their text');
    if (width === 320) assert.ok(await js("document.querySelector('.menu > summary').getBoundingClientRect().right") <= width, 'the menu button is on the screen');
  });

  // The same pages with text twice as big, on a phone.
  for (const lang of LANGUAGES) for (const page of ['security', 'token-made', 'secret']) await check(page + ' ' + lang + ' 390 twice', async () => {
    await open(page + '-' + lang, 390, 'light');
    await js(bigger);
    await shot(page + '-' + lang + '-390-twice');
    const out = await js("[...document.querySelectorAll('main *')].filter((e) => !e.closest('.dflt, svg') && e.getBoundingClientRect().width > 1 && e.getBoundingClientRect().right > 391).map((e) => e.tagName + ' ' + e.textContent.trim().slice(0, 30))");
    assert.deepEqual(out, []);
    assert.ok(await js('document.documentElement.scrollWidth') <= 390, 'no sideways scrolling');
  });

  // The secret: Show turns into Hide and back under the keyboard, which stays on it.
  const key = async (type) => call('Input.dispatchKeyEvent', { type, key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, ...(type === 'keyDown' ? { text: '\r' } : {}) });
  await check('secret', async () => {
    await open('secret-en', 390, 'light');
    await js("document.querySelector('.shw > summary').focus()");
    const now = () => js("(() => { const s = document.querySelector('.shw > summary'); return [s.innerText.replace(/\\s+/g, ' ').trim(), document.activeElement === s, document.querySelector('.shw > span').checkVisibility()]; })()");
    assert.deepEqual(await now(), ['Client secret: Show', true, false]);
    await key('keyDown'); await key('keyUp');
    await shot('secret-shown');
    assert.deepEqual(await now(), ['Client secret: Hide', true, true]);
    await key('keyDown'); await key('keyUp');
    assert.deepEqual(await now(), ['Client secret: Show', true, false]);
  });

  // A new token's Copy button is there with its script only, and the token goes as the page is left.
  await check('token made', async () => {
    const shown = "getComputedStyle(document.querySelector('#new-token button')).display !== 'none'";
    await open('token-made-en', 390, 'light');
    for (let i = 0; i < 40 && !(await js(shown)); i++) await sleep(50);
    assert.ok(await js(shown), 'Copy, with its script');
    await js("dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }))");
    assert.equal(await js("document.getElementById('new-token')"), null);
    await call('Emulation.setScriptExecutionDisabled', { value: true });
    try {
      await open('token-made-en', 390, 'light');
      await shot('token-made-no-scripts');
      assert.ok(!(await js(shown)), 'no Copy without it');
    } finally {
      await call('Emulation.setScriptExecutionDisabled', { value: false });
    }
  });

  // Remote's script doesn't arrive: the page says so, after a moment, with a way to try again.
  for (const [width, scheme] of SIZES) await check('remote ' + width, async () => {
    await open('14-remote', width, scheme);
    const first = await js("(() => { const p = document.querySelector('.rmw'); return p && getComputedStyle(p).visibility; })()");
    await sleep(1_700);
    await shot('remote-not-loaded-' + width);
    assert.equal(first, 'hidden', 'not in the first moment: it usually loads');
    assert.ok(await js("getComputedStyle(document.querySelector('.rmw')).visibility === 'visible' && new URL(document.querySelector('.rmw a').href).pathname === '/remote'"));
  });

  assert.deepEqual(failed, []);
  console.log('ok: pages');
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
