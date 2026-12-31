// The device probe's visible text, in headless Chromium on a made-up page: what the reader sees, ellipsis and
// clamped lines included. Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';

test('the device dump records both color-scheme queries separately from the HA theme (#3289)', { skip: !run }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage();
  await page.setContent('<home-assistant></home-assistant>');
  const probe = (opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
  for (const dark of [true, false]) {
    await page.emulateMedia({ colorScheme: dark ? 'light' : 'dark' });
    await page.evaluate((darkMode) => {
      document.querySelector('home-assistant').hass = { themes: { darkMode } };
    }, dark);
    const dump = await probe({ referenceBatch: 'b001', freeze: true });
    assert.equal(dump.dark, dark);
    assert.deepEqual(dump.prefersColorScheme, { dark: !dark, light: dark });
  }
  // A user agent that doesn't recognize the feature matches neither query.
  await page.evaluate(() => {
    const match = window.matchMedia.bind(window);
    window.matchMedia = (query) => match(query.includes('prefers-color-scheme') ? 'not all' : query);
  });
  assert.deepEqual((await probe({ referenceBatch: 'b001' })).prefersColorScheme, { dark: false, light: false });
});

test('HA lock capture reports the unlocking glyph around each freeze (#1309)', { skip: !run }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage();
  await page.setContent('<ha-state-control-lock-toggle></ha-state-control-lock-toggle><ha-more-info-dialog></ha-more-info-dialog>');
  await page.evaluate(() => {
    // A dashboard control behind the dialog must not supply its glyph.
    document.querySelector('ha-state-control-lock-toggle').attachShadow({ mode: 'open' }).innerHTML = '<ha-state-icon slot="icon-off"></ha-state-icon>';
    const root = document.querySelector('ha-more-info-dialog').attachShadow({ mode: 'open' });
    root.innerHTML = '<wa-dialog><ha-more-info-info><ha-state-control-lock-toggle></ha-state-control-lock-toggle></ha-more-info-info></wa-dialog>';
    root.querySelector('wa-dialog').attachShadow({ mode: 'open' }).innerHTML = '<dialog open><slot></slot></dialog>';
    const toggle = root.querySelector('ha-state-control-lock-toggle').attachShadow({ mode: 'open' });
    toggle.innerHTML = `<style>@keyframes pulse { from, to { opacity: .2 } }
      .pulse { animation: pulse 1s linear infinite }</style>
      <ha-state-icon slot="icon-on"></ha-state-icon><ha-state-icon slot="icon-off" class="pulse"></ha-state-icon>`;
    toggle.querySelector('.pulse').getAnimations()[0].currentTime = 550;
  });
  const probe = (opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
  const opts = { moreInfo: 'lock.demo', referenceBatch: 'b001' };
  assert.equal((await probe(opts)).lockPulse, undefined, 'readiness does not sample or freeze');
  const { lockPulse } = await probe({ ...opts, freeze: true });
  assert.equal(lockPulse.before.opacity, 0.2);
  const [animation] = lockPulse.before.animations;
  assert.equal(animation.name, 'pulse');
  assert.equal(animation.playState, 'running');
  assert.ok(animation.currentTime >= 550);
  assert.equal(lockPulse.after.opacity, 1);
  assert.deepEqual(lockPulse.after.animations, []);
  const next = await probe({ ...opts, freeze: true });
  assert.equal(next.lockPulse.before.opacity, 1);
  assert.deepEqual(next.lockPulse.before.animations, []);
  assert.equal((await probe({ ...opts, moreInfo: 'light.demo', freeze: true })).lockPulse, undefined);
  assert.equal((await probe({ moreInfo: 'lock.demo', freeze: true })).lockPulse, undefined);
});

test('the web probe rejects a reused document or a service worker before recording another batch', { skip: !run }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage();
  const probe = (id) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ referenceBatch: id })})`);
  await probe('b001');
  await probe('b001');
  await assert.rejects(probe('b002'), /reused.*document/i);
  await page.reload();
  await probe('b002');
  await page.evaluate(() => Object.defineProperty(navigator, 'serviceWorker', { value: { controller: {} } }));
  await assert.rejects(probe('b002'), /service worker/i);
});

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

    // Like the collapsed space after "five" in GeckoView's narrow markdown-title-overflow.
    // pre-wrap keeps a rect for that space in Chromium too. Only the word adds a line to this run.
    await page.setContent(`<style>p{margin:0;width:14ch;font:14px/22px monospace;white-space:pre-wrap}</style>
      <masonry-layout><hui-card><div><p>Updated <strong>five</strong> minutes.</p>
      <p>Two words on two lines.</p></div></hui-card></masonry-layout>`);
    const { texts } = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const word = texts.find((t) => t.visible === 'minutes.');
    const bold = texts.find((t) => t.visible === 'five');
    assert.ok(word.box.y > bold.box.y);
    assert.equal(word.lines, 1);
    assert.equal(texts.at(-1).lines, 2);
  } finally {
    await browser.close();
  }
});

// #3079: a character whose middle is within half a device px of the clip's edge, inside or out, reads either way. The
// run says so in `inner` (what shows for sure) and `outer` (what may); a run with no character that near the edge has
// neither. Wide letters, so only the fourth is near the edge.
test("visible text: a character within half a device px of the clip's edge, in `inner` and `outer` (#3079)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap}</style>
      <masonry-layout><hui-card id="a"><div><div class="c">MMMMMMMM</div><div class="c">MMMMMMMM</div>
      <div class="c">MMMMMMMM</div></div></hui-card></masonry-layout>`);
    // The fourth letter's middle, then each clip's right edge 0.2 px past it, 0.2 px short of it, and 1 px past it.
    const dpr = await page.evaluate(() => {
      const [a, b, c] = document.querySelectorAll('.c');
      const r = document.createRange();
      r.setStart(a.firstChild, 3);
      r.setEnd(a.firstChild, 4);
      const box = r.getBoundingClientRect();
      const mid = (box.left + box.right) / 2 - a.getBoundingClientRect().left;
      a.style.width = `${mid + 0.2}px`;
      b.style.width = `${mid - 0.2}px`;
      c.style.width = `${mid + 1}px`;
      return window.devicePixelRatio;
    });
    assert.equal(dpr, 1);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [inside, outside, far] = r.texts;
    assert.deepEqual([inside.visible, inside.inner, inside.outer], ['MMMM', 'MMM', 'MMMM']);
    assert.deepEqual([outside.visible, outside.inner, outside.outer], ['MMM', 'MMM', 'MMMM']);
    assert.deepEqual([far.visible, far.inner, far.outer], ['MMMM', undefined, undefined]);
  } finally {
    await browser.close();
  }
});

// #3089: the band's bounds are strict inside and inclusive outside, as ShownChars.Edges has them: a middle exactly half a
// device px inside the edge is on it (not in `inner`), and one exactly half a px outside is on it too (in `outer`). On
// the right edge and on the left. The letter is one whose middle sits on Chromium's 1/64 px grid, so the edges are exact.
test("visible text: a middle exactly half a device px from the clip's edge is on it, either side (#3089)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap}</style>
      <masonry-layout><hui-card id="a"><div><div class="c"></div><div class="c"></div><div class="c"></div>
      <div class="c"></div></div></hui-card></masonry-layout>`);
    // Each clip: the right edge half a px past the fourth letter's middle, then half a px short of it; the left edge
    // half a px short of the first letter's middle (a negative text-indent), then half a px past it.
    const found = await page.evaluate(() => {
      const cs = [...document.querySelectorAll('.c')];
      const mid = (el, i) => {
        const r = document.createRange();
        r.setStart(el.firstChild, i);
        r.setEnd(el.firstChild, i + 1);
        const b = r.getBoundingClientRect();
        return (b.left + b.right) / 2 - el.getBoundingClientRect().left;
      };
      for (const ch of 'MWHNOmw0I') {
        for (const c of cs) { c.textContent = ch.repeat(8); c.style.width = ''; c.style.textIndent = ''; }
        const m3 = mid(cs[0], 3);
        const m0 = mid(cs[0], 0);
        cs[0].style.width = `${m3 + 0.5}px`;
        cs[1].style.width = `${m3 - 0.5}px`;
        cs[2].style.textIndent = `${0.5 - m0}px`;
        cs[3].style.textIndent = `${-0.5 - m0}px`;
        const exact = cs[0].getBoundingClientRect().width === m3 + 0.5 && cs[1].getBoundingClientRect().width === m3 - 0.5
          && mid(cs[2], 0) === 0.5 && mid(cs[3], 0) === -0.5;
        if (exact) return ch;
      }
      return null;
    });
    assert.ok(found, 'a letter whose middle is on the layout grid');
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [rightIn, rightOut, leftIn, leftOut] = r.texts.map((t) => [t.visible, t.inner, t.outer]);
    const x = (n) => found.repeat(n);
    assert.deepEqual(rightIn, [x(4), x(3), x(4)]);
    assert.deepEqual(rightOut, [x(3), x(3), x(4)]);
    assert.deepEqual(leftIn, [x(8), x(7), x(8)]);
    assert.deepEqual(leftOut, [x(7), x(7), x(8)]);
  } finally {
    await browser.close();
  }
});

// #3495: the band is at the clip's top and bottom too: a line whose middle is within half a device px of the bottom may
// show or not, one that clearly shows has no band, and one past it isn't read.
test("visible text: a line on the clip's bottom edge has a band there too (#3495)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;margin-bottom:30px}</style>
      <masonry-layout><hui-card id="a"><div><div class="c">Novem</div><div class="c">Novem</div><div class="c">Novem</div>
      </div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      const cs = [...document.querySelectorAll('.c')];
      const r = document.createRange();
      r.selectNodeContents(cs[0].firstChild);
      const b = r.getBoundingClientRect();
      const mid = (b.top + b.bottom) / 2 - cs[0].getBoundingClientRect().top;
      [0.25, 2, -2].forEach((past, i) => { cs[i].style.height = `${mid + past}px`; });
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.deepEqual(r.texts.map((t) => [t.visible, t.inner, t.outer]), [['Novem', '', 'Novem'], ['Novem', undefined, undefined]]);
  } finally {
    await browser.close();
  }
});

// #3089: `inner` and `outer` keep each line apart, a "\n" between them, as Vitro's dump does: a wrapped line whose only
// character is just past the edge shows nothing and may show that character, so the report counts it as a line that
// may show. A run shown on two lines keeps them too. And each character is cased where it sits in the whole text: a capitalized "kitchen pendant" scrolled past
// its "k" shows "itchen Pendant", not "Itchen Pendant", and its "k" on the edge may show as "K".
test("visible text: edge chars keep their lines and the text's casing (#3089)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;width:200px}</style>
      <masonry-layout><hui-card id="a"><div><div class="c"><div id="w" style="text-align:right;white-space:pre-line">MMMM\nM</div></div>
      <div class="c"><div id="w2" style="text-align:right;white-space:pre-line">MMMM\nMM</div></div><div class="c" style="white-space:nowrap;text-transform:capitalize">kitchen pendant</div>
      <div class="c" style="white-space:nowrap;text-transform:capitalize">kitchen pendant</div>
      <div class="c" style="white-space:nowrap;text-transform:lowercase">ΟΔΟΣ ΚΑΙ</div>
      <div class="c" style="white-space:nowrap;text-transform:lowercase">İ ΟΣ</div>
      <div class="c" style="white-space:nowrap;text-transform:uppercase">straße</div></div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      // Each line's last "M" 0.25 px past the clip's right edge: its middle on the edge, outside.
      for (const w of [document.getElementById('w'), document.getElementById('w2')]) {
        const r = document.createRange();
        r.setStart(w.firstChild, 3);
        r.setEnd(w.firstChild, 4);
        const b = r.getBoundingClientRect();
        w.style.width = `${200 + b.width / 2 + 0.25}px`;
      }
      // The names' "k": 0.25 px past the clip's left edge, then 2 px.
      const [, , near, far] = document.querySelectorAll('.c');
      for (const [c, past] of [[near, 0.25], [far, 2]]) {
        const k = document.createRange();
        k.setStart(c.firstChild, 0);
        k.setEnd(c.firstChild, 1);
        const kb = k.getBoundingClientRect();
        c.style.textIndent = `${-(kb.left + kb.right) / 2 + c.getBoundingClientRect().left - past}px`;
      }
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [lines, two, near, far, greek, dotted, german] = r.texts;
    assert.deepEqual([lines.visible, lines.lines, lines.inner, lines.outer], ['MMM', 1, 'MMM', 'MMMM\nM']);
    // Shown on two lines, each with a char on the edge: `visible` has a space between its lines, `inner` a "\n".
    assert.deepEqual([two.visible, two.lines, two.inner, two.outer], ['MMM M', 2, 'MMM\nM', 'MMMM\nMM']);
    assert.deepEqual([near.text, near.visible, near.inner, near.outer], ['Kitchen Pendant', 'itchen Pendant', 'itchen Pendant', 'Kitchen Pendant']);
    assert.deepEqual([far.visible, far.inner, far.outer], ['itchen Pendant', undefined, undefined]);
    // Lower and upper case from the whole text: a word's last sigma is "ς" (Codacy's review), and "ß" is "SS".
    assert.deepEqual([greek.text, greek.visible], ['οδος και', 'οδος και']);
    // An "İ" lowercases to two code points, and the sigma after it is still final (CodeRabbit's review).
    assert.deepEqual([dotted.text, dotted.visible], ['i\u0307 ος', 'i\u0307 ος']);
    assert.deepEqual([german.text, german.visible], ['STRASSE', 'STRASSE']);
  } finally {
    await browser.close();
  }
});

// #3113: a "\n" that `white-space: normal` collapses is drawn as a space on its line, so it doesn't split `inner` and
// `outer` into lines; and a char past U+FFFF (two UTF-16 units) is read whole, shown or not as one. Each run's last
// char 0.25 px past the clip's right edge: its middle on the edge, outside.
test('visible text: edge chars across a collapsed newline, and a surrogate pair on the edge (#3113)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;width:200px}
      .w{text-align:right;white-space:normal}</style>
      <masonry-layout><hui-card id="a"><div><div class="c"><div class="w">Front\nDoor Lock</div></div>
      <div class="c"><div class="w">Hall \u{1F4A1}</div></div></div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      for (const w of document.querySelectorAll('.w')) {
        const t = w.firstChild;
        const end = t.textContent.length;
        const last = t.textContent.codePointAt(end - 2) > 0xffff ? end - 2 : end - 1;
        const r = document.createRange();
        r.setStart(t, last);
        r.setEnd(t, end);
        const b = r.getBoundingClientRect();
        w.style.width = `${200 + b.width / 2 + 0.25}px`;
      }
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [door, hall] = r.texts;
    assert.deepEqual([door.visible, door.lines, door.inner, door.outer], ['Front Door Loc', 1, 'Front Door Loc', 'Front Door Lock']);
    assert.deepEqual([hall.visible, hall.lines, hall.inner, hall.outer], ['Hall', 1, 'Hall', 'Hall \u{1F4A1}']);
  } finally {
    await browser.close();
  }
});

// #3113: where each half of a surrogate pair has a box of its own (GeckoView's range of one UTF-16 unit can be half
// the glyph; Chromium gives both halves the whole glyph, so the page here splits them), the pair is read whole: an
// emoji whose middle is 0.6 px past the clip's edge doesn't show, though its high half's middle is well inside.
test('visible text: a surrogate pair whose halves have boxes of their own is read whole (#3113)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;width:200px}
      .w{text-align:right;white-space:nowrap}</style>
      <masonry-layout><hui-card id="a"><div><div class="c"><div class="w">Hall \u{1F4A1}</div></div></div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      const orig = Range.prototype.getClientRects;
      const whole = (n, at) => { const r = document.createRange(); r.setStart(n, at); r.setEnd(n, at + 2); return orig.call(r)[0]; };
      Range.prototype.getClientRects = function () {
        const n = this.startContainer;
        if (n.nodeType === 3 && n === this.endContainer && this.endOffset - this.startOffset === 1) {
          const c = n.textContent.charCodeAt(this.startOffset);
          const hi = c >= 0xd800 && c <= 0xdbff;
          if (hi || (c >= 0xdc00 && c <= 0xdfff)) {
            const b = whole(n, hi ? this.startOffset : this.startOffset - 1);
            const half = b.width / 2;
            return [new DOMRect(hi ? b.left : b.left + half, b.top, half, b.height)];
          }
        }
        return orig.call(this);
      };
      const w = document.querySelector('.w');
      const b = whole(w.firstChild, w.firstChild.textContent.length - 2);
      w.style.width = `${200 + b.width / 2 + 0.6}px`;
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [hall] = r.texts;
    assert.deepEqual([hall.visible, hall.inner, hall.outer], ['Hall', undefined, undefined]);
  } finally {
    await browser.close();
  }
});

// Simulate split ranges and zero-width carets even in browsers that return the whole glyph for each unit.
test('visible text: flags and joined emoji cross the clip as whole graphemes (#3135)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    const clusters = ['\u{1F1E8}\u{1F1E6}', '\u{1F469}\u200D\u{1F4BB}', '\u{1F44D}\u{1F3FD}', '\u2764\uFE0F', 'e\u0301'];
    await page.setContent('<style>body{margin:0;font:16px/24px sans-serif}.c{overflow:hidden;width:200px;white-space:nowrap;text-transform:uppercase}</style>'
      + '<masonry-layout><hui-card><div>' + clusters.map((c) => '<div class="c">Hall ' + c + '</div>').join('') + '</div></hui-card></masonry-layout>');
    await page.evaluate(() => {
      const orig = Range.prototype.getClientRects;
      Range.prototype.getClientRects = function () {
        const n = this.startContainer;
        if (n.nodeType === 3 && n === this.endContainer && this.endOffset === this.startOffset + 1 && this.startOffset >= 5) {
          const top = n.parentElement.getBoundingClientRect().top;
          // One interior unit carries the advance. The others sit at the trailing caret.
          if (n.textContent.includes('\u200D')) {
            return [this.startOffset === 7 ? new DOMRect(190.25, top, 20, 20) : new DOMRect(210.25, top, 0, 20)];
          }
          const width = 20 / (n.length - 5);
          return [new DOMRect(190.25 + (this.startOffset - 5) * width, top, width, 20)];
        }
        return orig.call(this);
      };
    });
    const r = await page.evaluate('(' + probeSource(topLevelViewCards) + ')({})');
    assert.deepEqual(r.texts.map((t) => [t.visible, t.inner, t.outer]), clusters.map((c) => ['HALL', 'HALL', 'HALL ' + c.toUpperCase()]));
  } finally {
    await browser.close();
  }
});

// Unicode 15.1 makes a conjunct (consonant, virama, consonant) one grapheme; the API 29 image's ICU 63 and a browser
// on an older one break it after the virama (API 34's ICU 72 joins it, as CLDR's rule does). `Hall <cluster>` in a
// 200 px clip, each unit of the cluster its share of 20 px across the clip's edge, read in Chromium's own segmenter and
// then in one that breaks after a virama, as ICU 63 does (#3157).
async function readConjuncts(clusters) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent('<style>body{margin:0;font:16px/24px sans-serif}.c{overflow:hidden;width:200px;white-space:nowrap}</style>'
      + '<masonry-layout><hui-card><div>' + clusters.map((c) => '<div class="c">Hall ' + c + '</div>').join('') + '</div></hui-card></masonry-layout>');
    await page.evaluate(() => {
      const orig = Range.prototype.getClientRects;
      // Each unit of the conjunct its share of 20 px across the 200 px clip: the virama's middle is inside, the last
      // consonant's past it, the conjunct's own middle just past it.
      Range.prototype.getClientRects = function () {
        const n = this.startContainer;
        if (n.nodeType === 3 && n === this.endContainer && this.endOffset === this.startOffset + 1 && this.startOffset >= 5) {
          const top = n.parentElement.getBoundingClientRect().top;
          const width = 20 / (n.length - 5);
          return [new DOMRect(190.25 + (this.startOffset - 5) * width, top, width, 20)];
        }
        return orig.call(this);
      };
    });
    const read = async () => (await page.evaluate('(' + probeSource(topLevelViewCards) + ')({})')).texts.map((t) => [t.visible, t.inner, t.outer]);
    const own = await read();
    await page.evaluate(() => {
      const Real = Intl.Segmenter;
      // ICU 63's break: after a virama, before a letter.
      Intl.Segmenter = class {
        constructor(locale, options) { this.real = new Real(locale, options); }
        segment(t) {
          const out = [];
          for (const { segment, index } of this.real.segment(t)) {
            let from = 0;
            for (let j = 1; j < segment.length; j++) {
              if (/[\u094D\u09CD]/.test(segment[j - 1]) && /\p{L}/u.test(segment[j])) { out.push({ segment: segment.slice(from, j), index: index + from }); from = j; }
            }
            out.push({ segment: segment.slice(from), index: index + from });
          }
          return out;
        }
      };
    });
    return { own, icu63: await read() };
  } finally {
    await browser.close();
  }
}

// A conjunct the clip cuts through its middle is kept or dropped whole, by either segmenter.
test('visible text: a conjunct crosses the clip as one grapheme, on any ICU (#3157)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const clusters = ['क्ष', 'ক্ষ', 'क\u093C\u094Dष'];
  const whole = clusters.map((c) => ['Hall', 'Hall', 'Hall ' + c]);
  const { own, icu63 } = await readConjuncts(clusters);
  assert.deepEqual(own, whole, "Chromium's own segmenter");
  assert.deepEqual(icu63, whole, 'a segmenter that breaks after the virama');
});

// Where Unicode 15.1 makes no conjunct, neither segmenter does: Tamil's virama links nothing, and a non-joiner after a
// virama asks for none. Their first grapheme, the virama's, shows inside the clip; the consonant after it doesn't.
test('visible text: a Tamil virama and a non-joiner make no conjunct, on any ICU (#3157)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const clusters = ['க்ஷ', 'क्\u200Cष'];
  const split = [['Hall க்', undefined, undefined], ['Hall क्\u200C', undefined, undefined]];
  const { own, icu63 } = await readConjuncts(clusters);
  assert.deepEqual(own, split, "Chromium's own segmenter");
  assert.deepEqual(icu63, split, 'a segmenter that breaks after the virama');
});

// #3035's device run (w150 tile-name-hebrew-full-width): in a left-to-right line, a Hebrew name's kept letters are its
// visual left, so the last one kept is the leftmost. The "…" is still at the line's right, after the rightmost glyph,
// and the run's box takes it in there, as Vitro's dump does.
test('visible text: the ellipsis of a left-to-right line of right-to-left text', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{width:120px;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card id="a"><div><div class="c">מנורת המטבח מעל הכיור</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [he] = r.texts;
    assert.ok(he.visible.endsWith('…') && he.ellipsized, he.visible);
    const { right, ellipsis } = await page.evaluate(() => {
      const c = document.createElement('canvas').getContext('2d');
      c.font = '16px sans-serif';
      const ellipsis = c.measureText('…').width;
      const n = document.querySelector('.c').firstChild;
      const rg = document.createRange();
      const t = n.textContent;
      // The glyphs Gecko keeps: those that end before the "…" (the probe's cut).
      let right = 0;
      for (let i = 0; i < t.length; i++) { rg.setStart(n, i); rg.setEnd(n, i + 1); const b = rg.getBoundingClientRect(); if (b.right <= 120 - ellipsis && t[i] !== ' ') right = Math.max(right, b.right); }
      return { right, ellipsis };
    });
    // The box ends at the "…"'s right, after the rightmost glyph kept.
    const end = he.box.x + he.box.w;
    assert.ok(end >= right + ellipsis - 1, `box ends at ${end}, rightmost kept glyph at ${right}, "…" ${ellipsis} wide`);
    assert.ok(end <= 120.5, `box ends at ${end}`);
  } finally {
    await browser.close();
  }
});

test('visible text: the space before an ellipsis, and text straight in a shadow root', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card><div><div class="c" id="space">Front Door Lock</div><div class="c" id="word">Front Door Lock</div>
      <stamp-display></stamp-display></div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      // Widths where the cut falls just after the space (its box fits before the ellipsis), and just before it.
      const c = document.createElement('canvas').getContext('2d');
      c.font = '16px sans-serif';
      const ell = c.measureText('…').width;
      document.getElementById('space').style.width = `${Math.ceil(c.measureText('Front Door ').width + ell) + 1}px`;
      document.getElementById('word').style.width = `${Math.ceil(c.measureText('Front Door').width + ell) + 1}px`;
      // As hui-timestamp-display draws a relative time: a text node right in its shadow root, no element around it.
      document.querySelector('stamp-display').attachShadow({ mode: 'open' }).appendChild(document.createTextNode(' In 3 hours '));
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [space, word, stamp] = r.texts;
    assert.equal(space.visible, 'Front Door …');
    assert.equal(word.visible, 'Front Door…');
    assert.ok(space.box.w > word.box.w, `${space.box.w} > ${word.box.w}`);
    assert.equal(stamp && stamp.visible, 'In 3 hours');
  } finally {
    await browser.close();
  }
});

test('visible text: a right-to-left block cuts at its left edge, where the "…" goes (#3056)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's select menu values on a Hebrew page: a Latin-first value and a Hebrew one with a Latin run in its middle, in
    // `direction: rtl` boxes too narrow for them. The line ends at its left edge, so that's where the browser cuts.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis;padding:0 6px}</style>
      <masonry-layout><hui-card><div dir="rtl"><div class="c" id="latin">Turbo 2 מהירות גבוהה</div><div class="c" id="mixed">עוצמה Turbo 2 גבוהה</div>
      <div class="c" id="fits">מצב קירור</div></div></hui-card></masonry-layout>`);
    const geometry = await page.evaluate(() => {
      const c = document.createElement('canvas').getContext('2d');
      c.font = '16px sans-serif';
      document.getElementById('latin').style.width = `${Math.ceil(c.measureText('Turbo 2 מהי').width + c.measureText('…').width)}px`;
      document.getElementById('mixed').style.width = `${Math.ceil(c.measureText('עוצמה rbo 2').width + c.measureText('…').width)}px`;
      // Each box's content left.
      return ['latin', 'mixed'].map((id) => ({ left: document.getElementById(id).getBoundingClientRect().left + 6 }));
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [latin, mixed, fits] = r.texts;
    // Read at the right edge, neither line was cut: "Turbo 2 מהירו" with no "…", the characters under it counted.
    assert.equal(latin.ellipsized, true, latin.visible);
    assert.ok(latin.visible.startsWith('Turbo 2 ') && latin.visible.endsWith('…') && !latin.visible.includes('גבוהה'), latin.visible);
    // The middle of a line goes when it is drawn leftmost: "Tu" of the Latin run, after the Hebrew word that's kept.
    assert.equal(mixed.ellipsized, true, mixed.visible);
    assert.ok(mixed.visible.startsWith('עוצמה ') && mixed.visible.endsWith('…') && !mixed.visible.includes('גבוהה'), mixed.visible);
    assert.ok(!mixed.visible.includes('Turbo'), mixed.visible);
    // The box takes the "…" in on the left, inside the content box: it starts within an em of the content's left.
    for (const [run, g] of [[latin, geometry[0]], [mixed, geometry[1]]]) {
      assert.ok(run.box.x >= g.left - 0.5 && run.box.x <= g.left + 16, `box from ${run.box.x}, content left ${g.left}`);
    }
    assert.equal(fits.visible, 'מצב קירור');
    assert.equal(fits.ellipsized, false);
  } finally {
    await browser.close();
  }
});

test('visible text: a right-to-left cut after a space keeps the space, and its "…" goes left of it (#3056)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's "מצב קירור" in a `direction: rtl` box that fits "מצב " and the "…" but not the next letter: the space is kept,
    // as GeckoView keeps every character that ends before the "…", and the "…" is drawn left of the space (CodeRabbit
    // r4985861302), not beside the last letter.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis;padding:0}</style>
      <masonry-layout><hui-card><div dir="rtl"><div class="c" id="space">מצב קירור</div></div></hui-card></masonry-layout>`);
    const g = await page.evaluate(() => {
      const c = document.createElement('canvas').getContext('2d');
      c.font = '16px sans-serif';
      const ell = c.measureText('…').width;
      const el = document.getElementById('space');
      el.style.width = `${Math.ceil(c.measureText('מצב ').width + ell) + 1}px`;
      const n = el.firstChild;
      const r = document.createRange();
      const rect = (i) => { r.setStart(n, i); r.setEnd(n, i + 1); return r.getBoundingClientRect(); };
      return { ell, spaceLeft: rect(3).left, letterLeft: rect(2).left };
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [run] = r.texts;
    assert.equal(run.visible, 'מצב …');
    assert.equal(run.ellipsized, true);
    assert.ok(g.letterLeft - g.spaceLeft > 1, `the space has a width (${g.letterLeft - g.spaceLeft})`);
    // The "…" is left of the kept space: the box starts an ellipsis's width left of it, past the last letter's.
    assert.ok(Math.abs(run.box.x - (g.spaceLeft - g.ell)) < 1.5, `box from ${run.box.x}, space at ${g.spaceLeft}, "…" ${g.ell}`);
    assert.ok(run.box.x < g.letterLeft - g.ell - 1, `box from ${run.box.x}, not beside the letter at ${g.letterLeft}`);
  } finally {
    await browser.close();
  }
});

test("visible text: a text under its row's fade says so, as HA's scrolling rows fade", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // scroll-fade-controller.ts's mask, 24 px at the row's end and none at its start; `to left` as on a right-to-left page.
    const mask = (dir) => `linear-gradient(${dir}, transparent 0%, black 0px, black calc(100% - 24px), transparent 100%)`;
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.r{position:relative;width:200px;height:20px;overflow:auto;scrollbar-width:none}
        .r span{position:absolute;white-space:nowrap}.a{left:40px}.b{left:170px}.c{left:2px}</style>
      <masonry-layout><hui-card>
        <div class="r" style="mask-image:${mask('90deg')}"><span class="a">In</span><span class="b">Un</span></div>
        <div class="r" style="mask-image:${mask('270deg')}"><span class="a">In</span><span class="c">Un</span></div>
        <div class="r" style="mask-image:linear-gradient(black 25%, transparent 100%)"><span class="a">Un</span></div>
        <div class="r" style="mask-image:radial-gradient(black, transparent)"><span class="a">Un</span></div>
        <div class="r" style="mask-image:linear-gradient(90deg, black, black)"><span class="a">In</span></div>
        <div class="r"><span class="b">In</span></div>
      </hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.texts.length, 8);
    for (const [i, t] of r.texts.entries()) assert.equal(t.faded, t.visible === 'Un' ? true : undefined, `text ${i} (${t.visible})`);
  } finally {
    await browser.close();
  }
});

test('visible text: a line something above or below cuts into says so, as a scrolled calendar\'s days under its header', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // Each row scrolls its line by some px: 20 px of font in a 24 px line, so the middle still shows at 9 and is gone at 16.
    const row = (name, top, height = 24) => `<div class="r" style="height:${height}px"><span style="top:${top}px">${name}</span></div>`;
    await page.setContent(`<style>body{margin:0;font:20px/24px sans-serif}.r{position:relative;width:200px;overflow:hidden}
        .r span{position:absolute;left:0;white-space:pre}</style>
      <masonry-layout><hui-card>${row('whole', 0)}${row('blank', -2)}${row('top', -9)}${row('gone', -16)}${row('bottom', 0, 15)}${row('two\nlines', -9, 48)}</hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.deepEqual(r.texts.map((t) => [t.visible, t.cut]), [['whole', undefined], ['blank', undefined], ['top', true], ['bottom', true], ['two lines', undefined]]);
  } finally {
    await browser.close();
  }
});

test("visible text: a text whose line-height is well under its font's height reads its line box, as Vitro's dump does", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // A large clock's digits (`line-height: 0.8`) over the date: the characters' rects are the font's content area, which
    // reaches into the date's line, so the digits' ink in that box held the date's tops (the device run's "08" read 105
    // device px wide against Vitro's 101, the digits alone). Normal and 1.2 lines keep the content area as before.
    await page.setContent(`<style>body{margin:0;font:64px/0.8 sans-serif}.d{font:24px/1.1 sans-serif}.n{font:16px/1.2 sans-serif}.o{font:16px/1 sans-serif}.s{font:16px/0.85 sans-serif}
      /* A face with Roboto's 1.2 em content area, whatever the host's own font is (the emulator's Gecko: 19.33 px at 16 px). */
      @font-face{font-family:T;src:local(Arial),local("Liberation Sans"),local("DejaVu Sans");ascent-override:98%;descent-override:22%;line-gap-override:0%}
      .t{font:16px/1 T,sans-serif}</style>
      <masonry-layout><hui-card><div><div id="digits">08</div><div class="d">Thursday</div><div class="n">Normal</div><div id="one" class="o">One</div><div class="s">Short</div><div id="tall" class="t">Tall</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [digits, , normal, one, short, tall] = r.texts;
    assert.ok(Math.abs(digits.box.h - 51.2) < 0.01, `the digits' box is their ${digits.box.h} px tall, the line box is 51.2`);
    const content = await page.evaluate(() => {
      const n = document.getElementById('digits').firstChild;
      const range = document.createRange();
      range.selectNodeContents(n);
      return range.getBoundingClientRect();
    });
    assert.ok(content.height > 60, `the characters' own rect is the font's ${content.height} px`);
    assert.ok(Math.abs((digits.box.y + digits.box.h / 2) - (content.top + content.height / 2)) < 0.01, 'about the same center');
    assert.ok(normal.box.h > 16.5, `a 1.2 line keeps its content area (${normal.box.h})`);
    assert.ok(one.box.h > 16.5, `a line-height of 1 at 16 px is within a tenth of the content area and keeps it (${one.box.h})`);
    // Whatever the font's content area is (Roboto's on the emulator's Gecko is 1.2 em, 19.33 px at 16 px): a line-height of
    // 1 is not "well under the font's size", so the box is the characters' own rect, never cut to the 16 px line. A card's
    // "+1", "Accent" and "Away" read 1 to 3 px shorter than the green run's, and Vitro's dump doesn't cut them.
    const oneRect = await page.evaluate(() => {
      const r = document.createRange();
      r.selectNodeContents(document.getElementById('one').firstChild);
      return r.getBoundingClientRect().height;
    });
    assert.ok(Math.abs(one.box.h - oneRect) < 0.01, `a line-height of 1 keeps the characters' ${oneRect} px (${one.box.h})`);
    // The same at a content area of 1.2 em, where "a tenth taller than the line" held: still the characters' own rect.
    const tallRect = await page.evaluate(() => {
      const r = document.createRange();
      r.selectNodeContents(document.getElementById('tall').firstChild);
      return r.getBoundingClientRect().height;
    });
    assert.ok(tallRect > 19, `the test face's content area is ${tallRect} px at 16 px`);
    assert.ok(Math.abs(tall.box.h - tallRect) < 0.01, `a line-height of 1 over a 1.2 em content area keeps the ${tallRect} px (${tall.box.h})`);
    // A line shorter than the font's size (0.85 em) is the clock digits' case, and is cut to its line box.
    assert.ok(Math.abs(short.box.h - 13.6) < 0.01, `a 0.85 line is cut to its 13.6 px line box (${short.box.h})`);
  } finally {
    await browser.close();
  }
});

test("visible text: a ::first-letter text-transform, as HA's logbook capitalizes a raw state", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's `.primary-text:first-letter { text-transform: capitalize }` on a span its flex row blockifies; an inline
    // span with the same rule (no first letter: not a block container); a block whose first letter is in an inline
    // child, and the text after it (not its first); and a lowercase first letter, the rest as it is.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.f::first-letter{text-transform:capitalize}.row{display:flex}
      .l::first-letter{text-transform:lowercase}</style>
      <masonry-layout><hui-card><div><div class="row"><span class="f">off</span></div><div><span class="f">on</span></div>
      <div class="f"><b>idle</b> then on</div><div class="l">ON air</div><div class="l">\u{10400}ABC</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const read = r.texts.map((t) => t.visible);
    // A first letter past U+FFFF (Deseret "𐐀", two UTF-16 units) is the one lowercased (CodeRabbit's review of #3089).
    assert.deepEqual(read, ['Off', 'on', 'Idle', 'then on', 'oN air', '\u{10428}ABC']);
    assert.equal(r.texts[0].text, 'Off');
  } finally {
    await browser.close();
  }
});

test('visible text: a line of several text nodes is cut as one line (a tile\'s state parts, #1309)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 500, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:12px/14px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card><div><div class="c" id="cut"></div><div class="c" id="whole"></div><div class="c" id="inner"></div></div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      // As state-display draws a tile's state: one text node per part, joined by " · " nodes of their own.
      const c = document.createElement('canvas').getContext('2d');
      c.font = '12px sans-serif';
      const ell = c.measureText('…').width;
      const cut = document.getElementById('cut');
      cut.append('Partly cloudy', ' · ', '12.2 °C', ' · ', '76 %');
      // Room for the first part and the "…", not for the " · " after it.
      cut.style.width = `${Math.ceil(c.measureText('Partly cloudy').width + ell) + 1}px`;
      const whole = document.getElementById('whole');
      whole.append('On', ' · ', '65 %');
      whole.style.width = '300px';
      // The cut falls inside the first node: one node, as before.
      const inner = document.getElementById('inner');
      inner.append('Partly cloudy and windy', ' · ', '12.2 °C');
      inner.style.width = '90px';
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const cut = r.texts.filter((t) => t.text.startsWith('Partly cloudy · '));
    assert.equal(cut.length, 1, JSON.stringify(r.texts.map((t) => t.visible)));
    assert.equal(cut[0].visible, 'Partly cloudy…');
    assert.equal(cut[0].ellipsized, true);
    // The only " · " read is the one in the line that fits: the cut line's is under its "…".
    assert.equal(r.texts.filter((t) => t.visible === '·').length, 1, JSON.stringify(r.texts.map((t) => t.visible)));
    // A line that fits reads node by node, the " · " as a text of its own.
    assert.deepEqual(r.texts.filter((t) => ['On', '·', '65 %'].includes(t.visible)).map((t) => t.visible), ['On', '·', '65 %']);
    const inner = r.texts.filter((t) => t.text.startsWith('Partly cloudy and windy'));
    assert.equal(inner.length, 1);
    assert.match(inner[0].visible, /^Partly cloudy.*…$/);
  } finally {
    await browser.close();
  }
});

test('visible text: cut on any overflow, only on its own block\'s lines, and read once where drawn twice', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card><div><div class="c" id="over">Bins go out tonight</div><div class="c" id="fits">Bins go out tonight</div>
      <div class="c" style="display:flex;width:90px">Hallway Ceiling Light</div><div class="c" style="width:90px"><div>Hallway Ceiling Light</div></div>
      <div style="position:relative"><h4 style="margin:8px 0 0">Today</h4><h4 style="position:absolute;top:0;left:0;right:0;margin:0;padding-bottom:8px;background:#fff">Today</h4></div>
      </div></hui-card></masonry-layout>`);
    await page.evaluate(() => {
      const r = document.createRange();
      r.selectNodeContents(document.getElementById('over').firstChild);
      const w = r.getBoundingClientRect().width;
      // A tenth of a pixel too narrow, which the probe's half-pixel slack used to read as whole; then wide enough.
      document.getElementById('over').style.width = `${w - 0.1}px`;
      document.getElementById('fits').style.width = `${w}px`;
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [over, fits, flex, nested, ...today] = r.texts;
    assert.ok(over.visible.endsWith('…') && over.ellipsized, over.visible);
    assert.equal(fits.visible, 'Bins go out tonight');
    assert.equal(fits.ellipsized, false);
    // A flex container has no lines of its own, and a block inside the cutting box has its own: clipped, no "…".
    assert.ok(!flex.visible.includes('…') && flex.visible.length < flex.text.length, flex.visible);
    assert.ok(!nested.visible.includes('…') && nested.visible.length < nested.text.length, nested.visible);
    // The floating copy on top is the one read; the probe's measuring span is gone.
    assert.equal(today.length, 1, JSON.stringify(today));
    const top = await page.evaluate(() => {
      const r = document.createRange();
      r.selectNodeContents(document.querySelectorAll('h4')[1].firstChild);
      return r.getBoundingClientRect().top;
    });
    assert.ok(Math.abs(today[0].box.y - top) < 0.5, `${today[0].box.y} against ${top}`);
    assert.equal(await page.evaluate(() => document.body.lastElementChild.localName), 'masonry-layout');
  } finally {
    await browser.close();
  }
});

test('visible text: an inline element clips nothing, whatever its overflow says', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's entities card: `#states > div > * { overflow: clip visible }` on a row that is an inline custom element,
    // around a flex row whose button runs past it. The browser draws the whole word; a block with the same style
    // cuts it.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.row{overflow:clip visible}
      .box{width:60px}.flex{display:flex}.flex span{flex:none;white-space:nowrap}</style>
      <masonry-layout><hui-card><div><div class="box"><script-row class="row"><div class="flex"><span>Cancel everything</span></div></script-row></div>
      <div class="box"><div class="row"><div class="flex"><span>Cancel everything</span></div></div></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [inline, block] = r.texts;
    assert.equal(inline.visible, 'Cancel everything');
    assert.ok(block.visible.length < block.text.length && !block.visible.includes('…'), block.visible);
  } finally {
    await browser.close();
  }
});

test("slots: a 0 px grid cell is read by its card's own box; card-mod pending", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent('<hui-grid-section></hui-grid-section>');
    const probe = `(${probeSource(topLevelViewCards)})({})`;
    await page.evaluate(() => {
      // A section's cell that asks for 0 rows, holding a card whose 2 px frame still draws over it.
      const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
      root.innerHTML = '<div class="container"><div class="card" style="height:0"><hui-card><empty-card></empty-card></hui-card></div></div>';
      const card = root.querySelector('empty-card');
      card.style.display = 'block';
      card.attachShadow({ mode: 'open' }).innerHTML = '<ha-card style="display:block;width:150px;height:2px;border:0"></ha-card>';
    });
    let r = await page.evaluate(probe);
    assert.equal(r.slots.length, 1);
    assert.equal(Math.round(r.slots[0].h), 2);
    assert.equal(r.slots[0].type, 'empty-card');
    assert.equal(r.cardModPending, 0);
    // A card with card-mod in its config and no card-mod element attached yet: pending, until one is, and has
    // rendered what it was given.
    await page.evaluate(() => {
      const hui = document.querySelector('hui-grid-section').shadowRoot.querySelector('hui-card');
      hui._element = hui.querySelector('empty-card');
      hui._element.config = { type: 'custom:empty-card', card_mod: { style: 'ha-card { position: fixed; }' } };
    });
    r = await page.evaluate(probe);
    assert.equal(r.cardModPending, 1);
    await page.evaluate(() => {
      const card = document.querySelector('hui-grid-section').shadowRoot.querySelector('empty-card');
      const mod = document.createElement('card-mod');
      mod.card_mod_input = 'ha-card { position: fixed; }';
      mod._styles = '';
      mod._rendered_styles = '';
      card._cardMod = [mod];
      card.shadowRoot.appendChild(mod);
    });
    r = await page.evaluate(probe);
    assert.equal(r.cardModPending, 1, 'attached, nothing rendered yet');
    await page.evaluate(() => {
      const mod = document.querySelector('hui-grid-section').shadowRoot.querySelector('empty-card').shadowRoot.querySelector('card-mod');
      mod._styles = mod.card_mod_input;
      mod._rendered_styles = mod.card_mod_input;
    });
    r = await page.evaluate(probe);
    assert.equal(r.cardModPending, 0);
  } finally {
    await browser.close();
  }
});

test('align: every card moved to a whole device pixel, and nothing else', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    // The canvas's density, with two sections' cells below spacers whose heights put them at fractional device px.
    const page = await browser.newPage({ viewport: { width: 400, height: 400 }, deviceScaleFactor: 1.5 });
    await page.setContent('<style>body{margin:0}</style><div style="height:10.3px"></div><hui-grid-section></hui-grid-section><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      document.querySelectorAll('hui-grid-section').forEach((sec, i) => {
        const root = sec.attachShadow({ mode: 'open' });
        root.innerHTML = `<style>.card{position:relative;display:block}</style><div class="container"><div style="height:${i ? 7.9 : 0}px"></div>
          <div class="card"><hui-card><x-card style="display:block;height:${i ? 40.2 : 55.4}px"></x-card></hui-card></div></div>`;
      });
    });
    const probe = (o) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(o)})`);
    // Whole within Blink's layout unit (1/64 CSS px), which can't hit every device pixel at 1.5; Gecko's 1/60 can.
    const frac = (v) => Math.abs(v * 1.5 - Math.round(v * 1.5));
    const before = await probe({});
    assert.equal(before.slots.length, 2);
    assert.ok(before.slots.every((s) => frac(s.y) > 0.01), `fractional before: ${before.slots.map((s) => s.y * 1.5)}`);
    assert.equal(before.alignedCards, 0, 'no align, nothing moved');
    const heights = before.slots.map((s) => s.h);
    const after = await probe({ align: true });
    assert.ok(after.slots.every((s) => frac(s.y) < 0.02 && frac(s.x) < 0.02), `whole after: ${after.slots.map((s) => s.y * 1.5)}`);
    assert.equal(after.alignedCards, 2);
    // Each says so, for Vitro to start its card from the same whole pixel (WholeTops.kt), and still does once nothing moves.
    assert.deepEqual([before, after].map((r) => r.slots.map((s) => s.wholeTop)), [[undefined, undefined], [true, true]]);
    // Under a device pixel each, the cards' sizes as they were, and the second section where it was: the offsets move
    // a card's paint, not the layout around it.
    after.slots.forEach((s, i) => assert.ok(Math.abs(s.y - before.slots[i].y) * 1.5 <= 0.5 + 1e-6, `moved ${(s.y - before.slots[i].y) * 1.5} px`));
    assert.deepEqual(after.slots.map((s) => s.h), heights);
    const spacer = await page.evaluate(() => document.querySelectorAll('hui-grid-section')[1].getBoundingClientRect().y);
    assert.equal(spacer, before.slots[0].y + heights[0]);
    // Probed again: already whole, nothing moves; then a layout above changes, and the next probe aligns again.
    const again = await probe({ align: true });
    assert.deepEqual(again.slots.map((s) => s.y), after.slots.map((s) => s.y));
    assert.deepEqual(again.slots.map((s) => s.wholeTop), [true, true]);
    await page.evaluate(() => { document.querySelector('div').style.height = '11.1px'; });
    const moved = await probe({ align: true });
    assert.ok(moved.slots.every((s) => frac(s.y) < 0.02), `whole after a change: ${moved.slots.map((s) => s.y * 1.5)}`);
    // A cell pinned out of the flow (card-mod's position: fixed) isn't moved.
    await page.evaluate(() => { document.querySelector('hui-grid-section').shadowRoot.querySelector('.card').style.position = 'fixed'; });
    const pinned = await probe({ align: true });
    assert.equal(pinned.alignedCards, 1);
    assert.deepEqual(pinned.slots.map((s) => s.wholeTop), [true]);
  } finally {
    await browser.close();
  }
});

test("formatsPending: HA's number formatter against its own locale", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent('<home-assistant></home-assistant>');
    const probe = `(${probeSource(topLevelViewCards)})({})`;
    // A German profile whose formatter was built for English, as HA's page kept it: pending. Then rebuilt: not.
    const set = (fmt) => page.evaluate((f) => {
      document.querySelector('home-assistant').hass = {
        locale: { language: 'de', number_format: 'decimal_comma' },
        formatEntityState: (s) => `${new Intl.NumberFormat(f, { minimumFractionDigits: 1 }).format(+s.state)} ${s.attributes.unit_of_measurement}`,
      };
    }, fmt);
    await set('en-US');
    let r = await page.evaluate(probe);
    assert.equal(r.formatsPending, 1);
    assert.equal(r.formatLocale.language, 'de');
    await set('de');
    r = await page.evaluate(probe);
    assert.equal(r.formatsPending, 0);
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

test("iconsPending: an ha-icon with no path yet, and an ha-state-icon still waiting on HA's icon data", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    const probe = `(${probeSource(topLevelViewCards)})({})`;
    await page.setContent('<ha-state-icon id="s"></ha-state-icon><ha-state-icon id="none"></ha-state-icon>');
    // HA's ha-state-icon (frontend 20261125.1) with a state and no icon of its own: rendered, and nothing in its
    // shadow root while its icon task runs. One with no state draws nothing for good: not pending.
    await page.evaluate(() => {
      const s = document.getElementById('s');
      s.stateObj = { entity_id: 'alarm_control_panel.house', state: 'disarmed', attributes: {} };
      s.hasUpdated = true;
      s.attachShadow({ mode: 'open' });
      const none = document.getElementById('none');
      none.hasUpdated = true;
      none.attachShadow({ mode: 'open' });
    });
    assert.equal((await page.evaluate(probe)).iconsPending, 1);
    // The task resolved: its ha-icon is in, and that ha-icon's path isn't yet.
    await page.evaluate(() => {
      const icon = document.createElement('ha-icon');
      icon.icon = 'mdi:shield-off';
      icon.attachShadow({ mode: 'open' }).appendChild(document.createElement('ha-svg-icon'));
      document.getElementById('s').shadowRoot.appendChild(icon);
    });
    assert.equal((await page.evaluate(probe)).iconsPending, 1);
    // The path is in: nothing pending.
    await page.evaluate(() => { document.querySelector('#s').shadowRoot.querySelector('ha-icon').shadowRoot.querySelector('ha-svg-icon').path = 'M0 0'; });
    assert.equal((await page.evaluate(probe)).iconsPending, 0);
    // The fallback HA draws with no icon data: an ha-svg-icon straight in the shadow root.
    await page.evaluate(() => {
      const s = document.getElementById('s');
      s.shadowRoot.replaceChildren(document.createElement('ha-svg-icon'));
    });
    assert.equal((await page.evaluate(probe)).iconsPending, 0);
  } finally {
    await browser.close();
  }
});

test("mediaPending: a media control card's measure against the card it draws", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 600, height: 400 } });
    const probe = `(${probeSource(topLevelViewCards)})({})`;
    await page.setContent('<hui-media-control-card></hui-media-control-card>');
    // As hui-media-control-card's _measureCard leaves it after measuring a 200 px card: 498 px wide now.
    await page.evaluate(() => {
      const el = document.querySelector('hui-media-control-card');
      el.attachShadow({ mode: 'open' }).innerHTML = '<ha-card style="display:block;width:498px;height:150px"></ha-card>';
      Object.assign(el, { _narrow: true, _veryNarrow: true, _cardHeight: 210 });
    });
    assert.equal((await page.evaluate(probe)).mediaPending, 1);
    // Measured again: 498 x 150, neither narrow nor very narrow.
    await page.evaluate(() => Object.assign(document.querySelector('hui-media-control-card'), { _narrow: false, _veryNarrow: false, _cardHeight: 150 }));
    assert.equal((await page.evaluate(probe)).mediaPending, 0);
  } finally {
    await browser.close();
  }
});

test("mediaArtPending: a mini-media-player's art not fetched, then fading in for 4 s until a capture's probe finishes it (#2939)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 600, height: 400 } });
    const probe = (opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
    await page.setContent('<mini-media-player></mini-media-player>');
    // As mini-media-player 1.16.12 stands before its art's fetch answers: a playing player with a picture, no thumbnail.
    await page.evaluate(() => {
      const el = document.querySelector('mini-media-player');
      el.attachShadow({ mode: 'open' }).innerHTML = '<ha-card artwork="material"><div class="mmp__bg"></div></ha-card>';
      Object.assign(el, {
        config: { artwork: 'material' }, player: { picture: '/art.png', hasArtwork: true }, picture: '/art.png',
        thumbnail: undefined, foregroundColor: undefined, isUpdatePending: false, hasUpdated: true,
        shouldExtractColors() { return true; },
      });
    });
    let r = await probe({});
    assert.equal(r.mediaArtPending, 1);
    assert.deepEqual(r.mediaArt, [{ wait: 'fetch', artwork: 'material' }]);
    // Its art in (a 1x1 PNG as the card's data URL), its colors set, and drawn: material's 4 s fade-in starts.
    await page.evaluate(() => {
      const el = document.querySelector('mini-media-player');
      const png = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';
      el.shadowRoot.innerHTML = `<style>@keyframes fade-in { from { opacity: 0 } to { opacity: 1 } }
        .cover { animation: fade-in 4s cubic-bezier(0.21, 0.61, 0.35, 1); width: 100px; height: 100px }</style>
        <ha-card artwork="material"><div class="mmp__bg"><div class="cover" style="background-image: url(${png})"></div></div></ha-card>`;
      Object.assign(el, { thumbnail: `url(${png})`, foregroundColor: '#fafafa', backgroundColor: '#202020' });
    });
    // The decode is asked on the first probe that sees the thumbnail and answers soon after.
    for (let i = 0; i < 20 && (r = await probe({})).mediaArt[0].wait === 'decode'; i++) await new Promise((res) => setTimeout(res, 50));
    assert.deepEqual(r.mediaArt, [{ wait: 'fade', artwork: 'material' }]);
    // Past the run's 3 s hold, still fading.
    await new Promise((res) => setTimeout(res, 3200));
    assert.equal((await probe({})).mediaArtPending, 1);
    // A capture's probe finishes the fade before it reads the page: nothing left to wait for.
    r = await probe({ freeze: true });
    assert.equal(r.mediaArtPending, 0);
    assert.deepEqual(r.mediaArt, [{ wait: null, artwork: 'material' }]);
  } finally {
    await browser.close();
  }
});

test("slots: a text belongs to the cell that holds it, wherever it starts", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 600, height: 200 } });
    await page.setContent('<style>body{margin:0;font:64px/64px sans-serif}</style><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      // Two 150 px cells 24 px apart, as a Sections view's narrowest columns. Each card centers text wider than
      // itself, as HA's large clock does there: it spills past both edges, the second's into the first's cell, and
      // the first's left of every cell.
      const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
      const card = (text) => `<div class="card" style="width:150px;height:80px"><hui-card><spill-card style="display:flex;justify-content:center;width:150px">
        <div style="white-space:nowrap">${text}</div></spill-card></hui-card></div>`;
      root.innerHTML = `<div class="container" style="display:flex;gap:24px;padding-left:60px">${card('10:08:42')}${card('11:42:07')}</div>`;
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.slots.length, 2);
    const first = r.texts.find((t) => t.text === '10:08:42');
    const second = r.texts.find((t) => t.text === '11:42:07');
    assert.ok(first && first.box.x < r.slots[0].x, `the first card's text starts left of it: ${JSON.stringify(first)}`);
    assert.equal(first.slot, 0);
    assert.ok(second && second.box.x < r.slots[0].x + r.slots[0].w, `the second card's text starts in the first's cell: ${JSON.stringify(second)}`);
    assert.equal(second.slot, 1);
  } finally {
    await browser.close();
  }
});


test('visible text: a negative letter-spacing leaves the glyph its box, not the shortened advance', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // markdown-cardmod's `h1 { font-size: 56px; letter-spacing: -0.02em }`, with one run spaced the other way: each
    // character's range is its advance plus the spacing, so under -0.04em the last glyph ends 2.24 px past its range.
    await page.setContent(`<style>body{margin:0;font:56px/1 sans-serif}.n{letter-spacing:-0.04em}.p{letter-spacing:0.04em}</style>
      <masonry-layout><hui-card><div><div class="n">21.4</div><div class="p">21.4</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [neg, pos] = r.texts;
    const last = await page.evaluate(() => {
      const out = {};
      for (const k of ['n', 'p']) {
        const t = document.querySelector(`.${k}`).firstChild;
        const rg = document.createRange();
        rg.setStart(t, t.textContent.length - 1);
        rg.setEnd(t, t.textContent.length);
        out[k] = rg.getBoundingClientRect().right;
      }
      return out;
    });
    const spacing = 56 * 0.04;
    assert.ok(Math.abs(neg.box.x + neg.box.w - (last.n + spacing)) < 0.05, `${neg.box.x + neg.box.w} against ${last.n + spacing}`);
    // A positive spacing adds to the range, which already holds the glyph: the box is as it was.
    assert.ok(Math.abs(pos.box.x + pos.box.w - last.p) < 0.05, `${pos.box.x + pos.box.w} against ${last.p}`);
  } finally {
    await browser.close();
  }
});

test('visible text: one line cut across nodes, where no character of the last node fits before the "…", reads as one run', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's alert card: its state, " · " and an ha-relative-time in one `white-space: nowrap; text-overflow: ellipsis`
    // span (hui-alert-card.ts, frontend 20261125.1). The box ends where the space after "·" fits before the "…" and
    // the time's first character doesn't: the line keeps "Unavailable · " and the "…" follows it, as GeckoView
    // draws `w150/t-alert-available-to-unavailable`. A line whose first node can't keep a character still shows that
    // node's letters clipped, no "…" (the rule `narrow` checks above).
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.c{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card><div><div class="c" id="alert"><span>Unavailable</span> · <rel-time>1 min. ago</rel-time></div>
      </div></hui-card></masonry-layout>`);
    const want = await page.evaluate(() => {
      const box = document.getElementById('alert');
      const span = box.firstElementChild;
      const sep = span.nextSibling;
      const r = document.createRange();
      r.setStart(span.firstChild, 0);
      r.setEnd(sep, sep.textContent.length);
      const lineEnd = r.getBoundingClientRect().right;
      const m = document.createElement('span');
      m.textContent = '…';
      box.appendChild(m);
      const ell = m.getBoundingClientRect().width;
      m.remove();
      const one = document.createRange();
      one.setStart(document.querySelector('rel-time').firstChild, 0);
      one.setEnd(document.querySelector('rel-time').firstChild, 1);
      // The space fits before the "…", the "1" doesn't: half way between.
      const firstEnd = one.getBoundingClientRect().right;
      box.style.width = `${(lineEnd + firstEnd) / 2 + ell}px`;
      return { lineEnd, ell };
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    // One line, read as one run (the nodes of a cut line are, `group` in the probe): "Unavailable · …", the "…" after
    // the kept space, where the report's line join read three runs before (ParityGates.cutLines still joins those).
    assert.deepEqual(r.texts.map((t) => t.visible), ['Unavailable · …']);
    const [line] = r.texts;
    assert.equal(line.ellipsized, true);
    assert.equal(line.lines, 1);
    // Its box ends where the "…" does: right after the space that fits, the time's "1" not kept.
    assert.ok(Math.abs(line.box.x + line.box.w - (want.lineEnd + want.ell)) < 0.5, `${line.box.x + line.box.w} against ${want.lineEnd + want.ell}`);
  } finally {
    await browser.close();
  }
});

test('visible text: `overflow` clips a block host and not an inline one', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // HA's `#states > div > * { overflow: clip visible }` on an entity row's host: `hui-input-number-entity-row` is
    // `display: block` and clips at its box; `hui-sensor-entity-row` and the script, scene and lock rows have no
    // `:host { display }`, stay inline, and `overflow` doesn't apply to them: their state and button run past the card's
    // padding (the device run draws "Unavailable" and "Activate" whole, a clip would read "Unavaila" and "Activa").
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.row{width:60px}.row > *{overflow:clip visible}.block{display:block}</style>
      <masonry-layout><hui-card><div class="row"><span class="inline"><span style="white-space:nowrap">Unavailable state</span></span></div>
      <div class="row"><div class="block"><span style="white-space:nowrap">Unavailable state</span></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const [inline, block] = r.texts;
    assert.equal(inline.visible, 'Unavailable state');
    assert.ok(block.visible.length < 'Unavailable state'.length, block.visible);
  } finally {
    await browser.close();
  }
});

test('visible text: a text that runs past the screen is read whole, up to its card, as the Vitro dump reads it', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // A card in the screen's last column whose content spills past it (layout-card's `1fr` track at a tile's
    // min-content): the name runs on past the viewport's right edge. VitroDump reads it whole (SlotClip), so the probe
    // does too: with the screen as a clip the web read "Bedroom Strip Acc" against Vitro's whole name (CI, batch 6).
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}</style>
      <masonry-layout><hui-card style="position:absolute;left:300px;top:0;width:90px"><div style="white-space:nowrap">Bedroom Strip Accent</div>
      </hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const right = await page.evaluate(() => {
      const n = document.querySelector('hui-card div').firstChild;
      const range = document.createRange();
      range.selectNodeContents(n);
      return range.getBoundingClientRect().right;
    });
    assert.ok(right > 400, `the name runs past the viewport (${right})`);
    assert.equal(r.texts[0].visible, 'Bedroom Strip Accent');
  } finally {
    await browser.close();
  }
});

test('freeze: endless animations cancelled, the rest finished, and the clock left to the parity extension', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>@keyframes s{to{transform:translateX(-50%)}}#m{animation:s 4s linear infinite}</style>
      <masonry-layout><hui-card><div><span id="m">Kitchen Pendant | Kitchen Pendant |</span></div></hui-card></masonry-layout>`);
    // A probe that doesn't freeze leaves the marquee alone.
    await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(await page.evaluate(() => document.getAnimations().length), 1);
    const before = await page.evaluate(() => Date.now());
    await page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ freeze: true, align: true })})`);
    // The marquee stands at its start (Bubble Card's, as Vitro's BubbleTextLine holds it), and stays there.
    assert.equal(await page.evaluate(() => document.getAnimations().length), 0);
    assert.equal(await page.evaluate(() => getComputedStyle(document.getElementById('m')).transform), 'none');
    // The probe holds no clock: the parity extension holds the page's Date from document start (holdClock), so a
    // capture's probe never moves the time a page already drew.
    await new Promise((r) => setTimeout(r, 30));
    assert.ok(await page.evaluate(() => Date.now()) > before);
  } finally {
    await browser.close();
  }
});

test("freeze: HA's ha-marquee-text, which steps by animation frames, stops at its start", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent('<masonry-layout><hui-card><ha-marquee-text style="display:block;width:80px;overflow:hidden">jeudi 12 novembre 2026</ha-marquee-text></hui-card></masonry-layout>');
    // A stand-in with HA's fields and loop (frontend 20261125.1's `_animate`): a step each frame, a pause at either end.
    await page.evaluate(() => {
      const m = document.querySelector('ha-marquee-text');
      m.attachShadow({ mode: 'open' }).innerHTML = '<div class="marquee-container" style="white-space:nowrap;overflow:hidden"><span class="marquee-text" style="display:inline-block"><slot></slot></span></div>';
      m._textSpan = m.shadowRoot.querySelector('.marquee-text');
      m._position = 0; m._direction = 'left'; m._maxOffset = 100;
      m._animate = () => {
        m._position -= 1;
        m._textSpan.style.transform = `translateX(${m._position}px)`;
        m._animationFrame = requestAnimationFrame(m._animate);
      };
      m._animate();
    });
    await page.waitForFunction(() => document.querySelector('ha-marquee-text')._position < -3);
    // No CSS animation for `freeze` to find: the old probe left it scrolling.
    assert.equal(await page.evaluate(() => document.getAnimations().length), 0);
    await page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ freeze: true })})`);
    const at = () => page.evaluate(() => {
      const m = document.querySelector('ha-marquee-text');
      return [m._position, m._textSpan.style.transform];
    });
    assert.deepEqual(await at(), [0, 'translateX(0px)']);
    await new Promise((r) => setTimeout(r, 200));
    assert.deepEqual(await at(), [0, 'translateX(0px)'], 'and it stays there');
  } finally {
    await browser.close();
  }
});

test("calendars: a month grid's weeks, its \"+N\" links and its scroll, by HA's class names", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent('<hui-grid-section></hui-grid-section><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      // The second section holds the card, as HA nests it: the card's shadow root, ha-full-calendar's own, then
      // FullCalendar's hashed classes beside the ones HA names (`dayRowClass`, `dayCellTopClass`, `moreLinkClass`).
      const root = document.querySelectorAll('hui-grid-section')[1].attachShadow({ mode: 'open' });
      root.innerHTML = '<div class="container"><div class="card"><hui-card><hui-calendar-card></hui-calendar-card></hui-card></div></div>';
      const card = root.querySelector('hui-calendar-card');
      card.attachShadow({ mode: 'open' }).innerHTML = '<ha-card style="display:block;width:200px"><ha-full-calendar></ha-full-calendar></ha-card>';
      const cal = card.shadowRoot.querySelector('ha-full-calendar');
      cal.style.display = 'block';
      const week = (n, link) => `<div class="fc-classic-C1x ha-fc-day-row" style="height:60.4px;overflow:hidden">
          <div class="ha-fc-day-top" style="height:${n}px"></div><div class="ha-fc-day-top" style="height:${n + 1.5}px"></div>
          <div class="ha-fc-day-events"><div class="ha-fc-event ha-fc-dot-event" style="height:3px"></div></div>
          ${link ? '<a class="fc-classic-wsy ha-fc-more-link" style="display:block;margin-top:7px;height:12px"> +1 </a>' : ''}</div>`;
      cal.attachShadow({ mode: 'open' }).innerHTML = `<div class="fc-classic-9yp" style="height:100px;overflow-y:auto">
        ${week(25.19, true)}${week(30.19, false)}${week(30.19, true)}</div>`;
      cal.shadowRoot.querySelector('.fc-classic-9yp').scrollTop = 61;
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.calendars.length, 1);
    const [c] = r.calendars;
    assert.equal(c.section, 1);
    assert.equal(c.rows.length, 3);
    // Each week's box (unrounded) and the bottom of its tallest day top, both in the viewport, as the run reads them.
    assert.ok(Math.abs(c.rows[1].y - c.rows[0].y - 60.4) < 0.02, `${c.rows[1].y - c.rows[0].y}`);
    assert.ok(Math.abs(c.rows[0].dayTop - c.rows[0].y - 25.19 - 26.69) < 0.02, `${c.rows[0].dayTop - c.rows[0].y}`);
    assert.deepEqual(c.links.map((l) => [l.row, l.text]), [[0, '+1'], [2, '+1']]);
    assert.ok(Math.abs(c.links[1].y - c.rows[2].dayTop - 3 - 7) < 0.02, `${c.links[1].y - c.rows[2].dayTop}`);
    assert.deepEqual(c.days.map((d) => d.row), [0, 1, 2]);
    assert.deepEqual(c.events.map((v) => [v.row, v.dot, Math.round(v.h)]), [[0, true, 3], [1, true, 3], [2, true, 3]]);
    assert.ok(Math.abs(c.events[2].y - c.rows[2].dayTop) < 0.02, `${c.events[2].y - c.rows[2].dayTop}`);
    assert.equal(c.scrollers.length, 1);
    assert.equal(c.scrollers[0].top, 61);
    assert.equal(c.scrollers[0].client, 100);
    assert.ok(Math.abs(c.scrollers[0].height - 181.2) < 1, `${c.scrollers[0].height}`);
  } finally {
    await browser.close();
  }
});

test('moreInfo: compact sheet clips group members across a nested ha-card as it scrolls (#2231)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 960, height: 480 }, deviceScaleFactor: 1.5 });
    await page.setContent('<home-assistant></home-assistant><ha-more-info-dialog></ha-more-info-dialog>');
    await page.evaluate(() => {
      const host = document.querySelector('ha-more-info-dialog');
      const drawer = document.createElement('wa-drawer');
      host.attachShadow({ mode: 'open' }).append(drawer);
      const sheet = document.createElement('dialog');
      sheet.open = true;
      sheet.style.cssText = 'position:fixed;left:0;top:48px;width:960px;height:432px;margin:0;padding:0;border:0;overflow:hidden;font:16px/20px sans-serif';
      drawer.attachShadow({ mode: 'open' }).append(sheet);
      const scroller = document.createElement('div');
      scroller.style.cssText = 'height:400px;overflow:auto';
      sheet.append(scroller);
      scroller.append(document.createElement('slot'));
      const info = document.createElement('ha-more-info-info');
      drawer.append(info);
      const card = document.createElement('ha-card');
      card.style.display = 'block';
      info.attachShadow({ mode: 'open' }).append(card);
      for (const [name, height] of [['Study', 432.8], ['Desk', 64], ['Shelf', 64]]) {
        const row = document.createElement('div');
        row.style.height = height + 'px';
        row.textContent = name;
        card.append(row);
      }
      window.scrollMembers = (offset) => { scroller.scrollTop = offset; };
    });
    const labels = async (offset) => {
      await page.evaluate((y) => window.scrollMembers(y), offset);
      const result = await page.evaluate(`(${probeSource(topLevelViewCards)})({moreInfo:'switch.study'})`);
      assert.equal(result.slots[0].mode, 'bottom-sheet');
      return result.texts.map((t) => t.visible);
    };
    assert.deepEqual(await labels(0), ['Study'], 'Desk starts below the viewport at 480.8');
    assert.deepEqual(await labels(36), [], 'inside viewport but below the scroll clip except for a sliver');
    assert.deepEqual(await labels(48), ['Desk'], 'partly visible label with its middle inside');
    assert.deepEqual(await labels(150), ['Desk', 'Shelf'], 'same members scrolled into view');
    await page.evaluate(() => {
      const drawer = document.querySelector('ha-more-info-dialog').shadowRoot.querySelector('wa-drawer');
      const sheet = drawer.shadowRoot.querySelector('dialog');
      sheet.style.height = sheet.firstElementChild.style.height = '600px';
    });
    assert.deepEqual(await labels(0), ['Study'], 'even a scroll container past the viewport cannot expose these labels');
  } finally {
    await browser.close();
  }
});

test("moreInfo: the probe opens HA's More Info as a card's tap does and reads its dialog as the one slot", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 800, height: 600 } });
    // A Sections view with one card, and a made-up `home-assistant` that answers `hass-more-info` as HA's does: an
    // `ha-more-info-dialog` whose shadow tree holds a `wa-dialog` with its `<dialog>`, the content slotted into it.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}</style><home-assistant><hui-sections-view></hui-sections-view></home-assistant>`);
    await page.evaluate(() => {
      const view = document.querySelector('hui-sections-view');
      const sec = document.createElement('hui-grid-section');
      view.appendChild(sec);
      sec.attachShadow({ mode: 'open' }).innerHTML = '<div class="container"><div class="card" style="width:300px;height:80px"><hui-card><div>Kitchen Light</div></hui-card></div></div>';
      document.querySelector('home-assistant').addEventListener('hass-more-info', (e) => {
        window.asked = (window.asked || 0) + 1;
        const mi = document.createElement('ha-more-info-dialog');
        mi.attachShadow({ mode: 'open' }).innerHTML = '<wa-dialog><ha-more-info-info><div>Kitchen Light</div><div>Brightness 80 %</div></ha-more-info-info></wa-dialog>';
        const wa = mi.shadowRoot.querySelector('wa-dialog');
        wa.attachShadow({ mode: 'open' }).innerHTML = '<dialog open style="position:fixed;left:110px;top:40px;width:580px;height:300px;margin:0;padding:0;border:0"><slot></slot></dialog>';
        document.body.appendChild(mi);
        window.entity = e.detail.entityId;
      });
    });
    const probe = (opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
    // Without it, the card is the slot.
    const plain = await probe({});
    assert.equal(plain.slots.length, 1);
    assert.equal(plain.slots[0].w, 300);
    // The first ask opens the dialog, and has no slot yet: HA builds the dialog after the event. The next ask reads it.
    const asking = await probe({ moreInfo: 'light.kitchen' });
    assert.equal(await page.evaluate(() => window.entity), 'light.kitchen');
    assert.equal(asking.slots.length, 0);
    const first = await probe({ moreInfo: 'light.kitchen' });
    assert.equal(first.slots.length, 1);
    assert.deepEqual([first.slots[0].x, first.slots[0].y, first.slots[0].w, first.slots[0].h], [110, 40, 580, 300]);
    assert.equal(first.slots[0].type, 'ha-more-info-dialog');
    assert.equal(first.slots[0].mode, 'dialog');
    // Only the dialog's texts: the card's "Kitchen Light" under it isn't the dialog's.
    assert.deepEqual(first.texts.map((t) => [t.slot, t.visible]), [[0, 'Kitchen Light'], [0, 'Brightness 80 %']]);
    // Open: asked again, it isn't opened again.
    await probe({ moreInfo: 'light.kitchen' });
    assert.equal(await page.evaluate(() => window.asked), 1);
  } finally {
    await browser.close();
  }
});

test("moreInfo: a spinner showing in the dialog is a dialog still loading (dialogPending, #1691)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 800, height: 600 } });
    // An update's More Info fetching its release notes: HA's dialog shows an `ha-spinner` until they come. A card
    // under the dialog with a spinner of its own (outside the dialog's box) isn't the dialog's.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}ha-spinner{display:block;width:40px;height:40px}</style><home-assistant><hui-sections-view></hui-sections-view></home-assistant>`);
    await page.evaluate(() => {
      const view = document.querySelector('hui-sections-view');
      const sec = document.createElement('hui-grid-section');
      view.appendChild(sec);
      sec.attachShadow({ mode: 'open' }).innerHTML = '<div class="container"><div class="card" style="width:100px;height:80px"><hui-card><div>Update</div><ha-spinner></ha-spinner></hui-card></div></div>';
      // A card's spinner right under the dialog's box, behind it: the page's, not the dialog's.
      const under = document.createElement('ha-spinner');
      under.style.cssText = 'position:fixed;left:300px;top:200px;width:40px;height:40px;display:block';
      document.body.appendChild(under);
      document.querySelector('home-assistant').addEventListener('hass-more-info', () => {
        const mi = document.createElement('ha-more-info-dialog');
        mi.attachShadow({ mode: 'open' }).innerHTML = '<wa-dialog><ha-more-info-info><more-info-update><div>Home Assistant Core</div><div id="notes"><ha-spinner style="display:block;width:40px;height:40px"></ha-spinner></div></more-info-update></ha-more-info-info></wa-dialog>';
        const wa = mi.shadowRoot.querySelector('wa-dialog');
        wa.attachShadow({ mode: 'open' }).innerHTML = '<dialog open style="position:fixed;left:200px;top:40px;width:500px;height:300px;margin:0;padding:0;border:0"><slot></slot></dialog>';
        document.body.appendChild(mi);
      });
    });
    const probe = (opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
    // Without a dialog nothing is pending on its account, whatever the cards show (a spinner under the dialog's box
    // included: only the dialog's own subtree counts).
    assert.equal((await probe({})).dialogPending, 0);
    await probe({ moreInfo: 'update.home_assistant_core_update' });
    const loading = await probe({ moreInfo: 'update.home_assistant_core_update' });
    assert.equal(loading.slots.length, 1);
    assert.equal(loading.dialogPending, 1);
    // A spinner that isn't shown doesn't count, nor does one gone once the notes are in.
    await page.evaluate(() => { document.querySelector('ha-more-info-dialog').shadowRoot.querySelector('#notes ha-spinner').style.display = 'none'; });
    assert.equal((await probe({ moreInfo: 'update.home_assistant_core_update' })).dialogPending, 0);
    await page.evaluate(() => { document.querySelector('ha-more-info-dialog').shadowRoot.querySelector('#notes').innerHTML = '<p>Release notes</p>'; });
    const done = await probe({ moreInfo: 'update.home_assistant_core_update' });
    assert.equal(done.dialogPending, 0);
    assert.ok(done.texts.some((t) => t.visible === 'Release notes'));
    // A camera's Talk button turns a spinner for as long as it connects: that state's own look, nothing loading (#3967).
    // Any other spinner of that dialog still counts, one in another button too.
    await page.evaluate(() => {
      const notes = document.querySelector('ha-more-info-dialog').shadowRoot.querySelector('#notes');
      notes.innerHTML = '<more-info-camera></more-info-camera><ha-button><ha-spinner id="other" style="display:none;width:16px;height:16px"></ha-spinner>Install</ha-button>';
      notes.firstChild.attachShadow({ mode: 'open' }).innerHTML = '<div><ha-spinner id="player" style="display:none;width:40px;height:40px"></ha-spinner></div>'
        + '<ha-button><ha-spinner slot="start" style="display:block;width:16px;height:16px"></ha-spinner>Stop talking</ha-button>';
    });
    const pending = async (shown) => {
      await page.evaluate((id) => {
        const notes = document.querySelector('ha-more-info-dialog').shadowRoot.querySelector('#notes');
        for (const e of [notes.querySelector('#other'), notes.firstChild.shadowRoot.querySelector('#player')]) e.style.display = e.id === id ? 'block' : 'none';
      }, shown);
      return (await probe({ moreInfo: 'update.home_assistant_core_update' })).dialogPending;
    };
    assert.equal(await pending('neither'), 0);
    assert.equal(await pending('player'), 1);
    assert.equal(await pending('other'), 1);
  } finally {
    await browser.close();
  }
});

test("text masks: what shows of characters the clip cuts that no run reads (a logbook's last clipped row)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // A list cut 3 px into its second entry, as a w150 logbook cuts its last one: the tops of "12:06:00 AM" show, but
    // every character's middle is past the clip, so no run reads it. Its third entry is past the clip altogether.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.list{height:23px;overflow:hidden;width:200px}</style>
      <masonry-layout><hui-card><div class="list"><div>Off</div><div id="cut">12:06:00 AM</div><div>On</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.deepEqual(r.texts.map((t) => t.visible), ['Off']);
    assert.equal(r.textMasks.length, 1, JSON.stringify(r.textMasks));
    const [mask] = r.textMasks;
    const want = await page.evaluate(() => {
      const range = document.createRange();
      range.selectNodeContents(document.getElementById('cut').firstChild);
      const b = range.getBoundingClientRect();
      return { left: b.left, right: b.right, top: b.top };
    });
    assert.equal(mask.slot, 0);
    // The part of the cut line inside the clip: from the line's top to the list's bottom edge, across its glyphs.
    assert.ok(Math.abs(mask.box.y - want.top) < 0.01, `${mask.box.y} against ${want.top}`);
    assert.ok(Math.abs(mask.box.y + mask.box.h - 23) < 0.01, `${mask.box.y + mask.box.h}`);
    assert.ok(Math.abs(mask.box.x - want.left) < 0.5 && Math.abs(mask.box.x + mask.box.w - want.right) < 0.5, JSON.stringify(mask.box));
  } finally {
    await browser.close();
  }
});

test('text color: what a translucent overlay over the text paints, as HA\'s number buttons lay one over their value', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // ha-control-number-buttons (frontend 20261125.1): `.value` is positioned at z-index 0 and its `:before` fills it
    // with --control-number-buttons-background-color at opacity .2, above the value's text. #e1e1e1 under 20% of
    // #464646 paints #c2c2c2. An overlay under the content (z-index -1), one beside the text, and plain text keep
    // their CSS color.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif;color:rgb(225,225,225);background:#1c1c1c}
      .value{position:relative;z-index:0;width:120px;height:40px;display:flex;align-items:center;justify-content:center}
      .value:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}
      .under:before{z-index:-1}.beside:before{width:10px}</style>
      <masonry-layout><hui-card><div><div class="value"><span>24.0</span></div><div class="value under">19.0</div>
      <div class="value beside">21.5</div><div>Hallway</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const color = Object.fromEntries(r.texts.map((t) => [t.visible, t.color]));
    assert.equal(color['24.0'], 'rgb(194, 194, 194)');
    assert.equal(color['19.0'], 'rgb(225, 225, 225)');
    assert.equal(color['21.5'], 'rgb(225, 225, 225)');
    assert.equal(color.Hallway, 'rgb(225, 225, 225)');
  } finally {
    await browser.close();
  }
});

test('text color: an overlay under a label that is its own stacking context, as HA\'s control buttons draw their label', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // ha-control-button (frontend 20261125.1): `.button` is positioned and its `:before` lays a 20% fill over it, but
    // `.button ::slotted(*)` gives the label `opacity: .95`, which makes it a stacking context of its own, painted after
    // the `:before` in tree order: above the fill. The More Info cover dialog's "Open", "Stop" and "Close" paint #d8d8d8
    // (225 at .95 over the dialog), not #c2c2c2. So does a label that is transformed, or isolated, above a fill.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif;color:rgb(225,225,225);background:#242424}
      .button{position:relative;width:120px;height:40px;display:flex;align-items:center;justify-content:center}
      .button:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}
      .faded{opacity:.95}.moved{transform:translateX(0)}.alone{isolation:isolate}</style>
      <masonry-layout><hui-card><div><div class="button"><span class="faded">Stop</span></div>
      <div class="button"><span class="moved">Open</span></div><div class="button"><span class="alone">Close</span></div>
      <div class="button"><span>Toggle</span></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const color = Object.fromEntries(r.texts.map((t) => [t.visible, t.color]));
    assert.equal(color.Stop, 'rgb(225, 225, 225)');
    assert.equal(color.Open, 'rgb(225, 225, 225)');
    assert.equal(color.Close, 'rgb(225, 225, 225)');
    // A plain span in the same button is under the fill.
    assert.equal(color.Toggle, 'rgb(194, 194, 194)');
  } finally {
    await browser.close();
  }
});

test('text masks: none on a line an ellipsis or a line clamp cuts, where nothing past the "…" is drawn', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // A name cut by an ellipsis in a box with right padding: the characters past the content edge go for the "…", and
    // one of them straddles the padding box's edge, the clip, with its middle past it. None of them is drawn, so no mask
    // may cover that strip: a side that drew text there where the other cut would go unjudged. The same for a block
    // clamped to two lines, whose third line's top peeks under its clip.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}
      .c{width:100px;padding-right:13.3px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
      .l{width:120px;height:43px;display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}</style>
      <masonry-layout><hui-card><div><div class="c">Hallway Ceiling Light Ring</div>
      <div class="l">one two three four five six seven eight nine ten eleven twelve</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.ok(r.texts[0].ellipsized && r.texts[0].visible.endsWith('…'), r.texts[0].visible);
    assert.ok(r.texts[1].ellipsized && r.texts[1].lines === 2, JSON.stringify(r.texts[1]));
    assert.deepEqual(r.textMasks, []);
  } finally {
    await browser.close();
  }
});

// Overlays the probe doesn't model: each keeps its text's CSS color and says why (`paint`), and none is guessed. Each
// page holds one 120 x 40 px box of white text on #242424 under a translucent #464646 fill of the shape the test names,
// and a plain box with the modeled fill, which still blends.
const unmodeled = (name, style, html, why) => test(`text color: ${name} is unknown, and keeps its CSS color`, { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif;color:rgb(225,225,225);background:#242424}
      .b{position:relative;width:120px;height:40px;display:flex;align-items:center;justify-content:center}
      .fill:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}
      ${style}</style>
      <masonry-layout><hui-card><div>${html}<div class="b fill"><span>Plain</span></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const t = r.texts.find((x) => x.visible === 'Test');
    const plain = r.texts.find((x) => x.visible === 'Plain');
    assert.equal(plain.color, 'rgb(194, 194, 194)');
    assert.equal(plain.paint, 'blended');
    assert.equal(t.paint, `unknown: ${why}`);
    assert.equal(t.color, getColor(style));
  } finally {
    await browser.close();
  }
});
// The CSS color a page's `.t` text has: white unless the style gives it one.
const getColor = (style) => (/\.t\{[^}]*color:(rgba\([^)]*\))/.exec(style) || [null, 'rgb(225, 225, 225)'])[1].replace(/,(?=\S)/g, ', ');

unmodeled('a faded text (its element at opacity .9)', '.t{opacity:.9}', '<div class="b fill"><span class="t">Test</span></div>', 'opacity');
unmodeled('an ancestor faded', '.fade{opacity:.9}', '<div class="fade"><div class="b fill"><span>Test</span></div></div>', 'opacity');
unmodeled('a translucent text color under a fill', '.t{color:rgba(225,225,225,0.5)}', '<div class="b fill"><span class="t">Test</span></div>', 'a translucent text color');
unmodeled('two fills over the text (their order unclear)', '.two:after{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(0,0,128);opacity:.3}',
  '<div class="b fill two"><span>Test</span></div>', 'several overlays');
unmodeled('a fill anchored right over part of the box', '.part:before{content:"";position:absolute;top:0;right:0;width:70%;height:100%;background-color:rgb(70,70,70);opacity:.2}',
  '<div class="b part"><span>Test</span></div>', 'a partial fill');
unmodeled('a fill whose owner is static (its containing block is further up)', '.st{position:static}.wrap{position:relative}',
  '<div class="wrap"><div class="b fill st"><span>Test</span></div></div>', 'a static owner');
unmodeled('a relative pseudo-element moved over the text', '.rel:before{content:"";position:relative;display:block;width:120px;height:40px;margin-bottom:-40px;background-color:rgb(70,70,70);opacity:.2}.rel{display:block;position:relative;width:120px;height:40px}',
  '<div class="rel"><span>Test</span></div>', 'a relative pseudo-element');
unmodeled('a transformed owner', '.tf{transform:scale(1.5);transform-origin:0 0}', '<div class="b fill tf"><span>Test</span></div>', 'a transform');
unmodeled('a fill past a positioned box (z-index auto) that holds the text', '.anc{position:relative}.anc:after{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}.pos{position:relative;width:120px;height:40px}',
  '<div class="anc"><div class="pos"><span>Test</span></div></div>', 'past a stacking context');
unmodeled('a fill past a container query box that holds the text', '.anc{position:relative}.anc:after{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}.cq{container-type:inline-size;width:120px;height:40px}',
  '<div class="anc"><div class="cq"><span>Test</span></div></div>', 'past a container');
unmodeled('a fill with a filter', '.flt:before{filter:opacity(0)}', '<div class="b fill flt"><span>Test</span></div>', 'a filter');
unmodeled('a nowrap label that runs past its fill', '.nar{width:20px;justify-content:flex-start}.nar span{white-space:nowrap;flex:none}',
  '<div class="b fill nar"><span>Test</span></div>', 'text past its fill');

test('text color: a hidden fill paints nothing, so the text keeps its CSS color', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // The number buttons' fill with `visibility: hidden`: it keeps its box and draws nothing.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif;color:rgb(225,225,225);background:#242424}
      .value{position:relative;z-index:0;width:120px;height:40px;display:flex;align-items:center;justify-content:center}
      .value:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2}
      .gone:before{visibility:hidden}</style>
      <masonry-layout><hui-card><div><div class="value gone"><span>24.0</span></div><div class="value"><span>19.0</span></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const by = Object.fromEntries(r.texts.map((t) => [t.visible, t]));
    assert.equal(by['24.0'].color, 'rgb(225, 225, 225)');
    assert.equal(by['24.0'].paint, undefined);
    assert.equal(by['19.0'].color, 'rgb(194, 194, 194)');
  } finally {
    await browser.close();
  }
});

test('text masks: a line the clip shows a sliver of keeps no mask past its "…"', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // A list cut 3 px into its second row, a name too long for its 120 px, cut by an ellipsis. The row's tops show,
    // but no character's middle is inside the clip, so the row isn't read; its characters past the "…" aren't drawn,
    // so the mask stops where the "…" begins, short of the clip's right edge.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.list{height:23px;overflow:hidden;width:120px}
      .row{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}</style>
      <masonry-layout><hui-card><div class="list"><div>Off</div><div class="row" id="cut">Hallway ceiling light ring</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.deepEqual(r.texts.map((t) => t.visible), ['Off']);
    assert.equal(r.textMasks.length, 1, JSON.stringify(r.textMasks));
    const ell = await page.evaluate(() => {
      const s = document.createElement('span'); s.textContent = '…'; s.style.cssText = 'position:absolute;white-space:pre';
      document.body.appendChild(s); const w = s.getBoundingClientRect().width; s.remove(); return w;
    });
    const right = r.textMasks[0].box.x + r.textMasks[0].box.w;
    assert.ok(right <= 120 - ell + 0.5, `mask ends at ${right}, the "…" starts by ${120 - ell}`);
  } finally {
    await browser.close();
  }
});

test('text masks: a text cut at its top and its bottom gets a mask for each, not one over the line between', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // Three lines of one text node, 20 px each, scrolled 17 px up in a 30 px box: the first line's bottom and the third
    // line's top show, the second line is read. A mask around both slivers would cover the second line too.
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif}.box{height:30px;overflow:hidden;width:60px}
      .in{margin-top:-17px}</style>
      <masonry-layout><hui-card><div class="box"><div class="in">alpha bravo delta</div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.texts.length, 1);
    assert.equal(r.texts[0].visible, 'bravo');
    const masks = r.textMasks.map((m) => [m.box.y, m.box.y + m.box.h]).sort((a, b) => a[0] - b[0]);
    assert.equal(masks.length, 2, JSON.stringify(r.textMasks));
    assert.ok(masks[0][1] <= 3.5 && masks[1][0] >= 22.5, JSON.stringify(masks));
  } finally {
    await browser.close();
  }
});
unmodeled('a fill clipped away (clip-path)', '.clp:before{clip-path:inset(100%)}', '<div class="b fill clp"><span>Test</span></div>', 'a clip or mask');
unmodeled('a masked fill', '.msk:before{-webkit-mask-image:linear-gradient(transparent,transparent);mask-image:linear-gradient(transparent,transparent)}',
  '<div class="b fill msk"><span>Test</span></div>', 'a clip or mask');
unmodeled('text in a rounded fill\'s corner', '.rnd:before{border-radius:20px}.rnd{justify-content:flex-start;align-items:flex-start}',
  '<div class="b fill rnd"><span>Test</span></div>', 'a rounded corner');

test('text color: a rounded fill still blends text clear of its corners, as HA\'s rounded number buttons are', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    await page.setContent(`<style>body{margin:0;font:16px/20px sans-serif;color:rgb(225,225,225);background:#242424}
      .value{position:relative;z-index:0;width:120px;height:40px;display:flex;align-items:center;justify-content:center}
      .value:before{content:"";position:absolute;top:0;left:0;width:100%;height:100%;background-color:rgb(70,70,70);opacity:.2;border-radius:10px}</style>
      <masonry-layout><hui-card><div><div class="value"><span>24.0</span></div></div></hui-card></masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.texts[0].color, 'rgb(194, 194, 194)');
    assert.equal(r.texts[0].paint, 'blended');
  } finally {
    await browser.close();
  }
});

test('island artwork samples the displayed cover, including high-frequency detail (#3230)', { skip: !run }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const { readFileSync } = await import('node:fs');
  const { runInNewContext } = await import('node:vm');
  const source = readFileSync(new URL('../../../engines/engine-vitro/src/androidTest/assets/parity-extension/content.js', import.meta.url), 'utf8');
  const script = runInNewContext('(' + source.slice(source.indexOf('function islandReport('), source.lastIndexOf('})();')).trim() + ')');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage({ deviceScaleFactor: 1.5 });
  await page.setContent('<mini-media-player></mini-media-player>');
  await page.evaluate(() => {
    window.__vitroIsland = { settled: true };
    window.fetch = async (_, options) => { window.report = JSON.parse(options.body).state; };
    const canvas = document.createElement('canvas');
    canvas.width = 480;
    canvas.height = 240;
    const ctx = canvas.getContext('2d');
    // A square cover crops the two red edges. Each displayed pixel covers four black and white stripes.
    ctx.fillStyle = 'red';
    ctx.fillRect(0, 0, 480, 240);
    for (let x = 120; x < 360; x++) {
      ctx.fillStyle = x % 2 ? 'white' : 'black';
      ctx.fillRect(x, 0, 1, 240);
    }
    const thumbnail = 'url(' + canvas.toDataURL() + ')';
    const card = document.querySelector('mini-media-player');
    Object.assign(card, { config: {}, picture: '/album.png', player: { hasArtwork: true, picture: '/album.png' }, thumbnail });
    const art = document.createElement('div');
    art.className = 'entity__artwork';
    art.style.cssText = 'width:40px;height:40px;background:' + thumbnail + ' center/cover';
    card.attachShadow({ mode: 'open' }).append(art);
  });
  await page.addScriptTag({ content: script('http://homeassistant.local', 'sample') });
  await page.waitForFunction(() => window.report?.thumbnails.length, null, { timeout: 4000 });
  const samples = await page.evaluate(() => window.report.thumbnails);
  for (const { rgb } of samples) {
    for (const shift of [0, 8, 16]) assert.ok(Math.abs(((rgb >> shift) & 255) - 128) < 8, 'downsampled stripes are grey');
  }
  assert.equal(new Set(samples.map(({ x, y }) => x + ',' + y)).size, 5);

  // The same decoded image moves behind the controls. Ignore the fading old cover and static background.
  for (const mode of ['cover', 'material', 'full-cover', 'full-cover-fit']) {
    const r = await page.evaluate((mode) => {
      const card = document.querySelector('mini-media-player');
      card.config.artwork = mode;
      card.backgroundColor = 'rgb(0, 0, 0)';
      card.shadowRoot.innerHTML = '<style>.cover { width:40px;height:40px } .cover:before { background:rgba(0,0,0,0.5);content:"" }</style>' +
        '<div class="entity__icon"></div><div class="cover --prev"></div><div class="cover --bg"></div><div class="cover"></div>';
      const el = card.shadowRoot.querySelector('.cover:last-child');
      el.style.backgroundImage = card.thumbnail;
      el.style.backgroundSize = mode === 'full-cover-fit' ? 'contain' : 'cover';
      window.report = null;
      const { x, width } = el.getBoundingClientRect();
      return { x, width };
    }, mode);
    await page.waitForFunction(() => window.report, null, { timeout: 4000 });
    const state = await page.evaluate(() => window.report);
    assert.equal(state.thumbnails.length, 0);
    assert.equal(state.covers?.length, 1, mode + ' reports its active cover');
    const [patches] = state.covers;
    assert.ok(patches.length >= 5);
    for (const { x, rgb } of patches) {
      const expected = mode === 'cover' ? 64 : mode === 'material' ? 128 * (x - r.x) / r.width : 128;
      assert.ok(Math.abs((rgb & 255) - expected) < 8, mode + ' includes the overlay');
    }
  }
});

test("icons and switches: each slot's svg and switch boxes in device px, unrounded, with their slot, and none without one (#3277)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 }, deviceScaleFactor: 1.5 });
    await page.setContent('<style>body{margin:0}</style><div style="height:10.4px"></div><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
      root.innerHTML = `<style>.card{position:relative;display:block}</style><div class="container"><div class="card"><hui-card>
        <x-card style="display:block;position:relative;height:56px;padding:8.2px 10px"><ha-tile-icon><ha-state-icon></ha-state-icon></ha-tile-icon>
        <ha-svg-icon style="display:none"></ha-svg-icon><ha-svg-icon class="bare" style="display:block;position:absolute;top:0;left:60px;width:24px;height:24px"></ha-svg-icon>
        <ha-switch class="bare" style="display:block;position:absolute;top:0;left:100px;width:40px;height:20px"></ha-switch><ha-switch style="display:block;position:absolute;top:40.3px;left:10px;width:40px"></ha-switch>
        </x-card></hui-card></div></div>`;
      // An icon without its svg and a switch without its track (not rendered yet) get empty shadow roots.
      root.querySelectorAll('.bare').forEach((e) => e.attachShadow({ mode: 'open' }));
      root.querySelector('ha-switch:not(.bare)').attachShadow({ mode: 'open' }).innerHTML =
        '<label><span class="switch" style="display:flow-root;width:32px;height:18px;margin-left:4px"><span class="thumb" style="display:block;width:14px;height:14px;margin:2px"></span></span></label>';
      const state = root.querySelector('ha-state-icon').attachShadow({ mode: 'open' });
      state.innerHTML = '<ha-svg-icon style="display:inline-flex;width:24px;height:24px"></ha-svg-icon>';
      state.querySelector('ha-svg-icon').attachShadow({ mode: 'open' }).innerHTML =
        '<svg viewBox="0 0 24 24" width="100%" height="100%" style="display:block"><path d="M0 0h24v24H0z"></path></svg>';
    });
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.slots.length, 1);
    // The hidden icon isn't drawn, and the bare icon and switch have no inner box: none of them is listed, and no
    // host box stands in for them.
    assert.equal(r.icons.length, 1, JSON.stringify(r.icons));
    const [icon] = r.icons;
    assert.equal(icon.slot, 0);
    assert.equal(icon.holder, 'ha-state-icon');
    assert.equal(icon.w, 36);
    assert.equal(icon.h, 36);
    // 10.4 + 8.2 CSS px down, at 1.5: 27.9 device px, not rounded to a whole one.
    assert.ok(Math.abs(icon.y - 27.9) < 0.05, `y ${icon.y}`);
    assert.ok(Math.abs(icon.x - 15) < 0.05, `x ${icon.x}`);
    // The switch: its track and thumb, the same way. 10.4 + 40.3 CSS px down: 76.05 device px.
    assert.equal(r.switches.length, 1, JSON.stringify(r.switches));
    const [toggle] = r.switches;
    assert.equal(toggle.slot, 0);
    assert.deepEqual([toggle.track.w, toggle.track.h, toggle.thumb.w, toggle.thumb.h], [48, 27, 21, 21]);
    assert.ok(Math.abs(toggle.track.y - 76.05) < 0.05, `track y ${toggle.track.y}`);
    assert.ok(Math.abs(toggle.thumb.y - toggle.track.y - 3) < 0.05, `thumb y ${toggle.thumb.y}`);
    assert.ok(Math.abs(toggle.track.x - 21) < 0.05, `track x ${toggle.track.x}`);
  } finally {
    await browser.close();
  }
});

test('align: a tile cell keeps its exact top, every other cell moves to a whole device pixel, beside either sidebar (#3277, #2913)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    // #3277's screens at both sidebar widths: HA's narrow sidebar (56 px) and its expanded one (256 px), each a
    // fraction past a whole device px so the cells start between pixels across as well as down.
    for (const sidebar of [56, 256]) {
      const page = await browser.newPage({ viewport: { width: 400 + sidebar, height: 400 }, deviceScaleFactor: 1.5 });
      await page.setContent('<style>body{margin:0}.row{display:flex}.side{flex:none}.main{flex:1}</style>' +
        '<div class="row"><div class="side"></div><div class="main"><div style="height:10.3px"></div><hui-grid-section></hui-grid-section></div></div>');
      await page.evaluate((w) => {
        document.querySelector('.side').style.width = `${w + 0.3}px`;
        const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
        const css = document.createElement('style');
        css.textContent = '.card{position:relative;display:block}';
        const container = document.createElement('div');
        container.className = 'container';
        for (const [name, height] of [['hui-tile-card', 56], ['x-card', 40]]) {
          const cell = document.createElement('div');
          cell.className = 'card';
          const card = document.createElement('hui-card');
          const inner = document.createElement(name);
          inner.style.cssText = `display:block;height:${height}px`;
          card.append(inner);
          cell.append(card);
          container.append(cell);
        }
        root.append(css, container);
      }, sidebar);
      const probe = (o) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(o)})`);
      const frac = (v) => Math.abs(v * 1.5 - Math.round(v * 1.5));
      const r = await probe({ align: true });
      assert.equal(r.slots.length, 2);
      const [tile, other] = r.slots;
      assert.equal(tile.type, 'hui-tile-card');
      // 10.3 CSS px down, 15.45 device px, and (sidebar + 0.3) across: Vitro places a tile from that exact origin, so it
      // stays there both ways.
      assert.ok(frac(tile.y) > 0.4, `sidebar ${sidebar}: the tile keeps its fraction down: ${tile.y * 1.5}`);
      assert.ok(frac(tile.x) > 0.4, `sidebar ${sidebar}: the tile keeps its fraction across: ${tile.x * 1.5}`);
      // 66.3 CSS px down, 99.45 device px: moved to a whole one both ways, as before.
      assert.ok(frac(other.y) < 0.02, `sidebar ${sidebar}: the other card is aligned down: ${other.y * 1.5}`);
      assert.ok(frac(other.x) < 0.02, `sidebar ${sidebar}: the other card is aligned across: ${other.x * 1.5}`);
      assert.equal(r.alignedCards, 1);
      await page.close();
    }
  } finally {
    await browser.close();
  }
});

test('align: a bare tile keeps its exact top; a stack, stack-in-card, grid or conditional holding tiles is aligned, as one without (#3277, #3298)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 600 }, deviceScaleFactor: 1.5 });
    await page.setContent('<style>body{margin:0}</style><div style="height:10.3px"></div><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      // A stack's cards sit in its shadow root, each in its hui-card, as HA renders them. Built node by node.
      const el = (name, style, ...kids) => {
        const e = document.createElement(name);
        if (style) e.style.cssText = style;
        e.append(...kids);
        return e;
      };
      const tileCard = () => el('hui-card', '', el('hui-tile-card', 'display:block;height:56px'));
      const heading = () => el('hui-card', '', el('hui-heading-card', 'display:block;height:40px'));
      const stack = (...cards) => holder('hui-vertical-stack-card', ...cards);
      // A container card that draws its cards in its shadow root: a stack, horizontal or vertical, or a grid.
      const holder = (name, ...cards) => {
        const s = el(name, 'display:block');
        const inner = el('div', '', ...cards);
        inner.id = 'root';
        s.attachShadow({ mode: 'open' }).append(inner);
        return s;
      };
      const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
      const css = document.createElement('style');
      css.textContent = '.card{position:relative;display:block}';
      const container = el('div', '');
      container.className = 'container';
      root.append(css, container);
      // stack-in-card draws its cards in a vertical stack of its own.
      const stackInCard = (...cards) => el('vertical-stack-in-card', 'display:block', stack(...cards));
      // A conditional card holds its card in its light tree: the cell's first hui-card is the conditional's own, so its
      // own card is read as the conditional, not the tile inside it.
      const conditional = (card) => el('hui-conditional-card', 'display:block', card);
      const cells = [el('hui-card', '', el('hui-tile-card', 'display:block;height:56px')), el('hui-card', '', stackInCard(tileCard(), tileCard())),
        el('hui-card', '', stack(tileCard(), heading())), el('hui-card', '', stack(heading())),
        el('hui-card', '', holder('hui-horizontal-stack-card', tileCard())), el('hui-card', '', holder('hui-grid-card', tileCard())),
        el('hui-card', '', conditional(tileCard()))];
      for (const card of cells) {
        const cell = el('div', '', card);
        cell.className = 'card';
        container.append(cell);
      }
    });
    const probe = (o) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(o)})`);
    const frac = (v) => Math.abs(v * 1.5 - Math.round(v * 1.5));
    const r = await probe({ align: true });
    assert.equal(r.slots.length, 7);
    const [bare, inCard, mixed, plain, row, grid, cond] = r.slots;
    assert.deepEqual(r.slots.map((s) => s.type), ['hui-tile-card', 'vertical-stack-in-card', 'hui-vertical-stack-card', 'hui-vertical-stack-card',
      'hui-horizontal-stack-card', 'hui-grid-card', 'hui-conditional-card']);
    // 10.3 CSS px down, 15.45 device px: a tile that is the cell's own card, placed from that exact top, stays there.
    assert.ok(frac(bare.y) > 0.4, `the bare tile keeps its fraction: ${bare.y * 1.5}`);
    // The containers move to a whole px, tiles inside or not: their own title and rows don't follow the exact top yet
    // (#2913), so #3298's w150 vertical-stack-in-card-nested went red at a 0.4 fraction its screen's packing gave it.
    for (const [name, s] of [['the stack-in-card of tiles', inCard], ['the stack of a tile and a heading', mixed], ['the stack without a tile', plain],
      ['the horizontal stack of a tile', row], ['the grid of a tile', grid], ['the conditional tile', cond]]) {
      assert.ok(frac(s.y) < 0.02, `${name} is aligned: ${s.y * 1.5}`);
    }
    assert.equal(r.alignedCards, 6);
    assert.deepEqual(r.slots.map((s) => s.wholeTop), [undefined, true, true, true, true, true, true]);
  } finally {
    await browser.close();
  }
});

test('align: a cell aligned on an earlier probe that now holds a tile gets its exact top back (#3298)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 }, deviceScaleFactor: 1.5 });
    await page.setContent('<style>body{margin:0}</style><div style="height:10.3px"></div><hui-grid-section></hui-grid-section>');
    await page.evaluate(() => {
      const root = document.querySelector('hui-grid-section').attachShadow({ mode: 'open' });
      const css = document.createElement('style');
      css.textContent = '.card{display:block}';
      const container = document.createElement('div');
      container.className = 'container';
      const cell = document.createElement('div');
      cell.className = 'card';
      const card = document.createElement('hui-card');
      const other = document.createElement('x-card');
      other.style.cssText = 'display:block;height:40px';
      card.append(other);
      cell.append(card);
      container.append(cell);
      root.append(css, container);
    });
    const probe = (o) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(o)})`);
    const frac = (v) => Math.abs(v * 1.5 - Math.round(v * 1.5));
    const cellStyle = () => page.evaluate(() => {
      const c = document.querySelector('hui-grid-section').shadowRoot.querySelector('.card');
      return { top: c.style.top, left: c.style.left, position: c.style.position };
    });
    const first = await probe({ align: true });
    assert.equal(first.alignedCards, 1);
    assert.ok(frac(first.slots[0].y) < 0.02, `aligned first: ${first.slots[0].y * 1.5}`);
    assert.equal((await cellStyle()).position, 'relative');
    // The same cell now holds a tile (HA swaps a card's element in place, as a conditional card does).
    await page.evaluate(() => {
      const card = document.querySelector('hui-grid-section').shadowRoot.querySelector('hui-card');
      const tile = document.createElement('hui-tile-card');
      tile.style.cssText = 'display:block;height:56px';
      card.replaceChildren(tile);
    });
    const again = await probe({ align: true });
    assert.equal(again.alignedCards, 0);
    // Back at 10.3 CSS px, 15.45 device px, with nothing the first probe wrote left on it.
    assert.ok(frac(again.slots[0].y) > 0.4, `the tile cell keeps its fraction: ${again.slots[0].y * 1.5}`);
    assert.deepEqual(await cellStyle(), { top: '', left: '', position: '' });
  } finally {
    await browser.close();
  }
});

test('visible text: a nested ha-card is clipped by an outer ha-card with overflow hidden', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    // Mimics hui-picture-elements-card (<ha-card overflow:hidden>) containing a hui-error-card
    // (<ha-card>) placed half past the outer card's left edge, plus a second card whose outer
    // <ha-card> does not clip (`overflow: visible`), and a position:fixed element inside a clipping card.
    await page.setContent(`<style>
      body{margin:0;font:16px/20px sans-serif}
      ha-card{display:block;position:relative}
      .outer-clip{width:120px;height:60px;margin-left:100px;overflow:hidden}
      .outer-open{width:120px;height:60px;margin-left:100px;margin-top:20px;overflow:visible}
      .inner{position:absolute;left:-60px;top:10px;width:160px;white-space:nowrap}
      .pinned{position:fixed;left:10px;top:200px;white-space:nowrap}
    </style>
    <masonry-layout>
      <hui-card id="clipped"><ha-card class="outer-clip"><div class="inner"><ha-card>Configuration error</ha-card></div><div class="pinned"><ha-card>Pinned label</ha-card></div></ha-card></hui-card>
      <hui-card id="open"><ha-card class="outer-open"><div class="inner"><ha-card>Unclipped label</ha-card></div></ha-card></hui-card>
    </masonry-layout>`);
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    const byRaw = new Map(r.texts.map((t) => [t.text, t.visible]));
    const clippedVis = byRaw.get('Configuration error');
    assert.ok(clippedVis && clippedVis.endsWith('error'), `expected clipped error text in ${JSON.stringify(r.texts)}`);
    assert.notEqual(clippedVis, 'Configuration error', 'outer ha-card overflow:hidden clips text hanging past its left edge');
    assert.equal(byRaw.get('Pinned label'), 'Pinned label', 'position:fixed inside outer ha-card is not clipped by it');
    assert.equal(byRaw.get('Unclipped label'), 'Unclipped label', 'outer ha-card overflow:visible leaves nested ha-card text whole');
  } finally {
    await browser.close();
  }
});

test("the Media page: a card's name under the end of its list isn't read (#1736)", { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 400, height: 400 } });
    const read = async (tag) => {
      await page.setContent('<style>body{margin:0;font:16px/20px sans-serif}</style><home-assistant></home-assistant>');
      await page.evaluate((name) => {
        const add = (into, what, css, words = '') => {
          const el = document.createElement(what);
          el.style.cssText = css;
          el.textContent = words;
          into.append(el);
          return el;
        };
        const inside = add(document.body, name, 'display:block;height:400px').attachShadow({ mode: 'open' });
        const list = add(inside, 'div', 'height:240px;overflow:auto');
        for (const album of ['Album 1', 'Album 2', 'Album 3']) add(list, 'ha-card', 'display:block;height:60px;padding-top:40px', album);
        add(inside, 'div', '', 'Song one');
      }, tag);
      const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({ panel: '/${tag.replace('ha-panel-', '')}' })`);
      return r.texts.map((t) => t.visible);
    };
    // The third name's middle is at 250, past the list's end at 240.
    assert.deepEqual(await read('ha-panel-media-browser'), ['Album 1', 'Album 2', 'Song one']);
    assert.deepEqual(await read('ha-panel-other'), ['Album 1', 'Album 2', 'Album 3', 'Song one'], 'other pages are read as before');
  } finally {
    await browser.close();
  }
});

test("a panel view's card that drew without its layout is told again, and the page waits for it (#4404)", { skip: !run }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage({ viewport: { width: 700, height: 900 } });
  await page.setContent('<style>body{margin:0;height:900px}</style><hui-panel-view style="display:block;height:100%"></hui-panel-view>');
  await page.evaluate(() => {
    // The energy sankey's own rules: 400 px, or its panel's height once it has drawn with `layout: panel`.
    const define = (tag, declares) => customElements.define(tag, class extends HTMLElement {
      static elementProperties = new Map(declares ? [['layout', {}]] : []);
      isUpdatePending = false;
      drawn = 0;
      connectedCallback() { this.attachShadow({ mode: 'open' }).innerHTML = '<style>:host{display:block;height:100%}ha-card{display:block;height:400px}ha-card.is-panel{height:100%}</style><ha-card></ha-card>'; }
      requestUpdate() {
        this.isUpdatePending = true;
        setTimeout(() => { this.drawn++; this.shadowRoot.querySelector('ha-card').className = this.layout === 'panel' ? 'is-panel' : ''; this.isUpdatePending = false; }, 50);
      }
    });
    define('sankey-like', true);
    define('own-idea', false);
    const root = document.querySelector('hui-panel-view').attachShadow({ mode: 'open' });
    for (const tag of ['sankey-like', 'own-idea']) {
      const card = document.createElement('hui-card');
      card.style.cssText = 'display:block;height:100%';
      card.layout = 'panel';
      card.appendChild(document.createElement(tag));
      root.append(card);
    }
  });
  const probe = (o) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(o)})`);
  const state = () => page.evaluate(() => [...document.querySelector('hui-panel-view').shadowRoot.querySelectorAll('hui-card')].map((c) => {
    const e = c.firstElementChild;
    return [e.localName, e.shadowRoot.querySelector('ha-card').clientHeight, e.drawn];
  }));
  assert.deepEqual(await state(), [['sankey-like', 400, 0], ['own-idea', 400, 0]]);
  assert.equal((await probe({})).chartsPending, 1, 'the page waits');
  await page.waitForTimeout(120);
  assert.equal((await probe({})).chartsPending, 0);
  assert.equal((await probe({ freeze: true })).chartsPending, 0);
  // Drawn once more, at the panel's height; a card without a layout of its own is left alone.
  assert.deepEqual(await state(), [['sankey-like', 900, 1], ['own-idea', 400, 0]]);
});

test('visible text: one that an opaque shape hides whole is marked, one that shows at all is not (#1736)', { skip: !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it' }, async (t) => {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  t.after(() => browser.close());
  const page = await browser.newPage({ viewport: { width: 500, height: 300 } });
  const covered = async (style, below = false) => {
    const number = '<span style="position:absolute;left:100px;top:100px;font:12px/20px sans-serif">12</span>';
    const shape = `<div style="position:absolute;left:60px;top:90px;width:120px;height:48px;${style}"></div>`;
    await page.setContent(`<style>body{margin:0}</style><home-assistant></home-assistant><masonry-layout><hui-card><ha-card style="display:block;position:relative;width:400px;height:200px">${below ? shape + number : number + shape}</ha-card></hui-card></masonry-layout>`);
    const dump = await page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ referenceBatch: 'b001' })})`);
    const text = dump.texts.find((x) => x.visible === '12');
    assert.ok(text, `the text stays: ${style}`);
    return text.covered === true;
  };
  assert.equal(await covered('background:#00f;border-radius:24px'), true);
  assert.equal(await covered('background:#00f'), true);
  assert.equal(await covered('background:#00f;border-radius:24px', true), false, 'under the text');
  assert.equal(await covered('background:#00f;left:105px'), false, 'in part');
  assert.equal(await covered('background:#00f;border-radius:24px;left:98px'), false, 'in the round corner');
  assert.equal(await covered('background:rgba(0,0,255,.5)'), false, 'see-through');
  assert.equal(await covered('background:#00f;opacity:.5'), false, 'faded');
  assert.equal(await covered('background:linear-gradient(90deg,#00f,transparent)'), false, 'a gradient');
  assert.equal(await covered('background:#00f;visibility:hidden'), false, 'hidden');
  // Its box covers the text, its paint may not.
  assert.equal(await covered('background:#00f;background-clip:content-box;padding:8px;box-sizing:border-box'), false, 'only its content is filled');
  assert.equal(await covered('background:#00f;background-clip:padding-box;border:6px solid transparent;box-sizing:border-box'), false, 'its border is clear');
  assert.equal(await covered('background:#00f;clip:rect(0 80px 48px 0)'), false, 'clipped');
  assert.equal(await covered('background:#00f;rotate:2deg'), false, 'turned');
  assert.equal(await covered('background:#00f;scale:1.2'), false, 'scaled');
});
