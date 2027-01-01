// @vitest-environment jsdom
// @vitest-environment-options { "url": "http://127.0.0.1:5174/lululemon-mirror-1.1" }
// Connect on the Mirror 1.1, from the click to U-Boot's prompt: the real page, session, flow and serial loader over a
// simulated serial port. What the page says while the person uses the switch, how the wait ends, and what is counted.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { kilnFrame } from '@glassworks/lululemon-mirror-1.1-installer/kiln';
import { FakePort, KERNEL, SECRET } from '../../../../frames/lululemon-mirror-1.1/installer/test/uart';
import { forgetTries } from '../src/report/tries';
import { Session, type SessionDeps } from '../src/wizard/session';
import { Wizard } from '../src/wizard/Wizard';

vi.mock('next/link', () => ({ default: ({ href, children, ...p }: { href: string; children: ReactNode }) => <a href={href} {...p}>{children}</a> }));

const counted: Record<string, unknown>[] = [];
const sessions: Session[] = [];
beforeEach(() => {
  counted.length = 0;
  localStorage.clear();
  sessionStorage.clear();
  forgetTries();
  Object.defineProperty(window, 'isSecureContext', { configurable: true, value: true });
  window.matchMedia = ((q: string) => ({ matches: q.includes('reduce'), media: q, addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.ResizeObserver = class { observe() {} disconnect() {} } as never;
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
  vi.spyOn(console, 'error').mockImplementation(() => {});
  vi.stubGlobal('fetch', async (url: string, init: RequestInit) => {
    if (url.endsWith('/kiln-stats')) counted.push(JSON.parse(String(init.body)) as Record<string, unknown>);
    return new Response(null, { status: 204 });
  });
});
afterEach(() => {
  cleanup();
  for (const s of sessions.splice(0)) s.close();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const pass = (ms: number, step = 50) => act(async () => {
  for (let t = 0; t < ms; t += step) {
    await vi.advanceTimersByTimeAsync(step);
    await new Promise((r) => { setImmediate(r); });
  }
});

function bench(port = new FakePort()) {
  const pick = vi.fn(async () => port);
  Object.defineProperty(navigator, 'serial', { configurable: true, value: { requestPort: pick } });
  Object.defineProperty(navigator, 'usb', { configurable: true, value: { requestDevice: () => new Promise(() => {}), getDevices: async () => [], addEventListener() {}, removeEventListener() {} } });
  const session = new Session({
    recipe: kilnFrame.recipe as unknown as SessionDeps['recipe'], frame: kilnFrame, simulated: true,
    devices: { knownFastboot: async () => undefined, requestFastboot: () => new Promise(() => {}), knownAdb: async () => undefined, requestAdb: () => new Promise(() => {}) },
    requestFel: (before?: () => Promise<void>) => kilnFrame.usb!.requestLoader(before),
    asset: async () => new Uint8Array(4), hasAsset: async () => false,
    backups: { save: async () => {}, files: async () => [], original: async () => undefined },
    loadKey: async () => ({ publicKey: 'QAAAAtest kiln@test' }), openTab: () => null, confirm: () => true, download: () => {},
  } as unknown as SessionDeps);
  sessions.push(session);
  render(<Wizard session={session} frame={kilnFrame} base="/lululemon-mirror-1.1" />);
  return { port, session, pick, connect: async () => { fireEvent.click(screen.getByRole('button', { name: 'Connect' })); await pass(1000); } };
}
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const text = () => document.body.textContent ?? '';

it('says in its heading what to do now, follows what Kiln hears, and goes on by itself once the Mirror is caught', async () => {
  const { port, connect } = bench();
  await connect();
  expect(heading()).toBe('Turn the mirror on now');
  expect(text()).toContain('Nothing from the mirror yet');
  expect(text()).toContain('Use 1.8 V UART only');
  expect(text()).not.toContain('Still nothing?');
  await pass(35_000, 500);
  expect(text()).toContain('RX on the adapter goes to TX on A53_UART');
  expect(text()).toContain('not on M4_UART next to it');

  port.hearsKiln = false;
  await act(async () => { void port.switchOn(); });
  await pass(300);
  expect(heading()).toBe('Kiln hears the mirror');
  await pass(3000);
  expect(heading()).toBe('Switch the mirror off and on again');
  expect(text()).toContain('wait 5 seconds');

  port.hearsKiln = true;
  await act(async () => { void port.switchOn(); });
  await pass(1200);
  expect(text()).not.toMatch(/Turn the mirror on now|Switch the mirror off/);
  expect(port.sent).toMatch(/^\r+mmc dev 2/); // and only then the first command
  expect(text()).not.toContain(SECRET);
});

it('"Back to steps" ends the wait at once: no error, and the same port opens again', async () => {
  const { session, connect, pick } = bench();
  await connect();
  fireEvent.click(screen.getByRole('button', { name: 'Back to steps' }));
  await pass(200);
  expect(session.store.state).toMatchObject({ screen: 'connect', failure: undefined, busy: undefined, heard: undefined });
  expect(counted).toMatchObject([{ result: 'abandoned', reason: 'leftFlow', step: 'read' }]);
  await connect();
  expect(pick).toHaveBeenCalledTimes(2);
  expect(heading()).toBe('Turn the mirror on now');
});

describe('what is counted', () => {
  const GIVING_UP: [string, string, (p: FakePort) => void, string][] = [
    ['nothing came', 'usbSilent', () => {}, 'nothing was received'],
    ['it can\'t be read', 'usbGarbled', (p) => { p.say(new Uint8Array(200).fill(0xf3)); }, 'only unreadable bytes'],
    ['it was past U-Boot', 'usbSilent', (p) => { p.say(KERNEL); }, 'already started past its bootloader'],
  ];
  it.each(GIVING_UP)('giving up after a minute, as %s, counts as that', async (_name, reason, act_, detail) => {
    const { port, connect } = bench();
    await connect();
    act_(port);
    await pass(60_000, 500);
    fireEvent.click(screen.getByRole('button', { name: 'Back to steps' }));
    await pass(100);
    expect(counted).toMatchObject([{ result: 'failure', phase: 'boot', reason, last: 'connected', step: 'read' }]);
    expect(counted[0]!.detail).toContain(detail);
    expect(JSON.stringify(counted)).not.toContain(SECRET);
  });

  it('closing the page during the wait does too', async () => {
    const { connect } = bench();
    await connect();
    await pass(60_000, 500);
    window.dispatchEvent(new Event('pagehide'));
    await pass(100);
    expect(counted).toMatchObject([{ result: 'failure', reason: 'usbSilent' }]);
  });
});

describe('Undo, which waits the same way', () => {
  const undo = async (b: ReturnType<typeof bench>) => {
    await act(async () => { b.session.store.dispatch({ type: 'go', screen: 'connect', flow: 'undo' }); });
    await act(async () => { void b.session.click('connect', () => b.session.connectFel()); });
    await pass(1000);
    expect(heading()).toBe('Turn the mirror on now');
  };
  const back = async () => { fireEvent.click(screen.getByRole('button', { name: 'Back to steps' })); await pass(100); };
  const leave = async () => { window.dispatchEvent(new Event('pagehide')); await pass(100); };
  const STUCK = { flow: 'undo', result: 'failure', reason: 'usbSilent', step: 'recovery' };

  it('closing the page after a minute of nothing counts as that, once', async () => {
    await undo(bench());
    await pass(60_000, 500);
    await leave();
    expect(counted).toMatchObject([STUCK]);
    expect(counted.at(0)?.detail).toContain('nothing was received');
  });

  it('"Back to steps" goes on with the same try, and leaving then still says why', async () => {
    const b = bench();
    await undo(b);
    await pass(60_000, 500);
    await back();
    expect(counted).toEqual([]);
    expect(b.session.store.state).toMatchObject({ screen: 'connect', flow: 'undo' });
    await leave();
    expect(counted).toMatchObject([STUCK]);
  });

  it('a new Connect forgets it: leaving soon is only that', async () => {
    const b = bench();
    await undo(b);
    await pass(60_000, 500);
    await back();
    await undo(b);
    await leave();
    expect(counted).toMatchObject([{ flow: 'undo', result: 'abandoned', reason: 'tabClosed' }]);
  });
});

it('the adapter pulled out in a later command, after an earlier try wrote: says both, and offers the retry and Undo', async () => {
  const port = new FakePort();
  port.atPrompt = true;
  const { session } = bench(port);
  await act(async () => { session.store.dispatch({ type: 'changed', by: 'written' }); });
  await act(async () => { void session.click('connect', () => session.connectFel()); });
  for (let i = 0; i < 200 && !port.sent.includes('mmc dev 2\rmmc p'); i++) await pass(10, 10);
  expect(port.sent).toContain('mmc dev 2\rmmc p');
  port.unplug();
  await pass(200);
  expect(heading()).toBe('Plug the serial adapter back in');
  expect(text()).toContain('This try wrote nothing, though an earlier try did write to your panel.');
  expect(text()).not.toContain('nothing was written to your panel');
  expect(screen.getByRole('button', { name: 'Try again' })).toBeTruthy();
  expect(counted).toMatchObject([{ result: 'failure', reason: 'usbLost', last: 'connected' }]);
});

describe('the stop page starts with the way on', () => {
  it('10 minutes of nothing', async () => {
    const { connect } = bench();
    await connect();
    await pass(10 * 60_000 + 2000, 1000);
    expect(heading()).toBe('Check the port you picked and the wires');
    expect(text()).toContain('nothing was written');
    expect(text()).toContain('Use 1.8 V UART only');
    expect(text()).not.toContain('WinUSB driver once');
    expect(counted).toMatchObject([{ result: 'failure', reason: 'usbSilent' }]);
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await connect();
    expect(heading()).toBe('Turn the mirror on now');
  });

  it('the adapter is pulled out', async () => {
    const { port, connect } = bench();
    await connect();
    port.unplug();
    await pass(200);
    expect(heading()).toBe('Plug the serial adapter back in');
    expect(counted).toMatchObject([{ result: 'failure', reason: 'usbLost' }]);
  });

  it('another program has the port', async () => {
    const port = new FakePort();
    port.busy = true;
    const { connect } = bench(port);
    await connect();
    expect(heading()).toBe('Close the program that uses the serial adapter');
    expect(text()).toContain('Close any serial monitor');
    expect(counted).toMatchObject([{ result: 'failure', phase: 'connect', reason: 'usbClaimed', step: 'open' }]);
  });
});
