// The island width loop (#1721), run in Node on virtual time: island-overflow.js and the bridge's own `overflow`
// message (island-bridge.js connectBridge), a page that reports its card's overflow as wireResize does, and a panel that
// widens the page's view as WebIslandCardView.applyOverflow does and answers as WebIslandBridge.overflowMessage writes.
//
// On a loaded panel the page's viewport takes its new width late. While the card followed the viewport
// (`calc(100% - end)`), an answer applied against the old one laid a 150 px card out at 135 or 165 px, the card's
// overflow changed with its width (mini-media-player switches layout), the panel resized the view again, and the island
// never went still: CI drew the w150 cards at the page view's 165 px. The card now takes the island's width from the
// answer (`card`), whatever the viewport. Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const ISLAND = join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island');
const OVERFLOW = readFileSync(join(ISLAND, 'island-overflow.js'), 'utf8');
const BRIDGE = readFileSync(join(ISLAND, 'island-bridge.js'), 'utf8');
const bStart = BRIDGE.indexOf('function connectBridge() {');
const bEnd = BRIDGE.indexOf('\n}\n', bStart) + 3;
assert.ok(bStart > 0 && bEnd > bStart, 'connectBridge is where this test looks for it');

const ISLAND_CSS = 150;

/**
 * mini-media-player's overflow at a card width, CSS px: its volume slider runs 15 px past a 150 px card, 30 past a
 * narrower one, and nothing past a card as wide as the 165 px view (its wider layout fits).
 */
const overflowAt = (w) => (w <= 140 ? 30 : w < 160 ? 15 : 0);

/**
 * A page and its panel over [ms] of virtual time, the page's viewport taking a new view width [lateMs] after the panel
 * set it. Returns the card's widths as the page laid it out, each change once, and the reports the page sent.
 */
function run({ lateMs, ms = 20_000 }) {
  let now = 0;
  const timers = [];
  const setTimeout = (fn, at) => { timers.push({ at: now + (at || 0), fn }); return timers.length; };
  const clearTimeout = (id) => { if (timers[id - 1]) timers[id - 1].fn = null; };
  const page = { viewport: ISLAND_CSS };
  const resizeListeners = [];
  const resolveWidth = (style) => {
    if (!style) return page.viewport;
    const px = /^([\d.]+)px$/.exec(style);
    if (px) return Number(px[1]);
    const calc = /^calc\(100% - ([\d.]+)px\)$/.exec(style);
    if (calc) return page.viewport - Number(calc[1]);
    throw new Error('a width this test doesn\'t lay out: ' + style);
  };
  const mount = { style: {}, getBoundingClientRect: () => ({ width: resolveWidth(mount.style.width) }) };
  const sockets = [];
  const ctx = vm.createContext({
    document: { documentElement: { getBoundingClientRect: () => ({ width: page.viewport }) }, getElementById: (id) => (id === 'mount' ? mount : null) },
    window: { addEventListener: (type, fn) => { if (type === 'resize') resizeListeners.push(fn); } },
    location: { protocol: 'http:', host: '127.0.0.1:1' },
    VITRO_BASE: '', __VITRO_FILL_slotId__: 'slot',
    WebSocket: class { constructor(url) { this.url = url; sockets.push(this); } send() {} },
    setTimeout, clearTimeout, Number, Math, JSON, String,
  });
  vm.runInContext(OVERFLOW + '\nvar sock = null;\n' + BRIDGE.slice(bStart, bEnd), ctx);
  ctx.connectBridge();

  // The panel (WebIslandCardView): the page view reaches the reported overflow past the 150 px island, and every
  // report that pinned or changed it is answered, as overflowMessage writes it, a few ms later over the bridge.
  let viewEnd = 0;
  const reports = [];
  const panel = (end) => {
    reports.push(end);
    viewEnd = end;
    const view = ISLAND_CSS + end;
    setTimeout(() => { page.viewport = view; resizeListeners.forEach((fn) => fn()); check(); }, lateMs);
    const answer = { type: 'overflow', end, view, card: ISLAND_CSS };
    setTimeout(() => { sockets[0].onmessage({ data: JSON.stringify(answer) + '\n' }); check(); }, 5);
  };

  // The page (island-bridge.js wireResize): its resize observer measures 50 ms after the card's box changes, and a new
  // overflow pins the card at its width and goes to the panel.
  const widths = [];
  let lastEnd = 0;
  let measure = null;
  const report = () => {
    measure = null;
    const end = overflowAt(mount.getBoundingClientRect().width);
    if (end === lastEnd) return;
    lastEnd = end;
    ctx.vitroPinMount(mount);
    panel(end);
  };
  const check = () => {
    const w = mount.getBoundingClientRect().width;
    if (widths.at(-1) !== w) {
      widths.push(w);
      if (!measure) measure = setTimeout(report, 50);
    }
  };
  check();
  while (now <= ms) {
    const due = timers.filter((x) => x.fn && x.at <= now);
    // The page lays out after each task: its resize observer sees the card's box as it is then.
    for (const x of due) { const f = x.fn; x.fn = null; f(); check(); }
    now += 5;
  }
  return { widths, reports, viewEnd, style: mount.style.width };
}

for (const lateMs of [0, 300, 1500, 3000]) {
  test(`a 150 px island's card stays 150 px when its viewport comes ${lateMs} ms late (#1721)`, () => {
    const r = run({ lateMs });
    assert.equal(r.widths.at(-1), ISLAND_CSS, `the card ends at the island's width (its widths: ${r.widths.join(', ')})`);
    assert.ok(r.widths.every((w) => w === ISLAND_CSS), `and is never laid out at another (its widths: ${r.widths.join(', ')})`);
    assert.deepEqual(r.reports, [15], 'one overflow, reported once: no loop');
    assert.equal(r.viewEnd, 15, 'the page view reaches the slider, 15 px past the island');
  });
}
