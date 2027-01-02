/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Manage's scripts run in browsers as old as Safari 15 and Chrome 100, which an iPhone or a wall tablet may be stuck with. One
// of these in a module stops all of it there, or the part that uses it: none is used without a way for those.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';

const dir = new URL('../../main/assets/manage/', import.meta.url);

/** What came later, and the first Safari and Chrome with it. */
const LATER = [
  ['a lookbehind (Safari 16.4)', /\(\?<[=!]/],
  ['a static block (Safari 16.4)', /\bstatic\s*\{/],
  ["the regular expression's v flag (Safari 17, Chrome 112)", /\/[a-z]*v[a-z]*\.(?:test|exec)\(|RegExp\([^)]*,\s*'[a-z]*v/],
  ['import attributes (Safari 17.2, Chrome 123)', /\bimport\b[^;]*\bwith\s*\{/],
  ['at() (Safari 15.4)', /\.at\(-?\d/],
  ['findLast, findLastIndex (Safari 15.4)', /\.findLast(?:Index)?\(/],
  ['toSorted, toReversed, toSpliced (Safari 16, Chrome 110)', /\.to(?:Sorted|Reversed|Spliced)\(/],
  ['groupBy, fromAsync, withResolvers, hasOwn, canParse', /\b(?:Object|Map)\.groupBy\(|\.fromAsync\(|\.withResolvers\(|Object\.hasOwn\(|URL\.canParse\(/],
  ['structuredClone (Safari 15.4)', /\bstructuredClone\(/],
  ['AbortSignal.timeout, AbortSignal.any (Safari 16, Chrome 103)', /AbortSignal\.(?:timeout|any)\(/],
  ['set methods (Safari 17, Chrome 122)', /\.(?:isSubsetOf|isSupersetOf|isDisjointFrom|symmetricDifference)\(/],
  ['randomUUID, requestIdleCallback, checkVisibility, scrollend', /\.randomUUID\(|requestIdleCallback\(|\.checkVisibility\(|['"]scrollend['"]/],
  ['a popover or beforetoggle (Safari 17, Chrome 114)', /Popover\(|beforetoggle/],
  ['a dialog without a way for a browser that has none (Safari 15.4)', /(?<!big\.showModal \? big)\.showModal\(\)/],
];

test('no script of Manage needs a browser newer than Safari 15 or Chrome 100', () => {
  const scripts = readdirSync(dir).filter((f) => f.endsWith('.js'));
  assert.ok(scripts.length > 10);
  const found = scripts.flatMap((f) => readFileSync(new URL(f, dir), 'utf8').split('\n')
    .flatMap((line, i) => LATER.filter(([, pattern]) => pattern.test(line)).map(([what]) => f + ':' + (i + 1) + ': ' + what)));
  assert.deepEqual(found, []);
});
