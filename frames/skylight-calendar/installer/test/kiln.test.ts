import { GENERIC, LEGACY, Refused, currentHome } from '@glassworks/generic-android-installer';
import { fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { describe, expect, it } from 'vitest';
import { STOCK_HOME_QUERY } from '../src/index';
import { kilnFrame as frame } from '../src/kiln';
import { Calendar } from '../src/sim';

const apk = fakeGenericApk();
const readOnly = /^(getprop |dumpsys package |am get-current-user$|cmd package query-activities |pm list packages |settings get )/;
const writes = (p: Calendar) => p.cmds.filter((cmd) => !readOnly.test(cmd));

describe('Skylight Calendar & Photo Frame 15 (D156)', () => {
  it('uses USB to suggest instructions only and never claims a hardware test or assumes SKU proves the board', () => {
    expect(frame.identifyUsb({ vendorId: 0x2207, productName: 'D156' })).toMatchObject({
      model: { frame: frame.id }, tested: false, pick: false,
    });
    expect(frame.identifyUsb({ vendorId: 0x2207, productName: 'rockchip D156' })).toMatchObject({
      model: { frame: frame.id }, tested: false, pick: false,
    });
    for (const usb of [
      { vendorId: 0x2207 }, { vendorId: 0x2207, productName: 'D156 Max' },
      { vendorId: 0x2207, productName: '150-FRM' }, { vendorId: 0x2207, productName: '150-CAL' },
      { vendorId: 0x2207, productName: 'AY7222A' }, { vendorId: 0x2207, productName: 'Android' },
      { vendorId: 0x1234, productName: 'D156' },
    ]) {
      const id = frame.identifyUsb(usb);
      expect(id.pick).toBe(true);
      expect(id.model).toBeUndefined();
      expect(id.why).toMatch(/Retail SKU alone/);
    }
    expect(frame.identifyPicked('skylight').steps.unlock.tap).toBe('Build number');
    expect(frame.onDevice).toBeUndefined();
    expect(frame.apps).toEqual([GENERIC]);
  });

  it.each([
    ['March 2025 150-CAL production build (SDK 31)', 31, 'rockchip/D156/D156:12/AndroidS/skylightOS-D156-user-release-keys-20250311.212629:user/release-keys'],
    ['D156.V1.3 photo frame build (SDK 32)', 32, 'rockchip/D156/D156:12/AndroidS/D156.V1.3:userdebug/release-keys'],
  ])('checks stock Home before install and Undo on %s, even without a separate watchdog', async (_, sdk, fingerprint) => {
    const p = new Calendar({ sdk });
    p.fingerprint = fingerprint;
    const plan = await frame.plan(p, apk);
    expect(plan.identified.model?.frame).toBe(frame.id);
    expect(plan.abi).toBe('arm64-v8a');
    expect(writes(p)).toEqual([]);
    p.cmds.length = 0;
    const first = await frame.install(p, { apk, handoff: false });
    expect(first.plan.identified.model?.frame).toBe(frame.id);
    expect(first.home.state).toBe('set');
    expect(await currentHome(p, sdk)).toBe(GENERIC.home);
    const homeCheck = p.cmds.indexOf(STOCK_HOME_QUERY);
    expect(homeCheck).toBeGreaterThanOrEqual(0);
    expect(homeCheck).toBeLessThan(p.cmds.findIndex((s) => s.startsWith('push ')));
    expect((await frame.install(p, { apk, handoff: false })).plan.installed).toBeDefined();
    expect((await frame.undo(p, {})).removed).toEqual([GENERIC]);
    expect(await currentHome(p, sdk)).toBe(p.stockHome);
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
    ['different board hardware', { hardware: 'other' }],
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

  it.each(['rk3562', 'rk3576', ''])(
    'rejects a non-rk356x board platform (%s) even if hardware and fingerprint say D156', async (platform) => {
      const p = new Calendar({ installed: 600 });
      p.platform = platform;
      await expectRefused(p);
    },
  );

  it.each([
    'rockchip/rk3562_15_inch/rk3562_15_inch:12/AndroidS/skylightOS-rk3562_15_inch-user-release-keys-eng.root.20241123.052709:user/release-keys',
    'rockchip/AY7222A/AY7222A:12/AndroidS/other:user/release-keys',
    'rockchip/D156/D156Max:12/AndroidS/other:user/release-keys',
    'rockchip/D156/D156:14/AndroidU/other:user/release-keys',
    '',
  ])('rejects a different or missing fingerprint even when the model says D156 (%s)', async (fingerprint) => {
    const p = new Calendar({ installed: 600 });
    p.fingerprint = fingerprint;
    await expectRefused(p);
  });

  it.each(['', 'No activities found', 'com.skylight.other/.Home', 'com.skylight.frame/.MainActivity', 'com.skylight/.Home;invalid'])(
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
    'getprop ro.hardware', 'getprop ro.board.platform', 'getprop ro.build.fingerprint', 'getprop ro.build.version.sdk',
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
