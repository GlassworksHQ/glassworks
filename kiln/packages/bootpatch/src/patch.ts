// SPDX-License-Identifier: MIT
// Copyright (c) 2026 aguilaair
// Written clean-room from docs/research/kiln-cleanroom/bootpatch-spec.md ("The patch").
//
// Adds Magisk to a stock ramdisk, after undoing an earlier Magisk patch, so that the result matches
// the reference CLI (patch-boot-magisk.sh) byte for byte.

import type { MagiskBinaries } from './apk';
import { type BootImage, type Compression, hasBytes, ramdiskCompression, readBootImage, repackBootImage } from './bootimage';
import type { Compressor } from './compress';
import { type Ramdisk, S_IFDIR, S_IFLNK, S_IFREG, entry, isRegular, readCpio, sortedNames, writeCpio } from './ramdisk';

export interface OverlayFile {
  path: string;
  mode: number;
  data: Uint8Array;
}

export interface PatchImageInput {
  boot: Uint8Array;
  /** Expected boot header. Defaults to v1 or v2; pass 0 for legacy v0. */
  headerVersion?: 0 | 1 | 2;
  magisk: MagiskBinaries;
  overlay: OverlayFile[];
  /** PREINITDEVICE for a stock image. Default 'cache'. */
  preinitDevice?: string;
}

export interface PatchResult {
  image: Uint8Array;
  /** The input was already patched by Magisk, and was restored before the new patch. */
  wasMagisk: boolean;
  /** The text of .backup/.magisk. */
  magiskConfig: string;
  log: string[];
}

const enc = new TextEncoder();
const BACKUP = '.backup';
const CONFIG = '.backup/.magisk';
const RMLIST = '.backup/.rmlist';
/** The overlay.d entries Magisk's own patch adds (below); every other one is the caller's overlay. */
const MAGISK_OVERLAY = new Set(['overlay.d/sbin', 'overlay.d/sbin/magisk.xz', 'overlay.d/sbin/init-ld.xz']);

export type RamdiskState = 'stock' | 'magisk' | 'other-root';

const OTHER_ROOT = ['sbin/launch_daemonsu.sh', 'sbin/su', 'init.xposed.rc', 'boot/sbin/launch_daemonsu.sh'];
const MAGISK_MARKERS = [CONFIG, 'init.magisk.rc', 'overlay/init.magisk.rc'];

export function ramdiskState(r: Ramdisk): RamdiskState {
  if (OTHER_ROOT.some((n) => r.has(n))) return 'other-root';
  if (MAGISK_MARKERS.some((n) => r.has(n))) return 'magisk';
  return 'stock';
}

interface OpenedBoot {
  boot: BootImage;
  compression: Compression;
  ramdisk: Ramdisk;
}

export function openBoot(img: Uint8Array, comp: Compressor, headerVersion?: 0 | 1 | 2): OpenedBoot {
  const boot = readBootImage(img, headerVersion);
  const compression = ramdiskCompression(boot.ramdisk);
  let cpio: Uint8Array;
  if (compression === 'gzip') {
    try {
      cpio = comp.gunzip(boot.ramdisk);
    } catch (error) {
      // Some v0 images (e.g. Rockchip's 4-byte ramdisk alignment) count 1 to 3
      // trailing zero pad bytes in ramdisk_size. Retry each pad length while
      // keeping the decoder's CRC and length checks.
      const data = boot.ramdisk;
      if (headerVersion !== 0 || data.length % 4) throw error;
      let decoded: Uint8Array | undefined;
      for (const pad of [1, 2, 3]) {
        if (data.length <= pad || data[data.length - pad] !== 0) break;
        try {
          decoded = comp.gunzip(data.subarray(0, -pad));
          break;
        } catch { /* try next pad length */ }
      }
      if (!decoded) throw error;
      cpio = decoded;
    }
  } else if (compression === 'xz') {
    const d = comp.unxz(boot.ramdisk);
    if (!d) throw new Error('Damaged ramdisk: the xz data does not decode.');
    cpio = d;
  } else cpio = boot.ramdisk;
  return { boot, compression, ramdisk: readCpio(cpio) };
}

const isBackupName = (n: string) => n === BACKUP || n.startsWith(`${BACKUP}/`);
const sameBytes = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((x, i) => x === b[i]);

/** Undo an earlier Magisk patch in place, from its .backup. Returns the old config text. */
function restore(r: Ramdisk, comp: Compressor): string {
  const config = new TextDecoder().decode(r.get(CONFIG)!.data);
  let list: string | undefined;
  const restored: Ramdisk = new Map();
  for (const [name, e] of r) {
    if (!name.startsWith(`${BACKUP}/`)) continue;
    if (name === RMLIST) {
      try { list = new TextDecoder('utf-8', { fatal: true }).decode(e.data); } catch { /* not UTF-8: ignored */ }
    } else if (name !== CONFIG) {
      const orig = name.slice(BACKUP.length + 1);
      const plain = orig.endsWith('.xz') && isRegular(e) ? comp.unxz(e.data) : null;
      if (plain) restored.set(orig.slice(0, -3), { ...e, data: plain });
      else restored.set(orig, e);
    }
  }
  for (const name of [...r.keys()]) if (isBackupName(name)) r.delete(name);
  if (list === undefined && restored.size === 0) {
    r.clear();
    return config;
  }
  for (const name of (list ?? '').split('\0')) if (name) r.delete(name);
  for (const [name, e] of restored) r.set(name, e);
  return config;
}

function configValue(config: string, key: string): string {
  const line = config.split('\n').find((l) => l.startsWith(`${key}=`));
  return line === undefined ? '' : line.replace(/\r/g, '').slice(key.length + 1);
}

/** Back up what `next` changed against `original` into .backup, as Magisk's restore expects. */
function backup(original: Ramdisk, next: Ramdisk, comp: Compressor): void {
  const before = sortedNames([...original.keys()].filter((n) => !isBackupName(n)));
  const after = sortedNames([...next.keys()].filter((n) => !isBackupName(n)));
  const saved: Ramdisk = new Map([[BACKUP, entry(S_IFDIR, 0)]]);
  for (const name of before) {
    const was = original.get(name)!, now = next.get(name);
    if (now && sameBytes(was.data, now.data)) continue;
    if (isRegular(was)) saved.set(`${BACKUP}/${name}.xz`, { ...was, data: comp.xz(was.data) });
    else saved.set(`${BACKUP}/${name}`, was);
  }
  const added = after.filter((n) => !original.has(n));
  if (added.length) saved.set(RMLIST, entry(S_IFREG, 0, enc.encode(added.map((n) => `${n}\0`).join(''))));
  for (const [name, e] of saved) next.set(name, e);
}

/** e_machine values bootpatch names in its refusal; any other value is shown as hex alone. */
const MACHINES: Record<number, string> = { 0x03: 'x86', 0x28: '32-bit ARM', 0x3e: 'x86-64', 0xb7: '64-bit AArch64', 0xf3: 'RISC-V' };
const machineName = (m: number) => `${MACHINES[m] ?? 'unknown'} (e_machine 0x${m.toString(16)})`;

/**
 * The ELF e_machine of `d` (the u16 at offset 18, in the byte order EI_DATA at offset 5 gives), or null when `d`
 * isn't an ELF file: no `7f 45 4c 46` magic, fewer than 20 bytes, or an EI_DATA other than 1 (LE) or 2 (BE).
 */
export function elfMachine(d: Uint8Array): number | null {
  if (d.length < 20 || d[0] !== 0x7f || d[1] !== 0x45 || d[2] !== 0x4c || d[3] !== 0x46) return null;
  if (d[5] === 1) return d[18]! | (d[19]! << 8);
  if (d[5] === 2) return (d[18]! << 8) | d[19]!;
  return null;
}

/**
 * Refuse binaries built for another CPU than the ramdisk's: magiskinit replaces `/init`, so a mismatch (an ARM
 * magiskinit on an AArch64 ramdisk, or the other way round) gives an image that can't start. Compared only when
 * both are ELF: a `/init` that is a symlink, absent, or not ELF has no machine to compare.
 */
function checkAbi(r: Ramdisk, magiskinit: Uint8Array): void {
  const init = r.get('init');
  if (!init || !isRegular(init)) return;
  const want = elfMachine(init.data), got = elfMachine(magiskinit);
  if (want === null || got === null || want === got) return;
  throw new Error(
    `Magisk ABI mismatch: this boot image's /init is ${machineName(want)}, but magiskinit is ${machineName(got)}. ` +
    'The patched image would not boot, so it is refused: patch with the Magisk ABI that matches the device ' +
    `(${want === 0xb7 ? 'arm64-v8a' : want === 0x28 ? 'armeabi-v7a' : 'its own'}).`,
  );
}

export async function sha1Hex(d: Uint8Array): Promise<string> {
  const h = new Uint8Array(await crypto.subtle.digest('SHA-1', d as Uint8Array<ArrayBuffer>));
  return [...h].map((x) => x.toString(16).padStart(2, '0')).join('');
}

export async function patchWith(input: PatchImageInput, comp: Compressor): Promise<PatchResult> {
  const log: string[] = [];
  const { boot, compression, ramdisk } = openBoot(input.boot, comp, input.headerVersion);
  log.push(`boot image: page ${boot.pageSize}, ${compression} ramdisk, ${boot.avb ? 'AVB footer' : 'no AVB footer'}`);

  const state = ramdiskState(ramdisk);
  if (state === 'other-root') throw new Error('This boot image was rooted by another tool: restore the stock boot image first.');
  if (state === 'magisk' && !ramdisk.has(CONFIG)) {
    throw new Error('This boot image has an old Magisk without .backup/.magisk: restore the stock boot image first.');
  }
  if (hasBytes(boot.dtb, '/system_root\0')) throw new Error("This boot image's DTB was patched by old Magisk versions (/system_root).");
  if (hasBytes(boot.dtb, 'skip_initramfs')) throw new Error('This boot image\'s DTB has skip_initramfs, which Kiln does not patch.');

  const wasMagisk = state === 'magisk';
  let sha1 = await sha1Hex(input.boot);
  let preinit = input.preinitDevice ?? 'cache';
  if (wasMagisk) {
    const old = restore(ramdisk, comp);
    sha1 = configValue(old, 'SHA1');
    preinit = configValue(old, 'PREINITDEVICE');
    log.push('restored the stock ramdisk from the earlier Magisk patch');
  }
  checkAbi(ramdisk, input.magisk.magiskinit);

  const original: Ramdisk = new Map(ramdisk);
  ramdisk.set('init', entry(S_IFREG, 0o750, input.magisk.magiskinit));
  ramdisk.set('overlay.d', entry(S_IFDIR, 0o750));
  ramdisk.set('overlay.d/sbin', entry(S_IFDIR, 0o750));
  ramdisk.set('overlay.d/sbin/magisk.xz', entry(S_IFREG, 0o644, comp.xz(input.magisk.magisk, 4096)));
  ramdisk.set('overlay.d/sbin/init-ld.xz', entry(S_IFREG, 0o644, comp.xz(input.magisk.initLd, 4096)));
  backup(original, ramdisk, comp);

  const magiskConfig = [
    'KEEPVERITY=true', 'KEEPFORCEENCRYPT=true', 'RECOVERYMODE=false', 'VENDORBOOT=false',
    ...(preinit ? [`PREINITDEVICE=${preinit}`] : []),
    ...(sha1 ? [`SHA1=${sha1}`] : []),
  ].map((l) => `${l}\n`).join('');
  ramdisk.set(CONFIG, entry(S_IFREG, 0, enc.encode(magiskConfig)));

  // A boot image patched before still carries the overlay files added then: Magisk's restore only undoes
  // its own changes. Drop every overlay.d entry but Magisk's, so a re-patch equals a patch of stock.
  for (const name of [...ramdisk.keys()]) {
    if (name.startsWith('overlay.d/') && !MAGISK_OVERLAY.has(name)) ramdisk.delete(name);
  }
  for (const f of input.overlay) {
    ramdisk.set(f.path.split('/').filter(Boolean).join('/'), entry(S_IFREG, f.mode, f.data));
  }
  log.push(`added Magisk and ${input.overlay.length} overlay files`);

  const cpio = writeCpio(ramdisk);
  const packed = compression === 'gzip' ? comp.gzip(cpio) : compression === 'xz' ? comp.xz(cpio) : cpio;
  const image = await repackBootImage(boot, packed);
  log.push(`ramdisk ${boot.ramdisk.length} -> ${packed.length} bytes`);
  return { image, wasMagisk, magiskConfig, log };
}

export interface OverlayRamdiskInput {
  magisk: MagiskBinaries;
  overlay: OverlayFile[];
  /** Symlink target backed up to `.backup/init` (e.g. `'/system/bin/init'` on Android 10 2SI). */
  initSymlinkTarget: string;
  /** PREINITDEVICE written to `.backup/.magisk`. Default `'metadata'`. */
  preinitDevice?: string;
}

/**
 * Builds a standalone gzip-compressed second initramfs archive carrying ONLY Magisk's added/replaced entries
 * (`init` = magiskinit, `.backup/init` symlink, `.backup/.rmlist`, `.backup/.magisk`, `overlay.d/sbin/{magisk,init-ld}.xz`)
 * plus the caller's `overlay` files. When concatenated after a stock gzip initramfs (with NUL padding between them),
 * Linux `init/initramfs.c` (`unpack_to_rootfs` + `clean_path`) unpacks both into one rootfs matching `patchWith`.
 */
export function buildMagiskOverlayRamdiskWith(input: OverlayRamdiskInput, comp: Compressor): Uint8Array {
  const preinit = input.preinitDevice ?? 'metadata';
  const ramdisk: Ramdisk = new Map();
  ramdisk.set('init', entry(S_IFREG, 0o750, input.magisk.magiskinit));
  ramdisk.set(BACKUP, entry(S_IFDIR, 0));
  ramdisk.set(`${BACKUP}/init`, entry(S_IFLNK, 0o777, enc.encode(input.initSymlinkTarget)));
  const added = sortedNames(['overlay.d', 'overlay.d/sbin', 'overlay.d/sbin/magisk.xz', 'overlay.d/sbin/init-ld.xz']);
  ramdisk.set(RMLIST, entry(S_IFREG, 0, enc.encode(added.map((n) => `${n}\0`).join(''))));
  const magiskConfig = [
    'KEEPVERITY=true', 'KEEPFORCEENCRYPT=true', 'RECOVERYMODE=false', 'VENDORBOOT=false',
    ...(preinit ? [`PREINITDEVICE=${preinit}`] : []),
  ].map((l) => `${l}\n`).join('');
  ramdisk.set(CONFIG, entry(S_IFREG, 0, enc.encode(magiskConfig)));
  ramdisk.set('overlay.d', entry(S_IFDIR, 0o750));
  ramdisk.set('overlay.d/sbin', entry(S_IFDIR, 0o750));
  ramdisk.set('overlay.d/sbin/magisk.xz', entry(S_IFREG, 0o644, comp.xz(input.magisk.magisk, 4096)));
  ramdisk.set('overlay.d/sbin/init-ld.xz', entry(S_IFREG, 0o644, comp.xz(input.magisk.initLd, 4096)));
  for (const f of input.overlay) {
    const clean = f.path.split('/').filter(Boolean).join('/');
    // Ensure intermediate parent directories exist in this archive if not already present.
    const parts = clean.split('/');
    for (let i = 1; i < parts.length; i++) {
      const dir = parts.slice(0, i).join('/');
      if (!ramdisk.has(dir)) ramdisk.set(dir, entry(S_IFDIR, 0o750));
    }
    ramdisk.set(clean, entry(S_IFREG, f.mode, f.data));
  }
  return comp.gzip(writeCpio(ramdisk));
}
