// The device probe's masonry check (lib/devicepage.mjs, masonrySettle), in headless Chromium on a made-up page: a
// stand-in `hui-masonry-view` that places its cards as HA's does (first column under 5, else the shortest; a size that
// answers past 500 ms counts as 1) and lays them out again when a card fires `card-updated`, as `hui-view` has it.
// Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

// Five cards of sizes 6, 3, 4, 2 and 2 in three columns: [0], [1, 2], [3, 4]. With the first card's size late (1):
// [0, 1, 2], [3, 4].
const PAGE = `<script>
  customElements.define('hui-masonry-view', class extends HTMLElement {
    constructor() {
      super();
      this.attachShadow({ mode: 'open' }).innerHTML = '<div id="columns" style="display:flex"></div>';
      this._columns = 3;
      this._iteration = 0;
    }
    get cards() { return this._cards; }
    set cards(v) { this._cards = v; this._createColumns(); }
    async _createColumns() {
      const iteration = ++this._iteration;
      const root = this.shadowRoot.getElementById('columns');
      const n = Math.min(this._columns, this._cards.length);
      while (root.children.length < n) { const c = document.createElement('div'); c.className = 'column'; c.style.flex = '1'; root.appendChild(c); }
      const sizes = new Array(n).fill(0);
      const counts = new Array(n).fill(0);
      for (const card of this._cards) {
        const size = await Promise.race([card._element.getCardSize(), new Promise((ok) => setTimeout(() => ok(1), 500))]);
        if (iteration !== this._iteration) return;
        let min = 0;
        for (let i = 0; i < sizes.length; i++) { if (sizes[i] < 5) { min = i; break; } if (sizes[i] < sizes[min]) min = i; }
        sizes[min] += size;
        const col = root.children[min];
        const before = col.children[counts[min]++] || null;
        if (before !== card) col.insertBefore(card, before);
      }
      [...root.children].forEach((c) => { if (!c.lastChild) c.remove(); });
    }
  });
  window.gwMake = (slowCalls) => {
    const view = document.createElement('hui-masonry-view');
    const cards = [6, 3, 4, 2, 2].map((size, i) => {
      const card = document.createElement('hui-card');
      card.style.cssText = 'display:block;height:' + size * 10 + 'px';
      card.textContent = 'card ' + i;
      let calls = 0;
      card._element = { localName: 'made-up-card', getCardSize: () => (i === 0 && calls++ < slowCalls ? new Promise((ok) => setTimeout(() => ok(size), 700)) : size) };
      // hui-view: a card that changes gives the view a new cards list.
      card.addEventListener('card-updated', (ev) => { ev.stopPropagation(); view.cards = [...view.cards]; });
      return card;
    });
    document.body.appendChild(view);
    view.cards = cards;
  };
  window.gwPlaced = () => [...document.querySelector('hui-masonry-view').shadowRoot.getElementById('columns').children]
    .map((c) => [...c.children].map((k) => k.textContent));
</script>`;

async function open(slowCalls) {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  const page = await browser.newPage({ viewport: { width: 900, height: 400 } });
  await page.setContent(PAGE);
  await page.evaluate((n) => window.gwMake(n), slowCalls);
  // HA's own pass: five sizes, the first one late.
  await page.waitForTimeout(1500);
  return { browser, page };
}

test('masonry: a card HA placed by a late size is laid out again by HA, with its settled size', { skip }, async () => {
  const { browser, page } = await open(1);
  try {
    assert.deepEqual(await page.evaluate(() => window.gwPlaced()), [['card 0', 'card 1', 'card 2'], ['card 3', 'card 4']]);
    // A capture's probe only reads: the columns differ, nothing moves.
    let r = await page.evaluate(`(${probeSource(topLevelViewCards)})({ freeze: true })`);
    assert.equal(r.masonryRelayouts, 0);
    assert.equal(r.masonry[0].differs, 4);
    assert.equal(r.masonryPending, 4);
    assert.deepEqual(r.slots.map((s) => s.column), [0, 0, 0, 1, 1]);
    // The settle loop's probe: HA lays the view out again, and every card is where its settled size puts it.
    r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.masonryRelayouts, 1);
    assert.equal(r.masonryPending, 0);
    assert.deepEqual(r.masonry[0].sizes, [6, 3, 4, 2, 2]);
    assert.deepEqual(r.masonry[0].before, [[0, 1, 2], [3, 4]], 'what HA had built, for the record');
    assert.deepEqual(await page.evaluate(() => window.gwPlaced()), [['card 0'], ['card 1', 'card 2'], ['card 3', 'card 4']]);
    assert.deepEqual(r.slots.map((s) => s.column), [0, 1, 1, 2, 2]);
    // Settled: no more re-layouts.
    r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.masonryRelayouts, 1);
    assert.equal(r.masonryPending, 0);
  } finally {
    await browser.close();
  }
});

test('masonry: HA placed every card by its settled size the first time: nothing to do', { skip }, async () => {
  const { browser, page } = await open(0);
  try {
    const r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.masonryRelayouts, 0);
    assert.equal(r.masonryPending, 0);
    assert.deepEqual(r.slots.map((s) => s.column), [0, 1, 1, 2, 2]);
  } finally {
    await browser.close();
  }
});

test('masonry: a size that is always late: three re-layouts at most, and the cards left off (4: every card after the first) are counted', { skip, timeout: 60_000 }, async () => {
  const { browser, page } = await open(Infinity);
  try {
    // As in the device run: the page's Date stands still, and the wait for HA's cards has to end all the same.
    await page.evaluate(() => { const at = Date.now(); Date.now = () => at; });
    let r;
    for (let i = 0; i < 4; i++) r = await page.evaluate(`(${probeSource(topLevelViewCards)})({})`);
    assert.equal(r.masonryRelayouts, 3);
    assert.equal(r.masonry[0].differs, 4);
    assert.equal(r.masonryPending, 4);
  } finally {
    await browser.close();
  }
});
