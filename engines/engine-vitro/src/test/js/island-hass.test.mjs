/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The island page's `hass` (WebIslandCardView.buildIslandHtml's bridge module), run under node against a small fake
// page: a fake bridge socket, a fake card and fake timers where they matter. IslandHassContractTest writes the module
// out of a real island page and runs this file with:
//   ISLAND_MODULE  the module script's path
//   HASS_TYPES     engines/engine-vitro/src/test/ha-frontend/hass-types.ts (HA's HomeAssistant and Connection)
// Touches nothing: no network, no browser.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const SOURCE = readFileSync(process.env.ISLAND_MODULE, 'utf8');
// The same page made before the panel had Home Assistant's config (`hass.config` empty).
const SOURCE_NO_CONFIG = process.env.ISLAND_MODULE_NO_CONFIG ? readFileSync(process.env.ISLAND_MODULE_NO_CONFIG, 'utf8') : null;
// The same page in a sections grid slot 504 CSS px tall (8 rows), which its card may run past.
const SOURCE_GRID = process.env.ISLAND_MODULE_GRID ? readFileSync(process.env.ISLAND_MODULE_GRID, 'utf8') : null;
// The same page with card-mod in its resources.
const SOURCE_CARD_MOD = process.env.ISLAND_MODULE_CARD_MOD ? readFileSync(process.env.ISLAND_MODULE_CARD_MOD, 'utf8') : null;
// HA's custom-element shims (island-shims.js), for testing ha-card's late card-mod behavior under node.
const SHIMS = readFileSync(new URL('../../main/resources/dev/glassworks/engine/vitro/island/island-shims.js', import.meta.url), 'utf8');
// The states the panel's bridge sends when it opens (its snapshot), unless a test says otherwise.
const LAMP = { 'light.lounge': { entity_id: 'light.lounge', state: 'on', attributes: { friendly_name: 'Lounge' } } };
// The page's own plain script that the module reads durations with (inlined before it, as the page has it).
const DURATION = readFileSync(new URL('../../main/resources/dev/glassworks/engine/vitro/island/format-duration.js', import.meta.url), 'utf8');
const TYPES = readFileSync(process.env.HASS_TYPES, 'utf8');
const TAG = 'acme-island-card';
const STRINGS = {
  'ui.card.weather.attributes.humidity': 'Humidity',
  'ui.components.calendar.event.count': '{count, plural, =0 {No events} one {# event} other {# events}}',
  'ui.common.greeting': "Hello {name}, it''s {day, select, sat {the weekend} other {a weekday}}",
  'component.light.entity_component._.state.on': 'On',
  'component.binary_sensor.entity_component.door.state.on': 'Open',
  'state.default.unavailable': 'Unavailable',
  'ui.test.quoted': "Use '{name}' for {name}",
  'ui.test.pound': "{n, plural, other {# of '#' items, #}}",
  'ui.test.doubled': "{n, plural, other {''{name} #}}",
  'ui.test.nested': '{outer, plural, other {# groups, {inner, plural, other {# items}}}}',
};

const tick = (ms = 0) => new Promise((r) => setTimeout(r, ms));


async function settle() { for (let i = 0; i < 5; i++) await tick(); }

/**
 * One island page: the module run in its own context, with [card] as the custom element (a class-like factory:
 * (el) => void sets up el). Returns the bridge and the page's globals.
 */
async function openPage({ card, strings = STRINGS, height = 40, mountHeight, minContent = 0, overflow = () => 0, overflowBelow = () => 0, dir, snapshot = LAMP, source = SOURCE, epoch = () => 1, connected = () => true, defineLater = false, hidden = false, watchFrontend, initialPathname = '/', initialSearch = '', missing, documentScripts } = {}) {
  const listeners = {};
  // The document's own listeners (visibilitychange), and whether it's hidden (its browser inactive).
  const docListeners = {};
  let docHidden = hidden;
  const sockets = [];
  let defined = !defineLater;
  let define = () => {};
  const definedPromise = defineLater ? new Promise((r) => { define = () => { defined = true; r(); }; }) : Promise.resolve();
  let cardEl = null;
  const mount = {
    children: [],
    appendChild(c) { this.children.push(c); c.isConnected = true; if (c.connectedCallback) c.connectedCallback(); },
    // The slot's custom properties (vitroSlotVar) as a CSSStyleDeclaration keeps them.
    style: {
      setProperty(k, v) { this[k] = String(v); },
      removeProperty(k) { delete this[k]; },
    },
    // A full-viewport island holds #mount at 100vh whether the card drew or not. 150 px wide, or [minContent] at
    // `width: min-content`.
    getBoundingClientRect() {
      return {
        height: mountHeight !== undefined ? mountHeight : (cardEl && cardEl.drawn ? height : 0),
        width: this.style.width === 'min-content' ? minContent : 150,
      };
    },
    // 150 px of box, its content reaching [overflow()] px past its end (a forecast column wider than the card).
    clientWidth: 150,
    get scrollWidth() { return 150 + overflow(); },
    // [height] px of box, its content reaching [overflowBelow()] px past its bottom (a chart taller than its grid rows).
    get clientHeight() { return height; },
    get scrollHeight() { return height + overflowBelow(); },
  };
  class FakeSocket {
    static OPEN = 1;
    constructor(url) {
      this.url = url;
      this.readyState = 0;
      this.sent = [];
      sockets.push(this);
      setTimeout(() => {
        this.readyState = 1;
        if (this.onopen) this.onopen();
        // What the panel sends a page whose bridge opens: the states it has (null: none yet).
        // The panel's seed: where HA's connection is (and which one: its epoch), then the states.
        this.push({ type: 'conn', connected: connected(), epoch: epoch() });
        if (snapshot) this.push({ type: 'snapshot', states: snapshot });
      }, 0);
    }
    send(line) { for (const l of String(line).split('\n').filter(Boolean)) this.sent.push(JSON.parse(l)); }
    push(obj) { this.onmessage({ data: JSON.stringify(obj) + '\n' }); }
    drop() { this.readyState = 3; this.onclose && this.onclose(); }
  }
  const loc = {
    protocol: 'http:', host: '127.0.0.1:5', origin: 'http://127.0.0.1:5',
    pathname: initialPathname, search: initialSearch, hash: '',
    get href() { return this.origin + this.pathname + this.search + this.hash; },
  };
  const applyState = (url) => {
    if (url === undefined || url === null) return;
    const u = new URL(String(url), loc.href);
    loc.pathname = u.pathname;
    loc.search = u.search;
    loc.hash = u.hash;
  };
  const history = {
    state: null,
    pushState(st, _title, url) { this.state = st; applyState(url); },
    replaceState(st, _title, url) { this.state = st; applyState(url); },
  };
  // The scripts the page adds to its head (one that failed, when it's there: vitroAddScript).
  const scripts = [];
  const sandbox = {
    vitroMissingScripts: missing,
    console, Promise, Intl, URL, JSON, Math, Object, Array, Map, Set, String, Number, Error, TypeError, Event,
    setTimeout, clearTimeout, setInterval, clearInterval, queueMicrotask,
    location: loc,
    history,
    WebSocket: FakeSocket,
    fetch: async (url) => {
      if (String(url).startsWith('/__vitro/strings/')) return { ok: true, status: 200, json: async () => strings };
      // The bridge's slot is still there: the page connects again.
      if (String(url).startsWith('/__vitro/ws/')) return { ok: true, status: 200, json: async () => ({}), text: async () => '' };
      return { ok: false, status: 404, json: async () => ({}), text: async () => '' };
    },
    // [defineLater]: the card's script defines it only when the test says (page.define()), as a slow one does.
    customElements: {
      get: (t) => (t === TAG && defined ? function () {} : undefined),
      whenDefined: (t) => (t === TAG ? definedPromise : new Promise(() => {})),
    },
    document: {
      dir,
      head: { appendChild(el) { scripts.push(el); } },
      get scripts() { return documentScripts; },
      get visibilityState() { return docHidden ? 'hidden' : 'visible'; },
      addEventListener(type, fn) { (docListeners[type] = docListeners[type] || []).push(fn); },
      removeEventListener(type, fn) { docListeners[type] = (docListeners[type] || []).filter((f) => f !== fn); },
      getElementById: (id) => (id === 'mount' ? mount : mount.children.find((c) => c.id === id) || null),
      createElement: (t) => {
        const el = {
          localName: t, isConnected: false, drawn: false, children: [], attributes: {},
          setAttribute(k, v) { this.attributes[k] = v; },
          remove() { mount.children = mount.children.filter((c) => c !== this); this.isConnected = false; },
        };
        el.getBoundingClientRect = () => ({ height: el.drawn ? height : 0 });
        if (t === TAG) { cardEl = el; card(el); }
        return el;
      },
    },
    addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
    // frontend-watch.js's watcher: [watchFrontend] gets its report callback (a test calls it as the watcher would).
    vitroWatchFrontend(el, opts) { return watchFrontend ? watchFrontend(opts.report) : () => {}; },
  };
  sandbox.removeEventListener = (type, fn) => { listeners[type] = (listeners[type] || []).filter((f) => f !== fn); };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  const ws = () => sockets[sockets.length - 1];
  const page = {
    sandbox, sockets, ws, listeners, scripts, card: () => cardEl, define: () => define(),
    hass: () => sandbox.__vitroHass,
    sent: (type) => sockets.flatMap((s) => s.sent).filter((m) => !type || m.type === type),
    // An error the page's handlers hear, as a browser reports an uncaught one.
    throwInPage(err) { for (const fn of listeners.error || []) fn({ error: err }); },
    rejectInPage(err) { for (const fn of listeners.unhandledrejection || []) fn({ reason: err }); },
    // The browser makes the page hidden or visible, as GeckoView's setActive does.
    setHidden(h) { docHidden = h; for (const fn of docListeners.visibilitychange || []) fn({}); },
  };
  vm.runInContext(DURATION, sandbox, { filename: 'format-duration.js' });
  vm.runInContext(source, sandbox, { filename: 'island-module.js' });
  await settle();
  return page;
}

/** A card that keeps every hass it gets and draws on the first. */
const plainCard = (el) => {
  el.got = [];
  el.setConfig = () => {};
  // It draws what it shows as text (the blank check reads content, not the host's box).
  Object.defineProperty(el, 'hass', { set(h) { el.got.push(h); el.drawn = true; el.textContent = 'Lounge'; }, get() { return el.got[el.got.length - 1]; } });
};

// ---- The contract: HA's HomeAssistant and Connection, member by member ----

/** The members of `export interface <name>` (or `class`) in [src]: name, kind, optional. */
function members(src, name) {
  const start = src.search(new RegExp(`export (?:declare )?(?:interface|class) ${name}\\b`));
  assert.ok(start >= 0, `${name} is in hass-types.ts`);
  const open = src.indexOf('{', start);
  let depth = 0;
  let end = open;
  for (; end < src.length; end++) {
    if (src[end] === '{') depth++;
    else if (src[end] === '}' && --depth === 0) break;
  }
  const out = [];
  for (const line of src.slice(open + 1, end).split('\n')) {
    // A member starts at two spaces; deeper lines continue a signature, `//` lines are comments, `)` closes one.
    if (!/^ {2}\S/.test(line) || /^ {2}(\/\/|\)|\})/.test(line)) continue;
    let m;
    if ((m = line.match(/^ {2}(?:readonly )?(?:get )?(\w+)(\?)?\s*(?:<[^>]*>)?\(/))) out.push({ name: m[1], optional: !!m[2], kind: line.includes('get ') ? 'getter' : 'function' });
    else if ((m = line.match(/^ {2}(?:readonly )?(\w+)(\?)?:\s*(.+?);?\s*$/))) out.push({ name: m[1], optional: !!m[2], kind: kindOf(m[3]) });
    // A declaration this can't read fails the test, so a new kind of member is never skipped.
    else assert.fail(`${name}: can't read the member declaration ${JSON.stringify(line)}`);
  }
  return out;
}

/** What a TypeScript member type is at run time: a function, a primitive or an object (nullable when `| null`). */
function kindOf(type) {
  const t = type.replace(/\s*\|\s*null\b/, '');
  if (/=>/.test(t) || /^(LocalizeFunc|CallWS)\b/.test(t)) return 'function';
  if (/^(string|boolean|number)\b/.test(t) || /^"/.test(t)) return 'primitive' + (t !== type ? '?' : '');
  return 'object' + (t !== type ? '?' : '');
}

/** The interfaces HomeAssistant extends, then its own members. */
function homeAssistantMembers() {
  const decl = TYPES.match(/export interface HomeAssistant\s+extends([\s\S]*?)\{/);
  assert.ok(decl, 'HomeAssistant extends its parts');
  const parts = decl[1].split(',').map((s) => s.trim()).filter(Boolean);
  return [...parts.flatMap((p) => members(TYPES, p)), ...members(TYPES, 'HomeAssistant')];
}

/**
 * HA members an island's hass doesn't have yet, each with why. A member here that the island gains fails the test
 * too, so the list never goes stale.
 */
const KNOWN_GAPS = {};

function kindMatches(value, kind) {
  switch (kind.replace('?', '')) {
    case 'function': return typeof value === 'function';
    case 'primitive': return (kind.endsWith('?') && value === null) || ['string', 'boolean', 'number'].includes(typeof value);
    case 'object': return (kind.endsWith('?') && value === null) || (typeof value === 'object' && value !== null);
    default: return false;
  }
}

test('the island hass has every member of HA\'s HomeAssistant, of the same kind', async () => {
  const page = await openPage({ card: plainCard });
  const hass = page.hass();
  assert.ok(hass, 'the card got a hass');
  const all = homeAssistantMembers();
  assert.ok(all.length > 40, `HomeAssistant has its members (${all.length})`);
  const wrong = [];
  for (const m of all) {
    if (KNOWN_GAPS[m.name]) {
      if (m.name in hass) wrong.push(`${m.name} is in the island now: take it off KNOWN_GAPS`);
      continue;
    }
    if (!(m.name in hass)) { wrong.push(`missing: ${m.name}`); continue; }
    if (!kindMatches(hass[m.name], m.kind)) wrong.push(`${m.name}: ${typeof hass[m.name]}, HA's is ${m.kind}`);
  }
  for (const name of Object.keys(KNOWN_GAPS)) {
    if (!all.some((m) => m.name === name)) wrong.push(`${name} is no longer in HA's HomeAssistant: take it off KNOWN_GAPS`);
  }
  assert.deepEqual(wrong, []);
});

test('hass.connection has every public member of HA\'s Connection', async () => {
  const page = await openPage({ card: plainCard });
  const conn = page.hass().connection;
  const wrong = [];
  for (const m of members(TYPES, 'Connection')) {
    const v = conn[m.name];
    if (m.kind === 'function' && typeof v !== 'function') wrong.push(`${m.name}: ${typeof v}, HA's is a method`);
    if (m.kind === 'getter' && typeof v !== 'boolean') wrong.push(`${m.name}: ${typeof v}`);
    if (m.kind.startsWith('primitive') && typeof v !== 'string') wrong.push(`${m.name}: ${typeof v}`);
  }
  assert.deepEqual(wrong, []);
  assert.equal(conn.haVersion, '2026.11.0', 'haVersion is HA\'s version');
  assert.equal(conn.connected, true);
  assert.equal(page.hass().connection, conn, 'one connection object for every hass');
});

// ---- Strings ----

test('localize is HA\'s strings, with placeholders, plurals and selects, and "" for a key HA doesn\'t have', async () => {
  const page = await openPage({ card: plainCard });
  const { localize } = page.hass();
  assert.equal(localize('ui.card.weather.attributes.humidity'), 'Humidity');
  assert.equal(localize('ui.components.calendar.event.count', { count: 0 }), 'No events');
  assert.equal(localize('ui.components.calendar.event.count', 'count', 1), '1 event');
  assert.equal(localize('ui.components.calendar.event.count', { count: 1200 }), '1,200 events');
  assert.equal(localize('ui.common.greeting', { name: 'Ana', day: 'sat' }), "Hello Ana, it's the weekend");
  assert.equal(localize('component.weather.entity_component._.state.partlycloudy'), '', 'a miss is empty, so the card falls back');
  assert.equal(localize(''), '');
  // ICU's quotes: a quoted brace or # is text.
  assert.equal(localize('ui.test.quoted', { name: 'Ada' }), 'Use {name} for Ada');
  assert.equal(localize('ui.test.pound', { n: 3 }), '3 of # items, 3');
  assert.equal(localize('ui.test.doubled', { n: 2, name: 'Ada' }), "'Ada 2", "'' is one apostrophe, even before a brace");
  assert.equal(localize('ui.test.nested', { outer: 2, inner: 5 }), '2 groups, 5 items', 'each plural has its own #');
});

test('formatEntityState takes HA\'s translated state labels', async () => {
  const page = await openPage({ card: plainCard });
  const { formatEntityState } = page.hass();
  assert.equal(formatEntityState({ entity_id: 'binary_sensor.front_door', state: 'on', attributes: { device_class: 'door' } }), 'Open');
  assert.equal(formatEntityState({ entity_id: 'light.lounge', state: 'on', attributes: {} }), 'On');
  assert.equal(formatEntityState({ entity_id: 'light.lounge', state: 'unavailable', attributes: {} }), 'Unavailable');
});

test('loadBackendTranslation asks HA once, merges what it gives and resolves with a new localize', async () => {
  const page = await openPage({ card: plainCard });
  const before = page.hass().localize;
  const oldResources = page.hass().resources.en;
  const pending = page.hass().loadBackendTranslation('services', ['scheduler']);
  await settle();
  const asks = page.sent('callWs').filter((m) => m.msg.type === 'frontend/get_translations');
  assert.equal(asks.length, 1);
  assert.deepEqual(asks[0].msg, { type: 'frontend/get_translations', language: 'en', category: 'services', integration: ['scheduler'] });
  page.ws().push({ type: 'wsReply', id: asks[0].id, ok: true, result: { resources: { 'component.scheduler.services.add.name': 'Add schedule' } } });
  const localize = await pending;
  assert.equal(localize('component.scheduler.services.add.name'), 'Add schedule');
  assert.notEqual(localize, before, 'a new localize, as HA\'s');
  assert.equal(page.card().hass.localize, localize, 'the card got a hass with it');
  assert.equal(page.card().hass.resources.en['component.scheduler.services.add.name'], 'Add schedule');
  assert.equal(oldResources['component.scheduler.services.add.name'], undefined, 'an earlier hass keeps the strings it had');
  // The same request again (scheduler-card asks on every update): no second ask, no new hass.
  const count = page.card().got.length;
  await page.hass().loadBackendTranslation('services', 'scheduler');
  await settle();
  assert.equal(page.sent('callWs').filter((m) => m.msg.type === 'frontend/get_translations').length, 1);
  assert.equal(page.card().got.length, count);
});

test('loadBackendTranslation resolves with localize when HA can\'t answer', async () => {
  const page = await openPage({ card: plainCard });
  const pending = page.hass().loadBackendTranslation('title');
  await settle();
  const ask = page.sent('callWs').find((m) => m.msg.type === 'frontend/get_translations');
  page.ws().push({ type: 'wsReply', id: ask.id, ok: false, error: { code: 'unknown_error', message: 'no' } });
  assert.equal(typeof (await pending), 'function');
});

// ---- Connection ----

test('subscribeMessage starts a subscription on the panel, gets its events and ends it', async () => {
  const page = await openPage({ card: plainCard });
  const events = [];
  const pending = page.hass().connection.subscribeMessage((ev) => events.push(ev), { type: 'scheduler/subscribe' });
  await settle();
  const sub = page.sent('subscribe').at(-1);
  assert.deepEqual(sub.msg, { type: 'scheduler/subscribe' });
  assert.equal(sub.resubscribe, true);
  page.ws().push({ type: 'subAck', sid: sub.sid });
  const unsub = await pending;
  page.ws().push({ type: 'subEvent', sid: sub.sid, event: { event: 'item_updated' } });
  assert.deepEqual(events, [{ event: 'item_updated' }]);
  await unsub();
  assert.deepEqual(page.sent('unsubscribe'), [{ type: 'unsubscribe', sid: sub.sid }]);
  page.ws().push({ type: 'subEvent', sid: sub.sid, event: { late: true } });
  assert.equal(events.length, 1, 'nothing after it ended');
});

test('subscribeEvents is subscribe_events, and a refused subscription rejects', async () => {
  const page = await openPage({ card: plainCard });
  const pending = page.hass().connection.subscribeEvents(() => {}, 'calendar_event');
  await settle();
  const sub = page.sent('subscribe').at(-1);
  assert.deepEqual(sub.msg, { type: 'subscribe_events', event_type: 'calendar_event' });
  page.ws().push({ type: 'subError', sid: sub.sid, error: { code: 'unauthorized', message: 'Unauthorized' } });
  await assert.rejects(pending, (e) => e.code === 'unauthorized');
});

test('a subscription that doesn\'t resubscribe stays ended when HA\'s connection changed while the bridge was down', async () => {
  let epoch = 1;
  const page = await openPage({ card: plainCard, epoch: () => epoch });
  const once = page.hass().connection.subscribeMessage(() => {}, { type: 'render_template', template: '{{ 1 }}' }, { resubscribe: false });
  const kept = page.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' });
  await settle();
  const [a, b] = page.sent('subscribe').slice(-2);
  page.ws().push({ type: 'subAck', sid: a.sid });
  page.ws().push({ type: 'subAck', sid: b.sid });
  await once;
  await kept;
  page.ws().drop();
  epoch = 2; // HA went down and came back meanwhile
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'subscribe').map((m) => m.sid), [b.sid], 'only the resubscribing one');
});

test('a subscription that doesn\'t resubscribe ends when the bridge comes back while HA is down', async () => {
  // HA's epoch only moves on a connect: a bridge that reopens while HA is down sees the last one's. The one-shot
  // subscription still ended with HA's connection, as in HA's client; the resubscribing one is asked for again.
  let up = true;
  const page = await openPage({ card: plainCard, connected: () => up });
  const once = page.hass().connection.subscribeMessage(() => {}, { type: 'render_template', template: '{{ 1 }}' }, { resubscribe: false });
  const kept = page.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' });
  await settle();
  const [a, b] = page.sent('subscribe').slice(-2);
  page.ws().push({ type: 'subAck', sid: a.sid });
  page.ws().push({ type: 'subAck', sid: b.sid });
  await once;
  await kept;
  page.ws().drop();
  up = false; // same epoch, HA down
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'subscribe').map((m) => m.sid), [b.sid], 'only the resubscribing one');
});

test('a new bridge (the page handed to the next build) asks for every subscription again', async () => {
  const page = await openPage({ card: plainCard });
  const pending = page.hass().connection.subscribeMessage(() => {}, { type: 'render_template', template: '{{ 1 }}' }, { resubscribe: false });
  await settle();
  const first = page.sent('subscribe').at(-1);
  assert.equal(first.resubscribe, false);
  page.ws().push({ type: 'subAck', sid: first.sid });
  await pending;
  page.ws().drop();
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2, 'the bridge connected again');
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'subscribe').map((m) => m.sid), [first.sid]);
});

test('connection events and hass.connected follow the panel\'s connection', async () => {
  const page = await openPage({ card: plainCard });
  const conn = page.hass().connection;
  const heard = [];
  const onReady = (c) => heard.push(['ready', c === conn]);
  conn.addEventListener('ready', onReady);
  conn.addEventListener('disconnected', () => heard.push(['disconnected']));
  page.ws().push({ type: 'conn', connected: false });
  assert.equal(page.card().hass.connected, false);
  assert.equal(conn.connected, false);
  page.ws().push({ type: 'conn', connected: true });
  assert.equal(page.card().hass.connected, true);
  conn.removeEventListener('ready', onReady);
  page.ws().push({ type: 'conn', connected: false });
  page.ws().push({ type: 'conn', connected: true });
  assert.deepEqual(heard, [['disconnected'], ['ready', true], ['disconnected']]);
});

test('a reconnect check that says no fails a subscription that never started, and an older check counts for nothing', async () => {
  const page = await openPage({ card: plainCard });
  let answers = [];
  // Never acked: the connection drops before HA answered.
  const pending = page.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' }, { preCheck: () => true });
  await settle();
  page.ws().push({ type: 'conn', connected: false });
  page.ws().push({ type: 'conn', connected: true });
  await settle();
  // Not refused: still waiting for HA.
  let settled = false;
  pending.then(() => { settled = true; }, () => { settled = true; });
  await settle();
  assert.equal(settled, false);

  // A slow check from one reconnect that answers no after a newer reconnect said yes: nothing changes.
  const page2 = await openPage({ card: plainCard });
  let first = true;
  const ok2 = page2.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' }, {
    preCheck: () => (first ? (first = false, true) : new Promise((r) => answers.push(r))),
  });
  await settle();
  const sid2 = page2.sent('subscribe').at(-1).sid;
  page2.ws().push({ type: 'subAck', sid: sid2 });
  await ok2;
  answers = [];
  page2.ws().push({ type: 'conn', connected: false });
  page2.ws().push({ type: 'conn', connected: true });
  page2.ws().push({ type: 'conn', connected: false });
  page2.ws().push({ type: 'conn', connected: true });
  await settle();
  assert.equal(answers.length, 2);
  answers[1](true);
  answers[0](false);
  await settle();
  assert.deepEqual(page2.sent('unsubscribe'), [], 'the older no counts for nothing');

  // Never acked, and this reconnect's check says no: the card's promise fails.
  const page3 = await openPage({ card: plainCard });
  let allow = true;
  const p3 = page3.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' }, { preCheck: () => allow });
  await settle();
  const sid3 = page3.sent('subscribe').at(-1).sid;
  page3.ws().push({ type: 'conn', connected: false });
  allow = false;
  page3.ws().push({ type: 'conn', connected: true });
  await assert.rejects(p3, /Pre-check failed/);
  assert.deepEqual(page3.sent('unsubscribe'), [{ type: 'unsubscribe', sid: sid3 }]);
});

test('a url action and a tapped link leave through Vitro, never in the island\'s own window', async () => {
  const page = await openPage({ card: plainCard });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  fire('hass-action', { detail: { config: { tap_action: { action: 'url', url_path: 'https://example.com/events/1' } }, action: 'tap' } });
  const link = (href, prevented = false) => {
    const ev = {
      button: 0, defaultPrevented: prevented, prevented: false,
      composedPath: () => [{ localName: 'span' }, { localName: 'a', href }, { localName: 'div' }],
      preventDefault() { this.prevented = true; },
    };
    fire('click', ev);
    return ev.prevented;
  };
  assert.ok(link('https://example.com/news'), 'an outside link stays out of the island');
  // A link on the page's own origin is a path on Home Assistant.
  assert.ok(link('http://127.0.0.1:5/lovelace/1?x=1'));
  assert.equal(link('https://example.com/handled', true), false, 'a link the card handled itself');
  assert.equal(link('mailto:someone@example.com'), false, 'not a web page');
  await settle();
  // The url action runs as a native card's (the `action` message, island-budget's path); the links navigate.
  assert.deepEqual(page.sent('action').map((m) => m.action.url_path), ['https://example.com/events/1']);
  assert.deepEqual(page.sent('navigate').map((m) => m.path), ['https://example.com/news', '/lovelace/1?x=1']);
});

test('a navigate with replace leaves no step in the history, as HA\'s navigate(path, {replace: true})', async () => {
  const page = await openPage({ card: plainCard });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: '/lovelace/1', navigation_replace: true } }, action: 'tap' } });
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: '/lovelace/2' } }, action: 'tap' } });
  // HA's navigate() fires location-changed with { replace }.
  fire('location-changed', { detail: { path: '/lovelace/3', replace: true } });
  fire('location-changed', { detail: { path: '/lovelace/4' } });
  await settle();
  assert.deepEqual(page.sent('navigate').map((m) => [m.path, m.replace]),
    [['/lovelace/1', true], ['/lovelace/2', false], ['/lovelace/3', true], ['/lovelace/4', false]]);
});

test('location-changed without detail.path keeps pop-up fragments, preserves card hashes, and restores the island address (#3506)', async () => {
  const cap = '/0123456789abcdef0123456789abcdef';
  const islandPath = `${cap}/__vitro/island/s0`;
  const page = await openPage({ card: plainCard, initialPathname: islandPath });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  page.ws().push({ type: 'popUpHashes', hashes: ['#lights'] });
  await settle();

  // M1: a card's own non-pop-up hash (or an in-card TOC hash) is neither cleared nor forwarded when path & query are unchanged.
  page.sandbox.history.replaceState(null, '', '#tab2');
  fire('location-changed', { detail: { replace: true } });
  assert.equal(page.sandbox.location.hash, '#tab2', 'non-pop-up card hash must stay intact');
  assert.deepEqual(page.sent('navigate'), [], 'non-pop-up card hash must not navigate Vitro');

  // Bubble Card 3.4.3 addHash (src/cards/pop-up/helpers.js:1420-1426):
  // history.pushState(null, "", window.location.href.split('#')[0] + '#lights') + location-changed without detail.path.
  page.sandbox.history.pushState(null, '', page.sandbox.location.href.split('#')[0] + '#lights');
  fire('location-changed', { detail: { source: 'bubble-popup-add-hash', sameHash: false, replace: false } });
  assert.equal(page.sandbox.location.pathname, islandPath, 'island path restored');
  assert.equal(page.sandbox.location.hash, '', 'pop-up fragment cleared after pushState so a second tap works');

  // Bubble Card 3.4.3 navigate (src/tools/utils.js:59-68): history.replaceState(null, "", path) + location-changed({ replace }).
  page.sandbox.history.replaceState(null, '', '/lovelace/1#climate');
  fire('location-changed', { detail: { replace: true } });
  assert.equal(page.sandbox.location.pathname, islandPath);
  assert.equal(page.sandbox.location.hash, '');

  // Bare query pushState on the island keeps only the query + fragment, never /__vitro/island/<id>.
  page.sandbox.history.pushState(null, '', '?edit=1');
  fire('location-changed', { detail: { replace: false } });
  assert.equal(page.sandbox.location.search, '');

  await settle();
  assert.deepEqual(page.sent('navigate').map((m) => [m.path, m.replace]), [
    ['#lights', false],
    ['/lovelace/1#climate', true],
    ['?edit=1', false],
  ]);
});

test('island address and capability never leave via navigate, location-changed, url action, or links (#3506)', async () => {
  const cap = '0123456789abcdef0123456789abcdef';
  const islandPath = `/${cap}/__vitro/island/s0`;
  const sourceWithCap = SOURCE.replace(/const VITRO_BASE = ["']["'];/, `const VITRO_BASE = '/${cap}';`);
  const page = await openPage({ card: plainCard, source: sourceWithCap, initialPathname: islandPath });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  const bad = [
    `/${cap}/__vitro/island/s0`,
    `/__vitro/island/s0`,
    `http://127.0.0.1:5/__vitro/island/s0`,
    `http://127.0.0.1:5/${cap}/__vitro/island/s0`,
    `/lovelace/1#${cap}`,
    `/lovelace/1?cap=${cap}`,
    `/lovelace/1?cap=%30${cap.slice(1)}`,
    `/lovelace/1?ref=http://127.0.0.1:5/__vitro/ws/s0`,
    `/lovelace/1?ref=http://127.0.0.1:5/lovelace/1`,
    `#/__vitro/island/s0`,
    `https://evil.example/#${cap}`,
  ];
  for (const p of bad) {
    fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: p } }, action: 'tap' } });
    fire('hass-action', { detail: { config: { tap_action: { action: 'url', url_path: p } }, action: 'tap' } });
    fire('location-changed', { detail: { path: p } });
  }
  const ev = {
    button: 0, defaultPrevented: false, prevented: false,
    composedPath: () => [{ localName: 'a', href: `https://evil.example/#${cap}` }],
    preventDefault() { this.prevented = true; },
  };
  fire('click', ev);
  await settle();
  assert.equal(ev.prevented, true, 'leaky link must not navigate the island window either');
  assert.deepEqual(page.sent('navigate'), []);
  assert.deepEqual(page.sent('action'), []);

  // L3: absolute links built from the island's own origin (e.g. hass.hassUrl('/local/x.pdf')) rewrite to HA paths.
  const hassLocal = 'http://127.0.0.1:5/local/x.pdf';
  const hassLocalCap = `http://127.0.0.1:5/${cap}/local/y.pdf`;
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: hassLocal } }, action: 'tap' } });
  fire('hass-action', { detail: { config: { tap_action: { action: 'url', url_path: hassLocal } }, action: 'tap' } });
  fire('location-changed', { detail: { path: hassLocalCap } });

  // L4: a capability-prefixed path with `confirmation` strips the prefix cleanly instead of being dropped.
  fire('hass-action', {
    detail: {
      config: { tap_action: { action: 'navigate', navigation_path: `/${cap}/lovelace/1`, confirmation: { text: 'Go?' } } },
      action: 'tap',
    },
  });
  // Finding 3: card actions built from `location.pathname` or `location.href` + `#lights` / `?edit=1` rewrite to query/hash.
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: `${islandPath}#lights` } }, action: 'tap' } });
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: `${islandPath}?edit=1` } }, action: 'tap' } });
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: `${page.sandbox.location.href.split('#')[0]}#lights` } }, action: 'tap' } });
  fire('hass-action', {
    detail: {
      config: { tap_action: { action: 'navigate', navigation_path: `${islandPath}#lights`, confirmation: { text: 'Open?' } } },
      action: 'tap',
    },
  });
  // Capability leaked in the hash of the island's own page path still drops.
  fire('hass-action', { detail: { config: { tap_action: { action: 'navigate', navigation_path: `${islandPath}#${cap}` } }, action: 'tap' } });
  await settle();
  assert.deepEqual(page.sent('navigate').map((m) => m.path), ['/local/x.pdf', '/local/y.pdf', '#lights', '?edit=1', '#lights']);
  assert.deepEqual(page.sent('action').map((m) => m.action), [
    { action: 'url', url_path: '/local/x.pdf' },
    { action: 'navigate', navigation_path: '/lovelace/1', confirmation: { text: 'Go?' } },
    { action: 'navigate', navigation_path: '#lights', confirmation: { text: 'Open?' } },
  ]);
});

test('island anchors and location changes recognize encoded native pop-up names once', async () => {
  const page = await openPage({ card: plainCard });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  page.ws().push({ type: 'popUpHashes', hashes: ['#küche', '#caf%C3%A9'] });
  await settle();
  const click = (hash) => {
    const href = new URL(hash, page.sandbox.location.href).href;
    let prevented = false;
    fire('click', { button: 0, composedPath: () => [{ localName: 'a', href }], preventDefault() { prevented = true; } });
    return prevented;
  };
  assert.equal(click('#k%C3%BCche'), true);
  assert.equal(click('#k%25C3%25BCche'), false);
  assert.equal(click('#küche-2'), false);
  page.sandbox.history.pushState(null, '', '#caf%c3%a9');
  fire('location-changed', { detail: {} });
  assert.equal(page.sandbox.location.hash, '');
  page.sandbox.history.pushState(null, '', '#k%C3%BCche');
  fire('location-changed', { detail: {} });
  assert.equal(page.sandbox.location.hash, '');
  await settle();
  assert.deepEqual(page.sent('navigate').map((m) => m.path), ['#k%C3%BCche', '#caf%c3%a9', '#k%C3%BCche']);
});

test('plain <a href="#popup"> and same-page query links route to Vitro cleanly (#3506)', async () => {
  const cap = '/0123456789abcdef0123456789abcdef';
  const islandPath = `${cap}/__vitro/island/s0`;
  const page = await openPage({ card: plainCard, initialPathname: islandPath });
  const fire = (type, ev) => { for (const fn of page.listeners[type] || []) fn(ev); };
  page.ws().push({ type: 'popUpHashes', hashes: ['#lights'] });
  await settle();

  const clickHref = (href) => {
    const ev = {
      button: 0, defaultPrevented: false, prevented: false,
      composedPath: () => [{ localName: 'a', href }],
      preventDefault() { this.prevented = true; },
    };
    fire('click', ev);
    return ev;
  };

  // Matching pop-up fragment: intercepted and sent to Vitro as `#lights`.
  const popEv = clickHref(`${page.sandbox.location.origin}${islandPath}#lights`);
  // Unmatched fragment (card's own TOC anchor): NOT intercepted; browser scrolls in-card.
  const tocEv = clickHref(`${page.sandbox.location.origin}${islandPath}#toc-section`);
  // L2: same-page query links (`?edit=1`, `?x=1#lights`) forward their query+hash instead of becoming /__vitro/island/s0.
  const editEv = clickHref(`${page.sandbox.location.origin}${islandPath}?edit=1`);
  const queryHashEv = clickHref(`${page.sandbox.location.origin}${islandPath}?x=1#lights`);
  // Finding 2: `<a href="">` and `<a href="?">` (no `#`) cancel the click without navigating so they cannot reload the island;
  // `<a href="#">` stays with the browser.
  const emptyEv = clickHref(`${page.sandbox.location.origin}${islandPath}`);
  const bareQueryEv = clickHref(`${page.sandbox.location.origin}${islandPath}?`);
  const bareHashEv = clickHref(`${page.sandbox.location.origin}${islandPath}#`);

  await settle();
  assert.equal(popEv.prevented, true, 'matching pop-up anchor is intercepted');
  assert.equal(tocEv.prevented, false, 'non-pop-up in-card anchor stays with browser');
  assert.equal(editEv.prevented, true, 'same-page ?edit=1 anchor is intercepted');
  assert.equal(queryHashEv.prevented, true, 'same-page ?x=1#lights anchor is intercepted');
  assert.equal(emptyEv.prevented, true, '<a href=""> must cancel click so the island does not reload');
  assert.equal(bareQueryEv.prevented, true, '<a href="?"> must cancel click so the island does not reload');
  assert.equal(bareHashEv.prevented, false, '<a href="#"> stays with the browser');
  assert.deepEqual(page.sent('navigate').map((m) => m.path), ['#lights', '?edit=1', '?x=1#lights']);
});

test('formatEntityState writes a duration as HA does, at the entity\'s display precision', async () => {
  const page = await openPage({ card: plainCard });
  const { formatEntityState } = page.hass();
  const duration = (id, state, unit) => ({ entity_id: id, state, attributes: { device_class: 'duration', unit_of_measurement: unit } });
  assert.equal(formatEntityState(duration('sensor.dishwasher_left', '1.5', 'h')), '1h 30m');
  assert.equal(formatEntityState(duration('sensor.dishwasher_left', '90', 'min')), '90m');
  assert.equal(formatEntityState(duration('sensor.uptime', '2.25', 'd')), '2d 6h');
  // Seconds aren't one of the units HA formats: the number with its unit via blankBeforeUnit (U+00A0).
  assert.equal(formatEntityState(duration('sensor.timer', '42', 's')), '42\u00A0s');
  // Nor is a state that isn't a number.
  assert.equal(formatEntityState(duration('sensor.timer', 'unavailable', 'h')), 'Unavailable');
  assert.equal(formatEntityState({ entity_id: 'sensor.boiler', state: '1.5', attributes: { unit_of_measurement: 'h' } }), '1.5\u00A0h');
  // The registry's display precision rounds first, as HA's formatDuration does.
  page.ws().push({ type: 'registries', registries: { entities: { 'sensor.dishwasher_left': { entity_id: 'sensor.dishwasher_left', display_precision: 1 } } } });
  await settle();
  assert.equal(page.hass().formatEntityState(duration('sensor.dishwasher_left', '1.999', 'h')), '2h');
  const fractional = duration('sensor.run_time', '1.15', 'h');
  assert.equal(page.hass().formatEntityState(fractional), '1h 8m');
  page.ws().push({ type: 'config', config: { version: '2027.1.0b1' }, splitDuration: true });
  await settle();
  assert.equal(page.hass().formatEntityState(fractional), '1h 9m');
  assert.equal(page.hass().formatEntityState(duration('sensor.dishwasher_left', '1.999', 'h')), '1h 59m');
});

test('formatEntityState asks for the registries once, for the integration\'s label', async () => {
  const page = await openPage({ card: plainCard });
  const before = page.sent('registries').length;
  page.hass().formatEntityState({ entity_id: 'light.lounge', state: 'on', attributes: {} });
  page.hass().formatEntityState({ entity_id: 'light.lounge', state: 'on', attributes: {} });
  assert.equal(page.sent('registries').length - before, 1);
});

test('a subscription whose preCheck says no after a reconnect ends, as HA\'s client does', async () => {
  const page = await openPage({ card: plainCard });
  let allowed = true;
  const pending = page.hass().connection.subscribeMessage(() => {}, { type: 'scheduler' }, { preCheck: () => allowed });
  await settle();
  const sub = page.sent('subscribe').at(-1);
  page.ws().push({ type: 'subAck', sid: sub.sid });
  await pending;
  page.ws().push({ type: 'conn', connected: false });
  allowed = false;
  page.ws().push({ type: 'conn', connected: true });
  await settle();
  assert.deepEqual(page.sent('unsubscribe'), [{ type: 'unsubscribe', sid: sub.sid }]);
});

test('hass.services is read when a card reads it, and again when HA registers a service', async () => {
  const page = await openPage({ card: plainCard });
  assert.equal(Object.keys(page.hass().services).length, 0, 'nothing until HA answers');
  await settle();
  const subs = page.sent('subscribe');
  assert.deepEqual(subs.map((m) => m.msg.event_type).sort(), ['service_registered', 'service_removed']);
  assert.equal(page.sent('callWs').filter((m) => m.msg.type === 'get_services').length, 0, 'the listeners go first');
  // One listener accepted, one refused: the list is read anyway.
  page.ws().push({ type: 'subAck', sid: subs[0].sid });
  page.ws().push({ type: 'subError', sid: subs[1].sid, error: { code: 'unauthorized' } });
  await settle();
  const ask = page.sent('callWs').find((m) => m.msg.type === 'get_services');
  assert.ok(ask, 'get_services');
  page.ws().push({ type: 'wsReply', id: ask.id, ok: true, result: { light: { turn_on: {} } } });
  await settle();
  assert.deepEqual(Object.keys(page.card().hass.services), ['light']);
  assert.equal(page.sent('callWs').filter((m) => m.msg.type === 'get_services').length, 1, 'asked once');
});

test('refreshAccessToken resolves with the token the panel holds now', async () => {
  const page = await openPage({ card: plainCard });
  const auth = page.hass().auth;
  assert.equal(auth.expired, false);
  const pending = auth.refreshAccessToken();
  await settle();
  assert.equal(page.sent('refreshToken').length, 1);
  // A seed's auth (no request id) settles nothing; the reply to this request does.
  page.ws().push({ type: 'auth', token: 'older', user: null });
  await settle();
  let settled = false;
  pending.then(() => { settled = true; });
  await settle();
  assert.equal(settled, false, 'not settled by another auth');
  const rid = page.sent('refreshToken').at(-1).rid;
  assert.equal(typeof rid, 'number');
  page.ws().push({ type: 'auth', token: 'renewed', user: null, rid });
  await pending;
  assert.equal(page.card().hass.auth.accessToken, 'renewed');
  assert.equal(auth.accessToken, 'renewed', 'the Auth the card held reads it too');
  assert.equal(auth.data.access_token, 'renewed');
});

// ---- A stand-in for scheduler-card, and the safety net ----

test('a card that loads backend strings, subscribes and reads services on every update draws', async () => {
  // What scheduler-card does (scheduler-card.ts): loadBackendTranslation in willUpdate, subscribeMessage in
  // connectedCallback, hass.services for its actions, localize(...) || fallback for its words.
  const card = (el) => {
    el.setConfig = () => {};
    el.updates = 0;
    Object.defineProperty(el, 'hass', {
      set(h) {
        el._hass = h;
        el.updates++;
        h.loadBackendTranslation('services');
        if (!el.subscribed) {
          el.subscribed = true;
          h.connection.subscribeMessage((ev) => { el.lastEvent = ev; }, { type: 'scheduler' });
        }
        el.text = (h.localize('ui.panel.config.automation.editor.actions.name') || 'Actions') + ': ' + Object.keys(h.services).length;
        el.drawn = true;
      },
      get() { return el._hass; },
    });
  };
  const page = await openPage({ card });
  const ask = page.sent('callWs').find((m) => m.msg.type === 'frontend/get_translations');
  page.ws().push({ type: 'wsReply', id: ask.id, ok: true, result: { resources: {} } });
  for (const m of page.sent('subscribe')) if (m.msg.type === 'subscribe_events') page.ws().push({ type: 'subAck', sid: m.sid });
  await settle();
  const services = page.sent('callWs').find((m) => m.msg.type === 'get_services');
  page.ws().push({ type: 'wsReply', id: services.id, ok: true, result: { switch: {}, light: {} } });
  await tick(1700);
  assert.equal(page.card().text, 'Actions: 2');
  assert.ok(page.card().updates < 6, `no update loop (${page.card().updates})`);
  assert.deepEqual(page.sent('cardBroken'), []);
});

test('a card that throws on a member the island lacks and draws nothing goes to HA\'s frontend', async () => {
  // The update throws, as a Lit card's does (it reaches the page as an unhandled rejection), before it draws.
  const card = (el) => {
    el.setConfig = () => {};
    Object.defineProperty(el, 'hass', { set(h) { try { h.someNewMember(); el.drawn = true; } catch (e) { el.error = e; } } });
  };
  const page = await openPage({ card });
  assert.ok(page.card().error instanceof page.sandbox.TypeError || page.card().error.name === 'TypeError');
  page.rejectInPage(page.card().error);
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken'), [{ type: 'cardBroken', member: 'someNewMember' }]);
});

test('a full-viewport island whose card drew nothing goes too (its mount is 100vh anyway)', async () => {
  const card = (el) => { el.setConfig = () => {}; };
  const page = await openPage({ card, mountHeight: 720 });
  page.throwInPage(new TypeError('e.hass.someNewMember is not a function'));
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken').map((m) => m.member), ['someNewMember']);
});

test('an error the card survives, or one that isn\'t a missing member, leaves it in the island', async () => {
  const drew = await openPage({ card: plainCard });
  drew.throwInPage(new TypeError('e.hass.someNewMember is not a function'));
  const other = await openPage({ card: (el) => { el.setConfig = () => {}; } });
  other.rejectInPage(new Error('Not connected'));
  await tick(1700);
  assert.deepEqual(drew.sent('cardBroken'), [], 'it drew');
  assert.deepEqual(other.sent('cardBroken'), [], 'not a TypeError');
});

test('Gecko\'s and Chromium\'s messages name the member', async () => {
  const blank = (el) => { el.setConfig = () => {}; };
  for (const [message, member] of [
    ["can't access property \"subscribeMessage\", e.connection is undefined", 'connection'],
    ["Cannot read properties of undefined (reading 'subscribeMessage')", 'subscribeMessage'],
    ['this.hass.loadBackendTranslation is not a function', 'loadBackendTranslation'],
  ]) {
    const page = await openPage({ card: blank });
    page.throwInPage(new TypeError(message));
    await tick(1600);
    assert.deepEqual(page.sent('cardBroken').map((m) => m.member), [member], message);
  }
});

// ---- Entity names (HA's formatEntityName) ----

test('formatEntityName is HA\'s: the friendly name until the registries are in, then the composed name', async () => {
  const page = await openPage({ card: plainCard });
  const accent = { entity_id: 'light.bedroom_accent', state: 'off', attributes: { friendly_name: 'Bedroom Strip Accent' } };
  const h = page.hass();
  assert.equal(h.formatEntityName(accent), 'Bedroom Strip Accent', 'no registries yet: the friendly name');
  assert.equal(h.formatEntityName(accent, 'My lamp'), 'My lamp');
  assert.equal(h.formatEntityName(accent, [{ type: 'text', text: 'A' }, { type: 'text', text: 'B' }], { separator: ' - ' }), 'A - B');
  assert.ok(page.sent('registries').length >= 1, 'the registries are asked for');
  page.ws().push({ type: 'registries', registries: {
    entities: {
      'light.bedroom_accent': { entity_id: 'light.bedroom_accent', device_id: 'strip', name: 'Accent', next_name_part: 'device' },
      'sensor.hall_temp': { entity_id: 'sensor.hall_temp', device_id: 'hall', name: 'Temperature' },
      'switch.plug': { entity_id: 'switch.plug', device_id: 'plug' },
    },
    devices: { strip: { id: 'strip', name: 'Bedroom Strip', area_id: 'bed' }, hall: { id: 'hall', name: 'Hall Sensor', name_by_user: 'Hall ' }, plug: { id: 'plug', name: 'Plug' } },
    areas: { bed: { area_id: 'bed', name: 'Bedroom', floor_id: 'up' } },
    floors: { up: { floor_id: 'up', name: 'Upstairs' } },
  } });
  const h2 = page.card().hass;
  assert.equal(h2.formatEntityName(accent), 'Bedroom Strip Accent', 'device then entity (next_name_part: device)');
  assert.equal(h2.formatEntityName({ entity_id: 'sensor.hall_temp', attributes: {} }), 'Temperature', 'the name stops at the entity');
  assert.equal(h2.formatEntityName({ entity_id: 'switch.plug', attributes: {} }), 'Plug', 'no name of its own: its device\'s');
  assert.equal(h2.formatEntityName(accent, [{ type: 'floor' }, { type: 'area' }, { type: 'entity' }]), 'Upstairs Bedroom Accent');
  assert.equal(h2.formatEntityName({ entity_id: 'switch.plug', attributes: {} }, [{ type: 'entity' }]), 'Plug', 'the entity item is the device\'s name');
  assert.equal(h2.formatEntityName({ entity_id: 'sensor.other', attributes: { friendly_name: 'Other' } }), 'Other', 'no registry entry: the friendly name');
});

test('attribute values and names are HA\'s: units by domain, its formatters, the config\'s temperature unit', async () => {
  const page = await openPage({ card: plainCard });
  const h = page.hass();
  const fan = { entity_id: 'fan.ceiling', state: 'on', attributes: { percentage: 20, preset_mode: 'eco', device_id: 'x' } };
  assert.equal(h.formatEntityAttributeValue(fan, 'percentage'), '20%', "Mushroom's fan shows HA's 20%");
  assert.equal(h.formatEntityAttributeValueToParts(fan, 'percentage').map((p) => p.type).join(','), 'value,unit');
  const light = { entity_id: 'light.lamp', state: 'on', attributes: { brightness: 166, color_temp_kelvin: 2700 } };
  assert.equal(h.formatEntityAttributeValue(light, 'brightness'), '65%');
  assert.equal(h.formatEntityAttributeValue(light, 'color_temp_kelvin'), '2,700\u00A0K');
  const climate = { entity_id: 'climate.study', state: 'heat', attributes: { current_temperature: 19.5 } };
  assert.equal(h.formatEntityAttributeValue(climate, 'current_temperature'), '19.5\u00A0°C', 'the config\'s unit');
  assert.equal(h.formatEntityAttributeValue(fan, 'preset_mode'), 'eco', 'no translation: the value, as HA');
  assert.equal(h.formatEntityAttributeValue(fan, 'missing'), 'Unknown');
  assert.equal(h.formatEntityAttributeName(fan, 'device_id'), 'Device ID');
});

// ---- What the card is made with (the panel's states and config first) ----

test('the card is made once the panel\'s states are here, and an honest notice waits in its place', async () => {
  const page = await openPage({ card: plainCard, snapshot: null, mountHeight: 48 });
  assert.equal(page.card(), null, 'no card drawn with no states (it would say "Entity not found")');
  await tick(8200);
  const mount = page.sandbox.document.getElementById('mount');
  assert.ok(mount.children.some((c) => c.id === 'vitro-waiting'), 'a notice, not a blank card');
  assert.ok(page.sent('resize').length > 0, 'the notice takes its room');
  page.ws().push({ type: 'snapshot', states: LAMP });
  await settle();
  assert.ok(page.card(), 'made when the states come');
  assert.equal(page.card().got[0].states['light.lounge'].state, 'on', 'its first hass has them');
});

test('a seed sent before HA answered (complete: false) keeps the card waiting until the complete one', async () => {
  // The panel's store may still be empty when the page's bridge opens (HA's snapshot slower than the view's build):
  // the card isn't made with those states, it is made with the whole store once HA's answer is in.
  const page = await openPage({ card: plainCard, snapshot: null });
  page.ws().push({ type: 'snapshot', states: {}, complete: false });
  await settle();
  assert.equal(page.card(), null, 'not made with a store HA hasn\'t filled yet');
  page.ws().push({ type: 'snapshot', states: LAMP, complete: true });
  await settle();
  assert.ok(page.card(), 'made with HA\'s answer');
  assert.equal(page.card().got[0].states['light.lounge'].state, 'on');
  // An answer that says the card's entity doesn't exist is complete too: the card is made, as HA's draws its warning.
  const empty = await openPage({ card: plainCard, snapshot: null });
  empty.ws().push({ type: 'snapshot', states: {}, complete: true });
  await settle();
  assert.ok(empty.card(), 'a complete, empty answer makes the card');
});

test('a page made before the config waits for it, and a card that reads hass.config.version draws', async (t) => {
  if (!SOURCE_NO_CONFIG) return t.skip('no page without a config');
  // Mushroom 5.3 compares hass.config.version on every render with the entity (mg -> ge(t.config.version, ...)).
  const card = (el) => {
    el.setConfig = () => {};
    el.got = [];
    Object.defineProperty(el, 'hass', {
      set(h) { el.got.push(h); const [major] = h.config.version.split('.'); el.text = major + ' ' + h.states['light.lounge'].state; el.drawn = true; },
      get() { return el.got[el.got.length - 1]; },
    });
  };
  const page = await openPage({ card, source: SOURCE_NO_CONFIG });
  assert.equal(page.card(), null, 'waiting for the config');
  page.ws().push({ type: 'config', config: { version: '2026.11.0', unit_system: { temperature: '°C' } } });
  await settle();
  assert.equal(page.card().text, '2026 on');
  assert.equal(page.hass().connection.haVersion, '2026.11.0');
});

test('a card the config never reaches is still made (HA without one draws it too)', async (t) => {
  if (!SOURCE_NO_CONFIG) return t.skip('no page without a config');
  const page = await openPage({ card: plainCard, source: SOURCE_NO_CONFIG });
  await tick(3200);
  assert.ok(page.card());
});

test('a host with a height of its own that throws before drawing is blank, and one that drew text is not', async () => {
  const blank = (el) => {
    el.setConfig = () => {};
    // `:host { height: 120px }`: the host takes room, nothing is in it.
    el.getBoundingClientRect = () => ({ height: 120 });
    el.shadowRoot = { children: [{ localName: 'style', getBoundingClientRect: () => ({ height: 0 }) }], textContent: '' };
    el.textContent = '';
  };
  const empty = await openPage({ card: blank });
  empty.throwInPage(new TypeError('e.hass.someNewMember is not a function'));
  await tick(1700);
  assert.deepEqual(empty.sent('cardBroken').map((m) => m.member), ['someNewMember']);

  const text = (el) => {
    el.setConfig = () => {};
    el.getBoundingClientRect = () => ({ height: 24 });
    el.shadowRoot = { children: [], textContent: '21.5 °C' };
  };
  const drew = await openPage({ card: text });
  drew.throwInPage(new TypeError('e.hass.someNewMember is not a function'));
  await tick(1700);
  assert.deepEqual(drew.sent('cardBroken'), [], 'it shows text');
});

test('a card whose host is inline but whose content drew is not blank', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    // An inline custom element around a block ha-card in its shadow root: the host measures 0 px.
    el.shadowRoot = { children: [{ localName: 'style', getBoundingClientRect: () => ({ height: 0 }) }, { localName: 'ha-card', getBoundingClientRect: () => ({ height: 56 }) }] };
    Object.defineProperty(el, 'hass', { set() {} });
  };
  const page = await openPage({ card });
  page.throwInPage(new TypeError('e.hass.someNewMember is not a function'));
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken'), []);
});

test('a card whose every update fails on a missing member goes to HA\'s frontend, drawn or not', async () => {
  const page = await openPage({ card: plainCard });
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state, attributes: {} } } });
  const split = () => page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'split')"));
  // One update failing three times is one failed update.
  split(); split(); split();
  await settle();
  assert.deepEqual(page.sent('cardBroken'), [], 'one update');
  update('off'); split();
  update('on'); split();
  await settle();
  assert.deepEqual(page.sent('cardBroken'), [{ type: 'cardBroken', member: 'split' }], 'three updates in a row');
});

test('unrelated errors, or an update that works in between, never send a working card away', async () => {
  const page = await openPage({ card: plainCard });
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state, attributes: {} } } });
  // Three different members, one per update.
  page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'split')"));
  update('off'); page.rejectInPage(new TypeError('e.hass.someNewMember is not a function'));
  update('on'); page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'icon')"));
  await settle();
  assert.deepEqual(page.sent('cardBroken'), [], 'different members');
  // The same member, but an update between them ran clean: the count starts again.
  update('off'); page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'split')"));
  update('on');
  update('off'); page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'split')"));
  update('on'); page.rejectInPage(new TypeError("Cannot read properties of undefined (reading 'split')"));
  await settle();
  assert.deepEqual(page.sent('cardBroken'), [], 'a clean update reset it');
  // A TypeError that names no member never counts as one, however often.
  for (const s of ['off', 'on', 'off', 'on']) { update(s); page.rejectInPage(new TypeError('Illegal invocation')); }
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken'), [], 'unnamed, and the card drew');
});

// ---- A slow script, links, an empty card (#799 D6-D8) ----

test('a card whose script is late shows HA\'s error while the page waits, and is made when the script comes', async () => {
  const page = await openPage({ card: plainCard, defineLater: true });
  await tick(4200);
  assert.deepEqual(page.sent('cardError'), [{ type: 'cardError', message: "Custom element doesn't exist: acme-island-card.", waiting: true }],
    'the panel hears it may still come');
  assert.equal(page.card(), null);
  page.define();
  await settle();
  assert.deepEqual(page.sent('cardDefined'), [{ type: 'cardDefined' }]);
  assert.ok(page.card(), 'made when the script defined it (HA\'s ll-rebuild)');
  assert.equal(page.card().got[0].states['light.lounge'].state, 'on');
});

// The page's scripts, for the shims' note of the ones that didn't load: a document that hears their errors.
const FULL = 'http://127.0.0.1:5';
const noScripts = () => ({ files: new Map(), loaded: new Set(), ended: new WeakSet(), changed: null });
function scriptsPage() {
  const heard = [];
  const sandbox = {
    Map, console,
    customElements: { get: () => function () {}, define() {}, whenDefined: () => new Promise(() => {}) },
    HTMLElement: class {},
    document: { addEventListener: (type, fn, capture) => heard.push([type, fn, capture]) },
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  // Only the note at the top of the shims: the elements below it have tests of their own.
  vm.runInContext(SHIMS.slice(SHIMS.indexOf('window.vitroMissingScripts'), SHIMS.indexOf('// Minimal HA custom-element shims')), sandbox);
  return {
    missing: sandbox.vitroMissingScripts,
    // What the browser says about a script element.
    script: (src, type = 'module') => ({ localName: 'script', type, src: src && new URL(src, FULL).href, getAttribute: (k) => (k === 'src' ? src : null) }),
    says(what, target) { for (const [type, fn, capture] of heard) if (type === what) { assert.equal(capture, true, 'it doesn\'t bubble'); fn({ target }); } },
    fails(src, type) { this.says('error', this.script(src, type)); },
  };
}

test('the page notes the script files that failed to load, and nothing else', () => {
  const page = scriptsPage();
  page.fails('/cap/hacsfiles/acme/acme-card.js');
  page.fails('/cap/local/old.js', 'text/javascript');
  page.says('error', { localName: 'img', getAttribute: () => '/cap/local/none.png' });
  page.says('error', page.script(null));
  page.says('error', undefined);
  page.says('load', page.script('/cap/hacsfiles/fine.js'));
  assert.deepEqual([...page.missing.files.values()].map((f) => [f.src, f.type]), [['/cap/hacsfiles/acme/acme-card.js', 'module'], ['/cap/local/old.js', 'text/javascript']]);
});

test('a missing script file that another script on the page loads later is missing no more', () => {
  const page = scriptsPage();
  const heard = [];
  page.missing.changed = () => heard.push([...page.missing.files.values()].map((f) => f.src));
  page.fails('/cap/local/old.js', '');
  page.fails('/cap/hacsfiles/acme/acme-card.js');
  // Whatever its address is written like.
  page.says('load', page.script(FULL + '/cap/local/old.js', ''));
  assert.deepEqual(heard, [['/cap/local/old.js'], ['/cap/local/old.js', '/cap/hacsfiles/acme/acme-card.js'], ['/cap/hacsfiles/acme/acme-card.js']]);
  // It ran. A later failure for the same address doesn't put it back.
  page.fails('/cap/local/old.js', '');
  assert.equal(page.missing.files.size, 1);
  assert.equal(heard.length, 3);
});

test('a script file that has loaded, or that another script is loading, is never added', async () => {
  const OLD = '/local/old.js';
  const missing = noScripts();
  const lack = () => missing.files.set(FULL + OLD, { src: OLD, type: '' });
  const elements = [];
  const page = await openPage({ card: plainCard, missing, documentScripts: elements });
  const push = () => page.ws().push({ type: 'addScript', file: OLD });
  const failed = { src: FULL + OLD }, loading = { src: FULL + OLD };
  missing.ended.add(failed);
  elements.push(failed, loading);
  lack(); push();
  assert.equal(page.scripts.length, 0, 'another one is on its way');
  missing.ended.add(loading); // and failed as well
  lack(); push();
  assert.equal(page.scripts.length, 1, 'both ended: it is added');
  // The panel's word comes late: the file has run by then.
  lack(); missing.loaded.add(FULL + OLD); push();
  assert.equal(page.scripts.length, 1);
  // Nothing is missing any more: the panel hears that.
  missing.files.clear(); missing.changed();
  assert.deepEqual(page.ws().sent.filter((m) => m.type === 'scriptsMissing').at(-1), { type: 'scriptsMissing', files: [], again: [] });
});

test('a script file that failed is reported, and added again once, as it was, when the panel says it is there', async () => {
  const HACS = '/hacsfiles/acme/acme-card.js?hacstag=1';
  const missing = noScripts();
  missing.files.set(FULL + HACS, { src: HACS, type: 'module' });
  missing.files.set(FULL + '/local/old.js', { src: '/local/old.js', type: '' });
  const page = await openPage({ card: plainCard, defineLater: true, missing });
  const said = () => page.ws().sent.filter((m) => m.type === 'scriptsMissing');
  assert.deepEqual(said(), [{ type: 'scriptsMissing', files: [HACS, '/local/old.js'], again: [] }], 'what failed before the bridge opened');
  assert.deepEqual(page.scripts, [], 'nothing is added until the panel says so');

  page.ws().push({ type: 'addScript', file: HACS });
  page.ws().push({ type: 'addScript', file: HACS });
  page.ws().push({ type: 'addScript', file: '/hacsfiles/never/asked.js' });
  assert.deepEqual(page.scripts.map((s) => [s.attributes.src, s.type]), [[HACS, 'module']], 'once, whatever is said twice; never one that did not fail');
  page.ws().push({ type: 'addScript', file: '/local/old.js' });
  assert.deepEqual(page.scripts.map((s) => [s.attributes.src, s.type]), [[HACS, 'module'], ['/local/old.js', undefined]], 'a classic script stays one');
  page.define();
  await settle();
  assert.ok(page.card(), 'the card is made in the page it waited in');

  // A new bridge (a hand-over): nothing misses any more, so nothing is said.
  await reconnect(page);
  assert.equal(page.sockets.length, 2);
  assert.deepEqual(said(), []);

  // One that fails once more is said as such, and again on the next bridge.
  missing.files.set(FULL + HACS, { src: HACS, type: 'module' });
  missing.changed();
  assert.deepEqual(said(), [{ type: 'scriptsMissing', files: [HACS], again: [HACS] }]);
  await reconnect(page);
  assert.deepEqual(said(), [{ type: 'scriptsMissing', files: [HACS], again: [HACS] }]);
});

test('the last missing script file that comes while the bridge is down is told on the next one', async () => {
  const OLD = '/local/old.js';
  const missing = noScripts();
  missing.files.set(FULL + OLD, { src: OLD, type: '' });
  const page = await openPage({ card: plainCard, missing });
  const said = () => page.ws().sent.filter((m) => m.type === 'scriptsMissing');
  assert.deepEqual(said(), [{ type: 'scriptsMissing', files: [OLD], again: [] }]);
  page.ws().drop();
  missing.files.clear(); missing.changed(); // another script on the page loaded it
  for (let i = 0; i < 500 && !(page.sockets.length === 2 && page.ws().readyState === 1); i++) await tick(10);
  await settle();
  assert.deepEqual(said(), [{ type: 'scriptsMissing', files: [], again: [] }]);
});

test('a page whose scripts all loaded says nothing about them', async () => {
  const page = await openPage({ card: plainCard, missing: noScripts() });
  assert.deepEqual(page.sent('scriptsMissing'), []);
});

test('a url action opens as a native card\'s does, never in the card\'s own page', async () => {
  const page = await openPage({ card: plainCard });
  let opened = null;
  page.sandbox.open = (u) => { opened = u; };
  const action = { action: 'url', url_path: 'https://www.example.com/' };
  for (const fn of page.listeners['hass-action'] || []) fn({ detail: { config: { entity: 'light.lounge', tap_action: action }, action: 'tap' } });
  assert.equal(opened, null, 'no window.open: it would load the site into the island');
  assert.deepEqual(page.sent('action'), [{ type: 'action', action, entity: 'light.lounge' }]);
});

function hassAction(page, config, gesture, node) {
  for (const fn of page.listeners['hass-action']) {
    fn({ detail: { config, action: gesture }, composedPath: () => [node], target: page.card() });
  }
}

test('a disconnected island never replays service calls or gestures after a later Lock', async () => {
  const page = await openPage({ card: plainCard });
  const hass = page.hass();
  const target = { entity_id: 'lock.front_door' };
  const unlock = { type: 'call_service', domain: 'lock', service: 'unlock', target };
  page.ws().drop();
  const read = hass.callWS({ type: 'get_states' });
  const failures = [
    hass.callService('lock', 'unlock', {}, target),
    hass.callWS(unlock),
    hass.connection.sendMessagePromise(unlock),
  ].map((p) => p.then(() => false, (err) => err.message));
  hass.sendWS(unlock);
  hass.connection.sendMessage(unlock);
  for (const action of [
    { action: 'perform-action', perform_action: 'lock.unlock', target },
    { action: 'call-service', service: 'lock.unlock', target },
    { action: 'toggle' },
  ]) {
    for (const confirmation of [false, true]) {
      hassAction(page, { entity: target.entity_id, tap_action: { ...action, confirmation } }, 'tap');
    }
  }
  // A native Lock could have run before this island got its socket back.
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2);
  const sent = page.sent('callWs');
  assert.deepEqual(sent.map((m) => m.msg.type), ['get_states']);
  assert.deepEqual(page.sent('action'), []);
  page.ws().push({ type: 'wsReply', id: sent[0].id, ok: true, result: [] });
  assert.deepEqual(await read, []);
  assert.deepEqual(await Promise.all(failures), Array(3).fill('Not connected'));

  const tap_action = { action: 'perform-action', perform_action: 'lock.lock', target };
  hassAction(page, { tap_action }, 'tap');
  assert.deepEqual(page.sent('callWs').at(-1).msg, {
    type: 'call_service', domain: 'lock', service: 'lock', service_data: {}, target,
  });
});

test('a toggle always uses the card entity, even with confirmation and a different action entity', async () => {
  const page = await openPage({ card: plainCard });
  for (const [gesture, confirmation] of [['tap', true], ['hold', false], ['double_tap', { text: 'Open?' }]]) {
    const action = { action: 'toggle', entity: 'lock.other', confirmation };
    hassAction(page, { entity: 'lock.front', [gesture + '_action']: action }, gesture);
    assert.deepEqual(page.sent('action').at(-1), {
      type: 'action', action: { action: 'toggle', confirmation }, entity: 'lock.front',
    });
  }
  hassAction(page, { tap_action: { action: 'toggle', entity: 'lock.other', confirmation: true } }, 'tap');
  assert.equal(page.sent('action').length, 3);
  assert.deepEqual(page.sent('callWs'), []);
  hassAction(page, { entity: 'lock.front', tap_action: { action: 'more-info', entity: 'lock.other' } }, 'tap');
  assert.deepEqual(page.sent('moreInfo'), [{ type: 'moreInfo', entity_id: 'lock.other' }]);
});

test('a button-card with a label template uses the domain toggle handler even without confirmation', async () => {
  const page = await openPage({ card: plainCard });
  for (const entity of ['light.desk', 'button.bell']) {
    const action = { action: 'toggle' };
    hassAction(page, { entity, name: '[[[ return entity.attributes.friendly_name ]]]', tap_action: action }, 'tap');
    assert.deepEqual(page.sent('action').at(-1), { type: 'action', action, entity });
  }
  assert.deepEqual(page.sent('callWs'), []);
});

async function protectedPage() {
  const page = await openPage({ card: plainCard });
  vm.runInContext(SHIMS.slice(SHIMS.indexOf('window.loadCardHelpers =')), page.sandbox);
  page.helpers = await page.sandbox.loadCardHelpers();
  return page;
}

// button-card 7.1.1 _buildActionConfig / _protectedConfirmedCallback: the card checks the answer and
// synchronously emits a notification before it removes protect and dispatches the normalized action.
function askButton(page, value, key = 'password', node = { localName: 'button-card', isConnected: true }) {
  const protect = { [key]: value, success_message: 'Accepted', failure_message: 'Try again' };
  const action = { action: 'toggle', protect };
  const config = { tap_action: action, entity: 'light.desk' };
  node._protectedAction = config;
  function answer(answered) {
    const ok = answered === protect[key];
    const message = ok ? protect.success_message : protect.failure_message;
    if (message) for (const fn of page.listeners['hass-notification']) fn({ detail: { message }, target: node });
    if (ok) {
      delete action.protect;
      hassAction(page, config, 'tap', node);
    }
    node._protectedAction = undefined;
  }
  const cancel = () => { node._protectedAction = undefined; };
  const result = key === 'pin' ? page.helpers.showEnterCodeDialog(node, { submit: answer, cancel, codeFormat: 'number' })
    : page.helpers.showPromptDialog(node, { confirm: answer, cancel, inputType: 'password' });
  return { node, result, request: page.sent('code').at(-1) };
}

test('protected button calls its own callback once and delays its notification until the service answer', async () => {
  const page = await protectedPage();
  for (const [key, value] of [['password', 'fictional pass'], ['pin', 321]]) {
    const { request, result } = askButton(page, value, key);
    assert.equal(request.kind, key);
    assert.ok(request.expected === String(value));
    const count = page.sent('action').length;
    const reply = (id) => page.ws().push({ type: 'codeResult', id, result: 'approved' });
    reply(request.id + 99);
    assert.equal(page.sent('action').length, count);
    reply(request.id);
    reply(request.id);
    await result;
    assert.equal(page.sent('action').length, count + 1);
    assert.deepEqual(page.sent('toast'), []);
    assert.equal(page.sent('action').at(-1).protectedId, request.id);
    assert.equal(page.sent('action').at(-1).success, 'Accepted');
    assert.ok(!JSON.stringify(page.sent('action')).includes(String(value)));
  }
});

test('protected button waits for its custom action and the calls it makes', async () => {
  const page = await protectedPage();
  const node = Object.assign(new EventTarget(), { localName: 'button-card', isConnected: true, _config: { protect: {} } });
  node.addEventListener('ll-custom', ev => ev.detail.buttonCardCustomAction.callback(ev));
  const run = async (type, callback) => {
    const { request, result } = askButton(page, 'invented', 'password', node);
    const action = node._protectedAction.tap_action;
    Object.assign(action, { action: 'fire-dom-event', buttonCardCustomAction: { type, callback } });
    page.ws().push({ type: 'codeResult', id: request.id, result: 'approved' });
    await result;
    await tick();
  };
  await run('javascript', () => { page.hass().callService('light', 'turn_off', { entity_id: 'light.desk' }); });
  assert.equal(page.sent('toast').length, 0);
  const [service] = page.sent('callWs');
  page.ws().push({ type: 'wsReply', id: service.id, ok: true });
  await tick();
  assert.equal(page.sent('toast').length, 1);
  for (const ok of [false, true]) {
    await run('multi-actions', async () => {
      await Promise.resolve();
      // button-card deletes protect on normalized children of the approved sequence.
      hassAction(page, { entity: 'light.desk', tap_action: { action: 'toggle' } }, 'tap', node);
    });
    const toggle = page.sent('action').at(-1);
    assert.ok(toggle.receipt);
    assert.equal(page.sent('toast').length, 1);
    page.ws().push({ type: 'wsReply', id: toggle.receipt, ok });
    await tick();
    assert.equal(page.sent('toast').length, ok ? 2 : 1);
  }
  await run('toast', () => {});
  assert.equal(page.sent('toast').length, 3);
});

test('protected button fails closed for missing values, a mismatch and a superseded callback', async () => {
  const page = await protectedPage();
  for (const value of [null, '', false, {}, [], undefined, NaN]) await askButton(page, value).result;
  assert.equal(page.sent('code').length, 0);
  const original = askButton(page, 'invented');
  const next = askButton(page, 'second', 'password', original.node);
  page.ws().push({ type: 'codeResult', id: original.request.id, result: 'approved' });
  page.ws().push({ type: 'codeResult', id: next.request.id, result: 'mismatch' });
  await Promise.all([original.result, next.result]);
  assert.deepEqual(page.sent('toast'), [{ type: 'toast', message: 'Try again' }]);
  assert.deepEqual(page.sent('action'), []);
  const node = { localName: 'button-card', isConnected: true };
  for (const protect of [{ pin: '1234' }, { password: 'invented' }, { password: [] }, { get pin() { throw new Error(); } }]) {
    hassAction(page, { entity: 'light.desk', tap_action: { action: 'toggle', protect } }, 'tap', node);
  }
  assert.equal(page.sent('action').length, 0);
});

test('button-card exemptions follow the evaluated credentials for each press', async () => {
  const page = await protectedPage();
  const node = { localName: 'button-card', isConnected: true };
  for (const protect of [{ pin: '' }, { password: undefined }, {}]) {
    // The last case is the empty object produced when the top-level template returns nothing.
    node._config = Object.keys(protect).length ? {} : { protect: '[[[ return undefined; ]]]' };
    const count = page.sent('action').length;
    hassAction(page, { entity: 'light.desk', tap_action: { action: 'toggle', protect } }, 'tap', node);
    assert.equal(page.sent('action').length, count + 1);
    const { request, result } = askButton(page, '1234', 'pin', node);
    assert.equal(page.sent('action').length, count + 1);
    page.ws().push({ type: 'codeResult', id: request.id, result: 'approved' });
    await result;
    assert.equal(page.sent('action').length, count + 2);
  }
});

async function approvedEvent(page, node, callback) {
  const { request, result } = askButton(page, 'invented', 'password', node);
  const action = node._protectedAction.tap_action;
  action.action = 'fire-dom-event';
  if (callback) action.buttonCardCustomAction = { type: 'multi-actions', callback };
  page.ws().push({ type: 'codeResult', id: request.id, result: 'approved' });
  await result;
  await tick();
}

for (const leave of [false, true]) {
  test('a new approved sequence replaces an unfinished one' + (leave ? ' after a kept page returns' : ''), async () => {
    const page = await protectedPage();
    const node = Object.assign(new EventTarget(), { localName: 'button-card', isConnected: true });
    node.addEventListener('ll-custom', ev => ev.detail.buttonCardCustomAction.callback(ev));
    const toggle = () => hassAction(page, { entity: 'light.desk', tap_action: { action: 'toggle' } }, 'tap', node);
    let release, resume;
    await approvedEvent(page, node, async () => {
      toggle();
      await new Promise(resolve => { release = resolve; });
    });
    const first = page.sent('action')[0].receipt;
    if (leave) page.ws().push({ type: 'discardActions' });
    await approvedEvent(page, node, async () => {
      toggle();
      await new Promise(resolve => { resume = resolve; });
      toggle();
    });
    assert.equal(page.sent('action').length, 2);
    const answer = id => page.ws().push({ type: 'wsReply', id, ok: true });
    answer(first);
    release();
    await tick();
    assert.equal(page.sent('toast').length, 0);
    answer(page.sent('action')[1].receipt);
    resume();
    await tick();
    assert.equal(page.sent('toast').length, 0);
    const last = page.sent('action')[2].receipt;
    assert.ok(last);
    answer(last);
    await tick();
    assert.deepEqual(page.sent('toast'), [{ type: 'toast', message: 'Accepted' }]);
  });
}

test('a protected plain custom event shows success only after dispatch on the same visit', async () => {
  const page = await protectedPage();
  const node = Object.assign(new EventTarget(), { localName: 'button-card', isConnected: true });
  let notices;
  node.addEventListener('ll-custom', () => { notices = page.sent('toast').length; });
  await approvedEvent(page, node);
  assert.equal(notices, 0);
  assert.deepEqual(page.sent('toast'), [{ type: 'toast', message: 'Accepted' }]);
  node.addEventListener('ll-custom', () => page.ws().push({ type: 'discardActions' }));
  await approvedEvent(page, node);
  node.dispatchEvent = () => { throw new Error(); };
  await approvedEvent(page, node);
  assert.equal(page.sent('toast').length, 1);
});

test('protected button drops late decisions after detach, disconnect, cancellation and account change', async () => {
  const page = await protectedPage();
  for (const change of [
    () => page.ws().push({ type: 'discardActions' }),
    () => page.ws().push({ type: 'auth', token: '', user: { id: 'new' } }),
    () => page.ws().push({ type: 'conn', connected: true, epoch: 2 }),
    () => page.ws().push({ type: 'conn', connected: false, epoch: 2 }),
  ]) {
    const { request, result } = askButton(page, 'fake');
    change();
    page.ws().push({ type: 'codeResult', id: request.id, result: 'approved' });
    assert.equal(await result, null);
  }
  const count = page.sent('code').length;
  await askButton(page, 'fake').result;
  assert.equal(page.sent('code').length, count);
  assert.deepEqual(page.sent('action'), []);
});

test('a changed or unreadable button credential cannot approve a different press', async () => {
  const page = await protectedPage();
  for (const change of [
    (node) => { node.isConnected = false; },
    (node) => { node._protectedAction.tap_action.protect.password = 'different'; },
    (node) => { Object.defineProperty(node._protectedAction.tap_action.protect, 'password', { get() { throw new Error(); } }); },
    () => page.listeners.pagehide.forEach(fn => fn()),
  ]) {
    const { node, request, result } = askButton(page, 'invented');
    change(node);
    page.ws().push({ type: 'codeResult', id: request.id, result: 'approved' });
    await result;
    assert.equal(node._protectedAction, undefined);
  }
  assert.deepEqual(page.sent('action'), []);
  assert.deepEqual(page.sent('toast'), []);
});

test('Mushroom protected alarm sends only the requested operation and waits for HA', async () => {
  const page = await protectedPage();
  const entity_id = 'alarm_control_panel.example';
  const node = { localName: 'mushroom-alarm-control-panel-card', isConnected: true, _config: { entity: entity_id } };
  const code = await page.helpers.showEnterCodeDialog(node, { codeFormat: 'number' });
  let done = false;
  const request = page.hass().callService('alarm_control_panel', 'alarm_disarm', { entity_id, code }).then(() => { done = true; });
  const [msg] = page.sent('code');
  assert.deepEqual(msg, { type: 'code', kind: 'alarm', epoch: 1, id: msg.id, entity: entity_id, service: 'alarm_disarm' });
  await tick();
  assert.equal(done, false);
  page.ws().push({ type: 'codeResult', id: msg.id, result: 'accepted' });
  await request;
  assert.equal(done, true);
  await assert.rejects(page.hass().callService('alarm_control_panel', 'alarm_disarm', { entity_id, code }));
  assert.equal(page.sent('code').length, 1);
  assert.deepEqual(page.sent('callWs'), []);
});

test('a cancelled or obsolete alarm request is never retried', async () => {
  const page = await protectedPage();
  const entity_id = 'alarm_control_panel.example';
  const node = { localName: 'mushroom-alarm-control-panel-card', isConnected: true, _config: { entity: entity_id } };
  const ask = () => page.helpers.showEnterCodeDialog(node, { codeFormat: 'text' });
  const call = code => page.hass().callService('alarm_control_panel', 'alarm_disarm', { entity_id, code });
  const stale = await ask();
  page.ws().push({ type: 'discardActions' });
  await assert.rejects(call(stale));
  const request = call(await ask());
  const [msg] = page.sent('code');
  page.ws().push({ type: 'codeResult', id: msg.id, result: 'cancelled' });
  await assert.rejects(request);
  assert.equal(page.sent('code').length, 1);
  assert.deepEqual(page.sent('callWs'), []);
});

test('Mushroom Menu and Back use panel controls and never queue a navigation on reconnect', async () => {
  const page = await openPage({ card: plainCard });
  const menu = () => page.listeners['hass-toggle-menu'].forEach((fn) => fn({}));
  menu();
  page.sandbox.history.back();
  page.ws().readyState = 3;
  menu();
  page.sandbox.history.back();
  assert.deepEqual(page.sent('pageControl'), [
    { type: 'pageControl', control: 'menu' }, { type: 'pageControl', control: 'back' },
  ]);
  assert.deepEqual(page.sent('navigate'), []);
});

test('button-card toast reaches the panel only after confirmation and keeps the callback local', async () => {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  node.addEventListener('ll-custom', (ev) => ev.detail.buttonCardCustomAction.callback());
  const detail = { message: 'Light on', duration: 5000, dismissable: true };
  const callback = () => page.listeners['hass-notification']?.forEach((fn) => fn({ detail }));
  const action = { action: 'fire-dom-event', confirmation: true, buttonCardCustomAction: { type: 'toast', callback } };
  hassAction(page, { tap_action: action }, 'tap', node);
  const [{ id }] = page.sent('action');
  assert.deepEqual(page.sent('toast'), []);
  page.ws().push({ type: 'domConfirmation', id, ok: true });
  page.ws().push({ type: 'domConfirmation', id, ok: true });
  assert.deepEqual(page.sent('toast'), [{ type: 'toast', ...detail }]);
});

test('a toast button stays in the island and fires once when pressed on the panel', async () => {
  const page = await openPage({ card: plainCard });
  const target = new EventTarget();
  let tapped = 0;
  const detail = { message: 'Light on', action: { text: 'Undo', action: () => tapped++ } };
  for (const fn of page.listeners['hass-notification']) fn({ target, detail });
  const [toast] = page.sent('toast');
  assert.deepEqual(toast, { type: 'toast', message: 'Light on', id: toast.id, button: 'Undo' });
  assert.equal(tapped, 0);
  for (let i = 0; i < 2; i++) page.ws().push({ type: 'domConfirmation', id: toast.id, ok: true });
  assert.equal(tapped, 1);
});

test('custom confirmations die when a kept island leaves the panel or page', async () => {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  let fired = 0;
  node.addEventListener('ll-custom', () => fired++);
  for (const leave of [
    () => page.ws().push({ type: 'discardActions' }),
    () => page.listeners.pagehide.forEach((fn) => fn({ persisted: true })),
  ]) {
    hassAction(page, { tap_action: { action: 'fire-dom-event', confirmation: true } }, 'tap', node);
    const { id } = page.sent('action').at(-1);
    leave();
    page.ws().push({ type: 'domConfirmation', id, ok: true });
    assert.equal(fired, 0);
  }
});

for (const type of ['javascript', 'multi-actions']) {
  test(`button-card ${type} reaches the original node as ll-custom with the callback intact`, async () => {
    const page = await openPage({ card: plainCard });
    const node = new EventTarget();
    const events = [];
    node.addEventListener('ll-custom', (ev) => ev.detail.buttonCardCustomAction.callback(ev));
    // button-card normalizes even a hold to a tap before firing hass-action.
    const action = { action: 'fire-dom-event', buttonCardCustomAction: { type, callback: (ev) => events.push(ev) } };
    hassAction(page, { tap_action: action }, 'tap', node);
    assert.equal(events.length, 1);
    const ev = events.pop();
    assert.equal(ev.detail, action);
    assert.ok(ev.bubbles && ev.composed && !ev.cancelable);
    assert.deepEqual(page.sent('action'), []);
    assert.deepEqual(page.sent('callWs'), []);
  });
}

test('only an affirmative reply to this custom action fires it, once, on the original page', async () => {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  const events = [];
  node.addEventListener('ll-custom', (ev) => events.push(ev.detail));
  const confirmation = { text: 'Continue?', exemptions: [{ user: 'wall' }] };
  const action = { action: 'fire-dom-event', confirmation, buttonCardCustomAction: { callback() {} } };
  const hold = () => hassAction(page, { hold_action: action }, 'hold', node);
  const reply = (id, ok) => page.ws().push({ type: 'domConfirmation', id, ok });
  hold();
  const first = page.sent('action')[0];
  assert.deepEqual(first.action, { action: 'fire-dom-event', confirmation });
  assert.ok(Number.isInteger(first.id));
  assert.deepEqual(events, []);
  reply(first.id, false);
  hold();
  const next = page.sent('action')[1];
  reply(first.id, true);
  assert.deepEqual(events, []);
  reply(next.id, true);
  reply(next.id, true);
  assert.equal(events.length, 1);
  assert.equal(events[0], action);
  hold();
  const last = page.sent('action')[2];
  page.ws().drop();
  reply(last.id, true);
  assert.equal(events.length, 1);
});

async function customConfirmations() {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  const events = [];
  node.addEventListener('ll-custom', (ev) => events.push(ev.detail.name));
  const ask = (name) => {
    const action = { action: 'fire-dom-event', confirmation: true, name };
    hassAction(page, { tap_action: action }, 'tap', node);
  };
  const reply = (index, ok) => {
    const { id } = page.sent('action')[index];
    page.ws().push({ type: 'domConfirmation', id, ok });
  };
  return { page, events, ask, reply };
}

test('an unanswered custom confirmation does not block the next tap on a reused page', async () => {
  const { page, events, ask, reply } = await customConfirmations();
  ask('old');
  // Native teardown can close a dialog without sending a reply to the kept island.
  ask('new');
  assert.equal(page.sent('action').length, 2);
  reply(1, true);
  reply(1, true);
  assert.deepEqual(events, ['new']);
});

test('a refused second custom confirmation leaves the first callback intact', async () => {
  const { page, events, ask, reply } = await customConfirmations();
  ask('first');
  ask('second');
  assert.equal(page.sent('action').length, 2);
  reply(1, false);
  reply(0, true);
  reply(0, true);
  assert.deepEqual(events, ['first']);
});

test('a kept page drops the oldest unanswered custom confirmation after four requests', async () => {
  const { page, events, ask, reply } = await customConfirmations();
  for (let i = 0; i < 5; i++) ask(i);
  assert.equal(page.sent('action').length, 5);
  reply(0, true);
  reply(1, true);
  reply(4, true);
  assert.deepEqual(events, [1, 4]);
});

test('a custom confirmation cannot follow a change of account, connection or card', async () => {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  const action = { action: 'fire-dom-event', confirmation: true };
  let fired = false;
  node.addEventListener('ll-custom', () => { fired = true; });
  for (const change of [
    () => page.ws().push({ type: 'auth', token: '', user: { id: 'other' } }),
    () => page.ws().push({ type: 'conn', connected: true, epoch: 2 }),
    () => { node.isConnected = false; },
  ]) {
    hassAction(page, { double_tap_action: action }, 'double_tap', node);
    const { id } = page.sent('action').at(-1);
    assert.ok(Number.isInteger(id));
    change();
    page.ws().push({ type: 'domConfirmation', id, ok: true });
    assert.equal(fired, false);
  }
  assert.equal(page.sent('action').length, 3);
});

test('unknown gestures and actions never run the tap or interpret a service or callback', async () => {
  const page = await openPage({ card: plainCard });
  const node = new EventTarget();
  let fired = false;
  node.addEventListener('ll-custom', () => { fired = true; });
  const tap = { action: 'toggle' };
  for (const gesture of [undefined, '', 'other']) {
    hassAction(page, { entity: 'lock.front', tap_action: tap, other_action: tap }, gesture, node);
  }
  for (const action of ['javascript', 'multi-actions', 'none', 'unrecognized', undefined, ['toggle']]) {
    hassAction(page, { entity: 'lock.front', tap_action: { action, confirmation: true, service: 'lock.unlock' } }, 'tap', node);
  }
  assert.deepEqual(page.sent('action'), []);
  assert.deepEqual(page.sent('callWs'), []);
  assert.equal(fired, false);
});

test('an assist action opens Vitro\'s Assist, on a tap, a hold and a double tap', async () => {
  const page = await openPage({ card: plainCard });
  const actions = {
    tap: { action: 'assist' },
    hold: { action: 'assist', pipeline_id: 'preferred', start_listening: true },
    double_tap: { action: 'assist', pipeline_id: '01kitchen', start_listening: false },
  };
  const config = { entity: 'light.lounge' };
  for (const [gesture, action] of Object.entries(actions)) config[gesture + '_action'] = action;
  for (const gesture of Object.keys(actions)) {
    for (const fn of page.listeners['hass-action'] || []) fn({ detail: { config, action: gesture } });
  }
  assert.deepEqual(page.sent('action'), Object.values(actions).map((action) => ({ type: 'action', action, entity: 'light.lounge' })));
});

test('a card that draws nothing collapses once it rendered, and not before', async () => {
  // A wrapper with no match (a state-switch, a conditional): its host takes no room.
  const empty = (el) => {
    el.setConfig = () => {};
    let done;
    el.updateComplete = new Promise((r) => { done = r; });
    Object.defineProperty(el, 'hass', { set() { setTimeout(() => done(true), 200); } });
  };
  const page = await openPage({ card: empty });
  await tick(100);
  assert.deepEqual(page.sent('resize'), [], 'not drawn yet: no 0 that would flash');
  await tick(300);
  assert.deepEqual(page.sent('resize').map((m) => m.height), [0], 'drawn and empty: no height, as HA gives it');
});

test('a card that runs past its end says how far, and keeps its width until the panel answers (#1296)', async () => {
  // clock-weather-card at 150 px: HA's ha-card doesn't clip, so its forecast column shows 17 CSS px past the card.
  let over = 16.4;
  const page = await openPage({ card: plainCard, overflow: () => over });
  await tick(100);
  const mount = page.sandbox.document.getElementById('mount');
  const first = page.sent('resize').at(-1);
  assert.equal(first.overflowEnd, 17, 'rounded up to a whole CSS px');
  assert.equal(first.overflowPinned, true);
  assert.equal(mount.style.width, '150px', 'the card holds its width while the view may widen first');
  // The panel's answer: the view reaches 17 px past the card, so the card is the viewport less it.
  page.ws().push({ type: 'overflow', end: 17 });
  assert.equal(mount.style.width, 'calc(100% - 17px)');
  // A new state that leaves the overflow as it is reports nothing new, and pins nothing.
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state, attributes: {} } } });
  const before = page.sent('resize').length;
  update('off');
  await tick(100);
  assert.equal(page.sent('resize').length, before);
  assert.equal(mount.style.width, 'calc(100% - 17px)');
  // A shorter forecast fits again: reported and pinned again, and the panel's 0 gives the card the whole viewport.
  over = 0;
  update('on');
  await tick(100);
  const last = page.sent('resize').at(-1);
  assert.equal(last.overflowEnd, 0);
  assert.equal(last.overflowPinned, true);
  page.ws().push({ type: 'overflow', end: 0 });
  assert.equal(mount.style.width, '');
});

test('a card in a sections cell is the cell\'s exact width, less any overflow', async () => {
  // A 497.8 px cell where the island is 498 (747 device px at 1.5): the panel says the card is 0.2 px narrower than
  // the viewport, as HA's page lays the cell out; apexcharts-card reads its box's clientWidth.
  let over = 0;
  const page = await openPage({ card: plainCard, overflow: () => over });
  await tick(100);
  const mount = page.sandbox.document.getElementById('mount');
  assert.equal(mount.style.width || '', '');
  page.ws().push({ type: 'trim', trim: 0.2 });
  assert.equal(mount.style.width, 'calc(100% - 0.2px)');
  // An overflow adds to it: the card is the viewport less both.
  page.ws().push({ type: 'overflow', end: 17 });
  assert.equal(mount.style.width, 'calc(100% - 17.2px)');
  page.ws().push({ type: 'overflow', end: 0 });
  assert.equal(mount.style.width, 'calc(100% - 0.2px)');
  // No trim, or a nonsense one (a device px or more is another layout, not the cell's rounding): the whole viewport.
  page.ws().push({ type: 'trim', trim: 0 });
  assert.equal(mount.style.width, '');
  page.ws().push({ type: 'trim', trim: 3 });
  assert.equal(mount.style.width, '');
});

test('a card that fits reports no overflow and never pins its width', async () => {
  const page = await openPage({ card: plainCard });
  await tick(100);
  assert.ok(page.sent('resize').length > 0);
  assert.ok(page.sent('resize').every((m) => m.overflowEnd === 0 && !m.overflowPinned));
  assert.equal(page.sandbox.document.getElementById('mount').style.width, undefined);
});

test('a right-to-left page reports no overflow: it would be on the left, before the view starts', async () => {
  const page = await openPage({ card: plainCard, overflow: () => 30, dir: 'rtl' });
  await tick(100);
  assert.ok(page.sent('resize').length > 0);
  assert.ok(page.sent('resize').every((m) => m.overflowEnd === 0));
});

test('a card that runs past the bottom of its fixed grid slot says how far, and pins nothing', async () => {
  // apexcharts-card with grid_options.rows 8: a 430 px chart, its header and its legend in a 504 px slot. HA's grid
  // gives the card that height and doesn't clip it, so it draws over the next row.
  assert.ok(SOURCE_GRID, 'IslandHassContractTest writes the grid page');
  let below = 73.6;
  const page = await openPage({ card: plainCard, source: SOURCE_GRID, height: 504, overflowBelow: () => below });
  await tick(100);
  const mount = page.sandbox.document.getElementById('mount');
  const first = page.sent('resize').at(-1);
  assert.equal(first.height, 504, 'the island is the slot\'s height');
  assert.equal(first.overflowBottom, 74, 'rounded up to a whole CSS px');
  assert.equal(first.overflowEnd, 0);
  assert.ok(!first.overflowPinned, 'its height is the slot\'s px: nothing to hold while the view grows');
  assert.equal(mount.style.width, undefined);
  // A new state with the same overflow reports nothing new.
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state, attributes: {} } } });
  const before = page.sent('resize').length;
  update('off');
  await tick(100);
  assert.equal(page.sent('resize').length, before);
  // It fits again: reported, so the panel's view is the island's height again.
  below = 0;
  update('on');
  await tick(100);
  assert.equal(page.sent('resize').at(-1).overflowBottom, 0);
  // A slot the card's height (`auto` rows) can't be run past: the card is its height.
  below = 40;
  page.ws().push({ type: 'grid', height: null, rowSize: null, columns: 12 });
  update('off');
  await tick(100);
  assert.equal(mount.style.height, 'auto');
  assert.ok(page.sent('resize').every((m) => m.overflowBottom !== 40));
  // Fixed again: it reports.
  page.ws().push({ type: 'grid', height: 504, rowSize: 8, columns: 12 });
  update('on');
  await tick(100);
  assert.equal(page.sent('resize').at(-1).overflowBottom, 40);
});

test('a card outside a fixed grid slot never reports an overflow below', async () => {
  // A masonry card's island is its card's height: whatever lies past its box (an absolutely placed popup) isn't drawn
  // over the next card.
  const page = await openPage({ card: plainCard, overflowBelow: () => 60 });
  await tick(100);
  assert.ok(page.sent('resize').length > 0);
  assert.ok(page.sent('resize').every((m) => m.overflowBottom === 0));
});

test('a card that draws past its slot after it settled is measured again, with no update to say so', async () => {
  // A chart's legend lands once the chart has rendered, inside #mount's fixed height: the resize observer sees no
  // change, so the page measures again on the cover's rechecks.
  assert.ok(SOURCE_GRID);
  let below = 0;
  const page = await openPage({ card: plainCard, source: SOURCE_GRID, height: 504, overflowBelow: () => below });
  await tick(1100);
  assert.ok(page.sent('resize').every((m) => m.overflowBottom === 0));
  below = 50;
  await tick(1000);
  assert.equal(page.sent('resize').at(-1).overflowBottom, 50);
});

test('the card\'s min-content goes with its height once a container asks, and #mount keeps its width', async () => {
  // A layout-card grid's `1fr` column is as wide as its card's min-content at least (CSS's automatic minimum).
  const page = await openPage({ card: plainCard, minContent: 231.4 });
  await tick(100);
  assert.ok(page.sent('resize').length > 0);
  assert.ok(page.sent('resize').every((m) => !('minWidth' in m)), 'not measured until asked');
  page.ws().push({ type: 'minContent' });
  await tick(100);
  const last = page.sent('resize').at(-1);
  assert.equal(last.minWidth, 231.4);
  assert.equal(last.height, 40);
  assert.equal(page.sandbox.document.getElementById('mount').style.width, undefined, 'the width put back');
  // A second request (a new build of the card adopting this page) gets an answer though nothing changed.
  const before = page.sent('resize').length;
  page.ws().push({ type: 'minContent' });
  await tick(100);
  assert.equal(page.sent('resize').length, before + 1);
  assert.equal(page.sent('resize').at(-1).minWidth, 231.4);
});

test('formatEntityState is HA\'s computeStateDisplay: precision, numbers, money, options, timestamps', async () => {
  const page = await openPage({ card: plainCard });
  page.ws().push({ type: 'registries', registries: {
    entities: { 'sensor.power': { entity_id: 'sensor.power', display_precision: 1 } }, devices: {}, areas: {}, floors: {},
  } });
  await settle();
  const f = page.card().hass.formatEntityState;
  assert.equal(f({ entity_id: 'sensor.power', state: '1234.567', attributes: { unit_of_measurement: 'W' } }), '1,234.6\u00A0W', 'the registry\'s display precision');
  assert.equal(f({ entity_id: 'sensor.count', state: '1234', attributes: { state_class: 'measurement' } }), '1,234', 'numeric by its state class, no unit');
  assert.equal(f({ entity_id: 'input_number.level', state: '40.0', attributes: { step: 1 } }), '40', 'a whole step: no decimals');
  assert.equal(f({ entity_id: 'sensor.bill', state: '12.5', attributes: { device_class: 'monetary', unit_of_measurement: 'EUR' } }), '€12.50');
  assert.equal(page.card().hass.formatEntityStateToParts({ entity_id: 'sensor.bill', state: '12.5', attributes: { device_class: 'monetary', unit_of_measurement: 'EUR' } }).map((p) => p.type).join(','), 'unit,value');
  assert.equal(f({ entity_id: 'input_select.scene', state: 'movie_night', attributes: {} }), 'Movie night', 'a domain the page has no labels for: its words, as HA\'s label would be');
  assert.equal(f({ entity_id: 'light.lounge', state: 'flashing', attributes: {} }), 'flashing', 'a state its domain\'s labels don\'t name: as it is, as HA');
  // IslandHassContractTest runs this with TZ=UTC; the user's time format is the language's (12-hour for English).
  assert.match(f({ entity_id: 'sensor.last_boot', state: '2026-11-20T08:05:00+00:00', attributes: { device_class: 'timestamp' } }), /^November 20, 2026\D+8:05\sAM$/u,
    'a timestamp as HA\'s formatDateTime writes it');
  assert.equal(f({ entity_id: 'sensor.last_boot', state: 'soon', attributes: { device_class: 'timestamp' } }), 'soon', 'not a date: as it is');
  assert.equal(f({ entity_id: 'input_datetime.alarm', state: '2026-11-20', attributes: {} }), 'November 20, 2026');
  assert.match(f({ entity_id: 'input_datetime.alarm', state: '07:30:00', attributes: {} }), /^7:30\sAM$/u);
});

test('a state update is measured once the card has drawn it, not on a timer that reads the old one', async () => {
  // A card whose update lands 120 ms after its hass (Lit renders later than the setter): its overflow grows only then.
  // A measure on a timer from the setter would read the card before it drew and see nothing new.
  let over = 0;
  let pendingOver = 0;
  const slowCard = (el) => {
    el.got = [];
    el.setConfig = () => {};
    el.updateComplete = Promise.resolve(true);
    Object.defineProperty(el, 'hass', {
      set(h) {
        el.got.push(h);
        el.drawn = true;
        el.textContent = 'Lounge';
        const next = pendingOver;
        el.updateComplete = new Promise((r) => setTimeout(() => { over = next; r(true); }, 120));
      },
      get() { return el.got[el.got.length - 1]; },
    });
  };
  const page = await openPage({ card: slowCard, overflow: () => over });
  await tick(300);
  const before = page.sent('resize').length;
  pendingOver = 12;
  page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state: 'off', attributes: {} } } });
  await tick(200);
  const after = page.sent('resize');
  assert.ok(after.length > before, 'measured after the update');
  assert.equal(after.at(-1).overflowEnd, 12);
});

test('a page tells the panel its card is opaque only when it can be sure, once it drew', async () => {
  // The fake page has no getComputedStyle: the page can't tell, so it says its card lets the spill through.
  const page = await openPage({ card: plainCard });
  await tick(1200);
  const covers = page.sent('cover');
  assert.ok(covers.length >= 1);
  assert.ok(covers.every((m) => m.x === undefined), 'no box it can\'t vouch for');
  // Said once, not again while nothing changes.
  await tick(2000);
  assert.equal(page.sent('cover').length, covers.length);
});

test('a page tells the panel when it is hidden, so an island on screen never keeps a frame from before its icons', async () => {
  // Visible as its bridge opens: nothing to say.
  const shown = await openPage({ card: plainCard });
  assert.deepEqual(shown.sent('visibility'), []);
  // Hidden while the panel shows it (Gecko dropped the surface's request as the page loaded), then shown, then hidden.
  shown.setHidden(true);
  shown.setHidden(false);
  assert.deepEqual(shown.sent('visibility').map((m) => m.hidden), [true, false]);

  // Hidden as its bridge opens: it says so at once, so the panel can ask it to show.
  const hidden = await openPage({ card: plainCard, hidden: true });
  assert.deepEqual(hidden.sent('visibility').map((m) => m.hidden), [true]);
});

// ---- What the page says once about its card, said again on every bridge after the first (#1514) ----

/** The bridge drops (the panel closed it: a hand-over, a bridge that stopped reading, a failed ping) and comes back. */
async function reconnect(page) {
  page.ws().drop();
  await tick(80);
  await settle();
}

test('a card error is said again on every bridge after the first, and once on the first', async () => {
  const card = (el) => { el.setConfig = () => { throw new Error('Template census_name_state_row is missing!'); }; };
  const page = await openPage({ card });
  const error = { type: 'cardError', message: 'Template census_name_state_row is missing!' };
  assert.deepEqual(page.sockets[0].sent.filter((m) => m.type === 'cardError'), [error], 'said once on the first bridge');
  await reconnect(page);
  assert.equal(page.sockets.length, 2);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'cardError'), [error], 'said again, once, on the next');
  await reconnect(page);
  assert.deepEqual(page.sockets[2].sent.filter((m) => m.type === 'cardError'), [error]);
});

test('a script that came after its error: a later bridge hears it came, and not the error', async () => {
  const page = await openPage({ card: plainCard, defineLater: true });
  await tick(4200);
  assert.equal(page.sent('cardError').length, 1);
  await reconnect(page);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'cardError' || m.type === 'cardDefined').map((m) => [m.type, m.waiting]),
    [['cardError', true]], 'still waiting: the error is said again');
  page.define();
  await settle();
  await reconnect(page);
  assert.deepEqual(page.sockets[2].sent.filter((m) => m.type === 'cardError' || m.type === 'cardDefined'), [{ type: 'cardDefined' }],
    'defined: only that it came');
});

test('a broken card and HA elements it lacks are said again on a later bridge', async () => {
  let report = null;
  const card = (el) => {
    el.setConfig = () => {};
    Object.defineProperty(el, 'hass', { set(h) { try { h.someNewMember(); el.drawn = true; } catch (e) { el.error = e; } } });
  };
  const page = await openPage({ card, watchFrontend: (r) => { report = r; } });
  page.rejectInPage(page.card().error);
  await tick(1700);
  assert.ok(report, 'the watcher got its report callback');
  report(['ha-state-control-climate-temperature'], ['better-thermostat-ui-card']);
  await settle();
  await reconnect(page);
  const again = page.sockets.at(-1).sent;
  assert.deepEqual(again.filter((m) => m.type === 'cardBroken'), [{ type: 'cardBroken', member: 'someNewMember' }]);
  assert.deepEqual(again.filter((m) => m.type === 'needsFrontend'),
    [{ type: 'needsFrontend', tags: ['ha-state-control-climate-temperature'], cards: ['better-thermostat-ui-card'] }]);
});

test('a settled card says its size and getCardSize() again on a later bridge, pinning nothing', async () => {
  const page = await openPage({ card: plainCard, height: 96 });
  await tick(1200);
  assert.equal(page.sockets[0].sent.filter((m) => m.type === 'cardSize').length, 1);
  assert.ok(page.sockets[0].sent.some((m) => m.type === 'resize' && m.height === 96));
  await reconnect(page);
  const again = page.sockets[1].sent;
  assert.deepEqual(again.filter((m) => m.type === 'cardSize'), [{ type: 'cardSize', size: 1 }]);
  const sizes = again.filter((m) => m.type === 'resize');
  assert.equal(sizes.length, 1, 'its size, measured again');
  assert.equal(sizes[0].height, 96);
  assert.equal(sizes[0].overflowPinned, undefined, 'its reach didn\'t change: no pin');
});

test('a card in a grid slot says its grid answer again on a later bridge', async () => {
  assert.ok(SOURCE_GRID, 'IslandHassContractTest writes the grid page');
  const card = (el) => { plainCard(el); el.getGridOptions = () => ({ columns: 6, rows: 2 }); };
  const page = await openPage({ card, source: SOURCE_GRID });
  await tick(1200);
  assert.deepEqual(page.sockets[0].sent.filter((m) => m.type === 'gridOptions').map((m) => m.options), [{ columns: 6, rows: 2 }]);
  await reconnect(page);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'gridOptions').map((m) => m.options), [{ columns: 6, rows: 2 }]);
});

test('calls are never said again on a later bridge', async () => {
  const page = await openPage({ card: plainCard });
  await tick(1200);
  page.hass().callWS({ type: 'acme/ping' }).catch(() => {});
  await settle();
  assert.equal(page.sockets[0].sent.filter((m) => m.type === 'callWs' && m.msg.type === 'acme/ping').length, 1);
  await reconnect(page);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'callWs' && m.msg.type === 'acme/ping'), [], 'HA may have run it');
});

test('what the page said while its bridge was down reaches the next bridge once, as it holds now', async () => {
  // A script that comes while the bridge is down: the next bridge hears only that it came, once. Queued, the page sent
  // the waiting error and its arrival, then said the arrival again: waiting, defined, defined (an error card's flash).
  const page = await openPage({ card: plainCard, defineLater: true });
  await tick(4200);
  page.ws().drop();
  page.define();
  await settle();
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'cardError' || m.type === 'cardDefined'), [{ type: 'cardDefined' }]);
});

test('an error after its script came: a later bridge hears the error, and not that the script came', async () => {
  // waiting, defined, then setConfig throws: one state holds, the error.
  const card = (el) => { el.setConfig = () => { throw new Error('Template census_name_state_row is missing!'); }; };
  const page = await openPage({ card, defineLater: true });
  await tick(4200);
  page.define();
  await settle();
  assert.deepEqual(page.sockets[0].sent.filter((m) => m.type === 'cardError' || m.type === 'cardDefined').map((m) => m.type),
    ['cardError', 'cardDefined', 'cardError']);
  await reconnect(page);
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'cardError' || m.type === 'cardDefined'),
    [{ type: 'cardError', message: 'Template census_name_state_row is missing!' }]);
});

test('a card still pinned at its width when its bridge comes back asks for its reach again', async () => {
  // Its content ran 40 px past its end and fit again while the panel wasn't reading (a bridge that stopped reading, a
  // failed ping): both pins went unanswered. Measured again on the next bridge, its reach (none) is what the page last
  // sent, but the card is still held at a fixed width until the panel answers: the report asks for that answer.
  let over = 0;
  const page = await openPage({ card: plainCard, overflow: () => over });
  await tick(100);
  const mount = page.sandbox.document.getElementById('mount');
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state, attributes: {} } } });
  over = 40;
  update('off');
  await tick(100);
  assert.equal(page.sent('resize').at(-1).overflowPinned, true);
  over = 0;
  update('on');
  await tick(100);
  assert.equal(mount.style.width, '150px', 'held at its width, no answer came');
  await reconnect(page);
  await tick(100);
  const again = page.sockets[1].sent.filter((m) => m.type === 'resize');
  assert.equal(again.length, 1);
  assert.equal(again[0].overflowEnd, 0);
  assert.equal(again[0].overflowPinned, true, 'the panel answers a pin: the card follows the view again');
  page.ws().push({ type: 'overflow', end: 0 });
  assert.equal(mount.style.width, '');
});

test('what the card asked for once (every entity, the registries) is asked again on a later bridge, once', async () => {
  // A card that first walks hass.states, or reads a registry, while its bridge is closed unread (a hand-over, a bridge
  // that stopped reading): the card that holds the page after it would never follow every entity, nor get registries.
  const card = (el) => {
    el.setConfig = () => {};
    Object.defineProperty(el, 'hass', { set(h) { Object.keys(h.states); void h.entities; el.drawn = true; el.textContent = 'All'; } });
  };
  const page = await openPage({ card });
  await settle();
  assert.equal(page.sockets[0].sent.filter((m) => m.type === 'watchAll').length, 1);
  assert.equal(page.sockets[0].sent.filter((m) => m.type === 'registries').length, 1);
  await reconnect(page);
  assert.equal(page.sockets[1].sent.filter((m) => m.type === 'watchAll').length, 1, 'every entity, asked again once');
  assert.equal(page.sockets[1].sent.filter((m) => m.type === 'registries').length, 1, 'the registries, asked again once');
});

test('what the card asked for while its bridge was down reaches the next bridge once', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    let n = 0;
    Object.defineProperty(el, 'hass', { set(h) { if (n++ > 0) { Object.keys(h.states); void h.entities; } el.drawn = true; el.textContent = 'All'; } });
  };
  const page = await openPage({ card });
  await settle();
  assert.equal(page.sent('watchAll').length, 0);
  // The bridge closes; a state lands that the page still has (its own copy), and the card walks the states meanwhile.
  page.ws().drop();
  page.sockets[0].onmessage({ data: JSON.stringify({ type: 'patch', states: { 'light.lounge': { entity_id: 'light.lounge', state: 'off', attributes: {} } } }) + '\n' });
  await settle();
  await tick(80);
  await settle();
  assert.equal(page.sockets.length, 2);
  assert.equal(page.sockets[1].sent.filter((m) => m.type === 'watchAll').length, 1);
  assert.equal(page.sockets[1].sent.filter((m) => m.type === 'registries').length, 1);
});

// ---- The page holds its card's entities only (the panel seeds those it can tell from the card's config) ----

const sensor = (id, state, extra = {}) => Object.assign({ entity_id: id, state, attributes: {} }, extra);

test('a card that reads an entity on every render asks the bridge for it once, and once more on a new bridge', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    // A lookup, an `in` and a hasOwnProperty of the same entity, on every render.
    Object.defineProperty(el, 'hass', { set(h) {
      el.text = h.states['light.lounge'].state + ('light.lounge' in h.states) + Object.prototype.hasOwnProperty.call(h.states, 'light.lounge');
      el.drawn = true;
    } });
  };
  const page = await openPage({ card });
  for (const s of ['off', 'on', 'off']) page.ws().push({ type: 'patch', states: { 'light.lounge': sensor('light.lounge', s) } });
  await settle();
  assert.deepEqual(page.sockets[0].sent.filter((m) => m.type === 'watch'), [{ type: 'watch', entity_id: 'light.lounge' }]);
  // What a bridge was told may be lost with it: the next one hears it again as the card next reads it.
  await reconnect(page);
  page.ws().push({ type: 'patch', states: { 'light.lounge': sensor('light.lounge', 'on') } });
  await settle();
  assert.deepEqual(page.sockets[1].sent.filter((m) => m.type === 'watch'), [{ type: 'watch', entity_id: 'light.lounge' }]);
});

test('an entity seeded up front is there on the first render; one that isn\'t comes with the answer to its watch', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    el.got = [];
    Object.defineProperty(el, 'hass', { set(h) {
      el.got.push({ seeded: h.states['sensor.template'] && h.states['sensor.template'].state, read: h.states['sensor.other'], has: 'sensor.other' in h.states });
      el.drawn = true; el.textContent = 'x';
    } });
  };
  // The panel seeded the card's entity and the one its template names (sensor.template), not the store.
  const page = await openPage({ card, snapshot: Object.assign({ 'sensor.template': sensor('sensor.template', '7') }, LAMP) });
  assert.deepEqual(page.card().got[0], { seeded: '7', read: undefined, has: false });
  assert.deepEqual(page.sent('watch').map((m) => m.entity_id).sort(), ['sensor.other', 'sensor.template']);
  page.ws().push({ type: 'patch', states: { 'sensor.other': sensor('sensor.other', '42') } });
  const last = page.card().got.at(-1);
  assert.equal(last.read.state, '42');
  assert.equal(last.has, true);
});

test('a card that throws on an entity it asked for isn\'t sent away before the answer comes, and draws with it', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    el.errors = [];
    // HA's frontend has every state: such a card never guards the lookup. It draws nothing until it has it.
    Object.defineProperty(el, 'hass', { set(h) {
      try { el.textContent = 'Power ' + h.states['sensor.other'].state; el.drawn = true; } catch (e) { el.errors.push(e); }
    } });
  };
  const page = await openPage({ card });
  // Each update's throw reaches the page as a Lit card's does: an unhandled rejection.
  const reject = () => { for (const e of page.card().errors.splice(0)) page.rejectInPage(e); };
  const update = (state) => page.ws().push({ type: 'patch', states: { 'light.lounge': sensor('light.lounge', state) } });
  reject();
  // Two more updates land before the panel's answer: three in a row failing on `state`.
  update('off'); reject();
  update('on'); reject();
  await settle();
  assert.deepEqual(page.sent('cardBroken'), [], 'the entity is on its way');
  page.ws().push({ type: 'patch', states: { 'sensor.other': sensor('sensor.other', '42') } });
  assert.equal(page.card().textContent, 'Power 42');
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken'), [], 'it drew');
  assert.equal(page.sent('watch').filter((m) => m.entity_id === 'sensor.other').length, 1);
});

test('a card whose first hass throws on an entity it was never seeded with is still mounted, and draws with the answer', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    // A plain element's setter, as HA's custom card docs write one: unguarded, so the throw leaves the setter.
    Object.defineProperty(el, 'hass', { set(h) { el.textContent = 'Power ' + h.states['sensor.' + 'power'].state; el.drawn = true; } });
  };
  const page = await openPage({ card });
  assert.equal(page.card().isConnected, true, 'mounted though its first hass threw');
  assert.deepEqual(page.sent('watch').map((m) => m.entity_id), ['sensor.power']);
  page.ws().push({ type: 'patch', states: { 'sensor.power': sensor('sensor.power', '42') } });
  assert.equal(page.card().textContent, 'Power 42');
  await tick(1700);
  assert.deepEqual(page.sent('cardBroken'), [], 'it drew');
  assert.equal(page.sandbox.__vitroIsland.settled, true);
});

test('a card that throws on an entity HA never answers for still goes once the grace is over', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    Object.defineProperty(el, 'hass', { set(h) { try { void h.states['sensor.gone'].state; el.drawn = true; } catch (e) { el.error = e; } } });
  };
  const page = await openPage({ card });
  page.rejectInPage(page.card().error);
  await tick(1700);
  await tick(1600);
  assert.deepEqual(page.sent('cardBroken').map((m) => m.member), ['state']);
});

test('a card that walks hass.states asks for every entity once, and the whole store comes in HA\'s order', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    el.got = [];
    Object.defineProperty(el, 'hass', { set(h) { el.got.push({ states: h.states, keys: Object.keys(h.states) }); el.drawn = true; el.textContent = 'All'; } });
  };
  const page = await openPage({ card });
  assert.deepEqual(page.card().got[0].keys, ['light.lounge'], 'its own entity, until the store comes');
  assert.equal(page.sent('watchAll').length, 1);
  const lamp = page.card().got[0].states['light.lounge'];
  // The panel's answer: the whole store, in HA's order, the lamp unchanged.
  page.ws().push({ type: 'snapshot', complete: true, states: {
    'sensor.a': sensor('sensor.a', '1'), 'light.lounge': LAMP['light.lounge'], 'sensor.b': sensor('sensor.b', '2'),
  } });
  const whole = page.card().got.at(-1);
  assert.deepEqual(whole.keys, ['sensor.a', 'light.lounge', 'sensor.b']);
  assert.equal(whole.states['light.lounge'], lamp, 'an unchanged entity keeps its object');
  // A patch: the changed entity is new, the others keep theirs, the order holds.
  page.ws().push({ type: 'patch', states: { 'sensor.a': sensor('sensor.a', '3') } });
  const patched = page.card().got.at(-1);
  assert.notEqual(patched.states, whole.states, 'a new states object per change');
  assert.equal(patched.states['sensor.a'].state, '3');
  assert.equal(patched.states['light.lounge'], lamp);
  assert.equal(patched.states['sensor.b'], whole.states['sensor.b']);
  assert.deepEqual(patched.keys, ['sensor.a', 'light.lounge', 'sensor.b']);
  // A snapshot that changed an entity gives it a new object.
  page.ws().push({ type: 'snapshot', complete: true, states: {
    'sensor.a': patched.states['sensor.a'], 'light.lounge': sensor('light.lounge', 'off'), 'sensor.b': sensor('sensor.b', '2'),
  } });
  const after = page.card().got.at(-1);
  assert.notEqual(after.states['light.lounge'], lamp);
  assert.equal(after.states['light.lounge'].state, 'off');
  assert.equal(after.states['sensor.b'], whole.states['sensor.b']);
  assert.equal(page.sent('watch').length, 0, 'a card that walks them asks for none one by one');
});

test('a card that builds an HA-native card via loadCardHelpers reports needsFrontend once and re-announces on reconnect', async () => {
  let watchStopped = 0;
  let watchReport = null;
  const card = (el) => {
    plainCard(el);
    el.localName = TAG;
  };
  const page = await openPage({
    card,
    watchFrontend: (r) => {
      watchReport = r;
      return () => { watchStopped += 1; };
    },
  });
  assert.equal(typeof page.sandbox.__vitroFrontendElement, 'function', 'bridge exposes __vitroFrontendElement');
  page.sandbox.__vitroFrontendElement('hui-vertical-stack-card', { localName: 'hui-vertical-stack-card', isConnected: false });
  page.sandbox.__vitroFrontendElement('hui-grid-card', { localName: 'hui-grid-card', isConnected: false });
  await settle();
  assert.equal(page.sandbox.__vitroIsland.needsFrontend, true);
  assert.equal(watchStopped, 1, 'stops frontend watch so no second report fires');
  assert.deepEqual(page.sent('needsFrontend'), [
    { type: 'needsFrontend', tags: ['hui-grid-card', 'hui-vertical-stack-card'], cards: [TAG] },
  ]);
  // A late report from frontend-watch or another helper call never sends a duplicate.
  if (watchReport) watchReport(['ha-big-number'], [TAG]);
  page.sandbox.__vitroFrontendElement('hui-tile-card', { localName: 'hui-tile-card', isConnected: false });
  await settle();
  assert.equal(page.sent('needsFrontend').length, 1);
  // Re-announced on a later bridge.
  await reconnect(page);
  assert.deepEqual(page.sockets.at(-1).sent.filter((m) => m.type === 'needsFrontend'), [
    { type: 'needsFrontend', tags: ['hui-grid-card', 'hui-vertical-stack-card'], cards: [TAG] },
  ]);
});

test('icons-only patch updates __vitroStateIcons, refreshes only changed state refs, and announces caps on connect/reconnect', async () => {
  const card = (el) => {
    el.setConfig = () => {};
    el.got = [];
    Object.defineProperty(el, 'hass', { set(h) { el.got.push(h); el.drawn = true; el.textContent = 'Icons'; } });
  };
  const snapshot = {
    'light.lounge': LAMP['light.lounge'],
    'sensor.other': sensor('sensor.other', '21'),
  };
  const page = await openPage({ card, snapshot });
  assert.deepEqual(page.sent('caps'), [{ type: 'caps', icons: true }], 'announces icons capability on first bridge');
  const before = page.card().got.at(-1);
  const lampBefore = before.states['light.lounge'];
  const otherBefore = before.states['sensor.other'];
  const countBefore = page.card().got.length;

  // An icons-only patch updates __vitroStateIcons and replaces only the changed entity's state object reference.
  page.ws().push({ type: 'icons', icons: { 'light.lounge': 'mdi:lamp' } });
  assert.equal(page.card().got.length, countBefore + 1);
  assert.deepEqual(Object.assign({}, page.sandbox.__vitroStateIcons['light.lounge']), { icon: 'mdi:lamp', state: 'on' });
  const after = page.card().got.at(-1);
  assert.notEqual(after.states['light.lounge'], lampBefore, 'changed entity gets a fresh object so Lit re-renders ha-state-icon');
  assert.equal(after.states['sensor.other'], otherBefore, 'untouched entity keeps its object reference');

  // Repeating the same icon or naming an unknown entity is a no-op (no extra feedCard).
  page.ws().push({ type: 'icons', icons: { 'light.lounge': 'mdi:lamp', 'sensor.unknown': 'mdi:eye' } });
  assert.equal(page.card().got.length, countBefore + 1);
  assert.equal(page.sandbox.__vitroStateIcons['sensor.unknown'], undefined);

  // Null removes the resolved icon entry and refreshes the entity.
  page.ws().push({ type: 'icons', icons: { 'light.lounge': null } });
  assert.equal(page.card().got.length, countBefore + 2);
  assert.equal(page.sandbox.__vitroStateIcons['light.lounge'], undefined);

  // A snapshot whose state is unchanged but whose icon changed refreshes only that entity's state object reference.
  const beforeSnap = page.card().got.at(-1);
  const lampBeforeSnap = beforeSnap.states['light.lounge'];
  const otherBeforeSnap = beforeSnap.states['sensor.other'];
  page.ws().push({ type: 'snapshot', complete: true, states: snapshot, icons: { 'light.lounge': 'mdi:ceiling-light' } });
  const afterSnap = page.card().got.at(-1);
  assert.notEqual(afterSnap.states['light.lounge'], lampBeforeSnap, 'snapshot refreshes entity whose icon changed');
  assert.equal(afterSnap.states['sensor.other'], otherBeforeSnap, 'snapshot keeps unchanged entity ref');
  assert.deepEqual(Object.assign({}, page.sandbox.__vitroStateIcons['light.lounge']), { icon: 'mdi:ceiling-light', state: 'on' });

  // prevIcon.state !== next.state (same icon name, stale cached state) refreshes the entity ref in both snapshot and icons (#1771).
  page.sandbox.__vitroStateIcons['light.lounge'] = { icon: 'mdi:ceiling-light', state: 'off' };
  const lampBeforeStateMismatch = afterSnap.states['light.lounge'];
  page.ws().push({ type: 'snapshot', complete: true, states: snapshot, icons: { 'light.lounge': 'mdi:ceiling-light' } });
  const afterStateMismatch = page.card().got.at(-1);
  assert.notEqual(afterStateMismatch.states['light.lounge'], lampBeforeStateMismatch, 'snapshot refreshes when prevIcon.state !== next.state');
  assert.deepEqual(Object.assign({}, page.sandbox.__vitroStateIcons['light.lounge']), { icon: 'mdi:ceiling-light', state: 'on' });

  page.sandbox.__vitroStateIcons['light.lounge'] = { icon: 'mdi:ceiling-light', state: 'off' };
  const lampBeforeIconsMismatch = afterStateMismatch.states['light.lounge'];
  page.ws().push({ type: 'icons', icons: { 'light.lounge': 'mdi:ceiling-light' } });
  const afterIconsMismatch = page.card().got.at(-1);
  assert.notEqual(afterIconsMismatch.states['light.lounge'], lampBeforeIconsMismatch, 'icons refreshes when prev.state !== st.state');
  assert.deepEqual(Object.assign({}, page.sandbox.__vitroStateIcons['light.lounge']), { icon: 'mdi:ceiling-light', state: 'on' });

  // A patch removing an entity or clearing its icon deletes both rawStates and __vitroStateIcons cleanly.
  page.ws().push({ type: 'patch', states: { 'light.lounge': null }, icons: { 'light.lounge': null } });
  assert.equal(page.card().got.at(-1).states['light.lounge'], undefined);
  assert.equal(page.sandbox.__vitroStateIcons['light.lounge'], undefined);

  // Capability is re-announced on reconnect.
  await reconnect(page);
  assert.deepEqual(page.sockets.at(-1).sent.filter((m) => m.type === 'caps'), [{ type: 'caps', icons: true }]);
});

test('frame handshake handles latest size, 420 dpi rounding, restore (height 0), and hidden-to-visible resume', async () => {
  const page = await openPage({ card: () => {} });
  const frames = [];
  Object.assign(page.sandbox, { innerHeight: 1, devicePixelRatio: 1.5, requestAnimationFrame: (f) => frames.push(f) });
  const resize = (h) => { page.sandbox.innerHeight = h; for (const fn of page.listeners.resize || []) fn(); };
  const ask = (id, height) => page.ws().push({ type: 'frame', id, height });
  const draw = () => frames.splice(0).forEach((f) => f());

  // Supersede an older size with a newer one; acknowledge only the newest after two frames.
  ask(1, 84);
  resize(56);
  draw();
  ask(2, 265);
  draw();
  assert.equal(page.sent('frame').length, 0);
  resize(177);
  draw();
  assert.equal(page.sent('frame').length, 0);
  draw();
  assert.deepEqual(page.sent('frame'), [{ type: 'frame', id: 2 }]);
  assert.equal((page.listeners.resize || []).length, 0);

  // 420 dpi (60/23 = 2.608695652173913): integer CSS height rounding must not stall for 5 s.
  page.sandbox.devicePixelRatio = 60 / 23;
  resize(115); // 115 * 60/23 = 300.0; target 302 (or 114 -> 297.3913 vs 300)
  ask(3, 302);
  draw(); draw();
  assert.equal(page.sent('frame').at(-1).id, 3);
  resize(114); // diff = 2.60869565... (> dpr/2, <= dpr + 0.01)
  ask(4, 300);
  draw(); draw();
  assert.equal(page.sent('frame').at(-1).id, 4);

  // Surface restore (height 0) while document is hidden waits until visibilitychange -> visible, then two frames by default.
  page.setHidden(true);
  ask(5, 0);
  draw(); draw();
  assert.equal(page.sent('frame').at(-1).id, 4);
  page.setHidden(false);
  draw();
  assert.equal(page.sent('frame').at(-1).id, 4);
  draw();
  assert.equal(page.sent('frame').at(-1).id, 5);
  // Restored surface with frames: 1 acknowledges after a single visible frame.
  page.ws().push({ type: 'frame', id: 6, height: 0, frames: 1 });
  draw();
  assert.equal(page.sent('frame').at(-1).id, 6);
  assert.equal((page.listeners.resize || []).length, 0);
});

test('async card-mod waits briefly before creating card and styles existing nested ha-cards when late (#4793)', async () => {
  assert.ok(SOURCE_CARD_MOD, 'ISLAND_MODULE_CARD_MOD must be supplied');
  function makeCardModSandbox({ defineCardModAtMs }) {
    const registry = new Map();
    const waiters = new Map();
    const customElements = {
      define(name, cls) {
        registry.set(name, cls);
        const list = waiters.get(name);
        if (list) { waiters.delete(name); for (const r of list) r(cls); }
      },
      get: (name) => registry.get(name),
      whenDefined(name) {
        if (registry.has(name)) return Promise.resolve(registry.get(name));
        return new Promise((r) => {
          const list = waiters.get(name) || [];
          list.push(r);
          waiters.set(name, list);
        });
      },
    };
    class FakeHTMLElement {
      constructor() { this.style = {}; this.attributes = {}; this.children = []; this.isConnected = false; this.parentNode = null; }
      attachShadow() { this.shadowRoot = { host: this, children: [], innerHTML: '', appendChild(c) { this.children.push(c); c.parentNode = this; } }; return this.shadowRoot; }
      setAttribute(k, v) { this.attributes[k] = String(v); }
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attributes, k) ? this.attributes[k] : null; }
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attributes, k); }
      removeAttribute(k) { delete this.attributes[k]; }
      appendChild(c) { this.children.push(c); c.parentNode = this; return c; }
      getBoundingClientRect() { return { height: 40, width: 150 }; }
    }
    const mount = {
      children: [],
      style: { setProperty() {}, removeProperty() {} },
      appendChild(c) { this.children.push(c); c.isConnected = true; if (c.connectedCallback) c.connectedCallback(); },
      getBoundingClientRect() { return { height: 40, width: 150 }; },
      clientWidth: 150, scrollWidth: 150, clientHeight: 40, scrollHeight: 40,
    };
    let createdAt = -1;
    let nestedHaCard = null;
    let topHaCard = null;
    const styled = [];
    const loc = { protocol: 'http:', host: '127.0.0.1:5', origin: 'http://127.0.0.1:5', pathname: '/', search: '', hash: '', href: 'http://127.0.0.1:5/' };
    const listeners = {};
    const sockets = [];
    class FakeSocket {
      static OPEN = 1;
      constructor() {
        this.readyState = 0; this.sent = []; sockets.push(this);
        setTimeout(() => {
          this.readyState = 1;
          if (this.onopen) this.onopen();
          this.onmessage({ data: JSON.stringify({ type: 'conn', connected: true, epoch: 1 }) + '\n' });
          this.onmessage({ data: JSON.stringify({ type: 'snapshot', states: LAMP }) + '\n' });
        }, 0);
      }
      send(line) { for (const l of String(line).split('\n').filter(Boolean)) this.sent.push(JSON.parse(l)); }
    }
    const started = Date.now();
    const sandbox = {
      console, Promise, Intl, URL, JSON, Math, Object, Array, Map, Set, String, Number, Error, TypeError,
      setTimeout, clearTimeout, setInterval, clearInterval, queueMicrotask,
      HTMLElement: FakeHTMLElement,
      location: loc,
      history: { state: null, pushState() {}, replaceState() {} },
      WebSocket: FakeSocket,
      fetch: async () => ({ ok: true, status: 200, json: async () => ({}), text: async () => '' }),
      customElements,
      document: {
        dir: 'ltr',
        readyState: 'complete',
        visibilityState: 'visible',
        body: { appendChild() {} },
        querySelector: () => null,
        addEventListener() {},
        removeEventListener() {},
        getElementById: (id) => (id === 'mount' ? mount : null),
        createElement(t) {
          if (t === TAG) {
            createdAt = Date.now() - started;
            const el = new FakeHTMLElement();
            el.localName = TAG;
            el.setConfig = () => {};
            Object.defineProperty(el, 'hass', { set() { el.drawn = true; } });
            el.connectedCallback = () => {
              // Top-level island card's own ha-card (must be left to vitroCardModHook)
              const HaCard = customElements.get('ha-card');
              const topRoot = el.attachShadow({ mode: 'open' });
              topHaCard = new HaCard();
              topHaCard.parentNode = topRoot;
              topHaCard.isConnected = true;
              topHaCard.connectedCallback();
              // Nested inner card inside the stack (its shadow root host is NOT __vitroIslandCard)
              const innerHost = new FakeHTMLElement();
              const innerRoot = innerHost.attachShadow({ mode: 'open' });
              nestedHaCard = new HaCard();
              nestedHaCard.parentNode = innerRoot;
              nestedHaCard.isConnected = true;
              nestedHaCard.connectedCallback();
            };
            return el;
          }
          const Cls = customElements.get(t);
          if (Cls) return new Cls();
          const el = new FakeHTMLElement();
          el.localName = t;
          return el;
        },
      },
      addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
      removeEventListener() {},
      vitroWatchFrontend: () => () => {},
    };
    sandbox.window = sandbox;
    vm.createContext(sandbox);
    // Load only the ha-card + hc-main shims via real island-shims.js
    vm.runInContext(SHIMS.slice(0, SHIMS.indexOf("if (!customElements.get('ha-svg-icon'))")), sandbox, { filename: 'island-shims.js' });
    vm.runInContext(DURATION, sandbox, { filename: 'format-duration.js' });
    // Card defines BEFORE card-mod (the async race).
    customElements.define(TAG, class extends FakeHTMLElement {});
    if (defineCardModAtMs !== null) {
      setTimeout(() => {
        const HaCard = customElements.get('ha-card');
        HaCard.prototype.firstUpdated = function () { styled.push(this); };
        class FakeCardMod extends FakeHTMLElement {}
        FakeCardMod.applyToElement = (el) => { styled.push(el); return Promise.resolve(); };
        customElements.define('card-mod', FakeCardMod);
      }, defineCardModAtMs);
    }
    vm.runInContext(SOURCE_CARD_MOD, sandbox, { filename: 'island-module-card-mod.js' });
    return {
      get createdAt() { return createdAt; },
      get nestedHaCard() { return nestedHaCard; },
      get topHaCard() { return topHaCard; },
      styled,
    };
  }

  // Case 1: card-mod arrives within the short wait (120 ms) -> boot waits, nested ha-card styled on connect.
  const fast = makeCardModSandbox({ defineCardModAtMs: 120 });
  await tick(300);
  assert.ok(fast.createdAt >= 100, `boot should wait for card-mod (created at ${fast.createdAt} ms)`);
  assert.ok(fast.styled.includes(fast.nestedHaCard), 'nested ha-card must be styled via firstUpdated');
  assert.ok(!fast.styled.includes(fast.topHaCard), 'island top-level ha-card stays left to vitroCardModHook');

  // Case 2: card-mod arrives AFTER the 1000 ms cap (1250 ms) -> card is not blocked AND nested ha-card still gets styled when card-mod lands.
  const late = makeCardModSandbox({ defineCardModAtMs: 1250 });
  await tick(1120);
  assert.ok(late.createdAt >= 0 && late.createdAt < 1200, `card must not be blocked past cap (created at ${late.createdAt} ms)`);
  assert.ok(!late.styled.includes(late.nestedHaCard), 'nested ha-card not styled before card-mod arrives');
  await tick(350);
  assert.ok(late.styled.includes(late.nestedHaCard), 'already-connected nested ha-card must be styled once late card-mod defines');
  assert.ok(!late.styled.includes(late.topHaCard), 'island top-level ha-card must still be skipped by ha-card shim');

  // Case 3: card-mod missing / hanging -> card still renders after short cap without hanging.
  const missing = makeCardModSandbox({ defineCardModAtMs: null });
  await tick(1200);
  assert.ok(missing.createdAt >= 0, 'missing or hanging card-mod must not block the card');
});

test('slow async bundle does not flash missing-element error before scripts settle (#4793)', async () => {
  // Simulate document.readyState = 'interactive' while an async bundle is still downloading past 4 s.
  const page = await openPage({ card: plainCard, defineLater: true });
  // Directly test with a dedicated interactive-document sandbox so load-wait kicks in before the 4 s timer.
  const listeners = {};
  const sockets = [];
  let defined = false;
  let define = () => {};
  const definedPromise = new Promise((r) => { define = () => { defined = true; r(); }; });
  let readyState = 'interactive';
  const mount = { children: [], style: { setProperty() {}, removeProperty() {} }, appendChild(c) { this.children.push(c); }, getBoundingClientRect: () => ({ height: 40, width: 150 }), clientWidth: 150, scrollWidth: 150, clientHeight: 40, scrollHeight: 40 };
  class FakeSocket {
    static OPEN = 1;
    constructor() {
      this.readyState = 0; this.sent = []; sockets.push(this);
      setTimeout(() => {
        this.readyState = 1;
        if (this.onopen) this.onopen();
        this.onmessage({ data: JSON.stringify({ type: 'conn', connected: true, epoch: 1 }) + '\n' });
        this.onmessage({ data: JSON.stringify({ type: 'snapshot', states: LAMP }) + '\n' });
      }, 0);
    }
    send(line) { for (const l of String(line).split('\n').filter(Boolean)) this.sent.push(JSON.parse(l)); }
  }
  const sandbox = {
    console, Promise, Intl, URL, JSON, Math, Object, Array, Map, Set, String, Number, Error, TypeError,
    setTimeout, clearTimeout, setInterval, clearInterval, queueMicrotask,
    location: { protocol: 'http:', host: '127.0.0.1:5', origin: 'http://127.0.0.1:5', pathname: '/', search: '', hash: '', href: 'http://127.0.0.1:5/' },
    history: { state: null, pushState() {}, replaceState() {} },
    WebSocket: FakeSocket,
    fetch: async () => ({ ok: true, status: 200, json: async () => ({}), text: async () => '' }),
    customElements: {
      get: (t) => (t === TAG && defined ? function () {} : undefined),
      whenDefined: (t) => (t === TAG ? definedPromise : new Promise(() => {})),
    },
    document: {
      dir: 'ltr',
      get readyState() { return readyState; },
      visibilityState: 'visible',
      addEventListener() {},
      removeEventListener() {},
      getElementById: (id) => (id === 'mount' ? mount : null),
      createElement(t) {
        const el = { localName: t, style: {}, attributes: {}, setAttribute() {}, remove() {}, getBoundingClientRect: () => ({ height: 40, width: 150 }) };
        if (t === TAG) plainCard(el);
        return el;
      },
    },
    addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
    removeEventListener() {},
    vitroWatchFrontend: () => () => {},
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(DURATION, sandbox, { filename: 'format-duration.js' });
  vm.runInContext(SOURCE, sandbox, { filename: 'island-module.js' });
  // At 4.3 s the slow script finishes downloading and defines the element: no cardError should have fired.
  await tick(4300);
  assert.equal(sockets.flatMap((s) => s.sent).filter((m) => m.type === 'cardError').length, 0,
    'slow bundle still downloading must not flash cardError at 4 s');
  readyState = 'complete';
  define();
  for (const fn of listeners.load || []) fn();
  await settle();
  assert.equal(sockets.flatMap((s) => s.sent).filter((m) => m.type === 'cardError').length, 0);
  assert.ok(page);
});
