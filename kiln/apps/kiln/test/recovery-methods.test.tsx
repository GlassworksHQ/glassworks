// @vitest-environment jsdom
// Multi-method Connect screen (FrameWords `recoveryMethods` + `action: 'adb-loader'`): lets a frame offer
// selectable ways into recovery mode (e.g. X2i pre-2.8.6 USB ADB restart vs. 220 kΩ bridge animation) while
// preserving the one-ember-button rule and synchronous WebUSB picker semantics.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import type { PanelShell } from '@glassworks/adb';
import type { Devices } from '@glassworks/kiln-core';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

import { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { noPanel } from './closed-list';

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.spyOn(console, 'error').mockImplementation(() => {});
});

const open: Session[] = [];
afterEach(() => {
  cleanup();
  for (const s of open.splice(0)) s.close();
});

const embers = () => [...document.querySelectorAll('.btn.ember')].map((b) => b.textContent);

function makeSession(opts: { requestAdb?: Devices['requestAdb'] } = {}) {
  const devices: Devices = {
    knownFastboot: async () => undefined,
    requestFastboot: async () => { throw new DOMException('none', 'NotFoundError'); },
    knownAdb: async () => undefined,
    requestAdb: opts.requestAdb ?? (async () => { throw noPanel(); }),
  };
  const s = new Session({
    recipe: x2iSim.recipe,
    frame: x2iFrame,
    devices,
    requestFel: async () => { throw new DOMException('none', 'NotFoundError'); },
    asset: async () => new Uint8Array(),
    hasAsset: async () => true,
    backups: { save: async () => {}, original: async () => undefined, files: async () => [] },
    loadKey: async () => ({ publicKey: 'QAAAAtest kiln@test' }) as never,
    simulated: true,
  });
  open.push(s);
  return s;
}

describe('Connect screen recovery methods (Shelly Wall Display X2i)', () => {
  it('defaults to pre-2.8.6 USB method with both tap combos, hides bridge diagram, and keeps one ember button', async () => {
    const s = makeSession();
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    await act(async () => {});

    expect(screen.getByRole('radiogroup', { name: 'How to enter recovery mode' })).toBeTruthy();
    expect(document.body.textContent).toContain('F H F F H F H H');
    expect(document.body.textContent).toContain('H F H H F F F F');
    expect(document.querySelector('.recview')).toBeNull();
    expect(embers()).toEqual(['Restart into Loader']);
    expect(screen.getByRole('button', { name: 'Already in Loader' })).toBeTruthy();
  });

  it('switches to the 220 kΩ resistor method, shows the bridge animation, and makes Connect the one ember button', async () => {
    const s = makeSession();
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    await act(async () => {});

    fireEvent.click(screen.getByRole('radio', { name: /Any firmware version/i }));
    expect(document.querySelector('.recview')).not.toBeNull();
    expect(document.body.textContent).toContain('220 kΩ resistor');
    expect(embers()).toEqual(['Connect']);
  });

  it('restarts into Loader via WebUSB ADB synchronously inside the click, then promotes Connect to the ember button', async () => {
    const rebootToLoader = vi.fn(async () => {});
    const close = vi.fn(async () => {});
    let syncCalled = false;
    const requestAdb: Devices['requestAdb'] = () => {
      syncCalled = true;
      const shell: PanelShell = {
        run: async () => ({ out: '', code: 0 }),
        push: async () => {},
        rebootToLoader,
        close,
      };
      return Promise.resolve(shell);
    };
    const s = makeSession({ requestAdb });
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    // Let loadKey() resolve before clicking.
    await act(async () => {});

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Restart into Loader' }));
      expect(syncCalled).toBe(true);
    });

    expect(rebootToLoader).toHaveBeenCalledTimes(1);
    expect(close).toHaveBeenCalledTimes(1);
    expect(document.body.textContent).toContain('The panel is restarting into recovery mode');
    expect(embers()).toEqual(['Connect']);
  });

  it('surfaces a clean inline error if the ADB restart is cancelled or refused', async () => {
    const s = makeSession({
      requestAdb: async () => { throw new Error('ADB refused reboot:loader'); },
    });
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    await act(async () => {});

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Restart into Loader' }));
    });

    expect(document.body.textContent).toContain("Kiln couldn't restart your panel into recovery mode");
    expect(document.body.textContent).toContain('ADB refused reboot:loader');
    expect(embers()).toEqual(['Restart into Loader']);
  });

  it('after automatic restart into Loader during Undo, shows only Connect and collapses manual methods behind "Panel didn’t show up?"', async () => {
    const s = makeSession();
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    await act(async () => {});

    act(() => {
      s.store.dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: true, inRecovery: true, tried: true } });
      s.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
    });

    expect(screen.getByText(x2iFrame.undo.giveBack.back)).toBeTruthy();
    expect(screen.getByText('The panel is restarting into recovery mode on its own')).toBeTruthy();
    expect(embers()).toEqual(['Connect']);

    // Manual method choices, cable note, steps, and recovery animation stay hidden behind the collapsed fallback.
    expect(screen.queryByRole('radiogroup', { name: 'How to enter recovery mode' })).toBeNull();
    expect(screen.queryByRole('list', { name: 'Recovery mode steps' })).toBeNull();
    expect(document.body.textContent).not.toContain('Use a USB-C to USB-A data cable');
    expect(document.querySelector('.recview')).toBeNull();

    const trigger = screen.getByRole('button', { name: 'Panel didn’t show up?' });
    expect(trigger.getAttribute('aria-expanded')).toBe('false');

    // Expanding the fallback reveals both recovery methods, the cable note, and steps while keeping Connect as the one ember button.
    fireEvent.click(trigger);
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByRole('radiogroup', { name: 'How to enter recovery mode' })).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Recovery mode steps' })).toBeTruthy();
    expect(document.body.textContent).toContain('Use a USB-C to USB-A data cable');
    expect(embers()).toEqual(['Connect']);
    expect(screen.getByRole('button', { name: 'Restart into Loader' }).className).toMatch(/\bghost\b/);

    // Switching to the 220 kΩ resistor method inside the expanded fallback brings back the bridge diagram.
    fireEvent.click(screen.getByRole('radio', { name: /Any firmware version/i }));
    expect(document.querySelector('.recview')).not.toBeNull();
    expect(embers()).toEqual(['Connect']);
  });

  it('keeps the full recovery method picker visible during Undo when removal was skipped or reset after a stop', async () => {
    const s = makeSession();
    render(<Wizard session={s} frame={x2iFrame} base="/shelly-wall-display-x2i" />);
    await act(async () => {});

    // Skipped Remove Glassworks: no automatic restart.
    act(() => {
      s.store.dispatch({ type: 'undo', patch: { depth: 'keep', appsBack: false, inRecovery: false, skipped: true, tried: true } });
      s.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' });
    });

    expect(screen.queryByRole('button', { name: 'Panel didn’t show up?' })).toBeNull();
    expect(screen.getByRole('radiogroup', { name: 'How to enter recovery mode' })).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Recovery mode steps' })).toBeTruthy();
    expect(document.body.textContent).toContain('Use a USB-C to USB-A data cable');
    expect(embers()).toEqual(['Restart into Loader']);

    // After a pre-boot stop that cleared appsBack + inRecovery (A2): full picker stays visible.
    act(() => {
      s.store.dispatch({ type: 'undo', patch: { appsBack: false, inRecovery: false, skipped: false, tried: false } });
    });
    expect(screen.queryByRole('button', { name: 'Panel didn’t show up?' })).toBeNull();
    expect(screen.getByRole('radiogroup', { name: 'How to enter recovery mode' })).toBeTruthy();
    expect(embers()).toEqual(['Restart into Loader']);
  });
});
