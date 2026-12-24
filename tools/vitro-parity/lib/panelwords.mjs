// The cases with `panel_words` (README.md, "Languages and formats"): a text of theirs isn't the same in the captures' Chromium
// and on the panel. Pure: the tables come from the caller.
import { join } from 'node:path';
import { readFileSync, readdirSync } from 'node:fs';

/** The locale a profile's formats are written in: HA's `numberFormatToLocale` takes de-CH for the apostrophe number format. */
const tableOf = (profile) => (profile?.number_format === 'quote_decimal' ? 'de-CH' : profile?.language || 'en');

/** The marked cases of the corpus folder [dir]: `{ id, language, differs }`. */
export function markedCases(dir) {
  // eslint-disable-next-line security/detect-non-literal-fs-filename -- the repo's own corpus
  return readdirSync(dir).filter((f) => f.endsWith('.json')).map((f) => ({ id: f.slice(0, -5), ...JSON.parse(readFileSync(join(dir, f), 'utf8')) }))
    .filter((c) => c.panel_words).map((c) => ({ id: c.id, language: tableOf(c.fixture?.user_data?.language), differs: c.panel_words.differs }));
}

/** What a locale [table] has at [path] (`unitNarrow.hour`, `date:time.h12`), a format with its names spelled out. */
function entry(table, path) {
  const format = /^date:(.+)$/.exec(path)?.[1];
  if (!format) return path.split('.').reduce((o, k) => o?.[k], table);
  const f = table.date[format];
  return f && { ...f, ...Object.fromEntries(['months', 'weekdays', 'dayPeriods'].filter((k) => k in f).map((k) => [k, table.names[f[k]]])) };
}

/** What's wrong with a mark that says its [differs] aren't the same in the [panel]'s table and in [chromium]'s. */
export function unneeded({ id, differs }, panel, chromium) {
  const plain = (v) => JSON.stringify(v).replace(/[\u202f\u00a0]/g, ' ');
  return differs.flatMap((path) => {
    const [a, b] = [entry(panel, path), entry(chromium, path)];
    if (a === undefined) return [`${id}: the table has no ${path}`];
    return b !== undefined && plain(a) === plain(b) ? [`${id}: Chromium writes ${path} as the panel does (${plain(a)}): drop the mark and capture a reference`] : [];
  });
}
