import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { argumentsOf, format, MessageError, pickLanguage, translator, type Noun } from '../src/index';

describe('format', () => {
  // the cases the Kotlin formatter in pane-api passes too
  const { cases } = JSON.parse(readFileSync(fileURLToPath(new URL('../../../../tools/i18n/message-vectors.json', import.meta.url)), 'utf8')) as {
    cases: { message: string; args?: Record<string, string | number>; lang?: string; out?: string; error?: boolean }[];
  };
  for (const c of cases) {
    it(`${c.lang ?? 'en'}: ${c.message} ${JSON.stringify(c.args ?? {})}`, () => {
      if (c.error) expect(() => format(c.message, c.args ?? { n: 1 }, c.lang)).toThrow(MessageError);
      else expect(format(c.message, c.args, c.lang)).toBe(c.out);
    });
  }

  it('lists argument names, nested ones too', () => {
    expect([...argumentsOf('{a} {n, plural, one {# {b}} other {{c, select, x {{d}} other {}}}}')].sort()).toEqual(['a', 'b', 'c', 'd', 'n']);
  });
});

describe('pickLanguage', () => {
  const have = ['en', 'de', 'pt-BR', 'fr'];
  it('takes the first preference that matches, by tag then by language', () => {
    expect(pickLanguage(['ja', 'de-CH', 'fr'], have)).toBe('de');
    expect(pickLanguage(['pt-PT'], have)).toBe('pt-BR');
    expect(pickLanguage(['PT-br'], have)).toBe('pt-BR');
    expect(pickLanguage(['ja', 'ko'], have)).toBe('en');
    expect(pickLanguage([], have, 'fr')).toBe('fr');
  });
});

describe('translator', () => {
  const en = { 'a.hello': 'Hello {name}', 'a.only.en': '{n, plural, one {# panel} other {# panels}}' };
  it("speaks its language, and English for a key it lacks or gets wrong", () => {
    const de = { 'a.hello': 'Hallo {name}', 'a.only.en': '{n, plural, one {# Panel} other {kaputt' };
    const t = translator('de', de, en);
    expect(t.t('a.hello', { name: 'Ana' })).toBe('Hallo Ana');
    expect(t.t('a.only.en', { n: 2 })).toBe('2 panels');
  });

  it('gives back the key, and says so, when English lacks it too', () => {
    const missing: string[] = [];
    expect(translator('en', en, en, (k) => missing.push(k)).t('a.nope')).toBe('a.nope');
    expect(missing).toEqual(['a.nope']);
  });

  it("never reads a key a catalog only inherits", () => {
    const missing: string[] = [];
    const t = translator('de', {}, {}, (k) => missing.push(k));
    expect(t.t('toString')).toBe('toString');
    expect(t.t('constructor')).toBe('constructor');
    expect(missing).toEqual(['toString', 'constructor']);
  });
});

describe('a Noun argument', () => {
  const en = { 'plug': 'Plug in {the}', 'off': 'Nothing changes on {the} yet' };
  const de = { 'plug': 'Steck {the} ein', 'off': 'An {the.dat} ändert sich noch nichts' };
  const panel: Noun = { text: 'das Panel', forms: { acc: 'das Panel', dat: 'dem Panel', gen: 'des Panels' }, en: 'the panel' };

  it("gives a translation the form it asks for, and its plain text for {the}", () => {
    const t = translator('de', de, en);
    expect(t.t('plug', { the: panel })).toBe('Steck das Panel ein');
    expect(t.t('off', { the: panel })).toBe('An dem Panel ändert sich noch nichts');
  });

  it("gives English, and a key that falls back to English, English's text", () => {
    expect(translator('en', en, en).t('off', { the: panel })).toBe('Nothing changes on the panel yet');
    expect(translator('de', { plug: de.plug }, en).t('off', { the: panel })).toBe('Nothing changes on the panel yet');
  });

  it('falls back to the plain text for a form the Noun lacks, and to a plain argument', () => {
    const t = translator('de', de, en);
    expect(t.t('off', { the: { text: 'das Gerät', en: 'the device' } })).toBe('An das Gerät ändert sich noch nichts');
    expect(t.t('off', { the: 'the panel' })).toBe('An the panel ändert sich noch nichts');
  });

  it("reads a form only of the caller's own arguments: one it didn't give stays a placeholder, as any missing argument does", () => {
    const t = translator('de', { off: 'An {toString.dat}' }, en);
    expect(t.t('off', { the: panel })).toBe('An {toString.dat}');
  });
});
