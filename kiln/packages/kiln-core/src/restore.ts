// Kiln's checks on an in-place install's way back, before any byte of the restore is written. The restore can't be
// read back after it is written: fastboot on such a device has no partition read, and the restored system starts with
// fresh app data, whose adb no longer lets this browser in. So Kiln checks every piece of it before the first write,
// as far as it can (AGENTS.md hard rule 1's exception, kiln/AGENTS.md):
//
//   - the restore point is the one Kiln saved: each file's size and SHA-256 as recorded when it was made
//     (`recordRestoreFiles`, kept in its manifest as `kiln.files`);
//   - it was made on this device: the SHA-256 of the serial fastboot reports, against the one it records;
//   - its restore image is whole, sized for this partition, and fills nothing;
//   - it puts back exactly the files the frame says it does (InPlaceCode `restored`): every block it writes belongs to
//     one of them, and its bytes there are that file's original bytes, whose size and SHA-256 it recorded;
//   - and, before the restart into fastboot while the device still lets this browser in over adb, each of those files
//     on the device is either what the install wrote or still the original (`deviceFileState`): anything else means
//     something other than Kiln changed the system, and the old blocks may no longer belong to that file.
//
// Each refusal throws RestoreRefused with a plain sentence; nothing is written.

import { sha256Hex } from './bundle';
import { mergeRanges, parseSparseWrites, type ByteRange } from './inplace';
import type { NamedPart } from './backup';

/** A file the restore image puts back: where it sits on the partition and what it was before the install. */
export interface RestoredFile {
  /** Its path on the running device, e.g. `/system/framework/services.jar`. */
  path: string;
  /** The restore point's copy of the original file (its file name there). */
  file: string;
  /** The original's size in bytes. */
  size: number;
  /** The original's SHA-256 (hex). */
  sha256: string;
  /** Where the file sits on the partition, in bytes: `[physical, physical + length)` holds its bytes from `logical`. */
  extents: readonly { logical: number; physical: number; length: number }[];
  /** What the install wrote there, when the restore point records it: its SHA-256 (hex) and size. */
  written?: { sha256: string; size?: number };
}

/** Each file of a restore point by name, as recorded when it was made. */
export type RestoreFileRecord = Record<string, { size: number; sha256: string }>;

/** A restore point Kiln won't write, and why, in a sentence that ends with what was (not) written. */
export class RestoreRefused extends Error {}

const NOTHING = 'Nothing was written.';

/** The size and SHA-256 of each file of a restore point (manifest.json aside), for its manifest's `kiln.files`. */
export async function recordRestoreFiles(files: readonly NamedPart[]): Promise<RestoreFileRecord> {
  const out: RestoreFileRecord = {};
  for (const f of files) if (f.filename !== 'manifest.json') out[f.filename] = { size: f.data.length, sha256: await sha256Hex(f.data) };
  return out;
}

/** The restore point's record of its files (manifest `kiln.files`), if it has a well-formed one. */
export function restoreFileRecord(manifest: Record<string, unknown> | undefined): RestoreFileRecord | undefined {
  const kiln = manifest?.kiln;
  if (!kiln || typeof kiln !== 'object') return undefined;
  const files = (kiln as { files?: unknown }).files;
  if (!files || typeof files !== 'object') return undefined;
  const out: RestoreFileRecord = {};
  for (const [name, v] of Object.entries(files as Record<string, unknown>)) {
    const x = v as { size?: unknown; sha256?: unknown } | null;
    if (!x || typeof x.size !== 'number' || typeof x.sha256 !== 'string') return undefined;
    out[name] = { size: x.size, sha256: x.sha256.toLowerCase() };
  }
  return out;
}

export interface RestoreCheckInput {
  /** The restore point's files, as Kiln has them now (this browser's copy, or the zip the person picked). */
  files: readonly NamedPart[];
  /** The restore image's file name among them. */
  sparse: string;
  /** Its manifest.json, parsed. */
  manifest?: Record<string, unknown>;
  /** The files the restore image puts back, as the frame reads them from the manifest. None: the frame doesn't say. */
  restored?: readonly RestoredFile[];
  /** The partition's size, as fastboot reports it now. */
  partitionBytes: number;
  /** The partition the restore image goes to, for the sentences. */
  partition: string;
  /** The serial fastboot reports now ('' when it reports none). Only its SHA-256 is compared, never logged. */
  serial: string;
  /** The files in it that aren't the device's own (KeptRestorePoint `left`): the log calls them what they are. */
  left?: readonly string[];
}

const short = (sha: string) => `${sha.slice(0, 12)}…`;
const nameOf = (path: string) => path.slice(path.lastIndexOf('/') + 1) || path;

/**
 * Every check Kiln can make on a restore point in fastboot, before its first write (see the top of this file). Returns
 * lines for the log, one per check that passed; throws RestoreRefused on the first that doesn't.
 */
export async function checkRestorePoint(o: RestoreCheckInput): Promise<string[]> {
  const lines: string[] = [];
  const byName = new Map(o.files.map((f) => [f.filename, f.data] as const));
  const sparseBytes = byName.get(o.sparse);
  if (!sparseBytes) throw new RestoreRefused(`This restore point has no restore image (${o.sparse}). ${NOTHING}`);

  // 1. the files are the ones Kiln saved: each one's size and SHA-256, as recorded when the restore point was made
  const record = restoreFileRecord(o.manifest);
  if (record) {
    if (!record[o.sparse]) throw new RestoreRefused(`This restore point doesn't record its restore image, so Kiln can't tell it is the one it saved. ${NOTHING}`);
    for (const [name, want] of Object.entries(record)) {
      const got = byName.get(name);
      if (!got) throw new RestoreRefused(`This restore point is missing ${name}. ${NOTHING}`);
      if (got.length !== want.size || await sha256Hex(got) !== want.sha256) throw new RestoreRefused(`${name} isn't the file Kiln saved in this restore point. ${NOTHING}`);
    }
    for (const name of byName.keys()) {
      if (name !== 'manifest.json' && !record[name]) throw new RestoreRefused(`This restore point holds ${name}, which Kiln didn't save in it. ${NOTHING}`);
    }
    lines.push(`restore point: each of its ${Object.keys(record).length} files has the size and SHA-256 recorded when it was saved`);
  } else if (!o.restored?.length) {
    throw new RestoreRefused(`This restore point doesn't record its files, so Kiln can't check it. ${NOTHING}`);
  } else {
    lines.push('restore point: made before Kiln recorded each file\'s SHA-256, so its contents are checked against the original files it records instead');
  }

  // 2. made on this device: only the serial's SHA-256 is kept and compared
  const want = o.manifest?.deviceIdHash;
  if (typeof want !== 'string' || !/^[0-9a-f]{64}$/i.test(want)) throw new RestoreRefused(`This restore point doesn't say which device it was made on, so Kiln won't write it. ${NOTHING}`);
  const serial = o.serial.trim();
  if (!serial || await sha256Hex(new TextEncoder().encode(serial)) !== want.toLowerCase()) throw new RestoreRefused(`This restore point was made on another device. ${NOTHING}`);
  lines.push('restore point: made on this device (the SHA-256 of its serial matches)');

  // 3. a whole restore image, for this partition, that writes only the device's own bytes
  let sparse: ReturnType<typeof parseSparseWrites>;
  try { sparse = parseSparseWrites(sparseBytes); } catch (e) { throw new RestoreRefused(`The restore image is damaged (${(e as Error).message}). ${NOTHING}`); }
  if (sparse.totalBytes !== o.partitionBytes) throw new RestoreRefused(`This restore point is for a ${o.partition} partition of ${sparse.totalBytes} bytes; this device's is ${o.partitionBytes}. ${NOTHING}`);
  if (sparse.filled.length) throw new RestoreRefused(`This restore point fills blocks instead of restoring them, so Kiln won't write it. ${NOTHING}`);
  lines.push(`restore image: whole, for this ${o.partition} partition (${o.partitionBytes} bytes), every block raw`);

  // 4. it puts back exactly the files it says, with their original bytes
  if (o.restored?.length) {
    const raw = rawChunks(sparseBytes);
    const covered: ByteRange[] = [];
    for (const f of o.restored) {
      const name = nameOf(f.path);
      const orig = byName.get(f.file);
      if (!orig) throw new RestoreRefused(`This restore point is missing ${f.file}, the original ${name}. ${NOTHING}`);
      if (orig.length !== f.size || await sha256Hex(orig) !== f.sha256.toLowerCase()) throw new RestoreRefused(`${f.file} isn't the original ${name} this restore point records. ${NOTHING}`);
      const ranges = fileBlocks(f, sparse.blockSize);
      for (const r of ranges) {
        const got = readRaw(raw, r.start, r.end);
        if (!got) throw new RestoreRefused(`The restore image doesn't put back all of ${name}. ${NOTHING}`);
        if (!sameBytes(got, orig, r.logical)) throw new RestoreRefused(`The restore image doesn't hold the original ${name}. ${NOTHING}`);
        covered.push({ start: r.start, end: r.end });
      }
      lines.push(`restore image: puts back ${o.left?.includes(f.path) ? `${name} as this restore point found it, not the original` : `the original ${name}`} (${f.size} bytes, SHA-256 ${short(f.sha256.toLowerCase())}) in its own blocks`);
    }
    const files = mergeRanges(covered);
    const same = files.length === sparse.ranges.length && files.every((r, i) => r.start === sparse.ranges[i]!.start && r.end === sparse.ranges[i]!.end);
    if (!same) throw new RestoreRefused(`The restore image writes blocks that aren't part of the files it puts back. ${NOTHING}`);
    lines.push('restore image: writes no block outside those files');
  }
  return lines;
}

/** What a file on the running device is, against the restore point: what the install wrote, the original, or neither. */
export type DeviceFileState = 'written' | 'original' | 'other';

/** `got`: the file's bytes as the device shows them now (adb's sync). */
export async function deviceFileState(f: RestoredFile, got: Uint8Array): Promise<DeviceFileState> {
  const sha = await sha256Hex(got);
  if (f.written && sha === f.written.sha256.toLowerCase() && (f.written.size === undefined || got.length === f.written.size)) return 'written';
  if (sha === f.sha256.toLowerCase() && got.length === f.size) return 'original';
  return 'other';
}

/** Whose a file is, by what's in it: the device's own, one an install of ours had changed, or something Kiln can't tell (cut short by a stopped write, say). */
export type FileOrigin = 'original' | 'changed' | 'unknown';

/** How a frame tells its own files from ones an install of ours changed (InPlaceCode `restoreOrigin`). */
export interface FileOrigins {
  /** The files an install changes, by their path. The first is the one that says which system it is: without the device's own, it isn't the original system. */
  files: readonly string[];
  of(path: string, data: Uint8Array): Promise<FileOrigin>;
}

/**
 * What a restore point holds, by every file in it: the device's own system (`original`); its own first file, with
 * another file left over from an install (`partly`); an earlier install's system (`changed`: written back, the device
 * wouldn't have its original one); or something Kiln can't tell (`unknown`).
 */
export type RestoreOrigin = 'original' | 'partly' | 'changed' | 'unknown';

/** Whether `got` is `original` as an install of ours changes it, byte for byte (InPlaceCode `changedByInstall`). */
export type ChangedByInstall = (path: string, original: Uint8Array, got: Uint8Array) => Promise<boolean>;

/** A restore point next to the others of the same device. */
export interface KeptRestorePoint {
  files: readonly NamedPart[];
  /** The files it puts back, as the frame reads them from its manifest: the one that says which system it is comes first. */
  restored: readonly RestoredFile[];
  /** When it was made (ISO), to name it by. It never decides anything: a computer's clock can be wrong. */
  made: string;
  /** `damaged`: not the files it records, or a manifest nobody can read. Nothing it says is trusted. */
  origin: RestoreOrigin | 'damaged';
  /** `damaged`: what about it, for the log. */
  why?: string;
  /** The files in it that aren't the device's own, by their path. */
  left: readonly string[];
  /** The files an install changes that it doesn't hold: its own install left them alone. */
  lacks: readonly string[];
}

/** Reads a restore point's files for choosing among several: nothing here lets one be written (checkRestorePoint does). */
export async function readRestorePoint(files: readonly NamedPart[], o: {
  restored?: (manifest: Record<string, unknown>) => readonly RestoredFile[];
  origins?: FileOrigins;
}): Promise<KeptRestorePoint & { manifest?: Record<string, unknown> }> {
  const byName = new Map(files.map((f) => [f.filename, f.data] as const));
  let manifest: Record<string, unknown> | undefined;
  try { manifest = JSON.parse(new TextDecoder().decode(byName.get('manifest.json'))) as Record<string, unknown>; } catch { /* none, or not one: damaged below */ }
  const made = typeof manifest?.createdAt === 'string' ? manifest.createdAt : '';
  const as = (origin: KeptRestorePoint['origin'], restored: readonly RestoredFile[] = [], left: readonly string[] = []) => ({ files, made, origin, restored, left,
    lacks: (o.origins?.files ?? []).filter((path) => !restored.some((f) => f.path === path)), ...(manifest ? { manifest } : {}) });
  const damaged = (why: string, restored?: readonly RestoredFile[]) => ({ ...as('damaged', restored), why });
  let restored: readonly RestoredFile[] = [];
  if (o.restored) {
    if (!manifest) return damaged('no manifest.json that can be read');
    try { restored = o.restored(manifest); } catch (e) { return damaged((e as Error).message); }
  }
  for (const [name, want] of Object.entries(restoreFileRecord(manifest) ?? {})) {
    const got = byName.get(name);
    if (!got || got.length !== want.size || await sha256Hex(got) !== want.sha256) return damaged(got ? `${name} isn't the file it records` : `${name} is missing`, restored);
  }
  const of = new Map<string, FileOrigin>();
  for (const f of restored) {
    const got = byName.get(f.file);
    if (!got || got.length !== f.size || await sha256Hex(got) !== f.sha256.toLowerCase()) return damaged(got ? `${f.file} isn't the file it records` : `${f.file} is missing`, restored);
    of.set(f.path, o.origins ? await o.origins.of(f.path, got) : 'original');
  }
  const left = [...of].filter(([, x]) => x !== 'original').map(([path]) => path);
  const first = o.origins ? of.get(o.origins.files.at(0) ?? '') ?? 'unknown' : 'original';
  return as(first === 'original' && left.length ? 'partly' : first, restored, left);
}

/** Whether two restore points describe the same file in the same blocks. */
function samePlace(a: RestoredFile, b: RestoredFile): boolean {
  const at = (f: RestoredFile) => JSON.stringify([...f.extents].sort((x, y) => x.logical - y.logical).map((e) => [e.logical, e.physical, e.length]));
  return a.path === b.path && a.size === b.size && at(a) === at(b);
}

const originalOf = (p: Pick<KeptRestorePoint, 'files'>, f: RestoredFile) => p.files.find((x) => x.filename === f.file)?.data;
const lower = (x: string | undefined) => x?.toLowerCase();

/**
 * What a file on the device is against restore point `p`, knowing the other restore points of the same system too: a
 * later install writes a file `p` doesn't record. It counts as `written` when another one records that write to the same
 * blocks. `unplaced`: it is `p`'s original as an install of ours changes it, byte for byte, but no restore point here
 * records that install, so nothing says that the file still sits where `p` would write it.
 */
export async function fileStateAmong(p: Pick<KeptRestorePoint, 'files'>, f: RestoredFile, got: Uint8Array, others: readonly KeptRestorePoint[], changed?: ChangedByInstall): Promise<DeviceFileState | 'unplaced'> {
  const own = await deviceFileState(f, got);
  if (own !== 'other') return own;
  const sha = await sha256Hex(got);
  if (got.length === f.size && others.some((o) => o.restored.some((g) => samePlace(f, g) && lower(g.written?.sha256) === sha))) return 'written';
  const original = originalOf(p, f);
  return original && await changed?.(f.path, original, got) ? 'unplaced' : 'other';
}

/** One restore point Kiln could write, by what the device has after it. */
export interface RestoreOption<P extends KeptRestorePoint = KeptRestorePoint> {
  point: P;
  as: Exclude<RestoreOrigin, 'unknown'>;
  /** The files that aren't the device's own after it: ones it holds as an install had left them, and ones another install changed that it doesn't hold. */
  left: readonly string[];
  /** Every restore point here that fits the same system, `point` too. */
  system: readonly P[];
}

/**
 * Whether a point's files were found on the system another one knows: every file both hold in the same blocks, and the
 * first one the same, or what an install made of it. `changed` compares byte by byte, which takes seconds.
 */
async function sameSystem(p: KeptRestorePoint, q: KeptRestorePoint, changed?: ChangedByInstall): Promise<boolean> {
  if (contradict(p, q)) return false;
  const f = p.restored.at(0), g = q.restored.at(0);
  if (!f || !g || f.path !== g.path) return false;
  const [a, aw, b, bw] = [lower(f.sha256), lower(f.written?.sha256), lower(g.sha256), lower(g.written?.sha256)];
  if (a === b || aw === b || bw === a || (!!aw && aw === bw)) return true;
  if (!changed) return false;
  const [was, now] = [originalOf(p, f), originalOf(q, g)];
  return !!was && !!now && (await changed(f.path, was, now) || await changed(f.path, now, was));
}

/** Whether a file both points hold lies in different places: then they aren't of one system, whatever a third one says that fits both. */
const contradict = (p: KeptRestorePoint, q: KeptRestorePoint) => p.restored.some((f) => q.restored.some((g) => g.path === f.path && !samePlace(f, g)));

/**
 * The restore points here by the system they belong to. One that fits two systems which contradict each other belongs to
 * both: it can't say which one it is from, so it speaks for neither against the other. In the order given, whatever that is.
 */
async function systems<P extends KeptRestorePoint>(points: readonly P[], changed?: ChangedByInstall): Promise<P[][]> {
  const fits = new Set<string>();
  const pair = (i: number, j: number) => (i < j ? `${i} ${j}` : `${j} ${i}`);
  const compare = async (how?: ChangedByInstall) => {
    for (const [i, p] of points.entries()) for (const [j, q] of points.entries()) if (j > i && !fits.has(pair(i, j)) && await sameSystem(p, q, how)) fits.add(pair(i, j));
  };
  const clashes = new Set<string>();
  points.forEach((p, i) => { points.forEach((q, j) => { if (j >= i && contradict(p, q)) clashes.add(pair(i, j)); }); });
  const clash = (i: number, among: readonly number[]) => among.some((j) => clashes.has(pair(i, j)));
  /** Every largest set of points that hang together without a contradiction. */
  const groups = (): number[][] => {
    const out = new Map<string, number[]>(), been = new Set<string>();
    const grow = (from: readonly number[]) => {
      let set = [...from];
      for (;;) {
        const key = set.sort((x, y) => x - y).join(' ');
        if (been.has(key)) return;
        been.add(key);
        const open = points.map((_, i) => i).filter((i) => !set.includes(i) && !clash(i, set));
        const next = open.filter((i) => set.some((j) => fits.has(pair(i, j))));
        if (!next.length) { out.set(key, set); return; }
        // the ones nothing left contradicts belong to it whichever way it goes on; the others each open a way of their own
        const sure = next.filter((i) => !clash(i, open));
        if (!sure.length) { for (const i of next) grow([...set, i]); return; }
        set = [...set, ...sure];
      }
    };
    points.forEach((_, i) => { grow([i]); });
    return [...out.values()];
  };
  await compare();
  let all = groups();
  // byte by byte only when the hashes leave more than one
  if (all.length > 1 && changed) { await compare(changed); all = groups(); }
  return all.map((g) => points.filter((_, i) => g.includes(i)));
}

/** Whether writing one or the other puts the same files in the same blocks. */
const sameWrite = (p: KeptRestorePoint, q: KeptRestorePoint) => p.restored.length === q.restored.length
  && p.restored.every((f) => q.restored.some((g) => samePlace(f, g) && lower(f.sha256) === lower(g.sha256)));

/**
 * What Kiln can go back to with one device's restore points: one option when the files inside settle it, several when
 * they don't. A date never settles it: then the device's own files do (fittingOptions), or the person. For each system
 * the points belong to: its original, else one that puts back most of it (`partly`), else the ones an earlier install
 * had changed (`changed`). Damaged and unknown points are never an option, and say nothing about the others.
 *
 * `run`: a stopped install's own point, or the one a way back had begun to write. It recorded the device right before
 * that write, so only its system counts, and of a changed system it is the one. `picked`: the zip the person chose,
 * the one of its kind among changed ones.
 */
export async function restoreOptions<P extends KeptRestorePoint>(points: readonly P[], o: { run?: P; picked?: P; changed?: ChangedByInstall } = {}): Promise<RestoreOption<P>[]> {
  const all = await systems(points.filter((p) => p.origin !== 'damaged' && p.origin !== 'unknown'), o.changed);
  const out: RestoreOption<P>[] = [];
  let run = all.filter((s) => o.run && s.includes(o.run));
  // one that fits several systems says nothing about which of them it is: only its own files are sure to go where they were
  if (o.run && run.length > 1) run = [[o.run]];
  for (const system of run.length ? run : all) {
    // of ones that put back the same, the run's own or the picked one stands for them
    const order = [o.run, o.picked].filter((x): x is P => !!x && system.includes(x));
    const options = [...new Set([...order, ...system])].map((point): RestoreOption<P> => {
      const left = [...point.left, ...point.lacks.filter((path) => system.some((x) => x.restored.some((f) => f.path === path && f.written)))];
      return { point, system, left, as: point.origin === 'changed' ? 'changed' : left.length ? 'partly' : 'original' };
    });
    const of = (as: RestoreOption['as']) => options.filter((x) => x.as === as).filter((x, i, l) => l.findIndex((y) => sameWrite(x.point, y.point)) === i);
    const first = (p?: P) => (l: RestoreOption<P>[]) => (p && l.some((x) => sameWrite(x.point, p)) ? l.filter((x) => sameWrite(x.point, p)) : l);
    const originals = first(o.run)(of('original'));
    // of ones that only leave another file behind, one that leaves the fewest unknown bytes: the choice changes nothing else
    const partly = of('partly').sort((x, y) => x.point.left.length - y.point.left.length).slice(0, 1);
    out.push(...(originals.length ? originals : partly.length ? partly : first(o.picked)(first(o.run)(of('changed')))));
  }
  // one that stands for several systems is one choice, with what each of them knows
  return out.filter((x, i) => out.findIndex((y) => y.point === x.point) === i).map((x) => {
    const same = out.filter((y) => y.point === x.point);
    if (same.length === 1) return x;
    const left = [...new Set(same.flatMap((y) => y.left))];
    return { ...x, left, system: [...new Set(same.flatMap((y) => y.system))], as: x.as === 'original' && left.length ? 'partly' : x.as };
  });
}

/**
 * The options that fit the device, by its first file (`got`, at `path`): of a system some restore point records with
 * that very file, as the original or as an install's write. `unplaced`: none does, but it is these ones' original as an
 * install changes it (fileStateAmong). A file in the same state in two places leaves both options.
 */
export async function fittingOptions<P extends KeptRestorePoint>(options: readonly RestoreOption<P>[], path: string, got: Uint8Array, changed?: ChangedByInstall): Promise<{ fit: RestoreOption<P>[]; unplaced: RestoreOption<P>[] }> {
  const fit: RestoreOption<P>[] = [];
  const unplaced: RestoreOption<P>[] = [];
  for (const x of options) {
    const states = await Promise.all(x.system.flatMap((p) => p.restored.filter((f) => f.path === path).map((f) => deviceFileState(f, got))));
    if (states.some((s) => s !== 'other')) fit.push(x);
  }
  if (!fit.length) {
    for (const x of options) {
      const f = x.point.restored.find((y) => y.path === path);
      if (f && await fileStateAmong(x.point, f, got, [], changed) === 'unplaced') unplaced.push(x);
    }
  }
  return { fit, unplaced };
}

/** Whether `file`, by its SHA-256 on the device, is one the option's system records at `path`: as it was, or as an install wrote it. A file the option doesn't write says nothing. */
export function recorded(x: RestoreOption, path: string, sha256: string): boolean {
  const f = x.point.restored.find((y) => y.path === path);
  return !f || x.system.some((p) => p.restored.some((g) => samePlace(f, g) && (lower(g.sha256) === sha256 || lower(g.written?.sha256) === sha256)));
}

/** What two or more options differ in, to name them by: whose system, where its files lie, another file of it, or which install they were saved before. */
export function optionsDiffer(options: readonly RestoreOption[]): 'system' | 'place' | 'file' | 'install' {
  const x = options.at(0);
  if (options.every((y) => y.system === x?.system)) return x?.as === 'changed' ? 'install' : 'file';
  return options.every((y) => lower(y.point.restored.at(0)?.sha256) === lower(x?.point.restored.at(0)?.sha256)) ? 'place' : 'system';
}

/** A RAW chunk of a sparse image: the partition byte offset it starts at, and its bytes. */
interface RawChunk { start: number; bytes: Uint8Array }

/** The RAW chunks of a sparse image parseSparseWrites accepted, by partition offset. */
function rawChunks(sparse: Uint8Array): RawChunk[] {
  const v = new DataView(sparse.buffer, sparse.byteOffset, sparse.byteLength);
  const fileHeader = v.getUint16(8, true), chunkHeader = v.getUint16(10, true), blockSize = v.getUint32(12, true), chunks = v.getUint32(20, true);
  const out: RawChunk[] = [];
  let o = fileHeader, block = 0;
  for (let c = 0; c < chunks; c++) {
    const type = v.getUint16(o, true), count = v.getUint32(o + 4, true), total = v.getUint32(o + 8, true);
    if (type === 0xcac1 && count) out.push({ start: block * blockSize, bytes: sparse.subarray(o + chunkHeader, o + total) });
    block += count;
    o += total;
  }
  return out;
}

/** The bytes the RAW chunks write over `[start, end)`, or undefined if any byte of it isn't written raw. */
function readRaw(raw: readonly RawChunk[], start: number, end: number): Uint8Array | undefined {
  const out = new Uint8Array(end - start);
  let at = start;
  for (const c of raw) {
    const cEnd = c.start + c.bytes.length;
    if (cEnd <= at || c.start >= end) continue;
    if (c.start > at) return undefined; // a gap
    const take = Math.min(cEnd, end) - at;
    out.set(c.bytes.subarray(at - c.start, at - c.start + take), at - start);
    at += take;
    if (at === end) return out;
  }
  return at === end ? out : undefined;
}

/** `got` is the file's bytes from `logical` on, and zeros past its end (the surgical image pads its last block). */
function sameBytes(got: Uint8Array, file: Uint8Array, logical: number): boolean {
  for (let i = 0; i < got.length; i++) if (got[i] !== (logical + i < file.length ? file[logical + i] : 0)) return false;
  return true;
}

/** The partition byte ranges holding a file's blocks (up to its last block), each with the file offset it starts at. */
function fileBlocks(f: RestoredFile, blockSize: number): (ByteRange & { logical: number })[] {
  const need = Math.ceil(f.size / blockSize) * blockSize;
  const out: (ByteRange & { logical: number })[] = [];
  let next = 0;
  for (const e of [...f.extents].sort((a, b) => a.logical - b.logical)) {
    if (e.logical >= need) break;
    if (e.logical !== next || e.length <= 0 || e.physical < 0) throw new RestoreRefused(`The restore point's map of ${nameOf(f.path)} has a gap. ${NOTHING}`);
    const len = Math.min(e.length, need - e.logical);
    out.push({ start: e.physical, end: e.physical + len, logical: e.logical });
    next += e.length;
  }
  if (next < need) throw new RestoreRefused(`The restore point's map of ${nameOf(f.path)} doesn't cover the whole file. ${NOTHING}`);
  return out;
}
