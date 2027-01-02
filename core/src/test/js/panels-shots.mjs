/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Screenshots of All panels (#466) with its real script and the page's real CSP (from the mockup), against fakes: a
// fake Home Assistant (login with PKCE, token, websocket) and fake panels, all behind an HTTP proxy in this process,
// driven in headless Chrome over CDP. It fails if the CSP blocks anything the page does, or if the token reaches a
// device that didn't answer as a panel.
// Touches nothing else: no real panel or Home Assistant, a temporary Chrome profile. Illustrative values only.
//
//   ./gradlew :kiosk:testDebugUnitTest --tests '*ManagePageMockups*' -Ps1MockupDir=/tmp/shots
//   node core/src/test/js/panels-shots.mjs /tmp/shots/manage/13-all-panels.html /tmp/shots/panels [fleet|settings|exact|follow|sign-in|restart|background]
//
// Chrome: CHROME=<path>, else Google Chrome's macOS path.

import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

// A third argument runs one part only, so they can run side by side: `fleet` (looking after several panels), `settings` (what
// can go wrong while changing settings on several), `exact` (what a press does is what the page shows at that moment),
// `follow` (the page follows what happens at the panels and to the sign-in), `sign-in` (the sign-ins, the handoff and copying),
// `restart` (this page's own panel restarts its app under it) or `background` (it did while this page was in the background).
const [pageFile, out, part = ''] = process.argv.slice(2);
if (!pageFile || !out) throw new Error('usage: panels-shots.mjs <13-all-panels.html> <out dir>');
const csp = readFileSync(pageFile.replace(/\.html$/, '.csp'), 'utf8').trim();
const csrfOnPage = /data-csrf="([^"]*)"/.exec(readFileSync(pageFile, 'utf8'))?.[1] ?? '';
// The real page always carries one: without it, the fake would take an empty form token the real panel refuses.
assert.ok(csrfOnPage, 'the page has a form token (data-csrf)');
mkdirSync(out, { recursive: true });
const assets = join(dirname(fileURLToPath(import.meta.url)), '../../main/assets/manage');
const chrome = process.env.CHROME || (process.platform === 'win32' ? 'C:/Program Files/Google/Chrome/Application/chrome.exe' : '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');

// ------------------------------------------------------------------ the fakes

const HA = '192.0.2.10:8123';
let admin = true;
const sw = (key, on, more = {}) => ({ key, title: key, kind: 'switch', value: on ? 'on' : 'off', shown: on ? 'On' : 'Off', ...more });
const idle = (s, choices) => ({ key: 'Turn off when idle', title: 'Turn off when idle', kind: 'duration', value: String(s), shown: s ? 'After ' + s / 60 + ' minutes' : 'Never', choices });
const range = (m) => ({ key: 'Presence range', title: 'Presence range', kind: 'slider', value: String(m), shown: 'Up to ' + m + ' m', min: '0', max: '2.5', step: '0.1' });
const wake = (id, ids) => ({ key: 'Wake word', title: 'Wake word', kind: 'choice', value: id, shown: { okay_nabu: 'Okay Nabu', hey_jarvis: 'Hey Jarvis' }[id], options: ids.map((i) => [i, { okay_nabu: 'Okay Nabu', hey_jarvis: 'Hey Jarvis' }[i]]) });
const panels = {
  'kitchen-panel.local:8099': { api: 1, name: 'Glassworks Panel', frame: 'S1 Plus', version: '0.9.2', sections: [
    { id: 'dashboard', title: 'Home Assistant & dashboard', items: [{ key: 'Home Assistant', title: 'Home Assistant', kind: 'text', value: 'http://192.0.2.10:8123', shown: '192.0.2.10', copy: false }, sw('Full screen', true)] },
    { id: 'screen', title: 'Screen', items: [sw('Wakes when someone comes close', true), range(1.2), idle(300, [30, 60, 120, 300, 600, 0]), sw('Brightness', true)] },
    { id: 'assist', title: 'Voice', items: [sw('on', true), wake('hey_jarvis', ['okay_nabu', 'hey_jarvis']), sw('Wake sound', false)] },
    { id: 'radio', title: 'Radio', items: [sw('on', true)] },
    { id: 'camera', title: 'Camera', items: [{ key: 'Stream sign-in', title: 'Stream sign-in', kind: 'sign-in', set: true }] },
  ] },
  'bedroom-panel.local:8099': { api: 1, name: 'Glassworks Panel', frame: 'S1 Plus', version: '0.9.1', sections: [
    { id: 'dashboard', title: 'Home Assistant & dashboard', items: [{ key: 'Home Assistant', title: 'Home Assistant', kind: 'text', value: 'http://homeassistant.local:8123', shown: 'homeassistant.local', copy: false }, sw('Full screen', false)] },
    { id: 'screen', title: 'Screen', items: [sw('Wakes when someone comes close', true), range(0.8), idle(120, [30, 60, 120, 600, 0])] },
    { id: 'assist', title: 'Voice', items: [sw('on', false), wake('okay_nabu', ['okay_nabu', 'hey_jarvis'])] },
    { id: 'radio', title: 'Radio', items: [sw('on', false)] },
    { id: 'camera', title: 'Camera', items: [{ key: 'Stream sign-in', title: 'Stream sign-in', kind: 'sign-in', set: false }] },
  ] },
};
const S1 = 'Panel Hub S1 Plus (Glassworks)';
const devices = [
  { id: 'k', name: 'Aqara S1 Plus', name_by_user: 'Kitchen panel', model: S1, config_entries: ['esp-k'], area_id: 'kitchen', configuration_url: 'http://kitchen-panel.local:8099', disabled_by: null },
  { id: 'b', name: 'Aqara S1 Plus', name_by_user: 'Bedroom panel', model: S1, config_entries: ['esp-b'], area_id: 'bedroom', configuration_url: 'http://bedroom-panel.local:8099', disabled_by: null },
  { id: 'h', name: 'Pixel Tablet', name_by_user: 'Hallway tablet', model: 'Pixel Tablet (Glassworks)', config_entries: ['esp-h'], area_id: 'hallway', configuration_url: 'http://hallway-tablet.local:8099', disabled_by: null },
  // In HA as a panel, but what answers at its address says it's something else: it must never get the token.
  { id: 'g', name: 'Garage panel', model: S1, config_entries: ['esp-g'], area_id: 'garage', configuration_url: 'http://garage-panel.local:8099', disabled_by: null },
  // Answers hello, but its Home Assistant doesn't confirm the token (the Pixel Tablet on 2026-11-18): Refused, not Down.
  { id: 'p', name: 'Porch panel', model: S1, config_entries: ['esp-p'], area_id: 'porch', configuration_url: 'http://porch-panel.local:8099', disabled_by: null },
  // In HA as a panel, at an address off the local network: it must get no request at all.
  { id: 'o', name: 'Office panel', model: S1, config_entries: ['esp-o'], area_id: 'office', configuration_url: 'http://203.0.113.7:8099', disabled_by: null },
  { id: 'ma', name: 'S1 Panel', model: S1, config_entries: ['ma'], area_id: null, configuration_url: null, disabled_by: null },
];
const entries = [...['k', 'b', 'h', 'g', 'o', 'p'].map((x) => ({ entry_id: 'esp-' + x, domain: 'esphome' })), { entry_id: 'ma', domain: 'music_assistant' }];
/** What each panel says of itself (`/manage/api/health`); none for Bedroom once [olderBedroom]: a version from before it. */
const health = {
  'kitchen-panel.local:8099': { api: 1, frame: 'S1 Plus', version: '0.9.2', up: '3 days, 4 h', screen: true, backup: true, actions: ['reload', 'restart', 'update'], panes: [], update: { version: '', installing: false, tap: false },
    tiles: [{ label: 'Home Assistant', value: 'Connected', detail: 'homeassistant.local', tone: 'ok' }, { label: 'Wi-Fi', value: 'Example Wi-Fi', detail: '−52 dBm · 192.0.2.41', tone: 'ok' }, { label: 'Engine', value: 'GeckoView 159', detail: 'Version 159.0', tone: 'ok' }, { label: 'Memory', value: '1.1 of 2 GB', detail: 'Free 0.9 GB', tone: 'off' }] },
  'bedroom-panel.local:8099': { api: 1, frame: 'S1 Plus', version: '0.9.1', up: '5 h, 12 min', screen: true, backup: true, actions: ['reload', 'restart', 'update', 'install'], update: { version: '0.9.2', installing: false, tap: true },
    panes: [{ id: 'camera', title: 'Camera', detail: 'Android refused the camera' }],
    tiles: [{ label: 'Home Assistant', value: 'Not connected', detail: 'homeassistant.local', tone: 'bad' }, { label: 'Wi-Fi', value: 'Example Wi-Fi', detail: '−71 dBm · 192.0.2.42', tone: 'ok' }, { label: 'Engine', value: 'Vitro', detail: 'Drawing 12 of 12 cards', tone: 'ok' }, { label: 'Memory', value: '1.6 of 2 GB', detail: 'Free 0.4 GB', tone: 'off' }] },
};
/** The official shards each panel lists: Kitchen can install Photos and has Intercom, Bedroom can install or update both. */
const shard = (id, name, about, can, offer, status) => ({ id, name, about, uses: 'Uses · Network, Home Assistant', can, offer, status, working: false, ask: 'Downloads it from GitHub, checks it, then restarts the app. A shard runs with the same access as Glassworks. Only install shards from people you trust.' });
const PHOTOS = 'Your photos as the screensaver, from Home Assistant.';
const INTERCOM = 'Calls between panels and to your door station.';
health['kitchen-panel.local:8099'].shards = [shard('photos', 'Photos', PHOTOS, 'install', 'Install Photos 1.1.0', ''), shard('intercom', 'Intercom', INTERCOM, '', '', 'Installed · 1.2.0')];
health['bedroom-panel.local:8099'].shards = [shard('photos', 'Photos', PHOTOS, 'install', 'Install Photos 1.1.0', ''), shard('intercom', 'Intercom', INTERCOM, 'update', 'Update Intercom to 1.2.0', '')];
let olderBedroom = false;
/** What each panel was asked to do, in order: `host action`, `host identify name`, `host picture size`. */
const did = [];
/** Why a panel gives no picture, by host. */
const noPicture = {};
/** While set, a panel's picture waits for the test to let it go. */
let pictureHeld = null;
/** While set, a panel's answer to a changed setting waits for the test, by host; and what a restart is answered with instead. */
const saveHeld = {};
const restartSays = {};
/** The settings that need a restart to apply, by key. */
const needsRestart = new Set();
/** A made-up dashboard for a panel's picture, drawn by the browser once it runs. */
const dashboards = {};
const hellos = { 'kitchen-panel.local:8099': S1, 'bedroom-panel.local:8099': S1, 'garage-panel.local:8099': 'ESP32-CAM', 'porch-panel.local:8099': S1, '203.0.113.7:8099': S1 };
/** Hosts that got an `Authorization` header, and the PKCE challenge the login page was given. */
const tokenTo = new Set();
/** Every host the page sent anything to. */
const contacted = new Set();
/** Every request, as `METHOD host/path`. */
const requests = [];
let challenge = null;
/** Whether a copy ever sent a panel's own Home Assistant address (the 2026-11-18 panel run's blocker). */
let haAddressSent = false;
/** The token each handoff carried, in order (fakes only). */
const handoffTokens = [];
/** Whether any request carried an access token in its URL (it must only ever be a header or a form field). */
let tokenInUrl = false;
/** Handoffs a panel received: which panel, and the page it says it came from. */
const handoffs = [];
/** How long the fake Home Assistant takes to answer a token request, and the status it answers a renewal with. */
let tokenDelayMs = 0;
let renewStatus = 200;
/** The bearer each websocket to the fake Home Assistant signed in with. */
const wsTokens = [];
/** Whether this panel keeps the Manage sign-in's Home Assistant sign-in for All panels (#466 one sign-in). */
let panelSignIn = false;
/** While set, this panel holds its renewal of the kept sign-in's access token until the test releases it. */
let accessHeld = null;
/** Renewals this panel received. */
let accessAsked = 0;
/** Whether this panel confirms it ended its kept sign-in, and, while set, the promise it waits for first. */
let forgetOk = true;
let forgetHeld = null;
/** Whether this panel still keeps the sign-in: a forget drops it, confirmed by HA or not, as the real panel does. */
let panelKeeps = true;
/** The form token each forget brought. */
const forgetCsrfs = [];
/** What this panel answers a renewal with: 200, 503 (Home Assistant down) or 401 (the Manage session ended). */
let accessStatus = 200;
/** While set, this panel takes the page's form token for another session's (signed in again in another tab). */
let staleCsrf = false;
/** Whether this panel takes a tab's own sign-in to keep (`/manage/ha/keep`), and the forms it got. */
let keepOk = false;
const keeps = [];
/** Home Assistant didn't confirm an end: the panel keeps that sign-in aside, to try it again. */
let endPending = false;
/** Names the start this panel's app is in, and the tokens the page brought back after another one. */
let panelRun = 'run-1';
const brought = [];
/** Called after a setting saves on a fake panel, to reveal dependent settings or disturb a matching one. */
let onSave = null;
/** Optional extra confirmation question for a setting write: `(host, section, key, answer) => ask | null`. */
let askFor = null;
/** An install on this panel restarts its app: it's away for this long, and forgets the sign-in it kept. */
let restartsFor = 0;
let awayUntil = 0;
/** While set, Bedroom is still at an install until then. */
let bedroomAtItUntil = 0;
/** While set, every panel refuses the page's token: 'gone', Home Assistant turned it away, or 'unsure', it didn't answer. */
let tokenDead = '';
const deadAsked = [];
/** What the page let go of as it went (`away`), what it said it's open with (`here`), and who asked for a token, by page. */
const lefts = [];
const heres = [];
const askedBy = [];
/** What the page had the fake Home Assistant end over its websocket, and with which token. */
const endedAtHa = [];
/** While set, Porch holds its settings answers ({ waiting }) until the test answers them. */
let porchHeld = null;
/** Which script this panel stalls on, if any; the stalled answers ({ res, open }), to end later. */
let stallScript = null;
const stalled = [];
/** Whether the fake Home Assistant takes a revoke. */
let revokeOk = true;
const initial = JSON.stringify(panels);
const areas = [{ area_id: 'kitchen', name: 'Kitchen' }, { area_id: 'bedroom', name: 'Bedroom' }, { area_id: 'hallway', name: 'Hallway' }, { area_id: 'garage', name: 'Garage' }, { area_id: 'office', name: 'Office' }, { area_id: 'porch', name: 'Porch' }];

const CORS = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'Authorization, Content-Type', 'Access-Control-Allow-Methods': 'GET, POST, OPTIONS' };
const send = (res, status, body, type = 'application/json') => {
  res.writeHead(status, { 'Content-Type': type, ...CORS });
  res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body));
};
const form = (req) => new Promise((ok) => { let b = ''; req.on('data', (c) => (b += c)); req.on('end', () => ok(new URLSearchParams(b))); });

async function handle(req, res) {
  const u = new URL(req.url, 'http://' + req.headers.host);
  if (req.method === 'OPTIONS') return send(res, 204, '');
  if (req.headers.authorization) tokenTo.add(u.host);
  contacted.add(u.host);
  requests.push(req.method + ' ' + u.host + u.pathname);
  if (/fake-access/.test(decodeURIComponent(u.search))) tokenInUrl = true;
  if (u.host === 'kitchen-panel.local:8099' && Date.now() < awayUntil) return res.socket.destroy();
  if (u.host === HA) {
    if (u.pathname === '/auth/providers') return send(res, 200, { providers: [] });
    if (u.pathname === '/auth/authorize') {
      assert.equal(u.searchParams.get('code_challenge_method'), 'S256');
      challenge = u.searchParams.get('code_challenge');
      res.writeHead(302, { Location: u.searchParams.get('redirect_uri') + '?code=fake-code&state=' + u.searchParams.get('state') });
      return res.end();
    }
    if (u.pathname === '/auth/token') {
      const f = await form(req);
      if (tokenDelayMs) await new Promise((ok) => setTimeout(ok, tokenDelayMs));
      const verified = f.get('grant_type') !== 'authorization_code' ||
        createHash('sha256').update(f.get('code_verifier') || '').digest('base64url') === challenge;
      if (!verified) return send(res, 400, { error: 'invalid_request', error_description: 'PKCE verifier does not match' });
      if (f.get('grant_type') === 'refresh_token' && renewStatus !== 200) return renewStatus === 403 ? send(res, 403, {}) : send(res, renewStatus, { error: 'unavailable' });
      return send(res, 200, { access_token: 'fake-access', refresh_token: 'fake-refresh', expires_in: 1800, token_type: 'Bearer' });
    }
    if (u.pathname === '/auth/revoke') return send(res, revokeOk ? 200 : 500, '');
  }
  const p = panels[u.host];
  if (u.host === 'kitchen-panel.local:8099' && u.pathname === '/panels') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Security-Policy': csp });
    // The page says whether this panel keeps a Home Assistant sign-in, as the real server does from the session.
    return res.end(readFileSync(pageFile, 'utf8').replace(/data-ha-signin="[^"]*"/, 'data-ha-signin="' + (panelSignIn ? '1' : '') + '"')
      .replace(/data-run="[^"]*"/, 'data-run="' + panelRun + '"'));
  }
  if (u.pathname === '/manage/ha/token' && req.method === 'POST') {
    const f = await form(req);
    handoffs.push({ host: u.host, from: f.get('from'), token: !!f.get('token') });
    handoffTokens.push(f.get('token'));
    return send(res, 200, '<p>Signed in</p>', 'text/html');
  }
  if (u.host === 'kitchen-panel.local:8099' && u.pathname === '/manage/ha/access' && req.method === 'POST' && panelSignIn) {
    const f = await form(req);
    if (staleCsrf || f.get('csrf') !== csrfOnPage) return send(res, 403, { problem: 'This form has expired.' });
    accessAsked++;
    askedBy.push(f.get('page'));
    // The answer is settled when the panel takes the request (HA renewed it then); holding it is the network being slow.
    const keeps = panelKeeps;
    if (accessHeld) await accessHeld.promise;
    if (!keeps) return send(res, 404, { problem: 'No Home Assistant sign-in is kept for this browser.', run: panelRun });
    if (accessStatus === 503) return send(res, 503, { problem: "Can't reach Home Assistant. Try again in a moment." });
    if (accessStatus === 401) return send(res, 401, { problem: 'Your sign-in to this Manage page has ended. Sign in again.', run: panelRun });
    return send(res, 200, { access_token: 'fake-access-from-panel', expires_in: 1800, run: panelRun });
  }
  if (u.host === 'kitchen-panel.local:8099' && u.pathname === '/manage/ha/keep' && req.method === 'POST') {
    const f = await form(req);
    if (f.get('away')) { lefts.push([f.get('away'), f.get('csrf') === csrfOnPage, f.get('page')]); return send(res, 200, { ok: true }); }
    if (f.get('here')) { heres.push([f.get('here'), f.get('csrf') === csrfOnPage, f.get('page')]); return send(res, 200, { ok: true }); }
    if (f.get('holds') || f.get('access')) {
      if (accessStatus === 401) return send(res, 401, { problem: 'Your sign-in to this Manage page has ended. Sign in again.', run: panelRun });
      if (f.get('csrf') !== csrfOnPage) return send(res, 403, { problem: 'This form has expired.' });
      if (f.get('holds')) return send(res, 200, { kept: panelSignIn && panelKeeps, run: panelRun });
      if (tokenDead === 'gone') { deadAsked.push(u.host); return send(res, 403, { problem: 'Home Assistant no longer accepts this sign-in.', refused: true }); }
      brought.push({ access: f.get('access'), left: Number(f.get('left')) });
      panelKeeps = true;
      return send(res, 200, { ok: true });
    }
    keeps.push({ csrf: f.get('csrf'), refresh: f.get('refresh') });
    if (!keepOk || f.get('csrf') !== csrfOnPage) return send(res, 404, { problem: 'Not kept.' });
    // Kept: from now on this panel gives All panels its token.
    panelSignIn = true;
    panelKeeps = true;
    return send(res, 200, { ok: true });
  }
  if (u.host === 'kitchen-panel.local:8099' && u.pathname === '/manage/ha/forget' && req.method === 'POST') {
    const f = await form(req);
    forgetCsrfs.push(f.get('csrf'));
    if (forgetHeld) await forgetHeld.promise;
    if (f.get('csrf') !== csrfOnPage) return send(res, 403, { problem: 'This form has expired.' });
    if (!panelKeeps && !endPending) return send(res, 404, { problem: 'No Home Assistant sign-in is kept for this browser.', none: true, run: panelRun });
    panelKeeps = false;
    endPending = !forgetOk;
    return forgetOk ? send(res, 200, { ok: true, run: panelRun }) : send(res, 502, { problem: "Home Assistant didn't confirm it ended the sign-in. Try again." });
  }
  if (u.pathname === '/manage/api/hello' && hellos[u.host]) return send(res, 200, { api: 1, glassworks: true, model: hellos[u.host] });
  if (stallScript && u.pathname === '/manage/js/' + stallScript) {
    const s = { res, open: true };
    res.on('close', () => { s.open = false; });
    return void stalled.push(s);
  }
  if (u.pathname.startsWith('/manage/font/')) return send(res, 200, readFileSync(join(assets, 'inter.woff2')), 'font/woff2');
  if (u.pathname.startsWith('/manage/js/')) return send(res, 200, readFileSync(join(assets, u.pathname.slice(11))), 'text/javascript');
  // Slow, like a panel whose Home Assistant check takes a while: the page draws the others first.
  if (u.host === 'porch-panel.local:8099' && u.pathname === '/manage/api/settings') {
    const answer = () => send(res, 401, { problem: "Home Assistant didn't confirm this sign-in. Sign in again." });
    // Held by a test until it says so, else answered after 1.5 s.
    if (porchHeld) return void porchHeld.waiting.push(answer);
    return setTimeout(answer, 1500);
  }
  if (tokenDead && p && u.pathname.startsWith('/manage/api/')) { deadAsked.push(u.host); return send(res, 401, { problem: "Home Assistant didn't confirm this sign-in. Sign in again.", ...(tokenDead === 'gone' ? { refused: true } : {}) }); }
  if (p && u.pathname === '/manage/api/health') return olderBedroom && u.host.startsWith('bedroom') ? send(res, 404, { problem: 'Not found.' }) : send(res, 200, health[u.host]);
  if (p && u.pathname === '/manage/api/backup') return send(res, 200, { glassworks: 'settings-backup', format: 1, saved: '2026-12-24T09:30:00Z', panel: { name: 'Glassworks Panel', version: p.version }, settings: [] });
  if (p && req.method === 'POST' && ['/manage/api/screen', '/manage/api/identify', '/manage/api/action', '/manage/api/shards'].includes(u.pathname)) {
    const f = await form(req);
    did.push([u.host.split('-')[0], u.pathname.split('/').pop(), f.get('size') ?? f.get('name') ?? f.get('action') ?? f.get('offer')].join(' '));
    if (u.pathname.endsWith('/shards')) {
      if (bedroomAtItUntil && u.host.startsWith('bedroom')) {
        const mine = health[u.host].shards.find((x) => x.id === f.get('id'));
        Object.assign(mine, { working: true });
        setTimeout(() => Object.assign(mine, { working: false, can: '', offer: '', status: 'Installed · 1.1.0' }), bedroomAtItUntil - Date.now());
        return send(res, 202, { pending: true });
      }
      if (u.host.startsWith('bedroom')) return send(res, 409, { problem: 'The panel needs more free space for it.' });
      if (restartsFor) setTimeout(() => { [awayUntil, panelRun, panelKeeps] = [Date.now() + restartsFor, 'run-2', false]; }, 500);
      Object.assign(health[u.host].shards.find((x) => x.id === f.get('id')), { can: '', offer: '', status: 'Installed · 1.1.0' });
      return send(res, 200, { ok: true });
    }
    if (f.get('action') === 'restart' && restartSays[u.host]) return send(res, 409, { problem: restartSays[u.host] });
    if (!u.pathname.endsWith('/screen')) return send(res, 200, { ok: true });
    if (pictureHeld) await pictureHeld.promise;
    if (noPicture[u.host]) return send(res, 409, { problem: noPicture[u.host] });
    res.writeHead(200, { 'Content-Type': 'image/jpeg', ...CORS, 'Access-Control-Expose-Headers': 'Retry-After, X-Glassworks-Asleep', 'X-Glassworks-Asleep': u.host.startsWith('bedroom') ? '1' : '0' });
    return res.end(dashboards[u.host]);
  }
  if (p && u.pathname === '/manage/api/settings') {
    if (req.method === 'GET') return send(res, 200, p);
    const f = await form(req);
    if (f.get('key') === 'Home Assistant') haAddressSent = true;
    const item = p.sections.find((s) => s.id === f.get('section'))?.items.find((i) => i.key === f.get('key'));
    if (!item) return send(res, 404, { problem: "This panel doesn't have that setting.", missing: true });
    if (f.get('section') === 'radio' && f.get('key') === 'on' && f.get('answer') !== 'ask-1') return send(res, 409, { ask: { title: 'Turn the radio on?', detail: 'Zigbee devices on this panel join again.', action: 'Turn on', id: 'ask-1' } });
    const extraAsk = askFor?.(u.host, f.get('section'), f.get('key'), f.get('answer'));
    if (extraAsk) return send(res, 409, { ask: extraAsk });
    const value = f.get('value');
    item.value = value;
    if (item.kind === 'switch') item.shown = value === 'on' ? 'On' : 'Off';
    if (item.kind === 'choice') item.shown = item.options?.find(([v]) => v === value)?.[1] ?? value;
    onSave?.(u.host, f.get('section'), f.get('key'), f.get('value'));
    if (saveHeld[u.host]) await saveHeld[u.host].promise;
    return send(res, 200, { ok: true, restart: needsRestart.has(f.get('key')) });
  }
  res.socket.destroy();
}

/** HA's websocket: auth, then answers to the three calls the page makes. */
function websocket(req, socket) {
  const accept = createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
  socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + accept + '\r\n\r\n');
  const frame = (o) => {
    const b = Buffer.from(JSON.stringify(o));
    const head = b.length < 126 ? Buffer.from([0x81, b.length]) : b.length < 65536 ? Buffer.from([0x81, 126, b.length >> 8, b.length & 255]) : null;
    socket.write(Buffer.concat([head, b]));
  };
  frame({ type: 'auth_required' });
  let buf = Buffer.alloc(0);
  socket.on('data', (d) => {
    buf = Buffer.concat([buf, d]);
    // Several frames can come in one read: the page asks its three calls at once.
    while (buf.length >= 6) {
      if ((buf[0] & 0x0f) === 8) return socket.end();
      let len = buf[1] & 0x7f;
      let at = 2;
      if (len === 126) { len = buf.readUInt16BE(2); at = 4; }
      if (buf.length < at + 4 + len) return;
      const mask = buf.subarray(at, at + 4);
      const m = JSON.parse(Buffer.from(buf.subarray(at + 4, at + 4 + len).map((x, i) => x ^ mask[i % 4])).toString());
      buf = buf.subarray(at + 4 + len);
      if (m.type === 'auth') { wsTokens.push(m.access_token); frame({ type: 'auth_ok' }); continue; }
      const result = { 'auth/current_user': { id: 'u1', name: admin ? 'Alex' : 'Sam', is_admin: admin },
        'auth/refresh_tokens': [{ id: 'other', is_current: false }, { id: 'this-one', is_current: true }], 'auth/delete_refresh_token': {},
        'config/device_registry/list': devices, 'config/area_registry/list': areas, 'config_entries/get': entries }[m.type];
      if (m.type === 'auth/delete_refresh_token') endedAtHa.push([wsTokens.at(-1), m.refresh_token_id]);
      frame({ id: m.id, type: 'result', success: true, result });
    }
  });
}

// The proxy: Chrome sends every request here, with the full URL; a websocket comes as CONNECT, then upgrades.
const inner = http.createServer(handle).on('upgrade', websocket);
const proxy = http.createServer(handle).on('upgrade', websocket).on('connect', (req, socket) => {
  socket.write('HTTP/1.1 200 Connection Established\r\n\r\n');
  inner.emit('connection', socket);
});
await new Promise((ok) => proxy.listen(0, '127.0.0.1', ok));

// ------------------------------------------------------------------ Chrome over CDP

const profile = mkdtempSync(join(tmpdir(), 'gw-panels-shots-'));
const browser = spawn(chrome, ['--headless=new', '--remote-debugging-port=0', '--user-data-dir=' + profile, '--no-first-run',
  '--proxy-server=http://127.0.0.1:' + proxy.address().port, '--proxy-bypass-list=<-loopback>', 'about:blank'], { stdio: ['ignore', 'ignore', 'pipe'] });
const cleanUp = () => { browser.kill(); proxy.close(); inner.close(); rmSync(profile, { recursive: true, force: true }); };
// Chrome that never starts, or exits first, fails the run instead of leaving it waiting (CodeRabbit on #488).
const wsUrl = await new Promise((ok, no) => {
  const late = setTimeout(() => no(new Error("Chrome didn't start within 30 s")), 30_000);
  browser.on('error', (e) => { clearTimeout(late); no(e); });
  browser.on('exit', (code) => { clearTimeout(late); no(new Error('Chrome exited before it started (' + code + ')')); });
  browser.stderr.on('data', (d) => { const m = /ws:\/\/\S+/.exec(String(d)); if (m) { clearTimeout(late); ok(m[0]); } });
}).catch((e) => { cleanUp(); throw e; });
const targets = await (await fetch(wsUrl.replace('ws://', 'http://').replace(/\/devtools.*/, '/json/list'))).json();
const cdp = new WebSocket(targets.find((t) => t.type === 'page').webSocketDebuggerUrl);
await new Promise((ok) => cdp.addEventListener('open', ok));
let id = 0;
const pending = new Map();
/** What the page's CSP refused, from Chrome's log. */
const refused = [];
cdp.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.method === 'Log.entryAdded' && /Content Security Policy/i.test(m.params.entry.text)) refused.push(m.params.entry.text);
  if (m.method === 'Runtime.consoleAPICalled' && m.params.args.some((a) => /Content Security Policy/i.test(String(a.value)))) refused.push(m.params.args.map((a) => a.value).join(' '));
  pending.get(m.id)?.(m);
  pending.delete(m.id);
});
const call = (method, params = {}) => new Promise((ok, no) => { pending.set(++id, (m) => (m.error ? no(new Error(method + ': ' + m.error.message)) : ok(m.result))); cdp.send(JSON.stringify({ id, method, params })); });
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
const js = async (expr, userGesture = false) => (await call('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true, userGesture })).result.value;
const until = async (expr, what) => { for (let i = 0; i < 100; i++) { if (await js(expr)) return; await sleep(100); } throw new Error('never: ' + what + ': ' + (await js('location.href + " | " + document.getElementById("gw-panels")?.textContent'))); };

let viewport = { width: 1440, mobile: false };
async function look(width, scheme) {
  viewport = { width, mobile: width < 600 };
  await call('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: viewport.mobile ? 2 : 1, mobile: viewport.mobile });
  await call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] });
}

/** The whole page: the viewport grows to it first, so the fixed sidebar runs its full height. */
async function shot(name) {
  await sleep(250);
  const { cssContentSize: s } = await call('Page.getLayoutMetrics');
  const height = Math.max(Math.ceil(s.height), 600);
  await call('Emulation.setDeviceMetricsOverride', { width: viewport.width, height, deviceScaleFactor: viewport.mobile ? 2 : 1, mobile: viewport.mobile });
  await sleep(150);
  // A Manage click opened a tab in front of this one: a picture of a tab in the background takes Chrome some 15 s.
  await call('Page.bringToFront');
  const { data } = await call('Page.captureScreenshot', { format: 'png' });
  await call('Emulation.setDeviceMetricsOverride', { width: viewport.width, height: 900, deviceScaleFactor: viewport.mobile ? 2 : 1, mobile: viewport.mobile });
  writeFileSync(join(out, name + '.png'), Buffer.from(data, 'base64'));
  console.log('wrote', name);
}

const PAGE = 'http://kitchen-panel.local:8099/panels';
/** Runs this tab's stored token out, so the next use renews it. A block: a top-level `const` would clash on the next call. */
const expire = () => js("{ const t = JSON.parse(sessionStorage.getItem('gw-ha')); t.until = Date.now(); sessionStorage.setItem('gw-ha', JSON.stringify(t)); }");
const listed = "document.querySelectorAll('#gw-list .chip').length === 6 && ![...document.querySelectorAll('#gw-list .chip')].some((c) => c.textContent === 'Asking')";
/** A made-up dashboard as a panel would picture it: nobody's home, drawn here. */
async function drawDashboard(host, cards) {
  const data = await js(`(() => { const c = document.createElement('canvas'); c.width = 1280; c.height = 640; const x = c.getContext('2d');
    x.fillStyle = '#111318'; x.fillRect(0, 0, 1280, 640);
    ${JSON.stringify(cards)}.forEach(([name, state, colour], i) => { const X = 32 + (i % 4) * 306, Y = 40 + Math.floor(i / 4) * 190;
      x.fillStyle = '#1c1f26'; x.beginPath(); x.roundRect(X, Y, 288, 170, 18); x.fill(); x.fillStyle = colour; x.beginPath(); x.arc(X + 48, Y + 52, 24, 0, 7); x.fill();
      x.fillStyle = '#f4f4f5'; x.font = '500 26px sans-serif'; x.fillText(name, X + 24, Y + 116); x.fillStyle = '#a1a1aa'; x.font = '22px sans-serif'; x.fillText(state, X + 24, Y + 148); });
    return c.toDataURL('image/jpeg', 0.85); })()`);
  dashboards[host] = Buffer.from(data.split(',')[1], 'base64');
}

try {
  await call('Page.enable');
  await drawDashboard('kitchen-panel.local:8099', [['Ceiling', 'On · 80%', '#fbbf24'], ['Island', 'Off', '#3f3f46'], ['Oven', '180 °C', '#fb7185'], ['Dishwasher', '24 min left', '#38bdf8'], ['Window', 'Closed', '#34d399'], ['Timer', 'None', '#3f3f46'], ['Radio', 'Playing', '#a78bfa'], ['Fridge', '4 °C', '#38bdf8']]);
  await drawDashboard('bedroom-panel.local:8099', [['Lamp', 'Off', '#3f3f46'], ['Blinds', 'Closed', '#34d399'], ['Climate', '19 °C', '#38bdf8'], ['Alarm', '07:00', '#a78bfa']]);
  await call('Log.enable');
  await call('Runtime.enable');
  await look(1440, 'dark');
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelector('#gw-list button')", 'the sign-in button');
  assert.equal(await js("getComputedStyle(document.querySelector('#gw-head [role=tablist]')).display"), 'none', 'one part only: nothing to choose');
  await shot('01-signed-out');
  // On a phone with text twice as big, Continue is still inside the page.
  await look(390, 'light');
  await js("for (const [e, f] of [...document.querySelectorAll('body, body *')].map((e) => [e, parseFloat(getComputedStyle(e).fontSize)])) e.style.fontSize = f * 2 + 'px'");
  assert.ok(await js("document.querySelector('#gw-list button').getBoundingClientRect().right <= 374 && document.documentElement.scrollWidth <= 390"), 'Continue fits a phone with text twice as big');
  await shot('01b-signed-out-twice');
  await look(1440, 'dark');
  await call('Page.navigate', { url: PAGE });
  await sleep(300);
  await until("document.querySelector('#gw-list button')", 'the sign-in button again');
  await js("document.querySelector('#gw-list button').click()");
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels and the copy card');
  await shot('02-panels-and-copy');
  assert.equal(await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Garage')).querySelector('.chip').textContent"), 'Not a panel');
  assert.equal(await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Office')).querySelector('.chip').textContent"), 'Not on your network');
  assert.equal(await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Porch')).querySelector('.chip').textContent"), 'Refused', 'answered hello, then 401: Refused, not Down');
  if (!part || part === 'fleet') await fleet();
  if (!part || part === 'settings') await severalSettings();
  for (const x of ['exact', 'follow']) if (!part || part === x) await exact(x);
  if (!part || part === 'sign-in') await signInAndCopy();
  if (!part || part === 'restart') await overARestart();
  if (!part || part === 'background') await endedInTheBackground();
  // Last: what it takes away is gone for every page after it.
  if (!part || part === 'old-browser') await oldBrowser();
} finally {
  cdp.close();
  // Its folder can go only once it has: on Windows a file in use can't be deleted.
  const closed = new Promise((ok) => browser.once('exit', ok));
  browser.kill();
  await Promise.race([closed, sleep(5_000)]);
  proxy.close();
  inner.close();
  await sleep(300);
  rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 300 });
}

/** Looking after several panels: their health and screens, their actions, one setting on many, their backups. */
async function fleet() {
  // The page's own once-a-minute check, run when the test says so.
  await call('Page.addScriptToEvaluateOnNewDocument', { source: 'window.setInterval = (f) => { window.gwMinute = f; return 0; };' });
  await call('Page.navigate', { url: PAGE });
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels, with the check in hand');
  // How each panel is doing, from the panel itself.
  await until("document.querySelectorAll('button.fscreen').length === 2", 'both panels\' health');
  const hung = (name) => `[...document.querySelectorAll('.fscreen')].find((r) => r.textContent.includes('${name}'))`;
  const of = (name) => `[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('${name}'))`;
  assert.equal(await js(of('Kitchen') + ".querySelector('.chip').textContent"), 'Up');
  assert.equal(await js(of('Bedroom') + ".querySelector('.chip').textContent"), 'Needs a look');
  assert.deepEqual(await js('[...' + of('Bedroom') + ".querySelectorAll('.fnotes li')].map((x) => x.textContent)"), ['Home Assistant: Not connected · homeassistant.local', 'Camera: Android refused the camera', 'Glassworks 0.9.2 is ready'], 'a lost connection in words');
  assert.equal(await js("document.querySelector('h1').textContent"), '4 panels need a look');
  assert.equal(await js("document.querySelectorAll('#gw-list .pill.primary').length"), 1, 'one white button');
  assert.equal(await js("[...document.querySelectorAll('#gw-list .fcard')].findIndex((r) => r.textContent.includes('Kitchen'))"), 4, 'the ones to look at come first');
  // No picture until someone asks for one.
  assert.deepEqual(did, [], 'opening the page asks no panel to do anything');
  await shot('20-fleet');
  await js("document.querySelector('[data-f=\"all:screen\"]').click()");
  await until("document.querySelectorAll('.fscreen.has img').length === 2 && [...document.querySelectorAll('.fscreen.has img')].every((i) => i.naturalWidth)", 'both screens');
  assert.deepEqual(did.splice(0).sort(), ['bedroom screen small', 'kitchen screen small']);
  assert.ok((await js(hung('Bedroom') + ".querySelector('small').textContent")).startsWith('Screen off'), 'a dark screen says so');
  await js("document.querySelector('[data-f=\"all:identify\"]').click()");
  await until("document.querySelectorAll('.fsaid').length === 2", 'both said they show their name');
  assert.deepEqual(did.splice(0).sort(), ['bedroom identify Bedroom panel', 'kitchen identify Kitchen panel']);
  await shot('21-fleet-screens');
  await js(hung('Kitchen') + '.click()');
  await until("document.querySelector('dialog[open] img')?.naturalWidth", 'the large screen');
  for (let i = 0; i < 50 && !did.length; i++) await sleep(50);
  assert.deepEqual(did.splice(0), ['kitchen screen full'], 'a full picture for the large view');
  await sleep(200);
  await shot('22-screen');
  await js("document.querySelector('dialog[open] .fbigh button:last-child').click()");
  // A restart asks first, on the same button; left alone it does nothing.
  await js(of('Kitchen') + ".querySelector('summary').click()");
  await js("document.querySelector('[data-f$=\"kitchen-panel.local:8099:menu:restart\"]').click()");
  assert.equal(await js("document.querySelector('[data-f$=\"kitchen-panel.local:8099:menu:restart\"]').textContent"), 'Tap again to do it');
  assert.deepEqual(did, [], 'one click restarts nothing');
  await sleep(450);
  await js("document.querySelector('[data-f$=\"kitchen-panel.local:8099:menu:restart\"]').click()");
  await until(of('Kitchen') + ".querySelector('.fsaid')?.textContent.startsWith('Restarting')", 'the restart');
  assert.deepEqual(did.splice(0), ['kitchen action restart']);
  // A panel left out of the toolbar gets nothing from it. Its settings menu open, a panel says why there's no picture.
  await js("document.querySelector('[data-f$=\"bedroom-panel.local:8099:pick\"]').click()");
  noPicture['kitchen-panel.local:8099'] = 'The panel shows its settings, its setup or a QR code, and pictures leave those out.';
  await js("document.querySelector('[data-f=\"all:screen\"]').click()");
  await until(hung('Kitchen') + ".textContent.includes('leave those out')", 'why there is no picture');
  assert.deepEqual(did.splice(0), ['kitchen screen small'], 'only the picked panel');
  delete noPicture['kitchen-panel.local:8099'];
  await js("document.querySelector('[data-f$=\"bedroom-panel.local:8099:pick\"]').click()");
  // Every panel's backup, as one file.
  await js("window.gwSaved = []; HTMLAnchorElement.prototype.click = function () { window.gwSaved.push(this.download); }");
  await js("document.querySelector('[data-f=\"all:backup\"]').click()");
  await until('window.gwSaved.length === 1', 'the backups');
  assert.match(await js('window.gwSaved[0]'), /^glassworks-backups-\d{8}\.zip$/);
  // The Settings tab: the same rows as a panel's own page, for the panels named at the top. A change saves at once.
  const tabTo = (id) => js(`document.querySelector('[data-f="tab:${id}"]').click()`);
  const rowOf = (group, name) => `(() => { let g = ''; for (const e of document.querySelectorAll('#gw-settings .gs > *')) { if (e.matches('.gl')) g = e.textContent; else if (g === '${group}' && e.querySelector('b')?.textContent === '${name}') return e; } })()`;
  const posts = () => requests.filter((r) => r.startsWith('POST') && r.endsWith('/manage/api/settings'));
  const valueOf = (host, section, key) => panels[host + '-panel.local:8099'].sections.find((x) => x.id === section).items.find((x) => x.key === key).value;
  await tabTo('settings');
  assert.equal(await js("getComputedStyle(document.getElementById('gw-list')).display + getComputedStyle(document.getElementById('gw-settings')).display"), 'noneblock');
  assert.equal(await js("document.querySelector('.fscope summary span').textContent"), 'All panels');
  assert.ok((await js("document.querySelector('.fsay').textContent")).includes("4 can't be reached now"));
  await shot('23-settings');
  assert.equal(await js("getComputedStyle(document.querySelector('#gw-copy .cph')).display"), 'none', 'the copy card starts folded');
  // Mixed: one value for both, and each panel's own again with Undo.
  const idle = rowOf('Screen', 'Turn off when idle');
  const was = [valueOf('kitchen', 'screen', 'Turn off when idle'), valueOf('bedroom', 'screen', 'Turn off when idle')];
  assert.notEqual(was[0], was[1]);
  assert.equal(await js(idle + ".querySelector('select').selectedOptions[0].textContent"), 'Mixed');
  let before = posts().length;
  await js(`{ const s = ${idle}.querySelector('select'); s.value = '600'; s.dispatchEvent(new Event('change', { bubbles: true })); }`);
  await until(idle + ".textContent.includes('Saved on 2 panels.')", 'saved on both');
  assert.equal(posts().length, before + 2);
  assert.deepEqual([valueOf('kitchen', 'screen', 'Turn off when idle'), valueOf('bedroom', 'screen', 'Turn off when idle')], ['600', '600']);
  await js(idle + ".querySelector('[data-f^=undo]').click()");
  await until(idle + ".textContent.includes('Put back as it was.')", 'undone');
  assert.deepEqual([valueOf('kitchen', 'screen', 'Turn off when idle'), valueOf('bedroom', 'screen', 'Turn off when idle')], was, 'each panel has its own back');
  // Opened, each panel has its own control.
  await js(idle + ".querySelector('[data-f^=each]').click()");
  assert.equal(await js(idle + ".querySelectorAll('.gse select').length"), 2);
  before = posts().length;
  await js(`{ const s = ${idle}.querySelectorAll('.gse select')[0]; s.value = '${was[1]}'; s.dispatchEvent(new Event('change', { bubbles: true })); }`);
  await until(idle + ".textContent.includes('Saved on 1 panel.')", 'saved on one');
  assert.deepEqual(posts().slice(before), ['POST kitchen-panel.local:8099/manage/api/settings'], 'the other gets nothing');
  await shot('24-each-panel');
  // The radio asks first, where the panel says so; until then nothing changes there.
  const radio = rowOf('Radio', 'On/off');
  assert.equal(await js(radio + ".querySelector('.tg').getAttribute('aria-checked')"), 'mixed');
  await js(radio + ".querySelector('.tg').click()");
  await until(radio + ".querySelector('.cpa')", 'the question');
  await shot('24-settings-asks');
  assert.equal(valueOf('bedroom', 'radio', 'on'), 'off', 'nothing changed before the answer');
  await js(radio + ".querySelector('[data-f^=yes]').click()");
  await until("!" + radio + ".querySelector('.cpa') && " + radio + ".textContent.includes('Saved on 1 panel.')", 'the agreed change');
  assert.equal(valueOf('bedroom', 'radio', 'on'), 'on');
  // One panel picked: its values only, and a change goes to it alone.
  await js("document.querySelector('.fscope summary').click()");
  await shot('24-which-panels');
  await js("document.querySelector('.fscope [data-f$=\"bedroom-panel.local:8099\"].lk').click()");
  assert.equal(await js("document.querySelector('.fscope summary span').textContent"), 'Bedroom panel');
  assert.equal(await js("document.querySelectorAll('#gw-settings .mx').length"), 0, 'nothing is mixed on one panel');
  before = posts().length;
  await js(rowOf('Home Assistant & dashboard', 'Full screen') + ".querySelector('.tg').click()");
  await until(rowOf('Home Assistant & dashboard', 'Full screen') + ".textContent.includes('Saved on 1 panel.')", 'saved on the picked one');
  assert.deepEqual(posts().slice(before), ['POST bedroom-panel.local:8099/manage/api/settings']);
  // None picked changes nothing, rather than everything.
  await js("document.querySelector('.fscope [data-f$=\"bedroom-panel.local:8099\"]:not(.lk)').click()");
  assert.ok((await js("document.querySelector('#gw-settings .gs').textContent")).includes('Pick at least one panel'));
  await js("document.querySelector('[data-f=\"scope:all\"]').click()");
  assert.equal(await js("document.querySelector('.fscope summary span').textContent"), 'All panels');
  await js("document.querySelector('.fscope').open = false");
  await tabTo('shards');
  // An official shard on both panels: what each can do shows first, one click runs it on the picked ones, and each says how it went.
  const shardOf = (name) => `[...document.querySelectorAll('#gw-shards .gsr')].find((r) => r.querySelector('b').textContent === '${name}')`;
  assert.ok((await js(shardOf('Intercom') + '.textContent')).includes('An update is ready for 1 panel.'));
  did.length = 0;
  await js(shardOf('Photos') + ".querySelector('.row').click()");
  assert.ok((await js(shardOf('Photos') + '.textContent')).includes('Only install shards from people you trust.'), 'the trust line shows before the button');
  assert.equal(await js("document.querySelector('[data-f=\"shard-go\"]').textContent"), 'Install on 2 panels');
  await js("document.querySelector('#gw-shards').scrollIntoView()");
  await shot('26-shard');
  assert.deepEqual(did, [], 'opening it installs nothing');
  await js("document.querySelector('[data-f=\"shard-go\"]').click()");
  await until(shardOf('Photos') + ".textContent.includes('Installed. Its app is starting again.') && " + shardOf('Photos') + ".textContent.includes('needs more free space')", 'how it went on each');
  assert.deepEqual(did.splice(0).sort(), ['bedroom shards Install Photos 1.1.0', 'kitchen shards Install Photos 1.1.0']);
  await js(shardOf('Intercom') + ".querySelector('.row').click()");
  assert.equal(await js("document.querySelector('[data-f=\"shard-go\"]').textContent"), 'Update on 1 panel', 'not on the panel that has it');
  // A panel that goes away shows as down within the minute, not as it last was; back again, it's up without a reload.
  Object.assign(panels, JSON.parse(initial));
  await call('Page.navigate', { url: PAGE });
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels before one goes away');
  const gone = [panels['bedroom-panel.local:8099'], hellos['bedroom-panel.local:8099']];
  delete panels['bedroom-panel.local:8099'];
  delete hellos['bedroom-panel.local:8099'];
  await js('window.gwMinute()');
  assert.equal(await js(of('Bedroom') + ".querySelector('.chip').textContent"), 'Down');
  [panels['bedroom-panel.local:8099'], hellos['bedroom-panel.local:8099']] = gone;
  await js('window.gwMinute()');
  assert.equal(await js(of('Bedroom') + ".querySelector('.chip').textContent"), 'Needs a look', 'back, with its health');
  // A redraw leaves an open menu open, and waits for a press to end: the button under the finger is still the same.
  await js("document.querySelector('[data-f=\"all:identify\"]').click()");
  await js(of('Kitchen') + ".querySelector('summary').click()");
  await until(of('Kitchen') + ".querySelector('details').open", 'the menu');
  // The cards are drawn anew as both answer, and a second later once the button can be pressed again.
  await js('window.gwCard = ' + of('Kitchen'));
  await until("document.querySelectorAll('.fsaid').length === 2 && !window.gwCard.isConnected", 'a redraw');
  await sleep(1_100);
  assert.ok(await js(of('Kitchen') + ".querySelector('details').open"), 'still open after it');
  await js("{ const b = " + of('Bedroom') + ".querySelector('[data-f$=\":identify\"]'); window.gwButton = b; b.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true })); }");
  await js("document.querySelector('[data-f=\"all:screen\"]').click()");
  await sleep(400);
  assert.ok(await js('window.gwButton.isConnected'), 'nothing redrawn under a press');
  await js("window.gwButton.dispatchEvent(new PointerEvent('pointerup', { bubbles: true }))");
  await until("document.querySelectorAll('.fscreen.has').length === 2 && !window.gwButton.isConnected", 'redrawn once it ends');
  // The same for Sign out, whose line changes as panels answer.
  await js("{ const b = document.querySelector('[data-f=signout]'); window.gwOut = b; b.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true })); }");
  const settingsOf = panels['bedroom-panel.local:8099'];
  delete panels['bedroom-panel.local:8099'];
  await js('window.gwMinute()');
  assert.ok(await js('window.gwOut.isConnected'), 'Sign out is still the one under the press');
  await js("window.gwOut.dispatchEvent(new PointerEvent('pointerup', { bubbles: true }))");
  panels['bedroom-panel.local:8099'] = settingsOf;
  await js('window.gwMinute()');
  await until(of('Bedroom') + "?.querySelector('.chip').textContent === 'Needs a look'", 'Bedroom back');
  // Signed out while a panel draws its screen: its late answer brings nothing back.
  await sleep(100);
  pictureHeld = Promise.withResolvers();
  did.length = 0;
  await js("document.querySelector('[data-f=\"all:screen\"]').click()");
  for (let i = 0; i < 50 && did.length < 2; i++) await sleep(50);
  await js("document.querySelector('[data-f=\"signout\"]').click()");
  await until("document.querySelector('#gw-list .note')?.textContent.includes('Sign in with a Home Assistant administrator')", 'signed out');
  pictureHeld.resolve();
  pictureHeld = null;
  await sleep(500);
  assert.equal(await js("document.querySelectorAll('.fcard, .fscreen').length"), 0, 'no panel on the page after the sign-out');
  await js("document.querySelector('#gw-list button').click()");
  await until(listed, 'signed in again');
  // A panel on a version from before all this still lists, copies and opens; the rest of it isn't offered.
  olderBedroom = true;
  Object.assign(panels, JSON.parse(initial));
  await call('Page.navigate', { url: PAGE });
  await until(listed + ' && ' + of('Bedroom') + "?.textContent.includes('older Glassworks')", 'the older panel');
  assert.equal(await js(of('Bedroom') + ".querySelectorAll('summary').length"), 0);
  assert.equal(await js(hung('Bedroom') + '.tagName'), 'DIV', 'nothing to tap');
  olderBedroom = false;
  await look(390, 'light');
  await call('Page.navigate', { url: PAGE });
  await until(listed + " && document.querySelectorAll('button.fscreen').length === 2", 'the panels on a phone');
  // The tabs by keyboard: the arrows go round, Home and End to the ends, and Tab reaches only the one that shows.
  const press = async (k, code) => { for (const type of ['rawKeyDown', 'keyUp']) await call('Input.dispatchKeyEvent', { type, key: k, code: k, windowsVirtualKeyCode: code }); };
  const onTab = () => js("document.activeElement.dataset.f + ' ' + document.getElementById('gw-panels').dataset.tab + ' ' + document.activeElement.getAttribute('aria-selected')");
  const part = await js("document.getElementById('gw-panels').dataset.tab");
  await js("document.querySelector('[role=tab][aria-selected=true]').focus()");
  for (const [k, code, to] of [['Home', 36, 'panels'], ['ArrowRight', 39, 'settings'], ['End', 35, 'shards'], ['ArrowRight', 39, 'panels'], ['ArrowLeft', 37, 'shards']]) {
    await press(k, code);
    assert.equal(await onTab(), `tab:${to} ${to} true`, k);
  }
  assert.equal(await js("document.querySelectorAll('[role=tab][tabindex=\"0\"]').length"), 1);
  assert.equal(await js("document.getElementById('gw-tab-settings').getAttribute('aria-controls')"), 'gw-settings gw-copy', 'the copy card is part of the settings');
  assert.ok(await js("[...document.querySelectorAll('[role=tab]')].every((t) => t.getAttribute('aria-controls').split(' ').every((id) => document.getElementById(id).getAttribute('aria-labelledby') === t.id))"), 'each names its part');
  await tabTo(part);
  // A panel's menu goes once something is picked in it, with Escape, and with a click elsewhere.
  await tabTo('panels');
  const more = "document.querySelector('[data-f$=\":menu:more\"]')";
  const isOpen = () => js("!!document.querySelector('.fmenu[open]')");
  const openIt = async () => { await js(more + '.focus(); ' + more + '.click()'); await until("document.querySelector('.fmenu[open]')", 'the menu'); };
  await openIt();
  await js("document.querySelector('.fmenu[open] [data-f$=\":identify\"]').click()");
  assert.equal(await isOpen(), false, 'after a pick');
  await until("document.querySelector('#gw-list .fsaid')", 'what it did');
  assert.equal(await isOpen(), false, 'nor does a redraw bring it back');
  await openIt();
  await press('Escape', 27);
  assert.equal(await isOpen(), false, 'after Escape');
  assert.ok(await js("document.activeElement.dataset.f.endsWith(':menu:more')"), 'the keyboard is back on its button');
  await openIt();
  await js("document.querySelector('#gw-head h1').click()");
  assert.equal(await isOpen(), false, 'after a click elsewhere');
  // Drawn twice in a row, as when two panels answer at once: the menu is still open after both.
  await openIt();
  await js("{ const box = () => document.querySelector('.fcard input[type=checkbox]'); for (let i = 0; i < 2; i++) box().dispatchEvent(new Event('change')); }");
  await sleep(200);
  assert.equal(await isOpen(), true, 'still open after two redraws');
  await js("document.querySelector('#gw-head h1').click()");
  await openIt();
  await js("document.querySelector('.fmenu[open] [data-f$=\":restart\"]').click()");
  assert.equal(await isOpen(), true, 'a question stays to be answered');
  await js("document.querySelector('#gw-head h1').click()");
  await tabTo(part);
  // The tab shown last is still the one, after a reload too. Each fits a phone.
  assert.equal(await js("document.getElementById('gw-panels').dataset.tab"), 'shards');
  for (const [id, name] of [['shards', null], ['settings', '27-settings-phone'], ['panels', '25-fleet-phone']]) {
    await tabTo(id);
    assert.ok(await js('document.documentElement.scrollWidth <= 390'), 'no sideways scrolling on a phone: ' + id);
    if (name) await shot(name);
  }
  await look(1440, 'dark');
  await call('Page.navigate', { url: PAGE });
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels again');
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  assert.ok(!contacted.has('203.0.113.7:8099') && !tokenInUrl, 'nothing off the network, no token in an address');
  assert.ok(!tokenTo.has('garage-panel.local:8099'), 'no token to a device that is not a panel');
  console.log('ok: fleet');
}

/** What can go wrong while changing settings on several panels: saves on their way, panels that differ, the keyboard. */
async function severalSettings() {
  const K = 'kitchen-panel.local:8099', B = 'bedroom-panel.local:8099';
  const item = (host, section, key) => panels[host].sections.find((x) => x.id === section).items.find((x) => x.key === key);
  const night = (value) => ({ key: 'Quiet hours', title: 'Quiet hours', kind: 'time-range', value, shown: value });
  /** The page anew, on its Settings tab, with the panels as they started and [change] made to them. */
  const fresh = async (change = () => {}) => {
    Object.assign(panels, JSON.parse(initial));
    for (const h of [K, B]) panels[h].sections.find((x) => x.id === 'screen').items.push(night(h === K ? '21:00-06:00' : '22:30-07:00'));
    change();
    await call('Page.navigate', { url: PAGE });
    await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels');
    await js("document.querySelector('[data-f=\"tab:settings\"]').click()");
    await until("document.querySelector('#gw-settings .gsr')", 'the settings');
    // Opening the tab asks the panels anew, one of them slowly: done once this is.
    await js('window.gwMinute()');
    requests.length = 0;
    did.length = 0;
  };
  const posts = () => requests.filter((x) => x.startsWith('POST') && x.endsWith('/manage/api/settings')).map((x) => x.split(/[ -]/)[1]);
  const rowOf = (name) => `[...document.querySelectorAll('#gw-settings .gsr')].find((e) => e.querySelector('b').textContent === '${name}')`;
  const key = async (k, code) => { for (const type of ['rawKeyDown', 'keyUp']) await call('Input.dispatchKeyEvent', { type, key: k, code: k, windowsVirtualKeyCode: code }); };
  const scopeTo = (sel) => js("document.querySelector('.fscope').open = true; document.querySelector('.fscope [data-f=\"" + sel + "\"]').click(); document.querySelector('.fscope').open = false");
  await call('Page.addScriptToEvaluateOnNewDocument', { source: 'window.setInterval = (f) => { window.gwMinute = f; return 0; };' });

  // A window of time that differs: another start keeps it on, with the end that shows. Never off.
  await fresh();
  await js(`{ const a = ${rowOf('Quiet hours')}.querySelector('input[type=time]'); a.focus(); a.value = '23:00'; a.dispatchEvent(new Event('change', { bubbles: true })); }`);
  await sleep(200);
  assert.deepEqual(posts(), [], 'nothing while the time is being typed');
  await js('document.activeElement.blur()');
  await until(rowOf('Quiet hours') + ".textContent.includes('Saved on 2 panels.')", 'the window saved');
  assert.deepEqual([K, B].map((h) => item(h, 'screen', 'Quiet hours').value), ['23:00-06:00', '23:00-06:00']);

  // Saved, but the restart fails on one: it stays saved, says why, and only the restart is offered again.
  await fresh(() => { needsRestart.add('Full screen'); restartSays[B] = 'A call is on.'; });
  await js(rowOf('Full screen') + ".querySelector('.tg').click()");
  await until(rowOf('Full screen') + ".textContent.includes('Restart now')", 'the restart offer');
  const saves = posts().length;
  await js(rowOf('Full screen') + ".querySelector('[data-f^=restart]').click()");
  await until(rowOf('Full screen') + ".textContent.includes('A call is on.')", 'why the restart failed');
  assert.ok((await js(rowOf('Full screen') + '.textContent')).includes('Saved on 1 panel.'), 'saved still');
  assert.equal(await js(rowOf('Full screen') + ".querySelectorAll('[data-f^=retry]').length"), 0, 'no second save offered');
  await shot('28-restart-failed');
  delete restartSays[B];
  await js(rowOf('Full screen') + ".querySelector('[data-f^=restart]').click()");
  await until('!' + rowOf('Full screen') + ".textContent.includes('restarts on')", 'the restart taken');
  assert.equal(posts().length, saves, 'the setting is not sent again');
  needsRestart.clear();

  // Other panels picked while a change is on its way: it still says it saves, and how it went.
  await fresh();
  saveHeld[K] = Promise.withResolvers();
  await js(rowOf('Wake word') + ".querySelector('select').value = 'okay_nabu'; " + rowOf('Wake word') + ".querySelector('select').dispatchEvent(new Event('change', { bubbles: true }))");
  await until(rowOf('Wake word') + ".textContent.includes('Saving…')", 'the save under way');
  await scopeTo('only:' + 'http://' + K);
  assert.ok((await js(rowOf('Wake word') + '.textContent')).includes('Saving…'), 'still saving');
  assert.ok(await js(rowOf('Wake word') + ".querySelector('select').disabled"), 'and off until it is done');
  saveHeld[K].resolve();
  delete saveHeld[K];
  await until(rowOf('Wake word') + ".textContent.includes('Saved on 1 panel.')", 'how it went');

  // Copying with nothing checked isn't offered, and after a copy there's a way to the next one.
  await fresh();
  const copy = "document.querySelector('#gw-copy .cpf button')";
  await js("document.querySelector('#gw-copy [data-f=copy]').click()");
  assert.equal(await js(copy + '.disabled'), false);
  await js("for (const c of document.querySelectorAll('#gw-copy .cp input')) if (c.checked) c.click()");
  assert.equal(await js(copy + '.disabled'), true, 'nothing checked');
  await js("document.querySelector('#gw-copy .cp input').click()");
  assert.equal(await js(copy + '.disabled'), false, 'one checked');
  await js(copy + '.click()');
  await until("document.getElementById('gw-copy').textContent.includes('Copied 1 setting')", 'the copy');
  assert.equal(await js(copy + '.textContent'), 'Start again');
  await js(copy + '.click()');
  await until(copy + ".textContent.startsWith('Copy to ')", 'the form again');
  assert.equal(await js("[...document.querySelectorAll('#gw-copy .cp input')].some((c) => c.disabled)"), false);

  // Different, then one panel only: its settings show, not an empty page.
  await scopeTo('scope:all');
  await js("document.querySelector('[data-f=\"part:~\"]').click()");
  await scopeTo('only:' + 'http://' + K);
  assert.ok(await js("document.querySelectorAll('#gw-settings .gsr').length") > 5, 'one panel shows all of its settings');

  // Two picked one by one stay just those two: a third that comes back isn't changed with them.
  const gone = hellos[B];
  const up = panels[B];
  await fresh(() => { delete hellos[B]; hellos['hallway-tablet.local:8099'] = 'Pixel Tablet (Glassworks)'; panels['hallway-tablet.local:8099'] = structuredClone(up); health['hallway-tablet.local:8099'] = health[B]; });
  await scopeTo('only:' + 'http://' + K);
  await scopeTo('scope:' + 'http://hallway-tablet.local:8099');
  hellos[B] = gone;
  await js('window.gwMinute()');
  assert.equal(await js("document.querySelector('.fscope summary span').textContent"), '2 of 3 panels', 'the one that came back is left out');
  delete hellos['hallway-tablet.local:8099'];
  delete panels['hallway-tablet.local:8099'];
  delete health['hallway-tablet.local:8099'];
  // It was a panel until now, so it got the token: the parts after this one look at who else does.
  tokenTo.delete('hallway-tablet.local:8099');

  // Changed at the panel since: the tab shows it within the minute, and Undo would undo that, so it goes.
  await fresh();
  await js(rowOf('Wake word') + ".querySelector('select').value = 'okay_nabu'; " + rowOf('Wake word') + ".querySelector('select').dispatchEvent(new Event('change', { bubbles: true }))");
  await until(rowOf('Wake word') + ".querySelector('[data-f^=undo]')", 'Undo');
  Object.assign(item(K, 'assist', 'Wake word'), { value: 'other', shown: 'Another word' });
  await js('document.activeElement.blur(); window.gwMinute()');
  assert.ok((await js(rowOf('Wake word') + '.textContent')).includes('Another word (Kitchen panel)'), 'what it has now');
  assert.equal(await js(rowOf('Wake word') + ".querySelectorAll('[data-f^=undo]').length"), 0);
  // A value that's on no list shows as itself, not as the first one on it.
  await scopeTo('only:' + 'http://' + K);
  assert.equal(await js(rowOf('Wake word') + ".querySelector('select').selectedOptions[0].textContent"), 'Another word');

  // An undo that one panel doesn't take says where it worked, not that all is as it was.
  await fresh();
  await js(rowOf('Full screen') + ".querySelector('.tg').click()");
  await until(rowOf('Full screen') + ".querySelector('[data-f^=undo]')", 'saved');
  await js(rowOf('Wakes when someone comes close') + ".querySelector('.tg').click()");
  await until(rowOf('Wakes when someone comes close') + ".querySelector('[data-f^=undo]')", 'saved on both');
  const screen = panels[B].sections.find((x) => x.id === 'screen');
  const kept = screen.items;
  screen.items = kept.filter((x) => x.key !== 'Wakes when someone comes close');
  await js(rowOf('Wakes when someone comes close') + ".querySelector('[data-f^=undo]').click()");
  await until(rowOf('Wakes when someone comes close') + ".textContent.includes('Put back on 1 panel.')", 'where it was put back');
  screen.items = kept;

  // The keyboard: a switch keeps the focus over its save, and arrows on a slider save once, when they rest.
  await fresh();
  await js(rowOf('Full screen') + ".querySelector('.tg').focus()");
  await js(rowOf('Full screen') + ".querySelector('.tg').click()");
  await until(rowOf('Full screen') + ".textContent.includes('Saved on')", 'saved');
  assert.ok(await js(rowOf('Full screen') + ".querySelector('.tg') === document.activeElement"), 'the focus is back');
  requests.length = 0;
  await js(rowOf('Presence range') + ".querySelector('input').focus()");
  for (let i = 0; i < 3; i++) await key('ArrowRight', 39);
  assert.deepEqual(posts(), [], 'nothing while the keys go');
  await until(rowOf('Presence range') + ".textContent.includes('Saved on')", 'the slider saved');
  assert.deepEqual(posts().sort(), ['bedroom', 'kitchen'], 'once on each');
  assert.ok(await js(rowOf('Presence range') + ".querySelector('input') === document.activeElement"), 'the slider keeps the focus');

  // The value a mixed slider stands at can be picked as it is.
  await fresh();
  await js(rowOf('Presence range') + ".querySelector('input').click()");
  await until(rowOf('Presence range') + ".textContent.includes('Saved on 1 panel.')", 'the shown value, on the other one');
  assert.equal(item(B, 'screen', 'Presence range').value, '1.2');

  // A press that ends somewhere else on the page redraws the copy card once: what's unchecked there after it stays so.
  await fresh();
  await js("document.querySelector('[data-f=copy]').click()");
  await js("document.querySelector('#gw-copy .cph').dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))");
  Object.assign(item(B, 'assist', 'Wake word'), { value: 'hey_jarvis', shown: 'Hey Jarvis' });
  await js('window.gwMinute()');
  await js("dispatchEvent(new PointerEvent('pointerup'))");
  await sleep(100);
  await js("document.querySelector('#gw-copy input[name=c]:not(:disabled)').click(); dispatchEvent(new PointerEvent('pointerup'))");
  await sleep(100);
  assert.equal(await js("document.querySelector('#gw-copy input[name=c]:not(:disabled)').checked"), false);

  // The list of panels opens within a phone's width.
  await look(390, 'light');
  await fresh();
  await js("document.querySelector('.fscope').open = true");
  const at = await js("(() => { const b = document.querySelector('.fscope > div').getBoundingClientRect(); return [b.left, innerWidth - b.right]; })()");
  assert.ok(at[0] >= 0 && at[1] >= 0, 'the list of panels fits: ' + at);
  await shot('29-which-panels-phone');
  await look(1440, 'dark');
  Object.assign(panels, JSON.parse(initial));
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  console.log('ok: settings');
}

/**
 * [part] `exact`: what a press does is what the page shows at that moment: the panels it names, the boxes as they were left, the
 * question that was asked. `follow`: the page keeps up with the panels and the sign-in by itself.
 */
async function exact(part) {
  const K = 'kitchen-panel.local:8099', B = 'bedroom-panel.local:8099', H = 'hallway-tablet.local:8099';
  const item = (host, section, key) => panels[host].sections.find((x) => x.id === section).items.find((x) => x.key === key);
  const posts = () => requests.filter((x) => x.startsWith('POST') && x.endsWith('/manage/api/settings')).map((x) => x.split(/[ -]/)[1]);
  const of = (name) => `[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('${name}'))`;
  const hall = { hello: 'Pixel Tablet (Glassworks)', panel: JSON.parse(initial)[B], health: structuredClone(health[B]) };
  for (const i of hall.panel.sections.flatMap((x) => x.items)) if (i.key === 'Presence range') Object.assign(i, { value: '2.2', shown: 'Up to 2.2 m' });
  const wasHealth = JSON.stringify(health);
  /** Every case runs, also after one that failed: the end says which. */
  const failed = [];
  const check = async (of, name, f) => {
    if (of !== part) return;
    try { await f(); } catch (e) { failed.push(name); console.log('FAILED ' + name + ': ' + e.message.split('\n')[0].slice(0, 200)); }
  };
  /** The page anew on [tab], as it all started, with the hallway's tablet up as well when [three]. */
  const fresh = async (tab, three = false) => {
    Object.assign(panels, JSON.parse(initial));
    Object.assign(health, JSON.parse(wasHealth));
    for (const all of [hellos, panels, health]) delete all[H];
    if (three) [hellos[H], panels[H], health[H]] = [hall.hello, structuredClone(hall.panel), structuredClone(hall.health)];
    await call('Page.navigate', { url: PAGE });
    await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels');
    await js(`document.querySelector('[data-f="tab:${tab}"]').click()`);
    await js('window.gwMinute()');
    requests.length = 0;
    did.length = 0;
  };
  const pick = (name, host) => js(`{ const s = document.querySelector('#gw-copy select[name=${name}]'); s.value = 'http://${host}'; s.dispatchEvent(new Event('change', { bubbles: true })); }`);
  const copyBox = (name) => `[...document.querySelectorAll('#gw-copy label.cp')].find((r) => r.querySelector('b').textContent.includes('${name}')).querySelector('input')`;
  const shownPair = () => js("['from', 'to'].map((n) => new URL(document.querySelector('#gw-copy select[name=' + n + ']').value).host)");
  await call('Page.addScriptToEvaluateOnNewDocument', { source: 'window.setInterval = (f) => { window.gwMinute = f; return 0; };' });

  // A check replaces every panel in the list. Another source after it: the card still names the panel the copy goes to.
  await check('exact', 'the copy goes where the card says', async () => {
    await fresh('settings', true);
    await js("document.querySelector('[data-f=copy]').click()");
    await js('window.gwMinute()');
    await pick('from', H);
    assert.deepEqual(await shownPair(), [H, B], 'the pickers say where it goes');
    assert.equal(await js("document.querySelector('#gw-copy button[type=submit]').textContent"), 'Copy to Bedroom panel');
    assert.ok(!(await js("[...document.querySelector('#gw-copy select[name=to]').options].some((o) => o.value.includes('hallway'))")), 'and never to itself');
    await pick('from', K);
    await js("document.querySelector('#gw-copy button[type=submit]').click()");
    await until("document.querySelector('#gw-copy .cpf span').textContent.startsWith('Copied')", 'the copy');
    assert.deepEqual([...new Set(posts())], ['bedroom'], 'and there alone');
  });
  // Two panels, the other way around: what differs is offered, not "Nothing to copy".
  await check('exact', 'two panels turned around', async () => {
    await fresh('settings');
    await js('window.gwMinute()');
    await pick('from', B);
    assert.deepEqual(await shownPair(), [B, K]);
    assert.equal(await js("document.querySelector('#gw-copy button[type=submit]').textContent"), 'Copy to Kitchen panel');
  });

  // Unchecked stays unchecked when something else changes at a panel; what nobody has seen yet comes unchecked.
  await check('exact', 'unchecked stays unchecked', async () => {
    await fresh('settings');
    await js("document.querySelector('[data-f=copy]').click()");
    await js(copyBox('Full screen') + '.click()');
    Object.assign(item(K, 'screen', 'Presence range'), { value: '1.9', shown: 'Up to 1.9 m' });
    await js('window.gwMinute()');
    assert.ok((await js(copyBox('Presence range') + ".closest('label').textContent")).includes('1.9 m'), 'the new value shows');
    assert.equal(await js(copyBox('Full screen') + '.checked'), false, 'still left out');
    assert.equal(await js(copyBox('Presence range') + '.checked'), false, 'another value than the one seen: for the person to check');
    assert.equal(await js(copyBox('Wake word') + '.checked'), true, 'the rest as it was');
    await shot('31-copy-kept-unchecked');
    // Looking at another pair and back doesn't check it again either.
    await pick('from', B);
    await pick('from', K);
    assert.equal(await js(copyBox('Full screen') + '.checked'), false);
    await js("document.querySelector('#gw-copy button[type=submit]').click()");
    await until("document.querySelector('#gw-copy .cpf span').textContent.startsWith('Copied')", 'the copy without it');
    assert.equal(item(B, 'dashboard', 'Full screen').value, 'off', 'what was left out was not sent');
    assert.equal(item(B, 'screen', 'Presence range').value, '0.8');
    assert.equal(item(B, 'assist', 'Wake word').value, 'hey_jarvis');
  });

  // One panel dims and the other can't: the sleep settings stay, and that row and each panel's own say why.
  await check('exact', "what can't be copied says why", async () => {
    await fresh('settings');
    const mode = (value, ids) => ({ key: 'sleep_mode', path: 'Sleep mode', title: 'Sleep mode', kind: 'choice', value, shown: { dim: 'Dim', off: 'Screen off' }[value], options: ids.map((i) => [i, i]) });
    const at = (host) => panels[host].sections.find((s) => s.id === 'screen').items;
    at(K).unshift(mode('dim', ['off', 'dim', 'none']));
    at(B).unshift(mode('off', ['off', 'none']));
    await js('window.gwMinute()');
    await js("document.querySelector('[data-f=copy]').click()");
    const why = (name) => js(`[...document.querySelectorAll('#gw-copy .cp.static')].find((r) => r.querySelector('b').textContent.includes('${name}'))?.querySelector('span').textContent`);
    assert.equal(await why('Sleep mode'), "Bedroom panel can't dim its screen, so what its screen does when idle stays as it is.");
    assert.equal(await why('Home Assistant'), "Each panel keeps its own Home Assistant address. It isn't copied.");
    assert.equal(await js("[...document.querySelectorAll('#gw-copy .cp')].some((r) => r.textContent.includes('Turn off when idle'))"), false, 'nor is its time offered');
    assert.equal(await js("/undefined|null/.test(document.getElementById('gw-copy').textContent)"), false);
    await shot('32-copy-cant-dim');
  });

  // Nobody has seen the card while it's folded: opened the first time, every difference is checked. From then on it remembers.
  await check('exact', 'the first look at the copy card has everything checked', async () => {
    await fresh('settings');
    Object.assign(item(K, 'screen', 'Presence range'), { value: '1.9', shown: 'Up to 1.9 m' });
    await js('window.gwMinute()');
    const fold = "document.querySelector('[data-f=copy]')";
    await js(fold + '.click()');
    assert.equal(await js(copyBox('Presence range') + '.checked'), true, 'changed before anyone looked');
    await js(copyBox('Full screen') + '.click()');
    await js(fold + '.click()');
    Object.assign(item(K, 'screen', 'Presence range'), { value: '2', shown: 'Up to 2 m' });
    await js('window.gwMinute()');
    await js(fold + '.click()');
    assert.equal(await js(copyBox('Full screen') + '.checked'), false, 'folded and back: still left out');
    assert.equal(await js(copyBox('Presence range') + '.checked'), false, 'changed since');
  });

  // Confirming a prompted setting keeps every row's explanation while the question is open, copies the ticked
  // dependent settings that appear (and restores disturbed matching ones), leaves unticked ones alone, and marks
  // only what the panel genuinely lacks as unsupported afterward.
  await check('exact', 'confirm copies ticked dependent settings and keeps explanations while open', async () => {
    await fresh('settings');
    const role = (v) => ({ key: 'Role', title: 'Role', kind: 'choice', value: v, shown: { zigbee_router: 'Zigbee router', zigbee_tcp: 'Zigbee coordinator' }[v], options: [['zigbee_router', 'Zigbee router'], ['zigbee_tcp', 'Zigbee coordinator']] });
    const channel = (v) => ({ key: 'Channel', title: 'Channel', kind: 'choice', value: v, shown: v, options: [['15', '15'], ['11', '11']] });
    panels[K].sections.find((s) => s.id === 'radio').items.push(role('zigbee_router'), sw('Led', true), sw('Power', true), channel('15'));
    panels[B].sections.find((s) => s.id === 'radio').items.push(channel('15'));
    onSave = (host, section, key, value) => {
      if (host !== B || section !== 'radio' || key !== 'on' || value !== 'on') return;
      const items = panels[B].sections.find((s) => s.id === 'radio').items;
      if (!items.some((i) => i.key === 'Role')) items.push(role('zigbee_tcp'), sw('Led', false));
      const moved = items.find((i) => i.key === 'Channel');
      moved.value = '11';
      moved.shown = '11';
    };
    const rowText = (name) => `[...document.querySelectorAll('#gw-copy .cp')].find((r) => r.querySelector('b')?.textContent === '${name}')?.textContent ?? ''`;
    try {
      await js('window.gwMinute()');
      await js("document.querySelector('[data-f=copy]').click()");
      for (const name of ['Radio › Role', 'Radio › Led', 'Radio › Power'])
        assert.ok((await js(rowText(name))).includes('if the changes above bring it up'), 'before copy: ' + name);
      await js(copyBox('Radio › Led') + '.click()');
      await js("document.querySelector('#gw-copy button[type=submit]').click()");
      await until("document.querySelector('#gw-copy .cpa')", 'the confirmation prompt');
      await shot('35-copy-confirm-open');
      const openTexts = Object.fromEntries(await Promise.all(['Radio › Role', 'Radio › Led', 'Radio › Power'].map(async (n) => [n, await js(rowText(n))])));
      const openChecked = await js("Object.fromEntries([...document.querySelectorAll('#gw-copy label.cp')].map((r) => [r.querySelector('b').textContent, r.querySelector('input').checked]))");
      await js("document.querySelector('#gw-copy .cpa button').click()");
      await until("!document.querySelector('#gw-copy .cpa') && document.querySelector('#gw-copy [data-f=copy-again]') && !document.querySelector('#gw-copy [data-f=copy-again]').disabled", 'confirmed copy finished');
      await shot('36-copy-confirmed');
      // While the question is open, no dependent row changes its explanation to unsupported.
      for (const name of ['Radio › Role', 'Radio › Led', 'Radio › Power']) {
        assert.ok(openTexts[name].includes('if the changes above bring it up'), 'while question is open: ' + name + ' -> ' + openTexts[name]);
        assert.ok(!openTexts[name].includes("doesn't have this"), 'must not say unsupported while question is open: ' + name);
      }
      assert.equal(openChecked['Radio › Role'], true, 'ticked dependent row stays checked');
      assert.equal(openChecked['Radio › Power'], true, 'ticked lacking row stays checked');
      assert.equal(openChecked['Radio › Led'], false, 'unticked dependent row stays unchecked');
      assert.equal(item(B, 'radio', 'on').value, 'on', 'confirmed switch copied');
      assert.equal(item(B, 'radio', 'Role').value, 'zigbee_router', 'ticked dependent setting copied after Confirm');
      assert.equal(item(B, 'radio', 'Channel').value, '15', 'disturbed matching setting restored after Confirm');
      assert.equal(item(B, 'radio', 'Led').value, 'off', 'unticked dependent setting left alone');
      assert.equal(item(B, 'radio', 'Power'), undefined, 'panel still lacks Power for real');
      assert.ok((await js(rowText('Radio › Power'))).includes("Bedroom panel's version or hardware doesn't have this. It isn't sent."), 'lacking setting says unsupported after Confirm');
      assert.ok((await js(rowText('Radio › Led'))).includes('Off → On'), 'unticked setting remains uncopied');
    } finally {
      onSave = null;
    }
  });

  // Confirm re-reads the target first so settings changed on the target while the question was open are never put back,
  // unticked settings that started matching during the first pass aren't kept, a second question on a dependent setting
  // comes up with its own Confirm, and a dependent setting whose source value changed unseen isn't sent on Confirm.
  await check('exact', 'confirm respects target edits, shows a second question, and checks source values', async () => {
    await fresh('settings');
    const role = (v) => ({ key: 'Role', title: 'Role', kind: 'choice', value: v, shown: { zigbee_router: 'Zigbee router', zigbee_tcp: 'Zigbee coordinator', thread: 'Thread' }[v], options: [['zigbee_router', 'Zigbee router'], ['zigbee_tcp', 'Zigbee coordinator'], ['thread', 'Thread']] });
    const power = (v) => ({ key: 'Power', title: 'Power', kind: 'choice', value: v, shown: { high: 'High', medium: 'Medium', low: 'Low' }[v], options: [['high', 'High'], ['medium', 'Medium'], ['low', 'Low']] });
    const channel = (v) => ({ key: 'Channel', title: 'Channel', kind: 'choice', value: v, shown: v, options: [['15', '15'], ['11', '11']] });
    panels[K].sections.find((s) => s.id === 'radio').items.push(role('zigbee_router'), power('high'), channel('15'));
    panels[B].sections.find((s) => s.id === 'radio').items.push(channel('15'));
    askFor = (host, section, key, answer) => host === B && section === 'radio' && key === 'Role' && answer !== 'ask-2'
      ? { title: 'Change the radio role?', detail: 'The radio restarts as a Zigbee router.', action: 'Change role', id: 'ask-2' } : null;
    onSave = (host, section, key, value) => {
      if (host !== B) return;
      // During pass 1, the unticked Wake word starts matching on the target, to prove unticked rows don't enter keep.
      if (section === 'dashboard' && key === 'Full screen') {
        Object.assign(item(B, 'assist', 'Wake word'), { value: 'hey_jarvis', shown: 'Hey Jarvis' });
        return;
      }
      const items = panels[B].sections.find((s) => s.id === 'radio').items;
      if (section === 'radio' && key === 'on' && value === 'on') {
        if (!items.some((i) => i.key === 'Role')) items.push(role('zigbee_tcp'));
        // Turning on the radio disturbs Channel (still matching) and Wake word (which was left unticked).
        const moved = items.find((i) => i.key === 'Channel');
        moved.value = '11';
        moved.shown = '11';
        Object.assign(item(B, 'assist', 'Wake word'), { value: 'okay_nabu', shown: 'Okay Nabu' });
      }
      if (section === 'radio' && key === 'Role' && value === 'zigbee_router') {
        if (!items.some((i) => i.key === 'Power')) items.push(power('low'));
      }
    };
    try {
      await js('window.gwMinute()');
      await js("document.querySelector('[data-f=copy]').click()");
      // Leave Wake word unticked.
      await js(copyBox('Wake word') + '.click()');
      await js("document.querySelector('#gw-copy button[type=submit]').click()");
      await until("document.querySelector('#gw-copy .cpa')", 'first confirmation prompt');
      // While the question is open, somebody changes a previously matching setting on Bedroom (Wakes when someone comes close)
      // and edits Kitchen's Power value before the next question draws.
      Object.assign(item(B, 'screen', 'Wakes when someone comes close'), { value: 'off', shown: 'Off' });
      Object.assign(item(K, 'radio', 'Power'), { value: 'medium', shown: 'Medium' });
      await js('window.gwMinute()');
      // Confirm #1: re-reads Bedroom so edited Wakes stays off, restores still-matching Channel, leaves unticked Wake word alone,
      // and brings up Role's own second question (with Power unchecked because Kitchen's Power changed unseen).
      await js("document.querySelector('#gw-copy .cpa button').click()");
      await until("document.querySelector('#gw-copy .cpa')?.textContent.includes('Change the radio role?')", 'second confirmation prompt');
      await shot('37-copy-second-confirm');
      assert.equal(await js(copyBox('Radio › Power') + '.checked'), false, 'dependent row whose source value changed unseen is unchecked');
      assert.equal(item(B, 'radio', 'on').value, 'on', 'first question confirmed');
      assert.equal(item(B, 'radio', 'Role').value, 'zigbee_tcp', 'second question not applied before second Confirm');
      assert.equal(item(B, 'radio', 'Channel').value, '15', 'still-matching Channel restored');
      assert.equal(item(B, 'screen', 'Wakes when someone comes close').value, 'off', 'target setting changed while question was open is not put back');
      assert.equal(item(B, 'assist', 'Wake word').value, 'okay_nabu', 'unticked setting that matched after pass 1 is not put back');
      // Confirm #2: applies Role with its own answer id and leaves source-edited Power alone.
      await js("document.querySelector('#gw-copy .cpa button').click()");
      await until("!document.querySelector('#gw-copy .cpa') && document.querySelector('#gw-copy [data-f=copy-again]') && !document.querySelector('#gw-copy [data-f=copy-again]').disabled", 'second confirm finished');
      await shot('38-copy-second-confirmed');
      assert.equal(item(B, 'radio', 'Role').value, 'zigbee_router', 'second question applied on second Confirm');
      assert.equal(item(B, 'radio', 'Power').value, 'low', 'dependent setting whose source value changed unseen is not sent');
      assert.equal(item(B, 'screen', 'Wakes when someone comes close').value, 'off', 'target edit still preserved after second Confirm');
    } finally {
      askFor = null;
      onSave = null;
    }
  });

  // Two panels called the same: their addresses say which is which.
  await check('exact', 'panels of one name are told apart', async () => {
    const [one, two] = ['b', 'h'].map((x) => devices.find((d) => d.id === x));
    const was = { name_by_user: two.name_by_user, area_id: two.area_id };
    Object.assign(two, { name_by_user: one.name_by_user, area_id: one.area_id });
    try {
      await fresh('settings', true);
      assert.deepEqual(await js("[...document.querySelector('#gw-copy select[name=to]').options].map((o) => o.textContent)"),
        ['Bedroom panel · Bedroom · ' + B, 'Bedroom panel · Bedroom · ' + H]);
      assert.equal(await js("document.querySelector('#gw-copy select[name=from]').selectedOptions[0].textContent"), 'Kitchen panel · Kitchen');
    } finally {
      Object.assign(two, was);
    }
  });

  // A question is for the panels it was asked about: with another one picked, it's asked again.
  await check('exact', 'a confirmation is for the panels it was asked about', async () => {
    await fresh('panels');
    const restart = "document.querySelector('[data-f=\"all:restart\"]')";
    const bedroom = "document.querySelector('[data-f$=\"bedroom-panel.local:8099:pick\"]')";
    await js(bedroom + '.click()');
    await js(restart + '.click()');
    assert.equal(await js(restart + '.textContent'), 'Tap again to do it');
    await js(bedroom + '.click()');
    assert.equal(await js(restart + '.textContent'), 'Restart app', 'another panel in it: not confirmed');
    await js(restart + '.click()');
    await sleep(200);
    assert.deepEqual(did, [], 'one click on two panels restarts nothing');
    await sleep(450);
    await js(restart + '.click()');
    await until("document.querySelectorAll('.fsaid').length === 2", 'both, asked about together');
    assert.deepEqual(did.splice(0).sort(), ['bedroom action restart', 'kitchen action restart']);
  });

  // The app restarted: what the row says of it goes once the panel answers, and not before. Its version comes with that answer.
  await check('follow', 'a restart is over once the panel is back, with its version', async () => {
    await fresh('panels');
    const more = `document.querySelector('[data-f="http://${K}:menu:restart"]')`;
    await js(more + '.click()');
    await sleep(450);
    await js(more + '.click()');
    await until(of('Kitchen') + ".querySelector('.fsaid')?.textContent.startsWith('Restarting')", 'the restart');
    await js('window.gwMinute()');
    assert.ok(await js(of('Kitchen') + ".querySelector('.fsaid')"), 'an answer from before it went says nothing');
    Object.assign(health[K], { up: '0 min', version: '0.9.3' });
    await js("{ const now = Date.now; Date.now = () => now() + 20000; }");
    await js('window.gwMinute()');
    assert.equal(await js(of('Kitchen') + ".querySelector('.fsaid')"), null, 'back');
    const where = await js(of('Kitchen') + ".querySelector('.fwhere').textContent");
    assert.ok(where.includes('0.9.3') && where.includes('up 0 min') && !where.includes('0.9.2'), where);
  });

  // A double click asks and isn't the answer too.
  await check('exact', 'a double click does not confirm', async () => {
    await fresh('panels');
    const restart = "document.querySelector('[data-f=\"all:restart\"]')";
    await js(restart + '.click(); ' + restart + '.click()');
    await sleep(200);
    assert.deepEqual(did, []);
    assert.equal(await js(restart + '.textContent'), 'Tap again to do it');
  });

  // Pressed while the question stands, let go once its time is up: what was under the finger is what's done.
  await check('exact', 'a press that outlasts its question still counts', async () => {
    await fresh('panels');
    const restart = "document.querySelector('[data-f=\"all:restart\"]')";
    await js(restart + '.click()');
    await js(restart + ".dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))");
    await sleep(6_200);
    await js(restart + ".click(); dispatchEvent(new PointerEvent('pointerup'))");
    await until("document.querySelectorAll('.fsaid').length === 2", 'both restarts');
    assert.deepEqual(did.splice(0).sort(), ['bedroom action restart', 'kitchen action restart']);
  });

  // A double click sends one request to each, also when the panels have answered before its second press.
  await check('exact', 'a double click asks each panel once', async () => {
    await fresh('panels');
    const update = "document.querySelector('[data-f=\"all:update\"]')";
    await js(update + '.click(); ' + update + '.click()');
    assert.equal(await js(update + '.getAttribute("aria-disabled")'), 'true');
    await until("document.querySelectorAll('.fsaid').length === 2", 'both looking');
    await js(update + '.click()');
    await sleep(200);
    assert.deepEqual(did.splice(0).sort(), ['bedroom action update', 'kitchen action update']);
    await until('!' + update + '.hasAttribute("aria-disabled")', 'free again');
    await js(update + '.click()');
    for (let i = 0; i < 40 && did.length < 2; i++) await sleep(50);
    assert.equal(did.splice(0).length, 2, 'and then it asks again');
  });

  // Menus: one at a time, and one left open holds nothing up on another part of the page.
  await check('exact', 'one menu at a time', async () => {
    await fresh('panels');
    const menu = (name) => of(name) + ".querySelector('details')";
    await js(menu('Kitchen') + ".querySelector('summary').click()");
    await until(menu('Kitchen') + '.open', "Kitchen's menu");
    await js(menu('Bedroom') + ".querySelector('summary').click()");
    await sleep(200);
    await look(360, 'light');
    await shot('33-menu-phone');
    await look(1440, 'dark');
    assert.ok(!(await js(menu('Kitchen') + '.open')), "Kitchen's closed again");
    assert.ok(await js(menu('Bedroom') + '.open'));
  });
  await check('follow', 'a menu left open does not stop the settings from following', async () => {
    await fresh('panels');
    await js(of('Kitchen') + ".querySelector('summary').click()");
    await until(of('Kitchen') + ".querySelector('details').open", 'the menu');
    await js("document.querySelector('[data-f=\"tab:settings\"]').click()");
    await js('window.gwMinute()');
    Object.assign(item(K, 'screen', 'Presence range'), { value: '2.1', shown: 'Up to 2.1 m' });
    await js('window.gwMinute()');
    assert.ok((await js("document.getElementById('gw-settings').textContent")).includes('2.1 m'), 'the new value');
    await js("document.querySelector('[data-f=\"tab:panels\"]').click()");
    assert.equal(await js("document.querySelectorAll('#gw-list details[open]').length"), 0, 'closed with its tab');
  });
  // The other way around: a question waiting under Settings doesn't stop the panels from being asked how they are.
  await check('follow', 'a question left open does not stop the health check', async () => {
    await fresh('settings');
    const radio = "[...document.querySelectorAll('#gw-settings .gsr')].find((e) => e.querySelector('[data-f^=\"v:radio\"]'))";
    await js(radio + ".querySelector('.tg').click()");
    await until(radio + ".querySelector('.cpa')", 'the question');
    await js("document.querySelector('[data-f=\"tab:panels\"]').click()");
    health[K].up = '9 days, 9 h';
    await js('window.gwMinute()');
    assert.ok((await js(of('Kitchen') + '.textContent')).includes('9 days, 9 h'));
    await js("document.querySelector('[data-f=\"tab:settings\"]').click()");
    assert.ok(await js(radio + ".querySelector('.cpa')"), 'and it still waits for its answer');
  });

  // One panel that can be reached: nothing to pick it for, so no box. Two, and there is.
  await check('exact', 'no box without a toolbar', async () => {
    await fresh('panels');
    assert.equal(await js("document.querySelectorAll('#gw-list .fcard input').length"), 2);
    const rest = devices.splice(1);
    try {
      await call('Page.navigate', { url: PAGE });
      await until("document.querySelectorAll('#gw-list .fcard').length === 1 && document.querySelector('#gw-list .chip').textContent === 'Up'", 'the only panel');
      await look(360, 'light');
      await shot('34-one-panel-phone');
      await look(1440, 'dark');
      await shot('34-one-panel');
    } finally {
      devices.push(...rest);
    }
    await fresh('panels');
    try {
      delete panels[B];
      delete hellos[B];
      await js('window.gwMinute()');
      assert.equal(await js("document.querySelectorAll('.fbar').length"), 0);
      assert.equal(await js("document.querySelectorAll('#gw-list .fcard input').length"), 0);
    } finally {
      hellos[B] = S1;
    }
  });

  // Nothing in Home Assistant yet: a button looks again, once there is one.
  await check('follow', 'the empty list looks again', async () => {
    Object.assign(panels, JSON.parse(initial));
    const all = devices.splice(0);
    try {
      await call('Page.navigate', { url: PAGE });
      await until("document.querySelector('#gw-list .note')?.textContent.includes('no Glassworks panels')", 'none');
      await look(390, 'light');
      await shot('32-none-phone');
      await look(1440, 'dark');
      devices.push(...all);
      await js("document.querySelector('[data-f=find]').click()");
      await until(listed, 'the panels, without a reload');
    } finally {
      if (!devices.length) devices.push(...all);
    }
  });

  // The sign-in ended: the next check by itself says so. Home Assistant or the panel not answering stays quiet.
  await check('follow', 'an ended sign-in shows by itself, an outage does not', async () => {
    const keptOn = [panelSignIn, accessStatus, panelKeeps];
    try {
      [panelSignIn, accessStatus, panelKeeps] = [true, 200, true];
      await js('sessionStorage.clear()');
      await fresh('panels');
      assert.ok(await js("JSON.parse(sessionStorage.getItem('gw-ha')).viaPanel"));
      await expire();
      accessStatus = 503;
      await js('window.gwMinute()');
      assert.ok((await js("document.getElementById('gw-head').textContent")).includes('Signed in as Alex'), 'an outage: quiet');
      assert.equal(await js("document.querySelectorAll('.fcard').length"), 6);
      accessStatus = 401;
      await js('window.gwMinute()');
      await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Sign in')", 'the way to sign in');
      assert.ok(!(await js("document.getElementById('gw-head').textContent")).includes('Signed in'));
      assert.equal(await js("document.querySelectorAll('.fcard').length"), 0);
      // Signed in again in another tab: Reload, once. Every later check leaves the button, and the keyboard on it, alone.
      accessStatus = 200;
      await fresh('panels');
      await expire();
      staleCsrf = true;
      await js('window.gwMinute()');
      const reload = "[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent === 'Reload')";
      await until(reload, 'Reload');
      await js('window.gwReload = ' + reload + '; window.gwReload.focus()');
      await js('window.gwMinute()');
      await js('window.gwMinute()');
      assert.ok(await js('document.activeElement === window.gwReload'), 'the focus stays on Reload');
      staleCsrf = false;
      // The panel keeps none for this browser any more: Continue, without a click first.
      accessStatus = 200;
      await fresh('panels');
      await expire();
      panelKeeps = false;
      await js('window.gwMinute()');
      await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue');
      // The tab's own sign-in: a renewal without an answer is quiet, one Home Assistant refuses isn't.
      panelSignIn = false;
      await js("document.querySelector('#gw-list button').click()");
      await until(listed, 'signed in in this tab');
      await js('window.gwMinute()');
      await expire();
      renewStatus = 503;
      await js('window.gwMinute()');
      assert.equal(await js("document.querySelectorAll('.fcard').length"), 6, 'quiet');
      // Nor does a proxy that turns the address away for a while, with a page of its own.
      renewStatus = 403;
      await js('window.gwMinute()');
      assert.equal(await js("document.querySelectorAll('.fcard').length"), 6, 'quiet too');
      assert.ok(await js("sessionStorage.getItem('gw-ha')"), 'and the sign-in is kept');
      renewStatus = 400;
      requests.length = 0;
      await js('window.gwMinute()');
      await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue after a refusal');
      await js('window.gwMinute()');
      await js('window.gwMinute()');
      await sleep(200);
      assert.deepEqual(requests.filter((x) => /auth.token|ha.keep/.test(x)), ['POST ' + HA + '/auth/token'], 'asked once: each refusal counts as a failed sign-in');
      assert.equal(await js("sessionStorage.getItem('gw-ha')"), null);
      // The same when a person's click finds out.
      renewStatus = 200;
      await js("document.querySelector('#gw-list button').click()");
      await until(listed, 'signed in once more');
      await expire();
      renewStatus = 400;
      requests.length = 0;
      await js("document.querySelector('[data-f=\"all:update\"]').click()");
      await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue after a click');
      await js('window.gwMinute()');
      await sleep(200);
      assert.deepEqual(requests.filter((x) => /auth.token/.test(x)), ['POST ' + HA + '/auth/token'], 'asked once after a click too');
    } finally {
      renewStatus = 200;
      staleCsrf = false;
      [panelSignIn, accessStatus, panelKeeps] = keptOn;
      await js('sessionStorage.clear()');
    }
  });

  Object.assign(panels, JSON.parse(initial));
  Object.assign(health, JSON.parse(wasHealth));
  for (const all of [hellos, panels, health]) delete all[H];
  tokenTo.delete(H);
  assert.deepEqual(failed, []);
  // The part after this one starts signed in, as it found it.
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelector('#gw-list button')", 'the page signed out');
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent.startsWith('Continue'))?.click()");
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels once more');
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  console.log('ok: ' + part);
}

/**
 * An install on several panels, the one this page is on among them: its app restarts under the page and forgets the sign-in it
 * kept. The run finishes with the token the tab has, and the panel gets that back after.
 */
async function overARestart() {
  await call('Page.addScriptToEvaluateOnNewDocument', { source: 'window.setInterval = (f) => { window.gwMinute = f; return 0; };' });
  [panelSignIn, panelKeeps, accessStatus, panelRun] = [true, true, 200, 'run-1'];
  Object.assign(health['kitchen-panel.local:8099'].shards[0], { can: 'install', offer: 'Install Photos 1.1.0', status: '' });
  Object.assign(health['bedroom-panel.local:8099'].shards[0], { can: 'install', offer: 'Install Photos 1.1.0', status: '' });
  const kept = () => js("JSON.parse(sessionStorage.getItem('gw-ha'))");
  const runsOutIn = (ms) => js(`{ const t = JSON.parse(sessionStorage.getItem('gw-ha')); t.until = Date.now() + ${ms}; sessionStorage.setItem('gw-ha', JSON.stringify(t)); }`);
  const photos = "[...document.querySelectorAll('#gw-shards .gsr')].find((r) => r.querySelector('b').textContent === 'Photos')";
  await js('sessionStorage.clear()');
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  assert.equal((await kept()).run, 'run-1', 'the tab knows which start its token is from');
  await js("document.querySelector('[data-f=\"tab:shards\"]').click()");
  await js(photos + ".querySelector('.row').click()");
  // Five minutes left: not enough for an install that the panel's own restart may cut off from a new one.
  await runsOutIn(5 * 60_000);
  const asked = accessAsked;
  [restartsFor, bedroomAtItUntil] = [4_000, Date.now() + 9_000];
  await js("document.querySelector('[data-f=\"shard-go\"]').click()");
  await sleep(300);
  assert.equal(accessAsked, asked + 1, 'a fresh token before it starts');
  for (let i = 0; i < 300 && !brought.length; i++) await sleep(100);
  assert.equal(brought.length, 1, 'the panel got its sign-in back');
  assert.equal(brought[0].access, 'fake-access-from-panel');
  assert.ok(brought[0].left > 1700 && brought[0].left <= 1800, 'and how long it lasts: ' + brought[0].left);
  await until(photos + ".querySelectorAll('.cp')[1].textContent.includes('Installed') && !" + photos + ".textContent.includes('1 panel')", 'Bedroom finished too, after the restart');
  assert.equal(await js("[...document.querySelectorAll('.main button')].some((b) => b.textContent.startsWith('Continue'))"), false, 'nobody had to sign in');
  const t = await kept();
  assert.equal(t.run, 'run-2');
  assert.ok(t.until < Date.now() + 27 * 60_000, 'not used to its last minute: the panel ends it before');
  assert.equal(endedAtHa.length, 0);
  await js('window.gwMinute()');
  await sleep(300);
  assert.equal(brought.length, 1, 'once');

  // The page loaded anew after another restart: the same.
  [panelRun, panelKeeps, panelSignIn] = ['run-3', false, false];
  await call('Page.navigate', { url: PAGE });
  for (let i = 0; i < 50 && brought.length < 2; i++) { await sleep(100); if (brought.length === 2) panelSignIn = true; }
  assert.equal(brought.length, 2);
  await until(listed, 'the panels, with no Continue');

  // The Manage session went with the restart: nobody can take the token back, so its last use ends the sign-in in Home Assistant.
  [panelRun, accessStatus, panelSignIn] = ['run-4', 401, true];
  await runsOutIn(40_000);
  await js('window.gwMinute()');
  for (let i = 0; i < 50 && !endedAtHa.length; i++) await sleep(100);
  assert.deepEqual(endedAtHa, [['fake-access-from-panel', 'this-one']]);
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Sign in')", 'the way to sign in');

  // Ended in the same start (signed out in another tab): the panel did that itself, and a refused token counts as a failed sign-in.
  [panelRun, accessStatus, panelKeeps] = ['run-5', 200, true];
  await js('sessionStorage.clear()');
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels again');
  panelKeeps = false;
  await js('window.gwMinute()');
  await runsOutIn(40_000);
  await js('window.gwMinute()');
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue');
  assert.equal(endedAtHa.length, 1, 'not ended twice');
  assert.equal(brought.length, 2, 'nor brought back');
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  console.log('ok: restart');
}

/** The tab was in the background for over two minutes when its panel's app restarted: the panel ended the sign-in first. */
async function endedInTheBackground() {
  await call('Page.addScriptToEvaluateOnNewDocument', { source: 'window.setInterval = (f) => { window.gwMinute = f; return 0; };' });
  [panelSignIn, panelKeeps, accessStatus, panelRun] = [true, true, 200, 'run-1'];
  await js('sessionStorage.clear()');
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  const kept = () => js("JSON.parse(sessionStorage.getItem('gw-ha'))");
  const offers = (what) => `[...document.querySelectorAll('.main button')].some((b) => b.textContent.startsWith('${what}'))`;
  const asked = () => deadAsked.length;
  assert.ok((await kept()).access, 'the tab has the panel\'s token');

  // Home Assistant only didn't answer: the token may be fine, so it stays.
  tokenDead = 'unsure';
  const had = accessAsked;
  await js('window.gwMinute()');
  await until("[...document.querySelectorAll('#gw-list .fcard .chip')].some((c) => c.textContent === 'Refused')", 'what the panels say');
  await sleep(500);
  assert.ok((await kept())?.access, 'an outage takes nothing away');
  assert.equal(accessAsked, had, 'nor asks for another');
  assert.equal(await js(offers('Continue')), false);

  // Ended before the restart: the token goes, and nobody is sent it again.
  [panelRun, panelKeeps, tokenDead] = ['run-2', false, 'gone'];
  deadAsked.length = 0;
  const ended = endedAtHa.length;
  await js('window.gwMinute()');
  await until(offers('Continue with Home Assistant'), 'Continue, not a list of refused panels');
  await shot('90-background');
  assert.equal(await kept(), null, 'the token is gone');
  const first = asked();
  for (let i = 0; i < 2; i++) { await js('window.gwMinute()'); await sleep(300); }
  assert.equal(asked(), first, 'no panel gets it again');
  assert.equal(brought.length, 0, 'nor is it brought back');
  assert.equal(endedAtHa.length, ended, 'nor does Home Assistant');

  // Another tab signed in again meanwhile: the page goes on with that.
  [panelKeeps, tokenDead, panelRun] = [true, '', 'run-2'];
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  tokenDead = 'gone';
  const given = accessAsked;
  const minute = js('window.gwMinute()');
  for (let i = 0; i < 100 && accessAsked === given; i++) await sleep(50);
  tokenDead = '';
  await minute;
  await until(listed, 'the panels, with the newer sign-in');
  assert.ok(accessAsked > given, 'a new token from the panel');

  // Loaded again with a token that ended meanwhile: the panel says so once, and the tab doesn't try it at Home Assistant too.
  [panelRun, panelKeeps, panelSignIn, tokenDead] = ['run-2b', false, false, 'gone'];
  deadAsked.length = 0;
  const sockets = wsTokens.length;
  await call('Page.navigate', { url: PAGE });
  await until(offers('Continue with Home Assistant'), 'Continue after loading it again');
  await sleep(500);
  assert.deepEqual([deadAsked, wsTokens.length, await kept()], [['kitchen-panel.local:8099'], sockets, null], 'asked once, and only by this panel');
  [panelKeeps, panelSignIn, tokenDead, panelRun] = [true, true, '', 'run-2'];

  // Signed out right after a restart, before the panel got the sign-in back: the tab ends it itself, with its token.
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  [panelRun, panelKeeps] = ['run-3', false];
  const before = endedAtHa.length;
  await js("[...document.querySelectorAll('#gw-head button')].find((b) => b.textContent === 'Sign out').click()");
  await until(offers('Continue with Home Assistant'), 'signed out');
  assert.deepEqual(endedAtHa.slice(before), [['fake-access-from-panel', 'this-one']], 'ended in Home Assistant');
  assert.equal(await kept(), null);

  // The same while the panel keeps a newer one, from another tab: both end.
  panelKeeps = true;
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  panelRun = 'run-4';
  await js("[...document.querySelectorAll('#gw-head button')].find((b) => b.textContent === 'Sign out').click()");
  await until(offers('Continue with Home Assistant'), 'signed out again');
  assert.deepEqual([endedAtHa.length - before, panelKeeps], [2, false], "the panel's, and the tab's own from before");

  // The page goes: the panel needn't keep the sign-in over a restart for it.
  [panelKeeps, lefts.length, heres.length] = [true, 0, 0];
  const said = async (list, n, what) => { for (let i = 0; i < 50 && list.length < n; i++) await sleep(100); assert.equal(list.length, n, what); };
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels');
  const opened = askedBy.at(-1);
  assert.match(opened, /^[\w-]{16}$/, 'it has a name of its own');
  // Loaded again: the old page goes, the new one is here, each by its own name.
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels again');
  await said(lefts, 1, 'says so as it goes');
  // The first may have said so as well, with the token it had just got.
  for (let i = 0; i < 50 && !heres.some((x) => x[2] !== opened); i++) await sleep(100);
  heres.splice(0, heres.length, ...heres.filter((x) => x[2] !== opened));
  assert.equal(heres.length, 1, 'says it is here, with the token the tab has');
  assert.deepEqual(lefts[0], ['fake-access-from-panel', true, opened], 'with its form token, for the page that asked for the token');
  assert.deepEqual(heres[0].slice(0, 2), ['fake-access-from-panel', true]);
  assert.notEqual(heres[0][2], opened, 'another page');
  // Kept in the browser's history and back: here again, as a page that hasn't said it goes.
  await js("dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })); dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))");
  await said(heres, 2, 'here again');
  await said(lefts, 2, 'it had gone');
  assert.equal(lefts[1][2], heres[0][2]);
  assert.equal(new Set([opened, heres[0][2], heres[1][2]]).size, 3, 'a late word about going is never about the page that is back');
  await call('Page.navigate', { url: 'about:blank' });
  await said(lefts, 3, 'gone for good');
  assert.equal(lefts[2][2], heres[1][2]);
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  console.log('ok: background');
}

/** A browser like Safari 15: a regular expression that looks back is an error there, and there's no dialog or findLast. */
async function oldBrowser() {
  const tabTo = (id) => js(`document.querySelector('[data-f="tab:${id}"]').click()`);
  await call('Page.addScriptToEvaluateOnNewDocument', { source: `{ const Real = RegExp;
    window.RegExp = new Proxy(Real, { construct(t, [p, f]) { if (/\\(\\?<[=!]/.test(String(p))) throw new SyntaxError('invalid group specifier name'); return new t(p, f); } });
    for (const name of ['at', 'findLast', 'findLastIndex', 'toSorted', 'toReversed', 'toSpliced']) delete Array.prototype[name];
    delete Object.hasOwn; delete window.structuredClone; delete String.prototype.at;
    for (const name of ['showModal', 'show', 'close', 'open']) delete HTMLDialogElement.prototype[name];
    window.gwErrors = []; addEventListener('unhandledrejection', (e) => gwErrors.push(String(e.reason))); addEventListener('error', (e) => gwErrors.push(e.message)); }` });
  await js('sessionStorage.clear()');
  await call('Page.navigate', { url: PAGE });
  await sleep(300);
  await until(listed + " || document.querySelector('#gw-list button')", 'the page');
  if (!(await js(listed))) await js("document.querySelector('#gw-list button').click()");
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels and the copy card');
  await tabTo('settings');
  const all = await js("document.querySelectorAll('#gw-settings .pc').length");
  assert.ok(all > 1, 'the settings are there');
  for (let i = 0; i < all; i++) {
    await js("document.querySelectorAll('#gw-settings .pc')[" + i + "].click()");
    await sleep(100);
    assert.ok(await js("document.querySelectorAll('#gw-settings .gsr').length > 0"), 'rows in each category');
  }
  await shot('95-old-browser');
  // A screen shown large, and closed again.
  await tabTo('panels');
  await js("document.querySelector('button.fscreen').click()");
  const large = "getComputedStyle(document.querySelector('.fbig')).display !== 'none'";
  await until(large, 'the screen, large');
  await js("[...document.querySelectorAll('.fbig button')].pop().click()");
  assert.ok(!(await js(large)), 'closed again');
  assert.deepEqual(await js('gwErrors'), []);
  console.log('ok: old browser');
}

/** The sign-ins and their ends, the handoff to a panel's own page, and copying settings. */
async function signInAndCopy() {

  // Manage on Bedroom while the token needs a slow renewal (6 s, past the click's activation): the new tab opened during
  // the click still gets the sign-in, and the post says which page it came from.
  await expire();
  tokenDelayMs = 6_000;
  const tabsBefore = (await call('Target.getTargets')).targetInfos.filter((t) => t.type === 'page').length;
  // Counts forms this tab sends itself: the handoff is sent from the new tab's own page instead (iOS Safari, 2026-11-19).
  await js("{ window.gwOwnPosts = 0; const send = HTMLFormElement.prototype.submit; HTMLFormElement.prototype.submit = function () { window.gwOwnPosts++; return send.call(this); }; }");
  await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Bedroom')).querySelector('button.mg').click()", true);
  for (let i = 0; i < 120 && !handoffs.length; i++) await sleep(100);
  tokenDelayMs = 0;
  assert.deepEqual(handoffs, [{ host: 'bedroom-panel.local:8099', from: 'kitchen-panel.local:8099', token: true }], 'one handoff, from this page');
  assert.equal((await call('Target.getTargets')).targetInfos.filter((t) => t.type === 'page').length, tabsBefore + 1, 'in a new tab');
  assert.equal(await js('window.gwOwnPosts'), 0, "sent from the new tab's own page, not targeted from this one");
  // Home Assistant doesn't answer the tab's own renewal: the tab keeps its sign-in and says Try again (CodeRabbit on #534).
  await expire();
  renewStatus = 503;
  await call('Page.navigate', { url: PAGE });
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Try again')", 'Try again for the renewal');
  assert.equal(await js("JSON.parse(sessionStorage.getItem('gw-ha'))?.refresh"), 'fake-refresh', 'the tab kept its sign-in');
  renewStatus = 200;
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent === 'Try again').click()");
  await until(listed, 'the panels after Try again');

  // Copy clicked twice: one copy runs, each setting is sent once. One is checked in case the others bring it up; this panel
  // never shows it, so it isn't sent, and the card says so. Brightness has no Auto brightness here that could bring it up.
  const posts = () => requests.filter((r) => r === 'POST bedroom-panel.local:8099/manage/api/settings').length;
  const before = posts();
  const ticked = await js("[...document.querySelectorAll('#gw-copy label.cp')].filter((l) => l.querySelector('input:checked')).map((l) => l.textContent)");
  const maybe = ticked.filter((t) => t.includes('if the changes above bring it up'));
  assert.deepEqual(maybe.map((t) => t.split('Off')[0]), ['Voice › Wake sound'], ticked.join(' | '));
  await js("const b = document.querySelector('#gw-copy button[type=submit]'); b.click(); b.click();");
  await until("document.querySelector('.cpa')", 'the copy result');
  assert.equal(posts() - before, ticked.length - maybe.length, 'a double click sent each setting once');
  for (const name of ['Screen › Brightness', 'Voice › Wake sound'])
    assert.ok((await js("document.getElementById('gw-copy').textContent")).includes(name + "Bedroom panel's version or hardware doesn't have this. It isn't sent."), name);
  await shot('03-copied-asks-first');
  await js("document.querySelector('.cpa button').click()");
  await until("!document.querySelector('.cpa')", 'the confirmed change');
  assert.ok((await js("document.querySelector('#gw-copy .cpf span').textContent")).startsWith('Copied 5 settings'), 'Change them too keeps the first run\'s results');
  await shot('04-confirmed');

  // The guards at the call sites, not only readPanel: a Manage button forced on for Garage (not a panel) and
  // Office (off the LAN) sends nothing.
  const sent = requests.length;
  // As a click (a user gesture), so the new tab a Manage opens isn't blocked as a popup.
  await js("for (const r of document.querySelectorAll('#gw-list .fcard')) if (/Garage|Office/.test(r.textContent)) { const b = r.querySelector('button.mg'); b.disabled = false; b.click(); }", true);
  await sleep(1000);
  assert.deepEqual(requests.slice(sent), [], 'a Manage forced on for a panel that is not usable sent nothing');
  // A To picker tampered with to name the Office panel: the card says why, offers no Copy, and nothing goes to it.
  await js("const s = document.querySelector('#gw-copy select[name=to]'); const o = document.createElement('option'); o.value = 'http://203.0.113.7:8099'; s.append(o); s.value = o.value; s.dispatchEvent(new Event('change'))");
  await until("document.querySelector('#gw-copy .note')?.textContent.includes('Office panel')", 'the copy card saying why it stopped');
  assert.equal(await js("document.querySelector('#gw-copy button[type=submit]')"), null);
  await shot('08-copy-to-a-panel-off-the-network');
  // A target that stops answering as a panel during a copy: the card says what was copied and why it stopped.
  Object.assign(panels, JSON.parse(initial));
  await call('Page.navigate', { url: PAGE });
  await until(listed + " && !document.getElementById('gw-copy').hidden", 'the panels again');
  hellos['bedroom-panel.local:8099'] = 'ESP32-CAM';
  await js("document.querySelector('#gw-copy button[type=submit]').click()");
  await until("document.querySelector('#gw-copy .note')?.textContent.includes('Nothing more goes to Bedroom panel')", 'the copy stopping with why');
  await shot('09-copy-target-stopped');
  hellos['bedroom-panel.local:8099'] = S1;
  Object.assign(panels, JSON.parse(initial));
  await look(390, 'dark');
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels on a phone');
  await shot('05-phone');
  await look(1440, 'light');
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels, light');
  await shot('06-light');
  admin = false;
  await look(1440, 'dark');
  await call('Page.navigate', { url: PAGE });
  await until("document.querySelector('#gw-list .note')?.textContent.includes('administrator')", 'the non-admin refusal');
  await shot('07-not-admin');
  // Sign out while Home Assistant won't take the revoke: the page says the sign-in may stay active, and Try again ends it.
  revokeOk = false;
  await js("[...document.querySelectorAll('.main button')].find((b) => b.textContent === 'Sign out').click()");
  await until("document.querySelector('#gw-list .note')?.textContent.includes(\"didn't confirm it ended the sign-in\")", 'the revoke warning');
  await shot('10-sign-out-not-confirmed');
  revokeOk = true;
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent === 'Try again').click()");
  await until("document.querySelector('#gw-list .note')?.textContent.includes('Sign in with a Home Assistant administrator')", 'signed out after Try again');
  // Sign out while a slow panel is still being read: its late answer must not bring the signed-in page back.
  admin = true;
  await js("document.querySelector('#gw-list button').click()");
  await until("[...document.querySelectorAll('#gw-list .chip')].some((c) => c.textContent === 'Asking')", 'a panel still being read');
  await js("[...document.querySelectorAll('.main button')].find((b) => b.textContent === 'Sign out').click()");
  await sleep(2500);
  assert.ok(await js("document.querySelector('#gw-list .note')?.textContent.includes('Sign in with a Home Assistant administrator') && !document.querySelector('#gw-list .chip') && document.getElementById('gw-copy').hidden"),
    'still signed out after the slow panel answered');
  assert.deepEqual(refused, [], 'the CSP blocked nothing the page did');
  // The CSP is on: a request it doesn't allow is refused, and logged.
  await js("fetch('http://203.0.113.9:1234/').catch(() => 0)");
  await sleep(300);
  assert.ok(refused.some((t) => t.includes('203.0.113.9')), 'the served CSP refuses what it should: ' + JSON.stringify(refused));
  assert.deepEqual([...tokenTo].sort(), ['bedroom-panel.local:8099', 'kitchen-panel.local:8099', 'porch-panel.local:8099'], 'the token went to the panels that answered as panels, no one else');
  // One sign-in: signed in to this Manage page with Home Assistant, All panels lists the panels with no Continue.
  panelSignIn = true;
  admin = true;
  await js('sessionStorage.clear()');
  const since = requests.length;
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels, with no second sign-in');
  assert.ok(!requests.slice(since).some((r) => r.includes('/auth/authorize')), "no trip to Home Assistant's login page");
  assert.ok(requests.slice(since).includes('POST kitchen-panel.local:8099/manage/ha/access'), "the token came from this panel's kept sign-in");
  assert.equal(wsTokens.at(-1), 'fake-access-from-panel', "and Home Assistant got that token");
  await shot('11-one-sign-in');
  // A renewal from the panel keeps who signed in, for the list's header (CodeRabbit on #534).
  const who = await js("JSON.parse(sessionStorage.getItem('gw-ha')).user");
  assert.ok(who, 'the list knows who signed in');
  await expire();
  const renewedBefore = handoffs.length;
  const renewalsBefore = accessAsked;
  await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Bedroom')).querySelector('button.mg').click()", true);
  for (let i = 0; i < 50 && handoffs.length === renewedBefore; i++) await sleep(100);
  assert.equal(accessAsked, renewalsBefore + 1, 'the Manage click renewed the token from the panel');
  assert.equal(handoffs.length, renewedBefore + 1, 'and handed it to the panel');
  assert.equal(handoffTokens.at(-1), 'fake-access-from-panel', "the panel's fresh token, not an old one");
  assert.equal(await js("JSON.parse(sessionStorage.getItem('gw-ha')).user"), who, 'still known after the renewal');
  // Sign out while Manage waits for a slow renewal from the panel, and the panel can't confirm the sign-out: the renewal's
  // late answer must not sign the page back in, and nothing goes to the other panel (CodeRabbit on #534).
  await expire();
  accessHeld = Promise.withResolvers();
  forgetOk = false;
  const handoffsBefore = handoffs.length;
  const askedBefore = accessAsked;
  const pages = async () => (await call('Target.getTargets')).targetInfos.filter((t) => t.type === 'page').length;
  const pagesBefore = await pages();
  await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Bedroom')).querySelector('button.mg').click()", true);
  for (let i = 0; i < 50 && accessAsked === askedBefore; i++) await sleep(100);
  assert.equal(accessAsked, askedBefore + 1, 'Manage asked the panel for a renewal');
  for (let i = 0; i < 50 && (await pages()) !== pagesBefore + 1; i++) await sleep(100);
  assert.equal(await pages(), pagesBefore + 1, 'the click reserved a tab');
  forgetHeld = Promise.withResolvers();
  const forgetsBefore = forgetCsrfs.length;
  await js("[...document.querySelectorAll('.main button')].find((b) => b.textContent === 'Sign out').click()");
  // While the panel ends it, there is no second Sign out to click: one attempt decides what the page shows next.
  await until("document.querySelector('#gw-list .note')?.textContent === 'Signing out…'", 'signing out');
  assert.ok(!(await js("!!document.querySelector('[data-f=signout]')")), 'no second Sign out while the first waits');
  for (let i = 0; i < 50 && forgetCsrfs.length === forgetsBefore; i++) await sleep(100);
  assert.deepEqual(forgetCsrfs.slice(forgetsBefore), [csrfOnPage], "one forget, with the page's form token");
  forgetHeld.resolve();
  forgetHeld = null;
  await until("document.querySelector('#gw-list .note')?.textContent.includes(\"didn't confirm it ended the sign-in\")", 'the sign-out warning');
  accessHeld.resolve();
  accessHeld = null;
  // The late renewal is handled once open() gives up: it closes the tab it reserved.
  for (let i = 0; i < 50 && (await pages()) !== pagesBefore; i++) await sleep(100);
  assert.equal(await pages(), pagesBefore, 'the late renewal was handled: the reserved tab is closed');
  assert.equal(await js("sessionStorage.getItem('gw-ha')"), null, 'the late renewal stored no sign-in');
  assert.equal(handoffs.length, handoffsBefore, 'nothing went to the other panel after the sign-out');
  assert.ok(await js("document.querySelector('#gw-list .note')?.textContent.includes(\"didn't confirm it ended the sign-in\")"), 'the sign-out warning stays');
  // Try again works the same way: one attempt at a time (CodeRabbit on #534).
  forgetHeld = Promise.withResolvers();
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent === 'Try again').click()");
  await until("document.querySelector('#gw-list .note')?.textContent === 'Signing out…'", 'signing out again');
  assert.ok(!(await js("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Try again')")), 'no second Try again while the first waits');
  forgetHeld.resolve();
  forgetHeld = null;
  await until("document.querySelector('#gw-list .note')?.textContent.includes(\"didn't confirm it ended the sign-in\")", 'the warning again');
  forgetOk = true;
  // Home Assistant down when the panel renews an expired token: the page says so after one request, not two.
  // Signed in to Manage with Home Assistant again: the panel keeps a new sign-in.
  panelKeeps = true;
  accessStatus = 200;
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels again, from the panel');
  await expire();
  accessStatus = 503;
  const outageBefore = accessAsked;
  await call('Page.navigate', { url: PAGE });
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Try again')", 'the outage');
  await sleep(500);
  assert.equal(accessAsked, outageBefore + 1, 'one request to the panel before the outage shows');
  assert.ok(await js("document.querySelector('#gw-list .note')?.textContent.includes(\"Can't reach Home Assistant\")"));
  // This Manage page's own sign-in ended: Sign in, not Try again.
  accessStatus = 401;
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent === 'Try again').click()");
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Sign in')", 'the ended Manage sign-in');
  assert.ok(await js("document.querySelector('#gw-list .note')?.textContent.includes('has ended')"));
  await shot('12-manage-sign-in-ended');
  accessStatus = 200;
  // Manage on a row while the panel can't renew: the panel's outage shows after one request, not two (CodeRabbit on #534).
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels, before the Manage outage');
  await expire();
  accessStatus = 503;
  const manageBefore = accessAsked;
  await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Bedroom')).querySelector('button.mg').click()", true);
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Try again')", 'the outage from Manage');
  await sleep(500);
  assert.equal(accessAsked, manageBefore + 1, 'one request to the panel from the Manage click');
  accessStatus = 200;
  // Manage while a slow panel is still being read, and the panel says the Manage sign-in ended: Sign in stays, the slow
  // panel's late answer doesn't draw the list back over it (CodeRabbit on #534).
  porchHeld = { waiting: [] };
  await call('Page.navigate', { url: PAGE });
  await until("[...document.querySelectorAll('#gw-list .fcard')].some((r) => r.textContent.includes('Bedroom') && r.querySelector('.chip')?.textContent === 'Needs a look')", 'Bedroom up');
  for (let i = 0; i < 50 && !porchHeld.waiting.length; i++) await sleep(100);
  assert.equal(porchHeld.waiting.length, 1, "Porch's read is held");
  await expire();
  accessStatus = 401;
  await js("[...document.querySelectorAll('#gw-list .fcard')].find((r) => r.textContent.includes('Bedroom')).querySelector('button.mg').click()", true);
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Sign in')", 'Sign in from the Manage click');
  // Porch answers now, after Sign in is up; the browser has it once its fetch to Porch is done.
  const porchAnswered = await js("performance.getEntriesByType('resource').filter((e) => e.name.includes('porch-panel') && e.name.includes('/manage/api/settings')).length");
  porchHeld.waiting.splice(0).forEach((answer) => answer());
  porchHeld = null;
  await until("performance.getEntriesByType('resource').filter((e) => e.name.includes('porch-panel') && e.name.includes('/manage/api/settings')).length > " + porchAnswered, "the browser got Porch's answer");
  await sleep(300);
  assert.ok(await js("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Sign in')"), 'Sign in still there after the slow panel answered');
  accessStatus = 200;
  // Signed in again in another tab: this page's form token is another session's. Reload, not a second HA sign-in.
  staleCsrf = true;
  await call('Page.navigate', { url: PAGE });
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent === 'Reload')", 'the stale page');
  assert.ok(await js("document.querySelector('#gw-list .note')?.textContent.includes('out of date')"));
  staleCsrf = false;
  // The panel no longer keeps the sign-in (an app restart): the tab's fresh token from it goes too; Continue is asked.
  await call('Page.navigate', { url: PAGE });
  await until(listed, 'the panels, with a fresh token from the panel');
  assert.ok(await js("JSON.parse(sessionStorage.getItem('gw-ha')).viaPanel"));
  panelSignIn = false;
  await call('Page.navigate', { url: PAGE });
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue after the panel forgot');
  assert.equal(await js("sessionStorage.getItem('gw-ha')"), null);
  // Continue here: the tab's own sign-in goes to this panel to keep, and the tab drops its copy, so the one sign-in also
  // serves other tabs and the panels this browser opens (2026-11-19 panel run).
  keepOk = true;
  const keptBefore = keeps.length;
  await js("[...document.querySelectorAll('#gw-list button')].find((b) => b.textContent.startsWith('Continue with Home Assistant')).click()");
  await until(listed, 'the panels after Continue, from the panel');
  assert.deepEqual(keeps.slice(keptBefore), [{ csrf: csrfOnPage, refresh: 'fake-refresh' }], "the tab's sign-in went to its own panel, with the form token");
  assert.ok(await js("JSON.parse(sessionStorage.getItem('gw-ha')).viaPanel"), 'the tab keeps no refresh token of its own now');
  assert.equal(await js("JSON.parse(sessionStorage.getItem('gw-ha')).refresh"), undefined);
  assert.equal(wsTokens.at(-1), 'fake-access-from-panel', "and the list came with the panel's token");
  keepOk = false;
  // Sign out there, and the panel confirms: Continue, with no question to the panel after it (2026-11-19 run's 404).
  const accessBeforeSignOut = accessAsked;
  forgetOk = true;
  await js("[...document.querySelectorAll('.main button')].find((b) => b.textContent === 'Sign out').click()");
  await until("[...document.querySelectorAll('#gw-list button')].some((b) => b.textContent.startsWith('Continue with Home Assistant'))", 'Continue after a confirmed sign-out');
  await sleep(300);
  assert.equal(accessAsked, accessBeforeSignOut, 'no renewal asked after the panel ended its sign-in');
  panelSignIn = true;
  panelKeeps = true;
  // The module's download stalls (CodeRabbit on #488): the page says to reload it, rather than "Finding your panels…" for good.
  stallScript = 'panels-core.js';
  await call('Page.navigate', { url: PAGE });
  for (let i = 0; i < 50 && !stalled.length; i++) await sleep(100);
  assert.equal(stalled.length, 1, 'the module asked for panels-core.js, and it hangs');
  await until("document.querySelector('#gw-list .note')?.textContent.includes(\"couldn't start\")", 'the way out when the module stalls');
  assert.ok(stalled[0].open, 'that request was still open when the notice showed');
  for (const s of stalled.splice(0)) send(s.res, 404, 'Not found.', 'text/plain');
  // The fallback's own download stalls: the module isn't held up by it.
  stallScript = 'panels-boot.js';
  await call('Page.navigate', { url: PAGE });
  for (let i = 0; i < 50 && !stalled.length; i++) await sleep(100);
  assert.equal(stalled.length, 1, 'the page asked for panels-boot.js, and it hangs');
  await until("document.getElementById('gw-panels')?.dataset.started === '1'", 'the module running past a stalled fallback');
  assert.ok(stalled[0].open, 'the fallback was still loading when the module started');
  stallScript = null;
  for (const s of stalled.splice(0)) send(s.res, 404, 'Not found.', 'text/plain');
  assert.ok(!contacted.has('203.0.113.7:8099'), 'a panel off the local network got no request at all');
  assert.ok(!haAddressSent, "no copy sent a panel's own Home Assistant address");
  assert.ok(!tokenInUrl, 'no access token in any URL');
  console.log('ok: CSP served and nothing refused; PKCE verified; the token went to', [...tokenTo].sort().join(', ') + '; nothing went to 203.0.113.7');
}
