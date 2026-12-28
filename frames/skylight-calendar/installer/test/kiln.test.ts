import { GENERIC, LEGACY, Refused, currentHome } from '@glassworks/generic-android-installer';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { describe, expect, it } from 'vitest';
import { kilnFrame as frame } from '../src/kiln';
import { Calendar } from '../src/sim';

const apk = fakeGenericApk();
const readOnly = /^(getprop |dumpsys package |am get-current-user$|cmd package query-activities |pm list packages )/;
const writes = (p: Calendar) => p.cmds.filter((cmd) => !readOnly.test(cmd));

describe('Skylight Calendar 15', () => {
  it('uses USB to suggest instructions only and never claims a hardware test', () => {
    expect(frame.identifyUsb({ vendorId: 0x2207, productName: 'D156' })).toMatchObject({
      model: { frame: frame.id }, tested: false, pick: false,
    });
    for (const usb of [
      { vendorId: 0x2207 }, { vendorId: 0x2207, productName: 'D156 Max' },
      { vendorId: 0x2207, productName: 'Android' }, { vendorId: 0x1234, productName: 'D156' },
    ]) {
      expect(frame.identifyUsb(usb).pick).toBe(true);
      expect(frame.identifyUsb(usb).model).toBeUndefined();
    }
    expect(frame.identifyPicked('skylight').steps.unlock.tap).toBe('Build number');
    expect(frame.onDevice).toBeUndefined();
    expect(frame.apps).toEqual([GENERIC]);
  });

  it('checks stock Home before install and Undo, even on firmware with no separate watchdog', async () => {
    const p = new Calendar({ sdk: 31 });
    p.fingerprint = 'rockchip/D156/D156:12/AndroidS/skylightOS-D156-user-release-keys-20250311.212629:user/release-keys';
    const plan = await frame.plan(p, apk);
    expect(plan.identified.model?.frame).toBe(frame.id);
    expect(plan.abi).toBe('arm64-v8a');
    expect(writes(p)).toEqual([]);
    p.cmds.length = 0;
    const first = await frame.install(p, { apk, handoff: false });
    expect(first.plan.identified.model?.frame).toBe(frame.id);
    expect(first.home.state).toBe('set');
    expect(await currentHome(p, 31)).toBe(GENERIC.home);
    const homeCheck = p.cmds.indexOf('cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME -c android.intent.category.DEFAULT -p com.skylight');
    expect(homeCheck).toBeGreaterThanOrEqual(0);
    expect(homeCheck).toBeLessThan(p.cmds.findIndex((s) => s.startsWith('push ')));
    expect((await frame.install(p, { apk, handoff: false })).plan.installed).toBeDefined();
    expect((await frame.undo(p, {})).removed).toEqual([GENERIC]);
    expect(await currentHome(p, 31)).toBe(p.stockHome);
    expect((await frame.undo(p, {})).removed).toEqual([]);
    expect(p.cmds.filter((cmd) => /skylight/i.test(cmd)).every((cmd) => readOnly.test(cmd))).toBe(true);
    expect(p.cmds.filter((cmd) => cmd.startsWith('pm uninstall'))).toEqual([`pm uninstall ${GENERIC.package}`]);
    expect(p.cmds.filter((cmd) => /disable|reboot|\bsu\b|\broot\b|settings (put|delete)|\.legacy/.test(cmd))).toEqual([]);
  });

  it('does not report Home as set if Android refused it and the user did not pick it', async () => {
    const p = new Calendar({ refuseSetHome: true });
    const installed = await frame.install(p, { apk, homeTimeoutMs: 0, handoff: false });
    expect(installed.home).toMatchObject({ how: 'chooser', state: 'unconfirmed' });
    expect(writes(p).filter((cmd) => cmd.includes('skylight'))).toEqual([]);
    expect((await frame.undo(p, {})).removed).toEqual([GENERIC]);
  });

  it('reads Home back after a manual selection', async () => {
    const p = new Calendar({ refuseSetHome: true, picksAfter: 2 });
    const installed = await frame.install(p, { apk, sleep: async () => {}, handoff: false });
    expect(installed.home).toMatchObject({ how: 'chooser', state: 'set' });
  });

  it.each([
    ['different board', { hardware: 'other' }],
    ['hardware probe failed', { hardwareFails: true }],
    ['older Android version', { sdk: 30 }],
    ['newer Android version', { sdk: 33 }],
    ['32-bit Android', { abilist: 'armeabi-v7a' }],
    ['no ABI', { abilist: '' }],
    ['different user', { secondUser: 'none' }],
    ['unknown user', { noCurrentUser: true }],
  ] as const)('refuses %s without changing anything, even with Glassworks installed', async (_, options) => {
    await expectRefused(new Calendar({ ...options, installed: 600 }));
  });

  it.each([
    'rockchip/rk3562_15_inch/rk3562_15_inch:12/AndroidS/other:user/release-keys',
    'rockchip/D156/D156Max:12/AndroidS/other:user/release-keys',
    'rockchip/D156/D156:14/AndroidU/other:user/release-keys',
    '',
  ])('rejects a different or missing fingerprint even when the model says D156 (%s)', async (fingerprint) => {
    const p = new Calendar({ installed: 600 });
    p.fingerprint = fingerprint;
    await expectRefused(p);
  });

  it.each(['', 'No activities found', 'com.skylight.other/.Home', 'com.skylight/.Home;invalid'])(
    'refuses an unavailable or unrelated stock launcher (%s)', async (stockHome) => {
      const p = new Calendar({ installed: 600 });
      p.stockHome = stockHome;
      await expectRefused(p);
    },
  );

  it('rechecks the way back after planning, including a previously disabled watchdog', async () => {
    const p = new Calendar({ installed: 600 });
    await frame.plan(p, apk);
    p.disabled = 'package:skylight.watchdog\n';
    await expectRefused(p);
  });

  it.each([
    'getprop ro.hardware', 'getprop ro.build.fingerprint', 'getprop ro.build.version.sdk',
    'getprop ro.product.cpu.abilist', 'am get-current-user', 'cmd package query-activities', 'pm list packages',
  ])('refuses a failed %s read even with valid-looking output', async (command) => {
    class BrokenRead extends Calendar {
      override async run(cmd: string) {
        const r = await super.run(cmd);
        return cmd.startsWith(command) ? { ...r, code: 1 } : r;
      }
    }
    await expectRefused(new BrokenRead({ installed: 600 }));
  });

  it.each([
    { abis: ['armeabi-v7a'] }, { abis: [] }, { package: LEGACY.package }, { package: 'com.example.other' },
  ])('refuses the wrong local APK (%j) before copying anything', async (options) => {
    const p = new Calendar();
    const wrong = fakeGenericApk(options);
    await expect(frame.plan(p, wrong)).rejects.toBeInstanceOf(Refused);
    await expect(frame.install(p, { apk: wrong })).rejects.toBeInstanceOf(Refused);
    expect(writes(p)).toEqual([]);
  });
});

async function expectRefused(p: Calendar) {
  await expect(frame.plan(p, apk)).rejects.toBeInstanceOf(Refused);
  await expect(frame.install(p, { apk })).rejects.toBeInstanceOf(Refused);
  await expect(frame.undo(p, {})).rejects.toBeInstanceOf(Refused);
  expect(writes(p)).toEqual([]);
  expect(p.installed).toBe(600);
}
