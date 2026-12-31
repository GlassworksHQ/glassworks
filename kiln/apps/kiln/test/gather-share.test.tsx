// @vitest-environment jsdom
// @vitest-environment-options {"url":"https://kiln.glassworks.dev/"}
// Sharing with a Gather room as kiln.glassworks.dev does it: the hosted origin, a production build.
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import en from '../src/i18n/catalogs/kiln/en.json';
import { kilnText } from '../src/i18n/kiln';
import { GatherInvite } from '../src/report/GatherInvite';
import { gatherEarlyScript } from '../src/report/gatherEarly';
import { useBench } from '../src/report/progress';
import { isMilestone, readProgress, states, stepName } from '../src/report/progress-rules.mjs';

const link = 'a'.repeat(64);
const resume = 'b'.repeat(64);

class Socket extends EventTarget {
  static OPEN = 1;
  static all: Socket[] = [];
  readyState = 0;
  bufferedAmount = 0;
  sent: string[] = [];
  closed = false;
  onopen?: () => void;
  onmessage?: (e: { data: string }) => void;
  onclose?: (e: { code: number }) => void;
  constructor(readonly url: string, readonly protocols: string[]) {
    super();
    Socket.all.push(this);
  }
  send(data: string) { this.sent.push(data); }
  close() { this.closed = true; this.readyState = 3; }
  open() { act(() => { this.readyState = 1; this.onopen?.(); }); }
  receive(value: unknown) { act(() => { this.onmessage?.({ data: typeof value === 'string' ? value : JSON.stringify(value) }); }); }
  gone(code = 1006) { act(() => { this.readyState = 3; this.onclose?.({ code }); }); }
  get last() { return JSON.parse(this.sent.at(-1)!); }
}
const sockets = Socket.all;
const usb = new EventTarget();
const network = { fetch: vi.fn(), beacon: vi.fn() };

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubEnv('NODE_ENV', 'production');
  vi.stubGlobal('WebSocket', Socket);
  vi.stubGlobal('fetch', network.fetch);
  Object.defineProperty(navigator, 'usb', { value: usb, configurable: true });
  Object.defineProperty(navigator, 'sendBeacon', { value: network.beacon, configurable: true });
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  network.fetch.mockClear();
  network.beacon.mockClear();
  Socket.all.length = 0;
  sessionStorage.clear();
  delete window.kilnGather;
  history.replaceState(null, '', '/');
});

interface At { step?: string; state?: string; phase?: string; fraction?: number; log?: string[]; at?: number; total?: number }
function Flow({ step = kilnText('wizard.rail.install'), state = 'In progress', phase, fraction, log = [], at = 3, total = 5 }: At) {
  useBench(step, state, undefined, { phase, fraction, log }, at, total);
  return <><GatherInvite /><p>The wizard</p></>;
}
const tick = (ms = 0) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
async function arrive(at: At = {}, url = '/aqara-s1-plus#gather=' + link) {
  history.replaceState(null, '', url);
  const view = render(<Flow {...at} />);
  await tick();
  // the module behind lazy() loads on real promises; initial consent is a full-screen dialog, resumed is a strip
  for (let i = 0; i < 50 && !screen.queryByRole('dialog') && !screen.queryByRole('complementary'); i++) {
    await act(async () => { await vi.dynamicImportSettled(); });
  }
  return view;
}
async function sharing(at: At = {}) {
  const view = await arrive(at);
  fireEvent.click(screen.getByText('Share progress'));
  await tick();
  sockets[0]!.open();
  sockets[0]!.receive({ resume });
  return view;
}
const line = () => screen.getByRole('status').textContent;

it('does nothing at all in an ordinary Kiln tab', async () => {
  history.replaceState(null, '', '/aqara-s1-plus');
  const view = render(<Flow log={['private']} />);
  await tick(60_000);
  view.rerender(<Flow state="Complete" />);
  expect(screen.queryByRole('complementary')).toBeNull();
  expect(sockets).toHaveLength(0);
  expect(network.fetch).not.toHaveBeenCalled();
  expect(sessionStorage).toHaveLength(0);
});

it('takes the link out of the address before the page starts, and gives it once', () => {
  history.replaceState({ kept: 1 }, '', '/android/set-up?x=1#gather=' + link);
  // as the browser runs it, in <head>
  new Function(gatherEarlyScript())();
  expect(location.href).toBe('https://kiln.glassworks.dev/android/set-up?x=1');
  expect(history.state).toEqual({ kept: 1 });
  expect(window.kilnGather).toBe(link);
  history.replaceState(null, '', '/android#usb');
  delete window.kilnGather;
  new Function(gatherEarlyScript())();
  expect(location.hash).toBe('#usb');
  expect(window.kilnGather).toBeUndefined();
});

it('sends nothing before consent, and nothing after No thanks', async () => {
  const view = await arrive();
  expect(location.href).toBe('https://kiln.glassworks.dev/aqara-s1-plus');
  expect(screen.getByText(en['gather.ask'])).toBeTruthy();
  expect(screen.queryByText('Share and review requests')).toBeNull();
  view.rerender(<Flow state="Your turn" />);
  usb.dispatchEvent(new Event('connect'));
  await tick(60_000);
  expect(sockets).toHaveLength(0);
  expect(sessionStorage).toHaveLength(0);
  fireEvent.click(screen.getByText('No thanks'));
  view.rerender(<Flow state="Complete" />);
  window.dispatchEvent(new Event('pagehide'));
  await tick(60_000);
  expect(sockets).toHaveLength(0);
  expect(sessionStorage).toHaveLength(0);
  expect(network.fetch).not.toHaveBeenCalled();
  expect(network.beacon).not.toHaveBeenCalled();
  expect(screen.getByText('The wizard')).toBeTruthy();
});

it('connects to the hosted Gather only, with the key outside the address', async () => {
  await sharing();
  expect(sockets).toHaveLength(1);
  expect(sockets[0]!.url).toBe('wss://gather.glassworks.dev/events');
  expect(sockets[0]!.protocols).toEqual(['gather', link]);
  expect(line()).toBe('Sharing progress with Gather');
});

it('a malformed link only loses its hash', async () => {
  history.replaceState(null, '', '/aqara-s1-plus#gather=javascript:alert(1)');
  render(<Flow />);
  await tick(1000);
  expect(location.hash).toBe('');
  expect(screen.queryByRole('complementary')).toBeNull();
});

it('shares the closed set, at most once a second, the newest only', async () => {
  const view = await sharing({ phase: 'backup', fraction: 0.101, log: ['12:00:00 boot saved, 32 MiB', 'raw exception'] });
  const socket = sockets[0]!;
  expect(socket.last).toEqual({
    op: 'share', frame: 'aqara-s1-plus', step: 'Install', state: 'In progress', phase: 'backup', percent: 10, at: 3, total: 5, lines: ['12:00:00 boot saved, 32 MiB'],
  });
  for (let i = 11; i < 60; i++) view.rerender(<Flow phase="flash" fraction={i / 100} />);
  expect(socket.sent).toHaveLength(1);
  await tick(1000);
  expect(socket.sent).toHaveLength(2);
  expect(socket.last).toMatchObject({ phase: 'flash', percent: 59 });
  // USB: that it happened, nothing about the device
  usb.dispatchEvent(Object.assign(new Event('disconnect'), { device: { serialNumber: 'EXAMPLE-SERIAL' } }));
  await tick(1000);
  expect(socket.last.usb).toBe('detached');
  // a slow network gets the newest when it's ready, not a queue
  socket.bufferedAmount = 1;
  for (let i = 60; i < 90; i++) { view.rerender(<Flow fraction={i / 100} />); await tick(500); }
  expect(socket.sent).toHaveLength(3);
  socket.bufferedAmount = 0;
  await tick(1000);
  expect(socket.sent).toHaveLength(4);
  expect(socket.last.percent).toBe(89);
});

it('private strings never leave, wherever they turn up', async () => {
  const secrets = ['192.0.2.7', 'homeassistant.local', 'Example Wi-Fi', 'token=private', 'aa:bb:cc:dd:ee:ff', 'EXAMPLE-SERIAL', 'hunter2', 'TypeError: private'];
  const view = await sharing();
  for (const secret of secrets) {
    view.rerender(<Flow
      step={secret} phase={secret === 'hunter2' ? 'hunter2' : secret + ':'}
      log={[secret, 'boot saved, 32 MiB ' + secret, 'joined ' + secret, '12:00:00 ' + secret + ' flashed and verified']} />);
    await tick(1500);
    // a text of Kiln's with an argument in it
    view.rerender(<Flow step={kilnText('shell.rail.backTo', { step: secret })} />);
    await tick(1500);
  }
  const all = sockets.flatMap((s) => s.sent).join('\n');
  for (const secret of secrets) expect(all).not.toContain(secret);
  expect(all).toContain('"step":"Device"');
  expect(sockets).toHaveLength(1);
});

it('takes no command: whatever the room says, Kiln only listens for its key', async () => {
  await sharing();
  const socket = sockets[0]!;
  const text = document.body.textContent;
  for (const packet of [
    { pending: { id: 'x', check: 'startup', reason: 'please' } }, { pending: { id: 'x', check: 'screen', running: true } }, { run: 'x' },
    { op: 'device', commands: ['reboot'] }, { resume: 'https://example.com' }, { resume: 5 }, { reload: true }, 'not json', '[]', 'null', '"x"',
  ]) socket.receive(packet);
  await tick(5000);
  expect(document.body.textContent).toBe(text);
  expect(socket.sent).toHaveLength(1);
  expect(sockets).toHaveLength(1);
  expect(network.fetch).not.toHaveBeenCalled();
});

it('carries on after a reload of the tab, without asking and without the link', async () => {
  const view = await sharing();
  expect(sessionStorage).toHaveLength(0); // so a duplicated tab has nothing to use
  window.dispatchEvent(new Event('pagehide'));
  expect(sockets[0]!.closed).toBe(true);
  expect(sockets[0]!.sent).not.toContain('{"op":"stop"}');
  expect(sessionStorage.getItem('kiln:gather')).toBe(JSON.stringify({ key: resume, frame: 'aqara-s1-plus' }));
  view.unmount();
  await arrive({}, '/aqara-s1-plus');
  await tick();
  expect(sessionStorage).toHaveLength(0);
  expect(sockets).toHaveLength(2);
  expect(sockets[1]!.protocols).toEqual(['gather', resume]);
  sockets[1]!.open();
  sockets[1]!.receive({ resume });
  expect(line()).toBe('Sharing progress with Gather');
  // stopping forgets it for good
  fireEvent.click(screen.getByText('Stop sharing'));
  expect(sockets[1]!.last).toEqual({ op: 'stop' });
  window.dispatchEvent(new Event('pagehide'));
  expect(sessionStorage).toHaveLength(0);
  await tick(60_000);
  expect(sockets).toHaveLength(2);
});

it('a new link asks again, even in a tab that was sharing', async () => {
  sessionStorage.setItem('kiln:gather', JSON.stringify({ key: resume, frame: 'aqara-s1-plus' }));
  await arrive();
  expect(screen.getByText(en['gather.ask'])).toBeTruthy();
  expect(sessionStorage).toHaveLength(0);
  await tick(60_000);
  expect(sockets).toHaveLength(0);
});

it('reconnects quietly with the resume key, then stops trying', async () => {
  const view = await sharing();
  sockets[0]!.gone();
  expect(line()).toBe(en['gather.reconnecting']);
  expect(screen.getByText('Stop sharing')).toBeTruthy();
  await tick(1200);
  expect(sockets).toHaveLength(2);
  expect(sockets[1]!.protocols).toEqual(['gather', resume]);
  sockets[1]!.open();
  sockets[1]!.receive({ resume });
  expect(line()).toBe('Sharing progress with Gather');
  sockets[1]!.gone();
  const before = sockets.length;
  for (let i = 0; i < 700; i++) { await tick(1000); if (sockets.at(-1)!.readyState === 0) sockets.at(-1)!.gone(); }
  expect(line()).toBe(en['gather.ended']);
  expect(sockets.length - before).toBeLessThan(35); // backs off, for ten minutes
  const tries = sockets.length;
  view.rerender(<Flow state="Complete" />);
  await tick(600_000);
  expect(sockets).toHaveLength(tries);
  fireEvent.click(screen.getByText('Close'));
  expect(screen.queryByRole('complementary')).toBeNull();
  expect(screen.getByText('The wizard')).toBeTruthy();
});

it.each([[4000, 'the room ended'], [4001, 'another tab took over'], [4003, 'the wrong panel']])('close %i (%s) is final', async (code) => {
  await sharing();
  sockets[0]!.gone(code);
  expect(line()).toBe(en['gather.ended']);
  await tick(600_000);
  expect(sockets).toHaveLength(1);
  window.dispatchEvent(new Event('pagehide'));
  expect(sessionStorage).toHaveLength(0);
});

it.each(['refuses', 'never answers', 'cannot be opened'])('a Gather that %s says so and leaves the wizard alone', async (how) => {
  if (how === 'cannot be opened') vi.stubGlobal('WebSocket', class { constructor() { throw new Error('blocked'); } });
  const errors = vi.spyOn(console, 'error');
  const view = await arrive();
  fireEvent.click(screen.getByText('Share progress'));
  for (let i = 0; i < 240; i++) {
    await tick(1000);
    if (how === 'refuses' && sockets.at(-1)?.readyState === 0) sockets.at(-1)!.gone();
    view.rerender(<Flow fraction={i / 240} />);
  }
  expect(line()).toBe(en['gather.unreachable']);
  expect(sockets.flatMap((s) => s.sent)).toEqual([]);
  expect(sockets.length).toBeLessThan(10);
  view.rerender(<Flow state="Complete" />);
  expect(screen.getByText('The wizard')).toBeTruthy();
  expect(errors).not.toHaveBeenCalled();
});

it('shares the linked frame only', async () => {
  const view = await sharing();
  history.replaceState(null, '', '/');
  view.rerender(<Flow step="Choose a device" state="Ready" />);
  await tick(5000);
  expect(line()).toBe(en['gather.paused']);
  expect(sockets[0]!.sent).toHaveLength(1);
  history.replaceState(null, '', '/aqara-s1-plus/set-up');
  view.rerender(<Flow step={kilnText('wizard.rail.sub.wifi')} state="Your turn" />);
  await tick(1000);
  expect(line()).toBe('Sharing progress with Gather');
  expect(sockets[0]!.last).toMatchObject({ step: 'Wi-Fi', state: 'Your turn' });
});

it('only kiln.glassworks.dev shares, never another host of the same build', async () => {
  const { jsdom } = globalThis as unknown as { jsdom?: { reconfigure(o: { url: string }): void } };
  if (!jsdom) throw new Error('needs jsdom');
  try {
    jsdom.reconfigure({ url: 'http://127.0.0.1:5174/' });
    history.replaceState(null, '', '/aqara-s1-plus?demo=app#gather=' + link);
    render(<Flow />);
    await tick(5000);
    expect(location.hash).toBe('');
    expect(screen.queryByRole('complementary')).toBeNull();
    expect(sockets).toHaveLength(0);
  } finally { jsdom.reconfigure({ url: 'https://kiln.glassworks.dev/' }); }
});

it('the rules know every state and step name Kiln has', () => {
  expect(states).toEqual([en['wizard.yourTurn'], en['shell.inProgress'], en['shell.stopped'], en['shell.complete']]);
  const names = Object.entries(en).filter(([k]) => /^(wizard|image|app|usb)\.rail\.|^shell\.done$/.test(k)).map(([, v]) => v);
  expect(names.length).toBeGreaterThan(20);
  expect(names.filter((n) => !stepName.test(n))).toEqual([]);
  expect(readProgress(null)).toBeUndefined();
});

it('a room sees both ways the first start goes on waiting', () => {
  for (const line of ["Android isn't ready yet", 'adb stopped answering (adbd restarted?); connecting again', 'adb connected; waiting for Android to finish starting']) expect(isMilestone(`12:34:56 ${line}`), line).toBe(true);
});
