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

  // A name `eval` declares would stand in front of everyone's built-in one.
  all.eval = () => leave('eval');

  // How an error's stack is made: no script of a card's needs it, and it hands out the engine's own functions.
  for (const name of ['captureStackTrace', 'prepareStackTrace', 'stackTraceLimit']) {
    Object.defineProperty(Error, name, { get: () => leave('stack'), set: () => { leave('stack'); }, configurable: true });
  }

  // Every script shares these objects, and the spaces' own code uses them. So nothing that can be reached from here changes
  // any more: a script that tries gets a TypeError, which its space turns into leaving (host.shared).
  //
  // A frozen property would also refuse `own.toString = …` on a script's own object, which a browser allows. These, which
  // scripts do give their objects, are therefore a getter and a setter that puts it on the object itself.
  const settable = (object, names) => {
    for (const name of names) {
      const { value } = Object.getOwnPropertyDescriptor(object, name);
      Object.defineProperty(object, name, {
        get: () => value,
        set(own) {
          if (this === object) leave('shared');
          Object.defineProperty(this, name, { value: own, writable: true, enumerable: true, configurable: true });
        },
      });
    }
  };
  settable(Object.prototype, ['constructor', 'toString', 'valueOf', 'toLocaleString', 'hasOwnProperty', 'isPrototypeOf', 'propertyIsEnumerable']);
  settable(Function.prototype, ['constructor', 'toString', 'call', 'apply', 'bind']);
  settable(Array.prototype, ['constructor', 'toString']);
  for (const error of [Error, EvalError, RangeError, ReferenceError, SyntaxError, TypeError, URIError, AggregateError]) {
    settable(error.prototype, ['constructor', 'name', 'message', ...(error === Error ? ['toString'] : [])]);
  }

  // What only syntax reaches, and then everything else, from the global object on.
  const queue = [
    all, function* () {}, async function () {}, async function* () {}, (function* () {})(), (async function* () {})(), [].values(),
    new Map().entries(), new Set().values(), Reflect.apply(String.prototype[Symbol.iterator], '', []), ''.matchAll(/a/g), Iterator.from({ next() {} }), [].values().map((x) => x),
  ];
  const seen = new Set([Object.getPrototypeOf(all)]);
  Object.preventExtensions(Object.getPrototypeOf(all));
  for (let at = 0; at < queue.length; at++) {
    const object = queue[at];
    if (object === null || (typeof object !== 'object' && typeof object !== 'function') || seen.has(object)) continue;
    seen.add(object);
    queue.push(Object.getPrototypeOf(object));
    for (const key of Reflect.ownKeys(object)) {
      const d = Object.getOwnPropertyDescriptor(object, key);
      queue.push(d.value, d.get, d.set);
    }
    Object.freeze(object);
  }
  // For a space: whether an error says that a script tried to change something it shares.
  host.shared = (error) => error instanceof TypeError && /read-only|not extensible|not configurable|could not delete/.test(error.message);
  // For a space: a script as a function, `args` as `Function` takes them. It can name itself (`anonymous`) and outlives its run, so it's
  // frozen with its `prototype`.
  host.script = (...args) => {
    const made = new Function(...args);
    Object.freeze(made.prototype);
    return Object.freeze(made);
  };
  Object.preventExtensions(host.states);
  Object.freeze(host);
})
