// The files the NSPanel Pro 120's boot patch adds to the ramdisk after Magisk's own patch. Core frame-agent/ entries
// come from frameAgentOverlay(); this module adds the frame's own pre-flight checks (arm64 busybox ELF, script
// headers) before anything is written, and the hotspot-name overlay the agent puts in its Magisk module.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, zipEntries, type OverlayFile } from '@glassworks/bootpatch';

/** Where each file lands in the patched ramdisk. Magisk copies overlay.d/sbin/ to its tmpfs at boot. */
export const NSPANEL_OVERLAY = {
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
  /** The radio helper (frames/sonoff-nspanel-pro-120/tools/root/glassworks_radio.sh), copied to /dev/glassworks_boot. */
  radioSh: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_radio.sh`,
  /** Static arm64 serial-to-TCP bridge (glassworks_serial_bridge-aarch64), copied to /dev/glassworks_boot. */
  serialBridge: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_serial_bridge`,
  modesSh: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_modes.sh`,
  radioTool: `${FRAME_AGENT_OVERLAY.sbin}/radio-tool`,
  otbrAgent: `${FRAME_AGENT_OVERLAY.sbin}/otbr-agent`,
  otCtl: `${FRAME_AGENT_OVERLAY.sbin}/ot-ctl`,
  rcp: `${FRAME_AGENT_OVERLAY.sbin}/rcp.gbl`,
  router: `${FRAME_AGENT_OVERLAY.sbin}/router.gbl`,
  /** The hotspot-name overlay (tools/root/overlays), copied to /dev/glassworks_boot by glassworks.rc for the agent. */
  hotspotName: `${FRAME_AGENT_OVERLAY.sbin}/hotspot-name.apk`,
} as const;

export interface NspanelOverlayInputs {
  /** The init services (frames/sonoff-nspanel-pro-120/tools/root/glassworks.rc). */
  rc: Uint8Array;
  /** The frame config (frames/sonoff-nspanel-pro-120/tools/root/glassworks_frame.sh). */
  frameSh: Uint8Array;
  /** The shared frame loader (frame-agent/glassworks_loader.sh). */
  loaderSh: Uint8Array;
  /** The shared frame agent library (frame-agent/glassworks_agent_lib.sh). */
  agentLibSh: Uint8Array;
  /** The frame agent (frames/sonoff-nspanel-pro-120/tools/root/glassworks_agent.sh). */
  agentSh: Uint8Array;
  /** The Zigbee coordinator mode helper (frames/sonoff-nspanel-pro-120/tools/root/glassworks_radio.sh, staged as `ns-radio-sh`). */
  radioSh: Uint8Array;
  /** Static arm64 serial-to-TCP bridge (`glassworks_serial_bridge-aarch64`, staged as `ns-serial-bridge`). */
  serialBridge: Uint8Array;
  modesSh: Uint8Array;
  radioTool: Uint8Array;
  otbrAgent: Uint8Array;
  otCtl: Uint8Array;
  rcp: Uint8Array;
  router: Uint8Array;
  /** The shared silent update service (frame-agent/glassworks_update.sh). */
  updateSh: Uint8Array;
  /** The frame's first boot (frames/sonoff-nspanel-pro-120/tools/root/glassworks_firstboot.sh, staged as `ns-firstboot-sh`). */
  firstbootSh: Uint8Array;
  /** lib/arm64-v8a/libbusybox.so from the Magisk APK (`magiskBusybox(apk, 'arm64-v8a')`): Magisk loads no module without it. */
  magiskBusybox: Uint8Array;
  /** Static arm64 Ed25519 + SLH-DSA bundle verifier and safe copier (`glassworks_verify-pq-aarch64`, the Wall Display XL's). */
  verify: Uint8Array;
  /** Hybrid bundle signing keyring (`frame-agent/glassworks_bundle.keys`). */
  bundleKeys: Uint8Array;
  /** The installer's adb public key line (`QAAAA... name`), authorized before `adbd` starts with `ro.adb.secure=1`. */
  adbKeys?: Uint8Array;
  /** The boot animation (every entry STORED); omit for stock. */
  bootAnimation?: Uint8Array;
  /** The hotspot-name overlay APK (`ns-rro-hotspot-name`); omit for Android's own AndroidShare_NNNN. */
  hotspotName?: Uint8Array;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array) => b.length >= 20 && text(b.subarray(1, 4)) === 'ELF' && (b[18]! | (b[19]! << 8)) === EM_AARCH64;

/** The OverlayFile list, in a fixed order. Throws on input the panel couldn't use, before any write. */
export function nspanelOverlay(i: NspanelOverlayInputs): OverlayFile[] {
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
  if (!i.modesSh.length) throw new Error('glassworks_modes.sh is empty');
  for (const [name, host] of [['radio-tool', i.radioTool], ['otbr-agent', i.otbrAgent], ['ot-ctl', i.otCtl]] as const) {
    if (!isArm64Elf(host)) throw new Error(`${name} is not an arm64 ELF`);
  }
  if (!i.rcp.length || !i.router.length) throw new Error('Missing NSPanel radio firmware');
  if (!i.bundleKeys.length) throw new Error('glassworks_bundle.keys is empty');
  const extra: OverlayFile[] = [
    { path: NSPANEL_OVERLAY.radioSh, mode: 0o644, data: i.radioSh },
    { path: NSPANEL_OVERLAY.serialBridge, mode: 0o700, data: i.serialBridge },
    { path: NSPANEL_OVERLAY.modesSh, mode: 0o644, data: i.modesSh },
    { path: NSPANEL_OVERLAY.radioTool, mode: 0o700, data: i.radioTool },
    { path: NSPANEL_OVERLAY.otbrAgent, mode: 0o700, data: i.otbrAgent },
    { path: NSPANEL_OVERLAY.otCtl, mode: 0o700, data: i.otCtl },
    { path: NSPANEL_OVERLAY.rcp, mode: 0o600, data: i.rcp },
    { path: NSPANEL_OVERLAY.router, mode: 0o600, data: i.router },
  ];
  if (i.hotspotName) {
    if (![...zipEntries(i.hotspotName).keys()].includes('AndroidManifest.xml')) throw new Error('hotspot-name.apk has no AndroidManifest.xml');
    extra.push({ path: NSPANEL_OVERLAY.hotspotName, mode: 0o644, data: i.hotspotName });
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
