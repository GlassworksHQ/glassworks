// The island page's answer from the panel about how far its view reaches past the card (island/island-overflow.js,
// #1721), run in Node against a fake mount and viewport. The panel resizes the page's view and sends the answer at
// once; the view's new width reaches the page some frames later, seconds on a loaded panel. A card that followed the
// viewport laid out 15 px off (135 or 165 px for a 150 px island), mini-media-player switched layout, its overflow
// changed, and the island never went still: the answer now gives the card the island's width. Touches nothing.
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

test('an answer gives the card the island\'s width, whatever its viewport (#1721)', () => {
  // A 150 px island whose card runs 15 px past its end: pinned at 150, the panel widens the view to 165.
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  assert.equal(p.mount.style.width, '150px');
  p.ctx.vitroOverflowGiven(p.mount, 15, 150);
  assert.equal(p.mount.style.width, '150px', 'the island\'s width, in the old 150 px viewport: calc(100% - 15px) was 135');
  assert.equal(vm.runInContext('vitroMountPinned', p.ctx), false);
  p.viewport(165);
  assert.equal(p.mount.style.width, '150px', 'and in the 165 px view');
  p.advance(5000);
  assert.equal(p.mount.style.width, '150px', 'for good: no second that lets it follow the viewport');
});

test('an answer that shrinks the view keeps the card at the island\'s width too (#1721)', () => {
  // Pinned at 150 in a 165 px view, the card's overflow gone: the panel narrows the view to 150, end 0. Following the
  // viewport, the card laid out at 165 until the view came, and mini-media-player's overflow came back.
  const p = page(165, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 0, 150);
  assert.equal(p.mount.style.width, '150px', 'not 100% of the 165 px viewport');
  p.viewport(150);
  assert.equal(p.mount.style.width, '150px');
});

test('an answer without a width (a full-screen island\'s) has the card follow its viewport, less the reach', () => {
  const q = page(150, 150);
  q.ctx.vitroPinMount(q.mount);
  q.ctx.vitroOverflowGiven(q.mount, 15);
  assert.equal(q.mount.style.width, 'calc(100% - 15px)');
  q.ctx.vitroOverflowGiven(q.mount, 0);
  assert.equal(q.mount.style.width, '');
  assert.equal(vm.runInContext('vitroMountPinned', q.ctx), false);
});

test('a trim takes its fraction off the island\'s width, and one that comes while the card is held waits for the answer', () => {
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroTrimGiven(p.mount, 0.2);
  assert.equal(p.mount.style.width, '150px', 'held for the answer');
  p.ctx.vitroOverflowGiven(p.mount, 15, 150);
  assert.equal(p.mount.style.width, '149.8px');
  p.ctx.vitroTrimGiven(p.mount, 0);
  assert.equal(p.mount.style.width, '150px');
  // An island no answer ever gave a width (its card never ran past it): the viewport less the trim, as before.
  const q = page(498, 498);
  q.ctx.vitroTrimGiven(q.mount, 0.2);
  assert.equal(q.mount.style.width, 'calc(100% - 0.2px)');
});

test('a new island width (a rotation, another column) is the card\'s at once', () => {
  const p = page(150, 150);
  p.ctx.vitroOverflowGiven(p.mount, 15, 150);
  p.ctx.vitroOverflowGiven(p.mount, 15, 300.667);
  assert.equal(p.mount.style.width, '300.667px');
});

// The bridge's own `overflow` message (island-bridge.js connectBridge's onmessage) with island-overflow.js: what the
// panel sends reaches vitroOverflowGiven with its `card` (#1760's review: a field the bridge dropped left the fix inert).
const BRIDGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const bStart = BRIDGE.indexOf('function connectBridge() {');
const bEnd = BRIDGE.indexOf('\n}\n', bStart) + 3;
assert.ok(bStart > 0 && bEnd > bStart, 'connectBridge is where this test looks for it');

test("the bridge's overflow message gives the card the width it names (#1721)", () => {
  const state = { width: 150 };
  const resize = [];
  const mount = { style: {}, getBoundingClientRect: () => ({ width: 150 }) };
  const sockets = [];
  const ctx = vm.createContext({
    document: { documentElement: { getBoundingClientRect: () => ({ width: state.width }) }, getElementById: (id) => (id === 'mount' ? mount : null) },
    window: { addEventListener: (type, fn) => { if (type === 'resize') resize.push(fn); } },
    location: { protocol: 'http:', host: '127.0.0.1:1' },
    VITRO_BASE: '', __VITRO_FILL_slotId__: 'slot',
    WebSocket: class { constructor(url) { this.url = url; sockets.push(this); } send() {} },
    setTimeout: () => 1, clearTimeout: () => {}, Number, Math, JSON, String,
  });
  vm.runInContext(SOURCE + '\nvar sock = null;\n' + BRIDGE.slice(bStart, bEnd), ctx);
  ctx.connectBridge();
  // The panel's answer as WebIslandBridge.overflowMessage writes it.
  sockets[0].onmessage({ data: JSON.stringify({ type: 'overflow', end: 15, card: 150 }) + '\n' });
  assert.equal(mount.style.width, '150px', 'the island\'s width while the viewport is still 150');
  state.width = 165;
  resize.forEach((fn) => fn());
  assert.equal(mount.style.width, '150px', 'and once it is 165');
});

test('nothing waits on the viewport any more: no resize listener, no timer (#1721)', () => {
  const listeners = [];
  const timers = [];
  const ctx = vm.createContext({
    document: { documentElement: { getBoundingClientRect: () => ({ width: 150 }) }, getElementById: () => null },
    window: { addEventListener: (type) => listeners.push(type) },
    setTimeout: () => { timers.push(1); return 1; }, clearTimeout: () => {}, Number, Math,
  });
  vm.runInContext(SOURCE, ctx);
  const mount = { style: {}, getBoundingClientRect: () => ({ width: 150 }) };
  ctx.vitroPinMount(mount);
  ctx.vitroOverflowGiven(mount, 15, 150);
  assert.deepEqual(listeners, []);
  assert.deepEqual(timers, []);
});
