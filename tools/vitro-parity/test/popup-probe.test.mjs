// A pop-up screen (a case's `popup`, #3362): how the run plans it, and when the probe follows its link. The step on Bubble
// Card itself is in popup.e2e.test.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { batchKey, batchManifest, batchSections, batchSlots, planBatches, screenCost, screenExtras } from '../lib/batches.mjs';
import { popUpState, probeActions } from '../lib/devicepage.mjs';
import { webScreenKey } from '../lib/webcache.mjs';

const CASE = {
  id: 'bubble-pop-up', frames: [], popup: '#kitchen', device_viewports: ['wide', 'narrow'],
  card: { type: 'custom:bubble-card', card_type: 'pop-up', hash: '#kitchen', cards: [] }, fixture: { states: {} },
};

test('a pop-up case gets a screen of its own at each viewport, and its hash reaches the report', () => {
  assert.equal(batchKey(CASE), 'popup:bubble-pop-up');
  assert.equal(batchSections([CASE]), null);
  assert.deepEqual(screenExtras(CASE), { popup: '#kitchen' });
  const other = { id: 'tile', frames: [], card: { type: 'tile', entity: 'light.a' }, fixture: { states: {} } };
  const planned = planBatches([CASE, other], { heightOf: () => 200 });
  assert.deepEqual(planned.map((b) => [b.cases, b.viewport ?? null, b.popup ?? null]),
    [[['bubble-pop-up'], 'wide', '#kitchen'], [['bubble-pop-up'], 'narrow', '#kitchen'], [['tile'], null, null]]);
  assert.equal(planBatches([{ ...CASE, device_viewports: undefined }], { heightOf: () => 200 })[0].viewport, 'wide');
  assert.equal(screenCost(planned[0]), 20);
  assert.equal(batchManifest({ id: 'b000', cases: ['bubble-pop-up'], popup: '#kitchen' }, [CASE]).popup, '#kitchen');
});

test("a pop-up's hash is in its web render's key, and a capture leaves its page where it is", () => {
  const key = (popup) => webScreenKey({ batch: { cases: [CASE.id], view: {}, popup }, casesById: new Map([[CASE.id, CASE]]), home: {}, globalHash: 'x' });
  assert.notEqual(key('#kitchen'), key('#garage'));
  assert.notEqual(key('#kitchen'), key(undefined));
  assert.deepEqual(probeActions(true, {}, '#kitchen'), { freeze: true, align: false });
});

/** A page whose address, history and clock the test holds, with one pop-up of [classes] (null: none on the page). */
function page(classes, now) {
  const events = [];
  const node = (localName, parentElement = null, names = []) => ({ localName, parentElement, classList: { contains: (c) => names.includes(c) }, getRootNode: () => ({}) });
  const el = classes && { ...node('div', null, classes), getBoundingClientRect: () => ({ left: 0, top: 0, right: 540, bottom: 600, width: 540, height: 600 }) };
  const g = {
    location: { hash: '', href: 'http://ha.invalid/lovelace/0?kiosk' },
    history: { state: { root: true }, pushState(state, _, url) { g.pushed.push([state, url]); g.location.hash = url.slice(url.indexOf('#')); } },
    window: { dispatchEvent: (e) => events.push(e) },
    document: { getElementById: (id) => (id === 'bubble-card-migration-notice-host' ? g.notice : null), elementFromPoint: (x, y) => g.over?.(x, y, node) ?? el, querySelectorAll: () => (el ? [{ classList: { contains: () => false }, shadowRoot: { querySelectorAll: () => [el] } }] : []) },
    performance: { now: () => now.t },
    innerWidth: 1080, innerHeight: 720, pushed: [], events, el, notice: null, over: null,
  };
  return g;
}

function on(g, fn) {
  const names = ['location', 'history', 'window', 'document', 'performance', 'innerWidth', 'innerHeight'];
  const before = names.map((n) => [n, Object.getOwnPropertyDescriptor(globalThis, n)]);
  for (const n of names) Object.defineProperty(globalThis, n, { value: g[n], configurable: true, writable: true });
  try { return fn(); } finally {
    for (const [n, d] of before) { if (d) Object.defineProperty(globalThis, n, d); else delete globalThis[n]; }
  }
}

test("the link is followed once, asked again after 5 s, and never with a detail that would close the pop-up", () => {
  const now = { t: 1000 };
  const g = page(null, now);
  const ask = () => on(g, () => popUpState({ popup: '#kitchen' }));
  assert.equal(ask(), null);
  assert.deepEqual(g.pushed, [[{ root: true }, 'http://ha.invalid/lovelace/0?kiosk#kitchen']]);
  assert.deepEqual(g.events.map((e) => e.type), ['location-changed']);
  now.t += 4000; ask();
  assert.equal(g.events.length, 1);
  now.t += 1500; ask();
  assert.equal(g.events.length, 2);
  assert.equal(g.pushed.length, 1, 'the address already has the hash');
  assert.ok(g.events.every((e) => e.detail === undefined));
});

test("Bubble's notice about its older format is dismissed first, and nothing is read while it's up", () => {
  const g = page(['bubble-pop-up', 'is-popup-opened'], { t: 1 });
  let clicks = 0;
  g.location.hash = '#kitchen';
  g.notice = { querySelector: (s) => (s === '[data-dialog="close"][slot="secondaryAction"]' ? { click: () => { clicks += 1; } } : null) };
  assert.equal(on(g, () => popUpState({ popup: '#kitchen' })), null);
  assert.equal(clicks, 1);
  assert.equal(g.events.length + g.pushed.length, 0, 'the link waits for it');
  g.notice = null;
  assert.equal(on(g, () => popUpState({ popup: '#kitchen' })).el, g.el);
});

test('a pop-up counts once it is open and no longer sliding, under its own hash only', () => {
  const state = (classes, hash = '#kitchen') => {
    const g = page(classes, { t: 1 });
    g.location.hash = hash;
    return [on(g, () => popUpState({ popup: '#kitchen' })), g];
  };
  const [open, g] = state(['bubble-pop-up', 'is-popup-opened']);
  assert.equal(open.el, g.el);
  assert.equal(g.events.length, 0, 'an open pop-up is left alone');
  assert.equal(state(['bubble-pop-up', 'is-popup-opened', 'is-opening'])[0], null);
  assert.equal(state(['bubble-pop-up', 'is-popup-opened', 'is-closing'])[0], null);
  assert.equal(state(['bubble-pop-up', 'is-popup-closed'])[0], null);
  assert.equal(state(['bubble-pop-up', 'is-popup-opened'], '#garage')[0], null);
  for (const popup of [undefined, '', 'kitchen', true]) assert.equal(popUpState({ popup }), null);
});

test("a pop-up under something that isn't the view's own isn't read, and what covers it is named", () => {
  const read = (over) => {
    const g = page(['bubble-pop-up', 'is-popup-opened'], { t: 1 });
    g.location.hash = '#kitchen';
    g.over = over;
    const r = on(g, () => popUpState({ popup: '#kitchen' }));
    return r.cover ?? (r.el === g.el ? 'read' : r);
  };
  assert.equal(read(null), 'read');
  assert.equal(read((x, y, node) => (y > 560 ? node('div', node('ha-toast', node('notification-manager'))) : null)), 'ha-toast');
  assert.equal(read((x, y, node) => (x > 500 ? node('div', node('body')) : null)), 'div');
  assert.equal(read((x, y, node) => (y > 560 ? node('div', node('bubble-card', node('hui-root'))) : null)), 'read', "a card of the view, as Bubble's footer");
  assert.equal(read((x, y, node) => (x < 20 && y < 20 ? node('div', null, ['bubble-backdrop']) : null)), 'read', 'the scrim at a round corner');
});

test('the driver hands both sides the hash, and the page only once the view has drawn', () => {
  const src = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(src, /const popUpOpts = b\.popup && current\?\.popup \? \{ popup: current\.popup \} : \{\};/);
  assert.match(src, /\.\.\.toastOpts, \.\.\.popUpOpts,/);
  assert.match(src, /\.\.\.\(current\.popup \? \{ popup: current\.popup \} : \{\}\)/);
  for (const b of planBatches([CASE], { heightOf: () => 200 })) {
    assert.deepEqual(batchSlots(b, CASE, () => 3), { expectSlots: 1, expectBefore: null });
  }
});
