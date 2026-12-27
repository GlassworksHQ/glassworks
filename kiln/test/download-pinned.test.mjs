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
    body: new ReadableStream({
      pull(controller) {
        signal.addEventListener('abort', () => controller.error(signal.reason), { once: true });
        deadline.abort();
      },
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
  const single = { name: 'example', url: 'https://github.com/example/file', sha256 };
  expect((await downloadPinned(single)).data).toEqual(bytes);
  expect(request.mock.calls.map(([url]) => url)).toEqual([single.url, single.url]);
});

it('fails closed after three unsuccessful sources, even when every HTTP status is 200', async () => {
  request.mockImplementation(async () => new Response('wrong bytes'));
  await expect(downloadPinned(pin)).rejects.toThrow(/verified copy of keyboard-apk/);
  expect(request).toHaveBeenCalledTimes(3);
});

it.each([
  'http://github.com/release', 'https://github.com.example.org/file', 'https://github.com:8443/file',
  'https://user@github.com/file', 'https://release-assets.githubusercontent.com/file',
  'https://example.org/file', 'blob:https://github.com/file',
])('rejects the initial source %s before any request', async (url) => {
  await expect(downloadPinned({ ...pin, url })).rejects.toThrow(/untrusted/i);
  expect(request).not.toHaveBeenCalled();
});

it.each(['objects.githubusercontent.com', 'release-assets.githubusercontent.com'])('checks GitHub redirects to %s', async (host) => {
  const url = 'https://github.com/org/repo/releases/download/tag/name';
  const location = `https://${host}/file?download=1`;
  request.mockResolvedValueOnce(Response.redirect(location)).mockResolvedValueOnce(new Response(bytes));
  expect((await downloadPinned({ ...pin, url })).data).toEqual(bytes);
  expect(request.mock.calls.map(([u]) => String(u))).toEqual([url, location]);
  for (const [, options] of request.mock.calls) expect(options.redirect).toBe('manual');
  expect(request.mock.calls[0][1].signal).toBe(request.mock.calls[1][1].signal);
});

it('checks each hop, refusing an untrusted destination before connecting', async () => {
  request.mockResolvedValueOnce(Response.redirect('https://f-droid.org/repo/next'))
    .mockResolvedValueOnce(Response.redirect('https://f-droid.org.example.org/elsewhere'))
    .mockResolvedValueOnce(new Response(bytes));
  expect((await downloadPinned(pin)).data).toEqual(bytes);
  expect(request.mock.calls.map(([u]) => new URL(u).host)).toEqual(['f-droid.org', 'f-droid.org', 'plug-mirror.rcac.purdue.edu']);
});

it('keeps F-Droid redirects out of the GitHub release hosts', async () => {
  request.mockResolvedValueOnce(Response.redirect('https://release-assets.githubusercontent.com/file'))
    .mockResolvedValueOnce(new Response(bytes));
  expect((await downloadPinned(pin)).data).toEqual(bytes);
  expect(request.mock.calls.map(([u]) => new URL(u).host)).toEqual(['f-droid.org', 'plug-mirror.rcac.purdue.edu']);
});

it('bounds redirect loops before trying the next source', async () => {
  request.mockImplementation(async (url) => url === pin.url ? Response.redirect(url) : new Response(bytes));
  expect((await downloadPinned(pin)).data).toEqual(bytes);
  expect(request).toHaveBeenCalledTimes(5);
});

it('accepts every URL pinned in assets.lock.json and refuses redirects from raw.githubusercontent.com', async () => {
  const lock = JSON.parse(readFileSync(new URL('../assets.lock.json', import.meta.url), 'utf8')).assets;
  for (const asset of lock) {
    request.mockResolvedValueOnce(new Response(bytes));
    expect((await downloadPinned({ ...asset, sha256 })).data).toEqual(bytes);
  }
  const raw = lock.find((a) => new URL(a.url).origin === 'https://raw.githubusercontent.com');
  expect(raw).toBeTruthy();
  request.mockReset();
  request.mockResolvedValue(Response.redirect('https://github.com/elsewhere'));
  await expect(downloadPinned({ ...raw, sha256 })).rejects.toThrow(/verified copy/);
  expect(request).toHaveBeenCalledTimes(3);
});

it('cancels an oversized stream without a Content-Length and tries the next mirror', async () => {
  const cancel = vi.fn();
  const chunk = new Uint8Array(1024 * 1024);
  let sent = 0;
  const body = new ReadableStream({
    pull(controller) {
      controller.enqueue(chunk);
      if (++sent === 16) controller.close();
    },
    cancel,
  });
  request.mockResolvedValueOnce(new Response(body)).mockResolvedValueOnce(new Response(bytes));
  expect((await downloadPinned(pin)).data).toEqual(bytes);
  expect(cancel).toHaveBeenCalledTimes(1);
  expect(request).toHaveBeenCalledTimes(2);
});
