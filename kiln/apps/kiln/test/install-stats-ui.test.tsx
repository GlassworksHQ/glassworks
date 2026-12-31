// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { AndroidLanding } from '../src/components/AndroidLanding';
import { StatsChoice } from '../src/report/StatsChoice';
import { sharesInstalls } from '../src/report/installs';
import { noteStop, stopsInRow } from '../src/report/tries';
import { validOutcome } from '../../../../gather/worker/public/install-stats.mjs';
import { INSTALLERS } from '@glassworks/frames/catalog';

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.unstubAllGlobals();
});

it('offers the opt-out, remembers it on remount and follows other tabs without a request', () => {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev' });
  const network = vi.fn();
  vi.stubGlobal('fetch', network);
  const control = () => screen.getByRole<HTMLInputElement>('checkbox', { name: 'Share anonymous install and Undo stats, including errors' });
  render(<StatsChoice />);
  expect(control().checked).toBe(true);
  fireEvent.click(screen.getByText('What’s shared?'));
  const dialog = screen.getByRole('dialog');
  expect(dialog.textContent).toContain('firmware, OS build or Android version');
  expect(dialog.textContent).not.toContain('Gather');
  expect(dialog.textContent).toContain('browser or panel');
  expect(dialog.textContent).toContain('details Kiln doesn’t recognize');
  expect(dialog.textContent).toContain('sends only a range: 1st, 2nd, 3rd to 5th, or later');
  expect(dialog.textContent).toContain('It starts again when an install finishes or you reload the page');
  expect(dialog.textContent).toContain('Windows, macOS, Linux, ChromeOS, Android or other');
  const expected: Record<string, string> = {
    Success: 'success',
    Failure: 'failure',
    Abandoned: 'abandoned',
    Undo: 'success',
    Download: 'download',
  };
  for (const [name, result] of Object.entries(expected)) {
    fireEvent.click(within(dialog).getByRole('button', { name }));
    const data = JSON.parse(dialog.querySelector('pre')!.textContent!);
    expect(validOutcome(data, INSTALLERS)).toBe(true);
    expect(data.result).toBe(result);
    if (name === 'Failure') expect(data.detail).toContain('INSTALL_FAILED_INVALID_APK');
    if (name === 'Undo') {
      expect(data).toMatchObject({ flow: 'undo', step: 'done', source: 'browser', radio: 'skipped', startup: 'unchecked' });
      expect(dialog.textContent).toContain('couldn’t confirm');
      continue;
    }
    if (name === 'Download') expect(data.android).toBeTruthy();
    // the example shows everything a result can say
    else expect(data).toMatchObject({ try: expect.any(Number), system: expect.any(String), kiln: expect.any(String) });
    if (name === 'Success' || name === 'Failure') expect(data.firmware).toBeTruthy();
  }
  expect(screen.getByRole('link', { name: 'Privacy policy' }).getAttribute('href')).toBe(
    'https://www.glassworks.dev/privacy#kiln-stats',
  );
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  fireEvent.click(control());
  expect(sharesInstalls()).toBe(false);
  cleanup();
  render(<StatsChoice />);
  expect(control().checked).toBe(false);
  localStorage.setItem('kiln:share-install-counts:v1', 'yes');
  fireEvent(window, new StorageEvent('storage'));
  expect(control().checked).toBe(true);
  // an opt-out in another tab: this page forgets its stops too
  noteStop('generic-android');
  localStorage.setItem('kiln:share-install-counts:v1', 'no');
  fireEvent(window, new StorageEvent('storage', { key: 'kiln:share-install-counts:v1' }));
  expect(control().checked).toBe(false);
  expect(stopsInRow('generic-android')).toBe(0);
  expect(network).not.toHaveBeenCalled();
});

it('keeps the hosted setting out of standalone and LAN builds', () => {
  vi.stubGlobal('location', { origin: 'http://192.0.2.4' });
  render(<StatsChoice />);
  expect(screen.queryByRole('checkbox')).toBeNull();
});

it('shows the opt-out control on AndroidLanding before a visitor downloads an APK', () => {
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '' });
  render(
    <AndroidLanding
      onBrowseAll={() => {}}
      load={async () => ({ state: 'none' })}
      read={async () => ({ userAgent: 'Android', platform: 'Linux', maxTouchPoints: 5, screen: { width: 412, height: 915, dpr: 2 } })}
    />,
  );
  const box = screen.getByRole<HTMLInputElement>('checkbox', { name: 'Share anonymous install and Undo stats, including errors' });
  expect(box.checked).toBe(true);
});
