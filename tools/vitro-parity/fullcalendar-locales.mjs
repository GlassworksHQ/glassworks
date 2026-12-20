#!/usr/bin/env node
// FullCalendar's own words in HA's calendar card ("All-day", "No events to display", "more"), as the pinned frontend
// ships them, for Vitro's CalendarCard (cards/FullCalendarLocale.kt).
//
// HA's ha-full-calendar.ts imports every FullCalendar locale (`import allLocales from "fullcalendar/locales-all"`,
// `locales: allLocales`) and sets `locale: this.hass.language`. FullCalendar (7.1.5 in frontend 20261125.5) builds a
// map from each locale's `code`, a later locale replacing an earlier one with the same code (es-us and fr-ca carry
// "es" and "fr", and the plain es and fr come after them), and picks a locale by lowercase prefix at run time. This
// script records that map: for every code, the locale's `allDayText`, `noEventsText`, plain-string `moreLinkText`,
// and function-valued `moreLinkText` (converted to `moreLinkTemplate` with `{n}` in place of the count parameter), or
// nothing when the locale leaves one to English. FullCalendar's English base (`MINIMAL_RAW_EN_LOCALE`) is recorded as
// "en". The prefix match itself is ported in FullCalendarLocale.kt.
//
// The words are FullCalendar's locale data (MIT, Copyright (c) 2026 Adam Shaw), read from HA's build of it; they ship
// in the APKs, so THIRD-PARTY-NOTICES.md names them.
//
// Touches: reads the harness's pinned frontend (tools/vitro-parity/frontend_pin.py fetches it into
// ~/.cache/glassworks-perf on first use) as text, without running it, and writes
// engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json. No browser, no
// network beyond the pin, no Home Assistant, no device.
//
//   node tools/vitro-parity/fullcalendar-locales.mjs
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');
const OUT = join(ROOT, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json');

export const EXPECTED_TEMPLATE_COUNT = 35;

const scanDoubleQuoted = (s, start) => {
  if (s[start] !== '"') return -1;
  for (let i = start + 1; i < s.length; i++) {
    if (s[i] === '\\') { i++; continue; }
    if (s[i] === '"') return i + 1;
  }
  return -1;
};

const isDelim = (ch) => ch === ',' || ch === '}';

export const moreLinkTemplate = (seg) => {
  const first = seg.match(/[{,]moreLinkText([:(])/);
  if (!first) return undefined;
  if (first[1] === '(') {
    throw new Error(`moreLinkText isn't a plain string or simple arrow template in ${seg.slice(0, 60)}…`);
  }
  const rest = seg.slice(first.index + first[0].length);
  if (rest[0] === '"') {
    const end = scanDoubleQuoted(rest, 0);
    if (end !== -1 && isDelim(rest[end])) return undefined;
    throw new Error(`moreLinkText isn't a plain string or simple arrow template in ${seg.slice(0, 60)}…`);
  }
  const arrow = rest.match(/^([a-zA-Z_$][\w$]*)=>/);
  if (!arrow) {
    throw new Error(`moreLinkText isn't a plain string or simple arrow template in ${seg.slice(0, 60)}…`);
  }
  const param = arrow[1];
  const body = rest.slice(arrow[0].length);
  // Template literal: e=>`+${e}개 더보기` (must end right at `,` or `}`, no escapes, single `${param}`).
  if (body[0] === '`') {
    const end = body.indexOf('`', 1);
    if (end === -1 || !isDelim(body[end + 1])) {
      throw new Error(`unexpected template expression in ${seg.slice(0, 60)}…`);
    }
    const inner = body.slice(1, end);
    if (inner.includes('\\')) throw new Error(`unexpected backslash escape in template \`${inner}\``);
    const out = inner.replace(`\${${param}}`, '{n}');
    if (out === inner || out.includes('${')) throw new Error(`unexpected template \`${inner}\``);
    return out;
  }
  // String concatenation: e=>"+ weitere "+e or e=>"+"+e+" بیشتر" (scan quotes so '+' and ',' inside strings are kept).
  const parts = [];
  let cursor = 0;
  let seenParam = false;
  let closed = false;
  const ident = /[a-zA-Z_$][\w$]*/y;
  const skipWs = () => { while (cursor < body.length && (body[cursor] === ' ' || body[cursor] === '\t' || body[cursor] === '\n' || body[cursor] === '\r')) cursor++; };
  while (cursor < body.length) {
    skipWs();
    if (cursor >= body.length) break;
    if (body[cursor] === '"') {
      const end = scanDoubleQuoted(body, cursor);
      if (end === -1) throw new Error(`unterminated string in ${seg.slice(0, 60)}…`);
      parts.push(JSON.parse(body.slice(cursor, end)));
      cursor = end;
    } else {
      ident.lastIndex = cursor;
      const t = ident.exec(body);
      if (!t) throw new Error(`unexpected moreLinkText token at ${body.slice(cursor, cursor + 20)} in ${seg.slice(0, 60)}…`);
      if (t[0] !== param) throw new Error(`unexpected identifier ${t[0]} in ${seg.slice(0, 60)}…`);
      if (seenParam) throw new Error(`duplicate count param ${param} in ${seg.slice(0, 60)}…`);
      seenParam = true;
      parts.push('{n}');
      cursor = ident.lastIndex;
    }
    skipWs();
    if (body[cursor] === '+') { cursor++; continue; }
    if (isDelim(body[cursor])) { closed = true; break; }
    throw new Error(`expected '+', ',' or '}' at ${body.slice(cursor, cursor + 20)} in ${seg.slice(0, 60)}…`);
  }
  if (!closed) throw new Error(`unterminated moreLinkText expression in ${seg.slice(0, 60)}…`);
  if (!seenParam) throw new Error(`missing count param ${param} in ${seg.slice(0, 60)}…`);
  return parts.join('');
};

export const assertTemplateCount = (locales, expected = EXPECTED_TEMPLATE_COUNT) => {
  const count = Object.values(locales).filter((v) => v.moreLinkTemplate !== undefined).length;
  if (count !== expected) throw new Error(`expected ${expected} moreLinkTemplate entries, found ${count}`);
  return count;
};

const word = (seg, key, allowFunction = false) => {
  const m = seg.match(new RegExp(`[{,]${key}:"((?:\\\\.|[^"\\\\])*)"`));
  if (m) return JSON.parse(`"${m[1]}"`);
  if (!allowFunction && new RegExp(`[{,]${key}[:(]`).test(seg)) throw new Error(`${key} isn't a plain string in ${seg.slice(0, 40)}…`);
  return undefined;
};

function main() {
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
  const locales = {};
  for (let i = 0; i < starts.length; i++) {
    const seg = js.slice(starts[i].at, starts[i + 1]?.at ?? js.length);
    const entry = {};
    for (const [key, name, allowFunction] of [['allDayText', 'allDay', false], ['noEventsText', 'noEvents', false], ['moreLinkText', 'moreLink', true]]) {
      const v = word(seg, key, allowFunction);
      if (v !== undefined) entry[name] = v;
    }
    const mt = moreLinkTemplate(seg);
    if (mt !== undefined) entry.moreLinkTemplate = mt;
    locales[starts[i].code] = entry; // a later locale with the same code wins, as in FullCalendar's map
  }
  const en = locales.en;
  if (en?.allDay !== 'All-day' || en?.noEvents !== 'No events to display' || en?.moreLink !== 'more' || en?.moreLinkTemplate !== undefined) {
    throw new Error(`FullCalendar's English base: ${JSON.stringify(en)}`);
  }
  if (locales.he?.moreLink !== 'נוספים') throw new Error(`Hebrew: ${JSON.stringify(locales.he)}`);
  if (locales.de?.moreLinkTemplate !== '+ weitere {n}') throw new Error(`German: ${JSON.stringify(locales.de)}`);
  if (locales.fa?.moreLinkTemplate !== '+{n} بیشتر') throw new Error(`Persian: ${JSON.stringify(locales.fa)}`);
  if (locales.ko?.moreLinkTemplate !== '+{n}개 더보기') throw new Error(`Korean: ${JSON.stringify(locales.ko)}`);
  if (locales.de?.noEvents !== 'Keine Ereignisse anzuzeigen') throw new Error(`German: ${JSON.stringify(locales.de)}`);
  const templateCount = assertTemplateCount(locales, EXPECTED_TEMPLATE_COUNT);

  const sorted = Object.fromEntries(Object.keys(locales).sort().map((k) => [k, locales[k]]));
  mkdirSync(dirname(OUT), { recursive: true });
  writeFileSync(OUT, `{"frontend":${JSON.stringify(FRONTEND_VERSION)},"locales":{\n${Object.entries(sorted)
    .map(([k, v]) => `${JSON.stringify(k)}:${JSON.stringify(v)}`).join(',\n')}\n}}\n`);
  console.log(`${starts.length} FullCalendar locales (${Object.keys(sorted).length} codes, ${templateCount} templates) from frontend ${FRONTEND_VERSION}: ${OUT}`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
