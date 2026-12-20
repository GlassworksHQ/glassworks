#!/usr/bin/env node
// FullCalendar's own words in HA's calendar card ("All-day", "No events to display", "more"), as the pinned frontend
// ships them, for Vitro's CalendarCard (cards/FullCalendarLocale.kt).
//
// HA's ha-full-calendar.ts imports every FullCalendar locale (`import allLocales from "fullcalendar/locales-all"`,
// `locales: allLocales`) and sets `locale: this.hass.language`. FullCalendar (7.1.5 in frontend 20261125.5) builds a
// map from each locale's `code`, a later locale replacing an earlier one with the same code (es-us and fr-ca carry
// "es" and "fr", and the plain es and fr come after them), and picks a locale by lowercase prefix at run time. This
// script records that map: for every code, the locale's `allDayText`, `noEventsText`, and plain-string `moreLinkText`,
// or nothing when the locale leaves one to English (or uses a function for `moreLinkText`). FullCalendar's English base
// (`MINIMAL_RAW_EN_LOCALE`) is recorded as "en". The prefix match itself is ported in FullCalendarLocale.kt.
//
// The words are FullCalendar's locale data (MIT, Copyright (c) 2026 Adam Shaw), read from HA's build of it; they ship
// in the APKs, so THIRD-PARTY-NOTICES.md names them. Locales whose `moreLinkText` is code rather than a string (35 of
// them) aren't read here (#3191).
//
// Touches: reads the harness's pinned frontend (tools/vitro-parity/frontend_pin.py fetches it into
// ~/.cache/glassworks-perf on first use) as text, without running it, and writes
// engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json. No browser, no
// network beyond the pin, no Home Assistant, no device.
//
//   node tools/vitro-parity/fullcalendar-locales.mjs
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');
const OUT = join(ROOT, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json');
if (process.env.GW_PERF_FRONTEND) {
  console.error('GW_PERF_FRONTEND is set: fullcalendar-locales.mjs reads the pinned frontend only (unset it)');
  process.exit(2);
}
const FRONTEND = execFileSync('python3', [join(HERE, 'frontend_pin.py')], { encoding: 'utf8' }).trim();
const FRONTEND_VERSION = execFileSync('python3', [join(HERE, 'frontend_pin.py'), '--version'], { encoding: 'utf8' }).trim();

// FullCalendar's English base, as its core declares it; the chunk that holds it also holds locales-all.
const ENGLISH = '{code:"en",week:{dow:0,doy:4},direction:"ltr"';
const dir = join(FRONTEND, 'frontend_latest');
const chunks = readdirSync(dir).filter((f) => f.endsWith('.js'))
  .map((f) => readFileSync(join(dir, f), 'utf8')).filter((s) => s.includes(ENGLISH) && s.includes('{code:"de",'));
if (chunks.length !== 1) throw new Error(`expected one chunk with FullCalendar's locales in ${dir}, found ${chunks.length}`);
const js = chunks[0];

// One object literal per locale, from `{code:"…"` to the next one; the words are plain double-quoted strings there.
const starts = [...js.matchAll(/\{code:"([a-z]+(?:-[a-z]+)*)",/g)].map((m) => ({ code: m[1], at: m.index }));
const word = (seg, key, allowFunction = false) => {
  const m = seg.match(new RegExp(`[{,]${key}:"((?:\\\\.|[^"\\\\])*)"`));
  if (m) return JSON.parse(`"${m[1]}"`);
  if (!allowFunction && new RegExp(`[{,]${key}[:(]`).test(seg)) throw new Error(`${key} isn't a plain string in ${seg.slice(0, 40)}…`);
  return undefined;
};
const locales = {};
for (let i = 0; i < starts.length; i++) {
  const seg = js.slice(starts[i].at, starts[i + 1]?.at ?? js.length);
  const entry = {};
  for (const [key, name, allowFunction] of [['allDayText', 'allDay', false], ['noEventsText', 'noEvents', false], ['moreLinkText', 'moreLink', true]]) {
    const v = word(seg, key, allowFunction);
    if (v !== undefined) entry[name] = v;
  }
  locales[starts[i].code] = entry; // a later locale with the same code wins, as in FullCalendar's map
}
const en = locales.en;
if (en?.allDay !== 'All-day' || en?.noEvents !== 'No events to display' || en?.moreLink !== 'more') {
  throw new Error(`FullCalendar's English base: ${JSON.stringify(en)}`);
}
if (locales.he?.moreLink !== 'נוספים') throw new Error(`Hebrew: ${JSON.stringify(locales.he)}`);
if (locales.de?.noEvents !== 'Keine Ereignisse anzuzeigen') throw new Error(`German: ${JSON.stringify(locales.de)}`);

const sorted = Object.fromEntries(Object.keys(locales).sort().map((k) => [k, locales[k]]));
mkdirSync(dirname(OUT), { recursive: true });
writeFileSync(OUT, `{"frontend":${JSON.stringify(FRONTEND_VERSION)},"locales":{\n${Object.entries(sorted)
  .map(([k, v]) => `${JSON.stringify(k)}:${JSON.stringify(v)}`).join(',\n')}\n}}\n`);
console.log(`${starts.length} FullCalendar locales (${Object.keys(sorted).length} codes) from frontend ${FRONTEND_VERSION}: ${OUT}`);
