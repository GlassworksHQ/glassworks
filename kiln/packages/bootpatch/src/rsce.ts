// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
// Written clean-room from the layout seen in stock containers (described in a frame research note), no vendor source.
//
// Rockchip's resource container ("RSCE"), which Rockchip U-Boot reads its device tree and splash pictures from.
// It rides in the `second` block of an Android boot image (header v0 to v2), or in its own `resource` partition.
// Everything is counted in 512-byte blocks:
//
//   block 0           header: "RSCE", u16 version @4, u16 table version @6, u8 header blocks @8,
//                     u8 table's first block @9, u8 blocks per entry @10, u32 entry count @12 (little-endian)
//   table             one entry per `blocks per entry` blocks: "ENTR", name @4 (NUL-terminated, 220 bytes),
//                     digest @224 (32 bytes), u32 digest size @256 (20 = SHA-1, 32 = SHA-256, 0 = none),
//                     u32 first block of the file @260, u32 file size in bytes @264
//   files             each from its own block, zero-padded to the next block
//
// U-Boot checks an entry's digest before it uses the file (at least the device tree's), so a replaced file gets a
// new digest. Nothing else changes: the header and every table entry keep their bytes, and the other files keep
// theirs, at new blocks when a replacement before them changed size.

import { bootId, onlyZerosOrBlockCopies, type IdKind } from './bootimage';
import { BootImageRefused } from './diagnostics';

const BLOCK = 512;
const NAME_MAX = 220;
const MAX_ENTRIES = 1024;
const dec = new TextDecoder();

export interface RsceEntry {
  /** The file's name in the table, e.g. `logo.bmp`. */
  path: string;
  /** Where the file starts in the container, in bytes (its first block times 512). */
  offset: number;
  /** The file's size in bytes. */
  size: number;
  /** The file, a view into the container. */
  data: Uint8Array;
  /** The digest's size: 20 (SHA-1), 32 (SHA-256) or 0 (no digest). */
  hashSize: number;
  /** The digest as stored (`hashSize` bytes). */
  hash: Uint8Array;
}

export interface Rsce {
  version: number;
  tableVersion: number;
  headerBlocks: number;
  tableBlock: number;
  entryBlocks: number;
  entries: RsceEntry[];
}

const alignUp = (x: number, a: number) => Math.ceil(x / a) * a;
const eq = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);
const view = (d: Uint8Array) => new DataView(d.buffer, d.byteOffset, d.byteLength);

function hashKind(size: number): IdKind | undefined {
  if (size === 20) return 'SHA-1';
  if (size === 32) return 'SHA-256';
  return undefined;
}

async function digest(size: number, data: Uint8Array): Promise<Uint8Array> {
  const kind = hashKind(size);
  if (!kind) return new Uint8Array(0);
  return new Uint8Array(await crypto.subtle.digest(kind, data as Uint8Array<ArrayBuffer>));
}

/** True when `buf` starts with the RSCE magic. */
export const isRsce = (buf: Uint8Array) => buf.length >= 4 && dec.decode(buf.subarray(0, 4)) === 'RSCE';

/** Read an RSCE container. Throws on anything malformed: a bad magic or entry tag, or a file outside the container. */
export function parseRsce(buf: Uint8Array): Rsce {
  if (buf.length < BLOCK || !isRsce(buf)) throw new Error('This is not a Rockchip resource image (no RSCE header).');
  const v = view(buf);
  const version = v.getUint16(4, true), tableVersion = v.getUint16(6, true);
  const headerBlocks = buf[8]!, tableBlock = buf[9]!, entryBlocks = buf[10]!;
  const count = v.getUint32(12, true);
  if (headerBlocks < 1 || tableBlock < headerBlocks || entryBlocks < 1) {
    throw new Error(`Unsupported resource image header (header ${headerBlocks}, table at ${tableBlock}, entry ${entryBlocks} blocks).`);
  }
  if (count < 1 || count > MAX_ENTRIES) throw new Error(`Unsupported resource image: ${count} entries.`);
  const dataStart = (tableBlock + count * entryBlocks) * BLOCK;
  if (dataStart > buf.length) throw new Error('The resource image is truncated: its table runs past the end.');

  const entries: RsceEntry[] = [];
  const names = new Set<string>();
  for (let i = 0; i < count; i++) {
    const at = (tableBlock + i * entryBlocks) * BLOCK;
    if (dec.decode(buf.subarray(at, at + 4)) !== 'ENTR') throw new Error(`Resource entry ${i} has no ENTR tag.`);
    const hashSize = v.getUint32(at + 256, true);
    if (hashSize !== 0 && !hashKind(hashSize)) throw new Error(`Resource entry ${i} has an unknown digest size ${hashSize}.`);
    const field = buf.subarray(at + 4, at + 4 + (hashSize ? NAME_MAX : 252));
    const nul = field.indexOf(0);
    if (nul <= 0) throw new Error(`Resource entry ${i} has ${nul === 0 ? 'no' : 'an unterminated'} name.`);
    const path = dec.decode(field.subarray(0, nul));
    if (names.has(path)) throw new Error(`The resource image names ${path} twice.`);
    names.add(path);
    const offset = v.getUint32(at + 260, true) * BLOCK, size = v.getUint32(at + 264, true);
    if (offset < dataStart) throw new Error(`Resource ${path} starts inside the header or table.`);
    if (offset + size > buf.length) throw new Error(`Resource ${path} runs past the end of the image.`);
    entries.push({
      path, offset, size, data: buf.subarray(offset, offset + size), hashSize,
      hash: buf.slice(at + 224, at + 224 + hashSize),
    });
  }
  const byOffset = [...entries].sort((a, b) => a.offset - b.offset);
  for (let i = 1; i < byOffset.length; i++) {
    const p = byOffset[i - 1]!, e = byOffset[i]!;
    if (e.offset < p.offset + p.size) throw new Error(`Resources ${p.path} and ${e.path} overlap.`);
  }
  return { version, tableVersion, headerBlocks, tableBlock, entryBlocks, entries };
}

/** The names of the entries whose stored digest doesn't match their file (empty = all good). */
export async function rsceHashMismatches(r: Rsce): Promise<string[]> {
  const bad: string[] = [];
  for (const e of r.entries) if (e.hashSize && !eq(await digest(e.hashSize, e.data), e.hash)) bad.push(e.path);
  return bad;
}

/**
 * The container with the named files replaced, everything else kept: the header and table bytes, and every other
 * file byte for byte (moved to new blocks only when a replacement before it changed size). A replaced file gets its
 * digest recomputed, of the same kind. Throws if a name isn't in the table, if the input's digests are already
 * wrong, or if the result doesn't read back as built.
 */
export async function replaceRsceEntries(buf: Uint8Array, replacements: Record<string, Uint8Array>): Promise<Uint8Array> {
  const r = parseRsce(buf);
  const names = new Set(r.entries.map((e) => e.path));
  for (const [name, data] of Object.entries(replacements)) {
    if (!names.has(name)) {
      const message = `The resource image has no ${name} to replace (it has ${[...names].join(', ')}).`;
      if (name === 'logo.bmp' || name === 'logo_kernel.bmp')
        throw new BootImageRefused(message, { kind: name === 'logo.bmp' ? 'missingLogo' : 'missingKernelLogo' });
      throw new Error(message);
    }
    if (data.length === 0) throw new Error(`The new ${name} is empty.`);
  }
  const broken = await rsceHashMismatches(r);
  if (broken.length) throw new Error(`The resource image is damaged: the digest of ${broken.join(', ')} doesn't match.`);

  // Files keep their order in the container; each starts on a block after the table.
  const placed = [...r.entries].sort((a, b) => a.offset - b.offset).map((e) => ({ e, data: replacements[e.path] ?? e.data, offset: 0 }));
  let end = (r.tableBlock + r.entries.length * r.entryBlocks) * BLOCK;
  for (const p of placed) { p.offset = end; end = alignUp(end + p.data.length, BLOCK); }
  const where = new Map(placed.map((p) => [p.e.path, p]));

  const out = new Uint8Array(end);
  const ov = view(out);
  out.set(buf.subarray(0, r.tableBlock * BLOCK));
  for (let i = 0; i < r.entries.length; i++) {
    const at = (r.tableBlock + i * r.entryBlocks) * BLOCK;
    const e = r.entries[i]!, p = where.get(e.path)!;
    out.set(buf.subarray(at, at + r.entryBlocks * BLOCK), at);
    ov.setUint32(at + 260, p.offset / BLOCK, true);
    ov.setUint32(at + 264, p.data.length, true);
    if (e.path in replacements) {
      out.fill(0, at + 224, at + 256);
      out.set(await digest(e.hashSize, p.data), at + 224);
    }
  }
  for (const p of placed) out.set(p.data, p.offset);

  // Read it back before handing it out.
  const back = parseRsce(out);
  if (back.entries.length !== r.entries.length) throw new Error('verification failed: the rebuilt resource image lost an entry');
  back.entries.forEach((e, i) => {
    const want = replacements[e.path] ?? r.entries[i]!.data;
    if (e.path !== r.entries[i]!.path || !eq(e.data, want)) throw new Error(`verification failed: ${e.path} doesn't read back`);
  });
  const bad = await rsceHashMismatches(back);
  if (bad.length) throw new Error(`verification failed: the digest of ${bad.join(', ')} doesn't match`);
  return out;
}

// ---------------------------------------------------------------------------------------------------------------
// The boot image's `second` block (AOSP bootimg.h, header v0 to v2).

const PAGE_SIZES = [2048, 4096, 8192, 16384];
const FOOTER = 64;

interface Layout {
  version: number;
  page: number;
  blocks: Uint8Array[];
  /** Where the last block ends, page-aligned. */
  end: number;
  avb?: { footer: Uint8Array; vbmeta: Uint8Array };
}

function startsWith(d: Uint8Array, s: string, at = 0): boolean {
  return d.length >= at + s.length && dec.decode(d.subarray(at, at + s.length)) === s;
}

function u64be(v: DataView, at: number): number {
  const x = v.getBigUint64(at, false);
  return x > BigInt(Number.MAX_SAFE_INTEGER) ? Number.MAX_SAFE_INTEGER : Number(x);
}

function readLayout(img: Uint8Array): Layout {
  if (!startsWith(img, 'ANDROID!')) throw new Error('This is not an Android boot image (no ANDROID! magic).');
  if (img.length < 1660) throw new Error('The boot image is truncated.');
  const v = view(img);
  const version = v.getUint32(40, true);
  if (version > 2) throw new Error(`Boot image header v${version} has no second block: only header v0 to v2 carry one.`);
  const page = v.getUint32(36, true);
  if (!PAGE_SIZES.includes(page)) throw new Error(`Unsupported boot image page size ${page}.`);
  const sizeAt = [8, 16, 24, ...(version >= 1 ? [1632] : []), ...(version >= 2 ? [1648] : [])];
  const blocks: Uint8Array[] = [];
  let end = page;
  for (const at of sizeAt) {
    const size = v.getUint32(at, true);
    if (end + size > img.length) throw new Error('Corrupted boot image: a block runs past the end of the image.');
    blocks.push(img.subarray(end, end + size));
    end = alignUp(end + size, page);
  }
  if (version >= 1 && blocks[3]!.length && Number(v.getBigUint64(1636, true)) !== page + blocks.slice(0, 3).reduce((n, b) => n + alignUp(b.length, page), 0)) {
    throw new Error('Unsupported boot image: its recovery DTBO is not where the header layout puts it.');
  }

  let avb: Layout['avb'];
  let gapEnd = img.length, tail: Uint8Array = new Uint8Array(0);
  const footerAt = img.length - FOOTER;
  if (footerAt > end && startsWith(img, 'AVBf', footerAt)) {
    const off = u64be(v, footerAt + 20), len = u64be(v, footerAt + 28);
    if (off >= end && off + 4 <= img.length && startsWith(img, 'AVB0', off)) {
      if (off + len > footerAt) throw new Error('The boot image is truncated: its vbmeta block runs past the end.');
      avb = { footer: img.slice(footerAt), vbmeta: img.slice(off, off + len) };
      gapEnd = off;
      tail = img.subarray(off + len, footerAt);
    }
  }
  const zero = (d: Uint8Array) => d.every((x) => x === 0);
  const message = 'This boot image is unsupported: it has data after its last block that a rebuild would drop.';
  if (end > img.length) throw new Error(message);
  const extraAfterBlocks = !onlyZerosOrBlockCopies(img, Math.min(end, gapEnd), gapEnd, blocks, page);
  if (extraAfterBlocks || !zero(tail)) {
    throw new BootImageRefused(message, { kind: 'resourceTail', version, pageSize: page, region: extraAfterBlocks ? 'afterBlocks' : 'beforeFooter' });
  }
  return { version, page, blocks, end, avb };
}

/** The boot image's `second` block (where Rockchip images carry their RSCE resources). */
export function bootSecond(bootImg: Uint8Array): Uint8Array {
  return readLayout(bootImg).blocks[2]!;
}

/**
 * The boot image with `newSecond` in place of its second block, the same size as the input (zero-padded). The
 * kernel, ramdisk, recovery DTBO and DTB keep their bytes; the header gets the new size, the recovery DTBO's new
 * offset and a recomputed `id` (SHA-1, or SHA-256 when the old one was). An AVB footer is kept and moved, as
 * `repackBootImage` does: its hash no longer matches, so this is for devices whose bootloader doesn't enforce it.
 * Throws if the result doesn't fit the input's size, or doesn't read back as built.
 */
export async function replaceBootSecond(bootImg: Uint8Array, newSecond: Uint8Array): Promise<Uint8Array> {
  const L = readLayout(bootImg);
  const { page } = L;
  const blocks = L.blocks.map((b, i) => (i === 2 ? newSecond : b));
  const offsets: number[] = [];
  let end = page;
  for (const b of blocks) { offsets.push(end); end = alignUp(end + b.length, page); }
  const vbmetaAt = alignUp(end, 4096);
  const need = L.avb ? vbmetaAt + L.avb.vbmeta.length + FOOTER : end;
  if (need > bootImg.length) throw new Error(`The new boot image (${need} bytes) does not fit the ${bootImg.length}-byte partition.`);

  const out = new Uint8Array(bootImg.length);
  const v = view(out);
  out.set(bootImg.subarray(0, page));
  blocks.forEach((b, i) => out.set(b, offsets[i]!));
  v.setUint32(24, newSecond.length, true);
  if (L.version >= 1 && blocks[3]!.length) v.setBigUint64(1636, BigInt(offsets[3]!), true);
  const kind: IdKind = bootImg.subarray(576 + 20, 576 + 32).some((x) => x !== 0) ? 'SHA-256' : 'SHA-1';
  out.fill(0, 576, 576 + 32);
  out.set(await bootId(kind, blocks), 576);
  if (L.avb) {
    out.set(L.avb.vbmeta, vbmetaAt);
    const footerAt = out.length - FOOTER;
    out.set(L.avb.footer, footerAt);
    v.setBigUint64(footerAt + 12, BigInt(end), false);
    v.setBigUint64(footerAt + 20, BigInt(vbmetaAt), false);
  }

  const back = readLayout(out);
  back.blocks.forEach((b, i) => { if (!eq(b, blocks[i]!)) throw new Error('verification failed: a boot image block does not read back'); });
  if (!eq(await bootId(kind, back.blocks), out.subarray(576, 576 + (kind === 'SHA-1' ? 20 : 32)))) {
    throw new Error('verification failed: the boot image id does not match');
  }
  return out;
}

/** The RSCE container in the boot image's second block. */
export function readBootRsce(bootImg: Uint8Array): Rsce {
  const second = bootSecond(bootImg);
  if (!second.length) throw new Error('The boot image has no second block, so no resource image.');
  return parseRsce(second);
}

/** `replaceRsceEntries` on the boot image's second block, then `replaceBootSecond`. */
export async function replaceBootRsceEntries(bootImg: Uint8Array, replacements: Record<string, Uint8Array>): Promise<Uint8Array> {
  readBootRsce(bootImg);
  return replaceBootSecond(bootImg, await replaceRsceEntries(bootSecond(bootImg), replacements));
}

// ---------------------------------------------------------------------------------------------------------------
// The splash pictures Rockchip U-Boot shows: logo.bmp from power-on, logo_kernel.bmp handed on to the kernel.

/** Rockchip U-Boot's splash names in the resource image: the bootloader's and the one it hands to the kernel. */
export const RSCE_LOGOS = ['logo.bmp', 'logo_kernel.bmp'] as const;

export interface BmpInfo { width: number; height: number; bpp: number; compression: number; topDown: boolean }

/**
 * The BMP's header, checked for what Rockchip U-Boot draws: 8-bit (uncompressed or RLE8) or 24-bit uncompressed
 * (it refuses compressed 24-bit), a size field that matches the file, and pixels inside it.
 */
export function checkSplashBmp(bmp: Uint8Array): BmpInfo {
  if (bmp.length < 54 || bmp[0] !== 0x42 || bmp[1] !== 0x4d) throw new Error('The new logo is not a BMP.');
  const v = view(bmp);
  const fileSize = v.getUint32(2, true), pixels = v.getUint32(10, true), header = v.getUint32(14, true);
  const width = v.getInt32(18, true), rawHeight = v.getInt32(22, true), bpp = v.getUint16(28, true), compression = v.getUint32(30, true);
  if (fileSize !== bmp.length) throw new Error(`The new logo says it is ${fileSize} bytes but is ${bmp.length}.`);
  if (header < 40 || pixels < 14 + header || pixels >= bmp.length) throw new Error('The new logo has a malformed BMP header.');
  const height = Math.abs(rawHeight);
  if (width < 1 || width > 8192 || height < 1 || height > 8192) throw new Error(`The new logo is ${width}x${rawHeight}.`);
  const ok = (bpp === 8 && (compression === 0 || compression === 1)) || (bpp === 24 && compression === 0);
  if (!ok) throw new Error(`The new logo is ${bpp}-bit with compression ${compression}: the bootloader draws 8-bit (plain or RLE8) or plain 24-bit.`);
  if (compression === 0) {
    const row = alignUp((width * bpp) / 8, 4);
    if (pixels + row * height > bmp.length) throw new Error('The new logo is shorter than its pixels.');
  }
  return { width, height, bpp, compression, topDown: rawHeight < 0 };
}

/**
 * The boot image with `logo` as its splashes in the resource image.
 * Defaults to `RSCE_LOGOS` (`logo.bmp` and `logo_kernel.bmp`), requiring every named entry to exist.
 * When `options.forbid` is given, refuses the image if any forbidden entry is present (guards against cross-flashing
 * panels that share a chip and GPT layout).
 */
export async function replaceBootRsceLogos(
  bootImg: Uint8Array,
  logo: Uint8Array,
  names: readonly string[] = RSCE_LOGOS,
  options?: { forbid?: readonly string[] },
): Promise<Uint8Array> {
  checkSplashBmp(logo);
  if (options?.forbid?.length) {
    const present = new Set(readBootRsce(bootImg).entries.map((e) => e.path));
    const bad = options.forbid.filter((n) => present.has(n));
    if (bad.length) {
      throw new Error(`The resource image contains ${bad.join(', ')}, which belongs to a different panel. Nothing was written.`);
    }
  }
  return replaceBootRsceEntries(bootImg, Object.fromEntries(names.map((n) => [n, logo])));
}

