// One-boot launcher rescue for the Shelly Wall Display XL: when a first-boot run disabled
// cloud.shelly.stargate before ADB connected and the user ran RockUSB Undo without ADB, stock
// Android boots to FallbackHome ("Shelly Wall Display is starting...") with no enabled HOME app.
// Patching the panel's own clean stock boot image with this minimal Magisk overlay re-enables
// Shelly's apps on sys.boot_completed=1 without touching /data user settings or shellyCloudDeviceKey;
// afterward, normal Undo restores the untouched stock boot image.
import { isMagiskPatched, patchBoot, type OverlayFile, type PatchInput, type PatchResult } from '@glassworks/bootpatch';
import type { RescueCode } from '@glassworks/kiln-core';

const enc = (s: string) => new TextEncoder().encode(s);

export const XL_RESCUE_RC = [
  'service shelly_rescue /system/bin/sh ${MAGISKTMP}/rescue.sh',
  '    user root',
  '    group root system',
  '    seclabel u:r:su:s0',
  '    oneshot',
  '    disabled',
  '',
  'on property:sys.boot_completed=1',
  '    start shelly_rescue',
  '',
].join('\n');

export const XL_RESCUE_SH = [
  '#!/system/bin/sh',
  'pm enable cloud.shelly.stargate >/dev/null 2>&1',
  'pm enable cloud.shelly.placeholder >/dev/null 2>&1',
  "[ -f /data/system/device_owner_2.xml ] && grep -qx '<root />' /data/system/device_owner_2.xml 2>/dev/null && rm -f /data/system/device_owner_2.xml",
  "[ -f /data/system/device_admins.xml ] && grep -qx '<admins />' /data/system/device_admins.xml 2>/dev/null && rm -f /data/system/device_admins.xml",
  'rm -f /data/glassworks/.firstboot-done /data/glassworks/.firstboot-adb-key /data/glassworks/agent/stargate_owner_pending',
  'am force-stop com.android.settings >/dev/null 2>&1',
  'am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1',
  '',
].join('\n');

export function xlRescueOverlay(): OverlayFile[] {
  return [
    { path: 'overlay.d/rescue.rc', mode: 0o644, data: enc(XL_RESCUE_RC) },
    { path: 'overlay.d/sbin/rescue.sh', mode: 0o755, data: enc(XL_RESCUE_SH) },
  ];
}

export interface XlRescueOptions {
  patch?: (input: PatchInput) => Promise<PatchResult>;
  isPatched?: (boot: Uint8Array) => Promise<boolean>;
}

/** Patches a clean stock XL boot image into a one-boot launcher rescue image. Refuses an already-patched boot image. */
export async function xlRescueBoot(boot: Uint8Array, magiskApk: Uint8Array, o: XlRescueOptions = {}): Promise<PatchResult> {
  if (await (o.isPatched ?? isMagiskPatched)(boot)) {
    throw new Error('This panel is not on its original boot image yet. Run Undo → Restore original software first, then try rescue again.');
  }
  return (o.patch ?? patchBoot)({
    boot,
    magiskApk,
    overlay: xlRescueOverlay(),
    abi: 'arm64-v8a',
    preinitDevice: 'cache',
  });
}

export const XL_RESCUE: RescueCode = {
  assets: ['magisk'],
  async patchBoot(boot, asset, log) {
    const res = await xlRescueBoot(boot, await asset('magisk'));
    res.log.forEach(log);
    return res.image;
  },
};
