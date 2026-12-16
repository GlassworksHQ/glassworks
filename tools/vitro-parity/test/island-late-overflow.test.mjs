// An island card that runs past the bottom of its fixed grid slot late (a chart's legend drawn after the settle's last
// recheck, #1443): the page's own size reporting (island/island-bridge.js, from `VITRO_COVER_RECHECK_MS` to the end of
// wireResize), run in Node against a fake mount, card, ResizeObserver and clock. A fixed slot's #mount never resizes,
// so the page watches the card's own boxes too, and a box that grows inside the card is measured then, not at the
// card's next update. Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const PAGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const start = PAGE.indexOf('const VITRO_COVER_RECHECK_MS');
const end = PAGE.indexOf("// stack-in-card 0.2.0's style");
assert.ok(start > 0 && end > start, 'the resize functions are where this test looks for them');
const SOURCE = PAGE.slice(start, end);

function clock() {
  let t = 0;
  let id = 0;
  const timers = new Map();
  return {
    now: () => t,
    pending: () => timers.size,
    setTimeout: (fn, ms) => { timers.set(++id, { at: t + (ms || 0), fn }); return id; },
    clearTimeout: (i) => timers.delete(i),
    advance(ms) {
      const until = t + ms;
      for (;;) {
        const due = [...timers.entries()].filter(([, v]) => v.at <= until).sort((a, b) => a[1].at - b[1].at)[0];
        if (!due) break;
        timers.delete(due[0]);
        t = due[1].at;
        due[1].fn();
      }
      t = until;
    },
  };
}

/** A settled card in a fixed 504 px slot: its ha-card holds a header and a chart; [over] is how far it runs below. */
function page({ fill = false } = {}) {
  const state = { over: 0 };
  const el = (name) => ({ name, nodeType: 1, getBoundingClientRect: () => ({ left: 0, top: 0, width: 300, height: 504 }) });
  const mount = { ...el('mount'), style: {} };
  const header = el('header');
  const chart = el('chart');
  const haCard = { ...el('ha-card'), children: [header, chart] };
  const cardEl = { ...el('card'), shadowRoot: { querySelector: (sel) => (sel === 'ha-card' ? haCard : null), children: [haCard] } };
  const observers = [];
  const holders = new Map();
  const events = new Map();
  const sent = [];
  const c = clock();
  const ctx = vm.createContext({
    window: { addEventListener: (name, fn) => events.set(name, fn) },
    MutationObserver: class {
      constructor(cb) { this.cb = cb; }
      observe(target, options) {
        assert.deepEqual({ ...options }, { childList: true });
        holders.set(target, this);
      }
      disconnect() { holders.clear(); }
    },
    vitroSlotVar: () => {},
    document: { documentElement: { nodeType: 1 }, dir: 'ltr', getElementById: (id) => (id === 'mount' ? mount : null) },
    getComputedStyle: () => null,
    ResizeObserver: class {
      constructor(cb) { this.cb = cb; this.targets = new Set(); observers.push(this); }
      observe(t) { this.targets.add(t); }
      unobserve(t) { this.targets.delete(t); }
    },
    performance: { now: c.now },
    setTimeout: c.setTimeout,
    clearTimeout: c.clearTimeout,
    VITRO_FILL: fill,
    cardEl,
    cardSettled: true,
    wantMinContent: false,
    resizeWired: false,
    resizeNow: null,
    resizeMeasure: null,
    sendBridge: (m) => sent.push(JSON.parse(JSON.stringify(m))),
    // The size report goes out only on an open bridge (sendIfOpen): this page's is always open.
    sendIfOpen: (m) => { sent.push(JSON.parse(JSON.stringify(m))); return true; },
    vitroMinContentWidth: () => -1,
    vitroOverflowEnd: () => 0,
    vitroOverflowBottom: (m, fixed) => (fixed ? state.over : 0),
    VITRO_LAYOUT: 'grid',
    vitroSlotFixed: true,
    vitroPinMount: () => {},
    // island-overflow.js's: whether the card is held at its width, waiting for the panel's answer (none here).
    vitroMountPinned: false,
  });
  ctx.window.ResizeObserver = ctx.ResizeObserver;
  ctx.window.MutationObserver = ctx.MutationObserver;
  vm.runInContext(SOURCE, ctx);
  vm.runInContext('wireResize()', ctx);
  c.advance(50);
  const observer = observers[0];
  // Run the bridge's grid branch with the same resize state as wireResize.
  const gridStart = PAGE.indexOf("if (m.type === 'grid') {");
  const gridEnd = PAGE.indexOf("} else if (m.type === 'config'", gridStart);
  assert.ok(gridStart > 0 && gridEnd > gridStart);
  const receive = vm.runInContext('(m) => { ' + PAGE.slice(gridStart, gridEnd) + '}}', ctx);
  return {
    grid: (height) => receive({ type: 'grid', height }),
    changed: (holder) => holders.get(holder)?.cb([{ type: 'childList', target: holder }]),
    watched: () => [...holders.keys()],
    hide: () => events.get('pagehide')?.({ persisted: false }),
    sent, state, observer, haCard, chart, header, mount, cardEl, clock: c, ctx,
    /** [box] resized: the observer fires only if it watches it, as a browser's does. */
    grew(box) {
      if (observer && observer.targets.has(box)) observer.cb([{ target: box }]);
      c.advance(50);
    },
  };
}

const bottoms = (sent) => sent.filter((m) => m.type === 'resize').map((m) => m.overflowBottom);

test("the page watches the card's own boxes besides #mount", () => {
  const p = page();
  assert.deepEqual([...p.observer.targets].map((t) => t.name).sort(), ['card', 'chart', 'ha-card', 'header', 'mount']);
});

test('a legend that grows inside a fixed slot long after the card settled is measured then (#1443)', () => {
  const p = page();
  assert.deepEqual(bottoms(p.sent), [0]);
  // Ten seconds on, past the settle's rechecks at 0.5, 1.5 and 4 s: the chart's legend appears, #mount stays 504 px.
  p.clock.advance(10_000);
  p.state.over = 38;
  p.clock.advance(1000);
  assert.deepEqual(bottoms(p.sent), [0], "#mount doesn't resize, and nothing else is due: no report yet");
  p.grew(p.chart);
  assert.deepEqual(bottoms(p.sent), [0, 38]);
});

test('a box the card drew anew is watched from the next report, and one it dropped no longer', () => {
  const p = page();
  const legend = { name: 'legend', nodeType: 1 };
  p.haCard.children = [p.header, legend];
  // The card's next update reports its size (resizeMeasure), which picks up the boxes it has now.
  p.state.over = 12;
  vm.runInContext('resizeMeasure()', p.ctx);
  assert.deepEqual([...p.observer.targets].map((t) => t.name).sort(), ['card', 'ha-card', 'header', 'legend', 'mount']);
  assert.deepEqual(bottoms(p.sent), [0, 12]);
  p.state.over = 30;
  p.grew(legend);
  assert.deepEqual(bottoms(p.sent), [0, 12, 30]);
  p.grew(p.chart);
  assert.deepEqual(bottoms(p.sent), [0, 12, 30], 'the dropped chart is no longer watched');
});

test('a full-screen island watches #mount only', () => {
  const p = page({ fill: true });
  assert.deepEqual([...p.observer.targets].map((t) => t.name), ['mount']);
});

test('a new legend added at 10 s reports overflow without resizing any existing box', () => {
  const p = page();
  p.clock.advance(10_000);
  const legend = { name: 'legend', nodeType: 1 };
  p.haCard.children.push(legend);
  p.state.over = 38;
  p.changed(p.haCard);
  p.clock.advance(20);
  p.changed(p.haCard);
  p.clock.advance(30);
  assert.deepEqual(bottoms(p.sent), [0], 'both changes share the pending resize');
  p.clock.advance(20);
  assert.deepEqual(bottoms(p.sent), [0, 38]);
  p.state.over = 50;
  p.grew(legend);
  assert.deepEqual(bottoms(p.sent), [0, 38, 50]);
  p.haCard.children.pop();
  p.state.over = 0;
  p.changed(p.haCard);
  p.clock.advance(50);
  assert.deepEqual(bottoms(p.sent), [0, 38, 50, 0]);
  assert.ok(!p.observer.targets.has(legend));
});

test('only direct children of the active holder are watched, until page teardown', () => {
  const p = page();
  assert.deepEqual(p.watched(), [p.haCard]);
  assert.deepEqual(page({ fill: true }).watched(), []);
  p.cardEl.shadowRoot.querySelector = () => null;
  p.grew(p.cardEl);
  assert.deepEqual(p.watched(), [p.cardEl.shadowRoot]);
  p.hide();
  assert.deepEqual(p.watched(), []);
});

test('fixed to auto to fixed inside 10 ms re-announces the same overflow just once', () => {
  const p = page();
  p.state.over = 38;
  p.grew(p.chart);
  p.grid(null);
  p.clock.advance(10);
  p.grid(504);
  p.clock.advance(40);
  assert.deepEqual(bottoms(p.sent), [0, 38], 'no intermediate auto report');
  p.clock.advance(10);
  assert.deepEqual(bottoms(p.sent), [0, 38, 38], 'native forgot its below-overflow at auto');
  p.grid(504);
  p.clock.advance(200);
  assert.deepEqual(bottoms(p.sent), [0, 38, 38], 'an identical reply must not trigger another report');
});

test('continuous child changes share one timer and report the latest overflow within 250 ms', () => {
  const p = page();
  for (const offset of [0, 100]) {
    for (let i = 0; i <= 12; i++) {
      if (i) p.clock.advance(20);
      p.state.over = offset + i;
      p.changed(p.haCard);
      assert.equal(p.clock.pending(), 1);
    }
    p.clock.advance(10);
    assert.equal(bottoms(p.sent).at(-1), offset + 12);
    assert.equal(p.clock.pending(), 0);
  }
  assert.deepEqual(bottoms(p.sent), [0, 12, 112]);
});
