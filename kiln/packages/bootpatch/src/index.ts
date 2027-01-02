// SPDX-License-Identifier: MIT
// Copyright (c) 2026 aguilaair
// Written clean-room from docs/research/kiln-cleanroom/bootpatch-spec.md ("Public API to keep").
//
// Kiln's boot image patcher: the reference CLI's Magisk patch (patch-boot-magisk.sh), byte for byte, plus the
// partition edits around it (vbmeta flags, boot logo, Rockchip resource splashes). The files a frame adds to the ramdisk are its own
// (frames/<id>/installer), passed in as `overlay`.

import { type MagiskAbi, type MagiskBinaries, extractMagiskBusybox, extractMagiskPayload } from './apk';
import { loadCompressor } from './compress';
import {
  type OverlayFile,
  type OverlayRamdiskInput,
  type PatchImageInput,
  type PatchResult,
  buildMagiskOverlayRamdiskWith,
  openBoot,
  patchWith,
  ramdiskState,
} from './patch';

export type { OverlayFile, OverlayRamdiskInput, PatchImageInput, PatchResult };
export { buildMagiskOverlayRamdiskWith };
export { S_IFDIR, S_IFLNK, S_IFMT, S_IFREG, readCpio, type CpioEntry, type Ramdisk } from './ramdisk';
export { vbmetaFlags, withVbmetaFlags } from './vbmeta';
export { readBootlogo, replaceBootlogo } from './bootlogo';
export {
  type BmpInfo, type Rsce, type RsceEntry, RSCE_LOGOS, bootSecond, checkSplashBmp, isRsce, parseRsce, readBootRsce,
  replaceBootRsceEntries, replaceBootRsceLogos, replaceBootSecond, replaceRsceEntries, rsceHashMismatches,
} from './rsce';
export { loadCompressor } from './compress';
export { RAMDISK_LIMITS, inspectBoot, kernelConfig, leftoverOf, readBootHeader, unpackRamdisk, type BootHeader, type BootLook, type Leftover, type UnpackLimits } from './inspect';
export { bootKernelLine, compareBootImages, formatOsVersion, isWholeBootImage, type BootCompareResult, type BootDiff, type KernelLine } from './compare';
export { zipEntries, type ZipEntry, type MagiskBinaries, type MagiskAbi } from './apk';
export { FRAME_AGENT_OVERLAY, frameAgentOverlay, type FrameAgentOverlayInputs } from './frame-agent';

export interface PatchInput {
  boot: Uint8Array;
  /** Expected boot header. Defaults to v1 or v2; pass 0 for legacy v0. */
  headerVersion?: 0 | 1 | 2;
  /** The Magisk v31.1 APK; the binaries are taken out of it. */
  magiskApk: Uint8Array;
  overlay: OverlayFile[];
  preinitDevice?: string;
  /** Which `lib/<abi>/` of the APK the binaries come from. Default `armeabi-v7a`. It must match the ramdisk's `/init`. */
  abi?: MagiskAbi;
}

/** Patch a stock or Magisk-patched boot image with Magisk's binaries and Kiln's overlay files. */
export async function patchBootImage(input: PatchImageInput): Promise<PatchResult> {
  return patchWith(input, await loadCompressor());
}

/** `patchBootImage`, with the binaries taken out of the Magisk APK. */
export async function patchBoot(input: PatchInput): Promise<PatchResult> {
  const comp = await loadCompressor();
  const { magiskinit, magisk, initLd } = await extractMagiskPayload(input.magiskApk, comp, input.abi);
  const binaries: MagiskBinaries = { magiskinit, magisk, initLd };
  return patchWith({ boot: input.boot, headerVersion: input.headerVersion, magisk: binaries, overlay: input.overlay, preinitDevice: input.preinitDevice }, comp);
}

export interface MagiskOverlayRamdiskApkInput {
  magiskApk: Uint8Array;
  overlay: OverlayFile[];
  initSymlinkTarget: string;
  preinitDevice?: string;
  abi?: MagiskAbi;
}

/** Builds a standalone gzipped Magisk + overlay second initramfs archive directly from the pinned Magisk APK. */
export async function buildMagiskOverlayRamdisk(input: MagiskOverlayRamdiskApkInput): Promise<Uint8Array> {
  const comp = await loadCompressor();
  const { magiskinit, magisk, initLd } = await extractMagiskPayload(input.magiskApk, comp, input.abi);
  return buildMagiskOverlayRamdiskWith(
    {
      magisk: { magiskinit, magisk, initLd },
      overlay: input.overlay,
      initSymlinkTarget: input.initSymlinkTarget,
      preinitDevice: input.preinitDevice,
    },
    comp,
  );
}

/**
 * Magisk's own busybox from the Magisk APK (the same one `patchBoot` takes), for a frame's overlay (Magisk loads no
 * module without it). `abi` defaults to `armeabi-v7a`; pass the one the frame patches with.
 */
export async function magiskBusybox(magiskApk: Uint8Array, abi?: MagiskAbi): Promise<Uint8Array> {
  return extractMagiskBusybox(magiskApk, await loadCompressor(), abi);
}

/** True when the image's ramdisk has been patched by Magisk. */
export async function isMagiskPatched(boot: Uint8Array, headerVersion?: 0 | 1 | 2): Promise<boolean> {
  return ramdiskState(openBoot(boot, await loadCompressor(), headerVersion).ramdisk) === 'magisk';
}
