import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { deflateSync } from 'node:zlib';
import { compareSets, decide, endsSet, findSet, looksDifferent, MAX_AGE_H, mergeRule, partOf, SAMPLE, SAMPLED, sampleOf, withSample } from '../lib/keptset.mjs';
import { ReuseCheck, describe } from '../lib/reusecheck.mjs';
import { GLOBAL_INPUTS } from '../lib/webcache.mjs';

const ROOT = fileURLToPath(new URL('../../../', import.meta.url));
const [NEW, OLD, OLDER] = ['a', 'b', 'c'].map((c) => c.repeat(32));
const now = Date.parse('2026-12-24T12:00:00Z');
const ago = (h) => new Date(now - h * 3_600_000).toISOString();
const DEVICE = 'tools/vitro-parity/device.mjs';

/** findSet with [stored] sets ({key: hours since they were drawn}) and [notes] ({key: the key its set was drawn with}). */
function find(stored, notes = {}, rest = {}) {
  const id = (k) => parseInt(k[0], 16);
  return findSet({
    key: NEW, baseKey: OLD, changed: [DEVICE], now,
    set: (k) => (k in stored ? { id: id(k), digest: 'd', run: 7, drawn: ago(stored[k]) } : null),
    notes: (k) => (k in notes ? [{ key: k, from: notes[k], set: id(notes[k]) }] : []),
    ...rest,
  });
}

test("a run reads its own key's set, else one a note says fits, else proves the base's", () => {
  assert.deepEqual(find({ [NEW]: 1, [OLD]: 1 }), { state: 'own', from: NEW, id: 10, digest: 'd', run: 7, drawn: ago(1) });
  assert.deepEqual([find({ [OLD]: 5 }, { [NEW]: OLD })].map((f) => [f.state, f.from]), [['kept', OLD]]);
  assert.deepEqual([find({ [OLD]: 5 })].map((f) => [f.state, f.from]), [['prove', OLD]]);
  // A set kept over several changes stays the one it was drawn with.
  assert.deepEqual([find({ [OLDER]: 5 }, { [OLD]: OLDER })].map((f) => [f.state, f.from]), [['prove', OLDER]]);
  assert.equal(find({ [OLD]: 5 }, {}, { baseKey: null, changed: [] }).state, 'none', 'nothing to prove for main or an unchanged key');
});

test(`no set older than ${MAX_AGE_H} hours is used, whatever a note says`, () => {
  const old = MAX_AGE_H + 0.1;
  assert.equal(find({ [NEW]: old }).state, 'none');
  assert.equal(find({ [OLD]: old }, { [NEW]: OLD }).state, 'none');
  assert.equal(find({ [OLD]: old }).state, 'none');
  assert.equal(find({}, { [NEW]: OLD }).state, 'none', "a note whose set isn't there any more");
  assert.equal(find({ [OLD]: 1 }, {}, { baseKey: null, notes: () => [{ key: NEW, from: OLD, set: 99 }] }).state, 'none', 'a note about another set of that key');
  assert.equal(find({ [OLD]: MAX_AGE_H - 0.1 }).state, 'prove');
});

test('a change to what the pictures are drawn from ends the set without a sample', () => {
  const fake = 'tools/vitro-parity/fakehome.py';
  assert.deepEqual(endsSet([DEVICE, fake, 'engines/engine-vitro/src/deviceParity/java/a.kt', 'tools/vitro-parity/sdk-pins.txt']), [fake, 'tools/vitro-parity/sdk-pins.txt']);
  const f = find({ [OLD]: 1 }, {}, { changed: [DEVICE, fake] });
  assert.equal(f.state, 'none');
  assert.ok(f.why.includes(fake));
  assert.deepEqual(SAMPLED.filter((x) => !GLOBAL_INPUTS.includes(x)), [], 'all of them are part of the key');
});

test('a pull request that changes the key hears when it may merge', () => {
  const anyTime = /at any time/, window = /only from about 08:00 UTC until the nightly starts/;
  assert.equal(mergeRule([], 'own'), '');
  assert.match(mergeRule([DEVICE], 'prove'), /only by the parity run's own code \(device\.mjs\)\. It can merge at any time once its draw has proved/);
  for (const state of ['kept', 'own']) assert.match(mergeRule([DEVICE], state), anyTime);
  // Nothing to prove, or what the pictures are drawn from: the window, whatever else it changes.
  assert.match(mergeRule([DEVICE], 'none'), window);
  assert.match(mergeRule([DEVICE], 'unread'), window);
  assert.doesNotMatch(mergeRule([DEVICE], 'unread'), /no stored pictures/, 'not known is not none');
  for (const state of ['prove', 'none']) {
    const says = mergeRule([DEVICE, 'tools/vitro-parity/oracle-patches/1.json'], state);
    assert.match(says, window);
    assert.match(says, /drawn from \(1\.json\)/);
    assert.doesNotMatch(says, anyTime);
  }
  for (const state of ['prove', 'kept', 'none', 'unread']) assert.doesNotMatch(mergeRule([DEVICE], state), /[\r\n]/, 'one line: it is a job output');
});

test('the sample is the same all day, another the next, and every screen gets its turn', () => {
  const screens = Array.from({ length: 95 }, (_, i) => ({ cases: [`c${i}`], onlyWidth: { css: 150 } }));
  const ids = (day) => sampleOf(screens, day).map((b) => b.cases[0]);
  assert.equal(ids(7).length, SAMPLE);
  assert.deepEqual(ids(7), sampleOf([...screens].reverse(), 7).map((b) => b.cases[0]));
  assert.deepEqual(ids(7).filter((c) => ids(8).includes(c)), []);
  assert.equal(new Set([0, 1, 2].flatMap(ids)).size, 95);
});

test("the sample joins the change's own cases, and a full draw stays full", () => {
  const sample = [{ cases: ['a', 'b'] }, { cases: ['c'] }];
  assert.deepEqual(withSample({ mode: 'selected', cases: ['x', 'b'] }, sample), { mode: 'selected', cases: ['x', 'b', 'a', 'c'] });
  assert.deepEqual(withSample({ mode: 'skip', cases: [] }, sample), { mode: 'selected', cases: ['a', 'b', 'c'] });
  assert.deepEqual(withSample({ mode: 'full', cases: [] }, sample), { mode: 'full', cases: [] });
});

test('the set is kept only when every shard compared and nothing speaks against it', () => {
  const part = (over = {}) => ({ checked: ['a', 'b'], screens: 20, judged: 20, bad: [], uncompared: false, ...over });
  const ok = (parts, shards = 2, sample = ['a', 'b']) => decide(parts, shards, sample);
  assert.equal(ok([part(), part()]).ok, true);
  assert.equal(ok([part(), part({ judged: 17 })]).ok, true, 'a few unjudged screens say nothing');
  for (const [why, d] of Object.entries({
    'a shard is missing': ok([part()]),
    'a card differs': ok([part(), part({ bad: ['w150/a: texts'] })]),
    'a shard never compared': ok([part(), part({ uncompared: true })]),
    'too few were judged': ok([part({ screens: 10, judged: 10 }), part({ screens: 10, judged: 10 })]),
    'too many stayed open': ok([part(), part({ judged: 15 })]),
    'most of the sample had no stored picture': ok([part(), part()], 2, ['a', 'q', 'r']),
  })) assert.equal(d.ok, false, why);
  assert.equal(decide([partOf(null, null), partOf(null, null)], 2, []).ok, false, 'no shard had a stored picture');
});

test('a run that proves a set checks every stored screen, and a difference is no failure of its own', () => {
  const check = new ReuseCheck(join(ROOT, 'build', 'keptset-test'), { prove: true, key: OLD, seed: 's', log: () => {} });
  check.plan('2026.12', Array.from({ length: 50 }, (_, i) => `b${i}`));
  assert.equal(check.planned.size, 50);
  const v = { ok: false, bad: ['w150/a: texts'], borderline: [], unjudged: [], checked: 1, judged: 1, uncompared: false };
  const text = describe({ reused: 0, from: '1', key: OLD, prove: true }, v);
  assert.ok(text.includes(`drawn with key \`${OLD}\``) && text.includes('Nothing to do') && !text.includes('device-fresh'));
  assert.ok(describe({ reused: 0, from: '1', key: OLD }, v).includes('device-fresh'));
});

test('a full run counts what the set before it would have shown another way', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'sets-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const put = (set, name, screenId, text, png) => {
    mkdirSync(join(dir, set), { recursive: true });
    writeFileSync(join(dir, set, `${name}.json`), JSON.stringify({ screenId, cases: [`case-${screenId}`], dump: { dpr: 1.5, slots: [{ x: 0, y: 0, w: 10, h: 10 }], texts: [{ text }] } }));
    writeFileSync(join(dir, set, `${name}.png`), png);
  };
  // The files' own names differ with the key: only the screen's id says which belong together.
  for (const [id, a, b, p, q] of [['same', 'x', 'x', 'p', 'p'], ['words', 'x', 'y', 'p', 'p'], ['drawn', 'x', 'x', 'p', 'q']]) { put('a', `1${id}`, id, a, p); put('b', `2${id}`, id, b, q); }
  put('a', '1gone', 'gone', 'x', 'p');
  put('b', '2old', undefined, 'x', 'p');
  const c = compareSets(join(dir, 'a'), join(dir, 'b'));
  assert.deepEqual({ ...c, words: c.words.length }, { before: 4, after: 3, compared: 3, words: 1, pixels: ['case-drawn'], late: 0 });
  assert.match(c.words[0], /^case-words: cards: “x” against “y”$/);
  const shares = [0, 1].map((part) => compareSets(join(dir, 'a'), join(dir, 'b'), { part, of: 2 }));
  assert.equal(shares[0].compared + shares[1].compared, 3, 'every screen in one share');
  let clock = 0;
  assert.deepEqual([compareSets(join(dir, 'a'), join(dir, 'b'), { budgetMs: 15, now: () => (clock += 10) })].map((x) => [x.compared, x.late]), [[1, 2]], 'it stops in time');
});

test('a few pixels some shades apart are no difference, a patch of them is', () => {
  const png = (paint) => {
    const [w, h] = [40, 40];
    const raw = Buffer.alloc((w * 3 + 1) * h);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) raw.fill(paint(x, y), y * (w * 3 + 1) + 1 + x * 3, y * (w * 3 + 1) + 4 + x * 3);
    const chunk = (type, data) => { const c = Buffer.alloc(12 + data.length); c.writeUInt32BE(data.length); c.write(type, 4, 'latin1'); data.copy(c, 8); return c; };
    const head = Buffer.alloc(13);
    head.writeUInt32BE(w); head.writeUInt32BE(h, 4); head[8] = 8; head[9] = 2;
    return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', head), chunk('IDAT', deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
  };
  const plain = png(() => 100);
  assert.equal(looksDifferent(plain, png(() => 110)), false, 'a few shades everywhere');
  assert.equal(looksDifferent(plain, png((x, y) => (y === 0 ? 200 : 100))), false, 'one row');
  assert.equal(looksDifferent(plain, png((x, y) => (y < 5 ? 200 : 100))), true, 'a patch');
  assert.equal(looksDifferent(plain, Buffer.from('cut')), true);
});

test('the workflow hands the set from the selection to the draw, and the note to later runs', () => {
  const read = (f) => readFileSync(join(ROOT, f), 'utf8');
  const yml = read('.github/workflows/pr.yml');
  for (const s of ['keptset.mjs find >> "$GITHUB_OUTPUT"', 'WEB_CACHE_PROVE: ${{ needs.vitro-parity-select.outputs.web_prove }}', 'name: kept-pictures-${{ needs.vitro-parity-select.outputs.web_cache_own }}', 'keptset.mjs compare "$RUNNER_TEMP/set-before" "$RUNNER_TEMP/web-cache"']) assert.ok(yml.includes(s), s);
  const draw = read('tools/vitro-parity/draw-ci.sh');
  for (const s of ['--web-cache-key "$WEB_CACHE_KEY"', '--web-cache-prove true']) assert.ok(draw.includes(s), s);
});
