#!/usr/bin/env node
// HA's own CSS variables for a Vitro island: every custom property Home Assistant's frontend puts on the page's
// :root with its default theme, in light and in dark mode, as the pinned frontend declares them. A card in HA's page
// inherits all of them (HA's color tokens, `--rgb-disabled-color`, `--ha-space-*`, `--ha-font-*`, …); an island page
// has no HA frontend, so it starts its :root from this table and puts the dashboard's theme over it as HA applies it
// (ResolvedTheme.toCssRootBlock). A theme value that names one of them (`ha-card-background:
// var(--ha-color-surface-default)`) resolves to HA's value too, natively and in the island.
//
// Values are declared, as HA's page sets them on <html> (its `html` rules, then the inline style of
// applyThemesOnElement): a value that names another (`--mdc-theme-primary: var(--primary-color)`) follows a theme put
// over it. The script checks that the table alone computes every name as HA's page does. Left out: what depends on
// the window's size or the writing direction (`--safe-width`, `--safe-height`, `--direction`, `--float-*`,
// `--margin-title-*`),
// the header height (the island's is 0), and the code editor's and Web Awesome's internals (`--codemirror-*`,
// `--rgb-codemirror-*`, `--wa-*`), which no card reads.
//
// Touches: a fake HA on 127.0.0.1 (tools/perf/fakeha.py with fakehome.py, stopped at the end) with the harness's
// pinned frontend (tools/vitro-parity/frontend_pin.py's default release, fetched into ~/.cache/glassworks-perf on first
// use), and a throwaway headless Chromium. Writes only
// engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/theme/ha-root-vars.json. No real HA, no device.
//
//   node tools/vitro-parity/ha-root-vars.mjs [--check]
//
// `--check` writes nothing and exits 1 when the committed table differs from what the frontend computes now.
import { launch } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const OUT = join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'theme', 'ha-root-vars.json');
// The release the parity harness pins as the corpus's own (frontend_pin.py's DEFAULT): the one Vitro follows.
const PIN = join(ROOT, 'tools', 'vitro-parity', 'frontend_pin.py');
const RELEASE = execFileSync('python3', [PIN, '--default'], { encoding: 'utf8', env: { ...process.env, GW_VITRO_PARITY_HA: '' } }).trim();
process.env.GW_VITRO_PARITY_HA = RELEASE;
const FRONTEND = execFileSync('python3', [PIN, '--version'], { encoding: 'utf8' }).trim();
const SKIP = /^(safe-(width|height)$|direction$|float-|margin-title-|header-height$|(rgb-)?codemirror-|wa-)/;

const { origin, path } = await startFake(ROOT, CORPUS, { cards: [], fixture: {}, id: 'ha-root-vars' });
const browser = await launch();
const table = { _comment: `Home Assistant frontend ${FRONTEND}'s :root custom properties with its default theme, as it declares them (Apache-2.0, Copyright Home Assistant contributors), from tools/vitro-parity/ha-root-vars.mjs. Don't edit: run the script again.`, release: RELEASE, frontend: FRONTEND };
const problems = [];
try {
  for (const mode of ['light', 'dark']) {
    const ctx = await browser.newContext({ viewport: { width: 960, height: 480 }, colorScheme: mode });
    await ctx.addInitScript((origin) => {
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'ha-root-vars', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
    }, origin);
    const page = await ctx.newPage();
    await page.goto(origin + path, { waitUntil: 'load' });
    // HA applies its theme once it has connected and read the user's choice: wait for the mode's own card color.
    await page.waitForFunction((dark) => {
      const v = getComputedStyle(document.documentElement).getPropertyValue('--card-background-color').trim();
      return v && (dark ? v !== '#fff' && v !== '#ffffff' : v === '#fff' || v === '#ffffff');
    }, mode === 'dark', { timeout: 60000 });
    await page.waitForTimeout(1500);
    // What HA declares on <html>: its stylesheets' `html` rules in order (all of one specificity, which the script
    // checks), then the inline style its applyThemesOnElement sets (dark mode, a theme). Declared, not computed: a
    // value that names another variable (`--mdc-theme-primary: var(--primary-color)`) follows the theme put over it.
    const found = await page.evaluate(() => {
      const el = document.documentElement;
      const declared = {};
      const selectors = new Set();
      const walk = (list) => {
        for (const r of list) {
          if (r.cssRules && !r.selectorText) {
            if (r.media && r.media.mediaText && !matchMedia(r.media.mediaText).matches) continue;
            if (r instanceof CSSSupportsRule && !CSS.supports(r.conditionText)) continue;
            walk(r.cssRules);
            continue;
          }
          if (!r.selectorText || !r.style) continue;
          let hit = false;
          try { hit = el.matches(r.selectorText); } catch (e) {}
          if (!hit) continue;
          let any = false;
          for (const p of r.style) if (p.startsWith('--')) { declared[p.slice(2)] = r.style.getPropertyValue(p).trim(); any = true; }
          if (any) selectors.add(r.selectorText);
        }
      };
      for (const sheet of [...document.styleSheets, ...(document.adoptedStyleSheets || [])]) { try { walk(sheet.cssRules); } catch (e) {} }
      for (const p of el.style) if (p.startsWith('--')) declared[p.slice(2)] = el.style.getPropertyValue(p).trim();
      const cs = getComputedStyle(el);
      const computed = {};
      for (const p of cs) if (p.startsWith('--')) computed[p.slice(2)] = cs.getPropertyValue(p).trim();
      return { declared, computed, selectors: [...selectors] };
    });
    const odd = found.selectors.filter((s) => s !== 'html' && s !== ':root');
    if (odd.length) problems.push(`${mode}: rules on <html> with other selectors (${odd.join(', ')}): their order isn't the cascade's`);
    const kept = Object.fromEntries(Object.keys(found.declared).filter((k) => !SKIP.test(k) && found.declared[k] !== '').sort().map((k) => [k, found.declared[k]]));
    // The table, alone on a blank page of the same size, has to compute every name as HA's page does: nothing it
    // names is missing, and nothing else on HA's page changes them.
    const blank = await ctx.newPage();
    await blank.setContent('<!DOCTYPE html><html><head><style>:root {' + Object.entries(kept).map(([k, v]) => `--${k}: ${v};`).join('') + '}</style></head><body></body></html>');
    const again = await blank.evaluate((names) => {
      const cs = getComputedStyle(document.documentElement);
      return Object.fromEntries(names.map((k) => [k, cs.getPropertyValue('--' + k).trim()]));
    }, Object.keys(kept));
    for (const k of Object.keys(kept)) {
      if (again[k] !== (found.computed[k] ?? '')) problems.push(`${mode}: --${k} computes to "${again[k]}" from the table, "${found.computed[k]}" on HA's page`);
    }
    table[mode] = kept;
    await ctx.close();
  }
} finally {
  await browser.close();
}
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
const json = JSON.stringify(table, null, 1) + '\n';
if (process.argv.includes('--check')) {
  let committed = '';
  try { committed = readFileSync(OUT, 'utf8'); } catch {}
  if (committed !== json) { console.error(`${OUT} differs from what frontend ${FRONTEND} declares: run node tools/vitro-parity/ha-root-vars.mjs`); process.exit(1); }
  console.log(`ha-root-vars.json matches frontend ${FRONTEND}`);
  process.exit(0);
}
mkdirSync(dirname(OUT), { recursive: true });
writeFileSync(OUT, json);
console.log(`wrote ${OUT}: ${Object.keys(table.light).length} light, ${Object.keys(table.dark).length} dark variables (frontend ${FRONTEND})`);
process.exit(0);
