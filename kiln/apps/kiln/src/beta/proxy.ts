// Same-origin /beta/<pr> proxy for kiln.glassworks.dev.
// Because /beta/<pr> shares kiln.glassworks.dev's origin (ADB key, IndexedDB backups, WebUSB permissions,
// Gather service, and Refract allowlist), ONLY maintainer-dispatched builds verified through GitHub
// Deployments (open same-repo PR targeting main, current head SHA, github-actions[bot] kiln-beta
// deployment with state=success and a *.vercel.app upstream) may be proxied.
import { NextResponse, type NextRequest } from 'next/server';
import { REPO } from '../app/api/release/lines';
import en from '../i18n/catalogs/kiln/en.json';

const t = (key: keyof typeof en, pr?: number): string => en[key].replace('{pr}', String(pr ?? ''));

const BETA_PATH = /^\/beta\/([1-9]\d{0,8})(?:\/(.*))?$/;
const VERCEL_ORIGIN = /^https:\/\/[a-z0-9-]+\.vercel\.app$/;
const FRAME_SEGMENT = /^[a-z0-9][a-z0-9.-]{0,80}$/;
const SHA_RE = /^[0-9a-f]{40}$/;
const SUBRESOURCE_PREFIX = /^(?:_next|assets|api)(?:\/|$)/;
const BOT_LOGIN = 'github-actions[bot]';
const MAINTAINER_ASSOC = new Set(['OWNER', 'MEMBER', 'COLLABORATOR']);

const HIT_TTL_MS = 30_000;
const MISS_TTL_MS = 10_000;
const ERROR_TTL_MS = 5_000;
const MAX_CACHE = 64;
const MAX_STATUS_CHECKS = 5;

export type UnavailableReason = 'invalid' | 'closed' | 'ineligible' | 'not-found' | 'no-build' | 'error';

export type BetaResolution =
  | { ok: true; upstream: string; sha: string }
  | { ok: false; reason: UnavailableReason; sha?: string };

export interface ParsedBetaPath {
  pr: number;
  rest: string;
  frame?: string;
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
  const match = BETA_PATH.exec(pathname);
  if (!match?.[1]) return undefined;
  const pr = Number(match[1]);
  if (!Number.isSafeInteger(pr) || pr < 1 || pr > 999_999_999) return undefined;
  const rest = match[2] ?? '';
  const subresource = SUBRESOURCE_PREFIX.test(rest);
  const first = rest.split('/')[0] ?? '';
  const frame = !subresource && FRAME_SEGMENT.test(first) ? first : undefined;
  return { pr, rest, frame, subresource };
}

interface CacheEntry {
  value: BetaResolution;
  until: number;
}

const cache = new Map<number, CacheEntry>();
let refusedToken: string | undefined;

export function clearBetaProxyCache(): void {
  cache.clear();
  refusedToken = undefined;
}

function cachePut(pr: number, value: BetaResolution, now: number): void {
  const ttl = value.ok ? HIT_TTL_MS : value.reason === 'error' ? ERROR_TTL_MS : MISS_TTL_MS;
  cache.delete(pr);
  cache.set(pr, { value, until: now + ttl });
  while (cache.size > MAX_CACHE) {
    const oldest = cache.keys().next().value;
    if (oldest === undefined) break;
    cache.delete(oldest);
  }
}

export interface ResolveDeps {
  fetch?: typeof fetch;
  token?: string;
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
  creator?: { login?: unknown };
  payload?: { upstream?: unknown; route?: unknown };
}

interface GitHubDeploymentStatus {
  state?: unknown;
  creator?: { login?: unknown };
}

export async function resolveBetaUpstream(pr: number, deps: ResolveDeps = {}): Promise<BetaResolution> {
  const now = deps.now ?? Date.now;
  if (!deps.skipCache) {
    const hit = cache.get(pr);
    if (hit && hit.until > now()) return hit.value;
    if (hit) cache.delete(pr);
  }
  const get = deps.fetch ?? fetch;
  const token = deps.token ?? process.env.RELEASE_GITHUB_TOKEN;
  const store = (result: BetaResolution): BetaResolution => {
    if (!deps.skipCache) cachePut(pr, result, now());
    return result;
  };
  try {
    const pullRes = await githubGet(`/pulls/${pr}`, {}, get, token);
    if (pullRes.status === 404) return store({ ok: false, reason: 'not-found' });
    if (!pullRes.ok) return store({ ok: false, reason: 'error' });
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

    const depRes = await githubGet('/deployments', { sha, task: 'kiln-beta', per_page: '20' }, get, token);
    if (!depRes.ok) return store({ ok: false, reason: 'error', sha });
    const list = (await depRes.json()) as GitHubDeployment[];
    if (!Array.isArray(list)) return store({ ok: false, reason: 'error', sha });

    const prefix = `kiln-beta-${pr}-`;
    const exact = `kiln-beta-${pr}`;
    const candidates = list.filter(
      (entry) =>
        entry.task === 'kiln-beta' &&
        entry.sha === sha &&
        entry.creator?.login === BOT_LOGIN &&
        typeof entry.environment === 'string' &&
        (entry.environment === exact || entry.environment.startsWith(prefix)) &&
        typeof entry.id === 'number' &&
        Number.isSafeInteger(entry.id) &&
        isVerifiedVercelOrigin(entry.payload?.upstream),
    );

    for (const entry of candidates.slice(0, MAX_STATUS_CHECKS)) {
      const statusRes = await githubGet(`/deployments/${entry.id as number}/statuses`, { per_page: '1' }, get, token);
      if (!statusRes.ok) continue;
      const statuses = (await statusRes.json()) as GitHubDeploymentStatus[];
      const latest = Array.isArray(statuses) ? statuses[0] : undefined;
      if (latest?.state === 'success' && latest.creator?.login === BOT_LOGIN) {
        return store({ ok: true, upstream: entry.payload!.upstream as string, sha });
      }
    }
    return store({ ok: false, reason: 'no-build', sha });
  } catch {
    return store({ ok: false, reason: 'error' });
  }
}

export function unavailableHtml(pr: number | undefined, reason: UnavailableReason, frame?: string): string {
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
  const backHref = frame ? `/${frame}` : '/';
  const backLabel = frame ? t('beta.unavailable.backPanel') : t('beta.unavailable.backHome');
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex,nofollow">
<title>${title} · Kiln</title>
<style>
  :root { color-scheme: light dark; --bg: #0b0c0e; --card: #14161a; --fg: #f3f4f6; --muted: #a1a8b3; --edge: rgba(255,255,255,.12); --accent: #f07b55; }
  @media (prefers-color-scheme: light) {
    :root { --bg: #f6f7f9; --card: #ffffff; --fg: #14171d; --muted: #5a6270; --edge: rgba(20,23,29,.12); --accent: #d95a32; }
  }
  * { box-sizing: border-box; }
  body { margin: 0; min-height: 100dvh; display: grid; place-items: center; padding: 24px; background: var(--bg); color: var(--fg); font: 400 15px/1.55 system-ui, -apple-system, sans-serif; }
  main { width: min(100%, 480px); padding: 28px; border-radius: 20px; background: var(--card); border: 1px solid var(--edge); }
  small { display: block; font-size: 11px; letter-spacing: .12em; text-transform: uppercase; color: var(--muted); margin-bottom: 10px; }
  h1 { margin: 0 0 10px; font-size: 22px; font-weight: 500; letter-spacing: -.02em; line-height: 1.25; }
  p { margin: 0 0 22px; color: var(--muted); }
  a { display: inline-flex; align-items: center; gap: 8px; padding: 10px 18px; border-radius: 999px; background: var(--accent); color: #fff; text-decoration: none; font-weight: 500; font-size: 14px; }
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
    return new NextResponse(unavailableHtml(parsed.pr, resolved.reason, parsed.frame), {
      status,
      headers: { ...commonHeaders, 'content-type': 'text/html; charset=utf-8' },
    });
  }

  const target = new URL(request.nextUrl.pathname + request.nextUrl.search, resolved.upstream);
  return NextResponse.rewrite(target);
}
