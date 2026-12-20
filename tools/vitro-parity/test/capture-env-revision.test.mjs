// The capture environment's revision (#1869, #1870's review): every reference records the revision of the capture
// environment it was taken in (`captureEnv`; none is revision 1, before the check), and refs/shared.json carries only HA inputs.
// Each case's reference stands alone (its own PNG and JSON, compared on its own),
// so a partial refresh goes ahead and says how many references are still older; it refuses only to leave one case
// with different revisions on different frames (--frames). Pure, apart from reading the committed corpus and
// capture.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  CAPTURE_ENV, DEFAULT_CAPTURE_ENV, buildCaseRef, buildSharedRef, captureEnvNote, captureGroups, frameMixRefusal, refCaptureEnv, sharedInputsDiffer,
  parseArgs, writesShared,
} from '../lib/args.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const REFS = join(HERE, '..', '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity', 'refs');
const PNG = Buffer.from('89504e470d0a1a0a', 'hex');

test('new references default to revision 5', () => {
  assert.equal(DEFAULT_CAPTURE_ENV, 5);
  assert.equal(CAPTURE_ENV, 5);
});

test('only references captured from the patched fake name the frontend fix', () => {
  const opts = { fake: true, png: PNG, fields: { case: 'c' } };
  assert.ok(!Object.hasOwn(buildCaseRef(opts), 'oraclePatch'));
  const ref = buildCaseRef({ ...opts, oraclePatch: '#123', oraclePatchSha256: 'a'.repeat(64) });
  assert.equal(ref.oraclePatch, '#123');
  assert.equal(ref.oraclePatchSha256, 'a'.repeat(64));
  assert.throws(() => buildCaseRef({ ...opts, oraclePatch: '#123' }), /digest/);
  assert.throws(() => buildCaseRef({ ...opts, fake: false, oraclePatch: '#123' }), /fake HA/);
});

test('the capture stamps its environment\'s revision only on case references', () => {
  const ref = buildCaseRef({ fake: true, png: PNG, fields: { case: 'c', frame: 's1', now: 1 } });
  assert.equal(ref.captureEnv, DEFAULT_CAPTURE_ENV);
  const shared = buildSharedRef({ fake: true, haVersion: 'x', haConfig: {}, themes: {} });
  assert.ok(!Object.hasOwn(shared, 'captureEnv'));
});

test('a reference or shared file without a revision is revision 1: taken before the check', () => {
  assert.equal(refCaptureEnv({}), 1);
  assert.equal(refCaptureEnv({ captureEnv: 2 }), 2);
  assert.equal(refCaptureEnv(null), 1);
});

test('a partial refresh says how many committed references are still an older revision, and goes ahead', () => {
  const note = captureEnvNote([1, 2, 3, 4, 5]);
  assert.match(note, /4 committed references are still capture environment revision 4/);
  assert.match(note, /--cases and --capture-env/);
  assert.match(captureEnvNote([4, 5]), /1 committed reference is still/);
  assert.equal(captureEnvNote([5, 5]), null);
  assert.equal(captureEnvNote([]), null);
});

test('--frames refuses to leave one case with different revisions on different frames', () => {
  const cases = [{ id: 'a' }, { id: 'b', frames: ['s1', 'tablet'] }, { id: 'c', frames: ['tablet'] }];
  const all = ['s1', 'tablet', 'mirror'];
  const revs = { 'a/s1': 1, 'a/tablet': 1, 'a/mirror': 2, 'b/s1': 5, 'b/tablet': 1, 'c/tablet': 1 };
  const revisionOf = (id, frame) => revs[`${id}/${frame}`] ?? null;
  const why = frameMixRefusal({ cases, selected: new Set(['tablet']), allFrames: all, revisionOf });
  // a would keep revision 1 on s1; b keeps 5 on s1, the capture's own; c is only on tablet: only a mixes.
  assert.match(why, /a on s1 \(revision 1\)/);
  assert.doesNotMatch(why, /\bb on/);
  assert.doesNotMatch(why, /\bc on/);
  assert.match(why, /without --frames/);
});

test('--frames goes ahead when the frames it leaves are current, have no reference, or the case is not on them', () => {
  const all = ['s1', 'tablet', 'mirror'];
  const cases = [{ id: 'a' }, { id: 'c', frames: ['tablet'] }];
  const revs = { 'a/s1': 5, 'a/tablet': 1, 'c/tablet': 1 };
  const revisionOf = (id, frame) => revs[`${id}/${frame}`] ?? null;
  assert.equal(frameMixRefusal({ cases, selected: new Set(['tablet']), allFrames: all, revisionOf }), null);
  // A case on none of the selected frames isn't captured: its older references stay as they are, unmixed.
  const b = [{ id: 'b', frames: ['s1', 'tablet'] }];
  assert.equal(frameMixRefusal({ cases: b, selected: new Set(['mirror']), allFrames: all, revisionOf: () => 1 }), null);
  // Every frame selected (no --frames): nothing is left behind.
  assert.equal(frameMixRefusal({ cases, selected: new Set(all), allFrames: all, revisionOf: () => 1 }), null);
});

test('a revision stamp alone is not a change to HA\'s shared inputs', () => {
  const shared = buildSharedRef({ fake: true, haVersion: 'x', haConfig: { a: 1 }, themes: {} });
  const old = { ...shared, captureEnv: 2 };
  assert.equal(sharedInputsDiffer(JSON.stringify(old, null, 1) + '\n', shared), false);
  assert.equal(sharedInputsDiffer(JSON.stringify(shared, null, 1) + '\n', shared), false);
  assert.equal(sharedInputsDiffer(JSON.stringify({ ...old, haVersion: 'y' }, null, 1) + '\n', shared), true);
  assert.equal(sharedInputsDiffer(JSON.stringify({ ...old, themes: { t: {} } }, null, 1) + '\n', shared), true);
});

test('capture.mjs notes older references, refuses mixed frames, and compares shared inputs without the stamp', () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.doesNotMatch(src, /captureEnvRefusal/);
  const launchAt = src.indexOf('await launchForCapture(captureEnv)');
  const noteAt = src.indexOf('captureEnvNote(');
  const mixAt = src.indexOf('frameMixRefusal({');
  assert.ok(noteAt > 0 && noteAt < launchAt, 'the note is printed before the capture');
  assert.ok(mixAt > 0 && mixAt < launchAt, 'the refusal comes before launching a browser');
  assert.match(src, /if \(mix\) fail\(/);
  assert.match(src, /if \(note\) log\(note\)/);
  assert.match(src, /writesShared\(\{ ownShared, partial, committedExists: existsSync\(sharedFile\) \}\)/);
  assert.match(src, /\.\.\.\(shareIt \? \[\[sharedFile, sharedText/);
  assert.match(src, /sharedInputsDiffer\(readFileSync\(sharedFile, 'utf8'\), JSON\.parse\(sharedText\)\)/);
});

test('a partial refresh leaves an existing refs/shared.json alone', () => {
  assert.equal(writesShared({ ownShared: true, partial: true, committedExists: true }), false);
  assert.equal(writesShared({ ownShared: true, partial: false, committedExists: true }), true);
  assert.equal(writesShared({ ownShared: true, partial: true, committedExists: false }), true);
  assert.equal(writesShared({ ownShared: false, partial: true, committedExists: true }), false);
  assert.equal(writesShared({ ownShared: false, partial: true, committedExists: false }), false);
});

/** Every committed reference JSON (refs/<frame>/<case>.json) and its revision. */
function committedRefs() {
  const out = [];
  for (const frame of readdirSync(REFS, { withFileTypes: true }).filter((d) => d.isDirectory())) {
    for (const f of readdirSync(join(REFS, frame.name)).filter((n) => n.endsWith('.json'))) {
      out.push([`${frame.name}/${f}`, refCaptureEnv(JSON.parse(readFileSync(join(REFS, frame.name, f), 'utf8')))]);
    }
  }
  return out;
}

test('the committed corpus is honest about its revisions: shared.json claims none a reference lacks', () => {
  const refs = committedRefs();
  for (const [name, rev] of refs) assert.ok(Number.isInteger(rev) && rev >= 1 && rev <= CAPTURE_ENV, `${name}: ${rev}`);
  const shared = refCaptureEnv(JSON.parse(readFileSync(join(REFS, 'shared.json'), 'utf8')));
  const oldest = Math.min(...refs.map(([, rev]) => rev));
  assert.ok(shared <= oldest, `shared.json says revision ${shared}, but a reference is revision ${oldest}`);
});

test('more-info-input-number-box\'s references are re-captured with the check (#1869)', () => {
  const current = new Set(committedRefs().filter(([, rev]) => rev >= 2).map(([name]) => name));
  for (const f of ['tablet', 's1', 'mirror']) assert.ok(current.has(`${f}/more-info-input-number-box.json`), f);
});

test('revision 3 is opt-in for named cases and stamps the selected environment', () => {
  const args = parseArgs(['capture', '--cases', 'new-case', '--capture-env', '3']);
  const captureEnv = Number(args['capture-env']);
  assert.equal(buildCaseRef({ fake: true, png: PNG, fields: {}, captureEnv }).captureEnv, 3);
  assert.ok(!Object.hasOwn(buildSharedRef({ fake: true, captureEnv }), 'captureEnv'));
  assert.throws(() => parseArgs(['capture', '--capture-env', '3']), /--cases/);
  for (const revision of ['1', '6', '3.0']) {
    assert.throws(() => parseArgs(['capture', '--cases', 'c', '--capture-env', revision]), /--capture-env/);
  }
  assert.throws(() => parseArgs(['capture', '--capture-env', '4']), /--cases/);
  const cases = [{ id: 'c' }];
  const selected = new Set(['s1']);
  const allFrames = ['s1', 'tablet'];
  assert.match(frameMixRefusal({ cases, selected, allFrames, current: captureEnv, revisionOf: () => 2 }), /c on tablet/);
  assert.equal(frameMixRefusal({ cases, selected, allFrames, current: captureEnv, revisionOf: () => 3 }), null);
});

test('a mixed refresh checks Hebrew before any older group can write references', () => {
  const cases = [{ id: 'old' }, { id: 'new' }, { id: 'another' }];
  const groups = captureGroups({ cases, allFrames: ['s1'], revisionOf: (id) => id === 'new' ? 5 : 4, args: {} });
  assert.deepEqual([...groups.keys()], [5, 4]);
  assert.deepEqual(groups.get(4).map((c) => c.id), ['old', 'another']);
});

test('a full refresh keeps each case in its own browser environment, even when shared inputs change', () => {
  const cases = [{ id: 'a' }, { id: 'b' }, { id: 'c' }, { id: 'd' }, { id: 'legacy' }];
  const allFrames = ['s1', 'tablet'];
  const revisionOf = (id, frame) => ({ a: 2, b: 3, c: frame === 's1' ? 3 : null, legacy: 1 })[id] ?? null;
  const shared = buildSharedRef({ fake: true, haVersion: 'new' });
  const recorded = captureGroups({ cases: [{ id: 'v4' }], allFrames, revisionOf: () => 4, args: {} });
  assert.deepEqual([...recorded.keys()], [4]);
  assert.ok(sharedInputsDiffer(JSON.stringify({ ...shared, haVersion: 'old' }), shared));
  const refresh = (argv) => {
    const args = parseArgs(['capture', ...argv]);
    const result = {};
    for (const [captureEnv, group] of captureGroups({ cases, allFrames, revisionOf, args })) {
      for (const { id } of group) {
        const ref = buildCaseRef({ fake: true, png: PNG, fields: { case: id }, captureEnv });
        result[id] = ref.captureEnv;
      }
    }
    return result;
  };
  const expected = { a: 2, b: 3, c: 3, d: 5, legacy: 2 };
  assert.deepEqual(refresh([]), expected);
  assert.deepEqual(refresh(['--cases', '*']), expected);
  assert.deepEqual(refresh(['--capture-env', '2']), { ...expected, d: 2 });
  assert.deepEqual(refresh(['--cases', '*', '--capture-env', '5']), { a: 5, b: 5, c: 5, d: 5, legacy: 5 });
  assert.deepEqual(refresh(['--cases', '*', '--capture-env', '4']), { a: 4, b: 4, c: 4, d: 4, legacy: 4 });
  assert.deepEqual(refresh(['--cases', '*', '--capture-env', '3']), { a: 3, b: 3, c: 3, d: 3, legacy: 3 });
  assert.deepEqual(refresh(['--cases', '*', '--capture-env', '2']), { a: 2, b: 2, c: 2, d: 2, legacy: 2 });
});

test('a new corpus can add default cases after an initial partial revision 3 capture', () => {
  let shared;
  const refs = [];
  for (const captureEnv of [3, 2]) {
    if (writesShared({ ownShared: true, partial: true, committedExists: Boolean(shared) })) {
      shared = buildSharedRef({ fake: true, haVersion: 'x', captureEnv });
    }
    refs.push(buildCaseRef({ fake: true, png: PNG, fields: {}, captureEnv }));
  }
  assert.deepEqual(refs.map(refCaptureEnv), [3, 2]);
  assert.ok(!Object.hasOwn(shared, 'captureEnv'));
  assert.equal(sharedInputsDiffer(JSON.stringify({ ...shared, captureEnv: 3 }), shared), false);
});

test('the environment flag only applies to a capture, never prepare or comparison', async () => {
  const { spawnSync } = await import('node:child_process');
  const { mkdtempSync, mkdirSync, copyFileSync, rmSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  // Isolate the script from Gradle even if it mistakenly continues to the comparison.
  const root = mkdtempSync(join(tmpdir(), 'capture-env-'));
  try {
    const script = join(root, 'tools', 'vitro-parity', 'run.sh');
    mkdirSync(dirname(script), { recursive: true });
    copyFileSync(join(HERE, '..', 'run.sh'), script);
    const result = spawnSync('bash', [script, '--cases', 'c', '--capture-env', '3'], { encoding: 'utf8' });
    assert.equal(result.status, 2, result.stderr);
    assert.match(result.stderr, /--capture-env needs --refresh/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
  assert.throws(() => parseArgs(['prepare', '--cases', 'c', '--capture-env', '3']), /--capture-env/);
});

test('a case reference names its text records\' revision, 5: each wrapped text records its line starts, line height, the lines that show and where an ellipsis cuts them, and a one-line text where an ellipsis cuts it (#2589, #2987, #2997, #3013)', () => {
  // The host compares line starts from revision 2, where a wrapped text without them fails; one taken before (no
  // textRev) has only the line count its texts' heights give. From 3 a text an ancestor cuts vertically records how
  // many of its lines show (`shown`), and one without the count shows them all. From 4 one a line clamp's ellipsis cuts
  // records where (`cut`), and one with the count and no cut has no ellipsis. From 5 a one-line text an ellipsis cuts
  // across records where too, and one HA cuts with no cut has no ellipsis.
  const ref = buildCaseRef({ fake: true, png: PNG, fields: { case: 'c', frame: 's1', now: 1 } });
  assert.equal(ref.textRev, 5);
  // The revision and the environment are the capture's own: a field that carries either (an old reference's, carried
  // through a refresh) is refused, never written over them.
  for (const stamp of [{ textRev: 1 }, { captureEnv: 1 }]) {
    assert.throws(() => buildCaseRef({ fake: true, png: PNG, fields: { case: 'c', frame: 's1', now: 1, ...stamp }, captureEnv: 4 }), /the capture's own/);
  }
  const shared = buildSharedRef({ fake: true, haVersion: 'x', haConfig: {}, themes: {} });
  assert.ok(!Object.hasOwn(shared, 'textRev'));
});
