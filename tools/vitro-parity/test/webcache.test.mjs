import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  GLOBAL_INPUTS,
  GLOBAL_INPUT_DIRS,
  canonicalJson,
  isCacheableWebResult,
  isWebCacheEligible,
  readWebCache,
  webCacheGlobalHash,
  webCalendarScrollsFromDump,
  webScreenKey,
  webWholeTopsFromDump,
  writeWebCache,
} from '../lib/webcache.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');

function sampleBatch(overrides = {}) {
  return {
    id: 'b001',
    cases: ['tile-light'],
    view: { title: 'Test', sections: [{ cards: [{ type: 'tile', entity: 'light.a' }] }] },
    fixture: { states: { 'light.a': { state: 'on' } } },
    resources: [],
    canvas: { width: 1080, height: 5400, density: 1.5 },
    expectSlots: 4,
    ...overrides,
  };
}

test('canonicalJson sorts object keys recursively and drops undefined', () => {
  assert.equal(canonicalJson({ b: 2, a: { d: 4, c: 3, e: undefined } }), '{"a":{"c":3,"d":4},"b":2}');
});

test('webCacheGlobalHash is stable and returns 32 hex chars', () => {
  const h1 = webCacheGlobalHash(ROOT);
  const h2 = webCacheGlobalHash(ROOT);
  assert.match(h1, /^[0-9a-f]{32}$/);
  assert.equal(h1, h2);
});

test('every global input is there: a missing one never changes the hash', () => {
  assert.deepEqual([...GLOBAL_INPUTS, ...GLOBAL_INPUT_DIRS].filter((f) => !existsSync(join(ROOT, f))), []);
  const committed = readdirSync(join(ROOT, 'tools/vitro-parity')).filter((f) => /^hacore-.*\.json$/.test(f)).map((f) => `tools/vitro-parity/${f}`);
  assert.deepEqual(committed.filter((f) => !GLOBAL_INPUTS.includes(f)), []);
});

test('webCacheGlobalHash follows every input file, and every file of an input directory', () => {
  const root = mkdtempSync(join(tmpdir(), 'gw-webhash-'));
  try {
    const put = (rel, text) => { mkdirSync(dirname(join(root, rel)), { recursive: true }); writeFileSync(join(root, rel), text); };
    for (const f of GLOBAL_INPUTS) put(f, 'one');
    const fixture = 'engines/engine-vitro/src/test/parity/fixtures/images/picture.png';
    put(fixture, 'one');
    let last = webCacheGlobalHash(root);
    for (const f of [...GLOBAL_INPUTS, fixture, 'engines/engine-vitro/src/test/parity/fixtures/fonts/new.css']) {
      put(f, 'two');
      const now = webCacheGlobalHash(root);
      assert.notEqual(now, last, f);
      last = now;
    }
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('webWholeTopsFromDump says which slots were at a whole pixel, in order', () => {
  assert.deepEqual(webWholeTopsFromDump({ slots: [{ wholeTop: true }, {}, { wholeTop: false }, { wholeTop: true }] }), [true, false, false, true]);
  assert.deepEqual([webWholeTopsFromDump({}), webWholeTopsFromDump(null)], [[], []]);
});

test('webScreenKey ignores batch.id but changes on render inputs', () => {
  const casesById = new Map([['tile-light', { id: 'tile-light', dark: true }]]);
  const base = { casesById, release: '2026.12.2', fakeApp: 'app.123.js', dashboardTemplates: { t1: { name: 'a' } }, home: {}, globalHash: 'g'.repeat(32) };
  const k1 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b001' }) });
  const k2 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b999' }) });
  assert.equal(k1, k2);
  // Changing fixture changes key
  const k3 = webScreenKey({ ...base, batch: sampleBatch({ fixture: { states: { 'light.a': { state: 'off' } } } }) });
  assert.notEqual(k1, k3);
  // Changing release or fakeApp changes key
  assert.notEqual(k1, webScreenKey({ ...base, release: '2026.11.3', batch: sampleBatch() }));
  assert.notEqual(k1, webScreenKey({ ...base, fakeApp: 'app.456.js', batch: sampleBatch() }));
  // Changing unrelated button-card templates does NOT invalidate a tile batch
  assert.equal(k1, webScreenKey({ ...base, dashboardTemplates: { t1: { name: 'b' } }, batch: sampleBatch() }));
  // ... but DOES invalidate a button-card batch
  const btnBatch = sampleBatch({ view: { sections: [{ cards: [{ type: 'custom:button-card', template: 't1' }] }] } });
  const kb1 = webScreenKey({ ...base, batch: btnBatch });
  const kb2 = webScreenKey({ ...base, dashboardTemplates: { t1: { name: 'b' } }, batch: btnBatch });
  assert.notEqual(kb1, kb2);
  // oracle_patch stays in web fixture key (fixtureForEngine keeps it for 'web')
  const ko1 = webScreenKey({ ...base, batch: sampleBatch({ fixture: { states: {}, oracle_patch: 'foo' } }) });
  const ko2 = webScreenKey({ ...base, batch: sampleBatch({ fixture: { states: {} } }) });
  assert.notEqual(ko1, ko2);
});

test('isWebCacheEligible excludes handoff, live_clock, and talk cameras', () => {
  assert.equal(isWebCacheEligible(sampleBatch()), true);
  assert.equal(isWebCacheEligible(sampleBatch({ more_info_handoff: true })), false);
  assert.equal(isWebCacheEligible(sampleBatch({ live_clock: true })), false);
  assert.equal(isWebCacheEligible(sampleBatch({ camera_can_talk: true })), false);
  assert.equal(isWebCacheEligible(sampleBatch({ more_info_camera_talk: 'talking' })), false);
});

test('isCacheableWebResult rejects blank, unready, fakeCameras, and overflowing multi-card screens', () => {
  const good = { ready: true, loaded: true, blank: false, screen: { w: 1620, h: 8100 }, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 0, w: 100, h: 100 }] } };
  assert.equal(isCacheableWebResult(sampleBatch(), good), true);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, ready: false }), false);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, blank: true }), false);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, loaded: false }), false);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, fakeCameras: { c: {} } }), false);
  assert.equal(isCacheableWebResult(sampleBatch({ cases: ['a', 'b'] }), { ...good, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 5300, w: 100, h: 200 }] } }), false);
  // Single-card taller than screen is still cacheable (device.mjs never splits a 1-card batch)
  assert.equal(isCacheableWebResult(sampleBatch({ cases: ['a'] }), { ...good, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 5300, w: 100, h: 200 }] } }), true);
});

test('webCalendarScrollsFromDump mirrors CalendarScrollPick.webScrolls', () => {
  const dump = {
    calendars: [
      { section: 9, scrollers: [{ top: 11.367, height: 210, client: 199 }] },
      { section: 7, scrollers: [] },
      { section: 9, scrollers: [{ top: 4, height: 40 }, { top: 31.867, height: 210 }] },
      { scrollers: [{ top: 3.167, height: 210 }] },
    ],
  };
  assert.deepEqual(webCalendarScrollsFromDump(dump), { 9: [11.367, 31.867], 7: [0], '-1': [3.167] });
  assert.deepEqual(webCalendarScrollsFromDump({}), {});
});

test('writeWebCache and readWebCache round-trip cleanly and validate entries', () => {
  const dir = mkdtempSync(join(tmpdir(), 'gw-webcache-'));
  try {
    const srcPng = join(dir, 'src.png');
    writeFileSync(srcPng, Buffer.from([137, 80, 78, 71]));
    const key = 'a'.repeat(40);
    const json = { batch: 'b001', engine: 'web', ready: true, loaded: true, blank: false, ms: 22100, dump: { slots: [{}], texts: [] } };
    assert.equal(readWebCache(dir, key), null);
    assert.equal(writeWebCache(join(dir, 'cache'), key, srcPng, json), true);
    const hit = readWebCache(join(dir, 'cache'), key);
    assert.ok(hit);
    assert.deepEqual(readFileSync(hit.pngPath), Buffer.from([137, 80, 78, 71]));
    assert.equal(hit.json.ms, 22100);
    // Corrupt JSON returns null
    writeFileSync(join(dir, 'cache', `${key}.json`), '{broken');
    assert.equal(readWebCache(join(dir, 'cache'), key), null);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
