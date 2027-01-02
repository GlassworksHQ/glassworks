#!/usr/bin/env node
// Vitro's locale tables: what HA's frontend gets from the browser to show numbers, dates and times in the signed-in
// user's language and formats, captured once from the browser that draws HA's page on a panel.
//
// HA's frontend formats everything with the browser's `Intl` (formatNumber, formatDateTime, relativeTime, useAmPm,
// firstWeekday). Vitro draws natively, so it gets the same answers from a table (TableIntlSource, the maintainer's
// choice over the panel's own ICU, 2026-11-25): for every language the pinned frontend ships (plus the number locales
// HA's number_format picks, "en-US" and "de-CH"), this script asks Firefox's Intl (lib/localecapture.mjs) for
//   - numbers: decimal and group marks, grouping sizes, minimum grouping digits, digits, minus sign; and how money is written;
//   - plural categories of the integers 0-199 (Intl.PluralRules), for relative times;
//   - relative times (Intl.RelativeTimeFormat, numeric "auto") and unit amounts, long, short and narrow;
//   - every Intl.DateTimeFormat option set HA's common/datetime functions use, and the calendar's, the clock card's and
//     mini-graph-card's, as a template of fields and literals, with the names each format uses (shared in one list per
//     locale), checked against the browser's own words over a year;
//   - useAmPm's test and the first day of the week (Intl.Locale weekInfo).
//
// Firefox, because GeckoView draws HA's page on a panel, and its language data isn't Chromium's (#3974, #3975, #3976:
// "a las" in Spanish, "1234,5" in Italian, "2h" in German). The host captures of the parity harness still run in Chromium,
// so a reference can hold Chromium's words where the two differ. Set FIREFOX=<path>, else `firefox` on PATH; a run refuses
// another major version than `engines/engine-gecko/build.gradle.kts`'s GeckoView pin. HA's own page has the same `Intl`: its
// bundle replaces a part of it only where the browser lacks something, which Firefox 159 doesn't (frontend 20261125.5).
//
// The tables are Unicode CLDR data (through Firefox's ICU), under the Unicode License v3 (LICENSES/Unicode-3.0.txt).
// They ship in the APKs, so THIRD-PARTY-NOTICES.md names them ("Vitro's locale tables") with the Firefox version
// languages.json records: update that entry when a new capture changes the browser. The test string files are HA
// frontend strings (Apache-2.0), listed there too.
//
// On a merge conflict in the tables, take either side's and run this again: it writes every table whole.
//
// HA's UI words aren't bundled: Vitro reads them from the signed-in HA (HaFrontend). For the tests only, this script
// also copies HA's English, German, French and Russian (few and many plural forms, #2971) for every frontend key
// Vitro's code names from the pinned frontend (core, then the fragments) into
// engines/engine-vitro/src/test/resources/…/locale/strings-<lang>.json, and fails on a key the frontend doesn't have.
//
// Touches: reads the harness's pinned frontend (tools/vitro-parity/frontend_pin.py fetches it into ~/.cache/glassworks-perf on first
// use), reads engines/engine-vitro's Kotlin sources, launches headless Firefox (FIREFOX=<path>, or `firefox`)
// with a profile of its own on a page this script serves on 127.0.0.1, and writes
// engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale/ (<tag>.json per locale and
// languages.json) and the test string files. No Home Assistant, no device.
//
//   node tools/vitro-parity/locale-data.mjs                  # everything: the tables (from Firefox) and the test strings
//   node tools/vitro-parity/locale-data.mjs --strings        # the test strings only, no browser
//   node tools/vitro-parity/locale-data.mjs --check          # fails unless the committed strings are what this makes (CI)
//
// The test strings are every frontend key Vitro's code names (lib/localekeys.mjs: each literal, and BUILT_KEYS, the
// keys it builds at run time), so never add one to the string files by hand (#1966: lanes did, to strings-en.json
// only, and a real run then dropped them): a built key goes in BUILT_KEYS, and `--strings` writes every test language.
// A key of another release than the pinned one is listed with its English, by release, next to the string files: newer-en.json
// for a release after it, older-en.json for one before it that Vitro still supports and whose key the pinned one dropped (the
// last release that has it). An entry the pinned frontend has, or nothing uses, fails. older-en.json's words are also compared
// with that release's own frontend, when it's in the cache.
// `--check` also fails when languages.json names another frontend or GeckoView than their pins, or other languages than
// the frontend ships: then a full run is due, whatever it changes.
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { assertFirefoxMajor, captureInFirefox, parseGeckoMajor, parseGeckoPin } from './lib/localefirefox.mjs';
import { kotlinFiles, testStrings, translationFiles, usedKeys, within } from './lib/localestrings.mjs';
import { missingKeys, newerKeys, otherWords } from './lib/newerkeys.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');
const OUT = join(ROOT, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale');
const SRC = join(ROOT, 'engines/engine-vitro/src/main/java');
const TEST_OUT = join(ROOT, 'engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/locale');
// The tables ship in the app, labelled with the frontend they came from: only the pinned build (the selected release's,
// GW_VITRO_PARITY_HA, else the corpus's default), never a stub GW_PERF_FRONTEND points at.
if (process.env.GW_PERF_FRONTEND) {
  console.error('GW_PERF_FRONTEND is set: locale-data.mjs reads the pinned frontend only (unset it)');
  process.exit(2);
}
const FRONTEND = execFileSync('python3', [join(HERE, 'frontend_pin.py')], { encoding: 'utf8' }).trim();
const FRONTEND_VERSION = execFileSync('python3', [join(HERE, 'frontend_pin.py'), '--version'], { encoding: 'utf8' }).trim();

const GECKO = readFileSync(join(ROOT, 'engines/engine-gecko/build.gradle.kts'), 'utf8');

// The number locales formatNumber picks for a number_format other than "language" (numberFormatToLocale).
const NUMBER_TAGS = ['en-US', 'de-CH', 'it', 'sv', 'cs'];

/** Every Kotlin source of Vitro's, by path: where the keys come from ([usedKeys]). */
function sources() {
  return Object.fromEntries(kotlinFiles(SRC).map((f) => [f, readFileSync(f, 'utf8')]));
}

/**
 * The test string files as the generator makes them, and what's wrong with the key list: keys HA's English doesn't
 * have, built keys whose source moved ([BUILT_KEYS] in lib/localekeys.mjs).
 */
function strings() {
  const { keys, stale } = usedKeys(sources());
  const { files, missing } = testStrings(FRONTEND, keys);
  // The app may ask for words of a release after the pinned one: those are listed there until the pin has them.
  const newer = newerKeys(JSON.parse(readFileSync(join(TEST_OUT, 'newer-en.json'), 'utf8')), keys, missing);
  // And for words of an older release that Vitro still supports, which the pinned one dropped.
  const older = JSON.parse(readFileSync(join(TEST_OUT, 'older-en.json'), 'utf8'));
  const before = newerKeys(older, keys, newer.missing);
  return { keys, files, missing: before.missing, stale, old: newer.stale, older, gone: before.stale };
}

/** [release]'s own English for [keys], or null when its frontend isn't in the cache: 117 MB aren't fetched for it. */
function englishOf(release, keys) {
  const dir = execFileSync('python3', [join(HERE, 'frontend_pin.py'), '--cached', release], { encoding: 'utf8' }).trim();
  return dir ? JSON.parse(testStrings(dir, keys).files['strings-en.json']) : null;
}

/** `missing-en.json`: per supported older release, every Vitro key partitioned into `missing` vs `present`. */
function readMissing() {
  try { return JSON.parse(readFileSync(within(TEST_OUT, 'missing-en.json'), 'utf8')); }
  catch { return { '2026.11': { missing: [], present: [] } }; }
}

const CHECK = process.argv.includes('--check');
const STRINGS_ONLY = process.argv.includes('--strings');
if (CHECK || STRINGS_ONLY) {
  // No browser: the test strings, and the frontend the tables say they came from, against the pinned one.
  const { keys, files, missing, stale, old, older, gone } = strings();
  const { wrong, unread } = otherWords(older, englishOf);
  const lacking = missingKeys(readMissing(), keys, englishOf);
  const problems = [];
  if (old.length) problems.push(`keys in newer-en.json that HA's frontend ${FRONTEND_VERSION} has, or nothing uses:\n  ${old.join('\n  ')}`);
  if (gone.length) problems.push(`keys in older-en.json that HA's frontend ${FRONTEND_VERSION} has, or nothing uses:\n  ${gone.join('\n  ')}`);
  if (wrong.length) problems.push(`words in older-en.json that aren't their release's:\n  ${wrong.join('\n  ')}`);
  if (missing.length) problems.push(`keys Vitro uses that HA's frontend ${FRONTEND_VERSION} doesn't have:\n  ${missing.join('\n  ')}`);
  if (stale.length) problems.push(`built keys whose source no longer builds them (BUILT_KEYS in tools/vitro-parity/lib/localekeys.mjs):\n  ${stale.join('\n  ')}`);
  if (STRINGS_ONLY) {
    for (const [name, text] of Object.entries(files)) writeFileSync(within(TEST_OUT, name), text);
    writeFileSync(within(TEST_OUT, 'missing-en.json'), JSON.stringify(lacking.expected, null, 1) + '\n');
    console.log(`${keys.length} strings, from frontend ${FRONTEND_VERSION}: ${TEST_OUT}`);
  } else {
    if (lacking.problems.length) problems.push(`missing-en.json isn't what the generator makes:\n  ${lacking.problems.join('\n  ')}`);
    for (const [name, text] of Object.entries(files)) {
      let committed = '';
      try { committed = readFileSync(within(TEST_OUT, name), 'utf8'); } catch { /* none: every key is new */ }
      if (committed === text) continue;
      const was = committed ? JSON.parse(committed) : {};
      const now = JSON.parse(text);
      const lines = [];
      for (const k of Object.keys(now)) if (!(k in was)) lines.push(`+ ${k}`); else if (was[k] !== now[k]) lines.push(`~ ${k}`);
      for (const k of Object.keys(was)) if (!(k in now)) lines.push(`- ${k}`);
      if (!lines.length) lines.push('(the same keys and words, written differently)');
      problems.push(`${name} isn't what the generator makes (+ it adds, - it drops, ~ it changes):\n  ${lines.join('\n  ')}`);
    }
    const recorded = JSON.parse(readFileSync(join(OUT, 'languages.json'), 'utf8'));
    if (recorded.frontend !== FRONTEND_VERSION) problems.push(`languages.json is frontend ${recorded.frontend}'s, the pin is ${FRONTEND_VERSION}: run locale-data.mjs in full`);
    if (recorded.geckoview !== parseGeckoPin(GECKO)) problems.push(`languages.json is GeckoView ${recorded.geckoview}'s, the pin is ${parseGeckoPin(GECKO)}: run locale-data.mjs in full, with a Firefox of its major version`);
    const shipped = Object.keys(translationFiles(join(FRONTEND, 'static/translations'))).sort();
    if (JSON.stringify(recorded.languages) !== JSON.stringify(shipped)) problems.push(`languages.json's languages aren't the frontend's: run locale-data.mjs in full`);
  }
  if (problems.length) {
    console.error(problems.join('\n') + (CHECK ? '\nRun node tools/vitro-parity/locale-data.mjs --strings (a frontend key the code builds: BUILT_KEYS), never edit the string files by hand.' : ''));
    process.exit(1);
  }
  if (unread.length) console.log(`older-en.json: not compared with ${unread.join(', ')}, whose frontend isn't in the cache (GW_VITRO_PARITY_HA=<release> python3 tools/vitro-parity/frontend_pin.py fetches it)`);
  if (lacking.unread.length) console.log(`missing-en.json: not compared with ${lacking.unread.join(', ')}, whose frontend isn't in the cache (GW_VITRO_PARITY_HA=<release> python3 tools/vitro-parity/frontend_pin.py fetches it)`);
  if (CHECK) console.log(`locale strings: ${Object.keys(files).join(', ')} are what the generator makes (${keys.length} keys, frontend ${FRONTEND_VERSION})`);
  process.exit(0);
}

const firefoxBin = process.env.FIREFOX || 'firefox';
const firefox = assertFirefoxMajor(execFileSync(firefoxBin, ['--version'], { encoding: 'utf8' }), parseGeckoMajor(GECKO));
// findAvailableLanguage's list: the languages the frontend has translations for.
const languages = Object.keys(translationFiles(join(FRONTEND, 'static/translations'))).sort();
const tags = [...new Set([...languages, ...NUMBER_TAGS])].sort();
const { '': wholeCurrencies, ...tables } = await captureInFirefox({
  firefoxBin, page: join(HERE, 'lib/locale-capture.html'), modules: ['localecapture.mjs', 'localecurrency.mjs'].map((m) => join(HERE, 'lib', m)), tags,
});
// A tag without a table falls back to English in Vitro (TableIntlSource.resolve): never quietly.
const failed = tags.filter((tag) => !tables[tag] || tables[tag].error);
if (failed.length) throw new Error(`no table:\n  ${failed.map((tag) => tables[tag]?.error || `${tag}: missing from the capture`).join('\n  ')}`);
if (!wholeCurrencies?.includes('JPY')) throw new Error('no currencies without cents');

const { keys, files: stringFiles, missing, stale } = strings();
const lacking = missingKeys(readMissing(), keys, englishOf);
mkdirSync(TEST_OUT, { recursive: true });
for (const [name, text] of Object.entries(stringFiles)) writeFileSync(within(TEST_OUT, name), text);
writeFileSync(within(TEST_OUT, 'missing-en.json'), JSON.stringify(lacking.expected, null, 1) + '\n');
if (stale.length) {
  console.error(`built keys whose source no longer builds them (BUILT_KEYS in tools/vitro-parity/lib/localekeys.mjs):\n  ${stale.join('\n  ')}`);
  process.exitCode = 1;
}
if (missing.length) {
  console.error(`keys Vitro uses that HA's frontend ${FRONTEND_VERSION} doesn't have:\n  ${[...new Set(missing)].join('\n  ')}`);
  process.exitCode = 1;
}
// It empties OUT and writes a table per language, and refuses a name that isn't one of [tags].
execFileSync('python3', [join(HERE, 'lib/locale_tables.py'), OUT], {
  input: JSON.stringify({ tags, tables: Object.fromEntries(Object.entries(tables).map(([tag, t]) => [tag, JSON.stringify(t) + '\n'])) }),
});
writeFileSync(join(OUT, 'languages.json'), JSON.stringify({ frontend: FRONTEND_VERSION, firefox, geckoview: parseGeckoPin(GECKO), languages, tags, wholeCurrencies }, null, 1) + '\n');
console.log(`${tags.length} locales, ${keys.length} strings, from frontend ${FRONTEND_VERSION} and Firefox ${firefox}: ${OUT}`);
