// Unit check for island-bridge.js's vitroBlankBeforeUnit: matches HA's blankBeforeUnit / blankBeforePercent
// (U+00A0 no-break space before units and before % in cs/de/fi/fr/sk/sv, empty before ° and % elsewhere).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const SOURCE = readFileSync(
  join(ROOT, 'engines', 'engine-vitro', 'src', 'main', 'resources', 'dev', 'glassworks', 'engine', 'vitro', 'island', 'island-bridge.js'),
  'utf8',
);

function loadBlankBeforeUnit() {
  const match = SOURCE.match(/function vitroBlankBeforeUnit\([\s\S]*?\n\}/);
  assert.ok(match, 'vitroBlankBeforeUnit definition found in island-bridge.js');
  const ctx = vm.createContext({ haLocale: { language: 'en' } });
  vm.runInContext(match[0], ctx);
  return ctx.vitroBlankBeforeUnit;
}

test('vitroBlankBeforeUnit returns U+00A0 like HA blankBeforeUnit and blankBeforePercent', () => {
  const fn = loadBlankBeforeUnit();
  assert.equal(fn('°', { language: 'en' }), '');
  assert.equal(fn('°', { language: 'fr' }), '');
  assert.equal(fn('%', { language: 'en' }), '');
  assert.equal(fn('%'), '');
  for (const lang of ['cs', 'de', 'fi', 'fr', 'sk', 'sv']) {
    assert.equal(fn('%', { language: lang }), '\u00A0', `percent in ${lang}`);
  }
  assert.equal(fn('°C', { language: 'en' }), '\u00A0');
  assert.equal(fn('kWh', { language: 'en' }), '\u00A0');
});
