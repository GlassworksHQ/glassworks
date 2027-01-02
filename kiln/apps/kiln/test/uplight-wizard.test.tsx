// @vitest-environment jsdom
// Uplight wizard screens, device-truth checks, and Android phone landing page (#4448).
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { BrowserFacts } from '@glassworks/kiln-core';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn() }) }));

import { kilnFrame as mirror11Frame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { kilnSim as mirror11Sim } from '@glassworks/lululemon-mirror-1.1-installer/sim';
import { kilnFrame as x2iFrame } from '@glassworks/shelly-wall-display-x2i-installer/kiln';
import { kilnSim as x2iSim } from '@glassworks/shelly-wall-display-x2i-installer/sim';
import { kilnFrame as xlFrame } from '@glassworks/shelly-wall-display-xl-installer/kiln';
import { kilnSim as xlSim } from '@glassworks/shelly-wall-display-xl-installer/sim';
import { kilnFrame as ns120Frame } from '@glassworks/sonoff-nspanel-pro-120-installer/kiln';
import { kilnSim as ns120Sim } from '@glassworks/sonoff-nspanel-pro-120-installer/sim';
import { BROWSERS } from '../../../../frames/generic-android/installer/test/browsers';
import { AndroidLanding } from '../src/components/AndroidLanding';
import { HomeGate } from '../src/components/HomeGate';
import { Foot, NavContext } from '../src/components/Nav';
import { kilnText } from '../src/i18n/kiln';
import { demoSession, enterDemo, type Demo } from '../src/wizard/demo';
import { explain } from '../src/wizard/explain';
import { failureLog, registry } from '../src/wizard/registry';
import { status } from '../src/wizard/routes';
import type { Session } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';
import { ImageFlow } from '../src/device/DevicePage';
import { imageDemo } from '../src/device/imageDemo';
import { handTo, mirrorEntry } from './mirror-frame';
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
    expect(document.body.textContent).toContain('Your browser will ask which device to use. Pick USB Device (1f3a:efe8).');
    expect(document.body.textContent).toContain('Not the reset button on the case.');
    expect(document.querySelectorAll('.uplight-lamp')).toHaveLength(1);
    expect(document.querySelector('.uplight-lamp.off')).toBeNull();
    const stepsTrigger = screen.getByRole('button', { name: 'Steps: Step 2 of 5, Connect' });
    expect(stepsTrigger).toBeTruthy();
  });

  it('Waiting: keeps frame safety notice, timed removal steps, serial wording, pinout, and Undo erase warning', async () => {
    // S1 Plus waiting keeps batch note and button guidance
    await show('connect-waiting');
    expect(screen.getByRole('heading', { name: 'Pick your panel in the browser list' })).toBeTruthy();
    expect(document.body.textContent).toContain('Kiln may not work with some Chinese S1 Plus panels');
    expect(document.querySelector('.ask-row')?.textContent).toContain('USB Device (1f3a:efe8)');
    expect((screen.getByRole('button', { name: 'Waiting for browser…' }) as HTMLButtonElement).disabled).toBe(true);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(0);
    expect(document.querySelector('.guide-controls')).toBeNull();
    cleanup();

    // NSPanel Pro 120 waiting keeps mains warning, bridge wording, and 3-5 seconds removal step
    await show('connect-waiting', { frame: ns120Frame, sim: ns120Sim }, ns120Frame, '/sonoff-nspanel-pro-120');
    expect(document.body.textContent).toContain('Keep mains power disconnected');
    expect(document.body.textContent).toContain('recovery pads bridged');
    expect(document.body.textContent).toMatch(/3[–-]5 seconds/);
    expect(document.body.textContent).not.toMatch(/Hold the recovery button/i);
    cleanup();

    // Mirror 1.1 waiting uses serial port heading/lede, 1.8 V UART warning, and power-on guidance
    await show('connect-waiting', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.getByRole('heading', { name: 'Pick the USB adapter in your browser list' })).toBeTruthy();
    expect(document.body.textContent).toContain('USB-TTL adapter');
    expect(document.body.textContent).not.toContain('USB device list');
    expect(document.body.textContent).toContain('Use 1.8 V UART only');
    expect(document.body.textContent).toContain('turn the Mirror on so Kiln catches it as it starts');
    expect(document.body.textContent).not.toMatch(/Hold the recovery button/i);
    cleanup();

    // X2i resistor waiting keeps pinhole G warning, 220 kΩ pinout card, and ~2 seconds removal step
    const x2i = await show('connect', { frame: x2iFrame, sim: x2iSim }, x2iFrame, '/shelly-wall-display-x2i');
    fireEvent.click(screen.getByRole('radio', { name: /220 kΩ resistor/i }));
    await act(async () => { x2i.store.dispatch({ type: 'busy', busy: 'connect' }); });
    expect(document.body.textContent).toContain('do not use pinhole G');
    expect(document.body.textContent).toContain('Wait ~2 seconds, then remove the resistor');
    expect(document.querySelector('.pinout-card')).not.toBeNull();
    cleanup();

    // Undo factory waiting preserves explicit erase warning
    const undo = await show('undo-connect');
    await act(async () => { undo.store.dispatch({ type: 'busy', busy: 'connect' }); });
    expect(document.body.textContent).toContain('restores your backup and erases your panel to factory settings');
  });

  it('X2i resets checklist ticks when switching between USB and resistor recovery methods', async () => {
    await show('connect', { frame: x2iFrame, sim: x2iSim }, x2iFrame, '/shelly-wall-display-x2i');
    const firstStep = screen.getByRole('button', { name: 'Step 1' });
    fireEvent.click(firstStep);
    expect(firstStep.getAttribute('aria-pressed')).toBe('true');

    fireEvent.click(screen.getByRole('radio', { name: /220 kΩ resistor/i }));
    const resistorStep1 = screen.getByRole('button', { name: 'Step 1' });
    expect(resistorStep1.getAttribute('aria-pressed')).toBe('false');
  });

  it('Checking vs Found: shares identification across install, retries, Undo, shared chips, and Mirror power-on', async () => {
    // Mirror 1.1 before chip check (overall = 0.005) on install
    const m = await show('connect', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    await act(async () => {
      m.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
      m.store.dispatch({ type: 'progress', p: { overall: 0.005, phase: 'boot', phasePct: 0, title: 'Checking the panel', sub: 'Reading its chip over USB' } });
    });
    expect(screen.getByRole('heading', { name: 'Checking your panel' })).toBeTruthy();
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('Checking your panel');
    expect(document.body.textContent).not.toMatch(/Found your/i);
    expect(document.body.textContent).not.toMatch(/copying/i);
    expect(screen.getByRole('button', { name: 'Technical log' })).toBeTruthy();
    // at the serial console Kiln waits for the person, and the page says so in its heading; once it's caught, no more of that
    expect(document.body.textContent).not.toContain('Turn the Mirror on now');
    await act(async () => { m.store.dispatch({ type: 'heard', heard: 'nothing' }); });
    expect(screen.getByRole('heading', { name: 'Turn the Mirror on now' })).toBeTruthy();
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toMatch(/^Turn the Mirror on now\. If it's already on, switch it off/);
    await act(async () => { m.store.dispatch({ type: 'heard', heard: undefined }); });
    expect(screen.getByRole('heading', { name: 'Checking your panel' })).toBeTruthy();
    cleanup();

    // Mirror 1.1 retry with recorded prior change (bypasses Found handoff -> regular Firing) STILL shows power-on note
    const mRetry = await show('connect', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    await act(async () => {
      mRetry.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
      mRetry.store.dispatch({ type: 'changed', by: 'written' });
      mRetry.store.dispatch({ type: 'progress', p: { overall: 0.005, phase: 'boot', phasePct: 0, title: 'Catching U-Boot', sub: 'Waiting for UART prompt' } });
      mRetry.store.dispatch({ type: 'heard', heard: 'nothing' });
    });
    expect(document.body.textContent).not.toContain('Nothing written yet');
    expect(document.body.textContent).toContain('Turn the Mirror on now');
    expect(document.body.textContent).not.toContain('Kiln handles the rest');
    cleanup();

    // Mirror 1.1 Undo at 0.005 announces "Checking your panel." and shows power-on note (not "Found your")
    const mUndo = await show('undo-connect', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    await act(async () => {
      mUndo.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      mUndo.store.dispatch({ type: 'progress', p: { overall: 0.005, phase: 'boot', phasePct: 0, title: 'Catching U-Boot', sub: '' } });
    });
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('Checking your panel');
    await act(async () => { mUndo.store.dispatch({ type: 'heard', heard: 'nothing' }); });
    expect(document.body.textContent).toContain('Turn the Mirror on now');
    expect(document.body.textContent).not.toContain('Checking every part');
    cleanup();

    // Shared loader ID (X2i, 2207:330d) at 0.01 says neutral "Your panel is connected" rather than claiming the exact model
    const x2iFound = await show('connect', { frame: x2iFrame, sim: x2iSim }, x2iFrame, '/shelly-wall-display-x2i');
    await act(async () => {
      x2iFound.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
      x2iFound.store.dispatch({ type: 'progress', p: { overall: 0.01, phase: 'boot', phasePct: 1, title: 'Starting temporary installer', sub: '' } });
    });
    expect(screen.getByRole('heading', { name: 'Your panel is connected' })).toBeTruthy();
    expect(document.body.textContent).not.toContain('Found your Wall Display X2i');
    cleanup();

    // Unique loader ID (S1 Plus, 1f3a:efe8) at 0.01 says "Found your S1 Plus" and "may ask once more"
    await show('connect-found');
    expect(screen.getByRole('heading', { name: 'Found your S1 Plus' })).toBeTruthy();
    expect(screen.getByText('Nothing is written yet.')).toBeTruthy();
    expect(screen.getByRole('status').textContent).toContain('Start the temporary installer in memory');
    expect(document.body.textContent).not.toMatch(/copying/i);
    expect(document.body.textContent).toContain('Your browser may ask once more when the installer starts.');
    expect(screen.getByRole('button', { name: 'Technical log' })).toBeTruthy();
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(document.querySelector('header nav [aria-current="step"]')?.textContent).toBe('Connect');
  });

  it('Nothing found vs USB refusals: respects tx(f.happened), UART drivers, unknown OS, and empty SecurityError', async () => {
    // Windows cancelled picker uses tx(f.happened) ("Nothing was written.") and never claims "original software"
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0');
    await show('error-no-recovery');
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();
    expect(document.querySelector('.guide-controls')).toBeNull();
    expect(screen.getByText('Don\'t worry, nothing was written to your panel.')).toBeTruthy();
    expect(document.body.textContent).not.toContain('original software');
    expect(document.querySelector('main .note.ok')).toBeNull();
    expect(screen.getAllByRole('link', { name: 'Setup guide' })).toHaveLength(1);
    expect(screen.getByRole('link', { name: 'Choose another device' }).getAttribute('href')).toBe('/');
    expect([...document.querySelectorAll('.btn.ember')].map((b) => b.textContent)).toEqual(['Try again']);
    cleanup();

    // Cancelled picker with changed: 'unknown' displays & announces the qualified unknown-history warning
    const unknownHist = await show('connect');
    await act(async () => {
      unknownHist.store.dispatch({
        type: 'fail',
        failure: explain(new DOMException('No device selected.', 'NotFoundError'), 1, 'none', false, 'unknown'),
      });
    });
    expect(document.body.textContent).toContain('Kiln can\'t tell whether an earlier try in this browser tab changed your panel.');
    expect(document.body.textContent).not.toContain('original software');
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toContain('Kiln can\'t tell whether an earlier try in this browser tab changed your panel.');
    cleanup();

    // Mirror 1.1 cancelled picker on Windows shows frame.drivers.win (USB download gadget when Fastboot connects), never generic Zadig for USB-TTL
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0');
    await show('error-no-recovery', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('1.8 V USB-TTL adapter');
    expect(document.body.textContent).toContain('USB download gadget');
    expect(document.body.textContent).not.toContain('Windows may need the WinUSB driver once');
    cleanup();

    // Mirror 1.1 cancelled picker on Linux keeps dialout/plugdev group guidance
    setUa('Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0');
    await show('error-no-recovery', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('dialout and plugdev');
    cleanup();

    // Android / unknown OS gets neutral guidance, never Mac instructions
    setUa('Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/131.0 Mobile Safari/537.36');
    await show('error-no-recovery');
    expect(document.body.textContent).toContain('straight on this computer');
    expect(document.body.textContent).not.toContain('on your Mac');
    cleanup();

    // macOS cancelled picker: no Windows/Linux driver guide link, and live region matches visible guidance
    setUa('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/131.0');
    await show('error-no-recovery');
    expect(screen.queryByRole('link', { name: 'Setup guide' })).toBeNull();
    expect(document.body.textContent).toContain('straight on your Mac');
    const liveMac = document.querySelector('[aria-live="polite"]')?.textContent ?? '';
    expect(liveMac).toContain('straight on your Mac');
    expect(liveMac).not.toMatch(/Windows|Linux/);
    cleanup();

    // NSPanel Pro 120 cancelled picker says pads bridged (never 2 seconds)
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0');
    await show('error-no-recovery', { frame: ns120Frame, sim: ns120Sim }, ns120Frame, '/sonoff-nspanel-pro-120');
    expect(document.body.textContent).toContain('recovery pads bridged');
    expect(document.body.textContent).not.toContain('2 seconds');
    cleanup();

    // Mirror 1.1 Windows SecurityError uses serial advice in fix and More help, with no WinUSB driver note
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0');
    await show('error-denied', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('serial monitor');
    expect(document.body.textContent).not.toContain('One-time USB setup on Windows');
    expect(document.body.textContent).not.toContain('USB download gadget');
    fireEvent.click(screen.getByRole('button', { name: 'More help' }));
    expect(document.body.textContent).toContain('Serial port busy or blocked?');
    expect(document.body.textContent).toContain('do not install WinUSB');
    cleanup();

    // macOS SecurityError after an earlier write preserves recovery guidance in Failure and live announcement
    setUa('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/131.0');
    await show('error-denied-written');
    expect(document.body.textContent).toContain('earlier try did');
    expect(document.body.textContent).toContain('Put your panel back in recovery mode and use Undo');
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toContain('Put your panel back in recovery mode and use Undo');
    cleanup();

    // Empty-message SecurityError is NEVER misclassified as Nothing was picked
    const emptySec = await show('connect');
    await act(async () => {
      emptySec.store.dispatch({
        type: 'fail',
        failure: explain(new DOMException('', 'SecurityError'), 1, 'none'),
      });
    });
    expect(document.body.textContent).toContain('The install stopped');
    expect(document.body.textContent).not.toContain('Nothing was picked');
    // On macOS where no driver card is shown below, access-denied copy never points "below"
    expect(document.body.textContent).not.toContain('setup below');
    cleanup();

    // USB access denied on Linux (where driver card IS shown below) keeps f.fix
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
    expect(document.body.textContent).toContain('Follow the one-time USB setup below');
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

  it('Wrong device: Escape closes an open dialog first, then a second Escape dismisses Wrong device', async () => {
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
    expect(screen.getByRole('heading', { name: 'This is the Shelly Wall Display XL' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Switch to Shelly Wall Display XL' }).getAttribute('href')).toBe('/shelly-wall-display-xl/set-up');
    expect(document.querySelector('.uplight-lamp.off')).not.toBeNull();

    // Open Steps dialog over Wrong device: first Escape closes dialog while Wrong device stays open
    fireEvent.click(screen.getByRole('button', { name: /^Steps:/ }));
    expect(await screen.findByRole('dialog')).toBeTruthy();
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(s.store.state.wrongFrame).toBeDefined();

    // Second Escape dismisses Wrong device
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(s.store.state.wrongFrame).toBeUndefined();

    // Re-trigger Wrong device and verify "Choose another device" leaves session paused & resumable
    await act(async () => {
      s.store.dispatch({
        type: 'wrong-frame',
        detected: { id: 'shelly-wall-display-xl', name: 'Shelly Wall Display XL', route: '/shelly-wall-display-xl', hasGlassworks: false },
      });
    });
    expect(screen.getByRole('link', { name: 'Switch to Shelly Wall Display XL' }).getAttribute('href')).toBe('/shelly-wall-display-xl');
    fireEvent.click(screen.getByRole('link', { name: 'Choose another device' }));
    expect(s.store.state.wrongFrame).toBeUndefined();
    expect(status(s.store.state)).not.toBe('running');
    await act(async () => { await s.route('wifi'); });
    expect(s.store.state.screen).toBe('setup');
    expect(s.store.state.setup.phase).toBe('wifi');
  });
});

describe('Uplight wizard Firing, Backup truth, Wi-Fi preview, Undo & Done', () => {
  it('Firing displays percentage, elapsed time, remaining time, and honest XL loader-write safety copy', async () => {
    await show('install');
    expect(document.body.textContent).toContain('68%');
    expect(document.body.textContent).toMatch(/\d+:\d+ elapsed/);
    expect(document.body.textContent).toMatch(/under a minute left|~\d+ min left/);
    expect(document.querySelector('aside')?.textContent).toContain('Your original');
    cleanup();

    // Mid-backup before backup completes -> no "Your original", and no "Your backup is saved"
    const backingUp = await show('connect');
    await act(async () => {
      backingUp.store.dispatch({ type: 'start', flow: 'install', now: Date.now() });
      backingUp.store.dispatch({ type: 'progress', p: { overall: 0.2, phase: 'backup', phasePct: 0.4, title: 'Backing up', sub: '' } });
    });
    const stageText = () => document.querySelector('aside')?.textContent ?? '';
    expect(stageText()).not.toContain('Your original');
    expect(document.body.textContent).not.toContain('Your backup is saved');

    // Checkpoint backup -> still NOT "Your original"
    await act(async () => {
      backingUp.store.dispatch({ type: 'backup', backup: { id: 'cp-1', created: '', checkpoint: true, bootWasPatched: false, files: [{ part: 'uboot', size: 1024, sha256: 'a' }] } });
    });
    expect(stageText()).not.toContain('Your original');
    expect(document.body.textContent).not.toContain('cp-1.zip');

    // Already-patched backup -> NOT "Your original"
    await act(async () => {
      backingUp.store.dispatch({ type: 'backup', backup: { id: 'patched-1', created: '', bootWasPatched: true, files: [{ part: 'boot', size: 1024, sha256: 'b' }] } });
    });
    expect(stageText()).not.toContain('Your original');

    // Confirmed full unpatched original backup -> shows "Your original"
    await act(async () => {
      backingUp.store.dispatch({ type: 'backup', backup: { id: 'orig-1', created: '', bootWasPatched: false, files: [{ part: 'boot', size: 1024, sha256: 'c' }] } });
    });
    expect(stageText()).toContain('Your original');
    cleanup();

    // XL temporary loader write (overall = 0.02, phase = 'flash', with checkpoint in recipe, #5179):
    // must mention the startup software checkpoint and never claim full backup is saved
    await show('install-loader', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    expect(document.body.textContent).toContain("First, Kiln saves and checks a copy of your panel's startup software. Your full backup comes next");
    expect(document.body.textContent).not.toContain('Your backup is saved');
    cleanup();

    // XL at 7% (temporary loader written, first backup partition reading):
    // loader-aware safety line and live announcement never claim "Backed up and verified" or "before it writes anything"
    await show('install-backup', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    expect(document.body.textContent).toContain("Kiln saved and checked a copy of your startup software. Now it's saving your full backup");
    expect(document.body.textContent).not.toContain('before writing anything');
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('Saving and checking your backup.');
    cleanup();

    // XL failure at 7% (after loader write, before full backup): leads with Try again and says no full backup yet
    await show('error-loader', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    expect([...document.querySelectorAll('.btn.ember')].map((b) => b.textContent)).toEqual(['Try again']);
    expect(document.body.textContent).toContain('No full backup was saved yet');
    fireEvent.click(screen.getByRole('button', { name: 'More help' }));
    expect(document.body.textContent).toContain('No full backup from this try yet.');
    cleanup();

    // Mirror 1.1 restores boot_b/uboot_env rather than boot -> stage says "Your backup", and BackupDownload never says "original" on Installing, Done, or Failure
    const m = await show('install', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    await act(async () => {
      m.store.dispatch({ type: 'backup', backup: { id: 'mirror-1', created: '', bootWasPatched: false, files: [{ part: 'boot_b', size: 1024, sha256: 'm' }] } });
    });
    const mirrorStage = document.querySelector('aside')?.textContent ?? '';
    expect(mirrorStage).toContain('Your backup');
    expect(mirrorStage).not.toContain('Your original');
    expect(document.body.textContent).toContain('Your backup is saved.');
    expect(document.body.textContent).not.toContain('Your original software is backed up');
    cleanup();

    await show('done', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('You need it to go back to the earlier software.');
    expect(document.body.textContent).not.toMatch(/original software/i);
    cleanup();

    await show('error-written', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('Your backup is saved.');
    expect(document.body.textContent).not.toMatch(/Original software, backed up|Your original software is backed up/i);
  });

  it('Undo with refused backup shows no copy beside the stack: there is one, but it can’t be used', async () => {
    await show('undo-refused');
    const stageText = document.querySelector('aside')?.textContent ?? '';
    expect(stageText).not.toContain('No copy yet');
    expect(stageText).not.toContain('Your original');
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

  it('Undo Firing keeps keep-plugged-in warning, shows remaining time, and shows Checking every part only while verifying', async () => {
    const s = await show('restore');
    expect(document.body.textContent).toContain('Keep your panel plugged in and leave this tab open.');
    expect(document.body.textContent).toContain('under a minute left');
    cleanup();

    // Starting loader (boot) or reconnect prompt never says "Checking every part"; verify phase does
    const u = await show('undo-connect');
    await act(async () => {
      u.store.dispatch({ type: 'start', flow: 'undo', now: Date.now() });
      u.store.dispatch({ type: 'progress', p: { overall: 0.03, phase: 'boot', phasePct: 0.5, title: 'Starting', sub: '' } });
    });
    expect(document.body.textContent).not.toContain('Checking every part');
    await act(async () => {
      u.store.dispatch({ type: 'progress', p: { overall: 0.7, phase: 'verify', phasePct: 0.5, title: 'Verifying', sub: '' } });
    });
    expect(document.body.textContent).toContain('Checking every part');
    await act(async () => {
      u.store.dispatch({ type: 'ask', kind: 'fastboot' });
    });
    expect(document.body.textContent).not.toContain('Checking every part');
    void s;
  });

  it('Foot puts ember first, secondary second, and Back last on Uplight (desktop and phone), while keeping legacy /setup order when uplight is false', () => {
    render(
      <NavContext.Provider value={{ uplight: true }}>
        <Foot back={{ run: () => {} }}>
          <>
            <button type="button" className="btn ghost">Restore boot only</button>
            <button type="button" className="btn ember">Connect</button>
          </>
        </Foot>
      </NavContext.Provider>,
    );
    expect([...document.querySelectorAll('.foot button')].map((b) => b.textContent)).toEqual(['Connect', 'Restore boot only', 'Back']);
    cleanup();

    render(
      <NavContext.Provider value={{ uplight: false }}>
        <Foot back={{ run: () => {} }}>
          <button type="button" className="btn ghost">Skip</button>
          <button type="button" className="btn ember">Continue</button>
        </Foot>
      </NavContext.Provider>,
    );
    expect([...document.querySelectorAll('.foot button')].map((b) => b.textContent)).toEqual(['Back', 'Skip', 'Continue']);
  });

  it('Done uses real apostrophe and cools the Uplight lamp to sky-violet', async () => {
    await show('done');
    fireEvent.click(screen.getByRole('button', { name: 'Download' })); // the one thing left
    expect(screen.getByRole('heading', { name: 'You’re all set' })).toBeTruthy();
    expect(document.querySelector('.uplight-lamp.cool')).not.toBeNull();
  });

  it('Round 6: XL Connect explains loader-first, Mirror 1.1 Connect and Install avoid "original", and Mirror 1.1 Undo denied uses serial advice', async () => {
    // XL Connect lede explains checkpoint-first (#5179) before full backup
    await show('connect', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    expect(document.body.textContent).toContain("First, Kiln saves and checks a copy of your panel's startup software. Then it saves a full backup");
    expect(document.body.textContent).not.toContain('Nothing changes yet. First, Kiln saves a backup of your panel\'s original software.');
    cleanup();

    // Mirror 1.1 Connect and Installing avoid claiming "original"
    await show('connect', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain("First, Kiln saves a backup of what’s on the Mirror now so you can go back.");
    expect(document.body.textContent).not.toContain('original software');
    cleanup();
    await show('install', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('Save a backup of your panel’s software and check it');
    expect(document.body.textContent).not.toContain('Save a backup of your original software');
    cleanup();

    // Mirror 1.1 Undo serial port refused on Windows: no WinUSB in fix, driver note, or More help tip
    setUa('Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0.0.0');
    await show('error-undo-denied', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.getByRole('group', { name: 'What to try next' }).textContent).toContain('serial monitor');
    expect(screen.getByRole('group', { name: 'What to try next' }).textContent).not.toMatch(/WinUSB|Zadig/i);
    expect(document.querySelector('.note')?.textContent ?? '').not.toMatch(/WinUSB|Zadig/i);
    fireEvent.click(screen.getByRole('button', { name: 'More help' }));
    expect(document.body.textContent).toContain('Serial port busy or blocked?');
  });

  it('Round 6: Undo BackupRefused and WipeRefused never loop back to the refused choice, and failureLog exports screen advice', async () => {
    // Unlocked Undo BackupRefused: Choose another backup (ember) + Restore by hand (ghost), no Try again
    await show('error-undo-backup-refused', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    const chooseBtn = screen.getByRole('button', { name: 'Choose another backup' });
    expect(chooseBtn.className).toContain('ember');
    // An undo says so: never the install, never the new software
    expect(document.body.textContent).toContain('The restore stopped');
    expect(document.body.textContent).toContain('Kiln may have started writing to your panel.');
    expect(document.body.textContent).not.toMatch(/The install stopped|new software/);
    // By hand: More help opens on the frame's own command, and the focus goes there
    fireEvent.click(screen.getByRole('button', { name: 'Restore by hand' }));
    await waitFor(() => { expect(document.activeElement?.textContent).toContain(xlFrame.help.undoCli); });
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    cleanup();

    // Undo BackupRefused even after appsBack: Choose another backup (ember) first + Restore by hand (ghost) second
    const appsBackSess = await show('error-undo-backup-refused', { frame: xlFrame, sim: xlSim }, xlFrame, '/shelly-wall-display-xl');
    await act(async () => {
      appsBackSess.store.dispatch({ type: 'undo', patch: { appsBack: true, ready: true } });
    });
    const chooseEmber = screen.getByRole('button', { name: 'Choose another backup' });
    expect(chooseEmber.className).toContain('ember');
    expect(screen.getByRole('button', { name: 'Restore by hand' }).className).toContain('ghost');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    cleanup();

    // Undo WipeRefused with Remove Glassworks skipped: Choose restore option leads back to Undo depth screen
    const wipeSess = await show('error-undo-wipe-refused');
    const optBtn = screen.getByRole('button', { name: 'Choose restore option' });
    expect(optBtn.className).toContain('ember');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    fireEvent.click(optBtn);
    await waitFor(() => {
      expect(wipeSess.store.state.screen).toBe('undo');
    });
    cleanup();

    // failureLog exports the screen's advice (no stale saved-backup claim after a loader-only write)
    const xlSess = demoSession({ frame: xlFrame, sim: xlSim }, 'error-loader');
    open.push(xlSess);
    registry.set({ base: '/shelly-wall-display-xl', name: xlFrame.name, session: xlSess, frame: xlFrame });
    await act(() => enterDemo(xlSess, { frame: xlFrame, sim: xlSim }, 'error-loader'));
    xlSess.retryConnection();
    const last = registry.lastFailure()!;
    const exported = failureLog(last);
    expect(exported).toContain('No full backup was saved yet');
    expect(exported).not.toContain('use Undo with your saved backup');
  });
});

describe('On Android phone landing page', () => {
  const dualRelease = async () => ({
    state: 'out' as const,
    tag: 'v1.0.0',
    version: '1.0.0',
    assets: ['glassworks-arm64-v8a-1.0.0.apk', 'glassworks-armeabi-v7a-1.0.0.apk'],
  });

  it('selects 32-bit APK for Galaxy Tab A 2016 Samsung Browser, Fire Silk, and armv7l UA-only; blocks Android 5', async () => {
    const uaOnlyArmv7: BrowserFacts = {
      userAgent: 'Mozilla/5.0 (Linux; Android 11; armv7l) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36',
      platform: '',
      maxTouchPoints: 5,
      screen: { width: 412, height: 915, dpr: 2 },
    };
    for (const fixture of [BROWSERS.GALAXY_TAB_A_2016_SAMSUNG, BROWSERS.FIRE_SILK, uaOnlyArmv7]) {
      const browse = vi.fn();
      render(
        <AndroidLanding
          onBrowseAll={browse}
          load={dualRelease}
          read={async () => fixture}
        />,
      );
      const getLink = await screen.findByRole('link', { name: 'Get Glassworks' });
      expect(getLink.getAttribute('download')).toBe('glassworks-armeabi-v7a-1.0.0.apk');
      expect(screen.getByRole('link', { name: 'Android 6 or 7?' }).getAttribute('href')).toBe('/android/tablet');
      expect(screen.getByText('Setting up a wall panel or display?')).toBeTruthy();
      expect(screen.getByRole('button', { name: 'Send the link to my computer' })).toBeTruthy();
      fireEvent.click(screen.getByRole('button', { name: 'Browse all devices' }));
      expect(browse).toHaveBeenCalledTimes(1);

      fireEvent.click(getLink);
      const cont = screen.getByRole('link', { name: 'Continue setup steps' });
      expect(cont.getAttribute('href')).toBe('/android/tablet?step=setup');
      expect(screen.getByRole('link', { name: 'Download again' }).getAttribute('download')).toBe('glassworks-armeabi-v7a-1.0.0.apk');
      expect(screen.getByLabelText('Choose Android build')).toBeTruthy();
      cleanup();
    }

    // Android 5.1 (LOLLIPOP): too old, offers no download, keeps Browse all devices reachable
    const browseOld = vi.fn();
    render(
      <AndroidLanding
        onBrowseAll={browseOld}
        load={dualRelease}
        read={async () => BROWSERS.LOLLIPOP}
      />,
    );
    expect(await screen.findByText('Glassworks needs Android 6 or newer')).toBeTruthy();
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Glassworks needs Android 6 or newer');
    expect(document.body.textContent).toContain('Android 5.1.1');
    expect(document.body.textContent).not.toContain('Get the app right here');
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
    expect(screen.queryByLabelText('Choose Android build')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Browse all devices' }));
    expect(browseOld).toHaveBeenCalledTimes(1);
  });

  it('waits for detection before enabling download and preserves manual selection against late detection', async () => {
    let resolveFacts!: (f: BrowserFacts) => void;
    const pendingFacts = new Promise<BrowserFacts>((r) => { resolveFacts = r; });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={dualRelease}
        read={() => pendingFacts}
      />,
    );
    // While detection is pending, download button is not active yet
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
    // User manually picks 64-bit before late 32-bit detection resolves
    const select = await screen.findByLabelText('Choose Android build');
    fireEvent.change(select, { target: { value: '0' } });
    await act(async () => {
      resolveFacts(BROWSERS.GALAXY_TAB_A_2016_SAMSUNG);
      await pendingFacts;
    });
    const getLink = await screen.findByRole('link', { name: 'Get Glassworks' });
    expect(getLink.getAttribute('download')).toBe('glassworks-arm64-v8a-1.0.0.apk');
    cleanup();

    // Manual pick before detection finishes never bypasses Android 5 version gate
    let resolveOld!: (f: BrowserFacts) => void;
    const pendingOld = new Promise<BrowserFacts>((r) => { resolveOld = r; });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={dualRelease}
        read={() => pendingOld}
      />,
    );
    const oldSelect = await screen.findByLabelText('Choose Android build');
    fireEvent.change(oldSelect, { target: { value: '1' } });
    // Download stays blocked while version check is still pending
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
    await act(async () => {
      resolveOld(BROWSERS.LOLLIPOP);
      await pendingOld;
    });
    expect(await screen.findByRole('heading', { level: 1, name: 'Glassworks needs Android 6 or newer' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
    expect(screen.queryByLabelText('Choose Android build')).toBeNull();
    cleanup();

    // Missing release or missing asset never fakes a download
    render(<AndroidLanding onBrowseAll={() => {}} load={async () => ({ state: 'none' })} read={async () => BROWSERS.FIRE_SILK} />);
    expect(await screen.findByRole('alert')).toBeTruthy();
    expect(screen.getByText('Not available yet')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Check again' })).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Get Glassworks' })).toBeNull();
  });

  it('surfaces active running install AND setup sessions on Android landing page', async () => {
    const running = demoSession(s1Demo, 'install');
    open.push(running);
    await act(() => enterDemo(running, s1Demo, 'install'));
    registry.set({ base: '/aqara-s1-plus', name: s1PlusUi.name, session: running });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={dualRelease}
        read={async () => BROWSERS.FIRE_SILK}
      />,
    );
    expect(screen.getByRole('link', { name: 'Return to install' }).getAttribute('href')).toBe('/aqara-s1-plus/install');
    cleanup();
    registry.clear();

    const setupSess = demoSession(s1Demo, 'wifi');
    open.push(setupSess);
    await act(() => enterDemo(setupSess, s1Demo, 'wifi'));
    registry.set({ base: '/aqara-s1-plus', name: s1PlusUi.name, session: setupSess });
    render(
      <AndroidLanding
        onBrowseAll={() => {}}
        load={dualRelease}
        read={async () => BROWSERS.FIRE_SILK}
      />,
    );
    expect(screen.getByRole('link', { name: 'Return to install' }).getAttribute('href')).toBe('/aqara-s1-plus/set-up/wifi');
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
        load={dualRelease}
        read={async () => BROWSERS.FIRE_SILK}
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

describe('Part 2a: Mirror choice and Uplight Undo & Remove screens', () => {
  it('Mirror choice uses Uplight stage, switches Your original <-> Not kept plate, and keeps the no-way-back warning visible', async () => {
    const out = await imageDemo(mirrorEntry, 'image-choose', true, {}, handTo().handOver);
    render(<ImageFlow image={out.image} app={out.app} />);
    await act(async () => { await Promise.resolve(); });

    expect(screen.getByRole('heading', { name: 'How would you like to set up the Mirror?' })).toBeTruthy();
    expect(document.body.textContent).toContain('Saves a restore point before it changes lululemon’s system.');
    expect(document.body.textContent).toContain('Loses hardware video decoding, and can’t go back to lululemon’s software.');
    expect(document.body.textContent).toContain('Your original');
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);

    fireEvent.click(screen.getByRole('radio', { name: 'A whole new system' }));
    expect(document.body.textContent).toContain('Not kept');
    expect(document.body.textContent).not.toContain('Your original');
  });

  it('Mirror choice omits Your original plate when coming from a replace or community image', async () => {
    const out = await imageDemo(mirrorEntry, 'image-choose', true, {}, handTo().handOver);
    const replace = out.image.recipes.find((r) => r.mode !== 'in-place' && !r.community);
    const inPlace = out.image.recipes.find((r) => r.mode === 'in-place');
    expect(replace && inPlace).toBeTruthy();
    if (!replace || !inPlace) return;
    out.image.pick(replace.id);
    out.image.wayBack(inPlace.id);
    render(<ImageFlow image={out.image} app={out.app} />);
    await act(async () => { await Promise.resolve(); });

    expect(document.body.textContent).not.toContain('Your original');
    expect(document.body.textContent).not.toContain('Not kept');
  });

  it('Undo Step 1 (no backup vs earlier write vs locked vs badFile+unreadable vs Mirror 1.1) keeps one ember button, chevron Back, and honest copy', async () => {
    await show('undo-none');
    expect(document.body.textContent).toContain('Nothing written yet');
    expect(document.body.textContent).toContain('No copy yet');
    const embers = [...document.querySelectorAll('.btn.ember')].map((el) => el.textContent);
    expect(embers).toEqual(['Choose file']);
    const cont = screen.getByRole('button', { name: 'Continue' });
    expect(cont.hasAttribute('disabled')).toBe(true);
    expect(cont.getAttribute('aria-describedby')).toBe('undo-continue-hint');
    // Back link uses the shared chevron BackButton (.btn.back with svg)
    const backLink = document.querySelector('a.btn.back');
    expect(backLink?.textContent).toBe('Back');
    expect(backLink?.querySelector('svg')).not.toBeNull();
    cleanup();

    await show('undo-changed');
    expect(document.body.textContent).not.toContain('Nothing written yet');
    expect(document.body.textContent).toContain('An earlier try already changed your panel.');
    cleanup();

    // After apps changed without appsBack: eyebrow is "Restore from backup" (NOT "App step done"), backup stays selectable, and lede never says "Nothing changes yet"
    const lockedSess = await show('undo-locked');
    expect(document.body.textContent).toContain('Restore from backup');
    expect(document.body.textContent).not.toContain('App step done');
    expect(document.body.textContent).toContain('Choose how you\'d like to go back and which backup to use.');
    expect(document.body.textContent).not.toContain('Nothing changes on');
    expect(screen.getByRole('button', { name: 'Use a backup ZIP instead' })).toBeTruthy();
    await act(async () => {
      lockedSess.store.dispatch({ type: 'undo', patch: { appsBack: true } });
    });
    expect(document.body.textContent).toContain('App step done');
    cleanup();

    // Bad picked file + unreadable browser backup: exactly one ember button and one file picker button
    const badSess = await show('undo-none');
    await act(async () => {
      badSess.store.dispatch({
        type: 'undo',
        patch: {
          source: 'file',
          file: 'broken.zip',
          ready: false,
          inBrowser: 'saved · 9 files',
          note: { kind: 'err', title: kilnText('undo.browserBackup.title'), sub: 'Could not read browser backup.' },
        },
      });
    });
    expect([...document.querySelectorAll('.btn.ember')].map((el) => el.textContent)).toEqual(['Choose another file']);
    expect(screen.getAllByRole('button', { name: 'Choose another file' })).toHaveLength(1);
    cleanup();

    await show('undo', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.getByRole('heading', { name: 'Go back to your saved backup' })).toBeTruthy();
    expect(document.body.textContent).toContain('Removes Glassworks and all its settings, erases the Mirror\'s app storage with everything in it, and puts the start-up software from your backup back.');
    expect(document.body.textContent).not.toContain('0x400000');
    expect(document.body.textContent).not.toContain('boot_b');
    expect(document.body.textContent).not.toContain('Your original');
    cleanup();

    await show('undo-locked', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(document.body.textContent).toContain('Restore from backup');
    expect(document.body.textContent).not.toContain('Nothing changes on');
    cleanup();

    await show('restore', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.getByRole('heading', { name: 'Restoring your backup' })).toBeTruthy();
    expect(document.body.textContent).toContain('Restore your backup and check every part');
    expect(document.body.textContent).not.toContain('Restore your original software and check every part');
    cleanup();

    await show('undo-done', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.getByRole('heading', { name: 'Your backup is restored' })).toBeTruthy();
    expect(document.body.textContent).toContain('Your mirror is restarting into its own system. Its app storage was erased, so its apps start fresh.');
    expect(document.body.textContent).not.toMatch(/stock Mirror OS|boot_a/i);
    expect(document.body.textContent).toContain('Every part checked');
    expect(document.body.textContent).not.toContain('Your original software is back');
  });

  it('Part 2b: Mirror ImageFlow, Fastboot RecoveryStage, WrongFrameScreen chevron Back, and Connect chevron Back work cleanly on Uplight', async () => {
    // Fastboot by hand mounts RecoveryStage once in the stage column (not duplicated inside the left column)
    const fb = await imageDemo(mirrorEntry, 'place-fastboot', true, {}, handTo().handOver);
    render(<ImageFlow image={fb.image} app={fb.app} />);
    await act(async () => { await Promise.resolve(); });
    expect(document.querySelectorAll('.howto-art')).toHaveLength(1);
    expect(document.querySelectorAll('.btn.ember')).toHaveLength(1);
    cleanup();

    // Connect renders a visible chevron Back button
    await show('connect');
    const connectBack = document.querySelector('a.btn.back');
    expect(connectBack?.textContent).toBe('Back');
    expect(connectBack?.querySelector('svg')).not.toBeNull();
    cleanup();

    // WrongFrameScreen Choose another device uses a real Link with chevron Back and runs onHome
    await show('wrong-device');
    const wrongBack = document.querySelector('a.btn.back');
    expect(wrongBack?.textContent).toBe('Choose another device');
    expect(wrongBack?.querySelector('svg')).not.toBeNull();
  });

  it('Undo Done on S1 Plus shows updated heading, verification card, and Install Glassworks again route', async () => {
    const s = await show('undo-done');
    expect(screen.getByRole('heading', { name: 'Your original software is back' })).toBeTruthy();
    expect(document.body.textContent).toContain('Every part checked');
    const embers = [...document.querySelectorAll('.btn.ember')].map((el) => el.textContent);
    expect(embers).toEqual(['Back to Kiln']);
    fireEvent.click(screen.getByRole('button', { name: 'Install Glassworks again' }));
    await waitFor(() => {
      expect(s.store.state.screen).toBe('connect');
      expect(s.store.state.flow).toBe('install');
    });
  });

  it('Look up at your panel (#4448): shows only on a touch wall panel on Wi-Fi-new while Welcome is live, never before install, on unreachable/already-on/joining/HA, or on no-touch Mirror 1.1', async () => {
    // S1 Plus on Wi-Fi-new (app answered Improv scan, not on Wi-Fi yet, not joining): shows cue
    const s = await show('wifi-new');
    expect(screen.getByText('Look up at your panel')).toBeTruthy();

    // Joining Wi-Fi: Welcome advances on the panel, so cue disappears
    act(() => {
      s.store.dispatch({
        type: 'setup',
        setup: { phase: 'wifi', networks: [], status: '', joining: { ssid: 'Home Net', step: 'join' } },
      });
    });
    expect(screen.queryByText('Look up at your panel')).toBeNull();

    // Unreachable or still scanning: we don't know Welcome is showing
    act(() => {
      s.store.dispatch({ type: 'setup', setup: { phase: 'wifi', networks: [], unreachable: true, status: 'Can\'t reach Glassworks.' } });
    });
    expect(screen.queryByText('Look up at your panel')).toBeNull();
    act(() => {
      s.store.dispatch({ type: 'setup', setup: { phase: 'wifi', status: 'Starting Glassworks…' } });
    });
    expect(screen.queryByText('Look up at your panel')).toBeNull();
    cleanup();

    // Already on Wi-Fi: returning/configured panel, never claim Welcome is showing
    await show('wifi');
    expect(screen.queryByText('Look up at your panel')).toBeNull();
    cleanup();

    // App settings before install: Glassworks isn't installed yet
    await show('app');
    expect(screen.queryByText('Look up at your panel')).toBeNull();
    cleanup();

    // Home Assistant step: past Welcome
    await show('home-assistant');
    expect(screen.queryByText('Look up at your panel')).toBeNull();
    cleanup();

    // No-touch Mirror 1.1: SetupOverlay auto-advances Welcome in 3 s, so never claim it
    await show('wifi-new', { frame: mirror11Frame, sim: mirror11Sim }, mirror11Frame, '/lululemon-mirror-1.1');
    expect(screen.queryByText('Look up at your panel')).toBeNull();
  });

  it('renders screen headings as h1#h and moves focus to h1 on screen transition', async () => {
    const s = await show('connect');
    const first = screen.getByRole('heading', { level: 1 });
    expect(first.id).toBe('h');
    expect(first.tagName).toBe('H1');

    // Transition to a new screen with its own h1#h; focus should land on the new heading
    const connectBtn = screen.getByRole('button', { name: 'Connect' });
    connectBtn.focus();
    await act(async () => {
      await enterDemo(s, s1Demo, 'install');
    });
    const next = screen.getByRole('heading', { level: 1 });
    expect(next.id).toBe('h');
    expect(next.textContent).not.toBe(first.textContent);
    expect(document.activeElement).toBe(next);
  });
});
