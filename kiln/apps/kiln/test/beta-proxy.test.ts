import { afterEach, describe, expect, it, vi } from 'vitest';
import type { NextRequest } from 'next/server';
import { frameSegment, stripBase, withBase } from '../src/basePath';
import {
  clearBetaProxyCache,
  handleBetaRequest,
  isVerifiedVercelOrigin,
  parseBetaPath,
  resolveBetaUpstream,
} from '../src/beta/proxy';

const SHA = 'a'.repeat(40);
const BOT = { login: 'github-actions[bot]' };

function fakeRequest(url: string, method = 'GET'): NextRequest {
  return {
    method,
    url,
    nextUrl: new URL(url),
  } as unknown as NextRequest;
}

afterEach(() => {
  clearBetaProxyCache();
  vi.restoreAllMocks();
});

describe('basePath helpers', () => {
  it('prefixes and strips /beta/<pr> cleanly without double-prefixing', () => {
    expect(withBase('/assets/', '/beta/42')).toBe('/beta/42/assets/');
    expect(withBase('/beta/42/assets/', '/beta/42')).toBe('/beta/42/assets/');
    expect(withBase('/', '/beta/42')).toBe('/beta/42');
    expect(withBase('https://example.invalid/x', '/beta/42')).toBe('https://example.invalid/x');

    expect(stripBase('/beta/42/example-panel/connect', '/beta/42')).toBe('/example-panel/connect');
    expect(stripBase('/beta/42', '/beta/42')).toBe('/');
    expect(stripBase('/example-panel', '')).toBe('/example-panel');

    expect(frameSegment('/beta/42/example-panel/undo', '/beta/42')).toBe('example-panel');
    expect(frameSegment('/beta/42', '/beta/42')).toBe('');
  });
});

describe('beta proxy path and origin checks', () => {
  it('accepts only positive PR numbers and classifies subresources', () => {
    expect(parseBetaPath('/beta/5304/example-panel')).toEqual({
      pr: 5304,
      rest: 'example-panel',
      frame: 'example-panel',
      subresource: false,
    });
    expect(parseBetaPath('/beta/5304/_next/static/chunks/app.js')).toEqual({
      pr: 5304,
      rest: '_next/static/chunks/app.js',
      frame: undefined,
      subresource: true,
    });
    expect(parseBetaPath('/beta/0/example-panel')).toBeUndefined();
    expect(parseBetaPath('/beta/abc')).toBeUndefined();
    expect(parseBetaPath('/beta')).toBeUndefined();
  });

  it('accepts only strict *.vercel.app origins', () => {
    expect(isVerifiedVercelOrigin('https://glassworks-kiln-beta-123.vercel.app')).toBe(true);
    expect(isVerifiedVercelOrigin('https://glassworks-kiln-beta-123.vercel.app/path')).toBe(false);
    expect(isVerifiedVercelOrigin('http://glassworks-kiln-beta-123.vercel.app')).toBe(false);
    expect(isVerifiedVercelOrigin('https://evil.vercel.app.example.com')).toBe(false);
  });
});

describe('beta upstream verification and rewriting', () => {
  it('rewrites verified same-repo PR builds to their *.vercel.app upstream and caches hits', async () => {
    const upstream = 'https://glassworks-kiln-beta-abc.vercel.app';
    const calls: string[] = [];
    const mockFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      calls.push(url);
      if (url.includes('/pulls/42')) {
        return Response.json({
          state: 'open',
          author_association: 'MEMBER',
          base: { ref: 'main' },
          head: { sha: SHA, repo: { full_name: 'GlassworksHQ/glassworks' } },
        });
      }
      if (url.includes('/statuses')) {
        return Response.json([{ state: 'success', creator: BOT }]);
      }
      return Response.json([
        {
          id: 99,
          task: 'kiln-beta',
          environment: 'kiln-beta-42-example-panel',
          sha: SHA,
          creator: BOT,
          payload: { route: '/example-panel', upstream },
        },
      ]);
    }) as unknown as typeof fetch;

    const first = await handleBetaRequest(
      fakeRequest('https://kiln.glassworks.dev/beta/42/example-panel?foo=1'),
      { fetch: mockFetch },
    );
    expect(first.headers.get('x-middleware-rewrite')).toBe(`${upstream}/beta/42/example-panel?foo=1`);
    expect(calls).toHaveLength(3);

    // Subsequent subresource request hits module cache with 0 GitHub API calls
    const second = await handleBetaRequest(
      fakeRequest('https://kiln.glassworks.dev/beta/42/_next/static/chunk.js'),
      { fetch: mockFetch },
    );
    expect(second.headers.get('x-middleware-rewrite')).toBe(`${upstream}/beta/42/_next/static/chunk.js`);
    expect(calls).toHaveLength(3);
  });

  it('rejects closed PRs with 410 HTML linking back to main Kiln, and plain 410 for subresources', async () => {
    const mockFetch = vi.fn(async () => Response.json({ state: 'closed' })) as unknown as typeof fetch;
    const page = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/example-panel'), {
      fetch: mockFetch,
    });
    expect(page.status).toBe(410);
    expect(page.headers.get('content-type')).toContain('text/html');
    const html = await page.text();
    expect(html).toContain('href="/example-panel"');
    expect(html).toContain('PR #42');

    const asset = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/_next/static/x.js'), {
      fetch: mockFetch,
    });
    expect(asset.status).toBe(410);
    expect(asset.headers.get('content-type')).toContain('text/plain');
  });

  it('refuses fork PRs, non-maintainer authors, untrusted creators, and non-vercel upstreams', async () => {
    const forkFetch = vi.fn(async () =>
      Response.json({
        state: 'open',
        author_association: 'MEMBER',
        base: { ref: 'main' },
        head: { sha: SHA, repo: { full_name: 'attacker/glassworks' } },
      }),
    ) as unknown as typeof fetch;
    expect(await resolveBetaUpstream(42, { fetch: forkFetch, skipCache: true })).toEqual({
      ok: false,
      reason: 'ineligible',
    });

    const contribFetch = vi.fn(async () =>
      Response.json({
        state: 'open',
        author_association: 'CONTRIBUTOR',
        base: { ref: 'main' },
        head: { sha: SHA, repo: { full_name: 'GlassworksHQ/glassworks' } },
      }),
    ) as unknown as typeof fetch;
    expect(await resolveBetaUpstream(42, { fetch: contribFetch, skipCache: true })).toEqual({
      ok: false,
      reason: 'ineligible',
    });

    const badDeployFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/pulls/42')) {
        return Response.json({
          state: 'open',
          author_association: 'MEMBER',
          base: { ref: 'main' },
          head: { sha: SHA, repo: { full_name: 'GlassworksHQ/glassworks' } },
        });
      }
      if (url.includes('/statuses')) return Response.json([{ state: 'success', creator: BOT }]);
      return Response.json([
        {
          id: 1,
          task: 'kiln-beta',
          environment: 'kiln-beta-42-example-panel',
          sha: SHA,
          creator: { login: 'someone-else' },
          payload: { upstream: 'https://good.vercel.app' },
        },
        {
          id: 2,
          task: 'kiln-beta',
          environment: 'kiln-beta-42-example-panel',
          sha: SHA,
          creator: BOT,
          payload: { upstream: 'https://evil.example.com' },
        },
      ]);
    }) as unknown as typeof fetch;
    expect(await resolveBetaUpstream(42, { fetch: badDeployFetch, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });
  });
});
