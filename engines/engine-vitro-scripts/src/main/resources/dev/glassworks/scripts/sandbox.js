/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Runs first in every engine, before a space or a script. This engine is not a browser: where it would answer
// differently, or has nothing, the script leaves (host.leave) and a browser runs it instead.
(function (host) {
  'use strict';
  const { leave, guard } = host;
  const all = globalThis;

  // Every name the engine doesn't have: `document`, `fetch`, `setTimeout`, `Intl`, `window`, and a page's own. Under
  // `typeof` and in a `try` too, where a ReferenceError would pass for an answer.
  Object.setPrototypeOf(all, guard('page'));
  // The one object a script can reach that lists them all.
  Object.defineProperty(all, 'globalThis', { get: () => leave('page') });

  // Without Intl, QuickJS writes these the same in every language.
  const local = (object, names) => {
    for (const name of names) Object.defineProperty(object, name, { value: () => leave('locale'), writable: true, configurable: true });
  };
  local(Number.prototype, ['toLocaleString']);
  local(Array.prototype, ['toLocaleString']);
  local(Date.prototype, ['toLocaleString', 'toLocaleDateString', 'toLocaleTimeString']);
  local(String.prototype, ['localeCompare', 'toLocaleLowerCase', 'toLocaleUpperCase']);

  // RegExp.$1 and its like, what the last match found. Everything else a browser has on the built-in objects is here,
  // which a test holds to a browser's own list.
  for (const name of ['$1', '$2', '$3', '$4', '$5', '$6', '$7', '$8', '$9', '$_', '$&', '$+', '$`', "$'", 'input', 'lastMatch', 'lastParen', 'leftContext', 'rightContext']) {
    Object.defineProperty(RegExp, name, { get: () => leave('regexp'), configurable: true });
  }

  // Nothing of a script's goes into a log.
  const console = {};
  for (const name of ['log', 'info', 'warn', 'error', 'debug', 'trace', 'table', 'group', 'groupEnd', 'time', 'timeEnd', 'assert']) console[name] = () => {};
  Object.defineProperty(all, 'console', { value: console, writable: true, configurable: true });
})
