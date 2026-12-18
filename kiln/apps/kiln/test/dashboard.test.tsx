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
    expect(screen.getByRole('radio', { name: /Default Fully native/ }).getAttribute('aria-checked')).toBe('true');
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
