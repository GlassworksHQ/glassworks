#!/usr/bin/env node
// What decides where Home Assistant puts each card (#1046, #1047, #1042), read from HA's real frontend, served by the
// parity harness's fake HA (tools/perf/fakeha.py with fakehome.py, on 127.0.0.1) with every pinned community card as a
// Lovelace resource:
//
//   node tools/vitro-parity/layout-probe.mjs <case.json> [--frame s1] [--json]   # one case, as HA lays it out
//   node tools/vitro-parity/layout-probe.mjs --all                               # every case: writes layout.json
//
// One case: opens the case's view and prints every card on it (every `hui-card`, inside stacks and grids too) with
// its first `getCardSize()` answer (what a layout placed it by), the one it gives once drawn, its `getGridOptions()`
// after hui-card merges the config's own, and where HA drew it. HA's masonry view asks each card once as it deals the
// cards, before they're on the page, and `computeCardSize` takes 1 from a card that doesn't answer within 500 ms: a
// custom card whose script hasn't loaded yet weighs 1 then, so a first answer can depend on timing.
//
// `--all`: one page, once every card script has loaded, then for each card config in the corpus (in each case's
// views and cards, inside containers too) a new `hui-card` given the case's states (from its reference) and the
// config, put on the page (off screen) until it has settled, and then asked for its `getCardSize()` and
// `getGridOptions()`: HA's settled answers, which every layout pass after HA's first gets. A container passes `hass`
// to its cards only once it's on the page (hui-stack-card's `update`, stack-in-card's render), so on HA's very first
// pass a card inside one answers without a state object (a Mushroom light weighs no controls), and any later pass (a
// card's `card-updated`: a custom card defined late, a config change) places the view by the settled answers. Vitro
// models the settled layout. It writes the corpus's `layout.json`, which HaLayoutAnswersTest checks Vitro's ports
// (HaCardSize, HaGridSize) against. Run it again after a frontend, card pin or corpus change.
//
// Touches: a fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium. Reads the pinned cards from
// ~/.cache/glassworks-perf (downloads them on first use). Writes nothing but `layout.json` with `--all`. No real HA,
// no device.
import { launch } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';
import { execFileSync } from 'node:child_process';
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const argv = process.argv.slice(2);
const opt = (name) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : undefined; };
const all = argv.includes('--all');
const workersArg = opt('--workers');
const workers = workersArg ? Math.max(1, parseInt(workersArg, 10) || 1) : 5;
if (!all && (!argv[0] || argv[0].startsWith('--'))) {
  console.error('usage: layout-probe.mjs <case.json> [--frame s1] [--json] | --all [--frame s1] [--workers N]');
  process.exit(2);
}
const frame = JSON.parse(readFileSync(join(CORPUS, 'frames.json'), 'utf8')).frames.find((f) => f.id === (opt('--frame') || 's1'));
const load = (file) => ({ id: file.replace(/^.*\//, '').replace(/\.json$/, ''), ...JSON.parse(readFileSync(file, 'utf8')) });
const cases = all
  ? readdirSync(join(CORPUS, 'corpus')).filter((f) => f.endsWith('.json')).sort().map((f) => load(join(CORPUS, 'corpus', f))).filter((c) => !c.dashboard)
  : [load(argv[0])];
// A card case sits in a one-card sections view, as the capture shows it; a view case is its view.
const viewOf = (c) => c.view_config
  ? { ...c.view_config, path: c.id }
  : { title: c.id, path: c.id, type: 'sections', max_columns: 4, sections: [{ type: 'grid', ...(c.span ? { column_span: c.span } : {}), cards: [c.card] }] };
const first = all ? cases.find((c) => c.id === 'r-wall-panel') || cases[0] : cases[0];
// Every case's custom:button-card templates, at the top of the dashboard as the capture puts them: a card that names
// one is otherwise an error card on HA's page, and a stack of them answers as error cards do.
const templates = {};
for (const c of cases) {
  for (const [name, t] of Object.entries(c.button_card_templates || {})) {
    if (name in templates && JSON.stringify(templates[name]) !== JSON.stringify(t)) {
      console.error(`${c.id}: button-card template ${name} is defined differently by another case`);
      process.exit(1);
    }
    templates[name] = t;
  }
}
const { origin, home, now, stop } = await startFake(ROOT, CORPUS, { views: [viewOf(first)], fixture: first.fixture, id: first.id, templates });

let browser;
try {
browser = await launch();
const ctx = await browser.newContext({
  viewport: { width: frame.width, height: frame.height }, deviceScaleFactor: frame.density, hasTouch: frame.input === 'touch',
  colorScheme: first.dark === false ? 'light' : 'dark', timezoneId: home.config.time_zone, locale: 'en-US',
});
await ctx.addInitScript(([origin, now]) => {
  const RealDate = Date;
  class FixedDate extends RealDate { constructor(...a) { if (a.length) super(...a); else super(now); } static now() { return now; } }
  window.Date = FixedDate;
  localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: RealDate.now() + 1e12, refresh_token: 'x' }));
  localStorage.setItem('dockedSidebar', '"always_hidden"');
  // Every card's first getCardSize() answer, which is what a layout placed it by.
  customElements.whenDefined('hui-card').then(() => {
    const proto = customElements.get('hui-card').prototype;
    const ask = proto.getCardSize;
    proto.getCardSize = function () {
      const answer = ask.call(this);
      // As computeCardSize takes it: the answer within 500 ms, else (or if it fails) 1.
      if (!this.__gwFirstSize) {
        this.__gwFirstSize = Promise.race([Promise.resolve(answer), new Promise((ok) => setTimeout(() => ok(1), 500))]).catch(() => 1);
      }
      return answer;
    };
  });
}, [origin, now]);

const openReadyPage = async () => {
  const p = await ctx.newPage();
  await p.goto(`${origin}/vitro-harness/${first.id}`, { waitUntil: 'load' });
  await p.waitForTimeout(8000);
  return p;
};

if (all) {
  // Every config in each case, with where it sits: the case's own cards, the cards in its views and sections, and
  // the cards inside containers (`cards`, `card`, `elements` aren't cards).
  const configs = (c) => {
    const out = [];
    const card = (cfg, depth) => {
      if (!cfg || typeof cfg !== 'object' || typeof cfg.type !== 'string') return;
      out.push({ config: cfg, depth });
      for (const k of cfg.cards || []) card(k, depth + 1);
      if (cfg.card && typeof cfg.card === 'object') card(cfg.card, depth + 1);
    };
    if (c.card) card(c.card, 0);
    const v = c.view_config;
    if (v) {
      for (const k of v.cards || []) card(k, 0);
      for (const sec of v.sections || []) for (const k of sec.cards || []) card(k, 0);
    }
    return out;
  };
  // The states HA's page held for the case (its reference, any frame's), as hass.states holds them.
  const statesOf = (c) => {
    for (const f of ['s1', 'tablet', 'mirror']) {
      try {
        const st = JSON.parse(readFileSync(join(CORPUS, 'refs', f, `${c.id}.json`), 'utf8')).states || {};
        return Object.fromEntries(Object.entries(st).map(([id, e]) => [id, {
          entity_id: id, state: e.s, attributes: e.a || {}, context: { id: '', parent_id: null, user_id: null },
          last_changed: new Date((e.lc ?? 0) * 1000).toISOString(), last_updated: new Date((e.lu ?? e.lc ?? 0) * 1000).toISOString(),
        }]));
      } catch (e) {
        // A frame without the case's reference: try the next. A reference that can't be read or parsed stops the run.
        if (e.code !== 'ENOENT') throw new Error(`refs/${f}/${c.id}.json: ${e.message}`);
      }
    }
    return null;
  };
  const jobs = cases.map((c) => ({ case: c.id, states: statesOf(c), cards: configs(c) })).filter((j) => j.states && j.cards.length);
  const pageCount = Math.min(workers, Math.max(1, jobs.length));
  const pages = await Promise.all(Array.from({ length: pageCount }, openReadyPage));
  const slices = Array.from({ length: pageCount }, () => []);
  jobs.forEach((job, index) => slices[index % pageCount].push({ index, job }));
  const perJob = new Array(jobs.length);
  await Promise.all(pages.map(async (page, wi) => {
    const batch = slices[wi];
    const results = await page.evaluate(async (items) => {
      const root = document.querySelector('home-assistant');
      const base = root.hass;
      const out = [];
      // Where the cards settle: on the page, off screen, a masonry column wide, inside HA's root, whose contexts (the
      // states, the formatters, the theme) the newer cards wait for before their first update.
      const host = document.createElement('div');
      host.style.cssText = 'position:absolute;left:-20000px;top:0;width:500px';
      (root.shadowRoot || root).appendChild(host);
      const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
      const frames = () => new Promise((ok) => requestAnimationFrame(() => requestAnimationFrame(ok)));
      const ask = async (card) => {
        try { return await Promise.race([Promise.resolve(card.getCardSize()), new Promise((ok) => setTimeout(() => ok('timeout'), 2000))]); } catch { return 'throws'; }
      };
      for (const { index, job } of items) {
        // The page's own states become the case's (HA's root `_updateHass`, which also feeds the contexts that cards
        // like the alarm panel read their entity from, `@consumeEntityState`), and each card gets that hass.
        if (typeof root._updateHass === 'function') root._updateHass({ states: job.states });
        const hass = typeof root._updateHass === 'function' ? root.hass : { ...base, states: job.states };
        // As hui-view makes a view's card: hass first, then the config; then on the page, where its containers pass
        // hass on to their cards.
        const made = job.cards.map(({ config, depth }) => {
          const card = document.createElement('hui-card');
          card.hass = hass;
          card.config = config;
          card.load();
          host.appendChild(card);
          return { card, config, depth };
        });
        await frames();
        await sleep(50);
        const settled = await Promise.all(made.map(async ({ card, config, depth }) => {
          // Settled: the same answer twice, 100 ms apart (up to 2 s).
          let size = await ask(card);
          for (let i = 0; i < 20; i++) {
            await sleep(100);
            const again = await ask(card);
            if (again === size) break;
            size = again;
          }
          let grid;
          try { grid = card.getGridOptions(); } catch { grid = 'throws'; }
          const tag = card.firstElementChild?.localName ?? card.shadowRoot?.firstElementChild?.localName ?? null;
          return { case: job.case, depth, tag, config, size, grid };
        }));
        out.push({ index, settled });
        host.replaceChildren();
      }
      host.remove();
      if (typeof root._updateHass === 'function') root._updateHass({ states: base.states });
      return out;
    }, batch);
    for (const { index, settled } of results) perJob[index] = settled;
    await page.close();
  }));
  const answers = perJob.flat();
  const jobByCase = new Map(jobs.map((j) => [j.case, j]));
  // One entry per config and states (cases repeat configs; the same config with other states may answer otherwise).
  const seen = new Map();
  for (const a of answers) {
    if (typeof a.size !== 'number' || typeof a.grid !== 'object' || a.tag === 'hui-error-card') continue;
    const key = JSON.stringify([a.config, jobByCase.get(a.case).states]);
    if (!seen.has(key)) seen.set(key, { case: a.case, tag: a.tag, config: a.config, size: a.size, grid: a.grid });
  }
  const out = {
    _comment: "What Home Assistant's frontend answers for each card config in the corpus once the card has settled on the page (getCardSize, getGridOptions), as every layout pass after HA's first asks it, with the case's states and the pinned cards: tools/vitro-parity/layout-probe.mjs --all writes it, HaLayoutAnswersTest checks Vitro's ports against it.",
    // The frontend the fake served: the harness's pin (frontend_pin.py, GW_VITRO_PARITY_HA selects another release).
    frontend: execFileSync(process.env.PYTHON || 'python3', [join(ROOT, 'tools', 'vitro-parity', 'frontend_pin.py'), '--version'], { encoding: 'utf8' }).trim(),
    cards: [...seen.values()],
  };
  writeFileSync(join(CORPUS, 'layout.json'), JSON.stringify(out, null, 1) + '\n');
  console.log(`layout.json: ${out.cards.length} answers from ${jobs.length} cases (${answers.length - out.cards.length} repeated, errors or timeouts left out)`);
} else {
  const page = await openReadyPage();
  const r = await page.evaluate(async () => {
    const els = [];
    const walk = (r) => r.querySelectorAll('*').forEach((e) => { els.push(e); if (e.shadowRoot) walk(e.shadowRoot); });
    walk(document);
    const view = els.find((e) => ['hui-masonry-view', 'hui-sections-view', 'hui-panel-view', 'hui-sidebar-view'].includes(e.localName));
    const depth = (el) => { let d = 0; for (let p = el.parentNode || el.host; p; p = p.parentNode || p.host) if (p.localName === 'hui-card') d++; return d; };
    const out = [];
    for (const el of els) {
      if (el.localName !== 'hui-card' || !el.config) continue;
      const inner = el.firstElementChild || el.shadowRoot?.firstElementChild;
      const b = el.getBoundingClientRect();
      // The first answer (null: no layout asked this card), then the one it gives once drawn.
      let first = null;
      let size = null;
      try { first = el.__gwFirstSize ? await Promise.race([el.__gwFirstSize, new Promise((ok) => setTimeout(() => ok('timeout'), 600))]) : null; } catch { first = 'throws'; }
      try { size = await Promise.race([el.getCardSize(), new Promise((ok) => setTimeout(() => ok('timeout'), 600))]); } catch { size = 'throws'; }
      let grid = null;
      try { grid = el.getGridOptions(); } catch { grid = 'throws'; }
      out.push({ tag: inner?.localName ?? null, depth: depth(el), config: el.config, size, first, grid, box: [b.x, b.y, b.width, b.height].map((v) => Math.round(v * 10) / 10) });
    }
    return { view: view?.localName ?? null, cards: out };
  });
  if (argv.includes('--json')) {
    console.log(JSON.stringify(r, null, 1));
  } else {
    console.log(`${first.id} on ${frame.id} (${r.view}):`);
    for (const k of r.cards) {
      console.log(`${'  '.repeat(k.depth + 1)}${k.tag}  size=${JSON.stringify(k.size)}  first=${JSON.stringify(k.first)}  grid=${JSON.stringify(k.grid)}  box=${k.box.join(',')}`);
    }
  }
}
} finally {
  if (browser) await browser.close();
  stop();
}
process.exit(0);
