import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { countKnown, emptiedNote, FRAME_RESTARTS, frameStall, freshDraw, mountChanges, mountChangesNote, redrawNote, redrawReason, splitBatch, unsettledCapture, unsettledWait, vitroStep, WIDTH_LOOP, widthLoopFailures, withoutScreens } from '../lib/redraw.mjs';
import { planBatches } from '../lib/batches.mjs';

test('an overflow retry keeps the other half out of an auto-entities glob (#2708)', () => {
  const cases = ['tile-trend-graph-below-zero', 'x-census-auto-entities-glob-titled'].map((id) => {
    const path = new URL(`../../../engines/engine-vitro/src/test/parity/corpus/${id}.json`, import.meta.url);
    return { id, ...JSON.parse(readFileSync(path, 'utf8')) };
  });
  const [parent] = planBatches(cases, { heightOf: () => 100, groupBy: () => '' });
  const byId = new Map(cases.map((c) => [c.id, c]));
  const [tile, glob] = splitBatch(parent, byId, 'overflow');
  assert.ok(parent.fixture.states['sensor.garden_temperature']);
  assert.deepEqual(glob.fixture, cases[1].fixture);
  assert.deepEqual(tile.fixture, cases[0].fixture);
});

test('both halves keep the profile language and non-admin user after a split', () => {
  const profile = { language: { language: 'de' } };
  const cases = ['a', 'b'].map((id) => ({
    id, card: { type: 'tile', entity: `sensor.${id}` },
    fixture: { user_data: profile, admin: false, states: { [`sensor.${id}`]: { state: '1' } } },
  }));
  const [parent] = planBatches(cases, { heightOf: () => 100, groupBy: () => '' });
  const byId = new Map(cases.map((c) => [c.id, c]));
  const parts = splitBatch(parent, byId, 'overflow');
  assert.equal(parts.length, 2);
  for (const part of parts) {
    assert.deepEqual(part.fixture.user_data, profile);
    assert.equal(part.fixture.admin, false);
  }
});

test('a retry applies the same camera fixture adjustment as the initial plan', () => {
  // More Info normally has a screen to itself. Exercise the retry builder with that single case.
  const camera = 'camera.porch';
  const c = {
    id: 'porch', card: { type: 'picture-entity', entity: camera }, more_info: camera,
    fixture: { states: { [camera]: { state: 'idle', attributes: { supported_features: 0 } } } },
  };
  const [parent] = planBatches([c], { heightOf: () => 100 });
  const [retry] = splitBatch(parent, new Map([[c.id, c]]), 'crash');
  assert.equal(parent.fixture.states[camera].attributes.access_token, 'parity-fixture-token');
  assert.deepEqual(retry.fixture, parent.fixture);
  assert.equal(c.fixture.states[camera].attributes.access_token, undefined);
});

test('a split preserves parent order for shared entities and isolates logbook entries', () => {
  const cases = ['shared', 'left', 'right', 'shared'].map((name, i) => {
    const entity = `sensor.${name}`;
    return {
      id: String(i), card: { type: 'tile', entity },
      fixture: { states: { [entity]: { state: '1' } }, entities: [{ ei: entity }] },
    };
  });
  cases[1].fixture.logbook = [{ entity_id: 'sensor.left', state: '1' }];
  const [parent] = planBatches(cases, { heightOf: () => 100, groupBy: () => '' });
  const byId = new Map(cases.map((c) => [c.id, c]));
  const [left, right] = splitBatch(parent, byId, 'overflow');
  assert.deepEqual(Object.keys(right.fixture.states), ['sensor.shared', 'sensor.right']);
  assert.deepEqual(right.fixture.entities, [{ ei: 'sensor.shared' }, { ei: 'sensor.right' }]);
  assert.equal(right.fixture.logbook, undefined);
  assert.deepEqual(left.fixture.logbook, cases[1].fixture.logbook);
  assert.deepEqual(Object.keys(parent.fixture.states), ['sensor.shared', 'sensor.left', 'sensor.right']);
});

test('nested retries keep only their own states and transitions, including shared entities', () => {
  const cases = ['a', 'b', 'c'].map((id) => ({
    id, card: { type: 'tile', entity: `sensor.${id}` },
    fixture: { states: { 'sensor.shared': { state: '0' }, [`sensor.${id}`]: { state: '1' } } },
    transition: { states: { [`sensor.${id}`]: { state: '2' } } },
  }));
  const byId = new Map(cases.map((c) => [c.id, c]));
  const [parent] = planBatches(cases, { heightOf: () => 100, groupBy: () => '' });
  const [rest, named] = splitBatch(parent, byId, 'frontend', ['b']);
  assert.deepEqual(Object.keys(rest.fixture.states), ['sensor.shared', 'sensor.a', 'sensor.c']);
  assert.deepEqual(named.fixture, cases[1].fixture);
  const singles = splitBatch(rest, byId, 'crash');
  assert.deepEqual(singles.map((p) => p.cases), [['a'], ['c']]);
  for (const part of singles) {
    const c = byId.get(part.cases[0]);
    assert.equal(part.root, parent.id);
    assert.deepEqual(part.fixture, c.fixture);
    assert.deepEqual(part.transition, c.transition.states);
  }
});

const missed = { ready: true, missedIslands: [3, 7], islands: { drawn: 10, total: 12, outcome: 'out of time' } };

test('a screen whose islands all drew is kept', () => {
  assert.equal(redrawReason({}, { ready: true, missedIslands: [] }), null);
  assert.equal(redrawReason({}, { ready: true }), null);
});

test('a screen with an island that never drew is drawn once more (#1442)', () => {
  assert.equal(redrawReason({}, missed), 'islands');
  assert.equal(redrawNote('b140', 'islands', missed), 'b140: 2 island(s) not drawn at the capture (10 of 12 drawn when the island wait ended: out of time): drawing it once more');
});

test('a screen is drawn once more at most once, whatever the reason', () => {
  assert.equal(redrawReason({ redrawn: 'islands' }, missed), null);
  assert.equal(redrawReason({ redrawn: 'blank' }, missed), null);
  assert.equal(redrawReason({ redrawn: 'islands', blank: true }, missed), null);
});

test('a blank capture is redrawn first', () => {
  assert.equal(redrawReason({ blank: true }, missed), 'blank');
  assert.equal(redrawNote('b140', 'blank', missed), "b140: drawing it once more for a capture that isn't blank");
});

test("a screen that never became ready isn't redrawn for its islands: the report says so", () => {
  assert.equal(redrawReason({}, { ...missed, ready: false }), null);
});

// device.mjs's order for Vitro's result: it dispatches on vitroStep, so these fail if the order is changed back.
const screen = (extra = {}) => ({ id: 'b140', cases: ['a', 'b'], ...extra });
const vitro = (extra = {}) => ({ ready: true, framed: true, dump: { native: true }, ...extra });

test('a blank capture is drawn once more before anything else', () => {
  assert.equal(vitroStep(screen({ blank: true, overflow: true }), vitro({ framed: false, missedIslands: [1] })), 'blank');
});

test('a split for an overflow, no frame or HA\'s frontend comes before an island redraw', () => {
  assert.equal(vitroStep(screen({ overflow: true }), vitro({ missedIslands: [1] })), 'overflow');
  assert.equal(vitroStep(screen(), vitro({ framed: false, missedIslands: [1] })), 'unframed');
  assert.equal(vitroStep(screen(), vitro({ dump: { native: false }, missedIslands: [1] })), 'frontend');
});

test('an island not drawn redraws the screen once the splits are spent or don\'t apply', () => {
  assert.equal(vitroStep(screen(), vitro({ missedIslands: [1] })), 'islands');
  assert.equal(vitroStep(screen(), vitro({ framed: false, missedIslands: [1] }), { unframedSpent: true }), 'islands');
  // One card alone isn't split: its missed island still gets the redraw.
  assert.equal(vitroStep(screen({ cases: ['a'] }), vitro({ framed: false, missedIslands: [1] })), 'islands');
  assert.equal(vitroStep(screen({ redrawn: 'blank' }), vitro({ missedIslands: [1] })), 'keep');
  assert.equal(vitroStep(screen(), vitro()), 'keep');
});

// #1721: a busy CI runner's island wait ended "still changing" while a w150 mini-media-player island's width loop ran,
// and its capture, every island drawn, was judged against HA's.
const moving = { ready: true, missedIslands: [], islands: { drawn: 8, total: 8, outcome: 'in, still changing after 5000 ms' } };

test("a screen whose islands drew but hadn't gone still is drawn once more (#1721)", () => {
  assert.equal(redrawReason({}, moving), 'unsettled');
  assert.equal(redrawReason({}, { ...moving, islands: { ...moving.islands, outcome: 'out of time' } }), 'unsettled');
  assert.equal(redrawReason({}, { ...moving, islands: { ...moving.islands, outcome: 'deadline reached, no island report' } }), 'unsettled');
  assert.equal(redrawNote('b142a', 'unsettled', moving), "b142a: its islands hadn't gone still when the island wait ended (in, still changing after 5000 ms): drawing it once more");
  assert.equal(vitroStep(screen(), vitro(moving)), 'unsettled');
});

test('a still screen, or one drawn once more already, is kept', () => {
  assert.equal(redrawReason({}, { ...moving, islands: { drawn: 8, total: 8, outcome: 'in and still' } }), null);
  assert.equal(redrawReason({}, { ...moving, islands: { drawn: 8, total: 8, outcome: 'in and still, no island report' } }), null);
  assert.equal(redrawReason({ redrawn: 'unsettled' }, moving), null);
  assert.equal(redrawReason({ redrawn: 'islands' }, moving), null);
  assert.equal(redrawReason({}, { ready: true }), null, 'no island wait: no islands');
  assert.equal(redrawReason({}, { ...moving, ready: false }), null);
  assert.equal(vitroStep(screen({ redrawn: 'unsettled' }), vitro(moving)), 'keep');
  // A missed island comes first: its note says which.
  assert.equal(redrawReason({}, { ...moving, missedIslands: [2] }), 'islands');
  assert.equal(unsettledWait(undefined), false);
});

// #1612: a card that can't be judged fails the pull request it belongs to, so one bad capture gets a second try first.
test("a screen of one card with no frame after its layout is drawn once more", () => {
  const lone = (over = {}) => screen({ cases: ['a'], ...over });
  const unframed = vitro({ framed: false });
  assert.equal(vitroStep(lone(), unframed), 'unsettled');
  assert.equal(redrawNote('b118', 'unsettled', unframed), "b118: Vitro's window drew no frame after its layout: drawing it once more");
  assert.equal(vitroStep(lone({ redrawn: 'unsettled' }), unframed), 'keep', 'at most once');
  assert.equal(vitroStep(screen(), unframed), 'unframed', 'more than one card: split, as before');
  assert.equal(vitroStep(screen(), unframed, { unframedSpent: true }), 'keep', "nor past the shard's splits");
  assert.equal(redrawReason({ cases: ['a'] }, { ...unframed, ready: false }), null);
});

test("a card that stops the frames by itself costs one app start, not all of the shard's", () => {
  const batch = screen({ cases: ['a'] });
  const unframed = { ...vitro({ framed: false }), engine: 'vitro' };
  const stall = frameStall.start();
  assert.equal(frameStall(stall, batch.id, unframed).restart, false);
  assert.equal(vitroStep(batch, unframed), 'unsettled');
  batch.redrawn = 'unsettled';
  assert.equal(frameStall(stall, batch.id, unframed).restart, true);
  freshDraw(batch);
  frameStall.newStart(stall);
  assert.equal(frameStall(stall, batch.id, unframed).restart, false);
  assert.equal(vitroStep(batch, unframed), 'keep');
  assert.equal(stall.restarts, 1);
});

test("a screen with a card still changing at the capture is drawn once more", () => {
  const changing = vitro({ moving: [2, 5] });
  assert.equal(vitroStep(screen(), changing), 'unsettled');
  assert.equal(redrawNote('b007', 'unsettled', changing), 'b007: 2 card(s) still changed between its last two screenshots: drawing it once more');
  assert.equal(vitroStep(screen({ redrawn: 'unsettled' }), changing), 'keep');
  assert.equal(vitroStep(screen(), vitro({ moving: [] })), 'keep');
  assert.equal(unsettledCapture(screen(), vitro()), null);
});

test("device.mjs redraws an unsettled screen, and one Vitro left empty, as it does one with a missed island", () => {
  const src = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(src, /if \(step === 'empty' \|\| step === 'islands' \|\| step === 'unsettled'\) return redraw\(step\);/);
});

// #1840: an unsettled redraw costs a draw and keeps the second draw's result, so a width loop on the first draw only
// would pass. The parity extension counts each island's mount width changes (content.js `mount.changes`): a settled
// w150 island counts 0, a 498 px one 1 (its sections trim), and the loop 150, 135, 150, 165, ... 4 each cycle.
const report = (changes) => ({ mount: { w: 150, style: '150px', view: 165, changes } });
const states = new Map([['sA', report(0)], ['sB', report(14)], ['sC', report(1)], ['sD', { media: [] }]]);

test("the mount width changes are read from each island page's report, most first (#1840)", () => {
  assert.deepEqual(mountChanges(states), [{ id: 'sB', changes: 14 }, { id: 'sC', changes: 1 }, { id: 'sA', changes: 0 }]);
  assert.deepEqual(mountChanges({ sA: report(2) }), [{ id: 'sA', changes: 2 }], "islands.json's object too");
  assert.deepEqual(mountChanges(new Map([['sA', report('3')], ['sB', null]])), [], 'no count, no entry');
  assert.deepEqual(mountChanges(undefined), []);
  assert.equal(mountChangesNote(mountChanges(states)), 'mount width changes: sB 14, sC 1, sA 0');
  assert.equal(mountChangesNote([]), 'no island reported its mount width changes');
  const many = new Map(Array.from({ length: 7 }, (_, i) => [`s${i}`, report(i)]));
  assert.equal(mountChangesNote(mountChanges(many)), 'mount width changes: s6 6, s5 5, s4 4, s3 3, s2 2 and 2 more');
});

test('a blank-capture redraw logs the mount width changes it saw too (#1859 review)', () => {
  assert.equal(
    redrawNote('b140', 'blank', missed, mountChanges(states)),
    "b140: drawing it once more for a capture that isn't blank, mount width changes: sB 14, sC 1, sA 0",
  );
});

test('an unsettled redraw logs the mount width changes it saw (#1840)', () => {
  assert.equal(
    redrawNote('b142a', 'unsettled', moving, mountChanges(states)),
    "b142a: its islands hadn't gone still when the island wait ended (in, still changing after 5000 ms), mount width changes: sB 14, sC 1, sA 0: drawing it once more",
  );
});

// A screen with two sections, one card each; Vitro's dump names each slot's island pages (VitroDump's islandIds).
const loopScreen = { id: 'b142', cases: ['mmp-a', 'mmp-b'] };
const sections = [{ case: 'mmp-a', width: 150 }, { case: 'mmp-b', width: 150 }];
const dumped = (extra = {}) => ({ ...vitro(moving), dump: { native: true, slots: [{ section: 0, islandIds: ['sA'] }, { section: 1, islandIds: ['sB', 'sC'] }] }, ...extra });

test('a width loop on an unsettled screen fails its card, though the redraw passes (#1840)', () => {
  assert.equal(WIDTH_LOOP, 4);
  const first = widthLoopFailures({ batch: loopScreen, step: 'unsettled', r: dumped(), counts: mountChanges(states), sections });
  assert.deepEqual(Object.keys(first), ['mmp-b'], 'only the card whose island looped');
  assert.equal(first['mmp-b'], "island sB's mount width changed 14 times on its screen's first draw: a width loop (#1721), whatever the redraw shows");
  // The redraw's own count is checked too, and a loop there fails its card as well.
  const second = widthLoopFailures({ batch: { ...loopScreen, redrawn: 'unsettled' }, step: 'keep', r: dumped(), counts: mountChanges(states), sections });
  assert.equal(second['mmp-b'], "island sB's mount width changed 14 times on its screen's second draw: a width loop (#1721), whatever the redraw shows");
});

test("a count under a loop, or a screen not drawn once more, fails nothing (#1840)", () => {
  const settled = mountChanges(new Map([['sA', report(WIDTH_LOOP - 1)], ['sB', report(1)]]));
  assert.deepEqual(widthLoopFailures({ batch: loopScreen, step: 'unsettled', r: dumped(), counts: settled, sections }), {});
  assert.deepEqual(widthLoopFailures({ batch: loopScreen, step: 'unsettled', r: dumped(), counts: mountChanges(new Map([['sA', report(WIDTH_LOOP)]])), sections }), { 'mmp-a': "island sA's mount width changed 4 times on its screen's first draw: a width loop (#1721), whatever the redraw shows" });
  for (const step of ['keep', 'overflow', 'unframed', 'frontend']) {
    assert.deepEqual(widthLoopFailures({ batch: loopScreen, step, r: dumped(), counts: mountChanges(states), sections }), {}, step);
  }
});

test('a width loop on a screen redrawn for a missed island, or a blank capture, fails its card too (#1840, Codacy on #1859)', () => {
  // One island missed at the capture, another looping: the screen is redrawn for the missed one (`islands` comes first),
  // and that redraw's result is kept whatever it shows, so the loop is checked on both draws there as well.
  const r = dumped({ missedIslands: [0] });
  assert.equal(vitroStep(loopScreen, r), 'islands');
  const why = (draw) => `island sB's mount width changed 14 times on its screen's ${draw} draw: a width loop (#1721), whatever the redraw shows`;
  assert.deepEqual(widthLoopFailures({ batch: loopScreen, step: 'islands', r, counts: mountChanges(states), sections }), { 'mmp-b': why('first') });
  assert.deepEqual(widthLoopFailures({ batch: { ...loopScreen, redrawn: 'islands' }, step: 'keep', r: dumped(), counts: mountChanges(states), sections }), { 'mmp-b': why('second') });
  assert.deepEqual(widthLoopFailures({ batch: loopScreen, step: 'blank', r, counts: mountChanges(states), sections }), { 'mmp-b': why('first') });
  assert.deepEqual(widthLoopFailures({ batch: { ...loopScreen, redrawn: 'blank' }, step: 'keep', r: dumped(), counts: mountChanges(states), sections }), { 'mmp-b': why('second') });
  // And its redraw note says the counts too.
  assert.equal(
    redrawNote('b142', 'islands', { ...r, islands: { drawn: 2, total: 3, outcome: 'out of time' } }, mountChanges(states)),
    'b142: 1 island(s) not drawn at the capture (2 of 3 drawn when the island wait ended: out of time), mount width changes: sB 14, sC 1, sA 0: drawing it once more',
  );
});

test("a loop whose island no slot names fails every card on the screen, and a whole view's is its one case (#1840)", () => {
  const lost = widthLoopFailures({ batch: loopScreen, step: 'unsettled', r: dumped({ dump: { native: true, slots: [] } }), counts: mountChanges(states), sections });
  assert.deepEqual(Object.keys(lost), ['mmp-a', 'mmp-b']);
  const view = widthLoopFailures({ batch: { id: 'v1', cases: ['view-x'] }, step: 'unsettled', r: dumped(), counts: mountChanges(states), sections: null });
  assert.deepEqual(Object.keys(view), ['view-x']);
});

test("device.mjs fails a width loop's cards and logs the count (#1840)", () => {
  const src = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(src, /const counts = mountChanges\(islandStates\);/);
  assert.match(src, /const sections = batchSections\(batch\.cases\.map\(\(c\) => byId\.get\(c\)\), batch\.onlyWidth\);/);
  assert.match(src, /widthLoopFailures\(\{ batch, step, r, counts, sections \}\)/);
  assert.match(src, /redrawNote\(r\.batch, why, r, counts\)/);
});

/** Vitro's result for a screen: framed unless [framed] is false (DeviceParityRun's "NO FRAME after its layout"). */
const vitroResult = (framed = true) => ({ engine: 'vitro', ready: true, framed });

test("two Vitro screens in a row with no frame after their layout start the app again, for both (#2946)", () => {
  // CI's job 154703925531, shard 18: from b011 on, every Vitro screen of that app start drew no frame (its window's
  // buffer queue stuck), each drawn once more and blank again, 7 cards failed. A fresh app start draws them.
  const s = frameStall.start();
  assert.deepEqual(frameStall(s, 'b011', vitroResult(false)), { restart: false });
  assert.deepEqual(frameStall(s, 'b011', vitroResult(false)), { restart: true, screens: ['b011'] }, 'its own redraw counts: two in a row');
  // The run starts over with the restart: the next unframed screen is one, not three.
  assert.deepEqual(frameStall(s, 'b012', vitroResult(false)), { restart: false });
  // And over again at the new app start (DeviceParityRun's).
  frameStall.newStart(s);
  assert.deepEqual(frameStall(s, 'b011', vitroResult(false)), { restart: false });
  assert.deepEqual(frameStall(s, 'b014', vitroResult(false)), { restart: true, screens: ['b011', 'b014'] });
});

test("a framed screen between two unframed ones, or a new app start, breaks the run; the web side doesn't", () => {
  const s = frameStall.start();
  frameStall(s, 'b001', vitroResult(false));
  frameStall(s, 'b002', vitroResult(true));
  assert.deepEqual(frameStall(s, 'b003', vitroResult(false)), { restart: false });
  // Every screen, its redraws too, draws the web side between two Vitro results: it says nothing of Vitro's window.
  assert.deepEqual(frameStall(s, 'b004', { engine: 'web', framed: true }), { restart: false });
  assert.deepEqual(frameStall(s, 'b004', vitroResult(false)), { restart: true, screens: ['b003', 'b004'] });
  frameStall.newStart(s);
  frameStall(s, 'b005', vitroResult(false));
  frameStall.newStart(s);
  assert.deepEqual(frameStall(s, 'b006', vitroResult(false)), { restart: false });
});

test("a shard starts the app again for no frame at most FRAME_RESTARTS times", () => {
  const s = frameStall.start();
  for (let i = 0; i < FRAME_RESTARTS; i++) {
    frameStall(s, `b${i}`, vitroResult(false));
    assert.equal(frameStall(s, `b${i}`, vitroResult(false)).restart, true, `restart ${i + 1}`);
    frameStall.newStart(s);
  }
  frameStall(s, 'bx', vitroResult(false));
  assert.deepEqual(frameStall(s, 'bx', vitroResult(false)), { restart: false, spent: true });
});

test("a screen queued again for a fresh app start gets its blank-capture retry again (Codacy on #2954)", () => {
  // Drawn blank on the stalled start, then drawn once more there and blank again: redrawn holds 'blank'.
  const batch = { id: 'b011', cases: ['chrome-header-tabs-dark'], redrawn: 'blank', blank: true };
  const blank = { engine: 'vitro', ready: true, framed: true, blank: true };
  assert.equal(redrawReason({ ...batch, blank: true }, blank), null, 'the stalled start spent its one redraw');
  const fresh = freshDraw(batch);
  assert.equal(fresh, batch);
  assert.equal(fresh.redrawn, undefined);
  assert.equal(fresh.blank, false);
  // On the fresh start, a transient blank capture is drawn once more as on any screen.
  fresh.blank = true;
  assert.equal(redrawReason(fresh, blank), 'blank');
  assert.deepEqual(fresh.cases, ['chrome-header-tabs-dark'], 'its plan stays');
});

test("the screens queued again leave the run's drawn screens, the others' times kept", () => {
  const done = { b001: 1200, b002: 3400, b003: 560 };
  const after = withoutScreens(done, ['b002']);
  assert.deepEqual(after, { b001: 1200, b003: 560 });
  assert.deepEqual(done, { b001: 1200, b002: 3400, b003: 560 }, 'a new object');
  assert.deepEqual(withoutScreens(done, []), done);
});

test('a stale album cover gets the existing single redraw and the next frame is graded (#3230)', () => {
  const stale = vitro({ islands: { drawn: 8, total: 8, outcome: 'out of time waiting for island artwork' } });
  assert.equal(vitroStep(screen(), stale), 'unsettled');
  assert.equal(vitroStep(screen({ redrawn: 'unsettled' }), stale), 'keep');
});

test('waitForIslands passes the artwork check into the decision to accept a still frame (#3230)', () => {
  const src = readFileSync(new URL('../../../engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt', import.meta.url), 'utf8');
  const wait = src.split('private fun waitForIslands(')[1].split('return IslandWait(')[0];
  assert.match(wait, /val artPending = try\s*\{\s*IslandArtwork\.pending\(islands, states,/);
  assert.match(wait, /val why = IslandArtwork\.waitOutcome\(crops == prevCrops, artPending, now - inSince, ISLAND_HOLD_MS\)/);
  assert.match(wait, /if \(why != null\)\s*\{\s*outcome = IslandMiss\.waitOutcome\(why,/);
});

test("a screen HA's page drew without its texts is drawn once more, then not judged: never split, never kept (#3777)", () => {
  const r = { ready: true, framed: true, dump: { native: true } };
  const batch = { id: 'b864', cases: ['a', 'b'], textsLate: true };
  assert.equal(vitroStep(batch, r), 'texts');
  assert.match(redrawNote('b864', 'texts', r), /^b864: HA's page went on without its texts: drawing it once more/);
  // Not split by what such a page shows, either.
  assert.equal(vitroStep({ ...batch, overflow: true }, r), 'texts');
  assert.equal(vitroStep({ ...batch, redrawn: 'texts' }, r), 'untexted');
  assert.equal(vitroStep({ ...batch, redrawn: 'islands' }, r), 'untexted');
  assert.equal(vitroStep({ ...batch, redrawn: 'texts', textsLate: false }, r), 'keep');
  // A capture that stayed blank comes first, as before.
  assert.equal(vitroStep({ ...batch, blank: true }, r), 'blank');
  assert.equal(freshDraw({ ...batch }).textsLate, false);
});

test('a whole view taken early by its count is drawn again, with the full wait, when the two sides differ', () => {
  const r = (slots, byCount) => ({ ready: true, framed: true, byCount, dump: { native: true, slots: Array(slots).fill({}) } });
  const batch = (slots, byCount, more = {}) => ({ id: 'b9', cases: ['v'], webDraw: { slots, byCount }, ...more });
  assert.equal(vitroStep(batch(4, true), r(4, true)), 'keep');
  // The reference had 4, HA's page draws 5 a little later, and Vitro shows all 5.
  assert.equal(vitroStep(batch(4, true), r(5, false)), 'count');
  assert.equal(vitroStep(batch(5, false), r(4, true)), 'count');
  assert.match(redrawNote('b9', 'count', r(5, false)), /drawing it once more, with the full wait/);
  // Handed to HA's frontend, or never ready: no count to compare.
  assert.equal(vitroStep(batch(4, true), { ...r(0, false), dump: { native: false, slots: [] } }), 'keep');
  assert.equal(vitroStep(batch(4, true), { ...r(0, false), ready: false }), 'keep');
  // Both waited the full time, or this is the second draw: a difference is the report's to tell.
  assert.equal(vitroStep(batch(4, false), r(5, false)), 'keep');
  assert.equal(vitroStep(batch(4, true, { redrawn: 'count' }), r(5, true)), 'keep');
});

test('a screen Vitro left empty where HA\'s page drew something is drawn once more, and kept if it stays empty', () => {
  const r = (slots, more = {}) => ({ ready: true, framed: true, ...more, dump: { native: true, slots: Array(slots).fill({}), ...more.dump } });
  const batch = (slots, more = {}) => ({ id: 'b129', cases: ['dialog-code-number-dark'], dialog: 'code-number', webDraw: { slots, byCount: false }, ...more });
  assert.equal(vitroStep(batch(1), r(0)), 'empty');
  assert.match(redrawNote('b129', 'empty', r(0)), /^b129: nothing of Vitro's was left on the screen at the capture, .*drawing it once more/);
  assert.equal(vitroStep(batch(1, { redrawn: 'empty' }), r(0)), 'keep');
  assert.equal(vitroStep(batch(1, { redrawn: 'blank' }), r(0)), 'keep');
  // Something on it, nothing on HA's side either, HA's frontend, or a screen that never became ready: as before.
  assert.equal(vitroStep(batch(1), r(1)), 'keep');
  assert.equal(vitroStep(batch(0), r(0)), 'keep');
  assert.equal(vitroStep(batch(1), r(0, { dump: { native: false } })), 'keep');
  assert.equal(vitroStep(batch(1), r(0, { ready: false })), 'keep');
  // Named in the job's summary, with what the second try showed.
  const e = { cases: ['dialog-code-number-dark'], again: true };
  assert.match(emptiedNote('b129', e), /^b129 \(dialog-code-number-dark\): nothing of Vitro's .*; drawing it once more$/);
  assert.match(emptiedNote('b129', e, true), /; and again on the second try$/);
  assert.match(emptiedNote('b129', { ...e, again: false }, true), /; the second try drew it$/);
  const yml = readFileSync(new URL('../../../.github/workflows/pr.yml', import.meta.url), 'utf8');
  assert.match(yml, /for note in d\.get\("emptied", \[\]\):\n +print\("- Drawn twice: %s\\n" % note\)\n/);
});

test('a known count of cards ends the wait on Vitro\'s side of any card screen, and on HA\'s only of a whole view', () => {
  const cards = { cases: ['conditional', 'tile-light'], expectSlots: 8 };
  assert.deepEqual(countKnown(cards, { card: { type: 'conditional' } }), { vitro: true, web: false });
  assert.deepEqual(countKnown({ cases: ['d-sections-home'], expectSlots: -1 }, { view_config: {} }), { vitro: true, web: true });
  // Drawn once more, or a screen that counts something else: the full wait, on both sides.
  for (const more of [{ redrawn: 'count' }, { transition: {} }, { more_info: 'light.a' }, { dialog: {} }]) {
    assert.deepEqual(countKnown({ ...cards, ...more }, {}), { vitro: false, web: false }, JSON.stringify(more));
  }
  for (const kind of ['panel', 'chrome', 'toast', 'popup']) {
    assert.deepEqual(countKnown({ ...cards, expectSlots: 1 }, { [kind]: {} }), { vitro: false, web: false }, kind);
  }
});
