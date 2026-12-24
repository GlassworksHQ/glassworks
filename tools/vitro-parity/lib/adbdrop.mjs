// The emulator's adb connection dropping while a device-parity screen draws (#1691), and what device.mjs does then.
// Pure apart from the timer [AdbWatch.start] sets: test/adbdrop.test.mjs runs it with a fake adb, no emulator.
//
// Both engines' pages reach the fake HA and the run's control server through `adb reverse` ports, which an adb
// connection that drops (`adb: device offline`, `could not connect to TCP port 5554`) takes down with it: a page then
// loads half its data, an island lays out without its card's script, a More Info dialog never gets its notes, and the
// capture is of that. CI judged those captures as mismatches on cases a pull request couldn't touch. A screen whose
// draw saw the connection drop is drawn again once adb is back (at most [MAX_ADB_REDRAWS] times), its capture never
// judged; past that its cards fail as the run's own failure, never as a mismatch or a pass.
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

/** What adb or the emulator says when the connection to the device has dropped. */
export const ADB_DROP = /device offline|device '[^']*' not found|device not found|no devices\/emulators found|connection refused|could not connect to TCP port|error: closed|protocol fault|connection reset by peer|broken pipe|daemon not running|cannot connect to daemon/i;

/** How many times a screen is drawn again after an adb drop, before its cards fail. */
export const MAX_ADB_REDRAWS = 2;

/**
 * A line adb itself writes (`error: …`, `adb: …`, `* daemon …`): only those can say the connection dropped. Its words
 * ("Connection refused", "Broken pipe") also show in a test's stack in `am instrument`'s output, which is the app's.
 */
const ADB_OWN = /^(adb: |error: |\* daemon |- waiting for )/;

/** The line of [text] (adb's output or error) that says the connection dropped, trimmed, or null. */
export function dropLine(text) {
  const line = String(text ?? '').split('\n').map((l) => l.trim()).find((l) => ADB_OWN.test(l) && ADB_DROP.test(l));
  return line ? line.slice(0, 200) : null;
}

/** Whether [text] (adb's output or error) says the connection dropped, on a line of adb's own. */
export const isAdbDrop = (text) => dropLine(text) !== null;

/**
 * The drops the run has seen, each with when (epoch ms): from adb calls that failed ([note]) and from a poll of
 * `adb get-state` while screens draw ([start]). A screen asks for the ones since it started ([since]).
 */
export class AdbWatch {
  constructor({ now = () => Date.now() } = {}) {
    this.now = now;
    this.drops = [];
    this.timer = null;
    this.polling = false;
    this.inflight = null;
  }

  /**
   * Records [text] (an adb call's output or error) if it says the connection dropped, or whatever it says with
   * [force]; true if it was recorded.
   */
  note(text, at = this.now(), force = false) {
    const what = force ? String(text).trim().slice(0, 200) : dropLine(text);
    if (!what) return false;
    // A burst of failing calls is one drop for the report: one entry per second is plenty.
    const last = this.drops[this.drops.length - 1];
    if (last && at - last.at < 1000 && last.what === what) return true;
    this.drops.push({ at, what });
    if (this.drops.length > 500) this.drops.shift();
    return true;
  }

  /** The drops at or after [t] (epoch ms). */
  since(t) {
    return this.drops.filter((d) => d.at >= t);
  }

  /**
   * One check of the connection: [getState] is `adb get-state` (its output, `device` when it's up), which can throw.
   * Another state counts as a drop, and so does a failure adb says is one; a call that only timed out doesn't (a busy
   * emulator answers late, and its screen is then judged on its own merits).
   */
  async check(getState) {
    let text;
    try {
      const s = String(await getState()).trim();
      if (s === 'device') return;
      text = `adb get-state: ${s || 'no state'}`;
    } catch (e) {
      const line = dropLine([e?.stderr, e?.message].filter(Boolean).join('\n'));
      if (!line) return;
      text = `adb get-state: ${line}`;
    }
    this.note(text, this.now(), true);
  }

  /** Checks every [everyMs] until [stop]; one check at a time. */
  start(getState, everyMs = 3000) {
    this.stop();
    this.timer = setInterval(() => {
      if (this.polling) return;
      this.polling = true;
      this.inflight = this.check(getState).finally(() => { this.polling = false; this.inflight = null; });
    }, everyMs);
    this.timer.unref?.();
  }

  /**
   * The poll's check still out, if any, done: a capture that ended while one was asking is judged only once it has
   * answered, so a drop it's about to see counts for that capture.
   */
  idle() {
    return this.inflight ? this.inflight.then(() => {}, () => {}) : Promise.resolve();
  }

  stop() {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
  }
}

/**
 * How long an adb call may take, ms. A shard once sat for an hour in one of the setup's, which had no limit: adb can wait
 * forever on a connection `adb root` just took down. Installing the APK and waiting for a boot take longer.
 */
export function adbLimit(a) {
  return a[0] === 'install' || a[0] === 'wait-for-device' ? 300_000 : 120_000;
}

/**
 * device.mjs's adb call: `adb(...args)` runs [bin] with [args] (the serial added) and resolves to its output without
 * carriage returns; the promise carries the process (`child`, for a timeout to stop). A call that fails because the
 * connection dropped, or succeeds saying so on stderr (a server started again), is noted in [watch]. No call waits
 * forever: one with no answer in [limitMs] is stopped and fails, saying which it was.
 */
export function adbRunner({ bin, args = (a) => a, watch, limitMs = adbLimit }) {
  const run = promisify(execFile);
  return (...a) => {
    const limit = limitMs(a);
    const p = run(bin, args(a), { maxBuffer: 64 * 1024 * 1024, timeout: limit, killSignal: 'SIGKILL' });
    // A call that succeeds can still say the connection went: adb starts again a server that went away
    // (`* daemon not running; starting now`), and the reverse ports went with the old one.
    p.then(({ stderr }) => { if (stderr) watch?.note(String(stderr)); }, (e) => watch?.note([e?.stderr, e?.message].filter(Boolean).join('\n')));
    const out = p.then(({ stdout }) => String(stdout).replace(/\r/g, ''), (e) => {
      if (e?.killed) e.message = `adb ${a.join(' ').slice(0, 80)}: no answer in ${limit / 1000} s`;
      throw e;
    });
    out.child = p.child;
    return out;
  };
}

/**
 * What to do with screen [batch] whose draw saw [drops] (the watch's since the draw started): `keep` with none,
 * `redraw` while [batch].adbRedraws is under [max], else `give-up`.
 */
export function adbStep(batch, drops, max = MAX_ADB_REDRAWS) {
  if (!drops || !drops.length) return 'keep';
  return (batch.adbRedraws || 0) < max ? 'redraw' : 'give-up';
}

/**
 * Records a redraw of [batch] for [drops]: its count goes up and the drops are kept for its batch.json (`adb`), which
 * the report shows on each of its cards. Returns the log line.
 */
export function noteAdbRedraw(batch, drops, max = MAX_ADB_REDRAWS) {
  batch.adbRedraws = (batch.adbRedraws || 0) + 1;
  (batch.adbDrops ||= []).push(...drops.map((d) => d.what));
  const what = [...new Set(drops.map((d) => d.what))].join('; ');
  return `${batch.id}: the emulator's adb connection dropped while it drew (${what}): drawing it again once adb is back (${batch.adbRedraws} of ${max})`;
}

/** Why [batch]'s cards fail when adb dropped on every draw ([adbStep] `give-up`). */
export function adbGiveUp(batch, drops) {
  const what = [...new Set([...(batch.adbDrops || []), ...drops.map((d) => d.what)])].join('; ');
  return `the emulator's adb connection dropped during each of its ${(batch.adbRedraws || 0) + 1} draws (${what}): not compared`;
}

/** What [batch]'s batch.json says of its redraws (`adb`), or null when adb never dropped while it drew. */
export function adbRecord(batch) {
  if (!batch.adbRedraws) return null;
  return { redraws: batch.adbRedraws, drops: [...new Set(batch.adbDrops || [])] };
}

/** A draw's identity at a moment: the screen being drawn ([current]) and when that draw started ([drawStart]). */
export const drawToken = (current, drawStart) => ({ batch: current, at: drawStart });

/**
 * Whether the draw [token] names is still the one going on: after `/result`'s waits, the app start may have ended,
 * its screen been settled and queued, and `/next` begun another draw (another screen, or the same one again).
 */
export const sameDraw = (token, current, drawStart) => !!token.batch && token.batch === current && token.at === drawStart;

/**
 * device.mjs's handling of a draw that ended (its `/result`, or its app start's end) with [drops] since it started:
 * false with none. Screen [batch] is queued again, its flags from the dropped draw cleared, or past [MAX_ADB_REDRAWS]
 * its cards fail into [failures] (and [adbScreens]); a screen [queue] already holds (the same draw ending both ways: its
 * late `/result` after its app start ended) isn't queued or counted again. Either way, and between screens ([batch]
 * null), adb is [recover]ed: a server that restarted lost the reverse ports, and the next app start couldn't reach the
 * run without them.
 */
export async function settleDrops({ batch, drops, queue, failures, adbScreens, recover, warn = () => {} }) {
  if (!drops || !drops.length) return false;
  if (batch && !queue.includes(batch)) {
    if (adbStep(batch, drops) === 'redraw') {
      warn(noteAdbRedraw(batch, drops));
      batch.blank = false;
      batch.overflow = false;
      queue.unshift(batch);
    } else {
      const why = adbGiveUp(batch, drops);
      for (const id of batch.cases) failures[id] = { why, batch: batch.id, attempts: (batch.adbRedraws || 0) + 1, log: '' };
      adbScreens[batch.id] = { ...adbRecord(batch), gaveUp: true };
      warn(`${batch.id}: ${why}: its cards fail`);
    }
  }
  await recover();
  return true;
}

/**
 * Brings adb back after a drop: `adb reconnect offline`, then waits for the device, then [after] (the run's reverse
 * ports and clock, which a dropped connection loses). [adb] is device.mjs's call, [withTimeout] its bound. Never
 * throws: a device that doesn't come back fails the next app start, which the run handles.
 */
export async function reconnect({ adb, withTimeout, after = async () => {}, warn = () => {} }) {
  await withTimeout(adb('reconnect', 'offline'), 15000).catch(() => {});
  try {
    await withTimeout(adb('wait-for-device'), 120000);
    await after();
    return true;
  } catch (e) {
    warn(`adb didn't come back after the drop (${e.message}): the next app start sets the emulator up again`);
    return false;
  }
}
