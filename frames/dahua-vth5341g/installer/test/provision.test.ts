import { withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
import { HOME, PKG, VENDOR_APPS } from '../src/app';
import { provision, unprovision } from '../src/provision';
import { FakeVthAndroid } from './fakes';

describe('Dahua VTH5341G-W provisioning & Undo', () => {
  it('installs Glassworks, disables all 22 Dahua apps, and sets Device Owner + HOME', async () => {
    const panel = new FakeVthAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]), timezone: 'Europe/Madrid' });
    expect(panel.installed.has(PKG)).toBe(true);
    expect(panel.deviceOwner).toBe(true);
    expect(panel.home).toBe(HOME);
    for (const pkg of VENDOR_APPS) expect(panel.disabled.has(pkg)).toBe(true);
  });

  it('unprovisions cleanly: removes Glassworks, deletes Magisk debloat module, re-enables Dahua apps, and queues Loader reboot', async () => {
    const panel = new FakeVthAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await unprovision(panel, () => {}, async () => {}, 5000, { rebootToLoader: true });
    expect(res.app).toBe('removed');
    expect(res.inRecovery).toBe(true);
    expect(panel.installed.has(PKG)).toBe(false);
    expect(panel.debloatModulePresent).toBe(false);
    expect(panel.loaderRebootQueued).toBe(true);
    for (const pkg of VENDOR_APPS) expect(panel.disabled.has(pkg)).toBe(false);
  });

  it('does not claim recovery mode when the loader reboot command fails', async () => {
    const panel = new FakeVthAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const origRun = panel.run.bind(panel);
    panel.run = async (cmd: string) => {
      if (cmd.includes('reboot loader')) return { out: 'Permission denied', code: 1 };
      return origRun(cmd);
    };
    const res = await unprovision(panel, () => {}, async () => {}, 5000, { rebootToLoader: true });
    expect(res.app).toBe('removed');
    expect(res.inRecovery).toBeUndefined();
    expect(panel.loaderRebootQueued).toBe(false);
  });

  it('treats Magisk-masked Dahua packages (Unknown package) cleanly during Undo', async () => {
    const panel = new FakeVthAndroid();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const origRun = panel.run.bind(panel);
    panel.run = async (cmd: string) => {
      if (cmd.startsWith('pm enable ')) {
        return { out: `Error: java.lang.IllegalArgumentException: Unknown package: ${cmd.slice('pm enable '.length)}`, code: 1 };
      }
      return origRun(cmd);
    };
    const details: string[] = [];
    const res = await unprovision(panel, (_step, detail) => { if (detail) details.push(detail); }, async () => {}, 5000, { rebootToLoader: true });
    expect(res.app).toBe('removed');
    expect(res.inRecovery).toBe(true);
    expect(panel.debloatModulePresent).toBe(false);
    expect(details.some((d) => d.includes('masked'))).toBe(true);
    expect(details.some((d) => d.includes('skip/err'))).toBe(false);
  });
});

describe('Undo and a lost connection', () => {
  it.each([
    ['adb ended without an exit code', { out: '', code: -1 }],
    ['Android\'s package manager was away', { out: 'Error: Could not access the Package Manager.  Is the system running?\n', code: 1 }],
  ])('never takes it for a removed app: %s', async (_, answer) => {
    const panel = new FakeVthAndroid();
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
  const panel = withNewer(new FakeVthAndroid(), PKG);
  panel.installed.add(PKG);
  expect(await provision(panel, { apk: new Uint8Array([1, 2, 3]) })).toMatchObject({ keptNewer: '9.9.9' });
  expect(panel.home).toBe(HOME);
  expect(panel.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});
