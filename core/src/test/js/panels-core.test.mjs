/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' logic (#466): node --test core/src/test/js/*.test.mjs

import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { test } from 'node:test';
import { readFileSync } from 'node:fs';
import { words, fill, answers, bringBack, chosenOf, isChosen, panelKeep, ACCESS_MS, FORGET_MS, TOKEN_MS, MAX_WAIT_S, SETTINGS_MS, TRIES, WRITE_MS, accepts, backToTheme, copyOver, copyRows, authorizeUrl, hello, localHost, manageOrigin, panelAccess, panelHolds, panelForget, revokeAt, storedFor, tokenRequest, usable, writeSetting, outcome, pair, panelsFrom, picks, pkceChallenge, plan, reachability, readPanel, retrying, sha256, signedOutBy } from '../../main/assets/manage/panels-core.js';

const english = JSON.parse(readFileSync(new URL('../../main/resources/dev/glassworks/i18n/manage/en.json', import.meta.url)));
for (const [k, v] of Object.entries(english)) if (k.startsWith('manage.panels.')) words[k.slice('manage.panels.'.length)] = v;

test('names are plain text, even when they contain placeholders or replacement syntax', () => {
  assert.equal(fill(words.copyTo, { name: '{name} $&' }), 'Copy to {name} $&');
});

const MODEL = 'Panel Hub S1 Plus (Glassworks)';
const device = (id, url, more = {}) => ({ id, name: 'Glassworks Panel', model: MODEL, config_entries: ['esp'], configuration_url: url, area_id: null, disabled_by: null, ...more });
const entries = [{ entry_id: 'esp', domain: 'esphome' }, { entry_id: 'ma', domain: 'music_assistant' }];

test('a panel is a device whose Visit link is a Manage page on 8099', () => {
  assert.equal(manageOrigin('http://192.0.2.41:8099'), 'http://192.0.2.41:8099');
  assert.equal(manageOrigin('http://192.0.2.41:8099/'), 'http://192.0.2.41:8099');
  assert.equal(manageOrigin('http://[fd00::41]:8099'), 'http://[fd00::41]:8099');
  for (const no of [null, '', 'http://192.0.2.41', 'http://192.0.2.41:6052', 'https://192.0.2.41:8099', 'http://192.0.2.41:8099/config', 'http://u:p@192.0.2.41:8099', 'homeassistant://navigate/x']) {
    assert.equal(manageOrigin(no), null, String(no));
  }
});

test('the panels, from the device registry: ESPHome devices with a Manage link and a model; Music Assistant copies, other integrations and disabled ones left out', () => {
  const devices = [
    device('b', 'http://192.0.2.42:8099', { name_by_user: 'Bedroom panel', area_id: 'bedroom' }),
    device('a', 'http://192.0.2.41:8099', { name: 'Aqara S1 Plus', area_id: 'kitchen' }),
    // Music Assistant makes a device for a panel's player, with the same model and no Visit link.
    device('ma', null, { name: 'S1 Panel', config_entries: ['ma'] }),
    // Another integration's device with a Visit link on 8099 isn't an ESPHome panel.
    device('other', 'http://192.0.2.44:8099', { config_entries: ['ma'] }),
    device('nomodel', 'http://192.0.2.45:8099', { model: null }),
    device('off', 'http://192.0.2.43:8099', { disabled_by: 'user' }),
    device('dup', 'http://192.0.2.41:8099/'),
    device('esp', 'http://192.0.2.50'),
  ];
  const areas = [{ area_id: 'kitchen', name: 'Kitchen' }, { area_id: 'bedroom', name: 'Bedroom' }];
  const got = panelsFrom(devices, areas, '192.0.2.42:8099', entries);
  assert.ok(got.every((p) => p.local === false), 'TEST-NET addresses are public: listed, but not local');
  assert.equal(panelsFrom([device('l', 'http://kitchen-panel.local:8099')], [], '', entries)[0].local, true);
  assert.deepEqual(got.map((p) => [p.name, p.area, p.origin, p.model, p.self]), [
    ['Bedroom panel', 'Bedroom', 'http://192.0.2.42:8099', MODEL, true],
    ['Aqara S1 Plus', 'Kitchen', 'http://192.0.2.41:8099', MODEL, false],
  ]);
  assert.deepEqual(panelsFrom(devices, areas, '', []), [], 'no ESPHome entries, no panels');
});

test("HA's login page for this page: client id and redirect on the page's own origin", () => {
  const u = new URL(authorizeUrl('http://192.0.2.10:8123/', 'http://192.0.2.41:8099', 'abc', 'chal'));
  assert.equal(u.searchParams.get('code_challenge'), 'chal');
  assert.equal(u.searchParams.get('code_challenge_method'), 'S256');
  assert.equal(u.origin + u.pathname, 'http://192.0.2.10:8123/auth/authorize');
  assert.equal(u.searchParams.get('client_id'), 'http://192.0.2.41:8099/');
  assert.equal(u.searchParams.get('redirect_uri'), 'http://192.0.2.41:8099/panels');
  assert.equal(u.searchParams.get('state'), 'abc');
  assert.equal(u.searchParams.get('response_type'), 'code');
});

const panel = (version, sections) => ({ api: 1, name: 'Glassworks Panel', version, sections });
const sec = (id, title, items) => ({ id, title, items });
const sw = (key, value) => ({ key, title: key, kind: 'switch', value, shown: value === 'on' ? 'On' : 'Off' });
const dur = (key, value, choices) => ({ key, title: key, kind: 'duration', value: String(value), shown: 'After ' + value + ' s', choices });
const choice = (key, value, ids) => ({ key, title: key, kind: 'choice', value, shown: value, options: ids.map((i) => [i, i]) });

test('copying sends only what differs and the other panel can take; the rest says why', () => {
  const kitchen = panel('0.9.2', [
    sec('screen', 'Screen', [sw('Full screen', 'on'), dur('Turn off when idle', 300, [30, 60, 120, 300, 0]), sw('Night dimming', 'on')]),
    sec('assist', 'Voice', [sw('on', 'on'), choice('Wake word', 'hey_jarvis', ['okay_nabu', 'hey_jarvis'])]),
    sec('camera', 'Camera', [{ key: 'Stream sign-in', title: 'Stream sign-in', kind: 'sign-in', set: true }]),
    sec('radio', 'Radio', [sw('on', 'on')]),
  ]);
  const bedroom = panel('0.9.1', [
    sec('screen', 'Screen', [sw('Full screen', 'on'), dur('Turn off when idle', 120, [30, 60, 120, 0])]),
    sec('assist', 'Voice', [sw('on', 'off'), choice('Wake word', 'okay_nabu', ['okay_nabu'])]),
    sec('camera', 'Camera', [{ key: 'Stream sign-in', title: 'Stream sign-in', kind: 'sign-in', set: false }]),
    sec('dashboard', 'Home Assistant & dashboard', [sw('Full screen', 'off')]),
  ]);
  const { rows, same } = plan(kitchen, bedroom);
  assert.equal(same, 1, 'Full screen matches');
  const by = Object.fromEntries(rows.map((r) => [r.label, r]));
  assert.deepEqual(rows.filter((r) => r.state === 'send').map((r) => [r.section, r.key, r.value]), [['assist', 'on', 'on']]);
  assert.equal(by['Screen › Turn off when idle'].state, 'cant', "300 s isn't one of the bedroom's choices");
  assert.equal(by['Screen › Night dimming'].state, 'missing', "the bedroom's version doesn't have it");
  assert.equal(by['Voice › Wake word'].state, 'cant', 'an option its version lacks');
  assert.equal(by['Camera › Stream sign-in'].state, 'skip');
  assert.equal(by['Radio › On/off'].state, 'missing', 'no radio there');
  assert.equal(by['Voice › On/off'].to, 'Off');
  assert.equal(by['Voice › On/off'].from, 'On');
  assert.ok(!rows.some((r) => r.section === 'dashboard'), "nothing the kitchen lacks is touched");
});

const IDLE = 'Turn off when idle';
const WAKE = "Wake when someone's near";
/** A panel's Screen page as the API lists it: its sleep mode (null: from before it), the old rows, and how dark Dim gets. */
const sleeper = (mode, idle, wake, dim = '5') => panel('1.3', [sec('screen', 'Screen', [
  ...(mode === null ? [] : [{ key: 'sleep_mode', title: 'Sleep mode', path: 'Sleep mode', kind: 'choice', value: mode, shown: mode, options: [['off', 'Off'], ['dim', 'Dim'], ['none', 'None']] }]),
  dur(IDLE, idle, [60, 120, 300, 0]), sw(WAKE, wake),
  ...(mode === null ? [] : [{ key: 'dim_brightness', title: 'Dim to', kind: 'slider', value: dim, min: '0', max: '50', step: '5', shown: dim + ' %' }]),
])]);
const sent = (from, to) => plan(from, to).rows.filter((r) => r.state === 'send').map((r) => [r.key, r.value]);

test('Wake sound copies both ways using the receiving panel’s key', () => {
  const stable = 'On screen/Wake sound';
  const beta = 'sounds/wake-sound';
  const voice = (version, key, value, id = 'assist') => panel(version, [sec(id, 'Voice', [sw(key, value)])]);
  const now = voice('1.3.0', stable, 'on');
  for (const [version, key] of [['1.2.0', stable], ['1.3.0-beta.2', beta]]) {
    const older = voice(version, key, 'off');
    assert.deepEqual(sent(now, older), [[key, 'on']]);
    assert.deepEqual(sent(older, now), [[stable, 'off']]);
  }
  assert.equal(plan(voice('1.2', stable, 'on', 'other'), voice('1.3', beta, 'off', 'other')).rows[0].state, 'missing');
});

test('what is unchecked for a copy stays so, and a difference nobody has seen comes unchecked', () => {
  const row = (key, value) => ({ section: 'screen', key, state: 'send', value });
  const on = (m) => Object.fromEntries([...m].map(([k, v]) => [k.split('\n')[1], v.on]));
  const first = picks(undefined, [row('Full screen', 'on'), row('Range', '1.2')]);
  assert.deepEqual(on(first), { 'Full screen': true, Range: true }, 'the first time, all of them');
  first.get('screen\nFull screen').on = false;
  const later = picks(first, [row('Full screen', 'on'), row('Range', '1.9'), row('Lock', 'off')]);
  assert.deepEqual(on(later), { 'Full screen': false, Range: false, Lock: false }, 'another value to send than the one seen is new too');
  assert.deepEqual(on(picks(first, [row('Range', '1.2')])), { Range: true }, 'the same again is as it was');
  const voice = (on) => panel('1.3', [sec('assist', 'Voice', [sw('on', on), ...(on === 'on' ? [choice('Wake word', on === 'on' ? 'jarvis' : 'nabu', ['nabu', 'jarvis'])] : [])])]);
  const other = panel('1.3', [sec('assist', 'Voice', [sw('on', 'on'), choice('Wake word', 'nabu', ['nabu', 'jarvis'])])]);
  const before = picks(undefined, plan(voice('on'), voice('off')).rows);
  before.get('assist\nWake word').on = false;
  assert.deepEqual(on(before), { on: true, 'Wake word': false }, 'one that comes with another has its box too');
  assert.deepEqual(on(picks(before, plan(voice('on'), other).rows)), { 'Wake word': false }, 'and keeps it once it is there by itself');
  before.get('assist\nWake word').on = true;
  assert.deepEqual(on(picks(before, plan(voice('on'), other).rows)), { 'Wake word': true }, 'the same value as the one seen');
  const gone = picks(picks(first, []), [row('Range', '1.2')]);
  assert.deepEqual(on(gone), { Range: false }, 'gone and back is new');
});

test('a copy is between two panels by their address, whichever read of them the card was drawn with', () => {
  const p = (name) => ({ origin: 'http://' + name, name, local: true, trusted: true, settings: { sections: [] } });
  const old = [p('kitchen'), p('bedroom'), p('study')];
  const now = [p('kitchen'), p('bedroom'), p('study')];
  const names = (from, to) => pair(now, from, to).map((x) => { assert.ok(now.includes(x), 'as it is now'); return x.name; });
  assert.deepEqual(names(), ['kitchen', 'bedroom']);
  assert.deepEqual(names(now[2], old[1]), ['study', 'bedroom'], 'the other end stays');
  assert.deepEqual(names(now[1], old[1]), ['bedroom', 'kitchen'], 'never to itself');
  assert.equal(pair(now.slice(0, 1))[1], undefined);
});

test('a dimming panel copied to one that turns off or stays on brings how dark it gets (#5399)', () => {
  for (const dim of ['0', '20']) {
    assert.deepEqual(sent(sleeper('dim', 300, 'on', dim), sleeper('off', 120, 'on')), [['sleep_mode', 'dim'], [IDLE, '300'], ['dim_brightness', dim]]);
    assert.deepEqual(sent(sleeper('dim', 300, 'on', dim), sleeper('none', 0, 'off')), [['sleep_mode', 'dim'], [IDLE, '300'], ['dim_brightness', dim]]);
  }
});

test("a panel's sleep mode goes along without the old rows it replaced", () => {
  assert.deepEqual(sent(sleeper('off', 300, 'off'), sleeper('none', 0, 'off')), [['sleep_mode', 'off'], [IDLE, '300']]);
  assert.deepEqual(sent(sleeper('off', 300, 'off'), sleeper('off', 300, 'on')), [], 'the old switch alone would keep the screen on');
  assert.deepEqual(sent(sleeper('none', 0, 'off'), sleeper('off', 300, 'on')), [['sleep_mode', 'none']]);
});

test("a dimming panel's sleep settings stay off one that can't dim, and the page says so", () => {
  const noDim = sleeper('off', 60, 'on');
  noDim.sections[0].items[0].options = [['off', 'Off'], ['none', 'None']];
  for (const to of [sleeper(null, 0, 'off'), sleeper(null, 120, 'on'), noDim]) {
    const { rows } = plan(sleeper('dim', 300, 'on', '0'), to);
    assert.deepEqual(rows.filter((r) => r.key !== 'dim_brightness').map((r) => [r.key, r.label, r.state]), [['sleep_mode', 'Screen › Sleep mode', 'cantDim']]);
  }
  assert.deepEqual(sent(sleeper('off', 300, 'on'), sleeper(null, 0, 'off')), [[IDLE, '300'], [WAKE, 'on']], 'one that turns off still brings them');
});

test("what a panel can't dim and what is each panel's own each say their own reason", () => {
  const from = sleeper('dim', 300, 'on', '0'), to = sleeper(null, 120, 'on');
  const turned = { ...choice('Rotation', 'left', ['left', 'right']), copy: false };
  for (const p of [from, to]) p.sections[0].items.push({ ...turned });
  const said = () => plan(from, to).rows.filter((r) => r.key !== 'dim_brightness').map((r) => [r.key, r.state, r.why]);
  const both = [['sleep_mode', 'cantDim', undefined], ['Rotation', 'own', words.ownRotation]];
  assert.deepEqual(said(), both);
  from.sections[0].items.find((i) => i.key === 'sleep_mode').copy = false;
  from.sections[0].items.find((i) => i.key === IDLE).copy = false;
  assert.deepEqual(said(), both, "a sleep row says that it can't dim, whatever else holds it back");
});

test('a panel from before Sleep mode means Off when its screen turns off, None when it stays on', () => {
  const [row] = plan(sleeper(null, 300, 'on'), sleeper('dim', 300, 'on')).rows;
  assert.deepEqual([row.key, row.state, row.value, row.label, row.from], ['sleep_mode', 'send', 'off', 'Screen › Sleep mode', 'Off']);
  assert.deepEqual(sent(sleeper(null, 300, 'on'), sleeper('none', 0, 'off')), [['sleep_mode', 'off'], [IDLE, '300']]);
  assert.deepEqual(sent(sleeper(null, 0, 'off'), sleeper('dim', 300, 'on')), [['sleep_mode', 'none']], 'and None when it stays on');
  assert.deepEqual(sent(sleeper(null, 300, 'on'), sleeper(null, 0, 'off')), [[IDLE, '300'], [WAKE, 'on']]);
});

/** What a panel of each version makes of its Screen rows (CoreSettings.kt): the saved mode, seconds and switch for waking. */
class Screen {
  constructor(v, mode, idle, wake = true) { Object.assign(this, { v, mode, idle, wake }); }
  get does() { return this.mode === 'always' || this.idle === 0 ? 'none' : this.mode === 'dim' ? 'dim' : 'off'; }
  get rows() {
    const p = sleeper(this.v < 1.3 ? null : this.does, this.mode === 'always' ? 0 : this.idle, this.mode !== 'always' && this.wake ? 'on' : 'off');
    if (this.v < 1.3) p.sections[0].items.reverse(); // the switch came first
    return p;
  }
  sleeps() { if (this.v < 1.3 || this.mode !== 'dim') this.mode = 'presence'; }
  set(key, value) {
    if (key === IDLE) { this.idle = Number(value); if (this.idle > 0) this.sleeps(); else if (this.v >= 1.3) this.mode = 'always'; }
    else if (key === WAKE) { if (value === 'on') { if (this.v < 1.3 || this.idle > 0) this.sleeps(); this.wake = true; } else this.mode = 'always'; }
    else if (key === 'sleep_mode' && value === 'none') this.mode = 'always';
    else if (key === 'sleep_mode') { this.idle ||= 120; this.mode = value === 'dim' ? 'dim' : 'presence'; this.wake = true; }
  }
}

test("after a copy the other panel's screen does what this one's did", () => {
  const sources = {
    '1.2.0, time 0, wake on': () => new Screen(1.2, 'presence', 0), '1.2.0, time 0, wake off': () => new Screen(1.2, 'always', 300),
    '1.2.0, time 300, wake on': () => new Screen(1.2, 'presence', 300), '1.2.0, time 300, wake off': () => new Screen(1.2, 'presence', 300, false),
    '1.3 Off': () => new Screen(1.3, 'presence', 300), '1.3 Off, wake off': () => new Screen(1.3, 'presence', 300, false),
    '1.3 Dim': () => new Screen(1.3, 'dim', 300), '1.3 None': () => new Screen(1.3, 'always', 300),
    '1.3 None by time 0': () => new Screen(1.3, 'presence', 0), '1.3 None by time 0 on Dim': () => new Screen(1.3, 'dim', 0),
  };
  const targets = {
    '1.2.0 as new': () => new Screen(1.2, 'always', 120), '1.2.0 that turns off': () => new Screen(1.2, 'presence', 120),
    '1.3 as new': () => new Screen(1.3, 'always', 120), '1.3 Off': () => new Screen(1.3, 'presence', 120), '1.3 Dim': () => new Screen(1.3, 'dim', 120),
    '1.3 None': () => new Screen(1.3, 'always', 0), '1.3 None by time 0': () => new Screen(1.3, 'presence', 0),
  };
  const wrong = [];
  for (const [f, from] of Object.entries(sources)) for (const [t, make] of Object.entries(targets)) {
    const to = make();
    for (const [key, value] of sent(from().rows, to.rows)) to.set(key, value);
    // 1.2.0 can't dim: it goes on as it did.
    const want = from().does === 'dim' && to.v < 1.3 ? make().does : from().does;
    if (to.does !== want) wrong.push(`${f} onto ${t}: ${to.does}, not ${want}`);
  }
  assert.deepEqual(wrong, []);
});

test('a setting whose kind changed between versions is not sent', () => {
  const a = panel('2', [sec('screen', 'Screen', [sw('Brightness', 'on')])]);
  const b = panel('1', [sec('screen', 'Screen', [{ key: 'Brightness', kind: 'slider', value: '0.5', min: '0', max: '1', step: '0.1', shown: '50 %' }])]);
  assert.equal(plan(a, b).rows[0].state, 'missing');
});

test('what a panel can take', () => {
  assert.ok(accepts({ kind: 'slider', min: '0', max: '2.5' }, '2.5'));
  assert.ok(!accepts({ kind: 'slider', min: '0', max: '2.5' }, '3'));
  assert.ok(!accepts({ kind: 'slider', min: '0', max: '2.5' }, 'x'));
  assert.ok(accepts({ kind: 'duration', choices: [0, 60] }, '0'));
  assert.ok(accepts({ kind: 'text' }, 'anything'));
});

test("a panel's answers, in the page's words", () => {
  assert.deepEqual(outcome(200, { ok: true, restart: true }), { state: 'done', restart: true });
  assert.deepEqual(outcome(202, { pending: true }), { state: 'pending' });
  assert.equal(outcome(409, { ask: { title: 'Turn the radio off?', id: 'one-shot' } }).ask.id, 'one-shot');
  assert.equal(outcome(422, { problem: 'Pick one of the choices.' }).why, 'Pick one of the choices.');
  assert.equal(outcome(404, { missing: true }).state, 'failed');
  assert.equal(outcome(500, null).why, "That panel didn't take it (500).");
  assert.deepEqual(reachability(200, { api: 1, version: '0.9.2' }), { state: 'up', version: '0.9.2' });
  assert.equal(reachability(401, { problem: 'Home Assistant didn\'t confirm this sign-in. Sign in again.' }).state, 'refused');
  assert.equal(reachability(404, null).why, 'It refused (404).');
});

test('PKCE: S256 of the verifier, as RFC 7636 appendix B has it; SHA-256 matches node on every padding length', () => {
  assert.equal(pkceChallenge('dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk'), 'E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM');
  for (let n = 0; n < 200; n++) {
    const b = randomBytes(n);
    assert.equal(Buffer.from(sha256(new Uint8Array(b))).toString('hex'), createHash('sha256').update(b).digest('hex'), 'length ' + n);
  }
});

/** A fake network: each host's answers, and every request's Authorization header. */
function net(hosts) {
  const seen = [];
  const fetchFn = async (url, init) => {
    const u = new URL(url);
    seen.push([u.host, u.pathname, (init.headers || {}).Authorization || null]);
    const h = hosts[u.host];
    if (!h) throw new TypeError('Failed to fetch');
    const [status, body, extra] = h(u.pathname);
    return { status, json: async () => body, headers: { get: (k) => (extra || {})[k.toLowerCase()] ?? null } };
  };
  return { seen, fetchFn };
}

const settings = { api: 1, version: '0.9.2', sections: [] };
const panelAt = (host) => ({ origin: 'http://' + host, host, model: MODEL, local: localHost(new URL('http://' + host).hostname) });
const noWait = async () => {};

test('the token goes only to a device that answers its hello as the panel the registry lists', async () => {
  const { seen, fetchFn } = net({
    'kitchen-panel.local:8099': (path) => (path === '/manage/api/hello' ? [200, { api: 1, glassworks: true, model: MODEL }] : [200, settings]),
    // Answers on 8099, but as something else: a camera, or a panel the registry lists with another model.
    'garage-panel.local:8099': (path) => (path === '/manage/api/hello' ? [200, { api: 1, glassworks: true, model: 'Pixel Tablet (Glassworks)' }] : [200, settings]),
    'hall-panel.local:8099': () => [404, null],
  });
  const ok = await readPanel(panelAt('kitchen-panel.local:8099'), 'TOKEN', fetchFn);
  assert.equal(ok.reach.state, 'up');
  assert.ok(ok.trusted);
  const other = await readPanel(panelAt('garage-panel.local:8099'), 'TOKEN', fetchFn);
  assert.equal(other.reach.state, 'stranger');
  assert.ok(!other.trusted);
  assert.equal((await readPanel(panelAt('hall-panel.local:8099'), 'TOKEN', fetchFn)).reach.state, 'stranger');
  assert.equal((await readPanel(panelAt('bedroom-panel.local:8099'), 'TOKEN', fetchFn)).reach.state, 'down');
  assert.deepEqual(seen.filter(([, , auth]) => auth).map(([host, path]) => host + path), ['kitchen-panel.local:8099/manage/api/settings'], 'the token went to the matching panel only');
  assert.ok(seen.every(([, path, auth]) => path !== '/manage/api/hello' || auth === null), 'hello never carries the token');
});

test("a hello matches only Glassworks' own answer with the registry's model", () => {
  const p = panelAt('kitchen-panel.local:8099');
  assert.ok(hello(p, { glassworks: true, model: MODEL }));
  for (const no of [null, {}, { model: MODEL }, { glassworks: 'yes', model: MODEL }, { glassworks: true, model: MODEL + ' ' }, { glassworks: true }]) assert.ok(!hello(p, no), JSON.stringify(no));
  assert.ok(!hello({ ...p, model: undefined }, { glassworks: true, model: undefined }));
});

test('which hosts are on the local network: the panel API\'s own rule', () => {
  for (const yes of ['10.0.0.41', '172.16.0.1', '172.31.255.254', '192.168.1.20', '127.0.0.1', '169.254.3.4', 'localhost', 'kitchen-panel.local', 'Kitchen-Panel.LOCAL.',
    '[::1]', '[fe80::1]', '[febf::1]', '[fd00::41]', '[fc00::1]']) assert.ok(localHost(yes), yes);
  for (const no of ['', null, '192.0.2.41', '203.0.113.7', '172.32.0.1', '172.15.0.1', '8.8.8.8', '10.0.0.41.evil.example', 'local', '.local', 'panel.lan',
    'homeassistant.example', '[2001:db8::1]', '[fec0::1]', '[::ffff:10.0.0.1]', '999.1.1.1']) assert.ok(!localHost(no), String(no));
});

test('a panel off the local network gets nothing: no hello, no token', async () => {
  const { seen, fetchFn } = net({ '203.0.113.7:8099': () => [200, { api: 1, glassworks: true, model: MODEL }] });
  const r = await readPanel(panelAt('203.0.113.7:8099'), 'TOKEN', fetchFn, 6_000, noWait);
  assert.equal(r.reach.state, 'remote');
  assert.ok(!r.trusted);
  assert.deepEqual(seen, [], 'not contacted at all');
});

test("a busy panel's 503 with Retry-After is tried again, a bounded number of times", async () => {
  let n = 0;
  const { fetchFn } = net({ 'kitchen-panel.local:8099': (path) => (path === '/manage/api/hello' ? [200, { api: 1, glassworks: true, model: MODEL }]
    : ++n <= 2 ? [503, { problem: 'busy' }, { 'retry-after': '2' }] : [200, settings]) });
  const waits = [];
  const ok = await readPanel(panelAt('kitchen-panel.local:8099'), 'TOKEN', fetchFn, 6_000, async (ms) => waits.push(ms));
  assert.equal(ok.reach.state, 'up', 'the third try answered');
  assert.deepEqual(waits, [2000, 2000]);

  let calls = 0;
  const always = await retrying(async () => (calls++, { status: 503, headers: { get: () => '30' } }), async (ms) => waits.push(ms));
  assert.equal(always.status, 503);
  assert.equal(calls, 2, 'one wait of 5 s uses the whole budget: no third try');
  assert.deepEqual(waits.slice(2), [5000], 'a long Retry-After waits at most 5 s in all');

  const split = [];
  let tries = 0;
  await retrying(async () => (tries++, { status: 503, headers: { get: () => '4' } }), async (ms) => split.push(ms));
  assert.deepEqual(split, [4000, 1000], 'the waits together stay within the budget');
  assert.equal(tries, TRIES);
  assert.equal(split.reduce((a, b) => a + b, 0), MAX_WAIT_S * 1000);

  let once = 0;
  await retrying(async () => (once++, { status: 503, headers: { get: () => null } }), noWait);
  assert.equal(once, 1, 'no Retry-After, no retry');
  let ok200 = 0;
  await retrying(async () => (ok200++, { status: 200, headers: { get: () => '1' } }), noWait);
  assert.equal(ok200, 1);
});

test('only a local, trusted panel with settings is usable, whatever the list holds', async () => {
  const ok = { local: true, trusted: true, settings: settings };
  assert.ok(usable(ok));
  for (const no of [null, {}, { ...ok, local: false }, { ...ok, local: 'yes' }, { ...ok, trusted: false }, { ...ok, trusted: 1 }, { ...ok, settings: null }])
    assert.ok(!usable(no), JSON.stringify(no));

  // A list as the page holds it, even with remote entries that somehow carry trust and settings: after readPanel,
  // nothing off the local network is usable, trusted or has settings.
  const { seen, fetchFn } = net({
    'kitchen-panel.local:8099': (path) => (path === '/manage/api/hello' ? [200, { api: 1, glassworks: true, model: MODEL }] : [200, settings]),
    '203.0.113.7:8099': (path) => (path === '/manage/api/hello' ? [200, { api: 1, glassworks: true, model: MODEL }] : [200, settings]),
  });
  const list = await Promise.all([
    panelAt('kitchen-panel.local:8099'),
    { ...panelAt('203.0.113.7:8099'), trusted: true, settings },
    { ...panelAt('kitchen-panel.local:8099'), local: false, trusted: true, settings },
  ].map((p) => readPanel(p, 'TOKEN', fetchFn, 6_000, noWait)));
  const offLan = list.filter((p) => !localHost(new URL(p.origin).hostname) || p.local !== true);
  assert.equal(offLan.length, 2);
  for (const p of offLan) assert.ok(!p.trusted && !p.settings && !usable(p), JSON.stringify(p));
  assert.deepEqual(list.map(usable), [true, false, false]);
  assert.ok(!seen.some(([host]) => host === '203.0.113.7:8099'));
});

test("a panel that answered hello is never Down: each settings answer is said as what it is", async () => {
  const hi = [200, { api: 1, glassworks: true, model: MODEL }];
  const at = (settingsAnswer) => net({ 'kitchen-panel.local:8099': (path) => (path === '/manage/api/hello' ? hi : settingsAnswer()) }).fetchFn;
  const read = (fetchFn, settingsMs = 6_000) => readPanel(panelAt('kitchen-panel.local:8099'), 'TOKEN', fetchFn, 6_000, noWait, settingsMs);

  const noHello = await read(net({}).fetchFn);
  assert.deepEqual([noHello.reach.state, noHello.reach.why.startsWith("Can't reach it")], ['down', true], 'no hello: Down');

  const unconfirmed = await read(at(() => [401, { problem: "Home Assistant didn't confirm this sign-in. Sign in again." }]));
  assert.equal(unconfirmed.reach.state, 'refused');
  assert.equal(unconfirmed.reach.why, "This panel couldn't confirm your sign-in with its Home Assistant. It said: Home Assistant didn't confirm this sign-in. Sign in again.");

  const notAdmin = await read(at(() => [403, { problem: "Sam isn't a Home Assistant administrator." }]));
  assert.deepEqual([notAdmin.reach.state, notAdmin.reach.why], ['refused', "Sam isn't a Home Assistant administrator."]);

  const busy = await read(at(() => [503, { problem: 'The panel is still asking Home Assistant about other sign-ins. Try again in a moment.' }, { 'retry-after': '2' }]));
  assert.deepEqual([busy.reach.state, busy.reach.why], ['busy', 'The panel is still asking Home Assistant about other sign-ins. Try again in a moment.']);

  // Its Home Assistant is slow to answer it (the tablet's stalled IPv6 connect, 2026-11-18): hello came back, the read didn't.
  const silent = (url, init) => (url.endsWith('/manage/api/hello') ? Promise.resolve({ status: 200, json: async () => hi[1], headers: { get: () => null } })
    : new Promise((_, no) => init.signal.addEventListener('abort', () => no(new DOMException('aborted', 'AbortError')))));
  const slow = await read(silent, 30);
  assert.equal(slow.reach.state, 'unchecked');
  assert.ok(slow.reach.why.startsWith("It answered, but didn't finish checking your sign-in"), slow.reach.why);
  for (const p of [unconfirmed, notAdmin, busy, slow]) assert.ok(!usable(p), 'none of them gets a Manage or a copy');
});

test('the settings read waits longer than hello: the panel asks its Home Assistant first', () => {
  assert.ok(SETTINGS_MS >= 12_000, String(SETTINGS_MS));
});

test('a copied setting gives up after its timeout and says it may have changed; a network failure says can\'t reach', async () => {
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Kitchen panel', trusted: true, settings };
  const fields = { section: 'screen', key: 'Turn off when idle', value: '60' };
  const seen = [];
  const ok = await writeSetting(p, 'TOKEN', fields, async (url, init) => (seen.push([url, init.method, init.headers.Authorization, String(init.body)]),
    { status: 200, json: async () => ({ ok: true, restart: false }), headers: { get: () => null } }), 1_000, noWait);
  assert.deepEqual(ok, { state: 'done', restart: false });
  assert.deepEqual(seen, [['http://kitchen-panel.local:8099/manage/api/settings', 'POST', 'Bearer TOKEN', 'section=screen&key=Turn+off+when+idle&value=60']]);

  const silent = (url, init) => new Promise((_, no) => init.signal.addEventListener('abort', () => no(new DOMException('aborted', 'AbortError'))));
  const late = await writeSetting(p, 'TOKEN', fields, silent, 30, noWait);
  assert.deepEqual(late, { state: 'failed', unreachable: true, why: "Kitchen panel didn't answer in time. The setting may have changed: check its page." });

  const gone = await writeSetting(p, 'TOKEN', fields, async () => { throw new TypeError('Failed to fetch'); }, 1_000, noWait);
  assert.deepEqual(gone, { state: 'failed', unreachable: true, why: "Can't reach Kitchen panel." });
});

test('sign-out counts as done only when Home Assistant says so', async () => {
  const calls = [];
  const with_ = (status) => async (url, init) => (calls.push([url, String(init.body)]), { status });
  assert.equal(await revokeAt('http://192.0.2.10:8123', 'REFRESH', with_(200)), true);
  assert.deepEqual(calls[0], ['http://192.0.2.10:8123/auth/revoke', 'token=REFRESH']);
  assert.equal(await revokeAt('http://192.0.2.10:8123', 'REFRESH', with_(500)), false);
  assert.equal(await revokeAt('http://192.0.2.10:8123', 'REFRESH', async () => { throw new TypeError('Failed to fetch'); }), false);
});

test('writeSetting sends nothing to a panel that is not usable now', async () => {
  const sent = [];
  const fetchFn = async (url) => (sent.push(url), { status: 200, json: async () => ({ ok: true }), headers: { get: () => null } });
  const base = { ...panelAt('kitchen-panel.local:8099'), name: 'Kitchen panel', trusted: true, settings };
  for (const p of [{ ...base, local: false }, { ...base, trusted: false }, { ...base, settings: null }, { ...panelAt('203.0.113.7:8099'), name: 'Office panel', trusted: true, settings }]) {
    const o = await writeSetting(p, 'TOKEN', { section: 's', key: 'k', value: 'v' }, fetchFn, 1_000, noWait);
    assert.equal(o.state, 'failed');
    assert.ok(o.why.startsWith('Not sent: '), o.why);
  }
  assert.deepEqual(sent, [], 'no request at all');
});

test('a body that stalls after the headers still times out, for reads and writes', { timeout: 5_000 }, async () => {
  const stall = (url, init) => Promise.resolve({
    status: 200, headers: { get: () => null },
    json: () => (url.endsWith('/manage/api/hello') ? Promise.resolve({ api: 1, glassworks: true, model: MODEL }) : new Promise(() => {})),
  });
  const read = await readPanel(panelAt('kitchen-panel.local:8099'), 'TOKEN', stall, 1_000, noWait, 30);
  assert.equal(read.reach.state, 'unchecked');
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Kitchen panel', trusted: true, settings };
  const write = await writeSetting(p, 'TOKEN', { section: 's', key: 'k', value: 'v' }, stall, 30, noWait);
  assert.equal(write.state, 'failed');
  assert.ok(write.unreachable && write.why.includes('may have changed'), write.why);
});

test('a copy stops at the first write the panel does not answer; the rest are not sent', async () => {
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Bedroom panel', trusted: true, settings };
  const rows = ['a', 'b', 'c'].map((k) => ({ section: 'screen', key: k, value: '1' }));
  let calls = 0;
  const firstOk = async () => (++calls === 1 ? { status: 200, headers: { get: () => null }, json: async () => ({ ok: true }) } : (() => { throw new TypeError('Failed to fetch'); })());
  const r = await copyRows(p, 'TOKEN', [...rows, { section: 'screen', key: 'd', value: '1' }], null, firstOk, 1_000, noWait);
  assert.equal(calls, 2, 'one more after the failure? no: it stops at the failed one');
  assert.deepEqual([...r.values()].map((o) => o.state), ['done', 'failed', 'failed', 'failed']);
  assert.equal(r.get('screen\nb').why, "Can't reach Bedroom panel.");
  assert.equal(r.get('screen\nc').why, 'Not sent: Bedroom panel stopped answering.');

  const bodies = [];
  await copyRows(p, 'TOKEN', rows.slice(0, 1), new Map([['screen\na', 'ask-1']]), async (u, init) => (bodies.push(String(init.body)), { status: 200, headers: { get: () => null }, json: async () => ({ ok: true }) }), 1_000, noWait);
  assert.deepEqual(bodies, ['section=screen&key=a&value=1&answer=ask-1'], 'a question is answered with its one-shot id');
});

test("a slider value off the other panel's steps isn't sent: it would be snapped to another value", () => {
  const slider = { kind: 'slider', min: '0', max: '1', step: '0.5' };
  assert.ok(accepts(slider, '0.5'));
  assert.ok(accepts(slider, '1'));
  assert.ok(!accepts(slider, '0.7'), '0.7 would land as 0.5');
  assert.ok(accepts({ kind: 'slider', min: '0', max: '2.5', step: '0.1' }, '1.2'), 'float steps still match');
  assert.ok(accepts({ kind: 'slider', min: '0', max: '2.5', step: '0' }, '1.234'), 'no step: any value in range');
  const from = panel('2', [sec('screen', 'Screen', [{ key: 'Range', kind: 'slider', value: '0.7', shown: '0.7', min: '0', max: '1', step: '0.1' }])]);
  const to = panel('1', [sec('screen', 'Screen', [{ key: 'Range', kind: 'slider', value: '0', shown: '0', min: '0', max: '1', step: '0.5' }])]);
  assert.equal(plan(from, to).rows[0].state, 'cant');
});

test('sign-out gives up on a Home Assistant that never answers, and says so', { timeout: 5_000 }, async () => {
  // Never answers, and ignores the abort too: the page's own timer must still end the wait.
  const silent = () => new Promise(() => {});
  assert.equal(await revokeAt('http://192.0.2.10:8123', 'REFRESH', silent, 30), false);
  const headersOnly = async () => ({ status: 200, headers: { get: () => null }, json: () => new Promise(() => {}) });
  assert.equal(await revokeAt('http://192.0.2.10:8123', 'REFRESH', headersOnly, 30), true, 'a 200 is an answer even if its empty body never ends');
});

test('a copy stops sending when the person signs out during it', async () => {
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Bedroom panel', trusted: true, settings };
  const rows = ['a', 'b', 'c'].map((k) => ({ section: 'screen', key: k, value: '1' }));
  let signedOut = false;
  const sent = [];
  const fetchFn = async (u, init) => { sent.push(String(init.body)); signedOut = true; return { status: 200, headers: { get: () => null }, json: async () => ({ ok: true }) }; };
  const r = await copyRows(p, 'TOKEN', rows, null, fetchFn, 1_000, noWait, () => signedOut);
  assert.equal(sent.length, 1, 'nothing more after the sign-out');
  assert.deepEqual([...r.keys()], ['screen\na']);
});

test('a sign-out during a busy wait sends no further try', async () => {
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Bedroom panel', trusted: true, settings };
  let signedOut = false;
  let posts = 0;
  const busy = async () => (posts++, { status: 503, headers: { get: () => '2' }, json: async () => ({ problem: 'busy' }) });
  const o = await writeSetting(p, 'TOKEN', { section: 's', key: 'k', value: 'v' }, busy, 1_000, async () => { signedOut = true; }, () => signedOut);
  assert.equal(posts, 1, 'the retry after the wait was not sent');
  assert.equal(o.state, 'failed');
  let calls = 0;
  await retrying(async () => (calls++, { status: 503, headers: { get: () => '1' } }), noWait, () => false);
  assert.equal(calls, TRIES, 'without a sign-out, the retries still run');
});

test("Home Assistant's token exchange has one deadline for the request and its body", { timeout: 5_000 }, async () => {
  const ok = await tokenRequest('http://192.0.2.10:8123', { grant_type: 'refresh_token' }, async (url, init) => {
    assert.equal(url, 'http://192.0.2.10:8123/auth/token');
    assert.equal(String(init.body), 'grant_type=refresh_token');
    return { status: 200, headers: { get: () => null }, json: async () => ({ access_token: 'A', expires_in: 1800 }) };
  }, 1_000);
  assert.equal(ok.access_token, 'A');
  const never = () => new Promise(() => {});
  await assert.rejects(tokenRequest('http://192.0.2.10:8123', {}, never, 30), { message: "Home Assistant didn't answer in time. Try again." });
  const stalledBody = async () => ({ status: 200, headers: { get: () => null }, json: () => new Promise(() => {}) });
  await assert.rejects(tokenRequest('http://192.0.2.10:8123', {}, stalledBody, 30), { message: "Home Assistant didn't answer in time. Try again." });
  await assert.rejects(tokenRequest('http://192.0.2.10:8123', {}, async () => ({ status: 400, headers: { get: () => null }, json: async () => ({ error: 'invalid_grant' }) }), 1_000),
    { message: 'Home Assistant refused the sign-in. Sign in again.' });
  await assert.rejects(tokenRequest('http://192.0.2.10:8123', {}, async () => { throw new TypeError('Failed to fetch'); }, 1_000), { message: "Can't reach Home Assistant. Try again." });
});

test('no request to a panel or to Home Assistant follows a redirect', async () => {
  const modes = [];
  const fetchFn = async (url, init) => {
    modes.push([new URL(url).pathname, init.redirect]);
    return { status: 200, headers: { get: () => null }, json: async () => (url.endsWith('/manage/api/hello') ? { api: 1, glassworks: true, model: MODEL } : settings) };
  };
  const p = await readPanel(panelAt('kitchen-panel.local:8099'), 'TOKEN', fetchFn, 1_000, noWait);
  await writeSetting({ ...p, name: 'Kitchen panel' }, 'TOKEN', { section: 's', key: 'k', value: 'v' }, fetchFn, 1_000, noWait);
  await revokeAt('http://192.0.2.10:8123', 'R', fetchFn, 1_000);
  await tokenRequest('http://192.0.2.10:8123', {}, fetchFn, 1_000).catch(() => {});
  assert.deepEqual(modes, [['/manage/api/hello', 'error'], ['/manage/api/settings', 'error'], ['/manage/api/settings', 'error'], ['/auth/revoke', 'error'], ['/auth/token', 'error']]);
});

test("the tab's Home Assistant sign-in counts only for the Manage session that made it", () => {
  const raw = JSON.stringify({ ha: 'http://192.0.2.10:8123', session: 'sess-a', access: 'A', refresh: 'R', until: 1 });
  assert.equal(storedFor(raw, 'http://192.0.2.10:8123', 'sess-a').access, 'A');
  assert.equal(storedFor(raw, 'http://192.0.2.10:8123', 'sess-b'), null, 'signed out of Manage, someone else signed in: not theirs');
  assert.equal(storedFor(raw, 'http://192.0.2.11:8123', 'sess-a'), null, 'another Home Assistant');
  assert.equal(storedFor(JSON.stringify({ ha: 'http://192.0.2.10:8123', access: 'A' }), 'http://192.0.2.10:8123', ''), null, 'one kept before sessions counted');
  assert.equal(storedFor('not json', 'http://192.0.2.10:8123', 'sess-a'), null);
  assert.equal(storedFor(null, 'http://192.0.2.10:8123', 'sess-a'), null);
});

test('a write that the panel answers after the read timeout still counts as done, and the copy goes on', async () => {
  assert.ok(WRITE_MS > SETTINGS_MS);
  const p = { ...panelAt('kitchen-panel.local:8099'), name: 'Bedroom panel', trusted: true, settings };
  // A clock in steps instead of real seconds: the first answer comes "after 18 s", past the 15 s read timeout.
  const realSetTimeout = globalThis.setTimeout;
  let now = 0;
  const timers = [];
  globalThis.setTimeout = (f, ms) => { const t = { at: now + ms, f }; timers.push(t); return t; };
  const realClear = globalThis.clearTimeout;
  globalThis.clearTimeout = (t) => { const i = timers.indexOf(t); if (i >= 0) timers.splice(i, 1); };
  const advance = (ms) => { now += ms; for (const t of timers.filter((x) => x.at <= now)) { timers.splice(timers.indexOf(t), 1); t.f(); } };
  try {
    let calls = 0;
    const fetchFn = () => new Promise((ok) => {
      calls++;
      const answer = () => ok({ status: 200, headers: { get: () => null }, json: async () => ({ ok: true, restart: false }) });
      if (calls === 1) { const wait = { at: now + 18_000, f: answer }; timers.push(wait); } else answer();
    });
    const rows = ['a', 'b'].map((k) => ({ section: 'screen', key: k, value: '1' }));
    const running = copyRows(p, 'TOKEN', rows, null, fetchFn, undefined, async () => {});
    for (let i = 0; i < 20 && calls < 2; i++) { await new Promise((r) => realSetTimeout(r, 0)); advance(1_000); }
    const r = await running;
    assert.deepEqual([...r.values()].map((o) => o.state), ['done', 'done'], 'the 18 s save counted, and the next row was sent');
    assert.equal(calls, 2);
  } finally {
    globalThis.setTimeout = realSetTimeout;
    globalThis.clearTimeout = realClear;
  }
});

test("each panel's own Home Assistant address is never copied (2026-11-18 panel run)", () => {
  const ha = (value, copy = false) => ({ key: 'Home Assistant', title: 'Home Assistant', kind: 'text', value, shown: value, ...(copy ? {} : { copy: false }) });
  const s1 = panel('2', [sec('dashboard', 'Home Assistant & dashboard', [ha('http://192.0.2.10:8123'), sw('Full screen', 'on')])]);
  const tab = panel('2', [sec('dashboard', 'Home Assistant & dashboard', [ha('http://homeassistant.local:8123'), sw('Full screen', 'off')])]);
  const { rows } = plan(s1, tab);
  assert.deepEqual(rows.map((r) => [r.key, r.state]), [['Home Assistant', 'own'], ['Full screen', 'send']]);
  // Either side's mark is enough: an older source that doesn't mark it still never sends it to a target that does.
  const old = panel('1', [sec('dashboard', 'Home Assistant & dashboard', [ha('http://192.0.2.10:8123', true)])]);
  assert.equal(plan(old, tab).rows[0].state, 'own');
});

test("what stays each panel's own says why, for that setting", () => {
  const own = (key, kind) => ({ key, title: key, kind, value: 'a', shown: 'a', copy: false });
  const from = panel('1', [sec('dashboard', 'Home Assistant & dashboard', [own('Home Assistant', 'text'), own('Dashboard', 'choice')]), sec('screen', 'Screen', [own('Rotation', 'choice')]),
    sec('base', 'Wall base', [own('Relays and buttons/Relay 1', 'switch'), own('relay-names/relay-1', 'text')]), sec('assist', 'Voice', [own('replies/reply-speaker', 'choice'), own('replies/after-question', 'choice'), own('another', 'choice')])]);
  const { rows } = plan(from, from);
  assert.deepEqual(rows.map((r) => r.state), Array(8).fill('own'));
  assert.deepEqual(rows.map((r) => r.why), [words.own, words.ownDashboard, words.ownRotation, words.ownRelay, words.ownRelay, words.ownSpeaker, words.ownSpeaker, words.ownOther]);
  assert.equal(new Set([words.own, words.ownDashboard, words.ownRotation, words.ownRelay, words.ownSpeaker, words.ownOther, undefined]).size, 7, 'six different reasons');
});

test("All panels takes its token from the panel's kept sign-in, same origin, with the form token", async () => {
  const seen = [];
  const answer = (status, body) => async (url, init) => (seen.push([url, init.method, String(init.body), init.redirect]),
    { status, headers: { get: () => null }, json: async () => body });
  assert.deepEqual(await panelAccess('CSRF', answer(200, { access_token: 'A', expires_in: 1800 }), 1_000), { access_token: 'A', expires_in: 1800 });
  assert.deepEqual(seen[0], ['/manage/ha/access', 'POST', 'csrf=CSRF', 'error'], 'a relative URL: this panel only');
  await panelAccess('CSRF', answer(503, null), 1_000, 'PAGE');
  assert.equal(seen.at(-1)[2], 'csrf=CSRF&page=PAGE', 'which page asks');
  assert.equal(await panelAccess('CSRF', answer(404, { problem: 'none kept' }), 1_000), null, 'a code sign-in: Continue instead');
  assert.equal(await panelAccess('CSRF', answer(200, { nope: 1 }), 1_000), null);
  // An outage isn't a missing sign-in: the page says so and tries again, it doesn't ask for Continue.
  assert.deepEqual(await panelAccess('CSRF', answer(503, { problem: "Can't reach Home Assistant. Try again in a moment." }), 1_000),
    { outage: true, problem: "Can't reach Home Assistant. Try again in a moment." });
  assert.equal((await panelAccess('CSRF', async () => { throw new TypeError('Failed to fetch'); }, 1_000)).outage, true);
  assert.equal(await panelForget('CSRF', answer(200, { ok: true }), 1_000), true);
  assert.deepEqual(seen.at(-1), ['/manage/ha/forget', 'POST', 'csrf=CSRF', 'error'], 'this panel only, with the form token');
  assert.equal(await panelForget('CSRF', answer(500, null), 1_000), false);
  // This Manage page's sign-in ended (CodeRabbit on #534): Sign in again, not an outage to retry.
  assert.deepEqual(await panelAccess('CSRF', answer(401, { problem: 'Your sign-in to this Manage page has ended. Sign in again.', run: 'r2' }), 1_000),
    { manageEnded: true, problem: 'Your sign-in to this Manage page has ended. Sign in again.', run: 'r2' });
  assert.deepEqual(await panelAccess('CSRF', answer(404, { problem: 'none kept', run: 'r2' }), 1_000), { none: true, run: 'r2' }, 'which start of the panel keeps none');
  assert.equal(await panelForget('CSRF', answer(401, { problem: 'ended' }), 1_000), 'ended', "can't confirm: not a yes");
  // Another tab signed in to Manage again: this page's form token is stale. Reload, not a second HA sign-in.
  assert.equal((await panelAccess('CSRF', answer(403, { problem: 'expired' }), 1_000)).stale, true);
  // HA's address changed: reload for the new one, not a sign-in at the old (CodeRabbit on #534).
  assert.deepEqual(await panelAccess('CSRF', answer(404, { problem: 'Reload.', reload: true }), 1_000), { stale: true, problem: 'Reload.' });
  assert.equal(await panelForget('CSRF', answer(403, { problem: 'expired' }), 1_000), 'stale', 'a stale page: Reload, not Try again');
});

test('after the panel restarted its app, and only then, the tab brings its token back', async () => {
  const run = async (has, kept = { status: 200, body: { ok: true } }, mine = 'r1') => {
    const sent = [];
    const got = await bringBack('CSRF', { access: 'A', run: mine }, 1500.7, async (url, init) => {
      sent.push(url + ' ' + init.method + ' ' + init.body + ' ' + init.redirect);
      const { status, body } = sent.length === 1 ? has : kept;
      return { status, headers: { get: () => null }, json: async () => body };
    }, 1_000);
    return { got, sent };
  };
  const back = await run({ status: 200, body: { kept: false, run: 'r2' } });
  assert.deepEqual(back.got, { run: 'r2', brought: true });
  assert.deepEqual(back.sent, ['/manage/ha/keep POST csrf=CSRF&holds=1 error', '/manage/ha/keep POST csrf=CSRF&access=A&left=1500 error'], 'this panel only, with the form token');
  assert.deepEqual(await run({ status: 200, body: { kept: true, run: 'r2' } }), { got: { run: 'r2', brought: false }, sent: [back.sent[0]] }, 'another tab did already');
  for (const [what, has, mine = 'r1'] of [
    ['ended in the same start', { status: 200, body: { kept: false, run: 'r1' } }],
    ['the Manage session is over', { status: 401, body: { problem: 'ended', run: 'r2' } }],
    ['an older panel, which has no such answer', { status: 400, body: { problem: 'No sign-in to keep.' } }],
    ['a token from before the page knew', { status: 200, body: { kept: false, run: 'r2' } }, null],
  ]) {
    const r = await run(has, undefined, mine);
    assert.equal(r.got, null, what);
    assert.equal(r.sent.length, 1, what + ': the token stays here');
  }
  assert.equal((await run({ status: 200, body: { kept: false, run: 'r2' } }, { status: 403, body: { problem: 'no' } })).got, null);
  const turnedAway = async (url, init) => (init.body.get('holds') ? { status: 200, json: async () => ({ kept: false, run: 'r2' }) } : { status: 403, json: async () => ({ problem: 'no', refused: true }) });
  assert.deepEqual(await bringBack('CSRF', { access: 'A', run: 'r1' }, 1, turnedAway, 1_000), { gone: true }, 'Home Assistant no longer takes it');
  for (const kept of [true, false]) assert.equal(await panelHolds('CSRF', async () => ({ status: 200, json: async () => ({ kept, run: 'r2' }) }), 1_000), kept);
  assert.equal(await panelHolds('CSRF', async () => ({ status: 401, json: async () => ({ problem: 'ended' }) }), 1_000), null, "doesn't say");
  assert.equal(reachability(401, { problem: 'no', refused: true }).gone, true, 'turned away by Home Assistant');
  assert.equal('gone' in reachability(401, { problem: 'no' }), false, 'or only not confirmed');
  assert.equal(await bringBack('CSRF', { access: 'A', run: 'r1' }, 1, async () => { throw new TypeError('Failed to fetch'); }, 1_000), null);
});

test('the page asks whether Home Assistant answers before it leaves for its login', async () => {
  const seen = [];
  assert.equal(await answers('http://ha.local:8123', async (url, init) => { seen.push(url, init.mode, init.credentials); return {}; }), true);
  assert.deepEqual(seen, ['http://ha.local:8123/auth/providers', 'no-cors', 'omit']);
  assert.equal(await answers('http://ha.local:8123', async () => { throw new TypeError('Failed to fetch'); }), false);
  assert.equal(await answers('http://ha.local:8123', (url, init) => new Promise((ok, no) => init.signal.addEventListener('abort', () => no(new Error('late')))), 20), false);
});

test("a tab's renewal Home Assistant didn't answer is kept for Try again; a refusal isn't (CodeRabbit on #534)", async () => {
  const fail = (status) => async () => ({ status, headers: { get: () => null }, json: async () => ({}) });
  const thrown = async (f) => { try { await tokenRequest('http://ha.local', {}, f, 1_000); } catch (e) { return e; } };
  assert.equal((await thrown(async () => { throw new TypeError('Failed to fetch'); })).transient, true);
  assert.equal((await thrown(fail(503))).transient, true);
  assert.equal((await thrown(fail(400))).transient, undefined);
  // The panel's forget waits for both its tries at Home Assistant.
  assert.ok(FORGET_MS >= 40_000 && FORGET_MS > TOKEN_MS);
});

test('after a sign-out mid-read no token goes out; server errors and a skipped revoke say what they are (CodeRabbit on #534)', async () => {
  const p = { origin: 'http://kitchen-panel.local:8099', local: true, model: MODEL };
  const urls = [];
  let signedOut = false;
  const fetchFn = async (url, init) => {
    urls.push([url, init.headers && init.headers.Authorization]);
    if (url.endsWith('/manage/api/hello')) { signedOut = true; return { status: 200, headers: { get: () => null }, json: async () => ({ api: 1, glassworks: true, model: MODEL }) }; }
    return { status: 200, headers: { get: () => null }, json: async () => ({ api: 1, sections: [] }) };
  };
  await readPanel(p, 'TOKEN', fetchFn, 1_000, async () => {}, 1_000, () => signedOut);
  assert.deepEqual(urls.map(([u, a]) => [u.slice(u.lastIndexOf('/manage')), a]), [['/manage/api/hello', undefined]], 'hello only, no bearer');
  const answer = (status, body) => async () => ({ status, headers: { get: () => null }, json: async () => body });
  assert.equal((await panelAccess('CSRF', answer(500, null), 1_000)).outage, true, 'a 500 is an outage, not a missing sign-in');
  assert.equal(await panelForget('CSRF', answer(200, { ok: true, left: true }), 1_000), 'left', 'not revoked: HA moved');
  assert.equal(await panelForget('CSRF', answer(200, { ok: true }), 1_000), true);
  assert.equal(await panelForget('CSRF', answer(503, { problem: 'busy' }), 1_000), 'busy', 'not started: Try again, not "may stay active"');
  assert.equal(await panelForget('CSRF', answer(200, null), 1_000), false, 'an unreadable answer confirms nothing');
  assert.deepEqual(await panelForget('CSRF', answer(404, { none: true, run: 'r2' }), 1_000), { none: true, run: 'r2' }, 'nothing to end: not a yes');
  assert.deepEqual(await panelForget('CSRF', answer(200, { ok: true, run: 'r2' }), 1_000), { ok: true, run: 'r2' });
  assert.deepEqual(await panelForget('CSRF', answer(401, { problem: 'ended', run: 'r2' }), 1_000), { ended: true, run: 'r2' });
  assert.equal(await panelForget('CSRF', answer(404, { problem: 'no such page' }), 1_000), false);
  // The panel's renewal gets longer than a direct token request: its own call to HA can take most of 30 s.
  assert.ok(ACCESS_MS >= 30_000 && ACCESS_MS > TOKEN_MS);
});

test("a tab's own sign-in goes to its own panel to keep, with the form token (2026-11-19 panel run)", async () => {
  const seen = [];
  const answer = (status, body) => async (url, init) => (seen.push([url, init.method, String(init.body), init.redirect]),
    { status, headers: { get: () => null }, json: async () => body });
  assert.equal(await panelKeep('CSRF', 'R', answer(200, { ok: true }), 1_000), true);
  assert.deepEqual(seen[0], ['/manage/ha/keep', 'POST', 'csrf=CSRF&refresh=R', 'error'], 'this panel only, in the body, never a URL');
  assert.equal(await panelKeep('CSRF', 'R', answer(200, { ok: true, already: true }), 1_000), 'already');
  for (const [status, body] of [[403, { problem: 'x' }], [404, null], [503, { problem: 'busy' }], [200, null]]) {
    assert.equal(await panelKeep('CSRF', 'R', answer(status, body), 1_000), false, String(status));
  }
});

test('a sign-in that is over is told apart from an answer that did not come', async () => {
  const problem = async (status) => tokenRequest('http://192.0.2.10:8123', {}, async () => ({ status, headers: new Map(), json: async () => ({ error: 'x' }) })).then(() => null, (e) => e);
  for (const status of [400, 401, 403]) assert.ok(signedOutBy(await problem(status)), String(status));
  // A proxy on the way, or Home Assistant's ban of an address: no word of its own about the sign-in.
  const page = async (status, body) => tokenRequest('http://192.0.2.10:8123', {}, async () => ({ status, headers: new Map(), json: async () => { if (!body) throw new SyntaxError('403: Forbidden'); return body; } })).catch((e) => e);
  for (const status of [400, 401, 403]) for (const body of [null, {}]) assert.ok(!signedOutBy(await page(status, body)), status + ' from something else');
  for (const status of [302, 404, 429, 500, 503]) assert.ok(!signedOutBy(await problem(status)), status + ' says nothing about the sign-in');
  assert.ok(!signedOutBy(await tokenRequest('http://192.0.2.10:8123', {}, async () => { throw new TypeError('offline'); }).catch((e) => e)));
  assert.ok(signedOutBy({ panel: true, manageEnded: true }) && signedOutBy({ panel: true, stale: true }));
  assert.ok(!signedOutBy({ panel: true }), "the panel's outage");
  assert.ok(!signedOutBy(null));
});

test('copy matches English wire keys and displays the localized path', () => {
  const panel = (title, item) => ({ sections: [{ id: 'screen', title, items: [{ kind: 'switch', key: 'Auto brightness', ...item }] }] });
  const de = panel('Bildschirm', { path: 'Automatische Helligkeit', value: 'on' });
  const en = panel('Screen', { value: 'off' });
  const [row] = plan(de, en).rows;
  assert.equal(row.label, 'Bildschirm › Automatische Helligkeit');
  assert.equal(row.key, 'Auto brightness');
  assert.equal(row.state, 'send');
  assert.equal(plan(en, de).rows[0].state, 'send');
});

/** A panel that keeps what it's told, as `/manage/api/settings` lists it: [list] gives its sections for its values. */
class Kept {
  constructor(list, values, change = (v, key, value) => { v[key] = value; }) { Object.assign(this, { list, values: { ...values }, change, log: [] }); }
  at() { return { name: 'Bedroom panel', local: true, trusted: true, settings: panel('1.3', this.list(this.values)) }; }
  write = async (p, access, rows) => new Map(rows.map((r) => {
    this.log.push(r.key + '=' + r.value);
    const why = this.change(this.values, r.key, r.value);
    return [r.section + '\n' + r.key, why ? { state: 'failed', why } : { state: 'done', restart: false }];
  }));
  read = async () => this.at();
}
const noPause = async () => {};
/** Copies all of [from] that the page checks by itself to [to], in one press. */
const copyAll = async (from, to, pick = () => true) => {
  const { rows, kept } = plan(from, to.at().settings);
  const picked = rows.filter((r) => (r.state === 'send' || r.state === 'with') && pick(r));
  const over = await copyOver(from, to.at(), 'TOKEN', picked, { kept, read: to.read, write: to.write, pause: noPause });
  return { ...over, listed: rows.map((r) => [r.key, r.state]) };
};

test('one copy brings what shows only once another setting is set, and the list says so first', async () => {
  const list = (v) => [
    sec('assist', 'Voice', [sw('on', v.on), ...(v.on === 'on' ? [choice('Wake word', v['Wake word'], ['nabu', 'jarvis'])] : [])]),
    sec('shard_photos', 'Photos', [choice('source', v.source, ['ha', 'immich']), ...(v.source === 'immich' ? [sw('videos', v.videos)] : [])]),
  ];
  const from = new Kept(list, { on: 'on', 'Wake word': 'jarvis', source: 'immich', videos: 'on' }).at().settings;
  const to = new Kept(list, { on: 'off', 'Wake word': 'nabu', source: 'ha', videos: 'off' });
  const { listed, result } = await copyAll(from, to);
  assert.deepEqual(listed, [['on', 'send'], ['Wake word', 'with'], ['source', 'send'], ['videos', 'with']]);
  assert.deepEqual(to.values, { on: 'on', 'Wake word': 'jarvis', source: 'immich', videos: 'on' });
  assert.equal(result.size, 4);
  const left = new Kept(list, { on: 'off', 'Wake word': 'nabu', source: 'ha', videos: 'off' });
  await copyAll(from, left, (r) => r.key !== 'videos');
  assert.equal(left.values.videos, 'off', 'what a person unchecked stays');
});

test('a copy ends when a panel turns a value down, and tries it again once after others went through', async () => {
  const list = (v) => [sec('camera', 'Camera', [choice('use', v.use, ['presence', 'camera']), sw('privacy', v.privacy), sw('stuck', v.stuck)])];
  const to = new Kept(list, { use: 'presence', privacy: 'on', stuck: 'off' }, (v, key, value) => {
    if (key === 'stuck' || key === 'use' && v.privacy === 'on') return 'No.';
    v[key] = value;
  });
  const { result } = await copyAll(new Kept(list, { use: 'camera', privacy: 'off', stuck: 'on' }).at().settings, to);
  assert.deepEqual(to.log, ['use=camera', 'privacy=off', 'stuck=on', 'use=camera', 'stuck=on']);
  assert.equal(to.values.use, 'camera');
  assert.equal(result.get('camera\nuse').state, 'done');
  assert.equal(result.get('camera\nstuck').why, 'No.');
});

const text = (key, value) => ({ key, title: key, kind: 'text', value, shown: value });
/** The Appearance page, in the order [order] lists it: a color picks the Custom theme as it's saved (CoreSettings.customColours). */
const THEMES = ['ha/auto', 'glassworks/dark', 'custom/dark', 'custom/light'];
const looks = (order) => (v) => [sec('appearance', 'Appearance', [choice('Theme/Theme', v['Theme/Theme'], THEMES), text('Custom theme, dark/Accent', v['Custom theme, dark/Accent']), text('Custom theme, light/Accent', v['Custom theme, light/Accent'])].sort((a, b) => order * ((a.key === 'Theme/Theme') - (b.key === 'Theme/Theme'))))];
const colors = (v, key, value) => { v[key] = value; if (key !== 'Theme/Theme') v['Theme/Theme'] = key.includes('dark') ? 'custom/dark' : 'custom/light'; };
const look = (theme, dark, light) => ({ 'Theme/Theme': theme, 'Custom theme, dark/Accent': dark, 'Custom theme, light/Accent': light });

test('the theme is what it was there, whichever version lists it first', async () => {
  for (const source of [-1, 1]) for (const target of [-1, 1]) for (const theme of THEMES) for (const had of THEMES) {
    const to = new Kept(looks(target), look(had, '#000001', '#000002'), colors);
    const from = new Kept(looks(source), look(theme, '#111111', '#222222')).at().settings;
    await copyAll(from, to);
    assert.deepEqual(to.values, look(theme, '#111111', '#222222'), `${theme} onto ${had}`);
    const without = new Kept(looks(target), look(had, '#000001', '#000002'), colors);
    let asked = '';
    const write = async (p, access, r) => { asked = r.value; without.values['Theme/Theme'] = r.value; return { state: 'done' }; };
    if (theme === had) continue;
    const { rows, kept } = plan(from, without.at().settings);
    await copyOver(from, without.at(), 'TOKEN', rows.filter((r) => r.kind === 'text'), { kept, read: without.read, write: without.write, pause: noPause });
    if (await backToTheme(without.at(), 'TOKEN', had, undefined, undefined, write)) assert.equal(asked, had);
    assert.equal(without.values['Theme/Theme'], had, 'unchecked, the theme stays');
  }
});

test('an older page copies in the order a panel lists, so a panel lists its theme last', async () => {
  const to = new Kept(looks(-1), look('ha/auto', '#000001', '#000002'), colors);
  // 1.2.0 and the 1.3 betas: one write per setting, in the order of the source's list.
  for (const i of new Kept(looks(1), look('glassworks/dark', '#111111', '#222222')).at().settings.sections[0].items) to.change(to.values, i.key, i.value);
  assert.equal(to.values['Theme/Theme'], 'glassworks/dark');
});

test("Undo of a custom color puts the theme back, but not over one someone picked since", async () => {
  const wrote = [];
  const write = async (p, access, r) => { wrote.push(r.value); return { state: 'done' }; };
  const now = (theme) => new Kept(looks(1), look(theme, '#111111', '#222222')).at();
  assert.equal(await backToTheme(now('custom/dark'), 'TOKEN', 'glassworks/dark', 'custom/dark', undefined, write), true);
  assert.equal(await backToTheme(now('ha/auto'), 'TOKEN', 'glassworks/dark', 'custom/dark', undefined, write), false, 'picked since');
  assert.equal(await backToTheme(now('custom/dark'), 'TOKEN', 'custom/dark', 'custom/dark', undefined, write), false, 'it was Custom');
  assert.deepEqual(wrote, ['glassworks/dark']);
});

test('an idle time set in Home Assistant copies to a panel that says it takes any', () => {
  const at = (v, more) => panel('1.3', [sec('screen', 'Screen', [{ ...dur(IDLE, v, [30, 60, 120, 300, 600, 1800, 0]), ...more }])]);
  const any = { min: '0', max: '3600' };
  assert.deepEqual(sent(at(20), at(120, any)), [[IDLE, '20']], "the Panel night mode blueprint's");
  assert.deepEqual(sent(at(3601), at(120, any)), []);
  assert.equal(plan(at(20), at(120)).rows[0].state, 'cant', 'an older one only takes its choices');
});

test('an idle time copied without Sleep mode leaves a screen that stays on as it is', async () => {
  const list = (v) => [sec('screen', 'Screen', [choice('sleep_mode', v.sleep_mode, ['off', 'dim', 'none']), dur(IDLE, v.sleep_mode === 'none' ? 0 : v[IDLE], [30, 60, 120, 300, 600, 1800, 0])])];
  const follows = (v, key, value) => { v[key] = key === IDLE ? Number(value) : value; if (key === IDLE && Number(value) && v.sleep_mode === 'none') v.sleep_mode = 'off'; };
  const from = new Kept(list, { sleep_mode: 'off', [IDLE]: 300 }).at().settings;
  const to = new Kept(list, { sleep_mode: 'none', [IDLE]: 120 }, follows);
  await copyAll(from, to, (r) => r.key !== 'sleep_mode');
  assert.deepEqual(to.values, { sleep_mode: 'none', [IDLE]: 300 }, 'unchecked, the mode stays');
  await copyAll(from, to);
  assert.deepEqual(to.values, { sleep_mode: 'off', [IDLE]: 300 });
});

test('a screen that stays on does so all through a copy, also one that ends early', async () => {
  const list = (v) => [sec('screen', 'Screen', [choice('sleep_mode', v.sleep_mode, ['off', 'dim', 'none']), dur(IDLE, v.sleep_mode === 'none' ? 0 : v[IDLE], [30, 60, 120, 300, 600, 1800, 0]), sw('later', v.later)])];
  const follows = (v, key, value) => { v[key] = key === IDLE ? Number(value) : value; if (key === IDLE && Number(value) && v.sleep_mode === 'none') v.sleep_mode = 'off'; };
  const from = new Kept(list, { sleep_mode: 'off', [IDLE]: 300, later: 'on' }).at().settings;
  const to = new Kept(list, { sleep_mode: 'none', [IDLE]: 120, later: 'off' }, follows);
  const { rows, kept } = plan(from, to.at().settings);
  let out = false;
  await copyOver(from, to.at(), 'TOKEN', rows.filter((r) => r.key !== 'sleep_mode'), { kept, read: to.read, pause: noPause, stop: () => out,
    write: async (p, access, todo) => { const all = await to.write(p, access, todo); out = true; return all; } });
  assert.deepEqual(to.log, [IDLE + '=300', 'sleep_mode=none', 'later=on']);
  assert.equal(to.values.sleep_mode, 'none', 'signed out right after');
});

test("a copy doesn't wait for rows an older panel never shows", async () => {
  let waits = 0;
  const saver = (v) => choice('screensaver', v.screensaver, ['', 'photos']);
  const now = (v) => [sec('screen', 'Screen', [saver(v), sw('Full', v.Full), choice('screensaver_approach', 'saver', ['dashboard', 'saver'])])];
  // It has the screensaver, and not yet the setting for someone who walks up.
  const before = (v) => [sec('screen', 'Screen', [saver(v), sw('Full', v.Full)])];
  const copy = async (from, to) => {
    const { rows, kept } = plan(from, to.at().settings);
    await copyOver(from, to.at(), 'TOKEN', rows.filter((r) => r.state !== 'missing'), { kept, read: to.read, write: to.write, pause: async () => { waits++; } });
    return rows.find((r) => r.key === 'screensaver_approach').state;
  };
  const from = new Kept(now, { screensaver: 'photos', Full: 'on' }).at().settings;
  assert.equal(await copy(from, new Kept(before, { screensaver: '', Full: 'off' })), 'with', 'it may come with the screensaver');
  assert.equal(await copy(from, new Kept(before, { screensaver: 'photos', Full: 'off' })), 'missing', 'it would be there');
  assert.equal(waits, 0, "the app's own rows are there at once");
  // A pane's come a moment later: for those it waits, as long as something changed in the same pane.
  const voice = (v) => [sec('assist', 'Voice', [sw('on', v.on), ...(v.on === 'on' && waits > 1 ? [choice('Wake word', v['Wake word'], ['nabu', 'jarvis'])] : [])]), sec('screen', 'Screen', [sw('Full', v.Full)])];
  const late = new Kept(voice, { on: 'off', 'Wake word': 'nabu', Full: 'off' });
  const all = [sec('assist', 'Voice', [sw('on', 'on'), choice('Wake word', 'jarvis', ['nabu', 'jarvis'])]), sec('screen', 'Screen', [sw('Full', 'on')])];
  const { rows, kept } = plan(panel('1.3', all), late.at().settings);
  await copyOver(panel('1.3', all), late.at(), 'TOKEN', rows, { kept, read: late.read, write: late.write, pause: async () => { waits++; } });
  assert.equal(late.values['Wake word'], 'jarvis');
});

test('brightness set by hand comes along with Auto brightness going off', async () => {
  const list = (v) => [sec('screen', 'Screen', [sw('Auto brightness', v['Auto brightness']), ...(v['Auto brightness'] === 'off' ? [{ key: 'Brightness', title: 'Brightness', kind: 'slider', value: v.Brightness, min: '1', max: '100', step: '1', shown: v.Brightness + ' %' }] : [])])];
  const to = new Kept(list, { 'Auto brightness': 'on', Brightness: '100' });
  const { listed } = await copyAll(new Kept(list, { 'Auto brightness': 'off', Brightness: '40' }).at().settings, to);
  assert.deepEqual(listed, [['Auto brightness', 'send'], ['Brightness', 'with']]);
  assert.deepEqual(to.values, { 'Auto brightness': 'off', Brightness: '40' });
});

test("the theme comes last in its own section, where the list has it", () => {
  const at = (theme, accent, on) => panel('1.3', [...looks(1)(look(theme, accent, accent)).map((s) => ({ ...s, items: s.items.toReversed() })), sec('assist', 'Voice', [sw('on', on)])]);
  assert.deepEqual(plan(at('glassworks/dark', '#111111', 'on'), at('ha/auto', '#000001', 'off')).rows.map((r) => r.key), ['Custom theme, light/Accent', 'Custom theme, dark/Accent', 'Theme/Theme', 'on']);
});

test('a dependent setting that asks a question of its own is returned in the result for Confirm', async () => {
  const list = (v) => [sec('radio', 'Radio', [sw('on', v.on), ...(v.on === 'on' ? [choice('Role', v.Role, ['zigbee_tcp', 'zigbee_router'])] : [])])];
  const from = new Kept(list, { on: 'on', Role: 'zigbee_router' }).at().settings;
  const to = new Kept(list, { on: 'off', Role: 'zigbee_tcp' });
  const write = async (p, access, rows, answers) => new Map(rows.map((r) => {
    const k = r.section + '\n' + r.key;
    if (r.key === 'Role' && answers?.get(k) !== 'ask-role') return [k, { state: 'ask', ask: { id: 'ask-role', title: 'Change role?', detail: 'Restarts the radio.' } }];
    to.values[r.key] = r.value;
    return [k, { state: 'done' }];
  }));
  const { rows, kept } = plan(from, to.at().settings);
  const over = await copyOver(from, to.at(), 'TOKEN', rows, { kept, read: to.read, write, pause: noPause });
  assert.equal(over.result.get('radio\non')?.state, 'done');
  assert.equal(over.result.get('radio\nRole')?.state, 'ask');
  assert.equal(over.result.get('radio\nRole')?.ask.id, 'ask-role');
  assert.equal(to.values.Role, 'zigbee_tcp');
});

test('a ticked setting keeps its tick when the other panel spells its key another way', () => {
  const at = (on, ...sound) => panel('1.3', [sec('assist', 'Voice', [sw('on', on), ...sound])]);
  const from = at('on', sw('sounds/wake-sound', 'on'));
  const before = plan(from, at('off')).rows.filter((r) => r.key !== 'on');
  assert.deepEqual(before.map((r) => [r.key, r.state]), [['sounds/wake-sound', 'with']]);
  const chosen = chosenOf(before);
  const after = (source) => plan(source, at('on', sw('On screen/Wake sound', 'off'))).rows.find((r) => r.key === 'On screen/Wake sound');
  assert.equal(after(from).state, 'send');
  assert.ok(isChosen(chosen, after(from)));
  assert.ok(!isChosen(chosenOf([]), after(from)), 'one that was left unticked');
  assert.ok(!isChosen(chosen, { ...after(from), value: 'off' }), 'another value than the one that was seen');
});
