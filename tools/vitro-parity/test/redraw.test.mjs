import { test } from 'node:test';
import assert from 'node:assert/strict';
import { redrawNote, redrawReason } from '../lib/redraw.mjs';

const missed = { ready: true, missedIslands: [3, 7], islands: { drawn: 10, total: 12, outcome: 'out of time' } };

test('a screen whose islands all drew is kept', () => {
  assert.equal(redrawReason({}, { ready: true, missedIslands: [] }), null);
  assert.equal(redrawReason({}, { ready: true }), null);
});

test('a screen with an island that never drew is drawn once more (#1442)', () => {
  assert.equal(redrawReason({}, missed), 'islands');
  assert.equal(redrawNote('b140', 'islands', missed), 'b140: 2 island(s) never drew (10 of 12 drawn when the island wait ended: out of time): drawing it once more');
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
