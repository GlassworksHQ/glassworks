// @vitest-environment jsdom
// The moments people worry most (#672): while Kiln writes, it says the backup came first and every write is read back;
// Done puts saving the backup before Home Assistant; an error says what happened, then how to fix it, apart.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { frame as s1PlusUi, demoFrame as s1Demo } from './s1-frame';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});
const open: Session[] = [];
afterEach(() => { cleanup(); for (const s of open.splice(0)) s.close(); });

async function show(which: Demo) {
  const s = demoSession(s1Demo, which);
  open.push(s);
  render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
  await act(() => enterDemo(s, s1Demo, which));
  return s;
}

describe('the calm moments', () => {
  it('while it writes: the backup is saved, and every write is read back', async () => {
    const s = await show('install');
    expect(s.store.state.screen).toBe('firing');
    expect(screen.getByText(/Kiln reads back every part it writes to make sure it matches\./)).toBeTruthy();
  });

  it('Done: first the backup, then Home Assistant, in that order', async () => {
    await show('done-not-added');
    expect([...document.querySelectorAll('li[aria-labelledby]')].map((x) => x.getAttribute('aria-labelledby')).slice(0, 2)).toEqual(['backup-h', 'ha-h']);
    const backup = within(screen.getByRole('listitem', { name: 'Save your backup' }));
    fireEvent.click(backup.getByRole('button', { name: 'Download' }));
    const saved = within(screen.getByRole('listitem', { name: 'Backup downloaded' }));
    expect(saved.getByRole('status').textContent).toContain('This demo has no device data');
    expect(screen.getByRole('heading', { name: 'One thing left' })).toBeTruthy();
    expect(screen.getByRole('listitem', { name: 'Add the panel to Home Assistant' })).toBeTruthy();
  });

  it('offers the ZIP through the session and prevents duplicate clicks during export', async () => {
    const session = await show('done');
    vi.spyOn(session, 'simulated', 'get').mockReturnValue(false);
    let finish!: () => void;
    const pending = new Promise<void>((resolve) => { finish = resolve; });
    const save = vi.spyOn(session, 'downloadBackup').mockReturnValue(pending);
    const button = screen.getByRole('button', { name: 'Download' });
    fireEvent.click(button);
    expect(button).toHaveProperty('disabled', true);
    fireEvent.click(button);
    expect(save).toHaveBeenCalledTimes(1);
    await act(async () => { finish(); await pending; });
    expect(button).toHaveProperty('disabled', false);
  });

  it('opens the report form from the recovery actions', async () => {
    await show('error-written');
    const card = within(screen.getByRole('alert'));
    const download = card.getByRole('button', { name: 'Download backup' });
    expect(download.className).not.toContain('ember');
    fireEvent.click(download);
    expect(card.getByText(/This demo has no device data/)).toBeTruthy();
    fireEvent.click(card.getByRole('button', { name: 'More help' }));
    expect(card.queryByRole('link', { name: /Recovery and troubleshooting/ })).toBeNull();
    expect(card.getAllByRole('button', { name: 'Undo install' })).toHaveLength(1);
    fireEvent.click(card.getByRole('button', { name: 'Report a problem' }));
    expect(await screen.findByRole('heading', { name: 'Report a problem' })).toBeTruthy();
  });

  it('an error: whether anything was written, first, then how to fix it in its own callout', async () => {
    await show('error');
    expect(screen.queryByRole('button', { name: 'Download backup' })).toBeNull();
    expect(document.querySelector('main .note.ok')?.textContent).toBe('Don\'t worry, nothing was written to your panel.');
    expect(screen.getByRole('group', { name: 'What to try next' }).textContent).toMatch(/^What to try nextPlug the cable straight into this computer/);
  });
});
