#!/usr/bin/env node
// Print the HA frontend element variable table to stdout (progress on stderr).
// Run with --check to compare the committed declarations against all three built HA frontends.
// An empty custom theme writes nothing in light mode. One extra property makes processTheme include
// derivedStyles. In dark mode the same probe also gets darkSemanticVariables and darkColorVariables.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { launch } from './lib/browser.mjs';
import { startFake } from './lib/fake.mjs';

const root = resolve(fileURLToPath(new URL('../../', import.meta.url)));
const corpus = join(root, 'engines/engine-vitro/src/test/parity');
const pin = join(root, 'tools/vitro-parity/frontend_pin.py');
const python = (...args) => execFileSync('python3', args, { cwd: root, encoding: 'utf8' }).trim();
const sorted = entries => Object.fromEntries(entries.sort(([a], [b]) => a < b ? -1 : a > b ? 1 : 0));

async function capture(browser, release) {
  // October predates the parity harness's release list. Use its wheel without changing the harness pins.
  process.env.GW_VITRO_PARITY_HA = release === '2026.10' ? '2026.11' : release;
  const frontend = release === '2026.10' ? '20260930.5' : python(pin, '--version');
  if (release === '2026.10') {
    process.env.GW_PERF_FRONTEND = python('-c', 'import sys; sys.path.insert(0,"tools/perf"); import hafrontend; ' +
      'print(hafrontend.root("20260930.5","9cc03b3d2a43e93c6e57cc20b322c98cce61be7a35d7c1df1021e279d22d1f9b"))');
  } else delete process.env.GW_PERF_FRONTEND;
  const cards = ['Probe', 'default', 'Missing', 'Empty', ''].map(theme => ({ type: 'entities', entities: [], title: theme || 'Absent', theme }));
  const id = 'element-vars';
  const { origin, path, post, stop } = await startFake(root, corpus, { cards, id });
  const data = { frontend };
  try {
    await post('/vitro-parity/case', { id, fixture: {}, themes: { Probe: { 'scope-test': '1' }, Empty: {} } });
    for (const mode of ['light', 'dark']) {
      const page = await browser.newPage({ colorScheme: mode });
      await page.addInitScript(url => {
        localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'element-vars', token_type: 'Bearer',
          expires_in: 1e9, hassUrl: url, clientId: url + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
      }, origin);
      await page.goto(origin + path);
      const elements = page.locator('hui-entities-card');
      await elements.nth(cards.length - 1).waitFor({ state: 'attached' });
      await page.locator('hui-entities-card[style*="--scope-test"]').first().waitFor({ state: 'attached' });
      const values = await elements.evaluateAll(list => Object.fromEntries(list.map(el => [
        el._config.title, Object.fromEntries(Object.keys(el.__themes?.keys || {}).filter(k => k !== '--scope-test')
          .map(k => [k.slice(2), el.style.getPropertyValue(k).trim()])),
      ])));
      await page.close();
      assert.deepEqual(values.Absent, {});
      for (const name of ['default', 'Missing', 'Empty']) assert.deepEqual(values[name], mode === 'dark' ? values.Probe : {});
      assert.ok(values.Probe['primary-text-color']);
      const probe = new Map(Object.entries(values.Probe));
      const derived = new Set();
      // processTheme adds these after the theme overrides. Recreate them at that point in Vitro too.
      for (const [name, value] of probe) {
        if (!/^#(?:[a-f0-9]{3,4}|[a-f0-9]{6}|[a-f0-9]{8})$/i.test(value)) continue;
        const hex = value.length <= 5 ? value.slice(1, 4).replace(/./g, '$&$&') : value.slice(1, 7);
        const rgb = hex.match(/../g).map(v => parseInt(v, 16)).join(',');
        const key = 'rgb-' + name;
        assert.equal(probe.get(key), rgb, name);
        derived.add(key);
      }
      data[mode] = sorted([...probe].filter(([k]) => !derived.has(k)));
    }
    console.error(release, frontend, Object.keys(data.light).length, Object.keys(data.dark).length);
    return data;
  } finally { stop(); }
}

// A null removes a name present in the newer version.
function delta(base, next) {
  return sorted([...new Set([...Object.keys(base), ...Object.keys(next)])]
    .filter(k => base[k] !== next[k]).map(k => [k, next[k] ?? null]));
}

const browser = await launch();
try {
  const newest = execFileSync('python3', [pin, '--default'], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, GW_VITRO_PARITY_HA: '' },
  }).trim();
  assert.equal(newest, '2026.12', `Update ha-element-vars.mjs for new default release ${newest}`);
  const base = await capture(browser, newest);
  const table = { _comment: 'HA frontend element declarations (Apache-2.0, Copyright Home Assistant contributors). Run tools/vitro-parity/ha-element-vars.mjs to update.',
    frontend: base.frontend, light: base.light, dark: delta(base.light, base.dark) };
  for (const release of ['2026.11', '2026.10']) {
    const older = await capture(browser, release);
    table[release] = { frontend: older.frontend, light: delta(base.light, older.light), dark: delta(base.dark, older.dark) };
  }
  const json = JSON.stringify(table, null, 2) + '\n';
  if (process.argv.includes('--check')) {
    const { default: committed } = await import(
      '../../engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/theme/ha-element-vars.json',
      { with: { type: 'json' } },
    );
    if (JSON.stringify(committed, null, 2) + '\n' !== json) {
      throw new Error('Stale HA element variables. Run: node tools/vitro-parity/ha-element-vars.mjs > ha-element-vars.json.tmp && mv ha-element-vars.json.tmp engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/theme/ha-element-vars.json');
    }
  } else process.stdout.write(json);
} finally { await browser.close(); }
