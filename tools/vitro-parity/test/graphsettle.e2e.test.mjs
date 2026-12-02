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
  customElements.define('hui-graph-header-footer', class extends HTMLElement {
    constructor() { super(); this.attachShadow({ mode: 'open' }).appendChild(document.createElement('hui-graph-base')); }
  });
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
