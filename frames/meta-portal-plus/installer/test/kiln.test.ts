// Meta Portal+ installer tests: accepts cipher/ohana, redirects 8"/10" Portals to /meta-portal,
// refuses Portal Go/TV with zero writes, and verifies shared Home-save + READ_LOGS + Undo flow.
import { describe, expect, it } from 'vitest';
import { GENERIC, OwnFrameRefused, planInstall } from '@glassworks/generic-android-installer';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { Refused } from '@glassworks/kiln-core';
import { PREV_HOME_KEY, installMetaPortalPlus, planMetaPortalPlus, undoMetaPortal } from '../src/index';
import { kilnFrame } from '../src/kiln';
import { STOCK_PORTAL_HOME, SimMetaPortalPlus, kilnSim } from '../src/sim';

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

describe('Meta Portal+ guard and redirect', () => {
  it.each([
    ['Portal+ 14" 2nd gen (cipher)', { productDevice: 'cipher', model: 'Portal+', sdk: 29, release: '10' }, 'Meta Portal+ (14", 2nd gen)'],
    ['Portal+ 15.6" 1st gen (ohana)', { productDevice: 'ohana', model: 'Portal Plus', sdk: 28, release: '9' }, 'Meta Portal+ (15.6", 1st gen)'],
  ])('accepts %s', async (_label, opts, expectedName) => {
    const dev = new SimMetaPortalPlus(opts);
    const plan = await planMetaPortalPlus(dev, portalApk());
    expect(plan.identified.model?.name).toBe(expectedName);
    expect(plan.identified.model?.frame).toBe('meta-portal-plus');
    expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
  });

  it('redirects 8" Mini and 10" Portals to /meta-portal with zero writes', async () => {
    for (const [productDevice, model] of [['omni', 'Portal'], ['atlas', 'Portal Mini']] as const) {
      const dev = new SimMetaPortalPlus({ productDevice, model, sdk: 29, release: '10' });
      const err = await planMetaPortalPlus(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame: 'meta-portal', route: '/meta-portal' });
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it('refuses Portal Go and Portal TV with zero writes', async () => {
    for (const [productDevice, model] of [['terry', 'Portal Go'], ['ripley', 'Portal TV']] as const) {
      const dev = new SimMetaPortalPlus({ productDevice, model, sdk: 29, release: '10' });
      await expect(planMetaPortalPlus(dev, portalApk())).rejects.toThrow(Refused);
      expect(dev.cmds.filter((c) => WRITES.test(c))).toEqual([]);
    }
  });

  it('generic /android redirects Portal+ devices to /meta-portal-plus', async () => {
    for (const [productDevice, model] of [['cipher', 'Portal+'], ['ohana', 'Portal Plus']] as const) {
      const dev = new FakeAndroid({ productDevice, model, sdk: 29, release: '10', hardware: 'qcom' });
      const err = await planInstall(dev, portalApk()).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(OwnFrameRefused);
      expect((err as OwnFrameRefused).own).toMatchObject({ frame: 'meta-portal-plus', route: '/meta-portal-plus' });
    }
  });
});

describe('Meta Portal+ install and undo', () => {
  it('saves Home, grants READ_LOGS without -g/camera/admin, and restores cleanly on Undo', async () => {
    const dev = new SimMetaPortalPlus();
    const res = await installMetaPortalPlus(dev, { apk: portalApk(), sleep: noSleep, handoff: false });
    expect(res.home.state).toBe('set');
    expect(res.grants.find((g) => g.what === 'presence')?.result).toBe('granted');
    expect(res.grants.some((g) => g.what === 'camera' || g.what === 'device-admin')).toBe(false);
    expect(dev.secure.get(PREV_HOME_KEY)).toBe(STOCK_PORTAL_HOME);

    const undone = await undoMetaPortal(dev, { sleep: noSleep });
    expect(undone.removed.map((a) => a.package)).toEqual([GENERIC.package]);
    expect(dev.home).toBe(STOCK_PORTAL_HOME);
    expect(dev.secure.has(PREV_HOME_KEY)).toBe(false);
  });

  it('declares USB-only prepared flow metadata', () => {
    expect(kilnFrame.id).toBe('meta-portal-plus');
    expect(kilnFrame.onDevice).toBeUndefined();
    expect(kilnFrame.prepared?.allowPrompt).toBe(true);
    expect(kilnSim.demo('done', { fast: true }).known).toBe(true);
  });
});
