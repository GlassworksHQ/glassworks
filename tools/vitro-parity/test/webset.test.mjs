/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { NAME, STORING_JOB, fetchSet, pickSet, storesSets } from '../lib/webset.mjs';

const ROOT = fileURLToPath(new URL('../../../', import.meta.url));
const KEY = 'a'.repeat(32);
const DIGEST = `sha256:${'0'.repeat(64)}`;
const NIGHTLY = {
  path: '.github/workflows/pr.yml', head_branch: 'main', event: 'schedule', status: 'completed', conclusion: 'success', created_at: '2026-12-24T10:20:00Z', repository: { id: 1 }, head_repository: { id: 1 },
};
const artifact = (over = {}) => ({ id: 5, name: NAME + KEY, expired: false, digest: DIGEST, created_at: '2026-12-24T11:00:00Z', workflow_run: { id: 7, head_branch: 'main' }, ...over });

test('only a nightly or manual run of pr.yml on this main stores a set that counts, whatever is red in it', () => {
  assert.equal(storesSets(NIGHTLY), true);
  for (const over of [{ conclusion: 'failure' }, { status: 'in_progress', conclusion: null }]) assert.equal(storesSets({ ...NIGHTLY, ...over }), true, JSON.stringify(over));
  assert.equal(storesSets({ ...NIGHTLY, event: 'workflow_dispatch' }), true);
  for (const over of [
    { event: 'pull_request' }, { event: 'push' }, { event: 'pull_request_target' }, { head_branch: 'edu/x' },
    { head_repository: { id: 2 } }, { head_repository: null }, { repository: undefined, head_repository: undefined },
    { path: '.github/workflows/other.yml' },
  ]) assert.equal(storesSets({ ...NIGHTLY, ...over }), false, JSON.stringify(over));
  assert.equal(storesSets(undefined), false);
});

test("the newest set with the run's own key is picked, and one from another run is passed over", () => {
  const runs = { 7: NIGHTLY, 8: { ...NIGHTLY, event: 'pull_request' }, 9: { ...NIGHTLY, conclusion: 'failure' }, 10: NIGHTLY, 11: NIGHTLY, 12: NIGHTLY };
  // How the storing job ended: well, not at all yet, badly, or not there.
  const stored = { 7: 'success', 8: 'success', 9: 'success', 10: '', 11: 'failure', 12: 'skipped' };
  const pick = (...list) => pickSet(KEY, list, (id) => runs[id], (id) => stored[id]);
  const newer = (id, over) => artifact({ id: id * 10, created_at: '2026-12-24T12:00:00Z', workflow_run: { id, head_branch: 'main' }, ...over });
  assert.deepEqual(pick(artifact()), { id: 5, digest: DIGEST, run: 7, at: '2026-12-24T11:00:00Z', drawn: '2026-12-24T10:20:00Z' });
  assert.equal(pick(artifact(), newer(9)).id, 90, 'red elsewhere, but stored');
  for (const id of [10, 11, 12]) assert.equal(pick(artifact(), newer(id)).id, 5, `its storing job: ${stored[id] || 'still running'}`);
  assert.equal(pick(artifact(), newer(8)).id, 5, "a pull request's, though it is newer");
  for (const over of [{ name: NAME + 'b'.repeat(32) }, { expired: true }, { digest: null }, { digest: 'md5:1' }, { workflow_run: { id: 7, head_branch: 'x' } }]) assert.equal(pick(artifact(over)), null, JSON.stringify(over));
  assert.equal(pick(), null);
});

/** A folder with set.zip, which holds one picture and its texts, and its hash. */
function made(t) {
  const dir = mkdtempSync(join(tmpdir(), 'webset-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, 'in'));
  for (const f of ['one.png', 'one.json']) writeFileSync(join(dir, 'in', f), f);
  const zipped = spawnSync(process.platform === 'win32' ? 'python' : 'python3', ['-m', 'zipfile', '-c', join('..', 'set.zip'), 'one.png', 'one.json'], { cwd: join(dir, 'in') });
  assert.equal(zipped.status, 0, String(zipped.stderr));
  const zip = join(dir, 'set.zip');
  return { dir, zip, folder: join(dir, 'web-cache'), digest: `sha256:${createHash('sha256').update(readFileSync(zip)).digest('hex')}` };
}

test('a set is taken whole when its hash is right, and otherwise not at all', { skip: process.platform === 'win32' && 'needs unzip' }, (t) => {
  const { dir, zip, folder, digest } = made(t);
  const temp = join(dir, 'temp');
  mkdirSync(temp);
  const get = (over) => fetchSet(folder, { set: '5', digest, temp, download: (id, to) => copyFileSync(zip, to), ...over });
  const cut = (id, to) => writeFileSync(to, readFileSync(zip).subarray(0, 40));
  for (const [over, why] of [[{ digest: DIGEST }, /its hash is/], [{ download: cut }, /its hash is/], [{ download: () => { throw new Error('HTTP 403\nmore'); } }, /^HTTP 403$/],
    [{ set: '' }, /no set/], [{ digest: '' }, /no set/], [{ set: '5/../6' }, /no set/]]) {
    assert.match(get(over), why);
    assert.equal(existsSync(folder), false);
  }
  assert.equal(get(), null);
  assert.deepEqual(readdirSync(folder).sort(), ['one.json', 'one.png']);
  assert.deepEqual(readdirSync(temp), [], 'nothing left behind');
});

test("GitHub not answering is no failure: the run says that it draws afresh", { skip: process.platform === 'win32' && 'a shell script stands in for gh' }, (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'webset-gh-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(join(dir, 'gh'), '#!/bin/sh\necho "gh: Resource not accessible by integration (HTTP 403)" >&2\nexit 1\n');
  chmodSync(join(dir, 'gh'), 0o755);
  const run = (script, ...args) => spawnSync(process.execPath, [`tools/vitro-parity/lib/${script}.mjs`, ...args], {
    cwd: ROOT, encoding: 'utf8', env: { ...process.env, EVENT: 'push', PATH: `${dir}:${process.env.PATH}`, REPO: 'o/r', SET: '5', DIGEST, RUNNER_TEMP: dir, GITHUB_STEP_SUMMARY: join(dir, 'summary') },
  });
  const found = run('keptset', 'find');
  assert.equal(found.status, 0, found.stderr);
  assert.match(found.stdout, /^own=[0-9a-f]{32}\nkey=\nset=\ndigest=\nrun=\nprove=false\nreplaced=\n$/);
  const got = run('webset', 'fetch', join(dir, 'web-cache'));
  assert.equal(got.status, 0, got.stderr);
  assert.match(got.stdout, /::warning title=Stored pictures::/);
  assert.equal((readFileSync(join(dir, 'summary'), 'utf8').match(/drawn afresh/g) || []).length, 2);
});

test('the workflow stores a set only on main, and reads the one the selection found', () => {
  const yml = readFileSync(join(ROOT, '.github/workflows/pr.yml'), 'utf8');
  const job = (name) => yml.split(`\n  ${name}:\n`)[1].split(/\n {2}[a-z][a-z0-9-]*:\n/)[0];
  const store = job(STORING_JOB);
  assert.match(store, /if: \$\{\{ !cancelled\(\) && github\.ref == 'refs\/heads\/main' && \(github\.event_name == 'schedule' \|\|/);
  assert.ok(store.includes(`name: ${NAME}\${{ needs.vitro-parity-select.outputs.web_cache_key }}\n`));
  assert.equal(yml.split(`name: ${NAME}`).length, 2, 'nothing else stores one');
  const select = job('vitro-parity-select');
  assert.match(select, /permissions:\n {6}contents: read\n {6}pull-requests: read\n {6}actions: read\n/, 'the lookup lists artifacts and reads a run');
  const draw = job('vitro-parity');
  assert.match(draw, /if: [^\n]*web_set != ''\n {8}continue-on-error: true\n[\s\S]{0,400}webset\.mjs fetch "\$RUNNER_TEMP\/web-cache"\n/);
  assert.match(draw, /permissions: &draw-permissions\n {6}actions: read\n {6}contents: read\n {6}issues: read\n {6}pull-requests: read\n {4}strategy/);
});
