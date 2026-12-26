// Every ha-chart-base whose lines are down-sampled for its width (`sampling: 'minmax'`) re-samples at its final width
// before the device screenshot (#4487, lib/devicepage.mjs, haChartSettle).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cardZoomSettle, haChartSettle } from '../lib/devicepage.mjs';

function chart({
  width = 640,
  clientWidth = 640,
  data = [{ type: 'line', sampling: 'minmax', data: [[0, 1], [1, 2]] }],
  connected = true,
  hasChart = true,
  pendingSetup = false,
  intersecting = true,
} = {}) {
  return {
    localName: 'ha-chart-base',
    isConnected: connected,
    chart: hasChart ? {} : undefined,
    _pendingSetup: pendingSetup,
    _intersecting: intersecting,
    _contentWidth: width,
    clientWidth,
    data,
    isUpdatePending: false,
    _zoomRange: [40, 60],
    updates: [],
    requestUpdate(prop) {
      this.updates.push({ prop, width: this._contentWidth ?? this.clientWidth });
      this.isUpdatePending = true;
    },
    zoom(a, b) {
      this._zoomRange = [a, b];
    },
  };
}

function withDom(roots, fn) {
  const before = globalThis.document;
  globalThis.document = { querySelectorAll: () => roots };
  try {
    return fn();
  } finally {
    globalThis.document = before;
  }
}

test('haChartSettle re-samples drawn minmax line charts at their final width, including after a Sections resize (#4487)', () => {
  const history = chart({ width: 150, clientWidth: 150 });
  const stats = chart({ width: null, clientWidth: 480 });
  const energyBar = chart({ width: 640, data: [{ type: 'bar', data: [[0, 1]] }] });
  const statsLttb = chart({ width: 640, data: [{ type: 'line', sampling: 'lttb', data: [[0, 1]] }] });
  const notDrawn = chart({ width: 640, hasChart: false });
  const settingUp = chart({ width: 640, pendingSetup: true });
  const empty = chart({ width: 640, data: [] });
  const detached = chart({ width: 640, connected: false });

  const roots = [
    { localName: 'hui-history-graph-card', shadowRoot: { querySelectorAll: () => [history] } },
    { localName: 'hui-statistics-graph-card', shadowRoot: { querySelectorAll: () => [stats, statsLttb] } },
    { localName: 'hui-energy-usage-graph-card', shadowRoot: { querySelectorAll: () => [energyBar] } },
    { localName: 'ha-more-info-history', shadowRoot: { querySelectorAll: () => [notDrawn, settingUp, empty, detached] } },
  ];

  withDom(roots, () => {
    // First pass: history (150) and stats (480) are asked once; bar/lttb/unready/empty/detached are untouched.
    assert.deepEqual(haChartSettle(), { pending: 2, asked: 2 });
    assert.deepEqual(history.updates, [{ prop: 'data', width: 150 }]);
    assert.deepEqual(stats.updates, [{ prop: 'data', width: 480 }]);
    for (const c of [energyBar, statsLttb, notDrawn, settingUp, empty, detached]) {
      assert.deepEqual(c.updates, []);
    }

    // While Lit's update is still pending, stay pending without asking a second time.
    assert.deepEqual(haChartSettle(), { pending: 2, asked: 0 });
    assert.equal(history.updates.length, 1);

    // Once Lit completes, pending drops to 0.
    history.isUpdatePending = false;
    stats.isUpdatePending = false;
    assert.deepEqual(haChartSettle(), { pending: 0, asked: 0 });

    // Sections ResizeObserver now widens the history chart from 150 px to 640 px: re-sample once at 640.
    history._contentWidth = 640;
    history.clientWidth = 640;
    assert.deepEqual(haChartSettle(), { pending: 1, asked: 1 });
    assert.deepEqual(history.updates, [{ prop: 'data', width: 150 }, { prop: 'data', width: 640 }]);
    history.isUpdatePending = false;
    assert.deepEqual(haChartSettle(), { pending: 0, asked: 0 });

    // cardZoomSettle shares __gwSampledAt and does not re-sample an already settled minmax chart at the same width.
    const prevPerf = globalThis.performance;
    const prevWin = globalThis.window;
    globalThis.performance = { now: () => 5000 };
    globalThis.window = { __gwCardZoomed: 0 };
    try {
      withDom([
        { localName: 'hui-history-graph-card', shadowRoot: { querySelectorAll: () => [history] } },
        { localName: 'hui-statistics-graph-card', shadowRoot: { querySelectorAll: () => [stats] } },
      ], () => {
        assert.equal(cardZoomSettle(false), 0);
      });
      assert.equal(history.updates.length, 2);
      assert.equal(stats.updates.length, 1);
    } finally {
      globalThis.performance = prevPerf;
      globalThis.window = prevWin;
    }
  });
});

test('haChartSettle does not block on off-screen charts whose update is deferred (#4487)', () => {
  const offscreen = chart({ width: 640, intersecting: false });
  offscreen.requestUpdate = function (prop) {
    this.updates.push({ prop, width: this._contentWidth });
    this._pendingUpdate = new Set([prop]);
    this.isUpdatePending = false;
  };
  withDom([offscreen], () => {
    assert.deepEqual(haChartSettle(), { pending: 1, asked: 1 });
    assert.deepEqual(haChartSettle(), { pending: 0, asked: 0 });
  });
});
