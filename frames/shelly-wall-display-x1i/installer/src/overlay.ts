// The files the Wall Display X1i's boot patch adds to the ramdisk after Magisk's own patch.
import { FRAME_AGENT_OVERLAY, frameAgentOverlay, zipEntries, type OverlayFile } from '@glassworks/bootpatch';

export const X1I_OVERLAY = {
  rc: FRAME_AGENT_OVERLAY.rc,
  frameSh: FRAME_AGENT_OVERLAY.frameSh,
  shellyStargateLibSh: `${FRAME_AGENT_OVERLAY.sbin}/glassworks_shelly_stargate_lib.sh`,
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
  rro: FRAME_AGENT_OVERLAY.sbin,
} as const;

export const X1I_RROS = ['hotspot-name', 'boot-strings'] as const;
export type X1iRro = (typeof X1I_RROS)[number];

export interface X1iOverlayInputs {
  rc: Uint8Array;
  frameSh: Uint8Array;
  shellyStargateLibSh: Uint8Array;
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
  rros?: Partial<Record<X1iRro, Uint8Array>>;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);
const isArm64Elf = (b: Uint8Array): boolean => {
  if (b.length < 20 || text(b.subarray(1, 4)) !== 'ELF') return false;
  const lo = b[18];
  const hi = b[19];
  return lo !== undefined && hi !== undefined && (lo | (hi << 8)) === EM_AARCH64;
};

export function x1iOverlay(i: X1iOverlayInputs): OverlayFile[] {
  if (!/^\s*service\s/m.test(text(i.rc))) throw new Error('glassworks.rc declares no service');
  if (!/^FRAME_ID=/m.test(text(i.frameSh))) throw new Error('glassworks_frame.sh declares no FRAME_ID');
  if (!i.shellyStargateLibSh.length) throw new Error('shelly_stargate_lib.sh is empty');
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
  const extra: OverlayFile[] = [
    { path: X1I_OVERLAY.shellyStargateLibSh, mode: 0o644, data: i.shellyStargateLibSh },
  ];
  for (const name of X1I_RROS) {
    const apk = i.rros?.[name];
    if (!apk) continue;
    if (![...zipEntries(apk).keys()].includes('AndroidManifest.xml')) throw new Error(`${name}.apk has no AndroidManifest.xml`);
    extra.push({ path: `${X1I_OVERLAY.rro}/${name}.apk`, mode: 0o644, data: apk });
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
