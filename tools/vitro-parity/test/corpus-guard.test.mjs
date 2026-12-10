// SPDX-License-Identifier: MIT
// The committed corpus takes data only from the fake HA (lib/args.mjs, capture.mjs). It's known by what it holds,
// never by how a path spells it: another checkout's, a symlink to it, a different case or name, a directory under it,
// or a local corpus whose refs/ or assets/ lead into it. A run against a real Home Assistant never writes there.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, linkSync, mkdtempSync, readFileSync, statSync, symlinkSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..');
const COMMITTED = join(REPO, 'engines', 'engine-vitro', 'src', 'test', 'parity');

/** A symlink, or the test skipped where the system won't make one (Windows without developer mode). */
function link(t, target, path, type = 'dir') {
  try {
    symlinkSync(target, path, type);
    return true;
  } catch (e) {
    if (e.code === 'EPERM' || e.code === 'ENOTSUP') {
      t.skip(`symlinks aren't allowed here (${e.code}: Windows needs developer mode)`);
      return false;
    }
    throw e;
  }
}

function withTmp(fn) {
  const tmp = mkdtempSync(join(tmpdir(), 'corpus-guard-'));
  try {
    return fn(tmp);
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}

/** A directory that holds what the committed corpus holds (its frames.json and corpus/), under any name. */
function committedCopy(dir) {
  mkdirSync(join(dir, 'corpus'), { recursive: true });
  writeFileSync(join(dir, 'frames.json'), '{"frames": []}\n');
  return dir;
}

test('the committed corpus is known by what it holds, and so is everything under it', async () => {
  const { isCommittedCorpus } = await import('../lib/args.mjs');
  assert.equal(isCommittedCorpus(COMMITTED), true, 'this checkout');
  assert.equal(isCommittedCorpus(COMMITTED + '/'), true, 'with a trailing slash');
  assert.equal(isCommittedCorpus(join(COMMITTED, 'refs', 's1', 'not-made-yet.png')), true, 'a file under it, not made yet');
  withTmp((tmp) => {
    assert.equal(isCommittedCorpus(committedCopy(join(tmp, 'Other Checkout', 'Parity-Copy'))), true, 'another one, whatever its name');
    const local = join(tmp, 'local');
    mkdirSync(join(local, 'corpus'), { recursive: true });
    assert.equal(isCommittedCorpus(local), false, 'a local corpus');
    assert.equal(isCommittedCorpus(join(tmp, 'not-there-yet', 'refs')), false, 'a local corpus not made yet');
  });
});

test('a symlink to it is it, and so is a checkout whose parity directory is a symlink to another name', async (t) => {
  const { isCommittedCorpus } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    if (!link(t, COMMITTED, join(tmp, 'my-corpus'))) return;
    assert.equal(isCommittedCorpus(join(tmp, 'my-corpus')), true, 'a symlink to it');
    const elsewhere = committedCopy(join(tmp, 'stored', 'Some Other Name'));
    const parity = join(tmp, 'checkout', 'engines', 'engine-vitro', 'src', 'test', 'parity');
    mkdirSync(dirname(parity), { recursive: true });
    link(t, elsewhere, parity);
    assert.equal(isCommittedCorpus(parity), true, 'the parity directory, a symlink');
    assert.equal(isCommittedCorpus(join(parity, 'refs', 'tablet')), true, 'under it');
  });
});

test('a write needs the fake HA wherever its destination leads into the committed corpus', async (t) => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  assert.throws(() => checkCorpusWrite(COMMITTED, { fake: false }), /committed corpus.*fake HA/s);
  assert.doesNotThrow(() => checkCorpusWrite(COMMITTED, { fake: true }));
  withTmp((tmp) => {
    const local = join(tmp, 'local');
    mkdirSync(join(local, 'corpus'), { recursive: true });
    assert.doesNotThrow(() => checkCorpusWrite(join(local, 'refs', 's1', 'a.png'), { fake: false }), 'a local corpus takes a real HA');
    if (!link(t, join(COMMITTED, 'refs'), join(local, 'refs'))) return;
    assert.throws(() => checkCorpusWrite(join(local, 'refs', 's1', 'a.png'), { fake: false }), /committed corpus/,
      "a local corpus's refs/ that leads into the committed one");
  });
});

/** capture.mjs with nothing of the developer's: no ha.json, its own home. */
function capture(tmp, args) {
  return spawnSync(process.execPath, [join(HERE, '..', 'capture.mjs'), ...args], {
    encoding: 'utf8',
    timeout: 30_000,
    env: { ...process.env, HOME: tmp, USERPROFILE: tmp, VITRO_PARITY_HA: join(tmp, 'none.json') },
  });
}

test('capture.mjs refuses a real HA for the committed corpus through a symlink', (t) => {
  withTmp((tmp) => {
    if (!link(t, COMMITTED, join(tmp, 'corpus'))) return;
    const run = capture(tmp, ['capture', '--root', join(tmp, 'corpus'), '--real-ha', '--cases', 'tile-light']);
    assert.notEqual(run.status, 0);
    assert.match(run.stderr, /committed corpus/, run.stderr);
  });
});

test("capture.mjs refuses a real HA for a local corpus whose refs/ leads into the committed one, before it reads ha.json", (t) => {
  withTmp((tmp) => {
    const local = join(tmp, 'local');
    mkdirSync(join(local, 'corpus'), { recursive: true });
    if (!link(t, join(COMMITTED, 'refs'), join(local, 'refs'))) return;
    const run = capture(tmp, ['capture', '--root', local, '--real-ha', '--cases', 'tile-light']);
    assert.notEqual(run.status, 0);
    assert.match(run.stderr, /committed corpus/, run.stderr);
  });
});

test("a sparse or partial checkout's parity path counts as committed even without its marker", async () => {
  const { isCommittedCorpus } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const sparse = join(tmp, 'checkout', 'engines', 'engine-vitro', 'src', 'test', 'parity');
    mkdirSync(sparse, { recursive: true });
    assert.equal(isCommittedCorpus(join(sparse, 'refs', 's1')), true);
  });
});

test("a directory that is this checkout's parity/, refs/ or assets/ by its device and inode counts as committed", async () => {
  // A bind mount of a subdirectory keeps its inode; one can't be made without root, so the checkout's directories are
  // stood in for.
  const { isCommittedCorpus } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const own = join(tmp, 'own');
    mkdirSync(join(own, 'refs'), { recursive: true });
    assert.equal(isCommittedCorpus(join(own, 'refs', 'tablet', 'a.png'), { own: [own] }), true);
    assert.equal(isCommittedCorpus(join(tmp, 'elsewhere'), { own: [own] }), false);
  });
});

test('a destination that is a symlink, dangling or not, needs its target to pass too', async (t) => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    // A copy stands in for the committed corpus: a broken guard writes nothing into the real one.
    const committed = committedCopy(join(tmp, 'committed'));
    const dir = join(tmp, 'local', 'refs', 's1');
    mkdirSync(dir, { recursive: true });
    const file = join(dir, 'a.png');
    if (!link(t, join(committed, 'refs', 's1', 'not-made-yet.png'), file)) return;
    assert.throws(() => checkCorpusWrite(file, { fake: false }), /committed corpus/);
  });
});

test('an existing file with other hard links is never overwritten by a real-HA run', async () => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  // Its other link could be anywhere, the committed corpus included: two links of a file of its own stand in.
  withTmp((tmp) => {
    writeFileSync(join(tmp, 'a.json'), '{}');
    linkSync(join(tmp, 'a.json'), join(tmp, 'b.json'));
    assert.throws(() => checkCorpusWrite(join(tmp, 'b.json'), { fake: false }), /hard link/);
  });
});

test("capture.mjs writes only through the checked helpers, and they refuse before they write", async (t) => {
  const { writeCorpusFile, writeCorpusFiles } = await import('../lib/args.mjs');
  const source = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.equal((source.match(/writeFileSync\(/g) || []).length, 0, 'every write goes through writeCorpusFile(s)');
  assert.match(source, /writeCorpusFiles\(/, "the staged references and shared.json");
  assert.match(source, /writeCorpusFile\(dashboardFile/, "a real dashboard's file");
  withTmp((tmp) => {
    // A copy stands in for the committed corpus: a broken guard writes nothing into the real one.
    const committed = committedCopy(join(tmp, 'committed'));
    const dir = join(tmp, 'local', 'refs', 's1');
    mkdirSync(dir, { recursive: true });
    const target = join(committed, 'refs', 's1', 'not-made.png');
    if (!link(t, target, join(dir, 'a.png'))) return;
    const fine = join(tmp, 'local', 'refs', 's1', 'b.png');
    assert.throws(() => writeCorpusFiles([[fine, 'b'], [join(dir, 'a.png'), 'a']], { fake: false }), /committed corpus/);
    assert.equal(existsSync(fine), false, 'nothing written when one is refused');
    assert.equal(existsSync(target), false);
    assert.throws(() => writeCorpusFile(join(dir, 'a.png'), 'a', { fake: false }), /committed corpus/);
    assert.equal(existsSync(target), false);
    writeCorpusFile(fine, 'b', { fake: false });
    assert.equal(readFileSync(fine, 'utf8'), 'b');
  });
});

test("the refusal says what marks the committed corpus", async () => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  assert.throws(() => checkCorpusWrite(COMMITTED, { fake: false }), /frames\.json beside corpus\//);
});

test("a relative symlink is resolved against its real parent, as the system resolves it", async (t) => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    // stage/parity is a committed corpus (a copy); stage/real-local sits beside it, and the local corpus is a symlink
    // to it from elsewhere: `../parity/...` from the local corpus lands in stage/parity, not elsewhere/parity.
    const stage = join(tmp, 'stage');
    committedCopy(join(stage, 'parity'));
    mkdirSync(join(stage, 'real-local'), { recursive: true });
    mkdirSync(join(tmp, 'elsewhere'));
    if (!link(t, join(stage, 'real-local'), join(tmp, 'elsewhere', 'local'))) return;
    symlinkSync(join('..', 'parity', 'refs', 's1', 'a.png'), join(stage, 'real-local', 'a.png'));
    assert.throws(() => checkCorpusWrite(join(tmp, 'elsewhere', 'local', 'a.png'), { fake: false }), /committed corpus/);
  });
});

test("every directory under this checkout's committed corpus counts by its device and inode (a bind mount of any of them)", async () => {
  const { ownIdentities } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const own = join(tmp, 'own');
    const deep = join(own, 'refs', 's1', 'deeper');
    mkdirSync(deep, { recursive: true });
    const id = (p) => { const s = statSync(p); return `${s.dev}:${s.ino}`; };
    const ids = ownIdentities([own]);
    for (const d of [own, join(own, 'refs'), join(own, 'refs', 's1'), deep]) assert.ok(ids.has(id(d)), d);
  });
});

test("every entry already under a local corpus's output folders is checked before anything of a real HA's is read", async (t) => {
  const { checkCorpusTree } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const committed = committedCopy(join(tmp, 'committed'));
    const local = join(tmp, 'local');
    mkdirSync(join(local, 'corpus'), { recursive: true });
    mkdirSync(join(local, 'dashboards'), { recursive: true });
    assert.doesNotThrow(() => checkCorpusTree(join(local, 'dashboards'), { fake: false }));
    if (!link(t, join(committed, 'corpus', 'home.json'), join(local, 'dashboards', 'home.json'))) return;
    assert.throws(() => checkCorpusTree(join(local, 'dashboards'), { fake: false }), /committed corpus/);
    const run = capture(tmp, ['capture', '--root', local, '--real-ha', '--cases', 'tile-light']);
    assert.notEqual(run.status, 0);
    assert.match(run.stderr, /committed corpus/, run.stderr);
  });
});

// ---- Reference provenance (#1725, #1770): every committed reference, PNG and asset must come from the fake HA ----

const TINY_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
  'base64',
);

test('buildSharedRef and buildCaseRef stamp provenance and PNG hashes onto written files', async () => {
  const {
    REF_SOURCE_FAKEHA, REF_SOURCE_REAL_HA, refSource,
    buildSharedRef, buildCaseRef, checkRefProvenance, pinnedFakeNow, pinnedHaVersions, writeCorpusFiles,
  } = await import('../lib/args.mjs');
  assert.equal(REF_SOURCE_FAKEHA, 'fakeha');
  assert.equal(REF_SOURCE_REAL_HA, 'real-ha');
  assert.equal(refSource(true), 'fakeha');
  assert.equal(refSource(false), 'real-ha');

  const source = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.match(source, /buildSharedRef\(/, 'capture.mjs writes shared.json via buildSharedRef');
  assert.match(source, /buildCaseRef\(/, 'capture.mjs writes case refs via buildCaseRef');

  const now = pinnedFakeNow(COMMITTED);
  const version = [...pinnedHaVersions()][0];

  withTmp((tmp) => {
    // fakeMode = true writes files that pass checkRefProvenance verbatim.
    const committed = committedCopy(join(tmp, 'fake-written'));
    const shared = buildSharedRef({ fake: true, haVersion: version, haConfig: { time_zone: 'America/Chicago', unit_system: {}, language: 'en', location_name: 'Home' }, themes: {} });
    const ref = buildCaseRef({ fake: true, png: TINY_PNG, fields: { case: 'ok', frame: 's1', haVersion: version, now, stable: true } });
    writeCorpusFiles([
      [join(committed, 'refs', 'shared.json'), JSON.stringify(shared, null, 1) + '\n'],
      [join(committed, 'refs', 's1', 'ok.png'), TINY_PNG],
      [join(committed, 'refs', 's1', 'ok.json'), JSON.stringify(ref, null, 1) + '\n'],
    ], { fake: true });
    assert.deepEqual(checkRefProvenance(committed), []);

    // fakeMode = false writes real-ha files rejected under force: true.
    const local = join(tmp, 'real-written');
    mkdirSync(join(local, 'corpus'), { recursive: true });
    const realShared = buildSharedRef({ fake: false, haVersion: version, haConfig: {}, themes: {} });
    const realRef = buildCaseRef({ fake: false, png: TINY_PNG, fields: { case: 'ok', frame: 's1', haVersion: version, now, stable: true } });
    writeCorpusFiles([
      [join(local, 'refs', 'shared.json'), JSON.stringify(realShared, null, 1) + '\n'],
      [join(local, 'refs', 's1', 'ok.png'), TINY_PNG],
      [join(local, 'refs', 's1', 'ok.json'), JSON.stringify(realRef, null, 1) + '\n'],
    ], { fake: false });
    assert.deepEqual(checkRefProvenance(local), [], 'local corpus skipped without force');
    const forced = checkRefProvenance(local, { force: true });
    assert.ok(forced.some((m) => m.includes('shared.json') && m.includes('real-ha')), forced.join('\n'));
    assert.ok(forced.some((m) => m.includes('s1/ok.json') && m.includes('real-ha')), forced.join('\n'));
  });
});

test('every committed parity reference, PNG, and asset passes provenance checks', async () => {
  const { checkRefProvenance } = await import('../lib/args.mjs');
  assert.equal(existsSync(join(COMMITTED, 'refs', 'shared.json')), true, 'committed refs/shared.json exists');
  assert.deepEqual(checkRefProvenance(COMMITTED), []);
});

test('checkRefProvenance verifies fakeha label against now/haVersion, PNG hashes/pairing, and assets/', async (t) => {
  const { checkRefProvenance, pinnedFakeNow, pinnedHaVersions, sha256Hex } = await import('../lib/args.mjs');
  const now = pinnedFakeNow(COMMITTED);
  const versions = [...pinnedHaVersions()];
  assert.equal(now, 1794499680000);
  assert.ok(versions.length >= 2, `expected pinned versions from frontend_pin.py, got ${versions}`);
  const hash = sha256Hex(TINY_PNG);

  withTmp((tmp) => {
    const committed = committedCopy(join(tmp, 'some-checkout-copy'));
    mkdirSync(join(committed, 'refs', 's1'), { recursive: true });
    mkdirSync(join(committed, 'assets', 'static', 'icons'), { recursive: true });
    writeFileSync(join(committed, 'refs', 'shared.json'), JSON.stringify({ source: 'fakeha', haVersion: versions[0] }) + '\n');
    writeFileSync(join(committed, 'refs', 's1', 'ok.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'ok.json'), JSON.stringify({ case: 'ok', source: 'fakeha', haVersion: versions[0], now, pngSha256: hash }) + '\n');
    writeFileSync(join(committed, 'refs', 's1', 'older.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'older.json'), JSON.stringify({ case: 'older', source: 'fakeha', haVersion: versions[1], now, pngSha256: hash }) + '\n');
    writeFileSync(join(committed, 'assets', 'static', 'icons', 'favicon.png'), TINY_PNG);
    assert.deepEqual(checkRefProvenance(committed), []);

    // Hand-copied real-HA ref with source "real-ha".
    writeFileSync(join(committed, 'refs', 's1', 'copied.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'copied.json'), JSON.stringify({ case: 'copied', source: 'real-ha', haVersion: versions[0], now, pngSha256: hash }) + '\n');
    // Hand-forged "fakeha" label with wrong now or unpinned haVersion.
    writeFileSync(join(committed, 'refs', 's1', 'wrong-now.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'wrong-now.json'), JSON.stringify({ case: 'wrong-now', source: 'fakeha', haVersion: versions[0], now: 1700000000000, pngSha256: hash }) + '\n');
    writeFileSync(join(committed, 'refs', 's1', 'wrong-ver.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'wrong-ver.json'), JSON.stringify({ case: 'wrong-ver', source: 'fakeha', haVersion: '2026.9.1', now, pngSha256: hash }) + '\n');
    // Real-HA PNG swapped next to a stamped JSON (hash mismatch).
    const otherPng = Buffer.concat([TINY_PNG, Buffer.from([0x00])]);
    writeFileSync(join(committed, 'refs', 's1', 'swapped.png'), otherPng);
    writeFileSync(join(committed, 'refs', 's1', 'swapped.json'), JSON.stringify({ case: 'swapped', source: 'fakeha', haVersion: versions[0], now, pngSha256: hash }) + '\n');
    // Non-PNG bytes even when hash matches.
    const notPng = Buffer.from('not-a-png');
    writeFileSync(join(committed, 'refs', 's1', 'not-png.png'), notPng);
    writeFileSync(join(committed, 'refs', 's1', 'not-png.json'), JSON.stringify({ case: 'not-png', source: 'fakeha', haVersion: versions[0], now, pngSha256: sha256Hex(notPng) }) + '\n');
    // Missing sibling PNG, orphan PNG, unexpected file, unstamped JSON, broken JSON.
    writeFileSync(join(committed, 'refs', 's1', 'no-png.json'), JSON.stringify({ case: 'no-png', source: 'fakeha', haVersion: versions[0], now, pngSha256: hash }) + '\n');
    writeFileSync(join(committed, 'refs', 's1', 'orphan.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'stray.txt'), 'stray\n');
    writeFileSync(join(committed, 'refs', 's1', 'missing.png'), TINY_PNG);
    writeFileSync(join(committed, 'refs', 's1', 'missing.json'), JSON.stringify({ case: 'missing', haVersion: versions[0], now, pngSha256: hash }) + '\n');
    writeFileSync(join(committed, 'refs', 's1', 'broken.json'), '{not-json\n');
    // Unpinned haVersion on shared.json.
    writeFileSync(join(committed, 'refs', 'shared.json'), JSON.stringify({ source: 'fakeha', haVersion: '2025.1.0' }) + '\n');
    // Non-/static asset copied from a real HA.
    mkdirSync(join(committed, 'assets', 'local'), { recursive: true });
    writeFileSync(join(committed, 'assets', 'local', 'family.png'), TINY_PNG);

    // Passing allowUnstamped does nothing now that the option is gone.
    const bad = checkRefProvenance(committed, { allowUnstamped: ['s1/missing.json'] });
    assert.ok(bad.some((m) => m.includes('shared.json') && m.includes('haVersion')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/copied.json') && m.includes('real-ha')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/wrong-now.json') && m.includes('now')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/wrong-ver.json') && m.includes('haVersion')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/swapped.png') && m.includes('SHA-256')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/not-png.png') && m.includes('PNG')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/no-png.json') && m.includes('PNG')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/orphan.png') && m.includes('without')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/stray.txt') && m.includes('unexpected')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/missing.json') && m.includes('missing')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('s1/broken.json')), bad.join('\n'));
    assert.ok(bad.some((m) => m.includes('assets/local/family.png')), bad.join('\n'));

    // A committed corpus reached through a symlink is still checked.
    const viaLink = join(tmp, 'linked-corpus');
    if (link(t, committed, viaLink)) {
      assert.ok(checkRefProvenance(viaLink).some((m) => m.includes('s1/copied.json')));
    }
  });
});

test('checkRefProvenance rejects refs/shared.png even when refs/shared.json exists', async () => {
  const { checkRefProvenance, pinnedHaVersions } = await import('../lib/args.mjs');
  const version = [...pinnedHaVersions()][0];
  withTmp((tmp) => {
    const committed = committedCopy(join(tmp, 'shared-png'));
    mkdirSync(join(committed, 'refs'), { recursive: true });
    writeFileSync(join(committed, 'refs', 'shared.json'), JSON.stringify({ source: 'fakeha', haVersion: version }) + '\n');
    writeFileSync(join(committed, 'refs', 'shared.png'), TINY_PNG);
    const problems = checkRefProvenance(committed);
    assert.ok(problems.some((m) => m.includes('shared.png')), `expected shared.png rejection, got: ${problems.join('\n')}`);
  });
});

test('checkRefProvenance rejects symlinks under assets/static/ resolving outside', async (t) => {
  const { checkRefProvenance } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const outside = join(tmp, 'real.png');
    writeFileSync(outside, TINY_PNG);
    const committed = committedCopy(join(tmp, 'asset-escape'));
    mkdirSync(join(committed, 'assets', 'static'), { recursive: true });
    const escapeLink = join(committed, 'assets', 'static', 'x.png');
    if (!link(t, outside, escapeLink, 'file')) return;
    const problems = checkRefProvenance(committed);
    assert.ok(
      problems.some((m) => m.includes('assets/static/x.png') && m.includes('outside')),
      `expected outside-static rejection, got: ${problems.join('\n')}`,
    );
  });
});

test('pinnedFakeNow handles DST transitions as fakehome.py does', async () => {
  const { pinnedFakeNow } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    // 2026-03-08 02:00 America/Chicago springs forward CST (-6) -> CDT (-5): 03:30 CDT is 08:30Z, not 09:30Z.
    const spring = join(tmp, 'spring');
    mkdirSync(spring, { recursive: true });
    writeFileSync(join(spring, 'home.json'), JSON.stringify({
      now: '2026-03-08T03:30:00',
      config: { time_zone: 'America/Chicago' },
    }));
    assert.equal(pinnedFakeNow(spring), Date.UTC(2026, 2, 8, 8, 30, 0));

    // 2026-11-01 02:00 America/Chicago falls back CDT (-5) -> CST (-6): 02:30 CST is 08:30Z, not 07:30Z.
    const fall = join(tmp, 'fall');
    mkdirSync(fall, { recursive: true });
    writeFileSync(join(fall, 'home.json'), JSON.stringify({
      now: '2026-11-01T02:30:00',
      config: { time_zone: 'America/Chicago' },
    }));
    assert.equal(pinnedFakeNow(fall), Date.UTC(2026, 10, 1, 8, 30, 0));
  });
});

test('pinnedHaVersions ignores commented-out tuples inside RELEASES', async () => {
  const { pinnedHaVersions } = await import('../lib/args.mjs');
  withTmp((tmp) => {
    const pinFile = join(tmp, 'frontend_pin.py');
    const hex = 'a'.repeat(64);
    writeFileSync(pinFile, [
      'RELEASES = {',
      `    # "20260101.0": ("https://example.invalid/old.whl", "${hex}", "2026.1.0"),`,
      `    "20261125.1": ("https://example.invalid/new.whl", "${hex}", "2026.12.0b2"),  # "20260202.0": ("x", "${hex}", "2026.2.0")`,
      '}',
      '',
    ].join('\n'));
    const versions = pinnedHaVersions(pinFile);
    assert.deepEqual([...versions], ['2026.12.0b2']);
  });
});
