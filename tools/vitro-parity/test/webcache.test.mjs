import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  GLOBAL_INPUTS,
  GLOBAL_INPUT_DIRS,
  canonicalJson,
  changedInputs,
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

test('changedInputs names the files a pull request empties the stored pictures with', () => {
  const dir = GLOBAL_INPUT_DIRS[0];
  assert.deepEqual(changedInputs(['tools/vitro-parity/README.md', 'tools/vitro-parity/device.mjs', `${dir}/a.js`, `${dir}-more/a.js`, '']), ['tools/vitro-parity/device.mjs', `${dir}/a.js`]);
  const cli = spawnSync(process.execPath, [join(ROOT, 'tools/vitro-parity/lib/webcache.mjs'), '--changed-inputs'], { input: 'docs/ci.md\ntools/vitro-parity/device.mjs\n', encoding: 'utf8' });
  assert.deepEqual([cli.status, cli.stdout], [0, 'tools/vitro-parity/device.mjs\n']);
});

test('webWholeTopsFromDump says which slots were at a whole pixel, in order', () => {
  assert.deepEqual(webWholeTopsFromDump({ slots: [{ wholeTop: true }, {}, { wholeTop: false }, { wholeTop: true }] }), [true, false, false, true]);
  assert.deepEqual([webWholeTopsFromDump({}), webWholeTopsFromDump(null)], [[], []]);
});

test('webScreenKey ignores batch.id but changes on render inputs', () => {
  const casesById = new Map([['tile-light', { id: 'tile-light', dark: true }]]);
  const base = { casesById, release: '2026.12.2', fakeApp: 'app.123.js', dashboardTemplates: { t1: { name: 'a' } }, home: {}, globalHash: 'g'.repeat(32) };
  const k1 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b001', view: { title: 'b001', path: 'b001', sections: [{ cards: [{ type: 'tile', entity: 'light.a' }] }] } }) });
  const k2 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b999', view: { title: 'b999', path: 'b999', sections: [{ cards: [{ type: 'tile', entity: 'light.a' }] }] } }) });
  assert.equal(k1, k2);
  // Real custom titles/paths still affect the key
  assert.notEqual(k1, webScreenKey({ ...base, batch: sampleBatch({ id: 'b001', view: { title: 'Custom', path: 'b001', sections: [{ cards: [{ type: 'tile', entity: 'light.a' }] }] } }) }));
  // Synthetic chrome_dashboard.views[idx].path matching batch.id / batch.id-idx is normalized too
  const cd1 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b008', chrome_dashboard: { title: 'HA', views: [{ title: 'Home', path: 'b008' }, { title: 'Sub', path: 'b008-1' }] } }) });
  const cd2 = webScreenKey({ ...base, batch: sampleBatch({ id: 'b009', chrome_dashboard: { title: 'HA', views: [{ title: 'Home', path: 'b009' }, { title: 'Sub', path: 'b009-1' }] } }) });
  assert.equal(cd1, cd2);
  assert.notEqual(cd1, webScreenKey({ ...base, batch: sampleBatch({ id: 'b008', chrome_dashboard: { title: 'HA', views: [{ title: 'Other', path: 'b008' }, { title: 'Sub', path: 'b008-1' }] } }) }));
  assert.notEqual(cd1, webScreenKey({ ...base, batch: sampleBatch({ id: 'b008', chrome_dashboard: { title: 'HA', views: [{ title: 'Home', path: 'b008' }, { title: 'Sub', path: 'custom-sub' }] } }) }));
  const baseBatch = () => sampleBatch({ id: 'b001', view: { title: 'b001', path: 'b001', sections: [{ cards: [{ type: 'tile', entity: 'light.a' }] }] } });
  // Changing fixture changes key
  const k3 = webScreenKey({ ...base, batch: sampleBatch({ fixture: { states: { 'light.a': { state: 'off' } } } }) });
  assert.notEqual(k1, k3);
  // Changing release or fakeApp changes key
  assert.notEqual(k1, webScreenKey({ ...base, release: '2026.11.3', batch: baseBatch() }));
  assert.notEqual(k1, webScreenKey({ ...base, fakeApp: 'app.456.js', batch: baseBatch() }));
  // Another system image on the emulator, or another value in a case's own theme, whose name the view keeps
  assert.notEqual(webScreenKey({ ...base, emulatorImage: 'build 1', batch: baseBatch() }), webScreenKey({ ...base, emulatorImage: 'build 2', batch: baseBatch() }));
  const themed = (color) => webScreenKey({ ...base, casesById: new Map([['tile-light', { id: 'tile-light', dark: true, theme_vars: { 'primary-color': color } }]]), batch: baseBatch() });
  assert.notEqual(themed('red'), themed('blue'));
  // Changing unrelated button-card templates does NOT invalidate a tile batch
  assert.equal(k1, webScreenKey({ ...base, dashboardTemplates: { t1: { name: 'b' } }, batch: baseBatch() }));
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

test('isCacheableWebResult rejects blank, unready, camera batches, and overflowing multi-card screens', () => {
  const good = { ready: true, loaded: true, blank: false, screen: { w: 1620, h: 8100 }, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 0, w: 100, h: 100 }] } };
  assert.equal(isCacheableWebResult(sampleBatch(), good), true);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, ready: false }), false);
  // A box for another bar than the one under the tap (#5675): DeviceParityRun.kt says it as the page's problem, not ready.
  assert.equal(isCacheableWebResult(sampleBatch({ card_tap: { x: 0.45, y: 0.11 } }), { ...good, ready: false, dialogError: 'harness: after two taps …' }), false);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, blank: true }), false);
  // A zoomed case's page says that its charts are zoomed, or its picture isn't kept.
  const zoomed = (dump) => isCacheableWebResult(sampleBatch({ card_zoom: true }), { ...good, dump: { ...good.dump, ...dump } });
  assert.deepEqual([zoomed({ cardZoomPending: 0 }), zoomed({ cardZoomPending: 1 }), zoomed({})], [true, false, false]);
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, loaded: false }), false);
  // Stale 5-minute fakeCameras transport records on non-camera batches still cache cleanly.
  assert.equal(isCacheableWebResult(sampleBatch(), { ...good, fakeCameras: { hls: [{}] } }), true);
  // Actual camera batches are never cached.
  assert.equal(isCacheableWebResult(sampleBatch({ more_info: 'camera.front' }), good), false);
  assert.equal(isCacheableWebResult(sampleBatch({ fixture: { states: { 'camera.front': { state: 'streaming' } } } }), good), false);
  assert.equal(isCacheableWebResult(sampleBatch({ cases: ['a', 'b'] }), { ...good, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 5300, w: 100, h: 200 }] } }), false);
  // Single-card taller than screen is still cacheable (device.mjs never splits a 1-card batch)
  assert.equal(isCacheableWebResult(sampleBatch({ cases: ['a'] }), { ...good, dump: { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 5300, w: 100, h: 200 }] } }), true);
});

test('a stored horizontal panel stack needs the child corners from the settled page (#4541)', () => {
  const dir = mkdtempSync(join(tmpdir(), 'webcache-stack-'));
  try {
    const png = join(dir, 'web.png');
    writeFileSync(png, 'png');
    const batch = sampleBatch({ view: { type: 'panel', cards: [{ type: 'horizontal-stack' }] } });
    const key = 'a'.repeat(40);
    for (const corners of [undefined, [12, 12, 12, 12]]) {
      const result = { ready: true, dump: { slots: [{ type: 'hui-horizontal-stack-card', y: 0, h: 100, corners }] } };
      assert.equal(isCacheableWebResult(batch, result), !!corners);
      writeWebCache(dir, key, png, result);
      assert.equal(!!readWebCache(dir, key, batch), !!corners);
      assert.ok(readWebCache(dir, key, sampleBatch()), 'a stack outside a panel needs no corners');
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("a render HA's page drew without its texts is neither stored nor read (#3777)", () => {
  const dir = mkdtempSync(join(tmpdir(), 'webcache-texts-'));
  try {
    const png = join(dir, 'web.png');
    writeFileSync(png, 'png');
    const dump = { dpr: 1.5, viewY: 0, slots: [{ x: 0, y: 0, w: 100, h: 100 }] };
    const missing = { ready: true, loaded: true, screen: { w: 1620, h: 8100 }, dump: { ...dump, missingStrategyText: true } };
    const panelKey = 'a'.repeat(40);
    assert.equal(isCacheableWebResult(sampleBatch(), missing), false);
    writeWebCache(join(dir, 'cache'), panelKey, png, missing);
    assert.equal(readWebCache(join(dir, 'cache'), panelKey, sampleBatch()), null);
    for (const [hold, ok] of [[{ ms: 5003, timedOut: true }, false], [{ ms: 900, timedOut: false }, true], [null, true]]) {
      const r = { ready: true, loaded: true, screen: { w: 1620, h: 8100 }, dump: { ...dump, configHold: hold } };
      const key = createHash('sha256').update(JSON.stringify(hold)).digest('hex').slice(0, 40);
      assert.equal(isCacheableWebResult(sampleBatch(), r), ok, JSON.stringify(hold));
      writeWebCache(join(dir, 'cache'), key, png, r);
      assert.equal(readWebCache(join(dir, 'cache'), key, sampleBatch()) !== null, ok, JSON.stringify(hold));
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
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

test('a pop-up screen is stored and read only with its pop-up on it', () => {
  const result = (slots, more = {}) => ({ ready: true, blank: false, loaded: true, screen: { w: 1620, h: 1080 }, dump: { dpr: 1.5, viewY: 0, slots, ...more } });
  const open = { type: 'bubble-pop-up', x: 270, y: 56, w: 540, h: 664 };
  const batch = sampleBatch({ popup: '#kitchen' });
  const dir = mkdtempSync(join(tmpdir(), 'gw-webpopup-'));
  try {
    const png = join(dir, 'web.png');
    writeFileSync(png, 'picture');
    const key = 'a'.repeat(40);
    for (const [r, ok] of [
      [result([open]), true], [result([]), false], [result([{ ...open, type: 'tile' }]), false], [result([open, { ...open, type: 'tile' }]), false],
      [result([open], { popUpCover: 'ha-toast' }), false],
    ]) {
      assert.equal(isCacheableWebResult(batch, r), ok, JSON.stringify(r.dump));
      writeWebCache(dir, key, png, r);
      assert.equal(readWebCache(dir, key, batch) !== null, ok, `read: ${JSON.stringify(r.dump)}`);
      assert.ok(readWebCache(dir, key, sampleBatch()), 'any other screen reads it as before');
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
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

// The step's first real run failed on its `find`, after every shard had drawn: it had only ever run in the workflow.
test('webcache-merge.sh gathers every shard\'s screens in one directory, and says how many', () => {
  const dir = mkdtempSync(join(tmpdir(), 'webcache-merge-'));
  const slashed = (p) => p.replace(/\\/g, '/');
  try {
    const key = (n) => String(n).repeat(40);
    for (const [shard, keys] of [['webcache-vitro-parity-0', [key(1), key(2)]], ['webcache-vitro-parity-10', [key(3)]], ['webcache-vitro-parity-2', []]]) {
      const d = join(dir, 'parts', shard);
      mkdirSync(d, { recursive: true });
      for (const k of keys) {
        writeFileSync(join(d, `${k}.png`), k);
        writeFileSync(join(d, `${k}.json`), JSON.stringify({ ready: true, blank: false, dump: { slots: [] } }));
      }
      writeFileSync(join(d, 'left.png.1.tmp'), 'half written');
    }
    const out = join(dir, 'web cache');
    const said = join(dir, 'output');
    const merge = (parts) => spawnSync('bash', [slashed(join(ROOT, 'tools/vitro-parity/webcache-merge.sh')), slashed(join(dir, parts)), slashed(out)],
      { encoding: 'utf8', env: { ...process.env, GITHUB_OUTPUT: slashed(said) } });
    const run = merge('parts');
    assert.equal(run.status, 0, run.stderr);
    assert.match(run.stdout, /^Merged 3 cached web screen\(s\) \(/);
    assert.equal(readFileSync(said, 'utf8'), 'count=3\n');
    assert.deepEqual(readdirSync(out).sort(), [1, 2, 3].flatMap((n) => [`${key(n)}.json`, `${key(n)}.png`]));
    assert.ok(readWebCache(out, key(3)), 'a merged screen can be read');
    rmSync(out, { recursive: true });
    assert.match(merge('nothing here').stdout, /^Merged 0 /);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
