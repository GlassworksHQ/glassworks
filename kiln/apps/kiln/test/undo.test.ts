// Undo offers the browser's backup as a download (explain.ts's tips point there).
import { describe, expect, it, vi } from 'vitest';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { kilnFrame as dahua } from '@glassworks/dahua-vth5341g-installer/kiln';
import { SIM_LAYOUT, VTH_LAYOUT, vthRecipe } from '@glassworks/dahua-vth5341g-installer';
import { patchBootImage } from '@glassworks/bootpatch';
import { ARM64_MAGISK, arm64V0Boot, fakeVth } from '@glassworks/dahua-vth5341g-installer/fakes';
import { LAYOUT, nspanel } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { BACKUP_PREFIXES } from '@glassworks/frames/catalog';
import { backupFile, backupZip, namedBackupZip, readBackupZip, readNamedBackupZip, webRockUsbMaskrom, type BackupMeta } from '@glassworks/kiln-core';
import { WebUsbRockUsb } from '@glassworks/rockusb';
import { frame as s1PlusUi } from './s1-frame';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

async function setup() {
  const files = await Promise.all(s1Plus.backup.parts.map((p, i) => backupFile(p, new Uint8Array(4096).fill(i + 1))));
  const meta: BackupMeta = { id: 's1-backup-20261112-090000', created: '2026-11-12T09:00:00Z', bootWasPatched: false,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })) };
  const download = vi.fn<(name: string, blob: Blob) => void>();
  const session = new Session({
    recipe: s1PlusUi.recipe, frame: s1PlusUi, requestFel: () => new Promise(() => {}),
    asset: async () => new Uint8Array(0), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => meta, files: async () => files },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    download,
  }, initial('undo'));
  return { session, meta, files, download };
}

it.each([nspanel.backup, dahua.recipe.backup])('Dahua Undo checks $idPrefix before Remove, even for a renamed ZIP with a restorable v0 boot', async (plan) => {
  expect(LAYOUT.parts.boot.sectors).toBe(VTH_LAYOUT.parts.boot!.sectors);
  const bootLen = (SIM_LAYOUT.parts.boot?.sectors ?? 0) * 512;
  const stockV0 = arm64V0Boot(Math.min(bootLen, 0x60000));
  const patchedV0 = (await patchBootImage({ boot: stockV0, headerVersion: 0, magisk: ARM64_MAGISK, overlay: [] })).image;
  const panel = await fakeVth({ boot: patchedV0 });
  const boot = new Uint8Array(panel.boot.length);
  boot.set(stockV0);
  const usb = webRockUsbMaskrom(SIM_LAYOUT);
  const pick = vi.fn(async () => ({ vendorId: 0x2207 }));
  vi.stubGlobal('navigator', { usb: { requestDevice: pick } });
  const open = vi.spyOn(WebUsbRockUsb, 'open').mockResolvedValue(panel.device as never);
  const session = new Session({
    frame: dahua, recipe: vthRecipe({ layout: SIM_LAYOUT }), requestFel: () => usb.requestLoader(),
    devices: { knownFastboot: usb.knownInstaller, requestFastboot: usb.requestInstaller, knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    asset: async () => new Uint8Array(1), hasAsset: async () => false,
    backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    sleep: () => new Promise((resolve) => setTimeout(resolve, 0)),
  });
  const files = await Promise.all(plan.parts.map((part) => backupFile(part, part === 'boot' ? boot : new Uint8Array(4096))));
  const zip = new File([backupZip({
    id: plan.idPrefix + '-20261112-090000', created: '', bootWasPatched: false,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
  }, files)], 'dahua.zip');
  try {
    await session.openUndo();
    await session.undoFromFile(zip);
    await session.undoContinue();
    if (session.store.state.screen === 'undo-remove') {
      await session.undoSkipRemove();
      expect(session.store.state.screen).toBe('connect');
      const done = session.connectFel();
      await vi.waitFor(() => expect(session.store.state.ask?.kind).toBe('fastboot'));
      await session.asks.click();
      await done;
    }
    const same = plan.idPrefix === dahua.recipe.backup.idPrefix;
    expect(Buffer.from(panel.part('boot')).equals(same ? boot : panel.boot)).toBe(true);
    expect(session.store.state.screen).toBe(same ? 'done' : 'undo');
    if (same) expect(pick).toHaveBeenCalledWith({ filters: [{ vendorId: 0x2207 }] });
    else expect(session.store.state.undo).toMatchObject({ ready: false, file: 'This backup is for SONOFF NSPanel Pro 120. Choose the one Kiln saved for this device. Its name starts with **dahua-vth5341g-backup**, unless you renamed it.' });
  } finally {
    open.mockRestore();
    vi.unstubAllGlobals();
  }
});

describe('Undo\'s "Download backup"', () => {
  it('gives the browser\'s backup as the same zip Done gives', async () => {
    const { session, meta, files, download } = await setup();
    await session.openUndo();
    expect(session.store.state.undo).toMatchObject({ source: 'browser', ready: true, inBrowser: 's1-backup-20261112-090000 · 9 files' });
    session.downloadUndoBackup();
    expect(download).toHaveBeenCalledTimes(1);
    const [name, blob] = download.mock.calls[0]!;
    expect(name).toBe(`${meta.id}.zip`);
    const back = await readBackupZip(blob);
    expect(back.id).toBe(meta.id);
    expect([...back.files.keys()].sort()).toEqual([...s1Plus.backup.parts].sort());
    expect(back.files.get('boot')).toEqual(files.find((f) => f.part === 'boot')!.data);
  });

  it('offers nothing for a backup that came from a file', async () => {
    const { session, meta, files, download } = await setup();
    await session.openUndo();
    await session.undoFromFile(new File([backupZip(meta, files)], 'b.zip'));
    expect(session.store.state.undo.source).toBe('file');
    session.downloadUndoBackup();
    expect(download).not.toHaveBeenCalled();
  });

  it('checks the folder inside the ZIP, not the outer file name, for both readBackupZip (session) and readNamedBackupZip (Mirror)', async () => {
    const { session, meta, files } = await setup();
    await session.openUndo();

    // Right S1 backup renamed to "old panel.zip" is accepted by Session.undoFromFile
    await session.undoFromFile(new File([backupZip(meta, files)], 'old panel.zip'));
    expect(session.store.state.undo).toMatchObject({ source: 'file', ready: true, file: `${meta.id} · ${files.length} files · verified` });

    // Wrong device backup (Shelly XL) renamed to "s1-backup-20261112-090000.zip" is still refused
    const wrongS1 = new File(
      [backupZip({ ...meta, id: 'shelly-xl-backup-20261112-090000' }, files)],
      's1-backup-20261112-090000.zip',
    );
    await session.undoFromFile(wrongS1);
    expect(session.store.state.undo).toMatchObject({
      source: 'file',
      ready: false,
      file: 'This backup is for Shelly Wall Display XL. Choose the one Kiln saved for this device. Its name starts with **s1-backup**, unless you renamed it.',
    });

    // Mirror's readNamedBackupZip: right restore point renamed to "old panel.zip" is accepted
    const mirrorParts = [{ filename: 'manifest.json', data: new TextEncoder().encode('{}') }];
    const rightMirror = new File(
      [await namedBackupZip(mirrorParts, { dir: 'glassworks-in-place-20261112-090000' })],
      'old panel.zip',
    );
    const parsed = await readNamedBackupZip(rightMirror, 'glassworks-in-place', BACKUP_PREFIXES);
    expect(parsed.dir).toBe('glassworks-in-place-20261112-090000');

    // Mirror's readNamedBackupZip: wrong backup (Shelly XL) renamed to "s1-backup-20261112-090000.zip" or "glassworks-in-place-20261112-090000.zip" is still refused
    for (const fakeName of ['s1-backup-20261112-090000.zip', 'glassworks-in-place-20261112-090000.zip']) {
      const wrongMirror = new File(
        [await namedBackupZip(mirrorParts, { dir: 'shelly-xl-backup-20261112-090000' })],
        fakeName,
      );
      await expect(readNamedBackupZip(wrongMirror, 'glassworks-in-place', BACKUP_PREFIXES)).rejects.toThrow(
        'This backup is for Shelly Wall Display XL. Choose the one Kiln saved for this device. Its name starts with glassworks-in-place, unless you renamed it.',
      );
    }
  });
});
