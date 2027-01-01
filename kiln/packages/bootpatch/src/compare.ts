// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Glassworks contributors
//
// Compares an installed boot image against a backup boot image across only the parts that Kiln's
// boot patch (Magisk ramdisk repack + optional Rockchip RSCE splash replacement) never changes:
// header version, page size, os_version/patch level, cmdline (512 bytes at 64), extra_cmdline
// (1024 bytes at 608), kernel bytes, DTB, recovery DTBO, RSCE logo entry names, and either every
// non-logo RSCE entry in `second` (such as rk-kernel.dtb) or the raw `second` block.
// What is NOT compared: the ramdisk (our patch changes it), so an update that changes only the
// ramdisk looks like a match. Kiln refuses the device-tree cases (`skip_initramfs`, `/system_root\0`,
// and appended DTB in `patch.ts`/`bootimage.ts`) that Magisk's own script would patch, so a panel
// first set up with the CLI compares the same. Pure and synchronous (no WASM / ramdisk decompression).
// Images whose header or blocks cannot be parsed return `unreadable`; a half-written boot whose header
// is still intact compares as a `mismatch` (and sets `corrupt: true` when its header `id` digest disagrees
// with its blocks while the backup uses a standard `id`).

import { bootId, type IdKind } from './bootimage';
import { isRsce, parseRsce } from './rsce';

export type BootDiff = 'format' | 'os-version' | 'cmdline' | 'kernel' | 'dtb' | 'recovery-dtbo' | 'resources';

export type BootCompareResult =
  | { status: 'match'; stockAlready: boolean }
  | { status: 'mismatch'; diffs: BootDiff[]; summary: string; corrupt?: boolean }
  | { status: 'unreadable'; reason: string; which?: 'installed' | 'backup' };

const PAGE_SIZES = [2048, 4096, 8192, 16384];
const dec = new TextDecoder();
/** Rockchip RSCE splash files that frame recipes may replace during install. */
const SPLASH_LOGO = /^logo(?:_kernel|90|180|270)?\.bmp$/i;

const alignUp = (x: number, a: number) => Math.ceil(x / a) * a;

function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

interface ParsedBoot {
  version: 0 | 1 | 2;
  pageSize: number;
  osVersion: number;
  cmdline: Uint8Array;
  extraCmdline: Uint8Array;
  kernel: Uint8Array;
  ramdisk: Uint8Array;
  second: Uint8Array;
  rsceKeep?: { path: string; data: Uint8Array }[];
  rsceLogoNames?: string[];
  recoveryDtbo: Uint8Array;
  dtb: Uint8Array;
}

/**
 * Decodes the AOSP boot header `os_version` uint32 (bits 31..11 = A.B.C version, bits 10..0 = YYYY-MM patch level)
 * into a concise human string, e.g. `"Android 11, 2025-10"`. Returns undefined when the field is zero.
 */
export function formatOsVersion(osVersion: number): string | undefined {
  if (!osVersion) return undefined;
  const ver = osVersion >>> 11;
  const patch = osVersion & 0x7ff;
  const parts: string[] = [];
  if (ver) {
    const major = (ver >>> 14) & 0x7f;
    const minor = (ver >>> 7) & 0x7f;
    const sub = ver & 0x7f;
    const verStr = sub ? `${major}.${minor}.${sub}` : minor ? `${major}.${minor}` : `${major}`;
    parts.push(`Android ${verStr}`);
  }
  if (patch) {
    const year = 2000 + (patch >>> 4);
    const month = patch & 0xf;
    if (month >= 1 && month <= 12) {
      parts.push(`${year}-${String(month).padStart(2, '0')}`);
    }
  }
  return parts.length ? parts.join(', ') : undefined;
}

function parseBootForCompare(img: Uint8Array): ParsedBoot | string {
  if (img.length < 1648) return 'boot image is too small';
  if (dec.decode(img.subarray(0, 8)) !== 'ANDROID!') return 'missing ANDROID! header';
  const v = new DataView(img.buffer, img.byteOffset, img.byteLength);
  const version = v.getUint32(40, true);
  if (version !== 0 && version !== 1 && version !== 2) return `unsupported header version ${version}`;
  if (version === 2 && img.length < 1660) return 'truncated v2 header';
  const pageSize = v.getUint32(36, true);
  if (!PAGE_SIZES.includes(pageSize)) return `unsupported page size ${pageSize}`;
  if (img.length < pageSize) return 'truncated header page';

  const osVersion = v.getUint32(44, true);
  // AOSP v0/v1/v2 header layout (bootpatch-spec.md): cmdline[512] at 64, id[32] at 576 (repacked), extra_cmdline[1024] at 608.
  const cmdline = img.subarray(64, 64 + 512);
  const extraCmdline = img.subarray(608, 608 + 1024);
  const sizeOffsets = version === 0 ? [8, 16, 24] : version === 1 ? [8, 16, 24, 1632] : [8, 16, 24, 1632, 1648];
  const blocks: Uint8Array[] = [];
  let end = pageSize;
  for (const at of sizeOffsets) {
    const size = v.getUint32(at, true);
    if (end + size > img.length) return 'truncated boot block';
    blocks.push(img.subarray(end, end + size));
    end = alignUp(end + size, pageSize);
  }
  const [kernel = new Uint8Array(0), ramdisk = new Uint8Array(0), second = new Uint8Array(0), dtboBlock = new Uint8Array(0), dtbBlock = new Uint8Array(0)] = blocks;
  const recoveryDtbo = version >= 1 ? dtboBlock : new Uint8Array(0);
  const dtb = version === 2 ? dtbBlock : new Uint8Array(0);

  let rsceKeep: { path: string; data: Uint8Array }[] | undefined;
  let rsceLogoNames: string[] | undefined;
  if (second.length >= 4 && isRsce(second)) {
    try {
      const r = parseRsce(second);
      rsceKeep = r.entries
        .filter((e) => !SPLASH_LOGO.test(e.path))
        .map((e) => ({ path: e.path, data: e.data }))
        .sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0));
      // Our patch replaces splash picture bytes while keeping the same entry names; different firmware
      // variants (e.g. single-logo Gen 2 4.10.0 vs 2-logo earlier Gen 2, or 4-logo X1i/X2i) differ here.
      rsceLogoNames = r.entries
        .filter((e) => SPLASH_LOGO.test(e.path))
        .map((e) => e.path)
        .sort();
    } catch {
      return 'unreadable RSCE resource block';
    }
  }

  return { version, pageSize, osVersion, cmdline, extraCmdline, kernel, ramdisk, second, rsceKeep, rsceLogoNames, recoveryDtbo, dtb };
}

function idBlocks(b: ParsedBoot): Uint8Array[] {
  if (b.version === 0) return [b.kernel, b.ramdisk, b.second];
  if (b.version === 1) return [b.kernel, b.ramdisk, b.second, b.recoveryDtbo];
  return [b.kernel, b.ramdisk, b.second, b.recoveryDtbo, b.dtb];
}

async function matchesFullStandardBootId(b: ParsedBoot, raw: Uint8Array): Promise<boolean> {
  const stored = raw.subarray(576, 576 + 32);
  if (stored.every((x) => x === 0)) return false;
  const kind: IdKind = stored.subarray(20, 32).some((x) => x !== 0) ? 'SHA-256' : 'SHA-1';
  const len = kind === 'SHA-1' ? 20 : 32;
  const want = await bootId(kind, idBlocks(b));
  return sameBytes(want, stored.subarray(0, len));
}

/**
 * True iff `img` parses as a v0/v1/v2 AOSP boot image (including RSCE if present), carries a non-zero header `id`,
 * and matches the full standard `SHA-1` or `SHA-256` digest over all blocks of its header version.
 */
export async function isWholeBootImage(img: Uint8Array): Promise<boolean> {
  const parsed = parseBootForCompare(img);
  if (typeof parsed === 'string') return false;
  return matchesFullStandardBootId(parsed, img);
}

/**
 * True when `installedRaw` carries a non-zero header `id` that does NOT match its own blocks, AND `backupRaw`
 * passes the full standard `id` check (so we know this firmware uses standard mkbootimg `id` digests and won't
 * false-positive on zero or non-standard vendor `id` fields).
 */
async function hasBrokenBootId(a: ParsedBoot, aRaw: Uint8Array, b: ParsedBoot, bRaw: Uint8Array): Promise<boolean> {
  const instId = aRaw.subarray(576, 576 + 32);
  if (instId.every((x) => x === 0)) return false;
  if (await matchesFullStandardBootId(a, aRaw)) return false;
  return matchesFullStandardBootId(b, bRaw);
}

function sameSecond(a: ParsedBoot, b: ParsedBoot): boolean {
  if (a.rsceKeep && b.rsceKeep) {
    if (a.rsceKeep.length !== b.rsceKeep.length) return false;
    for (const [i, aEntry] of a.rsceKeep.entries()) {
      const bEntry = b.rsceKeep.at(i);
      if (!bEntry || aEntry.path !== bEntry.path || !sameBytes(aEntry.data, bEntry.data)) return false;
    }
    const la = a.rsceLogoNames ?? [];
    const lb = b.rsceLogoNames ?? [];
    if (la.length !== lb.length) return false;
    for (let i = 0; i < la.length; i++) {
      if (la[i] !== lb[i]) return false;
    }
    return true;
  }
  if (a.rsceKeep || b.rsceKeep) return false;
  return sameBytes(a.second, b.second);
}

function describeDiffs(diffs: BootDiff[], installedOs: number, backupOs: number): string {
  const labels: { text: string; plural?: boolean }[] = [];
  for (const d of diffs) {
    switch (d) {
      case 'format': labels.push({ text: 'boot format' }); break;
      case 'os-version': {
        const iStr = formatOsVersion(installedOs);
        const bStr = formatOsVersion(backupOs);
        labels.push({ text: iStr && bStr ? `Android version (${iStr} on panel vs ${bStr} in backup)` : 'Android version or security patch' });
        break;
      }
      case 'cmdline': labels.push({ text: 'startup options', plural: true }); break;
      case 'kernel': labels.push({ text: 'kernel' }); break;
      case 'dtb': labels.push({ text: 'device tree' }); break;
      case 'recovery-dtbo': labels.push({ text: 'recovery device tree' }); break;
      case 'resources': labels.push({ text: 'hardware resources', plural: true }); break;
    }
  }
  const first = labels.at(0);
  if (!first) return '';
  const prefix = first.plural ? 'different' : 'a different';
  if (labels.length === 1) return `${prefix} ${first.text}`;
  const texts = labels.map((l) => l.text);
  return `${prefix} ${texts.slice(0, -1).join(', ')} and ${texts.at(-1)}`;
}

/**
 * Compares the installed boot image read from the panel against the backup boot image.
 * Returns `match` when all patch-invariant parts match (including when the panel already runs stock),
 * `mismatch` when any invariant part differs (with `corrupt: true` if `installed` fails its own header `id` digest),
 * or `unreadable` when either image cannot be parsed.
 */
export async function compareBootImages(installed: Uint8Array, backup: Uint8Array): Promise<BootCompareResult> {
  if (installed.length > 0 && sameBytes(installed, backup)) {
    return { status: 'match', stockAlready: true };
  }
  const a = parseBootForCompare(installed);
  if (typeof a === 'string') return { status: 'unreadable', which: 'installed', reason: `installed boot: ${a}` };
  const b = parseBootForCompare(backup);
  if (typeof b === 'string') return { status: 'unreadable', which: 'backup', reason: `backup boot: ${b}` };

  const diffs: BootDiff[] = [];
  if (a.version !== b.version || a.pageSize !== b.pageSize) diffs.push('format');
  if (a.osVersion !== b.osVersion) diffs.push('os-version');
  if (!sameBytes(a.cmdline, b.cmdline) || !sameBytes(a.extraCmdline, b.extraCmdline)) diffs.push('cmdline');
  if (!sameBytes(a.kernel, b.kernel)) diffs.push('kernel');
  if (!sameBytes(a.dtb, b.dtb)) diffs.push('dtb');
  if (!sameBytes(a.recoveryDtbo, b.recoveryDtbo)) diffs.push('recovery-dtbo');
  if (!sameSecond(a, b)) diffs.push('resources');

  if (!diffs.length) return { status: 'match', stockAlready: false };
  const corrupt = await hasBrokenBootId(a, installed, b, backup);
  return { status: 'mismatch', diffs, summary: describeDiffs(diffs, a.osVersion, b.osVersion), ...(corrupt ? { corrupt: true } : {}) };
}

/** What `uname -r` and `uname -v` say of a kernel: its release, and its build number and date. Nothing in it is unique to one device. */
export interface KernelLine { release: string; build: string }

const KERNEL_LINE = new TextEncoder().encode('Linux version ');
/** Longer than any kernel's line; text without an end within it isn't one. */
const KERNEL_LINE_MAX = 1024;

/**
 * Reads the line every kernel carries about itself ("Linux version <release> (<builder>) (<compiler>) #<n> … <date>")
 * out of a boot image's kernel block. Our patch never changes the kernel, so a stock image and the patched one made from
 * it have the same line. Undefined when the image can't be parsed, its kernel is compressed, or it holds two that differ.
 */
export function bootKernelLine(img: Uint8Array): KernelLine | undefined {
  const parsed = parseBootForCompare(img);
  if (typeof parsed === 'string') return undefined;
  const k = parsed.kernel;
  const first = KERNEL_LINE[0]!;
  let found: KernelLine | undefined;
  for (let at = k.indexOf(first); at >= 0; at = k.indexOf(first, at + 1)) {
    if (!KERNEL_LINE.every((b, i) => k[at + i] === b)) continue;
    const text = k.subarray(at, at + KERNEL_LINE_MAX);
    const end = text.findIndex((b) => b === 0 || b === 0x0a);
    if (end < 0) continue;
    const m = /^Linux version (\S+) \(.*\) (#\d+ .+)$/.exec(dec.decode(text.subarray(0, end)).trimEnd());
    if (!m?.[1] || !m[2]) continue;
    const line = { release: m[1], build: m[2] };
    if (found && (found.release !== line.release || found.build !== line.build)) return undefined;
    found = line;
  }
  return found;
}
