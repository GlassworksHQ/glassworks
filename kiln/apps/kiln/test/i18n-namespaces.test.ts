// Each file asks its own namespace for its keys (docs/i18n.md): tools/i18n/check.py checks every key exists in some
// namespace, but a `kiln` key asked of the `setup` hook (or the other way round) would show its key, not its text. A
// file's namespace is the one it imports `t` from (i18n/setup.ts or i18n/kiln.ts); one importing both may use either.
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { describe, expect, it } from 'vitest';

const src = join(process.cwd(), 'src');
const catalog = (ns: string): Record<string, string> => JSON.parse(readFileSync(join(src, 'i18n/catalogs', ns, 'en.json'), 'utf8'));
const KEYS: Record<string, Set<string>> = { setup: new Set(Object.keys(catalog('setup'))), kiln: new Set(Object.keys(catalog('kiln'))) };
// as check.py reads them: t('key'), rich(t, 'key'), and t(`prefix.${x}`)
const CALL = /(?<![\w.$])(?:t\(|rich\(\s*t\s*,)\s*(['"])([^'"\$\s]+\.[^'"\$\s]+)\1/g;
const START = /(?<![\w.$])t\(\s*`([^`$\s]+\.[^`$\s]*)\$\{/g;

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((f) => {
    const p = join(dir, f);
    return statSync(p).isDirectory() ? files(p) : /\.tsx?$/.test(f) ? [p] : [];
  });
}

describe('namespaces', () => {
  it("every file's keys are in the namespace it imports its t from", () => {
    const wrong: string[] = [];
    for (const p of files(src)) {
      const code = readFileSync(p, 'utf8');
      const from = (['setup', 'kiln'] as const).filter((ns) => new RegExp(`from '(?:\.\./)*(?:\./)?i18n/${ns}'|from '\./${ns}'`).test(code));
      if (!from.length) continue;
      const has = (k: string) => from.some((ns) => KEYS[ns]!.has(k));
      for (const m of code.matchAll(CALL)) if (!has(m[2]!)) wrong.push(`${relative(src, p)}: ${m[2]} (${from.join('/')})`);
      for (const m of code.matchAll(START)) if (!from.some((ns) => [...KEYS[ns]!].some((k) => k.startsWith(m[1]!)))) wrong.push(`${relative(src, p)}: ${m[1]}… (${from.join('/')})`);
    }
    expect(wrong).toEqual([]);
  });
});
