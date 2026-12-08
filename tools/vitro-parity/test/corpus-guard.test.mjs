// SPDX-License-Identifier: MIT
// The committed corpus takes data only from the fake HA (lib/args.mjs, capture.mjs): whatever path names it
// (another checkout's, a symlink to it), a run against a real Home Assistant never writes there.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, symlinkSync, mkdirSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..');
const COMMITTED = join(REPO, 'engines', 'engine-vitro', 'src', 'test', 'parity');

test('a committed corpus is one under engines/engine-vitro/src/test/parity, by its real path, in any checkout', async () => {
  const { isCommittedCorpus } = await import('../lib/args.mjs');
  const tmp = mkdtempSync(join(tmpdir(), 'corpus-guard-'));
  try {
    assert.equal(isCommittedCorpus(COMMITTED), true, 'this checkout');
    assert.equal(isCommittedCorpus(COMMITTED + '/'), true, 'with a trailing slash');
    const other = join(tmp, 'other-checkout', 'engines', 'engine-vitro', 'src', 'test', 'parity');
    mkdirSync(other, { recursive: true });
    assert.equal(isCommittedCorpus(other), true, "another checkout's");
    const link = join(tmp, 'my-corpus');
    symlinkSync(COMMITTED, link);
    assert.equal(isCommittedCorpus(link), true, 'a symlink to it');
    const local = join(tmp, 'local-corpus');
    mkdirSync(local);
    assert.equal(isCommittedCorpus(local), false, 'a local corpus');
    assert.equal(isCommittedCorpus(join(tmp, 'not-there-yet')), false, 'a local corpus not made yet');
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
});

test('writing to a committed corpus needs the fake HA, and says so', async () => {
  const { checkCorpusWrite } = await import('../lib/args.mjs');
  assert.throws(() => checkCorpusWrite(COMMITTED, { fake: false }), /committed corpus.*fake HA/s);
  assert.doesNotThrow(() => checkCorpusWrite(COMMITTED, { fake: true }));
  const tmp = mkdtempSync(join(tmpdir(), 'corpus-guard-'));
  try {
    assert.doesNotThrow(() => checkCorpusWrite(tmp, { fake: false }), 'a local corpus takes a real HA');
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
});

test('capture.mjs refuses a real HA for a committed corpus named through a symlink', () => {
  const tmp = mkdtempSync(join(tmpdir(), 'corpus-guard-'));
  try {
    const link = join(tmp, 'corpus');
    symlinkSync(COMMITTED, link);
    const run = spawnSync(process.execPath, [join(HERE, '..', 'capture.mjs'), 'capture', '--root', link, '--real-ha', '--cases', 'tile-light'],
      { encoding: 'utf8', timeout: 30_000 });
    assert.notEqual(run.status, 0);
    assert.match(run.stderr, /committed corpus/, run.stderr);
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
});
