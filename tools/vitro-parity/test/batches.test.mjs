import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { aliasTransitions, culprits, ISLAND_WIDTHS, rowsOf, widthsOf, absentEntities, batchKey, batchSections, batchView, customCards, freezesClock, gridTheme, GRID, GRID_THEME, halves, islandCards, mergeFixture, planBatches, profileLanguage, ROW_COLUMNS, sectionOrder, shard, sizedCard, skipReason, widthKey, withGridThemes, CANVAS, WIDTHS } from '../lib/batches.mjs';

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

test('theme, color scheme, profile and user split batches; a span no longer does', () => {
  assert.equal(batchKey(sensor('a')), batchKey({ ...sensor('b'), span: 2 }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), dark: false }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), theme: 'Glass' }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), fixture: { states: {}, admin: false } }));
  assert.notEqual(batchKey(sensor('a')), batchKey({ ...sensor('b'), fixture: { states: {}, user_data: { language: { language: 'de' } } } }));
});

test('the height budget and the card cap close a screen', () => {
  const cases = Array.from({ length: 10 }, (_, i) => ({ ...sensor(`s${i}`), fixture: { states: { [`sensor.t${i}`]: { state: '1' } } } }));
  assert.equal(planBatches(cases, { heightOf: () => 176, budget: 1000 }).length, 2); // 5 x (176 + 24) a screen
  assert.equal(planBatches(cases, { heightOf: () => 10, budget: 1000, maxCards: 4 }).length, 3);
  // A case taller than the budget still gets a screen.
  assert.equal(planBatches([sensor('x')], { heightOf: () => 5000, budget: 1000 }).length, 1);
});

test('a screen holds a few island pages at most: each island is a browser page, once per width', () => {
  const bubble = (i) => ({ id: `bubble-${i}`, route: 'island', card: { type: 'custom:bubble-card', entity: `light.l${i}` }, fixture: { states: { [`light.l${i}`]: { state: 'on' } } } });
  const stack = { id: 'stack', card: { type: 'vertical-stack', cards: [{ type: 'custom:bar-card' }, { type: 'custom:bar-card' }] }, fixture: { states: {} } };
  assert.equal(customCards(stack), 2);
  // Native: no island page. In islands: one a card, at every width.
  assert.equal(islandCards(stack), 0);
  assert.equal(islandCards({ ...stack, islands: true }), 2 * ISLAND_WIDTHS.length);
  assert.equal(islandCards(bubble('0')), ISLAND_WIDTHS.length);
  const b = planBatches(Array.from({ length: 9 }, (_, i) => bubble(String(i).padStart(2, '0'))), { heightOf: () => 50, budget: 5000 });
  assert.deepEqual(b.map((x) => x.cases.length), [6, 3]); // 12 island pages a screen (two widths a card), Vitro's own budget
  // A native port of a community card costs nothing extra.
  const native = (i) => ({ ...bubble(i), route: undefined });
  assert.equal(planBatches(Array.from({ length: 9 }, (_, i) => native(String(i))), { heightOf: () => 50, budget: 5000 }).length, 1);
});

test('every case is a section a width, three cases filling whole rows of six columns, its card filling the section', () => {
  const v = batchView('b0', [sensor('a'), sensor('b')]);
  assert.equal(v.type, 'sections');
  assert.equal(v.max_columns, 6);
  assert.equal(ROW_COLUMNS, 6);
  assert.equal(v.theme, GRID_THEME);
  assert.equal(v.sections.length, 2 * WIDTHS.length);
  // Two cases: a4 a2 | b4 b2 | a3 b3 | a1 b1.
  assert.deepEqual(v.sections.map((s) => s.column_span), [4, 2, 4, 2, 3, 3, 1, 1]);
  assert.deepEqual(v.sections[2].cards, [{ ...sensor('b').card, grid_options: { columns: 'full' } }]);
  assert.deepEqual(batchSections([sensor('a'), sensor('b')]).slice(0, 2), [{ case: 'a', width: 672 }, { case: 'a', width: 324 }]);
  // Three cases fill five whole rows: a4 a2 | b4 b2 | c4 c2 | a3 b3 | c3 a1 b1 c1.
  const three = sectionOrder([sensor('a'), sensor('b'), sensor('c')]);
  assert.deepEqual(three.map((s) => `${s.case}${s.span}`).join(' '), 'a4 a2 b4 b2 c4 c2 a3 b3 c3 a1 b1 c1');
  let used = 0;
  let rows = 1;
  for (const s of three) { if (used + s.span > 6) { rows++; used = 0; } used += s.span; }
  assert.deepEqual([rows, used], [5, 6]);
  // Every section is no wider than Vitro lays out (four columns), and one case alone still gets all four widths.
  assert.ok(sectionOrder([sensor('a'), sensor('b'), sensor('c'), sensor('d')]).every((s) => s.span <= 4));
  assert.deepEqual(batchView('b3', [sensor('a')]).sections.map((s) => s.column_span), [4, 2, 3, 1]);
  // A case's own theme stays, with the grid over it.
  const themed = batchView('b1', [{ ...sensor('a'), theme: 'Glass' }]);
  assert.equal(themed.theme, gridTheme('Glass').name);
  const themes = withGridThemes({ Glass: { 'primary-color': 'red' } });
  assert.equal(themes[gridTheme('Glass').name]['primary-color'], 'red');
  assert.equal(themes[gridTheme('Glass').name]['ha-view-sections-column-max-width'], `${GRID.column}px`);
  assert.equal(themes[GRID_THEME]['ha-view-sections-column-min-width'], `${GRID.column}px`);
  // A whole view is its own screen, as written, at the canvas's width.
  const view = { id: 'd-x', view_config: { type: 'masonry', cards: [] }, fixture: { states: {} } };
  assert.equal(batchView('b2', [view]).type, 'masonry');
  assert.equal(batchSections([view]), null);
  assert.equal(planBatches([view, { ...view, id: 'd-y' }], { heightOf: () => 10, budget: 1000 }).length, 2);
});

test('a card sized to a section: full width, or the same share of it when it sets its own columns', () => {
  assert.deepEqual(sizedCard({ type: 'tile' }, 5).grid_options, { columns: 'full' });
  assert.deepEqual(sizedCard({ type: 'tile', grid_options: { rows: 2 } }, 5).grid_options, { rows: 2, columns: 'full' });
  assert.deepEqual(sizedCard({ type: 'tile', grid_options: { columns: 3, rows: 1 } }, 5).grid_options, { columns: 15, rows: 1 });
  assert.deepEqual(sizedCard({ type: 'calendar', grid_options: { columns: 24 } }, 7).grid_options, { columns: 'full' });
  assert.deepEqual(sizedCard({ type: 'tile', grid_options: { columns: 6, max_columns: 9 } }, 2).grid_options, { columns: 12, max_columns: 18 });
});

test('the widths: six columns fit the canvas, each section is its width and holds its own grid, and the Kotlin report agrees', () => {
  assert.deepEqual(WIDTHS.map((w) => w.span * (GRID.column + GRID.gap) - GRID.gap), WIDTHS.map((w) => w.css));
  assert.ok(ROW_COLUMNS * (GRID.column + GRID.gap) - GRID.gap + 2 * GRID.gap <= CANVAS.width);
  // HA's column count, as hui-sections-view computes it, must reach all six (and Vitro lays out no more than six).
  assert.ok(Math.floor((CANVAS.width - 2 * GRID.gap + GRID.gap) / (GRID.column + GRID.gap)) >= ROW_COLUMNS);
  // A span-n section is a 12n-column grid with 8 px gaps: narrower than those gaps, its card would overflow it.
  for (const w of WIDTHS) assert.ok(w.css >= (12 * w.span - 1) * 8, `${w.css} px holds a ${12 * w.span}-column grid`);
  const kt = readFileSync(new URL('../../../engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/DeviceParityReportTest.kt', import.meta.url), 'utf8');
  assert.match(kt, new RegExp(`val WIDTHS = listOf\\(${WIDTHS.map((w) => w.css).join(', ')}\\)`));
  assert.equal(widthKey(WIDTHS[1]), 'w324');
  assert.equal(widthKey(null), 'view');
});

test('an island card is drawn at two widths, the narrow one and the common one, and packs beside the others', () => {
  const isl = { id: 'i', route: 'island', card: { type: 'custom:bar-card' }, fixture: { states: {} } };
  assert.deepEqual(widthsOf(isl).map((w) => w.css), [150, 498]);
  assert.deepEqual(widthsOf(sensor('a')).map((w) => w.css), WIDTHS.map((w) => w.css));
  assert.equal(rowsOf(isl), 4 / 6);
  // a4 a2 | i3 a3 | a1 i1: every section in a row of at most six columns.
  const order = sectionOrder([sensor('a'), isl]);
  assert.deepEqual(order.map((s) => `${s.case}${s.span}`).join(' '), 'a4 a2 a3 i3 a1 i1');
  assert.deepEqual(batchSections([sensor('a'), isl]).filter((s) => s.case === 'i').map((s) => s.width).sort(), [150, 498]);
});

test("the card Vitro's log names for HA's frontend is split out at once", () => {
  const auto = { id: 'auto', card: { type: 'custom:auto-entities', card: { type: 'entities' } } };
  const plain = { id: 'ent', card: { type: 'entities', entities: [] } };
  const reason = "Vitro doesn't draw a row `custom:auto-entities` matched: `entities` `entities[0]` (a `cover` entity) isn't drawn natively";
  assert.deepEqual(culprits(reason, [auto, plain, sensor('s')]), ['auto']);
  // A word that is also an option's name (`entities`) names no card; nothing named, or everything, splits in halves.
  assert.deepEqual(culprits('`entities` is too long', [plain, sensor('s')]), []);
  assert.deepEqual(culprits(reason, [auto]), []);
});

test('More Info, stylesheet and frontend cases are not drawn on the device; a transition is', () => {
  assert.match(skipReason({ more_info: 'light.x' }), /More Info/);
  assert.match(skipReason({ resources: [] }), /stylesheets/);
  assert.match(skipReason({ route: 'frontend' }), /frontend/);
  assert.equal(skipReason({ route: 'island' }), null);
  assert.equal(skipReason({ transition: { states: { 'light.x': null } } }), null);
});

const change = (c, states) => ({ ...c, transition: { states } });

test('a transition shares its screen with transitions only, and its change is the screen\'s', () => {
  const gone = change(light('t-gone', 'on'), { 'light.desk': null });
  const b = planBatches([gone, sensor('s')], { heightOf: () => 100, budget: 2400 });
  assert.equal(b.length, 2);
  const t = b.find((x) => x.cases.includes('t-gone'));
  assert.deepEqual(t.transition, { 'light.desk': null });
  assert.equal(b.find((x) => x.cases.includes('s')).transition, undefined);
  // Its states before are the fixture the screen opens with.
  assert.equal(t.fixture.states['light.desk'].state, 'on');
});

test("an entity a transition changes is on no other case of its screen, and the changes merge", () => {
  const gone = change(light('t-gone', 'on'), { 'light.desk': null });
  const off = change(light('t-off', 'on'), { 'light.desk': { state: 'unavailable' } });
  const other = change(sensor('t-sensor'), { 'sensor.t': { state: 'unavailable' } });
  const b = planBatches([gone, off, other], { heightOf: () => 100, budget: 2400 });
  assert.equal(b.length, 2);
  assert.deepEqual(b[0].cases, ['t-gone', 't-sensor']);
  assert.deepEqual(b[0].transition, { 'light.desk': null, 'sensor.t': { state: 'unavailable' } });
  assert.deepEqual(b[1].cases, ['t-off']);
  // A case whose entity appears (absent before) doesn't share a screen with one that has it.
  const appears = change({ id: 't-appears', card: { type: 'tile', entity: 'light.desk' }, fixture: { states: {} } }, { 'light.desk': { state: 'on' } });
  const steady = change(light('t-steady', 'on'), { 'sensor.t': null });
  assert.equal(planBatches([appears, steady, sensor('x')], { heightOf: () => 100, budget: 2400 }).filter((x) => x.transition).length, 2);
});

test('transitions of one entity get it under ids of their own, renamed wherever the case names it', () => {
  const lamp = (id, to) => change({
    id, title: `light.desk goes ${to}`, card: { type: 'tile', entity: 'light.desk', name: 'light.desk_lamp' },
    fixture: { states: { 'light.desk': { state: 'on' }, 'light.desk_lamp': { state: 'on' } }, entities: [{ ei: 'light.desk', pl: 'demo' }], history: { 'light.desk': {} } },
  }, { 'light.desk': to === 'gone' ? null : { state: to } });
  const [a, b, s] = aliasTransitions([lamp('t-a', 'gone'), lamp('t-b', 'unavailable'), sensor('s')]);
  assert.equal(a.card.entity, 'light.desk');
  assert.equal(a.aliases, undefined);
  assert.deepEqual(b.aliases, { 'light.desk': 'light.desk_tr2' });
  assert.equal(b.card.entity, 'light.desk_tr2');
  // A longer id it starts stays as it is.
  assert.equal(b.card.name, 'light.desk_lamp');
  assert.deepEqual(Object.keys(b.fixture.states).sort(), ['light.desk_lamp', 'light.desk_tr2']);
  assert.equal(b.fixture.entities[0].ei, 'light.desk_tr2');
  assert.deepEqual(Object.keys(b.fixture.history), ['light.desk_tr2']);
  assert.deepEqual(b.transition.states, { 'light.desk_tr2': { state: 'unavailable' } });
  assert.equal(b.id, 't-b');
  assert.deepEqual(s, sensor('s'));
  // So they share a screen.
  assert.equal(planBatches([a, b], { heightOf: () => 100, budget: 2400 }).length, 1);
});

test('a failed batch splits in halves until the culprit is alone, and shards interleave', () => {
  assert.deepEqual(halves(['a', 'b', 'c']), [['a', 'b'], ['c']]);
  assert.deepEqual(halves(['a']), [['a']]);
  assert.deepEqual(shard([0, 1, 2, 3, 4], 1, 2), [1, 3]);
});

test("a screen's profile language: the fixture's user data, else the home's, else none", () => {
  const de = { language: { language: 'de', number_format: 'decimal_comma' } };
  const fr = { language: { language: 'fr', number_format: 'space_comma' } };
  assert.equal(profileLanguage({ user_data: de }, { user_data: fr }), 'de');
  assert.equal(profileLanguage({}, { user_data: fr }), 'fr');
  assert.equal(profileLanguage(undefined, undefined), null);
  // A profile with no language key falls through to the home's, as fakehome.user_data answers it; one whose
  // language is null (a user with no profile) is none.
  assert.equal(profileLanguage({ user_data: { core: {} } }, { user_data: fr }), 'fr');
  assert.equal(profileLanguage({ user_data: { language: null } }, { user_data: fr }), null);
  // The batch a German case lands in carries it: the screen keys on user_data and keeps the first case's.
  const c = { id: 'locale-de-x', card: { type: 'tile', entity: 'sensor.t' }, fixture: { states: { 'sensor.t': { state: '21' } }, user_data: de } };
  const [b] = planBatches([c], { heightOf: () => 100, budget: 2400 });
  assert.equal(profileLanguage(b.fixture, {}), 'de');
});

const timer = (id, state, extra = {}) => ({
  id, card: { type: 'tile', entity: 'timer.laundry' },
  fixture: { states: { 'timer.laundry': { state, attributes: { friendly_name: 'Laundry', remaining: '0:12:34' } } } },
  ...extra,
});

test('the clocks stand still for a clock card and for an active timer, and for nothing else', () => {
  assert.equal(freezesClock({ id: 'clock', card: { type: 'clock', show_seconds: true } }), true);
  assert.equal(freezesClock({ id: 'in-a-stack', card: { type: 'vertical-stack', cards: [{ type: 'clock' }] } }), true);
  assert.equal(freezesClock({ id: 'a-view', view_config: { type: 'sections', sections: [{ cards: [{ type: 'clock' }] }] } }), true);
  assert.equal(freezesClock(timer('tile-timer', 'active')), true);
  // Paused and idle timers print a fixed time, and every other card keeps the emulator's clock.
  assert.equal(freezesClock(timer('tile-timer-paused', 'paused')), false);
  assert.equal(freezesClock(light('a', 'on')), false);
  assert.equal(freezesClock({ id: 'clock-weather', card: { type: 'custom:clock-weather-card' } }), false);
  // A case can say so itself, either way.
  assert.equal(freezesClock(light('a', 'on', { freeze_clock: true })), true);
  assert.equal(freezesClock({ id: 'clock', card: { type: 'clock' }, freeze_clock: false }), false);
});

test('a screen holds only cases that all freeze the clock, or none of them, and says which', () => {
  const clock = { id: 'clock', card: { type: 'clock' }, fixture: { states: {} } };
  const b = planBatches([light('a', 'on'), clock, timer('tile-timer', 'active'), sensor('s')], { heightOf: () => 100, budget: 2400 });
  assert.equal(b.length, 2);
  const frozen = b.find((x) => x.freeze_clock);
  const live = b.find((x) => !x.freeze_clock);
  assert.deepEqual(frozen.cases.sort(), ['clock', 'tile-timer']);
  assert.deepEqual(live.cases.sort(), ['a', 's']);
  assert.equal('freeze_clock' in live, false);
  assert.notEqual(batchKey(clock), batchKey(light('a', 'on')));
});

test('a whole view that reads the clock is its own frozen screen', () => {
  const view = { id: 'd-clock', view_config: { type: 'sections', sections: [{ cards: [{ type: 'clock' }] }] }, fixture: { states: {} } };
  const [b] = planBatches([view], { heightOf: () => 500, budget: 2400 });
  assert.equal(b.freeze_clock, true);
});

test('the corpus cases that read the clock are the ones the run freezes', () => {
  const dir = new URL('../../../engines/engine-vitro/src/test/parity/corpus/', import.meta.url);
  const load = (id) => ({ id, ...JSON.parse(readFileSync(new URL(`${id}.json`, dir), 'utf8')) });
  for (const id of ['tile-timer', 's-clock-show_seconds-true', 'clock', 'clock-date', 'locale-fr-clock', 'tile-timer-finishes-at']) assert.equal(freezesClock(load(id)), true, id);
  for (const id of ['tile-timer-paused', 'heading-badges-options']) assert.equal(freezesClock(load(id)), false, id);
});
