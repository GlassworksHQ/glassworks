// card-mod in a Vitro island (#1030): a Mushroom media player card with `card_mod: ha-card { background: none; border:
// none; }`, run in the island page Vitro would serve with card-mod 4.2.1 and Mushroom 5.3.0 (pinned in cards.json),
// must draw its ha-card as HA's page does: transparent and borderless. A card a stack-in-card holds also loses its
// corners and shadow (stack-in-card 0.2.0's inline style), and keeps them with the stack's `keep` options. card-mod
// styles the island's card from the card's own shadow root, as its hui-card patch does on HA's page, never from inside
// its ha-card: a mini-graph-card keeps its last block's padding as HA's page has it.
//
// Needs the page first (Gradle, off CI's Node step), then Chromium, the fake HA and the pinned cards:
//   ./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' \
//     -PvitroIslandCase=$PWD/tools/vitro-parity/island-cases/mushroom-media-card-mod.json,$PWD/tools/vitro-parity/island-cases/mini-graph-card-mod-style.json
//   GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/island-cardmod.e2e.test.mjs
// Without the page, or without playwright-core, it skips, unless GW_VITRO_ISLAND_E2E=1, where it fails.
//
// Touches: the fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium; reads the pinned cards
// from ~/.cache/glassworks-perf (downloading them on first use).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CASE = join(ROOT, 'tools', 'vitro-parity', 'island-cases', 'mushroom-media-card-mod.json');
const GRAPH = join(ROOT, 'tools', 'vitro-parity', 'island-cases', 'mini-graph-card-mod-style.json');
const required = process.env.GW_VITRO_ISLAND_E2E === '1';

let lib = null;
let why = '';
try {
  lib = await import('../lib/island.mjs');
  if (!existsSync(lib.islandPagePath(ROOT, CASE)) || !existsSync(lib.islandPagePath(ROOT, GRAPH))) { why = 'no island page for mushroom-media-card-mod or mini-graph-card-mod-style: dump them with IslandPageDumpTest'; lib = null; }
} catch (e) {
  why = `playwright-core isn't installed (npm ci --prefix tools/vitro-parity): ${e.message}`;
}

// `cardMod`: card-mod's element where HA's page has it for a dashboard's card, which sits in a hui-card: in the card's
// shadow root beside its ha-card (card-mod's hui-card patch), not inside the ha-card, where a card's `:last-child`
// rules would read it.
const look = `c => {
  const h = c && c.shadowRoot && c.shadowRoot.querySelector('ha-card');
  if (!h) return null;
  const s = getComputedStyle(h);
  // Where card-mod put its element: in the card's own shadow root, as on HA's page, or inside the ha-card.
  const cardMod = h.querySelector('card-mod') ? 'ha-card' : [...c.shadowRoot.children].some((e) => e.localName === 'card-mod') ? 'card' : null;
  return { background: s.backgroundColor, border: s.borderStyle, radius: s.borderRadius, shadow: s.boxShadow, cardMod };
}`;

// mini-graph-card's blocks in its ha-card (\`ha-card > div:last-child { padding-bottom: 0 }\`): whichever it has drawn
// (the probe's page has no history, so its graph shows a spinner and no extrema), the last one keeps no bottom padding,
// and no <card-mod> comes after it.
const blocks = `c => {
  const h = c && c.shadowRoot && c.shadowRoot.querySelector('ha-card');
  if (!h || !h.lastElementChild) return null;
  const last = h.lastElementChild;
  return { last: last.localName, lastPadding: getComputedStyle(last).paddingBottom, cardModInHaCard: !!h.querySelector(':scope > card-mod'),
    cardMod: [...c.shadowRoot.children].some((e) => e.localName === 'card-mod') };
}`;

// Each probe stops the fake HA it started; the test gives up after three minutes rather than hang what waits on it.
test("card_mod styles an island card's ha-card, and stack-in-card's look reaches it", { skip: !lib && !required ? why : false, timeout: 180000 }, async () => {
  assert.ok(lib, why);
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    const alone = await lib.probeIsland(ROOT, CASE, { browser, evaluate: look, inStack: false, waitMs: 6000 });
    assert.ok(alone.before.instance, JSON.stringify(alone.before));
    assert.deepEqual(alone.evaluated, { background: 'rgba(0, 0, 0, 0)', border: 'none', radius: '12px', shadow: 'none', cardMod: 'card' }, 'card_mod applied, as in HA');
    const stacked = await lib.probeIsland(ROOT, CASE, { browser, evaluate: look, waitMs: 6000 });
    assert.deepEqual(stacked.evaluated, { background: 'rgba(0, 0, 0, 0)', border: 'none', radius: '0px', shadow: 'none', cardMod: 'card' }, "stack-in-card's look over card_mod");
    const kept = await lib.probeIsland(ROOT, CASE, { browser, evaluate: look, inStack: { border_radius: true }, waitMs: 6000 });
    assert.equal(kept.evaluated.radius, '12px', 'keep.border_radius keeps the corners');
    // card-mod's element in the card's shadow root, even with nothing it applies, and the card's own children as it made
    // them: its last block last, with no bottom padding.
    const graph = await lib.probeIsland(ROOT, GRAPH, { browser, evaluate: blocks, inStack: false, waitMs: 8000 });
    assert.deepEqual(graph.evaluated, { last: 'div', lastPadding: '0px', cardModInHaCard: false, cardMod: true }, JSON.stringify(graph.before));
  } finally {
    await browser.close();
  }
});
