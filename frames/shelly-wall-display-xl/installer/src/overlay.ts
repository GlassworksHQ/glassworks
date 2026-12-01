// The files the Wall Display XL's boot patch adds to the ramdisk after Magisk's own patch. The bytes come from the
// caller (Kiln's staged assets: the frame's root side in frames/shelly-wall-display-xl/tools/root, and Magisk's
// busybox); this module only fixes the paths and modes, and refuses what the device couldn't use. The root side reads
// the same paths (`XL_OVERLAY`), so the two agree on one contract.
import { zipEntries, type OverlayFile } from '@glassworks/bootpatch';

/** Where each file lands in the patched ramdisk. Magisk copies overlay.d/sbin/ to its tmpfs at boot. */
export const XL_OVERLAY = {
  rc: 'overlay.d/glassworks.rc',
  agentSh: 'overlay.d/sbin/glassworks_agent.sh',
  updateSh: 'overlay.d/sbin/glassworks_update.sh',
  magiskBusybox: 'overlay.d/sbin/magisk-busybox',
  bootAnimation: 'overlay.d/sbin/glassworks_bootanimation.zip',
  /** Android 11 runtime resource overlays, which the rc mounts over /product/overlay at boot. */
  rro: 'overlay.d/sbin/glassworks_overlay',
} as const;

/** The runtime resource overlays the boot image may carry, by file name under `XL_OVERLAY.rro`. */
export const XL_RROS = ['hotspot-name', 'boot-strings'] as const;
export type XlRro = (typeof XL_RROS)[number];

export interface XlOverlayInputs {
  /** The init services (frames/shelly-wall-display-xl/tools/root/glassworks.rc). */
  rc: Uint8Array;
  /** The frame agent (glassworks_agent.sh). */
  agentSh: Uint8Array;
  /** The silent update service (glassworks_update.sh). */
  updateSh: Uint8Array;
  /** lib/arm64-v8a/libbusybox.so from the Magisk APK (`magiskBusybox(apk, 'arm64-v8a')`): Magisk loads no module without it. */
  magiskBusybox: Uint8Array;
  /** The boot animation (every entry STORED); omit for stock. */
  bootAnimation?: Uint8Array;
  /** Runtime resource overlay APKs, by name; each optional. */
  rros?: Partial<Record<XlRro, Uint8Array>>;
}

const EM_AARCH64 = 0xb7;
const text = (b: Uint8Array) => new TextDecoder().decode(b);

/** The OverlayFile list, in a fixed order. Throws on input the device couldn't use, before any write. */
export function xlOverlay(i: XlOverlayInputs): OverlayFile[] {
  if (!/^\s*service\s/m.test(text(i.rc))) throw new Error('glassworks.rc declares no service');
  for (const [name, sh] of [['glassworks_agent.sh', i.agentSh], ['glassworks_update.sh', i.updateSh]] as const) {
    if (!text(sh.subarray(0, 32)).startsWith('#!')) throw new Error(`${name} is not a script (no #! line)`);
  }
  const bb = i.magiskBusybox;
  if (bb.length < 20 || text(bb.subarray(1, 4)) !== 'ELF' || (bb[18]! | (bb[19]! << 8)) !== EM_AARCH64) {
    throw new Error('the Magisk busybox is not an arm64 ELF (take it from lib/arm64-v8a/)');
  }
  const files: OverlayFile[] = [
    { path: XL_OVERLAY.rc, mode: 0o644, data: i.rc },
    { path: XL_OVERLAY.agentSh, mode: 0o700, data: i.agentSh },
    { path: XL_OVERLAY.updateSh, mode: 0o700, data: i.updateSh },
    { path: XL_OVERLAY.magiskBusybox, mode: 0o700, data: i.magiskBusybox },
  ];
  if (i.bootAnimation) {
    const bad = [...zipEntries(i.bootAnimation).values()].filter((e) => e.method !== 0).map((e) => e.name);
    if (bad.length) throw new Error(`bootanimation.zip entries must be STORED, not compressed: ${bad.slice(0, 3).join(', ')}`);
    files.push({ path: XL_OVERLAY.bootAnimation, mode: 0o644, data: i.bootAnimation });
  }
  for (const name of XL_RROS) {
    const apk = i.rros?.[name];
    if (!apk) continue;
    if (![...zipEntries(apk).keys()].includes('AndroidManifest.xml')) throw new Error(`${name}.apk has no AndroidManifest.xml`);
    files.push({ path: `${XL_OVERLAY.rro}/${name}.apk`, mode: 0o644, data: apk });
  }
  return files;
}
