// @vitest-environment jsdom
// The Uplight picker: brand rows, morphing hardware stage, s1.edm.sh's old #/ links, the running install's
// way back, LastRun, Clarity links, phone layout, APK download at every width, and search keeping selection steady.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { hydrateRoot, type Root } from 'react-dom/client';
import { renderToString } from 'react-dom/server';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

const router = vi.hoisted(() => ({ replace: vi.fn(), push: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { ships, type FrameDesign } from '@glassworks/frame-card';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { Picker } from '../src/components/Picker';
import { DeviceMorphStage } from '../src/components/DeviceMorphStage';
import { DESKTOP_STAGE, poseFromModel } from '../src/components/deviceMorph';
import { CLARITY, FRAMES, VITRO_CLARITY, installsAs, kilnRoute } from '../src/frames/catalog';
import { I18nProvider } from '../src/i18n/I18n';
import deKiln from '../src/i18n/catalogs/kiln/de.json';
import { loadKiln } from '../src/i18n/kiln';
import { registry } from '../src/wizard/registry';
import { Store } from '../src/wizard/session';
import { initial } from '../src/wizard/state';

/** Controllable matchMedia mock so tests can cross the 860 px breakpoint live. */
function makeMediaController(initialCompact = false) {
  let compact = initialCompact;
  const listeners = new Set<() => void>();
  const matchMedia = (q: string) => {
    const isCompactQuery = q.includes('860px');
    return {
      get matches() { return isCompactQuery ? compact : false; },
      media: q,
      addEventListener(_ev: string, fn: () => void) { if (isCompactQuery) listeners.add(fn); },
      removeEventListener(_ev: string, fn: () => void) { if (isCompactQuery) listeners.delete(fn); },
    };
  };
  return {
    matchMedia: matchMedia as unknown as typeof window.matchMedia,
    setCompact(next: boolean) {
      compact = next;
      act(() => { for (const fn of listeners) fn(); });
    },
  };
}

let media = makeMediaController(false);

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
beforeEach(() => {
  media = makeMediaController(false);
  window.matchMedia = media.matchMedia;
  router.replace.mockClear();
  router.push.mockClear();
});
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
    expect(screen.getByRole('radio', { name: 'Aqara S1 Plus' })).toHaveProperty('dataset.state', 'checked');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror' })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: /^lululemon Studio Mirror 1\.1/ })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: 'Any tablet or phone, Generic Android' })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: 'Google Pixel Tablet' })).toHaveProperty('disabled', false);
    const pills = (name: string) => screen.getByRole('radio', { name }).textContent ?? '';
    for (const name of ['Aqara S1 Plus', 'lululemon Studio Mirror', 'Any tablet or phone, Generic Android']) {
      expect(pills(name), name).not.toMatch(/Stable|Beta/);
    }
    expect(screen.queryByText(/still working/)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenCalledWith('/aqara-s1-plus');

    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/lululemon-mirror');

    fireEvent.click(screen.getByRole('radio', { name: 'Any tablet or phone, Generic Android' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/android/set-up');
    expect(screen.getAllByText(INSTALLERS['generic-android']!.picker!.needs[0]!).length).toBeGreaterThan(0);

    // Description is wired via aria-describedby to a hidden element so browse mode reads it once, not twice.
    const s1 = screen.getByRole('radio', { name: 'Aqara S1 Plus' });
    const descId = s1.getAttribute('aria-describedby') ?? '';
    const descEl = document.getElementById(descId)!;
    expect(descEl.hidden).toBe(true);
    expect(descEl.textContent).toContain(FRAMES.find((f) => f.id === 'aqara-s1-plus')!.summary);
    expect(descEl.textContent).toMatch(/Medium install.*Reversible.*Modifies Android/);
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
    expect(screen.getByRole('status').textContent).toMatch(/Your last try stopped: It disconnected\. Download log/);
  });
});

describe('the Uplight picker: brand rows, morphing stage and phone layout', () => {
  const brandGroup = (brand: string) => screen.getByRole('group', { name: brand });
  const radioNames = (brand: string) => [...brandGroup(brand).querySelectorAll('[role=radio]')].map((r) => r.getAttribute('aria-label'));

  it('keeps the exact brand group order, uses short frame-data labels, and keeps visible words first in accessible names', () => {
    render(<Picker />);
    const ready = screen.getByRole('radiogroup', { name: 'Ready to install' });
    const groupOrder = [...ready.querySelectorAll('[role="group"]')].map((g) => g.getAttribute('aria-label'));
    expect(groupOrder).toEqual(['Aqara', 'Shelly', 'SONOFF', 'lululemon', 'Dahua', 'Apolosign', 'Skylight', 'Android']);

    expect(radioNames('Aqara')).toEqual(['Aqara S1 Plus']);
    expect(radioNames('Shelly')).toEqual([
      'X1i, Shelly Wall Display X1i',
      'X2i, Shelly Wall Display X2i',
      'XL, Shelly Wall Display XL',
    ]);
    expect(radioNames('SONOFF')).toEqual([
      'SONOFF NSPanel Pro (Gen 2), Beta',
      'SONOFF NSPanel Pro 120, Beta',
    ]);
    expect(radioNames('lululemon')).toEqual([
      'lululemon Studio Mirror',
      'lululemon Studio Mirror 1.1, Alpha',
    ]);
    expect(radioNames('Dahua')).toEqual(['Dahua VTH5341G-W, Beta']);
    expect(radioNames('Apolosign')).toEqual(['Apolosign Digital Calendar, Beta']);
    expect(radioNames('Skylight')).toEqual(['Skylight Calendar 15, Alpha']);
    expect(radioNames('Android')).toEqual([
      'Any tablet or phone, Generic Android',
      'Google Pixel Tablet',
      'Samsung Galaxy Tab A 10.1 (2016)',
      'Samsung Galaxy Tab A 10.1 (2019)',
    ]);

    // Visible row pills match short frame-data labels (X1i/X2i/XL, Mirror/Mirror 1.1, Any tablet or phone)
    expect(screen.getByRole('radio', { name: 'X1i, Shelly Wall Display X1i' }).textContent).toBe('X1i');
    expect(screen.getByRole('radio', { name: 'X2i, Shelly Wall Display X2i' }).textContent).toBe('X2i');
    expect(screen.getByRole('radio', { name: 'XL, Shelly Wall Display XL' }).textContent).toBe('XL');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }).textContent).toBe('Mirror');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror 1.1, Alpha' }).textContent).toBe('Mirror 1.1Alpha');
    expect(screen.getByRole('radio', { name: 'Any tablet or phone, Generic Android' }).textContent).toBe('Any tablet or phone');

    // Selection is announced once by the radio group; the stage and info area do not use aria-live
    expect(screen.getByRole('complementary', { name: 'Selected panel' }).querySelector('[aria-live]')).toBeNull();
  });

  it('lists coming-soon frames in their own disabled radio group with expected count and not-installable label', () => {
    const sample = FRAMES[0]!;
    const fakeSoon: FrameDesign = {
      ...sample,
      id: 'acme-wall-prototype',
      name: 'Acme Wall Prototype',
      brand: 'Acme',
      status: 'planned',
      kiln: undefined,
    };
    render(<Picker frames={[...FRAMES, fakeSoon]} />);
    expect(screen.getByRole('heading', { name: 'Coming soon' })).toBeTruthy();
    const soonGroup = screen.getByRole('radiogroup', { name: 'Coming soon' });
    const soonRadios = within(soonGroup).getAllByRole('radio');
    expect(soonRadios).toHaveLength(1);
    expect(soonRadios[0]).toHaveProperty('disabled', true);
    expect(soonRadios[0]!.getAttribute('aria-label')).toContain("can't install from Kiln yet");
  });

  it('keeps Android APK behind a quiet link on desktop for non-Android panels, opens on demand, closes on Escape, and shows inline for Android/tablets and without WebUSB', () => {
    const origUsb = Object.getOwnPropertyDescriptor(navigator, 'usb');
    try {
      render(<Picker />);
      // Closed by default for S1 Plus: no heavy card or release selector mounted yet.
      expect(screen.queryByRole('combobox', { name: 'Choose Android build' })).toBeNull();
      const trigger = screen.getByRole('button', { name: 'Download APK' });
      expect(trigger.getAttribute('aria-expanded')).toBe('false');
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);

      // Opening mounts selector, download/check button, and detection link without a second ember button.
      fireEvent.click(trigger);
      expect(trigger.getAttribute('aria-expanded')).toBe('true');
      expect(screen.getByRole('combobox', { name: 'Choose Android build' })).toBeTruthy();
      expect(screen.getByRole('link', { name: 'Check this device →' }).getAttribute('href')).toBe('/android/tablet');
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);

      // Escape closes the popover and returns focus to the trigger.
      fireEvent.keyDown(document, { key: 'Escape' });
      expect(trigger.getAttribute('aria-expanded')).toBe('false');
      expect(screen.queryByRole('combobox', { name: 'Choose Android build' })).toBeNull();
      expect(document.activeElement).toBe(trigger);

      // Moving focus outside the link and popover (e.g. Shift+Tab) closes the popover (#4).
      fireEvent.click(trigger);
      expect(trigger.getAttribute('aria-expanded')).toBe('true');
      const undoLink = screen.getByRole('link', { name: 'Undo install' });
      act(() => { undoLink.focus(); });
      expect(trigger.getAttribute('aria-expanded')).toBe('false');
      expect(screen.queryByRole('combobox', { name: 'Choose Android build' })).toBeNull();

      // Choosing a build in the popover preserves the build and moves focus to the inline control on shrink, and preserves on Pixel Tablet (#2).
      fireEvent.click(trigger);
      const popSelect = screen.getByRole('combobox', { name: 'Choose Android build' }) as HTMLSelectElement;
      popSelect.focus();
      fireEvent.change(popSelect, { target: { value: '3' } });
      expect(popSelect.value).toBe('3');
      media.setCompact(true);
      const inlineSelect = screen.getByRole('combobox', { name: 'Choose Android build' }) as HTMLSelectElement;
      expect(inlineSelect.value).toBe('3');
      expect(document.activeElement).toBe(inlineSelect);

      // Switching back to desktop and picking Pixel Tablet keeps the chosen build too.
      media.setCompact(false);
      fireEvent.change(screen.getByRole('combobox', { name: 'Choose Android build' }), { target: { value: '2' } });
      fireEvent.click(screen.getByRole('radio', { name: 'Google Pixel Tablet' }));
      const tabletSelect = screen.getByRole('combobox', { name: 'Choose Android build' }) as HTMLSelectElement;
      expect(tabletSelect.value).toBe('2');
      expect(screen.queryByRole('button', { name: 'Download APK', expanded: false })).toBeNull();

      // Focusing inline APK select on Pixel Tablet, clicking empty page (blur with null relatedTarget), then clicking S1 Plus
      // must NOT auto-open the popover or steal focus from S1 Plus.
      tabletSelect.focus();
      fireEvent.change(tabletSelect, { target: { value: '3' } });
      fireEvent.pointerDown(document.body);
      fireEvent.blur(tabletSelect, { relatedTarget: null });
      const s1Radio = screen.getByRole('radio', { name: 'Aqara S1 Plus' });
      fireEvent.pointerDown(s1Radio);
      act(() => { s1Radio.focus(); });
      fireEvent.click(s1Radio);
      expect(screen.queryByRole('combobox', { name: 'Choose Android build' })).toBeNull();
      expect(screen.getByRole('button', { name: 'Download APK' }).getAttribute('aria-expanded')).toBe('false');
      expect(document.activeElement).toBe(s1Radio);

      // Still works identically without WebUSB.
      cleanup();
      Object.defineProperty(navigator, 'usb', { configurable: true, value: undefined });
      render(<Picker />);
      const noUsbTrigger = screen.getByRole('button', { name: 'Download APK' });
      expect(noUsbTrigger.getAttribute('aria-expanded')).toBe('false');
      fireEvent.click(noUsbTrigger);
      expect(screen.getByRole('combobox', { name: 'Choose Android build' })).toBeTruthy();
      expect(screen.getByRole('link', { name: 'Check this device →' }).getAttribute('href')).toBe('/android/tablet');
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    } finally {
      if (origUsb) Object.defineProperty(navigator, 'usb', origUsb);
    }
  });

  it('falls back to the APK build select when the migrated download button starts disabled across 860 px, in both directions', async () => {
    const deferred: Array<() => void> = [];
    let failNext = true;
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation(() => {
      if (failNext) return Promise.reject(new Error('offline'));
      return new Promise<Response>((_res, rej) => { deferred.push(() => { rej(new Error('offline')); }); });
    });

    try {
      render(<Picker />);
      // Desktop popover -> compact inline: enable the popover action button first, focus it, then shrink while replacement is still loading.
      fireEvent.click(screen.getByRole('button', { name: 'Download APK' }));
      const popRetry = await screen.findByRole('button', { name: 'Check again' });
      expect(popRetry).toHaveProperty('disabled', false);
      act(() => { popRetry.focus(); });
      expect(document.activeElement).toBe(popRetry);

      failNext = false;
      media.setCompact(true);
      const inlineSelect = screen.getByRole('combobox', { name: 'Choose Android build' });
      expect(document.activeElement).toBe(inlineSelect);

      // Finish inline loading -> enable inline action button -> focus it -> widen back while popover replacement is still loading.
      await act(async () => { deferred.shift()?.(); });
      const inlineRetry = await screen.findByRole('button', { name: 'Check again' });
      expect(inlineRetry).toHaveProperty('disabled', false);
      act(() => { inlineRetry.focus(); });
      expect(document.activeElement).toBe(inlineRetry);

      media.setCompact(false);
      const popSelect = screen.getByRole('combobox', { name: 'Choose Android build' });
      expect(document.activeElement).toBe(popSelect);

      // Moving focus away before the replacement finishes loading must not steal focus back later.
      const continueBtn = screen.getByRole('button', { name: 'Continue' });
      act(() => { continueBtn.focus(); });
      await act(async () => { deferred.shift()?.(); });
      expect(document.activeElement).toBe(continueBtn);
    } finally {
      fetchSpy.mockRestore();
    }
  });

  it('keeps the single search input mounted with focus and selection range intact when crossing 860 px', () => {
    render(<Picker />);
    const search = screen.getByRole('searchbox', { name: 'Search devices' }) as HTMLInputElement;
    act(() => { search.focus(); });
    fireEvent.change(search, { target: { value: 'shelly' } });
    search.setSelectionRange(2, 5);
    expect(document.activeElement).toBe(search);

    media.setCompact(true);
    expect(screen.getByRole('searchbox', { name: 'Search devices' })).toBe(search);
    expect(document.activeElement).toBe(search);
    expect(search.value).toBe('shelly');
    expect(search.selectionStart).toBe(2);
    expect(search.selectionEnd).toBe(5);

    media.setCompact(false);
    expect(screen.getByRole('searchbox', { name: 'Search devices' })).toBe(search);
    expect(document.activeElement).toBe(search);
    expect(search.value).toBe('shelly');
    expect(search.selectionStart).toBe(2);
    expect(search.selectionEnd).toBe(5);
  });

  it('scopes html scroll-padding-bottom strictly to pages containing the picker (#6)', () => {
    const css = readFileSync(join(process.cwd(), 'src/components/Picker.module.css'), 'utf8');
    const blocks = [...css.matchAll(/([^{}\r\n]+)\s*\{\s*scroll-padding-bottom:/g)].map((m) => m[1]!.trim());
    expect(blocks.length).toBeGreaterThanOrEqual(2);
    for (const sel of blocks) {
      expect(sel).toBe(':global(html):has(.page)');
    }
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

  it.each(['D156', '150-CAL'])('finds the Skylight Calendar by its %s model number', (value) => {
    render(<Picker />);
    fireEvent.change(screen.getByRole('searchbox'), { target: { value } });
    expect(screen.getByRole('radio', { name: 'Skylight Calendar 15, Alpha' })).toBeTruthy();
    expect(screen.getByText(/Keep Skylight and its watchdog enabled/)).toBeTruthy();
  });

  it('matches visible short labels and localized generic labels in search, supports multi-result tablet selection, and restores cleanly', async () => {
    render(<Picker />);
    const stage = screen.getByRole('complementary', { name: 'Selected panel' });
    const search = screen.getByRole('searchbox', { name: 'Search devices' });

    // Typing a query that still matches the current selection leaves the active device untouched.
    fireEvent.change(search, { target: { value: 'Aqara' } });
    expect(stage.querySelector('[data-morph-device]')?.getAttribute('data-morph-device')).toBe('aqara-s1-plus');

    // Visible generic label ("Any tablet or phone") matches search.
    fireEvent.change(search, { target: { value: 'any tablet' } });
    expect(screen.getByRole('radio', { name: 'Any tablet or phone, Generic Android' })).toBeTruthy();

    // Short Shelly label ("X1i") AND full name ("Wall Display") both match search.
    fireEvent.change(search, { target: { value: 'x1i' } });
    expect(screen.getByRole('radio', { name: 'X1i, Shelly Wall Display X1i' })).toBeTruthy();

    // Multi-result tablet search lets the user switch between matching tested tablets.
    fireEvent.change(search, { target: { value: 'Galaxy' } });
    const tab2016 = screen.getByRole('radio', { name: 'Samsung Galaxy Tab A 10.1 (2016)' });
    const tab2019 = screen.getByRole('radio', { name: 'Samsung Galaxy Tab A 10.1 (2019)' });
    expect(tab2016).toBeTruthy();
    expect(tab2019).toBeTruthy();
    fireEvent.click(tab2019);
    expect(within(stage).getByRole('heading', { name: 'Samsung Galaxy Tab A 10.1 (2019)' })).toBeTruthy();
    expect(stage.querySelector('[data-morph-device]')?.getAttribute('data-morph-device')).toBe('samsung-galaxy-tab-a-10-1-2019');
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');

    // No match dims the stage and disables Continue.
    fireEvent.change(search, { target: { value: 'nonexistent-xyz' } });
    expect(screen.getByText(/No devices match your search/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', true);

    // Clearing search restores the previously picked device and re-enables Continue.
    fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));
    expect(within(stage).getByRole('heading', { name: 'Samsung Galaxy Tab A 10.1 (2019)' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', false);

    // Localized generic label in German also matches search and appears first in its accessible name.
    cleanup();
    render(
      <I18nProvider loaders={{ kiln: loadKiln }} initial={{ lang: 'de', catalogs: { kiln: deKiln } }}>
        <Picker />
      </I18nProvider>,
    );
    const deRadio = await screen.findByRole('radio', { name: 'Beliebiges Tablet oder Smartphone, Generic Android' });
    expect(deRadio).toBeTruthy();
    const deSearch = screen.getByRole('searchbox');
    fireEvent.change(deSearch, { target: { value: 'Beliebiges Tablet' } });
    expect(screen.getByRole('radio', { name: 'Beliebiges Tablet oder Smartphone, Generic Android' })).toBeTruthy();
  });

  it('on phones: handles pointer vs keyboard activation, shows install time in details, restores focus on close/resize, and clears details across breakpoints', () => {
    media = makeMediaController(true);
    window.matchMedia = media.matchMedia;

    render(<Picker />);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Continue' }).className).toMatch(/\bember\b/);
    expect(screen.getByRole('link', { name: 'Check this device →' }).getAttribute('href')).toBe('/android/tablet');

    // Pointer click on a pill selects it without opening What you'll need; keyboard ArrowDown from search focuses radio.
    const toggle = screen.getByRole('button', { name: "What you'll need" });
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    const search = screen.getByRole('searchbox', { name: 'Search devices' });
    search.focus();
    fireEvent.keyDown(search, { key: 'ArrowDown' });
    expect(document.activeElement).toBe(screen.getByRole('radio', { name: 'Aqara S1 Plus' }));
    expect(toggle.getAttribute('aria-expanded')).toBe('false');

    // Pointer click on another device changes selection without hijacking into details view.
    fireEvent.click(screen.getByRole('radio', { name: 'X1i, Shelly Wall Display X1i' }));
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    fireEvent.click(screen.getByRole('radio', { name: 'Aqara S1 Plus' }));

    // Opening details shows install time inside the details panel; closing returns focus to the toggle button.
    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(toggle.textContent).toBe('Back to the list');
    const stage = screen.getByRole('complementary', { name: 'Selected panel' });
    expect(within(stage).getByText('Usually about 10 minutes')).toBeTruthy();

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(document.activeElement).toBe(toggle);

    // Breakpoint case (B1): open details on phone -> widen past 860 px -> search with 0 matches -> narrow back.
    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    media.setCompact(false);
    // Focus moved safely to the checked radio after leaving compact details.
    expect(document.activeElement).toBe(screen.getByRole('radio', { name: 'Aqara S1 Plus' }));
    fireEvent.change(screen.getByRole('searchbox', { name: 'Search devices' }), { target: { value: 'no-such-device-zzz' } });
    expect(screen.getByText(/No devices match your search/)).toBeTruthy();
    media.setCompact(true);
    // Details stays closed (no stuck needOpen hiding search/catalog/download).
    const pickerSection = document.querySelector('section[aria-labelledby="pick"]')!;
    expect(pickerSection.className).not.toContain('needOpen');
    expect(screen.getByRole('searchbox', { name: 'Search devices' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Clear search' })).toBeTruthy();
    expect(screen.getByRole('combobox', { name: 'Choose Android build' })).toBeTruthy();
  });

  it('says what the picked frame needs, from its data, its way back, and its install time', () => {
    render(<Picker />);
    const needs = within(document.querySelector<HTMLElement>('[aria-labelledby="needs"]')!);
    expect(needs.getByText('Chrome or Edge on this computer')).toBeTruthy();
    expect(needs.getByText('A USB-C data cable, plugged straight into this computer')).toBeTruthy();
    expect(needs.getByText(/Kiln saves a backup of your panel before writing anything, and Undo restores its original software\./)).toBeTruthy();
    expect(screen.getByText('Usually about 10 minutes')).toBeTruthy();
    expect(INSTALLERS['aqara-s1-plus']!.picker!.needs.join(' ')).not.toMatch(/minute/);
    expect(INSTALLERS['aqara-s1-plus']!.words?.time?.total).toBe('about 10 minutes');
  });

  it('offers a returning person set-up for the picked frame, and Undo only where the frame has undo routes', () => {
    render(<Picker />);
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/aqara-s1-plus/set-up');
    expect(screen.getByRole('link', { name: 'Undo install' }).getAttribute('href')).toBe('/aqara-s1-plus/undo');
    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/lululemon-mirror/set-up');
    expect(screen.getByRole('link', { name: 'Undo install' }).getAttribute('href')).toBe('/lululemon-mirror/undo');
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

describe('DeviceMorphStage reduced-motion and image error resilience', () => {
  it('finishes an active morph immediately when reduced motion turns on mid-flight, and keeps failed images hidden', () => {
    let reduced = false;
    const listeners = new Set<() => void>();
    window.matchMedia = ((q: string) => ({
      get matches() { return q.includes('reduce') ? reduced : false; },
      media: q,
      addEventListener(_ev: string, fn: () => void) { if (q.includes('reduce')) listeners.add(fn); },
      removeEventListener(_ev: string, fn: () => void) { if (q.includes('reduce')) listeners.delete(fn); },
    })) as never;

    const s1 = FRAMES.find((f) => f.id === 'aqara-s1-plus')!;
    const mirror = FRAMES.find((f) => f.id === 'lululemon-mirror')!;
    const mirrorPose = poseFromModel(mirror.id, mirror.model, DESKTOP_STAGE);

    const { rerender, container } = render(<DeviceMorphStage design={s1} />);
    rerender(<DeviceMorphStage design={mirror} />);

    // Mid-flight, body has not yet reached mirrorPose.height; enabling reduced motion snaps it at once.
    reduced = true;
    act(() => { for (const fn of listeners) fn(); });
    const body = container.querySelector<HTMLElement>('[data-morph-device] > div:last-child')!;
    expect(body.style.width).toBe(`${mirrorPose.width}px`);
    expect(body.style.height).toBe(`${mirrorPose.height}px`);

    // If the screen render fails to load, hide it cleanly (calm dark glass, no broken image).
    const img = container.querySelector('img')!;
    fireEvent.error(img);
    expect(img.style.opacity).toBe('0');
    expect(img.style.visibility).toBe('hidden');
  });

  it('keeps an undecoded image hidden even if it becomes the outgoing screen during a rapid switch (#7)', () => {
    const origDecode = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, 'decode');
    const pending = new Promise<void>(() => {});
    Object.defineProperty(HTMLImageElement.prototype, 'decode', { configurable: true, value: () => pending });
    try {
      const s1 = FRAMES.find((f) => f.id === 'aqara-s1-plus')!;
      const mirror = FRAMES.find((f) => f.id === 'lululemon-mirror')!;
      const square = FRAMES.find((f) => f.id === 'shelly-wall-display-x1i')!;

      const { rerender, container } = render(<DeviceMorphStage design={s1} />);
      // Switch to Mirror before S1 has decoded: S1 becomes outgoingImg and must remain opacity 0.
      rerender(<DeviceMorphStage design={mirror} />);
      const imgs = [...container.querySelectorAll('img')];
      expect(imgs.length).toBeGreaterThanOrEqual(2);
      for (const el of imgs) {
        expect(el.style.opacity).toBe('0');
      }
      // Switch again to Square while Mirror is also undecoded: both outgoing and incoming stay opacity 0.
      rerender(<DeviceMorphStage design={square} />);
      for (const el of container.querySelectorAll('img')) {
        expect(el.style.opacity).toBe('0');
      }
    } finally {
      if (origDecode) Object.defineProperty(HTMLImageElement.prototype, 'decode', origDecode);
      else delete (HTMLImageElement.prototype as unknown as { decode?: unknown }).decode;
    }
  });
});

describe('SSR hydration without mismatches or initial flicker', () => {
  it('hydrates Picker with S1 Plus and a second device with zero console errors when Image.prototype.decode exists on the client', () => {
    const mirror = FRAMES.find((f) => f.id === 'lululemon-mirror')!;
    const mirrorOnlyGroup = [mirror];
    const cases: Array<{ name: string; frames?: readonly FrameDesign[]; expectedId: string; expectedOpacity: string; reduced: boolean }> = [
      { name: 'S1 Plus default', frames: undefined, expectedId: 'aqara-s1-plus', expectedOpacity: '1', reduced: false },
      { name: 'S1 Plus reduced motion', frames: undefined, expectedId: 'aqara-s1-plus', expectedOpacity: '1', reduced: true },
      { name: 'lululemon Studio Mirror first', frames: mirrorOnlyGroup, expectedId: 'lululemon-mirror', expectedOpacity: '0.92', reduced: false },
    ];

    const origImageDesc = Object.getOwnPropertyDescriptor(globalThis, 'Image');
    const origDecodeDesc = Object.getOwnPropertyDescriptor(Image.prototype, 'decode');
    const pending = new Promise<void>(() => {});

    for (const c of cases) {
      const errors: string[] = [];
      const errSpy = vi.spyOn(console, 'error').mockImplementation((...args: unknown[]) => {
        errors.push(args.map(String).join(' '));
      });
      const warnSpy = vi.spyOn(console, 'warn').mockImplementation((...args: unknown[]) => {
        errors.push(args.map(String).join(' '));
      });

      const container = document.createElement('div');
      document.body.appendChild(container);
      const roots: Root[] = [];

      try {
        window.matchMedia = ((q: string) => ({
          matches: q.includes('reduce') ? c.reduced : false,
          media: q,
          addEventListener() {},
          removeEventListener() {},
        })) as never;

        // Server render: no browser Image constructor, matching Node SSR.
        Object.defineProperty(globalThis, 'Image', { configurable: true, value: undefined });
        const html = renderToString(c.frames ? <Picker frames={c.frames} /> : <Picker />);
        container.replaceChildren(...new DOMParser().parseFromString(html, 'text/html').body.childNodes);

        // Restore browser Image with pending decode() before client hydration.
        if (origImageDesc) Object.defineProperty(globalThis, 'Image', origImageDesc);
        Object.defineProperty(Image.prototype, 'decode', { configurable: true, value: () => pending });

        expect(container.querySelector('[data-morph-device]')?.getAttribute('data-morph-device'), `${c.name} SSR device`).toBe(c.expectedId);
        const imgBefore = container.querySelector<HTMLImageElement>('[data-morph-device] img');
        expect(imgBefore?.style.opacity, `${c.name} SSR`).toBe(c.expectedOpacity);

        act(() => {
          roots.push(
            hydrateRoot(
              container,
              c.frames ? <Picker frames={c.frames} /> : <Picker />,
              {
                onRecoverableError(err) {
                  errors.push(err instanceof Error ? err.message : String(err));
                },
              },
            ),
          );
        });

        expect(errors, c.name).toEqual([]);
        const imgAfter = container.querySelector<HTMLImageElement>('[data-morph-device] img');
        expect(imgAfter, `${c.name} keeps SSR img node`).toBe(imgBefore);
        expect(imgAfter?.style.opacity, `${c.name} stays visible after hydration`).toBe(c.expectedOpacity);
      } finally {
        for (const r of roots) {
          act(() => { r.unmount(); });
        }
        container.remove();
        if (origImageDesc) Object.defineProperty(globalThis, 'Image', origImageDesc);
        if (origDecodeDesc) Object.defineProperty(Image.prototype, 'decode', origDecodeDesc);
        else delete (Image.prototype as unknown as { decode?: unknown }).decode;
        errSpy.mockRestore();
        warnSpy.mockRestore();
      }
    }
  });
});
