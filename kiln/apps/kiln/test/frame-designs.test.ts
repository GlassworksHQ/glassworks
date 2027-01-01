// Each frame's design data (frames/<id>/design/frame.json, format in frames/README.md): Kiln lists
// every frame folder, the data is complete, and the 3D mockup draws from it.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { ABIS, PANE_IDS, RATING_KEYS, creditProblems, engineProblems, framePanes, geometry, isCapability, isPaneAlias, keyProblems, kindProblems, testedProblems, type FrameDesign } from '@glassworks/frame-card';
import { CLARITY, FRAMES, MEASURED, RENDERS, VITRO_CLARITY, VITRO_MEASURED } from '../src/frames/catalog';

const frames = fileURLToPath(new URL('../../../../frames', import.meta.url));
const folders = readdirSync(frames, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name);
/** geometry() shades the sides by mixing two of these, so they must be #rrggbb */
const COLOUR = /^#[0-9a-f]{6}$/i;
const read = (id: string) => JSON.parse(readFileSync(join(frames, id, 'design', 'frame.json'), 'utf8')) as FrameDesign;

/** A WebP's pixel size, from its first chunk (VP8, VP8L or VP8X), or undefined if it isn't one. */
function webpSize(b: Buffer): { width: number; height: number } | undefined {
  if (b.toString('ascii', 0, 4) !== 'RIFF' || b.toString('ascii', 8, 12) !== 'WEBP') return undefined;
  const chunk = b.toString('ascii', 12, 16);
  if (chunk === 'VP8 ') return { width: b.readUInt16LE(26) & 0x3fff, height: b.readUInt16LE(28) & 0x3fff };
  if (chunk === 'VP8L') {
    const v = b.readUInt32LE(21);
    return { width: (v & 0x3fff) + 1, height: ((v >> 14) & 0x3fff) + 1 };
  }
  if (chunk === 'VP8X') return { width: b.readUIntLE(24, 3) + 1, height: b.readUIntLE(27, 3) + 1 };
  return undefined;
}
/** The size render.mjs draws a frame without one screen at (a common 10" tablet). */
const TABLET = { width: 1920, height: 1200 };

describe('frame designs', () => {
  it('has design data for every frame folder', () => {
    const missing = folders.filter((d) => !existsSync(join(frames, d, 'design', 'frame.json')));
    expect(missing, 'frames/<id> without design/frame.json').toEqual([]);
  });

  it('lists every frame that has design data, in Kiln\'s catalog', () => {
    expect(folders.length).toBeGreaterThanOrEqual(2);
    expect(FRAMES.map((f) => f.id).sort()).toEqual([...folders].sort());
  });

  it.each(folders)('%s: complete, named after its folder, and drawable', (id) => {
    const f = read(id);
    expect(f.id).toBe(id);
    for (const k of ['name', 'summary'] as const) expect(f[k], k).toMatch(/\S/);
    expect(['planned', 'development', 'alpha', 'beta', 'stable']).toContain(f.status);
    if (f.brand !== undefined) expect(f.name.startsWith(`${f.brand} `), `brand "${f.brand}" starts name "${f.name}"`).toBe(true);
    if (f.tagline !== undefined) {
      expect(f.tagline, 'tagline').toMatch(/\S/);
      expect(f.tagline.length, 'tagline: at most 50 characters (glassworks.dev\'s pnpm brand checks the drawn width)').toBeLessThanOrEqual(50);
    }
    expect(Object.keys(f.ratings).sort()).toEqual([...RATING_KEYS].sort());
    expect(creditProblems(f), 'credits (frames/README.md#credits)').toEqual([]);
    expect(kindProblems(f, folders.map(read)), 'kind (frames/README.md)').toEqual([]);
    expect(testedProblems(f), 'tested (frames/README.md#who-tested-it)').toEqual([]);
    expect(keyProblems(f), 'fields (frames/README.md#designframejson)').toEqual([]);
    expect(engineProblems(f), 'engines (frames/README.md#engines)').toEqual([]);
    // it rates only panes that exist (by id or an old alias); every other pane is worked out, with a reason (#231)
    expect(Object.keys(f.panes).filter((k) => !PANE_IDS.includes(k) && !isPaneAlias(k)), 'panes rated that the app has no pane for').toEqual([]);
    expect((f.provides ?? []).filter((c) => !isCapability(c)), 'provides: unknown capability words').toEqual([]);
    for (const p of framePanes(f)) {
      expect(p.support, p.pane.id).toBeTruthy();
      if (p.derived) expect(p.reason, `${p.pane.id}: a derived rating says why`).toMatch(/\S/);
    }
    expect(f.abis?.length, 'abis').toBeGreaterThan(0);
    expect(f.abis?.filter((a) => !(ABIS as readonly string[]).includes(a)), 'abis Android doesn\'t name').toEqual([]);
    expect(new Set(f.abis).size, 'abis listed twice').toBe(f.abis?.length);
    expect([undefined, true], 'dock: true, or left out').toContain(f.dock);
    if (f.recovery) expect(existsSync(join(frames, id, 'design', f.recovery)), f.recovery).toBe(true);
    // Kiln's route is the frame's installer.json route: /<id>, or the one it had before frames were data (/android)
    if (f.kiln) expect(f.kiln).toBe(JSON.parse(readFileSync(join(frames, id, 'design', 'installer.json'), 'utf8')).route);
    if (f.kiln) expect(f.install.href, 'install.href on a frame Kiln installs').toBeUndefined();
    const sides = (s?: { dark: string; light: string }) => (s ? [s.dark, s.light] : []);
    const partColours = (f.model.parts ?? []).flatMap((p) => {
      if (p.kind === 'tube') return [p.color, ...(p.dark ? [p.dark.color] : [])];
      if (p.kind === 'button') return [p.color, p.ring, p.dark?.color, p.dark?.ring].filter((c): c is string => Boolean(c));
      if (p.kind === 'lens') return [p.color, p.ring, p.dark?.color, p.dark?.ring].filter((c): c is string => Boolean(c));
      if (p.kind === 'pedestal') {
        return [
          ...sides(p.sides),
          ...(p.dark ? sides(p.dark.sides) : []),
          ...sides(p.foot?.sides),
          ...sides(p.foot?.dark?.sides),
        ];
      }
      if (p.kind === 'pod') {
        return [
          ...sides(p.sides),
          ...(p.dark ? sides(p.dark.sides) : []),
          ...(p.caps ?? []).flatMap((c) => [c.color, ...(c.dark ? [c.dark.color] : [])]),
        ];
      }
      return [...sides(p.sides), ...(p.dark ? sides(p.dark.sides) : [])];
    });
    const { mat } = f.model;
    const matColours = [mat?.color, mat?.dark?.color, mat?.groove?.color, mat?.groove?.dark?.color].filter((c): c is string => Boolean(c));
    if (mat) expect(mat.rim + Math.max(mat.groove?.width ?? 0, mat.lip ?? 0), 'the mat\'s moulding, groove and lip fit in the bezel').toBeLessThan(f.model.bezel);
    const night = f.model.dark;
    const darkColours = [...(night?.face ? [night.face] : []), ...sides(night?.sides)];
    expect([...sides(f.model.sides), ...(f.model.face ? [f.model.face] : []), ...matColours, ...partColours, ...darkColours].filter((c) => !COLOUR.test(c)), 'colours').toEqual([]);
    // a dark look names only colours it changes (frames/README.md, `dark`)
    if (night) expect(Object.keys(night).filter((k) => k !== 'face' && k !== 'sides'), 'model.dark: only face and sides').toEqual([]);
    for (const aspect of [2, 0.8]) {
      const g = geometry(f.model, aspect);
      expect(g.faces.length).toBeGreaterThan(0);
      expect(JSON.stringify(g)).not.toMatch(/NaN|Infinity/);
    }
  });

  it.each(folders)('%s: a render of the showcase dashboard at its screen size, shown on its card', (id) => {
    const f = read(id);
    expect(f.render, 'frame.json render').toBe('render.webp');
    const b = readFileSync(join(frames, id, 'design', f.render!));
    const { width, height } = f.display ?? TABLET;
    expect(webpSize(b)).toEqual({ width, height });
    expect(b.length, 'bytes').toBeLessThan(80 * 1024);
    expect(RENDERS[id], 'Kiln imports it').toMatch(/render/);
  });

  it('the S1, the Mirror, generic Android and the Pixel Tablet are stable, all installable from Kiln', () => {
    expect(read('aqara-s1-plus')).toMatchObject({ status: 'stable', kiln: '/aqara-s1-plus', recovery: 'recovery.json' });
    expect(read('aqara-s1-plus').abis, 'the S1 runs a 32-bit userspace').toEqual(['armeabi-v7a']);
    expect(read('lululemon-mirror')).toMatchObject({ status: 'stable', kiln: '/lululemon-mirror' });
    expect(read('generic-android')).toMatchObject({ status: 'stable', kiln: '/android' });
    // a tested device: stable, with no route of its own; it installs as its base, generic Android (kilnRoute)
    expect(read('google-pixel-tablet')).toMatchObject({ status: 'stable', base: 'generic-android' });
    expect(read('google-pixel-tablet').kiln).toBeUndefined();
  });

  it('knows which frames have a Clarity result and derives a grade or status for each', () => {
    const measured = folders.filter((d) => existsSync(join(frames, d, 'clarity', 'clarity.json')));
    expect([...MEASURED].sort(), 'change PUBLISHED_CLARITY in packages/frames/src/catalog.ts').toEqual(measured.sort());
    for (const id of measured) {
      const c = CLARITY[id];
      expect(c, id).toBeDefined();
      if (c?.state === 'graded') {
        expect(c.grade, id).toMatch(/^(A\+|[A-E])$/);
        expect(c.meaning, id).toMatch(/\S/);
      } else {
        expect(['re-measure', 'not-comparable']).toContain(c?.state);
        expect(c?.why, id).toMatch(/\S/);
      }
    }
  });

  it.each([
    ['dahua-vth5341g', 'A'],
    ['sonoff-nspanel-pro-120', 'C'],
  ])('shows the Vitro result for %s while its web grade is pending', (id, grade) => {
    expect(CLARITY[id]).toBeUndefined();
    expect(VITRO_CLARITY[id]).toMatchObject({ state: 'graded', grade, provisional: false });
  });

  it('knows which frames have a Vitro Clarity result, and shows it only where frame.json publishes it', () => {
    const measured = folders.filter((d) => existsSync(join(frames, d, 'clarity', 'vitro', 'clarity.json')));
    expect([...VITRO_MEASURED].sort(), 'change VITRO_SUMMARIES in packages/frames/src/catalog.ts').toEqual(measured.sort());
    for (const id of Object.keys(VITRO_CLARITY)) {
      const vitro = read(id).engines?.find((e) => e.id === 'vitro');
      expect(vitro, id).toBeDefined();
      expect(vitro?.published, `${id}: Vitro's grade shown while frame.json says published: false`).not.toBe(false);
    }
  });
});
