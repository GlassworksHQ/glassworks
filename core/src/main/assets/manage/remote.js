/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Manage page with this panel's screen (ManageRemote): a picture of it on request, and, where Security allows it,
// touching it from here. Everything goes to this panel only, with this page's session. While in control, pictures come one
// after another, quickly after a touch and slowly otherwise; the panel ends the control of a page that stops asking.

import { h } from './panels-bits.js';
import { fill } from './panels-core.js';
import { gesture, nextIn, trail, wheelSwipe } from './remote-core.js';

const root = document.getElementById('gw-remote');
const words = JSON.parse(root.dataset.words);
const csrf = root.dataset.csrf;
const allowed = root.dataset.allowed === '1';

let on = false;
let touchedAt = 0;
let shown = null;
let looking = null;
let starting = false;
let timer = 0;
/** Pictures in a row that didn't come. */
let missed = 0;

const say = h('p', { role: 'status' });
const img = h('img', { alt: words.screen, draggable: 'false', hidden: true });
const stage = h('div', { class: 'rms' });
const button = (word, act, cls = 'pill sm') => h('button', { class: cls, type: 'button', onclick: act }, word);
const look = button(words.look, () => picture());
const start = button(words.start, () => take(), 'pill sm primary');
const back = button(words.back, () => press('back'));
const home = button(words.home, () => press('home'));
const wake = button(words.wake, () => press('wake'));
const stop = button(words.stop, () => leave(), 'pill sm primary');

function draw() {
  const had = document.activeElement;
  const inStage = stage.contains(had);
  if (!img.hidden && stage.firstChild !== img) stage.replaceChildren(img);
  stage.classList.toggle('on', on);
  for (const b of [back, home, wake, stop]) b.hidden = !on;
  start.hidden = on || !allowed;
  // Until there's a picture, its button stands where the picture will.
  look.hidden = on || img.hidden;
  // The button with the keyboard's focus went away: the focus goes to one that works now, not back to the top of the page.
  if (inStage ? !had.isConnected : root.contains(had) && had.hidden) (on ? wake : inStage || start.hidden ? look : start).focus({ preventScroll: true });
}

function tell(text, tone = '') {
  say.className = tone === 'bad' ? 'bad' : '';
  say.replaceChildren(...(on || tone ? [h('i', { class: 'dot ' + (tone || 'ok') })] : []), text);
}

/**
 * One POST to this panel's `/remote/[to]`, with [form]: `{ status, body }` with the answer's JSON, or its picture as
 * `blob`; status 0 when nothing came.
 */
async function post({ to, ...form }) {
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), 20_000);
  try {
    const r = await fetch('/remote/' + to, { method: 'POST', body: new URLSearchParams({ csrf, ...form }), redirect: 'error', signal: c.signal });
    if ((r.headers.get('Content-Type') || '').startsWith('image/')) return { status: r.status, blob: await r.blob(), asleep: r.headers.get('X-Glassworks-Asleep') === '1' };
    return { status: r.status, body: await r.json().catch(() => null) };
  } catch {
    return { status: 0, body: null };
  } finally {
    clearTimeout(t);
  }
}

/** What went wrong, said; an answer that ends control ends it here too. */
function failed(r) {
  if (r.status === 410 || r.status === 401 || r.status === 403) over();
  tell(r.status === 401 ? words.signedOut : (r.body && r.body.problem) || words.gone, 'bad');
}

function over() {
  on = false;
  clearTimeout(timer);
  draw();
}

/** Asks for the screen once; a second call while one is on its way waits for that one. */
function picture() {
  looking ??= (async () => {
    if (!on) tell(words.looking);
    const live = on;
    const r = await post({ to: 'picture', ...(live ? { live: '1' } : {}) });
    // Control ended or began meanwhile: this answer is about before.
    if (live !== on) return;
    if (r.blob) {
      missed = 0;
      const url = URL.createObjectURL(r.blob);
      await new Promise((ok) => { img.onload = img.onerror = ok; img.src = url; });
      if (shown) URL.revokeObjectURL(shown);
      shown = url;
      img.hidden = false;
      draw();
      if (r.asleep) tell(words.asleep, on ? 'work' : '');
      else tell(on ? words.live + ' ' + words.hint : fill(words.seen, { time: new Date().toLocaleTimeString(document.documentElement.lang) }));
      return;
    }
    // The panel busy, or a short gap on the network, isn't the end; a panel that stays away is.
    if (on && (r.status === 0 || r.status === 503) && ++missed < 6) return tell(words.gone, 'work');
    if (on && r.status === 0) { over(); return tell(words.lost, 'bad'); }
    failed(r);
  })().finally(() => { looking = null; });
  return looking;
}

/** Keeps the pictures coming while in control. A page nobody looks at stops asking, and the panel ends its control. */
async function follow() {
  clearTimeout(timer);
  if (!on) return;
  if (!document.hidden) await picture();
  if (on) timer = setTimeout(follow, nextIn(Date.now() - touchedAt));
}

async function take() {
  // Not `disabled`: that would take the keyboard's focus off the button.
  if (starting) return;
  starting = true;
  tell(words.starting);
  const r = await post({ to: 'start' });
  starting = false;
  if (r.status !== 200) return failed(r);
  on = true;
  missed = 0;
  touchedAt = Date.now();
  draw();
  tell(words.live + ' ' + words.hint);
  follow();
}

async function leave() {
  over();
  tell(words.ended);
  await post({ to: 'stop' });
}

async function act(form) {
  touchedAt = Date.now();
  const r = await post(form);
  if (!on) return;
  if (r.status !== 200) return failed(r);
  follow();
}

const press = (k) => act({ to: 'key', k });

// ------------------------------------------------------------------ touching

/** One gesture at a time, in the order they were made: a quick double click is two taps, one after the other. */
let queue = Promise.resolve();
const play = (g) => { if (g) queue = queue.then(() => (on ? act({ to: 'touch', g }) : null)); };

let path = null;
const at = (e) => { const b = img.getBoundingClientRect(); return [(e.clientX - b.left) / b.width, (e.clientY - b.top) / b.height]; };

function ripple([x, y]) {
  const b = img.getBoundingClientRect();
  const s = stage.getBoundingClientRect();
  const r = h('i', { class: 'rmt', 'aria-hidden': 'true', onanimationend: (e) => e.target.remove() });
  r.style.left = b.left - s.left + x * b.width + 'px';
  r.style.top = b.top - s.top + y * b.height + 'px';
  stage.append(r);
}

img.addEventListener('pointerdown', (e) => {
  if (!on || !e.isPrimary || e.button !== 0) return;
  e.preventDefault();
  img.setPointerCapture(e.pointerId);
  path = trail(at(e), e.timeStamp);
  ripple(at(e));
});
img.addEventListener('pointermove', (e) => { if (path && e.isPrimary) path.add(at(e), e.timeStamp); });
img.addEventListener('pointerup', (e) => {
  if (!path || !e.isPrimary) return;
  path.add(at(e), e.timeStamp);
  play(gesture(path.points));
  path = null;
});
img.addEventListener('pointercancel', () => { path = null; });
img.addEventListener('contextmenu', (e) => { if (on) e.preventDefault(); });

let wheel = null;
img.addEventListener('wheel', (e) => {
  if (!on) return;
  e.preventDefault();
  // A wheel turns in many small steps: they make one swipe.
  wheel ??= { from: at(e), dx: 0, dy: 0 };
  const b = img.getBoundingClientRect();
  const line = e.deltaMode === 1 ? 24 : e.deltaMode === 2 ? b.height : 1;
  wheel.dx += (e.deltaX * line) / b.width;
  wheel.dy += (e.deltaY * line) / b.height;
  clearTimeout(wheel.timer);
  wheel.timer = setTimeout(() => { const w = wheel; wheel = null; play(wheelSwipe(w.from, w.dx, w.dy)); }, 90);
}, { passive: false });

document.addEventListener('visibilitychange', () => { if (on && !document.hidden) follow(); });
// Leaving the page: tell the panel, so its banner goes at once. The panel notices by itself if this doesn't arrive.
addEventListener('pagehide', () => { if (on) navigator.sendBeacon('/remote/stop', new URLSearchParams({ csrf })); });

root.replaceChildren(h('div', { class: 'rmb' }, say, look, start, back, home, wake, stop), stage);
stage.replaceChildren(button(words.look, () => picture()));
draw();
