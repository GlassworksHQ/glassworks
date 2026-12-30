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
  usbVersion,
  versionLabel,
} from '../public/install-stats.mjs';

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
      ['Completion rate', '83%'],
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
  assert.deepEqual(ui.stats()[1].slice(1), ['0%', '0 of 5 completed', '']);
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
  assert.deepEqual(many.stats()[1].slice(1, 3), ['99%', '25,000 of 25,001 completed']);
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
      ['Completion rate', '100%'],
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
      ['Completion rate', '80%'],
      ['Most common stop', 'Unexpected boot data'],
      ['Abandoned', '4'],
      ['Frames', '1'],
    ],
  );
  assert.match(ui.stats()[1][2], /8 of 10 completed \(excl\. 4 abandoned\)/);
  assert.match(ui.weeks()[3], /8 completed, 2 stopped, 4 abandoned/);
  assert.deepEqual(ui.text('.outcome h4'), ['Stopped2', 'Completed8', 'Abandoned4']);
  assert.match(ui.main.textContent, /Start installerDevice picker canceled/);
  assert.match(ui.main.textContent, /Install appTab closed or navigated away/);
});
