#!/usr/bin/env node
// Measure the installed frontend's ha-sidebar, including its real drawer and panel sorter.
import assert from 'node:assert/strict';
import { readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkCaptureEnv, launchForCapture } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const test = join(root, 'engines/engine-vitro/src/test');
const fixtures = join(test, 'resources/dev/glassworks/engine/vitro');
process.chdir(fixtures);
function checkFixture() {
  assert.equal(realpathSync('dashboard-sidebar.json'), join(fixtures, 'dashboard-sidebar.json'));
}
checkFixture();
const { panels, order, hidden } = JSON.parse(readFileSync('dashboard-sidebar.json', 'utf8'));
const browser = await launchForCapture();
const expected = [];
try {
  await checkCaptureEnv(browser);
  for (const admin of [false, true]) {
    const fake = await startFake(root, join(test, 'parity'), { views: [{ title: 'Hall', cards: [] }], fixture: { states: {}, admin } });
    try {
      for (const dark of [false, true]) {
        const page = await browser.newPage({ colorScheme: dark ? 'dark' : 'light', reducedMotion: 'reduce', hasTouch: true, locale: 'en-US' });
        await page.addInitScript((origin) => {
          localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9,
            hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
        }, fake.origin);
        await page.goto(fake.origin + fake.path);
        const main = page.locator('home-assistant-main').first();
        await page.locator('hui-root').first().waitFor({ state: 'attached' });
        for (const width of [150, 324, 498, 672, 870, 871, 960]) {
          await page.setViewportSize({ width, height: 640 });
          for (const dock of ['docked', 'auto', 'always_hidden']) {
            await main.evaluate((el, dock) => el.dispatchEvent(new CustomEvent('hass-dock-sidebar',
              { detail: { dock }, bubbles: true, composed: true })), dock);
            await page.waitForFunction(([w, d]) => {
              const el = document.querySelector('home-assistant').shadowRoot.querySelector('home-assistant-main');
              return el?.hass.dockedSidebar === d && el.narrow === (w <= 870);
            }, [width, dock]);
            await main.evaluate((el) => {
              if (el._sidebarNarrow) el.dispatchEvent(new CustomEvent('hass-toggle-menu', { detail: { open: true } }));
            });
            const sidebar = main.locator('ha-sidebar').first();
            await sidebar.waitFor();
            const row = await sidebar.evaluate(async (el, { panels, order, hidden }) => {
              const root = el.shadowRoot;
              const setup = () => {
                el.hass = { ...el.hass, panels, panelUrl: 'home' };
                el._panelOrder = order;
                el._hiddenPanels = hidden;
                el._notifications = [{}, {}];
              };
              setup();
              await el.updateComplete;
              await document.fonts.ready;
              await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
              // The drawer animates inside nested shadow roots, outside document.getAnimations().
              for (const node of [root, el.getRootNode(), el.parentElement.shadowRoot]) {
                await Promise.all(node.getAnimations().filter((a) => a.effect?.getTiming().iterations === 1)
                  .map((a) => a.finished.catch(() => {})));
              }
              await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
              setup();
              await el.updateComplete;
              const box = (e) => {
                const { x, y, width, height } = e.getBoundingClientRect();
                return [x, y, width, height].map(Math.round);
              };
              const rows = [...root.querySelectorAll('ha-list-item-button')].map((e) =>
                [e.id.replace(/^sidebar-(panel-)?/, ''), e.querySelector('.item-text').textContent.trim(), ...box(e)]);
              return { drawer: el.narrow, expanded: el.alwaysExpand, box: box(el), rows };
            }, { panels, order, hidden });
            expected.push({ width, dark, admin, dock, ...row });
          }
        }
        await page.close();
      }
    } finally { fake.stop(); }
  }
} finally { await browser.close(); }
const data = JSON.stringify({ panels, order, hidden }, null, 2).slice(0, -2) + ',\n  "expected": [\n    ' +
  expected.map((row) => JSON.stringify(row)).join(',\n    ') + '\n  ]\n}\n';
checkFixture();
if (process.argv.includes('--check')) assert.equal(readFileSync('dashboard-sidebar.json', 'utf8'), data);
else writeFileSync('dashboard-sidebar.json', data);
console.log(expected.length + ' sidebar cases');
