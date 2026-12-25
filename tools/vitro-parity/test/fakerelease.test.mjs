// The device run draws each case against the HA release it names (#2882, lib/fakerelease.mjs): the screens in release
// order, and the fake started again on the same port, serving that release, before a screen of another one.
import test from 'node:test';
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import { byRelease, frontendAppOf, ReleaseFakes, switchRelease } from '../lib/fakerelease.mjs';
import { startFakeServer } from '../lib/fake.mjs';
import { batchKey } from '../lib/batches.mjs';

const ROOT = fileURLToPath(new URL('../../../', import.meta.url));

test('a case of another HA release never shares a screen with the default release', () => {
  const card = { type: 'tile', entity: 'light.a' };
  const now = { id: 'a', card, fixture: {} };
  assert.notEqual(batchKey({ ...now, ha: '2026.11' }), batchKey(now));
  assert.equal(batchKey({ ...now, id: 'b', ha: '2026.11' }), batchKey({ ...now, ha: '2026.11' }));
});

test("the default release's screens first, then each other release's, each in its own order", () => {
  const screens = [{ id: 'b1', ha: '2026.11' }, { id: 'b2' }, { id: 'b3', ha: '2026.10' }, { id: 'b4', ha: '2026.11' }, { id: 'b5', ha: '2026.12' }];
  const releaseOf = (b) => b.ha || '2026.12';
  assert.deepEqual(byRelease(screens, releaseOf, '2026.12').map((b) => b.id), ['b2', 'b5', 'b1', 'b4', 'b3']);
});

function stubs() {
  const log = [];
  let port = 0;
  const start = async (release) => {
    const f = { release, origin: `http://127.0.0.1:${port || 4000}`, stop: async () => { log.push(`stop ${release}`); } };
    log.push(`start ${release}`);
    return f;
  };
  return { log, start, setPort: (p) => { port = p; } };
}

test('the same release keeps the fake it has', async () => {
  const { log, start } = stubs();
  const fake = await start('2026.12');
  assert.equal(await switchRelease(fake, '2026.12', { start, setup: async () => ({ release: '2026.12' }) }), fake);
  assert.deepEqual(log, ['start 2026.12']);
});

test('another release: the fake stops, one serving it starts and gets the home', async () => {
  const { log, start } = stubs();
  const fake = await start('2026.12');
  const homes = [];
  const next = await switchRelease(fake, '2026.11', { start, setup: async (f) => { homes.push(f.release); return { release: '2026.11' }; } });
  assert.equal(next.release, '2026.11');
  assert.deepEqual(homes, ['2026.11']);
  assert.deepEqual(log, ['start 2026.12', 'stop 2026.12', 'start 2026.11']);
});

test('a fake that says it serves another release fails the switch and is stopped', async () => {
  const { log, start } = stubs();
  const fake = await start('2026.12');
  await assert.rejects(switchRelease(fake, '2026.11', { start, setup: async () => ({ release: '2026.12' }) }), /serves HA 2026\.12, not 2026\.11/);
  assert.deepEqual(log, ['start 2026.12', 'stop 2026.12', 'start 2026.11', 'stop 2026.11']);
});

test('the real fake: started for a release, then again on the same port for another', { timeout: 120000 }, async () => {
  // The tests' stub frontend (test_fakehome.py's): no wheel download.
  process.env.GW_PERF_FRONTEND = join(ROOT, 'tools', 'perf', 'test', 'stub_frontend');
  const home = { now: '2026-11-12T10:08:00', config: { time_zone: 'America/Chicago' } };
  // The default as device.mjs reads it (frontend_pin.py --default): the first fake's reply must name it exactly.
  const def = execFileSync(process.env.PYTHON || 'python3', [join(ROOT, 'tools', 'vitro-parity', 'frontend_pin.py'), '--default'], { encoding: 'utf8' }).trim();
  const first = await startFakeServer(ROOT, { release: def });
  try {
    assert.equal(first.release, def);
    assert.deepEqual([(await first.post('/vitro-parity/home', home)).release], [def]);
    const port = Number(new URL(first.origin).port);
    const other = def === '2026.11' ? '2026.12' : '2026.11';
    const second = await switchRelease(first, other, {
      start: (release) => startFakeServer(ROOT, { port, release }),
      setup: (f) => f.post('/vitro-parity/home', home),
    });
    try {
      assert.equal(second.origin, first.origin, 'the same origin: the emulator keeps its reverse port');
      assert.equal(first.child.exitCode !== null || first.child.signalCode !== null, true, 'the first fake is gone');
      const reply = await second.post('/vitro-parity/home', home);
      assert.equal(reply.release, other);
      assert.ok(reply.ha.startsWith(`${other}.`), `${reply.ha} is HA ${other}'s core`);
    } finally { await second.stop(); }
  } finally { await first.stop(); }
});

test("device.mjs draws in release order and switches the fake before it hands out a screen of another release", async () => {
  const { readFileSync } = await import('node:fs');
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(device, /const mine = byRelease\(sortByViewport\(shardOf\(all, si, sn\)\), releaseOf, DEFAULT_RELEASE\);/);
  const next = device.indexOf("u.pathname === '/next'");
  const switched = device.indexOf('ready = await fakes.ready(releaseOf(screen));', next);
  assert.ok(next > 0 && switched > next && switched < device.indexOf('harnessUrl:', next), 'between taking the screen and answering with its URLs');
  // Every release the shard draws is a pinned one, checked before the emulator is touched.
  assert.ok(device.indexOf('pinnedRelease(') > 0 && device.indexOf('pinnedRelease(') < device.indexOf('await prepare();'));
});

test("the frontend build HA's index names: what Vitro's strings must come from", () => {
  const index = '<script type="module" crossorigin src="/frontend_latest/core.c0ffee.js"></script>'
    + '<script type="module" crossorigin src="/frontend_latest/app.9f8e7d6c.js"></script>';
  assert.equal(frontendAppOf(index), '9f8e7d6c');
  assert.equal(frontendAppOf('<html></html>'), null);
});

test("device.mjs gives every screen, the default release's too, the build Vitro's strings must come from", async () => {
  // A reused emulator keeps the app's data (adb install -r): Vitro's first default-release screen can start with the
  // strings it cached from another release's build on this origin, a run before.
  const { readFileSync } = await import('node:fs');
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  const next = device.indexOf("u.pathname === '/next'");
  const app = device.indexOf('frontendApp: fakeApp', next);
  assert.ok(app > next && app < device.indexOf('harnessUrl:', next + 1) + 2000, 'in the /next answer');
  assert.match(device, /fakeApp = ready\.app;/);
  assert.match(device, /^\s*frontendApp: fakeApp,$/m, 'unconditionally');
  assert.doesNotMatch(device, /DEFAULT_RELEASE \? \{ frontendApp/);
});

test('a stub frontend (GW_PERF_FRONTEND) is refused before the emulator is touched: the fake would serve it under the release it names', async () => {
  const { mkdtempSync, writeFileSync, existsSync: exists, chmodSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  const { spawnSync } = await import('node:child_process');
  const dir = mkdtempSync(join(tmpdir(), 'gw-device-stub-'));
  const apk = join(dir, 'test.apk');
  writeFileSync(apk, '');
  const adb = join(dir, 'adb');
  const called = join(dir, 'adb-called');
  writeFileSync(adb, `#!/bin/sh\ntouch '${called}'\nexit 1\n`);
  chmodSync(adb, 0o755);
  const r = spawnSync(process.execPath, [fileURLToPath(new URL('../device.mjs', import.meta.url)), '--apk', apk, '--out', join(dir, 'out'), '--cases', 'ha2611-todo-list'], {
    env: { ...process.env, GW_PERF_FRONTEND: join(ROOT, 'tools', 'perf', 'test', 'stub_frontend'), ADB: adb, ANDROID_SERIAL: 'emulator-5590' },
    encoding: 'utf8', timeout: 60000,
  });
  assert.notEqual(r.status, 0);
  assert.match(r.stderr + r.stdout, /GW_PERF_FRONTEND/);
  assert.equal(exists(called), false, 'adb never ran');
});

// /next answers inside the client's read timeout whatever a switch costs (#2927 review): the switch runs on its own,
// the client is told to wait, and a fake's frontend build is never the one before.
function slowStart(ms, log = []) {
  return async (release) => {
    log.push(`start ${release}`);
    await new Promise((r) => setTimeout(r, ms));
    return { release, origin: 'http://127.0.0.1:4000', stop: async () => { log.push(`stop ${release}`); } };
  };
}

/** A fake's start that finishes only when the test says (`finish()`), so no test waits on a timer (#2927 review). */
function heldStart(log = []) {
  let open;
  const gate = new Promise((r) => { open = r; });
  const start = async (release) => {
    log.push(`start ${release}`);
    await gate;
    return { release, origin: 'http://127.0.0.1:4000', stop: async () => { log.push(`stop ${release}`); } };
  };
  return { start, finish: () => open() };
}

test('a slow switch: /next is told to wait at once, then gets the new fake', async () => {
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => {} };
  const held = heldStart();
  const fakes = new ReleaseFakes(first, { start: held.start, setup: async (f) => ({ release: f.release }), appOf: async (f) => `app-${f.release}`, app: 'app-2026.12' });
  assert.equal(await fakes.ready('2026.11'), null, 'wait, answered while the start is still held');
  assert.equal(await fakes.ready('2026.11'), null, 'still starting');
  held.finish();
  await fakes.idle();
  const ready = await fakes.ready('2026.11');
  assert.equal(ready.fake.release, '2026.11');
  assert.equal(ready.app, 'app-2026.11');
});

test('a switch that fails is said once, then the next screen starts again', async () => {
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => {} };
  const fakes = new ReleaseFakes(first, { start: async () => { throw new Error('no python'); }, setup: async () => ({}), appOf: async () => 'x', app: 'a' });
  assert.equal(await fakes.ready('2026.11'), null);
  await fakes.idle().catch(() => {});
  await assert.rejects(fakes.ready('2026.11'), /no python/);
  assert.equal(await fakes.ready('2026.11'), null, 'the next screen tries again');
});

test("a build that can't be read after a switch is never the one before", async () => {
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => {} };
  let reads = 0;
  const appOf = async (f) => { if (reads++ === 0) throw new Error('index 503'); return `app-${f.release}`; };
  const fakes = new ReleaseFakes(first, { start: slowStart(0), setup: async (f) => ({ release: f.release }), appOf, app: 'app-2026.12' });
  assert.equal(await fakes.ready('2026.11'), null);
  await fakes.idle();
  const first11 = await fakes.ready('2026.11');
  assert.notEqual(first11.app, 'app-2026.12');
  assert.equal(first11.app, 'unreadable', 'a build no strings name: the screen waits, then is not ready');
  assert.equal((await fakes.ready('2026.11')).app, 'app-2026.11', 'read again while unknown');
});

test('DeviceParityRun asks again when /next says wait, before it reads done', async () => {
  const { readFileSync } = await import('node:fs');
  const kt = readFileSync(new URL('../../../engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt', import.meta.url), 'utf8');
  const wait = kt.indexOf('batch.optBoolean("wait")');
  assert.ok(wait > 0 && wait < kt.indexOf('batch.optBoolean("done")'));
});

test('recovery waits for a pending switch and then talks to the fake that serves now, never a stopped one', async () => {
  const log = [];
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => { log.push('stop 2026.12'); } };
  const fakes = new ReleaseFakes(first, { start: slowStart(200, log), setup: async (f) => ({ release: f.release }), appOf: async () => 'x', app: 'a' });
  assert.equal(await fakes.ready('2026.11'), null);
  await fakes.idle();
  assert.equal(fakes.fake.release, '2026.11', 'the live fake once the switch is done');
  assert.deepEqual(log, ['stop 2026.12', 'start 2026.11']);
  await fakes.idle();
});

function failingFor(bad, log = []) {
  return async (release) => {
    log.push(`start ${release}`);
    if (release === bad) throw new Error(`HA ${release} didn't start`);
    return { release, origin: 'http://127.0.0.1:4000', stop: async () => { log.push(`stop ${release}`); } };
  };
}

test("after a failed switch no screen gets the fake it stopped, its own release's included", async () => {
  const log = [];
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => { log.push('stop 2026.12 (first)'); } };
  const fakes = new ReleaseFakes(first, { start: failingFor('2026.11', log), setup: async (f) => ({ release: f.release }), appOf: async (f) => `app-${f.release}`, app: 'app-2026.12' });
  assert.equal(await fakes.ready('2026.11'), null);
  await fakes.idle().catch(() => {});
  await assert.rejects(fakes.ready('2026.11'), /didn't start/);
  // A redraw of a 2026.12 screen: the first fake was stopped by the failed switch, so a fresh one starts.
  assert.equal(await fakes.ready('2026.12'), null, 'starting again, not the stopped fake');
  await fakes.idle();
  const ready = await fakes.ready('2026.12');
  assert.notEqual(ready.fake, first);
  assert.equal(ready.fake.release, '2026.12');
  assert.equal(log.filter((l) => l.startsWith('stop 2026.12 (first)')).length, 1, 'the stopped fake is never stopped again');
});

test('recovery after a failed switch says no fake serves, and never posts to the stopped one', async () => {
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => {} };
  const fakes = new ReleaseFakes(first, { start: failingFor('2026.11'), setup: async (f) => ({ release: f.release }), appOf: async () => 'x', app: 'a' });
  assert.equal(await fakes.ready('2026.11'), null);
  await assert.rejects(fakes.idle(), /no fake HA serves/);
});

test("an index that can't be read when the run starts is the first screen's unreadable build, not the run's end (#2927 review)", async () => {
  // As after a switch: the screen gets a build no strings name (it waits, then is not ready), and the next reads again.
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => {} };
  let reads = 0;
  const appOf = async (f) => { if (reads++ === 0) throw new Error('index 503'); return `app-${f.release}`; };
  const fakes = new ReleaseFakes(first, { start: heldStart().start, setup: async (f) => ({ release: f.release }), appOf, app: null });
  assert.equal((await fakes.ready('2026.12')).app, 'unreadable');
  assert.equal((await fakes.ready('2026.12')).app, 'app-2026.12');
  const { readFileSync } = await import('node:fs');
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.doesNotMatch(device, /await appOf\(fake\)/, 'device.mjs never reads the first build outside a screen');
  assert.match(device, /appOf, app: null,/, 'the first screen reads it through ReleaseFakes');
});

test('a screen waiting for its release is still drawn, or failed, when the app ends first (#2927 review)', async () => {
  const { readFileSync } = await import('node:fs');
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(device, /while \(queue\.length \|\| current \|\| waiting\) \{/, 'the run goes on while one waits');
  assert.match(device, /for \(const b of \[current, waiting, \.\.\.queue\]\.filter\(Boolean\)\)/, 'a lost emulator fails it too');
});

test("teardown joins a switch under way and stops the fake it started, never only the one before (#2927 review)", async () => {
  const log = [];
  const first = { release: '2026.12', origin: 'http://127.0.0.1:4000', stop: async () => { log.push('stop 2026.12'); } };
  const held = heldStart(log);
  const fakes = new ReleaseFakes(first, { start: held.start, setup: async (f) => ({ release: f.release }), appOf: async () => 'x', app: 'a' });
  assert.equal(await fakes.ready('2026.11'), null);
  const stopping = fakes.stop();
  assert.deepEqual(log, ['stop 2026.12', 'start 2026.11'], 'the new fake is still starting');
  held.finish();
  await stopping;
  assert.deepEqual(log, ['stop 2026.12', 'start 2026.11', 'stop 2026.11'], 'joined, then stopped');
  const { readFileSync } = await import('node:fs');
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  assert.match(device, /fakes \? fakes\.stop\(\) : fake\.stop\(\)/, "device.mjs's teardown stops whatever ReleaseFakes owns");
});

test('every e2e test that starts a fake HA launches Chromium inside try so a missing browser still stops the fake', async () => {
  const { readdirSync, readFileSync } = await import('node:fs');
  const dir = fileURLToPath(new URL('.', import.meta.url));
  for (const name of readdirSync(dir).filter((f) => f.endsWith('.e2e.test.mjs')).sort()) {
    const src = readFileSync(join(dir, name), 'utf8');
    let at = 0;
    while ((at = src.indexOf('startFake(', at)) !== -1) {
      const after = src.slice(at);
      const tryAt = after.indexOf('try {');
      const launchAt = after.search(/\blaunch(?:ForCapture)?\(/);
      assert.ok(tryAt !== -1, `${name}: startFake has no try/finally`);
      if (launchAt !== -1) {
        assert.ok(launchAt > tryAt, `${name}: browser launch sits outside try after startFake, leaving fakeha running if Chromium is missing`);
      }
      at += 'startFake('.length;
    }
  }
});

test('page-subscriptions.e2e exits at once without Chrome instead of leaving fakeha running', { timeout: 30000 }, async () => {
  const { spawnSync } = await import('node:child_process');
  const script = fileURLToPath(new URL('./page-subscriptions.e2e.test.mjs', import.meta.url));
  const env = { ...process.env, CHROME: '/nonexistent-chrome-for-test', GW_PERF_FRONTEND: join(ROOT, 'tools', 'perf', 'test', 'stub_frontend') };
  delete env.NODE_TEST_CONTEXT;
  const r = spawnSync(process.execPath, ['--test', script], {
    env, encoding: 'utf8', timeout: 25000,
  });
  const out = `${r.stdout}\n${r.stderr}`;
  assert.equal(r.signal, null, `hung until killed:\n${out}`);
  assert.equal(r.error, undefined, String(r.error));
  assert.notEqual(r.status, 0, `expected browser launch failure:\n${out}`);
  assert.match(out, /\/nonexistent-chrome-for-test/, `child did not reach Chromium launch:\n${out}`);
  assert.match(out, /Failed to launch|browserType\.launch/i, `child did not fail at Chromium launch:\n${out}`);
});
