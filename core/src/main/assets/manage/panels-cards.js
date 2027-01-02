/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' first part (Uplight, #4449): the home's panels over one long lamp, and under it each panel with how it's doing and what
// can be done to it, alone or to every picked one at once. The logic is panels-fleet.js'; panels.js keeps the list and the sign-in.

import { fill, usable, words } from './panels-core.js';
import { ASKS, backupOf, can, doneAfter, drawn, fileName, headline, identify, isOver, level, looksFirst, needs, picture, run, tally, verdict, versionOf, zip } from './panels-fleet.js';
import { countText, dot, h, note, pressing, redraw, save } from './panels-bits.js';

/**
 * [ctx]: `card` (the section to draw in), `panels()` (the list now), `access()` (a token, or null once it has said why
 * there's none), `head(title, ...line)` (the page's headline and the line under it), `again(p)` (asks one panel anew), `find()` (looks for panels anew), `open(p)` (its own Manage page), `signOut`, `stale()` (makes a check for
 * "signed out since"): what a panel answers after a sign-out is neither drawn nor saved, and no token goes out again.
 */
export function cards(ctx) {
  /** The app's mark, for a panel whose screen nobody asked for yet. */
  const mark = document.getElementById('gw-mark');
  /** By address: `shot` ({ url, asleep, at }), `why` there's none, `drawing`, and `said`, the last action's line. */
  const more = new Map();
  /** The panels left out of the toolbar's actions; the rest are in. */
  const out = new Set();
  /** The action waiting for its second click: whose button and which (`f`), the addresses it was asked for (`on`), and since when (`at`). */
  let asking = null;
  let user = '';
  /** The open menu, by whose it is: a redraw leaves it open. */
  let opened = null;
  /** What's been asked of a panel and not answered yet, or only just, as `action address`: a second press sends nothing more. */
  const sent = new Set();
  const isSent = (action, list) => list.length > 0 && list.every((p) => sent.has(action + ' ' + p.origin));
  const held = pressing(ctx.card, () => draw());
  const of = (p) => more.get(p.origin) ?? more.set(p.origin, {}).get(p.origin);
  const picked = () => ctx.panels().filter((p) => usable(p) && !out.has(p.origin));

  const ACTIONS = [['reload', 'reloadIt'], ['update', 'findUpdate'], ['install', 'install'], ['install-frame', 'installFrame'], ['restart', 'restartApp'], ['reboot', 'rebootPanel']];
  const DID = { reload: 'didReload', update: 'didUpdate', install: 'didInstall', 'install-frame': 'didInstallFrame', restart: 'didRestart', reboot: 'didReboot' };
  const TWICE_MS = 1_000;
  const READ_MS = 400;
  /** When to ask a panel again after an action, in ms: once it has had the time to do it. */
  const AGAIN = { update: [6_000], install: [20_000, 60_000], 'install-frame': [45_000, 90_000], restart: [15_000, 40_000], reboot: [45_000, 90_000] };

  /**
   * Runs [go] on those of [panels] that aren't at [action] already. Each is from this press until [go] is done with it, and for
   * [TWICE_MS] at least: a panel nearby answers faster than a double click.
   */
  async function once(action, panels, go) {
    const stale = ctx.stale();
    const list = panels.filter((p) => !sent.has(action + ' ' + p.origin));
    if (!list.length) return;
    const until = Date.now() + TWICE_MS;
    const left = new Set(list);
    const done = (p) => {
      if (left.delete(p)) setTimeout(() => { if (!stale()) { sent.delete(action + ' ' + p.origin); draw(); } }, Math.max(0, until - Date.now()));
    };
    for (const p of list) sent.add(action + ' ' + p.origin);
    draw();
    try {
      await go(list, done);
    } finally {
      list.forEach(done);
    }
  }

  /** Runs [what], called [action], on [panels], each on its own, and says on each card how it went. */
  const each = (action, panels, what) => once(action, panels, async (list, done) => {
    const stale = ctx.stale();
    const access = await ctx.access();
    if (!access || stale()) return;
    await Promise.all(list.map(async (p) => {
      const at = Date.now();
      const r = await what(p, access, stale);
      if (stale()) return;
      of(p).said = r.ok ? { tone: 'ok', text: r.text, after: doneAfter(action, at) } : { tone: 'bad', text: r.why };
      done(p);
      draw();
    }));
  });

  const act = (list, action) => each(action, list, async (p, access, stale) => {
    const r = await run(p, access, action, undefined, undefined, undefined, stale);
    if (r.ok) for (const ms of AGAIN[action] || []) setTimeout(() => ctx.again(p), ms);
    return r.ok ? { ok: true, text: r.pending ? words.pending : words[action === 'install' && p.health.update?.tap ? 'didInstallTap' : DID[action]] } : r;
  });

  const show = (list) => each('identify', list, async (p, access, stale) => ({ text: words.didIdentify, ...(await identify(p, access, undefined, undefined, undefined, stale)) }));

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
      if (large() && big.dataset.of === p.origin) enlarge(p);
    }));
  }

  const backUp = (panels) => once('backup', panels, async (list) => {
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
  });

  // ------------------------------------------------------------------ one panel's screen, large

  const big = h('dialog', { class: 'fbig', 'aria-label': words.screen, onclick: (e) => { if (e.target === big) shrink(); } });
  ctx.card.after(big);
  // A Safari before 15.4 doesn't know the element: it shows by its `open` alone there.
  const large = () => big.hasAttribute('open');
  const shrink = () => (big.close ? big.close() : big.removeAttribute('open'));

  function enlarge(p) {
    const m = of(p);
    big.dataset.of = p.origin;
    big.replaceChildren(
      h('div', { class: 'fbigh' }, h('b', {}, p.name), h('span', {}, m.shot ? when(m.shot) : ''),
        h('button', { class: 'pill sm', type: 'button', disabled: !!m.drawing, onclick: () => look([p], 'full') }, m.drawing ? words.drawing : words.lookAgain),
        h('button', { class: 'pill sm', type: 'button', onclick: shrink }, words.close)),
      m.shot ? h('img', { src: m.shot.url, alt: fill(words.screenOf, { name: p.name }) }) : h('p', {}, m.why || words.drawing));
    if (!large()) big.showModal ? big.showModal() : big.setAttribute('open', '');
  }

  const when = (shot) => [shot.asleep ? words.asleep : '', shot.at.toLocaleTimeString(document.documentElement.lang, { hour: '2-digit', minute: '2-digit' })].filter(Boolean).join(' · ');

  // ------------------------------------------------------------------ the cards

  const menuOpen = () => ctx.card.querySelector('details.fmenu[open]');

  /** Something was picked in the open menu, or a person is done with it. The keyboard goes back to what opened it. */
  function shut() {
    const m = menuOpen();
    if (!m) return;
    const inside = m.contains(document.activeElement);
    opened = null;
    m.open = false;
    if (inside) m.firstChild.focus({ preventScroll: true });
  }

  addEventListener('click', (e) => { const m = menuOpen(); if (m && !m.contains(e.target) && e.target.isConnected) shut(); });
  addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    if (!large()) shut();
    else if (!big.showModal) shrink();
  });

  /** A button for [action] on [list]: one that costs the panel a moment turns into its question first, for just these panels. */
  function button(action, label, list, whose, cls = 'pill sm') {
    const f = whose + ':' + action;
    const on = list.map((p) => p.origin).sort().join(' ');
    // Another panel picked, gone or back since: what was asked isn't what a click would do now.
    if (asking?.f === f && asking.on !== on) asking = null;
    const asked = asking?.f === f ? asking : null;
    const sure = !!asked;
    // Not `disabled` while it's sent: that would take the keyboard's focus off it.
    return h('button', { class: cls + (sure ? ' danger' : ''), type: 'button', 'data-f': f, disabled: !list.length, 'aria-disabled': isSent(action, list) && 'true', onclick: () => {
      if (isSent(action, list)) return;
      if (ASKS.has(action) && !sure) {
        const mine = asking = { f, on, at: performance.now() };
        draw();
        // Not left armed: a click much later means something else.
        return setTimeout(() => { if (asking === mine) { asking = null; draw(); } }, 6_000);
      }
      // The second half of a double click isn't an answer: nobody has read the question yet.
      if (asked && performance.now() - asked.at < READ_MS) return;
      asking = null;
      shut();
      act(list, action);
    } }, sure ? words.sure : label);
  }

  /** [p] over the lamp, drawn in its own shape; once someone asked for it, with what its screen shows. A tap shows that large. */
  function hung(p) {
    const m = of(p);
    const [w, ht] = drawn(p);
    const dark = p.reach.state !== 'asking' && needs(p);
    const seen = m.shot ? h('img', { src: m.shot.url, alt: '' }) : mark.content.cloneNode(true);
    const kids = [h('span', { class: 'dev' }, h('span', { class: 'scrn', style: `--w:${w};--ht:${ht}` }, seen)),
      h('span', { class: 'hn' }, p.name), h('small', { class: m.drawing ? 'fwait' : '' }, m.drawing ? words.drawing : m.shot ? when(m.shot) : m.why || '')];
    const cls = 'fscreen' + (m.shot ? ' has' : '') + (dark ? ' dark' : '');
    if (!can(p, 'screen')) return h('div', { class: cls }, kids);
    return h('button', { class: cls, type: 'button', 'data-f': p.origin + ':screen', 'aria-label': fill(words.screenOf, { name: p.name }), onclick: () => { enlarge(p); look([p], 'full'); } }, kids);
  }

  /** The rest of what a panel (or every picked one) can do, folded away. */
  function menu(list, whose) {
    const kids = ACTIONS.map(([a, w]) => [a, w, list.filter((p) => can(p, a))]).filter(([, , l]) => l.length)
      .map(([a, w, l]) => button(a, words[w], l, whose, 'fitem'));
    const seen = list.filter((p) => can(p, 'screen'));
    if (seen.length) kids.unshift(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':identify', onclick: () => { shut(); show(seen); } }, words.identify));
    if (seen.length && whose !== 'all') kids.unshift(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':screen', onclick: () => { shut(); look(seen); } }, words.look));
    const save = list.filter((p) => can(p, 'backup'));
    if (save.length && whose !== 'all') kids.push(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':backup', onclick: () => { shut(); backUp(save); } }, words.backUp));
    if (whose !== 'all' && list.some((p) => can(p, 'screen'))) kids.push(h('button', { class: 'fitem', type: 'button', 'data-f': whose + ':control', onclick: () => { shut(); ctx.open(list[0], '/remote'); } }, words.control));
    if (!kids.length) return null;
    return h('details', { class: 'fmenu', open: opened === whose || undefined, ontoggle: (e) => {
      // It comes a moment later: the page may have been drawn again since, with another menu in this one's place.
      if (!e.target.isConnected) return;
      if (!e.target.open) { if (opened === whose) opened = null; return; }
      // One at a time: two would lie over each other, and neither says whose it is.
      opened = whose;
      for (const d of ctx.card.querySelectorAll('details[open]')) if (d !== e.target) d.open = false;
    } }, h('summary', { class: 'pill sm', 'data-f': whose + ':more', 'aria-label': words.more }, whose === 'all' ? words.more : '···'), h('div', {}, ...kids));
  }

  /** One panel's row. [main]: it has the page's one white button. [several]: there's a toolbar to pick it for. */
  function card(p, main, several) {
    const v = verdict(p);
    const m = of(p);
    const up = p.reach.state === 'up';
    const [tone, word] = up ? [v.tone, needs(p) ? words.look2 : words.online] : ctx.tone[p.reach.state];
    const where = [p.area || words.noArea, up ? p.settings.frame : p.host, versionOf(p), p.health && fill(words.upFor, { time: p.health.up })].filter(Boolean).join(' · ');
    return h('article', { class: 'fcard', 'data-panel': p.origin, 'aria-label': p.name },
      several && usable(p) ? h('input', { type: 'checkbox', checked: !out.has(p.origin), 'data-f': p.origin + ':pick', 'aria-label': fill(words.pick, { name: p.name }), onchange: (e) => {
        if (e.target.checked) out.delete(p.origin); else out.add(p.origin);
        draw();
      } }) : h('i', { class: 'fno' }),
      h('div', {}, h('b', {}, p.name), h('p', { class: 'fwhere' }, h('span', { class: 'chip' }, v.notes.length ? null : dot(tone), word), ' · ' + where + (p.self ? words.self : '')),
        v.notes.length ? h('ul', { class: 'fnotes' }, ...v.notes.map((n) => h('li', {}, dot(n.tone), h('span', {}, n.text)))) : null,
        m.said ? h('p', { class: 'fsaid', role: 'status' }, dot(m.said.tone), h('span', {}, m.said.text)) : null),
      h('div', { class: 'facts' }, up && can(p, 'install') ? button('install', words.install, [p], p.origin) : null,
        up && can(p, 'install-frame') ? button('install-frame', words.installFrame, [p], p.origin) : null,
        h('button', { class: 'pill sm mg' + (main ? ' primary' : ''), type: 'button', 'data-f': p.origin + ':open', disabled: !up, onclick: () => ctx.open(p) }, words.manage),
        menu([p], p.origin + ':menu')));
  }

  /** What can be done to every picked panel at once. [main]: looking for updates has the page's one white button. */
  function toolbar(list, main) {
    const all = list.filter(usable);
    if (all.length < 2) return null;
    const on = picked();
    const able = (what) => on.filter((p) => can(p, what));
    const [seen, saved, looks] = [able('screen'), able('backup'), able('update')];
    const box = h('input', { type: 'checkbox', checked: on.length === all.length, 'data-f': 'all:pick', onchange: () => {
      if (on.length === all.length) all.forEach((p) => out.add(p.origin)); else out.clear();
      draw();
    } });
    box.indeterminate = on.length > 0 && on.length < all.length;
    return h('div', { class: 'fbar' }, h('label', {}, box, countText(words.picked, on.length)),
      h('div', { class: 'acts' }, h('button', { class: 'pill' + (main ? ' primary' : ''), type: 'button', 'data-f': 'all:update', disabled: !looks.length, 'aria-disabled': isSent('update', looks) && 'true', onclick: () => act(looks, 'update') }, words.findUpdate),
        h('button', { class: 'pill', type: 'button', 'data-f': 'all:backup', disabled: !saved.length, 'aria-disabled': isSent('backup', saved) && 'true', onclick: () => backUp(saved) }, words.backUp),
        h('button', { class: 'pill', type: 'button', 'data-f': 'all:screen', disabled: !seen.length, onclick: () => look(seen) }, words.lookAll),
        menu(on, 'all')));
  }

  /** How the home is doing, in one line. */
  function said(list, t) {
    switch (headline(list)) {
      case 'one': return fill(words.oneLook, { name: t.look[0].name });
      case 'many': return countText(words.manyLook, t.look.length);
      case 'fine': return countText(words.allFine, list.length);
      default: return words.title;
    }
  }

  function draw(name = user) {
    user = name;
    if (held()) return;
    const list = looksFirst(ctx.panels());
    // "Restarting…" goes once the panel answers again.
    for (const p of list) if (isOver(of(p).said, p)) of(p).said = null;
    const t = tally(list);
    ctx.head(said(list, t), fill(words.user, { user }) + ' · ', h('button', { class: 'lk', type: 'button', 'data-f': 'signout', onclick: ctx.signOut }, words.signOut),
      t.asking ? ' · ' + countText(words.stillAsking, t.asking) : '');
    // The first panel to look at that has a page to open; else the way to look for updates.
    const main = t.look.find((p) => p.reach.state === 'up');
    // Out only when every one of them needs a look.
    const none = list.length > 0 && t.look.length === list.length;
    const tools = toolbar(list, !main);
    redraw(ctx.card,
      list.length ? h('div', { class: 'home' + (list.length > 6 ? ' many' : '') }, h('div', { class: 'lamp' + (none ? ' off' : ''), style: `--h:${level(list).toFixed(2)}` }), ...ctx.panels().map(hung)) : null,
      ...(list.length ? list.map((p) => card(p, p === main, !!tools)) : [note(words.empty, h('button', { class: 'pill', type: 'button', 'data-f': 'find', onclick: ctx.find }, words.checkAgain))]), tools);
  }

  /** The list is gone (signed out): the pictures go with it. */
  function clear() {
    if (large()) shrink();
    big.replaceChildren();
    for (const m of more.values()) if (m.shot) URL.revokeObjectURL(m.shot.url);
    more.clear();
    asking = opened = null;
    sent.clear();
    held.drop();
  }

  /** Closes the open menu: nobody has it under their hand on another part of the page. */
  function fold() {
    opened = null;
    for (const d of ctx.card.querySelectorAll('details[open]')) d.open = false;
  }

  /** Whether a redraw now would take something from under the person's hand: an open menu. */
  const busy = () => !!ctx.card.querySelector('details[open]');
  return { draw, clear, fold, busy };
}
