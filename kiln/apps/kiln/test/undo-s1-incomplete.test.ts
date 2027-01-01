// Real S1 recipe + real BackupStore (fakeIdb) tests for Round 3 Point 1:
// Aqara S1's half-finished install leaves a stock boot with vbmeta flags 3 (verified boot off).
// When an older saved backup matches the same firmware without flags 3, Kiln picks the older copy
// without reading more than one full backup into memory.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import { replaceBootlogo, vbmetaFlags, withVbmetaFlags } from '@glassworks/bootpatch';
import {
  BackupStore, backupFile, backupZip, restoreFromBackup,
  type BackupFile, type BackupMeta, type InstallerLink, type LoaderDevice,
} from '@glassworks/kiln-core';
import { s1Plus } from '@glassworks/aqara-s1-plus-installer';
import { bootResource, otherBootlogo, ourBootlogo } from '../../../../frames/aqara-s1-plus/installer/test/fakes';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { frame as s1PlusUi } from './s1-frame';
import { demoBootImage } from '../src/wizard/demo';
import { Session } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

const SKIPPED_INCOMPLETE_NOTE = "Kiln picked an earlier backup, because the newest was made after an install that didn't finish.";

let restoreIdb: (() => void) | undefined;
afterEach(() => {
  restoreIdb?.();
  restoreIdb = undefined;
});

function makeBoot(versionByte: number): Uint8Array {
  const b = demoBootImage(64 << 10);
  b[64] = versionByte;
  return b;
}

function makePatchedOf(stock: Uint8Array): Uint8Array {
  const b = stock.slice();
  // Real Magisk patching leaves header/cmdline/kernel intact and changes only the ramdisk + id digest.
  b[576] = (b.at(576) ?? 0) ^ 0x55;
  return b;
}

function makeVbmeta(seed: number, flags = 0): Uint8Array {
  const v = new Uint8Array(4096);
  v.set(new TextEncoder().encode('AVB0'), 0);
  const dv = new DataView(v.buffer);
  dv.setUint32(120, flags, false);
  v[256] = seed;
  v[257] = (seed * 7) & 0xff;
  return v;
}

const stockSplash = bootResource(otherBootlogo());
const brandedSplash = replaceBootlogo(stockSplash, ourBootlogo());

async function saveS1Backup(
  store: BackupStore,
  id: string,
  created: string,
  parts: { boot: Uint8Array; vbmeta: Uint8Array; bootloader: Uint8Array },
  opts?: { firmware?: string; stripHashes?: boolean },
) {
  const files = await Promise.all(
    Object.entries(parts).map(([p, d]) => backupFile(p, d)),
  );
  const meta: BackupMeta = {
    id,
    created,
    bootWasPatched: false,
    firmware: '4.5.80',
    ...(opts?.firmware ? { firmware: opts.firmware } : {}),
    files: files.map((f) => ({
      part: f.part,
      size: f.data.length,
      sha256: opts?.stripHashes ? '' : f.sha256,
    })),
  };
  await store.save(meta, files);
  return { meta, files, map: new Map(files.map((f) => [f.part, f.data])) };
}

function makeFakeFastboot(initialParts: Map<string, Uint8Array>, failOnPart?: string): InstallerLink & { written: string[]; partitions: Map<string, Uint8Array> } {
  const partitions = new Map([...initialParts].map(([k, v]) => [k, v.slice()]));
  const written: string[] = [];
  return {
    written,
    partitions,
    log: () => {},
    getvar: async (k) => (k === 'product' ? 'sunxi' : ''),
    partitionSize: async (p) => partitions.get(p)?.length ?? 0,
    readPartition: async (p) => {
      const d = partitions.get(p);
      if (!d) throw new Error(`missing partition ${p}`);
      return d.slice();
    },
    flashVerified: async (p, data) => {
      if (failOnPart === p) throw new Error(`simulated disconnect while writing ${p}`);
      partitions.set(p, data.slice());
      written.push(p);
    },
    reboot: async () => {},
  };
}

function makeRealS1Session(store: BackupStore, fb?: InstallerLink, recipe = s1Plus) {
  const panel: PanelShell = {
    run: vi.fn(async () => ({ out: '', code: 0 })),
    push: vi.fn(async () => {}),
    close: vi.fn(async () => {}),
  };
  const frame = {
    ...s1PlusUi,
    recipe,
    giveBack: async () => ({ app: 'removed' as const, note: 'Glassworks is removed.' }),
  };
  const fakeFel: LoaderDevice = { log: () => {}, close: async () => {} };
  const s = new Session({
    recipe,
    frame,
    requestFel: async () => fakeFel,
    asset: async () => new Uint8Array(0),
    hasAsset: async () => false,
    backups: store,
    loadKey: async () => ({ publicKey: 'QAAAA test@example' }) as never,
    sleep: async () => {},
    devices: {
      knownFastboot: async () => fb,
      requestFastboot: async () => fb ?? makeFakeFastboot(new Map()),
      knownAdb: async () => undefined,
      requestAdb: async () => panel,
    },
    download: vi.fn(),
  }, initial('undo'));
  return { s, panel };
}

describe('Aqara S1 half-finished install backup preference (#5146 round 3 point 1)', () => {
  it('1. stop after vbmeta, install again: the original is the default', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-1');
    const boot1 = makeBoot(0x41);
    const vb0 = makeVbmeta(0x11, 0);
    const orig = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    // Run real writesBeforeBoot and stop right after the first step (vbmeta flags 3).
    const steps = await s1Plus.writesBeforeBoot!({
      backup: orig.map, asset: async () => ourBootlogo(), adbPublicKey: 'k', branding: true, log: () => {},
    });
    expect(steps[0]!.part).toBe('vbmeta');
    expect(vbmetaFlags(steps[0]!.data)).toBe(3);

    await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: steps[0]!.data, bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    const filesSpy = vi.spyOn(store, 'files');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(orig.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(s.store.state.undo.fallbackNote).toBe(SKIPPED_INCOMPLETE_NOTE);
    expect(filesSpy).toHaveBeenCalledTimes(1);
    expect(filesSpy).toHaveBeenCalledWith(expect.objectContaining({ id: orig.meta.id }));
    s.close();
  });

  it('skips an earlier backup the recipe names when it is not in the list, or not earlier, and keeps the newest', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-stray');
    await saveS1Backup(store, 's1-backup-20261112-090000', '2026-11-12T09:00:00Z', {
      boot: makeBoot(0x31), vbmeta: makeVbmeta(0x21), bootloader: stockSplash,
    });
    const newest = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: makeBoot(0x32), vbmeta: makeVbmeta(0x22), bootloader: stockSplash,
    });
    const preferEarlier = vi.fn(async ({ candidate }: { candidate: BackupMeta }) => [
      { ...candidate, id: 's1-backup-not-in-the-list' }, candidate,
    ]);
    const { s } = makeRealS1Session(store, undefined, { ...s1Plus, backup: { ...s1Plus.backup, preferEarlier } });
    await s.openUndo();

    expect(preferEarlier).toHaveBeenCalledOnce();
    expect(s.store.state.undo).toMatchObject({ selectedId: newest.meta.id, ready: true, checking: false });
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(s.store.state.undo.browserBackups?.map((o) => o.problem)).toEqual([undefined, undefined]);
    s.close();
  });

  it('2. stop after vbmeta AND the splash, install again: the original is the default with one full read', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-2');
    const boot1 = makeBoot(0x42);
    const vb0 = makeVbmeta(0x12, 0);
    const orig = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    const steps = await s1Plus.writesBeforeBoot!({
      backup: orig.map, asset: async () => ourBootlogo(), adbPublicKey: 'k', branding: true, log: () => {},
    });
    expect(steps.map((st) => st.part)).toEqual(['vbmeta', 'bootloader']);

    await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: steps[0]!.data, bootloader: steps[1]!.data,
    }, { firmware: '4.6.20' });

    const filesSpy = vi.spyOn(store, 'files');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(orig.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(s.store.state.undo.fallbackNote).toBe(SKIPPED_INCOMPLETE_NOTE);
    expect(filesSpy).toHaveBeenCalledTimes(1);
    expect(filesSpy).toHaveBeenCalledWith(expect.objectContaining({ id: orig.meta.id }));
    s.close();
  });

  it('3. an Undo that stopped after boot, install again: the original is the default', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-3');
    const boot1 = makeBoot(0x43);
    const vb0 = makeVbmeta(0x13, 0);
    const vb3 = withVbmetaFlags(vb0, 3);
    const orig = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    // Panel was running Glassworks (modified boot from boot1, flags-3 vbmeta, stock splash when branding was off).
    // Real restoreFromBackup writes boot first, then disconnects on vbmeta.
    const panelState = new Map<string, Uint8Array>([
      ['boot', makePatchedOf(boot1)],
      ['vbmeta', vb3],
      ['bootloader', stockSplash],
    ]);
    const fb = makeFakeFastboot(panelState, 'vbmeta');
    await expect(restoreFromBackup(s1Plus.backup, fb, new Map(orig.map), () => {})).rejects.toThrow(/vbmeta/);
    expect(fb.written).toEqual(['boot']);

    // Next install backs up what is now on the panel (restored stock boot + flags-3 vbmeta + stock splash).
    await saveS1Backup(store, 's1-backup-20261220-101000', '2026-12-20T10:10:00Z', {
      boot: fb.partitions.get('boot')!,
      vbmeta: fb.partitions.get('vbmeta')!,
      bootloader: fb.partitions.get('bootloader')!,
    }, { firmware: '4.6.20' });

    const filesSpy = vi.spyOn(store, 'files');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(orig.meta.id);
    expect(s.store.state.undo.fallbackNote).toBe(SKIPPED_INCOMPLETE_NOTE);
    expect(filesSpy).toHaveBeenCalledTimes(1);
    s.close();
  });

  it('4. branding off, stop after vbmeta, install again: the original is the default', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-4');
    const boot1 = makeBoot(0x44);
    const vb0 = makeVbmeta(0x14, 0);
    const orig = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    });

    const steps = await s1Plus.writesBeforeBoot!({
      backup: orig.map, asset: async () => ourBootlogo(), adbPublicKey: 'k', branding: false, log: () => {},
    });
    expect(steps.map((st) => st.part)).toEqual(['vbmeta']);

    await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: steps[0]!.data, bootloader: stockSplash,
    });

    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(orig.meta.id);
    expect(s.store.state.undo.fallbackNote).toBe(SKIPPED_INCOMPLETE_NOTE);
    s.close();
  });

  it('5. only the flags-3 copy exists: still usable and Undo goes through with it', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-5');
    const boot1 = makeBoot(0x45);
    const vb3 = makeVbmeta(0x15, 3);
    const only = await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: vb3, bootloader: stockSplash,
    });

    const fb = makeFakeFastboot(new Map([
      ['boot', makePatchedOf(boot1)],
      ['vbmeta', vb3],
      ['bootloader', brandedSplash],
    ]));
    const { s } = makeRealS1Session(store, fb);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(only.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();

    // Actually run Undo restore with the flags-3 copy.
    await s.undoContinue();
    expect(s.store.state.screen).toBe('undo-remove');
    await s.undoRemove();
    expect(s.store.state.screen).toBe('connect');
    await restoreFromBackup(s1Plus.backup, fb, new Map(only.map), () => {});
    expect(fb.written).toEqual(['boot', 'vbmeta', 'bootloader']);
    s.close();
  });

  it('6. a real firmware update between two installs: picks the newest', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-6');
    await saveS1Backup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', {
      boot: makeBoot(0x41), vbmeta: makeVbmeta(0x11, 0), bootloader: stockSplash,
    }, { firmware: '4.5.80' });
    const newer = await saveS1Backup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: makeBoot(0x42), vbmeta: makeVbmeta(0x22, 3), bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    const filesSpy = vi.spyOn(store, 'files');
    const fileSpy = vi.spyOn(store, 'file');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(newer.meta.id);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(filesSpy).toHaveBeenCalledTimes(1);
    expect(fileSpy).toHaveBeenCalledTimes(0);
    s.close();
  });

  it('7. an update that changes vbmeta without changing boot, then an install: picks the newest', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-7');
    const sharedBoot = makeBoot(0x47);
    await saveS1Backup(store, 's1-backup-20261110-090000', '2026-11-10T09:00:00Z', {
      boot: sharedBoot, vbmeta: makeVbmeta(0x11, 0), bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    const newer = await saveS1Backup(store, 's1-backup-20261220-164500', '2026-12-20T16:45:00Z', {
      boot: sharedBoot, vbmeta: makeVbmeta(0x22, 3), bootloader: stockSplash,
    }, { firmware: '4.6.21' });

    const filesSpy = vi.spyOn(store, 'files');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(newer.meta.id);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(filesSpy).toHaveBeenCalledTimes(1);
    s.close();
  });

  it('8. the older original is damaged: the newer one stays the pick, with a true sentence', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-8a');
    const boot1 = makeBoot(0x48);
    const vb0 = makeVbmeta(0x18, 0);
    const orig = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    const retry = await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: withVbmetaFlags(vb0, 3), bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    // 8a: corrupt boot in the older original (vbmeta still matches, full read fails)
    const raw = idb.fake.rawStore('s1-r3-8a', 'files');
    const origBoot = raw.get(`${orig.meta.id}/boot`) as BackupFile;
    const badBoot = origBoot.data.slice(); badBoot[0]! ^= 0xff;
    raw.set(`${orig.meta.id}/boot`, { ...origBoot, data: badBoot });

    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(retry.meta.id);
    expect(s.store.state.undo.ready).toBe(true);
    // True sentence: no false "picked an earlier backup" or "newest is damaged"
    expect(s.store.state.undo.fallbackNote).toBeUndefined();
    expect(s.store.state.undo.browserBackups?.find((o) => o.id === orig.meta.id)?.problem).toBe('damaged');
    s.close();

    // 8b: corrupt vbmeta in the older original (single-part read catches it, newer stays the pick)
    const store2 = new BackupStore('s1-r3-8b');
    const orig2 = await saveS1Backup(store2, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    });
    const retry2 = await saveS1Backup(store2, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot1, vbmeta: withVbmetaFlags(vb0, 3), bootloader: stockSplash,
    });
    const raw2 = idb.fake.rawStore('s1-r3-8b', 'files');
    const origVb = raw2.get(`${orig2.meta.id}/vbmeta`) as BackupFile;
    const badVb = origVb.data.slice(); badVb[300]! ^= 0xff;
    raw2.set(`${orig2.meta.id}/vbmeta`, { ...origVb, data: badVb });

    const filesSpy2 = vi.spyOn(store2, 'files');
    const { s: s2 } = makeRealS1Session(store2);
    await s2.openUndo();

    expect(s2.store.state.undo.selectedId).toBe(retry2.meta.id);
    expect(s2.store.state.undo.ready).toBe(true);
    expect(s2.store.state.undo.fallbackNote).toBeUndefined();
    expect(filesSpy2).toHaveBeenCalledTimes(1);
    s2.close();
  });

  it('9. never more than one full backup read for the pick, and single-part reads touch only vbmeta', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-9');
    const boot2 = makeBoot(0x49);
    const vb2 = makeVbmeta(0x19, 0);
    await saveS1Backup(store, 's1-backup-20261001-080000', '2026-10-01T08:00:00Z', {
      boot: makeBoot(0x30), vbmeta: makeVbmeta(0x01, 0), bootloader: stockSplash,
    }, { firmware: '4.5.00' });
    const clean = await saveS1Backup(store, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot2, vbmeta: vb2, bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    await saveS1Backup(store, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot2, vbmeta: withVbmetaFlags(vb2, 3), bootloader: stockSplash,
    }, { firmware: '4.6.20' });

    const filesSpy = vi.spyOn(store, 'files');
    const fileSpy = vi.spyOn(store, 'file');
    const { s } = makeRealS1Session(store);
    await s.openUndo();

    expect(s.store.state.undo.selectedId).toBe(clean.meta.id);
    expect(filesSpy).toHaveBeenCalledTimes(1);
    expect(filesSpy).toHaveBeenCalledWith(expect.objectContaining({ id: clean.meta.id }));
    expect(fileSpy.mock.calls.length).toBe(2);
    expect(fileSpy.mock.calls.every(([, part]) => part === 'vbmeta')).toBe(true);
    s.close();

    // Multiple older clean matches (distinct stock splashes): picks the newest clean match
    const storeMulti = new BackupStore('s1-r3-9-multi');
    const stockSplashB = bootResource((() => { const b = otherBootlogo(); b[54 + 2000]! ^= 0x55; return b; })());
    await saveS1Backup(storeMulti, 's1-backup-20261220-090000', '2026-12-20T09:00:00Z', {
      boot: boot2, vbmeta: vb2, bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    const newerClean = await saveS1Backup(storeMulti, 's1-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: boot2, vbmeta: vb2, bootloader: stockSplashB,
    }, { firmware: '4.6.20' });
    await saveS1Backup(storeMulti, 's1-backup-20261220-100500', '2026-12-20T10:05:00Z', {
      boot: boot2, vbmeta: withVbmetaFlags(vb2, 3), bootloader: stockSplashB,
    }, { firmware: '4.6.20' });
    const filesSpyMulti = vi.spyOn(storeMulti, 'files');
    const { s: sMulti } = makeRealS1Session(storeMulti);
    await sMulti.openUndo();
    expect(sMulti.store.state.undo.selectedId).toBe(newerClean.meta.id);
    expect(sMulti.store.state.undo.fallbackNote).toBe(SKIPPED_INCOMPLETE_NOTE);
    expect(filesSpyMulti).toHaveBeenCalledTimes(1);
    sMulti.close();
  });

  it('works on fallback after a damaged newest, on "Use browser backup", lets manual pick choose the newer copy, and does not guess on hashless older records', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('s1-r3-paths');
    const boot1 = makeBoot(0x50);
    const vb0 = makeVbmeta(0x20, 0);
    const clean = await saveS1Backup(store, 's1-backup-20261219-100000', '2026-12-19T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    const retry = await saveS1Backup(store, 's1-backup-20261219-100500', '2026-12-19T10:05:00Z', {
      boot: boot1, vbmeta: withVbmetaFlags(vb0, 3), bootloader: stockSplash,
    }, { firmware: '4.6.20' });
    const damagedNewest = await saveS1Backup(store, 's1-backup-20261220-120000', '2026-12-20T12:00:00Z', {
      boot: makeBoot(0x51), vbmeta: makeVbmeta(0x21, 0), bootloader: stockSplash,
    }, { firmware: '4.6.25' });

    const raw = idb.fake.rawStore('s1-r3-paths', 'files');
    const dBoot = raw.get(`${damagedNewest.meta.id}/boot`) as BackupFile;
    const flipped = dBoot.data.slice(); flipped[0]! ^= 0xff;
    raw.set(`${damagedNewest.meta.id}/boot`, { ...dBoot, data: flipped });

    // Fallback after damaged newest -> skips damagedNewest AND skips retry -> picks clean!
    const { s } = makeRealS1Session(store);
    await s.openUndo();
    expect(s.store.state.undo.selectedId).toBe(clean.meta.id);
    expect(s.store.state.undo.browserBackups?.find((o) => o.id === damagedNewest.meta.id)?.problem).toBe('damaged');

    // Manual pick of retry -> gets retry
    await s.undoSelectBrowser(retry.meta.id);
    expect(s.store.state.undo.selectedId).toBe(retry.meta.id);
    expect(s.store.state.undo.autoPicked).toBe(false);
    expect(s.store.state.undo.fallbackNote).toBeUndefined();

    // Switch to ZIP file, then click "Use browser backup" -> picks clean again!
    const zipBlob = backupZip(clean.meta, clean.files);
    await s.undoFromFile(new File([await zipBlob.arrayBuffer()], `${clean.meta.id}.zip`));
    expect(s.store.state.undo.source).toBe('file');
    await s.undoFromBrowser();
    expect(s.store.state.undo.source).toBe('browser');
    expect(s.store.state.undo.selectedId).toBe(clean.meta.id);
    s.close();

    // Old backup without metadata hashes: no guess, newest stays the pick (and zero single-part reads)
    const storeOld = new BackupStore('s1-r3-nohash');
    const origOld = await saveS1Backup(storeOld, 's1-backup-20261219-100000', '2026-12-19T10:00:00Z', {
      boot: boot1, vbmeta: vb0, bootloader: stockSplash,
    }, { stripHashes: true });
    const retryOld = await saveS1Backup(storeOld, 's1-backup-20261219-100500', '2026-12-19T10:05:00Z', {
      boot: boot1, vbmeta: withVbmetaFlags(vb0, 3), bootloader: stockSplash,
    });
    const fileSpyOld = vi.spyOn(storeOld, 'file');
    const { s: sOld } = makeRealS1Session(storeOld);
    await sOld.openUndo();
    expect(sOld.store.state.undo.selectedId).toBe(retryOld.meta.id);
    expect(sOld.store.state.undo.fallbackNote).toBeUndefined();
    expect(fileSpyOld).toHaveBeenCalledTimes(0);
    sOld.close();

    // Even if both candidate and older lack hashes, preferEarlier never guesses or reads parts
    const readPartSpy = vi.fn(async () => undefined);
    const hashlessCandidate = { ...retryOld.meta, files: retryOld.meta.files.map((f) => ({ ...f, sha256: '' })) };
    expect(await s1Plus.backup.preferEarlier!({ candidate: hashlessCandidate, older: [origOld.meta], readPart: readPartSpy })).toEqual([]);
    expect(readPartSpy).toHaveBeenCalledTimes(0);
  });
});
