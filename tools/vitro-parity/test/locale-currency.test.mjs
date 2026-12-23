// The currency capture for Vitro's locale tables (#3661): patterns, symbols and their marks, checked with Node's Intl.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { captureCurrency, captureWholeCurrencies, patchCurrencyTable } from '../lib/localecurrency.mjs';

const LOCALE = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale');
const NBSP = '\u00a0';

test('captureCurrency tells a symbol beside the digits from letters', () => {
  const en = captureCurrency('en');
  assert.deepEqual(en.t, ['{c}{n}', '-{c}{n}', `{c}${NBSP}{n}`, `-{c}${NBSP}{n}`]);
  assert.equal(en.sym.USD, '$');
  assert.equal(en.sym.CHF, undefined);
  assert.equal(en.secondary, undefined);
});

test('captureCurrency keeps one pair of patterns where every currency has a space', () => {
  assert.deepEqual(captureCurrency('de').t, [`{n}${NBSP}{c}`, `-{n}${NBSP}{c}`]);
  assert.deepEqual(captureCurrency('de-CH').t, [`{c}${NBSP}{n}`, '{c}-{n}']);
});

test('captureCurrency keeps the direction marks of a currency with the currency', () => {
  assert.equal(captureCurrency('he').sym.CNY, '\u200eCN¥\u200e');
});

test('captureCurrency refuses a locale the browser lacks', () => {
  assert.throws(() => captureCurrency('tlh'), /resolved to|Incorrect/);
});

test('captureWholeCurrencies lists the currencies without cents', () => {
  const whole = captureWholeCurrencies();
  assert.ok(whole.includes('JPY') && !whole.includes('EUR'));
});

test('patchCurrencyTable puts currency after number and changes nothing else', () => {
  const table = { tag: 'en', number: { decimal: '.' }, plural: 'o', currency: { t: ['old'] } };
  const out = patchCurrencyTable(table, { t: ['new'], sym: {} });
  assert.deepEqual(Object.keys(out), ['tag', 'number', 'currency', 'plural']);
  assert.deepEqual(out.currency.t, ['new']);
  assert.deepEqual(out.number, table.number);
});

test('every committed table has its currency', () => {
  const { tags, currencyFirefox, wholeCurrencies } = JSON.parse(readFileSync(join(LOCALE, 'languages.json'), 'utf8'));
  assert.ok(currencyFirefox, 'run locale-data.mjs --currency-firefox');
  assert.ok(wholeCurrencies.includes('JPY') && !wholeCurrencies.includes('USD') && !wholeCurrencies.includes('KWD'));
  for (const tag of tags) {
    const { currency } = JSON.parse(readFileSync(join(LOCALE, `${tag}.json`), 'utf8'));
    assert.ok([2, 4].includes(currency?.t?.length), tag);
    for (const t of currency.t) assert.ok(t.includes('{n}') && t.includes('{c}'), `${tag}: ${t}`);
  }
});
