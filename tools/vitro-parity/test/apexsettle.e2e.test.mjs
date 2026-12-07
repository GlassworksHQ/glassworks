// The device probe's apexcharts check (lib/devicepage.mjs, apexSettle), in headless Chromium on a made-up page: a
// stand-in `apexcharts-card` that holds its chart as apexcharts-card 2.2.3 does (`_apexChart`), a chart whose svg width
// (`w.globals.svgWidth`) is what apexcharts 5 measured in its element (`el`: the element's clientWidth, less its padding,
// for a width of '100%') when it last drew, and apexcharts' own resize path (`_windowResize`: a redraw 150 ms later, at
// the element's width then). Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const PAGE = `<style>body{margin:0}.card{box-sizing:border-box;width:498px;border:1px solid #888}</style>
<div class="card"><apexcharts-card></apexcharts-card></div>
<script>
  customElements.define('apexcharts-card', class extends HTMLElement {
    constructor() {
      super();
      this.attachShadow({ mode: 'open' }).innerHTML = '<div id="graph"></div>';
      const el = this.shadowRoot.querySelector('#graph');
      const chart = {
        el, resizes: 0,
        w: { config: { chart: { width: '100%', redrawOnParentResize: true } }, globals: { svgWidth: el.clientWidth || 496, animationEnded: true } },
        // apexcharts 5's _windowResize: a debounced redraw at the element's width then.
        _windowResize() { clearTimeout(this.timer); this.timer = setTimeout(() => { this.resizes++; this.w.globals.svgWidth = this.el.clientWidth; }, 150); },
      };
      this._apexChart = chart;
    }
  });
</script>`;

async function open() {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  const page = await browser.newPage({ viewport: { width: 700, height: 300 } });
  await page.setContent(PAGE);
  // The chart's own width once the card is laid out: 496 (498 less the card's 2 px of border).
  await page.evaluate(() => { const c = document.querySelector('apexcharts-card')._apexChart; c.w.globals.svgWidth = c.el.clientWidth; });
  return { browser, page };
}
const probe = (page, opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
const chart = (page) => page.evaluate(() => { const c = document.querySelector('apexcharts-card')._apexChart; return { svgWidth: c.w.globals.svgWidth, resizes: c.resizes }; });
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

test('apexcharts: a chart drawn at its element\'s width is left alone', { skip }, async () => {
  const { browser, page } = await open();
  try {
    const r = await probe(page, {});
    assert.equal(r.chartsPending, 0);
    assert.deepEqual(r.apexcharts.map((a) => [a.width, a.drawn, a.resized]), [[496, 496, false]]);
    await wait(300);
    assert.deepEqual(await chart(page), { svgWidth: 496, resizes: 0 });
  } finally {
    await browser.close();
  }
});

test('apexcharts: a chart drawn for another width is redrawn by its own resize path, and the screen waits for it', { skip }, async () => {
  const { browser, page } = await open();
  try {
    // The device run's x-census-apexcharts-card-donut-title at 498 px (CI runs 47600060702, 47620370192, 47624490255):
    // the donut drew while HA's sections view was one 150 px column (its svg 300 wide), and apexcharts dropped the
    // resize when the section widened (it redraws on its parent's resize only once its opening animation has ended).
    await page.evaluate(() => { const c = document.querySelector('apexcharts-card')._apexChart; c.w.globals.svgWidth = 300; c.w.globals.animationEnded = false; });
    let r = await probe(page, {});
    assert.equal(r.chartsPending, 1);
    assert.deepEqual(r.apexcharts.map((a) => [a.width, a.drawn, a.resized]), [[496, 300, true]]);
    // A probe while the redraw is on its way asks for no second one.
    r = await probe(page, {});
    assert.equal(r.chartsPending, 1);
    await wait(300);
    assert.deepEqual(await chart(page), { svgWidth: 496, resizes: 1 });
    r = await probe(page, {});
    assert.equal(r.chartsPending, 0);
    assert.deepEqual(r.apexcharts.map((a) => [a.width, a.drawn, a.resized]), [[496, 496, false]]);
  } finally {
    await browser.close();
  }
});

test('apexcharts: a capture redraws one too (the section widened after the settle loop), and a chart of a fixed width is left alone', { skip }, async () => {
  const { browser, page } = await open();
  try {
    await page.evaluate(() => { const c = document.querySelector('apexcharts-card')._apexChart; c.w.globals.svgWidth = 300; });
    let r = await probe(page, { freeze: true });
    assert.deepEqual(r.apexcharts.map((a) => [a.drawn, a.resized]), [[300, true]]);
    await wait(300);
    assert.deepEqual(await chart(page), { svgWidth: 496, resizes: 1 });
    // A chart whose config gives it a width of its own isn't sized by its element.
    await page.evaluate(() => { const c = document.querySelector('apexcharts-card')._apexChart; c.w.config.chart.width = 300; c.w.globals.svgWidth = 300; });
    r = await probe(page, {});
    assert.equal(r.chartsPending, 0);
    assert.deepEqual(r.apexcharts.map((a) => [a.drawn, a.resized]), [[300, false]]);
    await wait(300);
    assert.equal((await chart(page)).resizes, 1);
  } finally {
    await browser.close();
  }
});
