// Meta Portal Go installer tests: accepts terry (API 29, arm64-v8a), redirects corded Portals
// and Portal+ to their own frames, keeps Portal TV excluded with zero writes, verifies Home-save,
// READ_LOGS, untouched battery/power/system settings, and strict Undo restoration.
import { describe, expect, it } from 'vitest';
import { GENERIC, OwnFrameRefused, planInstall } from '@glassworks/generic-android-installer';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { Refused } from '@glassworks/kiln-core';
import { PREV_HOME_KEY, identifyMetaPortalGo, installMetaPortalGo, planMetaPortalGo, undoMetaPortalGo } from '../src/index';
import { kilnFrame } from '../src/kiln';
import { STOCK_PORTAL_HOME, SimMetaPortalGo, kilnSim } from '../src/sim';

const noSleep = async () => {};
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

describe('Meta Portal Go guard and redirects (zero writes on refusal)', () => {
  it.each([
    ['Portal Go (terry, model Portal Go)', { productDevice: 'terry', model: 'Portal Go', sdk: 29, release: '10' }],
    ['Portal Go (terry, model Portal)', { productDevice: 'terry', model: 'Portal', sdk: 29, release: '10' }],
  ])('accepts %s', async (_label, opts) => {
    const dev = new SimMetaPortalGo(opts);
    const plan = await planMetaPortalGo(dev, portalApk());
    expect(plan.identified.model?.name).toBe('Meta Portal Go (10", battery)');
    expect(plan.identified.model?.frame).toBe('meta-portal-go');
    expect(plan.identified.tested).toBe(false);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('redirects corded Portals and Portal+ to their own frames with zero writes', async () => {
    for (const [productDevice, model, frame, route] of [
      ['omni', 'Portal', 'meta-portal', '/meta-portal'],
      ['atlas', 'Portal Mini', 'meta-portal', '/meta-portal'],
      ['aloha', 'Portal', 'meta-portal', '/meta-portal'],
      ['cipher', 'Portal+', 'meta-portal-plus', '/meta-portal-plus'],
      ['ohana', 'Portal Plus', 'meta-portal-plus', '/meta-portal-plus'],
    ] as const) {
      const dev = new SimMetaPortalGo({ productDevice, model, sdk: 29, release: '10' });
      const err = await planMetaPortalGo(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame, route });
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it.each([
    ['Portal TV (ripley, HDMI box)', { productDevice: 'ripley', model: 'Portal TV', sdk: 29, release: '10' }, /Portal TV/],
    ['wrong API on terry (API 28)', { productDevice: 'terry', model: 'Portal Go', sdk: 28, release: '9' }, /API 29/],
    ['wrong API on terry (API 30)', { productDevice: 'terry', model: 'Portal Go', sdk: 30, release: '11' }, /API 29/],
    ['wrong ABI (32-bit only)', { productDevice: 'terry', model: 'Portal Go', sdk: 29, release: '10', abilist: 'armeabi-v7a,armeabi' }, /arm64-v8a/],
    ['mismatched model on terry (Portal+)', { productDevice: 'terry', model: 'Portal+', sdk: 29, release: '10' }, /not a supported Meta Portal/],
    ['non-Portal model on terry', { productDevice: 'terry', model: 'Generic Tab', sdk: 29, release: '10' }, /not a supported Meta Portal/],
    ['non-terry device claiming Portal Go', { productDevice: 'tangorpro', model: 'Portal Go', sdk: 29, release: '10' }, /not a supported Meta Portal/],
  ])('refuses %s with zero writes', async (_label, opts, match) => {
    const dev = new SimMetaPortalGo(opts);
    await expect(planMetaPortalGo(dev, portalApk())).rejects.toThrow(Refused);
    await expect(installMetaPortalGo(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow(match);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('generic /android redirects Portal Go (terry) to /meta-portal-go', async () => {
    for (const model of ['Portal Go', 'Portal'] as const) {
      const dev = new FakeAndroid({ productDevice: 'terry', model, sdk: 29, release: '10', hardware: 'qcom' });
      const err = await planInstall(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame: 'meta-portal-go', route: '/meta-portal-go' });
    }
  });
});

describe('Meta Portal Go install safeguards and undo', () => {
  it('saves Home, grants READ_LOGS without -g/camera/admin, leaves battery/power/Meta packages untouched, and restores cleanly on Undo', async () => {
    const dev = new SimMetaPortalGo();
    const res = await installMetaPortalGo(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(res.home).toEqual({ how: 'set-home-activity', state: 'set', home: GENERIC.home });
    expect(res.grants.find((g) => g.what === 'presence')?.result).toBe('granted');
    expect(res.grants.some((g) => g.what === 'camera' || g.what === 'device-admin')).toBe(false);
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.admins.size).toBe(0);

    // No -g, no camera, no device admin, no chooser, no package disabling, no verifier/screensaver/battery/power overrides.
    expect(dev.cmds.some((c) => c.includes('pm install -r -g'))).toBe(false);
    expect(dev.cmds.some((c) => c.includes('android.permission.CAMERA'))).toBe(false);
    expect(dev.cmds.some((c) => c.startsWith('dpm '))).toBe(false);
    expect(dev.cmds).not.toContain('am start -a android.intent.action.MAIN -c android.intent.category.HOME');
    expect(dev.cmds.some((c) => /pm disable|package_verifier|screensaver_enabled|stay_on_while_plugged_in|deviceidle|low_power/.test(c))).toBe(false);

    // Reinstall preserves the original saved Meta Home without overwriting it.
    dev.cmds = [];
    const second = await installMetaPortalGo(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(second.home.state).toBe('set');
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);
    expect(dev.cmds.some((c) => c.startsWith(`settings put secure ${PREV_HOME_KEY}`))).toBe(false);

    // Undo restores Meta Home first, removes Glassworks, confirms gone, and clears saved Home key.
    dev.cmds = [];
    const undone = await undoMetaPortalGo(dev, { sleep: noSleep });
    expect(undone.removed.map((a) => a.package)).toEqual([GENERIC.package]);
    expect(dev.home).toBe(STOCK_PORTAL_HOME);
    expect(dev.installed).toBeUndefined();
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);
    const restoreIdx = dev.cmds.indexOf(`cmd package set-home-activity ${STOCK_PORTAL_HOME}`);
    const uninstallIdx = dev.cmds.indexOf(`pm uninstall ${GENERIC.package}`);
    expect(restoreIdx).toBeGreaterThanOrEqual(0);
    expect(uninstallIdx).toBeGreaterThan(restoreIdx);
  });

  it('undo refuses Portal TV and non-Portals, and redirects corded Portals and Portal+ with zero writes', async () => {
    for (const [opts, match] of [
      [{ productDevice: 'ripley', model: 'Portal TV', sdk: 29, release: '10' }, /Portal TV/],
      [{ productDevice: 'tangorpro', model: 'Pixel Tablet', sdk: 29, release: '10' }, /not a supported Meta Portal/],
      [{ productDevice: 'terry', model: 'Portal Go', sdk: 30, release: '11' }, /API 29/],
    ] as const) {
      const dev = new SimMetaPortalGo({ ...opts, installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
      await expect(undoMetaPortalGo(dev, { sleep: noSleep })).rejects.toThrow(Refused);
      await expect(undoMetaPortalGo(dev, { sleep: noSleep })).rejects.toThrow(match);
      expect(dev.installed).toBe(700);
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }

    for (const [productDevice, model, frame, route] of [
      ['omni', 'Portal', 'meta-portal', '/meta-portal'],
      ['atlas', 'Portal Mini', 'meta-portal', '/meta-portal'],
      ['cipher', 'Portal+', 'meta-portal-plus', '/meta-portal-plus'],
    ] as const) {
      const dev = new SimMetaPortalGo({ productDevice, model, sdk: 29, release: '10', installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]] });
      const err = await undoMetaPortalGo(dev, { sleep: noSleep }).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame, route });
      expect(dev.installed).toBe(700);
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it('undo refuses to remove the last Home when saved Home is missing and Glassworks is the only confirmed Home', async () => {
    const dev = new SimMetaPortalGo({ installed: 700, otherHomes: [] });
    await expect(undoMetaPortalGo(dev, { sleep: noSleep })).rejects.toThrow(Refused);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('does not save Android’s temporary FallbackHome as the Portal Go launcher', async () => {
    const dev = new SimMetaPortalGo({ stockHome: 'com.android.settings/.FallbackHome' });
    await expect(installMetaPortalGo(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow(Refused);
    expect(dev.cmds.filter(c => WRITES.test(c))).toEqual([]);
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);
    expect(dev.cmds.some((c) => c.startsWith('cmd package set-home-activity'))).toBe(false);
  });

  it('keeps Glassworks when the saved launcher is Android’s temporary FallbackHome', async () => {
    const dev = new SimMetaPortalGo({ installed: 700, secure: [[PREV_HOME_KEY, 'com.android.settings/.FallbackHome']] });
    await expect(undoMetaPortalGo(dev, { sleep: noSleep })).rejects.toThrow(/not a valid stock Home/);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('keeps Glassworks when the launcher query fails and Android only resolves FallbackHome', async () => {
    const dev = new SimMetaPortalGo({ installed: 700, failQueryHomes: true, otherHomes: [] });
    dev.home = 'com.android.settings/com.android.settings.FallbackHome';
    await expect(undoMetaPortalGo(dev, { sleep: noSleep })).rejects.toThrow(Refused);
    expect(dev.installed).toBe(700);
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('leaves Meta Home untouched when Android Settings does not resolve', async () => {
    const dev = new SimMetaPortalGo({ settingsComponent: null });
    await expect(installMetaPortalGo(dev, { apk: portalApk(), sleep: noSleep, handoff: false })).rejects.toThrow(Refused);
    expect(dev.cmds.filter(c => WRITES.test(c))).toEqual([]);
    expect(dev.cmds.some((c) => c.startsWith('cmd package set-home-activity'))).toBe(false);
  });

  it('declares USB-only prepared flow metadata with rubber-cover USB-C guidance and unverified tested=false', () => {
    expect(kilnFrame.id).toBe('meta-portal-go');
    expect(kilnFrame.onDevice).toBeUndefined();
    expect(kilnFrame.prepared?.allowPrompt).toBe(true);
    expect(kilnFrame.prepared?.walkthrough?.handleCover?.detail).toMatch(/rubber cover/i);
    expect(kilnFrame.prepared?.walkthrough?.offline).toMatch(/Apps → Glassworks → Uninstall/);
    expect(kilnFrame.silent(undefined, '10')?.word).toBe('Update over USB');
    expect(identifyMetaPortalGo().tested).toBe(false);
    expect(kilnFrame.identifyUsb({ vendorId: 0x2ec6, productName: 'Portal Go' }).tested).toBe(false);
    expect(kilnSim.demo('done', { fast: true }).known).toBe(true);
  });
});
