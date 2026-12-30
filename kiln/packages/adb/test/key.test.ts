import { afterEach, describe, expect, it, vi } from 'vitest';
import { MemoryKeyStorage, MovedKeyStorage, adbKeyFromPkcs8, exportAdbKey, loadOrCreateAdbKey, pemToPkcs8, pkcs8ToPem, IndexedDbKeyStorage, KeyStorageError } from '../src';

describe('adb key', () => {
  it('is created once, kept, and its public key is an adb_keys line for the same modulus', async () => {
    const storage = new MemoryKeyStorage();
    const a = await loadOrCreateAdbKey(storage);
    const b = await loadOrCreateAdbKey(storage);
    expect(b.publicKey).toBe(a.publicKey);
    expect(a.publicKey).toMatch(/^QAAAA[A-Za-z0-9+/=]+ kiln@glassworks$/);
    // Android RSAPublicKey: u32 len (64 words), u32 n0inv, n[256] LE, rr[256] LE, u32 e
    const raw = Uint8Array.from(atob(a.publicKey.split(' ')[0]!), (c) => c.charCodeAt(0));
    expect(raw.length).toBe(524);
    const v = new DataView(raw.buffer);
    expect(v.getUint32(0, true)).toBe(64);
    expect(v.getUint32(520, true)).toBe(65537);
    const pkcs8 = (await storage.load())!;
    const key = await crypto.subtle.importKey('pkcs8', pkcs8 as Uint8Array<ArrayBuffer>, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-1' }, true, ['sign']);
    const jwk = await crypto.subtle.exportKey('jwk', key);
    const n = Uint8Array.from(atob(jwk.n!.replace(/-/g, '+').replace(/_/g, '/')), (c) => c.charCodeAt(0));
    expect(Array.from(raw.subarray(8, 8 + 256)).reverse()).toEqual(Array.from(n));
  });

  it('concurrent first connections and dialogs share the same committed key', async () => {
    const now = new MemoryKeyStorage();
    const connect = () => loadOrCreateAdbKey(new MovedKeyStorage(now, new MemoryKeyStorage()));
    const keys = await Promise.all([connect(), connect(), connect()]);
    const stored = await connect();
    expect(keys.every(k => k.publicKey === stored.publicKey)).toBe(true);
  });

  it('keeps the winner when migration races a first connection', async () => {
    const now = new MemoryKeyStorage();
    const before = new MemoryKeyStorage();
    const existing = await loadOrCreateAdbKey(before);
    const migration = new MovedKeyStorage(now, {
      async load() {
        await loadOrCreateAdbKey(now);
        return before.load();
      },
      saveIfAbsent: async () => { throw new Error('unexpected write'); },
    });
    const loaded = await loadOrCreateAdbKey(migration);
    expect(loaded.publicKey === existing.publicKey).toBe(false);
    expect(loaded.publicKey === (await loadOrCreateAdbKey(now)).publicKey).toBe(true);
  });

  it('a published key from its adbkey file: the same public key as the key itself, kept in memory only', async () => {
    const storage = new MemoryKeyStorage();
    await loadOrCreateAdbKey(storage);
    const pkcs8 = (await storage.load())!;
    let b = ''; for (const x of pkcs8) b += String.fromCharCode(x);
    const pem = `-----BEGIN PRIVATE KEY-----\n${btoa(b).replace(/.{64}/g, '$&\n')}\n-----END PRIVATE KEY-----\n`;
    expect(pemToPkcs8(pem)).toEqual(pkcs8);
    const k = adbKeyFromPkcs8(pemToPkcs8(pem), 'kiln@published-key');
    expect(k.publicKey.split(' ')[0]).toBe((await loadOrCreateAdbKey(storage)).publicKey.split(' ')[0]);
    expect(k.publicKey.endsWith(' kiln@published-key')).toBe(true);
    expect(() => pemToPkcs8('-----BEGIN RSA PRIVATE KEY-----\nAQID\n-----END RSA PRIVATE KEY-----')).toThrow(/isn't an adb key file/);
  });

  it('brings the key an older Kiln saved across once, keeps the old copy, and never makes a second key', async () => {
    const before = new MemoryKeyStorage();
    const old = await loadOrCreateAdbKey(before); // a browser that used Kiln before the move
    const now = new MemoryKeyStorage();
    const moved = await loadOrCreateAdbKey(new MovedKeyStorage(now, before));
    expect(moved.publicKey).toBe(old.publicKey); // the same key: every device that let it in still does
    expect(await now.load()).toEqual(await before.load());
    expect(await before.load()).toBeDefined(); // kept, for a Kiln rolled back to before the move
    // the next visit reads the new place, even if the old one is gone by then
    expect((await loadOrCreateAdbKey(new MovedKeyStorage(now, new MemoryKeyStorage()))).publicKey).toBe(old.publicKey);
  });

  it('a new browser gets a key in the new place only, and an old place it can\'t read is an error, not a new key', async () => {
    const before = new MemoryKeyStorage();
    const now = new MemoryKeyStorage();
    await loadOrCreateAdbKey(new MovedKeyStorage(now, before));
    expect(await now.load()).toBeDefined();
    expect(await before.load()).toBeUndefined();
    const broken = { load: async () => { throw new Error('IndexedDB open failed'); }, saveIfAbsent: async () => { throw new Error('unexpected write'); } };
    const empty = new MemoryKeyStorage();
    await expect(loadOrCreateAdbKey(new MovedKeyStorage(empty, broken))).rejects.toThrow(/IndexedDB open failed/);
    expect(await empty.load()).toBeUndefined();
  });

  it('exports an existing key as adbkey.pub and PKCS#8 PEM without creating one when absent', async () => {
    const storage = new MemoryKeyStorage();
    expect(await exportAdbKey(storage)).toBeUndefined();
    expect(await storage.load()).toBeUndefined();

    const created = await loadOrCreateAdbKey(storage);
    const exported = await exportAdbKey(storage);
    expect(exported).toBeDefined();
    expect(exported!.publicKey).toBe(created.publicKey);
    const lines = exported!.privateKeyPem.trimEnd().split('\n');
    const label = 'PRIVATE KEY';
    expect(lines[0]).toBe(`-----BEGIN ${label}-----`);
    expect(lines.at(-1)).toBe(`-----END ${label}-----`);
    const bodyLines = exported!.privateKeyPem.trim().split('\n').slice(1, -1);
    expect(bodyLines.every((line) => line.length > 0 && line.length <= 64)).toBe(true);
    const pkcs8 = (await storage.load())!;
    expect(pkcs8ToPem(pkcs8)).toBe(exported!.privateKeyPem);
    expect(pemToPkcs8(exported!.privateKeyPem)).toEqual(pkcs8);
  });
});

describe('why the key can\'t be used', () => {
  /** An IndexedDB that opens as [how] and holds [stored]. */
  function idb(how: 'blocked' | 'full' | 'ok', stored?: unknown) {
    const later = (f: () => void) => { queueMicrotask(f); };
    vi.stubGlobal('indexedDB', {
      open() {
        if (how === 'blocked') throw new DOMException('Access is denied for this document.', 'SecurityError');
        const r = { result: { close() {}, transaction() {
          const tx = {
            error: null as unknown, oncomplete() {}, onabort() {}, aborted: false,
            abort() { tx.aborted = true; later(() => { tx.onabort(); }); },
            objectStore: () => ({
              get() { const q = { result: stored, onsuccess() {} }; later(() => { q.onsuccess(); if (!tx.aborted && how === 'ok') later(() => { tx.oncomplete(); }); }); return q; },
              add() { if (how === 'full') { tx.error = new DOMException('Full.', 'QuotaExceededError'); tx.abort(); } },
            }),
          };
          return tx;
        } }, onsuccess() {} };
        later(() => { r.onsuccess(); });
        return r;
      },
    });
  }
  afterEach(() => { vi.unstubAllGlobals(); });

  it('is the browser\'s storage when it is blocked or full', async () => {
    idb('blocked');
    await expect(new IndexedDbKeyStorage().load()).rejects.toMatchObject({ name: 'KeyStorageError', message: 'Access is denied for this document.' });
    idb('full');
    await expect(new IndexedDbKeyStorage().saveIfAbsent(new Uint8Array(3))).rejects.toMatchObject({ name: 'KeyStorageError', message: 'Full.' });
  });
  it('is the key when what is stored isn\'t one', async () => {
    idb('ok', 'not bytes');
    const e = await new IndexedDbKeyStorage().load().catch((x: unknown) => x);
    expect(e).not.toBeInstanceOf(KeyStorageError);
    expect(e).toMatchObject({ message: 'The saved ADB key is damaged.' });
  });
});
