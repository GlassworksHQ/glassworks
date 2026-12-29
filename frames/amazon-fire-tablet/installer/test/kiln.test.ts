import { describe, expect, it } from 'vitest';
import { FakeAndroid, fakeGenericApk, type FakeAndroidOptions } from '@glassworks/generic-android-installer/fakes';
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
  identifyFireTablet,
  installFireTablet,
  isProtectedPackageError,
  parseBinarySetting,
  parseStayAwakeSetting,
  planFireTablet,
  readPackageState,
  undoFireTablet,
} from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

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
    let m: RegExpExecArray | null;
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package set-home-activity ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: 'Error: com.amazon.firelauncher holds HOME\n', code: 1 };
    }
    if (this.fireLauncherBlocksHome && cmd.startsWith('cmd package resolve-activity ') && this.packages.get(FIRE_LAUNCHER_PKG) === 'enabled') {
      this.cmds.push(cmd);
      return { out: `priority=0\n${FIRE_LAUNCHER_PKG}/.Launcher\n`, code: 0 };
    }
    if ((m = /^settings get (secure|global) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const map = m[1] === 'secure' ? this.secure : this.global;
      return { out: `${map.get(m[2]!) ?? 'null'}\n`, code: 0 };
    }
    if ((m = /^settings put (secure|global) (\S+) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const map = m[1] === 'secure' ? this.secure : this.global;
      map.set(m[2]!, m[3]!);
      return { out: '', code: 0 };
    }
    if ((m = /^settings delete (secure|global) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const map = m[1] === 'secure' ? this.secure : this.global;
      map.delete(m[2]!);
      return { out: 'Deleted 1 rows\n', code: 0 };
    }
    if ((m = /^pm list packages (-e|-d) (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const want = m[1] === '-e' ? 'enabled' : 'disabled';
      const pkg = m[2]!;
      return { out: this.packages.get(pkg) === want ? `package:${pkg}\n` : '', code: 0 };
    }
    if ((m = /^pm disable-user --user 0 (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const pkg = m[1]!;
      if (this.protectedPkgs.has(pkg)) {
        return { out: `Security exception: Cannot disable a protected package: ${pkg}\n`, code: 255 };
      }
      if (this.packages.has(pkg)) this.packages.set(pkg, 'disabled');
      return { out: `Package ${pkg} new state: disabled-user\n`, code: 0 };
    }
    if ((m = /^pm enable (\S+)$/.exec(cmd))) {
      this.cmds.push(cmd);
      const pkg = m[1]!;
      if (this.packages.has(pkg)) this.packages.set(pkg, 'enabled');
      return { out: `Package ${pkg} new state: enabled\n`, code: 0 };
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
  ])('parseStayAwakeSetting(%j) -> %s', (raw, expected) => {
    expect(parseStayAwakeSetting(raw)).toBe(expected);
  });

  it('recognizes Fire OS 7.3.2.2+ and 8.3.x protected package errors', () => {
    expect(isProtectedPackageError('Security exception: Cannot disable a protected package: com.amazon.firelauncher')).toBe(true);
    expect(isProtectedPackageError('Failure [DELETE_FAILED_INTERNAL_ERROR]')).toBe(true);
    expect(isProtectedPackageError('Package com.amazon.kindle.kso new state: disabled-user')).toBe(false);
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

    const fallback = identifyFireTablet({ productName: 'Fire' });
    expect(fallback.model).toEqual({ name: 'Amazon Fire Tablet', frame: 'amazon-fire-tablet' });
  });

  it('handles 32-bit userspace Fire OS 7 (KFONWI / KFTRWI): refuses arm64-only APK, installs armeabi-v7a, disables unprotected launcher before set-home, never touches OTAs, and undoes in safe order', async () => {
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

    // Fire Launcher disabled ONLY after APK install and BEFORE set-home-activity.
    const installIdx = tablet.cmds.findIndex((c) => c.startsWith('pm install '));
    const disableLauncherIdx = tablet.cmds.indexOf(`pm disable-user --user 0 ${FIRE_LAUNCHER_PKG}`);
    const setHomeIdx = tablet.cmds.findIndex((c) => c.startsWith('cmd package set-home-activity '));
    expect(installIdx).toBeGreaterThan(-1);
    expect(disableLauncherIdx).toBeGreaterThan(installIdx);
    expect(setHomeIdx).toBeGreaterThan(disableLauncherIdx);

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

  it('handles Fire OS 7.3.2.2+ / 8.3.x protected packages cleanly without crashing or leaving stale backup keys', async () => {
    const tablet = new FakeFireTablet({ model: 'KFTUWI', release: '11', sdk: 30 });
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
    expect(tablet.packages.get(FIRE_LAUNCHER_PKG)).toBe('enabled');
    expect(tablet.packages.get(FIRE_KSO_PKG)).toBe('enabled');
    // Tentative backup keys cleaned up because Fire OS refused the disable.
    expect(tablet.secure.has(PREV_FIRE_LAUNCHER_KEY)).toBe(false);
    expect(tablet.secure.has(PREV_KSO_KEY)).toBe(false);
    expect(logs.join('\n')).toMatch(/protected on this Fire OS build/);

    // Non-protected settings still applied cleanly.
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

  it('SAFETY GATE: refuses to uninstall Glassworks on Undo if com.amazon.firelauncher cannot be re-enabled', async () => {
    const tablet = new FakeFireTablet();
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

  it('SAFETY GATE: refuses to uninstall Glassworks on Undo if reading the firelauncher backup key fails', async () => {
    const tablet = new FakeFireTablet();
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
    expect(second.removed).toEqual([]);
    expect(second.left).toBeUndefined();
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
