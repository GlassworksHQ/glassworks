// @vitest-environment jsdom
// The Undo screen: its two steps, the backup links (off while a file is checked, gone once the apps were given back
// against the chosen backup), the checkpoint after the first step, and an unreadable browser backup said on the screen.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { frame as s1PlusUi, demoFrame as s1Demo } from './s1-frame';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { Wizard } from '../src/wizard/Wizard';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => cleanup());

async function undo(which: Demo) {
  const s = demoSession(s1Demo, which);
  render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
  await act(() => enterDemo(s, s1Demo, which));
  return s;
}
const link = (name: RegExp) => screen.getByRole('button', { name }) as HTMLButtonElement;
const pick = (name: string) => fireEvent.change(document.querySelector('input[type=file]')!, { target: { files: [new File(['not a zip'], name)] } });

describe('the Undo screen', () => {
  it('turns "Use browser backup" off while a file is checked', async () => {
    const s = await undo('undo');
    expect(s.store.state.undo.source).toBe('browser');
    pick('mine.zip');
    expect(link(/Use browser backup/).disabled).toBe(true);
    await vi.waitFor(() => expect(s.store.state.undo.checking).toBe(false)); // this file isn't a backup
    expect(link(/Use browser backup/).disabled).toBe(false);
    expect(link(/Choose another file/).disabled).toBe(false); // a file is always one click away, whatever this browser holds
    s.close();
  });

  it('turns "Choose another file" off while a file is checked', async () => {
    const s = await undo('connect'); // no backup in this browser
    await act(() => s.openUndo());
    expect(link(/Choose a backup file/).disabled).toBe(false);
    pick('mine.zip');
    expect(link(/Choose another file/).disabled).toBe(true);
    await vi.waitFor(() => expect(s.store.state.undo.checking).toBe(false));
    expect(link(/Choose another file/).disabled).toBe(false);
    s.close();
  });

  it('lists its two steps, and starts with the first', async () => {
    const s = await undo('undo');
    expect(screen.getByText(s1PlusUi.undo.giveBack.step)).toBeTruthy();
    expect(screen.getByText('Restore the original software')).toBeTruthy();
    expect(link(/^Remove Glassworks$/).disabled).toBe(false);
    fireEvent.click(screen.getByRole('radio', { name: /Reset to Aqara factory settings/ }));
    expect(screen.getByText('Restore the original software and erase the panel')).toBeTruthy();
    s.close();
  });

  it('once the apps are back, is a checkpoint: the choice made, the backup it was checked against, and what comes next', async () => {
    const s = await undo('undo-apps-back');
    expect(screen.getByRole('heading', { name: 'Glassworks is removed' })).toBeTruthy();
    expect(screen.getByText(s1PlusUi.undo.giveBack.back)).toBeTruthy();
    expect(screen.queryByRole('radio')).toBeNull(); // the choice, as made
    expect(screen.getByText('Kiln will restore this backup')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Choose a backup file/ })).toBeNull(); // the panel was changed against this one
    expect(link(/^Restore original software$/).disabled).toBe(false);
    fireEvent.click(link(/^Change$/));
    fireEvent.click(screen.getByRole('radio', { name: /Reset to Aqara factory settings/ }));
    expect(s.store.state.undo.appsBack).toBe(true); // the apps are still back: either choice goes on to recovery mode
    expect(link(/^Restore and erase$/).disabled).toBe(false);
    expect(screen.queryByRole('radio')).toBeNull();
    expect(screen.queryByRole('button', { name: /Choose a backup file/ })).toBeNull();
    s.close();
  });

  it('a first step that stopped short says so on its row, and offers to try again', async () => {
    const s = await undo('undo-still-on');
    const row = screen.getByText(s1PlusUi.undo.giveBack.stillOn).closest('li')!;
    expect(row.className).toContain('bad');
    expect(row.textContent).toMatch(/Stopped/);
    expect(row.textContent).toMatch(/would not turn Glassworks off/);
    expect(link(/^Try again$/).disabled).toBe(false);
    s.close();
  });

  it('a factory reset with no panel picked skips the first step, says why, and goes on', async () => {
    const s = await undo('undo-reset-no-usb');
    expect(screen.getByRole('heading', { name: 'Ready to restore' })).toBeTruthy();
    const row = screen.getByText('Kiln couldn\'t reach the panel over USB').closest('li')!;
    expect(row.className).toContain('skip');
    expect(row.textContent).toMatch(/Skipped/);
    expect(row.textContent).toMatch(/The factory reset will remove Glassworks instead/);
    expect(screen.getByText('Step 2 of 2')).toBeTruthy();
    expect(link(/^Restore and erase$/).disabled).toBe(false);
    s.close();
  });

  it('turns the backup links off while an action runs (the give-back checks the backup in use)', async () => {
    const s = await undo('undo');
    expect(link(/Choose a backup file/).disabled).toBe(false);
    act(() => s.store.dispatch({ type: 'busy', busy: 'undo-continue' }));
    expect(link(/Choose a backup file/).disabled).toBe(true);
    s.close();
  });

  it('says when this browser\'s backup can\'t be read', async () => {
    const s = await undo('undo-unreadable');
    expect(screen.getByText('Couldn\'t open the browser backup')).toBeTruthy();
    expect(screen.queryByText(/No backup is saved in this browser/)).toBeNull();
    expect(link(/Choose a backup file/).disabled).toBe(false);
    expect(link(/^Remove Glassworks$/).disabled).toBe(true);
    s.close();
  });

  it('offers the frame\'s depths in its order, the first picked: keep your settings, then reset to Aqara factory settings', async () => {
    const s = await undo('undo');
    const radios = screen.getAllByRole('radio');
    expect(radios.map((r) => r.textContent)).toEqual([expect.stringMatching(/^Keep your settings/), expect.stringMatching(/^Reset to Aqara factory settings/)]);
    expect(radios[0]!.getAttribute('aria-checked')).toBe('true');
    fireEvent.click(radios[1]!);
    expect(radios[1]!.getAttribute('aria-checked')).toBe('true');
    expect(link(/^Remove Glassworks$/)).toBeTruthy(); // the first step at either depth
    s.close();
  });
});
