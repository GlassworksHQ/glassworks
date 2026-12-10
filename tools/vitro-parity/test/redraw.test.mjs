import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { redrawNote, redrawReason, unsettledWait, vitroStep } from '../lib/redraw.mjs';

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

test("device.mjs redraws an unsettled screen as it does one with a missed island", () => {
  const src = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(src, /if \(step === 'islands' \|\| step === 'unsettled'\) return redraw\(step\);/);
});
