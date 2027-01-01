import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  BackupIntegrityError, BackupStore, STORAGE_COPY, backupContentKey, backupFile, backupZip, isBackupIdTaken,
  namedBackupZip, parseBackupDate, readAllFirmwareVersions, readBackupZip, readFirmwareVersion, readKernelLine,
  readNamedBackupZip, sha256sums, type BackupFile, type BackupMeta,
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
  const makeZip = (dir: string) => {
    const entry = (name: string, data: Uint8Array) => ({ name: `${dir}/${name}`, data, crc: crc32(data) });
    return zipBlob([entry('boot.img', boot.data), entry('SHA256SUMS', new TextEncoder().encode(sha256sums([boot])))]);
  };
  const known = { 'first-backup': 'First Panel', 'other-backup': 'Other Panel' };
  const zip = makeZip('first-backup-20261112-090000');

  // Without knownPrefixes: says what prefix to look for and omits the other-device sentence
  await expect(readBackupZip(zip, 'other-backup'))
    .rejects.toThrow('Choose the ZIP Kiln saved for this device. Its name starts with other-backup, unless you renamed it.');
  // With knownPrefixes and an exact match: names the other device from the catalog and what prefix to look for
  await expect(readBackupZip(zip, 'other-backup', known))
    .rejects.toThrow('This backup is for First Panel. Choose the one Kiln saved for this device. Its name starts with other-backup, unless you renamed it.');
  // Never leaks the folder name, and never matches partial/extended/unmatched/prototype prefixes
  for (const dir of [
    'first-backup-extra-20261112-090000',
    'first-backup-20261112-090000-copy',
    'first-backup-notimestamp',
    'private-vacation-photos',
    'constructor-20261112-090000',
  ]) {
    const err = await readBackupZip(makeZip(dir), 'other-backup', known).catch((e: Error) => e.message);
    expect(err).toBe("This ZIP isn't a Kiln backup. Choose the one Kiln saved for this device. Its name starts with other-backup, unless you renamed it.");
    expect(err).not.toContain(dir);
  }
  // Order of checks: diagnostic ZIP still fails as diagnostic before expectedPrefix
  await expect(readBackupZip(makeZip('first-backup-diagnostic-20261112-090000'), 'other-backup', known))
    .rejects.toThrow('This diagnostic ZIP cannot be used for Undo.');
  // Matching prefix stays strictly accepted
  expect((await readBackupZip(zip, 'first-backup', known)).files.get('boot')).toEqual(boot.data);
});

it('readNamedBackupZip checks expectedPrefix against knownPrefixes and keeps flat restore zips working', async () => {
  const parts = [{ filename: 'manifest.json', data: new TextEncoder().encode('{}') }];
  const known = { 'first-backup': 'First Panel', 'in-place': 'In-Place Device' };

  const flat = await namedBackupZip(parts);
  expect((await readNamedBackupZip(flat, 'in-place', known)).files).toHaveLength(1);

  const matching = await namedBackupZip(parts, { dir: 'in-place-20261112-090000' });
  expect((await readNamedBackupZip(matching, 'in-place', known)).dir).toBe('in-place-20261112-090000');

  const otherModel = await namedBackupZip(parts, { dir: 'first-backup-20261112-090000' });
  await expect(readNamedBackupZip(otherModel, 'in-place', known))
    .rejects.toThrow('This backup is for First Panel. Choose the one Kiln saved for this device. Its name starts with in-place, unless you renamed it.');

  const unrelated = await namedBackupZip(parts, { dir: 'secret-personal-folder' });
  const err = await readNamedBackupZip(unrelated, 'in-place', known).catch((e: Error) => e.message);
  expect(err).toBe("This ZIP isn't a Kiln backup. Choose the one Kiln saved for this device. Its name starts with in-place, unless you renamed it.");
  expect(err).not.toContain('secret-personal-folder');

  const diag = await namedBackupZip(parts, { dir: 'first-backup-diagnostic-20261112-090000' });
  await expect(readNamedBackupZip(diag, 'in-place', known))
    .rejects.toThrow('This diagnostic ZIP cannot be used for Undo.');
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

    // ZIP backup.json carries firmware automatically when present, and readBackupZip returns it
    const zip = backupZip(all[0]!, await store.files(all[0]!));
    const text = new TextDecoder().decode(await zip.arrayBuffer());
    expect(text).toContain('"firmware": "NSPanel120P_3.7.0"');
    const parsed = await readBackupZip(zip, 'panel-backup');
    expect(parsed.firmware).toBe('NSPanel120P_3.7.0');
    // Older ZIP without firmware leaves parsed.firmware undefined
    const older = all.at(1);
    if (!older) throw new Error('missing older backup');
    const oldZip = backupZip(older, await store.files(older));
    expect((await readBackupZip(oldZip, 'panel-backup')).firmware).toBeUndefined();
  });

  it('reads all readable firmware properties in order for multi-property matching', async () => {
    const panel = {
      run: async (cmd: string) => {
        const prop = cmd.replace(/^getprop /, '');
        if (prop === 'ro.build.display.id') return { out: '4.7.0\n', code: 0 };
        if (prop === 'ro.product.version') return { out: 'ns_relay_4.7.0\n', code: 0 };
        return { out: 'err\n', code: 1 };
      },
    };
    expect(await readAllFirmwareVersions(panel, ['ro.build.display.id', 'ro.product.version', 'ro.broken'])).toEqual([
      '4.7.0',
      'ns_relay_4.7.0',
    ]);
  });

  it('reads firmware version using frame props with ro.build.display.id fallback, ignores non-zero exit codes, and bounds each property separately', async () => {
    const panel = (props: Record<string, { out: string; code?: number }>) => ({
      run: async (cmd: string) => {
        const entry = props[cmd.replace(/^getprop /, '')];
        return { out: `${entry?.out ?? ''}\n`, code: entry?.code ?? 0 };
      },
    });
    expect(await readFirmwareVersion(panel({
      'ro.product.version': { out: 'NSPanel120P_3.7.0' },
      'ro.build.display.id': { out: 'OPM8' },
    }), ['ro.product.version'])).toBe('NSPanel120P_3.7.0');
    expect(await readFirmwareVersion(panel({
      'ro.build.display.id': { out: '4.7.0' },
    }), ['ro.product.version'])).toBe('4.7.0');
    expect(await readFirmwareVersion(panel({}), ['ro.product.version'])).toBeUndefined();

    // Non-zero exit code is ignored even if stdout has text
    expect(await readFirmwareVersion(panel({
      'ro.product.version': { out: 'error: permission denied', code: 1 },
      'ro.build.display.id': { out: '4.7.0', code: 0 },
    }), ['ro.product.version'])).toBe('4.7.0');

    // One slow property hitting its per-property timeout never cancels the remaining properties
    const slowFirst = {
      run: (cmd: string, signal?: AbortSignal) => new Promise<{ out: string; code: number }>((resolve, reject) => {
        if (cmd === 'getprop ro.slow.prop') {
          signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
          return;
        }
        resolve({ out: 'vCally.8f774e3\n', code: 0 });
      }),
    };
    expect(await readFirmwareVersion(slowFirst, ['ro.slow.prop', 'ro.build.version.incremental'], { perPropMs: 30 })).toBe('vCally.8f774e3');
  });

  it('computes content keys for identical backups, groups by restore parts only when given, and rejects impossible dates / sorts unknown dates last', async () => {
    const a = await makeRecord('panel-backup-20261112-090000', '2026-11-12T09:00:00Z', { boot: new Uint8Array([1, 2]), vbmeta: new Uint8Array([3]), env: new Uint8Array([10]) });
    const b = await makeRecord('panel-backup-20261220-164500', '2026-12-20T16:45:00Z', { vbmeta: new Uint8Array([3]), boot: new Uint8Array([1, 2]), env: new Uint8Array([99]) });
    const c = await makeRecord('panel-backup-20261221-164500', '2026-12-21T16:45:00Z', { boot: new Uint8Array([9, 9]), vbmeta: new Uint8Array([3]), env: new Uint8Array([99]) });
    // Full-file fingerprint sees env difference; restore-parts fingerprint collapses a and b
    expect(backupContentKey(a.meta)).not.toBe(backupContentKey(b.meta));
    expect(backupContentKey(a.meta, ['boot', 'vbmeta'])).toBe(backupContentKey(b.meta, ['boot', 'vbmeta']));
    expect(backupContentKey(a.meta, ['boot', 'vbmeta'])).not.toBe(backupContentKey(c.meta, ['boot', 'vbmeta']));
    expect(backupContentKey(a.meta, ['boot', 'vbmeta', 'missing'])).toBeUndefined();

    // Impossible dates rejected, unknown dates always sort last behind any real date
    expect(parseBackupDate({ id: 'panel-backup-20261112-090000', created: '' })?.getFullYear()).toBe(2026);
    expect(parseBackupDate({ id: 'panel-backup-20261301-090000', created: '' })).toBeUndefined(); // month 13
    expect(parseBackupDate({ id: 'panel-backup-20260230-090000', created: '' })).toBeUndefined(); // Feb 30
    expect(parseBackupDate({ id: 'panel-backup-20261112-250000', created: '' })).toBeUndefined(); // hour 25
    expect(parseBackupDate({ id: 'panel-backup-nodate', created: 'not-a-date' })).toBeUndefined();
    expect(parseBackupDate({ id: 'panel-backup-nodate', created: '2026-02-30T10:00:00Z' })).toBeUndefined();

    // Every ISO form a backup can carry, and its limits
    for (const [created, want] of [
      ['2026-12-20', '2026-12-20T00:00:00.000Z'],
      ['2026-12-20T16:45Z', '2026-12-20T16:45:00.000Z'],
      ['2026-12-20T16:45:09Z', '2026-12-20T16:45:09.000Z'],
      ['2026-12-20T16:45:09.123Z', '2026-12-20T16:45:09.123Z'],
      ['2026-12-20T16:45:09+02:00', '2026-12-20T14:45:09.000Z'],
    ] as const) expect(parseBackupDate({ id: 'panel-backup-nodate', created })?.toISOString()).toBe(want);
    expect(parseBackupDate({ id: 'panel-backup-nodate', created: '2026-12-20T24:00:00Z' })).toBeUndefined();

    // A long junk string is never read as a date: the id's own date counts
    const junk = `2026-12-20T16:45:09.${'1'.repeat(200_000)}x`;
    expect(parseBackupDate({ id: 'panel-backup-nodate', created: junk })).toBeUndefined();
    expect(parseBackupDate({ id: 'panel-backup-20261112-090000', created: junk })?.getMonth()).toBe(10);

    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('date-order-db');
    const validOld = await makeRecord('panel-backup-20250101-080000', '2025-01-01T08:00:00Z', { boot: new Uint8Array([1]) });
    const badMonth = await makeRecord('panel-backup-20261301-090000', '', { boot: new Uint8Array([2]) });
    const unknownZ = await makeRecord('zzz-panel-backup-nodate', 'not-a-date', { boot: new Uint8Array([3]) });
    await store.save(unknownZ.meta, unknownZ.files);
    await store.save(badMonth.meta, badMonth.files);
    await store.save(validOld.meta, validOld.files);
    expect((await store.originals())[0]!.id).toBe(validOld.meta.id);
    expect((await store.original())?.id).toBe(validOld.meta.id);
  });

  it('aborts the whole save transaction on a synchronous throw (DataCloneError) and on QuotaExceededError without committing half a backup', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('fault-db');
    const rec = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: new Uint8Array([1, 2, 3]),
      vbmeta: new Uint8Array([4, 5, 6]),
    });

    // Synchronous throw on the second file's add() must abort the whole tx so neither meta nor boot commits
    idb.fake.faults.onSyncWrite = (storeName, _op, key) => {
      if (storeName === 'files' && key.endsWith('/vbmeta')) {
        throw new DOMException('Data cannot be cloned', 'DataCloneError');
      }
    };
    await expect(store.save(rec.meta, rec.files)).rejects.toThrow(/Data cannot be cloned/);
    expect(idb.fake.rawStore('fault-db', 'meta').size).toBe(0);
    expect(idb.fake.rawStore('fault-db', 'files').size).toBe(0);

    // QuotaExceededError on async write aborts atomically too
    idb.fake.faults = {
      onWriteError: (storeName, _op, key) =>
        storeName === 'files' && key.endsWith('/vbmeta') ? new DOMException('Quota exceeded', 'QuotaExceededError') : undefined,
    };
    await expect(store.save(rec.meta, rec.files)).rejects.toThrow(/Quota exceeded/);
    expect(idb.fake.rawStore('fault-db', 'meta').size).toBe(0);
    expect(idb.fake.rawStore('fault-db', 'files').size).toBe(0);

    // Clear faults: save succeeds and read error surfaces cleanly
    idb.fake.faults = {};
    await store.save(rec.meta, rec.files);
    idb.fake.faults = { onReadError: () => new DOMException('IO error', 'UnknownError') };
    await expect(store.files(rec.meta)).rejects.toThrow(/IO error/);
  });

  it('serializes concurrent readwrite transactions on overlapping stores so two tabs racing the same id never overwrite', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const tab1 = new BackupStore('race-db');
    const tab2 = new BackupStore('race-db');
    const r1 = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { boot: new Uint8Array([0x11]) });
    const r2 = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { boot: new Uint8Array([0x22]) });

    const settled = await Promise.allSettled([tab1.save(r1.meta, r1.files), tab2.save(r2.meta, r2.files)]);
    expect(settled.filter((s) => s.status === 'fulfilled')).toHaveLength(1);
    const rejected = settled.find((s) => s.status === 'rejected') as PromiseRejectedResult;
    expect(isBackupIdTaken(rejected.reason)).toBe(true);
    expect((await tab1.files(r1.meta))[0]!.data).toEqual(new Uint8Array([0x11]));
  });

  it('deletes only the storage copies shown, never a backup, a loader snapshot, or a copy saved in another tab afterward', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('storage-copy-db');
    const bytes = new Uint8Array([1, 2, 3, 4]);
    const records = [
      await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', { boot: bytes }),
      await makeRecord('panel-backup-loader-1', '2026-12-20T10:00:01Z', { loader: bytes }, { checkpoint: true }),
      await makeRecord('panel-backup-before-undo-1', '2026-12-20T10:00:02Z', { [STORAGE_COPY]: bytes }, { checkpoint: true }),
      await makeRecord('panel-backup-before-undo-2', '2026-12-20T10:00:03Z', { [STORAGE_COPY]: bytes }, { checkpoint: true }),
    ];
    for (const r of records.slice(0, 3)) await store.save(r.meta, r.files);
    const shown = await store.storageCopies();
    const newer = records[3]!;
    await new BackupStore('storage-copy-db').save(newer.meta, newer.files);
    const ids = async () => (await store.list()).map((m) => m.id);

    expect((await store.storageCopies()).map((m) => m.id)).toEqual(['panel-backup-before-undo-2', 'panel-backup-before-undo-1']);
    await store.deleteStorageCopies(shown);
    expect(await ids()).toEqual(['panel-backup-20261220-100000', 'panel-backup-loader-1', 'panel-backup-before-undo-2']);
    await store.deleteStorageCopies(await store.list());
    expect(await ids()).toEqual(['panel-backup-20261220-100000', 'panel-backup-loader-1']);
    // the bytes are gone too, and the others' are all there
    expect([...idb.fake.rawStore('storage-copy-db', 'files').keys()]).toEqual(['panel-backup-20261220-100000/boot', 'panel-backup-loader-1/loader']);
    for (const r of records.slice(0, 2)) expect((await store.files(r.meta))[0]!.data).toEqual(bytes);
  });

  it('file(meta, part) reads and hash-checks a single part without reading the others, and returns undefined without a hash', async () => {
    const idb = installFakeIdb(); restoreIdb = idb.restore;
    const store = new BackupStore('single-part-db');
    const rec = await makeRecord('panel-backup-20261220-100000', '2026-12-20T10:00:00Z', {
      boot: new Uint8Array([1, 2, 3, 4]),
      vbmeta: new Uint8Array([9, 8, 7, 6]),
    });
    await store.save(rec.meta, rec.files);

    // Corrupt boot, but vbmeta is still intact: single-part read of vbmeta succeeds without touching boot.
    const raw = idb.fake.rawStore('single-part-db', 'files');
    const bootEntry = raw.get(`${rec.meta.id}/boot`) as BackupFile;
    raw.set(`${rec.meta.id}/boot`, { ...bootEntry, data: new Uint8Array([0, 0, 0, 0]) });

    const vb = await store.file(rec.meta, 'vbmeta');
    expect(vb?.data).toEqual(new Uint8Array([9, 8, 7, 6]));

    // Corrupt vbmeta -> throws BackupIntegrityError just like files()
    const vbEntry = raw.get(`${rec.meta.id}/vbmeta`) as BackupFile;
    raw.set(`${rec.meta.id}/vbmeta`, { ...vbEntry, data: new Uint8Array([9, 8, 7, 0]) });
    await expect(store.file(rec.meta, 'vbmeta')).rejects.toBeInstanceOf(BackupIntegrityError);

    // Missing part or hashless legacy metadata -> returns undefined
    expect(await store.file(rec.meta, 'nonexistent')).toBeUndefined();
    const noHash: BackupMeta = { ...rec.meta, files: rec.meta.files.map((f) => ({ ...f, sha256: '' })) };
    expect(await store.file(noHash, 'vbmeta')).toBeUndefined();
  });

  it('readAllFirmwareVersions retries once on throw or non-zero exit, never retries empty exit 0, and moves on after two failures', async () => {
    const calls: string[] = [];
    let throwOnce = true;
    let nonZeroOnce = true;
    const panel = {
      run: async (cmd: string) => {
        calls.push(cmd);
        if (cmd === 'getprop persist.sys.ver') {
          if (throwOnce) { throwOnce = false; throw new Error('timed out'); }
          return { out: '4.6.20\n', code: 0 };
        }
        if (cmd === 'getprop ro.vendor.ver') {
          if (nonZeroOnce) { nonZeroOnce = false; return { out: '', code: 1 }; }
          return { out: 'vendor-4.6.20\n', code: 0 };
        }
        if (cmd === 'getprop ro.empty.prop') return { out: '\n', code: 0 };
        if (cmd === 'getprop ro.always.fail') return { out: '', code: 1 };
        if (cmd === 'getprop ro.build.display.id') return { out: 'BUILD-1\n', code: 0 };
        return { out: '', code: 0 };
      },
    };
    const versions = await readAllFirmwareVersions(panel, ['persist.sys.ver', 'ro.vendor.ver', 'ro.empty.prop', 'ro.always.fail']);
    expect(versions).toEqual(['4.6.20', 'vendor-4.6.20', 'BUILD-1']);
    expect(calls.filter((c) => c === 'getprop persist.sys.ver')).toHaveLength(2);
    expect(calls.filter((c) => c === 'getprop ro.vendor.ver')).toHaveLength(2);
    expect(calls.filter((c) => c === 'getprop ro.empty.prop')).toHaveLength(1);
    expect(calls.filter((c) => c === 'getprop ro.always.fail')).toHaveLength(2);
    expect(calls.filter((c) => c === 'getprop ro.build.display.id')).toHaveLength(1);
  });
});

describe('readKernelLine', () => {
  const panel = (answers: Record<string, (string | Error)[]>) => {
    const sent: string[] = [];
    return { sent, run: async (cmd: string) => {
      sent.push(cmd);
      const a = answers[cmd]?.shift();
      if (a instanceof Error) throw a;
      return { out: a ?? '', code: a === undefined ? 1 : 0 };
    } };
  };

  it('asks for the release and the build only, never the hostname', async () => {
    const p = panel({ 'uname -r': ['4.19.232\r\n'], 'uname -v': ['#66 SMP PREEMPT Wed Oct 15 09:55:57 UTC 2025\n'] });
    expect(await readKernelLine(p)).toEqual({ release: '4.19.232', build: '#66 SMP PREEMPT Wed Oct 15 09:55:57 UTC 2025' });
    expect(p.sent).toEqual(['uname -r', 'uname -v']);
  });

  it('tries each once more, then says nothing rather than half', async () => {
    expect(await readKernelLine(panel({ 'uname -r': [new Error('timeout'), '4.19.232'], 'uname -v': ['#66'] }))).toEqual({ release: '4.19.232', build: '#66' });
    const p = panel({ 'uname -r': ['4.19.232'] });
    expect(await readKernelLine(p)).toBeUndefined();
    expect(p.sent).toEqual(['uname -r', 'uname -v', 'uname -v']);
  });
});
