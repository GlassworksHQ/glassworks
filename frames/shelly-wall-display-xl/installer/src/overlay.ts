// The files the Wall Display XL's boot patch adds to the ramdisk after Magisk's own patch. Core
// frame-agent/ entries come from frameAgentOverlay(); this module adds XL-specific pre-flight checks
// (arm64 busybox ELF, script headers) and runtime resource overlays.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, zipEntries, type OverlayFile } from '@glassworks/bootpatch';

/** Where each file lands in the patched ramdisk. Magisk copies overlay.d/sbin/ to its tmpfs at boot. */
export const XL_OVERLAY = {
  rc: FRAME_AGENT_OVERLAY.rc,
  frameSh: FRAME_AGENT_OVERLAY.frameSh,
  loaderSh: FRAME_AGENT_OVERLAY.loaderSh,
  agentLibSh: FRAME_AGENT_OVERLAY.agentLibSh,
  agentSh: FRAME_AGENT_OVERLAY.agentSh,
  updateSh: FRAME_AGENT_OVERLAY.updateSh,
  firstbootSh: FRAME_AGENT_OVERLAY.firstbootSh,
  magiskBusybox: FRAME_AGENT_OVERLAY.magiskBusybox,
  verify: FRAME_AGENT_OVERLAY.verify,
  bundleKeys: FRAME_AGENT_OVERLAY.bundleKeys,
  adbKeys: FRAME_AGENT_OVERLAY.adbKeys,
  bootAnimation: FRAME_AGENT_OVERLAY.bootAnimation,
  /** Android 11 runtime resource overlays, staged by glassworks_agent.sh from $BOOT into its Magisk overlay module. */
  rro: FRAME_AGENT_OVERLAY.sbin,
} as const;

/** The runtime resource overlays the boot image may carry, by file name under `XL_OVERLAY.rro`. */
export const XL_RROS = ['hotspot-name', 'boot-strings'] as const;
export type XlRro = (typeof XL_RROS)[number];

export interface XlOverlayInputs {
  /** The init services (frames/shelly-wall-display-xl/tools/root/glassworks.rc). */
  rc: Uint8Array;
  /** The frame config (frames/shelly-wall-display-xl/tools/root/glassworks_frame.sh). */
  frameSh: Uint8Array;
  /** The shared frame loader (frame-agent/glassworks_loader.sh). */
  loaderSh: Uint8Array;
  /** The shared frame agent library (frame-agent/glassworks_agent_lib.sh). */
  agentLibSh: Uint8Array;
  /** The frame agent (frames/shelly-wall-display-xl/tools/root/glassworks_agent.sh). */
  agentSh: Uint8Array;
  /** The shared silent update service (frame-agent/glassworks_update.sh). */
  updateSh: Uint8Array;
  /** Shared first-boot provisioning (frame-agent/glassworks_firstboot.sh). */
  firstbootSh: Uint8Array;
  /** lib/arm64-v8a/libbusybox.so from the Magisk APK (`magiskBusybox(apk, 'arm64-v8a')`): Magisk loads no module without it. */
  magiskBusybox: Uint8Array;
  /** Static arm64 Ed25519 + SLH-DSA bundle verifier and safe copier (`glassworks_verify-pq-aarch64`). */
  verify: Uint8Array;
  /** Hybrid bundle signing keyring (`frame-agent/glassworks_bundle.keys`). */
  bundleKeys: Uint8Array;
  /** The installer's adb public key line (`QAAAA... name`), authorized before `adbd` starts with `ro.adb.secure=1`. */
  adbKeys?: Uint8Array;
  /** The boot animation (every entry STORED); omit for stock. */
  bootAnimation?: Uint8Array;
  /** Runtime resource overlay APKs, by name; each optional. */
  rros?: Partial<Record<XlRro, Uint8Array>>;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array) => b.length >= 20 && text(b.subarray(1, 4)) === 'ELF' && (b[18]! | (b[19]! << 8)) === EM_AARCH64;

/** The OverlayFile list, in a fixed order. Throws on input the device couldn't use, before any write. */
export function xlOverlay(i: XlOverlayInputs): OverlayFile[] {
  if (!/^\s*service\s/m.test(text(i.rc))) throw new Error('glassworks.rc declares no service');
  if (!/^FRAME_ID=/m.test(text(i.frameSh))) throw new Error('glassworks_frame.sh declares no FRAME_ID');
  if (!i.agentLibSh.length) throw new Error('glassworks_agent_lib.sh is empty');
  for (const [name, sh] of [
    ['glassworks_loader.sh', i.loaderSh],
    ['glassworks_agent.sh', i.agentSh],
    ['glassworks_update.sh', i.updateSh],
    ['glassworks_firstboot.sh', i.firstbootSh],
  ] as const) {
    if (!text(sh.subarray(0, 32)).startsWith('#!')) throw new Error(`${name} is not a script (no #! line)`);
  }
  if (!isArm64Elf(i.magiskBusybox)) {
    throw new Error('the Magisk busybox is not an arm64 ELF (take it from lib/arm64-v8a/)');
  }
  if (!isArm64Elf(i.verify)) {
    throw new Error('glassworks_verify is not an arm64 ELF (build with frame-agent/verify/build.sh --pq --arch aarch64)');
  }
  const extra: OverlayFile[] = [];
  for (const name of XL_RROS) {
    const apk = i.rros?.[name];
    if (!apk) continue;
    if (![...zipEntries(apk).keys()].includes('AndroidManifest.xml')) throw new Error(`${name}.apk has no AndroidManifest.xml`);
    extra.push({ path: `${XL_OVERLAY.rro}/${name}.apk`, mode: 0o644, data: apk });
  }
  return frameAgentOverlay({
    rc: i.rc,
    frameSh: i.frameSh,
    loaderSh: i.loaderSh,
    agentLibSh: i.agentLibSh,
    agentSh: i.agentSh,
    updateSh: i.updateSh,
    firstbootSh: i.firstbootSh,
    magiskBusybox: i.magiskBusybox,
    verify: i.verify,
    bundleKeys: i.bundleKeys,
    adbKeys: i.adbKeys,
    bootAnimation: i.bootAnimation,
    execMode: 0o755,
    extra,
    bundleTrustPending: 'https://github.com/GlassworksHQ/glassworks/issues/1432',
  });
}
