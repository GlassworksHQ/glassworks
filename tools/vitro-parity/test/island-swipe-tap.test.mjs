// A swipe that starts on an island's card isn't a tap on it (#4246): the panel's view takes the finger at its first move, so the
// page hears a touch start and a cancel, and island-bridge.js puts the move in between that a browser reports. Runs that part of the
// script in Node, on a made-up page with a card whose taps custom-card-helpers' action-handler reads (apexcharts-card 2.2.3's).
// Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const PAGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const start = PAGE.indexOf('let vitroTouchMoved');
const end = PAGE.indexOf('function connectBridge()');
assert.ok(start > 0 && end > start, 'the touch functions are where this test looks for them');

/** A window, its document and a card on it. A dispatched event goes down (capture) and up again (bubble), as in a page. */
function page({ fixed = true } = {}) {
  const node = (parent) => {
    const on = [];
    return {
      parent, heard: [],
      addEventListener: (type, fn, opts) => on.push({ type, fn, capture: Boolean(opts && opts.capture) }),
      dispatchEvent(ev) {
        ev.target = this;
        const path = [];
        for (let n = this; n; n = n.parent) path.push(n);
        ev.composedPath = () => path;
        for (const n of [...path].reverse()) n.hear(ev, true);
        for (const n of path) n.hear(ev, false);
      },
      hear(ev, capture) {
        if (!capture) this.heard.push(ev.type);
        for (const l of on) if (l.type === ev.type && l.capture === capture) l.fn(ev);
      },
    };
  };
  const window = node(null);
  const document = node(window);
  const card = node(document);
  class TouchEvent { constructor(type, init) { Object.assign(this, init, { type }); } }
  if (fixed) vm.runInContext(PAGE.slice(start, end), vm.createContext({ window, TouchEvent }));
  // custom-card-helpers' action-handler: the card's own cancel is heard before the document's.
  const done = [];
  let cancelled = false;
  let held = false;
  document.addEventListener('touchcancel', () => { cancelled = true; });
  document.addEventListener('touchmove', () => { cancelled = true; });
  card.addEventListener('touchstart', () => { cancelled = false; held = false; });
  const over = () => { if (!cancelled) done.push(held ? 'hold' : 'tap'); };
  card.addEventListener('touchend', over);
  card.addEventListener('touchcancel', over);
  const finger = { identifier: 0, clientX: 40, clientY: 90 };
  const touch = (type) => card.dispatchEvent(new TouchEvent(type, { changedTouches: [finger], touches: type === 'touchend' || type === 'touchcancel' ? [] : [finger] }));
  return { touch, done, heard: card.heard, hold: () => { held = true; }, card, finger };
}

test('a swipe the panel takes at its first move is no tap', () => {
  const before = page({ fixed: false });
  for (const t of ['touchstart', 'touchcancel']) before.touch(t);
  assert.deepEqual(before.done, ['tap'], 'without the fix the card takes it for one');
  const p = page();
  for (const t of ['touchstart', 'touchcancel']) p.touch(t);
  assert.deepEqual(p.done, []);
  assert.deepEqual(p.heard, ['touchstart', 'touchmove', 'touchcancel'], 'the card hears the move first, as in a browser');
});

test('the move is where the finger was, and leaves a shadow root as a touch does', () => {
  const p = page();
  let move;
  p.card.addEventListener('touchmove', (ev) => { move = ev; });
  for (const t of ['touchstart', 'touchcancel']) p.touch(t);
  for (const list of [move.touches, move.targetTouches, move.changedTouches]) assert.deepEqual([...list], [p.finger]);
  assert.deepEqual([move.bubbles, move.composed, move.cancelable], [true, true, false]);
});

test('a page that heard a move gets no second one', () => {
  const p = page();
  for (const t of ['touchstart', 'touchmove', 'touchcancel']) p.touch(t);
  assert.deepEqual(p.heard, ['touchstart', 'touchmove', 'touchcancel']);
  assert.deepEqual(p.done, []);
});

test('a second finger only makes the page hear one move more', () => {
  const p = page();
  for (const t of ['touchstart', 'touchmove', 'touchstart', 'touchcancel']) p.touch(t);
  assert.deepEqual(p.heard, ['touchstart', 'touchmove', 'touchstart', 'touchmove', 'touchcancel']);
  assert.deepEqual(p.done, []);
});

test('taps and holds stay what they are, also after a swipe', () => {
  const p = page();
  for (const t of ['touchstart', 'touchend']) p.touch(t);
  assert.deepEqual(p.done, ['tap']);
  for (const t of ['touchstart', 'touchcancel']) p.touch(t);
  p.touch('touchstart');
  p.hold();
  p.touch('touchend');
  assert.deepEqual(p.done, ['tap', 'hold']);
  assert.deepEqual(p.heard, ['touchstart', 'touchend', 'touchstart', 'touchmove', 'touchcancel', 'touchstart', 'touchend']);
});
