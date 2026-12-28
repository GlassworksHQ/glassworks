// The files the Dahua VTH5341G-W's boot patch adds to the ramdisk after Magisk's own patch.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, type OverlayFile } from '@glassworks/bootpatch';

export const VTH_OVERLAY = {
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
  hotspotName: `${FRAME_AGENT_OVERLAY.sbin}/hotspot-name.apk`,
  bootStrings: `${FRAME_AGENT_OVERLAY.sbin}/boot-strings.apk`,
} as const;

export interface VthOverlayInputs {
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
  hotspotName?: Uint8Array;
  bootStrings?: Uint8Array;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array): boolean => {
  if (b.length < 20 || text(b.subarray(1, 4)) !== 'ELF') return false;
  return new DataView(b.buffer, b.byteOffset, b.byteLength).getUint16(18, true) === EM_AARCH64;
};

export function vthOverlay(i: VthOverlayInputs): OverlayFile[] {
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
  const files = frameAgentOverlay({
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
  });
  if (i.hotspotName?.length) files.push({ path: VTH_OVERLAY.hotspotName, data: i.hotspotName, mode: 0o644 });
  if (i.bootStrings?.length) files.push({ path: VTH_OVERLAY.bootStrings, data: i.bootStrings, mode: 0o644 });
  return files;
}
