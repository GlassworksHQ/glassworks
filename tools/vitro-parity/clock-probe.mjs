#!/usr/bin/env node
// What HA's real frontend draws for one corpus case in desktop Firefox when the page's clock is held, as the device run's
// parity extension holds it (`holdClock`), against a clock that runs from the same instant and one that moves 1 ms on
// each read. Found the history graph's stub at the plot's edge (docs/research/vitro-device-parity.md, "Batch 6's three
// regressions"): HA's chart reads "now - 6 h" for its history request and again for its x-axis' minimum, and a clock that
// stands still makes those the same millisecond.
//
//   node tools/vitro-parity/clock-probe.mjs s-history-graph-hours_to_show-6 --span 4 --clock held|live|mono [--out <dir>]
//   REDUCED=1  prefers-reduced-motion on, as the emulator has it (HA's charts then draw with no animation)
//   LIGHT=1    HA's light theme       FREEZE=1  the extension's island freeze loop on HA's page too
//
// Prints each ha-chart-base's x-axis `min` and the first points of its series, and writes a screenshot to --out
// (default ./out). PYTHON=<python with jinja2 and tzdata> if `python3` isn't it.
//
// Touches: the fake HA (tools/perf/fakeha.py with fakehome.py) on 127.0.0.1 and a throwaway headless Firefox with a profile
// in the OS's temp folder, driven over WebDriver BiDi on 127.0.0.1:9333; both end with this process. FIREFOX=<path> if it
// isn't in its usual folder. No real HA, no device. Reads the corpus; writes only --out.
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
const out = resolve(opt('--out', 'out')); const clock = opt('--clock','held');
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
  ...(process.env.REDUCED ? ['user_pref("ui.prefersReducedMotion", 1);'] : []),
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
const FREEZE_SRC = `(() => {
  const freeze = () => {
    const roots = [document];
    for (let i = 0; i < roots.length; i++) for (const el of roots[i].querySelectorAll('*')) if (el.shadowRoot) roots.push(el.shadowRoot);
    const seen = new Set();
    for (const root of roots) {
      for (const a of root.getAnimations ? root.getAnimations() : []) {
        if (seen.has(a)) continue; seen.add(a);
        try { const t = a.effect && a.effect.getComputedTiming(); if (t && t.iterations === Infinity) a.cancel(); else a.finish(); } catch (e) {}
      }
    }
  };
  const frame = () => { freeze(); requestAnimationFrame(frame); };
  requestAnimationFrame(frame);
})();`;
await cmd('script.addPreloadScript', {
  functionDeclaration: `() => {
    const RealDate = Date; const now = ${now};
    const clock = ${JSON.stringify(clock)}; const t0 = RealDate.now(); let reads = 0; window.__reads = () => reads; const cur = () => clock === 'held' ? now : clock === 'mono' ? now + Math.min(reads++, 999) : now + (RealDate.now() - t0);
    class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(cur()); } static now() { return cur(); } }
    window.Date = FixedDate;
    ${process.env.FREEZE ? 'if (document.readyState) ' + FREEZE_SRC : ''}
    if (location.origin !== ${JSON.stringify(fake.origin)}) return;
    try {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: ${JSON.stringify(fake.origin)}, clientId: ${JSON.stringify(fake.origin)} + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
      localStorage.setItem('selectedTheme', JSON.stringify({ theme: 'default', dark: ${process.env.LIGHT ? 'false' : 'true'} }));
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
  console.log(await evaluate(`(() => {
  const found = []; const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === 'ha-chart-base') found.push(e); if (e.shadowRoot) walk(e.shadowRoot); } }; walk(document);
  return JSON.stringify(found.map((c) => { const o = c.chart && c.chart.getOption(); if (!o) return null;
    return { reads: window.__reads && window.__reads(), now: Date.now(), xmin: o.xAxis[0].min, xmax: o.xAxis[0].max, series: o.series.map((s) => ({ n: s.name, step: s.step, first: (s.data || []).slice(0, 4), count: (s.data || []).length })) }; }));
})()`));
const s = await cmd('browsingContext.captureScreenshot', { context, origin: 'viewport' });
  const file = join(out, `${caseId}-span${span}-${name}.png`);
  writeFileSync(file, Buffer.from(s.data, 'base64'));
  console.log(`  ${file}`);
};

await new Promise((r) => setTimeout(r, 9000));
console.log(await evaluate(`(() => {
  const found = []; const walk = (r) => { for (const e of r.querySelectorAll('*')) { if (e.localName === 'ha-chart-base') found.push(e); if (e.shadowRoot) walk(e.shadowRoot); } }; walk(document);
  return JSON.stringify(found.map((c) => { const o = c.chart && c.chart.getOption(); if (!o) return null;
    return { reads: window.__reads && window.__reads(), now: Date.now(), xmin: o.xAxis[0].min, xmax: o.xAxis[0].max, series: o.series.map((s) => ({ n: s.name, step: s.step, first: (s.data || []).slice(0, 4), count: (s.data || []).length })) }; }));
})()`));
const s = await cmd('browsingContext.captureScreenshot', { context, origin: 'viewport' });
const file = join(out, `${caseId}-${clock}${process.env.REDUCED ? '-rm' : ''}${process.env.LIGHT ? '-light' : ''}${process.env.FREEZE ? '-fz' : ''}.png`);
writeFileSync(file, Buffer.from(s.data, 'base64'));
console.log(file);
process.exit(0);
