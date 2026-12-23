// Date and time formats captured from the Firefox of our GeckoView pin, which is what draws Home Assistant's page on a
// panel, and patched into the committed locale tables one key at a time (`locale-data.mjs --formats-firefox`). The rest
// of the tables stays Chromium's capture. No Node bindings above the line below: the page loads this file as a module.

/**
 * The formats taken from Firefox, by table key.
 *   - `time.h23`: `formatTime` on a 24-hour clock, `{hour: 'numeric', minute: '2-digit'}`. GeckoView writes 09:07 where
 *     Chromium 141 writes 9:07, in 44 of the 69 tables (German, French, Italian, British English).
 *   - `miniGraph*`: mini-graph-card 0.13.0's own times (src/buildConfig.js, `conf.format`, through `getTime`'s
 *     `{hour: 'numeric', minute: 'numeric'}`), with the day and weekday of a graph over more than 24 hours.
 */
export const FIREFOX_FORMATS = {
  'time.h23': { hour: 'numeric', minute: '2-digit', hourCycle: 'h23' },
  'miniGraphTime.h12': { hour: 'numeric', minute: 'numeric', hour12: true },
  'miniGraphTime.h23': { hour: 'numeric', minute: 'numeric', hourCycle: 'h23' },
  'miniGraphDayTime.h12': { hour: 'numeric', minute: 'numeric', hour12: true, day: 'numeric', weekday: 'short' },
  'miniGraphDayTime.h23': { hour: 'numeric', minute: 'numeric', hourCycle: 'h23', day: 'numeric', weekday: 'short' },
};

/**
 * [formats] (options by key) as one BCP 47 tag's templates: fields and literals, with the names each uses. Checked against the
 * browser's own words for every hour of a week and every day of a year; one the template can't make throws.
 */
export function captureFormats(tag, formats) {
  const same = (a, b) => {
    const [ca, cb] = [Intl.getCanonicalLocales(a)[0], Intl.getCanonicalLocales(b)[0]];
    return ca === cb || new Intl.Locale(ca).maximize().toString() === new Intl.Locale(cb).maximize().toString();
  };
  const resolved = new Intl.DateTimeFormat(tag).resolvedOptions();
  // A date whose day and hour have one digit tells numeric from 2-digit, in the Persian calendar too (2 Farvardin 1402).
  const probe = resolved.calendar === 'persian' ? Date.UTC(2023, 2, 22, 9, 7) : Date.UTC(2023, 0, 5, 9, 7);
  const zero = new Intl.NumberFormat(tag, { numberingSystem: resolved.numberingSystem, useGrouping: false }).format(0).codePointAt(0);
  const toAscii = (s) => s.replace(/\p{Nd}/gu, (d) => String((d.codePointAt(0) - zero + 10) % 10));
  const digits = (v, width) => String(v).padStart(width, '0').replace(/\d/g, (d) => String.fromCodePoint(zero + Number(d)));
  const HOUR = 3600000;
  const dayNumber = new Intl.DateTimeFormat(tag, { day: 'numeric', timeZone: 'UTC' });
  const out = { locale: resolved.locale, ok: same(resolved.locale, tag), formats: {} };
  for (const [name, options] of Object.entries(formats)) {
    const f = new Intl.DateTimeFormat(tag, { ...options, timeZone: 'UTC' });
    const hc = f.resolvedOptions().hourCycle;
    const twelve = hc === 'h12' || hc === 'h11';
    const tokens = f.formatToParts(probe).map((p) => {
      const width = toAscii(p.value).length;
      switch (p.type) {
        case 'literal': return p.value.replace(/\{/g, '{{');
        case 'day': return width === 2 ? '{dd}' : '{d}';
        case 'weekday': return '{E}';
        case 'hour': return twelve ? (width === 2 ? '{hh}' : hc === 'h11' ? '{K}' : '{h}') : (width === 2 ? '{HH}' : '{H}');
        case 'minute': return '{mm}';
        case 'dayPeriod': return '{a}';
        default: throw new Error(`${tag}: the ${p.type} field of ${name} has no template token`);
      }
    });
    const fmt = { t: tokens.join('') };
    const names = (type, dates) => dates.map((d) => f.formatToParts(d).find((p) => p.type === type)?.value ?? '');
    // 2023-01-01 was a Sunday.
    if (fmt.t.includes('{E}')) fmt.weekdays = names('weekday', Array.from({ length: 7 }, (_, d) => Date.UTC(2023, 0, 1 + d, 12)));
    if (fmt.t.includes('{a}')) fmt.dayPeriods = names('dayPeriod', [Date.UTC(2023, 0, 5, 9), Date.UTC(2023, 0, 5, 21)]);
    if (hc) fmt.hc = hc;
    const write = (ms) => {
      const d = new Date(ms);
      const h = d.getUTCHours();
      return fmt.t.replace(/\{(dd|d|E|hh|h|K|HH|H|mm|a)\}/g, (_, field) => {
        switch (field) {
          case 'E': return fmt.weekdays[d.getUTCDay()];
          case 'a': return fmt.dayPeriods[h < 12 ? 0 : 1];
          case 'mm': return digits(d.getUTCMinutes(), 2);
          case 'K': return digits(h % 12, 1);
          case 'h': case 'hh': return digits(h % 12 || 12, field.length);
          case 'H': case 'HH': return digits(h, field.length);
          default: return digits(Number(toAscii(dayNumber.formatToParts(ms).find((p) => p.type === 'day').value)), field.length);
        }
      }).replace(/\{\{/g, '{');
    };
    // Chromium's and Node's `format` writes a plain space for each of a locale's narrow ones, as HaIntl does; the parts keep them.
    const plain = (text) => text.replace(/\u202f/g, ' ');
    const check = (ms) => {
      if (plain(write(ms)) !== plain(f.format(ms))) throw new Error(`${tag}: ${name} is "${f.format(ms)}", its template "${fmt.t}" makes "${write(ms)}"`);
    };
    for (let ms = Date.UTC(2026, 0, 4, 0, 7); ms < Date.UTC(2026, 0, 11); ms += HOUR) check(ms);
    for (let ms = Date.UTC(2026, 0, 1, 15, 7); ms < Date.UTC(2027, 0, 1); ms += 24 * HOUR) check(ms);
    out.formats[name] = fmt;
  }
  return out;
}

/**
 * Patches only [fresh]'s keys into a committed table's `date`, a name list the table lacks appended to `names` (an index
 * is never renumbered). A new key goes after the others. Returns `{ table, changed }`, the changed keys.
 */
export function patchFormats(oldTable, fresh) {
  const names = [...(oldTable.names || [])];
  const date = { ...oldTable.date };
  const changed = [];
  for (const [key, fmt] of Object.entries(fresh)) {
    const entry = { ...fmt };
    for (const k of ['weekdays', 'dayPeriods']) {
      if (!entry[k]) continue;
      const json = JSON.stringify(entry[k]);
      let i = names.findIndex((n) => JSON.stringify(n) === json);
      if (i < 0) { names.push(entry[k]); i = names.length - 1; }
      entry[k] = i;
    }
    if (JSON.stringify(date[key]) === JSON.stringify(entry)) continue;
    changed.push(key);
    date[key] = entry;
  }
  return changed.length ? { table: { ...oldTable, date, names }, changed } : { table: oldTable, changed };
}
