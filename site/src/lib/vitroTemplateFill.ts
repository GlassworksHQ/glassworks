// Starts the worker that fills in a template (vitroTemplate.ts). A file of its own: the worker imports the other one, and
// a worker whose own code starts it again keeps the bundler going in circles.
import { TEMPLATE_LIMITS, type Filled } from "./vitroTemplate";

/** Fills it in, in a worker of its own. `cancel` stops the work, and `result` then never settles. */
export function fillTemplate(source: string): { result: Promise<Filled>; cancel: () => void } {
  let stop = () => {};
  const result = new Promise<Filled>((resolve) => {
    let worker: Worker;
    try {
      worker = new Worker(new URL("./vitroTemplateWorker.ts", import.meta.url), { type: "module" });
    } catch {
      resolve({ ok: false, reason: "unavailable" });
      return;
    }
    let ready = false;
    const finish = (filled: Filled) => {
      stop();
      resolve(filled);
    };
    const expired = () => { finish({ ok: false, reason: ready ? "slow" : "unavailable" }); };
    let timer = setTimeout(expired, TEMPLATE_LIMITS.loadMs);
    stop = () => {
      clearTimeout(timer);
      worker.terminate();
    };
    worker.onerror = expired;
    worker.onmessage = ({ data }: MessageEvent<"ready" | Filled>) => {
      if (data !== "ready") {
        finish(data);
        return;
      }
      ready = true;
      clearTimeout(timer);
      timer = setTimeout(expired, TEMPLATE_LIMITS.ms);
      worker.postMessage(source);
    };
  });
  return { result, cancel: () => { stop(); } };
}
