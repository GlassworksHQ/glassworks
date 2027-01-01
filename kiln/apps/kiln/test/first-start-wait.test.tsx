// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/shelly-wall-display-xl" }
// After the install, Kiln waits for the person to pick the panel: what the page says meanwhile, that the wait has no
// end, and what helps when Android didn't start.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AdbAuthTimeout, AdbBusy } from '@glassworks/adb';
import { StartupUnconfirmed } from '@glassworks/kiln-core';
import { kilnFrame as nspanel } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnFrame as xl } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { demoSession } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { registry } from '../src/wizard/registry';
import { Failure } from '../src/wizard/screens';
import { initial } from '../src/wizard/state';
import { Wizard } from '../src/wizard/Wizard';
import { device, installed, page as freshPage } from './faults/firstStart';
import { demoFrame } from './s1-frame';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

beforeEach(() => {
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  Object.defineProperty(navigator, 'usb', { configurable: true, value: { getDevices: async () => [], addEventListener() {}, removeEventListener() {} } });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);

describe('while Kiln waits for the pick', () => {
  beforeEach(() => { vi.useFakeTimers(); localStorage.clear(); sessionStorage.clear(); });
  afterEach(() => { cleanup(); registry.clear(); vi.useRealTimers(); });
  const page = (t: Awaited<ReturnType<typeof installed>>) => { cleanup(); render(<Wizard session={t.s} frame={nspanel} base="/first-start" />); };
  const behind = () => document.querySelector('section.card')!.textContent;

  it('says the software is on the panel and that it waits, without a clock; picked after 20 minutes, it goes on', async () => {
    const t = await installed();
    await pass(5000);
    page(t);
    expect(behind()).toMatch(/Starting your panel/);
    expect(behind()).toMatch(/so far/);
    await pass(25_000);
    expect(t.s.store.state.ask?.kind).toBe('adb');
    page(t);
    expect(screen.getByRole('dialog').textContent).toContain('Glassworks itself still has to be installed. Take your time: Kiln waits until you pick the panel.');
    expect(screen.getByRole('dialog').textContent).toContain('Does its screen still say it’s starting? That’s fine. Pick the panel, and Kiln goes on.');
    // a screen reader reads all of it when the sheet opens: the sheet's text, then the button, which has the focus, with its line
    const said = (e: Element) => document.getElementById(e.getAttribute('aria-describedby')!)!.textContent;
    expect(said(screen.getByRole('dialog'))).toContain('Kiln waits until you pick the panel.');
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Pick the panel' }));
    expect(said(document.activeElement!)).toContain('That’s fine.');
    expect(screen.getByRole('dialog').textContent).not.toContain('Not in the list yet?');
    t.usb.pick = undefined; // the list closed with nothing picked
    await act(async () => { fireEvent.click(screen.getByRole('button', { name: 'Pick the panel' })); await pass(100); });
    expect(screen.getByRole('alert').textContent).toBe('Nothing was picked. Click the button again to open the list. Not in the list yet? Give it a minute, then open the list again.');
    expect(behind()).toContain('Pick the panel to go on');
    expect(behind()).toContain('The new software is already on your panel.');
    expect(behind()).not.toMatch(/so far|Usually|longer than usual|Nothing to do/);
    await pass(20 * 60_000);
    expect(t.s.store.state.screen).toBe('setup');
    const a = device({ serial: 'a' });
    await t.pick(a);
    expect(t.panel).toBe(a);
    expect(t.s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'settings' } });
  });

  it('coming back to set-up later says the same, before anything is picked', async () => {
    const s = freshPage({ on: [] });
    void s.route('resume');
    await pass(3000);
    expect(s.store.state.ask?.kind).toBe('connect');
    render(<Wizard session={s} frame={nspanel} base="/first-start" />);
    expect(screen.getByRole('dialog').textContent).toContain('Does its screen still say it’s starting? That’s fine. Pick the panel, and Kiln goes on.');
    expect(screen.getByRole('dialog').textContent).not.toContain('already on your panel'); // nobody knows that on a new page
    expect(screen.getByRole('dialog').textContent).toContain('Plug it into this computer and leave it switched on.');
    expect(screen.getByRole('dialog').textContent).not.toMatch(/Glassworks running|switched USB modes/); // neither may be so
    expect(behind()).not.toMatch(/so far/);
    s.close();
  });

  it.each([
    ['nobody allowed it', new AdbAuthTimeout()], ['another program holds it', new AdbBusy()], ['anything else', new Error('That is another panel.')],
  ])('it was in the list, and %s: no word about the list', async (_, why) => {
    const t = await installed();
    await pass(30_000);
    page(t);
    vi.spyOn((t.s.asks as unknown as { pending: { action: () => Promise<unknown> } }).pending, 'action').mockRejectedValue(why);
    await act(async () => { void t.s.asks.click(); await pass(100); });
    expect(screen.getByRole('alert').textContent).toBeTruthy();
    expect(screen.getByRole('alert').textContent).not.toContain('Not in the list yet?');
  });

  it.each(['wifi', 'home-assistant', 'panes'])('a panel that has Glassworks, connected again for /%s, isn\'t said to be starting', async (route) => {
    const s = freshPage({ on: [] });
    void s.route(route);
    await pass(3000);
    expect(s.store.state.ask?.kind).toBe('connect');
    render(<Wizard session={s} frame={nspanel} base="/first-start" />);
    expect(screen.getByRole('dialog').textContent).not.toContain('still say it’s starting');
    s.close();
  });

  it('nor after set-up stopped at a later step: the app is on it', async () => {
    const s = freshPage({ on: [] });
    (s as unknown as { stopped: string }).stopped = 'wifi';
    void s.route('resume');
    await pass(3000);
    expect(s.store.state.ask?.kind).toBe('connect');
    render(<Wizard session={s} frame={nspanel} base="/first-start" />);
    expect(screen.getByRole('dialog').textContent).not.toContain('still say it’s starting');
    s.close();
  });

  it('calls the device what its frame calls it', async () => {
    const t = await installed();
    await pass(30_000);
    cleanup();
    render(<Wizard session={t.s} frame={{ ...nspanel, the: 'the mirror' }} base="/first-start" />);
    expect(screen.getByRole('dialog').textContent).toContain('Kiln waits until you pick the mirror.');
    expect(screen.getByRole('button', { name: 'Pick the mirror' })).toBeTruthy();
  });

  it('picked while it still starts, the clock begins at the pick', async () => {
    const t = await installed();
    await pass(10 * 60_000);
    await t.pick(device({ serial: 'a', booted: false }));
    page(t);
    expect(behind()).toMatch(/Starting your panel/);
    expect(behind()).toMatch(/0:0\d so far/);
  });
});

describe('when Android didn\'t start', () => {
  afterEach(cleanup);
  const show = (frame: typeof xl) => {
    const session = demoSession(demoFrame, 'connect');
    render(<Failure s={{ ...initial(), screen: 'error', failure: explain(new StartupUnconfirmed(), 3, 'verified', true) }} session={session} frame={frame} />);
    session.close();
  };
  const choose = (name: string) => { fireEvent.click(screen.getByRole('button', { name })); };
  const note = () => screen.queryByText(/powered 5 V \/ 3 A USB hub/);

  it('a logo or a blank screen shows the panel\'s own cable and power advice; its home screen doesn\'t', () => {
    show(xl);
    expect(note()).toBeNull();
    choose('Startup logo');
    expect(note()).not.toBeNull();
    // some panels never show one before Glassworks is on them, others do
    expect(screen.getByText(/You don’t need to wait for a home screen\./)).toBeTruthy();
    choose('A message that it’s starting');
    expect(screen.getByText('Resume setup now. You don’t need to wait for a home screen: some panels show this message until Glassworks is installed.')).toBeTruthy();
    expect(note()).toBeNull(); // it started: its power is fine
    choose('Home screen');
    expect(note()).toBeNull();
    choose('Blank screen');
    expect(note()).not.toBeNull();
    choose('Blank screen');
    expect(note()).toBeNull();
  });

  it('a note about opening the panel isn\'t shown: it doesn\'t help here', () => {
    show(nspanel);
    choose('Blank screen');
    expect(screen.queryByText('Keep mains power disconnected')).toBeNull();
  });
});
