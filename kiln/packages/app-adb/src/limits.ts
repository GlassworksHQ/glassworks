// A connection whose reads can't wait for ever. A lost answer used to leave an install or Undo on "working" with no end.
import type { PanelShell } from '@glassworks/adb';

/** How long a read may take to answer. */
export const READ_MS = 30_000;
/** How long a write goes without an answer before the screen says that Kiln still waits. It is never cut off. */
export const SLOW_MS = 180_000;

/**
 * The commands that only read, whole. Anything else counts as a write and gets no limit: stopping one halfway would leave
 * the device in a state nobody asked for, and Kiln not knowing which.
 */
const READS = [
  /^getprop [\w.]+$/,
  /^dumpsys (?:package|device_policy|lock_settings|wifi)(?: [\w.-]+)?$/,
  /^pm (?:path [\w.]+|list packages(?: -[edu3])*(?: [\w.]+)?)$/,
  /^settings get (?:secure|global|system) \w+$/,
  /^appops get [\w.]+ \w+$/,
  /^am get-current-user$/,
  /^cmd package (?:resolve-activity|query-activities) --brief [\w .-]+$/,
];

export const isRead = (cmd: string): boolean => READS.some((r) => r.test(cmd));

/** A read got no answer in time. Never the same as an answer that says no: what depends on it has to stop, or be left as it is. */
export class ReadTimeout extends Error {
  override name = 'ReadTimeout';
  constructor(readonly cmd: string, ms: number, message = `Check the cable, then try again. The device didn't answer in ${Math.round(ms / 1000)} seconds (${cmd}).`) { super(message); }
}

/** A change that went through, with no answer that confirms it: it isn't as it was. `late`: the device stopped answering. */
export class Unconfirmed extends Error {
  constructor(message: string, readonly late: boolean) { super(message); }
}

/** The read-back right after a change that went through: when it times out, the change is there all the same. */
export async function readBack<T>(read: Promise<T>): Promise<T> {
  try { return await read; } catch (e) { throw e instanceof ReadTimeout ? new Unconfirmed(e.message, true) : e; }
}

/** Whether the device stopped answering, before a change or after it. */
export const stoppedAnswering = (e: unknown): boolean => e instanceof ReadTimeout || (e instanceof Unconfirmed && e.late);

export interface Limits {
  readMs?: number;
  slowMs?: number;
  /** True when a write has had no answer for a while, false as soon as it has one or fails. */
  onSlow?(waiting: boolean): void;
}

const limited = new WeakSet<PanelShell>();

/**
 * [p], with a limit on each read that brings no signal of its own. A read is sent once every write and copy before it has
 * its answer, and its time starts then. Each command has its own adb stream, which the limit closes, so a late answer
 * can't be taken for another command's. A connection that has limits already stays as it is.
 */
export function limitReads(p: PanelShell, o: Limits = {}): PanelShell {
  if (limited.has(p)) return p;
  const readMs = o.readMs ?? READ_MS;
  let writes: Promise<unknown> = Promise.resolve();
  const write = <T>(run: () => Promise<T>): Promise<T> => {
    const done = run();
    writes = Promise.allSettled([writes, done]);
    return done;
  };

  const read = async (cmd: string) => {
    await writes;
    const c = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const late = new Promise<never>((_, reject) => {
      timer = setTimeout(() => { const e = new ReadTimeout(cmd, readMs); reject(e); c.abort(e); }, readMs);
    });
    const answer = p.run(cmd, c.signal);
    answer.catch(() => {}); // after the limit nobody waits for it
    try { return await Promise.race([answer, late]); } finally { clearTimeout(timer); }
  };

  const slow = async (cmd: string) => {
    let said = false;
    const timer = setTimeout(() => { said = true; o.onSlow?.(true); }, o.slowMs ?? SLOW_MS);
    try { return await p.run(cmd); } finally {
      clearTimeout(timer);
      if (said) o.onSlow?.(false);
    }
  };

  const shell: PanelShell = {
    run: (cmd, signal) => (signal ? p.run(cmd, signal) : isRead(cmd) ? read(cmd) : write(() => slow(cmd))),
    push: (...a) => write(() => p.push(...a)),
    ...(p.pull ? { pull: p.pull.bind(p) } : {}),
    ...(p.openStream ? { openStream: p.openStream.bind(p) } : {}),
  };
  limited.add(shell);
  return shell;
}
