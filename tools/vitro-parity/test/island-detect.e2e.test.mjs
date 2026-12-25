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
// - mdi, hass, hassio and hademo all name an MDI icon (mini-graph-card's `hass:thermometer`); a prefix no icon
//   set has draws nothing, as iron-icon, which HA's page doesn't define;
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

// Icons of other sets (#3350), as HA's ha-icon asks window.customIcons, then window.customIconsets (frontend 20261125.6,
// ha-icon.ts, custom_icons.ts): the path, the second path and the viewBox the set answers. The set's script comes after
// the card's here, and imports its paths from a file beside it.
test('the island draws the icons of a set that a resource registers', { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const r = await lib.probeIsland(ROOT, join(CASES, 'test-icon-set.json'), {
    evaluate: `async (card) => {
      const settle = () => new Promise((res) => setTimeout(res, 200));
      const drawn = (el) => {
        const svg = el.shadowRoot.querySelector('ha-svg-icon')?.shadowRoot.querySelector('svg');
        return svg ? svg.getAttribute('viewBox') + ' ' + [...svg.querySelectorAll('path')].map((p) => p.getAttribute('d')).join(' + ') : null;
      };
      const add = (icon) => { const el = document.createElement('ha-icon'); el.icon = icon; document.body.append(el); return el; };
      window.fetch = async () => new Response('<svg viewBox="0 0 24 24"><path d="M1 2h3"/></svg>');
      const els = { old: add('vts-old:any'), unknown: add('vts:none'), broken: add('vts:broken'), noSet: add('nobody:any'), swapped: add('vts:wide'), late: add('late:any') };
      await settle();
      els.swapped.icon = 'mdi:lamp';
      window.customIcons.late = { getIcon: async () => ({ path: 'M5 5h1' }) };
      const wasLegacy = els.late._legacy;
      // Switched while the old icon's answer is still on its way: that one comes last, and is dropped.
      let answer;
      window.customIcons.slow = { getIcon: () => new Promise((res) => { answer = () => res({ path: 'M9 9h9', viewBox: '0 0 9 9' }); }) };
      els.overtaken = add('slow:any');
      els.overtaken.icon = 'vts-old:any';
      await settle();
      answer();
      await els.late._loadIcon();
      await settle();
      return { card: drawn(card.shadowRoot.querySelector('ha-icon')), wasLegacy, ...Object.fromEntries(Object.entries(els).map(([k, el]) => [k, drawn(el)])) };
    }`,
  });
  assert.deepEqual(r.evaluated, {
    card: '0 0 40 10 M0 0h20v10H0z + M20 0h20v10H20z',
    wasLegacy: true,
    old: '0 0 24 24 M0 0h24v24z',
    unknown: '0 0 24 24 ',
    broken: '0 0 24 24 ',
    noSet: null,
    swapped: '0 0 24 24 M1 2h3',
    late: '0 0 24 24 M5 5h1',
    overtaken: '0 0 24 24 M0 0h24v24z',
  });
});

// HA's ha-slider and ha-icon-button as the island defines them (frontend 20261125.1: ha-slider.ts on Web Awesome's
// slider, ha-icon-button.ts on its button):
// - ha-slider is as tall as its 4 px track, 200 px wide by default, with a 16 px round thumb at the value, the part up to
//   it in --ha-slider-indicator-color and the rest in --ha-slider-track-color, as mini-media-player sets them; a press
//   on the track sets the value there and fires input, and the release fires change;
// - ha-icon-button is a 48 px round box with its slotted icon centered, and a card's own display wins;
// - with a `path` attribute, it draws an ha-svg-icon with that path;
// - disabled, it's at half opacity (Web Awesome's `:host([disabled])` on the ha-button) with a not-allowed cursor.
// HA's frontend in Chromium gives the same numbers for the same elements (2026-12-01).
test('the island draws HA\'s slider and icon button as HA does', { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const r = await lib.probeIsland(ROOT, join(CASES, 'test-plain.json'), {
    evaluate: `async () => {
      const box = document.createElement('div');
      box.style.cssText = 'width:300px;--ha-slider-indicator-color:rgb(255, 152, 0);--ha-slider-track-color:rgb(0, 0, 255);--ha-slider-thumb-color:rgb(255, 152, 0)';
      box.innerHTML = '<ha-slider min="0" max="100" value="31"></ha-slider><ha-icon-button style="display:block"><ha-icon icon="mdi:volume-high"></ha-icon></ha-icon-button><ha-icon-button path="M1 2h3"></ha-icon-button>';
      document.getElementById('mount').appendChild(box);
      const s = box.querySelector('ha-slider');
      s.value = 31;
      const [b1, b2] = box.querySelectorAll('ha-icon-button');
      const sr = s.shadowRoot;
      const rect = (e) => { const r = e.getBoundingClientRect(); return [r.width, r.height].map((n) => Math.round(n * 10) / 10).join('x'); };
      const track = sr.getElementById('track');
      const thumb = sr.getElementById('thumb');
      const t = track.getBoundingClientRect();
      const th = thumb.getBoundingClientRect();
      const ind = sr.getElementById('indicator');
      const indicator = Math.round(ind.getBoundingClientRect().width) + ' ' + getComputedStyle(ind).backgroundColor;
      const events = [];
      s.addEventListener('input', () => events.push('input ' + s.value));
      s.addEventListener('change', () => events.push('change ' + s.value));
      const at = t.left + t.width * 0.5;
      const opts = { bubbles: true, composed: true, clientX: at, clientY: t.top + 2, pointerId: 1, buttons: 1 };
      sr.getElementById('slider').dispatchEvent(new PointerEvent('pointerdown', opts));
      document.dispatchEvent(new PointerEvent('pointerup', opts));
      const inner = b1.shadowRoot.querySelector('button');
      const icon = b1.querySelector('ha-icon').shadowRoot.querySelector('ha-svg-icon').getBoundingClientRect();
      const ib = b1.getBoundingClientRect();
      return {
        slider: rect(s) + ' ' + getComputedStyle(s).display + ' size=' + s.getAttribute('size'),
        track: rect(track) + ' ' + getComputedStyle(track).backgroundColor,
        indicator,
        thumb: rect(thumb) + ' ' + getComputedStyle(thumb).backgroundColor + ' ' + getComputedStyle(thumb).borderTopStyle + ' centered=' + (Math.round(th.left + th.width / 2 - t.left) === Math.round(t.width * 0.31)),
        events,
        button: rect(b1) + ' ' + getComputedStyle(b1).display + ' inner=' + rect(inner) + ' radius=' + getComputedStyle(inner).borderTopLeftRadius,
        iconCentered: Math.round(icon.left - ib.left) + ',' + Math.round(icon.top - ib.top) + ' ' + icon.width + 'x' + icon.height,
        pathButton: rect(b2) + ' ' + getComputedStyle(b2).display + ' ' + (b2.shadowRoot.querySelector('ha-svg-icon')?.path || ''),
        disabled: (() => { b2.disabled = true; const st = getComputedStyle(b2.shadowRoot.querySelector('button')); return st.opacity + ' ' + st.cursor; })(),
      };
    }`,
  });
  assert.deepEqual(r.evaluated, {
    slider: '200x4 flex size=s',
    track: '200x4 rgb(0, 0, 255)',
    indicator: '62 rgb(255, 152, 0)',
    thumb: '16x16 rgb(255, 152, 0) none centered=true',
    events: ['input 50', 'change 50'],
    button: '300x48 block inner=48x48 radius=50%',
    iconCentered: '12,12 24x24',
    pathButton: '48x48 inline-block M1 2h3',
    disabled: '0.5 not-allowed',
  });
});

// Web Awesome's wa-tooltip, which HA's frontend defines and button-card draws its `tooltip` in: closed, HA's takes no
// room (its host is out of the flow) and draws no text. Undefined in the island, its text drew under the card's name
// and the island was 22 px taller than HA's card (x-census-button-card-js-icon-styles-tooltip).
test("the island's wa-tooltip takes no room and draws no text, as HA's closed tooltip", { skip: !lib && !required ? why : false }, async () => {
  assert.ok(lib, why);
  const r = await lib.probeIsland(ROOT, join(CASES, 'test-tooltip.json'), {
    evaluate: `c => {
      const card = c.shadowRoot.querySelector('ha-card');
      const tip = c.shadowRoot.querySelector('wa-tooltip');
      const with_ = card.getBoundingClientRect().height;
      const range = document.createRange();
      range.selectNodeContents(tip);
      const textBoxes = range.getClientRects().length;
      const position = getComputedStyle(tip).position;
      tip.remove();
      const without = card.getBoundingClientRect().height;
      return { defined: !!customElements.get('wa-tooltip'), position, textBoxes, extra: with_ - without };
    }`,
  });
  assert.deepEqual(r.evaluated, { defined: true, position: 'absolute', textBoxes: 0, extra: 0 });
});
