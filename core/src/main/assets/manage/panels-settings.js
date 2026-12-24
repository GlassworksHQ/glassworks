/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' Settings: the settings as a panel's own page has them, for the panels named at the top (panels-scope.js). A
// change is saved at once on all of them, a value they don't share shows as mixed, and the last change can be undone. The
// logic is panels-fleet.js'; each change goes to each panel as its own page sends it, checked there like any other.

import { WRITE_MS, fill, usable, words, writeSetting } from './panels-core.js';
import { matrix, options, run, search, spread, takers } from './panels-fleet.js';
import { countText, grouped, h, listed, note, pressing, redraw } from './panels-bits.js';
import { scope } from './panels-scope.js';

/** [ctx]: `card`, `panels()`, `access()`, `again(p)`, `open(p)`, `stale()` (makes a check for "signed out since"), as panels-cards.js'. */
export function settings(ctx) {
  let text = '';
  /** What shows: every section (''), what differs ('~'), or one section by its title. */
  let part = '';
  /** The rows opened to each panel's own value, by id. */
  const opened = new Set();
  /** What the last change of a row did, by its id: `value`, `was` (each panel's value before), `result`, `saving`, `undo`. */
  const did = new Map();
  /** One change at a time per panel, in the order they were made. */
  const turns = new Map();

  const to = scope({ panels: ctx.panels, changed: () => { did.clear(); draw(); } });
  const list = h('div', { class: 'gs' });
  const parts = h('div', { class: 'gst' });
  const box = h('input', { class: 'fld', type: 'search', placeholder: words.findSetting, 'aria-label': words.findSetting, oninput: (e) => { text = e.target.value; rows(); } });
  const top = [h('div', { class: 'gsb' }, to.el, box), parts];
  const held = pressing(ctx.card, () => draw());

  /** Someone is typing a value: the field must still be there when they're done. */
  const typing = () => {
    const a = document.activeElement;
    return list.contains(a) && a.matches('input[type=text],input[type=time]') && a.value !== a.defaultValue;
  };
  let later = false;
  list.addEventListener('focusout', () => setTimeout(() => { if (later) draw(); }, 0));

  function draw() {
    if (held()) return;
    ctx.card.hidden = ctx.panels().filter(usable).length < 2;
    if (ctx.card.hidden) return;
    if ((later = typing())) return;
    if (!ctx.card.contains(list)) ctx.card.replaceChildren(...top, list);
    to.draw();
    rows();
  }

  function rows() {
    const on = to.chosen();
    const every = matrix(on);
    const differ = every.filter((r) => !r.same);
    const groups = [...new Set(every.map((r) => r.group))];
    if (part && part !== '~' && !groups.includes(part)) part = '';
    const tab = (id, label) => h('button', { class: 'pc' + (part === id ? ' on' : ''), type: 'button', 'aria-pressed': String(part === id), 'data-f': 'part:' + id, onclick: () => { part = id; rows(); } }, label);
    redraw(parts, tab('', words.everything), on.length > 1 ? tab('~', words.different + ' · ' + differ.length) : null, ...groups.map((g) => tab(g, g)));
    // Searching looks everywhere, whichever part shows.
    const from = text.trim() || !part ? every : part === '~' ? every.filter((r) => !r.same || did.has(r.id)) : every.filter((r) => r.group === part);
    let group = null;
    const kids = search(from, text).flatMap((r) => {
      const title = r.group === group ? null : h('div', { class: 'gl' }, (group = r.group));
      return [title, row(r, on)];
    });
    redraw(list, ...(kids.length ? kids : [note(!on.length ? words.pickSome : text.trim() ? words.noSetting : words.allSame)]),
      on.length === 1 ? h('div', { class: 'row static note' }, h('span', {}, fill(words.ownPage, { name: on[0].name })), h('button', { class: 'pill sm', type: 'button', 'data-f': 'own', onclick: () => ctx.open(on[0]) }, words.manage)) : null);
  }

  /** One setting: its name, its control for all the picked panels, and under them each panel's own when it's opened. */
  function row(r, on) {
    const now = did.get(r.id);
    // While it saves, a control shows what was picked, on the panels it was picked for.
    const coming = (origins) => now?.saving && now.value !== null && origins.every((o) => now.was.has(o));
    const all = coming(r.on.map((x) => x.panel.origin));
    const mixed = !r.same && !all;
    const missing = on.filter((p) => !r.on.some((x) => x.panel.origin === p.origin)).map((p) => p.name);
    // On a phone, anything but a switch goes under the name.
    const wide = r.kind !== 'switch';
    const says = [r.on.find((x) => x.item.hint)?.item.hint, missing.length && fill(words.notOn, { names: listed(missing) })].filter(Boolean).join(' ');
    // What each has now, as long as that fits in a line or two.
    const has = mixed ? spread(r).map((v) => v.shown + ' (' + listed(v.names) + ')').join(' · ') : '';
    const open = opened.has(r.id) && r.on.length > 1;
    const each = r.on.length > 1 ? h('button', { class: 'chip mx' + (mixed ? ' is' : ''), type: 'button', 'aria-expanded': String(open), 'data-f': 'each:' + r.id, onclick: () => {
      if (open) opened.delete(r.id); else opened.add(r.id);
      rows();
    } }, words.each, h('i', { class: 'chev', 'aria-hidden': 'true' }, '›')) : null;
    return h('div', { class: 'gsr' + (open ? ' on' : '') },
      h('div', { class: 'row static' + (wide ? ' wide' : '') }, h('div', {}, h('b', {}, r.label), says ? h('span', {}, says) : null, has ? h('span', { class: 'has' }, has) : null), each,
        control(r, r.on, all ? now.value : mixed ? null : r.on[0].item.value, 'v:' + r.id)),
      open ? h('div', { class: 'gse' }, ...r.on.map((x) => h('div', { class: 'row static' + (wide ? ' wide' : '') }, h('div', {}, h('b', {}, x.panel.name)),
        control(r, [x], coming([x.panel.origin]) ? now.value : x.item.value, 'v:' + r.id + '\n' + x.panel.origin)))) : null,
      now ? outcome(r, now) : null);
  }

  /** The control for [on]'s panels at [value]; null when they don't share one. What a person picks is saved at once. */
  function control(r, on, value, f) {
    const mixed = value === null;
    const name = { 'aria-label': on.length === 1 && r.on.length > 1 ? r.label + ', ' + on[0].panel.name : r.label, 'data-f': f, disabled: !!did.get(r.id)?.saving };
    const set = (v) => change(r, on, v);
    if (r.kind === 'switch') {
      return h('button', { class: 'tg' + (mixed ? ' mix' : value === 'on' ? ' on' : ''), type: 'button', role: 'checkbox', 'aria-checked': mixed ? 'mixed' : String(value === 'on'), ...name, onclick: () => set(value === 'on' ? 'off' : 'on') }, h('i', {}));
    }
    const choices = options({ ...r, on });
    if (choices) {
      return h('select', { class: 'fld', ...name, onchange: (e) => set(e.target.value) }, mixed ? h('option', { value: '', selected: true, disabled: true }, words.mixed) : null,
        ...choices.map(([v, n]) => h('option', { value: v, selected: v === value }, n)));
    }
    if (r.kind === 'slider') {
      const i = on[0].item;
      const shown = h('output', {}, mixed ? words.mixed : on[0].item.value === value ? i.shown || value : value);
      return h('div', { class: 'slr' }, h('input', { type: 'range', ...name, min: i.min, max: i.max, step: i.step, value: mixed ? spread(r)[0].value : value,
        oninput: (e) => { shown.textContent = e.target.value; }, onchange: (e) => set(e.target.value) }), shown);
    }
    if (r.kind === 'time-range') {
      const [from = '', until = ''] = (value || '').split('-');
      const send = () => { const v = yes.checked ? (a.value && b.value ? a.value + '-' + b.value : null) : ''; if (v !== null && v !== value) set(v); };
      const time = (label, v, part) => h('input', { class: 'fld', type: 'time', 'aria-label': r.label + ', ' + label, 'data-f': f + part, value: v, disabled: name.disabled, onchange: send });
      const yes = h('input', { type: 'checkbox', checked: !!value, ...name, onchange: send });
      yes.indeterminate = mixed;
      const a = time(words.from, from || '22:00', ':from');
      const b = time(words.to, until || '07:00', ':to');
      return h('div', { class: 'gsw' }, h('label', {}, yes, mixed ? words.mixed : words.on), a, h('span', {}, '–'), b);
    }
    return h('input', { class: 'fld', type: 'text', ...name, value: value ?? '', placeholder: mixed ? words.mixed : '', spellcheck: 'false', autocomplete: 'off',
      onchange: (e) => set(e.target.value.trim()), onkeydown: (e) => { if (e.key === 'Enter') e.target.blur(); if (e.key === 'Escape') { e.target.value = e.target.defaultValue; e.target.blur(); } } });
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
    const link = (f, label, onclick) => h('button', { class: 'lk', type: 'button', 'data-f': f + ':' + r.id, onclick }, label);
    const pick = (some) => some.map(([origin]) => r.on.find((x) => x.panel.origin === origin)).filter(Boolean);
    return h('div', { class: 'gso', role: 'status' },
      saved.length ? h('p', { class: 'ok' }, o.undo ? words.undone : countText(words.savedOn, saved.length), ' ', o.undo || asks.length ? null : link('undo', words.undo, () => undo(r, o))) : null,
      restart.length ? h('p', {}, fill(words.restartOn, { names: names(restart) }), ' ', link('restart', words.restartNow, () => restartThem(r, o, pick(restart).map((x) => x.panel)))) : null,
      o.cant.length ? h('p', {}, fill(words.cantTake, { names: listed(o.cant) })) : null,
      ...failed.map(([why, some]) => h('p', { class: 'bad' }, h('b', {}, names(some)), ' ' + why + ' ', link('retry:' + why, words.retry, () => send(r, some.map(([origin, x]) => [origin, x.value]), o)))),
      ...asks.map(([, some]) => {
        const q = some[0][1].ask;
        return h('div', { class: 'cpa' }, h('b', {}, q.title), h('p', {}, names(some) + ': ' + q.detail),
          h('div', { class: 'gsq' },
            h('button', { class: 'pill sm danger', type: 'button', 'data-f': 'yes:' + r.id, onclick: () => send(r, some.map(([origin, x]) => [origin, x.value, x.ask.id]), o) }, q.action || words.confirm),
            h('button', { class: 'pill sm', type: 'button', 'data-f': 'no:' + r.id, onclick: () => {
              for (const [origin] of some) o.result.delete(origin);
              if (!o.result.size) did.delete(r.id);
              rows();
            } }, words.cancel)));
      }));
  }

  /** [value] for [on]'s panels: to the ones it changes. The ones that can't take it keep theirs, and the row says so. */
  function change(r, on, value) {
    const t = takers({ ...r, on }, value);
    if (!t.change.length && !t.cant.length) return rows();
    const o = { value, was: new Map(on.map((x) => [x.panel.origin, x.item.value])), names: new Map(on.map((x) => [x.panel.origin, x.panel.name])), cant: t.cant.map((p) => p.name), result: new Map() };
    did.set(r.id, o);
    return t.change.length ? send(r, t.change.map((p) => [p.origin, value]), o) : rows();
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
    rows();
    try {
      const access = await ctx.access();
      if (!access || stale()) return;
      const went = await Promise.all(writes.map(([origin, value, answer]) => inTurn(origin, async () => {
        const p = ctx.panels().find((x) => x.origin === origin);
        const x = stale() || !p ? { state: 'failed', why: words.pickSome }
          : await writeSetting(p, access, { section: r.section, key: r.key, value, ...(answer ? { answer } : {}) }, undefined, WRITE_MS, undefined, stale);
        o.result.set(origin, { ...x, value });
        return ['done', 'pending'].includes(x.state) ? p : null;
      })));
      if (stale()) return;
      // Read back rather than assumed: a panel may round a value, and one change can bring other settings along.
      await Promise.all(went.filter(Boolean).map((p) => ctx.again(p)));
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

  async function restartThem(r, o, panels) {
    const stale = ctx.stale();
    const access = await ctx.access();
    if (!access || stale()) return;
    await Promise.all(panels.map(async (p) => {
      const x = await run(p, access, 'restart', undefined, undefined, undefined, stale);
      const was = o.result.get(p.origin);
      o.result.set(p.origin, x.ok ? { ...was, restart: false } : { ...was, state: 'failed', why: x.why });
      if (x.ok) for (const ms of [15_000, 40_000]) setTimeout(() => { if (!stale()) ctx.again(p); }, ms);
    }));
    if (!stale()) draw();
  }

  function clear() {
    held.drop();
    later = false;
    text = '';
    part = '';
    box.value = '';
    did.clear();
    opened.clear();
    to.clear();
    ctx.card.hidden = true;
    ctx.card.replaceChildren();
  }

  return { draw, clear, busy: () => typing() || [...did.values()].some((o) => o.saving || [...o.result.values()].some((x) => x.state === 'ask')) };
}
