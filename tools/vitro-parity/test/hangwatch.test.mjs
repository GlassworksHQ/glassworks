// The device run's limits on waiting: every adb call (lib/adbdrop.mjs) and the run as a whole (lib/hangwatch.mjs).
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { AdbWatch, adbLimit, adbRunner } from '../lib/adbdrop.mjs';
import { HANG_MS, HangWatch, publicLog, RECOVERY_MS } from '../lib/hangwatch.mjs';

const driver = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');

/** A watch on a clock the test moves. */
function watched() {
  const t = { now: 0, hangs: [] };
  t.watch = new HangWatch({ now: () => t.now, onHang: (h) => t.hangs.push(h) });
  t.pass = (ms) => { t.now += ms; t.watch.tick(); };
  return t;
}

test('a run that goes on is left alone, a quiet one is said with the last thing seen', () => {
  const t = watched();
  for (let i = 0; i < 5; i++) { t.pass(HANG_MS - 1); t.watch.saw(`b00${i}`); }
  assert.deepEqual(t.hangs, []);
  t.pass(HANG_MS);
  assert.deepEqual(t.hangs, [{ last: 'b004', quiet: HANG_MS, hangs: 1 }]);
  t.pass(HANG_MS - 1);
  assert.equal(t.hangs.length, 1, 'the next one gets its full time');
  t.pass(1);
  assert.equal(t.hangs[1].hangs, 2);
});

test('a recovery gets longer, and the run its usual limit after it, failed or not', async () => {
  const t = watched();
  await assert.rejects(t.watch.during('the setup', async () => {
    t.pass(RECOVERY_MS - 1);
    assert.deepEqual(t.hangs, []);
    t.pass(1);
    assert.deepEqual(t.hangs.map((h) => h.last), ['the setup']);
    throw new Error('no');
  }), /no/);
  t.pass(HANG_MS);
  assert.equal(t.hangs[1].last, 'the setup, done');
});

test('the log it shows holds no address, credential or network line', () => {
  const log = ['I/ActivityManager( 1): Start proc 12:dev.x for service', 'D/NetworkMonitor/101( 2): PROBE_DNS example.com OK 203.0.114.7', 'I/adbd( 3): auth key abc',
    'D/Foo( 4): peer 10.0.2.2 and fe80::1:2 at 02:00:00:aa:bb:cc', '', 'E/AndroidRuntime( 5): FATAL EXCEPTION: main'].join('\n');
  assert.equal(publicLog(log), ['I/ActivityManager( 1): Start proc 12:dev.x for service', 'D/Foo( 4): peer 192.0.2.1 and 2001:db8::1 at 00:00:5e:00:53:00', 'E/AndroidRuntime( 5): FATAL EXCEPTION: main'].join('\n'));
  assert.equal(publicLog('a\nb\nc', 2), 'b\nc');
  assert.match(driver, /publicLog\(o\)/);
});

test('an adb call that never answers is stopped, and says which it was', async () => {
  const watch = new AdbWatch();
  const adb = adbRunner({ bin: process.execPath, args: () => ['-e', 'setInterval(() => {}, 1000)'], watch, limitMs: () => 300 });
  const from = Date.now();
  await assert.rejects(adb('shell', 'id -u'), /^Error: adb shell id -u: no answer in 0\.3 s$/);
  assert.ok(Date.now() - from < 5000);
  assert.deepEqual(watch.since(0), [], 'a call without an answer is no dropped connection');
});

test('an adb call that fails by itself keeps its own words', async () => {
  const adb = adbRunner({ bin: process.execPath, args: () => ['-e', 'console.error("error: closed"); process.exit(1)'] });
  await assert.rejects(adb('shell', 'true'), (e) => /error: closed/.test(e.stderr) && !/no answer/.test(e.message));
});

test('only the slow adb calls get longer, and none gets more than the watchdog allows a recovery', () => {
  assert.deepEqual([adbLimit(['shell', 'id -u']), adbLimit(['root']), adbLimit(['install', '-r']), adbLimit(['wait-for-device'])], [120_000, 120_000, 300_000, 300_000]);
  assert.ok(adbLimit(['install']) < HANG_MS && HANG_MS < RECOVERY_MS);
});

test('device.mjs watches the setup, every app start and every screen, and not what a left-open page polls', () => {
  assert.match(driver, /hang\.during\("the emulator's setup"/);
  assert.match(driver, /hang\.saw\(`app start \$\{launches\}`\)/);
  assert.match(driver, /hang\.saw\(`\$\{current\.id\} handed out/);
  const steps = driver.match(/const APP_STEPS = new Set\(\[([^\]]*)\]\)/)[1];
  for (const p of ['/begin', '/png', '/result', '/probe/request']) assert.ok(steps.includes(`'${p}'`), p);
  for (const p of ['/next', '/probe/next', '/island/state']) assert.ok(!steps.includes(`'${p}'`), p);
});

test('both picture jobs have the same limit', () => {
  const yml = readFileSync(new URL('../../../.github/workflows/pr.yml', import.meta.url), 'utf8');
  const limit = (job) => yml.split(`\n  ${job}:\n`)[1].match(/\n {4}timeout-minutes: (\d+)/)[1];
  assert.equal(limit('vitro-parity'), limit('vitro-parity-big'));
});
