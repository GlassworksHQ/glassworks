// The engines a frame's app carries (frames/README.md#engines): every frame lists them, one default, and an engine that
// isn't released to a frame's panels, or has no result there, keeps its Clarity grade off glassworks.dev (`published: false`).
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { ENGINE_IDS, engineProblems, enginePublished, keyProblems, type FrameDesign } from '../src';

const FRAMES = join(__dirname, '../../../frames');
const ids = readdirSync(FRAMES, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name);
const read = (id: string) => JSON.parse(readFileSync(join(FRAMES, id, 'design', 'frame.json'), 'utf8')) as FrameDesign;

describe('engines', () => {
  it.each(ids)('%s: lists its engines and the one the app starts on first use', (id) => {
    const f = read(id);
    expect(engineProblems(f)).toEqual([]);
    expect(keyProblems(f)).toEqual([]);
    expect(f.engines?.find((e) => e.default)?.id).toBe(id === 'shelly-wall-display-x1i' ? 'vitro' : 'web');
  });

  // Vitro ships in 1.1: its grade is published on the frames with a committed Vitro result, and stays
  // off the site on every other frame until one is measured and published.
  const vitroMeasured = (id: string) => existsSync(join(FRAMES, id, 'clarity', 'vitro', 'clarity.json'));
  const VITRO_PUBLISHED = ['aqara-s1-plus', 'dahua-vth5341g', 'google-pixel-tablet', 'lululemon-mirror', 'shelly-wall-display-x2i', 'shelly-wall-display-xl', 'sonoff-nspanel-pro-120'];

  it.each(ids)('%s: Vitro is in beta, and its Clarity grade is published only with a committed Vitro result', (id) => {
    const f = read(id);
    const published = VITRO_PUBLISHED.includes(id);
    expect(f.engines?.find((e) => e.id === 'vitro')).toMatchObject({ id: 'vitro', maturity: 'beta', published });
    expect(enginePublished(f, 'vitro')).toBe(published);
    if (published) expect(vitroMeasured(id), `${id}: Vitro published with no clarity/vitro/clarity.json`).toBe(true);
    expect(enginePublished(f, 'web')).toBe(true);
  });

  it('frames without a committed Vitro Clarity result keep Vitro unpublished', () => {
    expect(enginePublished(read('lululemon-mirror'), 'vitro')).toBe(true);
    expect(enginePublished(read('generic-android'), 'vitro')).toBe(false);
  });

  it.each(ids)('%s: a Clarity result for each engine only in that engine\'s folder, for an engine it lists', (id) => {
    const folder = join(FRAMES, id, 'clarity');
    if (!existsSync(folder)) return;
    const engines = readdirSync(folder, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name);
    const listed = (read(id).engines ?? []).map((e) => e.id as string);
    expect(engines.filter((e) => !listed.includes(e)), 'clarity/<engine> folders for engines frame.json doesn\'t list').toEqual([]);
    expect(engines.filter((e) => !(ENGINE_IDS as readonly string[]).includes(e)), 'clarity/<engine>: not an engine').toEqual([]);
  });

  it('a frame without engines, or an unknown engine, fails', () => {
    expect(engineProblems({})).toEqual(['engines: list the engines its app carries, e.g. [{ "id": "web", "default": true }]']);
    expect(engineProblems({ engines: [] })).toEqual(['engines: list the engines its app carries, e.g. [{ "id": "web", "default": true }]']);
  });

  it('can start on an unpublished beta without changing which grade is public', () => {
    const f = { engines: [{ id: 'web' }, { id: 'vitro', default: true, maturity: 'beta', published: false }] } satisfies Pick<FrameDesign, 'engines'>;
    expect(engineProblems(f)).toEqual([]);
    expect(enginePublished(f, 'web')).toBe(true);
    expect(enginePublished(f, 'vitro')).toBe(false);
  });

  it.each([
    ['no default', [{ id: 'web' }], ['engines: exactly one is the default, not 0']],
    ['two defaults', [{ id: 'web', default: true }, { id: 'vitro', default: true }], ['engines: exactly one is the default, not 2']],
    ['an unknown engine', [{ id: 'web', default: true }, { id: 'servo' }], ['engines[1].id: should be one of web, vitro']],
    ['an engine twice', [{ id: 'web', default: true }, { id: 'web' }], ['engines[1].id: web is listed twice']],
    ['an unknown maturity', [{ id: 'web', default: true }, { id: 'vitro', maturity: 'preview' }], ['engines[1].maturity: should be beta or labs, or left out for stable']],
    ['a published that isn\'t a boolean', [{ id: 'web', default: true }, { id: 'vitro', published: 'no' }], ['engines[1].published: should be false, or left out']],
    ['no web engine', [{ id: 'vitro', default: true }], ["engines: list web for the frame's Clarity grade"]],
    ['a default in Labs', [{ id: 'web' }, { id: 'vitro', default: true, maturity: 'labs' }], ['engines[1]: a Labs experiment cannot be the default']],
    ['web in beta', [{ id: 'web', maturity: 'beta' }, { id: 'vitro', default: true }], ["engines[0]: web supplies the frame's Clarity grade, so it is stable and published"]],
    ['unpublished web', [{ id: 'web', published: false }, { id: 'vitro', default: true }], ["engines[0]: web supplies the frame's Clarity grade, so it is stable and published"]],
    ['a stray field', [{ id: 'web', default: true, grade: 'A' }], ['engines[0].grade: not an engine field']],
  ])('fails %s', (_, engines, why) => {
    expect(engineProblems({ engines } as unknown as FrameDesign)).toEqual(why);
  });
});
