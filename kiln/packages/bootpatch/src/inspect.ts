// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// What is in a boot image, also in one the patcher refuses: `readBootImage` throws on the first thing it can't repack, and
// that is the image somebody wants to know about. Nothing here changes an image, and bad data gives an error, never a
// page that hangs: what is unpacked has a limit on its size and its time.
import { bootId, onlyZerosOrBlockCopies, ramdiskCompression, type Compression } from './bootimage';
import { formatOsVersion } from './compare';
import { readCpio, type Ramdisk } from './ramdisk';

const dec = new TextDecoder();
const PAGE_SIZES = [2048, 4096, 8192, 16384];
const alignUp = (x: number, a: number) => Math.ceil(x / a) * a;
const startsWith = (d: Uint8Array, s: string, at: number) => at >= 0 && at + s.length <= d.length && dec.decode(d.subarray(at, at + s.length)) === s;
const cstr = (d: Uint8Array) => { const end = d.indexOf(0); return dec.decode(end < 0 ? d : d.subarray(0, end)); };

/** The fields every header v0 to v2 has, from the image's first page alone. */
export interface BootHeader {
  version: number;
  pageSize: number;
  kernel: { size: number; addr: number };
  ramdisk: { size: number; addr: number };
  second: { size: number; addr: number };
  tagsAddr: number;
  /** "Android 8.1, 2020-05", when the header says. */
  os?: string;
  name: string;
  cmdline: string;
}

/** Undefined when there is no Android boot image. */
export function readBootHeader(d: Uint8Array): BootHeader | undefined {
  if (d.length < 1632 || !startsWith(d, 'ANDROID!', 0)) return undefined;
  const v = new DataView(d.buffer, d.byteOffset, d.byteLength);
  const u = (at: number) => v.getUint32(at, true);
  return {
    version: u(40), pageSize: u(36),
    kernel: { size: u(8), addr: u(12) }, ramdisk: { size: u(16), addr: u(20) }, second: { size: u(24), addr: u(28) }, tagsAddr: u(32),
    os: formatOsVersion(u(44)), name: cstr(d.subarray(48, 64)), cmdline: [cstr(d.subarray(64, 576)), cstr(d.subarray(608, 1632))].filter(Boolean).join(''),
  };
}

export interface BootLook extends BootHeader {
  kernelData: Uint8Array;
  ramdiskData: Uint8Array;
  secondData: Uint8Array;
  /** Where the last block ends, page-aligned. */
  end: number;
  /** The header's own checksum fits its blocks. `none`: the header has none. */
  id: 'ok' | 'wrong' | 'none';
  /** What is after the last block. `copies`: pieces of the image itself, as an older, longer one leaves them. `unclear`: too much alike to tell in reasonable time. */
  after: 'empty' | 'copies' | 'data' | 'unclear';
  /** Kinds of signature found. Empty: unsigned. */
  signed: string[];
}

/** A real image needs a few million: a quarter of a second at most. */
const COMPARES = 256 * 1024 * 1024;
/** Throws when a header v0 image can't be taken apart at all. Any other oddity is a field. */
export async function inspectBoot(img: Uint8Array): Promise<BootLook> {
  const h = readBootHeader(img);
  if (!h) throw new Error('no Android boot image (no ANDROID! magic)');
  if (h.version !== 0) throw new Error(`header v${h.version}, and only v0 is looked into`);
  if (!PAGE_SIZES.includes(h.pageSize)) throw new Error(`unusual page size ${h.pageSize}`);
  const blocks: Uint8Array[] = [];
  let end = h.pageSize;
  for (const { size } of [h.kernel, h.ramdisk, h.second]) {
    if (end + size > img.length) throw new Error('a block runs past the end of the image');
    blocks.push(img.subarray(end, end + size));
    end = alignUp(end + size, h.pageSize);
  }
  const [kernelData = new Uint8Array(0), ramdiskData = new Uint8Array(0), secondData = new Uint8Array(0)] = blocks;
  const stored = img.subarray(576, 608);
  const kind = stored.subarray(20).some((x) => x !== 0) ? 'SHA-256' as const : 'SHA-1' as const;
  const want = stored.some((x) => x !== 0) ? await bootId(kind, blocks) : undefined;
  const signed = [
    ...(startsWith(img, 'AVBf', img.length - 64) ? ['AVB footer'] : []),
    ...(startsWith(img, 'SEANDROIDENFORCE', end) ? ['SEANDROIDENFORCE'] : []),
    ...(img[end] === 0x30 && ((img[end + 1] ?? 0) & 0x80) !== 0 ? ['AVB1'] : []),
  ];
  const rest = img.subarray(end);
  const budget = { bytes: COMPARES };
  const copies = rest.every((x) => x === 0) || onlyZerosOrBlockCopies(img, end, img.length, blocks, h.pageSize, budget);
  const after = budget.bytes < 0 ? 'unclear' : !copies ? 'data' : budget.bytes === COMPARES ? 'empty' : 'copies';
  return { ...h, kernelData, ramdiskData, secondData, end, id: !want ? 'none' : want.every((x, i) => x === stored[i]) ? 'ok' : 'wrong', after, signed };
}

/** Data after a boot image's last block: where it is and what it looks like, never the bytes themselves. */
export interface Leftover {
  /** From its first byte that isn't zero to its last. */
  from: number;
  length: number;
  kind: string;
}
const KINDS: readonly [string, readonly number[]][] = [
  ['a DER signature or certificate (AVB1 is one)', [0x30, 0x82]], ['a DER signature or certificate (AVB1 is one)', [0x30, 0x83]], ['gzip', [0x1f, 0x8b]], ['a device tree', [0xd0, 0x0d, 0xfe, 0xed]], ['an ELF file', [0x7f, 0x45, 0x4c, 0x46]],
  ...['AVB0', 'AVBf', 'ANDROID!', 'RSCE', 'SEANDROIDENFORCE', 'SIGN', 'KRNL', 'PARM', 'LOADER'].map((s): [string, readonly number[]] => [`begins like ${s}`, [...s].map((c) => c.charCodeAt(0))]),
];
/** Undefined when everything from [end] on is zero. */
export function leftoverOf(img: Uint8Array, end: number): Leftover | undefined {
  let from = end, to = img.length;
  while (from < to && img[from] === 0) from++;
  if (from === to) return undefined;
  while (img[to - 1] === 0) to--;
  const d = img.subarray(from, to);
  const values = new Set(d).size, text = d.every((x) => x === 0 || x === 9 || x === 10 || x === 13 || (x >= 32 && x < 127));
  const kind = KINDS.find(([, magic]) => magic.every((x, i) => d[i] === x))?.[0] ?? (values === 1 ? `all ${(d.at(0) ?? 0).toString(16)}` : text ? 'text' : `unknown, ${values} different byte values`);
  return { from, length: d.length, kind };
}

export interface UnpackLimits { bytes: number; ms: number }
/** An Android 8 ramdisk unpacks to a few MiB. */
export const RAMDISK_LIMITS: UnpackLimits = { bytes: 64 * 1024 * 1024, ms: 20_000 };

async function gunzipWithin(data: Uint8Array, limits: UnpackLimits): Promise<Uint8Array> {
  const stop = new AbortController();
  const timer = setTimeout(() => { stop.abort(new Error(`unpacking took longer than ${limits.ms / 1000} s`)); }, limits.ms);
  try {
    const out: Uint8Array[] = [];
    let size = 0;
    let at = 0;
    const source = new ReadableStream<Uint8Array<ArrayBuffer>>({
      pull(c) {
        if (at >= data.length) { c.close(); return; }
        c.enqueue(data.slice(at, at + 65536));
        at += 65536;
      },
    });
    await source.pipeThrough(new DecompressionStream('gzip')).pipeTo(new WritableStream<Uint8Array>({
      write(chunk) {
        size += chunk.length;
        if (size > limits.bytes) throw new Error(`it unpacks to more than ${limits.bytes / 1048576} MiB`);
        out.push(chunk);
      },
    }), { signal: stop.signal });
    const all = new Uint8Array(size);
    let to = 0;
    for (const chunk of out) { all.set(chunk, to); to += chunk.length; }
    return all;
  } finally { clearTimeout(timer); }
}

/** The kernel's own build settings (IKCONFIG), when it was built with them inside. */
export async function kernelConfig(kernel: Uint8Array): Promise<string | undefined> {
  const find = (s: string, from: number) => { const c = s.charCodeAt(0); for (let i = kernel.indexOf(c, from); i >= 0; i = kernel.indexOf(c, i + 1)) if (startsWith(kernel, s, i)) return i; return -1; };
  const from = find('IKCFG_ST', 0), to = from < 0 ? -1 : find('IKCFG_ED', from);
  return to < 0 ? undefined : dec.decode(await gunzipWithin(kernel.subarray(from + 8, to), { bytes: 4 * 1024 * 1024, ms: 10_000 }));
}

/** The files of a gzip or plain cpio ramdisk. `limits`: it throws rather than unpack more, or for longer. */
export async function unpackRamdisk(data: Uint8Array, limits = RAMDISK_LIMITS): Promise<{ compression: Compression; files: Ramdisk }> {
  const compression = ramdiskCompression(data);
  if (compression === 'xz') throw new Error('an xz ramdisk, which isn\'t unpacked here');
  if (compression === 'cpio') return { compression, files: readCpio(data) };
  // some v0 images count 1 to 3 zero bytes of padding in the ramdisk's size (patch.ts openBoot)
  let why: unknown;
  for (const pad of [0, 1, 2, 3]) {
    if (pad && data[data.length - pad] !== 0) break;
    try { return { compression, files: readCpio(await gunzipWithin(data.subarray(0, data.length - pad), limits)) }; } catch (e) {
      why ??= e;
      if (e instanceof Error && /unpack/.test(e.message)) break; // a limit, not padding
    }
  }
  throw new Error(why instanceof Error && why.message ? why.message : 'the ramdisk is damaged: its gzip data ends early or doesn\'t decode', { cause: why });
}
