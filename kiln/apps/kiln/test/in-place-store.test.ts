// idbInPlaceStore keeps each record as `<serial>-<digest>`; the way back reads the key back from that id (#944).
import { describe, expect, it } from 'vitest';
import { installFakeIdb } from '../../../packages/kiln-core/test/fakeIdb';
import { idbInPlaceStore, inPlaceKey, memoryInPlaceStore } from '../src/device/inPlace';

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
      expect(await store.restores()).toEqual([]);
      expect(fake.rawStore('test', 'files').size).toBe(1);
    } finally { restore(); }
  });
});

describe('a restore point in storage that fails', () => {
  const files = [{ filename: 'restore.sparse', data: Uint8Array.of(3, 4) }];
  // each fault gives up after many tries, so a save that keeps looking for a free place fails here instead of hanging
  const LIMIT = 60;

  it.each(['open', 'list'])('is refused at once when the browser can\'t %s it', async (what) => {
    const { fake, restore } = installFakeIdb();
    try {
      const store = idbInPlaceStore('test');
      await store.putRestore('fixture', SHA, files);
      let asked = 0;
      const no = new DOMException('storage off', 'InvalidStateError');
      if (what === 'list') fake.faults.onReadError = (_, op) => (op === 'getAll' && asked++ < LIMIT ? no : undefined);
      else {
        const open = fake.open.bind(fake);
        fake.open = (...a) => {
          if (asked++ >= LIMIT) return open(...a);
          const r = { error: no } as unknown as IDBOpenDBRequest;
          queueMicrotask(() => r.onerror?.(new Event('error')));
          return r;
        };
      }
      await expect(store.putRestore('fixture', SHA, files)).rejects.toMatchObject({ name: 'InvalidStateError' });
      expect(asked).toBe(1);
    } finally { restore(); }
  });

  it('goes beside one that is listed but can\'t be read, and leaves that one alone', async () => {
    const { fake, restore } = installFakeIdb();
    try {
      const store = idbInPlaceStore('test');
      await store.putRestore('fixture', SHA, files);
      fake.faults.onReadError = (_, op, key) => (op === 'get' && key?.startsWith(`fixture-${SHA}/`) ? new DOMException('the disk said no', 'UnknownError') : undefined);
      expect(await store.putRestore('fixture', SHA, files)).toBe(`${SHA}.2`);
      fake.faults = {};
      expect(await store.getRestore('fixture', SHA)).toEqual(files);
      expect(await store.getRestore('fixture', `${SHA}.2`)).toEqual(files);
    } finally { restore(); }
  });
});

describe.each([['IndexedDB', true], ['memory', false]] as const)('a kept restore point is never written over (%s)', (_what, idb) => {
  const manifest = (createdAt: string, x: object = {}) => ({ filename: 'manifest.json', data: new TextEncoder().encode(JSON.stringify({ version: 1, createdAt, ...x })) });
  const image = (n: number) => ({ filename: 'restore.sparse', data: Uint8Array.of(n) });
  const open = () => (idb ? idbInPlaceStore('test') : memoryInPlaceStore());

  it('another under the same digest goes beside it, the same one again changes nothing, and the last made comes first', async () => {
    const { restore } = installFakeIdb();
    try {
      const store = open();
      const first = [image(1), manifest('2026-01-01T00:00:00.000Z')], second = [image(2), manifest('2026-02-01T00:00:00.000Z')];
      expect(await store.putRestore('AB-12', SHA, first)).toBe(SHA);
      expect(await store.putRestore('AB-12', SHA, second)).toBe(`${SHA}.2`);
      expect(await store.putRestore('AB-12', SHA, [image(1), manifest('2026-03-01T00:00:00.000Z')])).toBe(SHA);
      expect(await store.putRestore('AB-12', SHA, [image(1), manifest('2026-03-01T00:00:00.000Z', { written: 'x' })])).toBe(`${SHA}.3`);
      // a mark or a bundle that joins the first later doesn't make it the newest
      await store.markCopied('AB-12', SHA, SHA);
      await store.putBundle('AB-12', SHA, Uint8Array.of(9));
      expect(await store.getRestore('AB-12', SHA)).toEqual(first);
      expect(await store.getRestore('AB-12', `${SHA}.2`)).toEqual(second);
      if (idb) expect((await store.restores()).map((x) => x.digest)).toEqual([`${SHA}.3`, `${SHA}.2`, SHA]);
    } finally { restore(); }
  });

  it('two tabs at once keep both', async () => {
    const { restore } = installFakeIdb();
    try {
      const a = open(), b = idb ? open() : a;
      const at = await Promise.all([a.putRestore('S', SHA, [image(1)]), b.putRestore('S', SHA, [image(2)])]);
      expect([...at].sort()).toEqual([SHA, `${SHA}.2`]);
      expect(await a.getRestore('S', at[0])).toEqual([image(1)]);
      expect(await a.getRestore('S', at[1])).toEqual([image(2)]);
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
