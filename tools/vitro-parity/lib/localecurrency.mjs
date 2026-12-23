// How a browser writes money in one locale, for Vitro's locale tables (#3661): HA's frontend formats a monetary state
// with `Intl.NumberFormat(locale, { style: "currency" })` (common/entity/compute_state_display.ts).

/**
 * Self-contained capture for one BCP 47 tag (locale-data.mjs runs it in a browser page, or in Node):
 * - `t`: the pattern of an amount and of a negative one, `{n}` the digits and `{c}` the currency; then the same two for a
 *   currency whose letters would touch the digits ("CHF 5", where "$5" has no space), left out when they're the same;
 * - `sym`: each currency the locale writes in another way than its code, with the direction marks some have around them;
 * - `secondary`: the size of the groups after the first, only where money groups in another way than a number (Malayalam).
 * Every currency is checked against the browser's own text, and a locale these can't write throws. The peseta, the lira and
 * the kroon are left out: their old countries' languages write them with marks of their own, and nothing is paid in them.
 */
export function captureCurrency(tag) {
  const DIGITS = ['integer', 'group', 'decimal', 'fraction'];
  const options = (currency) => ({ style: 'currency', currency, minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const plain = new Intl.NumberFormat(tag, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const canonical = (t) => new Intl.Locale(t).maximize().toString();
  const resolved = plain.resolvedOptions().locale;
  if (canonical(resolved) !== canonical(tag)) throw new Error(`${tag}: resolved to ${resolved}`);
  const digits = (format, value) => format.formatToParts(value).filter((p) => DIGITS.includes(p.type)).map((p) => p.value).join('');
  const secondary = (format) => {
    const groups = format.formatToParts(1234567.5).filter((p) => p.type === 'integer').map((p) => p.value.length);
    return groups.length > 2 ? groups[groups.length - 2] : groups[groups.length - 1];
  };
  const pattern = (format, value) => {
    let out = '';
    for (const p of format.formatToParts(value)) {
      if (p.type === 'currency') out += '{c}';
      else if (!DIGITS.includes(p.type)) out += p.value;
      else if (!out.includes('{n}')) out += '{n}';
    }
    return out;
  };
  const RETIRED = ['ESP', 'ITL', 'EEK'];
  const read = Intl.supportedValuesOf('currency').filter((code) => !RETIRED.includes(code)).map((code) => {
    const format = new Intl.NumberFormat(tag, options(code));
    const symbol = format.formatToParts(1).find((p) => p.type === 'currency').value;
    for (const value of [1234.5, -12345.5, 0.25]) {
      if (digits(format, value) !== digits(plain, value)) throw new Error(`${tag}: ${code} writes "${digits(format, value)}" where a number writes "${digits(plain, value)}"`);
    }
    return { code, symbol, secondary: secondary(format), pair: [pattern(format, 12345.5), pattern(format, -12345.5)] };
  });
  // CLDR's currencySpacing: a space goes in where the currency's character beside the digits is neither a symbol nor a space.
  const kindOf = ({ symbol, pair: [t] }) => {
    const chars = [...symbol];
    return /[\p{S}\p{Z}]/u.test(t.indexOf('{c}') < t.indexOf('{n}') ? chars[chars.length - 1] : chars[0]) ? 'symbol' : 'letters';
  };
  // Each kind's pattern is its most common one. Another differs only by direction marks around the currency, which are
  // the currency's own ("CN¥" between two in Hebrew): they go into `sym`.
  const base = {};
  for (const kind of ['symbol', 'letters']) {
    const counts = new Map();
    for (const c of read) if (kindOf(c) === kind) counts.set(c.pair.join('\n'), (counts.get(c.pair.join('\n')) || 0) + 1);
    const best = [...counts].sort((a, b) => b[1] - a[1])[0];
    if (best) base[kind] = best[0].split('\n');
  }
  const sym = {};
  for (const c of read) {
    const pair = base[kindOf(c)];
    let shown = c.symbol;
    if (pair.join() !== c.pair.join()) {
      const [, before, after] = /([\u200e\u200f]*)\{c\}([\u200e\u200f]*)/.exec(c.pair[0]);
      const [, baseBefore, baseAfter] = /([\u200e\u200f]*)\{c\}([\u200e\u200f]*)/.exec(pair[0]);
      if (before.startsWith(baseBefore) && after.endsWith(baseAfter)) {
        shown = before.slice(baseBefore.length) + shown + after.slice(0, after.length - baseAfter.length);
      }
    }
    if (pair.some((t, i) => t.replace('{c}', shown) !== c.pair[i].replace('{c}', c.symbol))) {
      throw new Error(`${tag}: ${c.code} is "${c.pair}", its kind's pattern is "${pair}"`);
    }
    if (shown !== c.code) sym[c.code] = shown;
  }
  const first = base.symbol || base.letters;
  const out = { t: base.letters && base.letters.join() !== first.join() ? [...first, ...base.letters] : first, sym };
  const sizes = [...new Set(read.map((c) => c.secondary))];
  if (sizes.length !== 1) throw new Error(`${tag}: currencies group in different ways (${sizes.join()})`);
  if (sizes[0] !== secondary(plain)) out.secondary = sizes[0];
  return out;
}

/**
 * The currencies with no cents: `Intl` writes their amounts without decimals unless they have some ("¥1,234"). The same in
 * every locale, but not in every browser (Chromium counts the forint among them, Firefox doesn't).
 */
export function captureWholeCurrencies() {
  return Intl.supportedValuesOf('currency').filter((currency) =>
    new Intl.NumberFormat('en', { style: 'currency', currency, maximumFractionDigits: 2 }).resolvedOptions().minimumFractionDigits === 0);
}

/** [table] with `currency` as captured, after `number` (its place whether it had one before or not). */
export function patchCurrencyTable(table, currency) {
  const out = {};
  for (const [k, v] of Object.entries(table)) {
    if (k === 'currency') continue;
    out[k] = v;
    if (k === 'number') out.currency = currency;
  }
  return out;
}
