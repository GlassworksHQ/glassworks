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
      <div class="c l">one two three four five six seven eight nine ten eleven twelve</div><div>Short</div></div></hui-card></masonry-layout>`);
    // A view the probe recognizes: lib/slots.mjs looks for its views by name.
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.slots.length, 1);
    const [ell, clip, clamp, short] = r.texts;
    assert.match(ell.visible, /^Hallway Ceil.*…$/);
    assert.equal(ell.ellipsized, true);
    assert.equal(ell.lines, 1);
    assert.ok(!clip.visible.includes('…') && clip.visible.length < clip.text.length, clip.visible);
    assert.equal(clamp.lines, 2);
    assert.ok(clamp.visible.endsWith('…'), clamp.visible);
    assert.equal(short.visible, 'Short');
    assert.equal(short.ellipsized, false);
  } finally {
    await browser.close();
  }
});
