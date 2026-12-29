import { expect, it, vi } from 'vitest';
import { backupFile, BackupStore, readBackupZip, sha256sums, type BackupMeta } from '../src/backup';
import { crc32, zipBlob } from '../src/zip';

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
