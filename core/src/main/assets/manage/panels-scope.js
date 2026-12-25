/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// "Applying settings to [All 5 panels]": which panels the Settings tab reads and changes. All of them until someone says
// otherwise, in a menu with every panel in it.

import { fill, usable, words } from './panels-core.js';
import { countText, h, redraw } from './panels-bits.js';

/** [ctx]: `panels()`, and `changed()`, told when a person picks other panels. */
export function scope(ctx) {
  /** The picked panels' addresses, or null for all of them, whichever they are. */
  let only = null;

  const label = h('span', { id: 'gw-scope' });
  const items = h('div', {});
  const menu = h('details', { class: 'fmenu fscope' }, h('summary', { class: 'pill sm', 'aria-labelledby': 'gw-applying gw-scope' }, label, h('i', { class: 'chev', 'aria-hidden': 'true' }, '›')), items);
  const rest = h('span', { class: 'fw' });
  const el = h('div', { class: 'fsay' }, h('span', { id: 'gw-applying' }, words.applying), menu, rest);
  addEventListener('click', (e) => { if (menu.open && !menu.contains(e.target)) menu.open = false; });
  menu.addEventListener('keydown', (e) => { if (e.key === 'Escape') { menu.open = false; menu.firstChild.focus(); } });

  /** The panels a change goes to now. A picked one that can't be reached is left out, never replaced by the others. */
  const chosen = () => ctx.panels().filter((p) => usable(p) && (only === null || only.has(p.origin)));

  /** [next]: the addresses picked, or null for all. Picked one by one they stay just those, whichever panel comes back later. */
  function pick(next) {
    only = next && ctx.panels().every((p) => next.has(p.origin)) ? null : next;
    draw();
    ctx.changed();
  }

  function draw() {
    const up = ctx.panels().filter(usable);
    const on = chosen();
    const down = ctx.panels().length - up.length;
    label.textContent = only === null ? words.everyPanel : on.length === 1 ? on[0].name : fill(words.someOf, { count: on.length, total: up.length });
    rest.textContent = down ? countText(words.outOfReach, down) : '';
    const box = (name, checked, f, set) => h('label', {}, h('input', { type: 'checkbox', checked, 'data-f': f, onchange: (e) => set(e.target.checked) }), h('span', {}, name));
    redraw(items,
      h('div', { class: 'fopt' }, box(words.everyPanel, only === null, 'scope:all', (yes) => pick(yes ? null : new Set()))),
      ...ctx.panels().map((p) => (usable(p)
        ? h('div', { class: 'fopt' },
          box(p.name, on.includes(p), 'scope:' + p.origin, (yes) => {
            // A picked one that can't be reached now stays picked.
            const next = new Set(only ?? up.map((x) => x.origin));
            if (yes) next.add(p.origin); else next.delete(p.origin);
            pick(next);
          }),
          h('button', { class: 'lk', type: 'button', 'data-f': 'only:' + p.origin, 'aria-label': fill(words.onlyThis, { name: p.name }), onclick: () => { menu.open = false; pick(new Set([p.origin])); } }, words.only))
        : h('div', { class: 'fopt quiet' }, h('span', {}, p.name), h('span', {}, words.notNow)))));
  }

  function clear() {
    only = null;
    menu.open = false;
  }

  return { el, chosen, draw, clear };
}
