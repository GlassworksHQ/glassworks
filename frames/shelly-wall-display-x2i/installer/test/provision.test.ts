import { describe, expect, it, vi } from 'vitest';
import { HOME, PKG, VENDOR_APPS } from '../src/app';
import { code } from '../src/kiln';
import { provision, unprovision } from '../src/provision';
import { FakeX2iAndroid } from './fakes';

const APK = new TextEncoder().encode('glassworks-x2i');

describe('x2i provision & unprovision', () => {
  it('installs Glassworks, disables Shelly apps, sets Device Owner and HOME, and restores cleanly on Undo', async () => {
    const panel = new FakeX2iAndroid();
    await provision(panel, { apk: APK, locale: 'en-US', timezone: 'UTC', clock24: true });
    expect(panel.installed.has(PKG)).toBe(true);
    expect(panel.deviceOwner).toBe(true);
    expect(panel.home).toBe(HOME);
    for (const pkg of VENDOR_APPS) expect(panel.disabled.has(pkg)).toBe(true);

    const out = await unprovision(panel, () => {}, async () => {});
    expect(out.app).toBe('removed');
    expect(panel.installed.has(PKG)).toBe(false);
    expect(panel.disabled.size).toBe(0);
    expect(panel.vendorDeviceOwner).toBe(true);
  });

  it('kiln giveBack reboots straight into RockUSB Loader after removing Glassworks', async () => {
    const panel = new FakeX2iAndroid();
    await provision(panel, { apk: APK });
    const reboot = vi.fn(async () => {});
    const r = await code.giveBack(Object.assign(panel, { rebootToLoader: reboot }), () => {});
    expect(r).toMatchObject({ app: 'removed', inRecovery: true });
    expect(reboot).toHaveBeenCalledTimes(1);
  });
});
