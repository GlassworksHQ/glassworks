import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ScreenGuard } from '../lib/screenguard.mjs';

// #2747: a local run on a 1620x1080 skin refused `wm size 1620x8100` (it stayed 1620x2160), drew both sides with zero
// slots and no PNGs, and exited 0.
test('a screen whose canvas size never took fails, named with the size it asked for and the size it got', () => {
  const guard = new ScreenGuard();
  guard.refused('b001', 'web', '1620x8100', '1620x2160');
  guard.refused('b001', 'vitro', '1620x8100', '1620x2160');
  guard.drew('b001', 'web', 0, 4);
  guard.drew('b001', 'vitro', 0, 4);
  // Kept and empty on both sides, but the canvas is the cause: said once, not again as two empty captures.
  guard.kept('b001', { frontend: false });
  assert.equal(guard.failed, true);
  assert.deepEqual(guard.failures({ b001: ['tile-a', 'tile-b'] }), {
    'tile-a': { why: 'its screen b001 drew on a 1620x2160 display in web: wm size 1620x8100 never took', batch: 'b001', log: '' },
    'tile-b': { why: 'its screen b001 drew on a 1620x2160 display in web: wm size 1620x8100 never took', batch: 'b001', log: '' },
  });
  assert.deepEqual(guard.errors(), [
    '::error title=Vitro device parity::b001 web: wm size 1620x8100 never took (the display stayed 1620x2160)',
    '::error title=Vitro device parity::b001 vitro: wm size 1620x8100 never took (the display stayed 1620x2160)',
  ]);
});

test('a planned screen that captured no slots fails, on each side that drew none', () => {
  const guard = new ScreenGuard();
  guard.drew('b002', 'web', 0, 8);
  guard.drew('b002', 'vitro', 8, 8);
  guard.kept('b002', { frontend: false });
  assert.equal(guard.failed, true);
  assert.deepEqual(guard.failures({ b002: ['button'] }), {
    button: { why: 'its screen b002 captured no slots in web, where 8 were planned', batch: 'b002', log: '' },
  });
  assert.deepEqual(guard.errors(), ['::error title=Vitro device parity::b002: web captured no slots (8 planned)']);
});

test('the last draw of a screen decides: a redraw that captured its slots clears an empty first draw', () => {
  const guard = new ScreenGuard();
  guard.drew('b003', 'vitro', 0, 4);
  guard.drew('b003', 'vitro', 4, 4);
  guard.drew('b003', 'web', 4, 4);
  guard.kept('b003', { frontend: false });
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.failures({ b003: ['x'] }), {});
  assert.deepEqual(guard.errors(), []);
});

test('a screen with no planned count, or none planned, never fails for being empty', () => {
  const guard = new ScreenGuard();
  // A view screen (`view_config`): the slots it draws aren't known ahead (expect -1).
  guard.drew('b004', 'web', 0, -1);
  // A case whose reference has no slot (expect 0), and one the result came for without a plan.
  guard.drew('b005', 'vitro', 0, 0);
  guard.drew('b006', 'vitro', 0, undefined);
  for (const b of ['b004', 'b005', 'b006']) guard.kept(b, { frontend: false });
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.errors(), []);
});

test('a card the run already failed keeps its own reason', () => {
  const guard = new ScreenGuard();
  guard.drew('b007', 'web', 0, 2);
  guard.kept('b007', { frontend: false });
  const failures = { a: { why: 'the app crashed', batch: 'b007', log: 'stack' } };
  Object.assign(failures, guard.failures({ b007: ['a', 'b'] }, failures));
  assert.equal(failures.a.why, 'the app crashed');
  assert.equal(failures.b.why, 'its screen b007 captured no slots in web, where 2 were planned');
});

// CI's nightly (run 49819160419, shards 4 and 5): a screen with a card Vitro hands to HA's frontend draws no slot in
// Vitro and isn't kept, but split until that card is alone; the lone card's screen is kept, drawn by HA's frontend.
test('a screen split for another draw is judged by its parts, and a kept hand-off to HA\'s frontend by none', () => {
  const guard = new ScreenGuard();
  guard.drew('b570', 'web', 48, 48);
  guard.drew('b570', 'vitro', 0, 48);
  guard.drew('b570a', 'web', 44, 44);
  guard.drew('b570a', 'vitro', 44, 44);
  guard.kept('b570a', { frontend: false });
  guard.drew('b570b', 'web', 4, 4);
  guard.drew('b570b', 'vitro', 0, 4);
  guard.kept('b570b', { frontend: true });
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.errors(), []);
  // A kept part that drew nothing natively still fails.
  guard.drew('b570c', 'vitro', 0, 4);
  guard.kept('b570c', { frontend: false });
  assert.deepEqual(guard.errors(), ['::error title=Vitro device parity::b570c: vitro captured no slots (4 planned)']);
});

// Codacy on #2804: a screen drawn again (after an adb drop, a blank capture or islands not gone still) begins again,
// and device.mjs sets the canvas size again. Its refusal is the attempt's, not the screen's.
test('a redraw whose canvas size took clears the refusal of the attempt it replaces, side by side', () => {
  const guard = new ScreenGuard();
  guard.refused('b008', 'web', '1620x8100', '1620x2160');
  guard.refused('b008', 'vitro', '1620x8100', '1620x2160');
  // Drawn again after an adb drop: this time the size takes on both sides.
  guard.sized('b008', 'web');
  guard.sized('b008', 'vitro');
  guard.drew('b008', 'web', 4, 4);
  guard.drew('b008', 'vitro', 4, 4);
  guard.kept('b008', { frontend: false });
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.errors(), []);
  // A side whose redraw still didn't take keeps its refusal, whatever the other side's did.
  guard.refused('b009', 'web', '1620x8100', '1620x2160');
  guard.sized('b009', 'vitro');
  guard.kept('b009', { frontend: false });
  assert.deepEqual(guard.errors(), ['::error title=Vitro device parity::b009 web: wm size 1620x8100 never took (the display stayed 1620x2160)']);
});

// A screen begun at a refused size can still be split after its draw (overflow, a hand-off to HA's frontend, no frame):
// its parts begin under their own ids and set the size again. The parent is judged by them, its refusal with it.
test('a refused screen that is split is judged by its parts, which sized fine', () => {
  const guard = new ScreenGuard();
  guard.refused('b570', 'web', '1620x8100', '1620x2160');
  guard.refused('b570', 'vitro', '1620x8100', '1620x2160');
  guard.drew('b570', 'web', 48, 48);
  guard.drew('b570', 'vitro', 0, 48);
  for (const part of ['b570a', 'b570b']) {
    guard.sized(part, 'web');
    guard.sized(part, 'vitro');
    guard.drew(part, 'web', 4, 4);
    guard.drew(part, 'vitro', 4, 4);
    guard.kept(part, { frontend: false });
  }
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.failures({ b570: ['x', 'y'], b570a: ['x'], b570b: ['y'] }), {});
  assert.deepEqual(guard.errors(), []);
});
