// `card_tap`: which cases take one, where it lands, and that each width gets a screen of its own.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cardTap, cardZoom, tapPoint } from '../lib/cardtap.mjs';
import { planBatches, screenExtras } from '../lib/batches.mjs';
import { cardTapState, cardZoomSettle } from '../lib/devicepage.mjs';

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

test("a timeline's box is held against the bar under the tap as the chart stands now", (t) => {
  const was = [globalThis.document, globalThis.getComputedStyle];
  t.after(() => { [globalThis.document, globalThis.getComputedStyle] = was; });
  // Two bars, an hour each, on a plot that starts at `left`; the tap is 150 px into the canvas.
  const hour = 3600e3;
  const rows = ['Detected', 'Clear'].map((words, i) => ({ value: ['a', new Date(i * hour), new Date((i + 1) * hour), words] }));
  let left = 60;
  let onTip;
  const chart = {
    on: (_, f) => { onTip = f; },
    convertToPixel: (_, [time]) => [left + 100 * (time / hour), 50],
    getModel: () => ({
      getComponent: () => ({ coordinateSystem: { getRect: () => ({ x: left, width: 200 }) } }),
      getSeriesCount: () => 1,
      getSeriesByIndex: () => ({ subType: 'custom', getData: () => ({ count: () => 2, getRawDataItem: (i) => rows[i] }) }),
    }),
  };
  const shown = { opacity: '1' };
  const marker = { getBoundingClientRect: () => box(0, 0, 10, 10), style: shown, parentElement: null };
  const base = el('ha-chart-base', '', null, {
    chart, _lastTapTime: 5,
    shadowRoot: { querySelector: () => ({ getBoundingClientRect: () => box(100, 0, 300, 100) }), querySelectorAll: (q) => (q === '*' ? [] : [marker]) },
  });
  globalThis.getComputedStyle = (e) => e.style;
  globalThis.document = { querySelectorAll: () => [el('hui-history-graph-card', '', box(100, 0, 300, 100), { shadowRoot: { querySelectorAll: () => [base] } })] };
  const bars = () => cardTapState({ x: 0.5, y: 0.5 }).bars;
  assert.equal(bars(), null, 'no box said which bar it is for');
  onTip({ type: 'showTip' });
  assert.equal(bars(), null, 'nor did this one');
  onTip({ type: 'showTip', seriesIndex: 0, dataIndex: 0, dataIndexInside: 0 });
  const first = 'Detected 1970-01-01T00:00 to 1970-01-01T01:00';
  assert.deepEqual(bars(), { same: true, box: first, under: [first], plotAtTap: [60, 200], plot: [60, 200] });
  assert.equal(base._lastTapTime, 5);
  left = 28; // laid out again under the box
  assert.deepEqual(bars(), { same: false, box: first, under: ['Clear 1970-01-01T01:00 to 1970-01-01T02:00'], plotAtTap: [60, 200], plot: [28, 200] });
  assert.equal(base._lastTapTime, undefined, "so the next tap isn't a double tap");
  onTip({ type: 'showTip', seriesIndex: 0, dataIndex: 1, dataIndexInside: 1 });
  assert.equal(bars().same, true);
});

test("a zoomed card is one with charts of its own, alone on its screens, or a More Info", () => {
  const graph = { type: 'history-graph', entities: ['sensor.a'] };
  assert.equal(cardZoom({ id: 'a', card: graph }), null);
  assert.equal(cardZoom({ id: 'a', card: graph, card_zoom: true }), true);
  assert.equal(cardZoom({ id: 'a', card, more_info: 'sensor.a', card_zoom: true }), true);
  for (const type of ['energy-usage-graph', 'energy-devices-detail-graph', 'power-sources-graph']) assert.equal(cardZoom({ id: 'a', card: { type }, card_zoom: true }), true);
  for (const bad of [{ card }, { card: { type: 'energy-devices-graph' } }, { card: graph, card_tap: { x: 0, y: 0 } }, { card: graph, panel: '/history' }, { card, more_info: 'light.a', more_info_handoff: true }]) {
    assert.throws(() => cardZoom({ id: 'a', card_zoom: true, ...bad }), /nothing else opened/, JSON.stringify(bad));
  }
  assert.throws(() => cardZoom({ id: 'a', card: graph, card_zoom: 1 }), /true or nothing/);
  const plan = planBatches([{ id: 'a', card: graph }, { id: 'z', card: graph, card_zoom: true }], { heightOf: () => 100, budget: 2400 });
  const own = plan.filter((b) => b.cases.includes('z'));
  assert.equal(own.length, 4);
  assert.ok(own.every((b) => b.card_zoom && b.cases.length === 1));
  assert.equal(plan.find((b) => b.cases.includes('a')).card_zoom, undefined);
});

test("the page's charts are zoomed once they're all drawn, and waited for", (t) => {
  const was = [globalThis.document, globalThis.window];
  t.after(() => { [globalThis.document, globalThis.window] = was; });
  const asked = [];
  const chart = (drawn) => ({ localName: 'ha-chart-base', chart: drawn ? {} : undefined, _zoomRange: [0, 100], clientWidth: 640, sampled: [], requestUpdate(what) { this.sampled.push([what, this._contentWidth ?? this.clientWidth]); }, zoom(a, b) { asked.push([a, b]); this._zoomRange = [a, b]; } });
  const page = (charts, name = 'hui-history-graph-card') => { globalThis.document = { querySelectorAll: () => [{ localName: name, shadowRoot: { querySelectorAll: () => charts } }] }; };
  globalThis.window = {};
  page([]);
  assert.equal(cardZoomSettle(false), 1);
  const two = [chart(true), chart(false)];
  page(two);
  assert.equal(cardZoomSettle(false), 1);
  assert.deepEqual(asked, [], 'not before all are drawn');
  two[1].chart = {};
  assert.equal(cardZoomSettle(false), 1);
  assert.deepEqual(asked, [[40, 60], [40, 60]]);
  assert.equal(cardZoomSettle(false), 1, 'moving');
  assert.deepEqual(two.map((c) => c.sampled), [[['data', 640]], [['data', 640]]], 'its lines are sampled for the width it has, once');
  globalThis.window.__gwCardZoomed -= 1500;
  assert.equal(cardZoomSettle(false), 0);
  two[0]._zoomRange = [0, 100];
  assert.equal(cardZoomSettle(false), 1, 'a chart made since');
  // A page's energy cards.
  for (const [name, zooms] of [['hui-energy-usage-graph-card', true], ['hui-power-sources-graph-card', true], ['hui-statistics-graph-card', true], ['hui-sensor-card', false]]) {
    asked.length = 0;
    const own = [chart(true)];
    page(own, name);
    cardZoomSettle(false);
    assert.equal(asked.length === 1, zooms, name);
  }
  page(two, 'ha-more-info-history');
  assert.equal(cardZoomSettle(false), 1, 'the dialog has its own');
});

test('a chart that was one narrow column when its data came samples its lines again', (t) => {
  const was = [globalThis.document, globalThis.window];
  t.after(() => { [globalThis.document, globalThis.window] = was; });
  const widths = [];
  const chart = { localName: 'ha-chart-base', chart: {}, _zoomRange: [40, 60], _contentWidth: 118, clientWidth: 118, requestUpdate() { widths.push(this._contentWidth); }, zoom() { assert.fail('it is zoomed'); } };
  globalThis.document = { querySelectorAll: () => [{ localName: 'hui-statistics-graph-card', shadowRoot: { querySelectorAll: () => [chart] } }] };
  globalThis.window = { __gwCardZoomed: performance.now() - 5000 };
  assert.equal(cardZoomSettle(false), 1);
  globalThis.window.__gwCardZoomed -= 5000;
  assert.equal(cardZoomSettle(false), 0);
  chart._contentWidth = 640;
  assert.equal(cardZoomSettle(false), 1, 'wider now, and drawn again');
  assert.deepEqual(widths, [118, 640]);
  globalThis.window.__gwCardZoomed -= 5000;
  assert.equal(cardZoomSettle(false), 0);
});
