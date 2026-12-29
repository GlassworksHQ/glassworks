// SPDX-License-Identifier: MIT
// Copyright (c) 2026 aguilaair
// Written clean-room from docs/research/kiln-cleanroom/bootpatch-spec.md ("Reading the boot image").
//
// The repack keeps only the header page, the blocks, the vbmeta block and the AVB footer. The spec
// checks two of the ranges it drops: from the end of the last block to the vbmeta block (to the end
// of the image without AVB data), and from the end of the vbmeta block to the footer. A non-zero
// byte there would be lost, so the patch must refuse the image, unless it is a page-aligned copy of
// one of the image's own blocks, which the repack keeps anyway, or (as the first data there) the last
// page or more of one, left by an older, longer image. Padding inside the header page and
// between blocks is not checked.

import { describe, expect, it } from 'vitest';
import { type MagiskBinaries, patchBootImage } from '../src/index';
import { readBootImage } from '../src/bootimage';
import { S_IFDIR, S_IFREG, a32Words, bootImage, cpioNewc, elf, gzipStored, pattern, type BootIn } from './vectors/synth';

const MAGISK: MagiskBinaries = { magiskinit: elf(0x28, pattern(600, 1)), magisk: elf(0x28, pattern(2000, 2)), initLd: a32Words(150, 3) };
const RAMDISK = gzipStored(cpioNewc([
  { name: 'init', mode: S_IFREG | 0o750, data: pattern(900, 10) },
  { name: 'system', mode: S_IFDIR | 0o755 },
]));
const image = (over: Partial<BootIn> = {}) => bootImage({
  version: 2, pageSize: 2048, kernel: pattern(5000, 20), ramdisk: RAMDISK, dtb: pattern(300, 21), id: 'sha1', avb: true, size: 0x40000, ...over,
});
const patch = (boot: Uint8Array) => patchBootImage({ boot, magisk: MAGISK, overlay: [] });
const footer = (b: Uint8Array) => new DataView(b.buffer, b.length - 64, 64);

describe('bytes the repack would drop', () => {
  it('patches an image whose dropped ranges are all zero', async () => {
    expect((await patch(image())).image).toHaveLength(0x40000);
    expect((await patch(image({ avb: false }))).image).toHaveLength(0x40000);
  });

  it('refuses a non-zero byte between the last block and the vbmeta block', async () => {
    const refused = patch(image({ tail: new Uint8Array([0, 0, 1]) }));
    await expect(refused).rejects.toThrow('unsupported');
    await expect(refused).rejects.toMatchObject({ reason: { kind: 'bootTail', version: 2, pageSize: 2048, region: 'afterBlocks' } });
  });

  it('refuses a non-zero byte between the vbmeta block and the footer', async () => {
    const b = image();
    b[b.length - 65] = 1;
    const refused = patch(b);
    await expect(refused).rejects.toThrow('unsupported');
    await expect(refused).rejects.toMatchObject({ reason: { kind: 'bootTail', region: 'beforeFooter' } });
  });

  it('refuses a non-zero byte at the end of an image without AVB data', async () => {
    const b = image({ avb: false });
    b[b.length - 1] = 1;
    await expect(patch(b)).rejects.toThrow('unsupported');
  });

  // A shorter image written over a longer one leaves the longer one's DTB behind (SONOFF NSPanel Pro (Gen 2), 4.10.0).
  const DTB = pattern(300, 21);
  const withCopy = (at: number, copy: Uint8Array = DTB) => {
    const b = image({ avb: false });
    b.set(copy, at);
    return b;
  };

  it('drops a page-aligned copy of the DTB past the last block, and keeps the DTB', async () => {
    const out = (await patch(withCopy(0x20000))).image;
    expect(out).toHaveLength(0x40000);
    expect(out.subarray(0x20000, 0x20000 + DTB.length).every((x) => x === 0)).toBe(true);
    expect(readBootImage(out).dtb).toEqual(DTB);
  });

  it('still refuses a copy of the DTB between the vbmeta block and the footer', async () => {
    const b = image();
    b.set(DTB, 0x20000);
    await expect(patch(b)).rejects.toThrow('unsupported');
  });

  it('refuses a near-copy of the DTB, a copy off a page boundary, or a copy with data in its padding', async () => {
    const near = DTB.slice();
    near[299] = near[299]! ^ 1;
    await expect(patch(withCopy(0x20000, near))).rejects.toThrow('unsupported');
    await expect(patch(withCopy(0x20000 + 16))).rejects.toThrow('unsupported');
    const padded = withCopy(0x20000);
    padded[0x20000 + DTB.length + 5] = 1;
    await expect(patch(padded)).rejects.toThrow('unsupported');
  });

  it('refuses data after a copy of the DTB', async () => {
    const b = withCopy(0x20000);
    b[0x30000] = 1;
    await expect(patch(b)).rejects.toThrow('unsupported');
  });

  // What SONOFF 4.10.0 left on an NSPanel Pro (Gen 2): the last bytes of the older image's resource block (`second`),
  // whose start the shorter image overwrote, then its DTB. Here the tail starts on a zero run, as it did there.
  const SECOND = pattern(6000, 22).fill(0, 1000, 1100);
  const TAIL = SECOND.subarray(1000);
  const older = (tail: Uint8Array = TAIL, at = 0x20000) => {
    const b = image({ avb: false, second: SECOND });
    b.set(tail, at);
    b.set(DTB, at + Math.ceil(tail.length / 2048) * 2048);
    return b;
  };

  it('drops the end of a block left by an older image, then its DTB, and keeps both blocks', async () => {
    const out = (await patch(older())).image;
    expect(out.subarray(0x20000, 0x30000).every((x) => x === 0)).toBe(true);
    const back = readBootImage(out);
    expect(back.second).toEqual(SECOND);
    expect(back.dtb).toEqual(DTB);
  });

  it('refuses a near-copy of a block\'s end, or one shorter than a page', async () => {
    const near = TAIL.slice();
    near[3000] = near[3000]! ^ 1;
    await expect(patch(older(near))).rejects.toThrow('unsupported');
    await expect(patch(older(SECOND.subarray(SECOND.length - 1000)))).rejects.toThrow('unsupported');
  });

  it('refuses the end of a block after other data: only an older image\'s first leftover block can be cut', async () => {
    const b = image({ avb: false, second: SECOND });
    b.set(DTB, 0x20000);
    b.set(TAIL, 0x21000);
    await expect(patch(b)).rejects.toThrow('unsupported');
  });

  it('treats a footer that does not point at a vbmeta block as dropped data', async () => {
    const b = image();
    footer(b).setBigUint64(20, BigInt(b.length - 4096), false);
    await expect(patch(b)).rejects.toThrow('unsupported');
  });
});
