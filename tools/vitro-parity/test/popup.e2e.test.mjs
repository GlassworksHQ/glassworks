// The device probe's pop-up step (lib/devicepage.mjs, popUpState) against the real Bubble Card on HA's own frontend: it
// follows a pop-up's `#hash` as a link does and reads the open pop-up as the screen's one slot, in both of Bubble's
// formats (its own `cards`, and the older one, first in a vertical stack that holds the content).
//
// Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
//
// Touches: the fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium; the pinned frontend and
// Bubble Card from ~/.cache/glassworks-perf (downloaded on first use). Writes nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFake } from '../lib/fake.mjs';
import { probeActions, probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const skip = process.env.GW_VITRO_DEVICEPAGE_E2E !== '1' && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const popUp = (hash, name, extra = {}) => ({ type: 'custom:bubble-card', card_type: 'pop-up', hash, name, icon: 'mdi:fridge', ...extra });
const inside = (content) => ({ type: 'markdown', content });
const CARDS = [
  { type: 'markdown', content: 'On the dashboard' },
  popUp('#kitchen', 'Kitchen', { cards: [inside('Kitchen lights')] }),
  { type: 'vertical-stack', cards: [popUp('#garage', 'Garage'), inside('Garage door')] },
  popUp('#attic', 'Attic', { cards: Array.from({ length: 30 }, (_, i) => inside(`Attic ${i}`)) }),
];

/**
 * What is drawn over the middle of the pop-up in [slot], runs in the page: every element above it, those that let
 * touches through too (`pointer-events: none`), which the probe's own check can't see. An element with nothing to paint is
 * looked past: HA keeps an empty layer over every page for its winter effect (`ha-snowflakes`).
 */
function drawnOver(slot) {
  const roots = [document];
  for (let i = 0; i < roots.length; i++) for (const e of roots[i].querySelectorAll('*')) if (e.shadowRoot) roots.push(e.shadowRoot);
  const sheet = new CSSStyleSheet();
  sheet.replaceSync('*, *::before { pointer-events: auto !important; }');
  for (const r of roots) r.adoptedStyleSheets = [...r.adoptedStyleSheets, sheet];
  const paints = (e) => {
    const st = getComputedStyle(e);
    return !/^(rgba\(.*, 0\)|transparent)$/.test(st.backgroundColor) || st.backgroundImage !== 'none' || st.boxShadow !== 'none' || parseFloat(st.borderTopWidth) > 0
      || ['svg', 'path', 'img', 'canvas', 'video'].includes(e.localName) || [...e.childNodes].some((n) => n.nodeType === 3 && n.data.trim());
  };
  const top = (root, x, y) => {
    for (const e of root.elementsFromPoint(x, y)) {
      if (e.getRootNode() !== root) continue;
      const hit = (e.shadowRoot && top(e.shadowRoot, x, y)) || (paints(e) && e);
      if (hit) return hit;
    }
    return null;
  };
  const out = new Set();
  for (let y = slot.y + 60; y < Math.min(slot.y + slot.h, innerHeight) - 20; y += 40) {
    for (let x = slot.x + 60; x < slot.x + slot.w - 60; x += 40) {
      const hit = top(document, x, y);
      let inside = false;
      for (let e = hit; e; e = e.assignedSlot || e.parentElement || e.getRootNode().host) if (e.classList?.contains('bubble-pop-up')) inside = true;
      if (!inside && hit) out.add(hit.localName + (hit.id ? `#${hit.id}` : '') + (typeof hit.className === 'string' && hit.className ? `.${hit.className}` : ''));
    }
  }
  for (const r of roots) r.adoptedStyleSheets = r.adoptedStyleSheets.filter((x) => x !== sheet);
  return [...out];
}

test('the device probe opens a Bubble pop-up by its hash and reads it alone, in both formats', { skip }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const fake = await startFake(ROOT, CORPUS, { cards: CARDS });
  let browser;
  try {
    browser = await launch(); // one that doesn't start still stops the fake
    const page = await browser.newPage({ viewport: { width: 1080, height: 720 }, deviceScaleFactor: 1.5 });
    await page.addInitScript(({ origin }) => {
      if (location.origin !== origin) return;
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: `${origin}/`, expires: Date.now() + 1e12, refresh_token: 'probe' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
    }, { origin: fake.origin });
    await page.goto(fake.origin + fake.path);
    const probe = (popup, freeze = false) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ ...probeActions(freeze, {}, popup), ...(popup ? { popup } : {}) })})`);
    const settled = async (popup, ok) => {
      let r;
      for (const until = Date.now() + 60000; Date.now() < until;) {
        r = await probe(popup);
        if (ok(r)) return r;
        await page.waitForTimeout(250);
      }
      assert.fail(`${popup || 'the view'} never settled: ${JSON.stringify({ slots: r.slots, texts: r.texts.map((t) => t.visible), at: page.url() })}`);
    };
    await settled(null, (r) => r.texts.some((t) => t.visible === 'On the dashboard'));
    for (const [hash, name, content, other] of [['#kitchen', 'Kitchen', 'Kitchen lights', 'Garage door'], ['#garage', 'Garage', 'Garage door', 'Kitchen lights']]) {
      const open = await settled(hash, (r) => r.slots.length === 1 && r.texts.some((t) => t.visible === content));
      assert.equal(new URL(page.url()).hash, hash);
      const [slot] = open.slots;
      assert.equal(slot.type, 'bubble-pop-up');
      assert.ok(!('column' in slot), 'the masonry column of a card behind it');
      assert.ok(slot.w > 300 && slot.h > 300, JSON.stringify(slot));
      const texts = open.texts.filter((t) => t.slot === 0).map((t) => t.visible);
      assert.ok(texts.includes(name) && texts.includes(content), texts.join(', '));
      assert.ok(!open.texts.some((t) => t.visible === other || t.visible === 'On the dashboard'), 'only the open pop-up has texts');
      assert.deepEqual(open.regions.map((g) => g.name), ['popup']);
      assert.deepEqual(open.texts.filter((t) => t.faded).map((t) => t.visible), [], 'its fade is off at rest, so every text is weighed');
      // It stays open while the run looks again, past the time the link is asked for again, and through a capture. Bubble's
      // notice about its older format comes up in that time (2 s after the cards), and goes.
      await page.waitForTimeout(5500);
      await settled(hash, (r) => r.slots.length === 1);
      await page.waitForTimeout(500);
      const capture = await probe(hash, true);
      assert.deepEqual([capture.slots.length, capture.popUpCover], [1, null]);
      assert.deepEqual(await page.evaluate(drawnOver, capture.slots[0]), [], 'something is drawn over the pop-up');
      // What HA lays over a page is named, and the pop-up isn't read under it.
      await page.evaluate(() => document.querySelector('home-assistant').dispatchEvent(new CustomEvent('hass-notification', { detail: { message: 'Over the pop-up', duration: -1, dismissable: true } })));
      const covered = await settled(hash, (r) => r.popUpCover);
      assert.match(covered.popUpCover, /toast/);
      assert.equal(covered.slots.length, 0);
      assert.match((await page.evaluate(drawnOver, capture.slots[0])).join(' '), /toast/, 'the check above sees what is drawn on top');
      await page.reload();
      await settled(null, (r) => r.texts.some((t) => t.visible === 'On the dashboard'));
    }
    // A pop-up taller than the screen: only what shows of it is read, scrolled or not.
    const long = await settled('#attic', (r) => r.slots.length === 1 && r.texts.some((t) => t.visible === 'Attic 0'));
    const read = (r) => r.texts.filter((t) => t.slot === 0 && /^Attic \d/.test(t.visible)).map((t) => Number(t.visible.slice(6)));
    const [slot] = long.slots;
    const top = read(long);
    assert.ok(top.length > 3 && top.length < 20, `cards 0 to ${top.at(-1)}`);
    assert.deepEqual(top, top.map((_, i) => i), 'the first ones, without a gap');
    assert.ok(long.texts.every((t) => t.box.y < slot.y + slot.h), 'nothing below its bottom edge');
    assert.ok(long.texts.filter((t) => t.faded).every((t) => t.box.y + t.box.h > slot.y + slot.h - 60 * 1.5), 'only its last rows are under its fade');
    await page.evaluate(() => {
      const all = (root) => [...root.querySelectorAll('*')].flatMap((e) => [e, ...(e.shadowRoot ? all(e.shadowRoot) : [])]);
      const open = all(document).find((e) => e.classList.contains('bubble-pop-up') && e.classList.contains('is-popup-opened'));
      const scroller = [open, ...all(open)].find((e) => e.scrollHeight > e.clientHeight + 200 && /auto|scroll/.test(getComputedStyle(e).overflowY));
      scroller.scrollTop = scroller.scrollHeight;
    });
    const end = read(await settled('#attic', (r) => read(r).includes(29)));
    assert.ok(!end.includes(0), 'nor above its scroller');
  } finally {
    await browser?.close();
    fake.stop();
  }
});
