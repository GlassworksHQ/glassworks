// @vitest-environment jsdom
import { act, cleanup, render, screen } from '@testing-library/react';
import { FakeAndroid } from '@glassworks/generic-android-installer/fakes';
import { kilnFrame as apolosign } from '@glassworks/apolosign-calendar-installer/kiln';
import { kilnSim as apolosignSim } from '@glassworks/apolosign-calendar-installer/sim';
import type { UsbUndoLeft } from '@glassworks/kiln-core';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { Screens } from '../src/device/UsbPage';
import { usbDemo } from '../src/device/usbDemo';
import { UsbSession } from '../src/device/usbSession';
import { registry } from '../src/wizard/registry';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: false, media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
});

afterEach(() => { cleanup(); registry.clear(); history.replaceState(null, '', '/'); });

async function renderUndoWithLeft(left?: UsbUndoLeft[]) {
  const frame = {
    ...apolosign,
    undo: async () => ({ removed: [apolosign.apps[0]!], ...(left ? { left } : {}) }),
  };
  const s = new UsbSession({
    frame,
    findUsb: async () => ({ vendorId: 0x2207, productName: 'Apolosign Calendar' }),
    connect: async () => new FakeAndroid({ installed: 700, manufacturer: 'Electron', model: 'Apolosign Calendar', release: '16', sdk: 36, hardware: 'rk30board' }),
  }, true);
  s.setFlow('undo');
  await s.find();
  s.toSteps();
  await s.connect();
  render(<Screens session={s} />);
  return s;
}

describe('Apolosign Undo Done screen', () => {
  it('shows no extra note when Undo restores both screensaver settings cleanly (undo-done)', async () => {
    const s = await usbDemo(apolosign, apolosignSim, 'undo-done', true);
    render(<Screens session={s} />);
    await act(async () => {});
    expect(screen.getByText('Glassworks is off the calendar')).toBeTruthy();
    expect(document.querySelector('.note')).toBeNull();
  });

  it('shows a quiet neutral Note without extra buttons or status colors when Undo leaves a setting alone (undo-done-left)', async () => {
    const s = await usbDemo(apolosign, apolosignSim, 'undo-done-left', true);
    render(<Screens session={s} />);
    await act(async () => {});
    expect(screen.getByText('Glassworks is off the calendar')).toBeTruthy();
    const note = document.querySelector('.note');
    expect(note).toBeTruthy();
    expect(note?.className).toBe('note info');
    expect(note?.textContent).toBe(
      "Kiln left the calendar's screensaver setting as it is, because it couldn't tell what it was before. You can change it in the calendar's settings.",
    );
    expect(document.querySelectorAll('.foot a, .foot button')).toHaveLength(1);
  });

  it('shows the unconfirmed note cleanly through the real recipe when nothing was saved and reading fails', async () => {
    const tablet = new FakeAndroid({ installed: 700, manufacturer: 'Electron', model: 'Apolosign Calendar', release: '16', sdk: 36, hardware: 'rk30board' });
    const orig = tablet.run.bind(tablet);
    tablet.run = async (cmd) => {
      if (cmd === 'settings get secure glassworks_prev_screensaver_enabled') return { out: 'null\n', code: 0 };
      if (cmd === 'settings get secure screensaver_enabled') return { out: 'SecurityException: denied\n', code: 255 };
      if (cmd === 'pm path com.elclcd.screensaver') return { out: '', code: 1 };
      if (cmd === 'settings get secure glassworks_prev_screensaver_overlay') return { out: 'null\n', code: 0 };
      return orig(cmd);
    };
    const s = new UsbSession({
      frame: apolosign,
      findUsb: async () => ({ vendorId: 0x2207, productName: 'Apolosign Calendar' }),
      connect: async () => tablet,
    }, true);
    s.setFlow('undo');
    await s.find();
    s.toSteps();
    await s.connect();
    render(<Screens session={s} />);
    const note = document.querySelector('.note');
    expect(note?.className).toBe('note info');
    expect(note?.textContent).toBe(
      "Kiln couldn't confirm that the calendar's screensaver setting is back to what it was. Try Undo again, or change it in the calendar's settings.",
    );
    expect(note?.textContent).not.toContain('kept what it saved');
  });

  it('keeps the Play check separate from a single unknown screensaver setting', async () => {
    await renderUndoWithLeft([{ what: 'google-play', why: 'unknown' }, { what: 'screensaver', why: 'unknown' }]);
    expect(document.body.textContent).toContain('couldn’t check whether the Google Play version is installed');
    expect(document.body.textContent).toContain("the calendar's screensaver setting as it is");
  });

  it('distinguishes unknown, unconfirmed, plural, and mixed cases honestly', async () => {
    await renderUndoWithLeft([{ what: 'screensaver-overlay', why: 'unconfirmed' }]);
    expect(document.querySelector('.note')?.textContent).toBe(
      "Kiln couldn't confirm that the calendar's screensaver setting is back to what it was. Try Undo again, or change it in the calendar's settings.",
    );
    cleanup();

    await renderUndoWithLeft([
      { what: 'screensaver', why: 'unconfirmed' },
      { what: 'screensaver-overlay', why: 'unconfirmed' },
    ]);
    expect(document.querySelector('.note')?.textContent).toBe(
      "Kiln couldn't confirm that the calendar's screensaver settings are back to what they were. Try Undo again, or change them in the calendar's settings.",
    );
    cleanup();

    await renderUndoWithLeft([
      { what: 'screensaver', why: 'unknown' },
      { what: 'screensaver-overlay', why: 'unknown' },
    ]);
    expect(document.querySelector('.note')?.textContent).toBe(
      "Kiln left the calendar's screensaver settings as they are, because it couldn't tell what they were before. You can change them in the calendar's settings.",
    );
    cleanup();

    await renderUndoWithLeft([
      { what: 'screensaver-overlay', why: 'unknown' },
      { what: 'screensaver', why: 'unconfirmed' },
    ]);
    const mixed = document.querySelector('.note')?.textContent ?? '';
    expect(mixed).toContain("Kiln left the calendar's screensaver setting as it is");
    expect(mixed).toContain("Kiln couldn't confirm that the calendar's screensaver setting is back to what it was.");
  });
});
