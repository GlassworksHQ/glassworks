// @vitest-environment jsdom
// Kiln never cuts off a command that changes a tablet. While one gets no answer, the page says what to look at.
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { kilnFrame } from '@glassworks/generic-android-installer/kiln';
import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { Screens } from '../src/device/UsbPage';
import { UsbSession } from '../src/device/usbSession';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});
beforeEach(() => { vi.useFakeTimers(); vi.spyOn(AbortSignal, 'timeout').mockImplementation(() => new AbortController().signal); });
afterEach(() => { cleanup(); vi.useRealTimers(); vi.restoreAllMocks(); });

const NOTE = /^Check the cable, and the tablet's screen for a question\. Kiln is still waiting for an answer\.$/;

describe.each(['install', 'undo'] as const)('%s', (flow) => {
  async function start(hold: string) {
    const device = new FakeAndroid(flow === 'undo' ? { installed: 700 } : {});
    const run = device.run.bind(device);
    let answer = () => {};
    device.run = async (cmd) => { const r = await run(cmd); if (cmd.startsWith(hold)) await new Promise<void>((resolve) => { answer = resolve; }); return r; };
    const s = new UsbSession({ frame: kilnFrame, findUsb: async () => ({ vendorId: 0x18d1, productName: 'Tablet' }), connect: async () => device }, true);
    await s.pickApk('a.apk', fakeGenericApk());
    await s.find();
    s.setFlow(flow);
    const work = s.connect();
    render(<Screens session={s} />);
    await act(() => vi.advanceTimersByTimeAsync(60_000));
    return { s, work, answer: () => { answer(); } };
  }

  it('a write without an answer shows the note after three minutes, and it goes with the answer', async () => {
    const t = await start(flow === 'undo' ? 'pm uninstall' : 'pm install');
    expect(screen.queryByText(NOTE)).toBeNull();
    await act(() => vi.advanceTimersByTimeAsync(125_000));
    expect(screen.getByText(NOTE)).toBeTruthy();
    await act(() => vi.advanceTimersByTimeAsync(3600_000));
    expect(t.s.state.screen).toBe('working');
    t.answer();
    await act(() => vi.advanceTimersByTimeAsync(300_000));
    await t.work;
    expect(screen.queryByText(NOTE)).toBeNull();
    expect(t.s.state.screen).toBe('done');
  });

  it('a read without an answer ends in an error with Try again, and no note', async () => {
    const t = await start('dumpsys package');
    await t.work;
    expect(t.s.state).toMatchObject({ screen: 'error', error: expect.stringMatching(/^Check the cable, then/) });
    expect(screen.queryByText(NOTE)).toBeNull();
    expect(screen.getByRole('button', { name: /again/i })).toBeTruthy();
  });
});
