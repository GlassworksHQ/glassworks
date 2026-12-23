// The formats the locale tables take from Firefox (lib/localeformats.mjs): a template makes the browser's own words, and
// patching one adds its keys and name lists without touching anything else.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { FIREFOX_FORMATS, captureFormats, patchFormats } from '../lib/localeformats.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const LOCALE = join(ROOT, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale');
const table = (tag) => JSON.parse(readFileSync(join(LOCALE, `${tag}.json`), 'utf8'));

test('a capture is a template with the names it uses, checked against the browser over a week and a year', () => {
  // Node's own Intl stands in for Firefox's: the check inside captureFormats throws where a template is wrong.
  const en = captureFormats('en', FIREFOX_FORMATS);
  assert.equal(en.ok, true);
  assert.equal(en.formats['miniGraphDayTime.h12'].t.replace(/\u202f/g, ' '), '{d} {E}, {h}:{mm} {a}');
  assert.deepEqual(en.formats['miniGraphDayTime.h12'].weekdays, ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']);
  assert.deepEqual(en.formats['miniGraphTime.h12'].dayPeriods, ['AM', 'PM']);
  for (const tag of ['he', 'ja', 'fa', 'de', 'hu']) assert.equal(captureFormats(tag, FIREFOX_FORMATS).ok, true, tag);
});

test('patching adds the keys after the others and only new name lists', () => {
  const old = { tag: 'en', date: { time: { t: '{h}:{mm} {a}', dayPeriods: 0 } }, names: [['AM', 'PM']], amPm: true };
  const { table: got, changed } = patchFormats(old, {
    'a.h12': { t: '{E} {h} {a}', weekdays: ['Sun'], dayPeriods: ['AM', 'PM'], hc: 'h12' },
  });
  assert.deepEqual(changed, ['a.h12']);
  assert.deepEqual(got.date, { time: old.date.time, 'a.h12': { t: '{E} {h} {a}', weekdays: 1, dayPeriods: 0, hc: 'h12' } });
  assert.deepEqual(got.names, [['AM', 'PM'], ['Sun']]);
  assert.deepEqual(old.names, [['AM', 'PM']], 'the old table is left alone');
  assert.deepEqual(patchFormats(got, { 'a.h12': { t: '{E} {h} {a}', weekdays: ['Sun'], dayPeriods: ['AM', 'PM'], hc: 'h12' } }), { table: got, changed: [] });
});

test('every committed table has every format, from the Firefox languages.json records', () => {
  const languages = JSON.parse(readFileSync(join(LOCALE, 'languages.json'), 'utf8'));
  assert.match(languages.formatsFirefox, /^\d+\./);
  for (const tag of languages.tags) {
    const t = table(tag);
    for (const key of Object.keys(FIREFOX_FORMATS)) {
      assert.ok(t.date[key]?.t, `${tag} has no ${key}`);
      for (const k of ['weekdays', 'dayPeriods']) if (k in t.date[key]) assert.ok(t.names[t.date[key][k]], `${tag}: ${key}'s ${k}`);
    }
  }
});
