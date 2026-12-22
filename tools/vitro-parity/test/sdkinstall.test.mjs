/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = fileURLToPath(new URL('.', import.meta.url));
const SCRIPT = join(here, '..', 'sdk-install.sh');
const DRAW = join(here, '..', 'draw-ci.sh');
const IMAGE = 'system-images;android-29;default;x86_64';

/**
 * A fake sdkmanager in a fresh SDK root: its first [failures] installs exit 1 (a truncated download), the next
 * [hollow] exit 0 without writing their packages, and the rest install every package (its package.xml).
 */
function fakeSdk({ failures = 0, hollow = 0 } = {}) {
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

test('draw-ci.sh installs its SDK packages through sdk-install.sh and calls sdkmanager nowhere else', () => {
  const draw = readFileSync(DRAW, 'utf8');
  assert.match(draw, /^ *bash tools\/vitro-parity\/sdk-install\.sh emulator "\$image"$/m);
  const lines = draw.split('\n').filter((l) => !l.trimStart().startsWith('#'));
  assert.deepEqual(lines.filter((l) => /\bsdkmanager\b/.test(l)), []);
  // The boot wait still fails once, with no loop of its own around the emulator start.
  assert.match(draw, /::error::Parity emulator exited or did not boot within/);
  assert.doesNotMatch(draw, /sdk-install\.sh[^\n]*(emulator\[@\]|device\.mjs)/);
});
