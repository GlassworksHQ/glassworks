#!/usr/bin/env node
// Vitro's locale tables (claim 4d of the exp/vitro review): what HA's frontend gets from the browser to show
// numbers, dates and times in the signed-in user's language and formats, captured once from the browser the parity
// harness renders HA with.
//
// HA's frontend formats everything with the browser's `Intl` (formatNumber, formatDateTime, relativeTime, useAmPm,
// firstWeekday). Vitro draws natively, so it gets the same answers from a table (TableIntlSource, the maintainer's
// choice over the panel's own ICU, 2026-11-25): for every language the pinned frontend ships (plus the number locales
// HA's number_format picks, "en-US" and "de-CH"), this script asks Chromium's Intl for
//   - numbers: decimal and group marks, grouping sizes, minimum grouping digits, digits, minus sign;
//   - plural categories of the integers 0-199 (Intl.PluralRules), for relative times;
//   - relative times (Intl.RelativeTimeFormat, numeric "auto", HA's default "long" style) and unit amounts;
//   - every Intl.DateTimeFormat option set HA's common/datetime functions use, as a template of fields and
//     literals, with the month, weekday and day-period names each format uses (shared in one list per locale);
//   - useAmPm's test and the first day of the week (Intl.Locale weekInfo).
//
// The tables are Unicode CLDR data (through Chromium's and Node's ICU), under the Unicode License v3
// (LICENSES/Unicode-3.0.txt). They ship in the APKs, so THIRD-PARTY-NOTICES.md names them ("Vitro's locale tables")
// with the Chromium version languages.json records: update that entry when a new capture changes the browser. The
// test string files are HA frontend strings (Apache-2.0), listed there too.
//
// HA's UI words aren't bundled: Vitro reads them from the signed-in HA (HaFrontend). For the tests only, this script
// also copies HA's English, German, French and Russian (few and many plural forms, #2971) for every frontend key
// Vitro's code names from the pinned frontend (core, then the fragments) into
// engines/engine-vitro/src/test/resources/…/locale/strings-<lang>.json, and fails on a key the frontend doesn't have.
//
// Touches: reads the harness's pinned frontend (tools/vitro-parity/frontend_pin.py fetches it into ~/.cache/glassworks-perf on first
// use), reads engines/engine-vitro's Kotlin sources, launches headless Chromium (playwright-core; CHROME=<path>, or
// Google Chrome) on about:blank with no network, and writes
// engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale/ (<tag>.json per locale and
// languages.json) and the test string files. No Home Assistant, no device.
//
//   node tools/vitro-parity/locale-data.mjs                      # everything: the tables (a browser) and the test strings (run --ranges-firefox and --date-style-firefox right after)
//   node tools/vitro-parity/locale-data.mjs --ranges-firefox     # dateShortRange.* only, from Firefox matching GeckoView's major pin
//   node tools/vitro-parity/locale-data.mjs --date-style-firefox # dateStyle* presets only, from Firefox matching GeckoView's major pin
//   node tools/vitro-parity/locale-data.mjs --strings            # the test strings only, no browser
//   node tools/vitro-parity/locale-data.mjs --check              # fails unless the committed strings are what this makes (CI)
//
// The test strings are every frontend key Vitro's code names (lib/localekeys.mjs: each literal, and BUILT_KEYS, the
// keys it builds at run time), so never add one to the string files by hand (#1966: lanes did, to strings-en.json
// only, and a real run then dropped them): a built key goes in BUILT_KEYS, and `--strings` writes every test language.
// `--check` also fails when languages.json names another frontend than the pin, or other languages than it ships.
//
// The tables are one browser's capture (languages.json records its Chromium and Node's ICU): a full run refuses
// another one, which would rewrite tables nothing else changed, unless `--new-browser` says it's on purpose.
//
// `--duration-only` adds only the narrow unit amounts and list (`unitNarrow`, `listUnitNarrow`, HA's formatDuration)
// to the tables already committed, `--short-only` only the short relative times and unit amounts (`relativeShort`,
// `unitShort`), and each changes nothing else in them: it refuses a browser other than the one
// languages.json records, so the keys Chromium gives are that capture's. The tables marked "source": "node" take theirs
// from the Node that runs it, which languages.json records as `durationNode` or `shortNode` (their
// other data stays `node`'s). A full run takes every key from one capture again and drops those.
//
// `--ranges-firefox` patches only `dateShortRange.{sameMonth,sameYear,otherYear}` (and any month names they need), and
// `--date-style-firefox` patches only `dateStyle{Short,Medium,Long,Full}` (HA 2026.12's clock/date presets), each from
// a Firefox release of the same major version as `engines/engine-gecko/build.gradle.kts`'s GeckoView pin (`FIREFOX=<path>`,
// else `firefox` on PATH), recording its version as `rangesFirefox` / `dateStyleFirefox` in languages.json and refusing
// any other major version. A full `locale-data.mjs` run takes both from Chromium again, so run `--ranges-firefox` and
// `--date-style-firefox` right after it.
import { execFileSync, spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { createReadStream, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { assertFirefoxMajor, parseGeckoMajor, patchDateStyleTable, patchRangeTable } from './lib/localeranges.mjs';
import { TEST_LANGUAGES, kotlinFiles, testStrings, translationFiles, usedKeys, within } from './lib/localestrings.mjs';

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
  return { keys, files, missing, stale };
}

const CHECK = process.argv.includes('--check');
const STRINGS_ONLY = process.argv.includes('--strings');
/** What a run that only adds to the tables adds, and where languages.json records its Node. */
const ONLY = process.argv.includes('--duration-only') ? { flag: '--duration-only', keys: ['unitNarrow', 'listUnitNarrow'], node: 'durationNode' }
  : process.argv.includes('--short-only') ? { flag: '--short-only', keys: ['relativeShort', 'unitShort'], node: 'shortNode' } : null;
if (CHECK || STRINGS_ONLY) {
  // No browser: the test strings, and the frontend the tables say they came from, against the pinned one.
  const { keys, files, missing, stale } = strings();
  const problems = [];
  if (missing.length) problems.push(`keys Vitro uses that HA's frontend ${FRONTEND_VERSION} doesn't have:\n  ${missing.join('\n  ')}`);
  if (stale.length) problems.push(`built keys whose source no longer builds them (BUILT_KEYS in tools/vitro-parity/lib/localekeys.mjs):\n  ${stale.join('\n  ')}`);
  if (STRINGS_ONLY) {
    for (const [name, text] of Object.entries(files)) writeFileSync(within(TEST_OUT, name), text);
    console.log(`${keys.length} strings, from frontend ${FRONTEND_VERSION}: ${TEST_OUT}`);
  } else {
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
    const shipped = Object.keys(translationFiles(join(FRONTEND, 'static/translations'))).sort();
    if (JSON.stringify(recorded.languages) !== JSON.stringify(shipped)) problems.push(`languages.json's languages aren't the frontend's: run locale-data.mjs in full`);
  }
  if (problems.length) {
    console.error(problems.join('\n') + (CHECK ? '\nRun node tools/vitro-parity/locale-data.mjs --strings (a frontend key the code builds: BUILT_KEYS), never edit the string files by hand.' : ''));
    process.exit(1);
  }
  if (CHECK) console.log(`locale strings: ${Object.keys(files).join(', ')} are what the generator makes (${keys.length} keys, frontend ${FRONTEND_VERSION})`);
  process.exit(0);
}

// A locale table's file in OUT: [tag] is a BCP 47 tag from the capture's own list (no path of anyone's choosing), and
// anything else is refused.
const tableFile = (tag) => {
  // Part by part (a language, then subtags), not one pattern with a repeated group.
  const parts = String(tag).split('-');
  const ok = /^[A-Za-z]{2,3}$/.test(parts[0]) && parts.slice(1).every((p) => /^[A-Za-z0-9]{2,8}$/.test(p));
  if (!ok) throw new Error(`not a locale tag: ${JSON.stringify(tag)}`);
  return join(OUT, `${tag}.json`);
};

const RANGES_CAPTURE_PAGE = join(HERE, 'lib/locale-ranges-capture.html');
const DATE_STYLE_CAPTURE_PAGE = join(HERE, 'lib/locale-date-style-capture.html');
const RANGES_MODULE = join(HERE, 'lib/localeranges.mjs');

async function runFirefoxCapture(flag, isDateStyle, tags) {
  const geckoMajor = parseGeckoMajor(readFileSync(join(ROOT, 'engines/engine-gecko/build.gradle.kts'), 'utf8'));
  const firefoxBin = process.env.FIREFOX || 'firefox';
  const firefoxVersion = assertFirefoxMajor(execFileSync(firefoxBin, ['--version'], { encoding: 'utf8' }), geckoMajor);
  const profile = mkdtempSync(join(tmpdir(), 'vitro-ff-locale-'));
  let proc = null;
  let server = null;
  try {
    const captured = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`${flag}: headless Firefox timed out after 30s`)), 30000);
      server = createServer((req, res) => {
        if (req.url === '/date-style') {
          res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
          createReadStream(DATE_STYLE_CAPTURE_PAGE).pipe(res);
        } else if (req.url === '/ranges') {
          res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
          createReadStream(RANGES_CAPTURE_PAGE).pipe(res);
        } else if (req.url === '/localeranges.mjs') {
          res.writeHead(200, { 'content-type': 'text/javascript; charset=utf-8' });
          createReadStream(RANGES_MODULE).pipe(res);
        } else if (req.url === '/tags.json') {
          res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
          res.end(JSON.stringify(tags));
        } else if (req.url === '/done' && req.method === 'POST') {
          let body = '';
          req.on('data', (c) => { body += c; });
          req.on('end', () => {
            res.writeHead(200);
            res.end('ok');
            clearTimeout(timer);
            resolve(JSON.parse(body));
          });
        } else {
          res.writeHead(404);
          res.end();
        }
      });
      server.on('error', (err) => { clearTimeout(timer); reject(err); });
      const pagePath = isDateStyle ? '/date-style' : '/ranges';
      server.listen(0, '127.0.0.1', () => {
        const { port } = server.address();
        proc = spawn(firefoxBin, ['--headless', '--no-remote', '--profile', profile, `http://127.0.0.1:${port}${pagePath}`], { stdio: 'ignore' });
        proc.on('error', (err) => { clearTimeout(timer); reject(err); });
      });
    });
    return { firefoxVersion, captured };
  } finally {
    if (server) server.close();
    if (proc) proc.kill();
    rmSync(profile, { recursive: true, force: true });
  }
}

if (process.argv.includes('--ranges-firefox') || process.argv.includes('--date-style-firefox')) {
  const isDateStyle = process.argv.includes('--date-style-firefox');
  const flag = isDateStyle ? '--date-style-firefox' : '--ranges-firefox';
  const recorded = JSON.parse(readFileSync(join(OUT, 'languages.json'), 'utf8'));
  const tags = recorded.tags;
  const { firefoxVersion, captured } = await runFirefoxCapture(flag, isDateStyle, tags);
  const changed = [];
  for (const tag of tags) {
    const got = captured[tag];
    if (!got || got.error) throw new Error(`${tag}: ${got?.error || 'missing capture'}`);
    if (!got.ok) throw new Error(`${tag}: Firefox ${firefoxVersion} did not resolve locale (resolved to ${got.locale})`);
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- a developer-only capture; tableFile checks the tag
    const old = JSON.parse(readFileSync(tableFile(tag), 'utf8'));
    const { table, changed: didChange } = isDateStyle
      ? patchDateStyleTable(old, got.styles)
      : patchRangeTable(old, got.ranges);
    if (didChange) {
      // eslint-disable-next-line security/detect-non-literal-fs-filename -- a developer-only capture; tableFile checks the tag
      writeFileSync(tableFile(tag), JSON.stringify(table) + '\n');
      changed.push(tag);
    }
  }
  const metaKey = isDateStyle ? 'dateStyleFirefox' : 'rangesFirefox';
  const rest = Object.fromEntries(Object.entries(recorded).filter(([k]) => k !== metaKey && (!isDateStyle || k !== 'dateStyleNode')));
  const entries = Object.entries(rest);
  const afterKey = isDateStyle && 'rangesFirefox' in rest ? 'rangesFirefox' : 'browser';
  entries.splice(entries.findIndex(([k]) => k === afterKey) + 1, 0, [metaKey, firefoxVersion]);
  writeFileSync(join(OUT, 'languages.json'), JSON.stringify(Object.fromEntries(entries), null, 1) + '\n');
  console.log(`${isDateStyle ? 'dateStyle*' : 'dateShortRange'} updated in ${changed.length}/${tags.length} tables from Firefox ${firefoxVersion}: ${changed.join(', ')}`);
  process.exit(0);
}

// Runs in the page: everything Vitro needs from Intl for one tag.
function capture(tag) {
  const out = { tag };
  // Numbers.
  const nf = new Intl.NumberFormat(tag, { maximumFractionDigits: 2 });
  const parts = nf.formatToParts(-1234567.5);
  const ro = nf.resolvedOptions();
  out.locale = ro.locale;
  const zero = new Intl.NumberFormat(tag, { useGrouping: false }).format(0);
  const groups = parts.filter((p) => p.type === 'integer').map((p) => p.value.length);
  out.number = {
    decimal: parts.find((p) => p.type === 'decimal')?.value ?? '.',
    group: parts.find((p) => p.type === 'group')?.value ?? ',',
    minus: parts.find((p) => p.type === 'minusSign')?.value ?? '-',
    // 1,234,567: the last group is the primary size, the one before it the secondary (12,34,567 in Hindi).
    primary: groups[groups.length - 1] ?? 3,
    secondary: groups.length > 2 ? groups[groups.length - 2] : (groups[groups.length - 1] ?? 3),
    // "1234" in Spanish and Polish: grouping only from five digits.
    minGrouping: nf.formatToParts(1234).some((p) => p.type === 'group') ? 1 : 2,
    zero,
    // Literals around a negative number other than the minus sign (bidi marks in Arabic).
    prefix: parts.slice(0, parts.findIndex((p) => p.type === 'integer')).filter((p) => p.type === 'literal').map((p) => p.value).join(''),
  };
  // Plural categories of 0..199 (z one t f m o).
  const pr = new Intl.PluralRules(tag);
  const letter = { zero: 'z', one: '1', two: '2', few: 'f', many: 'm', other: 'o' };
  out.plural = Array.from({ length: 200 }, (_, n) => letter[pr.select(n)]).join('');
  const cats = [...new Set(Array.from({ length: 200 }, (_, n) => pr.select(n)))];
  const sample = (cat) => { for (let n = 2; n < 200; n++) if (pr.select(n) === cat) return n; for (let n = 0; n < 2; n++) if (pr.select(n) === cat) return n; return 5; };
  const pattern = (ps) => {
    let s = '';
    let inNumber = false;
    for (const p of ps) {
      if (['integer', 'group', 'decimal', 'fraction'].includes(p.type)) { if (!inNumber) s += '{0}'; inNumber = true; } else { s += p.value; inNumber = false; }
    }
    return s;
  };
  // The short style ("in 3 hr.", a `time_format`'s and the alert card's), only the units it writes in another way.
  const shorter = (long, short) => Object.fromEntries(Object.entries(short).filter(([u, v]) => JSON.stringify(v) !== JSON.stringify(long[u])));
  // Relative times: numeric "auto" phrases for -2..2 and the past/future pattern per plural category.
  const units = ['second', 'minute', 'hour', 'day', 'week', 'month', 'quarter', 'year'];
  for (const style of ['long', 'short']) {
    const auto = new Intl.RelativeTimeFormat(tag, { numeric: 'auto', style });
    const always = new Intl.RelativeTimeFormat(tag, { numeric: 'always', style });
    const byUnit = {};
    for (const unit of units) {
      const special = {};
      for (const v of [-2, -1, 0, 1, 2]) {
        const a = auto.format(v, unit);
        if (a !== always.format(v, unit)) special[v] = a;
      }
      // -0 and +0 differ in numeric "always" ("0 seconds ago" vs "in 0 seconds"); auto gives one "now"-like phrase.
      const past = {}; const future = {};
      for (const c of cats) {
        const n = sample(c);
        past[letter[c]] = pattern(always.formatToParts(-n, unit));
        future[letter[c]] = pattern(always.formatToParts(n, unit));
      }
      byUnit[unit] = { special, past, future };
    }
    if (style === 'long') out.relative = byUnit; else out.relativeShort = shorter(out.relative, byUnit);
  }
  // Durations without tense (relativeTime's includeTense false): Intl.NumberFormat style "unit".
  for (const style of ['long', 'short']) {
    const byUnit = {};
    for (const unit of ['second', 'minute', 'hour', 'day', 'week', 'month', 'year']) {
      const f = new Intl.NumberFormat(tag, { style: 'unit', unit, unitDisplay: style });
      const byCat = {};
      for (const c of cats) byCat[letter[c]] = pattern(f.formatToParts(sample(c)));
      byUnit[unit] = byCat;
    }
    if (style === 'long') out.unit = byUnit; else out.unitShort = shorter(out.unit, byUnit);
  }
  // Durations as HA's formatDuration writes a duration sensor's state (common/datetime/format_duration.ts):
  // Intl.DurationFormat, style "narrow", is each field as Intl.NumberFormat style "unit", unitDisplay "narrow", joined
  // by Intl.ListFormat type "unit", style "narrow" (ECMA-402). Its fields are at most two (days and hours, hours and
  // minutes, minutes and seconds), so the list pattern is the one for two. Checked against DurationFormat itself.
  out.unitNarrow = {};
  const narrowUnits = ['second', 'minute', 'hour', 'day'];
  for (const unit of narrowUnits) {
    const f = new Intl.NumberFormat(tag, { style: 'unit', unit, unitDisplay: 'narrow' });
    const byCat = {};
    for (const c of cats) byCat[letter[c]] = pattern(f.formatToParts(sample(c)));
    out.unitNarrow[unit] = byCat;
  }
  out.listUnitNarrow = new Intl.ListFormat(tag, { type: 'unit', style: 'narrow' }).format(['{0}', '{1}']);
  if ('DurationFormat' in Intl) {
    const rules = new Intl.PluralRules(tag);
    const amount = (n, unit) => out.unitNarrow[unit][letter[rules.select(Math.abs(n))]].replace('{0}', new Intl.NumberFormat(tag).format(n));
    const samples = [
      [{ days: 1, hours: 5 }, 'days'], [{ days: 12, hours: 0 }, 'days'], [{ hours: 2, minutes: 30 }, 'hours'],
      [{ hours: 0, minutes: 45 }, 'hours'], [{ minutes: 1, seconds: 1 }, 'minutes'], [{ minutes: 0, seconds: 0 }, 'minutes'],
      [{ minutes: 1500, seconds: 0 }, 'minutes'], [{ days: 1234, hours: 5 }, 'days'],
      [{ hours: -2, minutes: 0 }, 'hours'],
    ];
    for (const [d, always] of samples) {
      const want = new Intl.DurationFormat(tag, { style: 'narrow', [`${always}Display`]: 'always' }).format(d);
      const fields = Object.entries(d).filter(([k, v]) => k === always || v !== 0).map(([k, v]) => amount(v, k.replace(/s$/, '')));
      const got = fields.length === 1 ? fields[0] : out.listUnitNarrow.replace('{0}', fields[0]).replace('{1}', fields[1]);
      if (got !== want) throw new Error(`${tag}: DurationFormat ${JSON.stringify(d)} is "${want}", the parts make "${got}"`);
    }
  }
  // useAmPm's test (time_format "language") and the first weekday (first_weekday "language").
  out.amPm = new Date('January 1, 2023 22:00:00').toLocaleString(tag).includes('10');
  try {
    const loc = new Intl.Locale(tag);
    const info = typeof loc.getWeekInfo === 'function' ? loc.getWeekInfo() : loc.weekInfo;
    out.firstDay = info ? info.firstDay % 7 : 1;
  } catch { out.firstDay = 1; }
  // Dates: HA's option sets (common/datetime/format_date.ts, format_time.ts, format_date_time.ts).
  const dateOpts = {
    weekdayMonthDay: { weekday: 'long', month: 'long', day: 'numeric' },
    date: { year: 'numeric', month: 'long', day: 'numeric' },
    dateShort: { year: 'numeric', month: 'short', day: 'numeric' },
    dateNumeric: { year: 'numeric', month: 'numeric', day: 'numeric' },
    dateVeryShort: { day: 'numeric', month: 'short' },
    monthYear: { month: 'long', year: 'numeric' },
    month: { month: 'long' },
    monthShort: { month: 'short' },
    year: { year: 'numeric' },
    weekday: { weekday: 'long' },
    weekdayShort: { weekday: 'short' },
    weekdayNarrow: { weekday: 'narrow' },
    weekdayShortDate: { weekday: 'short', month: 'short', day: 'numeric' },
    weekdayShortDateYear: { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' },
    dayNumeric: { day: 'numeric' },
    // FullCalendar's day view header (createDayHeaderFormatter for one day): "12 Thursday", which Vitro turns around.
    weekdayDay: { weekday: 'long', day: 'numeric' },
    // The clock card's date parts (clock-date-format.ts), each its own Intl.DateTimeFormat.
    day2: { day: '2-digit' },
    monthNumeric: { month: 'numeric' },
    month2: { month: '2-digit' },
    year2: { year: '2-digit' },
    // HA 2026.12's clock and date card presets (clock-date-format.ts): Intl.DateTimeFormat(locale, { dateStyle }).
    dateStyleShort: { dateStyle: 'short' },
    dateStyleMedium: { dateStyle: 'medium' },
    dateStyleLong: { dateStyle: 'long' },
    dateStyleFull: { dateStyle: 'full' },
  };
  const timeOpts = (h12) => ({
    time: { hour: 'numeric', minute: '2-digit' },
    timeSeconds: { hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', second: '2-digit' },
    weekdayTime: { weekday: 'long', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit' },
    hour: { hour: 'numeric' },
    // The calendar's event times (ha-full-calendar.ts, _eventTimeFormatter): "09:30" on a 24-hour clock.
    eventTime: { hour: h12 ? 'numeric' : '2-digit', minute: h12 ? 'numeric' : '2-digit' },
    dateTime: { year: 'numeric', month: 'long', day: 'numeric', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit' },
    dateTimeShortYear: { year: 'numeric', month: 'short', day: 'numeric', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit' },
    shortDateTime: { month: 'short', day: 'numeric', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit' },
    shortDateTimeSeconds: { month: 'short', day: 'numeric', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', second: '2-digit' },
    dateTimeSeconds: { year: 'numeric', month: 'long', day: 'numeric', hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', second: '2-digit' },
  });
  const dtf = new Intl.DateTimeFormat(tag);
  out.calendar = dtf.resolvedOptions().calendar;
  // A date whose day, month, hour, minute and second all have one digit tells numeric from 2-digit: 2023-01-05
  // 09:07:03 UTC (a Thursday), or in the Persian calendar 2023-03-22 (2 Farvardin 1402).
  const probe = out.calendar === 'persian' ? Date.UTC(2023, 2, 22, 9, 7, 3) : Date.UTC(2023, 0, 5, 9, 7, 3);
  out.dateZero = new Intl.NumberFormat(tag, { numberingSystem: dtf.resolvedOptions().numberingSystem, useGrouping: false }).format(0);
  const toAscii = (s) => s.replace(/\p{Nd}/gu, (d) => String((d.codePointAt(0) - out.dateZero.codePointAt(0) + 10) % 10));
  const template = (opts) => {
    const f = new Intl.DateTimeFormat(tag, { ...opts, timeZone: 'UTC' });
    const tokens = [];
    for (const p of f.formatToParts(probe)) {
      const v = toAscii(p.value);
      switch (p.type) {
        case 'literal': tokens.push(p.value.replace(/\{/g, '{{')); break;
        case 'year': tokens.push(opts.year === '2-digit' || v.length === 2 ? '{yy}' : '{y}'); break;
        case 'month': tokens.push(/^\d+$/.test(v) ? (v.length === 2 ? '{MM}' : '{M}') : '{Mt}'); break;
        case 'day': tokens.push(v.length === 2 ? '{dd}' : '{d}'); break;
        case 'weekday': tokens.push('{E}'); break;
        case 'hour': tokens.push(f.resolvedOptions().hourCycle === 'h12' || f.resolvedOptions().hourCycle === 'h11'
          ? (v.length === 2 ? '{hh}' : '{h}') : (v.length === 2 ? '{HH}' : '{H}')); break;
        case 'minute': tokens.push('{mm}'); break;
        case 'second': tokens.push('{ss}'); break;
        case 'dayPeriod': tokens.push('{a}'); break;
        // The era (Thai "พ.ศ."): the same for every date Vitro shows, so its text is part of the template.
        case 'era': tokens.push(p.value.replace(/\{/g, '{{')); break;
        default: throw new Error(`${tag}: the ${p.type} field of ${JSON.stringify(opts)} has no template token`);
      }
    }
    const fmt = { t: tokens.join('') };
    const names = (type, dates) => dates.map((d) => f.formatToParts(d).find((p) => p.type === type)?.value ?? '');
    // Month names by the locale calendar's own month: Gregorian, or Persian (1402 began on 2023-03-21; its first
    // six months have 31 days, the next five 30), where Vitro computes the Persian date itself.
    const monthDates = out.calendar === 'persian'
      ? Array.from({ length: 12 }, (_, m) => Date.UTC(2023, 2, 21 + (m < 6 ? m * 31 : 186 + (m - 6) * 30) + 10, 12))
      : Array.from({ length: 12 }, (_, m) => Date.UTC(2023, m, 15, 12));
    if (tokens.includes('{Mt}')) fmt.months = names('month', monthDates);
    // 2023-01-01 was a Sunday.
    if (tokens.includes('{E}')) fmt.weekdays = names('weekday', Array.from({ length: 7 }, (_, d) => Date.UTC(2023, 0, 1 + d, 12)));
    if (tokens.includes('{a}')) fmt.dayPeriods = names('dayPeriod', [Date.UTC(2023, 0, 5, 9), Date.UTC(2023, 0, 5, 21)]);
    const hc = f.resolvedOptions().hourCycle;
    if (hc) fmt.hc = hc;
    return fmt;
  };
  out.date = {};
  for (const [name, opts] of Object.entries(dateOpts)) out.date[name] = template(opts);
  for (const h12 of [true, false]) {
    for (const [name, opts] of Object.entries(timeOpts(h12))) out.date[`${name}.${h12 ? 'h12' : 'h23'}`] = template({ ...opts, hourCycle: h12 ? 'h12' : 'h23' });
  }
  // The calendar list's title (Intl's formatRange of dateShort's options): a range within one month, within one year
  // and over two, each writing what its ends share once. A field of the end's date is marked ">": "{d}.–{>d}. {Mt} {y}".
  // Its days, months and names are the range's own, which some locales write in another way than one date's.
  const DAY = 86400000;
  const range = new Intl.DateTimeFormat(tag, { ...dateOpts.dateShort, timeZone: 'UTC' });
  const numbers = new Intl.DateTimeFormat(tag, { ...dateOpts.dateNumeric, timeZone: 'UTC' });
  const number = (ms, type) => Number(toAscii(numbers.formatToParts(ms).find((p) => p.type === type).value));
  const digits = (v, width) => String(v).padStart(width, '0').replace(/\d/g, (d) => String.fromCodePoint(out.dateZero.codePointAt(0) + Number(d)));
  const monthsFor = (delta) => Array.from({ length: 12 }, (_, m) => probe + m * 30.5 * DAY + 6 * DAY).reduce((all, ms) => {
    const parts = range.formatRangeToParts(ms, ms + delta);
    const part = parts.find((p) => p.type === 'month' && p.source !== 'endRange') || parts.find((p) => p.type === 'month');
    all[number(ms, 'month') - 1] = part.value;
    return all;
  }, []);
  // Every end's day and month has one digit too, as the probe's do.
  for (const [name, delta] of Object.entries({ sameMonth: 3 * DAY, sameYear: 32 * DAY, otherYear: 398 * DAY })) {
    const end = probe + delta;
    const months = monthsFor(delta);
    const seen = new Set();
    const tokens = range.formatRangeToParts(probe, end).map((p) => {
      if (!['year', 'month', 'day'].includes(p.type)) return p.value.replace(/\{/g, '{{');
      const v = toAscii(p.value);
      const field = p.type === 'year' ? 'y' : p.type === 'day' ? (v.length === 2 ? 'dd' : 'd') : /^\d+$/.test(v) ? (v.length === 2 ? 'MM' : 'M') : 'Mt';
      // The second of two is the end's, whatever its `source` says (Chromium calls a Persian range's second month shared).
      const mark = p.source === 'endRange' || seen.has(p.type) ? '>' : '';
      seen.add(p.type);
      return `{${mark}${field}}`;
    });
    const fmt = { t: tokens.join('') };
    if (/\{>?Mt\}/.test(fmt.t)) fmt.months = months;
    // The template must make the browser's own words for every week of a year.
    const write = (from, to) => fmt.t.replace(/\{(>?)(y|dd|d|MM|Mt|M)\}/g, (_, e, field) => {
      const ms = e ? to : from;
      if (field === 'y') return digits(number(ms, 'year'), 1);
      if (field[0] === 'd') return digits(number(ms, 'day'), field.length);
      return field === 'Mt' ? months[number(ms, 'month') - 1] : digits(number(ms, 'month'), field.length);
    }).replace(/\{\{/g, '{');
    for (let from = Date.UTC(2026, 0, 1); from < Date.UTC(2027, 0, 1); from += DAY) {
      const to = from + 6 * DAY;
      const kind = number(from, 'year') !== number(to, 'year') ? 'otherYear' : number(from, 'month') !== number(to, 'month') ? 'sameYear' : 'sameMonth';
      if (kind === name && write(from, to) !== range.formatRange(from, to)) throw new Error(`${tag}: the range "${range.formatRange(from, to)}", its template "${fmt.t}" makes "${write(from, to)}"`);
    }
    out.date[`dateShortRange.${name}`] = fmt;
  }
  return out;
}

// Only a full capture needs the browser: --check and --strings run without playwright (CI's scripts job).
const { chromium } = await import('playwright-core');
const browser = await (async () => {
  const opts = process.env.CHROME ? { executablePath: process.env.CHROME } : {};
  try { return await chromium.launch({ headless: true, ...opts }); } catch (e) {
    if (process.env.CHROME) throw e;
    return chromium.launch({ headless: true, channel: 'chrome' });
  }
})();
const page = await browser.newPage();
await page.route('**/*', (r) => r.abort());
const browserVersion = browser.version();
// The tables are one browser's capture: another Chromium (or Node's ICU, which fills the locales Chromium lacks) gives
// other data, and a full run then rewrites tables nothing else changed (#1966: about 12 on another computer). Only
// with --new-browser, on purpose, and THIRD-PARTY-NOTICES.md's entry follows.
{
  const recorded = JSON.parse(readFileSync(join(OUT, 'languages.json'), 'utf8'));
  const other = recorded.browser !== browserVersion ? `Chromium ${browserVersion}, but the tables are ${recorded.browser}'s`
    : recorded.node?.icu !== process.versions.icu ? `Node's ICU ${process.versions.icu}, but the tables took ${recorded.node?.icu}'s` : null;
  if (other && !process.argv.includes('--new-browser') && !ONLY) {
    console.error(`${other}: a full run would change tables nothing else did. Run with that browser (CHROME=<path>) and Node, ` +
      'or with --new-browser to capture them all again on purpose. Only the test strings: --strings.');
    await browser.close();
    process.exit(2);
  }
}

const core = translationFiles(join(FRONTEND, 'static/translations'));
const fragments = readdirSync(join(FRONTEND, 'static/translations'), { withFileTypes: true })
  .filter((d) => d.isDirectory()).map((d) => d.name).sort();
const languages = Object.keys(core).sort();
const tags = [...new Set([...languages, ...NUMBER_TAGS])].sort();


const tables = {};
// A table stored under a tag holds that tag's own answers. Chromium's ICU leaves some languages out (it resolves
// them to en-US, or gives root data such as "M01" months); those come from Node's full ICU instead, the same
// capture, and the table says so. A language neither has fails the run.
// The whole tag must resolve to itself (canonical forms compared, and their likely-subtag expansions, so an alias such
// as "iw" for "he" still matches): an en-US capture is no en-GB table. Root data ("M01" months) is no table either.
const same = (a, b) => {
  const [ca, cb] = [Intl.getCanonicalLocales(a)[0], Intl.getCanonicalLocales(b)[0]];
  if (ca === cb) return true;
  try { return new Intl.Locale(ca).maximize().toString() === new Intl.Locale(cb).maximize().toString(); } catch { return false; }
};
const wrong = (t, tag) => !same(t.locale, tag)
  || Object.values(t.date).some((f) => (f.months || []).some((m) => /^M\d\d$/.test(m)));
// GeckoView uses the newer Hebrew relative-time patterns (CLDR 48, #3115). Take all
// relative units from the pinned Node ICU so hours, minutes and dates agree.
const relativeFromNode = ['he'];
const fromNode = [];
const rejected = [];
for (const tag of tags) {
  let t = await page.evaluate(capture, tag);
  if (wrong(t, tag)) {
    t = capture(tag);
    t.source = 'node';
    fromNode.push(tag);
    if (wrong(t, tag)) { rejected.push(`${tag} (resolved to ${t.locale})`); continue; }
  }
  if (relativeFromNode.includes(tag)) {
    const node = t.source === 'node' ? t : capture(tag);
    const resolved = new Intl.RelativeTimeFormat(tag).resolvedOptions().locale;
    if (wrong(node, tag) || !same(resolved, tag)) {
      await browser.close();
      throw new Error(`Node ICU did not resolve ${tag} (table: ${node.locale}, relative time: ${resolved})`);
    }
    t.relative = node.relative;
    t.relativeShort = node.relativeShort;
  }
  tables[tag] = t;
}
// A tag neither runtime has gets no table and isn't in languages.json's tags: Vitro falls back to English for it
// openly (TableIntlSource.resolve), never through a table holding another locale's data.
if (rejected.length) console.error(`no Intl data in Chromium or Node, so no table (English serves them):\n  ${rejected.join('\n  ')}`);
if (ONLY) {
  const recorded = JSON.parse(readFileSync(join(OUT, 'languages.json'), 'utf8'));
  if (recorded.browser !== browserVersion) throw new Error(`${ONLY.flag}: Chromium ${browserVersion}, but the tables are ${recorded.browser}'s`);
  if (JSON.stringify(recorded.tags) !== JSON.stringify(Object.keys(tables).sort())) throw new Error(`${ONLY.flag}: the locales differ from the committed tables`);
  for (const [tag, fresh] of Object.entries(tables)) {
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- a developer-only capture; tableFile checks the tag
    const old = JSON.parse(readFileSync(tableFile(tag), 'utf8'));
    const out = {};
    for (const [k, v] of Object.entries(old)) {
      if (ONLY.keys.includes(k)) continue;
      out[k] = v;
      if (k === 'unit') for (const added of ONLY.keys) out[added] = fresh[added];
    }
    // eslint-disable-next-line security/detect-non-literal-fs-filename -- a developer-only capture; tableFile checks the tag
    writeFileSync(tableFile(tag), JSON.stringify(out) + '\n');
  }
  const entries = Object.entries(recorded).filter(([k]) => k !== ONLY.node);
  entries.splice(entries.findIndex(([k]) => k === 'node') + 1, 0, [ONLY.node, { icu: process.versions.icu, cldr: process.versions.cldr }]);
  writeFileSync(join(OUT, 'languages.json'), JSON.stringify(Object.fromEntries(entries), null, 1) + '\n');
  console.log(`${ONLY.keys.join(', ')} into ${Object.keys(tables).length} tables, from Chromium ${browserVersion} and Node's ICU ${process.versions.icu} (${fromNode.join(', ')})`);
  await browser.close();
  process.exit(0);
}
rmSync(OUT, { recursive: true, force: true });
mkdirSync(OUT, { recursive: true });
if (fromNode.length) console.log(`from Node's ICU ${process.versions.icu} (Chromium lacks them): ${fromNode.join(', ')}`);
// One list of month, weekday and day-period names per locale: a format points into it.
for (const t of Object.values(tables)) {
  const names = [];
  for (const f of Object.values(t.date)) {
    for (const k of ['months', 'weekdays', 'dayPeriods']) {
      if (!f[k]) continue;
      let i = names.findIndex((n) => JSON.stringify(n) === JSON.stringify(f[k]));
      if (i < 0) { names.push(f[k]); i = names.length - 1; }
      f[k] = i;
    }
  }
  t.names = names;
}

const { keys, files: stringFiles, missing: missingKeys, stale } = strings();
const missing = new Set(missingKeys);
mkdirSync(TEST_OUT, { recursive: true });
for (const [name, text] of Object.entries(stringFiles)) writeFileSync(within(TEST_OUT, name), text);
if (stale.length) {
  console.error(`built keys whose source no longer builds them (BUILT_KEYS in tools/vitro-parity/lib/localekeys.mjs):\n  ${stale.join('\n  ')}`);
  process.exitCode = 1;
}
for (const tag of Object.keys(tables)) writeFileSync(tableFile(tag), JSON.stringify(tables[tag]) + '\n');
if (missing.size) {
  console.error(`keys Vitro uses that HA's frontend ${FRONTEND_VERSION} doesn't have:\n  ${[...missing].join('\n  ')}`);
  process.exitCode = 1;
}

writeFileSync(join(OUT, 'languages.json'), JSON.stringify({
  frontend: FRONTEND_VERSION,
  browser: browserVersion,
  // Where the tables marked "source": "node" came from (Chromium's own ICU version isn't visible to a page). A full
  // run takes all of theirs from this one; `--duration-only` and `--short-only` record their own Node beside it.
  node: { icu: process.versions.icu, cldr: process.versions.cldr },
  relativeFromNode,
  // findAvailableLanguage's list: the languages the frontend has translations for.
  languages,
  tags: Object.keys(tables).sort(),
}, null, 1) + '\n');
await browser.close();
console.log(`${tags.length} locales, ${keys.length} strings, from frontend ${FRONTEND_VERSION} and Chromium ${browserVersion}: ${OUT}`);
