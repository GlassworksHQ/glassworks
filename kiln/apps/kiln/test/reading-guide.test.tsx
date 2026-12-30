// @vitest-environment jsdom
// Reading guide (#5432): every frame in ENGINE renders its real steps and illustrations without WebUSB
// (or without Web Serial for serial frames), never shows fake buttons/telemetry/bench announcements,
// adapts phrasing on handhelds, and leaves capable browsers untouched.
import { ENGINE, INSTALLERS } from '@glassworks/frames/catalog';
import { KILN } from '@glassworks/frames/kiln';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

let mockPathname = '/';
vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('next/navigation', () => ({
  usePathname: () => mockPathname,
  useRouter: () => ({ replace() {}, push() {} }),
}));

import { encodeQr } from '../src/components/QrCode';
import { DeviceReadingGuide, forReader, UsbReadingGuide, WizardReadingGuide } from '../src/components/ReadingGuide';
import { detectInstallSupport } from '../src/components/browserSupport';
import { DevicePage } from '../src/device/DevicePage';
import { I18nProvider } from '../src/i18n/I18n';
import { loadKiln } from '../src/i18n/kiln';
import { loadSetup } from '../src/i18n/setup';
import { progress } from '../src/report/progress';
import { FrameWizard } from '../src/wizard/FrameWizard';
import { registry } from '../src/wizard/registry';
import { mirrorEntry, mirrorFrame, MIRROR_BASE } from './mirror-frame';
import { demoFrame as s1Demo, frame as s1Frame } from './s1-frame';

const setUsb = (on: boolean) => {
  if (on) Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  else delete (navigator as { usb?: unknown }).usb;
};

const setSerial = (on: boolean) => {
  if (on) Object.defineProperty(navigator, 'serial', { configurable: true, value: {} });
  else delete (navigator as { serial?: unknown }).serial;
};

const setHandheld = (on: boolean) => {
  window.matchMedia = ((q: string) => ({
    matches: on && (q.includes('pointer: coarse') || q.includes('max-width: 760px')),
    media: q,
    addEventListener() {},
    removeEventListener() {},
  })) as never;
};

beforeAll(() => {
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});

beforeEach(() => {
  mockPathname = '/';
  setHandheld(false);
  setUsb(false);
  setSerial(false);
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  vi.stubGlobal('fetch', vi.fn(async () => Response.json({ release: null })));
});

afterEach(() => {
  cleanup();
  registry.clear();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  history.replaceState(null, '', '/');
});

function assertNoForbiddenControls(container: HTMLElement) {
  expect(container.querySelectorAll('input[type="file"]').length).toBe(0);
  expect(container.querySelectorAll('button:disabled').length).toBe(0);
  const text = container.textContent ?? '';
  expect(text).not.toMatch(/anonymous install|install counts|ADB key/i);
  expect(text).not.toMatch(/\bConnected\b/);
  // Reading mode must not publish live bench snapshots
  expect(progress()?.snapshot.frame).not.toBe('aqara-s1-plus');
}

describe('reading guide covers every frame in ENGINE', () => {
  it.each(ENGINE)('%s: install guide has steps, illustration, honest handoff, and no fake controls', async (id) => {
    const entry = await KILN[id]!();
    const inst = INSTALLERS[id]!;
    mockPathname = inst.route;
    history.replaceState(null, '', inst.route);

    const view = entry.kind === 'device'
      ? render(<DeviceReadingGuide frame={entry.frame} base={inst.route} />)
      : entry.kind === 'usb'
        ? render(<UsbReadingGuide dev={entry.frame} base={inst.route} />)
        : render(<WizardReadingGuide frame={entry.frame} base={inst.route} />);

    // Heading + honest top banner + inline USB handoff
    expect(screen.getByRole('heading', { level: 1 }).textContent?.trim().length).toBeGreaterThan(5);
    expect(screen.getAllByText(/Chrome or Edge/i).length).toBeGreaterThan(0);
    expect(screen.getByText(/USB connection starts here/i)).toBeTruthy();

    // Every frame renders at least one visual (SVG diagram, hardware stage, or photo trigger)
    if (entry.kind === 'usb') {
      expect(view.container.querySelector('.usb-guide svg')).toBeTruthy();
      expect(view.container.querySelector('.tab .dlg')).toBeTruthy();
      expect(screen.getByRole('heading', { name: /Turn on USB debugging/i })).toBeTruthy();
      if (entry.frame.onDevice) {
        expect(screen.getAllByRole('link', { name: /Install from the tablet/i }).length).toBeGreaterThan(0);
      }
    } else if (entry.kind === 'device') {
      expect(view.container.querySelectorAll('.isteps li').length).toBeGreaterThanOrEqual(4);
      expect(view.container.querySelector('svg')).toBeTruthy();
      expect(screen.getByRole('tab', { name: /Keep the original system/i })).toBeTruthy();
      expect(screen.getByRole('tab', { name: /Full system image/i })).toBeTruthy();
    } else {
      const expectedSteps = entry.frame.recoveryMethods?.[0]?.steps ?? entry.frame.recoverySteps ?? [];
      expect(expectedSteps.length).toBeGreaterThan(0);
      expect(view.container.querySelectorAll('.isteps li').length).toBe(expectedSteps.length);
      expect(screen.getByRole('button', { name: /Show me a photo/i })).toBeTruthy();
      expect(entry.frame.photo).toBeTruthy();
      // Switching to X2i's resistor tab renders its PinoutCard SVG
      if (entry.frame.recoveryMethods && entry.frame.recoveryMethods.length > 1) {
        const second = entry.frame.recoveryMethods[1]!;
        fireEvent.click(screen.getByRole('tab', { name: second.title }));
        expect(view.container.querySelectorAll('.isteps li').length).toBe(second.steps.length);
        if (entry.frame.recovery.button?.bridge) {
          expect(view.container.querySelector('.pinout-card svg')).toBeTruthy();
        }
      }
    }

    assertNoForbiddenControls(view.container);
  });

  const undoFrames = ENGINE.filter((id) => {
    const inst = INSTALLERS[id]!;
    return inst.wayBack?.how === 'restore-backup' || Object.values(inst.flows ?? {}).some((f) => f.wayBack?.how === 'restore-blocks');
  });

  it.each(undoFrames)('%s: undo guide renders steps and no broken restore buttons', async (id) => {
    const entry = await KILN[id]!();
    const inst = INSTALLERS[id]!;
    mockPathname = `${inst.route}/undo`;
    history.replaceState(null, '', `${inst.route}/undo`);

    const view = entry.kind === 'device'
      ? render(<DeviceReadingGuide frame={entry.frame} base={inst.route} undo />)
      : entry.kind === 'wizard'
        ? render(<WizardReadingGuide frame={entry.frame} base={inst.route} undo />)
        : null;

    expect(view).not.toBeNull();
    expect(screen.getByRole('heading', { level: 1, name: /Put your original software back/i })).toBeTruthy();
    expect(view!.container.querySelectorAll('.isteps li').length).toBeGreaterThanOrEqual(3);
    assertNoForbiddenControls(view!.container);
  });
});

describe('feature detection and capable-browser invariance', () => {
  it('detects Web Serial requirement from installer.json without browser-name sniffing', () => {
    setUsb(true);
    setSerial(false);
    expect(detectInstallSupport('aqara-s1-plus').canInstall).toBe(true);
    expect(detectInstallSupport('lululemon-mirror-1.1').canInstall).toBe(false);
    expect(detectInstallSupport('lululemon-mirror-1.1').missingSerial).toBe(true);

    setSerial(true);
    expect(detectInstallSupport('lululemon-mirror-1.1').canInstall).toBe(true);
    expect(detectInstallSupport('lululemon-mirror-1.1').missingSerial).toBe(false);
  });

  it('desktop with WebUSB opens the real wizard unchanged', async () => {
    setUsb(true);
    setHandheld(false);
    mockPathname = '/aqara-s1-plus';
    render(<FrameWizard frame={s1Frame} demo={s1Demo} base="/aqara-s1-plus" />);
    expect(await screen.findByRole('button', { name: 'Connect' })).toBeTruthy();
    expect(screen.queryByText(/Reading guide/i)).toBeNull();
  });

  it('handheld with WebUSB on a wall panel defaults to the reading guide with an Open the installer override', async () => {
    setUsb(true);
    setHandheld(true);
    mockPathname = '/aqara-s1-plus';
    render(<FrameWizard frame={s1Frame} demo={s1Demo} base="/aqara-s1-plus" />);
    expect(await screen.findByRole('heading', { level: 1, name: /How to install Glassworks on Aqara S1 Plus/i })).toBeTruthy();
    const override = screen.getByRole('button', { name: /Plugged in over USB\? Open the installer/i });
    fireEvent.click(override);
    expect(await screen.findByRole('button', { name: 'Connect' })).toBeTruthy();
  });

  it('handheld hides QR behind Show QR code, and desktop omits QR and Share', async () => {
    setUsb(false);
    setHandheld(false);
    const { rerender } = render(<WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" />);
    expect(screen.queryByRole('button', { name: /Show QR code/i })).toBeNull();
    expect(screen.queryByRole('button', { name: /Share link/i })).toBeNull();
    expect(screen.getAllByRole('button', { name: /Copy link/i }).length).toBeGreaterThan(0);

    cleanup();
    setHandheld(true);
    render(<WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" support={{ canInstall: false, secure: true, missingSerial: false, handheld: true, canShare: true, preferGuide: false }} />);
    expect(screen.getAllByRole('button', { name: /Share link/i }).length).toBeGreaterThan(0);
    expect(document.querySelector('svg[aria-label^="QR code"]')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Show QR code/i }));
    expect(document.querySelector('svg[aria-label^="QR code"]')).toBeTruthy();
    void rerender;
  });

  it('DevicePage without WebUSB renders the Mirror reading guide without downloading or showing ember buttons', async () => {
    setUsb(false);
    mockPathname = MIRROR_BASE;
    history.replaceState(null, '', MIRROR_BASE);
    const { container } = render(<DevicePage frame={mirrorFrame} demo={mirrorEntry} base={MIRROR_BASE} />);
    expect(await screen.findByRole('heading', { level: 1, name: new RegExp(`How to install Glassworks on ${mirrorFrame.name}`, 'i') })).toBeTruthy();
    expect(container.querySelectorAll('.btn.ember').length).toBe(0);
    assertNoForbiddenControls(container);
  });
});

describe('phone phrasing and QR encoder', () => {
  it('rewrites computer-centric prose on handhelds while preserving quoted UI strings', () => {
    expect(forReader('Plug the cable in from this computer.', true)).toBe('Plug the cable in from the computer.');
    expect(forReader('Plugged straight into this computer', true)).toBe('Plugged straight into a computer');
    expect(forReader('The tablet asks if it should trust this computer. Check “Always allow from this computer”, then tap Allow.', true))
      .toBe('The tablet asks if it should trust the computer. Check “Always allow from this computer”, then tap Allow.');
    expect(forReader('Plug the cable in from this computer.', false)).toBe('Plug the cable in from this computer.');
  });

  it('encodes Kiln URLs cleanly into valid square QR matrices', () => {
    const qr = encodeQr('https://kiln.glassworks.dev/shelly-wall-display-xl/undo');
    expect(qr).not.toBeNull();
    expect(qr!.size).toBeGreaterThanOrEqual(29);
    expect(qr!.modules.length).toBe(qr!.size * qr!.size);
    // Top-left finder pattern corner is dark
    expect(qr!.modules[0]).toBe(1);
    expect(encodeQr('x'.repeat(200))).toBeNull();
  });

  it('renders translated reading guide copy in German', async () => {
    const [kilnDe, setupDe] = await Promise.all([loadKiln('de'), loadSetup('de')]);
    await act(async () => {
      render(
        <I18nProvider loaders={{ kiln: loadKiln, setup: loadSetup }} initial={{ lang: 'de', catalogs: { kiln: kilnDe, setup: setupDe } }}>
          <WizardReadingGuide frame={s1Frame} base="/aqara-s1-plus" />
        </I18nProvider>,
      );
    });
    expect(screen.getByRole('heading', { level: 1, name: /So installierst du Glassworks auf Aqara S1 Plus/i })).toBeTruthy();
    expect(screen.getAllByRole('button', { name: 'Link kopieren' }).length).toBeGreaterThan(0);
  });
});
