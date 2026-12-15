// Local development uses the checkout. Hosted catalogs are read together at one immutable ref.
import { frames as localFrames } from './local-catalog.mjs';

const source = 'GlassworksHQ/glassworks';
const stages = new Set(['stable', 'beta', 'alpha', 'development', 'planned']);
export function frame(data, id) {
  if (
    !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(id) ||
    data.id !== id ||
    typeof data.name !== 'string' ||
    !data.name.trim() ||
    data.name.length > 90 ||
    !stages.has(data.status)
  )
    throw Error('Invalid frame');
  return { id, name: data.name, status: data.status };
}
export async function catalog(isLocal) {
  if (isLocal) return { sha: null, frames: localFrames.map((f) => frame(f, f.id)) };
  const key = new Request('https://gather.glassworks.dev/cache/catalog');
  const prior = await caches.default.match(key);
  if (prior) return prior.json();
  async function read(url) {
    const response = await fetch(url, {
      headers: { 'User-Agent': 'Glassworks-Gather' },
      redirect: 'manual',
      signal: AbortSignal.timeout(8000),
    });
    if (!response.ok) throw Error('Catalog unavailable');
    return response.json();
  }
  // Avoid downloading the recursive tree of the entire monorepo on a cold start.
  const api = 'https://api.github.com/repos/' + source;
  const { sha } = await read(api + '/commits/main');
  if (!/^[a-f0-9]{40}$/.test(sha)) throw Error('Invalid commit');
  const entries = await read(api + '/contents/frames?ref=' + sha);
  const ids = entries.filter((e) => e.type === 'dir').map((e) => e.name);
  if (!ids.length || ids.length > 35 || ids.some((id) => !/^[a-z0-9][a-z0-9.-]{0,80}$/.test(id)))
    throw Error('Unexpected frame directory');
  const frames = await Promise.all(
    ids.map(async (id) =>
      frame(
        await read('https://raw.githubusercontent.com/' + source + '/' + sha + '/frames/' + id + '/design/frame.json'),
        id,
      ),
    ),
  );
  const result = { sha, frames };
  await caches.default.put(key, Response.json(result, { headers: { 'Cache-Control': 'max-age=300' } }));
  return result;
}
