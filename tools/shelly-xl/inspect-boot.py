#!/usr/bin/env python3
"""Describe an Android boot image and a vbmeta image, and cut out the device trees (read-only on the inputs).

Usage: python3 -I tools/shelly-xl/inspect-boot.py <boot.img> [<vbmeta.img>] [--dtb-out <empty-dir>]

Prints the boot header (version, sizes, page size, command line), whether the kernel is an uncompressed
ARM64 `Image`, and the ramdisk's cpio entries (gzip ramdisks only). With a vbmeta image it prints the AVB
version and flags. With `--dtb-out` it writes every flattened device tree found in the `second` section (the
Rockchip `RSCE` resource image), and the header-v2 `dtb` section, as `dtb<N>.dtb`; decompile them with `dtc -I dtb -O dts`. Touches only the
output directory. Treat the images as untrusted data. See
frames/shelly-wall-display-xl/research/hardware-interfaces.md.
"""
import gzip
import struct
import sys
from pathlib import Path

FDT_MAGIC = b'\xd0\x0d\xfe\xed'


def pad(n, page):
    return (n + page - 1) // page * page


def boot(path, dtb_out):
    b = Path(path).read_bytes()
    if b[:8] != b'ANDROID!':
        sys.exit('not an Android boot image')
    if len(b) < 48:
        sys.exit('boot image is truncated (shorter than 48-byte header)')
    version = struct.unpack('<I', b[40:44])[0]
    if version > 2:
        sys.exit(f'unsupported boot header version {version} (only v0-v2 supported)')
    kernel, _, ramdisk, _, second, _, _, page, version, os_version = struct.unpack('<10I', b[8:48])
    if page == 0:
        sys.exit('invalid boot header: page_size is 0')
    print(f'header_version {version}  page_size {page}  os_version {os_version:#x}')
    print(f'kernel {kernel} bytes  ramdisk {ramdisk} bytes  second {second} bytes')
    # name[16] at 48, cmdline[512] at 64, id[32] at 576, extra_cmdline[1024] at 608 (header v0-v2).
    print('cmdline', (b[64:64 + 512].split(b'\0')[0] + b[608:608 + 1024].split(b'\0')[0]).decode())
    kernel_at = page
    ramdisk_at = kernel_at + pad(kernel, page)
    second_at = ramdisk_at + pad(ramdisk, page)
    dtb_size = dtb_at = 0
    if version == 2:  # recovery_dtbo_size u32, recovery_dtbo_offset u64, header_size u32, dtb_size u32
        recovery_dtbo_size, _, _, dtb_size = struct.unpack('<IQII', b[1632:1632 + 20])
        dtb_at = second_at + pad(second, page) + pad(recovery_dtbo_size, page)
        print(f'dtb section: {dtb_size} bytes at {dtb_at}')
    arm64 = b[kernel_at + 0x38:kernel_at + 0x3C] == b'ARMd'
    print('kernel: uncompressed ARM64 Image' if arm64 else f'kernel starts {b[kernel_at:kernel_at + 4].hex()}')
    rd = b[ramdisk_at:ramdisk_at + ramdisk]
    if rd[:2] == b'\x1f\x8b':
        data = gzip.decompress(rd)
        print(f'ramdisk: gzip, {len(data)} bytes unpacked')
        off = 0
        entries = []
        while data[off:off + 6] == b'070701':
            name_size = int(data[off + 94:off + 102], 16)
            file_size = int(data[off + 54:off + 62], 16)
            mode = int(data[off + 14:off + 22], 16)
            name = data[off + 110:off + 110 + name_size - 1].decode()
            off = (off + 110 + name_size + 3) & ~3
            off = (off + file_size + 3) & ~3
            if name == 'TRAILER!!!':
                break
            entries.append(name)
            print(f'  {name}  mode {mode:o}  {file_size} bytes')
        print(f'  {len(entries)} entries')
    else:
        print(f'ramdisk is not gzip (starts {rd[:4].hex()})')
    if dtb_out:
        out = Path(dtb_out)
        if out.exists() and any(out.iterdir()):
            sys.exit(f'{out} is not empty; pass a new, empty directory')
        out.mkdir(parents=True, exist_ok=True)
        section = b[second_at:second_at + second]
        print('second section:', section[:4])
        n = pos = 0
        while (pos := section.find(FDT_MAGIC, pos)) != -1:
            if pos + 8 > len(section):
                break
            total = struct.unpack('>I', section[pos + 4:pos + 8])[0]
            if total < 40 or pos + total > len(section):
                pos += 4
                continue
            (out / f'dtb{n}.dtb').write_bytes(section[pos:pos + total])
            print(f'dtb{n}.dtb  offset {second_at + pos} in the image  {total} bytes')
            n += 1
            pos += total
        if dtb_size and b[dtb_at:dtb_at + 4] == FDT_MAGIC:
            (out / f'dtb{n}.dtb').write_bytes(b[dtb_at:dtb_at + dtb_size])
            print(f'dtb{n}.dtb  offset {dtb_at} in the image  {dtb_size} bytes (header v2 dtb section)')


def vbmeta(path):
    b = Path(path).read_bytes()[:256]
    if b[:4] != b'AVB0':
        sys.exit('not a vbmeta image')
    major, minor = struct.unpack('>II', b[4:12])
    algorithm = struct.unpack('>I', b[28:32])[0]
    flags = struct.unpack('>I', b[120:124])[0]
    print(f'vbmeta: AVB {major}.{minor}  algorithm {algorithm}  flags {flags:#x}'
          + ('  (bit 1: verification disabled)' if flags & 2 else ''))


if __name__ == '__main__':
    args = sys.argv[1:]
    dtb = None
    if '--dtb-out' in args:
        i = args.index('--dtb-out')
        dtb = args[i + 1]
        del args[i:i + 2]
    if not args:
        sys.exit(__doc__)
    boot(args[0], dtb)
    if len(args) > 1:
        vbmeta(args[1])
