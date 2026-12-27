import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { deviceMatrix, onlyFake } from '../lib/corpus.mjs';

const tiles = n => Array.from({ length: n }, (_, i) => ({ id: 'tile-' + i, card: { type: 'tile' } }));
const full = { mode: 'full', cases: [] };
const plan = (cases, selection = full) => deviceMatrix('.', selection, cases);
const count = ({ sizes }) => sizes.reduce((a, b) => a + b, 0);
const dialogs = n => tiles(n).map((c, i) => ({
  ...c, id: 'dialog-' + i, more_info: 'light.demo', device_viewports: ['narrow', 'compact', 'compact'],
}));

test('full and selected use the same packed screens and can exceed twelve shards', () => {
  const cases = [...dialogs(192), ...tiles(7)];
  const ids = cases.map(c => c.id).reverse();
  const all = plan(cases);
  assert.equal(count(all), 577);
  assert.ok(all.sizes.length > 12);
  assert.deepEqual(plan(cases, { mode: 'selected', cases: ids }), all);
  assert.equal(count(plan(cases, { mode: 'selected', cases: ['dialog-0'] })), 3);
  assert.equal(count(plan(cases, { mode: 'skip', cases: [] })), 0);
});

test('incomplete selections cannot silently shrink the matrix', () => {
  for (const input of [{}, { mode: 'selected', cases: [] }, { mode: 'selected', cases: ['unknown'] },
    { mode: 'selected', cases: ['tile-0', 'unknown'] }, { mode: 'selected', cases: ['tile-1', 'tile-1'] },
    { mode: 'full', cases: ['tile-0'] }, { mode: 'skip', cases: ['tile-0'] }]) {
    assert.throws(() => plan(tiles(2), input));
  }
});

test('matrix counts actual packed cards and skips frontend-only cases', () => {
  const cases = [...tiles(10), { id: 'skipped', card: { type: 'tile' }, route: 'frontend' }];
  assert.equal(count(plan(cases)), 1);
  cases[0].dark = false;
  assert.equal(count(plan(cases)), 2);
});

test('filter profiles and chrome viewports count once per distinct screen', () => {
  const panel = { id: 'panel', panel: '/history', panel_action: 'filter_types_scrolled', frames: ['s1'],
    device_viewports: ['compact', 'wide', 'compact'] };
  assert.equal(count(plan([panel])), 2);
  assert.equal(count(plan([{ ...panel, device_viewports: [] }])), 1);
  const view_config = { type: 'sections' };
  assert.equal(count(plan([
    { id: 'a', chrome: { sidebar: 'docked' }, device_viewports: ['wide', 'compact'], view_config },
    { id: 'b', chrome: { sidebar: 'always_hidden', action: 'drawer' }, device_viewports: ['narrow'], view_config },
  ])), 3);
});

test('viewport-heavy cases are sized by screens', () => {
  const panels = Array.from({ length: 35 }, (_, i) => ({ id: 'panel-' + i, panel: '/history',
    panel_action: 'add_target', frames: ['s1', 'tablet', 'mirror'] }));
  const views = Array.from({ length: 5 }, (_, i) => ({ id: 'view-' + i, view_config: { type: 'sections' } }));
  const matrix = plan([...dialogs(50), ...panels, ...views, ...tiles(7)]);
  assert.equal(count(matrix), 261);
  assert.ok(matrix.sizes.length >= 6);
});

test('each real narrow view costs a view screen for each viewport in the CI plan (#2227, #3567)', () => {
  const corpus = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url));
  for (const [id, screens] of [['view-sidebar', 3], ['view-masonry', 3], ['sections-sidebar-tabs', 2]]) {
    const { sizes, seconds } = deviceMatrix(corpus, { mode: 'selected', cases: [id] });
    assert.deepEqual(sizes, [screens], id);
    assert.deepEqual(seconds, [screens * 48], id);
  }
  const view = { id: 'view', view_config: { type: 'sidebar' } };
  assert.equal(count(plan([view])), 1);
  assert.equal(count(plan([{ ...view, device_viewports: ['narrow', 'narrow'] }])), 2);
});

test('toast cases plan and cost every viewport screen (#2213)', () => {
  const corpus = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url));
  for (const id of ['toast-single-dark', 'toast-action-light', 'toast-wrapped-dark']) {
    const { sizes, seconds } = deviceMatrix(corpus, { mode: 'selected', cases: [id] });
    assert.deepEqual(sizes, [2], id);
    assert.deepEqual(seconds, [2 * 20], id);
  }
});

test('action dialog cases plan and cost every viewport screen (#2212)', () => {
  const corpus = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url));
  for (const id of ['dialog-confirm-dark', 'dialog-code-number-dark', 'dialog-code-text-light', 'dialog-logbook-chain-dark']) {
    const { sizes, seconds } = deviceMatrix(corpus, { mode: 'selected', cases: [id] });
    // The dialog itself, and once more in each window its case names.
    const screens = 1 + JSON.parse(readFileSync(`${corpus}corpus/${id}.json`, 'utf8')).device_viewports.length;
    assert.ok(screens >= 2, id);
    assert.deepEqual(sizes, [screens], id);
    assert.deepEqual(seconds, [screens * 32], id);
  }
});

test('the emergency shard list covers at least the current full plan', () => {
  const workflow = readFileSync(new URL('../../../.github/workflows/pr.yml', import.meta.url), 'utf8');
  const fallback = JSON.parse(workflow.match(/outputs\.shards \|\| '(\[[\d, ]+\])'/)[1]);
  const corpus = fileURLToPath(new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url));
  assert.deepEqual(fallback, Array.from({ length: fallback.length }, (_, i) => i));
  assert.ok(fallback.length >= deviceMatrix(corpus, full).sizes.length);
});

test('a case with `storage` is refused on a real Home Assistant, which would not have it', () => {
  const kept = { id: 'energy-solar-graph-kept-combined', storage: { 'energy-combine-sources-_energy_x': 'true' } };
  assert.match(onlyFake(kept, false), /`storage` \(energy-combine-sources-_energy_x\) .* energy-solar-graph-kept-combined/);
  assert.equal(onlyFake(kept, true), null);
  assert.equal(onlyFake({ id: 'tile' }, false), null);
});
