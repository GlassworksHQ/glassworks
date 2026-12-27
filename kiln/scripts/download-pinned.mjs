import { createHash } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';

// F-Droid's primary mirrors carry the same repository path under /fdroid.
// https://f-droid.org/en/docs/Running_a_Mirror/
function sources(url) {
  if (!url.startsWith('https://f-droid.org/repo/')) return [url, url, url];
  const { pathname } = new URL(url);
  return [url, `https://plug-mirror.rcac.purdue.edu/fdroid${pathname}`, `https://ftp.agdsn.de/fdroid${pathname}`];
}

async function download(url, sha256) {
  const r = await fetch(url, {
    signal: AbortSignal.timeout(30_000),
    headers: { 'user-agent': 's1-unleashed-installer-build' },
  });
  if (!r.ok) {
    await r.body?.cancel();
    throw new Error(`HTTP ${r.status}`);
  }
  const data = Buffer.from(await r.arrayBuffer());
  const actual = createHash('sha256').update(data).digest('hex');
  if (actual !== sha256) throw new Error(`BAD SHA-256 ${actual}, expected ${sha256}`);
  return { data, url };
}

export async function downloadPinned({ name, url, sha256 }) {
  for (const [attempt, source] of sources(url).entries()) {
    // Switch mirrors immediately. Give a single upstream time to recover.
    if (attempt && source === url) await delay(500 * attempt);
    try {
      return await download(source, sha256);
    } catch (error) {
      console.warn(`${name} attempt ${attempt + 1} (${new URL(source).host}): ${error.message}`);
    }
  }
  throw new Error(`Could not download a verified copy of ${name}`);
}
