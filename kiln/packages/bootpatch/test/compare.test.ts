// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Proves that compareBootImages matches every frame's real patched boot image (header v0 and v2,
// with and without AVB, with and without Rockchip RSCE logo replacement) against its stock backup,
// rejects images from different firmware/kernels/DTBs/patch-levels, and treats unreadable/corrupt
// images as `unreadable` so rescue is never blocked.

import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import {
  bootKernelLine, compareBootImages, formatOsVersion, isWholeBootImage, patchBootImage, replaceBootRsceEntries, replaceBootRsceLogos,
  type MagiskBinaries,
} from '../src/index';
import { bootId, readBootImage, type IdKind } from '../src/bootimage';
import { S_IFREG, bootImage, cpioNewc, elf, gzipStored, pattern } from './vectors/synth';

const enc = new TextEncoder();
const B = 512;
const align = (x: number, a: number) => Math.ceil(x / a) * a;
const sha1 = (d: Uint8Array) => new Uint8Array(createHash('sha1').update(d).digest());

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

function rsce(files: { name: string; data: Uint8Array }[]): Uint8Array {
  let at = (1 + files.length) * B;
  const offs = files.map((f) => { const o = at; at = align(at + f.data.length, B); return o; });
  const out = new Uint8Array(at);
  const v = new DataView(out.buffer);
  out.set(enc.encode('RSCE'));
  out[8] = 1; out[9] = 1; out[10] = 1;
  v.setUint32(12, files.length, true);
  files.forEach((f, i) => {
    const e = (1 + i) * B;
    out.set(enc.encode('ENTR'), e);
    out.set(enc.encode(f.name), e + 4);
    const h = sha1(f.data);
    out.set(h, e + 224);
    v.setUint32(e + 256, h.length, true);
    const off = offs.at(i) ?? 0;
    v.setUint32(e + 260, off / B, true);
    v.setUint32(e + 264, f.data.length, true);
    out.set(f.data, off);
  });
  return out;
}

function osVersionWord(major: number, minor: number, sub: number, year: number, month: number): number {
  const ver = ((major & 0x7f) << 14) | ((minor & 0x7f) << 7) | (sub & 0x7f);
  const patch = (((year - 2000) & 0x7f) << 4) | (month & 0xf);
  return ((ver << 11) | patch) >>> 0;
}

const arm32Magisk: MagiskBinaries = {
  magiskinit: elf(0x28, pattern(256, 1)),
  magisk: elf(0x28, pattern(256, 2)),
  initLd: elf(0x28, pattern(256, 3)),
};
const arm64Magisk: MagiskBinaries = {
  magiskinit: elf(0xb7, pattern(256, 4)),
  magisk: elf(0xb7, pattern(256, 5)),
  initLd: elf(0xb7, pattern(256, 6)),
};
const overlay = [{ path: 'overlay.d/glassworks.rc', mode: 0o644, data: enc.encode('# test overlay\n') }];
const ramdiskFor = (machine: number) => gzipStored(cpioNewc([{ name: 'init', mode: S_IFREG | 0o750, data: elf(machine, pattern(128, 9)) }]));
const newLogo = rle8Bmp(48, 48, 2);
const stockLogo = rle8Bmp(72, 72, 0);
const dtb = (seed: number) => { const d = pattern(2400, seed); d.set([0xd0, 0x0d, 0xfe, 0xed]); return d; };

describe('compareBootImages patch invariance across all wizard frame boot formats', () => {
  it('Aqara S1 Plus (header v2, AVB footer, arm32 ramdisk patch): patched boot matches stock', async () => {
    const stock = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: true, id: 'sha1',
      kernel: pattern(8192, 10), ramdisk: ramdiskFor(0x28), dtb: dtb(11),
    });
    new DataView(stock.buffer).setUint32(44, osVersionWord(10, 0, 0, 2025, 12), true);
    const { image: patched } = await patchBootImage({ boot: stock, magisk: arm32Magisk, overlay });

    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });
    expect(await compareBootImages(stock, stock)).toEqual({ status: 'match', stockAlready: true });
  });

  it('Shelly XL / X1i / SONOFF Gen 2 (header v2, arm64, RSCE 2-logo splash + Magisk): patched boot matches stock', async () => {
    const second = rsce([
      { name: 'rk-kernel.dtb', data: dtb(21) },
      { name: 'logo.bmp', data: stockLogo },
      { name: 'logo_kernel.bmp', data: stockLogo },
    ]);
    const stock = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 20), ramdisk: ramdiskFor(0xb7), second, dtb: dtb(22),
    });
    new DataView(stock.buffer).setUint32(44, osVersionWord(11, 0, 0, 2025, 10), true);
    const splashed = await replaceBootRsceLogos(stock, newLogo);
    const { image: patched } = await patchBootImage({ boot: splashed, magisk: arm64Magisk, overlay });

    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });
  });

  it('Shelly X2i (header v2, arm64, RSCE 4-orientation logo splash + Magisk): patched boot matches stock', async () => {
    const second = rsce([
      { name: 'rk-kernel.dtb', data: dtb(31) },
      { name: 'logo.bmp', data: stockLogo },
      { name: 'logo90.bmp', data: stockLogo },
      { name: 'logo180.bmp', data: stockLogo },
      { name: 'logo270.bmp', data: stockLogo },
    ]);
    const stock = bootImage({
      version: 2, pageSize: 2048, size: 160 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 30), ramdisk: ramdiskFor(0xb7), second, dtb: dtb(32),
    });
    const splashed = await replaceBootRsceEntries(stock, {
      'logo.bmp': newLogo, 'logo90.bmp': newLogo, 'logo180.bmp': newLogo, 'logo270.bmp': newLogo,
    });
    const { image: patched } = await patchBootImage({ boot: splashed, magisk: arm64Magisk, overlay });

    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });
  });

  it('SONOFF NSPanel Pro 120 (header v0, arm64, RSCE logo.bmp + Magisk): patched boot matches stock', async () => {
    const second = rsce([
      { name: 'rk-kernel.dtb', data: dtb(41) },
      { name: 'battery_0.bmp', data: rle8Bmp(24, 12, 1) },
      { name: 'logo.bmp', data: stockLogo },
    ]);
    const stock = bootImage({
      version: 0, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 40), ramdisk: ramdiskFor(0xb7), second,
    });
    const splashed = await replaceBootRsceEntries(stock, { 'logo.bmp': newLogo });
    const { image: patched } = await patchBootImage({ boot: splashed, headerVersion: 0, magisk: arm64Magisk, overlay });

    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });
  });

  it('Dahua VTH5341G-W (header v0, arm64, RSCE 2-logo splash + Magisk): patched boot matches stock', async () => {
    const second = rsce([
      { name: 'px30-snj2.dtb', data: dtb(51) },
      { name: 'logo.bmp', data: stockLogo },
      { name: 'logo_kernel.bmp', data: stockLogo },
    ]);
    const stock = bootImage({
      version: 0, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 50), ramdisk: ramdiskFor(0xb7), second,
    });
    const splashed = await replaceBootRsceEntries(stock, { 'logo.bmp': newLogo, 'logo_kernel.bmp': newLogo });
    const { image: patched } = await patchBootImage({ boot: splashed, headerVersion: 0, magisk: arm64Magisk, overlay });

    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });
  });

  it('header v1 with a non-empty recovery DTBO that moves after ramdisk growth still matches', async () => {
    const dtbo = pattern(3200, 77);
    const stock = bootImage({
      version: 1, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 70), ramdisk: ramdiskFor(0x28), recoveryDtbo: dtbo,
    });
    new DataView(stock.buffer).setUint32(44, osVersionWord(9, 0, 0, 2024, 6), true);
    const { image: patched } = await patchBootImage({ boot: stock, magisk: arm32Magisk, overlay });
    // Confirm the ramdisk grew and shifted recoveryDtbo's offset in the patched image
    const stockRamdisk = new DataView(stock.buffer).getUint32(16, true);
    const patchedRamdisk = new DataView(patched.buffer).getUint32(16, true);
    expect(patchedRamdisk).not.toBe(stockRamdisk);
    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });

    // Changing a byte in recoveryDtbo is detected as a mismatch
    const diffDtbo = bootImage({
      version: 1, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 70), ramdisk: ramdiskFor(0x28), recoveryDtbo: pattern(3200, 78),
    });
    new DataView(diffDtbo.buffer).setUint32(44, osVersionWord(9, 0, 0, 2024, 6), true);
    expect(await compareBootImages(diffDtbo, stock)).toMatchObject({ status: 'mismatch', diffs: ['recovery-dtbo'] });
  });

  it('single-logo Gen 2 image (4.10.0) matches its own patched image but mismatches a 2-logo Gen 2 image', async () => {
    const oneLogo = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 85), ramdisk: ramdiskFor(0xb7),
      second: rsce([{ name: 'rk-kernel.dtb', data: dtb(86) }, { name: 'logo.bmp', data: stockLogo }]),
      dtb: dtb(87),
    });
    const twoLogos = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 85), ramdisk: ramdiskFor(0xb7),
      second: rsce([
        { name: 'rk-kernel.dtb', data: dtb(86) },
        { name: 'logo.bmp', data: stockLogo },
        { name: 'logo_kernel.bmp', data: stockLogo },
      ]),
      dtb: dtb(87),
    });
    const splashedOne = await replaceBootRsceLogos(oneLogo, newLogo, ['logo.bmp']);
    const { image: patchedOne } = await patchBootImage({ boot: splashedOne, magisk: arm64Magisk, overlay });
    expect(await compareBootImages(patchedOne, oneLogo)).toEqual({ status: 'match', stockAlready: false });
    // Different set of logo entry names (even with identical kernel/DTB/non-logo RSCE) -> mismatch!
    expect(await compareBootImages(patchedOne, twoLogos)).toMatchObject({ status: 'mismatch', diffs: ['resources'] });
  });
});

describe('compareBootImages detects firmware mismatches and handles unreadable boots safely', () => {
  const baseBoot = () => {
    const second = rsce([
      { name: 'rk-kernel.dtb', data: dtb(61) },
      { name: 'logo.bmp', data: stockLogo },
    ]);
    const img = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 60), ramdisk: ramdiskFor(0xb7), second, dtb: dtb(62),
    });
    new DataView(img.buffer).setUint32(44, osVersionWord(11, 0, 0, 2025, 10), true);
    return img;
  };

  const stampId = async (img: Uint8Array, kind: IdKind = 'SHA-1'): Promise<Uint8Array> => {
    const out = img.slice();
    const parsed = readBootImage(out);
    const blocks = parsed.version === 0
      ? [parsed.kernel, parsed.ramdisk, parsed.second]
      : parsed.version === 1
        ? [parsed.kernel, parsed.ramdisk, parsed.second, parsed.recoveryDtbo]
        : [parsed.kernel, parsed.ramdisk, parsed.second, parsed.recoveryDtbo, parsed.dtb];
    out.fill(0, 576, 576 + 32);
    out.set(await bootId(kind, blocks), 576);
    return out;
  };

  it('detects a different kernel and flags a half-written kernel (header id mismatch) as corrupt', async () => {
    const backup = await stampId(baseBoot(), 'SHA-1');
    const installed = backup.slice();
    installed[2048 + 100] = (installed.at(2048 + 100) ?? 0) ^ 0xff; // inside kernel block without updating header id
    const res = await compareBootImages(installed, backup);
    expect(res).toMatchObject({ status: 'mismatch', diffs: ['kernel'], corrupt: true });
    if (res.status === 'mismatch') expect(res.summary).toContain('kernel');

    // Half-written kernel: header intact, second half of kernel zeroed (e.g. interrupted Undo write)
    const halfWritten = backup.slice();
    halfWritten.fill(0, 2048 + 4096, 2048 + 8192);
    expect(await compareBootImages(halfWritten, backup)).toMatchObject({ status: 'mismatch', diffs: ['kernel'], corrupt: true });
  });

  it('detects a different os_version / security patch level and formats it clearly', async () => {
    const backup = baseBoot();
    const installed = backup.slice();
    new DataView(installed.buffer).setUint32(44, osVersionWord(11, 0, 0, 2026, 3), true);
    const res = await compareBootImages(installed, backup);
    expect(res).toMatchObject({ status: 'mismatch', diffs: ['os-version'] });
    expect(res.status === 'mismatch' ? res.corrupt : undefined).toBeUndefined();
    if (res.status === 'mismatch') {
      expect(res.summary).toContain('Android 11, 2026-03');
      expect(res.summary).toContain('Android 11, 2025-10');
    }
    expect(formatOsVersion(osVersionWord(11, 0, 0, 2026, 3))).toBe('Android 11, 2026-03');
    expect(formatOsVersion(0)).toBeUndefined();
  });

  it('detects a different non-logo RSCE entry (e.g. updated device tree) without marking a healthy image corrupt', async () => {
    const backup = baseBoot();
    const installed = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 60), ramdisk: ramdiskFor(0xb7),
      second: rsce([{ name: 'rk-kernel.dtb', data: dtb(99) }, { name: 'logo.bmp', data: stockLogo }]),
      dtb: dtb(62),
    });
    new DataView(installed.buffer).setUint32(44, osVersionWord(11, 0, 0, 2025, 10), true);
    const res = await compareBootImages(installed, backup);
    expect(res).toMatchObject({ status: 'mismatch', diffs: ['resources'] });
    expect(res.status === 'mismatch' ? res.corrupt : undefined).toBeUndefined();
  });

  it('detects a different v2 DTB block without marking a healthy image corrupt', async () => {
    const backup = baseBoot();
    const installed = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 60), ramdisk: ramdiskFor(0xb7),
      second: rsce([{ name: 'rk-kernel.dtb', data: dtb(61) }, { name: 'logo.bmp', data: stockLogo }]),
      dtb: dtb(98),
    });
    new DataView(installed.buffer).setUint32(44, osVersionWord(11, 0, 0, 2025, 10), true);
    const res = await compareBootImages(installed, backup);
    expect(res).toMatchObject({ status: 'mismatch', diffs: ['dtb'] });
    expect(res.status === 'mismatch' ? res.corrupt : undefined).toBeUndefined();
  });

  it('flags corrupt on broken SHA-256 header id, but not on zero id, healthy cmdline diff, or unknown OEM id schemes', async () => {
    // SHA-256 boot image: healthy mismatch has corrupt undefined; half-written kernel sets corrupt: true
    const sha256Backup = await stampId(bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha256',
      kernel: pattern(8192, 91), ramdisk: ramdiskFor(0xb7), dtb: dtb(92),
    }), 'SHA-256');
    const sha256Other = await stampId(bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha256',
      kernel: pattern(8192, 93), ramdisk: ramdiskFor(0xb7), dtb: dtb(92),
    }), 'SHA-256');
    const healthySha256 = await compareBootImages(sha256Other, sha256Backup);
    expect(healthySha256).toMatchObject({ status: 'mismatch', diffs: ['kernel'] });
    expect(healthySha256.status === 'mismatch' ? healthySha256.corrupt : undefined).toBeUndefined();

    const tornSha256 = sha256Backup.slice();
    tornSha256.fill(0xee, 2048 + 4096, 2048 + 8192);
    expect(await compareBootImages(tornSha256, sha256Backup)).toMatchObject({ status: 'mismatch', diffs: ['kernel'], corrupt: true });

    // Harmless extra word in cmdline (same valid header id): mismatch with diffs: ['cmdline'], NOT corrupt
    const backup = await stampId(baseBoot(), 'SHA-1');
    const cmdlineBackup = backup.slice();
    cmdlineBackup.set(enc.encode('kiln_test=1'), 64);
    const { image: patched } = await patchBootImage({ boot: backup, magisk: arm64Magisk, overlay });
    const cmdRes = await compareBootImages(patched, cmdlineBackup);
    expect(cmdRes).toMatchObject({ status: 'mismatch', diffs: ['cmdline'] });
    expect(cmdRes.status === 'mismatch' ? cmdRes.corrupt : undefined).toBeUndefined();

    // Zero id (synthetic or OEM without id digest): never falsely marked corrupt
    const zeroBackup = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 94), ramdisk: ramdiskFor(0xb7), dtb: dtb(95),
    });
    zeroBackup.fill(0, 576, 576 + 32);
    const zeroOther = bootImage({
      version: 2, pageSize: 2048, size: 128 << 10, avb: false, id: 'sha1',
      kernel: pattern(8192, 96), ramdisk: ramdiskFor(0xb7), dtb: dtb(95),
    });
    zeroOther.fill(0, 576, 576 + 32);
    const zeroRes = await compareBootImages(zeroOther, zeroBackup);
    expect(zeroRes).toMatchObject({ status: 'mismatch', diffs: ['kernel'] });
    expect(zeroRes.status === 'mismatch' ? zeroRes.corrupt : undefined).toBeUndefined();

    // Unfamiliar OEM id (constant or non-standard bytes in both backup and installed): NOT corrupt
    const oemBackup = zeroBackup.slice();
    oemBackup.fill(0xaa, 576, 596);
    const oemInstalled = zeroOther.slice();
    oemInstalled.fill(0xaa, 576, 596);
    const oemRes = await compareBootImages(oemInstalled, oemBackup);
    expect(oemRes).toMatchObject({ status: 'mismatch', diffs: ['kernel'] });
    expect(oemRes.status === 'mismatch' ? oemRes.corrupt : undefined).toBeUndefined();

    // isWholeBootImage: requires full standard header-version id (legacy 3-block SHA-1 on v2 does NOT count!)
    expect(await isWholeBootImage(backup)).toBe(true);
    expect(await isWholeBootImage(patched)).toBe(true);
    expect(await isWholeBootImage(sha256Backup)).toBe(true);
    expect(await isWholeBootImage(tornSha256)).toBe(false);
    expect(await isWholeBootImage(zeroBackup)).toBe(false);
    const legacy3Block = backup.slice();
    const parsedV2 = readBootImage(legacy3Block);
    legacy3Block.fill(0, 576, 576 + 32);
    legacy3Block.set(await bootId('SHA-1', [parsedV2.kernel, parsedV2.ramdisk, parsedV2.second]), 576);
    expect(await isWholeBootImage(legacy3Block)).toBe(false);
  });

  it('detects different cmdline and extra_cmdline as startup options and preserves both across patching', async () => {
    const stock = baseBoot();
    stock.set(enc.encode('console=ttyFIQ0 androidboot.hardware=rk30board'), 64);
    stock.set(enc.encode('buildvariant=userdebug androidboot.selinux=permissive'), 608);
    const { image: patched } = await patchBootImage({ boot: stock, magisk: arm64Magisk, overlay });
    expect(await compareBootImages(patched, stock)).toEqual({ status: 'match', stockAlready: false });

    const diffCmdline = patched.slice();
    diffCmdline.set(enc.encode('console=ttyS2 androidboot.hardware=rk30board  '), 64);
    const r1 = await compareBootImages(diffCmdline, stock);
    expect(r1).toMatchObject({ status: 'mismatch', diffs: ['cmdline'] });
    if (r1.status === 'mismatch') expect(r1.summary).toBe('different startup options');

    const diffExtra = patched.slice();
    diffExtra.set(enc.encode('buildvariant=user androidboot.selinux=enforcing      '), 608);
    const r2 = await compareBootImages(diffExtra, stock);
    expect(r2).toMatchObject({ status: 'mismatch', diffs: ['cmdline'] });
    if (r2.status === 'mismatch') expect(r2.summary).toBe('different startup options');
  });

  it('returns unreadable for zeroed, 0xCC-filled, truncated, or unknown v3 boot images, distinguishing installed vs backup', async () => {
    const backup = baseBoot();
    expect(await compareBootImages(new Uint8Array(64 << 10), backup)).toMatchObject({ status: 'unreadable', which: 'installed' });
    expect(await compareBootImages(new Uint8Array(64 << 10).fill(0xcc), backup)).toMatchObject({ status: 'unreadable', which: 'installed' });
    expect(await compareBootImages(backup.subarray(0, 512), backup)).toMatchObject({ status: 'unreadable', which: 'installed' });
    const v3 = backup.slice();
    new DataView(v3.buffer).setUint32(40, 3, true);
    expect(await compareBootImages(v3, backup)).toMatchObject({ status: 'unreadable', which: 'installed' });

    // Unparseable backup boot against a healthy installed boot must tag which='backup' so Kiln refuses the bad backup
    // instead of keeping a healthy panel in recovery.
    expect(await compareBootImages(backup, new Uint8Array(64 << 10))).toMatchObject({ status: 'unreadable', which: 'backup' });
    expect(await compareBootImages(backup, v3)).toMatchObject({ status: 'unreadable', which: 'backup' });
  });
});

describe('bootKernelLine', () => {
  const LINE = 'Linux version 4.19.232 (build@host) (clang version 11.0.1 (https://example.com)) #66 SMP PREEMPT Wed Oct 15 09:55:57 UTC 2025';
  const kernel = (...texts: string[]) => {
    const k = pattern(8192, 80);
    texts.forEach((text, i) => k.set(enc.encode(text), 1000 + i * 2000));
    return k;
  };
  const image = (k: Uint8Array) => bootImage({
    version: 2, pageSize: 2048, kernel: k, ramdisk: gzipStored(cpioNewc([{ name: 'init', mode: S_IFREG | 0o750, data: elf(0xb7, pattern(128, 9)) }])), dtb: pattern(512, 11),
  } as Parameters<typeof bootImage>[0]);

  it("reads what uname -r and uname -v say, the same from a stock image and the patched one made from it", async () => {
    const stock = image(kernel(`${LINE}\n\0`));
    expect(bootKernelLine(stock)).toEqual({ release: '4.19.232', build: '#66 SMP PREEMPT Wed Oct 15 09:55:57 UTC 2025' });
    const { image: patched } = await patchBootImage({ boot: stock, magisk: arm64Magisk, overlay });
    expect(bootKernelLine(patched)).toEqual(bootKernelLine(stock));
  });

  it('tells two builds of the same release apart', () => {
    const other = image(kernel(`${LINE.replace('#66', '#67').replace('Oct 15', 'Nov 11')}\n`));
    expect(bootKernelLine(other)?.build).toBe('#67 SMP PREEMPT Wed Nov 11 09:55:57 UTC 2025');
  });

  it("says nothing when it can't be sure: no line, one that never ends, two that differ, or no boot image", () => {
    expect(bootKernelLine(image(kernel()))).toBeUndefined();
    expect(bootKernelLine(image(kernel('Linux version ')))).toBeUndefined();
    expect(bootKernelLine(image(kernel(LINE + 'x'.repeat(1500))))).toBeUndefined();
    expect(bootKernelLine(image(kernel(`${LINE}\n`, `${LINE}\n`)))).toBeDefined();
    expect(bootKernelLine(image(kernel(`${LINE}\n`, `${LINE.replace('#66', '#67')}\n`)))).toBeUndefined();
    expect(bootKernelLine(new Uint8Array(4096))).toBeUndefined();
  });
});
