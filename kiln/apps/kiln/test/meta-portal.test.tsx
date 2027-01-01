// @vitest-environment jsdom
// /meta-portal: UsbFrame.prepared with allowPrompt=true (ADB interface check on Find, normal Allow prompt,
// undo-after-reboot instructions, and wrong-frame detection).
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { kilnFrame as metaPortal } from '@glassworks/meta-portal-installer/kiln';
import { frameWordsIn } from '@glassworks/frames/words';
import { kilnSim as metaPortalSim, PREV_HOME_KEY, SimMetaPortal, STOCK_PORTAL_HOME } from '@glassworks/meta-portal-installer/sim';
import { kilnFrame as metaPortalGo } from '@glassworks/meta-portal-go-installer/kiln';
import { kilnSim as metaPortalGoSim } from '@glassworks/meta-portal-go-installer/sim';
import { kilnFrame as metaPortalPlus } from '@glassworks/meta-portal-plus-installer/kiln';
import { kilnSim as metaPortalPlusSim } from '@glassworks/meta-portal-plus-installer/sim';
import { detectWrongFrame } from '../src/standard/detectFrame';
import { UsbReadingGuide } from '../src/components/ReadingGuide';
import { displayFrame } from '../src/i18n/frameNames';
import { useGuide } from '../src/recovery/Guide';
import { mount, type RecoveryData } from '../src/recovery/player';
import { frame as s1 } from './s1-frame';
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
  it('uses the recovery cable and finish in each rear close-up, with a local gradient per drawing', () => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    mount(svg, s1.recovery);
    const original = svg.querySelector('#kr-plug')!.innerHTML.trim();
    const stops = svg.querySelector('#kr-plugG')!.innerHTML;
    const ids = (['handle', 'speaker', 'pedestal'] as const).map(at => {
      const chapter = document.createElement('div');
      chapter.id = at;
      chapter.innerHTML = '<svg data-case></svg>';
      mount(chapter, {
        frame: 'test', name: 'Display', body: { w: 250, h: 170, thickness: 20 },
        steps: ['plug'], port: { edge: 'back', kind: 'usb-c', at },
      });
      const plug = chapter.querySelector('[id$="-plug"]')!;
      const gradient = chapter.querySelector('linearGradient[id$="-plugG"]')!;
      expect(gradient.innerHTML).toBe(stops);
      expect(plug.innerHTML.trim()).toBe(original.replace('#kr-plugG', '#' + gradient.id));
      return gradient.id;
    });
    expect(new Set(ids).size).toBe(3);
  });

  it('translates each illustrated step and keeps the firmware labels and installer intact', async () => {
    const words = await frameWordsIn(metaPortalGo.id, 'es');
    const dev = displayFrame(metaPortalGo, words);
    expect(words?.frame?.summary).toContain('batería');
    expect(dev.app).toBe('Glassworks para Android');
    expect(dev.noHome).toContain('Deshacer instalación');
    expect(words?.picker?.wayBack).toContain('Al deshacer la instalación');
    expect(dev.grants.presence?.name).toBe('Encender la pantalla al acercarte');
    expect(dev.prepared?.walkthrough?.handleCover?.title).toBe('Levanta la cubierta de goma');
    expect(dev.prepared?.walkthrough?.undoSettings).toBe('Ajustes de Android');
    expect(dev.identifyPicked().steps.unlock).toEqual(metaPortalGo.identifyPicked().steps.unlock);
    expect(metaPortalGo.prepared?.walkthrough?.handleCover?.title).toBe('Lift the rubber cover');
  });

  it('keeps the desktop reading guide on the requested chapter and reveals Undo from its instructions', () => {
    render(<UsbReadingGuide dev={metaPortalGo} base="/meta-portal-go" initialSection="guide-allow" />);
    expect(screen.getByRole('img', { name: 'Always allow from this computer' })).toBeTruthy();
    const undo = within(screen.getByRole('region', { name: 'The way back' }));
    const open = undo.getByRole('button', { name: /Open the Glassworks menu/ });
    expect(open.hasAttribute('aria-controls')).toBe(false);
    expect(open.hasAttribute('aria-current')).toBe(false);
    fireEvent.click(open);
    expect(open.getAttribute('aria-controls')).toBe(screen.getByRole('img', { name: 'Open the Glassworks menu' }).id);
    expect(open.getAttribute('aria-current')).toBe('step');
    expect(undo.getByText(/Settings → Debug → ADB Enabled/)).toBeTruthy();
    expect(window.location.hash).toBe('#guide-undo');
  });

  it('keeps the requested Undo step when a delayed scroll report includes the end of Set up', () => {
    type Change = { target: HTMLElement; isIntersecting: boolean; intersectionRatio: number };
    let report: (entries: Change[]) => void;
    vi.stubGlobal('IntersectionObserver', class {
      constructor(callback: typeof report, options?: IntersectionObserverInit) {
        if (options?.rootMargin) report = callback;
      }
      observe() {}
      disconnect() {}
    });
    const entry = (id: string, intersectionRatio: number) => ({
      target: document.getElementById(id)!, intersectionRatio, isIntersecting: intersectionRatio > 0,
    });
    try {
      render(<UsbReadingGuide dev={metaPortalGo} base="/meta-portal-go" initialSection="guide-allow" />);
      const undo = within(screen.getByRole('region', { name: 'The way back' }));
      fireEvent.click(undo.getByRole('button', { name: /Lift the rubber cover/ }));
      act(() => { report([entry('guide-setup', 0.4), entry('guide-undo', 0.8)]); });
      act(() => { report([entry('guide-setup', 0), entry('guide-undo', 1)]); });
      expect(window.location.hash).toBe('#guide-undo');
      expect(screen.getByRole('img', { name: 'Lift the rubber cover' })).toBeTruthy();
      act(() => { report([entry('guide-debug', 1), entry('guide-undo', 0.1)]); });
      expect(window.location.hash).toBe('#guide-debug');
      act(() => { report([entry('guide-debug', 0), entry('guide-setup', 0.5), entry('guide-undo', 1)]); });
      expect(window.location.hash).toBe('#guide-undo');
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('uses the recovery checklist and case player, with manual checks independent of the current animation', async () => {
    const session = await usbDemo(metaPortalGo, metaPortalGoSim, 'find', true);
    const { container } = render(<Screens session={session} />);
    const ticks = () => Array.from(container.querySelectorAll('.isteps button.inum'), el => el.getAttribute('aria-pressed'));
    expect(ticks()).toEqual(['false', 'false', 'false']);
    const list = screen.getByRole('list', { name: /steps/i });
    fireEvent.click(list.querySelector('.inum')!);
    expect(list.querySelector('.up')?.textContent).toContain('Lift the rubber cover');
    const controls = container.querySelector('.howto-art .recview .guide-controls')!;
    expect(controls).toBeTruthy();
    const player = within(controls as HTMLElement);
    fireEvent.click(player.getByRole('button', { name: /Lift the rubber cover/ }));
    const drawing = container.querySelector('.recview svg[data-case]');
    expect(drawing?.querySelector('[id$="-lip"]')).toBeTruthy();
    fireEvent.click(player.getByRole('button', { name: /Plug in a USB-C/ }));
    expect(container.querySelector('.recview svg[data-case]')).toBe(drawing);
    expect(ticks()).toEqual(['true', 'false', 'false']);
    fireEvent.click(screen.getByRole('button', { name: 'Undo install' }));
    expect(ticks()).toEqual(['false', 'false', 'false', 'false']);
  });

  it('plays the instructions independently of USB, restarts at the hidden menu on Undo, and supports manual navigation', () => {
    const findUsb = vi.fn(async () => { throw new Error('unexpected USB request'); });
    const connect = vi.fn(async () => { throw new Error('unexpected connect'); });
    const session = new UsbSession({ frame: metaPortalGo, findUsb, connect }, true);
    render(<Screens session={session} />);
    const player = within(screen.getByRole('group', { name: 'Animation controls' }));
    const text = within(screen.getByRole('region', { name: 'Plug in the Portal Go' }));
    const step = (label: RegExp) => player.getByRole('button', { name: label });
    expect(step(/Settings → Debug/).getAttribute('aria-current')).toBe('step');
    fireEvent.click(text.getByRole('button', { name: /Lift the rubber cover/ }));
    expect(screen.getByRole('img', { name: 'Lift the rubber cover' })).toBeTruthy();
    expect(step(/Lift the rubber cover/).getAttribute('aria-current')).toBe('step');
    fireEvent.click(step(/Plug in a USB-C/));
    expect(text.getByRole('button', { name: /Plug in a USB-C/ }).getAttribute('aria-current')).toBe('step');
    fireEvent.click(step(/Pause animation/));
    fireEvent.click(text.getByRole('button', { name: /Lift the rubber cover/ }));
    expect(step(/Lift the rubber cover/).getAttribute('aria-current')).toBe('step');
    expect(step(/Play animation/)).toBeTruthy();
    fireEvent.click(step(/Plug in a USB-C/));
    expect(step(/Play animation/)).toBeTruthy();
    fireEvent.click(step(/Replay animation/));
    expect(step(/Pause animation/)).toBeTruthy();
    expect(step(/Settings → Debug/).getAttribute('aria-current')).toBe('step');
    fireEvent.click(screen.getByRole('button', { name: 'Undo install' }));
    expect(step(/Open the Glassworks menu/).getAttribute('aria-current')).toBe('step');
    expect(screen.getByText(/top-left corner five times/)).toBeTruthy();
    expect(screen.getByText(/Apps → Glassworks → Uninstall/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Install instead' }));
    expect(step(/Settings → Debug/).getAttribute('aria-current')).toBe('step');
    expect(player.queryByRole('button', { name: /Open the Glassworks menu/ })).toBeNull();
    expect(findUsb).not.toHaveBeenCalled();
    expect(connect).not.toHaveBeenCalled();
  });

  it.each([
    [metaPortal, metaPortalSim], [metaPortalPlus, metaPortalPlusSim],
  ] as const)('shows the rear cable without the Go handle on $id', async (frame, sim) => {
    const session = await usbDemo(frame, sim, 'find', true);
    render(<Screens session={session} />);
    const player = within(screen.getByRole('group', { name: 'Animation controls' }));
    expect(player.queryByRole('button', { name: /rubber cover/ })).toBeNull();
    fireEvent.click(player.getByRole('button', { name: /Plug in a USB-C/ }));
    expect(screen.getByRole('img', { name: 'Plug in a USB-C data cable' })).toBeTruthy();
  });

  it.each([
    [metaPortal, metaPortalSim, '[data-body] line'],
    [metaPortalPlus, metaPortalPlusSim, '[data-pedestal]'],
    [metaPortalGo, metaPortalGoSim, '[data-dock]'],
  ] as const)('turns the same $id model around for the hardware steps and back on replay', async (frame, sim, support) => {
    const session = await usbDemo(frame, sim, 'find', true);
    const { container } = render(<Screens session={session} />);
    const player = within(screen.getByRole('group', { name: 'Animation controls' }));
    const stage = container.querySelector('.recview')!;
    const body = stage.querySelector('[data-body]');
    const hardware = stage.querySelector('svg[data-case]');
    expect(body).toBeTruthy();
    expect(hardware).toBeTruthy();
    expect(stage.querySelector('[data-rear]')).toBeNull();
    fireEvent.click(player.getByRole('button', { name: /Pause animation/ }));
    if (frame === metaPortalGo) {
      fireEvent.click(player.getByRole('button', { name: /Lift the rubber cover/ }));
      expect(stage.querySelector('[data-rear] [data-body]')).toBe(body);
      expect(hardware!.querySelector('[id$="-driver"]')?.getAttribute('opacity')).toBe('1');
    }
    fireEvent.click(player.getByRole('button', { name: /Plug in a USB-C/ }));
    expect(stage.querySelector('[data-rear] [data-body]')).toBe(body);
    expect(stage.querySelector(support)).toBeTruthy();
    expect(stage.querySelector('svg[data-case]')).toBe(hardware);
    const axis = hardware!.querySelector('[id$="-axis"]')!;
    expect(stage.querySelector('svg[data-lead] use')?.getAttribute('href')).toBe('#' + axis.id);
    expect(Number(axis.querySelector('[id$="-plug"]')?.getAttribute('opacity'))).toBeGreaterThan(0);
    fireEvent.click(player.getByRole('button', { name: /Replay animation/ }));
    expect(stage.querySelector('[data-rear]')).toBeNull();
    expect(stage.querySelector('[data-body]')).toBe(body);
  });

  it('keeps the same cable and rear surface when seeking back from the USB picker', () => {
    const data: RecoveryData = {
      frame: metaPortalGo.id, name: 'Portal Go', body: { w: 250, h: 170, thickness: 20 },
      port: { edge: 'back', at: 'handle', kind: 'usb-c' },
      screen: { short: 'Portal Go', settings: 'Settings', page: 'Debug', tap: 'ADB Enabled', undoSettings: 'Android settings' },
      steps: ['corner', 'menu', 'cover', 'plug', 'pick', 'trust', 'allow'],
      labels: { pick: 'Pick the Portal Go', plug: 'Connect the cable' },
    };
    function CombinedGuide() {
      const guide = useGuide(data);
      return <>{guide?.drawing}{guide?.controls}</>;
    }
    const { container } = render(<CombinedGuide />);
    const hardware = container.querySelector('svg[data-case]');
    expect(hardware).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /Pause animation/ }));
    fireEvent.click(screen.getByRole('button', { name: /Pick the Portal Go/ }));
    expect(container.querySelector('[data-scene="pick"]')?.textContent).toContain('USB');
    fireEvent.click(screen.getByRole('button', { name: /Connect the cable/ }));
    expect(container.querySelector('svg[data-case]')).toBe(hardware);
    expect(Number(hardware?.querySelector('[id$="-plug"]')?.getAttribute('opacity'))).toBeGreaterThan(0);
  });

  it('explains the restored launcher instead of sending the owner to an unavailable chooser', async () => {
    const session = await usbDemo(metaPortal, {
      ...metaPortalSim,
      demo: (name, options) => ({ ...metaPortalSim.demo(name, options), device: new SimMetaPortal({ refuseSetHome: true }) }),
    }, 'done', true);
    render(<Screens session={session} />);
    expect(document.body.textContent).toContain('Kiln restored your original home screen');
    expect(document.body.textContent).not.toContain('Default apps');
  });

  it('shows the browser picker before the trust prompt and never advances the installer from a preview', async () => {
    const session = await usbDemo(metaPortalGo, metaPortalGoSim, 'debug', true);
    render(<Screens session={session} />);
    expect(screen.getByRole('img', { name: 'Pick the Portal Go' })).toBeTruthy();
    const player = within(screen.getByRole('group', { name: 'Animation controls' }));
    fireEvent.click(player.getByRole('button', { name: /Tap Allow/ }));
    expect(screen.getByRole('img', { name: 'Tap Allow on the Portal Go' })).toBeTruthy();
    expect(session.get().screen).toBe('debug');
    expect(screen.getByRole('button', { name: 'Connect and install' }).hasAttribute('disabled')).toBe(false);
  });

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

  it('marks Undo when an old install keeps device admin, then Connect if a retry picks an unsupported Portal TV', async () => {
    const portal = new SimMetaPortal({ installed: 700, secure: [[PREV_HOME_KEY, STOCK_PORTAL_HOME]], refuseDropAdmin: true });
    const tv = new SimMetaPortal({ productDevice: 'ripley', model: 'Portal TV' });
    const s = new UsbSession({
      frame: metaPortal, findUsb: async () => ({ vendorId: 0x2ec6, productName: 'Portal' }),
      connect: vi.fn().mockResolvedValueOnce(portal).mockResolvedValueOnce(tv), sleep: async () => {},
    }, true);
    s.setFlow('undo');
    await s.find();
    s.toSteps();
    await s.connect();
    expect(s.state.error).toContain('still holds device admin');
    expect(portal.home).toBe(STOCK_PORTAL_HOME);
    expect(portal.installed).toBe(700);
    render(<Screens session={s} />);
    expect(screen.getByRole('listitem', { current: 'step' }).textContent).toBe('Undo');

    await act(async () => { await s.connect(); });
    expect(s.state.error).toContain('Portal TV');
    expect(screen.getByRole('listitem', { current: 'step' }).textContent).toBe('Connect');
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
    expect(document.body.textContent).toContain('Lift the rubber cover');
    expect(document.body.textContent).toContain('inside the handle on the back');
    expect(document.body.textContent).toContain('Settings → Debug → ADB Enabled');
    expect(document.body.textContent).toContain('account, apps, and charging setup');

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
