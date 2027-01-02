/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// All panels' "Shards": each official shard, which panels have it, and one button to put it on the picked ones. Only
// official shards: a package from a file or a link takes the code from that panel's screen, on its own Manage page.

import { fill, words } from './panels-core.js';
import { installShard, same, shards as rowsOf } from './panels-fleet.js';
import { countText, h, head, pressing, redraw } from './panels-bits.js';

/** When to ask a panel again, in ms: soon while it's still at it, later once its app has had the time to start again. */
const WHILE = 5_000;
const AFTER = [15_000, 45_000];
/** How long a panel may be at it before the page stops asking. */
const LONGEST = 5 * 60_000;

/**
 * How long the sign-in must last when an install starts. The panel this page is on may be one of them: its app restarts then,
 * and can't renew it (ManageServer.LAST_MS).
 */
const NEEDS = 10 * 60_000;

/** [ctx]: `card`, `panels()`, `access()`, `again(p)`, `stale()`, as panels-cards.js'. */
export function shards(ctx) {
  let open = null;
  /** The panels left out, for the open row. */
  let out = new Set();
  /** What each panel said of a shard, by shard and panel: `{ tone, text, busy, offer, uses }`, the last two being what it's about. */
  const said = new Map();
  const key = (id, p) => id + '\n' + p.origin;
  const held = pressing(ctx.card, () => draw());

  function draw() {
    if (held()) return;
    const rows = rowsOf(ctx.panels());
    ctx.card.hidden = !rows.length;
    if (!rows.length) return;
    for (const r of rows) for (const { panel, shard } of r.on) {
      // Why an install failed goes once the panel offers something else, or has it after all.
      const o = said.get(key(r.id, panel));
      if (o && !o.busy && !shard.working && (shard.offer !== o.offer || shard.uses !== o.uses)) said.delete(key(r.id, panel));
    }
    redraw(ctx.card, head(words.shards, h('span', {}, words.shardsHint)), h('div', { class: 'gs' }, ...rows.map(row)));
  }

  const offers = (r) => r.on.filter(({ panel, shard }) => shard.can && !shard.working && !said.get(key(r.id, panel))?.busy);

  function row(r) {
    const on = open === r.id;
    const updates = offers(r).filter((x) => x.shard.can === 'update').length;
    const line = [r.about, updates && countText(words.shardUpdates, updates)].filter(Boolean).join(' ');
    return h('div', { class: 'gsr' + (on ? ' on' : '') },
      h('button', { class: 'row', type: 'button', 'aria-expanded': String(on), 'data-f': 'shard:' + r.id, onclick: () => {
        open = on ? null : r.id;
        out = new Set();
        draw();
      } }, h('div', {}, h('b', {}, r.name), h('span', {}, line)), h('i', { class: 'chev', 'aria-hidden': 'true' }, '›')),
      on ? editor(r) : null);
  }

  function editor(r) {
    const can = offers(r);
    const send = can.filter((x) => !out.has(x.panel.origin));
    const lines = r.on.map((x) => {
      const o = said.get(key(r.id, x.panel));
      const free = can.includes(x);
      const text = o?.text ?? (x.shard.working ? words.shardWorking : free ? x.shard.offer : x.shard.status);
      return h('label', { class: 'row cp' + (o?.tone === 'bad' ? ' bad' : '') + (free ? '' : ' quiet') },
        h('input', { type: 'checkbox', checked: free && !out.has(x.panel.origin), disabled: !free, 'data-f': 'shard-to:' + x.panel.origin, onchange: (e) => {
          if (e.target.checked) out.delete(x.panel.origin); else out.add(x.panel.origin);
          draw();
        } }), h('div', {}, h('b', {}, x.panel.name), h('span', {}, text)));
    });
    const news = send.filter((x) => x.shard.can === 'install').length;
    const word = !news ? words.updateOn : news === send.length ? words.installOn : words.putOn;
    return h('form', { class: 'gse', onsubmit: (e) => { e.preventDefault(); install(r, send); } },
      ...say(send.length ? send : r.on, 'uses'), ...lines, ...say(send, 'ask'),
      h('div', { class: 'cpf' }, h('span', {}), h('button', { class: 'pill primary', type: 'submit', 'data-f': 'shard-go', disabled: !send.length }, send.length ? countText(word, send.length) : words.nothingToSet)));
  }

  /** What the panels [on] say in [field]: once when it's the same on all, else with the panels it's for. */
  const say = (on, field) => same(on, field).map(({ text, names }, _, all) => h('p', { class: 'fwhere' }, all.length > 1 ? h('b', {}, names.join(', ') + ' ') : null, text));

  /** Puts the shard on each of [to] at once: every panel fetches and checks it for itself. */
  async function install(r, to) {
    const stale = ctx.stale();
    const tell = (p, o) => { said.set(key(r.id, p), o); if (!stale()) draw(); };
    for (const x of to) tell(x.panel, { text: words.shardWorking, busy: true });
    const access = await ctx.access(NEEDS);
    if (!access || stale()) return;
    await Promise.all(to.map(async ({ panel, shard }) => {
      const o = await installShard(panel, access, shard, undefined, undefined, undefined, stale);
      if (stale()) return;
      if (o.why) return tell(panel, { tone: 'bad', text: o.why, offer: shard.offer, uses: shard.uses });
      if (o.pending && !(await finished(r.id, panel, shard, stale))) return stale() ? null : tell(panel, { tone: 'bad', text: fill(words.shardUnsure, { name: panel.name }), offer: shard.offer, uses: shard.uses });
      if (stale()) return;
      tell(panel, { text: words.shardDone, busy: true });
      // Its app starts again now: asked once it has, and from then on the panel's own words show.
      for (const [i, ms] of AFTER.entries()) setTimeout(async () => {
        if (stale()) return;
        await ctx.again(panel);
        if (i === AFTER.length - 1) said.delete(key(r.id, panel));
        if (!stale()) draw();
      }, ms);
    }));
  }

  /** Waits while [p] is at it: true once it has the shard (or its app went to start it), false when it gave up. */
  async function finished(id, p, shard, stale) {
    const now = () => ctx.panels().find((x) => x.origin === p.origin);
    for (const until = Date.now() + LONGEST; Date.now() < until;) {
      await new Promise((ok) => setTimeout(ok, WHILE));
      if (stale()) return false;
      await ctx.again(p);
      const s = now()?.health?.shards?.find((x) => x.id === id);
      if (s && !s.working) return s.offer !== shard.offer;
    }
    return false;
  }

  function clear() {
    held.drop();
    open = null;
    said.clear();
    ctx.card.hidden = true;
    ctx.card.replaceChildren();
  }

  return { draw, clear };
}
