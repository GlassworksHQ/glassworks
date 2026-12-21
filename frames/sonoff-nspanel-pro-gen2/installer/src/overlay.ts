// The files the SONOFF NSPanel Pro (Gen 2)'s boot patch adds to the ramdisk after Magisk's own patch.
// Matches frames/sonoff-nspanel-pro-gen2/tools/root/frame-bundle.sh.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, zipEntries, type OverlayFile } from '@glassworks/bootpatch';

export const GEN2_OVERLAY = {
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
  /** The radio helper (frames/sonoff-nspanel-pro-120/tools/root/glassworks_radio.sh, staged as `ns-radio-sh`). */
  radioSh: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_radio.sh`,
  /** Static arm64 serial-to-TCP bridge (`glassworks_serial_bridge-aarch64`, staged as `ns-serial-bridge`). */
  serialBridge: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_serial_bridge`,
  rro: FRAME_AGENT_OVERLAY.sbin,
} as const;

export const GEN2_RROS = ['hotspot-name', 'boot-strings'] as const;
export type Gen2Rro = (typeof GEN2_RROS)[number];

export interface Gen2OverlayInputs {
  rc: Uint8Array;
  frameSh: Uint8Array;
  loaderSh: Uint8Array;
  agentLibSh: Uint8Array;
  agentSh: Uint8Array;
  radioSh: Uint8Array;
  serialBridge: Uint8Array;
  updateSh: Uint8Array;
  firstbootSh: Uint8Array;
  magiskBusybox: Uint8Array;
  verify: Uint8Array;
  bundleKeys: Uint8Array;
  adbKeys?: Uint8Array;
  bootAnimation?: Uint8Array;
  rros?: Partial<Record<Gen2Rro, Uint8Array>>;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array): boolean => {
  if (b.length < 20 || text(b.subarray(1, 4)) !== 'ELF') return false;
  const lo = b[18];
  const hi = b[19];
  return lo !== undefined && hi !== undefined && (lo | (hi << 8)) === EM_AARCH64;
};

export function gen2Overlay(i: Gen2OverlayInputs): OverlayFile[] {
  if (!/^\s*service\s/m.test(text(i.rc))) throw new Error('glassworks.rc declares no service');
  if (!/^FRAME_ID=/m.test(text(i.frameSh))) throw new Error('glassworks_frame.sh declares no FRAME_ID');
  if (!i.agentLibSh.length) throw new Error('glassworks_agent_lib.sh is empty');
  if (!i.radioSh.length) throw new Error('glassworks_radio.sh is empty');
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
  if (!isArm64Elf(i.serialBridge)) {
    throw new Error('glassworks_serial_bridge is not an arm64 ELF (build with frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh --arch aarch64)');
  }
  if (!i.bundleKeys.length) throw new Error('glassworks_bundle.keys is empty');
  const extra: OverlayFile[] = [
    { path: GEN2_OVERLAY.radioSh, mode: 0o644, data: i.radioSh },
    { path: GEN2_OVERLAY.serialBridge, mode: 0o700, data: i.serialBridge },
  ];
  for (const name of GEN2_RROS) {
    const apk = i.rros?.[name];
    if (!apk) continue;
    if (![...zipEntries(apk).keys()].includes('AndroidManifest.xml')) throw new Error(`${name}.apk has no AndroidManifest.xml`);
    extra.push({ path: `${GEN2_OVERLAY.rro}/${name}.apk`, mode: 0o644, data: apk });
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
