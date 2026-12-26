// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { inspectLoaderImage, loaderSeal, parseLoaderImage, patchLoaderReadLimit, rkCrc32 } from '../src/index.ts';
import { buildLoaderImage } from './fakes.ts';

describe('rkCrc32', () => {
  // Vectors from an independent implementation that reproduces a stock image's stored CRC.
  it('matches known vectors', () => {
    expect(rkCrc32(new Uint8Array())).toBe(0);
    expect(rkCrc32(new TextEncoder().encode('123456789'))).toBe(0x889a9615);
    expect(rkCrc32(Uint8Array.from({ length: 256 }, (_, i) => i))).toBe(0x141e59fc);
  });
});

describe('legacy loader images', () => {
  it('uses the same payload for both checks when the caller reuses the buffer', async () => {
    const { copy } = await buildLoaderImage();
    const expected = await loaderSeal(copy);
    const pending = loaderSeal(copy);
    copy.fill(0);
    expect(await pending).toEqual(expected);
  });

  it('parses the header and verifies its seal', async () => {
    const { copy } = await buildLoaderImage();
    const info = parseLoaderImage(copy);
    expect(info).toMatchObject({ loadAddr: 0x200000, size: 120_000, hashLen: 32, signTag: 0 });
    await expect(inspectLoaderImage(copy)).resolves.toMatchObject({ hash: info.hash });
    expect((await loaderSeal(copy)).hash).toBe(info.hash);
  });

  // The seal computed here with node:crypto, not with loaderSeal: Rockchip's loaderimage hashes header bytes 8-15 after
  // the payload only when the version is nonzero.
  it.each([[0, 0], [1, 0], [0x10002, 0x5a5a5a5a]])('seals version %i the way Rockchip packs it', async (version, versionExtra) => {
    const { copy, guardOffset } = await buildLoaderImage({ version, versionExtra });
    const size = 120_000;
    const tail = new Uint8Array(12);
    const tv = new DataView(tail.buffer);
    tv.setUint32(0, 0x200000, true); tv.setUint32(4, size, true); tv.setUint32(8, 32, true);
    const h = createHash('sha256').update(copy.subarray(2048, 2048 + size));
    if (version !== 0) h.update(copy.subarray(8, 16));
    const want = h.update(tail).digest('hex');
    expect((await loaderSeal(copy)).hash).toBe(want);
    await expect(inspectLoaderImage(copy)).resolves.toMatchObject({ version, hash: want });
    const r = await patchLoaderReadLimit(copy);
    expect(r.readGuardOffset).toBe(guardOffset);
    // re-sealed the same way: the patched copy verifies, with its version kept
    await expect(inspectLoaderImage(r.patched)).resolves.toMatchObject({ version, hash: r.patchedSha256 });
  });

  it('rejects a bad magic, a payload too big, and a non-SHA-256 seal', async () => {
    const { copy } = await buildLoaderImage();
    const bad = copy.slice(); bad[0] = 0x58;
    expect(() => parseLoaderImage(bad)).toThrow(/not a legacy loader/);
    const big = copy.slice(); new DataView(big.buffer).setUint32(20, 0x300000, true);
    expect(() => parseLoaderImage(big)).toThrow(/doesn't fit/);
    const sha1 = copy.slice(); new DataView(sha1.buffer).setUint32(28, 20, true);
    expect(() => parseLoaderImage(sha1)).toThrow(/only SHA-256/);
  });

  it('refuses a corrupted payload and a signed image', async () => {
    const { copy } = await buildLoaderImage();
    const bad = copy.slice(); bad[2048 + 100] = bad[2048 + 100]! ^ 0xff;
    await expect(inspectLoaderImage(bad)).rejects.toThrow(/hash doesn't match/);
    const { copy: signed } = await buildLoaderImage({ signTag: 0x4e474953 });
    await expect(patchLoaderReadLimit(signed)).rejects.toThrow(/signed/);
  });

  it('patches the guard once and re-seals, changing only the guard word, the CRC and the hash', async () => {
    const { copy, guardOffset } = await buildLoaderImage();
    const r = await patchLoaderReadLimit(copy);
    expect(r.readGuardOffset).toBe(guardOffset);
    expect(new DataView(r.patched.buffer).getUint32(guardOffset, true)).toBe(0x1400000a);
    await expect(inspectLoaderImage(r.patched)).resolves.toMatchObject({ hash: r.patchedSha256 });
    expect(r.stockSha256).toBe(parseLoaderImage(copy).hash);
    const changed = [...r.patched.keys()].filter((i) => r.patched[i] !== copy[i]);
    expect(changed.every((i) => (i >= 24 && i < 28) || (i >= 32 && i < 64) || (i >= guardOffset && i < guardOffset + 4))).toBe(true);
    expect(copy[guardOffset + 3]).toBe(0x54); // the input is untouched
  });

  it('patches the bytes it inspected, even if the caller changes its buffer meanwhile', async () => {
    const { copy } = await buildLoaderImage();
    const want = await patchLoaderReadLimit(copy.slice());
    const pending = patchLoaderReadLimit(copy);
    copy.fill(0); // while inspection awaits its digest
    const r = await pending;
    expect(Buffer.from(r.patched).equals(Buffer.from(want.patched))).toBe(true);
  });

  it('refuses a payload without the guard, or with it twice', async () => {
    await expect(patchLoaderReadLimit((await buildLoaderImage({ guards: 0 })).copy)).rejects.toThrow(/found 0/);
    await expect(patchLoaderReadLimit((await buildLoaderImage({ guards: 2 })).copy)).rejects.toThrow(/found 2/);
  });

  it('with autoLoader, also nops the BOOT_LOADER b.ne, changing nothing else', async () => {
    const { copy, guardOffset, autoLoaderOffset } = await buildLoaderImage({ autoLoader: true });
    const r = await patchLoaderReadLimit(copy, { autoLoader: true });
    expect(r.readGuardOffset).toBe(guardOffset);
    expect(r.autoLoaderOffset).toBe(autoLoaderOffset);
    const pv = new DataView(r.patched.buffer);
    expect(pv.getUint32(guardOffset, true)).toBe(0x1400000a);
    expect(pv.getUint32(autoLoaderOffset!, true)).toBe(0xd503201f);
    await expect(inspectLoaderImage(r.patched)).resolves.toMatchObject({ hash: r.patchedSha256 });
    const inWord = (i: number, at: number) => i >= at && i < at + 4;
    const changed = [...r.patched.keys()].filter((i) => r.patched[i] !== copy[i]);
    expect(changed.every((i) => (i >= 24 && i < 28) || (i >= 32 && i < 64) || inWord(i, guardOffset) || inWord(i, autoLoaderOffset!))).toBe(true);
    expect(changed.some((i) => inWord(i, autoLoaderOffset!))).toBe(true);
    // without the option the compare is left alone
    const plain = await patchLoaderReadLimit(copy);
    expect(plain.autoLoaderOffset).toBeUndefined();
    expect(new DataView(plain.patched.buffer).getUint32(autoLoaderOffset!, true)).toBe(0x540001a1);
  });

  it('refuses autoLoader when the BOOT_LOADER compare is missing', async () => {
    await expect(patchLoaderReadLimit((await buildLoaderImage()).copy, { autoLoader: true })).rejects.toThrow(/BOOT_LOADER.*found 0/);
  });

  it('refuses an already-patched copy (no b.ls guard left)', async () => {
    const r = await patchLoaderReadLimit((await buildLoaderImage()).copy);
    await expect(patchLoaderReadLimit(r.patched)).rejects.toThrow(/found 0/);
  });
});
