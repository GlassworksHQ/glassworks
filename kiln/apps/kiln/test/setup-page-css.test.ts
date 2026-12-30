// The panel's own setup page (#34) takes the panel's colours (#63) in lan/lan.css: a main button in ink (white at
// night), sky and violet where Kiln's steps read ember (docs/branding.md: ember is Kiln's only), and only the
// brand's tokens. Kiln's wizard never loads this file, so its own look (css.test.ts) stays as it is.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

describe('lan.css', () => {
  const css = readFileSync(new URL('../lan/lan.css', import.meta.url), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const decls = (selector: string) => [...css.matchAll(/(?<=^|\})\s*([^{}]+?)\s*\{([^}]*)\}/g)]
    .filter((m) => m[1] === selector)
    .map((m) => Object.fromEntries(m[2]!.split(';').map((d) => d.split(':').map((x) => x.trim())).filter(([k]) => k)));

  it('points the ember Kiln\'s steps read at sky and violet, and their main button is ink', () => {
    expect(decls(':root').find((d) => d['--ember-a'])).toMatchObject({ '--ember-a': 'var(--sky)', '--ember-b': 'var(--violet)', '--lamp-a': 'var(--sky)', '--lamp-b': 'var(--violet)' });
    expect(decls('.btn.ember')[0]).toMatchObject({ background: 'var(--fg)', color: 'var(--bg)' });
  });

  it('follows the device\'s light or dark setting: the ground stays the brand\'s, in both', () => {
    expect(css).not.toMatch(/--(bg|fg|glass|edge|muted):/);
    expect(decls(':root')[0]).toMatchObject({ 'color-scheme': 'light dark' });
    expect(readFileSync(new URL('../lan/index.html', import.meta.url), 'utf8')).toContain('name="color-scheme" content="light dark"');
  });

  it('the keyboard\'s focus ring is sky ink, at least 3:1 on the ground by day and at night', () => {
    expect(decls(':focus-visible')).toEqual([{ 'outline-color': 'var(--ink-sky)' }]);
    const tokens = readFileSync(new URL('../../../packages/brand/src/tokens.css', import.meta.url), 'utf8').split('prefers-color-scheme: dark');
    expect(tokens).toHaveLength(2);
    for (const theme of tokens) {
      const colours = new Map([...theme.matchAll(/--([a-z-]+): #([0-9a-f]{6});/g)].map((m) => [m[1]!, m[2]!]));
      const light = (name: string) => {
        const hex = colours.get(name)!;
        const [r, g, b] = [0, 2, 4].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4)) as [number, number, number];
        return 0.2126 * r + 0.7152 * g + 0.0722 * b + 0.05;
      };
      const [ring, ground] = [light('ink-sky'), light('bg')];
      expect(Math.max(ring, ground) / Math.min(ring, ground)).toBeGreaterThan(3);
    }
  });

  it('copies no colour by hand', () => {
    expect(css.match(/#[0-9a-f]{3,8}\b|\brgba?\(|\bhsla?\(/gi)).toBeNull();
  });
});
