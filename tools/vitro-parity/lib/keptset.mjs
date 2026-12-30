// Which stored set of Home Assistant's pictures a run may use, and the proof that a set outlives a change of its key.
//
// The nightly stores Home Assistant's side of every screen under a key (lib/webcache.mjs: the harness and the fake home
// that drew it). Any change to those files gives another key, though nearly none changes what the page draws. So a pull
// request that changes the key draws a sample of screens afresh and compares them with the stored ones
// (lib/reusecheck.mjs). When all match, the run leaves a note (an artifact named after the new key) that the old set
// still fits, and a run with that key reads the old set. Any doubt leaves no note, and every screen is drawn afresh.
//
// A full run draws everything afresh all the same, and counts how many pictures differ from the set it replaces: over time
// that says whether kept sets miss anything.
//
// CLI, for CI (pr.yml, select-ci.sh):
//   keptset.mjs find                      # the set this run may use, as job outputs. Reads git, and GitHub through gh.
//   keptset.mjs sample <sample file>      # stdin: affected.py's selection; stdout: the same with the day's sample
//   keptset.mjs part <run dir> <shard>    # what one shard's check found, for `decide`
//   keptset.mjs decide <parts dir> <out>  # writes the note when every shard's check holds
//   keptset.mjs compare <before> <after>  # a full run's set against the one it replaces
//
// Touches: reads the corpus, git and GitHub's API; writes only the files named on its command line and in $RUNNER_TEMP.
import { execFile, execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { availableParallelism, tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { devicePlan, loadCases } from './corpus.mjs';
import { decodePng } from './pngpixels.mjs';
import { CHECK_DIR, VERDICTS, dumpDiffers, verdict } from './reusecheck.mjs';
import { changedInputs, isWebCacheEligible, webCacheGlobalHash } from './webcache.mjs';
import { downloadTo, FRESH, github, GitHubError, line, say } from './webset.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
// Artifacts, not cache entries: GitHub evicts what no run read lately once the caches pass 10 GB (a nightly's set was gone
// after 49 minutes). Not `vitro-parity-*`: vitro-parity-issues downloads those.
const NOTE = 'kept-pictures-';
const readJson = (path) => JSON.parse(readFileSync(path, 'utf8'));
/** A set older than this is never used: the nightly stores one a day. */
export const MAX_AGE_H = 36;
/** Screens in a day's sample. */
export const SAMPLE = 40;
/** The fewest screens whose check says enough, and the largest share of them that may stay unjudged. */
export const MIN_JUDGED = 30;
export const MAX_UNJUDGED = 0.1;

/**
 * The inputs of the key a sample can speak for: the code that drives and reads the page. A change to anything else (the
 * fake home and its answers, Home Assistant's frontend, the pins, the fixtures) changes what single cases show, which a
 * sample can miss (#3625 changed two statistics cases), so it always ends the set.
 */
export const SAMPLED = [
  'tools/vitro-parity/device.mjs',
  'tools/vitro-parity/lib/batches.mjs',
  'tools/vitro-parity/lib/casekeys.mjs',
  'tools/vitro-parity/lib/corpus.mjs',
  'tools/vitro-parity/lib/devicepage.mjs',
  'tools/vitro-parity/lib/harness.mjs',
  'tools/vitro-parity/lib/slots.mjs',
  'engines/engine-vitro/src/androidTest/assets/parity-extension/content.js',
  'engines/engine-vitro/src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt',
];
const SAMPLED_DIR = 'engines/engine-vitro/src/deviceParity/';

/** Those of the changed [inputs] no sample can speak for. */
export const endsSet = (inputs) => inputs.filter((f) => !SAMPLED.includes(f) && !f.startsWith(SAMPLED_DIR));

const ageHours = (at, now) => (now - Date.parse(at)) / 3_600_000;
const young = (at, now) => ageHours(at, now) >= 0 && ageHours(at, now) <= MAX_AGE_H;

/**
 * The set a run with [key] may read: its own, or an older one a note says still fits. [baseKey] is the key of the commit
 * a pull request is compared with and [changed] the inputs it changes: with a set for that one, the run proves whether it
 * still fits. [set] asks GitHub for a key's newest set (lib/webset.mjs's pickSet) and [notes] for its notes ({from, set}: a
 * key, and the set's id).
 */
export function findSet({ key, baseKey = null, changed = [], set, notes, now }) {
  const usable = (k) => {
    const own = set(k);
    if (own && young(own.drawn, now)) return { from: k, ...own };
    for (const n of notes(k)) {
      const s = set(n.from);
      if (s && s.id === n.set && young(s.drawn, now)) return { from: n.from, ...s };
    }
    return null;
  };
  const mine = usable(key);
  if (mine) return { state: mine.from === key ? 'own' : 'kept', ...mine };
  if (!baseKey || baseKey === key || !changed.length) return { state: 'none', why: `no set of the last ${MAX_AGE_H} hours has this key` };
  const ends = endsSet(changed);
  if (ends.length) return { state: 'none', why: `this change alters what the pictures are drawn from (${ends.join(', ')})` };
  const base = usable(baseKey);
  return base ? { state: 'prove', ...base } : { state: 'none', why: 'the base has no usable set either' };
}

/** What a run says when it couldn't find out whether there are stored pictures ([why]). */
const unread = ({ why, github: theirs }) => `${theirs ? "GitHub didn't answer, so this run doesn't know" : "The stored sets couldn't be read, so this run doesn't know"} `
  + `whether there are stored pictures (${why}): ${FRESH}. Run this job again to look once more.`;

const WINDOW = 'it merges only from about 08:00 UTC until the nightly starts, which stores new ones';

/**
 * When a pull request that changes the inputs [changed] of the key may merge (README.md, "A change to the key of the stored
 * pictures"), given the [state] [findSet] found for it; '' when it changes none.
 */
export function mergeRule(changed, state) {
  if (!changed?.length) return '';
  const names = (files) => files.map((f) => f.split('/').pop()).join(', ');
  const ends = endsSet(changed);
  if (ends.length) return `This pull request changes what the stored pictures are drawn from (${names(ends)}), so ${WINDOW}.`;
  const own = `This pull request changes the stored pictures' key, but only by the parity run's own code (${names(changed)}).`;
  if (state === 'prove') return `${own} It can merge at any time once its draw has proved that the pictures still fit: the job vitro-parity-kept says so.`;
  if (state === 'kept' || state === 'own') return `${own} The pictures are proved to fit already, so it can merge at any time.`;
  if (state === 'unread') return `${own} The stored pictures couldn't be looked up, so nothing is proved yet: run vitro-parity-select again. Until then ${WINDOW}.`;
  return `${own} There are no stored pictures its draw could prove, so ${WINDOW}.`;
}

/** The [day]'s sample of [screens]: the next [size] in an order that never changes, so every screen gets its turn. */
export function sampleOf(screens, day, size = SAMPLE) {
  const at = (b) => createHash('sha256').update(`${b.cases.join('\n')}\n${b.viewport ?? ''}\n${b.onlyWidth?.css ?? ''}`).digest('hex');
  const order = [...screens].map((b) => [at(b), b]).sort((a, b) => (a[0] < b[0] ? -1 : 1)).map(([, b]) => b);
  if (order.length <= size) return order;
  const from = (day * size) % order.length;
  return Array.from({ length: size }, (_, i) => order[(from + i) % order.length]);
}

/** affected.py's [selection] with the cases of [sample]; a full draw holds them already. */
export function withSample(selection, sample) {
  if (selection.mode === 'full') return selection;
  return { ...selection, mode: 'selected', cases: [...new Set([...selection.cases, ...sample.flatMap((b) => b.cases)])] };
}

/** What a shard's check found, from its [driver] file and the comparison's [results]. */
export function partOf(driver, results) {
  if (!driver) return { checked: [], judged: 0, bad: [], unjudged: 0, uncompared: false };
  const v = verdict(driver, results);
  return { checked: [...new Set(Object.values(driver.checked).flat())], screens: v.checked, judged: v.judged, bad: v.bad, uncompared: v.uncompared };
}

/** Whether the set still fits, from every shard's [parts] of [shards] and the [sample]'s cases: `{ok, why}`. */
export function decide(parts, shards, sample) {
  const sum = (k) => parts.reduce((n, p) => n + (p[k] ?? 0), 0);
  const [screens, judged] = [sum('screens'), sum('judged')];
  const bad = parts.flatMap((p) => p.bad);
  const seen = new Set(parts.flatMap((p) => p.checked));
  const sampled = sample.filter((id) => seen.has(id)).length;
  const no = (why) => ({ ok: false, why, screens, judged });
  if (parts.length !== shards) return no(`${parts.length} of ${shards} shards told what they found`);
  if (bad.length) return no(`Home Assistant's page draws ${bad.length} card(s) another way: ${bad.slice(0, 5).join('; ')}`);
  if (parts.some((p) => p.uncompared)) return no('a shard never compared its screens');
  if (judged < MIN_JUDGED) return no(`only ${judged} screens could be judged, of at least ${MIN_JUDGED}`);
  if (screens - judged > screens * MAX_UNJUDGED) return no(`${screens - judged} of ${screens} screens couldn't be judged`);
  if (sampled * 2 < sample.length) return no(`only ${sampled} of the sample's ${sample.length} cases had a stored picture`);
  return { ok: true, why: `${judged} of ${screens} screens judged, all the same`, screens, judged };
}

/** Whether two screenshots differ where one sees it: two draws of the same page have single pixels a few shades apart. */
export function looksDifferent(a, b, { shades = 24, pixels = 150 } = {}) {
  if (a.equals(b)) return false;
  let x, y;
  try { [x, y] = [decodePng(a), decodePng(b)]; } catch { return true; }
  if (x.width !== y.width || x.height !== y.height) return true;
  let n = 0;
  for (let i = 0, j = 0; i < x.px.length; i += x.bpp, j += y.bpp) {
    if ((Math.abs(x.px[i] - y.px[j]) > shades || Math.abs(x.px[i + 1] - y.px[j + 1]) > shades || Math.abs(x.px[i + 2] - y.px[j + 2]) > shades) && ++n >= pixels) return true;
  }
  return false;
}

/** [compareSets] over all cores: each share in a process of its own. */
async function compareAll(before, after) {
  const of = Math.min(availableParallelism(), 8);
  const parts = await Promise.all(Array.from({ length: of }, (_, part) => promisify(execFile)(process.execPath,
    [fileURLToPath(import.meta.url), 'compare-part', before, after, String(part), String(of)], { maxBuffer: 16 << 20 }).then((r) => JSON.parse(r.stdout))));
  const sum = (k) => parts.reduce((n, p) => n + p[k], 0);
  return { ...parts[0], compared: sum('compared'), late: sum('late'), words: parts.flatMap((p) => p.words).sort(), pixels: parts.flatMap((p) => p.pixels).sort() };
}

/**
 * How the pictures in [after] differ from those in [before], two folders of a set, screen by screen: the screens whose
 * texts or places differ, those where only pixels do, and how many there was no time for ([budgetMs]). [part] [of]: a share
 * of the screens, as decoding them all takes one core minutes.
 */
export function compareSets(before, after, { budgetMs = 240_000, now = Date.now, part = 0, of = 1 } = {}) {
  const screens = (dir) => new Map(readdirSync(dir).filter((f) => f.endsWith('.json')).map((f) => [f, readJson(join(dir, f))])
    .filter(([, w]) => w.screenId).map(([f, w]) => [w.screenId, { w, png: join(dir, f.replace(/json$/, 'png')) }]));
  const [a, b] = [screens(before), screens(after)];
  const until = now() + budgetMs;
  const out = { before: a.size, after: b.size, compared: 0, words: [], pixels: [], late: 0 };
  for (const [k, id] of [...a.keys()].filter((i) => b.has(i)).sort().entries()) {
    if (k % of !== part) continue;
    const [x, y] = [a.get(id), b.get(id)];
    if (now() > until) { out.late++; continue; }
    out.compared++;
    const name = (y.w.cases ?? []).slice(0, 3).join(', ') + ((y.w.cases?.length ?? 0) > 3 ? `, … (${y.w.cases.length} cases)` : '');
    const why = dumpDiffers(x.w.dump, y.w.dump);
    if (why.length) out.words.push(`${name}: ${why[0]}`);
    else if (looksDifferent(readFileSync(x.png), readFileSync(y.png))) out.pixels.push(name);
  }
  return out;
}

/** The notes pull requests' runs left for a key; never a fork's. */
function notesOf(repo, artifacts) {
  return (key) => artifacts(NOTE + key)
    .filter((a) => !a.expired && a.workflow_run?.repository_id > 0 && a.workflow_run.repository_id === a.workflow_run.head_repository_id)
    .map((a) => {
      const dir = mkdtempSync(join(process.env.RUNNER_TEMP || tmpdir(), 'kept-'));
      try {
        downloadTo(repo, a.id, join(dir, 'note.zip'));
        return JSON.parse(execFileSync('unzip', ['-p', join(dir, 'note.zip'), 'kept.json'], { encoding: 'utf8' }));
      } finally {
        rmSync(dir, { recursive: true, force: true });
      }
    }).filter((n) => n.key === key && /^[0-9a-f]{32}$/.test(n.from ?? ''));
}

/** The key of the commit a pull request's merge is compared with, and the inputs it changes. */
function baseOf() {
  const git = (...args) => execFileSync('git', args, { cwd: ROOT, encoding: 'utf8', maxBuffer: 64 << 20 });
  const changed = changedInputs(git('diff', '--name-only', '--no-renames', 'HEAD^1', 'HEAD').split('\n'));
  if (!changed.length) return { changed, baseKey: null };
  const dir = mkdtempSync(join(process.env.RUNNER_TEMP || tmpdir(), 'base-'));
  try {
    git('worktree', 'add', '--detach', '--quiet', join(dir, 'tree'), 'HEAD^1');
    // The base's own list of inputs, so by its own code.
    const baseKey = execFileSync(process.execPath, [join(dir, 'tree', 'tools', 'vitro-parity', 'lib', 'webcache.mjs'), '--global-hash'], { encoding: 'utf8' }).trim();
    return { changed, baseKey };
  } finally {
    git('worktree', 'remove', '--force', join(dir, 'tree'));
    rmSync(dir, { recursive: true, force: true });
  }
}

const [command, ...argv] = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url) ? process.argv.slice(2) : [];

if (command === 'find') {
  const key = webCacheGlobalHash(ROOT);
  // The nightly and a full manual run draw everything afresh; the set they find is the one theirs replaces.
  const full = ['schedule', 'workflow_dispatch'].includes(process.env.EVENT) && !process.env.DISPATCH_BASE;
  let found;
  let changed = [];
  try {
    const { artifacts, set } = github(process.env.REPO);
    const base = process.env.EVENT === 'pull_request' ? baseOf() : {};
    changed = base.changed ?? [];
    found = findSet({ key, ...base, set, notes: notesOf(process.env.REPO, artifacts), now: Date.now() });
  } catch (e) {
    // Not knowing isn't "there are none": it says whose error it is, and that another run can find them.
    found = { state: 'unread', why: line(e), github: e instanceof GitHubError };
    console.error(`::warning title=Stored pictures::${unread(found)}`);
  }
  console.log([`own=${key}`, `key=${full ? key : found.from ?? ''}`, `set=${found.id ?? ''}`, `digest=${found.digest ?? ''}`, `run=${found.run ?? ''}`,
    `prove=${found.state === 'prove'}`, `replaced=${full ? found.from ?? '' : ''}`,
    `rule=${mergeRule(changed, found.state)}`].join('\n'));
  const from = `the set drawn by run ${found.run} (${found.drawn})`;
  say(full ? "A full run: every screen of Home Assistant's page is drawn afresh and stored." : {
    own: `Home Assistant's pictures come from ${from}, with this run's own key \`${key}\`.`,
    kept: `Home Assistant's pictures come from ${from}, with key \`${found.from}\`. It was proved to fit this run's key \`${key}\`.`,
    prove: `This pull request changes the stored pictures' key to \`${key}\`. Its draw checks whether ${from}, with key \`${found.from}\`, still fits.`,
    none: `No stored pictures: ${FRESH} (${found.why}).`,
    unread: unread(found),
  }[found.state]);
} else if (command === 'sample') {
  const { screens } = devicePlan(CORPUS, loadCases(CORPUS));
  const sample = sampleOf(screens.filter(isWebCacheEligible), Math.floor(Date.now() / 86_400_000));
  writeFileSync(argv[0], [...new Set(sample.flatMap((b) => b.cases))].join(','));
  console.log(JSON.stringify(withSample(JSON.parse(readFileSync(0, 'utf8')), sample)));
} else if (command === 'part') {
  const dir = join(argv[0], CHECK_DIR);
  const read = (f) => { try { return readJson(join(dir, f)); } catch { return null; } };
  console.log(JSON.stringify({ shard: Number(argv[1]), ...partOf(read('driver.json'), read(VERDICTS)?.results ?? null) }));
} else if (command === 'decide') {
  const parts = readdirSync(argv[0], { recursive: true }).filter((f) => String(f).endsWith('.json')).map((f) => readJson(join(argv[0], String(f))));
  const { SHARDS, SAMPLE_CASES, KEY, FROM, SET: set } = process.env;
  const d = decide(parts, Number(SHARDS), (SAMPLE_CASES ?? '').split(',').filter(Boolean));
  if (d.ok) writeFileSync(argv[1], JSON.stringify({ key: KEY, from: FROM, set: Number(set), judged: d.judged, screens: d.screens }));
  const text = d.ok ? `**The stored pictures of key \`${FROM}\` still fit key \`${KEY}\`:** ${d.why}.` : `**The stored pictures are dropped for key \`${KEY}\`:** ${d.why}. Runs with this key draw every screen of Home Assistant's page afresh until the next full run on main.`;
  say(text);
  const rule = d.ok ? 'They still fit, so this pull request can merge at any time. If another change to their key merges first, take main in and let it draw again.' : `The proof that they still fit failed (${d.why.replace(/[\r\n]+/g, ' ')}), so ${WINDOW}.`;
  say(rule);
  console.log(`::${d.ok ? 'notice' : 'warning'} title=Stored pictures::${rule}`);
} else if (command === 'compare-part') {
  console.log(JSON.stringify(compareSets(argv[0], argv[1], { part: Number(argv[2]), of: Number(argv[3]) })));
} else if (command === 'compare') {
  const kept = process.env.FROM !== process.env.KEY;
  const which = `run's set and the one before it (key \`${process.env.FROM}\`, ${kept ? 'kept over a change of the key' : 'the same key, so this shows how much two draws differ by themselves'})`;
  try {
    const c = await compareAll(argv[0], argv[1]);
    const list = (items) => items.slice(0, 30).map((x) => `- ${x.replace(/[\r\n]+/g, ' ')}`).join('\n') + (items.length > 30 ? `\n- … and ${items.length - 30} more` : '');
    say(`**This ${which}:** ${c.compared} of ${c.after} screens compared; ${c.words.length} differ in texts or places, ${c.pixels.length} only in pixels.${c.late ? ` No time for ${c.late} more.` : ''}`);
    if (c.words.length) say(`Texts or places:\n\n${list(c.words)}`);
    if (c.pixels.length) say(`Only pixels:\n\n${list(c.pixels)}`);
  } catch (e) {
    say(`This ${which} couldn't be compared (${line(e)}).`);
  }
} else if (command !== undefined) {
  console.error('usage: keptset.mjs find | sample <file> | part <run dir> <shard> | decide <parts dir> <out> | compare <before> <after>');
  process.exitCode = 2;
}
