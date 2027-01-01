/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Remote control's logic, without the page: a pointer's path on the picture as the gesture the panel plays
// (ManageRemote.Gesture: `x,y,ms;…`, x and y from 0 to 1). remote.js uses it; node --test checks it.

/** What the panel takes at most: ManageRemote.Gesture's MAX_POINTS and MAX_MS. */
export const MAX_POINTS = 200;
export const MAX_MS = 10_000;

/** No point closer in time to the last than this: the panel's own touch screen reports about as often. */
const STEP_MS = 16;

const inside = (v) => Math.min(1, Math.max(0, v));

/** A path that starts at [first] ([x, y]) at [t0]: `points` as [x, y, ms], more with `add`. */
export function trail(first, t0) {
  const points = [[inside(first[0]), inside(first[1]), 0]];
  return {
    points,
    add([x, y], t) {
      const ms = Math.max(0, Math.round(t - t0));
      const last = points[points.length - 1];
      const p = [inside(x), inside(y), ms];
      // The newest place always counts: too soon after the last, it takes that one's turn, but the first stays.
      if (points.length > 1 && ms - last[2] < STEP_MS) points[points.length - 1] = [p[0], p[1], last[2]];
      else points.push(p);
    },
  };
}

/** [points] as the panel takes them: thinned out evenly when there are too many, cut at the longest a gesture may last. */
export function gesture(points) {
  let list = points.filter((p) => p[2] <= MAX_MS);
  if (list.length < points.length) list.push([...points[points.length - 1].slice(0, 2), MAX_MS]);
  if (list.length > MAX_POINTS) {
    const step = (list.length - 1) / (MAX_POINTS - 1);
    list = Array.from({ length: MAX_POINTS }, (_, i) => list[Math.round(i * step)]);
  }
  return list.map(([x, y, ms]) => x.toFixed(4) + ',' + y.toFixed(4) + ',' + ms).join(';');
}

/**
 * A wheel's turn at [from] as a swipe the other way: down the page is a finger going up. [dx], [dy]: how far, as a part of
 * the picture. It rests at the end, so the page stops there instead of gliding on. Null for no real movement.
 */
export function wheelSwipe(from, dx, dy) {
  // One direction at a time, as a wheel means it.
  const [mx, my] = Math.abs(dx) > Math.abs(dy) ? [dx, 0] : [0, dy];
  if (Math.abs(mx) + Math.abs(my) < 0.01) return null;
  // From the middle of what's left to cross, so a swipe near an edge still has room; never from the edge itself.
  const span = (v, m) => { const len = Math.max(-0.7, Math.min(0.7, m)); const a = Math.min(0.95, Math.max(0.05, v)); const b = a - len; return b < 0.05 ? [0.05 + len, 0.05] : b > 0.95 ? [0.95 + len, 0.95] : [a, b]; };
  const [x0, x1] = mx ? span(from[0], mx) : [inside(from[0]), inside(from[0])];
  const [y0, y1] = my ? span(from[1], my) : [inside(from[1]), inside(from[1])];
  const points = Array.from({ length: 13 }, (_, i) => [x0 + ((x1 - x0) * i) / 12, y0 + ((y1 - y0) * i) / 12, i * 16]);
  points.push([x1, y1, 300]);
  return gesture(points);
}

/**
 * How old the picture may be, from when it was asked for, for a touch to still go out: what's under the finger may be
 * something else by then. Pictures come at most 2 s apart ([nextIn]), and a slow panel takes a few seconds for one.
 */
export const STALE_MS = 8_000;

/**
 * A picture that took longer than this to get here leaves no time to touch it by: the connection is too slow. Once it is, it
 * stays so until one comes in [QUICK_MS], so what the page says doesn't change with every picture.
 */
export const SLOW_MS = 6_000;
export const QUICK_MS = 4_000;

/**
 * Whether the picture on the page is live: one of this session of control that came in time. `restart` when control begins
 * or the page comes back, `shown(asked)` once a picture asked for at [asked] is on the page, `lost` when one didn't come.
 * Another session's late picture doesn't count: [session] is given with each, as `restart` returned it.
 */
export function feed(now = Date.now) {
  let session = 0;
  let at = null;
  let slow = false;
  return {
    restart() { at = null; slow = false; return ++session; },
    shown(asked, mine) {
      if (mine !== session) return;
      at = asked;
      slow = now() - asked > (slow ? QUICK_MS : SLOW_MS);
    },
    lost() { at = null; },
    /** Pictures come too slowly to touch anything by. */
    slow: () => slow,
    /** How long the picture stays live, in ms; 0 when it isn't. A clock set back says nothing about its age. */
    left() { const age = at === null || slow ? -1 : now() - at; return age >= 0 && age < STALE_MS ? STALE_MS - age : 0; },
  };
}

/** How long to wait for the next picture, [ms] after the last touch: quick while something is happening. */
export const nextIn = (ms) => (ms < 6_000 ? 150 : ms < 30_000 ? 800 : 2_000);
