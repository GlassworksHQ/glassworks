#!/usr/bin/env python3
"""Where a Rockchip U-Boot reads Android's bootloader message (the BCB) in misc, from a backup. Read-only.

Touches no device: it reads two files from a Kiln backup (or rkdeveloptool dumps), a loader copy (`uboot_a.img`, one
2 MiB FIT copy) and `boot.img`, and prints the BCB offset that loader will use for that boot image.

Why: Rockchip's U-Boot puts the BCB at 16 KiB into misc for Android 9 and older, and at 0 (AOSP's place) for Android
10 and newer, choosing by the boot image header's os_version (research/hardware.md, "Factory reset through misc").
Kiln's Undo writes its factory-reset request at offset 0 (kiln/packages/kiln-core/src/wipe.ts), so a firmware whose
U-Boot or boot image says otherwise must not take it. Run this against a new firmware before trusting that.

Needs: `dumpimage` (u-boot-tools) and Python's `capstone`. Run with `python3 -I` from outside the dump's folder:

    python3 -I tools/shelly-xl/bcb-offset.py <backup>/uboot_a.img <backup>/boot.img
"""
import os
import struct
import subprocess
import sys
import tempfile

try:
    import capstone
except ImportError:
    sys.exit('needs capstone: python3 -m pip install capstone')

# The helper's shape in the stock XL U-Boot (2025-10-17 build, at 0xa28620 once linked at 0xa00000):
#   bl <os_version major>; cmp w0, #9; cset w0, ls; lsl w0, w0, #5; ...; ret
# i.e. 32 blocks (16 KiB) when the major is 9 or lower, else 0.
SHAPE = [('cmp', 'w0, #9'), ('cset', 'w0, ls'), ('lsl', 'w0, w0, #5')]


def uboot_image(fit_copy: str, out_dir: str) -> tuple[bytes, int]:
    out = os.path.join(out_dir, 'u-boot.bin')
    listing = subprocess.run(['dumpimage', '-l', fit_copy], capture_output=True, text=True, check=True).stdout
    subprocess.run(['dumpimage', '-T', 'flat_dt', '-p', '0', '-o', out, fit_copy], capture_output=True, check=True)
    load = next((int(l.split(':')[1], 16) for l in listing.splitlines() if 'Load Address' in l), None)
    if load is None:
        sys.exit('no load address for FIT image 0 (is this a loader copy?)')
    with open(out, 'rb') as f:
        return f.read(), load


def find_helper(code: bytes, base: int) -> list[int]:
    md = capstone.Cs(capstone.CS_ARCH_ARM64, capstone.CS_MODE_ARM)
    md.skipdata = True
    ins = list(md.disasm(code, base))
    hits = []
    for i in range(len(ins) - len(SHAPE) + 1):
        if all(ins[i + k].mnemonic == m and ins[i + k].op_str == o for k, (m, o) in enumerate(SHAPE)):
            hits.append(ins[i].address)
    return hits


def os_major(boot: str) -> tuple[int, str]:
    with open(boot, 'rb') as f:
        h = f.read(0x30)
    if h[:8] != b'ANDROID!':
        sys.exit(f'{boot}: not an Android boot image')
    header_version, os_version = struct.unpack_from('<II', h, 0x28)
    a, b, c = os_version >> 25, (os_version >> 18) & 0x7f, (os_version >> 11) & 0x7f
    year, month = ((os_version & 0x7ff) >> 4) + 2000, os_version & 0xf
    return a, f'header v{header_version}, Android {a}.{b}.{c}, patch level {year}-{month:02d}'


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    fit_copy, boot = sys.argv[1], sys.argv[2]
    with tempfile.TemporaryDirectory() as d:
        code, base = uboot_image(fit_copy, d)
    hits = find_helper(code, base)
    major, desc = os_major(boot)
    print(f'boot image: {desc}')
    if len(hits) != 1:
        print(f'U-Boot: found the offset helper {len(hits)} times, not once. Read the disassembly by hand; '
              'Kiln\'s offset-0 request is unconfirmed for this firmware.')
        sys.exit(1)
    offset = 0 if major > 9 else 16 * 1024
    print(f'U-Boot: offset helper at 0x{hits[0]:x} (16 KiB for Android 9 and older, else 0)')
    print(f'=> this loader reads the BCB at misc + {offset} with this boot image'
          + (' (where Kiln writes it)' if offset == 0 else ' (NOT where Kiln writes it)'))


if __name__ == '__main__':
    main()
