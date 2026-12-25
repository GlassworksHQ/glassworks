import { describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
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
    expect(out.adbDropped).toBeUndefined();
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

  it('kiln giveBack also reboots into Loader when Glassworks is disabled (uninstall refused)', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const reboot = vi.fn(async () => {});
    const panel: PanelShell = {
      push: () => Promise.resolve(),
      rebootToLoader: reboot,
      run: async (cmd) => (cmd.startsWith('pm uninstall ') ? { out: 'Failure\n', code: 1 } : base.run(cmd)),
    };
    const r = await code.giveBack(panel, () => {});
    expect(r).toMatchObject({ app: 'disabled', inRecovery: true });
    expect(reboot).toHaveBeenCalledTimes(1);
  });

  it('kiln giveBack does not claim inRecovery when Stargate drops ADB before rebootToLoader', async () => {
    const base = new FakeX2iAndroid({ stargateKillsAdb: true });
    await provision(base, { apk: APK });
    const out = await unprovision(base, () => {}, async () => {}, 25);
    expect(out.app).toBe('removed');
    expect(out.adbDropped).toBe(true);

    const base2 = new FakeX2iAndroid({ stargateKillsAdb: true });
    await provision(base2, { apk: APK });
    const reboot = vi.fn(async () => {});
    // Exercise giveBack with fake timers so the 15 s Stargate timeout settles immediately.
    vi.useFakeTimers();
    try {
      const pending = code.giveBack(Object.assign(base2, { rebootToLoader: reboot }), () => {});
      await vi.advanceTimersByTimeAsync(16_000);
      const r = await pending;
      expect(r.app).toBe('removed');
      expect((r as { inRecovery?: boolean }).inRecovery).toBeUndefined();
      expect(reboot).not.toHaveBeenCalled();
    } finally {
      vi.useRealTimers();
    }
  });

  it('retrying Undo after a partial failure (app already uninstalled, enable disconnected) reaches Loader', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    let failEnable = true;
    const reboot = vi.fn(async () => {});
    const flaky: PanelShell = {
      push: () => Promise.resolve(),
      rebootToLoader: reboot,
      run: async (cmd) => {
        if (failEnable && cmd.startsWith('pm enable ')) {
          failEnable = false;
          throw new Error('USB disconnected');
        }
        return base.run(cmd);
      },
    };
    await expect(code.giveBack(flaky, () => {})).rejects.toThrow('USB disconnected');
    expect(base.installed.has(PKG)).toBe(false);
    expect(reboot).not.toHaveBeenCalled();

    const retry = await code.giveBack(flaky, () => {});
    expect(retry).toMatchObject({ app: 'removed', inRecovery: true });
    expect(reboot).toHaveBeenCalledTimes(1);
  });

  it('unprovision reports running and skips Loader reboot when both uninstall and disable fail', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const reboot = vi.fn(async () => {});
    const panel: PanelShell = {
      push: () => Promise.resolve(),
      rebootToLoader: reboot,
      run: async (cmd) => {
        if (cmd.startsWith('pm uninstall ')) return { out: 'Failure\n', code: 1 };
        if (cmd.startsWith('pm disable-user ')) return { out: 'Error: failed\n', code: 1 };
        return base.run(cmd);
      },
    };
    const r = await code.giveBack(panel, () => {});
    expect(r.app).toBe('running');
    expect((r as { inRecovery?: boolean }).inRecovery).toBeUndefined();
    expect(reboot).not.toHaveBeenCalled();
  });

  it('throws when pm enable cloud.shelly.stargate times out without confirming Stargate started', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const hung: PanelShell = {
      push: () => Promise.resolve(),
      run: async (cmd) => (cmd === 'pm enable cloud.shelly.stargate' ? new Promise(() => {}) : base.run(cmd)),
    };
    await expect(unprovision(hung, () => {}, async () => {}, 25)).rejects.toThrow(/Timed out waiting to re-enable/);
  });

  it('giveBack does not claim inRecovery when rebootToLoader is refused by adbd', async () => {
    const panel = new FakeX2iAndroid();
    await provision(panel, { apk: APK });
    const reboot = vi.fn(async () => { throw new Error('Socket open failed'); });
    const r = await code.giveBack(Object.assign(panel, { rebootToLoader: reboot }), () => {});
    expect(r.app).toBe('removed');
    expect((r as { inRecovery?: boolean }).inRecovery).toBeUndefined();
    expect(reboot).toHaveBeenCalledTimes(1);
  });
});
