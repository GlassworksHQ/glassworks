// idbInPlaceStore keeps each record as `<serial>-<digest>`; the way back reads the key back from that id (#944).
import { describe, expect, it } from 'vitest';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { idbInPlaceStore, inPlaceKey } from '../src/device/inPlace';

const SHA = 'ab'.repeat(32);

describe('in-place saves across tabs', () => {
  const bundle = Uint8Array.of(1, 2);
  const files = [{ filename: 'restore.sparse', data: Uint8Array.of(3, 4) }];

  it('keeps both updates when a restore point and a copy mark overlap (#5180)', async () => {
    const { restore } = installFakeIdb();
    try {
      const a = idbInPlaceStore('test'), b = idbInPlaceStore('test');
      await a.putBundle('fixture', SHA, bundle);
      await Promise.all([a.putRestore('fixture', SHA, files), b.markCopied('fixture', SHA, SHA)]);
      const reopened = idbInPlaceStore('test');
      expect(await reopened.getBundle('fixture', SHA)).toEqual(bundle);
      expect(await reopened.getRestore('fixture', SHA)).toEqual(files);
      expect(await reopened.copied('fixture', SHA, SHA)).toBe(true);
    } finally { restore(); }
  });

  it('rolls back the index and all files when a later write fails', async () => {
    const { fake, restore } = installFakeIdb();
    try {
      const store = idbInPlaceStore('test');
      await store.putBundle('fixture', SHA, bundle);
      fake.faults.onWriteError = (_, __, key) => key.endsWith('/manifest.json')
        ? new DOMException('full', 'QuotaExceededError') : undefined;
      await expect(store.putRestore('fixture', SHA, [...files, { filename: 'manifest.json', data: bundle }]))
        .rejects.toMatchObject({ name: 'QuotaExceededError' });
      expect(await store.getBundle('fixture', SHA)).toEqual(bundle);
      expect(await store.latestRestore()).toBeUndefined();
      expect(fake.rawStore('test', 'files').size).toBe(1);
    } finally { restore(); }
  });
});

describe('inPlaceKey', () => {
  it('a bundle\'s restore point: the serial and the bundle digest', () => {
    expect(inPlaceKey({ id: `SER1-${SHA}`, serial: 'SER1' })).toEqual({ serial: 'SER1', digest: SHA });
  });

  it('a restore point the person imported keeps its restore- prefix, so getRestore finds it again after a reload', () => {
    expect(inPlaceKey({ id: `SER1-restore-${SHA}`, serial: 'SER1' })).toEqual({ serial: 'SER1', digest: `restore-${SHA}` });
  });

  it('a serial with a dash in it stays whole', () => {
    expect(inPlaceKey({ id: `AB-12-restore-${SHA}`, serial: 'AB-12' })).toEqual({ serial: 'AB-12', digest: `restore-${SHA}` });
    expect(inPlaceKey({ id: `AB-12-${SHA}`, serial: 'AB-12' })).toEqual({ serial: 'AB-12', digest: SHA });
  });

  it('a record with no serial: read from the id, restore- prefix included', () => {
    expect(inPlaceKey({ id: `SER1-restore-${SHA}` })).toEqual({ serial: 'SER1', digest: `restore-${SHA}` });
    expect(inPlaceKey({ id: `SER1-${SHA}` })).toEqual({ serial: 'SER1', digest: SHA });
  });
});
