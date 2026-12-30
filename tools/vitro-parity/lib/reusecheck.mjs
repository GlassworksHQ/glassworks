// The spot check on reused pictures: whether Home Assistant's page still draws what the web render cache holds.
//
// A device run that reads the cache (lib/webcache.mjs) draws a few of the screens it could have reused all the same:
// [CHECK_SHARE] of them, at least one a shard and Home Assistant release, other ones on every run and the same ones when
// a run's failed jobs run again. The fresh picture goes into the parity comparison, and the reused one is held to it:
//   - texts and card places, here, in the driver ([dumpDiffers]). A wrong text or a moved card counts however small.
//   - pictures, in DeviceParityReportTest with the gates every card is held to. Only a clear failure counts (past a gate
//     by its CLEAR_MARGIN); a borderline one is listed in the job's summary, so a slow drift shows.
// A screen that differs in either is drawn once more. The set is out of date only when both fresh draws differ from it
// and not from each other; one bad draw, or a screen that isn't steady, never counts against it. What couldn't be judged
// is said, with why. A bad set fails its shard, and says that it isn't a Vitro difference.
//
// CLI, after the comparison (pr.yml), for the job summary and the verdict:
//   node tools/vitro-parity/lib/reusecheck.mjs <the run's output folder>     (exit 1: the reused pictures are out of date)
//
// Touches: writes <out>/reuse-check/, prints Markdown, and appends it to $GITHUB_STEP_SUMMARY when set. No network.
import { createHash, randomUUID } from 'node:crypto';
import { appendFileSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pixelsDiffer } from './pngpixels.mjs';

export const CHECK_SHARE = 0.02;
/** The label that turns reuse off (select-ci.sh reads it). */
export const FRESH_LABEL = 'device-fresh';
/** The check's folder in the run's output. No `report.json` or `run-*-of-*.json` in it: report_issues.py reads those. */
export const CHECK_DIR = 'reuse-check';
export const VERDICTS = 'verdicts.json';
/** How far a card may sit from its place, device px: what rounding to whole pixels alone can move it. */
const MAX_MOVE_PX = 1;

/**
 * Which of [ids], screens with a picture to reuse, are drawn all the same: [CHECK_SHARE], at least one. [seed] orders
 * them, so a rerun of the same job checks the same screens and can't pass by checking others.
 */
export function pickChecks(ids, seed, share = CHECK_SHARE) {
  const order = (id) => createHash('sha256').update(`${seed}\n${id}`).digest('hex');
  const want = Math.max(1, Math.ceil(ids.length * share));
  return new Set([...ids].sort((a, b) => (order(a) < order(b) ? -1 : 1)).slice(0, want));
}

const said = (t) => t?.visible ?? t?.text ?? '';

/** What differs between two draws' texts and card places, a line each; none when they say the same. */
export function dumpDiffers(a, b) {
  const out = [];
  const [sa, sb] = [a?.slots ?? [], b?.slots ?? []];
  if (sa.length !== sb.length) return [`${sa.length} cards against ${sb.length}`];
  const dpr = b?.dpr ?? 1;
  sa.forEach((s, i) => {
    const off = Math.max(...['x', 'y', 'w', 'h'].map((k) => Math.abs((s[k] ?? 0) - (sb[i][k] ?? 0)) * dpr));
    if (!(off <= MAX_MOVE_PX + 0.01)) out.push(`card ${i + 1} (${sb[i].type ?? 'card'}) is ${off.toFixed(1)} device px off`);
  });
  const texts = (what, x, y) => {
    if (x.length !== y.length) out.push(`${what}: ${x.length} texts against ${y.length}`);
    for (let i = 0; i < Math.min(x.length, y.length); i++) if (x[i] !== y[i]) out.push(`${what}: “${x[i]}” against “${y[i]}”`);
  };
  texts('cards', (a?.texts ?? []).map(said), (b?.texts ?? []).map(said));
  const [ca, cb] = [a?.charts ?? [], b?.charts ?? []];
  for (let i = 0; i < Math.min(ca.length, cb.length); i++) {
    if (!ca[i]?.waiting && !cb[i]?.waiting) texts(`chart ${i + 1}`, (ca[i]?.texts ?? []).map(said), (cb[i]?.texts ?? []).map(said));
  }
  return out;
}

const steady = (r) => r?.stable === true && !(r.moving?.length);

/** A web result in the shape Vitro's side has (whole screen px), so the comparison can hold one web picture to another. */
export function asVitroSide(web) {
  const w = structuredClone(web);
  const d = w.dump;
  const dpr = d.dpr ?? w.screen?.density ?? 1;
  const [vx, vy] = [d.viewX ?? 0, d.viewY ?? 0];
  const px = (o) => {
    if (Array.isArray(o)) return o.forEach(px);
    if (!o || typeof o !== 'object') return undefined;
    if (['x', 'y', 'w', 'h'].every((k) => typeof o[k] === 'number')) {
      Object.assign(o, { x: Math.round(o.x * dpr) + vx, y: Math.round(o.y * dpr) + vy, w: Math.round(o.w * dpr), h: Math.round(o.h * dpr) });
    } else if (['x', 'w', 'cy'].every((k) => typeof o[k] === 'number')) {
      // A chart's label: its middle instead of a box, and Vitro's aren't whole px either.
      Object.assign(o, { x: o.x * dpr + vx, w: o.w * dpr, cy: o.cy * dpr + vy });
    }
    return Object.values(o).forEach(px);
  };
  px(d);
  for (const k of ['viewX', 'viewY', 'dpr']) delete d[k];
  for (const k of ['undrawnIslands', 'missedIslands', 'missedWhy']) delete w[k];
  return { ...w, engine: 'vitro' };
}

/** The comparison's folders of screen [id]: the reused picture against the last fresh one, against the first, and the two fresh ones. */
const FIRST = '~first';
const FRESH = '~fresh';

/** One run's spot check: which screens it draws all the same, and what they showed. */
export class ReuseCheck {
  /**
   * [seed]: the run and its shard. The same on a rerun; any run on its own machine gets one of its own. [key]: the
   * stored pictures' key. [prove]: the run asks whether a set of an older key still fits (lib/keptset.mjs), so every
   * screen with a stored picture is drawn afresh and checked.
   */
  constructor(out, { from = '', key = '', prove = false, seed = randomUUID(), log = console.log } = {}) {
    this.dir = join(out, CHECK_DIR);
    this.seed = seed;
    this.log = log;
    this.planned = new Set();
    this.releases = new Set();
    this.held = new Map();
    this.pairs = {};
    this.share = prove ? 1 : CHECK_SHARE;
    this.report = { from, key, prove, reused: 0, checked: {}, unjudged: {}, bad: {} };
    rmSync(this.dir, { recursive: true, force: true });
  }

  /** Picks among [reusable] (ids of [release]'s screens with a picture to reuse), once a release. */
  plan(release, reusable) {
    if (this.releases.has(release) || !reusable.length) return;
    this.releases.add(release);
    const picked = pickChecks(reusable, `${this.seed}\n${release}`, this.share);
    this.log(`  the reused pictures' check: ${[...picked].join(', ')} of HA ${release}'s ${reusable.length} reusable screen(s) are drawn again`);
    for (const id of picked) this.planned.add(id);
  }

  /** Whether screen [id], showing [cases], is drawn although [hit] (readWebCache's) could stand in for it. */
  takes(id, hit, cases) {
    if (!this.planned.has(id)) return false;
    if (!this.held.has(id)) this.held.set(id, { hit, cases, fresh: [] });
    return true;
  }

  /** A fresh web result of screen [id], its picture at [png]; kept only for a screen being checked, and only when it drew. */
  drew(id, web, png) {
    const h = this.held.get(id);
    if (h && web.ready === true && Array.isArray(web.dump?.slots) && existsSync(png)) h.fresh.push({ web: structuredClone(web), png: readFileSync(png) });
  }

  /** Whether the reused picture of screen [id], or its texts or places, differ from its one fresh draw's, so it has to be drawn again. */
  wantsAnother(id) {
    const h = this.held.get(id);
    if (h?.fresh.length !== 1 || !steady(h.hit.json) || !steady(h.fresh[0].web)) return false;
    return dumpDiffers(h.hit.json.dump, h.fresh[0].web.dump).length > 0 || pixelsDiffer(readFileSync(h.hit.pngPath), h.fresh[0].png);
  }

  /** Screen [id] is done, its [manifest] (batch.json) as kept: what the check found, and the pairs for the comparison. */
  settle(id, manifest) {
    const h = this.held.get(id);
    if (!h) return;
    this.held.delete(id);
    this.report.checked[id] = h.cases;
    if (!h.fresh.length) {
      this.report.unjudged[id] = 'Home Assistant\'s page never got ready';
      return;
    }
    const [first, last] = [h.fresh.at(-2), h.fresh.at(-1)];
    if (!steady(h.hit.json) || !h.fresh.every((f) => steady(f.web))) {
      this.report.unjudged[id] = 'it was still moving';
    } else {
      const why = dumpDiffers(h.hit.json.dump, last.web.dump);
      if (why.length && !first) this.report.unjudged[id] = `it differed, and no second draw confirmed it (${why[0]})`;
      else if (why.length && dumpDiffers(first.web.dump, last.web.dump).length) this.report.unjudged[id] = `two fresh draws differ from each other (${why[0]})`;
      else if (why.length) this.report.bad[id] = why;
    }
    const reused = { web: h.hit.json, png: readFileSync(h.hit.pngPath) };
    this.pair(id, manifest, reused, last);
    if (first) {
      this.pair(id + FIRST, manifest, reused, first);
      this.pair(id + FRESH, manifest, first, last);
    }
  }

  /** One folder for the comparison: [a] on the web's side, [b] on Vitro's. */
  pair(name, manifest, a, b) {
    const dir = join(this.dir, name);
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, 'batch.json'), JSON.stringify({ ...manifest, load: undefined }));
    writeFileSync(join(dir, 'web.png'), a.png);
    writeFileSync(join(dir, 'web.json'), JSON.stringify(a.web));
    writeFileSync(join(dir, 'vitro.png'), b.png);
    writeFileSync(join(dir, 'vitro.json'), JSON.stringify(asVitroSide(b.web)));
    this.pairs[name] = 1;
  }

  /** Writes what the comparison and the verdict read, for a run that reused [reused] screens. */
  finish(reused) {
    this.report.reused = reused;
    // Split into other screens, or failed, after it was picked: it never came to a result of its own.
    for (const [id, h] of this.held) {
      this.report.checked[id] = h.cases;
      this.report.unjudged[id] = 'its screen was split or failed before it was done';
    }
    mkdirSync(this.dir, { recursive: true });
    writeFileSync(join(this.dir, 'run-check.json'), JSON.stringify({ shard: '0/1', screens: Object.keys(this.pairs).length, screenMs: this.pairs }));
    writeFileSync(join(this.dir, 'driver.json'), JSON.stringify(this.report, null, 1));
  }
}

/** The verdict on a run's reused pictures: [driver] is driver.json, [results] the comparison's rows (null: it never ran). */
export function verdict(driver, results) {
  const name = (id) => (driver.checked[id] ?? []).join(', ') || id;
  const bad = Object.entries(driver.bad).map(([id, why]) => `${name(id)}: ${why.slice(0, 3).join('; ')}`);
  const unjudged = Object.entries(driver.unjudged).map(([id, why]) => `${name(id)}: ${why}`);
  const borderline = [];
  const rows = new Map((results ?? []).map((r) => [`${r.batch}\n${r.width}\n${r.case}`, r]));
  const judged = new Set(Object.keys(driver.bad));
  const clear = (r) => r?.status !== 'unsettled' && r?.status !== 'error' && r?.clearChecks?.length > 0;
  const passes = (r) => r != null && r.status !== 'unsettled' && r.status !== 'error' && !r.clearChecks?.length;
  for (const r of results ?? []) {
    if (!(r.batch in driver.checked)) continue;
    const line = `${r.width}/${r.case}: ${(r.reasons ?? []).slice(0, 3).join('; ')}`;
    const other = (suffix) => rows.get(`${r.batch}${suffix}\n${r.width}\n${r.case}`);
    if (r.status === 'error') unjudged.push(`${line} (this draw failed, which says nothing about the stored picture)`);
    else if (r.status === 'unsettled') unjudged.push(`${r.width}/${r.case}: ${r.unsettled || 'the report gives no reason'}`);
    else if (!clear(r)) {
      if (!(r.batch in driver.unjudged)) judged.add(r.batch);
      if (r.checks?.length) borderline.push(line);
    } else if (clear(other(FIRST)) && passes(other(FRESH))) {
      bad.push(line);
      judged.add(r.batch);
    } else unjudged.push(`${line} (not confirmed by a second fresh draw)`);
  }
  const checked = Object.keys(driver.checked).length;
  const uncompared = checked > 0 && !results;
  return { ok: !bad.length && !uncompared, bad, borderline, unjudged: [...new Set(unjudged)], checked, judged: judged.size, uncompared };
}

/** The verdict in the job summary's words. */
export function describe(driver, v) {
  const list = (items) => items.slice(0, 20).map((x) => `- ${x.replace(/[\r\n]+/g, ' ')}`).join('\n') + (items.length > 20 ? `\n- … and ${items.length - 20} more` : '');
  const from = (driver.from ? ` from run ${driver.from}` : '') + (driver.key ? `, drawn with key \`${driver.key}\`` : '');
  const out = [`**Reused pictures of Home Assistant's page:** ${driver.reused} screen(s)${from}. ${v.checked} more drawn again to check them, ${v.judged} of them judged.`];
  if (v.bad.length && driver.prove) {
    out.push('', "**The stored pictures no longer fit this pull request's key.** Nothing to do: runs with the new key draw every screen afresh until the next full run on main.", '', list(v.bad));
  } else if (v.bad.length) {
    out.push('', '**The reused pictures are out of date.** This is about the stored pictures of Home Assistant\'s page, not a Vitro difference: '
      + `Home Assistant's page now draws these another way. Until they're drawn afresh, this shard's own differences may come from the old pictures too.`,
    '', `1. Add the \`${FRESH_LABEL}\` label and use "Re-run all jobs": every screen is then drawn afresh. Remove the label afterward.`,
    '2. The stored set stays bad for other pull requests until the nightly, or a full manual run on main, saves a new one.', '', list(v.bad));
  } else if (v.uncompared) {
    out.push('', 'The comparison never ran, so the reused pictures weren\'t judged.');
  } else if (v.judged) {
    out.push('', 'What was judged still matches.');
  } else if (v.checked) {
    out.push('', 'None of them could be judged, so this run says nothing about the stored set.');
  }
  if (v.unjudged.length) out.push('', 'Not judged:', '', list(v.unjudged));
  if (v.borderline.length) out.push('', 'Borderline, past a gate but not clearly:', '', list(v.borderline));
  return out.join('\n') + '\n';
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = join(resolve(process.argv[2] ?? 'build/vitro-parity-device'), CHECK_DIR);
  if (!existsSync(join(dir, 'driver.json'))) {
    console.log('No pictures were reused on this run.');
  } else {
    const read = (f) => (existsSync(join(dir, f)) ? JSON.parse(readFileSync(join(dir, f), 'utf8')) : null);
    const driver = read('driver.json');
    const v = verdict(driver, read(VERDICTS)?.results ?? null);
    const text = describe(driver, v);
    console.log(text);
    if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, text + '\n');
    if (v.bad.length && !driver.prove) {
      console.log(`::error title=Reused pictures are out of date::Not a Vitro difference: Home Assistant's page no longer draws what the stored pictures show, on ${v.bad.length} checked card(s). Add the ${FRESH_LABEL} label, use "Re-run all jobs" to draw every screen afresh, and remove the label afterward.`);
    }
    process.exitCode = v.ok || driver.prove ? 0 : 1;
  }
}
