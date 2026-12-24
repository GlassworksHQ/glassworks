// The capture behind Vitro's locale tables (lib/localecapture.mjs), with Node's `Intl` standing in for Firefox's, the
// Firefox it takes (lib/localefirefox.mjs), and the committed tables.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { captureTable } from '../lib/localecapture.mjs';
import { assertFirefoxMajor, parseFirefoxVersion, parseGeckoMajor, parseGeckoPin } from '../lib/localefirefox.mjs';
import { unneeded } from '../lib/panelwords.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const LOCALE = join(ROOT, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale');
const languages = JSON.parse(readFileSync(join(LOCALE, 'languages.json'), 'utf8'));
const table = (tag) => JSON.parse(readFileSync(join(LOCALE, `${tag}.json`), 'utf8'));

test('a table has the templates and the names they use', () => {
  const en = captureTable('en');
  const day = en.date['miniGraphDayTime.h12'];
  assert.equal(day.t.replace(/\u202f/g, ' '), '{d} {E}, {h}:{mm} {a}');
  assert.deepEqual(en.names[day.weekdays], ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']);
  assert.deepEqual(en.names[day.dayPeriods], ['AM', 'PM']);
  assert.equal(en.number.minGrouping, 1);
  assert.equal(captureTable('pl').number.minGrouping, 2, 'grouped from five digits on');
  assert.equal(en.currency.sym.USD, '$');
  for (const tag of ['he', 'ja', 'fa', 'de', 'hu']) assert.ok(captureTable(tag).date.date.t, tag);
});

test('a locale the browser lacks, or a template that writes other words, gives no table', (t) => {
  assert.throws(() => captureTable('tlh'), /has no such locale/);
  // A browser that names a month differently later in the year than in the names the capture reads.
  const { format } = Object.getOwnPropertyDescriptors(Intl.DateTimeFormat.prototype);
  t.after(() => Object.defineProperty(Intl.DateTimeFormat.prototype, 'format', format));
  Object.defineProperty(Intl.DateTimeFormat.prototype, 'format', { ...format, get() { return (ms) => format.get.call(this)(ms).replace('December', 'Dec'); } });
  assert.throws(() => captureTable('en'), /its template .* makes "Tuesday, December 1"/);
});

test('only the Firefox of the GeckoView pin is taken', () => {
  const gradle = readFileSync(join(ROOT, 'engines/engine-gecko/build.gradle.kts'), 'utf8');
  assert.equal(languages.geckoview, parseGeckoPin(gradle), 'GeckoView moved since the tables were captured: run locale-data.mjs');
  assert.equal(Number(languages.firefox.split('.')[0]), parseGeckoMajor(gradle), "the tables are another Firefox's: run locale-data.mjs");
  assert.equal(parseGeckoMajor('api("org.mozilla.geckoview:geckoview-$s1Abi:159.0.20261102144711")'), 159);
  assert.throws(() => parseGeckoMajor('dependencies {}'));
  assert.equal(parseFirefoxVersion('Mozilla Firefox 159.0\n'), '159.0');
  assert.equal(assertFirefoxMajor('Mozilla Firefox 159.0.2\n', 159), '159.0.2');
  assert.throws(() => assertFirefoxMajor('Mozilla Firefox 142.0.1\n', 159), /major 142.*159/);
  assert.throws(() => assertFirefoxMajor('Chromium 141.0\n', 159));
});

test("every committed table has every format, each with its names, and is one browser's", () => {
  const formats = Object.keys(captureTable('en').date).sort();
  for (const tag of languages.tags) {
    const { date, names, tag: own, source } = table(tag);
    assert.equal(own, tag);
    assert.equal(source, undefined, tag);
    assert.deepEqual(Object.keys(date).sort(), formats, tag);
    for (const [key, f] of Object.entries(date)) {
      for (const k of ['months', 'weekdays', 'dayPeriods']) if (k in f) assert.ok(names[f[k]], `${tag}: ${key}'s ${k}`);
    }
  }
});

test("the words GeckoView writes where Chromium's differ (#3974, #3975, #3976)", () => {
  assert.equal(table('es').date['dateTime.h23'].t, '{d} de {Mt} de {y} a las {HH}:{mm}');
  const th = table('th');
  assert.deepEqual(th.names[th.date['time.h12'].dayPeriods], ['AM', 'PM']);
  assert.equal(table('it').number.minGrouping, 2);
  assert.equal(table('de').unitNarrow.hour['1'], '{0}h');
});

test('a mark Chromium no longer needs is named (panel_words)', () => {
  const panel = { unitNarrow: { hour: { 1: '{0}h' } }, date: { 'time.h12': { t: '{h}:{mm} {a}', dayPeriods: 0 } }, names: [['am', 'pm']] };
  const chromium = { unitNarrow: { hour: { 1: '{0} Std.' } }, date: { 'time.h12': { t: '{h}:{mm}\u202f{a}', dayPeriods: 1 } }, names: [[], ['am', 'pm']] };
  assert.deepEqual(unneeded({ id: 'a', differs: ['unitNarrow.hour'] }, panel, chromium), []);
  assert.match(unneeded({ id: 'a', differs: ['date:time.h12'] }, panel, chromium)[0], /a: Chromium writes date:time.h12 as the panel does/);
  assert.match(unneeded({ id: 'a', differs: ['unitNarrow.day'] }, panel, chromium)[0], /no unitNarrow.day/);
});
