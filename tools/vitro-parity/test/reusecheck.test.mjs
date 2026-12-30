// The spot check on reused pictures (lib/reusecheck.mjs): what it picks, what counts as out of date, and what it says.
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { deflateSync } from 'node:zlib';
import { decodePng, pixelsDiffer } from '../lib/pngpixels.mjs';
import { asVitroSide, CHECK_DIR, describe, dumpDiffers, FRESH_LABEL, pickChecks, ReuseCheck, verdict } from '../lib/reusecheck.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const read = (f) => readFileSync(join(ROOT, f), 'utf8');
const dump = (o = {}) => ({ dpr: 1.5, slots: [{ x: 10, y: 20, w: 300, h: 56, type: 'tile' }], texts: [{ visible: 'Lamp' }, { visible: 'On' }], ...o });
const web = (o = {}, d = {}) => ({ engine: 'web', ready: true, stable: true, moving: [], screen: { w: 1620, h: 8100, density: 1.5 }, dump: dump(d), ...o });
const moved = (px) => ({ slots: [{ x: 10, y: 20 + px / 1.5, w: 300, h: 56, type: 'tile' }] });

/** A 3 x 2 RGBA PNG whose rows use [filters]; every pixel's red is [red]. No checksums: the reader doesn't use them. */
function png(red = 10, filters = [0, 0]) {
  const rows = [0, 1].map((y) => Array.from({ length: 12 }, (_, i) => (i % 4 === 0 ? red + y : i % 4 === 3 ? 255 : i + y)));
  const at = (y, i) => (y < 0 || i < 0 ? 0 : rows[y][i]);
  const raw = rows.flatMap((row, y) => [filters[y], ...row.map((v, i) => {
    const [l, u, c] = [at(y, i - 4), at(y - 1, i), i < 4 ? 0 : at(y - 1, i - 4)];
    const p = l + u - c;
    const near = [l, u, c].reduce((best, x) => (Math.abs(p - x) < Math.abs(p - best) ? x : best), l);
    return (v - [0, l, u, (l + u) >> 1, near][filters[y]]) & 255;
  })]);
  const chunk = (type, data) => Buffer.concat([Buffer.from(Uint32Array.of(data.length).buffer).swap32(), Buffer.from(type), data, Buffer.alloc(4)]);
  const head = Buffer.alloc(13);
  head.writeUInt32BE(3, 0); head.writeUInt32BE(2, 4); head[8] = 8; head[9] = 6;
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', head), chunk('IDAT', deflateSync(Buffer.from(raw))), chunk('IEND', Buffer.alloc(0))]);
}

/** Checks one screen: its reused result and picture against [fresh] draws in turn, a second only when it's asked for or forced. */
function checked(reused, fresh, { pictures = [], force = false } = {}) {
  const out = mkdtempSync(join(tmpdir(), 'reuse-'));
  const [old, now] = [join(out, 'old.png'), join(out, 'now.png')];
  writeFileSync(old, png());
  const c = new ReuseCheck(out, { from: '123', seed: 's', log: () => {} });
  c.plan('2026.12.2', ['b001']);
  assert.equal(c.takes('b001', { pngPath: old, json: reused }, ['tile']), true);
  const draw = (i) => { writeFileSync(now, pictures[i] ?? png()); c.drew('b001', fresh[i], now); };
  draw(0);
  const again = c.wantsAnother('b001');
  if ((again || force) && fresh.length > 1) draw(1);
  c.settle('b001', { id: 'b001', cases: ['tile'] });
  c.finish(7);
  const dir = join(out, CHECK_DIR);
  return { again, driver: JSON.parse(readFileSync(join(dir, 'driver.json'), 'utf8')), files: readdirSync(dir, { recursive: true }).map(String), run: JSON.parse(readFileSync(join(dir, 'run-check.json'), 'utf8')) };
}

test('at least one screen is drawn again, and at least 2% of them', () => {
  const ids = (n) => Array.from({ length: n }, (_, i) => `b${i}`);
  assert.deepEqual([1, 35, 50, 101].map((n) => pickChecks(ids(n), 's').size), [1, 1, 1, 3]);
});

test('a rerun of the job checks the same screens, another run, shard or release others', () => {
  const ids = Array.from({ length: 40 }, (_, i) => `b${i}`);
  assert.deepEqual(pickChecks(ids, 'run 1 0/16'), pickChecks([...ids].reverse(), 'run 1 0/16'));
  assert.ok(new Set(Array.from({ length: 200 }, (_, i) => [...pickChecks(ids, `run ${i}`)][0])).size > 30, 'every screen gets its turn');
  const lines = [];
  const picks = (seed, release) => { const c = new ReuseCheck(mkdtempSync(join(tmpdir(), 'reuse-')), { seed, log: (l) => lines.push(l) }); c.plan(release, ids); return [...c.planned].join(); };
  assert.equal(picks('1 0/16', 'a'), picks('1 0/16', 'a'));
  assert.ok(new Set([picks('1 0/16', 'a'), picks('1 1/16', 'a'), picks('1 0/16', 'b'), picks('2 0/16', 'a')]).size > 1);
  assert.match(lines[0], /b\d+ of HA a's 40 reusable screen\(s\) are drawn again/);
  assert.match(read('tools/vitro-parity/device.mjs'), /seed: `\$\{process\.env\.GITHUB_RUN_ID\} \$\{args\.shard\}`/);
});

test('a release picks its own screens, once', () => {
  const c = new ReuseCheck(mkdtempSync(join(tmpdir(), 'reuse-')), { log: () => {} });
  c.plan('2026.12.2', ['a']);
  c.plan('2026.12.2', ['b']);
  c.plan('2026.11.3', ['c']);
  assert.deepEqual([...c.planned], ['a', 'c']);
  assert.equal(c.takes('b', {}, []), false);
});

test('a wrong text or a moved card counts however small, a rounded pixel does not', () => {
  assert.deepEqual(dumpDiffers(dump(), dump()), []);
  assert.deepEqual(dumpDiffers(dump(), dump(moved(1))), []);
  assert.match(dumpDiffers(dump(), dump(moved(1.5)))[0], /card 1 \(tile\) is 1\.5 device px off/);
  assert.match(dumpDiffers(dump(), dump({ texts: [{ visible: 'Lamp' }, { visible: 'Off' }] }))[0], /“On” against “Off”/);
  assert.match(dumpDiffers(dump(), dump({ texts: [{ visible: 'Lamp' }] }))[0], /2 texts against 1/);
  assert.match(dumpDiffers(dump(), dump({ slots: [] }))[0], /1 cards against 0/);
  const chart = (text, waiting) => ({ charts: [{ texts: [{ text }], waiting }] });
  assert.match(dumpDiffers(dump(chart('0')), dump(chart('10')))[0], /chart 1/);
  assert.deepEqual(dumpDiffers(dump(chart('0')), dump(chart('10', true))), []);
});

test('pictures are read whatever filter their rows use, and only a visible difference counts', () => {
  const plain = decodePng(png());
  assert.deepEqual([plain.width, plain.height, plain.px[0], plain.px[12]], [3, 2, 10, 11]);
  for (const f of [[0, 1], [1, 2], [2, 3], [3, 4], [4, 4]]) assert.deepEqual(decodePng(png(10, f)).px, plain.px, `filters ${f}`);
  assert.equal(pixelsDiffer(png(10), png(18, [1, 4])), false);
  assert.equal(pixelsDiffer(png(10), png(19)), true);
  assert.equal(pixelsDiffer(png(), Buffer.from('not a picture')), true);
});

test('the same draw passes without a second one, and leaves one pair for the comparison', () => {
  const { again, driver, files, run } = checked(web(), [web()]);
  assert.equal(again, false);
  assert.deepEqual([driver.reused, driver.from, driver.bad, driver.unjudged, driver.checked], [7, '123', {}, {}, { b001: ['tile'] }]);
  assert.deepEqual(run.screenMs, { b001: 1 });
  // report_issues.py reads every report.json and run-*-of-*.json under an artifact.
  for (const f of files) assert.doesNotMatch(f, /report\.json$|run-.*-of-.*\.json$/);
});

test('a difference is drawn once more, for its picture alone too', () => {
  const picture = checked(web(), [web(), web()], { pictures: [png(200), png(200)] });
  assert.equal(picture.again, true);
  assert.deepEqual(Object.keys(picture.run.screenMs), ['b001', 'b001~first', 'b001~fresh']);
  const old = checked(web(), [web({}, moved(6)), web({}, moved(6))]);
  assert.deepEqual([old.again, Object.keys(old.driver.bad)], [true, ['b001']]);
});

test('only two fresh draws that agree make a set out of date', () => {
  const none = (r, why) => { assert.deepEqual(r.driver.bad, {}); assert.match(r.driver.unjudged.b001 ?? '', why); };
  none(checked(web(), [web({}, moved(6)), web({}, moved(12))]), /two fresh draws differ/);
  none(checked(web(), [web({}, moved(6)), web({ ready: false }, moved(6))]), /no second draw confirmed it/);
  none(checked(web(), [web({}, moved(6))]), /no second draw confirmed it/);
  none(checked(web(), [web({ ready: false })]), /never got ready/);
  none(checked(web(), [web({}, moved(6)), web({ stable: false }, moved(6))]), /still moving/);
  const glitch = checked(web(), [web({}, moved(6)), web()]);
  assert.deepEqual([glitch.driver.bad, glitch.driver.unjudged], [{}, {}]);
});

test('a screen still moving in either draw is not held to its texts or places', () => {
  for (const [a, b] of [[web({ stable: false }), web({}, moved(6))], [web(), web({ moving: [0] }, moved(6))]]) {
    const { again, driver } = checked(a, [b]);
    assert.deepEqual([again, driver.bad, driver.unjudged], [false, {}, { b001: 'it was still moving' }]);
  }
});

test('a picked screen that never came to a result is said to be unjudged', () => {
  const out = mkdtempSync(join(tmpdir(), 'reuse-'));
  const c = new ReuseCheck(out, { log: () => {} });
  c.plan('r', ['b001']);
  c.takes('b001', { pngPath: '', json: web() }, ['tile']);
  c.finish(0);
  const driver = JSON.parse(readFileSync(join(out, CHECK_DIR, 'driver.json'), 'utf8'));
  assert.match(driver.unjudged.b001, /split or failed/);
  const text = describe(driver, verdict(driver, []));
  assert.match(text, /1 more drawn again to check them, 0 of them judged/);
  assert.match(text, /says nothing about the stored set/);
  assert.doesNotMatch(text, /matches/);
});

test('a web result in Vitro\'s shape has whole screen pixels', () => {
  const v = asVitroSide(web({}, { viewX: 2, viewY: 3 }));
  assert.deepEqual([v.engine, v.dump.slots[0]], ['vitro', { x: 17, y: 33, w: 450, h: 84, type: 'tile' }]);
  assert.equal('dpr' in v.dump, false);
  // A chart's labels have a middle and no height. Vitro's are fractions of a px on the screen.
  const label = { text: '26', x: 40.3, w: 11, cy: 52.5, align: 'right', font: '12px Roboto' };
  const c = asVitroSide(web({}, { viewX: 2, viewY: 3, charts: [{ section: 0, x: 30, y: 40, w: 100, h: 60, texts: [label] }] })).dump.charts[0];
  assert.deepEqual([c.x, c.y], [47, 63]);
  assert.deepEqual(c.texts, [{ ...label, x: 40.3 * 1.5 + 2, w: 16.5, cy: 81.75 }]);
});

const driver = { from: '123', reused: 30, checked: { b001: ['a'] }, unjudged: {}, bad: {} };
const row = (o) => ({ width: 'w498', case: 'a', batch: 'b001', status: 'match', checks: [], clearChecks: [], reasons: [], ...o });
const clear = (o) => row({ status: 'regression', checks: ['ink'], clearChecks: ['ink'], reasons: ['ink 40%'], ...o });

test('a clear picture failure counts only when a second fresh draw shows it too', () => {
  const both = verdict(driver, [clear(), clear({ batch: 'b001~first' }), row({ batch: 'b001~fresh' })]);
  assert.deepEqual([both.ok, both.bad, both.judged], [false, ['w498/a: ink 40%'], 1]);
  const text = describe(driver, both);
  for (const say of ['out of date', 'not a Vitro difference', FRESH_LABEL, 'Re-run all jobs', 'Remove the label afterward', 'other pull requests until the nightly', 'w498/a: ink 40%', 'run 123', '30 screen(s)']) assert.ok(text.includes(say), say);
  for (const rows of [
    [clear()], // no second draw
    [clear(), row({ batch: 'b001~first' }), clear({ batch: 'b001~fresh' })], // the last draw alone
    [clear(), clear({ batch: 'b001~first' }), clear({ batch: 'b001~fresh' })], // never the same twice
    [clear(), clear({ batch: 'b001~first' }), row({ batch: 'b001~fresh', status: 'unsettled' })],
  ]) {
    const v = verdict(driver, rows);
    assert.deepEqual([v.ok, v.bad], [true, []]);
    assert.match(v.unjudged[0], /not confirmed by a second fresh draw/);
  }
  assert.equal(verdict(driver, [row(), clear({ batch: 'b001~first' }), clear({ batch: 'b001~fresh' })]).ok, true, 'the first draw alone was off');
});

test('a borderline picture is listed, a failed draw is not the set\'s fault', () => {
  const near = verdict(driver, [row({ status: 'regression', checks: ['weight'], reasons: ['weight +10.3%'] })]);
  assert.deepEqual([near.ok, near.judged], [true, 1]);
  assert.match(describe(driver, near), /still matches[^]*Borderline[^]*w498\/a: weight \+10\.3%/);
  const failed = verdict(driver, [row({ status: 'error', reasons: ['the web capture stayed blank'] })]);
  assert.deepEqual([failed.ok, failed.judged], [true, 0]);
  assert.match(describe(driver, failed), /stayed blank \(this draw failed, which says nothing about the stored picture\)/);
  // Why a card wasn't judged is the report's to say: a neighbour's spill read as "still moving" for weeks.
  const spilled = "another card's content covers 52% of its crop, past the 50% a card is judged with";
  for (const why of ['it moved in Vitro', spilled]) {
    const v = verdict(driver, [row({ status: 'unsettled', checks: ['ink'], clearChecks: ['ink'], unsettled: why })]);
    assert.deepEqual([v.ok, v.judged, v.unjudged], [true, 0, [`w498/a: ${why}`]]);
  }
});

test('checked screens nobody compared are not a pass', () => {
  assert.equal(verdict(driver, null).ok, false);
  assert.equal(verdict({ ...driver, checked: {} }, null).ok, true);
});

test('the driver keys a screen by the emulator\'s own build', () => {
  const js = read('tools/vitro-parity/device.mjs');
  assert.match(js, /emulatorImage = [^\n]*getprop ro\.build\.fingerprint/);
  assert.match(js, /webScreenKey\(\{[^}]*\bemulatorImage\b[^}]*\}\)/);
});

test('the workflow asks for the verdict after the comparison, and the selection reads the label it names', () => {
  const yml = read('.github/workflows/pr.yml');
  const step = yml.indexOf('- name: Reused pictures\n');
  assert.ok(step > yml.indexOf("--tests '*DeviceParityReportTest*'") && step > 0);
  assert.match(yml.slice(step, step + 400), /!cancelled\(\)[^\n]*driver\.json[^\n]*\n\s+run: node tools\/vitro-parity\/lib\/reusecheck\.mjs build\/vitro-parity-device\n/);
  assert.ok(read('tools/vitro-parity/select-ci.sh').includes(`*,${FRESH_LABEL},*)`));
});
