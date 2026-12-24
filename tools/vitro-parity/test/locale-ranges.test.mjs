// Firefox range-format capture helpers (#3477): major-version guard against the GeckoView pin and minimal patching
// of dateShortRange.* and names in committed locale tables.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { assertFirefoxMajor, parseFirefoxVersion, parseGeckoMajor, patchDateStyleTable, patchRangeTable } from '../lib/localeranges.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');

test('parseGeckoMajor reads the pinned GeckoView major version from engine-gecko', () => {
  const gradle = readFileSync(join(ROOT, 'engines/engine-gecko/build.gradle.kts'), 'utf8');
  const major = parseGeckoMajor(gradle);
  assert.ok(Number.isInteger(major) && major >= 100, `expected GeckoView major version, got ${major}`);
  assert.equal(parseGeckoMajor('api("org.mozilla.geckoview:geckoview-$s1Abi:159.0.20261102144711")'), 159);
  assert.throws(() => parseGeckoMajor('dependencies {}'));
});

test('assertFirefoxMajor accepts only the pinned GeckoView major version', () => {
  assert.equal(parseFirefoxVersion('Mozilla Firefox 159.0\n'), '159.0');
  assert.equal(assertFirefoxMajor('Mozilla Firefox 159.0\n', 159), '159.0');
  assert.equal(assertFirefoxMajor('Mozilla Firefox 159.0.2\n', 159), '159.0.2');
  assert.throws(() => assertFirefoxMajor('Mozilla Firefox 142.0.1\n', 159), /major 142.*159/);
  assert.throws(() => assertFirefoxMajor('Mozilla Firefox 162.0.1\n', 159), /major 162.*159/);
  assert.throws(() => assertFirefoxMajor('Chromium 141.0\n', 159));
});

test('patchRangeTable updates only dateShortRange.* and appends new month names without renumbering', () => {
  const existing = {
    tag: 'ja',
    number: { decimal: '.' },
    date: {
      dateShort: { t: '{y}/{MM}/{dd}' },
      'dateShortRange.sameMonth': { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
      'dateShortRange.sameYear': { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
      'dateShortRange.otherYear': { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
    },
    names: [['1月', '2月']],
  };
  const same = patchRangeTable(existing, {
    sameMonth: { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
    sameYear: { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
    otherYear: { t: '{y}/{MM}/{dd}～{>y}/{>MM}/{>dd}' },
  });
  assert.equal(same.changed, false);
  assert.equal(same.table, existing);

  const patched = patchRangeTable(existing, {
    sameMonth: { t: '{y}年{M}月{d}日～{>d}日' },
    sameYear: { t: '{y}年{Mt}{d}日～{>Mt}{>d}日', months: ['1月', '2月'] },
    otherYear: { t: '{y}年{Mt}{d}日～{>y}年{>Mt}{>d}日', months: ['Jan', 'Feb'] },
  });
  assert.equal(patched.changed, true);
  assert.deepEqual(patched.table.number, existing.number);
  assert.deepEqual(patched.table.date.dateShort, existing.date.dateShort);
  assert.deepEqual(patched.table.date['dateShortRange.sameMonth'], { t: '{y}年{M}月{d}日～{>d}日' });
  // Reused existing index 0 for identical month list.
  assert.deepEqual(patched.table.date['dateShortRange.sameYear'], { t: '{y}年{Mt}{d}日～{>Mt}{>d}日', months: 0 });
  // Appended new month list at index 1 without touching index 0.
  assert.deepEqual(patched.table.date['dateShortRange.otherYear'], { t: '{y}年{Mt}{d}日～{>y}年{>Mt}{>d}日', months: 1 });
  assert.deepEqual(patched.table.names, [['1月', '2月'], ['Jan', 'Feb']]);
});

test('patchDateStyleTable updates only dateStyle* keys and appends new name lists without renumbering', () => {
  const existing = {
    tag: 'en-GB',
    number: { decimal: '.' },
    date: {
      dateShort: { t: '{d} {Mt} {y}', months: 0 },
      dateStyleShort: { t: '{dd}/{MM}/{y}' },
      dateStyleMedium: { t: '{d} {Mt} {y}', months: 0 },
      dateStyleLong: { t: '{d} {Mt} {y}', months: 1 },
      dateStyleFull: { t: '{E} {d} {Mt} {y}', months: 1, weekdays: 2 },
    },
    names: [['Jan', 'Feb'], ['January', 'February'], ['Sunday', 'Monday']],
  };
  const patched = patchDateStyleTable(existing, {
    dateStyleShort: { t: '{dd}/{MM}/{y}' },
    dateStyleMedium: { t: '{d} {Mt} {y}', months: ['Jan', 'Feb'] },
    dateStyleLong: { t: '{d} {Mt} {y}', months: ['January', 'February'] },
    dateStyleFull: { t: '{E}, {d} {Mt} {y}', months: ['January', 'February'], weekdays: ['Sunday', 'Monday'] },
  });
  assert.equal(patched.changed, true);
  assert.deepEqual(patched.table.date.dateShort, existing.date.dateShort);
  assert.deepEqual(patched.table.date.dateStyleFull, { t: '{E}, {d} {Mt} {y}', months: 1, weekdays: 2 });
  assert.equal(patched.table.names.length, 3);
});
