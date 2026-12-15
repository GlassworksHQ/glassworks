// Silent updates on the NSPanel Pro 120: whether the boot image's update service is in place, read back over adb under
// the frame loader's names (the prop glassworks.rc sets at boot_completed, a number, 1 or more). As the Wall Display XL.
import type { PanelShell } from '@glassworks/adb';

export const UPDATE_SERVICE_PROP = 'sys.glassworks.update.version';

export type RootUpdates = { state: 'on' | 'missing' } | { state: 'unknown'; detail: string };

export async function readRootUpdates(p: PanelShell, signal?: AbortSignal): Promise<RootUpdates> {
  try {
    const r = await p.run(`getprop ${UPDATE_SERVICE_PROP}`, signal);
    if (r.code !== 0) return { state: 'unknown', detail: `getprop exited ${r.code}` };
    return { state: Number.parseInt(r.out.trim(), 10) >= 1 ? 'on' : 'missing' };
  } catch (e) {
    return { state: 'unknown', detail: (e as Error).message };
  }
}
