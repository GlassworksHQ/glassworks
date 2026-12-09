// The island page's answer from the panel about how far its view reaches past the card (island/island-overflow.js,
// #1721), run in Node against a fake mount and viewport. The panel resizes the page's view and sends the answer at
// once; the view's new width reaches the page some frames later. An answer applied against the old viewport sized
// the card 15 px off (135 or 165 px for a 150 px island), mini-media-player switched layout, its overflow changed,
// and the island never went still. Touches nothing.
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

test('an answer that lands before its viewport keeps the card at its width, then follows the view (#1721)', () => {
  // A 150 px island whose card runs 15 px past its end: pinned at 150, the panel widens the view to 165.
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  assert.equal(p.mount.style.width, '150px');
  p.ctx.vitroOverflowGiven(p.mount, 15, 165);
  assert.equal(p.mount.style.width, '150px', 'still the old 150 px viewport: calc(100% - 15px) would be 135');
  p.viewport(165);
  assert.equal(p.mount.style.width, 'calc(100% - 15px)', 'the 165 px view: the card is 150 again, and follows it');
  assert.equal(vm.runInContext('vitroMountPinned', p.ctx), false);
});

test('an answer that shrinks the view waits for it too (#1721)', () => {
  // Pinned at 150 in a 165 px view, the card's overflow gone: the panel narrows the view to 150, end 0.
  const p = page(165, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 0, 150);
  assert.equal(p.mount.style.width, '150px', 'still the 165 px viewport: 100% would be 165');
  p.viewport(150);
  assert.equal(p.mount.style.width, '');
});

test("an answer whose view never comes applies after a second, and one that names none at once", () => {
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 15, 165);
  p.advance(999);
  assert.equal(p.mount.style.width, '150px');
  p.advance(1);
  assert.equal(p.mount.style.width, 'calc(100% - 15px)', 'not pinned for good');
  // A full-screen island's answer, or one sent before the island was laid out, names no view.
  const q = page(150, 150);
  q.ctx.vitroPinMount(q.mount);
  q.ctx.vitroOverflowGiven(q.mount, 15);
  assert.equal(q.mount.style.width, 'calc(100% - 15px)');
});

test('a trim that comes while the card waits for its view waits with it', () => {
  const p = page(150, 150);
  p.ctx.vitroPinMount(p.mount);
  p.ctx.vitroOverflowGiven(p.mount, 15, 165);
  p.ctx.vitroTrimGiven(p.mount, 0.2);
  assert.equal(p.mount.style.width, '150px');
  p.viewport(165);
  assert.equal(p.mount.style.width, 'calc(100% - 15.2px)');
});

// The bridge's own `overflow` message (island-bridge.js connectBridge's onmessage) with island-overflow.js: what the
// panel sends reaches vitroOverflowGiven with its `view` (#1760's review: dropped once, which left the wait inert).
const BRIDGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const bStart = BRIDGE.indexOf('function connectBridge() {');
const bEnd = BRIDGE.indexOf('\n}\n', bStart) + 3;
assert.ok(bStart > 0 && bEnd > bStart, 'connectBridge is where this test looks for it');

test("the bridge's overflow message holds the card until the view it names comes (#1721)", () => {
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
  // The panel's answer as WebIslandBridge.overflowMessage writes it, on a page whose card no pin held.
  sockets[0].onmessage({ data: JSON.stringify({ type: 'overflow', end: 15, view: 165 }) + '\n' });
  assert.equal(mount.style.width, '150px', 'held at its width while the viewport is still 150');
  state.width = 165;
  resize.forEach((fn) => fn());
  assert.equal(mount.style.width, 'calc(100% - 15px)');
});
