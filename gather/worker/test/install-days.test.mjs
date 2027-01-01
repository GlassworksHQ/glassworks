// Shared installs by day: what the Worker counts and forgets over weeks, and what the page makes of it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import { start } from './raw.mjs';
import { installs } from '../public/install-trends.mjs';

const day = 86400_000;
const week = 7 * day;
// The Worker's clock stands still, but its alarms come in real time, and one in the past comes again and again. So these
// tests start on a Monday that is still one to two weeks away.
const monday = (Math.floor((Date.now() - 4 * day) / week) + 2) * week + 4 * day;
const panel = 'sonoff-nspanel-pro-gen2';
const done = { result: 'success', frame: panel, firmware: '4.10.0', duration: 2 };
const stop = { result: 'failure', frame: panel, phase: 'backup', reason: 'bootTail', last: 'restored' };
const android = { result: 'success', frame: 'generic-android', android: 13, duration: 1 };

const importObject = "import { DurableObject } from 'cloudflare:workers';";
const since = "    this.sql.exec('INSERT INTO days_since SELECT ? WHERE NOT EXISTS (SELECT 1 FROM days_since)', startOfDay());\n";
const patch = {
  'install-stats.mjs': [
    // The clock the test sets, which stands still.
    [importObject, importObject + '\nconst RealDate = globalThis.Date;\nconst Date = class extends RealDate { static now() { return globalThis.at; } };'],
    // A database from before days were counted, until `upgrade`.
    [since, since + "    if (globalThis.old) for (const name of ['days', 'days_since']) this.sql.exec('DROP TABLE ' + name);\n"],
    [
      '  days() {',
      `  setup(week, bucket, n) { this.sql.exec('INSERT INTO totals VALUES (?, ?, ?)', week, JSON.stringify(bucket), n); }
  reset() { this.ctx.abort('restart'); }
  async ring() { await this.ctx.storage.deleteAlarm(); await this.alarm(); return this.alarmIn(); }
  async alarmIn() { const next = await this.ctx.storage.getAlarm(); return next === null ? null : next - Date.now(); }
  stored() { return Object.fromEntries(['totals', 'tries', 'days'].map((t) => [t, this.sql.exec('SELECT * FROM ' + t).toArray()])); }
  broken() { this.sql.exec('DROP TABLE days'); }
  days() {`,
    ],
  ],
  'index.mjs': [
    [
      '    const url = new URL(req.url);',
      `    const url = new URL(req.url);
    if (url.pathname === '/test') {
      const { at, old, call, args = [] } = await req.json();
      if (at !== undefined) globalThis.at = at;
      if (old !== undefined) globalThis.old = old;
      const counts = env.INSTALL_COUNTS.get(env.INSTALL_COUNTS.idFromName('totals'));
      if (!call) return Response.json(null);
      return Response.json((await counts[call](...args).catch((error) => ({ error: String(error) }))) ?? null);
    }`,
    ],
  ],
};

async function world(t, at, old = false) {
  const worker = await start(patch);
  t.after(() => worker.mf.dispose());
  const ask = async (body) => (await fetch(worker.origin + '/test', { method: 'POST', body: JSON.stringify(body) })).json();
  await ask({ at, old });
  return {
    at: (time) => ask({ at: time }),
    call: (call, ...args) => ask({ call, args }),
    /** The new version starts on the old database. */
    upgrade: async () => {
      await ask({ old: false });
      await ask({ call: 'reset' });
    },
    post: async (body) =>
      (
        await fetch(worker.origin + '/kiln-stats', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', origin: 'http://127.0.0.1:5174' },
          body: JSON.stringify(body),
        })
      ).status,
    summary: async () => (await fetch(worker.origin + '/kiln-stats', { headers: { 'X-Gather': 'inbox' } })).json(),
  };
}

test('the first result is counted in its week and its day, with nothing but the frame and the result', async (t) => {
  const noon = monday + day / 2;
  const w = await world(t, noon);
  assert.equal(await w.post({ ...done, try: 1, system: 'linux' }), 204);
  for (const row of [done, { ...stop, detail: 'Error: read failed' }, android]) assert.equal(await w.post(row), 204);
  const { days, weeks } = await w.summary();
  assert.deepEqual(days, {
    from: monday - 27 * day,
    since: monday,
    rows: [
      { day: monday, frame: 'generic-android', result: 'success', count: 1 },
      { day: monday, frame: panel, result: 'failure', count: 1 },
      { day: monday, frame: panel, result: 'success', count: 2 },
    ],
  });
  assert.equal(weeks.reduce((n, row) => n + row.count, 0), 4);
  const { days: stored } = await w.call('stored');
  for (const row of stored) assert.deepEqual(Object.keys(row), ['day', 'frame', 'result', 'n']);
});

test('a refused result and an Undo are in no day', async (t) => {
  const w = await world(t, monday);
  for (const bad of [{ frame: 'made-up' }, { result: 'won' }, { firmware: 'secret' }, { day: 1 }])
    assert.equal(await w.post({ ...done, ...bad }), 400);
  const undo = {
    frame: 'aqara-s1-plus', flow: 'undo', result: 'success', step: 'done', last: 'restored',
    choice: 'factory', source: 'file', skippedRemove: true, radio: 'skipped', check: 'readBack', startup: 'unchecked',
  };
  assert.equal(await w.post(undo), 204);
  const { days, undo: undone } = await w.summary();
  assert.deepEqual([days.rows, undone.length], [[], 1]);
});

test('a result that can’t be counted in its day isn’t in its week either', async (t) => {
  const w = await world(t, monday);
  assert.equal(await w.post(done), 204);
  const before = await w.call('stored');
  await w.call('broken');
  assert.match((await w.call('count', { ...done, try: 1, system: 'linux' })).error, /no such table: days/);
  await w.call('reset');
  const after = await w.call('stored');
  assert.deepEqual([after.totals, after.tries], [before.totals, before.tries]);
});

test('midnight in UTC starts a new day, and on a Monday a new week with it', async (t) => {
  const w = await world(t, monday - 1);
  await w.post(done);
  await w.at(monday);
  await w.post(done);
  await w.at(monday + day - 1);
  await w.post(done);
  await w.at(monday + day);
  await w.post(done);
  const { days, weeks } = await w.summary();
  assert.deepEqual(days.rows.map((row) => [row.day, row.count]), [[monday - day, 1], [monday, 2], [monday + day, 1]]);
  assert.deepEqual(weeks.map((row) => [row.week, row.count]), [[monday - week, 1], [monday, 3]]);
  assert.equal(days.from, monday - 26 * day);
});

test('days go after 28 days and weeks after four, each at midnight', async (t) => {
  const w = await world(t, monday + day / 2);
  await w.post(done);
  // The next midnight, not a week from now.
  assert.equal(await w.call('alarmIn'), day / 2);
  await w.at(monday + 27 * day);
  assert.equal(await w.call('ring'), day);
  let stored = await w.call('stored');
  assert.deepEqual([stored.days.length, stored.totals.length], [1, 1]);
  // Also unread before the alarm had a chance.
  await w.at(monday + 28 * day);
  assert.deepEqual((await w.summary()).days.rows, []);
  // With nothing left there is no next alarm, until the next result.
  assert.equal(await w.call('ring'), null);
  stored = await w.call('stored');
  assert.deepEqual([stored.days, stored.totals], [[], []]);

  // A Sunday's week goes before its day does, and the day still has its turn.
  const sunday = monday + 34 * day;
  await w.at(sunday);
  await w.post(done);
  assert.equal(await w.call('alarmIn'), day);
  await w.at(sunday + 22 * day);
  assert.equal(await w.call('ring'), day);
  stored = await w.call('stored');
  assert.deepEqual([stored.days.length, stored.totals.length], [1, 0]);
  const { rows, days, names } = await w.summary();
  assert.deepEqual([rows.length, days.rows.length, names[panel]], [0, 1, 'SONOFF NSPanel Pro (Gen 2)']);
  await w.at(sunday + 28 * day);
  assert.equal(await w.call('ring'), null);
  assert.deepEqual((await w.call('stored')).days, []);
  assert.equal((await w.summary()).days.since, monday);
});

test('an update leaves the weeks as they were, and says since when there are days', async (t) => {
  const wednesday = monday + 2 * day;
  const w = await world(t, wednesday, true);
  for (const [at, n] of [[monday - 2 * week, 7], [monday, 3]]) await w.call('setup', at, done, n);
  await w.upgrade();
  const first = await w.summary();
  assert.deepEqual(first.days, { from: wednesday - 27 * day, since: wednesday, rows: [] });
  assert.deepEqual(first.rows, [{ ...done, count: 10 }]);
  assert.deepEqual(first.weeks.map((row) => [row.week, row.count]), [[monday - 2 * week, 7], [monday, 3]]);
  await w.post(done);
  await w.at(wednesday + 3 * day);
  await w.call('reset');
  const later = await w.summary();
  assert.equal(later.days.since, wednesday);
  assert.deepEqual(later.days.rows, [{ day: wednesday, frame: panel, result: 'success', count: 1 }]);
  assert.deepEqual(later.weeks.map((row) => row.count), [7, 4]);
});

// ---- the page --------------------------------------------------------------------------------------------------------
const today = Date.UTC(2027, 1, 3);
const from = today - 27 * day;
// The page writes dates and numbers the way the computer does. These tests expect American English on every computer.
for (const [type, name] of [[Date, 'toLocaleDateString'], [Number, 'toLocaleString']]) {
  const write = type.prototype[name];
  type.prototype[name] = function (locale = 'en-US', options) {
    return write.call(this, locale, options);
  };
}
const names = { [panel]: 'NSPanel', 'generic-android': 'Generic Android' };
function page(t, { rows, since = 0, weeks = [], totals = [{ ...done, count: 9 }], start = from, chosen }) {
  const { window } = new JSDOM('');
  Object.assign(globalThis, { document: window.document, Option: window.Option });
  t.after(() => {
    delete globalThis.document;
    delete globalThis.Option;
    window.close();
  });
  const main = window.document.body;
  installs(main, { rows: totals, weeks, from: start, names, days: { from, since, rows } }, chosen);
  const chart = () => main.querySelector('.days');
  return {
    main,
    window,
    chart,
    bars: () => [...chart().querySelectorAll('button')],
    labels: () => [...chart().querySelectorAll('button')].map((bar) => bar.getAttribute('aria-label')),
    parts: () => [...chart().querySelectorAll('.pile')].map((x) => Number(x.style.getPropertyValue('--part'))),
    line: () => main.querySelector('.readout').textContent,
    note: () => chart().closest('.panel').lastChild.textContent,
    choose: (name, value) => {
      const select = main.querySelector('select[aria-label="' + name + '"]');
      select.value = value;
      select.dispatchEvent(new window.Event('change'));
    },
  };
}
const on = (at, result, count, frame = panel) => ({ day: at, frame, result, count });

test('the first days after the change stand beside days that weren’t counted, not beside zeros', (t) => {
  const ui = page(t, { since: today - 2 * day, rows: [on(today - 2 * day, 'success', 1), on(today, 'failure', 2)], start: today - 9 * day });
  assert.deepEqual(ui.labels(), [
    'Mon, Feb 1, partly counted: 1 completed, 0 stopped',
    'Tue, Feb 2: no results',
    'Wed, Feb 3, so far: 0 completed, 2 stopped',
  ]);
  const gap = ui.chart().querySelector('.uncounted');
  assert.equal(gap.getAttribute('aria-label'), 'Jan 7 to Jan 31: not counted by day');
  assert.equal(gap.style.getPropertyValue('--span'), '25');
  assert.match(ui.note(), /in UTC\. Counting by day began during Feb 1\. Earlier results weren’t counted by day\.$/);
  // The very first one.
  const first = page(t, { since: today, rows: [] });
  assert.deepEqual(first.labels(), ['Wed, Feb 3, partly counted, so far: no results']);
});

test('a full month has 28 days, a date under every seventh and today marked', (t) => {
  const rows = Array.from({ length: 28 }, (_, i) => on(from + i * day, 'success', i + 1));
  const ui = page(t, { rows, start: from + 3 * day });
  assert.equal(ui.bars().length, 28);
  assert.equal(ui.chart().querySelector('.uncounted'), null);
  assert.deepEqual([...ui.main.querySelectorAll('.axis span')].map((x) => x.textContent), ['Jan 13', 'Jan 20', 'Jan 27', 'Feb 3So far']);
  assert.equal(ui.note(), 'The last 28 days, in UTC. The totals start on Jan 10.');
  assert.match(ui.main.textContent, /By day there are only the frame and the result/);
  assert.doesNotMatch(ui.main.textContent, /weekly aggregates|By week/);
});

test('the days’ styles can’t reach the reports and Agent access, which share the style sheet', (t) => {
  const ui = page(t, { since: from + day, rows: [on(today, 'success', 1)] });
  const layout = ui.main.querySelectorAll('.readout, .days, .days button, .days button > *, .days > *, .axis');
  const classes = new Set([...layout].flatMap((x) => [...x.classList]));
  for (const name of ['days', 'pile', 'on', 'uncounted', 'ceiling', 'axis', 'readout']) assert.ok(classes.has(name), name);
  for (const file of ['inbox.mjs', 'access.mjs', 'index.html']) {
    const source = readFileSync('public/' + file, 'utf8');
    const named = file.endsWith('.html') ? /class="([^"]*)"/g : /'([a-z][\w -]*)'/g;
    const used = new Set([...source.matchAll(named)].flatMap(([, text]) => text.split(' ')));
    assert.ok(used.size > 10, file);
    assert.deepEqual([...classes].filter((name) => used.has(name)), [], file);
  }
});

test('one busy day leaves the quiet ones visible, and every number exact', (t) => {
  const ui = page(t, {
    rows: [on(today - 3 * day, 'success', 12_000), on(today - 3 * day, 'abandoned', 340), on(today - day, 'failure', 1), on(today - day, 'download', 1)],
  });
  assert.deepEqual(ui.parts(), [1, 2 / 12_340]);
  assert.equal(ui.chart().querySelector('.ceiling').textContent, '12,340');
  assert.deepEqual(ui.labels().slice(24), [
    'Sun, Jan 31: 12,000 completed, 0 stopped, 340 abandoned',
    'Mon, Feb 1: no results',
    'Tue, Feb 2: 0 completed, 1 stopped, 1 APK download',
    'Wed, Feb 3, so far: no results',
  ]);
  // A single result doesn't fill the chart.
  assert.deepEqual(page(t, { rows: [on(today, 'success', 1)] }).parts(), [0.2]);
});

test('pointing, touching and the keyboard all show a day’s numbers', (t) => {
  const ui = page(t, { since: from + 7 * day, rows: [on(from + 10 * day, 'success', 4)] });
  const { window } = ui;
  const chart = ui.chart();
  chart.getBoundingClientRect = () => ({ left: 100, width: 280 });
  const point = (type, x, pointerType = 'mouse') => {
    const event = new window.MouseEvent(type, { clientX: x, bubbles: true });
    Object.defineProperty(event, 'pointerType', { value: pointerType });
    chart.dispatchEvent(event);
  };
  const nowadays = 'Wed, Feb 3, so far: no results';
  const fourth = 'Sun, Jan 17: 4 completed, 0 stopped';
  assert.equal(ui.line(), nowadays);
  point('pointermove', 205);
  assert.equal(ui.line(), fourth);
  point('pointermove', 105);
  assert.equal(ui.line(), 'Thu, Jan 7: not counted by day');
  point('pointerleave', 0);
  assert.equal(ui.line(), nowadays);
  // A finger that lifts keeps its day.
  point('pointerdown', 205, 'touch');
  point('pointerleave', 0, 'touch');
  assert.equal(ui.line(), fourth);

  const key = (name) => window.document.activeElement.dispatchEvent(new window.KeyboardEvent('keydown', { key: name, bubbles: true }));
  ui.bars()[3].focus();
  key('ArrowRight');
  assert.equal(ui.line(), 'Mon, Jan 18: no results');
  key('Home');
  key('ArrowLeft');
  assert.equal(ui.line(), 'Thu, Jan 14, partly counted: no results');
  key('End');
  assert.equal(ui.line(), nowadays);
  // The pointer rests on another day while the last one has the focus.
  for (const name of ['End', 'ArrowRight']) {
    point('pointermove', 205);
    assert.equal(ui.line(), fourth);
    key(name);
    assert.equal(ui.line(), nowadays);
  }
  // One stop for the Tab key, not 21.
  assert.equal(ui.bars().filter((bar) => bar.tabIndex === 0).length, 1);
});

test('the chart follows the frame, and a version has its weeks and says why', (t) => {
  const ui = page(t, {
    totals: [{ ...done, count: 3 }, { ...android, count: 2 }],
    weeks: [{ week: from + 3 * week, ...done, count: 3 }, { week: from, ...android, count: 2 }],
    rows: [on(today, 'success', 3), on(today, 'success', 2, 'generic-android')],
  });
  assert.match(ui.line(), /5 completed/);
  ui.choose('Filter by frame', panel);
  assert.match(ui.line(), /3 completed/);
  ui.choose('Filter by firmware or Android version', 'FW 4.10.0');
  assert.equal(ui.chart(), null);
  assert.match(ui.main.textContent, /By week/);
  assert.match(ui.main.textContent, /Days are counted without versions, so one version is shown by week/);
  assert.match([...ui.main.querySelectorAll('.week')].at(-1).getAttribute('aria-label'), /3 completed/);
  ui.choose('Filter by firmware or Android version', '');
  assert.match(ui.line(), /3 completed/);
  ui.choose('Filter by frame', 'generic-android');
  assert.match(ui.line(), /2 completed/);
});

test('an empty month is one message, and days older than the four weeks are still shown', (t) => {
  const empty = page(t, { totals: [], rows: [] });
  assert.match(empty.main.textContent, /No results in the last four weeks/);
  assert.equal(empty.chart(), null);
  const old = page(t, { totals: [], rows: [on(from, 'success', 1)], start: from + 5 * day });
  assert.equal(old.labels()[0], 'Thu, Jan 7: 1 completed, 0 stopped');
  assert.match(old.main.querySelector('[role=status]').textContent, /^No results since Jan 12, UTC$/);
});
