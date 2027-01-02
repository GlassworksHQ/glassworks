/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Overview's live screen: node --test core/src/test/js/*.test.mjs

import assert from 'node:assert/strict';
import { test } from 'node:test';
import { MISSES, NEXT_MS, SLOW_MS, watch } from '../../main/assets/manage/overview-core.js';

const words = { looking: 'looking', live: 'live', ended: 'ended', lost: 'lost', gone: 'gone', signedOut: 'signed out' };
const picture = { status: 200, blob: 'jpeg' };
const settle = () => new Promise((ok) => setImmediate(ok));

/** A watch with a panel that gives [answers] to each picture in turn, then the last one; time passes with `tick`. */
function page(answers = [picture], start = { status: 200, watch: '7' }) {
  const p = { asked: [], about: [], shown: null, said: null, state: null, timers: [], hold: null };
  const post = async (to, id) => {
    p.asked.push(to);
    p.about.push(id);
    if (p.hold) await p.hold;
    if (to === 'start') return typeof start === 'function' ? start() : start;
    if (to === 'stop') return { status: 200 };
    return answers.length > 1 ? answers.shift() : answers[0];
  };
  p.watch = watch({
    post, words,
    show: (b) => { p.shown = b; },
    say: (state, text, signIn) => { p.state = state; p.said = text; p.signIn = !!signIn; },
    later: (f, ms) => { p.timers.push({ f, ms }); return p.timers.length; },
    cancel: () => { p.timers = []; },
  });
  p.tick = async () => { const t = p.timers.shift(); assert.ok(t, 'something is due'); t.f(); await settle(); return t.ms; };
  p.pictures = () => p.asked.filter((x) => x === 'picture').length;
  return p;
}

test('nothing is asked for before a tap', async () => {
  const p = page();
  await settle();
  assert.deepEqual(p.asked, []);
  assert.equal(p.shown, null);
});

test('a tap shows the screen, and the next picture comes after a while', async () => {
  const p = page();
  await p.watch.start();
  assert.deepEqual(p.asked, ['start', 'picture']);
  assert.equal(p.shown, 'jpeg');
  assert.equal(p.said, 'live');
  assert.equal(await p.tick(), NEXT_MS);
  assert.equal(p.pictures(), 2);
  assert.equal(p.timers.length, 1, 'one at a time');
});

test('stopping takes the picture away, tells the panel and asks for nothing more', async () => {
  const p = page();
  await p.watch.start();
  assert.equal(p.watch.stop(), true);
  assert.equal(p.shown, null);
  assert.equal(p.said, 'ended');
  assert.equal(p.asked.at(-1), 'stop');
  assert.deepEqual(p.about, [undefined, '7', '7'], 'about the view that began');
  assert.equal(p.timers.length, 0);
  assert.equal(p.watch.stop(), false, 'once');
  assert.equal(p.asked.filter((x) => x === 'stop').length, 1);
});

test('a picture on its way when it stops is not shown', async () => {
  const p = page();
  await p.watch.start();
  let go;
  p.hold = new Promise((ok) => { go = ok; });
  const t = p.timers.shift();
  t.f();
  p.watch.stop(() => {});
  go();
  await settle();
  assert.equal(p.shown, null);
  assert.equal(p.timers.length, 0);
});

test('stopped before the panel answered, it is told once it has', async () => {
  const p = page();
  let go;
  p.hold = new Promise((ok) => { go = ok; });
  const started = p.watch.start();
  await settle();
  p.watch.stop(() => {});
  p.hold = null;
  go();
  await started;
  await settle();
  assert.deepEqual(p.asked, ['start', 'stop']);
  assert.equal(p.about.at(-1), '7');
  assert.equal(p.shown, null);
  assert.equal(p.state, 'off');
});

test('a stop of the view before does not name the next one', async () => {
  let n = 0;
  const p = page([picture], () => ({ status: 200, watch: String(++n) }));
  await p.watch.start();
  p.watch.stop();
  await p.watch.start();
  assert.deepEqual(p.asked, ['start', 'picture', 'stop', 'start', 'picture']);
  assert.deepEqual(p.about, [undefined, '1', '1', undefined, '2']);
  assert.equal(p.state, 'on');
});

test('stopped and started again before the panel answered, only the first view is ended', async () => {
  let n = 0;
  const p = page([picture], () => ({ status: 200, watch: String(++n) }));
  let go;
  p.hold = new Promise((ok) => { go = ok; });
  const first = p.watch.start();
  await settle();
  p.watch.stop();
  const second = p.watch.start();
  await settle();
  assert.deepEqual(p.asked, ['start'], 'the next one waits, so the two reach the panel in order');
  p.hold = null;
  go();
  await Promise.all([first, second]);
  await settle();
  assert.deepEqual(p.asked.filter((x) => x === 'stop').length, 1);
  assert.equal(p.about[p.asked.indexOf('stop')], '1');
  assert.equal(p.state, 'on');
  assert.equal(p.shown, 'jpeg');
});

test('a panel that says no is not asked for a picture, and its reason is said', async () => {
  const p = page([picture], { status: 409, problem: 'Sam is watching this panel now.' });
  await p.watch.start();
  assert.deepEqual(p.asked, ['start']);
  assert.equal(p.said, 'Sam is watching this panel now.');
  assert.equal(p.state, 'off');
});

test('a dark screen leaves the drawing with the reason, and comes when it is on', async () => {
  const p = page([{ status: 409, problem: 'dark' }, picture]);
  await p.watch.start();
  assert.equal(p.shown, null);
  assert.equal(p.said, 'dark');
  assert.equal(p.state, 'on');
  assert.equal(await p.tick(), SLOW_MS);
  assert.equal(p.shown, 'jpeg');
  assert.equal(p.said, 'live');
});

test('a gap on the network shows the drawing, not an old picture, and a long one ends it', async () => {
  const p = page([picture, { status: 0 }]);
  await p.watch.start();
  for (let i = 1; i < MISSES; i++) {
    await p.tick();
    assert.equal(p.shown, null);
    assert.equal(p.said, 'gone');
    assert.equal(p.state, 'on');
  }
  await p.tick();
  assert.equal(p.said, 'lost');
  assert.equal(p.state, 'off');
  assert.equal(p.asked.at(-1), 'stop', 'the panel is told, in case it still hears it');
  assert.equal(p.timers.length, 0);
});

test('one picture in between starts the count again', async () => {
  const p = page([picture, { status: 503 }, { status: 503 }, picture, { status: 503 }, { status: 503 }, picture]);
  await p.watch.start();
  for (let i = 0; i < 6; i++) await p.tick();
  assert.equal(p.state, 'on');
  assert.equal(p.shown, 'jpeg');
});

test('a start stopped while it waits is never sent', async () => {
  const p = page();
  let go;
  p.hold = new Promise((ok) => { go = ok; });
  const first = p.watch.start();
  await settle();
  p.watch.stop();
  const second = p.watch.start();
  p.watch.stop();
  p.hold = null;
  go();
  await Promise.all([first, second]);
  await settle();
  assert.deepEqual(p.asked, ['start', 'stop']);
  assert.equal(p.state, 'off');
});

for (const [status, problem, said] of [[410, 'x', 'ended'], [401, null, 'signed out'], [403, 'no administrator', 'no administrator']]) {
  test('an answer of ' + status + ' ends it', async () => {
    const p = page([picture, { status, problem }]);
    await p.watch.start();
    await p.tick();
    assert.equal(p.state, 'off');
    assert.equal(p.shown, null);
    assert.equal(p.said, said);
    assert.equal(p.timers.length, 0);
  });
}

test('Home Assistant has to say who it is first: the page can offer that, at the start and later', async () => {
  const again = { status: 403, problem: 'Continue with Home Assistant', signIn: true };
  const p = page([picture], again);
  await p.watch.start();
  assert.deepEqual([p.state, p.said, p.signIn], ['off', again.problem, true]);
  const later = page([picture, again]);
  await later.watch.start();
  assert.equal(later.signIn, false);
  await later.tick();
  assert.deepEqual([later.state, later.said, later.signIn], ['off', again.problem, true]);
  const over = page([{ status: 401, problem: "Alex isn't an administrator" }]);
  await over.watch.start();
  assert.deepEqual([over.said, over.signIn], ["Alex isn't an administrator", false], "the panel's own words for it");
});
