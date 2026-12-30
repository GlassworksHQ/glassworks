import { execFileSync } from 'node:child_process';
import { gunzipSync, gzipSync } from 'node:zlib';
import { describe, expect, it } from 'vitest';
import {
  S_IFDIR,
  S_IFLNK,
  S_IFMT,
  S_IFREG,
  buildMagiskOverlayRamdiskWith,
  loadCompressor,
  readCpio,
  type CpioEntry,
  type MagiskBinaries,
} from '@glassworks/bootpatch';
import { patchWith } from '../../../../kiln/packages/bootpatch/src/patch';
import { writeCpio, type Ramdisk } from '../../../../kiln/packages/bootpatch/src/ramdisk';
import {
  BOOT_A_LBA,
  DTBO_A_LBA,
  LOAD_ADDRS,
  RAMHELPER_ADB_SH,
  RAMHELPER_OPS_SH,
  RAMHELPER_PREP_SH,
  RAMHELPER_RC,
  RAMHELPER_STAGE_SH,
  mirror11RamHelperOverlayFiles,
  parseMmcPartStartLba,
  parseVbmetaInfo,
  planConcatenatedRamdiskBoot,
} from '../src/index';

const enc = new TextEncoder();
const dec = new TextDecoder();

function fakeArm64Elf(tag: string): Uint8Array {
  const b = new Uint8Array(64);
  b.set([0x7f, 0x45, 0x4c, 0x46, 2, 1], 0); // 64-bit LE ELF
  b[18] = 0xb7; // EM_AARCH64
  b.set(enc.encode(tag), 24);
  return b;
}

function makeSyntheticStockBootV1(stockRamdiskGz: Uint8Array, kernelBytes = 4096): Uint8Array {
  const page = 2048;
  const kPages = Math.ceil(kernelBytes / page);
  const rPages = Math.ceil(stockRamdiskGz.byteLength / page);
  const img = new Uint8Array(Math.max(65536, (1 + kPages + rPages) * page));
  img.set(enc.encode('ANDROID!'), 0);
  const dv = new DataView(img.buffer);
  dv.setUint32(8, kernelBytes, true);
  dv.setUint32(16, stockRamdiskGz.byteLength, true);
  dv.setUint32(36, page, true);
  dv.setUint32(40, 1, true); // header_version = 1
  dv.setUint32(1644, 1648, true); // header_size = 1648 (offset 1644 in boot_img_hdr_v1)
  img.set(stockRamdiskGz, (1 + kPages) * page);
  return img;
}

/**
 * Simulates Linux 5.4 `init/initramfs.c` `unpack_to_rootfs()` + `clean_path()` over a concatenated
 * `[archive1.gz][NUL padding][archive2.gz]` buffer:
 *   - Decompresses the first gzip member
 *   - Skips any 0x00 padding bytes between members
 *   - Decompresses the second gzip member
 *   - Unpacks each cpio into one rootfs map, replacing conflicting file types (`S_IFLNK` -> `S_IFREG`)
 */
function unpackConcatenatedLinuxInitramfs(buf: Uint8Array): Ramdisk {
  const rootfs: Ramdisk = new Map();
  let off = 0;

  while (off < buf.length) {
    // Skip NUL padding bytes (`if (!*buf) { buf++; len--; continue; }` in init/initramfs.c)
    while (off < buf.length && buf[off] === 0) off++;
    if (off >= buf.length) break;

    // Must start with gzip magic 1f 8b
    expect(buf[off]).toBe(0x1f);
    expect(buf[off + 1]).toBe(0x8b);

    // Find exact end of this gzip member by checking zlib's bytesWritten via gunzipSync on the slice
    // Node's zlib decodes one member when trailing bytes are NULs or another gzip member; to verify
    // each member strictly as Linux's `__gunzip` does (stopping at Z_STREAM_END), locate member end:
    let memberEnd = buf.length;
    for (let i = off + 18; i <= buf.length; i++) {
      try {
        gunzipSync(buf.subarray(off, i));
        memberEnd = i;
        break;
      } catch {
        // incomplete member
      }
    }
    const cpioBytes = new Uint8Array(gunzipSync(buf.subarray(off, memberEnd)));
    const entries = readCpio(cpioBytes);
    for (const [name, e] of entries) {
      const prev = rootfs.get(name);
      // Linux `clean_path`: if existing entry has different S_IFMT, unlink/rmdir it before replacing.
      if (prev && ((prev.mode ^ e.mode) & S_IFMT) !== 0) {
        rootfs.delete(name);
      }
      rootfs.set(name, e);
    }
    off = memberEnd;
  }
  return rootfs;
}

function makeSyntheticVbmeta(authSize = 64, auxSize = 128): Uint8Array {
  const total = 256 + authSize + auxSize;
  const buf = new Uint8Array(Math.max(4096, total));
  buf.set(enc.encode('AVB0'), 0);
  const view = new DataView(buf.buffer);
  view.setBigUint64(12, BigInt(authSize), false);
  view.setBigUint64(20, BigInt(auxSize), false);
  buf[256] = 0x42;
  return buf;
}

describe('Mirror 1.1 Option A concatenated initramfs equivalence', () => {
  it('merged [stock ramdisk.gz + NUL pad + overlay.cpio.gz] matches full Magisk patchWith() on every entry', async () => {
    const comp = await loadCompressor();
    // Synthetic stock Mirror 1.1 Android 10 2SI ramdisk (matching hardware.md + header-v1.test.ts)
    const stockMap: Ramdisk = new Map<string, CpioEntry>([
      ['init', { mode: S_IFLNK | 0o777, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: enc.encode('/system/bin/init') }],
      ['system', { mode: S_IFDIR | 0o755, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: new Uint8Array(0) }],
      ['system/bin', { mode: S_IFDIR | 0o755, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: new Uint8Array(0) }],
      ['system/bin/init', { mode: S_IFREG | 0o755, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: fakeArm64Elf('stock-init') }],
      ['system/etc', { mode: S_IFDIR | 0o755, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: new Uint8Array(0) }],
      ['system/etc/recovery.fstab', { mode: S_IFREG | 0o644, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: enc.encode('/dev/block/by-name/userdata /data ext4 defaults wait\n') }],
      ['prop.default', { mode: S_IFREG | 0o600, uid: 0, gid: 0, rdevMajor: 0, rdevMinor: 0, data: enc.encode('ro.product.device=mirror_v1_1\n') }],
    ]);
    const stockRamdiskGz = new Uint8Array(gzipSync(writeCpio(stockMap)));
    const stockBoot = makeSyntheticStockBootV1(stockRamdiskGz);

    const magisk: MagiskBinaries = {
      magiskinit: fakeArm64Elf('magiskinit-v31.1'),
      magisk: fakeArm64Elf('magisk-v31.1'),
      initLd: fakeArm64Elf('init-ld-v31.1'),
    };
    const overlay = mirror11RamHelperOverlayFiles();

    // 1. Full bootpatch result (what we previously verified live on Mirror 1.1)
    const fullRes = await patchWith({
      boot: stockBoot,
      headerVersion: 1,
      magisk,
      overlay,
      preinitDevice: 'metadata',
    }, comp);
    const fullBootHdr = new DataView(fullRes.image.buffer, fullRes.image.byteOffset);
    const fullPage = fullBootHdr.getUint32(36, true);
    const fullKernelPages = Math.ceil(fullBootHdr.getUint32(8, true) / fullPage);
    const fullRamSize = fullBootHdr.getUint32(16, true);
    const fullRamStart = (1 + fullKernelPages) * fullPage;
    const fullEntries = readCpio(new Uint8Array(gunzipSync(fullRes.image.subarray(fullRamStart, fullRamStart + fullRamSize))));

    // 2. Option A: standalone overlay archive concatenated after stock ramdisk with 4 KiB NUL padding
    const overlayArchiveGz = buildMagiskOverlayRamdiskWith({
      magisk,
      overlay,
      initSymlinkTarget: '/system/bin/init',
      preinitDevice: 'metadata',
    }, comp);
    const stockSpan = Math.ceil(stockRamdiskGz.byteLength / 4096) * 4096;
    const combined = new Uint8Array(stockSpan + overlayArchiveGz.byteLength);
    combined.set(stockRamdiskGz, 0);
    // [stockRamdiskGz.byteLength .. stockSpan) is NUL-padded (0x00), matching U-Boot `mw.b`
    combined.set(overlayArchiveGz, stockSpan);

    const mergedEntries = unpackConcatenatedLinuxInitramfs(combined);

    // Every entry name must match exactly between full patch and concatenated initramfs
    expect([...mergedEntries.keys()].sort()).toEqual([...fullEntries.keys()].sort());

    for (const [name, fullEntry] of fullEntries) {
      const mergedEntry = mergedEntries.get(name)!;
      expect(mergedEntry.mode, `mode mismatch on ${name}`).toBe(fullEntry.mode);
      if (name === '.backup/.magisk') {
        // Only difference: full patch records SHA1=<boot_a sha1> (used only by Magisk app OTA restore, unused by magiskinit)
        const fullWithoutSha = dec.decode(fullEntry.data).split('\n').filter((l) => !l.startsWith('SHA1=')).join('\n');
        expect(dec.decode(mergedEntry.data)).toBe(fullWithoutSha);
      } else {
        expect(Buffer.from(mergedEntry.data).equals(Buffer.from(fullEntry.data)), `bytes mismatch on ${name}`).toBe(true);
      }
    }

    // Explicitly check the critical symlink -> regular file replacement and backup
    expect(mergedEntries.get('init')?.mode).toBe(S_IFREG | 0o750);
    expect(Buffer.from(mergedEntries.get('init')!.data).equals(Buffer.from(magisk.magiskinit))).toBe(true);
    expect(mergedEntries.get('.backup/init')?.mode).toBe(S_IFLNK | 0o777);
    expect(dec.decode(mergedEntries.get('.backup/init')!.data)).toBe('/system/bin/init');
    // Stock files untouched (fstab/verity unchanged)
    expect(dec.decode(mergedEntries.get('system/etc/recovery.fstab')!.data)).toContain('/dev/block/by-name/userdata');
  });
});

describe('Mirror 1.1 concatenated U-Boot RAM layout planner', () => {
  it('computes exact non-overlapping RAM addresses for real Mirror OS 5.1.0 boot_a sizes', async () => {
    const vbmeta = await parseVbmetaInfo(makeSyntheticVbmeta());
    const plan = planConcatenatedRamdiskBoot({
      // Real verified Mirror OS 5.1.0 boot_a.img header values (hardware.md:81)
      bootHeader: { kernelSize: 31_797_760, ramdiskSize: 7_134_106, pageSize: 2048, headerVersion: 1 },
      vbmeta,
      overlayBytes: 620_000,
    });

    expect(plan.kernelLba).toBe(BOOT_A_LBA + 4); // 0x8004
    expect(plan.kernelSectors).toBe(0xf299);
    expect(plan.ramdiskLba).toBe(0x172a0);
    expect(plan.ramdiskSectors).toBe(0x366e);
    expect(plan.relocateOverlay).toBe(false);
    // 4 KiB-aligned span right before 0x44800000
    expect(plan.stockSpan).toBe(0x6ce000);
    expect(plan.stockAddr).toBe(0x44132000);
    expect(plan.stockAddr % 4096).toBe(0);
    expect(plan.stockAddr + plan.stockSpan).toBe(LOAD_ADDRS.ramdisk);
    expect(plan.padBytes).toBe(0x6ce000 - 7_134_106); // 1126 bytes
    // Verify zero overlap: kernel < dtbo < stockAddr < overlay
    expect(LOAD_ADDRS.kernel + plan.kernelSectors * 512).toBeLessThanOrEqual(LOAD_ADDRS.dtbo);
    expect(plan.stockAddr).toBeGreaterThanOrEqual(0x43100000);
    expect(plan.stockAddr + plan.ramdiskSectors * 512).toBeLessThanOrEqual(LOAD_ADDRS.ramdisk);

    expect(plan.commands).toContain(`mmc read 0x40480000 0x8004 0xf299`);
    expect(plan.commands).toContain(`mmc read 0x44132000 0x172a0 0x366e`);
    expect(plan.commands).toContain(`mw.b 0x${(0x44132000 + 7_134_106).toString(16)} 0 0x${plan.padBytes.toString(16)}`);
    expect(plan.commands.at(-1)).toBe(
      `booti 0x40480000 0x44132000:0x${(0x6ce000 + 620_000).toString(16)} 0x43000040`,
    );
  });

  it('omits mw.b when stock ramdisk is already 4 KiB-aligned', async () => {
    const vbmeta = await parseVbmetaInfo(makeSyntheticVbmeta());
    const plan = planConcatenatedRamdiskBoot({
      bootHeader: { kernelSize: 8192, ramdiskSize: 4096 * 10, pageSize: 2048, headerVersion: 1 },
      vbmeta,
      overlayBytes: 12_345,
    });
    expect(plan.padBytes).toBe(0);
    expect(plan.commands.some((c) => c.startsWith('mw.b '))).toBe(false);
  });

  it('relocates combined initramfs above 0x46000000 via cp.b if stock ramdisk exceeds 22 MiB', async () => {
    const vbmeta = await parseVbmetaInfo(makeSyntheticVbmeta());
    const plan = planConcatenatedRamdiskBoot({
      bootHeader: { kernelSize: 30 * 1024 * 1024, ramdiskSize: 25 * 1024 * 1024 + 100, pageSize: 2048, headerVersion: 1 },
      vbmeta,
      overlayBytes: 700_000,
    });
    expect(plan.relocateOverlay).toBe(true);
    expect(plan.stockAddr).toBe(0x46000000);
    expect(plan.commands.some((c) => c.startsWith('cp.b 0x44800000 '))).toBe(true);
    expect(plan.commands.at(-1)).toMatch(/^booti 0x40480000 0x46000000:0x/);
  });

  it('refuses a kernel that would overlap dtbo_a at 0x43000000', async () => {
    const vbmeta = await parseVbmetaInfo(makeSyntheticVbmeta());
    expect(() => planConcatenatedRamdiskBoot({
      bootHeader: { kernelSize: 45 * 1024 * 1024, ramdiskSize: 4096, pageSize: 2048, headerVersion: 1 },
      vbmeta,
      overlayBytes: 4096,
    })).toThrow(/overlap dtbo_a/);
  });

  it('parses dynamic start LBAs from U-Boot mmc part output', () => {
    const sample = [
      'Partition Map for MMC device 2  --   Partition Type: EFI',
      '  1\t0x00004000\t0x00005fff\t"dtbo_a"',
      '  3\t0x00008000\t0x00027fff\t"boot_a"',
      ' 11\t0x019fd000\t0x019fd7ff\t"vbmeta_a"',
    ].join('\n');
    expect(parseMmcPartStartLba(sample, 'dtbo_a')).toBe(DTBO_A_LBA);
    expect(parseMmcPartStartLba(sample, 'boot_a')).toBe(BOOT_A_LBA);
    expect(parseMmcPartStartLba(sample, 'vbmeta_a')).toBe(0x19fd000);
    expect(parseMmcPartStartLba(sample, 'missing')).toBeNull();
  });
});

describe('Mirror 1.1 RAM helper scripts safety & syntax', () => {
  it('uses u:r:magisk:s0 (never u:r:su:s0), uses conv=fsync only in Undo\'s own steps, and passes sh -n', () => {
    const activeRc = RAMHELPER_RC.split(/\r?\n/).filter((l) => !/^\s*#/.test(l)).join('\n');
    expect(activeRc).not.toMatch(/\bu:r:su:s0\b/);
    expect(activeRc).toContain('u:r:magisk:s0');
    expect(activeRc).toContain('ro.adb.secure 0');
    expect(activeRc).toContain('gw_ram_stage');
    expect(activeRc).toContain('gw_ram_ops');

    for (const [name, script] of [
      ['ramhelper_prep.sh', RAMHELPER_PREP_SH],
      ['ramhelper_adb.sh', RAMHELPER_ADB_SH],
      ['ramhelper_stage.sh', RAMHELPER_STAGE_SH],
      ['ramhelper_ops.sh', RAMHELPER_OPS_SH],
    ] as const) {
      expect(script.startsWith('#!/system/bin/sh\n'), `${name} shebang`).toBe(true);
      // PR #5005 kept it out of the install's steps as something toybox's dd doesn't take. Android 10's does, by its source
      // (research/undo.md), but those steps have run on a real Mirror as they are. Undo's try it on a file in RAM first.
      const install = script.replace(/\n {6}# The three steps below are Undo's alone[\s\S]*?\n(?= {6}reboot\))/, '\n');
      expect(install, `${name}: the install's steps`).not.toMatch(/conv=\S*fsync/);
      // Verify POSIX shell syntax with /bin/sh -n
      execFileSync('/bin/sh', ['-n'], { input: script, stdio: ['pipe', 'pipe', 'pipe'] });
    }
    // tried before the first write to the eMMC, on a file in the helper's RAM
    const erase = RAMHELPER_OPS_SH.slice(RAMHELPER_OPS_SH.indexOf('erase-userdata)'));
    expect(erase.indexOf('of="$K/flush.probe"')).toBeGreaterThan(0);
    expect(erase.indexOf('of="$K/flush.probe"')).toBeLessThan(erase.indexOf('of="$dst"'));
  });

  it('ramhelper_prep.sh rewrites only /data to /dev/block/ram0 while preserving globs and other fstab entries', () => {
    const sampleFstab = [
      '# Android fstab file for mirror_v1_1',
      '/devices/platform/soc@0/32e40000.usb/*.usb* auto auto defaults voldmanaged=usb:auto',
      '/dev/block/by-name/metadata /metadata ext4 noatime,nosuid,nodev,discard wait,formattable,first_stage_mount',
      '/dev/block/by-name/userdata /data ext4 noatime,nosuid,nodev,barrier=1,noauto_da_alloc,errors=panic latemount,wait,formattable,quota,fileencryption=software,reservedsize=128M,checkpoint=block',
      '/dev/block/by-name/misc /misc emmc defaults defaults',
      '',
    ].join('\n');
    const runner = [
      'set -eu',
      'T=$(mktemp -d); trap \'rm -rf "$T"\' EXIT',
      'cat > "$T/fstab.freescale"',
      'SRC="$T/fstab.freescale"; DST="$T/out.fstab"; : > "$DST"',
      'set -f',
      ...RAMHELPER_PREP_SH.split('\n').slice(6, -3),
      'cat "$DST"',
    ].join('\n');
    const out = execFileSync('/bin/sh', ['-c', runner], { input: sampleFstab, encoding: 'utf8' });
    const lines = out.trimEnd().split('\n');
    expect(lines[0]).toBe('# Android fstab file for mirror_v1_1');
    expect(lines[1]).toBe('/devices/platform/soc@0/32e40000.usb/*.usb* auto auto defaults voldmanaged=usb:auto');
    expect(lines[2]).toBe('/dev/block/by-name/metadata /metadata ext4 noatime,nosuid,nodev,discard wait,formattable,first_stage_mount');
    expect(lines[3]).toBe('/dev/block/ram0 /data ext4 noatime,nosuid,nodev,barrier=1,noauto_da_alloc,errors=panic latemount,wait,formattable,fileencryption=software');
    expect(lines[4]).toBe('/dev/block/by-name/misc /misc emmc defaults defaults');
  });
});
