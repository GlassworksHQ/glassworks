/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import test from 'node:test';
import assert from 'node:assert/strict';
import { FOCUS_JS, searchHasFocus, typePickerSearch } from '../lib/pickersearch.mjs';

// The deepest focused elements the host capture logged on the History picker (#2815).
const SEARCH_INPUT = { tag: 'input', hosts: ['wa-input', 'ha-input-search', 'ha-picker-combo-box', 'ha-generic-picker', 'ha-target-picker', 'ha-sources-picker', 'ha-panel-history', 'home-assistant-main', 'home-assistant'] };
const POPOVER_DIALOG = { tag: 'dialog', hosts: ['wa-popover', 'ha-generic-picker', 'ha-target-picker', 'ha-sources-picker', 'ha-panel-history', 'home-assistant-main', 'home-assistant'] };
const VALUE_JS = 'search value';

/**
 * A page whose picker focuses its popover's dialog first and its search input [focusAtMs] later, on a fake clock:
 * keys typed before that go to the dialog and are lost, as on the tablet frame.
 */
function latePage(focusAtMs) {
  let clock = 0;
  let value = '';
  const focused = () => clock >= focusAtMs;
  const typedAt = [];
  return {
    now: () => clock,
    typedAt,
    get value() { return value; },
    keyboard: {
      async type(text, { delay = 0 } = {}) {
        for (const ch of text) {
          typedAt.push(clock);
          if (focused()) value += ch;
          clock += delay;
        }
      },
    },
    async evaluate(js) {
      if (js === FOCUS_JS) return focused() ? SEARCH_INPUT : POPOVER_DIALOG;
      if (js === VALUE_JS) return value;
      throw new Error(`unexpected script ${js}`);
    },
    async waitForTimeout(ms) { clock += ms; },
  };
}

test('the search input counts as focused, the popover dialog does not', () => {
  assert.equal(searchHasFocus(SEARCH_INPUT), true);
  assert.equal(searchHasFocus(POPOVER_DIALOG), false);
  assert.equal(searchHasFocus(null), false);
  assert.equal(searchHasFocus({ tag: 'input', hosts: ['wa-input', 'ha-input-search', 'ha-filter-pane'] }), false, "another pane's search field");
});

test('a search typed before the picker focuses its field waits for the field and takes every key (#2815)', async () => {
  const page = latePage(150);
  await typePickerSearch(page, 'kit', { valueJs: VALUE_JS, now: page.now });
  assert.equal(page.value, 'kit');
  assert.ok(page.typedAt[0] >= 150, `the first key went in at ${page.typedAt[0]} ms, before the field had focus at 150 ms`);
});

test('a field that never takes focus fails by name within the bound, typing nothing', async () => {
  const page = latePage(Infinity);
  await assert.rejects(
    typePickerSearch(page, 'kit', { valueJs: VALUE_JS, now: page.now, focusTimeoutMs: 2000 }),
    /HA's picker search field never took focus/,
  );
  assert.deepEqual(page.typedAt, []);
  assert.ok(page.now() <= 2100, `gave up at ${page.now()} ms`);
});

test('a field focused from the start is typed into at once', async () => {
  const page = latePage(0);
  await typePickerSearch(page, 'kit', { valueJs: VALUE_JS, now: page.now });
  assert.equal(page.value, 'kit');
  assert.equal(page.typedAt[0], 0);
});
