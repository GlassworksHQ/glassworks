// A connection whose reads can't wait for ever. A lost answer used to leave an install or Undo on "working" with no end.
import type { PanelShell } from '@glassworks/adb';

/** How long a read may take to answer. */
export const READ_MS = 30_000;
/** How long a write goes without an answer before the screen says that Kiln still waits. It is never cut off. */
export const SLOW_MS = 180_000;

const NAME = /^[\w.]+$/, WORD = /^[\w.-]+$/, KEY = /^\w+$/;
const DUMPS = ['package', 'device_policy', 'lock_settings', 'wifi', 'activity'];
const NAMESPACES = ['secure', 'global', 'system'];

/** `pm list packages`, with its filters: -e, -d, -u, -3, the main user, and part of a package's name. */
function listsPackages(words: string[]): boolean {
  const rest = [...words];
  while (['-e', '-d', '-u', '-3'].includes(rest[0] ?? '')) rest.shift();
  if (rest[0] === '--user' && rest[1] === '0') rest.splice(0, 2);
  return rest.length === 0 || (rest.length === 1 && NAME.test(rest[0] ?? ''));
}

/**
 * Whether a command only reads, judged whole and word by word. Anything else counts as a write and gets no limit:
 * stopping one halfway would leave the device in a state nobody asked for, and Kiln not knowing which.
 */
export function isRead(cmd: string): boolean {
  const [tool = '', what = '', name = '', ...more] = cmd.split(' ');
  const words = cmd.split(' ').length;
  switch (tool) {
    case 'getprop': return words === 2 && NAME.test(what);
    case 'dumpsys': return DUMPS.includes(what) && (words === 2 || (words === 3 && WORD.test(name)));
    case 'pm':
      if (what === 'path') return words === 3 && NAME.test(name);
      return what === 'list' && name === 'packages' && listsPackages(more);
    case 'settings': return words === 4 && what === 'get' && NAMESPACES.includes(name) && KEY.test(more[0] ?? '');
    case 'appops': return words === 4 && what === 'get' && NAME.test(name) && KEY.test(more[0] ?? '');
    case 'am': return cmd === 'am get-current-user';
    case 'cmd':
      return what === 'package' && ['resolve-activity', 'query-activities'].includes(name)
        && more[0] === '--brief' && more.length > 1 && more.slice(1).every((w) => WORD.test(w));
    default: return false;
  }
}

/** A read got no answer in time. Never the same as an answer that says no: what depends on it has to stop, or be left as it is. */
export class ReadTimeout extends Error {
  override name = 'ReadTimeout';
  constructor(readonly cmd: string, ms: number, message = `Check the cable, then try again. The device didn't answer in ${Math.round(ms / 1000)} seconds (${cmd}).`) { super(message); }
}

/**
 * A change that got no answer that confirms it, so nobody may say that it is as it was. `sent`: it went through, and only
 * reading it back failed; else its own answer is missing, and it may have happened or not. `late`: the device stopped answering.
 */
export class Unconfirmed extends Error {
  constructor(message: string, readonly late: boolean, readonly sent = true) { super(message); }
}

/** The stream of a command ended without its exit code: that is no answer, whatever it printed until then. */
export class ConnectionEnded extends Error {
  override name = 'ConnectionEnded';
  constructor(readonly cmd: string) { super(`the connection ended (${cmd})`); }
}

/**
 * [p] for steps where only an answer counts: a command without an exit code (-1) throws [ConnectionEnded], like a
 * connection that fails outright, instead of passing for one that failed on the device. Not for a command that ends its
 * own shell, or a caller that has its own words for -1.
 */
export const mustAnswer = (p: PanelShell): PanelShell => ({
  push: (...a) => p.push(...a),
  ...(p.pull ? { pull: p.pull.bind(p) } : {}),
  ...(p.openStream ? { openStream: p.openStream.bind(p) } : {}),
  run: async (cmd, signal) => {
    const r = await p.run(cmd, signal);
    if (r.code < 0) throw new ConnectionEnded(cmd);
    return r;
  },
});

const why = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** The change itself. Without an answer (the connection was lost), it may have happened. */
export async function change<T>(run: Promise<T>): Promise<T> {
  try { return await run; } catch (e) { throw new Unconfirmed(why(e), true, false); }
}

/** The read-back right after a change that went through: without an answer, for whatever reason, the change is there all the same. */
export async function readBack<T>(read: Promise<T>): Promise<T> {
  try { return await read; } catch (e) { throw e instanceof Unconfirmed ? e : new Unconfirmed(why(e), true); }
}

/**
 * Whether the device stopped answering, before a change or after it: then nothing more is sent. A command that fails
 * answers with its code; one that throws got no answer, in time or because the connection was lost.
 */
export const stoppedAnswering = (e: unknown): boolean => !(e instanceof Unconfirmed) || e.late;

/** The log line for a setting whose change was stopped by [e]. */
export function changeStopped(label: string, e: unknown): [step: string, detail: string] {
  if (!(e instanceof Unconfirmed)) return [`Leaving ${label} as it is`, `skipped (${why(e)})`];
  return [e.sent ? `Changed ${label}, but the tablet didn't confirm it` : `Kiln couldn't tell whether ${label} changed`, `${why(e)}; kept saved value for Undo`];
}

/**
 * How far Undo got with one setting. `saved`: its saved value was read, and nothing touched it yet. `settled`: there is
 * nothing to put back. `restored`: it is back, and read back. From those two on, only the saved copy is being removed.
 */
export interface RestoreAt { got?: 'saved' | 'settled' | 'restored' }

/** The log line for a setting whose restore was stopped by [e], and whether it counts as not confirmed. */
export function restoreStopped(label: string, at: RestoreAt, e: unknown): { line: [step: string, detail: string]; left: boolean } {
  const copy = 'its saved copy may still be there';
  if (at.got === 'restored') return { line: [`Restoring ${label}`, `done (${copy})`], left: false };
  if (at.got === 'settled') return { line: [`Keeping current ${label}`, `nothing to put back (${copy})`], left: false };
  if (at.got === 'saved') return { line: [`Could not confirm restoring ${label}`, `${why(e)}; kept saved value`], left: true };
  return { line: [`Could not check ${label}`, why(e)], left: true };
}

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
    const told = { slow: false };
    const timer = setTimeout(() => { told.slow = true; o.onSlow?.(true); }, o.slowMs ?? SLOW_MS);
    try { return await p.run(cmd); } finally {
      clearTimeout(timer);
      if (told.slow) o.onSlow?.(false);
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
