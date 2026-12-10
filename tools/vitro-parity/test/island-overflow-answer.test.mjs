// The island page's answer from the panel about how far its view reaches past the card and how wide the island is
// (island/island-overflow.js, #1721), run in Node against a fake mount and viewport. The panel resizes the page's view
// and sends the answer at once; the view's new width reaches the page some frames later. A card that followed the
// viewport was sized against a stale one (165 px for a 150 px island), mini-media-player switched layout, its overflow
// changed, and the island never went still: the card is the island's width now, whatever the viewport. Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const SOURCE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-overflow.js'), 'utf8');

/** A page whose viewport is [width] CSS px, its card (#mount) laid out at [card] px; [advance] runs its timers. */
function page(width, card) {
  const state = { width, card };
  const timers = [];
  let t = 0;
  const mount = { style: {}, getBoundingClientRect: () => ({ width: state.card }) };
  const resize = [];
  const ctx = vm.createContext({
    document: { documentElement: { getBoundingClientRect: () => ({ width: state.width }) }, getElementById: (id) => (id === 'mount' ? mount : null) },
    window: { addEventListener: (type, fn) => { if (type === 'resize') resize.push(fn); } },
    setTimeout: (fn, ms) => { timers.push({ at: t + ms, fn }); return timers.length; },
    clearTimeout: (id) => { if (timers[id - 1]) timers[id - 1].fn = null; },
    Number, Math,
  });
  vm.runInContext(SOURCE, ctx);
  return {
    ctx, mount, state,
    // The view's new width reaches the page: the window's resize event.
    viewport(w) { state.width = w; resize.forEach((fn) => fn()); },
    advance(ms) { t += ms; for (const x of timers) if (x.fn && x.at <= t) { const f = x.fn; x.fn = null; f(); } },
  };
}

test("the card is the island's width whatever the viewport: a late one never sizes it (#1721)", () => {
  // CI's failing captures: a 150 px island whose page view still reached 165 px (its old reach) when the panel's
  // answer said the card no longer ran past it. The card followed the viewport (calc(100% - end)), laid out at 165, its
  // overflow came back, and the island never went still.
  const p = page(165, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 0, 150);
  assert.equal(p.mount.style.width, '150px', "the island's 150 px, not the stale 165 px viewport");
  p.advance(5000);
  assert.equal(p.mount.style.width, '150px', 'and no timer sizes it otherwise later');
  p.viewport(150);
  p.viewport(180);
  assert.equal(p.mount.style.width, '150px', 'nor any viewport that comes');
  assert.equal(vm.runInContext('vitroMountPinned', p.ctx), false);
});

test("a card that runs past the island is still the island's width, the view reaching past it", () => {
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 15, 150);
  assert.equal(p.mount.style.width, '150px');
  p.viewport(165);
  assert.equal(p.mount.style.width, '150px');
});

test('an answer that names no island width follows the viewport, less the reach (a full-screen island)', () => {
  const q = page(150, 150);
  q.ctx.vitroPinMount(q.mount);
  q.ctx.vitroOverflowGiven(q.mount, 15);
  assert.equal(q.mount.style.width, 'calc(100% - 15px)');
  q.ctx.vitroOverflowGiven(q.mount, 0);
  assert.equal(q.mount.style.width, '');
});

test("a trim is taken off the island's width", () => {
  const p = page(150, 150);
  p.ctx.vitroOverflowGiven(p.mount, 15, 150);
  p.ctx.vitroTrimGiven(p.mount, 0.2);
  assert.equal(p.mount.style.width, '149.8px');
  // A resized island (its next answer): the new width, the trim still off it.
  p.ctx.vitroOverflowGiven(p.mount, 0, 200);
  assert.equal(p.mount.style.width, '199.8px');
});

// The bridge's own `overflow` message (island-bridge.js connectBridge's onmessage) with island-overflow.js: what the
// panel sends reaches vitroOverflowGiven with its `view` (#1760's review: dropped once, which left the wait inert).
const BRIDGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const bStart = BRIDGE.indexOf('function connectBridge() {');
const bEnd = BRIDGE.indexOf('\n}\n', bStart) + 3;
assert.ok(bStart > 0 && bEnd > bStart, 'connectBridge is where this test looks for it');

test("the bridge's overflow message sizes the card at the island's width it names (#1721)", () => {
  const state = { width: 165 };
  const mount = { style: {}, getBoundingClientRect: () => ({ width: 150 }) };
  const sockets = [];
  const ctx = vm.createContext({
    document: { documentElement: { getBoundingClientRect: () => ({ width: state.width }) }, getElementById: (id) => (id === 'mount' ? mount : null) },
    window: { addEventListener: () => {} },
    location: { protocol: 'http:', host: '127.0.0.1:1' },
    VITRO_BASE: '', __VITRO_FILL_slotId__: 'slot',
    WebSocket: class { constructor(url) { this.url = url; sockets.push(this); } send() {} },
    setTimeout: () => 1, clearTimeout: () => {}, Number, Math, JSON, String,
  });
  vm.runInContext(SOURCE + '\nvar sock = null;\n' + BRIDGE.slice(bStart, bEnd), ctx);
  ctx.connectBridge();
  // The panel's answer as WebIslandBridge.overflowMessage writes it, the page's viewport still the old 165.
  sockets[0].onmessage({ data: JSON.stringify({ type: 'overflow', end: 0, card: 150 }) + '\n' });
  assert.equal(mount.style.width, '150px');
});
