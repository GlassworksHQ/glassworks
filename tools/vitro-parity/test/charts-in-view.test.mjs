// Charts HA's page holds changes back for while they're off the screen are read once scrolled to (#3528, lib/devicepage.mjs).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chartsInView } from '../lib/devicepage.mjs';

/** A chart whose held-back change goes through [after] ms from when it's scrolled into view (never: null). */
function chart(name, after, log) {
  return {
    name, _pendingUpdate: after === undefined ? undefined : new Set(['options']),
    scrollIntoView() { log.push(name); if (after != null) setTimeout(() => { this._pendingUpdate = undefined; }, after); },
    chart: { getZr: () => ({ flush: () => log.push(`${name} drawn`) }) },
  };
}

test('each waiting chart is scrolled to and read from its own corner; one that never comes stays out', { timeout: 10_000 }, async (t) => {
  const was = globalThis.window;
  t.after(() => { globalThis.window = was; });
  // As in the device run: the page's Date stands still, and the limit for the stuck one has to come all the same.
  t.mock.method(Date, 'now', () => 1794499680000);
  const log = [];
  const elements = [chart('shown', undefined, log), chart('below', 120, log), chart('stuck', null, log)];
  globalThis.window = { __gwCharts: { elements, texts: (c, at) => [{ text: '47', x: at.x + 5, cy: at.y + 9 }] } };
  const r = { charts: [{}, { waiting: true }, { waiting: true }] };
  assert.equal(await chartsInView(r), r);
  assert.deepEqual(log, ['below', 'below drawn', 'stuck'], "one that's on the screen isn't touched");
  assert.deepEqual(r.chartsInView, [{ at: 1, texts: [{ text: '47', x: 5, cy: 9 }] }]);
});
