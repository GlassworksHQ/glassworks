// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { LanPage } from '../src/lan/LanPage';
import { FULL_RAIL, type LanSession } from '../src/lan/lanSession';

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

it.each([true, false])('the panel preview and copy stay local on HTTP (copy allowed: %s)', async (allow) => {
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  const state = { view: { at: 'lost', error: 'An internal error message' }, rail: FULL_RAIL };
  const lan = { subscribe: () => () => {}, get: () => state } as unknown as LanSession;
  let selection = '';
  document.execCommand = (cmd) => {
    expect(cmd).toBe('copy');
    selection = document.querySelector<HTMLTextAreaElement>('textarea[readonly]')?.value ?? '';
    return allow;
  };
  render(<LanPage lan={lan} />);
  fireEvent.click(screen.getByText('Report a problem'));
  expect(screen.queryByRole('link', { name: 'Open GitHub bug form' })).toBeNull();
  fireEvent.change(screen.getByLabelText('What happened'), { target: { value: 'Lost 192.0.2.10 after 123 456 at homeassistant.local for user@example.com' } });
  fireEvent.click(screen.getByText('Preview'));
  expect(screen.queryByText('Send report')).toBeNull();
  expect(screen.getByText(/paste it into “What happened”.*Submitted issues are public/)).toBeTruthy();
  const link = screen.getByRole('link', { name: 'Open GitHub bug form' });
  expect(link.getAttribute('href')).toBe('https://github.com/GlassworksHQ/glassworks/issues/new?template=bug.yml');
  expect(link.getAttribute('target')).toBe('_blank');
  expect(link.getAttribute('rel')).toContain('noreferrer');
  const cleaned = 'Lost (removed) after (removed) at (removed) for (removed)';
  expect(screen.getByText(cleaned)).toBeTruthy();
  const expected = `Glassworks panel setup · Lost connection\n\n${cleaned}`;
  fireEvent.click(screen.getByText('Copy report'));
  if (allow) await screen.findByText('Copied');
  else expect(await screen.findByDisplayValue(expected, { normalizer: (s) => s })).toBeTruthy();
  expect(selection).toBe(expected);
  expect(fetch).not.toHaveBeenCalled();
});
