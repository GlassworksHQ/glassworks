// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// A read-only parser for the UEFI GUID Partition Table, written from the published UEFI spec layout
// (the "EFI PART" header at LBA 1, and a partition entry array it points at). Kiln uses it to turn
// the first sectors of eMMC that a RockUSB read returns into a list of named partitions and their
// LBA ranges, so later reads and writes address a partition by name instead of a magic number.

export const GPT_SIGNATURE = 'EFI PART';
export const DEFAULT_SECTOR_SIZE = 512;

export interface GptPartition {
  /** The partition name, decoded from its 36-char UTF-16LE field (trailing NULs trimmed). */
  name: string;
  /** First LBA, inclusive. */
  startLba: number;
  /** Last LBA, inclusive. */
  endLba: number;
  /** Number of sectors the partition spans. */
  sectors: number;
  /** Size in bytes (`sectors * sectorSize`). */
  bytes: number;
}

export interface GptHeader {
  partitionEntryLba: number;
  numberOfEntries: number;
  entrySize: number;
}

export interface Gpt {
  sectorSize: number;
  header: GptHeader;
  partitions: GptPartition[];
}

const ZERO_GUID = new Uint8Array(16);

/**
 * Parses a GPT from a buffer that starts at LBA 0 (the protective MBR). `data` must reach far enough
 * to cover the partition entry array; a RockUSB read of the first 32 KiB is plenty for a typical
 * table. Reading, not writing: nothing here changes the buffer.
 */
export function parseGpt(data: Uint8Array, sectorSize = DEFAULT_SECTOR_SIZE): Gpt {
  const headerOff = sectorSize; // LBA 1
  if (data.length < headerOff + 92) throw new Error('buffer too short for a GPT header');
  const sig = String.fromCharCode(...data.subarray(headerOff, headerOff + 8));
  if (sig !== GPT_SIGNATURE) throw new Error(`no GPT: signature at LBA 1 is ${JSON.stringify(sig)}, not "EFI PART"`);
  const v = new DataView(data.buffer, data.byteOffset, data.byteLength);

  // Header fields (offsets relative to the header): 12 headerSize (u32), 16 headerCRC32 (u32),
  // 72 partitionEntryLBA (u64), 80 count (u32), 84 entrySize (u32), 88 partitionEntryArrayCRC32 (u32).
  const headerSize = v.getUint32(headerOff + 12, true);
  if (headerSize < 92 || headerSize > sectorSize || headerOff + headerSize > data.length) {
    throw new Error(`GPT header size ${headerSize} is invalid`);
  }
  const expectedHeaderCrc = v.getUint32(headerOff + 16, true);
  const headerCopy = new Uint8Array(data.subarray(headerOff, headerOff + headerSize));
  headerCopy.fill(0, 16, 20);
  const actualHeaderCrc = crc32(headerCopy);
  if (actualHeaderCrc !== expectedHeaderCrc) {
    throw new Error(
      `GPT header CRC32 mismatch: got 0x${actualHeaderCrc.toString(16).padStart(8, '0')}, expected 0x${expectedHeaderCrc.toString(16).padStart(8, '0')}`,
    );
  }

  const partitionEntryLba = readU64(v, headerOff + 72);
  const numberOfEntries = v.getUint32(headerOff + 80, true);
  const entrySize = v.getUint32(headerOff + 84, true);
  if (entrySize < 128) throw new Error(`GPT entry size ${entrySize} is too small`);

  const arrayOff = partitionEntryLba * sectorSize;
  const end = arrayOff + numberOfEntries * entrySize;
  if (end > data.length) throw new Error(`GPT entry array runs past the buffer (needs ${end} bytes, have ${data.length})`);

  const expectedArrayCrc = v.getUint32(headerOff + 88, true);
  const actualArrayCrc = crc32(data.subarray(arrayOff, end));
  if (actualArrayCrc !== expectedArrayCrc) {
    throw new Error(
      `GPT partition entry array CRC32 mismatch: got 0x${actualArrayCrc.toString(16).padStart(8, '0')}, expected 0x${expectedArrayCrc.toString(16).padStart(8, '0')}`,
    );
  }

  const partitions: GptPartition[] = [];
  for (let i = 0; i < numberOfEntries; i++) {
    const off = arrayOff + i * entrySize;
    // Entry: 0 typeGUID (16), 16 uniqueGUID (16), 32 firstLBA (u64), 40 lastLBA (u64), 48 attrs (u64), 56 name (72, UTF-16LE).
    if (eq(data.subarray(off, off + 16), ZERO_GUID)) continue; // unused entry
    const startLba = readU64(v, off + 32);
    const endLba = readU64(v, off + 40);
    if (endLba < startLba) throw new Error(`GPT entry ${i} has endLba ${endLba} < startLba ${startLba}`);
    const nameBytes = data.subarray(off + 56, off + 56 + 72);
    const name = new TextDecoder('utf-16le').decode(nameBytes).split('\0')[0]!;
    const sectors = endLba - startLba + 1;
    partitions.push({ name, startLba, endLba, sectors, bytes: sectors * sectorSize });
  }
  return { sectorSize, header: { partitionEntryLba, numberOfEntries, entrySize }, partitions };
}

/** Finds a partition by exact name (case-sensitive), or undefined. */
export function findPartition(partitions: GptPartition[], name: string): GptPartition | undefined {
  return partitions.find((p) => p.name === name);
}

/** A u64 read as a JS number. GPT LBAs on any real device are well under 2^53, so this is exact. */
function readU64(v: DataView, off: number): number {
  const lo = v.getUint32(off, true);
  const hi = v.getUint32(off + 4, true);
  return hi * 0x1_0000_0000 + lo;
}

function eq(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

const CRC32_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    t[i] = c >>> 0;
  }
  return t;
})();

/** Standard IEEE 802.3 CRC-32 (the UEFI GPT checksum). */
export function crc32(bytes: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) c = CRC32_TABLE[(c ^ bytes[i]!) & 0xff]! ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
