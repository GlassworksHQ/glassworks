/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
/* global vitroWatchFrontend, vitroFrontendOwner, vitroOverflowGiven */

// The island server's capability: the proxy and the bridge answer only under it (or a request this page's address is
// the Referer of). The page's address, kept: a card's history.pushState must not take it away (see wireEvents).
const VITRO_BASE = __VITRO_FILL_baseJson__;
const VITRO_PATH = location.pathname;
const VITRO_SEARCH = location.search;
const VITRO_PAGE = VITRO_PATH + VITRO_SEARCH;
const VITRO_POPUP_HASHES = new Set(JSON.parse("__VITRO_FILL_popUpHashesText__").map(vitroDecodePercent));
// A path on Home Assistant, as a card means it: this page's own addresses without the capability.
function vitroHaPath(p) {
  return VITRO_BASE && typeof p === 'string' && (p === VITRO_BASE || p.startsWith(VITRO_BASE + '/')) ? (p.slice(VITRO_BASE.length) || '/') : p;
}
const VITRO_ISLAND_PATH = vitroHaPath(VITRO_PATH);
// Rewrites an absolute URL on this island's own loopback origin (e.g. from hass.hassUrl) to its HA path without the
// capability prefix, and turns this island page's own path (e.g. location.pathname + '#lights' or '?edit=1') into
// just its query and fragment before the accidental-leak check (#3506). Other URLs pass through unchanged.
function vitroStripIslandOrigin(raw) {
  if (typeof raw !== 'string') return raw;
  let s = raw.trim();
  const o = location.origin;
  if (o && s.toLowerCase().startsWith(o.toLowerCase())) {
    const rest = s.slice(o.length);
    if (!rest) return '/';
    if (rest[0] === '/' || rest[0] === '?' || rest[0] === '#') {
      s = rest[0] === '/' ? rest : '/' + rest;
    }
  }
  s = vitroHaPath(s);
  if (VITRO_ISLAND_PATH && s.startsWith(VITRO_ISLAND_PATH)) {
    const tail = s.slice(VITRO_ISLAND_PATH.length);
    if (!tail || tail[0] === '?' || tail[0] === '#') {
      return VITRO_SEARCH && tail.startsWith(VITRO_SEARCH) && (!tail[VITRO_SEARCH.length] || tail[VITRO_SEARCH.length] === '#')
        ? tail.slice(VITRO_SEARCH.length)
        : tail;
    }
  }
  return s;
}
function vitroDecodePercent(s) {
  return String(s).replace(/(?:%[0-9a-fA-F][0-9a-fA-F])+/g, (m) => {
    try { return decodeURIComponent(m); } catch (e) { return m; }
  });
}
function vitroContainsHost(text, host) {
  let idx = text.indexOf(host);
  while (idx >= 0) {
    const ch = text[idx + host.length] || '';
    if (!/[a-z0-9.-]/.test(ch)) return true;
    idx = text.indexOf(host, idx + 1);
  }
  return false;
}
// Stops accidental leaks of the island loopback host, internal __vitro/ path, or capability token (raw or
// percent-encoded) into navigation targets (#3506). Not a security boundary: cards run in the same page.
function vitroLeaksIsland(raw) {
  if (typeof raw !== 'string') return false;
  const s = raw.trim();
  if (!s) return false;
  const d1 = vitroDecodePercent(s);
  const d2 = vitroDecodePercent(d1);
  const host = String(location.host || '').toLowerCase();
  const cap = VITRO_BASE ? VITRO_BASE.slice(1).toLowerCase() : '';
  for (const f of [s.toLowerCase(), d1.toLowerCase(), d2.toLowerCase()]) {
    if (f.includes('__vitro/')) return true;
    if (host && vitroContainsHost(f, host)) return true;
    if (cap && f.includes(cap)) return true;
  }
  return false;
}
const rawStates = {};
let splitDuration = "__VITRO_FILL_splitDuration__" === "true";
let haConfig = __VITRO_FILL_haCfgJson__;
const haUser = __VITRO_FILL_haUserJson__;
const haLocale = __VITRO_FILL_haLocaleJson__;
let accessToken = __VITRO_FILL_tokenJson__;
const wsPending = new Map();
// A dialog can close without a reply when a page is kept for reuse. Bound the callbacks it can retain.
const pendingDomActions = new Map();
const MAX_PENDING_DOM_ACTIONS = 4;
// Lines waiting for the bridge: { line, id } (id: the call's, when it is one).
const outQueue = [];
// A call that can't go out within this long is rejected and leaves the queue: never sent much later, when the
// user may no longer expect it.
const QUEUED_CALL_MS = 5000;
let wsId = 1;
let sock = null;
let bridgeOpened = false;

function sendBridge(obj, id) {
  const line = JSON.stringify(obj) + '\n';
  if (sock && sock.readyState === WebSocket.OPEN) { sock.send(line); return true; }
  outQueue.push({ line, id });
  return false;
}

// True once the card walked hass.states: the island follows every entity, so no single lookup needs a watch.
let walksAll = false;
// The entities this page asked the bridge to follow: each once per bridge (a card reads its entities on every render,
// and every read used to send a line). Forgotten when the bridge closes, so the next bridge hears each again as the
// card next reads it (a line written to a bridge the panel never read is lost with it).
const watchedSent = new Set();
// The page holds only the states of its card's entities (the panel seeds those it can tell from the card's config):
// a card that reads another gets it as undefined this render, and the panel's answer to its `watch` (a patch) draws it
// again. When each such miss was asked, until the answer comes: a card that throws on it meanwhile isn't broken yet
// (vitroOnCardThrow).
const missedAt = new Map();
function vitroAskEntity(target, prop) {
  if (walksAll || typeof prop !== 'string' || !prop.includes('.') || watchedSent.has(prop)) return;
  watchedSent.add(prop);
  if (!Object.prototype.hasOwnProperty.call(target, prop)) missedAt.set(prop, Date.now());
  sendBridge({ type: 'watch', entity_id: prop });
}
const statesHandler = {
  get(target, prop) {
    vitroAskEntity(target, prop);
    return target[prop];
  },
  // `id in hass.states` and hasOwnProperty: a lookup by id too, which an entity the page doesn't hold yet answers false.
  has(target, prop) {
    vitroAskEntity(target, prop);
    return prop in target;
  },
  getOwnPropertyDescriptor(target, prop) {
    vitroAskEntity(target, prop);
    return Reflect.getOwnPropertyDescriptor(target, prop);
  },
  // Object.keys/values/entries, for…in, spreads: HA's frontend hands a card every state, so a card that walks them
  // asks (once) for all of them. Cards that only look entities up by id never pay for that.
  ownKeys(target) {
    if (!walksAll) {
      walksAll = true;
      // Asked once, and again on every bridge as it opens (vitroReannounce).
      sendIfOpen({ type: 'watchAll' });
    }
    return Reflect.ownKeys(target);
  },
};
// HA's frontend hands a card a new `states` object whenever a state changes, an unchanged entity keeping its own
// object: cards compare oldHass.states[id] with hass.states[id] to skip renders (HA's hasConfigOrEntityChanged).
// One proxy over the live map made every old hass read the new states, so such a card never saw a change, and one
// that first rendered before the bridge's snapshot stayed blank (#885). Each change gets a copy of its own: of the
// card's entities only, unless it walks them all.
let statesView = null;
// Whether a snapshot's [next] is the state the page holds as [was]: then the card keeps its object (a re-seed, or the
// whole store a walking card asked for, changes nothing it already had). HA's last_updated moves with any change of
// state or attributes; the JSON is compared too, so nothing the panel sent is ever hidden.
function vitroSameState(was, next) {
  return !!was && !!next && was.last_updated === next.last_updated && was.state === next.state &&
    JSON.stringify(was) === JSON.stringify(next);
}
function currentStates() {
  if (!statesView) statesView = new Proxy(Object.assign({}, rawStates), statesHandler);
  return statesView;
}

// hass.entities, devices, areas and floors, as HA's frontend has them: asked for (once) when a card first reads one.
const registries = { entities: {}, devices: {}, areas: {}, floors: {} };
let registriesAsked = false;

function askRegistries() {
  if (registriesAsked) return;
  registriesAsked = true;
  // Asked once, and again on every bridge as it opens (vitroReannounce).
  sendIfOpen({ type: 'registries' });
}
// True once the registries came: before that, names are HA's own "without context" ones (the friendly name).
let registriesIn = false;

// HA's formatEntityName (common/entity/compute_entity_name_display.ts, frontend 20261125.1): an entity's name made of
// its own name, its device's, its parent device's, its area's and its floor's, from the registries, as a card's `name`
// config asks (a string, one item or a list of { type } / { type: 'text', text } items). Mushroom 5.3 names every
// entity with it on HA 2026.4 and later.
const VITRO_DEFAULT_NAME = ['parent_device', 'device', 'entity'];
function vitroStateName(s) {
  const a = (s && s.attributes) || {};
  const id = String((s && s.entity_id) || '');
  return a.friendly_name === undefined ? id.slice(id.indexOf('.') + 1).replace(/_/g, ' ') : String(a.friendly_name == null ? '' : a.friendly_name);
}
function vitroTrimmed(v) { return v == null ? undefined : String(v).trim(); }
function vitroNameParts(stateObj, followContext) {
  const entry = registries.entities[stateObj.entity_id];
  if (!entry) return { entity: vitroStateName(stateObj) };
  const devices = registries.devices;
  const device = entry.device_id ? devices[entry.device_id] : undefined;
  const parent = device && device.parent_device_id ? devices[device.parent_device_id] : undefined;
  // A child device without an area of its own is in its parent's.
  const deviceArea = device ? (device.area_id || (parent ? parent.area_id : undefined)) : undefined;
  const area = (entry.area_id || deviceArea) ? registries.areas[entry.area_id || deviceArea] : undefined;
  const floor = area && area.floor_id ? registries.floors[area.floor_id] : undefined;
  const entityName = (entry.name != null ? entry.name : (entry.original_name != null ? String(entry.original_name) : undefined)) || undefined;
  const deviceName = (d) => vitroTrimmed(d.name_by_user || d.name);
  // As HA's backend: an owner adds its name only while the next_name_part links reach it; an entity with no name of
  // its own is named after its device.
  const nameDevice = !followContext || entry.next_name_part === 'device' || !entityName ? device : null;
  const nameParent = !followContext || (entry.next_name_part === 'device' && device && device.next_name_part === 'parent_device') ? parent : null;
  return {
    entity: entityName,
    device: nameDevice ? deviceName(nameDevice) : undefined,
    parent_device: nameParent ? deviceName(nameParent) : undefined,
    area: area ? vitroTrimmed(area.name) : undefined,
    floor: floor ? vitroTrimmed(floor.name) : undefined,
  };
}
function vitroFormatEntityName(stateObj, name, options) {
  if (typeof name === 'string') return name;
  const separator = options && options.separator != null ? options.separator : ' ';
  const items = name == null ? null : (Array.isArray(name) ? name : [name]);
  if (items && items.every((n) => n && n.type === 'text')) return items.map((n) => n.text).join(separator);
  // HA's formatter before its registry-aware one is in (computeEntityNameDisplayWithoutContext): the friendly name.
  askRegistries();
  if (!registriesIn || !stateObj) return stateObj ? vitroStateName(stateObj) : '';
  if (!items) {
    const parts = vitroNameParts(stateObj, true);
    return VITRO_DEFAULT_NAME.map((t) => parts[t]).filter((n) => n).join(separator) || vitroStateName(stateObj);
  }
  const parts = vitroNameParts(stateObj, false);
  const useDevice = !parts.entity && !items.some((i) => i && i.type === 'device');
  return items.map((i) => (i && i.type === 'text' ? i.text : parts[i && i.type === 'entity' && useDevice ? 'device' : (i && i.type)]))
    .filter((n) => n).join(separator);
}

function vitroTitle(s) {
  const t = String(s == null ? '' : s).replace(/_/g, ' ');
  return t ? t.charAt(0).toUpperCase() + t.slice(1) : t;
}

// HA's strings: its UI strings in the user's language and the backend's the panel has read (IslandStrings), fetched
// before the card is made. loadBackendTranslation adds to them. A key that isn't there is a miss.
let haStrings = {};
const stringsReady = fetch(__VITRO_FILL_stringsJson__).then((r) => (r.ok ? r.json() : {})).then((got) => {
  if (!got || typeof got !== 'object') return;
  // What loadBackendTranslation brought meanwhile stays.
  haStrings = Object.assign({}, got, haStrings);
  if (cardEl) stringsChanged();
}).catch(() => {});

function vitroNumber(n) {
  try { return new Intl.NumberFormat(haLocale.language).format(n); } catch (e) { return String(n); }
}
const vitroPluralRules = {};
function vitroPluralCategory(n, ordinal) {
  const key = haLocale.language + (ordinal ? ':o' : '');
  try {
    const rules = vitroPluralRules[key] || (vitroPluralRules[key] = new Intl.PluralRules(haLocale.language, { type: ordinal ? 'ordinal' : 'cardinal' }));
    return rules.select(n);
  } catch (e) {
    return n === 1 ? 'one' : 'other';
  }
}
// The end of the {…} block that opens at [start], or -1.
// ICU's quoting: an apostrophe before { } # or | starts literal text up to the next lone apostrophe ('' inside is
// one apostrophe). The index of that closing apostrophe, or -1 when [i] starts no quote.
function vitroQuoteEnd(p, i) {
  if (p[i] !== "'" || !'{}#|'.includes(p[i + 1] || '')) return -1;
  for (let j = i + 1; j < p.length; j++) {
    if (p[j] !== "'") continue;
    if (p[j + 1] === "'") { j++; continue; }
    return j;
  }
  return p.length;
}
function vitroBlockEnd(p, start) {
  let depth = 0;
  for (let j = start; j < p.length; j++) {
    // '' is one apostrophe, never the start of a quote.
    if (p[j] === "'" && p[j + 1] === "'") { j++; continue; }
    const q = vitroQuoteEnd(p, j);
    if (q >= 0) { j = q; continue; }
    if (p[j] === '{') depth++;
    else if (p[j] === '}' && --depth === 0) return j;
  }
  return -1;
}
// A plural branch's own # (the number): not a quoted one, and not one inside a nested argument (a nested plural
// puts its own count there).
function vitroPound(branch, n) {
  let out = '';
  let depth = 0;
  for (let j = 0; j < branch.length; j++) {
    if (branch[j] === "'" && branch[j + 1] === "'") { out += "''"; j++; continue; }
    const q = vitroQuoteEnd(branch, j);
    if (q >= 0) { out += branch.slice(j, q + 1); j = q; continue; }
    const c = branch[j];
    if (c === '{') depth++;
    else if (c === '}') depth--;
    out += c === '#' && depth === 0 ? n : c;
  }
  return out;
}
// A plural or select block's options ("offset:1 =0 {…} one {…} other {…}").
function vitroMessageOptions(s) {
  const map = {};
  let offset = 0;
  let i = 0;
  while (i < s.length) {
    while (i < s.length && /\s/.test(s[i])) i++;
    if (i >= s.length) break;
    let j = i;
    while (j < s.length && !/[\s{]/.test(s[j])) j++;
    const key = s.slice(i, j);
    if (key.startsWith('offset:')) { offset = Number(key.slice(7)) || 0; i = j; continue; }
    while (j < s.length && /\s/.test(s[j])) j++;
    if (s[j] !== '{') break;
    const end = vitroBlockEnd(s, j);
    if (end < 0) break;
    map[key] = s.slice(j + 1, end);
    i = end + 1;
  }
  return { offset, map };
}
function vitroMessageArg(body, values) {
  const comma = body.indexOf(',');
  const name = (comma < 0 ? body : body.slice(0, comma)).trim();
  const has = Object.prototype.hasOwnProperty.call(values, name);
  const v = values[name];
  if (comma < 0) return has ? (typeof v === 'number' ? vitroNumber(v) : String(v)) : '{' + body + '}';
  const rest = body.slice(comma + 1);
  const comma2 = rest.indexOf(',');
  const kind = (comma2 < 0 ? rest : rest.slice(0, comma2)).trim();
  const opts = comma2 < 0 ? '' : rest.slice(comma2 + 1);
  if (kind === 'plural' || kind === 'selectordinal') {
    const n = Number(v);
    const { offset, map } = vitroMessageOptions(opts);
    let branch = map['=' + n];
    if (branch === undefined) branch = map[vitroPluralCategory(n - offset, kind === 'selectordinal')];
    if (branch === undefined) branch = map.other;
    return branch === undefined ? '' : vitroFormatMessage(vitroPound(branch, vitroNumber(n - offset)), values);
  }
  if (kind === 'select') {
    const { map } = vitroMessageOptions(opts);
    const branch = map[String(v)] !== undefined ? map[String(v)] : map.other;
    return branch === undefined ? '' : vitroFormatMessage(branch, values);
  }
  if (kind === 'number') return has ? vitroNumber(Number(v)) : '';
  return has ? String(v) : '';
}
// HA's message format (ICU, as its intl-messageformat reads it): {name}, {n, plural, =0 {…} one {…} other {…}} with
// #, {x, select, a {…} other {…}}, and '' for a quote. A value the call doesn't give stays as {name}.
function vitroFormatMessage(pattern, values) {
  let out = '';
  let i = 0;
  while (i < pattern.length) {
    const c = pattern[i];
    if (c === "'" && pattern[i + 1] === "'") { out += "'"; i += 2; continue; }
    const q = vitroQuoteEnd(pattern, i);
    if (q >= 0) { out += pattern.slice(i + 1, q).replace(/''/g, "'"); i = q + 1; continue; }
    if (c !== '{') { out += c; i++; continue; }
    const end = vitroBlockEnd(pattern, i);
    if (end < 0) { out += pattern.slice(i); break; }
    out += vitroMessageArg(pattern.slice(i + 1, end), values);
    i = end + 1;
  }
  return out;
}

// HA's localize: the string for [key] with its placeholders filled, "" for a key it doesn't have (so a card's
// `localize(key) || fallback` reaches its fallback). Placeholders come as one { name: value } object or as
// ('name', value, …) pairs.
function vitroLocalize(key, ...args) {
  if (!key) return '';
  const raw = haStrings[String(key)];
  if (typeof raw !== 'string') return '';
  const values = {};
  if (args.length === 1 && args[0] && typeof args[0] === 'object') Object.assign(values, args[0]);
  else for (let i = 0; i + 1 < args.length; i += 2) values[args[i]] = args[i + 1];
  if (raw.indexOf('{') < 0 && raw.indexOf("'") < 0) return raw;
  try { return vitroFormatMessage(raw, values); } catch (e) { return raw; }
}
// A new function whenever the strings change, as HA's is: a card that compares localize sees the change.
function makeLocalize() { return (key, ...args) => vitroLocalize(key, ...args); }

// HA's numberFormatToLocale, formatNumber and blankBeforeUnit (common/number/format_number.ts), on this page's Intl.
function vitroNumberLocale(l) {
  switch (l.number_format) {
    case 'comma_decimal': return ['en-US', 'en'];
    case 'decimal_comma': return ['de', 'es', 'it'];
    case 'space_comma': return ['fr', 'sv', 'cs'];
    case 'quote_decimal': return ['de-CH'];
    case 'system': return undefined;
    default: return l.language;
  }
}
function vitroFormatNumber(num, l, options) {
  l = l || haLocale;
  const o = Object.assign({ maximumFractionDigits: 2 }, options || {});
  if (typeof num === 'string' && (!options || (options.minimumFractionDigits === undefined && options.maximumFractionDigits === undefined))) {
    const digits = num.indexOf('.') > -1 ? num.split('.')[1].length : 0;
    o.minimumFractionDigits = digits;
    o.maximumFractionDigits = digits;
  }
  if (l.number_format !== 'none' && !Number.isNaN(Number(num))) return new Intl.NumberFormat(vitroNumberLocale(l), o).format(Number(num));
  if (!Number.isNaN(Number(num)) && num !== '' && l.number_format === 'none') {
    return new Intl.NumberFormat('en-US', Object.assign(o, { useGrouping: false })).format(Number(num));
  }
  return typeof num === 'string' ? num : String(num);
}
function vitroBlankBeforeUnit(unit, l) {
  if (unit === '°') return '';
  if (unit === '%') return ['cs', 'de', 'fi', 'fr', 'sk', 'sv'].includes((l || haLocale).language) ? '\u00A0' : '';
  return '\u00A0';
}

// HA's translated label for [state] of [stateObj] (the integration's, the device class's, the domain's), or "".
function vitroStateLabel(stateObj, state) {
  if (state === 'unavailable' || state === 'unknown') return vitroLocalize('state.default.' + state);
  const id = stateObj && stateObj.entity_id ? String(stateObj.entity_id) : '';
  const domain = id.split('.')[0];
  if (!domain) return '';
  // The integration's label needs the entity registry: asked for once (HA's frontend always has it), the domain's
  // label serving until it's here.
  askRegistries();
  const entry = registries.entities[id];
  const dc = stateObj.attributes ? stateObj.attributes.device_class : undefined;
  return (entry && entry.platform && entry.translation_key
      ? vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state.' + state) : '') ||
    (dc ? vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state.' + state) : '') ||
    vitroLocalize('component.' + domain + '.entity_component._.state.' + state);
}

// HA's computeStateDisplay and computeStateToParts (common/entity/compute_state_display.ts, frontend 20261125.1):
// numbers in the user's format with the registry's display precision and the translated unit, money in its
// currency, dates, times and timestamps in the user's language and time zone, then HA's translated state, then the
// state as it is. A duration in minutes, hours or days reads as one ("1h 30m"), through format-duration.js.
const VITRO_NUMBER_DOMAINS = ['counter', 'input_number', 'number'];
const VITRO_DATE_TIME_DOMAINS = new Set(['date', 'input_datetime', 'time']);
const VITRO_TIMESTAMP_DOMAINS = new Set(['ai_task', 'button', 'conversation', 'event', 'image', 'infrared', 'input_button',
  'notify', 'radio_frequency', 'scene', 'stt', 'tag', 'tts', 'wake_word', 'datetime']);
const VITRO_TIMESTAMP_CLASSES = ['timestamp', 'uptime'];
// data/sensor_entity_constants.ts: SensorDeviceClass less its non-numeric classes.
const VITRO_NUMERIC_SENSOR_CLASSES = new Set(['absolute_humidity', 'apparent_power', 'aqi', 'area', 'atmospheric_pressure',
  'battery', 'blood_glucose_concentration', 'carbon_dioxide', 'carbon_monoxide', 'conductivity', 'current', 'data_rate',
  'data_size', 'distance', 'duration', 'energy', 'energy_distance', 'energy_storage', 'frequency', 'gas', 'humidity',
  'illuminance', 'irradiance', 'moisture', 'monetary', 'nitrogen_dioxide', 'nitrogen_monoxide', 'nitrous_oxide', 'ozone',
  'ph', 'pm1', 'pm10', 'pm25', 'pm4', 'power', 'power_factor', 'precipitation', 'precipitation_intensity', 'pressure',
  'radon', 'reactive_energy', 'reactive_power', 'signal_strength', 'sound_pressure', 'speed', 'sulphur_dioxide',
  'temperature', 'temperature_delta', 'volatile_organic_compounds', 'volatile_organic_compounds_parts', 'voltage',
  'volume', 'volume_flow_rate', 'volume_storage', 'water', 'weight', 'wind_direction', 'wind_speed']);
const VITRO_MONETARY_PARTS = { integer: 'value', group: 'value', decimal: 'value', fraction: 'value', minusSign: 'value',
  plusSign: 'value', literal: 'literal', currency: 'unit' };

// HA's getNumberFormatOptions: the registry's display precision, or no decimals for a whole state with a whole step.
function vitroNumberOptions(state, attributes, entry) {
  const precision = entry ? entry.display_precision : undefined;
  if (precision !== undefined && precision !== null) return { maximumFractionDigits: precision, minimumFractionDigits: precision };
  if (Number.isInteger(Number(attributes && attributes.step)) && Number.isInteger(Number(state))) return { maximumFractionDigits: 0 };
  return undefined;
}
// HA's formatNumberToParts (common/number/format_number.ts).
function vitroNumberParts(num, options) {
  const l = haLocale;
  const o = Object.assign({ maximumFractionDigits: 2 }, options || {});
  if (typeof num === 'string' && (!options || (options.minimumFractionDigits === undefined && options.maximumFractionDigits === undefined))) {
    const digits = num.indexOf('.') > -1 ? num.split('.')[1].length : 0;
    o.minimumFractionDigits = digits;
    o.maximumFractionDigits = digits;
  }
  if (l.number_format !== 'none' && !Number.isNaN(Number(num))) return new Intl.NumberFormat(vitroNumberLocale(l), o).formatToParts(Number(num));
  if (!Number.isNaN(Number(num)) && num !== '' && l.number_format === 'none') {
    return new Intl.NumberFormat('en-US', Object.assign(o, { useGrouping: false })).formatToParts(Number(num));
  }
  return [{ type: 'literal', value: num }];
}
// HA's useAmPm and resolveTimeZone (common/datetime), and its formatDateTime, formatDate and formatTime.
function vitroAmPm(l) {
  if (l.time_format === 'language' || l.time_format === 'system') {
    const test = new Date('January 1, 2023 22:00:00').toLocaleString(l.time_format === 'language' ? l.language : undefined);
    return test.includes('10');
  }
  return l.time_format === '12';
}
function vitroTimeZone(l) {
  let local;
  try { local = Intl.DateTimeFormat().resolvedOptions().timeZone; } catch (e) {}
  return l.time_zone === 'local' && local ? local : ((haConfig && haConfig.time_zone) || local || 'UTC');
}
function vitroDateFormat(l, kind) {
  const amPm = vitroAmPm(l);
  const date = { year: 'numeric', month: 'long', day: 'numeric' };
  const time = { hour: kind === 'time' ? 'numeric' : (amPm ? 'numeric' : '2-digit'), minute: '2-digit', hourCycle: amPm ? 'h12' : 'h23' };
  const o = kind === 'date' ? date : kind === 'time' ? time : Object.assign({}, date, time);
  return new Intl.DateTimeFormat(l.language, Object.assign(o, { timeZone: vitroTimeZone(l) }));
}

function vitroStateParts(stateObj, state) {
  const s = state !== undefined && state !== null ? state : (stateObj ? stateObj.state : '');
  const str = String(s == null ? '' : s);
  // HA's words for it, or the state in words when the page has no strings for it (never an empty state).
  if (str === 'unknown' || str === 'unavailable') return [{ type: 'value', value: vitroLocalize('state.default.' + str) || vitroTitle(str) }];
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  const attributes = (stateObj && stateObj.attributes) || {};
  // The registry's display precision and translated unit: asked for once, as for the state's label.
  askRegistries();
  const entry = registries.entities[id];
  if (attributes.unit_of_measurement || attributes.state_class || VITRO_NUMBER_DOMAINS.includes(domain) ||
      (domain === 'sensor' && VITRO_NUMERIC_SENSOR_CLASSES.has(attributes.device_class))) {
    // A duration in minutes, hours or days at the entity's display precision; one DurationFormat refuses falls
    // through to the number with its unit (format-duration.js).
    if (attributes.device_class === 'duration' && attributes.unit_of_measurement && VITRO_DURATION_UNITS.includes(attributes.unit_of_measurement)) {
      try {
        return [{ type: 'value', value: globalThis.vitroFormatDuration(haLocale, str, attributes.unit_of_measurement,
          entry ? entry.display_precision : undefined, undefined, splitDuration) }];
      } catch (e) {}
    }
    const options = vitroNumberOptions(str, attributes, entry);
    if (attributes.device_class === 'monetary') {
      let parts = [];
      try {
        parts = vitroNumberParts(str, Object.assign({ style: 'currency', currency: attributes.unit_of_measurement, minimumFractionDigits: 2 }, options || {}));
      } catch (e) {}
      if (parts.length) {
        const out = [];
        for (const part of parts) {
          const type = VITRO_MONETARY_PARTS[part.type];
          if (!type) continue;
          const last = out[out.length - 1];
          if (type === 'value' && last && last.type === 'value') last.value += part.value;
          else out.push({ type, value: part.value });
        }
        return out;
      }
    }
    const value = vitroNumberParts(str, options).map((p) => p.value).join('');
    const unit = (entry && entry.translation_key &&
      vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.unit_of_measurement')) ||
      attributes.unit_of_measurement;
    if (unit) return [{ type: 'value', value }, { type: 'literal', value: vitroBlankBeforeUnit(unit) }, { type: 'unit', value: unit }];
    return [{ type: 'value', value }];
  }
  if (VITRO_DATE_TIME_DOMAINS.has(domain)) {
    // Time-zone agnostic: in the browser's own zone, as HA has them.
    const l = Object.assign({}, haLocale, { time_zone: 'local' });
    try {
      const c = str.split(' ');
      if (c.length === 2) return [{ type: 'value', value: vitroDateFormat(l, 'dateTime').format(new Date(c.join('T'))) }];
      if (c.length === 1 && str.includes('-')) return [{ type: 'value', value: vitroDateFormat(l, 'date').format(new Date(str + 'T00:00')) }];
      if (c.length === 1 && str.includes(':')) {
        const today = new Date().toISOString().split('T')[0];
        return [{ type: 'value', value: vitroDateFormat(l, 'time').format(new Date(today + 'T' + str)) }];
      }
      return [{ type: 'value', value: str }];
    } catch (e) {
      return [{ type: 'value', value: str }];
    }
  }
  if (VITRO_TIMESTAMP_DOMAINS.has(domain) || (domain === 'sensor' && VITRO_TIMESTAMP_CLASSES.includes(attributes.device_class))) {
    try {
      return [{ type: 'value', value: vitroDateFormat(haLocale, 'dateTime').format(new Date(str)) }];
    } catch (e) {
      return [{ type: 'value', value: str }];
    }
  }
  // HA's last resort is the state as it is: for a domain whose labels HA's frontend has and this one has too (a state
  // they don't name). The page has only the domains the panel read; for another, HA would have its label, which is
  // most often the state in words ("Not home" for not_home).
  return [{ type: 'value', value: vitroStateLabel(stateObj, str) || (vitroHasDomainLabels(domain) ? str : vitroTitle(str)) }];
}

// The domains whose state labels (component.<domain>.entity_component.…) the page's strings hold, made again when they
// change.
let vitroLabelDomains = null;
let vitroLabelDomainsOf = null;
function vitroHasDomainLabels(domain) {
  if (vitroLabelDomainsOf !== haStrings) {
    vitroLabelDomainsOf = haStrings;
    vitroLabelDomains = new Set();
    for (const k of Object.keys(haStrings)) {
      const m = /^component\.([a-z0-9_]+)\.entity_component\./.exec(k);
      if (m) vitroLabelDomains.add(m[1]);
    }
  }
  return vitroLabelDomains.has(domain);
}

function vitroFormatState(stateObj, state) {
  return vitroStateParts(stateObj, state).map((p) => p.value).join('');
}

// HA's attribute formatters (common/entity/compute_attribute_display.ts and data/entity/entity_attributes.ts,
// frontend 20261028.5): numbers with HA's per-domain units and formatters, temperatures in the config's unit, and
// values and names in HA's translations. Dates are left as HA's translations or the value (a later port).
const VITRO_ATTRIBUTE_UNITS = {
  climate: { humidity: '%', current_humidity: '%', target_humidity_low: '%', target_humidity_high: '%', target_humidity_step: '%', min_humidity: '%', max_humidity: '%' },
  cover: { current_position: '%', current_tilt_position: '%' },
  fan: { percentage: '%' },
  humidifier: { humidity: '%', current_humidity: '%', min_humidity: '%', max_humidity: '%', target_humidity_step: '%' },
  light: { color_temp: 'mired', max_mireds: 'mired', min_mireds: 'mired', color_temp_kelvin: 'K', min_color_temp_kelvin: 'K', max_color_temp_kelvin: 'K', brightness: '%' },
  sun: { azimuth: '°', elevation: '°' },
  valve: { current_position: '%' },
  sensor: { battery_level: '%' },
  media_player: { volume_level: '%' },
};
const VITRO_ATTRIBUTE_FORMATTERS = {
  light: { brightness: (v) => Math.round((v / 255) * 100).toString() },
  media_player: { volume_level: (v) => Math.round(v * 100).toString() },
  input_datetime: { year: (v) => v.toString() },
};
const VITRO_TEMPERATURE_ATTRIBUTES = new Set(['temperature', 'current_temperature', 'target_temperature', 'target_temp_temp',
  'target_temp_high', 'target_temp_low', 'target_temp_step', 'min_temp', 'max_temp']);
function vitroWeatherUnit(stateObj, attr) {
  const a = stateObj.attributes || {};
  const units = (haConfig && haConfig.unit_system) || {};
  const length = units.length || '';
  switch (attr) {
    case 'visibility': return a.visibility_unit || length;
    case 'precipitation': return a.precipitation_unit || (length === 'km' ? 'mm' : 'in');
    case 'pressure': return a.pressure_unit || (length === 'km' ? 'hPa' : 'inHg');
    case 'apparent_temperature': case 'dew_point': case 'temperature': case 'templow': return a.temperature_unit || units.temperature;
    case 'wind_gust_speed': case 'wind_speed': return a.wind_speed_unit || length + '/h';
    case 'cloud_coverage': case 'humidity': case 'precipitation_probability': return '%';
    default: return a[attr + '_unit'] || '';
  }
}
function vitroAttributeParts(stateObj, attr, value) {
  const v = value !== undefined ? value : (stateObj && stateObj.attributes ? stateObj.attributes[attr] : undefined);
  if (v === null || v === undefined) return [{ type: 'value', value: vitroLocalize('state.default.unknown') || 'Unknown' }];
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  if (attr === 'device_class' && typeof v === 'string') {
    const name = vitroLocalize('component.' + domain + '.entity_component.' + v + '.name');
    if (name) return [{ type: 'value', value: name }];
  }
  if (typeof v === 'number') {
    const formatter = VITRO_ATTRIBUTE_FORMATTERS[domain] && VITRO_ATTRIBUTE_FORMATTERS[domain][attr];
    const shown = formatter ? formatter(v) : vitroFormatNumber(v);
    let unit = VITRO_ATTRIBUTE_UNITS[domain] && VITRO_ATTRIBUTE_UNITS[domain][attr];
    if (domain === 'weather') unit = vitroWeatherUnit(stateObj, attr);
    else if (VITRO_TEMPERATURE_ATTRIBUTES.has(attr)) unit = haConfig && haConfig.unit_system ? haConfig.unit_system.temperature : undefined;
    const parts = [{ type: 'value', value: shown }];
    if (unit) {
      const blank = vitroBlankBeforeUnit(unit);
      if (blank) parts.push({ type: 'literal', value: blank });
      parts.push({ type: 'unit', value: unit });
    }
    return parts;
  }
  if ((Array.isArray(v) && v.some((x) => x instanceof Object)) || (!Array.isArray(v) && v instanceof Object)) {
    return [{ type: 'value', value: JSON.stringify(v) }];
  }
  if (Array.isArray(v)) return [{ type: 'value', value: v.map((x) => vitroFormatAttribute(stateObj, attr, x)).join(', ') }];
  const entry = registries.entities[id];
  const dc = stateObj && stateObj.attributes ? stateObj.attributes.device_class : undefined;
  const shown = (entry && entry.translation_key && vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state_attributes.' + attr + '.state.' + v)) ||
    (dc && vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state_attributes.' + attr + '.state.' + v)) ||
    vitroLocalize('component.' + domain + '.entity_component._.state_attributes.' + attr + '.state.' + v) ||
    v;
  return [{ type: 'value', value: String(shown) }];
}
function vitroFormatAttribute(stateObj, attr, value) {
  return vitroAttributeParts(stateObj, attr, value).map((p) => p.value).join('');
}
function vitroAttributeName(stateObj, attr) {
  const id = String((stateObj && stateObj.entity_id) || '');
  const domain = id.split('.')[0];
  const entry = registries.entities[id];
  const dc = stateObj && stateObj.attributes ? stateObj.attributes.device_class : undefined;
  return (entry && entry.translation_key && vitroLocalize('component.' + entry.platform + '.entity.' + domain + '.' + entry.translation_key + '.state_attributes.' + attr + '.name')) ||
    (dc && vitroLocalize('component.' + domain + '.entity_component.' + dc + '.state_attributes.' + attr + '.name')) ||
    vitroLocalize('component.' + domain + '.entity_component._.state_attributes.' + attr + '.name') ||
    vitroLocalize('ui.components.attributes.names.' + attr) ||
    vitroTitle(String(attr).replace(/_/g, ' ').replace(/\bid\b/g, 'ID').replace(/\bip\b/g, 'IP').replace(/\bmac\b/g, 'MAC').replace(/\bgps\b/g, 'GPS'));
}

function vitroCallWS(msg) {
  const request = sendCallWS(msg);
  if (collecting && msg?.type === 'call_service') collecting.push(request.then(() => true, () => false));
  return request;
}
function sendCallWS(msg) {
  // Reads may wait for a new bridge. A service call could overtake a newer command from another card.
  if (msg?.type === 'call_service' && sock?.readyState !== WebSocket.OPEN) {
    return Promise.reject(new Error('Not connected'));
  }
  return new Promise((resolve, reject) => {
    const id = wsId++;
    const entry = { resolve, reject, sent: false };
    wsPending.set(id, entry);
    entry.sent = sendBridge({ type: 'callWs', id, msg: msg || {} }, id);
    if (!entry.sent) {
      setTimeout(() => {
        if (entry.sent || wsPending.get(id) !== entry) return;
        wsPending.delete(id);
        const at = outQueue.findIndex((q) => q.id === id);
        if (at >= 0) outQueue.splice(at, 1);
        reject(new Error('Not connected'));
      }, QUEUED_CALL_MS);
    }
  });
}

// Same-origin: the island server proxies /api/... to Home Assistant with the panel's Bearer token.
function vitroCallApiRaw(method, path, parameters, headers) {
  const init = { method: String(method || 'GET').toUpperCase(), headers: Object.assign({}, headers || {}) };
  if (parameters !== undefined && parameters !== null && init.method !== 'GET') {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(parameters);
  }
  return fetch(VITRO_BASE + '/api/' + String(path || '').replace(/^\/+/, ''), init);
}

async function vitroCallApi(method, path, parameters, headers) {
  const r = await vitroCallApiRaw(method, path, parameters, headers);
  let body = null;
  if (r.status !== 204 && r.status !== 205) {
    const ct = r.headers.get('content-type') || '';
    const text = await r.text();
    body = text;
    if (ct.includes('application/json') && text) { try { body = JSON.parse(text); } catch (e) {} }
  }
  if (!r.ok) throw { error: (body && body.message) || ('Request failed: ' + r.status), status_code: r.status, body };
  return body;
}

// Who listens for HA's themes_updated on this page (card-mod): told when the panel sends a new theme after the first.
const vitroThemeListeners = new Set();
let vitroThemeSeen = false;
// hass.connection, as HA's own client (home-assistant-js-websocket's Connection) gives it to cards: commands and
// subscriptions go over the bridge to the panel's one connection. A subscription the panel starts on HA's connection
// is followed by its id (sid); the bridge sends its events, and the page asks for each again on a new bridge.
let haConnected = true;
// The panel's HA connection the page last heard of (`conn`'s epoch), and whether a new bridge still has to ask for the
// page's subscriptions (it does at its first `conn`).
let connEpoch = null;
let replayOnConn = false;
// Counts the connection's changes: a reconnect's preCheck answers for that reconnect only.
let connGeneration = 0;
const connListeners = new Map();
const pageSubs = new Map();
let nextSid = 1;
function sendIfOpen(obj) {
  if (!sock || sock.readyState !== WebSocket.OPEN) return false;
  sock.send(JSON.stringify(obj) + '\n');
  return true;
}
// What the page says about its card only once, or once per change, as it holds now: the card's error (and whether its
// script may still come) or the script having come, the card breaking or needing HA's frontend, its getCardSize(), and
// what it asked for once (every entity, `watchAll`; the registries). A line the bridge wrote but the panel never read
// is lost when the panel closes the bridge (a hand-over to the next build of the card, a bridge that stopped reading, a
// failed ping), and nothing else would say it again. So each is kept as one value and sent only on an open bridge,
// never queued: every bridge hears them all once as it opens (vitroReannounce), with the card's grid answer and size
// measured again, as it hears the cover and the visibility. One value holds at a time: an error after the script came
// is the error alone. The panel's handlers for these are idempotent. The queue (outQueue) carries what isn't kept
// here: calls, which are never said again (HA may have run them), and a lookup's single-entity `watch`, which the
// card's next read of that entity asks again (watchedSent forgets what it asked when a bridge closes).
let vitroCardErrorSaid = null;
let vitroCardDefinedSaid = false;
let vitroBrokenSaid = null;
let vitroNeedsFrontendSaid = null;
let vitroCardSizeSaid = null;
let vitroMissingSaid = null;
let resizeAgain = null;
function vitroSay(obj) {
  switch (obj.type) {
    case 'cardError': vitroCardErrorSaid = obj; vitroCardDefinedSaid = false; break;
    // The script came: the error it waited behind is over, and the card is made.
    case 'cardDefined': vitroCardErrorSaid = null; vitroCardDefinedSaid = true; break;
    case 'cardBroken': vitroBrokenSaid = obj; break;
    case 'needsFrontend': vitroNeedsFrontendSaid = obj; break;
    case 'cardSize': vitroCardSizeSaid = obj; break;
    case 'scriptsMissing': vitroMissingSaid = obj; break;
    default: break;
  }
  sendIfOpen(obj);
}
function vitroReannounce() {
  sendIfOpen({ type: 'caps', icons: true });
  for (const said of [vitroCardErrorSaid, vitroCardDefinedSaid ? { type: 'cardDefined' } : null, vitroBrokenSaid, vitroNeedsFrontendSaid, vitroCardSizeSaid, vitroMissingSaid]) {
    if (said) sendIfOpen(said);
  }
  // What the card asked for once: the panel keeps it up for the card that holds the page now (a card that took it over
  // knew only what reached the card before it).
  if (walksAll) sendIfOpen({ type: 'watchAll' });
  if (registriesAsked) sendIfOpen({ type: 'registries' });
  // Its grid answer and its size, measured again: sent whether they changed or not.
  vitroGridSent = null;
  if (cardSettled && cardEl) vitroReportGrid(cardEl);
  if (resizeAgain) resizeAgain();
}
// The dashboard's script files this page couldn't load (island-shims.js notes them): the panel asks for them again, once
// for all its cards, and says which one is there now (`addScript`). The page adds that one again, as it was; the browser
// asks for a file that failed afresh (GeckoView 144 doesn't for a module: the panel opens a new page there). The ones that
// were added again and failed once more are named in `again` too: the panel starts no new tries for them.
// Files are told apart by their whole address (`script.src`). A file never runs twice in the page: one that has loaded, or that
// another script on the page is loading right now, isn't added.
const vitroScripts = window.vitroMissingScripts || { files: new Map(), loaded: new Set(), ended: new WeakSet() };
const vitroAddedAgain = new Set();
function vitroMissing() {
  const files = [...vitroScripts.files];
  return files.length
    ? { type: 'scriptsMissing', files: files.map(([, f]) => vitroHaPath(f.src)), again: files.filter(([url]) => vitroAddedAgain.has(url)).map(([, f]) => vitroHaPath(f.src)) }
    : null;
}
function vitroAddScript(file) {
  const [url, missing] = [...vitroScripts.files].find(([, f]) => vitroHaPath(f.src) === file) || [];
  if (!url) return;
  vitroScripts.files.delete(url);
  vitroAddedAgain.add(url);
  vitroMissingSaid = vitroMissing();
  if (vitroScripts.loaded.has(url) || [...(document.scripts || [])].some((s) => s.src === url && !vitroScripts.ended.has(s))) return;
  const script = document.createElement('script');
  if (missing.type) script.type = missing.type;
  script.setAttribute('src', missing.src);
  document.head.appendChild(script);
}
// None missing any more is said too, and kept: the panel may have lost its bridge just then, and would go on asking.
vitroScripts.changed = () => vitroSay(vitroMissing() || { type: 'scriptsMissing', files: [], again: [] });
vitroMissingSaid = vitroMissing();
function subscribeLine(sid, entry) { return { type: 'subscribe', sid, msg: entry.msg, resubscribe: entry.resubscribe }; }
async function vitroSubscribeMessage(callback, message, options) {
  if (options && typeof options.preCheck === 'function' && !(await options.preCheck())) throw new Error('Pre-check failed');
  const sid = nextSid++;
  const entry = {
    callback, msg: Object.assign({}, message || {}), resubscribe: !options || options.resubscribe !== false, acked: false,
    preCheck: options && typeof options.preCheck === 'function' ? options.preCheck : null,
  };
  await new Promise((resolve, reject) => {
    entry.resolve = resolve;
    entry.reject = reject;
    pageSubs.set(sid, entry);
    // Sent now, or when the bridge opens (it sends every subscription the page holds).
    sendIfOpen(subscribeLine(sid, entry));
  });
  return async () => {
    if (pageSubs.get(sid) !== entry) return;
    pageSubs.delete(sid);
    sendIfOpen({ type: 'unsubscribe', sid });
  };
}
function fireConn(type, data) {
  const list = connListeners.get(type);
  if (!list) return;
  for (const cb of Array.from(list)) {
    // A listener that throws is the card's error, as in HA's client: the others still run.
    try { cb(vitroConnection, data); } catch (e) { setTimeout(() => { throw e; }, 0); }
  }
}
const vitroConnection = {
  get haVersion() { return String((haConfig && haConfig.version) || ''); },
  get connected() { return haConnected; },
  subscribeMessage: vitroSubscribeMessage,
  subscribeEvents(callback, eventType) {
    // HA's themes_updated, which card-mod listens for on every page: heard here from the panel's theme messages, not
    // through one Home Assistant subscription per island page.
    if (eventType === 'themes_updated' && typeof callback === 'function') {
      vitroThemeListeners.add(callback);
      return Promise.resolve(() => { vitroThemeListeners.delete(callback); return Promise.resolve(); });
    }
    const msg = { type: 'subscribe_events' };
    if (eventType) msg.event_type = eventType;
    return vitroSubscribeMessage(callback, msg);
  },
  sendMessage(message) { vitroCallWS(message).catch(() => {}); },
  sendMessagePromise(message) { return vitroCallWS(message); },
  ping() { return vitroCallWS({ type: 'ping' }); },
  addEventListener(type, cb) {
    if (typeof cb !== 'function') return;
    if (!connListeners.has(type)) connListeners.set(type, new Set());
    connListeners.get(type).add(cb);
  },
  removeEventListener(type, cb) {
    const list = connListeners.get(type);
    if (list) list.delete(cb);
  },
  fireEvent(type, data) { fireConn(type, data); },
  // The panel's own connection: a card can't close, suspend or reconnect it.
  close() {},
  reconnect() {},
  suspend() {},
  suspendReconnectUntil() {},
};

// HA's loadBackendTranslation: frontend/get_translations for a category (and integrations), merged into the strings.
// Each request goes once; it resolves with localize, which changes when new strings came (the card gets a new hass).
const backendAsked = new Map();
function vitroLoadBackendTranslation(category, integrations, configFlow) {
  const list = integrations === undefined || integrations === null ? null
    : (Array.isArray(integrations) ? integrations : [integrations]).map(String).sort();
  const flow = configFlow === undefined ? '' : String(!!configFlow);
  const key = category + '|' + (list ? list.join(',') : '*') + '|' + flow;
  const all = backendAsked.get(category + '|*|' + flow);
  let p = backendAsked.get(key) || (list ? all : undefined);
  if (!p) {
    const msg = { type: 'frontend/get_translations', language: haLocale.language, category: String(category) };
    if (list) msg.integration = list;
    if (configFlow !== undefined) msg.config_flow = !!configFlow;
    p = vitroCallWS(msg).then((r) => {
      const res = r && r.resources;
      if (!res || typeof res !== 'object') return;
      // A new map when anything changed: a hass handed out earlier keeps the strings it had (hass.resources).
      const changes = Object.keys(res).filter((k) => typeof res[k] === 'string' && haStrings[k] !== res[k]);
      if (!changes.length) return;
      const next = Object.assign({}, haStrings);
      for (const k of changes) next[k] = res[k];
      haStrings = next;
      stringsChanged();
    }, () => { backendAsked.delete(key); });
    backendAsked.set(key, p);
  }
  // HA's never rejects for a card: a failed request leaves the strings as they were, and is asked again next time.
  return p.then(() => hassBase.localize, () => hassBase.localize);
}
function stringsChanged() {
  hassBase.localize = makeLocalize();
  if (cardEl) feedCard();
}

// hass.services, as HA's frontend has them: read (once) when a card first reads them, then again when an integration
// registers or removes one, and after a reconnect.
let haServices = {};
let servicesAsked = false;
let servicesTimer = null;
function loadServices() {
  vitroCallWS({ type: 'get_services' }).then((r) => {
    if (!r || typeof r !== 'object') return;
    haServices = r;
    if (cardEl) feedCard();
  }, () => {});
}
function askServices() {
  if (servicesAsked) return;
  servicesAsked = true;
  // The listeners first, then the list: a service registered in between is in one or the other. A listener HA
  // refuses still leaves the list read once.
  const later = () => { clearTimeout(servicesTimer); servicesTimer = setTimeout(loadServices, 500); };
  const listen = (type) => vitroConnection.subscribeEvents(later, type).catch(() => {});
  Promise.all([listen('service_registered'), listen('service_removed')]).then(loadServices, loadServices);
}

// hass.auth's refreshAccessToken: the page asks for the token the panel holds now (the panel renews its own).
// Each request has its id, and only the reply that names it settles it: an `auth` the page gets for another reason (a
// seed queued before the request, a new token) doesn't.
const tokenWaiters = new Map();
let refreshIds = 0;
function vitroRefreshToken() {
  return new Promise((resolve) => {
    const rid = ++refreshIds;
    tokenWaiters.set(rid, resolve);
    sendBridge({ type: 'refreshToken', rid });
    setTimeout(() => {
      if (tokenWaiters.delete(rid)) resolve();
    }, QUEUED_CALL_MS);
  });
}
// One Auth for the page, as HA's client keeps one: a card that holds on to it reads the token the panel holds now.
const vitroAuth = {
  data: { get access_token() { return accessToken; }, hassUrl: location.origin },
  get accessToken() { return accessToken; },
  get expired() { return false; },
  refreshAccessToken: vitroRefreshToken,
};
function authObject() { return vitroAuth; }

// hass.user until Home Assistant says who signed in, and when it doesn't know.
const ANON_USER = { id: 'vitro', name: 'Panel', is_admin: false, is_owner: false };

const hassBase = {
  config: haConfig,
  language: haLocale.language,
  selectedLanguage: haLocale.language,
  translationMetadata: { fragments: [], translations: { [haLocale.language]: __VITRO_FILL_langMeta__ } },
  locale: haLocale,
  loadBackendTranslation: vitroLoadBackendTranslation,
  // The panel has HA's Lovelace strings with its own (IslandStrings): every fragment is loaded.
  loadFragmentTranslation() { return Promise.resolve(hassBase.localize); },
  themes: { darkMode: __VITRO_FILL_dark__, default_theme: __VITRO_FILL_themeName__, default_dark_theme: null, theme: __VITRO_FILL_themeName__, themes: {} },
  selectedTheme: null,
  user: ANON_USER,
  userData: {},
  systemData: {},
  panels: {},
  // HA's UI on the panel: the dashboard alone, no sidebar and no shortcuts.
  panelUrl: __VITRO_FILL_panelJson__,
  dockedSidebar: 'always_hidden',
  kioskMode: false,
  enableShortcuts: false,
  vibrate: true,
  suspendWhenHidden: true,
  debugConnection: false,
  auth: authObject(),
  hassUrl: (path) => path ? new URL(path, location.origin).href : location.origin,
  // HA's own call_service over the bridge: the promise settles with Home Assistant's answer.
  callService(domain, service, data, target, notifyOnError, returnResponse) {
    if (data?.code instanceof AlarmRequest) return data.code.call(domain, service, data.entity_id);
    const msg = { type: 'call_service', domain, service, service_data: data || {} };
    if (target) msg.target = target;
    if (returnResponse) msg.return_response = true;
    return vitroCallWS(msg);
  },
  callWS(msg) { return vitroCallWS(msg); },
  sendWS(msg) { vitroCallWS(msg).catch(() => {}); },
  callApi: vitroCallApi,
  callApiRaw: vitroCallApiRaw,
  // A path on Home Assistant goes through the proxy under the capability; a full URL as it is.
  fetchWithAuth(path, init) {
    const p = typeof path === 'string' && path.startsWith('/') && !path.startsWith('//') ? VITRO_BASE + path : path;
    return fetch(p, init || {});
  },
  localize: makeLocalize(),
  formatEntityState: vitroFormatState,
  formatEntityStateToParts: vitroStateParts,
  formatEntityAttributeValue: vitroFormatAttribute,
  formatEntityAttributeValueToParts: vitroAttributeParts,
  formatEntityAttributeName: vitroAttributeName,
  formatEntityName: vitroFormatEntityName,
  connection: vitroConnection,
};
if (haUser) hassBase.user = haUser;

// A new object on every patch: Lit cards compare hass by reference to decide whether to re-render. Each hass keeps
// the registries it was made with, as HA's does: a card comparing the old one's with the new one's sees the change.
function makeHass() {
  const h = Object.assign({}, hassBase, { states: currentStates(), connected: haConnected });
  // Services and HA's strings by language (older cards read `resources`), as this hass was made.
  const services = haServices;
  Object.defineProperty(h, 'services', { enumerable: true, configurable: true, get() { askServices(); return services; } });
  const strings = haStrings;
  Object.defineProperty(h, 'resources', { enumerable: false, configurable: true, get() { return { [haLocale.language]: strings }; } });
  const snapshot = Object.assign({}, registries);
  for (const key of Object.keys(snapshot)) {
    Object.defineProperty(h, key, {
      enumerable: true,
      configurable: true,
      get() {
        askRegistries();
        return snapshot[key];
      },
    });
  }
  window.__vitroHass = h;
  return h;
}

const tag = __VITRO_FILL_tag__;
const cfg = __VITRO_FILL_cfgJson__;
// hui-card's layout, which it sets on the card it makes: "grid" in a sections view's grid (IslandGrid), where a card
// such as Mushroom's fills its slot (:host([layout="grid"]) ha-card { height: 100% }).
const VITRO_LAYOUT = __VITRO_FILL_layout__;
// The grid gives the card's slot a fixed height (grid_options.rows), which the card may run past (vitroOverflowBottom).
let vitroSlotFixed = __VITRO_FILL_slotFixed__;
// A full-screen island: the view is the page, so its card neither runs past an end nor lies over a spill.
const VITRO_FILL = __VITRO_FILL_fillViewport__;
// The card's plain card_mod style when this page loads no card-mod to apply it (cardModFallback), else null.
const VITRO_CARD_MOD_STYLE = __VITRO_FILL_cardModStyle__;
let cardEl = null;

// Whether the page is hidden (its document's visibilityState). GeckoView paints nothing for a page whose browser is
// inactive and keeps its last frame on screen, so a page hidden while the panel shows its island would stay on that
// frame (a card drawn before its icons loaded, with no icons for good). The panel shows the page while its island is
// on screen and asks again when it hears the page is hidden (WebIslandCardView.showPageAgain). [onlyHidden]: when the
// bridge opens, a visible page says nothing.
function vitroReportVisibility(onlyHidden) {
  const hidden = typeof document !== 'undefined' && document.visibilityState === 'hidden';
  if (onlyHidden && !hidden) return;
  sendIfOpen({ type: 'visibility', hidden });
}
if (typeof document !== 'undefined' && typeof document.addEventListener === 'function') {
  document.addEventListener('visibilitychange', () => vitroReportVisibility(false));
}

// A swipe that starts on a card is never a tap on it (#4246). The panel's view takes a finger that scrolls it at its first
// move, so the page heard a touch start and its cancel, with no move between. A browser that scrolls its own page always
// reports a move first, and cards count on that: custom-card-helpers' action-handler, which many copy, takes the end or the
// cancel of a touch that never moved for a tap, and a swipe switched the light it started on. So the page hears the move,
// where the finger went down: no handler of the cards most used here measures how far it came once it's cancelled. On the
// window, in the capture phase: before any handler of the card's hears the cancel.
let vitroTouchMoved = false;
function vitroTouchCancelled(ev) {
  if (vitroTouchMoved || typeof TouchEvent !== 'function') return;
  vitroTouchMoved = true;
  const target = (ev.composedPath && ev.composedPath()[0]) || ev.target;
  const touches = Array.from(ev.changedTouches || []);
  target.dispatchEvent(new TouchEvent('touchmove', {
    bubbles: true, composed: true, cancelable: false, view: window, touches, targetTouches: touches, changedTouches: touches,
  }));
}
if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
  window.addEventListener('touchstart', () => { vitroTouchMoved = false; }, { capture: true, passive: true });
  window.addEventListener('touchmove', () => { vitroTouchMoved = true; }, { capture: true, passive: true });
  window.addEventListener('touchcancel', vitroTouchCancelled, { capture: true, passive: true });
}

function connectBridge() {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  sock = new WebSocket(proto + '//' + location.host + VITRO_BASE + '/__vitro/ws/' + __VITRO_FILL_slotId__);
  sock.onopen = () => {
    bridgeOpened = true;
    while (outQueue.length) sock.send(outQueue.shift().line);
    // What the page says about its card as it holds now, once on every bridge (vitroReannounce).
    vitroReannounce();
    for (const entry of wsPending.values()) entry.sent = true;
    // Every subscription the page holds, on this bridge (a new one, or the one after a hand-over), once the bridge
    // says where HA's connection is (its first `conn`).
    replayOnConn = true;
    // What earlier cards spill onto the island is the bridge's to say (IslandSpill): a page handed over from an earlier
    // build drops the one that build gave it, and the new one sends its own when there is one.
    const spill = document.getElementById('vitro-spill');
    if (spill) { spill.style.backgroundImage = 'none'; spill.style.width = '0'; spill.style.height = '0'; }
    // The panel forgets how this page's card is drawn when a bridge opens: it hears it again.
    vitroCoverKey = null;
    vitroReportCover();
    // A page hidden as its bridge opens says so: the panel asks it to show if its island is on screen.
    vitroReportVisibility(true);
  };
  sock.onmessage = (ev) => {
    const lines = String(ev.data || '').split('\n').filter(Boolean);
    for (const line of lines) {
      let m;
      try { m = JSON.parse(line); } catch (e) { continue; }
      if (m.type === 'auth' && typeof m.token === 'string') {
        // The sign-in now: a reconnect may have refreshed it since the page loaded, or another account signed in.
        let changed = false;
        if (m.token !== accessToken) {
          accessToken = m.token;
          hassBase.auth = authObject();
          changed = true;
        }
        // A user not known (yet) for this sign-in: the anonymous panel, never the previous account.
        const user = (m.user && typeof m.user === 'object') ? m.user : ANON_USER;
        if (user.id !== hassBase.user.id) discardActions();
        if (JSON.stringify(user) !== JSON.stringify(hassBase.user)) {
          hassBase.user = user;
          changed = true;
        }
        if (changed && cardEl) feedCard();
        const waiter = typeof m.rid === 'number' ? tokenWaiters.get(m.rid) : undefined;
        if (waiter) { tokenWaiters.delete(m.rid); waiter(); }
      } else if (m.type === 'frame') {
        vitroWaitForFrame(m);
      } else if (m.type === 'conn') {
        // The panel's connection to HA went down or is back (its subscriptions start again on the panel's side).
        const up = !!m.connected;
        const epoch = typeof m.epoch === 'number' ? m.epoch : connEpoch;
        if (!up || epoch !== connEpoch) discardActions();
        if (replayOnConn) {
          replayOnConn = false;
          // HA's connection changed while this page had no bridge: as HA's client, a subscription that started and
          // doesn't resubscribe ended with it (the panel ended its side then). The others are asked for again.
          const changedMeanwhile = connEpoch !== null && epoch !== connEpoch;
          for (const [sid, entry] of Array.from(pageSubs)) {
            if ((changedMeanwhile || !up) && entry.acked && !entry.resubscribe) { pageSubs.delete(sid); continue; }
            sendIfOpen(subscribeLine(sid, entry));
          }
        }
        connEpoch = epoch;
        if (up !== haConnected) {
          haConnected = up;
          // HA's client asks a subscription's preCheck again before it resubscribes: one that says no now ends.
          connGeneration++;
          // The answer of this reconnect's check only: an earlier one that settles late changes nothing.
          if (up) for (const [sid, entry] of Array.from(pageSubs)) {
            if (!entry.preCheck) continue;
            const gen = connGeneration;
            Promise.resolve().then(() => entry.preCheck()).then((ok) => {
              if (ok || gen !== connGeneration || pageSubs.get(sid) !== entry) return;
              pageSubs.delete(sid);
              sendIfOpen({ type: 'unsubscribe', sid });
              // Never started: the card's subscribeMessage fails, as HA's does when its pre-check says no.
              if (!entry.acked) entry.reject(new Error('Pre-check failed'));
            }, () => {});
          }
          fireConn(up ? 'ready' : 'disconnected');
          if (up && servicesAsked) loadServices();
          if (cardEl) feedCard();
        }
      } else if (m.type === 'subAck') {
        const entry = pageSubs.get(m.sid);
        if (entry && !entry.acked) { entry.acked = true; entry.resolve(); }
      } else if (m.type === 'subEvent') {
        const entry = pageSubs.get(m.sid);
        // A callback that throws is the card's error (the page's error handler hears it); the next lines still run.
        if (entry) { try { entry.callback(m.event); } catch (e) { setTimeout(() => { throw e; }, 0); } }
      } else if (m.type === 'subError') {
        const entry = pageSubs.get(m.sid);
        if (entry) {
          pageSubs.delete(m.sid);
          if (!entry.acked) entry.reject(m.error || { code: 'unknown_error', message: 'Subscription failed' });
        }
      } else if (m.type === 'subEnd') {
        // Not resubscribed after a reconnect, as in HA's client: it just ends.
        pageSubs.delete(m.sid);
      } else if (m.type === 'theme') {
        // The card's theme now (a theme change kept this page): its variables, and hass.themes for the card.
        const style = document.getElementById('vitro-theme');
        if (style && typeof m.css === 'string') style.textContent = m.css;
        hassBase.themes = Object.assign({}, hassBase.themes, { darkMode: !!m.dark, default_theme: String(m.name || '') });
        vitroStackKeep = m.stack && typeof m.stack === 'object' ? m.stack : null;
        if (cardEl) { feedCard(); vitroStackStyleCard(cardEl); }
        // A theme after the first: HA's themes_updated for whoever listens (card-mod restyles from its themes).
        if (vitroThemeSeen) {
          const event = { event_type: 'themes_updated', data: {}, origin: 'LOCAL', time_fired: new Date().toISOString(), context: { id: '', parent_id: null, user_id: null } };
          vitroThemeListeners.forEach((cb) => setTimeout(() => cb(event), 0));
        }
        vitroThemeSeen = true;
      } else if (m.type === 'backdrop') {
        // Where the island sits on the view's background, which the page paints itself (themeCss): its offset and the
        // view's size, CSS px.
        const root = document.documentElement.style;
        for (const k of ['x', 'y', 'w', 'h']) {
          const v = Number(m[k]);
          if (Number.isFinite(v)) root.setProperty('--vitro-backdrop-' + k, v + 'px');
        }
      } else if (m.type === 'spill') {
        // What the cards before this island spill onto it (IslandSpill), the island's size: under the card, over the
        // backdrop. No url: none.
        // It covers the part of the island at x, y (CSS px from its corner) that the spill can show in.
        const el = document.getElementById('vitro-spill');
        const w = Number(m.w), h = Number(m.h);
        const x = Number(m.x) || 0, y = Number(m.y) || 0;
        const ok = typeof m.url === 'string' && m.url.startsWith('data:image/png;base64,') && w > 0 && h > 0;
        if (el) {
          el.style.backgroundImage = ok ? 'url("' + m.url + '")' : 'none';
          el.style.left = ok ? x + 'px' : '0';
          el.style.top = ok ? y + 'px' : '0';
          el.style.width = ok ? w + 'px' : '0';
          el.style.height = ok ? h + 'px' : '0';
        }
      } else if (m.type === 'overflow') {
        // How far the panel's view of this page reaches past the card's end, and the island's width, which the card
        // takes (vitroOverflowGiven, #1721).
        const mount = document.getElementById('mount');
        if (mount) vitroOverflowGiven(mount, m.end, m.card);
      } else if (m.type === 'trim') {
        // How much narrower than the island's whole device px the card's cell is on HA's page (vitroTrimGiven).
        const mount = document.getElementById('mount');
        if (mount) vitroTrimGiven(mount, m.trim);
      } else if (m.type === 'viewport') {
        // The dashboard's window changed size (a rotation, a multi-window resize): the media queries answer for it again.
        if (typeof window.__vitroViewportResize === 'function') window.__vitroViewportResize(Number(m.width), Number(m.height));
      } else if (m.type === 'minContent') {
        // A container sizes a grid column by the card's min-content (layout-card's `1fr`): each resize reports it.
        wantMinContent = true;
        // Every request gets an answer, an unchanged one too: the card asking may be a new build of this one.
        if (resizeNow) resizeNow(true);
      } else if (m.type === 'grid') {
        // The card's slot in the sections grid (hui-grid-section's fit-rows height), which the card fills: it follows
        // what the card answered to getGridOptions. Null: the row is as tall as the card.
        const mount = document.getElementById('mount');
        const h = Number(m.height);
        if (mount) {
          const wasFixed = vitroSlotFixed;
          vitroSlotFixed = m.height !== null && Number.isFinite(h) && h >= 0;
          // Auto clears the panel's below-overflow. Even a switch back before the next measure needs
          // one fresh answer. An unchanged grid reply must never schedule another answer.
          if (wasFixed !== vitroSlotFixed && resizeNow) resizeNow(true);
          mount.style.height = vitroSlotFixed ? h + 'px' : 'auto';
          // body fills the viewport, which reaches as far below as the card runs (vitroOverflowBottom), or clips it.
          if (!VITRO_FILL && document.documentElement && document.documentElement.classList) document.documentElement.classList.toggle('vitro-slot-fixed', vitroSlotFixed);
          vitroSlotVar(mount, '--row-size', m.rowSize);
          vitroSlotVar(mount, '--column-size', m.columns);
        }
      } else if (m.type === 'config' && m.config && typeof m.config === 'object') {
        // HA's config as the panel has it now (a page made before it arrived had none): hass.config follows it.
        haConfig = m.config;
        splitDuration = m.splitDuration;
        hassBase.config = haConfig;
        if (Object.keys(haConfig).length) configArrived();
        if (cardEl) feedCard();
      } else if (m.type === 'popUpHashes' && Array.isArray(m.hashes)) {
        VITRO_POPUP_HASHES.clear();
        for (const h of m.hashes) if (typeof h === 'string') VITRO_POPUP_HASHES.add(vitroDecodePercent(h));
      } else if (m.type === 'snapshot' && m.states) {
        // A (re)connect: the whole store, replacing what the island had. Not `complete` while HA hasn't answered for
        // the card's entities yet: the card isn't made with states the store doesn't have yet, and the panel sends
        // the whole store again once HA's answer is in.
        // In the snapshot's order (HA's), an entity the page holds unchanged keeping its object (vitroSameState).
        const held = new Map();
        for (const id of Object.keys(rawStates)) { held.set(id, rawStates[id]); Reflect.deleteProperty(rawStates, id); }
        const stateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
        const heldIcons = new Map();
        for (const id of Object.keys(stateIcons)) { heldIcons.set(id, stateIcons[id]); Reflect.deleteProperty(stateIcons, id); }
        const nextIcons = m.icons || {};
        for (const id of Object.keys(m.states)) {
          const next = m.states[id];
          const was = held.get(id);
          const prevIcon = heldIcons.get(id);
          const nextIcon = nextIcons[id] || null;
          if (nextIcon) stateIcons[id] = { icon: nextIcon, state: next.state };
          const sameIcon = nextIcon ? (!!prevIcon && prevIcon.icon === nextIcon && prevIcon.state === next.state) : !prevIcon;
          rawStates[id] = sameIcon && vitroSameState(was, next) ? was : next;
          missedAt.delete(id);
        }
        statesView = null;
        if (m.complete !== false) statesArrived();
        if (cardEl) feedCard();
      } else if (m.type === 'patch' && m.states) {
        for (const id of Object.keys(m.states)) {
          if (m.states[id] === null) Reflect.deleteProperty(rawStates, id);
          else rawStates[id] = m.states[id];
          // The answer to a miss's `watch` (vitroAskEntity): the card draws with it now.
          missedAt.delete(id);
        }
        const stateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
        if (m.icons) for (const id of Object.keys(m.icons)) {
          if (m.icons[id] && m.states[id]) stateIcons[id] = { icon: m.icons[id], state: m.states[id].state };
          else Reflect.deleteProperty(stateIcons, id);
        }
        statesView = null;
        if (cardEl) feedCard();
      } else if (m.type === 'icons' && m.icons && typeof m.icons === 'object') {
        // Late display-only icon updates (#1719): update __vitroStateIcons and replace only the affected entity's
        // state reference so Lit re-renders its <ha-state-icon> without re-sending or cloning unchanged entities.
        const stateIcons = globalThis.__vitroStateIcons || (globalThis.__vitroStateIcons = {});
        let changed = false;
        for (const id of Object.keys(m.icons)) {
          const st = rawStates[id];
          if (!st) continue;
          const next = m.icons[id];
          const prev = stateIcons[id];
          if (next) {
            if (!prev || prev.icon !== next || prev.state !== st.state) {
              stateIcons[id] = { icon: next, state: st.state };
              rawStates[id] = Object.assign({}, st);
              changed = true;
            }
          } else if (prev) {
            Reflect.deleteProperty(stateIcons, id);
            rawStates[id] = Object.assign({}, st);
            changed = true;
          }
        }
        if (changed) {
          statesView = null;
          if (cardEl) feedCard();
        }
      } else if (m.type === 'registries' && m.registries) {
        // New objects every time: Lit cards compare them by reference.
        for (const key of Object.keys(registries)) registries[key] = m.registries[key] || {};
        registriesIn = true;
        if (cardEl) feedCard();
      } else if (m.type === 'addScript') {
        vitroAddScript(m.file);
      } else if (m.type === 'codeResult') {
        if (pendingCode && pendingCode.id === m.id) settleCode(m.result);
      } else if (m.type === 'discardActions') {
        discardActions();
      } else if (m.type === 'domConfirmation') {
        const pending = pendingDomActions.get(m.id);
        if (!pending) continue;
        pendingDomActions.delete(m.id);
        const { node } = pending;
        if (m.ok === true && node.isConnected !== false) pending.run();
      } else if (m.type === 'wsReply') {
        const entry = wsPending.get(m.id);
        if (!entry) continue;
        wsPending.delete(m.id);
        if (m.ok) entry.resolve(m.result);
        else entry.reject(m.error || new Error('callWS failed'));
      }
    }
  };
  sock.onclose = () => {
    discardActions();
    // A call that went out on this socket gets no answer now: reject it (never resend, HA may have run it).
    for (const [id, entry] of wsPending) {
      if (entry.sent) { wsPending.delete(id); entry.reject(new Error('Connection lost')); }
    }
    // A bridge that was open closes when the card hands this page to its next build: connect again at once. One
    // that never opened waits.
    const quick = bridgeOpened;
    bridgeOpened = false;
    // The next bridge hears each entity the card reads again (vitroAskEntity): what this one was told may be lost.
    watchedSent.clear();
    setTimeout(retryBridge, quick ? 50 : 1500);
  };
}

// Connects again unless the slot is gone: a closed island's page stops here instead of retrying for good.
function retryBridge() {
  fetch(VITRO_BASE + '/__vitro/ws/' + __VITRO_FILL_slotId__, { cache: 'no-store' }).then(
    (r) => { if (r.status !== 404) connectBridge(); },
    () => setTimeout(retryBridge, 1500),
  );
}

// The safety net for what an island page lacks that no list names: a card that throws a TypeError (what a missing
// `hass` member, or a missing method of an HA element, throws) and has drawn nothing after a grace goes to HA's
// frontend (cardBroken) instead of staying an empty card. The member it stopped on goes to the log.
const BROKEN_GRACE_MS = 1500;
let brokenSent = false;
let brokenTimer = null;
function vitroMissingMember(err) {
  if (!err || !(err instanceof TypeError || err.name === 'TypeError')) return null;
  const msg = String(err.message || '');
  const m = msg.match(/([\w$.]+) is not a function/) || msg.match(/([\w$.]+) is (?:undefined|null)\b/) ||
    msg.match(/reading '([^']+)'/) || msg.match(/([\w$.]+) is not iterable/);
  if (!m) return '';
  const parts = m[1].split('.');
  return parts[parts.length - 1];
}
// The card drew nothing: it isn't in the page, or it takes no room. The card, not #mount, which a full-viewport
// island holds at the screen's height even when it's empty.
// What the card drew: its own box, or its content's (a custom element is inline unless it says otherwise, and an
// inline host around a block card measures nothing).
// What the card drew, never its host's own box: a host can have a height of its own (`:host { height }`) before its
// content exists. Drawn means an element inside it takes room, or it shows text (the host then holds it).
function vitroCardBlank() {
  if (!cardEl || !cardEl.isConnected) return true;
  const content = (cardEl.shadowRoot ? Array.from(cardEl.shadowRoot.children || []) : []).concat(Array.from(cardEl.children || []));
  const room = (el) => el && el.localName !== 'style' && el.getBoundingClientRect && Math.ceil(el.getBoundingClientRect().height || 0) > 0;
  if (content.some(room)) return false;
  const text = ((cardEl.shadowRoot && cardEl.shadowRoot.textContent) || '') + (cardEl.textContent || '');
  return !(text.trim() && room(cardEl));
}
// Every update failing on the same missing member: the card shows what it drew before (HA's "Entity not found" from
// a first render, say), never what it should. Handed over too, drawn or not. Counted per update the page gives the
// card (feedCard): the same named member failing in BROKEN_REPEATS updates in a row. Other errors, or an update with
// none, start the count again; an unnamed TypeError only counts for the blank-card grace above.
const BROKEN_REPEATS = 3;
let cardUpdate = 0;
let streakMember = null;
let streakUpdates = new Set();
let threwThisUpdate = false;
function feedCard() {
  // The update before this one ran without failing: the card works, whatever it threw earlier.
  if (cardUpdate > 0 && !threwThisUpdate) { streakMember = null; streakUpdates = new Set(); }
  cardUpdate += 1;
  threwThisUpdate = false;
  cardEl.hass = makeHass();
  vitroStackRefresh();
  // A new state can change the card's min-content (a longer state line), how far it runs past its end (a longer
  // forecast temperature) or its card's fill, without resizing #mount: read once the card has drawn it.
  vitroAfterUpdate();
  // HA's grid section asks the card again each time it draws (a new hass included): its answer may follow the state.
  if (cardSettled) vitroReportGrid(cardEl);
}
// True while an entity the card read and the page didn't hold was asked for within the grace (vitroAskEntity) and the
// panel hasn't answered yet: a card that throws on it (`states[id].state`) draws once the answer's patch comes. One
// HA doesn't have stays unanswered, and stops counting after the grace, as a card that read it before did.
function vitroMissInFlight() {
  const now = Date.now();
  for (const [id, at] of Array.from(missedAt)) {
    if (now - at < BROKEN_GRACE_MS) return true;
    missedAt.delete(id);
  }
  return false;
}
function vitroOnCardThrow(err) {
  if (brokenSent || !cardEl) return;
  const member = vitroMissingMember(err);
  if (member === null) return;
  // An update that read an entity on its way: it doesn't count toward the streak, and the grace waits for the answer.
  if (member && !vitroMissInFlight()) {
    threwThisUpdate = true;
    if (member !== streakMember) { streakMember = member; streakUpdates = new Set(); }
    streakUpdates.add(cardUpdate);
    if (streakUpdates.size >= BROKEN_REPEATS) {
      brokenSent = true;
      if (brokenTimer) { clearTimeout(brokenTimer); brokenTimer = null; }
      vitroSay({ type: 'cardBroken', member });
      return;
    }
  }
  if (brokenTimer) return;
  vitroArmBroken(member);
}
function vitroArmBroken(member) {
  brokenTimer = setTimeout(() => {
    brokenTimer = null;
    if (brokenSent) return;
    if (vitroMissInFlight()) { vitroArmBroken(member); return; }
    if (!vitroCardBlank()) return;
    brokenSent = true;
    vitroSay({ type: 'cardBroken', member });
  }, BROKEN_GRACE_MS);
}
window.addEventListener('error', (ev) => vitroOnCardThrow(ev && ev.error));
window.addEventListener('unhandledrejection', (ev) => vitroOnCardThrow(ev && ev.reason));

// The first states and config from the panel: the card is made once they're here, as HA's frontend draws a card
// once hass has them. A card that drew first with no states would show HA's "Entity not found" for every entity.
let statesIn = false;
let statesWaiters = [];
function statesArrived() { statesIn = true; statesWaiters.splice(0).forEach((done) => done()); }
let configIn = Object.keys(haConfig || {}).length > 0;
let configWaiters = [];
function configArrived() { configIn = true; configWaiters.splice(0).forEach((done) => done()); }
const untilStates = () => (statesIn ? Promise.resolve() : new Promise((done) => statesWaiters.push(done)));
const untilConfig = () => (configIn ? Promise.resolve() : new Promise((done) => configWaiters.push(done)));
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
// How long the page waits for its states before it says so (it keeps waiting), and for HA's config.
const STATES_NOTICE_MS = 8000;
const CONFIG_WAIT_MS = 3000;
const VITRO_HAS_CARD_MOD = "__VITRO_FILL_hasCardMod__" === "true";
const CARD_MOD_WAIT_MS = 1000;
const SCRIPT_LOAD_WAIT_MS = 4000;
const scriptsSettled = () => (!document || !document.readyState || document.readyState === 'complete'
  ? Promise.resolve()
  : new Promise((done) => window.addEventListener('load', done, { once: true })));

// An honest notice in the card's place while the panel's states don't reach it: never a blank card, never a card
// drawn with no states. HA's own words for it when the page has them.
function showWaiting() {
  const note = document.createElement('ha-card');
  note.className = 'vitro-fallback';
  note.id = 'vitro-waiting';
  note.setAttribute('role', 'status');
  note.textContent = vitroLocalize('ui.notification_toast.connection_lost') || 'Connection lost. Reconnecting…';
  document.getElementById('mount').appendChild(note);
  vitroIslandState.waiting = true;
}

async function boot() {
  connectBridge();
  const cardReady = customElements.whenDefined(tag);
  // With async resource modules, boot() starts before scripts finish downloading: wait for the card's element,
  // page load, or a bounded cap so a slow card bundle doesn't flash the missing-element error card prematurely
  // while a hanging sibling module never blocks a missing card forever.
  if (!customElements.get(tag) && document && document.readyState && document.readyState !== 'complete') {
    try { await Promise.race([cardReady, scriptsSettled(), sleep(SCRIPT_LOAD_WAIT_MS)]); } catch (e) {}
  }
  // The card's script, and HA's strings for its localize (a card reads them on its first render).
  try { await Promise.race([Promise.all([cardReady, stringsReady]), new Promise(r => setTimeout(r, 4000))]); } catch (e) {}
  // HA's createCardElement: a custom element that isn't defined in time, or a setConfig that throws, is HA's error
  // card ("Custom element doesn't exist: <tag>.", or what setConfig threw). The island says so, and its card becomes
  // that error card natively, instead of an empty page (#885: a card type its script no longer defines).
  // A script that is only slow (a cold cache, a big bundle) still defines it: as HA's createCardElement, the page
  // keeps waiting, and the card is made when it arrives (HA's ll-rebuild). The panel shows HA's error card meanwhile
  // (`waiting`) and decides how long it keeps the page for it.
  if (!customElements.get(tag)) {
    vitroSay({ type: 'cardError', message: "Custom element doesn't exist: " + tag + '.', waiting: true });
    await customElements.whenDefined(tag);
    vitroSay({ type: 'cardDefined' });
  }
  if (!statesIn) {
    const shown = await Promise.race([untilStates().then(() => true), sleep(STATES_NOTICE_MS).then(() => false)]);
    if (!shown) {
      showWaiting();
      wireResize();
      await untilStates();
      const note = document.getElementById('vitro-waiting');
      if (note) note.remove();
      vitroIslandState.waiting = false;
    }
  }
  await Promise.race([untilConfig(), sleep(CONFIG_WAIT_MS)]);
  // When card-mod is among the page's resources, give its async script a short window to define and patch
  // ha-card before creating the card so nested ha-cards style on first connect; a missing or hanging card-mod
  // never blocks the card, and a late arrival still styles existing ha-cards via island-shims.js.
  if (VITRO_HAS_CARD_MOD && !customElements.get('card-mod')) {
    try {
      await Promise.race([customElements.whenDefined('card-mod'), sleep(CARD_MOD_WAIT_MS)]);
      const HaCard = customElements.get('ha-card');
      if (customElements.get('card-mod') && HaCard && typeof HaCard.prototype.firstUpdated !== 'function') {
        await sleep(0);
      }
    } catch (e) {}
  }
  window.__vitroAfterCardMod = vitroAfterUpdate;
  const el = document.createElement(tag);
  try {
    if (typeof el.setConfig === 'function') el.setConfig(cfg);
  } catch (e) {
    vitroIslandState.error = true;
    vitroSay({ type: 'cardError', message: String((e && e.message) || e) });
    return;
  }
  if (VITRO_LAYOUT) el.layout = VITRO_LAYOUT;
  // The island's own card, which HA's page holds in a hui-card: card-mod styles it as hui-card's patch does
  // (vitroCardModHook), never from its ha-card (the ha-card shim above).
  el.__vitroIslandCard = true;
  cardEl = el;
  // A first hass that throws (a setter reading `states[id].state` of an entity the page wasn't seeded with) counts as
  // any update's throw does, and the card is still mounted: the answer to its watch feeds it again.
  try { feedCard(); } catch (e) { vitroOnCardThrow(e); }
  document.getElementById('mount').appendChild(cardEl);
  wireEvents();
  if (!resizeWired) wireResize();
  settleCard(cardEl);
  vitroStackStyleCard(cardEl);
  vitroCardModHook(cardEl);
  vitroCardModFallback(cardEl);
  // HA's own elements the card draws with that this page lacks (frontend-watch.js), or an HA-native card it asked
  // loadCardHelpers() to build (island-shims.js): its view goes to HA's frontend once.
  if (!vitroNeedsFrontendSaid && typeof vitroWatchFrontend === 'function') {
    stopFrontendWatch = vitroWatchFrontend(cardEl, { report: (tags, cards) => vitroReportNeedsFrontend(tags, cards) });
  }
}

let stopFrontendWatch = null;
function vitroReportNeedsFrontend(tags, cards) {
  if (vitroNeedsFrontendSaid || !tags || !tags.length) return;
  if (stopFrontendWatch) { stopFrontendWatch(); stopFrontendWatch = null; }
  vitroIslandState.needsFrontend = true;
  vitroSay({ type: 'needsFrontend', tags, cards: cards || [] });
}
const vitroHelperFrontend = [];
let vitroHelperTimer = null;
function vitroFlushHelperFrontend() {
  vitroHelperTimer = null;
  if (vitroNeedsFrontendSaid || !vitroHelperFrontend.length) return;
  const items = vitroHelperFrontend.splice(0);
  const tags = Array.from(new Set(items.map((x) => x[0]))).sort();
  const owners = new Set();
  for (const [, el] of items) {
    if (cardEl && typeof vitroFrontendOwner === 'function' && el && el.isConnected) owners.add(vitroFrontendOwner(el, cardEl));
    else if (cardEl && cardEl.localName) owners.add(cardEl.localName);
    else if (tag) owners.add(tag);
  }
  vitroReportNeedsFrontend(tags, Array.from(owners).sort());
}
window.__vitroFrontendElement = (haTag, el) => {
  if (vitroNeedsFrontendSaid) return;
  vitroHelperFrontend.push([haTag, el]);
  if (!vitroHelperTimer) vitroHelperTimer = setTimeout(vitroFlushHelperFrontend, 0);
};
if (Array.isArray(window.__vitroPendingFrontend)) {
  for (const pair of window.__vitroPendingFrontend.splice(0)) window.__vitroFrontendElement(pair[0], pair[1]);
}

function moreInfo(id) {
  if (id) sendBridge({ type: 'moreInfo', entity_id: id });
}

function navigateTo(path, replace) {
  // Strip this island's loopback origin or leading capability prefix first, then drop accidental island leaks.
  // `replace`: HA's navigate(path, {replace: true}).
  if (!path || typeof path !== 'string') return;
  path = vitroStripIslandOrigin(path);
  if (path && !vitroLeaksIsland(path) && !path.startsWith('/__vitro/')) sendBridge({ type: 'navigate', path, replace: replace === true });
}

// A link the card's user tapped: the island's window never leaves the card for it. One to another site goes to
// Vitro whole (it shows the page as it is); one on this page's origin is a path on Home Assistant, as on HA's page.
function linkTarget(ev) {
  const path = ev && typeof ev.composedPath === 'function' ? ev.composedPath() : [];
  for (const el of path) {
    if (!el || String(el.localName || '').toLowerCase() !== 'a' || !el.href) continue;
    let u;
    try { u = new URL(String(el.href), location.href); } catch (e) { return null; }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return null;
    if (u.origin === location.origin && u.pathname === location.pathname) {
      if (u.search === location.search) {
        // A fragment of this very document: route to Vitro only when it matches a Bubble Card pop-up on the view;
        // any other fragment (including `#`) stays with the browser, while `<a href="">` / `<a href="?">` with no `#`
        // is cancelled without navigating so it cannot reload the island (#3506).
        if (u.hash) return VITRO_POPUP_HASHES.has(vitroDecodePercent(u.hash)) ? u.hash : null;
        return String(el.href).includes('#') ? null : '';
      }
      return u.search + u.hash;
    }
    return u.origin === location.origin ? vitroHaPath(u.pathname) + u.search + u.hash : u.href;
  }
  return null;
}

function cleanAction(action) {
  if (action.action === 'navigate' && typeof action.navigation_path === 'string') {
    const clean = vitroStripIslandOrigin(action.navigation_path);
    if (!clean || vitroLeaksIsland(clean)) return null;
    return clean === action.navigation_path ? action : Object.assign({}, action, { navigation_path: clean });
  }
  if (action.action === 'url' && typeof action.url_path === 'string') {
    const clean = vitroStripIslandOrigin(action.url_path);
    if (!clean || vitroLeaksIsland(clean)) return null;
    return clean === action.url_path ? action : Object.assign({}, action, { url_path: clean });
  }
  return action;
}

// Neither a challenge nor an answer can wait for a replacement socket. Only the current
// document owns the callback. Clear it before calling card code, which can ask again.
let pendingCode, approvedPress, codeVisit = {};
function settleCode(result) {
  const pending = pendingCode;
  pendingCode = undefined;
  if (!pending) return;
  if (result === 'cancelled') {
    try { sendIfOpen({ type: 'cancelCode', id: pending.id }); } catch {}
  }
  pending.done(result, pending.id);
}
function discardActions() {
  pendingDomActions.clear();
  codeVisit = {};
  for (const [id, pending] of wsPending) {
    if (pending.receipt) { wsPending.delete(id); pending.reject(); }
  }
  settleCode('cancelled');
}
function requestCode(request, done) {
  settleCode('cancelled');
  const id = wsId++;
  pendingCode = { id, done };
  try {
    if (haConnected && Number.isSafeInteger(connEpoch) &&
        sendIfOpen({ type: 'code', ...request, epoch: connEpoch, id })) return;
  } catch {}
  settleCode('cancelled');
}

// Mushroom awaits the helper and passes its result straight to callService. Bind that
// one call to the card instead of ever putting a person's alarm code on this socket.
class AlarmRequest {
  constructor(node) {
    this.node = node;
    this.entity = node._config?.entity;
    this.visit = codeVisit;
  }
  toJSON() { throw new Error('Invalid alarm request'); }
  async call(domain, service, entity) {
    if (this.visit !== codeVisit || !this.node.isConnected || domain !== 'alarm_control_panel' ||
        !entity || entity !== this.entity || entity !== this.node._config?.entity) throw new Error('Invalid alarm request');
    this.visit = null;
    const result = await new Promise(done => requestCode({ kind: 'alarm', entity, service }, done));
    if (result !== 'accepted') throw new Error('Alarm action cancelled');
  }
}

// button-card 7.1.1 keeps its evaluated action here until its synchronous callback.
// It compares the original type strictly, emits its own failure and deletes protect
// before firing hass-action. Hold success for the panel that actually runs the action.
window.__vitroCode = async (node, params, kind) => {
  let config;
  function cancel() {
    try { if (node._protectedAction === config) params.cancel?.(); } catch {}
    return null;
  }
  try {
    if (node.localName === 'mushroom-alarm-control-panel-card' && kind === 'pin' && !params.submit) {
      return node.isConnected && haConnected ? new AlarmRequest(node) : null;
    }
    config = node._protectedAction;
    if (node.localName !== 'button-card' || !node.isConnected || !config) return cancel();
    const answer = kind === 'pin' ? params.submit : params.confirm;
    const protect = config.tap_action.protect;
    const value = protect[kind];
    if (typeof answer !== 'function' || !(typeof value === 'string' && value.length || Number.isFinite(value))) return cancel();
    return new Promise(resolve => {
      requestCode({ kind, expected: String(value) }, (result, id) => {
        try {
          if (!node.isConnected || node._protectedAction !== config || config.tap_action.protect !== protect ||
              protect[kind] !== value) return resolve(cancel());
          if (result === 'mismatch') answer(null);
          else if (result === 'approved') {
            const success = protect.success_message;
            delete protect.success_message;
            approvedPress = { config, node, success, id };
            try { answer(value); } finally { approvedPress = undefined; }
          } else cancel();
        } catch { cancel(); }
        resolve(null);
      });
    });
  } catch { return cancel(); }
};

function keepAction(id, node, run) {
  pendingDomActions.set(id, { node, run });
  if (pendingDomActions.size > MAX_PENDING_DOM_ACTIONS) {
    pendingDomActions.delete(pendingDomActions.keys().next().value);
  }
}

// button-card's custom handler returns a promise for the sequence (including its delays),
// but starts each service without awaiting it. Include those answers in the success notice.
const sequences = new WeakMap();
let collecting;
function fireCustomAction(node, action, approved) {
  const event = new Event('ll-custom', { bubbles: true, composed: true });
  event.detail = action;
  const custom = action.buttonCardCustomAction;
  const visit = codeVisit;
  function notifySuccess() {
    if (approved?.success && visit === codeVisit && node.isConnected) {
      sendIfOpen({ type: 'toast', message: approved.success });
    }
  }
  if (approved && typeof custom?.callback === 'function') {
    const sequence = { visit, calls: [] };
    let called = false;
    const callback = async ev => {
      if (called || visit !== codeVisit) return;
      called = true;
      // A wait_completion can last forever. Only the latest run can report or release this slot.
      sequences.set(node, sequence);
      try {
        const outer = collecting;
        let result;
        try {
          collecting = sequence.calls;
          result = custom.callback(ev);
        } finally { collecting = outer; }
        await result;
        const accepted = (await Promise.all(sequence.calls)).every(Boolean);
        if (accepted && sequences.get(node) === sequence) notifySuccess();
      } catch {
        // The card failed. Its exception can contain the source of a template.
      } finally {
        if (sequences.get(node) === sequence) sequences.delete(node);
      }
    };
    event.detail = { ...action, buttonCardCustomAction: { ...custom, callback } };
  }
  node.dispatchEvent(event);
  if (!custom) notifySuccess();
}

// HA's handleAction for a `hass-action` event: the card says which gesture, its config says what it does.
function runAction(config, gesture, node) {
  if (!config || !['tap', 'hold', 'double_tap'].includes(gesture)) return;
  let action = config[gesture + '_action'] || (gesture === 'tap' ? { action: 'more-info' } : null);
  if (!action) return;
  let approved;
  if (node?.localName === 'button-card') {
    try {
      if (approvedPress?.config === config && approvedPress.node === node) {
        approved = approvedPress;
        approvedPress = undefined;
        sequences.delete(node);
      } else {
        // Like button-card's _buildActionConfig, use the evaluated values. A template
        // can exempt this user by returning an empty PIN or no protection at all.
        const p = action.protect;
        if (p?.pin || p?.password) return;
        const sequence = sequences.get(node);
        if (sequence && !('protect' in action)) {
          if (sequence.visit !== codeVisit) return;
          if (['toggle', 'call-service', 'perform-action'].includes(action.action)) {
            const receipt = wsId++;
            const sent = sendIfOpen({ type: 'action', action, entity: config.entity || '', receipt });
            sequence.calls.push(new Promise(resolve => {
              if (!sent) return resolve(false);
              wsPending.set(receipt, { sent: true, receipt: true, resolve: () => resolve(true), reject: () => resolve(false) });
            }));
            return;
          }
        }
      }
    } catch { return; }
  }
  if (action.action === 'fire-dom-event') {
    if (!node) return;
    if (!action.confirmation) {
      const outer = collecting;
      try {
        collecting = 'protect' in action ? undefined : sequences.get(node)?.calls;
        return fireCustomAction(node, action, approved);
      } finally { collecting = outer; }
    }
    if (!haConnected) return;
    const id = wsId++;
    const ask = { action: 'fire-dom-event', confirmation: action.confirmation };
    if (sendIfOpen({ type: 'action', id, action: ask, protectedId: approved?.id })) {
      keepAction(id, node, () => fireCustomAction(node, action, approved));
    }
    return;
  }
  if (approved) {
    action = cleanAction(action);
    if (action && !action.protect && haConnected) {
      sendIfOpen({ type: 'action', action, entity: config.entity || '', protectedId: approved.id, success: approved.success });
    }
    return;
  }
  if (action.action === 'toggle') {
    // Only more-info can override the card's entity. Both toggle paths use the same state and domain rules.
    if (typeof config.entity === 'string' && config.entity) {
      sendIfOpen({ type: 'action', action: { action: 'toggle', confirmation: action.confirmation }, entity: config.entity });
    }
    return;
  }
  if (!['more-info', 'navigate', 'url', 'assist', 'call-service', 'perform-action'].includes(action.action)) return;
  // A gesture has no caller to receive a rejection. Drop its confirmation request in the same gap.
  if ((action.action === 'call-service' || action.action === 'perform-action') && sock?.readyState !== WebSocket.OPEN) return;
  const entity = (action.action === 'more-info' && action.entity) || config.entity;
  // A confirmation is asked natively, as for native cards: Cancel sends nothing.
  if (action.confirmation) {
    action = cleanAction(action);
    if (!action) return;
    sendBridge({ type: 'action', action, entity: entity || '' });
    return;
  }
  switch (action.action) {
    case 'more-info': moreInfo(entity); break;
    case 'navigate': navigateTo(action.navigation_path, action.navigation_replace === true); break;
    case 'call-service':
    case 'perform-action': {
      const svc = String(action.perform_action || action.service || '');
      const dot = svc.indexOf('.');
      if (dot > 0) hassBase.callService(svc.slice(0, dot), svc.slice(dot + 1), action.data || action.service_data, action.target);
      break;
    }
    // Opened as a native card's `url` action opens it (the panel's page, with back), never in this card's own page.
    case 'url': {
      action = action.url_path ? cleanAction(action) : null;
      if (action && action.url_path) sendBridge({ type: 'action', action, entity: entity || '' });
      break;
    }
    // Opened as a native card's opens it, with its `pipeline_id` and `start_listening`: this page has no Assist.
    case 'assist': sendBridge({ type: 'action', action, entity: entity || '' }); break;
    default: break;
  }
}

function wireEvents() {
  // HA's fireEvent bubbles and is composed, so window hears what any card or nested card sends.
  window.addEventListener('pagehide', () => discardActions());
  // Mushroom menu-chip and back-chip use HA's drawer event and the dashboard window's history.
  window.addEventListener('hass-toggle-menu', () => { sendIfOpen({ type: 'pageControl', control: 'menu' }); });
  if (window.history) window.history.back = () => { sendIfOpen({ type: 'pageControl', control: 'back' }); };
  window.addEventListener('hass-notification', (ev) => {
    const { message, duration, dismissable, action } = ev.detail || {};
    if (typeof message !== 'string') return;
    const toast = { type: 'toast', message, duration, dismissable };
    const node = ev.composedPath?.()[0] ?? ev.target;
    if (node && typeof action?.text === 'string' && typeof action.action === 'function') {
      toast.id = wsId++;
      toast.button = action.text;
    }
    if (sendIfOpen(toast) && toast.id) keepAction(toast.id, node, () => action.action());
  });
  window.addEventListener('hass-more-info', (ev) => {
    const id = ev && ev.detail && ev.detail.entityId;
    if (id) sendBridge({ type: 'moreInfo', entity_id: id });
  });
  window.addEventListener('hass-action', (ev) => {
    const d = (ev && ev.detail) || {};
    runAction(d.config, d.action, ev?.composedPath?.()[0] ?? ev?.target);
  });
  // HA's navigate() and Bubble Card's addHash(): history.pushState/replaceState, then `location-changed` on window.
  window.addEventListener('location-changed', (ev) => {
    const detailPath = ev && ev.detail && ev.detail.path;
    const samePage = location.pathname === VITRO_PATH && location.search === VITRO_SEARCH;
    // Leave a card's own non-pop-up hash (e.g. tab state or TOC anchor) untouched when path & query didn't change.
    const popUp = !detailPath && location.hash && VITRO_POPUP_HASHES.has(vitroDecodePercent(location.hash));
    if (!detailPath && samePage && !popUp) return;
    let p;
    if (detailPath) {
      p = detailPath;
    } else if (location.pathname === VITRO_PATH) {
      const q = location.search !== VITRO_SEARCH ? location.search : '';
      p = q + location.hash;
    } else {
      p = vitroHaPath(location.pathname) + location.search + location.hash;
    }
    // The page keeps its own address: the one its requests name as their Referer, which holds the capability.
    // Pop-up hashes are also cleared so tapping the same pop-up trigger a second time still works.
    if (!samePage || popUp) {
      try { history.replaceState(history.state, '', VITRO_PAGE); } catch (e) {}
    }
    navigateTo(vitroHaPath(p), Boolean(ev && ev.detail && ev.detail.replace));
  });
  window.addEventListener('hass-navigate', (ev) => {
    const p = ev && ev.detail && ev.detail.path;
    navigateTo(p);
  });
  // After the card's own handlers: a link the card handles itself (preventDefault) stays the card's.
  window.addEventListener('click', (ev) => {
    if (!ev || ev.defaultPrevented || ev.button > 0) return;
    const target = linkTarget(ev);
    if (target === null) return;
    ev.preventDefault();
    if (target) navigateTo(target);
  });
}

// How far the card runs past its end, which the island's view then reaches (#1296: HA's ha-card doesn't clip).
__VITRO_FILL_overflowJs__
let resizeWired = false;
// Whether the panel sizes a grid column by the card's min-content ('minContent': a layout-card grid's `1fr`).
let wantMinContent = false;
// The card's min-content width in CSS px: #mount (a block, `width: 100%`) at `width: min-content` for one synchronous
// layout, then back, so nothing paints at that width and no ResizeObserver sees it. It's what a CSS grid track sized
// `1fr` (`minmax(auto, 1fr)`) or `auto` never goes below: the grid item's automatic minimum (CSS Grid 1, 6.6), its
// min-content contribution. To a hundredth of a CSS px, rounded up.
function vitroMinContentWidth(mount) {
  const prev = mount.style.width;
  mount.style.width = 'min-content';
  const w = mount.getBoundingClientRect().width || 0;
  mount.style.width = prev;
  return Math.max(0, Math.ceil(w * 100) / 100);
}
// After the card drew an update (its updateComplete, then the next frame, when its DOM is the new one's and the layout
// is the frame's own): its sizes when the panel wants them (a min-content, or an inline card that may run past its
// end), and how its card is drawn (vitroReportCover). One per frame, however many updates came; one that came after
// the read is read again.
let afterUpdatePending = false;
function vitroAfterUpdate() {
  if (afterUpdatePending || !cardEl) return;
  afterUpdatePending = true;
  const el = cardEl;
  const seen = cardUpdate;
  const done = el.updateComplete && typeof el.updateComplete.then === 'function' ? el.updateComplete : null;
  Promise.resolve(done).catch(() => {}).then(() => vitroNextFrame(() => {
    afterUpdatePending = false;
    if (el !== cardEl) return;
    if (resizeMeasure && (wantMinContent || !VITRO_FILL)) resizeMeasure();
    vitroReportCover();
    if (cardUpdate !== seen) vitroAfterUpdate();
  }));
}
// Acknowledge a restored surface or late-script growth only after the visible document draws the requested frames at its size.
let cancelFrameWait;
function vitroWaitForFrame(m) {
  if (cancelFrameWait) cancelFrameWait();
  const dpr = window.devicePixelRatio || 1;
  const tol = Math.max(1, dpr) + 0.01;
  const need = m.frames === 1 ? 1 : 2;
  const matches = () => document.visibilityState !== 'hidden' && (!m.height || Math.abs(window.innerHeight * dpr - m.height) <= tol);
  const done = () => {
    if (cancelFrameWait !== cancel || !matches()) return;
    cancel();
    sendIfOpen({ type: 'frame', id: m.id });
  };
  const check = () => {
    if (!matches()) return;
    if (need === 1) vitroNextFrame(done);
    else vitroNextFrame(() => vitroNextFrame(done));
  };
  const cancel = cancelFrameWait = () => {
    clearTimeout(timer);
    window.removeEventListener('resize', check);
    document.removeEventListener('visibilitychange', check);
    cancelFrameWait = null;
  };
  const timer = setTimeout(cancel, 5000);
  window.addEventListener('resize', check);
  document.addEventListener('visibilitychange', check);
  check();
}
function vitroNextFrame(fn) {
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(() => fn());
  else setTimeout(fn, 16);
}
// Where the page's own card is opaque, which the panel draws the spill only round (IslandSpill): HA paints the card's
// ha-card over what an earlier card spilled, so under an opaque one the spill shows only at its rounded corners and
// outside its box. Only a box the page is sure of: one solid opaque color clipped to its border box, no image, no
// transform, clip or mask, and nothing translucent on its way up. Anything else says none, and the panel draws the
// whole spill. Sent when it changes, once the card has drawn.
const VITRO_COVER_RECHECK_MS = [500, 1500, 4000];
let vitroCoverKey = null;
function vitroOpaqueColor(c) {
  const m = /^rgba?\(\s*[\d.]+\s*,\s*[\d.]+\s*,\s*[\d.]+\s*(?:,\s*([\d.]+)\s*)?\)$/.exec(String(c || ''));
  return !!m && (m[1] === undefined || Number(m[1]) >= 1);
}
function vitroRadius(v) {
  let r = 0;
  for (const part of String(v || '0px').trim().split(/\s+/)) {
    if (part === '0') continue;
    if (!/^[\d.]+px$/.test(part)) return -1;
    r = Math.max(r, parseFloat(part));
  }
  return r;
}
function vitroCoverOf(el) {
  if (!el || typeof getComputedStyle !== 'function') return null;
  const card = el.shadowRoot ? el.shadowRoot.querySelector('ha-card') : null;
  if (!card || typeof card.getBoundingClientRect !== 'function') return null;
  for (let n = card; n && n !== document.documentElement; n = n.parentNode || n.host) {
    if (n.nodeType !== 1) continue;
    const s = getComputedStyle(n);
    if (!s || Number(s.opacity) < 1 || s.visibility !== 'visible') return null;
    if ((s.filter && s.filter !== 'none') || (s.mixBlendMode && s.mixBlendMode !== 'normal')) return null;
  }
  const s = getComputedStyle(card);
  if (!vitroOpaqueColor(s.backgroundColor) || s.backgroundImage !== 'none') return null;
  if ((s.backgroundClip && s.backgroundClip !== 'border-box') || (s.transform && s.transform !== 'none')) return null;
  if ((s.clipPath && s.clipPath !== 'none') || (s.maskImage && s.maskImage !== 'none')) return null;
  const radii = [s.borderTopLeftRadius, s.borderTopRightRadius, s.borderBottomRightRadius, s.borderBottomLeftRadius].map(vitroRadius);
  if (radii.some((r) => r < 0)) return null;
  const b = card.getBoundingClientRect();
  if (!(b.width > 0 && b.height > 0)) return null;
  const k = (v) => Math.round(v * 1000) / 1000;
  return { x: k(b.left), y: k(b.top), w: k(b.width), h: k(b.height), r: radii.map(k) };
}
function vitroReportCover() {
  if (VITRO_FILL || !cardEl || !cardSettled) return;
  let c = null;
  try { c = vitroCoverOf(cardEl); } catch (e) { c = null; }
  const key = c ? [c.x, c.y, c.w, c.h].concat(c.r).join(',') : '';
  if (key === vitroCoverKey) return;
  vitroCoverKey = key;
  sendBridge(c ? Object.assign({ type: 'cover' }, c) : { type: 'cover' });
}
// What the resize observer watches of the card besides #mount: its element, its ha-card and that card's element children
// (or its shadow root's, with no ha-card), where a part that draws late (a chart's legend) grows. At most 32 children.
function vitroCardHolder(el) {
  const root = el && el.shadowRoot;
  const card = root && typeof root.querySelector === 'function' ? root.querySelector('ha-card') : null;
  return card || root;
}
function vitroCardBoxes(el, holder) {
  if (!el || el.nodeType !== 1) return [];
  const boxes = [el];
  if (holder && holder !== el.shadowRoot) boxes.push(holder);
  const kids = holder && holder.children ? Array.from(holder.children).slice(0, 32) : [];
  for (const k of kids) if (k && k.nodeType === 1) boxes.push(k);
  return boxes;
}
let watchCard = () => {};
function wireResize() {
  resizeWired = true;
  const mount = document.getElementById('mount');
  let timer = null;
  let lastH = -1;
  let lastMin = -1;
  let lastEnd = 0;
  let lastBottom = 0;
  const reportSize = () => {
    timer = null;
    // To a hundredth of a CSS px: the panel rounds it to its own pixels, as the browser places what comes under it.
    const h = Math.max(0, Math.ceil((mount.getBoundingClientRect().height || 0) * 100) / 100);
    // 0 px before the card's first render is a card that hasn't drawn yet: reporting it would collapse the island
    // and flash. After it, 0 px is a card that draws nothing (a wrapper with no match), which HA gives no height.
    if (h === 0 && !cardSettled) return;
    watchCard();
    const minW = wantMinContent ? vitroMinContentWidth(mount) : -1;
    // Read after the height: the layout is clean by then, so it costs no second one. The page's direction is its
    // language's (`<html dir>`).
    const end = VITRO_FILL ? 0 : vitroOverflowEnd(mount, document.dir);
    // How far it runs past the bottom of a fixed grid slot: the panel's view of the page reaches that far below it.
    const bottom = VITRO_FILL ? 0 : vitroOverflowBottom(mount, VITRO_LAYOUT === 'grid' && vitroSlotFixed);
    // Its card's box changes with the island's, with no update to draw (a rotation, a slot that narrows, a reflow):
    // the panel hears where it is opaque now, or it leaves out the spill where a larger box no longer covers.
    vitroReportCover();
    if (h === lastH && minW === lastMin && end === lastEnd && bottom === lastBottom) return;
    const msg = minW >= 0 ? { type: 'resize', height: h, minWidth: minW } : { type: 'resize', height: h };
    if (end !== lastEnd) {
      // The panel resizes the view for it: the card keeps its width until the panel's answer ('overflow').
      vitroPinMount(mount);
      msg.overflowPinned = true;
    } else if (vitroMountPinned) {
      // Still held at its width: the pin's answer never came (the bridge it went on closed unread). Asked again.
      msg.overflowPinned = true;
    }
    lastH = h;
    lastMin = minW;
    lastEnd = end;
    lastBottom = bottom;
    msg.overflowEnd = end;
    msg.overflowBottom = bottom;
    // Sent on an open bridge only, like the reports above: one that opens later measures it again (resizeAgain).
    sendIfOpen(msg);
  };
  // Wait for 50 ms of quiet, but keep measuring even when children change on every frame.
  let deadline = 0;
  const scheduleResize = () => {
    const now = globalThis.performance?.now() ?? Date.now();
    if (timer === null) deadline = now + 250;
    else if (now >= deadline) return; // The pending report is already due.
    else clearTimeout(timer);
    timer = setTimeout(reportSize, Math.min(50, deadline - now));
  };
  const observer = window.ResizeObserver ? new ResizeObserver(() => scheduleResize()) : null;
  if (observer) observer.observe(mount);
  // The card's own boxes too (vitroCardBoxes), kept current at each report: a fixed slot's #mount never resizes, so
  // content that grows late inside the card (a chart's legend after the settle's last recheck) was measured only on
  // the card's next update.
  // A new child can overflow a fixed box without any of the observed boxes changing size.
  let children = !VITRO_FILL && observer && window.MutationObserver ? new MutationObserver(scheduleResize) : null;
  let holder = null;
  if (children) window.addEventListener('pagehide', (event) => {
    if (event.persisted) return;
    children?.disconnect();
    children = null;
  });
  let observed = [];
  watchCard = () => {
    if (!observer || VITRO_FILL) return;
    const next = vitroCardHolder(cardEl);
    if (children && next !== holder) {
      children.disconnect();
      if (next) children.observe(next, { childList: true });
    }
    holder = next;
    const now = vitroCardBoxes(cardEl, holder);
    for (const b of observed) if (!now.includes(b) && typeof observer.unobserve === 'function') observer.unobserve(b);
    for (const b of now) if (!observed.includes(b)) observer.observe(b);
    observed = now;
  };
  // A new bridge (vitroReannounce): the size is reported again, whatever it is. Its reach past the end isn't new, so the
  // report pins nothing, unless the card is still held at its width (vitroMountPinned).
  resizeAgain = () => {
    lastH = -1;
    scheduleResize();
  };
  // force: report even what's unchanged (a minContent request).
  resizeNow = (force) => {
    if (force === true) lastMin = -2;
    scheduleResize();
  };
  // Now, in place of a scheduled report: the card has drawn its update (vitroAfterUpdate).
  resizeMeasure = () => {
    if (timer) { clearTimeout(timer); timer = null; }
    reportSize();
  };
  scheduleResize();
  // A web font that arrives after the first report (Inter, which a Glass theme names) changes the widths of the card's
  // text, so its min-content, though #mount doesn't resize: the panel sized a layout-card's `1fr` column by Roboto's
  // narrower measure, 7 css px under HA's for Mushroom's lock card ("Front Door Lock": Inter 108 px, Roboto about 100).
  // `loadingdone` fires for every batch that finishes, and `ready` covers the ones already under way.
  if (document.fonts) {
    const fontsMoved = () => { if (resizeNow) resizeNow(true); };
    if (document.fonts.addEventListener) document.fonts.addEventListener('loadingdone', fontsMoved);
    if (document.fonts.ready && document.fonts.ready.then) document.fonts.ready.then(fontsMoved);
  }
}
// stack-in-card 0.2.0's style on each card it holds (its _updateChildren and _updateStyle), when this island is one
// of them (the panel's `stack` in its theme message, null otherwise): inline on the card's ha-card, `box-shadow:
// none` and `border-radius: 0` once the card has rendered, and `background: transparent` half a second later (unless
// a `keep` option or the card's `--keep-background: true` says otherwise). Inline, so card_mod's own sheet can't bring
// them back, as in HA. A card that holds its cards in a #root or #card (a stack of its own) gets it on each of them.
// vertical-stack-in-card 1.1.4's style (`vsic` in the panel's `stack`, vertical-stack-in-card.js:229-278) walks the
// same way but sets `box-shadow: none; border: none` once, and `border-radius: 0` only on an ha-card that isn't in a
// shadow root; the fill stays.
let vitroStackKeep = null;
// Each element stack-in-card's style is on, with its own inline values from before: they come back when the style
// changes or goes. An element the card dropped from the page is forgotten.
const vitroStackStyled = new Map();
// Saved and put back as longhands: a shorthand reads empty when only some of its longhands are set (an element's own
// `margin-top` alone), and putting that back would drop them.
const VITRO_STACK_PROPS = [
  'box-shadow',
  'background-color', 'background-image', 'background-position-x', 'background-position-y', 'background-size',
  'background-repeat', 'background-attachment', 'background-origin', 'background-clip',
  'border-top-left-radius', 'border-top-right-radius', 'border-bottom-right-radius', 'border-bottom-left-radius',
  'margin-top', 'margin-right', 'margin-bottom', 'margin-left',
  'border-top-width', 'border-right-width', 'border-bottom-width', 'border-left-width',
  'border-top-style', 'border-right-style', 'border-bottom-style', 'border-left-style',
  'border-top-color', 'border-right-color', 'border-bottom-color', 'border-left-color',
  'border-image-source', 'border-image-slice', 'border-image-width', 'border-image-outset', 'border-image-repeat',
];
function vitroStackRemember(e) {
  if (!vitroStackStyled.has(e)) vitroStackStyled.set(e, VITRO_STACK_PROPS.map((p) => [p, e.style.getPropertyValue(p), e.style.getPropertyPriority(p)]));
}
function vitroStackRestore() {
  vitroStackStyled.forEach((saved, e) => {
    for (const [p, v, priority] of saved) { if (v) e.style.setProperty(p, v, priority); else e.style.removeProperty(p); }
  });
  vitroStackStyled.clear();
}
function vitroStackPrune() {
  vitroStackStyled.forEach((_, e) => { if (!e.isConnected) vitroStackStyled.delete(e); });
}
function vitroStackStyleOne(e, withBg, light) {
  if (!e || !e.style) return;
  vitroStackRemember(e);
  const keep = vitroStackKeep || {};
  if (keep.vsic) {
    e.style.boxShadow = 'none';
    if (light) e.style.borderRadius = '0';
    e.style.border = 'none';
    return;
  }
  if (!keep.box_shadow) e.style.boxShadow = 'none';
  if (!keep.background && withBg && getComputedStyle(e).getPropertyValue('--keep-background').trim() !== 'true') e.style.background = 'transparent';
  if (!keep.border_radius) e.style.borderRadius = '0';
}
function vitroStackChildren(e, withBg, depth) {
  if (!e || depth > 8) return;
  const visit = (root) => root.childNodes.forEach((c) => {
    if (c.tagName === 'STACK-IN-CARD' && !(vitroStackKeep && vitroStackKeep.vsic)) return;
    if (c.style && !(vitroStackKeep && vitroStackKeep.margin)) { vitroStackRemember(c); c.style.margin = '0px'; }
    vitroStackWait(c, withBg, depth + 1);
  });
  if (e.shadowRoot) {
    const card = e.shadowRoot.querySelector('ha-card');
    if (card) { vitroStackStyleOne(card, withBg); return; }
    const root = e.shadowRoot.getElementById('root') || e.shadowRoot.getElementById('card');
    if (root) visit(root);
  } else {
    if (typeof e.querySelector === 'function') { const card = e.querySelector('ha-card'); if (card) vitroStackStyleOne(card, withBg, true); }
    if (e.childNodes) visit(e);
  }
}
// Bumped whenever the stack's style is put back (other options, or no stack): a walk still waiting on a card's
// update from before then styles nothing.
let vitroStackGen = 0;
function vitroStackWait(e, withBg, depth) {
  const gen = vitroStackGen;
  const done = e && e.updateComplete && typeof e.updateComplete.then === 'function' ? e.updateComplete : Promise.resolve();
  Promise.resolve(done).catch(() => {}).then(() => {
    if (gen !== vitroStackGen || !vitroStackKeep) return;
    vitroStackChildren(e, withBg, depth || 0);
  });
}
// The `keep` options and the card the style was last put on: the same again (a theme message that changed nothing
// about the stack) only refreshes it, with no half second of the card's own background.
let vitroStackAppliedKey = null;
let vitroStackAppliedEl = null;
let vitroStackBg = false;
function vitroStackStyleCard(el) {
  if (!el) return;
  const key = vitroStackKeep ? JSON.stringify(vitroStackKeep) : null;
  if (key === vitroStackAppliedKey && el === vitroStackAppliedEl) { vitroStackRefresh(); return; }
  // Other options, or no longer a stack's card (a page handed to another build): the card's own look back first,
  // and no walk still waiting styles it again.
  vitroStackGen += 1;
  vitroStackRestore();
  vitroStackBg = false;
  vitroStackAppliedKey = key;
  vitroStackAppliedEl = el;
  if (!vitroStackKeep) return;
  vitroStackWait(el, false, 0);
  setTimeout(() => {
    if (!vitroStackKeep || cardEl !== el || vitroStackAppliedKey !== key) return;
    vitroStackBg = true;
    vitroStackWait(el, true, 0);
    // Its card's fill is transparent now: the panel hears it (vitroReportCover) once it is drawn.
    vitroAfterUpdate();
  }, 500);
}
// The style again after each update the card gets (a card may draw a new ha-card), once per update, after it renders.
let vitroStackQueued = false;
function vitroStackRefresh() {
  if (!vitroStackKeep || !cardEl || vitroStackQueued) return;
  vitroStackQueued = true;
  const el = cardEl;
  Promise.resolve().then(() => {
    vitroStackQueued = false;
    if (!vitroStackKeep || cardEl !== el) return;
    vitroStackPrune();
    vitroStackWait(el, vitroStackBg, 0);
  });
}
// How card-mod styles the island's own card, as HA's hui-card patch has it (patch/hui-card.ts, `_add_card_mod`): the
// card's card_mod applied on the card itself, into its shadow root, once card-mod is defined, whenever card-mod's
// script arrived. On HA's page that is the only way a dashboard card is styled: card-mod's ha-card patch returns for a
// card in a hui-card (the ha-card shim above leaves this card to it, as `__vitroIslandCard`).
function vitroCardModHook(el) {
  customElements.whenDefined('card-mod').then(() => setTimeout(() => {
    if (cardEl !== el || (el._cardMod && el._cardMod.length)) return;
    const CardMod = customElements.get('card-mod');
    const apply = CardMod && CardMod.applyToElement;
    if (typeof apply !== 'function') return;
    const cls = 'type-' + String(cfg.type || '').replace(':', '-');
    try { Promise.resolve(apply(el, 'card', cfg.card_mod, { config: cfg }, true, cls)).catch(() => {}).then(() => vitroAfterUpdate()); } catch (e) {}
  }, 0));
}
// The card's plain card_mod style without card-mod in the page (VITRO_CARD_MOD_STYLE): a <style> in the card's shadow
// root, where card-mod puts a plain style, so `ha-card { ... }` reaches the card's own ha-card past its :host rules
// and `:host` the card (#1042). A card without a shadow root gets it in the page's head.
function vitroCardModFallback(el) {
  if (!VITRO_CARD_MOD_STYLE) return;
  const put = () => {
    if (cardEl !== el || el.__vitroCardModStyle) return;
    const root = el.shadowRoot || document.head;
    const style = document.createElement('style');
    style.textContent = VITRO_CARD_MOD_STYLE;
    root.appendChild(style);
    el.__vitroCardModStyle = style;
    vitroAfterUpdate();
  };
  if (el.shadowRoot) put();
  Promise.resolve(el.updateComplete).then(put, put);
}
// Set once the card had its first render (its updateComplete, or a second after it was made): a 0 px card from then
// on draws nothing, and its island collapses.
let cardSettled = false;
// Where the page is with its card, for whoever drives it from outside (the parity harness's island-shot.mjs, which
// can't see this module's variables): the card settled (its sizes sent), HA's error card stands in (no card to
// settle: its setConfig refused the config), the page shows its "Connection lost" note while no states arrive (no
// card yet), or the frontend watch reported. Read only.
const vitroIslandState = window.__vitroIsland = { settled: false, settledAt: 0, error: false, waiting: false, needsFrontend: false };
let resizeNow = null;
let resizeMeasure = null;
const CARD_SETTLE_MS = 1000;
function settleCard(el) {
  const first = el && el.updateComplete && typeof el.updateComplete.then === 'function' ? el.updateComplete : sleep(CARD_SETTLE_MS);
  Promise.race([Promise.resolve(first).catch(() => {}), sleep(CARD_SETTLE_MS)]).then(() => {
    cardSettled = true;
    vitroIslandState.settled = true;
    // The monotonic clock (Date stands still in the parity harness's shots); none in the contract test's sandbox.
    vitroIslandState.settledAt = typeof performance !== 'undefined' ? performance.now() : 0;
    vitroReportGrid(el);
    if (resizeNow) resizeNow();
    // How its card is drawn, now and as card-mod's late styles land (it applies them as its element connects).
    vitroReportCover();
    // Its size too: a card that draws late inside a fixed slot (a chart's legend once the chart has rendered) runs past
    // its bottom without resizing #mount. The resize observer watches the card's own boxes for that as well
    // (vitroCardBoxes); these rechecks catch what grows deeper inside. reportSize reads the cover as well.
    for (const ms of VITRO_COVER_RECHECK_MS) setTimeout(() => { if (cardEl === el) { if (resizeNow && !VITRO_FILL) resizeNow(); else vitroReportCover(); } }, ms);
    vitroCardSize(el).then((size) => {
      const n = Number(size);
      vitroSay({ type: 'cardSize', size: Number.isFinite(n) && n >= 0 ? n : 1 });
    });
  });
}
// hui-grid-section's `--row-size` and `--column-size` on the card's slot, set only when HA sets them (a number).
function vitroSlotVar(el, name, v) {
  const n = Number(v);
  if (v !== null && v !== undefined && Number.isFinite(n)) el.style.setProperty(name, String(n));
  else el.style.removeProperty(name);
}
// hui-card's getElementGridOptions, which HA's grid section sizes the card's slot by: the card's getGridOptions()
// (`|| {}`: some return undefined), else its old getLayoutOptions() migrated (columns and their bounds x 3), else
// none. Only in a sections grid, the one layout that asks; sent when it changes.
let vitroGridSent = null;
function vitroGridOptions(el) {
  try {
    if (typeof el.getGridOptions === 'function') return el.getGridOptions() || {};
    if (typeof el.getLayoutOptions === 'function') {
      const o = el.getLayoutOptions() || {};
      const x3 = (v) => (typeof v === 'number' ? v * 3 : v);
      const out = { columns: x3(o.grid_columns), max_columns: x3(o.grid_max_columns), min_columns: x3(o.grid_min_columns),
        rows: o.grid_rows, max_rows: o.grid_max_rows, min_rows: o.grid_min_rows };
      for (const k of Object.keys(out)) if (out[k] === undefined) delete out[k];
      return out;
    }
  } catch (e) {}
  return {};
}
function vitroReportGrid(el) {
  if (VITRO_LAYOUT !== 'grid' || !el || el !== cardEl) return;
  const options = vitroGridOptions(el);
  let text;
  try { text = JSON.stringify(options); } catch (e) { return; }
  if (text === vitroGridSent) return;
  vitroGridSent = text;
  // Sent on an open bridge only: one that opens later hears it as it opens (vitroReannounce).
  sendIfOpen({ type: 'gridOptions', options });
}
// HA's computeCardSize, the weight its masonry view places a card by: the card's getCardSize(), 1 when it throws, has
// none, or takes more than 500 ms.
function vitroCardSize(el) {
  if (!el || typeof el.getCardSize !== 'function') return Promise.resolve(1);
  try {
    return Promise.race([Promise.resolve(el.getCardSize()), sleep(500).then(() => { throw new Error('timeout'); })]).catch(() => 1);
  } catch (e) {
    return Promise.resolve(1);
  }
}
boot();
