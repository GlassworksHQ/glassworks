#!/usr/bin/env node
// What HA's graph footer (`hui-graph-base`, under a sensor card) measures and draws in real Gecko, with HA's own
// frontend: one corpus case in the device run's sections view (lib/batches.mjs: `batchView`, the grid theme, one section
// of the span asked for) at 1.5x, in desktop Firefox, which is the web engine of the panels and the device run's
// GeckoView. A way to read what the device run's emulator draws without an emulator (docs/research/vitro-device-parity.md,
// "The sensor graph's footer").
//
//   node tools/vitro-parity/graph-footer-probe.mjs sensor-graph-quiet --span 4 [--stale 135] [--out <dir>]
//
// Prints each footer's measure (the card's and footer's width and the svg's height, CSS px; `_size`; the svg's top in the card's border box, device px) after the page has loaded. With `--stale H` it
// then sets the viewBox height to H (what a measure taken at another moment leaves), and runs graphSettle
// (lib/devicepage.mjs) as the device probe does: first with `freeze` (it must leave it), then as the settle loop (it
// measures it again). Writes a screenshot of each stage to --out (default: the OS's temp folder), 1.5x, for the line's rows
// (tools/vitro-parity/shard-line-rows.py reads such strips).
//
// Touches: the fake HA (tools/perf/fakeha.py with fakehome.py) on 127.0.0.1 and a throwaway headless Firefox with a
// profile in the OS's temp folder, driven over WebDriver BiDi on 127.0.0.1:9333; both end with this process. FIREFOX=<path>
// if it isn't on the PATH or in its usual folder. No real HA, no device. Reads the corpus; writes only --out.
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFakeServer } from './lib/fake.mjs';
import { batchView, withGridThemes, CANVAS, WIDTHS } from './lib/batches.mjs';
import { graphSettle } from './lib/devicepage.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name, dflt) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : dflt; };
const caseId = argv[0];
if (!caseId || caseId.startsWith('--')) {
  console.error('usage: graph-footer-probe.mjs <case> [--span 1-4] [--stale <viewBox height>] [--out <dir>]');
  process.exit(2);
}
const span = Number(opt('--span', 4));
if (!WIDTHS.some((w) => w.span === span)) { console.error(`--span: one of ${WIDTHS.map((w) => w.span).join(', ')}`); process.exit(2); }
const stale = opt('--stale') === undefined ? null : Number(opt('--stale'));
const out = resolve(opt('--out', mkdtempSync(join(tmpdir(), 'gw-graph-footer-'))));
mkdirSync(out, { recursive: true });

const firefox = process.env.FIREFOX || ['C:/Program Files/Mozilla Firefox/firefox.exe', '/usr/bin/firefox', '/Applications/Firefox.app/Contents/MacOS/firefox'].find(existsSync) || 'firefox';

// The case as the device run draws it: its card in a section of [span] columns, in a view of that many.
const c = { id: caseId, ...JSON.parse(readFileSync(join(CORPUS, 'corpus', `${caseId}.json`), 'utf8')) };
const view = batchView(caseId, [c]);
view.sections = view.sections.filter((s) => s.column_span === span);
view.max_columns = span;
const fake = await startFakeServer(ROOT);
const home = JSON.parse(readFileSync(join(CORPUS, 'home.json'), 'utf8'));
const themes = { ...(home.themes || {}), themes: withGridThemes(home.themes?.themes || {}) };
const res = await fake.post('/vitro-parity/home', { ...home, themes, fixtures_dir: join(CORPUS, 'fixtures'), dashboard: { title: 'graph footer', views: [view] } });
await fake.post('/vitro-parity/case', { id: caseId, fixture: c.fixture });
const now = Math.round(res.now * 1000);

const profile = mkdtempSync(join(tmpdir(), 'gw-graph-footer-ff-'));
writeFileSync(join(profile, 'user.js'), [
  'user_pref("remote.active-protocols", 1);',
  `user_pref("layout.css.devPixelsPerPx", "${CANVAS.density}");`,
  'user_pref("browser.shell.checkDefaultBrowser", false);',
].join('\n'));
const ff = spawn(firefox, ['-headless', '-profile', profile, '--remote-debugging-port', '9333'], {
  stdio: 'ignore', env: { ...process.env, MOZ_HEADLESS_WIDTH: String(CANVAS.width * CANVAS.density), MOZ_HEADLESS_HEIGHT: '1400' },
});
process.on('exit', () => { try { ff.kill(); } catch { /* gone */ } });
let ws;
for (let i = 0; i < 60 && !ws; i++) {
  try { ws = await new Promise((ok, no) => { const w = new WebSocket('ws://127.0.0.1:9333/session'); w.onopen = () => ok(w); w.onerror = no; }); } catch { await new Promise((r) => setTimeout(r, 500)); }
}
if (!ws) { console.error(`Firefox didn't start (${firefox})`); process.exit(1); }
let seq = 0;
const pending = new Map();
ws.onmessage = (m) => {
  const d = JSON.parse(m.data);
  if (d.id && pending.has(d.id)) { const [ok, no] = pending.get(d.id); pending.delete(d.id); d.type === 'error' ? no(new Error(`${d.error}: ${d.message}`)) : ok(d.result); }
};
const cmd = (method, params = {}) => new Promise((ok, no) => { const id = ++seq; pending.set(id, [ok, no]); ws.send(JSON.stringify({ id, method, params })); });
await cmd('session.new', { capabilities: {} });
const context = (await cmd('browsingContext.getTree', {})).contexts[0].context;
// HA's page as the panels' extension gives it: signed in, the sidebar hidden, the clock at the fake's instant.
await cmd('script.addPreloadScript', {
  functionDeclaration: `() => {
    const RealDate = Date; const now = ${now};
    class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
    window.Date = FixedDate;
    if (location.origin !== ${JSON.stringify(fake.origin)}) return;
    try {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: ${JSON.stringify(fake.origin)}, clientId: ${JSON.stringify(fake.origin)} + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
      localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark: true }));
    } catch (e) {}
  }`,
});
await cmd('browsingContext.navigate', { context, url: `${fake.origin}/vitro-harness/${caseId}`, wait: 'none' });
const evaluate = async (expression) => {
  const r = await cmd('script.evaluate', { expression, target: { context }, awaitPromise: true, resultOwnership: 'none' });
  if (r.type === 'exception') throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 400));
  return r.result.value;
};
const read = `(() => {
  const bases = [];
  const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === 'hui-graph-base') bases.push(e); if (e.shadowRoot) walk(e.shadowRoot); } };
  walk(document);
  return JSON.stringify(bases.map((b) => { const r = b.shadowRoot.querySelector('svg').getBoundingClientRect(); const f = b.getRootNode().host.getBoundingClientRect();
    let card = b; while (card && card.localName !== 'ha-card') card = card.parentNode && (card.parentNode.host || card.parentNode);
    const c = card.getBoundingClientRect();
    return { cardWidth: +c.width.toFixed(3), footerWidth: +f.width.toFixed(3), size: b._size && [b._size.width, b._size.height], svgHeight: +r.height.toFixed(3), svgTopInCardDevicePx: +((r.top - c.top) * ${CANVAS.density}).toFixed(2) }; }));
})()`;
const shot = async (name) => {
  const s = await cmd('browsingContext.captureScreenshot', { context, origin: 'viewport' });
  const file = join(out, `${caseId}-span${span}-${name}.png`);
  writeFileSync(file, Buffer.from(s.data, 'base64'));
  console.log(`  ${file}`);
};
// The page is done when its footers have drawn (the history arrived).
for (let i = 0; i < 60; i++) {
  await new Promise((r) => setTimeout(r, 500));
  try { if (JSON.parse(await evaluate(read)).length) break; } catch { /* not up yet */ }
}
await new Promise((r) => setTimeout(r, 1500));
console.log('as loaded:', await evaluate(read));
await shot('loaded');
if (stale !== null) {
  await evaluate(`(() => { const bases = []; const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === 'hui-graph-base') bases.push(e); if (e.shadowRoot) walk(e.shadowRoot); } }; walk(document);
    for (const b of bases) { b._size = { width: b.clientWidth, height: ${stale} }; b.requestUpdate(); } return 1; })()`);
  await new Promise((r) => setTimeout(r, 800));
  console.log(`viewBox height ${stale}:`, await evaluate(read));
  await shot('stale');
  console.log('graphSettle, freeze:', await evaluate(`(${graphSettle})({ freeze: true }).then(JSON.stringify)`));
  console.log('graphSettle:', await evaluate(`(${graphSettle})({}).then(JSON.stringify)`));
  console.log('after:', await evaluate(read));
  await shot('settled');
  console.log('graphSettle again:', await evaluate(`(${graphSettle})({}).then(JSON.stringify)`));
}
process.exit(0);
