import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { withNewer } from '@glassworks/app-adb/fakes';
import { isRead, undoGeneric } from '@glassworks/generic-android-installer';
import { FakeAndroid, fakeGenericApk, loseEach, type Cut, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
import {
  AMAZON_USB_VID,
  FIRE_KSO_PKG,
  FIRE_LAUNCHER_PKG,
  FIRE_MODELS,
  FIRE_OTA_PKGS,
  PREV_FIRE_LAUNCHER_KEY,
  PREV_KSO_KEY,
  PREV_LOCKSCREEN_AD_KEY,
  PREV_SCREENSAVER_KEY,
  PREV_STAY_AWAKE_KEY,
  STAY_AWAKE_TARGET,
  credits,
  hasOtherEnabledHome,
  identifyFireTablet,
  installFireTablet,
  isProtectedPackageError,
  parseBinarySetting,
  parseStayAwakeSetting,
  planFireTablet,
  readPackageState,
  undoFireTablet as realUndo,
} from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

/** Every Undo here: a setting it left, couldn't tell or couldn't confirm is never named as put back. */
const undoFireTablet: typeof realUndo = async (...args) => {
  const r = await realUndo(...args);
  for (const x of r.left ?? []) expect(r.restored ?? []).not.toContain(x.what);
  return r;
};

/** What Android's linker writes into any command's output on some builds. */
const NOISE = 'WARNING: linker: libexample.so has text relocations. This is wasting memory and prevents security hardening. Please fix.\n';

/** FakeAndroid extended with Fire OS secure/global settings, package enable/disable, and protected-package lockouts. */
class FakeFireTablet extends FakeAndroid {
  secure = new Map<string, string>([['screensaver_enabled', '1']]);
  global = new Map<string, string>([
    ['stay_on_while_plugged_in', '0'],
    ['LOCKSCREEN_AD_ENABLED', '1'],
  ]);
  packages = new Map<string, 'enabled' | 'disabled'>([
    [FIRE_LAUNCHER_PKG, 'enabled'],
    [FIRE_KSO_PKG, 'enabled'],
  ]);
  protectedPkgs = new Set<string>();
  /** When true, `cmd package set-home-activity` fails while `com.amazon.firelauncher` is still enabled. */
  fireLauncherBlocksHome = false;
  /** Additional enabled HOME activities returned by `cmd package query-activities --brief`. */
  otherHomeActivities: string[] = [];

  constructor(o: FakeAndroidOptions = {}) {
    super({
      manufacturer: 'Amazon',
      model: 'KFTUWI',
      release: '11',
      sdk: 30,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'mt8186',
      ...o,
    });
  }

  override async run(cmd: string) {
    if (cmd === 'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME') {
      this.cmds.push(cmd);
      const lines = ['priority=0:'];
      if (this.installed) lines.push(`${this.app.package}/dev.glassworks.generic.Launcher`);
      lines.push('com.android.settings/.FallbackHome');
      if (this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') lines.push(`${FIRE_LAUNCHER_PKG}/.Launcher`);
      lines.push(...this.otherHomeActivities);
      return { out: `${lines.join('\n')}\n`, code: 0 };
    }
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package set-home-activity ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: 'Error: com.amazon.firelauncher holds HOME\n', code: 1 };
    }
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package resolve-activity ') && !cmd.includes(' -p ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: `priority=0\n${FIRE_LAUNCHER_PKG}/.Launcher\n`, code: 0 };
    }
    const getMatch = /^settings get (secure|global) (\S+)$/.exec(cmd);
    if (getMatch) {
      this.cmds.push(cmd);
      const ns = getMatch.at(1);
      const key = getMatch.at(2);
      const map = ns === 'secure' ? this.secure : this.global;
      return { out: `${key !== undefined ? (map.get(key) ?? 'null') : 'null'}\n`, code: 0 };
    }
    const putMatch = /^settings put (secure|global) (\S+) (\S+)$/.exec(cmd);
    if (putMatch) {
      this.cmds.push(cmd);
      const ns = putMatch.at(1);
      const key = putMatch.at(2);
      const val = putMatch.at(3);
      const map = ns === 'secure' ? this.secure : this.global;
      if (key !== undefined && val !== undefined) map.set(key, val);
      return { out: '', code: 0 };
    }
    const delMatch = /^settings delete (secure|global) (\S+)$/.exec(cmd);
    if (delMatch) {
      this.cmds.push(cmd);
      const ns = delMatch.at(1);
      const key = delMatch.at(2);
      const map = ns === 'secure' ? this.secure : this.global;
      if (key !== undefined) map.delete(key);
      return { out: 'Deleted 1 rows\n', code: 0 };
    }
    const listMatch = /^pm list packages (-e|-d) (\S+)$/.exec(cmd);
    if (listMatch) {
      this.cmds.push(cmd);
      const want = listMatch.at(1) === '-e' ? 'enabled' : 'disabled';
      const pkg = listMatch.at(2);
      return { out: pkg !== undefined && this.packages.get(pkg) === want ? `package:${pkg}\n` : '', code: 0 };
    }
    const disableMatch = /^pm disable-user --user 0 (\S+)$/.exec(cmd);
    if (disableMatch) {
      this.cmds.push(cmd);
      const pkg = disableMatch.at(1);
      if (pkg !== undefined && this.protectedPkgs.has(pkg)) {
        return { out: `Security exception: Cannot disable a protected package: ${pkg}\n`, code: 255 };
      }
      if (pkg !== undefined && this.packages.has(pkg)) this.packages.set(pkg, 'disabled');
      return { out: `Package ${pkg ?? ''} new state: disabled-user\n`, code: 0 };
    }
    const enableMatch = /^pm enable (\S+)$/.exec(cmd);
    if (enableMatch) {
      this.cmds.push(cmd);
      const pkg = enableMatch.at(1);
      if (pkg !== undefined && this.packages.has(pkg)) this.packages.set(pkg, 'enabled');
      return { out: `Package ${pkg ?? ''} new state: enabled\n`, code: 0 };
    }
    return super.run(cmd);
  }
}

describe('parsers and helpers', () => {
  it.each([
    ['0\n', '0'],
    ['1\n', '1'],
    ['null\n', 'unset'],
    ['2\n', undefined],
    ['', undefined],
    ['SecurityException\n', undefined],
    [`${NOISE}1\n`, '1'],
    [`null\n${NOISE}`, 'unset'],
    [NOISE, undefined],
    ['0\n1\n', undefined],
  ])('parseBinarySetting(%j) -> %s', (raw, expected) => {
    expect(parseBinarySetting(raw)).toBe(expected);
  });

  it.each([
    ['0\n', '0'],
    ['3\n', '3'],
    ['7\n', '7'],
    ['null\n', 'unset'],
    ['8\n', undefined],
    ['-1\n', undefined],
    ['abc\n', undefined],
    [`${NOISE}3\n`, '3'],
    [`null\n${NOISE}`, 'unset'],
    ['WARNING: something else\n3\n', undefined],
  ])('parseStayAwakeSetting(%j) -> %s', (raw, expected) => {
    expect(parseStayAwakeSetting(raw)).toBe(expected);
  });

  it('recognizes Fire OS 7.3.2.2+ and 8.3.x protected package errors without mislabeling generic SecurityExceptions', () => {
    expect(isProtectedPackageError('Security exception: Cannot disable a protected package: com.amazon.firelauncher')).toBe(true);
    expect(isProtectedPackageError('Failure [DELETE_FAILED_INTERNAL_ERROR]')).toBe(true);
    expect(isProtectedPackageError('SecurityException: uid 2000 does not have permission')).toBe(false);
    expect(isProtectedPackageError('Package com.amazon.kindle.kso new state: disabled-user')).toBe(false);
  });

  it('hasOtherEnabledHome excludes Glassworks and Settings FallbackHome', async () => {
    const tablet = new FakeFireTablet({ installed: 700 });
    tablet.packages.set(FIRE_LAUNCHER_PKG, 'disabled');
    expect(await hasOtherEnabledHome(tablet)).toBe('no');
    tablet.otherHomeActivities = ['com.teslacoilsw.launcher/.NovaLauncher'];
    expect(await hasOtherEnabledHome(tablet)).toBe('yes');
  });

  it('reads exact package states without substring collisions', async () => {
    const tablet = new FakeFireTablet();
    expect(await readPackageState(tablet, FIRE_KSO_PKG)).toEqual({ ok: true, value: 'enabled' });
    tablet.packages.set(FIRE_KSO_PKG, 'disabled');
    expect(await readPackageState(tablet, FIRE_KSO_PKG)).toEqual({ ok: true, value: 'disabled' });
    tablet.packages.delete(FIRE_KSO_PKG);
    expect(await readPackageState(tablet, FIRE_KSO_PKG)).toEqual({ ok: true, value: 'absent' });
  });
});

describe('amazon-fire-tablet installer', () => {
  it('declares research credits and identifies every target Fire HD 8 / HD 10 model', () => {
    expect(credits).toEqual({ install: ['fire-toolbox', 'fire-tools'] });
    expect(kilnFrame.id).toBe('amazon-fire-tablet');
    expect(kilnFrame.kind).toBe('usb');
    expect(AMAZON_USB_VID).toBe(0x1949);

    for (const [code, info] of Object.entries(FIRE_MODELS)) {
      const id = identifyFireTablet({ model: code });
      expect(id.pick).toBe(false);
      expect(id.tested).toBe(true);
      expect(id.brand).toEqual({ id: 'amazon', name: 'Amazon Fire' });
      expect(id.model).toEqual({ name: info.name, frame: 'amazon-fire-tablet' });
      expect(id.steps.unlock.tap).toBe('Serial Number');
    }

    const fallback = identifyFireTablet({ productName: 'KFQUWI' });
    expect(fallback.model).toEqual({ name: 'KFQUWI', frame: 'amazon-fire-tablet' });
    expect(fallback.tested).toBe(false);
  });

  it('refuses non-Amazon devices before writing anything', async () => {
    const samsung = new FakeFireTablet({ manufacturer: 'Samsung', model: 'SM-X200', hardware: 'qcom' });
    await expect(planFireTablet(samsung, fakeGenericApk())).rejects.toThrow(/not an Amazon Fire tablet/);
    await expect(installFireTablet(samsung, { apk: fakeGenericApk(), handoff: false })).rejects.toThrow(/not an Amazon Fire tablet/);
    expect(samsung.installed).toBeUndefined();
  });

  it('tries cmd package set-home-activity first and does not disable Fire Launcher when set-home-activity already succeeds', async () => {
    const tablet = new FakeFireTablet();
    // fireLauncherBlocksHome is false, so set-home-activity succeeds on the first try.
    const installed = await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(installed.home.state).toBe('set');
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.cmds.includes(`pm disable-user --user 0 ${FIRE_LAUNCHER_PKG}`)).toBe(false);
    expect(tablet.secure.has(PREV_FIRE_LAUNCHER_KEY)).toBe(false);
  });

  it('handles 32-bit userspace Fire OS 7 (KFONWI / KFTRWI): refuses arm64-only APK, installs armeabi-v7a, disables unprotected launcher only after set-home fails, retries set-home, never touches OTAs, and undoes in safe order', async () => {
    const tablet = new FakeFireTablet({
      model: 'KFONWI',
      release: '9',
      sdk: 28,
      abilist: 'armeabi-v7a,armeabi',
      hardware: 'mt8168',
    });
    tablet.fireLauncherBlocksHome = true;

    // 1. Refuses arm64-v8a-only APK before writing anything.
    await expect(planFireTablet(tablet, fakeGenericApk({ abis: ['arm64-v8a'] }))).rejects.toThrow(/armeabi-v7a/);

    // 2. Plans and installs armeabi-v7a APK cleanly.
    const apk32 = fakeGenericApk({ abis: ['armeabi-v7a'] });
    const plan = await planFireTablet(tablet, apk32);
    expect(plan.abi).toBe('armeabi-v7a');
    expect(plan.identified.model).toEqual({ name: 'Fire HD 8 (2020)', frame: 'amazon-fire-tablet' });

    const installed = await installFireTablet(tablet, { apk: apk32, handoff: false });
    expect(installed.home.state).toBe('set');
    expect(installed.silentUpdates.state).toBe('old-android');
    expect(installed.grants.some((g) => g.what === 'camera')).toBe(true);

    // set-home-activity is tried FIRST; only after it fails is Fire Launcher disabled, then set-home-activity retried.
    const firstSetHomeIdx = tablet.cmds.findIndex((c) => c.startsWith('cmd package set-home-activity '));
    const disableLauncherIdx = tablet.cmds.indexOf(`pm disable-user --user 0 ${FIRE_LAUNCHER_PKG}`);
    const lastSetHomeIdx = tablet.cmds.lastIndexOf(tablet.cmds[firstSetHomeIdx]!);
    expect(firstSetHomeIdx).toBeGreaterThan(-1);
    expect(disableLauncherIdx).toBeGreaterThan(firstSetHomeIdx);
    expect(lastSetHomeIdx).toBeGreaterThan(disableLauncherIdx);

    // All Fire OS tweaks applied and saved for Undo.
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('disabled');
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('0');
    expect(tablet.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled');
    expect(tablet.secure.get(PREV_KSO_KEY)).toBe('enabled');
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_STAY_AWAKE_KEY)).toBe('0');
    expect(tablet.secure.get(PREV_LOCKSCREEN_AD_KEY)).toBe('1');

    // OTA updater packages are deliberately never touched.
    for (const ota of FIRE_OTA_PKGS) {
      expect(tablet.cmds.some((c) => c.includes(ota))).toBe(false);
    }

    // Re-running install preserves original pre-Glassworks saved values.
    await installFireTablet(tablet, { apk: apk32, handoff: false });
    expect(tablet.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled');
    expect(tablet.secure.get(PREV_KSO_KEY)).toBe('enabled');
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
    expect(tablet.secure.get(PREV_STAY_AWAKE_KEY)).toBe('0');
    expect(tablet.secure.get(PREV_LOCKSCREEN_AD_KEY)).toBe('1');

    // Undo re-enables com.amazon.firelauncher BEFORE uninstalling Glassworks, then restores everything.
    tablet.cmds.length = 0;
    const undone = await undoFireTablet(tablet);
    expect(undone.removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(undone.left).toBeUndefined();

    const enableLauncherIdx = tablet.cmds.indexOf(`pm enable ${FIRE_LAUNCHER_PKG}`);
    const uninstallIdx = tablet.cmds.findIndex((c) => c.startsWith('pm uninstall '));
    expect(enableLauncherIdx).toBeGreaterThan(-1);
    expect(uninstallIdx).toBeGreaterThan(enableLauncherIdx);

    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('enabled');
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('1');
    expect(tablet.secure.has(PREV_FIRE_LAUNCHER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_KSO_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_STAY_AWAKE_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_LOCKSCREEN_AD_KEY)).toBe(false);
  });

  it('handles Fire OS 7.3.2.2+ / 8.3.x protected packages where stock launcher wins: skips 3-minute chooser immediately, runs tweaks, and undoes cleanly', async () => {
    const tablet = new FakeFireTablet({ model: 'KFTUWI', release: '11', sdk: 30 });
    tablet.fireLauncherBlocksHome = true;
    tablet.protectedPkgs.add(FIRE_LAUNCHER_PKG);
    tablet.protectedPkgs.add(FIRE_KSO_PKG);

    const logs: string[] = [];
    const apk = fakeGenericApk();
    const installed = await installFireTablet(tablet, {
      apk,
      handoff: false,
      onStep: (s, d) => { logs.push(`${s} ${d ?? ''}`); },
    });
    expect(installed.plan.identified.model?.name).toBe('Fire HD 10 (2023)');
    expect(installed.home).toEqual({ how: 'set-home-activity', state: 'unconfirmed', note: expect.any(String) });
    // MUST NOT launch Android chooser (`am start -a android.intent.action.MAIN -c android.intent.category.HOME`).
    expect(tablet.cmds.some((c) => c.includes('android.intent.category.HOME') && c.startsWith('am start '))).toBe(false);
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('enabled');
    // Tentative backup keys cleaned up because Fire OS refused the disable.
    expect(tablet.secure.has(PREV_FIRE_LAUNCHER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_KSO_KEY)).toBe(false);
    expect(logs.join('\n')).toMatch(/protected on this Fire OS build/);

    // Non-protected settings still applied cleanly immediately without waiting on chooser.
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('0');

    // Undo restores settings cleanly without touching protected packages or reporting left items.
    tablet.cmds.length = 0;
    const undone = await undoFireTablet(tablet);
    expect(undone.left).toBeUndefined();
    expect(tablet.cmds.some((c) => c.startsWith('pm enable '))).toBe(false);
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('1');
  });

  it('skips stay_on_while_plugged_in when Device Admin is refused so Android screen timeout stays active', async () => {
    const tablet = new FakeFireTablet({ refuseAdmin: true });
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');
    expect(tablet.secure.has(PREV_STAY_AWAKE_KEY)).toBe(false);
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('0');
  });

  it('SAFETY GATE (all 4 blocker cases): refuses to uninstall Glassworks when Fire Launcher is disabled/absent/unreadable and no other launcher exists', async () => {
    // Case A: Fire Launcher disabled with NO saved record (e.g. disabled earlier via Fire Toolbox).
    const noRecord = new FakeFireTablet({ installed: 700 });
    noRecord.packages.set(FIRE_LAUNCHER_PKG, 'disabled');
    await expect(undoFireTablet(noRecord)).rejects.toThrow(/without a home screen/);
    expect(noRecord.installed).toBe(700);
    expect(noRecord.cmds.some((c) => c.startsWith('pm uninstall '))).toBe(false);

    // Case A2: Same, except Nova Launcher IS enabled -> safe to uninstall Glassworks, reports unknown.
    noRecord.otherHomeActivities = ['com.teslacoilsw.launcher/.NovaLauncher'];
    const withNova = await undoFireTablet(noRecord);
    expect(noRecord.installed).toBeUndefined();
    expect(withNova.left).toContainEqual({ what: 'firelauncher', why: 'unknown' });

    // Case B: Unrecognized saved record + Fire Launcher disabled -> refuses to uninstall.
    const badRecord = new FakeFireTablet({ installed: 700 });
    badRecord.secure.set(PREV_FIRE_LAUNCHER_KEY, 'garbage');
    badRecord.packages.set(FIRE_LAUNCHER_PKG, 'disabled');
    await expect(undoFireTablet(badRecord)).rejects.toThrow(/without a home screen/);
    expect(badRecord.installed).toBe(700);

    // Case C: Saved 'enabled' + Fire Launcher absent + no other launcher -> refuses to uninstall!
    const absent = new FakeFireTablet({ installed: 700 });
    absent.secure.set(PREV_FIRE_LAUNCHER_KEY, 'enabled');
    absent.packages.delete(FIRE_LAUNCHER_PKG);
    await expect(undoFireTablet(absent)).rejects.toThrow(/without a home screen/);
    expect(absent.installed).toBe(700);

    // Case D: No saved record + Fire Launcher state unreadable + no confirmed enabled HOME activity -> refuses to uninstall!
    const unreadable = new FakeFireTablet({ installed: 700 });
    unreadable.packages.set(FIRE_LAUNCHER_PKG, 'disabled');
    const orig = unreadable.run.bind(unreadable);
    unreadable.run = async (cmd) => cmd === `pm list packages -e ${FIRE_LAUNCHER_PKG}`
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);
    await expect(undoFireTablet(unreadable)).rejects.toThrow(/without a home screen/);
    expect(unreadable.installed).toBe(700);

    // Case D2: Both pm list and query-activities fail -> refuses to uninstall!
    const bothFail = new FakeFireTablet({ installed: 700 });
    const origBoth = bothFail.run.bind(bothFail);
    bothFail.run = async (cmd) => (cmd === `pm list packages -e ${FIRE_LAUNCHER_PKG}` || cmd.startsWith('cmd package query-activities '))
      ? { out: 'SecurityException: denied\n', code: 255 }
      : origBoth(cmd);
    await expect(undoFireTablet(bothFail)).rejects.toThrow(/without a home screen/);
    expect(bothFail.installed).toBe(700);
  });

  it('SAFETY GATE: generic /android undoGeneric refuses to uninstall while glassworks_prev_firelauncher_state=enabled or unreadable', async () => {
    const tablet = new FakeFireTablet();
    tablet.fireLauncherBlocksHome = true;
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');
    expect(tablet.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled');

    await expect(undoGeneric(tablet)).rejects.toThrow(/Amazon Fire Tablet Undo/);
    expect(tablet.installed).toBeDefined();
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');

    // Nonzero exit code while reading the backup key must fail closed, not uninstall Glassworks.
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd === `settings get secure ${PREV_FIRE_LAUNCHER_KEY}`
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);
    await expect(undoGeneric(tablet)).rejects.toThrow(/without a home screen/);
    expect(tablet.installed).toBeDefined();

    // Thrown shell error must fail closed too.
    tablet.run = async (cmd) => {
      if (cmd === `settings get secure ${PREV_FIRE_LAUNCHER_KEY}`) throw new Error('USB disconnect');
      return orig(cmd);
    };
    await expect(undoGeneric(tablet)).rejects.toThrow(/without a home screen/);
    expect(tablet.installed).toBeDefined();

    // Unexpected non-null value must fail closed too.
    tablet.run = orig;
    tablet.secure.set(PREV_FIRE_LAUNCHER_KEY, 'corrupt');
    await expect(undoGeneric(tablet)).rejects.toThrow(/Amazon Fire Tablet Undo/);
    expect(tablet.installed).toBeDefined();
  });

  it('restores Kiln stay_on_while_plugged_in on reinstall when Device Admin is no longer granted, while preserving unsaved owner values', async () => {
    // First install with Device Admin granted saves '0' and sets stay_on_while_plugged_in=7.
    const tablet = new FakeFireTablet();
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.secure.get(PREV_STAY_AWAKE_KEY)).toBe('0');

    // Device Admin is removed and later refused on reinstall -> Kiln restores '0' and removes its backup key.
    tablet.admins.clear();
    tablet.o.refuseAdmin = true;
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');
    expect(tablet.secure.has(PREV_STAY_AWAKE_KEY)).toBe(false);

    // Owner manually sets stay_on_while_plugged_in=7 with no saved Kiln backup -> untouched when Device Admin is refused.
    tablet.global.set('stay_on_while_plugged_in', STAY_AWAKE_TARGET);
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.secure.has(PREV_STAY_AWAKE_KEY)).toBe(false);
  });

  it.each<[string, (out: string) => string]>([
    ['before', (out) => NOISE + out],
    ['after', (out) => out + NOISE],
    ['around, with CRLF', (out) => (NOISE + out + NOISE).replace(/\n/g, '\r\n')],
  ])('adb\'s linker warnings %s every answer: installs, saves and undoes the same', async (_, around) => {
    const tablet = new FakeFireTablet();
    tablet.fireLauncherBlocksHome = true;
    // another launcher, so a saved state Kiln can't read would let Undo go on without the Fire Launcher
    tablet.otherHomeActivities = ['com.example.launcher/.Home'];
    const before = { secure: new Map(tablet.secure), global: new Map(tablet.global), packages: new Map(tablet.packages) };
    const plain = tablet.run.bind(tablet);
    tablet.run = async (cmd) => { const r = await plain(cmd); return { ...r, out: around(r.out) }; };

    const installed = await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(installed.home.state).toBe('set');
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('disabled');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.secure.get(PREV_STAY_AWAKE_KEY)).toBe('0');

    const undone = await undoFireTablet(tablet);
    expect(undone.removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
    expect(undone.left).toBeUndefined();
    expect({ secure: tablet.secure, global: tablet.global, packages: tablet.packages }).toEqual(before);
  });

  it('undoes an install made before the warnings started, without another launcher', async () => {
    const tablet = new FakeFireTablet();
    tablet.fireLauncherBlocksHome = true;
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    const plain = tablet.run.bind(tablet);
    tablet.run = async (cmd) => { const r = await plain(cmd); return { ...r, out: NOISE + r.out }; };
    expect((await undoFireTablet(tablet)).left).toBeUndefined();
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.installed).toBeUndefined();
  });

  it('SAFETY GATE: refuses to uninstall Glassworks on Undo if com.amazon.firelauncher cannot be re-enabled', async () => {
    const tablet = new FakeFireTablet();
    tablet.fireLauncherBlocksHome = true;
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');
    expect(tablet.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled');

    // Simulate pm enable failing for com.amazon.firelauncher.
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd === `pm enable ${FIRE_LAUNCHER_PKG}`
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);

    tablet.cmds.length = 0;
    await expect(undoFireTablet(tablet)).rejects.toThrow(/without a home screen/);
    // Glassworks MUST still be installed and pm uninstall MUST NOT have run!
    expect(tablet.installed).toBeDefined();
    expect(tablet.cmds.some((c) => c.startsWith('pm uninstall '))).toBe(false);
    expect(tablet.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled');

    // Once pm enable works again, retrying Undo finishes cleanly.
    tablet.run = orig;
    const undone = await undoFireTablet(tablet);
    expect(undone.left).toBeUndefined();
    expect(tablet.installed).toBeUndefined();
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
  });

  it('SAFETY GATE: refuses to uninstall Glassworks on Undo if reading the firelauncher backup key fails while launcher is disabled', async () => {
    const tablet = new FakeFireTablet();
    tablet.fireLauncherBlocksHome = true;
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd === `settings get secure ${PREV_FIRE_LAUNCHER_KEY}`
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);

    tablet.cmds.length = 0;
    await expect(undoFireTablet(tablet)).rejects.toThrow(/without a home screen/);
    expect(tablet.installed).toBeDefined();
    expect(tablet.cmds.some((c) => c.startsWith('pm uninstall '))).toBe(false);
  });

  it('restores originally unset settings back to unset (deleted) on Undo', async () => {
    const tablet = new FakeFireTablet();
    tablet.secure.clear();
    tablet.global.clear();
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.secure.get(PREV_SCREENSAVER_KEY)).toBe('unset');
    expect(tablet.secure.get(PREV_STAY_AWAKE_KEY)).toBe('unset');
    expect(tablet.secure.get(PREV_LOCKSCREEN_AD_KEY)).toBe('unset');

    const undone = await undoFireTablet(tablet);
    expect(undone.left).toBeUndefined();
    expect(tablet.secure.has('screensaver_enabled')).toBe(false);
    expect(tablet.global.has('stay_on_while_plugged_in')).toBe(false);
    expect(tablet.global.has('LOCKSCREEN_AD_ENABLED')).toBe(false);
  });

  it('keeps newer owner choices on Undo without overwriting them, and cleans up backup keys', async () => {
    const tablet = new FakeFireTablet();
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });

    // Owner manually changes settings while Glassworks is installed (or Fire OS resets LOCKSCREEN_AD_ENABLED).
    tablet.global.set('LOCKSCREEN_AD_ENABLED', '1');
    tablet.global.set('stay_on_while_plugged_in', '3');
    tablet.secure.set('screensaver_enabled', '1');
    tablet.packages.set(FIRE_KSO_PKG, 'enabled');

    tablet.cmds.length = 0;
    const undone = await undoFireTablet(tablet);
    expect(undone.left).toBeUndefined();
    // stay_on_while_plugged_in stays at the owner's newer '3' instead of reverting to '0'.
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('3');
    expect(tablet.cmds.some((c) => c.startsWith('settings put global stay_on_while_plugged_in '))).toBe(false);
    expect(tablet.cmds.includes(`pm enable ${FIRE_KSO_PKG}`)).toBe(false);
    expect(tablet.secure.has(PREV_STAY_AWAKE_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_LOCKSCREEN_AD_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_SCREENSAVER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_KSO_KEY)).toBe(false);
  });

  it('leaves settings untouched when no backup key exists and reports unknown on Undo', async () => {
    const tablet = new FakeFireTablet({ installed: 700 });
    tablet.global.set('LOCKSCREEN_AD_ENABLED', '0');
    tablet.global.set('stay_on_while_plugged_in', STAY_AWAKE_TARGET);
    tablet.secure.set('screensaver_enabled', '0');
    tablet.packages.set(FIRE_KSO_PKG, 'disabled');

    const undone = await undoFireTablet(tablet);
    expect(undone.left).toEqual([
      { what: 'kso', why: 'unknown' },
      { what: 'lockscreen-ads', why: 'unknown' },
      { what: 'stay-awake', why: 'unknown' },
      { what: 'screensaver', why: 'unknown' },
    ]);
    // Nothing was overwritten.
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('0');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('disabled');
  });

  it('cleans up tentative backup key if Fire OS refuses writing LOCKSCREEN_AD_ENABLED', async () => {
    const tablet = new FakeFireTablet();
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => cmd.startsWith('settings put global LOCKSCREEN_AD_ENABLED ')
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);

    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('1');
    expect(tablet.secure.has(PREV_LOCKSCREEN_AD_KEY)).toBe(false);
    // Other settings still succeeded.
    expect(tablet.secure.get('screensaver_enabled')).toBe('0');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe(STAY_AWAKE_TARGET);
  });

  it('keeps saved keys when restore fails, reports unconfirmed, and finishes on retry', async () => {
    const tablet = new FakeFireTablet();
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });

    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => (cmd.startsWith('settings put global LOCKSCREEN_AD_ENABLED ') || cmd === `pm enable ${FIRE_KSO_PKG}`)
      ? { out: 'SecurityException: denied\n', code: 255 }
      : orig(cmd);

    const first = await undoFireTablet(tablet);
    expect(first.left).toEqual([
      { what: 'kso', why: 'unconfirmed' },
      { what: 'lockscreen-ads', why: 'unconfirmed' },
    ]);
    expect(tablet.secure.get(PREV_KSO_KEY)).toBe('enabled');
    expect(tablet.secure.get(PREV_LOCKSCREEN_AD_KEY)).toBe('1');
    // Other settings WERE restored.
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');

    // Retry once commands work again.
    tablet.run = orig;
    const second = await undoFireTablet(tablet);
    expect(second.left).toBeUndefined();
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('enabled');
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('1');
    expect(tablet.secure.has(PREV_KSO_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_LOCKSCREEN_AD_KEY)).toBe(false);
  });

  it('finishes restoring settings on a second Undo after USB disconnect right after pm uninstall', async () => {
    const tablet = new FakeFireTablet();
    await installFireTablet(tablet, { apk: fakeGenericApk(), handoff: false });

    const orig = tablet.run.bind(tablet);
    let lost = false;
    tablet.run = async (cmd) => {
      if (lost) throw new Error('USB device disconnected');
      const res = await orig(cmd);
      if (cmd.startsWith('pm uninstall ')) lost = true;
      return res;
    };
    await expect(undoFireTablet(tablet)).rejects.toThrow('USB device disconnected');
    // Stock launcher was ALREADY re-enabled before pm uninstall!
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.installed).toBeUndefined();
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('disabled');

    // Reconnect and re-run Undo: finishes restoring KSO and all settings.
    tablet.run = orig;
    const second = await undoFireTablet(tablet);
    expect(second).toEqual({ removed: [], restored: ['kso', 'lockscreen-ads', 'stay-awake', 'screensaver'] });
    expect((await undoFireTablet(tablet)).restored).toBeUndefined(); // a third time puts nothing back
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('enabled');
    expect(tablet.global.get('LOCKSCREEN_AD_ENABLED')).toBe('1');
    expect(tablet.global.get('stay_on_while_plugged_in')).toBe('0');
    expect(tablet.secure.get('screensaver_enabled')).toBe('1');
  });

  it('kilnSim covers 32-bit Fire OS 7, 64-bit Fire OS 8, undo-done, and undo-done-left', async () => {
    const oldDemo = kilnSim.demo('done-old', { fast: true });
    const planOld = await kilnFrame.plan(oldDemo.device, oldDemo.apk);
    expect(planOld.abi).toBe('armeabi-v7a');
    expect(planOld.identified.model?.name).toBe('Fire HD 10 (2021)');

    const undoOk = kilnSim.demo('undo-done', { fast: true });
    expect((await kilnFrame.undo(undoOk.device, {})).left).toBeUndefined();

    const undoLeft = kilnSim.demo('undo-done-left', { fast: true });
    expect((await kilnFrame.undo(undoLeft.device, {})).left).toEqual([{ what: 'lockscreen-ads', why: 'unknown' }]);
  });
});

describe('answers that get lost', () => {
  /** Nothing rests on these: the background compile is skipped, the Play version isn't known. What follows asks for itself. */
  const ASIDE = ['getprop ro.build.version.sdk', 'pm list packages dev.glassworks.play'];
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });
  const advance = (ms: number) => vi.advanceTimersByTimeAsync(ms);
  const LAUNCHER_OFF = `pm disable-user --user 0 ${FIRE_LAUNCHER_PKG}`;
  const make = () => { const p = new FakeFireTablet(); p.fireLauncherBlocksHome = true; return p; };
  const install = (p: FakeAndroid) => installFireTablet(p, { apk: fakeGenericApk(), handoff: false });

  it('install: Amazon\'s launcher is never turned off after a read that got no answer', async () => {
    const lost = await loseEach(make, install, isRead, advance);
    expect(lost.some((x) => x.before.includes(LAUNCHER_OFF))).toBe(true);
    for (const x of lost) {
      expect(x.error ?? x.value, x.cmd).toBeDefined();
      if (x.after.includes(LAUNCHER_OFF)) expect(x.cmd, 'nothing depends on it').toMatch(/REQUEST_INSTALL_PACKAGES/);
      // the settings: the one it asked about and every one after it stay as they are
      if (x.before.includes('dumpsys lock_settings') && !ASIDE.includes(x.cmd)) expect(x.after.filter((c) => !isRead(c)), x.cmd).toEqual([]);
    }
  });

  it.each([['an error', { out: 'Error: closed', code: 1 }], ['nothing', { out: '', code: 0 }], ['no exit code', { out: '', code: -1 }]])('install: nor when the home screen can\'t be read (%s)', async (_, answer) => {
    vi.useRealTimers();
    const p = make();
    const run = p.run.bind(p);
    p.run = async (cmd) => { const r = await run(cmd); return cmd.startsWith('cmd package resolve-activity ') ? answer : r; };
    await expect(install(p)).rejects.toThrow(/^Check the cable, then try again\. Kiln couldn't read which home screen/);
    expect(p.cmds).not.toContain(LAUNCHER_OFF);
    expect(p.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
  });

  /** Amazon's launcher is off, and which home screen opens can't be read. `how`: an error, or no answer at all. */
  const unreadAfterOff = async (how: 'error' | 'timeout') => {
    const p = make();
    const run = p.run.bind(p);
    p.run = async (cmd) => {
      const off = p.packages.get(FIRE_LAUNCHER_PKG) === 'disabled';
      const r = await run(cmd);
      if (!off || !cmd.startsWith('cmd package resolve-activity ')) return r;
      return how === 'error' ? { out: 'Error: closed', code: 1 } : new Promise(() => {});
    };
    let error: Error | undefined;
    const work = install(p).catch((e: Error) => { error = e; });
    await advance(60_000);
    await work;
    p.run = run;
    return { p, error, sent: [...p.cmds] };
  };

  it.each(['error', 'timeout'] as const)('install: the home screen can\'t be read once Amazon\'s is off (%s): it stops, says so, and running it again finishes', async (how) => {
    const { p, error, sent } = await unreadAfterOff(how);
    expect(error?.message).toMatch(/^Check the cable, then run this again\. Glassworks is installed and Amazon's home screen is off, but Kiln couldn't read which home screen Android opens/);
    expect(sent.at(-1)).toMatch(/^cmd package resolve-activity /); // no tweaks after it
    p.cmds.length = 0;
    expect((await install(p)).home).toMatchObject({ state: 'set' });
    expect(p.packages.get(FIRE_LAUNCHER_PKG)).toBe('disabled');
    expect(p.secure.get(PREV_FIRE_LAUNCHER_KEY)).toBe('enabled'); // for Undo
  });

  it('Undo from there turns Amazon\'s launcher on again before it removes the app', async () => {
    const { p } = await unreadAfterOff('timeout');
    p.cmds.length = 0;
    expect((await undoFireTablet(p)).restored).toContain('firelauncher');
    expect(p.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(p.cmds.indexOf(`pm enable ${FIRE_LAUNCHER_PKG}`)).toBeLessThan(p.cmds.findIndex((c) => c.startsWith('pm uninstall')));
    expect(p.installed).toBeUndefined();
  });

  it.each([['it is on', true], ['it is still off', false]])('Undo: turning Amazon\'s launcher on has no exit code, and the read after it says %s', async (_, on) => {
    const p = new FakeFireTablet({ installed: 700 }), run = p.run.bind(p);
    p.packages.set(FIRE_LAUNCHER_PKG, 'disabled');
    p.secure.set(PREV_FIRE_LAUNCHER_KEY, 'enabled');
    p.run = async (cmd) => {
      if (cmd !== `pm enable ${FIRE_LAUNCHER_PKG}`) return run(cmd);
      if (on) await run(cmd); else p.cmds.push(cmd);
      return { out: '', code: -1 };
    };
    if (on) {
      expect((await undoFireTablet(p)).restored).toContain('firelauncher');
      expect(p.installed).toBeUndefined();
    } else {
      await expect(undoFireTablet(p)).rejects.toThrow(/Keeping Glassworks installed/);
      expect(p.installed).toBe(700);
    }
  });

  it('install: Amazon\'s launcher went off, but that got no answer: it says so', async () => {
    const lost = await loseEach(make, install, (c) => /^pm list packages -[ed] com\.amazon\.firelauncher$/.test(c), advance);
    const after = lost.filter((x) => x.before.includes(LAUNCHER_OFF));
    expect(after.length).toBeGreaterThan(0);
    for (const x of after) expect(x.error?.message, x.cmd).toMatch(/^Check the cable, then run this again\. Glassworks is installed\. Kiln turned Amazon's home screen off, but the tablet didn't confirm it/);
  });


  const HOW = [['no answer', undefined], ['a lost connection', new Error('disconnected')], ['a stream that ended', 'ended'], ['a stream that ended before the command ran', 'ended before']] as const;
  /** Every command of [act] cut off or lost, one at a time, each with its log. The changes themselves are never lost without an answer: those wait. */
  const eachCut = async (make: () => FakeAndroid, act: (p: FakeAndroid, onStep: (s: string, d?: string) => void) => Promise<unknown>, cut?: Cut) => {
    const logs: string[][] = [];
    const lost = await loseEach(make, (p) => { const log: string[] = []; logs.push(log); return act(p, (s, d) => log.push(d === undefined ? s : `${s}: ${d}`)); }, (c) => (cut ? !c.startsWith('push ') : isRead(c)), advance, cut);
    return lost.map((x, i) => ({ ...x, log: logs[i + 1]!, text: logs[i + 1]!.join('\n') }));
  };

  it.each(HOW)('install, %s: nothing is sent after it, and only what is still untouched counts as left as it is', async (_, cut) => {
    const lost = await eachCut(() => new FakeFireTablet(), (p, onStep) => installFireTablet(p, { apk: fakeGenericApk(), handoff: false, onStep }), cut);
    let seen = 0;
    for (const x of lost) {
      if (!x.before.includes('dumpsys lock_settings') || ASIDE.includes(x.cmd) || /compile/.test(x.cmd)) continue;
      expect(x.after, x.cmd).toEqual([]);
      for (const [r, label] of LABELS) {
        const change = [...x.before, x.cmd].find((c) => changes(c) && r.test(c));
        const confirmed = x.log.some((l) => l.startsWith(`Configuring ${label}`) || l.startsWith(`Disabling ${label}`));
        if (!change || confirmed) continue;
        seen++;
        expect(x.text, x.cmd).not.toContain(`Leaving ${label} as it is`);
        expect(x.text, x.cmd).toContain(change === x.cmd ? `Kiln couldn't tell whether ${label} changed` : `Changed ${label}, but the tablet didn't confirm it`);
      }
    }
    expect(seen).toBeGreaterThanOrEqual(4);
  });

  it.each(HOW)('install, %s while Amazon\'s launcher goes off: it stops there and says so', async (_, cut) => {
    const lost = await eachCut(make, (p, onStep) => installFireTablet(p, { apk: fakeGenericApk(), handoff: false, onStep }), cut);
    const after = lost.filter((x) => x.before.includes(LAUNCHER_OFF) && !x.before.includes('dumpsys lock_settings') && /firelauncher|set-home|resolve-activity/.test(x.cmd));
    expect(after.length).toBeGreaterThanOrEqual(cut ? 4 : 3);
    for (const x of after) {
      // setting the home screen without an exit code is followed by the read that decides
      expect(x.after.filter((c) => !isRead(c)), x.cmd).toEqual([]);
      expect(x.error?.message, x.cmd).toMatch(/^Check the cable, then run this again\. Glassworks is installed.*Amazon's home screen/);
    }
  });

  it.each(HOW)('Undo, %s: "kept saved value" only when one was read and not touched', async (_, cut) => {
    const device = (saved: boolean) => () => {
      const p = new FakeFireTablet({ installed: 700 });
      p.packages.set(FIRE_KSO_PKG, 'disabled');
      p.secure.set('screensaver_enabled', '0');
      p.global.set('stay_on_while_plugged_in', '1'); // changed since by its owner: nothing to put back
      if (saved) for (const [k, v] of [[PREV_KSO_KEY, 'enabled'], [PREV_SCREENSAVER_KEY, '1'], [PREV_LOCKSCREEN_AD_KEY, '1'], [PREV_STAY_AWAKE_KEY, '0']] as const) p.secure.set(k, v);
      return p;
    };
    for (const saved of [true, false]) {
      const lost = (await eachCut(device(saved), (p, onStep) => undoFireTablet(p, { onStep }), cut)).filter((x) => !x.error && x.before.some((c) => c.startsWith('pm uninstall')) && !x.cmd.includes('play'));
      expect(lost.length).toBeGreaterThan(6);
      for (const x of lost) {
        expect(x.after, x.cmd).toEqual([]);
        const left = JSON.stringify((x.value as { left?: unknown } | undefined)?.left ?? []);
        for (const [r, label, what, key] of [[/screensaver_enabled/, 'system screensaver', 'screensaver', PREV_SCREENSAVER_KEY], [/stay_on_while/, 'keep awake while plugged in', 'stay-awake', PREV_STAY_AWAKE_KEY], [/LOCKSCREEN_AD/, 'lockscreen ads flag', 'lockscreen-ads', PREV_LOCKSCREEN_AD_KEY], [/kindle\.kso/, 'Kindle Special Offers', 'kso', PREV_KSO_KEY]] as const) {
          const read = x.before.includes(`settings get secure ${key}`), removing = [...x.before, x.cmd].includes(`settings delete secure ${key}`);
          const lines = x.log.filter((l) => l.includes(label)).join('\n');
          if (!read || removing || !saved) expect(lines, `${x.cmd}, ${label}`).not.toMatch(/kept saved/);
          else if (!/^(?:Restoring|Keeping)/.test(lines)) expect(lines, `${x.cmd}, ${label}`).toMatch(/kept saved/);
          // nothing had to be put back, or it was: only the copy may still be there
          if (removing) expect(left, `${x.cmd}, ${label}`).not.toContain(`"${what}"`);
          void r;
        }
      }
    }
  });

  const LABELS: [RegExp, string][] = [[/screensaver_enabled/, 'system screensaver'], [/stay_on_while/, 'keep awake while plugged in'], [/LOCKSCREEN_AD/, 'lockscreen ads flag'], [/com\.amazon\.kindle\.kso/, 'Kindle Special Offers']];
  const changes = (c = '') => /^(settings (put|delete) |pm disable-user )/.test(c) && !c.includes('glassworks_prev') && !c.includes(FIRE_LAUNCHER_PKG);

  it.each([
    ['install', () => new FakeFireTablet(), 4],
    ['install without the admin, stay-awake put back', () => { const p = new FakeFireTablet({ refuseAdmin: true }); p.global.set('stay_on_while_plugged_in', STAY_AWAKE_TARGET); p.secure.set(PREV_STAY_AWAKE_KEY, '0'); return p; }, 4],
  ])('%s: a change whose confirmation got no answer isn\'t "left as it is"', async (_, device, times) => {
    const logs: string[][] = [];
    const lost = await loseEach(device, (p) => { const log: string[] = []; logs.push(log); return installFireTablet(p, { apk: fakeGenericApk(), handoff: false, onStep: (s) => log.push(s) }); }, isRead, advance);
    const seen = new Set<string>();
    for (const [i, x] of lost.entries()) {
      const log = logs[i + 1]!;
      const read = LABELS.find(([r]) => r.test(x.cmd) && !x.cmd.includes('glassworks_prev'));
      if (!read || !x.before.some((c) => changes(c) && read[0].test(c))) continue;
      seen.add(read[1]);
      expect(log, x.cmd).toContain(`Changed ${read[1]}, but the tablet didn't confirm it`);
      expect(log, x.cmd).not.toContain(`Leaving ${read[1]} as it is`);
    }
    expect(seen.size).toBe(times);
    // put back, and only removing Kiln's saved copy got no answer
    for (const [i, x] of lost.entries()) if (x.before.at(-1) === `settings delete secure ${PREV_STAY_AWAKE_KEY}`) expect(logs[i + 1]).toContain('Restoring keep awake while plugged in');
  });

  it('install: a setting that changed but can\'t be read back isn\'t "left as it is" either', async () => {
    const p = new FakeFireTablet(), log: string[] = [], run = p.run.bind(p);
    p.run = async (cmd) => { const r = await run(cmd); return cmd === 'settings get secure screensaver_enabled' && p.secure.get('screensaver_enabled') === '0' ? { out: 'Error: closed', code: 1 } : r; };
    await installFireTablet(p, { apk: fakeGenericApk(), handoff: false, onStep: (s) => log.push(s) });
    expect(log).toContain('Changed system screensaver, but the tablet didn\'t confirm it');
    expect(p.secure.get(PREV_SCREENSAVER_KEY)).toBe('1');
  });

  it.each([['Amazon\'s launcher off', 'disabled'], ['Amazon\'s launcher on', 'enabled']] as const)('Undo, %s: the app stays until every answer is there, and afterwards nothing more is sent', async (_, state) => {
    const installed = () => {
      const p = new FakeFireTablet({ installed: 700 });
      p.packages.set(FIRE_LAUNCHER_PKG, state);
      p.packages.set(FIRE_KSO_PKG, 'disabled');
      p.otherHomeActivities = ['com.example.home/.Home'];
      if (state === 'disabled') p.secure.set(PREV_FIRE_LAUNCHER_KEY, 'enabled');
      for (const [k, v] of [[PREV_KSO_KEY, 'enabled'], [PREV_SCREENSAVER_KEY, '1'], [PREV_LOCKSCREEN_AD_KEY, '1'], [PREV_STAY_AWAKE_KEY, '0']] as const) p.secure.set(k, v);
      p.secure.set('screensaver_enabled', '0');
      p.global.set('LOCKSCREEN_AD_ENABLED', '0');
      p.global.set('stay_on_while_plugged_in', STAY_AWAKE_TARGET);
      return p;
    };
    const lost = await loseEach(installed, (p) => undoFireTablet(p), isRead, advance);
    expect(lost.length).toBeGreaterThan(20);
    for (const x of lost) {
      if (!x.before.some((c) => c.startsWith('pm uninstall'))) {
        expect(x.error?.message, x.cmd).toMatch(x.before.includes('dumpsys package dev.glassworks.generic_android') ? /^Check the cable, then run Undo again\..*still installed/ : /^Check the cable, then run Undo again\..*couldn't check what's left to undo\. Nothing was removed this time/);
        expect(x.after, x.cmd).toEqual([]);
      } else {
        if (!ASIDE.includes(x.cmd)) expect(x.after, x.cmd).toEqual([]);
        if (x.error) expect(x.error.message, x.cmd).toMatch(/run Undo again to finish\. Glassworks was removed/);
        // the last setting is back, and only removing its saved copy got no answer
        else if (x.before.at(-1) === `settings delete secure ${PREV_SCREENSAVER_KEY}`) expect(x.value, x.cmd).toMatchObject({ restored: expect.arrayContaining(['kso', 'lockscreen-ads', 'stay-awake', 'screensaver']) });
        else expect(x.value, x.cmd).toMatchObject({ left: expect.arrayContaining([expect.objectContaining({ why: ASIDE.includes(x.cmd) ? 'unknown' : 'unconfirmed' })]) });
      }
    }
  });
});

describe('a newer Glassworks on the Fire tablet', () => {
  const APP = 'dev.glassworks.generic_android';
  const OFF = `pm disable-user --user 0 ${FIRE_LAUNCHER_PKG}`, FRONT = 'dumpsys activity activities';
  const make = () => { const p = new FakeFireTablet({ installed: 700 }); p.home = `${FIRE_LAUNCHER_PKG}/.Launcher`; p.fireLauncherBlocksHome = true; return p; };
  const install = (p: FakeAndroid) => installFireTablet(p, { apk: fakeGenericApk(), handoff: false, sleep: async () => {} });

  it.each([undefined, 'off', 'missing'] as const)('stays, and has the screen (it was: %s)', async (state) => {
    const p = withNewer(make(), APP, { version: '1.4.0', state });
    expect(await install(p)).toMatchObject({ keptNewer: '1.4.0', updated: false, home: { state: 'set' } });
    expect(p.cmds.indexOf(OFF)).toBeGreaterThan(p.cmds.lastIndexOf(`pm list packages -e --user 0 ${APP}`));
  });

  it.each(['off', 'missing'] as const)('%s, and Android keeps it that way: Amazon\'s launcher stays on, kept or installed', async (state) => {
    for (const installs of [false, true]) {
      const p = withNewer(make(), APP, { state, stuck: true, installs });
      await expect(install(p)).rejects.toThrow(/^Restart the device, then try again/);
      expect(p.cmds).not.toContain(OFF);
      expect(p.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    }
  });

  it.each([
    ['it goes off meanwhile', (c: string, n: number) => (c === `pm list packages -e --user 0 ${APP}` && n > 1 ? { out: '', code: 0 } : undefined), /^Restart the tablet, then try again.*it isn't turned on.*so it left Amazon's home screen on\.$/],
    ['it isn\'t a home app', (c: string) => (c.endsWith(` -p ${APP}`) ? { out: 'No activity found\n', code: 0 } : undefined), /^Restart the tablet, then try again.*left Amazon's home screen on\.$/],
    ['it never comes to the front', (c: string) => (c === FRONT ? { out: '  mResumedActivity: ActivityRecord{1a2b u0 com.example.other/.Main t3}\n', code: 0 } : undefined), /^Turn the tablet's screen on, then try again.*didn't come to the front.*left Amazon's home screen on\.$/],
    ['the screen is off', (c: string) => (c === FRONT ? { out: '  mResumedActivity: null\n', code: 0 } : undefined), /^Turn the tablet's screen on, then try again.*didn't come to the front/],
    ['it crashes right after', (c: string, n: number) => (c === FRONT && n > 2 ? { out: '  mResumedActivity: null\n', code: 0 } : undefined), /^Turn the tablet's screen on, then try again.*didn't stay in the front/],
    ['it crashes and Android starts it again and again', (c: string, n: number) => (c === FRONT ? { out: `  mResumedActivity: ActivityRecord{${n}c u0 ${APP}/.Main t3}\n`, code: 0 } : undefined), /^Turn the tablet's screen on, then try again.*didn't stay in the front/],
    ['a package that only starts like ours is in front', (c: string) => (c === FRONT ? { out: `  mResumedActivity: ActivityRecord{1a2b u0 ${APP}.other/.Main t3}\n`, code: 0 } : undefined), /didn't come to the front/],
    ['what is in front has no answer', (c: string) => (c === FRONT ? { out: '', code: -1 } : undefined), /^Check the cable, then try again.*left Amazon's home screen on\.$/],
  ] as const)('Amazon\'s launcher never goes off when Glassworks isn\'t proven to open: %s', async (_, answer, text) => {
    const p = make(), run = p.run.bind(p), asked = new Map<string, number>();
    p.run = async (c) => { const n = (asked.get(c) ?? 0) + 1; asked.set(c, n); const r = await run(c); return answer(c, n) ?? r; };
    await expect(install(p)).rejects.toThrow(text);
    expect(p.cmds).not.toContain(OFF);
  });

  it.each(['mResumedActivity: ', 'ResumedActivity: ', 'topResumedActivity='])('a slow start is waited for, as each Android names it (%s), and nothing waits without an end', async (name) => {
    const p = make(), run = p.run.bind(p);
    let looks = 0;
    p.run = async (c) => { const r = await run(c); return c === FRONT ? { out: ++looks < 9 ? `  ${name}null\n` : `  ${name}ActivityRecord{1a2b u0 ${APP}/dev.glassworks.Main t3}\n`, code: 0 } : r; };
    expect((await install(p)).home).toMatchObject({ state: 'set' });
    expect(p.cmds).toContain(OFF);
    expect(p.cmds.some((c) => c.startsWith('am start -W'))).toBe(false); // it can wait for ever
  });
});
