import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { aliasTransitions, batchManifest, batchSlots, caseTheme, CASE_THEME_PREFIX, viewThemeOf, withCaseThemes, batchManifestPath, fixtureForEngine, buttonCardTemplates, caseViewports, culprits, ISLAND_WIDTHS, rowsOf, widthsOf, absentEntities, batchKey, batchSections, batchView, customCards, flowRows, gridTheme, holdsClock, GRID, GRID_THEME, halves, islandArea, islandCards, islandLoad, MAX_ISLAND_AREA, MAX_ISLAND_LOAD, MAX_ISLANDS, mergeFixture, planBatches, profileLanguage, ROW_COLUMNS, DIALOG_KEY, screenExtras, sectionOrder, shard, shardPlan, screenCost, SCREENS_PER_SHARD, sizedCard, skipReason, sortByViewport, spillsRight, VIEWPORTS, widthKey, withGridThemes, CANVAS, WIDTHS } from '../lib/batches.mjs';
import { devicePlan, drawnHeights, heightOf as planHeightOf, hostRow, loadCases, refOf } from '../lib/corpus.mjs';

const light = (id, state, extra = {}) => ({
  id, card: { type: 'tile', entity: 'light.desk' },
  fixture: { states: { 'light.desk': { state, attributes: { friendly_name: 'Desk' } } }, entities: [{ ei: 'light.desk', di: 'dev-1' }], devices: [{ id: 'dev-1', name: 'Desk' }] },
  ...extra,
});
const sensor = (id) => ({ id, card: { type: 'tile', entity: 'sensor.t' }, fixture: { states: { 'sensor.t': { state: '21' } } } });

test('a fixture with a different set of loaded components gets its own screen', () => {
  const minimal = sensor('minimal');
  minimal.fixture.components = ['sensor'];
  const screens = planBatches([minimal, sensor('standard')], { heightOf: () => 100, budget: 2400 });
  assert.equal(screens.length, 2);
  assert.deepEqual(screens.find((b) => b.cases.includes('minimal')).fixture.components, ['sensor']);
  assert.equal(screens.find((b) => b.cases.includes('standard')).fixture.components, undefined);
});

test('a frontend patch is isolated to its own reference screen', () => {
  const cases = [sensor('stock'), sensor('patched'), sensor('other')];
  cases[1].fixture.oracle_patch = '#123';
  cases[2].fixture.oracle_patch = '#456';
  const batches = planBatches(cases, { heightOf: () => 100, budget: 2400 });
  assert.equal(batches.length, 3);
  for (const b of batches) {
    const c = cases.find((candidate) => candidate.id === b.cases[0]);
    assert.equal(b.fixture.oracle_patch, c.fixture.oracle_patch);
    if (b.fixture.oracle_patch) b.oraclePatchSha256 = 'a'.repeat(64);
    const manifest = batchManifest(b, [c]);
    assert.equal(manifest.oraclePatch, c.fixture.oracle_patch);
    assert.equal(manifest.oraclePatchSha256, b.oraclePatchSha256);
  }
  const b = batches.find((batch) => batch.fixture.oracle_patch === '#123');
  assert.deepEqual(fixtureForEngine(b, 'vitro'), cases[0].fixture);
  assert.deepEqual(fixtureForEngine(b, 'web'), cases[1].fixture);
});

test('only cases entering from the same warm-up card share a device screen', () => {
  const warm = { type: 'shopping-list', entity: 'todo.chores' };
  const cases = [sensor('cold'), ...['a', 'b'].map((id) => ({ ...sensor(id), warmup_card: warm })),
    { ...sensor('other'), warmup_card: { ...warm, entity: 'todo.other' } }];
  const screens = planBatches(cases, { heightOf: () => 100, budget: 2400 });
  assert.deepEqual(screens.map((s) => s.cases), [['a', 'b'], ['cold'], ['other']]);
});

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

test("a devices chart that is a donut alone never shares a screen with the others: HA's take its shape", () => {
  const chart = (id, modes) => ({ ...sensor(id), card: { type: 'energy-devices-graph', ...(modes ? { modes } : {}) } });
  const screens = planBatches([chart('both'), chart('donut', ['pie']), chart('bars', ['bar', 'pie'])], { heightOf: () => 100, budget: 2400 });
  assert.deepEqual(screens.map((s) => s.cases).sort(), [['bars', 'both'], ['donut']]);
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
  const b = planBatches(Array.from({ length: 9 }, (_, i) => bubble(String(i).padStart(2, '0'))), { heightOf: () => 50, budget: 5000, maxIslandLoad: Infinity });
  assert.deepEqual(b.map((x) => x.cases.length), [6, 3]); // 12 island pages a screen (two widths a card), Vitro's own budget
  // A native port of a community card costs nothing extra.
  const native = (i) => ({ ...bubble(i), route: undefined });
  assert.equal(planBatches(Array.from({ length: 9 }, (_, i) => native(String(i))), { heightOf: () => 50, budget: 5000 }).length, 1);
});

test("the five mini-media-player island cases of shard 6's b138 take two screens (#1721, provisional)", () => {
  // Shard 6's b138 (and shard 8's b140, four of them with two mushroom cards): ten islands, planned 180 px each (their
  // S1 reference), 648 x 180 = 116,640 px² a card, 583,200 for the five. On two of three runs CI's emulator starved
  // its window's buffer queue on that screen (13 dequeue timeouts on b138, 9 on b140) and no island page settled
  // within the wait. Three a screen at most (349,920 px²; four would be 466,560).
  const mmp = (id) => ({ id: `s-mini-media-player-${id}`, route: 'island', card: { type: 'custom:mini-media-player', entity: 'media_player.x' }, fixture: { states: { 'media_player.x': { state: 'playing' } } } });
  const five = ['background-empty', 'background-false', 'background-lounge', 'collapse-false', 'collapse-true'].map(mmp);
  const heightOf = (c) => 180 * rowsOf(c);
  assert.equal(five.reduce((a, c) => a + islandArea(c, 180), 0), 583_200);
  const screens = planBatches(five, { heightOf, budget: 5400, maxIslandLoad: Infinity }); // by their surface alone
  assert.deepEqual(screens.map((x) => x.cases), [
    ['s-mini-media-player-background-empty', 's-mini-media-player-background-false', 's-mini-media-player-background-lounge'],
    ['s-mini-media-player-collapse-false', 's-mini-media-player-collapse-true'],
  ]);
});

test("a screen holds so much island surface at most: tall chart islands split where as many small ones don't", () => {
  const island = (id) => ({ id, route: 'island', card: { type: 'custom:apexcharts-card', entity: 'sensor.p' }, fixture: { states: { 'sensor.p': { state: '1' } } } });
  // Two widths, 150 and 498 px: a card 360 px tall puts (150 + 498) x 360 on the screen, nothing for a native one.
  assert.equal(islandArea(island('a'), 360), 648 * 360);
  assert.equal(islandArea({ ...island('a'), route: undefined }, 360), 0);
  assert.equal(islandArea(island('a'), 0), 0);
  // A whole view: its islands at the canvas's width.
  assert.equal(islandArea({ ...island('v'), view_config: { cards: [] } }, 1000), 1080 * 1000);
  // Six charts, twelve island pages (MAX_ISLANDS), rows planned for a 360 px card: read back as 384 px (the row's gap
  // with it), 648 x 384 = 248,832 px² a chart, 1.49 million for six, past MAX_ISLAND_AREA. Split by their surface, one a
  // screen (two are past it, #1721), where six short ones (twelve pages too, 404,352 px²) share one screen.
  const row = (h) => Math.ceil(rowsOf(island('x')) * (h + 24));
  const charts = Array.from({ length: 6 }, (_, i) => island(`chart-${i}`));
  assert.equal(charts.reduce((n, c) => n + islandCards(c), 0), MAX_ISLANDS);
  assert.deepEqual(planBatches(charts, { heightOf: () => row(360), budget: 5400 }).map((x) => x.cases.length), [1, 1, 1, 1, 1, 1]);
  assert.deepEqual(planBatches(charts, { heightOf: () => row(80), budget: 5400 }).map((x) => x.cases.length), [6]);
  // The card's height read back from its row's (heightOf over rowsOf) is what's counted by default; [islandAreaOf] and
  // [maxIslandArea] can say otherwise.
  assert.deepEqual(planBatches(charts, { heightOf: () => row(360), budget: 5400, maxIslandArea: Infinity }).map((x) => x.cases.length), [6]);
  assert.deepEqual(planBatches(charts, { heightOf: () => row(80), budget: 5400, islandAreaOf: () => MAX_ISLAND_AREA / 3 }).map((x) => x.cases.length), [3, 3]);
  // A case whose islands alone are past the budget still gets a screen, and native cases still join it when ungrouped.
  const native = { id: 'tile-x', card: { type: 'tile', entity: 'sensor.p' }, fixture: { states: { 'sensor.p': { state: '1' } } } };
  const b = planBatches([island('big'), native], { heightOf: () => 100, budget: 5400, islandAreaOf: (c) => (c.id === 'big' ? 2 * MAX_ISLAND_AREA : 0), groupBy: () => '' });
  assert.deepEqual(b.map((x) => x.cases), [['big', 'tile-x']]);
  // A limit that isn't a number (`--max-island-area abc`) is refused, not taken as no limit.
  for (const bad of [NaN, 0, -1, 'abc']) {
    assert.throws(() => planBatches(charts, { heightOf: () => 100, maxIslandArea: bad }), /maxIslandArea/);
    assert.throws(() => planBatches(charts, { heightOf: () => 100, maxIslands: bad }), /maxIslands/);
  }
});

test('a screen holds so much island work at most: Bubble Card and mini-media-player pages count for three (#3564)', () => {
  const island = (type) => (_, i) => ({ id: `c-${String(i).padStart(2, '0')}`, route: 'island', card: { type, entity: 'light.a' }, fixture: { states: { 'light.a': { state: 'on' } } } });
  const plan = (cases, o = {}) => planBatches(cases, { heightOf: () => 50, budget: 5400, ...o });
  const pages = (screens, cases) => screens.map((b) => b.cases.reduce((n, id) => n + islandCards(cases.find((c) => c.id === id)), 0));
  for (const [type, most] of [['custom:bubble-card', 4], ['custom:mini-media-player', 4], ['custom:mushroom-light-card', MAX_ISLANDS]]) {
    const cases = Array.from({ length: 12 }, island(type));
    const screens = plan(cases);
    assert.equal(Math.max(...pages(screens, cases)), most, type);
    assert.deepEqual(screens.flatMap((b) => b.cases).sort(), cases.map((c) => c.id), `${type}: each case once`);
  }
  // Drawn natively it's no page, and no work.
  const native = Array.from({ length: 12 }, island('custom:bubble-card')).map((c) => ({ ...c, route: undefined }));
  assert.equal(islandLoad(native[0]), 0);
  assert.equal(plan(native).length, 1);
  // Together they share the budget, and a native case costs nothing.
  const mixed = [...Array.from({ length: 1 }, island('custom:bubble-card')), ...Array.from({ length: 5 }, island('custom:mushroom-light-card')), native[7]].map((c, i) => ({ ...c, id: `m-${i}` }));
  assert.deepEqual(plan(mixed, { groupBy: () => '' }).map((b) => b.cases.length), [5, 2]); // 6 + 3 x 2 (and the native one), then the rest
  // One case past the budget by itself still gets a screen.
  const stack = { ...island('custom:bubble-card')(null, 0), id: 'stack', card: { type: 'vertical-stack', cards: Array.from({ length: 4 }, () => ({ type: 'custom:bubble-card' })) } };
  assert.ok(islandLoad(stack) > MAX_ISLAND_LOAD);
  assert.deepEqual(plan([stack, ...native.slice(1, 3)], { groupBy: () => '' }).flatMap((b) => b.cases).sort(), ['c-01', 'c-02', 'stack']);
  for (const bad of [NaN, 0, -1]) assert.throws(() => plan([], { maxIslandLoad: bad }), /maxIslandLoad/);
});

test('only panels asking for a transition change, with one slot before and after', () => {
  const panels = aliasTransitions(loadCases(corpusDir).filter((c) => c.panel));
  const plan = (cases) => planBatches(cases, { heightOf: () => 100 });
  const plain = plan(panels.map(({ transition, ...c }) => c));
  const screens = plan(panels);
  const byId = new Map(panels.map((c) => [c.id, c]));
  assert.equal(screens.length, plain.length);
  assert.ok(panels.some((c) => c.transition));
  assert.ok(panels.some((c) => !c.transition));
  for (const [i, batch] of screens.entries()) {
    const c = byId.get(batch.cases[0]);
    const noCards = () => assert.fail('a panel never counts individual cards');
    assert.deepEqual(batchSlots(batch, c, noCards, noCards), { expectSlots: 1, expectBefore: c.transition ? 1 : null });
    if (!c.transition) {
      assert.deepEqual(batch, plain[i], c.id);
      continue;
    }
    assert.deepEqual(batch.transition, c.transition.states, c.id);
    assert.deepEqual(batch.fixture, plain[i].fixture, c.id);
    for (const engine of ['web', 'vitro']) {
      assert.deepEqual(fixtureForEngine(batch, engine).states, batch.fixture.states, c.id);
    }
  }
});

test('the corpus loses no case and draws none twice for its island work', () => {
  const drawn = (o) => devicePlan(corpusDir, loadCases(corpusDir), o);
  const key = ({ screens }) => screens.flatMap((b) => b.cases.map((id) => [id, b.viewport, b.onlyWidth?.css].join('|'))).sort();
  const now = drawn({});
  assert.deepEqual(key(now), key(drawn({ maxIslandLoad: Infinity })));
  assert.equal(new Set(key(now)).size, key(now).length);
  const byId = new Map(now.cases.map((c) => [c.id, c]));
  for (const b of now.screens) {
    const load = b.cases.reduce((n, id) => n + islandLoad(byId.get(id), b.onlyWidth), 0);
    assert.ok(load <= MAX_ISLAND_LOAD || b.cases.filter((id) => islandLoad(byId.get(id), b.onlyWidth)).length === 1, `${b.id}: ${load} pages' work`);
  }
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
  // A case's own theme variables (#3438) are a theme named after it, with the grid over it, and a screen of their own.
  const themeRows = { 'ha-section-grid-row-height': '64px', 'ha-section-grid-row-gap': '12px' };
  const own = { ...sensor('r'), theme_vars: themeRows };
  assert.equal(batchView('b4', [own]).theme, gridTheme(`${CASE_THEME_PREFIX}r`).name);
  assert.notEqual(batchKey(own), batchKey(sensor('a')));
  assert.notEqual(batchKey(own), batchKey({ ...sensor('a'), theme_vars: themeRows }));
  const withOwn = withGridThemes(withCaseThemes([own, sensor('a')], { Glass: { 'primary-color': 'red' } }));
  assert.deepEqual(withOwn[gridTheme(`${CASE_THEME_PREFIX}r`).name], { ...themeRows, ...withOwn[GRID_THEME] });
  assert.equal(withOwn.Glass['primary-color'], 'red');
  assert.throws(
    () => withCaseThemes([own], { [`${CASE_THEME_PREFIX}r`]: { 'primary-color': 'red' } }),
    /collides with a shared theme/,
  );
  // A whole view is its own screen, as written, at the canvas's width.
  const view = { id: 'd-x', view_config: { type: 'masonry', cards: [] }, fixture: { states: {} } };
  assert.equal(batchView('b2', [view]).type, 'masonry');
  assert.equal(batchSections([view]), null);
  assert.equal(planBatches([view, { ...view, id: 'd-y' }], { heightOf: () => 10, budget: 1000 }).length, 2);
});

// A layout-card grid of two tiles: at 150 px its second column runs past the section's right edge (#1597).
const grid = (id, extra = {}) => ({
  id, card: { type: 'custom:layout-card', layout_type: 'custom:grid-layout', layout: { 'grid-template-columns': '1fr 1fr' }, cards: [{ type: 'tile', entity: 'sensor.t' }, { type: 'tile', entity: 'sensor.t' }] },
  fixture: { states: { 'sensor.t': { state: '21' } } }, ...extra,
});
/** The spilling sections of [order] with another section after them in their row, as HA and Vitro lay it out. */
const blocked = (order, byId) => flowRows(order).flatMap((r) => r.items.slice(0, -1)).filter((s) => spillsRight(byId(s.case), s.width));

test("a layout-card grid, a media player's speech row, a Bubble separator with sub-buttons and timer presets spill past a narrow section", () => {
  assert.ok(spillsRight(grid('g'), 150));
  assert.ok(spillsRight(grid('g'), 324), 'two tiles with long names run past 324 px');
  assert.ok(!spillsRight(grid('g'), 498), 'wider sections hold its columns');
  const query = grid('q'); query.card.layout.mediaquery = { '(min-width: 0px)': { 'grid-template-columns': '1fr 1fr 1fr' } };
  assert.ok(spillsRight(query, 498), 'more columns by a media query');
  assert.ok(!spillsRight(query, 672));
  const speech = (tts) => ({ id: 'm', card: { type: 'vertical-stack', cards: [{ type: 'custom:mini-media-player', entity: 'media_player.t', ...(tts && { tts }) }] } });
  assert.ok(spillsRight(speech({ platform: 'alexa' }), 150), 'the Send button ends past the card');
  assert.ok(!spillsRight(speech({ platform: 'alexa' }), 324));
  assert.ok(!spillsRight(speech(null), 150));
  assert.ok(!spillsRight(sensor('s'), 150));
  const one = grid('g'); one.card.cards = one.card.cards.slice(0, 1);
  assert.ok(!spillsRight(one, 150), 'one card: one column');
  assert.ok(!spillsRight({ ...grid('g'), card: { ...grid('g').card, layout_type: 'masonry' } }, 150), 'masonry stacks its cards');
  assert.ok(spillsRight({ ...grid('g'), card: { type: 'vertical-stack', cards: [grid('g').card] } }, 150), 'inside a stack too');
  const sep = { id: 'sep', card: { type: 'custom:bubble-card', card_type: 'separator', sub_button: [{ entity: 'sensor.t' }, { entity: 'binary_sensor.d' }] } };
  assert.ok(spillsRight(sep, 150), 'Bubble separator sub-buttons run past 150 px');
  assert.ok(!spillsRight(sep, 498), 'wider section holds the separator sub-buttons');
  assert.ok(!spillsRight({ id: 'sep1', card: { type: 'custom:bubble-card', card_type: 'separator', sub_button: [{ entity: 'sensor.t' }] } }, 150), 'one sub-button fits');
  assert.ok(!spillsRight({ id: 'btn', card: { type: 'custom:bubble-card', card_type: 'button', sub_button: [{ entity: 'sensor.t' }, { entity: 'binary_sensor.d' }] } }, 150), 'only separator spills horizontally');
  const timer = (feature) => ({ id: 't', card: { type: 'vertical-stack', cards: [{ type: 'tile', entity: 'timer.oven', features: [{ type: 'timer-actions' }, feature] }] } });
  assert.deepEqual(WIDTHS.map((w) => spillsRight(timer({ type: 'timer-presets' }), w.css)), WIDTHS.map((w) => w.css <= 324), 'a row of presets runs past 324 px');
  assert.ok(!spillsRight(timer({ type: 'timer-presets', style: 'dropdown' }), 150), 'a dropdown stays in its card');
  assert.ok(spillsRight({ id: 'h-sv', card: { type: 'custom:horizon-card', language: 'sv' } }, 150), 'long translated horizon labels run past 150 px');
  assert.ok(!spillsRight({ id: 'h-sv', card: { type: 'custom:horizon-card', language: 'sv' } }, 324));
  assert.ok(!spillsRight({ id: 'h-en', card: { type: 'custom:horizon-card' } }, 150));
});

test("a spilling section ends its row, so its spill runs onto no other case; the rest pack as before", () => {
  // Three grids and a tile: exp/vitro's first fit put the three 150 px grids side by side, each spilling onto the next.
  const cases = [grid('g1'), grid('g2'), grid('g3'), sensor('s')];
  const byId = (id) => cases.find((c) => c.id === id);
  const order = sectionOrder(cases);
  assert.deepEqual(blocked(order, byId), []);
  // Every section once, and the screen no taller than first fit's five rows.
  assert.deepEqual(order.map((s) => `${s.case}${s.width}`).sort(), cases.flatMap((c) => WIDTHS.map((w) => `${c.id}${w.css}`)).sort());
  assert.ok(flowRows(order).length <= 7, `${flowRows(order).length} rows`);
  // Island grids (150 and 498 only): a 498 and the grid, a row each.
  const isl = [grid('i1', { route: 'island' }), grid('i2', { route: 'island' }), grid('i3', { route: 'island' })];
  assert.deepEqual(blocked(sectionOrder(isl), (id) => isl.find((c) => c.id === id)), []);
  // A screen without one keeps first fit's order.
  assert.deepEqual(sectionOrder([sensor('a'), sensor('b'), sensor('c')]).map((s) => `${s.case}${s.span}`).join(' '), 'a4 a2 b4 b2 c4 c2 a3 b3 c3 a1 b1 c1');
  assert.ok(sectionOrder([grid('g1'), sensor('s')]).every((s) => !('spills' in s)), 'sections keep their shape');
});

const parityRoot = new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url);
const corpusDir = decodeURIComponent(parityRoot.pathname).replace(/^\/([A-Za-z]:)/, '$1');

const corpusCase = (id) => ({ id, ...JSON.parse(readFileSync(new URL(`corpus/${id}.json`, parityRoot), 'utf8')) });

function planPair(pair) {
  const screens = planBatches(pair, { heightOf: (c) => planHeightOf(c, refOf(corpusDir, c.id)), groupBy: () => '' });
  const orders = screens.map((b) => sectionOrder(pair.filter((c) => b.cases.includes(c.id)), b.onlyWidth));
  for (const c of pair) {
    const widths = orders.flat().filter((s) => s.case === c.id).map((s) => s.width);
    assert.deepEqual(widths.sort((a, b) => a - b), widthsOf(c).map((w) => w.css));
  }
  return orders;
}

test('a centered layout-card column cannot spill left into the Living Room stack (#2707)', () => {
  const stack = corpusCase('s-horizontal-stack-title-living-room');
  const layout = corpusCase('s-layout-layout-card-margin-16px-4px');
  const pair = [stack, layout];
  const narrow = (s) => s.case === layout.id && s.width === GRID.column;
  const row = planPair(pair).flatMap((order) => flowRows(order)).find((r) => r.items.some(narrow));
  assert.ok(narrow(row.items[0]), 'the centered column needs clear space on its left');
  assert.equal(row.items.length, 1, 'the same column also overhangs on the right');
  layout.card.layout.width = GRID.column;
  assert.equal(planPair(pair).length, 1, 'a column fitting the slot can share the screen');
});

test('a wide layout-card column has a row to itself at every width where it overhangs (#2707)', () => {
  const layout = corpusCase('s-layout-layout-card-margin-16px-4px');
  for (const width of [400, 372, 546, 547, 720, 721]) {
    layout.card.layout.width = width;
    const [screen] = planBatches([layout], { heightOf: () => 200 });
    const sections = batchSections([layout]);
    assert.deepEqual(sections.map((s) => s.width).sort((a, b) => a - b), [150, 324, 498, 672]);
    const order = screen.view.sections.map((s, i) => ({ span: s.column_span, width: sections[i].width }));
    const rows = flowRows(order, screen.view.max_columns).map((r) => r.items.map((s) => s.width));
    for (const row of rows) {
      for (const slot of row) {
        if (width > slot + 48) assert.deepEqual(row, [slot], `${width}px column overhangs the ${slot}px slot`);
      }
    }
    if (width === 372) assert.deepEqual(rows, [[498], [672, 324], [150]], 'exactly one gap on either side still fits');
  }
});

test('each width of a fixed Bubble stack gets its own viewport and report section (#3314)', () => {
  const person = corpusCase('picture-image-entity-person');
  const stack = corpusCase('s-bubble-card_type-horizontal-buttons-stack');
  const containers = ['vertical-stack', 'horizontal-stack', 'grid'].map((type) => ({ type, cards: [stack.card] }));
  const conditional = { type: 'conditional', conditions: [], card: stack.card };
  for (const card of [stack.card, ...containers, conditional]) {
    const overlay = { ...stack, card };
    const screens = planBatches([overlay, person], { heightOf: () => 100 });
    const isolated = screens.filter((b) => b.cases.includes(overlay.id));
    assert.equal(isolated.length, ISLAND_WIDTHS.length, card.type);
    assert.equal(screens.length, isolated.length + 1);
    for (const [i, batch] of isolated.entries()) {
      const width = ISLAND_WIDTHS[i];
      assert.deepEqual(batch.cases, [overlay.id]);
      assert.equal(islandCards(overlay, batch.onlyWidth), 1);
      assert.equal(islandArea(overlay, 100, batch.onlyWidth), width.css * 100);
      assert.deepEqual(batch.view.sections.map((s) => s.column_span), [width.span]);
      assert.deepEqual(batchManifest(batch, [overlay]).sections, [{ case: overlay.id, width: width.css }]);
    }
  }
  stack.card.card_type = 'button';
  assert.equal(planPair([person, stack]).length, 1, 'an ordinary Bubble button can share the screen');
});

test('a fixed-row ApexCharts island cannot paint down through a transparent Mushroom title (#2704)', () => {
  const chart = corpusCase('x-census-apexcharts-card-day-power-annotated');
  const title = corpusCase('x-census-mushroom-title-cardmod');
  const pair = [chart, title];
  for (const order of planPair(pair)) {
    for (const row of flowRows(order).slice(0, -1)) {
      assert.ok(!row.items.some((s) => s.case === chart.id), 'the chart must have clear space below it');
    }
  }
  chart.card.grid_options.rows = 'auto';
  assert.equal(planPair(pair).length, 1, 'an auto-height chart can still share the screen');
});

test('Bubble Card scrolling and wrapping stay distinct even at the widest device width', () => {
  const name = (arm) => refOf(corpusDir, `s-bubble-scrolling_effect-${arm}`).texts[0];
  const wrapped = name('false');
  const widest = Math.max(...WIDTHS.map((width) => width.css));
  for (const arm of ['true', 'unset']) {
    const scrolling = name(arm);
    assert.equal(scrolling.text, wrapped.text);
    // Even without the icon and padding, the full line must overflow the card.
    assert.ok(scrolling.w > widest, `${arm}: ${scrolling.w}px fits a ${widest}px card`);
    assert.equal(scrolling.clipped, true);
    assert.ok(wrapped.h > scrolling.h);
  }
});

test("on the whole corpus, as the device run packs it, no spilling section has a case after it in its row", () => {
  const cases = aliasTransitions(loadCases(corpusDir)).filter((c) => !skipReason(c));
  const byId = new Map(cases.map((c) => [c.id, c]));
  const screens = planBatches(cases, { heightOf: (c) => planHeightOf(c, refOf(corpusDir, c.id)), budget: CANVAS.height, maxCards: 60, prefix: 'b' });
  let spilling = 0;
  for (const b of screens) {
    const cs = b.cases.map((id) => byId.get(id));
    if (batchSections(cs, b.onlyWidth) === null) continue;
    const order = sectionOrder(cs, b.onlyWidth);
    spilling += order.filter((s) => spillsRight(byId.get(s.case), s.width)).length;
    assert.deepEqual(blocked(order, (id) => byId.get(id)).map((s) => `${b.id}: w${s.width}/${s.case}`), []);
  }
  assert.ok(spilling >= 50, `${spilling} spilling sections`);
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
  // A More Info case's dialog has a key of its own, which the report and its known list take too.
  assert.match(kt, new RegExp(`const val DIALOG = "${DIALOG_KEY}"`));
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

test("frontend cases are not drawn on the device; More Info, stylesheet and transition cases are", () => {
  assert.equal(skipReason({ more_info: 'light.x' }), null);
  assert.equal(skipReason({ resources: [{ type: 'css', url: '/local/vitro-harness-fixtures/fonts/a.css' }] }), null);
  assert.match(skipReason({ route: 'frontend' }), /frontend/);
  assert.match(skipReason({ view_config: { type: 'sections' }, device: false, device_reason: 'a whole view sums sub-pixel offsets (#1687)' }), /host.*#1687/);
  assert.equal(skipReason({ view_config: { type: 'sections' }, device: true }), null);
  assert.equal(skipReason({ route: 'island' }), null);
  assert.equal(skipReason({ transition: { states: { 'light.x': null } } }), null);
});

test('a More Info case is a screen of its own that names its entity, its cards drawn at every width', () => {
  const mi = (id, entity) => ({ ...sensor(id), more_info: entity });
  const b = planBatches([sensor('a'), mi('m1', 'sensor.t'), mi('m2', 'sensor.t'), sensor('b')], { heightOf: () => 100, budget: 5400 });
  assert.deepEqual(b.map((x) => x.cases), [['a', 'b'], ['m1'], ['m2']]);
  const m1 = b.find((x) => x.cases[0] === 'm1');
  assert.equal(m1.more_info, 'sensor.t');
  assert.equal(b.find((x) => x.cases[0] === 'a').more_info, undefined);
  assert.equal(m1.view.sections.length, WIDTHS.length);
  assert.notEqual(batchKey(mi('m1', 'sensor.t')), batchKey(mi('m2', 'sensor.t')));
});

test('cases with their own stylesheets share a screen only with cases of the same ones, which the screen names', () => {
  const css = (url) => [{ type: 'css', url: `/local/vitro-harness-fixtures/fonts/${url}` }];
  const withCss = (id, url) => ({ ...sensor(id), resources: css(url) });
  const b = planBatches([sensor('a'), withCss('f1', 'a.css'), withCss('f2', 'a.css'), withCss('f3', 'b.css')], { heightOf: () => 100, budget: 5400 });
  assert.deepEqual(b.map((x) => x.cases), [['a'], ['f1', 'f2'], ['f3']]);
  assert.equal(b[0].resources, undefined);
  assert.deepEqual(b[1].resources, css('a.css'));
  assert.deepEqual(b[2].resources, css('b.css'));
  assert.notEqual(batchKey(sensor('a')), batchKey(withCss('f', 'a.css')));
  // No stylesheets is the same key as an empty list: one screen.
  assert.equal(batchKey(sensor('a')), batchKey({ ...sensor('a'), resources: [] }));
  assert.deepEqual(screenExtras({ ...sensor('x'), resources: [], more_info: 'sensor.t' }), { more_info: 'sensor.t' });
});

test('every corpus case the device skipped for More Info or stylesheets is drawn now', () => {
  const dir = new URL('../../../engines/engine-vitro/src/test/parity/corpus/', import.meta.url);
  const cases = readdirSync(dir).filter((f) => f.endsWith('.json')).map((f) => ({ id: f.slice(0, -5), ...JSON.parse(readFileSync(new URL(f, dir), 'utf8')) }));
  const moreInfo = cases.filter((c) => c.more_info);
  const sheets = cases.filter((c) => c.resources?.length);
  assert.ok(moreInfo.length >= 24 && sheets.length >= 3, `${moreInfo.length} More Info, ${sheets.length} stylesheet cases`);
  for (const c of [...moreInfo, ...sheets].filter((x) => x.route !== 'frontend')) assert.equal(skipReason(c), null, c.id);
});

test('the alarm and both vacuum states reach the tall bottom sheet as well as the centered dialog (#1012)', () => {
  const dir = new URL('../../../engines/engine-vitro/src/test/parity/corpus/', import.meta.url);
  for (const id of ['more-info-alarm-disarmed', 'more-info-vacuum-cleaning', 'more-info-vacuum-docked']) {
    const c = { id, ...JSON.parse(readFileSync(new URL(`${id}.json`, dir), 'utf8')) };
    assert.equal(skipReason(c), null, id);
    assert.ok(c.more_info, id);
    const screens = planBatches([c], { heightOf: () => 200 }).filter((b) => b.more_info === c.more_info);
    assert.ok(screens.some((b) => !b.viewport), `${id} centered dialog`);
    assert.ok(screens.some((b) => b.viewport === 'narrow' && b.canvas.width <= 870 && b.canvas.height > b.canvas.width),
      `${id} tall bottom sheet`);
  }
});

test('switch groups in both themes keep the centered dialog and exercise the compact sheet (#2231)', () => {
  const dir = new URL('../../../engines/engine-vitro/src/test/parity/corpus/', import.meta.url);
  for (const id of ['more-info-switch-group-members', 'more-info-switch-group-members-light']) {
    const c = { id, ...JSON.parse(readFileSync(new URL(`${id}.json`, dir), 'utf8')) };
    const screens = planBatches([c], { heightOf: () => 200 }).filter((b) => b.more_info === c.more_info);
    assert.ok(screens.some((b) => !b.viewport), id);
    assert.ok(screens.some((b) => b.viewport === 'compact'), id);
  }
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
  const screens = Array.from({ length: 5 }, (_, i) => ({ id: i, cases: ['tile'] }));
  assert.deepEqual(shard(screens, 0, 2).map(b => b.id), [0, 3, 4]);
  assert.deepEqual(shard(screens, 1, 2).map(b => b.id), [1, 2]);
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

test("every case's clock stands still, unless it says so", () => {
  assert.equal(holdsClock({ id: 'clock', card: { type: 'clock', show_seconds: true } }), true);
  assert.equal(holdsClock(timer('tile-timer', 'active')), true);
  // Not only the cards that show the time: a playing media player's position reads the clock too, and so does a view.
  assert.equal(holdsClock({ id: 'media', card: { type: 'media-control', entity: 'media_player.x' } }), true);
  assert.equal(holdsClock({ id: 'a-view', view_config: { type: 'sections', sections: [] } }), true);
  assert.equal(holdsClock(light('a', 'on')), true);
  assert.equal(holdsClock(light('a', 'on', { freeze_clock: true })), true);
  assert.equal(holdsClock(light('a', 'on', { freeze_clock: false })), false);
});

test("a case on the running clock gets a screen of its own kind, and only that screen says so", () => {
  const live = light('b', 'on', { freeze_clock: false });
  const b = planBatches([light('a', 'on'), { id: 'clock', card: { type: 'clock' }, fixture: { states: {} } }, timer('tile-timer', 'active'), sensor('s'), live], { heightOf: () => 100, budget: 2400, groupBy: () => '' });
  assert.equal(b.length, 2);
  const running = b.find((x) => x.live_clock);
  const held = b.find((x) => !x.live_clock);
  assert.deepEqual(running.cases, ['b']);
  assert.deepEqual(held.cases.sort(), ['a', 'clock', 's', 'tile-timer']);
  assert.equal('live_clock' in held, false);
  assert.notEqual(batchKey(live), batchKey(light('a', 'on')));
  // A clock and a light share a screen now: both are held.
  assert.equal(batchKey({ id: 'clock', card: { type: 'clock' }, fixture: { states: {} } }), batchKey(light('a', 'on')));
});

test('packed screens group by card type so adding a case does not shift unrelated types', () => {
  const pe = (id) => ({ id, card: { type: 'picture-elements', image: '/local/a.png', elements: [] }, fixture: { states: {} } });
  const before = planBatches([sensor('tile-a'), sensor('tile-b')], { heightOf: () => 100, budget: 2400 });
  const after = planBatches([pe('picture-elements-new'), sensor('tile-a'), sensor('tile-b')], { heightOf: () => 100, budget: 2400 });
  assert.deepEqual(after.map((x) => x.cases), [['picture-elements-new'], ['tile-a', 'tile-b']]);
  assert.deepEqual(before.map((x) => x.cases), [['tile-a', 'tile-b']]);
});

test("no corpus case keeps the running clock (one that does needs a reason in its title)", () => {
  const dir = new URL('../../../engines/engine-vitro/src/test/parity/corpus/', import.meta.url);
  const live = readdirSync(dir).filter((f) => f.endsWith('.json')).filter((f) => JSON.parse(readFileSync(new URL(f, dir), 'utf8')).freeze_clock === false);
  assert.deepEqual(live, []);
});

// Any case the device skips must say why, with the issue that brings it back, and be a view: a card case's
// device run is the gate itself.
function checkOffDeviceCases(cases) {
  for (const c of cases.filter((x) => x.device === false)) {
    // A view, or a page (a panel case, #1736): the device canvas draws cards at its widths, not whole pages.
    assert.ok(c.view_config || c.panel, `${c.id}: only a view or a panel case may be judged on the host alone`);
    assert.match(c.device_reason || '', /#\d+/, `${c.id}: its device_reason names the issue that brings it back`);
  }
}

test('a case off the device is a view or a panel with a reason naming its issue', () => {
  const corpus = new URL('../../../engines/engine-vitro/src/test/parity/', import.meta.url);
  checkOffDeviceCases(loadCases(decodeURIComponent(corpus.pathname).replace(/^\/([A-Za-z]:)/, '$1')));
  // A future view case skipped with a reason naming its issue is allowed; cards or unlinked reasons are rejected.
  checkOffDeviceCases([{ id: 'view-ok', device: false, view_config: { cards: [] }, device_reason: 'tracked in #9999' }]);
  checkOffDeviceCases([{ id: 'panel-ok', device: false, panel: '/history', device_reason: 'a page (#1736)' }]);
  assert.throws(() => checkOffDeviceCases([{ id: 'card-bad', device: false, card: { type: 'tile' }, device_reason: '#9999' }]));
  assert.throws(() => checkOffDeviceCases([{ id: 'view-no-issue', device: false, view_config: { cards: [] }, device_reason: 'flaky' }]));
});

// #1599: the device run seeded its dashboard with views only, so every button-card naming a template threw "template
// is missing" in HA and in Vitro alike, and the census cases compared two error cards. The cases' templates sit at the
// top of the device dashboard too, as capture.mjs puts them on the one HA's references are captured from.
test('the cases\' button-card templates go at the top of the device dashboard, and two that differ fail', () => {
  const row = { show_state: true, layout: 'name_state' };
  const a = { id: 'a', card: { type: 'custom:button-card', template: 'row' }, button_card_templates: { row } };
  const b = { id: 'b', card: { type: 'custom:button-card', template: ['row', 'big'] }, button_card_templates: { row, big: { size: '40%' } } };
  assert.deepEqual(buttonCardTemplates([a, b, sensor('c')]), { row, big: { size: '40%' } });
  assert.deepEqual(buttonCardTemplates([sensor('c')]), {});
  const other = { id: 'd', card: { type: 'custom:button-card', template: 'row' }, button_card_templates: { row: { show_state: false } } };
  assert.throws(() => buttonCardTemplates([a, other]), /d: button-card template row is defined differently by another case/);
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(device, /dashboard: \{ title: 'Vitro device parity', \.\.\.dashboardTemplates, views:/, 'the device dashboard carries them');
  assert.match(device, /buttonCardTemplates\(cases\)/, 'from every case of the run, so a screen split later still has its own');
  // Checked as the cases load: a conflict fails before the emulator is set up or the fake server started, so it
  // leaves neither changed (Codacy on #1801).
  assert.ok(device.indexOf('buttonCardTemplates(cases)') < device.indexOf('await prepare();'), 'before the emulator is set up');
  assert.ok(device.indexOf('buttonCardTemplates(cases)') < device.indexOf('await startFakeServer('), 'before the fake server starts');
});

test('panel and bottom-sheet viewports fit inside the emulator skin and stay grouped by size (#2122)', () => {
  // All viewport profiles fit inside CANVAS (1080x5400 CSS at 1.5 = 1620x8100 px) with no density change.
  assert.deepEqual(Object.keys(VIEWPORTS).sort(), ['compact', 'handset', 'narrow', 'phone', 'phone-tall', 'small', 'square', 'wide', 'wide-tall']);
  for (const vp of Object.values(VIEWPORTS)) {
    assert.equal(vp.density, CANVAS.density);
    assert.ok(vp.width <= CANVAS.width, `${vp.id} width ${vp.width} <= ${CANVAS.width}`);
    assert.ok(vp.height <= CANVAS.height, `${vp.id} height ${vp.height} <= ${CANVAS.height}`);
  }
  for (const width of ['phone', 'wide']) {
    const tall = VIEWPORTS[`${width}-tall`];
    assert.equal(tall.width, VIEWPORTS[width].width);
    assert.ok(tall.height > VIEWPORTS[width].height);
  }
  const narrowPanel = { id: 'history-panel-narrow', panel: '/history?entity_id=sensor.t', frames: ['mirror'], fixture: { states: {} } };
  const widePanel = { id: 'history-panel', panel: '/history?entity_id=sensor.t', frames: ['s1', 'tablet'], fixture: { states: {} } };
  const picker = {
    id: 'history-panel-picker-layout-dark', panel: '/history', panel_action: 'add_target', panel_search: 'kit',
    frames: ['s1', 'tablet'], regions: [{ name: 'area-row', row: 'Hall' }], fixture: { states: {} },
  };
  const stored = {
    id: 'history-panel-stored-dark', panel: '/history', frames: ['s1', 'tablet', 'mirror'],
    recorder: { historyPickedValue: { entity_id: ['sensor.t'] } }, fixture: { states: {} },
  };
  const sheetMoreInfo = {
    id: 'more-info-timer-active', card: { type: 'tile', entity: 'timer.a' }, more_info: 'timer.a',
    device_viewports: ['narrow', 'compact'], fixture: { states: { 'timer.a': { state: 'active' } } },
  };
  assert.deepEqual(caseViewports({ ...picker, frames: ['s1'], panel_action: 'filter_types_scrolled',
    device_viewports: ['compact', 'wide'] }), ['compact', 'wide']);
  assert.deepEqual(caseViewports(narrowPanel), ['narrow']);
  assert.deepEqual(caseViewports(widePanel), ['wide']);
  assert.deepEqual(caseViewports(picker), ['compact', 'wide']);
  assert.deepEqual(caseViewports(stored), ['narrow', 'wide']);
  assert.deepEqual(caseViewports(sheetMoreInfo), ['narrow', 'compact']);

  const batches = planBatches([sensor('a'), narrowPanel, widePanel, picker, stored, sheetMoreInfo], { heightOf: () => 200, budget: 5400 });
  // 1 card batch + 1 narrow panel + 1 wide panel + 2 picker viewports + 2 stored viewports + 1 centered dialog + 2 bottom sheets = 10 screens.
  assert.equal(batches.length, 10);
  const pickerCompact = batches.find((b) => b.cases[0] === 'history-panel-picker-layout-dark' && b.viewport === 'compact');
  assert.ok(pickerCompact);
  assert.equal(pickerCompact.panel, '/history');
  assert.equal(pickerCompact.panel_action, 'add_target');
  assert.equal(pickerCompact.panel_search, 'kit');
  assert.deepEqual(pickerCompact.regions, [{ name: 'area-row', row: 'Hall' }]);
  assert.deepEqual(pickerCompact.canvas, VIEWPORTS.compact);
  assert.deepEqual(pickerCompact.view.cards, []);
  assert.equal(batchSections([picker]), null);
  const storedNarrow = batches.find((b) => b.cases[0] === 'history-panel-stored-dark' && b.viewport === 'narrow');
  assert.deepEqual(storedNarrow.recorder, stored.recorder);
  const miViewports = batches.filter((b) => b.cases[0] === 'more-info-timer-active').map((b) => b.viewport || 'default').sort();
  assert.deepEqual(miViewports, ['compact', 'default', 'narrow']);

  // Sorting a shard's queue groups batches by viewport so wm size changes at most three times.
  const ordered = sortByViewport(batches);
  const transitions = ordered.reduce((n, b, i) => (i > 0 && (b.viewport || null) !== (ordered[i - 1].viewport || null) ? n + 1 : n), 0);
  assert.equal(transitions, 3);
  assert.equal(ordered[0].viewport || null, null);
});

test('a zoomed case keeps its device pixels, shares no screen with another zoom, and comes last (#4239)', () => {
  const cards = { ...sensor('b'), frames: [], zoom: 1.25 };
  const chrome = { ...sensor('c'), card: undefined, frames: [], zoom: 2, device_viewports: ['wide'], chrome: { sidebar: 'docked' }, view_config: { cards: [] } };
  const batches = sortByViewport(planBatches([chrome, cards, sensor('a'), { ...sensor('d'), device_viewports: undefined }], { heightOf: () => 200, budget: 5400 }));
  assert.deepEqual(batches.map((b) => [b.cases, b.zoom ?? 0]), [[['a', 'd'], 0], [['b'], 1.25], [['c'], 2]]);
  assert.deepEqual(batches.map((b) => b.canvas), [undefined,
    { width: 1296, height: 6480, density: 1.25 }, { id: 'wide', width: 810, height: 540, density: 2 }]);
  const plain = { ...sensor('b'), frames: [] };
  assert.equal(planBatches([plain], { heightOf: () => 200, budget: 5400 })[0].zoom, undefined);
  for (const bad of [{ zoom: '2' }, { zoom: 9 }, { zoom: 2 }, { zoom: 1.25, frames: ['s1'] }]) {
    assert.throws(() => planBatches([{ ...plain, ...bad }], { heightOf: () => 200, budget: 5400 }), /`zoom`/);
  }
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(device, /if \(next && \(next\.zoom \|\| 0\) !== startZoom\)/);
});

test('chrome cases expand by device_viewports without a default canvas screen and carry a deterministic dashboard (#2211)', () => {
  const headerCase = {
    id: 'chrome-header-dark',
    frames: [],
    device_viewports: ['wide', 'narrow'],
    chrome: { sidebar: 'always_hidden' },
    view_config: { title: 'Living room', type: 'sections', sections: [] },
    fixture: { states: {} },
  };
  const tabsCase = {
    id: 'chrome-header-tabs-dark',
    frames: [],
    device_viewports: ['wide'],
    chrome: {
      sidebar: 'always_hidden',
      views: [
        { title: 'Home', type: 'sections', sections: [] },
        { title: 'Climate', type: 'sections', sections: [] },
      ],
    },
    view_config: { title: 'Home', type: 'sections', sections: [] },
    fixture: { states: {} },
  };
  const sidebarCase = {
    id: 'chrome-sidebar-docked-dark',
    frames: [],
    device_viewports: ['wide', 'compact'],
    chrome: { sidebar: 'docked' },
    view_config: { title: 'Living room', type: 'sections', sections: [] },
    fixture: { states: {} },
  };
  assert.deepEqual(caseViewports(headerCase), ['wide', 'narrow']);
  assert.deepEqual(caseViewports(tabsCase), ['wide']);
  assert.deepEqual(caseViewports(sidebarCase), ['wide', 'compact']);

  const batches = planBatches([headerCase, tabsCase, sidebarCase], { heightOf: () => 200, budget: 5400 });
  // 2 + 1 + 2 = 5 screens (no extra default CANVAS screen).
  assert.equal(batches.length, 5);
  const hdrWide = batches.find((b) => b.cases[0] === 'chrome-header-dark' && b.viewport === 'wide');
  assert.ok(hdrWide);
  assert.deepEqual(hdrWide.chrome, { sidebar: 'always_hidden' });
  assert.deepEqual(hdrWide.canvas, VIEWPORTS.wide);
  assert.equal(hdrWide.chrome_dashboard.views.length, 1);
  assert.equal(hdrWide.chrome_dashboard.views[0].path, hdrWide.id);
  assert.equal(hdrWide.chrome_dashboard.views[0].title, 'Living room');

  const tabsBatch = batches.find((b) => b.cases[0] === 'chrome-header-tabs-dark');
  assert.ok(tabsBatch);
  assert.equal(tabsBatch.chrome_dashboard.views.length, 2);
  assert.equal(tabsBatch.chrome_dashboard.views[0].path, tabsBatch.id);
  assert.equal(tabsBatch.chrome_dashboard.views[1].title, 'Climate');
});

test('both engines draw a selected sidebar row docked and in the drawer in both themes (#2859)', () => {
  const sidebar = loadCases(corpusDir).filter((c) => c.id.startsWith('chrome-sidebar-'));
  const { screens } = devicePlan(corpusDir, sidebar);
  const selected = screens.filter((b) => ['web', 'vitro'].every((engine) => fixtureForEngine(b, engine).show_in_sidebar === true));
  for (const dark of [false, true]) {
    const theme = selected.filter((b) => sidebar.find((c) => c.id === b.cases[0]).dark === dark);
    assert.ok(theme.some((b) => b.viewport === 'wide' && b.chrome.sidebar === 'docked'), `docked dark=${dark}`);
    assert.ok(theme.some((b) => b.viewport === 'narrow' && b.chrome.action === 'drawer'), `drawer dark=${dark}`);
  }
});

test('chrome_dashboard preserves button_card_templates and batchManifest preserves chrome (#2211)', () => {
  const templated = {
    id: 'chrome-header-templated',
    frames: [],
    device_viewports: ['wide'],
    chrome: { sidebar: 'always_hidden', action: 'overflow' },
    button_card_templates: { row: { show_icon: false } },
    view_config: { title: 'Living room', type: 'sections', sections: [] },
    fixture: { states: {} },
  };
  const [batch] = planBatches([templated], { heightOf: () => 200, budget: 5400 });
  assert.deepEqual(batch.chrome_dashboard.button_card_templates, { row: { show_icon: false } });
  const manifest = batchManifest(batch, [templated]);
  assert.deepEqual(manifest.chrome, { sidebar: 'always_hidden', action: 'overflow' });
  assert.equal(manifest.viewport, 'wide');
  assert.match(batchManifestPath('/tmp/parity-out', 'b000'), /b000[/\\]batch\.json$/);
  for (const bad of ['../escape', '..\\escape', '..', '.', 'a/b', '/abs', '']) {
    assert.throws(() => batchManifestPath('/tmp/parity-out', bad), /invalid batch id|not inside/i, `refuses ${JSON.stringify(bad)}`);
  }
});

test('shards distribute expensive screens even when every fourth batch needs a redraw', () => {
  const batches = Array.from({ length: 40 }, (_, i) => i % 4 === 0
    ? { id: i, cases: ['a', 'b'] } : { id: i, panel: '/history', viewport: 'wide', cases: ['c'] });
  const groups = [0, 1, 2, 3].map(i => shard(batches, i, 4));
  assert.deepEqual(groups.flat().map(b => b.id).sort((a, b) => a - b), batches.map(b => b.id));
  for (const group of groups) {
    assert.equal(group.length, 10);
    assert.ok([2, 3].includes(group.filter(b => !b.panel).length));
  }
});

test('every screen kind contributes positive draw time', () => {
  const kinds = {
    panel: { panel: '/history' }, chrome: { chrome: {} }, toast: { toast: { message: 'Saved' }, viewport: 'wide' },
    transition: { transition: {} },
    dialog: { more_info: 'light.demo' }, sheet: { more_info: 'light.demo', viewport: 'compact' },
    cameraTalk: { more_info: 'camera.demo', camera_can_talk: true, viewport: 'wide' },
    actionDialog: { dialog: 'confirm' }, actionDialogViewport: { dialog: 'code-number', viewport: 'narrow' },
    view: { key: 'view:example' }, packed: { cases: ['a', 'b'] }, single: { cases: ['a'] },
  };
  for (const [kind, batch] of Object.entries(kinds)) assert.ok(screenCost(batch) > 0, kind);
  assert.equal(screenCost(kinds.toast), 20);
  assert.equal(screenCost(kinds.actionDialog), 32);
  assert.equal(screenCost(kinds.actionDialogViewport), 32);
  assert.ok(screenCost(kinds.cameraTalk) > screenCost(kinds.dialog));
  assert.ok(screenCost({ cases: Array.from({ length: 30 }, (_, i) => `c${i}`) }) > screenCost(kinds.packed));
});

test('both count and cost limit a shard, with a separate charge for each sheet', () => {
  const panel = { panel: '/history' };
  const dialog = { more_info: 'light.demo' };
  const sheet = { ...dialog, viewport: 'compact' };
  const packed = { cases: ['a', 'b'] };
  assert.ok(screenCost(dialog) + 2 * screenCost(sheet) > screenCost(packed));
  assert.deepEqual(shardPlan(Array(SCREENS_PER_SHARD).fill(panel)).sizes, [SCREENS_PER_SHARD]);
  assert.equal(shardPlan(Array(SCREENS_PER_SHARD + 1).fill(panel)).sizes.length, 2);
  assert.ok(shardPlan(Array(SCREENS_PER_SHARD).fill(packed)).sizes.length > 1);
  const mixed = Array.from({ length: 574 }, (_, i) => [panel, dialog, sheet, packed][i % 4]);
  const { sizes, seconds } = shardPlan(mixed);
  assert.ok(sizes.length > 12);
  assert.ok(Math.max(...sizes) <= SCREENS_PER_SHARD);
  assert.ok(Math.max(...sizes) - Math.min(...sizes) <= 1);
  assert.ok(Math.max(...seconds) - Math.min(...seconds) <= screenCost(packed));
});

test('a card is planned as tall as the device run drew it, or as its reference says if that is more', () => {
  const c = { id: 'a', card: { type: 'tile' } };
  const ref = { slots: [{ h: 100 }] };
  const row = (h) => Math.ceil(rowsOf(c) * (h + 24));
  assert.equal(hostRow(ref), 120);
  assert.equal(planHeightOf(c, ref, {}), row(120));
  assert.equal(planHeightOf(c, ref, { a: 119 }), row(120));
  assert.equal(planHeightOf(c, ref, { a: 500 }), row(500));
  assert.equal(planHeightOf(c, null, { a: 1161 }), row(1161), 'no reference');
  assert.equal(planHeightOf(c, null, {}), 300);
});

test('a drawn card is as tall as its tallest section, from its first slot to its last', () => {
  const batch = { sections: [{ case: 'a', width: 150 }, { case: 'b', width: 150 }, { case: 'a', width: 324 }, { case: 'gone', width: 324 }] };
  const dump = { slots: [{ section: 0, y: 10, h: 40 }, { section: 0, y: 60, h: 40.2 }, { section: 1, y: 10, h: 30 }, { section: 2, y: 200, h: 50 }] };
  assert.deepEqual([...drawnHeights(batch, dump)], [['a', 91], ['b', 30]]);
  assert.deepEqual([...drawnHeights({}, dump)], [], 'a view, a dialog or a panel has no sections');
});

test('a matrix case cannot read a reference outside its frame', () => {
  assert.throws(() => refOf('/corpus', '../other/fixture'), /not inside/);
});

test('view_config cases expand device_viewports alongside their default canvas screen (#2227)', () => {
  const withVp = {
    id: 'view-sidebar',
    device_viewports: ['narrow'],
    view_config: { type: 'sidebar', cards: [{ type: 'tile', entity: 'light.a' }] },
    fixture: { states: { 'light.a': { state: 'on' } } },
  };
  const plain = {
    id: 'view-plain',
    view_config: { type: 'masonry', cards: [{ type: 'tile', entity: 'light.a' }] },
    fixture: { states: { 'light.a': { state: 'on' } } },
  };
  const batches = planBatches([withVp, plain], { heightOf: () => 200, budget: 5400 });
  const sidebarBatches = batches.filter((b) => b.cases[0] === 'view-sidebar');
  assert.equal(sidebarBatches.length, 2, 'default canvas view plus narrow viewport screen');
  assert.equal(sidebarBatches[0].viewport, undefined);
  assert.equal(sidebarBatches[1].viewport, 'narrow');
  assert.deepEqual(sidebarBatches[1].canvas, VIEWPORTS.narrow);
  const manifest = batchManifest(sidebarBatches[1], [withVp]);
  assert.equal(manifest.viewport, 'narrow');
  assert.equal(manifest.sections, null);

  const plainBatches = batches.filter((b) => b.cases[0] === 'view-plain');
  assert.equal(plainBatches.length, 1, 'view_config without device_viewports stays a single default view screen');
  assert.equal(plainBatches[0].viewport, undefined);
});

test('real narrow-view corpus files (view-sidebar, view-masonry, sections-sidebar-tabs) plan narrow screens, and the two 500 px views a phone\'s (#2227, #3567)', () => {
  const ids = ['view-sidebar', 'view-masonry', 'sections-sidebar-tabs'];
  const cases = ids.map((id) => {
    const url = new URL(`../../../engines/engine-vitro/src/test/parity/corpus/${id}.json`, import.meta.url);
    return { id, ...JSON.parse(readFileSync(url, 'utf8')) };
  });
  const batches = planBatches(cases, { heightOf: () => 200, budget: 5400 });
  for (const id of ids) {
    const forCase = batches.filter((b) => b.cases[0] === id);
    const want = id === 'sections-sidebar-tabs' ? ['narrow'] : ['phone', 'narrow'];
    assert.deepEqual(forCase.map((b) => b.viewport), [undefined, ...want], `${id}: the default canvas view, then each viewport's screen`);
    for (const b of forCase.slice(1)) assert.deepEqual(b.canvas, VIEWPORTS[b.viewport], `${id}: ${b.viewport} canvas dimensions`);
  }
});

test('a case\'s own theme is its theme_vars over its named theme, for a card or view_config case (#3438)', () => {
  const rows = { 'ha-section-grid-row-height': '64px', 'ha-section-grid-row-gap': '12px' };
  const themes = { Glass: { 'primary-color': 'red', 'ha-section-grid-row-gap': '4px' } };
  const card = { id: 'c', card: { type: 'tile' } };
  assert.equal(caseTheme(card, themes), null);
  assert.equal(viewThemeOf(card), null);
  assert.equal(viewThemeOf({ ...card, theme: 'Glass' }), 'Glass');
  assert.deepEqual(caseTheme({ ...card, theme_vars: rows }, themes), { name: 'Parity case c', vars: rows });
  // Over the named theme's variables: the case's win.
  assert.deepEqual(caseTheme({ ...card, theme: 'Glass', theme_vars: rows }, themes).vars, { 'primary-color': 'red', ...rows });
  assert.equal(viewThemeOf({ ...card, theme: 'Glass', theme_vars: rows }), 'Parity case c');
  assert.deepEqual(withCaseThemes([card, { ...card, id: 'd', theme_vars: rows }], themes), { ...themes, 'Parity case d': rows });
  for (const bad of [[], {}, 'x', { '--row-height': '64px' }, { 'row-height': 64 }]) {
    assert.throws(() => caseTheme({ ...card, theme_vars: bad }), /theme/);
  }
  const viewCase = { id: 'v', view_config: { type: 'sections', sections: [] }, theme_vars: rows };
  assert.deepEqual(caseTheme(viewCase, themes), { name: 'Parity case v', vars: rows });
  assert.equal(batchView('b0', [viewCase]).theme, 'Parity case v');
  assert.throws(() => caseTheme({ id: 'p', panel: '/history', theme_vars: rows }), /card or view/);
});

test('panel cases with chrome skip chrome_dashboard while preserving panel and chrome', () => {
  const energyDocked = {
    id: 'energy-panel-sidebar-docked',
    frames: [],
    device_viewports: ['wide'],
    panel: '/energy',
    chrome: { sidebar: 'docked' },
    fixture: { states: {} },
  };
  const [batch] = planBatches([energyDocked], { heightOf: () => 200, budget: 5400 });
  assert.equal(batch.panel, '/energy');
  assert.deepEqual(batch.chrome, { sidebar: 'docked' });
  assert.equal(batch.chrome_dashboard, undefined);
  assert.equal(batch.viewport, 'wide');
});
