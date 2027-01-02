// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// A read-only walker for the Flattened Device Tree (FDT, magic 0xd00dfeed) and the one patch Kiln
// applies to a Rockchip U-Boot FIT image. Built from the published DTB/FIT format: a header, a
// structure block of BEGIN_NODE / PROP / END_NODE / NOP / END tokens, and a strings block of
// property names. A Rockchip `uboot.img` is a FIT whose `/images/uboot` sub-image carries the
// U-Boot payload, its load address, and a SHA-256 over the payload under `/images/uboot/hash`.
//
// Some vendor U-Boot builds cap RockUSB reads at 32 MiB, filling anything past it with 0xCC. That
// cap is a single conditional branch in the read handler; flipping it to an unconditional branch
// removes the cap and nothing else. Because the sub-image is protected only by a SHA-256 hash (no
// RSA signature over the configuration), re-hashing the patched payload and writing the new digest
// back into the FDT is all it takes to keep the first-stage loader accepting the image. We refuse a
// FIT that carries a real signature value, so we never silently defeat verified boot.
//
// SHA-256 uses Web Crypto (`crypto.subtle.digest`), which is the same in the browser and Node 20+.

const FDT_MAGIC = 0xd00dfeed;
const FDT_BEGIN_NODE = 1;
const FDT_END_NODE = 2;
const FDT_PROP = 3;
const FDT_NOP = 4;
const FDT_END = 9;

export interface FdtProp {
  /** Absolute node path, e.g. "/images/uboot". The root is "". */
  path: string;
  name: string;
  /** Byte offset of the property's data within the whole FDT buffer. */
  dataOffset: number;
  length: number;
}

export interface Fdt {
  totalSize: number;
  props: FdtProp[];
}

/** Far more than a U-Boot FIT or a kernel's device tree has, so that damaged data ends soon. */
const MOST = { bytes: 16 * 1024 * 1024, depth: 64, path: 1024, name: 255, nodesAndProps: 65_536 };

const align4 = (x: number): number => Math.ceil(x / 4) * 4;

function cstr(buf: Uint8Array, off: number): string {
  if (off >= buf.length) throw new Error('FDT string offset out of bounds');
  const end = off + buf.subarray(off, off + MOST.name + 1).indexOf(0);
  if (end < off) throw new Error('unterminated FDT string');
  let s = '';
  for (let i = off; i < end; i++) s += String.fromCharCode(buf[i]!);
  return s;
}

/** Walks the FDT at the start of `buf`, returning every property with its data offset into `buf`. */
export function parseFdt(buf: Uint8Array): Fdt {
  if (buf.length < 40) throw new Error('FDT buffer is too short for a header');
  const v = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  if (v.getUint32(0, false) !== FDT_MAGIC) throw new Error('not an FDT (bad magic)');
  const totalSize = v.getUint32(4, false);
  const offStruct = v.getUint32(8, false);
  const offStrings = v.getUint32(12, false);
  const sizeStrings = v.getUint32(32, false);
  if (totalSize < 40 || totalSize > buf.length) throw new Error(`FDT totalSize ${totalSize} out of bounds (have ${buf.length})`);
  const sized = v.getUint32(20, false) >= 17; // size_dt_struct first appeared in version 17.
  const structEnd = sized ? offStruct + v.getUint32(36, false) : offStrings;
  if (totalSize > MOST.bytes) throw new Error(`FDT of ${totalSize} bytes is too large`);
  if (offStruct >= structEnd || structEnd > offStrings || offStrings + sizeStrings > totalSize) {
    throw new Error('FDT structure or strings block out of bounds');
  }
  const strings = buf.subarray(offStrings, offStrings + sizeStrings);

  const props: FdtProp[] = [];
  const stack: string[] = []; // the path of each open node; the root's is ''
  let count = 0;
  let seenRoot = false;
  let pos = offStruct;
  for (;;) {
    if (pos + 4 > structEnd) throw new Error('FDT truncated before FDT_END');
    const tok = v.getUint32(pos, false);
    pos += 4;
    if ((tok === FDT_BEGIN_NODE || tok === FDT_PROP) && ++count > MOST.nodesAndProps) throw new Error('FDT has too many nodes and properties');
    if (tok === FDT_BEGIN_NODE) {
      const name = cstr(buf.subarray(0, structEnd), pos);
      if (stack.length === 0) {
        if (seenRoot || name !== '') throw new Error('invalid FDT root node');
        seenRoot = true;
      } else if (!name) throw new Error('empty FDT node name');
      pos = align4(pos + name.length + 1);
      const path = stack.length ? `${stack.at(-1)}/${name}` : '';
      if (stack.length >= MOST.depth || path.length > MOST.path) throw new Error('FDT is too deep');
      stack.push(path);
    } else if (tok === FDT_END_NODE) {
      if (stack.length === 0) throw new Error('FDT END_NODE with no open node');
      stack.pop();
    } else if (tok === FDT_PROP) {
      if (stack.length === 0) throw new Error('FDT property outside a node');
      if (pos + 8 > structEnd) throw new Error('FDT property header truncated');
      const len = v.getUint32(pos, false);
      const nameOff = v.getUint32(pos + 4, false);
      pos += 8;
      if (pos + len > structEnd) throw new Error('FDT property value runs past structure block');
      const name = cstr(strings, nameOff);
      if (!name) throw new Error('empty FDT property name');
      props.push({ path: stack.at(-1) ?? '', name, dataOffset: pos, length: len });
      pos = align4(pos + len);
    } else if (tok === FDT_NOP) {
      continue;
    } else if (tok === FDT_END) {
      if (stack.length) throw new Error('FDT_END with an open node');
      if (!seenRoot) throw new Error('missing FDT root node');
      if (sized && pos !== structEnd) throw new Error('FDT_END before the end of the structure block');
      break;
    } else {
      throw new Error(`bad FDT token ${tok} at offset ${pos - 4}`);
    }
  }
  return { totalSize, props };
}

export interface UbootFitInfo {
  /** Byte offset of the U-Boot payload within the FIT (`/images/uboot/data-position`). */
  dataPosition: number;
  /** Length of the U-Boot payload (`/images/uboot/data-size`). */
  dataSize: number;
  hashAlgo: string;
  /** Byte offset of the 32-byte SHA-256 digest within the FIT (`/images/uboot/hash/value`). */
  hashValueOffset: number;
  /** The payload's live SHA-256, lower-case hex. */
  stockSha256: string;
}

const toHex = (b: Uint8Array): string => [...b].map((x) => x.toString(16).padStart(2, '0')).join('');

async function sha256(data: Uint8Array): Promise<Uint8Array> {
  const copy = new Uint8Array(data.byteLength);
  copy.set(data);
  return new Uint8Array(await crypto.subtle.digest('SHA-256', copy));
}

function u32be(buf: Uint8Array, field: FdtProp): number {
  if (field.length !== 4) throw new Error(`${field.name} is ${field.length} bytes, expected 4`);
  return new DataView(buf.buffer, buf.byteOffset, buf.byteLength).getUint32(field.dataOffset, false);
}

/** Pulls `/images/uboot`'s data-position, data-size and hash out of the FDT. */
function locateUboot(fit: Uint8Array): Omit<UbootFitInfo, 'stockSha256'> {
  const { props } = parseFdt(fit);
  const prop = (path: string, name: string): FdtProp => {
    const p = props.find((x) => x.path === path && x.name === name);
    if (!p) throw new Error(`FIT is missing ${path}/${name}`);
    return p;
  };
  const dp = prop('/images/uboot', 'data-position');
  const ds = prop('/images/uboot', 'data-size');
  const algoProp = prop('/images/uboot/hash', 'algo');
  const valueProp = prop('/images/uboot/hash', 'value');
  const hashAlgo = cstr(fit.subarray(algoProp.dataOffset, algoProp.dataOffset + algoProp.length), 0);
  if (valueProp.length !== 32) throw new Error(`hash/value is ${valueProp.length} bytes, expected 32`);
  return {
    dataPosition: u32be(fit, dp),
    dataSize: u32be(fit, ds),
    hashAlgo,
    hashValueOffset: valueProp.dataOffset,
  };
}

/**
 * Inspects a U-Boot FIT copy: locates `/images/uboot`, verifies the hash is SHA-256 and that the
 * live digest of the payload matches `hash/value`. Refuses if the algorithm is not SHA-256, if the
 * digest does not match (a corrupt or already-tampered copy), or if the FIT carries a configuration
 * signature value (a signed image we must not defeat).
 */
export async function inspectUbootFit(copyA: Uint8Array): Promise<UbootFitInfo> {
  const { props } = parseFdt(copyA);
  const signed = props.find((p) => /^\/(?:configurations|images)\/.+\/signature[^/]*$/.test(p.path) && p.name === 'value');
  if (signed) throw new Error(`this FIT is signed (${signed.path}/value present); refusing to patch`);

  const loc = locateUboot(copyA);
  if (loc.hashAlgo !== 'sha256') throw new Error(`unexpected hash algorithm ${JSON.stringify(loc.hashAlgo)}, expected "sha256"`);
  const end = loc.dataPosition + loc.dataSize;
  if (end > copyA.length) throw new Error('U-Boot payload runs past the FIT buffer');

  const stock = await sha256(copyA.subarray(loc.dataPosition, end));
  const want = copyA.subarray(loc.hashValueOffset, loc.hashValueOffset + 32);
  if (toHex(stock) !== toHex(want)) throw new Error('stock U-Boot hash does not match hash/value; copy is corrupt or already modified');
  return { ...loc, stockSha256: toHex(stock) };
}

export interface PatchResult {
  patched: Uint8Array;
  /** Byte offset of the read-limit branch word that was flipped. */
  readGuardOffset: number;
  /** Byte offset of the auto-Loader branch word, if `autoLoader` was set. */
  autoLoaderOffset?: number;
  stockSha256: string;
  patchedSha256: string;
}

// AArch64 instruction words (little-endian), decoded from the Arm ARM.
const B_LS_40 = 0x54000149; // b.ls #40  (conditional: <= goes to the real block read)
const B_40 = 0x1400000a; // b    #40  (unconditional: always take the read)
const MOV_W1_CC = 0x52801981; // movz w1, #0xcc  (the 0xCC fill value loaded on the capped path)
const NOP = 0xd503201f;
const MOVZ_W0_C301 = 0x52986020; // movz w0, #0xc301
const MOVK_W0_5242_16 = 0x72aa4840; // movk w0, #0x5242, lsl #16  (together: w0 = 0x5242c301, BOOT_LOADER)

const rd = (v: DataView, off: number): number => v.getUint32(off, true);

// JS `&` yields a signed 32-bit int, so coerce back to unsigned (`>>> 0`) before comparing.
/** `cmp xN, #16, lsl #12` (SUBS xzr, xN, #0x10000): the 65536-sector (32 MiB) comparison. */
const isCmp16Lsl12 = (w: number): boolean => ((w & 0xfffffc1f) >>> 0) === 0xf140401f;
/** `cmp wN, w0` (SUBS wzr, wN, w0, LSL #0): the BOOT_LOADER compare. */
const isCmpWn0 = (w: number): boolean => ((w & 0xfffffc1f) >>> 0) === 0x6b00001f;
/** `b.ne` to anywhere. */
const isBne = (w: number): boolean => ((w & 0xff00001f) >>> 0) === 0x54000001;

/**
 * Byte offsets of every 32 MiB read-guard branch in an AArch64 U-Boot payload: `cmp xN, #16, lsl #12`,
 * then `b.ls #40`, with the `mov w1, #0xcc` fill on the capped (fall-through) path within a few
 * instructions. Each offset is the `b.ls` word's. Shared by the FIT and legacy loader patches.
 */
export function findReadGuards(v: DataView, payloadStart: number, payloadWords: number): number[] {
  const out: number[] = [];
  for (let i = 0; i + 1 < payloadWords; i++) {
    const w0 = rd(v, payloadStart + i * 4);
    const w1 = rd(v, payloadStart + (i + 1) * 4);
    if (!(isCmp16Lsl12(w0) && w1 === B_LS_40)) continue;
    for (let j = 2; j <= 5 && i + j < payloadWords; j++) {
      if (rd(v, payloadStart + (i + j) * 4) === MOV_W1_CC) { out.push(payloadStart + (i + 1) * 4); break; }
    }
  }
  return out;
}

/** The unconditional branch a read-guard `b.ls #40` becomes. */
export const READ_GUARD_PATCHED = B_40;

/**
 * Byte offsets of every auto-Loader branch in an AArch64 U-Boot payload: the boot-mode read's compare against
 * `0x5242c301` (BOOT_LOADER), `movz w0, #0xc301; movk w0, #0x5242, lsl #16; cmp wN, w0; b.ne ...`. Each offset is the
 * `b.ne` word's. Nopping it sends every boot down the Loader path, whatever the reboot flag says. Shared by the FIT
 * and legacy loader patches.
 */
export function findAutoLoaderBranches(v: DataView, payloadStart: number, payloadWords: number): number[] {
  const out: number[] = [];
  for (let i = 0; i + 3 < payloadWords; i++) {
    const at = payloadStart + i * 4;
    if (rd(v, at) === MOVZ_W0_C301 && rd(v, at + 4) === MOVK_W0_5242_16 && isCmpWn0(rd(v, at + 8)) && isBne(rd(v, at + 12))) {
      out.push(at + 12);
    }
  }
  return out;
}

/** What an auto-Loader `b.ne` becomes. */
export const AUTO_LOADER_PATCHED = NOP;

/**
 * Patches a U-Boot FIT copy to lift the 32 MiB RockUSB read cap, and optionally to re-enter Loader
 * on reset without a second button press. Verifies the copy first (see {@link inspectUbootFit}),
 * works on a fresh buffer, and checks that only the intended words changed.
 *
 * The read cap is `cmp xN, #16, lsl #12` then `b.ls #40` then (within a few instructions) a
 * `mov w1, #0xcc`. The branch becomes unconditional (`b #40`), so the real block read always runs.
 *
 * With `autoLoader`, the Rockchip `PMU_GRF_OS_REG0` compare against `0x5242c301` ("BOOT_LOADER")
 * is found as `movz w0, #0xc301; movk w0, #0x5242, lsl #16; cmp wN, w0; b.ne ...`, and that `b.ne`
 * becomes a `nop` so every reset — including power cycles — lands back in Loader until stock Copy A
 * is restored. Callers enabling `autoLoader` must preserve an untouched stock copy (e.g. Copy B /
 * backup) and restore Copy A with verification once their Loader work completes or aborts.
 *
 * Each pattern must match exactly once; zero or more than one is an error.
 */
export async function patchUbootReadLimit(copyA: Uint8Array, opts?: { autoLoader?: boolean }): Promise<PatchResult> {
  // Snapshot first: inspection awaits the digest, so the caller's buffer could change meanwhile. The snapshot is what's
  // inspected, patched and compared against. Fresh Uint8Arrays: Node's Buffer.prototype.slice() returns a shared view.
  const original = new Uint8Array(copyA);
  const info = await inspectUbootFit(original);
  const patched = new Uint8Array(original);
  const pv = new DataView(patched.buffer, patched.byteOffset, patched.byteLength);
  const changed: number[] = []; // byte offsets of every word we deliberately rewrite

  const payloadStart = info.dataPosition;
  const payloadWords = info.dataSize >>> 2;

  // ---- 1. the 32 MiB read guard ----
  const guardMatches = findReadGuards(pv, payloadStart, payloadWords);
  if (guardMatches.length !== 1) {
    throw new Error(`expected exactly one 32 MiB read-guard pattern, found ${guardMatches.length}`);
  }
  const readGuardOffset = guardMatches[0]!;
  pv.setUint32(readGuardOffset, B_40, true);
  changed.push(readGuardOffset);

  // ---- 2. optional auto-Loader re-entry ----
  let autoLoaderOffset: number | undefined;
  if (opts?.autoLoader) {
    const alMatches = findAutoLoaderBranches(pv, payloadStart, payloadWords);
    if (alMatches.length !== 1) {
      throw new Error(`expected exactly one BOOT_LOADER (0x5242c301) compare pattern, found ${alMatches.length}`);
    }
    autoLoaderOffset = alMatches[0]!;
    pv.setUint32(autoLoaderOffset, NOP, true);
    changed.push(autoLoaderOffset);
  }

  // ---- 3. re-hash the patched payload and write the digest back ----
  const digest = await sha256(patched.subarray(payloadStart, payloadStart + info.dataSize));
  patched.set(digest, info.hashValueOffset);

  // ---- 4. prove only the intended ranges differ from the stock copy ----
  const allowed = (off: number): boolean =>
    changed.some((c) => off >= c && off < c + 4) ||
    (off >= info.hashValueOffset && off < info.hashValueOffset + 32);
  for (let i = 0; i < patched.length; i++) {
    if (patched[i] !== original[i] && !allowed(i)) {
      throw new Error(`patch changed an unexpected byte at offset 0x${i.toString(16)}`);
    }
  }

  return {
    patched,
    readGuardOffset,
    autoLoaderOffset,
    stockSha256: info.stockSha256,
    patchedSha256: toHex(digest),
  };
}
