// "As it came from Aqara" first tries the same give-back as "Keep its settings", over adb, so a factory reset that
// doesn't run still leaves the panel on its own apps. It only tries: a panel whose Android won't start, or that Android
// won't fully clean up, goes on to the restore and the reset anyway. A backup undo can't restore still stops it.
import { describe, expect, it, vi } from 'vitest';
import { s1Plus, unprovision } from '@glassworks/aqara-s1-plus-installer';
import { backupFile, backupZip, type BackupMeta } from '@glassworks/kiln-core';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial, undoDone } from '../src/wizard/state';

/** A panel that has started, whatever else a test has it say. */
const up = <P extends { run: (cmd: string) => Promise<{ out: string; code: number }> }>(panel: P): P =>
  ({ ...panel, run: async (cmd: string) => (cmd === 'getprop sys.boot_completed' ? { out: '1\n', code: 0 } : panel.run(cmd)) });
/** The real give-back, without its waits. */
const frameNow = { ...s1PlusUi, giveBack: (p: Parameters<typeof unprovision>[0], on: Parameters<typeof unprovision>[1]) => unprovision(p, on, async () => {}) };

const restorable = () => ({ boot: demoBootImage(), vbmeta: new Uint8Array(4096), bootloader: new Uint8Array(4096) });

async function setup(parts: Record<string, Uint8Array> = restorable(), pick?: () => Promise<never>) {
  const files = await Promise.all(Object.entries(parts).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = { id: 's1-backup-20261202-090000', created: '', bootWasPatched: false, firmware: '4.5.80', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const panel = { run: vi.fn(async (_cmd: string) => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
  const requestAdb = vi.fn(pick ?? (async () => up(panel)));
  const session = new Session({
    recipe: s1Plus, frame: frameNow, requestFel: () => new Promise(() => {}),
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
  it('checks the backup, removes Glassworks over adb, and advances straight to recovery mode', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(cleansUp);
    await session.undoContinue(); // Step 1 (Backup) -> Step 2 (Remove Glassworks)
    expect(session.store.state.screen).toBe('undo-remove');
    expect(requestAdb).not.toHaveBeenCalled();
    await session.undoRemove(); // Step 2 (Remove Glassworks) -> Step 3 (Recovery)
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(panel.run).toHaveBeenCalledWith('pm uninstall sh.edm.s1kiosk');
    expect(session.store.state.undo).toMatchObject({
      appsBack: true, tried: true,
      note: { kind: 'ok', title: s1PlusUi.undo.giveBack.back },
    });
    expect(session.store.state.changed).toContain('apps');
    expect(panel.close).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
  });

  it('lets the user skip Remove Glassworks when the panel won\'t start, changing nothing', async () => {
    const { session, panel, requestAdb } = await setup();
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoSkipRemove();
    expect(requestAdb).not.toHaveBeenCalled();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, skipped: true });
    expect(session.store.state.screen).toBe('connect');
  });

  it('goes on without Android when no panel is picked, changing nothing', async () => {
    const { session, panel, requestAdb } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    await session.undoRemove();
    expect(panel.run).not.toHaveBeenCalled();
    const u = session.store.state.undo;
    expect(u).toMatchObject({ appsBack: false, tried: true, skipped: false, note: { kind: 'ok', title: 'Kiln can\'t see your panel', sub: 'No panel was picked. The factory reset will remove Glassworks instead.' } });
    expect(session.store.state.changed ?? []).not.toContain('apps');
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
    expect(undoDone(session.store.state.undo, s1PlusUi).radioWarning).toBe('unconfirmed');
  });

  it.each(['keep', 'factory'] as const)('warns after a failed radio restore followed by a reset from %s', async depth => {
    const { session, panel } = await setup();
    panel.run.mockImplementation(async cmd => cmd === 'getprop sys.glassworks.radio.fw'
      ? { out: 'ok thread', code: 0 } : cleansUp(cmd));
    session.store.dispatch({ type: 'undo', patch: { depth } });
    await session.undoContinue();
    await session.undoRemove();
    // no agent in this boot, so nothing writes the radio: a factory reset may go on
    expect(session.store.state.undo.note?.sub).toContain(depth === 'keep' ? 'Install Glassworks again' : "isn't in the panel's boot software");
    if (depth === 'keep') await session.undoSwitchToFactory();
    else await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
    expect(undoDone(session.store.state.undo, s1PlusUi)).toMatchObject({
      radioWarning: 'unconfirmed', body: s1PlusUi.undo.factory.restored,
    });
  });

  it('goes on when a give-back stops partway, and keeps the backup it started against', async () => {
    const { session, panel } = await setup();
    panel.run.mockImplementation(async (cmd: string) => {
      if (cmd === 'getprop sys.glassworks.radio.fw') return { out: 'ok stock', code: 0 };
      if (cmd.startsWith('pm enable')) throw new Error('adb: the device went away');
      return { out: '', code: 0 };
    });
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, note: { kind: 'ok', title: 'Kiln can\'t see your panel', sub: 'adb: the device went away. The factory reset will remove Glassworks instead.' } });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
    expect(undoDone(session.store.state.undo, s1PlusUi).radioWarning).toBeUndefined();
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
    await session.undoRemove();
    expect(session.store.state.undo).toMatchObject({
      appsBack: false, tried: true,
      note: { kind: 'ok', title: s1PlusUi.undo.giveBack.stillOn, sub: expect.stringMatching(/would not turn Glassworks off[\s\S]*The factory reset will remove it\.$/) },
    });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
    expect(undoDone(session.store.state.undo, s1PlusUi).radioWarning).toBeUndefined();
  });

  it('still refuses a backup undo can\'t restore on Step 1, before opening USB or touching the panel', async () => {
    const { session, panel, requestAdb } = await setup({ boot: demoBootImage() }); // no vbmeta, no bootloader
    await session.undoContinue();
    expect(requestAdb).not.toHaveBeenCalled();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: false, note: { kind: 'err', title: 'This backup can\'t undo the install' } });
    expect(session.store.state.screen).toBe('undo');
    await session.undoContinue(); // and Continue doesn't go past it
    expect(session.store.state.screen).toBe('undo');
  });

  it('checks the backup even when no panel is picked on Remove: a refused one never sends the panel to recovery mode', async () => {
    const { session, panel } = await setup({ boot: demoBootImage() }, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    session.store.dispatch({ type: 'go', screen: 'undo-remove', flow: 'undo' });
    await session.undoRemove();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ tried: false, note: { kind: 'err', title: 'This backup can\'t undo the install' } });
    expect(session.store.state.screen).toBe('undo-remove');
  });

  it('another backup after going on without Android resets tried, and checks that one', async () => {
    const { session } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo).toMatchObject({ tried: true });
    await session.openUndo();
    const bad = backupZip({ id: 's1-backup-other', created: '', bootWasPatched: false, files: [] }, [await backupFile('boot', demoBootImage())]);
    await session.undoFromFile(new File([await bad.arrayBuffer()], 'other.zip'));
    expect(session.store.state.undo).toMatchObject({ tried: false, appsBack: false });
    await session.undoContinue();
    expect(session.store.state.undo.note?.title).toBe('This backup can\'t undo the install');
    expect(session.store.state.screen).toBe('undo');
  });
});

describe('switching between the two choices', () => {
  it('apps back with "keep your settings": returning to Backup and switching to factory goes straight to Recovery', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(cleansUp);
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo.appsBack).toBe(true);
    expect(session.store.state.screen).toBe('connect');
    await session.openUndo();
    session.store.dispatch({ type: 'undo', patch: { depth: 'factory' } });
    await session.undoContinue();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.screen).toBe('connect');
  });

  it('Glassworks still on after "keep your settings": Switch to factory reset goes straight to Recovery without asking again', async () => {
    const { session, panel, requestAdb } = await setup();
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'android/com.android.internal.app.ResolverActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }
      : cmd === 'pm disable-user --user 0 sh.edm.s1kiosk' ? { out: 'Error: java.lang.SecurityException\n', code: 255 }
      : cmd === 'pm list packages sh.edm.s1kiosk' ? { out: 'package:sh.edm.s1kiosk\n', code: 0 }
      : { out: '', code: 0 }));
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, note: { title: s1PlusUi.undo.giveBack.stillOn } });
    await session.undoSwitchToFactory();
    expect(requestAdb).toHaveBeenCalledTimes(1);
    expect(session.store.state.undo).toMatchObject({ depth: 'factory', skipped: false });
    expect(session.store.state.screen).toBe('connect');
    expect(undoDone(session.store.state.undo, s1PlusUi).radioWarning).toBeUndefined();
  });

  it('only tried with the reset: switching back to "keep your settings" still goes to Remove Glassworks', async () => {
    const { session, requestAdb } = await setup(undefined, async () => { throw new DOMException('No device selected.', 'NotFoundError'); });
    await session.undoContinue();
    await session.undoRemove();
    await session.openUndo();
    session.store.dispatch({ type: 'undo', patch: { depth: 'keep' } });
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoRemove();
    expect(requestAdb).toHaveBeenCalledTimes(2);
    expect(session.store.state.screen).toBe('undo-remove');
  });
});

describe('non-wiping single-depth undo (boot-only rescue skip)', () => {
  async function setupNoWipe() {
    const files = await Promise.all(Object.entries(restorable()).map(([p, d]) => backupFile(p, d)));
    const meta: BackupMeta = { id: 'xl-backup-20261214-090000', created: '', bootWasPatched: false, firmware: '4.5.80', files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
    const panel = { run: vi.fn(async (_cmd: string) => ({ out: '', code: 0 })), push: vi.fn(async () => {}), close: vi.fn(async () => {}) };
    const requestAdb = vi.fn(async () => up(panel));
    const frame = { ...frameNow, wayBack: { depths: ['keep'] as const } };
    const session = new Session({
      recipe: s1Plus, frame, requestFel: () => new Promise(() => {}),
      asset: async () => new Uint8Array(0), hasAsset: async () => false,
      backups: { save: async () => {}, original: async () => meta, files: async () => files },
      loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
      devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb },
    }, initial('undo'));
    await session.openUndo();
    await new Promise((r) => setTimeout(r));
    return { session, panel, requestAdb };
  }

  it('allows skipping Remove Glassworks for boot-only rescue without touching ADB, and ignores undoSwitchToFactory', async () => {
    const { session, panel, requestAdb } = await setupNoWipe();
    await session.undoContinue();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoSwitchToFactory();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoSkipRemove();
    expect(requestAdb).not.toHaveBeenCalled();
    expect(panel.run).not.toHaveBeenCalled();
    expect(session.store.state.undo).toMatchObject({ appsBack: false, tried: true, skipped: true });
    expect(session.store.state.screen).toBe('connect');
    // Returning to Remove Glassworks and clicking Continue goes straight back to Recovery
    session.undoBackToRemove();
    expect(session.store.state.screen).toBe('undo-remove');
    await session.undoContinue();
    expect(session.store.state.screen).toBe('connect');
  });

  it('does not mention switching to a factory reset when Glassworks stays active', async () => {
    const { session, panel } = await setupNoWipe();
    panel.run.mockImplementation(async (cmd: string) => (
      cmd.startsWith('cmd package resolve-activity') ? { out: 'android/com.android.internal.app.ResolverActivity\n', code: 0 }
      : cmd === 'pm uninstall sh.edm.s1kiosk' ? { out: 'Failure [DELETE_FAILED_INTERNAL_ERROR]\n', code: 1 }
      : cmd === 'pm disable-user --user 0 sh.edm.s1kiosk' ? { out: 'Error: java.lang.SecurityException\n', code: 255 }
      : cmd === 'pm list packages sh.edm.s1kiosk' ? { out: 'package:sh.edm.s1kiosk\n', code: 0 }
      : { out: '', code: 0 }));
    await session.undoContinue();
    await session.undoRemove();
    expect(session.store.state.undo.note?.sub).not.toMatch(/factory reset/i);
  });
});
