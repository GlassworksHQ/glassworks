/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Overview's live screen (ManageRemote). The drawing of the panel is the page's own; a tap puts the panel's screen in its
// place, for as long as someone looks. A picture lives in this page only: it's taken away, and its memory given back, with the
// next one and whenever this stops.

import { continueTo, h } from './panels-bits.js';
import { watch } from './overview-core.js';

const under = document.getElementById('gw-live');
const glass = document.querySelector('.scrn');
const words = JSON.parse(under.dataset.words);
const csrf = under.dataset.csrf;
const about = under.querySelector('span');
const drawing = glass.firstElementChild;
const form = (id = '1') => new URLSearchParams({ csrf, watch: id });

about.setAttribute('role', 'status');

/** The only addresses this asks, all this panel's own. */
const AT = { start: '/remote/start', picture: '/remote/picture', stop: '/remote/stop' };

/** One POST to [AT]'s [to] about the view [id]: its answer, or its picture as `blob`; status 0 when nothing came. */
async function post(to, id) {
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), 20_000);
  try {
    // nosemgrep: rules_lgpl_javascript_ssrf_rule-node-ssrf -- this panel's own address, and one of three fixed words
    const r = await fetch(AT[to], { method: 'POST', body: form(id), redirect: 'error', cache: 'no-store', signal: c.signal });
    if ((r.headers.get('Content-Type') || '').startsWith('image/')) return { status: r.status, blob: await r.blob() };
    const body = await r.json().catch(() => null);
    return { status: r.status, problem: body && body.problem, watch: body && body.watch, signIn: !!(body && body.signIn) };
  } catch {
    return { status: 0 };
  } finally {
    clearTimeout(t);
  }
}

const img = h('img', { alt: words.screen, draggable: 'false' });
let url = null;

function show(blob) {
  const old = url;
  url = blob && URL.createObjectURL(blob);
  if (url) {
    img.src = url;
    if (glass.firstChild !== img) glass.replaceChildren(img);
  } else {
    img.removeAttribute('src');
    if (glass.firstChild !== drawing) glass.replaceChildren(drawing);
  }
  if (old) URL.revokeObjectURL(old);
}

/** The button goes to Home Assistant first, which has to say who this is, and comes back here. */
let asks = false;

function say(state, text, signIn = false) {
  asks = signIn;
  // Only what changed: a screen reader would read the same line with every picture.
  if (about.textContent !== text) about.textContent = text;
  const word = asks ? words.signIn : state === 'off' ? words.show : words.stop;
  if (button.textContent !== word) button.textContent = word;
}

const live = watch({ post, show, say: (...a) => say(...a), words });
async function press() {
  if (!asks) return live.stop() || live.start();
  const problem = await continueTo(csrf, '/', words.gone);
  if (problem) say('off', problem, true);
}
const button = h('button', { class: 'pill sm', type: 'button', onclick: press }, words.show);
about.after(button);

document.addEventListener('visibilitychange', () => { if (document.hidden) live.stop(); });
// Leaving the page: an ordinary request may not get out any more. The panel notices by itself if this one doesn't either.
addEventListener('pagehide', () => live.stop((id) => navigator.sendBeacon(AT.stop, form(id))));
