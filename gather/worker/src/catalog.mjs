// Local development uses the checkout. Hosted catalogs are read together at one immutable ref.
import { frames as localFrames } from './local-catalog.mjs';
import { catalogScripts } from '../../checks/frames.mjs';
import { kilnRoutes } from './kiln.mjs';
import { frameAsset } from './github.mjs';

const source = 'GlassworksHQ/glassworks';
const stages = new Set(['stable', 'beta', 'alpha', 'development', 'planned']);
export function frame(data, id, kiln = null) {
  if (
    !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(id) ||
    data.id !== id ||
    typeof data.name !== 'string' ||
    !data.name.trim() ||
    data.name.length > 90 ||
    !stages.has(data.status)
  )
    throw Error('Invalid frame');
  const { width, height } = data.display || {};
  const api = data.boot?.androidApi;
  return {
    id,
    name: data.name,
    brand: typeof data.brand === 'string' ? data.brand.slice(0, 60) : undefined,
    status: data.status,
    summary: typeof data.summary === 'string' ? data.summary.slice(0, 240) : '',
    display: Number.isSafeInteger(width) && Number.isSafeInteger(height) ? { width, height } : null,
    api: Number.isSafeInteger(api) ? api : null,
    model: data.model,
    image: data.render === 'render.webp' || data.image === true,
    scripts: catalogScripts(id, data.name, data.gather),
    kiln,
  };
}
const routed = (list) => {
  const route = kilnRoutes(list.map((entry) => entry.data));
  return list.filter(({ data }) => data.kind !== 'tested').map(({ data, id }) => frame(data, id, route(data)));
};
const bundled = { sha: null, frames: routed(localFrames.map((data) => ({ data, id: data.id }))) };

export async function catalog(isLocal, ctx, token) {
  if (isLocal) return bundled;
  const key = new Request('https://gather.glassworks.dev/cache/catalog-v7');
  let prior;
  try {
    const cached = await caches.default.match(key);
    if (cached) prior = await cached.json();
  } catch {
    /* A cache outage must not prevent joining or creating a room. */
  }
  // A public probe can hit GitHub's shared edge IP limit. A signed-in
  // workspace may retry immediately, without delaying the first render.
  if (!prior || prior.refreshAt <= Date.now() || (token && prior.fallback && !prior.authRetry)) {
    ctx.waitUntil(refresh(key, prior, token));
  }
  return prior || { ...bundled, fallback: true };
}

async function refresh(key, prior, token) {
  let result;
  try {
    result = await fetchCatalog(token);
  } catch (error) {
    // Only log the stage and status, never request URLs, payloads or credentials.
    console.warn('Frame refresh failed', error.stage || 'validation', error.status || 0);
    result = { ...(prior || bundled), fallback: true, authRetry: !!token };
  }
  try {
    const refreshAt = Date.now() + (result.fallback ? 60000 : 300000);
    await caches.default.put(
      key,
      Response.json({ ...result, refreshAt }, { headers: { 'Cache-Control': 'max-age=86400' } }),
    );
  } catch {
    console.warn('Frame catalog cache unavailable');
  }
}

async function fetchCatalog(token) {
  async function read(url, stage) {
    const headers = { 'User-Agent': 'Glassworks-Gather' };
    if (token && url.startsWith(api + '/')) headers.Authorization = 'Bearer ' + token;
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- every URL is built from the fixed source repository and a validated sha or frame id
    const response = await fetch(url, {
      headers,
      redirect: 'manual',
      signal: AbortSignal.timeout(7000),
    });
    if (!response.ok) throw Object.assign(Error('Catalog unavailable'), { stage, status: response.status });
    return response.json();
  }
  const api = 'https://api.github.com/repos/' + source;
  const {
    object: { sha },
  } = await read(api + '/git/ref/heads/main', 'revision');
  if (!/^[a-f0-9]{40}$/.test(sha)) throw Error('Invalid commit');
  const entries = await read(api + '/contents/frames?ref=' + sha, 'directory');
  const ids = entries.filter((e) => e.type === 'dir').map((e) => e.name);
  if (!ids.length || ids.length > 35 || ids.some((id) => !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(id)))
    throw Error('Unexpected frame directory');
  const list = await Promise.all(
    ids.map(async (id) => ({
      id,
      data: await read(
        'https://raw.githubusercontent.com/' + source + '/' + sha + '/frames/' + id + '/design/frame.json',
        'frame',
      ),
    })),
  );
  return { sha, frames: routed(list) };
}

// Serve the screen from the same commit as the model, including frames added
// since the last Worker deployment. No credentials leave the Worker.
export async function frameScreen(sha, id, ctx) {
  const data = await catalog(false, ctx);
  if (data.sha !== sha || !data.frames.some((f) => f.id === id && f.image)) return new Response(null, { status: 404 });
  const response = await frameAsset(sha, id, 'render.webp');
  if (!response.ok || !['image/webp', 'application/octet-stream'].includes(response.headers.get('Content-Type')))
    return new Response(null, { status: 404 });
  return new Response(response.body, {
    headers: {
      'Content-Type': 'image/webp',
      'Cache-Control': 'public, max-age=86400, immutable',
      'X-Content-Type-Options': 'nosniff',
    },
  });
}
