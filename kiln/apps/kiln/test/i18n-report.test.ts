// The report dialog in other languages (docs/i18n.md): every problem report.ts can find has a key, by its English, and
// words a route says its own way are shown as they came.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { translator } from '@glassworks/i18n';
import '../src/i18n/kiln';
import { problemText } from '../src/report/ReportDialog';
import { CONTACT_EMAIL, EMPTY, LIMITS, problems, type ReportFields } from '../src/report/report';

const read = (lang: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/kiln/${lang}.json`, 'utf8'));
const de = translator('de', read('de'), read('en')).t;

describe('report problems', () => {
  it('localizes every known validation problem', () => {
    const cases: ReportFields[] = [
      { ...EMPTY },
      { ...EMPTY, osKind: 'x' as never, flow: 'x' as never, step: 'x' as never, clarity: 'Z', appVersion: 'v1', model: '<b>', abi: '!!' },
      ...(Object.keys(LIMITS) as (keyof ReportFields)[]).map((k) => ({ ...EMPTY, [k]: 'x'.repeat(LIMITS[k] + 1) })),
    ];
    let seen = 0;
    for (const f of cases) {
      for (const [k, english] of Object.entries(problems(f)) as [keyof ReportFields, string][]) {
        seen++;
        const shown = problemText(de, k, english);
        expect(shown, `${k}: ${english}`).not.toBe(english);
      }
    }
    expect(seen).toBeGreaterThan(20);
    const en = read('en');
    expect(CONTACT_EMAIL).toBe(`${en['report.contact.email']!.replace('{email}', 'hi@glassworks.dev')} ${en['report.contact.nameOnly']!}`);
    expect(problemText(de, 'contact', CONTACT_EMAIL)).toMatch(/^Das ist öffentlich, also schreib lieber an hi@glassworks\.dev, .*Hier reicht ein Name/);
  });

  it("shows a route's own words as they came", () => {
    expect(problemText(de, 'model', 'Say which device it is.')).toBe('Say which device it is.');
  });
});
