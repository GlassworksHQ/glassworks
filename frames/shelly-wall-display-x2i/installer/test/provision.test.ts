import { withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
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

  it('kiln giveBack queues detached graceful svc power reboot loader atomically with pm enable', async () => {
    const panel = new FakeX2iAndroid();
    await provision(panel, { apk: APK });
    const r = await code.giveBack(panel, () => {});
    expect(r).toMatchObject({ app: 'removed', inRecovery: true });
    expect(panel.loaderRebootQueued).toBe(true);
    expect(panel.vendorDeviceOwner).toBe(true);
    expect(panel.disabled.size).toBe(0);
  });

  it('kiln giveBack also queues Loader reboot when Glassworks is disabled (uninstall refused)', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const panel: PanelShell = {
      push: () => Promise.resolve(),
      run: async (cmd) => (cmd.startsWith('pm uninstall ') ? { out: 'Failure\n', code: 1 } : base.run(cmd)),
    };
    const r = await code.giveBack(panel, () => {});
    expect(r).toMatchObject({ app: 'disabled', inRecovery: true });
    expect(base.loaderRebootQueued).toBe(true);
  });

  it('kiln giveBack still reaches Loader even if Stargate kills ADB immediately after pm enable', async () => {
    const base = new FakeX2iAndroid({ stargateKillsAdb: true });
    await provision(base, { apk: APK });
    const out = await unprovision(base, () => {}, async () => {}, 25);
    expect(out.app).toBe('removed');
    expect(out.adbDropped).toBe(true);

    const base2 = new FakeX2iAndroid({ stargateKillsAdb: true });
    await provision(base2, { apk: APK });
    const r = await code.giveBack(base2, () => {});
    expect(r).toMatchObject({ app: 'removed', inRecovery: true });
    expect(base2.loaderRebootQueued).toBe(true);
    expect(base2.adbOff).toBe(true);
  });

  it('after a restore that skipped Remove Glassworks, installing again and a full Undo bring Stargate back', async () => {
    const panel = new FakeX2iAndroid({ stargateKillsAdb: true });
    await provision(panel, { apk: APK });
    // the restore put stock boot back and nothing else: Stargate stays off, Glassworks stays installed and Device Owner
    expect(panel.disabled.has('cloud.shelly.stargate')).toBe(true);
    await provision(panel, { apk: APK });
    expect(panel.home).toBe(HOME);
    expect(await code.giveBack(panel, () => {})).toMatchObject({ app: 'removed', inRecovery: true });
    expect(panel.disabled.size).toBe(0);
    expect(panel.vendorDeviceOwner).toBe(true);
    expect(panel.installed.has(PKG)).toBe(false);
  });

  it('retrying Undo after a partial failure (app already uninstalled, enable disconnected) reaches Loader', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    let failEnable = true;
    const flaky: PanelShell = {
      push: () => Promise.resolve(),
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
    expect(base.loaderRebootQueued).toBe(false);

    const retry = await code.giveBack(flaky, () => {});
    expect(retry).toMatchObject({ app: 'removed', inRecovery: true });
    expect(base.loaderRebootQueued).toBe(true);
  });

  it('unprovision reports running and skips Loader reboot when both uninstall and disable fail', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const panel: PanelShell = {
      push: () => Promise.resolve(),
      run: async (cmd) => {
        if (cmd.startsWith('pm uninstall ')) return { out: 'Failure\n', code: 1 };
        if (cmd.startsWith('pm disable-user ')) return { out: 'Error: failed\n', code: 1 };
        return base.run(cmd);
      },
    };
    const r = await code.giveBack(panel, () => {});
    expect(r.app).toBe('running');
    expect((r as { inRecovery?: boolean }).inRecovery).toBeUndefined();
    expect(base.loaderRebootQueued).toBe(false);
  });

  it('throws when pm enable cloud.shelly.stargate times out without confirming Stargate started', async () => {
    const base = new FakeX2iAndroid();
    await provision(base, { apk: APK });
    const hung: PanelShell = {
      push: () => Promise.resolve(),
      run: async (cmd) => (cmd.startsWith('pm enable cloud.shelly.stargate') ? new Promise(() => {}) : base.run(cmd)),
    };
    await expect(unprovision(hung, () => {}, async () => {}, 25)).rejects.toThrow(/Timed out waiting to re-enable/);
    await expect(unprovision(hung, () => {}, async () => {}, 25, { rebootToLoader: true })).rejects.toThrow(/Timed out waiting to re-enable/);
  });
});

describe('Undo and a lost connection', () => {
  it.each([
    ['adb ended without an exit code', { out: '', code: -1 }],
    ['Android\'s package manager was away', { out: 'Error: Could not access the Package Manager.  Is the system running?\n', code: 1 }],
  ])('never takes it for a removed app: %s', async (_, answer) => {
    const panel = new FakeX2iAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const off = new Set(panel.disabled);
    const run = panel.run.bind(panel);
    panel.run = async (cmd: string) => (/^pm (uninstall|path) /.test(cmd) ? answer : run(cmd));
    await expect(unprovision(panel, () => {}, async () => {}, undefined, { rebootToLoader: true })).rejects.toThrow(/Could not check whether .* is still installed/);
    expect(panel.disabled).toEqual(off);
    expect(panel.loaderRebootQueued).toBe(false);
  });
});

it('a newer Glassworks stays, with its settings, and set-up goes on with it', async () => {
  const panel = withNewer(new FakeX2iAndroid(), PKG);
  panel.installed.add(PKG);
  expect(await provision(panel, { apk: new Uint8Array([1, 2, 3]) })).toMatchObject({ keptNewer: '9.9.9' });
  expect(panel.home).toBe(HOME);
  expect(panel.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});
