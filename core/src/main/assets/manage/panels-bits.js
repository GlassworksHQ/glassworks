/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The All panels page's bits every part of it draws with (#466): elements made from code, so nothing from outside is ever
// read as HTML.

import { fill } from './panels-core.js';

const rules = new Intl.PluralRules(document.documentElement.lang);
/** The form of [forms] for [count] in the page's language, with [count] and [args] in it. */
export function countText(forms, count, args = {}) {
  return fill(forms[rules.select(count)] ?? forms.other, { ...args, count });
}

export function h(tag, attrs, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === false || v == null) continue;
    if (k === 'class') e.className = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const k of kids.flat()) if (k != null && k !== false) e.append(k);
  return e;
}

/** "Kitchen panel, Bedroom panel, and Hallway tablet", in the page's language. */
export const listed = (names) => new Intl.ListFormat(document.documentElement.lang, { type: 'conjunction' }).format(names);

/** [some] by what [key] says of each, as `[key, [...]]`, in the order they come. */
export function grouped(some, key) {
  const by = new Map();
  for (const x of some) by.set(key(x), [...(by.get(key(x)) || []), x]);
  return [...by];
}

export const dot = (tone) => h('i', { class: 'dot ' + tone });
export const head = (title, ...right) => h('div', { class: 'lh' }, h('b', {}, title), ...right);
export const note = (text, ...right) => h('div', { class: 'row static note' }, h('span', {}, text), ...right);

/**
 * [card] with [kids] instead of what it holds, keeping the keyboard where it was: the element with the same `data-f` gets
 * the focus back, so a list that redraws as panels answer doesn't throw a person out of it.
 */
export function redraw(card, ...kids) {
  const at = card.contains(document.activeElement) ? document.activeElement.dataset.f : null;
  card.replaceChildren(...kids.filter(Boolean));
  if (at) card.querySelector('[data-f="' + CSS.escape(at) + '"]')?.focus({ preventScroll: true });
}

/**
 * For a card that redraws as panels answer: says whether a press on [card] is under way, when the redraw must wait, since the
 * button under it must still be there for its click. [draw] then runs once the press is over, unless
 * the card was cleared meanwhile (`drop`).
 */
export function pressing(card, draw) {
  let pressed = false;
  let waiting = false;
  card.addEventListener('pointerdown', (e) => { pressed = !e.button; });
  // A context menu, a drag or another window can take the press without a pointerup.
  for (const over of ['pointerup', 'pointercancel', 'contextmenu', 'dragstart', 'blur']) addEventListener(over, () => {
    pressed = false;
    // The click comes after the pointer's own events.
    if (waiting) setTimeout(() => { if (waiting && !pressed) { waiting = false; draw(); } }, 0);
  });
  const held = () => (waiting = pressed);
  held.drop = () => { waiting = false; };
  return held;
}

/**
 * Leaves for Home Assistant's login, to come back to [next] signed in again (`POST /manage/ha`, this panel's own address, with the form token). Gives
 * back what's wrong, in the panel's words or [gone], when it stays.
 */
export async function continueTo(csrf, next, gone) {
  try {
    const r = await fetch('/manage/ha', { method: 'POST', body: new URLSearchParams({ csrf, next, go: 'json' }), redirect: 'error', cache: 'no-store' });
    const body = await r.json();
    if (r.status !== 200 || !body.url) return body.problem || gone;
    location.assign(body.url);
    return null;
  } catch {
    return gone;
  }
}

/** Saves [bytes] (or a text) as the file [name]. */
export function save(name, bytes, type) {
  const url = URL.createObjectURL(new Blob([bytes], { type }));
  const a = h('a', { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}
