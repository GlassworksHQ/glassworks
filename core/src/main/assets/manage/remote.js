/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Manage page with this panel's screen (ManageRemote): a picture of it on request, and, where Security allows it,
// touching it from here. Everything goes to this panel only, with this page's session. While in control, pictures come one
// after another, quickly after a touch and slowly otherwise; the panel ends the control of a page that stops asking.

import { continueTo, h } from './panels-bits.js';
import { fill } from './panels-core.js';
import { feed, gesture, nextIn, trail, wheelSwipe } from './remote-core.js';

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
/** Whether the picture is live: a touch goes only to one that is, never to an older one that still stands there. */
const live = feed();
/** This control's number in [live]. */
let session = 0;
let stall = 0;
/** Which picture the page has, in the panel's words: each touch says which one it was made on (ManageRemote.SEEN). */
let seen = '';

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
const again = button(words.signIn, () => signIn(), 'pill sm primary');
/** Home Assistant has to say who this is before anything else here works. */
let asks = root.dataset.signin === '1';

function draw() {
  const had = document.activeElement;
  const inStage = stage.contains(had);
  if (!img.hidden && stage.firstChild !== img) stage.replaceChildren(img);
  stage.classList.toggle('on', on);
  stage.classList.toggle('old', on && !live.left());
  for (const b of [back, home, wake, stop]) b.hidden = !on;
  again.hidden = !asks;
  start.hidden = on || asks || !allowed;
  // Until there's a picture, its button stands where the picture will.
  look.hidden = on || asks || img.hidden;
  if (img.hidden) stage.hidden = asks;
  // The button with the keyboard's focus went away: the focus goes to one that works now, not back to the top of the page.
  if (inStage ? !had.isConnected : root.contains(had) && had.hidden) (on ? wake : asks ? again : inStage || start.hidden ? look : start).focus({ preventScroll: true });
}

let said = '';
function tell(text, tone = '') {
  // Said already: said again with every picture, a screen reader would read it out each time.
  const now = [text, tone, on].join('\n');
  if (now === said) return;
  said = now;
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
    if ((r.headers.get('Content-Type') || '').startsWith('image/')) return { status: r.status, blob: await r.blob(), asleep: r.headers.get('X-Glassworks-Asleep') === '1', seen: r.headers.get('X-Glassworks-Seen') || '' };
    return { status: r.status, body: await r.json().catch(() => null) };
  } catch {
    return { status: 0, body: null };
  } finally {
    clearTimeout(t);
  }
}

/** What went wrong, said; an answer that ends control ends it here too. */
function failed(r) {
  asks = !!(r.body && r.body.signIn);
  if (r.status === 410 || r.status === 401 || r.status === 403) over();
  tell((r.body && r.body.problem) || (r.status === 401 ? words.signedOut : words.gone), asks ? 'work' : 'bad');
}

/** To Home Assistant's login, and back to this page. */
async function signIn() {
  const r = await continueTo(csrf, '/remote', words.gone);
  if (r) tell(r, 'bad');
}

/** What a finger or a wheel has begun goes nowhere: the picture it began on is gone. */
function letGo() {
  path = null;
  clearTimeout(wheel?.timer);
  wheel = null;
}

function over() {
  on = false;
  live.lost();
  letGo();
  clearTimeout(timer);
  clearTimeout(stall);
  draw();
}

/** Says so when the picture grows old: pictures stopped coming, or come too slowly to touch anything by. */
function watch() {
  clearTimeout(stall);
  if (!on) return;
  draw();
  const ms = live.left();
  if (ms) stall = setTimeout(watch, ms);
  else tell(missed ? words.gone : live.slow() ? words.slow : words.looking, 'work');
}

/** Asks for the screen once; a second call while one is on its way waits for that one. */
function picture() {
  const [inControl, mine, asked] = [on, session, Date.now()];
  // One that control began or ended after is about before: nobody waits for it.
  if (looking?.inControl === inControl && looking.mine === mine) return looking.coming;
  const me = { inControl, mine };
  looking = me;
  me.coming = (async () => {
    if (!on) tell(words.looking);
    const r = await post({ to: 'picture', ...(inControl ? { live: '1' } : {}) });
    // Control ended or began meanwhile: this answer is about before.
    if (inControl !== on || mine !== session) return;
    if (r.blob) {
      const url = URL.createObjectURL(r.blob);
      const came = await new Promise((ok) => { img.onload = () => ok(true); img.onerror = () => ok(false); img.src = url; });
      if (shown) URL.revokeObjectURL(shown);
      shown = url;
      if (inControl !== on || mine !== session) return;
      missed = 0;
      img.hidden = false;
      // Only what's on the page now can be touched: a picture that didn't load isn't.
      if (came && on) live.shown(asked, mine);
      else live.lost();
      seen = r.seen;
      watch();
      draw();
      if (on && !live.left()) return;
      if (r.asleep) tell(words.asleep, on ? 'work' : '');
      else tell(on ? words.live + ' ' + words.hint : fill(words.seen, { time: new Date().toLocaleTimeString(document.documentElement.lang) }));
      return;
    }
    // What stands there is from before: nothing to touch until the next one.
    live.lost();
    clearTimeout(stall);
    draw();
    // The panel busy, or a short gap on the network, isn't the end; a panel that stays away is.
    if (on && (r.status === 0 || r.status === 503) && ++missed < 6) return tell(words.gone, 'work');
    if (on && r.status === 0) { over(); return tell(words.lost, 'bad'); }
    failed(r);
  })().finally(() => { if (looking === me) looking = null; });
  return me.coming;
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
  // The picture that's there is from before control: it says it's live once one of now is.
  session = live.restart();
  draw();
  tell(words.looking, 'work');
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
function play(g, under) {
  // For as long as the picture it began on may be touched, not whichever one is live once it's made or its turn comes.
  const [mine, by] = [session, Date.now() + under.left];
  if (g) queue = queue.then(() => (on && mine === session && live.left() && Date.now() < by ? act({ to: 'touch', g, seen: under.seen }) : null));
}
/** The picture a gesture begins on: which one, and how long it may still be touched. */
const beginsOn = () => ({ left: live.left(), seen });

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
  if (!live.left()) return;
  img.setPointerCapture(e.pointerId);
  path = { ...trail(at(e), e.timeStamp), under: beginsOn() };
  ripple(at(e));
});
img.addEventListener('pointermove', (e) => { if (path && e.isPrimary) path.add(at(e), e.timeStamp); });
img.addEventListener('pointerup', (e) => {
  if (!path || !e.isPrimary) return;
  path.add(at(e), e.timeStamp);
  play(gesture(path.points), path.under);
  path = null;
});
img.addEventListener('pointercancel', () => { path = null; });
img.addEventListener('contextmenu', (e) => { if (on) e.preventDefault(); });

let wheel = null;
img.addEventListener('wheel', (e) => {
  if (!on) return;
  e.preventDefault();
  if (!live.left()) return;
  // A wheel turns in many small steps: they make one swipe.
  wheel ??= { from: at(e), dx: 0, dy: 0, under: beginsOn() };
  const b = img.getBoundingClientRect();
  const line = e.deltaMode === 1 ? 24 : e.deltaMode === 2 ? b.height : 1;
  wheel.dx += (e.deltaX * line) / b.width;
  wheel.dy += (e.deltaY * line) / b.height;
  clearTimeout(wheel.timer);
  wheel.timer = setTimeout(() => { const w = wheel; wheel = null; play(wheelSwipe(w.from, w.dx, w.dy), w.under); }, 90);
}, { passive: false });

document.addEventListener('visibilitychange', () => {
  if (!on) return;
  // Nobody asks for pictures while nobody looks: back here, the one that stands there is old.
  live.lost();
  letGo();
  watch();
  if (!document.hidden) follow();
});
// Leaving the page: tell the panel, so its banner goes at once. The panel notices by itself if this doesn't arrive.
addEventListener('pagehide', () => { if (on) navigator.sendBeacon('/remote/stop', new URLSearchParams({ csrf })); });

root.replaceChildren(h('div', { class: 'rmb' }, say, again, look, start, back, home, wake, stop), stage);
stage.replaceChildren(button(words.look, () => picture()));
draw();
if (asks) tell(words.again, 'work');
