// The on-device page (issue 403 part 3, issue 621) without React: which screen comes first, which build and APK fit, and the
// release each line has. OnDevicePage.tsx draws it; facts.ts reads the browser.
import { REFRACT, releaseFileUrl, type OnDevice } from '@glassworks/kiln-core';
import type { FrameDesign } from '@glassworks/frame-card';
import type { LatestRelease } from '../../app/api/release/[frame]/latest/route';
import type { RailStep } from '../../wizard/state';
import { kilnText as t } from '../../i18n/kiln';

/** Device, Get the app, Set up; `kiln` is Set up's optional finish over USB; `elsewhere`, `too-old` stop at Device. */
export type TabletScreen = 'device' | 'get' | 'setup' | 'kiln' | 'elsewhere' | 'too-old';

/** A release line, as Refract serves it (a frame's installer.json `releases`). */
export type Line = string;
export type Abi = 'arm64-v8a' | 'armeabi-v7a';

export type Release =
  | { state: 'loading' }
  | { state: 'none' }
  | { state: 'error'; why: string }
  | ({ state: 'out' } & LatestRelease);

/** Android's Settings, opened from a link. Read on a tablet with real taps (issue 403, 2026-11-16): these two open. */
export const SETTINGS_LINKS = {
  about: 'intent:#Intent;action=android.settings.DEVICE_INFO_SETTINGS;end',
  settings: 'intent:#Intent;action=android.settings.SETTINGS;end',
} as const;

export function firstScreen(on: OnDevice): TabletScreen {
  if (!on.android) return 'elsewhere';
  return on.app === 'too-old' ? 'too-old' : 'device';
}

/** The legacy build only where the version says 6 or 7; where it's hidden the page offers both, Android 8+ first. */
export const buildFor = (on: OnDevice): 'generic' | 'legacy' => (on.app === 'legacy' ? 'legacy' : 'generic');

/**
 * The ABI and whether Kiln knows it: what the browser says it runs as (OnDevice `bits`), else a tested model's one ABI,
 * else 64-bit, unsure: the Get screen then offers both builds (issue 700).
 */
export function abiFor(on: OnDevice, frames: readonly FrameDesign[]): { abi: Abi; sure: boolean } {
  if (on.bits) return { abi: on.bits === 64 ? 'arm64-v8a' : 'armeabi-v7a', sure: true };
  const abis = frames.find((f) => f.id === on.identified.model?.frame)?.abis;
  if (abis?.length === 1 && (abis[0] === 'arm64-v8a' || abis[0] === 'armeabi-v7a')) return { abi: abis[0], sure: true };
  return { abi: 'arm64-v8a', sure: false };
}

/** Where Kiln downloads Glassworks' release files: Refract, or the Worker NEXT_PUBLIC_KILN_PROXY names at build time. */
export const RELEASE_FILES = process.env.NEXT_PUBLIC_KILN_PROXY || REFRACT;

/**
 * The download link for `abi` from a line's latest release, through Refract (it admits the line's files by
 * kiln/workers/refract/releases.json); undefined before a release. No `abi`: a line with one APK per release, its name
 * without one, and only while the release has exactly that one.
 */
export function download(r: Release, abi?: Abi): { href: string; name: string; version: string } | undefined {
  if (r.state !== 'out') return undefined;
  const apks = r.assets.filter((n) => n.endsWith(`-${r.version}.apk`));
  const name = abi ? apks.find((n) => n.endsWith(`-${abi}-${r.version}.apk`)) : apks.length === 1 ? apks[0] : undefined;
  if (!name) return undefined;
  return { href: releaseFileUrl(RELEASE_FILES, r.tag, name), name, version: r.version };
}

export const RELEASE_STALL_MS = 30_000;

/** Keep the deadline active through the JSON body, even if the server already sent headers. */
export async function loadRelease(line: Line, get: typeof fetch = fetch, stallMs = RELEASE_STALL_MS): Promise<Release> {
  const controller = new AbortController();
  const timer = setTimeout(() => { controller.abort(); }, stallMs);
  try {
    // Main Kiln's /api/release route holds RELEASE_GITHUB_TOKEN; same-origin beta previews share it directly.
    const r = await get(`/api/release/${line}/latest`, { signal: controller.signal });
    if (!r.ok) return { state: 'error', why: t('onDevice.release.status', { status: String(r.status) }) };
    const { release } = (await r.json()) as { release: LatestRelease | null };
    return release ? { state: 'out', ...release } : { state: 'none' };
  } catch (e) {
    if (controller.signal.aborted) return { state: 'error', why: `the release server stopped responding after ${stallMs / 1000} seconds` };
    return { state: 'error', why: e instanceof Error ? e.message : String(e) };
  } finally {
    clearTimeout(timer);
  }
}

const names = () => [t('usb.rail.device'), t('onDevice.rail.get'), t('wizard.rail.setUp')];
const AT: Record<TabletScreen, number> = { device: 0, elsewhere: 0, 'too-old': 0, get: 1, setup: 2, kiln: 2 };

export function rail(screen: TabletScreen): RailStep[] {
  const at = AT[screen];
  return names().map((name, i) => ({ name, mark: i < at ? 'done' : i > at ? 'todo' : screen === 'too-old' ? 'bad' : 'now' }));
}

