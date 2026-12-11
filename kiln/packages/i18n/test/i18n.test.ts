import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { argumentsOf, format, MessageError, pickLanguage, translator } from '../src/index';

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
