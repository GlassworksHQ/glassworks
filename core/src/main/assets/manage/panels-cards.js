/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' cards: each panel with how it's doing, its screen on request, and what can be done to it, alone or to every
// picked one at once. The logic is panels-fleet.js'; panels.js keeps the list and the sign-in.

import { fill, usable, words } from './panels-core.js';
import { ASKS, backupOf, can, fileName, identify, picture, run, tally, verdict, zip } from './panels-fleet.js';
import { chip, countText, dot, h, head, note, redraw, save } from './panels-bits.js';

/**
 * [ctx]: `card` (the section to draw in), `panels()` (the list now), `access()` (a token, or null once it has said why
 * there's none), `again(p)` (asks one panel anew), `open(p)` (its own Manage page), `signOut`, `stale()` (makes a check for
 * "signed out since"): what a panel answers after a sign-out is neither drawn nor saved, and no token goes out again.
 */
export function cards(ctx) {
  /** By address: `shot` ({ url, asleep, at }), `why` there's none, `drawing`, and `said`, the last action's line. */
  const more = new Map();
  /** The panels left out of the toolbar's actions; the rest are in. */
  const out = new Set();
  /** The action waiting for its second click: its name and whose button. */
  let asking = null;
  let user = '';
  /** The open menu, by whose it is: a redraw leaves it open. */
  let opened = null;
  /** A press on the card under way, and a redraw that waits for its end: the button under it must still be there. */
  let pressed = false;
  let waiting = false;
  ctx.card.addEventListener('pointerdown', () => { pressed = true; });
  for (const over of ['pointerup', 'pointercancel']) addEventListener(over, () => {
    pressed = false;
    // The click comes after the pointer's own events.
    if (waiting) setTimeout(() => { if (waiting && !pressed) draw(); }, 0);
  });
  const of = (p) => more.get(p.origin) ?? more.set(p.origin, {}).get(p.origin);
  const picked = () => ctx.panels().filter((p) => usable(p) && !out.has(p.origin));

  const ACTIONS = [['reload', 'reloadIt'], ['update', 'findUpdate'], ['install', 'install'], ['restart', 'restartApp']];
  const DID = { reload: 'didReload', update: 'didUpdate', install: 'didInstall', restart: 'didRestart' };
  /** When to ask a panel again after an action, in ms: once it has had the time to do it. */
  const AGAIN = { update: [6_000], install: [20_000, 60_000], restart: [15_000, 40_000] };

  /** Runs [what] on [list], each on its own, and says on each card how it went. */
  async function each(list, what) {
    const stale = ctx.stale();
    const access = await ctx.access();
    if (!access || stale()) return;
    await Promise.all(list.map(async (p) => {
      const r = await what(p, access, stale);
      if (stale()) return;
      of(p).said = r.ok ? { tone: 'ok', text: r.text } : { tone: 'bad', text: r.why };
      draw();
    }));
  }

  const act = (list, action) => each(list, async (p, access, stale) => {
    const r = await run(p, access, action, undefined, undefined, undefined, stale);
    if (r.ok) for (const ms of AGAIN[action] || []) setTimeout(() => ctx.again(p), ms);
    return r.ok ? { ok: true, text: words[action === 'install' && p.health.update?.tap ? 'didInstallTap' : DID[action]] } : r;
  });

  const show = (list) => each(list, async (p, access, stale) => ({ text: words.didIdentify, ...(await identify(p, access, undefined, undefined, undefined, stale)) }));

  async function look(list, size = 'small') {
    const stale = ctx.stale();
    const access = await ctx.access();
    if (!access || stale()) return;
    await Promise.all(list.map(async (p) => {
      const m = of(p);
      if (m.drawing) return;
      m.drawing = true;
      draw();
      const r = await picture(p, access, size);
      if (stale()) return;
      m.drawing = false;
      if (m.shot) URL.revokeObjectURL(m.shot.url);
      m.shot = r.blob ? { url: URL.createObjectURL(r.blob), asleep: r.asleep, at: new Date() } : null;
      m.why = r.why;
      draw();
      if (big.open && big.dataset.of === p.origin) enlarge(p);
    }));
  }

  async function backUp(list) {
    const stale = ctx.stale();
    const access = await ctx.access();
    if (!access || stale()) return;
    const files = [];
    const names = new Set();
    // Names first, in the list's order: the same panels give the same files each time.
    const wanted = list.map((p) => [p, fileName(p.name, names)]);
    await Promise.all(wanted.map(async ([p, name]) => {
      const text = await backupOf(p, access, undefined, undefined, undefined, stale);
      if (stale()) return;
      if (text) files.push([name, text]);
      of(p).said = text ? { tone: 'ok', text: words.didBackup } : { tone: 'bad', text: fill(words.noBackup, { name: p.name }) };
    }));
    if (stale()) return;
    draw();
    if (!files.length) return;
    const d = new Date();
    const day = [d.getFullYear(), d.getMonth() + 1, d.getDate()].map((n) => String(n).padStart(2, '0')).join('');
    if (list.length === 1) save(files[0][0], files[0][1], 'application/json');
    else save('glassworks-backups-' + day + '.zip', zip(files.sort(([a], [b]) => (a < b ? -1 : 1)), d), 'application/zip');
  }

  // ------------------------------------------------------------------ one panel's screen, large

  const big = h('dialog', { class: 'fbig', 'aria-label': words.screen, onclick: (e) => { if (e.target === big) big.close(); } });
  ctx.card.after(big);

  function enlarge(p) {
    const m = of(p);
    big.dataset.of = p.origin;
    big.replaceChildren(
      h('div', { class: 'fbigh' }, h('b', {}, p.name), h('span', {}, m.shot ? when(m.shot) : ''),
        h('button', { class: 'pill sm', type: 'button', disabled: !!m.drawing, onclick: () => look([p], 'full') }, m.drawing ? words.drawing : words.lookAgain),
        h('button', { class: 'pill sm', type: 'button', onclick: () => big.close() }, words.close)),
      m.shot ? h('img', { src: m.shot.url, alt: fill(words.screenOf, { name: p.name }) }) : h('p', {}, m.why || words.drawing));
    if (!big.open) big.showModal();
  }

  const when = (shot) => [shot.asleep ? words.asleep : '', shot.at.toLocaleTimeString(document.documentElement.lang, { hour: '2-digit', minute: '2-digit' })].filter(Boolean).join(' · ');

  // ------------------------------------------------------------------ the cards

  /** A button for [action] on [list]: one that costs the panel a moment turns into its question first. */
  function button(action, label, list, whose, cls = 'pill sm') {
    const f = whose + ':' + action;
    const sure = asking === f;
    return h('button', { class: cls + (sure ? ' danger' : ''), type: 'button', 'data-f': f, disabled: !list.length, onclick: () => {
      if (ASKS.has(action) && !sure) {
        asking = f;
        draw();
        // Not left armed: a click much later means something else.
        return setTimeout(() => { if (asking === f) { asking = null; draw(); } }, 6_000);
      }
      asking = null;
      act(list, action);
    } }, sure ? words.sure : label);
  }

  function screen(p) {
    const m = of(p);
    // A panel with no screen to show here has no empty frame for one either.
    if (!m.shot && !m.why && !m.drawing && !can(p, 'screen')) return null;
    const name = fill(words.screenOf, { name: p.name });
    if (m.shot) return h('button', { class: 'fscreen has', type: 'button', 'data-f': p.origin + ':screen', 'aria-label': name, onclick: () => { enlarge(p); look([p], 'full'); } },
      h('img', { src: m.shot.url, alt: '' }), h('span', {}, when(m.shot)));
    return h('div', { class: 'fscreen' }, m.drawing ? h('span', { class: 'fwait' }, words.drawing) : [m.why ? h('p', {}, m.why) : null,
      can(p, 'screen') ? h('button', { class: 'pill sm', type: 'button', 'data-f': p.origin + ':screen', 'aria-label': name, onclick: () => look([p]) }, m.why ? words.lookAgain : words.look) : null]);
  }

  /** The rest of what a panel (or every picked one) can do, folded away. */
  function menu(list, whose) {
    const kids = ACTIONS.map(([a, w]) => [a, w, list.filter((p) => can(p, a))]).filter(([, , l]) => l.length)
      .map(([a, w, l]) => button(a, words[w], l, whose, 'fitem'));
    const save = list.filter((p) => can(p, 'backup'));
    if (save.length && whose !== 'all') kids.push(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':backup', onclick: () => backUp(save) }, words.backUp));
    if (whose !== 'all' && list.some((p) => can(p, 'screen'))) kids.push(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':control', onclick: () => ctx.open(list[0], '/remote') }, words.control));
    if (!kids.length) return null;
    return h('details', { class: 'fmenu', open: opened === whose || undefined, ontoggle: (e) => { if (e.target.open) opened = whose; else if (opened === whose) opened = null; } }, h('summary', { class: 'pill sm', 'data-f': whose + ':more' }, words.more), h('div', {}, ...kids));
  }

  function card(p) {
    const v = verdict(p);
    const m = of(p);
    const up = p.reach.state === 'up';
    const [tone, word] = up ? [v.tone, v.tone === 'bad' ? words.look2 : words.online] : ctx.tone[p.reach.state];
    const where = [p.area || words.noArea, up ? p.settings.frame : p.host, p.reach.version, p.health && fill(words.upFor, { time: p.health.up })].filter(Boolean).join(' · ');
    const install = up && can(p, 'install');
    return h('article', { class: 'fcard ' + (up ? v.tone : 'none'), 'data-panel': p.origin, 'aria-label': p.name },
      screen(p),
      h('div', { class: 'fname' },
        h('label', {}, usable(p) ? h('input', { type: 'checkbox', checked: !out.has(p.origin), 'data-f': p.origin + ':pick', 'aria-label': fill(words.pick, { name: p.name }), onchange: (e) => {
          if (e.target.checked) out.delete(p.origin); else out.add(p.origin);
          draw();
        } }) : null, h('b', {}, p.name)), chip(tone, word)),
      h('p', { class: 'fwhere' }, where + (p.self ? words.self : '')),
      v.notes.length ? h('ul', { class: 'fnotes' }, ...v.notes.map((n) => h('li', { class: n.tone }, dot(n.tone), h('span', {}, n.text)))) : null,
      p.health ? h('dl', { class: 'ftiles' }, ...p.health.tiles.map((t) => h('div', {}, h('dt', {}, t.label), h('dd', {}, dot(t.tone), t.value), t.detail ? h('dd', { class: 'fd' }, t.detail) : null))) : null,
      m.said ? h('p', { class: 'fsaid ' + m.said.tone, role: 'status' }, m.said.text) : null,
      h('div', { class: 'facts' },
        h('button', { class: 'pill sm primary mg', type: 'button', 'data-f': p.origin + ':open', disabled: !up, onclick: () => ctx.open(p) }, words.manage),
        install ? button('install', words.install, [p], p.origin) : null,
        can(p, 'screen') ? h('button', { class: 'pill sm', type: 'button', 'data-f': p.origin + ':identify', onclick: () => show([p]) }, words.identify) : null,
        menu([p], p.origin + ':menu')));
  }

  function toolbar(list) {
    const all = list.filter(usable);
    if (all.length < 2) return null;
    const on = picked();
    const seen = on.filter((p) => can(p, 'screen'));
    const saved = on.filter((p) => can(p, 'backup'));
    const box = h('input', { type: 'checkbox', checked: on.length === all.length, 'data-f': 'all:pick', onchange: () => {
      if (on.length === all.length) all.forEach((p) => out.add(p.origin)); else out.clear();
      draw();
    } });
    box.indeterminate = on.length > 0 && on.length < all.length;
    return h('div', { class: 'fbar' }, h('label', {}, box, countText(words.picked, on.length)),
      h('button', { class: 'pill sm', type: 'button', 'data-f': 'all:screen', disabled: !seen.length, onclick: () => look(seen) }, words.lookAll),
      h('button', { class: 'pill sm', type: 'button', 'data-f': 'all:identify', disabled: !seen.length, onclick: () => show(seen) }, words.identify),
      h('button', { class: 'pill sm', type: 'button', 'data-f': 'all:backup', disabled: !saved.length, onclick: () => backUp(saved) }, words.backUp),
      menu(on, 'all'));
  }

  function draw(name = user) {
    user = name;
    waiting = pressed;
    if (pressed) return;
    const list = ctx.panels();
    const t = tally(list);
    const sum = [t.fine && countText(words.fine, t.fine), t.look && countText(words.needLook, t.look), t.asking && countText(words.stillAsking, t.asking)].filter(Boolean).join(' · ');
    redraw(ctx.card,
      head(list.length ? countText(words.count, list.length) : words.heading, h('span', { class: 'fsum', role: 'status' }, sum),
        h('span', {}, fill(words.user, { user }) + ' · ', h('button', { class: 'lk', type: 'button', 'data-f': 'signout', onclick: ctx.signOut }, words.signOut))),
      toolbar(list),
      list.length ? h('div', { class: 'fgrid' }, ...list.map(card)) : note(words.empty));
  }

  /** The list is gone (signed out): the pictures go with it. */
  function clear() {
    if (big.open) big.close();
    big.replaceChildren();
    for (const m of more.values()) if (m.shot) URL.revokeObjectURL(m.shot.url);
    more.clear();
    asking = opened = null;
    waiting = false;
  }

  /** Whether a redraw now would take something from under the person's hand: an open menu. */
  const busy = () => !!ctx.card.querySelector('details[open]');
  return { draw, clear, busy };
}
