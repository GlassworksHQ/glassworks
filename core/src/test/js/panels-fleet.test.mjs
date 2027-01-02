/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' logic for several panels at once: node --test core/src/test/js/*.test.mjs

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { words } from '../../main/assets/manage/panels-core.js';
import { ASKS, backupOf, can, doneAfter, drawn, fileName, headline, identify, installShard, isOver, level, looksFirst, matrix, needs, options, picture, readHealth, run, same, search, shards, spread, takers, tally, verdict, versionOf, zip, sliding } from '../../main/assets/manage/panels-fleet.js';

const english = JSON.parse(readFileSync(new URL('../../main/resources/dev/glassworks/i18n/manage/en.json', import.meta.url)));
for (const [k, v] of Object.entries(english)) if (k.startsWith('manage.panels.')) words[k.slice('manage.panels.'.length)] = v;

const sw = (key, value, more = {}) => ({ key, kind: 'switch', value, shown: value === 'on' ? 'On' : 'Off', ...more });
const health = (more = {}) => ({ api: 1, frame: 'S1 Plus', version: '1.2.0', up: '3 days', tiles: [{ label: 'Home Assistant', value: 'Connected', detail: '', tone: 'ok' }], panes: [], screen: true, backup: true, actions: ['reload', 'restart', 'update'], ...more });
const panel = (name, items = [], more = {}) => ({ name, origin: 'http://' + name.toLowerCase() + '.local:8099', local: true, trusted: true, reach: { state: 'up', version: '1.2.0' },
  settings: { sections: [{ id: 'screen', title: 'Screen', items }] }, health: health(), ...more });
const answer = (status, body, headers = {}) => async () => new Response(typeof body === 'string' || body instanceof Uint8Array ? body : JSON.stringify(body), { status, headers });
const recorder = (reply) => { const calls = []; return { calls, fetch: async (url, init = {}) => { calls.push({ url, init, body: String(init.body ?? '') }); return reply(url, init); } }; };

test('a panel is fine, needs a look, or could be better, and says what about it, the worst first', () => {
  assert.deepEqual(verdict(panel('A')), { tone: 'ok', notes: [] });
  const update = panel('B', [], { health: health({ update: { version: '1.3.0', installing: false } }) });
  assert.deepEqual(verdict(update), { tone: 'work', notes: [{ tone: 'work', text: 'Glassworks 1.3.0 is ready' }] });
  const both = panel('C', [], { health: health({ update: { version: '1.3.0', installing: false }, panes: [{ id: 'camera', title: 'Camera', detail: 'Android refused the camera' }],
    tiles: [{ label: 'Home Assistant', value: 'Not connected', detail: 'homeassistant.local', tone: 'bad' }] }) });
  assert.equal(verdict(both).tone, 'bad');
  assert.deepEqual(verdict(both).notes.map((n) => n.text), ['Home Assistant: Not connected · homeassistant.local', 'Camera: Android refused the camera', 'Glassworks 1.3.0 is ready']);
  assert.equal(verdict(panel('D', [], { reach: { state: 'down', why: "Can't reach it." } })).tone, 'bad');
  assert.equal(verdict(panel('E', [], { health: undefined, old: true })).tone, 'work');
});

test('the headline: what needs a look and what is still answering are apart; an update that is ready is no trouble', () => {
  const asking = { reach: { state: 'asking' } };
  const down = panel('C', [], { reach: { state: 'down', why: 'No answer.' } });
  const update = panel('D', [], { health: health({ update: { version: '1.3.0', installing: false } }) });
  assert.deepEqual(tally([panel('A'), panel('B'), down, update, asking]), { look: [down], asking: 1, unknown: 0 });
  assert.equal(needs(update), false);
  assert.deepEqual(looksFirst([asking, panel('A'), update, down]).map((p) => p.name), ['C', undefined, 'A', 'D'], 'the ones to look at first, the rest as they came');
});

test('a panel on another network or busy for a moment is no trouble; one that does not answer is', () => {
  const at = (state) => panel(state, [], { reach: { state, why: 'Why.' } });
  assert.deepEqual([at('remote'), at('busy')].map((p) => [verdict(p).tone, verdict(p).notes, needs(p)]), [['off', [{ tone: 'off', text: 'Why.' }], false], ['work', [{ tone: 'work', text: 'Why.' }], false]]);
  for (const state of ['down', 'refused', 'stranger', 'unchecked']) assert.equal(needs(at(state)), true, state);
  assert.equal(headline([at('remote'), at('busy'), at('down')]), 'one');
  assert.deepEqual(looksFirst([at('remote'), at('down')]).map((p) => p.name), ['down', 'remote']);
});

test('a slider says what it is dragged to in the words of its own value', () => {
  const at = (value, shown, max = '10') => sliding([{ value, shown, max }]);
  assert.equal(at('1.2', 'Up to 1.2 m')('1.7'), 'Up to 1.7 m');
  assert.equal(at('1.2', 'Bis 1,2 m')('0.5'), 'Bis 0,5 m', 'with the language\'s comma');
  assert.equal(at('0.4', '40 %', '1')('0.85'), '85 %', 'a share of one is shown as a percentage');
  assert.equal(at('5', 'After 5 min', '60')('12'), 'After 12 min');
  assert.equal(at('40', '40', '100')('55'), '55', 'with nothing around it');
  assert.equal(at('2', '12 of 2.5, 2 m')('3'), '12 of 2.5, 3 m', 'only the number itself, not one it is a part of');
  assert.equal(at('1.5', '11.5, 1.50, 1.5.2, 3.1.5 and 1.5 m')('2'), '11.5, 1.50, 1.5.2, 3.1.5 and 2 m', 'nor one that only begins or ends like it');
  assert.equal(at('1.5', 'Up to 11.5 m')('2'), '2', 'not there by itself: just the number');
  assert.equal(at('5', 'At 5.')('7'), 'At 7.', 'a full stop is no part of it');
  assert.equal(at('', 'Up to 2 m')('3'), '3', 'a panel that says no value');
  assert.equal(at('0', "Sensor's current setting")('1.7'), '1.7', 'no number in it: just the number');
  assert.equal(at('1', 'Level 1 of 1')('3'), '3', 'which one it is isn\'t known');
  assert.equal(sliding([{ value: '0', shown: 'Off', max: '10' }, { value: '2', shown: '2 m', max: '10' }])('3'), '3 m', 'another panel\'s says more');
});

test('a panel that has not said how it is doing yet is still being asked, and one that did not say is not fine', () => {
  const early = panel('A', [], { health: undefined });
  assert.deepEqual(tally([early, panel('B')]), { look: [], asking: 1, unknown: 0 });
  const quiet = panel('C', [], { health: undefined, silent: true });
  assert.deepEqual(tally([quiet, panel('B')]), { look: [], asking: 0, unknown: 1 });
  assert.deepEqual([[early, panel('B')], [quiet, panel('B')], [], [panel('B')], [early, panel('F', [], { reach: { state: 'down', why: '' } })]].map(headline), ['title', 'title', 'title', 'fine', 'one']);
  assert.deepEqual(verdict(quiet).notes.map((n) => [n.tone, n.text]), [['work', words.silent]]);
  assert.deepEqual(tally([panel('D', [], { health: undefined, old: true }), panel('E', [], { silent: true })]), { look: [], asking: 0, unknown: 1 }, 'an older panel can\'t say; health that came later counts');
  assert.equal(headline([panel('D', [], { health: undefined, old: true }), panel('B')]), 'title', 'not all fine with one that can\'t say');
});

test('a lost Home Assistant is said on the row and in the headline; a dashboard without its sign-in is a note only', () => {
  const tile = (value, detail, tone) => panel('Hallway', [], { health: health({ tiles: [{ label: 'Home Assistant', value, detail, tone }] }) });
  const lost = tile('Not connected', 'Dashboard not signed in', 'bad');
  assert.deepEqual(verdict(lost).notes, [{ tone: 'bad', text: 'Home Assistant: Not connected · Dashboard not signed in', page: '/' }]);
  assert.deepEqual(tally([lost, panel('B')]).look, [lost]);
  assert.equal(headline([lost, panel('B')]), 'one');
  const out = tile('Connected', 'Dashboard not signed in', 'work');
  assert.deepEqual(verdict(out).notes, [{ tone: 'work', text: 'Home Assistant: Dashboard not signed in', page: '/' }]);
  assert.equal(needs(out), false);
  assert.equal(headline([out, panel('B')]), 'fine');
});

test('the lamp comes up with the panels known to be fine, and no answer lowers it', () => {
  const asking = panel('A', [], { health: undefined, reach: { state: 'asking' } });
  const down = panel('C', [], { reach: { state: 'down', why: '' } });
  const older = panel('D', [], { health: undefined, old: true });
  const steps = [[asking, asking, asking, asking], [panel('B'), asking, asking, asking], [panel('B'), down, asking, asking], [panel('B'), down, older, asking], [panel('B'), down, older, panel('E')]];
  const heights = steps.map((s) => level(s).toFixed(3));
  assert.deepEqual(heights, ['0.300', '0.475', '0.475', '0.475', '0.650']);
  assert.equal(level([panel('B'), panel('E')]), 1);
  assert.equal(level([]), 0.3);
});

test('a panel is drawn in its own shape, and twice as wide as high until it says one', () => {
  const of = (aspect) => drawn(panel('A', [], { health: health({ aspect }) }));
  assert.deepEqual(of(undefined), [112, 56]);
  assert.deepEqual(of(1), [92, 92]);
  assert.deepEqual(of(0.625), [58, 92], 'upright');
  assert.deepEqual(of(40), [112, 28], 'an odd answer still draws');
  for (const odd of ['x', 0, -1.6, NaN, null]) assert.deepEqual(of(odd), [112, 56], String(odd));
});

test('nothing goes to a panel that is not local, trusted and read', async () => {
  for (const bad of [{ local: false }, { trusted: false }, { settings: null }]) {
    const r = recorder(answer(200, health()));
    const p = panel('A', [], bad);
    await readHealth(p, 'T', r.fetch);
    await identify(p, 'T', r.fetch);
    await run(p, 'T', 'restart', r.fetch);
    await picture(p, 'T', 'small', r.fetch);
    await backupOf(p, 'T', r.fetch);
    assert.deepEqual(r.calls, [], JSON.stringify(bad));
  }
});

test('health: read, from an older panel, or not said', async () => {
  assert.equal((await readHealth(panel('A'), 'T', answer(200, health()))).health.version, '1.2.0');
  assert.deepEqual(await readHealth(panel('A'), 'T', answer(404, { problem: 'Not found.' })), { old: true });
  assert.deepEqual(await readHealth(panel('A'), 'T', answer(500, 'no')), { silent: true });
  assert.deepEqual(await readHealth(panel('A'), 'T', async () => { throw new TypeError('down'); }), { silent: true });
});

test('the token goes in a header only, never in an address, and no redirect is followed', async () => {
  const r = recorder(answer(200, { ok: true }));
  assert.deepEqual(await identify(panel('Kitchen'), 'SECRET', r.fetch), { ok: true });
  await run(panel('Kitchen'), 'SECRET', 'reload', r.fetch);
  await picture(panel('Kitchen'), 'SECRET', 'full', r.fetch);
  assert.equal(r.calls.length, 3);
  for (const c of r.calls) {
    assert.ok(!c.url.includes('SECRET') && !c.body.includes('SECRET'));
    assert.equal(c.init.headers.Authorization, 'Bearer SECRET');
    assert.equal(c.init.redirect, 'error');
  }
  assert.equal(r.calls[0].body, 'name=Kitchen');
  assert.deepEqual(await run(panel('Kitchen'), 'SECRET', 'install-frame', answer(202, { pending: true })), { ok: true, pending: true });
});

test("a picture, a dark screen's picture, or the panel's own reason for none", async () => {
  const ok = await picture(panel('A'), 'T', 'small', answer(200, new Uint8Array([1, 2]), { 'Content-Type': 'image/jpeg', 'X-Glassworks-Asleep': '1' }));
  assert.equal(ok.blob.size, 2);
  assert.equal(ok.asleep, true);
  assert.deepEqual(await picture(panel('A'), 'T', 'small', answer(409, { problem: 'It shows its settings.' })), { why: 'It shows its settings.' });
  assert.deepEqual(await picture(panel('A'), 'T', 'small', answer(200, '<p>', { 'Content-Type': 'text/html' })), { why: "That panel didn't take it (200)." });
  assert.ok((await picture(panel('A'), 'T', 'small', (_, i) => new Promise((_, no) => i.signal.addEventListener('abort', () => no(new Error('aborted')))), 20)).why, 'a panel that never answers');
});

test('an action shows only where the panel can do it', () => {
  assert.ok(can(panel('A'), 'restart') && can(panel('A'), 'screen') && can(panel('A'), 'backup'));
  assert.ok(!can(panel('A'), 'install'), 'no update');
  assert.ok(!can(panel('A'), 'install-frame'), 'no frame update');
  assert.ok(!can(panel('A'), 'reboot'), 'reboot not offered');
  const u = (update) => panel('A', [], { health: health({ update, actions: ['install'] }) });
  assert.ok(can(u({ version: '1.3.0', installing: false }), 'install'));
  assert.ok(!can(u({ version: '1.3.0', installing: true }), 'install'), 'installing already');
  const fr = (frameUpdate) => panel('A', [], { health: health({ frameUpdate, actions: ['install-frame', 'reboot'] }) });
  assert.ok(can(fr({ version: '1.1.0', installing: false }), 'install-frame'));
  assert.ok(!can(fr({ version: '1.1.0', installing: true }), 'install-frame'), 'installing frame already');
  assert.ok(can(fr({ version: '1.1.0', installing: false }), 'reboot'));
  assert.deepEqual(verdict(fr({ version: '1.1.0', installing: false })), { tone: 'work', notes: [{ tone: 'work', text: 'Frame 1.1.0 is ready' }] });
  assert.deepEqual(verdict(fr({ version: '1.1.0', installing: true })), { tone: 'work', notes: [{ tone: 'work', text: 'Installing a frame update' }] });
  assert.ok(ASKS.has('reboot') && ASKS.has('install-frame'));
  assert.ok(!can(panel('A', [], { health: undefined, old: true }), 'restart'), 'an older panel');
});

const dur = (value, choices, names) => ({ key: 'idle', path: 'Turn off when idle', kind: 'duration', value: String(value), shown: 'After ' + value + ' s', choices, ...(names ? { names } : {}) });
const range = (value) => ({ key: 'range', kind: 'slider', value: String(value), shown: value + ' m', min: '0', max: '2', step: '0.5' });

test('mixed versions share one Wake sound row and retain each panel’s key', () => {
  const voice = (name, key) => panel(name, [], { settings: { sections: [{ id: 'assist', title: 'Voice', items: [sw(key, 'on')] }] } });
  const keys = ['sounds/wake-sound', 'On screen/Wake sound'];
  const rows = matrix(keys.map((key, i) => voice('Panel' + i, key)));
  assert.equal(rows.length, 1);
  assert.deepEqual(rows[0].on.map((x) => x.item.key), keys);
});

test("what one panel says is its own isn't offered for an older one that doesn't say so", () => {
  const now = panel('A', [sw('full', 'on'), sw('relay', 'on', { copy: false })]);
  const older = panel('B', [sw('full', 'on'), sw('relay', 'off')]);
  for (const both of [[now, older], [older, now]]) assert.deepEqual(matrix(both).map((r) => r.key), ['full']);
});

test('settings across panels: one row each, with who has what; sign-ins and what is a panel\'s own left out', () => {
  const a = panel('A', [sw('full', 'on'), dur(60, [60, 300]), sw('relay', 'on', { copy: false }), { key: 'login', kind: 'sign-in', set: true }]);
  const b = panel('B', [sw('full', 'on'), dur(300, [300, 600])]);
  const c = panel('C', [sw('full', 'on')]);
  const rows = matrix([a, b, c, panel('D', [sw('full', 'off')], { trusted: false })]);
  assert.deepEqual(rows.map((r) => [r.key, r.same, r.on.length]), [['full', true, 3], ['idle', false, 2]]);
  assert.equal(rows[1].label, 'Turn off when idle');
  assert.deepEqual(spread(rows[1]).map((v) => [v.shown, v.names]), [['After 60 s', ['A']], ['After 300 s', ['B']]]);
});

test('a value goes only to the panels it changes and that can take it', () => {
  const [row] = matrix([panel('A', [dur(60, [60, 300])]), panel('B', [dur(300, [300, 600])]), panel('C', [dur(600, [300, 600])])]);
  const names = (value) => Object.fromEntries(Object.entries(takers(row, value)).map(([k, v]) => [k, v.map((p) => p.name)]));
  assert.deepEqual(names('300'), { change: ['A', 'C'], have: ['B'], cant: [] });
  assert.deepEqual(names('600'), { change: ['B'], have: ['C'], cant: ['A'] });
  const [slider] = matrix([panel('A', [range(1)])]);
  assert.equal(takers(slider, '1.2').cant.length, 1, "between two of the slider's steps");
});

test("the values to pick from: every panel's, named by the panel, or in plain words from an older one", () => {
  const [row] = matrix([panel('A', [dur(60, [60, 300], ['After 1 minute', 'After 5 minutes'])]), panel('B', [dur(300, [300, 5400, 0])])]);
  assert.deepEqual(options(row), [['60', 'After 1 minute'], ['300', 'After 5 minutes'], ['5400', '90 minutes'], ['0', 'Never']]);
  assert.equal(options(matrix([panel('A', [range(1)])])[0]), null);
});

test('finding a setting looks at its name, its values and the panels', () => {
  const rows = matrix([panel('Kitchen', [sw('Full screen', 'on'), dur(60, [60])]), panel('Bedroom', [sw('Full screen', 'off')])]);
  assert.deepEqual(search(rows, 'FULL bed').map((r) => r.key), ['Full screen']);
  assert.deepEqual(search(rows, '60').map((r) => r.key), ['idle']);
  assert.equal(search(rows, '  ').length, 2);
  assert.equal(search(rows, 'nothing').length, 0);
});

const shard = (id, can, more = {}) => ({ id, name: id, about: 'About ' + id, uses: 'Uses · Network', status: can ? '' : 'Installed · 1.0.0', can, offer: can ? can + ' ' + id : '', ask: 'It runs as Glassworks does.', working: false, ...more });

test('official shards: one row each, with what every panel can do about it; an older panel lists none', () => {
  const rows = shards([panel('A', [], { health: health({ shards: [shard('photos', 'install')] }) }), panel('B', [], { health: health({ shards: [shard('photos', ''), shard('intercom', 'update')] }) }),
    panel('C'), panel('D', [], { trusted: false, health: health({ shards: [shard('photos', 'install')] }) })]);
  assert.deepEqual(rows.map((r) => [r.id, r.on.map((x) => [x.panel.name, x.shard.can])]), [['photos', [['A', 'install'], ['B', '']]], ['intercom', [['B', 'update']]]]);
});

test('what a shard uses shows for each panel that says something else', () => {
  const on = [['A', 'Network'], ['B', 'Network, microphone'], ['C', 'Network'], ['D', '']].map(([n, uses]) => ({ panel: panel(n), shard: shard('photos', 'install', { uses }) }));
  assert.deepEqual(same(on, 'uses'), [{ text: 'Network', names: ['A', 'C'] }, { text: 'Network, microphone', names: ['B'] }]);
  assert.equal(same(on, 'ask').length, 1);
});

test('installing one sends back the offer the person saw; still going, a lost answer and a refusal are apart', async () => {
  const r = recorder(answer(200, { ok: true }));
  assert.deepEqual(await installShard(panel('A'), 'T', shard('photos', 'install'), r.fetch), { ok: true });
  assert.equal(r.calls[0].url, 'http://a.local:8099/manage/api/shards');
  assert.equal(r.calls[0].body, 'id=photos&offer=install+photos&uses=Uses+%C2%B7+Network');
  assert.deepEqual(await installShard(panel('A'), 'T', shard('photos', 'install'), answer(202, { pending: true })), { pending: true });
  assert.deepEqual(await installShard(panel('A'), 'T', shard('photos', 'install'), async () => { throw new TypeError('gone'); }), { pending: true });
  assert.deepEqual(await installShard(panel('A'), 'T', shard('photos', 'install'), answer(409, { problem: 'No space left.' })), { why: 'No space left.' });
  const none = recorder(answer(200, { ok: true }));
  assert.ok((await installShard(panel('A', [], { trusted: false }), 'T', shard('photos', 'install'), none.fetch)).why);
  assert.equal(none.calls.length, 0);
});

test("a backup carries the panel's name in Home Assistant; anything else isn't one", async () => {
  const file = { glassworks: 'settings-backup', format: 1, panel: { name: 'Glassworks Panel', version: '1.2.0' }, settings: [] };
  const got = JSON.parse(await backupOf(panel('Kitchen'), 'T', answer(200, file)));
  assert.deepEqual(got.panel, { name: 'Kitchen', version: '1.2.0' });
  assert.equal(await backupOf(panel('Kitchen'), 'T', answer(200, { hello: 1 })), null);
  assert.equal(await backupOf(panel('Kitchen'), 'T', answer(500, 'x')), null);
});

test('file names are safe and never the same twice', () => {
  const taken = new Set();
  assert.equal(fileName('Kitchen panel', taken), 'kitchen-panel.json');
  assert.equal(fileName('Kitchen / panel', taken), 'kitchen-panel-2.json');
  assert.equal(fileName('../../etc', taken), 'etc.json');
  assert.equal(fileName('Küche', taken), 'küche.json');
  assert.equal(fileName('💡', taken), 'panel.json');
});

test('the zip has the parts and sums a zip reader checks', () => {
  const z = zip([['a.json', '{}'], ['b.json', 'hi']], new Date(2026, 11, 24, 9, 30, 10));
  const v = new DataView(z.buffer);
  assert.equal(v.getUint32(0, true), 0x04034b50);
  // The known CRC-32 of "{}" and its sizes.
  assert.deepEqual([v.getUint32(14, true), v.getUint32(18, true), v.getUint32(22, true)], [0xa3a6bf43, 2, 2]);
  const end = z.length - 22;
  assert.equal(v.getUint32(end, true), 0x06054b50);
  assert.equal(v.getUint16(end + 10, true), 2);
  const index = v.getUint32(end + 16, true);
  assert.equal(v.getUint32(index, true), 0x02014b50);
  assert.equal(index + v.getUint32(end + 12, true), end);
});

test("a panel's version is the one it said last", () => {
  const p = panel('A', [], { reach: { state: 'up', version: '1.2.0' } });
  assert.equal(versionOf({ ...p, health: health({ version: '1.3.0' }) }), '1.3.0');
  assert.equal(versionOf({ ...p, health: undefined, old: true }), '1.2.0', 'an older one has no health');
  assert.equal(versionOf({ ...p, health: health({ version: undefined }) }), '1.2.0');
});

test('"Restarting…" is over once the panel answers after it, and not before', () => {
  const said = { tone: 'ok', text: 'Restarting', after: doneAfter('restart', 1_000) };
  const p = (asked, more = {}) => panel('A', [], { health: health(more), asked });
  assert.ok(!isOver(said, p(3_000)), 'it had not gone yet');
  assert.ok(isOver(said, p(16_000)));
  assert.ok(!isOver(said, { ...p(16_000), health: undefined }), 'no answer');
  assert.ok(!isOver(said, p(16_000, { update: { version: '1.3.0', installing: true } })), 'still at it');
  assert.ok(!isOver(said, p(16_000, { frameUpdate: { version: '1.1.0', installing: true } })));
  assert.equal(doneAfter('backup', 1_000), null);
  assert.ok(!isOver({ tone: 'ok', text: 'Backed up.', after: null }, p(99_000)), 'a receipt stays');
  assert.ok(!isOver({ tone: 'bad', text: 'No.' }, p(99_000)) && !isOver(null, p(99_000)));
});
