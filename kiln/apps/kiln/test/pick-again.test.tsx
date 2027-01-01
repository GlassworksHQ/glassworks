// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/shelly-wall-display-xl" }
// After a good write the browser's list may not have the panel: what the sheet offers then, and that nobody is stuck in it.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { KilnFrame } from '@glassworks/kiln-core';
import { LoaderStopped } from '@glassworks/kiln-core';
import { kilnFrame as nspanel } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnFrame as xl } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { LeaveGuard } from '../src/components/LeaveGuard';
import { explain } from '../src/wizard/explain';
import { registry } from '../src/wizard/registry';
import { Wizard } from '../src/wizard/Wizard';
import { device, installed, page as freshPage } from './faults/firstStart';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

beforeEach(() => {
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  Object.defineProperty(navigator, 'usb', { configurable: true, value: { getDevices: async () => [], addEventListener() {}, removeEventListener() {} } });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.useFakeTimers(); localStorage.clear(); sessionStorage.clear();
});
afterEach(() => { cleanup(); registry.clear(); vi.useRealTimers(); });

const pass = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
const sheet = () => screen.getByRole('dialog');
const button = (name: string) => within(sheet()).queryByRole('button', { name });
const click = async (name: string) => { fireEvent.click(screen.getByRole('button', { name })); await pass(100); };
const leave = () => { const e = new Event('beforeunload', { cancelable: true }); dispatchEvent(e); return e.defaultPrevented; };

/** An install that just restarted the panel, at the pick, on screen. */
async function atThePick(frame: KilnFrame = nspanel) {
  const t = await installed();
  await pass(30_000);
  expect(t.s.store.state.ask?.kind).toBe('adb');
  render(<><LeaveGuard /><Wizard session={t.s} frame={frame} base="/first-start" /></>);
  return t;
}

describe('the pick after a good write', () => {
  it('says it isn\'t finished, and what is still missing', async () => {
    await atThePick();
    expect(sheet().textContent).toContain('Not finished yet: pick the panel');
    expect(sheet().textContent).toContain('The new software is already on your panel. Glassworks itself still has to be installed.');
    expect(sheet().textContent).not.toContain('we\'re in');
  });

  it('a closed list says so in Kiln\'s words and opens the help, with a way out', async () => {
    await atThePick();
    expect(button('Finish later')).toBeNull();
    await click('Pick the panel'); // nothing is plugged in: the list closes empty
    expect(screen.getByRole('alert').textContent).toBe('Nothing was picked. Click the button again to open the list. Not in the list yet? Give it a minute, then open the list again.');
    const steps = within(screen.getByRole('list', { name: 'What to do' })).getAllByRole('listitem').map((x) => x.textContent);
    expect(steps).toHaveLength(4);
    expect(steps[0]).toContain('What do you see on your panel?');
    expect(steps[1]).toContain('minutes');
    expect(steps[2]).toContain('data cable');
    expect(steps[3]).toContain('adb kill-server');
    expect(button('Finish later')).toBeTruthy();
  });

  it('opens by hand, and by itself after two minutes; closed by hand, it stays closed until the next empty list', async () => {
    await atThePick();
    expect(button('Finish later')).toBeNull();
    await click('I don’t see my panel');
    expect(button('Finish later')).toBeTruthy();
    await click('I don’t see my panel');
    expect(button('Finish later')).toBeNull();
    await pass(3 * 60_000);
    expect(button('Finish later')).toBeNull();
    await click('Pick the panel');
    expect(button('Finish later')).toBeTruthy();
    cleanup();
    await atThePick();
    await pass(110_000);
    expect(button('Finish later')).toBeNull();
    await pass(15_000);
    expect(button('Finish later')).toBeTruthy();
  });

  it('each answer says what to do next, for this panel\'s own cable and power', async () => {
    await atThePick(xl);
    await click('I don’t see my panel');
    for (const [answer, says] of [['Home screen', /tap Allow/], ['A message that it’s starting', /until Glassworks is installed/], ['Startup logo', /Step 3/], ['Blank screen', /stays dark/]] as const) {
      await click(answer);
      expect(sheet().textContent).toMatch(says);
    }
    expect(sheet().textContent).toContain('Use a USB-C to USB-A data cable');
    expect(sheet().textContent).toContain('powered 5 V / 3 A USB hub');
    expect(sheet().textContent).not.toContain('not a hub'); // Kiln's own line would contradict the frame's
  });

  it.each([['a panel whose radio may still be written', nspanel, true], ['any other', xl, false]])('%s: what it says about the cable', async (_, frame, radio) => {
    await atThePick(frame);
    await click('I don’t see my panel');
    expect(sheet().textContent!.includes('Leave your panel plugged in for the first five minutes')).toBe(radio);
    expect(sheet().textContent).not.toMatch(/unplug/i);
  });

  it('Finish later ends on a calm page with the next step, and set-up goes on from there', async () => {
    const t = await atThePick();
    await click('I don’t see my panel');
    await click('Finish later');
    await t.wait;
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(t.s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'later' } });
    expect(t.s.store.state.failure).toBeUndefined();
    const page = document.querySelector('section.card')!;
    expect(page.textContent).toContain('You can finish this later');
    expect(page.textContent).toContain('Glassworks itself still has to be installed.');
    expect(page.textContent).toContain(nspanel.asks.connect.pick);
    expect(page.querySelector('a')!.getAttribute('href')).toBe('/first-start/set-up');
    expect(leave()).toBe(false); // they chose to go
    await click('Finish setting up');
    await pass(1000);
    expect(t.s.store.state.ask?.kind).toBe('connect');
    const a = device({ serial: 'a' });
    await t.pick(a);
    expect(t.s.store.state).not.toMatchObject({ setup: { phase: 'later' } });
    expect(t.s.store.state.failure).toBeUndefined();
  });

  it('Finish later lets go of a panel Kiln was just looking at, and set-up opens it only after that', async () => {
    const t = await atThePick();
    const slow = device({ serial: 'a', slow: 5000 });
    t.usb.on = [slow];
    await pass(1500); // Kiln's own look has begun
    expect(slow.open).toBe(1);
    t.s.asks.finishLater();
    await pass(10);
    expect(t.s.store.state.setup.phase).toBe('later');
    void t.s.route('resume');
    await pass(20_000);
    expect(slow.clash).toBeUndefined();
    expect(slow.open).toBeLessThanOrEqual(1);
  });

  it('not while the browser\'s list is open', async () => {
    const t = await atThePick();
    t.usb.leftOpen = true;
    void t.s.asks.click();
    await pass(3 * 60_000);
    expect(button('Finish later')).toBeNull();
    expect(t.s.asks.finishLater()).toBe(false);
  });

  it('on the page that goes on with set-up too, which has its own Not now', async () => {
    const s = freshPage({ on: [] });
    void s.route('resume');
    await pass(3000);
    render(<Wizard session={s} frame={nspanel} base="/first-start" />);
    await click('I don’t see my panel');
    expect(sheet().textContent).toContain('What do you see on your panel?');
    expect(button('Finish later')).toBeNull();
    expect(button('Not now')).toBeTruthy();
    s.close();
  });
});

describe('leaving the page', () => {
  it('asks while the panel is still to be picked, without keeping the screen on', async () => {
    const request = vi.fn(async () => ({ release: async () => {} }));
    Object.defineProperty(navigator, 'wakeLock', { configurable: true, value: { request } });
    const t = await atThePick();
    expect(leave()).toBe(true);
    expect(request).not.toHaveBeenCalled();
    act(() => { t.s.store.dispatch({ type: 'ask-end' }); t.s.store.dispatch({ type: 'setup', setup: { phase: 'settings', update: false } }); });
    expect(leave()).toBe(false); // the form waits for the person
    act(() => { t.s.store.dispatch({ type: 'setup', setup: { phase: 'settings', update: false, installing: [{ step: 'apk', apk: 'kiosk', stage: 'install' }] } }); });
    expect(leave()).toBe(true);
    expect(request).toHaveBeenCalledWith('screen');
  });
});

describe('a panel that is installed already', () => {
  const link = () => screen.queryByRole('link', { name: 'Finish setting up' });

  it('Connect has the way to its set-up; Undo doesn\'t', () => {
    const s = freshPage({ on: [] });
    render(<Wizard session={s} frame={xl} base="/shelly-wall-display-xl" />);
    expect(link()!.getAttribute('href')).toBe('/shelly-wall-display-xl/set-up');
    act(() => { s.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' }); });
    expect(link()).toBeNull();
    s.close();
  });

  it('still in Android at Connect: set-up comes before the steps into recovery mode', () => {
    const s = freshPage({ on: [] });
    s.store.dispatch({ type: 'fail', failure: explain(new LoaderStopped('android', 'USB ID 2207:0006'), 1, 'none') });
    render(<Wizard session={s} frame={xl} base="/shelly-wall-display-xl" />);
    const fix = screen.getByText('What to try next');
    expect(link()!.compareDocumentPosition(fix) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    s.close();
  });
});
