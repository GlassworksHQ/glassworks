// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react';
import { kilnFrame as frame } from '@glassworks/skylight-calendar-installer/kiln';
import { Calendar, kilnSim } from '@glassworks/skylight-calendar-installer/sim';
import { afterEach, beforeAll, describe, expect, it } from 'vitest';
import { Screens } from '../src/device/UsbPage';
import { usbDemo } from '../src/device/usbDemo';
import { UsbSession } from '../src/device/usbSession';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
afterEach(cleanup);

describe('Skylight D156 (Calendar 15 & Photo Frame 15) in Kiln', () => {
  it('limits the install to D156 stock Android 12, warns about SKUs/RK3562, and explains a safe way back before connecting', async () => {
    render(<Screens session={await usbDemo(frame, kilnSim, 'find', true)} />);
    expect(screen.getByText(/150-CAL.*150-FRM.*stock Android 12 only.*RK3562.*AY7222A.*watchdog/)).toBeTruthy();
    expect(screen.queryByText(/Android 12 or newer/)).toBeNull();
    expect(screen.queryByText(/Download APK/)).toBeNull();
    expect(screen.getByRole('link', { name: 'Photo Frame Dashboard' })).toBeTruthy();
  });

  it('shows the D156 access limits and guide beside the Android instructions', async () => {
    render(<Screens session={await usbDemo(frame, kilnSim, 'debug', true)} />);
    expect(screen.getByText(/Skylight may hide Android Settings/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'D156 guide' }).getAttribute('href')).toContain('frames/skylight-calendar/README.md#install');
    expect(screen.getByText(/Keep both Skylight and its watchdog enabled/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'SkylightMaxCalendarADB' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Smart home hub on Skylight' })).toBeTruthy();
  });

  it('shows the app-specific Home path while waiting and reports an unconfirmed choice', async () => {
    const { apkName, apk, usb } = kilnSim.demo('run', { fast: true });
    const device = new Calendar({ refuseSetHome: true });
    const s = new UsbSession({
      frame, findUsb: async () => usb, connect: async () => device, homeTimeoutMs: 0, sleep: async () => {},
    }, true);
    await s.pickApk(apkName, apk);
    await s.find();
    s.toSteps();
    let waiting = '';
    const stop = s.subscribe(() => {
      const last = s.state.phases.at(-1);
      if (!waiting && last?.step === 'home' && last.pick) {
        const view = render(<Screens session={s} />);
        waiting = view.container.textContent;
        view.unmount();
      }
    });
    await s.connect();
    stop();
    expect(waiting).toContain('Settings → Apps → Glassworks → Home app');
    expect(waiting).toContain('Photo Frame Dashboard');
    render(<Screens session={s} />);
    expect(screen.getByText(/couldn't confirm the home screen.*Settings → Apps → Glassworks → Home app/)).toBeTruthy();
    expect(screen.queryByText(/Default apps → Home app/)).toBeNull();
  });
});
