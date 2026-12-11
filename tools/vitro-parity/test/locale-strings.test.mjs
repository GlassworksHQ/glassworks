// locale-data.mjs's key list (#1966): every literal key and every key the code builds (BUILT_KEYS), and a built key
// whose source no longer builds it reported, so the list follows the code. Pure: no frontend, no browser.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { BUILT_KEYS } from '../lib/localekeys.mjs';
import { usedKeys } from '../lib/localestrings.mjs';

const sourceOf = (key) => BUILT_KEYS.find((b) => b.key === key).source;

test('a built key is used though no literal names it whole', () => {
  const climate = '/repo/src/main/java/' + sourceOf('ui.components.climate-control.temperature_up');
  const light = '/repo/src/main/java/' + sourceOf('ui.panel.lovelace.strategy.light.on');
  const { keys, stale } = usedKeys({
    [climate]: 'HaText.ui("ui.components.climate-control." + when (handle) { else -> "temperature_up" })\nHaText.ui("ui.card.common.turn_on")',
    [light]: 'localize("ui.panel.lovelace.strategy.light.$state", emptyMap())',
  });
  for (const { key } of BUILT_KEYS) assert.ok(keys.includes(key), key);
  assert.ok(keys.includes('ui.card.common.turn_on'), 'and the literal ones');
  assert.deepEqual(stale, []);
});

test('a built key whose source no longer builds it is stale', () => {
  const { stale } = usedKeys({ '/repo/src/main/java/dev/glassworks/engine/vitro/cards/MoreInfoClimate.kt': 'nothing here' });
  assert.ok(stale.some((s) => s.startsWith('ui.components.climate-control.temperature_up (')), stale.join('\n'));
  assert.ok(stale.some((s) => s.startsWith('ui.panel.lovelace.strategy.light.on (')), 'its source file is gone too');
});

test('the keys are sorted and each once', () => {
  const { keys } = usedKeys({ '/a.kt': '"ui.card.lock.lock" "ui.card.lock.lock" "state.default.on"' });
  assert.deepEqual(keys, [...new Set(keys)].sort());
});
