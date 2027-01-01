// "Keep its settings" gives the panel back to Aqara's apps before the restore, and that removes or
// disables Glassworks. So it only runs for a backup undo can restore (kiln-core's checkRestorable); a
// backup that can't be restored is refused with nothing on the panel changed.
import { describe, expect, it, vi } from 'vitest';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { backupFile, type BackupMeta } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial, undoDone } from '../src/wizard/state';

async function setup(parts: Record<string, Uint8Array>, recipe = s1Plus) {
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = { id: 's1-backup-20261112-090000', created: '', bootWasPatched: false, firmware: '4.5.80', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const panel = { run: vi.fn(async (_cmd: string) => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
  // a panel that has started, whatever else a test has it say
  const requestAdb = vi.fn(async () => ({ ...panel, run: async (cmd: string) => (cmd === 'getprop sys.boot_completed' ? { out: '1\n', code: 0 } : panel.run(cmd)) }));
  const session = new Session({
    recipe, frame: s1PlusUi, requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb },
  }, initial('undo'));
  await session.openUndo();
  session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
  return { session, panel, requestAdb };
}

describe('Undo, keeping the settings', () => {
  it('refuses a backup undo can\'t restore on Step 1, before opening USB or touching the panel', async () => {
    const { session, panel, requestAdb } = await setup({ boot: demoBootImage() }); // no vbmeta, no splash
    await session.undoContinue();
    expect(requestAdb).not.toHaveBeenCalled();
    expect(panel.run).not.toHaveBeenCalled();
    expect(panel.push).not.toHaveBeenCalled();
    expect(session.store.state.screen).toBe('undo');
    expect(session.store.state.undo).toMatchObject({
      appsBack: false,
      note: {
        kind: 'err', title: 'This backup can\'t undo the install', sub: expect.stringMatching(/^This backup is missing .+\. Nothing was changed on your panel\.$/),
        link: { href: s1PlusUi.help.undo, text: 'Manual restore guide' }, // frames/aqara-s1-plus/docs/install.md#undo: the way on
      },
    });
  });

  it('still refuses a bad backup inside undoRemove before touching the panel', async () => {
    const { session, panel, requestAdb } = await setup({ boot: demoBootImage() });
    await session.undoRemove();
    expect(requestAdb).toHaveBeenCalledTimes(1); // the picker opens inside the click
    expect(panel.run).not.toHaveBeenCalled();
    expect(panel.push).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({
      appsBack: false,
      note: { kind: 'err', title: 'This backup can\'t undo the install', link: { href: s1PlusUi.help.undo } },
    });
  });

  it('reports a broken plan in the recipe as a backup problem, not as USB, and changes nothing', async () => {
    const broken = { ...s1Plus, backup: { ...s1Plus.backup, restore: [...s1Plus.backup.restore, 'not-backed-up'] } };
    const { session, panel } = await setup({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) }, broken);
    await session.undoContinue();
    expect(panel.run).not.toHaveBeenCalled();
    const note = session.store.state.undo.note!;
    expect(note).toMatchObject({ kind: 'err', title: 'Kiln couldn\'t verify this backup', link: { href: s1PlusUi.help.undo } });
    expect(note.sub).toMatch(/not-backed-up.*Nothing was changed on your panel\.$/);
    expect(note.title).not.toMatch(/adb/);
  });

  it('says Glassworks is still on when Android won\'t remove or disable it, and doesn\'t move on', async () => {
    const { session, panel } = await setup({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });
    panel.run.mockImplementation(async (cmd: string) => (
      // still enabled, Glassworks is still a HOME app: Android shows the chooser (seen on the S1, 2026-11-19)
      cmd.startsWith('cmd package resolve-activity') ? { out: 'android/com.android.internal.app.ResolverActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }
      : cmd === 'pm disable-user --user 0 sh.edm.s1kiosk' ? { out: 'Error: java.lang.SecurityException\n', code: 255 }
      : cmd === 'pm list packages sh.edm.s1kiosk' ? { out: 'package:sh.edm.s1kiosk\n', code: 0 }
      : { out: '', code: 0 }));
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoRemove();
    expect(session.store.state.screen).toBe('undo-remove');
    expect(session.store.state.undo).toMatchObject({
      appsBack: false,
      tried: true,
      note: { kind: 'err', title: 'Aqara\'s apps are back on, but Glassworks is still active', sub: expect.stringMatching(/would not turn Glassworks off[\s\S]*switch to a factory reset/) },
    });
    expect(panel.close).toHaveBeenCalledTimes(1); // "Try again" picks the panel afresh
  });

  it('says Glassworks is removed and moves to recovery mode when it is', async () => {
    const { session, panel } = await setup({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'com.aqara.inhome.launcher/.MainActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Success\n', code: 0 }
      : { out: '', code: 0 }));
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.screen).toBe('connect');
    expect(session.store.state.undo).toMatchObject({ appsBack: true, note: { kind: 'ok', title: 'Glassworks is removed and Aqara\'s apps are back on', sub: expect.stringMatching(/^Glassworks is removed\.?$/) } });
    expect(panel.close).toHaveBeenCalledTimes(1);
  });

  it('keeps what couldn\'t be put back for Done, and forgets it when the next try manages', async () => {
    const { session, panel } = await setup({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });
    let settings = 255;
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'com.aqara.inhome.launcher/.MainActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Success\n', code: 0 }
      : cmd.startsWith('settings get global') ? { out: settings ? 'denied\n' : 'null\n', code: settings }
      : { out: '', code: 0 }));
    await session.undoContinue();
    await session.undoRemove();
    const both = [{ what: 'network-check', why: 'unconfirmed' }, { what: 'adb-key-timeout', why: 'unconfirmed' }];
    expect(session.store.state.undo).toMatchObject({ appsBack: true, left: both });
    expect(undoDone(session.store.state.undo, s1PlusUi).left).toEqual(both);
    // the factory reset that follows sets both anew: nothing of it is left to say
    expect(undoDone({ ...session.store.state.undo, depth: 'factory' }, s1PlusUi).left).toBeUndefined();
    settings = 0;
    await session.undoRemove();
    expect(undoDone(session.store.state.undo, s1PlusUi).left).toBeUndefined();
  });

  it('goes on to give the apps back for a backup it can restore', async () => {
    const { session, panel } = await setup({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoRemove();
    expect(panel.run).toHaveBeenCalled(); // unprovision ran (the stand-in panel then fails it; that's not this test)
    expect(session.store.state.undo.note?.title).not.toBe('This backup can\'t undo the install');
  });
});
