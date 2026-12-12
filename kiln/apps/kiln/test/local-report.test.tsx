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
  fireEvent.change(screen.getByLabelText('What happened'), { target: { value: 'Lost 192.0.2.10 after 123 456' } });
  fireEvent.click(screen.getByText('Preview'));
  expect(screen.queryByText('Send report')).toBeNull();
  const expected = 'Glassworks panel setup · Lost connection\n\nLost (removed) after (removed)';
  fireEvent.click(screen.getByText('Copy report'));
  if (allow) await screen.findByText('Copied');
  else expect(await screen.findByDisplayValue(expected, { normalizer: (s) => s })).toBeTruthy();
  expect(selection).toBe(expected);
  expect(fetch).not.toHaveBeenCalled();
});
