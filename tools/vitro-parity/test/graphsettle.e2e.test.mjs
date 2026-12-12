// The device probe's graph footer check (lib/devicepage.mjs, graphSettle), in headless Chromium on a made-up page: a
// stand-in `hui-graph-base` that measures itself as HA's does (frontend 20261125.1: `_measureSize` takes `clientWidth`
// and `clientHeight || clientWidth / 5` each time `_setCoordinates` runs, and the svg's viewBox is that size), in a
// card with HA's `.with-fixed-footer` (a footer pinned to the card's bottom). Needs Chromium, so it runs only with
// GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const PAGE = `<style>body{margin:0}.card{position:relative;overflow:hidden;box-sizing:border-box;width:672px;height:120px;border:1px solid #888}
  .footer{position:absolute;bottom:0;left:0;right:0}</style>
<div class="card"><div class="footer"><hui-graph-header-footer style="display:block"></hui-graph-header-footer></div></div>
<script>
  const NS = 'http://www.w3.org/2000/svg';
  // hui-graph-base's measure and render, without Lit: nothing here is the page's timing but the order of the calls.
  customElements.define('hui-graph-base', class extends HTMLElement {
    constructor() {
      super();
      this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host{width:100%;height:100%;display:flex}</style>';
      this.loading = false;
      this.coordinates = undefined;
      this._size = undefined;
      this.updateComplete = Promise.resolve();
    }
    _measureSize() { const t = this.clientWidth || 500; return { width: t, height: this.clientHeight || t / 5 }; }
    _setCoordinates(t) { this._size = this._measureSize(); this._displayCoordinates = t; }
    _cancelAnimation() {}
    requestUpdate() { this.render(); }
    render() {
      const s = this._size ?? this._measureSize();
      let svg = this.shadowRoot.querySelector('svg');
      if (!svg) {
        svg = document.createElementNS(NS, 'svg');
        svg.setAttribute('width', '100%');
        svg.setAttribute('height', '100%');
        svg.setAttribute('preserveAspectRatio', 'none');
        this.shadowRoot.appendChild(svg);
      }
      svg.setAttribute('viewBox', '0 0 ' + s.width + ' ' + s.height);
    }
    // What a mounted footer does: the first coordinates (the loading line) on an empty base, the history once it has drawn.
    mount(coords) {
      this.coordinates = coords;
      this._setCoordinates(coords);
      this.render();
      this._setCoordinates(coords);
      this.render();
    }
  });
  // The footer lays its points out in its own clientWidth (frontend 20261125.1's _computeCoordinates: the last point is
  // [clientWidth, y]) and hands them to its base, which measures when they change.
  customElements.define('hui-graph-header-footer', class extends HTMLElement {
    constructor() { super(); this.attachShadow({ mode: 'open' }).appendChild(document.createElement('hui-graph-base')); this.updateComplete = Promise.resolve(); }
    _computeCoordinates() {
      const w = this.clientWidth;
      const base = this.shadowRoot.querySelector('hui-graph-base');
      base.mount(window.gwPointsFor(w));
    }
  });
  window.gwPointsFor = (w) => [[0, 60], [w * 0.45, 40], [w, 50]];
  window.gwBase = () => document.querySelector('hui-graph-header-footer').shadowRoot.querySelector('hui-graph-base');
  window.gwState = () => {
    const b = window.gwBase();
    const svg = b.shadowRoot.querySelector('svg');
    return { size: b._size && [b._size.width, b._size.height], svgH: Math.round(svg.getBoundingClientRect().height * 100) / 100, same: b._displayCoordinates === b.coordinates };
  };
</script>`;

const COORDS = [[0, 60], [300, 40], [670, 50]];

async function open() {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  const page = await browser.newPage({ viewport: { width: 700, height: 300 } });
  await page.setContent(PAGE);
  await page.evaluate((c) => window.gwBase().mount(c), COORDS);
  return { browser, page };
}
const probe = (page, opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);

test('graph footer: one that measured as a fresh mount does is left alone', { skip }, async () => {
  const { browser, page } = await open();
  try {
    // 672 px less the card's 2 px of border: 670 wide, a viewBox of 670 x 134 (a fifth, rounded), an svg 134 tall.
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 134], svgH: 134, same: true });
    const r = await probe(page, {});
    assert.equal(r.graphsReset, 0);
    assert.equal(r.graphsPending, 0);
    assert.deepEqual(r.graphs.map((g) => [g.width, g.was, g.now, g.reset]), [[670, [670, 134], [670, 134], false]]);
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 134], svgH: 134, same: true });
  } finally {
    await browser.close();
  }
});

test('tile trends keep their fixed feature height while a footer on the same page settles', { skip }, async () => {
  const { browser, page } = await open();
  try {
    await page.evaluate(() => {
      const footer = window.gwBase();
      footer._size = { width: 670, height: 136 };
      footer.requestUpdate();
      // HA's trend feature shares hui-graph-base with the footer. It sizes it to --feature-height.
      for (const width of [670, 322, 496, 148]) {
        const tile = document.createElement('hui-trend-graph-card-feature');
        tile.style.cssText = 'display:flex;width:' + width + 'px;height:40px';
        const b = document.createElement('hui-graph-base');
        tile.attachShadow({ mode: 'open' }).appendChild(b);
        document.body.appendChild(tile);
        b.mount(window.gwPointsFor(width));
      }
    });
    const first = await probe(page, {});
    assert.equal(first.graphsReset, 1, 'only the footer needs a second measure');
    assert.deepEqual(first.graphs.map((g) => g.now), [[670, 134], [670, 40], [322, 40], [496, 40], [148, 40]]);
    const next = await probe(page, {});
    assert.equal(next.graphsPending, 0, 'no repeated resets on the next readiness probe');
  } finally {
    await browser.close();
  }
});

test('graph footer: a viewBox measured at another moment is measured again from the start, once, and a capture only reads', { skip }, async () => {
  const { browser, page } = await open();
  try {
    // A measure that took its height from a footer that was a px or two taller than a fifth of the final width: every
    // later measure keeps it (round(670 * 136 / 670) is 136), so the footer stays 2 px taller than a fresh mount's.
    await page.evaluate(() => { const b = window.gwBase(); b._size = { width: 670, height: 136 }; b.requestUpdate(); });
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 136], svgH: 136, same: true });
    // A capture's probe (`freeze`) only reads.
    let r = await probe(page, { freeze: true });
    assert.equal(r.graphsReset, 0);
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 136], svgH: 136, same: true });
    // The settle loop's probe measures it as a fresh mount does, and the screen waits for one more probe.
    r = await probe(page, {});
    assert.equal(r.graphsReset, 1);
    assert.equal(r.graphsPending, 1);
    assert.deepEqual(r.graphs.map((g) => [g.width, g.was, g.now, g.reset]), [[670, [670, 136], [670, 134], true]]);
    // The points are HA's own, as they were; only the size changed.
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 134], svgH: 134, same: true });
    assert.deepEqual(await page.evaluate(() => window.gwBase().coordinates), COORDS);
    // The svg shows (no leftover `display: none`).
    assert.equal(await page.evaluate(() => window.gwBase().shadowRoot.querySelector('svg').style.display), '');
    // Settled: nothing more to do, and the screen can go on.
    r = await probe(page, {});
    assert.equal(r.graphsReset, 0);
    assert.equal(r.graphsPending, 0);
  } finally {
    await browser.close();
  }
});

test('graph footer: points laid out for another width are laid out again at the card width, then the viewBox is measured', { skip }, async () => {
  const { browser, page } = await open();
  try {
    // The device run's s-sensor-graph-line: the footer took its points while its card was 149 wide (a section not at its
    // width yet), and its base measured in the same moment, so the svg stretched 149-wide points over the card as it is
    // and the line filled it. Measuring the base alone at the card's width would leave them in 149 of its 670 px.
    const NARROW = [[0, 60], [67, 40], [149, 50]];
    await page.evaluate((c) => { const b = window.gwBase(); b.coordinates = c; b._size = { width: 149, height: 30 }; b._displayCoordinates = c; b.requestUpdate(); }, NARROW);
    // The settle loop's probe has the footer lay its points out at 670, then measures the base as a fresh mount does.
    let r = await probe(page, {});
    assert.equal(r.graphsReset, 1);
    assert.equal(r.graphsPending, 1);
    assert.deepEqual(r.graphs.map((g) => [g.width, g.points, g.was, g.now, g.reset, g.recomputed]), [[670, 149, [149, 30], [670, 134], true, true]]);
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 134], svgH: 134, same: true });
    assert.deepEqual(await page.evaluate(() => window.gwBase().coordinates), await page.evaluate(() => window.gwPointsFor(670)));
    assert.equal(await page.evaluate(() => window.gwBase().shadowRoot.querySelector('svg').style.display), '');
    // Settled: the last point is the card's width, so nothing more happens.
    r = await probe(page, {});
    assert.equal(r.graphsReset, 0);
    assert.equal(r.graphsPending, 0);
    assert.deepEqual(r.graphs.map((g) => [g.points, g.reset, g.recomputed]), [[670, false, undefined]]);
  } finally {
    await browser.close();
  }
});

test('graph footer: a capture lays out points from another width again too (the section widened after the settle loop)', { skip }, async () => {
  const { browser, page } = await open();
  try {
    // The device run's sensor-graph-quiet and sensor-graph-no-state-class at 672 (CI runs 47587930131, 47621362163) and
    // s-sensor-limits-min-1000-max-1030 (47620370192): HA's sections view lays every section out in one 150 px column
    // until its ResizeObserver first reports, and a footer whose history came in that moment laid its points out in 149
    // px. The settle loop saw every footer at 149, as it was, and the view widened before the capture, whose probe only
    // read: the capture kept 149-wide points stretched over 671 px (`graphs`: width 671, points 149, viewBox 149 x 30),
    // a line a px or two off Vitro's, until HA's next minute's redraw, which a screen never waits for.
    const NARROW = [[0, 60], [67, 40], [149, 50]];
    await page.evaluate((c) => { const b = window.gwBase(); b.coordinates = c; b._size = { width: 149, height: 30 }; b._displayCoordinates = c; b.requestUpdate(); }, NARROW);
    let r = await probe(page, { freeze: true });
    assert.equal(r.graphsReset, 1);
    assert.deepEqual(r.graphs.map((g) => [g.width, g.points, g.was, g.now, g.reset, g.recomputed]), [[670, 149, [149, 30], [670, 134], true, true]]);
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 134], svgH: 134, same: true });
    assert.deepEqual(await page.evaluate(() => window.gwBase().coordinates), await page.evaluate(() => window.gwPointsFor(670)));
    assert.equal(await page.evaluate(() => window.gwBase().shadowRoot.querySelector('svg').style.display), '');
    // The next capture's probe finds nothing to do.
    r = await probe(page, { freeze: true });
    assert.equal(r.graphsReset, 0);
    assert.deepEqual(r.graphs.map((g) => [g.points, g.reset, g.recomputed]), [[670, false, undefined]]);
  } finally {
    await browser.close();
  }
});

test('graph footer: one still loading, or not on the page, is not touched and counts as pending', { skip }, async () => {
  const { browser, page } = await open();
  try {
    await page.evaluate(() => { const b = window.gwBase(); b._size = { width: 670, height: 136 }; b.loading = true; b.requestUpdate(); });
    let r = await probe(page, {});
    assert.equal(r.graphsReset, 0);
    assert.equal(r.graphsPending, 1);
    assert.deepEqual(await page.evaluate(() => window.gwState()), { size: [670, 136], svgH: 136, same: true });
    // Hidden (a card on a view that isn't shown): no width to measure, nothing to wait for.
    await page.evaluate(() => { document.querySelector('.card').style.display = 'none'; });
    r = await probe(page, {});
    assert.equal(r.graphsReset, 0);
    assert.equal(r.graphsPending, 0);
  } finally {
    await browser.close();
  }
});
