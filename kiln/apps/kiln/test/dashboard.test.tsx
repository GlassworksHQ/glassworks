// @vitest-environment jsdom
import { useSyncExternalStore } from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import type { DashboardPreviews, SetupChannel, SetupState, ShardCard } from '@glassworks/setup-channel';
import { ChannelSetup } from '../src/setup/channelSetup';
import { DashboardSketch } from '../src/setup/DashboardSketch';
import { layOut, readPreviews } from '../src/setup/outline';
import { SetUp } from '../src/wizard/screens';
import { demoSession, enterDemo } from '../src/wizard/demo';
import type { Entry } from '../src/wizard/registry';
import type { Setup } from '../src/wizard/state';
import { useRouteSync } from '../src/wizard/useRouteSync';
import { demoFrame } from './s1-frame';

afterEach(cleanup);

it.each([1, 6, 30])('allows saving immediately and keeps the choice as outlines arrive for %i dashboards', async (count) => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    const state = session.store.state;
    if (state.setup.phase !== 'ha') throw new Error('Expected the dashboard picker');
    const setup = state.setup;
    const dashboards = Array.from({ length: count }, (_, i) => `Room ${i + 1}`);
    const dashboard = dashboards[0]!;
    const view = (outlines?: Record<number, string[]>) => (
      <SetUp session={session} frame={session.standard} s={{ ...state, setup: { ...setup,
        ha: { ...setup.ha, dashboard, dashboards, previews: undefined, outlines, compatibility: { [dashboard]: 0 } } } }} />
    );
    const { rerender } = render(view());
    const last = screen.getByRole('radio', { name: name => name.startsWith(`Room ${count} `) });
    const art = () => last.querySelector('svg')!;
    const fallback = art().innerHTML;
    fireEvent.click(last);
    const save = vi.spyOn(session, 'saveHa').mockResolvedValue();
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await vi.waitFor(() => expect(save).toHaveBeenCalledWith(setup.ha.url, `Room ${count}`, 'vitro'));
    rerender(view({ [count - 1]: ['w2g', 'mo', 'dp'] }));
    expect(art().innerHTML).not.toBe(fallback);
    expect(art().getAttribute('aria-hidden')).toBe('true');
    expect(art().querySelector('image, text, foreignObject')).toBeNull();
    expect(last.getAttribute('aria-checked')).toBe('true');
    expect(last.textContent).toContain(count === 1 ? 'All cards faster' : 'Not checked yet');
    for (const invalid of [[], [''], ['unknown'], ['ooooooo'], ['d', 'g', 'w', 'p'], [null], 'o']) {
      rerender(view({ [count - 1]: invalid as string[] }));
      expect(art().querySelector('linearGradient')).toBeTruthy();
    }
  } finally {
    session.close();
  }
});

it('draws a preview without a name, in the home\'s colors, and falls back for one it can\'t read', () => {
  const views = { 0: { form: 's', most: 3, groups: ['3hofro4ro4', '1tl6tl6lof'] }, 1: { form: 'm', groups: ['1gpf', '1dc6to6', '1mmf', '1wwf', '1pof', '1xof', '1bo6'] } };
  const read = (raw: unknown, old?: Record<number, string[]>) => readPreviews(raw as DashboardPreviews, old, 3);
  const good = read({ screen: [960, 480], sidebar: true, look: { page: '#17120f', card: 'url(//example.com)', primary: '#E07A3F', climate: '#f59e5b' }, views });
  expect([...good.views.keys()]).toEqual([0, 1]);
  expect([good.look.page, good.look.card, good.look.primary, good.width]).toEqual(['#17120f', read(undefined).look.card, '#E07A3F', 960]);
  for (const color of Object.values(read({ views }).look)) expect(color, 'what the panel leaves out is the brand\'s').toMatch(/var\(--/);
  for (const view of good.views.values()) {
    const { container } = render(<DashboardSketch view={view} previews={good}/>);
    expect(container.querySelector('image, text, foreignObject')).toBeNull();
    expect(container.innerHTML).toContain('#17120f');
    expect(container.innerHTML.includes('#f59e5b'), 'climate').toBe(view.form === 'm');
    expect(container.innerHTML).not.toMatch(/NaN|undefined|example/);
  }
  for (const bad of [{ form: 's', groups: ['1secret'] }, { form: 's', groups: ['5tof'] }, { form: 'x', groups: ['1tof'] }, { form: 's', groups: [] }, { form: 'b', groups: ['1', '1'] }, { form: 's', groups: ['1toO'] }, { form: 's', groups: [`1${'tof'.repeat(25)}`] },
    { form: 's', groups: ['1' + 'tof'.repeat(20), '1' + 'tof'.repeat(20)] }, 'tof', null]) expect(read({ screen: [960, 480], views: { 0: bad } }).views.size).toBe(0);
});

it('puts the cards where the panel does', () => {
  const at = (view: string[], width: number, form = 's', sidebar = false) => {
    const all = readPreviews({ screen: [width, 480], sidebar, views: { 0: { form, groups: view } } }, undefined, 1);
    return layOut(all.views.get(0)!, all);
  };
  const lefts = (cards: { x: number }[]) => new Set(cards.map(c => Math.round(c.x))).size;
  const sections = ['1tof', '1tof', '1tof'];
  expect([375, 480, 960, 1280].map(w => lefts(at(sections, w)))).toEqual([1, 1, 2, 3]);
  expect([320, 600, 960, 1280].map(w => lefts(at(Array(9).fill('1gof'), w, 'm')))).toEqual([1, 2, 3, 4]);
  expect(Math.min(...at(sections, 1280, 's', true).map(c => c.x))).toBeGreaterThan(256);
  const one = (letters: string) => at([`2${letters}`], 1280)[0]?.w ?? 0;
  expect([one('toc'), one('toj'), one('toN')].map(w => Math.round((w + 9) / (one('tof') + 9) * 24)), 'of a section two wide').toEqual([12, 18, 24]);
  expect(at(['1mmf'], 960, 'p').map(c => c.h), 'as high as the screen').toEqual([480 - 56]);
  const beside = at(['1tof', '1gof'], 960, 'b')[1];
  expect(at(['1', '1gof'], 960, 'b'), 'on the right also by itself').toEqual([beside]);
  expect(at(['1', '1gof'], 480, 'b')).toEqual(at(['1gof'], 480, 'm'));
});

it('keeps a narrow card\'s drawing on it', () => {
  const all = readPreviews({ screen: [375, 480], sidebar: false, views: { 0: { form: 's', groups: ['1go2'] }, 1: { form: 's', groups: ['1dc2'] } } }, undefined, 2);
  for (const view of all.views.values()) {
    const wide = layOut(view, all)[0]?.w ?? 0;
    const { container } = render(<DashboardSketch view={view} previews={all}/>);
    const card = container.querySelector('g[transform]')!;
    for (const bar of card.querySelectorAll('rect')) expect(Number(bar.getAttribute('x') ?? 0) + Number(bar.getAttribute('width'))).toBeLessThanOrEqual(wide);
    for (const arc of card.querySelectorAll('path[d*="A"]')) expect(2 * Number(/A([\d.]+)/.exec(arc.getAttribute('d')!)?.[1]) + 9).toBeLessThanOrEqual(wide);
    cleanup();
  }
});

it('reads the letters of an app from before 1.3.0', () => {
  const all = readPreviews(undefined, { 1: ['w2g', 'do'] }, 3);
  expect(all.views.get(1)!.groups.map(g => g.cards.map(c => c.kind).join(''))).toEqual(['wttg', 'dt']);
  expect(readPreviews(undefined, { 1: ['zz'] }, 3).views.size).toBe(0);
  const kept = (columns: string[]) => readPreviews(undefined, { 0: columns }, 1).views.get(0)?.groups.map(g => g.cards.length);
  expect(kept(['222222', '222222', '222222']), 'all 36 cards it can say').toEqual([8, 8, 8]);
  expect(kept(['222222', '22222o', '222g'])).toEqual([8, 8, 7]);
  expect(kept(['222222'])).toEqual([12]);
});

it('hints at the first visible item after fast scrolling and releases the observer on exit', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  const hint = vi.spyOn(session, 'dashboardVisible').mockImplementation(() => {});
  const disconnect = vi.fn();
  const observed: Element[] = [];
  let show!: (i: number, visible: boolean) => void;
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: (entries: Partial<IntersectionObserverEntry>[]) => void) {
      show = (i, isIntersecting) => callback([{ target: observed[i], isIntersecting }]);
    }
    observe(item: Element) { observed.push(item); }
    disconnect = disconnect;
  });
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    const state = session.store.state;
    if (state.setup.phase !== 'ha') throw new Error('Expected the dashboard picker');
    const dashboards = Array.from({ length: 30 }, (_, i) => `Room ${i + 1}`);
    const { unmount } = render(<SetUp session={session} frame={session.standard}
      s={{ ...state, setup: { ...state.setup, ha: { ...state.setup.ha, dashboards } } }} />);
    expect(observed).toHaveLength(30);
    expect(observed[24]?.textContent).toContain('Room 25');
    show(0, true);
    show(0, false);
    show(29, true);
    show(24, true);
    await vi.waitFor(() => expect(hint).toHaveBeenCalledWith(24));
    expect(hint).toHaveBeenCalledTimes(1);
    unmount();
    expect(disconnect).toHaveBeenCalled();
  } finally {
    vi.unstubAllGlobals();
    session.close();
  }
});

it('shows compatibility, keeps the dashboard choice and installs selected shards', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    function Screen() {
      const s = useSyncExternalStore(session.store.subscribe, session.store.get);
      return <SetUp session={session} frame={session.standard} s={s} />;
    }
    render(<Screen />);
    expect(screen.getByRole('radio', { name: /Default Not checked yet/ }).getAttribute('aria-checked')).toBe('true');
    expect(screen.getByRole('radio', { name: /Cameras Not checked yet/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /Energy The familiar way/ }));
    expect(screen.getByText('This one opens the familiar way.')).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /Tablet 1 card the familiar way/ }));
    expect(screen.getByText('One card here opens the familiar way.')).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /^Familiar/ }));
    expect(screen.queryByText('All cards faster')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await screen.findByRole('heading', { name: 'Add shards' });
    expect(screen.getByRole('button', { name: 'Skip for now' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /^Photos/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Add Photos' }));
    await screen.findByText(/Adding your shards/);
    await vi.waitFor(() => expect(session.store.state.setup.phase).toBe('radio'), { timeout: 3500 });
    await act(() => session.route('shards'));
    await screen.findByRole('button', { name: /^Intercom/ });
    expect(screen.queryByRole('button', { name: /^Photos/ })).toBeNull();
    await act(() => session.route('home-assistant'));
    expect((await screen.findByRole('radio', { name: /Tablet The familiar way/ })).getAttribute('aria-checked')).toBe('true');
  } finally {
    session.close();
  }
}, 10_000);

it('follows a saved dashboard as its name resolves until the user picks another one', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    const state = session.store.state;
    if (state.setup.phase !== 'ha') throw new Error('Expected the dashboard picker');
    const setup = state.setup;
    const view = (dashboard: string, dashboards: string[]) => (
      <SetUp session={session} frame={session.standard}
        s={{ ...state, setup: { ...setup, ha: { ...setup.ha, dashboard, dashboards } } }} />
    );
    const { rerender } = render(view('Custom', ['Default', 'Custom']));
    rerender(view('Tablet', ['Default', 'Tablet']));
    expect(screen.getByRole('radio', { name: /^Tablet/ }).getAttribute('aria-checked')).toBe('true');
    fireEvent.click(screen.getByRole('radio', { name: /^Default/ }));
    rerender(view('Tablet', ['Default', 'Tablet', 'Energy']));
    expect(screen.getByRole('radio', { name: /^Default/ }).getAttribute('aria-checked')).toBe('true');
    expect(screen.getByRole('status').textContent).toContain('Home Assistant chooses');
  } finally {
    session.close();
  }
});

it('preserves unsaved dashboard and display mode across Back to Wi-Fi and return', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    function Screen() {
      const s = useSyncExternalStore(session.store.subscribe, session.store.get);
      return <SetUp session={session} frame={session.standard} s={s} />;
    }
    render(<Screen />);
    fireEvent.click(screen.getByRole('radio', { name: /^Familiar/ }));
    fireEvent.click(screen.getByRole('radio', { name: /^Tablet/ }));
    await act(() => session.route('wifi'));
    await act(() => session.route('home-assistant'));
    expect((await screen.findByRole('radio', { name: /^Familiar/ })).getAttribute('aria-checked')).toBe('true');
    expect(screen.getByRole('radio', { name: /^Tablet/ }).getAttribute('aria-checked')).toBe('true');
  } finally {
    session.close();
  }
});

it('does not bounce back to Shards when navigating Back to Home Assistant via useRouteSync', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    await act(() => session.route('shards'));
    const entry: Entry = { name: 'aqara-s1-plus', session, base: '/aqara-s1-plus', demo: 'dashboard' };
    const navs: string[] = [];
    const nav = {
      push: (u: string) => { navs.push(`push ${u}`); },
      replace: (u: string) => { navs.push(`replace ${u}`); },
    };
    function Harness({ path }: { path: string }) {
      useRouteSync(entry, path, nav, () => entry);
      return null;
    }
    const { rerender } = render(<Harness path="/aqara-s1-plus/set-up/shards" />);
    navs.length = 0;
    await act(async () => { rerender(<Harness path="/aqara-s1-plus/set-up/home-assistant" />); });
    await vi.waitFor(() => expect(session.store.state.setup.phase).toBe('ha'));
    expect(navs).toEqual([]);
  } finally {
    session.close();
  }
});

it('reconnects dead sockets on shards() and refreshes offered shards after partial failure', async () => {
  const photos: ShardCard = { id: 'photos', name: 'Photos', description: 'Photos', uses: ['network'] };
  const intercom: ShardCard = { id: 'intercom', name: 'Intercom', description: 'Intercom', uses: ['network'] };
  const makeState = (shards: ShardCard[]): SetupState => ({
    online: true,
    ha: { url: 'http://homeassistant.local:8123', signedIn: true, dashboards: ['Default'], dashboard: 'Default', engine: 'vitro' },
    radio: { mode: 'off', status: '', options: [], helper: false },
    shards,
  });

  let phase: Setup = { phase: 'waiting', note: '' };
  const currentPhase = (): Setup => phase;
  let opens = 0;
  let remaining: ShardCard[] = [photos, intercom];
  let failInstalls = 0;
  const open = async () => {
    opens += 1;
    const n = opens;
    const ch = {
      state: makeState([photos, intercom]),
      getState: vi.fn(async () => {
        if (n === 1) throw new Error('socket closed after setHa restart');
        const st = makeState(remaining);
        ch.state = st;
        return st;
      }),
      installShards: vi.fn(async () => {
        if (failInstalls > 0) {
          failInstalls -= 1;
          remaining = [intercom];
          throw new Error('Intercom download failed');
        }
        remaining = [];
        const st = makeState([]);
        ch.state = st;
        return st;
      }),
      close: vi.fn(async () => {}),
    };
    return ch as unknown as SetupChannel;
  };

  const setup = new ChannelSetup({
    open,
    here: () => true,
    phase: () => phase,
    show: (next) => { phase = next; },
    unreachable: () => { throw new Error('unexpected unreachable'); },
    has: (s) => s === 'shards',
    done: () => {},
    app: async () => undefined,
  });

  // 1. Entering shards() after a dead socket reconnects and gets fresh state.
  await setup.shards();
  expect(opens).toBe(2);
  expect(currentPhase().phase).toBe('shards');

  // 2. Partial install failure followed by another failed retry updates phase.shards to remaining only.
  failInstalls = 2;
  await setup.installShards(['photos', 'intercom']);
  expect(currentPhase().phase).toBe('shards');
  await setup.installShards(['photos', 'intercom']);
  const afterRetry = currentPhase();
  if (afterRetry.phase !== 'shards') throw new Error('Expected shards phase');
  expect(afterRetry.shards.map((c) => c.id)).toEqual(['intercom']);
  expect(afterRetry.error).toContain('Intercom download failed');

  // 3. Re-entering shards() fetches fresh remaining shards rather than cached state.
  await setup.shards();
  const afterReenter = currentPhase();
  if (afterReenter.phase !== 'shards') throw new Error('Expected shards phase');
  expect(afterReenter.shards.map((c) => c.id)).toEqual(['intercom']);
  expect(afterReenter.error).toBeUndefined();
});
