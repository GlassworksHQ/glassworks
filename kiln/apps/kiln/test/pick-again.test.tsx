// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/shelly-wall-display-xl" }
// After a good write the browser's list may not have the panel: what the sheet offers then, and that nobody is stuck in it.
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { FrameWords, KilnFrame } from '@glassworks/kiln-core';
import { LoaderStopped, StartupUnconfirmed } from '@glassworks/kiln-core';
import { INSTALLERS } from '@glassworks/frames/catalog';
import { KILN } from '@glassworks/frames/kiln';
import { FRAME_WORDS, frameWordsIn } from '@glassworks/frames/words';
import { kilnFrame as nspanel } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { kilnFrame as xl } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { LeaveGuard } from '../src/components/LeaveGuard';
import { explain } from '../src/wizard/explain';
import { NotAnswering } from '../src/setup/notAnswering';
import { registry } from '../src/wizard/registry';
import { Wizard } from '../src/wizard/Wizard';
import { device, installed, page as freshPage, type Device } from './faults/firstStart';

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
    expect(sheet().textContent).toContain('Glassworks itself still has to be installed. Take your time: Kiln waits until you pick the panel.');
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
    const step = within(screen.getByRole('list', { name: 'What to do' })).getAllByRole('listitem')[2]!.textContent!;
    expect(step).toContain('Not enough power? Put the panel on its powered wall base and leave USB-C connected. A powered 5 V / 3 A USB hub works too. Use a USB-C to USB-A data cable.');
    expect(step).not.toContain('another USB port'); // the base first, where the frame has one
    expect(sheet().textContent).not.toContain('not a hub'); // Kiln's own line would contradict the frame's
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

const wordsOf = (id: string) => INSTALLERS[id]!.words as unknown as FrameWords | undefined;
const frameOf = async (id: string) => {
  vi.useRealTimers();
  const { frame } = await KILN[id]!();
  vi.useFakeTimers();
  return frame as KilnFrame;
};
/** The frames whose install asks for the panel once more after the write: all but the ones with a flow of their own. */
const ASKING = Object.keys(INSTALLERS).filter((id) => wordsOf(id)?.asks);
const BASE = ['shelly-wall-display-xl', 'shelly-wall-display-x1i', 'shelly-wall-display-x2i'];

describe('on every frame with this pick', () => {
  it('there are eight of them', () => {
    expect(ASKING.sort()).toEqual(['aqara-s1-plus', 'dahua-vth5341g', 'lululemon-mirror-1.1', 'shelly-wall-display-x1i', 'shelly-wall-display-x2i', 'shelly-wall-display-xl', 'sonoff-nspanel-pro-120', 'sonoff-nspanel-pro-gen2']);
  });

  it.each(ASKING)('%s: it isn\'t finished, and Glassworks still has to be installed', async (id) => {
    const frame = await frameOf(id);
    // the Mirror 1.1 is installed over a serial port too
    Object.defineProperty(navigator, 'serial', { configurable: true, value: { getPorts: async () => [] } });
    await atThePick(frame);
    expect(sheet().textContent).toContain(`Not finished yet: pick ${frame.the}`);
    expect(sheet().textContent).toContain('Glassworks itself still has to be installed.');
    expect(sheet().textContent).toContain(frame.asks.adb.pick);
    // a person who restarts it for lack of power hears of the base before, and nobody else does
    expect(sheet().textContent!.includes('powered wall base')).toBe(BASE.includes(id));
  });

  it('no frame, in no language, has a title of its own for it', async () => {
    for (const id of ASKING) {
      expect(wordsOf(id)!.asks.adb).not.toHaveProperty('title');
      for (const lang of Object.keys(FRAME_WORDS[id]!)) {
        const asks = (await frameWordsIn(id, lang))!.words!.asks as { adb?: object };
        expect(asks.adb, `${id} ${lang}`).not.toHaveProperty('title');
      }
    }
  });

  it('only a frame whose base is known to work with USB-C says to use it, and the hub only where it was advised', () => {
    const power = Object.keys(INSTALLERS).flatMap((id) => { const power = wordsOf(id)?.power; return power ? [[id, JSON.stringify(power)] as const] : []; });
    expect(power.map(([id]) => id).sort()).toEqual([...BASE].sort());
    for (const [id, words] of power) {
      expect(words).not.toMatch(/unplug|mains|wire/i);
      expect(words.includes('USB hub'), id).toBe(id === 'shelly-wall-display-xl');
    }
  });

  it('the wait for the first start has the same line, and the stop after it the same advice', async () => {
    const t = await installed();
    await pass(5000);
    render(<Wizard session={t.s} frame={xl} base="/first-start" />);
    expect(document.querySelector('section.card')!.textContent).toContain('If the panel restarts or its screen goes dark, put it on its powered wall base with USB-C still connected.');
    act(() => { t.s.store.dispatch({ type: 'fail', failure: explain(new StartupUnconfirmed(), 3, 'verified', true) }); });
    fireEvent.click(screen.getByRole('button', { name: 'Startup logo' }));
    expect(document.querySelector('section.card')!.textContent).toContain('Not enough power?Put the panel on its powered wall base and leave USB-C connected.');
  });

  it('the end of the write doesn\'t say that Glassworks is on the panel', () => {
    const s = freshPage({ on: [] });
    s.store.dispatch({ type: 'start', flow: 'install', now: 0 });
    s.store.dispatch({ type: 'progress', p: { overall: 1, phase: 'verify', phasePct: 1, title: '', sub: '' } });
    render(<Wizard session={s} frame={xl} base="/first-start" />);
    const card = document.querySelector('section.card')!;
    expect(card.querySelector('h1')!.textContent).toBe('The new software is on the panel');
    expect(card.textContent).toContain('Glassworks itself still has to be installed.');
    s.close();
  });
});

describe('a panel whose radio may still be written', () => {
  /** what set-up says while Glassworks doesn't answer; its "installed" has "stall" in it */
  const SILENT = 'Glassworks isn\'t answering yet. Make sure it\'s installed and open on your panel, then try again.';
  const RADIO = ['aqara-s1-plus', 'sonoff-nspanel-pro-120', 'sonoff-nspanel-pro-gen2'];
  const card = () => document.querySelector('section.card')!.textContent!;
  /** nothing to pull out, and no other port or cable before the five minutes are named */
  const safe = (text: string) => {
    expect(text).not.toMatch(/unplug/i);
    const move = text.search(/another (cable|USB port)/i);
    if (move >= 0) expect(text.slice(0, move)).toMatch(/Once those five minutes are over:/);
  };

  it('is one of these three', async () => {
    const radio = [];
    for (const id of ASKING) if ((await frameOf(id)).restoresControllerFirmwareOnRemoval) radio.push(id);
    expect(radio.sort()).toEqual(RADIO);
  });

  it.each(RADIO)('%s: stays plugged in for five minutes, whatever the sheet, its answers and both pages say', async (id) => {
    const t = await atThePick(await frameOf(id));
    await click('I don’t see my panel');
    expect(sheet().textContent).toContain('Leave it plugged in for five minutes.');
    safe(sheet().textContent!);
    for (const answer of ['Home screen', 'A message that it’s starting', 'Startup logo', 'Blank screen']) {
      await click(answer);
      safe(sheet().textContent!);
      expect(sheet().textContent).not.toMatch(/few minutes/);
    }
    await click('Finish later');
    expect(t.s.store.state.setup).toMatchObject({ phase: 'later', written: true });
    expect(card()).toContain('Leave your panel plugged in and switched on for at least five minutes.');
    safe(card());
    await pass(1000);
    await click('Finish setting up');
    await pass(3000);
    await click('Not now');
    expect(t.s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'later', written: true } });
    expect(t.s.store.state.failure).toBeUndefined();
    safe(card());
  });

  it.each(RADIO.flatMap((id) => ([
    ['an unknown stop', new Error('something else')], ['a lost connection', new DOMException('The device was disconnected.', 'NotFoundError')],
    ['a lost transfer', new DOMException('A transfer error has occurred.', 'NetworkError')], ['a first start that took too long', new StartupUnconfirmed()],
    ['a transfer error', new Error('transferOut: a transfer error has occurred')], ['a stalled transfer', new Error('transferOut stalled')],
    ['a connection that ended', new Error('The connection ended during the install, so Kiln couldn\'t tell whether the app is on the device.')],
    ['an app that isn\'t answering', new Error(SILENT)], ['an app that isn\'t answering, as set-up says it', new NotAnswering('Glassworks', SILENT)],
  ] as const).map(([what, e]) => [id, what, e] as const)))('%s: nor does %s after the install, or its More help', async (id, _, e) => {
    const s = freshPage({ on: [] });
    s.store.dispatch({ type: 'fail', failure: explain(e, 3, 'none', true) });
    render(<Wizard session={s} frame={await frameOf(id)} base="/first-start" />);
    safe(card());
    await click('More help');
    safe(card());
    s.close();
  });

  it('an app that isn\'t answering is no disconnect: wait, then try again, on any panel and from the set-up step itself', async () => {
    const seen = [];
    for (const frame of [xl, nspanel]) {
      const t = await installed();
      await pass(30_000);
      act(() => { (t.s as unknown as { setUp: { d: { unreachable(): void } } }).setUp.d.unreachable(); });
      const at = render(<Wizard session={t.s} frame={frame} base="/first-start" />);
      expect(card()).toContain('Glassworks isn’t answering yet');
      expect(card()).toContain('Glassworks may still be starting. Give it a minute, then click Try again.');
      expect(card()).not.toMatch(/disconnected|unplug|another (cable|USB port)/i);
      seen.push(t.s.store.state.failure?.raw);
      at.unmount(); t.s.close(); registry.clear();
    }
    expect(seen).toEqual([SILENT, SILENT]);
  });

  it.each([
    ['lululemon-mirror-1.1', 'Plug the cable straight into this computer (not a hub) or try another USB port, then try again.'],
    ['shelly-wall-display-xl', 'Try another USB data cable or port, then try again.'],
  ])('%s, without such a radio, keeps the cable advice for a real transfer error', async (id, advice) => {
    const s = freshPage({ on: [] });
    s.store.dispatch({ type: 'fail', failure: explain(new Error('transferOut: a transfer error has occurred'), 3, 'none', true) });
    render(<Wizard session={s} frame={await frameOf(id)} base="/first-start" />);
    expect(card()).toContain(advice);
    s.close();
  });

  it('any other panel has its few minutes, and no such rule', async () => {
    await atThePick(xl);
    await click('I don’t see my panel');
    expect(sheet().textContent).not.toMatch(/five minutes/);
  });
});

describe('leaving the rest for later', () => {
  it('Not now is no failure, and says only what Kiln knows', async () => {
    const s = freshPage({ on: [] });
    void s.route('resume');
    await pass(3000);
    render(<Wizard session={s} frame={xl} base="/first-start" />);
    await click('Not now');
    expect(s.store.state).toMatchObject({ screen: 'setup', setup: { phase: 'later' } });
    const page = document.querySelector('section.card')!.textContent!;
    expect(page).toContain('Kiln goes on from here whenever you like.');
    expect(page).not.toContain('already on your panel'); // a new page doesn't know
    expect(page).not.toContain('still has to be installed');
    expect(page).not.toMatch(/unplug/i);
    // no panel was ever connected: the next one isn't asked about as if it might be another
    expect(sessionStorage.getItem('kiln:set-up:/first-start')).toBeNull();
    await click('Finish setting up');
    await pass(3000);
    expect(s.store.state.ask?.kind).toBe('connect');
    s.close();
  });

  it('Finish setting up waits until Kiln has let go of the panel, and says so', async () => {
    const t = await atThePick();
    t.usb.on = [device({ serial: 'a', slow: 5000 })];
    await pass(1500);
    act(() => { t.s.asks.finishLater(); });
    await pass(10);
    const go = () => screen.getByRole('button', { name: 'Finish setting up' }) as HTMLButtonElement;
    expect(go().disabled).toBe(true);
    expect(screen.getByText('One moment: Kiln is closing its connection to your panel.')).toBeTruthy();
    await pass(10_000);
    expect(go().disabled).toBe(false);
    expect(screen.queryByText(/One moment/)).toBeNull();
  });

  it('the firmware is read on the way back, for this install\'s backup and only if nobody has to guess', async () => {
    const run = async (o: { result: boolean; others: Device[]; word?: 'same' | 'again' }) => {
      const t = await installed({ on: o.others });
      await pass(30_000);
      const inside = t.s as unknown as { result?: unknown; recordFirmware: (p: unknown, meta: unknown) => Promise<void> };
      const meta = { id: 'backup-1', files: [] };
      if (o.result) inside.result = { meta, files: [] };
      const record = vi.spyOn(inside, 'recordFirmware').mockResolvedValue(undefined);
      t.s.asks.finishLater();
      await pass(20_000);
      t.usb.on = [];
      void t.s.route('resume');
      await pass(3000);
      const a = device({ serial: 'a' });
      await t.pick(a, 1000);
      if (o.word) { expect(t.s.store.state.samePanel).toBe('unsure'); t.s.answerSamePanel(o.word); await pass(3000); }
      const calls = record.mock.calls.map(([, m]) => m);
      cleanup(); t.s.close(); registry.clear();
      return calls;
    };
    expect(await run({ result: true, others: [], word: 'same' })).toEqual([{ id: 'backup-1', files: [] }]);
    expect(await run({ result: true, others: [], word: 'again' })).toEqual([]);
    expect(await run({ result: false, others: [], word: 'same' })).toEqual([]);
    expect(await run({ result: true, others: [device({ serial: 'another' })], word: 'same' })).toEqual([]);
  });
});

describe('leaving the page', () => {
  it('doesn\'t ask for a session that was closed while it waited: another frame has the page', async () => {
    const t = await atThePick();
    expect(leave()).toBe(true);
    act(() => { t.s.close(); });
    expect(leave()).toBe(false);
  });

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
