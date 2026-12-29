import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { start } from './raw.mjs';
import { JSDOM } from 'jsdom';
import { installs } from '../public/install-trends.mjs';
import { androidMajor, firmwareBuild, timeBucket, usbVersion, versionLabel } from '../public/install-stats.mjs';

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
const measured = { result: 'success', frame: 'sonoff-nspanel-pro-gen2', firmware: '4.10.0', duration: 2 };
const failure = {
  result: 'failure',
  frame: 'sonoff-nspanel-pro-gen2',
  phase: 'backup',
  reason: 'bootTail',
  last: 'restored',
};

test('filtering by build updates completed and stopped counts and resets on a frame change', (t) => {
  const { window } = new JSDOM('<main></main>');
  const { document } = window;
  Object.assign(globalThis, { document, Option: window.Option });
  t.after(() => {
    delete globalThis.document;
    delete globalThis.Option;
    window.close();
  });
  const main = document.querySelector('main');
  installs(main, {
    rows: [
      { ...measured, count: 6 },
      { ...measured, firmware: '4.7.0', count: 5 },
      { ...failure, firmware: '4.10.0', count: 3 },
      { result: 'success', frame: 'generic-android', android: 13, duration: 1, count: 4 },
    ],
    weeks: [],
    from: 0,
  });
  const [frame, version] = main.querySelectorAll('select');
  const results = main.querySelector('.results');
  assert.ok(version.hidden);
  frame.value = measured.frame;
  frame.dispatchEvent(new window.Event('change'));
  version.value = 'Build 4.10.0';
  version.dispatchEvent(new window.Event('change'));
  assert.match(results.textContent, /Completed · 6/);
  assert.match(results.textContent, /Stopped · 3/);
  assert.doesNotMatch(results.textContent, /4\.7\.0/);
  frame.value = 'generic-android';
  frame.dispatchEvent(new window.Event('change'));
  assert.equal(version.value, '');
  assert.match(results.textContent, /Android 13/);
});

test('only recognized build labels, a generic Android major and a coarse interval can leave Kiln', () => {
  for (const [frame, raw, expected] of [
    [measured.frame, 'ns_relay_4.10.0', '4.10.0'],
    ['sonoff-nspanel-pro-120', 'NSPanel120P_3.7.0', '3.7.0'],
    ['aqara-s1-plus', '4.5.80', '4.5.80'],
    ['aqara-s1-plus', 'example-user 10 QP1A.191105.004 release-keys', 'QP1A.191105.004'],
    ['shelly-wall-display-xl', 'vBlake.7a04f24', 'vBlake.7a04f24'],
    ['shelly-wall-display-x1i', 'vCally.8f774e3', 'vCally.8f774e3'],
    ['shelly-wall-display-x2i', 'vJenna.7e9d5e6', 'vJenna.7e9d5e6'],
    ['dahua-vth5341g', 'V4.400.0000003.0.R.20210721', 'V4.400.0000003.0.R.20210721'],
  ])
    assert.equal(firmwareBuild(frame, raw), expected);
  assert.equal(firmwareBuild('generic-android', '4.10.0'), undefined);
  assert.equal(versionLabel({ frame: 'generic-android', android: 14 }), 'Android 14');
  assert.equal(versionLabel(measured), 'Build 4.10.0');
  assert.equal(versionLabel(failure), 'Build unknown');
  const device = { release: '15', fingerprint: 'sample/product/board:15/AP3A.240905.015/extra:user/release-keys' };
  assert.deepEqual(usbVersion('generic-android', device), { android: 15 });
  assert.deepEqual(usbVersion('apolosign-calendar', device), { firmware: 'AP3A.240905.015' });
  assert.deepEqual(usbVersion('apolosign-calendar', { ...device, fingerprint: 'unknown' }), {});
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
    { excerpt: { reviewed: true, text: 'Read interrupted' } },
    { reportId: 'example' },
    { time: 12 },
    { ip: '192.0.2.1' },
    { frame: 'unknown' },
    { duration: 7 },
    { android: '11' },
    { android: 99 },
    { android: 11 },
    { firmware: 'vCally.8f774e3' },
    { firmware: 'ns_relay_4.10.0' },
    { firmware: '4.10.0-extra' },
    { firmware: '192.0.2.1' },
    { firmware: 'example/product/board:11/RQ1A.211101.001/1:user/release-keys' },
    { firmware: null },
    { frame: 'generic-android', firmware: '4.10.0' },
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
test('single observations appear immediately in both views without a minimum threshold', async () => {
  for (const row of [measured, failure]) assert.equal((await post(row)).status, 204);
  const initial = await summary();
  assert.deepEqual(initial.rows, [
    { ...failure, count: 1 },
    { ...measured, count: 1 },
  ]);
  assert.equal(initial.weeks.length, 2);
  assert.equal(
    initial.weeks.reduce((n, r) => n + r.count, 0),
    2,
  );
  for (const row of [measured, measured, failure, failure, failure]) assert.equal((await post(row)).status, 204);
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
test('each version is counted separately starting from one, including on failures', async () => {
  const generic = { result: 'success', frame: 'generic-android', android: 14, duration: 3 };
  const next = { ...failure, firmware: '4.10.0' };
  for (const outcome of [generic, next]) {
    const matches = (entry) =>
      entry.frame === outcome.frame && entry.result === outcome.result && entry.firmware === outcome.firmware;
    assert.equal((await post(outcome)).status, 204);
    assert.deepEqual((await summary()).rows.find(matches), { ...outcome, count: 1 });
    assert.equal((await post(outcome)).status, 204);
    assert.deepEqual((await summary()).rows.find(matches), { ...outcome, count: 2 });
  }
});
test('accepts refined USB and app install failure reasons', async () => {
  for (const [phase, reason, last] of [
    ['connect', 'wrongFrame', 'connected'],
    ['connect', 'unsupportedDevice', 'connected'],
    ['connect', 'deviceCheck', 'connected'],
    ['setup', 'home', 'installed'],
    ['setup', 'prefs', 'installed'],
  ]) {
    const row = { result: 'failure', frame: 'generic-android', android: 13, phase, reason, last };
    assert.equal((await post(row)).status, 204);
    assert.deepEqual(
      (await summary()).rows.find((entry) => entry.reason === reason),
      { ...row, count: 1 },
    );
  }
});
