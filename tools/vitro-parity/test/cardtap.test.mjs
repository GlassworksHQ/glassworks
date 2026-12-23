// `card_tap`: which cases take one, where it lands, and that each width gets a screen of its own.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cardTap, tapPoint } from '../lib/cardtap.mjs';
import { planBatches, screenExtras } from '../lib/batches.mjs';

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
