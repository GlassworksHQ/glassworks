// stack-in-card's style on an island's card (#1030): the island page's own functions (island/island-bridge.js, from
// `let vitroStackKeep` to the card-mod hook), run in Node against a fake card whose styles keep longhands as a
// browser does. The style goes on, comes off with the card's own inline values back (longhands and priorities
// included), and a walk that was waiting when the stack went styles nothing. Touches nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const PAGE = readFileSync(join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'), 'utf8');
const start = PAGE.indexOf('let vitroStackKeep = null;');
const end = PAGE.indexOf("// How card-mod styles the island's own card");
assert.ok(start > 0 && end > start, "the stack functions are where this test looks for them");
const SOURCE = PAGE.slice(start, end);

const SHORTHANDS = {
  margin: ['margin-top', 'margin-right', 'margin-bottom', 'margin-left'],
  'border-radius': ['border-top-left-radius', 'border-top-right-radius', 'border-bottom-right-radius', 'border-bottom-left-radius'],
  background: ['background-color', 'background-image', 'background-position-x', 'background-position-y', 'background-size',
    'background-repeat', 'background-attachment', 'background-origin', 'background-clip'],
};

// An inline style as CSSOM keeps it: longhands, with a shorthand that reads empty unless all its longhands agree.
class Style {
  constructor(init = {}) {
    this.map = new Map();
    for (const [k, v] of Object.entries(init)) this.setProperty(k, ...[].concat(v));
    for (const [prop, css] of [['boxShadow', 'box-shadow'], ['background', 'background'], ['borderRadius', 'border-radius'], ['margin', 'margin']]) {
      Object.defineProperty(this, prop, { set: (v) => this.setProperty(css, v), get: () => this.getPropertyValue(css) });
    }
  }
  setProperty(p, v, priority = '') {
    if (SHORTHANDS[p]) {
      SHORTHANDS[p].forEach((l, i) => this.map.set(l, [p === 'background' && i > 0 ? 'initial' : v, priority]));
      return;
    }
    if (v === '' || v == null) this.map.delete(p); else this.map.set(p, [v, priority]);
  }
  removeProperty(p) { (SHORTHANDS[p] || [p]).forEach((l) => this.map.delete(l)); }
  getPropertyValue(p) {
    if (SHORTHANDS[p]) {
      const vals = SHORTHANDS[p].map((l) => this.map.get(l)?.[0]);
      return vals.every((v) => v !== undefined) && new Set(vals).size === 1 ? vals[0] : '';
    }
    return this.map.get(p)?.[0] ?? '';
  }
  getPropertyPriority(p) { return this.map.get(p)?.[1] ?? ''; }
}

const el = (style, extra = {}) => ({ style: new Style(style), isConnected: true, childNodes: [], ...extra });

function page() {
  const timers = [];
  let afterUpdates = 0;
  const ctx = vm.createContext({
    Promise,
    setTimeout: (fn) => { timers.push(fn); return timers.length; },
    getComputedStyle: () => ({ getPropertyValue: () => '' }),
    // The page's own re-measure once the card has drawn (it reports the card's now transparent fill); not this test's.
    vitroAfterUpdate: () => { afterUpdates += 1; },
  });
  vm.runInContext(`var cardEl = null;\n${SOURCE}\nglobalThis.api = {
    style: (c) => vitroStackStyleCard(c),
    keep: (k) => { vitroStackKeep = k; },
    card: (c) => { cardEl = c; },
  };`, ctx);
  const settle = async () => { for (let i = 0; i < 10; i++) await Promise.resolve(); };
  const runTimers = async () => { while (timers.length) timers.shift()(); await settle(); };
  return { api: ctx.api, settle, runTimers, afterUpdates: () => afterUpdates };
}

// A card that holds a card of its own in #root (a stack inside the island), whose ha-card has inline styles.
function cards() {
  const haCard = el({ 'background-color': ['red', 'important'], 'border-top-left-radius': '4px' });
  const inner = el({ 'margin-top': '12px' }, { shadowRoot: { querySelector: () => haCard, getElementById: () => null } });
  const root = { childNodes: [inner] };
  const card = el({}, { shadowRoot: { querySelector: () => null, getElementById: (id) => (id === 'root' ? root : null) } });
  return { card, inner, haCard };
}

test("stack-in-card's style goes on, and comes off with the card's own inline values back", async () => {
  const { api, settle, runTimers, afterUpdates } = page();
  const { card, inner, haCard } = cards();
  api.card(card);
  api.keep({ background: false, border_radius: false, box_shadow: false, margin: false });
  api.style(card);
  await settle();
  await runTimers();
  assert.equal(afterUpdates(), 1, 'the page re-measures once the fill is off, so the panel hears the card is see-through');
  assert.equal(inner.style.getPropertyValue('margin-top'), '0px');
  assert.equal(inner.style.getPropertyValue('margin-left'), '0px');
  assert.equal(haCard.style.getPropertyValue('box-shadow'), 'none');
  assert.equal(haCard.style.getPropertyValue('background-color'), 'transparent');
  assert.equal(haCard.style.getPropertyValue('border-top-left-radius'), '0');

  api.keep(null);
  api.style(card);
  assert.equal(inner.style.getPropertyValue('margin-top'), '12px', 'its own margin-top, saved as a longhand');
  assert.equal(inner.style.getPropertyValue('margin-left'), '', 'and nothing it didn\'t have');
  assert.equal(haCard.style.getPropertyValue('background-color'), 'red');
  assert.equal(haCard.style.getPropertyPriority('background-color'), 'important', 'with its priority');
  assert.equal(haCard.style.getPropertyValue('background-image'), '');
  assert.equal(haCard.style.getPropertyValue('border-top-left-radius'), '4px');
  assert.equal(haCard.style.getPropertyValue('border-top-right-radius'), '');
  assert.equal(haCard.style.getPropertyValue('box-shadow'), '');
});

test('a walk waiting on an update when the stack goes styles nothing', async () => {
  const { api, settle, runTimers } = page();
  const { card, inner, haCard } = cards();
  api.card(card);
  api.keep({ background: false });
  api.style(card);
  // Before the card's update resolves: the stack goes.
  api.keep(null);
  api.style(card);
  await settle();
  await runTimers();
  assert.equal(inner.style.getPropertyValue('margin-top'), '12px');
  assert.equal(haCard.style.getPropertyValue('box-shadow'), '');
  assert.equal(haCard.style.getPropertyValue('background-color'), 'red');
});
