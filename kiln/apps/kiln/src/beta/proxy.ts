// Same-origin /beta/<pr> proxy for kiln.glassworks.dev.
// Because /beta/<pr> shares kiln.glassworks.dev's origin (ADB key, IndexedDB backups, WebUSB permissions,
// Gather service, and Refract allowlist), ONLY maintainer-dispatched builds verified through GitHub
// Deployments (open same-repo maintainer PR targeting main, current head SHA, github-actions[bot]
// kiln-beta deployment from .github/workflows/kiln-beta.yml on main with state=success and a
// glassworks-kiln-beta-*.vercel.app upstream, plus Ed25519 signature when KILN_BETA_PUBLIC_KEY is set)
// may be proxied.
import { NextResponse, type NextRequest } from 'next/server';
import { REPO } from '../app/api/release/lines';
import en from '../i18n/catalogs/kiln/en.json';

const t = (key: keyof typeof en, pr?: number): string => en[key].replace('{pr}', String(pr ?? ''));

const BETA_PR = /^[1-9]\d{0,8}$/;
const VERCEL_ORIGIN = /^https:\/\/glassworks-kiln-beta-[a-z0-9-]+\.vercel\.app$/;
const FRAME_SEGMENT = /^[a-z0-9][a-z0-9.-]{0,80}$/;
const RETURN_SEGMENT = /^[a-z0-9][a-z0-9._-]{0,80}$/;
const SHA_RE = /^[0-9a-f]{40}$/;
const SUBRESOURCE_PREFIX = /^(?:_next|assets|api)(?:\/|$)/;
const BOT_LOGIN = 'github-actions[bot]';
const WORKFLOW_PATH = '.github/workflows/kiln-beta.yml';
const MAINTAINER_ASSOC = new Set(['OWNER', 'MEMBER', 'COLLABORATOR']);

const HIT_TTL_MS = 30_000;
const STALE_ERROR_MS = 10 * 60_000;
const NO_BUILD_TTL_MS = 20_000;
const MISS_TTL_MS = 60_000;
const ERROR_TTL_MS = 5_000;
const MAX_CACHE = 512;
const MAX_STATUS_CHECKS = 5;
const COLD_WINDOW_MS = 60_000;
const MAX_COLD_PER_WINDOW = 30;
const RUN_CLOCK_SKEW_MS = 10_000;
const RUN_POST_WINDOW_MS = 120_000;

export type UnavailableReason = 'invalid' | 'closed' | 'ineligible' | 'not-found' | 'no-build' | 'error';

export type BetaResolution =
  | { ok: true; upstream: string; sha: string }
  | { ok: false; reason: UnavailableReason; sha?: string };

export interface ParsedBetaPath {
  pr: number;
  rest: string;
  frame?: string;
  returnPath?: string;
  subresource: boolean;
}

export function isVerifiedVercelOrigin(value: unknown): value is string {
  if (typeof value !== 'string' || !VERCEL_ORIGIN.test(value)) return false;
  try {
    const parsed = new URL(value);
    return parsed.origin === value && parsed.pathname === '/' && parsed.search === '' && parsed.hash === '';
  } catch {
    return false;
  }
}

export function parseBetaPath(pathname: string): ParsedBetaPath | undefined {
  if (!pathname.startsWith('/beta/')) return undefined;
  const after = pathname.slice(6);
  const slash = after.indexOf('/');
  const prText = slash < 0 ? after : after.slice(0, slash);
  if (!BETA_PR.test(prText)) return undefined;
  const pr = Number(prText);
  if (!Number.isSafeInteger(pr) || pr < 1 || pr > 999_999_999) return undefined;
  const rest = slash < 0 ? '' : after.slice(slash + 1);
  const subresource = SUBRESOURCE_PREFIX.test(rest);
  const segments = rest.split('/').filter(Boolean);
  const first = segments[0] ?? '';
  const frame = !subresource && FRAME_SEGMENT.test(first) ? first : undefined;
  const safeSegments =
    frame && segments.length <= 6 && segments.every((s) => RETURN_SEGMENT.test(s) && s !== '.' && s !== '..')
      ? '/' + segments.join('/')
      : frame
        ? '/' + frame
        : undefined;
  return { pr, rest, frame, returnPath: safeSegments, subresource };
}

interface CacheEntry {
  value: BetaResolution;
  until: number;
  lastGood?: { upstream: string; sha: string; at: number };
}

const cache = new Map<number, CacheEntry>();
const inFlight = new Map<number, Promise<BetaResolution>>();
let coldTimestamps: number[] = [];
let refusedToken: string | undefined;

export function clearBetaProxyCache(): void {
  cache.clear();
  inFlight.clear();
  coldTimestamps = [];
  refusedToken = undefined;
}

function allowColdLookup(now: number): boolean {
  coldTimestamps = coldTimestamps.filter((ts) => now - ts < COLD_WINDOW_MS);
  if (coldTimestamps.length >= MAX_COLD_PER_WINDOW) return false;
  coldTimestamps.push(now);
  return true;
}

function cachePut(
  pr: number,
  value: BetaResolution,
  now: number,
  prevGood?: CacheEntry['lastGood'],
  preserveLastGood = false,
): void {
  const ttl = value.ok
    ? HIT_TTL_MS
    : value.reason === 'error'
      ? ERROR_TTL_MS
      : value.reason === 'no-build'
        ? NO_BUILD_TTL_MS
        : MISS_TTL_MS;
  const lastGood = preserveLastGood
    ? prevGood
    : value.ok
      ? { upstream: value.upstream, sha: value.sha, at: now }
      : prevGood;
  cache.delete(pr);
  cache.set(pr, { value, until: now + ttl, lastGood });
  while (cache.size > MAX_CACHE) {
    const oldest = cache.keys().next().value;
    if (oldest === undefined) break;
    cache.delete(oldest);
  }
}

export interface ResolveDeps {
  fetch?: typeof fetch;
  token?: string;
  publicKey?: string;
  now?: () => number;
  skipCache?: boolean;
}

async function githubGet(
  path: string,
  query: Record<string, string>,
  get: typeof fetch,
  token: string | undefined,
): Promise<Response> {
  const url = new URL('https://api.github.com');
  url.pathname = `/repos/${REPO}${path}`;
  url.search = new URLSearchParams(query).toString();
  const baseHeaders = {
    accept: 'application/vnd.github+json',
    'x-github-api-version': '2022-11-28',
    'user-agent': 'Glassworks-Kiln-Beta',
  };
  const trimmed = token?.trim();
  if (trimmed && trimmed !== refusedToken) {
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed GitHub API origin, no redirects
    const res = await get(url, {
      headers: { ...baseHeaders, authorization: `token ${trimmed}` },
      redirect: 'manual',
      signal: AbortSignal.timeout(6000),
    });
    if (res.status !== 401 && res.status !== 403 && res.status !== 429) return res;
    if (res.status === 401) refusedToken = trimmed;
    void res.body?.cancel().catch(() => {});
  }
  // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- fixed GitHub API origin, no redirects
  return get(url, {
    headers: baseHeaders,
    redirect: 'manual',
    signal: AbortSignal.timeout(6000),
  });
}

function fromBase64(b64: string): Uint8Array<ArrayBuffer> {
  const norm = b64.replace(/-/g, '+').replace(/_/g, '/');
  const pad = norm.length % 4 ? '='.repeat(4 - (norm.length % 4)) : '';
  const bin = atob(norm + pad);
  const out = new Uint8Array(new ArrayBuffer(bin.length));
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export async function verifyBetaSignature(
  publicKeyB64: string,
  payload: { pr: number; sha: string; route: string; upstream: string; sig: unknown },
): Promise<boolean> {
  if (typeof payload.sig !== 'string' || !/^[A-Za-z0-9+/_-]{80,100}={0,2}$/.test(payload.sig)) return false;
  try {
    const alg = { name: 'ED25519' };
    const key = await crypto.subtle.importKey('spki', fromBase64(publicKeyB64), alg, false, ['verify']);
    const msg = new TextEncoder().encode(`${payload.pr}:${payload.sha}:${payload.route}:${payload.upstream}`);
    return await crypto.subtle.verify(alg, key, fromBase64(payload.sig), msg);
  } catch {
    return false;
  }
}

interface GitHubPull {
  state?: unknown;
  author_association?: unknown;
  base?: { ref?: unknown };
  head?: { sha?: unknown; repo?: { full_name?: unknown } | null };
}

interface GitHubDeployment {
  id?: unknown;
  task?: unknown;
  environment?: unknown;
  sha?: unknown;
  created_at?: unknown;
  creator?: { login?: unknown };
  payload?: { upstream?: unknown; route?: unknown; run_id?: unknown; sig?: unknown };
}

interface GitHubDeploymentStatus {
  state?: unknown;
  creator?: { login?: unknown };
}

interface GitHubWorkflowRun {
  path?: unknown;
  head_branch?: unknown;
  event?: unknown;
  created_at?: unknown;
  updated_at?: unknown;
  repository?: { full_name?: unknown };
}

async function verifyWorkflowRun(
  runId: number,
  deploymentCreatedAt: unknown,
  get: typeof fetch,
  token: string | undefined,
  now: number,
): Promise<'ok' | 'invalid' | 'error'> {
  let res: Response;
  try {
    res = await githubGet(`/actions/runs/${runId}`, {}, get, token);
  } catch {
    return 'error';
  }
  if (res.status === 404) return 'invalid';
  if (!res.ok) return 'error';
  const run = (await res.json()) as GitHubWorkflowRun;
  if (
    run.path !== WORKFLOW_PATH ||
    run.head_branch !== 'main' ||
    run.event !== 'workflow_dispatch' ||
    typeof run.repository?.full_name !== 'string' ||
    run.repository.full_name.toLowerCase() !== REPO.toLowerCase()
  ) {
    return 'invalid';
  }
  const depMs = typeof deploymentCreatedAt === 'string' ? Date.parse(deploymentCreatedAt) : NaN;
  const startMs = typeof run.created_at === 'string' ? Date.parse(run.created_at) : NaN;
  const endMs = typeof run.updated_at === 'string' ? Date.parse(run.updated_at) : now;
  if (!Number.isFinite(depMs) || !Number.isFinite(startMs)) return 'invalid';
  return depMs >= startMs - RUN_CLOCK_SKEW_MS && depMs <= Math.max(endMs, startMs) + RUN_POST_WINDOW_MS
    ? 'ok'
    : 'invalid';
}

async function fetchResolution(pr: number, deps: ResolveDeps, prevGood?: CacheEntry['lastGood']): Promise<BetaResolution> {
  const now = deps.now ?? Date.now;
  const get = deps.fetch ?? fetch;
  const token = deps.token ?? process.env.BETA_GITHUB_TOKEN ?? process.env.RELEASE_GITHUB_TOKEN;
  const pubKey = (deps.publicKey ?? process.env.KILN_BETA_PUBLIC_KEY)?.trim() || undefined;

  const fallbackOnError = (): BetaResolution => {
    const tNow = now();
    if (prevGood && tNow - prevGood.at < STALE_ERROR_MS) {
      const stale: BetaResolution = { ok: true, upstream: prevGood.upstream, sha: prevGood.sha };
      if (!deps.skipCache) cachePut(pr, stale, tNow, prevGood, true);
      return stale;
    }
    const err: BetaResolution = { ok: false, reason: 'error' };
    if (!deps.skipCache) cachePut(pr, err, tNow, undefined, true);
    return err;
  };

  const store = (result: BetaResolution): BetaResolution => {
    // GitHub answered: a build it no longer vouches for (closed, ineligible, a newer head) never comes back on a later error
    if (!deps.skipCache) cachePut(pr, result, now());
    return result;
  };

  try {
    const pullRes = await githubGet(`/pulls/${pr}`, {}, get, token);
    if (pullRes.status === 404) return store({ ok: false, reason: 'not-found' });
    if (!pullRes.ok) return fallbackOnError();
    const pull = (await pullRes.json()) as GitHubPull;
    if (pull.state !== 'open') return store({ ok: false, reason: 'closed' });
    const sha = pull.head?.sha;
    if (
      pull.base?.ref !== 'main' ||
      typeof pull.author_association !== 'string' ||
      !MAINTAINER_ASSOC.has(pull.author_association) ||
      typeof pull.head?.repo?.full_name !== 'string' ||
      pull.head.repo.full_name.toLowerCase() !== REPO.toLowerCase() ||
      typeof sha !== 'string' ||
      !SHA_RE.test(sha)
    ) {
      return store({ ok: false, reason: 'ineligible' });
    }
    // a newer head: the old commit's build is gone, for the errors below and every later one
    if (prevGood?.sha !== sha) prevGood = undefined;

    const depRes = await githubGet('/deployments', { sha, task: 'kiln-beta', per_page: '20' }, get, token);
    if (!depRes.ok) return fallbackOnError();
    const list = (await depRes.json()) as GitHubDeployment[];
    if (!Array.isArray(list)) return fallbackOnError();

    const prefix = `kiln-beta-${pr}-`;
    const exact = `kiln-beta-${pr}`;
    const candidates: { id: number; upstream: string; route: string; runId: number; sig: unknown; createdAt: unknown }[] = [];
    for (const entry of list) {
      const payload = entry.payload;
      if (
        entry.task !== 'kiln-beta' ||
        entry.sha !== sha ||
        entry.creator?.login !== BOT_LOGIN ||
        typeof entry.environment !== 'string' ||
        (entry.environment !== exact && !entry.environment.startsWith(prefix)) ||
        typeof entry.id !== 'number' ||
        !Number.isSafeInteger(entry.id) ||
        !payload ||
        !isVerifiedVercelOrigin(payload.upstream) ||
        typeof payload.route !== 'string' ||
        !/^\/[a-z0-9][a-z0-9.-]{0,80}$/.test(payload.route) ||
        typeof payload.run_id !== 'number' ||
        !Number.isSafeInteger(payload.run_id) ||
        payload.run_id <= 0
      ) {
        continue;
      }
      candidates.push({
        id: entry.id,
        upstream: payload.upstream,
        route: payload.route,
        runId: payload.run_id,
        sig: payload.sig,
        createdAt: entry.created_at,
      });
    }

    let sawTransientError = false;
    for (const candidate of candidates.slice(0, MAX_STATUS_CHECKS)) {
      if (pubKey) {
        const sigOk = await verifyBetaSignature(pubKey, {
          pr,
          sha,
          route: candidate.route,
          upstream: candidate.upstream,
          sig: candidate.sig,
        });
        if (!sigOk) continue;
      }
      const runVerdict = await verifyWorkflowRun(candidate.runId, candidate.createdAt, get, token, now());
      if (runVerdict === 'error') {
        sawTransientError = true;
        continue;
      }
      if (runVerdict !== 'ok') continue;
      const statusRes = await githubGet(`/deployments/${candidate.id}/statuses`, { per_page: '1' }, get, token);
      if (!statusRes.ok) {
        if (statusRes.status !== 404) sawTransientError = true;
        continue;
      }
      const statuses = (await statusRes.json()) as GitHubDeploymentStatus[];
      const latest = Array.isArray(statuses) ? statuses[0] : undefined;
      if (latest?.state === 'success' && latest.creator?.login === BOT_LOGIN) {
        return store({ ok: true, upstream: candidate.upstream, sha });
      }
    }
    if (sawTransientError) return fallbackOnError();
    return store({ ok: false, reason: 'no-build', sha });
  } catch {
    return fallbackOnError();
  }
}

export async function resolveBetaUpstream(pr: number, deps: ResolveDeps = {}): Promise<BetaResolution> {
  const now = deps.now ?? Date.now;
  let prevGood: CacheEntry['lastGood'];
  if (!deps.skipCache) {
    const tNow = now();
    const hit = cache.get(pr);
    if (hit) {
      if (hit.until > tNow) return hit.value;
      prevGood = hit.lastGood;
    }
    const existing = inFlight.get(pr);
    if (existing) return existing;
    if (!allowColdLookup(tNow)) {
      if (prevGood && tNow - prevGood.at < STALE_ERROR_MS) {
        return { ok: true, upstream: prevGood.upstream, sha: prevGood.sha };
      }
      return { ok: false, reason: 'error' };
    }
  }
  const work = fetchResolution(pr, deps, prevGood).finally(() => {
    if (!deps.skipCache && inFlight.get(pr) === work) inFlight.delete(pr);
  });
  if (!deps.skipCache) inFlight.set(pr, work);
  return work;
}

export function unavailableHtml(pr: number | undefined, reason: UnavailableReason, returnPath?: string): string {
  const title = pr ? t('beta.unavailable.title', pr) : t('beta.unavailable.notFound');
  const detail =
    reason === 'closed'
      ? t('beta.unavailable.closed', pr)
      : reason === 'no-build'
        ? t('beta.unavailable.noBuild', pr)
        : reason === 'ineligible'
          ? t('beta.unavailable.ineligible', pr)
          : reason === 'error'
            ? t('beta.unavailable.error', pr)
            : t('beta.unavailable.invalid');
  const brand = t('beta.unavailable.brand');
  const backHref = returnPath ?? '/';
  const backLabel = returnPath ? t('beta.unavailable.backPanel') : t('beta.unavailable.backHome');
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex,nofollow">
<title>${title} · Kiln</title>
<style>
  :root { color-scheme: light dark; }
  * { box-sizing: border-box; }
  body { margin: 0; min-height: 100dvh; display: grid; place-items: center; padding: 24px; background: Canvas; color: CanvasText; font: 400 15px/1.55 system-ui, -apple-system, sans-serif; }
  main { width: min(100%, 480px); padding: 28px; border-radius: 20px; background: color-mix(in srgb, Canvas 94%, CanvasText); border: 1px solid color-mix(in srgb, CanvasText 14%, transparent); }
  small { display: block; font-size: 11px; letter-spacing: .12em; text-transform: uppercase; color: color-mix(in srgb, CanvasText 60%, transparent); margin-bottom: 10px; }
  h1 { margin: 0 0 10px; font-size: 22px; font-weight: 500; letter-spacing: -.02em; line-height: 1.25; }
  p { margin: 0 0 22px; color: color-mix(in srgb, CanvasText 70%, transparent); }
  a { display: inline-flex; align-items: center; gap: 8px; padding: 10px 18px; border-radius: 999px; background: AccentColor; color: AccentColorText; text-decoration: none; font-weight: 500; font-size: 14px; }
  a:hover { filter: brightness(1.06); }
</style>
</head>
<body>
<main>
  <small>${brand}</small>
  <h1>${title}</h1>
  <p>${detail}</p>
  <a href="${backHref}">${backLabel}</a>
</main>
</body>
</html>`;
}

export async function handleBetaRequest(request: NextRequest, deps: ResolveDeps = {}): Promise<NextResponse> {
  const parsed = parseBetaPath(request.nextUrl.pathname);
  const commonHeaders = { 'cache-control': 'no-store', 'x-robots-tag': 'noindex, nofollow' };
  const isPage = (request.method === 'GET' || request.method === 'HEAD') && !parsed?.subresource;

  if (!parsed) {
    if (!isPage) return new NextResponse('invalid beta path', { status: 404, headers: { ...commonHeaders, 'content-type': 'text/plain; charset=utf-8' } });
    return new NextResponse(unavailableHtml(undefined, 'invalid'), {
      status: 404,
      headers: { ...commonHeaders, 'content-type': 'text/html; charset=utf-8' },
    });
  }

  const resolved = await resolveBetaUpstream(parsed.pr, deps);
  if (!resolved.ok) {
    const status = resolved.reason === 'closed' ? 410 : resolved.reason === 'error' ? 503 : 404;
    if (!isPage) {
      return new NextResponse('beta preview unavailable', {
        status,
        headers: { ...commonHeaders, 'content-type': 'text/plain; charset=utf-8' },
      });
    }
    return new NextResponse(unavailableHtml(parsed.pr, resolved.reason, parsed.returnPath), {
      status,
      headers: { ...commonHeaders, 'content-type': 'text/html; charset=utf-8' },
    });
  }

  const target = new URL(request.nextUrl.pathname + request.nextUrl.search, resolved.upstream);
  return NextResponse.rewrite(target);
}
