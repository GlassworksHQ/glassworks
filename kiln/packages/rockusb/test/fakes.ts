// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// A simulated RockUSB Loader for the tests: it speaks the raw CBW/CSW wire format over the same
// RockUsbTransport the real WebUSB class implements, backed by an in-memory block image. It models
// the things the real Loader does that the protocol code has to cope with: whole-sector LBA reads
// and writes, a vendor 32 MiB read wall that fills anything past 32 MiB with 0xCC, the first-stage
// loader's two-copy fallback (a corrupt Copy A boots the stock Copy B), the wall lifting once a
// read-unlocked Copy A is written and the device is reset, reset-subcode tracking, and a few faults
// (a failing status, a corrupted write caught by read-back).
//
// It also builds the synthetic structures the tests parse and patch: a UEFI GPT and a small U-Boot
// FIT image carrying the exact AArch64 guard patterns the real patcher looks for. Everything here
// is made up on the spot; no vendor bytes are used.
import { crc32 } from '../src/gpt.ts';
import {
  CBW_LENGTH,
  CSW_LENGTH,
  Opcode,
  SECTOR_SIZE,
  inspectUbootFit,
  parseCsw,
  type RockUsbTransport,
} from '../src/index.ts';

const WALL_LBA = 65536; // 32 MiB / 512: reads at or across this sector are capped on a stock Copy A.
const UBOOT_COPY_A_LBA = 0x4000; // 16384
const COPY_SECTORS = 0x1000; // 4096 sectors = 2 MiB per FIT copy

const u32le = (b: Uint8Array, o: number): number => new DataView(b.buffer, b.byteOffset, b.byteLength).getUint32(o, true);
const eq = (a: Uint8Array, b: Uint8Array): boolean => a.length === b.length && a.every((x, i) => x === b[i]);

export interface FakeFaults {
  /** Make every CSW (or only this opcode's) report this non-zero status. */
  cswStatus?: number;
  /** Make every CSW (or only this opcode's) report this non-zero residue. */
  cswResidue?: number;
  badCswSignature?: boolean;
  /** Which opcode the CSW faults apply to; omit for all. */
  failOpcode?: number;
  /** Store the bit-complement of written bytes, so a read-back verify catches the mismatch. */
  corruptWrite?: boolean;
}

export interface FakeRockUsbOptions {
  /** Small synthetic layouts can keep the two copies closer together. */
  copySectors?: number;
  totalSectors?: number;
  /** Bytes to place at LBA 0 (e.g. a GPT from {@link buildGpt}). */
  gpt?: Uint8Array;
  /** The stock U-Boot FIT placed at Copy A (and Copy B). */
  ubootStockA?: Uint8Array;
  /** The read-unlocked FIT that, written to Copy A and reset, lifts the 32 MiB wall. */
  ubootPatchedA?: Uint8Array;
  /**
   * What a reset makes of Copy A, for a loader format other than a FIT (a frame's own legacy "LOADER  "
   * image, say): which copy boots and whether the wall lifts. Default: the FIT check the tests build.
   */
  bootCopyA?: (copy: Uint8Array) => Promise<{ copy: 'copyA' | 'copyB'; unlocked: boolean }>;
  flashId?: Uint8Array;
  flashInfo?: Uint8Array;
  chipInfo?: Uint8Array;
  faults?: FakeFaults;
}

interface Cmd { opcode: number; lba: number; count: number; dataLength: number; flags: number; tag: number }

export class FakeRockUsbDevice implements RockUsbTransport {
  private readonly copySectors: number;
  readonly totalSectors: number;
  private readonly sectors = new Map<number, Uint8Array>();
  private readonly stockA?: Uint8Array;
  private readonly patchedA?: Uint8Array;
  private readonly bootCopyA?: (copy: Uint8Array) => Promise<{ copy: 'copyA' | 'copyB'; unlocked: boolean }>;
  readonly flashId: Uint8Array;
  readonly flashInfo: Uint8Array;
  readonly chipInfo: Uint8Array;
  faults: FakeFaults;

  /** Reset subcodes seen, in order. */
  readonly resetLog: number[] = [];
  /** Which copy the last reset booted from. */
  bootedCopy: 'copyA' | 'copyB' = 'copyA';
  /** Whether the 32 MiB read wall is currently lifted. */
  unlocked = false;
  closed = false;

  private pendingIn: Uint8Array[] = [];
  private awaitingOut: Cmd | null = null;

  constructor(opts: FakeRockUsbOptions = {}) {
    this.copySectors = opts.copySectors ?? COPY_SECTORS;
    this.totalSectors = opts.totalSectors ?? 70000;
    this.stockA = opts.ubootStockA;
    this.patchedA = opts.ubootPatchedA;
    this.bootCopyA = opts.bootCopyA;
    this.flashId = opts.flashId ?? Uint8Array.of(0x15, 0x00, 0x00, 0x00, 0x04);
    this.flashInfo = opts.flashInfo ?? defaultFlashInfo(this.totalSectors);
    this.chipInfo = opts.chipInfo ?? Uint8Array.of(0x38, 0x36, 0x35, 0x33, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    this.faults = opts.faults ?? {};
    if (opts.gpt) this.writeSectors(0, opts.gpt);
    if (opts.ubootStockA) {
      this.writeSectors(UBOOT_COPY_A_LBA, opts.ubootStockA);
      this.writeSectors(UBOOT_COPY_A_LBA + this.copySectors, opts.ubootStockA);
    }
  }

  // ---- transport ----
  async bulkOut(data: Uint8Array): Promise<void> {
    if (this.awaitingOut) { this.applyWrite(this.awaitingOut, data); this.awaitingOut = null; return; }
    await this.onCbw(data);
  }

  async bulkIn(length: number): Promise<Uint8Array> {
    const next = this.pendingIn.shift();
    if (!next) throw new Error('host read with nothing queued (protocol desync)');
    if (next.length !== length) throw new Error(`host asked for ${length} bytes, queued buffer is ${next.length}`);
    return next;
  }

  async close(): Promise<void> { this.closed = true; }

  // ---- command handling ----
  private async onCbw(cbw: Uint8Array): Promise<void> {
    if (cbw.length !== CBW_LENGTH) throw new Error(`CBW must be ${CBW_LENGTH} bytes, got ${cbw.length}`);
    const tag = u32le(cbw, 4);
    const dataLength = u32le(cbw, 8);
    const flags = cbw[12]!;
    const cbLength = cbw[14]! & 0x1f;
    const cdb = cbw.subarray(15, 15 + cbLength);
    const opcode = cdb[0]!;
    const lba = cbLength >= 10 ? new DataView(cdb.buffer, cdb.byteOffset).getUint32(2, false) : 0;
    const count = cbLength >= 10 ? new DataView(cdb.buffer, cdb.byteOffset).getUint16(7, false) : 0;
    const cmd: Cmd = { opcode, lba, count, dataLength, flags, tag };

    switch (opcode) {
      case Opcode.TestUnitReady:
        this.finish(cmd); break;
      case Opcode.ReadFlashId:
        this.respond(cmd, this.flashId); break;
      case Opcode.ReadFlashInfo:
        this.respond(cmd, this.flashInfo); break;
      case Opcode.ReadChipInfo:
        this.respond(cmd, this.chipInfo); break;
      case Opcode.ReadLba:
        this.respond(cmd, this.readImage(lba, count)); break;
      case Opcode.WriteLba:
        this.awaitingOut = cmd; break; // the data phase comes as the next bulkOut
      case Opcode.ResetDevice:
        await this.doReset(cdb[1]!); this.finish(cmd); break;
      default:
        throw new Error(`unknown RockUSB opcode 0x${opcode.toString(16)}`);
    }
  }

  /** Queue the IN data buffer, then the CSW. */
  private respond(cmd: Cmd, data: Uint8Array): void {
    this.pendingIn.push(data);
    this.pendingIn.push(this.csw(cmd));
  }

  /** Queue only the CSW (no data phase). */
  private finish(cmd: Cmd): void {
    this.pendingIn.push(this.csw(cmd));
  }

  private applyWrite(cmd: Cmd, data: Uint8Array): void {
    const bytes = this.faults.corruptWrite ? data.map((x) => x ^ 0xff) : data;
    this.writeSectors(cmd.lba, bytes);
    this.pendingIn.push(this.csw(cmd));
  }

  private csw(cmd: Cmd): Uint8Array {
    const match = this.faults.failOpcode === undefined || this.faults.failOpcode === cmd.opcode;
    const status = this.faults.cswStatus && match ? this.faults.cswStatus : 0;
    const residue = this.faults.cswResidue && match ? this.faults.cswResidue : 0;
    const b = new Uint8Array(CSW_LENGTH);
    const v = new DataView(b.buffer);
    v.setUint32(0, this.faults.badCswSignature && match ? 0 : 0x53425355, true); // "USBS"
    v.setUint32(4, cmd.tag >>> 0, true);
    v.setUint32(8, residue >>> 0, true);
    b[12] = status;
    return b;
  }

  private async doReset(subcode: number): Promise<void> {
    this.resetLog.push(subcode);
    if (subcode !== 0) return;
    const cur = this.readRaw(UBOOT_COPY_A_LBA, this.copySectors);
    if (this.bootCopyA) {
      const boot = await this.bootCopyA(cur);
      this.bootedCopy = boot.copy;
      this.unlocked = boot.unlocked;
      return;
    }
    // Model SPL's FIT check: invalid magic or a stale payload digest falls through to stock Copy B.
    try {
      await inspectUbootFit(cur);
    } catch {
      this.bootedCopy = 'copyB'; this.unlocked = false;
      return;
    }
    if (this.patchedA && eq(cur.subarray(0, this.patchedA.length), this.patchedA)) {
      this.bootedCopy = 'copyA'; this.unlocked = true; // read-unlocked Copy A booted
    } else if (this.stockA && eq(cur.subarray(0, this.stockA.length), this.stockA)) {
      this.bootedCopy = 'copyA'; this.unlocked = false; // stock Copy A: wall stays
    } else {
      this.bootedCopy = 'copyB'; this.unlocked = false;
    }
  }

  // ---- block image ----
  private readImage(lba: number, count: number): Uint8Array {
    if (!this.unlocked && lba + count > WALL_LBA) return new Uint8Array(count * SECTOR_SIZE).fill(0xcc);
    return this.readRaw(lba, count);
  }

  private readRaw(lba: number, count: number): Uint8Array {
    const out = new Uint8Array(count * SECTOR_SIZE);
    for (let s = 0; s < count; s++) {
      const stored = this.sectors.get(lba + s);
      if (stored) out.set(stored, s * SECTOR_SIZE);
      else for (let i = 0; i < SECTOR_SIZE; i++) out[s * SECTOR_SIZE + i] = ((lba + s) * 131 + i) & 0xff;
    }
    return out;
  }

  /** Seed a fresh transport with the bytes that survived a disconnect. */
  writeSectors(lba: number, bytes: Uint8Array): void {
    const count = Math.ceil(bytes.length / SECTOR_SIZE);
    for (let s = 0; s < count; s++) {
      const sec = new Uint8Array(SECTOR_SIZE);
      sec.set(bytes.subarray(s * SECTOR_SIZE, (s + 1) * SECTOR_SIZE));
      this.sectors.set(lba + s, sec);
    }
  }

  /** Read a partition range the way a test would check it, bypassing the wall (for assertions). */
  rawSectors(lba: number, count: number): Uint8Array { return this.readRaw(lba, count); }
}

function defaultFlashInfo(totalSectors: number): Uint8Array {
  const b = new Uint8Array(11);
  const v = new DataView(b.buffer);
  v.setUint32(0, totalSectors, true);
  v.setUint16(4, 1024, true); // block size in sectors
  b[6] = 4; // page size code
  b[7] = 16; // ecc bits
  b[8] = 1; // access time
  b[9] = 0x15; // manufacturer code
  return b;
}

// =====================================================================
// Synthetic structure builders
// =====================================================================

export interface GptSpec { name: string; startLba: number; sectors: number }

/** Builds a minimal but valid UEFI GPT (protective MBR, "EFI PART" header, a 128-byte entry array). */
export function buildGpt(parts: GptSpec[], sectorSize = SECTOR_SIZE): Uint8Array {
  const entrySize = 128;
  const entryLba = 2;
  const entriesBytes = Math.max(parts.length, 4) * entrySize;
  const entrySectors = Math.ceil(entriesBytes / sectorSize);
  const total = entryLba + entrySectors;
  const buf = new Uint8Array(total * sectorSize);
  const v = new DataView(buf.buffer);

  // LBA 1: the GPT header.
  const h = sectorSize;
  buf.set(new TextEncoder().encode('EFI PART'), h);
  v.setUint32(h + 8, 0x00010000, true); // revision
  v.setUint32(h + 12, 92, true); // header size
  setU64(v, h + 72, entryLba);
  v.setUint32(h + 80, Math.max(parts.length, 4), true); // number of entries
  v.setUint32(h + 84, entrySize, true);

  const typeGuid = Uint8Array.from({ length: 16 }, (_, i) => i + 1); // any non-zero GUID
  parts.forEach((p, i) => {
    const off = entryLba * sectorSize + i * entrySize;
    buf.set(typeGuid, off);
    buf.set(typeGuid, off + 16); // unique GUID (reuse; value is irrelevant here)
    setU64(v, off + 32, p.startLba);
    setU64(v, off + 40, p.startLba + p.sectors - 1);
    for (let c = 0; c < Math.min(p.name.length, 36); c++) v.setUint16(off + 56 + c * 2, p.name.charCodeAt(c), true);
  });

  // Populate UEFI GPT CRCs: partition entry array CRC32 at offset 88, then header CRC32 at offset 16 (computed with [16..20) zeroed).
  const arrayStart = entryLba * sectorSize;
  const arrayCrc = crc32(buf.subarray(arrayStart, arrayStart + entriesBytes));
  v.setUint32(h + 88, arrayCrc, true);
  const headerCrc = crc32(buf.subarray(h, h + 92));
  v.setUint32(h + 16, headerCrc, true);
  return buf;
}

function setU64(v: DataView, off: number, n: number): void {
  v.setUint32(off, n >>> 0, true);
  v.setUint32(off + 4, Math.floor(n / 0x1_0000_0000), true);
}

// ---- FDT / FIT builder ----
const FDT_MAGIC = 0xd00dfeed;
const FDT_BEGIN_NODE = 1, FDT_END_NODE = 2, FDT_PROP = 3, FDT_END = 9;

interface BuildProp { name: string; data: Uint8Array; id?: string }
export interface BuildNode { name: string; props: BuildProp[]; children: BuildNode[] }

const str = (s: string): Uint8Array => new TextEncoder().encode(s + '\0');
const be32 = (n: number): Uint8Array => { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, n >>> 0, false); return b; };

/** Serializes an FDT, returning the buffer and the absolute byte offset of each prop marked with an id. */
export function buildFdt(root: BuildNode): { buf: Uint8Array; offsets: Map<string, number> } {
  const strings: number[] = [];
  const stringOff = new Map<string, number>();
  const intern = (name: string): number => {
    if (stringOff.has(name)) return stringOff.get(name)!;
    const off = strings.length;
    stringOff.set(name, off);
    strings.push(...str(name));
    return off;
  };

  const struct: number[] = [];
  const idOffsets = new Map<string, number>(); // id -> offset within struct block
  const pad4 = (arr: number[]): void => { while (arr.length % 4) arr.push(0); };

  const emit = (node: BuildNode): void => {
    struct.push(...be32(FDT_BEGIN_NODE));
    struct.push(...str(node.name));
    pad4(struct);
    for (const p of node.props) {
      struct.push(...be32(FDT_PROP));
      struct.push(...be32(p.data.length));
      struct.push(...be32(intern(p.name)));
      if (p.id) idOffsets.set(p.id, struct.length); // data starts here (within struct block)
      struct.push(...p.data);
      pad4(struct);
    }
    for (const c of node.children) emit(c);
    struct.push(...be32(FDT_END_NODE));
  };
  emit(root);
  struct.push(...be32(FDT_END));

  const headerSize = 40;
  const rsvSize = 16; // one terminating (0,0) reserve entry
  const offStruct = headerSize + rsvSize;
  const offStrings = offStruct + struct.length;
  const total = offStrings + strings.length;

  const buf = new Uint8Array(total);
  const v = new DataView(buf.buffer);
  v.setUint32(0, FDT_MAGIC, false);
  v.setUint32(4, total, false);
  v.setUint32(8, offStruct, false);
  v.setUint32(12, offStrings, false);
  v.setUint32(16, headerSize, false); // off_mem_rsvmap
  v.setUint32(20, 17, false); // version
  v.setUint32(24, 16, false); // last_comp_version
  v.setUint32(32, strings.length, false); // size_dt_strings
  v.setUint32(36, struct.length, false); // size_dt_struct
  buf.set(Uint8Array.from(struct), offStruct);
  buf.set(Uint8Array.from(strings), offStrings);

  const offsets = new Map<string, number>();
  for (const [id, rel] of idOffsets) offsets.set(id, offStruct + rel);
  return { buf, offsets };
}

// AArch64 words used in the synthetic U-Boot payload.
const W = {
  nop: 0xd503201f,
  cmp16: 0xf140409f, // cmp x4, #16, lsl #12
  bls40: 0x54000149, // b.ls #40
  movx19: 0xaa0203f3, // mov x19, x2
  movw1cc: 0x52801981, // mov w1, #0xcc
  movzC301: 0x52986020, // movz w0, #0xc301
  movk5242: 0x72aa4840, // movk w0, #0x5242, lsl #16
  cmpw20: 0x6b00029f, // cmp w20, w0
  bne: 0x540001a1, // b.ne #52
};

function wordsToBytes(words: number[]): Uint8Array {
  const b = new Uint8Array(words.length * 4);
  const v = new DataView(b.buffer);
  words.forEach((w, i) => v.setUint32(i * 4, w >>> 0, true));
  return b;
}

export interface UbootFitSpec {
  /** Include the auto-Loader (BOOT_LOADER 0x5242c301) compare + b.ne the patcher can nop out. */
  autoLoader?: boolean;
  /** Emit the read guard twice, so the patcher sees more than one match and refuses. */
  duplicateGuard?: boolean;
  /** Emit no read guard, so the patcher sees zero matches and refuses. */
  noGuard?: boolean;
  /** Write a wrong hash/value, so inspect/patch rejects the copy. */
  corruptHash?: boolean;
  /** Add a /configurations/conf/<signatureName>/value, so the patcher refuses a signed FIT. */
  signed?: boolean;
  /** Override the signature child node name (default "signature", e.g. "signature1"). */
  signatureName?: string;
}

export interface BuiltUbootFit {
  fit: Uint8Array;
  dataPosition: number;
  dataSize: number;
  hashValueOffset: number;
  /** Absolute offset of the read-guard b.ls word (undefined when noGuard). */
  readGuardOffset?: number;
  /** Absolute offset of the auto-Loader b.ne word (only with autoLoader). */
  autoLoaderOffset?: number;
}

/**
 * Builds a small, valid U-Boot FIT copy whose payload carries the exact AArch64 patterns the real
 * patcher scans for, with a correct SHA-256 under `/images/uboot/hash/value`.
 */
export async function buildUbootFit(spec: UbootFitSpec = {}): Promise<BuiltUbootFit> {
  // ---- payload ----
  const words: number[] = [W.nop];
  let guardWordIndex: number | undefined;
  const addGuard = (): void => {
    const bls = words.length + 1; // the b.ls word sits right after the cmp
    words.push(W.cmp16, W.bls40, W.movx19, W.movw1cc, W.nop);
    guardWordIndex ??= bls; // remember the first guard's branch offset
  };
  // noGuard -> zero guards; duplicateGuard -> two; otherwise exactly one.
  const guardCount = spec.noGuard ? 0 : spec.duplicateGuard ? 2 : 1;
  for (let g = 0; g < guardCount; g++) { addGuard(); words.push(W.nop); }
  let autoLoaderWordIndex: number | undefined;
  if (spec.autoLoader) {
    words.push(W.nop, W.nop);
    autoLoaderWordIndex = words.length + 3; // the b.ne word (after movz, movk, cmp)
    words.push(W.movzC301, W.movk5242, W.cmpw20, W.bne, W.nop);
  }
  while (words.length < 64) words.push(W.nop); // pad; nops never match a pattern
  const payload = wordsToBytes(words);

  // ---- FDT (placeholder hash + data-position) ----
  const tree: BuildNode = {
    name: '',
    props: [],
    children: [
      {
        name: 'images',
        props: [],
        children: [{
          name: 'uboot',
          props: [
            { name: 'data-position', data: be32(0), id: 'dp' },
            { name: 'data-size', data: be32(payload.length), id: 'ds' },
          ],
          children: [{
            name: 'hash',
            props: [
              { name: 'algo', data: str('sha256') },
              { name: 'value', data: new Uint8Array(32), id: 'hv' },
            ],
            children: [],
          }],
        }],
      },
      {
        name: 'configurations',
        props: [{ name: 'default', data: str('conf') }],
        children: [{
          name: 'conf',
          props: [{ name: 'firmware', data: str('uboot') }],
          children: [{
            name: spec.signatureName ?? 'signature',
            props: spec.signed
              ? [{ name: 'algo', data: str('sha256,rsa2048') }, { name: 'value', data: new Uint8Array(256).fill(0xa5) }]
              : [{ name: 'algo', data: str('sha256,rsa2048') }, { name: 'sign-images', data: str('firmware') }],
            children: [],
          }],
        }],
      },
    ],
  };
  const { buf: fdt, offsets } = buildFdt(tree);
  const dpOff = offsets.get('dp')!;
  const hvOff = offsets.get('hv')!;

  // ---- assemble: [FDT][pad to dataPosition][payload] ----
  const dataPosition = (fdt.length + 3) & ~3;
  const fit = new Uint8Array(dataPosition + payload.length);
  fit.set(fdt, 0);
  fit.set(payload, dataPosition);
  new DataView(fit.buffer).setUint32(dpOff, dataPosition, false); // write real data-position

  // ---- hash ----
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', fit.subarray(dataPosition, dataPosition + payload.length)));
  fit.set(spec.corruptHash ? digest.map((x) => x ^ 0xff) : digest, hvOff);

  return {
    fit,
    dataPosition,
    dataSize: payload.length,
    hashValueOffset: hvOff,
    readGuardOffset: guardWordIndex === undefined ? undefined : dataPosition + guardWordIndex * 4,
    autoLoaderOffset: autoLoaderWordIndex === undefined ? undefined : dataPosition + autoLoaderWordIndex * 4,
  };
}

/** A tiny re-export so tests can sanity-check a CSW they build by hand if they need to. */
export { parseCsw };

export interface LoaderImageSpec {
  /** Place the two instruction sequences within a small synthetic payload. */
  compact?: boolean;
  /** Header version (bytes 8-11) and the word after it (12-15): a nonzero version is part of the seal. */
  version?: number;
  versionExtra?: number;
  /** Payload bytes (default 120,000). */
  size?: number;
  /** How many 32 MiB read guards the payload carries (default 1). */
  guards?: number;
  /** A nonzero signTag, for the refusal test. */
  signTag?: number;
  /** Include the auto-Loader (BOOT_LOADER 0x5242c301) compare + b.ne the patcher can nop out. */
  autoLoader?: boolean;
}

/**
 * A synthetic Rockchip legacy loader copy (2 MiB, "LOADER  " header): made-up payload bytes with the
 * read guard's instruction words placed in them, sealed the way the real header is (SHA-256 over the
 * payload + load address + size + hash length, Rockchip CRC-32). No vendor bytes.
 */
export async function buildLoaderImage(spec: LoaderImageSpec = {}): Promise<{ copy: Uint8Array; guardOffset: number; autoLoaderOffset?: number }> {
  const size = spec.size ?? 120_000;
  const copy = new Uint8Array(0x200000);
  copy.set(new TextEncoder().encode('LOADER  '), 0);
  const v = new DataView(copy.buffer);
  v.setUint32(16, 0x200000, true); // load address
  v.setUint32(20, size, true);
  v.setUint32(28, 32, true);
  v.setUint32(1024, spec.signTag ?? 0, true);
  v.setUint32(8, spec.version ?? 0, true);
  v.setUint32(12, spec.versionExtra ?? 0, true);
  for (let i = 0; i < size; i++) copy[2048 + i] = (i * 197 + 11) & 0xff;
  const guard0 = spec.compact ? 0x900 : 0xe9b4;
  for (let g = 0; g < (spec.guards ?? 1); g++) {
    const at = 2048 + guard0 + g * 0x400 - 4;
    [0xf140409f /* cmp x4, #16, lsl #12 */, 0x54000149 /* b.ls #40 */, 0xaa0203f3 /* mov x19, x2 */, 0x52801981 /* mov w1, #0xcc */]
      .forEach((w, k) => v.setUint32(at + k * 4, w, true));
  }
  // the boot-mode read's BOOT_LOADER compare, as the NSPanel's U-Boot has it: `cmp w20, w0` then `b.ne`
  const al = spec.compact ? 0x400 : 0x2988;
  if (spec.autoLoader) {
    [0x52986020 /* movz w0, #0xc301 */, 0x72aa4840 /* movk w0, #0x5242, lsl #16 */, 0x6b00029f /* cmp w20, w0 */, 0x540001a1 /* b.ne #52 */]
      .forEach((w, k) => v.setUint32(2048 + al - 12 + k * 4, w, true));
  }
  const { loaderSeal } = await import('../src/loader.ts');
  const seal = await loaderSeal(copy);
  v.setUint32(24, seal.crc32, true);
  for (let i = 0; i < 32; i++) copy[32 + i] = parseInt(seal.hash.slice(i * 2, i * 2 + 2), 16);
  return { copy, guardOffset: 2048 + guard0, autoLoaderOffset: spec.autoLoader ? 2048 + al : undefined };
}
