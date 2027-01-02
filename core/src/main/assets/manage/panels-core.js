/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The All panels page's logic, without the page (#466): which of Home Assistant's devices are panels, which of
// them may have the token, and what copying one panel's settings to another would change. panels.js draws it;
// node --test checks it.

// ManagePages supplies these in the panel's language. Insert each value once, as text.
export const words = {};
export function fill(template, args) {
  return template.replace(/\{(\w+)\}/g, (_, key) => args[key]);
}

/** The Manage page's port: Home Assistant's "Visit" link on a panel's device page points there. */
export const PORT = '8099';

/**
 * HA's login page for this page, as a browser-side OAuth client (HA's IndieAuth: same origin, nothing fetched),
 * with PKCE: [challenge] is [pkceChallenge] of the verifier the tab keeps for the code's exchange.
 */
export function authorizeUrl(ha, origin, state, challenge) {
  const q = new URLSearchParams({ response_type: 'code', client_id: origin + '/', redirect_uri: origin + '/panels', state,
    code_challenge: challenge, code_challenge_method: 'S256' });
  return ha.replace(/\/+$/, '') + '/auth/authorize?' + q;
}

/** [bytes] as base64url without padding (RFC 7636's encoding). */
export function base64url(bytes) {
  let bin = '';
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** PKCE's S256 challenge for [verifier]: base64url(SHA-256(verifier)). */
export function pkceChallenge(verifier) {
  return base64url(sha256(new TextEncoder().encode(verifier)));
}

const K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
  0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
  0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
  0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

/**
 * SHA-256 of [data] (a Uint8Array). The page is plain http on the LAN, which browsers don't count as a secure
 * context, so `crypto.subtle` isn't there for PKCE.
 */
export function sha256(data) {
  const n = data.length;
  const padded = new Uint8Array(((n + 9 + 63) >> 6) << 6);
  padded.set(data);
  padded[n] = 0x80;
  const dv = new DataView(padded.buffer);
  dv.setUint32(padded.length - 8, Math.floor(n / 0x20000000));
  dv.setUint32(padded.length - 4, (n << 3) >>> 0);
  const h = new Uint32Array([0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19]);
  const w = new Uint32Array(64);
  const rotr = (x, r) => (x >>> r) | (x << (32 - r));
  for (let off = 0; off < padded.length; off += 64) {
    for (let i = 0; i < 16; i++) w[i] = dv.getUint32(off + i * 4);
    for (let i = 16; i < 64; i++) {
      const s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3);
      const s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10);
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
    }
    let [a, b, c, d, e, f, g, hh] = h;
    for (let i = 0; i < 64; i++) {
      const t1 = (hh + (rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i]) >>> 0;
      const t2 = ((rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) + ((a & b) ^ (a & c) ^ (b & c))) >>> 0;
      hh = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
  }
  const out = new Uint8Array(32);
  const ov = new DataView(out.buffer);
  for (let i = 0; i < 8; i++) ov.setUint32(i * 4, h[i]);
  return out;
}

/** A device's "Visit" link as a panel's Manage page (`http://<host>:8099`), or null. */
export function manageOrigin(url) {
  try {
    const u = new URL(url);
    if (u.protocol !== 'http:' || u.port !== PORT || u.username || u.password || (u.pathname !== '/' && u.pathname !== '')) return null;
    return u.origin;
  } catch {
    return null;
  }
}

/**
 * Whether [hostname] (a URL's, IPv6 in brackets) is on the local network: a private, loopback or link-local IP
 * address, `localhost` or an mDNS `.local` name. At most what the panel's API takes for a page's Origin
 * (`ManageApi.localOrigin`); it refuses a few forms that one accepts (a bare `.local`, `fec0::/10`, IPv4-mapped or
 * written-out IPv6), which only makes it stricter. Names aren't resolved. A panel elsewhere gets no question and no token: over the internet, the
 * token would cross in clear text.
 */
export function localHost(hostname) {
  const h = String(hostname || '').toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
  if (h === 'localhost' || (h.endsWith('.local') && h.length > 6)) return true;
  const v4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(h);
  if (v4) {
    const [a, b] = [Number(v4[1]), Number(v4[2])];
    if (v4.slice(1).some((x) => Number(x) > 255)) return false;
    return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254);
  }
  if (!h.includes(':') || !/^[0-9a-f:]+$/.test(h)) return false;
  if (h === '::1') return true;
  const first = h.startsWith('::') ? 0 : parseInt(h.split(':')[0], 16);
  return (first & 0xffc0) === 0xfe80 || (first & 0xfe00) === 0xfc00;
}

/**
 * The panels among Home Assistant's [devices] (`config/device_registry/list`): ESPHome devices ([entries],
 * `config_entries/get`) whose "Visit" link is a Manage page and that have a model, with their name and area
 * (`config/area_registry/list`). [selfHost]: this page's host, which marks the panel the page is on. This panel
 * first, then by area and name. A panel here gets the token only once its [hello] matches ([readPanel]).
 */
export function panelsFrom(devices, areas, selfHost, entries) {
  const area = new Map((areas || []).map((a) => [a.area_id, a.name]));
  const esphome = new Set((entries || []).filter((e) => e.domain === 'esphome').map((e) => e.entry_id));
  const seen = new Set();
  const out = [];
  for (const d of devices || []) {
    if (d.disabled_by || d.entry_type === 'service' || !d.model) continue;
    if (!(d.config_entries || []).some((id) => esphome.has(id))) continue;
    const origin = manageOrigin(d.configuration_url);
    if (!origin || seen.has(origin)) continue;
    seen.add(origin);
    const host = new URL(origin).host;
    out.push({ id: d.id, name: d.name_by_user || d.name || host, area: area.get(d.area_id) || '', origin, host, model: d.model,
      local: localHost(new URL(origin).hostname), self: host === selfHost });
  }
  return out.sort((a, b) => (b.self - a.self) || a.area.localeCompare(b.area) || a.name.localeCompare(b.name));
}

/** "Screen › Turn off when idle": a setting's place, from its section's title and its key. */
export function label(section, key) {
  return section.title + ' › ' + (key === 'on' ? words.onOff : key.split('/').join(' › '));
}

/** Whether [item], as the other panel has it, can take [value]: an option it lists, a choice, a number in range. */
export function accepts(item, value) {
  switch (item.kind) {
    case 'choice': return (item.options || []).some((o) => o[0] === value);
    // One of its choices, or what it takes from elsewhere (`min` to `max`: Home Assistant's number for it).
    case 'duration': return (item.choices || []).includes(Number(value)) ||
      item.max != null && /^\d+$/.test(value) && Number(value) >= Number(item.min) && Number(value) <= Number(item.max);
    case 'slider': {
      const n = Number(value);
      const [min, max, step] = [Number(item.min), Number(item.max), Number(item.step)];
      if (!Number.isFinite(n) || n < min - 1e-4 || n > max + 1e-4) return false;
      // On the other panel's steps too: it would snap anything else to its nearest step, and the copy would be wrong.
      if (!(step > 0)) return true;
      const k = (n - min) / step;
      return Math.abs(k - Math.round(k)) < 1e-4;
    }
    case 'switch': return value === 'on' || value === 'off';
    default: return true;
  }
}

/**
 * The Screen page's [items] for a panel with a sleep mode ([theirs]), or for one from before it (none). What the screen did
 * goes along, by [items]' own sleep mode or, from before it, by the time: above 0 it turned off, at 0 it stayed on.
 * Where there's a sleep mode it says all that, so neither the old switch for waking nor Never goes along: they would change
 * it again. Elsewhere the old switch goes only where it says the same as the time: "off" kept the screen on whatever the
 * time, and "on" would let a screen turn off that stayed on by its time. A backup does the same (SettingsBackup.kt).
 * From a panel that dims to one that can't ([cantDim]) none of it goes: its time alone would turn the other screen off.
 */
function asleep(items, theirs) {
  const said = (key) => (items.find((i) => i.key === key) || {}).value;
  const own = said('sleep_mode');
  const time = said('Turn off when idle');
  const mode = own ?? (time == null ? null : Number(time) > 0 ? 'off' : 'none');
  if (mode == null) return items;
  const wake = (i) => i.key === "Wake when someone's near";
  if (!theirs) return items.filter((i) => !wake(i) || (i.value === 'off') === (mode === 'none'));
  const left = items.filter((i) => !wake(i) && !(i.key === 'Turn off when idle' && (mode === 'none' || i.value === '0')));
  const option = (theirs.options || []).find((o) => o[0] === mode);
  return own != null || !option ? left : [{ ...theirs, value: mode, shown: option[1] }, ...left];
}

const SLEEPS = new Set(['sleep_mode', 'Turn off when idle', "Wake when someone's near"]);
/** [items] dim their screen with nobody there, and the other panel, whose sleep mode is [theirs], doesn't know how. */
const cantDim = (items, theirs) => items.some((i) => i.key === 'sleep_mode' && i.value === 'dim') && !(theirs?.options || []).some((o) => o[0] === 'dim');

/** Match the stable Assist key and its 1.3 beta spelling. Writes use the receiving panel's own key. */
export function copyKey(section, key) {
  return section === 'assist' && key === 'sounds/wake-sound' ? 'On screen/Wake sound' : key;
}

/** A setting's place, the same whichever spelling of its key a panel has. */
export const idOf = (r) => r.section + '\n' + copyKey(r.section, r.key);

/** What a person picked from [rows] and the values they saw, by [idOf]: a panel may spell a key another way once it comes up. */
export const chosenOf = (rows) => new Map(rows.map((r) => [idOf(r), r.value]));
/** [row] is one of [chosen] ([chosenOf]), at the value the person saw. */
export const isChosen = (chosen, row) => chosen.has(idOf(row)) && chosen.get(idOf(row)) === row.value;

/** The theme: saving one of the custom colors picks the Custom one, so what sets both sets it last (ManageApi.setLast). */
export const THEME = { section: 'appearance', key: 'Theme/Theme' };
const isTheme = (r) => idOf(r) === idOf(THEME);
export const themeOf = (settings) => settings?.sections.find((s) => s.id === THEME.section)?.items.find((i) => i.key === THEME.key)?.value;

/** What the screen does with nobody there. A time to turn off after ([isIdle]) takes it out of None as it's saved (CoreSettings.apiRows). */
const SLEEP = { section: 'screen', key: 'sleep_mode' };
const isIdle = (r) => r.section === SLEEP.section && r.key === 'Turn off when idle';
const sleepOf = (settings) => settings?.sections.find((s) => s.id === SLEEP.section)?.items.find((i) => i.key === SLEEP.key)?.value;

/**
 * The app's own sections: they list all they have, but for the brightness set by hand and, on an older version, the
 * screensaver's rows while none is picked ([comesUp]). What they bring up is there as soon as they're read again.
 */
const OWN_SECTIONS = new Set(['dashboard', 'labs', 'screen', 'sound', 'appearance', 'network', 'security', 'device']);
/** Whether one of [changes] (`send` rows, each with what's there now as `was`) can bring up what [to] doesn't show now. */
const comesUp = (section, key, changes) => {
  if (!OWN_SECTIONS.has(section)) return changes.some((r) => r.section === section);
  const on = (switched, was) => changes.some((r) => r.section === section && r.key === switched && r.was === was);
  return section === 'screen' && (key === 'Brightness' ? on('Auto brightness', 'on') : key.startsWith('screensaver_') && on('screensaver', ''));
};

/** Why [item] of [section] stays each panel's own (`copy: false`), in words. By what it is, so an older panel's gets its reason too. */
export function ownReason(section, { key, kind }) {
  if (section === 'dashboard') return kind === 'text' ? words.own : words.ownDashboard;
  if (section === 'screen' && kind === 'choice') return words.ownRotation;
  if (kind === 'switch' || /(^|\/)relay-\d+$/.test(key)) return words.ownRelay;
  return /(^|\/)(reply-speaker|after-question)$/.test(key) ? words.ownSpeaker : words.ownOther;
}

/**
 * What copying [from]'s settings to [to] would do, both as `/manage/api/settings` answers. Each of [from]'s
 * settings is one of:
 * - `send`: [to] has it, with another value it can take;
 * - `with`: [to] doesn't show it now, and another change to the same section may bring it up (a pane that's off, a shard's
 *   rows for the source it uses): picked along, [copyOver] sends it once it's there;
 * - `missing`: [to]'s version or hardware doesn't have it, so it is never sent;
 * - `cant`: [to] has it, but not that value (an option its version lacks), so it is never sent;
 * - `cantDim`: [from] dims its screen with nobody there and [to] can't, so what [to]'s does stays as it is;
 * - `skip`: a sign-in, whose password never leaves a panel;
 * - `own`: that panel's own (`copy: false`), never copied, with why (`why`, [ownReason]).
 * [same] counts the ones that already match, and [kept] says which. The theme comes last in its section. Nothing on [to] that [from] lacks is touched, apart from [asleep]'s.
 */
export function plan(from, to) {
  const theirs = new Map();
  for (const s of to.sections) for (const i of s.items) theirs.set(s.id + '\n' + copyKey(s.id, i.key), i);
  const rows = [];
  const kept = new Set();
  for (const s of from.sections) {
    const noDim = s.id === 'screen' && cantDim(s.items, theirs.get('screen\nsleep_mode'));
    for (const i of s.id === 'screen' && !noDim ? asleep(s.items, theirs.get('screen\nsleep_mode')) : s.items) {
      const t = theirs.get(s.id + '\n' + copyKey(s.id, i.key));
      const row = { section: s.id, key: t?.key ?? i.key, kind: i.kind, label: label(s, i.path ?? i.key), from: i.shown ?? '' };
      if (noDim && SLEEPS.has(i.key)) { if (i.key === 'sleep_mode') rows.push({ ...row, state: 'cantDim' }); }
      // Its Home Assistant address, for one: the 2026-11-18 panel run signed a dashboard out.
      else if (i.copy === false || (t && t.copy === false)) rows.push({ ...row, state: 'own', why: ownReason(s.id, t ?? i) });
      else if (i.kind === 'sign-in' && (!t ? !OWN_SECTIONS.has(s.id) : t.kind === i.kind)) rows.push({ ...row, state: 'skip' });
      else if (!t || t.kind !== i.kind) rows.push({ ...row, state: 'missing' });
      else if (t.value === i.value) kept.add(idOf(row));
      else if (!accepts(t, i.value)) rows.push({ ...row, state: 'cant', to: t.shown ?? '' });
      else rows.push({ ...row, state: 'send', value: i.value, was: t.value, to: t.shown ?? '' });
    }
  }
  const changes = rows.filter((r) => r.state === 'send');
  for (const r of rows) if (r.state === 'missing' && comesUp(r.section, r.key, changes)) r.state = 'with';
  // What it would set, once it's there: the page remembers what a person saw by it ([picks]).
  const has = new Map(from.sections.flatMap((s) => s.items.map((i) => [idOf({ section: s.id, key: i.key }), i.value])));
  for (const r of rows) if (r.state === 'with') r.value = has.get(idOf(r));
  const theme = rows.findIndex(isTheme);
  const end = rows.map((r) => r.section).lastIndexOf(THEME.section);
  if (theme >= 0) rows.splice(end, 0, ...rows.splice(theme, 1));
  return { rows, same: kept.size, kept };
}

/**
 * Which of [rows] (from [plan], `send`) are checked, as a Map of `section\nkey` to `{ value, on }`. [was]: the Map from the
 * last time these two panels showed, or null the first time: then every difference is checked. Later a row stays as the person
 * left it, and one that's new, or would send another value than they saw, comes unchecked.
 */
export function picks(was, rows) {
  return new Map(rows.map((r) => {
    const id = r.section + '\n' + r.key;
    const { value } = r;
    const old = was?.get(id);
    return [id, old && old.value === value ? old : { value, on: !was }];
  }));
}

/** [p] as [panels] has it now, by its address: every check replaces the ones in the list. */
export const current = (panels, p) => p && (panels.find((x) => x.origin === p.origin) ?? p);

/** The two panels a copy is between, as [panels] has them now: [from] and [to], or others that are up. Never the same one twice. */
export function pair(panels, from, to) {
  const up = panels.filter(usable);
  const a = current(panels, from) ?? up[0];
  const b = current(panels, to);
  return [a, b && b.origin !== a?.origin ? b : up.find((p) => p.origin !== a?.origin)];
}

/** A panel's answer to a change, as the page says it: done, still applying, asks first, or why not. */
export function outcome(status, body) {
  if (status === 200) return { state: 'done', restart: !!(body && body.restart) };
  if (status === 202) return { state: 'pending' };
  if (status === 409 && body && body.ask) return { state: 'ask', ask: body.ask };
  if (status === 404 && body && body.missing) return { state: 'failed', why: words.missing };
  return { state: 'failed', why: (body && body.problem) || fill(words.notTaken, { status }) };
}

/**
 * Whether [p]'s token-free hello (`/manage/api/hello`) says it is the Glassworks panel Home Assistant lists at its
 * address: the same model as the registry's. Only then does the page send it the token.
 */
export function hello(p, body) {
  return !!(body && body.glassworks === true && typeof body.model === 'string' && body.model === p.model);
}


/**
 * How long the settings read may take. Longer than hello's: the panel asks its own Home Assistant first, which can
 * take seconds when that address is slow (a stalled IPv6 connect, seen on the Pixel Tablet on 2026-11-18).
 */
export const SETTINGS_MS = 15_000;

/**
 * How long a write may take: longer than the panel's own wait for a save (`ManageServer.SAVE_WAIT_MS`, 20 s, after
 * which it answers "still applying"), plus its sign-in check and the answer (CodeRabbit on #488).
 */
export const WRITE_MS = 30_000;

/** How many times a call that answers 503 with Retry-After is made in all, and the longest it waits in all, in s. */
export const TRIES = 3;
export const MAX_WAIT_S = 5;

/**
 * [call] again while it answers 503 with Retry-After (a panel still asking Home Assistant about other sign-ins),
 * at most [TRIES] times in all, waiting what it asks, but [MAX_WAIT_S] s at most in all per request: one busy panel
 * can't hold the page (it waits for every panel) much past its own timeouts. A copy of N settings makes N requests,
 * so it can wait up to N × [MAX_WAIT_S] s. The last answer otherwise.
 */
export async function retrying(call, sleep = (ms) => new Promise((ok) => setTimeout(ok, ms)), stop = () => false) {
  let left = MAX_WAIT_S;
  let r;
  for (let i = 1; ; i++) {
    // Signed out during the wait: no further try; the last answer stands (CodeRabbit on #488).
    if (i > 1 && stop()) return r;
    r = await call();
    const header = r.status === 503 && r.headers ? r.headers.get('Retry-After') : null;
    const after = header == null || String(header).trim() === '' ? NaN : Number(header);
    if (i >= TRIES || !Number.isFinite(after) || after < 0 || left <= 0) return r;
    const wait = Math.min(after, left);
    left -= wait;
    await sleep(wait * 1000);
  }
}

/**
 * Whether the page may send [p] its token or a change: on the local network, trusted ([readPanel] passed its hello)
 * and with settings it read. Every path that sends the token checks this, not only [readPanel].
 */
export function usable(p) {
  return !!(p && p.local === true && p.trusted === true && p.settings);
}

/**
 * [p]'s settings, or why not, each step within [ms]: a panel that's down shows as down, the rest carry on. Nothing
 * for a panel off the local network ([localHost]). Then the token-free [hello]; the token goes only to a panel that
 * passes it, and [p] comes back `trusted` then. A busy panel's 503 is tried again ([retrying]).
 */
export async function readPanel(p, access, fetchFn = fetch, ms = 6_000, sleep = undefined, settingsMs = SETTINGS_MS, stop = () => false) {
  if (p.local !== true) return { ...p, trusted: false, reach: { state: 'remote', why: words.remote }, settings: null };
  const get = (path, headers, timeout) => retrying(() => timed(fetchFn, p.origin + path, { headers }, timeout), sleep, stop);
  let hi;
  try {
    // Hello never answers 503 (it asks Home Assistant nothing), so only the settings read can wait: one read stays
    // within its timeouts plus [MAX_WAIT_S] s.
    hi = await get('/manage/api/hello', {}, ms);
  } catch {
    return { ...p, trusted: false, reach: { state: 'down', why: words.down }, settings: null };
  }
  if (!hello(p, hi.body)) return { ...p, trusted: false, reach: { state: 'stranger', why: words.stranger }, settings: null };
  // Signed out while hello was on its way: the token goes nowhere after a sign-out (CodeRabbit on #534).
  if (stop()) return { ...p, trusted: true, reach: { state: 'unchecked', why: words.unchecked }, settings: null };
  // It answered hello, so from here on it is reachable: whatever goes wrong is said as what it is, never Down.
  try {
    const r = await get('/manage/api/settings', { Authorization: 'Bearer ' + access }, settingsMs);
    const reach = reachability(r.status, r.body);
    return { ...p, trusted: true, reach, settings: reach.state === 'up' ? r.body : null };
  } catch {
    return { ...p, trusted: true, reach: { state: 'unchecked', why: words.unchecked }, settings: null };
  }
}

/**
 * A panel's answer to reading its settings, as its row says it. A panel on a version from before this page
 * sends no CORS headers, so the browser can't read it at all: that reads as down ([readPanel]).
 */
export function reachability(status, body) {
  if (status === 200 && body && body.api >= 1) return { state: 'up', version: body.version };
  const problem = body && typeof body.problem === 'string' ? body.problem : '';
  // 401 means the panel's Home Assistant didn't confirm the token: unknown, expired, or Home Assistant didn't answer it.
  // `gone`: Home Assistant itself turned the token away, so it's no use to anyone any more.
  if (status === 401) return { state: 'refused', why: problem ? fill(words.refusalReason, { problem }) : words.refusal, ...(body && body.refused === true ? { gone: true } : {}) };
  if (status === 503) return { state: 'busy', why: problem || words.checking };
  return { state: 'refused', why: problem || fill(words.refusedStatus, { status }) };
}

/**
 * One setting to [p] (`POST /manage/api/settings`), as [outcome] says it. Each try gives up after [ms] ([WRITE_MS]):
 * the panel checks the sign-in and may wait for the save first. A write that timed out may still have landed, so it says so.
 */
export async function writeSetting(p, access, fields, fetchFn = fetch, ms = WRITE_MS, sleep = undefined, stop = () => false) {
  // Checked here too, not only by the caller: nothing else stands between a later caller and the token (CodeRabbit on #488).
  if (!usable(p)) return { state: 'failed', why: fill(words.untrusted, { name: p.name }) };
  try {
    const res = await retrying(() => timed(fetchFn, p.origin + '/manage/api/settings', {
      method: 'POST', headers: { Authorization: 'Bearer ' + access }, body: new URLSearchParams(fields),
    }, ms), sleep, stop);
    return outcome(res.status, res.body);
  } catch (e) {
    if (e && e.name === 'AbortError') return { state: 'failed', unreachable: true, why: fill(words.writeTimeout, { name: p.name }) };
    return { state: 'failed', unreachable: true, why: fill(words.cantReach, { name: p.name }) };
  }
}

/**
 * [rows] (from [plan]) to [p], one at a time, as a Map of row key to [writeSetting]'s outcome. [answers]: each row's
 * one-shot question id, when the person agreed. Stops at the first write [p] didn't answer: the rest say they weren't sent.
 * [stop]: asked before each write; true ends the copy there (the person signed out).
 */
export async function copyRows(p, access, rows, answers = null, fetchFn = fetch, ms = WRITE_MS, sleep = undefined, stop = () => false) {
  const result = new Map();
  for (let i = 0; i < rows.length; i++) {
    // Signed out meanwhile: nothing more is sent with the token.
    if (stop()) break;
    const r = rows[i];
    const k = r.section + '\n' + r.key;
    const id = answers && answers.get(k);
    const o = await writeSetting(p, access, { section: r.section, key: r.key, value: r.value, ...(id ? { answer: id } : {}) }, fetchFn, ms, sleep, stop);
    result.set(k, o);
    if (o.unreachable) {
      for (const rest of rows.slice(i + 1)) result.set(rest.section + '\n' + rest.key, { state: 'failed', why: fill(words.stopped, { name: p.name }) });
      break;
    }
  }
  return result;
}

/** How often, and how long apart, a copy reads a panel again for what a change brings up: a pane starts a moment after its switch. */
const WAITS = 8;
const WAIT_MS = 400;

/**
 * [rows], the ones a person picked from [plan], from [from]'s settings to [p]: sent, and [p] read again ([read]), since a
 * change can bring up others that were picked along (`with`), or set one that matched ([kept]) to something else. Nothing
 * else is sent. It ends: a setting is sent once, and one [p] refused once more, after another went through. One that comes
 * up and asks a question of its own is returned in the result so the page can ask about it. As a restore (ManageBackup.kt).
 * Gives [copyRows]' result for the picked ones, and [p] as it was last read.
 */
export async function copyOver(from, p, access, rows, { kept = new Set(), answers = null, read, stop = () => false, write = copyRows, pause = (ms) => new Promise((ok) => setTimeout(ok, ms)) }) {
  const picked = new Map(rows.map((r) => [idOf(r), r.state]));
  const sent = new Set();
  /** The sections something was set in: only those can bring up more. */
  const changed = new Set();
  const refused = new Map();
  const result = new Map();
  const theme = themeOf(p.settings);
  // Sleep mode left out by the person: a time to turn off after doesn't change it, and stays for later. Put back right after
  // it, or a screen nobody touched for that long would go off until the rest is sent, or for good if the copy ends there.
  const stays = sleepOf(p.settings) === 'none' && !picked.has(idOf(SLEEP));
  const asleepStill = (todo) => (stays ? todo.flatMap((r) => (isIdle(r) ? [r, { ...SLEEP, value: 'none' }] : [r])) : todo);
  let colors = false;
  const due = (r) => r.state === 'send' && !sent.has(idOf(r)) && (picked.has(idOf(r)) || kept.has(idOf(r))) &&
    (!refused.has(idOf(r)) || refused.get(idOf(r)) >= 0 && refused.get(idOf(r)) < sent.size);
  let todo = rows.filter(due);
  for (let waits = WAITS; ;) {
    let gone = false;
    if (todo.length) {
      const now = await write(p, access, asleepStill(todo), answers, undefined, undefined, undefined, stop);
      gone = todo.some((r) => !now.has(r.section + '\n' + r.key)) || [...now.values()].some((o) => o.unreachable);
      for (const r of todo) {
        const o = now.get(r.section + '\n' + r.key);
        if (!o) continue;
        const id = idOf(r);
        if (o.state === 'done' || o.state === 'pending') {
          sent.add(id);
          changed.add(r.section);
          refused.delete(id);
          colors ||= r.section === THEME.section && r.kind === 'text';
        } else refused.set(id, refused.has(id) || o.state === 'ask' ? -1 : sent.size);
        if (picked.has(id)) result.set(r.section + '\n' + r.key, o);
      }
    }
    if (gone || stop()) return { result, p };
    p = await read(p);
    if (stop() || !usable(p)) return { result, p };
    const left = plan(from, p.settings).rows;
    todo = left.filter(due);
    if (todo.length) continue;
    const coming = left.some((r) => picked.has(idOf(r)) && !sent.has(idOf(r)) && changed.has(r.section) && !OWN_SECTIONS.has(r.section) && (r.state === 'with' || r.state === 'missing'));
    if (!coming || !waits--) break;
    await pause(WAIT_MS);
  }
  if (colors && !sent.has(idOf(THEME)) && await backToTheme(p, access, theme, undefined, stop)) p = await read(p);
  return { result, p };
}

/** Puts [p]'s theme back to [theme] where a custom color changed it: to [by], when that's given, and nothing later. True when it did. */
export async function backToTheme(p, access, theme, by, stop = () => false, write = writeSetting) {
  const now = themeOf(p?.settings);
  if (theme == null || now == null || now === theme || by != null && now !== by) return false;
  return (await write(p, access, { ...THEME, value: theme }, undefined, WRITE_MS, undefined, stop)).state === 'done';
}

/**
 * [fetchFn] of [url] as `{ status, headers, body }` (the body as JSON, or null), within [ms] in all: the timer stays
 * armed until the body is read, so a panel that sends headers and then stalls can't hold the page (CodeRabbit on #488).
 */
export async function timed(fetchFn, url, init, ms) {
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), ms);
  const aborted = new Promise((_, no) => c.signal.addEventListener('abort', () => no(new DOMException('The request took too long.', 'AbortError'))));
  aborted.catch(() => {});
  try {
    // No redirects: one could take the request to a host off the local network, past every check above (CodeRabbit on #488).
    const r = await Promise.race([fetchFn(url, { ...init, redirect: 'error', signal: c.signal }), aborted]);
    const body = await Promise.race([r.json().catch((e) => { if (e && e.name === 'AbortError') throw e; return null; }), aborted]);
    return { status: r.status, headers: r.headers, body };
  } finally {
    clearTimeout(t);
  }
}

/**
 * Home Assistant's `/auth/token` with [form], as its JSON, within [ms] in all (the request and its body): a stalled
 * answer can't leave a copy's controls disabled (CodeRabbit on #488). Throws an Error whose message the page shows.
 */
export async function tokenRequest(ha, form, fetchFn = fetch, ms = TOKEN_MS) {
  let r;
  try {
    r = await timed(fetchFn, ha + '/auth/token', { method: 'POST', body: new URLSearchParams(form) }, ms);
  } catch (e) {
    // No answer: the sign-in may be fine, so the tab keeps it and tries again (CodeRabbit on #534).
    throw Object.assign(new Error(e && e.name === 'AbortError' ? words.timeout : words.unavailable), { transient: true });
  }
  if (r.status >= 500) throw Object.assign(new Error(words.noResponse), { transient: true });
  // `ended`: Home Assistant itself said this sign-in is no good (400 for a refresh token it doesn't know), which it does with
  // an `error`. The same status without one is something else's: a proxy on the way, or its ban of an address, which passes.
  if (r.status < 200 || r.status >= 300 || !r.body) throw Object.assign(new Error(words.denied), { ended: [400, 401, 403].includes(r.status) && typeof r.body?.error === 'string' });
  return r.body;
}

/**
 * Whether [problem], from asking for a token nobody clicked for, says the sign-in is over, rather than that something didn't
 * answer: then the page says so at once. An outage stays quiet; the next thing a person does says what's wrong.
 */
export const signedOutBy = (problem) => !!(problem && (problem.manageEnded || problem.stale || problem.ended));

/** How long a token exchange or refresh may take. */
export const TOKEN_MS = 15_000;

/**
 * How long the panel may take to renew its kept sign-in: one call to Home Assistant, up to its connect timeout and a
 * read timeout for the head and another for the body (10 s each), and the answer back (CodeRabbit on #534).
 */
export const ACCESS_MS = 35_000;

/** Asks Home Assistant at [ha] to drop [refresh] and every access token made from it. True only when it said yes. */
export async function revokeAt(ha, refresh, fetchFn = fetch, ms = REVOKE_MS) {
  // Its answer's status is all that counts: the timer covers the wait for it, not the (empty) body.
  const c = new AbortController();
  let t;
  const late = new Promise((_, no) => { t = setTimeout(() => { c.abort(); no(new DOMException('Home Assistant took too long.', 'AbortError')); }, ms); });
  try {
    const r = await Promise.race([fetchFn(ha + '/auth/revoke', { method: 'POST', body: new URLSearchParams({ token: refresh }), redirect: 'error', signal: c.signal }), late]);
    return r.status >= 200 && r.status < 300;
  } catch {
    return false;
  } finally {
    clearTimeout(t);
  }
}

/** How long sign-out waits for Home Assistant to take the revoke before it says it may not have. */
export const REVOKE_MS = 10_000;

/**
 * How long the panel may take to end its kept sign-in: it tries Home Assistant twice, each try up to its connect and
 * read timeouts (10 s each), so this covers both before the page says it wasn't confirmed (CodeRabbit on #534).
 */
export const FORGET_MS = 45_000;

/**
 * The tab's kept Home Assistant sign-in ([raw], as stored) when it was made for this Home Assistant ([ha]) and this
 * Manage session ([session]), else null. A sign-out from the Manage page ends the session, so whoever signs in next in
 * the same tab can't use the last administrator's sign-in (CodeRabbit on #488).
 */
export function storedFor(raw, ha, session) {
  try {
    const t = JSON.parse(raw || 'null');
    return t && t.ha === ha && typeof t.session === 'string' && t.session !== '' && t.session === session ? t : null;
  } catch {
    return null;
  }
}

/**
 * A fresh Home Assistant access token from this panel, out of the sign-in it keeps with this Manage session
 * (`POST /manage/ha/access`, same origin, with the session's [csrf]): one sign-in for the page and All panels (#466
 * panel run). `{ access_token, expires_in, run }`, [run] naming the panel's start it's from; null when the panel keeps none
 * (a code sign-in) or HA refused it, or `{ none, run }` from a panel that says which start it's in; or
 * `{ outage, problem }` when Home Assistant (or this panel) didn't answer: the sign-in is still there, try again. [page]: the
 * name this open page goes by there, so that only its own going away counts for it.
 */
export async function panelAccess(csrf, fetchFn = fetch, ms = ACCESS_MS, page = '') {
  let r;
  try {
    r = await timed(fetchFn, '/manage/ha/access', { method: 'POST', body: new URLSearchParams(page ? { csrf, page } : { csrf }) }, ms);
  } catch {
    return { outage: true, problem: words.panelUnavailable };
  }
  if (r.status === 200 && r.body && typeof r.body.access_token === 'string') return r.body;
  // This Manage page's own sign-in ended: trying again won't help, signing in to Manage again will (CodeRabbit on #534).
  if (r.status === 401) return { manageEnded: true, problem: (r.body && r.body.problem) || words.ended, run: r.body && r.body.run };
  // The form token is another session's (signed in again in another tab): this page is out of date, not signed out of HA.
  if (r.status === 403) return { stale: true, problem: words.stale };
  // HA's address changed: this page has the old one, so it reloads rather than offer a sign-in there.
  if (r.status === 404 && r.body && r.body.reload) return { stale: true, problem: r.body.problem || words.reloadPage };
  if (r.status === 503) return { outage: true, problem: (r.body && r.body.problem) || words.haUnavailable };
  // Any other server error: the panel's sign-in may be fine, so try again rather than sign in again (CodeRabbit on #534).
  if (r.status >= 500) return { outage: true, problem: words.failure };
  return r.body && r.body.run ? { none: true, run: r.body.run } : null;
}

/**
 * Hands this tab's own Home Assistant sign-in to this panel (`POST /manage/ha/keep`, same origin, the form token), which
 * keeps it for the Manage session: then every tab and every handoff of this browser uses that one sign-in (2026-11-19
 * panel run). True when the panel kept it, 'already' when it keeps one already, false otherwise (the tab keeps its own).
 */
export async function panelKeep(csrf, refresh, fetchFn = fetch, ms = ACCESS_MS) {
  try {
    const r = await timed(fetchFn, '/manage/ha/keep', { method: 'POST', body: new URLSearchParams({ csrf, refresh }) }, ms);
    if (r.status !== 200 || !r.body || r.body.ok !== true) return false;
    return r.body.already ? 'already' : true;
  } catch {
    return false;
  }
}

/**
 * After this panel's app restarted ([run], which names its start, is another than the one this tab's [access] token came
 * from): it forgot the sign-in that token is from, so the tab brings it back (`POST /manage/ha/keep`), good for [left] more
 * seconds. The panel then serves the page's other tabs with it, and ends that sign-in in Home Assistant in time. Asks first,
 * so the token only goes where it's missing. `{ run, brought }` when the panel keeps one now ([run]: its start), `{ gone }`
 * when Home Assistant no longer takes the token, else null.
 */
export async function bringBack(csrf, { access, run }, left, fetchFn = fetch, ms = ACCESS_MS) {
  const post = (form) => timed(fetchFn, '/manage/ha/keep', { method: 'POST', body: new URLSearchParams({ csrf, ...form }) }, ms);
  try {
    const has = await post({ holds: '1' });
    if (has.status !== 200 || !has.body || !has.body.run) return null;
    if (has.body.kept) return { run: has.body.run, brought: false };
    // The same start: someone ended it, and Home Assistant would count the token as one more failed sign-in.
    if (!run || has.body.run === run) return null;
    const r = await post({ access, left: String(Math.max(0, Math.floor(left))) });
    if (r.status === 403 && r.body && r.body.refused === true) return { gone: true };
    return r.status === 200 && r.body && r.body.ok === true ? { run: has.body.run, brought: true } : null;
  } catch {
    return null;
  }
}

/** Whether this panel keeps a Home Assistant sign-in for the session now: true or false, or null when it didn't say. */
export async function panelHolds(csrf, fetchFn = fetch, ms = ACCESS_MS) {
  try {
    const r = await timed(fetchFn, '/manage/ha/keep', { method: 'POST', body: new URLSearchParams({ csrf, holds: '1' }) }, ms);
    return r.status === 200 && r.body && typeof r.body.kept === 'boolean' ? r.body.kept : null;
  } catch {
    return null;
  }
}

/** Whether Home Assistant at [ha] answers this browser at all, asked before the page leaves for its login there. */
export async function answers(ha, fetchFn = fetch, ms = 5_000) {
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), ms);
  try {
    // `no-cors`: what it says can't be read, and needn't be.
    await fetchFn(ha + '/auth/providers', { mode: 'no-cors', cache: 'no-store', credentials: 'omit', signal: c.signal });
    return true;
  } catch {
    return false;
  } finally {
    clearTimeout(t);
  }
}

/**
 * Ends the sign-in this panel keeps for All panels (`POST /manage/ha/forget`): it revokes it in Home Assistant. True when
 * HA confirmed it, false when not, and 'ended' when this Manage page's sign-in has ended, so the panel can't say. From a
 * panel that says which start it's in (`run`), an object: `ok`, `ended`, or `none` when it has none to end.
 */
export async function panelForget(csrf, fetchFn = fetch, ms = FORGET_MS) {
  try {
    const r = await timed(fetchFn, '/manage/ha/forget', { method: 'POST', body: new URLSearchParams({ csrf }) }, ms);
    // 401: this Manage page's sign-in has ended. The panel ends what it kept for it on its own, but can't confirm it
    // here, so it isn't a confirmation (CodeRabbit on #534).
    // 403: the form token is another session's (signed in again in another tab); Try again would be refused the same.
    // 200 with left: HA's address had changed, so the panel didn't send the token to the old one: not revoked.
    // Only a readable { ok: true } confirms it: a body that didn't arrive may have said left (CodeRabbit on #534).
    if (r.status === 200) return !r.body || r.body.ok !== true ? false : r.body.left ? 'left' : r.body.run ? { ok: true, run: r.body.run } : true;
    // 503: the panel was busy and didn't start; the sign-in is still kept, so it's for Try again, not "may stay active".
    const run = r.body && r.body.run;
    if (run && r.status === 404 && r.body.none === true) return { none: true, run };
    if (run && r.status === 401) return { ended: true, run };
    return r.status === 401 ? 'ended' : r.status === 403 ? 'stale' : r.status === 503 ? 'busy' : false;
  } catch {
    return false;
  }
}
