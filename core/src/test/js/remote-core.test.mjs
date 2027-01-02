/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Remote control's logic: node --test core/src/test/js/*.test.mjs

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { MAX_MS, MAX_POINTS, STALE_MS, feed, gesture, nextIn, trail, wheelSwipe } from '../../main/assets/manage/remote-core.js';

const read = (g) => g.split(';').map((p) => p.split(',').map(Number));
/** What the panel takes (ManageRemote.Gesture.read). */
function valid(g) {
  const p = read(g);
  assert.ok(p.length >= 1 && p.length <= MAX_POINTS, 'points: ' + p.length);
  assert.equal(p[0][2], 0);
  p.forEach(([x, y, t], i) => assert.ok(x >= 0 && x <= 1 && y >= 0 && y <= 1 && t <= MAX_MS && (!i || t >= p[i - 1][2]), JSON.stringify([x, y, t])));
  return p;
}

test('a click is a tap where it was, as long as it was held', () => {
  const t = trail([0.25, 0.5], 1000);
  t.add([0.25, 0.5], 1090.4);
  assert.deepEqual(valid(gesture(t.points)), [[0.25, 0.5, 0], [0.25, 0.5, 90]]);
});

test('a drag off the picture stays on the screen, and its last place counts', () => {
  const t = trail([0.9, 0.5], 0);
  t.add([0.95, 0.5], 20);
  t.add([1.4, -0.2], 25);
  assert.deepEqual(valid(gesture(t.points)), [[0.9, 0.5, 0], [1, 0, 20]]);
});

test('a long, busy drag fits what the panel takes', () => {
  const t = trail([0, 0], 0);
  for (let i = 1; i <= 2000; i++) t.add([i / 2000, i / 2000], i * 16);
  const p = valid(gesture(t.points));
  assert.equal(p.length, MAX_POINTS);
  assert.deepEqual(p.at(-1), [1, 1, MAX_MS], 'cut at the longest, where the finger was last');
});

test('a wheel turn is a swipe the other way, inside the screen, that comes to rest', () => {
  const down = valid(wheelSwipe([0.5, 0.5], 0, 0.3));
  assert.ok(Math.abs(down[0][1] - down.at(-1)[1] - 0.3) < 1e-3, 'the finger goes up by as much');
  assert.equal(down.at(-1)[1], down.at(-2)[1], 'still at the end');
  for (const [from, dx, dy] of [[[0.5, 0.02], 0, 0.5], [[0.5, 0.99], 0, -3], [[0, 0], 2, 0], [[1, 1], -2, 0.1]]) {
    const p = valid(wheelSwipe(from, dx, dy));
    const moved = Math.abs(p[0][0] - p.at(-1)[0]) + Math.abs(p[0][1] - p.at(-1)[1]);
    assert.ok(moved > 0.4, 'room to move even from an edge: ' + moved);
  }
  assert.equal(wheelSwipe([0.5, 0.5], 0.001, 0.002), null);
});

test('pictures come quickly after a touch, then settle', () => {
  assert.ok(nextIn(100) < nextIn(10_000) && nextIn(10_000) < nextIn(120_000));
  assert.ok(nextIn(1e9) < 20_000 / 3, 'well inside the time after which the panel takes the browser for gone');
});

test('a slow connection is slow until pictures come quickly again, not with every other one', () => {
  let t = 1_000;
  const f = feed(() => t);
  const mine = f.restart();
  /** A picture that takes [ms]: whether it's too slow then, and whether the screen can be touched. */
  const comes = (ms) => { const asked = t; t += ms; f.shown(asked, mine); return [f.slow(), f.left() > 0]; };
  assert.deepEqual(comes(5_500), [false, true]);
  assert.deepEqual(comes(7_900), [true, false], 'nothing left to touch it by');
  for (const ms of [8_100, 7_500, 6_100, 5_900, 4_100]) assert.deepEqual(comes(ms), [true, false], ms + ' ms: still');
  f.lost();
  assert.ok(f.slow());
  assert.deepEqual(comes(4_000), [false, true]);
  assert.deepEqual(comes(5_900), [false, true]);
  comes(9_000);
  f.restart();
  assert.equal(f.slow(), false, 'a new control starts afresh');
});

test('a touch goes only to a picture of this control that came in time', () => {
  let t = 1_000;
  const f = feed(() => t);
  assert.equal(f.left(), 0, 'none yet');
  const first = f.restart();
  f.shown(t, first);
  assert.equal(f.left(), STALE_MS);
  t += STALE_MS - 1;
  assert.equal(f.left(), 1);
  t += 1;
  assert.equal(f.left(), 0, 'no new one came');
  f.shown(t - 3_000, first);
  assert.equal(f.left(), STALE_MS - 3_000, 'as old as when it was asked for');
  f.lost();
  assert.equal(f.left(), 0);
  const second = f.restart();
  f.shown(t, first);
  assert.equal(f.left(), 0, "the last control's late picture");
  f.shown(t, second);
  assert.ok(f.left());
  t -= 60_000;
  assert.equal(f.left(), 0, 'a clock set back');
  assert.ok(nextIn(60_000) * 2 < STALE_MS, 'a feed in its slowest step stays live');
});
