// The capture's text reader (lib/texts.mjs, slotTexts), in headless Chromium on a made-up page: two tiles side by
// side, 188 px wide and 8 px apart, as the tablet's sections home lays them out. A text HA cuts measures its whole
// range, past the card that cuts it, and must count only in the slot it shows in. Needs Chromium, so it runs only with
// GW_VITRO_TEXTS_E2E=1 (CI's engine-vitro-parity shard runs it after installing Chromium).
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

// [also]: a function evaluated in the same page after the slots, its result last.
async function texts(html, slots, also) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 500, height: 200 } });
    await page.setContent(`<style>body{margin:0}</style>${html}`);
    const out = [];
    for (const s of slots) out.push(await page.evaluate(slotTexts, s));
    if (also) out.push(await page.evaluate(also));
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

test("texts: a one-line name an ellipsis cuts records where (#3013)", { skip }, async () => {
  // Chromium lays an ellipsized line out whole and again cut where the ellipsis takes over, as it does a clamped one:
  // the glyphs left showing have a box in both. `cut` is after the last of them, in the collapsed text.
  // Where it should cut, from the line as this Chromium lays it out, whatever its fonts: after the last character whose
  // right edge, in the whole line, leaves room before the box's content edge for the "…" in the same font. Never after a
  // space: one left before the "…" draws nothing, and Chromium gives it no box of its own there. (The capture's fonts
  // cut after "Living Room Te", 14; CI's runner after "Living Room Tem", 15.)
  const fits = () => {
    const div = document.querySelector('ha-card > div');
    const n = div.firstChild;
    const s = getComputedStyle(div);
    const edge = div.getBoundingClientRect().right - parseFloat(s.borderRightWidth) - parseFloat(s.paddingRight);
    const probe = document.createElement('span');
    probe.style.cssText = `position:absolute;visibility:hidden;white-space:pre;font:${s.font}`;
    probe.textContent = '\u2026';
    document.body.append(probe);
    const ellipsis = probe.getBoundingClientRect().width;
    probe.remove();
    const one = document.createRange();
    let k = 0;
    for (let i = 0; i < n.length; i++) {
      one.setStart(n, i); one.setEnd(n, i + 1);
      const right = Math.max(...[...one.getClientRects()].map((b) => b.right));
      if (right <= edge - ellipsis + 0.01 && /\S/.test(n.data[i])) k = i + 1;
    }
    return k;
  };
  const [a, expected] = await texts(tile(0, LONG), [A], fits);
  const name = a.find((t) => t.text === LONG);
  assert.equal(name.clipped, true);
  assert.ok(expected > 0 && expected < LONG.length, `the setup: the "…" cuts the name, after ${expected}`);
  assert.equal(name.cut, expected, `cut after “${LONG.slice(0, name.cut)}”, expected after “${LONG.slice(0, expected)}”`);
  assert.equal(name.breaks, undefined);
  // Cut bare, with no ellipsis, a name records none.
  const [b] = await texts(tile(0, LONG).replace('text-overflow:ellipsis', 'text-overflow:clip'), [A]);
  const bare = b.find((t) => t.text === LONG);
  assert.equal(bare.clipped, true);
  assert.equal(bare.cut, undefined);
});

test('texts: a word wider than a line that may wrap records its ellipsis too (#3013)', { skip }, async () => {
  // A state badge's title: `overflow: hidden; text-overflow: ellipsis` and no `nowrap`. Its one word can't break.
  const title = (words) => `<ha-card style="position:absolute;left:0;top:0;width:188px;height:56px"><div style="position:absolute;left:10px;top:12px;width:60px;font:500 14px sans-serif;overflow:hidden;text-overflow:ellipsis">${words}</div></ha-card>`;
  const [[word]] = await texts(title('Temperatures'), [A]);
  assert.equal(word.clipped, true);
  assert.ok(word.cut > 0 && word.cut < 12, `cut ${word.cut}`);
  const [[fits]] = await texts(title('Door'), [A]);
  assert.deepEqual([fits.clipped, Object.hasOwn(fits, 'cut')], [false, false]);
});

test('texts: a name whose own element overflows visibly records no cut, though it asks for an ellipsis (#3013)', { skip }, async () => {
  // `text-overflow: ellipsis` with `overflow: visible`: the card clips the name, but Chromium draws no ellipsis, as
  // text-overflow isn't inherited by the card that clips. Nothing records where an ellipsis takes over.
  const [a] = await texts(tile(0, LONG).replace('overflow:hidden;text-overflow:ellipsis', 'text-overflow:ellipsis'), [A]);
  const name = a.find((t) => t.text === LONG);
  assert.equal(name.clipped, true);
  assert.equal(name.cut, undefined);
});

test('texts: a name in a block or flex box inside the ellipsized element records no cut (#3013)', { skip }, async () => {
  // `text-overflow` applies to the clipping block's own lines: a block inside it, or the anonymous item of a flex
  // container, lays the name out in lines of its own, which Chromium cuts bare.
  const nested = tile(0, `<div style="width:400px">${LONG}</div>`);
  const flex = tile(0, LONG).replace('overflow:hidden;text-overflow:ellipsis', 'display:flex;overflow:hidden;text-overflow:ellipsis');
  // An inline span is on the block's own lines, so the ellipsis cuts it.
  const span = tile(0, `<span>${LONG}</span>`);
  const read = async (html) => (await texts(html, [A]))[0].find((t) => t.text === LONG);
  const a = await read(nested), b = await read(flex), c = await read(span);
  assert.equal(a.clipped, true);
  assert.equal(a.cut, undefined);
  assert.equal(b.clipped, true);
  assert.equal(b.cut, undefined);
  assert.ok(Number.isInteger(c.cut) && c.cut > 0, `span cut ${c.cut}`);
});

test('texts: an element that overflows visibly never clips, though it asks for an ellipsis (#3173)', { skip }, async () => {
  // The name runs past a 100 px element with `overflow: visible; text-overflow: ellipsis`, which clips nothing in
  // Chromium, and fits the 400 px card around it, which hides its overflow: HA shows it whole, so it isn't clipped.
  const card = (inner) => `<ha-card style="position:absolute;left:0;top:0;width:400px;height:56px;overflow:hidden;box-sizing:border-box">
    <div style="position:absolute;left:10px;top:12px;width:${inner}px;font:500 14px sans-serif;white-space:nowrap;text-overflow:ellipsis">${NAME}</div></ha-card>`;
  const NAME = 'Living Room Temperature';
  const slot = { x: 0, y: 0, w: 400, h: 56 };
  const [fits] = await texts(card(100), [slot]);
  const name = fits.find((t) => t.text === NAME);
  assert.ok(name.w > 100 && name.w < 380, `the setup: the name runs past the element and fits the card (${name.w} px)`);
  assert.equal(name.clipped, false);
  assert.equal(name.cut, undefined);
  // The card that hides its overflow still cuts a name wider than it, past the element.
  const [cut] = await texts(card(100).replace(NAME, LONG).replace('width:400px', 'width:200px'), [slot]);
  assert.equal(cut.find((t) => t.text === LONG).clipped, true);
});

test('texts: a popover in the top layer shows past the pane it sits in, whole (#1736)', { skip }, async () => {
  // HA's add-target picker: a popover opened from a narrow pane that hides its overflow, drawn wider than the pane.
  const html = `<div style="position:absolute;left:0;top:0;width:120px;height:200px;overflow:hidden">
    <div id="pop" popover="manual" style="position:fixed;inset:auto;left:0;top:0;width:300px;height:40px;margin:0;padding:0;border:0">
      <span style="position:absolute;left:250px;top:10px;font:12px sans-serif;white-space:nowrap">Light</span></div></div>
    <script>document.getElementById('pop').showPopover()</script>`;
  const [a] = await texts(html, [{ x: 0, y: 0, w: 500, h: 200 }]);
  const light = a.find((t) => t.text === 'Light');
  assert.ok(light, "the popover's text shows");
  assert.equal(light.clipped, false);
});

test("texts: a popover that doesn't clip its overflow still isn't cut by the pane it sits in (#1980)", { skip }, async () => {
  // As above, but the popover lets its overflow show: the walk ends at it all the same.
  const html = `<div style="position:absolute;left:0;top:0;width:120px;height:200px;overflow:hidden">
    <div id="pop" popover="manual" style="position:fixed;inset:auto;left:0;top:0;width:300px;height:40px;margin:0;padding:0;border:0;overflow:visible">
      <span style="position:absolute;left:250px;top:10px;font:12px sans-serif;white-space:nowrap">Light</span></div></div>
    <script>document.getElementById('pop').showPopover()</script>`;
  const [a] = await texts(html, [{ x: 0, y: 0, w: 500, h: 200 }]);
  const light = a.find((t) => t.text === 'Light');
  assert.ok(light, "the popover's text shows");
  assert.equal(light.clipped, false);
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

// Each run with the red ink the page drew in its row band: [left, right] in CSS px, or null. The screenshot goes back
// into the page as an image, whose canvas gives the pixels (no PNG decoder needed).
async function inked(html, slot, rows) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 500, height: 200 } });
    await page.setContent(`<style>body{margin:0;background:#000}</style>${html}`);
    const runs = await page.evaluate(slotTexts, slot);
    const png = (await page.screenshot()).toString('base64');
    const ink = await page.evaluate(async ({ png, rows }) => {
      const img = new Image();
      img.src = `data:image/png;base64,${png}`;
      await img.decode();
      const c = document.createElement('canvas');
      c.width = img.width; c.height = img.height;
      const g = c.getContext('2d');
      g.drawImage(img, 0, 0);
      const d = g.getImageData(0, 0, c.width, c.height).data;
      return rows.map(([y0, y1]) => {
        let l = null, r = null;
        for (let y = y0; y < y1; y++) for (let x = 0; x < c.width; x++) {
          const i = (y * c.width + x) * 4;
          if (d[i] > 120 && d[i + 1] < 60 && d[i + 2] < 60) { l = l === null ? x : Math.min(l, x); r = r === null ? x + 1 : Math.max(r, x + 1); }
        }
        return l === null ? null : [l, r];
      });
    }, { png, rows });
    return { runs, ink };
  } finally {
    await browser.close();
  }
}

// HA's number boxes: the value right-aligned, Chromium's spin button (15 px) at the box's end, inside its padding.
const box = (top, type, align, value, extra = '') =>
  `<input type="${type}" value="${value}" style="position:absolute;left:20px;top:${top}px;width:100px;height:24px;padding:0 4px;border:0;text-align:${align};font:16px sans-serif;color:#f00;background:#000;${extra}">`;

test('texts: an input box shows its value as text, where the page draws it (#1814)', { skip }, async () => {
  const html = `<style>.nospin::-webkit-inner-spin-button{-webkit-appearance:none;margin:0}</style>
    ${box(0, 'number', 'right', '86.5')}${box(40, 'number', 'right', '24.5', '" class="nospin')}
    ${box(80, 'text', 'center', '30')}${box(120, 'text', 'left', '00')}`;
  const { runs, ink } = await inked(html, { x: 0, y: 0, w: 500, h: 200 }, [[0, 24], [40, 64], [80, 104], [120, 144]]);
  assert.deepEqual(runs.map((t) => t.text), ['86.5', '24.5', '30', '00']);
  for (const [i, t] of runs.entries()) {
    const [l, r] = ink[i];
    // Ink sits inside the advance by a glyph's side bearings: about a pixel each side (no "1", whose bearing is wider).
    assert.ok(Math.abs(t.x - l) <= 2 && Math.abs(t.x + t.w - r) <= 2, `${t.text}: recorded ${t.x}–${t.x + t.w}, drawn ${l}–${r}`);
    assert.equal(t.clipped, false);
    assert.equal(t.size, 16);
  }
  // The spin button takes the end of the first box: its value ends well before the padding edge (116).
  assert.ok(runs[0].x + runs[0].w < 106, `ends at ${runs[0].x + runs[0].w}`);
});

test('texts: a box with no value, a transparent one and a non-text input show no text; the unit after a box is its own run', { skip }, async () => {
  const html = `<ha-card style="position:absolute;left:0;top:0;width:400px;height:56px">
    <div style="position:absolute;left:16px;top:8px;display:flex;align-items:center;font:14px sans-serif;color:#fff">
      <input type="number" value="16.5" style="width:80px;border:0;text-align:right;font:14px sans-serif">
      <span>°C</span>
      <input type="checkbox" checked><input type="range" value="40"><input type="text" placeholder="Name"><input type="hidden" value="secret">
      <input type="password" value="hunter2"><input value="hidden" style="color:transparent"><input value="filled" style="-webkit-text-fill-color:transparent">
    </div></ha-card>`;
  const [c] = await texts(html, [{ x: 0, y: 0, w: 400, h: 56 }]);
  assert.deepEqual(c.map((t) => t.text), ['16.5', '°C']);
});

test('texts: a value wider than its box is cut', { skip }, async () => {
  const html = `<ha-card style="position:absolute;left:0;top:0;width:300px;height:56px">
    <input value="A long value its box cuts" style="position:absolute;left:100px;top:10px;width:40px;border:0;padding:0;font:16px sans-serif">
    </ha-card>`;
  const [c] = await texts(html, [{ x: 0, y: 0, w: 300, h: 56 }]);
  assert.deepEqual(c.map((t) => [t.text, t.clipped, t.x]), [['A long value its box cuts', true, 100]]);
});

test('texts: a box with a text-transform is measured as it draws, and keeps its own text and transform', { skip }, async () => {
  // "wwww" drawn as "WWWW" is far wider: the recorded box must be the drawn one.
  const html = box(0, 'text', 'left', 'wwww', 'text-transform:uppercase;');
  const { runs, ink } = await inked(html, { x: 0, y: 0, w: 500, h: 200 }, [[0, 24]]);
  assert.deepEqual(runs.map((t) => [t.text, t.transform]), [['wwww', 'uppercase']]);
  const [l, r] = ink[0];
  assert.ok(Math.abs(runs[0].x - l) <= 2 && Math.abs(runs[0].x + runs[0].w - r) <= 2, `recorded ${runs[0].x}–${runs[0].x + runs[0].w}, drawn ${l}–${r}`);
});

test('texts: a value an ancestor cuts is clipped, though it fits its own box', { skip }, async () => {
  // A 100 px box in a 40 px wrapper that hides its overflow: the value starts inside the wrapper and runs past it.
  const html = `<div style="position:absolute;left:20px;top:0;width:40px;height:30px;overflow:hidden">
    <input value="Kitchen" style="width:100px;border:0;padding:0;font:16px sans-serif"></div>`;
  const [c] = await texts(html, [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.deepEqual(c.map((t) => [t.text, t.clipped]), [['Kitchen', true]]);
});

// #2589: where HA breaks a wrapped text into lines, so the host can tell a different break or line count from a match.
// A monospace text at a width of 10 characters: "alpha beta" fills the first line, "gamma" the second, "delta" the third.
const wrapped = (text, chars = 10, lineHeight = 'normal') =>
  `<div style="position:absolute;left:0;top:0;width:${chars}ch;font:16px monospace;line-height:${lineHeight};white-space:normal">${text}</div>`;

test('texts: a text that wraps records where each later line starts, in its whitespace-collapsed text', { skip }, async () => {
  const [c] = await texts(wrapped('alpha beta gamma delta'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.deepEqual(c.map((t) => [t.text, t.breaks]), [['alpha beta gamma delta', [11, 17]]]);
});

test('texts: line starts count in the collapsed text, not the source with its runs of spaces and newlines', { skip }, async () => {
  // Two newlines where white-space collapses them start no blank line: one space, one line start.
  const [c] = await texts(wrapped('  alpha   beta\n\n gamma  delta '), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.deepEqual(c.map((t) => [t.text, t.breaks]), [['alpha beta gamma delta', [11, 17]]]);
});

test('texts: a text on one line records no breaks and no line height', { skip }, async () => {
  const [c] = await texts(wrapped('alpha beta', 30), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.deepEqual(c.map((t) => [t.text, Object.hasOwn(t, 'breaks'), Object.hasOwn(t, 'lh')]), [['alpha beta', false, false]]);
});

test('texts: a text that wraps records its own line height, so the host counts its lines without Vitro\'s', { skip }, async () => {
  const [[at24]] = await texts(wrapped('alpha beta gamma delta', 10, '24px'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.equal(at24.lh, 24);
  // A unitless line height resolves to px.
  const [[at15]] = await texts(wrapped('alpha beta gamma delta', 10, '1.5'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.equal(at15.lh, 24);
  // `normal` is the font's own: the distance between its lines, which their glyphs show, and the range's height is
  // one line's glyphs plus that for each line after.
  const [[normal]] = await texts(wrapped('alpha beta gamma delta'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.ok(normal.lh > 16 && normal.lh < 24, `lh ${normal.lh}`);
  const [[one]] = await texts(wrapped('alpha beta', 30), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.ok(Math.abs(normal.h - (one.h + 2 * normal.lh)) < 0.5, `h ${normal.h}, one line ${one.h}, lh ${normal.lh}`);
});

test('texts: a line made taller by a larger inline leaves the line height a wrapped text records as its own', { skip }, async () => {
  const big = (c, lh = 'normal') => `<span style="font-size:32px;line-height:${lh}">${c}</span>`;
  const run = async (html, text) => (await texts(html, [{ x: 0, y: 0, w: 500, h: 400 }]))[0].find((t) => t.text === text);
  // A 20 px line height: a larger letter (40 px lines) before the run makes its first line taller, and its only two
  // lines further apart than 20 px. It records the 20 px it is set to.
  const set = await run(wrapped(`${big('X', '40px')}alpha beta gamma`, 10, '20px'), 'alpha beta gamma');
  const [[even]] = await texts(wrapped('alpha beta gamma', 10, '20px'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.equal(set.breaks.length, 1, 'the setup: two lines');
  assert.equal(even.breaks.length, 1, 'the setup: two lines without the letter');
  assert.ok(set.h > even.h + 1, `the setup: its lines are further apart than 20 px (h ${set.h}, ${even.h} without the letter)`);
  assert.equal(set.lh, 20);
  // `normal`: larger letters on its first and last lines. It records the spacing of its own lines between them, as a
  // run without them does.
  const [[plain]] = await texts(wrapped('alpha beta gamma delta'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  const mixed = await run(wrapped(`${big('X')}alpha beta gamma delta epsilon${big('Y')}`), 'alpha beta gamma delta epsilon');
  assert.equal(mixed.breaks.length, 3, 'the setup: four lines');
  const [[one]] = await texts(wrapped('alpha beta', 30), [{ x: 0, y: 0, w: 500, h: 200 }]);
  assert.ok(mixed.h > one.h + 3 * plain.lh + 1, `the setup: taller than four even lines (h ${mixed.h})`);
  assert.ok(Math.abs(mixed.lh - plain.lh) < 0.01, `lh ${mixed.lh}, plain ${plain.lh}`);
});

test('texts: a blank line white-space keeps is a line of its own in the line starts', { skip }, async () => {
  // HA's pre-line or pre-wrap text "alpha", a blank line, "beta": three lines, the third starting at "beta" after a
  // line with no glyph on it. Vitro's layout starts a line at each, so the record does too: the same offset twice.
  const [[plain]] = await texts(wrapped('alpha beta gamma delta'), [{ x: 0, y: 0, w: 500, h: 200 }]);
  for (const ws of ['pre-line', 'pre-wrap']) {
    const html = `<div style="position:absolute;left:0;top:0;width:30ch;font:16px monospace;white-space:${ws}">alpha\n\nbeta</div>`;
    const [[t]] = await texts(html, [{ x: 0, y: 0, w: 500, h: 200 }]);
    assert.deepEqual([t.text, t.breaks], ['alpha beta', [6, 6]], ws);
    // Its line height is one line's, not the two its glyphs are apart.
    assert.ok(Math.abs(t.lh - plain.lh) < 0.01, `${ws}: lh ${t.lh}, plain ${plain.lh}`);
  }
});

test('texts: lines closer than their glyphs are tall still record where each starts', { skip }, async () => {
  // A 4 px line height under 16 px glyphs: the lines overlap, each still its own. A 24 px control breaks the same.
  for (const lh of ['4px', '24px']) {
    const [[t]] = await texts(wrapped('alpha beta gamma delta', 10, lh), [{ x: 0, y: 0, w: 500, h: 200 }]);
    assert.deepEqual([t.breaks, t.lh], [[11, 17], parseFloat(lh)], lh);
  }
});


// #2987: a text an ancestor cuts vertically (a line clamp, a max-height that hides its overflow) records how many of its
// lines show, so the host compares only those; its range, line starts and line height stay the whole text's, as a text
// cut horizontally keeps its whole width.
const PAGE = [{ x: 0, y: 0, w: 500, h: 200 }];
const clamp = (lines, text = 'alpha beta gamma delta', chars = 10) =>
  `<div style="position:absolute;left:0;top:0;width:${chars}ch;font:16px monospace;display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:${lines};overflow:hidden">${text}</div>`;

test('texts: a line clamp records the lines that show, and keeps the whole range, line starts and line height (#2987)', { skip }, async () => {
  const [[whole]] = await texts(wrapped('alpha beta gamma delta'), PAGE);
  const [[two]] = await texts(clamp(2), PAGE);
  assert.deepEqual([two.text, two.breaks, two.shown, two.clipped], ['alpha beta gamma delta', [11, 17], 2, false]);
  assert.ok(Math.abs(two.h - whole.h) < 0.01, `h ${two.h}, unclamped ${whole.h}`);
  assert.ok(Math.abs(two.lh - whole.lh) < 0.01, `lh ${two.lh}, unclamped ${whole.lh}`);
  // A clamp at as many lines as the text takes hides none: no count.
  const [[three]] = await texts(clamp(3), PAGE);
  assert.deepEqual([three.breaks, Object.hasOwn(three, 'shown')], [[11, 17], false]);
  // A run the clamp hides whole isn't recorded; the one that shows takes one line and hides none of it.
  const [lines] = await texts(clamp(1, 'Now playing<br>Up next', 30), PAGE);
  assert.deepEqual(lines.map((t) => [t.text, Object.hasOwn(t, 'shown')]), [['Now playing', false]]);
});

test('texts: a line shows when more than half a pixel of its glyphs does, below its box or above it (#2987)', { skip }, async () => {
  // Lines 24 px apart. The third line's glyph top and the first line's glyph bottom, from the text laid out whole.
  const [[whole]] = await texts(wrapped('alpha beta gamma delta', 10, '24px'), PAGE);
  const [[one]] = await texts(wrapped('alpha', 10, '24px'), PAGE);
  const third = whole.y + whole.h - one.h;
  const firstBottom = whole.y + one.h;
  // A box of [height] that hides its overflow, the text [shift] px up in it.
  const cut = async (height, shift = 0) => (await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:${height}px;overflow:hidden">
    <div style="position:absolute;left:0;top:${-shift}px;width:10ch;font:16px monospace;line-height:24px">alpha beta gamma delta</div></div>`, PAGE))[0][0];
  // Below: a 0.3 px sliver of the third line shows none of it; a pixel shows it, and then no line is hidden.
  assert.equal((await cut(third + 0.3)).shown, 2, 'a 0.3 px sliver of the third line');
  assert.ok(!Object.hasOwn(await cut(third + 1), 'shown'), 'a pixel of the third line');
  // A max-height through the second line's glyphs shows it, and hides the third.
  assert.equal((await cut(30)).shown, 2, 'the second line cut through');
  // Above: the count is of the lines from the first, hidden ones too, so a 0.3 px sliver of the first line (hidden) and
  // a pixel of it (shown) both count two, with the third hidden below.
  const shift = (sliver) => firstBottom - sliver;
  assert.equal((await cut(third - shift(0.3) - 2, shift(0.3))).shown, 2, 'a 0.3 px sliver of the first line');
  assert.equal((await cut(third - shift(1) - 2, shift(1))).shown, 2, 'a pixel of the first line');
});

test('texts: a text cut from above counts its hidden first lines, and records no count when its last line shows (#2987)', { skip }, async () => {
  // Four lines 24 px apart: "alpha beta", "gamma", "delta", "omega". Line i's glyphs from the text laid out whole.
  const text = 'alpha beta gamma delta omega';
  const [[whole]] = await texts(wrapped(text, 10, '24px'), PAGE);
  const [[one]] = await texts(wrapped('alpha', 10, '24px'), PAGE);
  assert.deepEqual(whole.breaks, [11, 17, 23], 'the setup: four lines');
  const top = (i) => whole.y + 24 * i;
  const bottom = (i) => top(i) + one.h;
  // A box of [height] that hides its overflow, the text [shift] px up in it.
  const cut = async (height, shift) => (await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:${height}px;overflow:hidden">
    <div style="position:absolute;left:0;top:${-shift}px;width:10ch;font:16px monospace;line-height:24px">${text}</div></div>`, PAGE))[0][0];
  // Cut from above only, by one line or two: the last line shows, so no count.
  for (const hidden of [1, 2]) {
    const t = await cut(200, bottom(hidden - 1) - 0.3);
    assert.deepEqual([t.breaks, Object.hasOwn(t, 'shown')], [[11, 17, 23], false], `${hidden} line(s) cut from above`);
  }
  // Two lines cut from above and the last from below: the third of four shows, so three lines count.
  const shift = bottom(1) - 0.3;
  const both = await cut(top(3) - shift - 2, shift);
  assert.deepEqual([both.breaks, both.shown], [[11, 17, 23], 3], 'two from above, one from below');
});

test('texts: a line at a box\'s top edge shows when more than half a pixel of its glyphs does (#2987)', { skip }, async () => {
  // Lines 24 px apart, in a box 3 px tall, shorter than the gap between two lines' glyphs: only the first line's glyph
  // bottom reaches into it, so that line alone decides the count.
  const text = 'alpha beta gamma delta';
  const [[whole]] = await texts(wrapped(text, 10, '24px'), PAGE);
  const [[one]] = await texts(wrapped('alpha', 10, '24px'), PAGE);
  assert.ok(24 - one.h > 4, `the setup: ${24 - one.h} px between two lines' glyphs`);
  // The first line's glyph bottom [into] px below the box's top.
  const cut = async (into) => (await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:3px;overflow:hidden">
    <div style="position:absolute;left:0;top:${into - whole.y - one.h}px;width:10ch;font:16px monospace;line-height:24px">${text}</div></div>`, PAGE))[0][0];
  assert.equal((await cut(1)).shown, 1, 'a pixel of the first line');
  assert.notEqual((await cut(0.3))?.shown, 1, 'a 0.3 px sliver of the first line');
});

test('texts: a box that hides its overflow cuts its text at its padding edge, not across its border (#2987)', { skip }, async () => {
  const text = 'alpha beta gamma delta';
  const [[whole]] = await texts(wrapped(text, 10, '24px'), PAGE);
  const [[one]] = await texts(wrapped('alpha', 10, '24px'), PAGE);
  // Below: the third line's glyphs start a pixel or two under the box's content and run on across its 6 px border.
  const third = whole.y + whole.h - one.h;
  const [[below]] = await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:${Math.floor(third) - 1}px;border-bottom:6px solid;overflow:hidden">
    <div style="width:10ch;font:16px monospace;line-height:24px">${text}</div></div>`, PAGE);
  assert.deepEqual([below.breaks, below.shown], [[11, 17], 2], 'the third line in the bottom border');
  // Above: a one-line text whose glyphs end a pixel above the box's content, inside its 10 px top border, isn't shown.
  const [above] = await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:40px;border-top:10px solid;overflow:hidden">
    <div style="position:absolute;left:0;top:${-1 - one.y - one.h}px;width:10ch;font:16px monospace;line-height:24px">alpha</div></div>`, PAGE);
  assert.deepEqual(above.map((t) => t.text), [], 'a text in the top border');
});

test('texts: a line shows by how much of its glyphs shows, and a wrapped run none of whose glyphs shows isn\'t recorded (#2987)', { skip }, async () => {
  // Lines 24 px apart, in a box [height] px tall 50 px down the page that hides its overflow; the text's first glyph top
  // [at] px above the box's top.
  const text = 'alpha beta gamma delta';
  const [[whole]] = await texts(wrapped(text, 10, '24px'), PAGE);
  const [[one]] = await texts(wrapped('alpha', 10, '24px'), PAGE);
  const cut = async (at, height) => (await texts(`<div style="position:absolute;left:0;top:50px;width:500px;height:${height}px;overflow:hidden">
    <div style="position:absolute;left:0;top:${-(at + whole.y)}px;width:10ch;font:16px monospace;line-height:24px">${text}</div></div>`, PAGE))[0];
  // A band inside the second line's glyphs: 1 px of them shows that line (the third hidden below); 0.25 px shows none.
  const mid = 24 + one.h / 2;
  assert.deepEqual((await cut(mid, 1)).map((t) => [t.text, t.shown]), [[text, 2]], 'a 1 px band');
  assert.deepEqual((await cut(mid, 0.25)).map((t) => t.text), [], 'a 0.25 px band');
  // A box between the first and second lines' glyphs: its range passes the slot, but no glyph shows.
  assert.ok(24 - one.h > 4, `the setup: ${24 - one.h} px between two lines' glyphs`);
  assert.deepEqual((await cut(one.h + 1, 3)).map((t) => t.text), [], 'a box between two rows of glyphs');
});

// #2997: where a line clamp's ellipsis cuts the last line that shows (`cut`, an offset into the collapsed text, after the
// last glyph it leaves showing), so the host can tell an ellipsis a few letters or a word earlier from a match. A
// max-height that hides its overflow draws no ellipsis: its last line that shows ends where the next starts.
const CLAMPED = 'alpha beta gamma delta epsilon zeta eta';

/** How many boxes Chromium gives each UTF-16 unit of the text in [html]'s #t, by index. */
async function boxCounts(html) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 500, height: 200 } });
    await page.setContent(`<style>body{margin:0}</style>${html}`);
    return await page.evaluate(() => {
      const n = document.getElementById('t').firstChild;
      const one = document.createRange();
      return [...n.textContent].map((_, i) => { one.setStart(n, i); one.setEnd(n, i + 1); return [...one.getClientRects()].filter((b) => b.height > 0).length; });
    });
  } finally {
    await browser.close();
  }
}

test("texts: Chromium gives a glyph a line clamp's ellipsis leaves showing two boxes, and one it hides one (#2997)", { skip }, async () => {
  // The capture reads where the ellipsis cuts from this: Chromium lays the clamped line out whole and again cut where
  // the ellipsis takes over, so each glyph left showing has a box in both. Should a Chromium roll change it, `cut` needs
  // another reading: this test says so first.
  const counts = await boxCounts(clamp(2, CLAMPED, 11).replace('<div ', '<div id="t" '));
  // "alpha beta" / "gamma del…": 0–9 on the first line, 11–19 left showing on the second, 20–21 ("ta") under the ellipsis.
  const glyphs = (from, to) => counts.slice(from, to + 1).filter((_, i) => CLAMPED[from + i] !== ' ');
  assert.deepEqual(glyphs(0, 9), Array(9).fill(1), 'the first line');
  assert.deepEqual(glyphs(11, 19), Array(8).fill(2), 'the second line, left showing');
  assert.deepEqual(glyphs(20, 21), [1, 1], 'the second line, under the ellipsis');
});

test('texts: a line clamp records where its ellipsis cuts the last line that shows (#2997)', { skip }, async () => {
  const at = async (chars) => (await texts(clamp(2, CLAMPED, chars), PAGE))[0][0];
  // 11ch: "gamma del…"; 12ch: "gamma delt…": the ellipsis takes a glyph's place. 13ch: "gamma delta…", the line
  // whole and the ellipsis after it.
  const cuts = [];
  for (const chars of [11, 12, 13]) { const t = await at(chars); cuts.push([t.shown, t.cut]); }
  const del = CLAMPED.indexOf('delta');
  assert.deepEqual(cuts, [[2, del + 3], [2, del + 4], [2, del + 5]]);
  // A clamp at as many lines as the text takes cuts none: no count and no cut.
  const [[all]] = await texts(clamp(5, CLAMPED, 11), PAGE);
  assert.deepEqual([Object.hasOwn(all, 'shown'), Object.hasOwn(all, 'cut')], [false, false]);
});

test('texts: a max-height that hides its overflow records the lines that show and no cut (#2997)', { skip }, async () => {
  const [[t]] = await texts(`<div style="position:absolute;left:0;top:0;width:500px;height:30px;overflow:hidden">
    <div style="width:11ch;font:16px monospace;line-height:24px;text-overflow:ellipsis">${CLAMPED}</div></div>`, PAGE);
  assert.deepEqual([t.shown, Object.hasOwn(t, 'cut')], [2, false]);
});

test("texts: a clamp's lines an ancestor hides before its ellipsis record no cut (#2997)", { skip }, async () => {
  // Codacy r4979386606: a three-line clamp inside an ancestor two lines tall that hides its overflow. The second line is
  // the last that shows, but the clamp's ellipsis is on the third: no ellipsis cuts the second, so no cut. The same
  // clamp in an ancestor three lines tall shows its ellipsis line, and records it.
  const html = (lines) => `<div style="position:absolute;left:0;top:0;width:500px;height:${lines * 19}px;overflow:hidden">${clamp(3, CLAMPED, 11)}</div>`;
  const [[two]] = await texts(html(2), PAGE);
  assert.deepEqual([two.shown, Object.hasOwn(two, 'cut')], [2, false], 'two lines of a three-line clamp');
  const [[three]] = await texts(html(3), PAGE);
  assert.equal(three.shown, 3, 'the setup: three lines show');
  assert.ok(Object.hasOwn(three, 'cut'), 'the clamp line shows, with its ellipsis');
});

test('texts: the cut is in UTF-16 units of the collapsed text, as the host reads it, past emoji and a combining mark (#2997)', { skip }, async () => {
  // Two emoji (two units each, one code point) and a combining acute (its own unit) before the ellipsis: a count of code
  // points or of graphemes would come out two or three short.
  const text = '\u{1F600}\u{1F600} be\u0301ta gam\u0301ma delta epsilon zeta eta';
  assert.equal(text.length - [...text].length, 2, 'the setup: two units over the code points');
  const [[t]] = await texts(clamp(2, text, 11), PAGE);
  assert.equal(t.text, text);
  assert.deepEqual([t.breaks[0], t.shown, t.cut], [text.indexOf('gam'), 2, text.indexOf('delta') + 3]);
});

test('texts: only the scrolling label records the scrollport alongside a sticky action and a sibling', { skip }, async () => {
  const [runs] = await texts(`<div style="position:absolute;left:206px;top:4px;width:120px;height:30px;overflow:auto">
    <div style="height:100px">Thanks</div>
    <div style="position:sticky;bottom:0">Action</div>
  </div><div style="position:absolute;left:206px;top:36px">Thanks</div>`, [B]);
  assert.deepEqual(runs.map((t) => t.text), ['Thanks', 'Action', 'Thanks']);
  assert.deepEqual(runs[0].scroll, { x: 10, y: 4, w: 120, h: 30 });
  assert.equal(runs[1].scroll, undefined);
  assert.equal(runs[2].scroll, undefined);
});

test('texts: input spaces move the measured characters without changing the matched words (#1863)', { skip }, async () => {
  const value = '   ab    cd  ';
  const html = ['left', 'center', 'right'].map((align, i) => box(i * 40, 'text', align, value)).join('');
  const { runs, ink } = await inked(html, { x: 0, y: 0, w: 500, h: 200 }, [[0, 24], [40, 64], [80, 104]]);
  assert.deepEqual(runs.map(t => t.text), ['ab cd', 'ab cd', 'ab cd']);
  for (const [i, t] of runs.entries()) {
    const [l, r] = ink[i];
    assert.ok(Math.abs(t.x - l) <= 2 && Math.abs(t.x + t.w - r) <= 2, `recorded ${t.x}–${t.x + t.w}, drawn ${l}–${r}`);
  }
});

test('texts: an input behind a sticky action keeps the scrollport through a shadow host', { skip }, async () => {
  const [runs] = await texts(`<div style="width:120px;height:42px;overflow:auto">
    <div style="height:90px;padding-top:26px"><ha-field><template shadowrootmode="open">
      <input type="number" value="42" style="width:70px;font:14px sans-serif">
    </template></ha-field></div>
    <div style="position:sticky;bottom:0"><input value="Apply"></div>
  </div>`, [A]);
  assert.deepEqual(runs.map((r) => r.text), ['42', 'Apply']);
  assert.deepEqual(runs[0].scroll, { x: 0, y: 0, w: 120, h: 42 });
  assert.equal(runs[1].scroll, undefined);
});

test('texts: a scaled dialog transforms the scrollport and its border inset together', { skip }, async () => {
  const [runs] = await texts(`<div style="position:absolute;left:206px;top:4px;transform:scale(1.5,0.75);transform-origin:0 0">
    <div style="width:100px;height:40px;overflow:auto;border:4px solid"><div style="height:90px">Notes</div></div>
  </div>`, [B]);
  assert.deepEqual(runs[0].scroll, { x: 16, y: 7, w: 150, h: 30 });
});

for (const [name, outer, inner] of [
  ['zero rotation', '', 'rotate:0deg'],
  ['a planar translation', '', 'translate:calc(50% - 54px)'],
  ['perspective on an ancestor', 'perspective:1000px', ''],
  ['opposite rotations', 'rotate:90deg', 'transform:rotate(-90deg)'],
]) {
  test(`texts: an aligned scrollport keeps its bounds with ${name}`, { skip }, async () => {
    const [runs] = await texts(`<div style="transform-origin:0 0;${outer}">
      <div style="width:100px;height:32px;overflow:auto;border:4px solid;transform-origin:0 0;${inner}">
        <div style="height:90px">Thanks</div>
      </div>
    </div>`, [A]);
    assert.deepEqual(runs[0].scroll, { x: 4, y: 4, w: 100, h: 32 });
  });
}

test('texts: perspective with a tilted scroller cannot supply a rectangular scrollport', { skip }, async () => {
  const [runs] = await texts(`<div style="perspective:1000px">
    <div style="width:100px;height:32px;overflow:auto;rotate:x 15deg"><div style="height:90px">Thanks</div></div>
  </div>`, [A]);
  assert.equal(runs[0].scroll, undefined);
});

test('texts: no scrollport for a rotated box and no spurious scale on a fractional width', { skip }, async () => {
  const [runs] = await texts(`<div style="width:110.25px;height:24px;overflow:auto"><div style="height:90px">Plain</div></div>
    <div style="width:150px;height:28px;overflow:auto">
      <div style="transform:rotate(2deg);transform-origin:0 0;height:90px"><div style="width:100px;height:24px;overflow:auto">
        <div style="height:90px">Rotated</div>
      </div></div>
    </div>`, [A]);
  assert.deepEqual(runs.map((r) => r.text), ['Plain', 'Rotated']);
  assert.deepEqual(runs[0].scroll, { x: 0, y: 0, w: 110, h: 24 });
  assert.equal(runs[1].scroll, undefined);
});

test('texts: the scaled bottom border does not expose an offscreen line', { skip }, async () => {
  const [runs] = await texts(`<div style="width:100px;height:20px;overflow:auto;border-bottom:10px solid;scale:1 2;transform-origin:0 0">
    <div style="height:20px">Notes</div><div style="height:60px">Hidden</div>
  </div>`, [A]);
  assert.deepEqual(runs.map((r) => r.text), ['Notes']);
  assert.deepEqual(runs[0].scroll, { x: 0, y: 0, w: 100, h: 40 });
});
