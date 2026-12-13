#!/usr/bin/env node
// Measure hui-root's full toolbar on the pinned frontend, with the sidebar in its modal mode.
// node tools/vitro-parity/header-oracle.mjs [--check]  (same browser and fake HA as capture.mjs)
import assert from 'node:assert/strict';
import { readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkCaptureEnv, launchForCapture } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';
import { installCaptureFonts, ROBOTO_FACES } from './lib/panel-fonts.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const test = join(root, 'engines/engine-vitro/src/test');
// This standalone generator has one fixed input and output. Reject a symlink out of its directory.
const fixtures = join(test, 'resources/dev/glassworks/engine/vitro');
process.chdir(fixtures);
function checkFixture() {
  assert.equal(realpathSync('dashboard-header.json'), join(fixtures, 'dashboard-header.json'));
}
checkFixture();
const { dashboards, widths } = JSON.parse(readFileSync('dashboard-header.json', 'utf8'));
const browser = await launchForCapture();
const expected = [];
try {
  await checkCaptureEnv(browser);
  for (const admin of [false, true]) {
    for (const [name, views] of Object.entries(dashboards)) {
      // fakehome.config derives the loaded integrations from the registry. Exercise both Assist gates.
      const entities = name === 'themed' ? [] : [{ ei: 'conversation.home_assistant', pl: 'conversation' }];
      const fake = await startFake(root, join(test, 'parity'), { views, fixture: { states: {}, admin, entities }, id: 'home', userId: admin ? 'owner' : 'member' });
      try {
        const faces = await Promise.all(ROBOTO_FACES.map(async ([style, weight]) => {
          const res = await fetch(fake.origin + '/static/fonts/roboto/Roboto-' + style + '.woff2');
          assert(res.ok);
          return { family: 'Roboto', weight, data: Buffer.from(await res.arrayBuffer()).toString('base64') };
        }));
        for (const dark of [false, true]) {
          // HA's isMobileClient checks the UA, even on a touch screen. Android omits desktop shortcut suffixes.
          const page = await browser.newPage({ colorScheme: dark ? 'dark' : 'light', hasTouch: true, locale: 'en-US', userAgent: 'Mozilla/5.0 (Android)' });
          await page.addInitScript(installCaptureFonts, { faces, captureEnv: 3 });
          await page.addInitScript((origin) => {
            localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9,
              hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
            localStorage.setItem('dockedSidebar', '"always_hidden"');
          }, fake.origin);
          await page.goto(fake.origin + fake.path);
          const hui = page.locator('hui-root').first();
          await hui.locator('.toolbar').waitFor();
          await hui.locator('[slot="navigationIcon"] ha-icon-button').waitFor();
          await hui.evaluate(() => document.fonts.ready);
          for (const width of widths) {
            await page.setViewportSize({ width, height: 480 });
            await page.waitForFunction((w) => window.innerWidth === w, width);
            await hui.locator(width <= 870 ? '.narrow .toolbar' : 'div:not(.narrow) > .header .toolbar').waitFor();
            const spec = await hui.evaluate(async (el) => {
              await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
              const sr = el.shadowRoot;
              const view = sr.querySelector('hui-view-container');
              const style = getComputedStyle(sr.querySelector('.header'));
              const rect = (e) => {
                const { x, width, height } = e.getBoundingClientRect();
                return [x, width, height].map(Math.round);
              };
              const tabs = [...sr.querySelectorAll('ha-tab-group-tab')].filter((t) => t.offsetWidth);
              const title = sr.querySelector('.main-title');
              const back = sr.querySelector('ha-icon-button-arrow-prev');
              const nav = (back || sr.querySelector('ha-menu-button')).shadowRoot.querySelector('ha-icon-button');
              const button = (e) => [e.label.trim(), ...rect(e)];
              const items = (selector) => [...sr.querySelectorAll(selector)].map((e) => e.textContent.trim());
              const buttons = [...sr.querySelectorAll('.action-items ha-icon-button')].map(button);
              const text = title || tabs.find((tab) => tab.innerText.trim());
              const size = () => parseFloat(getComputedStyle(text).fontSize);
              const font = size();
              const root = document.documentElement;
              const oldScale = root.style.getPropertyValue('--ha-font-size-scale');
              root.style.setProperty('--ha-font-size-scale', '1.25');
              const scaledFont = size();
              root.style.setProperty('--ha-font-size-scale', oldScale);
              const active = tabs.find((t) => t.active);
              const metrics = document.createElement('canvas').getContext('2d');
              // TextView's paint uses unhinted advances. Chromium's DOM range also includes
              // platform hinting, so keep both the layout width and the unhinted glyph run.
              metrics.textRendering = 'geometricPrecision';
              const box = (tab) => {
                const label = document.createRange();
                // Text runs and icons have separate boxes. Measure the text alone so rounded
                // glyph advances can't hide an incorrect inset or icon gap.
                const run = Array.from(tab.childNodes).find((n) => n.nodeType === Node.TEXT_NODE && n.textContent.trim());
                const opacity = Number(getComputedStyle(tab).opacity);
                if (!run) return [Number(tab.panel), ...rect(tab), 0, opacity];
                label.selectNodeContents(run);
                // Slotted text inherits Web Awesome's action font and color through the slot.
                const css = getComputedStyle(run.assignedSlot);
                metrics.font = css.font;
                return [Number(tab.panel), ...rect(tab), label.getBoundingClientRect().width, opacity,
                  { weight: Number(css.fontWeight), color: css.color, advance: metrics.measureText(run.textContent.trim()).width }];
              };
              return {
                admin: el.hass.user.is_admin, dark: el.hass.themes.darkMode, width: innerWidth,
                conversation: el.hass.config.components.includes('conversation'), back: !!back, nav: button(nav), buttons,
                overflow: items('#dashboardmenu ~ ha-dropdown-item'), add: items('ha-icon-button[id^="button-"] ~ ha-dropdown-item'),
                font, scaledFont,
                height: sr.querySelector('.toolbar').offsetHeight, color: style.color, background: style.backgroundColor,
                ...(view.theme ? { viewBackground: getComputedStyle(view).getPropertyValue('--primary-background-color').trim() } : {}),
                ...(title ? { title: title.innerText.trim(), box: rect(title) } : {
                  tabs: tabs.map(box),
                  scrollButtons: [...sr.querySelector('ha-tab-group').shadowRoot.querySelectorAll('.scroll-button')].map(rect),
                  indicatorY: active.getBoundingClientRect().bottom - parseFloat(getComputedStyle(active).borderBottomWidth),
                }),
              };
            });
            assert.equal(spec.admin, admin);
            assert.equal(spec.dark, dark);
            assert.equal(spec.back, name === 'subview');
            assert.equal(spec.conversation, entities.length > 0);
            if (views[0].theme) assert.equal(spec.viewBackground, fake.home.themes.themes[views[0].theme]['primary-background-color']);
            expected.push({ name, ...spec });
          }
          // Run the shipping handoff against both hui-root control trees. Only Gecko's
          // page wrappers and native messaging port need stand-ins in Chromium.
          if (name === 'tabs' && !admin) {
            const width = dark ? 324 : 960;
            await page.setViewportSize({ width, height: 480 });
            await hui.locator(width <= 870 ? '.narrow .toolbar' : 'div:not(.narrow) > .header .toolbar').waitFor();
            await page.evaluate(() => {
              history.replaceState(null, '', '?kiosk=0');
              for (const prototype of [Element.prototype, Event.prototype]) {
                Object.defineProperty(prototype, 'wrappedJSObject', { get() { return this; } });
              }
              window.browser = { runtime: { connectNative: () => ({
                onMessage: { addListener(fn) { window.sendHeaderAction = fn; } },
                onDisconnect: { addListener() {} }, postMessage() {},
              }) } };
            });
            await page.addScriptTag({ path: join(root, 'engines/engine-gecko/src/main/assets/extension/content.js') });
            await page.evaluate(() => window.sendHeaderAction({ type: 'headerAction', key: 'ui.panel.lovelace.menu.search_home_assistant' }));
            await page.locator('ha-quick-bar').first().waitFor({ state: 'attached', timeout: 5000 });
          }
          await page.close();
        }
      } finally {
        fake.stop();
      }
    }
  }
} finally {
  await browser.close();
}
const data = JSON.stringify({ dashboards, widths }, null, 2).slice(0, -2) + ',\n  "expected": [\n    ' +
  expected.map((spec) => JSON.stringify(spec)).join(',\n    ') + '\n  ]\n}\n';
checkFixture();
if (process.argv.includes('--check')) assert.equal(readFileSync('dashboard-header.json', 'utf8'), data);
else writeFileSync('dashboard-header.json', data);
console.log(expected.length + ' dashboard toolbar cases');
