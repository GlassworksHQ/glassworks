// Helpers for capturing calendar list-week range formats (`dateShortRange.*`) from Firefox matching our GeckoView pin
// (#3477), and patching only those entries and any new month names into committed locale tables.

export const RANGE_KINDS = ['sameMonth', 'sameYear', 'otherYear'];

/** Extracts the pinned GeckoView major version from `engines/engine-gecko/build.gradle.kts`. */
export function parseGeckoMajor(gradleSource) {
  const m = gradleSource.match(/org\.mozilla\.geckoview:geckoview-[^:]+:(\d+)\./);
  if (!m) throw new Error('could not find GeckoView version pin in engines/engine-gecko/build.gradle.kts');
  return Number(m[1]);
}

/** Extracts the Firefox version string (e.g. "159.0") from `firefox --version` output. */
export function parseFirefoxVersion(output) {
  const m = String(output).match(/Firefox\s+(\d+(?:\.\d+)*)/);
  if (!m) throw new Error(`unexpected Firefox --version output: ${JSON.stringify(String(output).trim())}`);
  return m[1];
}

/** Ensures `firefox --version` matches [expectedMajor], refusing any other major version. */
export function assertFirefoxMajor(versionOutput, expectedMajor, flag = '--ranges-firefox') {
  const version = parseFirefoxVersion(versionOutput);
  const major = Number(version.split('.')[0]);
  if (major !== expectedMajor) {
    throw new Error(`${flag}: Firefox ${version} (major ${major}) does not match pinned GeckoView major ${expectedMajor}; set FIREFOX=<path> to a Firefox ${expectedMajor}.x release`);
  }
  return version;
}

/**
 * Self-contained browser-side capture of `dateShortRange.{sameMonth,sameYear,otherYear}` for one BCP 47 tag.
 * Loaded directly as an ES module by `lib/locale-ranges-capture.html`, so it uses no Node bindings.
 */
export function captureDateShortRange(tag) {
  const same = (a, b) => {
    const [ca, cb] = [Intl.getCanonicalLocales(a)[0], Intl.getCanonicalLocales(b)[0]];
    if (ca === cb) return true;
    try { return new Intl.Locale(ca).maximize().toString() === new Intl.Locale(cb).maximize().toString(); } catch { return false; }
  };
  const DAY = 86400000;
  const dtf = new Intl.DateTimeFormat(tag);
  const resolved = dtf.resolvedOptions();
  const cal = resolved.calendar;
  const probe = cal === 'persian' ? Date.UTC(2023, 2, 22, 9, 7, 3) : Date.UTC(2023, 0, 5, 9, 7, 3);
  const dateZero = new Intl.NumberFormat(tag, { numberingSystem: resolved.numberingSystem, useGrouping: false }).format(0);
  const toAscii = (s) => s.replace(/\p{Nd}/gu, (d) => String((d.codePointAt(0) - dateZero.codePointAt(0) + 10) % 10));
  const range = new Intl.DateTimeFormat(tag, { year: 'numeric', month: 'short', day: 'numeric', timeZone: 'UTC' });
  const numbers = new Intl.DateTimeFormat(tag, { year: 'numeric', month: 'numeric', day: 'numeric', timeZone: 'UTC' });
  const number = (ms, type) => Number(toAscii(numbers.formatToParts(ms).find((p) => p.type === type).value));
  const digits = (v, width) => String(v).padStart(width, '0').replace(/\d/g, (d) => String.fromCodePoint(dateZero.codePointAt(0) + Number(d)));
  const deltas = { sameMonth: 3 * DAY, sameYear: 32 * DAY, otherYear: 398 * DAY };
  const monthsFor = (delta) => Array.from({ length: 12 }, (_, m) => probe + m * 30.5 * DAY + 6 * DAY).reduce((all, ms) => {
    const parts = range.formatRangeToParts(ms, ms + delta);
    const part = parts.find((p) => p.type === 'month' && p.source !== 'endRange') || parts.find((p) => p.type === 'month');
    all[number(ms, 'month') - 1] = part.value;
    return all;
  }, []);
  const out = { locale: resolved.locale, ranges: {} };
  const allMonths = [];
  for (const [name, delta] of Object.entries(deltas)) {
    const end = probe + delta;
    const months = monthsFor(delta);
    allMonths.push(...months);
    const seen = new Set();
    const tokens = range.formatRangeToParts(probe, end).map((p) => {
      if (!['year', 'month', 'day'].includes(p.type)) return p.value.replace(/\{/g, '{{');
      const v = toAscii(p.value);
      const field = p.type === 'year' ? 'y' : p.type === 'day' ? (v.length === 2 ? 'dd' : 'd') : /^\d+$/.test(v) ? (v.length === 2 ? 'MM' : 'M') : 'Mt';
      const mark = p.source === 'endRange' || seen.has(p.type) ? '>' : '';
      seen.add(p.type);
      return `{${mark}${field}}`;
    });
    const fmt = { t: tokens.join('') };
    if (/\{>?Mt\}/.test(fmt.t)) fmt.months = months;
    const write = (from, to) => fmt.t.replace(/\{(>?)(y|dd|d|MM|Mt|M)\}/g, (_, e, field) => {
      const ms = e ? to : from;
      if (field === 'y') return digits(number(ms, 'year'), 1);
      if (field[0] === 'd') return digits(number(ms, 'day'), field.length);
      return field === 'Mt' ? months[number(ms, 'month') - 1] : digits(number(ms, 'month'), field.length);
    }).replace(/\{\{/g, '{');
    for (let from = Date.UTC(2026, 0, 1); from < Date.UTC(2027, 0, 1); from += DAY) {
      const to = from + 6 * DAY;
      const kind = number(from, 'year') !== number(to, 'year') ? 'otherYear' : number(from, 'month') !== number(to, 'month') ? 'sameYear' : 'sameMonth';
      if (kind === name && write(from, to) !== range.formatRange(from, to)) {
        throw new Error(`${tag}: the range "${range.formatRange(from, to)}", its template "${fmt.t}" makes "${write(from, to)}"`);
      }
    }
    out.ranges[name] = fmt;
  }
  out.ok = same(resolved.locale, tag) && !allMonths.some((m) => /^M\d\d$/.test(m));
  return out;
}

/**
 * Patches ONLY `date['dateShortRange.*']` (and appends any new month-name array to `names`) in a committed locale
 * table object. Existing `names` indices are never renumbered. Returns `{ table, changed }`.
 */
export function patchRangeTable(oldTable, freshRanges) {
  const names = (oldTable.names || []).map((n) => [...n]);
  const nextDate = { ...oldTable.date };
  let changed = false;
  for (const kind of RANGE_KINDS) {
    const key = `dateShortRange.${kind}`;
    const prev = oldTable.date[key];
    const fresh = freshRanges[kind];
    const prevMonths = prev?.months != null ? oldTable.names[prev.months] : undefined;
    if (prev && prev.t === fresh.t && JSON.stringify(prevMonths) === JSON.stringify(fresh.months)) continue;
    changed = true;
    const entry = { t: fresh.t };
    if (fresh.months) {
      let idx = names.findIndex((n) => JSON.stringify(n) === JSON.stringify(fresh.months));
      if (idx < 0) {
        names.push(fresh.months);
        idx = names.length - 1;
      }
      entry.months = idx;
    }
    nextDate[key] = entry;
  }
  if (!changed) return { table: oldTable, changed: false };
  return { table: { ...oldTable, date: nextDate, names }, changed: true };
}
