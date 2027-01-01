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
  const { states, entity, guard, leave } = host;
  const TEMPLATE = /^(\[{3,})([\s\S]*?)(\]{3,})$/;
  const compiled = new Map();
  const cards = new Map();

  const page = guard('this');
  const hass = guard('hass');
  hass.states = states;
  hass.user = undefined;

  const compile = (func) => {
    let made = compiled.get(func);
    if (!made) {
      try {
        made = new Function('states', 'entity', 'user', 'hass', 'variables', 'html', 'helpers', `'use strict'; ${func}`);
      } catch (e) {
        // A browser may know syntax this engine doesn't, and shows the error if it doesn't either.
        leave('syntax');
      }
      compiled.set(func, made);
    }
    return made;
  };

  const html = () => leave('html');
  const helpers = guard('helpers');

  const evaluate = (card, state, func) => compile(func).call(page, states, state, hass.user, hass, card.variables, html, helpers);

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

  // _createVariablesProxy: a variable is worked out when a script first reads it, once per render.
  const variablesOf = (card, config) => {
    const shown = {};
    Object.keys(config).forEach((name) => {
      Object.defineProperty(shown, name, {
        enumerable: true,
        configurable: true,
        get() {
          const known = card.evaluated;
          if (name in known && 'value' in known[name]) return known[name].value;
          if (known[name] && known[name].loop) throw new Error('button-card: Detected a loop while evaluating a variable');
          known[name] = { loop: true };
          const origin = config[name];
          const from = typeof origin === 'object' && origin !== null && 'value' in origin ? origin.value : origin;
          known[name].value = templateOrValue(card, card.state, copy(from));
          delete known[name].loop;
          return known[name].value;
        },
        set(value) {
          config[name] = value;
        },
      });
    });
    return shown;
  };

  // A name may be the name picker's object; anything else is shown as its text. "f": button-card's own tests take it for nothing.
  const said = (kind, value) => {
    if (value === undefined) return null;
    if (value === null) return { f: 1 };
    if (kind === 'name' && typeof value === 'object') return { o: 1 };
    const text = { v: `${value}` };
    if (!value) text.f = 1;
    return text;
  };

  let user = '';
  return {
    run(reader, args) {
      if (args.user !== user) {
        user = args.user;
        hass.user = user ? Object.assign(guard('user'), JSON.parse(user)) : undefined;
      }
      hass.language = args.language;
      let card = cards.get(reader);
      if (!card || card.config !== args.variables) {
        card = { config: args.variables, evaluated: {} };
        card.variables = args.variables ? variablesOf(card, JSON.parse(args.variables)) : {};
        cards.set(reader, card);
      }
      card.evaluated = {};
      // The card's own entity always draws it again, whether a script reads it or not.
      if (args.entity) void states[args.entity];
      card.state = args.entity ? entity(args.entity) : undefined;
      try {
        return JSON.stringify(args.scripts.map(([kind, func]) => said(kind, evaluate(card, card.state, func))));
      } catch (e) {
        // A browser's stack is deeper than this one's.
        if (e instanceof RangeError && /call stack/.test(e.message)) leave('depth');
        return '{"e":1}';
      }
    },
    forget(reader) {
      cards.delete(reader);
      return '';
    },
  };
})
