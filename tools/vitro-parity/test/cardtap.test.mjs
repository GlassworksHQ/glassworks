// `card_tap`: which cases take one, where it lands, and that each width gets a screen of its own.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cardTap, tapPoint } from '../lib/cardtap.mjs';
import { planBatches, screenExtras } from '../lib/batches.mjs';
import { cardTapState } from '../lib/devicepage.mjs';

const card = { type: 'custom:mini-graph-card', entities: ['sensor.a'] };

test('a tap is two shares, on a card alone', () => {
  assert.equal(cardTap({ id: 'a', card }), null);
  assert.deepEqual(cardTap({ id: 'a', card, card_tap: { x: 0.5, up: 0.1 } }), { x: 0.5, up: 0.1 });
  for (const bad of [{ x: 0.5 }, { x: 0.5, y: 2 }, { x: '0.5', y: 0.1 }, { x: 0.5, y: 0.1, up: 0.1 }, {}]) {
    assert.throws(() => cardTap({ id: 'a', card, card_tap: bad }), /shares from 0 to 1/, JSON.stringify(bad));
  }
  for (const more of [{ more_info: 'light.a' }, { popup: '#a' }, { route: 'island' }, { card: undefined }]) {
    assert.throws(() => cardTap({ id: 'a', card, card_tap: { x: 0, y: 0 }, ...more }), /nothing else opened/, JSON.stringify(more));
  }
});

test('only a card whose page says that it was touched takes one', () => {
  assert.throws(() => cardTap({ id: 'a', card: { type: 'tile' }, card_tap: { x: 0, y: 0 } }), /knows only custom:mini-graph-card, history-graph, statistics-graph/);
});

test('it lands at its share of the height, or as many widths over the bottom', () => {
  const slot = { x: 10, y: 20, w: 400, h: 200 };
  assert.deepEqual(tapPoint(slot, { x: 0.25, y: 0.5 }), { x: 110, y: 120 });
  assert.deepEqual(tapPoint(slot, { x: 0.25, up: 0.1 }), { x: 110, y: 180 });
});

test('a tapped card is alone on a screen at each width, and the screen says where', () => {
  const tapped = { id: 'b', card, card_tap: { x: 0.5, up: 0.1 } };
  const plan = planBatches([{ id: 'a', card }, tapped, { id: 'c', card }], { heightOf: () => 100, budget: 2400 });
  const own = plan.filter((b) => b.cases.includes('b'));
  assert.deepEqual(own.map((b) => b.cases), [['b'], ['b'], ['b'], ['b']]);
  assert.deepEqual(own.map((b) => b.onlyWidth.css), [150, 324, 498, 672]);
  assert.deepEqual(own[0].card_tap, { x: 0.5, up: 0.1 });
  assert.equal(plan.find((b) => b.cases.includes('a')).card_tap, undefined);
  assert.deepEqual(screenExtras(tapped).card_tap, { x: 0.5, up: 0.1 });
});

// The three taps CI's page missed (#3950): the card's height with its spinner, then with its graph, as the dumps had it.
const box = (x, y, width, height) => ({ x, y, width, height, right: x + width, bottom: y + height });
const el = (localName, cls, rect, more = {}) => ({ localName, getAttribute: () => cls, getBoundingClientRect: () => rect, querySelector: () => null, ...more });
function page({ height, targets = [], under, time = null, dialog = false }) {
  const card = el('mini-graph-card', '', box(100, 24, 672, height), {
    shadowRoot: {
      querySelectorAll: (q) => (q === '*' ? [] : targets),
      querySelector: (q) => (q === '.state__time' ? time : null),
      elementFromPoint: () => under,
    },
  });
  globalThis.document = { querySelectorAll: () => [card, ...(dialog ? [el('ha-more-info-dialog', '', null)] : [])] };
}

test("the page's tap waits for the bar: the point moves down as the graph comes", (t) => {
  const was = globalThis.document;
  t.after(() => { globalThis.document = was; });
  const tap = { x: 0.438, up: 0.1 };
  page({ height: 191.1, under: el('ha-spinner', null, null) });
  const early = cardTapState(tap);
  assert.deepEqual([Math.round(early.at.y - 24), early.aimed, early.on, early.touched], [124, false, 'ha-spinner.', false]);
  const bar = el('rect', 'bar', box(380, 180, 25, 130));
  page({ height: 289.5, targets: [bar], under: bar });
  const drawn = cardTapState(tap);
  assert.deepEqual([Math.round(drawn.at.y - 24), drawn.aimed, drawn.on, drawn.dialog], [222, true, 'rect.bar', false]);
  // Between two bars, nearer than a finger's width, and too far from any.
  page({ height: 289.5, targets: [el('rect', 'bar', box(398, 180, 25, 130))], under: null });
  assert.equal(cardTapState(tap).aimed, true);
  page({ height: 289.5, targets: [el('rect', 'bar', box(420, 180, 25, 130))], under: null });
  assert.equal(cardTapState(tap).aimed, false);
});

test("the page's tap waits until HA's view has given the section its width", (t) => {
  const was = globalThis.document;
  t.after(() => { globalThis.document = was; });
  const tap = { x: 0.5, y: 0.5, width: 672 };
  const bar = el('rect', 'bar', box(430, 60, 25, 130));
  page({ height: 200, targets: [bar], under: bar });
  const all = globalThis.document.querySelectorAll();
  const section = (width) => { globalThis.document = { querySelectorAll: () => [el('hui-grid-section', '', box(100, 24, width, 200)), ...all] }; };
  section(150);
  assert.deepEqual(cardTapState(tap), { at: null, aimed: false, on: 'a section 150 px wide, not 672', touched: false, dialog: false });
  section(671.7);
  assert.equal(cardTapState(tap).aimed, true);
  section(150);
  assert.equal(cardTapState({ x: 0.5, y: 0.5 }).aimed, true, 'capture.mjs names no width');
});

test("touched is a bar's or a point's times, not a legend name's, and no dialog", (t) => {
  const was = globalThis.document;
  t.after(() => { globalThis.document = was; });
  const tap = { x: 0.5, y: 0.5 };
  page({ height: 200, under: null });
  assert.equal(cardTapState(tap).touched, false);
  page({ height: 200, under: null, time: { querySelector: () => null } });
  assert.deepEqual([cardTapState(tap).touched, cardTapState(tap).dialog], [true, false]);
  page({ height: 200, under: null, time: { querySelector: () => ({}) }, dialog: true });
  assert.deepEqual([cardTapState(tap).touched, cardTapState(tap).dialog], [false, true]);
  globalThis.document = { querySelectorAll: () => [] };
  assert.deepEqual(cardTapState(tap), { at: null, aimed: false, on: null, touched: false, dialog: false });
});

test("a chart of Home Assistant's is aimed at once its canvas is there, and touched while its tooltip shows", (t) => {
  const was = [globalThis.document, globalThis.getComputedStyle];
  t.after(() => { [globalThis.document, globalThis.getComputedStyle] = was; });
  const chart = (canvas, tip) => {
    // The dot, the words' element without a box, and the tooltip.
    const marker = tip && { getBoundingClientRect: () => box(0, 0, tip.width ?? 10, 10), style: { visibility: tip.visibility, opacity: '1' }, parentElement: { style: { opacity: '1' }, parentElement: { style: tip, parentElement: null } } };
    const base = el('ha-chart-base', '', null, {
      shadowRoot: {
        querySelector: () => canvas && { getBoundingClientRect: () => canvas },
        querySelectorAll: (q) => (q === '*' || !marker ? [] : [marker]),
      },
    });
    globalThis.getComputedStyle = (e) => e.style;
    const card = el('hui-history-graph-card', '', box(100, 24, 400, 300), { shadowRoot: { querySelectorAll: () => [base] } });
    globalThis.document = { querySelectorAll: () => [card] };
    const { at, aimed, touched, once } = cardTapState({ x: 0.5, y: 0.5 });
    assert.deepEqual([at, once], [{ x: 300, y: 174 }, true]);
    return [aimed, touched];
  };
  assert.deepEqual(chart(null, null), [false, false]);
  assert.deepEqual(chart(box(116, 40, 368, 0), null), [false, false]);
  const canvas = box(116, 40, 368, 200);
  assert.deepEqual(chart(canvas, null), [true, false]);
  assert.deepEqual(chart(canvas, { visibility: 'hidden', opacity: '1' }), [true, false]);
  assert.deepEqual(chart(canvas, { visibility: 'visible', opacity: '0.4' }), [true, false]);
  assert.deepEqual(chart(canvas, { visibility: 'visible', opacity: '1', width: 0 }), [true, false]);
  assert.deepEqual(chart(canvas, { visibility: 'visible', opacity: '1' }), [true, true]);
});
