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
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnSim as xlSim } from '@glassworks/shelly-wall-display-xl-installer/sim';
import { AppSession } from '../src/device/appSession';
import { ImageFlow } from '../src/device/DevicePage';
import { imageDemo } from '../src/device/imageDemo';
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
  expect(clicks[2]).toContain(`USB ID ${id}.`);
  expect(clicks[2]).toContain('Change only this device.');
  expect(clicks[3]).toMatch(/WinUSB.*Install Driver or Replace Driver/);
  expect(clicks[4]).toMatch(last);
  const links = within(step).getAllByRole('link').map((x) => x.getAttribute('href'));
  expect(links).toEqual([ZADIG, guide]);
}
const RECOVERY = /unplug the panel\. Then put it back in recovery mode/;

const FRAMES: [string, DemoFrame, string][] = [
  ['the S1 Plus', s1Demo, '1F3A EFE8'],
  ['the XL', { frame: xlFrame, sim: xlSim }, '2207 350A'],
  ['the X2i, which restarts into recovery mode over USB', { frame: x2iFrame, sim: x2iSim }, '2207 330D'],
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

  it('a frame that doesn\'t declare it has no such step', async () => {
    as(WINDOWS);
    for (const state of ['connect', 'error-no-recovery'] as const) {
      const s = await show({ frame: dahuaFrame, sim: dahuaSim }, state);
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
      // the page its Setup guide opens has the same ID beside Zadig
      const guide = new URL(x.words?.help.drivers ?? x.device.drivers.guide).pathname.split('/blob/main/')[1]!;
      const page = readFileSync(join(REPO, guide), 'utf8');
      expect(page, frame).toContain(ZADIG);
      expect(page.toLowerCase(), frame).toContain(id);
    }
    expect(ids).toEqual({
      'aqara-s1-plus': '1F3A EFE8', 'lululemon-mirror': '18D1 D00D', 'shelly-wall-display-x1i': '2207 330D', 'shelly-wall-display-x2i': '2207 330D',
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
      expect(t['winUsb.pick'], f).toMatch(/\{id\}.*\*\*Unknown Device\*\*/);
      expect(t['winUsb.install'], f).toMatch(/\*\*WinUSB\*\*.*\*\*Install Driver\*\*.*\*\*Replace Driver\*\*/);
    }
  });
});
