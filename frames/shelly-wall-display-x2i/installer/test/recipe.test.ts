import { describe, expect, it } from 'vitest';
import { checkSplashBmp, readBootRsce, rsceHashMismatches } from '@glassworks/bootpatch';
import { bootImage, pattern } from '@glassworks/bootpatch/synth';
import { RockUsbInstaller, RockUsbLoader } from '@glassworks/kiln-core';
import { SIM_LAYOUT } from '../src/layout';
import { X2I_RSCE_LOGOS, assertX2iBootRsce, isTemporaryLoader, replaceX2iRsceLogos, temporaryLoader, x2iRecipe } from '../src/recipe';
import { buildX2iSplashes } from '../src/splash';
import { fakeX2i, loaders } from './fakes';

const enc = new TextEncoder();

function rle8Bmp(w: number, h: number, seed = 1): Uint8Array {
  const palette = 256 * 4;
  const header = 14 + 40;
  const pixels = new Uint8Array([0, 1]); // RLE8 EOF
  const buf = new Uint8Array(header + palette + pixels.length);
  const v = new DataView(buf.buffer);
  buf[0] = 0x42; buf[1] = 0x4d;
  v.setUint32(2, buf.length, true);
  v.setUint32(10, header + palette, true);
  v.setUint32(14, 40, true);
  v.setInt32(18, w, true);
  v.setInt32(22, h, true);
  v.setUint16(26, 1, true);
  v.setUint16(28, 8, true);
  v.setUint32(30, 1, true); // BI_RLE8
  buf.fill(seed, header, header + palette);
  buf.set(pixels, header + palette);
  return buf;
}

function fakeRsce(files: { name: string; data: Uint8Array }[]): Uint8Array {
  const blk = 512;
  const headerBlocks = 1;
  const entryBlocks = 1;
  const tableBlocks = files.length * entryBlocks;
  let dataBlock = headerBlocks + tableBlocks;
  const offsets: number[] = [];
  for (const f of files) {
    offsets.push(dataBlock);
    dataBlock += Math.max(1, Math.ceil(f.data.length / blk));
  }
  const out = new Uint8Array(dataBlock * blk);
  const v = new DataView(out.buffer);
  out.set(enc.encode('RSCE'), 0);
  out[8] = headerBlocks;
  out[9] = headerBlocks;
  out[10] = entryBlocks;
  v.setUint32(12, files.length, true);
  files.forEach((f, idx) => {
    const off = offsets[idx] ?? 0;
    const at = (headerBlocks + idx * entryBlocks) * blk;
    out.set(enc.encode('ENTR'), at);
    out.set(enc.encode(f.name), at + 4);
    v.setUint32(at + 260, off, true);
    v.setUint32(at + 264, f.data.length, true);
    out.set(f.data, off * blk);
  });
  return out;
}

function rsceBoot(files: { name: string; data: Uint8Array }[]): Uint8Array {
  return bootImage({
    version: 2, pageSize: 2048, kernel: pattern(4096, 1), ramdisk: pattern(2048, 2),
    second: fakeRsce(files), dtb: pattern(1024, 3), id: 'sha1', size: 0x40000,
  });
}

describe('x2iRecipe', () => {
  it('lifts the 32 MiB read wall on Copy A only and verifies partition sizes', async () => {
    const x = await fakeX2i({ layout: SIM_LAYOUT });
    const recipe = x2iRecipe({ layout: SIM_LAYOUT });
    const loader = new RockUsbLoader(x.device);
    const chipMsg = await recipe.fel.checkChip(loader);
    expect(chipMsg).toContain('chip 3326');
    expect(chipMsg).toContain('Copy A stock, Copy B stock');

    await recipe.fel.boot(loader, [], () => {});
    expect(await isTemporaryLoader(x.copyA())).toBe(true);
    expect(await isTemporaryLoader(x.copyB())).toBe(false);
    expect(x.device.unlocked).toBe(true);

    const inst = await RockUsbInstaller.open(x.device, SIM_LAYOUT, temporaryLoader);
    expect(await recipe.checkLayout(inst)).toContain('Wall Display X2i');
  });

  it('recognizes temporary vs stock legacy loader copies', async () => {
    const { stock, temporary } = await loaders(SIM_LAYOUT.loader.copyBytes);
    expect(await isTemporaryLoader(stock)).toBe(false);
    expect(await isTemporaryLoader(temporary)).toBe(true);
  });

  it('replaces all four X2i orientation logos and refuses X1i/XL images with logo_kernel.bmp', async () => {
    const stockLogo = rle8Bmp(16, 16, 1);
    const ours = rle8Bmp(16, 32, 9);
    const x2iBoot = rsceBoot([
      { name: 'rk-kernel.dtb', data: pattern(256, 4) },
      { name: 'logo.bmp', data: stockLogo },
      { name: 'logo90.bmp', data: stockLogo },
      { name: 'logo180.bmp', data: stockLogo },
      { name: 'logo270.bmp', data: stockLogo },
    ]);
    expect(() => assertX2iBootRsce(x2iBoot)).not.toThrow();
    const out = await replaceX2iRsceLogos(x2iBoot, ours);
    const parsed = readBootRsce(out);
    const expected = buildX2iSplashes(ours);
    for (const name of X2I_RSCE_LOGOS) {
      expect(parsed.entries.find((e) => e.path === name)?.data).toEqual(expected[name]);
    }
    expect(checkSplashBmp(expected['logo.bmp'])).toMatchObject({ width: 16, height: 16, bpp: 8, compression: 1 });
    expect(checkSplashBmp(expected['logo90.bmp'])).toMatchObject({ width: 16, height: 32, bpp: 8, compression: 1 });
    expect(checkSplashBmp(expected['logo180.bmp'])).toMatchObject({ width: 16, height: 16, bpp: 8, compression: 1 });
    expect(checkSplashBmp(expected['logo270.bmp'])).toMatchObject({ width: 16, height: 32, bpp: 8, compression: 1 });
    expect(await rsceHashMismatches(parsed)).toEqual([]);

    const x1iBoot = rsceBoot([
      { name: 'rk-kernel.dtb', data: pattern(256, 4) },
      { name: 'logo.bmp', data: stockLogo },
      { name: 'logo_kernel.bmp', data: stockLogo },
    ]);
    expect(() => assertX2iBootRsce(x1iBoot)).toThrow(/logo_kernel\.bmp/);
    await expect(replaceX2iRsceLogos(x1iBoot, ours)).rejects.toThrow(/logo_kernel\.bmp/);
  });
});
