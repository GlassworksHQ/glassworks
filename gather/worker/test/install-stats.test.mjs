import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { start } from './raw.mjs';
import { JSDOM } from 'jsdom';
import { installs } from '../public/install-trends.mjs';
import {
  androidMajor,
  firmwareBuild,
  firmwareFromPackage,
  firmwareFromVendorProp,
  osBuild,
  timeBucket,
  kilnBuildTime,
  usbVersion,
  validOutcome,
  versionLabel,
} from '../public/install-stats.mjs';
import { chance, counts, fewest, frameInstalls, jump } from '../public/install-tries.mjs';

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

const week = 7 * 86400_000;
const names = { 'sonoff-nspanel-pro-gen2': 'SONOFF NSPanel Pro (Gen 2)', 'generic-android': 'Generic Android' };
function page(t, data, chosen) {
  const { window } = new JSDOM('');
  const { document } = window;
  Object.assign(globalThis, { document, Option: window.Option });
  t.after(() => {
    delete globalThis.document;
    delete globalThis.Option;
    window.close();
  });
  const main = document.body;
  installs(main, { weeks: [], from: 0, names, ...data }, chosen);
  const [frame, version] = main.querySelectorAll('select');
  return {
    main,
    frame,
    version,
    choose(select, value) {
      select.value = value;
      select.dispatchEvent(new window.Event('change'));
    },
    stats: () => [...main.querySelectorAll('.stat')].map((item) => [...item.children].map((x) => x.textContent)),
    text: (selector) => [...main.querySelectorAll(selector)].map((item) => item.textContent),
    weeks: () => [...main.querySelectorAll('.week')].map((item) => item.getAttribute('aria-label')),
  };
}
const android = { result: 'success', frame: 'generic-android', android: 13, duration: 1 };
const mixed = {
  rows: [
    { ...measured, count: 6 },
    { ...measured, firmware: '4.7.0', duration: 4, count: 5 },
    { ...android, count: 4 },
    { ...failure, firmware: '4.10.0', count: 3 },
  ],
  weeks: [
    { week: 0, ...measured, count: 6 },
    { week: 2 * week, ...measured, firmware: '4.7.0', count: 5 },
    { week: 3 * week, ...android, count: 4 },
    { week: 3 * week, ...failure, firmware: '4.10.0', count: 3 },
  ],
};

test('the summary, trend and breakdown all follow the frame and version filters', (t) => {
  const ui = page(t, mixed);
  const clear = [...ui.main.querySelectorAll('button')].find((b) => b.textContent === 'Clear filters');
  assert.ok(ui.version.closest('label').hidden);
  assert.ok(clear.hidden);
  assert.deepEqual(
    ui.stats().map(([label, value]) => [label, value]),
    [
      ['Results', '18'],
      ['Tries that finished', '83%'],
      ['Most common stop', 'Unexpected boot data'],
      ['Frames', '2'],
    ],
  );
  assert.deepEqual(ui.weeks(), [
    'Week of Jan 1: 6 completed, 0 stopped',
    'Week of Jan 8: 0 completed, 0 stopped',
    'Week of Jan 15: 5 completed, 0 stopped',
    'Week of Jan 22, so far: 4 completed, 3 stopped',
  ]);

  ui.choose(ui.frame, measured.frame);
  assert.ok(!ui.version.closest('label').hidden);
  assert.ok(!clear.hidden);
  assert.deepEqual([...ui.version.options].map((o) => o.text), ['All versions', 'FW 4.7.0', 'FW 4.10.0']);
  assert.deepEqual(ui.stats()[3], ['Versions', '2', 'Most results: FW 4.10.0']);
  assert.equal(ui.weeks()[3], 'Week of Jan 22, so far: 0 completed, 3 stopped');

  ui.choose(ui.version, 'FW 4.10.0');
  assert.deepEqual(ui.text('.outcome h4'), ['Stopped3', 'Completed6']);
  assert.equal(ui.stats()[1][1], '67%');
  assert.equal(ui.weeks()[2], 'Week of Jan 15: 0 completed, 0 stopped');
  assert.doesNotMatch(ui.main.querySelector('.results').textContent, /4\.7\.0/);
  assert.match(ui.text('[role=status]')[0], /^9 results since Jan 1/);

  ui.choose(ui.frame, 'generic-android');
  assert.equal(ui.version.value, '');
  assert.match(ui.text('.outcomes')[0], /Android 13/);
  assert.deepEqual(ui.stats()[2], ['Most common stop', 'None', 'Nothing stopped in this period']);

  clear.click();
  assert.equal(ui.frame.value, '');
  assert.equal(ui.stats()[0][1], '18');
  assert.ok(ui.version.closest('label').hidden);
});

test('a refresh keeps valid filters and drops ones the new counts no longer have', (t) => {
  const chosen = { frame: measured.frame, version: 'FW 4.7.0' };
  const kept = page(t, mixed, chosen);
  assert.equal(kept.frame.value, measured.frame);
  assert.equal(kept.version.value, 'FW 4.7.0');
  assert.equal(kept.stats()[0][1], '5');
  installs(kept.main, { ...mixed, names, from: 0, rows: [{ ...measured, count: 1 }] }, chosen);
  assert.deepEqual(chosen, { frame: measured.frame, version: '' });
  installs(kept.main, { ...mixed, names, from: 0, rows: [{ ...android, count: 1 }] }, chosen);
  assert.deepEqual(chosen, { frame: '', version: '' });
});

test('frames use their names, fall back to the id and never become markup', (t) => {
  const odd = String.fromCodePoint(60) + 'img src=x' + String.fromCodePoint(62);
  const rows = [
    { ...measured, count: 2 },
    { ...failure, frame: 'constructor', count: 1 },
    { ...android, count: 1 },
  ];
  const ui = page(t, { rows, names: { ...names, 'generic-android': odd } });
  // The frame with the most stopped installs is first, even with fewer results.
  assert.deepEqual(ui.text('h3'), ['constructor', names[measured.frame], odd]);
  assert.equal(ui.main.querySelectorAll('img').length, 0);
});

test('the same stop on two versions is one entry, with its step, reason and last milestone', (t) => {
  const stop = { result: 'failure', frame: measured.frame, phase: 'app', reason: 'apkInstall', last: 'copied' };
  const ui = page(t, {
    rows: [
      { ...stop, firmware: '4.10.0', count: 3 },
      { ...stop, firmware: '4.7.0', count: 1 },
      { ...stop, last: 'none', count: 1 },
    ],
  });
  const [first, second] = ui.main.querySelectorAll('.outcomes li');
  assert.deepEqual(
    [...first.children].map((x) => x.textContent),
    ['4', 'Install appApp installation', 'Last milestone: App copied', 'FW 4.10.0 (3) · FW 4.7.0 (1)'],
  );
  assert.deepEqual([...second.children].slice(2).map((x) => x.textContent), ['No confirmed milestone', 'Version unknown']);
  assert.deepEqual(ui.stats()[1].slice(1), ['0%', '0 of 5 tries finished', '']);
  assert.match(ui.text('.panel')[1], /No completed installs to time yet/);
  assert.match(ui.text('.outcome')[1], /No completed installs yet/);
});

test('durations show every range, the median and the spread of each version', (t) => {
  const ui = page(t, mixed);
  assert.deepEqual(ui.text('.times dd'), ['0', '4', '6', '0', '5', '0']);
  assert.match(ui.text('.panel')[1], /Median 3–5 min/);
  const spreads = [...ui.main.querySelectorAll('.spread')].map((x) => x.getAttribute('aria-label'));
  assert.deepEqual(spreads, ['3–5 min: 6', '10–20 min: 5', '1–3 min: 4']);
});

test('sparse, large and lopsided counts stay readable', (t) => {
  const bars = (ui) => [...ui.main.querySelectorAll('.column i')].map((x) => Number(x.style.getPropertyValue('--part')));
  const one = page(t, { rows: [{ ...measured, count: 1 }], weeks: [{ week: 3 * week, ...measured, count: 1 }] });
  // One result doesn't fill the chart, and the other weeks say so.
  assert.deepEqual(bars(one), [0.2]);
  assert.deepEqual(one.text('.plot'), ['No results', 'No results', 'No results', '10']);
  assert.match(one.text('[role=status]')[0], /^1 result since/);

  const stop = { ...failure, count: 1 };
  const many = page(t, {
    rows: [{ ...measured, count: 25_000 }, stop],
    weeks: [
      { week: 0, ...measured, count: 25_000 },
      { week: 0, ...stop },
    ],
  });
  assert.deepEqual(many.text('.plot')[0], '25K1');
  assert.match(many.weeks()[0], /25,000 completed, 1 stopped/);
  assert.deepEqual(many.stats()[1].slice(1, 3), ['99%', '25,000 of 25,001 tries finished']);
});

test('no results at all shows one message and no filters', (t) => {
  const ui = page(t, { rows: [] });
  assert.match(ui.main.textContent, /No results in the last four weeks/);
  assert.equal(ui.main.querySelectorAll('select, .chart, .stat').length, 0);
});

test('only recognized build labels, a generic Android major and a coarse interval can leave Kiln', () => {
  for (const [frame, raw, expected] of [
    [measured.frame, 'ns_relay_4.10.0', '4.10.0'],
    ['sonoff-nspanel-pro-120', 'NSPanel120P_3.7.0', '3.7.0'],
    ['aqara-s1-plus', '4.5.80', '4.5.80'],
    ['aqara-s1-plus', '4.5.80_0016.0017', '4.5.80_0016.0017'],
    ['aqara-s1-plus', 'eng.public.20261028.164315', 'eng.public.20261028.164315'],
    ['aqara-s1-plus', 'example-user 10 QP1A.191105.004 release-keys', 'QP1A.191105.004'],
    ['shelly-wall-display-xl', 'vBlake.7a04f24', 'vBlake.7a04f24'],
    ['shelly-wall-display-x1i', 'vCally.8f774e3', 'vCally.8f774e3'],
    ['shelly-wall-display-x2i', 'vJenna.7e9d5e6', 'vJenna.7e9d5e6'],
    ['shelly-wall-display-x2i', '2.7.4-b7b6bc07', '2.7.4'],
    ['dahua-vth5341g', 'V4.400.0000003.0.R.20210721', 'V4.400.0000003.0.R.20210721'],
  ])
    assert.equal(firmwareBuild(frame, raw), expected);
  assert.equal(firmwareBuild('generic-android', '4.10.0'), undefined);
  assert.equal(osBuild('aqara-s1-plus', 'eng.public.20261028.164315'), 'eng.public.20261028.164315');
  assert.equal(osBuild('generic-android', 'QP1A.191105.004'), undefined);
  assert.equal(firmwareFromPackage('shelly-wall-display-x2i', '    versionName=2.7.4-b7b6bc07\n'), '2.7.4');
  assert.equal(firmwareFromPackage('shelly-wall-display-xl', '    versionName=2.8.6\n'), '2.8.6');
  assert.equal(
    firmwareFromVendorProp('aqara-s1-plus', 'ro.sys.fw_ver=4.5.80\nro.sys.build_num=0016\nzb_ver=0017\n'),
    '4.5.80_0016.0017',
  );
  assert.equal(firmwareFromVendorProp('aqara-s1-plus', 'ro.sys.fw_ver=4.5.80\nro.sys.build_num=bad\n'), '4.5.80');
  assert.equal(firmwareFromVendorProp('aqara-s1-plus', 'ro.sys.fw_ver=unknown\n'), undefined);
  assert.equal(versionLabel({ frame: 'generic-android', android: 14 }), 'Android 14');
  assert.equal(versionLabel(measured), 'FW 4.10.0');
  assert.equal(
    versionLabel({ frame: 'shelly-wall-display-x2i', firmware: '2.7.4', build: 'vJenna.7e9d5e6' }),
    'FW 2.7.4 · Build vJenna.7e9d5e6',
  );
  assert.equal(versionLabel({ frame: 'shelly-wall-display-x2i', firmware: 'vJenna.7e9d5e6' }), 'Build vJenna.7e9d5e6');
  assert.equal(versionLabel({ frame: 'aqara-s1-plus', build: 'eng.public.20261028.164315' }), 'Build eng.public.20261028.164315');
  assert.equal(versionLabel(failure), 'Version unknown');
  const device = { release: '15', fingerprint: 'sample/product/board:15/AP3A.240905.015/extra:user/release-keys' };
  assert.deepEqual(usbVersion('generic-android', device), { android: 15 });
  assert.deepEqual(usbVersion('apolosign-calendar', device), { build: 'AP3A.240905.015' });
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
    { build: 'not-a-build' },
    { build: 'vCally.8f774e3' },
    { build: '4.10.0' },
    { frame: 'generic-android', firmware: '4.10.0' },
    { frame: 'generic-android', build: 'RD2A.211001.002' },
    { frame: 'aqara-s1-plus', firmware: 'QP1A.191105.004', build: 'QP1A.191105.004' },
  ])
    assert.equal((await post({ ...measured, ...extra })).status, 400);
  for (const extra of [
    { last: 'secret' },
    { phase: 'private' },
    { reason: 42 },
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
  const { from, names } = initial;
  assert.deepEqual(initial.weeks, [
    { week: from + 3 * week, result: 'failure', frame: failure.frame, firmware: null, build: null, android: null, count: 1 },
    { week: from + 3 * week, result: 'success', frame: measured.frame, firmware: '4.10.0', build: null, android: null, count: 1 },
  ]);
  assert.deepEqual(names, { [measured.frame]: 'SONOFF NSPanel Pro (Gen 2)' });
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
  // Weekly rows name the version/build but never the reason, step or duration, and nothing finer than a week.
  for (const row of counts.weeks)
    assert.deepEqual(Object.keys(row), ['week', 'result', 'frame', 'firmware', 'build', 'android', 'count']);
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
test('stores both firmware and build together for dedicated panels', async () => {
  for (const row of [
    { result: 'success', frame: 'shelly-wall-display-x2i', firmware: '2.7.4', build: 'vJenna.7e9d5e6', duration: 1 },
    { result: 'success', frame: 'aqara-s1-plus', firmware: '4.5.80_0016.0017', build: 'eng.public.20261028.164315', duration: 2 },
  ]) {
    assert.equal((await post(row)).status, 204);
    assert.deepEqual(
      (await summary()).rows.find((entry) => entry.frame === row.frame && entry.build === row.build),
      { ...row, count: 1 },
    );
  }
});
test('accepts refined USB, boot, image and app install failure reasons', async () => {
  for (const [phase, reason, last] of [
    ['connect', 'wrongFrame', 'connected'],
    ['connect', 'unsupportedDevice', 'connected'],
    ['connect', 'deviceCheck', 'connected'],
    ['boot', 'usbDenied', 'connected'],
    ['boot', 'usbClaimed', 'connected'],
    ['boot', 'usbNotPicked', 'connected'],
    ['boot', 'usbLost', 'connected'],
    ['boot', 'secureBoot', 'connected'],
    ['boot', 'loaderCheck', 'connected'],
    ['boot', 'loaderStart', 'connected'],
    ['boot', 'loaderReconnect', 'connected'],
    ['connect', 'stillAndroid', 'connected'],
    ['boot', 'maskrom', 'connected'],
    ['boot', 'maskromSilent', 'connected'],
    ['boot', 'maskromGarbled', 'connected'],
    ['boot', 'maskromRefused', 'connected'],
    ['boot', 'maskromLost', 'connected'],
    ['boot', 'usbSilent', 'connected'],
    ['boot', 'usbGarbled', 'connected'],
    ['boot', 'loaderRefused', 'connected'],
    ['boot', 'browserKey', 'connected'],
    ['boot', 'wrongPanel', 'connected'],
    ['startup', 'adbAuth', 'written'],
    ['app', 'apkConflict', 'copied'],
    ['app', 'apkRestricted', 'copied'],
    ['app', 'storageFull', 'copied'],
    ['setup', 'home', 'installed'],
    ['setup', 'prefs', 'installed'],
    ['setup', 'appUnreachable', 'android'],
    ['setup', 'wifiSetup', 'android'],
    ['patch', 'bundleLost', 'connected'],
  ]) {
    const row = { result: 'failure', frame: 'generic-android', android: 13, phase, reason, last };
    assert.equal((await post(row)).status, 204);
    assert.deepEqual(
      (await summary()).rows.find((entry) => entry.reason === reason),
      { ...row, count: 1 },
    );
  }
});
test('counts anonymous APK download clicks and renders them without affecting completion rate', async (t) => {
  const dl64 = { result: 'download', frame: 'generic-android', apkLine: 'generic', abi: 'arm64-v8a', android: 14 };
  const dl32 = { result: 'download', frame: 'generic-android', apkLine: 'legacy', abi: 'armeabi-v7a' };
  assert.equal((await post(dl64)).status, 204);
  assert.equal((await post(dl64)).status, 204);
  assert.equal((await post(dl32)).status, 204);
  assert.equal((await post({ ...dl64, apkLine: 'unknown' })).status, 400);
  assert.equal((await post({ ...dl64, abi: 'x86_64' })).status, 400);
  const data = await summary();
  assert.deepEqual(
    data.rows.find((entry) => entry.result === 'download' && entry.abi === 'arm64-v8a'),
    { ...dl64, count: 2 },
  );
  const ui = page(t, {
    rows: [
      { ...android, count: 2 },
      { ...dl64, count: 5 },
      { ...dl32, count: 1 },
    ],
    weeks: [
      { week: 3 * week, ...android, count: 2 },
      { week: 3 * week, result: 'download', frame: 'generic-android', android: 14, count: 5 },
      { week: 3 * week, result: 'download', frame: 'generic-android', count: 1 },
    ],
  });
  assert.deepEqual(
    ui.stats().map(([label, value]) => [label, value]),
    [
      ['Results', '2'],
      ['Tries that finished', 'Too few'],
      ['Most common stop', 'None'],
      ['APK downloads', '6'],
      ['Frames', '1'],
    ],
  );
  assert.match(ui.weeks()[3], /2 completed, 0 stopped, 6 APK downloads/);
  assert.match(ui.text('[role=status]')[0], /^2 results · 6 APK downloads since/);
  assert.deepEqual(ui.text('.outcome h4'), ['Stopped0', 'Completed2', 'APK downloads6']);
  assert.match(ui.main.textContent, /Android 8\+ · 64-bit/);
  assert.match(ui.main.textContent, /Android 6–7 · 32-bit/);

  const onlyDownloads = page(t, { rows: [{ ...dl64, count: 3 }], weeks: [{ week: 3 * week, ...dl64, count: 3 }] });
  assert.equal(onlyDownloads.stats()[1][1], '—');
  assert.match(onlyDownloads.text('[role=status]')[0], /^3 APK downloads since/);
  assert.match(onlyDownloads.main.textContent, /3 APK downloads/);
});
test('tracks abandoned installs separately from errors without penalizing completion rate', async (t) => {
  const pickerCancel = {
    result: 'abandoned',
    frame: 'sonoff-nspanel-pro-gen2',
    phase: 'boot',
    reason: 'usbNotPicked',
    last: 'connected',
  };
  const tabClosed = {
    result: 'abandoned',
    frame: 'sonoff-nspanel-pro-gen2',
    phase: 'app',
    reason: 'tabClosed',
    last: 'android',
  };
  assert.equal((await post(pickerCancel)).status, 204);
  assert.equal((await post(tabClosed)).status, 204);
  assert.equal((await post({ ...pickerCancel, reason: 'usbLost' })).status, 400);
  const data = await summary();
  assert.deepEqual(
    data.rows.find((entry) => entry.result === 'abandoned' && entry.reason === 'usbNotPicked'),
    { ...pickerCancel, count: 1 },
  );

  const ui = page(t, {
    rows: [
      { ...measured, count: 8 },
      { ...failure, count: 2 },
      { ...pickerCancel, count: 3 },
      { ...tabClosed, count: 1 },
    ],
    weeks: [
      { week: 3 * week, ...measured, count: 8 },
      { week: 3 * week, ...failure, count: 2 },
      { week: 3 * week, result: 'abandoned', frame: measured.frame, count: 4 },
    ],
  });
  assert.deepEqual(
    ui.stats().map(([label, value]) => [label, value]),
    [
      ['Results', '14'],
      ['Tries that finished', '80%'],
      ['Most common stop', 'Unexpected boot data'],
      ['Abandoned', '4'],
      ['Frames', '1'],
    ],
  );
  assert.match(ui.stats()[1][2], /8 of 10 tries finished \(excl\. 4 abandoned\)/);
  assert.match(ui.weeks()[3], /8 completed, 2 stopped, 4 abandoned/);
  assert.deepEqual(ui.text('.outcome h4'), ['Stopped2', 'Completed8', 'Abandoned4']);
  assert.match(ui.main.textContent, /Start installerDevice picker canceled/);
  assert.match(ui.main.textContent, /Install appTab closed or navigated away/);
});

// ---- installs, not results: tries, Kiln's build and the computer's system ------------------------------------------
const xl = 'shelly-wall-display-xl';
const stamp = (ms) => new Date(ms).toISOString().replace(/\D/g, '').slice(0, 12);
const buildAt = (ms, commit = 'a82de72') => stamp(ms) + '-' + commit;
const recent = buildAt(Date.now() - 86400_000);
const stopped = { result: 'failure', frame: xl, phase: 'boot', reason: 'usbSilent', last: 'connected', step: 'read' };
const done = { result: 'success', frame: xl, firmware: '2.8.6', duration: 2 };
const of = async (frame) => (await summary()).installs.find((x) => x.frame === frame);

test('takes the new fields only from their lists, and an older Kiln without them as before', async () => {
  const frames = { [xl]: [], 'generic-android': [] };
  const all = { ...stopped, try: 2, kiln: recent, system: 'windows' };
  assert.ok(validOutcome(all, frames));
  for (const key of ['try', 'kiln', 'system', 'step']) {
    const { [key]: _, ...without } = all;
    assert.ok(validOutcome(without, frames), key);
  }
  for (const extra of [
    { try: 0 }, { try: 5 }, { try: '1' }, { try: null },
    { system: 'Windows' }, { system: 'Windows 11' }, { system: 'constructor' }, { system: null },
    { step: 'reading' }, { step: 'toString' }, { step: null },
    { kiln: 'c52a8e6' }, { kiln: '20261230-c52a8e6' }, { kiln: '202613301942-c52a8e6' }, { kiln: '202602301942-c52a8e6' },
    { kiln: '202612301942-C52A8E6' }, { kiln: '202612301942-c52a8e6d' }, { kiln: null },
    { tries: 2 }, { browser: 'Chrome 154' }, { userAgent: 'Mozilla/5.0' }, { error: 'USB read timed out' },
  ])
    assert.equal((await post({ ...all, ...extra })).status, 400, JSON.stringify(extra));
  // a success has no step it stopped at, a closed list is no try, and a download says none of this
  assert.equal((await post({ ...done, step: 'read' })).status, 400);
  const closed = { result: 'abandoned', frame: xl, phase: 'connect', reason: 'usbNotPicked', last: 'none', step: 'pick' };
  assert.equal((await post({ ...closed, try: 1 })).status, 400);
  const download = { result: 'download', frame: 'generic-android', apkLine: 'generic', abi: 'arm64-v8a' };
  assert.ok(validOutcome(download, frames));
  for (const extra of [{ kiln: recent }, { try: 1 }, { system: 'linux' }, { step: 'pick' }]) assert.equal((await post({ ...download, ...extra })).status, 400);
  assert.equal(kilnBuildTime('202612301942-c52a8e6'), Date.UTC(2026, 11, 30, 19, 42));
  // a step belongs to the connect part, and says where in it
  for (const [phase, step, ok] of [
    ['connect', 'pick', true], ['connect', 'open', true], ['boot', 'read', true], ['boot', 'copy', true], ['flash', 'write', true],
    ['flash', 'restart', true], ['boot', 'return', true], ['app', 'pick', false], ['setup', 'read', false], ['connect', 'return', false], ['download', 'copy', false],
  ])
    assert.equal(validOutcome({ ...all, phase, step }, frames), ok, phase + ' ' + step);
});

test('a build from the future is refused, and one older than 60 days is only an older one', async () => {
  const frame = 'dahua-vth5341g';
  assert.equal((await post({ ...stopped, frame, try: 1, kiln: buildAt(Date.now() + 2 * 86400_000) })).status, 400);
  assert.equal((await post({ ...stopped, frame, try: 1, kiln: buildAt(Date.now() - 90 * 86400_000) })).status, 204);
  assert.deepEqual((await of(frame)).builds, [{ kiln: 'other', started: 1, finished: 0, stopped: 1, left: 0 }]);
});

test('made-up builds can\'t fill the counts', async () => {
  const frame = 'sonoff-nspanel-pro-120';
  for (let i = 0; i < 64; i++) {
    const kiln = buildAt(Date.now() - 86400_000, i.toString(16).padStart(7, '0'));
    assert.equal((await post({ ...stopped, frame, try: 1, kiln })).status, 204);
  }
  const { builds } = await of(frame);
  assert.equal(builds.length, 61);
  assert.equal(builds.find((b) => b.kiln === 'other').started, 4);
});

test('one install tried again and again is one install', async () => {
  assert.equal((await post({ ...stopped, try: 1, kiln: recent, system: 'windows' })).status, 204);
  assert.equal((await post({ ...stopped, try: 2, kiln: recent, system: 'windows' })).status, 204);
  for (let i = 0; i < 3; i++) assert.equal((await post({ ...stopped, try: 3, kiln: recent, system: 'windows' })).status, 204);
  assert.equal((await post({ ...stopped })).status, 204); // an older Kiln
  assert.equal((await post({ ...done, try: 4, kiln: recent, system: 'windows' })).status, 204);
  assert.equal((await post({ result: 'abandoned', frame: xl, phase: 'boot', reason: 'tabClosed', last: 'connected', try: 1, kiln: recent, system: 'macos' })).status, 204);
  const own = await of(xl);
  assert.deepEqual(
    { ...own, builds: undefined, systems: undefined },
    { frame: xl, started: 2, finished: 1, after: [0, 0, 0, 1], stopped: 5, left: 1, untracked: 1, builds: undefined, systems: undefined, jump: 'few' },
  );
  assert.deepEqual(own.builds, [{ kiln: recent, started: 2, finished: 1, stopped: 5, left: 1 }]);
});

test('the split by system is only given out from five started installs on', async () => {
  const frame = 'shelly-wall-display-x1i';
  const send = (extra) => post({ ...stopped, frame, try: 1, kiln: recent, system: 'windows', ...extra });
  for (let i = 0; i < fewest - 1; i++) assert.equal((await send({})).status, 204);
  assert.equal((await of(frame)).systems, 'few');
  assert.doesNotMatch(JSON.stringify(await summary()), /windows/);
  assert.equal((await send({ system: 'linux', reason: 'usbDenied' })).status, 204);
  assert.equal((await send({ result: 'abandoned', reason: 'usbNotPicked', phase: 'connect', last: 'none', step: 'pick', try: undefined })).status, 204);
  assert.deepEqual((await of(frame)).systems, [
    { system: 'windows', started: 4, finished: 0, stopped: 4, left: 0, notPicked: 1, reason: 'usbSilent' },
    { system: 'linux', started: 1, finished: 0, stopped: 1, left: 0, notPicked: 0, reason: 'usbDenied' },
  ]);
});

test('firmware, system, build and try never share a count', () => {
  const version = { firmware: '2.8.6', build: 'vBlake.7a04f24' };
  const sent = { try: 2, kiln: recent, system: 'chromeos' };
  assert.deepEqual(counts({ ...stopped, ...version, ...sent }), {
    result: { ...stopped, ...version },
    build: { frame: xl, kiln: recent, result: 'failure', try: 2 },
    system: { frame: xl, system: 'chromeos', result: 'failure', first: false, reason: 'usbSilent' },
  });
  assert.deepEqual(counts({ ...done, ...sent, try: 1 }), {
    result: done,
    build: { frame: xl, kiln: recent, result: 'success', try: 1 },
    system: { frame: xl, system: 'chromeos', result: 'success', first: true },
  });
  assert.deepEqual(counts(stopped), { result: stopped });
  // a loader reason without its step is the older Kilns' word for any error
  const { step: _, ...old } = { ...stopped, reason: 'loaderStart' };
  assert.equal(counts({ ...old, system: 'linux' }).system.reason, 'other');
  assert.equal(counts({ ...old, step: 'return', system: 'linux' }).system.reason, 'loaderStart');
});

test('the mark finds since which build first tries stop, and only with enough of them', () => {
  const at = (hour, finished, stops) => ({ kiln: `2026123000${String(hour).padStart(2, '0')}-${String(hour).padStart(7, '0')}`, finished, stopped: stops });
  // one or two results on each of many builds, as Kiln is deployed
  const worse = [at(1, 2, 0), at(2, 1, 0), at(3, 2, 0), at(4, 2, 0), at(5, 0, 1), at(6, 0, 2), at(7, 0, 2)];
  assert.deepEqual(jump(worse), { kiln: worse[4].kiln, before: { kiln: worse[3].kiln, stopped: 0, of: 7 }, after: { stopped: 5, of: 5 } });
  assert.deepEqual(jump([...worse].reverse()), jump(worse));
  assert.equal(jump(worse.slice(0, 6)), 'none'); // 3 of 5, before 0 of 5
  assert.equal(jump([at(1, 2, 0), at(2, 1, 3)]), 'few');
  assert.equal(jump([at(1, 1, 0), at(2, 0, 11)]), 'few'); // nothing to compare with
  assert.equal(jump([at(1, 6, 4), at(2, 5, 5)]), 'none');
  assert.equal(jump([at(1, 0, 7), at(2, 7, 0)]), 'none'); // better isn't marked
  assert.equal(jump([at(1, 160, 40), at(2, 120, 80)]), 'none'); // surely more, but 20 points
  assert.deepEqual(jump([at(1, 60, 40), at(2, 30, 70)]).after, { stopped: 70, of: 100 }); // exactly 30
  assert.equal(jump([at(1, 60, 40), at(2, 31, 69)]), 'none'); // 29
  assert.equal(jump([at(1, 7, 0), at(2, 2, 3)]), 'none'); // 3 of 5 can still be luck
  assert.equal(jump([]), 'few');
  assert.equal(jump([{ kiln: 'other', finished: 9, stopped: 0 }, { kiln: 'unknown', finished: 0, stopped: 9 }]), 'few');
  assert.ok(Math.abs(chance(5, 5, 0, 7) - 1 / 792) < 1e-9);
  assert.ok(Math.abs(chance(4, 5, 1, 7) - 36 / 792) < 1e-9);
  assert.ok(chance(9000, 10_000, 3000, 10_000) < 1e-9);
});

const fullRow = (frame, extra = {}) => ({
  frame, started: 9, finished: 8, after: [6, 1, 1, 0], stopped: 5, left: 1, untracked: 0, jump: 'none',
  builds: [{ kiln: '202612301558-a82de72', started: 9, finished: 8, stopped: 5, left: 1 }],
  systems: [{ system: 'windows', started: 9, finished: 8, stopped: 5, left: 1, notPicked: 2, reason: 'usbDenied' }], ...extra,
});

test('the page says how many installs there were, and about one when it was one', (t) => {
  const rows = [{ ...stopped, count: 11 }, { ...measured, count: 8 }];
  const ui = page(t, { rows, names: { ...names, [xl]: 'Shelly Wall Display XL' }, installs: [
    fullRow(xl, { started: 1, finished: 0, after: [0, 0, 0, 0], stopped: 11, left: 0, untracked: 3, jump: 'few', systems: 'few' }),
    fullRow(measured.frame),
  ] });
  const [one, many] = ui.main.querySelectorAll('.installs li');
  const said = (el) => el.textContent.replace(/\s+/g, ' ');
  assert.match(said(one), /Shelly Wall Display XL.*Started1.*Finished0.*Stopped tries11/);
  assert.match(said(one), /11 stopped tries from about 1 install\./);
  assert.match(said(one), /3 more results don.t say which try they were, so they aren.t in these numbers\./);
  assert.doesNotMatch(said(one), /%/);
  assert.match(said(many), /Started9.*Finished889%/);
  assert.match(said(many), /Finished after 1 try: 6 · 2 tries: 1 · 3 to 5 tries: 1/);
  assert.doesNotMatch(said(many), /from about/);
});

test('a frame shows its builds and systems, and says when there are too few', (t) => {
  const rows = [{ ...stopped, count: 5 }];
  const ui = page(t, { rows, names: { [xl]: 'XL' }, installs: [fullRow(xl)] }, { frame: xl, version: '' });
  const text = ui.main.querySelector('.results').textContent;
  assert.match(text, /By Kiln build.*Dec 30, 15:58/s);
  assert.match(text, /By computer system.*Windows/s);
  assert.match(text, /Most common stop: USB access denied/);
  const few = page(t, { rows, names: { [xl]: 'XL' }, installs: [fullRow(xl, { started: 4, systems: 'few' })] }, { frame: xl, version: '' });
  assert.match(few.main.querySelector('.results').textContent, /Shown from 5 started installs on\. This frame has 4\./);
  // a version filter can't apply: installs are counted apart from versions
  const filtered = page(t, { rows: [{ ...done, count: 3 }], names: { [xl]: 'XL' }, installs: [fullRow(xl)] }, { frame: xl, version: 'FW 2.8.6' });
  assert.equal(filtered.main.querySelectorAll('.installs li').length, 0);
  assert.match(filtered.main.querySelector('.results').textContent, /counted apart from versions/);
});

test('the eight builds shown are the newest real ones', () => {
  const real = Array.from({ length: 10 }, (_, i) => ({ frame: xl, kiln: `2026123000${10 + i}-a82de72`, result: 'success', try: 1, count: 1 }));
  const odd = ['other', 'unknown'].map((kiln) => ({ frame: xl, kiln, result: 'failure', try: 1, count: 1 }));
  const [{ builds }] = frameInstalls([], [...odd, ...real], []);
  assert.deepEqual(builds.map((b) => b.kiln), [...real.map((b) => b.kiln).reverse(), 'unknown', 'other']);
});

test('a version alone has a rate only from five finished installs of it on', (t) => {
  const rows = [{ ...done, count: 4 }, { ...stopped, firmware: '2.8.6', count: 4 }, { ...done, firmware: '2.8.5', count: 6 }, { ...stopped, firmware: '2.8.5', count: 2 }];
  const show = (version) => page(t, { rows, names: { [xl]: 'XL' }, installs: [fullRow(xl, { started: 16 })] }, { frame: xl, version });
  assert.equal(show('FW 2.8.6').stats()[1][1], 'Too few');
  assert.deepEqual(show('FW 2.8.6').text('.about small'), ['8 tries']);
  assert.equal(show('FW 2.8.5').stats()[1][1], '75%');
  assert.equal(show('').stats()[1][1], '63%');
});

test('too few means no bar either, and the page says what counts tries', (t) => {
  const ui = page(t, { rows: [{ ...stopped, count: 13 }], names: { [xl]: 'XL' }, installs: [fullRow(xl, { started: 1, finished: 0, after: [0, 0, 0, 0], stopped: 13, systems: 'few', jump: 'few' })] });
  assert.equal(ui.main.querySelectorAll('.share').length, 0);
  assert.deepEqual(ui.stats()[0].slice(0, 3), ['Results', '13', 'Every try: 0\u00a0completed, 13\u00a0stopped']);
  assert.equal(ui.stats()[2][2], '13 of 13 stopped tries');
  assert.match(ui.text('.breakdown .head')[0], /Every try/);
  const one = page(t, { rows: [{ ...stopped, count: 13 }], names: { [xl]: 'XL' }, installs: [fullRow(xl)] }, { frame: xl, version: '' });
  assert.deepEqual([...one.main.querySelectorAll('.split')[0].querySelectorAll('thead th')].map((x) => x.textContent), ['Build', 'Started', 'Finished', 'Stopped tries', 'Left']);
});

test('says why there is nothing yet: no try numbers, or no systems', (t) => {
  const rows = [{ ...measured, count: 9 }];
  const none = page(t, { rows, installs: [] });
  assert.match(none.text('.panel')[0], /^Installs.*None of these results says which try it was\./);
  assert.equal(none.main.querySelectorAll('.installs').length, 0);
  // the same for a frame of its own, beside others that have them
  const own = page(t, { rows: [...rows, { ...stopped, count: 1 }], names: { ...names, [xl]: 'XL' }, installs: [fullRow(xl)] }, { frame: measured.frame, version: '' });
  assert.match(own.text('.panel')[0], /None of these results says which try it was/);
  const quiet = page(t, { rows: [{ ...stopped, count: 9 }], names: { [xl]: 'XL' }, installs: [fullRow(xl, { systems: [] })] }, { frame: xl, version: '' });
  assert.equal(quiet.main.querySelectorAll('.split').length, 1);
  assert.match(quiet.main.querySelector('.results').textContent, /No result has said its computer system yet\./);
});

test('no mark and no link on nothing to compare', (t) => {
  const rows = [{ ...stopped, count: 9 }];
  const mark = { kiln: '202612301558-a82de72', before: { kiln: '202612301429-a82de72', stopped: 0, of: 7 }, after: { stopped: 5, of: 5 } };
  const same = page(t, { rows, names: { [xl]: 'XL' }, installs: [fullRow(xl, { jump: mark })] });
  assert.equal(same.main.querySelectorAll('.mark').length, 1);
  assert.equal(same.main.querySelectorAll('.mark a').length, 0);
  assert.equal(page(t, { rows, names: { [xl]: 'XL' }, installs: [fullRow(xl, { jump: null })] }).main.querySelectorAll('.mark').length, 0);
});

test('a frame that got worse is marked first, with the build and its changes', (t) => {
  const rows = [{ ...measured, count: 20 }, { ...stopped, count: 5 }];
  const mark = { kiln: '202612301558-a82de72', before: { kiln: '202612301429-a23cb24', stopped: 0, of: 7 }, after: { stopped: 5, of: 5 } };
  const ui = page(t, { rows, names: { ...names, [xl]: 'XL' }, installs: [fullRow(measured.frame), fullRow(xl, { jump: mark })] });
  const [first] = ui.main.querySelectorAll('.installs li');
  assert.match(first.textContent, /^XL/);
  assert.match(first.textContent, /Stops more often since Dec 30, 15:58/);
  assert.match(first.textContent, /5 of 5 first tries stopped, before 0 of 7\./);
  assert.equal(first.querySelector('a').href, 'https://github.com/GlassworksHQ/glassworks/compare/a23cb24...a82de72');
  assert.equal(ui.main.querySelectorAll('.mark').length, 1);
});

test('an older Kiln\'s loader reason isn\'t taken at its word, and no rate stands on fewer than five', (t) => {
  const old = { ...stopped, reason: 'loaderStart' };
  delete old.step;
  const ui = page(t, { rows: [{ ...old, count: 2 }, { ...old, step: 'return', count: 1 }, { ...measured, count: 1 }] });
  const text = ui.main.querySelector('.results').textContent;
  assert.match(text, /Loader step \(older Kiln, cause unknown\)/);
  assert.match(text, /Temporary loader did not start/);
  assert.deepEqual(ui.stats()[1].slice(1, 3), ['Too few', '1 of 4 tries finished']);
  assert.doesNotMatch(text, /%/);
});

test('many tries of one install give no rate either', (t) => {
  const one = fullRow(xl, { started: 1, finished: 0, after: [0, 0, 0, 0], stopped: 11, left: 0, untracked: 2, jump: 'few', systems: 'few' });
  const rows = [{ ...stopped, count: 13 }];
  const ui = page(t, { rows, names: { [xl]: 'XL' }, installs: [one] });
  assert.deepEqual(ui.stats()[1].slice(1, 3), ['Too few', '0 of 13 tries finished']);
  assert.doesNotMatch(ui.main.querySelector('.results').textContent, /%/);
  // with enough other installs, all frames together have one again, and this frame still doesn't
  const more = page(t, { rows: [...rows, { ...measured, count: 20 }], names: { ...names, [xl]: 'XL' }, installs: [one] });
  assert.equal(more.stats()[1][1], '61%');
  assert.deepEqual(more.text('.about small'), ['13 tries', '20 tries · 100% finished']);
});

test('an unknown stop names the step it was at, never the error', (t) => {
  const ui = page(t, { rows: [{ ...stopped, reason: 'other', step: 'copy', count: 1 }] });
  assert.match(ui.text('.path')[0], /Checking the loader.s copies.*Unclassified stop/);
});

test('counts without the new part, as an older Worker sends them, still show', (t) => {
  const ui = page(t, mixed);
  assert.equal(ui.main.querySelectorAll('.installs').length, 0);
  assert.equal(frameInstalls([], [], []).length, 0);
});

test('new error text is outside text, capped and counted separately without losing old results', async (t) => {
  const row = { ...stopped, frame: 'sonoff-nspanel-pro-120', reason: 'newReason' };
  const detail = 'NewError: <img src=x onerror=alert(1)> & “try again”';
  for (const value of [detail, detail, 'x'.repeat(900), null, {}, undefined])
    assert.equal((await post({ ...row, detail: value })).status, 204);
  const rows = (await summary()).rows.filter((r) => r.frame === row.frame && r.reason === 'other');
  assert.equal(rows.find((r) => r.detail === detail).count, 2);
  assert.equal(rows.find((r) => !r.detail).count, 3);
  assert.equal(rows.find((r) => r.detail?.startsWith('x')).detail, 'x'.repeat(600));
  const ui = page(t, { rows });
  assert.ok(ui.main.textContent.includes(detail));
  assert.equal(ui.main.querySelector('img[onerror]'), null);
  for (let i = 0; i < 64; i++) assert.equal((await post({ ...row, detail: 'error ' + i })).status, 204);
  assert.equal((await post({ ...row, detail })).status, 204);
  const more = (await summary()).rows.filter((r) => r.frame === row.frame && r.reason === 'other');
  assert.equal(more.filter((r) => r.detail).length, 64);
  assert.equal(more.find((r) => r.detail === detail).count, 3);
  assert.equal(more.reduce((n, r) => n + r.count, 0), 71);
  const left = { ...row, result: 'abandoned', reason: 'newExit', detail };
  assert.equal((await post(left)).status, 204);
  assert.ok((await summary()).rows.some((r) => r.result === 'abandoned' && r.reason === 'other' && r.detail === detail));
});

test('a new reason of any length keeps its detail and counts as other', async () => {
  const detail = 'Error: unexpected transfer';
  for (const reason of ['', 'x'.repeat(1000)])
    assert.equal((await post({ ...stopped, reason, detail })).status, 204);
  assert.ok((await summary()).rows.some((r) => r.reason === 'other' && r.detail === detail && r.count === 2));
});

test('Undo alone or alongside installs is separate, including skipped steps, source and unverified startup', async (t) => {
  const before = await summary();
  const base = { frame: 'aqara-s1-plus', flow: 'undo', choice: 'factory', source: 'file', skippedRemove: true, radio: 'skipped' };
  const done = { ...base, result: 'success', step: 'done', last: 'restored', check: 'readBack', startup: 'unchecked' };
  const fail = { ...base, skippedRemove: false, radio: 'unconfirmed', result: 'failure', step: 'verify', last: 'written', reason: 'verify', detail: 'Error: <usb> read failed' };
  for (const row of [done, fail, fail, { ...base, skippedRemove: false, radio: 'restored', result: 'abandoned', step: 'recovery', reason: 'tabClosed', last: 'backup' }])
    assert.equal((await post(row)).status, 204);
  for (const extra of [{ file: 'backup.zip' }, { source: 'other' }, { choice: 'bad' }, { radio: 'unknown' }, { radio: true }, { check: undefined }])
    assert.equal((await post({ ...done, ...extra })).status, 400);
  const after = await summary();
  const { undo, ...install } = after;
  assert.deepEqual(install.rows, before.rows);
  assert.deepEqual(install.installs, before.installs);
  assert.deepEqual(install.weeks, before.weeks);
  assert.deepEqual(undo[0], { frame: base.frame, started: 4, finished: 1, stopped: 2, left: 1, rows: undo[0].rows });
  assert.deepEqual(undo[0].rows[0], { ...fail, count: 2 });
  const ui = page(t, { rows: [], undo });
  assert.match(ui.main.textContent, /Undo.*Started.*4.*Finished.*1.*Stopped.*2.*Left.*1/s);
  assert.match(ui.main.textContent, /start not checked/i);
  assert.ok(ui.main.textContent.includes(fail.detail));
  assert.match(ui.main.textContent, /May have written/);
  assert.doesNotMatch(ui.main.textContent, /After a write|Write verified/);
  const installsOnly = page(t, { rows: [{ ...stopped, last: 'written', count: 1 }] });
  assert.match(installsOnly.main.textContent, /Write verified/);
  assert.match(ui.main.textContent, /radio restore skipped/i);
  assert.match(ui.main.textContent, /radio restored/i);
  assert.match(ui.main.textContent, /radio restore unconfirmed/i);
  assert.equal(ui.main.querySelector('usb'), null);
});
