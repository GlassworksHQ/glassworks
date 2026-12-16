import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ScreenGuard } from '../lib/screenguard.mjs';

// #2747: a local run on a 1620x1080 skin refused `wm size 1620x8100` (it stayed 1620x2160), drew both sides with zero
// slots and no PNGs, and exited 0.
test('a screen whose canvas size never took fails, named with the size it asked for and the size it got', () => {
  const guard = new ScreenGuard();
  guard.refused('b001', '1620x8100', '1620x2160');
  guard.drew('b001', 'web', 0, 4);
  guard.drew('b001', 'vitro', 0, 4);
  assert.equal(guard.failed, true);
  assert.deepEqual(guard.failures({ b001: ['tile-a', 'tile-b'] }), {
    'tile-a': { why: 'its screen b001 drew on a 1620x2160 display: wm size 1620x8100 never took', batch: 'b001', log: '' },
    'tile-b': { why: 'its screen b001 drew on a 1620x2160 display: wm size 1620x8100 never took', batch: 'b001', log: '' },
  });
  assert.deepEqual(guard.errors(), [
    '::error title=Vitro device parity::b001: wm size 1620x8100 never took (the display stayed 1620x2160)',
  ]);
});

test('a planned screen that captured no slots fails, on each side that drew none', () => {
  const guard = new ScreenGuard();
  guard.drew('b002', 'web', 0, 8);
  guard.drew('b002', 'vitro', 8, 8);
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
  assert.equal(guard.failed, false);
  assert.deepEqual(guard.errors(), []);
});

test('a card the run already failed keeps its own reason', () => {
  const guard = new ScreenGuard();
  guard.drew('b007', 'web', 0, 2);
  const failures = { a: { why: 'the app crashed', batch: 'b007', log: 'stack' } };
  Object.assign(failures, guard.failures({ b007: ['a', 'b'] }, failures));
  assert.equal(failures.a.why, 'the app crashed');
  assert.equal(failures.b.why, 'its screen b007 captured no slots in web, where 2 were planned');
});
