// The device run's web probe on a native History/Activity panel (#2122, lib/devicepage.mjs `panelState`):
// verifies that it waits for HA's async panel translations (config fragment, backend title and entity_component
// states) and ha-target-picker's config entries + brands token before clicking Add target, so ha-generic-picker
// does not open with stale untranslated or unbranded rows.
import test from 'node:test';
import assert from 'node:assert/strict';
import { panelState } from '../lib/devicepage.mjs';

class Node {
  constructor(children = []) { this.children = children; }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.matches(sel)); }
  querySelector(sel) { return this.all().find((e) => e.matches(sel)) || null; }
}

class El extends Node {
  constructor(localName, { shadow = null, children = [], props = {} } = {}) {
    super(children);
    this.localName = localName;
    this.shadowRoot = shadow ? new Node(shadow) : null;
    this.clicks = 0;
    Object.assign(this, props);
  }
  click() { this.clicks++; }
  getBoundingClientRect() { return { x: 0, y: 0, width: 100, height: 40 }; }
  matches(sel) { return sel.split(',').map((s) => s.trim()).includes(this.localName); }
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
  globalThis.window = {};
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
  return { btn, tp, ha };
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
  globalThis.window = {};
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

  const r3 = panelState({ panel: '/logbook' });
  assert.equal(r3.pending, 0, 'settles on the next probe after lit-virtualizer refresh');
});
