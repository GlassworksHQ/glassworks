// The device parity run's emulator setup (lib/emulator.mjs) on a fake emulator: adbd back to root after a reboot,
// the app heap when the emulator sets none, and a display that isn't the canvas.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { DEFAULT_HEAP_MB, displayWarning, heapOf, physicalSizeOf, prepareEmulator } from '../lib/emulator.mjs';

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
      if (rebootOnWait.includes(waits)) uid = 2000;
    },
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
  const state = { framework: 'as booted' };
  await prepareEmulator(emu.env, state);
  assert.equal(state.framework, 'restarted');
  assert.equal(emu.uid(), 0);
  // adb root after each wait: the first boot's and the framework restart's.
  const afterRestart = emu.calls.slice(emu.calls.lastIndexOf('waitOrReboot'));
  assert.ok(afterRestart.includes('adb root'), afterRestart.join('\n'));
  assert.ok(afterRestart.indexOf('adb root') < afterRestart.indexOf('shell setprop persist.sys.timezone Europe/Madrid'));
  assert.ok(afterRestart.indexOf('adb root') < afterRestart.indexOf('adb wait-for-device'));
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
