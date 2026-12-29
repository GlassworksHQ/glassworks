// /api/release/<line>/latest: a line's newest published release with the files Kiln serves, or null before its
// first; refused before GitHub is asked for a line Kiln doesn't serve.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { GET, latestOf } from '../src/app/api/release/[frame]/latest/route';
import { RELEASES } from '../src/app/api/release/lines';

const latest = (frame: string) => GET(new Request(`https://kiln.example/api/release/${frame}/latest`), { params: Promise.resolve({ frame }) });
const r = (tag: string, assets: string[], o: { draft?: boolean; prerelease?: boolean } = {}) => ({ tag_name: tag, draft: false, prerelease: false, ...o, assets: assets.map((name) => ({ name })) });
const apks = (stem: string, v: string) => [`glassworks-${stem}-arm64-v8a-${v}.apk`, `glassworks-${stem}-armeabi-v7a-${v}.apk`];
const GENERIC = RELEASES.get('generic-android')!;
const LEGACY = RELEASES.get('generic-android-legacy')!;
const NSPANEL_120 = RELEASES.get('sonoff-nspanel-pro-120')!;
const NSPANEL_GEN2 = RELEASES.get('sonoff-nspanel-pro-gen2')!;
const SHELLY_X1I = RELEASES.get('shelly-wall-display-x1i')!;
const SHELLY_X2I = RELEASES.get('shelly-wall-display-x2i')!;
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });

describe('the latest release of a line', () => {
  it('the newest by version, not by list order, published only', () => {
    expect(latestOf(GENERIC, [
      r('generic-android-v1.2.0', apks('generic-android', '1.2.0')),
      r('generic-android-v1.10.0', apks('generic-android', '1.10.0')),
      r('generic-android-v2.0.0', apks('generic-android', '2.0.0'), { draft: true }),
      r('generic-android-v1.11.0', apks('generic-android', '1.11.0'), { prerelease: true }),
      r('generic-android-legacy-v3.0.0', apks('generic-android-legacy', '3.0.0')),
      r('v0.4.3', ['s1-kiosk-0.4.3.apk']),
    ])).toEqual({ tag: 'generic-android-v1.10.0', version: '1.10.0', assets: apks('generic-android', '1.10.0') });
  });

  it('the Mirror\'s line: the newest generic-android-legacy-v*, never the S1\'s or generic Android\'s', () => {
    const legacy = (v: string) => apks('generic-android-legacy', v);
    expect(latestOf(LEGACY, [
      r('generic-android-legacy-v0.2.0', legacy('0.2.0')),
      r('generic-android-legacy-v0.10.0', legacy('0.10.0')),
      r('generic-android-legacy-v0.11.0', legacy('0.11.0'), { draft: true }),
      r('generic-android-legacy-v0.12.0', legacy('0.12.0'), { prerelease: true }),
      r('generic-android-v9.0.0', apks('generic-android', '9.0.0')),
      r('generic-android-legacy-v9.0.0-rc1', legacy('9.0.0-rc1')),
      r('aqara-s1-plus-v9.0.0', ['s1-kiosk-9.0.0.apk']),
      r('v9.0.0', ['s1-kiosk-9.0.0.apk']),
    ])).toEqual({ tag: 'generic-android-legacy-v0.10.0', version: '0.10.0', assets: legacy('0.10.0') });
    expect(latestOf(LEGACY, [r('generic-android-v1.0.0', apks('generic-android', '1.0.0')), r('v0.4.4', ['s1-kiosk-0.4.4.apk'])])).toBeNull();
    expect(latestOf(LEGACY, [r('generic-android-legacy-v0.2.0', legacy('0.2.0'), { draft: true })])).toBeNull();
  });

  it('only the files the line serves, and none is no release', () => {
    expect(latestOf(GENERIC, [r('generic-android-v1.0.0', [...apks('generic-android', '1.0.0'), 'glassworks-generic-android-arm64-v8a-1.0.0.apk.sha256'])])?.assets)
      .toEqual(apks('generic-android', '1.0.0'));
    expect(latestOf(GENERIC, [r('generic-android-v1.0.0', ['notes.txt'])])).toBeNull();
    expect(latestOf(GENERIC, [])).toBeNull();
  });

  it('answers null before the first release, cached at the CDN', async () => {
    const fetch = vi.fn(async () => Response.json([r('v0.4.3', ['s1-kiosk-0.4.3.apk'])]));
    vi.stubGlobal('fetch', fetch);
    const res = await latest('generic-android');
    expect(await res.json()).toEqual({ release: null });
    expect(res.headers.get('cache-control')).toBe('public, s-maxage=600, stale-while-revalidate=3600');
    expect(fetch).toHaveBeenCalledExactlyOnceWith('https://api.github.com/repos/GlassworksHQ/glassworks/releases?per_page=100&page=1', expect.anything());
  });

  it('reads every page up to a short one, so a higher version on a later page wins', async () => {
    const others = Array.from({ length: 99 }, (_, i) => r(`v0.${i}.0`, [`s1-kiosk-0.${i}.0.apk`]));
    const pages = [
      [r('generic-android-v1.0.1', apks('generic-android', '1.0.1')), ...others],
      [r('generic-android-v1.1.0', apks('generic-android', '1.1.0')), ...others],
      [r('generic-android-v1.0.0', apks('generic-android', '1.0.0'))],
    ];
    const fetch = vi.fn(async (url: string) => Response.json(pages[Number(new URL(url).searchParams.get('page')) - 1]));
    vi.stubGlobal('fetch', fetch);
    expect((await (await latest('generic-android')).json()).release?.tag).toBe('generic-android-v1.1.0');
    expect(fetch).toHaveBeenCalledTimes(3);
  });

  it('fails rather than say "not released" when the releases outrun the page cap', async () => {
    const full = Array.from({ length: 100 }, (_, i) => r(`v0.${i}.0`, [`s1-kiosk-0.${i}.0.apk`]));
    const fetch = vi.fn(async () => Response.json(full));
    vi.stubGlobal('fetch', fetch);
    const res = await latest('generic-android');
    expect(res.status).toBe(502);
    expect(await res.text()).toBe('more than 1000 releases to read');
    expect(fetch).toHaveBeenCalledTimes(10);
  });

  it('stops at a short page', async () => {
    const fetch = vi.fn(async () => Response.json([r('v0.4.3', ['s1-kiosk-0.4.3.apk'])]));
    vi.stubGlobal('fetch', fetch);
    expect(await (await latest('generic-android')).json()).toEqual({ release: null });
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('says so when GitHub fails', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('rate limited', { status: 403 })));
    expect((await latest('generic-android')).status).toBe(502);
  });

  it('the S1\'s line: the newest by version, so a later 0.4.x patch for old panels never wins over 1.0.0', () => {
    expect(latestOf(RELEASES.get('aqara-s1-plus')!, [
      r('v0.4.5', ['s1-kiosk-0.4.5.apk']),
      r('aqara-s1-plus-v1.0.0', ['s1-kiosk-1.0.0.apk', 's1-kiosk-1.0.0.apk.sha256']),
      r('v0.9.0', ['s1-kiosk-0.9.0.apk']),
      r('generic-android-v2.0.0', apks('generic-android', '2.0.0')),
    ])).toEqual({ tag: 'aqara-s1-plus-v1.0.0', version: '1.0.0', assets: ['s1-kiosk-1.0.0.apk'] });
  });

  const auth = (call: unknown[]) => new Headers((call[1] as RequestInit).headers).get('authorization');

  it('asks unauthenticated when the deploy sets no token', async () => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', '');
    const fetch = vi.fn(async () => Response.json([]));
    vi.stubGlobal('fetch', fetch);
    expect((await latest('aqara-s1-plus')).status).toBe(200);
    expect(auth(fetch.mock.calls[0]!)).toBeNull();
  });

  it('sends RELEASE_GITHUB_TOKEN when the deploy sets one', async () => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', 'token-a\n');
    const fetch = vi.fn(async () => Response.json([]));
    vi.stubGlobal('fetch', fetch);
    expect((await latest('aqara-s1-plus')).status).toBe(200);
    expect(fetch).toHaveBeenCalledOnce();
    expect(auth(fetch.mock.calls[0]!)).toBe('Bearer token-a');
  });

  it('a token GitHub refuses (401): the same page again without it, and not sent again', async () => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', 'token-expired');
    const fetch = vi.fn(async (_: string, init: RequestInit) =>
      new Headers(init.headers).has('authorization') ? new Response('Bad credentials', { status: 401 }) : Response.json([r('v1.0.0', ['s1-kiosk-1.0.0.apk'])]));
    vi.stubGlobal('fetch', fetch);
    expect((await (await latest('aqara-s1-plus')).json()).release?.tag).toBe('v1.0.0');
    expect(fetch.mock.calls.map(auth)).toEqual(['Bearer token-expired', null]);
    await latest('aqara-s1-plus');
    expect(fetch.mock.calls.map(auth)).toEqual(['Bearer token-expired', null, null]);
  });

  it('a token with no calls left (403, none remaining): the same page again without it, and still sent next time', async () => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', 'token-spent');
    const fetch = vi.fn(async (_: string, init: RequestInit) =>
      new Headers(init.headers).has('authorization')
        ? new Response('API rate limit exceeded', { status: 403, headers: { 'x-ratelimit-remaining': '0' } })
        : Response.json([r('v1.0.0', ['s1-kiosk-1.0.0.apk'])]));
    vi.stubGlobal('fetch', fetch);
    expect((await (await latest('aqara-s1-plus')).json()).release?.tag).toBe('v1.0.0');
    await latest('aqara-s1-plus');
    expect(fetch.mock.calls.map(auth)).toEqual(['Bearer token-spent', null, 'Bearer token-spent', null]);
  });

  it.each([403, 429])('any other %i with the token (a secondary limit, a permission): asked again without it', async (status) => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', `token-${status}`);
    const fetch = vi.fn(async (_: string, init: RequestInit) =>
      new Headers(init.headers).has('authorization')
        ? new Response('forbidden', { status, headers: { 'x-ratelimit-remaining': '4000' } })
        : Response.json([r('v1.0.0', ['s1-kiosk-1.0.0.apk'])]));
    vi.stubGlobal('fetch', fetch);
    expect((await (await latest('aqara-s1-plus')).json()).release?.tag).toBe('v1.0.0');
    expect(fetch.mock.calls.map(auth)).toEqual([`Bearer token-${status}`, null]);
  });

  it('GitHub turning down the token and the address alike: still a 502', async () => {
    vi.stubEnv('RELEASE_GITHUB_TOKEN', 'token-c');
    vi.stubGlobal('fetch', vi.fn(async () => new Response('rate limited', { status: 403 })));
    expect((await latest('aqara-s1-plus')).status).toBe(502);
  });

  it('GitHub\'s own SHA-256 of each listed file, when it states one', () => {
    const hex = 'ab'.repeat(32);
    const withDigest = { ...r('v1.0.0', []), assets: [{ name: 's1-kiosk-1.0.0.apk', digest: `sha256:${hex.toUpperCase()}` }, { name: 'other.txt', digest: `sha256:${hex}` }] };
    expect(latestOf(RELEASES.get('aqara-s1-plus')!, [withDigest])).toEqual({ tag: 'v1.0.0', version: '1.0.0', assets: ['s1-kiosk-1.0.0.apk'], digests: { 's1-kiosk-1.0.0.apk': hex } });
    const none = { ...r('v1.0.0', []), assets: [{ name: 's1-kiosk-1.0.0.apk', digest: null }] };
    expect(latestOf(RELEASES.get('aqara-s1-plus')!, [none])).toEqual({ tag: 'v1.0.0', version: '1.0.0', assets: ['s1-kiosk-1.0.0.apk'] });
  });

  it.each(['lululemon-mirror', '__proto__', ''])('refuses %j with 404 before GitHub is asked', async (frame) => {
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    expect((await latest(frame)).status).toBe(404);
    expect(fetch).not.toHaveBeenCalled();
  });

  describe('beta fallback when a line has no stable release yet (#4902)', () => {
    const arm64 = (line: string, v: string) => [`glassworks-${line}-arm64-v8a-${v}.apk`];

    it('offers the newest X.Y.Z-beta.N in SemVer order when the line has no stable release', () => {
      const hex = 'cd'.repeat(32);
      expect(latestOf(NSPANEL_120, [
        r('sonoff-nspanel-pro-120-v1.3.0-beta.2', arm64('sonoff-nspanel-pro-120', '1.3.0-beta.2'), { prerelease: true }),
        {
          ...r('sonoff-nspanel-pro-120-v1.3.0-beta.10', [], { prerelease: true }),
          assets: [{ name: 'glassworks-sonoff-nspanel-pro-120-arm64-v8a-1.3.0-beta.10.apk', digest: `sha256:${hex}` }],
        },
        r('sonoff-nspanel-pro-120-v1.3.0-beta.9', arm64('sonoff-nspanel-pro-120', '1.3.0-beta.9'), { prerelease: true }),
      ])).toEqual({
        tag: 'sonoff-nspanel-pro-120-v1.3.0-beta.10',
        version: '1.3.0-beta.10',
        assets: arm64('sonoff-nspanel-pro-120', '1.3.0-beta.10'),
        digests: { 'glassworks-sonoff-nspanel-pro-120-arm64-v8a-1.3.0-beta.10.apk': hex },
        beta: true,
      });

      expect(latestOf(NSPANEL_120, [
        r('sonoff-nspanel-pro-120-v1.3.0-beta.10', arm64('sonoff-nspanel-pro-120', '1.3.0-beta.10'), { prerelease: true }),
        r('sonoff-nspanel-pro-120-v1.4.0-beta.1', arm64('sonoff-nspanel-pro-120', '1.4.0-beta.1'), { prerelease: true }),
      ])).toEqual({
        tag: 'sonoff-nspanel-pro-120-v1.4.0-beta.1',
        version: '1.4.0-beta.1',
        assets: arm64('sonoff-nspanel-pro-120', '1.4.0-beta.1'),
        beta: true,
      });
    });

    it('keeps answering the stable release (with no beta flag) whenever any stable exists, even if a beta is higher', () => {
      expect(latestOf(GENERIC, [
        r('generic-android-v1.4.0-beta.2', apks('generic-android', '1.4.0-beta.2'), { prerelease: true }),
        r('generic-android-v1.2.0', apks('generic-android', '1.2.0')),
        r('generic-android-v2.0.0-beta.1', apks('generic-android', '2.0.0-beta.1'), { prerelease: false }),
      ])).toEqual({
        tag: 'generic-android-v1.2.0',
        version: '1.2.0',
        assets: apks('generic-android', '1.2.0'),
      });
    });

    it('never picks drafts, -rc, -alpha, malformed betas, plain prereleases, or tags without usable files', () => {
      expect(latestOf(GENERIC, [
        r('generic-android-v1.3.0-beta.5', apks('generic-android', '1.3.0-beta.5'), { draft: true, prerelease: true }),
        r('generic-android-v1.3.0-rc.1', apks('generic-android', '1.3.0-rc.1'), { prerelease: true }),
        r('generic-android-v1.3.0-rc1', apks('generic-android', '1.3.0-rc1'), { prerelease: true }),
        r('generic-android-v1.3.0-alpha.1', apks('generic-android', '1.3.0-alpha.1'), { prerelease: true }),
        r('generic-android-v1.3.0-beta', apks('generic-android', '1.3.0-beta'), { prerelease: true }),
        r('generic-android-v1.3.0-beta.0', apks('generic-android', '1.3.0-beta.0'), { prerelease: true }),
        r('generic-android-v1.3.0-beta.01', apks('generic-android', '1.3.0-beta.01'), { prerelease: true }),
        r('generic-android-v1.3.0-beta.1.2', apks('generic-android', '1.3.0-beta.1.2'), { prerelease: true }),
        r('generic-android-v01.3.0-beta.1', apks('generic-android', '01.3.0-beta.1'), { prerelease: true }),
        r('generic-android-v1.3.0', apks('generic-android', '1.3.0'), { prerelease: true }),
        r('generic-android-v1.3.0-beta.4', ['notes.txt'], { prerelease: true }),
        r('generic-android-v1.3.0-beta.3', apks('generic-android', '1.3.0'), { prerelease: true }),
      ])).toBeNull();
    });

    it('offers no beta once a stable release is out, even one without a usable file', () => {
      expect(latestOf(GENERIC, [
        r('generic-android-v1.3.0-beta.1', apks('generic-android', '1.3.0-beta.1'), { prerelease: true }),
        r('generic-android-v1.2.0', ['notes.txt']),
      ])).toBeNull();
    });

    it('keeps prefix-similar lines apart for betas (nspanel-pro-120 vs gen2, shelly-x1i vs x2i)', () => {
      const nspanels = [
        r('sonoff-nspanel-pro-120-v1.3.0-beta.1', arm64('sonoff-nspanel-pro-120', '1.3.0-beta.1'), { prerelease: true }),
        r('sonoff-nspanel-pro-gen2-v2.0.0-beta.3', arm64('sonoff-nspanel-pro-gen2', '2.0.0-beta.3'), { prerelease: true }),
      ];
      expect(latestOf(NSPANEL_120, nspanels)?.tag).toBe('sonoff-nspanel-pro-120-v1.3.0-beta.1');
      expect(latestOf(NSPANEL_GEN2, nspanels)?.tag).toBe('sonoff-nspanel-pro-gen2-v2.0.0-beta.3');

      const shellies = [
        r('shelly-wall-display-x1i-v1.3.0-beta.1', arm64('shelly-wall-display-x1i', '1.3.0-beta.1'), { prerelease: true }),
        r('shelly-wall-display-x2i-v2.0.0-beta.4', arm64('shelly-wall-display-x2i', '2.0.0-beta.4'), { prerelease: true }),
      ];
      expect(latestOf(SHELLY_X1I, shellies)?.tag).toBe('shelly-wall-display-x1i-v1.3.0-beta.1');
      expect(latestOf(SHELLY_X2I, shellies)?.tag).toBe('shelly-wall-display-x2i-v2.0.0-beta.4');
    });

    it('lets a stable release on a later page beat a newer beta on page 1', async () => {
      const others = Array.from({ length: 99 }, (_, i) => r(`v0.${i}.0`, [`s1-kiosk-0.${i}.0.apk`]));
      const pages = [
        [r('generic-android-v1.4.0-beta.1', apks('generic-android', '1.4.0-beta.1'), { prerelease: true }), ...others],
        [r('generic-android-v1.2.0', apks('generic-android', '1.2.0'))],
      ];
      const fetch = vi.fn(async (url: string) => Response.json(pages[Number(new URL(url).searchParams.get('page')) - 1]));
      vi.stubGlobal('fetch', fetch);
      const body = await (await latest('generic-android')).json();
      expect(body.release).toEqual({
        tag: 'generic-android-v1.2.0',
        version: '1.2.0',
        assets: apks('generic-android', '1.2.0'),
      });
    });
  });
});
