// The device run's web probe on a native History/Activity panel (#2122, lib/devicepage.mjs `panelState`):
// verifies that it waits for HA's async panel translations (config fragment, backend title and entity_component
// states) and ha-target-picker's config entries + brands token before clicking Add target, so ha-generic-picker
// does not open with stale untranslated or unbranded rows.
import test from 'node:test';
import assert from 'node:assert/strict';
import { panelState, probeMatchesBatch } from '../lib/devicepage.mjs';

class Node {
  constructor(children = []) { this.children = children; }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.matches(sel)); }
  querySelector(sel) { return this.all().find((e) => e.matches(sel)) || null; }
}

class El extends Node {
  constructor(localName, { shadow = null, children = [], props = {}, classes = [] } = {}) {
    super(children);
    this.localName = localName;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    this.clicks = 0;
    this.classes = classes;
    Object.assign(this, props);
  }
  click() { this.clicks++; }
  dispatchEvent() {}
  getBoundingClientRect() { return { x: 0, y: 0, width: 100, height: 40 }; }
  matches(sel) {
    return sel.split(',').map((s) => s.trim()).some((s) => (s.startsWith('.') ? this.classes.includes(s.slice(1)) : s === this.localName));
  }
}

const FULL_RESOURCES = {
  'ui.panel.config.devices.unnamed_device': 'Unnamed {type}',
  'component.light.title': 'Light',
  'component.light.entity_component._.state.on': 'On',
};

function setupPanel({
  tag = 'ha-panel-history',
  resources = FULL_RESOURCES,
  inflight = 0,
  devices = {},
  states = {},
  formatEntityState = null,
  configEntryLookup = {},
  brandsAccessToken = undefined,
  rows = 0,
} = {}) {
  const btn = new El('ha-button');
  const rowEls = Array.from({ length: rows }, () => new El('ha-combo-box-item'));
  const combo = new El('ha-picker-combo-box', { shadow: rowEls });
  const gp = new El('ha-generic-picker', { shadow: [btn, ...(rows ? [combo] : [])] });
  const tp = new El('ha-target-picker', {
    shadow: [gp],
    props: { _configEntryLookup: configEntryLookup, _brandsAccessToken: brandsAccessToken },
  });
  const filterInt = new El('ha-filter-integrations');
  const panel = new El(tag, { shadow: [tp, filterInt], props: { hasUpdated: true } });
  const ha = new El('home-assistant', {
    props: {
      __resources: resources ? { en: resources } : {},
      __inflightFragmentTranslations: new Map(Array.from({ length: inflight }, (_, i) => [`f${i}`, Promise.resolve()])),
      hass: {
        language: 'en',
        devices,
        states,
        ...(formatEntityState ? { formatEntityState } : {}),
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = { innerWidth: 800, innerHeight: 600 };
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
  return { btn, tp, ha, filterInt, panel, combo };
}

test('Activity opens Causes once, waits for its list and never requires a search field', () => {
  const { panel } = setupPanel({ tag: 'ha-panel-logbook' });
  const summary = new El('#summary');
  const causes = new El('ha-filter-logbook-causes', { shadow: [new El('ha-expansion-panel', { shadow: [summary] })] });
  panel.shadowRoot.children.push(causes);
  const poll = () => panelState({ panel: '/logbook', panelAction: 'filter_causes' });
  assert.ok(poll().pending > 0);
  assert.ok(poll().pending > 0);
  causes.expanded = true;
  assert.ok(poll().pending > 0);
  causes.shadowRoot.children.push(new El('ha-list-selectable', { children: [new El('ha-list-item-option')] }));
  assert.equal(poll().pending, 0);
  assert.equal(poll().pending, 0);
  assert.equal(summary.clicks, 1);
});

for (const action of ['filter_types', 'filter_integrations']) {
  function setupFilter(expanded = false) {
    const { filterInt, panel } = setupPanel();
    const filter = action === 'filter_integrations' ? filterInt : new El('ha-filter-entity-types');
    if (filter !== filterInt) panel.shadowRoot.children.push(filter);
    const summary = new El('#summary');
    filter.expanded = expanded;
    filter.shadowRoot = new Node([new El('ha-expansion-panel', { shadow: [summary] })]);
    const poll = (panelSearch) => panelState({ panel: '/history', panelAction: action, panelSearch });
    return { filter, summary, poll };
  }

  test(action + ' opens once and waits for the list across polls', () => {
    const { filter, summary, poll } = setupFilter();
    assert.ok(poll().pending > 0);
    assert.ok(poll().pending > 0);
    assert.equal(summary.clicks, 1);
    filter.expanded = true;
    assert.ok(poll().pending > 0);
    filter.shadowRoot.children.push(new El('ha-list-selectable', { children: [new El('ha-list-item-option')] }));
    assert.equal(poll().pending, 0);
    assert.equal(poll().pending, 0);
    assert.equal(summary.clicks, 1);
  });

  test(action + ' keeps an already open empty list open and searches only once', () => {
    const { filter, summary, poll } = setupFilter(true);
    const input = new El('input');
    input.focus = () => { input.focused = true; };
    input.blur = () => { input.focused = false; };
    let edits = 0;
    input.dispatchEvent = () => { edits++; filter._filter = input.value; };
    filter.shadowRoot.children.push(new El('ha-input-search', { shadow: [input] }), new El('ha-list-selectable'));
    assert.equal(poll().pending, 0);
    assert.ok(poll('absent').pending > 0);
    assert.equal(poll('absent').pending, 0);
    assert.equal(input.value, 'absent');
    assert.equal(input.focused, false);
    assert.equal(edits, 1);
    assert.equal(summary.clicks, 0);
  });
}

test('waits for config fragment and backend title translations before clicking Add target', () => {
  const { btn, ha } = setupPanel({ resources: { 'component.light.entity_component._.state.on': 'On' } });
  const r1 = panelState({ panel: '/history', panelAction: 'add_target' });
  assert.ok(r1.pending > 0);
  assert.equal(btn.clicks, 0, 'must not open picker before config/title translations load');

  ha.__resources.en = FULL_RESOURCES;
  const r2 = panelState({ panel: '/history', panelAction: 'add_target' });
  assert.equal(btn.clicks, 1, 'opens picker once translations are present');
  assert.equal(r2.pickerOpen, false);
});

test('waits for ha-target-picker configEntryLookup and brands token when a device has primary_config_entry', () => {
  const devices = { porch: { id: 'porch', primary_config_entry: 'entry-daylight' } };
  const { btn, tp } = setupPanel({ devices, configEntryLookup: {}, brandsAccessToken: undefined });
  const r1 = panelState({ panel: '/history', panelAction: 'add_target' });
  assert.ok(r1.pending > 0);
  assert.equal(btn.clicks, 0, 'must not open picker before config entries and brands token arrive');

  tp._configEntryLookup = { 'entry-daylight': { entry_id: 'entry-daylight', domain: 'daylight' } };
  panelState({ panel: '/history', panelAction: 'add_target' });
  assert.equal(btn.clicks, 0, 'still waits for brands access token');

  tp._brandsAccessToken = 'fixture';
  panelState({ panel: '/history', panelAction: 'add_target' });
  assert.equal(btn.clicks, 1, 'opens picker once config entries and brands token are ready');
});

test('logbook panel stays pending while entity_component or title translations are missing', () => {
  const { ha } = setupPanel({
    tag: 'ha-panel-logbook',
    resources: { 'ui.panel.config.devices.unnamed_device': 'Unnamed {type}' },
  });
  const r1 = panelState({ panel: '/logbook' });
  assert.ok(r1.pending > 0, 'missing backend title/entity_component keeps logbook pending');

  ha.__resources.en = FULL_RESOURCES;
  const r2 = panelState({ panel: '/logbook' });
  assert.equal(r2.pending, 0);
});

test('stays pending while fragment translations are still in flight', () => {
  const { ha } = setupPanel({ inflight: 1 });
  assert.ok(panelState({ panel: '/history' }).pending > 0);
  ha.__inflightFragmentTranslations.clear();
  assert.equal(panelState({ panel: '/history' }).pending, 0);
});

test('history panel with a door binary_sensor waits until formatEntityState translates off to Closed', () => {
  const states = { 'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } } };
  let formatted = 'off';
  setupPanel({ tag: 'ha-panel-history', states, formatEntityState: () => formatted });
  assert.ok(panelState({ panel: '/history' }).pending > 0, 'raw off keeps history panel pending');
  formatted = 'Closed';
  assert.equal(panelState({ panel: '/history' }).pending, 0);
});

test('history panel refreshes stale unlocalized timeline data once formatEntityState is ready', () => {
  const states = { 'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } } };
  let formatted = 'off';
  let fetches = 0;
  const { ha } = setupPanel({ tag: 'ha-panel-history', states, formatEntityState: () => formatted });
  const panel = globalThis.document.querySelector('ha-panel-history');
  panel._stateHistory = {
    line: [],
    timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off', last_changed: 1000 }] }],
  };
  panel._getHistory = () => {
    fetches++;
    panel._stateHistory = {
      line: [],
      timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: ha.hass.formatEntityState({ ...states['binary_sensor.front_door'], state: 'off' }), last_changed: 1000 }] }],
    };
  };

  assert.ok(panelState({ panel: '/history' }).pending > 0, 'stays pending while door state is still unlocalized');
  assert.equal(fetches, 0, 'must not refresh history before formatEntityState is ready');

  formatted = 'Closed';
  const r2 = panelState({ panel: '/history' });
  assert.ok(r2.pending > 0, 'triggers one history refresh and stays pending for redraw');
  assert.equal(fetches, 1, 'calls _getHistory once when timeline has stale unlocalized labels');
  assert.equal(panel._stateHistory.timeline[0].data[0].state_localize, 'Closed');

  const r3 = panelState({ panel: '/history' });
  assert.equal(r3.pending, 0, 'settles on the next probe once timeline is localized');
  assert.equal(fetches, 1, 'must not call _getHistory a second time');
});

test('history panel does not re-fetch timeline when state_localize is already translated', () => {
  const states = { 'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } } };
  let fetches = 0;
  setupPanel({ tag: 'ha-panel-history', states, formatEntityState: () => 'Closed' });
  const panel = globalThis.document.querySelector('ha-panel-history');
  panel._stateHistory = {
    line: [],
    timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'Closed', last_changed: 1000 }] }],
  };
  panel._getHistory = () => { fetches++; };

  assert.equal(panelState({ panel: '/history' }).pending, 0);
  assert.equal(fetches, 0);
});

test('logbook panel waits for entity_component translations and refreshes lit-virtualizer once formatted', () => {
  const initialItems = [{ entity_id: 'light.kitchen', state: 'on' }];
  const virt = new El('lit-virtualizer', { props: { items: initialItems } });
  const renderer = new El('ha-logbook-renderer', { shadow: [virt] });
  const panel = new El('ha-panel-logbook', { shadow: [renderer], props: { hasUpdated: true } });
  const ha = new El('home-assistant', {
    props: {
      __resources: {
        en: {
          'ui.panel.config.devices.unnamed_device': 'Unnamed {type}',
          'component.light.title': 'Light',
          'state.default.on': 'On',
        },
      },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        devices: {},
        states: { 'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } } },
        formatEntityState: (s) => (s.entity_id.startsWith('binary_sensor.') ? 'off' : 'On'),
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = { innerWidth: 800, innerHeight: 600 };
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // state.default.on alone is not enough while entity_component door/light translations are still loading.
  const r1 = panelState({ panel: '/logbook' });
  assert.ok(r1.pending > 0, 'must wait for entity_component state translations, not just state.default.on');
  assert.strictEqual(virt.items, initialItems, 'must not refresh virtualizer before formatEntityState is ready');

  ha.__resources.en['component.light.entity_component._.state.on'] = 'On';
  ha.hass.formatEntityState = (s) => (s.entity_id.startsWith('binary_sensor.') ? 'Closed' : 'On');
  const r2 = panelState({ panel: '/logbook' });
  assert.ok(r2.pending > 0, 'refreshes lit-virtualizer once and waits a frame for re-render');
  assert.notStrictEqual(virt.items, initialItems, 'replaces lit-virtualizer.items reference so rows re-format');
  assert.deepEqual(virt.items, initialItems);

  assert.ok(panelState({ panel: '/logbook' }).pending > 0, 'a populated virtualizer must mount its rows');
  const raw = new El('span', { classes: ['value'], props: { textContent: 'on' } });
  virt.children.push(new El('ha-logbook-entry', { shadow: [raw], props: { item: initialItems[0], hass: ha.hass } }));
  assert.equal(panelState({ panel: '/logbook' }).pending, 0, 'the row has no state object to translate');
});

test('an off-screen Activity list needs no mounted rows until it enters the viewport', () => {
  const { panel } = setupPanel({ tag: 'ha-panel-logbook', formatEntityState: () => 'On' });
  const virt = new El('lit-virtualizer', { props: { items: [{ entity_id: 'light.kitchen', state: 'on' }] } });
  panel.shadowRoot.children.push(new El('ha-logbook-renderer', { shadow: [virt] }));
  const probe = () => panelState({ panel: '/logbook' }).pending;
  const bounds = { x: 0, y: window.innerHeight, width: 200, height: 40 };
  virt.getBoundingClientRect = () => bounds;
  assert.equal(probe(), 0);
  bounds.y = 0;
  assert.ok(probe() > 0);
  assert.ok(probe() > 0);
  bounds.x = -bounds.width;
  assert.equal(probe(), 0);
});

function activityEntry(item, text) {
  const value = new El('span', { classes: ['value'], props: { textContent: text } });
  const renders = [];
  const row = new El('ha-logbook-entry', { shadow: [value], props: {
    item, hass: {}, updateComplete: Promise.resolve(true),
    requestUpdate() {
      this.updateComplete = new Promise((resolve) => renders.push({ hass: this.hass, resolve }));
    },
  } });
  return { row, renders, value };
}

const timestamp = '2026-01-01T00:00:00Z';
for (const [item, label] of [
  [{ entity_id: 'button.bell', state: timestamp }, 'Pressed'],
  [{ entity_id: 'event.remote', state: timestamp, attributes: { event_type: 'double_press' } }, 'Double press'],
  [{ entity_id: 'input_number.temperature', state: '21.0' }, '21.0'],
  [{ entity_id: 'automation.morning', message: 'triggered' }, 'Triggered'],
  [{ entity_id: 'light.kitchen', state: 'on' }, 'On'],
  [{ entity_id: 'light.kitchen', state: 'off' }, 'Off'],
]) {
  test(`Activity waits for HA to render ${label} on the second mounted row (#2381)`, async () => {
    const current = { ...item, attributes: item.entity_id.startsWith('input_number.') ? { step: 1 } : {} };
    const formatted = [];
    const { panel, ha } = setupPanel({
      tag: 'ha-panel-logbook', states: { [item.entity_id]: current },
      formatEntityState: (s) => {
        formatted.push(s.entity_id);
        return s.entity_id === 'light.gw_state_probe' ? 'On' : s.state;
      },
    });
    const first = activityEntry({ entity_id: 'light.removed', state: 'on' }, 'on');
    first.row.hass = ha.hass;
    const { row, renders, value } = activityEntry(item, item.state ?? '');
    panel.shadowRoot.children.push(first.row, row);
    const probe = () => panelState({ panel: '/logbook' }).pending;
    assert.ok(probe() > 0);
    assert.equal(row.hass, ha.hass);
    assert.equal(renders[0].hass, ha.hass, 'request the render after assigning the localized snapshot');
    await Promise.resolve();
    assert.ok(probe() > 0, 'the new updateComplete is still outstanding');
    assert.equal(value.textContent, item.state ?? '', 'only HA writes the row');
    value.textContent = label;
    renders[0].resolve(true);
    await row.updateComplete;
    assert.equal(probe(), 0);
    assert.equal(probe(), 0);
    assert.equal(value.textContent, label);
    assert.ok(!formatted.includes(item.entity_id), 'the probe never predicts the event label');
    assert.equal(first.renders.length, 0);
    assert.equal(renders.length, 1);
  });
}

test('a recycled Activity row that keeps the old hass remains pending even with the right text', async () => {
  const item = { entity_id: 'light.kitchen', state: 'on' };
  const { panel } = setupPanel({
    tag: 'ha-panel-logbook', states: { [item.entity_id]: item }, formatEntityState: () => 'On',
  });
  const { row } = activityEntry(item, 'On');
  const stale = row.hass;
  Object.defineProperty(row, 'hass', { get: () => stale, set() {} });
  row.requestUpdate = () => { row.updateComplete = Promise.resolve(true); };
  panel.shadowRoot.children.push(row);
  const probe = () => panelState({ panel: '/logbook' }).pending;
  assert.ok(probe() > 0);
  await row.updateComplete;
  assert.ok(probe() > 0);
});

test('an older Activity render cannot settle a newer hass assignment', async () => {
  const { panel, ha } = setupPanel({ tag: 'ha-panel-logbook', formatEntityState: () => 'On' });
  const { row, renders } = activityEntry({ entity_id: 'automation.morning' }, '');
  panel.shadowRoot.children.push(row);
  const probe = () => panelState({ panel: '/logbook' }).pending;
  assert.ok(probe() > 0);
  ha.hass = { ...ha.hass };
  assert.ok(probe() > 0);
  assert.equal(row.hass, ha.hass);
  renders[0].resolve(true);
  await Promise.resolve();
  assert.ok(probe() > 0);
  row.isUpdatePending = true;
  renders[1].resolve(false);
  await row.updateComplete;
  assert.ok(probe() > 0, 'Lit scheduled another update');
  row.isUpdatePending = false;
  assert.equal(probe(), 0);
});

test('Activity waits for an unupgraded row and keeps a rejected render pending', async () => {
  const { panel, ha } = setupPanel({ tag: 'ha-panel-logbook', formatEntityState: () => 'On' });
  const row = new El('ha-logbook-entry');
  panel.shadowRoot.children.push(row);
  const probe = () => panelState({ panel: '/logbook' }).pending;
  assert.ok(probe() > 0);
  assert.equal(row.hass, undefined, 'do not shadow the reactive property before upgrade');
  row.requestUpdate = () => { row.updateComplete = Promise.reject(new Error('render failed')); };
  assert.ok(probe() > 0);
  assert.equal(row.hass, ha.hass);
  await assert.rejects(row.updateComplete, /render failed/);
  assert.ok(probe() > 0);
});

test('capture hides the Add target caret without blurring or changing the search', () => {
  for (const query of ['', 'office']) {
    const { combo } = setupPanel({ rows: 1 });
    const input = new El('input', { props: {
      style: {}, value: query, blur() { assert.fail('picker lost focus'); },
    } });
    const field = new El('ha-input-search', { shadow: [new El('ha-input', { shadow: [input] })] });
    combo.shadowRoot.children.push(field);
    const opts = { panel: '/history', panelAction: 'add_target', panelSearch: query };
    panelState(opts);
    assert.equal(input.style.caretColor, undefined);
    window.__gwPanelSearchedAt = performance.now() - 1000;
    const capture = panelState({ ...opts, freeze: true });
    assert.equal(input.style.caretColor, 'transparent');
    assert.equal(input.value, query);
    assert.equal(capture.pickerOpen, true);
    assert.equal(capture.pending, 0);
  }
});

test('zero-result search keeps picker open without staying pending or re-clicking Add target', () => {
  const btn = new El('ha-button');
  const searchInput = new El('input');
  const searchField = new El('ha-input-search', { shadow: [searchInput] });
  const emptyState = new El('div', { classes: ['empty-search'] });
  const combo = new El('ha-picker-combo-box', { shadow: [searchField, emptyState], props: { _items: [] } });
  const gp = new El('ha-generic-picker', { shadow: [btn, combo] });
  const tp = new El('ha-target-picker', { shadow: [gp], props: { _configEntryLookup: {}, _brandsAccessToken: 'fixture' } });
  const filterInt = new El('ha-filter-integrations');
  const panel = new El('ha-panel-history', { shadow: [tp, filterInt], props: { hasUpdated: true } });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: { language: 'en', devices: {}, states: {} },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // First probe sees the open combo box with 0 rows and types the search query without re-clicking Add target.
  const r1 = panelState({ panel: '/history', panelAction: 'add_target', panelSearch: 'zzzz' });
  assert.equal(btn.clicks, 0, 'must not click Add target again when overlay is already open');
  assert.equal(searchField.value, 'zzzz');
  assert.ok(r1.pending > 0, 'waits for search debounce');

  // After debounce elapses, zero-result picker settles as open and not pending.
  globalThis.window.__gwPanelSearchedAt = performance.now() - 1000;
  const r2 = panelState({ panel: '/history', panelAction: 'add_target', panelSearch: 'zzzz' });
  assert.equal(btn.clicks, 0, 'must still never re-click Add target on 0-row search');
  assert.equal(r2.pickerOpen, true, 'picker overlay must be recognized as open with 0 rows');
  assert.equal(r2.pending, 0, 'zero-result search must not stay pending');
});

test('slow picker open past 5 s never re-clicks Add target while overlay is visible or once opened', () => {
  const btn = new El('ha-button');
  // Overlay (wa-popover) is open and visible, while combo box is still loading with 0 rows.
  const combo = new El('ha-picker-combo-box', { shadow: [], props: { _loading: true, _items: [] } });
  const popover = new El('wa-popover', { shadow: [combo], props: { open: true } });
  const gp = new El('ha-generic-picker', { shadow: [btn, popover] });
  const tp = new El('ha-target-picker', { shadow: [gp], props: { _configEntryLookup: {}, _brandsAccessToken: 'fixture' } });
  const filterInt = new El('ha-filter-integrations');
  const panel = new El('ha-panel-history', { shadow: [tp, filterInt], props: { hasUpdated: true } });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: { language: 'en', devices: {}, states: {} },
    },
  });
  globalThis.document = new Node([ha, panel]);
  // Simulate > 5 s elapsed since the initial Add target click.
  globalThis.window = { __gwPanelAction: performance.now() - 6000 };
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  const r1 = panelState({ panel: '/history', panelAction: 'add_target' });
  assert.equal(btn.clicks, 0, 'must not re-click Add target while slow overlay is visible');
  assert.ok(r1.pending > 0, 'stays pending while items are still loading');

  // Even if combo briefly unmounts during re-render after having been opened once, never re-click Add target.
  gp.shadowRoot = new Node([btn]);
  globalThis.window.__gwPanelAction = performance.now() - 12000;
  const r2 = panelState({ panel: '/history', panelAction: 'add_target' });
  assert.equal(btn.clicks, 0, 'must not re-click Add target once picker was already opened');
  assert.ok(r2.pending > 0);
});

test('probeMatchesBatch checks batch id on /probe/next so /history variants cannot cross-talk (#2122)', () => {
  const current = { id: 'b007', panel: '/history?entity_id=sensor.a' };
  assert.equal(probeMatchesBatch({ current, stage: 'web', pageUrl: 'http://127.0.0.1/history', probeBatch: 'b007' }), true);
  assert.equal(probeMatchesBatch({ current, stage: 'web', pageUrl: 'http://127.0.0.1/history', probeBatch: 'b006' }), false, 'rejects stale panel batch');
  assert.equal(probeMatchesBatch({ current, stage: 'web', pageUrl: 'http://127.0.0.1/history', probeBatch: '' }), false, 'never matches panel by path alone without batch id');
  assert.equal(probeMatchesBatch({ current, stage: 'web', pageUrl: 'http://127.0.0.1/history?gw_batch=b007', probeBatch: '' }), true);
  assert.equal(probeMatchesBatch({ current, stage: 'vitro', pageUrl: 'http://127.0.0.1/history', probeBatch: 'b007' }), false, 'rejects during vitro stage');
  // Non-panel harness views still match /vitro-harness/<id> even without probeBatch.
  assert.equal(probeMatchesBatch({ current: { id: 'b001' }, stage: 'web', pageUrl: 'http://127.0.0.1/vitro-harness/b001', probeBatch: '' }), true);
  assert.equal(probeMatchesBatch({ current: { id: 'b001' }, stage: 'web', pageUrl: 'http://127.0.0.1/vitro-harness/b000', probeBatch: '' }), false);
});

test('ha-panel-history stays pending until delayed _getHistory response and redraw both complete (#2251)', async () => {
  let resolveFetch;
  let resolveRedraw;
  let fetchCalls = 0;
  const panel = new El('ha-panel-history', {
    shadow: [],
    props: {
      hasUpdated: true,
      _stateHistory: {
        timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off' }] }],
      },
      updateComplete: Promise.resolve(true),
      _getHistory() {
        fetchCalls++;
        return new Promise((res) => { resolveFetch = res; });
      },
    },
  });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        states: {
          'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } },
        },
        formatEntityState: (s) => (s.state === 'off' ? 'Closed' : 'Open'),
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // Probe 1 detects stale "off" vs "Closed", starts _getHistory(), and marks pending.
  const r1 = panelState({ panel: '/history' });
  assert.ok(r1.pending > 0, 'stays pending when refresh starts');
  assert.equal(fetchCalls, 1, 'triggers _getHistory once');

  // Probe 2 while delayed history response is still in flight: MUST stay pending and NOT re-trigger _getHistory.
  const r2 = panelState({ panel: '/history' });
  assert.ok(r2.pending > 0, 'must stay pending while delayed history response is still in flight');
  assert.equal(fetchCalls, 1, 'must not re-trigger _getHistory while in flight');

  // History response lands with updated labels, while Lit redraw (updateComplete) is still pending.
  panel._stateHistory = {
    timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'Closed' }] }],
  };
  panel.updateComplete = new Promise((res) => { resolveRedraw = res; });
  resolveFetch();
  await new Promise((r) => setImmediate(r));

  const r3 = panelState({ panel: '/history' });
  assert.ok(r3.pending > 0, 'must stay pending until redraw after history refresh finishes');

  // Redraw finishes -> now settles.
  resolveRedraw(true);
  await new Promise((r) => setImmediate(r));

  const r4 = panelState({ panel: '/history' });
  assert.equal(r4.pending, 0, 'settles once both delayed history refresh and redraw complete');
});

test('ha-panel-history refreshes again when staggered entity translations arrive later (#2251)', async () => {
  let doorLocalized = true;
  let lockLocalized = false;
  let fetchCalls = 0;
  const panel = new El('ha-panel-history', {
    shadow: [],
    props: {
      hasUpdated: true,
      _stateHistory: {
        timeline: [
          { entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off' }] },
          { entity_id: 'lock.front_door', data: [{ state: 'locked', state_localize: 'locked' }] },
        ],
      },
      updateComplete: Promise.resolve(true),
      _getHistory() {
        fetchCalls++;
        panel._stateHistory = {
          timeline: [
            { entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: doorLocalized ? 'Closed' : 'off' }] },
            { entity_id: 'lock.front_door', data: [{ state: 'locked', state_localize: lockLocalized ? 'Locked' : 'locked' }] },
          ],
        };
        return Promise.resolve();
      },
    },
  });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        states: {
          'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } },
          'lock.front_door': { entity_id: 'lock.front_door', state: 'locked', attributes: {} },
        },
        formatEntityState: (s) => {
          if (s.entity_id === 'binary_sensor.front_door') return doorLocalized ? 'Closed' : s.state;
          if (s.entity_id === 'lock.front_door') return lockLocalized ? 'Locked' : s.state;
          return s.state;
        },
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // Wave 1: door localized first -> triggers refresh #1 and settles after redraw.
  const r1 = panelState({ panel: '/history' });
  assert.ok(r1.pending > 0);
  assert.equal(fetchCalls, 1);
  await new Promise((r) => setImmediate(r));
  assert.equal(panelState({ panel: '/history' }).pending, 0, 'settled after wave 1');

  // Wave 2: lock translation arrives later -> must trigger refresh #2 instead of staying permanently suppressed.
  lockLocalized = true;
  const r2 = panelState({ panel: '/history' });
  assert.ok(r2.pending > 0, 'must detect newly localized lock state and stay pending');
  assert.equal(fetchCalls, 2, 'must refresh again when staggered entity translation arrives');
  await new Promise((r) => setImmediate(r));
  assert.equal(panelState({ panel: '/history' }).pending, 0, 'settled after wave 2');
});

test('ha-panel-history waits for delayed subscription callback data before starting redraw wait (#2251)', async () => {
  let fetchCalls = 0;
  let resolveRedraw;
  const panel = new El('ha-panel-history', {
    shadow: [],
    props: {
      hasUpdated: true,
      _stateHistory: {
        timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off' }] }],
      },
      updateComplete: Promise.resolve(true),
      _getHistory() {
        // Mirrors HA frontend: _getHistory() starts a subscription and resolves before the callback delivers data.
        fetchCalls++;
        return Promise.resolve();
      },
    },
  });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        states: {
          'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } },
        },
        formatEntityState: (s) => (s.state === 'off' ? 'Closed' : 'Open'),
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // Probe 1 starts _getHistory(); its promise resolves immediately while subscription data has not landed yet.
  const r1 = panelState({ panel: '/history' });
  assert.ok(r1.pending > 0, 'stays pending when refresh starts');
  assert.equal(fetchCalls, 1);
  await new Promise((r) => setImmediate(r));

  // Probe 2 after _getHistory() resolved, before the subscription callback updates _stateHistory.
  const r2 = panelState({ panel: '/history' });
  assert.ok(r2.pending > 0, 'must stay pending while subscription data has not arrived yet');
  assert.equal(fetchCalls, 1, 'must not re-trigger _getHistory while waiting for subscription data');

  // Subscription callback delivers localized _stateHistory and schedules a Lit redraw (pending updateComplete).
  panel._stateHistory = {
    timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'Closed' }] }],
  };
  panel.updateComplete = new Promise((res) => { resolveRedraw = res; });

  // Probe 3 right after data arrives MUST stay pending until the post-data redraw completes.
  const r3 = panelState({ panel: '/history' });
  assert.ok(r3.pending > 0, 'must wait for post-data redraw instead of settling immediately');
  assert.equal(fetchCalls, 1);

  resolveRedraw(true);
  await new Promise((r) => setImmediate(r));
  const r4 = panelState({ panel: '/history' });
  assert.equal(r4.pending, 0, 'settles once subscription data and post-data redraw both complete');
});

test('ha-panel-history restores populated history when replacement subscription fails (#2251)', async () => {
  let resolveRedraw;
  let updates = 0;
  const panel = new El('ha-panel-history', {
    shadow: [],
    props: {
      hasUpdated: true,
      _isLoading: false,
      _error: undefined,
      _stateHistory: {
        timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off' }] }],
      },
      updateComplete: Promise.resolve(true),
      requestUpdate() { updates++; },
      _getHistory() {
        panel._isLoading = true;
        panel._stateHistory = undefined;
        return Promise.resolve();
      },
    },
  });
  const ha = new El('home-assistant', {
    props: {
      __resources: { en: FULL_RESOURCES },
      __inflightFragmentTranslations: new Map(),
      hass: {
        language: 'en',
        states: {
          'binary_sensor.front_door': { entity_id: 'binary_sensor.front_door', state: 'off', attributes: { device_class: 'door' } },
        },
        formatEntityState: (s) => (s.state === 'off' ? 'Closed' : 'Open'),
      },
    },
  });
  globalThis.document = new Node([ha, panel]);
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });

  // Probe 1 triggers replacement subscription; _stateHistory is cleared while loading.
  const r1 = panelState({ panel: '/history' });
  assert.ok(r1.pending > 0);
  await new Promise((r) => setImmediate(r));

  // Probe 2 while replacement subscription is still loading must stay pending (not settle on blank panel).
  const r2 = panelState({ panel: '/history' });
  assert.ok(r2.pending > 0, 'must not settle on blank panel while replacement subscription is loading');

  // Replacement subscription fails: loading ends with empty _stateHistory and an error.
  panel._isLoading = false;
  panel._error = 'subscription failed';
  panel.updateComplete = new Promise((res) => { resolveRedraw = res; });

  const r3 = panelState({ panel: '/history' });
  assert.ok(r3.pending > 0, 'stays pending until restored history redraws');
  assert.ok(panel._stateHistory && panel._stateHistory.timeline.length === 1, 'restores prior populated history');
  assert.equal(panel._stateHistory.timeline[0].data[0].state_localize, 'Closed', 'relocalizes restored history');
  assert.equal(panel._error, undefined, 'clears replacement subscription error');
  assert.ok(updates > 0, 'requests Lit update for restored history');

  resolveRedraw(true);
  await new Promise((r) => setImmediate(r));
  assert.equal(panelState({ panel: '/history' }).pending, 0, 'settles after restored history redraws');

  // Also covers a rejecting _getHistory() promise that leaves _stateHistory empty.
  let resolveRejectRedraw;
  const panel2 = new El('ha-panel-history', {
    shadow: [],
    props: {
      hasUpdated: true,
      _isLoading: false,
      _stateHistory: {
        timeline: [{ entity_id: 'binary_sensor.front_door', data: [{ state: 'off', state_localize: 'off' }] }],
      },
      updateComplete: Promise.resolve(true),
      requestUpdate() { updates++; },
      _getHistory() {
        panel2._isLoading = true;
        panel2._stateHistory = undefined;
        panel2.updateComplete = new Promise((res) => { resolveRejectRedraw = res; });
        return Promise.reject(new Error('ws closed'));
      },
    },
  });
  globalThis.document = new Node([ha, panel2]);
  assert.ok(panelState({ panel: '/history' }).pending > 0);
  await new Promise((r) => setImmediate(r));
  assert.ok(panelState({ panel: '/history' }).pending > 0, 'waits for redraw after rejection fallback');
  assert.equal(panel2._stateHistory.timeline[0].data[0].state_localize, 'Closed');
  assert.equal(panel2._isLoading, false);
  resolveRejectRedraw(true);
  await new Promise((r) => setImmediate(r));
  assert.equal(panelState({ panel: '/history' }).pending, 0);
});

test('zoom counts once every chart shows the window, and asks again for one that lost it', () => {
  const { panel } = setupPanel();
  const chart = () => new El('ha-chart-base', { props: { _zoomRange: [0, 100] } });
  let zooms = 0;
  let heard = false;
  panel._zoomSliderChanged = ({ detail }) => {
    zooms++;
    if (heard) for (const c of panel.shadowRoot.children) if (c.localName === 'ha-chart-base') c._zoomRange = [detail.start, detail.end];
  };
  const poll = () => panelState({ panel: '/history', panelAction: 'zoom' });
  assert.equal(poll().zoomPending, true);
  assert.equal(zooms, 0);
  panel.shadowRoot.children.push(chart(), chart());
  poll();
  assert.equal(zooms, 1);
  // Asked, but no chart moved: never ready, and asked again later.
  window.__gwZoomed -= 2000;
  assert.ok(poll().zoomPending && poll().pending > 0);
  assert.equal(zooms, 1);
  heard = true;
  window.__gwZoomed -= 2000;
  assert.equal(poll().zoomPending, true);
  assert.equal(zooms, 2);
  assert.equal(poll().zoomPending, true); // their animation
  window.__gwZoomed -= 2000;
  assert.deepEqual([poll().zoomPending, poll().pending], [false, 0]);
  assert.equal(zooms, 2);
  // A chart made since shows all of it.
  panel.shadowRoot.children.push(chart());
  assert.equal(poll().zoomPending, true);
});
