// @vitest-environment jsdom
import { act, cleanup, render, screen } from '@testing-library/react';
import { FakeAndroid } from '@glassworks/generic-android-installer/fakes';
import { kilnFrame as fireTablet } from '@glassworks/amazon-fire-tablet-installer/kiln';
import { kilnSim as fireTabletSim } from '@glassworks/amazon-fire-tablet-installer/sim';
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
    ...fireTablet,
    undo: async () => ({ removed: [fireTablet.apps[0]!], ...(left ? { left } : {}) }),
  };
  const s = new UsbSession({
    frame,
    findUsb: async () => ({ vendorId: 0x1949, productName: 'KFTUWI' }),
    connect: async () => new FakeAndroid({ installed: 700, manufacturer: 'Amazon', model: 'KFTUWI', release: '11', sdk: 30, hardware: 'mt8186' }),
  }, true);
  s.setFlow('undo');
  await s.find();
  s.toSteps();
  await s.connect();
  render(<Screens session={s} />);
  return s;
}

describe('Amazon Fire Tablet Undo Done screen', () => {
  it('shows no extra note when Undo restores Fire OS packages and settings cleanly (undo-done)', async () => {
    const s = await usbDemo(fireTablet, fireTabletSim, 'undo-done', true);
    render(<Screens session={s} />);
    await act(async () => {});
    expect(screen.getByText('Glassworks is off the Fire tablet')).toBeTruthy();
    expect(document.querySelector('.note')).toBeNull();
  });

  it('shows a neutral setting note when Undo leaves a Fire OS setting alone (undo-done-left)', async () => {
    const s = await usbDemo(fireTablet, fireTabletSim, 'undo-done-left', true);
    render(<Screens session={s} />);
    await act(async () => {});
    expect(screen.getByText('Glassworks is off the Fire tablet')).toBeTruthy();
    const note = document.querySelector('.note');
    expect(note?.className).toBe('note info');
    expect(note?.textContent).toBe(
      "Kiln left a setting on the Fire tablet as it is, because it couldn't tell what it was before.",
    );
  });

  it('distinguishes plural unknown and unconfirmed Fire OS settings honestly', async () => {
    await renderUndoWithLeft([
      { what: 'lockscreen-ads', why: 'unknown' },
      { what: 'stay-awake', why: 'unknown' },
    ]);
    expect(document.querySelector('.note')?.textContent).toBe(
      "Kiln left some settings on the Fire tablet as they are, because it couldn't tell what they were before.",
    );
    cleanup();

    await renderUndoWithLeft([
      { what: 'kso', why: 'unconfirmed' },
      { what: 'lockscreen-ads', why: 'unconfirmed' },
    ]);
    expect(document.querySelector('.note')?.textContent).toBe(
      "Kiln couldn't confirm that some settings on the Fire tablet are back to what they were. Try Undo again.",
    );
  });

  it('shows Fire OS-specific noHome guidance instead of nonexistent Default apps → Home app when stock launcher wins', async () => {
    const s = await usbDemo(fireTablet, fireTabletSim, 'vendor', true);
    render(<Screens session={s} />);
    await act(async () => {});
    const lede = document.querySelector('.lede')?.textContent ?? '';
    expect(lede).toContain("Fire OS kept Amazon's stock launcher");
    expect(lede).not.toContain('Default apps');
  });
});
