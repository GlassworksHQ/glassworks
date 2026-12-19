// @vitest-environment jsdom
import { useSyncExternalStore } from 'react';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { SetUp } from '../src/wizard/screens';
import { demoSession, enterDemo } from '../src/wizard/demo';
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
