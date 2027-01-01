/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: only how it runs JavaScript (`compileTemplate`, `_getTemplateOrValue`, `_evalTemplate`, `_createVariablesProxy`), without
 * `helpers`, `html` and the page. The card's options are read in ButtonCardPlaces.kt. */

// button-card's space in the script engine (engines/engine-vitro-scripts/README.md): run(card, { entity, user, language, variables, scripts })
// gives each script's value as Vitro needs it, or {"e":1} when one threw, which button-card shows as an error card.
(function (host) {
  'use strict';
  const { states, entity, guard, leave, shared, script } = host;
  const TEMPLATE = /^(\[{3,})([\s\S]*?)(\]{3,})$/;
  const compiled = new Map();
  const cards = new Map();

  // A guard with `values` on it, for good. Not Object.freeze, which asks for every name there is.
  const fixed = (what, values) => {
    const object = guard(what);
    for (const [name, value] of Object.entries(values)) Object.defineProperty(object, name, { value, enumerable: true });
    return Object.preventExtensions(object);
  };
  const page = fixed('this', {});

  // `hass` is every card's, so no script may change it: a new one for another user or language.
  const hassOf = (user, language) => fixed('hass', { states, user, language });
  let hass = hassOf(undefined, undefined);

  const compile = (func) => {
    let made = compiled.get(func);
    if (!made) {
      try {
        made = script('states', 'entity', 'user', 'hass', 'variables', 'html', 'helpers', `'use strict'; ${func}`);
      } catch (e) {
        // A browser may know syntax this engine doesn't, and shows the error if it doesn't either.
        leave('syntax');
      }
      compiled.set(func, made);
    }
    return made;
  };

  // `html`, which makes a page's elements: a script that uses it needs a browser.
  const litTag = Object.freeze(() => leave('html'));
  const helpers = fixed('helpers', {});

  const evaluate = (card, state, func) => compile(func).call(page, states, state, hass.user, hass, card.variables, litTag, helpers);

  // _getTemplateOrValue: an object's values in place.
  const templateOrValue = (card, state, value) => {
    if (['number', 'boolean', 'function'].includes(typeof value)) return value;
    if (!value) return value;
    if (typeof value === 'object') {
      Object.keys(value).forEach((key) => {
        value[key] = templateOrValue(card, state, value[key]);
      });
      return value;
    }
    const trimmed = value.trim();
    const match = trimmed.match(TEMPLATE);
    if (!match) return value;
    if (match[1].length === 3 && match[3].length === 3) return evaluate(card, state, match[2]);
    return match[1].length === match[3].length ? trimmed.slice(1, -1) : value;
  };

  const copy = (value) => (value && typeof value === 'object' ? JSON.parse(JSON.stringify(value)) : value);

  const written = Object.freeze(() => leave('variables'));

  // _createVariablesProxy: a variable is worked out when a script first reads it, once per render.
  const variablesOf = (card, config) => {
    const shown = {};
    Object.keys(config).forEach((name) => {
      // Both stay for the card's next run, so a script may leave nothing on them either.
      const get = Object.freeze(() => {
        const known = card.evaluated;
        if (name in known && 'value' in known[name]) return known[name].value;
        if (known[name] && known[name].loop) throw new Error('button-card: Detected a loop while evaluating a variable');
        known[name] = { loop: true };
        const origin = config[name];
        const from = typeof origin === 'object' && origin !== null && 'value' in origin ? origin.value : origin;
        known[name].value = templateOrValue(card, card.state, copy(from));
        delete known[name].loop;
        return known[name].value;
      });
      // button-card works its options out in an order of its own, and a later one reads what an earlier one wrote or deleted.
      Object.defineProperty(shown, name, { get, set: written, enumerable: true });
    });
    return Object.preventExtensions(shown);
  };

  // A list as Lit renders it: each thing in it on its own, a text as it stands (so nothing of it is HTML).
  const rendered = (value) => {
    if (value === undefined || value === null) return '';
    if (typeof value === 'object' && typeof value[Symbol.iterator] === 'function') return [...value].map(rendered).join('');
    return String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;');
  };

  // A name may be the name picker's object, and a state beside a name becomes one text with it ("name", "joined"). In a "text",
  // button-card gives Lit whatever has `values`, as a list has; anything else is shown as its text. "f": button-card's own tests
  // take it for nothing.
  const said = (kind, value) => {
    if (value === undefined) return null;
    if (value === null) return { f: 1 };
    if ((kind === 'name' || kind === 'joined') && typeof value === 'object') return { o: 1 };
    const list = kind === 'text' && typeof value === 'object' && (value.strings || value.values) && typeof value[Symbol.iterator] === 'function';
    const text = { v: list ? rendered(value) : `${value}` };
    if (!value) text.f = 1;
    return text;
  };

  let user = '';
  return {
    run(reader, args) {
      if (args.user !== user) {
        user = args.user;
        hass = hassOf(user ? fixed('user', JSON.parse(user)) : undefined, args.language);
      } else if (args.language !== hass.language) hass = hassOf(hass.user, args.language);
      let card = cards.get(reader);
      if (!card || card.config !== args.variables) {
        card = { config: args.variables, evaluated: {} };
        card.variables = variablesOf(card, args.variables ? JSON.parse(args.variables) : {});
        cards.set(reader, card);
      }
      card.evaluated = {};
      // The card's own entity always draws it again, whether a script reads it or not.
      if (args.entity) void states[args.entity];
      card.state = args.entity ? entity(args.entity) : undefined;
      try {
        return JSON.stringify(args.scripts.map(([kind, func]) => said(kind, evaluate(card, card.state, func))));
      } catch (e) {
        // It wrote to what every card shares, which a browser's page would let it.
        if (shared(e)) leave('shared');
        // A browser's stack is deeper than this one's, and its numbers longer.
        if (e instanceof RangeError && /call stack|BigInt/.test(e.message)) leave('depth');
        return '{"e":1}';
      } finally {
        card.evaluated = {}; // nothing a script made stays
      }
    },
    forget(reader) {
      cards.delete(reader);
      return '';
    },
  };
})
