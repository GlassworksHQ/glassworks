import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { downloadPinned } from '../scripts/download-pinned.mjs';

const keyboard = JSON.parse(readFileSync(new URL('../assets.lock.json', import.meta.url), 'utf8'))
  .assets.find((a) => a.name === 'keyboard-apk');
const bytes = Buffer.from('pinned asset');
const sha256 = createHash('sha256').update(bytes).digest('hex');
const pin = { ...keyboard, sha256 };
const request = vi.fn();

beforeEach(() => {
  vi.stubGlobal('fetch', request);
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  request.mockReset();
});

it('stops after the pinned source succeeds', async () => {
  request.mockResolvedValueOnce(new Response(bytes));
  expect(await downloadPinned(pin)).toEqual({ data: bytes, url: pin.url });
  expect(request).toHaveBeenCalledTimes(1);
});

it('tries independent keyboard mirrors after a 502 and rejects incorrect mirror bytes', async () => {
  request.mockResolvedValueOnce(new Response(null, { status: 502 }))
    .mockResolvedValueOnce(new Response('error page'))
    .mockResolvedValueOnce(new Response(bytes));
  const result = await downloadPinned(pin);
  expect(result.data).toEqual(bytes);
  const urls = request.mock.calls.map(([url]) => new URL(url));
  expect(urls[0].href).toBe(pin.url);
  expect(new Set(urls.map((url) => url.host)).size).toBe(3);
  for (const url of urls) {
    expect(url.protocol).toBe('https:');
    expect(url.pathname.endsWith(new URL(pin.url).pathname)).toBe(true);
  }
  expect(result.url).toBe(urls[2].href);
});

it('gives the next source a new deadline when the first response body stalls', async () => {
  const deadline = new AbortController();
  vi.spyOn(AbortSignal, 'timeout').mockReturnValueOnce(deadline.signal);
  request.mockImplementationOnce(async (_, { signal }) => ({
    ok: true,
    arrayBuffer: () => new Promise((_, reject) => {
      signal.addEventListener('abort', () => reject(signal.reason), { once: true });
      deadline.abort();
    }),
  })).mockResolvedValueOnce(new Response(bytes));
  expect((await downloadPinned(pin)).data).toEqual(bytes);
  expect(AbortSignal.timeout).toHaveBeenCalledWith(30_000);
  expect(request.mock.calls[0][1].signal.aborted).toBe(true);
  expect(request.mock.calls[1][1].signal.aborted).toBe(false);
});

it('retries transient failures for assets with a single source', async () => {
  request.mockRejectedValueOnce(new TypeError('fetch failed'))
    .mockResolvedValueOnce(new Response(bytes));
  const single = { name: 'example', url: 'https://example.org/file', sha256 };
  expect((await downloadPinned(single)).data).toEqual(bytes);
  expect(request.mock.calls.map(([url]) => url)).toEqual([single.url, single.url]);
});

it('fails closed after three unsuccessful sources, even when every HTTP status is 200', async () => {
  request.mockImplementation(async () => new Response('wrong bytes'));
  await expect(downloadPinned(pin)).rejects.toThrow(/verified copy of keyboard-apk/);
  expect(request).toHaveBeenCalledTimes(3);
});
