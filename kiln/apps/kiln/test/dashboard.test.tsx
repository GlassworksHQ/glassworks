// @vitest-environment jsdom
import { useSyncExternalStore } from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import type { SetupChannel, SetupState, ShardCard } from '@glassworks/setup-channel';
import { ChannelSetup } from '../src/setup/channelSetup';
import { SetUp } from '../src/wizard/screens';
import { demoSession, enterDemo } from '../src/wizard/demo';
import type { Entry } from '../src/wizard/registry';
import type { Setup } from '../src/wizard/state';
import { useRouteSync } from '../src/wizard/useRouteSync';
import { demoFrame } from './s1-frame';

afterEach(cleanup);

it('shows compatibility, keeps the dashboard choice and installs selected shards', async () => {
  const session = demoSession(demoFrame, 'dashboard');
  try {
    await enterDemo(session, demoFrame, 'dashboard');
    function Screen() {
      const s = useSyncExternalStore(session.store.subscribe, session.store.get);
      return <SetUp session={session} frame={session.standard} s={s} />;
    }
    render(<Screen />);
    expect(screen.getByRole('radio', { name: /Default Unchecked/ }).getAttribute('aria-checked')).toBe('true');
    expect(screen.getByRole('radio', { name: /Cameras Unchecked/ })).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /Energy HA frontend/ }));
    expect(screen.getByText(/needs the full Home Assistant/)).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /Tablet 1 card in browser/ }));
    expect(screen.getByText(/opens 1 card/)).toBeTruthy();
    fireEvent.click(screen.getByRole('radio', { name: /Browser Use/ }));
    expect(screen.queryByText('Fully native')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await screen.findByRole('heading', { name: 'Add shards' });
    expect(screen.getByRole('button', { name: 'Skip for now' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /^Photos/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Install and enable Photos' }));
    await screen.findByText(/Installing and turning on/);
    await vi.waitFor(() => expect(session.store.state.setup.phase).toBe('radio'), { timeout: 3500 });
    await act(() => session.route('shards'));
    await screen.findByRole('button', { name: /^Intercom/ });
    expect(screen.queryByRole('button', { name: /^Photos/ })).toBeNull();
    await act(() => session.route('home-assistant'));
    expect((await screen.findByRole('radio', { name: /Tablet HA frontend/ })).getAttribute('aria-checked')).toBe('true');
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
    fireEvent.click(screen.getByRole('radio', { name: /Browser Use/ }));
    fireEvent.click(screen.getByRole('radio', { name: /^Tablet/ }));
    await act(() => session.route('wifi'));
    await act(() => session.route('home-assistant'));
    expect((await screen.findByRole('radio', { name: /Browser Use/ })).getAttribute('aria-checked')).toBe('true');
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
