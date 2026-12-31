import { withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { HOME, PKG, VENDOR_APPS } from '../src/app';
import { code } from '../src/kiln';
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

  it('kiln giveBack queues detached graceful svc power reboot loader atomically with pm enable', async () => {
    const panel = new FakeX1iAndroid({ stargateKillsAdb: true });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await code.giveBack(panel, () => {});
    expect(res).toMatchObject({ app: 'removed', inRecovery: true });
    expect(panel.loaderRebootQueued).toBe(true);
    expect(panel.vendorDeviceOwner).toBe(true);
    expect(panel.disabled.size).toBe(0);
  });

  it('after a restore that skipped Remove Glassworks, installing again and a full Undo bring Stargate back', async () => {
    const panel = new FakeX1iAndroid({ stargateKillsAdb: true });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    // the restore put stock boot back and nothing else: Stargate stays off, Glassworks stays installed and Device Owner
    expect(panel.disabled.has('cloud.shelly.stargate')).toBe(true);
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    expect(panel.home).toBe(HOME);
    expect(await code.giveBack(panel, () => {})).toMatchObject({ app: 'removed', inRecovery: true });
    expect(panel.disabled.size).toBe(0);
    expect(panel.vendorDeviceOwner).toBe(true);
    expect(panel.installed.has(PKG)).toBe(false);
  });

  it('retrying Undo after a partial failure (app already uninstalled, enable disconnected) reaches Loader', async () => {
    const base = new FakeX1iAndroid();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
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
    expect(base.loaderRebootQueued).toBe(false);
    const retry = await code.giveBack(flaky, () => {});
    expect(retry).toMatchObject({ app: 'removed', inRecovery: true });
    expect(base.loaderRebootQueued).toBe(true);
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
    const res = await code.giveBack(panel, () => {});
    expect(res.app).toBe('running');
    expect((res as { inRecovery?: boolean }).inRecovery).toBeUndefined();
    expect(base.loaderRebootQueued).toBe(false);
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

describe('Undo and a lost connection', () => {
  it.each([
    ['adb ended without an exit code', { out: '', code: -1 }],
    ['Android\'s package manager was away', { out: 'Error: Could not access the Package Manager.  Is the system running?\n', code: 1 }],
  ])('never takes it for a removed app: %s', async (_, answer) => {
    const panel = new FakeX1iAndroid();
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
  const panel = withNewer(new FakeX1iAndroid(), PKG);
  panel.installed.add(PKG);
  expect(await provision(panel, { apk: new Uint8Array([1, 2, 3]) })).toMatchObject({ keptNewer: '9.9.9' });
  expect(panel.home).toBe(HOME);
  expect(panel.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});
