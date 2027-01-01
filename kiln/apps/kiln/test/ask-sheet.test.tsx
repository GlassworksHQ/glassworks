// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/shelly-wall-display-xl" }
// The "your turn" sheet in two columns: what to do on the left; on the right what the browser's list looks like, or the
// help in its place. jsdom has no layout, so the widths and heights here are the style sheet's own rules; the sizes in Chrome
// (no scrolling at 1366x641 in all nine languages, the button at the same pixel) were measured when it was made.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { FrameWords, KilnFrame } from '@glassworks/kiln-core';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { KILN } from '@glassworks/frames/kiln';
import { kilnFrame as xl } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnFrame as mirror } from '@glassworks/lululemon-mirror-installer/kiln';
import { standardOf, standardOfDevice } from '../src/standard/frame';
import { registry } from '../src/wizard/registry';
import { YourTurn } from '../src/wizard/screens';
import { android, androidStandard } from './android-frame';
import { page } from './faults/firstStart';

beforeEach(() => {
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.useFakeTimers(); localStorage.clear(); sessionStorage.clear();
});
afterEach(() => { cleanup(); registry.clear(); vi.useRealTimers(); });

const sheet = () => screen.getByRole('dialog');
const drawing = () => sheet().querySelector<HTMLElement>('.ask-mock');
const button = (name: string) => within(sheet()).getByRole('button', { name });
type Kind = 'fastboot' | 'adb' | 'connect';

/** The sheet for one ask, on its own. `pick`: what the browser's list does with the click. */
function ask(kind: Kind, o: { frame?: KilnFrame; asks?: Partial<FrameWords['asks']>; the?: string; named?: boolean; pick?: () => Promise<unknown> } = {}) {
  const s = page({ on: [] });
  act(() => { void s.asks.open(kind, o.pick ?? (() => new Promise(() => {})), new AbortController().signal).catch(() => {}); });
  const show = () => <YourTurn s={s.store.state} session={s} asks={(o.asks ?? o.frame?.asks ?? {}) as never} the={o.the ?? o.frame?.the} frame={o.frame} named={o.named} />;
  const r = render(show());
  return { s, again: () => { r.rerender(show()); } };
}

/** the panels Kiln writes to: the ones with a sheet for each of the three asks */
const ASKING = Object.keys(KILN).filter((id) => (INSTALLERS[id] as { words?: unknown }).words);

describe('the drawing of the browser\'s list', () => {
  it('is for eight panels', () => { expect(ASKING).toHaveLength(8); });

  it('marks the panel\'s name, for the eyes only: the words beside it say the same', () => {
    ask('adb', { frame: xl });
    expect(drawing()!.textContent).toContain(xl.asks.adb.pick);
    expect(drawing()!.getAttribute('aria-hidden')).toBe('true');
    expect(sheet().textContent).toContain('Your browser shows a list of devices. Pick the panel, then click Connect.');
    expect(sheet().querySelector('.confirm-pick')!.textContent).toBe(`Pick this in the list${xl.asks.adb.pick}`);
  });

  it('gives its place to the help, and comes back', () => {
    ask('adb', { frame: xl });
    fireEvent.click(button('I don’t see my panel'));
    expect(drawing()).toBeNull();
    expect(screen.getByRole('list', { name: 'What to do' })).toBeTruthy();
    expect(sheet().querySelector('.confirm-pick')!.textContent).toContain(xl.asks.adb.pick); // the name to look for stays
    fireEvent.click(button('I don’t see my panel'));
    expect(drawing()).toBeTruthy();
  });

  it.each(ASKING.flatMap((id) => (['fastboot', 'adb', 'connect'] as const).map((kind) => [id, kind] as const)))('%s, %s: one name, or no drawing', async (id, kind) => {
    const words = (INSTALLERS[id] as { words?: FrameWords }).words!;
    ask(kind, { asks: words.asks, the: 'the panel', named: true });
    const { pick } = words.asks[kind];
    // the Mirror 1.1 is listed under two names in turn: a drawing could only show one that isn't there
    if (id === 'lululemon-mirror-1.1' && kind === 'fastboot') { expect(pick).toContain(' / '); expect(drawing()).toBeNull(); } else {
      expect(pick).not.toContain(' / ');
      expect(drawing()!.textContent).toContain(pick);
    }
    expect(sheet().querySelector('.confirm-pick code')!.textContent).toBe(pick);
  });

  it('isn\'t there for a device Kiln only knows by what people call it', () => {
    const tablet = androidStandard(android.apps[0]!, undefined, 'SM-X200');
    expect(tablet.listed).toBeFalsy();
    ask('connect', { asks: { connect: tablet.connect }, the: tablet.the, named: !!tablet.listed });
    expect(drawing()).toBeNull();
    expect(sheet().className).not.toMatch(/turnTwo/);
    expect(sheet().textContent).toContain('SM-X200');
  });

  it('a wizard\'s frame and the original Mirror have the name their list shows', () => {
    expect(standardOf(xl).listed).toBe(true);
    expect(standardOfDevice(mirror)).toMatchObject({ listed: true, connect: { pick: 'Android' } });
  });
});

describe('the button', () => {
  /** everything from the top of the sheet down to the button, as it's drawn */
  const above = () => {
    const now = button('Pick the panel').parentElement!;
    return [...now.children].slice(0, [...now.children].indexOf(button('Pick the panel')) + 1).map((e) => e.outerHTML.replace(/ aria-describedby="[^"]*"/, '')).join('');
  };

  it('has the same above it with the help open, after nothing was picked, and while the list is open', async () => {
    let close = (_: Error) => {};
    const t = ask('adb', { frame: xl, pick: () => new Promise((_, no) => { close = no; }) });
    const before = above();
    fireEvent.click(button('I don’t see my panel'));
    expect(above()).toBe(before);
    fireEvent.click(button('I don’t see my panel'));
    fireEvent.click(button('Pick the panel'));
    t.again();
    expect(above().replace(' disabled=""', '')).toBe(before);
    await act(async () => { close(new Error('no panel selected')); await Promise.resolve(); });
    t.again();
    expect(screen.getByRole('alert').textContent).toContain('Nothing was picked.');
    expect(screen.getByRole('list', { name: 'What to do' })).toBeTruthy();
    expect(above()).toBe(before);
  });

  it('is read with the line under it, until the help says it', () => {
    ask('adb', { frame: xl });
    const note = () => document.getElementById(button('Pick the panel').getAttribute('aria-describedby') ?? '')?.textContent;
    expect(note()).toContain('That’s fine. Pick the panel, and Kiln goes on.');
    expect(note()).toContain('put it on its powered wall base with USB-C still connected');
    fireEvent.click(button('I don’t see my panel'));
    expect(note()).toBeUndefined();
  });
});

it('Tab goes down the left column, then into the help, and Escape closes nothing', () => {
  ask('adb', { frame: xl });
  fireEvent.click(button('I don’t see my panel'));
  const order = [...sheet().querySelectorAll<HTMLElement>('button, a[href], input, [tabindex]')].filter((e) => e.tabIndex >= 0).map((e) => e.textContent);
  expect(order).toEqual(['Pick the panel', 'I don’t see my panel', 'Finish later', 'Home screen', 'A message that it’s starting', 'Startup logo', 'Blank screen']);
  fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
  expect(screen.getByRole('list', { name: 'What to do' })).toBeTruthy();
});

describe('its room', () => {
  const css = readFileSync(join(process.cwd(), 'src/wizard/screens.module.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  /** the style sheet's blocks with a condition that talks about the sheet, by their condition */
  const blocks = [...css.matchAll(/@media ([^{]+)\{((?:[^{}]*\{[^{}]*\})*)\s*\}/g)].filter((m) => /\.turn(Sheet|Two|Help)/.test(m[2]!)).map((m) => [m[1]!.trim(), m[2]!] as const);
  const base = blocks.reduce((rest, [, body]) => rest.replace(body, ''), css);

  it('two columns only where there is room for them: one in a narrow window, without the drawing', () => {
    expect(blocks.map(([c]) => c)).toEqual(['(min-width: 1000px)', '(min-width: 1000px) and (prefers-reduced-motion: no-preference)']);
    expect(blocks[0]![1]).toMatch(/\.turnTwo \.turnCols \{[^}]*grid-template-columns: 400px minmax\(0, 1fr\)/);
    expect(base).not.toMatch(/\.turnTwo/);
    expect(base).toMatch(/\.turnPicture \{ display: none; \}/);
  });

  it('nothing moves for someone who asked for less motion', () => {
    for (const [condition, body] of blocks) if (/animation|transition/.test(body)) expect(condition).toContain('prefers-reduced-motion: no-preference');
  });

  it('hangs from one place, with room for the help at its tallest in a laptop\'s window', () => {
    // the longest, German on the S1 Plus with an answer open: 593 px at 1366x641, 605 from 768 px on
    const rule = /--top: max\(var\(--bars, 0px\) \+ (\d+)px, min\(\(100dvh - var\(--tall\)\) \/ 2, 100dvh - var\(--tall\) - (\d+)px\)\)/.exec(blocks[0]![1])!;
    const tall = Number(/\.turnTall \{ --tall: (\d+)px/.exec(blocks[0]![1])![1]);
    const top = (h: number) => Math.max(Number(rule[1]), Math.min((h - tall) / 2, h - tall - Number(rule[2])));
    for (const [h, need] of [[641, 593], [720, 593], [768, 603], [900, 605], [1080, 605]] as const) expect(h - top(h) - 16, String(h)).toBeGreaterThanOrEqual(need);
    expect(top(900)).toBe(180); // in the middle, not at the top
    expect(blocks[0]![1]).toMatch(/max-height: calc\(100dvh - var\(--top\) - 16px\) !important/); // gather.css has one for every sheet
  });

  it('starts below the strips at the top of the window, however high they are or become', () => {
    let grown = () => {};
    globalThis.ResizeObserver = class { constructor(f: () => void) { grown = f; } observe() {} disconnect() {} } as never;
    const bars = document.body.appendChild(Object.assign(document.createElement('div'), { className: 'kiln-top-bars' }));
    let height = 58;
    Object.defineProperty(bars, 'offsetHeight', { get: () => height });
    const room = () => sheet().style.getPropertyValue('--bars');
    try {
      ask('adb', { frame: xl });
      act(grown);
      expect(room()).toBe('58px');
      height = 120;
      act(grown);
      expect(room()).toBe('120px');
    } finally { bars.remove(); }
  });
});
