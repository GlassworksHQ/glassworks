// @vitest-environment jsdom
// Android over USB debugging, and from the tablet's own browser, in another language (docs/i18n.md): their rails and
// screens in German, with the frame's own words (the brand's steps, the device's name) as the frame gives them.
import { act, cleanup, render, screen } from '@testing-library/react';
import { readFileSync } from 'node:fs';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('next/navigation', () => ({ usePathname: () => '/android' }));

import { Screens } from '../src/device/UsbPage';
import { I18nProvider } from '../src/i18n/I18n';
import { TabletScreens, androidDemo, tabletDemo } from './android-frame';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  window.scrollTo = (() => {}) as never;
});
afterEach(() => cleanup());

const de = (ns: string): Record<string, string> => JSON.parse(readFileSync(`${process.cwd()}/src/i18n/catalogs/${ns}/de.json`, 'utf8'));
const german = (children: ReactNode) => <I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { setup: de('setup'), kiln: de('kiln') } }}>{children}</I18nProvider>;
const heading = () => document.querySelector('h1')?.textContent ?? '';

describe('Android over USB in German', () => {
  it('explains how to remove the remaining Play app', async () => {
    const s = await androidDemo('undo-done-mixed', true);
    render(german(<Screens session={s} />));
    expect(heading()).toBe('Glassworks-APK entfernt');
    expect(document.body.textContent).toContain('Einstellungen → Apps → Glassworks → Deinstallieren');
  });

  it('the rail and the USB debugging steps, the brand\'s own path as the frame gives it', async () => {
    const s = await androidDemo('debug', true);
    render(german(<Screens session={s} />));
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(heading()).toBe('USB-Debugging einschalten');
    expect([...document.querySelectorAll('.steps > li')].map((li) => li.textContent)).toEqual(['Gerät', 'Verbinden', 'Installieren', 'Einrichten', 'Fertig']);
    expect(screen.getByRole('button', { name: 'USB-Debugging ist an' })).toBeTruthy();
  });
});

describe('the tablet\'s own page in German', () => {
  it('names a phone and a tablet each in its own word', async () => {
    const d = tabletDemo('phone')!;
    render(german(<TabletScreens on={d.on} start={d.screen} load={d.load} />));
    await act(() => new Promise((r) => setTimeout(r, 0)));
    expect(heading()).toMatch(/Handy/);
    expect(screen.getByRole('link', { name: 'Installierst du von einem Computer aus?' })).toBeTruthy();
    expect(document.querySelector('a[download]')?.getAttribute('download')).toMatch(/\.apk$/);
  });
});
