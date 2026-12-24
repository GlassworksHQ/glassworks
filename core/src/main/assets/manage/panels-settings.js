/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' "Settings on several panels": every setting the panels have, what each has it set to, and one value for as
// many of them as the person picks. The logic is panels-fleet.js'; each change goes to each panel as its own page sends it,
// checked there like any other.

import { WRITE_MS, fill, usable, words, writeSetting } from './panels-core.js';
import { matrix, options, search, spread, takers } from './panels-fleet.js';
import { countText, h, head, note, pressing, redraw } from './panels-bits.js';

/** [ctx]: `card`, `panels()`, `access()`, `again(p)`, `stale()` (makes a check for "signed out since"), as panels-cards.js'. */
export function settings(ctx) {
  let text = '';
  let all = false;
  /** The open row: `id`, the `value` picked for it, the panels left `out`, and each panel's `result`. */
  let edit = null;
  let sending = false;
  const list = h('div', { class: 'gs' });
  const tabs = h('div', { class: 'gst' });
  const box = h('input', { class: 'fld', type: 'search', placeholder: words.findSetting, 'aria-label': words.findSetting, oninput: (e) => { text = e.target.value; rows(); } });

  const held = pressing(ctx.card, () => draw());

  function draw() {
    const up = ctx.panels().filter(usable);
    ctx.card.hidden = up.length < 2;
    if (ctx.card.hidden || held()) return;
    if (!ctx.card.contains(list)) ctx.card.replaceChildren(head(words.several, h('span', {}, words.severalHint)), h('div', { class: 'gsb' }, box, tabs), list);
    rows();
  }

  function rows() {
    const every = matrix(ctx.panels());
    const differ = every.filter((r) => !r.same);
    const tab = (on, label, n) => h('button', { class: 'pc' + (all === on ? ' on' : ''), type: 'button', 'aria-pressed': String(all === on), 'data-f': 'tab' + on, onclick: () => { all = on; rows(); } }, label + ' · ' + n);
    redraw(tabs, tab(false, words.different, differ.length), tab(true, words.allSettings, every.length));
    // Searching looks through all of them: a setting that's the same everywhere is still one to change everywhere.
    const from = text.trim() || all ? every : every.filter((r) => !r.same || r.id === edit?.id);
    const shown = search(from, text);
    let group = null;
    const kids = shown.flatMap((r) => {
      const title = r.group === group ? null : h('div', { class: 'gl' }, (group = r.group));
      return [title, row(r)];
    });
    redraw(list, ...(kids.length ? kids : [note(text.trim() ? words.noSetting : words.allSame)]));
  }

  function row(r) {
    const open = edit?.id === r.id;
    const values = spread(r);
    const line = values.length === 1 ? values[0].shown + ' · ' + countText(words.onPanels, r.on.length)
      : values.map((v) => v.shown + ' (' + v.names.join(', ') + ')').join(' · ');
    return h('div', { class: 'gsr' + (open ? ' on' : '') },
      h('button', { class: 'row', type: 'button', 'aria-expanded': String(open), 'data-f': r.id, disabled: sending, onclick: () => {
        edit = open ? null : { id: r.id, value: values[0].value, out: new Set(), result: null };
        rows();
      } }, h('div', {}, h('b', {}, r.label), h('span', {}, line)), h('i', { class: 'chev', 'aria-hidden': 'true' }, '›')),
      open ? editor(r) : null);
  }

  /** The control for one value, by the setting's kind. [set] takes what a person picks. */
  function control(r, set) {
    const now = edit.value;
    const name = { 'aria-label': r.label, 'data-f': 'value', disabled: sending };
    const listed = options(r);
    if (listed) return h('select', { class: 'fld', ...name, onchange: (e) => set(e.target.value) }, ...listed.map(([v, n]) => h('option', { value: v, selected: v === now }, n)));
    if (r.kind === 'slider') {
      const i = r.on[0].item;
      const shown = h('output', {}, now);
      return h('div', { class: 'slr' }, h('input', { type: 'range', ...name, min: i.min, max: i.max, step: i.step, value: now,
        oninput: (e) => { shown.textContent = e.target.value; set(e.target.value); } }), shown);
    }
    if (r.kind === 'time-range') {
      const [from = '', to = ''] = now.split('-');
      const send = () => set(on.checked && a.value && b.value ? a.value + '-' + b.value : '');
      const time = (label, value) => h('input', { class: 'fld', type: 'time', 'aria-label': label, value, disabled: sending, oninput: send });
      const on = h('input', { type: 'checkbox', checked: !!now, ...name, onchange: send });
      const a = time(words.from, from || '22:00');
      const b = time(words.to, to || '07:00');
      return h('div', { class: 'gsw' }, h('label', {}, on, words.on), a, h('span', {}, '–'), b);
    }
    return h('input', { class: 'fld', type: 'text', ...name, value: now, spellcheck: 'false', autocomplete: 'off', oninput: (e) => set(e.target.value.trim()) });
  }

  /** The control, and under it who gets the value. Only that part redraws as the value changes, never the control in use. */
  function editor(r) {
    const under = h('div', {});
    const fresh = () => redraw(under, ...who(r));
    fresh();
    return h('form', { class: 'gse', onsubmit: (e) => { e.preventDefault(); apply(r, goes(r), null); } },
      control(r, (v) => { edit.value = v; edit.result = null; fresh(); }), under);
  }

  /** The panels the open row's value goes to: the ones it changes, less the ones left out. */
  const goes = (r) => takers(r, edit.value).change.filter((p) => !edit.out.has(p.origin));

  function who(r) {
    const t = takers(r, edit.value);
    const send = goes(r);
    const asks = edit.result ? r.on.filter((x) => edit.result.get(x.panel.origin)?.state === 'ask') : [];
    const lines = r.on.map(({ panel, item }) => {
      const o = edit.result?.get(panel.origin);
      const can = t.change.includes(panel);
      const say = o && o.state !== 'done' ? (o.state === 'ask' ? words.asks : o.state === 'pending' ? words.pending : o.why)
        : o ? words.changed + (o.restart ? ' ' + fill(words.restartOne, { name: panel.name }) : '')
          : t.have.includes(panel) ? words.hasIt : can ? item.shown || words.none : fill(words.cant, { name: panel.name });
      return h('label', { class: 'row cp' + (o?.state === 'failed' ? ' bad' : '') + (can ? '' : ' quiet') },
        h('input', { type: 'checkbox', checked: can && !edit.out.has(panel.origin), disabled: !can || sending, 'data-f': 'to:' + panel.origin, onchange: (e) => {
          if (e.target.checked) edit.out.delete(panel.origin); else edit.out.add(panel.origin);
          rows();
        } }), h('div', {}, h('b', {}, panel.name), h('span', {}, say)));
    });
    return [...lines,
      asks.length ? h('div', { class: 'cpa' }, ...asks.map(({ panel }) => { const a = edit.result.get(panel.origin).ask; return h('p', {}, panel.name + ': ' + a.title + ' ' + a.detail); }),
        h('button', { class: 'pill danger', type: 'button', 'data-f': 'confirm', disabled: sending, onclick: () => apply(r, asks.map((x) => x.panel), edit.result) }, words.confirm)) : null,
      h('div', { class: 'cpf' }, h('span', {}), h('button', { class: 'pill primary', type: 'submit', 'data-f': 'set', disabled: !send.length || sending },
        sending ? words.setting : send.length ? countText(words.setOn, send.length) : words.nothingToSet))];
  }

  /** Sends the open row's value to [to], all at once: they're separate panels. [asked]: the questions a person agreed to. */
  async function apply(r, to, asked) {
    if (sending) return;
    sending = true;
    const e = edit;
    const stale = ctx.stale();
    rows();
    try {
      const access = await ctx.access();
      if (!access || stale()) return;
      const result = new Map(asked);
      await Promise.all(to.map(async (p) => {
        const id = asked?.get(p.origin)?.ask?.id;
        result.set(p.origin, await writeSetting(p, access, { section: r.section, key: r.key, value: e.value, ...(id ? { answer: id } : {}) }, undefined, WRITE_MS, undefined, stale));
      }));
      if (stale()) return;
      e.result = result;
      // Read back rather than assumed: a panel may round a value, and one change can bring other settings along.
      await Promise.all(to.filter((p) => ['done', 'pending'].includes(result.get(p.origin).state)).map((p) => ctx.again(p)));
    } finally {
      sending = false;
      if (!stale()) draw();
    }
  }

  function clear() {
    held.drop();
    edit = null;
    text = '';
    box.value = '';
    ctx.card.hidden = true;
    ctx.card.replaceChildren();
  }

  return { draw, clear, busy: () => sending || edit !== null };
}
