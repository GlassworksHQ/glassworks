import { describe, expect, it } from 'vitest';
import { HOME, PKG, VENDOR_APPS } from '../src/app';
import { provision, unprovision } from '../src/provision';
import { FakeX1iAndroid } from './fakes';

describe('X1i provision & unprovision', () => {
  it('installs Glassworks, sets Device Owner + HOME, and disables Stargate', async () => {
    const panel = new FakeX1iAndroid();
    const res = await provision(panel, { apk: new Uint8Array([1, 2, 3]), clock24: true });
    expect(panel.installed.has(PKG)).toBe(true);
    expect(panel.deviceOwner).toBe(true);
    expect(panel.home).toBe(HOME);
    for (const v of VENDOR_APPS) expect(panel.disabled.has(v)).toBe(true);
    expect(res).toEqual({});
  });

  it('unprovision removes Glassworks first and restores Stargate + Device Owner last', async () => {
    const panel = new FakeX1iAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await unprovision(panel);
    expect(res.app).toBe('removed');
    expect(panel.installed.has(PKG)).toBe(false);
    expect(panel.disabled.size).toBe(0);
    expect(panel.vendorDeviceOwner).toBe(true);
  });

  it('unprovision reports running if uninstall and disable both fail', async () => {
    const base = new FakeX1iAndroid();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const panel = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (cmd.startsWith('pm uninstall ')) return { out: 'Failure\n', code: 1 };
        if (cmd.startsWith('pm disable-user ')) return { out: 'Error: failed\n', code: 1 };
        return base.run(cmd);
      },
    };
    const res = await unprovision(panel);
    expect(res.app).toBe('running');
  });

  it('unprovision throws on USB disconnect before vendor apps are re-enabled', async () => {
    const base = new FakeX1iAndroid();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const panel = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (cmd.startsWith('pm enable ')) throw new Error('USB disconnected');
        return base.run(cmd);
      },
    };
    await expect(unprovision(panel)).rejects.toThrow('USB disconnected');
  });
});
