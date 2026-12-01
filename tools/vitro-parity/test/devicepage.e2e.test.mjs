// The device probe's visible text, in headless Chromium on a made-up page: what the reader sees, ellipsis and
// clamped lines included. Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';

test('visible text: ellipsis, clamp and clip as the browser draws them', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{width:120px;overflow:hidden;white-space:nowrap}
      .e{text-overflow:ellipsis}.l{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;white-space:normal}</style>
      <masonry-layout><hui-card id="a"><div><div class="c e">Hallway Ceiling Light Ring</div><div class="c">Hallway Ceiling Light Ring</div>
      <div class="c l">one two three four five six seven eight nine ten eleven twelve</div><div>Short</div>
      <div class="c e" style="width:9px;padding-right:4px">Rumpus Room</div></div></hui-card></masonry-layout>`);
    // A view the probe recognizes: lib/slots.mjs looks for its views by name.
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.slots.length, 1);
    // No HA view drawn: a page still loading, as far as the run can tell.
    assert.equal(r.loaded, false);
    const [ell, clip, clamp, short, narrow] = r.texts;
    assert.match(ell.visible, /^Hallway Ceil.*…$/);
    assert.equal(ell.ellipsized, true);
    assert.equal(ell.lines, 1);
    // The run's box takes the ellipsis in, as Vitro's dump does: it ends where the ellipsis does, at most the
    // container's edge (120 px), and past the last character kept.
    const kept = await page.evaluate(() => {
      const n = document.querySelector('.c.e').firstChild;
      const r = document.createRange();
      const t = n.textContent;
      let right = 0;
      for (let i = 0; i < t.length; i++) { r.setStart(n, i); r.setEnd(n, i + 1); const b = r.getBoundingClientRect(); if (b.right <= 120 && t[i] !== ' ') right = Math.max(right, b.right); }
      return right;
    });
    assert.ok(ell.box.x + ell.box.w > kept + 4, `box ends at ${ell.box.x + ell.box.w}, last kept character at ${kept}`);
    assert.ok(ell.box.x + ell.box.w <= 120.5, `box ends at ${ell.box.x + ell.box.w}`);
    assert.ok(!clip.visible.includes('…') && clip.visible.length < clip.text.length, clip.visible);
    assert.equal(clamp.lines, 2);
    assert.ok(clamp.visible.endsWith('…'), clamp.visible);
    assert.equal(short.visible, 'Short');
    assert.equal(short.ellipsized, false);
    // No room for one letter before the "…": GeckoView draws the letters clipped at the padding box, no ellipsis.
    assert.ok(!narrow.visible.includes('…') && narrow.visible.startsWith('R'), narrow.visible);
    assert.equal(narrow.ellipsized, false);
  } finally {
    await browser.close();
  }
});

test("loaded: HA's view drawn, with or without cards", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    const probe = `(${probeSource(topLevelViewCards)})({})`;
    await page.setContent('<home-assistant></home-assistant>');
    assert.equal((await page.evaluate(probe)).loaded, false);
    // A masonry view that has rendered (its shadow root) and shows no card: loaded, no slots.
    await page.evaluate(() => {
      const view = document.createElement('hui-view');
      view.appendChild(document.createElement('hui-masonry-view')).attachShadow({ mode: 'open' });
      document.querySelector('home-assistant').attachShadow({ mode: 'open' }).appendChild(view);
    });
    const r = await page.evaluate(probe);
    assert.equal(r.loaded, true);
    assert.equal(r.slots.length, 0);
    // A custom view's layout (layout-card's) under hui-view counts too.
    await page.setContent('<hui-view><grid-layout></grid-layout></hui-view>');
    await page.evaluate(() => document.querySelector('grid-layout').attachShadow({ mode: 'open' }));
    assert.equal((await page.evaluate(probe)).loaded, true);
  } finally {
    await browser.close();
  }
});
