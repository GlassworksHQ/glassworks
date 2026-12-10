// The capture environment's revision (#1869, #1870's review): every reference records the revision of the capture
// environment it was taken in (`captureEnv`; none is revision 1, before the check), refs/shared.json records the
// revision of the full refresh that wrote it, and a partial refresh refuses to mix a newer environment's references
// into a corpus whose shared inputs are older. Pure, apart from reading the committed corpus and capture.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CAPTURE_ENV, buildCaseRef, buildSharedRef, captureEnvRefusal, refCaptureEnv } from '../lib/args.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const REFS = join(HERE, '..', '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity', 'refs');
const PNG = Buffer.from('89504e470d0a1a0a', 'hex');

test('revision 2 is the environment #1869 made: overlay scrollbars and a CJK font, checked', () => {
  assert.equal(CAPTURE_ENV, 2);
});

test('the capture stamps its environment\'s revision on every reference and on the shared inputs', () => {
  const ref = buildCaseRef({ fake: true, png: PNG, fields: { case: 'c', frame: 's1', now: 1 } });
  assert.equal(ref.captureEnv, CAPTURE_ENV);
  const shared = buildSharedRef({ fake: true, haVersion: 'x', haConfig: {}, themes: {} });
  assert.equal(shared.captureEnv, CAPTURE_ENV);
});

test('a reference or shared file without a revision is revision 1: taken before the check', () => {
  assert.equal(refCaptureEnv({}), 1);
  assert.equal(refCaptureEnv({ captureEnv: 2 }), 2);
  assert.equal(refCaptureEnv(null), 1);
});

test('a partial refresh refuses while the committed shared inputs are an older environment\'s', () => {
  const why = captureEnvRefusal({ partial: true, committedShared: { haVersion: 'x' } });
  assert.match(why, /revision 1/);
  assert.match(why, /revision 2/);
  assert.match(why, /full --refresh, without --cases or --frames/);
  assert.match(why, /captureEnv/);
});

test('a full refresh, a current corpus, or no shared inputs yet go ahead', () => {
  assert.equal(captureEnvRefusal({ partial: false, committedShared: {} }), null);
  assert.equal(captureEnvRefusal({ partial: true, committedShared: { captureEnv: CAPTURE_ENV } }), null);
  assert.equal(captureEnvRefusal({ partial: true, committedShared: null }), null);
});

test('capture.mjs asks captureEnvRefusal before it captures, for every partial refresh', () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.match(src, /captureEnvRefusal\(\{ partial, committedShared/);
  const askAt = src.indexOf('captureEnvRefusal({');
  assert.ok(askAt > 0 && askAt < src.indexOf('await launchForCapture()'), 'it refuses before launching a browser');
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

test('more-info-input-number-box\'s references are the ones re-captured with the check (#1869)', () => {
  const current = committedRefs().filter(([, rev]) => rev === CAPTURE_ENV).map(([name]) => name).sort();
  assert.deepEqual(current, ['mirror/more-info-input-number-box.json', 's1/more-info-input-number-box.json',
    'tablet/more-info-input-number-box.json']);
});
