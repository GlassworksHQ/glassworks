import { Worker } from "node:worker_threads";
import { CHECK_LIMITS, TOO_COMPLEX, problem } from "./vitroCheck";

export type Answered = { status: number; body: string };

const answered = ({ status, body }: ReturnType<typeof problem>): Answered => ({ status, body: JSON.stringify(body) });

const start = (text: string) => new Worker(new URL("./vitroCheckWorker.ts", import.meta.url), options(text));

/** Its own memory, and nothing it prints or throws reaches the server's log. */
export const options = (text: string) => ({
  // an object: Turbopack adds its own fields to it
  workerData: { text },
  env: {},
  stdout: true,
  stderr: true,
  resourceLimits: { maxOldGenerationSizeMb: CHECK_LIMITS.memoryMb, maxYoungGenerationSizeMb: 32, stackSizeMb: 4 },
});

let running = 0;

/**
 * Checks `text` in a thread of its own, which is stopped when it takes too long or too much memory: a few lines of YAML
 * can describe a dashboard with billions of cards.
 */
export async function runCheck(text: string, { ms = CHECK_LIMITS.ms, worker = start } = {}): Promise<Answered> {
  if (running >= CHECK_LIMITS.atOnce) return answered(problem(503, "busy", "Too many checks at once. Try again in a few seconds."));
  running++;
  let thread: Worker | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await new Promise<Answered>((done) => {
      let ready = false;
      const tooMuch = () => { done(answered(ready ? TOO_COMPLEX : problem(500, "unavailable", "The check isn't working right now. Try again later."))); };
      timer = setTimeout(tooMuch, ms);
      thread = worker(text);
      thread.on("message", (m: "ready" | Answered) => {
        if (m === "ready") ready = true;
        else done(m);
      });
      // Out of memory, or nested deeper than the stack: never the error itself, which can quote the text.
      thread.once("error", tooMuch);
      thread.once("exit", tooMuch);
    });
  } finally {
    clearTimeout(timer);
    // The slot is free once the thread is gone, not before.
    await thread?.terminate();
    running--;
  }
}
