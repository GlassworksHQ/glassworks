/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// The Overview's live screen, without the page: when it asks for a picture, and every way it stops. The panel decides who may
// watch and for how long (ManageRemote); this only makes sure that a page nobody looks at asks for nothing.

/** Between two pictures; and after an answer without one (a dark screen, its settings open), when there's less to miss. */
export const NEXT_MS = 2_000;
export const SLOW_MS = 5_000;
/** This many answers in a row that didn't come, and the panel can't be reached. */
export const MISSES = 4;

/**
 * [post] asks the panel (`post('start')`, `post('picture', id)`, `post('stop', id)`): `{ status, blob, problem, watch }`, status 0
 * when nothing came. A start's `watch` is its [id]: what comes late for one view does nothing to the next. [show]
 * puts a picture over the drawing, null takes it away. [say] is told the state (`off`, `starting`, `on`), the words for it, and
 * whether it's off because Home Assistant has to say who this is first (`signIn`).
 * [later] and [cancel] are setTimeout and clearTimeout.
 */
export function watch({ post, show, say, words, later = setTimeout, cancel = clearTimeout }) {
  let state = 'off';
  /** Each start is a new one: an answer to one that has ended since changes nothing. */
  let run = 0;
  let timer = 0;
  let missed = 0;
  /** The view that is on, once the panel said so. */
  let id = null;
  /** The last start sent, until it is answered: the next one waits, so the panel hears them in order. */
  let begun = Promise.resolve();

  function end(text, signIn = false) {
    run++;
    cancel(timer);
    state = 'off';
    id = null;
    show(null);
    say(state, text, signIn);
  }

  /** What an answer without a picture means: [stop] when it's over, and the words either way. */
  function without(r) {
    if (r.status === 410) return { stop: true, text: words.ended };
    if (r.status === 401) return { stop: true, text: r.problem || words.signedOut };
    if (r.status === 403) return { stop: true, text: r.problem || words.ended, signIn: r.signIn };
    if (r.status === 0 || r.status === 503) return ++missed >= MISSES ? { stop: true, tell: true, text: words.lost } : { text: r.problem || words.gone };
    missed = 0;
    return { text: r.problem || words.gone };
  }

  async function next(mine) {
    const r = await post('picture', id);
    if (mine !== run) return;
    if (r.blob) {
      missed = 0;
      show(r.blob);
      say(state, words.live);
    } else {
      const w = without(r);
      if (w.stop) {
        // Lost, not refused: if the panel can still hear it, its banner goes at once.
        if (w.tell) post('stop', id);
        return end(w.text, w.signIn);
      }
      // The drawing stands in: an old picture would look like the screen as it is now.
      show(null);
      say(state, w.text);
    }
    timer = later(() => next(mine), r.blob ? NEXT_MS : SLOW_MS);
  }

  return {
    get state() { return state; },

    /** Only from a tap. */
    async start() {
      if (state !== 'off') return;
      const mine = ++run;
      missed = 0;
      state = 'starting';
      say(state, words.looking);
      begun = begun.then(() => (mine === run ? post('start') : null));
      const r = await begun;
      if (!r) return;
      if (mine !== run) {
        // Stopped before the panel answered: it began there all the same.
        if (r.status === 200) post('stop', r.watch);
        return;
      }
      if (r.status !== 200) return end(r.problem || (r.status === 401 ? words.signedOut : words.gone), r.signIn);
      state = 'on';
      id = r.watch;
      await next(mine);
    },

    /**
     * The button, a hidden tab, a page left: nothing is asked for after this. [bye] tells the panel which view; one it hasn't
     * answered for yet is told when it does. False when it was off.
     */
    stop(bye = (which) => post('stop', which)) {
      if (state === 'off') return false;
      const which = id;
      end(words.ended);
      if (which) bye(which);
      return true;
    },
  };
}
