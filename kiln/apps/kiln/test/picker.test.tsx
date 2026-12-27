// @vitest-environment jsdom
// The Uplight picker: brand rows, morphing hardware stage, s1.edm.sh's old #/ links, the running install's
// way back, LastRun, Clarity links, phone layout, and search keeping selection steady when it still matches.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

const router = vi.hoisted(() => ({ replace: vi.fn(), push: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { ships } from '@glassworks/frame-card';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { Picker } from '../src/components/Picker';
import { CLARITY, FRAMES, VITRO_CLARITY, installsAs, kilnRoute } from '../src/frames/catalog';
import { registry } from '../src/wizard/registry';
import { Store } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
beforeEach(() => { router.replace.mockClear(); router.push.mockClear(); });
afterEach(() => { cleanup(); registry.clear(); history.replaceState(null, '', '/'); });

function installing() {
  const store = new Store(initial());
  store.dispatch({ type: 'start', flow: 'install', now: 0 });
  registry.set({ base: '/aqara-s1-plus', name: 'Aqara S1 Plus', session: { store, close: () => {} } as never });
  return store;
}

describe('the picker', () => {
  it.each([
    ['#/install', '/aqara-s1-plus'], ['#/undo', '/aqara-s1-plus/undo'], ['#/resume', '/aqara-s1-plus/set-up'],
    ['#/wifi', '/aqara-s1-plus/set-up/wifi'], ['#/home-assistant', '/aqara-s1-plus/set-up/home-assistant'], ['#/radio', '/aqara-s1-plus/set-up/radio'],
  ])('sends s1.edm.sh\'s %s to %s', (hash, to) => {
    history.replaceState(null, '', `/${hash}`);
    render(<Picker />);
    expect(router.replace).toHaveBeenCalledWith(to);
  });

  it('shows every installable frame by brand, and Continue goes to the picked one\'s start', () => {
    render(<Picker />);
    // stable: no stage in its name and no pill, and every frame can be picked
    expect(screen.getByRole('radio', { name: 'Aqara S1 Plus' })).toHaveProperty('dataset.state', 'checked');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror' })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: /^lululemon Studio Mirror 1\.1/ })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: 'Generic Android' })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: 'Google Pixel Tablet' })).toHaveProperty('disabled', false);
    const pills = (name: string) => screen.getByRole('radio', { name }).textContent ?? '';
    for (const name of ['Aqara S1 Plus', 'lululemon Studio Mirror', 'Generic Android']) expect(pills(name), name).not.toMatch(/Stable|Beta/);
    expect(screen.queryByText(/still working/)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenCalledWith('/aqara-s1-plus');

    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/lululemon-mirror');

    fireEvent.click(screen.getByRole('radio', { name: 'Generic Android' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/android/set-up');
    expect(screen.getAllByText(INSTALLERS['generic-android']!.picker!.needs[0]!).length).toBeGreaterThan(0);

    // the summary and install tags reach screen readers as the pill's description
    const s1 = screen.getByRole('radio', { name: 'Aqara S1 Plus' });
    const described = (s1.getAttribute('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '').join(' ');
    expect(described).toContain(FRAMES.find((f) => f.id === 'aqara-s1-plus')!.summary);
    expect(described).toMatch(/Medium install.*Reversible.*Modifies Android/);
  });

  it('a tested device says who tested it and on what, to screen readers too (#700)', () => {
    render(<Picker />);
    const tab = screen.getByRole('radio', { name: 'Samsung Galaxy Tab A 10.1 (2016)' });
    expect(tab).toHaveProperty('disabled', false);
    const described = (tab.getAttribute('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '').join(' ');
    expect(described).toContain('Tested by the community on LineageOS');
    fireEvent.click(tab);
    expect(screen.getByText('Tested by the community on LineageOS')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');
  });

  it('labels the Mirror reversible, never red "Not reversible" (issue 146): the recommended install keeps a restore point', () => {
    render(<Picker />);
    expect(screen.queryAllByText("Reversible to the community image, not to lululemon's software")).toHaveLength(0);
    expect(document.body.textContent).not.toMatch(/Not reversible/);
  });

  it('during an install: says so, leads back to it, and Continue goes there too', () => {
    const store = installing();
    render(<Picker />);
    expect(screen.getByText('Kiln is still working on your Aqara S1 Plus.')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Return to install' }).getAttribute('href')).toBe('/aqara-s1-plus/install');
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenCalledWith('/aqara-s1-plus/install');
    act(() => store.dispatch({ type: 'done', done: { title: 'You\'re all set', body: '' } }));
    expect(screen.queryByText(/still working/)).toBeNull();
  });

  it('keeps the last stopped run\'s details', () => {
    const store = installing();
    store.dispatch({ type: 'fail', failure: { title: 'It disconnected', body: 'Nothing was written.', wrote: false, tips: [], raw: 'x', at: 2 } });
    store.dispatch({ type: 'go', screen: 'connect' });
    render(<Picker />);
    expect(screen.getByRole('status').textContent).toMatch(/Your last attempt stopped: It disconnected\. Download log/);
  });
});

describe('the Uplight picker: brand rows, morphing stage and phone layout', () => {
  const brandGroup = (brand: string) => screen.getByRole('group', { name: brand });
  const radioNames = (brand: string) => [...brandGroup(brand).querySelectorAll('[role=radio]')].map((r) => r.getAttribute('aria-label'));

  const soon = FRAMES.filter((f) => !(ships(f.status) && kilnRoute(f)));

  it('groups frames by brand from frame data, keeps Android + tested tablets together, and disables Coming soon', () => {
    render(<Picker />);
    expect(radioNames('Aqara')).toEqual(['Aqara S1 Plus']);
    expect(radioNames('Shelly')).toEqual([
      'Shelly Wall Display X1i',
      'Shelly Wall Display X2i, Alpha',
      'Shelly Wall Display XL',
    ]);
    expect(radioNames('SONOFF')).toEqual([
      'SONOFF NSPanel Pro (Gen 2), Beta',
      'SONOFF NSPanel Pro 120, Beta',
    ]);
    expect(radioNames('lululemon')).toEqual([
      'lululemon Studio Mirror',
      'lululemon Studio Mirror 1.1, Alpha',
    ]);
    // Short names from installer.json appear visibly in the row while full names stay in aria-label
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }).textContent).toBe('Mirror');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror 1.1, Alpha' }).textContent).toBe('Mirror 1.1Alpha');
    // Selection is announced once by the radio group; the stage and info area do not use aria-live
    expect(screen.getByRole('complementary', { name: 'Selected panel' }).querySelector('[aria-live]')).toBeNull();
    expect(radioNames('Apolosign')).toEqual(['Apolosign Digital Calendar, Beta']);
    expect(radioNames('Android')).toEqual([
      'Generic Android',
      'Google Pixel Tablet',
      'Samsung Galaxy Tab A 10.1 (2016)',
      'Samsung Galaxy Tab A 10.1 (2019)',
    ]);

    const ready = screen.getByRole('radiogroup', { name: 'Ready to install' });
    const allInstallable = [...ready.querySelectorAll('[role=radio]')].map((r) => r.getAttribute('aria-label'));
    expect(allInstallable.every((n) => !/not installable/.test(n ?? ''))).toBe(true);
    if (soon.length === 0) {
      expect(screen.queryByRole('heading', { name: 'Coming soon' })).toBeNull();
      return;
    }
    expect(screen.getByRole('heading', { name: 'Coming soon' })).toBeTruthy();
  });

  it('keeps What you\'ll need, The way back, Clarity and the single Ember Continue action in the right-hand stage', () => {
    render(<Picker />);
    const stage = screen.getByRole('complementary', { name: 'Selected panel' });
    expect(within(stage).getByRole('heading', { name: 'Aqara S1 Plus' })).toBeTruthy();
    expect(within(stage).getByRole('group', { name: "What you'll need" })).toBeTruthy();
    expect(within(stage).getByRole('heading', { name: 'The way back' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Continue' }).className).toMatch(/\bember\b/);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(screen.queryByText('Your panel')).toBeNull();
  });

  it('shows derived Clarity grades on measured frames and "not measured yet" on unmeasured ones', () => {
    render(<Picker />);
    const stage = screen.getByRole('complementary', { name: 'Selected panel' });
    const s1Clarity = CLARITY['aqara-s1-plus']!;
    expect(s1Clarity.state).toBe('graded');
    if (s1Clarity.state === 'graded') {
      expect(within(stage).getByText(`${s1Clarity.name} ${s1Clarity.grade}`)).toBeTruthy();
    }
    const s1Vitro = VITRO_CLARITY['aqara-s1-plus']!;
    expect(s1Vitro.state).toBe('graded');
    if (s1Vitro.state === 'graded') {
      expect(within(stage).getByText(`${s1Vitro.name} with Vitro ${s1Vitro.grade}`)).toBeTruthy();
    }
    expect(within(stage).getByRole('link', { name: /^Full report/ }).getAttribute('href')).toBe('https://www.glassworks.dev/frames/aqara-s1-plus#clarity');
    expect(within(stage).getByRole('link', { name: 'Vitro full report' }).getAttribute('href')).toBe('https://www.glassworks.dev/frames/aqara-s1-plus#clarity');

    fireEvent.click(screen.getByRole('radio', { name: 'Google Pixel Tablet' }));
    const pixelClarity = CLARITY['google-pixel-tablet']!;
    expect(pixelClarity.state).toBe('graded');
    if (pixelClarity.state === 'graded') {
      expect(within(stage).getByText(`${pixelClarity.name} ${pixelClarity.grade}`)).toBeTruthy();
    }

    fireEvent.click(screen.getByRole('radio', { name: 'Samsung Galaxy Tab A 10.1 (2016)' }));
    expect(within(stage).getByText('Clarity · not measured yet')).toBeTruthy();
  });

  it('search changes the device only when the selection really changes, and restores cleanly when cleared', () => {
    render(<Picker />);
    const stage = screen.getByRole('complementary', { name: 'Selected panel' });
    const search = screen.getByRole('searchbox', { name: 'Search devices' });

    // Typing a query that still matches the current selection leaves the active device untouched.
    fireEvent.change(search, { target: { value: 'Aqara' } });
    expect(stage.querySelector('[data-morph-device]')?.getAttribute('data-morph-device')).toBe('aqara-s1-plus');

    // Typing a query that excludes the current selection switches smoothly to the first match.
    fireEvent.change(search, { target: { value: 'Pixel' } });
    expect(screen.getByRole('radio', { name: 'Google Pixel Tablet' })).toBeTruthy();
    expect(screen.queryByRole('radio', { name: 'Aqara S1 Plus' })).toBeNull();
    expect(within(stage).getByRole('heading', { name: 'Google Pixel Tablet' })).toBeTruthy();
    expect(stage.querySelector('[data-morph-device]')?.getAttribute('data-morph-device')).toBe('google-pixel-tablet');
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');

    // No match dims the stage and disables Continue.
    fireEvent.change(search, { target: { value: 'nonexistent-xyz' } });
    expect(screen.getByText(/No devices match your search/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', true);

    // Clearing search restores the default selection.
    fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));
    expect(within(stage).getByRole('heading', { name: 'Aqara S1 Plus' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', false);
  });

  it('on phones: shows the morph stage, inline What you\'ll need toggle, APK download and single ember Continue', () => {
    const prev = window.matchMedia;
    window.matchMedia = ((q: string) => ({
      matches: q.includes('860px'),
      media: q,
      addEventListener() {},
      removeEventListener() {},
    })) as never;
    try {
      render(<Picker />);
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
      expect(screen.getByRole('button', { name: 'Continue' }).className).toMatch(/\bember\b/);
      expect(screen.getByRole('link', { name: 'Check this device →' }).getAttribute('href')).toBe('/android/tablet');

      const toggle = screen.getByRole('button', { name: "What you'll need" });
      expect(toggle.getAttribute('aria-expanded')).toBe('false');
      fireEvent.click(toggle);
      expect(toggle.getAttribute('aria-expanded')).toBe('true');
      expect(toggle.textContent).toBe('Back to the list');
      fireEvent.click(toggle);
      expect(toggle.getAttribute('aria-expanded')).toBe('false');
    } finally {
      window.matchMedia = prev;
    }
  });

  it('says what the picked frame needs, from its data, its way back, and its install time', () => {
    render(<Picker />);
    const needs = within(document.querySelector<HTMLElement>('[aria-labelledby="needs"]')!);
    expect(needs.getByText('Chrome or Edge on this computer')).toBeTruthy();
    expect(needs.getByText('A USB-C data cable, plugged straight into this computer')).toBeTruthy();
    expect(needs.getByText(/Kiln backs up the panel before writing anything, and Undo restores its original software\./)).toBeTruthy();
    expect(screen.getByText('Usually about 10 minutes')).toBeTruthy();
    expect(INSTALLERS['aqara-s1-plus']!.picker!.needs.join(' ')).not.toMatch(/minute/);
    expect(INSTALLERS['aqara-s1-plus']!.words?.time?.total).toBe('about 10 minutes');
  });

  it('offers a returning person set-up for the picked frame, and Undo only where the frame has undo routes', () => {
    render(<Picker />);
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/aqara-s1-plus/set-up');
    expect(screen.getByRole('link', { name: 'Undo an install' }).getAttribute('href')).toBe('/aqara-s1-plus/undo');
    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/lululemon-mirror/set-up');
    expect(screen.getByRole('link', { name: 'Undo an install' }).getAttribute('href')).toBe('/lululemon-mirror/undo');
    expect(within(document.querySelector<HTMLElement>('[aria-labelledby="needs"]')!).getByText('A micro-USB data cable')).toBeTruthy();
  });

  it('every frame Kiln installs says what it needs and its way back (installer.json picker)', () => {
    const ready = FRAMES.filter((f) => ships(f.status) && kilnRoute(f));
    expect(ready.length).toBeGreaterThan(0);
    for (const f of ready) {
      const d = INSTALLERS[installsAs(f)]?.picker;
      expect(d?.needs.length, f.id).toBeGreaterThan(0);
      expect(d?.wayBack, f.id).toMatch(/\.$/);
    }
  });
});
