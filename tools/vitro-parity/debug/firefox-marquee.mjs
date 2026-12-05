#!/usr/bin/env node
// HA's marquees (`ha-marquee-text`, the clock card's date line) on one device screen in desktop Firefox, with the parity
// extension and the screen's profile language as the device run starts it: each marquee's text, the overflow it
// measured when it was set up (`_maxOffset`), the overflow its text has now, and where it stands, sampled from the
// page's first paint on; then the run's freeze, and where each one stands a few frames later. For telling whether a
// date line moved between a device run's captures because its marquee still scrolls (docs/research/vitro-device-parity.md,
// "The French clock's date line", #1453). The device run's web side is GeckoView; this is the same engine on the desktop.
//
// Touches: the parity fake HA (tools/perf/fakeha.py + fakehome.py) on 127.0.0.1, and a headless desktop Firefox with a
// throwaway profile (deleted at the end) and Marionette on a free port. Writes only --out. No device, no real HA.
//
//   node tools/vitro-parity/debug/firefox-marquee.mjs --cases locale-fr-clock [--seconds 12] [--lang fr]
//        [--freeze-probe] [--out DIR] [--firefox PATH]
//
// --lang: the profile language the page starts in (DeviceParityRun's gw_lang); by default the cases' own, as device.mjs
// works it out. --freeze-probe: freeze with lib/devicepage.mjs's own probe (as the run does, and print the marquees it
// reads) rather than with only its marquee steps.
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer, connect } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFakeServer } from '../lib/fake.mjs';
import { batchView, mergeFixture, profileLanguage, withGridThemes, CANVAS } from '../lib/batches.mjs';
import { pageProbe } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const EXTENSION = join(ROOT, 'engines', 'engine-vitro', 'src', 'androidTest', 'assets', 'parity-extension');
const args = Object.fromEntries(process.argv.slice(2).reduce((a, v, i, all) => (v.startsWith('--') ? [...a, [v.slice(2), all[i + 1] && !all[i + 1].startsWith('--') ? all[i + 1] : true]] : a), []));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const ids = String(args.cases || '').split(',').filter(Boolean);
if (!ids.length) { console.error('--cases a,b'); process.exit(2); }
const cases = ids.map((id) => ({ id, ...JSON.parse(readFileSync(join(CORPUS, 'corpus', `${id}.json`), 'utf8')) }));
const seconds = +(args.seconds || 12);
const out = resolve(args.out || join(ROOT, 'build', 'firefox-marquee'));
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

// The fake: device.mjs's way, with one screen: the cases' view and their merged fixture.
const fake = await startFakeServer(ROOT);
const post = async (p, b) => {
  const r = await fetch(fake.origin + p, { method: 'POST', body: JSON.stringify(b), headers: { 'Content-Type': 'application/json' } });
  if (!r.ok) throw new Error(`fake HA ${p}: HTTP ${r.status}`);
  return r.json();
};
const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
const themes = { ...(home.themes || {}), themes: withGridThemes(home.themes?.themes || {}) };
const id = 'marquee';
const res = await post('/vitro-parity/home', { ...home, themes, fixtures_dir: join(CORPUS, 'fixtures'), dashboard: { title: id, views: [batchView(id, cases)] } });
const fixture = {};
for (const c of cases) if (!mergeFixture(fixture, c.fixture)) throw new Error(`${c.id}'s fixture disagrees with the others'`);
await post('/vitro-parity/case', { id, fixture });
await post('/vitro-parity/held', { now: Math.round(res.now) * 1000 });
const lang = args.lang || profileLanguage(fixture, home);

const profile = mkdtempSync(join(tmpdir(), 'ff-marquee-'));
const mport = await freePort();
writeFileSync(join(profile, 'user.js'), [
  `user_pref("marionette.port", ${mport});`, 'user_pref("browser.shell.checkDefaultBrowser", false);',
  'user_pref("datareporting.policy.dataSubmissionEnabled", false);', 'user_pref("app.update.disabledForTesting", true);',
  'user_pref("ui.systemUsesDarkTheme", 1);', `user_pref("layout.css.devPixelsPerPx", "${CANVAS.density}");`,
  'user_pref("xpinstall.signatures.required", false);',
].join('\n'));
const ff = spawn(firefox, ['-no-remote', '-profile', profile, '-headless', '--marionette', `--window-size=${CANVAS.width * CANVAS.density},${CANVAS.height * CANVAS.density}`], { stdio: 'ignore' });

// Every marquee: its card's width, its text, the overflow it measured at setup and the one its text has now, where it
// stands, and whether a frame or a pause is pending. Read from the DOM and the element's own fields only.
const SAMPLE = `
  const ms = [];
  const walk = (r) => r.querySelectorAll('*').forEach((e) => {
    if (e.localName === 'ha-marquee-text') {
      const span = e.shadowRoot && e.shadowRoot.querySelector('.marquee-text');
      const box = e.shadowRoot && e.shadowRoot.querySelector('.marquee-container');
      const card = e.getRootNode().host?.closest?.('ha-card') || e.getRootNode().host?.getRootNode()?.host?.shadowRoot?.querySelector('ha-card');
      ms.push({
        card: card ? Math.round(card.getBoundingClientRect().width) : null,
        text: e.textContent.trim(), span: span ? span.getBoundingClientRect().width : null, box: box ? box.getBoundingClientRect().width : null, measured: e._maxOffset, now: span && box ? Math.max(0, span.offsetWidth - box.offsetWidth) : null,
        position: e._position, transform: span ? span.style.transform : null, frame: !!e._animationFrame, pause: !!e._pauseTimeout,
      });
    }
    if (e.shadowRoot) walk(e.shadowRoot);
  });
  walk(document);
  return ms;`;
const FREEZE = args['freeze-probe']
  ? `return (${pageProbe})(${JSON.stringify({ freeze: true })}, ${topLevelViewCards}).then((r) => r.marquees);`
  : `const roots = [document];
     for (let i = 0; i < roots.length; i++) for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
     for (const root of roots) for (const m of root.querySelectorAll('ha-marquee-text')) {
       if (m._animationFrame) cancelAnimationFrame(m._animationFrame);
       if (m._pauseTimeout) clearTimeout(m._pauseTimeout);
       m._animationFrame = undefined; m._pauseTimeout = undefined; m._position = 0; m._direction = 'left';
       const span = m.shadowRoot && m.shadowRoot.querySelector('.marquee-text');
       if (span) span.style.transform = 'translateX(0px)';
     }
     return true;`;

const samples = [];
const take = async (m, t, tag) => {
  try {
    const v = (await m.send('WebDriver:ExecuteScript', { script: SAMPLE, args: [] })).value;
    samples.push({ t, tag, marquees: v });
    console.log(JSON.stringify({ t, tag, marquees: v }));
  } catch (e) { samples.push({ t, tag, error: String(e).slice(0, 200) }); }
};
try {
  const m = await marionette(mport);
  await m.send('WebDriver:NewSession', { capabilities: { alwaysMatch: { acceptInsecureCerts: true }, pageLoadStrategy: 'none' } });
  await m.send('Addon:Install', { path: EXTENSION, temporary: true });
  await m.send('WebDriver:Navigate', { url: `${fake.origin}/vitro-harness/${id}?gw_dark=1${lang ? `&gw_lang=${encodeURIComponent(lang)}` : ''}` });
  const t0 = Date.now();
  let last = '';
  while (Date.now() - t0 < seconds * 1000) {
    await sleep(100);
    const t = Math.round((Date.now() - t0) / 100) / 10;
    // Only when something but the position changed, to keep the log short.
    try {
      const v = (await m.send('WebDriver:ExecuteScript', { script: SAMPLE, args: [] })).value;
      const key = JSON.stringify(v.map((x) => [x.card, x.text, x.measured, x.now]));
      if (key !== last) { last = key; samples.push({ t, tag: 'change', marquees: v }); console.log(JSON.stringify({ t, tag: 'change', marquees: v })); }
    } catch (e) { /* the page is still loading */ }
  }
  // Whether the parity extension's hold reached HA's marquee (content.js holdMarquee).
  console.log(JSON.stringify({ held: (await m.send('WebDriver:ExecuteScript', { script: "const C = customElements.get('ha-marquee-text'); const all = []; const walk = (r) => r.querySelectorAll('*').forEach((e) => { if (e.localName === 'ha-marquee-text') all.push(String(e._animate).length < 12); if (e.shadowRoot) walk(e.shadowRoot); }); walk(document); return all;", args: [] })).value }));
  await take(m, seconds, 'before freeze');
  const frozen = (await m.send('WebDriver:ExecuteScript', { script: FREEZE, args: [] })).value;
  if (args['freeze-probe']) console.log(JSON.stringify({ probe: frozen }));
  for (const wait of [0, 50, 200, 1000, 3000]) {
    await sleep(wait);
    await take(m, `freeze + ${wait} ms`, 'after freeze');
  }
  writeFileSync(join(out, 'shot.png'), Buffer.from((await m.send('WebDriver:TakeScreenshot', { full: false })).value, 'base64'));
  await m.send('Marionette:Quit', { flags: ['eForceQuit'] }).catch(() => {});
  m.close();
} finally {
  writeFileSync(join(out, 'samples.json'), JSON.stringify({ cases: ids, lang, seconds, samples }, null, 1));
  try { ff.kill(); } catch {}
  fake.child.kill();
  await sleep(1000);
  rmSync(profile, { recursive: true, force: true });
}
console.log(`firefox-marquee: ${out}`);
