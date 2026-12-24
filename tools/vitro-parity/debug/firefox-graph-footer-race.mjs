#!/usr/bin/env node
// HA's graph footers when the sections view widens late, in real Gecko with HA's own frontend (MIT).
//
// Loads one device screen's view (a `batch.json` from a device run's artifact: its cases' fixtures merged as the run
// merges them) in headless desktop Firefox at the canvas's size and 1.5x, with `Date` held at the fake's instant.
// HA's sections view lays every section out in one 150 px column until its ResizeObserver first reports
// (`_columnsController.value ?? 1`, frontend 20261125.1); with `--ro-delay <ms>` every ResizeObserver callback waits
// until that long after the page started, so the footers' history arrives first, as on a slow emulator. It logs each
// footer's [width, last point's x, viewBox, loading] whenever they change, then runs graphSettle (lib/devicepage.mjs) as
// a capture's probe (`freeze`) and prints a hash of every footer's paths and viewBox before and after, so a run with
// `--ro-delay 3000` and one without can be compared (vitro-device-parity.md, "Sensor graphs captured with 149 px
// points").
//
//   node tools/vitro-parity/debug/firefox-graph-footer-race.mjs <batch.json> [--ro-delay 3000] [--settle-every 500]
//
// `--settle-every <ms>` also runs the settle loop's probe (graphSettle without `freeze`) at that interval, as
// DeviceParityRun's readiness does.
//
// Touches: the fake HA (tools/perf/fakeha.py with fakehome.py) on 127.0.0.1 and a throwaway headless Firefox with a
// profile in the OS's temp folder (removed at the end), driven over WebDriver BiDi on 127.0.0.1:9334; both end with this process.
// FIREFOX=<path> if it isn't in its usual folder. No real HA, no device. Reads the corpus and the batch; writes nothing.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFakeServer } from '../lib/fake.mjs';
import { withGridThemes, mergeFixture, caseResources, CANVAS } from '../lib/batches.mjs';
import { graphSettle } from '../lib/devicepage.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name, dflt) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : dflt; };
if (!argv[0] || argv[0].startsWith('--')) {
  console.error('usage: firefox-graph-footer-race.mjs <batch.json> [--ro-delay <ms>] [--settle-every <ms>]');
  process.exit(2);
}
const batch = JSON.parse(readFileSync(argv[0], 'utf8'));
const roDelay = Number(opt('--ro-delay', 0));
const settleEvery = Number(opt('--settle-every', 0));
const fixture = {};
// The screen's own stylesheets: the batch's when it names them, else its cases' (one set a screen: they're in its batch
// key), which the fake lists as Lovelace resources, as the device run does.
let resources = batch.resources || [];
for (const id of batch.cases) {
  const c = JSON.parse(readFileSync(join(CORPUS, 'corpus', `${id}.json`), 'utf8'));
  if (!mergeFixture(fixture, c.fixture)) console.error(`${id}: its fixture disagrees with the screen's; left out`);
  if (!resources.length && c.resources?.length) resources = caseResources(c);
}
const fake = await startFakeServer(ROOT);
const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
const themes = { ...(home.themes || {}), themes: withGridThemes(home.themes?.themes || {}) };
const res = await fake.post('/vitro-parity/home', { ...home, themes, fixtures_dir: join(CORPUS, 'fixtures'), dashboard: { title: 'race', views: [{ ...batch.view, path: 'race' }] } });
await fake.post('/vitro-parity/case', { id: 'race', fixture, resources });
const now = Math.round(res.now * 1000);

const firefox = process.env.FIREFOX || ['C:/Program Files/Mozilla Firefox/firefox.exe', '/usr/bin/firefox', '/Applications/Firefox.app/Contents/MacOS/firefox'].find(existsSync) || 'firefox';
const profile = mkdtempSync(join(tmpdir(), 'gw-footer-race-ff-'));
writeFileSync(join(profile, 'user.js'), ['user_pref("remote.active-protocols", 1);', `user_pref("layout.css.devPixelsPerPx", "${CANVAS.density}");`].join('\n'));
const ff = spawn(firefox, ['-headless', '-profile', profile, '--remote-debugging-port', '9334'], {
  stdio: 'ignore', env: { ...process.env, MOZ_HEADLESS_WIDTH: String(CANVAS.width * CANVAS.density), MOZ_HEADLESS_HEIGHT: '4000' },
});
process.on('exit', () => { try { ff.kill(); } catch { /* gone */ } });
// Firefox stopped and its throwaway profile removed however the run ends (Windows keeps the profile's files locked
// until Firefox has exited).
// A binary that doesn't start ends in 'error', never 'exit'.
let ffError;
const ffExited = new Promise((ok) => { ff.once('exit', ok); ff.once('error', (e) => { ffError = e; ok(); }); });
async function stopFirefox() {
  try { ff.kill(); } catch { /* gone */ }
  await Promise.race([ffExited, new Promise((ok) => setTimeout(ok, 5000))]);
  try { rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 }); } catch (e) { console.error(`the Firefox profile stayed at ${profile}: ${e.message}`); }
}
let code = 0;
let ws;
try {
  for (let i = 0; i < 60 && !ws && !ffError; i++) {
    try { ws = await new Promise((ok, no) => { const w = new WebSocket('ws://127.0.0.1:9334/session'); w.onopen = () => ok(w); w.onerror = no; }); } catch { await new Promise((r) => setTimeout(r, 500)); }
  }
  if (!ws) throw new Error(`Firefox didn't start (${firefox})${ffError ? `: ${ffError.message}` : ''}`);
  let seq = 0;
  const pending = new Map();
  ws.onmessage = (m) => {
    const d = JSON.parse(m.data);
    if (d.id && pending.has(d.id)) { const [ok, no] = pending.get(d.id); pending.delete(d.id); d.type === 'error' ? no(new Error(`${d.error}: ${d.message}`)) : ok(d.result); }
  };
  const cmd = (method, params = {}) => new Promise((ok, no) => { const id = ++seq; pending.set(id, [ok, no]); ws.send(JSON.stringify({ id, method, params })); });
  await cmd('session.new', { capabilities: {} });
  const context = (await cmd('browsingContext.getTree', {})).contexts[0].context;
  await cmd('script.addPreloadScript', {
    functionDeclaration: `() => {
      const RealDate = Date; const now = ${now};
      class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
      window.Date = FixedDate;
      const t0 = performance.now(), delay = ${roDelay}, RO = window.ResizeObserver;
      if (delay) window.ResizeObserver = class extends RO { constructor(cb) { super((e, o) => { const left = delay - (performance.now() - t0); left > 0 ? setTimeout(() => cb(e, o), left) : cb(e, o); }); } };
      if (location.origin !== ${JSON.stringify(fake.origin)}) return;
      try {
        localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: ${JSON.stringify(fake.origin)}, clientId: ${JSON.stringify(fake.origin)} + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
        localStorage.setItem('dockedSidebar', '"always_hidden"');
        localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark: true }));
      } catch (e) {}
    }`,
  });
  await cmd('browsingContext.navigate', { context, url: `${fake.origin}/vitro-harness/race`, wait: 'none' });
  const evaluate = async (expression) => {
    const r = await cmd('script.evaluate', { expression, target: { context }, awaitPromise: true, resultOwnership: 'none' });
    if (r.type === 'exception') throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 400));
    return r.result.value;
  };
  const BASES = `const bases = []; const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === 'hui-graph-base') bases.push(e); if (e.shadowRoot) walk(e.shadowRoot); } }; walk(document);`;
  const read = `(() => { ${BASES} return JSON.stringify(bases.map((b) => { const xs = (b.coordinates || []).map((c) => c[0]);
    return [b.clientWidth, xs.length ? Math.round(Math.max(...xs)) : null, b._size ? b._size.width + 'x' + b._size.height : null, b.loading ? 'loading' : '']; })); })()`;
  const paths = `(() => { ${BASES} return JSON.stringify(bases.map((b) => [b.clientWidth, b.shadowRoot.querySelector('svg').getAttribute('viewBox'),
    [...b.shadowRoot.querySelectorAll('path')].map((p) => p.getAttribute('d')).join('|')])); })()`;
  let last = '';
  const t0 = Date.now();
  while (Date.now() - t0 < 15000) {
    try {
      const s = await evaluate(read);
      if (s !== last) { console.log(`${Date.now() - t0} ms`, s); last = s; }
      if (settleEvery && JSON.parse(s).length) {
        const g = JSON.parse(await evaluate(`(${graphSettle})({}).then(JSON.stringify)`));
        if (g.reset) console.log(`${Date.now() - t0} ms settle loop: ${g.reset} measured again`);
      }
    } catch { /* not up yet */ }
    await new Promise((r) => setTimeout(r, settleEvery || 40));
  }
  const hash = (x) => createHash('sha256').update(x).digest('hex').slice(0, 16);
  const before = await evaluate(paths);
  const g = JSON.parse(await evaluate(`(${graphSettle})({ freeze: true }).then(JSON.stringify)`));
  await new Promise((r) => setTimeout(r, 1500));
  const after = await evaluate(paths);
  console.log(`capture probe: ${g.reset} measured again; footers ${hash(before)} before, ${hash(after)} after`);
  console.log('after:', JSON.parse(after).map((a) => `${a[0]}:${a[1]}`).join(', '));
} catch (e) {
  console.error(e.message || e);
  code = 1;
} finally {
  try { ws?.close(); } catch { /* closed */ }
  await stopFirefox();
}
process.exit(code);
