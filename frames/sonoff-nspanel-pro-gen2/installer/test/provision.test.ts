import { readFileSync } from 'node:fs';
import { fakeApk, signedBy, withNewer } from '@glassworks/app-adb/fakes';
import { describe, expect, it } from 'vitest';
import { HOME, HOME_HOLD, PKG, VENDOR_APPS } from '../src/app';
import { provision, unprovision } from '../src/provision';
import { FakeGen2Android } from './fakes';

describe('Gen 2 provision & unprovision', () => {
  it('installs Glassworks, sets Device Owner + HOME, disables eWeLink, and clears HOME_HOLD', async () => {
    const panel = new FakeGen2Android();
    panel.homeHold = true;
    const res = await provision(panel, { apk: new Uint8Array([1, 2, 3]), clock24: true });
    expect(panel.installed.has(PKG)).toBe(true);
    expect(panel.deviceOwner).toBe(true);
    expect(panel.home).toBe(HOME);
    expect(panel.homeHold).toBe(false);
    for (const v of VENDOR_APPS) expect(panel.disabled.has(v)).toBe(true);
    expect(res).toEqual({});
  });

  it('keeps HOME_HOLD set when provision fails before setting home', async () => {
    const base = new FakeGen2Android({ deviceOwnerFails: 'Error: Not allowed\n', activeAdminFails: 'Error: denied\n' });
    await expect(provision(base, { apk: new Uint8Array([1, 2, 3]) })).rejects.toThrow('could not obtain device admin');
    expect(base.homeHold).toBe(true);
  });

  it('falls back to active admin when set-device-owner fails', async () => {
    const panel = new FakeGen2Android({ deviceOwnerFails: 'Error: Not allowed\n' });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    expect(panel.deviceOwner).toBe(false);
    expect(panel.admin).toBe(true);
    expect(panel.home).toBe(HOME);
  });

  it('unprovision removes Glassworks, sets HOME_HOLD, and re-enables eWeLink', async () => {
    const panel = new FakeGen2Android();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await unprovision(panel);
    expect(res).toMatchObject({ app: 'removed', launcher: 'enabled' });
    expect(panel.installed.has(PKG)).toBe(false);
    expect(panel.homeHold).toBe(true);
    expect(panel.disabled.size).toBe(0);
  });

  it('unprovision handles adb going quiet when eWeLink disables USB debugging on enable', async () => {
    const panel = new FakeGen2Android({ ewelinkKillsAdb: true });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await unprovision(panel, () => {}, async () => {}, 25);
    expect(res).toMatchObject({ app: 'removed', launcher: 'unconfirmed' });
    expect(res.note).not.toContain('is ready');
    expect(panel.disabled.size).toBe(0);
  });

  it('unprovision falls back to disabled when uninstall fails', async () => {
    const base = new FakeGen2Android();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const panel = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (cmd.startsWith('pm uninstall ')) return { out: 'Failure\n', code: 1 };
        return base.run(cmd);
      },
    };
    const res = await unprovision(panel);
    expect(res).toMatchObject({ app: 'disabled', launcher: 'enabled' });
    expect(base.disabled.has(PKG)).toBe(true);
    expect(base.disabled.has(VENDOR_APPS[0])).toBe(false);
  });

  it('does not claim a launcher change when Android keeps device admin', async () => {
    const panel = new FakeGen2Android();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const run = panel.run.bind(panel);
    panel.run = async (cmd) => cmd.includes('remove_admin') ? { out: '', code: 1 } : run(cmd);
    const res = await unprovision(panel, undefined, async () => {});
    expect(res).toMatchObject({ app: 'running', adminRetained: true, launcher: 'not-tried' });
    expect(panel.cmds.some(c => /^pm (enable|uninstall)/.test(c))).toBe(false);
  });

  it('unprovision reports running if uninstall and disable both fail', async () => {
    const base = new FakeGen2Android();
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
    expect(res).toMatchObject({ app: 'running', launcher: 'not-tried' });
    expect(base.homeHold).toBe(false);
    expect(base.disabled.has(VENDOR_APPS[0])).toBe(true);
  });

  it('unprovision throws if pm enable returns non-zero or fails to enable eWeLink', async () => {
    const base = new FakeGen2Android();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const panel = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (cmd === `pm enable ${VENDOR_APPS[0]}`) return { out: 'SecurityException: denied\n', code: 1 };
        return base.run(cmd);
      },
    };
    await expect(unprovision(panel)).rejects.toMatchObject({ app: 'removed', message: expect.stringContaining('could not be re-enabled') });
  });

  it('reports the disabled fallback even when enabling the launcher fails', async () => {
    const base = new FakeGen2Android();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const run = base.run.bind(base);
    base.run = async (cmd) => /^pm (enable|uninstall)/.test(cmd) ? { out: 'Failure', code: 1 } : run(cmd);
    await expect(unprovision(base)).rejects.toMatchObject({ app: 'disabled' });
  });

  it('unprovision throws on USB disconnect during pm enable rather than treating it as success', async () => {
    const base = new FakeGen2Android();
    await provision(base, { apk: new Uint8Array([1, 2, 3]) });
    const panel = {
      push: () => Promise.resolve(),
      run: async (cmd: string) => {
        if (cmd === `touch ${HOME_HOLD}`) return base.run(cmd);
        if (cmd.startsWith('pm enable ')) throw new Error('USB disconnected');
        return base.run(cmd);
      },
    };
    await expect(unprovision(panel)).rejects.toThrow('USB disconnected');
  });

  it('a second try finishes after USB dropped between removing Glassworks and enabling eWeLink', async () => {
    const panel = new FakeGen2Android();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const run = panel.run.bind(panel);
    panel.run = async (cmd) => { if (cmd.startsWith('pm enable ')) throw new Error('USB disconnected'); return run(cmd); };
    await expect(unprovision(panel, () => {}, async () => {})).rejects.toMatchObject({ app: 'removed' }); // Kiln: "Reconnect and try again"
    expect(panel.installed.has(PKG)).toBe(false);
    expect(panel.disabled.has(VENDOR_APPS[0])).toBe(true);

    // reconnected. Android says no to turning off an app that isn't there
    panel.run = async (cmd) => (cmd === `pm disable-user --user 0 ${PKG}`
      ? { out: `Error: java.lang.IllegalArgumentException: Unknown package: ${PKG}\n`, code: 255 } : run(cmd));
    const again = await unprovision(panel, () => {}, async () => {});
    expect(again).toMatchObject({ app: 'removed', launcher: 'enabled' });
    expect(panel.disabled.has(VENDOR_APPS[0])).toBe(false);
  });

  it('a connection lost while Kiln looks for Glassworks is an error, never "removed"', async () => {
    const panel = new FakeGen2Android();
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const run = panel.run.bind(panel);
    // adb's stream ends without an exit code: kiln/packages/adb/src/run.ts answers -1
    panel.run = async (cmd) => (/^pm (uninstall|path) /.test(cmd) ? { out: '', code: -1 } : run(cmd));
    await expect(unprovision(panel, () => {}, async () => {})).rejects.toThrow(/Could not check whether .* is still installed/);
    expect(panel.disabled.has(VENDOR_APPS[0])).toBe(true);
  });

  it('unprovision restores Zigbee NCP firmware before removing Glassworks when radio is in Thread or Router mode', async () => {
    const panel = new FakeGen2Android({ radioMode: 'thread', radioStatus: 'ok thread: REST :8081 (leader)', radioRestorePolls: 2 });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    const res = await unprovision(panel, () => {}, async () => {}, 25, 5_000, 10);
    expect(res.app).toBe('removed');
    expect(panel.radioMode).toBe('off');
    expect(panel.radioStatus).toBe('ok off');
    const offIdx = panel.cmds.indexOf('setprop persist.glassworks.radio_mode off');
    const uninstallIdx = panel.cmds.indexOf(`pm uninstall ${PKG}`);
    expect(offIdx).toBeGreaterThanOrEqual(0);
    expect(uninstallIdx).toBeGreaterThan(offIdx);
  });

  it('unprovision aborts before removing Glassworks if Zigbee NCP rollback reports an error', async () => {
    const panel = new FakeGen2Android({
      radioMode: 'zigbee_router',
      radioStatus: 'ok zigbee_router: not joined',
      radioRestorePolls: 1,
      radioRestoreError: 'error off: recovery failed',
    });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    await expect(unprovision(panel, () => {}, async () => {}, 25, 5_000, 10)).rejects.toThrow('Radio firmware did not return to stock');
    expect(panel.installed.has(PKG)).toBe(true);
    expect(panel.disabled.has(VENDOR_APPS[0])).toBe(true);
  });

  it('unprovision says to restart the panel once the agent has stopped trying', async () => {
    const panel = new FakeGen2Android({
      radioMode: 'thread', radioStatus: 'ok thread', radioRestorePolls: 1, radioRestoreError: 'error off: recovery failed, keep power connected and check Gecko',
    });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    await expect(unprovision(panel, () => {}, async () => {}, 25, 5_000, 10)).rejects.toThrow('Restart your panel, then try Undo again.');
    expect(panel.installed.has(PKG)).toBe(true);
  });

  it('a second Undo on the original boot software finishes once Glassworks is gone, and asks for it while it is there', async () => {
    for (const there of [false, true]) {
      const panel = new FakeGen2Android({ radioMode: 'off', radioStatus: '', agentRunning: false });
      const run = panel.run.bind(panel);
      panel.run = async (cmd) => {
        if (cmd === 'getprop sys.glassworks.radio.status' || cmd === 'getprop ro.glassworks.frame.id' || cmd === 'getprop init.svc.glassworks_agent') return { out: '', code: 0 };
        return cmd === `pm list packages -e ${PKG}` ? { out: there ? `package:${PKG}\n` : '', code: 0 } : run(cmd);
      };
      let radio: string | undefined;
      expect(await unprovision(panel, (_s, _d, completed) => { radio ??= completed; }, async () => {}, 25, 5_000, 10).then((r) => r.app, (e: { advice: string }) => e.advice)).toBe(there ? 'reinstall' : 'removed');
      expect(radio).toBe(there ? undefined : 'controller-unconfirmed');
    }
  });

  it("the reasons are the NSPanel Pro 120's, whose radio script this panel runs", () => {
    const list = (file: string) => /RADIO_STOPPED: readonly string\[\] = (\[[\s\S]+?\n\]);/.exec(readFileSync(new URL(file, import.meta.url), 'utf8'))?.[1];
    expect(list('../src/provision.ts')).toBeDefined();
    expect(list('../src/provision.ts')).toBe(list('../../../sonoff-nspanel-pro-120/installer/src/provision.ts'));
  });

  it('unprovision aborts when radio needs restore but frame agent is not running', async () => {
    const panel = new FakeGen2Android({ radioMode: 'thread', radioStatus: 'ok thread', agentRunning: false });
    await provision(panel, { apk: new Uint8Array([1, 2, 3]) });
    await expect(unprovision(panel, () => {}, async () => {}, 25, 5_000, 10)).rejects.toThrow('frame agent is not running');
    expect(panel.installed.has(PKG)).toBe(true);
  });
});

it('a newer Glassworks stays, with its settings, and set-up goes on with it', async () => {
  const panel = withNewer(new FakeGen2Android(), PKG);
  panel.installed.add(PKG);
  expect(await provision(panel, { apk: new Uint8Array([1, 2, 3]) })).toMatchObject({ keptNewer: '9.9.9' });
  expect(panel.home).toBe(HOME);
  expect(panel.cmds.filter((c) => /^pm (?:uninstall|clear)/.test(c))).toEqual([]);
});

it('with Glassworks the home screen already, an install that stops leaves no hold: the agent goes on repairing it', async () => {
  const panel = withNewer(new FakeGen2Android(), PKG, { signature: 'dead' });
  panel.installed.add(PKG);
  panel.home = HOME;
  panel.homeHold = true; // from an earlier run
  const apk = signedBy(fakeApk(PKG), new Uint8Array([1, 2, 3]));
  await expect(provision(panel, { apk })).rejects.toThrow(/^Install the build Glassworks 9\.9\.9 came from/);
  expect(panel.homeHold).toBe(false);
  expect(panel.home).toBe(HOME);
});
