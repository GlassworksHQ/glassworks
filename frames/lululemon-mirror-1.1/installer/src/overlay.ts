// The files the Mirror 1.1 boot patch adds to the ramdisk after Magisk's own patch. Core
// frame-agent/ entries come from frameAgentOverlay(); this module enforces Mirror 1.1's
// user-build SELinux requirement (u:r:magisk:s0, never u:r:su:s0), arm64 ELFs, and optional
// Android 10 framework-res RRO.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, zipEntries, type OverlayFile } from '@glassworks/bootpatch';

export const MIRROR11_OVERLAY = {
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
  /** Single Android 10 framework-res RRO (hotspot name + boot strings), staged by glassworks_agent.sh. */
  rro: FRAME_AGENT_OVERLAY.sbin,
} as const;

export const MIRROR11_RROS = ['hotspot-name'] as const;
export type Mirror11Rro = (typeof MIRROR11_RROS)[number];

export interface Mirror11OverlayInputs {
  rc: Uint8Array;
  frameSh: Uint8Array;
  loaderSh: Uint8Array;
  agentLibSh: Uint8Array;
  agentSh: Uint8Array;
  updateSh: Uint8Array;
  firstbootSh: Uint8Array;
  magiskBusybox: Uint8Array;
  verify: Uint8Array;
  bundleKeys: Uint8Array;
  adbKeys?: Uint8Array;
  bootAnimation?: Uint8Array;
  rros?: Partial<Record<Mirror11Rro, Uint8Array>>;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array) => b.length >= 20 && text(b.subarray(1, 4)) === 'ELF' && (b[18]! | (b[19]! << 8)) === EM_AARCH64;

/** Builds the OverlayFile list in fixed order. Throws on any input that would fail on Mirror 1.1. */
export function mirror11Overlay(i: Mirror11OverlayInputs): OverlayFile[] {
  const rcText = text(i.rc);
  if (!/^\s*service\s/m.test(rcText)) throw new Error('glassworks.rc declares no service');
  const activeRcLines = rcText.split(/\r?\n/).filter((l) => !/^\s*#/.test(l)).join('\n');
  if (/\bu:r:su:s0\b/.test(activeRcLines)) {
    throw new Error('glassworks.rc uses u:r:su:s0, which Mirror 1.1 user builds refuse (must use u:r:magisk:s0)');
  }
  if (!/\bu:r:magisk:s0\b/.test(activeRcLines)) {
    throw new Error('glassworks.rc must set seclabel/exec u:r:magisk:s0 for Mirror 1.1');
  }
  if (!/^FRAME_ID=lululemon-mirror-1\.1$/m.test(text(i.frameSh))) {
    throw new Error('glassworks_frame.sh must declare FRAME_ID=lululemon-mirror-1.1');
  }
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
  for (const name of MIRROR11_RROS) {
    const apk = i.rros?.[name];
    if (!apk) continue;
    if (![...zipEntries(apk).keys()].includes('AndroidManifest.xml')) {
      throw new Error(`${name}.apk has no AndroidManifest.xml`);
    }
    extra.push({ path: `${MIRROR11_OVERLAY.rro}/${name}.apk`, mode: 0o644, data: apk });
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
  });
}
