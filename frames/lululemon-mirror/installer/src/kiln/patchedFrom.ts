// The page's side of patchedFromWorker.ts: isPatchedFrom patches two whole services.jar files, which takes seconds and
// would freeze the page meanwhile. One worker per question, gone with its answer.
import { isPatchedFrom } from '../stock';

export type PatchedFrom = (original: Uint8Array, got: Uint8Array) => Promise<boolean>;

const spawn = () => new Worker(new URL('./patchedFromWorker.ts', import.meta.url), { type: 'module' });

/** isPatchedFrom in a worker. A browser that can't start it gets the same answer from the page itself. */
export function workerPatchedFrom(start: () => Worker = spawn, here: PatchedFrom = isPatchedFrom): PatchedFrom {
  return async (original, got) => {
    let worker: Worker | undefined;
    try {
      const w = worker = start();
      return await new Promise<boolean>((resolve, reject) => {
        w.onmessage = (e: MessageEvent<unknown>) => (typeof e.data === 'boolean' ? resolve(e.data) : reject(new Error('no answer')));
        w.onerror = (e) => { e.preventDefault?.(); reject(new Error('the worker didn\'t start')); };
        w.onmessageerror = () => reject(new Error('no answer'));
        w.postMessage({ original, got });
      });
    } catch {
      return here(original, got);
    } finally {
      worker?.terminate();
    }
  };
}
