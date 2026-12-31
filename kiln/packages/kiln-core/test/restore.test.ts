// Kiln's checks on an in-place way back before its first write (restore.ts): the restore point is the one Kiln saved,
// made on this device, a whole image for this partition, and it puts back exactly the original files it records; and
// a file on the device is what the install wrote, the original, or neither. Every serial here is made up.
import { describe, expect, it } from 'vitest';
import { sha256Hex } from '../src/bundle';
import {
  RestoreRefused, checkRestorePoint, deviceFileState, fileStateAmong, fittingOptions, optionsDiffer, readRestorePoint, recordRestoreFiles, recorded, restoreFileRecord, restoreOptions, type KeptRestorePoint, type RestoreOption, type RestoreCheckInput, type RestoredFile,
} from '../src/restore';
import type { NamedPart } from '../src/backup';

const BS = 4096;
const BLOCKS = 64;
const SERIAL = '0000fake01';

type Chunk = { raw: Uint8Array } | { skip: number } | { fill: number };

/** A sparse image (format 1.0) from chunks; a RAW chunk's bytes must be whole blocks. */
function sparse(chunks: Chunk[], blocks = BLOCKS): Uint8Array {
  const parts: Uint8Array[] = [];
  let used = 0;
  for (const c of chunks) {
    const [type, count, body] = 'raw' in c ? [0xcac1, c.raw.length / BS, c.raw] : 'fill' in c ? [0xcac2, c.fill, new Uint8Array(4)] : [0xcac3, c.skip, new Uint8Array(0)];
    const h = new DataView(new ArrayBuffer(12));
    h.setUint16(0, type, true); h.setUint32(4, count, true); h.setUint32(8, 12 + body.length, true);
    parts.push(new Uint8Array(h.buffer), body);
    used += count;
  }
  if (used < blocks) {
    const h = new DataView(new ArrayBuffer(12));
    h.setUint16(0, 0xcac3, true); h.setUint32(4, blocks - used, true); h.setUint32(8, 12, true);
    parts.push(new Uint8Array(h.buffer));
  }
  const head = new DataView(new ArrayBuffer(28));
  head.setUint32(0, 0xed26ff3a, true); head.setUint16(4, 1, true); head.setUint16(8, 28, true); head.setUint16(10, 12, true);
  head.setUint32(12, BS, true); head.setUint32(16, blocks, true); head.setUint32(20, chunks.length + (used < blocks ? 1 : 0), true);
  const all = [new Uint8Array(head.buffer), ...parts];
  const out = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of all) { out.set(p, at); at += p.length; }
  return out;
}

/** `n` bytes of a made-up file. */
const fileOf = (n: number, seed: number) => Uint8Array.from({ length: n }, (_, i) => (i * 31 + seed) & 0xff);
/** A file's bytes padded with zeros to whole blocks, as the surgical image writes its last block. */
const padded = (b: Uint8Array, from = 0, len = Math.ceil(b.length / BS) * BS - from) => { const o = new Uint8Array(len); o.set(b.subarray(from, from + len)); return o; };

// the original file: 2.5 blocks, in blocks 10..11 and 20 (logical 0..2 blocks, then 2..3)
const ORIG = fileOf(BS * 2 + BS / 2, 7);
const WRITTEN = fileOf(ORIG.length, 99);
const EXTENTS = [{ logical: 0, physical: 10 * BS, length: 2 * BS }, { logical: 2 * BS, physical: 20 * BS, length: BS }];
const goodSparse = () => sparse([{ skip: 10 }, { raw: padded(ORIG, 0, 2 * BS) }, { skip: 8 }, { raw: padded(ORIG, 2 * BS, BS) }]);

async function point(o: { sparse?: Uint8Array; orig?: Uint8Array; record?: boolean; deviceIdHash?: unknown; extra?: NamedPart } = {}) {
  const files: NamedPart[] = [{ filename: 'restore.sparse', data: o.sparse ?? goodSparse() }, { filename: 'file.orig', data: o.orig ?? ORIG }];
  const kiln = o.record === false ? {} : { kiln: { files: await recordRestoreFiles(files) } };
  if (o.extra) files.push(o.extra);
  const manifest: Record<string, unknown> = { deviceIdHash: 'deviceIdHash' in o ? o.deviceIdHash : await sha256Hex(new TextEncoder().encode(SERIAL)), ...kiln };
  return { files, manifest };
}
const restored = async (o: Partial<RestoredFile> = {}): Promise<RestoredFile[]> => [{
  path: '/system/framework/file.jar', file: 'file.orig', size: ORIG.length, sha256: await sha256Hex(ORIG), extents: EXTENTS,
  written: { sha256: await sha256Hex(WRITTEN), size: WRITTEN.length }, ...o,
}];
async function input(p: Awaited<ReturnType<typeof point>>, o: Partial<RestoreCheckInput> = {}): Promise<RestoreCheckInput> {
  return { files: p.files, sparse: 'restore.sparse', manifest: p.manifest, restored: await restored(), partitionBytes: BLOCKS * BS, partition: 'system', serial: SERIAL, ...o };
}
const refuses = async (i: RestoreCheckInput, why: RegExp) => {
  const e = await checkRestorePoint(i).then(() => undefined, (x: unknown) => x);
  expect(e).toBeInstanceOf(RestoreRefused);
  expect((e as Error).message).toMatch(why);
  expect((e as Error).message).toMatch(/Nothing was written\.$/);
};

describe('checkRestorePoint', () => {
  it('passes a restore point Kiln saved on this device, and says each check that ran', async () => {
    const lines = await checkRestorePoint(await input(await point()));
    expect(lines).toEqual([
      'restore point: each of its 2 files has the size and SHA-256 recorded when it was saved',
      'restore point: made on this device (the SHA-256 of its serial matches)',
      `restore image: whole, for this system partition (${BLOCKS * BS} bytes), every block raw`,
      expect.stringMatching(/^restore image: puts back the original file\.jar \(10240 bytes, SHA-256 [0-9a-f]{12}…\) in its own blocks$/),
      'restore image: writes no block outside those files',
    ]);
    expect(lines.join('\n')).not.toContain(SERIAL);
  });

  it('records each file but the manifest, by size and SHA-256, and reads the record back', async () => {
    const files = [{ filename: 'a', data: new Uint8Array([1, 2]) }, { filename: 'manifest.json', data: new Uint8Array([3]) }];
    const rec = await recordRestoreFiles(files);
    expect(rec).toEqual({ a: { size: 2, sha256: await sha256Hex(new Uint8Array([1, 2])) } });
    expect(restoreFileRecord({ kiln: { files: rec } })).toEqual(rec);
    expect(restoreFileRecord({})).toBeUndefined();
    expect(restoreFileRecord({ kiln: { files: { a: { size: '2', sha256: 'x' } } } })).toBeUndefined();
  });

  describe('the restore point is the one Kiln saved', () => {
    it('refuses a file whose bytes changed since it was saved', async () => {
      const p = await point();
      p.files[1] = { filename: 'file.orig', data: ORIG.map((x, i) => (i === 5 ? x ^ 1 : x)) };
      await refuses(await input(p), /^file\.orig isn't the file Kiln saved in this restore point\./);
    });
    it('refuses a file of another size', async () => {
      const p = await point();
      p.files[0] = { filename: 'restore.sparse', data: p.files[0]!.data.subarray(0, p.files[0]!.data.length - 1) };
      await refuses(await input(p), /^restore\.sparse isn't the file Kiln saved/);
    });
    it('refuses one with a recorded file missing', async () => {
      const p = await point();
      p.files.splice(1, 1);
      await refuses(await input(p), /^This restore point is missing file\.orig\./);
    });
    it('refuses one holding a file Kiln didn\'t save in it', async () => {
      await refuses(await input(await point({ extra: { filename: 'other.bin', data: new Uint8Array(1) } })), /holds other\.bin, which Kiln didn't save in it/);
    });
    it('refuses a record that leaves out the restore image', async () => {
      const p = await point();
      delete (p.manifest.kiln as { files: Record<string, unknown> }).files['restore.sparse'];
      await refuses(await input(p), /doesn't record its restore image/);
    });
    it('refuses one with no restore image at all', async () => {
      await refuses(await input(await point(), { sparse: 'nope.sparse' }), /has no restore image \(nope\.sparse\)/);
    });
    it('without a record (made before Kiln kept one), checks the contents against the original files instead', async () => {
      const lines = await checkRestorePoint(await input(await point({ record: false })));
      expect(lines[0]).toMatch(/made before Kiln recorded each file's SHA-256/);
      expect(lines).toContain('restore image: writes no block outside those files');
    });
    it('without a record or a description of its files, refuses: there is nothing to check it against', async () => {
      await refuses(await input(await point({ record: false }), { restored: undefined }), /doesn't record its files, so Kiln can't check it/);
    });
  });

  describe('made on this device', () => {
    it('refuses one that doesn\'t say which device', async () => {
      await refuses(await input(await point({ deviceIdHash: undefined })), /doesn't say which device it was made on/);
      await refuses(await input(await point({ deviceIdHash: 'not-a-hash' })), /doesn't say which device it was made on/);
    });
    it('refuses another device, and a fastboot that reports no serial', async () => {
      await refuses(await input(await point(), { serial: '0000fake02' }), /^This restore point was made on another device\./);
      await refuses(await input(await point(), { serial: '' }), /made on another device/);
    });
  });

  describe('a whole image for this partition', () => {
    it('refuses a damaged image', async () => {
      const bad = goodSparse();
      bad[0] = 0;
      const p = await point({ sparse: bad });
      await refuses(await input(p), /^The restore image is damaged \(not a valid sparse image: wrong magic\)\./);
    });
    it('refuses one for another partition size', async () => {
      await refuses(await input(await point(), { partitionBytes: (BLOCKS + 1) * BS }), new RegExp(`for a system partition of ${BLOCKS * BS} bytes; this device's is ${(BLOCKS + 1) * BS}`));
    });
    it('refuses one that fills blocks', async () => {
      const p = await point({ sparse: sparse([{ skip: 10 }, { raw: padded(ORIG, 0, 2 * BS) }, { skip: 8 }, { raw: padded(ORIG, 2 * BS, BS) }, { fill: 1 }]) });
      await refuses(await input(p), /fills blocks instead of restoring them/);
    });
  });

  describe('it puts back exactly the original files it records', () => {
    it('refuses one whose original copy is missing or isn\'t the recorded original', async () => {
      await refuses(await input(await point(), { restored: await restored({ file: 'gone.orig' }) }), /missing gone\.orig, the original file\.jar/);
      await refuses(await input(await point(), { restored: await restored({ sha256: await sha256Hex(WRITTEN) }) }), /file\.orig isn't the original file\.jar this restore point records/);
      await refuses(await input(await point(), { restored: await restored({ size: ORIG.length - 1 }) }), /isn't the original file\.jar/);
    });
    it('refuses an image whose bytes in the file\'s blocks aren\'t the original\'s', async () => {
      const p = await point({ sparse: sparse([{ skip: 10 }, { raw: padded(WRITTEN, 0, 2 * BS) }, { skip: 8 }, { raw: padded(ORIG, 2 * BS, BS) }]) });
      await refuses(await input(p), /doesn't hold the original file\.jar/);
    });
    it('refuses an image that leaves part of the file out', async () => {
      const p = await point({ sparse: sparse([{ skip: 10 }, { raw: padded(ORIG, 0, 2 * BS) }]) });
      await refuses(await input(p), /doesn't put back all of file\.jar/);
    });
    it('refuses an image that writes a block outside the files', async () => {
      const p = await point({ sparse: sparse([{ skip: 10 }, { raw: padded(ORIG, 0, 2 * BS) }, { skip: 8 }, { raw: padded(ORIG, 2 * BS, BS) }, { raw: new Uint8Array(BS) }]) });
      await refuses(await input(p), /writes blocks that aren't part of the files it puts back/);
    });
    it('refuses a map of the file with a gap, or one that doesn\'t cover it', async () => {
      await refuses(await input(await point(), { restored: await restored({ extents: [{ ...EXTENTS[0]!, length: BS }, EXTENTS[1]!] }) }), /map of file\.jar has a gap/);
      await refuses(await input(await point(), { restored: await restored({ extents: [EXTENTS[0]!] }) }), /map of file\.jar doesn't cover the whole file/);
    });
  });
});

describe('deviceFileState', () => {
  it('tells what the install wrote, the original, and anything else', async () => {
    const [f] = await restored();
    expect(await deviceFileState(f!, WRITTEN)).toBe('written');
    expect(await deviceFileState(f!, ORIG)).toBe('original');
    expect(await deviceFileState(f!, ORIG.subarray(0, ORIG.length - 1))).toBe('other');
    expect(await deviceFileState(f!, fileOf(ORIG.length, 3))).toBe('other');
    // a restore point that doesn't record what the install wrote: only the original fits
    expect(await deviceFileState({ ...f!, written: undefined }, WRITTEN)).toBe('other');
  });
});

describe('several restore points of one device', () => {
  const A = '/system/a.jar', B = '/system/b.zip';
  const b = (...x: number[]) => Uint8Array.from(x);
  const at = (block: number) => [{ logical: 0, physical: block * BS, length: BS }];
  const STOCK = b(1, 0), OURS = b(9, 1), OURS2 = b(9, 2), NEWER = b(9, 7), UPDATED = b(2, 0), UPDATED_OURS = b(8, 1), ANIM = b(5, 5), OUR_ANIM = b(6, 6), TORN = b(5, 6);
  const whose = (path: string, x: Uint8Array) => (path === B ? (x[0] === 6 ? 'changed' : x[1] === 5 ? 'original' : 'unknown') : x[0]! < 3 ? 'original' : 'changed') as 'original' | 'changed' | 'unknown';
  /** Made `day`: for each file, what it was, what the install wrote, and its block. */
  async function made(day: string, ...files: [string, Uint8Array, Uint8Array, number][]): Promise<KeptRestorePoint> {
    const left = files.filter(([p, was]) => whose(p, was) !== 'original').map(([p]) => p);
    return { made: day, origin: left.includes(A) ? 'changed' : left.length ? 'partly' : 'original', left, lacks: [A, B].filter((p) => !files.some((f) => f[0] === p)),
      files: files.map(([p, was]) => ({ filename: `${p}.orig`, data: was })),
      restored: await Promise.all(files.map(async ([p, was, wrote, block]) => ({ path: p, file: `${p}.orig`, size: was.length, sha256: await sha256Hex(was), extents: at(block), written: { sha256: await sha256Hex(wrote) } }))) };
  }
  /** Proves OURS and OURS2 made from STOCK, not what a later version writes (NEWER). */
  const changed = async (_: string, original: Uint8Array, got: Uint8Array) => original[0] === 1 && got[0] === 9 && got[1]! < 5;
  const say = (l: RestoreOption[]) => l.map((x) => [x.point.made, x.as, ...x.left]);

  it('the original one, however old, and whatever the dates say', async () => {
    for (const [first, second] of [['2026-01', '2026-02'], ['2026-02', '2026-01'], ['', '']] as const) {
      const one = await made(first, [A, STOCK, OURS, 1]), two = await made(second, [A, OURS, OURS2, 1]);
      expect((await restoreOptions([two, one])).map((x) => x.point)).toEqual([one]);
      expect((await restoreOptions([one, two]))[0]).toMatchObject({ as: 'original', left: [], system: expect.arrayContaining([one, two]) });
    }
  });

  it('nothing to choose where writing either puts back the same', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), again = await made('2026-03', [A, STOCK, OURS2, 1]);
    expect(await restoreOptions([one, again])).toHaveLength(1);
  });

  it('two originals that differ are both an option, by either date: an update, or the same files in other places', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), between = await made('2026-02', [A, OURS, OURS2, 1]);
    for (const day of ['2026-03', '2025-01']) {
      const updated = await made(day, [A, UPDATED, UPDATED_OURS, 1]), moved = await made(day, [A, STOCK, OURS, 4]);
      const two = await restoreOptions([one, between, updated]);
      expect(say(two)).toEqual([['2026-01', 'original'], [day, 'original']]);
      expect(optionsDiffer(two)).toBe('system');
      expect(optionsDiffer(await restoreOptions([one, moved]))).toBe('place');
    }
  });

  it('the device\'s own file settles it, unless it says the same of both', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), updated = await made('2026-03', [A, UPDATED, UPDATED_OURS, 1]), moved = await made('2026-03', [A, STOCK, OURS, 4]);
    const two = await restoreOptions([one, updated]);
    expect(await fittingOptions(two, A, OURS, changed)).toEqual({ fit: [two[0]], unplaced: [] });
    expect(await fittingOptions(two, A, UPDATED_OURS, changed)).toEqual({ fit: [two[1]], unplaced: [] });
    expect(await fittingOptions(two, A, NEWER, changed)).toEqual({ fit: [], unplaced: [] });
    // an install no restore point here records: the file is recognized, its place isn't
    expect(await fittingOptions(two, A, OURS2, changed)).toEqual({ fit: [], unplaced: [two[0]] });
    expect((await fittingOptions(await restoreOptions([one, moved]), A, OURS, changed)).fit).toHaveLength(2);
  });

  it('a later install this Kiln doesn\'t know, found by another install: not put together with the first, so both stay an option', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), later = await made('2026-03', [A, NEWER, OURS2, 1]);
    expect(say(await restoreOptions([one, later], { changed }))).toEqual([['2026-01', 'original'], ['2026-03', 'changed', A]]);
    // that install's own restore point puts them together
    const theirs = await made('2026-02', [A, OURS, NEWER, 1]);
    expect(say(await restoreOptions([one, later, theirs], { changed }))).toEqual([['2026-01', 'original']]);
  });

  it('an install from another computer is put with its original by comparing, and only when nothing else does it', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), mine = await made('2026-02', [A, OURS, OURS2, 1]), theirs = await made('2026-02', [A, OURS2, NEWER, 1]);
    let asked = 0;
    const count = async (...x: Parameters<typeof changed>) => { asked++; return changed(...x); };
    expect(say(await restoreOptions([one, mine], { changed: count }))).toEqual([['2026-01', 'original']]);
    expect(asked).toBe(0);
    expect(say(await restoreOptions([one, theirs], { changed: count }))).toEqual([['2026-01', 'original']]);
    expect(asked).toBeGreaterThan(0);
  });

  it('every file counts: our animation or a torn one beside the original first file is partly original, behind a whole original', async () => {
    const first = await made('2026-01', [A, STOCK, OURS, 1], [B, ANIM, OUR_ANIM, 2]);
    const left = await made('2026-02', [A, STOCK, OURS, 1], [B, OUR_ANIM, OUR_ANIM, 2]), torn = await made('2026-03', [A, STOCK, OURS, 1], [B, TORN, OUR_ANIM, 2]);
    const bare = await made('2026-04', [A, STOCK, OURS, 1]);
    expect(say(await restoreOptions([torn, left, bare, first]))).toEqual([['2026-01', 'original']]);
    expect(say(await restoreOptions([left]))).toEqual([['2026-02', 'partly', B]]);
    expect(say(await restoreOptions([torn]))).toEqual([['2026-03', 'partly', B]]);
    // one that doesn't hold the animation is whole until another says that an install changed it since
    expect(say(await restoreOptions([bare]))).toEqual([['2026-04', 'original']]);
    expect(say(await restoreOptions([bare, await made('2026-05', [A, OURS, OURS2, 1], [B, ANIM, OUR_ANIM, 2])]))).toEqual([['2026-04', 'partly', B]]);
  });

  it.each([['an install of the same bytes', OURS], ['an install only it records', OURS2]] as const)('two points that put a file in different places are never one system, whatever fits both, in any order: %s', async (_, wrote) => {
    // P: the original; then the system written anew with its animation at another place, and Q found ours there; R fits both
    const P = await made('2026-01', [A, STOCK, OURS, 1], [B, ANIM, OUR_ANIM, 2]), Q = await made('2026-03', [A, STOCK, OURS, 1], [B, OUR_ANIM, OUR_ANIM, 7]), R = await made('2026-02', [A, STOCK, wrote, 1]);
    for (const l of [[P, R, Q], [P, Q, R], [R, P, Q], [R, Q, P], [Q, P, R], [Q, R, P]]) {
      const options = await restoreOptions(l);
      // the other system's: Q, or R, which leaves the animation alone wherever it lies
      expect(options.map((x) => x.as).sort()).toEqual(['original', 'partly']);
      expect(options.find((x) => x.as === 'original')!.point).toBe(P);
      expect([Q, R]).toContain(options.find((x) => x.as === 'partly')!.point);
      expect(optionsDiffer(options)).toBe('place');
      for (const x of options) expect(x.system.includes(P) && x.system.includes(Q)).toBe(false);
      // the device can't say either: its first file is one that both know, or that R wrote, which fits both
      for (const on of [OURS, wrote]) expect((await fittingOptions(options, A, on)).fit).toHaveLength(2);
      for (const x of options) expect(x.system).toContain(R);
      // a stopped run that fits both: only its own files are sure to go where they were
      expect((await restoreOptions(l, { run: R })).map((x) => x.point)).toEqual([R]);
      expect((await restoreOptions(l, { run: P })).map((x) => x.point)).toEqual([P]);
    }
  });

  it('one that fits two systems and is the best of both is one choice', async () => {
    const P = await made('2026-01', [A, STOCK, OURS, 1], [B, OUR_ANIM, OUR_ANIM, 2]), Q = await made('2026-03', [A, STOCK, OURS, 1], [B, OUR_ANIM, OUR_ANIM, 7]), R = await made('2026-02', [A, STOCK, OURS2, 1]);
    for (const l of [[P, R, Q], [P, Q, R], [R, P, Q], [R, Q, P], [Q, P, R], [Q, R, P]]) expect(say(await restoreOptions(l))).toEqual([['2026-02', 'partly', B]]);
  });

  it('three of one system stay one, whichever two the hashes alone put together', async () => {
    // the byte by byte comparison is asked for only where they don't, and what it says holds for every order
    const one = await made('2026-01', [A, STOCK, OURS, 1]), other = await made('2026-02', [A, OURS2, b(9, 3), 1]), last = await made('2026-03', [A, b(9, 3), b(9, 4), 1]);
    for (const l of [[one, other, last], [last, other, one], [other, one, last]]) {
      expect((await restoreOptions(l)).length).toBeGreaterThan(1);
      expect((await restoreOptions(l, { changed })).map((x) => [x.point, x.system.length])).toEqual([[one, 3]]);
    }
  });

  it('what a restore point\'s system records of a file, by its hash and its place', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), two = await made('2026-02', [A, OURS, OURS2, 1]);
    const [x] = await restoreOptions([one, two]);
    for (const [bytes, want] of [[STOCK, true], [OURS, true], [OURS2, true], [NEWER, false]] as const) expect(recorded(x!, A, await sha256Hex(bytes))).toBe(want);
    expect(recorded(x!, B, 'any')).toBe(true); // it doesn't write that one
    expect(recorded(x!, A, '')).toBe(false); // gone
  });

  it('a stopped run\'s own point: it, when it is an original; else only what its system has', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), updated = await made('2025-01', [A, UPDATED, UPDATED_OURS, 1]);
    expect((await restoreOptions([one, updated], { run: updated })).map((x) => x.point)).toEqual([updated]);
    // two originals of one system that differ in the other file: the run's own, whichever way round they are kept
    const mine = await made('2026-03', [A, STOCK, OURS, 1], [B, ANIM, OUR_ANIM, 2]), other_ = await made('2026-04', [A, STOCK, OURS, 1], [B, b(4, 5), OUR_ANIM, 2]);
    expect(optionsDiffer(await restoreOptions([mine, other_]))).toBe('file');
    for (const l of [[mine, other_], [other_, mine]]) expect((await restoreOptions(l, { run: mine })).map((x) => x.point)).toEqual([mine]);
    const run = await made('2025-02', [A, UPDATED_OURS, b(8, 2), 1]);
    expect((await restoreOptions([one, updated, run], { run })).map((x) => x.point)).toEqual([updated]);
    const other = await made('2026-02', [A, UPDATED_OURS, b(8, 3), 1]);
    expect((await restoreOptions([one, other, run], { run })).map((x) => [x.point, x.as])).toEqual([[run, 'changed']]);
  });

  it('only changed ones: each is an option, and the zip the person picked is the one', async () => {
    const two = await made('2026-02', [A, OURS, OURS2, 1]), three = await made('2026-03', [A, OURS2, NEWER, 1]);
    const both = await restoreOptions([two, three]);
    expect(say(both)).toEqual([['2026-02', 'changed', A], ['2026-03', 'changed', A]]);
    expect(optionsDiffer(both)).toBe('install');
    expect((await restoreOptions([two, three], { picked: three })).map((x) => x.point)).toEqual([three]);
  });

  it('a damaged or unknown one is never an option, and what it records isn\'t trusted', async () => {
    const one = await made('2026-01', [A, STOCK, OURS, 1]), later = await made('2026-03', [A, NEWER, OURS2, 1]);
    // it claims to have written NEWER over the first one's files: damaged, that claim puts nothing together
    const claims = { ...await made('2026-02', [A, OURS, NEWER, 1]), origin: 'damaged' as const };
    expect(await restoreOptions([one, later, claims], { changed })).toHaveLength(2);
    expect(await restoreOptions([claims, { ...one, origin: 'unknown' }])).toEqual([]);
  });

  it('a file on the device: what another restore point of the same system records there, or recognized without its place', async () => {
    const first = await made('2026-01', [A, STOCK, OURS, 1]);
    const f = first.restored[0]!;
    expect(await fileStateAmong(first, f, OURS, [], undefined)).toBe('written');
    expect(await fileStateAmong(first, f, STOCK, [], undefined)).toBe('original');
    expect(await fileStateAmong(first, f, OURS2, [], undefined)).toBe('other');
    expect(await fileStateAmong(first, f, OURS2, [], changed)).toBe('unplaced');
    expect(await fileStateAmong(first, f, NEWER, [], changed)).toBe('other');
    expect(await fileStateAmong(first, f, OURS2, [await made('2026-02', [A, OURS, OURS2, 1])], changed)).toBe('written');
    // the same write in other blocks says nothing about these
    expect(await fileStateAmong(first, f, OURS2, [await made('2026-02', [A, OURS, OURS2, 3])], changed)).toBe('unplaced');
  });

  it('reads one: what it holds from every file inside, and damaged when they are not the ones it records', async () => {
    const { files, manifest } = await point();
    const all = [...files, { filename: 'manifest.json', data: new TextEncoder().encode(JSON.stringify({ ...manifest, createdAt: '2026-01' })) }];
    const files_ = await restored();
    const FIRST = files_[0]!.path;
    const origins = (x: 'original' | 'changed' | 'unknown', first = FIRST) => ({ files: [first, B], of: async () => x });
    const read = (x: NamedPart[], o = origins('original')) => readRestorePoint(x, { restored: () => files_, origins: o });
    expect(await read(all)).toMatchObject({ origin: 'original', made: '2026-01', left: [], lacks: [B] });
    expect(await read(all, origins('changed'))).toMatchObject({ origin: 'changed', left: [FIRST] });
    expect(await read(all, origins('unknown'))).toMatchObject({ origin: 'unknown' });
    // its first file is the device's own, another one isn't
    const second = { ...files_[0]!, path: B };
    const both = await readRestorePoint(all, { restored: () => [files_[0]!, second], origins: { files: [FIRST, B], of: async (path) => (path === B ? 'unknown' : 'original') } });
    expect(both).toMatchObject({ origin: 'partly', left: [B], lacks: [] });
    expect(await read(all, origins('original', '/system/not-in-it'))).toMatchObject({ origin: 'unknown' });
    expect(await read(all.map((f) => (f.filename === 'file.orig' ? { ...f, data: WRITTEN } : f)))).toMatchObject({ origin: 'damaged' });
    expect(await read(all.filter((f) => f.filename !== 'restore.sparse'))).toMatchObject({ origin: 'damaged' });
    expect(await read(files)).toMatchObject({ origin: 'damaged', made: '' });
    expect(await readRestorePoint(all, { restored: () => { throw new Error('no'); } })).toMatchObject({ origin: 'damaged' });
  });
});
