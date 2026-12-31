// @vitest-environment jsdom
// /meta-portal: UsbFrame.prepared with allowPrompt=true (ADB interface check on Find, normal Allow prompt,
// undo-after-reboot instructions, and wrong-frame detection).
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { kilnFrame as metaPortal } from '@glassworks/meta-portal-installer/kiln';
import { kilnSim as metaPortalSim } from '@glassworks/meta-portal-installer/sim';
import { kilnFrame as metaPortalGo } from '@glassworks/meta-portal-go-installer/kiln';
import { kilnSim as metaPortalGoSim } from '@glassworks/meta-portal-go-installer/sim';
import { detectWrongFrame } from '../src/standard/detectFrame';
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

describe('/meta-portal prepared USB flow with Allow prompt', () => {
  it('shows Portal ADB instructions on Find, and Undo-after-restart instructions on Undo Find', async () => {
    const s = await usbDemo(metaPortal, metaPortalSim, 'find', true);
    render(<Screens session={s} />);
    expect(screen.getByText('Plug in the Portal')).toBeTruthy();
    expect(document.body.textContent).toContain('Settings → Debug → ADB Enabled');
    expect(document.body.textContent).toContain('Never use a factory reset to undo.');
    expect(screen.queryByText(/Not in the list\? Pick your brand/)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Undo install' }));
    expect(screen.getByText('Plug in the Portal to undo')).toBeTruthy();
    expect(document.body.textContent).toContain('ADB turns off when the Portal restarts');
    expect(document.body.textContent).toContain('Apps → Glassworks → Uninstall');
  });

  it('shows the ADB-off retry hint when Find does not see an ADB USB interface', async () => {
    const s = new UsbSession({
      frame: metaPortal,
      findUsb: async () => { throw new Error(metaPortal.prepared!.missing); },
      connect: async () => { throw new Error('unused'); },
    }, true);
    render(<Screens session={s} />);
    await act(async () => { await s.find(); });
    expect(screen.getByRole('alert').textContent).toContain('tap ADB Enabled once more');
  });

  it('shows the normal Allow prompt (not pre-paired browser text) when connecting', async () => {
    const s = await usbDemo(metaPortal, metaPortalSim, 'allow', true);
    render(<Screens session={s} />);
    expect(screen.getByText('Tap Allow on the Portal')).toBeTruthy();
    expect(screen.queryByText('Waiting for the paired browser')).toBeNull();
  });

  it('shows Portal-specific undo confirmation and note on the Connect step', async () => {
    const s = await usbDemo(metaPortal, metaPortalSim, 'undo-find', true);
    await act(async () => { await s.find(); });
    act(() => { s.toSteps(); });
    render(<Screens session={s} />);
    expect(screen.getByText('Restore the original launcher')).toBeTruthy();
    expect(document.body.textContent).toContain('restores Meta\'s Home screen first');
    expect(document.body.textContent).toContain('Never use a factory reset to undo.');
  });

  it('completes undo-done cleanly and detects a Portal on /android via detectWrongFrame', async () => {
    const s = await usbDemo(metaPortal, metaPortalSim, 'undo-done', true);
    render(<Screens session={s} />);
    expect(screen.getByText('Glassworks is off the Portal')).toBeTruthy();

    const portalShell = {
      run: async (cmd: string) => {
        if (cmd === 'getprop ro.product.device') return { code: 0, out: 'atlas\n' };
        if (cmd === 'getprop ro.product.model') return { code: 0, out: 'Portal Mini\n' };
        return { code: 0, out: '' };
      },
      push: async () => {},
    };
    await expect(detectWrongFrame(portalShell, 'generic-android')).resolves.toEqual({
      id: 'meta-portal',
      name: 'Meta Portal',
      route: '/meta-portal',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalShell, 'meta-portal')).resolves.toBeUndefined();

    const portalPlusShell = {
      run: async (cmd: string) => {
        if (cmd === 'getprop ro.product.device') return { code: 0, out: 'cipher\n' };
        if (cmd === 'getprop ro.product.model') return { code: 0, out: 'Portal+\n' };
        return { code: 0, out: '' };
      },
      push: async () => {},
    };
    await expect(detectWrongFrame(portalPlusShell, 'generic-android')).resolves.toEqual({
      id: 'meta-portal-plus',
      name: 'Meta Portal+',
      route: '/meta-portal-plus',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalPlusShell, 'meta-portal')).resolves.toEqual({
      id: 'meta-portal-plus',
      name: 'Meta Portal+',
      route: '/meta-portal-plus',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalPlusShell, 'meta-portal-plus')).resolves.toBeUndefined();

    const portalGoShell = {
      run: async (cmd: string) => {
        if (cmd === 'getprop ro.product.device') return { code: 0, out: 'terry\n' };
        if (cmd === 'getprop ro.product.model') return { code: 0, out: 'Portal Go\n' };
        return { code: 0, out: '' };
      },
      push: async () => {},
    };
    await expect(detectWrongFrame(portalGoShell, 'generic-android')).resolves.toEqual({
      id: 'meta-portal-go',
      name: 'Meta Portal Go',
      route: '/meta-portal-go',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalGoShell, 'meta-portal')).resolves.toEqual({
      id: 'meta-portal-go',
      name: 'Meta Portal Go',
      route: '/meta-portal-go',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalGoShell, 'meta-portal-plus')).resolves.toEqual({
      id: 'meta-portal-go',
      name: 'Meta Portal Go',
      route: '/meta-portal-go',
      hasGlassworks: false,
    });
    await expect(detectWrongFrame(portalGoShell, 'meta-portal-go')).resolves.toBeUndefined();

    const portalTvShell = {
      run: async (cmd: string) => {
        if (cmd === 'getprop ro.product.device') return { code: 0, out: 'ripley\n' };
        if (cmd === 'getprop ro.product.model') return { code: 0, out: 'Portal TV\n' };
        return { code: 0, out: '' };
      },
      push: async () => {},
    };
    await expect(detectWrongFrame(portalTvShell, 'generic-android')).resolves.toBeUndefined();
  });

  it('shows Portal Go USB-C rubber-cover instructions, Allow prompt, and undo-done cleanly', async () => {
    const s = await usbDemo(metaPortalGo, metaPortalGoSim, 'find', true);
    render(<Screens session={s} />);
    expect(screen.getByText('Plug in the Portal Go')).toBeTruthy();
    expect(document.body.textContent).toContain('protective rubber cover over the USB-C port');
    expect(document.body.textContent).toContain('Settings → Debug → ADB Enabled');
    expect(document.body.textContent).toContain('battery/dock behavior untouched');

    fireEvent.click(screen.getByRole('button', { name: 'Undo install' }));
    expect(screen.getByText('Plug in the Portal Go to undo')).toBeTruthy();
    expect(document.body.textContent).toContain('ADB turns off when the Portal Go restarts');
    expect(document.body.textContent).toContain('Apps → Glassworks → Uninstall');

    cleanup();
    const allow = await usbDemo(metaPortalGo, metaPortalGoSim, 'allow', true);
    render(<Screens session={allow} />);
    expect(screen.getByText('Tap Allow on the Portal Go')).toBeTruthy();
    expect(screen.queryByText('Waiting for the paired browser')).toBeNull();

    cleanup();
    const undoDone = await usbDemo(metaPortalGo, metaPortalGoSim, 'undo-done', true);
    render(<Screens session={undoDone} />);
    expect(screen.getByText('Glassworks is off the Portal Go')).toBeTruthy();
  });
});
