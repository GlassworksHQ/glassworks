/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The All panels page (#466). The browser signs in to Home Assistant itself and keeps the token in this tab
// (sessionStorage). With it, the page lists the panels from Home Assistant's device registry, asks each one
// for its settings (each panel checks the token with its own Home Assistant), opens a panel's own Manage page
// signed in, and copies settings from one panel to another. No panel sees another's requests. The token goes
// only to a device Home Assistant lists as a Glassworks panel that answers as one first (readPanel).

import { words, fill, answers, bringBack, panelKeep, authorizeUrl, base64url, copyOver, current, idOf, panelAccess, panelForget, panelHolds, panelsFrom, pair, picks, pkceChallenge, plan, readPanel, revokeAt, signedOutBy, storedFor, tokenRequest, usable } from './panels-core.js';
import { readHealth } from './panels-fleet.js';
import { countText, h, head, pressing, redraw } from './panels-bits.js';
import { cards } from './panels-cards.js';
import { settings } from './panels-settings.js';
import { shards } from './panels-shards.js';

const root = document.getElementById('gw-panels');
Object.assign(words, JSON.parse(root.dataset.words));

// Running, imports loaded: panels-boot.js leaves the page alone.
root.dataset.started = '1';
const ha = (root.dataset.ha || '').replace(/\/+$/, '');
const session = root.dataset.session || '';
/** The panel keeps this browser's Manage sign-in with Home Assistant: All panels uses it, with no second sign-in. */
// Whether this panel keeps a Home Assistant sign-in for this session; true too once this tab hands it its own (panelKeep).
let haSignIn = root.dataset.haSignin === '1';
const csrf = root.dataset.csrf || '';
const listCard = document.getElementById('gw-list');
const copyCard = document.getElementById('gw-copy');
const settingsCard = h('section', { class: 'card list', id: 'gw-settings', hidden: true });
const shardsCard = h('section', { class: 'card list', id: 'gw-shards', hidden: true });
copyCard.before(settingsCard, shardsCard);
/** The page's three parts. The one that shows is remembered in this tab, over a sign-in at Home Assistant too. */
const TABS = [['panels', words.tabPanels, listCard], ['settings', words.tabSettings, settingsCard], ['shards', words.shards, shardsCard]];
const tabs = h('div', { class: 'seg', role: 'tablist', 'aria-label': words.parts, hidden: true });
const headline = document.getElementById('gw-head');
headline.append(tabs);
words.title = headline.querySelector('h1').textContent;
const about = headline.querySelector('.say').textContent;

let latest = [];
const headHeld = pressing(headline, () => top(...latest));

/** The page's headline, and the line under it. Without words, the ones it came with. */
function top(title = words.title, ...line) {
  // Sign out is in that line: while it's pressed, the button must stay the one its click comes to.
  latest = [title, ...line];
  if (headHeld()) return;
  const h1 = headline.querySelector('h1');
  const say = headline.querySelector('.say');
  if (h1.textContent !== title) h1.textContent = title;
  const kids = line.length ? line : [about];
  // Only when it says something else: a press on Sign out must still find it there.
  if (say.textContent !== kids.map((x) => x.textContent ?? x).join('')) redraw(say, ...kids);
}
const clientId = location.origin + '/';
/** What this page goes by at the panel, which counts the pages that have a token. A new one each time it goes, as it may come back. */
let page = random(12);
const KEY = 'gw-ha';
const STATE = 'gw-ha-state';
const VERIFIER = 'gw-ha-verifier';

/** Shows the picked part, or the panels while that one has nothing to show (signed out, or one panel only). */
function drawTabs() {
  const has = TABS.filter(([, , card]) => card === listCard || !card.hidden);
  const want = load('gw-tab');
  const on = has.some(([id]) => id === want) ? want : 'panels';
  root.dataset.tab = on;
  tabs.hidden = has.length < 2;
  redraw(tabs, ...has.map(([id, label, card]) => h('button', { type: 'button', role: 'tab', id: 'gw-tab-' + id, 'aria-selected': String(id === on), 'aria-controls': card === settingsCard ? card.id + ' ' + copyCard.id : card.id, tabindex: id === on ? '0' : '-1', 'data-f': 'tab:' + id, onclick: () => show(id) }, label)));
  // A part is a tab's only while there are tabs.
  for (const [id, , card] of TABS) for (const c of card === settingsCard ? [card, copyCard] : [card]) {
    if (tabs.hidden) for (const a of ['role', 'aria-labelledby']) c.removeAttribute(a);
    else { c.setAttribute('role', 'tabpanel'); c.setAttribute('aria-labelledby', 'gw-tab-' + id); }
  }
}

function show(id) {
  if (id !== 'panels') view.fold();
  keep('gw-tab', id);
  drawTabs();
  if (id === 'settings') check();
}

// The arrow keys go from tab to tab, as a screen reader says they do.
tabs.addEventListener('keydown', (e) => {
  const all = [...tabs.children];
  const at = all.indexOf(document.activeElement);
  const to = { ArrowRight: at + 1, ArrowLeft: at - 1 + all.length, Home: 0, End: all.length - 1 }[e.key];
  if (at < 0 || to == null || e.ctrlKey || e.altKey || e.metaKey || e.shiftKey) return;
  e.preventDefault();
  const next = all[to % all.length].dataset.f;
  show(next.slice('tab:'.length));
  tabs.querySelector('[data-f="' + next + '"]').focus();
});

/** Every panel found, with what it answered: { ...panel, reach, settings }. */
let panels = [];

/** Bumped by each start and sign-out: a slower, older start finds it changed and draws nothing (CodeRabbit on #488). */
let generation = 0;

/** A copy is running: another Copy or Change them too waits for it to end. */
let applying = false;

// ------------------------------------------------------------------ the page's cards

function say(card, title, text, ...buttons) {
  card.replaceChildren(head(title), h('div', { class: 'row static note' }, h('span', {}, text), ...buttons));
  // The list made room for a message (signed out, an outage): nothing of the panels stays on the page.
  if (card === listCard) {
    view.clear();
    many.clear();
    addOns.clear();
    drawTabs();
    top();
  }
}

// ------------------------------------------------------------------ Home Assistant's sign-in, in this tab

function load(k) { try { return sessionStorage.getItem(k); } catch { return null; } }
function keep(k, v) { try { v == null ? sessionStorage.removeItem(k) : sessionStorage.setItem(k, v); } catch { /* private mode: sign in again */ } }

function stored() {
  return storedFor(load(KEY), ha, session);
}

/** A sign-in kept for another Manage session (someone signed out of Manage in this tab): end it in Home Assistant. */
function dropOthers() {
  const raw = load(KEY);
  if (!raw || stored()) return;
  keep(KEY, null);
  try {
    const t = JSON.parse(raw);
    if (t && t.ha && t.refresh) revokeAt(t.ha, t.refresh);
  } catch { /* nothing kept worth ending */ }
}

const tokenCall = (form) => tokenRequest(ha, form);

/**
 * A current access token, good for [needed] ms at least: renewed from the refresh token before it runs out; null when signed
 * out, also when a sign-out came while it was being renewed: the renewal then stores nothing (CodeRabbit on #534).
 */
async function token(needed = 60_000) {
  const t = stored();
  if (!t) return null;
  if (Date.now() < t.until - needed) return t.access;
  if (t.viaPanel) return fromPanel();
  const mine = generation;
  let j;
  try {
    j = await tokenCall({ grant_type: 'refresh_token', refresh_token: t.refresh, client_id: clientId });
  } catch (e) {
    // Refused, it goes: asked again with it, Home Assistant counts one more failed sign-in from this address.
    if (e.ended && stored()?.refresh === t.refresh) keep(KEY, null);
    throw e;
  }
  if (mine !== generation) return null;
  keep(KEY, JSON.stringify({ ...t, access: j.access_token, until: Date.now() + j.expires_in * 1000 }));
  return j.access_token;
}

/** Back from Home Assistant's login page with `?code=…&state=…`: trade the code for this tab's tokens. */
async function finishSignIn() {
  const q = new URLSearchParams(location.search);
  if (!q.has('code') && !q.has('error')) return;
  history.replaceState(null, '', location.pathname);
  const want = load(STATE);
  const verifier = load(VERIFIER);
  keep(STATE, null);
  keep(VERIFIER, null);
  if (q.has('error')) throw new Error(words.canceled);
  if (!want || !verifier || q.get('state') !== want) throw new Error(words.expired);
  const j = await tokenCall({ grant_type: 'authorization_code', code: q.get('code'), client_id: clientId, code_verifier: verifier });
  keep(KEY, JSON.stringify({ ha, session, access: j.access_token, refresh: j.refresh_token, until: Date.now() + j.expires_in * 1000 }));
}

function random(n) {
  const b = new Uint8Array(n);
  crypto.getRandomValues(b);
  return base64url(b);
}

/** To HA's login page, with a state and a PKCE verifier this tab keeps for the way back. Not when that page wouldn't load. */
async function signIn() {
  const mine = generation;
  if (!(await answers(ha))) {
    if (mine === generation) say(listCard, words.heading, words.haUnavailable, h('button', { class: 'pill primary', type: 'button', onclick: signIn }, words.continue));
    return;
  }
  if (mine !== generation) return;
  const state = random(18);
  const verifier = random(32);
  keep(STATE, state);
  keep(VERIFIER, verifier);
  location.assign(authorizeUrl(ha, location.origin, state, pkceChallenge(verifier)));
}

/** Home Assistant drops the refresh token and every access token made from it: no panel can use them after. */
/** An access token from the sign-in this panel keeps for the Manage session, kept in the tab; null when it keeps none. */
async function fromPanel() {
  const mine = generation;
  const was = stored();
  const a = haSignIn ? await panelAccess(csrf, undefined, undefined, page) : null;
  if (mine !== generation) return null;
  // An outage keeps the sign-in where it is: the page says so and tries again, rather than asking for a new one.
  if (a && a.outage) throw Object.assign(new Error(a.problem), { panel: true });
  if (a && a.manageEnded) {
    endOwn(was, a.run);
    keep(KEY, null);
    throw Object.assign(new Error(a.problem), { panel: true, manageEnded: true });
  }
  if (a && a.stale) throw Object.assign(new Error(a.problem), { panel: true, stale: true });
  if (!a || a.none) { endOwn(was, a?.run); keep(KEY, null); return null; }
  // A renewal keeps who signed in, for the list's header; stored() is already this HA and this session's, or null.
  const user = was && was.viaPanel ? was.user : undefined;
  keep(KEY, JSON.stringify({ ha, session, viaPanel: true, user, run: a.run, access: a.access_token, until: Date.now() + a.expires_in * 1000 }));
  return a.access_token;
}

/**
 * The panel's app restarted ([run], its start now, isn't the one [t]'s token is from), so it forgot the sign-in that token
 * is from, and couldn't be given it back: the token's last use is to end that sign-in in Home Assistant, which otherwise
 * lists it for weeks. Nobody waits for it. In the same start, the panel has ended it itself.
 */
function endOwn(t, run) {
  if (fromBefore(t, run) && Date.now() < t.until) endWith(t);
}

/** Whether [t] is a token this panel gave in an earlier start than [run]. */
const fromBefore = (t, run) => !!(t?.viaPanel && t.run && run && t.run !== run);

/** Ends the sign-in [t]'s token is from in Home Assistant, with that token: true once it's ended, or wasn't taken any more. */
async function endWith(t) {
  try {
    const [all] = await ask(t.access, ['auth/refresh_tokens']);
    const own = all.find((x) => x.is_current);
    if (!own) return false;
    await ask(t.access, [{ type: 'auth/delete_refresh_token', refresh_token_id: own.id }]);
    return true;
  } catch (e) {
    return e.signIn === true;
  }
}

/**
 * This panel ([got], its answer to the token [access]) says Home Assistant no longer takes the token it gave this tab: its
 * sign-in was ended meanwhile, as before a restart while this tab was in the background. Whatever the panel keeps now, the
 * token goes, and the page starts anew: with the panel's newer sign-in, or with Continue. True when it did.
 */
async function letGoOfGone(got, access) {
  const ours = () => stored()?.viaPanel && stored().access === access;
  if (!got.self || !got.reach.gone || !ours()) return false;
  const mine = generation;
  const kept = await panelHolds(csrf);
  if (kept == null || mine !== generation || !ours()) return false;
  keep(KEY, null);
  haSignIn = kept;
  start();
  return true;
}

/** The panel's app may have restarted while this page was open: it gets this tab's sign-in back then ([bringBack]). */
async function keepAfterRestart() {
  const t = stored();
  if (!t?.viaPanel || Date.now() >= t.until) return false;
  const mine = generation;
  const got = await bringBack(csrf, t, (t.until - Date.now()) / 1000);
  if (!got) return false;
  if (got.gone) {
    if (mine === generation && stored()?.access === t.access) keep(KEY, null);
    return false;
  }
  // What the tab has by now, which may be newer than what it asked with.
  const now = stored();
  if (mine !== generation || now?.access !== t.access || now.run === got.run) return true;
  // The panel ends one it was brought a little before its time (ManageServer.END_BEFORE_MS): the tab stops using it before that.
  keep(KEY, JSON.stringify({ ...now, run: got.run, until: now.until - (got.brought ? 3 * 60_000 : 0) }));
  return true;
}

/** Ends [t] where it lives: the panel's kept sign-in through the panel, the tab's own at Home Assistant. */
const end = (t) => (t.viaPanel ? endAtPanel(t) : revokeAt(ha, t.refresh));

/**
 * As [panelForget]. A panel that restarted since can't end the sign-in the tab's token is from, only another it may keep by
 * now: that token is all that's left of it, so the tab ends it itself.
 */
async function endAtPanel(t) {
  const r = await panelForget(csrf);
  if (!r.run) return r;
  const ended = fromBefore(t, r.run) ? await endWith(t) : true;
  return r.ended ? 'ended' : ended;
}

// The page shows, loaded or back from the browser's history, with a token it has already: the panel counts it in.
addEventListener('pageshow', () => tellPanel('here'));

// The page goes: once the last one with that token has, the panel needn't keep the sign-in over a restart. This may get there
// after the first word of the page that takes its place, so it's only about this one, by its name.
addEventListener('pagehide', () => {
  tellPanel('away');
  page = random(12);
});

function tellPanel(what) {
  const t = stored();
  if (t?.viaPanel) navigator.sendBeacon('/manage/ha/keep', new URLSearchParams({ csrf, page, [what]: t.access }));
}

async function signOut() {
  const t = stored();
  panels = [];
  keep(KEY, null);
  if (!t) return start();
  return ending(t);
}

/**
 * Ends [t], from Sign out or its Try again. The list or the button goes first, so a second click can't start another
 * attempt while this one waits, and only the newest attempt decides what the page shows next (CodeRabbit on #534).
 */
async function ending(t) {
  const mine = ++generation;
  copyCard.hidden = true;
  copyHeld.drop();
  say(listCard, words.heading, words.signingOut);
  const ok = await end(t);
  if (mine !== generation) return;
  // The panel ended (or dropped) the sign-in it kept: the page knows it keeps none now, and asks for Continue without
  // asking the panel again (that question could only get "none kept", a 404 in its Log).
  if (t.viaPanel && (ok === true || ok === 'left' || ok === 'ended')) haSignIn = false;
  if (ok === 'busy') {
    return say(listCard, words.heading, words.signOutBusy,
      h('button', { class: 'pill', type: 'button', onclick: () => ending(t) }, words.retry));
  }
  if (ok === 'left') {
    return say(listCard, words.heading,
      words.addressChanged,
      h('button', { class: 'pill', type: 'button', onclick: start }, words.startOver));
  }
  if (ok === 'stale') {
    return say(listCard, words.heading,
      words.outdated,
      h('button', { class: 'pill primary', type: 'button', onclick: () => location.reload() }, words.reload));
  }
  if (ok === 'ended') {
    return say(listCard, words.heading,
      words.manageEnded,
      h('button', { class: 'pill primary', type: 'button', onclick: () => location.assign('/') }, words.signIn));
  }
  return ok ? start() : revokeFailed(t);
}

/** Home Assistant didn't confirm the revoke: the sign-in may stay active there. Say so, with a way to try again. */
function revokeFailed(t) {
  copyCard.hidden = true;
  say(listCard, words.heading,
    words.unconfirmed,
    h('button', { class: 'pill', type: 'button', onclick: () => ending(t) }, words.retry));
}

/** Home Assistant's websocket: [types] asked in turn, their results in that order. One with more to say than its type is the whole message. */
function ask(access, types) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(ha.replace(/^http/, 'ws') + '/api/websocket');
    const out = [];
    let left = types.length;
    const end = (f) => { clearTimeout(timer); ws.onclose = null; ws.close(); f(); };
    const timer = setTimeout(() => end(() => reject(new Error(words.haTimeout))), 15_000);
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.type === 'auth_required') ws.send(JSON.stringify({ type: 'auth', access_token: access }));
      else if (m.type === 'auth_ok') types.forEach((type, i) => ws.send(JSON.stringify({ id: i + 1, ...(typeof type === 'string' ? { type } : type) })));
      else if (m.type === 'auth_invalid') end(() => reject(Object.assign(new Error(words.denied), { signIn: true })));
      else if (m.type === 'result') {
        if (!m.success) return end(() => reject(new Error(fill(words.requestFailed, { reason: (m.error && m.error.message) || words.unknown }))));
        out[m.id - 1] = m.result;
        if (--left === 0) end(() => resolve(out));
      }
    };
    ws.onclose = () => end(() => reject(new Error(words.haOffline)));
  });
}

// ------------------------------------------------------------------ the panels

const TONE = { asking: ['work', words.asking], up: ['ok', words.online], down: ['bad', words.offline], refused: ['bad', words.refused], busy: ['work', words.busy], unchecked: ['work', words.noAnswer], stranger: ['bad', words.notPanel], remote: ['off', words.notLocal] };

/** A panel's own Manage page, in a new tab, signed in there with this tab's token (the panel checks it with Home Assistant). */
async function open(p, next = '/') {
  if (p.self) return location.assign(next);
  if (!usable(p)) return;
  // The new tab is opened now, during the click: after a slow token renewal the click no longer counts, and the
  // browser would block a new tab as a pop-up (CodeRabbit on #488). Blocked anyway: this tab goes there instead.
  // No rel: the panel there gets the token in the post anyway, so what window.opener would add (it could only send
  // this tab elsewhere; it can't read it, being another origin) gives it nothing more.
  const name = 'gw-manage-' + random(9).replace(/[^A-Za-z0-9]/g, '');
  const tab = window.open('about:blank', name);
  const mine = generation;
  let access = null;
  let problem = null;
  try {
    access = await token();
  } catch (e) {
    problem = e;
  }
  // Signed out meanwhile: nothing goes to the panel, and the page keeps what the sign-out drew.
  if (mine !== generation) {
    if (tab) tab.close();
    return;
  }
  if (!access) {
    if (tab) tab.close();
    // The panel's own answer, as it gave it: no second request to it (CodeRabbit on #534).
    return problem && (problem.panel || problem.transient) ? panelProblem(problem) : start();
  }
  const fields = { token: access, next, from: location.host };
  // The form goes into the new tab's own page and is sent from there: iOS Safari can lose the link from this tab to a
  // window it opened by name, and the tab stays on about:blank (2026-11-19 panel run, once). about:blank shares this
  // page's origin, so this tab can write it. If it can't, the named target as before.
  if (tab && postIn(tab, p.origin, fields)) return;
  const f = h('form', { method: 'post', action: p.origin + '/manage/ha/token', target: tab ? name : '_self' },
    ...Object.entries(fields).map(([k, v]) => h('input', { type: 'hidden', name: k, value: v })));
  document.body.append(f);
  f.submit();
  f.remove();
}

/**
 * The handoff form, built in [tab]'s page (the reserved about:blank) and sent from there; false when that page can't be
 * written, for one: reading the document of a tab sent to another site meanwhile throws, so that's inside the try too. The token is a form field, never in a URL. `from` names this page for the other panel's Log: Safari posts
 * from a new tab with `Origin: null` (2026-11-18 panel run).
 */
function postIn(tab, origin, fields) {
  try {
    const doc = tab.document;
    const f = doc.createElement('form');
    f.method = 'post';
    f.action = origin + '/manage/ha/token';
    for (const [k, v] of Object.entries(fields)) {
      const i = doc.createElement('input');
      i.type = 'hidden';
      i.name = k;
      i.value = v;
      f.append(i);
    }
    (doc.body || doc.documentElement).append(f);
    f.submit();
    return true;
  } catch {
    return false;
  }
}

/** A token for what a person just asked for, good for [needed] ms, or null: signed out meanwhile, or the page has said what's wrong. */
async function askToken(needed) {
  const mine = generation;
  let t = null;
  let problem = null;
  try {
    t = await token(needed);
  } catch (e) {
    problem = e;
  }
  if (mine !== generation) return null;
  if (!t) {
    if (problem && (problem.panel || problem.transient)) panelProblem(problem);
    else start();
  }
  return t;
}

/** The page says it's out of date ([panelProblem]): only loading it again helps. */
let outdated = false;

/** A token for a check nobody clicked for, or null. A sign-in that's over says so at once; an outage stays quiet. */
async function quietToken(stale) {
  // It says to reload already: said again, it would take the keyboard's focus off the button.
  if (outdated) return null;
  const had = !!stored();
  let t = null;
  let problem = null;
  try {
    t = await token();
  } catch (e) {
    problem = e;
  }
  if (stale()) return null;
  if (t) return t;
  if (problem?.panel && signedOutBy(problem)) panelProblem(problem);
  // Home Assistant ended the tab's own, or the panel keeps none for this browser any more and the tab has dropped its copy ([fromPanel]).
  else if (signedOutBy(problem) || had && !problem && !stored()) start();
  return null;
}

/** How often each panel was asked anew, by address: a slower answer from before a newer question is dropped. */
const asks = new Map();

/** Asks [p] for everything anew: its settings, then how it's doing. Draws nothing after a sign-out. */
async function again(p) {
  const mine = generation;
  const ask = (asks.get(p.origin) || 0) + 1;
  asks.set(p.origin, ask);
  const stale = () => mine !== generation;
  const t = await quietToken(stale);
  if (!t || stale()) return;
  const got = await readAll(p, t, stale);
  if (await letGoOfGone(got, t)) return;
  if (p.self && usable(got) && !stale()) keepAfterRestart();
  if (stale() || asks.get(p.origin) !== ask) return;
  const before = panels.find((x) => x.origin === p.origin);
  panels = panels.map((x) => (x.origin === p.origin ? got : x));
  drawList(stored()?.user || '');
  many.draw();
  // The copy card only when it shows this panel's old settings: what someone checked there stays, and so does a result.
  if (otherSettings(before, got) && !copyHeld()) copyAgain();
}

/** Whether the copy card shows [before]'s settings and [now] has others. */
const otherSettings = (before, now) => !applying && copying.includes(now.origin) && JSON.stringify(before?.settings) !== JSON.stringify(now.settings);

/** [p] with its settings and its health; one that doesn't answer as a panel gets no token for either ([usable]). */
async function readAll(p, t, stale) {
  const got = await readPanel(p, t, undefined, undefined, undefined, undefined, stale);
  return { ...got, health: undefined, old: undefined, silent: undefined, ...(await healthOf(got, t, stale)) };
}

/** How [p] is doing ([readHealth]), and when it was `asked`. */
async function healthOf(p, t, stale) {
  const asked = Date.now();
  return { ...(await readHealth(p, t, undefined, undefined, undefined, stale)), asked };
}

const ctx = { panels: () => panels, access: askToken, again, find: () => start(), open, signOut, tone: TONE, head: top, stale: () => { const mine = generation; return () => mine !== generation; } };
const view = cards({ ...ctx, card: listCard });
const several = settings({ ...ctx, card: settingsCard });
const many = { ...several, draw: () => { several.draw(); drawTabs(); } };
const addOns = shards({ ...ctx, card: shardsCard });

function drawList(user) {
  view.draw(user);
  addOns.draw();
  drawTabs();
}

/** How often the page asks the panels how they are, while someone looks at it. */
const EVERY_MS = 60_000;
/** Back after this long, the settings are asked for again at once. */
const AWAY_MS = 20_000;
let checking = null;
let checked = Date.now();
const check = () => (checking ??= checkAll().finally(() => { checking = null; checked = Date.now(); }));
setInterval(check, EVERY_MS);
// Back on the settings: what changed at the panels meanwhile shows now, not within the minute.
document.addEventListener('visibilitychange', () => {
  if (!document.hidden && root.dataset.tab === 'settings' && Date.now() - checked > AWAY_MS) check();
});

async function checkAll() {
  // Only what shows can be under someone's hand: a question left open on another part holds nothing up.
  const busy = root.dataset.tab === 'settings' ? many.busy() : root.dataset.tab === 'panels' && view.busy();
  if (document.hidden || applying || busy || !panels.length || !stored()) return;
  // The first round is still coming in.
  if (panels.some((p) => p.reach.state === 'asking')) return;
  const mine = generation;
  const asked = panels;
  const stale = () => mine !== generation;
  const t = await quietToken(stale);
  if (!t || stale()) return;
  // One that's up only says how it is; one that doesn't, or wasn't up, is asked from the start: it may be gone, or back.
  // While the settings show, each is asked for them too: someone may have changed one at the panel.
  const whole = root.dataset.tab === 'settings';
  const now = await Promise.all(asked.map(async (p) => {
    const h = usable(p) && !whole ? await healthOf(p, t, stale) : {};
    return h.health || h.old ? { ...p, ...h } : readAll(p, t, stale);
  }));
  if (stale()) return;
  const self = now.find((p) => p.self);
  if (self && await letGoOfGone(self, t) || stale()) return;
  if (self && usable(self)) keepAfterRestart();
  // What a person did meanwhile read some of them anew: those stay as they are.
  const before = panels;
  panels = panels.map((p, i) => (p === asked[i] ? now[i] : p));
  drawList(stored()?.user || '');
  if (before.some((p, i) => otherSettings(p, panels[i])) && !copyHeld()) copyAgain();
  if (!many.busy()) many.draw();
}

// ------------------------------------------------------------------ copying settings

function options(selected, skip) {
  const up = panels.filter(usable);
  const called = (p) => p.name + (p.area ? ' · ' + p.area : '');
  // Two that are called the same are told apart by their addresses.
  const twice = (p) => up.filter((x) => called(x) === called(p)).length > 1;
  return up.filter((p) => p.origin !== skip?.origin).map((p) => h('option', { value: p.origin, selected: p.origin === selected.origin }, called(p) + (twice(p) ? ' · ' + p.host : '')));
}

const copyAgain = () => {
  if (!applying && copying.length) drawCopy(...copying.map((o) => panels.find((x) => x.origin === o)));
};
const copyHeld = pressing(copyCard, copyAgain);

/** The copy card starts folded: most changes are made in the settings over it. */
let copyOpen = false;

function copyHead(...right) {
  copyCard.classList.toggle('shut', !copyOpen);
  return head(words.copy, ...right, h('button', { class: 'pill sm', type: 'button', 'aria-expanded': String(copyOpen), 'data-f': 'copy', onclick: (e) => {
    copyOpen = !copyOpen;
    if (copyOpen) looked.add(copying.join('\n'));
    copyCard.classList.toggle('shut', !copyOpen);
    e.target.setAttribute('aria-expanded', String(copyOpen));
    e.target.textContent = copyOpen ? words.fold : words.unfold;
  } }, copyOpen ? words.fold : words.unfold));
}

/** The addresses of the panels the copy card shows; none while it shows a copy's result. */
let copying = [];
/** What's checked in the copy card ([picks]), by the two panels' addresses: a redraw leaves it as the person did. */
const picked = new Map();
/** The pairs someone has seen in it: until then there's nothing to remember, and every difference is checked when it opens. */
const looked = new Set();

function drawCopy(fromP, toP, result, carry) {
  // A panel that isn't usable now (a picker tampered with, or one that stopped answering as a panel): say why, send nothing.
  const bad = [fromP, toP].map((p) => current(panels, p)).find((p) => p && !usable(p));
  if (bad) {
    copyCard.hidden = false;
    return copyCard.replaceChildren(copyHead(), h('div', { class: 'row static note' },
      h('span', {}, copied(result, bad) + stopped(bad)), h('button', { class: 'pill', type: 'button', onclick: () => drawCopy() }, words.startOver)));
  }
  const up = panels.filter(usable);
  if (up.length < 2) {
    copyCard.hidden = true;
    return;
  }
  copyCard.hidden = false;
  [fromP, toP] = pair(panels, fromP, toP);
  copying = result ? [] : [fromP.origin, toP.origin];
  const both = fromP.origin + '\n' + toP.origin;
  const pick = (name, now, skip) => h('select', { class: 'fld', name, onchange: (e) => {
    const p = panels.find((x) => x.origin === e.target.value);
    drawCopy(name === 'from' ? p : fromP, name === 'to' ? p : toP);
  } }, options(now, skip));
  const { rows, same, kept } = plan(fromP.settings, toP.settings);
  const rowKey = (r) => r.section + '\n' + r.key;
  const samePick = (r) => !!(carry?.chosen.has(rowKey(r)) && carry.chosen.get(rowKey(r)) === r.value);
  const asked = result ? rows.filter((r) => r.state === 'send' && result.get(rowKey(r))?.state === 'ask' && (!carry || samePick(r))) : [];
  // A copy's result only lists what was there to send: what didn't come up after all is said as it is, once no question is open.
  const send = rows.filter((r) => r.state === 'send' || r.state === 'with' && (!result || asked.length));
  if (copyOpen) looked.add(both);
  const checks = result ? null : picks(looked.has(both) ? picked.get(both) : undefined, send);
  if (checks) picked.set(both, checks);
  const grey = { missing: fill(words.unsupported, { name: toP.name }), with: fill(words.unsupported, { name: toP.name }), cant: fill(words.cant, { name: toP.name }), cantDim: fill(words.cantDim, { name: toP.name }), skip: words.skip };
  const lines = rows.map((r) => {
    const done = result && result.get(rowKey(r));
    if (!send.includes(r)) return h('div', { class: 'row static quiet cp' }, h('div', {}, h('b', {}, r.label), h('span', {}, r.why ?? grey[r.state])));
    const now = done ? (done.state === 'done' ? words.copied : done.state === 'pending' ? words.pending : done.state === 'ask' ? words.asks : done.why) : r.state === 'with' ? fill(words.withOthers, { then: r.from }) : r.to + ' → ' + r.from;
    return h('label', { class: 'row cp' + (done && done.state === 'failed' ? ' bad' : '') },
      h('input', { type: 'checkbox', name: 'c', value: rowKey(r), checked: result ? samePick(r) : !!checks.get(rowKey(r)).on, disabled: !!result, onchange: (e) => { checks.get(e.target.value).on = e.target.checked; ready(); } }),
      h('div', {}, h('b', {}, r.label), h('span', {}, now)));
  });
  const restart = result && [...result.values()].some((o) => o.restart);
  const go = result ? h('button', { class: 'pill', type: 'button', 'data-f': 'copy-again', onclick: () => drawCopy(fromP, toP) }, words.startOver)
    : h('button', { class: 'pill primary', type: 'submit' }, send.length ? fill(words.copyTo, { name: toP.name }) : words.nothing);
  /** There's something to copy only while something is checked. */
  const ready = () => { if (!result) go.disabled = ![...checks.values()].some((c) => c.on); };
  ready();
  const foot = h('div', { class: 'cpf' },
    h('span', {}, copied(result, toP) + countText(words.same, same) + (restart ? ' ' + fill(words.restart, { name: toP.name }) : '')),
    go);
  const follow = send.filter((r) => r.state === 'with' && samePick(r));
  // Carry forward what matched before plus what the person ticked (at the value they saw), not unticked rows that matched later.
  const fromVal = new Map(fromP.settings.sections.flatMap((s) => s.items.map((i) => [idOf({ section: s.id, key: i.key }), i.value])));
  const chosenKept = carry ? [...carry.chosen.entries()]
    .map(([k, v]) => { const i = k.indexOf('\n'); return [idOf({ section: k.slice(0, i), key: k.slice(i + 1) }), v]; })
    .filter(([id, v]) => fromVal.get(id) === v)
    .map(([id]) => id) : [];
  const keep = carry ? new Set([...carry.kept, ...chosenKept]) : kept;
  const asks = asked.length ? h('div', { class: 'cpa' }, h('b', {}, fill(words.questions, { name: toP.name })),
    ...asked.map((r) => { const a = result.get(rowKey(r)).ask; return h('p', {}, r.label + ': ' + a.title + ' ' + a.detail); }),
    h('button', { class: 'pill danger', type: 'button', onclick: () => apply(fromP, toP, [...asked, ...follow], result, keep, carry) }, words.confirm)) : null;
  const form = h('form', { onsubmit: (e) => {
    e.preventDefault();
    // Only ever to the panel the card names: another one in the pickers (a browser that put its own choice back) is drawn first.
    const at = (name) => panels.find((p) => p.origin === copyCard.querySelector('select[name=' + name + ']').value);
    if (at('from')?.origin !== fromP.origin || at('to')?.origin !== toP.origin) return drawCopy(at('from'), at('to'));
    const now = new Set(new FormData(e.target).getAll('c'));
    apply(fromP, toP, send.filter((r) => now.has(r.section + '\n' + r.key)), null, kept);
  } }, ...lines, asks, foot);
  copyCard.replaceChildren(
    copyHead(h('span', {}, words.copyHint)),
    h('div', { class: 'cph' }, h('label', {}, words.from, pick('from', fromP, null)), h('span', { class: 'arrow' }, '→'), h('label', {}, words.to, pick('to', toP, fromP))),
    form,
  );
}

/** Why nothing (more) goes to [p]: it isn't a local, trusted panel with settings now. */
function stopped(p) {
  return fill(words.noMore, { name: p.name }) + ((p.reach && p.reach.state !== 'up' && p.reach.why) || words.unreachable);
}

/** "Copied 4 settings to Bedroom panel. ", once a copy has run. */
function copied(result, toP) {
  if (!result) return '';
  const n = [...result.values()].filter((o) => o.state === 'done' || o.state === 'pending').length;
  return countText(words.summary, n, { name: toP.name }) + ' ';
}

/**
 * Sends [rows] to [toP], one at a time, and what they bring up ([copyOver]; [kept]: what matched). [asked]: the last run's answers, when the
 * person agreed to its questions: each row goes again with its question's one-shot id.
 */
async function apply(fromP, toP, rows, asked, kept, prior) {
  if (applying) return;
  // Signed out (or started again) during the copy: stop sending, and draw nothing from it (CodeRabbit on #488).
  const mine = generation;
  const stale = () => mine !== generation;
  // The panel as the list has it now, not as the card was drawn: what reads it last decides.
  const current = panels.find((p) => p.origin === toP.origin);
  if (!usable(current)) return drawCopy(fromP, current || toP);
  toP = current;
  applying = true;
  copyHeld.drop();
  for (const e of copyCard.querySelectorAll('button, input, select')) e.disabled = true;
  try {
    let access = null;
    let problem = null;
    try {
      access = await token();
    } catch (e) {
      problem = e;
    }
    // Signed out meanwhile: what the sign-out drew stays.
    if (stale()) return;
    if (!access) return problem && (problem.panel || problem.transient) ? panelProblem(problem) : start();
    const chosen = prior?.chosen ?? new Map(rows.map((r) => [r.section + '\n' + r.key, r.value]));
    if (asked) {
      // Re-read the target before confirming so settings changed while the question was open are never put back.
      toP = await readAll(toP, access, stale);
      if (stale()) return;
      if (!usable(toP)) {
        panels = panels.map((p) => (p.origin === toP.origin ? toP : p));
        drawList(stored()?.user || '');
        many.draw();
        return drawCopy(fromP, toP, asked, { chosen, kept });
      }
      const still = plan(fromP.settings, toP.settings).kept;
      kept = new Set([...kept].filter((id) => still.has(id)));
    }
    const answers = asked ? new Map(rows.filter((r) => asked.get(r.section + '\n' + r.key)?.ask).map((r) => [r.section + '\n' + r.key, asked.get(r.section + '\n' + r.key).ask.id])) : null;
    const over = await copyOver(fromP.settings, toP, access, rows, { kept, answers, read: (p) => readAll(p, access, stale), stop: stale });
    const fresh = over.result;
    // Change them too: the first run's other rows (a restart it asked for, what it copied) stay in the result (CodeRabbit on #488).
    const result = asked ? new Map([...asked, ...fresh]) : fresh;
    if (stale()) return;
    const now = over.p === toP ? await readAll(toP, access, stale) : over.p;
    if (stale()) return;
    panels = panels.map((p) => (p.origin === toP.origin ? now : p));
    drawList(stored()?.user || '');
    many.draw();
    const to = panels.find((p) => p.origin === toP.origin);
    // Usable or not, the card says what happened; one that stopped answering as a panel says why.
    drawCopy(fromP, to, result, { chosen, kept });
  } finally {
    applying = false;
  }
}

// ------------------------------------------------------------------ start

/** The panel couldn't give a token: its outage, with Try again, or this Manage page's sign-in ended, with Sign in. */
function panelProblem(e) {
  // It takes the screen over: a slow panel's late answer from the last discovery can't draw the list back (CodeRabbit on #534).
  generation++;
  outdated = !!e.stale;
  copyCard.hidden = true;
  copyHeld.drop();
  return say(listCard, words.heading, e.message, e.manageEnded
    ? h('button', { class: 'pill primary', type: 'button', onclick: () => location.assign('/') }, words.signIn)
    : e.stale
      ? h('button', { class: 'pill primary', type: 'button', onclick: () => location.reload() }, words.reload)
      : h('button', { class: 'pill', type: 'button', onclick: start }, words.retry));
}

async function start() {
  const mine = ++generation;
  outdated = false;
  copyCard.hidden = true;
  copyHeld.drop();
  picked.clear();
  looked.clear();
  if (!ha) return;
  dropOthers();
  // This panel no longer keeps the sign-in: it gets it back if its app restarted, else the tab's token from it goes too.
  if (!haSignIn && stored()?.viaPanel) {
    haSignIn = await keepAfterRestart();
    if (mine !== generation) return;
    if (!haSignIn) { endOwn(stored(), root.dataset.run); keep(KEY, null); }
  }
  try {
    await finishSignIn();
  } catch (e) {
    return say(listCard, words.heading, e.message, h('button', { class: 'pill primary', type: 'button', onclick: signIn }, words.continue));
  }
  // Signed in on its own (Continue) while the panel keeps none: the panel keeps it for the session, and the tab drops its
  // copy, so this one sign-in also serves other tabs and the panels this browser opens (2026-11-19 panel run).
  const own = stored();
  if (!haSignIn && own && !own.viaPanel && own.refresh) {
    let kept = await panelKeep(csrf, own.refresh);
    if (mine !== generation) return;
    // The panel keeps another already: this tab's own goes, but only once HA confirms it; else the tab keeps it and the
    // next load tries again (CodeRabbit on #534).
    if (kept === 'already' && !(await revokeAt(ha, own.refresh))) kept = false;
    if (mine !== generation) return;
    if (kept) {
      keep(KEY, null);
      haSignIn = true;
    }
  }
  if (mine !== generation) return;
  // Signed in to this Manage page with Home Assistant: the panel's kept sign-in serves, no second one (#466 panel run).
  // A panel-backed token renews through the panel already: its outage shows as it is, with no second request to the
  // panel (CodeRabbit on #534). A tab's own that HA won't renew falls back to the panel's, then to Continue.
  const viaPanel = !!stored()?.viaPanel;
  let access = null;
  let problem = null;
  try {
    access = await token();
  } catch (e) {
    // The panel's answer, or Home Assistant not answering the tab's own renewal: say so, keep what the tab has.
    if (e.panel || e.transient) problem = e;
  }
  if (mine !== generation) return;
  if (!access && !problem && haSignIn && !viaPanel) {
    try {
      access = await fromPanel();
    } catch (e) {
      problem = e;
    }
  }
  if (mine !== generation) return;
  if (problem) return panelProblem(problem);
  if (!access) {
    return say(listCard, words.heading, words.prompt,
      h('button', { class: 'pill primary', type: 'button', onclick: signIn }, words.continue));
  }
  say(listCard, words.heading, words.finding);
  let me, devices, areas, entries;
  try {
    [me, devices, areas, entries] = await ask(access, ['auth/current_user', 'config/device_registry/list', 'config/area_registry/list', 'config_entries/get']);
  } catch (e) {
    if (e.signIn) keep(KEY, null);
    return say(listCard, words.heading, e.message, h('button', { class: 'pill primary', type: 'button', onclick: e.signIn ? signIn : start }, e.signIn ? words.continue : words.retry));
  }
  if (mine !== generation) return;
  if (!me.is_admin) {
    return say(listCard, words.heading, fill(words.notAdmin, { name: me.name }),
      h('button', { class: 'pill', type: 'button', onclick: signOut }, words.signOut));
  }
  keep(KEY, JSON.stringify({ ...stored(), user: me.name }));
  panels = panelsFrom(devices, areas, location.host, entries).map((p) => ({ ...p, reach: { state: 'asking', why: words.requesting } }));
  drawList(me.name);
  try {
    access = await token();
  } catch (e) {
    // Signed out meanwhile: the sign-out's screen stays (CodeRabbit on #534).
    if (mine !== generation) return;
    if (e.panel || e.transient) return panelProblem(e);
    return say(listCard, words.heading, e.message, h('button', { class: 'pill primary', type: 'button', onclick: signIn }, words.continue));
  }
  if (mine !== generation) return;
  // The panel's kept sign-in may have ended meanwhile: ask for one, rather than reading the panels with none (CodeRabbit on #534).
  if (!access) {
    return say(listCard, words.heading, words.prompt,
      h('button', { class: 'pill primary', type: 'button', onclick: signIn }, words.continue));
  }
  // Each row as soon as its panel answers: a slow one doesn't hold the others back.
  await Promise.all(panels.map(async (p, i) => {
    const stale = () => mine !== generation;
    const got = await readPanel(p, access, undefined, undefined, undefined, undefined, stale);
    if (stale() || await letGoOfGone(got, access) || stale()) return;
    panels[i] = got;
    drawList(me.name);
    const health = await healthOf(got, access, stale);
    if (stale()) return;
    panels[i] = { ...panels[i], ...health };
    drawList(me.name);
  }));
  if (mine !== generation) return;
  drawList(me.name);
  many.draw();
  drawCopy();
}

start();
