// The island's frontend watch (frontend-watch.js) in a real browser: each made-up case in island-cases/ (test-*.json,
// cards from island-cases/cards/) runs in the island page Vitro would serve, and must send `needsFrontend` exactly
// when its `expect` says. Pinned community cards (Better Thermostat's) need the fake HA and their download: run those
// with island-probe.mjs (docs/research/vitro-island-better-thermostat.md).
//
// Needs the pages first (Gradle, off CI's Node step), then Chromium:
//   ./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' -PvitroIslandCase=$(ls $PWD/tools/vitro-parity/island-cases/test-*.json | paste -sd, -)
//   GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/island-detect.e2e.test.mjs
// Without the pages, or without playwright-core, it skips, unless GW_VITRO_ISLAND_E2E=1, where it fails.
//
// Touches: a throwaway headless Chromium; no fake HA, no network (the cases' origin is answered in the browser).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CASES = join(ROOT, 'tools', 'vitro-parity', 'island-cases');
const required = process.env.GW_VITRO_ISLAND_E2E === '1';
const files = readdirSync(CASES).filter((f) => /^test-.*\.json$/.test(f)).sort().map((f) => join(CASES, f));

let lib = null;
let why = '';
try {
  lib = await import('../lib/island.mjs');
  const missing = files.filter((f) => !existsSync(lib.islandPagePath(ROOT, f)));
  if (missing.length) { why = `no island pages for ${missing.length} case(s): dump them with IslandPageDumpTest`; lib = null; }
} catch (e) {
  why = `playwright-core isn't installed (npm ci --prefix tools/vitro-parity): ${e.message}`;
}

test('the made-up cases hand off exactly when they draw an HA element the island lacks', { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  try {
    for (const f of files) {
      const c = JSON.parse(readFileSync(f, 'utf8'));
      const r = await lib.probeIsland(ROOT, f, { browser });
      const reports = r.bridge.filter((m) => m.type === 'needsFrontend');
      assert.ok(r.before.instance, `${f}: the card drew (${JSON.stringify(r.before)})`);
      assert.deepEqual(r.errors, [], `${f}: no page errors`);
      if (c.expect.needsFrontend) {
        assert.equal(reports.length, 1, `${f}: one needsFrontend (${JSON.stringify(r.bridge)})`);
        assert.ok(reports[0].tags.length > 0 && reports[0].tags.every((t) => /^(ha|hui|state|more-info)-/.test(t)), JSON.stringify(reports[0]));
        assert.deepEqual(reports[0].cards, [c.card.type.replace(/^custom:/, '')], `${f}: the card is blamed`);
      } else {
        assert.equal(reports.length, 0, `${f}: no needsFrontend (${JSON.stringify(r.bridge)})`);
      }
    }
  } finally {
    await browser.close();
  }
});

// HA's own elements as the island defines them, checked on the plain made-up card (tablet Vitro run 3):
// - ha-card has HA's look in its own shadow root, so it holds inside the card's shadow root too (no rule of the page
//   reaches there): the card's background, 12 px corners, a 1 px border in --ha-card-border-color (HA's dark
//   --divider-color, from ha-root-vars.json), and no header;
// - ha-state-icon with neither an icon nor a state object draws nothing, as HA's (a house before);
// - the island reports the card's getCardSize (2), which HA's masonry view places it by.
test('the island draws ha-card and ha-state-icon as HA does, and reports the card size', { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const plain = join(CASES, 'test-plain.json');
  const r = await lib.probeIsland(ROOT, plain, {
    evaluate: `c => {
      const card = c.shadowRoot.querySelector('ha-card');
      const cs = getComputedStyle(card);
      return {
        background: cs.backgroundColor, radius: cs.borderTopLeftRadius,
        border: [cs.borderTopWidth, cs.borderTopStyle, cs.borderTopColor, cs.borderLeftWidth, cs.borderBottomWidth].join(' '),
        header: card.shadowRoot.querySelectorAll('h1').length,
        stateIcon: c.shadowRoot.querySelector('ha-state-icon').shadowRoot?.childElementCount ?? 0,
      };
    }`,
  });
  assert.deepEqual(r.evaluated, {
    background: 'rgb(28, 28, 28)', radius: '12px', border: '1px solid rgba(225, 225, 225, 0.12) 1px 1px', header: 0, stateIcon: 0,
  });
  const sizes = r.bridge.filter((m) => m.type === 'cardSize');
  assert.deepEqual(sizes, [{ type: 'cardSize', size: 2 }], JSON.stringify(r.bridge));
});

// HA's icon elements as the island defines them (frontend 20261125.1: ha-state-icon.ts, ha-icon.ts, ha-svg-icon.ts),
// and HA's root font size (typography.globals.ts):
// - ha-state-icon > #shadow > ha-icon > #shadow > ha-svg-icon > #shadow > svg > g > path, which modern-circular-gauge
//   walks and takes the g out of; the path still lands in that g once it loads;
// - mdi, hass, hassio and hademo all name an MDI icon (mini-graph-card's `hass:thermometer`); another prefix draws
//   nothing, as iron-icon, which HA's page doesn't define;
// - ha-svg-icon sits on the line as HA's does (vertical-align: middle), and its look is on :host, so a card's own rule
//   for ha-icon wins;
// - the page's root font size is HA's 14 px, so a card's rem is HA's, and a card inherits what hui-root's haStyle
//   gives it in HA: 14 px, weight 400, line height 1.6 (22.4 px).
test('the island draws HA\'s icon elements as HA does, and its rem is HA\'s', { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const r = await lib.probeIsland(ROOT, join(CASES, 'test-plain.json'), {
    evaluate: `async () => {
      const asked = [];
      window.fetch = async (u) => { asked.push(String(u)); return new Response('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M1 2h3"/></svg>'); };
      const settle = () => new Promise((res) => setTimeout(res, 50));
      const si = document.createElement('ha-state-icon');
      si.icon = 'hass:thermometer';
      document.body.appendChild(si);
      const icon = si.shadowRoot.querySelector('ha-icon');
      await icon.updateComplete;
      const svgIcon = icon.shadowRoot.querySelector('ha-svg-icon');
      const g = svgIcon.shadowRoot.querySelector('svg').querySelector('g');
      const own = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      own.appendChild(g);
      await settle();
      const other = document.createElement('ha-icon');
      other.icon = 'phu:custom';
      const plain = document.createElement('ha-icon');
      plain.style.verticalAlign = 'top';
      plain.icon = 'mdi:lamp';
      document.body.append(other, plain);
      await settle();
      const cs = getComputedStyle(svgIcon);
      return {
        asked: asked.map((u) => u.replace(/^.*\\/__vitro\\/icon\\//, '')),
        moved: own.innerHTML,
        svgIcon: [cs.display, cs.verticalAlign, cs.position, cs.width, cs.height].join(' '),
        stateIconDisplay: getComputedStyle(si).display,
        other: other.shadowRoot.querySelectorAll('ha-svg-icon').length,
        cardRuleWins: getComputedStyle(plain).verticalAlign,
        rem: getComputedStyle(document.documentElement).fontSize,
        body: [getComputedStyle(document.body).fontSize, getComputedStyle(document.body).fontWeight, getComputedStyle(document.body).lineHeight].join(' '),
      };
    }`,
  });
  assert.deepEqual(r.evaluated, {
    asked: ['thermometer', 'lamp'],
    moved: '<g><path class="primary-path" d="M1 2h3"></path></g>',
    svgIcon: 'inline-flex middle relative 24px 24px',
    stateIconDisplay: 'inline',
    other: 0,
    cardRuleWins: 'top',
    rem: '14px',
    body: '14px 400 22.4px',
  });
});
