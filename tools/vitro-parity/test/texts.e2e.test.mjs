// The capture's text reader (lib/texts.mjs, slotTexts), in headless Chromium on a made-up page: two tiles side by
// side, 188 px wide and 8 px apart, as the tablet's sections home lays them out. A text HA cuts measures its whole
// range, past the card that cuts it, and must count only in the slot it shows in. Needs Chromium, so it runs only with
// GW_VITRO_TEXTS_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { slotTexts } from '../lib/texts.mjs';

const run = process.env.GW_VITRO_TEXTS_E2E === '1';
const skip = !run && 'GW_VITRO_TEXTS_E2E=1 runs it';

// A tile's name as HA's hui-tile-card cuts it (frontend 20261125.1: `.primary` in ha-tile-info is nowrap, hidden and
// ellipsized): from x 56 to the card's 10 px padding. `cut` off: the same text, overflowing visibly.
const tile = (x, name, cut = true) => `<ha-card style="position:absolute;left:${x}px;top:0;width:188px;height:56px;overflow:hidden;box-sizing:border-box">
  <div style="position:absolute;left:56px;right:10px;top:12px;font:500 14px sans-serif;white-space:nowrap;${cut ? 'overflow:hidden;text-overflow:ellipsis' : ''}">${name}</div></ha-card>`;
const LONG = 'Living Room Temperature Sensor Long Name';

async function texts(html, slots) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 500, height: 200 } });
    await page.setContent(`<style>body{margin:0}</style>${html}`);
    const out = [];
    for (const s of slots) out.push(await page.evaluate(slotTexts, s));
    return out;
  } finally {
    await browser.close();
  }
}

const A = { x: 0, y: 0, w: 188, h: 56 };
const B = { x: 196, y: 0, w: 188, h: 56 };

test('texts: a name its tile cuts counts in its own slot only, though its range runs into the next tile', { skip }, async () => {
  const [a, b] = await texts(tile(0, LONG) + tile(196, 'Fan'), [A, B]);
  const name = a.find((t) => t.text === LONG);
  assert.ok(name, 'the first tile has its name');
  assert.equal(name.clipped, true);
  // Its range is the whole text: past the tile's right edge and into the next tile's slot.
  assert.ok(name.x + name.w > B.x - A.x, `range ends at ${name.x + name.w}`);
  assert.deepEqual(b.map((t) => t.text), ['Fan']);
});

test('texts: a text that overflows visibly shows in the next slot too, and is kept there', { skip }, async () => {
  // No ancestor clips it (a tile without overflow: hidden): the text shows over the next tile, so both slots have it.
  const html = tile(0, LONG, false).replace('overflow:hidden;box-sizing', 'box-sizing') + tile(196, 'Fan');
  const [a, b] = await texts(html, [A, B]);
  assert.equal(a.find((t) => t.text === LONG)?.clipped, false);
  assert.deepEqual(b.map((t) => t.text).sort(), ['Fan', LONG].sort());
});

test('texts: a centered text its own card cuts on both sides stays its card', { skip }, async () => {
  // The clock card's date: centered in its card and wider than it, cut by the card on both sides.
  const html = `<ha-card style="position:absolute;left:100px;top:0;width:150px;height:56px;overflow:hidden">
    <div style="position:absolute;left:0;right:0;top:12px;display:flex;justify-content:center;font:14px sans-serif;white-space:nowrap">${LONG}</div></ha-card>`;
  const [c] = await texts(html, [{ x: 100, y: 0, w: 150, h: 56 }]);
  const date = c.find((t) => t.text === LONG);
  assert.ok(date, 'the card has its text');
  assert.ok(date.x < 0, `starts left of the card at ${date.x}`);
  assert.equal(date.clipped, true);
});

test('texts: an input box shows its value as text, before the unit HA draws after it (#1814)', { skip }, async () => {
  // A number row's box as HA's text field draws it: the value right-aligned in the box, the unit its own element after
  // it. A switch's checkbox, a slider and an empty box show no value text.
  const html = `<ha-card style="position:absolute;left:0;top:0;width:300px;height:56px">
    <div style="position:absolute;left:16px;top:8px;display:flex;align-items:center;font:14px sans-serif">
      <input type="number" value="16.5" style="width:80px;padding:0 4px;border:0;text-align:right;font:14px sans-serif">
      <span>°C</span>
      <input type="checkbox" checked><input type="range" value="40"><input type="text" placeholder="Name"><input type="hidden" value="secret">
    </div></ha-card>`;
  const [c] = await texts(html, [{ x: 0, y: 0, w: 300, h: 56 }]);
  assert.deepEqual(c.map((t) => t.text), ['16.5', '°C']);
  const value = c[0];
  assert.equal(value.clipped, false);
  assert.equal(value.size, 14);
  // Right-aligned: it ends at the box's content edge (16 + 80 - 4 px of padding).
  assert.ok(Math.abs(value.x + value.w - 92) < 0.5, `ends at ${value.x + value.w}`);
  assert.ok(value.w > 20 && value.w < 40, `width ${value.w}`);
});

test('texts: a timer field shows its zero-padded value, and a value wider than its box is cut', { skip }, async () => {
  const html = `<ha-card style="position:absolute;left:0;top:0;width:300px;height:56px">
    <input value="00" style="position:absolute;left:10px;top:10px;width:40px;border:0;padding:0;font:16px sans-serif">
    <input value="A long value its box cuts" style="position:absolute;left:100px;top:10px;width:40px;border:0;padding:0;font:16px sans-serif">
    </ha-card>`;
  const [c] = await texts(html, [{ x: 0, y: 0, w: 300, h: 56 }]);
  assert.deepEqual(c.map((t) => [t.text, t.clipped]), [['00', false], ['A long value its box cuts', true]]);
  assert.equal(c[0].x, 10);
});
