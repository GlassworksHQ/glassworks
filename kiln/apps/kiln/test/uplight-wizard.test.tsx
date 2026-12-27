// @vitest-environment jsdom
// Uplight wizard screens, device-truth checks, and Android phone landing page (#4448).
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));

import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { kilnFrame as ns120Frame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim as ns120Sim } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim as mirror11Sim } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import { AndroidLanding } from '../src/components/AndroidLanding';
import { HomeGate } from '../src/components/HomeGate';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { registry } from '../src/wizard/registry';
import { status } from '../src/wizard/routes';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { demoFrame as s1Demo, frame as s1PlusUi } from './s1-frame';

const ORIG_UA = navigator.userAgent;
const setUa = (ua: string) => {
  Object.defineProperty(navigator, 'userAgent', { configurable: true, value: ua });
};

beforeAll(() => {
  Object.defineProperty(navigator, 'usb', { configurable: true, value: {} });
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  HTMLCanvasElement.prototype.getContext = (() => null) as never;
});

const open: Session[] = [];
afterEach(() => {
  cleanup();
  for (const s of open.splice(0)) s.close();
  registry.clear();
  setUa(ORIG_UA);
  window.history.replaceState({}, '', '/');
  vi.restoreAllMocks();
});

async function show(which: Demo, demo = s1Demo, frame = s1PlusUi, base = '/aqara-s1-plus') {
  const s = demoSession(demo, which);
  open.push(s);
  render(<Wizard session={s} frame={frame} base={base} />);
  await act(() => enterDemo(s, demo, which));
  return s;
}

describe('Uplight wizard Connect states', () => {
  it('Steps: keeps one quiet inline browser line, lit lamp, and S1 reset-button warning', async () => {
    await show('connect');
    expect(document.querySelector('.ask')).toBeNull();
    expect(document.body.textContent).toContain('Your browser will ask which device. Pick USB Device (1f3a:efe8).');
    expect(document.body.textContent).toContain('Not the reset button on the case.');
    expect(document.querySelectorAll('.uplight-lamp')).toHaveLength(1);
    expect(document.querySelector('.uplight-lamp.off')).toBeNull();
    // Collapsed rail button carries localized accessible name with Steps and current step.
    const stepsTrigger = screen.getByRole('button', { name: 'Steps: Step 2 of 5, Connect' });
    expect(stepsTrigger).toBeTruthy();
  });

  it('Waiting: keeps frame safety notice, Undo erase warning, pinout, and device-specific guidance', async () => {
    // S1 Plus waiting keeps batch note and button guidance
    await show('connect-waiting');
    expect(screen.getByRole('heading', { name: 'Pick the panel in the browser’s list' })).toBeTruthy();
    expect(document.body.textContent).toContain('Kiln may not be able to flash batch 2023-W16');
    expect(document.querySelector('.ask-row')?.textContent).toContain('USB Device (1f3a:efe8)');
    expect((screen.getByRole('button', { name: 'Waiting for browser…' }) as HTMLButtonElement).disabled).toBe(true);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(0);
    expect(document.querySelector('.guide-controls')).toBeNull();
    cleanup();

    // NSPanel Pro 120 waiting keeps mains disconnection warning and bridge wording (never "Hold the button")
    await show('connect-waiting', { frame: ns120Frame, sim: ns120Sim }, ns120Frame, '/sonoff-nspanel-pro-120');
    expect(document.body.textContent).toContain('Keep mains power disconnected');
    expect(document.body.textContent).toContain('recovery pads bridged');
    expect(document.body.textContent).not.toMatch(/Hold the recovery button/i);
    cleanup();

    // Mirror 1.1 waiting keeps 1.8 V UART warning and power-on guidance
    await show('connect-waiting', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('1.8 V UART ONLY');
    expect(document.body.textContent).toContain('switch on the mirror so Kiln catches U-Boot');
    expect(document.body.textContent).not.toMatch(/Hold the recovery button/i);
    cleanup();

    // X2i resistor waiting keeps pinhole G warning and 240 kΩ pinout card
    const x2i = await show('connect', { frame: x2iFrame, sim: x2iSim }, x2iFrame, '/shelly-wall-display-x2i');
    fireEvent.click(screen.getByRole('radio', { name: /240 kΩ resistor/i }));
    await act(async () => { x2i.store.dispatch({ type: 'busy', busy: 'connect' }); });
    expect(document.body.textContent).toContain('do not use pinhole G');
    expect(document.querySelector('.pinout-card')).not.toBeNull();
    cleanup();

    // Undo factory waiting preserves explicit erase warning
    const undo = await show('undo-connect');
    await act(async () => { undo.store.dispatch({ type: 'busy', busy: 'connect' }); });
    expect(document.body.textContent).toContain('restore your backup and erase the panel');
  });

  it('X2i resets checklist ticks when switching between USB and resistor recovery methods', async () => {
    await show('connect', { frame: x2iFrame, sim: x2iSim }, x2iFrame, '/shelly-wall-display-x2i');
    const firstStep = screen.getByRole('button', { name: 'Step 1' });
    fireEvent.click(firstStep);
    expect(firstStep.getAttribute('aria-pressed')).toBe('true');

    fireEvent.click(screen.getByRole('radio', { name: /240 kΩ resistor/i }));
    const resistorStep1 = screen.getByRole('button', { name: 'Step 1' });
    expect(resistorStep1.getAttribute('aria-pressed')).toBe('false');
  });

  it('Checking vs Found: never claims Found or copying before chip check finishes, and keeps Mirror 1.1 power-on + TechLog', async () => {
    // Before chip check finishes (overall = 0.005) on Mirror 1.1
    const m = await show('connect', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    await act(async () => {
      m.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
      m.store.dispatch({ type: 'progress', p: { overall: 0.005, phase: 'boot', phasePct: 0, title: 'Checking the panel', sub: 'Reading its chip over USB' } });
    });
    expect(screen.getByRole('heading', { name: 'Checking your panel.' })).toBeTruthy();
    expect(document.body.textContent).not.toMatch(/Found your/i);
    expect(document.body.textContent).not.toMatch(/copying/i);
    expect(document.body.textContent).toContain('Switch on the mirror now');
    expect(screen.getByRole('button', { name: 'Technical log' })).toBeTruthy();
    cleanup();

    // After chip check passes (overall = 0.01) on S1 Plus
    await show('connect-found');
    expect(screen.getByRole('heading', { name: 'Found your S1 Plus.' })).toBeTruthy();
    expect(screen.getByText('Nothing is written yet.')).toBeTruthy();
    expect(screen.getByRole('status').textContent).toContain('Start the installer in its memory');
    expect(document.body.textContent).not.toMatch(/copying/i);
    expect(document.body.textContent).toContain('Your browser will ask once more when the installer starts.');
    expect(screen.getByRole('button', { name: 'Technical log' })).toBeTruthy();
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(document.querySelector('header nav [aria-current="step"]')?.textContent).toBe('Connect');
  });

  it('Nothing found vs USB refusals: separates cancel, denied, and claimed; OS-honest guidance and matching live announcement', async () => {
    // Windows cancelled picker
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0');
    await show('error-no-recovery');
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(screen.getByText('Nothing was written. Your panel still has its original software.')).toBeTruthy();
    expect(document.querySelector('main .note.ok')).toBeNull();
    expect(screen.getAllByRole('link', { name: 'Setup guide' })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Choose another device' }).getAttribute('href')).toBe('/');
    expect([...document.querySelectorAll('.btn.ember')].map((b) => b.textContent)).toEqual(['Try again']);
    cleanup();

    // macOS cancelled picker: no Windows/Linux driver guide link, and live region matches visible guidance
    setUa('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/131.0');
    await show('error-no-recovery');
    expect(screen.queryByRole('link', { name: 'Setup guide' })).toBeNull();
    expect(document.body.textContent).toContain('directly on your Mac');
    const liveMac = document.querySelector('[aria-live="polite"]')?.textContent ?? '';
    expect(liveMac).toContain('directly on your Mac');
    expect(liveMac).not.toMatch(/Windows|Linux/);
    cleanup();

    // NSPanel Pro 120 cancelled picker says pads bridged (never 2 seconds)
    await show('error-no-recovery', { frame: ns120Frame, sim: ns120Sim }, ns120Frame, '/sonoff-nspanel-pro-120');
    expect(document.body.textContent).toContain('recovery pads bridged');
    expect(document.body.textContent).not.toContain('2 seconds');
    cleanup();

    // USB access denied keeps f.fix and "The install stopped" eyebrow
    setUa('Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0');
    const denied = await show('connect');
    await act(async () => {
      denied.store.dispatch({
        type: 'fail',
        failure: explain(new DOMException("Failed to execute 'open' on 'USBDevice': Access denied.", 'SecurityError'), 1, 'none'),
      });
    });
    expect(document.body.textContent).toContain('The install stopped');
    expect(document.body.textContent).not.toContain('Nothing was picked');
    expect(document.body.textContent).toContain('Complete the one-time USB driver setup below');
    cleanup();

    // Claimed USB interface keeps adb kill-server advice
    const claimed = await show('connect');
    await act(async () => {
      claimed.store.dispatch({
        type: 'fail',
        failure: explain(new DOMException("Failed to execute 'claimInterface' on 'USBDevice': Unable to claim interface.", 'NetworkError'), 1, 'none'),
      });
    });
    expect(document.body.textContent).toContain('The install stopped');
    expect(document.body.textContent).toContain('adb kill-server');
  });

  it('Wrong device: renders real device geometry, Escape dismisses, Switch targets /set-up when installed, and Choose another device stays resumable', async () => {
    const s = await show('connect');
    registry.set({ base: '/aqara-s1-plus', name: s1PlusUi.name, session: s });
    await act(async () => {
      s.store.dispatch({ type: 'go', screen: 'setup', flow: 'install' });
      s.store.dispatch({ type: 'setup', setup: { phase: 'waiting', note: 'Connecting to the panel' } });
      s.store.dispatch({
        type: 'wrong-frame',
        detected: { id: 'shelly-wall-display-xl', name: 'Shelly Wall Display XL', route: '/shelly-wall-display-xl', hasGlassworks: true },
      });
    });
    expect(screen.getByRole('heading', { name: 'This is the Shelly Wall Display XL.' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Switch to Shelly Wall Display XL' }).getAttribute('href')).toBe('/shelly-wall-display-xl/set-up');
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();

    // Clicking "Choose another device" dismisses to paused error state rather than closing the session as 'running'
    fireEvent.click(screen.getByRole('link', { name: 'Choose another device' }));
    expect(s.store.state.wrongFrame).toBeUndefined();
    expect(status(s.store.state)).not.toBe('running');
    // Returning to the original frame and retrying connects cleanly on the live session
    await act(async () => { await s.route('wifi'); });
    expect(s.store.state.screen).toBe('setup');
    expect(s.store.state.setup.phase).toBe('wifi');

    // Escape key dismisses wrong-device screen as well
    await act(async () => {
      s.store.dispatch({
        type: 'wrong-frame',
        detected: { id: 'shelly-wall-display-xl', name: 'Shelly Wall Display XL', route: '/shelly-wall-display-xl', hasGlassworks: false },
      });
    });
    expect(screen.getByRole('link', { name: 'Switch to Shelly Wall Display XL' }).getAttribute('href')).toBe('/shelly-wall-display-xl');
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(s.store.state.wrongFrame).toBeUndefined();
  });
});

describe('Uplight wizard Firing, Backup truth, Wi-Fi preview, Undo & Done', () => {
  it('shows "Your original" only when a confirmed unpatched non-checkpoint backup exists', async () => {
    // Mid-install without saved backup (demo 'install' has no backup dispatched) -> no "Your original"
    const s = await show('install');
    const stageText = () => document.querySelector('aside')?.textContent ?? '';
    expect(stageText()).not.toContain('Your original');

    // Checkpoint backup -> still NOT "Your original"
    await act(async () => {
      s.store.dispatch({ type: 'backup', backup: { id: 'cp-1', created: '', checkpoint: true, bootWasPatched: false, files: [{ part: 'uboot', size: 1024, sha256: 'a' }] } });
    });
    expect(stageText()).not.toContain('Your original');
    expect(document.body.textContent).not.toContain('cp-1.zip');

    // Already-patched backup -> NOT "Your original"
    await act(async () => {
      s.store.dispatch({ type: 'backup', backup: { id: 'patched-1', created: '', bootWasPatched: true, files: [{ part: 'boot', size: 1024, sha256: 'b' }] } });
    });
    expect(stageText()).not.toContain('Your original');

    // Confirmed full unpatched original backup -> shows "Your original"
    await act(async () => {
      s.store.dispatch({ type: 'backup', backup: { id: 'orig-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1024, sha256: 'c' }] } });
    });
    expect(stageText()).toContain('Your original');
  });

  it('Wi-Fi stage subtitle appears only once connected, never while joining or after failure', async () => {
    const s = await show('wifi-new');
    await act(async () => {
      s.store.dispatch({
        type: 'setup',
        setup: {
          phase: 'wifi',
          on: { ip: '192.0.2.50', ssid: 'Old Net' },
          status: '',
          networks: [{ ssid: 'New Net', rssi: -50, secure: true }],
          joining: { ssid: 'New Net', step: 'join' },
        },
      });
    });
    expect(document.body.textContent).not.toContain('Connected to New Net');
    expect(document.body.textContent).not.toContain('Connected to Old Net');

    await act(async () => {
      s.store.dispatch({
        type: 'setup',
        setup: {
          phase: 'wifi',
          on: { ip: '192.0.2.50', ssid: 'Old Net' },
          status: '',
          networks: [{ ssid: 'New Net', rssi: -50, secure: true }],
          joining: { ssid: 'New Net', step: 'err', error: 'Wrong password' },
        },
      });
    });
    expect(document.body.textContent).not.toContain('Connected to New Net');

    await act(async () => {
      s.store.dispatch({
        type: 'setup',
        setup: {
          phase: 'wifi',
          on: { ip: '192.0.2.50', ssid: 'Old Net' },
          status: '',
          networks: [{ ssid: 'New Net', rssi: -50, secure: true }],
          joining: { ssid: 'New Net', step: 'ok' },
        },
      });
    });
    expect(document.body.textContent).toContain('Connected to New Net');
  });

  it('Undo Firing keeps keep-plugged-in warning and shows calculated remaining time', async () => {
    await show('restore');
    expect(document.body.textContent).toContain('Keep the panel plugged in and leave this tab open.');
    expect(document.body.textContent).toContain('under a minute');
  });

  it('Done uses real apostrophe and cools the Uplight lamp to sky-violet', async () => {
    await show('done');
    expect(screen.getByRole('heading', { name: 'You’re all set' })).toBeTruthy();
    expect(document.querySelector('.uplight-lamp.cool')).not.toBeNull();
  });
});

describe('On Android phone landing page', () => {
  it('detects 32-bit ABI, treats missing assets as unavailable, and gives honest post-download actions', async () => {
    setUa('Mozilla/5.0 (Linux; Android 11; armv7l) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36');
    const browse = vi.fn();
    render(
      <AndroidLanding
        onBrowseAll={browse}
        load={async () => ({
          state: 'out',
          tag: 'v1.0.0',
          version: '1.0.0',
          assets: ['glassworks-arm64-v8a-1.0.0.apk', 'glassworks-armeabi-v7a-1.0.0.apk'],
        })}
      />,
    );
    const getLink = await screen.findByRole('link', { name: 'Get Glassworks' });
    await waitFor(() => {
      expect(getLink.getAttribute('download')).toBe('glassworks-armeabi-v7a-1.0.0.apk');
    });
    fireEvent.click(getLink);
    expect(screen.getByRole('link', { name: 'Continue setup steps' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Download again' }).getAttribute('download')).toBe('glassworks-armeabi-v7a-1.0.0.apk');
    cleanup();

    // Missing release or missing asset never fakes a download
    render(<AndroidLanding onBrowseAll={browse} load={async () => ({ state: 'none' })} />);
    expect(await screen.findByRole('alert')).toBeTruthy();
    expect(screen.getByText('Build unavailable')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Check again' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
  });

  it('surfaces active running installation banner first on Android landing page', async () => {
    const s = demoSession(s1Demo, 'install');
    open.push(s);
    await act(() => enterDemo(s, s1Demo, 'install'));
    registry.set({ base: '/aqara-s1-plus', name: s1PlusUi.name, session: s });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={async () => ({ state: 'out', tag: 'v1.0.0', version: '1.0.0', assets: ['glassworks-arm64-v8a-1.0.0.apk'] })}
      />,
    );
    expect(screen.getByRole('link', { name: 'Return to install' }).getAttribute('href')).toBe('/aqara-s1-plus/install');
  });

  it('ignores AbortError on native share cancel without writing clipboard, and moves focus on Browse all devices', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    Object.defineProperty(navigator, 'share', {
      configurable: true,
      value: vi.fn().mockRejectedValue(new DOMException('Share canceled', 'AbortError')),
    });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={async () => ({ state: 'out', tag: 'v1.0.0', version: '1.0.0', assets: ['glassworks-arm64-v8a-1.0.0.apk'] })}
      />,
    );
    fireEvent.click(screen.getByRole('button', { name: 'Send the link to my computer' }));
    await act(async () => { await Promise.resolve(); });
    expect(writeText).not.toHaveBeenCalled();
    cleanup();

    // HomeGate moves focus to Picker's h1#pick after clicking Browse all devices
    setUa('Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36');
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ release: null }), { status: 200 }));
    render(<HomeGate />);
    const browseBtn = await screen.findByRole('button', { name: 'Browse all devices' });
    fireEvent.click(browseBtn);
    await waitFor(() => {
      expect(document.activeElement?.id).toBe('pick');
    });
  });
});
