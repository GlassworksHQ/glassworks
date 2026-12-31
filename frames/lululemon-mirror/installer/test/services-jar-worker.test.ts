// The slow work on services.jar runs in a worker, so the page doesn't freeze: the same bytes as on the page, the patch's
// own refusals in its own words, and the page itself where a worker can't start.
import { describe, expect, it, vi } from 'vitest';
import design from '../../design/installer.json';
import { SYSTEM_BYTES } from '../src/flash';
import { mirrorInPlace } from '../src/inplace';
import { servicesJarWork, workerServicesJar, type Answer } from '../src/kiln/servicesJar';
import { patchStockServicesJar } from '../src/stock';
import { FAKE_SERIAL, buildFakeGwsbBundle, fakeAdbKey } from './fakes';
import { HAS_D8, buildSyntheticStockServicesJar } from './synthetic-services';

const A = Uint8Array.of(1), B = Uint8Array.of(2);

/** A worker that does `then` with each message. */
function fake(then: (w: Worker, m: { op: string; args: unknown[] }) => void) {
  const w = { terminate: vi.fn(), postMessage: (m: { op: string; args: unknown[] }) => { queueMicrotask(() => then(w as unknown as Worker, structuredClone(m))); } };
  return w as unknown as Worker & { terminate: ReturnType<typeof vi.fn> };
}
const answer = (w: Worker, data: unknown) => w.onmessage!(new MessageEvent('message', { data: structuredClone(data) }));

/** servicesJarWorker.ts itself, loaded with a `self` of its own. */
async function realWorker(): Promise<Worker & { terminate: ReturnType<typeof vi.fn> }> {
  const inside = { onmessage: undefined as unknown as (e: unknown) => void, postMessage: (a: Answer) => answer(w, a) };
  const was = Object.getOwnPropertyDescriptor(globalThis, 'self');
  vi.resetModules();
  Object.defineProperty(globalThis, 'self', { value: inside, configurable: true });
  await import('../src/kiln/servicesJarWorker');
  const w = fake((_, m) => inside.onmessage({ data: m }));
  after = () => { if (was) Object.defineProperty(globalThis, 'self', was); else delete (globalThis as { self?: unknown }).self; };
  return w;
}
let after = () => {};

describe('workerServicesJar', () => {
  it.each([true, false])('takes the worker\'s answer (%s), never works on the page, and ends the worker', async (yes) => {
    const here = { patch: vi.fn(), patchedFrom: vi.fn() };
    const w = fake((x, m) => { expect(m).toEqual({ op: 'patchedFrom', args: [A, B] }); answer(x, { done: yes }); });
    expect(await workerServicesJar(() => w, here).patchedFrom(A, B)).toBe(yes);
    expect(here.patchedFrom).not.toHaveBeenCalled();
    expect(w.terminate).toHaveBeenCalledOnce();
  });

  it.each([
    ['throws at the start', () => { throw new Error('blocked'); }],
    ['can\'t load', () => fake((x) => x.onerror!(new Event('error') as ErrorEvent))],
    ['answers something else', () => fake((x) => answer(x, 'yes'))],
    ['never answers', () => fake(() => {})],
    ['can\'t load the compressor', () => fake((x) => answer(x, { unable: 'bootpatch.wasm: HTTP 404' }))],
  ])('a worker that %s: the page does it by itself', async (_what, start) => {
    const here = { patch: vi.fn(async () => 'patched' as never), patchedFrom: vi.fn(async () => true) };
    const work = workerServicesJar(start, here, 20);
    expect(await work.patchedFrom(A, B)).toBe(true);
    expect(here.patchedFrom).toHaveBeenCalledWith(A, B);
    expect(await work.patch(A, 'key', { enableDeviceOwner: true })).toBe('patched');
    expect(here.patch).toHaveBeenCalledWith(A, 'key', { enableDeviceOwner: true });
  });

  it('one that failed isn\'t waited for again; one that refused a file is asked again', async () => {
    const here = { patch: vi.fn(async () => 'patched' as never), patchedFrom: vi.fn(async () => true) };
    const silent = vi.fn(() => fake(() => {}));
    const work = workerServicesJar(silent, here, 20);
    for (let i = 0; i < 3; i++) expect(await work.patchedFrom(A, B)).toBe(true);
    expect(silent).toHaveBeenCalledOnce();
    const refuses = vi.fn(() => fake((x) => answer(x, { refused: 'not this one' })));
    const again = workerServicesJar(refuses, here, 20);
    for (let i = 0; i < 2; i++) await expect(again.patch(A, 'key')).rejects.toThrow('not this one');
    expect(refuses).toHaveBeenCalledTimes(2);
  });

  it('the worker says that its compressor didn\'t load, before it says anything about the file', async () => {
    vi.doMock('@glassworks/bootpatch', async (real) => ({ ...await real<object>(), loadCompressor: async () => { throw new Error('bootpatch.wasm: HTTP 404'); } }));
    const here = { patch: vi.fn(async () => 'patched' as never), patchedFrom: vi.fn(async () => true) };
    const w = await realWorker();
    try {
      expect(await workerServicesJar(() => w, here).patch(new Uint8Array(64), 'key')).toBe('patched');
      expect(here.patch).toHaveBeenCalledOnce();
    } finally { after(); vi.doUnmock('@glassworks/bootpatch'); vi.resetModules(); }
  });

  it('a jar the patch refuses is refused in the patch\'s own words, not tried again on the page', async () => {
    const here = { patch: vi.fn(), patchedFrom: vi.fn() };
    const w = await realWorker();
    try {
      const want = await patchStockServicesJar(new Uint8Array(64), fakeAdbKey(3)).catch((e: Error) => e.message);
      await expect(workerServicesJar(() => w, here).patch(new Uint8Array(64), fakeAdbKey(3))).rejects.toThrow(want as string);
      expect(here.patch).not.toHaveBeenCalled();
    } finally { after(); }
  });

  it.skipIf(!HAS_D8)('an install built through the worker writes the same bytes as one built on the page', async () => {
    const jar = buildSyntheticStockServicesJar();
    const blocks = Math.ceil(jar.length / 4096);
    const bundle = (await buildFakeGwsbBundle({ jarBytes: jar, extents: [{ logical: 0, physical: 4096 * 5000, block: 5000, length: blocks * 4096, blocks, flags: 1 }] })).bytes;
    const w = await realWorker();
    try {
      const start = vi.fn(() => w);
      const build = async (work = servicesJarWork) => {
        const r = await mirrorInPlace(design.device.words, work).build(bundle, { adbKey: fakeAdbKey(3), userdataBytes: 64 * 2 ** 20, partitionBytes: { system: SYSTEM_BYTES }, serial: FAKE_SERIAL });
        return { system: new Uint8Array(await r.writes['system-in-place']!.arrayBuffer()), restore: new Uint8Array(await r.restore.arrayBuffer()), readBack: r.readBack, manifest: { ...r.manifest, createdAt: '' } };
      };
      expect(await build(workerServicesJar(start))).toEqual(await build());
      expect(start).toHaveBeenCalledOnce();
    } finally { after(); }
  }, 60_000);
});
