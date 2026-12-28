import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { aliasTransitions, batchKey, batchManifest, planBatches, screenExtras, skipReason } from '../lib/batches.mjs';
import { beforeAsTransition, caseStorage, checkCaseKeys, energyCompare, marqueeMs, NOT_DRAWN, screenCompare } from '../lib/casekeys.mjs';
import { devicePlan, loadCases } from '../lib/corpus.mjs';
import { energyComparePending } from '../lib/devicepage.mjs';
import { webScreenKey } from '../lib/webcache.mjs';

const corpus = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url));
const graph = (id, more = {}) => ({ id, card: { type: 'energy-usage-graph', collection_key: 'energy_compared' }, fixture: {}, ...more });

test('a case that asks for what the device run does not know stops the plan (#4229)', () => {
  const unknown = graph('a', { energy_period: 'week' });
  assert.throws(() => checkCaseKeys(unknown), /a: the device run doesn't know `energy_period`/);
  assert.throws(() => devicePlan(corpus, [unknown]), /energy_period/);
  // One it knows, but that would do nothing as written.
  assert.throws(() => checkCaseKeys(graph('b', { panel_search: 'x' })), /`panel_search` does nothing in the device run without `panel_action`/);
  assert.throws(() => checkCaseKeys(graph('c', { more_info_tab: 'history' })), /without `more_info`/);
  assert.throws(() => checkCaseKeys(graph('d', { before: { states: {} }, transition: { states: {} } })), /both say what changes/);
  // A case the device run doesn't draw may ask for anything: it says so itself.
  assert.equal(devicePlan(corpus, [{ ...unknown, device: false, device_reason: '#1' }]).screens.length, 0);
});

test('every key the corpus uses is one the device run knows, and what it leaves out has a reason', () => {
  const cases = loadCases(corpus);
  for (const c of cases.filter((x) => !skipReason(x))) checkCaseKeys(c);
  for (const [key, why] of Object.entries(NOT_DRAWN)) assert.ok(why.length > 10, key);
});

test('the four compared cases and those with kept choices reach the screens they are drawn on (#4229)', () => {
  const cases = loadCases(corpus);
  const { screens } = devicePlan(corpus, cases);
  for (const key of ['energy_compare', 'storage']) {
    const asking = cases.filter((c) => c[key] && !skipReason(c));
    assert.ok(asking.length >= 3, key);
    for (const c of asking) {
      const on = screens.filter((s) => s.cases.includes(c.id));
      assert.ok(on.length && on.every((s) => JSON.stringify(s[key]) === JSON.stringify(c[key])), `${c.id}: ${key}`);
    }
    for (const s of screens.filter((x) => x[key])) assert.ok(s.cases.every((id) => asking.some((c) => c.id === id)), `${s.id}: a case that didn't ask for ${key}`);
  }
});

test('a compared card shares a screen only with cards compared the same way, and its picture has a key of its own', () => {
  const plain = graph('a');
  const previous = graph('b', { energy_compare: 'previous' });
  const yoy = graph('c', { energy_compare: 'yoy' });
  assert.equal(new Set([plain, previous, yoy].map(batchKey)).size, 3);
  assert.deepEqual(screenExtras(previous), { energy_compare: 'previous' });
  const other = { ...previous, id: 'd', card: { type: 'energy-solar-graph', collection_key: 'energy_b' } };
  assert.deepEqual(screenCompare([previous, other, previous]), { mode: 'previous', collections: ['energy_b', 'energy_compared'] });
  assert.equal(screenCompare([plain]), null);
  const plan = (c) => planBatches([c], { heightOf: () => 100 })[0];
  const key = (c) => webScreenKey({ batch: { ...plan(c), cases: ['x'] }, casesById: new Map([['x', c]]), home: {}, globalHash: 'g' });
  const same = (more) => ({ ...plain, ...more });
  // A screen that asks for neither keeps the key it had, so the stored pictures can outlive this (lib/keptset.mjs).
  assert.equal(key(same()), key(same({ energy_compare: undefined, storage: {} })));
  assert.equal(new Set([same(), same({ energy_compare: 'previous' }), same({ energy_compare: 'yoy' }), same({ storage: { a: '1' } })].map(key)).size, 4);
  assert.equal(batchManifest(plan(previous), [previous]).energy_compare, 'previous');
  assert.throws(() => energyCompare({ ...previous, energy_compare: 'week' }), /previous or yoy, not week/);
  assert.throws(() => energyCompare({ id: 'e', card: { type: 'tile' }, energy_compare: 'yoy' }), /collection_key/);
});

test("HA's collections are asked once each, when they have their first data, and are pending until the comparison is in", (t) => {
  const collection = (state) => ({
    state, compare: '', asked: 0,
    setCompare(mode) { this.compare = mode; },
    refresh() { this.asked++; return this.fails ? Promise.reject(new Error('no')) : Promise.resolve(); },
  });
  const a = collection({ compareMode: '' });
  const b = collection(undefined);
  globalThis.document = { querySelector: () => ({ hass: { connection: { _energy_a: a, _energy_b: b, _energy_other: collection({}) } } }) };
  t.after(() => { delete globalThis.document; });
  const ask = { mode: 'previous', collections: ['energy_a', 'energy_b'] };
  assert.equal(energyComparePending(ask), 2);
  assert.deepEqual([a.compare, a.asked, b.compare, b.asked], ['previous', 1, '', 0]);
  a.state = { compareMode: 'previous', startCompare: new Date(0) };
  b.fails = true;
  b.state = { compareMode: '' };
  assert.equal(energyComparePending(ask), 1);
  assert.equal(energyComparePending(ask), 1, 'one that was refused stays pending');
  assert.deepEqual([a.asked, b.asked], [1, 1]);
  assert.equal(energyComparePending({ mode: 'previous', collections: ['energy_gone'] }), 1);
});

test("what HA's page has kept is text, and never the devices charts' own settings", () => {
  assert.equal(caseStorage({ id: 'a' }), null);
  assert.equal(caseStorage({ id: 'a', storage: {} }), null);
  assert.throws(() => caseStorage({ id: 'a', storage: { 'energy-devices-graph-chart-type': '"pie"' } }), /can't hold energy-devices/);
  assert.throws(() => caseStorage({ id: 'a', storage: { gwCaseStorage: '[]' } }), /can't hold gwCaseStorage/);
  assert.throws(() => caseStorage({ id: 'a', storage: { x: true } }), /holds text/);
});

test('a case with `before` is drawn in those states first, then changes to its fixture', () => {
  const on = { state: 'on' };
  const c = { id: 'a', card: { type: 'tile', entity: 'light.a' }, before: { states: { 'light.a': { state: 'off' }, 'light.b': null } }, fixture: { states: { 'light.a': on, 'light.b': on, 'light.c': on } } };
  const t = beforeAsTransition(c);
  assert.deepEqual(t.fixture.states, { 'light.a': { state: 'off' }, 'light.c': on });
  assert.deepEqual(t.transition, { states: { 'light.a': on, 'light.b': on } });
  assert.ok(!('before' in t) && 'before' in c && c.fixture.states['light.b'], 'the case itself stays as it is');
  assert.equal(beforeAsTransition(graph('b')).transition, undefined);
  assert.ok(aliasTransitions([c])[0].transition);
  const { screens } = devicePlan(corpus, loadCases(corpus));
  for (const id of loadCases(corpus).filter((x) => x.before && !skipReason(x)).map((x) => x.id)) {
    assert.ok(screens.filter((s) => s.cases.includes(id)).every((s) => s.transition), id);
  }
});

test('a mid-scroll marquee case carries marquee_ms into its batch, manifest and web cache key (#4025)', () => {
  const plain = { id: 'a', card: { type: 'custom:bubble-card', card_type: 'button' }, fixture: {} };
  const mid = { ...plain, id: 'b', marquee_ms: 3500 };
  assert.equal(marqueeMs(plain), null);
  assert.equal(marqueeMs(mid), 3500);
  assert.throws(() => marqueeMs({ ...plain, marquee_ms: 0 }), /positive integer/);
  assert.throws(() => marqueeMs({ ...plain, marquee_ms: -100 }), /positive integer/);
  assert.throws(() => marqueeMs({ ...plain, marquee_ms: 3500, more_info: 'light.a' }), /plain card case/);
  assert.notEqual(batchKey(plain), batchKey(mid));
  assert.deepEqual(screenExtras(mid), { marquee_ms: 3500 });
  const plan = (c) => planBatches([c], { heightOf: () => 100 })[0];
  const key = (c) => webScreenKey({ batch: { ...plan(c), cases: ['x'] }, casesById: new Map([['x', c]]), home: {}, globalHash: 'g' });
  assert.notEqual(key(plain), key(mid));
  assert.equal(batchManifest(plan(mid), [mid]).marquee_ms, 3500);
});

test('DeviceParityRun reads every step the screens hand it', () => {
  const root = new URL('../../../', import.meta.url);
  const read = (f) => readFileSync(fileURLToPath(new URL(f, root)), 'utf8');
  const run = read('engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt');
  const next = read('tools/vitro-parity/device.mjs').split("          id: current.id,\n          url:")[1].split('\n        });')[0];
  const handed = [...next.matchAll(/\? \{ ([a-zA-Z]+):/g)].map((m) => m[1]).filter((k) => k !== 'skipWeb' && k !== 'viewport');
  assert.ok(handed.length > 15 && handed.includes('energyCompare') && handed.includes('storage'), handed.join());
  for (const key of handed) assert.ok(run.includes(`"${key}"`), key);
});
