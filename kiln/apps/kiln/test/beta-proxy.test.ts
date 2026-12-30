import { generateKeyPairSync, sign } from 'node:crypto';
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
const NOW = Date.parse('2026-12-29T12:00:00Z');
const RUN_START = '2026-12-29T11:58:00Z';
const DEP_TIME = '2026-12-29T11:59:30Z';
const UPSTREAM = 'https://glassworks-kiln-beta-abc123.vercel.app';

function fakeRequest(url: string, method = 'GET'): NextRequest {
  return {
    method,
    url,
    nextUrl: new URL(url),
  } as unknown as NextRequest;
}

function makeGitHubFetch(overrides: {
  upstream?: string;
  runPath?: string;
  runBranch?: string;
  runEvent?: string;
  sig?: string;
  failStatus?: number;
} = {}) {
  const calls: string[] = [];
  const fn = vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input);
    calls.push(url);
    if (overrides.failStatus) return new Response('err', { status: overrides.failStatus });
    if (url.includes('/pulls/42')) {
      return Response.json({
        state: 'open',
        author_association: 'MEMBER',
        base: { ref: 'main' },
        head: { sha: SHA, repo: { full_name: 'GlassworksHQ/glassworks' } },
      });
    }
    if (url.includes('/actions/runs/777')) {
      return Response.json({
        path: overrides.runPath ?? '.github/workflows/kiln-beta.yml',
        head_branch: overrides.runBranch ?? 'main',
        event: overrides.runEvent ?? 'workflow_dispatch',
        created_at: RUN_START,
        updated_at: DEP_TIME,
        repository: { full_name: 'GlassworksHQ/glassworks' },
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
        created_at: DEP_TIME,
        creator: BOT,
        payload: {
          route: '/example-panel',
          upstream: overrides.upstream ?? UPSTREAM,
          run_id: 777,
          ...(overrides.sig ? { sig: overrides.sig } : {}),
        },
      },
    ]);
  }) as unknown as typeof fetch;
  return { fn, calls };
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
  it('accepts only positive PR numbers, preserves safe return subpaths, and classifies subresources', () => {
    expect(parseBetaPath('/beta/5304/example-panel/undo')).toEqual({
      pr: 5304,
      rest: 'example-panel/undo',
      frame: 'example-panel',
      returnPath: '/example-panel/undo',
      subresource: false,
    });
    expect(parseBetaPath('/beta/5304/_next/static/chunks/app.js')).toEqual({
      pr: 5304,
      rest: '_next/static/chunks/app.js',
      frame: undefined,
      returnPath: undefined,
      subresource: true,
    });
    expect(parseBetaPath('/beta/0/example-panel')).toBeUndefined();
    expect(parseBetaPath('/beta/abc')).toBeUndefined();
    expect(parseBetaPath('/beta')).toBeUndefined();
  });

  it('accepts only project-scoped glassworks-kiln-beta-*.vercel.app origins', () => {
    expect(isVerifiedVercelOrigin('https://glassworks-kiln-beta-123.vercel.app')).toBe(true);
    expect(isVerifiedVercelOrigin('https://attacker-owned.vercel.app')).toBe(false);
    expect(isVerifiedVercelOrigin('https://glassworks-kiln-beta-123.vercel.app/path')).toBe(false);
    expect(isVerifiedVercelOrigin('http://glassworks-kiln-beta-123.vercel.app')).toBe(false);
    expect(isVerifiedVercelOrigin('https://glassworks-kiln-beta-123.vercel.app.example.com')).toBe(false);
  });
});

describe('beta upstream verification and rewriting', () => {
  it('rewrites verified builds, deduplicates concurrent lookups, and falls back to stale-while-error', async () => {
    let clock = NOW;
    const { fn, calls } = makeGitHubFetch();

    // 10 concurrent cold requests coalesce into 1 GitHub API lookup sequence (4 calls: pull + deployments + run + status)
    const concurrent = await Promise.all(
      Array.from({ length: 10 }, () =>
        handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/example-panel?foo=1'), {
          fetch: fn,
          now: () => clock,
        }),
      ),
    );
    for (const res of concurrent) {
      expect(res.headers.get('x-middleware-rewrite')).toBe(`${UPSTREAM}/beta/42/example-panel?foo=1`);
    }
    expect(calls).toHaveLength(4);

    // After TTL expires, a transient GitHub 503 serves the last verified upstream instead of cutting off the session
    clock += 60_000;
    const failing = makeGitHubFetch({ failStatus: 503 });
    const stale = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/_next/static/chunk.js'), {
      fetch: failing.fn,
      now: () => clock,
    });
    expect(stale.headers.get('x-middleware-rewrite')).toBe(`${UPSTREAM}/beta/42/_next/static/chunk.js`);

    // Transient 503 on /actions/runs or /statuses also falls back to stale rather than returning 404 no-build
    clock += 60_000;
    const runFailFetch = vi.fn(async (input: RequestInfo | URL) => {
      const u = String(input);
      if (u.includes('/actions/runs/')) return new Response('err', { status: 503 });
      return fn(input);
    }) as unknown as typeof fetch;
    const staleOnRun = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/example-panel'), {
      fetch: runFailFetch,
      now: () => clock,
    });
    expect(staleOnRun.headers.get('x-middleware-rewrite')).toBe(`${UPSTREAM}/beta/42/example-panel`);

    // Exhausting cold lookups on unrelated PRs does not evict PR 42's stale fallback across repeated requests
    clock += 60_000;
    const notFoundFetch = vi.fn(async () => new Response('nope', { status: 404 })) as unknown as typeof fetch;
    for (let other = 100; other < 135; other++) {
      await resolveBetaUpstream(other, { fetch: notFoundFetch, now: () => clock });
    }
    for (let n = 0; n < 3; n++) {
      const kept = await resolveBetaUpstream(42, { fetch: failing.fn, now: () => clock });
      expect(kept).toEqual({ ok: true, upstream: UPSTREAM, sha: SHA });
    }

    // Past the 10-minute stale window, repeated GitHub errors stop serving stale
    clock += 11 * 60_000;
    const expired = await resolveBetaUpstream(42, { fetch: failing.fn, now: () => clock });
    expect(expired).toEqual({ ok: false, reason: 'error' });
  });

  it('never serves the last good build again once GitHub said the PR is closed, even when GitHub then fails', async () => {
    let clock = NOW;
    const now = () => clock;
    const good = makeGitHubFetch().fn;
    expect((await resolveBetaUpstream(42, { fetch: good, now })).ok).toBe(true);

    clock += 31_000;
    const closed = vi.fn(async () => Response.json({ state: 'closed' })) as unknown as typeof fetch;
    expect(await resolveBetaUpstream(42, { fetch: closed, now })).toEqual({ ok: false, reason: 'closed' });

    clock += 61_000;
    const failing = makeGitHubFetch({ failStatus: 502 }).fn;
    expect(await resolveBetaUpstream(42, { fetch: failing, now })).toEqual({ ok: false, reason: 'error' });
  });

  it('never serves the old commit again once GitHub said the PR has a newer head, even when the next request fails', async () => {
    let clock = NOW;
    const now = () => clock;
    const good = makeGitHubFetch().fn;
    expect((await resolveBetaUpstream(42, { fetch: good, now })).ok).toBe(true);

    clock += 31_000;
    const newerHead = vi.fn(async (input: RequestInfo | URL) => {
      if (!String(input).includes('/pulls/')) return new Response('err', { status: 503 });
      const pull = (await (await good(input)).json()) as { head: object };
      return Response.json({ ...pull, head: { ...pull.head, sha: 'b'.repeat(40) } });
    }) as unknown as typeof fetch;
    expect(await resolveBetaUpstream(42, { fetch: newerHead, now })).toEqual({ ok: false, reason: 'error' });

    // and not on a later error either, still within the 10 minutes
    clock += 6_000;
    const failing = makeGitHubFetch({ failStatus: 503 }).fn;
    expect(await resolveBetaUpstream(42, { fetch: failing, now })).toEqual({ ok: false, reason: 'error' });
  });

  it('enforces Ed25519 signature when publicKey is configured', async () => {
    const { publicKey, privateKey } = generateKeyPairSync('ed25519');
    const pubB64 = (publicKey.export({ type: 'spki', format: 'der' }) as Buffer).toString('base64');
    const sig = sign(null, Buffer.from(`42:${SHA}:/example-panel:${UPSTREAM}`), privateKey).toString('base64');

    const valid = makeGitHubFetch({ sig });
    expect(await resolveBetaUpstream(42, { fetch: valid.fn, publicKey: pubB64, now: () => NOW, skipCache: true })).toEqual({
      ok: true,
      upstream: UPSTREAM,
      sha: SHA,
    });

    const unsigned = makeGitHubFetch();
    expect(await resolveBetaUpstream(42, { fetch: unsigned.fn, publicKey: pubB64, now: () => NOW, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });

    const tampered = makeGitHubFetch({ sig, upstream: 'https://glassworks-kiln-beta-other.vercel.app' });
    expect(await resolveBetaUpstream(42, { fetch: tampered.fn, publicKey: pubB64, now: () => NOW, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });
  });

  it('rejects workflow runs not from kiln-beta.yml on main via workflow_dispatch', async () => {
    const rogueBranch = makeGitHubFetch({ runBranch: 'feature-branch' });
    expect(await resolveBetaUpstream(42, { fetch: rogueBranch.fn, now: () => NOW, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });

    const rogueWorkflow = makeGitHubFetch({ runPath: '.github/workflows/evil.yml' });
    expect(await resolveBetaUpstream(42, { fetch: rogueWorkflow.fn, now: () => NOW, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });
  });

  it('rejects closed PRs with 410 HTML preserving the return subpath, and plain 410 for subresources', async () => {
    const mockFetch = vi.fn(async () => Response.json({ state: 'closed' })) as unknown as typeof fetch;
    const page = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/example-panel/undo'), {
      fetch: mockFetch,
    });
    expect(page.status).toBe(410);
    expect(page.headers.get('content-type')).toContain('text/html');
    const html = await page.text();
    expect(html).toContain('href="/example-panel/undo"');
    expect(html).toContain('PR #42');

    const asset = await handleBetaRequest(fakeRequest('https://kiln.glassworks.dev/beta/42/_next/static/x.js'), {
      fetch: mockFetch,
    });
    expect(asset.status).toBe(410);
    expect(asset.headers.get('content-type')).toContain('text/plain');
  });

  it('refuses fork PRs, non-maintainer authors, untrusted creators, and non-project upstreams', async () => {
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

    const forgedHost = makeGitHubFetch({ upstream: 'https://attacker-owned.vercel.app' });
    expect(await resolveBetaUpstream(42, { fetch: forgedHost.fn, now: () => NOW, skipCache: true })).toEqual({
      ok: false,
      reason: 'no-build',
      sha: SHA,
    });
  });
});
