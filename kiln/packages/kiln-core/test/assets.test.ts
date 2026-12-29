// Assets: a pinned blob is checked by SHA-256, and a download that stops sending fails after the
// stall watchdog's time without a byte (#621), so the step that wanted it can be tried again.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Assets, STALL_MS, toHex } from '../src';

const BLOB = new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8]);
const MANIFEST = JSON.stringify({
  generated: '',
  assets: [{ name: 'blob', path: 'blob.bin', sha256: toHex(await crypto.subtle.digest('SHA-256', BLOB)), size: BLOB.length, license: 'MIT', source: 'test' }],
});

/** A body that sends `chunks`, then (with `stall`) never sends again or ends. */
function body(chunks: Uint8Array[], stall: boolean, onStall?: () => void): ReadableStream<Uint8Array> {
  let i = 0;
  return new ReadableStream({
    pull(c) {
      if (i < chunks.length) { c.enqueue(chunks[i++]!); return; }
      if (!stall) { c.close(); return; }
      onStall?.();
      return new Promise(() => {}); // stalled: no byte, no end
    },
  });
}

/** fetch for the manifest and the blob; `blob` decides how the blob arrives, `list` how the manifest does. */
function fakeFetch(blob: (signal?: AbortSignal | null) => Promise<Response>, list?: () => Promise<Response>): { f: typeof fetch; signals: (AbortSignal | null | undefined)[] } {
  const signals: (AbortSignal | null | undefined)[] = [];
  const f = (async (url: string, init?: RequestInit) => {
    if (url.endsWith('manifest.json')) return list ? list() : new Response(MANIFEST);
    signals.push(init?.signal);
    return blob(init?.signal);
  }) as typeof fetch;
  return { f, signals };
}

/** Waits for `ready` (if any), drains microtasks, then advances fake timers across `STALL_MS` and returns the rejection. */
async function expireStall<T>(p: Promise<T>, ready?: Promise<unknown>): Promise<Error> {
  let settled = false;
  const outcome = p.then(
    () => { settled = true; throw new Error('expected download to stall, but it resolved'); },
    (e: unknown) => { settled = true; return e; },
  );
  await ready;
  await vi.advanceTimersByTimeAsync(0);
  await vi.advanceTimersByTimeAsync(STALL_MS - 1);
  expect(settled).toBe(false);
  await vi.advanceTimersByTimeAsync(1);
  const err = await outcome;
  expect(err).toBeInstanceOf(Error);
  return err as Error;
}

describe('Assets', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('distinguishes a network failure from a bad size or digest even when the exception text is misleading', async () => {
    const get = (response: () => Promise<Response>) => new Assets('/a/', fakeFetch(response).f).get('blob');
    await expect(get(async () => { throw new Error('transfer failed'); })).rejects.toMatchObject({ check: 'assetDownload' });
    await expect(get(async () => new Response(null, { status: 503 }))).rejects.toMatchObject({ check: 'assetDownload', asset: 'blob', status: 503 });
    await expect(get(async () => new Response(BLOB.slice(1)))).rejects.toMatchObject({ check: 'assetMismatch' });
    await expect(get(async () => new Response(BLOB.slice().reverse()))).rejects.toMatchObject({ check: 'assetMismatch' });
  });

  it('gives the blob once it arrives whole and matches its hash', async () => {
    const { f } = fakeFetch(async () => new Response(body([BLOB.slice(0, 3), BLOB.slice(3)], false)));
    expect(await new Assets('/a/', f).get('blob')).toEqual(BLOB);
  });

  it('fails a download that stops sending, and aborts its request', async () => {
    let stalled!: () => void;
    const ready = new Promise<void>((r) => { stalled = r; });
    const { f, signals } = fakeFetch(async () => new Response(body([BLOB.slice(0, 3)], true, stalled)));
    const seen: number[] = [];
    const err = await expireStall(new Assets('/a/', f).get('blob', (n) => seen.push(n)), ready);
    expect(err.message).toMatch(/nothing arrived for 30 s/);
    expect(seen).toEqual([3]);
    expect(signals[0]?.aborted).toBe(true);
  });

  it('fails a request that never answers', async () => {
    let asked!: () => void;
    const ready = new Promise<void>((r) => { asked = r; });
    const { f } = fakeFetch(() => { asked(); return new Promise(() => {}); });
    const err = await expireStall(new Assets('/a/', f).get('blob'), ready);
    expect(err.message).toMatch(/could not download blob: nothing arrived/);
  });

  it('fails a manifest that never answers, or stops halfway, and reads it again next time', async () => {
    const text = new TextEncoder().encode(MANIFEST);
    let tries = 0;
    let stalled!: () => void;
    const halfway = new Promise<void>((r) => { stalled = r; });
    const list = async () => {
      tries++;
      if (tries === 1) return new Promise<Response>(() => {});
      if (tries === 2) return new Response(body([text.slice(0, 5)], true, stalled));
      return new Response(text);
    };
    const { f } = fakeFetch(async () => new Response(body([BLOB], false)), list);
    const a = new Assets('/a/', f);
    expect((await expireStall(a.has('blob'))).message).toMatch(/could not download manifest.json: nothing arrived/);
    expect((await expireStall(a.get('blob'), halfway)).message).toMatch(/could not download manifest.json: nothing arrived/);
    expect(await a.get('blob')).toEqual(BLOB);
    expect(tries).toBe(3);
  });

  it('keeps a slow manifest going while bytes arrive', async () => {
    const text = new TextEncoder().encode(MANIFEST);
    let i = 0;
    const step = Math.ceil(text.length / 6);
    const gapMs = 20_000; // six gaps under the 30 s stall time, 120 s in all
    const slow = new ReadableStream<Uint8Array>({
      async pull(c) {
        if (i >= text.length) { c.close(); return; }
        await new Promise((r) => setTimeout(r, gapMs));
        c.enqueue(text.slice(i, i += step));
      },
    });
    const { f } = fakeFetch(async () => new Response(body([BLOB], false)), async () => new Response(slow));
    const done = new Assets('/a/', f).has('blob');
    await vi.advanceTimersByTimeAsync(gapMs * 6);
    expect(await done).toBe(true);
  });

  it('downloads again after a stall: the failed try is not cached', async () => {
    let tries = 0;
    let stalled!: () => void;
    const ready = new Promise<void>((r) => { stalled = r; });
    const { f } = fakeFetch(async () => new Response(body([BLOB], ++tries === 1, tries === 1 ? stalled : undefined)));
    const a = new Assets('/a/', f);
    // the first try stalls after its only chunk: the body neither ends nor sends again
    expect((await expireStall(a.get('blob'), ready)).message).toMatch(/nothing arrived/);
    expect(await a.get('blob')).toEqual(BLOB);
    expect(tries).toBe(2);
  });

  it('keeps a slow download going while bytes arrive', async () => {
    const chunks = [...BLOB].map((b) => Uint8Array.of(b));
    let i = 0;
    const gapMs = 20_000; // under the 30 s stall time each, 160 s in all
    let started!: () => void;
    const ready = new Promise<void>((r) => { started = r; });
    const slow = new ReadableStream<Uint8Array>({
      async pull(c) {
        if (i >= chunks.length) { c.close(); return; }
        await new Promise((r) => setTimeout(r, gapMs));
        c.enqueue(chunks[i++]!);
      },
    });
    const { f } = fakeFetch(async () => { started(); return new Response(slow); });
    const done = new Assets('/a/', f).get('blob');
    await ready;
    await vi.advanceTimersByTimeAsync(gapMs * chunks.length);
    expect(await done).toEqual(BLOB);
  });
});

describe('Assets and a busy server', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it("waits out a 429's Retry-After, then downloads (Refract's rate limit)", async () => {
    let tries = 0;
    const waits: number[] = [];
    const { f } = fakeFetch(async () => (++tries < 3 ? new Response('busy', { status: 429, headers: { 'retry-after': '2' } }) : new Response(body([BLOB], false))));
    expect(await new Assets('/a/', f, { sleep: async (ms) => { waits.push(ms); } }).get('blob')).toEqual(BLOB);
    expect(waits).toEqual([2000, 2000]);
  });

  it('fails, for Try again, when it stays busy or asks for more than a minute', async () => {
    const { f } = fakeFetch(async () => new Response('busy', { status: 429, headers: { 'retry-after': '1' } }));
    await expect(new Assets('/a/', f, { sleep: async () => {} }).get('blob')).rejects.toThrow(/the server is busy/);
    const { f: long } = fakeFetch(async () => new Response('busy', { status: 503, headers: { 'retry-after': '3600' } }));
    const waits: number[] = [];
    await expect(new Assets('/a/', long, { sleep: async (ms) => { waits.push(ms); } }).get('blob')).rejects.toThrow(/the server is busy/);
    expect(waits).toEqual([]);
  });
});
