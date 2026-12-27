// @vitest-environment jsdom
// The picker: s1.edm.sh's old #/ links, the running install's way back, and Continue during one.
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

  it('shows the frames, and Continue goes to the picked one\'s start', () => {
    render(<Picker />);
    // stable: no stage in its name and no pill, and every frame can be picked
    expect(screen.getByRole('radio', { name: 'Aqara S1 Plus' })).toHaveProperty('dataset.state', 'checked');
    expect(screen.getByRole('radio', { name: 'lululemon Studio Mirror' })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: /^lululemon Studio Mirror 1\.1/ })).toHaveProperty('disabled', false);
    expect(screen.getByRole('radio', { name: 'Generic Android' })).toHaveProperty('disabled', false);
    expect(screen.queryByRole('radio', { name: 'Google Pixel Tablet' })).toBeNull();
    const pills = (name: string) => screen.getByRole('radio', { name }).textContent ?? '';
    for (const name of ['Aqara S1 Plus', 'lululemon Studio Mirror', 'Generic Android']) expect(pills(name), name).not.toMatch(/Stable|Beta/);
    expect(screen.queryByText(/still working/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenCalledWith('/aqara-s1-plus');
    // another frame is picked and continued like the first: its route, opened to everyone
    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/lululemon-mirror');
    fireEvent.click(screen.getByRole('radio', { name: 'Generic Android' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');
    expect(screen.getByText('Already installed on Generic Android?')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/android/set-up');
    expect(screen.getAllByText(INSTALLERS['generic-android']!.picker!.needs[0]!).length).toBeGreaterThan(0);
    // the summary and install tags reach screen readers as the card's description
    const s1 = screen.getByRole('radio', { name: 'Aqara S1 Plus' });
    const described = (s1.getAttribute('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '').join(' ');
    expect(described).toContain(FRAMES.find((f) => f.id === 'aqara-s1-plus')!.summary);
    expect(described).toMatch(/Medium install.*Reversible.*Modifies Android/);
  });

  it('a tested device says who tested it and on what, to screen readers too (#700)', () => {
    render(<Picker />);
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'Samsung' } });
    const tab = screen.getByRole('radio', { name: 'Samsung Galaxy Tab A 10.1 (2016)' });
    expect(tab).toHaveProperty('disabled', false);
    const described = (tab.getAttribute('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '').join(' ');
    expect(described).toContain('Tested by the community on LineageOS');
    fireEvent.click(tab);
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

describe('the picker, split 3D catalog + sticky inspector rail', () => {
  const group = (id: string) => document.querySelector<HTMLElement>(`[aria-labelledby="${id}"]`)!;
  const names = (id: string) => [...group(id).querySelectorAll('[role=radio]')].map((r) => r.getAttribute('aria-label'));

  // the frames Kiln can't install yet, from their data: Coming soon shows only while there is one
  const soon = FRAMES.filter((f) => !(ships(f.status) && kilnRoute(f)));

  it('lists full frames, other frames, then Android, and disables Coming soon', () => {
    render(<Picker />);
    expect(screen.getByRole('heading', { name: 'Full frames' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'More Kiln frames' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Any Android tablet or phone' })).toBeTruthy();
    expect(names('full-frames')).toEqual(expect.arrayContaining(['Aqara S1 Plus']));
    expect(names('more-frames')).toEqual(expect.arrayContaining(['lululemon Studio Mirror']));
    expect(names('android-group')).toEqual(['Generic Android']);
    const ready = screen.getByRole('radiogroup', { name: 'Ready to install' });
    const allInstallable = [...ready.querySelectorAll('[role=radio]')].map((r) => r.getAttribute('aria-label'));
    expect(allInstallable).toEqual([...names('full-frames'), ...names('more-frames'), ...names('android-group')]);
    expect(allInstallable.every((n) => !/not installable/.test(n ?? ''))).toBe(true);
    if (soon.length === 0) {
      expect(screen.queryByRole('heading', { name: 'Coming soon' })).toBeNull();
      return;
    }
    expect(screen.getByRole('heading', { name: 'Coming soon' })).toBeTruthy();
    expect(names('soon').length).toBe(soon.length);
    expect([...group('soon').querySelectorAll('[role=radio]')].every((r) => r.hasAttribute('disabled') || r.getAttribute('data-disabled') !== null)).toBe(true);
  });

  it('keeps What you\'ll need, Clarity and the single Ember Continue action in the sticky inspector rail, with no "Your panel" card', () => {
    render(<Picker />);
    const rail = screen.getByRole('complementary', { name: 'Selected panel' });
    expect(within(rail).getByRole('heading', { name: 'Aqara S1 Plus' })).toBeTruthy();
    expect(within(rail).getByRole('group', { name: "What you'll need" })).toBeTruthy();
    expect(within(rail).getByRole('button', { name: 'Continue' }).className).toMatch(/\bember\b/);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    expect(screen.queryByText('Your panel')).toBeNull();
  });

  it('shows derived Clarity grades on measured frames and "not measured yet" on unmeasured ones', () => {
    render(<Picker />);
    const rail = screen.getByRole('complementary', { name: 'Selected panel' });
    const s1Clarity = CLARITY['aqara-s1-plus']!;
    expect(s1Clarity.state).toBe('graded');
    if (s1Clarity.state === 'graded') {
      expect(within(rail).getByText(`${s1Clarity.name} ${s1Clarity.grade}`)).toBeTruthy();
    }
    // The S1 publishes its Vitro grade (frame.json), so the rail shows it under the web grade, each with its report link.
    const s1Vitro = VITRO_CLARITY['aqara-s1-plus']!;
    expect(s1Vitro.state).toBe('graded');
    if (s1Vitro.state === 'graded') {
      expect(within(rail).getByText(`${s1Vitro.name} with Vitro ${s1Vitro.grade}`)).toBeTruthy();
    }
    // Each report link has its own accessible name: the frame's grade, then Vitro's.
    expect(within(rail).getByRole('link', { name: /^Full report/ }).getAttribute('href')).toBe('https://www.glassworks.dev/frames/aqara-s1-plus#clarity');
    expect(within(rail).getByRole('link', { name: 'Vitro full report' }).getAttribute('href')).toBe('https://www.glassworks.dev/frames/aqara-s1-plus#clarity');

    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'Pixel' } });
    const pixelClarity = CLARITY['google-pixel-tablet']!;
    expect(pixelClarity.state).toBe('graded');
    if (pixelClarity.state === 'graded') {
      expect(within(rail).getByText(`${pixelClarity.name} ${pixelClarity.grade}`)).toBeTruthy();
    }

    fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'Samsung' } });
    expect(within(rail).getByText('Clarity · not measured yet')).toBeTruthy();
  });

  it('shows all matching tested tablets with the same installer until the base matches', () => {
    render(<Picker />);
    const search = screen.getByRole('searchbox');
    fireEvent.change(search, { target: { value: 'tested by' } });
    for (const name of ['Google Pixel Tablet', 'Samsung Galaxy Tab A 10.1 (2016)', 'Samsung Galaxy Tab A 10.1 (2019)']) {
      fireEvent.click(screen.getByRole('radio', { name }));
      expect(within(screen.getByLabelText('Selected panel')).getByRole('heading', { name })).toBeTruthy();
    }
    fireEvent.change(search, { target: { value: 'Android' } });
    expect(screen.getByRole('radio', { name: /Generic Android/ })).toBeTruthy();
    expect(screen.queryByRole('radio', { name: /Google Pixel Tablet/ })).toBeNull();
  });

  it('keeps selection in sync with search and restores the catalog when cleared', () => {
    render(<Picker />);
    const rail = screen.getByRole('complementary', { name: 'Selected panel' });

    const search = screen.getByRole('searchbox', { name: 'Search devices' });
    fireEvent.change(search, { target: { value: 'Pixel' } });
    expect(screen.getByRole('radio', { name: 'Google Pixel Tablet' })).toBeTruthy();
    expect(screen.queryByRole('radio', { name: 'Aqara S1 Plus' })).toBeNull();
    expect(within(rail).getByRole('heading', { name: 'Google Pixel Tablet' })).toBeTruthy();
    fireEvent.click(within(rail).getByRole('button', { name: 'Continue' }));
    expect(router.push).toHaveBeenLastCalledWith('/android');

    fireEvent.change(search, { target: { value: 'nonexistent-xyz' } });
    expect(screen.getByText(/No devices match your search/)).toBeTruthy();
    expect(within(rail).getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', true);
    fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));
    expect(within(rail).getByRole('heading', { name: 'Aqara S1 Plus' })).toBeTruthy();
    expect(within(rail).getByRole('button', { name: 'Continue' })).toHaveProperty('disabled', false);
  });

  it('on narrow viewports: ignores synthetic arrow-key clicks, opens on pointer click or Details, and restores focus on close or resize', () => {
    const prev = window.matchMedia;
    let isNarrow = true;
    const listeners = new Set<() => void>();
    window.matchMedia = ((q: string) => ({
      get matches() { return q.includes('980px') ? isNarrow : false; },
      media: q,
      addEventListener(_: string, fn: () => void) { if (q.includes('980px')) listeners.add(fn); },
      removeEventListener(_: string, fn: () => void) { listeners.delete(fn); },
    })) as never;
    try {
      render(<Picker />);
      expect(screen.queryByRole('complementary', { name: 'Selected panel' })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Continue' })).toBeNull();
      expect(screen.getByRole('link', { name: 'Check this device →' }).getAttribute('href')).toBe('/android/tablet');
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);

      // Programmatic click (detail: 0, as Radix RadioGroup dispatches on arrow-key navigation) selects without opening the modal
      const mirrorRadio = screen.getByRole('radio', { name: 'lululemon Studio Mirror' });
      fireEvent.click(mirrorRadio, { detail: 0 });
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(mirrorRadio).toHaveProperty('dataset.state', 'checked');

      // Explicit pointer click (detail: 1) opens the sheet and restores focus to that card on close
      fireEvent.click(mirrorRadio, { detail: 1 });
      const cardDialog = screen.getByRole('dialog');
      expect(within(cardDialog).getByRole('heading', { name: 'lululemon Studio Mirror' })).toBeTruthy();
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
      fireEvent.click(within(cardDialog).getByRole('button', { name: 'Close' }));
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(document.activeElement).toBe(mirrorRadio);

      // Opening via the Details button restores focus back to Details on close
      const detailsBtn = screen.getByRole('button', { name: 'Details' });
      fireEvent.click(detailsBtn);
      const detailsDialog = screen.getByRole('dialog');
      expect(within(detailsDialog).getByRole('button', { name: 'Continue' })).toBeTruthy();
      expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
      fireEvent.click(within(detailsDialog).getByRole('button', { name: 'Close' }));
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(document.activeElement).toBe(detailsBtn);

      // Widening past 980px while Details sheet is open unmounts Details and falls back to the checked radio
      fireEvent.click(detailsBtn);
      expect(screen.getByRole('dialog')).toBeTruthy();
      act(() => {
        isNarrow = false;
        for (const fn of listeners) fn();
      });
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(document.activeElement).toBe(mirrorRadio);
    } finally {
      window.matchMedia = prev;
    }
  });

  it('says what the picked frame needs, from its data, and its way back', () => {
    render(<Picker />);
    const needs = within(group('needs'));
    expect(needs.getByText('Chrome or Edge on this computer')).toBeTruthy();
    expect(needs.getByText('A USB-C data cable, plugged straight into this computer')).toBeTruthy();
    expect(needs.getByText(/Kiln backs up the panel before writing anything, and Undo restores its original software\./)).toBeTruthy();
  });

  it('offers a returning person set-up for the picked frame, and Undo only where the frame has undo routes', () => {
    render(<Picker />);
    expect(screen.getByText('Already installed on Aqara S1 Plus?')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/aqara-s1-plus/set-up');
    expect(screen.getByRole('link', { name: 'Undo an install' }).getAttribute('href')).toBe('/aqara-s1-plus/undo');
    fireEvent.click(screen.getByRole('radio', { name: 'lululemon Studio Mirror' }));
    expect(screen.getByRole('link', { name: 'Finish setting up' }).getAttribute('href')).toBe('/lululemon-mirror/set-up');
    // the Mirror's in-place install keeps a restore point, with routes of its own: someone back on another day finds it
    expect(screen.getByRole('link', { name: 'Undo an install' }).getAttribute('href')).toBe('/lululemon-mirror/undo');
    expect(within(group('needs')).getByText('A micro-USB data cable')).toBeTruthy();
  });

  it('the S1\'s time on the picker is its install\'s own words, said once', () => {
    render(<Picker />);
    const needs = document.querySelector<HTMLElement>('[aria-labelledby="needs"]')!;
    expect(within(needs).getAllByText('About 10 minutes')).toHaveLength(1);
    // one source: the picker's list has no time of its own, the line comes from words.time.total
    expect(INSTALLERS['aqara-s1-plus']!.picker!.needs.join(' ')).not.toMatch(/minute/);
    expect(INSTALLERS['aqara-s1-plus']!.words?.time?.total).toBe('about 10 minutes');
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
