import { test } from 'node:test';
import assert from 'node:assert/strict';
import { absentEntities, batchKey, batchView, customCards, halves, mergeFixture, planBatches, shard, skipReason } from '../lib/batches.mjs';

const light = (id, state, extra = {}) => ({
  id, card: { type: 'tile', entity: 'light.desk' },
  fixture: { states: { 'light.desk': { state, attributes: { friendly_name: 'Desk' } } }, entities: [{ ei: 'light.desk', di: 'dev-1' }], devices: [{ id: 'dev-1', name: 'Desk' }] },
  ...extra,
});
const sensor = (id) => ({ id, card: { type: 'tile', entity: 'sensor.t' }, fixture: { states: { 'sensor.t': { state: '21' } } } });

test('fixtures that agree merge; a disagreement leaves the batch alone', () => {
  const into = {};
  assert.equal(mergeFixture(into, light('a', 'on').fixture), true);
  assert.equal(mergeFixture(into, sensor('b').fixture), true);
  assert.deepEqual(Object.keys(into.states).sort(), ['light.desk', 'sensor.t']);
  const before = JSON.stringify(into);
  assert.equal(mergeFixture(into, light('c', 'off').fixture), false);
  assert.equal(JSON.stringify(into), before);
  // The same device under another name is a disagreement too.
  const other = light('d', 'on');
  other.fixture.devices = [{ id: 'dev-1', name: 'Lamp' }];
  assert.equal(mergeFixture(structuredClone(into), other.fixture), false);
});

test('the same entity in two states never shares a screen', () => {
  const b = planBatches([light('a', 'on'), light('b', 'off'), sensor('c')], { heightOf: () => 100, budget: 2400 });
  assert.equal(b.length, 2);
  assert.deepEqual(b[0].cases, ['a', 'c']);
  assert.deepEqual(b[1].cases, ['b']);
  assert.equal(b[0].fixture.states['light.desk'].state, 'on');
});

test("a case about a missing entity never finds it in another case's fixture", () => {
  const missing = { id: 'tile-missing', card: { type: 'tile', entity: 'light.desk' }, fixture: { states: {} } };
  assert.deepEqual([...absentEntities(missing, new Set(['light']))], ['light.desk']);
  for (const order of [[light('a', 'on'), missing], [missing, light('a', 'on')]]) {
    assert.equal(planBatches(order, { heightOf: () => 100, budget: 2400 }).length, 2);
  }
});

test('span, theme, color scheme, profile and user split batches', () => {
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), span: 2 }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), dark: false }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), theme: 'Glass' }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), fixture: { states: {}, admin: false } }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), fixture: { states: {}, user_data: { language: { language: 'de' } } } }));
});

test('the height budget and the card cap close a screen', () => {
  const cases = Array.from({ length: 10 }, (_, i) => ({ ...sensor(`s${i}`), fixture: { states: { [`sensor.t${i}`]: { state: '1' } } } }));
  assert.equal(planBatches(cases, { heightOf: () => 176, budget: 1000 }).length, 2); // 5 x (176 + 24)
  assert.equal(planBatches(cases, { heightOf: () => 10, budget: 1000, maxCards: 4 }).length, 3);
  // A case taller than the budget still gets a screen.
  assert.equal(planBatches([sensor('x')], { heightOf: () => 5000, budget: 1000 }).length, 1);
});

test('a screen holds a few community cards at most: each island is a browser page', () => {
  const bubble = (i) => ({ id: `bubble-${i}`, card: { type: 'custom:bubble-card', entity: `light.l${i}` }, fixture: { states: { [`light.l${i}`]: { state: 'on' } } } });
  const stack = { id: 'stack', card: { type: 'vertical-stack', cards: [{ type: 'custom:bar-card' }, { type: 'custom:bar-card' }] }, fixture: { states: {} } };
  assert.equal(customCards(stack), 2);
  const b = planBatches(Array.from({ length: 13 }, (_, i) => bubble(String(i).padStart(2, '0'))), { heightOf: () => 50, budget: 5000 });
  assert.deepEqual(b.map((x) => x.cases.length), [6, 6, 1]);
});

test('each card gets a section of its own, at its case width', () => {
  const v = batchView('b0', [sensor('a'), sensor('b')]);
  assert.equal(v.type, 'sections');
  assert.equal(v.max_columns, 1);
  assert.equal(v.sections.length, 2);
  assert.deepEqual(v.sections[1].cards, [sensor('b').card]);
  const wide = batchView('b1', [{ ...sensor('a'), span: 2 }]);
  assert.equal(wide.max_columns, 2);
  assert.equal(wide.sections[0].column_span, 2);
  // A whole view is its own screen, as written.
  const view = { id: 'd-x', view_config: { type: 'masonry', cards: [] }, fixture: { states: {} } };
  assert.equal(batchView('b2', [view]).type, 'masonry');
  assert.equal(planBatches([view, { ...view, id: 'd-y' }], { heightOf: () => 10, budget: 1000 }).length, 2);
});

test('More Info, stylesheet, frontend and transition cases are not drawn on the device', () => {
  assert.match(skipReason({ more_info: 'light.x' }), /More Info/);
  assert.match(skipReason({ resources: [] }), /stylesheets/);
  assert.match(skipReason({ route: 'frontend' }), /frontend/);
  assert.equal(skipReason({ route: 'island' }), null);
  assert.match(skipReason({ transition: { states: { 'light.x': null } } }), /transition/);
});

test('a failed batch splits in halves until the culprit is alone, and shards interleave', () => {
  assert.deepEqual(halves(['a', 'b', 'c']), [['a', 'b'], ['c']]);
  assert.deepEqual(halves(['a']), [['a']]);
  assert.deepEqual(shard([0, 1, 2, 3, 4], 1, 2), [1, 3]);
});
