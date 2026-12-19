// A More Info case over its own view (#3056): a case with `more_info` and `view_config` and no `card` opens its dialog
// over that view, an empty one for the right-to-left cases, so the 8 CSS px the comparison keeps around the dialog
// shows no dashboard (HA mirrors it and Vitro doesn't yet, #3065). The capture waits on no card for such a case, the
// device run draws its view as written, and every other case is read as before.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { batchSections, batchView } from '../lib/batches.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const SRC = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
const CORPUS = join(HERE, '..', '..', '..', 'engines', 'engine-vitro', 'src', 'test', 'parity', 'corpus');

test("capture.mjs waits on a case's card only when it has one, the More Info dialog's settle included (#3056)", () => {
  const calls = [...SRC.matchAll(/await settle\(page, ([^,]+),/g)].map((m) => m[1]);
  assert.ok(calls.length >= 7, `the case's settle calls (${calls.length})`);
  for (const arg of calls) {
    if (!arg.includes('cardElement')) continue;
    assert.match(arg, /^c\.card \? cardElement\(c\.card\) : /, `a card is waited for only when the case has one: ${arg}`);
  }
});

/** capture.mjs's own settle, run against [page] with the page helpers it calls stubbed out. */
function loadSettle(page, clock) {
  const body = SRC.slice(SRC.indexOf('async function settle('), SRC.indexOf('function clipFor('));
  const ctx = {
    page, Date: { now: () => clock.t },
    SLOTS_JS: 'SLOTS', FREEZE_JS: 'FREEZE', releaseCameraControls: 'RELEASE', holdCameraControls: 'HOLD',
    awaitPanelReady: async () => {}, awaitMediaMeasure: async () => {}, settleMasonry: async () => {}, awaitCameraStreams: async () => {},
    fullShot: async () => Buffer.from('shot'), Buffer, document: {},
  };
  vm.createContext(ctx);
  vm.runInContext(`${body}\nthis.settle = settle;`, ctx);
  return ctx.settle;
}

function emptyPage(clock) {
  return {
    evaluate: async (what) => (what === 'SLOTS' ? { slots: [], docW: 960, docH: 480 } : undefined),
    waitForTimeout: async (ms) => { clock.t += ms; },
    screenshot: async () => Buffer.from('shot'),
  };
}

test("a More Info case with no card settles on a page with no card slot after capture.mjs's 8 s, as a view with none does", async () => {
  const clock = { t: 0 };
  const page = emptyPage(clock);
  const { info, stable } = await loadSettle(page, clock)(page, null, 15000, true, false, false, null);
  assert.equal(stable, true);
  assert.deepEqual(info.slots, []);
  assert.ok(clock.t > 8000 && clock.t < 15000, `waited ${clock.t} ms`);
});

test('a card case still fails when its card never shows (no new wait for one)', async () => {
  const clock = { t: 0 };
  const page = emptyPage(clock);
  await assert.rejects(loadSettle(page, clock)(page, 'hui-tile-card', 15000, true, false, false, null), /expected <hui-tile-card>, the page shows <undefined>/);
});

test('the device run draws a More Info case over its own view as written, and pairs its dialog, never sections', () => {
  for (const id of ['more-info-climate-rtl-select', 'more-info-climate-rtl-select-light']) {
    const c = { id, ...JSON.parse(readFileSync(join(CORPUS, `${id}.json`), 'utf8')) };
    assert.equal(c.card, undefined, `${id} has no card`);
    assert.equal(c.more_info, 'climate.salon');
    const view = batchView('b001', [c]);
    assert.deepEqual(view, { type: 'sections', sections: [], title: 'b001', path: 'b001' });
    assert.equal(batchSections([c]), null, 'no card sections: the report compares the dialog alone');
  }
});
