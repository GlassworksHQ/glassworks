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
function latePage(focusAtMs, { takes = true } = {}) {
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
          if (focused() && takes) value += ch;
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

test('a focused field that never holds the search fails by name within its bound', async () => {
  const page = latePage(0, { takes: false });
  await assert.rejects(
    typePickerSearch(page, 'kit', { valueJs: VALUE_JS, now: page.now, valueTimeoutMs: 1500 }),
    /HA's picker search didn't take "kit"/,
  );
  assert.equal(page.typedAt.length, 3, 'typed once, not again');
  assert.ok(page.now() <= 1500 + 3 * 20 + 100, `gave up at ${page.now()} ms`);
});

/**
 * A document graph as FOCUS_JS reads it: each element's localName, its root node (the document or a shadow root,
 * whose host is the element that owns it) and its own shadow root's activeElement.
 */
function focusGraph(names) {
  const document = { activeElement: null, host: undefined };
  document.getRootNode = () => document;
  let root = document;
  let parent = null;
  for (const name of names) {
    const el = { localName: name, shadowRoot: null };
    const at = root;
    el.getRootNode = () => at;
    if (parent) parent.shadowRoot.activeElement = el; else document.activeElement = el;
    el.shadowRoot = { activeElement: null, host: el };
    el.shadowRoot.getRootNode = () => el.shadowRoot;
    root = el.shadowRoot;
    parent = el;
  }
  // The innermost focused element has no focused element in a shadow root of its own.
  if (parent) parent.shadowRoot = null;
  return document;
}
const readFocus = (document) => new Function('document', `return ${FOCUS_JS}`)(document);

test('FOCUS_JS follows focus through nested shadow roots to the search input and names each host', () => {
  const focus = readFocus(focusGraph(['home-assistant', 'ha-generic-picker', 'ha-picker-combo-box', 'ha-input-search', 'wa-input', 'input']));
  assert.deepEqual(focus, { tag: 'input', hosts: ['wa-input', 'ha-input-search', 'ha-picker-combo-box', 'ha-generic-picker', 'home-assistant'] });
  assert.equal(searchHasFocus(focus), true);
});

test("FOCUS_JS stops at the popover's dialog while it holds focus", () => {
  const focus = readFocus(focusGraph(['home-assistant', 'ha-generic-picker', 'wa-popover', 'dialog']));
  assert.deepEqual(focus, { tag: 'dialog', hosts: ['wa-popover', 'ha-generic-picker', 'home-assistant'] });
  assert.equal(searchHasFocus(focus), false);
  assert.equal(readFocus(focusGraph([])), null, 'nothing focused');
});

test('a field focused from the start is typed into at once', async () => {
  const page = latePage(0);
  await typePickerSearch(page, 'kit', { valueJs: VALUE_JS, now: page.now });
  assert.equal(page.value, 'kit');
  assert.equal(page.typedAt[0], 0);
});
