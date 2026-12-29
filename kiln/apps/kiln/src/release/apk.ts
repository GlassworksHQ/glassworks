// Glassworks' APK from its release, for a page that installs it: the newest stable release of the line the page names
// (or its newest X.Y.Z-beta.N while the line has no stable yet; drafts and other tags never count), its APK for one
// ABI, and that APK's .sha256, through Refract (refract.glassworks.dev), which admits this repo's release lines
// (kiln/workers/refract/releases.json). The APK resumes where a connection dropped and waits out Refract's rate limit
// (kiln-core downloadWhole), and nothing is used before its SHA-256 matches the .sha256 the release publishes. Never
// releases/latest: that is another line's.
import { ProxyError, downloadWhole } from '@glassworks/kiln-core';
import { ships, type Support } from '@glassworks/frame-card';
import { download, loadRelease, RELEASE_STALL_MS, type Abi, type Line, type Release } from '../device/onDevice/model';
import { kilnText as t } from '../i18n/kiln';

/** Where a page's APK comes from: the newest release, or a file the tester picks. */
export type ApkFrom = 'release' | 'local';

/**
 * A frame's page is everyone's, its APK from the release, once Kiln's picker lists the frame: frame.json's `status`
 * alpha or later and its `kiln` route (components/Picker.tsx reads the same two fields).
 */
export const installable = (frame: { status: string }) => ships(frame.status as Support) && !!(frame as { kiln?: string }).kiln;

/**
 * Whether a page is on and where its APK comes from: `?apk=release` or `?apk=local` (the test links), the release for
 * everyone once the page is `open`, or a demo where demos run.
 */
export function apkMode(search: string, demosOn: boolean, demos: readonly string[], open: boolean): { on: boolean; apk?: ApkFrom; demo?: string } {
  const q = new URLSearchParams(search);
  const demo = q.get('demo');
  if (demosOn && demo && demos.includes(demo)) return { on: true, demo };
  const apk = q.get('apk');
  if (apk === 'release' || apk === 'local') return { on: true, apk };
  return open ? { on: true, apk: 'release' } : { on: false };
}

/** Which APK a page installs: its release line, and the ABI it downloads (none: the line's one APK, download()). */
export interface ReleaseLine { line: Line; abi?: Abi }

/** A release as the route listed it: its tag, version and files. */
export type ListedRelease = Extract<Release, { state: 'out' }>;

/**
 * The ABI of the release APK for a device: the first of its ABIs (`ro.product.cpu.abilist`, preferred first) that the
 * frame ships (frame.json `abis`). A 64-bit SoC with a 32-bit userspace lists only `armeabi-v7a,armeabi` (a Galaxy
 * Tab A 10.1 on Samsung's Android 8.1, issue 700), so it gets that build. Undefined when the frame ships none of them.
 */
export function apkAbi(deviceAbis: readonly string[], ships: readonly string[]): Abi | undefined {
  return deviceAbis.find((a) => ships.includes(a)) as Abi | undefined;
}

/** Where the release's APK is, from waiting for the first look to checked against its published SHA-256. */
export type ReleaseApk =
  | { state: 'waiting' }
  | { state: 'looking' }
  | { state: 'downloading'; tag: string; version: string; name: string; got: number; size?: number; beta?: boolean }
  | { state: 'ready'; tag: string; version: string; name: string; size: number; sha256: string; beta?: boolean }
  | { state: 'none' }
  | { state: 'error'; why: string };

/** Whether a release APK state is a beta pre-release (only when the line has no stable release yet). */
export const isBetaRelease = (r?: ReleaseApk): boolean =>
  Boolean(r && (r.state === 'downloading' || r.state === 'ready') && r.beta);

/** No published release of the line has an APK for the ABI. */
export class NoRelease extends Error {}

/** How long to wait and how often to resume a dropped connection before offering Try again. */
export interface ReleaseFetch {
  stallMs?: number;
  /** Resumes after a dropped or silent connection; default kiln-core's (5). */
  retries?: number;
  sleep?: (ms: number) => Promise<void>;
  /**
   * Only GitHub's own SHA-256 (Kiln's route, `digests`), never the `.sha256` Refract serves beside the file: a page that
   * writes a device's boot first takes nothing whose bytes and checksum came from one place. Every release has one.
   */
  requireDigest?: boolean;
}

export const releasePage = (tag: string) => `https://github.com/GlassworksHQ/glassworks/releases/tag/${encodeURIComponent(tag)}`;

const hex = (b: ArrayBuffer) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, '0')).join('');

/** A whole-percent step (or each MiB without a size): one screen update, not one per USB-sized chunk. */
const step = (got: number, before: number, size?: number) =>
  size ? Math.floor((got * 100) / size) !== Math.floor((before * 100) / size) : got >> 20 !== before >> 20;

/**
 * The newest release's APK for `of`, its bytes checked against the release's .sha256. Throws NoRelease before the
 * first release (or when the release has no APK for the ABI), and an Error that says what went wrong otherwise,
 * including when Refract stays silent through every resume. `of.from`: that release, as an earlier call listed it, not
 * the newest one now. Returns the release it took the APK from.
 */
export async function releaseApk(of: ReleaseLine & { from?: ListedRelease }, get: typeof fetch, onState: (s: ReleaseApk) => void, o: ReleaseFetch = {}): Promise<{ bytes: Uint8Array; ready: Extract<ReleaseApk, { state: 'ready' }>; release: ListedRelease }> {
  const dl = { fetch: get, stallMs: o.stallMs ?? RELEASE_STALL_MS, ...(o.retries !== undefined ? { retries: o.retries } : {}), ...(o.sleep ? { sleep: o.sleep } : {}) };
  onState({ state: 'looking' });
  const r: Release = of.from ?? await loadRelease(of.line, get, dl.stallMs);
  if (r.state === 'error') throw new Error(t('release.error.check', { why: r.why }, ['why']));
  const apk = download(r, of.abi);
  if (r.state !== 'out' || !apk) throw new NoRelease();
  const { tag } = r;
  const { version, name } = apk;

  // GitHub's own SHA-256 of the file, from Kiln's route, so Refract only carries the bytes; else the release's .sha256
  let want = r.digests?.[name] ?? '';
  if (!want && o.requireDigest) throw new Error(t('release.error.noDigest', { version }));
  if (!want) {
    let sum: Uint8Array;
    try {
      sum = await downloadWhole(`${apk.href}.sha256`, dl);
    } catch (e) {
      throw new Error(t('release.error.digest', { version, reason: e instanceof ProxyError ? e.message : String(e) }));
    }
    want = new TextDecoder().decode(sum).trim().split(/\s+/)[0]?.toLowerCase() ?? '';
  }
  if (!/^[0-9a-f]{64}$/.test(want)) throw new Error(t('release.error.badDigest', { version }));

  const beta = r.beta ? { beta: true as const } : {};
  onState({ state: 'downloading', tag, version, name, got: 0, ...beta });
  let before = 0;
  let bytes: Uint8Array;
  try {
    bytes = await downloadWhole(apk.href, {
      ...dl,
      onProgress: (got, size) => { if (step(got, before, size)) onState({ state: 'downloading', tag, version, name, got, ...(size ? { size } : {}), ...beta }); before = got; },
    });
  } catch (e) {
    throw new Error(t('release.error.download', { version, reason: e instanceof ProxyError ? e.message : String(e) }));
  }
  const sha256 = hex(await crypto.subtle.digest('SHA-256', bytes as Uint8Array<ArrayBuffer>));
  if (sha256 !== want) throw new Error(t('release.error.mismatch'));
  return { bytes, ready: { state: 'ready' as const, tag, version, name, size: bytes.length, sha256, ...beta }, release: r };
}
