// Tests for Android boot image header v1 support (e.g. NXP i.MX8MM Mirror 1.1: header_size 1648,
// 4-block id digest over kernel/ramdisk/second/recoveryDtbo, no dtb section, symlink /init).
import { createHash } from 'node:crypto';
import { gunzipSync } from 'node:zlib';
import { describe, expect, it } from 'vitest';
import {
  type MagiskBinaries,
  type OverlayFile,
  isMagiskPatched,
  patchBootImage,
} from '../src/index';
import { readBootImage } from '../src/bootimage';
import { readCpio } from '../src/ramdisk';
import {
  S_IFDIR,
  S_IFLNK,
  S_IFREG,
  bootImage,
  cpioNewc,
  elf,
  gzipStored,
  pattern,
} from './vectors/synth';

const enc = new TextEncoder();

function elf64(machine: number, body: Uint8Array): Uint8Array {
  const b = new Uint8Array(64 + body.length);
  b.set([0x7f, 0x45, 0x4c, 0x46, 2, 1, 1]);
  b[16] = 2;
  b[18] = machine & 0xff;
  b[19] = machine >> 8;
  b.set(body, 64);
  return b;
}

const MAGISK_ARM64: MagiskBinaries = {
  magiskinit: elf64(0xb7, pattern(6000, 101)),
  magisk: elf64(0xb7, pattern(20000, 102)),
  initLd: elf64(0xb7, pattern(3000, 103)),
};

const SYMLINK_INIT_RAMDISK = gzipStored(cpioNewc([
  { name: '.', mode: S_IFDIR | 0o755 },
  { name: 'init', mode: S_IFLNK | 0o777, data: '/system/bin/init' },
  { name: 'system', mode: S_IFDIR | 0o755 },
  { name: 'system/etc', mode: S_IFDIR | 0o755 },
  { name: 'system/etc/recovery.fstab', mode: S_IFREG | 0o644, data: '/dev/block/by-name/userdata /data ext4 defaults wait\n' },
]));

const OVERLAY: OverlayFile[] = [
  { path: 'overlay.d/glassworks.rc', mode: 0o644, data: enc.encode('on post-fs-data\n    exec u:r:magisk:s0 root root -- /system/bin/sh ${MAGISKTMP}/boot.sh\n') },
  { path: 'overlay.d/sbin/boot.sh', mode: 0o755, data: enc.encode('#!/system/bin/sh\necho ok\n') },
];

const KERNEL = pattern(24000, 201);

function expectedId(alg: 'sha1' | 'sha256', blocks: Uint8Array[]): Uint8Array {
  const h = createHash(alg);
  for (const blk of blocks) {
    h.update(blk);
    const sz = Buffer.alloc(4);
    sz.writeUInt32LE(blk.length, 0);
    h.update(sz);
  }
  const out = new Uint8Array(32);
  out.set(h.digest());
  return out;
}

describe('header v1 boot images', () => {
  it('patches header v1 with symlink /init, SHA-1 4-block id, AVB footer, and idempotent re-patch', async () => {
    const stock = bootImage({
      version: 1,
      pageSize: 2048,
      kernel: KERNEL,
      ramdisk: SYMLINK_INIT_RAMDISK,
      id: 'sha1',
      avb: true,
      size: 0x80000,
    });

    const parsedStock = readBootImage(stock);
    expect(parsedStock.version).toBe(1);
    expect(parsedStock.dtb.length).toBe(0);
    expect(await isMagiskPatched(stock)).toBe(false);

    const first = await patchBootImage({
      boot: stock,
      magisk: MAGISK_ARM64,
      overlay: OVERLAY,
      preinitDevice: 'metadata',
    });

    expect(first.wasMagisk).toBe(false);
    expect(first.image.length).toBe(stock.length);
    expect(first.magiskConfig).toContain('PREINITDEVICE=metadata\n');
    expect(await isMagiskPatched(first.image)).toBe(true);

    const v = new DataView(first.image.buffer, first.image.byteOffset, first.image.byteLength);
    expect(v.getUint32(40, true)).toBe(1); // header_version stays 1
    expect(v.getUint32(1644, true)).toBe(1648); // header_size stays 1648 (v1)
    expect(first.image.subarray(1648, 1660).every((b) => b === 0)).toBe(true); // no v2 dtb fields written

    const parsedPatched = readBootImage(first.image);
    expect(parsedPatched.version).toBe(1);
    expect(parsedPatched.avb).toBeDefined();

    // Verify 4-block SHA-1 id (kernel, ramdisk, second, recoveryDtbo) — NOT 5-block v2 id
    const wantId = expectedId('sha1', [
      parsedPatched.kernel,
      parsedPatched.ramdisk,
      parsedPatched.second,
      parsedPatched.recoveryDtbo,
    ]);
    expect(first.image.subarray(576, 608)).toEqual(wantId);

    // Verify ramdisk entries: magiskinit replaced /init, symlink backed up under .backup/init
    const cpio = readCpio(new Uint8Array(gunzipSync(parsedPatched.ramdisk)));
    expect(cpio.get('init')?.data).toEqual(MAGISK_ARM64.magiskinit);
    expect(cpio.get('.backup/init')?.mode).toBe(S_IFLNK | 0o777);
    expect(new TextDecoder().decode(cpio.get('.backup/init')?.data)).toBe('/system/bin/init');
    expect(cpio.has('overlay.d/glassworks.rc')).toBe(true);
    expect(cpio.has('overlay.d/sbin/boot.sh')).toBe(true);

    // Re-patching restores stock symlink /init first and yields byte-identical output
    const second = await patchBootImage({
      boot: first.image,
      magisk: MAGISK_ARM64,
      overlay: OVERLAY,
      preinitDevice: 'cache',
    });
    expect(second.wasMagisk).toBe(true);
    expect(second.image).toEqual(first.image);
  });

  it('updates recovery_dtbo_offset and computes 4-block SHA-256 id on header v1', async () => {
    const second = pattern(3000, 202);
    const recoveryDtbo = pattern(1500, 203);
    const stock = bootImage({
      version: 1,
      pageSize: 4096,
      kernel: KERNEL,
      ramdisk: SYMLINK_INIT_RAMDISK,
      second,
      recoveryDtbo,
      id: 'sha256',
      avb: false,
      size: 0x80000,
    });

    const patched = await patchBootImage({
      boot: stock,
      magisk: MAGISK_ARM64,
      overlay: [],
      preinitDevice: 'metadata',
    });

    const parsed = readBootImage(patched.image);
    expect(parsed.version).toBe(1);
    expect(parsed.second).toEqual(second);
    expect(parsed.recoveryDtbo).toEqual(recoveryDtbo);

    const v = new DataView(patched.image.buffer, patched.image.byteOffset, patched.image.byteLength);
    const align = (n: number, a: number) => Math.ceil(n / a) * a;
    const expectedRdtboOff = 4096 + align(KERNEL.length, 4096) + align(parsed.ramdisk.length, 4096) + align(second.length, 4096);
    expect(v.getUint32(1632, true)).toBe(recoveryDtbo.length);
    expect(Number(v.getBigUint64(1636, true))).toBe(expectedRdtboOff);
    expect(v.getUint32(1644, true)).toBe(1648);

    const wantId = expectedId('sha256', [parsed.kernel, parsed.ramdisk, parsed.second, parsed.recoveryDtbo]);
    expect(patched.image.subarray(576, 608)).toEqual(wantId);
  });

  it('still refuses header v1 with a regular-file ABI mismatch', async () => {
    const arm32Ramdisk = gzipStored(cpioNewc([
      { name: 'init', mode: S_IFREG | 0o750, data: elf(0x28, pattern(2000, 204)) },
    ]));
    const stock = bootImage({
      version: 1,
      pageSize: 2048,
      kernel: KERNEL,
      ramdisk: arm32Ramdisk,
      id: 'sha1',
      avb: false,
      size: 0x80000,
    });

    await expect(
      patchBootImage({ boot: stock, magisk: MAGISK_ARM64, overlay: [] }),
    ).rejects.toThrow('Magisk ABI mismatch');
  });
});
