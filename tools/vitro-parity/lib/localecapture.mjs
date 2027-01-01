// What Home Assistant's page gets from the browser to show numbers, dates and times in one language, for Vitro's locale
// tables (locale-data.mjs). It runs in Firefox, loaded as a module by lib/locale-capture.html: no Node bindings here.
import { captureCurrency } from './localecurrency.mjs';

/** Everything Vitro needs from `Intl` for one BCP 47 [tag], as this browser answers. Throws where it has no such locale. */
export function captureTable(tag) {
  const out = { tag };
  // Numbers.
  const nf = new Intl.NumberFormat(tag, { maximumFractionDigits: 2 });
  const parts = nf.formatToParts(-1234567.5);
  const ro = nf.resolvedOptions();
  out.locale = ro.locale;
  // A table holds its own tag's answers, never the browser's default ones. An alias ("iw" for "he") is the same locale.
  const maximal = (t) => new Intl.Locale(Intl.getCanonicalLocales(t)[0]).maximize().toString();
  if (maximal(out.locale) !== maximal(tag)) throw new Error(`${tag}: the browser has no such locale (it gives ${out.locale})`);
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
  // A timer's own name ("1 hour, 5 minutes, 30 seconds", formatDurationLong): style "long", for two parts and for three.
  const long = new Intl.ListFormat(tag, { type: 'unit', style: 'long' });
  out.listUnitLong = [long.format(['{0}', '{1}']), long.format(['{0}', '{1}', '{2}'])];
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
    for (const d of [{ hours: 0, minutes: 5, seconds: 0 }, { hours: 1, minutes: 0, seconds: 1 }, { hours: 2, minutes: 15, seconds: 30 }]) {
      const want = new Intl.DurationFormat(tag, { style: 'long' }).format(d);
      const fields = Object.entries(d).filter(([, v]) => v !== 0).map(([k, v]) => out.unit[k.replace(/s$/, '')][letter[rules.select(v)]].replace('{0}', new Intl.NumberFormat(tag).format(v)));
      const got = fields.length === 1 ? fields[0] : fields.reduce((text, f, i) => text.replace(`{${i}}`, f), out.listUnitLong[fields.length - 2]);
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
    // And its week view's (createDayHeaderFormatter for several days): "12 Thu".
    weekdayShortDay: { weekday: 'short', day: 'numeric' },
    // The week view's before Home Assistant 2026.11 (FullCalendar 6): "Thu, 11/12".
    weekdayShortNumeric: { weekday: 'short', month: 'numeric', day: 'numeric' },
    // The clock card's date parts (clock-date-format.ts), each its own Intl.DateTimeFormat.
    day2: { day: '2-digit' },
    monthNumeric: { month: 'numeric' },
    month2: { month: '2-digit' },
    year2: { year: '2-digit' },
    // HA 2026.12's clock and date presets (#3349).
    dateStyleFull: { dateStyle: 'full' },
    dateStyleLong: { dateStyle: 'long' },
    dateStyleMedium: { dateStyle: 'medium' },
    dateStyleShort: { dateStyle: 'short' },
  };
  const timeOpts = (h12) => ({
    time: { hour: 'numeric', minute: '2-digit' },
    timeSeconds: { hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', second: '2-digit' },
    timeMillis: { hour: h12 ? 'numeric' : '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3 },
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
  // mini-graph-card 0.13.0's own times (src/buildConfig.js, `conf.format`, through `getTime`), with the day and the weekday
  // of a graph over more than 24 hours. It asks for `hour12: true`, which is 0 to 11 in Japanese.
  const miniGraphOpts = (h12) => {
    const time = { hour: 'numeric', minute: 'numeric', ...(h12 ? { hour12: true } : { hourCycle: 'h23' }) };
    return { miniGraphTime: time, miniGraphDayTime: { ...time, day: 'numeric', weekday: 'short' } };
  };
  const dtf = new Intl.DateTimeFormat(tag);
  out.calendar = dtf.resolvedOptions().calendar;
  // A date whose day, month, hour, minute and second all have one digit tells numeric from 2-digit: 2023-01-05
  // 09:07:03 UTC (a Thursday), or in the Persian calendar 2023-03-22 (2 Farvardin 1402).
  const probe = out.calendar === 'persian' ? Date.UTC(2023, 2, 22, 9, 7, 3) : Date.UTC(2023, 0, 5, 9, 7, 3);
  out.dateZero = new Intl.NumberFormat(tag, { numberingSystem: dtf.resolvedOptions().numberingSystem, useGrouping: false }).format(0);
  const toAscii = (s) => s.replace(/\p{Nd}/gu, (d) => String((d.codePointAt(0) - out.dateZero.codePointAt(0) + 10) % 10));
  const DAY = 86400000;
  const numbers = new Intl.DateTimeFormat(tag, { ...dateOpts.dateNumeric, timeZone: 'UTC' });
  const number = (ms, type) => Number(toAscii(numbers.formatToParts(ms).find((p) => p.type === type).value));
  const digits = (v, width) => String(v).padStart(width, '0').replace(/\d/g, (d) => String.fromCodePoint(out.dateZero.codePointAt(0) + Number(d)));
  // HaIntl writes a plain space for a locale's narrow one, as a browser's `format` does; its parts can keep them.
  const plain = (text) => text.replace(/\u202f/g, ' ');
  // A template must make the browser's own words, on every day of a year and at every hour of a day.
  const check = (f, fmt, opts) => {
    const write = (ms) => {
      const d = new Date(ms);
      const h = d.getUTCHours();
      return fmt.t.replace(/\{(yy|y|MM|Mt|M|dd|d|E|hh|h|K|HH|H|mm|ss|SSS|a)\}/g, (_, field) => {
        switch (field) {
          case 'y': return digits(number(ms, 'year'), 1);
          case 'yy': return digits(number(ms, 'year') % 100, 2);
          case 'Mt': return fmt.months[number(ms, 'month') - 1];
          case 'M': case 'MM': return digits(number(ms, 'month'), field.length);
          case 'd': case 'dd': return digits(number(ms, 'day'), field.length);
          case 'E': return fmt.weekdays[d.getUTCDay()];
          case 'K': return digits(h % 12, 1);
          case 'h': case 'hh': return digits(h % 12 || 12, field.length);
          case 'H': case 'HH': return digits(h, field.length);
          case 'mm': return digits(d.getUTCMinutes(), 2);
          case 'ss': return digits(d.getUTCSeconds(), 2);
          case 'SSS': return digits(d.getUTCMilliseconds(), 3);
          default: return fmt.dayPeriods[h < 12 ? 0 : 1];
        }
      }).replace(/\{\{/g, '{');
    };
    const days = Array.from({ length: 365 }, (_, n) => Date.UTC(2026, 0, 1 + n, 15, 7, 3, 45));
    const hours = opts.hour ? Array.from({ length: 24 }, (_, n) => Date.UTC(2026, 0, 5, n, 7, 3, 120)) : [];
    for (const ms of [...days, ...hours]) {
      if (plain(write(ms)) !== plain(f.format(ms))) throw new Error(`${tag}: ${JSON.stringify(opts)} is "${f.format(ms)}", its template "${fmt.t}" makes "${write(ms)}"`);
    }
  };
  const template = (opts) => {
    const f = new Intl.DateTimeFormat(tag, { ...opts, timeZone: 'UTC' });
    const tokens = [];
    for (const p of f.formatToParts(probe)) {
      const v = toAscii(p.value);
      switch (p.type) {
        case 'literal': tokens.push(p.value.replace(/\{/g, '{{')); break;
        case 'year': tokens.push(opts.year === '2-digit' || (opts.dateStyle && v.length === 2) ? '{yy}' : '{y}'); break;
        case 'month': tokens.push(/^\d+$/.test(v) ? (v.length === 2 ? '{MM}' : '{M}') : '{Mt}'); break;
        case 'day': tokens.push(v.length === 2 ? '{dd}' : '{d}'); break;
        case 'weekday': tokens.push('{E}'); break;
        case 'hour': tokens.push(f.resolvedOptions().hourCycle === 'h11' ? '{K}' : f.resolvedOptions().hourCycle === 'h12'
          ? (v.length === 2 ? '{hh}' : '{h}') : (v.length === 2 ? '{HH}' : '{H}')); break;
        case 'minute': tokens.push('{mm}'); break;
        case 'second': tokens.push('{ss}'); break;
        case 'fractionalSecond': tokens.push('{SSS}'); break;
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
    check(f, fmt, opts);
    return fmt;
  };
  out.date = {};
  for (const [name, opts] of Object.entries(dateOpts)) out.date[name] = template(opts);
  for (const h12 of [true, false]) {
    const clock = h12 ? 'h12' : 'h23';
    for (const [name, opts] of Object.entries(timeOpts(h12))) out.date[`${name}.${clock}`] = template({ ...opts, hourCycle: clock });
    for (const [name, opts] of Object.entries(miniGraphOpts(h12))) out.date[`${name}.${clock}`] = template(opts);
  }
  // The calendar list's title (Intl's formatRange of dateShort's options): a range within one month, within one year
  // and over two, each writing what its ends share once. A field of the end's date is marked ">": "{d}.–{>d}. {Mt} {y}".
  // Its days, months and names are the range's own, which some locales write in another way than one date's.
  const range = new Intl.DateTimeFormat(tag, { ...dateOpts.dateShort, timeZone: 'UTC' });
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
  if (Object.values(out.date).some((f) => (f.months || []).some((m) => /^M\d\d$/.test(m)))) throw new Error(`${tag}: the browser has only the root's month names`);
  out.currency = captureCurrency(tag);
  // One list of month, weekday and day-period names: a format points into it.
  out.names = [];
  for (const f of Object.values(out.date)) {
    for (const k of ['months', 'weekdays', 'dayPeriods']) {
      if (!f[k]) continue;
      let at = out.names.findIndex((n) => JSON.stringify(n) === JSON.stringify(f[k]));
      if (at < 0) at = out.names.push(f[k]) - 1;
      f[k] = at;
    }
  }
  return out;
}
