// @vitest-environment jsdom
// Uplight wizard screens & phone landing page (#4448): Connect's five states, Firing, Done's cool lamp,
// Failure's unlit lamp, and the On Android phone landing page.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { AndroidLanding } from '../src/components/AndroidLanding';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { demoFrame as s1Demo, frame as s1PlusUi } from './s1-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});

const open: Session[] = [];
afterEach(() => {
  cleanup();
  for (const s of open.splice(0)) s.close();
});

async function show(which: Demo) {
  const s = demoSession(s1Demo, which);
  open.push(s);
  render(<Wizard session={s} frame={s1PlusUi} base="/aqara-s1-plus" />);
  await act(() => enterDemo(s, s1Demo, which));
  return s;
}

describe('Uplight wizard Connect states', () => {
  it('Steps: keeps one quiet inline browser line beside Connect and no BrowserAsk card', async () => {
    await show('connect');
    expect(document.querySelector('.ask')).toBeNull();
    expect(document.body.textContent).toContain('Your browser will ask which device. Pick USB Device (1f3a:efe8).');
    expect(document.querySelectorAll('.uplight-lamp')).toHaveLength(1);
    expect(document.querySelector('.uplight-lamp.off')).toBeNull();
  });

  it('Waiting: shows browser list mockup, amber status eyebrow, disabled Waiting button, and no player controls', async () => {
    await show('connect-waiting');
    expect(screen.getByRole('heading', { name: 'Pick the panel in the browser’s list' })).toBeTruthy();
    expect(document.querySelector('.ask-row')?.textContent).toContain('USB Device (1f3a:efe8)');
    const waitingBtn = screen.getByRole('button', { name: 'Waiting for browser…' }) as HTMLButtonElement;
    expect(waitingBtn.disabled).toBe(true);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(0);
    expect(screen.getByText('Nothing written yet')).toBeTruthy();
    expect(document.querySelector('.guide-controls')).toBeNull();
  });

  it('Found: says copying only once, keeps Connect active in rail, has no button or player controls', async () => {
    await show('connect-found');
    expect(screen.getByRole('heading', { name: 'Found your S1 Plus.' })).toBeTruthy();
    expect(screen.getByText('Nothing is written yet.')).toBeTruthy();
    expect(screen.getByRole('status').textContent).toBe('Copying and checking its original software…');
    expect((document.body.textContent ?? '').match(/copying/gi)).toHaveLength(1);
    expect(document.querySelectorAll('main section button')).toHaveLength(0);
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(document.querySelector('header nav [aria-current="step"]')?.textContent).toBe('Connect');
  });

  it('Nothing found: lamp goes off, 3 numbered steps, one Setup guide link, Try again is ember, no player controls', async () => {
    await show('error-no-recovery');
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(screen.getByText('Nothing was written.')).toBeTruthy();
    expect(screen.getAllByRole('link', { name: 'Setup guide' })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Choose another device' }).getAttribute('href')).toBe('/');
    expect([...document.querySelectorAll('.btn.ember')].map((b) => b.textContent)).toEqual(['Try again']);
  });

  it('Wrong device: full Uplight screen with article in heading, state-first text, and Switch ember link', async () => {
    await show('wrong-device');
    expect(screen.getByRole('heading', { name: /^This is the .+\.$/ })).toBeTruthy();
    expect(document.body.textContent).toContain('Nothing was written.');
    expect(screen.getByRole('link', { name: /^Switch to / }).className).toContain('btn ember');
    expect(screen.getByRole('button', { name: 'Try another device' })).toBeTruthy();
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();
  });
});

describe('Uplight wizard Firing & Done lamps', () => {
  it('Firing shows big percent, elapsed timer, and ember lamp', async () => {
    await show('install');
    expect(screen.getByRole('heading', { name: 'Keep it plugged in' })).toBeTruthy();
    expect(document.body.textContent).toContain('68%');
    expect(document.body.textContent).toContain('elapsed');
    expect(document.querySelector('.uplight-lamp.off')).toBeNull();
    expect(document.querySelector('.uplight-lamp.cool')).toBeNull();
  });

  it('Done cools the Uplight lamp to sky-violet', async () => {
    await show('done');
    expect(document.querySelector('.uplight-lamp.cool')).not.toBeNull();
  });
});

describe('On Android phone landing page', () => {
  it('offers Get Glassworks directly with Android 6/7 fallback and wall panel card', async () => {
    const browse = vi.fn();
    render(
      <AndroidLanding
        onBrowseAll={browse}
        load={async () => ({ state: 'out', tag: 'v1.0.0', version: '1.0.0', assets: ['glassworks-arm64-v8a-1.0.0.apk'] })}
      />,
    );
    expect(screen.getByRole('heading', { name: 'Installing on this Android phone or tablet?' })).toBeTruthy();
    const getLink = await screen.findByRole('link', { name: 'Get Glassworks' });
    expect(getLink.className).toContain('btn ember');
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Android 6 or 7?' })).toBeTruthy();
    expect(screen.getByText('Setting up a wall panel or display?')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Send the link to my computer' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Browse all devices' }));
    expect(browse).toHaveBeenCalledTimes(1);
  });
});
