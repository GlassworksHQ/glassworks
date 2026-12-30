// The keyboard's focus ring, in Kiln and on the panel's setup page (lan/lan.css is built on globals.css): sky on the
// night ground, but by day sky is under 2:1, so it is the brand's sky ink, which is dark by day. Manage: ManageCssTest.
import { globSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';

const app = fileURLToPath(new URL('..', import.meta.url));
const read = (path: string) => readFileSync(path, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const tokens = read(fileURLToPath(new URL('../../../packages/brand/src/tokens.css', import.meta.url))).split('prefers-color-scheme: dark');

it('every ring is sky ink, or the ink of the text; only the guide that stays dark by day keeps sky', () => {
  const rings = globSync(['src/**/*.css', 'lan/*.css'], { cwd: app }).flatMap((file) =>
    [...read(app + file).matchAll(/([^{}]+)\{[^{}]*?outline(?:-color)?:[^;{}]*var\((--[\w-]+)\)/g)].map((m) => `${m[1]!.trim()} ${m[2]!}`));
  expect(rings.filter((r) => !/ --(?:ink-sky|fg)$/.test(r))).toEqual(['.recview > .guide-controls :focus-visible --sky']);
  expect(rings).toContain(':focus-visible --ink-sky');
});

it('it stands out from the ground by at least 3:1, by day and at night', () => {
  expect(tokens).toHaveLength(2);
  const [day, night] = tokens.map((theme) => new Map([...theme.matchAll(/--([a-z0-9-]+): #([0-9a-f]{6});/g)].map((m) => [m[1]!, m[2]!])));
  const light = (hex: string) => {
    const [r, g, b] = [0, 2, 4].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4)) as [number, number, number];
    return 0.2126 * r + 0.7152 * g + 0.0722 * b + 0.05;
  };
  const contrast = (x: string, y: string) => Math.max(light(x), light(y)) / Math.min(light(x), light(y));
  for (const theme of [day!, night!]) for (const ground of ['bg', 'bg-2']) expect(contrast(theme.get('ink-sky')!, theme.get(ground)!)).toBeGreaterThan(3);
  expect(contrast(day!.get('sky')!, day!.get('night')!)).toBeGreaterThan(3); // the guide's
  expect(contrast(day!.get('sky')!, day!.get('bg')!)).toBeLessThan(2); // why it isn't sky by day
});
