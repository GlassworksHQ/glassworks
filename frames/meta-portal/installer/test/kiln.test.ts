// Meta Portal tabletop family installer tests: strict model guard (zero writes on refusal),
// Settings check + single-save Home protection across reinstalls, no chooser/camera/-g/pm disable,
// verified Undo order and failure surfacing, and /android redirect.
import { describe, expect, it, vi } from 'vitest';
import { READ_MS, ReadTimeout } from '@glassworks/app-adb';
import { GENERIC, OwnFrameRefused, currentHome, planInstall } from '@glassworks/generic-android-installer';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { Refused } from '@glassworks/kiln-core';
import {
  PREV_HOME_KEY,
  RESOLVER_ACTIVITY,
  identifyMetaPortal,
  installMetaPortal,
  planMetaPortal,
  undoMetaPortal,
} from '../src/index';
import { kilnFrame } from '../src/kiln';
import { STOCK_PORTAL_HOME, SimMetaPortal, type SimMetaPortalOptions, kilnSim } from '../src/sim';

const noSleep = async () => {};
const ASK_HOME = 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME';
const APP_PATH = `pm path ${GENERIC.package}`;

/** One bad answer on an otherwise working connection, including the read after a write. */
function interrupt(dev: SimMetaPortal, command: string, occurrence = 1, code = -1, out = '') {
  const run = dev.run.bind(dev);
  dev.run = async (cmd) => {
    if (cmd === command && --occurrence === 0) {
      dev.cmds.push(cmd);
      return { code, out };
    }
    return run(cmd);
  };
}
const WRITES = /^(push |pm (install|uninstall|grant|disable)|appops set|dpm |am (start|force-stop)|cmd package set-home-activity|settings (put|delete))/;

const portalApk = () => fakeGenericApk({
  app: GENERIC,
  abis: ['arm64-v8a'],
  perms: [
    'android.permission.RECORD_AUDIO',
    'android.permission.CAMERA',
    'android.permission.SYSTEM_ALERT_WINDOW',
    'android.permission.WRITE_SECURE_SETTINGS',
    'android.permission.READ_LOGS',
    'android.permission.INTERNET',
  ],
});

it.each([
  ['plan', /^getprop ro\.product\.device$/, (dev: SimMetaPortal) => planMetaPortal(dev, portalApk())],
  ['install', /^settings get secure glassworks_prev_home$/, (dev: SimMetaPortal) => installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })],
  ['undo', /^pm path /, (dev: SimMetaPortal) => undoMetaPortal(dev, { sleep: noSleep })],
] as const)('times out a stalled %s read before writing, even without a USB session', async (_, hold, run) => {
  const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] }, hold);
  vi.useFakeTimers();
  try {
    const stopped = expect(run(dev)).rejects.toBeInstanceOf(ReadTimeout);
    await vi.advanceTimersByTimeAsync(READ_MS);
    await stopped;
    expect(dev.cmds.filter(c => WRITES.test(c))).toEqual([]);
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
  } finally {
    vi.useRealTimers();
  }
});

describe('model guard (zero writes on refusal)', () => {
  it.each([
    ['Portal TV (ripley, HDMI box)', { productDevice: 'ripley', model: 'Portal TV', sdk: 29, release: '10' }, /Portal TV/],
    ['wrong API on 2nd gen omni (API 28)', { productDevice: 'omni', model: 'Portal', sdk: 28, release: '9' }, /API 29/],
    ['wrong API on 2nd gen omni (API 30)', { productDevice: 'omni', model: 'Portal', sdk: 30, release: '11' }, /API 29/],
    ['wrong API on 1st gen aloha (API 27)', { productDevice: 'aloha', model: 'Portal', sdk: 27, release: '8.1' }, /API 28/],
    ['wrong ABI (32-bit only)', { productDevice: 'omni', model: 'Portal', sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi' }, /arm64-v8a/],
    ['another Android tablet', { productDevice: 'tangorpro', model: 'Pixel Tablet', sdk: 29, release: '10' }, /not a supported Meta Portal/],
    ['omni device with non-Portal model', { productDevice: 'omni', model: 'Generic Tab', sdk: 29, release: '10' }, /not a supported Meta Portal/],
  ])('refuses %s with zero writes', async (_label, opts, match) => {
    const dev = new SimMetaPortal(opts);
    await expect(planMetaPortal(dev, portalApk())).rejects.toThrow(Refused);
    await expect(installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow(match);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it.each([
    ['Portal 10" 2nd gen (omni)', { productDevice: 'omni', model: 'Portal', sdk: 29, release: '10' }, 'Meta Portal 10" (2nd gen, WD50JM)'],
    ['Portal Mini 8" (atlas)', { productDevice: 'atlas', model: 'Portal Mini', sdk: 29, release: '10' }, 'Meta Portal Mini (8", 2nd gen)'],
    ['Portal 10" 1st gen (aloha)', { productDevice: 'aloha', model: 'Portal', sdk: 28, release: '9' }, 'Meta Portal (1st gen)'],
  ])('accepts %s', async (_label, opts, expectedName) => {
    const dev = new SimMetaPortal(opts);
    const plan = await planMetaPortal(dev, portalApk());
    expect(plan.identified.model?.name).toBe(expectedName);
    expect(plan.identified.model?.frame).toBe('meta-portal');
    expect(plan.identified.tested).toBe(false);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('redirects Portal+ (cipher, ohana) and Portal Go (terry) to their own frames with zero writes', async () => {
    for (const [productDevice, model, frame, route] of [
      ['cipher', 'Portal+', 'meta-portal-plus', '/meta-portal-plus'],
      ['ohana', 'Portal Plus', 'meta-portal-plus', '/meta-portal-plus'],
      ['terry', 'Portal Go', 'meta-portal-go', '/meta-portal-go'],
      ['terry', 'Portal', 'meta-portal-go', '/meta-portal-go'],
    ] as const) {
      const dev = new SimMetaPortal({ productDevice, model, sdk: 29, release: '10' });
      const err = await planMetaPortal(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame, route });
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it('generic /android planInstall redirects matching Portals to /meta-portal, /meta-portal-plus, or /meta-portal-go', async () => {
    for (const [productDevice, model, frame, route] of [
      ['omni', 'Portal', 'meta-portal', '/meta-portal'],
      ['atlas', 'Portal Mini', 'meta-portal', '/meta-portal'],
      ['cipher', 'Portal+', 'meta-portal-plus', '/meta-portal-plus'],
      ['terry', 'Portal Go', 'meta-portal-go', '/meta-portal-go'],
    ] as const) {
      const dev = new FakeAndroid({ productDevice, model, sdk: 29, release: '10', hardware: 'qcom' });
      const err = await planInstall(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame, route });
    }
  });
});

describe('install safeguards', () => {
  it('saves Meta Home before pm install, grants READ_LOGS without -g/camera/admin, never opens chooser or disables packages', async () => {
    const dev = new SimMetaPortal();
    const res = await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });

    expect(res.home).toEqual({ how: 'set-home-activity', state: 'set', home: GENERIC.home });
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(res.grants.some((g) => g.what === 'camera')).toBe(false);
    expect(res.grants.some((g) => g.what === 'device-admin')).toBe(false);
    expect(res.grants.find((g) => g.what === 'presence')?.result).toBe('granted');
    expect(res.grants.find((g) => g.what === 'microphone')?.result).toBe('granted');
    expect(dev.admins.size).toBe(0);

    // Saved Home BEFORE pm install, READ_LOGS granted BEFORE app start, and set-home-activity AFTER pm install.
    const saveIdx = dev.cmds.indexOf(`settings put secure ${PREV_HOME_KEY} ${STOCK_PORTAL_HOME}`);
    const installIdx = dev.cmds.findIndex((c) => c.startsWith('pm install '));
    const readLogsIdx = dev.cmds.indexOf(`pm grant ${GENERIC.package} android.permission.READ_LOGS`);
    const startIdx = dev.cmds.findIndex((c) => c.startsWith(`am start -n ${GENERIC.activity}`));
    const setHomeIdx = dev.cmds.indexOf(`cmd package set-home-activity ${GENERIC.home}`);
    expect(saveIdx).toBeGreaterThanOrEqual(0);
    expect(installIdx).toBeGreaterThan(saveIdx);
    expect(readLogsIdx).toBeGreaterThan(installIdx);
    expect(startIdx).toBeGreaterThan(readLogsIdx);
    expect(setHomeIdx).toBeGreaterThan(installIdx);

    // Forbidden commands: no -g, no CAMERA grant, no device admin, no Home chooser, no pm disable, no verifier or screensaver edits.
    expect(dev.cmds.some((c) => c.includes('pm install -r -g'))).toBe(false);
    expect(dev.cmds.some((c) => c.includes('android.permission.CAMERA'))).toBe(false);
    expect(dev.cmds.some((c) => c.startsWith('dpm '))).toBe(false);
    expect(dev.cmds).not.toContain('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
    expect(dev.cmds.some((c) => /pm disable|package_verifier|screensaver_enabled/.test(c))).toBe(false);
  });

  it('reports presence as refused (non-fatal) if the Portal refuses READ_LOGS', async () => {
    const dev = new SimMetaPortal({ refuseGrant: ['android.permission.READ_LOGS'] });
    const res = await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(res.grants.find((g) => g.what === 'presence')?.result).toBe('refused');
    expect(res.home.state).toBe('set');
  });

  it('preserves the original saved Meta Home across reinstalls', async () => {
    const dev = new SimMetaPortal();
    await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.home).toBe(GENERIC.home);

    dev.cmds = [];
    const second = await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(second.home.state).toBe('set');
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.cmds.some((c) => c.startsWith(`settings put secure ${PREV_HOME_KEY}`))).toBe(false);
  });

  it.each([
    ['unreadable hardware', { hardwareFails: true }, portalApk()],
    ['invalid APK', {}, new Uint8Array(0)],
    ['missing Android Settings', { settingsComponent: null }, portalApk()],
    ['unreadable saved Home', { failReadSavedHome: true }, portalApk()],
    ['temporary chooser', { stockHome: RESOLVER_ACTIVITY }, portalApk()],
  ] as const)('refuses %s before writing anything', async (_, options, apk) => {
    const dev = new SimMetaPortal(options);
    const before = await currentHome(dev, 29);
    await expect(installMetaPortal(dev, { apk, sleep: noSleep, handoff: false })).rejects.toThrow(Refused);
    expect(dev.cmds.filter(c => WRITES.test(c))).toEqual([]);
    expect(await currentHome(dev, 29)).toBe(before);
  });

  it.each(['save', 'read back'])('stops before adding a launcher when Kiln cannot %s Meta Home', async step => {
    const dev = new SimMetaPortal({ refuseSaveHome: step === 'save' });
    if (step === 'read back') interrupt(dev, `settings get secure ${PREV_HOME_KEY}`, 2);
    await expect(installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow();
    expect(dev.installed).toBeUndefined();
    expect(dev.cmds.some(c => c.startsWith('push '))).toBe(false);
    expect(await currentHome(dev, 29)).toBe(STOCK_PORTAL_HOME);
  });

  it('does not open Android Home chooser when set-home-activity fails', async () => {
    const dev = new SimMetaPortal({ refuseSetHome: true });
    const res = await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(await currentHome(dev, 29)).toBe(STOCK_PORTAL_HOME);
    expect(res.home).toMatchObject({ how: 'set-home-activity', state: 'unconfirmed', home: STOCK_PORTAL_HOME });
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.cmds).not.toContain('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
  });

  it('restores the launcher if installation stops between adding the app and choosing Home', async () => {
    const dev = new SimMetaPortal();
    interrupt(dev, `pm list packages -e --user 0 ${GENERIC.package}`);
    await expect(installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow();
    expect(dev.installed).toBeDefined();
    expect(await currentHome(dev, 29)).toBe(STOCK_PORTAL_HOME);
  });

  it.each([
    ['checking Home', ASK_HOME, 2],
    ['restoring Home', `cmd package set-home-activity ${STOCK_PORTAL_HOME}`, 1],
  ] as const)('keeps the install failure and points to Undo if USB drops while %s', async (_, command, count) => {
    const dev = new SimMetaPortal();
    interrupt(dev, `pm list packages -e --user 0 ${GENERIC.package}`, 1, 1, 'Package service unavailable');
    interrupt(dev, command, count);
    await expect(installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toMatchObject({
      message: expect.stringMatching(/Package service unavailable.*Home.*Reconnect.*Undo install/s),
      cause: expect.objectContaining({ message: expect.stringContaining('Package service unavailable') }),
    });
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.installed).toBeDefined();
    await undoMetaPortal(dev, { sleep: noSleep });
    expect(await currentHome(dev, 29)).toBe(STOCK_PORTAL_HOME);
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);
  });

  it('reports an unsuccessful rollback and retains the backup for Undo', async () => {
    const dev = new SimMetaPortal({ refuseAnySetHome: true });
    await expect(installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow(/restore Meta's Home/);
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.installed).toBeDefined();
  });
});

describe('undo order and error surfacing', () => {
  it('restores Meta Home first, skips dropAdmin when not active, uninstalls, confirms gone, and clears saved key', async () => {
    const dev = new SimMetaPortal();
    await installMetaPortal(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    dev.cmds = [];

    const res = await undoMetaPortal(dev, { sleep: noSleep });
    expect(res.removed.map((a) => a.package)).toEqual([GENERIC.package]);
    expect(dev.home).toBe(STOCK_PORTAL_HOME);
    expect(dev.installed).toBeUndefined();
    expect(dev.admins.size).toBe(0);
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);

    const restoreIdx = dev.cmds.indexOf(`cmd package set-home-activity ${STOCK_PORTAL_HOME}`);
    const uninstallIdx = dev.cmds.indexOf(`pm uninstall ${GENERIC.package}`);
    const confirmGoneIdx = dev.cmds.lastIndexOf(APP_PATH);
    const deleteKeyIdx = dev.cmds.indexOf(`settings delete secure ${PREV_HOME_KEY}`);
    expect(restoreIdx).toBeGreaterThanOrEqual(0);
    expect(dev.cmds.some((c) => c.includes('--ez remove_admin true'))).toBe(false);
    expect(uninstallIdx).toBeGreaterThan(restoreIdx);
    expect(confirmGoneIdx).toBeGreaterThan(uninstallIdx);
    expect(deleteKeyIdx).toBeGreaterThan(confirmGoneIdx);
    expect(dev.cmds.lastIndexOf(ASK_HOME)).toBeGreaterThan(confirmGoneIdx);
    expect(dev.cmds.lastIndexOf(ASK_HOME)).toBeLessThan(deleteKeyIdx);
  });

  it.each<[string, string, number, number, string?]>([
    ['initial package check', APP_PATH, 1, -1],
    ['initial policy check', 'dumpsys device_policy', 1, 1],
    ['empty policy', 'dumpsys device_policy', 1, 0],
    ['missing policy service', 'dumpsys device_policy', 1, 0, "Can't find service: device_policy"],
    ['denied policy read-back', 'dumpsys device_policy', 2, 0, 'Permission Denial: cannot dump device_policy'],
    ['lost policy read-back', 'dumpsys device_policy', 2, -1],
    ['failed policy read-back', 'dumpsys device_policy', 2, 1],
    ['uninstall confirmation', APP_PATH, 2, -1],
    ['final Home check', ASK_HOME, 2, -1],
  ])('keeps the restore point and allows a retry after a problem with %s', async (_, cmd, count, code, out) => {
    const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
    interrupt(dev, cmd, count, code, out);
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow();
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    if (cmd === 'dumpsys device_policy' || (cmd === APP_PATH && count === 1)) {
      expect(dev.installed).toBe(700);
      expect(dev.cmds).not.toContain(`pm uninstall ${GENERIC.package}`);
    }
    await undoMetaPortal(dev, { sleep: noSleep });
    expect(dev.installed).toBeUndefined();
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);
    expect(await currentHome(dev, 29)).toBe(STOCK_PORTAL_HOME);
  });

  it('retains the backup if Android returns to its chooser after removing the app', async () => {
    const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
    interrupt(dev, ASK_HOME, 2, 0, RESOLVER_ACTIVITY);
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(/Home/);
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
  });

  it('drops device admin before uninstall when an earlier install left it active', async () => {
    const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
    const res = await undoMetaPortal(dev, { sleep: noSleep });
    expect(res.removed.map((a) => a.package)).toEqual([GENERIC.package]);
    const restoreIdx = dev.cmds.indexOf(`cmd package set-home-activity ${STOCK_PORTAL_HOME}`);
    const dropIdx = dev.cmds.findIndex((c) => c.includes('--ez remove_admin true'));
    const uninstallIdx = dev.cmds.indexOf(`pm uninstall ${GENERIC.package}`);
    expect(dropIdx).toBeGreaterThan(restoreIdx);
    expect(uninstallIdx).toBeGreaterThan(dropIdx);
  });

  it('surfaces Home restore failure without uninstalling Glassworks', async () => {
    const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]], refuseAnySetHome: true });
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(/Could not restore Meta's Home screen/);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.some((c) => c.startsWith('pm uninstall'))).toBe(false);
  });

  it('surfaces failure when device admin cannot be dropped', async () => {
    const dev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]], refuseDropAdmin: true });
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(/still holds device admin/);
    expect(dev.cmds.some((c) => c.startsWith('pm uninstall'))).toBe(false);
  });

  it('surfaces failure when uninstall fails or app remains present', async () => {
    const failDev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]], uninstallFails: 'Failure [DELETE_FAILED_INTERNAL_ERROR]' });
    await expect(undoMetaPortal(failDev, { sleep: noSleep })).rejects.toThrow(/DELETE_FAILED_INTERNAL_ERROR/);

    const ghostDev = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]], ghostAfterUninstall: true });
    await expect(undoMetaPortal(ghostDev, { sleep: noSleep })).rejects.toThrow(/still installed/);
  });

  it('surfaces failure when reading saved Home fails', async () => {
    const dev = new SimMetaPortal({ installed: 700, failReadSavedHome: true });
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(/Could not read the saved Portal Home screen/);
  });

  it.each([
    ['Portal TV (ripley, HDMI box)', { productDevice: 'ripley', model: 'Portal TV', sdk: 29, release: '10' }, /Portal TV/],
    ['another Android tablet', { productDevice: 'tangorpro', model: 'Pixel Tablet', sdk: 29, release: '10' }, /not a supported Meta Portal/],
    ['wrong API on omni (API 30)', { productDevice: 'omni', model: 'Portal', sdk: 30, release: '11' }, /API 29/],
    ['wrong ABI (32-bit only)', { productDevice: 'omni', model: 'Portal', sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi' }, /arm64-v8a/],
  ])('undo refuses %s with zero writes and keeps apps installed', async (_label, opts, match) => {
    const dev = new SimMetaPortal({ ...opts, installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(Refused);
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(match);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('undo redirects sibling Portals (Portal+ and Portal Go) to their own frames with zero writes', async () => {
    for (const [productDevice, model, frame, route] of [
      ['cipher', 'Portal+', 'meta-portal-plus', '/meta-portal-plus'],
      ['terry', 'Portal Go', 'meta-portal-go', '/meta-portal-go'],
    ] as const) {
      const dev = new SimMetaPortal({ productDevice, model, sdk: 29, release: '10', installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
      const err = await undoMetaPortal(dev, { sleep: noSleep }).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame, route });
      expect(dev.installed).toBe(700);
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it.each<[string, SimMetaPortalOptions]>([
    ['no other Home', { otherHomes: [] }],
    ['only the Android chooser', { otherHomes: [RESOLVER_ACTIVITY] }],
    ['no answer from Android', { failQueryHomes: true }],
  ])('undo keeps Glassworks when the backup is missing and there is %s', async (_, options) => {
    const dev = new SimMetaPortal({ installed: 700, ...options });
    await expect(undoMetaPortal(dev, { sleep: noSleep })).rejects.toThrow(Refused);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('undo proceeds when saved Home is missing if another enabled Home app is confirmed', async () => {
    const dev = new SimMetaPortal({ installed: 700, otherHomes: [STOCK_PORTAL_HOME] });
    const res = await undoMetaPortal(dev, { sleep: noSleep });
    expect(res.removed.map((a) => a.package)).toEqual([GENERIC.package]);
    expect(dev.installed).toBeUndefined();
  });
});

describe('kiln frame & sim metadata', () => {
  it('declares USB-only prepared flow with Allow prompt, unverified tested=false, and no onDevice page', () => {
    expect(kilnFrame.id).toBe('meta-portal');
    expect(kilnFrame.onDevice).toBeUndefined();
    expect(kilnFrame.prepared?.allowPrompt).toBe(true);
    expect(kilnFrame.prepared?.missing).toMatch(/ADB Enabled/);
    expect(kilnFrame.prepared?.walkthrough?.offline).toMatch(/Apps → Glassworks → Uninstall/);
    expect(kilnFrame.silent(undefined, '10')?.word).toBe('Update over USB');
    expect(identifyMetaPortal().tested).toBe(false);
    expect(kilnFrame.identifyUsb({ vendorId: 0x2ec6, productName: 'Portal' }).tested).toBe(false);
    expect(kilnSim.demo('done', { fast: true }).known).toBe(true);
  });
});
