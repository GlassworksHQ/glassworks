// The device parity run's emulator setup (lib/emulator.mjs) on a fake emulator: adbd back to root after a reboot,
// the app heap when the emulator sets none, and a display that isn't the canvas.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { activeSizeOf, DEFAULT_HEAP_MB, displayWarning, heapOf, physicalSizeOf, prepareEmulator, ShardHeap, switchViewportSize } from '../lib/emulator.mjs';

/**
 * A fake emulator: adbd starts as the shell user (2000) and becomes root on `adb root`; [rebootOnWait] lists which
 * waitOrReboot calls (1 = the first) end in the fallback reboot, which starts adbd as the shell user again.
 */
function fakeEmulator({ props = { 'dalvik.vm.heapsize': '512m', 'dalvik.vm.heapgrowthlimit': '192m' }, rebootOnWait = [], root = true, physical = '720x1600' } = {}) {
  const calls = [];
  const logs = [];
  const warns = [];
  let uid = 2000;
  let waits = 0;
  const env = {
    adb: async (...a) => {
      calls.push(`adb ${a.join(' ')}`);
      if (a[0] === 'root' && root) uid = 0;
      return '';
    },
    shell: async (cmd) => {
      calls.push(`shell ${cmd}`);
      if (cmd === 'id -u') return `${uid}\n`;
      if (cmd === 'wm size') return `Physical size: ${physical}\nOverride size: 720x1600\n`;
      if (cmd === 'getprop') return Object.entries(props).map(([k, v]) => `[${k}]: [${v}]`).join('\n');
      const m = cmd.match(/^getprop (\S+)$/);
      if (m) return `${props[m[1]] ?? ''}\n`;
      return '';
    },
    waitOrReboot: async () => {
      waits++;
      calls.push('waitOrReboot');
      const rebooted = rebootOnWait.includes(waits);
      if (rebooted) uid = 2000;
      return rebooted;
    },
    withTimeout: (p) => p,
    waitForDevice: async () => {},
    sleep: async () => {},
    log: (m) => logs.push(m),
    warn: (m) => warns.push(m),
    fail: (m) => { throw new Error(m); },
    tz: 'Europe/Madrid', sizePx: '720x1600', dpi: 320,
  };
  return { env, calls, logs, warns, uid: () => uid };
}

test("a fallback reboot during the framework restart puts adbd back as root before anything else runs", async () => {
  const emu = fakeEmulator({ rebootOnWait: [2] });
  const state = new ShardHeap();
  await prepareEmulator(emu.env, state);
  assert.equal(state.framework, 'restarted');
  assert.equal(emu.uid(), 0);
  // adb root after each wait: the first boot's and the framework restart's.
  const afterRestart = emu.calls.slice(emu.calls.lastIndexOf('waitOrReboot'));
  assert.ok(afterRestart.includes('adb root'), afterRestart.join('\n'));
  assert.ok(afterRestart.indexOf('adb root') < afterRestart.indexOf('shell setprop persist.sys.timezone Europe/Madrid'));
  assert.ok(afterRestart.indexOf('adb root') < afterRestart.indexOf('adb wait-for-device'));
});

test('a 16 MB runtime with a 576 MB memory class gets one restart before any batch, then the shard fails', async () => {
  const emu = fakeEmulator({ props: { 'dalvik.vm.heapsize': '576m' } });
  const heap = new ShardHeap();
  const restart = () => prepareEmulator(emu.env, heap);
  await restart();
  assert.match(heap.check('16'), /16 MB.*256 MB/);
  assert.equal(await heap.recover(restart), true);
  assert.match(heap.check('16'), /16 MB/);
  await assert.rejects(heap.recover(restart), /16 MB.*256 MB.*restart/);
  assert.equal(emu.calls.filter((c) => c === 'shell stop').length, 2);
});

test('the heap retry restarts the framework even when the AVD has no heap property', async () => {
  const emu = fakeEmulator({ props: {} });
  const heap = new ShardHeap();
  heap.check('16');
  await heap.recover(() => prepareEmulator(emu.env, heap));
  assert.equal(emu.calls.filter((c) => c === 'shell start').length, 1);
});

test('the actual heap is checked at each app start, including the retry and later launches', async () => {
  const heap = new ShardHeap();
  assert.match(heap.check('255'), /255 MB/);
  assert.equal(await heap.recover(async () => {}), true);
  assert.equal(heap.check('256'), null);
  assert.equal(await heap.recover(assert.fail), false);
  assert.equal(heap.check('576'), null);
  assert.match(heap.check('16'), /16 MB/);
  await assert.rejects(heap.recover(assert.fail), /16 MB/);
});

test('an old APK or an invalid runtime heap cannot draw a shard', async () => {
  for (const value of [null, '', '576m', 'NaN', 'Infinity']) {
    const heap = new ShardHeap();
    assert.match(heap.check(value), /Runtime.maxMemory.*APK/);
    await assert.rejects(heap.recover(assert.fail), /APK\.$/);
  }
});

test('GET /plan rejects a low heap and relaunches before a screen can be split', async () => {
  const heap = new ShardHeap();
  const events = [];
  const plan = { dashboard: 'vitro-harness' };
  const launch = async () => {
    const mb = events.length ? 576 : 16;
    const response = heap.plan(new URL(`http://localhost/plan?other=999&heapMb=${mb}`), plan);
    events.push(response.status);
    if (mb === 16) assert.match(response.body, /16 MB/);
    return response.body;
  };
  const result = await heap.run(launch, async () => events.push('restart'));
  assert.deepEqual(events, [409, 'restart', 200]);
  assert.equal(result, plan);
});

test('a usable runtime heap below 512 MB warns without blocking the plan', () => {
  for (const mb of [256, 511, 512, 576]) {
    const warns = [];
    const heap = new ShardHeap();
    assert.equal(heap.plan(new URL(`http://localhost/plan?heapMb=${mb}`), {}, (m) => warns.push(m)).status, 200);
    assert.equal(warns.length, mb < 512 ? 1 : 0);
    if (warns.length) assert.match(warns[0], new RegExp(`${mb} MB.*512 MB`));
  }
});

test('a fresh emulator boot gives the shard one more heap retry, including during recovery', async () => {
  for (const reboot of [1, 2]) {
    const emu = fakeEmulator({ rebootOnWait: [reboot] });
    const heap = new ShardHeap();
    heap.check('16');
    await heap.recover(() => prepareEmulator(emu.env, heap));
    heap.check('16');
    assert.equal(await heap.recover(async () => {}), true);
    heap.check('16');
    await assert.rejects(heap.recover(assert.fail), /no further framework restart/);
  }
});

test('framework commands have a deadline and retry an adb drop only once', async () => {
  for (const cmd of ['stop', 'start']) {
    for (const drops of [1, 2]) {
      const emu = fakeEmulator();
      const shell = emu.env.shell;
      let attempts = 0;
      const commands = new Map();
      const bounded = [];
      emu.env.shell = (c) => {
        const p = c === cmd && ++attempts <= drops ? Promise.reject(new Error('adb: device offline')) : shell(c);
        commands.set(p, c);
        return p;
      };
      emu.env.withTimeout = (p, ms) => {
        if (ms > 0 && ms <= 30000) bounded.push(commands.get(p));
        return p;
      };
      const setup = prepareEmulator(emu.env, new ShardHeap());
      if (drops === 1) await setup;
      else await assert.rejects(setup, /device offline/);
      assert.equal(attempts, 2);
      assert.equal(bounded.filter((c) => c === cmd).length, 2);
      assert.ok(emu.calls.includes('adb reconnect offline'));
    }
  }
});

test('a failed framework command cannot be reported as a successful restart', async () => {
  for (const cmd of ['setprop dalvik.vm.heapgrowthlimit 512m', 'setprop sys.boot_completed 0', 'stop', 'start']) {
    const emu = fakeEmulator();
    const shell = emu.env.shell;
    emu.env.shell = async (c) => {
      if (c === cmd) throw new Error(`failed: ${cmd}`);
      return shell(c);
    };
    const state = { framework: 'as booted' };
    await assert.rejects(prepareEmulator(emu.env, state), { message: `failed: ${cmd}` });
    assert.equal(state.framework, 'as booted');
  }
});

test("an image whose adbd can't be root fails: it can't set the clock", async () => {
  const emu = fakeEmulator({ root: false });
  await assert.rejects(prepareEmulator(emu.env, { framework: 'as booted' }), /could not restart as root/);
});

test('the framework restarts once: a later prepare (after a system restart) skips it', async () => {
  const emu = fakeEmulator();
  const state = { framework: 'restarted' };
  await prepareEmulator(emu.env, state);
  assert.equal(emu.calls.filter((c) => c === 'shell stop').length, 0);
  assert.equal(emu.calls.filter((c) => c === 'waitOrReboot').length, 1);
});

test("the app heap: the growth limit first, then the heap size, else Android's default and a warning", async () => {
  assert.deepEqual(heapOf('192m\n', '512m'), { heap: '192m', mb: 192, assumed: false });
  assert.deepEqual(heapOf('', '1g'), { heap: '1g', mb: 1024, assumed: false });
  assert.deepEqual(heapOf('\n', ''), { heap: `${DEFAULT_HEAP_MB}m`, mb: DEFAULT_HEAP_MB, assumed: true });
  assert.equal(heapOf(undefined, 'big').assumed, true);

  const none = fakeEmulator({ props: {} });
  await prepareEmulator(none.env, { framework: 'as booted' });
  assert.equal(none.warns.length, 1, none.warns.join('\n'));
  assert.match(none.warns[0], /not set .*default, 16m.*run out of memory/);

  const big = fakeEmulator();
  await prepareEmulator(big.env, { framework: 'as booted' });
  assert.deepEqual(big.warns, []);
});

test("Android's full-screen notice is confirmed before the screen is set up, so no screen shows it", async () => {
  const emu = fakeEmulator();
  await prepareEmulator(emu.env, { framework: 'as booted' });
  const confirm = emu.calls.indexOf('shell settings put secure immersive_mode_confirmations confirmed');
  assert.ok(confirm >= 0, emu.calls.join('\n'));
  // After the framework restart (a restart reads the setting again) and before the screen's size and wake.
  assert.ok(confirm > emu.calls.lastIndexOf('shell start'));
  assert.ok(confirm < emu.calls.indexOf('shell input keyevent KEYCODE_WAKEUP'));
});

test("Android's error dialogs are hidden after the framework restart and before the wm commands that make it read the setting again", async () => {
  const emu = fakeEmulator();
  await prepareEmulator(emu.env, { framework: 'as booted' });
  const hide = emu.calls.indexOf('shell settings put global hide_error_dialogs 1');
  assert.ok(hide >= 0, emu.calls.join('\n'));
  // A "System UI isn't responding" box over a screen blacks every capture of it (run 46908809976, shard 2): the setting
  // is read when the configuration changes, which `wm size` and `wm density` do, so it comes first.
  assert.ok(hide > emu.calls.lastIndexOf('shell start'));
  assert.ok(hide < emu.calls.findIndex((c) => c.startsWith('shell wm size')));
  assert.ok(hide < emu.calls.findIndex((c) => c.startsWith('shell wm density')));
});

test("`wm size`'s physical size, whether or not an override follows it", () => {
  assert.equal(physicalSizeOf('Physical size: 1440x3600\nOverride size: 1620x8100\n'), '1440x3600');
  assert.equal(physicalSizeOf('Physical size: 1620x8100\r\n'), '1620x8100');
  assert.equal(physicalSizeOf(''), null);
  assert.equal(physicalSizeOf(undefined), null);
});

test("a display that isn't the canvas warns, naming CI's -skin; the canvas's own display doesn't", async () => {
  assert.equal(displayWarning('1620x8100', '1620x8100'), null);
  assert.equal(displayWarning(null, '1620x8100'), null);
  assert.match(displayWarning('1440x3600', '1620x8100'), /display is 1440x3600, not the canvas's 1620x8100.*halves.*-skin 1620x8100/);

  // The S1's AVD (1440x3600) under the run's 1620x8100 canvas captured 1620x7200 screens on this Mac (2026-12-02).
  const s1 = fakeEmulator({ physical: '1440x3600' });
  await prepareEmulator({ ...s1.env, sizePx: '1620x8100' }, { framework: 'as booted' });
  assert.equal(s1.warns.length, 1, s1.warns.join('\n'));
  assert.match(s1.warns[0], /-skin 1620x8100/);
  // Read after the run sets its size, so the override can't hide the display behind it.
  assert.ok(s1.calls.lastIndexOf('shell wm size') > s1.calls.indexOf('shell wm size 1620x8100'));

  const ci = fakeEmulator({ physical: '720x1600' });
  await prepareEmulator(ci.env, { framework: 'as booted' });
  assert.deepEqual(ci.warns, []);
});

test('switchViewportSize only advances currentSizePx once wm size confirms the override (#2122)', async () => {
  assert.equal(activeSizeOf('Physical size: 1620x8100\nOverride size: 1080x1920\n'), '1080x1920');
  assert.equal(activeSizeOf('Physical size: 1620x8100\n'), '1620x8100');

  // Dropped wm size: command runs, readback stays 1620x8100 -> ok: false and currentSizePx stays 1620x8100 so later batches retry.
  let override = null;
  const cmds = [];
  const dropped = await switchViewportSize({
    shell: async (cmd) => {
      cmds.push(cmd);
      return override ? `Physical size: 1620x8100\nOverride size: ${override}\n` : 'Physical size: 1620x8100\n';
    },
    currentSizePx: '1620x8100',
    wantSizePx: '1080x1920',
    sleep: async () => {},
    retries: 2,
  });
  assert.equal(dropped.ok, false);
  assert.equal(dropped.sizePx, '1620x8100', 'must not advance currentSizePx when wm size did not take effect');
  assert.equal(dropped.actual, '1620x8100');
  assert.equal(cmds.filter((c) => c === 'wm size 1080x1920').length, 2);

  // Next batch retries from currentSizePx = 1620x8100 and succeeds once override sticks.
  let calls = 0;
  const recovered = await switchViewportSize({
    shell: async (cmd) => {
      if (cmd.startsWith('wm size ')) {
        calls++;
        override = cmd.slice('wm size '.length);
        return '';
      }
      return `Physical size: 1620x8100\nOverride size: ${override}\n`;
    },
    currentSizePx: dropped.sizePx,
    wantSizePx: '1080x1920',
    sleep: async () => {},
  });
  assert.equal(recovered.ok, true);
  assert.equal(recovered.sizePx, '1080x1920');
  assert.equal(recovered.switched, true);
  assert.equal(calls, 1);
});
