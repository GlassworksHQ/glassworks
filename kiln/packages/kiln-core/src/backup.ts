// The panel's own partitions, kept in this browser (IndexedDB) and offered as a zip download.
// It is the undo: a backup of stock software is the copy needed to put that firmware back.
// Which partitions, and the id prefix, come from the frame's Recipe (BackupPlan).
import type { PanelShell } from '@glassworks/adb';
import { crc32, zipBlob } from './zip';

export interface BackupFile { part: string; data: Uint8Array; sha256: string; crc: number }
export interface BackupMeta {
  id: string;            // <idPrefix>-YYYYMMDD-HHMMSS
  created: string;       // ISO time
  serial?: string;       // fastboot serial: shown only in this browser, never sent anywhere
  /** The maker's firmware version text read over adb after install (never device-unique). */
  firmware?: string;
  /** The boot partition was already patched (the recipe's `isPatched`, a re-run): not the original software. */
  bootWasPatched: boolean;
  /** A pre-write snapshot of one partition. Never a complete Undo backup. */
  checkpoint?: true;
  files: { part: string; size: number; sha256: string }[];
}

/** Raised when a backup read back from browser storage is missing a part or its bytes don't match its record. */
export class BackupIntegrityError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'BackupIntegrityError';
  }
}

/** True when IndexedDB rejected an atomic `add()` because a record with the same id already exists. */
export function isBackupIdTaken(e: unknown): boolean {
  return typeof e === 'object' && e !== null && (e as { name?: unknown }).name === 'ConstraintError';
}

export function toHex(b: ArrayBuffer): string {
  return Array.from(new Uint8Array(b), (x) => x.toString(16).padStart(2, '0')).join('');
}

export async function backupFile(part: string, data: Uint8Array): Promise<BackupFile> {
  return { part, data, sha256: toHex(await crypto.subtle.digest('SHA-256', data as Uint8Array<ArrayBuffer>)), crc: crc32(data) };
}

export function backupId(prefix: string, d = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${prefix}-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

/**
 * Date a backup was taken: from `meta.created` when it parses as a real date, else from the
 * `-YYYYMMDD-HHMMSS` suffix of `meta.id` (local time, as `backupId` builds it). Undefined if neither parses.
 */
export function parseBackupDate(meta: Pick<BackupMeta, 'id' | 'created'>): Date | undefined {
  if (meta.created) {
    const t = Date.parse(meta.created);
    if (!Number.isNaN(t)) return new Date(t);
  }
  const m = /-(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})$/.exec(meta.id);
  if (!m) return undefined;
  const d = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6]));
  return Number.isNaN(d.getTime()) ? undefined : d;
}

/** Compare two backups newest-first by `created` (falling back to parsed id date, then id string). */
export function compareBackupsNewestFirst(a: Pick<BackupMeta, 'id' | 'created'>, b: Pick<BackupMeta, 'id' | 'created'>): number {
  const ta = parseBackupDate(a)?.getTime();
  const tb = parseBackupDate(b)?.getTime();
  if (ta !== undefined && tb !== undefined && ta !== tb) return tb - ta;
  if (a.created !== b.created) return a.created > b.created ? -1 : 1;
  return a.id > b.id ? -1 : a.id < b.id ? 1 : 0;
}

/**
 * Fingerprint of a backup's stored image set, so two records with the exact same images collapse to one.
 * Returns undefined if the record has no files or any file lacks a real checksum (so incomplete records never merge).
 */
export function backupContentKey(meta: Pick<BackupMeta, 'files'>): string | undefined {
  if (!meta.files.length) return undefined;
  if (meta.files.some((f) => !f.part || !f.sha256)) return undefined;
  return [...meta.files]
    .sort((a, b) => (a.part < b.part ? -1 : a.part > b.part ? 1 : 0))
    .map((f) => `${f.part}:${f.size}:${f.sha256}`)
    .join('|');
}

/**
 * Verifies one file read back from browser storage against its metadata entry (part name, byte length, and live SHA-256).
 * Throws `BackupIntegrityError` if anything is missing or altered.
 */
export async function verifyStoredFile(
  want: { part: string; size: number; sha256: string },
  file: BackupFile | undefined,
  id: string,
): Promise<BackupFile> {
  if (!file) throw new BackupIntegrityError(`backup ${id} lost ${want.part}`);
  if (file.part !== want.part) {
    throw new BackupIntegrityError(`backup ${id} stored ${file.part} under ${want.part}`);
  }
  const bytes = file.data instanceof Uint8Array
    ? file.data
    : ArrayBuffer.isView(file.data)
      ? new Uint8Array((file.data as ArrayBufferView).buffer, (file.data as ArrayBufferView).byteOffset, (file.data as ArrayBufferView).byteLength)
      : undefined;
  if (!bytes || bytes.length !== want.size) {
    throw new BackupIntegrityError(`backup ${id}'s ${want.part} is ${bytes ? bytes.length : 'not'} bytes (expected ${want.size})`);
  }
  if (!want.sha256 || file.sha256 !== want.sha256) {
    throw new BackupIntegrityError(`backup ${id}'s ${want.part} checksum record does not match`);
  }
  const live = toHex(await crypto.subtle.digest('SHA-256', bytes as Uint8Array<ArrayBuffer>));
  if (live !== want.sha256) {
    throw new BackupIntegrityError(`backup ${id}'s ${want.part} does not match its checksum (damaged)`);
  }
  return bytes === file.data ? file : { ...file, data: bytes };
}

/**
 * Reads a human-recognizable firmware version over adb using the frame's preferred properties, falling back to
 * `ro.build.display.id`. Never reads device-unique properties (serial, MAC, etc.). Returns undefined if unreadable.
 */
export async function readFirmwareVersion(
  panel: Pick<PanelShell, 'run'>,
  props: readonly string[] = [],
  signal?: AbortSignal,
): Promise<string | undefined> {
  const candidates = [...new Set([...props, 'ro.build.display.id'])];
  for (const prop of candidates) {
    if (!/^[A-Za-z0-9._-]+$/.test(prop)) continue;
    try {
      const r = await panel.run(`getprop ${prop}`, signal);
      const val = r.out.replace(/\r/g, '').split('\n')[0]?.trim() ?? '';
      if (val && val.toLowerCase() !== 'unknown') return val;
    } catch {
      /* try next property */
    }
  }
  return undefined;
}

/** Same format as `shasum -a 256 *.img` (fel-install.sh), so the CLI's --undo accepts the unzipped backup. */
export function sha256sums(files: { part: string; sha256: string }[]): string {
  return [...files].sort((a, b) => (a.part < b.part ? -1 : 1)).map((f) => `${f.sha256}  ${f.part}.img\n`).join('');
}

export function backupZip(meta: BackupMeta, files: BackupFile[]): Blob {
  const sums = new TextEncoder().encode(sha256sums(files));
  const info = new TextEncoder().encode(JSON.stringify({ ...meta, serial: undefined }, null, 2) + '\n');
  return zipBlob([
    ...files.map((f) => ({ name: `${meta.id}/${f.part}.img`, data: f.data, crc: f.crc })),
    { name: `${meta.id}/SHA256SUMS`, data: sums, crc: crc32(sums) },
    { name: `${meta.id}/backup.json`, data: info, crc: crc32(info) },
  ]);
}

/** A file in a named zip: a plain file name, no folders. */
export interface NamedPart { filename: string; data: Uint8Array }

const PART_NAME = /^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$/;

/**
 * A zip of files under their own names (`restore-<x>.sparse`, `manifest.json`), in a folder `dir`, with a
 * SHA256SUMS of them all: a restore point's download, which a person can check with `shasum -a 256 -c`.
 */
export async function namedBackupZip(parts: readonly NamedPart[], o: { dir?: string } = {}): Promise<Blob> {
  // Snapshot filenames and bytes before the first await so caller buffer reuse cannot skew SHA256SUMS vs entries.
  const items = parts.map((p) => ({ filename: p.filename, data: Uint8Array.from(p.data) }));
  const names = items.map((p) => p.filename);
  for (const n of names) if (!PART_NAME.test(n) || n === 'SHA256SUMS') throw new Error(`zip: "${n}" isn't a plain file name`);
  if (new Set(names).size !== names.length) throw new Error('zip: two files share a name');
  if (o.dir !== undefined && !PART_NAME.test(o.dir)) throw new Error(`zip: "${o.dir}" isn't a plain folder name`);
  const at = (n: string) => (o.dir ? `${o.dir}/${n}` : n);
  const sums = new TextEncoder().encode((await Promise.all([...items].sort((a, b) => (a.filename < b.filename ? -1 : 1))
    .map(async (p) => `${toHex(await crypto.subtle.digest('SHA-256', p.data as Uint8Array<ArrayBuffer>))}  ${p.filename}\n`))).join(''));
  return zipBlob([
    ...items.map((p) => ({ name: at(p.filename), data: p.data, crc: crc32(p.data) })),
    { name: at('SHA256SUMS'), data: sums, crc: crc32(sums) },
  ]);
}

/**
 * Reads a zip made by namedBackupZip (STORED only) back into its files by name, checking each against its SHA256SUMS.
 * Throws on a compressed zip, a file SHA256SUMS doesn't list, or one that doesn't match.
 */
export async function readNamedBackupZip(zip: Blob): Promise<{ dir?: string; files: NamedPart[] }> {
  const buf = new Uint8Array(await zip.arrayBuffer());
  const v = new DataView(buf.buffer);
  const found = new Map<string, Uint8Array>();
  let dir: string | undefined;
  for (let o = 0; o + 30 <= buf.length && v.getUint32(o, true) === 0x04034b50; ) {
    if (v.getUint16(o + 8, true) !== 0) throw new Error('This isn\'t a restore point Kiln made (a compressed zip).');
    const size = v.getUint32(o + 18, true), nlen = v.getUint16(o + 26, true), xlen = v.getUint16(o + 28, true);
    const name = new TextDecoder().decode(buf.subarray(o + 30, o + 30 + nlen));
    const parts = name.split('/');
    if (parts.length > 2) throw new Error(`This isn't a restore point Kiln made (${name}).`);
    if (parts.length === 2) dir = parts[0];
    const base = parts.at(-1)!;
    if (base) found.set(base, buf.slice(o + 30 + nlen + xlen, o + 30 + nlen + xlen + size));
    o += 30 + nlen + xlen + size;
  }
  const sums = found.get('SHA256SUMS');
  if (!sums) throw new Error('This zip has no SHA256SUMS, so it isn\'t a restore point Kiln made.');
  found.delete('SHA256SUMS');
  const listed = new Map(new TextDecoder().decode(sums).trim().split('\n').map((l) => { const [sha, n] = l.split(/\s+/); return [n ?? '', sha ?? ''] as const; }));
  for (const [n, data] of found) {
    const want = listed.get(n);
    if (!want) throw new Error(`${n} isn't in the restore point's SHA256SUMS.`);
    if (toHex(await crypto.subtle.digest('SHA-256', data as Uint8Array<ArrayBuffer>)) !== want) throw new Error(`${n} doesn't match its SHA256SUMS: the restore point is damaged.`);
  }
  for (const n of listed.keys()) if (!found.has(n)) throw new Error(`The restore point is missing ${n}.`);
  return { ...(dir ? { dir } : {}), files: [...found].map(([filename, data]) => ({ filename, data })) };
}

/** Check the inner folder (even older backups without backup.json have it) and each image's SHA256SUMS entry. */
export async function readBackupZip(zip: Blob, expectedPrefix?: string): Promise<{ id: string; files: Map<string, Uint8Array> }> {
  const buf = new Uint8Array(await zip.arrayBuffer());
  const v = new DataView(buf.buffer);
  const files = new Map<string, Uint8Array>();
  let id = '';
  let sums = '';
  for (let o = 0; o + 30 <= buf.length && v.getUint32(o, true) === 0x04034b50; ) {
    if (v.getUint16(o + 8, true) !== 0) throw new Error('not a backup made by this installer (compressed zip)');
    const size = v.getUint32(o + 18, true), nlen = v.getUint16(o + 26, true), xlen = v.getUint16(o + 28, true);
    const name = new TextDecoder().decode(buf.subarray(o + 30, o + 30 + nlen));
    const data = buf.subarray(o + 30 + nlen + xlen, o + 30 + nlen + xlen + size);
    const [dir, base, extra] = name.split('/');
    if (!dir || extra !== undefined || (id && dir !== id)) throw new Error('Expected a single backup folder.');
    if (/-diagnostic-\d{8}-\d{6}$/.test(dir)) throw new Error('This diagnostic ZIP cannot be used for Undo.');
    if (expectedPrefix && !dir.startsWith(`${expectedPrefix}-`)) {
      throw new Error('This backup belongs to another model. Choose the backup from this device.');
    }
    id = dir;
    if (base === 'SHA256SUMS') {
      if (sums) throw new Error('Duplicate SHA256SUMS in backup.');
      sums = new TextDecoder().decode(data);
    } else if (base?.endsWith('.img')) {
      const part = base.slice(0, -4);
      if (files.has(part)) throw new Error('Duplicate partition image in backup.');
      files.set(part, data);
    }
    o += 30 + nlen + xlen + size;
  }
  if (!sums) throw new Error('this zip has no SHA256SUMS: not a panel backup');
  const checked = new Set<string>();
  for (const line of sums.trim().split('\n')) {
    const [sha, name] = line.split(/\s+/);
    const part = name?.replace(/\.img$/, '');
    const data = part ? files.get(part) : undefined;
    if (!part || !data) throw new Error(`backup is missing ${name}`);
    if (checked.has(part)) throw new Error('Duplicate partition in SHA256SUMS.');
    checked.add(part);
    const got = toHex(await crypto.subtle.digest('SHA-256', data as Uint8Array<ArrayBuffer>));
    if (got !== sha) throw new Error(`${name} does not match its SHA256SUMS: the backup is damaged`);
  }
  if (files.size !== checked.size) throw new Error('Backup contains an image missing from SHA256SUMS.');
  return { id, files };
}

/** IndexedDB: one record per backup (meta + files). */
export class BackupStore {
  constructor(private readonly db: string) {}

  private open(): Promise<IDBDatabase> {
    return new Promise((resolve, reject) => {
      const r = indexedDB.open(this.db, 1);
      r.onupgradeneeded = () => { r.result.createObjectStore('meta', { keyPath: 'id' }); r.result.createObjectStore('files'); };
      r.onsuccess = () => resolve(r.result);
      r.onerror = () => reject(r.error ?? new Error('IndexedDB open failed'));
    });
  }

  /**
   * Atomically saves one backup record and its images in a single transaction.
   * By default uses `add()`, so an existing id is never overwritten (rejects with `ConstraintError`).
   * Pass `{ replace: true }` only when intentionally updating an in-place record under the same id.
   */
  async save(meta: BackupMeta, files: BackupFile[], o?: { replace?: boolean }): Promise<void> {
    try { await navigator.storage?.persist?.(); } catch { /* best effort */ }
    const db = await this.open();
    try {
      await new Promise<void>((resolve, reject) => {
        const tx = db.transaction(['meta', 'files'], 'readwrite', { durability: 'strict' });
        const metaStore = tx.objectStore('meta');
        const fileStore = tx.objectStore('files');
        let firstErr: unknown;
        const watch = (req: IDBRequest) => {
          req.onerror = () => { firstErr ??= req.error; };
        };
        if (o?.replace) {
          watch(metaStore.put(meta));
          for (const f of files) watch(fileStore.put(f, `${meta.id}/${f.part}`));
        } else {
          watch(metaStore.add(meta));
          for (const f of files) watch(fileStore.add(f, `${meta.id}/${f.part}`));
        }
        tx.oncomplete = () => resolve();
        tx.onerror = tx.onabort = () => reject(firstErr ?? tx.error ?? new Error('could not save the backup in this browser (out of space?)'));
      });
    } finally { db.close(); }
  }

  /**
   * Adds the `firmware` field to one existing metadata record in a single read-modify-write transaction.
   * Never touches the `files` store or any other field on the record.
   */
  async setFirmware(id: string, firmware: string): Promise<void> {
    const db = await this.open();
    try {
      await new Promise<void>((resolve, reject) => {
        const tx = db.transaction('meta', 'readwrite', { durability: 'strict' });
        const store = tx.objectStore('meta');
        const get = store.get(id);
        get.onsuccess = () => {
          const cur = get.result as BackupMeta | undefined;
          if (!cur) return;
          store.put({ ...cur, firmware });
        };
        tx.oncomplete = () => resolve();
        tx.onerror = tx.onabort = () => reject(tx.error ?? new Error('could not update backup metadata'));
      });
    } finally { db.close(); }
  }

  async list(): Promise<BackupMeta[]> {
    const db = await this.open();
    try {
      return await new Promise((resolve, reject) => {
        const r = db.transaction('meta').objectStore('meta').getAll();
        r.onsuccess = () => resolve((r.result as BackupMeta[]).sort((a, b) => (a.created < b.created ? -1 : a.created > b.created ? 1 : a.id < b.id ? -1 : a.id > b.id ? 1 : 0)));
        r.onerror = () => reject(r.error);
      });
    } finally { db.close(); }
  }

  /** Reads every file listed in `meta.files` and checks part name, byte length, and live SHA-256 against `meta`. */
  async files(meta: BackupMeta): Promise<BackupFile[]> {
    const db = await this.open();
    let raw: (BackupFile | undefined)[];
    try {
      const store = db.transaction('files').objectStore('files');
      raw = await Promise.all(meta.files.map((f) => new Promise<BackupFile | undefined>((resolve, reject) => {
        const r = store.get(`${meta.id}/${f.part}`);
        r.onsuccess = () => resolve(r.result as BackupFile | undefined);
        r.onerror = () => reject(r.error);
      })));
    } finally { db.close(); }
    return Promise.all(meta.files.map((want, i) => verifyStoredFile(want, raw[i], meta.id)));
  }

  /** All unpatched, non-checkpoint backups, newest first. */
  async originals(): Promise<BackupMeta[]> {
    return (await this.list())
      .filter((m) => !m.checkpoint && !m.bootWasPatched)
      .sort(compareBackupsNewestFirst);
  }

  /** The newest backup whose boot was not already patched: the most recent stock backup. */
  async original(): Promise<BackupMeta | undefined> {
    return (await this.originals())[0];
  }
}
