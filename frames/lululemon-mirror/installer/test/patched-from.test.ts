// The byte comparison runs in a worker, so the page doesn't freeze, and still answers where a worker can't start.
import { describe, expect, it, vi } from 'vitest';
import { workerPatchedFrom } from '../src/kiln/patchedFrom';

const original = Uint8Array.of(1), got = Uint8Array.of(2);

/** A worker that does `then` with each message. */
function fake(then: (w: Worker, m: unknown) => void) {
  const w = { terminate: vi.fn(), postMessage: (m: unknown) => { queueMicrotask(() => then(w as unknown as Worker, m)); } };
  return w as unknown as Worker & { terminate: ReturnType<typeof vi.fn> };
}

describe('workerPatchedFrom', () => {
  it.each([true, false])('takes the worker\'s answer (%s), never works on the page, and ends the worker', async (yes) => {
    const here = vi.fn();
    const w = fake((x, m) => { expect(m).toEqual({ original, got }); x.onmessage!(new MessageEvent('message', { data: yes })); });
    expect(await workerPatchedFrom(() => w, here)(original, got)).toBe(yes);
    expect(here).not.toHaveBeenCalled();
    expect(w.terminate).toHaveBeenCalledOnce();
  });

  it.each([
    ['throws at the start', () => { throw new Error('blocked'); }],
    ['can\'t load', () => fake((x) => x.onerror!(new Event('error') as ErrorEvent))],
    ['answers something else', () => fake((x) => x.onmessage!(new MessageEvent('message', { data: 'yes' })))],
  ])('a worker that %s: the page compares by itself', async (_what, start) => {
    const here = vi.fn(async () => true);
    expect(await workerPatchedFrom(start, here)(original, got)).toBe(true);
    expect(here).toHaveBeenCalledWith(original, got);
  });
});
