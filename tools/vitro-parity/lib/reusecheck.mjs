// The spot check on reused pictures: whether Home Assistant's page still draws what the web render cache holds.
//
// A device run that reads the cache (lib/webcache.mjs) draws a few of the screens it could have reused all the same,
// picked at random on every run: [CHECK_SHARE] of them, at least one a shard and Home Assistant release. The fresh
// picture goes into the parity comparison, and the reused one is held to it:
//   - texts and card places, here, in the driver ([dumpDiffers]). A wrong text or a moved card counts however small. A
//     screen that differs is drawn once more: when the two fresh draws differ too, the screen isn't steady, and the
//     cache isn't to blame.
//   - pictures, once, in DeviceParityReportTest with the gates every card is held to. Only a clear failure counts
//     (past a gate by its CLEAR_MARGIN); a borderline one is listed in the job's summary, so a slow drift shows.
// Cards still moving in either draw aren't judged. A bad set fails its shard, and says that it isn't a Vitro difference.
//
// CLI, after the comparison (pr.yml), for the job summary and the verdict:
//   node tools/vitro-parity/lib/reusecheck.mjs <the run's output folder>     (exit 1: the reused pictures are out of date)
//
// Touches: writes <out>/reuse-check/, prints Markdown, and appends it to $GITHUB_STEP_SUMMARY when set. No network.
import { randomInt } from 'node:crypto';
import { appendFileSync, copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const CHECK_SHARE = 0.02;
/** The label that turns reuse off (select-ci.sh reads it). */
export const FRESH_LABEL = 'device-fresh';
/** The check's folder in the run's output. No `report.json` or `run-*-of-*.json` in it: report_issues.py reads those. */
export const CHECK_DIR = 'reuse-check';
export const VERDICTS = 'verdicts.json';
/** How far a card may sit from its place, device px: what rounding to whole pixels alone can move it. */
const MAX_MOVE_PX = 1;

/** Which of [ids], screens with a picture to reuse, are drawn all the same: at random, [CHECK_SHARE], at least one. */
export function pickChecks(ids, { share = CHECK_SHARE, random = randomInt } = {}) {
  const left = [...ids];
  const picked = new Set();
  const want = Math.min(left.length, Math.max(1, Math.ceil(left.length * share)));
  while (picked.size < want) picked.add(left.splice(random(left.length), 1)[0]);
  return picked;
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
    }
    return Object.values(o).forEach(px);
  };
  px(d);
  for (const k of ['viewX', 'viewY', 'dpr']) delete d[k];
  for (const k of ['undrawnIslands', 'missedIslands', 'missedWhy']) delete w[k];
  return { ...w, engine: 'vitro' };
}

/** One run's spot check: which screens it draws all the same, and what they showed. */
export class ReuseCheck {
  constructor(out, { from = '', pick = pickChecks } = {}) {
    this.dir = join(out, CHECK_DIR);
    this.pick = pick;
    this.planned = new Set();
    this.releases = new Set();
    this.held = new Map();
    this.report = { from, reused: 0, checked: {}, unsteady: {}, bad: {} };
    rmSync(this.dir, { recursive: true, force: true });
  }

  /** Picks among [reusable] (ids of [release]'s screens with a picture to reuse), once a release. */
  plan(release, reusable) {
    if (this.releases.has(release) || !reusable.length) return;
    this.releases.add(release);
    for (const id of this.pick(reusable)) this.planned.add(id);
  }

  /** Whether screen [id] is drawn although [hit] (readWebCache's) could stand in for it. */
  takes(id, hit) {
    if (!this.planned.has(id)) return false;
    if (!this.held.has(id)) this.held.set(id, { hit, fresh: [] });
    return true;
  }

  /** A fresh web result of screen [id], its picture at [png]; kept only for a screen being checked. */
  drew(id, web, png) {
    const h = this.held.get(id);
    if (!h || web.ready !== true || !Array.isArray(web.dump?.slots)) return;
    h.fresh.push(structuredClone(web));
    const dir = join(this.dir, id);
    mkdirSync(dir, { recursive: true });
    copyFileSync(h.hit.pngPath, join(dir, 'web.png'));
    copyFileSync(png, join(dir, 'vitro.png'));
  }

  /** Whether the reused texts or places of screen [id] differ from its one fresh draw's, so it has to be drawn again. */
  wantsAnother(id) {
    const h = this.held.get(id);
    return !!h && h.fresh.length === 1 && steady(h.hit.json) && steady(h.fresh[0]) && dumpDiffers(h.hit.json.dump, h.fresh[0].dump).length > 0;
  }

  /** Screen [id] is done, its [manifest] (batch.json) as kept: what the check found, and the pair for the comparison. */
  settle(id, manifest) {
    const h = this.held.get(id);
    if (!h?.fresh.length) return;
    this.held.delete(id);
    const last = h.fresh.at(-1);
    const about = { cases: manifest.cases };
    this.report.checked[id] = about;
    if (steady(h.hit.json) && h.fresh.every(steady)) {
      const why = dumpDiffers(h.hit.json.dump, last.dump);
      const between = h.fresh.length > 1 ? dumpDiffers(h.fresh.at(-2).dump, last.dump) : [];
      if (why.length) (between.length ? this.report.unsteady : this.report.bad)[id] = { ...about, why };
    }
    const dir = join(this.dir, id);
    writeFileSync(join(dir, 'batch.json'), JSON.stringify({ ...manifest, load: undefined }));
    writeFileSync(join(dir, 'web.json'), JSON.stringify(h.hit.json));
    writeFileSync(join(dir, 'vitro.json'), JSON.stringify(asVitroSide(last)));
  }

  /** Writes what the comparison and the verdict read, for a run that reused [reused] screens. */
  finish(reused) {
    this.report.reused = reused;
    // A screen split or dropped after its web side drew was never settled: no manifest, so nothing to compare.
    if (existsSync(this.dir)) for (const id of readdirSync(this.dir)) if (!this.report.checked[id]) rmSync(join(this.dir, id), { recursive: true });
    mkdirSync(this.dir, { recursive: true });
    const screenMs = Object.fromEntries(Object.keys(this.report.checked).map((id) => [id, 1]));
    writeFileSync(join(this.dir, 'run-check.json'), JSON.stringify({ shard: '0/1', screens: Object.keys(screenMs).length, screenMs }));
    writeFileSync(join(this.dir, 'driver.json'), JSON.stringify(this.report, null, 1));
  }
}

/** The verdict on a run's reused pictures: [driver] is driver.json, [results] the comparison's rows (null: it never ran). */
export function verdict(driver, results) {
  const bad = Object.values(driver.bad).map((x) => `${x.cases.join(', ')}: ${x.why.slice(0, 3).join('; ')}`);
  const borderline = [];
  for (const r of results ?? []) {
    // Moving in one of the draws, or nothing on either side: not judged.
    if (r.status === 'unsettled') continue;
    const line = `${r.width}/${r.case}: ${(r.reasons ?? []).slice(0, 3).join('; ')}`;
    if (r.clearChecks?.length || r.status === 'error') bad.push(line);
    else if (r.checks?.length) borderline.push(line);
  }
  const checked = Object.keys(driver.checked).length;
  return { ok: !bad.length && !(checked && !results), bad, borderline, checked, uncompared: checked > 0 && !results };
}

/** The verdict in the job summary's words. */
export function describe(driver, v) {
  const list = (items) => items.slice(0, 20).map((x) => `- ${x.replace(/[\r\n]+/g, ' ')}`).join('\n') + (items.length > 20 ? `\n- … and ${items.length - 20} more` : '');
  const from = driver.from ? ` from run ${driver.from}` : '';
  const out = [`**Reused pictures of Home Assistant's page:** ${driver.reused} screen(s)${from}, ${v.checked} more drawn again to check them.`];
  if (v.bad.length) {
    out.push('', '**The reused pictures are out of date.** This is about the stored pictures of Home Assistant\'s page, not a Vitro difference: '
      + `Home Assistant's page now draws these another way. Add the \`${FRESH_LABEL}\` label and use "Re-run all jobs": every screen is then drawn afresh. Until then, this shard's own differences may come from the old pictures too.`, '', list(v.bad));
  } else if (v.uncompared) {
    out.push('', 'The comparison never ran, so the reused pictures weren\'t judged.');
  } else if (v.checked) {
    out.push('', 'They still match.');
  }
  const unsteady = Object.values(driver.unsteady).map((x) => `${x.cases.join(', ')}: ${x.why[0]}`);
  if (unsteady.length) out.push('', 'Not judged, two fresh draws differ from each other:', '', list(unsteady));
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
    if (v.bad.length) {
      console.log(`::error title=Reused pictures are out of date::Not a Vitro difference: Home Assistant's page no longer draws what the stored pictures show, on ${v.bad.length} checked card(s). Add the ${FRESH_LABEL} label and use "Re-run all jobs" to draw every screen afresh.`);
    }
    process.exitCode = v.ok ? 0 : 1;
  }
}
