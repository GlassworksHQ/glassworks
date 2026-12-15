// lib/adbdrop.mjs (#1691) against a fake adb whose connection drops mid-capture: no emulator.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  AdbWatch, MAX_ADB_REDRAWS, adbGiveUp, adbRecord, adbRunner, adbStep, drawToken, isAdbDrop, noteAdbRedraw, reconnect, sameDraw, settleDrops,
} from '../lib/adbdrop.mjs';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const withTimeout = (p, ms) => Promise.race([p, new Promise((_, no) => setTimeout(() => no(new Error(`no answer in ${ms} ms`)), ms).unref())]);

/** Waits until [pred] returns true or throws after [timeoutMs]. */
async function waitUntil(pred, timeoutMs = 5000, stepMs = 10) {
  const until = Date.now() + timeoutMs;
  while (!pred()) {
    if (Date.now() >= until) throw new Error(`condition not met within ${timeoutMs} ms`);
    await sleep(stepMs);
  }
}

/**
 * A fake adb: `get-state` answers `device` while the state file says `up`, and fails as adb does on a dropped
 * emulator (`error: device offline`) while it says `down`; `shell` likewise; `reconnect` and `wait-for-device` bring
 * it back up. Every call is logged.
 */
function fakeAdb() {
  const dir = mkdtempSync(join(tmpdir(), 'fake-adb-'));
  const state = join(dir, 'state');
  const log = join(dir, 'calls');
  const hold = join(dir, 'hold');
  const started = join(dir, 'started');
  writeFileSync(state, 'up');
  writeFileSync(log, '');
  const bin = join(dir, 'adb');
  writeFileSync(bin, `#!/usr/bin/env node
const fs = require('fs');
const a = process.argv.slice(2).filter((x, i, all) => !(x === '-s' || all[i - 1] === '-s'));
function finish() {
  fs.appendFileSync(${JSON.stringify(log)}, a.join(' ') + '\\n');
  const st = fs.readFileSync(${JSON.stringify(state)}, 'utf8').trim();
  const up = st === 'up';
  if (st === 'restarted') { fs.writeFileSync(${JSON.stringify(state)}, 'up'); process.stderr.write('* daemon not running; starting now at tcp:5081\\n* daemon started successfully\\n'); process.stdout.write(a[0] === 'get-state' ? 'device\\n' : 'ok\\n'); process.exit(0); }
  if (st === 'stale' && a[0] === 'get-state') { process.stdout.write('offline\\n'); process.exit(0); }
  if (a[0] === 'reconnect' || a[0] === 'wait-for-device') { fs.writeFileSync(${JSON.stringify(state)}, 'up'); process.exit(0); }
  if (!up) { process.stderr.write(a[0] === 'reverse' ? "adb: error: could not connect to TCP port 5554: Connection refused\\n" : 'error: device offline\\n'); process.exit(1); }
  if (a[0] === 'get-state') { process.stdout.write('device\\r\\n'); process.exit(0); }
  process.stdout.write('ok\\r\\n');
}
if (fs.existsSync(${JSON.stringify(hold)})) {
  fs.writeFileSync(${JSON.stringify(started)}, String(process.pid));
  const until = Date.now() + 10000;
  const wait = () => { if (fs.existsSync(${JSON.stringify(hold)}) && Date.now() < until) setTimeout(wait, 10); else finish(); };
  wait();
} else {
  finish();
}
`);
  chmodSync(bin, 0o755);
  return {
    bin,
    dir,
    started,
    drop: () => writeFileSync(state, 'down'),
    back: () => writeFileSync(state, 'up'),
    stale: () => writeFileSync(state, 'stale'),
    restarted: () => writeFileSync(state, 'restarted'),
    hold: () => writeFileSync(hold, '1'),
    release: () => rmSync(hold, { force: true }),
    calls: () => readFileSync(log, 'utf8').split('\n').filter(Boolean),
    done: () => rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }),
  };
}

/** Stops [watch], waits for any in-flight poll child to exit, then removes [adb]'s temp dir (#2320). */
async function stopAndClean(watch, adb = null) {
  watch.stop();
  await watch.idle();
  if (adb) await adb.done();
}

test('what adb and the emulator say when the connection drops is a drop; a crash is not', () => {
  for (const s of ['adb: device offline', 'error: device offline', "error: device 'emulator-5554' not found",
    'adb: error: could not connect to TCP port 5554: Connection refused', 'error: no devices/emulators found', 'error: closed',
    'error: connect failed: Connection refused', '* daemon not running; starting now at tcp:5081', 'error: cannot connect to daemon']) {
    assert.ok(isAdbDrop(s), s);
  }
  for (const s of ['INSTRUMENTATION_RESULT: shortMsg=Process crashed.', 'FAILURES!!!', 'device', '']) assert.ok(!isAdbDrop(s), s);
});

test('a screen whose connection dropped mid-capture is drawn again once adb is back, then kept', async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, args: (a) => ['-s', 'emulator-5584', ...a], watch });
  watch.start(() => call('get-state'), 40);
  try {
    const batch = { id: 'b007', cases: ['s-mini-media-player-sound_mode-full'] };
    // The first draw: the connection drops while it captures, and comes back before its result.
    const first = Date.now();
    await sleep(100);
    adb.drop();
    // A call the run makes meanwhile (the clock pin's `date`) fails as adb does.
    await assert.rejects(call('shell', 'date +%s'));
    await sleep(150);
    adb.back();
    const drops = watch.since(first);
    assert.ok(drops.length >= 1, 'the drop is seen');
    assert.ok(drops.some((d) => /device offline/.test(d.what)), JSON.stringify(drops));
    assert.equal(adbStep(batch, drops), 'redraw');
    assert.match(noteAdbRedraw(batch, drops), /^b007: the emulator's adb connection dropped while it drew \(.*device offline.*\): drawing it again once adb is back \(1 of 2\)$/);
    // Back: reconnected, waited for, and the reverse ports set again.
    let restored = 0;
    adb.drop();
    assert.equal(await reconnect({ adb: call, withTimeout, after: async () => { await call('reverse', 'tcp:1', 'tcp:1'); restored++; } }), true);
    assert.equal(restored, 1);
    const calls = adb.calls();
    assert.ok(calls.includes('reconnect offline') && calls.includes('wait-for-device') && calls.includes('reverse tcp:1 tcp:1'), calls.join('|'));
    // The second draw sees no drop: kept, with the first draw's drop in its record for the report.
    await watch.idle();
    const second = Date.now();
    await sleep(150);
    assert.deepEqual(watch.since(second), []);
    assert.equal(adbStep(batch, watch.since(second)), 'keep');
    const record = adbRecord(batch);
    assert.equal(record.redraws, 1);
    assert.ok(record.drops.some((d) => /device offline/.test(d)));
  } finally {
    await stopAndClean(watch, adb);
  }
});

test('a screen without a drop is kept as it is: a real mismatch is still judged', async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  watch.start(() => call('get-state'), 40);
  try {
    const start = Date.now();
    await sleep(200);
    assert.equal(await call('shell', 'echo'), 'ok\n');
    const batch = { id: 'b001', cases: ['tile-light'] };
    assert.equal(adbStep(batch, watch.since(start)), 'keep');
    assert.equal(adbRecord(batch), null);
  } finally {
    await stopAndClean(watch, adb);
  }
});

test(`a screen that drops on every draw gives up after ${MAX_ADB_REDRAWS} redraws, as a failure`, async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  watch.start(() => call('get-state'), 30);
  try {
    const batch = { id: 'b012', cases: ['more-info-update-notes'] };
    const steps = [];
    for (let draw = 0; draw <= MAX_ADB_REDRAWS; draw++) {
      const start = Date.now();
      adb.drop();
      await waitUntil(() => watch.since(start).length > 0);
      adb.back();
      const drops = watch.since(start);
      const step = adbStep(batch, drops);
      steps.push(step);
      if (step === 'redraw') noteAdbRedraw(batch, drops);
      else assert.match(adbGiveUp(batch, drops), /^the emulator's adb connection dropped during each of its 3 draws \(.*\): not compared$/);
      // Wait for any in-flight poll that observed `down` to finish before starting the next draw.
      await watch.idle();
    }
    assert.deepEqual(steps, ['redraw', 'redraw', 'give-up']);
  } finally {
    await stopAndClean(watch, adb);
  }
});

test('an adb call that fails because the connection dropped is noted, with no poll running', async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  try {
    const start = Date.now();
    adb.drop();
    await assert.rejects(call('reverse', 'tcp:1', 'tcp:1'));
    await sleep(20);
    assert.deepEqual(watch.since(start).map((d) => d.what), ['adb: error: could not connect to TCP port 5554: Connection refused']);
  } finally {
    await adb.done();
  }
});

test('a call that succeeds after adb started its server again is a drop: the reverse ports went with the old one', async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  try {
    const start = Date.now();
    adb.restarted();
    assert.equal(await call('shell', 'date +%s'), 'ok\n');
    await sleep(20);
    assert.deepEqual(watch.since(start).map((d) => d.what), ['* daemon not running; starting now at tcp:5081']);
    // A call with nothing on stderr notes nothing.
    await call('shell', 'echo');
    await sleep(20);
    assert.equal(watch.since(start).length, 1);
  } finally {
    await adb.done();
  }
});

test('an app start that ended because adb went: the check right after it sees the drop, though the device answers', async () => {
  // device.mjs checks the connection once `am instrument` ends: a server that went away ended it at once, before the
  // poll or any other call, and the check's own call starts the server again (stderr), answering `device`.
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  try {
    const start = Date.now();
    adb.restarted();
    await watch.check(() => call('get-state'));
    assert.deepEqual(watch.since(start).map((d) => d.what), ['* daemon not running; starting now at tcp:5081']);
    // A crash with adb fine: the same check finds nothing, and the crash is handled as one.
    const later = Date.now() + 1;
    await sleep(5);
    await watch.check(() => call('get-state'));
    assert.deepEqual(watch.since(later), []);
  } finally {
    await adb.done();
  }
});

test('a device adb lists in another state than `device` (offline) is a drop too', async () => {
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  try {
    const start = Date.now();
    adb.stale();
    await watch.check(() => call('get-state'));
    assert.deepEqual(watch.since(start).map((d) => d.what), ['adb get-state: offline']);
  } finally {
    await adb.done();
  }
});

test("only adb's own lines are a drop: a test's stack that says the same words isn't", () => {
  const instrument = [
    'INSTRUMENTATION_STATUS: stack=java.net.ConnectException: Failed to connect to /127.0.0.1:46333: Connection refused',
    '\tat okhttp3.internal.connection.RealConnection.connect(RealConnection.kt:1)',
    'Caused by: java.io.IOException: Broken pipe',
    'java.net.SocketException: Connection reset by peer',
    'INSTRUMENTATION_RESULT: shortMsg=Process crashed.',
  ].join('\n');
  assert.ok(!isAdbDrop(instrument));
  const watch = new AdbWatch();
  assert.equal(watch.note(instrument), false);
  assert.equal(watch.note(`${instrument}\nerror: closed`), true);
  assert.deepEqual(watch.drops.map((d) => d.what), ['error: closed']);
});

test('a get-state that only times out (a busy emulator) is not a drop on its own', async () => {
  const watch = new AdbWatch();
  await watch.check(() => Promise.reject(new Error('no answer in 5 s')));
  assert.deepEqual(watch.drops, []);
  await watch.check(() => Promise.reject(Object.assign(new Error('Command failed: adb get-state'), { stderr: 'error: device offline\n' })));
  assert.deepEqual(watch.drops.map((d) => d.what), ['adb get-state: error: device offline']);
});

test('settleDrops: a redraw is queued once, a give-up fails its cards, and adb is recovered either way (#1695 review)', async () => {
  const drops = [{ at: 1, what: 'error: device offline' }];
  const queue = [];
  const failures = {};
  const adbScreens = {};
  let recovered = 0;
  const recover = async () => { recovered++; };
  const batch = { id: 'b002', cases: ['s-mini-media-player-sound_mode-full', 'tile-light'], blank: true, overflow: true };
  const args = { queue, failures, adbScreens, recover };
  // No drop: nothing done.
  assert.equal(await settleDrops({ batch, drops: [], ...args }), false);
  assert.equal(recovered, 0);
  // A drop: queued again, its flags from the dropped draw cleared, adb recovered.
  assert.equal(await settleDrops({ batch, drops, ...args }), true);
  assert.deepEqual(queue, [batch]);
  assert.equal(batch.adbRedraws, 1);
  assert.equal(batch.blank, false);
  assert.equal(batch.overflow, false);
  assert.equal(recovered, 1);
  // The same draw ending a second way (its late /result after the app start's end): not queued or counted twice.
  assert.equal(await settleDrops({ batch, drops, ...args }), true);
  assert.deepEqual(queue, [batch]);
  assert.equal(batch.adbRedraws, 1);
  // Drawn again and dropped again, then a third time: its cards fail, and adb is recovered for the screens after it.
  queue.length = 0;
  await settleDrops({ batch, drops, ...args });
  queue.length = 0;
  const before = recovered;
  assert.equal(await settleDrops({ batch, drops, ...args }), true);
  assert.deepEqual(queue, []);
  assert.equal(recovered, before + 1);
  assert.deepEqual(Object.keys(failures), batch.cases);
  assert.match(failures['tile-light'].why, /dropped during each of its 3 draws/);
  assert.equal(failures['tile-light'].attempts, 3);
  assert.equal(adbScreens.b002.gaveUp, true);
  // Between screens (no screen current): adb is recovered all the same, so the next app start reaches the run.
  const between = recovered;
  assert.equal(await settleDrops({ batch: null, drops, ...args }), true);
  assert.equal(recovered, between + 1);
});

test('a poll still running when a capture ends is waited for: its drop counts for that capture (Codacy on #1695)', async () => {
  const watch = new AdbWatch();
  let answer;
  // The poll's get-state is out when the capture ends, and comes back with a drop only afterwards.
  watch.start(() => new Promise((_, no) => { answer = no; }), 10);
  try {
    await sleep(40);
    assert.ok(answer, 'the poll is out');
    const idle = watch.idle();
    setTimeout(() => answer(Object.assign(new Error('Command failed'), { stderr: 'error: device offline\n' })), 30);
    await idle;
    assert.deepEqual(watch.drops.map((d) => d.what), ['adb get-state: error: device offline']);
  } finally {
    await stopAndClean(watch);
  }
  // With no poll out, nothing to wait for.
  await new AdbWatch().idle();
});

test("a result judged after its waits only if its draw is still the one going on (Opus re-review on #1695)", () => {
  // /result takes the draw's identity before its waits (the sampler, the poll, get-state: up to 20 s). Meanwhile the
  // app start can end, the screen be settled and queued, the app start again and /next begin another draw: then this
  // result is stale, and judging it would set current to null under the new draw (its cards never reaching failures).
  const a = { id: 'b002' };
  const b = { id: 'b003' };
  const token = drawToken(a, 1000);
  assert.equal(sameDraw(token, a, 1000), true);
  assert.equal(sameDraw(token, b, 5000), false, 'another screen is being drawn');
  assert.equal(sameDraw(token, a, 5000), false, 'the same screen, drawn again after an adb drop');
  assert.equal(sameDraw(token, null, 1000), false, 'no screen any more');
  assert.equal(sameDraw(drawToken(null, 1000), null, 1000), false, 'nothing was being drawn');
});

test('a burst of failing calls in the same second is one drop', () => {
  let t = 1000;
  const watch = new AdbWatch({ now: () => t });
  watch.note('error: device offline');
  t += 200;
  watch.note('error: device offline');
  t += 2000;
  watch.note('error: device offline');
  watch.note('Process crashed');
  assert.equal(watch.drops.length, 2);
  assert.deepEqual(watch.since(1500).map((d) => d.at), [3200]);
});

test('stopAndClean waits for a held fake-adb poll before removing its temp dir (#2320)', async () => {
  // Deterministically hold a fake-adb poll child open, call the shared stopAndClean() helper used by every
  // polling test, confirm cleanup stays pending and keeps the temp dir intact while the child is running, then
  // release the child and verify cleanup finishes cleanly without ENOTEMPTY. Removing `await watch.idle()` from
  // stopAndClean() fails this test immediately because adb.done() runs while the child is still held.
  const adb = fakeAdb();
  const watch = new AdbWatch();
  const call = adbRunner({ bin: adb.bin, watch });
  adb.hold();
  watch.start(() => call('get-state'), 10);
  try {
    const deadline = Date.now() + 5000;
    while (!existsSync(adb.started) && Date.now() < deadline) await sleep(10);
    assert.equal(existsSync(adb.started), true, 'fake-adb poll child started and is held open');
    let cleaned = false;
    const cleanup = stopAndClean(watch, adb).then(() => { cleaned = true; });
    await sleep(50);
    assert.equal(cleaned, false, 'stopAndClean() must stay pending while the held fake-adb child is running');
    assert.equal(existsSync(adb.dir), true, 'temp dir must not be removed before the in-flight poll exits');
    assert.notEqual(watch.inflight, null);
    adb.release();
    await withTimeout(cleanup, 5000);
    assert.equal(cleaned, true, 'stopAndClean() resolves once the fake-adb child exits');
    assert.equal(watch.inflight, null);
    assert.equal(existsSync(adb.dir), false, 'temp dir removed cleanly after idle()');
  } finally {
    adb.release();
    await stopAndClean(watch, adb);
  }
});
