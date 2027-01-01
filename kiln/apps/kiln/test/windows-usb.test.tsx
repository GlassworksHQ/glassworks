// @vitest-environment jsdom
// Windows gives some devices' recovery mode no driver, and Chrome leaves such a device out of its list (usb_service_win.cc:
// no service name, no device). So for a frame that says so (installer.json `winUsb`) the one-time setup is a numbered
// step before Connect, and the first thing to try after an empty list. Everyone else's screens stay as they are.
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { DemoFrame } from '@glassworks/kiln-core';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { kilnFrame as dahuaFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { kilnSim as dahuaSim } from '@glassworks/dahua-vth5341g-installer/sim';
import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim as mirror11Sim } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnSim as xlSim } from '@glassworks/shelly-wall-display-xl-installer/sim';
import { AppSession } from '../src/device/appSession';
import { ImageFlow } from '../src/device/DevicePage';
import { imageDemo } from '../src/device/imageDemo';
import { displayFrame, loadFrameNames } from '../src/i18n/frameNames';
import { I18nProvider } from '../src/i18n/I18n';
import { demoSession, enterDemo } from '../src/wizard/demo';
import { Wizard } from '../src/wizard/Wizard';
import { REPO } from './contract/harness';
import { mirrorEntry, mirrorFrame } from './mirror-frame';
import { demoFrame as s1Demo, frame as s1Frame } from './s1-frame';

const WINDOWS = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/154.0';
const OTHERS = [
  ['a Mac', 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/154.0'],
  ['Linux', 'Mozilla/5.0 (X11; Linux x86_64) Chrome/154.0'],
  ['a Chromebook', 'Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) Chrome/154.0'],
] as const;
const UA = navigator.userAgent;
const as = (ua: string) => Object.defineProperty(navigator, 'userAgent', { configurable: true, value: ua });
const TITLE = 'Before you connect, set up USB once for Windows.';
const TITLE_EMPTY = 'Set up USB once for Windows.';
const ZADIG = 'https://zadig.akeo.ie/';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => { cleanup(); as(UA); });

const show = async (demo: DemoFrame, state: Parameters<typeof demoSession>[1]) => {
  const s = demoSession(demo, state);
  render(<Wizard session={s} frame={demo.frame} base={`/${demo.frame.id}`} />);
  await act(() => enterDemo(s, demo, state));
  return s;
};
/** A list's own items, without those of a list inside one. */
const items = (list: Element) => [...list.children] as HTMLElement[];
const before = (a: Node, b: Node) => Boolean(a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING);

/** The step has every click, in order, for [id] only, from Zadig's own site. */
function expectClicks(step: HTMLElement, id: string, last: RegExp, guide: string, title = TITLE) {
  expect(step.querySelector('b')?.textContent).toBe(title);
  const clicks = items(within(step).getByRole('list')).map((x) => x.textContent ?? '');
  expect(clicks).toHaveLength(5);
  expect(clicks[0]).toContain('Download Zadig');
  expect(clicks[1]).toBe('In Zadig, click Options, then List All Devices.');
  // Zadig has the ID in its own boxes under the dropdown, never in the list (zadig.rc: IDC_DEVICELIST, IDC_VID, IDC_PID)
  expect(clicks[2]).toMatch(/^Pick the (panel|Mirror) in the dropdown\./);
  expect(clicks[2]).toContain(`the USB ID boxes below it read ${id}.`);
  expect(clicks[2]).toContain('Change only this device.');
  expect(clicks[3]).toMatch(/WinUSB.*Install Driver or Replace Driver/);
  // a Rockchip panel's owner may use the maker's own program, which loses it
  expect(/RKDevTool, it stops seeing the panel until you put its driver back/.test(clicks[3]!)).toBe(id.startsWith('2207'));
  expect(clicks[4]).toMatch(last);
  const links = within(step).getAllByRole('link').map((x) => x.getAttribute('href'));
  expect(links).toEqual([ZADIG, guide]);
}
const RECOVERY = /unplug the panel\. Then put it back in recovery mode/;

const FRAMES: [string, DemoFrame, string][] = [
  ['the S1 Plus', s1Demo, '1F3A EFE8'],
  ['the XL', { frame: xlFrame, sim: xlSim }, '2207 350A'],
  ['the X2i, which restarts into recovery mode over USB', { frame: x2iFrame, sim: x2iSim }, '2207 330D'],
  ['the Dahua VTH5341G-W', { frame: dahuaFrame, sim: dahuaSim }, '2207 330D'],
];

describe('the one-time USB setup on Windows', () => {
  it.each(FRAMES)('is the last numbered step before Connect, open: %s', async (_name, demo, id) => {
    as(WINDOWS);
    const s = await show(demo, 'connect');
    const steps = items(screen.getByRole('list', { name: 'Recovery mode steps' }));
    const own = (demo.frame.recoveryMethods?.[0]?.steps ?? demo.frame.recoverySteps)!;
    expect(steps).toHaveLength(own.length + 1);
    expectClicks(steps.at(-1)!, id, RECOVERY, demo.frame.help.drivers);
    expect(before(steps.at(-1)!, document.querySelector('.btn.ember')!)).toBe(true);
    // said once: the folded line under the button is for frames without the step
    expect(screen.queryByRole('button', { name: 'One-time USB setup on Windows' })).toBeNull();
    // its number ticks like the others
    const number = within(steps.at(-1)!).getByRole('button');
    fireEvent.click(number);
    expect(number.getAttribute('aria-pressed')).toBe('true');
    s.close();
  });

  it('stays on the screen while the browser\'s list is open', async () => {
    as(WINDOWS);
    const s = await show(s1Demo, 'connect-waiting');
    const steps = items(screen.getByRole('list', { name: 'Recovery mode steps' }));
    expectClicks(steps.at(-1)!, '1F3A EFE8', RECOVERY, s1Frame.help.drivers);
    s.close();
  });

  it.each(FRAMES)('is the first thing to try after an empty list: %s', async (_name, demo, id) => {
    as(WINDOWS);
    const s = await show(demo, 'error-no-recovery');
    const tips = items(within(screen.getByRole('group', { name: 'What to do' })).getAllByRole('list')[0]!);
    expect(tips).toHaveLength(4);
    expect(tips.map((x) => x.firstElementChild?.textContent)).toEqual(['1', '2', '3', '4']);
    // they have just tried to connect, so it doesn't say "before you connect", on the page or spoken
    expectClicks(tips[0]!, id, RECOVERY, demo.frame.help.drivers, TITLE_EMPTY);
    expect(document.body.textContent).not.toContain('Before you connect');
    for (const x of tips.slice(1)) expect(x.textContent).not.toMatch(/Zadig|WinUSB|Windows/);
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toContain(TITLE_EMPTY);
    s.close();
  });

  it.each(OTHERS)('%s sees nothing of it, before or after an empty list', async (_name, ua) => {
    as(ua);
    for (const state of ['connect', 'connect-waiting', 'error-no-recovery'] as const) {
      const s = await show(s1Demo, state);
      expect(document.body.textContent, state).not.toMatch(/set up USB|Zadig|WinUSB/i);
      if (state !== 'error-no-recovery') expect(items(screen.getByRole('list', { name: 'Recovery mode steps' }))).toHaveLength(s1Frame.recoverySteps!.length);
      else expect(items(within(screen.getByRole('group', { name: 'What to do' })).getByRole('list'))).toHaveLength(3);
      s.close();
      cleanup();
    }
  });

  it('on Linux, Connect shows each frame\'s own udev note folded below Connect (never on macOS or Chromebook)', async () => {
    const linuxUa = OTHERS[1][1];
    for (const demo of [s1Demo, { frame: xlFrame, sim: xlSim }, { frame: mirror11Frame, sim: mirror11Sim }]) {
      as(linuxUa);
      const s = await show(demo, 'connect');
      const toggle = screen.getByRole('button', { name: 'One-time USB setup on Linux' });
      expect(toggle.getAttribute('aria-expanded')).toBe('false');
      expect(before(screen.getByRole('button', { name: 'Connect' }), toggle)).toBe(true);
      fireEvent.click(toggle);
      expect(document.body.textContent).toContain(demo.frame.drivers.linux);
      expect(screen.getByRole('link', { name: 'Setup guide' }).getAttribute('href')).toBe(demo.frame.help.drivers);
      s.close();
      cleanup();
    }

    for (const ua of [OTHERS[0][1], OTHERS[2][1]]) {
      as(ua);
      const s = await show(s1Demo, 'connect');
      expect(screen.queryByRole('button', { name: 'One-time USB setup on Linux' })).toBeNull();
      s.close();
      cleanup();
    }
  });

  it('Undo\'s restart into recovery by itself: one folded line, then the step once the steps by hand are open', async () => {
    as(WINDOWS);
    const s = await show(s1Demo, 'undo-in-recovery');
    const fold = () => screen.queryByRole('button', { name: 'One-time USB setup on Windows' });
    expect(fold()).toBeTruthy();
    expect(document.body.textContent).not.toContain(TITLE);
    const manual = screen.getByRole('button', { name: 'Panel didn’t show up?' });
    fireEvent.click(manual);
    expectClicks(items(screen.getByRole('list', { name: 'Recovery mode steps' })).at(-1)!, '1F3A EFE8', RECOVERY, s1Frame.help.drivers);
    expect(fold()).toBeNull();
    fireEvent.click(manual);
    expect(fold()).toBeTruthy();
    expect(document.body.textContent).not.toContain(TITLE);
    s.close();
  });

  it('the X2i: not while its restart asks for the device still in Android, and back once it restarted', async () => {
    as(WINDOWS);
    const demo = { frame: x2iFrame, sim: x2iSim };
    const s = await show(demo, 'connect');
    const own = x2iFrame.recoveryMethods![0]!.steps!;
    const steps = () => items(screen.getByRole('list', { name: 'Recovery mode steps' }));
    // the setup comes before Connect, so the step above it doesn't send anybody there
    expect(own.at(-1)).not.toMatch(/Connect/);
    act(() => s.store.dispatch({ type: 'loader-restart', state: { phase: 'busy' } }));
    expect(screen.getByText('Waiting for browser…')).toBeTruthy();
    expect(steps()).toHaveLength(own.length);
    expect(document.body.textContent).not.toMatch(/Zadig/);
    act(() => s.store.dispatch({ type: 'loader-restart', state: { phase: 'ok' } }));
    expect(steps()).toHaveLength(own.length + 1);
    expectClicks(steps().at(-1)!, '2207 330D', RECOVERY, x2iFrame.help.drivers);
    s.close();
  });

  it('the X2i with its resistor: the same step after that way\'s own', async () => {
    as(WINDOWS);
    const s = await show({ frame: x2iFrame, sim: x2iSim }, 'connect');
    act(() => s.store.dispatch({ type: 'recovery-method', id: 'bridge' }));
    const steps = items(screen.getByRole('list', { name: 'Recovery mode steps' }));
    expect(steps).toHaveLength(x2iFrame.recoveryMethods![1]!.steps!.length + 1);
    expectClicks(steps.at(-1)!, '2207 330D', RECOVERY, x2iFrame.help.drivers);
    expect(before(steps.at(-1)!, screen.getByRole('button', { name: 'Connect' }))).toBe(true);
    s.close();
  });

  it('a device that connects over a serial port first has none, even if its data declares it: WinUSB would take that port', async () => {
    as(WINDOWS);
    const frame = { ...mirror11Frame, drivers: { ...mirror11Frame.drivers, winUsb: { id: '0525 A4A5' } } };
    for (const state of ['connect', 'connect-waiting', 'error-no-recovery'] as const) {
      const s = await show({ frame, sim: mirror11Sim }, state);
      expect(document.body.textContent, state).not.toMatch(/set up USB once|0525 A4A5/i);
      s.close();
      cleanup();
    }
  });

  it('in German, through the words Kiln lays over the frame: the text translated, Zadig\'s labels and the USB ID not', async () => {
    as(WINDOWS);
    const read = (ns: string) => JSON.parse(readFileSync(join(REPO, 'kiln/apps/kiln/src/i18n/catalogs', ns, 'de.json'), 'utf8'));
    const names = await loadFrameNames('de');
    const frame = displayFrame(xlFrame, names.frames!.get(xlFrame.id));
    expect(frame.recoverySteps).not.toEqual(xlFrame.recoverySteps);
    const s = demoSession({ frame: xlFrame, sim: xlSim }, 'connect');
    render(<I18nProvider loaders={{}} initial={{ lang: 'de', catalogs: { setup: read('setup'), kiln: read('kiln') } }}><Wizard session={s} frame={frame} base="/shelly-wall-display-xl" /></I18nProvider>);
    await act(() => enterDemo(s, { frame: xlFrame, sim: xlSim }, 'connect'));
    const step = document.querySelector('.isteps')!.lastElementChild as HTMLElement;
    expect(step.querySelector('b')?.textContent).toBe('Richte vor dem Verbinden einmalig USB unter Windows ein.');
    for (const label of ['Options', 'List All Devices', 'Unknown Device', 'USB ID', 'WinUSB', 'Install Driver', 'Replace Driver', 'RKDevTool', '2207 350A']) expect(step.textContent).toContain(label);
    expect(step.textContent).not.toMatch(/Keep the|Close Zadig|Change only|stops seeing|\{/);
    s.close();
  });

  it('a frame that doesn\'t declare it has no such step', async () => {
    as(WINDOWS);
    const withoutWinUsb = { ...dahuaFrame, drivers: { ...dahuaFrame.drivers, winUsb: undefined } };
    for (const state of ['connect', 'error-no-recovery'] as const) {
      const s = await show({ frame: withoutWinUsb, sim: dahuaSim }, state);
      expect(document.body.textContent, state).not.toMatch(/set up USB once for Windows/i);
      s.close();
      cleanup();
    }
  });

  it('the Mirror in fastboot by hand: last of its steps, and only its USB cable to plug back in', async () => {
    const own = mirrorFrame.words['fastboot.byHandSteps'].split('\n').length;
    for (const [ua, count] of [[WINDOWS, own + 1], [OTHERS[0][1], own], [OTHERS[1][1], own]] as const) {
      as(ua);
      const { image } = await imageDemo(mirrorEntry, 'flash-fastboot', true);
      render(<ImageFlow image={image} app={new AppSession({ frame: mirrorFrame, connect: async () => { throw new Error('off'); } }, true)} />);
      const steps = items(screen.getByRole('list', { name: 'Fastboot steps' }));
      expect(steps).toHaveLength(count);
      if (ua === WINDOWS) {
        expectClicks(steps.at(-1)!, '18D1 D00D', /unplug the USB cable and plug it back in\.$/, mirrorFrame.drivers!.guide!);
        expect(screen.queryByText('One-time USB setup on Windows')).toBeNull();
      } else expect(document.body.textContent).not.toContain(TITLE);
      cleanup();
    }
  });
});

describe('the Mirror after Kiln restarted it into fastboot over USB', () => {
  const app = () => new AppSession({ frame: mirrorFrame, connect: async () => { throw new Error('off'); } }, true);
  // the install's screen, and the way back's in place
  const screens = [
    ['the install', 'flash-fastboot', { restarted: true }],
    ['the way back in place', 'place-undo-fastboot', { undo: { restarted: true } }],
  ] as const;

  it.each(screens)('has the clicks on Windows, and no steps to repeat: %s', async (_name, name, state) => {
    for (const [ua, windows] of [[WINDOWS, true], [OTHERS[0][1], false], [OTHERS[1][1], false]] as const) {
      as(ua);
      const { image } = await imageDemo(mirrorEntry, name, true);
      const { undo, ...rest } = state as { undo?: object };
      Object.assign(image.state, rest, undo ? { undo: { ...image.state.undo!, ...undo } } : {});
      render(<ImageFlow image={image} app={app()} />);
      expect(document.body.textContent).toContain('restarting into fastboot mode');
      expect(screen.queryByRole('list', { name: 'Fastboot steps' })).toBeNull();
      if (windows) {
        const note = screen.getByText(TITLE_EMPTY).closest<HTMLElement>('.note')!;
        expectClicks(note, '18D1 D00D', /unplug the USB cable and plug it back in\.$/, mirrorFrame.drivers!.guide!, TITLE_EMPTY);
        expect(note.textContent).toContain('Wait until it has restarted, or try another USB data cable.');
        expect(note.textContent).not.toContain('repeat the steps');
        expect(document.body.textContent).not.toContain(mirrorFrame.drivers!.win);
      } else expect(document.body.textContent).not.toMatch(/Zadig|WinUSB/);
      cleanup();
    }
  });
});

describe('the setup\'s data and words', () => {
  const json = (...path: string[]) => JSON.parse(readFileSync(join(REPO, ...path), 'utf8'));

  it('only the frames whose own docs say Windows needs it, each with the USB ID its browser list names', () => {
    const ids: Record<string, string> = {};
    for (const frame of readdirSync(join(REPO, 'frames'))) {
      let x;
      try { x = json('frames', frame, 'design', 'installer.json'); } catch { continue; }
      const usb = (x.words?.drivers ?? x.device?.drivers)?.winUsb;
      if (!usb) continue;
      ids[frame] = usb.id;
      const id = usb.id.toLowerCase().replace(' ', ':');
      if (x.words) expect(x.words.felPick, frame).toContain(`(${id})`);
      // the maker's program is named where the frame's own README warns about it
      const readme = readFileSync(join(REPO, 'frames', frame, 'README.md'), 'utf8');
      expect(usb.stops, frame).toBe(readme.includes('RKDevTool') ? 'RKDevTool' : undefined);
      // the page its Setup guide opens has the same ID beside Zadig
      const guide = new URL(x.words?.help.drivers ?? x.device.drivers.guide).pathname.split('/blob/main/')[1]!;
      const page = readFileSync(join(REPO, guide), 'utf8');
      expect(page, frame).toContain(ZADIG);
      expect(page.toLowerCase(), frame).toContain(id);
    }
    expect(ids).toEqual({
      'aqara-s1-plus': '1F3A EFE8', 'dahua-vth5341g': '2207 330D', 'lululemon-mirror': '18D1 D00D',
      'shelly-wall-display-x1i': '2207 330D', 'shelly-wall-display-x2i': '2207 330D',
      'shelly-wall-display-xl': '2207 350A', 'sonoff-nspanel-pro-120': '2207 330D', 'sonoff-nspanel-pro-gen2': '2207 330D',
    });
  });

  it('Zadig\'s own labels are the same in all nine languages, as Zadig has no translations', () => {
    const dir = ['kiln', 'apps', 'kiln', 'src', 'i18n', 'catalogs', 'kiln'];
    const files = readdirSync(join(REPO, ...dir));
    expect(files).toHaveLength(9);
    for (const f of files) {
      const t = json(...dir, f);
      expect(t['winUsb.list'], f).toMatch(/\*\*Options\*\*.*\*\*List All Devices\*\*/);
      expect(t['winUsb.pick'], f).toMatch(/\*\*Unknown Device\*\*/);
      // the check that keeps somebody's keyboard: the ID in the boxes under the list
      expect(t['winUsb.pick'], f).toMatch(/\{id\}.*\*\*USB ID\*\*|\*\*USB ID\*\*.*\{id\}/);
      expect(t['winUsb.stops'], f).toContain('{tool}');
      expect(t['winUsb.install'], f).toMatch(/\*\*WinUSB\*\*.*\*\*Install Driver\*\*.*\*\*Replace Driver\*\*/);
    }
  });
});
