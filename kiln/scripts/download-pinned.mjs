import { createHash } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';

// F-Droid's primary mirrors carry the same repository path under /fdroid.
// https://f-droid.org/en/docs/Running_a_Mirror/
const FDROID = 'https://f-droid.org';
const MIRRORS = ['https://plug-mirror.rcac.purdue.edu', 'https://ftp.agdsn.de'];
const GITHUB = 'https://github.com';
const RAW_GITHUB = 'https://raw.githubusercontent.com';
const SOURCES = [GITHUB, RAW_GITHUB, FDROID, ...MIRRORS];
// The same release file hosts as Refract. Only GitHub downloads may redirect there.
const RELEASES = [GITHUB, 'https://release-assets.githubusercontent.com', 'https://objects.githubusercontent.com'];
const MAX_BYTES = 12 * 1024 * 1024; // Largest pin: Magisk v31.1, 10,679,283 bytes.

function trusted(parsed, origins) {
  const origin = origins.find((allowed) => allowed === parsed.origin);
  if (!origin || parsed.protocol !== 'https:' || parsed.username || parsed.password) {
    throw new Error('Untrusted download URL');
  }
  // Assign the path separately so even a path starting with // cannot change the host.
  const target = new URL(origin);
  target.pathname = parsed.pathname;
  target.search = parsed.search;
  return target;
}

async function readBounded(body) {
  const chunks = [];
  let size = 0;
  // Leaving the async iterator early cancels the stream, even without a Content-Length.
  for await (const chunk of body) {
    size += chunk.byteLength;
    if (size > MAX_BYTES) throw new Error('Download exceeds 12 MiB');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks, size);
}

function fetchFrom(target, allowed, signal) {
  if (allowed.includes(target.origin)) {
    return fetch(target.href, {
      signal, redirect: 'manual', headers: { 'user-agent': 's1-unleashed-installer-build' },
    });
  }
  throw new Error('Untrusted download URL');
}

async function download(source, sha256) {
  const signal = AbortSignal.timeout(30_000);
  const redirects = source.origin === GITHUB ? RELEASES : source.origin === RAW_GITHUB ? [] : [FDROID, ...MIRRORS];
  let target = source;
  for (let hop = 0; hop < 4; hop++) {
    const r = await fetchFrom(target, hop === 0 ? SOURCES : redirects, signal);
    if (!r.ok) {
      await r.body?.cancel();
      const location = r.headers.get('location');
      if (![301, 302, 303, 307, 308].includes(r.status) || !location) throw new Error(`HTTP ${r.status}`);
      target = trusted(new URL(location, target), redirects);
      continue;
    }
    const data = await readBounded(r.body);
    const actual = createHash('sha256').update(data).digest('hex');
    if (actual !== sha256) throw new Error(`BAD SHA-256 ${actual}, expected ${sha256}`);
    return data;
  }
  throw new Error('Too many redirects');
}

export async function downloadPinned({ name, url, sha256 }) {
  const primary = trusted(new URL(url), SOURCES);
  const sources = primary.origin === FDROID && primary.pathname.startsWith('/repo/')
    ? [primary, ...MIRRORS.map((host) => new URL('/fdroid' + primary.pathname, host))]
    : [primary, primary, primary];
  for (const [attempt, source] of sources.entries()) {
    // Switch mirrors immediately. Give a single upstream time to recover.
    if (attempt && source === primary) await delay(500 * attempt);
    try {
      const data = await download(source, sha256);
      return { data, url: source.href };
    } catch (error) {
      console.warn(`${name} attempt ${attempt + 1} (${source.host}): ${error.message}`);
    }
  }
  throw new Error(`Could not download a verified copy of ${name}`);
}
