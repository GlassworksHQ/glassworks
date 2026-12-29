// The parity extension has HA's generated panel make its cards again when they are from an older config (engine-vitro's
// androidTest parity-extension/content.js, rebuildStalePanel; #5191), on a stub page, and what the run says of it
// (lib/panelrebuild.mjs). On HA's own page: panel-rebuild.e2e.test.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runInContext, createContext } from 'node:vm';
import { panelRebuildNote } from '../lib/panelrebuild.mjs';
import { textsMissing } from '../lib/confighold.mjs';
import { vitroStep } from '../lib/redraw.mjs';
import { pageScript } from './page-script.mjs';

const view = (heading, on = heading && 'On') => ({ sections: [{ cards: [{ type: 'heading', heading }, { type: 'heading', heading: 'Office', badges: [{ type: 'button', text: on }] }] }] });
const node = (children) => ({ querySelector: (name) => children[name] ?? null });

/**
 * HA's page at [pathname] with its panel's [config] and sections made from [drawn]. [mends]: `ll-rebuild` makes them again,
 * as HA's does. `tick(n)` runs the script's timer, `page` can be changed between ticks, `events` are the rebuilds sent.
 */
function open({ config, drawn, mends = true, pathname = '/light', code = true }) {
  const events = [];
  const made = (from) => from.sections.map((s) => ({ config: s }));
  const page = { config, sections: made(drawn), code };
  const lovelace = () => (page.lovelace?.config.views[0] === page.config ? page.lovelace : (page.lovelace = { config: { views: [page.config] } }));
  const layout = {
    get sections() { return page.sections; },
    get setConfig() { return page.code ? () => {} : undefined; },
    dispatchEvent(ev) { events.push(ev.type); if (mends) page.sections = made(page.config); },
  };
  const huiView = { index: 0, _layoutElement: layout, get lovelace() { return lovelace(); } };
  const tag = `ha-panel-${pathname.split('/')[1]}`;
  const el = { shadowRoot: node({ 'hui-view': huiView }), get _lovelace() { return lovelace(); } };
  const document = node({ 'home-assistant': { shadowRoot: node({ 'home-assistant-main': { shadowRoot: node({ 'partial-panel-resolver': node({ [tag]: el }) }) } }) } });
  const timers = [];
  const context = createContext({
    document, location: { pathname }, performance: { now: () => 1234.4 },
    CustomEvent: class { constructor(type) { this.type = type; } },
    setInterval: (fn) => timers.push(fn), clearInterval: (id) => { timers[id - 1] = null; },
  });
  context.window = context;
  runInContext(pageScript('rebuildStalePanel'), context);
  return { page, events, timers, tick(n = 4) { while (n--) timers.forEach((fn) => fn?.()); }, get rebuild() { return context.__gwPanelRebuild && { ...context.__gwPanelRebuild }; } };
}

test('the config has its texts and the cards are from an older one: rebuilt once', () => {
  const p = open({ config: view('Areas'), drawn: view('') });
  p.tick(1);
  assert.deepEqual(p.events, [], 'not on the first look');
  p.tick(5);
  assert.deepEqual(p.events, ['ll-rebuild']);
  assert.deepEqual(p.rebuild, { panel: 'light', ms: 1234, repaired: true });
  assert.deepEqual(p.timers, [null], 'done looking');
});

test('cards from the current config: no event, whatever they show', () => {
  const config = view('Areas');
  const p = open({ config, drawn: config });
  p.tick(10);
  assert.deepEqual(p.events, []);
  assert.equal(p.rebuild, undefined);
});

test('strings that never arrive: the config itself is blank, so nothing is sent and the case fails', async () => {
  // Also with cards from yet another config: a rebuild couldn't give them texts the config doesn't have.
  const blank = view('');
  const noButton = view('Areas', '');
  const sidebar = { ...view('Areas'), sidebar: { sections: [{ cards: [{ type: 'conditional', card: { type: 'heading', heading: '' } }] }] } };
  for (const [config, drawn] of [[blank, blank], [blank, view('')], [noButton, view('')], [sidebar, view('')]]) {
    const p = open({ config, drawn });
    p.tick(10);
    assert.deepEqual(p.events, []);
  }
});

test('still from the older config after its one rebuild: left alone, and the case fails as before', () => {
  const p = open({ config: view('Areas'), drawn: view(''), mends: false });
  p.tick(20);
  assert.deepEqual(p.events, ['ll-rebuild'], 'one at most');
  assert.equal(p.rebuild.repaired, false);
  const dump = { slots: [1], missingStrategyText: true, panelRebuild: p.rebuild };
  const step = (redrawn) => vitroStep({ cases: ['light-panel-areas'], webDraw: { slots: 1, missingStrategyText: true }, textsLate: textsMissing(dump), redrawn }, { ready: true, dump });
  assert.equal(step(), 'texts', 'drawn once more');
  assert.equal(step('texts'), 'missing-strategy-text', 'then the case fails');
});

test('waits for a config that stands and for the layout code, and only looks at the generated panels', () => {
  const p = open({ config: view('Areas'), drawn: view(''), code: false });
  p.tick(10);
  assert.deepEqual(p.events, [], "the layout's code isn't in");
  p.page.code = true;
  p.tick(1);
  p.page.config = view('Areas');
  p.tick(1);
  assert.deepEqual(p.events, [], 'a newer config starts the look again');
  p.tick(1);
  assert.deepEqual(p.events, ['ll-rebuild']);
  for (const name of ['climate', 'security', 'maintenance']) {
    const q = open({ config: view('Areas'), drawn: view(''), pathname: `/${name}` });
    q.tick();
    assert.deepEqual(q.events, ['ll-rebuild'], name);
  }
  assert.deepEqual(open({ config: view('Areas'), drawn: view(''), pathname: '/vitro-harness/b001' }).timers, [], 'a dashboard');
});

test('the note names the cases and how the rebuild ended', () => {
  assert.equal(panelRebuildNote('b079', ['light-panel-bare-narrow'], undefined), null);
  const at = { panel: 'light', ms: 1840, repaired: true };
  assert.equal(panelRebuildNote('b079', ['light-panel-bare-narrow'], at),
    "b079 (light-panel-bare-narrow): Home Assistant's /light panel kept the cards of an older config, rebuilt once after 1840 ms (#5191); they are from the current one now");
  assert.match(panelRebuildNote('b079', ['a', 'b'], { ...at, repaired: false }), /^b079 \(a, b\): .*; they are still from the older one$/);
});
