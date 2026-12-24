// SPDX-License-Identifier: MIT
// Copyright (c) 2026 aguilaair
//
// Shared boot-image overlay layout and pre-flight validation for rooted frames that use frame-agent/
// (frame-agent/README.md). Each frame's installer builds on frameAgentOverlay() and appends only its
// board-specific files (radio binaries, extra service slots, runtime resource overlays).

import { zipEntries } from './apk';
import type { OverlayFile } from './patch';

/** Canonical overlay.d paths for every rooted frame using frame-agent/. */
export const FRAME_AGENT_OVERLAY = {
  rc: 'overlay.d/glassworks.rc',
  sbin: 'overlay.d/sbin',
  frameSh: 'overlay.d/sbin/glassworks_frame.sh',
  loaderSh: 'overlay.d/sbin/glassworks_loader.sh',
  verify: 'overlay.d/sbin/glassworks_verify',
  bundlePub: 'overlay.d/sbin/glassworks_bundle.pub',
  bundleKeys: 'overlay.d/sbin/glassworks_bundle.keys',
  adbKeys: 'overlay.d/sbin/glassworks_adb_keys',
  agentLibSh: 'overlay.d/sbin/glassworks_agent_lib.sh',
  agentSh: 'overlay.d/sbin/glassworks_agent.sh',
  firstbootSh: 'overlay.d/sbin/glassworks_firstboot.sh',
  updateSh: 'overlay.d/sbin/glassworks_update.sh',
  magiskBusybox: 'overlay.d/sbin/magisk-busybox',
  bootAnimation: 'overlay.d/sbin/glassworks_bootanimation.zip',
} as const;

export interface FrameAgentOverlayInputs {
  /** Init service slot declarations (frames/<id>/tools/root/glassworks.rc). */
  rc: Uint8Array;
  /** Per-frame configuration (frames/<id>/tools/root/glassworks_frame.sh). */
  frameSh: Uint8Array;
  /** Shared frame bundle loader (frame-agent/glassworks_loader.sh). */
  loaderSh: Uint8Array;
  /** Shared agent library (frame-agent/glassworks_agent_lib.sh). */
  agentLibSh: Uint8Array;
  /** Per-frame agent entrypoint (glassworks_agent.sh). */
  agentSh: Uint8Array;
  /** Shared silent APK updater (frame-agent/glassworks_update.sh). */
  updateSh: Uint8Array;
  /** Shared first-boot provisioning (frame-agent/glassworks_firstboot.sh). */
  firstbootSh: Uint8Array;
  /** Magisk's busybox binary from the official Magisk APK (`magiskBusybox(apk, abi)`). */
  magiskBusybox: Uint8Array;
  /** Static safe-copy + signature verifier (frame-agent/verify/build.sh; the --pq build with bundleKeys); omit on frames without it. */
  verify?: Uint8Array;
  /** Bundle signing public key (64 lowercase hex chars); omit on frames without signed bundles. */
  bundlePub?: Uint8Array;
  /**
   * The hybrid keyring (frame-agent/glassworks_bundle.keys, #1430): 1 to 4 lines of "<ed25519 hex> <slh-dsa hex>".
   * With it the loader takes only bundles signed with both keys of one line, and `verify` must be the --pq build.
   */
  bundleKeys?: Uint8Array;
  /** Installer ADB authorized_keys line(s) starting with `QAAAA`, or empty/omitted. */
  adbKeys?: Uint8Array;
  /** Boot animation zip (all entries STORED); omit for stock. */
  bootAnimation?: Uint8Array;
  /** Additional frame-specific overlay files (radio binaries, extra service slots, RRO APKs). */
  extra?: OverlayFile[];
  /** File mode for executable scripts and binaries (default 0o755; set 0o700 for root-only scripts). */
  execMode?: number;
  /** Emit an empty overlay.d/sbin/glassworks_adb_keys file when adbKeys is empty. */
  alwaysIncludeAdbKeys?: boolean;
  /**
   * The issue that adds `verify` and a key (`bundleKeys` or `bundlePub`), for a frame whose glassworks.rc declares the loader's bundle
   * install service but whose boot image can't check a signature yet. Without both, the loader refuses every
   * bundle and quietly runs the boot copies, so a frame update can never install.
   */
  bundleTrustPending?: string;
}

/** A service that runs `glassworks_loader.sh install`: this boot image takes frame bundles. */
const INSTALLS_BUNDLES = /^service\s+\S+\s+.*\bglassworks_loader\.sh\s+install\b/m;

const text = (b: Uint8Array) => new TextDecoder().decode(b);

/** Build the standard frame-agent OverlayFile list with shared pre-flight validation. */
export function frameAgentOverlay(i: FrameAgentOverlayInputs): OverlayFile[] {
  const exec = i.execMode ?? 0o755;
  if (i.adbKeys?.length && !/^QAAAA/m.test(text(i.adbKeys))) {
    throw new Error('adbKeys does not look like an adb public key (must start with QAAAA)');
  }
  if (i.bundlePub !== undefined && !/^[0-9a-f]{64}$/m.test(text(i.bundlePub))) {
    throw new Error('bundlePub is not a 32-byte hex public key');
  }
  if (i.bundleKeys !== undefined && !/^([0-9a-f]{64} [0-9a-f]{64}\n){1,4}$/.test(text(i.bundleKeys))) {
    throw new Error('bundleKeys is not a keyring: 1 to 4 lines of "<ed25519 hex> <slh-dsa hex>"');
  }
  if (i.bundleKeys !== undefined && i.verify !== undefined && !text(i.verify).includes('--hybrid')) {
    throw new Error('bundleKeys needs the hybrid verifier (frame-agent/verify/build.sh --pq): this one has no --hybrid');
  }
  if (i.verify !== undefined && !i.verify.length) {
    throw new Error('empty verifier');
  }
  if (!i.magiskBusybox.length) {
    throw new Error('empty Magisk busybox');
  }
  const trusted = i.verify !== undefined && (i.bundleKeys !== undefined || i.bundlePub !== undefined);
  if (INSTALLS_BUNDLES.test(text(i.rc)) && !trusted && !i.bundleTrustPending) {
    throw new Error('glassworks.rc installs frame bundles, but there is no verify and key (bundleKeys or bundlePub) to check them with');
  }
  if (trusted && i.bundleTrustPending) {
    throw new Error('bundleTrustPending is set, but verify and a key are both here: drop it');
  }

  const files: OverlayFile[] = [
    { path: FRAME_AGENT_OVERLAY.rc, mode: 0o644, data: i.rc },
    { path: FRAME_AGENT_OVERLAY.frameSh, mode: 0o644, data: i.frameSh },
    { path: FRAME_AGENT_OVERLAY.loaderSh, mode: exec, data: i.loaderSh },
    { path: FRAME_AGENT_OVERLAY.agentLibSh, mode: 0o644, data: i.agentLibSh },
    { path: FRAME_AGENT_OVERLAY.agentSh, mode: exec, data: i.agentSh },
    { path: FRAME_AGENT_OVERLAY.updateSh, mode: exec, data: i.updateSh },
    { path: FRAME_AGENT_OVERLAY.firstbootSh, mode: exec, data: i.firstbootSh },
    { path: FRAME_AGENT_OVERLAY.magiskBusybox, mode: exec, data: i.magiskBusybox },
  ];
  if (i.verify !== undefined) {
    files.push({ path: FRAME_AGENT_OVERLAY.verify, mode: exec, data: i.verify });
  }
  if (i.bundlePub !== undefined) {
    files.push({ path: FRAME_AGENT_OVERLAY.bundlePub, mode: 0o644, data: i.bundlePub });
  }
  if (i.bundleKeys !== undefined) {
    files.push({ path: FRAME_AGENT_OVERLAY.bundleKeys, mode: 0o644, data: i.bundleKeys });
  }
  if (i.adbKeys?.length || (i.alwaysIncludeAdbKeys && i.adbKeys !== undefined)) {
    files.push({ path: FRAME_AGENT_OVERLAY.adbKeys, mode: 0o600, data: i.adbKeys });
  }
  if (i.bootAnimation) {
    if (!i.bootAnimation.length) throw new Error('empty boot animation');
    const bad = [...zipEntries(i.bootAnimation).values()].filter((e) => e.method !== 0).map((e) => e.name);
    if (bad.length) throw new Error(`bootanimation.zip entries must be STORED, not compressed: ${bad.slice(0, 3).join(', ')}`);
    files.push({ path: FRAME_AGENT_OVERLAY.bootAnimation, mode: 0o644, data: i.bootAnimation });
  }
  if (i.extra?.length) files.push(...i.extra);
  return files;
}
