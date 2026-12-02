// "As it came from Aqara" first tries the same give-back as "Keep its settings", over adb, so a factory reset that
// doesn't run still leaves the panel on its own apps. It only tries: a panel whose Android won't start, or that Android
// won't fully clean up, goes on to the restore and the reset anyway. A backup undo can't restore still stops it.
import { describe, expect, it, vi } from 'vitest';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { backupFile, backupZip, type BackupMeta } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

const restorable = () => ({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });

async function setup(parts: Record<string, Uint8Array> = restorable(), pick?: () => Promise<never>) {
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = { id: 's1-backup-20261202-090000', created: '', bootWasPatched: false, files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const panel = { run: vi.fn(async (_cmd: string) => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
  const requestAdb = vi.fn(pick ?? (async () => panel));
  const session = new Session({
    recipe: s1Plus, frame: s1PlusUi, requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb },
  }, initial('undo'));
  await session.openUndo();
  await new Promise((r) => setTimeout(r)); // the adb key loads
  session.store.dispatch({ type: 'undo', patch: { depth: 'factory' } });
  return { session, panel, requestAdb };
}

/** Android's answers on a panel that takes the give-back: Glassworks uninstalls, and HOME is Aqara's again. */
const cleansUp = async (cmd: string) => (
  cmd.startsWith('cmd package resolve-activity') ? { out: 'com.aqara.inhome.launcher/.MainActivity\n', code: 0 }
  : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Success\n', code: 0 }
  : { out: '', code: 0 });

describe('Undo, as it came from Aqara', () => {
  it('gives the panel back to Aqara\'s apps first, then goes to recovery mode', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(cleansUp);
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(panel.run).toHaveBeenCalledWith('pm uninstall sh.edm.s1kiosk');
    expect(session.store.state.undo).toMatchObject({
      appsBack: true, locked: true,
      note: { kind: 'ok', title: s1PlusUi.undo.keep.back, sub: 'Glassworks is removed. Click Continue to enter recovery mode, restore the original software, and reset the panel.' },
    });
    expect(session.store.state.changed).toContain('apps');
    expect(panel.close).toHaveBeenCalledTimes(1);
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1); // once: the clean-up is behind it
    expect(session.store.state.screen).toBe('connect');
  });

  it('goes on without Android when no panel is picked, changing nothing', async () => {
    const { session, panel, requestAdb } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    expect(panel.run).not.toHaveBeenCalled();
    const u = session.store.state.undo;
    expect(u).toMatchObject({ appsBack: false, tried: true, note: { kind: 'ok', title: 'Continuing to recovery mode', sub: 'No panel was selected. The factory reset will remove Glassworks anyway. Click Continue to enter recovery mode, restore the original software, and reset the panel.' } });
    expect(u.locked).toBeFalsy(); // nothing changed: another backup may still be picked
    expect(session.store.state.changed ?? []).not.toContain('apps');
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
  });

  it('goes on when a give-back stops partway, and keeps the backup it started against', async () => {
    const { session, panel } = await setup();
    panel.run.mockImplementation(async (cmd: string) => {
      if (cmd.startsWith('pm enable')) throw new Error('adb: the device went away');
      return { out: '', code: 0 };
    });
    await session.undoContinue();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, locked: true, note: { kind: 'ok', title: 'Continuing to recovery mode', sub: expect.stringMatching(/^adb: the device went away\. The factory reset will remove Glassworks anyway\./) } });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
  });

  it('goes on when Android won\'t turn Glassworks off: the reset removes it', async () => {
    const { session, panel } = await setup();
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'android/com.android.internal.app.ResolverActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }
      : cmd === 'pm disable-user --user 0 sh.edm.s1kiosk' ? { out: 'Error: java.lang.SecurityException\n', code: 255 }
      : cmd === 'pm list packages sh.edm.s1kiosk' ? { out: 'package:sh.edm.s1kiosk\n', code: 0 }
      : { out: '', code: 0 }));
    await session.undoContinue();
    expect(session.store.state.undo).toMatchObject({
      appsBack: false, tried: true, locked: true,
      note: { kind: 'ok', title: s1PlusUi.undo.keep.stillOn, sub: expect.stringMatching(/would not turn Glassworks off[\s\S]*The factory reset will remove it anyway\. Click Continue/) },
    });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
  });

  it('still refuses a backup undo can\'t restore, before touching the panel', async () => {
    const { session, panel } = await setup({ boot: demoBootImage() }); // no vbmeta, no bootloader
    await session.undoContinue();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: false, note: { kind: 'err', title: 'This backup can\'t undo the install' } });
    await session.undoContinue(); // and Continue doesn't go past it
    expect(session.store.state.screen).toBe('undo');
  });

  it('checks the backup even when no panel is picked: a refused one never sends the panel to recovery mode', async () => {
    const { session, panel } = await setup({ boot: demoBootImage() }, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ tried: false, note: { kind: 'err', title: 'This backup can\'t undo the install' } });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo');
  });

  it('another backup after going on without Android asks again, and checks that one', async () => {
    const { session } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    expect(session.store.state.undo).toMatchObject({ tried: true });
    const bad = backupZip({ id: 's1-backup-other', created: '', bootWasPatched: false, files: [] }, [await backupFile('boot', demoBootImage())]);
    await session.undoFromFile(new File([await bad.arrayBuffer()], 'other.zip'));
    expect(session.store.state.undo).toMatchObject({ tried: false, appsBack: false });
    await session.undoContinue();
    expect(session.store.state.undo.note?.title).toBe('This backup can\'t undo the install');
    expect(session.store.state.screen).toBe('undo');
  });
});

describe('switching between the two choices', () => {
  it('apps back with "keep your settings": the reset goes straight on, with no second pass over USB', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(cleansUp);
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await session.undoContinue();
    expect(session.store.state.undo.appsBack).toBe(true);
    session.store.dispatch({ type: 'undo', patch: { depth: 'factory', note: undefined } }); // what the radio does
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
  });

  it('Glassworks still on after "keep your settings": the reset goes on without asking again', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'android/com.android.internal.app.ResolverActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }
      : cmd === 'pm disable-user --user 0 sh.edm.s1kiosk' ? { out: 'Error: java.lang.SecurityException\n', code: 255 }
      : cmd === 'pm list packages sh.edm.s1kiosk' ? { out: 'package:sh.edm.s1kiosk\n', code: 0 }
      : { out: '', code: 0 }));
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await session.undoContinue();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, note: { title: s1PlusUi.undo.keep.stillOn } });
    session.store.dispatch({ type: 'undo', patch: { depth: 'factory', note: undefined } });
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
  });

  it('only tried with the reset: "keep your settings" still needs the apps back', async () => {
    const { session, requestAdb } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep', note: undefined } });
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(2);
    expect(session.store.state.screen).toBe('undo');
  });
});
