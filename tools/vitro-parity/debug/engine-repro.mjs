#!/usr/bin/env node
// The device run's reference-side bugs, without HA, in headless Chromium and headless Gecko (Playwright's Firefox):
// each page below writes what it measured into its title, and this prints it per engine. A case where the two
// engines agree on the wrong result is HA's own bug; one where only Gecko is wrong is GeckoView's.
//   - has-disabled.html: Web Awesome's checkbox look, `:host [part~=base]:has(input:disabled)`, after `disabled` changes
//     (the to-do and shopping lists' checkboxes after their entity goes unavailable or comes back).
//   - resize-host.html: HA's thermostat and humidifier dial, sized by a ResizeObserver on the card's host, after the
//     entity appears in a Sections grid cell (the dial too big).
// docs/research/vitro-device-parity.md, "Transitions the reference draws wrong".
//
// Touches nothing but two throwaway headless browsers with file:// pages; no network, no device, no HA.
//   (cd tools/vitro-parity && npm ci) && node tools/vitro-parity/debug/engine-repro.mjs [--firefox PATH] [--chromium PATH]
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { chromium, firefox } from 'playwright-core';

const here = dirname(fileURLToPath(import.meta.url));
const args = Object.fromEntries(process.argv.slice(2).reduce((a, v, i, all) => (v.startsWith('--') ? [...a, [v.slice(2), all[i + 1]]] : a), []));
const pages = ['has-disabled.html', 'resize-host.html'];

for (const [name, type, path] of [['Chromium', chromium, args.chromium], ['Gecko', firefox, args.firefox]]) {
  const browser = await type.launch({ headless: true, ...(path ? { executablePath: path } : {}) });
  console.log(`== ${name} ${browser.version()}`);
  for (const p of pages) {
    const page = await browser.newPage();
    await page.goto(pathToFileURL(join(here, p)).href);
    if (p === 'resize-host.html') await page.waitForFunction(() => document.title.startsWith('done'), null, { timeout: 10000 });
    const lines = (await page.title()).split(' | ').filter((l) => l !== 'done');
    console.log(`-- ${p}\n${lines.map((l) => `   ${l}`).join('\n')}`);
    await page.close();
  }
  await browser.close();
}
