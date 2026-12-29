// HA's own Lights panel with its strings late (#5191): made without them, made again with them, and, while the code of its
// sections view is still on its way, stuck with the first cards. The parity extension has HA make them again once
// (content.js, rebuildStalePanel). In headless Chromium, on the parity fake, each source held back until the page has got
// as far as the test needs, never by a time. Needs Chromium and HA's frontend, so it runs only with
// GW_VITRO_DEVICEPAGE_E2E=1.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { panelState } from '../lib/devicepage.mjs';
import { pageScript } from './page-script.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';
const ROOT = fileURLToPath(new URL('../../..', import.meta.url));
const CORPUS = join(ROOT, 'engines/engine-vitro/src/test/parity');

const PANEL = `document.querySelector('home-assistant')?.shadowRoot?.querySelector('home-assistant-main')?.shadowRoot?.querySelector('partial-panel-resolver')?.querySelector('ha-panel-light')`;
const VIEW = `${PANEL}?.shadowRoot?.querySelector('hui-view')`;
const HEADING = `${PANEL}?._lovelace?.config?.views?.[0]?.sections?.[0]?.cards?.[0]?.heading`;
const DRAWN = `${VIEW}?._layoutElement?.sections?.[0]?.config?.cards?.[0]?.heading`;
const CODE_IN = `!!customElements.get('hui-sections-view')`;

/** `/light` with the code of its sections view in [code] ('late': after the strings, 'early': before them), [strings] or none. */
async function draw({ repair, code = 'late', strings = true }) {
  const { startFake } = await import('../lib/fake.mjs');
  const { launch } = await import('../lib/browser.mjs');
  const c = JSON.parse(readFileSync(join(CORPUS, 'corpus', 'light-panel-bare-narrow.json'), 'utf8'));
  const fake = await startFake(ROOT, CORPUS, { cards: [], fixture: c.fixture });
  let browser;
  try {
    browser = await launch();
    const ctx = await browser.newContext({ viewport: { width: 720, height: 1280 }, serviceWorkers: 'block' });
    await ctx.addInitScript((origin) => {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'x', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
    }, fake.origin);
    if (repair) await ctx.addInitScript({ content: pageScript('rebuildStalePanel') });
    const page = await ctx.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push(e.message));
    const held = {};
    const gate = (name) => { let open; const opened = new Promise((ok) => { open = ok; }); held[name] = { open, opened }; };
    ['core', 'lovelace', 'code'].forEach(gate);
    await page.route(/\/static\/translations\/en-/, async (r) => { await held.core.opened; await r.continue().catch(() => {}); });
    await page.route(/\/static\/translations\/lovelace\//, async (r) => { await held.lovelace.opened; await r.continue().catch(() => {}); });
    await page.route(/\/frontend_latest\/.*\.js$/, async (r) => {
      const response = await r.fetch();
      const body = await response.text();
      // The chunk that defines the sections view: its styles are in no other.
      if (body.includes('hui-sections-view') && body.includes('--ha-view-sections-narrow-column-gap')) await held.code.opened;
      await r.fulfill({ response, body }).catch(() => {});
    });
    const until = (what, name) => page.waitForFunction(what, null, { timeout: 60_000 })
      .catch((e) => { throw new Error(`${name} never came: ${e.message.split('\n')[0]}`); });
    await page.goto(fake.origin + c.panel);
    await until(`!!${PANEL}?.hasUpdated`, 'the panel');
    held.core.open();
    await until(`${HEADING} === ''`, 'the panel without its strings');
    if (code === 'early') { held.code.open(); await until(CODE_IN, "the sections view's code"); }
    if (strings) { held.lovelace.open(); await until(`${HEADING} === 'Areas'`, 'the panel with its strings'); }
    held.code.open();
    await until(CODE_IN, "the sections view's code");
    if (repair && code === 'late' && strings) await until('window.__gwPanelRebuild?.repaired', 'the rebuild');
    // What the page keeps, not what it's about to draw again: four looks of the script.
    await new Promise((ok) => setTimeout(ok, 1200));
    const state = await page.evaluate(`(() => { const s = (${panelState})({ panel: '/light' }); return { missing: s.missingStrategyText, pending: s.pending, drawn: ${DRAWN}, rebuild: window.__gwPanelRebuild || null }; })()`);
    return { ...state, threw: errors.some((e) => e.includes('setConfig is not a function')) };
  } finally {
    await browser?.close();
    fake.stop();
  }
}

test("HA's page keeps the cards of the older config when its sections view loads last", { skip, timeout: 180_000 }, async () => {
  const got = await draw({ repair: false });
  assert.deepEqual([got.threw, got.drawn, got.missing], [true, '', true], JSON.stringify(got));
});

test('rebuilt once, the cards are from the config with the strings', { skip, timeout: 180_000 }, async () => {
  const got = await draw({ repair: true });
  assert.deepEqual([got.threw, got.drawn, got.missing, got.pending], [true, 'Areas', false, 0], JSON.stringify(got));
  assert.equal(got.rebuild.repaired, true);
});

test('a panel HA drew right is left alone', { skip, timeout: 180_000 }, async () => {
  const got = await draw({ repair: true, code: 'early' });
  assert.deepEqual([got.threw, got.drawn, got.missing, got.rebuild], [false, 'Areas', false, null], JSON.stringify(got));
});

test('strings that never arrive still fail', { skip, timeout: 180_000 }, async () => {
  const got = await draw({ repair: true, strings: false });
  assert.deepEqual([got.drawn, got.missing, got.rebuild], ['', true, null], JSON.stringify(got));
  assert.ok(got.pending > 0, 'and the panel stays pending');
});
