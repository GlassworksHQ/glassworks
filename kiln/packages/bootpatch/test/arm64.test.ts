// SPDX-License-Identifier: MIT
// Copyright (c) 2026 aguilaair
//
// arm64-v8a: a 64-bit frame's boot image takes Magisk's binaries from lib/arm64-v8a/ (the `abi` option), and the
// patch refuses binaries whose ELF machine differs from the ramdisk's /init (bootpatch-spec.md, "The patch", step 4).
// armeabi-v7a stays the default, so the S1's vectors and goldens don't move.
//
// Synthetic inputs only (test/vectors/synth.ts, and a stored zip built here). The test of `patchBoot` with the real
// Magisk v31.1 APK runs when the S1 goldens are on the machine (S1_WEB_GOLDEN, as in bootpatch.test.ts).

import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { gunzipSync } from 'node:zlib';
import { beforeAll, describe, expect, it } from 'vitest';
import { PAYLOAD_ABI, crc32, extractMagiskBusybox, extractMagiskPayload } from '../src/apk';
import type { Compressor } from '../src/compress';
import { type MagiskBinaries, type OverlayFile, isMagiskPatched, loadCompressor, magiskBusybox, patchBoot, patchBootImage } from '../src/index';
import { S_IFDIR, S_IFREG, a32Words, bootImage, cpioNewc, elf, gzipStored, pattern } from './vectors/synth';

const EM_ARM = 0x28, EM_AARCH64 = 0xb7;
const enc = new TextEncoder();

// ---------------------------------------------------------------------------------------------
// A stored (method 0) zip, from the zip format's local headers, central directory and end record.

function zipStored(files: Record<string, Uint8Array>): Uint8Array {
  const parts: Uint8Array[] = [], central: Uint8Array[] = [];
  let off = 0;
  for (const [name, data] of Object.entries(files)) {
    const n = enc.encode(name), crc = crc32(data);
    const local = new Uint8Array(30 + n.length);
    const lv = new DataView(local.buffer);
    lv.setUint32(0, 0x04034b50, true); lv.setUint16(4, 20, true);
    lv.setUint32(14, crc, true); lv.setUint32(18, data.length, true); lv.setUint32(22, data.length, true);
    lv.setUint16(26, n.length, true); local.set(n, 30);
    const cd = new Uint8Array(46 + n.length);
    const cv = new DataView(cd.buffer);
    cv.setUint32(0, 0x02014b50, true); cv.setUint16(4, 20, true); cv.setUint16(6, 20, true);
    cv.setUint32(16, crc, true); cv.setUint32(20, data.length, true); cv.setUint32(24, data.length, true);
    cv.setUint16(28, n.length, true); cv.setUint32(42, off, true); cd.set(n, 46);
    parts.push(local, data); central.push(cd);
    off += local.length + data.length;
  }
  const cdLen = central.reduce((a, b) => a + b.length, 0);
  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true); ev.setUint16(8, central.length, true); ev.setUint16(10, central.length, true);
  ev.setUint32(12, cdLen, true); ev.setUint32(16, off, true);
  return new Uint8Array(Buffer.concat([...parts, ...central, eocd]));
}

const libs = (abi: string, machine: number, seed: number) => ({
  [`lib/${abi}/libmagiskinit.so`]: elf(machine, pattern(700, seed)),
  [`lib/${abi}/libmagisk.so`]: elf(machine, pattern(900, seed + 1)),
  [`lib/${abi}/libinit-ld.so`]: elf(machine, pattern(300, seed + 2)),
  [`lib/${abi}/libbusybox.so`]: elf(machine, pattern(500, seed + 3)),
});
/** Scripts that are not Magisk v31.1's: extractMagiskPayload reads every entry, then refuses them by hash. */
const FAKE_SCRIPTS = { 'assets/boot_patch.sh': enc.encode('#!/bin/sh\n'), 'assets/util_functions.sh': enc.encode('#!/bin/sh\n') };
const machineOf = (d: Uint8Array) => d[18]! | (d[19]! << 8);

// ---------------------------------------------------------------------------------------------
// An AArch64 boot image: header v2, page 2048, a raw ARM64 Image kernel, a gzip ramdisk whose /init is AArch64,
// and non-empty second and DTB blocks.

const arm64Kernel = () => { const k = pattern(12000, 80); k.set(enc.encode('ARM\x64'), 0x38); return k; };
const SECOND = pattern(4000, 81), DTB = pattern(2500, 82);
const STOCK_INIT = elf(EM_AARCH64, pattern(5000, 83));
const stockArm64 = (init: Uint8Array = STOCK_INIT) => bootImage({
  version: 2, pageSize: 2048, kernel: arm64Kernel(), second: SECOND, dtb: DTB, id: 'sha1', avb: true, size: 0x60000,
  ramdisk: gzipStored(cpioNewc([
    { name: 'init', mode: S_IFREG | 0o750, data: init },
    { name: 'system', mode: S_IFDIR | 0o755 },
    { name: 'init.rc', mode: S_IFREG | 0o750, data: 'on init\n' },
  ])),
});
const ARM64: MagiskBinaries = { magiskinit: elf(EM_AARCH64, pattern(1500, 90)), magisk: elf(EM_AARCH64, pattern(6000, 91)), initLd: elf(EM_AARCH64, pattern(800, 92)) };
const ARM32: MagiskBinaries = { magiskinit: elf(EM_ARM, pattern(1500, 93)), magisk: elf(EM_ARM, pattern(6000, 94)), initLd: a32Words(200, 95) };
const OVERLAY: OverlayFile[] = [{ path: 'overlay.d/demo.rc', mode: 0o644, data: enc.encode('service demo /system/bin/true\n') }];

// Reading the output back from the formats (bootimg.h v2, cpio newc), not from the code under test.
interface Blocks { kernel: Uint8Array; ramdisk: Uint8Array; second: Uint8Array; rdtbo: Uint8Array; dtb: Uint8Array; id: Uint8Array }
function blocksOf(img: Uint8Array): Blocks {
  const v = new DataView(img.buffer, img.byteOffset, img.byteLength);
  const page = v.getUint32(36, true);
  const sizes = [v.getUint32(8, true), v.getUint32(16, true), v.getUint32(24, true), v.getUint32(1632, true), v.getUint32(1648, true)];
  let p = page;
  const out = sizes.map((n) => { const b = img.subarray(p, p + n); p += Math.ceil(n / page) * page; return b; });
  return { kernel: out[0]!, ramdisk: out[1]!, second: out[2]!, rdtbo: out[3]!, dtb: out[4]!, id: img.subarray(576, 608) };
}
function cpioFiles(d: Uint8Array): Map<string, Uint8Array> {
  const td = new TextDecoder(), out = new Map<string, Uint8Array>();
  let p = 0;
  const h = (i: number) => parseInt(td.decode(d.subarray(p + 6 + i * 8, p + 14 + i * 8)), 16);
  while (p + 110 <= d.length) {
    const nameSize = h(11), size = h(6);
    const name = td.decode(d.subarray(p + 110, p + 110 + nameSize - 1));
    const at = Math.ceil((p + 110 + nameSize) / 4) * 4;
    if (name === 'TRAILER!!!') break;
    out.set(name, d.subarray(at, at + size));
    p = Math.ceil((at + size) / 4) * 4;
  }
  return out;
}
const u32 = (n: number) => { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, n, true); return b; };
/** mkbootimg's id for v2: SHA-1 over each block and its size as a u32, then zeros to 32 bytes. */
function mkbootimgSha1Id(b: Blocks): Uint8Array {
  const h = createHash('sha1');
  for (const blk of [b.kernel, b.ramdisk, b.second, b.rdtbo, b.dtb]) { h.update(blk); h.update(u32(blk.length)); }
  const id = new Uint8Array(32);
  id.set(h.digest());
  return id;
}

let comp: Compressor;
beforeAll(async () => { comp = await loadCompressor(); });

// ---------------------------------------------------------------------------------------------
describe('Magisk APK: the abi option', () => {
  const apk = zipStored({ ...libs('armeabi-v7a', EM_ARM, 1), ...libs('arm64-v8a', EM_AARCH64, 11), ...FAKE_SCRIPTS });
  const armOnly = zipStored({ ...libs('armeabi-v7a', EM_ARM, 1), ...FAKE_SCRIPTS });

  it('defaults to armeabi-v7a', () => {
    expect(PAYLOAD_ABI).toBe('armeabi-v7a');
    expect(machineOf(extractMagiskBusybox(apk, comp))).toBe(EM_ARM);
  });

  it('reads busybox from lib/arm64-v8a/ when asked', async () => {
    const bb = extractMagiskBusybox(apk, comp, 'arm64-v8a');
    expect(Buffer.from(bb).equals(Buffer.from(libs('arm64-v8a', EM_AARCH64, 11)['lib/arm64-v8a/libbusybox.so']!))).toBe(true);
    expect(machineOf(await magiskBusybox(apk, 'arm64-v8a'))).toBe(EM_AARCH64);
    expect(machineOf(await magiskBusybox(apk))).toBe(EM_ARM);
  });

  it('names the ABI it looked for when the APK lacks it', async () => {
    expect(() => extractMagiskBusybox(armOnly, comp, 'arm64-v8a')).toThrow('lib/arm64-v8a/libbusybox.so');
    await expect(extractMagiskPayload(armOnly, comp, 'arm64-v8a')).rejects.toThrow('lib/arm64-v8a/libmagiskinit.so');
  });

  it('reads the payload from either ABI, then still checks the scripts are v31.1', async () => {
    // Every binary was found (no "has no" error): the refusal is the script hash, which comes after.
    await expect(extractMagiskPayload(apk, comp, 'arm64-v8a')).rejects.toThrow(/not Magisk v31\.1's/);
    await expect(extractMagiskPayload(apk, comp)).rejects.toThrow(/not Magisk v31\.1's/);
  });
});

describe('patching an AArch64 boot image with arm64-v8a binaries', () => {
  it('replaces /init, keeps second and DTB, and writes a valid SHA-1 id', async () => {
    const stock = stockArm64();
    const r = await patchBootImage({ boot: stock, magisk: ARM64, overlay: OVERLAY });
    expect(r.image.length).toBe(stock.length);
    expect(r.wasMagisk).toBe(false);
    expect(await isMagiskPatched(r.image)).toBe(true);

    const before = blocksOf(stock), after = blocksOf(r.image);
    expect(Buffer.from(after.kernel).equals(Buffer.from(before.kernel))).toBe(true);
    expect(Buffer.from(after.second).equals(Buffer.from(SECOND))).toBe(true);
    expect(Buffer.from(after.dtb).equals(Buffer.from(DTB))).toBe(true);
    expect(Buffer.from(after.id).equals(Buffer.from(mkbootimgSha1Id(after)))).toBe(true);

    const files = cpioFiles(new Uint8Array(gunzipSync(after.ramdisk)));
    expect(Buffer.from(files.get('init')!).equals(Buffer.from(ARM64.magiskinit))).toBe(true);
    expect(Buffer.from(comp.unxz(files.get('overlay.d/sbin/magisk.xz')!)!).equals(Buffer.from(ARM64.magisk))).toBe(true);
    expect(Buffer.from(comp.unxz(files.get('overlay.d/sbin/init-ld.xz')!)!).equals(Buffer.from(ARM64.initLd))).toBe(true);
    expect(Buffer.from(comp.unxz(files.get('.backup/init.xz')!)!).equals(Buffer.from(STOCK_INIT))).toBe(true);
    // BCJ detection picks the ARM64 filter for an AArch64 ELF (bootpatch-spec.md, "BCJ detection").
    expect(comp.bcjFilter(ARM64.magisk)).toBe(4);
    expect(files.get('overlay.d/demo.rc')).toBeDefined();
  });

  it('re-patching the result gives the same image', async () => {
    const once = (await patchBootImage({ boot: stockArm64(), magisk: ARM64, overlay: OVERLAY })).image;
    const twice = await patchBootImage({ boot: once, magisk: ARM64, overlay: OVERLAY });
    expect(twice.wasMagisk).toBe(true);
    expect(Buffer.from(twice.image).equals(Buffer.from(once))).toBe(true);
  });
});

describe('ABI mismatch refusal', () => {
  it('refuses armeabi-v7a binaries on an AArch64 /init', async () => {
    await expect(patchBootImage({ boot: stockArm64(), magisk: ARM32, overlay: [] }))
      .rejects.toThrow(/ABI mismatch.*64-bit AArch64 \(e_machine 0xb7\).*32-bit ARM \(e_machine 0x28\).*arm64-v8a/);
  });

  it('refuses arm64-v8a binaries on an ARM /init', async () => {
    await expect(patchBootImage({ boot: stockArm64(elf(EM_ARM, pattern(5000, 84))), magisk: ARM64, overlay: [] }))
      .rejects.toThrow(/ABI mismatch.*32-bit ARM \(e_machine 0x28\).*64-bit AArch64 \(e_machine 0xb7\).*armeabi-v7a/);
  });

  it('checks the restored stock /init on a re-patch, not the earlier magiskinit', async () => {
    const patched = (await patchBootImage({ boot: stockArm64(), magisk: ARM64, overlay: [] })).image;
    await expect(patchBootImage({ boot: patched, magisk: ARM32, overlay: [] })).rejects.toThrow('ABI mismatch');
  });

  it('reads e_machine in the byte order EI_DATA gives (big-endian ELF)', async () => {
    const be = elf(0, pattern(5000, 85)); be[5] = 2; be[18] = 0; be[19] = EM_AARCH64;
    await expect(patchBootImage({ boot: stockArm64(be), magisk: ARM32, overlay: [] })).rejects.toThrow('ABI mismatch');
  });

  it('has nothing to compare when /init is not ELF, so it patches', async () => {
    const r = await patchBootImage({ boot: stockArm64(pattern(5000, 86)), magisk: ARM32, overlay: [] });
    expect(r.wasMagisk).toBe(false);
  });
});

// ---------------------------------------------------------------------------------------------
// patchBoot with the real Magisk v31.1 APK (its scripts pass the hash check), on the synthetic AArch64 image.

const GOLDEN = process.env.S1_WEB_GOLDEN ?? join(homedir(), 'src/aqara-panel-backups/web-golden');
const APK = join(GOLDEN, 'fixtures/Magisk-v31.1.apk');

describe.skipIf(!existsSync(APK))('golden: patchBoot with the Magisk v31.1 APK', () => {
  const apk = () => new Uint8Array(readFileSync(APK));

  it('takes AArch64 binaries with abi arm64-v8a, ARM ones by default', async () => {
    const arm64 = await extractMagiskPayload(apk(), comp, 'arm64-v8a');
    const arm = await extractMagiskPayload(apk(), comp);
    expect(machineOf(arm64.magiskinit)).toBe(EM_AARCH64);
    expect(machineOf(arm.magiskinit)).toBe(EM_ARM);
    expect(machineOf(await magiskBusybox(apk(), 'arm64-v8a'))).toBe(EM_AARCH64);
  });

  it('patches the AArch64 image with abi arm64-v8a, idempotently, and refuses the default ABI', async () => {
    const once = await patchBoot({ boot: stockArm64(), magiskApk: apk(), overlay: OVERLAY, abi: 'arm64-v8a' });
    const again = await patchBoot({ boot: once.image, magiskApk: apk(), overlay: OVERLAY, abi: 'arm64-v8a' });
    expect(again.wasMagisk).toBe(true);
    expect(Buffer.from(again.image).equals(Buffer.from(once.image))).toBe(true);
    await expect(patchBoot({ boot: stockArm64(), magiskApk: apk(), overlay: OVERLAY })).rejects.toThrow('ABI mismatch');
  });
});
