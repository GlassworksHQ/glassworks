/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { GLOBAL_INPUTS } from '../lib/webcache.mjs';

const here = fileURLToPath(new URL('.', import.meta.url));
const SCRIPT = join(here, '..', 'sdk-install.sh');
const DRAW = join(here, '..', 'draw-ci.sh');
const IMAGE = 'system-images;android-29;default;x86_64';

/**
 * A fake sdkmanager in a fresh SDK root: its first [failures] installs exit 1 (a truncated download), the next
 * [hollow] exit 0 without writing their packages, and the rest install every package (its package.xml) at [revisions].
 */
function fakeSdk({ failures = 0, hollow = 0, revisions = ['37.3.10', '8'] } = {}) {
  const root = mkdtempSync(join(tmpdir(), 'sdk-install-'));
  const calls = join(root, 'calls');
  writeFileSync(calls, '');
  const sdk = join(root, 'sdkmanager');
  writeFileSync(sdk, `#!/usr/bin/env bash
set -eu
[[ "$1" == --install ]]; shift
echo x >> ${JSON.stringify(calls)}
n=$(wc -l < ${JSON.stringify(calls)})
if (( n <= ${failures} )); then echo "Warning: An error occurred while preparing SDK package Android Emulator: Error on ZipFile unknown archive."; exit 1; fi
if (( n <= ${failures + hollow} )); then exit 0; fi
for p in "$@"; do mkdir -p "$ANDROID_HOME/\${p//;//}"; echo '<package/>' > "$ANDROID_HOME/\${p//;//}/package.xml"; done
echo 'Pkg.Revision = ${revisions[0]}' > "$ANDROID_HOME/emulator/source.properties"
echo 'Pkg.Revision=${revisions[1]}' > "$ANDROID_HOME/system-images/android-29/default/x86_64/source.properties"
`);
  chmodSync(sdk, 0o755);
  const run = (env = {}) => spawnSync('bash', [SCRIPT, 'emulator', IMAGE], {
    encoding: 'utf8',
    env: { ...process.env, ANDROID_HOME: root, SDKMANAGER: sdk, SDK_INSTALL_DELAY: '0', ...env },
  });
  const count = () => readFileSync(calls, 'utf8').split('\n').filter(Boolean).length;
  const done = () => rmSync(root, { recursive: true, force: true });
  return { root, run, count, done };
}

test('a first install that works runs sdkmanager once and says nothing more', (t) => {
  const sdk = fakeSdk();
  t.after(sdk.done);
  const r = sdk.run();
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.equal(sdk.count(), 1);
  assert.doesNotMatch(r.stdout, /::warning::|::error::/);
  assert.ok(existsSync(join(sdk.root, 'emulator', 'package.xml')));
});

test('a truncated download is downloaded again, with a warning per retry (#2836)', (t) => {
  const sdk = fakeSdk({ failures: 2 });
  t.after(sdk.done);
  const r = sdk.run();
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.equal(sdk.count(), 3);
  assert.equal((r.stdout.match(/::warning::Installing SDK packages/g) || []).length, 2);
  assert.match(r.stdout, /installed on attempt 3 of 3/);
});

test('an install that exits 0 but leaves a package missing counts as a failed attempt', (t) => {
  const sdk = fakeSdk({ hollow: 1 });
  t.after(sdk.done);
  const r = sdk.run();
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.equal(sdk.count(), 2);
  assert.match(r.stdout, /Missing after install: emulator/);
});

test('the retries are bounded: a download that keeps failing fails the step by name', (t) => {
  const sdk = fakeSdk({ failures: 99 });
  t.after(sdk.done);
  const r = sdk.run();
  assert.equal(r.status, 1);
  assert.equal(sdk.count(), 3);
  assert.match(r.stdout, /::error::Installing SDK packages \(emulator system-images;android-29;default;x86_64\) failed 3 times/);
});

test('the attempt count is checked, and one attempt means no retry', (t) => {
  const sdk = fakeSdk({ failures: 1 });
  t.after(sdk.done);
  assert.equal(sdk.run({ SDK_INSTALL_ATTEMPTS: '9' }).status, 1, 'more than 5 attempts is refused');
  assert.equal(sdk.count(), 0);
  const r = sdk.run({ SDK_INSTALL_ATTEMPTS: '1' });
  assert.equal(r.status, 1);
  assert.equal(sdk.count(), 1);
});

/** Google's archive of emulator 37.3.10 in [root], made small, and a pin list with its real checksum, or [sha]. */
function pinned(root, sha) {
  mkdirSync(join(root, 'made', 'emulator'), { recursive: true });
  writeFileSync(join(root, 'made', 'emulator', 'source.properties'), 'Pkg.Revision=37.3.10\n');
  writeFileSync(join(root, 'made', 'emulator', 'pinned'), '');
  assert.equal(spawnSync('python3', ['-m', 'zipfile', '-c', join(root, 'e.zip'), 'emulator'], { cwd: join(root, 'made') }).status, 0);
  const real = createHash('sha256').update(readFileSync(join(root, 'e.zip'))).digest('hex');
  writeFileSync(join(root, 'pins'), `# a comment\nemulator 37.3.10 e.zip ${sha ?? real}\n`);
  return { SDK_PINS: join(root, 'pins'), SDK_DOWNLOADS: `file://${root}`, SDK_INSTALL_ATTEMPTS: '1' };
}

test('another emulator than the pinned one is replaced by it, and keeps the package record avdmanager reads (#4054)', (t) => {
  const sdk = fakeSdk({ revisions: ['38.1.2', '9'] });
  t.after(sdk.done);
  const r = sdk.run(pinned(sdk.root));
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /emulator is 38\.1\.2, not the pinned 37\.3\.10/);
  for (const f of ['pinned', 'package.xml']) assert.ok(existsSync(join(sdk.root, 'emulator', f)), f);
  assert.deepEqual(readdirSync(sdk.root).filter((f) => f.startsWith('pin.')), [], 'nothing left behind');
  // No pin for the image in this list: it stays.
  assert.match(readFileSync(join(sdk.root, 'system-images/android-29/default/x86_64/source.properties'), 'utf8'), /=9/);
});

test('an archive that is not the pinned one fails the install, and never takes its place', (t) => {
  const sdk = fakeSdk({ revisions: ['38.1.2', '8'] });
  t.after(sdk.done);
  const r = sdk.run(pinned(sdk.root, '0'.repeat(64)));
  assert.equal(r.status, 1);
  assert.match(r.stdout, /::error::emulator 37\.3\.10 could not be installed/);
  assert.equal(existsSync(join(sdk.root, 'emulator', 'pinned')), false);
});

test('a pin list that cannot be read fails the install', (t) => {
  const sdk = fakeSdk({ revisions: ['0.0.1', '8'] });
  t.after(sdk.done);
  mkdirSync(join(sdk.root, 'a-folder'));
  for (const pins of ['missing', 'a-folder']) {
    const path = join(sdk.root, pins);
    const r = sdk.run({ SDK_PINS: path });
    assert.equal(r.status, 1, pins);
    assert.ok(r.stdout.includes(`::error::The pinned SDK builds can't be read from ${path}.`), r.stdout);
  }
});

test('the pin list names both packages draw-ci.sh installs, and both caches follow it', () => {
  const lines = readFileSync(join(here, '..', 'sdk-pins.txt'), 'utf8').split('\n').filter((l) => l && !l.startsWith('#')).map((l) => l.split(' '));
  assert.deepEqual(lines.map((l) => l[0]), ['emulator', IMAGE]);
  for (const [, revision, archive, sha] of lines) {
    assert.match(revision, /^[0-9.]+$/);
    assert.match(archive, /linux[^/]*\.zip$/);
    assert.match(sha, /^[0-9a-f]{64}$/);
  }
  assert.ok(GLOBAL_INPUTS.includes('tools/vitro-parity/sdk-pins.txt'));
  const keys = readFileSync(join(here, '../../../.github/workflows/pr.yml'), 'utf8').match(/key: vitro-parity-sdk-.*/g);
  assert.equal(keys.length, 2);
  for (const k of keys) assert.match(k, /hashFiles\('tools\/vitro-parity\/sdk-install\.sh', 'tools\/vitro-parity\/sdk-pins\.txt'\)/);
});

test('draw-ci.sh takes packages already on the machine only at their pinned revisions (#4113)', (t) => {
  const sdk = fakeSdk({ revisions: ['38.1.2', '8'] });
  t.after(sdk.done);
  writeFileSync(join(sdk.root, 'no-pins'), '');
  assert.equal(sdk.run({ SDK_PINS: join(sdk.root, 'no-pins') }).status, 0, 'both packages are there');
  const env = pinned(sdk.root);
  // The script stops at its next command, so nothing boots.
  writeFileSync(join(sdk.root, 'avdmanager'), '#!/usr/bin/env bash\nexit 7\n');
  chmodSync(join(sdk.root, 'avdmanager'), 0o755);
  const draw = () => spawnSync('bash', ['tools/vitro-parity/draw-ci.sh', '0'], {
    cwd: join(here, '../../..'),
    encoding: 'utf8',
    env: { ...process.env, ...env, PATH: `${sdk.root}:${process.env.PATH}`, ANDROID_HOME: sdk.root, RUNNER_TEMP: sdk.root, SDKMANAGER: join(sdk.root, 'sdkmanager'), SDK_INSTALL_DELAY: '0',
      GITHUB_ACTIONS: 'true', EMULATOR_PORT: '5554', ANDROID_SERIAL: 'emulator-5554' },
  });
  const first = draw();
  assert.equal(first.status, 7, first.stdout + first.stderr);
  assert.match(first.stdout, /emulator is 38\.1\.2, not the pinned 37\.3\.10/);
  assert.ok(existsSync(join(sdk.root, 'emulator', 'pinned')));
  const installs = sdk.count();
  const second = draw();
  assert.equal(second.status, 7, second.stdout + second.stderr);
  assert.match(second.stdout, /already here, at their pinned revisions/);
  assert.equal(sdk.count(), installs, 'nothing is installed again');
});

test('draw-ci.sh installs its SDK packages through sdk-install.sh and calls sdkmanager nowhere else', () => {
  const draw = readFileSync(DRAW, 'utf8');
  assert.match(draw, /^ *bash tools\/vitro-parity\/sdk-install\.sh emulator "\$image"$/m);
  const lines = draw.split('\n').filter((l) => !l.trimStart().startsWith('#'));
  assert.deepEqual(lines.filter((l) => /\bsdkmanager\b/.test(l)), []);
  // The boot wait still fails once, with no loop of its own around the emulator start.
  assert.match(draw, /::error::Parity emulator exited or did not boot within/);
  assert.doesNotMatch(draw, /sdk-install\.sh[^\n]*(emulator\[@\]|device\.mjs)/);
});
