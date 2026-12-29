import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { start } from './raw.mjs';
import { androidMajor, timeBucket } from '../public/install-stats.mjs';

const worker = await start();
after(() => worker.mf.dispose());
const endpoint = worker.origin + '/kiln-stats';
const post = (body, extra = {}) =>
  fetch(endpoint, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', origin: 'http://127.0.0.1:5174', ...extra },
    body: JSON.stringify(body),
  });
const summary = async () => {
  const r = await fetch(endpoint, { headers: { 'X-Gather': 'inbox' } });
  assert.equal(r.status, 200);
  return r.json();
};
const measured = { result: 'success', frame: 'sonoff-nspanel-pro-gen2', android: 11, duration: 2 };
const failure = {
  result: 'failure',
  frame: 'sonoff-nspanel-pro-gen2',
  phase: 'backup',
  reason: 'bootTail',
  last: 'restored',
};

test('only an OS major and coarse interval can leave Kiln', () => {
  assert.equal(androidMajor('11.0.2'), 11);
  for (const s of ['11-based', 'unknown', 'Q-build', '11-private', '100', '11.0.0.2', null])
    assert.equal(androidMajor(s), 0);
  assert.deepEqual(
    [0, 60, 180, 300, 600, 1200, 4800].map((x) => timeBucket(x * 1000)),
    [0, 1, 2, 3, 4, 5, 5],
  );
});
test('refuses identifiers, logs, invalid dimensions, credentials and unrelated origins', async () => {
  for (const extra of [
    { log: 'free text' },
    { reportId: 'example' },
    { time: 12 },
    { ip: '192.0.2.1' },
    { frame: 'unknown' },
    { duration: 7 },
    { android: '11' },
    { android: 99 },
  ])
    assert.equal((await post({ ...measured, ...extra })).status, 400);
  for (const extra of [
    { last: 'secret' },
    { phase: 'private' },
    { reason: 'other text' },
    { device: 'unknown' },
    { android: 11 },
  ])
    assert.equal((await post({ ...failure, ...extra })).status, 400);
  for (const headers of [
    { origin: 'https://example.invalid' },
    { Authorization: 'not-valid' },
    { Cookie: 'example=1' },
    { Referer: 'https://example.invalid' },
  ])
    assert.equal((await post(measured, headers)).status, 403);
  assert.equal((await fetch(endpoint)).status, 401);
  assert.equal(
    (await fetch(endpoint, { headers: { origin: 'http://127.0.0.1:5174', 'X-Gather': 'inbox' } })).status,
    401,
  );
  assert.deepEqual((await summary()).rows, []);
});
test('only aggregate groups with three or more observations appear in either view', async () => {
  for (const row of [measured, measured, failure]) assert.equal((await post(row)).status, 204);
  const sparse = await summary();
  assert.deepEqual(sparse.rows, []);
  assert.deepEqual(sparse.weeks, []);
  for (const row of [measured, failure, failure, failure]) assert.equal((await post(row)).status, 204);
  const counts = await summary();
  assert.deepEqual(counts.rows, [
    { ...failure, count: 4 },
    { ...measured, count: 3 },
  ]);
  assert.equal(counts.weeks.length, 2);
  assert.equal(
    counts.weeks.reduce((n, r) => n + r.count, 0),
    7,
  );
  const inbox = await fetch(worker.origin + '/kiln-reports', { headers: { 'X-Gather': 'inbox' } });
  assert.deepEqual(await inbox.json(), []);
});
