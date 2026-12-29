import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  BackupIntegrityError, BackupStore, backupContentKey, backupFile, backupZip, isBackupIdTaken,
  parseBackupDate, readBackupZip, readFirmwareVersion, sha256sums, type BackupFile, type BackupMeta,
} from '../src/backup';
import { crc32, zipBlob } from '../src/zip';
import { installFakeIdb } from './fakeIdb';

let restoreIdb: (() => void) | undefined;
afterEach(() => { restoreIdb?.(); restoreIdb = undefined; });

async function makeRecord(id: string, created: string, bytes: Record<string, Uint8Array>, extra: Partial<BackupMeta> = {}) {
  const files = await Promise.all(Object.entries(bytes).map(([p, d]) => backupFile(p, d)));
  const meta: BackupMeta = {
    id, created, bootWasPatched: false,
    files: files.map((f) => ({ part: f.part, size: f.data.length, sha256: f.sha256 })),
    ...extra,
  };
  return { meta, files };
}

it('never offers a loader-only snapshot as the original Undo backup', async () => {
  const store = new BackupStore('test');
  const snapshot: BackupMeta = { id: 'snapshot', created: '', bootWasPatched: false, checkpoint: true, files: [] };
  const list = vi.spyOn(store, 'list').mockResolvedValue([snapshot]);
  expect(await store.original()).toBeUndefined();
  const original = { id: 'complete', created: '', bootWasPatched: false, files: [] };
  list.mockResolvedValue([snapshot, { ...original, bootWasPatched: true }, original]);
  expect(await store.original()).toEqual(original);
});

it('requires one folder and one hash for every image in a backup', async () => {
  const entry = (name: string, data: Uint8Array) => ({ name, data, crc: crc32(data) });
  const boot = await backupFile('boot', new Uint8Array([1, 2]));
  const file = entry('test/boot.img', boot.data);
  const sums = (count: number) => entry('test/SHA256SUMS', new TextEncoder().encode(sha256sums([boot]).repeat(count)));
  await expect(readBackupZip(zipBlob([file, sums(1), entry('test/misc.img', boot.data)]))).rejects.toThrow(/missing from/);
  await expect(readBackupZip(zipBlob([file, sums(2)]))).rejects.toThrow(/Duplicate partition/);
  await expect(readBackupZip(zipBlob([file, sums(1), sums(1)]))).rejects.toThrow(/Duplicate SHA256SUMS/);
  await expect(readBackupZip(zipBlob([{ ...file, name: 'other/boot.img' }, sums(1)]))).rejects.toThrow(/single backup folder/);
});

it('checks the model even without backup.json and accepts a matching older ZIP', async () => {
  const boot = await backupFile('boot', new Uint8Array([1, 2]));
  const entry = (name: string, data: Uint8Array) => ({ name: `first-backup-20261112-090000/${name}`, data, crc: crc32(data) });
  const zip = zipBlob([entry('boot.img', boot.data), entry('SHA256SUMS', new TextEncoder().encode(sha256sums([boot])))]);
  await expect(readBackupZip(zip, 'other-backup')).rejects.toThrow(/another model/);
  expect((await readBackupZip(zip, 'first-backup')).files.get('boot')).toEqual(boot.data);
});

describe('BackupStore atomic saving, ordering, integrity, and firmware metadata', () => {
  it('picks the newest unpatched backup as original() (install A -> stock update -> install B)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('panel-backups');
    const a = await makeRecord('panel-backup-20261110-090000', '2026-11-10T09:00:00Z', { boot: new Uint8Array([1, 1, 1]) }, { firmware: '4.5.80' });
    const repatch = await makeRecord('panel-backup-20261115-090000', '2026-11-15T09:00:00Z', { boot: new Uint8Array([9, 9, 9]) }, { bootWasPatched: true });
    const b = await makeRecord('panel-backup-20261220-120000', '2026-12-20T12:00:00Z', { boot: new Uint8Array([2, 2, 2]) }, { firmware: '4.6.20' });
    await store.save(a.meta, a.files);
    await store.save(repatch.meta, repatch.files);
    await store.save(b.meta, b.files);

    expect((await store.original())?.id).toBe(b.meta.id);
    expect((await store.originals()).map((m) => m.id)).toEqual([b.meta.id, a.meta.id]);
  });

  it('atomically refuses overwriting an existing id from a second store instance and rolls back the whole transaction', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const tab1 = new BackupStore('shared-db');
    const tab2 = new BackupStore('shared-db');
    const first = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { boot: new Uint8Array([1, 2, 3, 4]) });
    const second = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { extra: new Uint8Array([7]) });

    await tab1.save(first.meta, first.files);
    const err = await tab2.save(second.meta, second.files).catch((e) => e);
    expect(isBackupIdTaken(err)).toBe(true);

    // Existing record and its bytes stay untouched, and the aborted tx's extra part was rolled back.
    const read = await tab1.files(first.meta);
    expect(read[0]!.data).toEqual(new Uint8Array([1, 2, 3, 4]));
    expect(idb.fake.rawStore('shared-db', 'files').has(`${first.meta.id}/extra`)).toBe(false);
  });

  it('replaces explicitly only when { replace: true } is passed (for in-place restore points)', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('inplace-db');
    const v1 = await makeRecord('serial-digest', '2026-12-20T10:00:00Z', { bundle: new Uint8Array([1, 2]) });
    const v2 = await makeRecord('serial-digest', '2026-12-20T10:01:00Z', { bundle: new Uint8Array([3, 4, 5]) });
    await store.save(v1.meta, v1.files, { replace: true });
    await store.save(v2.meta, v2.files, { replace: true });
    expect((await store.files(v2.meta))[0]!.data).toEqual(new Uint8Array([3, 4, 5]));
  });

  it('verifies every part name, byte size, and live SHA-256 on files() and throws BackupIntegrityError on tampering', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('integrity-db');
    const rec = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: new Uint8Array([10, 20, 30, 40]),
      vbmeta: new Uint8Array([1, 2]),
    });
    await store.save(rec.meta, rec.files);
    expect((await store.files(rec.meta)).map((f) => f.part)).toEqual(['boot', 'vbmeta']);

    const raw = idb.fake.rawStore('integrity-db', 'files');
    const key = `${rec.meta.id}/boot`;
    const clean = raw.get(key) as BackupFile;

    // 1. Single bit flip in data
    const flipped = new Uint8Array(clean.data); flipped[0]! ^= 0x01;
    raw.set(key, { ...clean, data: flipped });
    await expect(store.files(rec.meta)).rejects.toBeInstanceOf(BackupIntegrityError);

    // 2. Wrong size
    raw.set(key, { ...clean, data: new Uint8Array([10, 20]) });
    await expect(store.files(rec.meta)).rejects.toBeInstanceOf(BackupIntegrityError);

    // 3. Wrong part name
    raw.set(key, { ...clean, part: 'vbmeta' });
    await expect(store.files(rec.meta)).rejects.toBeInstanceOf(BackupIntegrityError);

    // 4. Missing file
    raw.delete(key);
    await expect(store.files(rec.meta)).rejects.toBeInstanceOf(BackupIntegrityError);
  });

  it('setFirmware updates only firmware on one record without touching files, and old records without firmware still read', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('fw-db');
    const oldRec = await makeRecord('panel-backup-20261101-080000', '2026-11-01T08:00:00Z', { boot: new Uint8Array([5, 6, 7]) });
    const newRec = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { boot: new Uint8Array([8, 9, 10]) });
    await store.save(oldRec.meta, oldRec.files);
    await store.save(newRec.meta, newRec.files);

    await store.setFirmware(newRec.meta.id, 'NSPanel120P_3.7.0');
    const all = await store.originals();
    expect(all[0]!.firmware).toBe('NSPanel120P_3.7.0');
    expect(all[1]!.firmware).toBeUndefined();
    expect((await store.files(all[0]!))[0]!.data).toEqual(new Uint8Array([8, 9, 10]));
    expect((await store.files(all[1]!))[0]!.data).toEqual(new Uint8Array([5, 6, 7]));

    // ZIP backup.json carries firmware automatically when present
    const zip = backupZip(all[0]!, await store.files(all[0]!));
    const text = new TextDecoder().decode(await zip.arrayBuffer());
    expect(text).toContain('"firmware": "NSPanel120P_3.7.0"');
  });

  it('reads firmware version using frame props with ro.build.display.id fallback', async () => {
    const panel = (props: Record<string, string>) => ({
      run: async (cmd: string) => ({ out: `${props[cmd.replace(/^getprop /, '')] ?? ''}\n`, code: 0 }),
    });
    expect(await readFirmwareVersion(panel({ 'ro.product.version': 'NSPanel120P_3.7.0', 'ro.build.display.id': 'OPM8' }), ['ro.product.version'])).toBe('NSPanel120P_3.7.0');
    expect(await readFirmwareVersion(panel({ 'ro.build.display.id': '4.7.0' }), ['ro.product.version'])).toBe('4.7.0');
    expect(await readFirmwareVersion(panel({}), ['ro.product.version'])).toBeUndefined();
  });

  it('computes content keys for identical backups and parses backup dates from created or id', async () => {
    const a = await makeRecord('panel-backup-20261112-090000', '2026-11-12T09:00:00Z', { boot: new Uint8Array([1, 2]), vbmeta: new Uint8Array([3]) });
    const b = await makeRecord('panel-backup-20261220-164500', '2026-12-20T16:45:00Z', { vbmeta: new Uint8Array([3]), boot: new Uint8Array([1, 2]) });
    const c = await makeRecord('panel-backup-20261221-164500', '2026-12-21T16:45:00Z', { boot: new Uint8Array([9, 9]), vbmeta: new Uint8Array([3]) });
    expect(backupContentKey(a.meta)).toBe(backupContentKey(b.meta));
    expect(backupContentKey(a.meta)).not.toBe(backupContentKey(c.meta));
    expect(parseBackupDate({ id: 'panel-backup-20261112-090000', created: '' })?.getFullYear()).toBe(2026);
  });
});
