// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// The NSPanel Pro 120's U-Boot read-wall patch, as a narrow, reversible write. Background and every
// number here: frames/sonoff-nspanel-pro-120/research/hardware.md (bench log, step 8).
//
// `uboot` holds two Rockchip legacy second-loader images ("LOADER  " header + U-Boot payload), Copy A
// at LBA 16384 and Copy B at LBA 20480, 2 MiB apart. The miniloader checks each copy's SHA-256 and
// Rockchip CRC-32; nothing is signed. One instruction in U-Boot's RockUSB read path fills any read
// past 32 MiB with 0xCC. The patch changes that `b.ls #40` to `b #40` in Copy A only, re-seals Copy A,
// and leaves Copy B as the stock fallback. Restore rebuilds Copy A from Copy B.
//
// Guards, all checked before any write: both copies parse and their seals verify; the stock payload is
// the exact U-Boot this was worked out on (its header SHA-256 is pinned); the guard pattern occurs
// exactly once; the bytes to write differ from what's on the panel only in the expected sectors.
import { RockUsbDevice, SECTOR_SIZE } from '../../../kiln/packages/rockusb/src/index.ts';

export const COPY_A_LBA = 16384;
export const COPY_B_LBA = 20480;
export const COPY_SECTORS = 4096; // 2 MiB per copy
const HEADER = 2048;
const MAGIC = 'LOADER  ';

/** Header SHA-256 of the stock U-Boot this patch was worked out on (NSPanel120P 3.7.0, 2024-12-09). */
export const STOCK_PAYLOAD_SHA256 = '38b96a1b8173c1e2fe0901b690aaec9305fa69552fe40bb7e98fb1ba9245f539';

const B_LS_40 = 0x54000149;
const B_40 = 0x1400000a;
const MOVZ_W1_CC = 0x52801981;
const isCmp16Lsl12 = (w: number): boolean => ((w & 0xfffffc1f) >>> 0) === 0xf140401f;

export interface LoaderImage {
  loadAddr: number;
  size: number;
  crc32: number;
  hashLen: number;
  hash: string;
  signTag: number;
}

const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');

export function parseLoader(copy: Uint8Array): LoaderImage {
  if (copy.length < HEADER) throw new Error('copy shorter than a loader header');
  if (String.fromCharCode(...copy.subarray(0, 8)) !== MAGIC) throw new Error('no "LOADER  " magic');
  const v = new DataView(copy.buffer, copy.byteOffset, copy.byteLength);
  const size = v.getUint32(20, true);
  const hashLen = v.getUint32(28, true);
  if (size <= 0 || HEADER + size > copy.length) throw new Error(`loader size ${size} doesn't fit its copy`);
  if (hashLen !== 32) throw new Error(`expected a SHA-256 seal (hash_len 32), got ${hashLen}`);
  return {
    loadAddr: v.getUint32(16, true),
    size,
    crc32: v.getUint32(24, true),
    hashLen,
    hash: hex(copy.subarray(32, 64)),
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
  for (const x of data) c = ((c << 8) ^ crcTable[((c >>> 24) ^ x) & 0xff]!) >>> 0;
  return c;
}

async function sealOf(copy: Uint8Array, img: LoaderImage): Promise<{ hash: string; crc32: number }> {
  const payload = copy.subarray(HEADER, HEADER + img.size);
  const tail = new Uint8Array(12);
  const tv = new DataView(tail.buffer);
  tv.setUint32(0, img.loadAddr, true);
  tv.setUint32(4, img.size, true);
  tv.setUint32(8, img.hashLen, true);
  const buf = new Uint8Array(payload.length + 12);
  buf.set(payload);
  buf.set(tail, payload.length);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', buf));
  return { hash: hex(digest), crc32: rkCrc32(payload) };
}

/** Whether a copy's stored SHA-256 and CRC-32 match its payload. */
export async function sealValid(copy: Uint8Array): Promise<boolean> {
  const img = parseLoader(copy);
  const s = await sealOf(copy, img);
  return s.hash === img.hash && s.crc32 === img.crc32;
}

/** Writes a fresh seal into a copy (in place). */
async function reseal(copy: Uint8Array): Promise<void> {
  const img = parseLoader(copy);
  const s = await sealOf(copy, img);
  const v = new DataView(copy.buffer, copy.byteOffset, copy.byteLength);
  v.setUint32(24, s.crc32, true);
  for (let i = 0; i < 32; i++) copy[32 + i] = parseInt(s.hash.slice(i * 2, i * 2 + 2), 16);
}

/** Payload offset of the read-guard branch: `cmp xN, #16, lsl #12; b.ls #40`, then `mov w1, #0xcc` within 4. */
export function findGuard(copy: Uint8Array, img: LoaderImage, branch = B_LS_40): number[] {
  const v = new DataView(copy.buffer, copy.byteOffset + HEADER, img.size - (img.size % 4));
  const n = v.byteLength / 4;
  const hits: number[] = [];
  for (let i = 0; i + 2 < n; i++) {
    if (!isCmp16Lsl12(v.getUint32(i * 4, true)) || v.getUint32((i + 1) * 4, true) !== branch) continue;
    for (let j = i + 2; j <= Math.min(n - 1, i + 5); j++) {
      if (v.getUint32(j * 4, true) === MOVZ_W1_CC) { hits.push((i + 1) * 4); break; }
    }
  }
  return hits;
}

/** `partial`: Copy A differs from stock Copy B only where the patch writes (a patch that stopped partway). */
export type CopyState = 'stock' | 'patched' | 'partial' | 'other';

export interface UbootState {
  copyA: Uint8Array;
  copyB: Uint8Array;
  a: CopyState;
  b: CopyState;
  /** Payload offset of the guard branch, when found exactly once. */
  guard?: number;
  problems: string[];
}

async function classify(copy: Uint8Array, problems: string[], label: string, pin: string): Promise<CopyState> {
  let img: LoaderImage;
  try { img = parseLoader(copy); } catch (e) { problems.push(`${label}: ${(e as Error).message}`); return 'other'; }
  if (img.signTag !== 0) { problems.push(`${label}: signed image (signTag 0x${img.signTag.toString(16)}); not touching it`); return 'other'; }
  if (!(await sealValid(copy))) { problems.push(`${label}: its SHA-256/CRC-32 don't match its payload`); return 'other'; }
  if (img.hash === pin && findGuard(copy, img).length === 1) return 'stock';
  if (findGuard(copy, img, B_40).length === 1 && findGuard(copy, img).length === 0) {
    // A patched copy: undoing the one branch must give back the pinned stock payload.
    const g = findGuard(copy, img, B_40)[0]!;
    const back = copy.slice();
    new DataView(back.buffer).setUint32(HEADER + g, B_LS_40, true);
    await reseal(back);
    if (parseLoader(back).hash === pin) return 'patched';
  }
  problems.push(`${label}: not the U-Boot this patch was worked out on (header SHA-256 ${img.hash.slice(0, 16)}…)`);
  return 'other';
}

/** `pin` is the stock payload's header SHA-256; tests pass their synthetic one. */
export async function readUboot(dev: RockUsbDevice, pin = STOCK_PAYLOAD_SHA256): Promise<UbootState> {
  const copyA = await dev.readLba(COPY_A_LBA, COPY_SECTORS);
  const copyB = await dev.readLba(COPY_B_LBA, COPY_SECTORS);
  const problems: string[] = [];
  let a = await classify(copyA, problems, 'Copy A', pin);
  const b = await classify(copyB, problems, 'Copy B', pin);
  // An interrupted patch: Copy A's seal fails (the miniloader boots Copy B meanwhile). Restore may rebuild it from
  // the verified stock Copy B, and only when every difference lies in a sector the patch itself writes.
  if (a === 'other' && b === 'stock' && (await partlyPatched(copyA, copyB))) {
    a = 'partial';
    problems.push('Copy A: a patch that stopped partway; Restore rebuilds it from Copy B');
  }
  let guard: number | undefined;
  if (a === 'stock') {
    const g = findGuard(copyA, parseLoader(copyA));
    if (g.length === 1) guard = g[0];
  }
  return { copyA, copyB, a, b, guard, problems };
}

/** Whether `copyA` differs from the stock `copyB` only in sectors the patch writes (and differs at all). */
async function partlyPatched(copyA: Uint8Array, stockB: Uint8Array): Promise<boolean> {
  const allowed = new Set(changedSectors(stockB, await buildPatched(stockB)));
  const diff = changedSectors(copyA, stockB);
  return diff.length > 0 && diff.every((s) => allowed.has(s));
}

/** Copy A with the guard branch made unconditional, re-sealed. */
export async function buildPatched(stockCopy: Uint8Array): Promise<Uint8Array> {
  const img = parseLoader(stockCopy);
  const g = findGuard(stockCopy, img);
  if (g.length !== 1) throw new Error(`expected the read guard exactly once, found ${g.length}`);
  const out = stockCopy.slice();
  new DataView(out.buffer).setUint32(HEADER + g[0]!, B_40, true);
  await reseal(out);
  return out;
}

/** Sector indices (within a copy) where two copies differ. */
export function changedSectors(from: Uint8Array, to: Uint8Array): number[] {
  const out: number[] = [];
  for (let s = 0; s < COPY_SECTORS; s++) {
    const o = s * SECTOR_SIZE;
    for (let i = o; i < o + SECTOR_SIZE; i++) {
      if (from[i] !== to[i]) { out.push(s); break; }
    }
  }
  return out;
}

export type Log = (msg: string) => void;

/** Writes only the changed sectors of Copy A, each verified by read-back, then re-reads all of Copy A. */
async function writeCopyA(dev: RockUsbDevice, current: Uint8Array, target: Uint8Array, log: Log): Promise<void> {
  const sectors = changedSectors(current, target);
  if (sectors.length === 0) { log('Copy A already has the target bytes; nothing to write.'); return; }
  if (sectors.length > 4) throw new Error(`refusing: ${sectors.length} sectors would change, expected 2`);
  // The code sector first, the header (sector 0) last: until the last write lands, Copy A's seal
  // doesn't match and the miniloader takes stock Copy B.
  const order = [...sectors.filter((s) => s !== 0), ...sectors.filter((s) => s === 0)];
  for (const s of order) {
    const lba = COPY_A_LBA + s;
    if (lba < COPY_A_LBA || lba >= COPY_B_LBA) throw new Error(`refusing to write LBA ${lba}: outside Copy A`);
    await dev.writeLbaAndVerify(lba, target.subarray(s * SECTOR_SIZE, (s + 1) * SECTOR_SIZE));
    log(`Wrote and read back LBA ${lba} (Copy A sector ${s}).`);
  }
  const again = await dev.readLba(COPY_A_LBA, COPY_SECTORS);
  if (changedSectors(again, target).length !== 0) throw new Error('Copy A read back different from what was written');
  if (!(await sealValid(again))) throw new Error("Copy A's seal doesn't verify after the write");
  log('Copy A re-read in full: matches, and its SHA-256/CRC-32 verify.');
}

export async function patch(dev: RockUsbDevice, log: Log, pin = STOCK_PAYLOAD_SHA256): Promise<void> {
  const st = await readUboot(dev, pin);
  if (st.a !== 'stock' || st.b !== 'stock') throw new Error(`refusing: Copy A is ${st.a}, Copy B is ${st.b}; both must be stock. ${st.problems.join('; ')}`);
  if (changedSectors(st.copyA, st.copyB).length !== 0) throw new Error('refusing: Copy A and Copy B differ');
  const target = await buildPatched(st.copyA);
  await writeCopyA(dev, st.copyA, target, log);
}

export async function restore(dev: RockUsbDevice, log: Log, pin = STOCK_PAYLOAD_SHA256): Promise<void> {
  const st = await readUboot(dev, pin);
  if (st.b !== 'stock') throw new Error(`refusing: Copy B is ${st.b}, so there's no verified stock copy to restore from. ${st.problems.join('; ')}`);
  if (st.a === 'other') throw new Error(`refusing: Copy A is neither stock nor our patch. ${st.problems.join('; ')}`);
  await writeCopyA(dev, st.copyA, st.copyB, log);
}
