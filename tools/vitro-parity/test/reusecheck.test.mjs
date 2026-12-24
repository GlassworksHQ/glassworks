// The spot check on reused pictures (lib/reusecheck.mjs): what it picks, what counts as out of date, and what it says.
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve, dirname } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { asVitroSide, CHECK_DIR, describe, dumpDiffers, FRESH_LABEL, pickChecks, ReuseCheck, verdict } from '../lib/reusecheck.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const dump = (o = {}) => ({ dpr: 1.5, slots: [{ x: 10, y: 20, w: 300, h: 56, type: 'tile' }], texts: [{ visible: 'Lamp' }, { visible: 'On' }], ...o });
const web = (o = {}, d = {}) => ({ engine: 'web', ready: true, stable: true, moving: [], screen: { w: 1620, h: 8100, density: 1.5 }, dump: dump(d), ...o });
const moved = (px) => ({ slots: [{ x: 10, y: 20 + px / 1.5, w: 300, h: 56, type: 'tile' }] });

/** Runs a check of one screen, its reused result against [fresh] ones in turn; returns the check and whether a second draw was asked for. */
function checked(reused, ...fresh) {
  const out = mkdtempSync(join(tmpdir(), 'reuse-'));
  const png = join(out, 'some.png');
  writeFileSync(png, 'png');
  const c = new ReuseCheck(out, { from: '123' });
  c.plan('2026.12.2', ['b001']);
  assert.equal(c.takes('b001', { pngPath: png, json: reused }), true);
  c.drew('b001', fresh[0], png);
  const again = c.wantsAnother('b001');
  for (const f of fresh.slice(1)) c.drew('b001', f, png);
  c.settle('b001', { id: 'b001', cases: ['tile'] });
  c.finish(7);
  const driver = JSON.parse(readFileSync(join(out, CHECK_DIR, 'driver.json'), 'utf8'));
  return { out, again, driver };
}

test('at least one screen is drawn again, and at least 2% of them, at random', () => {
  const ids = (n) => Array.from({ length: n }, (_, i) => `b${i}`);
  assert.equal(pickChecks([]).size, 0);
  assert.equal(pickChecks(ids(1)).size, 1);
  assert.equal(pickChecks(ids(35)).size, 1);
  assert.equal(pickChecks(ids(101)).size, 3);
  assert.deepEqual([...pickChecks(ids(5), { random: (n) => n - 1 })], ['b4']);
  const seen = new Set();
  for (let i = 0; i < 200; i++) seen.add([...pickChecks(ids(4))][0]);
  assert.equal(seen.size, 4, 'every screen gets its turn');
});

test('a release picks its own screens, once', () => {
  const c = new ReuseCheck(mkdtempSync(join(tmpdir(), 'reuse-')), { pick: (ids) => new Set([ids[0]]) });
  c.plan('2026.12.2', ['a', 'b']);
  c.plan('2026.12.2', ['b']);
  c.plan('2026.11.3', ['c', 'd']);
  assert.deepEqual([...c.planned], ['a', 'c']);
  assert.equal(c.takes('b', {}), false);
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

test('the same draw passes without a second one, and leaves its pair for the comparison', () => {
  const { out, again, driver } = checked(web(), web());
  assert.equal(again, false);
  assert.deepEqual([driver.reused, driver.from, driver.bad, Object.keys(driver.checked)], [7, '123', {}, ['b001']]);
  assert.deepEqual(readdirSync(join(out, CHECK_DIR, 'b001')).sort(), ['batch.json', 'vitro.json', 'vitro.png', 'web.json', 'web.png']);
  // report_issues.py reads every report.json and run-*-of-*.json under an artifact.
  for (const f of readdirSync(join(out, CHECK_DIR), { recursive: true })) assert.doesNotMatch(String(f), /report\.json$|run-.*-of-.*\.json$/);
});

test('a difference is drawn once more: out of date when both fresh draws agree, unsteady when they do not', () => {
  const old = checked(web(), web({}, moved(6)), web({}, moved(6)));
  assert.equal(old.again, true);
  assert.deepEqual(Object.keys(old.driver.bad), ['b001']);
  const unsteady = checked(web(), web({}, moved(6)), web({}, moved(12)));
  assert.deepEqual([unsteady.driver.bad, Object.keys(unsteady.driver.unsteady)], [{}, ['b001']]);
  const passing = checked(web(), web({}, moved(6)), web());
  assert.deepEqual([passing.driver.bad, passing.driver.unsteady], [{}, {}]);
});

test('a screen still moving in either draw is not held to its texts or places', () => {
  for (const [a, b] of [[web({ stable: false }), web({}, moved(6))], [web(), web({ moving: [0] }, moved(6))]]) {
    const { again, driver } = checked(a, b);
    assert.deepEqual([again, driver.bad], [false, {}]);
  }
});

test('a screen split after its draw leaves nothing behind', () => {
  const out = mkdtempSync(join(tmpdir(), 'reuse-'));
  const png = join(out, 'some.png');
  writeFileSync(png, 'png');
  const c = new ReuseCheck(out);
  c.plan('r', ['b001']);
  c.takes('b001', { pngPath: png, json: web() });
  c.drew('b001', web(), png);
  c.finish(0);
  assert.equal(existsSync(join(out, CHECK_DIR, 'b001')), false);
  rmSync(out, { recursive: true });
});

test('a web result in Vitro\'s shape has whole screen pixels', () => {
  const v = asVitroSide(web({}, { viewX: 2, viewY: 3 }));
  assert.deepEqual([v.engine, v.dump.slots[0]], ['vitro', { x: 17, y: 33, w: 450, h: 84, type: 'tile' }]);
  assert.equal('dpr' in v.dump, false);
});

test('only a clear picture failure is out of date; a borderline one is listed', () => {
  const driver = { from: '123', reused: 30, checked: { b001: { cases: ['a'] } }, unsteady: {}, bad: {} };
  const row = (o) => ({ width: 'w498', case: 'a', status: 'match', checks: [], clearChecks: [], reasons: [], ...o });
  const ok = verdict(driver, [row(), row({ status: 'unsettled', checks: ['ink'], clearChecks: ['ink'] })]);
  assert.deepEqual([ok.ok, ok.bad, ok.borderline], [true, [], []]);
  const near = verdict(driver, [row({ status: 'regression', checks: ['weight'], reasons: ['weight +10.3%'] })]);
  assert.equal(near.ok, true);
  assert.match(describe(driver, near), /Borderline[^]*w498\/a: weight \+10\.3%/);
  const far = verdict(driver, [row({ status: 'regression', checks: ['ink'], clearChecks: ['ink'], reasons: ['ink 40%'] })]);
  assert.equal(far.ok, false);
  const text = describe(driver, far);
  for (const say of ['out of date', 'not a Vitro difference', FRESH_LABEL, 'Re-run all jobs', 'w498/a: ink 40%', 'run 123', '30 screen(s)']) assert.ok(text.includes(say), say);
  assert.equal(verdict(driver, null).ok, false, 'checked screens nobody compared are not a pass');
  assert.equal(verdict({ ...driver, checked: {} }, null).ok, true);
});

test('the label in the message is the one the selection reads', () => {
  assert.ok(readFileSync(join(ROOT, 'tools/vitro-parity/select-ci.sh'), 'utf8').includes(`*,${FRESH_LABEL},*)`));
});
