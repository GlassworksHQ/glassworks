/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// What button-card itself, in Chromium, makes of scripts: the answers ButtonCardAnswersTest holds Vitro's to.
//
//   node button-card-answers.mjs BUTTON_CARD_JS CASES OUT      with playwright-core to be found from here or NODE_PATH
//
// BUTTON_CARD_JS: button-card.js of release 7.1.1 (tools/vitro-parity downloads it by hash, cards.json). CASES: a list of
// { script, variables?, entity? }, or of scripts alone. OUT: the same with each one's answer for each of HOMES.
import { createRequire } from 'node:module';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const require = createRequire(join(process.env.NODE_PATH ?? import.meta.dirname, 'x.js'));
const { chromium } = require('playwright-core');
const [card, from, to] = process.argv.slice(2);

const STATES = ['on', 'off', '21.5', 'unavailable', '2026-12-24T18:30:00+00:00', 'heat'];
const ID = /\b(?:[a-z_]+)\.[a-z0-9_]+\b/g;
const cases = JSON.parse(readFileSync(from, 'utf8')).map((c) => (typeof c === 'string' ? { script: c } : c));
// Every id a script names exists but every third, as a home may lack one. What they say follows from their place alone.
const named = [...new Set(cases.flatMap((c) => [...c.script.matchAll(/['"`]([a-z_]+\.[a-z0-9_]+)['"`]/g)].map((m) => m[1])))].sort();
const homes = STATES.map((state, h) => {
  const states = {};
  ['light.sample', ...named.filter((id, i) => id !== 'light.sample' && i % 3 !== 2)].forEach((id, i) => {
    const on = i === 0 ? state : STATES[(h + i) % STATES.length];
    states[id] = {
      entity_id: id, state: on, last_changed: '2026-12-31T08:00:00.000000+00:00', last_updated: '2026-12-31T08:00:00.000000+00:00',
      attributes: { friendly_name: `Lämp ${i} 💡`, brightness: on === 'on' ? 40 + i * 30 : null, temperature: 20 + i / 2, current_temperature: 19.5, unit_of_measurement: '°C', entity_id: ['light.sample'], icon: 'mdi:lamp' },
    };
  });
  return states;
});

const browser = await chromium.launch();
const page = await browser.newPage();
await page.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: '<!doctype html><title>x</title>' }));
await page.goto('http://homeassistant.local/');
// What a browser has on each built-in object and its prototype, of the objects the engine has too.
const builtins = await page.evaluate((names) => Object.fromEntries(names.flatMap((n) => [[n, globalThis[n]], [`${n}.prototype`, globalThis[n].prototype]])
  .filter(([, o]) => o).map(([n, o]) => [n, Reflect.ownKeys(o).filter((k) => typeof k === 'string').sort()])),
['Object', 'Function', 'Array', 'String', 'Number', 'Boolean', 'Symbol', 'Error', 'Math', 'Date', 'RegExp', 'JSON', 'Map', 'Set', 'Promise', 'Reflect', 'Iterator', 'BigInt']);
await page.addScriptTag({ type: 'module', content: readFileSync(card, 'utf8') });
await page.waitForFunction(() => customElements.get('button-card'));
const answers = await page.evaluate(async ({ cases, homes }) => {
  // button-card's own Lit renders what its `_unsafeHTMLorNot` makes of a value, as in a name or a label.
  customElements.define('shown-value', class extends Object.getPrototypeOf(customElements.get('button-card')) {
    createRenderRoot() { return this; }
    render() { return this.shown; }
  });
  const shown = document.body.appendChild(document.createElement('shown-value'));
  const rendered = async (el, v) => {
    shown.shown = el._unsafeHTMLorNot(v);
    shown.requestUpdate();
    await shown.updateComplete;
    return shown.textContent;
  };
  const answer = async (c, states) => {
  const el = document.createElement('button-card');
  el._config = { entity: c.entity === undefined ? 'light.sample' : c.entity, variables: c.variables };
  el._hass = { states, user: { id: 'u1', name: 'Anna', is_admin: true, is_owner: false }, language: 'en' };
  el._pStates = el._createStateProxy();
  el._pHass = { ...el._hass, states: el._pStates };
  // As _finishSetup has it, with a copy of its own.
  el._pVariables = el._createVariablesProxy(c.variables && structuredClone(c.variables));
  el._stateObj = states[el._config.entity];
  el._evaluatedVariables = {};
  try {
    const v = el._getTemplateOrValue(el._stateObj, `[[[ ${c.script}\n]]]`);
    if (v === undefined) return null;
    if (v === null) return { f: 1 };
    return { v: await rendered(el, v), ...(v ? {} : { f: 1 }) };
  } catch (e) {
    return { e: 1 };
  }
  };
  const out = [];
  for (const c of cases) {
    const its = [];
    for (const states of homes) its.push(await answer(c, states));
    out.push(its);
  }
  return out;
}, { cases, homes });
await browser.close();
writeFileSync(to, JSON.stringify({ builtins, homes, cases: cases.map((c, i) => ({ ...c, answers: answers[i] })) }, null, 1) + '\n');
console.log(`${cases.length} scripts, ${homes.length} homes; threw: ${answers.flat().filter((a) => a?.e).length}, undefined: ${answers.flat().filter((a) => a === null).length}`);
