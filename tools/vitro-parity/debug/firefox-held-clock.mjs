#!/usr/bin/env node
// A device screen's cards in desktop Firefox, with the parity extension's held clock, sampled every second: where each
// playing media bar draws (mini-media-player's bar end, CSS px from its own left edge; HA's media control's position,
// seconds, whose part past media_position + 60 s is how far the held clock had crept when the card last read it). For
// telling whether a card that moved between two device screenshots moved because the held clock crept
// (docs/research/vitro-device-parity.md, "mini-media-player's bar and the held clock", #1297). The device run's web side
// is GeckoView; this is the same engine on the desktop, with the run's content script installed as a temporary add-on.
//
// Touches: the parity fake HA (tools/perf/fakeha.py + fakehome.py) on 127.0.0.1, and a headless desktop Firefox with a
// throwaway profile (deleted at the end) and Marionette on a free port. Writes only --out. No device, no real HA.
//
//   node tools/vitro-parity/debug/firefox-held-clock.mjs --cases mini-media-player,media-control-playing [--seconds 90]
//        [--batch <a device run's batch.json, for its cases>] [--out DIR] [--firefox PATH]
//        [--fake http://127.0.0.1:PORT --fixtures-dir <the corpus's fixtures, as the fake's host sees the path>]
//   node tools/vitro-parity/debug/firefox-held-clock.mjs --serve      # only the fake: prints its origin, for --fake
//
// --fake: a fake started elsewhere (--serve), for a Firefox that can't reach this host's 127.0.0.1 (a fake in WSL and
// Firefox on Windows: forward the port so the page is still on 127.0.0.1, where the content script acts).
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer, connect } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFakeServer } from '../lib/fake.mjs';
import { batchView, mergeFixture, withGridThemes, CANVAS } from '../lib/batches.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const EXTENSION = join(ROOT, 'engines', 'engine-vitro', 'src', 'androidTest', 'assets', 'parity-extension');
const args = Object.fromEntries(process.argv.slice(2).reduce((a, v, i, all) => (v.startsWith('--') ? [...a, [v.slice(2), all[i + 1] && !all[i + 1].startsWith('--') ? all[i + 1] : true]] : a), []));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

if (args.serve) {
  const fake = await startFakeServer(ROOT);
  console.log(`fake: ${fake.origin}`);
  await new Promise(() => {});
}

const ids = args.batch ? JSON.parse(readFileSync(args.batch, 'utf8')).cases : String(args.cases || '').split(',').filter(Boolean);
if (!ids.length) { console.error('--cases a,b or --batch <batch.json>'); process.exit(2); }
const cases = ids.map((id) => ({ id, ...JSON.parse(readFileSync(join(CORPUS, 'corpus', `${id}.json`), 'utf8')) }));
const seconds = +(args.seconds || 90);
const out = resolve(args.out || join(ROOT, 'build', 'firefox-held-clock'));
const firefox = args.firefox || (process.platform === 'win32' ? 'C:\\Program Files\\Mozilla Firefox\\firefox.exe' : process.platform === 'darwin' ? '/Applications/Firefox.app/Contents/MacOS/firefox' : 'firefox');
mkdirSync(out, { recursive: true });

const freePort = () => new Promise((ok) => { const s = createServer().listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => ok(p)); }); });

/** Marionette's wire protocol: length-prefixed JSON, [0, id, command, params] -> [1, id, error, result]. */
async function marionette(port) {
  let sock;
  for (let i = 0; i < 60 && !sock; i++) {
    sock = await new Promise((ok) => { const s = connect(port, '127.0.0.1', () => ok(s)); s.on('error', () => ok(null)); });
    if (!sock) await sleep(500);
  }
  if (!sock) throw new Error('Marionette never answered');
  let buf = Buffer.alloc(0);
  const waiting = [];
  sock.on('data', (d) => {
    buf = Buffer.concat([buf, d]);
    for (;;) {
      const colon = buf.indexOf(':');
      if (colon < 0) return;
      const n = +buf.subarray(0, colon).toString();
      if (buf.length < colon + 1 + n) return;
      const msg = JSON.parse(buf.subarray(colon + 1, colon + 1 + n).toString());
      buf = buf.subarray(colon + 1 + n);
      waiting.shift()?.(msg);
    }
  });
  const next = () => new Promise((ok) => waiting.push(ok));
  await next(); // the greeting
  let id = 0;
  const send = async (cmd, params = {}) => {
    const b = Buffer.from(JSON.stringify([0, ++id, cmd, params]));
    const reply = next();
    sock.write(`${b.length}:`);
    sock.write(b);
    const [, , err, res] = await reply;
    if (err) throw new Error(`${cmd}: ${JSON.stringify(err).slice(0, 400)}`);
    return res;
  };
  return { send, close: () => sock.destroy() };
}

// The fake: this shard's way (device.mjs), with one screen: the cases' view and their merged fixture.
const own = args.fake ? null : await startFakeServer(ROOT);
const origin = args.fake || own.origin;
const post = async (p, b) => {
  const r = await fetch(origin + p, { method: 'POST', body: JSON.stringify(b), headers: { 'Content-Type': 'application/json' } });
  if (!r.ok) throw new Error(`fake HA ${p}: HTTP ${r.status}`);
  return r.json();
};
const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
const themes = { ...(home.themes || {}), themes: withGridThemes(home.themes?.themes || {}) };
const id = 'held';
const res = await post('/vitro-parity/home', { ...home, themes, fixtures_dir: args['fixtures-dir'] || join(CORPUS, 'fixtures'), dashboard: { title: id, views: [batchView(id, cases)] } });
const fixture = {};
for (const c of cases) if (!mergeFixture(fixture, c.fixture)) throw new Error(`${c.id}'s fixture disagrees with the others'`);
await post('/vitro-parity/case', { id, fixture });
const instant = Math.round(res.now) * 1000;
await post('/vitro-parity/held', { now: instant });

const profile = mkdtempSync(join(tmpdir(), 'ff-held-clock-'));
const mport = await freePort();
writeFileSync(join(profile, 'user.js'), [
  `user_pref("marionette.port", ${mport});`, 'user_pref("browser.shell.checkDefaultBrowser", false);',
  'user_pref("datareporting.policy.dataSubmissionEnabled", false);', 'user_pref("app.update.disabledForTesting", true);',
  'user_pref("ui.systemUsesDarkTheme", 1);', `user_pref("layout.css.devPixelsPerPx", "${CANVAS.density}");`,
  // The add-on below is unsigned: a temporary one, which Marionette installs.
  'user_pref("xpinstall.signatures.required", false);',
].join('\n'));
const ff = spawn(firefox, ['-no-remote', '-profile', profile, '-headless', '--marionette', `--window-size=${CANVAS.width * CANVAS.density},${CANVAS.height * CANVAS.density}`], { stdio: 'ignore' });

// Each playing media bar: mini-media-player's drawn end (CSS px from its own left edge, to 0.01), HA's media control's
// position (s). Read from the DOM only: the sample itself never reads the page's clock.
const SAMPLE = `
  const bars = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => {
    if (e.localName === 'mmp-progress' && e.shadowRoot) {
      const b = e.shadowRoot.querySelector('.mmp-progress, .progress') || e.shadowRoot.querySelector('div');
      const fill = e.shadowRoot.querySelector('.progress-bar, .mmp-progress__bar, [style*="width"]');
      const host = (b || e).getBoundingClientRect();
      if (fill) { const f = fill.getBoundingClientRect(); bars.push({ card: 'mini-media-player', end: Math.round((f.right - host.left) * 100) / 100 }); }
    }
    if (e.localName === 'hui-media-control-card' && e.shadowRoot) {
      const p = e.shadowRoot.querySelector('ha-slider, mwc-linear-progress, ha-linear-progress, .progress');
      if (p) bars.push({ card: 'media-control', width: Math.round(p.getBoundingClientRect().width), position: p.value ?? p.progress ?? null });
    }
    if (e.shadowRoot) walk(e.shadowRoot);
  });
  walk(document);
  return { bars };`;

const samples = [];
try {
  const m = await marionette(mport);
  await m.send('WebDriver:NewSession', { capabilities: { alwaysMatch: { acceptInsecureCerts: true } } });
  await m.send('Addon:Install', { path: EXTENSION, temporary: true });
  await m.send('WebDriver:Navigate', { url: `${origin}/vitro-harness/${id}?gw_dark=1` });
  const t0 = Date.now();
  while (Date.now() - t0 < seconds * 1000) {
    await sleep(1000);
    const t = Math.round((Date.now() - t0) / 100) / 10;
    try {
      const v = (await m.send('WebDriver:ExecuteScript', { script: SAMPLE, args: [] })).value;
      samples.push({ t, ...v });
      console.log(JSON.stringify({ t, ...v }));
    } catch (e) { samples.push({ t, error: String(e).slice(0, 200) }); }
  }
  writeFileSync(join(out, 'shot.png'), Buffer.from((await m.send('WebDriver:TakeScreenshot', { full: false })).value, 'base64'));
  await m.send('Marionette:Quit', { flags: ['eForceQuit'] }).catch(() => {});
  m.close();
} finally {
  writeFileSync(join(out, 'samples.json'), JSON.stringify({ cases: ids, instant, seconds, samples }, null, 1));
  try { ff.kill(); } catch {}
  own?.child.kill();
  await sleep(1000);
  rmSync(profile, { recursive: true, force: true });
}
console.log(`firefox-held-clock: ${out}`);
