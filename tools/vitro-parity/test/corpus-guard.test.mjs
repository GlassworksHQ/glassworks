// SPDX-License-Identifier: MIT
// The committed corpus takes data only from the fake HA (lib/args.mjs, capture.mjs). It's known by what it holds,
// never by how a path spells it: another checkout's, a symlink to it, a different case or name, a directory under it,
// or a local corpus whose refs/ or assets/ lead into it. A run against a real Home Assistant never writes there.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, symlinkSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..');
const COMMITTED = join(REPO, 'engines', 'engine-vitro', 'src', 'test', 'parity');

/** A symlink, or the test skipped where the system won't make one (Windows without developer mode). */
function link(t, target, path) {
  try {
    symlinkSync(target, path, 'dir');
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
