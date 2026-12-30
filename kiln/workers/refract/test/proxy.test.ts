// The Worker in workerd (Miniflare), with wrangler.json's settings and a fake GitHub behind it: the
// releases URL redirects to a file host that serves bytes, ranges and If-Range the way GitHub's does.
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { join } from 'node:path';
import { build } from 'esbuild';
import { Miniflare, type MiniflareOptions, type Request as MfRequest, Response as MfResponse } from 'miniflare';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import allowlist from '../allowlist.json';
import lines from '../releases.json';

const dir = join(__dirname, '..');
const config = JSON.parse(readFileSync(join(dir, 'wrangler.json'), 'utf8'));
const KILN = 'https://kiln.glassworks.dev';
const IMG = 'glass-panes/mirror-android-2/system.img';
const SUMS = 'glass-panes/mirror-android-2/SHA256SUMS';
const USERDATA = 'glass-panes/mirror-android-2/userdata.sparse';
const KEY = 'glass-panes/project-key/adbkey';
const SUMS_TEXT =
  'bdb6b8445296666162256affa968d590075f56a8ad2229930f8502b9703e35c1  system.img\n' +
  '74b1f57ac20ce7c56065083a2bc3ddd283493be29d851fd04efc156ec96cf908  userdata.sparse\n';
const ETAG = '"0xFAKE"';
/** Stands in for the published key: the test pins these bytes' hash in a copy of the allowlist entry. */
const KEY_BYTES = new TextEncoder().encode('-----BEGIN PRIVATE KEY-----\nnot a real key\n-----END PRIVATE KEY-----\n');
const TIMEOUT_MS = 300;
const limit = (name: string): number => config.ratelimits.find((r: { name: string }) => r.name === name).simple.limit;
const FULL = limit('FULL_DOWNLOADS');
const RESUMES = limit('RESUMES');
const SMALL = limit('SMALL_FILES');
const DATE = 'Thu, 05 Nov 2026 00:58:46 GMT';

/** A release file the fake host serves: its length and the byte at each offset. */
interface FakeFile { size: number; byte: (i: number) => number }
const sums: FakeFile = { size: SUMS_TEXT.length, byte: (i) => SUMS_TEXT.charCodeAt(i) };
const pattern: FakeFile = { size: allowlist[IMG].size, byte: (i) => i % 251 };
const apkFile: FakeFile = { size: 100_000, byte: (i) => (i * 7) % 256 };
const pick = (f: FakeFile, from: number, to: number) => Uint8Array.from({ length: to - from + 1 }, (_, k) => f.byte(from + k));
/** The bytes from..to, made 64 KiB at a time as they are read, so a whole image never sits in memory. */
function stream(f: FakeFile, from: number, to: number): ReadableStream<Uint8Array> {
  let at = from;
  return new ReadableStream({
    pull(c) {
      const end = Math.min(at + 65535, to);
      c.enqueue(pick(f, at, end));
      at = end + 1;
      if (at > to) c.close();
    },
  });
}

let files: Record<string, FakeFile>;
let honoursIfRange: boolean;
let releases: (req: MfRequest) => MfResponse | Promise<MfResponse> | undefined;
const seen: MfRequest[] = [];

/** What raw.githubusercontent.com sends for a repository file: the bytes, or a test's own answer. */
let raw: (req: MfRequest) => MfResponse;

async function github(req: MfRequest): Promise<MfResponse> {
  seen.push(req);
  const url = new URL(req.url);
  const hit = await releases(req);
  if (hit) return hit;
  if (url.host === 'raw.githubusercontent.com') return raw(req);
  if (url.host === 'github.com') {
    const name = url.pathname.split('/').pop()!;
    return new MfResponse(null, { status: 302, headers: { Location: `https://release-assets.githubusercontent.com/fake/${name}?sig=x` } });
  }
  const f = files[url.pathname.split('/').pop()!];
  if (url.host !== 'release-assets.githubusercontent.com' || !f) return new MfResponse('Not Found', { status: 404 });
  const common = { 'Content-Type': 'application/octet-stream', 'Accept-Ranges': 'bytes', ETag: ETAG };
  const ifRange = req.headers.get('If-Range');
  const m = /^bytes=(\d*)-(\d*)$/.exec(req.headers.get('Range') ?? '');
  if (!m || (honoursIfRange && ifRange !== null && ifRange !== ETAG)) {
    const body = req.method === 'HEAD' ? null : stream(f, 0, f.size - 1);
    return new MfResponse(body, { headers: { ...common, 'Content-Length': String(f.size) } });
  }
  const from = m[1] ? Number(m[1]) : Math.max(0, f.size - Number(m[2]));
  const to = m[1] && m[2] ? Math.min(Number(m[2]), f.size - 1) : f.size - 1;
  if (from >= f.size) return new MfResponse(null, { status: 416, headers: { 'Content-Range': `bytes */${f.size}` } });
  const range = { 'Content-Range': `bytes ${from}-${to}/${f.size}`, 'Content-Length': String(to - from + 1) };
  return new MfResponse(req.method === 'HEAD' ? null : stream(f, from, to), { status: 206, headers: { ...common, ...range } });
}

let script: string;
let mf: Miniflare;
const worker = (outboundService: MiniflareOptions['outboundService'], vars: Record<string, string> = { ...config.vars, UPSTREAM_TIMEOUT_MS: String(TIMEOUT_MS) }) =>
  new Miniflare({
    modules: true,
    script,
    compatibilityDate: config.compatibility_date,
    bindings: vars,
    ratelimits: Object.fromEntries(
      (config.ratelimits as { name: string; namespace_id: string; simple: { limit: number; period: 10 | 60 } }[]).map((r) => [
        r.name,
        { namespace_id: r.namespace_id, simple: r.simple },
      ]),
    ),
    outboundService,
  });
beforeAll(async () => {
  const out = await build({ entryPoints: [join(dir, config.main)], bundle: true, format: 'esm', write: false });
  script = out.outputFiles[0]!.text;
  mf = worker(github);
  await mf.ready;
}, 60_000);
afterAll(() => mf?.dispose());
beforeEach(() => {
  files = { 'system.img': pattern, SHA256SUMS: sums };
  honoursIfRange = true;
  releases = () => undefined;
  raw = () => new MfResponse(KEY_BYTES, { headers: { 'Content-Length': String(KEY_BYTES.length), 'Content-Type': 'text/plain; charset=utf-8' } });
  seen.length = 0;
});

/** A request from Kiln, from its own fresh address unless `ip` says otherwise, so rate limits don't carry over. */
const get = (path: string, init: { method?: string; headers?: Record<string, string>; ip?: string } = {}, on = mf) =>
  on.dispatchFetch(`https://refract.glassworks.dev/${path}`, {
    method: init.method,
    headers: { Origin: KILN, 'CF-Connecting-IP': init.ip ?? `198.51.100.${randomUUID()}`, ...init.headers },
  });

/**
 * A test that uses up a limit. Miniflare counts by clock minute and starts from zero at the next one, so the test begins only
 * where the whole of it fits: with less than [ROOM_MS] left, it waits for the next minute. These take under 100 ms in CI, and
 * Vitest stops one after 5 s.
 */
const ROOM_MS = 5_000;
const usesUpALimit = (name: string, run: () => Promise<void>) => it(name, async () => {
  const left = 60_000 - (Date.now() % 60_000);
  if (left < ROOM_MS) await new Promise((done) => setTimeout(done, left + 20));
  await run();
}, 2 * ROOM_MS);

describe('the allowlist', () => {
  it("streams an allowed asset from its release, following GitHub's redirect", async () => {
    const res = await get(SUMS);
    const body = Buffer.from(await res.arrayBuffer());
    expect(res.status).toBe(200);
    expect(createHash('sha256').update(body).digest('hex')).toBe(allowlist[SUMS].sha256);
    expect(res.headers.get('Content-Length')).toBe('159');
    expect(res.headers.get('Content-Disposition')).toBe('attachment; filename="SHA256SUMS"');
    expect(seen.map((r) => new URL(r.url).host)).toEqual(['github.com', 'release-assets.githubusercontent.com']);
    expect(seen[0]!.url).toBe('https://github.com/git-nimrod/glass-panes/releases/download/mirror-android-2/SHA256SUMS');
  });

  it("pins both images to the release's own SHA256SUMS", () => {
    expect(SUMS_TEXT).toContain(`${allowlist[IMG].sha256}  system.img`);
    // Kiln's Lemon Glass Panes install (#579) downloads userdata.sparse too
    expect(SUMS_TEXT).toContain(`${allowlist[USERDATA].sha256}  userdata.sparse`);
    expect(allowlist[USERDATA].size).toBe(154944572);
  });

  it("pins image 3's files to its own SHA256SUMS (read 2026-11-22), whose own hash is pinned too", () => {
    const sums3 = 'bd7f2e33599a2ceaac5e442fabcadf9a0aa5b31f3be4db2d2e1303711f4bec19  system.img\n' +
      '81eb5648ec0b5ed13d520e90c597c9ff50f3ea57524e9d9554c2a71dc94c521d  userdata.sparse\n';
    const at = (n: string) => allowlist[`glass-panes/mirror-android-3/${n}` as keyof typeof allowlist];
    expect(createHash('sha256').update(sums3).digest('hex')).toBe(at('SHA256SUMS').sha256);
    expect(sums3).toContain(`${at('system.img').sha256}  system.img`);
    expect(sums3).toContain(`${at('userdata.sparse').sha256}  userdata.sparse`);
    expect([at('system.img').size, at('userdata.sparse').size, at('SHA256SUMS').size]).toEqual([1074051108, 154952764, 159]);
  });

  it("pins lemonglass-panes-2ao-v1.0.1226's files to its own SHA256SUMS (read 2026-12-03), whose own hash is pinned too", () => {
    const sums = '7f5fcb462c90a0aba0a94756996e739e8774ae9dce1572aa9acae2ee16aabd65  system.img\n' +
      '81eb5648ec0b5ed13d520e90c597c9ff50f3ea57524e9d9554c2a71dc94c521d  userdata.sparse\n';
    const at = (n: string) => allowlist[`glass-panes/lemonglass-panes-2ao-v1.0.1226/${n}` as keyof typeof allowlist];
    expect(createHash('sha256').update(sums).digest('hex')).toBe(at('SHA256SUMS').sha256);
    expect(sums).toContain(`${at('system.img').sha256}  system.img`);
    expect(sums).toContain(`${at('userdata.sparse').sha256}  userdata.sparse`);
    expect([at('system.img').size, at('userdata.sparse').size, at('SHA256SUMS').size]).toEqual([1087125540, 154952764, 159]);
  });

  it.each(['nope', 'glass-panes/mirror-android-1/system.img', 'glass-panes/mirror-android-2/boot.img', 'https://example.com/x', '__proto__', 'toString', `${IMG}/`, IMG.toUpperCase()])(
    'answers 404 to %s and never asks GitHub',
    async (path) => {
      const res = await get(path);
      expect(res.status).toBe(404);
      await res.arrayBuffer();
      expect(seen).toEqual([]);
    },
  );

  it('refuses other methods', async () => {
    const res = await get(IMG, { method: 'POST' });
    expect(res.status).toBe(405);
    expect(res.headers.get('Allow')).toBe('GET, HEAD, OPTIONS');
    await res.arrayBuffer();
    expect(seen).toEqual([]);
  });
});

describe("GitHub's redirect", () => {
  it.each([
    ['another host', 'https://evil.example/system.img'],
    ['a look-alike host', 'https://release-assets.githubusercontent.com.evil.example/x'],
    ['plain http', 'http://release-assets.githubusercontent.com/fake/system.img'],
    ['another port', 'https://release-assets.githubusercontent.com:8443/fake/system.img'],
    ['no Location', null],
  ])('is refused when it points at %s, and nothing is fetched from there', async (_, location) => {
    releases = (req) =>
      new URL(req.url).host === 'github.com' ? new MfResponse(null, { status: 302, headers: location ? { Location: location } : {} }) : undefined;
    const res = await get(IMG, { headers: { Range: 'bytes=0-0' } });
    expect(res.status).toBe(502);
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    await res.arrayBuffer();
    expect(seen.map((r) => new URL(r.url).host)).toEqual(['github.com']);
  });

  it('is followed to objects.githubusercontent.com', async () => {
    releases = (req) => {
      const u = new URL(req.url);
      if (u.host === 'github.com') return new MfResponse(null, { status: 302, headers: { Location: 'https://objects.githubusercontent.com/o/SHA256SUMS' } });
      if (u.host === 'objects.githubusercontent.com') return new MfResponse(SUMS_TEXT, { headers: { 'Content-Length': '159' } });
      return undefined;
    };
    const res = await get(SUMS);
    expect(res.status).toBe(200);
    expect(await res.text()).toBe(SUMS_TEXT);
  });

  it('is refused after three redirects', async () => {
    releases = (req) => new MfResponse(null, { status: 302, headers: { Location: `${req.url}x` } });
    const res = await get(SUMS);
    expect(res.status).toBe(502);
    expect(await res.text()).toBe('GitHub redirected too many times\n');
    expect(seen).toHaveLength(4);
  });
});

describe('ranges, If-Range and HEAD', () => {
  it('passes a Range through, so Kiln can resume', async () => {
    const res = await get(IMG, { headers: { Range: 'bytes=850905800-' } });
    expect(res.status).toBe(206);
    expect(res.headers.get('Content-Range')).toBe('bytes 850905800-850905807/850905808');
    expect(res.headers.get('Content-Length')).toBe('8');
    expect([...new Uint8Array(await res.arrayBuffer())]).toEqual([...pick(pattern, 850905800, 850905807)]);
    expect(seen.map((r) => r.headers.get('Range'))).toEqual(['bytes=850905800-', 'bytes=850905800-']);
  });

  it.each([
    ['bytes=100-107', 206, 'bytes 101-108/159', 8],
    ['bytes=100-107', 206, 'bytes 100-107/159', 7],
    ['bytes=100-', 206, 'bytes 100-160/159', 61],
    ['bytes=-5', 206, 'bytes 0-4/159', 5],
    [undefined, 206, 'bytes 0-4/159', 5],
    ['bytes=0-4', 200, 'bytes 0-4/159', 159],
    ['bytes=0-4', 416, 'bytes */159', 0],
  ] as const)('refuses an inconsistent response to %s (%i, %s, length %i)', async (range, status, contentRange, length) => {
    releases = (req) => new URL(req.url).host === 'release-assets.githubusercontent.com'
      ? new MfResponse('x'.repeat(length), { status, headers: { 'Content-Range': contentRange, 'Content-Length': String(length) } })
      : undefined;
    const res = await get(SUMS, { headers: range ? { Range: range } : {} });
    expect(res.status).toBe(502);
    expect(res.headers.get('Content-Disposition')).toBeNull();
    expect(res.headers.get('Content-Range')).toBeNull();
    expect(await res.text()).toContain('range');
  });

  it.each([['bytes=-200', 0], ['bytes=-9', 150], ['bytes=100-999', 100]] as const)(
    'clips %s at the file boundaries', async (range, from) => {
      const res = await get(SUMS, { headers: { Range: range } });
      expect(res.status).toBe(206);
      expect(res.headers.get('Content-Range')).toBe(`bytes ${from}-158/159`);
      expect(await res.text()).toBe(SUMS_TEXT.slice(from));
    },
  );

  it('streams a matching range even if the upstream omits Content-Length', async () => {
    releases = (req) => new URL(req.url).host === 'release-assets.githubusercontent.com'
      ? new MfResponse(stream(sums, 100, 107), { status: 206, headers: { 'Content-Range': 'bytes 100-107/159' } })
      : undefined;
    const res = await get(SUMS, { headers: { Range: 'bytes=100-107' } });
    expect(res.status).toBe(206);
    expect(res.headers.get('Content-Range')).toBe('bytes 100-107/159');
    expect(await res.text()).toBe(SUMS_TEXT.slice(100, 108));
  });

  it('answers a range past the end with 416 and a plain reason, not a file', async () => {
    const res = await get(IMG, { headers: { Range: 'bytes=900000000-' } });
    expect(res.status).toBe(416);
    expect(res.headers.get('Content-Range')).toBe('bytes */850905808');
    expect(res.headers.get('Content-Type')).toBe('text/plain; charset=utf-8');
    expect(res.headers.get('Content-Disposition')).toBeNull();
    expect(await res.text()).toBe('the range starts past the end of the file\n');
  });

  it.each(['bytes=0-1,5-6', 'bytes=abc', 'bytes 0-1', 'items=0-1', 'bytes=-', 'bytes=8-7', 'bytes=-0'])(
    'answers 416 to Range %j without asking GitHub or sending the file',
    async (range) => {
      const res = await get(IMG, { headers: { Range: range } });
      expect(res.status).toBe(416);
      expect(res.headers.get('Content-Range')).toBe('bytes */850905808');
      expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
      expect((await res.arrayBuffer()).byteLength).toBeLessThan(100);
      expect(seen).toEqual([]);
    },
  );

  it('forwards If-Range, and resumes when the copy is the same', async () => {
    const res = await get(SUMS, { headers: { Range: 'bytes=100-', 'If-Range': ETAG } });
    expect(res.status).toBe(206);
    expect(await res.text()).toBe(SUMS_TEXT.slice(100));
    expect(seen.map((r) => r.headers.get('If-Range'))).toEqual([ETAG, ETAG]);
  });

  it('sends the whole file when If-Range names an older copy', async () => {
    const res = await get(SUMS, { headers: { Range: 'bytes=100-', 'If-Range': '"0xOLD"' } });
    expect(res.status).toBe(200);
    expect(await res.text()).toBe(SUMS_TEXT);
  });

  it('sends the whole file for an older copy even if GitHub ignores If-Range', async () => {
    honoursIfRange = false;
    const res = await get(SUMS, { headers: { Range: 'bytes=100-', 'If-Range': '"0xOLD"' } });
    expect(res.status).toBe(200);
    expect(await res.text()).toBe(SUMS_TEXT);
    expect(seen.map((r) => r.headers.get('Range'))).toEqual(['bytes=100-', 'bytes=100-', null, null]);
  });

  it('sends the whole file, without asking GitHub for a range, when If-Range is a date', async () => {
    const res = await get(SUMS, { headers: { Range: 'bytes=100-', 'If-Range': DATE } });
    expect(res.status).toBe(200);
    expect(await res.text()).toBe(SUMS_TEXT);
    expect(seen.every((r) => !r.headers.has('Range') && !r.headers.has('If-Range'))).toBe(true);
  });

  it.each(['bytes=0-0', 'bytes=abc'])('answers HEAD for the whole file, ignoring Range %j and If-Range', async (range) => {
    const res = await get(IMG, { method: 'HEAD', headers: { Range: range, 'If-Range': ETAG } });
    expect(res.status).toBe(200);
    expect(res.headers.get('Content-Length')).toBe('850905808');
    expect(res.headers.get('Content-Range')).toBeNull();
    expect(seen.every((r) => !r.headers.has('Range') && !r.headers.has('If-Range'))).toBe(true);
  });

  it('answers HEAD with the size and no body, from a HEAD upstream', async () => {
    const res = await get(IMG, { method: 'HEAD' });
    expect(res.status).toBe(200);
    expect(res.headers.get('Content-Length')).toBe('850905808');
    expect(res.headers.get('Accept-Ranges')).toBe('bytes');
    expect(res.headers.get('ETag')).toBe(ETAG);
    expect((await res.arrayBuffer()).byteLength).toBe(0);
    expect(seen.map((r) => r.method)).toEqual(['HEAD', 'HEAD']);
  });
});

describe('rate limits, per address', () => {
  usesUpALimit('allows FULL_DOWNLOADS full downloads a minute, then answers 429 with a reason Kiln can read', async () => {
    const ip = '198.51.100.7';
    for (let i = 0; i < FULL; i++) {
      const res = await get(SUMS, { ip });
      expect(res.status).toBe(200);
      await res.arrayBuffer();
    }
    const res = await get(SUMS, { ip });
    expect(res.status).toBe(429);
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(res.headers.get('Retry-After')).toBe('60');
    expect(await res.text()).toBe('too many downloads from your address; try again in a minute\n');
    expect(seen).toHaveLength(2 * FULL);
  });

  usesUpALimit('counts bytes=0- and a suffix range as full downloads', async () => {
    const ip = '198.51.100.8';
    for (const range of ['bytes=0-', 'bytes=-10', 'bytes=0-15']) await (await get(SUMS, { ip, headers: { Range: range } })).arrayBuffer();
    expect((await get(SUMS, { ip, headers: { Range: 'bytes=0-' } })).status).toBe(429);
  });

  usesUpALimit('keeps resumes working after the full downloads are used up', async () => {
    const ip = '198.51.100.9';
    for (let i = 0; i <= FULL; i++) await (await get(IMG, { ip, headers: { Range: 'bytes=0-0' } })).arrayBuffer();
    const res = await get(IMG, { ip, headers: { Range: 'bytes=850905800-' } });
    expect(res.status).toBe(206);
    await res.arrayBuffer();
  });

  usesUpALimit('allows RESUMES resumes a minute', async () => {
    const ip = '198.51.100.10';
    for (let i = 0; i < RESUMES; i++) {
      const res = await get(IMG, { ip, headers: { Range: `bytes=${850905800 - i}-` } });
      expect(res.status).toBe(206);
      await res.arrayBuffer();
    }
    const res = await get(IMG, { ip, headers: { Range: 'bytes=850905800-' } });
    expect(res.status).toBe(429);
    expect(await res.text()).toBe('too many resumed downloads from your address; try again in a minute\n');
  });

  usesUpALimit('counts a resume that becomes the whole file as a full download too', async () => {
    const ip = '198.51.100.14';
    for (let i = 0; i < FULL; i++) await (await get(SUMS, { ip })).arrayBuffer();
    const res = await get(SUMS, { ip, headers: { Range: 'bytes=100-', 'If-Range': '"0xOLD"' } });
    expect(res.status).toBe(429);
    expect(await res.text()).toBe('too many downloads from your address; try again in a minute\n');
  });

  usesUpALimit('counts a range with a date If-Range as a full download', async () => {
    const ip = '198.51.100.15';
    for (let i = 0; i < FULL; i++) await (await get(SUMS, { ip, headers: { Range: 'bytes=100-', 'If-Range': DATE } })).arrayBuffer();
    expect((await get(SUMS, { ip, headers: { Range: 'bytes=100-' } })).status).toBe(206);
    expect((await get(SUMS, { ip })).status).toBe(429);
  });

  it("doesn't count HEAD, the index or a preflight", async () => {
    const ip = '198.51.100.11';
    for (let i = 0; i < 5; i++) {
      for (const [path, method] of [[IMG, 'HEAD'], ['', 'GET'], [IMG, 'OPTIONS']] as const) await (await get(path, { ip, method })).arrayBuffer();
    }
    expect((await get(SUMS, { ip })).status).toBe(200);
  });

  usesUpALimit("keeps one address's limit off another's", async () => {
    for (let i = 0; i <= FULL; i++) await (await get(SUMS, { ip: '198.51.100.12' })).arrayBuffer();
    expect((await get(SUMS, { ip: '198.51.100.13' })).status).toBe(200);
  });
});

describe('CORS', () => {
  it('lets Kiln read the bytes and the range headers', async () => {
    const res = await get(IMG, { method: 'HEAD' });
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(res.headers.get('Access-Control-Expose-Headers')).toBe('Content-Length, Content-Range, Accept-Ranges, ETag, Link, Retry-After');
    expect(res.headers.get('Vary')).toBe('Origin');
  });

  it.each(['http://localhost:5174', 'http://localhost:5173'])("allows Kiln's local dev server %s", async (origin) => {
    const res = await get(IMG, { method: 'HEAD', headers: { Origin: origin } });
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(origin);
  });

  it.each(['https://evil.example', 'https://kiln.glassworks.dev.evil.example', 'null'])('gives %s no CORS headers', async (origin) => {
    const res = await get(IMG, { method: 'HEAD', headers: { Origin: origin } });
    expect(res.headers.get('Access-Control-Allow-Origin')).toBeNull();
    expect(res.headers.get('Access-Control-Expose-Headers')).toBeNull();
  });

  it('answers a preflight for Range and If-Range from Kiln, without asking GitHub', async () => {
    const res = await get(IMG, { method: 'OPTIONS', headers: { 'Access-Control-Request-Method': 'GET', 'Access-Control-Request-Headers': 'range' } });
    expect(res.status).toBe(204);
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(res.headers.get('Access-Control-Allow-Methods')).toBe('GET, HEAD');
    expect(res.headers.get('Access-Control-Allow-Headers')).toBe('Range, If-Range');
    expect(seen).toEqual([]);
  });

  it('answers a preflight from another origin without allowing it', async () => {
    const res = await get(IMG, { method: 'OPTIONS', headers: { Origin: 'https://evil.example' } });
    expect(res.headers.get('Access-Control-Allow-Origin')).toBeNull();
  });
});

describe('when the release changed or GitHub fails', () => {
  it('refuses a file whose size differs from the allowlist', async () => {
    files['system.img'] = { ...pattern, size: pattern.size + 1 };
    const res = await get(IMG, { method: 'HEAD' });
    expect(res.status).toBe(502);
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
  });

  it('refuses a range whose total differs from the allowlist', async () => {
    files['system.img'] = { ...pattern, size: pattern.size - 1 };
    const res = await get(IMG, { headers: { Range: 'bytes=0-15' } });
    expect(res.status).toBe(502);
    expect(await res.text()).toContain('the release changed');
  });

  it('refuses a body without a length', async () => {
    releases = () => new MfResponse(new ReadableStream({ start: (c) => (c.enqueue(new Uint8Array(3)), c.close()) }));
    const res = await get(SUMS);
    expect(res.status).toBe(502);
    await res.arrayBuffer();
  });

  it.each([404, 500, 503])('answers 502 when GitHub answers %i', async (status) => {
    releases = () => new MfResponse('upstream says no', { status });
    const res = await get(SUMS);
    expect(res.status).toBe(502);
    expect(await res.text()).toBe(`GitHub answered ${status}\n`);
  });

  it('answers 503 with Retry-After when GitHub rate-limits (429) and the API fallback is also unavailable', async () => {
    releases = (req) => {
      const host = new URL(req.url).host;
      if (host === 'github.com') return new MfResponse('too many', { status: 429, headers: { 'Retry-After': '42' } });
      if (host === 'api.github.com') return new MfResponse('rate limited', { status: 403 });
      return undefined;
    };
    const res = await get(SUMS);
    expect(res.status).toBe(503);
    expect(res.headers.get('Retry-After')).toBe('42');
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(await res.text()).toBe('GitHub answered 429\n');
  });

  it.each([undefined, '0', 'soon', '2040-11-06', 'Tue, 31 Nov 2040 08:49:37 GMT'])('defaults Retry-After to 15 s on GitHub 429 when GitHub sends %j', async (ra) => {
    releases = (req) => {
      const host = new URL(req.url).host;
      if (host === 'github.com') return new MfResponse('too many', { status: 429, headers: ra !== undefined ? { 'Retry-After': ra } : {} });
      if (host === 'api.github.com') return new MfResponse('rate limited', { status: 429 });
      return undefined;
    };
    const res = await get(SUMS);
    expect(res.status).toBe(503);
    expect(res.headers.get('Retry-After')).toBe('15');
    expect(await res.text()).toBe('GitHub answered 429\n');
  });

  it.each(['Tue, 06 Nov 2040 08:49:37 GMT', 'Tuesday, 06-Nov-40 08:49:37 GMT', 'Tue Nov  6 08:49:37 2040'])(
    'accepts the HTTP-date %s and sends a standard Retry-After date', async (date) => {
      releases = () => new MfResponse('busy', { status: 503, headers: { 'Retry-After': date } });
      const res = await get(SUMS);
      expect(res.status).toBe(503);
      expect(res.headers.get('Retry-After')).toBe('Tue, 06 Nov 2040 08:49:37 GMT');
      await res.text();
    },
  );

  it('answers 503 with Retry-After when GitHub answers 503 with a valid Retry-After, or when the file host answers 429', async () => {
    releases = () => new MfResponse('busy', { status: 503, headers: { 'Retry-After': '25' } });
    let res = await get(SUMS);
    expect(res.status).toBe(503);
    expect(res.headers.get('Retry-After')).toBe('25');
    expect(await res.text()).toBe('GitHub answered 503\n');

    releases = (req) => (new URL(req.url).host === 'release-assets.githubusercontent.com'
      ? new MfResponse('slow down', { status: 429, headers: { 'Retry-After': '20' } })
      : undefined);
    res = await get(SUMS);
    expect(res.status).toBe(503);
    expect(res.headers.get('Retry-After')).toBe('20');
    expect(await res.text()).toBe('GitHub answered 429\n');
  });

  it('answers 503 with Retry-After when raw.githubusercontent.com answers 429', async () => {
    raw = () => new MfResponse('slow down', { status: 429, headers: { 'Retry-After': '30' } });
    const res = await get(KEY);
    expect(res.status).toBe(503);
    expect(res.headers.get('Retry-After')).toBe('30');
    expect(await res.text()).toBe('GitHub answered 429\n');
  });

  it("answers 502 when GitHub can't be reached", async () => {
    const down = worker({ node: (_req: IncomingMessage, res: ServerResponse) => res.socket?.destroy() });
    try {
      const res = await get(SUMS, {}, down);
      expect(res.status).toBe(502);
      expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
      expect(await res.text()).toBe('GitHub could not be reached\n');
    } finally {
      await down.dispose();
    }
  });

  it('waits 30 s for GitHub when UPSTREAM_TIMEOUT_MS is missing, instead of failing every request', async () => {
    const { UPSTREAM_TIMEOUT_MS: _, ...vars } = config.vars;
    const bare = worker(github, vars);
    try {
      const res = await get(SUMS, {}, bare);
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(SUMS_TEXT);
    } finally {
      await bare.dispose();
    }
  });

  it("answers 502 when GitHub doesn't send headers in time", async () => {
    releases = () => new Promise((resolve) => setTimeout(() => resolve(new MfResponse(SUMS_TEXT)), TIMEOUT_MS * 4));
    const res = await get(SUMS);
    expect(res.status).toBe(502);
    expect(await res.text()).toBe(`GitHub didn't answer within ${TIMEOUT_MS / 1000} s\n`);
  });

  it('lets a slow body run past the timeout once the headers are in', async () => {
    releases = (req) => {
      if (new URL(req.url).host === 'github.com') return undefined;
      const bytes = new TextEncoder().encode(SUMS_TEXT);
      return new MfResponse(
        new ReadableStream({
          async start(c) {
            c.enqueue(bytes.slice(0, 10));
            await new Promise((r) => setTimeout(r, TIMEOUT_MS * 3));
            c.enqueue(bytes.slice(10));
            c.close();
          },
        }),
        { headers: { 'Content-Length': '159' } },
      );
    };
    const res = await get(SUMS);
    expect(res.status).toBe(200);
    expect(await res.text()).toBe(SUMS_TEXT);
  });
});

describe('stores nothing', () => {
  it.each([
    ['an asset', SUMS, {}],
    ['a range', IMG, { headers: { Range: 'bytes=0-0' } }],
    ['HEAD', IMG, { method: 'HEAD' }],
    ['a miss', 'nope', {}],
    ['the index', '', {}],
    ['a preflight', IMG, { method: 'OPTIONS' }],
  ] as const)('marks %s Cache-Control: no-store', async (_, path, init) => {
    const res = await get(path, init);
    expect(res.headers.get('Cache-Control')).toBe('no-store');
    await res.arrayBuffer();
  });

  it("asks GitHub with Cloudflare's cache bypassed, on both hops", async () => {
    await (await get(IMG, { headers: { Range: 'bytes=0-0' } })).arrayBuffer();
    expect(seen).toHaveLength(2);
    for (const r of seen) expect(r.cf).toMatchObject({ cacheLevel: 'bypass', cacheControl: 'no-store' });
  });

  it('binds no storage (KV, R2, D1, Durable Objects, caches) in wrangler.json', () => {
    expect(Object.keys(config).sort()).toEqual(
      ['$schema', 'compatibility_date', 'main', 'name', 'preview_urls', 'ratelimits', 'routes', 'vars', 'workers_dev'].sort(),
    );
  });
});

describe('credit', () => {
  it('names the project with each file', async () => {
    const res = await get(IMG, { method: 'HEAD' });
    expect(res.headers.get('Link')).toBe(
      '<https://github.com/git-nimrod/glass-panes>; rel="author", ' +
        '<https://github.com/git-nimrod/glass-panes/releases/download/mirror-android-2/system.img>; rel="canonical"',
    );
  });

  it("lists every asset with its source and credit at /, with Refract's own address whatever the request's host", async () => {
    const res = await mf.dispatchFetch('http://localhost:8787/');
    expect(res.headers.get('Content-Type')).toBe('application/json; charset=utf-8');
    const index = (await res.json()) as { assets: { id: string; url: string; source: string; size: number; sha256: string; credit: { line: string } }[] };
    expect(index.assets.map((a) => a.id)).toEqual(Object.keys(allowlist));
    expect(index.assets[0]).toMatchObject({
      url: `https://refract.glassworks.dev/${IMG}`,
      source: 'https://github.com/git-nimrod/glass-panes/releases/download/mirror-android-2/system.img',
      size: 850905808,
      sha256: allowlist[IMG].sha256,
      credit: { name: 'git-nimrod', project: 'Lemon Glass Panes', line: 'Built by git-nimrod as part of Lemon Glass Panes.' },
    });
    expect(seen).toEqual([]);
  });

  it('answers HEAD / without a body', async () => {
    const res = await get('', { method: 'HEAD' });
    expect(res.status).toBe(200);
    expect((await res.arrayBuffer()).byteLength).toBe(0);
  });
});

describe('a file from a repository at a pinned commit', () => {
  // the Worker under test pins the real key's size and hash; this one pins KEY_BYTES' instead
  const pinned = { ...allowlist[KEY], size: KEY_BYTES.length, sha256: createHash('sha256').update(KEY_BYTES).digest('hex') };
  let fake: Miniflare;
  beforeAll(async () => {
    const out = await build({
      entryPoints: [join(dir, config.main)], bundle: true, format: 'esm', write: false,
      plugins: [{ name: 'allowlist', setup(b) { b.onLoad({ filter: /allowlist\.json$/ }, () => ({ loader: 'json', contents: JSON.stringify({ ...allowlist, [KEY]: pinned }) })); } }],
    });
    fake = new Miniflare({ modules: true, script: out.outputFiles[0]!.text, compatibilityDate: config.compatibility_date,
      bindings: { ...config.vars, UPSTREAM_TIMEOUT_MS: String(TIMEOUT_MS) },
      ratelimits: Object.fromEntries((config.ratelimits as { name: string; namespace_id: string; simple: { limit: number; period: 10 | 60 } }[]).map((r) => [r.name, { namespace_id: r.namespace_id, simple: r.simple }])),
      outboundService: github });
    await fake.ready;
  }, 60_000);
  afterAll(() => fake?.dispose());

  it('the allowlist pins it at a full commit, small, with its hash', () => {
    expect(allowlist[KEY]).toMatchObject({ owner: 'git-nimrod', repo: 'glass-panes', commit: expect.stringMatching(/^[0-9a-f]{40}$/), path: 'mirror-app/android/project-key/adbkey', size: 1704 });
    expect(allowlist[KEY].sha256).toMatch(/^[0-9a-f]{64}$/);
  });

  it('sends it whole once its size and SHA-256 match, from raw.githubusercontent.com at the commit, a Range ignored', async () => {
    const res = await get(KEY, { headers: { Range: 'bytes=5-' } }, fake);
    expect(res.status).toBe(200);
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(KEY_BYTES);
    expect(res.headers.get('Content-Length')).toBe(String(KEY_BYTES.length));
    expect(res.headers.get('Content-Disposition')).toBe('attachment; filename="adbkey"');
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(res.headers.get('Cache-Control')).toBe('no-store');
    expect(seen.map((r) => r.url)).toEqual([`https://raw.githubusercontent.com/git-nimrod/glass-panes/${pinned.commit}/${pinned.path}`]);
    expect(seen[0]!.headers.get('Range')).toBeNull();
  });

  it('refuses a file that changed, a redirect, and a GitHub error, with nothing sent', async () => {
    raw = () => new MfResponse('-----BEGIN PRIVATE KEY-----\nswapped\n', { headers: { 'Content-Length': '35' } });
    let res = await get(KEY, {}, fake);
    expect(res.status).toBe(502);
    expect(await res.text()).toMatch(/the file changed/);
    raw = () => new MfResponse(null, { status: 302, headers: { Location: 'https://example.com/adbkey' } });
    res = await get(KEY, {}, fake);
    expect(res.status).toBe(502);
    expect(seen.some((r) => new URL(r.url).host === 'example.com')).toBe(false);
    raw = () => new MfResponse('nope', { status: 404 });
    expect((await get(KEY, {}, fake)).status).toBe(502);
  });

  it('a body that arrives after the header timeout is still sent: the timeout is for the headers only', async () => {
    // the first half at once, so the headers go out in time; the rest after twice the header timeout
    const half = KEY_BYTES.length >> 1;
    let step = 0;
    raw = () => new MfResponse(new ReadableStream({
      async pull(c) {
        if (step === 0) c.enqueue(KEY_BYTES.subarray(0, half));
        else if (step === 1) { await new Promise((r) => setTimeout(r, TIMEOUT_MS * 2)); c.enqueue(KEY_BYTES.subarray(half)); } else c.close();
        step++;
      },
    }, { highWaterMark: 0 }), { headers: { 'Content-Length': String(KEY_BYTES.length) } });
    const res = await get(KEY, {}, fake);
    expect(res.status).toBe(200);
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(KEY_BYTES);
  });

  it('is listed at / with its source at the commit', async () => {
    const index = (await (await fake.dispatchFetch('http://localhost:8787/')).json()) as { assets: { id: string; source: string }[] };
    expect(index.assets.find((a) => a.id === KEY)?.source).toBe(`https://raw.githubusercontent.com/git-nimrod/glass-panes/${pinned.commit}/mirror-app/android/project-key/adbkey`);
  });
});

describe("Glassworks' own release files (releases.json)", () => {
  const S1 = 'glassworks/v0.4.3/s1-kiosk-0.4.3.apk';
  const GENERIC = 'glassworks/generic-android-v1.2.3/glassworks-generic-android-armeabi-v7a-1.2.3.apk';
  const SUM_OF = (name: string) => `${'ab'.repeat(32)}  ${name}\n`;
  const text = (t: string): FakeFile => ({ size: t.length, byte: (i) => t.charCodeAt(i) });
  beforeEach(() => {
    files['s1-kiosk-0.4.3.apk'] = apkFile;
    files['glassworks-generic-android-armeabi-v7a-1.2.3.apk'] = apkFile;
    files['s1-kiosk-0.4.3.apk.sha256'] = text(SUM_OF('s1-kiosk-0.4.3.apk'));
  });

  it('is this repository only, with anchored tag patterns and {version} in every name', () => {
    expect(lines).toMatchObject({ owner: 'GlassworksHQ', repo: 'glassworks', prefix: 'glassworks' });
    expect(Object.keys(allowlist).some((id) => id.split('/')[0] === lines.prefix)).toBe(false);
    for (const l of lines.lines) {
      expect(l.tag).toMatch(/^\^.*\$$/);
      expect(new RegExp(`${l.tag}|`).exec('')!.length - 1, l.line).toBe(1);
      for (const a of l.assets) expect(a).toMatch(/^[A-Za-z0-9][A-Za-z0-9._-]*\{version\}[A-Za-z0-9._-]*\.apk$/);
    }
  });

  it.each([
    ['v0.4.3', 's1-kiosk-0.4.3.apk'],
    ['aqara-s1-plus-v1.12.0', 's1-kiosk-1.12.0.apk'],
    ['aqara-s1-plus-v1.3.0-beta.1', 's1-kiosk-1.3.0-beta.1.apk'],
    ['aqara-s1-plus-v1.3.0-beta.1', 's1-kiosk-1.3.0-beta.1.apk.sha256'],
    ['v0.4.3-beta.2', 's1-kiosk-0.4.3-beta.2.apk'],
    ['generic-android-v1.0.0', 'glassworks-generic-android-arm64-v8a-1.0.0.apk'],
    ['generic-android-v1.0.0', 'glassworks-generic-android-armeabi-v7a-1.0.0.apk'],
    ['generic-android-v1.3.0-beta.10', 'glassworks-generic-android-arm64-v8a-1.3.0-beta.10.apk'],
    ['generic-android-v1.3.0-beta.10', 'glassworks-generic-android-arm64-v8a-1.3.0-beta.10.apk.sha256'],
    ['generic-android-legacy-v0.2.0', 'glassworks-generic-android-legacy-arm64-v8a-0.2.0.apk'],
    ['generic-android-legacy-v0.2.0', 'glassworks-generic-android-legacy-armeabi-v7a-0.2.0.apk.sha256'],
    ['sonoff-nspanel-pro-120-v1.3.0-beta.1', 'glassworks-sonoff-nspanel-pro-120-arm64-v8a-1.3.0-beta.1.apk'],
    ['shelly-wall-display-x2i-v1.3.0-beta.1', 'glassworks-shelly-wall-display-x2i-arm64-v8a-1.3.0-beta.1.apk'],
  ])('admits %s %s, from this repository', async (tag, name) => {
    files[name] = name.endsWith('.sha256') ? text(SUM_OF(name)) : apkFile;
    const res = await get(`glassworks/${tag}/${name}`, { method: 'HEAD' });
    expect(res.status).toBe(200);
    expect(seen[0]!.url).toBe(`https://github.com/GlassworksHQ/glassworks/releases/download/${tag}/${name}`);
  });

  it("streams a line's APK from this repository's release, as an APK, and resumes it", async () => {
    const res = await get(S1);
    expect(res.status).toBe(200);
    expect(res.headers.get('Content-Type')).toBe('application/vnd.android.package-archive');
    expect(res.headers.get('Content-Length')).toBe('100000');
    expect(res.headers.get('Accept-Ranges')).toBe('bytes');
    expect(res.headers.get('Content-Disposition')).toBe('attachment; filename="s1-kiosk-0.4.3.apk"');
    expect(res.headers.get('Cache-Control')).toBe('no-store');
    expect(res.headers.get('Access-Control-Allow-Origin')).toBe(KILN);
    expect(res.headers.get('Link')).toBe('<https://github.com/GlassworksHQ/glassworks>; rel="author", <https://github.com/GlassworksHQ/glassworks/releases/download/v0.4.3/s1-kiosk-0.4.3.apk>; rel="canonical"');
    expect(new Uint8Array(await res.arrayBuffer())).toEqual(pick(apkFile, 0, apkFile.size - 1));
    expect(seen[0]!.url).toBe('https://github.com/GlassworksHQ/glassworks/releases/download/v0.4.3/s1-kiosk-0.4.3.apk');
    for (const r of seen) expect(r.cf).toMatchObject({ cacheLevel: 'bypass' });

    const part = await get(GENERIC, { headers: { Range: 'bytes=99990-', 'If-Range': ETAG } });
    expect(part.status).toBe(206);
    expect(part.headers.get('Content-Range')).toBe('bytes 99990-99999/100000');
    expect(new Uint8Array(await part.arrayBuffer())).toEqual(pick(apkFile, 99990, 99999));
  });

  it('answers HEAD with the size, and a range past the end with 416 and the size GitHub gives', async () => {
    const head = await get(S1, { method: 'HEAD' });
    expect(head.status).toBe(200);
    expect(head.headers.get('Content-Length')).toBe('100000');
    expect((await head.arrayBuffer()).byteLength).toBe(0);
    const past = await get(S1, { headers: { Range: 'bytes=100000-' } });
    expect(past.status).toBe(416);
    expect(past.headers.get('Content-Range')).toBe('bytes */100000');
    await past.arrayBuffer();
  });

  it("answers a malformed Range with 416 before asking GitHub, without a size it doesn't know yet", async () => {
    const res = await get(S1, { headers: { Range: 'bytes=0-1,5-6' } });
    expect(res.status).toBe(416);
    expect(res.headers.get('Content-Range')).toBeNull();
    await res.arrayBuffer();
    expect(seen).toEqual([]);
  });

  it("reads an APK's .sha256 whole, checks it holds a SHA-256, and sends it as text with a Range ignored", async () => {
    const res = await get(`${S1}.sha256`, { headers: { Range: 'bytes=5-' } });
    expect(res.status).toBe(200);
    expect(res.headers.get('Content-Type')).toBe('text/plain; charset=utf-8');
    expect(await res.text()).toBe(SUM_OF('s1-kiosk-0.4.3.apk'));
    expect(seen.map((r) => new URL(r.url).host)).toEqual(['github.com', 'release-assets.githubusercontent.com']);
    expect(seen.every((r) => !r.headers.has('Range'))).toBe(true);
  });

  it.each([
    ['not a SHA-256', 'hello\n'],
    ['too long', `${'ab'.repeat(32)}  ${'x'.repeat(2000)}\n`],
  ])('refuses a .sha256 that is %s, sending nothing', async (_, body) => {
    files['s1-kiosk-0.4.3.apk.sha256'] = text(body);
    const res = await get(`${S1}.sha256`);
    expect(res.status).toBe(502);
    expect(res.headers.get('Content-Disposition')).toBeNull();
    await res.arrayBuffer();
  });

  it('refuses an APK bigger than Refract serves, or without a length', async () => {
    files['s1-kiosk-0.4.3.apk'] = { size: 256 * 1024 * 1024 + 1, byte: () => 0 };
    let res = await get(S1, { headers: { Range: 'bytes=0-0' } });
    expect(res.status).toBe(502);
    expect(await res.text()).toMatch(/at most 268435456/);
    releases = () => new MfResponse(new ReadableStream({ start: (c) => (c.enqueue(new Uint8Array(3)), c.close()) }));
    res = await get(S1);
    expect(res.status).toBe(502);
    await res.arrayBuffer();
  });

  it.each([
    ['another line\'s file for the tag', 'glassworks/v0.4.3/glassworks-generic-android-arm64-v8a-0.4.3.apk'],
    ['another version\'s file', 'glassworks/v0.4.3/s1-kiosk-0.4.4.apk'],
    ['an ABI the line doesn\'t build', 'glassworks/generic-android-v1.2.3/glassworks-generic-android-x86_64-1.2.3.apk'],
    ['a tag no line has', 'glassworks/v0.4.3-rc1/s1-kiosk-0.4.3.apk'],
    ['another file of the release', 'glassworks/v0.4.3/s1-bundle-0.4.3.zip'],
    ['a .sha256 of a .sha256', `${S1}.sha256.sha256`],
    ['another prefix', 'glass-panes/v0.4.3/s1-kiosk-0.4.3.apk'],
    ['a path inside the tag', 'glassworks/v0.4.3/x/s1-kiosk-0.4.3.apk'],
    ['an encoded slash', 'glassworks/v0.4.3%2F..%2Fx/s1-kiosk-0.4.3.apk'],
    ['a trailing slash', `${S1}/`],
    ['upper case', S1.toUpperCase()],
    ['the prefix alone', 'glassworks'],
    ['another file of the release', 'glassworks/v0.4.3/SHA256SUMS'],
    ['a .sha256 beside no APK', 'glassworks/v0.4.3/s1-kiosk-0.4.3.sha256'],
    ['a .sha256 of another version', 'glassworks/v0.4.3/s1-kiosk-0.4.4.apk.sha256'],
    ['any name', 'glassworks/v0.4.3/evil.apk'],
    ["another line's tag", 'glassworks/generic-android-v0.4.3/s1-kiosk-0.4.3.apk'],
    ['a branch', 'glassworks/main/s1-kiosk-0.4.3.apk'],
    ['a pre-release', 'glassworks/v0.4.3-rc1/s1-kiosk-0.4.3-rc1.apk'],
    ['an -rc.1 pre-release', 'glassworks/v0.4.3-rc.1/s1-kiosk-0.4.3-rc.1.apk'],
    ['an -alpha pre-release', 'glassworks/v0.4.3-alpha.1/s1-kiosk-0.4.3-alpha.1.apk'],
    ['a -beta without a number', 'glassworks/v0.4.3-beta/s1-kiosk-0.4.3-beta.apk'],
    ['a -beta with a trailing dot', 'glassworks/v0.4.3-beta./s1-kiosk-0.4.3-beta..apk'],
    ['a -beta with two numbers', 'glassworks/v0.4.3-beta.1.2/s1-kiosk-0.4.3-beta.1.2.apk'],
    ['a -beta.0', 'glassworks/v0.4.3-beta.0/s1-kiosk-0.4.3-beta.0.apk'],
    ['a -beta with a leading zero', 'glassworks/v0.4.3-beta.01/s1-kiosk-0.4.3-beta.01.apk'],
    ['a leading zero in the major version of a beta', 'glassworks/v01.4.3-beta.1/s1-kiosk-01.4.3-beta.1.apk'],
    ['a leading zero in the minor version of a beta', 'glassworks/v1.04.3-beta.1/s1-kiosk-1.04.3-beta.1.apk'],
    ['a stable file under a beta tag', 'glassworks/v0.4.3-beta.1/s1-kiosk-0.4.3.apk'],
    ['a beta file under a stable tag', 'glassworks/v0.4.3/s1-kiosk-0.4.3-beta.1.apk'],
    ['another repo with a beta tag', 'glass-panes/v0.4.3-beta.1/s1-kiosk-0.4.3-beta.1.apk'],
    ["another line's file under a beta tag", 'glassworks/sonoff-nspanel-pro-120-v1.3.0-beta.1/glassworks-sonoff-nspanel-pro-gen2-arm64-v8a-1.3.0-beta.1.apk'],
    ['a shelly x2i file under an x1i beta tag', 'glassworks/shelly-wall-display-x1i-v1.3.0-beta.1/glassworks-shelly-wall-display-x2i-arm64-v8a-1.3.0-beta.1.apk'],
    ['a path out of the tag', 'glassworks/v0.4.3/../../evil/repo/s1-kiosk-0.4.3.apk'],
    ['an encoded dot-dot', 'glassworks/%2E%2E/s1-kiosk-0.4.3.apk'],
    ['a full URL as the name', 'glassworks/v0.4.3/https:%2F%2Fgithub.com%2Fevil%2Frepo%2Fs1-kiosk-0.4.3.apk'],
  ])('answers 404 to %s and never asks GitHub', async (_, path) => {
    const res = await get(path);
    expect(res.status).toBe(404);
    await res.arrayBuffer();
    expect(seen).toEqual([]);
  });

  usesUpALimit('counts an APK on FULL_DOWNLOADS and a .sha256 on SMALL_FILES, so a .sha256 never uses up a download', async () => {
    const ip = '198.51.100.20';
    for (let i = 0; i < SMALL; i++) {
      const res = await get(`${S1}.sha256`, { ip });
      expect(res.status).toBe(200);
      await res.arrayBuffer();
    }
    const busy = await get(`${S1}.sha256`, { ip });
    expect(busy.status).toBe(429);
    expect(busy.headers.get('Retry-After')).toBe('60');
    await busy.arrayBuffer();
    for (let i = 0; i < FULL; i++) {
      const res = await get(S1, { ip });
      expect(res.status).toBe(200);
      await res.arrayBuffer();
    }
    expect((await get(S1, { ip })).status).toBe(429);
  });

  it('lists the lines at /', async () => {
    const index = (await (await get('')).json()) as { releases: { url: string; lines: unknown } };
    expect(index.releases.url).toBe('https://refract.glassworks.dev/glassworks/<tag>/<name>');
    expect(index.releases.lines).toEqual(lines.lines);
  });
});

/** Builds a realistic signed release-assets redirect URL with `se` and/or `jwt` `exp`. */
function signedRedirect(name: string, o: { seMs?: number; expMs?: number; tag?: string } = {}): string {
  const u = new URL(`https://release-assets.githubusercontent.com/fake/${name}`);
  if (o.tag) u.searchParams.set('v', o.tag);
  if (o.seMs !== undefined) u.searchParams.set('se', new Date(o.seMs).toISOString());
  if (o.expMs !== undefined) {
    const b64 = (x: unknown) => Buffer.from(JSON.stringify(x)).toString('base64url');
    u.searchParams.set('jwt', `${b64({ typ: 'JWT', alg: 'HS256' })}.${b64({ exp: Math.floor(o.expMs / 1000) })}.sig`);
  }
  return u.href;
}

describe('GitHub 429 fallback (api.github.com) and signed redirect reuse', () => {
  it('falls back to api.github.com when github.com answers 429, streams a Range, and sends no cache', async () => {
    const reqs: MfRequest[] = [];
    const iso = worker(async (req: MfRequest) => {
      reqs.push(req);
      const u = new URL(req.url);
      if (u.host === 'github.com') return new MfResponse('rate limited', { status: 429, headers: { 'Retry-After': '60' } });
      if (u.host === 'api.github.com' && u.pathname === '/repos/git-nimrod/glass-panes/releases/tags/mirror-android-2') {
        return new MfResponse(JSON.stringify({ assets: [{ id: 12345, name: 'system.img' }, { id: 12346, name: 'SHA256SUMS' }] }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      if (u.host === 'api.github.com' && u.pathname === '/repos/git-nimrod/glass-panes/releases/assets/12345') {
        expect(req.headers.get('Accept')).toBe('application/octet-stream');
        return new MfResponse(null, { status: 302, headers: { Location: 'https://release-assets.githubusercontent.com/fake/system.img?sig=api' } });
      }
      return github(req);
    });
    await iso.ready;
    try {
      const res = await get(IMG, { headers: { Range: 'bytes=850905800-' } }, iso);
      expect(res.status).toBe(206);
      expect([...new Uint8Array(await res.arrayBuffer())]).toEqual([...pick(pattern, 850905800, 850905807)]);
      expect(reqs.map((r) => new URL(r.url).host)).toEqual([
        'github.com',
        'api.github.com',
        'api.github.com',
        'release-assets.githubusercontent.com',
      ]);
      for (const r of reqs) expect(r.cf).toMatchObject({ cacheLevel: 'bypass', cacheControl: 'no-store' });
    } finally {
      await iso.dispose();
    }
  });

  it('sends GITHUB_TOKEN only to api.github.com, never to github.com or the file host, and falls back unauthenticated on 401', async () => {
    const auths: [string, string | null][] = [];
    let rejectToken = false;
    const iso = worker(async (req: MfRequest) => {
      const u = new URL(req.url);
      auths.push([u.host, req.headers.get('Authorization')]);
      if (u.host === 'github.com') return new MfResponse('rate limited', { status: 429 });
      if (u.host === 'api.github.com') {
        if (rejectToken && req.headers.get('Authorization')) return new MfResponse('Bad credentials', { status: 401 });
        if (u.pathname.endsWith('/tags/mirror-android-2')) {
          return new MfResponse(JSON.stringify({ assets: [{ id: 99, name: 'SHA256SUMS' }] }), { headers: { 'Content-Type': 'application/json' } });
        }
        if (u.pathname.endsWith('/assets/99')) {
          return new MfResponse(null, { status: 302, headers: { Location: 'https://release-assets.githubusercontent.com/fake/SHA256SUMS?sig=t' } });
        }
      }
      return github(req);
    }, { ...config.vars, UPSTREAM_TIMEOUT_MS: String(TIMEOUT_MS), GITHUB_TOKEN: 'ghp_testtoken' });
    await iso.ready;
    try {
      let res = await get(SUMS, {}, iso);
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(SUMS_TEXT);
      expect(auths).toEqual([
        ['github.com', null],
        ['api.github.com', 'Bearer ghp_testtoken'],
        ['api.github.com', 'Bearer ghp_testtoken'],
        ['release-assets.githubusercontent.com', null],
      ]);

      // Once rejected with 401, the isolate retries unauthenticated and stops sending the token on later calls
      auths.length = 0;
      rejectToken = true;
      res = await get(SUMS, {}, iso);
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(SUMS_TEXT);
      expect(auths).toEqual([
        ['github.com', null],
        ['api.github.com', 'Bearer ghp_testtoken'],
        ['api.github.com', null],
        ['release-assets.githubusercontent.com', null],
      ]);

      auths.length = 0;
      res = await get(SUMS, {}, iso);
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(SUMS_TEXT);
      expect(auths).toEqual([
        ['github.com', null],
        ['api.github.com', null],
        ['release-assets.githubusercontent.com', null],
      ]);
    } finally {
      await iso.dispose();
    }
  });

  it('refuses an untrusted redirect returned by api.github.com with 502 without fetching it', async () => {
    const hosts: string[] = [];
    const iso = worker(async (req: MfRequest) => {
      const u = new URL(req.url);
      hosts.push(u.host);
      if (u.host === 'github.com') return new MfResponse('rate limited', { status: 429 });
      if (u.host === 'api.github.com' && u.pathname.endsWith('/tags/mirror-android-2')) {
        return new MfResponse(JSON.stringify({ assets: [{ id: 77, name: 'SHA256SUMS' }] }), { headers: { 'Content-Type': 'application/json' } });
      }
      if (u.host === 'api.github.com' && u.pathname.endsWith('/assets/77')) {
        return new MfResponse(null, { status: 302, headers: { Location: 'https://evil.example/SHA256SUMS' } });
      }
      return github(req);
    });
    await iso.ready;
    try {
      const res = await get(SUMS, {}, iso);
      expect(res.status).toBe(502);
      expect(await res.text()).toContain("isn't GitHub's file host");
      expect(hosts).not.toContain('evil.example');
    } finally {
      await iso.dispose();
    }
  });

  it('re-fetches the tag if a remembered asset ID returns 404 on a later API fallback', async () => {
    let currentId = 100;
    const paths: string[] = [];
    const iso = worker(async (req: MfRequest) => {
      const u = new URL(req.url);
      paths.push(u.pathname);
      if (u.host === 'github.com') return new MfResponse('rate limited', { status: 429 });
      if (u.host === 'api.github.com' && u.pathname.endsWith('/tags/mirror-android-2')) {
        return new MfResponse(JSON.stringify({ assets: [{ id: currentId, name: 'SHA256SUMS' }] }), { headers: { 'Content-Type': 'application/json' } });
      }
      if (u.host === 'api.github.com' && u.pathname.endsWith(`/assets/${currentId}`)) {
        return new MfResponse(null, { status: 302, headers: { Location: 'https://release-assets.githubusercontent.com/fake/SHA256SUMS?sig=ok' } });
      }
      if (u.host === 'api.github.com') return new MfResponse('Not Found', { status: 404 });
      return github(req);
    });
    await iso.ready;
    try {
      expect((await get(SUMS, {}, iso)).status).toBe(200);
      currentId = 200;
      paths.length = 0;
      const res = await get(SUMS, {}, iso);
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(SUMS_TEXT);
      expect(paths).toContain('/repos/git-nimrod/glass-panes/releases/assets/100');
      expect(paths).toContain('/repos/git-nimrod/glass-panes/releases/tags/mirror-android-2');
      expect(paths).toContain('/repos/git-nimrod/glass-panes/releases/assets/200');
    } finally {
      await iso.dispose();
    }
  });

  it('reuses a signed file-host redirect in isolate memory so resumes skip github.com, and re-resolves on 403', async () => {
    const hosts: string[] = [];
    let staleTag: string | undefined;
    let redirectTag = 'v1';
    const iso = worker(async (req: MfRequest) => {
      const u = new URL(req.url);
      hosts.push(u.host);
      if (u.host === 'github.com') {
        const future = Date.now() + 30 * 60_000;
        return new MfResponse(null, { status: 302, headers: { Location: signedRedirect('system.img', { seMs: future, expMs: future, tag: redirectTag }) } });
      }
      if (u.host === 'release-assets.githubusercontent.com' && staleTag && u.searchParams.get('v') === staleTag) {
        return new MfResponse('expired', { status: 403 });
      }
      return github(req);
    });
    await iso.ready;
    try {
      // First request resolves through github.com and remembers the signed URL
      let res = await get(IMG, { headers: { Range: 'bytes=0-7' } }, iso);
      expect(res.status).toBe(206);
      expect([...new Uint8Array(await res.arrayBuffer())]).toEqual([...pick(pattern, 0, 7)]);
      expect(hosts).toEqual(['github.com', 'release-assets.githubusercontent.com']);

      // Resume skips github.com completely
      hosts.length = 0;
      res = await get(IMG, { headers: { Range: 'bytes=850905800-' } }, iso);
      expect(res.status).toBe(206);
      expect([...new Uint8Array(await res.arrayBuffer())]).toEqual([...pick(pattern, 850905800, 850905807)]);
      expect(hosts).toEqual(['release-assets.githubusercontent.com']);

      // If the remembered signed URL starts answering 403, Refract drops it and re-resolves via github.com
      staleTag = 'v1';
      redirectTag = 'v2';
      hosts.length = 0;
      res = await get(IMG, { headers: { Range: 'bytes=850905800-' } }, iso);
      expect(res.status).toBe(206);
      expect([...new Uint8Array(await res.arrayBuffer())]).toEqual([...pick(pattern, 850905800, 850905807)]);
      expect(hosts).toEqual(['release-assets.githubusercontent.com', 'github.com', 'release-assets.githubusercontent.com']);
    } finally {
      await iso.dispose();
    }
  });

  it('does not cache a signed redirect whose JWT exp is within the 60 s margin even if se is far away', async () => {
    const hosts: string[] = [];
    const iso = worker(async (req: MfRequest) => {
      const u = new URL(req.url);
      hosts.push(u.host);
      if (u.host === 'github.com') {
        const loc = signedRedirect('SHA256SUMS', { seMs: Date.now() + 60 * 60_000, expMs: Date.now() + 30_000 });
        return new MfResponse(null, { status: 302, headers: { Location: loc } });
      }
      return github(req);
    });
    await iso.ready;
    try {
      expect((await get(SUMS, {}, iso)).status).toBe(200);
      hosts.length = 0;
      expect((await get(SUMS, {}, iso)).status).toBe(200);
      expect(hosts).toEqual(['github.com', 'release-assets.githubusercontent.com']);
    } finally {
      await iso.dispose();
    }
  });
});
