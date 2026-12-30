// The page's side of servicesJarWorker.ts: patching a whole services.jar takes a second, comparing two takes more, and
// either would freeze the page meanwhile. One worker per question, gone with its answer.
import { isPatchedFrom, patchStockServicesJar } from '../stock';

/** The two slow jobs on a services.jar (stock.ts). */
export interface ServicesJarWork { patch: typeof patchStockServicesJar; patchedFrom: typeof isPatchedFrom }
export const servicesJarWork: ServicesJarWork = { patch: patchStockServicesJar, patchedFrom: isPatchedFrom };

/** What the worker answers: the job's result, what the job itself says is wrong with the file, or that it can't work there at all. */
export type Answer = { done: unknown } | { refused: string } | { unable: string };

const spawn = () => new Worker(new URL('./servicesJarWorker.ts', import.meta.url), { type: 'module' });

/** How long a worker may take before the page does its job: about 3 s on a computer, so one that says nothing this long never will. */
const PATIENCE_MS = 60_000;

/** servicesJarWork in a worker. Where one can't start or doesn't answer, the page does the same itself; a file the job refuses is refused. */
export function workerServicesJar(start: () => Worker = spawn, here: ServicesJarWork = servicesJarWork, patienceMs = PATIENCE_MS): ServicesJarWork {
  let broken = false; // one that failed once fails again: the page doesn't wait for it a second time
  const ask = async (op: keyof ServicesJarWork, args: unknown[]): Promise<Exclude<Answer, { unable: string }> | undefined> => {
    if (broken) return undefined;
    let worker: Worker | undefined, timer: ReturnType<typeof setTimeout> | undefined;
    try {
      const w = worker = start();
      return await new Promise((resolve, reject) => {
        const noAnswer = () => { reject(new Error('no answer')); };
        w.onmessage = (e: MessageEvent<Answer | undefined>) => {
          if (e.data && typeof e.data === 'object' && !('unable' in e.data) && ('done' in e.data || 'refused' in e.data)) resolve(e.data);
          else noAnswer();
        };
        w.onerror = (e) => { e.preventDefault(); reject(new Error('the worker didn\'t start')); };
        w.onmessageerror = noAnswer;
        timer = setTimeout(noAnswer, patienceMs);
        w.postMessage({ op, args });
      });
    } catch {
      broken = true;
      return undefined;
    } finally {
      clearTimeout(timer);
      worker?.terminate();
    }
  };
  const run = async <T>(op: keyof ServicesJarWork, args: unknown[], page: () => Promise<T>): Promise<T> => {
    const a = await ask(op, args);
    if (!a) return page();
    if ('refused' in a) throw new Error(a.refused);
    return a.done as T;
  };
  return {
    patch: (...args) => run('patch', args, () => here.patch(...args)),
    patchedFrom: (...args) => run('patchedFrom', args, () => here.patchedFrom(...args)),
  };
}
