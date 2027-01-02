/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Looking after several panels, without the page: how each one is doing, a picture of its screen, its actions, one
// setting on many panels, and every panel's backup in one file. panels.js and panels-settings.js draw it; node --test
// checks it. As in panels-core.js, a request goes only to a panel that passed hello and answered with its settings
// ([usable]), with this tab's Home Assistant token: each panel checks that with its own Home Assistant.

import { THEME, accepts, copyKey, fill, retrying, timed, usable, words } from './panels-core.js';

/** How long a panel may take to say how it is, and to draw its screen (it gives itself 8 s, ManageFleet.PICTURE_MS). */
export const HEALTH_MS = 15_000;
export const PICTURE_MS = 20_000;

/** The actions a person confirms with a second click: the panel's screen goes away for a moment. */
export const ASKS = new Set(['restart', 'install', 'install-frame', 'reboot']);

const auth = (access) => ({ Authorization: 'Bearer ' + access });

/**
 * [p]'s health (`GET /manage/api/health`) as `{ health }`; `{ old: true }` from a panel on a version from before this
 * page, which has no such answer; `{ silent: true }` when it didn't say. Its settings were read, so it's up either way.
 */
export async function readHealth(p, access, fetchFn = fetch, ms = HEALTH_MS, sleep = undefined, stop = () => false) {
  if (!usable(p)) return {};
  try {
    const r = await retrying(() => timed(fetchFn, p.origin + '/manage/api/health', { headers: auth(access) }, ms), sleep, stop);
    if (r.status === 200 && r.body && Array.isArray(r.body.tiles)) return { health: r.body };
    return r.status === 404 ? { old: true } : { silent: true };
  } catch {
    return { silent: true };
  }
}

/**
 * What to say about [p] in one look: `tone` (`ok`, `work` while it's being asked or something could be better, `bad`)
 * and `notes`, the worst first, each with its own tone and the page on that panel that says more.
 */
export function verdict(p) {
  const notes = [];
  const state = p.reach && p.reach.state;
  if (state === 'asking') return { tone: 'work', notes };
  // On another network, or busy for a moment: nothing to look after. One that doesn't answer is.
  if (state === 'remote' || state === 'busy') return { tone: state === 'remote' ? 'off' : 'work', notes: [{ tone: state === 'remote' ? 'off' : 'work', text: p.reach.why }] };
  if (state !== 'up') return { tone: state === 'unchecked' ? 'work' : 'bad', notes: [{ tone: 'bad', text: p.reach.why }] };
  const h = p.health;
  if (p.old) notes.push({ tone: 'work', text: words.oldPanel });
  if (silent(p)) notes.push({ tone: 'work', text: words.silent });
  if (h) {
    for (const t of h.tiles) if (t.tone === 'bad') notes.push({ tone: 'bad', text: line(t.label, t.value, t.detail), page: '/' });
    for (const x of h.panes || []) notes.push({ tone: 'bad', text: line(x.title, x.detail), page: '/' + x.id });
    for (const t of h.tiles) if (t.tone === 'work') notes.push({ tone: 'work', text: line(t.label, t.detail || t.value), page: '/' });
    const u = h.update;
    if (u && u.installing) notes.push({ tone: 'work', text: words.updating });
    else if (u && u.version) notes.push({ tone: 'work', text: fill(words.updateReady, { version: u.version }) });
    const f = h.frameUpdate;
    if (f && f.installing) notes.push({ tone: 'work', text: words.updatingFrame });
    else if (f && f.version) notes.push({ tone: 'work', text: fill(words.frameUpdateReady, { version: f.version }) });
  }
  return { tone: notes.some((n) => n.tone === 'bad') ? 'bad' : notes.length ? 'work' : 'ok', notes };
}

const line = (name, ...rest) => name + ': ' + rest.filter(Boolean).join(' · ');

/** [p] is up, but nobody knows how it's doing: it didn't say when it was asked. */
const silent = (p) => p.reach?.state === 'up' && !p.health && !p.old && p.silent === true;

/** Whether [p] is still being asked: whether it's there, or, once its settings are read, how it's doing. */
export const asked = (p) => p.reach.state === 'asking' || p.reach.state === 'up' && !p.health && !p.old && !p.silent;

/**
 * The [panels] that need a look, how many are still being asked, and how many nobody knows about: they didn't say how they're
 * doing, or run a version that can't. Only without any of these are they all fine. An update that's ready or a panel that's busy is no trouble.
 */
export function tally(panels) {
  return { look: panels.filter((p) => p.reach.state !== 'asking' && needs(p)), asking: panels.filter(asked).length, unknown: panels.filter((p) => silent(p) || p.reach.state === 'up' && !p.health && p.old === true).length };
}

/** What the headline says of [panels]: `one` or `many` need a look, they're all `fine`, or `title`, the page's own name, while that isn't known. */
export function headline(panels) {
  const t = tally(panels);
  if (t.look.length) return t.look.length === 1 ? 'one' : 'many';
  return !panels.length || t.asking || t.unknown ? 'title' : 'fine';
}

/** How high the lamp stands, 0.3 to 1: the share of [panels] known to be fine. It comes up as they answer, and none that answers later lowers it. */
export function level(panels) {
  const t = tally(panels);
  return panels.length ? 0.3 + 0.7 * (panels.length - t.look.length - t.asking - t.unknown) / panels.length : 0.3;
}

/** Whether something is wrong with [p], or it can't be reached. */
export const needs = (p) => verdict(p).notes.some((n) => n.tone === 'bad');

/** [panels] with the ones that need a look first, else in the order they came. */
export const looksFirst = (panels) => [...panels.filter((p) => p.reach.state !== 'asking' && needs(p)), ...panels.filter((p) => p.reach.state === 'asking' || !needs(p))];

/** How large [p]'s screen is drawn, `[width, height]` in px, by the shape it says it has; twice as wide as high until it does. */
export function drawn(p, widest = 112, tallest = 92) {
  const a = Number(p.health?.aspect) > 0 ? Math.min(Math.max(p.health.aspect, 0.4), 4) : 2;
  const w = Math.min(widest, tallest * a);
  return [Math.round(w), Math.round(w / a)];
}

/** Whether [p] can do [what]: `screen` (a picture, and saying which one it is), `backup`, or an action's name. */
export function can(p, what) {
  if (!usable(p) || !p.health) return false;
  if (what === 'screen' || what === 'backup') return p.health[what] === true;
  if (what === 'install' && !(p.health.update && p.health.update.version && !p.health.update.installing)) return false;
  if (what === 'install-frame' && !(p.health.frameUpdate && p.health.frameUpdate.version && !p.health.frameUpdate.installing)) return false;
  return (p.health.actions || []).includes(what);
}

/** [p]'s version: as it last said how it's doing, which is asked every minute, else as its settings said it. */
export const versionOf = (p) => p.health?.version || p.reach?.version;

/**
 * How long after an action a panel that answers has done it, in ms: it takes a moment to go, and by then it's back. What's
 * still under way then says so itself ([verdict]'s notes while it installs).
 */
const DONE_IN = { reload: 5_000, update: 5_000, restart: 10_000, install: 15_000, 'install-frame': 30_000, reboot: 30_000 };

/** When [action], asked for at [at], counts as done once the panel answers. */
export const doneAfter = (action, at) => (DONE_IN[action] == null ? null : at + DONE_IN[action]);

/**
 * Whether what the last action said ("Restarting…", [said]) is over: [p] answered a question of after that time ([p]'s
 * `asked`) about how it is, and installs nothing. What went wrong, or is a receipt (a backup), stays.
 */
export const isOver = (said, p) => !!said && said.after != null && !!p.health && p.asked >= said.after && !p.health.update?.installing && !p.health.frameUpdate?.installing;

/** Where [number] stands in [text] by itself, not as a part of another one ("1.5" in "11.5" or "1.50"). */
function places(text, number) {
  const found = [];
  for (let at = number ? text.indexOf(number) : -1; at >= 0; at = text.indexOf(number, at + 1)) {
    if (!/[\d.,]$/.test(text.slice(0, at)) && !/^[.,]?\d/.test(text.slice(at + number.length))) found.push(at);
  }
  return found;
}

/**
 * What a slider says at a value it's dragged to: as one of [items] says its own ("Up to 1.2 m"), with that number in its place. Just
 * the number when none of them says theirs, as for one that goes by the sensor's own setting.
 */
export function sliding(items) {
  for (const { value, shown = '', max } of items) {
    const share = Number(max) <= 1;
    const now = share ? String(Math.round(value * 100)) : String(value);
    for (const comma of [false, true]) {
      const put = (v) => (comma ? String(v).replace('.', ',') : String(v));
      const number = put(now);
      const [at, second] = places(shown, number);
      if (at !== undefined && second === undefined) return (v) => shown.slice(0, at) + put(share ? Math.round(v * 100) : v) + shown.slice(at + number.length);
    }
  }
  return (v) => v;
}

/** One POST to [p] as `{ ok: true }`, `{ ok: true, pending: true }` or `{ why }`. */
async function send(p, access, path, form, fetchFn, ms, sleep, stop) {
  if (!usable(p)) return { why: fill(words.untrusted, { name: p.name }) };
  try {
    const r = await retrying(() => timed(fetchFn, p.origin + path, { method: 'POST', headers: auth(access), body: new URLSearchParams(form) }, ms), sleep, stop);
    if (r.status === 200) return { ok: true };
    if (r.status === 202) return { ok: true, pending: true };
    return { why: (r.body && r.body.problem) || fill(words.notTaken, { status: r.status }) };
  } catch {
    return { why: fill(words.cantReach, { name: p.name }) };
  }
}

/** Has [p] show its name (as Home Assistant has it) across its own screen for a few seconds. */
export const identify = (p, access, fetchFn = fetch, ms = HEALTH_MS, sleep = undefined, stop = undefined) =>
  send(p, access, '/manage/api/identify', { name: p.name }, fetchFn, ms, sleep, stop);

/** Runs [action] on [p]: `reload`, `restart`, `reboot`, `update` (look for one), `install` or `install-frame`. */
export const run = (p, access, action, fetchFn = fetch, ms = HEALTH_MS, sleep = undefined, stop = undefined) =>
  send(p, access, '/manage/api/action', { action }, fetchFn, ms, sleep, stop);

/** [p]'s screen now as `{ blob, asleep }`, or `{ why }`. [size]: `full`, or `small` for the list. */
export async function picture(p, access, size, fetchFn = fetch, ms = PICTURE_MS) {
  if (!usable(p)) return { why: fill(words.untrusted, { name: p.name }) };
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), ms);
  try {
    const r = await fetchFn(p.origin + '/manage/api/screen', {
      method: 'POST', headers: auth(access), body: new URLSearchParams({ size }), redirect: 'error', signal: c.signal,
    });
    if (r.status === 200 && (r.headers.get('Content-Type') || '').startsWith('image/jpeg')) {
      return { blob: await r.blob(), asleep: r.headers.get('X-Glassworks-Asleep') === '1' };
    }
    const body = await r.json().catch(() => null);
    return { why: (body && body.problem) || fill(words.notTaken, { status: r.status }) };
  } catch {
    return { why: fill(words.cantReach, { name: p.name }) };
  } finally {
    clearTimeout(t);
  }
}

// ------------------------------------------------------------------ one setting on many panels

/**
 * Every setting [panels] have between them, in the first panel's order, one row each: `{ id, section, key, label, group,
 * kind, on: [{ panel, item }], same }`. A row's `on` lists the panels that have it; `same`: they all have the same value.
 * Left out: sign-ins, and what is each panel's own (its Home Assistant address, its dashboard, its relays), also on a
 * panel whose older version doesn't say so yet.
 */
export function matrix(panels) {
  const rows = new Map();
  const own = new Set();
  for (const panel of panels.filter(usable)) {
    for (const s of panel.settings.sections) {
      // The theme over the colors, as on the panel's own page: panels list it last, for copies.
      const items = s.id === THEME.section ? [...s.items.filter((i) => i.key === THEME.key), ...s.items.filter((i) => i.key !== THEME.key)] : s.items;
      for (const item of items) {
        const key = copyKey(s.id, item.key);
        const id = s.id + '\n' + key;
        if (item.kind === 'sign-in' || item.copy === false) { own.add(id); continue; }
        const row = rows.get(id) ?? { id, section: s.id, key, group: s.title, kind: item.kind, on: [],
          label: item.key === 'on' ? words.onOff : (item.path ?? item.key).split('/').join(' › ') };
        // The same setting under another kind (a much older version): not one to change with the others.
        if (row.kind === item.kind) row.on.push({ panel, item });
        rows.set(id, row);
      }
    }
  }
  return [...rows.values()].filter((r) => !own.has(r.id)).map((r) => ({ ...r, same: r.on.every((x) => x.item.value === r.on[0].item.value) }));
}

/** [rows] that match what's typed: every word somewhere in the setting's place, its value or a panel's name. */
export function search(rows, text) {
  const wanted = text.toLowerCase().split(/\s+/).filter(Boolean);
  if (!wanted.length) return rows;
  return rows.filter((r) => {
    const hay = [r.group, r.label, ...r.on.flatMap((x) => [x.item.shown ?? '', x.panel.name])].join(' ').toLowerCase();
    return wanted.every((w) => hay.includes(w));
  });
}

/** A row's values in words, for its line: each value once, the most common first, with the panels that have it. */
export function spread(row) {
  const by = new Map();
  for (const { panel, item } of row.on) {
    const v = by.get(item.value) ?? { value: item.value, shown: item.shown || item.value || words.none, names: [] };
    v.names.push(panel.name);
    by.set(item.value, v);
  }
  return [...by.values()].sort((a, b) => b.names.length - a.names.length);
}

/**
 * The values a person can pick for [row], as `[value, name]`: a choice's or a duration's on any of its panels, in order.
 * Which panels take a value is [takers]'. Null for a kind with no list (a slider, a typed value).
 */
export function options(row) {
  if (row.kind === 'switch') return [['on', words.on], ['off', words.off]];
  if (row.kind !== 'choice' && row.kind !== 'duration') return null;
  const all = new Map();
  for (const { item } of row.on) {
    if (row.kind === 'choice') for (const [id, name] of item.options || []) all.set(id, all.get(id) ?? name);
    else (item.choices || []).forEach((n, i) => { const v = String(n); all.set(v, all.get(v) ?? (item.names && item.names[i]) ?? seconds(n)); });
  }
  return [...all];
}

/** A duration a panel from before `names` gives only in seconds, in the page's language. */
function seconds(n) {
  if (n === 0) return words.never;
  const [v, unit] = n % 3600 === 0 ? [n / 3600, 'hour'] : n % 60 === 0 ? [n / 60, 'minute'] : [n, 'second'];
  return new Intl.NumberFormat(typeof document === 'undefined' ? 'en' : document.documentElement.lang, { style: 'unit', unit, unitDisplay: 'long' }).format(v);
}

/** For [value] on [row]'s panels: the ones it changes, the ones that have it already, and the ones that can't take it. */
export function takers(row, value) {
  const change = [], have = [], cant = [];
  for (const x of row.on) (x.item.value === value ? have : accepts(x.item, value) ? change : cant).push(x.panel);
  return { change, have, cant };
}

// ------------------------------------------------------------------ official shards

/**
 * The official shards [panels] list, one row each: `{ id, name, about, on: [{ panel, shard }] }`. Each panel says for
 * itself what it can do with one (`can`: install, update, or nothing) and why not (`status`).
 */
export function shards(panels) {
  const rows = new Map();
  for (const panel of panels.filter(usable)) {
    for (const shard of panel.health?.shards || []) {
      const row = rows.get(shard.id) ?? { id: shard.id, name: shard.name, about: shard.about, on: [] };
      row.on.push({ panel, shard });
      rows.set(shard.id, row);
    }
  }
  return [...rows.values()];
}

/** The different texts [on]'s shards have in [field], each with the names of the panels that say it; none for an empty one. */
export function same(on, field) {
  const by = new Map();
  for (const { panel, shard } of on) if (shard[field]) by.set(shard[field], [...(by.get(shard[field]) || []), panel.name]);
  return [...by].map(([text, names]) => ({ text, names }));
}

/** How long an install may take to answer: the panel answers "still going" after 20 s (ManageServer.SAVE_WAIT_MS). */
export const SHARD_MS = 30_000;

/** Has [p] install or update [shard] as it offered it: `{ ok }`, `{ pending }` while it's still at it, or `{ why }`. */
export async function installShard(p, access, shard, fetchFn = fetch, ms = SHARD_MS, sleep = undefined, stop = undefined) {
  if (!usable(p)) return { why: fill(words.untrusted, { name: p.name }) };
  try {
    const r = await retrying(() => timed(fetchFn, p.origin + '/manage/api/shards', {
      method: 'POST', headers: auth(access), body: new URLSearchParams({ id: shard.id, offer: shard.offer, uses: shard.uses }),
    }, ms), sleep, stop);
    if (r.status === 200) return { ok: true };
    if (r.status === 202) return { pending: true };
    return { why: (r.body && r.body.problem) || fill(words.notTaken, { status: r.status }) };
  } catch {
    // It may have taken it: what it says next decides.
    return { pending: true };
  }
}

// ------------------------------------------------------------------ every panel's backup

/** [p]'s settings as its Backup page saves them, as text; null when it didn't give them. */
export async function backupOf(p, access, fetchFn = fetch, ms = HEALTH_MS, sleep = undefined, stop = undefined) {
  if (!can(p, 'backup')) return null;
  try {
    const r = await retrying(() => timed(fetchFn, p.origin + '/manage/api/backup', { headers: auth(access) }, ms), sleep, stop);
    if (r.status !== 200 || !r.body || r.body.glassworks !== 'settings-backup') return null;
    // Its name in Home Assistant tells the files apart; the panel itself only knows "Glassworks Panel".
    return JSON.stringify({ ...r.body, panel: { ...r.body.panel, name: p.name } }, null, 2) + '\n';
  } catch {
    return null;
  }
}

/** A file name for [name]: letters and digits of any script, the rest a dash; never one of [taken]. */
export function fileName(name, taken) {
  const slug = name.normalize('NFC').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, '-').replace(/^-+|-+$/g, '').slice(0, 60) || 'panel';
  let file = slug + '.json';
  for (let i = 2; taken.has(file); i++) file = slug + '-' + i + '.json';
  taken.add(file);
  return file;
}

/** The CRC-32 polynomial zip uses, edb88320 in hex, put together from its two halves. */
const POLYNOMIAL = (0xedb8 << 16) | 0x8320;

const CRC = Uint32Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? POLYNOMIAL ^ (c >>> 1) : c >>> 1;
  return c;
});

/** [files] (`[name, text]`) as a zip, stored and not packed: each panel's file stays one its Backup page restores. */
export function zip(files, at = new Date()) {
  const utf8 = new TextEncoder();
  const time = (at.getHours() << 11) | (at.getMinutes() << 5) | (at.getSeconds() >> 1);
  const date = ((at.getFullYear() - 1980) << 9) | ((at.getMonth() + 1) << 5) | at.getDate();
  const out = [], index = [];
  let offset = 0;
  for (const [name, text] of files) {
    const n = utf8.encode(name), data = utf8.encode(text);
    let crc = -1; // every bit set
    for (const b of data) crc = CRC[(crc ^ b) & 0xff] ^ (crc >>> 8);
    // Version 2.0, names in UTF-8, stored; then the time, the sum and both sizes: the same in both records.
    const common = [20, 0x0800, 0, time, date];
    const sizes = [~crc >>> 0, data.length, data.length];
    out.push(record('PK\x03\x04', common, sizes, [n.length, 0]), n, data);
    index.push(record('PK\x01\x02', [20, ...common], sizes, [n.length, 0, 0, 0, 0], [0, offset]), n);
    offset += 30 + n.length + data.length;
  }
  const size = index.reduce((a, b) => a + b.length, 0);
  out.push(...index, record('PK\x05\x06', [0, 0, files.length, files.length], [size, offset], [0]));
  const whole = new Uint8Array(out.reduce((a, b) => a + b.length, 0));
  let i = 0;
  for (const part of out) { whole.set(part, i); i += part.length; }
  return whole;
}

/** A zip record, little-endian: its [mark], then groups of numbers, by turns 2 and 4 bytes each. */
function record(mark, ...groups) {
  const bytes = [];
  const put = (v, n) => { for (let i = 0; i < n; i++) bytes.push((v >>> (8 * i)) & 0xff); };
  for (const c of mark) put(c.charCodeAt(0), 1);
  groups.forEach((g, i) => g.forEach((v) => put(v, i % 2 ? 4 : 2)));
  return Uint8Array.from(bytes);
}
