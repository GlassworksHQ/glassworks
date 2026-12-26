// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Rockchip's legacy second-loader image (`uboot.img` from the `loaderimage` tool, used by boards that
// boot through Rockchip's miniloader rather than SPL + FIT): a 2048-byte header with the magic
// "LOADER  ", then the U-Boot payload. The miniloader checks two things in the header against the
// payload, and nothing else when the image is unsigned:
//
//   offset  0  magic "LOADER  " (8 bytes)
//   offset  8  version (LE u32)          offset 12  reserved
//   offset 16  load address (LE u32)     offset 20  payload size in bytes (LE u32)
//   offset 24  CRC-32 of the payload     offset 28  hash length (32 for SHA-256)
//   offset 32  hash (32 bytes)
//   offset 1024 signTag (LE u32, 0 when unsigned), 1028 signature length
//
// The hash is SHA-256 over the payload followed by the load address, the size and the hash length
// (LE u32 each). The CRC is Rockchip's CRC-32: polynomial 0x04C10DB7, MSB-first, initial value 0, no
// final XOR (not zlib's). Both reproduce a stock image's stored values exactly. Boards keep two or
// more copies in the `uboot` partition, and the miniloader moves on to the next copy when one's
// checks fail.
//
// The patch lifts the same 32 MiB RockUSB read cap as the FIT one (fit.ts, findReadGuards), optionally
// sends every boot back to Loader the same way (fit.ts, findAutoLoaderBranches), then re-seals the
// header. We refuse a signed image (signTag set), so we never touch verified boot.
import { AUTO_LOADER_PATCHED, READ_GUARD_PATCHED, findAutoLoaderBranches, findReadGuards } from './fit.ts';

export const LOADER_MAGIC = 'LOADER  ';
export const LOADER_HEADER_SIZE = 2048;
const SHA256_LEN = 32;

export interface LoaderImageInfo {
  version: number;
  loadAddr: number;
  /** Payload size in bytes. */
  size: number;
  crc32: number;
  hashLen: number;
  /** The stored hash, hex. */
  hash: string;
  /** 0 when unsigned. */
  signTag: number;
}

const toHex = (b: Uint8Array): string => [...b].map((x) => x.toString(16).padStart(2, '0')).join('');

/** Parses a legacy loader header. Throws on a bad magic, a payload that doesn't fit, or a non-SHA-256 seal. */
export function parseLoaderImage(copy: Uint8Array): LoaderImageInfo {
  if (copy.length < LOADER_HEADER_SIZE) throw new Error('buffer is shorter than a loader header');
  const magic = String.fromCharCode(...copy.subarray(0, 8));
  if (magic !== LOADER_MAGIC) throw new Error(`not a legacy loader image (magic ${JSON.stringify(magic)})`);
  const v = new DataView(copy.buffer, copy.byteOffset, copy.byteLength);
  const size = v.getUint32(20, true);
  const hashLen = v.getUint32(28, true);
  if (size === 0 || LOADER_HEADER_SIZE + size > copy.length) throw new Error(`loader payload size ${size} doesn't fit the buffer (${copy.length} bytes)`);
  if (hashLen !== SHA256_LEN) throw new Error(`loader hash length ${hashLen} is not supported (only SHA-256, 32)`);
  return {
    version: v.getUint32(8, true),
    loadAddr: v.getUint32(16, true),
    size,
    crc32: v.getUint32(24, true),
    hashLen,
    hash: toHex(copy.subarray(32, 32 + SHA256_LEN)),
    signTag: v.getUint32(1024, true),
  };
}

let crcTable: Uint32Array | undefined;
/** Rockchip's CRC-32: polynomial 0x04C10DB7, MSB-first, init 0, no final XOR. */
export function rkCrc32(data: Uint8Array): number {
  if (!crcTable) {
    crcTable = new Uint32Array(256);
    for (let i = 0; i < 256; i++) {
      let c = i << 24;
      for (let k = 0; k < 8; k++) c = c & 0x80000000 ? (c << 1) ^ 0x04c10db7 : c << 1;
      crcTable[i] = c >>> 0;
    }
  }
  let c = 0;
  for (const x of data) c = ((c << 8) ^ (crcTable[((c >>> 24) ^ x) & 0xff] ?? 0)) >>> 0; // the index is always 0-255
  return c;
}

/**
 * The hash and CRC a loader's header should carry for its payload. As Rockchip's loaderimage packs it: SHA-256 over the
 * payload, then (only for a nonzero version) header bytes 8-15, the version and the word after it, then the load
 * address, the payload size and the hash length.
 */
export async function loaderSeal(copy: Uint8Array): Promise<{ hash: string; crc32: number }> {
  const info = parseLoaderImage(copy);
  const payload = copy.subarray(LOADER_HEADER_SIZE, LOADER_HEADER_SIZE + info.size);
  const versioned = info.version !== 0 ? copy.subarray(8, 16) : new Uint8Array(0);
  const buf = new Uint8Array(payload.length + versioned.length + 12);
  buf.set(payload);
  buf.set(versioned, payload.length);
  const t = new DataView(buf.buffer, payload.length + versioned.length, 12);
  t.setUint32(0, info.loadAddr, true);
  t.setUint32(4, info.size, true);
  t.setUint32(8, info.hashLen, true);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', buf));
  return { hash: toHex(digest), crc32: rkCrc32(buf.subarray(0, info.size)) };
}

/** Parses a loader copy and checks its seal; refuses a signed image. */
export async function inspectLoaderImage(copy: Uint8Array): Promise<LoaderImageInfo> {
  const info = parseLoaderImage(copy);
  if (info.signTag !== 0) throw new Error(`loader image is signed (signTag 0x${info.signTag.toString(16)}); refusing to modify it`);
  const seal = await loaderSeal(copy);
  if (seal.hash !== info.hash) throw new Error("loader hash doesn't match its payload; copy is corrupt or already modified");
  if (seal.crc32 !== info.crc32) throw new Error("loader CRC-32 doesn't match its payload; copy is corrupt or already modified");
  return info;
}

export interface LoaderPatchResult {
  patched: Uint8Array;
  /** Byte offset (within the copy) of the read-guard branch word that was flipped. */
  readGuardOffset: number;
  /** Byte offset (within the copy) of the auto-Loader branch word, if `autoLoader` was set. */
  autoLoaderOffset?: number;
  /** The stock header hash (hex). */
  stockSha256: string;
  /** The patched header hash (hex). */
  patchedSha256: string;
}

/**
 * Lifts the 32 MiB RockUSB read cap in one legacy loader copy and re-seals its header. Verifies the
 * copy first ({@link inspectLoaderImage}), works on a fresh buffer, requires each pattern exactly once,
 * and checks that only the patched words, the CRC and the hash changed. The caller keeps another stock
 * copy untouched as the miniloader's fallback, and restores this one from it when done.
 *
 * With `autoLoader`, the BOOT_LOADER compare's `b.ne` becomes a `nop` too, so every reset (a power
 * cycle included) lands back in Loader until stock Copy A is restored, as the FIT patch does.
 */
export async function patchLoaderReadLimit(copy: Uint8Array, opts?: { autoLoader?: boolean }): Promise<LoaderPatchResult> {
  // Snapshot first: inspection awaits the digest, so the caller's buffer could change meanwhile. The snapshot is what's
  // inspected, patched (in a second fresh buffer, as Buffer.prototype.slice would share) and compared against.
  const original = new Uint8Array(copy);
  const info = await inspectLoaderImage(original);
  const patched = new Uint8Array(original);
  const pv = new DataView(patched.buffer, patched.byteOffset, patched.byteLength);
  const guards = findReadGuards(pv, LOADER_HEADER_SIZE, info.size >>> 2);
  const readGuardOffset = guards.length === 1 ? guards.at(0) : undefined;
  if (readGuardOffset === undefined) throw new Error(`expected exactly one 32 MiB read-guard pattern, found ${guards.length}`);
  pv.setUint32(readGuardOffset, READ_GUARD_PATCHED, true);
  const changed = [readGuardOffset];

  let autoLoaderOffset: number | undefined;
  if (opts?.autoLoader) {
    const found = findAutoLoaderBranches(pv, LOADER_HEADER_SIZE, info.size >>> 2);
    if (found.length !== 1) throw new Error(`expected exactly one BOOT_LOADER (0x5242c301) compare pattern, found ${found.length}`);
    autoLoaderOffset = found[0]!;
    pv.setUint32(autoLoaderOffset, AUTO_LOADER_PATCHED, true);
    changed.push(autoLoaderOffset);
  }

  const seal = await loaderSeal(patched);
  pv.setUint32(24, seal.crc32, true);
  for (let i = 0; i < SHA256_LEN; i++) patched[32 + i] = parseInt(seal.hash.slice(i * 2, i * 2 + 2), 16);

  const allowed = (off: number): boolean =>
    changed.some((c) => off >= c && off < c + 4) || (off >= 24 && off < 28) || (off >= 32 && off < 32 + SHA256_LEN);
  for (let i = 0; i < patched.length; i++) {
    if (patched[i] !== original[i] && !allowed(i)) throw new Error(`patch changed an unexpected byte at offset 0x${i.toString(16)}`);
  }
  return { patched, readGuardOffset, autoLoaderOffset, stockSha256: info.hash, patchedSha256: seal.hash };
}
