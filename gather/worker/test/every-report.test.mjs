// Reports from every step of Kiln, and their short names.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { start } from './raw.mjs';
import { inbox } from '../../maintainer.mjs';
import { isReference, longestNote, referenceOf, summaries, validReport } from '../public/kiln-report.mjs';
import { reportFiles } from '../src/local-catalog.mjs';
import english from '../../../kiln/apps/kiln/src/i18n/catalogs/kiln/en.json' with { type: 'json' };

const worker = await start();
after(() => worker.mf.dispose());
const kiln = 'http://127.0.0.1:5174';
const send = (s, path, headers, body) =>
  s.mf.dispatchFetch(s.origin + path, { method: body ? 'POST' : 'GET', headers: { ...headers, ...(body && { 'Content-Type': 'application/json' }) }, body: body && JSON.stringify(body) });
function client(s = worker, key = randomBytes(32).toString('hex')) {
  const headers = { origin: kiln, Authorization: 'Bearer ' + key };
  const owner = (body) => send(s, '/kiln-reports/mine', headers, body);
  return { key, owner, create: (facts) => owner({ op: 'create', facts: { copy: 'none', ...facts }, keep: 'month' }) };
}
const team = (path = '', body, s = worker) => send(s, '/kiln-reports' + path, { origin: s.origin, 'X-Gather': 'inbox' }, body);
async function ok(r) {
  const response = await r;
  assert.ok(response.ok, 'Expected a good answer, got ' + response.status);
  return response.json();
}
const device = { model: 'Teclast P20HD', android: '13 (API 33)', os: 'custom', rom: 'LineageOS 21, unofficial', abi: 'arm64-v8a,armeabi-v7a', app: '0.2.0', flow: 'usb', stage: 'done', clarity: 'A+' };

test('a problem from any step needs somebody’s own words, and no failure of ours', async () => {
  const c = client();
  const problem = { frame: 'aqara-s1-plus', check: 'problem', note: 'The button does nothing.\n\nI pressed it twice.' };
  const told = { ...problem, where: 'Aqara S1 Plus · Connect, stopped', browser: 'Chrome 142 on Windows', summary: 'connection', stop: { system: 'windows', kiln: '202612301942-c52a8e6' } };
  const r = await ok(c.create(told));
  assert.equal(r.note, problem.note);
  assert.deepEqual(r.body.split('\n'), [
    'A problem, reported from Aqara S1 Plus · Connect, stopped',
    'Kiln couldn’t connect to the device.',
    'Browser · Chrome 142 on Windows',
    'Computer · Windows',
    'Kiln · 202612301942-c52a8e6',
  ]);
  assert.equal((await ok(c.create(told))).created, r.created, 'the same again is no new one');
  assert.equal((await ok(team())).find((row) => row.id === r.id).subject, 'The button does nothing.');
  // Before a device is chosen there is no frame, and only a problem can come from there.
  const early = await ok(client().create({ ...problem, frame: 'kiln', where: 'What are you setting up' }));
  assert.deepEqual([early.title, early.frame, early.body], ['Kiln', 'kiln', 'A problem, reported from What are you setting up']);
  for (const facts of [{ ...problem, note: undefined }, { ...problem, frame: 'nowhere' }, { frame: 'kiln', check: 'works' }, { frame: 'kiln', check: 'backupRead' }])
    assert.equal((await client().create(facts)).status, 400, JSON.stringify(facts));
});

test('the longest report Kiln makes by itself, a check of an unknown panel version, arrives whole', async () => {
  const sample = readFileSync(new URL('../../../frames/dahua-vth5341g/installer/test/version-report.txt', import.meta.url), 'utf8').trim();
  // as from a beta, with an address for the answer
  const found = 'From the Kiln beta of PR 123456789.\n' + sample;
  // with as many words of their own as there is room for
  const between = '\n\nWhat Kiln found:\n';
  const note = 'y'.repeat(longestNote - between.length - found.length) + between + found;
  assert.ok(note.startsWith('y'.repeat(300)));
  const r = await ok(client().create({ frame: 'dahua-vth5341g', check: 'layout', note, contact: 'robin@example.com', browser: 'Edge 142 on macOS', stop: { reason: 'layout', step: 'read', system: 'macos' } }));
  assert.equal(r.note, note);
  assert.ok(isReference(r.reference));
  assert.equal((await ok(team())).find((row) => row.id === r.id).reference, r.reference);
});

test('only a place that Kiln has is told as one. Anything else in its stead is left out', async () => {
  const facts = { frame: 'aqara-s1-plus', check: 'problem', note: 'x' };
  for (const where of ['Aqara S1 Plus', 'Aqara S1 Plus · S1 Plus', 'Kiln · Home Assistant, stopped', 'Shelly Wall Display XL · Download, stopped'])
    assert.equal((await ok(client().create({ ...facts, where }))).body, 'A problem, reported from ' + where);
  for (const where of ['Call this number', 'Aqara S1 Plus · Call this number', 'Aqara S1 Plus · Connect · Call this number', 'Aqara S1 Plus · Connect, stopped, stopped', 'Call this number, stopped', 'constructor'])
    assert.equal((await ok(client().create({ ...facts, where }))).body, 'A problem', where);
  assert.equal((await ok(client().create({ frame: 'aqara-s1-plus', check: 'backupRead', where: 'Call this number' }))).body.split('\n').length, 1);
});

test('how it went: what Kiln read of the device, and whether it’s a new one', async () => {
  const r = await ok(client().create({ frame: 'generic-android', check: 'works', device }));
  assert.deepEqual(r.body.split('\n'), [
    'It works, reported from the Done screen',
    'Device · Teclast P20HD',
    'System · Android 13 (API 33), custom, LineageOS 21, unofficial',
    'ABI · arm64-v8a,armeabi-v7a',
    'Glassworks · 0.2.0',
    'Installed with · Kiln over USB from a computer',
    'Clarity · A+',
  ]);
  const known = await ok(client().create({ frame: 'generic-android', check: 'works', device: { ...device, id: 'google-pixel-tablet' } }));
  const own = await ok(client().create({ frame: 'shelly-wall-display-xl', check: 'works', device: { app: '0.2.0' } }));
  const rows = await ok(team());
  const row = (x) => rows.find(({ id }) => id === x.id);
  assert.deepEqual([r, known, own].map((x) => x.title), ['Generic Android', 'Google Pixel Tablet', 'Shelly Wall Display XL']);
  assert.deepEqual([r, known, own].map((x) => [row(x).works, row(x).unlisted]), [[true, true], [true, undefined], [true, undefined]]);
  for (const change of [
    { id: 'nowhere' }, { id: 'aqara-s1-plus' }, { model: 'x'.repeat(101) }, { model: '<b>x</b>' }, { model: ' x' }, { model: 'a\nb' }, { android: '13!' }, { abi: 'arm64;' }, { app: 'v1' }, { app: '1.2' }, { app: '1.2.3-' }, { app: '1.2.3+a b' }, { app: '1.2.3-' + 'x'.repeat(40) },
    { app: '1.2.3 and more' }, { flow: 'constructor' }, { stage: 'nowhere' }, { os: 'other' }, { clarity: 'F' }, { serial: 'example' }, { model: '00:11:22:33:44:55' },
  ])
    assert.equal((await client().create({ frame: 'generic-android', check: 'works', device: { ...device, ...change } })).status, 400, JSON.stringify(change));
  for (const more of [{ where: 'http://192.0.2.1' }, { where: 192 }, { browser: '<x>' }, { summary: 'toString' }, { device: [] }, { device: null }])
    assert.equal(validReport({ frame: 'generic-android', check: 'works', copy: 'none', ...more }, reportFiles), false, JSON.stringify(more));
});

test('a stopped install can say more about its device too, as before or with it', async () => {
  const facts = { frame: 'generic-android', check: 'installStopped', stop: { reason: 'apkInstall' } };
  assert.match((await ok(client().create(facts))).body, /^Kiln stopped during installation\.\nApp installation$/);
  assert.match((await ok(client().create({ ...facts, device: { model: 'Teclast P20HD' } }))).body, /Device · Teclast P20HD\nApp installation$/);
});

test('a note can be long, in any script, with a log excerpt beside it', async () => {
  const note = '好'.repeat(longestNote);
  const r = await ok(client().create({ frame: 'aqara-s1-plus', check: 'problem', note, excerpt: { reviewed: true, text: 'USB read timed out' } }));
  assert.equal(r.note, note);
  assert.equal((await client().create({ frame: 'aqara-s1-plus', check: 'problem', note: note + 'x' })).status, 400);
  assert.equal((await client().create({ frame: 'aqara-s1-plus', check: 'problem', note: 'Wi-Fi password: example' })).status, 400, 'a secret is still refused');
});

test('every report has a short name from its key, and only the inbox finds it by that', async () => {
  const c = client();
  const { id, reference } = await ok(c.create({ frame: 'aqara-s1-plus', check: 'connectStopped' }));
  assert.ok(isReference(reference));
  assert.equal(reference, await referenceOf(c.key));
  assert.doesNotMatch(reference.slice(2), /[01ABEGILOSUZ]/);
  assert.ok((await ok(team())).some((row) => row.reference === reference && row.id === id));
  const found = await ok(team('/' + reference));
  assert.deepEqual([found.id, typeof found.opened], [id, 'number']);
  // Nobody else, and nothing but reading.
  assert.equal((await send(worker, '/kiln-reports/' + reference, { origin: kiln })).status, 403);
  assert.equal((await send(worker, '/kiln-reports/mine', { origin: kiln, Authorization: 'Bearer ' + reference })).status, 401);
  for (const [path, body] of [['/' + reference, { op: 'reply', text: 'Hi' }], ['/' + reference + '/boot'], ['/K-234567'], ['/' + reference.toLowerCase()], ['/K-AAAAAA']])
    assert.equal((await team(path, body)).status, 404, path);
  assert.equal((await c.owner({ op: 'delete' })).status, 204);
  assert.equal((await team('/' + reference)).status, 404);
  // Nobody can choose one.
  assert.equal((await client().owner({ op: 'create', facts: { frame: 'aqara-s1-plus', check: 'connectStopped', copy: 'none' }, reference })).status, 400);
});

test('a name that is taken is refused, so that Kiln makes a new key', async (t) => {
  const s = await start({ '../public/kiln-report.mjs': [["sha.subarray(0, 6), (n) => letters[n % letters.length]", "sha.subarray(0, 6), () => 'C'"]] });
  t.after(() => s.mf.dispose());
  const facts = { frame: 'aqara-s1-plus', check: 'connectStopped' };
  const first = client(s);
  await ok(first.create(facts));
  const second = await client(s).create(facts);
  assert.deepEqual([second.status, await second.json()], [409, { field: 'reference' }]);
  await ok(first.create(facts));
  await first.owner({ op: 'delete' });
  await ok(client(s).create(facts));
});

test('an agent reads a report by its short name', async (t) => {
  const asked = [];
  const before = globalThis.fetch;
  t.after(() => (globalThis.fetch = before));
  globalThis.fetch = async (url) => (asked.push(new URL(url).pathname), Response.json({}));
  // Without a grant nothing is asked for at all.
  await assert.rejects(inbox('http://127.0.0.1:1', { action: 'read', reference: 'K-7F3R9Q' }), /gather_access/);
  await assert.rejects(inbox('http://127.0.0.1:1', { action: 'read', reference: 'K-nope' }), /Use a report id/);
  await assert.rejects(inbox('http://127.0.0.1:1', { action: 'reply', reference: 'K-7F3R9Q', text: 'x' }), /Use a report id/);
  assert.deepEqual(asked, []);
});

test('the summaries are the ones in Kiln’s catalog', () => {
  const start = 'problem.diagnostic.';
  assert.deepEqual([...summaries].sort(), Object.keys(english).filter((key) => key.startsWith(start)).map((key) => key.slice(start.length)).sort());
});
