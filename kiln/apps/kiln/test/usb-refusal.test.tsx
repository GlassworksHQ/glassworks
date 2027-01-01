// @vitest-environment jsdom
// A device the browser listed but couldn't open (Chrome's SecurityError "Access denied": a missing udev rule on Linux,
// the wrong driver on Windows), or whose interface another program holds (NetworkError "Unable to claim interface":
// often adb): calm words, not "the panel disconnected" or the browser's message, and the frame's one-time USB setup
// for this computer on its fastboot screens (installer.json `device.drivers`).
import { readFileSync } from 'node:fs';
import type { DemoFrame } from '@glassworks/kiln-core';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { kilnFrame as dahuaFrame } from '@glassworks/dahua-vth5341g-installer/kiln';
import { kilnSim as dahuaSim } from '@glassworks/dahua-vth5341g-installer/sim';
import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim as mirror11Sim } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import { kilnFrame as x1iFrame } from '@glassworks/shelly-wall-display-x1i-installer/kiln';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnSim as xlSim } from '@glassworks/shelly-wall-display-xl-installer/sim';
import { explain, usbRefusal, usbRefusalText } from '../src/wizard/explain';
import { demoSession, enterDemo } from '../src/wizard/demo';
import { Wizard } from '../src/wizard/Wizard';
import { ImageSession } from '../src/device/imageSession';
import { ImageFlow } from '../src/device/DevicePage';
import { AppSession } from '../src/device/appSession';
import { imageDemo } from '../src/device/imageDemo';
import { mirrorEntry, mirrorFrame } from './mirror-frame';

const DENIED = () => new DOMException('Failed to execute \'open\' on \'USBDevice\': Access denied.', 'SecurityError');
const CLAIMED = () => new DOMException('Failed to execute \'claimInterface\' on \'USBDevice\': Unable to claim interface.', 'NetworkError');
const UA = navigator.userAgent;
const as = (ua: string) => Object.defineProperty(navigator, 'userAgent', { configurable: true, value: ua });

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(() => { cleanup(); as(UA); });

describe('a refused USB device, in words', () => {
  it('tells access denied and a claimed interface apart from a disconnect', () => {
    expect(usbRefusal(DENIED())).toBe('denied');
    expect(usbRefusal(CLAIMED())).toBe('claimed');
    expect(usbRefusal(new DOMException('The device was disconnected.', 'NetworkError'))).toBeUndefined();
    expect(explain(DENIED(), 1, 'none').title).toBe('Your computer blocked USB access');
    expect(explain(CLAIMED(), 1, 'none').title).toBe('Another program is using your panel');
    // a NetworkError that isn't a claim is still a disconnect
    expect(explain(new DOMException('The device was disconnected.', 'NetworkError'), 1, 'none').title).toBe('Your panel disconnected');
  });
});

/** The Mirror's install on the stock software at its fastboot screen (nothing to download), on a session whose fastboot request fails with `e`. */
function fastbootFails(e: unknown) {
  const image = new ImageSession({ frame: mirrorFrame, images: mirrorFrame.imageFlow.images(), requestFastboot: () => Promise.reject(e),
    requestAdb: () => Promise.reject(new Error('off')), adbKey: () => undefined, apk: () => new Uint8Array(1) });
  image.pick('glassworks-in-place');
  image.choose();
  image.toFastboot();
  expect(image.state.screen).toBe('fastboot');
  return image;
}
const app = () => new AppSession({ frame: mirrorFrame, connect: async () => { throw new Error('off'); } }, true);

describe('the Mirror\'s fastboot screen', () => {
  it('shows the one-time USB setup near the top for Linux, with its guide, and none on a Mac (Windows: windows-usb.test.tsx)', () => {
    as('Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0');
    render(<ImageFlow image={fastbootFails(DENIED())} app={app()} />);
    const heading = screen.getByText('One-time USB setup on Linux');
    const steps = screen.getByRole('list', { name: 'Fastboot steps' });
    expect(heading.compareDocumentPosition(steps) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByText(mirrorFrame.drivers!.linux)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Setup guide' }).getAttribute('href')).toBe(mirrorFrame.drivers!.guide!);
    cleanup();
    as('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/131.0');
    render(<ImageFlow image={fastbootFails(DENIED())} app={app()} />);
    expect(screen.queryByRole('link', { name: 'Setup guide' })).toBeNull();
  });

  it.each([['denied', DENIED], ['claimed', CLAIMED]] as const)('a connection %s says what to do, with the browser\'s words in the log', async (r, e) => {
    as('Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0');
    const image = fastbootFails(e());
    await image.connectFastboot();
    expect(image.state.connectError).toBe(usbRefusalText(r, mirrorFrame.the, true));
    // this connection wrote nothing; an earlier step of the install may have, so it never says nothing was written
    expect(image.state.connectError).toMatch(/couldn’t write anything this time/);
    expect(image.state.connectError).not.toMatch(/nothing was written/i);
    expect(image.state.log.join('\n')).toContain(e().message);
    expect(image.state.screen).toBe('fastboot');
  });

  it('on a Mac, which shows no setup line, a refusal doesn\'t point to one', async () => {
    as('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/131.0');
    const image = fastbootFails(DENIED());
    await image.connectFastboot();
    expect(image.state.connectError).toBe(usbRefusalText('denied', mirrorFrame.the, false));
    expect(image.state.connectError).not.toMatch(/above/);
  });

  it('?demo=flash-fastboot-denied shows it, for the screenshots', async () => {
    as('Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0');
    const { image } = await imageDemo(mirrorEntry, 'flash-fastboot-denied', true);
    expect(image.state).toMatchObject({ screen: 'fastboot', connectError: usbRefusalText('denied', mirrorFrame.the, true) });
  });
});

describe('Connect failure help on wizard frames (#4666)', () => {
  const xlDemo = { frame: xlFrame, sim: xlSim };

  it('keeps Connect free of driver and troubleshooting clutter and shows them only after Connect fails', async () => {
    as('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/154.0');
    const connect = demoSession(xlDemo, 'connect');
    render(<Wizard session={connect} frame={xlFrame} base="/shelly-wall-display-xl" />);
    await act(() => enterDemo(connect, xlDemo, 'connect'));
    // Windows' one-time setup is a step there instead (windows-usb.test.tsx)
    expect(screen.queryByText(xlFrame.drivers.win)).toBeNull();
    expect(screen.queryByText(xlFrame.drivers.winHelp!)).toBeNull();
    expect(screen.queryByText(xlFrame.recoveryHelp!.title)).toBeNull();
    connect.close();
    cleanup();

    const failed = demoSession(xlDemo, 'error-no-recovery');
    render(<Wizard session={failed} frame={xlFrame} base="/shelly-wall-display-xl" />);
    await act(() => enterDemo(failed, xlDemo, 'error-no-recovery'));
    expect(screen.getByText(xlFrame.recoveryHelp!.title)).toBeTruthy();
    expect(screen.getByText(xlFrame.recoveryHelp!.body)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Setup guide' }).getAttribute('href')).toBe(xlFrame.help.drivers);
    failed.close();
    cleanup();

    // listed, but another driver has it: the same setup in one paragraph
    const denied = demoSession(xlDemo, 'error-denied');
    render(<Wizard session={denied} frame={xlFrame} base="/shelly-wall-display-xl" />);
    await act(() => enterDemo(denied, xlDemo, 'error-denied'));
    expect(screen.getByText(xlFrame.drivers.winHelp!)).toBeTruthy();
    denied.close();
    cleanup();

    const disconnect = demoSession(xlDemo, 'error');
    render(<Wizard session={disconnect} frame={xlFrame} base="/shelly-wall-display-xl" />);
    await act(() => enterDemo(disconnect, xlDemo, 'error'));
    expect(screen.queryByText(xlFrame.recoveryHelp!.title)).toBeNull();
    expect(screen.queryByText(xlFrame.drivers.winHelp!)).toBeNull();
    disconnect.close();
  });

  const WINDOWS = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/154.0';
  const title = 'One-time USB setup on Windows';
  const onConnect = async (demo: DemoFrame) => {
    const s = demoSession(demo, 'connect');
    render(<Wizard session={s} frame={demo.frame} base={`/${demo.frame.id}`} />);
    await act(() => enterDemo(s, demo, 'connect'));
    return s;
  };

  it('on Windows, a device whose docs don\'t say it always needs the setup names it in one folded line', async () => {
    as(WINDOWS);
    const frame = dahuaFrame;
    const line = frame.drivers.win;
    expect(frame.drivers.winUsb).toBeUndefined();
    const s = await onConnect({ frame, sim: dahuaSim });
    const fold = screen.getByRole('button', { name: title });
    expect(fold.getAttribute('aria-expanded')).toBe('false');
    expect(document.body.textContent).not.toContain(line);
    fireEvent.click(fold);
    expect(document.body.textContent).toContain(line);
    expect(screen.getByRole('link', { name: 'Setup guide' }).getAttribute('href')).toBe(frame.help.drivers);
    expect(screen.queryByRole('alert')).toBeNull(); // a note, no warning
    s.close();
  });

  it.each([
    ['a Mac', 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/154.0'],
    ['Linux', 'Mozilla/5.0 (X11; Linux x86_64) Chrome/154.0'],
    ['a Chromebook', 'Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) Chrome/154.0'],
    ['Android', 'Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/154.0 Mobile Safari/537.36'],
  ])('%s sees nothing of it on Connect', async (_name, ua) => {
    as(ua);
    const s = await onConnect({ frame: xlFrame, sim: xlSim });
    expect(screen.getByRole('button', { name: 'Connect' })).toBeTruthy();
    expect(document.body.textContent).not.toMatch(/One-time USB setup|set up USB|Zadig|WinUSB/);
    expect(screen.queryByRole('link', { name: 'Setup guide' })).toBeNull();
    s.close();
  });

  it('a device that connects over a serial port first has none: WinUSB would take that port away', async () => {
    as(WINDOWS);
    const s = await onConnect({ frame: mirror11Frame, sim: mirror11Sim });
    expect(document.body.textContent).not.toMatch(/One-time USB setup|Zadig|WinUSB/);
    s.close();
  });

  it('the Zadig step goes back into recovery mode the way the device does, in every language of the XL', () => {
    expect(xlFrame.drivers.winHelp).toMatch(/hold the top end of the upper bezel button while plugging it back in\.$/);
    expect(x1iFrame.drivers.winHelp).toMatch(/hold the small pinhole button on the back while plugging it back in\.$/);
    // the button's name as the recovery steps have it, so both texts mean the same one
    const button: Record<string, RegExp> = {
      de: /obere Ende der oberen Rahmentaste/, es: /extremo superior del botón de arriba del marco/, fr: /l’extrémité haute du bouton supérieur du cadre/,
      it: /l’estremità superiore del pulsante più in alto sulla cornice/, nl: /het bovenste uiteinde van de bovenste randknop/,
      pl: /górny koniec górnego przycisku na ramce/, 'pt-BR': /a ponta de cima do botão superior da moldura/, sv: /den övre änden av den övre ramknappen/,
    };
    for (const [lang, name] of Object.entries(button)) {
      const { words } = JSON.parse(readFileSync(`${process.cwd()}/../../../frames/shelly-wall-display-xl/design/words/${lang}.json`, 'utf8')) as { words: { drivers: { winHelp: string }; recoverySteps: string[] } };
      expect(words.recoverySteps.join(' '), lang).toMatch(name);
      expect(words.drivers.winHelp, lang).toMatch(name);
    }
  });

  it('plugging in alone is not enough for the S1 Plus and the Dahua, so their driver steps end in recovery mode', () => {
    const words = (path: string) => (JSON.parse(readFileSync(`${process.cwd()}/../../../frames/${path}.json`, 'utf8')) as { words: { drivers?: { win: string; linux: string }; recoverySteps: string[] } }).words;
    const s1 = words('aqara-s1-plus/design/installer');
    const dahua = words('dahua-vth5341g/design/installer');
    // what each needs while the power comes back
    expect(s1.recoverySteps.join(' ')).toContain('Hold the button and plug in');
    expect(dahua.recoverySteps.join(' ')).toContain('Bridge TP1 and TP2');
    for (const w of [s1, dahua]) for (const os of ['win', 'linux'] as const) expect(w.drivers![os], os).toMatch(/, then unplug your panel and put it back in recovery mode\.$/);
    const mode: Record<string, RegExp> = {
      de: /im Wiederherstellungsmodus\.$/, es: /en modo de recuperación\.$/, fr: /en mode de récupération\.$/, it: /in modalità di ripristino\.$/,
      nl: /in herstelmodus\.$/, pl: /w trybie odzyskiwania\.$/, 'pt-BR': /no modo de recuperação\.$/, sv: /i återställningsläget igen\.$/,
    };
    for (const [lang, end] of Object.entries(mode)) {
      const { win, linux } = words(`aqara-s1-plus/design/words/${lang}`).drivers!;
      expect(win, lang).toMatch(end);
      expect(linux, lang).toMatch(end);
    }
  });
});
