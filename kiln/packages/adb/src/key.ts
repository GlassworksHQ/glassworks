// This browser's adb key. The public half is baked into the patched boot image
// (a frame's boot overlay, e.g. overlay.d/sbin/glassworks_adb_keys read by its firstboot script), so the device authorizes
// this browser on its first boot without a prompt on the screen. Kept in IndexedDB so a later visit
// (undo, re-run) is still authorized.
import { adbGeneratePublicKey, type AdbCredentialStore, type AdbPrivateKey } from '@yume-chan/adb';

/**
 * The name this browser's key gives itself (the `user@host` after the key), which a device shows next to it, e.g. on
 * Manage → Security. Display only: devices match the key itself, so a key saved under an older name still gets in.
 */
export const KEY_NAME = 'kiln@glassworks';

/** Where the PKCS#8 private key lives. IndexedDB in the browser, memory in the tests. */
export interface KeyStorage {
  load(): Promise<Uint8Array | undefined>;
  /** Atomically select the existing key or commit this candidate. Return the persisted winner. */
  saveIfAbsent(candidate: Uint8Array): Promise<Uint8Array>;
}

/** The IndexedDB database this browser's key lives in. */
export const KEY_DB = 'glassworks-kiln';
/**
 * Where Kiln kept the key before it moved to KEY_DB (the project was S1 Unleashed). Read only, to bring a browser's
 * key across once (MovedKeyStorage): a new key would lose every device that lets the old one in.
 */
export const OLD_KEY_DB = 's1-unleashed';

/** This browser didn't let the key be read or saved: site data is blocked, its storage is full or doesn't open. */
export class KeyStorageError extends Error {
  override name = 'KeyStorageError';
  constructor(cause: unknown) { super(cause instanceof Error ? cause.message : String(cause), { cause }); }
}

export class IndexedDbKeyStorage implements KeyStorage {
  /** `create: false`: a database that doesn't exist yet reads as empty and isn't made (for OLD_KEY_DB). */
  constructor(private readonly db = KEY_DB, private readonly store = 'adb-key', private readonly o: { create?: boolean } = {}) {}

  private open(): Promise<IDBDatabase | undefined> {
    const create = this.o.create ?? true;
    return new Promise<IDBDatabase | undefined>((resolve, reject) => {
      const r = indexedDB.open(this.db, 1);
      let missing = false;
      r.onupgradeneeded = (e) => {
        if (create || e.oldVersion > 0) { r.result.createObjectStore(this.store); return; }
        missing = true;
        r.transaction?.abort(); // no such database: leave none behind
      };
      r.onsuccess = () => resolve(r.result);
      r.onerror = (e) => {
        if (missing) { e.preventDefault(); resolve(undefined); return; }
        reject(r.error ?? new Error('IndexedDB open failed'));
      };
    }).catch((e: unknown) => { throw new KeyStorageError(e); });
  }

  private async readOrInsert(candidate?: Uint8Array): Promise<Uint8Array | undefined> {
    const db = await this.open();
    if (!db) return undefined;
    try {
      // A readwrite transaction serializes competing tabs, including migration from the old database.
      return await new Promise<Uint8Array | undefined>((resolve, reject) => {
        const tx = db.transaction(this.store, candidate ? 'readwrite' : 'readonly');
        const store = tx.objectStore(this.store);
        const request = store.get('pkcs8');
        let selected: Uint8Array | undefined;
        let damaged = false;
        request.onsuccess = () => {
          const stored: unknown = request.result;
          if (stored instanceof Uint8Array) selected = stored;
          else if (stored instanceof ArrayBuffer) selected = new Uint8Array(stored);
          else if (stored !== undefined) { damaged = true; tx.abort(); }
          else if (candidate) {
            store.add(candidate, 'pkcs8');
            selected = candidate;
          }
        };
        tx.oncomplete = () => { resolve(selected); };
        tx.onabort = () => { reject(damaged ? new Error('The saved ADB key is damaged.') : new KeyStorageError(tx.error ?? 'Could not access the saved ADB key.')); };
      });
    } finally {
      db.close();
    }
  }

  load() { return this.readOrInsert(); }

  async saveIfAbsent(candidate: Uint8Array): Promise<Uint8Array> {
    const selected = await this.readOrInsert(candidate);
    if (!selected) throw new Error('Could not save the ADB key.');
    return selected;
  }
}

/**
 * The key from `now`, or, the first time, the one an older Kiln saved in `before`, copied into `now`. `before` keeps
 * its copy, so a Kiln rolled back to before the move still finds the same key. A `before` that can't be read is an
 * error, never "no key": a new key would lose every device that lets the old one in.
 */
export class MovedKeyStorage implements KeyStorage {
  constructor(private readonly now: KeyStorage, private readonly before: KeyStorage) {}
  async load(): Promise<Uint8Array | undefined> {
    const v = await this.now.load();
    if (v) return v;
    const old = await this.before.load();
    return old ? this.now.saveIfAbsent(old) : undefined;
  }
  saveIfAbsent(candidate: Uint8Array) { return this.now.saveIfAbsent(candidate); }
}

export class MemoryKeyStorage implements KeyStorage {
  private v: Uint8Array | undefined;
  async load() { return this.v; }
  async saveIfAbsent(candidate: Uint8Array) { this.v ??= candidate; return this.v; }
}

async function generatePkcs8(): Promise<Uint8Array> {
  const pair = await crypto.subtle.generateKey(
    { name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-1' },
    true, ['sign', 'verify'],
  );
  return new Uint8Array(await crypto.subtle.exportKey('pkcs8', pair.privateKey));
}

function base64(b: Uint8Array): string {
  let s = '';
  for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode(...b.subarray(i, i + 0x8000));
  return btoa(s);
}

export interface AdbKey {
  /** One adb_keys line: base64 Android RSA public key, a space, the name (like ~/.android/adbkey.pub). */
  publicKey: string;
  store: AdbCredentialStore;
}

export interface ExportedAdbKey {
  /** One adb_keys line: base64 Android RSA public key, a space, the name (`~/.android/adbkey.pub`). */
  publicKey: string;
  /** Standard PKCS#8 PEM private key (`~/.android/adbkey`, usable with `ADB_VENDOR_KEYS`). */
  privateKeyPem: string;
}

/** The browser's default key store, migrating once from OLD_KEY_DB if present. */
export function defaultKeyStorage(): KeyStorage {
  return new MovedKeyStorage(new IndexedDbKeyStorage(), new IndexedDbKeyStorage(OLD_KEY_DB, 'adb-key', { create: false }));
}

/** Loads this browser's adb key, creating it the first time. */
export async function loadOrCreateAdbKey(storage: KeyStorage = defaultKeyStorage()): Promise<AdbKey> {
  let pkcs8 = await storage.load();
  if (!pkcs8) {
    pkcs8 = await storage.saveIfAbsent(await generatePkcs8());
  }
  return adbKeyFromPkcs8(pkcs8);
}

/** Reads this browser's existing adb key for export (`adbkey.pub` and PEM `adbkey`), without creating one if absent. */
export async function exportAdbKey(storage: KeyStorage = defaultKeyStorage(), name: string = KEY_NAME): Promise<ExportedAdbKey | undefined> {
  const pkcs8 = await storage.load();
  if (!pkcs8) return undefined;
  return {
    publicKey: adbKeyFromPkcs8(pkcs8, name).publicKey,
    privateKeyPem: pkcs8ToPem(pkcs8),
  };
}

/**
 * The AdbKey for a PKCS#8 private key, in memory only. For this browser's key (loadOrCreateAdbKey),
 * and for a key a project publishes for its own images, which a device on that image trusts (a
 * community image's project key): that one is never saved, so it is never offered to another device.
 */
export function adbKeyFromPkcs8(pkcs8: Uint8Array, name: string = KEY_NAME): AdbKey {
  const key: AdbPrivateKey = { buffer: pkcs8, name };
  return {
    publicKey: `${base64(adbGeneratePublicKey(pkcs8))} ${name}`,
    store: {
      generateKey: () => key, // never needed: the device already trusts this key
      iterateKeys: () => [key],
    },
  };
}

/** Formats PKCS#8 DER bytes as adb's own PEM `PRIVATE KEY` file (`~/.android/adbkey`), wrapped at 64 columns. */
export function pkcs8ToPem(pkcs8: Uint8Array): string {
  const wrapped = base64(pkcs8).replace(/.{1,64}/g, '$&\n');
  const label = 'PRIVATE KEY';
  return `-----BEGIN ${label}-----\n${wrapped}-----END ${label}-----\n`;
}

/** adb's own key file (`adbkey`: a PEM `PRIVATE KEY`, PKCS#8) as its DER bytes. Anything else is refused. */
export function pemToPkcs8(pem: string): Uint8Array {
  const m = /-----BEGIN PRIVATE KEY-----([\s\S]+?)-----END PRIVATE KEY-----/.exec(pem);
  if (!m) throw new Error('this isn\'t an adb key file (a PKCS#8 PRIVATE KEY)');
  return Uint8Array.from(atob(m[1]!.replace(/\s+/g, '')), (c) => c.charCodeAt(0));
}
