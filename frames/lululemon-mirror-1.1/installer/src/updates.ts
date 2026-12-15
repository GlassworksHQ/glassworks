// Silent updates on Mirror 1.1: checks sys.glassworks.update.version over adb.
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
