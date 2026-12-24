// lib/runfiles.mjs (#2945): what a shard leaves in the output folder as it starts.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { finishRunFiles, planName, startRunFiles, summaryName } from '../lib/runfiles.mjs';

const folder = (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'runfiles-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
};

test('a starting shard drops its own earlier summary and plan, keeps its count\'s other shards\', drops other counts\'', (t) => {
  const out = folder(t);
  for (const f of ['run-2-of-2.json', 'plan-2-of-2.json', 'run-1-of-2.json', 'plan-1-of-2.json', 'run-1-of-3.json', 'plan-3-of-3.json', 'logcat-2-of-2.txt']) {
    writeFileSync(join(out, f), '{"screenMs":{"b001":1}}');
  }
  mkdirSync(join(out, 'b001'));
  startRunFiles(out, 2, 2, ['b001', 'b002'], ['tile']);
  assert.deepEqual(readdirSync(out).sort(), ['b001', 'logcat-2-of-2.txt', 'plan-1-of-2.json', 'plan-2-of-2.json', 'run-1-of-2.json']);
  assert.deepEqual(JSON.parse(readFileSync(join(out, 'plan-2-of-2.json'), 'utf8')), { shard: '2/2', screens: ['b001', 'b002'], cases: ['tile'] });
});

test('a shard with nothing to draw still writes its plan, with no screens', (t) => {
  const out = join(folder(t), 'new');
  startRunFiles(out, 0, 1, []);
  assert.deepEqual(JSON.parse(readFileSync(join(out, planName(0, 1)), 'utf8')), { shard: '0/1', screens: [], cases: [] });
  assert.equal(summaryName(0, 1), 'run-0-of-1.json');
});

test('a finished shard writes its summary beside its plan', (t) => {
  const out = folder(t);
  startRunFiles(out, 1, 2, ['b001']);
  finishRunFiles(out, 1, 2, { screens: 1, screenMs: { b001: 12 } });
  assert.deepEqual(readdirSync(out).sort(), ['plan-1-of-2.json', 'run-1-of-2.json']);
  assert.deepEqual(JSON.parse(readFileSync(join(out, 'run-1-of-2.json'), 'utf8')), { screens: 1, screenMs: { b001: 12 } });
});
