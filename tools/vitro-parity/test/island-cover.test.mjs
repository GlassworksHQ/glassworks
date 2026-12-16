// Where the island page's card is opaque (its `cover` message, which the panel draws an earlier card's spill only round:
// IslandSpill.setCover): the page's own functions (island/island-bridge.js, from `VITRO_COVER_RECHECK_MS` to the end of
// wireResize), run in Node against a fake mount, card, ResizeObserver and clock. The card's box can change with no
// update for it to draw (a rotation, a grid slot that narrows, a masonry reflow): the page tells the panel the new box
// when it reports its size, so the panel doesn't keep treating a strip the card no longer covers as covered. Touches
// nothing.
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
assert.ok(start > 0 && end > start, 'the cover and resize functions are where this test looks for them');
const SOURCE = PAGE.slice(start, end);

function clock() {
  let t = 0;
  let id = 0;
  const timers = new Map();
  return {
    now: () => t,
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

const PLAIN = { opacity: '1', visibility: 'visible', filter: 'none', mixBlendMode: 'normal' };
// HA's dark card: one solid color, 12 px corners.
const OPAQUE_CARD = {
  ...PLAIN, backgroundColor: 'rgb(28, 28, 28)', backgroundImage: 'none', backgroundClip: 'border-box', transform: 'none',
  clipPath: 'none', maskImage: 'none', borderTopLeftRadius: '12px', borderTopRightRadius: '12px',
  borderBottomRightRadius: '12px', borderBottomLeftRadius: '12px',
};

/** The page with an island card [w] x [h] CSS px, drawn and settled; its size reporting wired. */
function page(w, h) {
  const box = { w, h };
  const documentElement = { nodeType: 1, parentNode: null };
  const body = { nodeType: 1, parentNode: documentElement };
  const mount = { nodeType: 1, parentNode: body, style: {}, getBoundingClientRect: () => ({ left: 0, top: 0, width: box.w, height: box.h }) };
  const cardEl = { nodeType: 1, parentNode: mount };
  const root = { nodeType: 11, host: cardEl };
  const haCard = { nodeType: 1, parentNode: root, getBoundingClientRect: () => ({ left: 0, top: 0, width: box.w, height: box.h }) };
  cardEl.shadowRoot = { querySelector: (sel) => (sel === 'ha-card' ? haCard : null) };
  const observers = [];
  const sent = [];
  const c = clock();
  const ctx = vm.createContext({
    window: {},
    document: { documentElement, dir: 'ltr', getElementById: (id) => (id === 'mount' ? mount : null) },
    getComputedStyle: (n) => (n === haCard ? OPAQUE_CARD : PLAIN),
    ResizeObserver: class { constructor(cb) { this.cb = cb; observers.push(this); } observe() {} },
    performance: { now: c.now },
    setTimeout: c.setTimeout,
    clearTimeout: c.clearTimeout,
    VITRO_FILL: false,
    cardEl,
    cardSettled: true,
    wantMinContent: false,
    resizeWired: false,
    resizeNow: null,
    resizeMeasure: null,
    // As the bridge sees it: JSON, out of the page's realm.
    sendBridge: (m) => sent.push(JSON.parse(JSON.stringify(m))),
    // The size report goes out only on an open bridge (sendIfOpen): this page's is always open.
    sendIfOpen: (m) => { sent.push(JSON.parse(JSON.stringify(m))); return true; },
    vitroMinContentWidth: () => -1,
    vitroOverflowEnd: () => 0,
    vitroOverflowBottom: () => 0,
    VITRO_LAYOUT: 'masonry',
    vitroSlotFixed: false,
    vitroPinMount: () => {},
    // island-overflow.js's: whether the card is held at its width, waiting for the panel's answer (none here).
    vitroMountPinned: false,
  });
  ctx.window.ResizeObserver = ctx.ResizeObserver;
  vm.runInContext(SOURCE, ctx);
  vm.runInContext('wireResize()', ctx);
  c.advance(50);
  return {
    sent,
    /** The island resizes to [nw] x [nh] with nothing for its card to draw: only the ResizeObserver hears it. */
    resize(nw, nh) {
      box.w = nw;
      box.h = nh;
      observers.forEach((o) => o.cb([]));
      c.advance(50);
    },
  };
}

const covers = (sent) => sent.filter((m) => m.type === 'cover');
const resizes = (sent) => sent.filter((m) => m.type === 'resize');

test('the first size report says where the card is opaque', () => {
  const p = page(300, 120);
  assert.deepEqual(resizes(p.sent).map((m) => m.height), [120]);
  assert.deepEqual(covers(p.sent), [{ type: 'cover', x: 0, y: 0, w: 300, h: 120, r: [12, 12, 12, 12] }]);
});

test('a card that narrows with no update sends its smaller box, though its height stays', () => {
  const p = page(300, 120);
  p.resize(200, 120);
  // The height is the same: no resize message. The box is narrower: the panel hears it, and opens the strip it left.
  assert.equal(resizes(p.sent).length, 1);
  const last = covers(p.sent).at(-1);
  assert.equal(last.w, 200);
  assert.equal(last.h, 120);
});

test('a card that grows or shrinks in height sends the new box with its size', () => {
  const p = page(300, 120);
  p.resize(300, 80);
  assert.deepEqual(resizes(p.sent).map((m) => m.height), [120, 80]);
  assert.equal(covers(p.sent).at(-1).h, 80);
});

test('a size report with the box unchanged sends no cover again', () => {
  const p = page(300, 120);
  p.resize(300, 120);
  assert.equal(covers(p.sent).length, 1);
});
