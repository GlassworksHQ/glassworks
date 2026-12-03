#!/usr/bin/env python3
"""Split an Android dynamic-partition `super.img` into its logical partitions (read-only on the input).

Usage: python3 -I tools/shelly-xl/super-extract.py <super.img> <empty-output-dir>

Reads the LP geometry (magic 0x616c4467 at byte 4096) and the metadata header (magic 0x414C5030 at byte
12288), then writes one `<name>.img` per logical partition into the output directory by concatenating its
linear extents (512-byte sectors; zero extents become zeros). Touches only the output directory: the input
is opened read-only and nothing on a panel is involved. Read the result with any ext4 reader; treat every
extracted file as untrusted data. See frames/shelly-wall-display-xl/research/hardware-interfaces.md.
"""
import struct
import sys
from pathlib import Path

SECTOR = 512
GEOMETRY_AT = 4096
METADATA_AT = 12288
GEOMETRY_MAGIC = 0x616C4467
METADATA_MAGIC = 0x414C5030


def main(img, out_dir):
    out = Path(out_dir)
    if out.exists() and any(out.iterdir()):
        sys.exit(f'{out} is not empty; pass a new, empty directory')
    out.mkdir(parents=True, exist_ok=True)
    with open(img, 'rb') as f:
        f.seek(GEOMETRY_AT)
        geom = f.read(52)
        magic, struct_size = struct.unpack('<II', geom[:8])
        max_size, slots, logical_block = struct.unpack('<III', geom[40:52])
        assert magic == GEOMETRY_MAGIC, f'not an LP geometry block: {magic:#x}'
        f.seek(METADATA_AT)
        header = f.read(256)
        magic, _major, _minor, header_size = struct.unpack('<IHHI', header[:12])
        assert magic == METADATA_MAGIC, f'not an LP metadata header: {magic:#x}'
        tables_size = struct.unpack('<I', header[44:48])[0]
        # header: magic, major, minor, header_size, header_checksum[32], tables_size, tables_checksum[32],
        # then (offset, num_entries, entry_size) for partitions, extents, groups and block devices.
        base = 12 + 32 + 4 + 32
        tables = [struct.unpack('<III', header[base + 12 * i:base + 12 * i + 12]) for i in range(4)]
        f.seek(METADATA_AT + header_size)
        blob = f.read(tables_size)

        extents = []
        off, count, size = tables[1]
        for i in range(count):
            num_sectors, target_type, target_data, target_source = struct.unpack('<QIQI', blob[off + i * size:off + i * size + 24])
            extents.append((num_sectors, target_type, target_data, target_source))

        zero_chunk = bytes(1 << 20)
        off, count, size = tables[0]
        for i in range(count):
            entry = blob[off + i * size:off + (i + 1) * size]
            name = entry[:36].split(b'\0')[0].decode()
            _attrs, first, num, _group = struct.unpack('<IIII', entry[36:52])
            if not name or name in ('.', '..') or '/' in name or '\\' in name:
                continue
            if first + num > len(extents):
                sys.exit(f'invalid extent range for {name}: {first}..{first + num} exceeds {len(extents)} extents')
            part_extents = extents[first:first + num]
            for _ns, target_type, _td, target_source in part_extents:
                if target_type == 0 and target_source != 0:
                    sys.exit(f'unsupported backing block device index {target_source} in {name} (single-device super.img only)')
            with open(out / f'{name}.img', 'wb') as o:
                for num_sectors, target_type, target_data, _target_source in part_extents:
                    if target_type == 0:  # linear
                        f.seek(target_data * SECTOR)
                        left = num_sectors * SECTOR
                        while left > 0:
                            chunk = f.read(min(left, 1 << 24))
                            if not chunk:
                                sys.exit(f'unexpected EOF reading {name}')
                            o.write(chunk)
                            left -= len(chunk)
                    else:
                        left = num_sectors * SECTOR
                        while left > 0:
                            n = min(left, len(zero_chunk))
                            o.write(zero_chunk[:n])
                            left -= n
            print(f'{name}.img  {(out / f"{name}.img").stat().st_size} bytes')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
