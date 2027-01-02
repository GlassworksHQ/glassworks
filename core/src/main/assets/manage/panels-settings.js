/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' Settings: the settings as a panel's own page has them, for the panels named at the top (panels-scope.js). A
// change is saved at once on all of them, a value they don't share shows as mixed, and the last change can be undone. The
// logic is panels-fleet.js'; each change goes to each panel as its own page sends it, checked there like any other.

import { THEME, WRITE_MS, backToTheme, copyKey, fill, themeOf, usable, words, writeSetting } from './panels-core.js';
import { can, matrix, options, run, search, sliding, spread, takers } from './panels-fleet.js';
import { countText, grouped, h, listed, note, pressing, redraw } from './panels-bits.js';
import { scope } from './panels-scope.js';

/** How long the arrow keys rest on a slider before its value is saved. */
const KEYS_MS = 700;

/** [ctx]: `card`, `panels()`, `access()`, `again(p)`, `open(p)`, `stale()` (makes a check for "signed out since"), as panels-cards.js'. */
export function settings(ctx) {
  let text = '';
  /** What shows: every section (''), what differs ('~'), or one section by its title. */
  let part = '';
  /** The rows opened to each panel's own value, by id. */
  const opened = new Set();
  /**
   * What the last change of a row did, by its id: `value`, `was` (each panel's value before), `left` (its value after),
   * `result`, `saving` with the addresses it's `sending` to, and `undo`.
   */
  const did = new Map();
  /** The rows the picked panels have, by id. */
  let shown = new Set();
  /** One change at a time per panel, in the order they were made. */
  const turns = new Map();

  const to = scope({ panels: ctx.panels, changed: () => { forget(); draw(); } });
  const list = h('div', { class: 'gs' });
  const parts = h('div', { class: 'gst' });
  const box = h('input', { class: 'fld', type: 'search', placeholder: words.findSetting, 'aria-label': words.findSetting, oninput: (e) => { text = e.target.value; rows(); } });
  const top = [h('div', { class: 'gsb' }, to.el, box), parts];
  const held = pressing(ctx.card, () => draw());

  /** Other panels are picked: what the last changes did goes, but one still on its way stays until it has said how it went. */
  function forget() {
    for (const [id, o] of did) if (!o.saving) did.delete(id);
  }

  /** Someone is typing a value, or has a list or a clock open: the field must still be there when they're done. */
  const typing = () => {
    const a = document.activeElement;
    return list.contains(a) && (a.matches('input[type=text],input[type=time],input[type=range]') && a.value !== a.defaultValue || isOpen(a));
  };
  const isOpen = (a) => {
    try { return a.matches(':open'); } catch { return false; /* a browser from before :open */ }
  };
  let later = false;
  list.addEventListener('focusout', () => setTimeout(() => { if (later) draw(); }, 0));

  /** Draws once what's going on is over: a click or a Tab that ends a change must first get where it's going. */
  const soon = () => setTimeout(draw, 0);

  /** The control that had the keyboard before it was off for a save: it gets it back, unless a person went elsewhere. */
  let back = null;
  document.addEventListener('focusin', () => { back = null; });

  function draw() {
    if (held()) return;
    // One panel needs no page for several. Once it shows it stays, also while a panel restarts.
    if (ctx.card.hidden && ctx.panels().filter(usable).length < 2) return;
    ctx.card.hidden = false;
    if ((later = typing())) return;
    if (!ctx.card.contains(list)) ctx.card.replaceChildren(...top, list);
    to.draw();
    rows();
  }

  function rows() {
    const on = to.chosen();
    const all = matrix(on);
    const groups = [...new Set(all.map((r) => r.group))];
    // A setting only a later panel has goes with the rest of its part.
    const every = groups.flatMap((g) => all.filter((r) => r.group === g));
    shown = new Set(every.map((r) => r.id));
    const differ = every.filter((r) => !r.same);
    if (part === '~' ? on.length < 2 : part && !groups.includes(part)) part = '';
    const tab = (id, label) => h('button', { class: 'pc' + (part === id ? ' on' : ''), type: 'button', 'aria-pressed': String(part === id), 'data-f': 'part:' + id, onclick: () => { part = id; rows(); } }, label);
    redraw(parts, tab('', words.everything), on.length > 1 ? tab('~', words.different + ' · ' + differ.length) : null, ...groups.map((g) => tab(g, g)));
    // Searching looks everywhere, whichever part shows.
    const from = text.trim() || !part ? every : part === '~' ? every.filter((r) => !r.same || did.has(r.id)) : every.filter((r) => r.group === part);
    let group = null;
    const kids = search(from, text).flatMap((r) => {
      const title = r.group === group ? null : h('div', { class: 'gl' }, (group = r.group));
      return [title, row(r, on)];
    });
    const at = list.contains(document.activeElement) ? document.activeElement.dataset.f : back;
    redraw(list, ...(kids.length ? kids : [note(!ctx.panels().some(usable) ? words.notNow : !on.length ? words.pickSome : text.trim() ? words.noSetting : words.allSame)]),
      on.length === 1 ? h('div', { class: 'row static note' }, h('span', {}, fill(words.ownPage, { name: on[0].name })), h('button', { class: 'pill sm', type: 'button', 'data-f': 'own', onclick: () => ctx.open(on[0]) }, words.manage)) : null);
    if (at && !list.contains(document.activeElement)) {
      const e = list.querySelector('[data-f="' + CSS.escape(at) + '"]');
      if (e && !e.disabled && document.activeElement === document.body) e.focus({ preventScroll: true });
      back = e?.disabled ? at : null;
    }
  }

  /** One setting: its name, its control for all the picked panels, and under them each panel's own when it's opened. */
  function row(r, on) {
    const now = did.get(r.id);
    // While it saves, a control shows what was picked, on the panels it was picked for.
    const coming = (x) => now?.saving && now.value !== null && now.sending.has(x.panel.origin);
    const all = r.on.some(coming) && r.on.every((x) => coming(x) || x.item.value === now.value);
    const mixed = !r.same && !all;
    const missing = on.filter((p) => !r.on.some((x) => x.panel.origin === p.origin)).map((p) => p.name);
    // On a phone, anything but a switch goes under the name.
    const wide = r.kind !== 'switch';
    const says = [r.on.find((x) => x.item.hint)?.item.hint, missing.length && fill(words.notOn, { names: listed(missing) })].filter(Boolean).join(' ');
    // What each has now, as long as that fits in a line or two.
    const has = mixed ? spread(r).map((v) => v.shown + ' (' + listed(v.names) + ')').join(' · ') : '';
    const open = opened.has(r.id) && r.on.length > 1;
    const each = r.on.length > 1 ? h('button', { class: 'chip mx' + (mixed ? ' is' : ''), type: 'button', 'aria-expanded': String(open), 'aria-label': r.label + ', ' + words.each, 'data-f': 'each:' + r.id, onclick: () => {
      if (open) opened.delete(r.id); else opened.add(r.id);
      rows();
    } }, words.each, h('i', { class: 'chev', 'aria-hidden': 'true' }, '›')) : null;
    return h('div', { class: 'gsr' + (open ? ' on' : '') },
      h('div', { class: 'row static' + (wide ? ' wide' : '') }, h('div', {}, h('b', {}, r.label), says ? h('span', {}, says) : null, has ? h('span', { class: 'has' }, has) : null), each,
        control(r, r.on, all ? now.value : mixed ? null : r.on[0].item.value, 'v:' + r.id)),
      open ? h('div', { class: 'gse' }, ...r.on.map((x) => h('div', { class: 'row static' + (wide ? ' wide' : '') }, h('div', {}, h('b', {}, x.panel.name)),
        control(r, [x], coming(x) ? now.value : x.item.value, 'v:' + r.id + '\n' + x.panel.origin)))) : null,
      now ? outcome(r, now) : null);
  }

  /** The control for [on]'s panels at [value]; null when they don't share one. What a person picks is saved at once. */
  function control(r, on, value, f) {
    const mixed = value === null;
    const label = on.length === 1 && r.on.length > 1 ? r.label + ', ' + on[0].panel.name : r.label;
    const name = { 'aria-label': label, 'data-f': f, disabled: !!did.get(r.id)?.saving };
    const set = (v) => change(r, on, v);
    /** [e]'s value is taken now: it's no longer something being typed. */
    const take = (e, v) => { e.defaultValue = e.value; set(v); };
    if (r.kind === 'switch') {
      return h('button', { class: 'tg' + (mixed ? ' mix' : value === 'on' ? ' on' : ''), type: 'button', role: 'checkbox', 'aria-checked': mixed ? 'mixed' : String(value === 'on'), ...name, onclick: () => set(value === 'on' ? 'off' : 'on') }, h('i', {}));
    }
    const choices = options({ ...r, on });
    if (choices) {
      return h('select', { class: 'fld', ...name, onchange: (e) => set(e.target.value) }, mixed ? h('option', { value: '', selected: true, disabled: true }, words.mixed) : null,
        // A value that's not on the list now, such as one a version no longer offers, still shows as what it is.
        mixed || choices.some(([v]) => v === value) ? null : h('option', { value, selected: true, disabled: true }, on[0].item.value === value && on[0].item.shown || value || words.none),
        ...choices.map(([v, n]) => h('option', { value: v, selected: v === value }, n)));
    }
    // Too many steps to hit one by sliding, such as a port: typed, as on the panel's own page (SettingsItem.Slider.typed).
    if (r.kind === 'slider' && !on.some((x) => (x.item.max - x.item.min) / x.item.step > 200)) {
      const i = on[0].item;
      // What any of them can take; one that can't says so and keeps its own.
      const most = (pick, key) => pick(...on.map((x) => Number(x.item[key])));
      const says = h('output', {}, mixed ? words.mixed : i.value === value ? i.shown || value : value);
      const start = mixed ? spread({ ...r, on })[0].value : value;
      const as = sliding(on.map((x) => x.item));
      let keys = false;
      let wait = 0;
      const save = (e) => { clearTimeout(wait); wait = 0; take(e, e.value); };
      return h('div', { class: 'slr' }, h('input', { type: 'range', ...name, min: most(Math.min, 'min'), max: most(Math.max, 'max'), step: most(Math.min, 'step'), value: start,
        oninput: (e) => { says.textContent = as(e.target.value); },
        onpointerdown: () => { keys = false; },
        onkeydown: () => { keys = true; },
        // Every press of an arrow is a change: they save together, once the keys rest or the focus moves on.
        onchange: (e) => { clearTimeout(wait); if (keys) wait = setTimeout(save, KEYS_MS, e.target); else save(e.target); },
        onblur: (e) => { if (wait) save(e.target); },
        // Let go where it stood, on a slider for several values: that one is for all of them.
        onclick: (e) => { if (mixed && e.target.value === start && !did.get(r.id)?.saving) save(e.target); } }), says);
    }
    if (r.kind === 'time-range') {
      const [from = '', until = ''] = (mixed ? spread({ ...r, on }).find((v) => v.value)?.value ?? '' : value).split('-');
      const send = () => { const v = yes.checked ? (a.value && b.value ? a.value + '-' + b.value : null) : ''; if (v !== null && v !== value) set(v); };
      // A time is a change with every digit: it's taken once the field is left, and it turns a window on that differs.
      const leave = (e) => {
        if (e.target.value === e.target.defaultValue || !e.target.value) return;
        e.target.defaultValue = e.target.value;
        yes.checked = true;
        yes.indeterminate = false;
        send();
      };
      const time = (part, v, at) => h('input', { class: 'fld', type: 'time', 'aria-label': label + ', ' + part, 'data-f': f + at, value: v, disabled: name.disabled || !mixed && !value, onblur: leave, onkeydown: (e) => { if (e.key === 'Enter') e.target.blur(); } });
      const yes = h('input', { type: 'checkbox', checked: !!value, ...name, onchange: send });
      yes.indeterminate = mixed;
      const a = time(words.from, from || '22:00', ':from');
      const b = time(words.to, until || '07:00', ':to');
      return h('div', { class: 'gsw' }, h('label', {}, yes, mixed ? words.mixed : words.on), a, h('span', {}, '–'), b);
    }
    return h('input', { class: 'fld', type: 'text', ...name, value: value ?? '', placeholder: mixed ? words.mixed : '', spellcheck: 'false', autocomplete: 'off',
      onchange: (e) => take(e.target, e.target.value.trim()), onkeydown: (e) => { if (e.key === 'Enter') e.target.blur(); if (e.key === 'Escape') { e.target.value = e.target.defaultValue; e.target.blur(); } } });
  }

  /** What the last change did, under its row: where it's saved, where it isn't and why, or the panels' question. */
  function outcome(r, o) {
    if (o.saving) return h('p', { class: 'gso', role: 'status' }, words.saving);
    const of = (...states) => [...o.result].filter(([, x]) => states.includes(x.state));
    const names = (some) => listed(some.map(([origin]) => o.names.get(origin)));
    const saved = of('done', 'pending');
    const failed = grouped(of('failed'), ([, x]) => x.why);
    const asks = grouped(of('ask'), ([, x]) => x.ask.title + '\n' + x.ask.detail);
    const restart = saved.filter(([, x]) => x.restart);
    const restarts = restart.map(([origin]) => ctx.panels().find((p) => p.origin === origin)).filter((p) => p && can(p, 'restart'));
    const stuck = grouped(restart.filter(([, x]) => x.stuck), ([, x]) => x.stuck);
    const link = (f, label, onclick) => h('button', { class: 'lk', type: 'button', 'data-f': f + ':' + r.id, onclick }, label);
    // A reason that names its panel already doesn't get the name in front of it too.
    const bad = (why, some, ...more) => h('p', { class: 'bad' }, why.includes(names(some)) ? null : h('b', {}, names(some)), ' ' + why + ' ', ...more);
    return h('div', { class: 'gso', role: 'status' },
      saved.length ? h('p', { class: 'ok' }, o.undo ? (failed.length || asks.length ? countText(words.undoneOn, saved.length) : words.undone) : countText(words.savedOn, saved.length), ' ', o.undo || asks.length || moved(o) ? null : link('undo', words.undo, () => undo(r, o))) : null,
      restart.length ? h('p', {}, fill(words.restartOn, { names: names(restart) }), ' ', o.restarting ? words.didRestart : restarts.length ? link('restart', words.restartNow, () => restartThem(o, restarts)) : null) : null,
      ...stuck.map(([why, some]) => bad(why, some)),
      o.cant.length ? h('p', {}, fill(words.cantTake, { names: listed(o.cant) })) : null,
      ...failed.map(([why, some]) => bad(why, some, link('retry:' + why, words.retry, () => send(r, some.map(([origin, x]) => [origin, x.value]), o)))),
      ...asks.map(([, some], i) => {
        const q = some[0][1].ask;
        return h('div', { class: 'cpa' }, h('b', {}, q.title), h('p', {}, names(some) + ': ' + q.detail),
          h('div', { class: 'gsq' },
            h('button', { class: 'pill sm danger', type: 'button', 'data-f': 'yes:' + i + r.id, onclick: () => send(r, some.map(([origin, x]) => [origin, x.value, x.ask.id]), o) }, q.action || words.confirm),
            h('button', { class: 'pill sm', type: 'button', 'data-f': 'no:' + i + r.id, onclick: () => {
              for (const [origin] of some) o.result.delete(origin);
              if (!o.result.size) did.delete(r.id);
              rows();
            } }, words.cancel)));
      }));
  }

  /** Whether a panel [o] saved on has another value since, set there or by another change: putting its old one back would undo that. */
  const moved = (o) => [...o.result].some(([origin, x]) => {
    if (x.state !== 'done' && x.state !== 'pending') return false;
    const now = valueOn(origin, o);
    return now !== undefined && now !== x.value && now !== o.left?.get(origin);
  });
  const itemOn = (p, o) => p?.settings?.sections.find((s) => s.id === o.section)?.items.find((i) => copyKey(o.section, i.key) === o.key);
  const valueOn = (origin, o) => itemOn(ctx.panels().find((p) => p.origin === origin && usable(p)), o)?.value;

  /** [value] for [on]'s panels: to the ones it changes. The ones that can't take it keep theirs, and the row says so. */
  function change(r, on, value) {
    if (did.get(r.id)?.saving) return;
    const t = takers({ ...r, on }, value);
    if (!t.change.length && !t.cant.length) return soon();
    const o = { section: r.section, key: r.key, value, was: new Map(on.map((x) => [x.panel.origin, x.item.value])), names: new Map(on.map((x) => [x.panel.origin, x.panel.name])), cant: t.cant.map((p) => p.name), result: new Map() };
    // A custom color picks the Custom theme: Undo takes that back too.
    if (r.section === THEME.section && r.kind === 'text') o.theme = new Map(on.map((x) => [x.panel.origin, themeOf(x.panel.settings)]));
    did.set(r.id, o);
    return t.change.length ? send(r, t.change.map((p) => [p.origin, value]), o) : soon();
  }

  /** Each panel's value from before the change, on the ones that took it. */
  function undo(r, o) {
    const back = [...o.result].filter(([, x]) => x.state === 'done' || x.state === 'pending').map(([origin]) => [origin, o.was.get(origin)]);
    const u = { ...o, value: null, undo: true, cant: [], result: new Map() };
    did.set(r.id, u);
    return send(r, back, u);
  }

  /** Saves `[address, value, answer]` each, all panels at once; [answer] is the question's a person agreed to. */
  async function send(r, writes, o) {
    const stale = ctx.stale();
    o.saving = true;
    o.sending = new Set(writes.map(([origin]) => origin));
    soon();
    try {
      const access = await ctx.access();
      if (!access || stale()) return;
      await Promise.all(writes.map(([origin, value, answer]) => inTurn(origin, async () => {
        const p = ctx.panels().find((x) => x.origin === origin);
        const x = stale() || !p ? { state: 'failed', why: words.unreachable }
          : await writeSetting(p, access, { section: r.section, key: itemOn(p, r)?.key ?? r.key, value, ...(answer ? { answer } : {}) }, undefined, WRITE_MS, undefined, stale);
        o.result.set(origin, { ...x, value });
        // Read back rather than assumed: a panel may round a value, and one change can bring other settings along. In turn
        // too: a slower answer from before the next change would show that one's old value.
        if (stale() || !['done', 'pending'].includes(x.state)) return;
        await ctx.again(p);
        if (!o.theme) return;
        const now = () => ctx.panels().find((y) => y.origin === origin);
        if (!o.undo) o.themed = new Map([...(o.themed ?? []), [origin, themeOf(now()?.settings)]]);
        else if (await backToTheme(now(), access, o.theme.get(origin), o.themed?.get(origin), stale)) await ctx.again(p);
      })));
      if (stale()) return;
      o.left = new Map([...o.result.keys()].map((origin) => [origin, valueOn(origin, o)]));
    } finally {
      o.saving = false;
      if (!stale()) draw();
    }
  }

  function inTurn(origin, f) {
    const next = (turns.get(origin) ?? Promise.resolve()).then(f);
    turns.set(origin, next.catch(() => {}));
    return next;
  }

  /** Restarts the app on [panels], where the change waits for it. The value is saved either way: a restart that fails says only that. */
  async function restartThem(o, panels) {
    if (o.restarting) return;
    const stale = ctx.stale();
    o.restarting = true;
    soon();
    try {
      const access = await ctx.access();
      if (!access || stale()) return;
      await Promise.all(panels.map(async (p) => {
        const x = await run(p, access, 'restart', undefined, undefined, undefined, stale);
        o.result.set(p.origin, { ...o.result.get(p.origin), restart: !x.ok, stuck: x.ok ? '' : x.why });
        if (x.ok) for (const ms of [15_000, 40_000]) setTimeout(() => { if (!stale()) ctx.again(p); }, ms);
      }));
    } finally {
      o.restarting = false;
      if (!stale()) draw();
    }
  }

  function clear() {
    held.drop();
    later = false;
    back = null;
    text = '';
    part = '';
    box.value = '';
    did.clear();
    opened.clear();
    to.clear();
    ctx.card.hidden = true;
    ctx.card.replaceChildren();
  }

  return { draw, clear, busy: () => typing() || [...did].some(([id, o]) => o.saving || o.restarting || shown.has(id) && [...o.result.values()].some((x) => x.state === 'ask')) };
}
