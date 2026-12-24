import test from 'node:test';
import assert from 'node:assert/strict';
import { screenExtras } from '../lib/batches.mjs';
import { moreInfoDialog, probeMatchesBatch } from '../lib/devicepage.mjs';

const entity = 'script.goodnight';
const current = { id: 'b002', more_info: entity, more_info_handoff: true };
const origin = 'http://homeassistant.local';

test('only an explicit More Info hand-off can use the passive reader', () => {
  assert.deepEqual(screenExtras(current), { more_info: entity, more_info_handoff: true });
  assert.deepEqual(screenExtras({ more_info_handoff: true }), {});
  assert.deepEqual(screenExtras({ more_info: entity }), { more_info: entity });
});

test('passive hand-offs reject subviews that require the probe to interact with the dialog', () => {
  for (const [key, value] of Object.entries({
    more_info_tab: 'history', more_info_clean_areas: [], more_info_light_color: true, more_info_camera_talk: 'on',
  })) {
    assert.throws(
      () => screenExtras({ ...current, [key]: value }),
      (error) => error.message.includes('more_info_handoff') && error.message.includes(key),
    );
    assert.deepEqual(screenExtras({ more_info: entity, [key]: value }), { more_info: entity, [key]: value });
  }
});

test('a two-way camera case tells the device run its camera can talk, with or without a Talk step (#2880)', () => {
  const cam = 'camera.clarity_hls_1';
  const twoWay = { fixture: { camera_capabilities: { [cam]: { two_way_audio: true } } } };
  assert.deepEqual(screenExtras({ more_info: cam, ...twoWay }), { more_info: cam, camera_can_talk: true });
  assert.deepEqual(screenExtras({ more_info: cam, more_info_camera_talk: 'on', ...twoWay }), { more_info: cam, more_info_camera_talk: 'on', camera_can_talk: true });
  assert.deepEqual(screenExtras({ more_info: cam, fixture: { camera_capabilities: { [cam]: { two_way_audio: false } } } }), { more_info: cam });
});

test('a zoomed camera needs its Talk step, and is only for the device (#2424)', () => {
  const c = { more_info: 'camera.a', more_info_camera_talk: 'off', more_info_camera_zoom: true, frames: [] };
  assert.equal(screenExtras(c).more_info_camera_zoom, true);
  for (const bad of [{ more_info_camera_zoom: 1 }, { more_info_camera_talk: undefined }, { frames: ['s1'] }, { frames: undefined }]) {
    assert.throws(() => screenExtras({ ...c, ...bad }), /more_info_camera_zoom is true or nothing/, JSON.stringify(bad));
  }
});

test('a passive probe accepts the fake dashboard without URL.parse and rejects malformed URLs', (t) => {
  const original = globalThis.URL;
  t.after(() => { globalThis.URL = original; });
  globalThis.URL = class extends original { static parse = undefined; };
  const matches = (pageUrl) => probeMatchesBatch({ current, stage: 'vitro', pageUrl, probeBatch: 'handoff-b002', origin });
  assert.ok(matches(origin + '/vitro-harness/b002'));
  assert.equal(matches('http://['), false);
});

test('a fresh fallback tab can poll only its own batch, stage and fake origin, even after HA strips the query', () => {
  const pageUrl = origin + '/vitro-harness/b002';
  const matches = (overrides) => probeMatchesBatch({
    current, stage: 'vitro', pageUrl, probeBatch: 'handoff-b002', origin, ...overrides,
  });
  assert.ok(matches({}));
  assert.ok(matches({ pageUrl: pageUrl + '?more-info-entity-id=' + entity }));
  assert.equal(matches({ stage: 'web' }), false);
  assert.equal(matches({ probeBatch: 'b002' }), false, 'web reference cannot answer for Vitro');
  assert.equal(matches({ probeBatch: 'handoff-b001' }), false);
  assert.equal(matches({ pageUrl: pageUrl.replace('b002', 'b001') }), false);
  assert.equal(matches({ pageUrl: pageUrl.replace('http:', 'https:') }), false);
  assert.equal(matches({ current: { ...current, more_info_handoff: false } }), false);
});

test('a passive read never opens a dialog and rejects a dialog for another entity', () => {
  const events = [];
  const root = (...els) => ({ querySelectorAll: () => els });
  const doc = root();
  doc.querySelector = () => ({ dispatchEvent: (event) => events.push(event.type) });
  globalThis.window = {};
  globalThis.document = doc;
  const opts = { moreInfo: entity, passive: true };
  assert.equal(moreInfoDialog(opts), null);
  assert.deepEqual(events, []);
  const el = { getBoundingClientRect: () => ({ width: 300, height: 500 }) };
  const dialog = {
    localName: 'ha-more-info-dialog', _entityId: 'script.previous',
    shadowRoot: root({ localName: 'ha-more-info-info' }, {
      localName: 'wa-dialog', shadowRoot: { ...root(), querySelector: () => el },
    }),
  };
  doc.querySelectorAll = () => [dialog];
  assert.equal(moreInfoDialog(opts), null);
  dialog._entityId = entity;
  assert.equal(moreInfoDialog(opts)?.el, el);
  doc.querySelectorAll = () => [];
  moreInfoDialog({ moreInfo: entity });
  assert.deepEqual(events, ['hass-more-info'], 'the HA reference still opens its own dialog');
});
