// @vitest-environment jsdom
// "Set up this one instead": the new panel starts at the first step of set-up, whichever step the first one was on.
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { registry } from '../src/wizard/registry';
import { SamePanelScreen } from '../src/wizard/screens';
import type { StandardSession } from '../src/standard/session';

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

it.each(['other', 'unsure'] as const)('goes to set-up\'s first step on a fresh page (%s)', (ask) => {
  const assign = vi.fn();
  vi.stubGlobal('location', { ...window.location, pathname: '/aqara-s1-plus/set-up/home-assistant', assign });
  const startOver = vi.spyOn(registry, 'startOver');
  render(<SamePanelScreen ask={ask} session={{} as StandardSession} base="/aqara-s1-plus" />);
  fireEvent.click(screen.getByRole('button', { name: 'Set up this one instead' }));
  expect(startOver).toHaveBeenCalledWith('/aqara-s1-plus');
  expect(assign).toHaveBeenCalledWith('/aqara-s1-plus/set-up');
});
