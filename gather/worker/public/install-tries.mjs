// Installs instead of results: one install that stopped five times isn't five installs that stopped once. Kiln says
// with each result only whether it was the 1st, 2nd, 3rd to 5th or a later try, so first tries count the installs.
// Nothing here connects two results, and what could point at one person is counted apart (counts) or not given out.
import { kilnBuildTime } from './install-stats.mjs';

/** Below this many, nothing is split by the computer's system, and nothing is compared or given as a percentage. */
export const fewest = 5;
/** What counts as worse: at least this many points more in 100, and this unlikely to be luck. */
const muchMore = 30;
const luck = 0.01;

/**
 * One result as the separate weekly counts it is added to. The version of the device, the computer's system and
 * Kiln's build are never kept together. The number of the try stays with Kiln's build; with the system, only whether it
 * was the first.
 */
export function counts(input) {
  const { try: nth, kiln, system, ...result } = input;
  const { frame } = result;
  return {
    result,
    ...(nth && { build: { frame, kiln: kiln ?? 'unknown', result: result.result, try: nth } }),
    ...(system && {
      system: {
        frame,
        system,
        result: result.result,
        ...(nth && { first: nth === 1 }),
        ...((result.result === 'failure' || result.reason === 'usbNotPicked') && { reason: known(result) }),
      },
    }),
  };
}

// A loader reason without its step is what older Kilns said about any error they had no name for.
function known({ reason, step }) {
  return reason === 'loaderStart' && !step ? 'other' : reason;
}

const sum = (rows, test = () => true) => rows.reduce((n, row) => (test(row) ? n + row.count : n), 0);
const is = (result) => (row) => row.result === result;

function by(rows, key) {
  const found = new Map();
  for (const row of rows) found.set(row[key], [...(found.get(row[key]) ?? []), row]);
  return [...found];
}

/** How likely at least `a` of `n` stop when it's as before, where `b` of `m` did (Fisher's exact test, one side). */
export function chance(a, n, b, m) {
  const logs = [0];
  for (let i = 1; i <= n + m; i++) logs.push(logs[i - 1] + Math.log(i));
  const choose = (of, k) => logs[of] - logs[k] - logs[of - k];
  let p = 0;
  for (let i = Math.max(a, a + b - m); i <= Math.min(n, a + b); i++)
    p += Math.exp(choose(n, i) + choose(m, a + b - i) - choose(n + m, a + b));
  return Math.min(1, p);
}

/**
 * Since which build first tries stop more often. Kiln is deployed many times a day, so one build has a result or two:
 * this compares all builds from one on with all before it. A first try that was left counts on neither side. `few`:
 * there is nothing to compare yet.
 */
export function jump(builds) {
  const known = builds
    .filter((b) => kilnBuildTime(b.kiln) !== undefined && b.finished + b.stopped > 0)
    .sort((a, b) => (a.kiln < b.kiln ? -1 : 1));
  const all = (some) => ({
    stopped: some.reduce((n, b) => n + b.stopped, 0),
    of: some.reduce((n, b) => n + b.stopped + b.finished, 0),
  });
  let best = 'few';
  let least = luck;
  for (let i = 1; i < known.length; i++) {
    const before = all(known.slice(0, i));
    const after = all(known.slice(i));
    if (before.of < fewest || after.of < fewest) continue;
    if (best === 'few') best = 'none';
    // in whole numbers: 0.7 - 0.4 isn't quite 0.3
    if (100 * (after.stopped * before.of - before.stopped * after.of) < muchMore * before.of * after.of) continue;
    const p = chance(after.stopped, after.of, before.stopped, before.of);
    if (p >= least) continue;
    least = p;
    best = { kiln: known[i].kiln, before: { kiln: known[i - 1].kiln, ...before }, after };
  }
  return best;
}

const first = (row) => row.try === 1 || row.first === true;
const totals = (rows) => ({
  started: sum(rows, first),
  finished: sum(rows, is('success')),
  stopped: sum(rows, is('failure')),
  left: sum(rows, (row) => row.result === 'abandoned' && row.reason !== 'usbNotPicked'),
});

/**
 * Each frame's installs, from the weekly counts (counts) with a `count` each. Frames only older Kilns installed are left
 * out.
 */
export function frameInstalls(results, builds, systems) {
  return by(builds, 'frame')
    .map(([frame, own]) => {
      const all = totals(own);
      const results_ = results.filter((row) => row.frame === frame && row.result !== 'download');
      const mine = systems.filter((row) => row.frame === frame);
      // newest first, then those without a time
      const real = (kiln) => (kilnBuildTime(kiln) === undefined ? '' : 'z') + kiln;
      const perBuild = by(own, 'kiln').sort(([a], [b]) => (real(a) < real(b) ? 1 : -1));
      return {
        frame,
        ...all,
        after: [1, 2, 3, 4].map((nth) => sum(own, (row) => row.result === 'success' && row.try === nth)),
        untracked: Math.max(0, sum(results_, (row) => row.reason !== 'usbNotPicked') - sum(own)),
        builds: perBuild.map(([kiln, rows]) => ({ kiln, ...totals(rows) })),
        systems: all.started < fewest ? 'few' : bySystem(mine),
        jump: jump(
          perBuild.map(([kiln, rows]) => ({
            kiln,
            finished: sum(rows, (row) => first(row) && row.result === 'success'),
            stopped: sum(rows, (row) => first(row) && row.result === 'failure'),
          })),
        ),
      };
    })
    .sort((a, b) => (a.frame < b.frame ? -1 : 1));
}

function bySystem(rows) {
  return by(rows, 'system')
    .map(([system, own]) => {
      const reasons = by(own.filter(is('failure')), 'reason').sort(
        (a, b) => sum(b[1]) - sum(a[1]) || (a[0] < b[0] ? -1 : 1),
      );
      return {
        system,
        ...totals(own),
        notPicked: sum(own, (row) => row.reason === 'usbNotPicked' && row.result === 'abandoned'),
        ...(reasons.length && { reason: reasons[0][0] }),
      };
    })
    .sort((a, b) => b.started - a.started || (a.system < b.system ? -1 : 1));
}
