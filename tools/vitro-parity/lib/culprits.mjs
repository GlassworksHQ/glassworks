// Which cards of a device-parity screen made Vitro hand it to HA's frontend, and how long the run may look for them
// (device.mjs). Pure: the logcat read, the clock and the log lines are passed in, so test/culprits.test.mjs runs it
// without an emulator. Touches nothing itself.
import { culprits, widthsOf } from './batches.mjs';

/**
 * Card types whose own config can't say whether Vitro draws them natively: what they draw is found at run time.
 * `custom:auto-entities` checks each row its filter matches, and one Vitro doesn't draw natively hands the whole view to
 * HA's frontend (engine-vitro's README, "auto-entities"). When Vitro's log can't be read, such a case is the first one
 * to give a screen of its own.
 */
export const DECIDED_AT_RUN_TIME = ['custom:auto-entities'];

/** Timeouts (ms) of each read of Vitro's log: the first, then one retry with longer for a slow emulator. */
export const LOG_READS = [15_000, 30_000];

/** The logcat command that reads Vitro's own lines: the main buffer's whole content (cleared at each app start). */
export const CULPRIT_LOG = 'logcat -d -b main -s VitroDeviceParity.Vitro:I';

/**
 * The last line of [log] in which Vitro says it hands screen [id] to HA's frontend, or null. The screen's path must end
 * there: `b070` isn't `b070a`'s.
 */
export function handoverLine(log, id) {
  const esc = id.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const path = new RegExp(`/vitro-harness/${esc}(?![\\w-])`);
  return String(log || '').split('\n').reverse().find((l) => l.includes("Vitro doesn't draw") && path.test(l)) || null;
}

/**
 * The cases of [cases] (corpus cases) holding a card type in [DECIDED_AT_RUN_TIME]: empty when none does, or all of
 * them (nothing to split out).
 */
export function decidedAtRunTime(cases) {
  const hit = cases.filter((c) => DECIDED_AT_RUN_TIME.some((t) => JSON.stringify(c.card || c.view_config || {}).includes(`"type":"${t}"`)));
  return hit.length && hit.length < cases.length ? hit.map((c) => c.id) : [];
}

/**
 * The cases of screen [id] ([cases], corpus cases) that made Vitro hand it to HA's frontend, as `{ named, how }`:
 * `log` when Vitro's log names them, `config` when the log couldn't be read and the screen holds cases of a card type
 * decided at run time ([decidedAtRunTime]), `none` when the screen has to be halved.
 *
 * [read] (timeout ms) reads Vitro's log and rejects when it doesn't answer in time. A read that times out, or that has
 * no line for the screen yet, is tried once more ([LOG_READS]) after [pause] ms: on a slow emulator either can happen,
 * and halving a screen costs a web and a Vitro render per step. A line that names no case of the screen (a built-in
 * card's reason, or every case) is an answer: the screen is halved, without a retry or a guess.
 */
export async function findCulprits({ id, cases, read, sleep = (ms) => new Promise((r) => setTimeout(r, ms)), warn = () => {}, reads = LOG_READS, pause = 2000 }) {
  for (let k = 0; k < reads.length; k++) {
    let log;
    try {
      log = await read(reads[k]);
    } catch (e) {
      warn(`${id}: reading Vitro's log for why it hands the screen to HA's frontend: ${e.message || e}${k + 1 < reads.length ? ', reading it once more' : ''}`);
      if (k + 1 < reads.length) await sleep(pause);
      continue;
    }
    const line = handoverLine(log, id);
    if (line) {
      const named = culprits(line, cases);
      const reason = line.slice(line.indexOf("Vitro doesn't draw"), line.indexOf("Vitro doesn't draw") + 200);
      warn(named.length ? `${id}: Vitro's log names ${named.join(', ')}` : `${id}: Vitro's log names no single card (${reason}): halving the screen`);
      return { named, how: named.length ? 'log' : 'none' };
    }
    warn(`${id}: Vitro's log has no line for this screen yet${k + 1 < reads.length ? ', reading it once more' : ''}`);
    if (k + 1 < reads.length) await sleep(pause);
  }
  const guessed = decidedAtRunTime(cases);
  if (guessed.length) {
    warn(`${id}: no reason read from Vitro's log: giving each case whose card is decided at run time (${DECIDED_AT_RUN_TIME.join(', ')}) a screen of its own: ${guessed.join(', ')}`);
    return { named: guessed, how: 'config' };
  }
  warn(`${id}: no reason read from Vitro's log: halving the screen until the card is alone`);
  return { named: [], how: 'none' };
}

/**
 * How many times, and for how long, the run may halve the parts of one original screen to find the card that hands it
 * to HA's frontend. Each halving costs two screens (about 45 s each on CI), and a screen with several such cards and no
 * reason read from the log would otherwise halve down to every card and run the shard past its time limit. Counted per
 * original screen ([take]'s `root`): [steps] halvings, and none after [ms] from its first.
 */
export class SplitBudget {
  constructor({ steps = 6, ms = 10 * 60_000, now = Date.now } = {}) {
    this.steps = steps;
    this.ms = ms;
    this.now = now;
    this.spent = new Map();
  }

  /** True, and counted, when screen [root]'s parts may be halved once more; false once its budget is spent. */
  take(root) {
    const s = this.spent.get(root) || { steps: 0, since: this.now() };
    this.spent.set(root, s);
    if (s.steps >= this.steps || this.now() - s.since > this.ms) return false;
    s.steps++;
    return true;
  }

  /** What screen [root] spent, for the log: `6 halvings in 312 s`. */
  describe(root) {
    const s = this.spent.get(root);
    return s ? `${s.steps} halving${s.steps === 1 ? '' : 's'} in ${Math.round((this.now() - s.since) / 1000)} s` : 'nothing';
  }
}

/**
 * The manifest's `unsettled` entries for [cases] (corpus cases) of screen [batch]: each case, with the widths it is
 * drawn at (CSS px; null for a whole view's), so the report lists each card-width as unsettled, not judged.
 */
export function unsettledEntries(cases, batch, why) {
  return Object.fromEntries(cases.map((c) => [c.id, { why, batch, widths: c.view_config ? null : widthsOf(c).map((w) => w.css) }]));
}
