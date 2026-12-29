// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Rockchip resource containers (RSCE) and the boot image's second block: read, replace files, rebuild, read back.
// Synthetic inputs only, laid out as src/rsce.ts describes: a container like a stock Rockchip boot image's (a device
// tree, splash pictures, battery pictures), each entry with its SHA-1, inside header v0..v2 boot images.

import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import {
  RSCE_LOGOS, bootSecond, checkSplashBmp, isRsce, parseRsce, readBootRsce, replaceBootRsceEntries, replaceBootRsceLogos,
  replaceBootSecond, replaceRsceEntries, rsceHashMismatches,
} from '../src/index';
import { bootImage, pattern } from './vectors/synth';

const enc = new TextEncoder();
const B = 512;
const align = (x: number, a: number) => Math.ceil(x / a) * a;
const sha1 = (d: Uint8Array) => new Uint8Array(createHash('sha1').update(d).digest());
const sha256 = (d: Uint8Array) => new Uint8Array(createHash('sha256').update(d).digest());

/** An 8-bit BI_RLE8 BMP, `w`x`h`, bottom-up: one run of `index` per row, as a flat splash is. */
function rle8Bmp(w: number, h: number, index = 0): Uint8Array {
  const rows: number[] = [];
  for (let y = 0; y < h; y++) {
    for (let n = w; n > 0; n -= Math.min(n, 255)) rows.push(Math.min(n, 255), index);
    rows.push(0, 0);
  }
  rows.push(0, 1);
  const out = new Uint8Array(1078 + rows.length);
  const v = new DataView(out.buffer);
  out.set(enc.encode('BM'));
  v.setUint32(2, out.length, true); v.setUint32(10, 1078, true);
  v.setUint32(14, 40, true); v.setInt32(18, w, true); v.setInt32(22, h, true);
  v.setUint16(26, 1, true); v.setUint16(28, 8, true); v.setUint32(30, 1, true); v.setUint32(34, rows.length, true);
  v.setUint32(46, 256, true); v.setUint32(50, 256, true);
  out.set(rows, 1078);
  return out;
}

/** A 24-bit uncompressed BMP header with its pixels (zeros). */
function bmp24(w: number, h: number, compression = 0): Uint8Array {
  const row = align(w * 3, 4);
  const out = new Uint8Array(54 + row * h);
  const v = new DataView(out.buffer);
  out.set(enc.encode('BM'));
  v.setUint32(2, out.length, true); v.setUint32(10, 54, true);
  v.setUint32(14, 40, true); v.setInt32(18, w, true); v.setInt32(22, h, true);
  v.setUint16(26, 1, true); v.setUint16(28, 24, true); v.setUint32(30, compression, true);
  return out;
}

interface FileIn { name: string; data: Uint8Array; hash?: 'sha1' | 'sha256' | 'none' }

/** An RSCE container: header block, one block per entry, then each file on its own blocks. */
function rsce(files: FileIn[], opts: { gap?: number } = {}): Uint8Array {
  let at = (1 + files.length) * B + (opts.gap ?? 0) * B;
  const offs = files.map((f) => { const o = at; at = align(at + f.data.length, B); return o; });
  const out = new Uint8Array(at);
  const v = new DataView(out.buffer);
  out.set(enc.encode('RSCE'));
  out[8] = 1; out[9] = 1; out[10] = 1;
  v.setUint32(12, files.length, true);
  out.set(pattern(16, 3), 64); // bytes the rebuild must keep as they are
  files.forEach((f, i) => {
    const e = (1 + i) * B;
    out.set(enc.encode('ENTR'), e);
    out.set(enc.encode(f.name), e + 4);
    const kind = f.hash ?? 'sha1';
    if (kind !== 'none') {
      const h = kind === 'sha1' ? sha1(f.data) : sha256(f.data);
      out.set(h, e + 224);
      v.setUint32(e + 256, h.length, true);
    }
    v.setUint32(e + 260, offs[i]! / B, true);
    v.setUint32(e + 264, f.data.length, true);
    out.set(f.data, offs[i]!);
  });
  return out;
}

const DTB = (() => { const d = pattern(3000, 11); d.set([0xd0, 0x0d, 0xfe, 0xed]); return d; })();
const STOCK_LOGO = rle8Bmp(72, 72, 0);
const FILES: FileIn[] = [
  { name: 'rk-kernel.dtb', data: DTB },
  { name: 'battery_1.bmp', data: rle8Bmp(22, 11, 3) },
  { name: 'logo.bmp', data: STOCK_LOGO },
  { name: 'logo_kernel.bmp', data: STOCK_LOGO },
  { name: 'battery_0.bmp', data: rle8Bmp(22, 11, 4) },
];
const STOCK = rsce(FILES);

function boot(version: number, second: Uint8Array, extra: { avb?: boolean; size?: number; id?: 'sha1' | 'sha256' } = {}) {
  return bootImage({
    version, pageSize: 2048, kernel: pattern(10000, 1), ramdisk: pattern(3000, 2), second,
    recoveryDtbo: version >= 1 ? pattern(700, 4) : undefined, dtb: version >= 2 ? DTB : undefined,
    id: extra.id ?? 'sha1', avb: extra.avb, size: extra.size,
  });
}

/** Each block of a v0..v2 image, by the header's sizes, and the id as mkbootimg computes it. */
function blocksOf(img: Uint8Array) {
  const v = new DataView(img.buffer, img.byteOffset, img.byteLength);
  const version = v.getUint32(40, true), page = v.getUint32(36, true);
  const at = [8, 16, 24, ...(version >= 1 ? [1632] : []), ...(version >= 2 ? [1648] : [])];
  let end = page;
  const blocks = at.map((o) => { const s = v.getUint32(o, true); const b = img.subarray(end, end + s); end = align(end + s, page); return b; });
  const h = createHash(img.subarray(596, 608).some((x) => x) ? 'sha256' : 'sha1');
  for (const b of blocks) { const s = Buffer.alloc(4); s.writeUInt32LE(b.length); h.update(b).update(s); }
  return { blocks, end, id: new Uint8Array(h.digest()), version };
}

describe('parseRsce', () => {
  it('reads every entry: name, offset, size, data and digest', async () => {
    const r = parseRsce(STOCK);
    expect(isRsce(STOCK)).toBe(true);
    expect([r.headerBlocks, r.tableBlock, r.entryBlocks]).toEqual([1, 1, 1]);
    expect(r.entries.map((e) => e.path)).toEqual(FILES.map((f) => f.name));
    expect(r.entries[0]!.offset).toBe(6 * B);
    r.entries.forEach((e, i) => {
      expect(e.offset % B).toBe(0);
      expect(e.data).toEqual(FILES[i]!.data);
      expect(e.size).toBe(FILES[i]!.data.length);
      expect(e.hashSize).toBe(20);
    });
    expect(await rsceHashMismatches(r)).toEqual([]);
  });

  it('reads SHA-256 digests and entries with none', async () => {
    const r = parseRsce(rsce([{ name: 'a', data: pattern(10, 1), hash: 'sha256' }, { name: 'b', data: pattern(10, 2), hash: 'none' }]));
    expect(r.entries.map((e) => e.hashSize)).toEqual([32, 0]);
    expect(await rsceHashMismatches(r)).toEqual([]);
  });

  it('refuses what is not a sound container', () => {
    const bad = (f: (d: Uint8Array, v: DataView) => void) => {
      const d = STOCK.slice();
      f(d, new DataView(d.buffer));
      return () => parseRsce(d);
    };
    expect(() => parseRsce(new Uint8Array(100))).toThrow(/not a Rockchip resource image/);
    expect(bad((d) => d.set(enc.encode('RSCX')))).toThrow(/not a Rockchip resource image/);
    expect(bad((_, v) => v.setUint32(12, 0, true))).toThrow(/0 entries/);
    expect(bad((_, v) => v.setUint32(12, 900, true))).toThrow(/table runs past the end/);
    expect(bad((d) => d.set(enc.encode('ENTX'), 2 * B))).toThrow(/entry 1 has no ENTR tag/);
    expect(bad((d) => d.fill(0, 2 * B + 4, 2 * B + 224))).toThrow(/entry 1 has no name/);
    expect(bad((d) => d.fill(0x41, 2 * B + 4, 2 * B + 224))).toThrow(/unterminated name/);
    expect(bad((_, v) => v.setUint32(2 * B + 256, 16, true))).toThrow(/unknown digest size 16/);
    expect(bad((_, v) => v.setUint32(2 * B + 260, 3, true))).toThrow(/inside the header or table/);
    expect(bad((_, v) => v.setUint32(2 * B + 264, 1 << 24, true))).toThrow(/runs past the end/);
    expect(bad((_, v) => v.setUint32(2 * B + 260, 6, true))).toThrow(/overlap/);
    expect(bad((d) => d.set(enc.encode('logo.bmp\0'), 5 * B + 4))).toThrow(/names logo.bmp twice/);
  });
});

describe('replaceRsceEntries', () => {
  it('rebuilds the same container byte for byte when nothing changes', async () => {
    expect(await replaceRsceEntries(STOCK, {})).toEqual(STOCK);
    expect(await replaceRsceEntries(STOCK, { 'logo.bmp': STOCK_LOGO.slice() })).toEqual(STOCK);
  });

  it('replaces only the named files, re-digests them and keeps every other byte', async () => {
    const ours = rle8Bmp(80, 128, 7);
    expect(ours.length).not.toBe(STOCK_LOGO.length);
    const out = await replaceRsceEntries(STOCK, { 'logo.bmp': ours, 'logo_kernel.bmp': ours });
    expect(out.length % B).toBe(0);
    const before = parseRsce(STOCK), after = parseRsce(out);
    expect(after.entries.map((e) => e.path)).toEqual(before.entries.map((e) => e.path));
    after.entries.forEach((e, i) => {
      const b = before.entries[i]!;
      expect(e.offset % B).toBe(0);
      if (e.path.startsWith('logo')) {
        expect(e.data).toEqual(ours);
        expect(e.hash).toEqual(sha1(ours));
      } else {
        expect(e.data).toEqual(b.data);
        expect(e.hash).toEqual(b.hash);
      }
    });
    expect(await rsceHashMismatches(after)).toEqual([]);
    expect(out.subarray(0, B)).toEqual(STOCK.subarray(0, B)); // the header block as it was
    // each table entry differs from stock only in its offset, size and digest
    for (let i = 0; i < FILES.length; i++) {
      const e = (1 + i) * B;
      for (let j = 0; j < B; j++) if (j < 224 || j >= 268) expect(out[e + j], `entry ${i} byte ${j}`).toBe(STOCK[e + j]);
    }
    // the files after a grown one move to the next free block, padded with zeros
    expect(after.entries[4]!.offset).toBe(align(after.entries[3]!.offset + ours.length, B));
    expect(out.subarray(after.entries[4]!.offset + after.entries[4]!.size).every((x) => x === 0)).toBe(true);
  });

  it('keeps the digest kind of each replaced entry', async () => {
    const c = rsce([{ name: 'logo.bmp', data: STOCK_LOGO, hash: 'sha256' }, { name: 'x', data: pattern(5, 1), hash: 'none' }]);
    const ours = rle8Bmp(10, 10, 1);
    const r = parseRsce(await replaceRsceEntries(c, { 'logo.bmp': ours, x: pattern(9, 2) }));
    expect(r.entries[0]!.hash).toEqual(sha256(ours));
    expect(r.entries[1]!.hashSize).toBe(0);
  });

  it('closes a gap after the table', async () => {
    const gapped = rsce(FILES, { gap: 3 });
    expect(await replaceRsceEntries(gapped, {})).toEqual(STOCK);
  });

  it('refuses a name the container lacks, an empty file and a damaged input', async () => {
    await expect(replaceRsceEntries(STOCK, { 'boot_logo.bmp': STOCK_LOGO })).rejects.toThrow(/no boot_logo.bmp to replace/);
    await expect(replaceRsceEntries(STOCK, { 'logo.bmp': new Uint8Array(0) })).rejects.toThrow(/new logo.bmp is empty/);
    const damaged = STOCK.slice();
    damaged[parseRsce(STOCK).entries[0]!.offset + 100]! ^= 1;
    await expect(replaceRsceEntries(damaged, { 'logo.bmp': STOCK_LOGO })).rejects.toThrow(/damaged: the digest of rk-kernel.dtb/);
  });
});

describe('replaceBootSecond', () => {
  for (const version of [0, 1, 2]) {
    it(`header v${version}: swaps the second block, keeps the others, fixes the header and id`, async () => {
      const img = boot(version, STOCK);
      const bigger = await replaceRsceEntries(STOCK, { 'logo.bmp': rle8Bmp(200, 200, 9) });
      const out = await replaceBootSecond(img, bigger);
      expect(out.length).toBe(img.length);
      const a = blocksOf(img), b = blocksOf(out);
      expect(b.blocks[2]).toEqual(bigger);
      b.blocks.forEach((blk, i) => { if (i !== 2) expect(blk).toEqual(a.blocks[i]); });
      expect(out.subarray(576, 596)).toEqual(b.id);
      expect(out.subarray(596, 608).every((x) => x === 0)).toBe(true);
      const v = new DataView(out.buffer);
      if (version >= 1) {
        expect(Number(v.getBigUint64(1636, true))).toBe(2048 + [10000, 3000, bigger.length].reduce((n, s) => n + align(s, 2048), 0));
      }
      // the header page differs only in the second's size, the recovery DTBO's offset and the id
      for (let i = 0; i < 2048; i++) {
        if ((i >= 24 && i < 28) || (i >= 576 && i < 608) || (i >= 1636 && i < 1644)) continue;
        expect(out[i], `header byte ${i}`).toBe(img[i]);
      }
      expect(out.subarray(b.end).every((x) => x === 0)).toBe(true);
      expect(bootSecond(out)).toEqual(bigger);
    });
  }

  it('gives back the same image when the second block is the same', async () => {
    const img = boot(2, STOCK);
    const fixed = await replaceBootSecond(img, STOCK); // the synthetic id is filler; this one is computed
    expect(await replaceBootSecond(fixed, STOCK)).toEqual(fixed);
  });

  it('keeps a SHA-256 id a SHA-256 id', async () => {
    const out = await replaceBootSecond(boot(2, STOCK, { id: 'sha256' }), STOCK);
    expect(out.subarray(576, 608)).toEqual(blocksOf(out).id);
  });

  it('keeps and moves an AVB footer', async () => {
    const img = boot(2, STOCK, { avb: true });
    const bigger = await replaceRsceEntries(STOCK, { 'logo.bmp': rle8Bmp(200, 200, 9) });
    const out = await replaceBootSecond(img, bigger);
    const f = new DataView(out.buffer, out.length - 64);
    expect(new TextDecoder().decode(out.subarray(out.length - 64, out.length - 60))).toBe('AVBf');
    const end = blocksOf(out).end;
    expect(Number(f.getBigUint64(12, false))).toBe(end);
    expect(Number(f.getBigUint64(20, false))).toBe(align(end, 4096));
    expect(new TextDecoder().decode(out.subarray(align(end, 4096), align(end, 4096) + 4))).toBe('AVB0');
  });

  it('refuses a second block that does not fit the partition', async () => {
    const img = boot(2, STOCK, { size: 0x10000 });
    const huge = await replaceRsceEntries(STOCK, { 'logo.bmp': pattern(80000, 9) });
    await expect(replaceBootSecond(img, huge)).rejects.toThrow(/does not fit the 65536-byte partition/);
  });

  it('refuses images it cannot rebuild', async () => {
    await expect(replaceBootSecond(new Uint8Array(4096), STOCK)).rejects.toThrow(/no ANDROID! magic/);
    const v3 = bootImage({ version: 3, pageSize: 4096, kernel: pattern(100, 1), ramdisk: pattern(100, 2), id: 'sha1' });
    await expect(replaceBootSecond(v3, STOCK)).rejects.toThrow(/header v3 has no second block/);
    const trailer = bootImage({ version: 2, pageSize: 2048, kernel: pattern(100, 1), ramdisk: pattern(100, 2), second: STOCK, id: 'sha1', tail: pattern(64, 9) });
    const refused = replaceBootSecond(trailer, STOCK);
    await expect(refused).rejects.toThrow(/data after its last block/);
    await expect(refused).rejects.toMatchObject({ reason: { kind: 'resourceTail', version: 2, pageSize: 2048 } });
  });
});

describe('replaceBootSecond past the last block', () => {
  it('drops a page-aligned copy of the DTB there, as the boot patch does', async () => {
    const img = boot(2, STOCK, { size: 0x40000 });
    const at = 0x3f000;
    img.set(DTB, at);
    const out = await replaceBootSecond(img, STOCK);
    expect(out.subarray(at, at + DTB.length).every((x) => x === 0)).toBe(true);
    expect(blocksOf(out).blocks[4]).toEqual(DTB);
    img[at + DTB.length + 1] = 1;
    await expect(replaceBootSecond(img, STOCK)).rejects.toThrow(/data after its last block/);
  });
});

describe('replaceBootRsceLogos', () => {
  it('writes the new splash as logo.bmp and logo_kernel.bmp and leaves the rest of the boot image alone', async () => {
    const img = boot(2, STOCK);
    const ours = rle8Bmp(80, 128, 5);
    const out = await replaceBootRsceLogos(img, ours);
    const r = readBootRsce(out);
    expect(RSCE_LOGOS.map((n) => r.entries.find((e) => e.path === n)!.data)).toEqual([ours, ours]);
    expect(r.entries.find((e) => e.path === 'rk-kernel.dtb')!.data).toEqual(DTB);
    expect(await rsceHashMismatches(r)).toEqual([]);
    const a = blocksOf(img), b = blocksOf(out);
    expect([b.blocks[0], b.blocks[1], b.blocks[3], b.blocks[4]]).toEqual([a.blocks[0], a.blocks[1], a.blocks[3], a.blocks[4]]);
    expect(out.subarray(576, 596)).toEqual(b.id);
  });

  it('refuses a boot image without the splash entries or without a resource image', async () => {
    const noLogo = boot(2, rsce([FILES[0]!, FILES[2]!]));
    const refused = replaceBootRsceLogos(noLogo, STOCK_LOGO);
    await expect(refused).rejects.toThrow(/no logo_kernel.bmp to replace/);
    await expect(refused).rejects.toMatchObject({ reason: { kind: 'missingKernelLogo' } });
    await expect(replaceBootRsceLogos(boot(2, new Uint8Array(0)), STOCK_LOGO)).rejects.toThrow(/no second block/);
    await expect(replaceBootRsceEntries(boot(2, pattern(4096, 1)), {})).rejects.toThrow(/not a Rockchip resource image/);
  });

  it('replaces custom splash names and rejects forbidden entries (guards against cross-flashing)', async () => {
    const x2iStyle = boot(2, rsce([
      FILES[0]!,
      { name: 'logo.bmp', data: STOCK_LOGO },
      { name: 'logo90.bmp', data: bmp24(16, 16) },
      { name: 'logo180.bmp', data: bmp24(16, 16) },
      { name: 'logo270.bmp', data: bmp24(16, 16) },
    ]));
    const ours = rle8Bmp(80, 128, 7);
    const x2iNames = ['logo.bmp', 'logo90.bmp', 'logo180.bmp', 'logo270.bmp'];
    const out = await replaceBootRsceLogos(x2iStyle, ours, x2iNames, { forbid: ['logo_kernel.bmp'] });
    const r = readBootRsce(out);
    for (const n of x2iNames) {
      expect(r.entries.find((e) => e.path === n)!.data).toEqual(ours);
    }
    expect(await rsceHashMismatches(r)).toEqual([]);
    // An X1i/XL image (which has logo_kernel.bmp) must be refused by X2i's forbid list.
    await expect(replaceBootRsceLogos(boot(2, STOCK), ours, x2iNames, { forbid: ['logo_kernel.bmp'] }))
      .rejects.toThrow(/logo_kernel\.bmp/);
    // Missing any required X2i logo must fail instead of silently leaving stock splashes behind.
    const partial = boot(2, rsce([FILES[0]!, { name: 'logo.bmp', data: STOCK_LOGO }]));
    await expect(replaceBootRsceLogos(partial, ours, x2iNames, { forbid: ['logo_kernel.bmp'] }))
      .rejects.toThrow(/no logo90\.bmp/);
  });

  it('takes only BMPs the bootloader draws', async () => {
    expect(checkSplashBmp(rle8Bmp(80, 128))).toEqual({ width: 80, height: 128, bpp: 8, compression: 1, topDown: false });
    expect(checkSplashBmp(bmp24(80, 128)).bpp).toBe(24);
    expect(() => checkSplashBmp(pattern(100, 1))).toThrow(/not a BMP/);
    expect(() => checkSplashBmp(bmp24(80, 128, 1))).toThrow(/24-bit with compression 1/);
    const short = rle8Bmp(10, 10).slice(0, -2);
    expect(() => checkSplashBmp(short)).toThrow(/says it is/);
    await expect(replaceBootRsceLogos(boot(2, STOCK), bmp24(8, 8, 2))).rejects.toThrow(/the bootloader draws/);
  });
});
